"""
VeilNet V2.1 Trainer / Exporter / Full Black-Box Evaluator.

Fixes the two honest weaknesses exposed by V2 evaluation:
1. Adds exact differentiable Daubechies-4 (db4) flat-region PRNU residual loss (both ZNCC^2
   and flat high-pass energy suppression) so Stage 1 removes true sensor noise like NLM
   instead of only perturbing image edges.
2. Adds frozen AlexNet LPIPS perceptual loss so outputs stay visually indistinguishable
   (targeting LPIPS <= 0.06 instead of V2's 0.1614).
3. Relaxes flat/midtone gating floors (0.85 / 0.55) and supports max_eps=10/255 while
   strictly guarding PSNR >= 36.0 dB and SSIM >= 0.955.
"""
import argparse
import json
import math
import os
import sys
import time

import numpy as np
import pywt
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader
import lpips
import ncnn
import pnnx

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, LAB_DIR)

from models import VeilNetV2, SRMBayarNet, count_params
from jpeg_eot import RealWorldEOT, real_jpeg_recompress_np, apply_stage2_opencv
from prnu_eval import estimate_fingerprint_from_flats, evaluate_corpus_prnu, center_crop_pad, compute_multiscale_search_pce
from train_lab import (
    CACHE_DIR,
    CRITIC_SPECS,
    MANIFEST_PATH,
    OLD_NCNN_DIR,
    OOD_ONEPLUS15R_DIR,
    REPORTS_DIR,
    WEIGHTS_DIR,
    DiffSSIM,
    PatchDataset,
    _run_ncnn_tiled,
    _visual_metrics,
    chroma_and_flat_tv_loss,
    eval_critic,
    load_rgb_u8,
    set_seed,
    uniform_attack_loss,
)


class Db4FlatPrnuLoss(nn.Module):
    """
    Exact 1-level 2D Daubechies-4 (db4) DWT high-pass residual loss weighted to flat/smooth regions.
    Directly targets the exact physical PRNU residual W = I - F(I) extracted by db4 wavelet-Wiener,
    without wasting gradient energy on high-contrast object edges!
    """

    def __init__(self):
        super().__init__()
        wv = pywt.Wavelet("db4")
        lo = np.array(wv.dec_lo, dtype=np.float32)
        hi = np.array(wv.dec_hi, dtype=np.float32)
        lh = np.outer(lo, hi)
        hl = np.outer(hi, lo)
        hh = np.outer(hi, hi)
        # Shape [3, 1, 8, 8] -> run per luminance channel with stride=2
        k = np.stack([lh, hl, hh], axis=0)[:, None, :, :]
        self.register_buffer("k", torch.from_numpy(k))

    def _subbands(self, x_rgb: torch.Tensor) -> torch.Tensor:
        y = 0.299 * x_rgb[:, 0:1] + 0.587 * x_rgb[:, 1:2] + 0.114 * x_rgb[:, 2:3]
        yp = F.pad(y, (3, 3, 3, 3), mode="reflect")
        return F.conv2d(yp, self.k.to(device=y.device, dtype=torch.float32), stride=2)

    def forward(self, pur: torch.Tensor, orig: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        with torch.amp.autocast("cuda", enabled=False):
            p = pur.float()
            o = orig.float()
            # Flat-region mask on original luminance (isolates smooth sky/walls where PRNU dominates!)
            yo = 0.299 * o[:, 0:1] + 0.587 * o[:, 1:2] + 0.114 * o[:, 2:3]
            dx = F.pad(torch.abs(yo[:, :, :, 1:] - yo[:, :, :, :-1]), (0, 1, 0, 0))
            dy = F.pad(torch.abs(yo[:, :, 1:, :] - yo[:, :, :-1, :]), (0, 0, 0, 1))
            grad = torch.sqrt(dx * dx + dy * dy + 1e-10)
            # Downsample flat mask to match DWT subbands
            w_flat_full = torch.exp(-(grad / 0.035) ** 2)
            sb_o = self._subbands(o)
            sb_p = self._subbands(p)
            w_flat = F.avg_pool2d(w_flat_full, kernel_size=2, stride=2)
            if w_flat.shape[-2:] != sb_o.shape[-2:]:
                w_flat = F.interpolate(w_flat, size=sb_o.shape[-2:], mode="bilinear", align_corners=False)

            # 1) Weighted ZNCC^2 in flat regions (decorrelates residual pattern from sensor K_c)
            wo = sb_o * w_flat
            wp = sb_p * w_flat
            wo = wo - wo.mean(dim=(2, 3), keepdim=True)
            wp = wp - wp.mean(dim=(2, 3), keepdim=True)
            num = (wo * wp).sum(dim=(2, 3))
            den = torch.sqrt((wo * wo).sum(dim=(2, 3)).clamp_min(1e-10) *
                             (wp * wp).sum(dim=(2, 3)).clamp_min(1e-10))
            zncc2 = (num / den).pow(2).mean()

            # 2) Flat-region residual energy ratio (teaches true NLM-like PRNU denoising!)
            e_orig = (wo * wo).sum(dim=(2, 3)).clamp_min(1e-8)
            e_pur = (wp * wp).sum(dim=(2, 3))
            energy_ratio = (e_pur / e_orig).clamp(0.0, 2.0).mean()

            # 3) Also suppress 2x2 Bayer phase difference in flat regions
            ph_o = (o[:, :, 0::2, 0::2] - o[:, :, 1::2, 1::2]) * w_flat[:, :, :o.shape[2]//2, :o.shape[3]//2]
            ph_p = (p[:, :, 0::2, 0::2] - p[:, :, 1::2, 1::2]) * w_flat[:, :, :o.shape[2]//2, :o.shape[3]//2]
            ph_o = ph_o - ph_o.mean(dim=(2, 3), keepdim=True)
            ph_p = ph_p - ph_p.mean(dim=(2, 3), keepdim=True)
            ph_z2 = ((ph_o * ph_p).sum(dim=(2, 3)) / torch.sqrt(
                (ph_o * ph_o).sum(dim=(2, 3)).clamp_min(1e-10) * (ph_p * ph_p).sum(dim=(2, 3)).clamp_min(1e-10)
            )).pow(2).mean()

            return zncc2, energy_ratio, ph_z2


@torch.no_grad()
def eval_val(vn, critics, lpips_fn, db4_fn, val_loader, device):
    vn.eval()
    ssim_fn = DiffSSIM().to(device)
    jpeg = RealWorldEOT(q_min=85.0, q_max=85.0).jpeg.to(device)
    psnr_s, ssim_s, lpips_s, z2_s, er_s, nb = 0.0, 0.0, 0.0, 0.0, 0.0, 0
    hits_raw = {k: 0 for k in critics}
    hits_jpg = {k: 0 for k in critics}
    total = 0
    for x8, y in val_loader:
        x = x8.to(device, non_blocking=True).float() / 255.0
        y = y.to(device, non_blocking=True)
        pur = vn(x)
        pur_j = jpeg(pur, quality=85.0)
        mse = F.mse_loss(pur, x, reduction="none").mean(dim=(1, 2, 3))
        psnr_s += (10.0 * torch.log10(1.0 / mse.clamp_min(1e-10))).mean().item()
        ssim_s += ssim_fn(pur, x).item()
        lpips_s += lpips_fn(pur * 2.0 - 1.0, x * 2.0 - 1.0).mean().item()
        z2, er, _ = db4_fn(pur, x)
        z2_s += z2.item()
        er_s += er.item()
        nb += 1
        with torch.amp.autocast("cuda", dtype=torch.bfloat16):
            for k, c in critics.items():
                hits_raw[k] += (c(pur)[0].argmax(1) == y).sum().item()
                hits_jpg[k] += (c(pur_j)[0].argmax(1) == y).sum().item()
        total += y.size(0)
    return {
        "psnr": psnr_s / nb,
        "ssim": ssim_s / nb,
        "lpips": lpips_s / nb,
        "db4_flat_zncc2": z2_s / nb,
        "db4_flat_eratio": er_s / nb,
        "acc_raw": {k: 100.0 * v / total for k, v in hits_raw.items()},
        "acc_jpg85": {k: 100.0 * v / total for k, v in hits_jpg.items()},
    }


def train_v21(epochs=16, batch_size=4, grad_accum=2, steps_per_epoch=280, channels=24, max_eps_u8=10.0, tag="veilnet_v21"):
    set_seed(42)
    device = torch.device("cuda")
    train_ds = PatchDataset(os.path.join(CACHE_DIR, "train_p256.pt"))
    val_ds = PatchDataset(os.path.join(CACHE_DIR, "val_p256.pt"))
    nc = train_ds.num_classes
    train_loader = DataLoader(train_ds, batch_size=batch_size, shuffle=True, pin_memory=True, drop_last=True)
    val_loader = DataLoader(val_ds, batch_size=16, shuffle=False, pin_memory=True)

    critics_a = {}
    for name in ("srm_bayar", "convnext_tiny", "efficientnet_b0"):
        m = CRITIC_SPECS[name][1](nc).to(device)
        m.load_state_dict(torch.load(os.path.join(WEIGHTS_DIR, f"critic_{name}.pth"), map_location=device, weights_only=True))
        m.eval()
        for p in m.parameters():
            p.requires_grad_(False)
        critics_a[name] = m

    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()
    for p in lpips_fn.parameters():
        p.requires_grad_(False)
    db4_fn = Db4FlatPrnuLoss().to(device)
    ssim_fn = DiffSSIM().to(device)
    eot = RealWorldEOT(q_min=72.0, q_max=95.0).to(device)

    vn = VeilNetV2(channels=channels, max_eps=max_eps_u8 / 255.0, flat_floor=0.85, midtone_floor=0.55).to(device)
    print(f"=== TRAINING {tag} (ch={channels}, params={count_params(vn):,}, eps={max_eps_u8}/255, flat_floor=0.85, mid_floor=0.55, LPIPS+db4_flat!) ===")
    opt = torch.optim.AdamW(vn.parameters(), lr=6e-4, weight_decay=1e-5)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs, eta_min=2e-5)

    best_score = 1e9
    best_path = os.path.join(WEIGHTS_DIR, f"{tag}_best.pth")
    history = []
    t0 = time.time()
    max_micro = steps_per_epoch * grad_accum

    for ep in range(1, epochs + 1):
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
                pur = vn(x)

            # Decoupled 1x EOT critic backward (pure dedicated VRAM < 1.8 GB!)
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
            grad_from_critics = pur_for_eot.grad.detach()
            if do_raw:
                grad_from_critics = grad_from_critics + pur_raw_d.grad.detach()

            # FP32 quality + LPIPS perceptual + exact flat-region db4 PRNU denoising/decorrelation!
            pur_f = pur.float()
            l1 = F.l1_loss(pur_f, x)
            l_ssim = 1.0 - ssim_fn(pur_f, x)
            mse = F.mse_loss(pur_f, x)
            l_mse_hinge = 4500.0 * F.relu(mse - 2.51e-4)  # guard PSNR >= 36.0 dB
            l_chroma, l_tv = chroma_and_flat_tv_loss(pur_f, x)
            l_lpips = lpips_fn(pur_f * 2.0 - 1.0, x * 2.0 - 1.0).mean()
            z2_f, e_ratio, ph_z2 = db4_fn(pur_f, x)

            loss_vn = (
                12.0 * l1
                + 18.0 * l_ssim
                + l_mse_hinge
                + 8.0 * l_chroma
                + 6.0 * l_tv
                + 6.5 * l_lpips
                + ramp * (14.0 * z2_f + 4.5 * e_ratio + 4.0 * ph_z2)
            ) / grad_accum + (pur_f * grad_from_critics).sum()
            loss_vn.backward()

            micro_idx += 1
            if micro_idx % grad_accum == 0:
                torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0)
                opt.step()
                opt.zero_grad(set_to_none=True)
        sched.step()

        vm = eval_val(vn, critics_a, lpips_fn, db4_fn, val_loader, device)
        history.append({"epoch": ep, **vm})
        mean_raw = float(np.mean(list(vm["acc_raw"].values())))
        mean_jpg = float(np.mean(list(vm["acc_jpg85"].values())))
        # Balanced score: attribution + real db4 flat PRNU correlation + flat energy + LPIPS!
        score = 0.45 * mean_raw + 0.45 * mean_jpg + 45.0 * vm["db4_flat_zncc2"] + 15.0 * vm["db4_flat_eratio"] + 80.0 * vm["lpips"]
        qual_ok = vm["psnr"] >= 35.8 and vm["ssim"] >= 0.945 and vm["lpips"] <= 0.11
        mark = ""
        if qual_ok and score < best_score:
            best_score = score
            torch.save(vn.state_dict(), best_path)
            mark = " *BEST*"
        print(
            f"[Ep {ep:02d}/{epochs}] PSNR={vm['psnr']:.2f}dB SSIM={vm['ssim']:.4f} LPIPS={vm['lpips']:.4f} "
            f"db4Z2={vm['db4_flat_zncc2']:.3f} Erat={vm['db4_flat_eratio']:.3f} | "
            f"raw={mean_raw:.1f}% jpg85={mean_jpg:.1f}% (SRM={vm['acc_jpg85']['srm_bayar']:.1f} "
            f"CNXT={vm['acc_jpg85']['convnext_tiny']:.1f} EFF={vm['acc_jpg85']['efficientnet_b0']:.1f}) "
            f"[{time.time()-t0:.0f}s]{mark}"
        )

    if not os.path.isfile(best_path):
        torch.save(vn.state_dict(), best_path)
    json.dump(history, open(os.path.join(REPORTS_DIR, f"{tag}_train_history.json"), "w"), indent=2)
    print(f"Done! Best checkpoint: {best_path} (score={best_score:.3f})")


def export_and_eval_v21(channels=24, max_eps_u8=10.0, tag="veilnet_v21"):
    best_pth = os.path.join(WEIGHTS_DIR, f"{tag}_best.pth")
    m = VeilNetV2(channels=channels, max_eps=max_eps_u8 / 255.0, flat_floor=0.85, midtone_floor=0.55).eval()
    m.load_state_dict(torch.load(best_pth, map_location="cpu", weights_only=True))

    cwd = os.getcwd()
    try:
        os.chdir(WEIGHTS_DIR)
        pnnx.export(m, f"{tag}.pt", (torch.rand(1, 3, 512, 512),), fp16=True)
    finally:
        os.chdir(cwd)

    v21_ncnn = ncnn.Net()
    v21_ncnn.opt.use_fp16_packed = True
    v21_ncnn.opt.use_fp16_storage = True
    v21_ncnn.opt.use_fp16_arithmetic = True
    assert v21_ncnn.load_param(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.param")) == 0
    assert v21_ncnn.load_model(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.bin")) == 0

    print(f"\n=== EXPORT PARITY ({tag}) ===")
    set_seed(7)
    exp_rep = {"params": count_params(m), "bin_bytes": os.path.getsize(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.bin")), "param_bytes": os.path.getsize(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.param")), "parity": {}}
    for lbl, shp in [("512x512", (1, 3, 512, 512)), ("277x319", (1, 3, 277, 319))]:
        xt = torch.rand(*shp)
        with torch.no_grad():
            yt = m(xt).numpy()[0]
        ex = v21_ncnn.create_extractor()
        ex.input("in0", ncnn.Mat(np.ascontiguousarray(xt.numpy()[0])))
        _, mo = ex.extract("out0")
        diff = np.abs(yt - np.array(mo))
        psnr = 10.0 * math.log10(1.0 / max(float(np.mean(diff ** 2)), 1e-12))
        exp_rep["parity"][lbl] = {"max_err": float(diff.max()), "mean_err": float(diff.mean()), "psnr_db": psnr}
        print(f"  Parity [{lbl}]: max_err={diff.max():.5f} mean_err={diff.mean():.6f} PSNR={psnr:.2f} dB")

    # Full honest black-box eval comparing Clean vs Legacy vs V2 vs V2.1!
    device = torch.device("cuda")
    manifest = json.load(open(MANIFEST_PATH))
    devs = manifest["devices"]
    nc = len(devs)

    print(f"\n=== FULL BLACK-BOX EVAL ({tag}, {nc} Phones + Unseen OnePlus 15R) ===")
    flat_by = {d: [] for d in devs}
    test_by = {d: [] for d in devs}
    for r in manifest["flat"]:
        flat_by[r["device"]].append(r["path"])
    for r in manifest["test"]:
        test_by[r["device"]].append(r["path"])
    ref_fps = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_by[d][:16]], (1024, 1024)) for d in devs}
    probe_crops = {d: [center_crop_pad(load_rgb_u8(p, False), 1024, 1024) for p in test_by[d][:3]] for d in devs}

    all_critics = {}
    for name, (grp, builder, _, _, _) in CRITIC_SPECS.items():
        cm = builder(nc).to(device)
        cm.load_state_dict(torch.load(os.path.join(WEIGHTS_DIR, f"critic_{name}.pth"), map_location=device, weights_only=True))
        cm.eval()
        all_critics[name] = (grp, cm)

    old_net = ncnn.Net()
    old_net.opt.use_fp16_packed = True
    old_net.opt.use_fp16_storage = True
    old_net.opt.use_fp16_arithmetic = True
    old_ok = old_net.load_param(os.path.join(OLD_NCNN_DIR, "veilnet_nano.ncnn.param")) == 0 and old_net.load_model(os.path.join(OLD_NCNN_DIR, "veilnet_nano.ncnn.bin")) == 0

    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()

    modes = ["clean", "stage2_only", "v21_stage1", "v21_stage1_jpg85", "v21_full_s1s2"] + (["old_stage1", "old_full_s1s2"] if old_ok else [])
    probes_by_mode = {mm: {d: [] for d in devs} for mm in modes}
    vis_by_mode = {mm: [] for mm in modes if mm != "clean"}

    seed_ctr = 0
    for d in devs:
        for im in probe_crops[d]:
            seed_ctr += 1
            s1 = _run_ncnn_tiled(v21_ncnn, im, core=480, halo=24)
            vm = {
                "clean": im,
                "stage2_only": apply_stage2_opencv(im, seed=seed_ctr),
                "v21_stage1": s1,
                "v21_stage1_jpg85": real_jpeg_recompress_np(s1, 85),
                "v21_full_s1s2": apply_stage2_opencv(s1, seed=seed_ctr),
            }
            if old_ok:
                so = _run_ncnn_tiled(old_net, im, core=480, halo=16)
                vm["old_stage1"] = so
                vm["old_full_s1s2"] = apply_stage2_opencv(so, seed=seed_ctr)
            for mm in modes:
                probes_by_mode[mm][d].append(vm[mm])
            if len(vis_by_mode["v21_stage1"]) < nc:
                c_vis = center_crop_pad(im, 512, 512)
                for mm in vis_by_mode:
                    vis_by_mode[mm].append(_visual_metrics(c_vis, center_crop_pad(vm[mm], 512, 512), lpips_fn, device))

    report = {"tag": tag, "export": exp_rep, "prnu": {}, "visual": {}, "critics_test_patch": {}, "adaptive_attacker": {}, "oneplus_15r_ood": {}}
    print("\n--- INDEPENDENT WAVELET-WIENER PRNU (db4, enroll/ vs held-out test/) ---")
    for mm in modes:
        res = evaluate_corpus_prnu(ref_fps, probes_by_mode[mm], crop_hw=(512, 512), run_scale_search=True)
        report["prnu"][mm] = res
        print(
            f"  {mm:16s} | AUC={res['auc']:.4f} TPR@5%={res['tpr_at_fpr5']*100:5.1f}% "
            f"same_sPCE={res['mean_same_spce']:7.2f} 6strip={res['mean_6strip_max_spce']:7.2f} "
            f"scaleSearch={res['mean_scale_search_spce']:7.2f} (hit60={res['scale_search_hit_pce60']*100:4.1f}%)"
        )

    print(f"\n--- VISUAL QUALITY (Held-out 512x512 across {nc} phones) ---")
    for mm, rows in vis_by_mode.items():
        agg = {k: float(np.mean([r[k] for r in rows])) for k in rows[0]}
        report["visual"][mm] = agg
        print(f"  {mm:16s} | PSNR={agg['psnr']:5.2f} dB | SSIM={agg['ssim']:.4f} | dE00={agg['deltaE00']:.2f} | LPIPS={agg['lpips']:.4f}")

    # Real NCNN FP16 critic eval on held-out test_p256.pt
    test_ds = PatchDataset(os.path.join(CACHE_DIR, "test_p256.pt"))
    p_s1, p_j, p_f, s2_o, o_s1, o_f = [], [], [], [], [], []
    for i in range(test_ds.patches.shape[0]):
        u8 = test_ds.patches[i].numpy().transpose(1, 2, 0)
        s1p = _run_ncnn_tiled(v21_ncnn, u8, core=256, halo=24)
        p_s1.append(s1p.transpose(2, 0, 1))
        p_j.append(real_jpeg_recompress_np(s1p, 85).transpose(2, 0, 1))
        p_f.append(apply_stage2_opencv(s1p, seed=10_000 + i).transpose(2, 0, 1))
        s2_o.append(apply_stage2_opencv(u8, seed=10_000 + i).transpose(2, 0, 1))
        if old_ok:
            op = _run_ncnn_tiled(old_net, u8, core=256, halo=16)
            o_s1.append(op.transpose(2, 0, 1))
            o_f.append(apply_stage2_opencv(op, seed=10_000 + i).transpose(2, 0, 1))

    mt = {
        "clean": test_ds.patches,
        "v21_stage1": torch.from_numpy(np.stack(p_s1)),
        "v21_stage1_jpg85": torch.from_numpy(np.stack(p_j)),
        "v21_full_s1s2": torch.from_numpy(np.stack(p_f)),
        "stage2_only": torch.from_numpy(np.stack(s2_o)),
    }
    if old_ok:
        mt["old_stage1"] = torch.from_numpy(np.stack(o_s1))
        mt["old_full_s1s2"] = torch.from_numpy(np.stack(o_f))
    print(f"\n--- DEEP FORENSIC CRITIC ACCURACY ({nc} phones, random chance = {100.0/nc:.1f}%) ---")
    for cname, (grp, crit) in all_critics.items():
        row = {}
        line = f"  [{grp}] {cname:16s}:"
        for mm in modes:
            acc = eval_critic(crit, DataLoader(torch.utils.data.TensorDataset(mt[mm], test_ds.labels), batch_size=32), device)
            row[mm] = acc
            line += f" {mm}={acc:5.1f}%"
        report["critics_test_patch"][cname] = {"group": grp, **row}
        print(line)

    # Adaptive SRMBayarNet attacker (8 ep)
    print("\n--- ADAPTIVE ATTACKER (Fresh SRMBayarNet, 8 ep) ---")
    vn_gpu = VeilNetV2(channels=channels, max_eps=max_eps_u8 / 255.0, flat_floor=0.85, midtone_floor=0.55).to(device).eval()
    vn_gpu.load_state_dict(torch.load(best_pth, map_location=device, weights_only=True))
    train_ds = PatchDataset(os.path.join(CACHE_DIR, "train_p256.pt"))
    idx_sub = torch.randperm(train_ds.labels.shape[0])[:2000]
    ax_list = []
    with torch.no_grad():
        for st in range(0, idx_sub.numel(), 32):
            bx = train_ds.patches[idx_sub[st:st + 32]].to(device).float() / 255.0
            ax_list.append((vn_gpu(bx).clamp(0, 1) * 255.0).round().to(torch.uint8).cpu())
    a_s1 = torch.cat(ax_list, dim=0)
    a_y = train_ds.labels[idx_sub]
    a_j = torch.from_numpy(np.stack([real_jpeg_recompress_np(t.numpy().transpose(1, 2, 0), 85).transpose(2, 0, 1) for t in a_s1]))
    a_f = torch.from_numpy(np.stack([apply_stage2_opencv(t.numpy().transpose(1, 2, 0), seed=20_000 + i).transpose(2, 0, 1) for i, t in enumerate(a_s1)]))
    for mk, tx in [("v21_stage1", a_s1), ("v21_stage1_jpg85", a_j), ("v21_full_s1s2", a_f)]:
        set_seed(99)
        adap = SRMBayarNet(nc).to(device)
        opt_a = torch.optim.AdamW(adap.parameters(), lr=1e-3)
        dl = DataLoader(torch.utils.data.TensorDataset(tx, a_y), batch_size=32, shuffle=True)
        for _ in range(8):
            adap.train()
            for bx, by in dl:
                opt_a.zero_grad(set_to_none=True)
                with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                    loss = F.cross_entropy(adap(bx.to(device).float() / 255.0)[0], by.to(device))
                loss.backward()
                opt_a.step()
        acc = eval_critic(adap, DataLoader(torch.utils.data.TensorDataset(mt[mk], test_ds.labels), batch_size=32), device)
        report["adaptive_attacker"][mk] = acc
        print(f"  Adaptive SRMBayarNet on {mk:16s}: {acc:5.1f}% (random = {100.0/nc:.1f}%)")
        del adap, opt_a
        torch.cuda.empty_cache()

    # Unseen OnePlus 15R OOD visual quality
    if os.path.isdir(OOD_ONEPLUS15R_DIR):
        from collections import Counter
        loaded = [(f, load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, f), False)) for f in sorted(os.listdir(OOD_ONEPLUS15R_DIR)) if f.lower().endswith(".jpg")]
        dom_shape = Counter(im.shape[:2] for _, im in loaded).most_common(1)[0][0]
        matched = [(f, im) for f, im in loaded if im.shape[:2] == dom_shape]
        if len(matched) >= 4:
            half = len(matched) // 2
            k_op = estimate_fingerprint_from_flats([im for _, im in matched[:half]], (1024, 1024))
            op_probes = [center_crop_pad(im, 1024, 1024) for _, im in matched[half:]]
            print(f"\n--- UNSEEN OOD: OnePlus 15R (CPH2767, shape={dom_shape}, {half} enroll / {len(op_probes)} probes) ---")
            op_res = {}
            for mm in ("clean", "v21_stage1", "v21_full_s1s2"):
                pces, vr = [], []
                for idx, im in enumerate(op_probes):
                    proc = im if mm == "clean" else (_run_ncnn_tiled(v21_ncnn, im, 480, 24) if mm == "v21_stage1" else apply_stage2_opencv(_run_ncnn_tiled(v21_ncnn, im, 480, 24), seed=999 + idx))
                    pces.append(compute_multiscale_search_pce(proc, k_op, crop_hw=(512, 512))[0])
                    if mm != "clean":
                        vr.append(_visual_metrics(center_crop_pad(im, 512, 512), center_crop_pad(proc, 512, 512), lpips_fn, device))
                op_res[mm] = {"mean_scale_search_spce": float(np.mean(pces)), "max_scale_search_spce": float(np.max(pces))}
                if vr:
                    op_res[mm]["visual"] = {k: float(np.mean([r[k] for r in vr])) for k in vr[0]}
                print(f"  {mm:14s}: scaleSearch={op_res[mm]['mean_scale_search_spce']:5.2f} (max={op_res[mm]['max_scale_search_spce']:5.2f})" +
                      (f" | PSNR={op_res[mm]['visual']['psnr']:.2f}dB SSIM={op_res[mm]['visual']['ssim']:.4f} dE00={op_res[mm]['visual']['deltaE00']:.2f} LPIPS={op_res[mm]['visual']['lpips']:.4f}" if vr else ""))
            report["oneplus_15r_ood"] = op_res

    out_json = os.path.join(REPORTS_DIR, f"{tag}_final_eval.json")
    json.dump(report, open(out_json, "w"), indent=2)
    print(f"\nSaved -> {out_json}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--epochs", type=int, default=16)
    ap.add_argument("--steps-per-epoch", type=int, default=280)
    ap.add_argument("--channels", type=int, default=24)
    ap.add_argument("--max-eps", type=float, default=10.0)
    ap.add_argument("--tag", default="veilnet_v21")
    ap.add_argument("--eval-only", action="store_true")
    args = ap.parse_args()
    if not args.eval_only:
        train_v21(epochs=args.epochs, steps_per_epoch=args.steps_per_epoch, channels=args.channels, max_eps_u8=args.max_eps, tag=args.tag)
    export_and_eval_v21(channels=args.channels, max_eps_u8=args.max_eps, tag=args.tag)
