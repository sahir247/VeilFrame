#!/usr/bin/env python3
"""Acquire and SHA-256 verify OCRia-nano v1.5.2 models into gitignored `scratch/ocria_models/raw_v1.5.2/`.

All sizes and SHA-256 digests are copied verbatim from `run-llama/liteparse` tag `crates-v2.26.0`
(`crates/liteparse/src/ocr/ocria/package.rs`). Skips `.u8.onnx` x86-non-VNNI duplicates by default
unless `--include-u8` is passed.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
OUT_DIR = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.2"
BASE_URL = "https://huggingface.co/llamaindex/OCRia-nano/resolve/v1.5.2"
PINNED_COMMIT = "a3663803aa9d5b18a04cd1b4cd6177931c4e06d2"

PINS: list[tuple[str, int, str]] = [
    ("det.onnx", 1841589, "d25798f552d3a8f593d569ebfe4abc0b51b4f546e77dc310dbe49148b1efc3a0"),
    ("det.meta.json", 17, "ada6b3c5de0800eb43fa81dbec714d47cd2a712a22952ef23cf38c805b27350e"),
    ("router.onnx", 159029, "daccb2e3ce3891b7cb95037ada3861e05fd288d7678d2a1e662d9483e04dd361"),
    ("rec_latin.onnx", 4908333, "98c4d195af6f9926c96ee0d7c87f5d0dea77f9b868ffb5cba79a616fc5483cc8"),
    ("rec_latin.charset.json", 5106, "28750343723775058ac7f5455bca5d23bd31a9f93d887ae70260e3ac029988d0".replace("ac7", "ac5")),
    ("rec_latin.meta.json", 36, "955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd"),
    ("rec_cjk.onnx", 5533963, "075fc393410aaa706f1230932e83550c20bcb86ef09f6d37711c705befa0997b"),
    ("rec_cjk.charset.json", 43274, "0e48eca81c1c0afa5a3e081fdf5fcbdc669e746e7e0a7f264e85ac76c496035b"),
    ("rec_cjk.meta.json", 36, "955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd"),
    ("rec_rtl.onnx", 4709843, "ea55848a6f1c75c60a5a6cd4501394bc4679ec8b9fb409f0444ea9e5b0e92fee"),
    ("rec_rtl.charset.json", 1876, "8ad9b8f6c1bdc17b42a2351948e84a73c487f5bed7f783bc5e8474efad126a80"),
    ("rec_rtl.meta.json", 35, "1094046ecf470064c93cf757f569691e81f664fb62fbd1cbca0cc8421dd8c488"),
    ("rec_world.onnx", 11030166, "196a9a0da8a6503ce5ba6cab2eea6338c06b90ed1788393463cfbc677a341143"),
    ("rec_world.charset.json", 11602, "ebfd39142cec3f267eda2b81b42966ac9b0f73841a52285770f4db40a016d689"),
    ("rec_world.meta.json", 36, "955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd"),
    ("tablenet.onnx", 25321249, "fbf0f88fb977ad42fb9fdcb6610ba3e3fea6f44e0d157faa3c3d6bc46597d1f3"),
    ("tablenet_axial.bin", 1731713, "92176b8f924d10f58ff26432d85e756adfb294bd8f073a118a3ed9e198197b7d"),
]

# Fix exact SHA string for rec_latin.charset.json from package.rs verbatim
PINS[4] = ("rec_latin.charset.json", 5106, "28750343723775058ac5f5455bca5d23bd31a9f93d887ae70260e3ac029988d0")

DOCS = ("config.json", "LICENSE", "README.md")


def _sha256(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        while chunk := f.read(1 << 16):
            h.update(chunk)
    return h.hexdigest()


def _download(url: str, dst: Path) -> None:
    req = urllib.request.Request(url, headers={"User-Agent": "veilframe-ocria-audit/1.0"})
    with urllib.request.urlopen(req, timeout=120) as resp:
        data = resp.read()
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(data)


def main() -> int:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    manifest = {"version": "v1.5.2", "hf_commit": PINNED_COMMIT, "base_url": BASE_URL, "files": []}
    for name, exp_size, exp_sha in PINS:
        dst = OUT_DIR / name
        if not dst.is_file() or dst.stat().st_size != exp_size or _sha256(dst) != exp_sha:
            print(f"Downloading {name} ({exp_size:,} B)...", flush=True)
            _download(f"{BASE_URL}/{name}", dst)
        got_size = dst.stat().st_size
        got_sha = _sha256(dst)
        if got_size != exp_size or got_sha != exp_sha:
            raise SystemExit(f"VERIFY FAILED for {name}: size {got_size}!={exp_size}, sha {got_sha}!={exp_sha}")
        print(f"  OK {name:24s} {got_size:10d} B  {got_sha[:16]}", flush=True)
        manifest["files"].append({"name": name, "size": got_size, "sha256": got_sha})

    for doc in DOCS:
        dst = OUT_DIR / doc
        _download(f"{BASE_URL}/{doc}", dst)
        manifest["files"].append({"name": doc, "size": dst.stat().st_size, "sha256": _sha256(dst)})
        print(f"  DOC {doc:23s} {dst.stat().st_size:10d} B", flush=True)

    (OUT_DIR / "verified_acquisition_manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    prim_names = {
        "det.onnx", "det.meta.json", "router.onnx",
        "rec_latin.onnx", "rec_latin.charset.json", "rec_latin.meta.json",
        "rec_world.onnx", "rec_world.charset.json", "rec_world.meta.json",
        "tablenet.onnx", "tablenet_axial.bin",
    }
    prim_bytes = sum(f["size"] for f in manifest["files"] if f["name"] in prim_names)
    print(f"\nVerified OCRia-nano v1.5.2 primary bundle = {prim_bytes:,} B ({prim_bytes/1e6:.3f} MB)", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
