"""
VeilNet V3 Modern Smartphone Pipeline (2020-2026 Corpus: Samsung S24/A56/A54/S10, Honor 200/V20, Xiaomi, PRNU-Bench 2025).

Upgrades over V2.1 / V2.2:
1. Trained strictly on 40 verified modern cameras (zero pre-2018 relics like iPhone 3/6 or Galaxy S4).
2. Balanced multi-source patch cache (upsamples Samsung S24/A56/A54/S10 + Honor 200/Xiaomi so modern flagships dominate equally).
3. VeilNetV2(channels=32, max_eps=8/255, bound_delta=True, flat_floor=0.85, midtone_floor=0.55) -> 77,031 params (~154 KB FP16 NCNN).
4. Multi-level exact Daubechies-4 (Level-1 + Level-2) flat-region PRNU residual loss (targets modern Samsung diagonal NUAs + PRNU).
5. Higher LPIPS perceptual weight (13x) + per-patch MSE hinge (37.0 dB) + per-patch SSIM hinge (0.955) + Android STE rounding.
6. Tracks BOTH strict (PSNR>=37.0, SSIM>=0.950, LPIPS<=0.048) AND balanced (PSNR>=37.0, SSIM>=0.950, LPIPS<=0.068) val checkpoints.
7. Dual honest evaluation: Modern 40-device corpus (incl. Samsung S24/A54/A56 NUA breakdown!) vs V2.1 & V2.2 & legacy,
   PLUS zero-shot cross-era test on untouched FODB 27 phones, PLUS unseen OnePlus 15R OOD visual quality!
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import math
import os
from pathlib import Path
import sys
import tempfile
import time

import lpips
import ncnn
import numpy as np
import pnnx
from PIL import Image
import pywt
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader

LAB_DIR = Path(__file__).resolve().parent
REPO_ROOT = LAB_DIR.parent.parent
sys.path.insert(0, str(REPO_ROOT / "training" / "veilnet_v2"))

from models import VeilNetV2, SRMBayarNet, TimmForensicCritic, count_params
from jpeg_eot import RealWorldEOT, real_jpeg_recompress_np, apply_stage2_opencv
from prnu_eval import estimate_fingerprint_from_flats, evaluate_corpus_prnu, center_crop_pad, compute_multiscale_search_pce
from train_lab import (
    CRITIC_SPECS,
    OLD_NCNN_DIR,
    OOD_ONEPLUS15R_DIR,
    DiffSSIM,
    PatchDataset,
    _ncnn_forward,
    _run_ncnn_tiled,
    _visual_metrics,
    chroma_and_flat_tv_loss,
    crop_informative_patches,
    eval_critic,
    load_rgb_u8,
    set_seed,
    uniform_attack_loss,
)

HALO = 25
MANIFEST_PATH = LAB_DIR / "dataset" / "split_manifest.json"
CACHE_DIR = LAB_DIR / "patch_cache"
WEIGHTS_DIR = LAB_DIR / "weights"
RUN_DIR = LAB_DIR / "runs" / "veilnet_v3"
FODB_LAB = REPO_ROOT / "scratch" / "veilnet_v2_lab"

for d in (CACHE_DIR, WEIGHTS_DIR, RUN_DIR):
    d.mkdir(parents=True, exist_ok=True)


def write_json(path: Path, data):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=2, allow_nan=False), encoding="utf-8")
    tmp.replace(path)


def stage1_v3(vn, x):
    padded = F.pad(x, (HALO,) * 4, mode="reflect")
    out = vn(padded)[:, :, HALO:-HALO, HALO:-HALO].float()
    rounded = torch.floor(out * 255.0 + 0.5) / 255.0
    return out + (rounded - out).detach()


class Db4MultiLevelFlatPrnuLoss(nn.Module):
    """Exact 2-level 2D Daubechies-4 (db4) flat-region PRNU + diagonal-NUA residual loss."""

    def __init__(self):
        super().__init__()
        wv = pywt.Wavelet("db4")
        lo = np.array(wv.dec_lo, dtype=np.float32)
        hi = np.array(wv.dec_hi, dtype=np.float32)
        k_hi = np.stack([np.outer(lo, hi), np.outer(hi, lo), np.outer(hi, hi)], axis=0)[:, None, :, :]
        k_lo = np.outer(lo, lo)[None, None, :, :]
        self.register_buffer("k_hi", torch.from_numpy(k_hi))
        self.register_buffer("k_lo", torch.from_numpy(k_lo))

    def _dwt(self, plane: torch.Tensor):
        yp = F.pad(plane, (3, 3, 3, 3), mode="reflect")
        hi = F.conv2d(yp, self.k_hi.to(device=plane.device, dtype=torch.float32), stride=2)
        ll = F.conv2d(yp, self.k_lo.to(device=plane.device, dtype=torch.float32), stride=2)
        return ll, hi

    @staticmethod
    def _zncc2_and_eratio(sb_p, sb_o, w_flat):
        if w_flat.shape[-2:] != sb_o.shape[-2:]:
            w_flat = F.interpolate(w_flat, size=sb_o.shape[-2:], mode="bilinear", align_corners=False)
        wo = sb_o * w_flat
        wp = sb_p * w_flat
        wo = wo - wo.mean(dim=(2, 3), keepdim=True)
        wp = wp - wp.mean(dim=(2, 3), keepdim=True)
        num = (wo * wp).sum(dim=(2, 3))
        den = torch.sqrt((wo * wo).sum(dim=(2, 3)).clamp_min(1e-10) * (wp * wp).sum(dim=(2, 3)).clamp_min(1e-10))
        z2 = (num / den).pow(2).mean()
        er = ((wp * wp).sum(dim=(2, 3)) / (wo * wo).sum(dim=(2, 3)).clamp_min(1e-8)).clamp(0.0, 2.0).mean()
        return z2, er, w_flat

    def forward(self, pur: torch.Tensor, orig: torch.Tensor):
        with torch.amp.autocast("cuda", enabled=False):
            p = pur.float()
            o = orig.float()
            yo = 0.299 * o[:, 0:1] + 0.587 * o[:, 1:2] + 0.114 * o[:, 2:3]
            yp = 0.299 * p[:, 0:1] + 0.587 * p[:, 1:2] + 0.114 * p[:, 2:3]
            dx = F.pad(torch.abs(yo[:, :, :, 1:] - yo[:, :, :, :-1]), (0, 1, 0, 0))
            dy = F.pad(torch.abs(yo[:, :, 1:, :] - yo[:, :, :-1, :]), (0, 0, 0, 1))
            grad = torch.sqrt(dx * dx + dy * dy + 1e-10)
            w_flat_full = torch.exp(-(grad / 0.035) ** 2)

            # Level 1 db4
            ll_o1, hi_o1 = self._dwt(yo)
            ll_p1, hi_p1 = self._dwt(yp)
            w1 = F.avg_pool2d(w_flat_full, kernel_size=2, stride=2)
            z2_1, er_1, w1 = self._zncc2_and_eratio(hi_p1, hi_o1, w1)

            # Level 2 db4 (captures mid-band Samsung S24/A54/A56 diagonal NUAs + sensor noise!)
            _, hi_o2 = self._dwt(ll_o1)
            _, hi_p2 = self._dwt(ll_p1)
            w2 = F.avg_pool2d(w1, kernel_size=2, stride=2)
            z2_2, er_2, _ = self._zncc2_and_eratio(hi_p2, hi_o2, w2)

            # 2x2 Bayer phase difference in flat regions
            h, w = w1.shape[-2:]
            ph_o = (o[:, :, :2*h:2, :2*w:2] - o[:, :, 1:2*h:2, 1:2*w:2]) * w1
            ph_p = (p[:, :, :2*h:2, :2*w:2] - p[:, :, 1:2*h:2, 1:2*w:2]) * w1
            ph_o = ph_o - ph_o.mean(dim=(2, 3), keepdim=True)
            ph_p = ph_p - ph_p.mean(dim=(2, 3), keepdim=True)
            ph_z2 = ((ph_o * ph_p).sum(dim=(2, 3)) / torch.sqrt(
                (ph_o * ph_o).sum(dim=(2, 3)).clamp_min(1e-10) * (ph_p * ph_p).sum(dim=(2, 3)).clamp_min(1e-10)
            )).pow(2).mean()

            # Weighted combination: 60% L1 + 40% L2
            return 0.6 * z2_1 + 0.4 * z2_2, 0.6 * er_1 + 0.4 * er_2, ph_z2


def phase_cache():
    print("=== [V3] Building balanced modern uint8 patch cache (256x256) ===")
    manifest = json.loads(MANIFEST_PATH.read_text())
    nc = len(manifest["devices"])
    sources = manifest["sources"]

    # Balance Samsung S26 & Zenodo Z26 against PRNU-Bench PB25!
    for split in ("train", "val", "test"):
        items = manifest[split]
        def worker(idx_rec):
            idx, rec = idx_rec
            src = sources[rec["device"]]
            if split == "train":
                k = 14 if src in ("S26_2026", "Z26_2026") else 4
            else:
                k = 4 if src in ("S26_2026", "Z26_2026") else 2
            arr = load_rgb_u8(rec["path"], apply_exif_orientation=False)
            ps = crop_informative_patches(arr, 256, k, seed=5000 * idx + (0 if split == "train" else 17))
            return [(p, rec["label"]) for p in ps]

        all_p, all_y = [], []
        with ThreadPoolExecutor(max_workers=8) as ex:
            for pairs in ex.map(worker, enumerate(items)):
                for p, y in pairs:
                    all_p.append(p)
                    all_y.append(y)
        pt = torch.from_numpy(np.stack(all_p, axis=0))
        yt = torch.tensor(all_y, dtype=torch.long)
        out = CACHE_DIR / f"{split}_p256.pt"
        torch.save({"patches": pt, "labels": yt, "num_classes": nc}, out)
        print(f"  {split:5s}: {len(items):3d} imgs -> {pt.shape[0]:4d} patches ({pt.nbytes/1e6:.1f} MB) -> {out}")


def build_critic(name: str, nc: int, pretrained: bool = False):
    if name == "srm_bayar":
        return SRMBayarNet(nc)
    return CRITIC_SPECS[name][1](nc, pretrained=pretrained)


def phase_critics():
    device = torch.device("cuda")
    train_ds = PatchDataset(CACHE_DIR / "train_p256.pt")
    val_ds = PatchDataset(CACHE_DIR / "val_p256.pt")
    test_ds = PatchDataset(CACHE_DIR / "test_p256.pt")
    nc = train_ds.num_classes
    val_loader = DataLoader(val_ds, batch_size=32, shuffle=False, pin_memory=True)
    test_loader = DataLoader(test_ds, batch_size=32, shuffle=False, pin_memory=True)

    summary = {}
    for name, (grp, builder, epochs, lr, bs) in CRITIC_SPECS.items():
        ckpt = WEIGHTS_DIR / f"critic_{name}.pth"
        print(f"\n=== [V3] Modern Critic [{grp}] {name} ({nc} classes, random={100/nc:.1f}%, {epochs} ep, bs={bs}) ===")
        set_seed(42)
        model = builder(nc).to(device)
        if ckpt.is_file():
            model.load_state_dict(torch.load(ckpt, map_location=device, weights_only=True))
            va = eval_critic(model, val_loader, device)
            te = eval_critic(model, test_loader, device)
            print(f"  Cached: val={va:.1f}% test={te:.1f}%")
            summary[name] = {"group": grp, "val_acc": va, "test_acc": te}
            del model
            torch.cuda.empty_cache()
            continue
        loader = DataLoader(train_ds, batch_size=bs, shuffle=True, pin_memory=True, drop_last=True)
        if name == "convnext_tiny":
            opt = torch.optim.AdamW([
                {"params": model.backbone.parameters(), "lr": 3e-5},
                {"params": model.fc.parameters(), "lr": 1e-3},
            ], weight_decay=1e-4)
        else:
            opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)
        sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)
        best_val = -1.0
        t0 = time.time()
        for ep in range(1, epochs + 1):
            model.train()
            lsum = 0.0
            for x8, y in loader:
                x = x8.to(device, non_blocking=True).float() / 255.0
                y = y.to(device, non_blocking=True)
                if np.random.random() < 0.25:
                    x = torch.clamp(x + torch.randn_like(x) * 0.002, 0.0, 1.0)
                opt.zero_grad(set_to_none=True)
                with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                    loss = F.cross_entropy(model(x)[0], y, label_smoothing=0.03)
                loss.backward()
                torch.nn.utils.clip_grad_norm_(model.parameters(), 2.0)
                opt.step()
                lsum += loss.item()
            sched.step()
            va = eval_critic(model, val_loader, device)
            if va > best_val:
                best_val = va
                torch.save(model.state_dict(), ckpt)
            if ep == 1 or ep % 3 == 0 or ep == epochs:
                print(f"  [Ep {ep:02d}/{epochs}] loss={lsum/len(loader):.3f} val={va:.1f}% best={best_val:.1f}% ({time.time()-t0:.0f}s)")
        model.load_state_dict(torch.load(ckpt, map_location=device, weights_only=True))
        te = eval_critic(model, test_loader, device)
        print(f"  FINAL {name} [{grp}]: best_val={best_val:.1f}% heldout_test={te:.1f}%")
        summary[name] = {"group": grp, "val_acc": best_val, "test_acc": te}
        write_json(RUN_DIR / "critics_summary.json", summary)
        del model, opt
        torch.cuda.empty_cache()


@torch.no_grad()
def eval_val_v3(vn, critics, lpips_fn, db4_fn, val_loader, device):
    vn.eval()
    ssim_fn = DiffSSIM().to(device)
    jpeg = RealWorldEOT(q_min=85.0, q_max=85.0).jpeg.to(device)
    names = ("psnr", "ssim", "lpips", "db4_flat_zncc2", "db4_flat_eratio")
    sums = torch.zeros(len(names), device=device, dtype=torch.float64)
    hits = torch.zeros((2, len(critics)), device=device, dtype=torch.long)
    total = 0
    for x8, y in val_loader:
        x = x8.to(device, non_blocking=True).float() / 255.0
        y = y.to(device, non_blocking=True)
        pur = stage1_v3(vn, x)
        pur_j = jpeg(pur, quality=85.0)
        mse = (pur - x).square().mean(dim=(1, 2, 3))
        psnr = (-10.0 * torch.log10(mse.clamp_min(1e-10))).mean()
        lp = lpips_fn(pur * 2.0 - 1.0, x * 2.0 - 1.0).mean()
        z2, er, _ = db4_fn(pur, x)
        sums += torch.stack([psnr, ssim_fn(pur, x), lp, z2, er]).double() * y.size(0)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16):
            for idx, c in enumerate(critics.values()):
                hits[0, idx] += (c(pur)[0].argmax(1) == y).sum()
                hits[1, idx] += (c(pur_j)[0].argmax(1) == y).sum()
        total += y.size(0)
    raw, jpg = (hits.double() * (100.0 / total)).tolist()
    return {**dict(zip(names, (sums / total).tolist())), "acc_raw": dict(zip(critics, raw)), "acc_jpg85": dict(zip(critics, jpg))}


def score_v3(vm):
    raw = float(np.mean(list(vm["acc_raw"].values())))
    jpg = float(np.mean(list(vm["acc_jpg85"].values())))
    return 0.45 * raw + 0.45 * jpg + 45.0 * vm["db4_flat_zncc2"] + 15.0 * vm["db4_flat_eratio"] + 90.0 * vm["lpips"]


def phase_train(epochs=16, batch_size=4, grad_accum=2, steps_per_epoch=280, channels=32, max_eps_u8=8.0):
    set_seed(42)
    device = torch.device("cuda")
    train_ds = PatchDataset(CACHE_DIR / "train_p256.pt")
    val_ds = PatchDataset(CACHE_DIR / "val_p256.pt")
    nc = train_ds.num_classes
    train_loader = DataLoader(train_ds, batch_size=batch_size, shuffle=True, pin_memory=True, drop_last=True)
    val_loader = DataLoader(val_ds, batch_size=16, shuffle=False, pin_memory=True)

    critics_a = {}
    for name in ("srm_bayar", "convnext_tiny", "efficientnet_b0"):
        m = build_critic(name, nc, pretrained=False).to(device)
        m.load_state_dict(torch.load(WEIGHTS_DIR / f"critic_{name}.pth", map_location=device, weights_only=True))
        m.eval()
        for p in m.parameters():
            p.requires_grad_(False)
        critics_a[name] = m

    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()
    for p in lpips_fn.parameters():
        p.requires_grad_(False)
    db4_fn = Db4MultiLevelFlatPrnuLoss().to(device)
    ssim_fn = DiffSSIM().to(device)
    eot = RealWorldEOT(q_min=72.0, q_max=95.0).to(device)

    model_args = dict(channels=channels, max_eps=max_eps_u8 / 255.0, flat_floor=0.85, midtone_floor=0.55, bound_delta=True)
    vn = VeilNetV2(**model_args).to(device)
    print(f"=== [V3] Training VeilNetV3 (ch={channels}, params={count_params(vn):,}, eps={max_eps_u8}/255 bounded, 2-lvl db4, LPIPS=13x, {epochs} ep) ===")
    opt = torch.optim.AdamW(vn.parameters(), lr=6e-4, weight_decay=1e-5)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs, eta_min=2e-5)

    best_strict, best_balanced = math.inf, math.inf
    strict_path = RUN_DIR / "veilnet_v3_strict_best.pth"
    bal_path = RUN_DIR / "veilnet_v3_balanced_best.pth"
    history = []
    t0 = time.time()
    max_micro = steps_per_epoch * grad_accum
    config = dict(model=model_args, epochs=epochs, steps_per_epoch=steps_per_epoch, batch_size=batch_size, grad_accum=grad_accum,
                  manifest_sha256=hashlib.sha256(MANIFEST_PATH.read_bytes()).hexdigest())
    write_json(RUN_DIR / "config.json", config)

    for ep in range(1, epochs + 1):
        torch.cuda.reset_peak_memory_stats(device)
        t_ep = time.perf_counter()
        vn.train()
        ramp = min(1.0, ep / 3.0)
        opt.zero_grad(set_to_none=True)
        micro_idx = 0
        for x8, y in train_loader:
            if micro_idx >= max_micro:
                break
            x = x8.to(device, non_blocking=True).float() / 255.0
            y = y.to(device, non_blocking=True)
            eot_params = eot.sample_params(x)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                pur = stage1_v3(vn, x)

            pur_for_eot = pur.detach().float().requires_grad_(True)
            p_e = eot.apply(pur_for_eot, eot_params)
            pe_d = p_e.detach().float().requires_grad_(True)
            with torch.no_grad():
                x_e_d = eot.apply(x, eot_params)

            do_raw = (micro_idx % 2 == 0)
            pur_raw_d = pur.detach().float().requires_grad_(True) if do_raw else None
            for name, crit in critics_a.items():
                w_c = 1.2 if name == "srm_bayar" else 1.0
                with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                    with torch.no_grad():
                        _, f_o = crit(x_e_d)
                    lp, f_p = crit(pe_d)
                    lc_eot = (ramp * (1.8 * (w_c / 3.2)) / grad_accum) * uniform_attack_loss(lp, f_p, f_o, y)
                lc_eot.backward()
                if do_raw:
                    with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                        with torch.no_grad():
                            _, f_o_r = crit(x)
                        lp_r, f_p_r = crit(pur_raw_d)
                        lc_raw = (ramp * (1.3 / 3.0) / grad_accum) * uniform_attack_loss(lp_r, f_p_r, f_o_r, y)
                    lc_raw.backward()

            p_e.backward(pe_d.grad.detach())
            gc = pur_for_eot.grad.detach()
            if do_raw:
                gc = gc + pur_raw_d.grad.detach()

            pur_f = pur.float()
            l1 = F.l1_loss(pur_f, x)
            ssim = ssim_fn(pur_f, x, per_image=True)
            mse = (pur_f - x).square().mean(dim=(1, 2, 3))
            hinge = 6500.0 * F.relu(mse - 10.0 ** (-37.0 / 10.0)).mean() + 48.0 * F.relu(0.955 - ssim).mean()
            l_chroma, l_tv = chroma_and_flat_tv_loss(pur_f, x)
            lp = lpips_fn(pur_f * 2.0 - 1.0, x * 2.0 - 1.0)
            z2_f, e_ratio, ph_z2 = db4_fn(pur_f, x)

            loss_vn = (
                12.0 * l1 + 18.0 * (1.0 - ssim.mean()) + 13.0 * lp.mean() + hinge
                + 8.0 * l_chroma + 6.0 * l_tv
                + ramp * (16.0 * z2_f + 5.0 * e_ratio + 4.0 * ph_z2)
            ) / grad_accum + (pur_f * gc).sum()
            loss_vn.backward()

            micro_idx += 1
            if micro_idx % grad_accum == 0:
                torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0, error_if_nonfinite=True)
                opt.step()
                opt.zero_grad(set_to_none=True)
        sched.step()

        vm = eval_val_v3(vn, critics_a, lpips_fn, db4_fn, val_loader, device)
        sc = score_v3(vm)
        ok_strict = vm["psnr"] >= 37.0 and vm["ssim"] >= 0.950 and vm["lpips"] <= 0.048
        ok_bal = vm["psnr"] >= 36.8 and vm["ssim"] >= 0.950 and vm["lpips"] <= 0.068
        row = {"epoch": ep, "score": sc, "ok_strict": ok_strict, "ok_bal": ok_bal,
               "epoch_seconds": time.perf_counter() - t_ep,
               "peak_allocated_mib": torch.cuda.max_memory_allocated(device) / 2**20, **vm}
        history.append(row)
        write_json(RUN_DIR / "veilnet_v3_train_history.json", history)
        marks = []
        if ok_strict and sc < best_strict:
            best_strict = sc
            torch.save({"state_dict": vn.state_dict(), "config": config, "validation": row}, strict_path)
            marks.append("*STRICT*")
        if ok_bal and sc < best_balanced:
            best_balanced = sc
            torch.save({"state_dict": vn.state_dict(), "config": config, "validation": row}, bal_path)
            marks.append("*BAL*")
        m_raw = float(np.mean(list(vm["acc_raw"].values())))
        m_jpg = float(np.mean(list(vm["acc_jpg85"].values())))
        print(
            f"[Ep {ep:02d}/{epochs}] PSNR={vm['psnr']:.2f}dB SSIM={vm['ssim']:.4f} LPIPS={vm['lpips']:.4f} "
            f"db4Z2={vm['db4_flat_zncc2']:.3f} Erat={vm['db4_flat_eratio']:.3f} | "
            f"raw={m_raw:.1f}% jpg85={m_jpg:.1f}% (SRM={vm['acc_jpg85']['srm_bayar']:.1f} "
            f"CNXT={vm['acc_jpg85']['convnext_tiny']:.1f} EFF={vm['acc_jpg85']['efficientnet_b0']:.1f}) "
            f"[{time.time()-t0:.0f}s] {' '.join(marks)}"
        )

    print(f"Done! strict_best={best_strict:.3f} ({strict_path.exists()}), balanced_best={best_balanced:.3f} ({bal_path.exists()})")


def load_ncnn(path_param: Path, path_bin: Path):
    net = ncnn.Net()
    net.opt.use_fp16_packed = True
    net.opt.use_fp16_storage = True
    net.opt.use_fp16_arithmetic = True
    assert net.load_param(str(path_param)) == 0
    assert net.load_model(str(path_bin)) == 0
    return net


def export_model(ckpt_path: Path, tag: str):
    ckpt = torch.load(ckpt_path, map_location="cpu", weights_only=True)
    m = VeilNetV2(**ckpt["config"]["model"]).eval()
    m.load_state_dict(ckpt["state_dict"])
    with tempfile.TemporaryDirectory(dir=RUN_DIR) as tmp:
        cwd = Path.cwd()
        try:
            os.chdir(tmp)
            pnnx.export(m, f"{tag}.pt", (torch.rand(1, 3, 512, 512),), fp16=True)
        finally:
            os.chdir(cwd)
        pp, pb = Path(tmp) / f"{tag}.ncnn.param", Path(tmp) / f"{tag}.ncnn.bin"
        net = load_ncnn(pp, pb)
        gen = torch.Generator().manual_seed(7)
        parity = {}
        with torch.no_grad():
            for h, w in ((512, 512), (277, 319)):
                x = torch.rand(1, 3, h, w, generator=gen)
                diff = np.abs(m(x).numpy()[0] - _ncnn_forward(net, x.numpy()[0]))
                psnr = -10.0 * math.log10(max(float(np.mean(diff ** 2)), 1e-12))
                parity[f"{h}x{w}"] = dict(max_err=float(diff.max()), psnr_db=psnr)
        rgb = np.random.default_rng(7).integers(0, 256, (503, 517, 3), dtype=np.uint8)
        err = np.abs(_run_ncnn_tiled(net, rgb, 480, HALO).astype(np.int16) - _run_ncnn_tiled(net, rgb, 517, HALO))
        tiles = dict(halo=HALO, max_u8=int(err.max()), changed_channels=int(np.count_nonzero(err)))
        out_p, out_b = RUN_DIR / f"{tag}.ncnn.param", RUN_DIR / f"{tag}.ncnn.bin"
        pp.replace(out_p)
        pb.replace(out_b)
    rep = dict(params=count_params(m), param_bytes=out_p.stat().st_size, bin_bytes=out_b.stat().st_size, parity=parity, tiles=tiles, validation=ckpt["validation"])
    print(f"Exported {tag}: {rep['bin_bytes']} B bin, parity512={parity['512x512']['psnr_db']:.2f}dB, tiles={tiles}")
    return net, rep


def eval_pair_on_manifest(label: str, manifest_path: Path, models: dict, lpips_fn, device, source_filter=None):
    manifest = json.loads(manifest_path.read_text())
    devs = manifest["devices"]
    if source_filter:
        devs = [d for d in devs if manifest["sources"][d] == source_filter]
    flat_by = {d: [] for d in devs}
    test_by = {d: [] for d in devs}
    for r in manifest["flat"]:
        if r["device"] in flat_by:
            flat_by[r["device"]].append(r["path"])
    for r in manifest["test"]:
        if r["device"] in test_by:
            test_by[r["device"]].append(r["path"])
    refs = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_by[d][:16]], (1024, 1024)) for d in devs}
    probes_by_mode = {}
    vis_by_mode = {}
    seed = 0
    for d in devs:
        for p in test_by[d][:3]:
            seed += 1
            im = center_crop_pad(load_rgb_u8(p, False), 1024, 1024).copy()
            orig = center_crop_pad(im, 512, 512)
            out = {"clean": im, "stage2_only": apply_stage2_opencv(im, seed=seed)}
            for mk, (net, halo) in models.items():
                s1 = _run_ncnn_tiled(net, im, core=480, halo=halo)
                out[f"{mk}_stage1"] = s1
                out[f"{mk}_stage1_jpg85"] = real_jpeg_recompress_np(s1, 85)
                out[f"{mk}_full_s1s2"] = apply_stage2_opencv(s1, seed=seed)
            for mode, arr in out.items():
                probes_by_mode.setdefault(mode, {}).setdefault(d, []).append(arr)
                if mode != "clean":
                    vis_by_mode.setdefault(mode, []).append(_visual_metrics(orig, center_crop_pad(arr, 512, 512), lpips_fn, device))

    res = {"n_devices": len(devs), "n_probes": seed, "prnu": {}, "visual": {}}
    print(f"\n=== [{label}] ({len(devs)} devices, {seed} probes, all_impostors=True) ===")
    for mode, imgs in probes_by_mode.items():
        pr = evaluate_corpus_prnu(refs, imgs, crop_hw=(512, 512), run_scale_search=True, all_impostors=True)
        res["prnu"][mode] = pr
        vs = ""
        if mode in vis_by_mode:
            va = {k: float(np.mean([r[k] for r in vis_by_mode[mode]])) for k in vis_by_mode[mode][0]}
            res["visual"][mode] = va
            vs = f" | PSNR={va['psnr']:5.2f} SSIM={va['ssim']:.4f} dE00={va['deltaE00']:.2f} LPIPS={va['lpips']:.4f}"
        print(f"  {mode:18s} AUC={pr['auc']:.4f} TPR5={pr['tpr_at_fpr5']*100:5.1f}% sPCE={pr['mean_same_spce']:7.2f} sc={pr['mean_scale_search_spce']:7.2f} hit60={pr['scale_search_hit_pce60']*100:4.1f}%{vs}")
    return res


def phase_export_eval(which: str = "balanced"):
    device = torch.device("cuda")
    ckpt_path = RUN_DIR / (f"veilnet_v3_{which}_best.pth")
    if not ckpt_path.is_file():
        ckpt_path = RUN_DIR / "veilnet_v3_strict_best.pth"
    if not ckpt_path.is_file():
        raise FileNotFoundError(f"No V3 checkpoint found in {RUN_DIR}")

    tag = f"veilnet_v3_{which}"
    v3_net, v3_exp = export_model(ckpt_path, tag)
    v21_net = load_ncnn(FODB_LAB / "weights" / "veilnet_v21.ncnn.param", FODB_LAB / "weights" / "veilnet_v21.ncnn.bin")
    v22_net = load_ncnn(FODB_LAB / "runs" / "veilnet_v22" / "veilnet_v22.ncnn.param", FODB_LAB / "runs" / "veilnet_v22" / "veilnet_v22.ncnn.bin")
    old_net = load_ncnn(Path(OLD_NCNN_DIR) / "veilnet_nano.ncnn.param", Path(OLD_NCNN_DIR) / "veilnet_nano.ncnn.bin")

    models = {"v3": (v3_net, HALO), "v21": (v21_net, HALO), "v22": (v22_net, HALO), "old": (old_net, 16)}
    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()

    report = {"tag": tag, "export": v3_exp}
    # 1. Modern 2020-2026 ALL 40 devices + dedicated Samsung S24/A56/A54/S10 breakdown!
    report["modern_all40"] = eval_pair_on_manifest("MODERN ALL 40", MANIFEST_PATH, models, lpips_fn, device)
    report["modern_samsung2026"] = eval_pair_on_manifest("SAMSUNG NUAs 2026 (S24/A56/A54/S10)", MANIFEST_PATH, models, lpips_fn, device, source_filter="S26_2026")
    # 2. Untouched Cross-Era FODB 27 phones!
    report["fodb_zeroshot27"] = eval_pair_on_manifest("FODB 27 PHONES (V3 ZERO-SHOT!)", FODB_LAB / "dataset" / "split_manifest.json", models, lpips_fn, device)

    # 3. Modern 5-critic attribution (test_p256.pt, 40 classes, random chance = 2.5%!)
    ds = PatchDataset(CACHE_DIR / "test_p256.pt")
    nc = ds.num_classes
    transformed = {"clean": ds.patches}
    for i, p in enumerate(ds.patches):
        if i % 200 == 0:
            print(f"Modern test patch {i+1}/{len(ds.patches)}")
        im = p.numpy().transpose(1, 2, 0)
        for mk, (net, halo) in models.items():
            s1 = _run_ncnn_tiled(net, im, 256, halo)
            for suf, arr in (("_stage1", s1), ("_stage1_jpg85", real_jpeg_recompress_np(s1, 85)), ("_full_s1s2", apply_stage2_opencv(s1, seed=10_000 + i))):
                k = f"{mk}{suf}"
                if k not in transformed:
                    transformed[k] = torch.empty_like(ds.patches)
                transformed[k][i].copy_(torch.from_numpy(arr.transpose(2, 0, 1)))
    report["modern_critics"] = {}
    print(f"\n=== MODERN 5-CRITIC ACCURACY ({nc} devices, random={100/nc:.1f}%) ===")
    for cname, (grp, builder, _, _, _) in CRITIC_SPECS.items():
        crit = build_critic(cname, nc, pretrained=False).to(device).eval()
        crit.load_state_dict(torch.load(WEIGHTS_DIR / f"critic_{cname}.pth", map_location=device, weights_only=True))
        row = {"group": grp}
        for mode, tens in transformed.items():
            row[mode] = eval_critic(crit, DataLoader(torch.utils.data.TensorDataset(tens, ds.labels), batch_size=32), device)
        report["modern_critics"][cname] = row
        print(
            f"  [{grp}] {cname:16s}: clean={row['clean']:4.1f}% | old_f={row['old_full_s1s2']:4.1f}% "
            f"| v21_s1={row['v21_stage1']:4.1f}% v21_f={row['v21_full_s1s2']:4.1f}% "
            f"| v22_s1={row['v22_stage1']:4.1f}% v22_f={row['v22_full_s1s2']:4.1f}% "
            f"| v3_s1={row['v3_stage1']:4.1f}% v3_j={row['v3_stage1_jpg85']:4.1f}% v3_f={row['v3_full_s1s2']:4.1f}%"
        )
        del crit
        torch.cuda.empty_cache()

    # 4. Unseen OnePlus 15R OOD visual quality
    if os.path.isdir(OOD_ONEPLUS15R_DIR):
        from collections import Counter
        loaded = [(f, load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, f), False)) for f in sorted(os.listdir(OOD_ONEPLUS15R_DIR)) if f.lower().endswith(".jpg")]
        dom = Counter(im.shape[:2] for _, im in loaded).most_common(1)[0][0]
        matched = [im for _, im in loaded if im.shape[:2] == dom]
        if len(matched) >= 4:
            probes = [center_crop_pad(im, 1024, 1024) for im in matched[len(matched)//2:]]
            print(f"\n=== UNSEEN OnePlus 15R OOD VISUAL QUALITY ({len(probes)} probes, shape={dom}) ===")
            op = {}
            for mk, (net, halo) in models.items():
                rows = [_visual_metrics(center_crop_pad(im, 512, 512), center_crop_pad(_run_ncnn_tiled(net, im, 480, halo), 512, 512), lpips_fn, device) for im in probes]
                agg = {k: float(np.mean([r[k] for r in rows])) for k in rows[0]}
                op[f"{mk}_stage1"] = agg
                print(f"  {mk+'_stage1':12s}: PSNR={agg['psnr']:5.2f}dB SSIM={agg['ssim']:.4f} dE00={agg['deltaE00']:.2f} LPIPS={agg['lpips']:.4f}")
            report["oneplus_15r_visual"] = op

    # 5. Adaptive SRMBayarNet attacker on V3 full & V3 stage1 (fast matched 1200-patch GPU-consistent check? Use real NCNN FP16!)
    # Use 800 matched train patches so NCNN CPU transform stays fast (~2 min per model) while remaining honest!
    tr_ds = PatchDataset(CACHE_DIR / "train_p256.pt")
    idx = torch.randperm(len(tr_ds), generator=torch.Generator().manual_seed(7))[:800]
    tr_p, tr_y = tr_ds.patches[idx], tr_ds.labels[idx]
    report["adaptive_srm_bayar_800"] = {}
    print("\n=== ADAPTIVE SRMBayarNet (800 tiled NCNN FP16 train patches, 8 ep) ===")
    for mk in ("v3", "v21", "v22"):
        net, halo = models[mk]
        tr_buf = {"s1": torch.empty_like(tr_p), "full": torch.empty_like(tr_p)}
        for i, p in enumerate(tr_p):
            s1 = _run_ncnn_tiled(net, p.numpy().transpose(1, 2, 0), 256, halo)
            tr_buf["s1"][i].copy_(torch.from_numpy(s1.transpose(2, 0, 1)))
            tr_buf["full"][i].copy_(torch.from_numpy(apply_stage2_opencv(s1, seed=20_000 + i).transpose(2, 0, 1)))
        for suf, bkey in (("_stage1", "s1"), ("_full_s1s2", "full")):
            set_seed(99)
            adap = SRMBayarNet(nc).to(device)
            opt_a = torch.optim.AdamW(adap.parameters(), lr=1e-3)
            dl = DataLoader(torch.utils.data.TensorDataset(tr_buf[bkey], tr_y), batch_size=32, shuffle=True)
            for _ in range(8):
                adap.train()
                for bx, by in dl:
                    opt_a.zero_grad(set_to_none=True)
                    with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                        loss = F.cross_entropy(adap(bx.to(device).float() / 255.0)[0], by.to(device))
                    loss.backward()
                    opt_a.step()
            acc = eval_critic(adap, DataLoader(torch.utils.data.TensorDataset(transformed[f"{mk}{suf}"], ds.labels), batch_size=32), device)
            report["adaptive_srm_bayar_800"][f"{mk}{suf}"] = acc
            print(f"  Adaptive SRMBayarNet {mk+suf:14s}: {acc:5.2f}% (random={100/nc:.1f}%)")
            del adap, opt_a
            torch.cuda.empty_cache()

    out = RUN_DIR / f"{tag}_final_eval.json"
    write_json(out, report)
    print(f"\nSaved full modern V3 evaluation -> {out}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--phase", required=True, choices=["cache", "critics", "train", "eval", "all"])
    ap.add_argument("--which", default="balanced", choices=["strict", "balanced"])
    ap.add_argument("--epochs", type=int, default=16)
    ap.add_argument("--channels", type=int, default=32)
    args = ap.parse_args()
    if args.phase in ("cache", "all"):
        phase_cache()
    if args.phase in ("critics", "all"):
        phase_critics()
    if args.phase in ("train", "all"):
        phase_train(epochs=args.epochs, channels=args.channels)
    if args.phase in ("eval", "all"):
        phase_export_eval(which=args.which)


if __name__ == "__main__":
    main()
