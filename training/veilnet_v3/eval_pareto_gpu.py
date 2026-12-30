"""
GPU-first, low-RAM sequential Pareto evaluator for V3 Ep01 vs V3.1 Ep {01,03,06,09,12}.
- Peak host RAM < 500 MB (loads 1 model & 1 critic at a time, zero 8-thread CPU fanout).
- Runs Stage-1, scale search, affine search, and FFT PCE correlation on CUDA!
- Uses exact winning zero-squiggle Stage-2 (s2_smooth_12_r32).
- Saves side-by-side PNG visual strips (Samsung + OnePlus 15R real text) for human inspection.
"""
import gc
import json
import math
import os
from pathlib import Path
import sys
import time

import cv2
import lpips
import numpy as np
import pywt
import torch
import torch.nn.functional as F
from torch.utils.data import DataLoader
from sklearn.metrics import roc_auc_score

cv2.setNumThreads(1)

LAB_DIR = Path(__file__).resolve().parent
REPO_ROOT = LAB_DIR.parent.parent
sys.path.insert(0, str(REPO_ROOT / "training" / "veilnet_v2"))
sys.path.insert(0, str(LAB_DIR))

from models import VeilNetV2, SRMBayarNet
from prnu_eval import center_crop_pad, compute_signed_pce, estimate_fingerprint_from_flats, extract_prnu_residual
from train_lab import CRITIC_SPECS, OOD_ONEPLUS15R_DIR, PatchDataset, _visual_metrics, eval_critic, load_rgb_u8
from train_v3_modern import CACHE_DIR, HALO, MANIFEST_PATH, WEIGHTS_DIR, build_critic, stage1_v3, write_json
from train_v31_modern import DctSpectralCritic, RUN_DIR, WINNING_S2_CFG, CROP_DIR
from bench_stage2_smooth import apply_smooth_s2

V3_BEST_PTH = LAB_DIR / "runs" / "veilnet_v3" / "veilnet_v3_balanced_best.pth"


def make_db4_kernels_cuda(device):
    wv = pywt.Wavelet("db4")
    # Flip dec filters so F.conv2d matches pywt convolution orientation.
    lo = np.array(wv.dec_lo[::-1], dtype=np.float32)
    hi = np.array(wv.dec_hi[::-1], dtype=np.float32)
    rlo = np.array(wv.rec_lo, dtype=np.float32)
    rhi = np.array(wv.rec_hi, dtype=np.float32)
    dec = torch.tensor(np.stack([np.outer(lo, lo), np.outer(lo, hi), np.outer(hi, lo), np.outer(hi, hi)]), device=device)[:, None]
    rec = torch.tensor(np.stack([np.outer(rlo, rlo), np.outer(rlo, rhi), np.outer(rhi, rlo), np.outer(rhi, rhi)]), device=device)[:, None]
    return dec, rec


def zero_mean_total_cuda(w: torch.Tensor) -> torch.Tensor:
    # w: [B, H, W]
    w = w - w.mean(dim=-1, keepdim=True)
    w = w - w.mean(dim=-2, keepdim=True)
    out = w.clone()
    for r in (0, 1):
        for c in (0, 1):
            sub = out[:, r::2, c::2]
            out[:, r::2, c::2] = sub - sub.mean(dim=(-2, -1), keepdim=True)
    return out


def wiener_cuda(coeff: torch.Tensor, noise_var: float) -> torch.Tensor:
    # coeff: [B, 1, H, W]
    c2 = coeff * coeff
    min_var = None
    for win in (3, 5, 7, 9):
        pad = win // 2
        lm = F.avg_pool2d(F.pad(c2, (pad, pad, pad, pad), mode="reflect"), win, stride=1)
        lv = (lm - noise_var).clamp_min(0.0)
        min_var = lv if min_var is None else torch.minimum(min_var, lv)
    return coeff * (min_var / (min_var + noise_var + 1e-12))


def extract_residual_cuda(imgs_rgb01: torch.Tensor, dec_k: torch.Tensor, rec_k: torch.Tensor, sigma: float = 3.0, levels: int = 4) -> torch.Tensor:
    """
    Fast CUDA approximation/match to extract_prnu_residual (4-level db4 Wiener + ZM total).
    imgs_rgb01: [B, 3, H, W] in [0, 1] -> returns [B, H, W] residual in [0, 255] scale.
    """
    g = (0.299 * imgs_rgb01[:, 0] + 0.587 * imgs_rgb01[:, 1] + 0.114 * imgs_rgb01[:, 2]) * 255.0
    b, h, w = g.shape
    mult = 1 << levels
    ph = (mult - h % mult) % mult
    pw = (mult - w % mult) % mult
    gp = F.pad(g.unsqueeze(1), (0, pw, 0, ph), mode="reflect") if (ph or pw) else g.unsqueeze(1)
    nvar = sigma * sigma
    details = []
    ll = gp
    for _ in range(levels):
        # Pad 3 pixels on each side for len-8 db4 filter with stride 2
        lp = F.pad(ll, (3, 3, 3, 3), mode="reflect")
        sub = F.conv2d(lp, dec_k, stride=2)
        ll = sub[:, 0:1]
        details.append((wiener_cuda(sub[:, 1:2], nvar), wiener_cuda(sub[:, 2:3], nvar), wiener_cuda(sub[:, 3:4], nvar)))
    cur = ll
    for ch, cv_, cd in reversed(details):
        cat = torch.cat([cur, ch, cv_, cd], dim=1)
        # Transpose conv2d with output size = 2 * cur.shape
        up = F.conv_transpose2d(cat, rec_k, stride=2, padding=3)
        # Trim to 2x if needed
        th, tw = ch.shape[-2] * 2, ch.shape[-1] * 2
        cur = up[:, :, :th, :tw]
    res = g - cur[:, 0, :h, :w]
    return zero_mean_total_cuda(res)


def signed_pce_cuda(wq: torch.Tensor, kr: torch.Tensor, aligned_zero_shift: bool = True, excl: int = 5) -> torch.Tensor:
    """
    Exact Goljan-Fridrich circular FFT signed PCE on CUDA.
    wq, kr: [B, H, W] -> returns [B] signed PCE.
    """
    b, h, w = wq.shape
    w0 = wq - wq.mean(dim=(-2, -1), keepdim=True)
    k0 = kr - kr.mean(dim=(-2, -1), keepdim=True)
    nw = torch.linalg.vector_norm(w0.reshape(b, -1), dim=1)
    nk = torch.linalg.vector_norm(k0.reshape(b, -1), dim=1)
    fw = torch.fft.rfft2(w0, s=(h, w))
    fk = torch.fft.rfft2(k0, s=(h, w))
    corr = torch.fft.irfft2(fw * torch.conj(fk), s=(h, w)) / (nw * nk + 1e-12).view(b, 1, 1)
    if aligned_zero_shift:
        peak = corr[:, 0, 0]
        # Build mask excluding cyclic 11x11 around (0,0)
        yy = torch.arange(h, device=wq.device)[:, None]
        xx = torch.arange(w, device=wq.device)[None, :]
        dr = torch.minimum(yy, h - yy)
        dc = torch.minimum(xx, w - xx)
        m = (dr > excl) | (dc > excl)
        energy = (corr[:, m] ** 2).mean(dim=1)
    else:
        flat = corr.reshape(b, -1)
        pidx = flat.abs().argmax(dim=1)
        peak = flat.gather(1, pidx.unsqueeze(1)).squeeze(1)
        pr = (pidx // w).view(b, 1, 1)
        pc = (pidx % w).view(b, 1, 1)
        yy = torch.arange(h, device=wq.device).view(1, h, 1)
        xx = torch.arange(w, device=wq.device).view(1, 1, w)
        dr = torch.minimum((yy - pr).abs(), h - (yy - pr).abs())
        dc = torch.minimum((xx - pc).abs(), w - (xx - pc).abs())
        m = ((dr > excl) | (dc > excl)).float()
        energy = (corr * corr * m).sum(dim=(-2, -1)) / m.sum(dim=(-2, -1)).clamp_min(1.0)
    sign = torch.where(peak >= 0, torch.ones_like(peak), -torch.ones_like(peak))
    return sign * (peak * peak) / energy.clamp_min(1e-18)


def gpu_eval_samsung_prnu(san_list: list[np.ndarray], dev_names: list[str], refs_cpu: dict, device, dec_k, rec_k):
    """Runs s512, wide scaleSearch (0.985..1.030), 1k scaleSearch, and 5x5x3 affine search FULLY on CUDA!"""
    # Note: extract_prnu_residual on CPU for the exact reference K is already done; reuse refs_cpu directly!
    devs = sorted(refs_cpu.keys())
    refs_1k = {d: torch.from_numpy(refs_cpu[d]).to(device) for d in devs}
    refs_5 = {d: refs_1k[d][256:768, 256:768] for d in devs}

    s512_vals, diff_vals, wsc_vals, w1k_vals, aff_vals = [], [], [], [], []
    # Precompute normalized crop grids for 512 center of 1024
    yy5 = torch.linspace(-0.5, 0.5, 512, device=device)
    xx5 = torch.linspace(-0.5, 0.5, 512, device=device)
    gy5, gx5 = torch.meshgrid(yy5, xx5, indexing="ij")
    yy1 = torch.linspace(-1.0, 1.0, 1024, device=device)
    xx1 = torch.linspace(-1.0, 1.0, 1024, device=device)
    gy1, gx1 = torch.meshgrid(yy1, xx1, indexing="ij")

    scales_w = [float(s) for s in np.arange(0.985, 1.0301, 0.003)]
    scales_1k = [1.0, 1.004, 1.008, 1.012, 1.016, 1.020, 1.024]
    s_aff = (1.000, 1.006, 1.012, 1.018, 1.024)
    a_aff = (-0.25, 0.0, 0.25)

    for im, d in zip(san_list, dev_names):
        xt = torch.from_numpy(im.transpose(2, 0, 1)).to(device=device, dtype=torch.float32).unsqueeze(0) / 255.0
        kr5 = refs_5[d].unsqueeze(0)
        kr1 = refs_1k[d].unsqueeze(0)

        # 1. Exact center 512x512 sPCE (aligned) + 3 impostors
        w5 = extract_residual_cuda(xt[:, :, 256:768, 256:768], dec_k, rec_k)
        s512_vals.append(float(signed_pce_cuda(w5, kr5, aligned_zero_shift=True).item()))
        for od in [x for x in devs if x != d][:3]:
            diff_vals.append(float(signed_pce_cuda(w5, refs_5[od].unsqueeze(0), aligned_zero_shift=True).item()))

        # 2. Wide isotropic scaleSearch on 512x512 (batched on CUDA!)
        grids = torch.stack([torch.stack([gx5 / s, gy5 / s], dim=-1) for s in scales_w], dim=0)
        crops = F.grid_sample(xt.expand(len(scales_w), -1, -1, -1), grids, mode="bicubic", padding_mode="reflection", align_corners=False).clamp(0.0, 1.0)
        ws = extract_residual_cuda(crops, dec_k, rec_k)
        pces = signed_pce_cuda(ws, kr5.expand(len(scales_w), -1, -1), aligned_zero_shift=False).abs()
        wsc_vals.append(float(pces.max().item()))

        # 3. 1024x1024 scaleSearch (sequential on CUDA to keep VRAM < 400 MB)
        best1k = 0.0
        for s in scales_1k:
            g1 = torch.stack([gx1 / s, gy1 / s], dim=-1).unsqueeze(0)
            c1 = F.grid_sample(xt, g1, mode="bicubic", padding_mode="reflection", align_corners=False).clamp(0.0, 1.0)
            w1 = extract_residual_cuda(c1, dec_k, rec_k)
            best1k = max(best1k, float(signed_pce_cuda(w1, kr1, aligned_zero_shift=False).abs().item()))
        w1k_vals.append(best1k)

        # 4. 5x5x3 affine search (3 chunks of 25 on CUDA!)
        best_aff = 0.0
        for ang in a_aff:
            rad = math.radians(ang)
            ca, sa = math.cos(rad), math.sin(rad)
            glist = []
            for sx in s_aff:
                for sy in s_aff:
                    isx, isy = 1.0 / sx, 1.0 / sy
                    wx = (ca * gx5 + sa * gy5) * isx
                    wy = (-sa * gx5 + ca * gy5) * isy
                    glist.append(torch.stack([wx, wy], dim=-1))
            gb = torch.stack(glist, dim=0)
            cb = F.grid_sample(xt.expand(len(glist), -1, -1, -1), gb, mode="bilinear", padding_mode="reflection", align_corners=False).clamp(0.0, 1.0)
            wb = extract_residual_cuda(cb, dec_k, rec_k)
            best_aff = max(best_aff, float(signed_pce_cuda(wb, kr5.expand(len(glist), -1, -1), aligned_zero_shift=False).abs().max().item()))
        aff_vals.append(best_aff)

    auc = float(roc_auc_score([1] * len(s512_vals) + [0] * len(diff_vals), s512_vals + diff_vals))
    return dict(
        auc=auc,
        s512=float(np.mean(s512_vals)),
        wsc=float(np.mean(wsc_vals)),
        wsc_hit=float(np.mean([x >= 60.0 for x in wsc_vals])),
        w1k=float(np.mean(w1k_vals)),
        w1k_hit=float(np.mean([x >= 60.0 for x in w1k_vals])),
        aff=float(np.mean(aff_vals)),
        aff_hit=float(np.mean([x >= 60.0 for x in aff_vals])),
    )


@torch.no_grad()
def run_stage1_gpu(vn, img_rgb_u8: np.ndarray, device) -> np.ndarray:
    x = torch.from_numpy(img_rgb_u8.transpose(2, 0, 1)).to(device=device, dtype=torch.float32).unsqueeze(0) / 255.0
    pur = stage1_v3(vn, x).clamp(0.0, 1.0)[0]
    u8 = torch.floor(pur * 255.0 + 0.5).clamp(0, 255).to(torch.uint8).permute(1, 2, 0).cpu().numpy()
    return np.ascontiguousarray(u8)


def main():
    t_all = time.time()
    device = torch.device("cuda")
    dec_k, rec_k = make_db4_kernels_cuda(device)
    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()

    # Load ONLY Samsung 2026 (6 devs, 18 probes) — ~75 MB total RAM!
    m_mod = json.loads(MANIFEST_PATH.read_text())
    devs_sam = [d for d in m_mod["devices"] if m_mod["sources"][d] == "S26_2026"]
    flat_sam = {d: [] for d in devs_sam}
    test_sam = {d: [] for d in devs_sam}
    for r in m_mod["flat"]:
        if r["device"] in flat_sam:
            flat_sam[r["device"]].append(r["path"])
    for r in m_mod["test"]:
        if r["device"] in test_sam:
            test_sam[r["device"]].append(r["path"])
    refs_sam = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_sam[d][:16]], (1024, 1024)) for d in devs_sam}
    probes_sam = []
    dev_names = []
    for d in devs_sam:
        for p in test_sam[d][:3]:
            probes_sam.append(center_crop_pad(load_rgb_u8(p, False), 1024, 1024).copy())
            dev_names.append(d)

    # Sanity-check CUDA db4 residual PCE vs exact pywt prnu_eval on clean Samsung sample 0!
    c_cpu = compute_signed_pce(extract_prnu_residual(probes_sam[0][256:768, 256:768]), refs_sam[dev_names[0]][256:768, 256:768], aligned_zero_shift=True)
    with torch.no_grad():
        xt0 = torch.from_numpy(probes_sam[0][256:768, 256:768].transpose(2, 0, 1)).to(device=device, dtype=torch.float32).unsqueeze(0) / 255.0
        kr0 = torch.from_numpy(refs_sam[dev_names[0]][256:768, 256:768]).to(device).unsqueeze(0)
        c_gpu = float(signed_pce_cuda(extract_residual_cuda(xt0, dec_k, rec_k), kr0, aligned_zero_shift=True).item())
    print(f"PRNU CUDA sanity check (Samsung clean #0): CPU_pywt={c_cpu:.1f} vs CUDA_db4={c_gpu:.1f}")

    # Load OnePlus 15R real text probes (only 3 crops!)
    op_probes = []
    if os.path.isdir(OOD_ONEPLUS15R_DIR):
        from collections import Counter
        loaded = [(f, load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, f), False)) for f in sorted(os.listdir(OOD_ONEPLUS15R_DIR)) if f.lower().endswith(".jpg")]
        dom = Counter(im.shape[:2] for _, im in loaded).most_common(1)[0][0]
        matched = [im for _, im in loaded if im.shape[:2] == dom]
        if len(matched) >= 4:
            op_probes = [center_crop_pad(im, 1024, 1024).copy() for im in matched[len(matched)//2:]]

    # Load test_p256.pt ONCE (~115 MB)
    ds = PatchDataset(CACHE_DIR / "test_p256.pt")
    nc = ds.num_classes

    ckpts = [("v3_ep01", V3_BEST_PTH)] + [(f"v31_ep{ep:02d}", RUN_DIR / f"veilnet_v31_ep{ep:02d}.pth") for ep in (1, 3, 6, 9, 12)]
    ckpts = [(k, p) for k, p in ckpts if p.is_file()]

    strip_sam, strip_op = [], []
    sam_sample = probes_sam[0][256:768, 256:768]
    op_sample = op_probes[0][256:768, 256:768] if op_probes else None
    strip_sam.append(cv2.cvtColor(cv2.putText(sam_sample.copy(), "orig", (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2), cv2.COLOR_RGB2BGR))
    if op_sample is not None:
        strip_op.append(cv2.cvtColor(cv2.putText(op_sample.copy(), "orig", (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2), cv2.COLOR_RGB2BGR))

    report = {"sanity_cpu_vs_gpu": {"cpu_pywt": c_cpu, "gpu_db4": c_gpu}, "models": {}}
    critic_names = list(CRITIC_SPECS.keys()) + ["dct_spectral"]
    print(f"\n=== GPU-FIRST LOW-RAM PARETO EVAL ({len(ckpts)} models, s2_smooth_12_r32) ===")

    for tag, ck_path in ckpts:
        t0 = time.time()
        ck = torch.load(ck_path, map_location="cpu", weights_only=True)
        vn = VeilNetV2(**ck["config"]["model"]).to(device).eval()
        vn.load_state_dict(ck["state_dict"])

        # 1. Stage 1 on GPU + smooth Stage 2 on CPU (single-threaded, ~1s)
        s1_sam = [run_stage1_gpu(vn, im, device) for im in probes_sam]
        san_sam = [apply_smooth_s2(s1, WINNING_S2_CFG, seed=i + 1)[0] for i, s1 in enumerate(s1_sam)]

        # 2. PRNU wide scale + 1k + affine ALL on CUDA!
        pr = gpu_eval_samsung_prnu(san_sam, dev_names, refs_sam, device, dec_k, rec_k)

        # 3. Stage-1 visual quality on Samsung + OnePlus 15R
        sv = [_visual_metrics(center_crop_pad(o, 512, 512), center_crop_pad(s, 512, 512), lpips_fn, device) for o, s in zip(probes_sam, s1_sam)]
        sv_m = {k: float(np.mean([r[k] for r in sv])) for k in sv[0]}
        op_m = {}
        if op_probes:
            ov = [_visual_metrics(center_crop_pad(im, 512, 512), center_crop_pad(run_stage1_gpu(vn, im, device), 512, 512), lpips_fn, device) for im in op_probes]
            op_m = {k: float(np.mean([r[k] for r in ov])) for k in ov[0]}

        # 4. Save visual strip tiles
        s_t = run_stage1_gpu(vn, sam_sample, device)
        cv2.putText(s_t, tag, (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2)
        strip_sam.append(cv2.cvtColor(s_t, cv2.COLOR_RGB2BGR))
        if op_sample is not None:
            o_t = run_stage1_gpu(vn, op_sample, device)
            cv2.putText(o_t, tag, (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (255, 255, 0), 2)
            strip_op.append(cv2.cvtColor(o_t, cv2.COLOR_RGB2BGR))

        # 5. Transform 584 test patches with Stage 1 (GPU batched!) + smooth Stage 2 (CPU)
        buf = torch.empty_like(ds.patches)
        with torch.no_grad():
            for i0 in range(0, len(ds.patches), 32):
                xb = ds.patches[i0:i0 + 32].to(device, dtype=torch.float32) / 255.0
                pur = stage1_v3(vn, xb).clamp(0.0, 1.0)
                u8 = torch.floor(pur * 255.0 + 0.5).clamp(0, 255).to(torch.uint8).permute(0, 2, 3, 1).cpu().numpy()
                for j, arr in enumerate(u8):
                    san, _, _ = apply_smooth_s2(arr, WINNING_S2_CFG, seed=10_000 + i0 + j)
                    buf[i0 + j].copy_(torch.from_numpy(san.transpose(2, 0, 1)))

        # Free VeilNet before running critics ONE AT A TIME!
        del vn, ck, s1_sam, san_sam
        torch.cuda.empty_cache()

        dl = DataLoader(torch.utils.data.TensorDataset(buf, ds.labels), batch_size=32)
        c_row = {}
        for cname in critic_names:
            if cname == "dct_spectral":
                crit = DctSpectralCritic(nc).to(device).eval()
                crit.load_state_dict(torch.load(WEIGHTS_DIR / "critic_dct_spectral.pth", map_location=device, weights_only=True))
            else:
                crit = (SRMBayarNet(nc) if cname == "srm_bayar" else CRITIC_SPECS[cname][1](nc, pretrained=False)).to(device).eval()
                crit.load_state_dict(torch.load(WEIGHTS_DIR / f"critic_{cname}.pth", map_location=device, weights_only=True))
            c_row[cname] = eval_critic(crit, dl, device)
            del crit
            torch.cuda.empty_cache()
        del buf, dl
        gc.collect()

        report["models"][tag] = dict(samsung_prnu=pr, samsung_s1_vis=sv_m, oneplus15r_s1_vis=op_m, critics=c_row)
        print(
            f"  {tag:9s} | AUC={pr['auc']:.3f} s512={pr['s512']:4.1f} wsc={pr['wsc']:5.1f}({pr['wsc_hit']*100:4.1f}%) "
            f"1k={pr['w1k']:4.1f}({pr['w1k_hit']*100:4.1f}%) aff={pr['aff']:4.1f}({pr['aff_hit']*100:4.1f}%) "
            f"| SAM={sv_m['psnr']:.1f}/{sv_m['ssim']:.3f}/LP{sv_m['lpips']:.3f}/dE{sv_m['deltaE00']:.2f} "
            f"| OP={op_m.get('psnr',0):.1f}/LP{op_m.get('lpips',0):.3f}/dE{op_m.get('deltaE00',0):.2f} "
            f"| C(SRM={c_row['srm_bayar']:.1f} CNX={c_row['convnext_tiny']:.1f} EFF={c_row['efficientnet_b0']:.1f} "
            f"RN50={c_row['resnet50']:.1f} DN={c_row['densenet121']:.1f} DCT={c_row['dct_spectral']:.1f}) [{time.time()-t0:.1f}s]"
        )

    cv2.imwrite(str(CROP_DIR / "pareto_samsung_s1.png"), np.concatenate(strip_sam, axis=1))
    if strip_op:
        cv2.imwrite(str(CROP_DIR / "pareto_oneplus15r_s1.png"), np.concatenate(strip_op, axis=1))
    out = RUN_DIR / "pareto_eval_gpu.json"
    write_json(out, report)
    print(f"\nDONE in {time.time()-t_all:.1f}s -> {out}")


if __name__ == "__main__":
    main()
