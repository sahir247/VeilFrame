"""
Fast Stage-2 smooth zero-squiggle warp benchmark (~2 min).
Fixes the wavy-text defect found in bench_stage2_upgrades.py visual inspection:
replaces high-frequency div=6 elastic jitter (strain 0.30-0.51) with:
- Asymmetric fractional scale (sx != sy)
- Smooth radial lens distortion (k1, indistinguishable from optical lens distortion)
- Tiny rotation
- Fixed low-frequency smooth control grid (e.g. 16x16 or 12x12, blurred, strain <= 0.06!)
"""
from concurrent.futures import ThreadPoolExecutor
import json
import math
from pathlib import Path
import sys
import time

import cv2
import lpips
import ncnn
import numpy as np
import torch
from sklearn.metrics import roc_auc_score

LAB_DIR = Path(__file__).resolve().parent
REPO_ROOT = LAB_DIR.parent.parent
sys.path.insert(0, str(REPO_ROOT / "training" / "veilnet_v2"))

from prnu_eval import center_crop_pad, compute_signed_pce, estimate_fingerprint_from_flats, extract_prnu_residual
from train_lab import OOD_ONEPLUS15R_DIR, _run_ncnn_tiled, _visual_metrics, load_rgb_u8
from bench_stage2_upgrades import (
    HALO, MANIFEST_MODERN, V3_DIR, compute_affine_search_pce, compute_local_block_max_pce,
    compute_wide_scale_search, load_ncnn, make_line_text_grid,
)

OUT_DIR = LAB_DIR / "stage2_bench_smooth"
OUT_DIR.mkdir(parents=True, exist_ok=True)


def build_smooth_warp(h: int, w: int, rng: np.random.Generator, cfg: dict) -> tuple[np.ndarray, np.ndarray, dict]:
    if cfg.get("legacy"):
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
        map_x = dx + ((1.0 - iso) * 0.5 * w + shx + np.arange(w, dtype=np.float32)[None, :] * iso)
        map_y = dy + ((1.0 - iso) * 0.5 * h + shy + np.arange(h, dtype=np.float32)[:, None] * iso)
    else:
        s_lo, s_hi, min_gap = cfg["s_lo"], cfg["s_hi"], cfg["min_gap"]
        sa = float(rng.uniform(s_lo, s_hi - min_gap))
        sb = float(rng.uniform(max(sa + min_gap, s_lo + min_gap), s_hi))
        sx, sy = (sa, sb) if rng.random() < 0.5 else (sb, sa)
        ang = float(rng.uniform(-cfg["rot_deg"], cfg["rot_deg"])) * (math.pi / 180.0)
        ca, sa_r = math.cos(ang), math.sin(ang)

        cx0 = (w - 1) * 0.5
        cy0 = (h - 1) * 0.5
        nx = ((np.arange(w, dtype=np.float32) - cx0) / max(1.0, cx0))[None, :]
        ny = ((np.arange(h, dtype=np.float32) - cy0) / max(1.0, cy0))[:, None]
        r2 = nx * nx + ny * ny

        k1 = float(rng.uniform(cfg["k1_lo"], cfg["k1_hi"])) * (1.0 if rng.random() < 0.5 else -1.0)
        # Apply a slightly larger global margin when k1 > 0 so corners stay strictly in-bounds (zero reflect edge!).
        margin = max(0.0, 1.5 * k1) if k1 > 0 else 0.0
        eff_sx = min(sx, 0.996 - margin)
        eff_sy = min(sy, 0.996 - margin)
        rad = 1.0 + k1 * (r2 - 0.5)
        rx = (ca * nx - sa_r * ny) * eff_sx * rad
        ry = (sa_r * nx + ca * ny) * eff_sy * rad
        shx = float(rng.uniform(-0.5, 0.5))
        shy = float(rng.uniform(-0.5, 0.5))
        map_x = rx * cx0 + cx0 + shx
        map_y = ry * cy0 + cy0 + shy

        # Resolution-invariant smooth low-frequency displacement grid (fixed control count, NOT w//6!)
        # 14x14 control points over the image means text letters remain completely flat and straight!
        if cfg["rms"] > 0:
            gn = cfg["grid_n"]
            ex = cv2.GaussianBlur(rng.normal(0.0, 1.0, (gn, gn)).astype(np.float32), (5, 5), 1.4, borderType=cv2.BORDER_REFLECT_101)
            ey = cv2.GaussianBlur(rng.normal(0.0, 1.0, (gn, gn)).astype(np.float32), (5, 5), 1.4, borderType=cv2.BORDER_REFLECT_101)
            # Scale RMS proportional to min(h, w) / 1024 so strain stays constant across resolutions!
            scale_ref = min(h, w) / 1024.0
            target_rms = cfg["rms"] * max(0.5, scale_ref)
            ex = (ex - ex.mean()) * (target_rms / (ex.std() + 1e-6))
            ey = (ey - ey.mean()) * (target_rms / (ey.std() + 1e-6))
            dx = cv2.resize(ex, (w, h), interpolation=cv2.INTER_CUBIC)
            dy = cv2.resize(ey, (w, h), interpolation=cv2.INTER_CUBIC)
            # Hard strain safety clamp: scale down if random draw exceeds max_strain_cap
            gx = np.abs(np.diff(dx, axis=1))
            gy = np.abs(np.diff(dy, axis=0))
            peak_grad = float(max(gx.max(), gy.max()))
            cap = cfg.get("strain_cap", 0.05)
            if peak_grad > cap:
                f = cap / peak_grad
                dx *= f
                dy *= f
            map_x = map_x + dx
            map_y = map_y + dy

    gx = np.abs(np.diff(map_x, axis=1) - 1.0)
    gy = np.abs(np.diff(map_y, axis=0) - 1.0)
    # Also measure 2nd derivative (curvature = waviness of straight lines!)
    cx2 = np.abs(np.diff(map_x, n=2, axis=1))
    cy2 = np.abs(np.diff(map_y, n=2, axis=0))
    return map_x.astype(np.float32), map_y.astype(np.float32), {
        "max_strain": float(max(gx.max(), gy.max())),
        "p99_strain": float(max(np.quantile(gx, 0.99), np.quantile(gy, 0.99))),
        "max_curv": float(max(cx2.max(), cy2.max())),
    }


def apply_smooth_s2(img_rgb_u8: np.ndarray, cfg: dict, seed: int = 0):
    rng = np.random.default_rng(seed)
    bgr = cv2.cvtColor(img_rgb_u8, cv2.COLOR_RGB2BGR)
    h, w = bgr.shape[:2]
    mx, my, st = build_smooth_warp(h, w, rng, cfg)
    warped = cv2.remap(bgr, mx, my, cv2.INTER_CUBIC, borderMode=cv2.BORDER_REFLECT_101)
    orig_w = cv2.cvtColor(warped, cv2.COLOR_BGR2RGB)
    out = warped.copy()
    eps = cfg.get("twist_eps", 0.0012)
    m = np.eye(3, dtype=np.float32) + rng.uniform(-eps, eps, (3, 3)).astype(np.float32)
    out = cv2.transform(out, m)
    ycrcb = cv2.cvtColor(out, cv2.COLOR_BGR2YCrCb)
    y, cr, cb = cv2.split(ycrcb)
    cr = cv2.GaussianBlur(cr, (3, 3), 0.65, borderType=cv2.BORDER_REFLECT_101)
    cb = cv2.GaussianBlur(cb, (3, 3), 0.65, borderType=cv2.BORDER_REFLECT_101)
    gamma = float(rng.uniform(0.996, 1.004))
    idx = np.arange(256, dtype=np.float32) / 255.0
    sc = np.clip(idx + 0.012 * np.sin(2.0 * np.pi * idx), 0.0, 1.0)
    lut = np.clip(np.rint(np.power(sc, gamma) * 255.0), 0, 255).astype(np.uint8)
    y = cv2.LUT(y, lut)
    out = cv2.cvtColor(cv2.merge([y, cr, cb]), cv2.COLOR_YCrCb2BGR)
    ok, buf = cv2.imencode(".jpg", out, [int(cv2.IMWRITE_JPEG_QUALITY), 89, int(cv2.IMWRITE_JPEG_OPTIMIZE), 1])
    if not ok:
        raise RuntimeError("JPEG encode failed")
    return cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB), orig_w, st


CFGS = {
    "s2_legacy": dict(legacy=True),
    "s2_asym_rad_only": dict(s_lo=0.978, s_hi=0.993, min_gap=0.006, rot_deg=0.25, k1_lo=0.010, k1_hi=0.020, rms=0.0, grid_n=12),
    "s2_smooth_12_r18": dict(s_lo=0.978, s_hi=0.993, min_gap=0.006, rot_deg=0.25, k1_lo=0.010, k1_hi=0.020, rms=1.8, grid_n=12, strain_cap=0.035),
    "s2_smooth_16_r24": dict(s_lo=0.974, s_hi=0.992, min_gap=0.007, rot_deg=0.30, k1_lo=0.012, k1_hi=0.024, rms=2.4, grid_n=16, strain_cap=0.045),
    "s2_smooth_12_r32": dict(s_lo=0.974, s_hi=0.992, min_gap=0.007, rot_deg=0.30, k1_lo=0.012, k1_hi=0.024, rms=3.2, grid_n=12, strain_cap=0.045),
    "s2_smooth_12_r32_n": dict(s_lo=0.974, s_hi=0.992, min_gap=0.007, rot_deg=0.30, k1_lo=0.012, k1_hi=0.024, rms=3.2, grid_n=12, strain_cap=0.045, twist_eps=0.0035),
}


def main():
    cv2.setNumThreads(1)
    device = torch.device("cuda")
    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()
    v3_net = load_ncnn(V3_DIR / "veilnet_v3_balanced.ncnn.param", V3_DIR / "veilnet_v3_balanced.ncnn.bin")

    m_mod = json.loads(MANIFEST_MODERN.read_text())
    devs_sam = [d for d in m_mod["devices"] if m_mod["sources"][d] == "S26_2026"]
    flat_sam = {d: [] for d in devs_sam}
    test_sam = {d: [] for d in devs_sam}
    for r in m_mod["flat"]:
        if r["device"] in flat_sam:
            flat_sam[r["device"]].append(r["path"])
    for r in m_mod["test"]:
        if r["device"] in test_sam:
            test_sam[r["device"]].append(r["path"])
    refs = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_sam[d][:16]], (1024, 1024)) for d in devs_sam}
    k512 = {d: refs[d][256:768, 256:768] for d in devs_sam}
    probes = {}
    for d in devs_sam:
        probes[d] = [_run_ncnn_tiled(v3_net, center_crop_pad(load_rgb_u8(p, False), 1024, 1024).copy(), core=480, halo=HALO) for p in test_sam[d][:3]]

    tasks = []
    sd = 0
    for d in devs_sam:
        imps = [od for od in devs_sam if od != d][:3]
        for im in probes[d]:
            sd += 1
            tasks.append((sd, d, im, imps))

    rep = {}
    print("=== SMOOTH ZERO-SQUIGGLE STAGE-2 BENCHMARK (Samsung 2026, V3 Stage1 + Stage2) ===")
    for cname, cfg in CFGS.items():
        t0 = time.time()

        def _proc(item):
            s, d, im, imps = item
            san, orig_w, st = apply_smooth_s2(im, cfg, seed=s)
            w512 = extract_prnu_residual(center_crop_pad(san, 512, 512))
            s5 = compute_signed_pce(w512, k512[d], aligned_zero_shift=True)
            df = [compute_signed_pce(w512, k512[od], aligned_zero_shift=True) for od in imps]
            wsc = compute_wide_scale_search(san, refs[d], (512, 512))
            blk = compute_local_block_max_pce(san, refs[d], tile=128, crop_hw=(512, 512))
            w1k = abs(compute_signed_pce(extract_prnu_residual(center_crop_pad(san, 1024, 1024)), refs[d], aligned_zero_shift=False))
            for sc in (1.004, 1.008, 1.012, 1.016, 1.020, 1.024):
                nh = int(round(1024 * sc))
                cr = center_crop_pad(cv2.resize(san, (nh, nh), interpolation=cv2.INTER_CUBIC), 1024, 1024)
                w1k = max(w1k, abs(compute_signed_pce(extract_prnu_residual(cr), refs[d], aligned_zero_shift=False)))
            aff = compute_affine_search_pce(san, refs[d], (512, 512))
            return s5, df, wsc, blk, w1k, aff, st, center_crop_pad(orig_w, 512, 512), center_crop_pad(san, 512, 512)

        with ThreadPoolExecutor(max_workers=8) as ex:
            outs = list(ex.map(_proc, tasks))

        s512 = [o[0] for o in outs]
        diff = [x for o in outs for x in o[1]]
        wsc = [o[2] for o in outs]
        blk = [o[3] for o in outs]
        w1k = [o[4] for o in outs]
        aff = [o[5] for o in outs]
        st_m = float(np.mean([o[6]["max_strain"] for o in outs]))
        cv_m = float(np.mean([o[6]["max_curv"] for o in outs]))
        auc = float(roc_auc_score([1] * len(s512) + [0] * len(diff), s512 + diff))
        va = [_visual_metrics(o[7], o[8], lpips_fn, device) for o in outs]
        va_m = {k: float(np.mean([r[k] for r in va])) for k in va[0]}
        rep[cname] = dict(auc=auc, s512=float(np.mean(s512)), wsc=float(np.mean(wsc)), wsc_hit=float(np.mean([x >= 60 for x in wsc])),
                          blk=float(np.mean(blk)), blk_hit=float(np.mean([x >= 60 for x in blk])),
                          w1k=float(np.mean(w1k)), w1k_hit=float(np.mean([x >= 60 for x in w1k])),
                          aff=float(np.mean(aff)), aff_hit=float(np.mean([x >= 60 for x in aff])),
                          vis_aligned=va_m, max_strain=st_m, max_curv=cv_m)
        print(
            f"  {cname:20s} AUC={auc:.3f} s512={rep[cname]['s512']:5.1f} wsc={rep[cname]['wsc']:5.1f}({rep[cname]['wsc_hit']*100:4.1f}%) "
            f"blk={rep[cname]['blk']:4.1f}({rep[cname]['blk_hit']*100:4.1f}%) 1k={rep[cname]['w1k']:4.1f}({rep[cname]['w1k_hit']*100:4.1f}%) "
            f"aff={rep[cname]['aff']:4.1f}({rep[cname]['aff_hit']*100:4.1f}%) | "
            f"aPSNR={va_m['psnr']:4.1f} aLP={va_m['lpips']:.3f} aDE={va_m['deltaE00']:.2f} "
            f"str={st_m:.3f} curv={cv_m:.4f} [{time.time()-t0:.0f}s]"
        )

    # Save visual comparison PNGs (grid + real OnePlus 15R text photo!)
    grid = make_line_text_grid(512)
    op_files = sorted([f for f in Path(OOD_ONEPLUS15R_DIR).iterdir() if f.suffix.lower() == ".jpg"])
    op_im = center_crop_pad(load_rgb_u8(str(op_files[0]), False), 512, 512)
    op_s1 = _run_ncnn_tiled(v3_net, op_im, core=480, halo=HALO)
    for sname, im in (("grid", grid), ("oneplus15r", op_s1)):
        tiles = []
        for lk in ("orig", "s2_legacy", "s2_asym_rad_only", "s2_smooth_12_r18", "s2_smooth_16_r24", "s2_smooth_12_r32"):
            t = im.copy() if lk == "orig" else apply_smooth_s2(im, CFGS[lk], seed=77)[0]
            cv2.rectangle(t, (0, 0), (260, 28), (0, 0, 0), -1)
            cv2.putText(t, lk, (8, 20), cv2.FONT_HERSHEY_SIMPLEX, 0.56, (255, 255, 0), 1, cv2.LINE_AA)
            tiles.append(cv2.cvtColor(t, cv2.COLOR_RGB2BGR))
        p = OUT_DIR / f"smooth_{sname}.png"
        cv2.imwrite(str(p), np.concatenate(tiles, axis=1))
        print(f"Saved {p}")

    (OUT_DIR / "report.json").write_text(json.dumps(rep, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
