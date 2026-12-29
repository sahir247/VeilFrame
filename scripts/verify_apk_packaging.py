#!/usr/bin/env python3
"""Verify Android APK ABI set, required native libraries, ZIP alignment, and ELF page alignment."""
from __future__ import annotations

import argparse
import hashlib
import os
import subprocess
import tempfile
import zipfile
from pathlib import Path

REQUIRED_LIBS = {
    "lib/arm64-v8a/libveilframe_ncnn.so",
    "lib/arm64-v8a/libopencv_java5.so",
    "lib/arm64-v8a/libveilframe_ocria_axial.so",
    "lib/arm64-v8a/libveilframe_jpeg.so",
}


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def verify_apk(
    apk_path: Path,
    readelf: Path,
    zipalign: Path | None = None,
    expected_abi: str = "arm64-v8a",
    strict_all_libs: bool = True,
    allowed_legacy_libs: set[str] | None = None,
) -> dict:
    if not apk_path.is_file() or apk_path.stat().st_size == 0:
        raise SystemExit(f"APK missing or empty: {apk_path}")
    if not readelf.is_file():
        raise SystemExit(f"llvm-readelf not found: {readelf}")

    if zipalign is not None:
        if not zipalign.is_file():
            raise SystemExit(f"zipalign not found: {zipalign}")
        subprocess.run([str(zipalign), "-c", "-P", "16", "-v", "4", str(apk_path)], check=True)

    prefix = f"lib/{expected_abi}/"
    required = {
        f"{prefix}libveilframe_ncnn.so",
        f"{prefix}libopencv_java5.so",
        f"{prefix}libveilframe_ocria_axial.so",
        f"{prefix}libveilframe_jpeg.so",
    }
    allowed_legacy = allowed_legacy_libs or set()
    bad_alignment: list[str] = []
    prebuilt_exceptions: list[str] = []

    with zipfile.ZipFile(apk_path) as apk:
        so_paths = sorted(n for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so"))
        if not so_paths:
            raise SystemExit("APK contains no packaged native libraries")
        bad_abis = [n for n in so_paths if not n.startswith(prefix)]
        if bad_abis:
            raise SystemExit("APK contains unsupported native ABIs: " + ", ".join(bad_abis))
        missing = sorted(required - set(so_paths))
        if missing:
            raise SystemExit("APK is missing required native libraries: " + ", ".join(missing))

        for name in so_paths:
            content = apk.read(name)
            fd, tmp_path = tempfile.mkstemp(suffix=".so")
            try:
                with os.fdopen(fd, "wb") as out:
                    out.write(content)
                proc = subprocess.run(
                    [str(readelf), "-lW", tmp_path],
                    check=True,
                    text=True,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                )
                loads = [
                    line.split()
                    for line in proc.stdout.splitlines()
                    if line.lstrip().startswith("LOAD ")
                ]
                if not loads:
                    bad_alignment.append(f"{name} (no LOAD segments)")
                    continue
                is_strict = strict_all_libs or (name in required) or (name not in allowed_legacy)
                for fields in loads:
                    align = int(fields[-1], 0)
                    if is_strict and (align < 0x4000 or align % 0x4000 != 0):
                        bad_alignment.append(f"{name} (LOAD p_align={align:#x})")
                        break
                if not is_strict:
                    legacy = [int(fields[-1], 0) for fields in loads if int(fields[-1], 0) < 0x4000]
                    if legacy:
                        detail = f"{name}: " + ", ".join(f"{v:#x}" for v in legacy)
                        prebuilt_exceptions.append(detail)
                        print(f"NOTICE: allowlisted prebuilt {detail} (LOAD alignment < 16 KiB)")
            finally:
                try:
                    os.unlink(tmp_path)
                except FileNotFoundError:
                    pass

    digest = sha256_file(apk_path)
    print(f"APK SHA-256: {digest}")
    print("Packaged shared objects:")
    for item in so_paths:
        print(f"  {item}")
    if prebuilt_exceptions:
        print(f"Recorded prebuilt alignment exceptions ({len(prebuilt_exceptions)}):")
        for exc in prebuilt_exceptions:
            print(f"  - {exc}")
    if bad_alignment:
        raise SystemExit(
            "Native ELF LOAD segments are not all 16 KiB aligned:\n" + "\n".join(bad_alignment)
        )
    return {
        "apk": str(apk_path),
        "sha256": digest,
        "shared_objects": so_paths,
        "prebuilt_exceptions": prebuilt_exceptions,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--readelf", type=Path, required=True)
    parser.add_argument("--zipalign", type=Path)
    parser.add_argument("--expected-abi", default="arm64-v8a")
    parser.add_argument("--strict-all-libs", action="store_true", default=True)
    parser.add_argument("--allow-legacy-lib", action="append", default=[])
    args = parser.parse_args()
    verify_apk(
        apk_path=args.apk,
        readelf=args.readelf,
        zipalign=args.zipalign,
        expected_abi=args.expected_abi,
        strict_all_libs=not bool(args.allow_legacy_lib),
        allowed_legacy_libs=set(args.allow_legacy_lib),
    )


if __name__ == "__main__":
    main()
