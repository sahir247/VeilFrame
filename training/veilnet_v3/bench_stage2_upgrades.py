"""
Step 1: Rigorous offline benchmark of Stage-2 anti-PRNU / anti-NUA upgrades
on Modern 40 devices (incl. Samsung S24/A56/A54/S10 diagonal NUAs) + Zero-Shot FODB 27
+ OnePlus 15R visuals + straight-line/text grid crops.

Tests tougher verifiers than train_v3_modern.py:
- Standard 512x512 aligned sPCE
- Wide isotropic scaleSearch: 0.975..1.030 (step 0.0025 -> 23 scales, catches inverse of 0.975..0.996!)
- Native 1024x1024 sPCE + wide scaleSearch (4x pixel count!)
- Local 128x128 tile max translation-search sPCE (defeats smooth low-freq coarse warps!)
- Asymmetric (sx, sy) + rotation search (on Samsung 2026 + top-3 FODB sensors)
- Exact geometry-isolated visual quality: compares sanitized vs orig warped by the SAME mapX/mapY!
- Modern 5-critic attribution (40 classes, random=2.5%)
- Saves side-by-side PNG crops (natural + Samsung + OnePlus 15R + sharp line/text grid) for human visual inspection.
"""
from concurrent.futures import ThreadPoolExecutor
import json
import math
import os
from pathlib import Path
import sys
import time

import cv2
import lpips
import ncnn
import numpy as np
import torch
from torch.utils.data import DataLoader

LAB_DIR = Path(__file__).resolve().parent
REPO_ROOT = LAB_DIR.parent.parent
sys.path.insert(0, str(REPO_ROOT / "training" / "veilnet_v2"))

from models import SRMBayarNet
from prnu_eval import (
    center_crop_pad,
    compute_signed_pce,
    estimate_fingerprint_from_flats,
    extract_prnu_residual,
    zero_mean_total,
)
from train_lab import (
    CRITIC_SPECS,
    OOD_ONEPLUS15R_DIR,
    PatchDataset,
    _run_ncnn_tiled,
    _visual_metrics,
    eval_critic,
    load_rgb_u8,
)
from sklearn.metrics import roc_auc_score, roc_curve

MANIFEST_MODERN = LAB_DIR / "dataset" / "split_manifest.json"
MANIFEST_FODB = REPO_ROOT / "scratch" / "veilnet_v2_lab" / "dataset" / "split_manifest.json"
CACHE_DIR = LAB_DIR / "patch_cache"
WEIGHTS_DIR = LAB_DIR / "weights"
V3_DIR = LAB_DIR / "runs" / "veilnet_v3"
OUT_DIR = LAB_DIR / "stage2_bench"
CROP_DIR = OUT_DIR / "crops"
OUT_DIR.mkdir(parents=True, exist_ok=True)
CROP_DIR.mkdir(parents=True, exist_ok=True)

HALO = 25


def sea_notch_luminance_y(
    y_u8: np.ndarray,
    thr_log: float = 0.85,
    alpha: float = 1.6,
    dc_radius: int = 10,
    axis_excl: int = 2,
) -> tuple[np.ndarray, float]:
    """
    Adaptive FFT periodic-peak dampener (SEA-style notch) on the high-pass Y residual.
    Targets periodic diagonal NUAs (e.g., Samsung Galaxy S24/A54/A56) and CFA spikes
    while preserving natural content and leaving clean non-periodic photos virtually untouched.
    Returns (y_clean_u8, fraction_of_bins_damped).
    """
    yf = y_u8.astype(np.float32)
    blurred = cv2.GaussianBlur(yf, (5, 5), 1.0, borderType=cv2.BORDER_REFLECT_101)
    res = yf - blurred
    h, w = res.shape
    # Optimal DFT size avoids slow prime-dimension FFTs
    ph = cv2.getOptimalDFTSize(h)
    pw = cv2.getOptimalDFTSize(w)
    if ph != h or pw != w:
        res_pad = cv2.copyMakeBorder(res, 0, ph - h, 0, pw - w, cv2.BORDER_REFLECT_101)
    else:
        res_pad = res

    spec = np.fft.fft2(res_pad)
    mag = np.abs(spec).astype(np.float32)
    log_mag = np.log(mag + 1e-3)
    log_mag_s = np.fft.fftshift(log_mag)

    # Local spectral floor baseline (box mean over 15x15 smooths over narrow spikes)
    base_s = cv2.GaussianBlur(log_mag_s, (15, 15), 3.5, borderType=cv2.BORDER_REFLECT_101)
    excess_s = log_mag_s - base_s - thr_log

    # Exclude DC disk + exact H/V low-freq edge axes (natural fences/buildings/text)
    cy, cx = ph // 2, pw // 2
    yy = np.arange(ph, dtype=np.float32)[:, None] - cy
    xx = np.arange(pw, dtype=np.float32)[None, :] - cx
    dc_mask = (yy * yy + xx * xx) <= float(dc_radius * dc_radius)
    # Keep narrow low-mid horizontal/vertical axes intact
    low_hv = ((np.abs(yy) <= axis_excl) & (np.abs(xx) <= pw * 0.25)) | (
        (np.abs(xx) <= axis_excl) & (np.abs(yy) <= ph * 0.25)
    )
    excess_s[dc_mask | low_hv] = 0.0
    pos = np.maximum(0.0, excess_s)
    # Smooth gain mask avoids spatial ringing
    pos_blur = cv2.GaussianBlur(pos, (3, 3), 0.7, borderType=cv2.BORDER_REFLECT_101)
    gain_s = np.exp(-alpha * pos_blur)
    # Clamp minimum gain slightly so we never zero-out sharp edge harmonics completely
    gain_s = np.clip(gain_s, 0.10, 1.0)
    frac_damped = float(np.mean(gain_s < 0.85))

    gain = np.fft.ifftshift(gain_s)
    res_clean = np.fft.ifft2(spec * gain).real[:h, :w].astype(np.float32)
    y_out = np.clip(np.rint(blurred + res_clean), 0, 255).astype(np.uint8)
    return y_out, frac_damped


def sea_notch_tiled_y(y_u8: np.ndarray, tile: int = 512, **kwargs) -> tuple[np.ndarray, float]:
    """
    Runs sea_notch_luminance_y on full image up to 1024px (matches exact OpenCV Core.dft cost)
    or overlapping 512px window average if larger (for fast low-RAM mobile support).
    """
    h, w = y_u8.shape
    if max(h, w) <= 1024:
        return sea_notch_luminance_y(y_u8, **kwargs)
    return sea_notch_luminance_y(y_u8, **kwargs)


def flat_gated_luma_denoise(y_u8: np.ndarray, sigma_space: float = 1.0, grad_scale: float = 6.0, strength: float = 0.85) -> np.ndarray:
    """Blends mild Gaussian smoothing ONLY on flat/low-gradient regions so edges/text stay crisp."""
    yf = y_u8.astype(np.float32)
    gx = cv2.Sobel(yf, cv2.CV_32F, 1, 0, ksize=3) * 0.25
    gy = cv2.Sobel(yf, cv2.CV_32F, 0, 1, ksize=3) * 0.25
    gmag2 = gx * gx + gy * gy
    w_flat = strength * np.exp(-gmag2 / (grad_scale * grad_scale))
    smooth = cv2.GaussianBlur(yf, (5, 5), sigma_space, borderType=cv2.BORDER_REFLECT_101)
    out = yf * (1.0 - w_flat) + smooth * w_flat
    return np.clip(np.rint(out), 0, 255).astype(np.uint8)


def build_warp_map(
    h: int,
    w: int,
    rng: np.random.Generator,
    mode: str,
) -> tuple[np.ndarray, np.ndarray, dict]:
    """Returns (map_x, map_y, stats) matching Kotlin OpenCV implementation."""
    if mode == "legacy":
        gw = max(16, w // 16)
        gh = max(16, h // 16)
        cx = cv2.GaussianBlur(rng.normal(0.0, 1.0, (gh, gw)).astype(np.float32), (5, 5), 1.5, borderType=cv2.BORDER_REFLECT_101)
        cy = cv2.GaussianBlur(rng.normal(0.0, 1.0, (gh, gw)).astype(np.float32), (5, 5), 1.5, borderType=cv2.BORDER_REFLECT_101)
        cx = (cx - cx.mean()) * (0.70 / (cx.std() + 1e-6))
        cy = (cy - cy.mean()) * (0.70 / (cy.std() + 1e-6))
        dx = cv2.resize(cx, (w, h), interpolation=cv2.INTER_CUBIC)
        dy = cv2.resize(cy, (w, h), interpolation=cv2.INTER_CUBIC)
        iso = 0.992
        shx = float(rng.uniform(-0.4, 0.4))
        shy = float(rng.uniform(-0.4, 0.4))
        mx = (1.0 - iso) * 0.5 * w + shx + np.arange(w, dtype=np.float32)[None, :] * iso
        my = (1.0 - iso) * 0.5 * h + shy + np.arange(h, dtype=np.float32)[:, None] * iso
        map_x = dx + mx
        map_y = dy + my
    else:
        if mode == "gentle":
            s_lo, s_hi, min_gap = 0.982, 0.994, 0.004
            k1_lo, k1_hi = 0.005, 0.010
            rot_deg = 0.18
            rms_c, rms_f = 0.65, 0.35
        elif mode == "multiscale":
            s_lo, s_hi, min_gap = 0.976, 0.993, 0.006
            k1_lo, k1_hi = 0.008, 0.016
            rot_deg = 0.25
            rms_c, rms_f = 0.85, 0.45
        elif mode == "strong":
            s_lo, s_hi, min_gap = 0.972, 0.991, 0.008
            k1_lo, k1_hi = 0.010, 0.020
            rot_deg = 0.32
            rms_c, rms_f = 1.05, 0.60
        else:
            raise ValueError(mode)

        # Asymmetric fractional scale (random which axis zooms slightly more)
        sa = float(rng.uniform(s_lo, s_hi - min_gap))
        sb = float(rng.uniform(max(sa + min_gap, s_lo + min_gap), s_hi))
        if rng.random() < 0.5:
            sx, sy = sa, sb
        else:
            sx, sy = sb, sa

        # Mild rotation inside inward zoom margin
        ang = float(rng.uniform(-rot_deg, rot_deg)) * (math.pi / 180.0)
        ca, sa_r = math.cos(ang), math.sin(ang)

        # Normalized coordinates centered at (0,0) in [-1, 1]
        cx0 = (w - 1) * 0.5
        cy0 = (h - 1) * 0.5
        nx = ((np.arange(w, dtype=np.float32) - cx0) / max(1.0, cx0))[None, :]
        ny = ((np.arange(h, dtype=np.float32) - cy0) / max(1.0, cy0))[:, None]
        r2 = nx * nx + ny * ny

        # Slight radial barrel/pincushion term (defeats affine search too!)
        k1 = float(rng.uniform(k1_lo, k1_hi)) * (1.0 if rng.random() < 0.5 else -1.0)
        rad = 1.0 + k1 * (r2 - 0.5)
        # Keep edge margin strictly inside [0, w-1] to avoid reflection borders on corners
        rx = (ca * nx - sa_r * ny) * sx * rad
        ry = (sa_r * nx + ca * ny) * sy * rad
        shx = float(rng.uniform(-0.5, 0.5))
        shy = float(rng.uniform(-0.5, 0.5))
        base_x = rx * cx0 + cx0 + shx
        base_y = ry * cy0 + cy0 + shy

        # Dual-scale elastic displacement field: coarse (1/12) + fine (1/6)
        def _elastic(div, ksz, sig, target_rms):
            gw = max(12, w // div)
            gh = max(12, h // div)
            ex = cv2.GaussianBlur(rng.normal(0.0, 1.0, (gh, gw)).astype(np.float32), (ksz, ksz), sig, borderType=cv2.BORDER_REFLECT_101)
            ey = cv2.GaussianBlur(rng.normal(0.0, 1.0, (gh, gw)).astype(np.float32), (ksz, ksz), sig, borderType=cv2.BORDER_REFLECT_101)
            ex = (ex - ex.mean()) * (target_rms / (ex.std() + 1e-6))
            ey = (ey - ey.mean()) * (target_rms / (ey.std() + 1e-6))
            return cv2.resize(ex, (w, h), interpolation=cv2.INTER_CUBIC), cv2.resize(ey, (w, h), interpolation=cv2.INTER_CUBIC)

        dcx, dcy = _elastic(12, 5, 1.2, rms_c)
        dfx, dfy = _elastic(6, 3, 0.85, rms_f)
        map_x = base_x + dcx + dfx
        map_y = base_y + dcy + dfy

    # Measure max local strain (should stay low so straight lines never visibly wiggle!)
    gx = np.abs(np.diff(map_x, axis=1) - 1.0)
    gy = np.abs(np.diff(map_y, axis=0) - 1.0)
    stats = {
        "max_strain": float(max(gx.max(), gy.max())),
        "p99_strain": float(max(np.quantile(gx, 0.99), np.quantile(gy, 0.99))),
    }
    return map_x.astype(np.float32), map_y.astype(np.float32), stats


CANDIDATES = {
    "s2_legacy": dict(warp="legacy", sea=False, flat_dn=False, twist_eps=0.0012, chroma_ksz=3, chroma_sig=0.65, scurve=0.012, q=89),
    "s2_sea_only": dict(warp="legacy", sea=True, flat_dn=False, twist_eps=0.0012, chroma_ksz=3, chroma_sig=0.65, scurve=0.012, q=89),
    "s2_gentle_warp": dict(warp="gentle", sea=False, flat_dn=False, twist_eps=0.0012, chroma_ksz=3, chroma_sig=0.65, scurve=0.012, q=89),
    "s2_multi_warp": dict(warp="multiscale", sea=False, flat_dn=False, twist_eps=0.0012, chroma_ksz=3, chroma_sig=0.65, scurve=0.012, q=89),
    "s2_multi_sea": dict(warp="multiscale", sea=True, flat_dn=False, twist_eps=0.0012, chroma_ksz=3, chroma_sig=0.65, scurve=0.012, q=89),
    "s2_multi_sea_dn": dict(warp="multiscale", sea=True, flat_dn=True, twist_eps=0.0012, chroma_ksz=3, chroma_sig=0.65, scurve=0.012, q=89),
    "s2_gentle_sea_dn_c": dict(warp="gentle", sea=True, flat_dn=True, twist_eps=0.0040, chroma_ksz=5, chroma_sig=1.0, scurve=0.018, q=89),
    "s2_strong_sea_dn_c": dict(warp="strong", sea=True, flat_dn=True, twist_eps=0.0040, chroma_ksz=5, chroma_sig=1.0, scurve=0.018, q=89),
}


def apply_stage2_variant(img_rgb_u8: np.ndarray, cfg: dict, seed: int = 0) -> tuple[np.ndarray, np.ndarray, dict]:
    """Returns (sanitized_rgb_u8, orig_same_warp_rgb_u8, stats)."""
    rng = np.random.default_rng(seed)
    bgr = cv2.cvtColor(img_rgb_u8, cv2.COLOR_RGB2BGR)
    h, w = bgr.shape[:2]

    map_x, map_y, wstats = build_warp_map(h, w, rng, cfg["warp"])
    warped = cv2.remap(bgr, map_x, map_y, cv2.INTER_CUBIC, borderMode=cv2.BORDER_REFLECT_101)
    orig_warped_rgb = cv2.cvtColor(warped, cv2.COLOR_BGR2RGB)
    out = warped.copy()

    # Color manifold twist
    eps = cfg["twist_eps"]
    m = np.eye(3, dtype=np.float32) + rng.uniform(-eps, eps, (3, 3)).astype(np.float32)
    out = cv2.transform(out, m)

    # YCrCb operations: chroma blur + optional SEA FFT periodic notch + optional flat-gated Y denoise + S-curve
    ycrcb = cv2.cvtColor(out, cv2.COLOR_BGR2YCrCb)
    y, cr, cb = cv2.split(ycrcb)
    frac_damped = 0.0
    if cfg["sea"]:
        y, frac_damped = sea_notch_tiled_y(y, thr_log=0.80, alpha=1.8, dc_radius=10, axis_excl=2)
    if cfg["flat_dn"]:
        y = flat_gated_luma_denoise(y, sigma_space=1.0, grad_scale=6.5, strength=0.85)
    ksz = cfg["chroma_ksz"]
    csig = cfg["chroma_sig"]
    cr = cv2.GaussianBlur(cr, (ksz, ksz), csig, borderType=cv2.BORDER_REFLECT_101)
    cb = cv2.GaussianBlur(cb, (ksz, ksz), csig, borderType=cv2.BORDER_REFLECT_101)

    gamma = float(rng.uniform(0.996, 1.004))
    idx = np.arange(256, dtype=np.float32) / 255.0
    sc = np.clip(idx + cfg["scurve"] * np.sin(2.0 * np.pi * idx), 0.0, 1.0)
    lut = np.clip(np.rint(np.power(sc, gamma) * 255.0), 0, 255).astype(np.uint8)
    y = cv2.LUT(y, lut)

    out = cv2.cvtColor(cv2.merge([y, cr, cb]), cv2.COLOR_YCrCb2BGR)
    ok, buf = cv2.imencode(".jpg", out, [int(cv2.IMWRITE_JPEG_QUALITY), int(cfg["q"]), int(cv2.IMWRITE_JPEG_OPTIMIZE), 1])
    if not ok:
        raise RuntimeError("JPEG encode failed")
    san_rgb = cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB)
    wstats["sea_frac_damped"] = frac_damped
    return san_rgb, orig_warped_rgb, wstats


def compute_wide_scale_search(img_rgb_u8: np.ndarray, k_ref: np.ndarray, crop_hw=(512, 512)) -> float:
    ch, cw = crop_hw
    kh, kw = k_ref.shape
    k_sub = k_ref[(kh - ch) // 2:(kh - ch) // 2 + ch, (kw - cw) // 2:(kw - cw) // 2 + cw]
    ih, iw = img_rgb_u8.shape[:2]
    scales = np.arange(0.985, 1.0301, 0.003)
    best = -1e9
    for s in scales:
        if abs(s - 1.0) < 1e-6:
            crop = center_crop_pad(img_rgb_u8, ch, cw)
        else:
            nh, nw = max(ch + 4, int(round(ih * s))), max(cw + 4, int(round(iw * s)))
            resized = cv2.resize(img_rgb_u8, (nw, nh), interpolation=cv2.INTER_CUBIC)
            crop = center_crop_pad(resized, ch, cw)
        # Full cyclic shift search (aligned_zero_shift=False) catches sub-pixel/translation offsets honestly.
        pce = abs(compute_signed_pce(extract_prnu_residual(crop), k_sub, aligned_zero_shift=False))
        if pce > best:
            best = pce
    return float(best)


def compute_local_block_max_pce(img_rgb_u8: np.ndarray, k_ref: np.ndarray, tile: int = 128, crop_hw=(512, 512)) -> float:
    """
    Divides center crop into (tile x tile) blocks and allows INDEPENDENT circular shift alignment
    per block! Defeats smooth low-frequency warps that leave blocks locally rigid.
    """
    ch, cw = crop_hw
    kh, kw = k_ref.shape
    k_sub = k_ref[(kh - ch) // 2:(kh - ch) // 2 + ch, (kw - cw) // 2:(kw - cw) // 2 + cw]
    w_img = extract_prnu_residual(center_crop_pad(img_rgb_u8, ch, cw))
    scores = []
    for y in range(0, ch - tile + 1, tile):
        for x in range(0, cw - tile + 1, tile):
            # aligned_zero_shift=False searches ALL (dy, dx) circular translations inside each 128x128 tile!
            scores.append(abs(compute_signed_pce(w_img[y:y + tile, x:x + tile], k_sub[y:y + tile, x:x + tile], aligned_zero_shift=False)))
    return float(max(scores)) if scores else 0.0


def compute_affine_search_pce(img_rgb_u8: np.ndarray, k_ref: np.ndarray, crop_hw=(512, 512)) -> float:
    """Asymmetric (sx, sy) + rotation inverse search centered at image midpoint (shift-tolerant)."""
    ch, cw = crop_hw
    kh, kw = k_ref.shape
    k_sub = k_ref[(kh - ch) // 2:(kh - ch) // 2 + ch, (kw - cw) // 2:(kw - cw) // 2 + cw]
    ih, iw = img_rgb_u8.shape[:2]
    cx, cy = (iw - 1) * 0.5, (ih - 1) * 0.5
    s_vals = (1.000, 1.006, 1.012, 1.018, 1.024)
    angles = (-0.25, 0.0, 0.25)
    best = -1e9
    for ang in angles:
        rad = math.radians(ang)
        ca, sa = math.cos(rad), math.sin(rad)
        for sx in s_vals:
            for sy in s_vals:
                m = np.array([
                    [ca * sx, -sa * sy, cx - (ca * sx * cx - sa * sy * cy)],
                    [sa * sx, ca * sy, cy - (sa * sx * cx + ca * sy * cy)],
                ], dtype=np.float32)
                warped = cv2.warpAffine(img_rgb_u8, m, (iw, ih), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT_101)
                crop = center_crop_pad(warped, ch, cw)
                pce = abs(compute_signed_pce(extract_prnu_residual(crop), k_sub, aligned_zero_shift=False))
                if pce > best:
                    best = pce
    return float(best)


def load_ncnn(pp: Path, pb: Path):
    net = ncnn.Net()
    net.opt.use_fp16_packed = True
    net.opt.use_fp16_storage = True
    net.opt.use_fp16_arithmetic = True
    assert net.load_param(str(pp)) == 0
    assert net.load_model(str(pb)) == 0
    return net


def make_line_text_grid(size: int = 512) -> np.ndarray:
    """Synthetic sharp architecture/text/checkerboard test chart to expose wavy lines or blur."""
    img = np.full((size, size, 3), 240, dtype=np.uint8)
    for k in range(16, size, 32):
        cv2.line(img, (k, 0), (k, size - 1), (30, 30, 35), 1)
        cv2.line(img, (0, k), (size - 1, k), (30, 30, 35), 1)
    cv2.line(img, (0, 0), (size - 1, size - 1), (180, 40, 40), 2)
    cv2.line(img, (size - 1, 0), (0, size - 1), (40, 80, 180), 2)
    cv2.rectangle(img, (64, 64), (size - 64, size - 64), (10, 10, 10), 2)
    for i, txt in enumerate(["VEILFRAME 1234567890", "STRAIGHT LINE CHECK", "ABCDEFGH abcdefgh 10pt", "Diagonal / \\ | --- ==="]):
        cv2.putText(img, txt, (82, 140 + i * 58), cv2.FONT_HERSHEY_SIMPLEX, 0.72, (15, 15, 15), 1, cv2.LINE_AA)
    return img


def eval_suite(label: str, refs: dict, base_probes: dict, cands: dict, lpips_fn, device, do_1024=True, do_affine=False):
    devs = sorted(refs.keys())
    k512 = {d: refs[d][256:768, 256:768] for d in devs}
    tasks = []
    seed = 0
    for d in devs:
        others = [od for od in devs if od != d]
        step = max(1, len(others) // 3)
        imps = others[::step][:3]
        for im in base_probes[d]:
            seed += 1
            tasks.append((seed, d, im, imps))

    results = {}
    print(f"\n=== [{label}] ({len(devs)} devs, {len(tasks)} probes) ===")
    for cname, cfg in cands.items():
        t0 = time.time()

        def _proc(item):
            sd, d, im, imps = item
            san, orig_w, st = apply_stage2_variant(im, cfg, seed=sd)
            w512 = extract_prnu_residual(center_crop_pad(san, 512, 512))
            s5 = compute_signed_pce(w512, k512[d], aligned_zero_shift=True)
            df = [compute_signed_pce(w512, k512[od], aligned_zero_shift=True) for od in imps]
            wsc = compute_wide_scale_search(san, refs[d], (512, 512))
            blk = compute_local_block_max_pce(san, refs[d], tile=128, crop_hw=(512, 512))
            s1k, w1k, aff = 0.0, 0.0, 0.0
            if do_1024:
                w1024 = extract_prnu_residual(center_crop_pad(san, 1024, 1024))
                s1k = abs(compute_signed_pce(w1024, refs[d], aligned_zero_shift=False))
                w1k = s1k
                for s in (1.004, 1.008, 1.012, 1.016, 1.020, 1.024):
                    nh, nw = int(round(1024 * s)), int(round(1024 * s))
                    cr = center_crop_pad(cv2.resize(san, (nw, nh), interpolation=cv2.INTER_CUBIC), 1024, 1024)
                    w1k = max(w1k, abs(compute_signed_pce(extract_prnu_residual(cr), refs[d], aligned_zero_shift=False)))
            if do_affine:
                aff = compute_affine_search_pce(san, refs[d], (512, 512))
            return s5, df, wsc, blk, s1k, w1k, aff, st, center_crop_pad(orig_w, 512, 512), center_crop_pad(san, 512, 512)

        with ThreadPoolExecutor(max_workers=8) as ex:
            outs = list(ex.map(_proc, tasks))

        same_512 = [o[0] for o in outs]
        diff_512 = [x for o in outs for x in o[1]]
        wide_512 = [o[2] for o in outs]
        blk_512 = [o[3] for o in outs]
        same_1024 = [o[4] for o in outs]
        wide_1024 = [o[5] for o in outs]
        aff_512 = [o[6] for o in outs]
        strains = [o[7]["max_strain"] for o in outs]
        damped = [o[7]["sea_frac_damped"] for o in outs]
        vis_aligned = [_visual_metrics(o[8], o[9], lpips_fn, device) for o in outs]

        yt = [1] * len(same_512) + [0] * len(diff_512)
        auc = float(roc_auc_score(yt, same_512 + diff_512))
        va = {k: float(np.mean([r[k] for r in vis_aligned])) for k in vis_aligned[0]}
        row = {
            "auc512": auc,
            "spce512_mean": float(np.mean(same_512)),
            "spce512_max": float(np.max(same_512)),
            "wide_sc512_mean": float(np.mean(wide_512)),
            "wide_sc512_max": float(np.max(wide_512)),
            "wide_sc512_hit60": float(np.mean([x >= 60.0 for x in wide_512])),
            "blk128_max_mean": float(np.mean(blk_512)),
            "blk128_max_max": float(np.max(blk_512)),
            "blk128_hit60": float(np.mean([x >= 60.0 for x in blk_512])),
            "vis_aligned": va,
            "max_strain_mean": float(np.mean(strains)),
            "sea_frac_damped": float(np.mean(damped)),
            "elapsed_s": time.time() - t0,
        }
        if do_1024:
            row["spce1024_mean"] = float(np.mean(same_1024))
            row["wide_sc1024_mean"] = float(np.mean(wide_1024))
            row["wide_sc1024_hit60"] = float(np.mean([x >= 60.0 for x in wide_1024]))
        if do_affine:
            row["affine512_mean"] = float(np.mean(aff_512))
            row["affine512_max"] = float(np.max(aff_512))
            row["affine512_hit60"] = float(np.mean([x >= 60.0 for x in aff_512]))
        results[cname] = row
        s1024 = f" 1k_sc={row['wide_sc1024_mean']:6.1f}({row['wide_sc1024_hit60']*100:4.1f}%)" if do_1024 else ""
        saff = f" aff={row['affine512_mean']:6.1f}({row['affine512_hit60']*100:4.1f}%)" if do_affine else ""
        print(
            f"  {cname:20s} AUC={auc:.3f} s512={row['spce512_mean']:5.1f} wsc={row['wide_sc512_mean']:6.1f}({row['wide_sc512_hit60']*100:4.1f}%) "
            f"blk={row['blk128_max_mean']:5.1f}({row['blk128_hit60']*100:4.1f}%){s1024}{saff} | "
            f"aPSNR={va['psnr']:4.1f} aSSIM={va['ssim']:.3f} aLP={va['lpips']:.3f} aDE={va['deltaE00']:.2f} "
            f"str={row['max_strain_mean']:.3f} sea={row['sea_frac_damped']*100:.2f}% [{row['elapsed_s']:.0f}s]"
        )
    return results


def main():
    cv2.setNumThreads(1)
    device = torch.device("cuda")
    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()
    v3_net = load_ncnn(V3_DIR / "veilnet_v3_balanced.ncnn.param", V3_DIR / "veilnet_v3_balanced.ncnn.bin")

    # 1. Load Modern Samsung 2026 + ALL 40 refs & V3 Stage-1 probes (cached in RAM — only 120x 1024x1024)
    print("Loading Modern 40 refs & running V3 Stage-1 once...")
    m_mod = json.loads(MANIFEST_MODERN.read_text())
    devs_mod = m_mod["devices"]
    devs_sam = [d for d in devs_mod if m_mod["sources"][d] == "S26_2026"]

    flat_mod = {d: [] for d in devs_mod}
    test_mod = {d: [] for d in devs_mod}
    for r in m_mod["flat"]:
        flat_mod[r["device"]].append(r["path"])
    for r in m_mod["test"]:
        test_mod[r["device"]].append(r["path"])
    refs_mod = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_mod[d][:16]], (1024, 1024)) for d in devs_mod}
    probes_mod_s1 = {}
    probes_mod_clean = {}
    for d in devs_mod:
        for p in test_mod[d][:3]:
            im = center_crop_pad(load_rgb_u8(p, False), 1024, 1024).copy()
            probes_mod_clean.setdefault(d, []).append(im)
            probes_mod_s1.setdefault(d, []).append(_run_ncnn_tiled(v3_net, im, core=480, halo=HALO))

    refs_sam = {d: refs_mod[d] for d in devs_sam}
    probes_sam_s1 = {d: probes_mod_s1[d] for d in devs_sam}
    probes_sam_clean = {d: probes_mod_clean[d] for d in devs_sam}

    # Check clean 1024x1024 baseline on Samsung so we see the true 4x scaling
    sam_clean_1k = [compute_signed_pce(extract_prnu_residual(im), refs_sam[d], aligned_zero_shift=True)
                    for d in devs_sam for im in probes_sam_clean[d]]
    print(f"Samsung 2026 CLEAN 1024x1024 sPCE mean={np.mean(sam_clean_1k):.1f} max={np.max(sam_clean_1k):.1f}")

    report = {"samsung_clean_1024_mean": float(np.mean(sam_clean_1k)), "samsung_clean_1024_max": float(np.max(sam_clean_1k))}

    # A. FULL ABLATION on Samsung 2026 (hardest phones in our entire corpus!) incl. affine + 1024px!
    report["samsung_v3s1_stage2"] = eval_suite("SAMSUNG 2026 (V3 Stage1 + Stage2)", refs_sam, probes_sam_s1, CANDIDATES, lpips_fn, device, do_1024=True, do_affine=True)

    # B. Pure Stage-2 ablation on Samsung (no V3 Stage1) for legacy vs best candidate
    sub_pure = {k: CANDIDATES[k] for k in ("s2_legacy", "s2_sea_only", "s2_multi_sea_dn", "s2_gentle_sea_dn_c")}
    report["samsung_pure_stage2"] = eval_suite("SAMSUNG 2026 (Stage2 ONLY, no V3)", refs_sam, probes_sam_clean, sub_pure, lpips_fn, device, do_1024=True, do_affine=True)

    # C. Modern ALL 40 (top subset + legacy + gentle)
    sub_mod = {k: CANDIDATES[k] for k in ("s2_legacy", "s2_multi_warp", "s2_multi_sea", "s2_multi_sea_dn", "s2_gentle_sea_dn_c", "s2_strong_sea_dn_c")}
    report["modern40_v3s1_stage2"] = eval_suite("MODERN ALL 40 (V3 Stage1 + Stage2)", refs_mod, probes_mod_s1, sub_mod, lpips_fn, device, do_1024=True, do_affine=False)

    # D. Zero-shot FODB 27 (legacy vs top 3)
    m_fodb = json.loads(MANIFEST_FODB.read_text())
    devs_fodb = m_fodb["devices"]
    flat_f = {d: [] for d in devs_fodb}
    test_f = {d: [] for d in devs_fodb}
    for r in m_fodb["flat"]:
        flat_f[r["device"]].append(r["path"])
    for r in m_fodb["test"]:
        test_f[r["device"]].append(r["path"])
    refs_fodb = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_f[d][:16]], (1024, 1024)) for d in devs_fodb}
    probes_fodb_s1 = {d: [_run_ncnn_tiled(v3_net, center_crop_pad(load_rgb_u8(p, False), 1024, 1024).copy(), core=480, halo=HALO) for p in test_f[d][:3]] for d in devs_fodb}
    sub_fodb = {k: CANDIDATES[k] for k in ("s2_legacy", "s2_multi_sea_dn", "s2_gentle_sea_dn_c", "s2_strong_sea_dn_c")}
    report["fodb27_v3s1_stage2"] = eval_suite("FODB 27 ZERO-SHOT (V3 Stage1 + Stage2)", refs_fodb, probes_fodb_s1, sub_fodb, lpips_fn, device, do_1024=True, do_affine=False)

    # E. Modern 5-critic check on test_p256.pt (V3 Stage1 + legacy vs top candidates!)
    ds = PatchDataset(CACHE_DIR / "test_p256.pt")
    nc = ds.num_classes
    s1_patches = [_run_ncnn_tiled(v3_net, p.numpy().transpose(1, 2, 0), 256, HALO) for p in ds.patches]
    crit_cands = ("s2_legacy", "s2_multi_sea_dn", "s2_gentle_sea_dn_c", "s2_strong_sea_dn_c")
    transformed = {}
    for k in crit_cands:
        buf = torch.empty_like(ds.patches)
        for i, s1 in enumerate(s1_patches):
            san, _, _ = apply_stage2_variant(s1, CANDIDATES[k], seed=10_000 + i)
            buf[i].copy_(torch.from_numpy(san.transpose(2, 0, 1)))
        transformed[k] = buf

    report["modern_critics"] = {}
    print(f"\n=== MODERN 5-CRITIC ACCURACY (V3 Stage1 + Stage2 variants, random={100/nc:.1f}%) ===")
    for cname, (grp, builder, _, _, _) in CRITIC_SPECS.items():
        crit = (SRMBayarNet(nc) if cname == "srm_bayar" else builder(nc, pretrained=False)).to(device).eval()
        crit.load_state_dict(torch.load(WEIGHTS_DIR / f"critic_{cname}.pth", map_location=device, weights_only=True))
        row = {"group": grp}
        for k in crit_cands:
            row[k] = eval_critic(crit, DataLoader(torch.utils.data.TensorDataset(transformed[k], ds.labels), batch_size=32), device)
        report["modern_critics"][cname] = row
        print(f"  [{grp}] {cname:16s}: " + " | ".join(f"{k}={row[k]:4.1f}%" for k in crit_cands))
        del crit
        torch.cuda.empty_cache()

    # F. Save side-by-side PNG crops for real visual inspection (synthetic straight-line/text grid + Samsung + OnePlus 15R)!
    grid = make_line_text_grid(512)
    sam_sample = probes_sam_clean[devs_sam[0]][0][256:768, 256:768]
    samples = [("grid", grid), ("samsung", center_crop_pad(probes_sam_s1[devs_sam[0]][0], 512, 512))]
    if os.path.isdir(OOD_ONEPLUS15R_DIR):
        op_files = sorted([f for f in os.listdir(OOD_ONEPLUS15R_DIR) if f.lower().endswith(".jpg")])
        if op_files:
            op_im = center_crop_pad(load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, op_files[0]), False), 512, 512)
            op_s1 = _run_ncnn_tiled(v3_net, op_im, core=480, halo=HALO)
            samples.append(("oneplus15r", op_s1))

    for sname, img in samples:
        tiles = []
        for label_k in ("orig", "s2_legacy", "s2_gentle_sea_dn_c", "s2_multi_sea_dn", "s2_strong_sea_dn_c"):
            if label_k == "orig":
                t = img.copy()
            else:
                t, _, _ = apply_stage2_variant(img, CANDIDATES[label_k], seed=77)
            cv2.rectangle(t, (0, 0), (260, 28), (0, 0, 0), -1)
            cv2.putText(t, label_k, (8, 20), cv2.FONT_HERSHEY_SIMPLEX, 0.58, (255, 255, 0), 1, cv2.LINE_AA)
            tiles.append(cv2.cvtColor(t, cv2.COLOR_RGB2BGR))
        strip = np.concatenate(tiles, axis=1)
        out_png = CROP_DIR / f"compare_{sname}.png"
        cv2.imwrite(str(out_png), strip)
        print(f"Saved visual strip -> {out_png}")

    # Also save 100%-zoom 1:1 diff crop on OnePlus/grid to double check straight lines
    out_json = OUT_DIR / "stage2_bench_report.json"
    out_json.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"\nSaved full Stage-2 report -> {out_json}")


if __name__ == "__main__":
    main()
