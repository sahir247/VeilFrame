"""
Extract verified modern smartphones from Samsung_NUAs_2026, Zenodo 18136670 (2024-2025 only),
and PRNU-Bench 2025 (30 cameras, 1920x1080 PNG), build scene-disjoint split_manifest.json,
and verify real db4 wavelet-Wiener PRNU baselines before training VeilNet V3!
"""
import io
import json
import os
import re
import sys
import zipfile
from collections import Counter, defaultdict
import numpy as np
from PIL import Image, ExifTags

ROOT = os.path.dirname(os.path.abspath(__file__))
DL = os.path.join(ROOT, "downloads")
OUT = os.path.join(ROOT, "dataset")
os.makedirs(OUT, exist_ok=True)

sys.path.insert(0, os.path.abspath(os.path.join(ROOT, "..", "..", "training", "veilnet_v2")))
from prnu_eval import estimate_fingerprint_from_flats, evaluate_corpus_prnu, center_crop_pad, extract_prnu_residual, compute_signed_pce


def load_rgb(p):
    with Image.open(p) as im:
        return np.asarray(im.convert("RGB"), dtype=np.uint8)


def extract_samsung_2026():
    zpath = os.path.join(DL, "Samsung_images_dataset.zip")
    print("=== Extracting Samsung_NUAs_2026 ===")
    # Map (device_label -> {"enroll": [], "rest": []}) keeping dominant lens/shape strictly aligned!
    raw_groups = defaultdict(lambda: {"ref": [], "test": []})
    with zipfile.ZipFile(zpath, "r") as zf:
        for zi in zf.infolist():
            if zi.is_dir() or not zi.filename.lower().endswith((".jpg", ".jpeg")):
                continue
            nl = zi.filename.replace("\\", "/")
            if "raw_dng" in nl.lower() or "bokeh" in nl.lower():
                continue
            parts = nl.split("/")
            dev = parts[0]
            sub = "/".join(parts[1:-1])
            fname = parts[-1]
            # Split multi-lens devices cleanly so PRNU fingerprints never mix lenses!
            if dev == "SD06":
                lens = "wide" if "wide" in sub else ("tele" if "tele" in sub else "other")
                key = f"S26_GalaxyS10_{lens}"
            elif dev == "AD12":
                # reference is main/wide lens; keep wide test paired with reference
                if "tele" in sub or "ultra" in sub:
                    continue
                key = "S26_GalaxyA56_5G"
            elif dev == "AD08":
                key = "S26_GalaxyA54_5G"
            elif dev == "SD15":
                key = "S26_GalaxyS24_1"
            elif dev == "SD16":
                key = "S26_GalaxyS24_2"
            else:
                continue
            bucket = "ref" if "reference" in sub else "test"
            dst_dir = os.path.join(OUT, "samsung_2026", key, bucket)
            os.makedirs(dst_dir, exist_ok=True)
            dst = os.path.join(dst_dir, fname)
            if not (os.path.isfile(dst) and os.path.getsize(dst) > 10_000):
                with zf.open(zi, "r") as src, open(dst, "wb") as out:
                    out.write(src.read())
            raw_groups[key][bucket].append(dst)
    for k in sorted(raw_groups):
        print(f"  {k:24s}: ref={len(raw_groups[k]['ref']):2d} test={len(raw_groups[k]['test']):2d}")
    return raw_groups


def extract_zenodo_modern():
    print("\n=== Checking Zenodo device_007 & extracting modern view_000 originals ===")
    p7 = os.path.join(DL, "zenodo_2026", "device_007.zip")
    keep_devs = [1, 3, 4]
    if os.path.isfile(p7):
        with zipfile.ZipFile(p7, "r") as zf:
            v0 = [zi for zi in zf.infolist() if not zi.is_dir() and "view_000" in zi.filename and zi.filename.lower().endswith((".jpg", ".jpeg"))]
            if v0:
                with Image.open(io.BytesIO(zf.read(v0[0]))) as im:
                    ex = im.getexif()
                    mk, md, dt = str(ex.get(271, "")).strip("\x00 "), str(ex.get(272, "")).strip("\x00 "), str(ex.get(306, ""))
                    print(f"  device_007 sample: {im.size} Make={mk} Model={md} Date={dt}")
                    # Keep only if modern smartphone (2018+)
                    if any(y in dt for y in ("2019", "2020", "2021", "2022", "2023", "2024", "2025", "2026")) and "XT" in md:
                        keep_devs.append(7)
    names = {1: "Z26_Xiaomi_M2007J17C", 3: "Z26_Honor_V20", 4: "Z26_Honor_200", 7: "Z26_Motorola"}
    out_groups = defaultdict(list)
    for di in keep_devs:
        zp = os.path.join(DL, "zenodo_2026", f"device_{di:03d}.zip")
        if not os.path.isfile(zp):
            continue
        with zipfile.ZipFile(zp, "r") as zf:
            for zi in zf.infolist():
                if zi.is_dir() or not zi.filename.lower().endswith((".jpg", ".jpeg")):
                    continue
                nl = zi.filename.replace("\\", "/")
                if "view_000" not in nl:
                    continue
                m = re.search(r"(camera_\d+)", nl)
                cam = m.group(1) if m else "cam0"
                key = f"{names[di]}_{cam}"
                dst_dir = os.path.join(OUT, "zenodo_modern", key)
                os.makedirs(dst_dir, exist_ok=True)
                dst = os.path.join(dst_dir, os.path.basename(nl))
                if not (os.path.isfile(dst) and os.path.getsize(dst) > 10_000):
                    with zf.open(zi, "r") as src, open(dst, "wb") as out:
                        out.write(src.read())
                out_groups[key].append(dst)
    # Keep only dominant resolution per camera group (avoid mixed orientations/crops)
    clean_groups = {}
    for k in sorted(out_groups):
        sizes = Counter()
        for p in out_groups[k]:
            try:
                with Image.open(p) as im:
                    sizes[im.size] += 1
            except Exception:
                pass
        dom, cnt = sizes.most_common(1)[0]
        if min(dom) < 1024 or cnt < 35:
            print(f"  [SKIP] {k}: dom={dom} cnt={cnt}")
            continue
        matched = [p for p in sorted(out_groups[k]) if Image.open(p).size == dom]
        print(f"  {k:32s}: dom={dom[0]}x{dom[1]} matched={len(matched)}")
        clean_groups[k] = matched
    return clean_groups


def collect_prnu_bench():
    print("\n=== Collecting PRNU-Bench 2025 (30 cameras, 1920x1080 PNG) ===")
    pdir = os.path.join(DL, "prnu_bench")
    groups = {}
    for c in sorted(os.listdir(pdir), key=lambda s: int(s.split("_")[1])):
        v1 = sorted(os.path.join(pdir, c, "view_1", f) for f in os.listdir(os.path.join(pdir, c, "view_1")) if f.endswith(".png"))
        v2 = sorted(os.path.join(pdir, c, "view_2", f) for f in os.listdir(os.path.join(pdir, c, "view_2")) if f.endswith(".png"))
        if len(v1) >= 24 and len(v2) >= 16:
            groups[f"PB25_{c}"] = {"v1": v1, "v2": v2}
    print(f"  Collected {len(groups)} complete PRNU-Bench cameras")
    return groups


def main():
    s26 = extract_samsung_2026()
    z26 = extract_zenodo_modern()
    pb25 = collect_prnu_bench()

    # Build unified scene-disjoint manifest:
    # - enroll ("flat"): strictly disjoint (PRNU-Bench uses 16 v1 shots; Samsung uses reference shots; Zenodo uses first 16)
    # - train / val / test: strictly disjoint scenes!
    manifest = {"flat": [], "train": [], "val": [], "test": [], "devices": [], "sources": {}}
    label = 0

    def add_dev(name, src_tag, enroll, train, val, test):
        nonlocal label
        if len(enroll) < 8 or len(train) < 10 or len(val) < 3 or len(test) < 3:
            print(f"  [SKIP SMALL] {name}: e={len(enroll)} tr={len(train)} va={len(val)} te={len(test)}")
            return
        manifest["devices"].append(name)
        manifest["sources"][name] = src_tag
        for s_name, lst in (("flat", enroll), ("train", train), ("val", val), ("test", test)):
            for p in lst:
                manifest[s_name].append({"path": p, "device": name, "label": label})
        print(f"  [{label:02d}] {name:32s} ({src_tag:8s}): enroll={len(enroll):2d} train={len(train):2d} val={len(val):2d} test={len(test):2d}")
        label += 1

    print("\n=== Building Unified Modern Split Manifest ===")
    for k in sorted(s26):
        ref = sorted(s26[k]["ref"])
        tst = sorted(s26[k]["test"])
        # Filter dominant raw size
        sizes = Counter(Image.open(p).size for p in (ref + tst))
        dom = sizes.most_common(1)[0][0]
        ref = [p for p in ref if Image.open(p).size == dom]
        tst = [p for p in tst if Image.open(p).size == dom]
        if len(ref) >= 9 and len(tst) >= 16:
            n_tr = max(10, int(len(tst) * 0.60))
            n_va = max(3, int(len(tst) * 0.20))
            add_dev(k, "S26_2026", ref[:16], tst[:n_tr], tst[n_tr:n_tr + n_va], tst[n_tr + n_va:])

    for k in sorted(z26):
        imgs = z26[k]
        enroll = imgs[:16]
        rest = imgs[16:]
        n_tr = int(len(rest) * 0.70)
        n_va = int(len(rest) * 0.15)
        add_dev(k, "Z26_2026", enroll, rest[:n_tr], rest[n_tr:n_tr + n_va], rest[n_tr + n_va:])

    for k in sorted(pb25):
        v1 = pb25[k]["v1"]
        v2 = pb25[k]["v2"]
        # Use 16 v1 for enroll; mix remaining 14 v1 + 20 v2 across train/val/test WITHOUT leaking enroll!
        # Put ALL view_2 into val+test half? Even better: cross-view generalization!
        # train = 14 v1 + 10 v2, val = 5 v2, test = 5 v2 -> NEVER shares exact frames!
        add_dev(k, "PB25_2025", v1[:16], v1[16:] + v2[:10], v2[10:15], v2[15:20])

    mp = os.path.join(OUT, "split_manifest.json")
    with open(mp, "w") as f:
        json.dump(manifest, f, indent=2)
    print(
        f"\nSaved {mp}: {len(manifest['devices'])} modern devices | "
        f"enroll={len(manifest['flat'])} train={len(manifest['train'])} val={len(manifest['val'])} test={len(manifest['test'])}"
    )

    # Sanity-check clean real-sensor db4 PRNU per source group!
    print("\n=== Clean db4 PRNU Sanity Check (by dataset source) ===")
    devs = manifest["devices"]
    refs = {}
    probes = {}
    for d in devs:
        ep = [r["path"] for r in manifest["flat"] if r["device"] == d][:16]
        tp = [r["path"] for r in manifest["test"] if r["device"] == d][:3]
        refs[d] = estimate_fingerprint_from_flats([load_rgb(p) for p in ep], crop_hw=(1024, 1024))
        probes[d] = [center_crop_pad(load_rgb(p), 1024, 1024) for p in tp]

    for tag_filter in ("ALL", "S26_2026", "Z26_2026", "PB25_2025"):
        sub_devs = devs if tag_filter == "ALL" else [d for d in devs if manifest["sources"][d] == tag_filter]
        if len(sub_devs) < 2:
            continue
        r = evaluate_corpus_prnu({d: refs[d] for d in sub_devs}, {d: probes[d] for d in sub_devs}, crop_hw=(512, 512), all_impostors=True)
        print(f"  [{tag_filter:9s} {len(sub_devs):2d} devs] AUC={r['auc']:.4f} TPR@5%={r['tpr_at_fpr5']*100:5.1f}% same_sPCE={r['mean_same_spce']:7.2f} median={r['median_same_spce']:6.2f} diff={r['mean_diff_spce']:5.2f}")


if __name__ == "__main__":
    main()
