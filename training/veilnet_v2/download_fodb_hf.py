"""
Fast multi-connection resumable downloader & zero-overhead virtual-concat extractor for FODB
(Forchheim Image Database: 27 smartphones, 143 matched scenes, native orig + 5 social networks).

Streams all 4 parts from HuggingFace CDN in parallel 64 MB chunks (~15.2 GB total),
extracts native `orig/` (+ optional `whatsapp/`) directly through a virtual ConcatReader
(ZERO extra 15.2 GB copy on disk!), builds scene-disjoint train/val/test/enroll splits,
and deletes the temporary archive parts immediately after verification.
"""
import io
import json
import os
import re
import time
import urllib.request
import zipfile
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed
from PIL import Image

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
TMP_DIR = os.path.join(LAB_DIR, "fodb_parts")
OUT_DIR = os.path.join(LAB_DIR, "dataset")
os.makedirs(TMP_DIR, exist_ok=True)
os.makedirs(OUT_DIR, exist_ok=True)

BASE = "https://huggingface.co/datasets/xenon9/dresden-forchheim-archives/resolve/main"
PARTS = [
    "forchheim.zip.part_aa",
    "forchheim.zip.part_ab",
    "forchheim.zip.part_ac",
    "forchheim.zip.part_ad",
]
CHUNK_SIZE = 32 * 1024 * 1024  # 32 MiB range chunks


def get_remote_size(url: str) -> int:
    req = urllib.request.Request(url, method="HEAD")
    with urllib.request.urlopen(req, timeout=20) as r:
        return int(r.headers["Content-Length"])


def download_chunk(url: str, start: int, end: int, dst: str) -> int:
    expected = end - start + 1
    if os.path.isfile(dst) and os.path.getsize(dst) == expected:
        return 0
    tmp = dst + ".tmp"
    for attempt in range(5):
        try:
            req = urllib.request.Request(url, headers={"Range": f"bytes={start}-{end}"})
            with urllib.request.urlopen(req, timeout=90) as r:
                raw = r.read()
            if len(raw) != expected:
                raise IOError(f"Short read {len(raw)} != {expected}")
            with open(tmp, "wb") as f:
                f.write(raw)
            os.replace(tmp, dst)
            return expected
        except Exception as e:
            if os.path.exists(tmp):
                try: os.remove(tmp)
                except OSError: pass
            if attempt == 4:
                raise RuntimeError(f"Chunk {dst} failed: {e}") from e
            time.sleep(2.0 * (attempt + 1))
    return 0


class ConcatReader(io.RawIOBase):
    """Virtual seekable file over ordered chunk files — zero extra disk copy!"""

    def __init__(self, paths: list[str]):
        self.paths = paths
        self.sizes = [os.path.getsize(p) for p in paths]
        self.offsets = []
        pos = 0
        for s in self.sizes:
            self.offsets.append((pos, pos + s))
            pos += s
        self.total = pos
        self.pos = 0
        self._cur_idx = -1
        self._cur_f = None

    def readable(self): return True
    def seekable(self): return True

    def tell(self): return self.pos

    def seek(self, offset, whence=io.SEEK_SET):
        if whence == io.SEEK_SET:
            self.pos = offset
        elif whence == io.SEEK_CUR:
            self.pos += offset
        elif whence == io.SEEK_END:
            self.pos = self.total + offset
        self.pos = max(0, min(self.total, self.pos))
        return self.pos

    def _open_for(self, pos: int):
        for i, (a, b) in enumerate(self.offsets):
            if a <= pos < b:
                if self._cur_idx != i:
                    if self._cur_f: self._cur_f.close()
                    self._cur_f = open(self.paths[i], "rb")
                    self._cur_idx = i
                self._cur_f.seek(pos - a)
                return b - pos
        return 0

    def read(self, size=-1):
        if self.pos >= self.total:
            return b""
        if size is None or size < 0:
            size = self.total - self.pos
        out = []
        rem = min(size, self.total - self.pos)
        while rem > 0:
            avail = self._open_for(self.pos)
            if avail <= 0:
                break
            chunk = self._cur_f.read(min(rem, avail))
            if not chunk:
                break
            out.append(chunk)
            self.pos += len(chunk)
            rem -= len(chunk)
        return b"".join(out)

    def readinto(self, b):
        data = self.read(len(b))
        n = len(data)
        b[:n] = data
        return n

    def close(self):
        if self._cur_f:
            self._cur_f.close()
            self._cur_f = None
        super().close()


def main():
    t0 = time.time()
    all_chunks = []
    ordered_chunk_paths = []
    total_remote = 0
    for part in PARTS:
        url = f"{BASE}/{part}"
        sz = get_remote_size(url)
        total_remote += sz
        n_chunks = (sz + CHUNK_SIZE - 1) // CHUNK_SIZE
        for ci in range(n_chunks):
            s = ci * CHUNK_SIZE
            e = min(sz - 1, s + CHUNK_SIZE - 1)
            cp = os.path.join(TMP_DIR, f"{part}.c{ci:03d}")
            all_chunks.append((url, s, e, cp))
            ordered_chunk_paths.append(cp)

    print(f"FODB archive: {total_remote / 1e9:.2f} GB across {len(all_chunks)} chunks (6 workers)")
    dl_bytes = 0
    done = 0
    with ThreadPoolExecutor(max_workers=6) as ex:
        futs = [ex.submit(download_chunk, *t) for t in all_chunks]
        for f in as_completed(futs):
            dl_bytes += f.result()
            done += 1
            if done % 20 == 0 or done == len(all_chunks):
                dt = max(0.1, time.time() - t0)
                print(f"  [{done}/{len(all_chunks)}] fetched={dl_bytes/1e9:.2f} GB avg={dl_bytes/1e6/dt:.2f} MB/s ({dt:.0f}s)")

    print("Opening virtual concatenated ZIP and inspecting layout...")
    with ConcatReader(ordered_chunk_paths) as cr:
        with zipfile.ZipFile(cr, "r") as zf:
            names = [zi.filename for zi in zf.infolist() if not zi.is_dir() and re.search(r"\.(jpe?g)$", zi.filename, re.I)]
            print(f"Total JPEG entries in FODB zip: {len(names)}")
            print("Sample paths:", names[:10])
            # Extract all orig/ (and whatsapp/ for real social-media eval!) entries
            by_dev = defaultdict(list)
            extracted = 0
            for n in names:
                nl = n.lower().replace("\\", "/")
                if "/orig/" in nl or "/original/" in nl or nl.startswith("orig/") or "/whatsapp/" in nl or "/wa/" in nl:
                    # Determine canonical device ID & kind
                    parts = nl.split("/")
                    kind = "wa" if ("/whatsapp/" in nl or "/wa/" in nl) else "orig"
                    fname = os.path.basename(n)
                    # Standard FODB naming: D01_img_orig_0001.jpg or folder D01_...
                    m = re.search(r"(d\d{2})", fname, re.I) or re.search(r"(d\d{2})", nl, re.I)
                    dev = m.group(1).upper() if m else "UNK"
                    dst_dir = os.path.join(OUT_DIR, f"fodb_{kind}", dev)
                    os.makedirs(dst_dir, exist_ok=True)
                    dst = os.path.join(dst_dir, fname)
                    if not (os.path.isfile(dst) and os.path.getsize(dst) > 10_000):
                        with zf.open(n, "r") as src, open(dst, "wb") as out:
                            out.write(src.read())
                    if kind == "orig":
                        by_dev[dev].append(dst)
                    extracted += 1
                    if extracted % 500 == 0:
                        print(f"  Extracted {extracted} JPEGs...")
            # If layout didn't match /orig/, fallback to dumping first 10 names for diagnosis
            if extracted == 0:
                print("WARNING: No /orig/ paths matched! Top-level prefixes:", sorted(set("/".join(n.split("/")[:3]) for n in names))[:30])
                return

    print(f"Extracted {extracted} FODB JPEGs across {len(by_dev)} devices!")
    # Build deterministic scene-disjoint split manifest:
    # 16 enroll images (for unbiased PRNU K_c, NEVER seen during training!)
    # Remainder split 70% train / 15% val / 15% test by sorted scene index!
    devs = sorted(d for d in by_dev if len(by_dev[d]) >= 50)
    manifest = {"flat": [], "train": [], "val": [], "test": [], "devices": devs, "source": "FODB"}
    for label, d in enumerate(devs):
        imgs = sorted(by_dev[d])
        n = len(imgs)
        # Split strictly by scene position so train/val/test/enroll are completely disjoint!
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
        print(f"  {d}: total={n} enroll={len(splits['flat'])} train={len(splits['train'])} val={len(splits['val'])} test={len(splits['test'])}")
        for s_name, s_list in splits.items():
            for p in s_list:
                manifest[s_name].append({"path": p, "device": d, "label": label})

    manifest_path = os.path.join(OUT_DIR, "split_manifest.json")
    json.dump(manifest, open(manifest_path, "w"), indent=2)
    print(f"Saved FODB split_manifest.json ({len(devs)} smartphones, {len(manifest['train'])} train, {len(manifest['val'])} val, {len(manifest['test'])} test, {len(manifest['flat'])} enroll)")

    # Remove temporary zip chunks only after manifest + extraction succeed.
    for cp in ordered_chunk_paths:
        if os.path.exists(cp):
            os.remove(cp)
    try: os.rmdir(TMP_DIR)
    except OSError: pass
    print("Cleaned up temporary FODB chunks!")


if __name__ == "__main__":
    main()
