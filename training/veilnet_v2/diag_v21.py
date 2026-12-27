"""Diagnose (1) tile-seam max_err=15/255 cause and (2) real db4 PRNU physics on flat vs denoised outputs."""
import json
import math
import os
import sys
import cv2
import ncnn
import numpy as np
import torch

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, LAB_DIR)

from prnu_eval import estimate_fingerprint_from_flats, center_crop_pad, extract_prnu_residual, compute_signed_pce, compute_multiscale_search_pce
from train_lab import MANIFEST_PATH, WEIGHTS_DIR, load_rgb_u8, _run_ncnn_tiled


def main():
    manifest = json.load(open(MANIFEST_PATH))
    devs = manifest["devices"]

    # Load exported V2 NCNN FP16
    net = ncnn.Net()
    net.opt.use_fp16_packed = True
    net.opt.use_fp16_storage = True
    net.opt.use_fp16_arithmetic = True
    assert net.load_param(os.path.join(WEIGHTS_DIR, "veilnet_v2.ncnn.param")) == 0
    assert net.load_model(os.path.join(WEIGHTS_DIR, "veilnet_v2.ncnn.bin")) == 0

    # Pick a real photo (D05 iPhone6s test[0])
    real_p = [r["path"] for r in manifest["test"] if "iPhone6s" in r["device"]][0]
    real_img = center_crop_pad(load_rgb_u8(real_p, False), 1024, 1024)
    noise_img = np.random.RandomState(123).randint(0, 256, (1024, 1024, 3), dtype=np.uint8)

    print("=== 1. Tile-seam diagnosis: Real photo vs pure white noise ===")
    for name, img in [("real_iPhone6s", real_img), ("white_noise", noise_img)]:
        # Compare tiled(core=480, halo=H) against full(core=1024, halo=0)
        full = _run_ncnn_tiled(net, img, core=1024, halo=0).astype(np.float32)
        for halo in (16, 24, 32):
            tiled = _run_ncnn_tiled(net, img, core=480, halo=halo).astype(np.float32)
            d = np.abs(full - tiled)
            # Separate inner-tile boundary (x/y near 480, 960) vs outer image border (x/y < 32 or > 992)
            inner_d = d[32:992, 32:992]
            seam_c = np.concatenate([d[32:992, 478:482], d[32:992, 958:962]], axis=1)
            seam_r = np.concatenate([d[478:482, 32:992], d[958:962, 32:992]], axis=0)
            outer_mask = np.ones((1024, 1024), dtype=bool)
            outer_mask[32:992, 32:992] = False
            outer_max = float(d[outer_mask].max())
            inner_max = float(inner_d.max())
            seam_max = float(max(seam_c.max(), seam_r.max()))
            print(f"  {name:14s} halo={halo:2d}: outer_border_max={outer_max:5.2f} | interior_max={inner_max:5.2f} | seam_480_960_max={seam_max:5.2f} | mean={d.mean():.4f}")

    # Check if Stage-1 pure NLM/bilateral/Gaussian denoising can kill REAL db4 PRNU on strong phones!
    print("\n=== 2. Physics check: Can pure spatial denoising kill REAL db4 PRNU without Stage-2 warp? ===")
    test_devs = ["D11_Samsung_GalaxyJ3_1", "D02_LG_OptimusL50_1", "D04_LG_G3_1", "D05_Apple_iPhone6s_1", "D19_Apple_iPhone8Plus_1"]
    refs, probes = {}, {}
    for d in test_devs:
        f_paths = [r["path"] for r in manifest["flat"] if r["device"] == d][:16]
        t_paths = [r["path"] for r in manifest["test"] if r["device"] == d][:3]
        refs[d] = estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in f_paths], (1024, 1024))
        probes[d] = [center_crop_pad(load_rgb_u8(p, False), 1024, 1024) for p in t_paths]

    def test_proc(label, fn):
        pces, psnrs = [], []
        for d in test_devs:
            k512 = refs[d][256:768, 256:768]
            for im in probes[d]:
                pr = fn(im)
                w = extract_prnu_residual(center_crop_pad(pr, 512, 512))
                pces.append(compute_signed_pce(w, k512, aligned_zero_shift=True))
                mse = float(np.mean(((im.astype(np.float32) - pr.astype(np.float32)) / 255.0) ** 2))
                psnrs.append(10.0 * math.log10(1.0 / max(mse, 1e-12)) if mse > 0 else 99.0)
        print(f"  {label:28s}: mean_sPCE={np.mean(pces):8.2f} median={np.median(pces):7.2f} max={np.max(pces):8.2f} | PSNR={np.mean(psnrs):5.2f}dB")

    test_proc("clean", lambda im: im)
    test_proc("v2_stage1 (current)", lambda im: _run_ncnn_tiled(net, im, core=480, halo=24))
    test_proc("gauss_blur sigma=0.7", lambda im: cv2.GaussianBlur(im, (5, 5), 0.7))
    test_proc("gauss_blur sigma=1.0", lambda im: cv2.GaussianBlur(im, (5, 5), 1.0))
    test_proc("gauss_blur sigma=1.3", lambda im: cv2.GaussianBlur(im, (7, 7), 1.3))
    test_proc("bilateral d=5 sc=18 ss=1.5", lambda im: cv2.bilateralFilter(im, 5, 18, 1.5))
    test_proc("bilateral d=7 sc=25 ss=2.5", lambda im: cv2.bilateralFilter(im, 7, 25, 2.5))
    test_proc("NLM h=5", lambda im: cv2.fastNlMeansDenoisingColored(im, None, 5, 5, 7, 15))
    test_proc("NLM h=8", lambda im: cv2.fastNlMeansDenoisingColored(im, None, 8, 8, 7, 15))
    # Also check: what does v2_stage1 + subtle local non-uniform pixel-phase shift (0.6px)?
    print("\n  (Per-device clean -> v2_stage1 -> bilateral_7_25 -> NLM_h8):")
    for d in test_devs:
        k512 = refs[d][256:768, 256:768]
        cs, vs, bs, ns = [], [], [], []
        for im in probes[d]:
            cs.append(compute_signed_pce(extract_prnu_residual(center_crop_pad(im, 512, 512)), k512, aligned_zero_shift=True))
            vs.append(compute_signed_pce(extract_prnu_residual(center_crop_pad(_run_ncnn_tiled(net, im, 480, 24), 512, 512)), k512, aligned_zero_shift=True))
            bs.append(compute_signed_pce(extract_prnu_residual(center_crop_pad(cv2.bilateralFilter(im, 7, 25, 2.5), 512, 512)), k512, aligned_zero_shift=True))
            ns.append(compute_signed_pce(extract_prnu_residual(center_crop_pad(cv2.fastNlMeansDenoisingColored(im, None, 8, 8, 7, 15), 512, 512)), k512, aligned_zero_shift=True))
        print(f"    {d:28s}: clean={np.mean(cs):8.1f} v2={np.mean(vs):8.1f} bilat={np.mean(bs):8.1f} nlm8={np.mean(ns):8.1f}")


if __name__ == "__main__":
    main()
