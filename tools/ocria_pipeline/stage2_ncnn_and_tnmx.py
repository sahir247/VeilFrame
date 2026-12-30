#!/usr/bin/env python3
"""Stage 2: NCNN/PNNX conversion & native parity for the exact `28.97 MB` candidate.

Extends `convert_ncnn.py` to:
- Test exact `det.onnx` (FP32), `router.onnx` (FP32), `rec_latin.onnx` (QDQ + rewritten),
  `rec_world.onnx` (QDQ + rewritten), `tablenet.onnx` (FP32) AND `tablenet_E_attn_ffn_int8.onnx`!
- Audit ARM64 `layer_type_enum.h` support, unlowered `pnnx.*` custom ops, CPU vs RTX 4050 Vulkan,
  and dynamic shapes (`det` 1600x1248/1024x768/800x608, `rec` W=128..512).
- Cross-compile `native/test_tnet_axial.cpp` (supporting `TNET`, `TN16`, and `TNMX`) for
  Android `arm64-v8a` API 33 using NDK 27.2.12479018, verifying clean native compilation!
  (Honest separation: host Windows execution requires MSVC/MinGW; ARM64 execution requires ADB device.)
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path
from typing import Any

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from convert_ncnn import (
    EVAL_DIR,
    NCNN_OUT_DIR,
    OPT_MODELS_DIR,
    RAW_MODELS_DIR,
    _arm64_layer_types,
    _verify_det_ncnn,
    _verify_recognizer_ncnn,
    _verify_router_ncnn,
    _verify_tablenet_ncnn,
    inspect_ncnn_param,
    run_pnnx,
)


def _verify_tablenet_e_int8_ncnn(arm64_layers: set[str]) -> dict[str, Any]:
    cand_tn = OPT_MODELS_DIR / "tablenet_v2" / "tablenet_E_attn_ffn_int8.onnx"
    if not cand_tn.is_file():
        return {"exists": False}
    prefix = NCNN_OUT_DIR / "tablenet_e_int8_pnnx_attempt" / "tablenet_e"
    in_s1 = "[1,16,68]f32,[1,16]bool,[1,16,16,2]f32,[1,1,768,768]f32,[1,16,4]f32,[1,2]f32"
    in_s2 = "[1,24,68]f32,[1,24]bool,[1,24,24,2]f32,[1,1,768,768]f32,[1,24,4]f32,[1,2]f32"
    attempt = run_pnnx(cand_tn, prefix, input_shapes=in_s1, input_shapes2=in_s2, fp16=False)
    audit = inspect_ncnn_param(Path(attempt["ncnn_param"]), arm64_layers)
    return {
        "source_model": str(cand_tn),
        "pnnx_attempt": attempt,
        "param_audit": audit,
        "note": (
            "Tests whether weight-only ONNX `DequantizeLinear` INT8 inside `tablenet_E_attn_ffn_int8.onnx` "
            "lowers cleanly to native NCNN INT8 arithmetic or falls back / fails in PNNX."
        ),
    }


def _cross_compile_axial_arm64() -> dict[str, Any]:
    cpp_src = PIPELINE_DIR / "native" / "test_tnet_axial.cpp"
    ndk_root = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk" / "ndk"
    ndk_bins = sorted(ndk_root.glob("*/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android33-clang++.cmd"))
    if not ndk_bins:
        return {"compiled_arm64": False, "reason": "No aarch64-linux-android33-clang++.cmd found in Android SDK NDK"}
    cxx = ndk_bins[-1]
    out_bin = NCNN_OUT_DIR / "test_tnet_axial_arm64"
    out_bin.parent.mkdir(parents=True, exist_ok=True)
    cmd = [
        str(cxx),
        "-O2",
        "-std=c++17",
        "-Wall",
        "-Wextra",
        "-static-libstdc++",
        "-Wl,-z,max-page-size=16384",
        str(cpp_src),
        "-o",
        str(out_bin),
    ]
    res = subprocess.run(cmd, capture_output=True, text=True)
    return {
        "compiled_arm64": res.returncode == 0,
        "compiler": str(cxx),
        "binary_path": str(out_bin) if res.returncode == 0 else None,
        "binary_bytes": out_bin.stat().st_size if (res.returncode == 0 and out_bin.is_file()) else 0,
        "returncode": res.returncode,
        "warnings_or_errors": (res.stderr or "").strip()[:2000],
        "on_device_execution": "NOT_VERIFIED_NO_ADB_DEVICE",
    }


def main() -> int:
    NCNN_OUT_DIR.mkdir(parents=True, exist_ok=True)
    arm64_layers = _arm64_layer_types()
    print(f"=== Stage 2 NCNN/PNNX & Native TNMX Parity (arm64 enums={len(arm64_layers)}) ===", flush=True)

    print("  [1/6] det.onnx (FP32 -> NCNN ref & fp16 + Vulkan + dynamic shapes)...", flush=True)
    det = _verify_det_ncnn(arm64_layers)
    print(f"        ref_rc={det['pnnx_ref_fp32']['returncode']} unlowered={det['param_audit'].get('pnnx_unlowered_ops')} cpu_cmp={det['orig_onnx_vs_ref_ncnn_cpu'].get('cosine')} vk_cmp={det['orig_onnx_vs_opt_ncnn_vulkan'].get('cosine')}", flush=True)

    print("  [2/6] router.onnx (FP32 -> NCNN ref & fp16)...", flush=True)
    router = _verify_router_ncnn(arm64_layers)
    print(f"        ref_rc={router['pnnx_ref_fp32']['returncode']} group_agree={router['orig_onnx_vs_ref_ncnn'].get('group_argmax_agree_pct')}%", flush=True)

    print("  [3/6] rec_latin.onnx (raw QDQ + ReduceLogSumExp/QDQ rewrite -> NCNN CPU & Vulkan)...", flush=True)
    rec_lat = _verify_recognizer_ncnn("latin", arm64_layers)
    print(f"        raw_rc={rec_lat['raw_qdq_pnnx_attempt']['returncode']} rew_rc={rec_lat['pnnx_ref_fp32']['returncode']} rew_ids_match={rec_lat['orig_qdq_vs_rewritten_onnx']['ids_exact_match_batch']} unlowered={rec_lat['param_audit'].get('pnnx_unlowered_ops')}", flush=True)

    print("  [4/6] rec_world.onnx (raw QDQ + rewrite -> NCNN CPU & Vulkan)...", flush=True)
    rec_wld = _verify_recognizer_ncnn("world", arm64_layers)
    print(f"        raw_rc={rec_wld['raw_qdq_pnnx_attempt']['returncode']} rew_rc={rec_wld['pnnx_ref_fp32']['returncode']} rew_ids_match={rec_wld['orig_qdq_vs_rewritten_onnx']['ids_exact_match_batch']} unlowered={rec_wld['param_audit'].get('pnnx_unlowered_ops')}", flush=True)

    print("  [5/6] tablenet.onnx (orig FP32 & E_attn_ffn_int8 -> PNNX diagnostic)...", flush=True)
    tn_orig = _verify_tablenet_ncnn(arm64_layers)
    tn_e = _verify_tablenet_e_int8_ncnn(arm64_layers)
    print(f"        orig_rc={tn_orig['monolithic_pnnx_attempt']['returncode']} e_int8_rc={tn_e.get('pnnx_attempt', {}).get('returncode')}", flush=True)

    print("  [6/6] Cross-compiling native C++17 TNET/TN16/TNMX AxialGridHead for Android arm64-v8a API 33...", flush=True)
    ax_arm64 = _cross_compile_axial_arm64()
    print(f"        compiled_arm64={ax_arm64['compiled_arm64']} bytes={ax_arm64.get('binary_bytes')} err={ax_arm64.get('warnings_or_errors', '')[:120]}", flush=True)

    report = {
        "schema_version": "stage2_ncnn_and_tnmx_report_v1",
        "arm64_layer_enum_count": len(arm64_layers),
        "det": det,
        "router": router,
        "rec_latin": rec_lat,
        "rec_world": rec_wld,
        "tablenet_orig_fp32": tn_orig,
        "tablenet_E_attn_ffn_int8": tn_e,
        "axial_tnmx_cpp17_arm64": ax_arm64,
        "android_vulkan_runtime_status": "NOT_VERIFIED_NO_ADB_DEVICE (RTX 4050 desktop Vulkan tested above)",
    }
    out_path = EVAL_DIR / "stage2_ncnn_tnmx_parity_report.json"
    out_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"\nWrote Stage 2 report -> {out_path}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
