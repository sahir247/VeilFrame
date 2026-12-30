"""
Step 2: VeilNet V3.1 Modern Training Pipeline (Stage-2-in-the-loop EOT + DCT Spectral Critic + Multi-Epoch Pareto Selection).

Fixes V3's exact diagnosed bottlenecks:
1. Adds ModernStage2EOT (asymmetric scale, mild rotation, smooth radial k1, chroma blur, S-curve, color twist, DiffJPEG)
   so Stage 1 invests its +/-8/255 budget into cues that survive our zero-squiggle smooth Stage 2.
2. Adds DctSpectralCritic (8x8 block-DCT + high-pass residual ConvNet, zero downloads) to Ensemble A
   for frequency-domain & periodic-NUA diversity alongside SRMBayarNet + ConvNeXt-Tiny + EfficientNet-B0.
3. Fixes Epoch-1 AlexNet-LPIPS trap: tracks BOTH raw LPIPS and post-JPEG delta-LPIPS(jpeg85(pur), jpeg85(x)),
   and saves checkpoints at Ep 1, 3, 6, 9, 12 (+ best_pareto) with PNG visual strips for real human selection!
"""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import random
import sys
import tempfile
import time

import cv2
import lpips
import ncnn
import numpy as np
import pnnx
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader
from sklearn.metrics import roc_auc_score

LAB_DIR = Path(__file__).resolve().parent
REPO_ROOT = LAB_DIR.parent.parent
sys.path.insert(0, str(REPO_ROOT / "training" / "veilnet_v2"))

from models import VeilNetV2, SRMBayarNet, count_params
from jpeg_eot import DiffJpeg420, _dct_matrix, real_jpeg_recompress_np
from prnu_eval import center_crop_pad, compute_signed_pce, estimate_fingerprint_from_flats, extract_prnu_residual
from train_lab import (
    CRITIC_SPECS,
    OOD_ONEPLUS15R_DIR,
    DiffSSIM,
    PatchDataset,
    _ncnn_forward,
    _run_ncnn_tiled,
    _visual_metrics,
    chroma_and_flat_tv_loss,
    eval_critic,
    load_rgb_u8,
    set_seed,
    uniform_attack_loss,
)
from train_v3_modern import Db4MultiLevelFlatPrnuLoss, HALO, MANIFEST_PATH, CACHE_DIR, WEIGHTS_DIR, FODB_LAB, build_critic, stage1_v3, write_json
from bench_stage2_smooth import apply_smooth_s2
from bench_stage2_upgrades import compute_affine_search_pce, compute_local_block_max_pce, compute_wide_scale_search, load_ncnn

RUN_DIR = LAB_DIR / "runs" / "veilnet_v31"
CROP_DIR = RUN_DIR / "crops"
RUN_DIR.mkdir(parents=True, exist_ok=True)
CROP_DIR.mkdir(parents=True, exist_ok=True)

# Verified zero-squiggle winner from bench_stage2_smooth.py (curv=0.0012 vs legacy 0.0122, Samsung s512 83.5 -> 1.7!)
WINNING_S2_CFG = dict(
    s_lo=0.974, s_hi=0.992, min_gap=0.007, rot_deg=0.30,
    k1_lo=0.012, k1_hi=0.024, rms=3.2, grid_n=12, strain_cap=0.045, twist_eps=0.0012,
)
LEGACY_S2_CFG = dict(legacy=True)


class DctSpectralCritic(nn.Module):
    """
    Structurally distinct frequency-domain forensic critic:
    - 8x8 block-DCT on RGB high-pass luminance residuals (captures CFA, JPEG, and diagonal NUA harmonics!)
    - Global shifted FFT log-magnitude map (captures periodic Samsung S24/A54/A56 diagonal spikes directly!)
    """

    def __init__(self, num_classes: int):
        super().__init__()
        self.register_buffer("dct", torch.from_numpy(_dct_matrix(8)))
        # 5x5 Gaussian kernel for high-pass residual extraction
        g1 = torch.exp(-((torch.arange(5, dtype=torch.float32) - 2.0) ** 2) / (2.0 * 1.0 ** 2))
        g1 = g1 / g1.sum()
        g2 = (g1[:, None] @ g1[None, :]).view(1, 1, 5, 5).repeat(3, 1, 1, 1)
        self.register_buffer("blur_k", g2)

        # Branch 1: 8x8 block-DCT energy (3 * 64 = 192 ch @ 32x32) -> spatial CNN
        self.dct_net = nn.Sequential(
            nn.Conv2d(192, 128, 3, padding=1, bias=False),
            nn.BatchNorm2d(128),
            nn.SiLU(inplace=True),
            nn.Conv2d(128, 128, 3, stride=2, padding=1, bias=False),
            nn.BatchNorm2d(128),
            nn.SiLU(inplace=True),
            nn.Conv2d(128, 192, 3, stride=2, padding=1, bias=False),
            nn.BatchNorm2d(192),
            nn.SiLU(inplace=True),
            nn.AdaptiveAvgPool2d((1, 1)),
        )
        # Branch 2: 2D FFT log-magnitude spectrum (3 ch @ 256x256 -> downsampled strided convs)
        self.fft_net = nn.Sequential(
            nn.Conv2d(3, 32, 5, stride=2, padding=2, bias=False),
            nn.BatchNorm2d(32),
            nn.SiLU(inplace=True),
            nn.Conv2d(32, 64, 3, stride=2, padding=1, bias=False),
            nn.BatchNorm2d(64),
            nn.SiLU(inplace=True),
            nn.Conv2d(64, 128, 3, stride=2, padding=1, bias=False),
            nn.BatchNorm2d(128),
            nn.SiLU(inplace=True),
            nn.Conv2d(128, 192, 3, stride=2, padding=1, bias=False),
            nn.BatchNorm2d(192),
            nn.SiLU(inplace=True),
            nn.AdaptiveAvgPool2d((1, 1)),
        )
        self.drop = nn.Dropout(0.25)
        self.fc = nn.Linear(384, num_classes)

    def forward(self, x: torch.Tensor):
        with torch.amp.autocast("cuda", enabled=False):
            xf = x.float()
            b, c, h, w = xf.shape
            blur = F.conv2d(F.pad(xf, (2, 2, 2, 2), mode="reflect"), self.blur_k, groups=3)
            res = xf - blur

            # 8x8 DCT per RGB channel
            ph = (8 - h % 8) % 8
            pw = (8 - w % 8) % 8
            rp = F.pad(res, (0, pw, 0, ph), mode="reflect") if (ph or pw) else res
            _, _, hp, wp = rp.shape
            blk = rp.view(b, 3, hp // 8, 8, wp // 8, 8).permute(0, 1, 2, 4, 3, 5).contiguous()
            d = self.dct
            freq = d @ blk @ d.t()  # [B, 3, H/8, W/8, 8, 8]
            # Signed log compression keeps phase polarity + prevents high-energy outliers dominating
            freq_s = torch.sign(freq) * torch.log1p(freq.abs() * 50.0)
            dct_map = freq_s.permute(0, 1, 4, 5, 2, 3).contiguous().view(b, 192, hp // 8, wp // 8)

            # Global 2D FFT log-magnitude (on residual)
            spec = torch.fft.fftshift(torch.fft.fft2(res, norm="ortho"), dim=(-2, -1))
            mag = torch.log1p(spec.abs() * 20.0)
            mag = (mag - mag.mean(dim=(-2, -1), keepdim=True)) / (mag.std(dim=(-2, -1), keepdim=True).clamp_min(1e-4))

        dct_f = self.dct_net(dct_map.to(dtype=x.dtype)).flatten(1)
        fft_f = self.fft_net(mag.to(dtype=x.dtype)).flatten(1)
        feat = torch.cat([dct_f, fft_f], dim=1)
        return self.fc(self.drop(feat)), F.normalize(feat.float(), dim=-1)


class ModernStage2EOT(nn.Module):
    """
    Differentiable EOT mirroring VeilFrame's smooth Stage 2 (65%) + general sharing transforms (35%).
    Forces Stage 1 to spend its +/-8/255 budget on cues that actually survive Stage 2 + JPEG.
    """

    def __init__(self):
        super().__init__()
        self.jpeg = DiffJpeg420()
        g1 = torch.exp(-((torch.arange(3, dtype=torch.float32) - 1.0) ** 2) / (2.0 * 0.65 ** 2))
        g1 = g1 / g1.sum()
        g2 = (g1[:, None] @ g1[None, :]).view(1, 1, 3, 3)
        self.register_buffer("chroma_k", g2)

    def sample_params(self, x: torch.Tensor) -> dict:
        b = x.shape[0]
        p = {"use_s2": random.random() < 0.65}
        if p["use_s2"]:
            sa = random.uniform(0.974, 0.985)
            sb = random.uniform(max(sa + 0.006, 0.981), 0.993)
            sx, sy = (sa, sb) if random.random() < 0.5 else (sb, sa)
            ang = random.uniform(-0.30, 0.30) * (math.pi / 180.0)
            k1 = random.uniform(0.010, 0.022) * (1.0 if random.random() < 0.5 else -1.0)
            p["warp"] = (sx, sy, ang, k1, random.uniform(-0.004, 0.004), random.uniform(-0.004, 0.004))
            eps = 0.0018
            p["twist"] = torch.eye(3, device=x.device, dtype=torch.float32).unsqueeze(0) + (
                torch.empty(b, 3, 3, device=x.device, dtype=torch.float32).uniform_(-eps, eps)
            )
            p["gamma"] = torch.empty(b, 1, 1, 1, device=x.device, dtype=torch.float32).uniform_(0.992, 1.008)
            p["scurve"] = random.uniform(0.008, 0.016)
            p["jpeg_q"] = random.uniform(76.0, 93.0)
        else:
            if random.random() < 0.80:
                scale = random.uniform(0.96, 1.00)
                p["affine"] = (scale, random.uniform(-(1.0 - scale), 1.0 - scale), random.uniform(-(1.0 - scale), 1.0 - scale))
            if random.random() < 0.65:
                p["gain"] = torch.empty(b, 3, 1, 1, device=x.device, dtype=torch.float32).uniform_(0.985, 1.015)
                p["gamma"] = torch.empty(b, 1, 1, 1, device=x.device, dtype=torch.float32).uniform_(0.95, 1.05)
            if random.random() < 0.45:
                p["noise"] = torch.randn(x.shape, device=x.device, dtype=torch.float32) * random.uniform(0.001, 0.004)
            if random.random() < 0.85:
                p["jpeg_q"] = random.uniform(72.0, 95.0)
        return p

    def apply(self, x: torch.Tensor, p: dict) -> torch.Tensor:
        orig_dtype = x.dtype
        out = x.float()
        b, _, h, w = out.shape
        if p["use_s2"]:
            sx, sy, ang, k1, tx, ty = p["warp"]
            ca, sa = math.cos(ang), math.sin(ang)
            yy = torch.linspace(-1.0, 1.0, h, device=out.device, dtype=torch.float32)
            xx = torch.linspace(-1.0, 1.0, w, device=out.device, dtype=torch.float32)
            gy, gx = torch.meshgrid(yy, xx, indexing="ij")
            r2 = gx * gx + gy * gy
            margin = max(0.0, 1.5 * k1) if k1 > 0 else 0.0
            esx = min(sx, 0.992 - margin)
            esy = min(sy, 0.992 - margin)
            rad = 1.0 + k1 * (r2 - 0.5)
            wx = (ca * gx - sa * gy) * esx * rad + tx
            wy = (sa * gx + ca * gy) * esy * rad + ty
            grid = torch.stack([wx, wy], dim=-1).unsqueeze(0).expand(b, -1, -1, -1)
            out = F.grid_sample(out, grid, mode="bicubic", padding_mode="reflection", align_corners=False).clamp(0.0, 1.0)

            # Subtle color manifold twist
            out = torch.einsum("bij,bjhw->bihw", p["twist"], out).clamp(0.0, 1.0)

            # YCbCr chroma blur + S-curve LUT on Y
            r, g, bl = out[:, 0:1], out[:, 1:2], out[:, 2:3]
            y = 0.299 * r + 0.587 * g + 0.114 * bl
            cb = -0.168736 * r - 0.331264 * g + 0.5 * bl
            cr = 0.5 * r - 0.418688 * g - 0.081312 * bl
            ck = self.chroma_k.to(device=out.device, dtype=torch.float32)
            cb = F.conv2d(F.pad(cb, (1, 1, 1, 1), mode="reflect"), ck)
            cr = F.conv2d(F.pad(cr, (1, 1, 1, 1), mode="reflect"), ck)
            y = torch.pow(torch.clamp(y + p["scurve"] * torch.sin(2.0 * math.pi * y), 1e-4, 1.0), p["gamma"])
            rr = y + 1.402 * cr
            gg = y - 0.344136 * cb - 0.714136 * cr
            bb = y + 1.772 * cb
            out = torch.cat([rr, gg, bb], dim=1).clamp(0.0, 1.0)
        else:
            if "affine" in p:
                scale, tx, ty = p["affine"]
                theta = torch.zeros(b, 2, 3, device=out.device, dtype=torch.float32)
                theta[:, 0, 0] = scale
                theta[:, 1, 1] = scale
                theta[:, 0, 2] = tx
                theta[:, 1, 2] = ty
                out = F.grid_sample(out, F.affine_grid(theta, out.size(), align_corners=False),
                                    mode="bilinear", padding_mode="reflection", align_corners=False)
            if "gain" in p:
                out = torch.pow(torch.clamp(out * p["gain"], 1e-4, 1.0), p["gamma"])
            if "noise" in p:
                out = torch.clamp(out + p["noise"], 0.0, 1.0)
        if "jpeg_q" in p:
            out = self.jpeg(out, quality=p["jpeg_q"])
        return out.clamp(0.0, 1.0).to(dtype=orig_dtype)


def phase_dct_critic(epochs=24, bs=32):
    set_seed(42)
    device = torch.device("cuda")
    tr_ds = PatchDataset(CACHE_DIR / "train_p256.pt")
    va_ds = PatchDataset(CACHE_DIR / "val_p256.pt")
    te_ds = PatchDataset(CACHE_DIR / "test_p256.pt")
    nc = tr_ds.num_classes
    ckpt = WEIGHTS_DIR / "critic_dct_spectral.pth"
    model = DctSpectralCritic(nc).to(device)
    print(f"=== [V3.1] Training DctSpectralCritic ({nc} classes, params={count_params(model):,}, {epochs} ep) ===")
    val_loader = DataLoader(va_ds, batch_size=32, shuffle=False, pin_memory=True)
    test_loader = DataLoader(te_ds, batch_size=32, shuffle=False, pin_memory=True)
    if ckpt.is_file():
        model.load_state_dict(torch.load(ckpt, map_location=device, weights_only=True))
        print(f"  Cached: val={eval_critic(model, val_loader, device):.1f}% test={eval_critic(model, test_loader, device):.1f}%")
        return
    tr_loader = DataLoader(tr_ds, batch_size=bs, shuffle=True, pin_memory=True, drop_last=True)
    opt = torch.optim.AdamW(model.parameters(), lr=1.2e-3, weight_decay=2e-4)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)
    best_val = -1.0
    t0 = time.time()
    for ep in range(1, epochs + 1):
        model.train()
        lsum = 0.0
        for x8, y in tr_loader:
            x = x8.to(device, non_blocking=True).float() / 255.0
            y = y.to(device, non_blocking=True)
            if random.random() < 0.25:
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
        if ep == 1 or ep % 4 == 0 or ep == epochs:
            print(f"  [Ep {ep:02d}/{epochs}] loss={lsum/len(tr_loader):.3f} val={va:.1f}% best={best_val:.1f}% ({time.time()-t0:.0f}s)")
    model.load_state_dict(torch.load(ckpt, map_location=device, weights_only=True))
    te = eval_critic(model, test_loader, device)
    print(f"  FINAL DctSpectralCritic: best_val={best_val:.1f}% heldout_test={te:.1f}%")
    write_json(RUN_DIR / "dct_critic_summary.json", {"val_acc": best_val, "test_acc": te, "params": count_params(model)})


@torch.no_grad()
def eval_val_v31(vn, critics, lpips_fn, db4_fn, val_loader, device):
    vn.eval()
    ssim_fn = DiffSSIM().to(device)
    jpeg = DiffJpeg420().to(device)
    keys = ("psnr", "ssim", "lpips", "j_psnr", "j_ssim", "j_lpips_delta", "db4_flat_zncc2", "db4_flat_eratio")
    sums = torch.zeros(len(keys), device=device, dtype=torch.float64)
    hits = torch.zeros((2, len(critics)), device=device, dtype=torch.long)
    total = 0
    for x8, y in val_loader:
        x = x8.to(device, non_blocking=True).float() / 255.0
        y = y.to(device, non_blocking=True)
        pur = stage1_v3(vn, x)
        pur_j = jpeg(pur, quality=85.0)
        x_j = jpeg(x, quality=85.0)
        mse = (pur - x).square().mean(dim=(1, 2, 3))
        jmse = (pur_j - x_j).square().mean(dim=(1, 2, 3))
        psnr = (-10.0 * torch.log10(mse.clamp_min(1e-10))).mean()
        jpsnr = (-10.0 * torch.log10(jmse.clamp_min(1e-10))).mean()
        lp = lpips_fn(pur * 2.0 - 1.0, x * 2.0 - 1.0).mean()
        jlp = lpips_fn(pur_j * 2.0 - 1.0, x_j * 2.0 - 1.0).mean()
        z2, er, _ = db4_fn(pur, x)
        sums += torch.stack([psnr, ssim_fn(pur, x), lp, jpsnr, ssim_fn(pur_j, x_j), jlp, z2, er]).double() * y.size(0)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16):
            for idx, c in enumerate(critics.values()):
                hits[0, idx] += (c(pur)[0].argmax(1) == y).sum()
                hits[1, idx] += (c(pur_j)[0].argmax(1) == y).sum()
        total += y.size(0)
    raw, jpg = (hits.double() * (100.0 / total)).tolist()
    return {**dict(zip(keys, (sums / total).tolist())), "acc_raw": dict(zip(critics, raw)), "acc_jpg85": dict(zip(critics, jpg))}


def phase_train(epochs=12, batch_size=4, grad_accum=2, steps_per_epoch=280, channels=32, max_eps_u8=8.0):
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
    dct_ckpt = WEIGHTS_DIR / "critic_dct_spectral.pth"
    if dct_ckpt.is_file():
        dm = DctSpectralCritic(nc).to(device)
        dm.load_state_dict(torch.load(dct_ckpt, map_location=device, weights_only=True))
        dm.eval()
        for p in dm.parameters():
            p.requires_grad_(False)
        critics_a["dct_spectral"] = dm
        print("Included DctSpectralCritic in Ensemble A!")

    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()
    for p in lpips_fn.parameters():
        p.requires_grad_(False)
    db4_fn = Db4MultiLevelFlatPrnuLoss().to(device)
    ssim_fn = DiffSSIM().to(device)
    eot = ModernStage2EOT().to(device)

    model_args = dict(channels=channels, max_eps=max_eps_u8 / 255.0, flat_floor=0.85, midtone_floor=0.55, bound_delta=True)
    vn = VeilNetV2(**model_args).to(device)
    config = dict(
        model=model_args, epochs=epochs, steps_per_epoch=steps_per_epoch,
        batch_size=batch_size, grad_accum=grad_accum, critics=list(critics_a.keys()),
        manifest_sha256=hashlib.sha256(MANIFEST_PATH.read_bytes()).hexdigest(),
    )
    write_json(RUN_DIR / "config.json", config)
    print(f"=== [V3.1] Training VeilNetV3.1 (ch={channels}, params={count_params(vn):,}, critics={list(critics_a.keys())}, Stage2-EOT, {epochs} ep) ===")

    opt = torch.optim.AdamW(vn.parameters(), lr=6e-4, weight_decay=1e-5)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs, eta_min=2e-5)
    save_epochs = {1, 3, 6, 9, epochs}
    history = []
    t0 = time.time()
    max_micro = steps_per_epoch * grad_accum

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
            w_sum_eot = sum(1.15 if n in ("srm_bayar", "dct_spectral") else 1.10 for n in critics_a)
            for name, crit in critics_a.items():
                wc = 1.15 if name in ("srm_bayar", "dct_spectral") else 1.10
                with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                    with torch.no_grad():
                        _, f_o = crit(x_e_d)
                    lp_c, f_p = crit(pe_d)
                    # Higher weight on post-Stage2-EOT critics forces attack on surviving ISP cues!
                    lc_eot = (ramp * (2.6 * (wc / w_sum_eot)) / grad_accum) * uniform_attack_loss(lp_c, f_p, f_o, y)
                lc_eot.backward()
                if do_raw:
                    with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                        with torch.no_grad():
                            _, f_o_r = crit(x)
                        lp_r, f_p_r = crit(pur_raw_d)
                        lc_raw = (ramp * (0.9 / len(critics_a)) / grad_accum) * uniform_attack_loss(lp_r, f_p_r, f_o_r, y)
                    lc_raw.backward()

            p_e.backward(pe_d.grad.detach())
            gc = pur_for_eot.grad.detach()
            if do_raw:
                gc = gc + pur_raw_d.grad.detach()

            pur_f = pur.float()
            l1 = F.l1_loss(pur_f, x)
            ssim = ssim_fn(pur_f, x, per_image=True)
            mse = (pur_f - x).square().mean(dim=(1, 2, 3))
            # Slightly softer hinge than V3 so model can actually explore Ep 3-12 Pareto frontier!
            hinge = 5500.0 * F.relu(mse - 10.0 ** (-37.0 / 10.0)).mean() + 42.0 * F.relu(0.950 - ssim).mean()
            l_chroma, l_tv = chroma_and_flat_tv_loss(pur_f, x)
            lp = lpips_fn(pur_f * 2.0 - 1.0, x * 2.0 - 1.0)
            z2_f, e_ratio, ph_z2 = db4_fn(pur_f, x)

            loss_vn = (
                10.0 * l1 + 15.0 * (1.0 - ssim.mean()) + 10.5 * lp.mean() + hinge
                + 7.0 * l_chroma + 5.0 * l_tv
                + ramp * (18.0 * z2_f + 5.5 * e_ratio + 4.5 * ph_z2)
            ) / grad_accum + (pur_f * gc).sum()
            loss_vn.backward()

            micro_idx += 1
            if micro_idx % grad_accum == 0:
                torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0, error_if_nonfinite=True)
                opt.step()
                opt.zero_grad(set_to_none=True)
        sched.step()

        vm = eval_val_v31(vn, critics_a, lpips_fn, db4_fn, val_loader, device)
        row = {"epoch": ep, "epoch_seconds": time.perf_counter() - t_ep,
               "peak_allocated_mib": torch.cuda.max_memory_allocated(device) / 2**20, **vm}
        history.append(row)
        write_json(RUN_DIR / "history.json", history)
        saved = ""
        if ep in save_epochs:
            ck = RUN_DIR / f"veilnet_v31_ep{ep:02d}.pth"
            torch.save({"state_dict": vn.state_dict(), "config": config, "validation": row}, ck)
            saved = f"*SAVED ep{ep:02d}*"
        mr = float(np.mean(list(vm["acc_raw"].values())))
        mj = float(np.mean(list(vm["acc_jpg85"].values())))
        print(
            f"[Ep {ep:02d}/{epochs}] PSNR={vm['psnr']:.2f} SSIM={vm['ssim']:.4f} LP={vm['lpips']:.4f} "
            f"| jPSNR={vm['j_psnr']:.2f} jSSIM={vm['j_ssim']:.4f} jΔLP={vm['j_lpips_delta']:.4f} "
            f"| db4Z2={vm['db4_flat_zncc2']:.3f} Erat={vm['db4_flat_eratio']:.3f} "
            f"| raw={mr:.1f}% jpg85={mj:.1f}% (SRM={vm['acc_jpg85']['srm_bayar']:.1f} CNXT={vm['acc_jpg85']['convnext_tiny']:.1f} "
            f"EFF={vm['acc_jpg85']['efficientnet_b0']:.1f} DCT={vm['acc_jpg85'].get('dct_spectral', 0):.1f}) [{time.time()-t0:.0f}s] {saved}"
        )


def export_ckpt(ckpt_path: Path, tag: str):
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
    print(f"Exported {tag}: {rep['bin_bytes']} B, p512={parity['512x512']['psnr_db']:.2f}dB, tiles={tiles}")
    return net, rep


def phase_eval_pareto():
    """Exports & compares V3 Ep1 vs V3.1 Ep {1, 3, 6, 9, 12} with WINNING smooth Stage-2 + PNG visual crops!"""
    from concurrent.futures import ThreadPoolExecutor
    cv2.setNumThreads(1)
    device = torch.device("cuda")
    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()

    models = {"v3_ep01": (load_ncnn(LAB_DIR / "runs" / "veilnet_v3" / "veilnet_v3_balanced.ncnn.param",
                                    LAB_DIR / "runs" / "veilnet_v3" / "veilnet_v3_balanced.ncnn.bin"), HALO)}
    exports = {}
    for ep in (1, 3, 6, 9, 12):
        ck = RUN_DIR / f"veilnet_v31_ep{ep:02d}.pth"
        if ck.is_file():
            tag = f"v31_ep{ep:02d}"
            net, exp = export_ckpt(ck, tag)
            models[tag] = (net, HALO)
            exports[tag] = exp

    # 1. Samsung 2026 PRNU + affine + 1k + aligned vis under WINNING_S2_CFG
    m_mod = json.loads(MANIFEST_PATH.read_text())
    devs_mod = m_mod["devices"]
    devs_sam = [d for d in devs_mod if m_mod["sources"][d] == "S26_2026"]
    flat_mod = {d: [] for d in devs_mod}
    test_mod = {d: [] for d in devs_mod}
    for r in m_mod["flat"]:
        flat_mod[r["device"]].append(r["path"])
    for r in m_mod["test"]:
        test_mod[r["device"]].append(r["path"])
    refs_mod = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_mod[d][:16]], (1024, 1024)) for d in devs_mod}
    probes_mod_clean = {d: [center_crop_pad(load_rgb_u8(p, False), 1024, 1024).copy() for p in test_mod[d][:3]] for d in devs_mod}

    # 2. Load modern 5 fixed critics + dct_spectral
    ds = PatchDataset(CACHE_DIR / "test_p256.pt")
    nc = ds.num_classes
    critics = {}
    for cname, (grp, builder, _, _, _) in CRITIC_SPECS.items():
        c = (SRMBayarNet(nc) if cname == "srm_bayar" else builder(nc, pretrained=False)).to(device).eval()
        c.load_state_dict(torch.load(WEIGHTS_DIR / f"critic_{cname}.pth", map_location=device, weights_only=True))
        critics[cname] = (grp, c)
    dct_ck = WEIGHTS_DIR / "critic_dct_spectral.pth"
    if dct_ck.is_file():
        dc = DctSpectralCritic(nc).to(device).eval()
        dc.load_state_dict(torch.load(dct_ck, map_location=device, weights_only=True))
        critics["dct_spectral"] = ("A", dc)

    # 3. OnePlus 15R real photos for visual quality + PNG strip!
    op_probes = []
    if os.path.isdir(OOD_ONEPLUS15R_DIR):
        from collections import Counter
        loaded = [(f, load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, f), False)) for f in sorted(os.listdir(OOD_ONEPLUS15R_DIR)) if f.lower().endswith(".jpg")]
        dom = Counter(im.shape[:2] for _, im in loaded).most_common(1)[0][0]
        matched = [im for _, im in loaded if im.shape[:2] == dom]
        if len(matched) >= 4:
            op_probes = [center_crop_pad(im, 1024, 1024) for im in matched[len(matched)//2:]]

    report = {"exports": exports, "samsung_smooth_s2": {}, "modern_critics_smooth_s2": {}, "oneplus15r_stage1": {}, "modern_s1_visual": {}}
    print("\n=== PARETO COMPARISON (ALL WITH ZERO-SQUIGGLE s2_smooth_12_r32) ===")
    strip_sam, strip_op = [], []
    sam_sample = probes_mod_clean[devs_sam[0]][0][256:768, 256:768]
    op_sample = op_probes[0][256:768, 256:768] if op_probes else None
    strip_sam.append(cv2.cvtColor(cv2.putText(sam_sample.copy(), "orig", (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2), cv2.COLOR_RGB2BGR))
    if op_sample is not None:
        strip_op.append(cv2.cvtColor(cv2.putText(op_sample.copy(), "orig", (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2), cv2.COLOR_RGB2BGR))

    for mk, (net, halo) in models.items():
        # Samsung PRNU under WINNING_S2_CFG
        tasks = []
        sd = 0
        for d in devs_sam:
            imps = [od for od in devs_sam if od != d][:3]
            for im in probes_mod_clean[d]:
                sd += 1
                s1 = _run_ncnn_tiled(net, im, 480, halo)
                tasks.append((sd, d, im, s1, imps))

        def _proc_sam(item):
            s, d, orig, s1, imps = item
            san, orig_w, _ = apply_smooth_s2(s1, WINNING_S2_CFG, seed=s)
            k5 = refs_mod[d][256:768, 256:768]
            w5 = extract_prnu_residual(center_crop_pad(san, 512, 512))
            s5 = compute_signed_pce(w5, k5, aligned_zero_shift=True)
            df = [compute_signed_pce(w5, refs_mod[od][256:768, 256:768], aligned_zero_shift=True) for od in imps]
            wsc = compute_wide_scale_search(san, refs_mod[d], (512, 512))
            blk = compute_local_block_max_pce(san, refs_mod[d], tile=128, crop_hw=(512, 512))
            w1k = abs(compute_signed_pce(extract_prnu_residual(center_crop_pad(san, 1024, 1024)), refs_mod[d], aligned_zero_shift=False))
            for sc in (1.004, 1.008, 1.012, 1.016, 1.020, 1.024):
                nh = int(round(1024 * sc))
                w1k = max(w1k, abs(compute_signed_pce(extract_prnu_residual(center_crop_pad(cv2.resize(san, (nh, nh), interpolation=cv2.INTER_CUBIC), 1024, 1024)), refs_mod[d], aligned_zero_shift=False)))
            aff = compute_affine_search_pce(san, refs_mod[d], (512, 512))
            return s5, df, wsc, blk, w1k, aff, center_crop_pad(orig, 512, 512), center_crop_pad(s1, 512, 512)

        with ThreadPoolExecutor(max_workers=8) as ex:
            outs = list(ex.map(_proc_sam, tasks))
        s512 = [o[0] for o in outs]
        diff = [x for o in outs for x in o[1]]
        wsc = [o[2] for o in outs]
        blk = [o[3] for o in outs]
        w1k = [o[4] for o in outs]
        aff = [o[5] for o in outs]
        auc = float(roc_auc_score([1] * len(s512) + [0] * len(diff), s512 + diff))
        sv = [_visual_metrics(o[6], o[7], lpips_fn, device) for o in outs]
        sv_m = {k: float(np.mean([r[k] for r in sv])) for k in sv[0]}
        report["samsung_smooth_s2"][mk] = dict(
            auc=auc, s512=float(np.mean(s512)), wsc=float(np.mean(wsc)), wsc_hit=float(np.mean([x >= 60 for x in wsc])),
            blk=float(np.mean(blk)), blk_hit=float(np.mean([x >= 60 for x in blk])),
            w1k=float(np.mean(w1k)), w1k_hit=float(np.mean([x >= 60 for x in w1k])),
            aff=float(np.mean(aff)), aff_hit=float(np.mean([x >= 60 for x in aff])),
            s1_vis=sv_m,
        )

        # Modern 5+1 critics under WINNING_S2_CFG
        buf = torch.empty_like(ds.patches)
        for i, p in enumerate(ds.patches):
            s1 = _run_ncnn_tiled(net, p.numpy().transpose(1, 2, 0), 256, halo)
            san, _, _ = apply_smooth_s2(s1, WINNING_S2_CFG, seed=10_000 + i)
            buf[i].copy_(torch.from_numpy(san.transpose(2, 0, 1)))
        c_row = {}
        dl = DataLoader(torch.utils.data.TensorDataset(buf, ds.labels), batch_size=32)
        for cname, (grp, crit) in critics.items():
            c_row[cname] = eval_critic(crit, dl, device)
        report["modern_critics_smooth_s2"][mk] = c_row

        # OnePlus 15R Stage-1 visual
        if op_probes:
            ov = [_visual_metrics(center_crop_pad(im, 512, 512), center_crop_pad(_run_ncnn_tiled(net, im, 480, halo), 512, 512), lpips_fn, device) for im in op_probes]
            report["oneplus15r_stage1"][mk] = {k: float(np.mean([r[k] for r in ov])) for k in ov[0]}

        # Save crop strips (pure Stage-1 so we see exact neural artifacts/color shifts!)
        s_t = _run_ncnn_tiled(net, sam_sample, 480, halo)
        cv2.putText(s_t, mk, (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2)
        strip_sam.append(cv2.cvtColor(s_t, cv2.COLOR_RGB2BGR))
        if op_sample is not None:
            o_t = _run_ncnn_tiled(net, op_sample, 480, halo)
            cv2.putText(o_t, mk, (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2)
            strip_op.append(cv2.cvtColor(o_t, cv2.COLOR_RGB2BGR))

        print(
            f"  {mk:9s} | SAM AUC={auc:.3f} s512={np.mean(s512):4.1f} wsc={np.mean(wsc):4.1f}({np.mean([x>=60 for x in wsc])*100:4.1f}%) "
            f"1k={np.mean(w1k):4.1f}({np.mean([x>=60 for x in w1k])*100:4.1f}%) aff={np.mean(aff):4.1f}({np.mean([x>=60 for x in aff])*100:4.1f}%) "
            f"| S1_SAM={sv_m['psnr']:.1f}dB/SS={sv_m['ssim']:.3f}/LP={sv_m['lpips']:.3f}/dE={sv_m['deltaE00']:.2f} "
            f"| OP={report['oneplus15r_stage1'].get(mk, {}).get('psnr', 0):.1f}dB/dE={report['oneplus15r_stage1'].get(mk, {}).get('deltaE00', 0):.2f} "
            f"| CRIT(SRM={c_row['srm_bayar']:.1f} CNX={c_row['convnext_tiny']:.1f} EFF={c_row['efficientnet_b0']:.1f} "
            f"RN50={c_row['resnet50']:.1f} DN={c_row['densenet121']:.1f} DCT={c_row.get('dct_spectral', 0):.1f})"
        )

    cv2.imwrite(str(CROP_DIR / "pareto_samsung_s1.png"), np.concatenate(strip_sam, axis=1))
    if strip_op:
        cv2.imwrite(str(CROP_DIR / "pareto_oneplus15r_s1.png"), np.concatenate(strip_op, axis=1))
    out = RUN_DIR / "pareto_eval.json"
    write_json(out, report)
    print(f"\nSaved V3.1 Pareto eval -> {out} and PNG strips -> {CROP_DIR}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--phase", required=True, choices=["dct_critic", "train", "eval", "all"])
    ap.add_argument("--epochs", type=int, default=12)
    args = ap.parse_args()
    if args.phase in ("dct_critic", "all"):
        phase_dct_critic()
    if args.phase in ("train", "all"):
        phase_train(epochs=args.epochs)
    if args.phase in ("eval", "all"):
        phase_eval_pareto()


if __name__ == "__main__":
    main()
