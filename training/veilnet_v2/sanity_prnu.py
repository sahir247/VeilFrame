"""Sanity-check extracted FODB real-sensor PRNU signal (incl. duplicate-sensor pairs) before training."""
import json
import os
import sys
import numpy as np

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, LAB_DIR)

from prnu_eval import estimate_fingerprint_from_flats, center_crop_pad, extract_prnu_residual, compute_signed_pce, evaluate_corpus_prnu
from train_lab import MANIFEST_PATH, load_rgb_u8


def main():
    manifest = json.load(open(MANIFEST_PATH))
    devs = manifest["devices"]
    flat_by = {d: [] for d in devs}
    test_by = {d: [] for d in devs}
    for r in manifest["flat"]:
        flat_by[r["device"]].append(r["path"])
    for r in manifest["test"]:
        test_by[r["device"]].append(r["path"])

    print(f"Enrolling {len(devs)} FODB devices (raw sensor orientation, 1024x1024 center crop)...")
    refs = {}
    probes = {}
    for d in devs:
        f_imgs = [load_rgb_u8(p, apply_exif_orientation=False) for p in flat_by[d][:16]]
        refs[d] = estimate_fingerprint_from_flats(f_imgs, crop_hw=(1024, 1024))
        probes[d] = [center_crop_pad(load_rgb_u8(p, apply_exif_orientation=False), 1024, 1024) for p in test_by[d][:4]]

    res = evaluate_corpus_prnu(refs, probes, crop_hw=(512, 512), run_scale_search=False)
    print(
        f"OVERALL FODB CLEAN PRNU: AUC={res['auc']:.4f} TPR@5%={res['tpr_at_fpr5']*100:.1f}% "
        f"TPR@60={res['tpr_pce60']*100:.1f}% FPR@60={res['fpr_pce60']*100:.1f}% "
        f"mean_same_sPCE={res['mean_same_spce']:.2f} median_same={res['median_same_spce']:.2f} "
        f"mean_diff={res['mean_diff_spce']:.2f} 6strip={res['mean_6strip_max_spce']:.2f}"
    )
    print("\nPer-device mean same-camera vs best impostor sPCE (512x512 center):")
    k512 = {d: refs[d][256:768, 256:768] for d in devs}
    for d in devs:
        s_same, s_best_imp, best_imp_name = [], [], ""
        for im in probes[d]:
            wq = extract_prnu_residual(center_crop_pad(im, 512, 512))
            s_same.append(compute_signed_pce(wq, k512[d], aligned_zero_shift=True))
        # Check mean against every other device to catch duplicate-sensor or alignment bugs
        imp_means = []
        for od in devs:
            if od == d:
                continue
            vals = [compute_signed_pce(extract_prnu_residual(center_crop_pad(im, 512, 512)), k512[od], aligned_zero_shift=True) for im in probes[d][:2]]
            imp_means.append((float(np.mean(vals)), od))
        best_m, best_od = max(imp_means)
        print(f"  {d:28s}: same={np.mean(s_same):8.2f} | max_impostor={best_m:7.2f} ({best_od})")


if __name__ == "__main__":
    main()
