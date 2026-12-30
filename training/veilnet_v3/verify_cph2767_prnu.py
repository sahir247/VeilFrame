"""
Privacy-safe multi-shot PRNU verification on real CPH2767 (OnePlus 15R) camera photos.
- Pulls a sample of standard 12 MP IMG*.jpg files (2.0-7.0 MB) into a temporary directory.
- Never displays, inspects visually, logs filenames with content, or commits any user photo.
- Deletes ALL pulled temp photos in finally{}.
- Groups by exact (W, H) raw sensor dimensions, picks smoothest/brightest enrollment shots vs held-out probes,
  and checks clean vs v31_ep09 NCNN FP16 + s2_smooth_12_r32 (plus 3 impostor cameras from Modern 40 corpus).
"""
from collections import Counter
import json
from pathlib import Path
import shutil
import subprocess
import sys

import cv2
import numpy as np
from sklearn.metrics import roc_auc_score

cv2.setNumThreads(1)

LAB_DIR = Path(__file__).resolve().parent
REPO_ROOT = LAB_DIR.parent.parent
sys.path.insert(0, str(REPO_ROOT / "training" / "veilnet_v2"))
sys.path.insert(0, str(LAB_DIR))

from prnu_eval import (
    center_crop_pad,
    compute_signed_pce,
    estimate_fingerprint_from_flats,
    extract_prnu_residual,
)
from train_lab import _run_ncnn_tiled, load_rgb_u8
from train_v31_modern import WINNING_S2_CFG, load_ncnn, write_json
from bench_stage2_smooth import apply_smooth_s2
from bench_stage2_upgrades import compute_wide_scale_search

TMP_DIR = LAB_DIR / "cph2767_prnu_tmp"
MODEL_PARAM = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "models" / "veilnet" / "veilnet_nano.ncnn.param"
MODEL_BIN = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "models" / "veilnet" / "veilnet_nano.ncnn.bin"
MANIFEST_MOD = LAB_DIR / "dataset" / "split_manifest.json"
OUT_JSON = LAB_DIR / "runs" / "veilnet_v31" / "cph2767_multishot_prnu.json"


def smoothness_score(rgb_u8: np.ndarray) -> tuple[float, float]:
    """Returns (mean_luma_01, high_freq_std) on center 1024x1024 crop; lower std & mid-brightness = cleaner PRNU."""
    crop = center_crop_pad(rgb_u8, 1024, 1024)
    g = 0.299 * crop[:, :, 0] + 0.587 * crop[:, :, 1] + 0.114 * crop[:, :, 2]
    lap = cv2.Laplacian(g.astype(np.float32), cv2.CV_32F)
    return float(g.mean() / 255.0), float(lap.std())


def main():
    if TMP_DIR.exists():
        shutil.rmtree(TMP_DIR)
    TMP_DIR.mkdir(parents=True)
    try:
        # List non-trashed standard main-sensor IMG*.jpg files (2-7 MB)
        raw = subprocess.check_output(
            ["adb", "shell", "ls -l /sdcard/DCIM/Camera/IMG*.jpg 2>/dev/null"],
            text=True, encoding="utf-8", errors="replace",
        )
        candidates = []
        for line in raw.splitlines():
            parts = line.split()
            if len(parts) < 8:
                continue
            try:
                sz = int(parts[4])
            except ValueError:
                continue
            path = parts[-1]
            if "/.trashed" in path or not path.endswith(".jpg"):
                continue
            if 2_000_000 <= sz <= 7_000_000:
                candidates.append(path)
        print(f"Found {len(candidates)} candidate 2-7 MB JPEGs on CPH2767")
        # Evenly sample up to 60 across the timeline for scene diversity
        step = max(1, len(candidates) / 60.0)
        picked = [candidates[int(i * step)] for i in range(min(60, len(candidates)))]
        # Deduplicate while preserving order
        seen = set()
        picked = [p for p in picked if not (p in seen or seen.add(p))]

        pulled = []
        for idx, remote in enumerate(picked):
            local = TMP_DIR / f"shot_{idx:03d}.jpg"
            r = subprocess.run(["adb", "pull", remote, str(local)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if r.returncode == 0 and local.is_file() and local.stat().st_size > 1_000_000:
                pulled.append(local)
        print(f"Temporarily pulled {len(pulled)} photos into untracked tmp dir (will delete on exit)")

        # Group strictly by exact pixel dimensions (main sensor 3072x4096 vs 4096x3072 vs ultrawide 3264x2448)
        meta = []
        for p in pulled:
            try:
                im = load_rgb_u8(str(p), apply_exif_orientation=False)
                h, w = im.shape[:2]
                mean_y, lap_std = smoothness_score(im)
                # Keep well-exposed frames (not night black / blown white)
                ok_exp = 0.15 <= mean_y <= 0.88
                meta.append((p, (w, h), mean_y, lap_std, ok_exp))
            except Exception:
                continue

        counts = Counter(m[1] for m in meta if m[4])
        print(f"Well-exposed shape counts: {dict(counts)}")
        if not counts:
            print("No usable well-exposed photos found.")
            return
        dom_shape, dom_n = counts.most_common(1)[0]
        group = [m for m in meta if m[1] == dom_shape and m[4]]
        # Sort by smoothness (lowest Laplacian std first for cleanest reference enrollment!)
        group.sort(key=lambda m: m[3])
        print(f"Dominant raw sensor shape: {dom_shape} (n={dom_n}); smoothest lap_std={group[0][3]:.2f}, median={group[len(group)//2][3]:.2f}, roughest={group[-1][3]:.2f}")
        if dom_n < 16:
            print(f"Only {dom_n} matched frames (need >= 16 for multi-shot enrollment + probes).")
            return

        n_enroll = min(20, max(12, int(dom_n * 0.6)))
        enroll_paths = [m[0] for m in group[:n_enroll]]
        # Strictly held-out probes: take next up to 12 frames (mix of smooth & natural!)
        probe_paths = [m[0] for m in group[n_enroll:n_enroll + 12]]
        print(f"Enrollment={len(enroll_paths)} smoothest shots, Held-out probes={len(probe_paths)} shots (zero overlap)")

        k_ref_1k = estimate_fingerprint_from_flats([load_rgb_u8(str(p), False) for p in enroll_paths], (1024, 1024))
        k_ref_512 = k_ref_1k[256:768, 256:768]

        # Impostor references from Modern 40 corpus (3 distinct phones)
        m_mod = json.loads(MANIFEST_MOD.read_text())
        imp_devs = [d for d in m_mod["devices"] if m_mod["sources"][d] == "S26_2026"][:3]
        flat_mod = {d: [] for d in imp_devs}
        for r in m_mod["flat"]:
            if r["device"] in flat_mod:
                flat_mod[r["device"]].append(r["path"])
        imp_k512 = [estimate_fingerprint_from_flats([load_rgb_u8(p, False) for p in flat_mod[d][:12]], (1024, 1024))[256:768, 256:768] for d in imp_devs]

        net = load_ncnn(MODEL_PARAM, MODEL_BIN)
        res = {"device": "CPH2767 (OnePlus 15R)", "dom_shape": list(dom_shape), "n_enroll": len(enroll_paths), "n_probes": len(probe_paths), "modes": {}}

        for mode in ("clean", "stage2_only", "v31_stage1", "v31_full_s1s2"):
            same5, diff5, wsc5, sc1k = [], [], [], []
            for idx, p in enumerate(probe_paths):
                im = center_crop_pad(load_rgb_u8(str(p), False), 1024, 1024).copy()
                if mode == "clean":
                    arr = im
                elif mode == "stage2_only":
                    arr = apply_smooth_s2(im, WINNING_S2_CFG, seed=idx + 1)[0]
                elif mode == "v31_stage1":
                    arr = _run_ncnn_tiled(net, im, core=480, halo=32)
                else:
                    s1 = _run_ncnn_tiled(net, im, core=480, halo=32)
                    arr = apply_smooth_s2(s1, WINNING_S2_CFG, seed=idx + 1)[0]
                w5 = extract_prnu_residual(center_crop_pad(arr, 512, 512))
                same5.append(compute_signed_pce(w5, k_ref_512, aligned_zero_shift=True))
                for ik in imp_k512:
                    diff5.append(compute_signed_pce(w5, ik, aligned_zero_shift=True))
                wsc5.append(compute_wide_scale_search(arr, k_ref_1k, (512, 512)))
                b1k = abs(compute_signed_pce(extract_prnu_residual(arr), k_ref_1k, aligned_zero_shift=False))
                for sc in (1.004, 1.008, 1.012, 1.016, 1.020, 1.024):
                    nh = int(round(1024 * sc))
                    cr = center_crop_pad(cv2.resize(arr, (nh, nh), interpolation=cv2.INTER_CUBIC), 1024, 1024)
                    b1k = max(b1k, abs(compute_signed_pce(extract_prnu_residual(cr), k_ref_1k, aligned_zero_shift=False)))
                sc1k.append(b1k)
            auc = float(roc_auc_score([1] * len(same5) + [0] * len(diff5), same5 + diff5))
            row = dict(
                auc=auc,
                s512_mean=float(np.mean(same5)),
                s512_median=float(np.median(same5)),
                s512_max=float(np.max(same5)),
                s512_hit60=float(np.mean([x >= 60.0 for x in same5])),
                diff512_mean=float(np.mean(diff5)),
                wsc_mean=float(np.mean(wsc5)),
                wsc_max=float(np.max(wsc5)),
                wsc_hit60=float(np.mean([x >= 60.0 for x in wsc5])),
                sc1k_mean=float(np.mean(sc1k)),
                sc1k_max=float(np.max(sc1k)),
                sc1k_hit60=float(np.mean([x >= 60.0 for x in sc1k])),
            )
            res["modes"][mode] = row
            print(
                f"  {mode:15s}: AUC={auc:.4f} s512={row['s512_mean']:7.2f} (med={row['s512_median']:6.2f}, max={row['s512_max']:7.2f}, hit60={row['s512_hit60']*100:4.1f}%) "
                f"| wsc={row['wsc_mean']:7.2f} ({row['wsc_hit60']*100:4.1f}%) | 1k={row['sc1k_mean']:7.2f} ({row['sc1k_hit60']*100:4.1f}%)"
            )

        # Also check clean enrollment quality: self-check split-half correlation of enroll shots!
        h0 = estimate_fingerprint_from_flats([load_rgb_u8(str(p), False) for p in enroll_paths[::2]], (1024, 1024))
        h1 = estimate_fingerprint_from_flats([load_rgb_u8(str(p), False) for p in enroll_paths[1::2]], (1024, 1024))
        split_half_pce = compute_signed_pce(h0[256:768, 256:768], h1[256:768, 256:768], aligned_zero_shift=True)
        res["split_half_enroll_spce"] = float(split_half_pce)
        print(f"  Split-half enrollment consistency sPCE: {split_half_pce:.2f}")
        write_json(OUT_JSON, res)
        print(f"Saved numerical report -> {OUT_JSON}")
    finally:
        if TMP_DIR.exists():
            shutil.rmtree(TMP_DIR, ignore_errors=True)
            print("Deleted all temporary pulled CPH2767 photos.")


if __name__ == "__main__":
    main()
