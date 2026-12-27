"""Extract FODB D01..D27 native `_img_orig_*.jpg` directly from downloaded split chunks."""
import json
import os
import re
import shutil
import sys
import zipfile
from collections import Counter, defaultdict
from PIL import Image

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
if LAB_DIR not in sys.path:
    sys.path.insert(0, LAB_DIR)

from download_fodb_hf import ConcatReader, TMP_DIR, OUT_DIR, PARTS


def main():
    # Clean any stale FloreView folders so OUT_DIR only holds FODB orig.
    for stale in ("flat", "train", "val", "test"):
        sp = os.path.join(OUT_DIR, stale)
        if os.path.isdir(sp):
            shutil.rmtree(sp)
            print(f"Removed stale folder: {sp}")

    ordered_chunks = []
    for part in PARTS:
        cs = sorted(f for f in os.listdir(TMP_DIR) if f.startswith(part + ".c"))
        ordered_chunks.extend(os.path.join(TMP_DIR, f) for f in cs)
    print(f"Found {len(ordered_chunks)} chunk files in {TMP_DIR}")

    by_dev = defaultdict(list)
    extracted = 0
    with ConcatReader(ordered_chunks) as cr:
        with zipfile.ZipFile(cr, "r") as zf:
            infos = [zi for zi in zf.infolist() if not zi.is_dir() and re.search(r"\.(jpe?g)$", zi.filename, re.I)]
            print(f"Total JPEG entries in archive: {len(infos)}")
            for zi in infos:
                nl = zi.filename.replace("\\", "/")
                if "_img_orig_" not in nl.lower():
                    continue
                folder = nl.split("/")[0]
                fname = os.path.basename(nl)
                dst_dir = os.path.join(OUT_DIR, "fodb_orig", folder)
                os.makedirs(dst_dir, exist_ok=True)
                dst = os.path.join(dst_dir, fname)
                if not (os.path.isfile(dst) and os.path.getsize(dst) > 10_000):
                    with zf.open(zi, "r") as src, open(dst, "wb") as out:
                        out.write(src.read())
                by_dev[folder].append(dst)
                extracted += 1
                if extracted % 500 == 0:
                    print(f"  Extracted {extracted} orig JPEGs...")

    print(f"Extracted {extracted} total FODB orig JPEGs across {len(by_dev)} devices.")
    # Inspect raw sensor dimensions (no EXIF rotation) and exclude < 50 photos or < 1024px min side.
    devs = []
    excluded = []
    for d in sorted(by_dev):
        imgs = sorted(by_dev[d])
        sizes = Counter()
        for p in imgs[:30]:
            try:
                with Image.open(p) as im:
                    sizes[im.size] += 1
            except Exception:
                pass
        top_size = sizes.most_common(1)[0][0] if sizes else (0, 0)
        if len(imgs) < 50 or min(top_size) < 1024:
            excluded.append((d, len(imgs), top_size))
            continue
        devs.append((d, top_size, imgs))

    if excluded:
        print("Excluded devices:", excluded)

    manifest = {
        "flat": [],
        "train": [],
        "val": [],
        "test": [],
        "devices": [d for d, _, _ in devs],
        "device_resolutions": {d: list(sz) for d, sz, _ in devs},
        "source": "FODB_smartphones_min1024",
    }

    for label, (d, top_size, imgs) in enumerate(devs):
        # Scene-disjoint splits by image sequence index:
        # 16 images reserved strictly for unbiased PRNU enrollment K_c
        # Remainder split 70% train / 15% val / 15% test
        enroll = imgs[:16]
        rest = imgs[16:]
        n_train = int(len(rest) * 0.70)
        n_val = int(len(rest) * 0.15)
        splits = {
            "flat": enroll,
            "train": rest[:n_train],
            "val": rest[n_train:n_train + n_val],
            "test": rest[n_train + n_val:],
        }
        print(
            f"  [{label:02d}] {d:28s} {top_size[0]:4d}x{top_size[1]:<4d}: "
            f"total={len(imgs):3d} enroll={len(splits['flat']):2d} "
            f"train={len(splits['train']):3d} val={len(splits['val']):3d} test={len(splits['test']):2d}"
        )
        for s_name, s_list in splits.items():
            for p in s_list:
                manifest[s_name].append({"path": p, "device": d, "label": label})

    mp = os.path.join(OUT_DIR, "split_manifest.json")
    with open(mp, "w") as f:
        json.dump(manifest, f, indent=2)
    print(
        f"Saved {mp}: {len(devs)} devs, train={len(manifest['train'])}, "
        f"val={len(manifest['val'])}, test={len(manifest['test'])}, enroll={len(manifest['flat'])}"
    )

    if extracted >= 3000 and len(devs) >= 24:
        for cp in ordered_chunks:
            if os.path.exists(cp):
                os.remove(cp)
        try:
            os.rmdir(TMP_DIR)
        except OSError:
            pass
        print("Cleaned up temporary FODB chunks!")


if __name__ == "__main__":
    main()
