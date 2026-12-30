"""Unit tests for corrected Phase 4 modules: axial_codec, sampling, and onnx_precision."""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import pytest
import torch

PIPELINE_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PIPELINE_DIR.parents[1]
RAW_MODELS_DIR = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0"
DATASETS_DIR = REPO_ROOT / "scratch" / "ocria_datasets"

if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from axial_codec import read_axial_archive, write_axial_tn16, write_axial_tnmx
from datasets.sampling import stratified_sample_pages
from golden_ref.table_pipeline import AxialGridHead
from onnx_precision import (
    PrecisionConfig,
    build_precision_variant,
    snapshot_quantized_semantics,
    validate_onnx_artifact,
    verify_quantized_semantics_preserved,
)


def test_axial_codec_tn16_and_tnmx_roundtrip(tmp_path: Path) -> None:
    src = RAW_MODELS_DIR / "tablenet_axial.bin"
    if not src.is_file():
        pytest.skip("Pinned raw tablenet_axial.bin not present")

    orig_tensors, orig_hdr, orig_pmap = read_axial_archive(src)
    assert orig_hdr["_container_magic"] == "TNET"
    assert len(orig_tensors) == 44
    assert all(v["storage_dtype"] == "float32" for v in orig_pmap.values())

    # 1. TN16 round-trip: reloaded weights must EXACTLY equal FP16-rounded original weights (no hidden FP32!)
    p16 = tmp_path / "axial.tn16"
    w16 = write_axial_tn16(src, p16, compute_dtype="float32")
    assert w16["bytes"] < src.stat().st_size * 0.55
    t16, h16, pm16 = read_axial_archive(p16)
    assert h16["_container_magic"] == "TN16"
    for name, arr in orig_tensors.items():
        expected = arr.astype(np.float16).astype(np.float32)
        np.testing.assert_array_equal(t16[name], expected)
        assert pm16[name]["storage_dtype"] == "float16"

    # 2. TNMX mixed INT8/FP16/FP32 round-trip + executable AxialGridHead reload
    policy: dict[str, str] = {}
    for nm, arr in orig_tensors.items():
        if "norm" in nm or ".rn." in nm or ".cn." in nm or ".fn." in nm:
            policy[nm] = "float32"
        elif arr.ndim == 2 and arr.size >= 1024:
            policy[nm] = "int8_per_row"
        else:
            policy[nm] = "float16"
    pmx_path = tmp_path / "axial.tnmx"
    wmx = write_axial_tnmx(src, pmx_path, policy, default_storage="float32", default_compute="float32")
    assert wmx["bytes"] < w16["bytes"]
    assert wmx["tensor_counts"]["int8_per_row"] > 0
    assert wmx["tensor_counts"]["float32"] > 0
    assert wmx["tensor_counts"]["float16"] > 0

    tmx, hmx, pmmx = read_axial_archive(pmx_path)
    assert hmx["_container_magic"] == "TNMX"
    for name, arr in orig_tensors.items():
        if policy[name] == "float32":
            np.testing.assert_array_equal(tmx[name], arr)
        elif policy[name] == "float16":
            np.testing.assert_array_equal(tmx[name], arr.astype(np.float16).astype(np.float32))
        else:
            # Verify dequantized int8_per_row matches quantized grid within 1 step
            max_abs = np.max(np.abs(arr), axis=1, keepdims=True)
            step = np.maximum(max_abs / 127.0, 1e-8)
            assert np.all(np.abs(tmx[name] - arr) <= step * 0.501)
            assert pmmx[name]["storage_dtype"] == "int8_per_row"

    head_orig, _ = AxialGridHead.from_tnet_bin(src)
    head_mx, _ = AxialGridHead.from_tnet_bin(pmx_path)
    assert head_mx.source_format == "TNMX"
    x = torch.randn(4, 3, int(orig_tensors["axial.cell_proj.weight"].shape[1])) * 0.25
    with torch.no_grad():
        mr0, md0, hd0 = head_orig(x)
        mr1, md1, hd1 = head_mx(x)
    assert torch.isfinite(mr1).all() and torch.isfinite(md1).all() and torch.isfinite(hd1).all()
    assert float(torch.max(torch.abs(mr1 - mr0))) < 1.0

    # 3. Corruption rejection
    bad = bytearray(pmx_path.read_bytes())
    bad[10] ^= 0xFF
    bad_path = tmp_path / "corrupt.tnmx"
    bad_path.write_bytes(bytes(bad))
    with pytest.raises((ValueError, UnicodeDecodeError, json.JSONDecodeError)):
        read_axial_archive(bad_path)


def test_stratified_sampling_determinism_and_coverage() -> None:
    opt_val = DATASETS_DIR / "opt_val"
    if not (opt_val / "manifest.json").is_file():
        pytest.skip("opt_val dataset not present")
    p1, m1 = stratified_sample_pages(opt_val, target_count=56, seed="unit_test_v2")
    p2, m2 = stratified_sample_pages(opt_val, target_count=56, seed="unit_test_v2")
    assert [p["page_id"] for p in p1] == [p["page_id"] for p in p2]
    assert m1["languages_covered"] == m1["languages_available"]
    assert m1["scenarios_covered"] == m1["scenarios_available"]
    assert len(m1["degradations"]) >= 2
    assert len(m1["table_complexities"]) >= 2
    assert len(p1) == 56


def test_onnx_precision_exclusion_and_qdq_preservation(tmp_path: Path) -> None:
    det_src = RAW_MODELS_DIR / "det.onnx"
    rec_src = RAW_MODELS_DIR / "rec_latin.onnx"
    if not det_src.is_file() or not rec_src.is_file():
        pytest.skip("Pinned raw ONNX models not present")

    # Independent FP16 weight storage vs FP16 arithmetic + manifest output
    det_b = tmp_path / "det_B.onnx"
    det_m = tmp_path / "det_B_manifest.json"
    summary = build_precision_variant(
        det_src,
        det_b,
        PrecisionConfig(name="test_B", enable_fp16_weights=True, enable_fp16_arith=False),
        model_kind="det",
        manifest_out_path=det_m,
    )
    assert summary["initializer_counts"]["fp16_storage"] > 0
    assert summary["operator_arith_counts"].get("float16", 0) == 0
    man = json.loads(det_m.read_text(encoding="utf-8"))
    assert len(man["tensors"]) > 0 and len(man["operators"]) > 0
    chk = validate_onnx_artifact(
        det_b,
        {"x": np.zeros((1, 3, 256, 256), dtype=np.float32)},
        expected_outputs=["prob"],
        providers=["CPUExecutionProvider"],
    )
    assert chk["valid"], chk

    # Upstream INT8/UINT8 recognizer protection check
    before = snapshot_quantized_semantics(rec_src)
    assert before["quantized_weight_count"] > 0
    rec_out = tmp_path / "rec_latin_const_fp16.onnx"
    build_precision_variant(
        rec_src,
        rec_out,
        PrecisionConfig(name="rec_test", enable_fp16_weights=True, enable_fp16_arith=False, preserve_quantized_initializers=True),
        model_kind="rec_latin",
    )
    after = snapshot_quantized_semantics(rec_out)
    ok, issues = verify_quantized_semantics_preserved(before, after)
    assert ok, issues
