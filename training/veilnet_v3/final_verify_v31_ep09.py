"""
Final honest low-RAM verification of winner veilnet_v31_ep09 vs v3_ep01 (both with s2_smooth_12_r32).
- Peak host RAM < 400 MB: single-threaded, streams 1 image at a time, frees immediately.
- Uses exact pywt prnu_eval.py math (no CUDA db4 approximation!).
- Runs Stage-1 on CUDA for 219 corpus probes + REAL NCNN FP16 CPU check on Samsung 2026 (18 probes) to prove parity!
- Runs Adaptive SRMBayarNet (800 matched patches, 8 ep) with Stage-1 on CUDA + real Stage-2 + JPEG!
"""
import gc
import json
import math
from pathlib import Path
import sys
import time

import cv2
import numpy as np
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
from prnu_eval import (
    center_crop_pad,
    compute_signed_pce,
    estimate_fingerprint_from_flats,
    extract_prnu_residual,
    compute_multiscale_search_pce,
)
from train_lab import PatchDataset, _run_ncnn_tiled, eval_critic, load_rgb_u8, set_seed
from train_v3_modern import CACHE_DIR, FODB_LAB, HALO, MANIFEST_PATH, stage1_v3, write_json
from train_v31_modern import RUN_DIR, WINNING_S2_CFG, load_ncnn
from bench_stage2_smooth import apply_smooth_s2
from bench_stage2_upgrades import compute_wide_scale_search

V31_PTH = RUN_DIR / "veilnet_v31_ep09.pth"
V31_PARAM = RUN_DIR / "v31_ep09.ncnn.param"
V31_BIN = RUN_DIR / "v31_ep09.ncnn.bin"
V3_PTH = LAB_DIR / "runs" / "veilnet_v3" / "veilnet_v3_balanced_best.pth"


@torch.no_grad()
def s1_gpu(vn, im_u8: np.ndarray, device) -> np.ndarray:
    x = torch.from_numpy(im_u8.transpose(2, 0, 1)).to(device=device, dtype=torch.float32).unsqueeze(0) / 255.0
    o = stage1_v3(vn, x).clamp(0.0, 1.0)[0]
    return np.ascontiguousarray(torch.floor(o * 255.0 + 0.5).clamp(0, 255).to(torch.uint8).permute(1, 2, 0).cpu().numpy())


def eval_manifest_streaming(label: str, manifest_path: Path, vn, device, source_filter=None, use_ncnn_net=None, check_1k=False):
    m = json.loads(manifest_path.read_text())
    devs = [d for d in m["devices"] if (not source_filter or m["sources"][d] == source_filter)]
    flat_by = {d: [] for d in devs}
    test_by = {d: [] for d in devs}
    for r in m["flat"]:
        if r["device"] in flat_by:
            flat_by[r["device"]].append(r["path"])
    for r in m["test"]:
        if r["device"] in test_by:
            test_by[r["device"]].append(r["path"])

    # Stream flat references -> keep only 1024x1024 float32 K_ref (4 MB/device, 160 MB max; release right after!)
    refs = {d: estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_by[d][:16]], (1024, 1024)) for d in devs}
    same, diff, wsc, sc1k = [], [], [], []
    seed = 0
    for d in devs:
        others = [od for od in devs if od != d]
        step = max(1, len(others) // 3)
        imps = others[::step][:3]
        k5 = refs[d][256:768, 256:768]
        for p in test_by[d][:3]:
            seed += 1
            im = center_crop_pad(load_rgb_u8(p, False), 1024, 1024).copy()
            s1 = _run_ncnn_tiled(use_ncnn_net, im, 480, HALO) if use_ncnn_net is not None else s1_gpu(vn, im, device)
            san = apply_smooth_s2(s1, WINNING_S2_CFG, seed=seed)[0]
            w5 = extract_prnu_residual(center_crop_pad(san, 512, 512))
            same.append(compute_signed_pce(w5, k5, aligned_zero_shift=True))
            for od in imps:
                diff.append(compute_signed_pce(w5, refs[od][256:768, 256:768], aligned_zero_shift=True))
            # Exact shift-tolerant wide scale search (0.985..1.030 step 0.003)
            wsc.append(compute_wide_scale_search(san, refs[d], (512, 512)))
            if check_1k:
                best1k = abs(compute_signed_pce(extract_prnu_residual(san), refs[d], aligned_zero_shift=False))
                for sc in (1.004, 1.008, 1.012, 1.016, 1.020, 1.024):
                    nh = int(round(1024 * sc))
                    cr = center_crop_pad(cv2.resize(san, (nh, nh), interpolation=cv2.INTER_CUBIC), 1024, 1024)
                    best1k = max(best1k, abs(compute_signed_pce(extract_prnu_residual(cr), refs[d], aligned_zero_shift=False)))
                sc1k.append(best1k)

    auc = float(roc_auc_score([1] * len(same) + [0] * len(diff), same + diff))
    out = dict(
        n_devices=len(devs), n_probes=seed, auc=auc,
        s512_mean=float(np.mean(same)), s512_max=float(np.max(same)),
        wsc_mean=float(np.mean(wsc)), wsc_max=float(np.max(wsc)), wsc_hit60=float(np.mean([x >= 60.0 for x in wsc])),
    )
    if check_1k:
        out.update(sc1k_mean=float(np.mean(sc1k)), sc1k_hit60=float(np.mean([x >= 60.0 for x in sc1k])))
    del refs
    gc.collect()
    s1k = f" 1k={out['sc1k_mean']:4.1f}({out['sc1k_hit60']*100:4.1f}%)" if check_1k else ""
    print(f"  {label:28s}: AUC={auc:.4f} s512={out['s512_mean']:5.2f} wsc={out['wsc_mean']:5.1f}({out['wsc_hit60']*100:4.1f}%){s1k}")
    return out


def eval_adaptive_srm(vn, device, tag: str):
    tr_ds = PatchDataset(CACHE_DIR / "train_p256.pt")
    te_ds = PatchDataset(CACHE_DIR / "test_p256.pt")
    nc = tr_ds.num_classes
    idx = torch.randperm(len(tr_ds), generator=torch.Generator().manual_seed(7))[:800]
    tr_p, tr_y = tr_ds.patches[idx], tr_ds.labels[idx]
    del tr_ds
    gc.collect()

    def _xform(patches, base_seed):
        out = torch.empty_like(patches)
        with torch.no_grad():
            for i0 in range(0, len(patches), 32):
                xb = patches[i0:i0 + 32].to(device, dtype=torch.float32) / 255.0
                pur = stage1_v3(vn, xb).clamp(0.0, 1.0)
                u8 = torch.floor(pur * 255.0 + 0.5).clamp(0, 255).to(torch.uint8).permute(0, 2, 3, 1).cpu().numpy()
                for j, arr in enumerate(u8):
                    san = apply_smooth_s2(arr, WINNING_S2_CFG, seed=base_seed + i0 + j)[0]
                    out[i0 + j].copy_(torch.from_numpy(san.transpose(2, 0, 1)))
        return out

    x_tr = _xform(tr_p, 20_000)
    x_te = _xform(te_ds.patches, 10_000)
    set_seed(99)
    adap = SRMBayarNet(nc).to(device)
    opt = torch.optim.AdamW(adap.parameters(), lr=1e-3)
    dl = DataLoader(torch.utils.data.TensorDataset(x_tr, tr_y), batch_size=32, shuffle=True)
    for _ in range(8):
        adap.train()
        for bx, by in dl:
            opt.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                loss = F.cross_entropy(adap(bx.to(device).float() / 255.0)[0], by.to(device))
            loss.backward()
            opt.step()
    acc = eval_critic(adap, DataLoader(torch.utils.data.TensorDataset(x_te, te_ds.labels), batch_size=32), device)
    del adap, opt, x_tr, x_te, tr_p, tr_y, te_ds
    torch.cuda.empty_cache()
    gc.collect()
    print(f"  Adaptive SRMBayarNet ({tag:8s}): {acc:5.2f}% (random={100/nc:.1f}%)")
    return acc


def main():
    t0 = time.time()
    device = torch.device("cuda")
    rep = {}

    for tag, pth in (("v31_ep09", V31_PTH), ("v3_ep01", V3_PTH)):
        print(f"\n=== EXACT PYWT + SMOOTH STAGE-2 VERIFICATION: {tag} ===")
        ck = torch.load(pth, map_location="cpu", weights_only=True)
        vn = VeilNetV2(**ck["config"]["model"]).to(device).eval()
        vn.load_state_dict(ck["state_dict"])
        r = {}
        r["samsung_gpu_s1"] = eval_manifest_streaming(f"{tag} SAM2026 (CUDA S1)", MANIFEST_PATH, vn, device, source_filter="S26_2026", check_1k=True)
        if tag == "v31_ep09":
            net = load_ncnn(V31_PARAM, V31_BIN)
            r["samsung_ncnn_fp16_s1"] = eval_manifest_streaming("v31_ep09 SAM2026 (NCNN FP16)", MANIFEST_PATH, None, device, source_filter="S26_2026", use_ncnn_net=net, check_1k=True)
            del net
            gc.collect()
        r["modern40"] = eval_manifest_streaming(f"{tag} MODERN ALL 40", MANIFEST_PATH, vn, device, check_1k=True)
        r["fodb27_zeroshot"] = eval_manifest_streaming(f"{tag} FODB 27 ZERO-SHOT", FODB_LAB / "dataset" / "split_manifest.json", vn, device, check_1k=True)
        r["adaptive_srm800"] = eval_adaptive_srm(vn, device, tag)
        rep[tag] = r
        del vn, ck
        torch.cuda.empty_cache()
        gc.collect()

    out = RUN_DIR / "final_verify_v31_ep09.json"
    write_json(out, rep)
    print(f"\nDONE in {time.time()-t0:.1f}s -> {out}")


if __name__ == "__main__":
    main()
