#!/usr/bin/env python3
"""Download and SHA-256 verify pinned OCRia-nano-1.5 files into gitignored scratch/.

This strictly downloads files for permitted Phase 0-6 research & benchmarking.
Never commit downloaded binaries or Licensed Code (.onnx, .bin, .json) to Git.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import tempfile
import urllib.request
from pathlib import Path

from ocria_manifest import (
    HF_BASE_URL,
    HF_DOCS_BASE_URL,
    LITEPARSE_COMMIT,
    OCRIA_NANO_DOCS_COMMIT,
    OCRIA_NANO_V15_ASSETS,
    OCRIA_NANO_WEIGHTS_COMMIT,
)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 16):
            h.update(chunk)
    return h.hexdigest()


def download_verified(url: str, dst: Path, expected_size: int | None, expected_sha256: str | None) -> str:
    if dst.is_file():
        actual_size = dst.stat().st_size
        actual_sha = sha256_file(dst)
        size_ok = expected_size is None or actual_size == expected_size
        sha_ok = expected_sha256 is None or actual_sha == expected_sha256
        if size_ok and sha_ok:
            return actual_sha
        print(f"Re-downloading {dst.name}: cached file mismatch (size={actual_size}, sha={actual_sha[:12]}...)")

    dst.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{dst.name}.", suffix=".part", dir=dst.parent)
    os.close(fd)
    tmp_path = Path(tmp_name)
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "VeilFrame-OCRia-Audit/1.0"})
        with urllib.request.urlopen(req, timeout=120) as resp, tmp_path.open("wb") as out:
            while chunk := resp.read(1 << 16):
                out.write(chunk)
        actual_size = tmp_path.stat().st_size
        actual_sha = sha256_file(tmp_path)
        if expected_size is not None and actual_size != expected_size:
            raise RuntimeError(f"{dst.name}: byte size mismatch {actual_size} != expected {expected_size}")
        if expected_sha256 is not None and actual_sha != expected_sha256:
            raise RuntimeError(f"{dst.name}: SHA-256 mismatch {actual_sha} != expected {expected_sha256}")
        tmp_path.replace(dst)
        return actual_sha
    finally:
        if tmp_path.exists():
            tmp_path.unlink(missing_ok=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="Acquire and SHA-256 verify OCRia-nano-1.5 assets.")
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=Path("scratch/ocria_models/raw_v1.5.0"),
        help="Destination directory inside gitignored scratch/",
    )
    args = parser.parse_args()
    out_dir: Path = args.out_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    records = []
    primary_bytes = 0
    total_bytes = 0
    for asset in OCRIA_NANO_V15_ASSETS:
        url = f"{HF_BASE_URL}/{asset.name}"
        dst = out_dir / asset.name
        actual_sha = download_verified(url, dst, asset.size, asset.sha256)
        size = dst.stat().st_size
        total_bytes += size
        if asset.required_for_primary_android:
            primary_bytes += size
        records.append({
            "name": asset.name,
            "role": asset.role,
            "bytes": size,
            "sha256": actual_sha,
            "verified": True,
            "required_for_primary_android": asset.required_for_primary_android,
        })
        print(f"OK  {asset.name:24s} {size:10d} B  sha256={actual_sha[:16]}...  primary={asset.required_for_primary_android}")

    for doc_name in ("config.json", "LICENSE", "README.md"):
        doc_dst = out_dir / doc_name
        doc_sha = download_verified(f"{HF_DOCS_BASE_URL}/{doc_name}", doc_dst, None, None)
        print(f"DOC {doc_name:24s} {doc_dst.stat().st_size:10d} B  sha256={doc_sha[:16]}...")

    summary = {
        "weights_commit": OCRIA_NANO_WEIGHTS_COMMIT,
        "docs_commit": OCRIA_NANO_DOCS_COMMIT,
        "liteparse_commit": LITEPARSE_COMMIT,
        "primary_bundle_bytes": primary_bytes,
        "primary_bundle_mb_decimal": round(primary_bytes / 1e6, 3),
        "primary_bundle_mib": round(primary_bytes / (1024 * 1024), 3),
        "all_18_assets_bytes": total_bytes,
        "assets": records,
    }
    manifest_out = out_dir / "verified_acquisition_manifest.json"
    manifest_out.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(f"\nPrimary VeilFrame bundle bytes: {primary_bytes} ({primary_bytes/1e6:.2f} MB / {primary_bytes/(1024*1024):.2f} MiB)")
    print(f"All 18 pinned package files:  {total_bytes} ({total_bytes/1e6:.2f} MB / {total_bytes/(1024*1024):.2f} MiB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
