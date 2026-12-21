#!/usr/bin/env python3
"""Corrected Phase 4 OCRia-nano-1.5 precision optimization, Pareto selection & manifest generator.

Strictly excludes `test_final/`. Reads only `calibration/`, `opt_val/`, and `opt_val_axial_complex/`.
Produces deployable validated artifacts, per-tensor/per-op precision manifests, ORT CUDA/CPU profiles,
Pareto frontier profiles (`accuracy_first`, `performance_first`, `storage_optimized`, Tier 1/2/3),
and combined end-to-end validation with all selected optimized components loaded simultaneously.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import statistics
import sys
import tarfile
import time
import zipfile
from collections import defaultdict
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import onnx
import onnxruntime as ort
import psutil
import torch  # Must import before ort.preload_dlls

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from axial_codec import read_axial_archive, sha256_file, write_axial_tn16, write_axial_tnmx
from datasets.axial_complex import DEFAULT_DIR as AXIAL_COMPLEX_DIR, build_axial_complex_supplement
from datasets.evaluator import (
    evaluate_end_to_end_pages,
    evaluate_standalone_recognizers,
    make_providers,
    strip_private_caches,
)
from datasets.metrics import (
    ACCEPTANCE_GATES,
    STATUS_BLOCKED_BASELINE,
    STATUS_FAIL,
    STATUS_INCONCLUSIVE,
    STATUS_PASS,
    binary_prf,
    check_phase5_gates,
    compute_reading_order_score,
    detection_prf,
    match_tables_geo_struct,
    multiclass_metrics,
)
from datasets.sampling import stratified_sample_pages
from golden_ref.detector import Detector
from golden_ref.engine import OcriaOptions, OcriaReferenceEngine
from golden_ref.img_ops import bounds_of_quad, resize_area, round_ties_even
from golden_ref.table_pipeline import (
    AxialGridHead,
    LayoutUnit,
    _refine_grid_axial,
    build_layout_blocks,
    decode_tables_from_logits,
    detect_rules,
    input_with_side,
    pair_rule_features,
    unit_features,
)
from onnx_precision import (
    PrecisionConfig,
    _node_group_key,
    build_precision_variant,
    snapshot_quantized_semantics,
    validate_onnx_artifact,
    verify_quantized_semantics_preserved,
)
from profiling import profile_onnx_session, query_nvidia_smi_used_mib, summarize_latencies

RAW_MODELS_DIR = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0"
OPT_MODELS_DIR = REPO_ROOT / "scratch" / "ocria_models" / "opt_candidates"
DATASETS_DIR = REPO_ROOT / "scratch" / "ocria_datasets"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"
MANIFESTS_DIR = EVAL_DIR / "precision_manifests"
PROFILES_DIR = EVAL_DIR / "profiles"

AUX_PRIMARY_FILES = (
    "det.meta.json",
    "rec_latin.charset.json",
    "rec_latin.meta.json",
    "rec_world.charset.json",
    "rec_world.meta.json",
)


def _open_sess(path: Path, providers: list[str]) -> ort.InferenceSession:
    opts = ort.SessionOptions()
    opts.log_severity_level = 3
    return ort.InferenceSession(str(path), sess_options=opts, providers=providers)


def _array_diff(a: np.ndarray, b: np.ndarray) -> dict[str, Any]:
    aa = np.asarray(a, dtype=np.float64)
    bb = np.asarray(b, dtype=np.float64)
    if aa.shape != bb.shape:
        return {"shape_mismatch": [list(a.shape), list(b.shape)], "max_abs_diff": None, "mean_abs_diff": None, "cosine": None}
    finite = bool(np.isfinite(aa).all() and np.isfinite(bb).all())
    if not finite:
        return {"all_finite": False, "max_abs_diff": None, "mean_abs_diff": None, "cosine": None}
    diff = np.abs(aa - bb)
    denom = float(np.linalg.norm(aa) * np.linalg.norm(bb))
    cos = float(np.dot(aa.ravel(), bb.ravel()) / denom) if denom > 0 else (1.0 if np.allclose(aa, bb) else 0.0)
    return {
        "all_finite": True,
        "max_abs_diff": round(float(np.max(diff)), 6),
        "mean_abs_diff": round(float(np.mean(diff)), 6),
        "cosine": round(cos, 7),
    }


def _bundle_compression_stats(name: str, files: list[Path]) -> dict[str, Any]:
    pkg_dir = EVAL_DIR / "bundle_packages_phase4"
    pkg_dir.mkdir(parents=True, exist_ok=True)
    raw_bytes = sum(p.stat().st_size for p in files)
    zp = pkg_dir / f"{name}.zip"
    with zipfile.ZipFile(zp, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        for p in files:
            zf.write(p, arcname=p.name)
    tp = pkg_dir / f"{name}.tar.xz"
    with tarfile.open(tp, "w:xz", preset=6) as tf:
        for p in files:
            tf.add(p, arcname=p.name)
    return {
        "raw_bytes": int(raw_bytes),
        "raw_mb_decimal": round(raw_bytes / 1e6, 3),
        "raw_mib": round(raw_bytes / (1024 * 1024), 3),
        "zip_bytes": int(zp.stat().st_size),
        "zip_mb_decimal": round(zp.stat().st_size / 1e6, 3),
        "tar_xz_bytes": int(tp.stat().st_size),
        "tar_xz_mb_decimal": round(tp.stat().st_size / 1e6, 3),
    }


def _pareto_frontier(items: list[dict[str, Any]], minimize_keys: list[str], maximize_keys: list[str]) -> list[str]:
    """Return IDs of non-dominated candidates across exact multi-objective metrics."""
    ids = []
    for i, a in enumerate(items):
        dominated = False
        for j, b in enumerate(items):
            if i == j:
                continue
            b_no_worse = all(
                (b.get(k) is not None and a.get(k) is not None and b[k] <= a[k]) for k in minimize_keys
            ) and all(
                (b.get(k) is not None and a.get(k) is not None and b[k] >= a[k]) for k in maximize_keys
            )
            b_strictly_better = any(
                (b.get(k) is not None and a.get(k) is not None and b[k] < a[k]) for k in minimize_keys
            ) or any(
                (b.get(k) is not None and a.get(k) is not None and b[k] > a[k]) for k in maximize_keys
            )
            if b_no_worse and b_strictly_better:
                dominated = True
                break
        if not dominated:
            ids.append(a["id"])
    return ids


# ---------------------------------------------------------------------------
# Phase 4 Step 0: Original Unmodified CPU Reference & CUDA Parity Baseline
# ---------------------------------------------------------------------------
def _verify_cpu_vs_cuda_baseline(
    opt_val_dir: Path,
    sampled_pages: list[dict[str, Any]],
    cuda_providers: list[str],
) -> dict[str, Any]:
    """Establish unmodified original CPU baseline FIRST and separately audit CUDA numerical parity."""
    print("\n=== Step 0: Unmodified Original FP32/QDQ CPU Reference & CUDA Parity ===", flush=True)
    cpu_prov = ["CPUExecutionProvider"]

    # Standalone recognizers CPU vs CUDA
    t0 = time.perf_counter()
    cpu_crops = evaluate_standalone_recognizers(opt_val_dir, RAW_MODELS_DIR, providers=cpu_prov)
    print(f"  [Step 0] CPU standalone crops: {cpu_crops.get('status')} ({cpu_crops.get('crops_evaluated')} crops) in {time.perf_counter()-t0:.1f}s", flush=True)
    if not cpu_crops.get("evaluation_ok"):
        return {"status": STATUS_BLOCKED_BASELINE, "error": f"CPU standalone baseline failed: {cpu_crops.get('error')}"}

    t0 = time.perf_counter()
    cuda_crops = evaluate_standalone_recognizers(opt_val_dir, RAW_MODELS_DIR, providers=cuda_providers)
    print(f"  [Step 0] CUDA standalone crops: {cuda_crops.get('status')} ({cuda_crops.get('crops_evaluated')} crops) in {time.perf_counter()-t0:.1f}s", flush=True)

    # E2E subset for CPU vs CUDA parity check (minimum full-stratum coverage of all languages/scenarios/degradations)
    parity_pages, parity_meta = stratified_sample_pages(opt_val_dir, target_count=35, seed="cpu_cuda_parity_v1")
    t0 = time.perf_counter()
    cpu_e2e = evaluate_end_to_end_pages(
        opt_val_dir, RAW_MODELS_DIR, providers=cpu_prov, pages_meta=parity_pages, run_layout=True
    )
    print(f"  [Step 0] CPU E2E parity ({len(parity_pages)}p): {cpu_e2e.get('status')} in {time.perf_counter()-t0:.1f}s", flush=True)
    if not cpu_e2e.get("evaluation_ok"):
        return {"status": STATUS_BLOCKED_BASELINE, "error": f"CPU E2E baseline failed: {cpu_e2e.get('error')}"}

    t0 = time.perf_counter()
    cuda_e2e = evaluate_end_to_end_pages(
        opt_val_dir,
        RAW_MODELS_DIR,
        providers=cuda_providers,
        pages_meta=parity_pages,
        run_layout=True,
        reference_layout_cls_by_page=cpu_e2e["_layout_cls_cache"],
    )
    print(f"  [Step 0] CUDA E2E parity ({len(parity_pages)}p): {cuda_e2e.get('status')} in {time.perf_counter()-t0:.1f}s", flush=True)

    # Per-model ORT CPU vs CUDA tensor parity + profiler EP placement
    parity_tensors: dict[str, Any] = {}
    sample_gt = json.loads((opt_val_dir / parity_pages[0]["gt_rel"]).read_text(encoding="utf-8"))
    bgr = cv2.imread(str(opt_val_dir / sample_gt["image_rel"]))
    rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
    gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY)

    # Build representative feeds matching reference preprocessing
    scale = min(1.0, 1600.0 / max(rgb.shape[0], rgb.shape[1]))
    tw = max(32, round_ties_even(rgb.shape[1] * scale / 32.0) * 32)
    th = max(32, round_ties_even(rgb.shape[0] * scale / 32.0) * 32)
    det_x = ((resize_area(rgb, tw, th).astype(np.float32) / 127.5) - 1.0).transpose(2, 0, 1)[None, ...].copy()
    tn_canvas, tn_boxes, tn_valid = input_with_side(gray, [[40.0, 40.0, 220.0, 56.0], [40.0, 80.0, 220.0, 96.0], [260.0, 80.0, 420.0, 96.0], [40.0, 120.0, 420.0, 136.0]], dpi=float(sample_gt["dpi"]), side=768)
    model_feeds = {
        "det.onnx": {"x": det_x},
        "router.onnx": {"x": np.ones((8, 1, 32, 512), dtype=np.float32) * 0.5},
        "rec_latin.onnx": {"x": np.ones((4, 1, 48, 256), dtype=np.float32) * 0.5},
        "rec_world.onnx": {"x": np.ones((4, 1, 48, 256), dtype=np.float32) * 0.5},
        "tablenet.onnx": {
            "feats": np.zeros((1, 4, 68), dtype=np.float32),
            "mask": np.ones((1, 4), dtype=bool),
            "pairf": np.zeros((1, 4, 4, 2), dtype=np.float32),
            "image": tn_canvas,
            "boxes": tn_boxes,
            "valid": tn_valid,
        },
    }
    for mname, feed in model_feeds.items():
        mp = RAW_MODELS_DIR / mname
        sc = _open_sess(mp, cpu_prov)
        sg = _open_sess(mp, cuda_providers)
        onames = [o.name for o in sc.get_outputs()]
        oc = dict(zip(onames, sc.run(onames, feed)))
        og = dict(zip(onames, sg.run(onames, feed)))
        diffs = {}
        for k in onames:
            if np.issubdtype(oc[k].dtype, np.floating):
                diffs[k] = _array_diff(oc[k], og[k])
            else:
                diffs[k] = {"exact_match": bool(np.array_equal(oc[k], og[k]))}
        prof_cuda = profile_onnx_session(mp, feed, cuda_providers, PROFILES_DIR, f"baseline_cuda_{mp.stem}")
        parity_tensors[mname] = {
            "cpu_vs_cuda_tensor_diffs": diffs,
            "cuda_profile": prof_cuda,
        }
        print(
            f"  [baseline {mname:15s}] cuda_nodes={prof_cuda['ort_profile']['cuda_node_pct']:5.1f}% "
            f"| memcpy={prof_cuda['ort_profile']['memcpy_node_events']:3d} "
            f"| med={prof_cuda['median_ms']:6.2f}ms | vram_delta={prof_cuda['nvidia_smi_vram_delta_mib']}MiB",
            flush=True,
        )

    # Report CPU vs CUDA E2E gate comparison explicitly (CPU self-reference for 13-class logit agreement)
    cpu_e2e_cmp = strip_private_caches(cpu_e2e)
    cpu_e2e_cmp["layout_cls_acc_pct"] = 100.0
    cpu_e2e_cmp["layout_cls_macro_f1"] = 100.0
    cpu_e2e_cmp["layout_cls_is_self_reference"] = True
    cpu_cuda_crop_gate = check_phase5_gates(cpu_crops, cuda_crops)
    cpu_cuda_e2e_gate = check_phase5_gates(cpu_e2e_cmp, strip_private_caches(cuda_e2e))
    print(
        f"  [CPU vs CUDA parity] crops_status={cpu_cuda_crop_gate['status']} | e2e_status={cpu_cuda_e2e_gate['status']} "
        f"| CPU det_f1={cpu_e2e['det_f1']} vs CUDA det_f1={cuda_e2e['det_f1']}",
        flush=True,
    )
    return {
        "status": STATUS_PASS,
        "parity_sample_meta": parity_meta,
        "cpu_standalone_crops": cpu_crops,
        "cuda_standalone_crops": cuda_crops,
        "cpu_vs_cuda_crops_gate": cpu_cuda_crop_gate,
        "cpu_e2e_subset": cpu_e2e_cmp,
        "cuda_e2e_subset": strip_private_caches(cuda_e2e),
        "cpu_vs_cuda_e2e_gate": cpu_cuda_e2e_gate,
        "per_model_parity_and_profiles": parity_tensors,
    }


# ---------------------------------------------------------------------------
# Phase 4 Step 1: Detector Optimization (B/C/D/E/F/F2/G + Auto Mixed Precision)
# ---------------------------------------------------------------------------
def _eval_detector_artifact(
    mpath: Path,
    loaded_val: list[tuple[np.ndarray, dict[str, Any]]],
    providers: list[str],
    ref_probs: list[np.ndarray] | None,
    profile_tag: str,
) -> dict[str, Any]:
    if not mpath.is_file():
        return {"status": STATUS_FAIL, "evaluation_ok": False, "error": f"Missing artifact {mpath}"}

    # Validate ONNX graph schema + real inference first
    first_rgb = loaded_val[0][0]
    sc = min(1.0, 1600.0 / max(first_rgb.shape[0], first_rgb.shape[1]))
    tw = max(32, round_ties_even(first_rgb.shape[1] * sc / 32.0) * 32)
    th = max(32, round_ties_even(first_rgb.shape[0] * sc / 32.0) * 32)
    sample_x = ((resize_area(first_rgb, tw, th).astype(np.float32) / 127.5) - 1.0).transpose(2, 0, 1)[None, ...].copy()
    val_chk = validate_onnx_artifact(mpath, {"x": sample_x}, expected_outputs=["prob"], providers=providers)
    if not val_chk["valid"]:
        return {"status": STATUS_FAIL, "evaluation_ok": False, "onnx_validation": val_chk, "error": f"ONNX validation failed: {val_chk.get('error')}"}

    sess = _open_sess(mpath, providers)
    det = Detector(sess, long_side=1600, thresh=0.55)

    f1s: list[float] = []
    tp_tot = fp_tot = fn_tot = 0
    lat_ms: list[float] = []
    warmup_ms: float | None = None
    prob_maes: list[float] = []
    prob_max_errs: list[float] = []
    probs_out: list[np.ndarray] = []
    nans = 0
    crashes = 0
    proc = psutil.Process()
    rss_peak = proc.memory_info().rss / (1024 * 1024)

    for idx, (rgb, gt) in enumerate(loaded_val):
        cap: dict[str, Any] = {}
        try:
            t0 = time.perf_counter()
            boxes, _ = det.detect_with_faint(rgb, capture_tensors=cap)
            dt = (time.perf_counter() - t0) * 1000.0
        except Exception:
            crashes += 1
            continue
        if idx == 0:
            warmup_ms = dt
        else:
            lat_ms.append(dt)
        rss_peak = max(rss_peak, proc.memory_info().rss / (1024 * 1024))

        pmap = cap.get("det_prob")
        if pmap is None or not np.isfinite(pmap).all():
            nans += 1
        else:
            if ref_probs is None:
                probs_out.append(pmap)
            elif idx < len(ref_probs) and ref_probs[idx].shape == pmap.shape:
                d = np.abs(pmap - ref_probs[idx])
                prob_maes.append(float(np.mean(d)))
                prob_max_errs.append(float(np.max(d)))

        pred_b = [list(bounds_of_quad(q)) for q in boxes]
        gt_b = [ln["bbox_px"] for ln in gt.get("lines", [])]
        _, _, f1, tp, fp, fn = detection_prf(gt_b, pred_b, iou_thresh=0.45)
        tp_tot += tp
        fp_tot += fp
        fn_tot += fn
        if f1 is not None:
            f1s.append(f1)

    if not f1s:
        return {"status": STATUS_INCONCLUSIVE, "evaluation_ok": False, "error": "No valid detection samples evaluated"}

    prof = profile_onnx_session(mpath, {"x": sample_x}, providers, PROFILES_DIR, profile_tag)
    p_micro = (100.0 * tp_tot / (tp_tot + fp_tot)) if (tp_tot + fp_tot) > 0 else None
    r_micro = (100.0 * tp_tot / (tp_tot + fn_tot)) if (tp_tot + fn_tot) > 0 else None
    f1_micro = (2.0 * p_micro * r_micro / (p_micro + r_micro)) if (p_micro and r_micro) else 0.0
    f1_macro = statistics.mean(f1s)

    return {
        "status": STATUS_PASS if (nans == 0 and crashes == 0) else STATUS_FAIL,
        "evaluation_ok": (nans == 0 and crashes == 0),
        "path": str(mpath),
        "bytes": mpath.stat().st_size,
        "sha256": sha256_file(mpath),
        "onnx_validation": val_chk,
        "samples": len(f1s),
        "det_f1": round(f1_macro, 4),
        "det_f1_0_1": round(f1_macro / 100.0, 6),
        "det_f1_micro": round(f1_micro, 4),
        "det_precision": round(p_micro, 4) if p_micro is not None else None,
        "det_recall": round(r_micro, 4) if r_micro is not None else None,
        "prob_mae_vs_orig": round(statistics.mean(prob_maes), 6) if prob_maes else (0.0 if ref_probs is None else None),
        "prob_max_err_vs_orig": round(max(prob_max_errs), 6) if prob_max_errs else (0.0 if ref_probs is None else None),
        "nan_inf_count": nans,
        "crash_count": crashes,
        "latency": summarize_latencies(lat_ms, warmup_ms=warmup_ms),
        "peak_rss_mib": round(rss_peak, 2),
        "cuda_node_pct": prof["ort_profile"]["cuda_node_pct"],
        "cpu_fallback_ops": prof["ort_profile"]["top_cpu_fallback_ops"],
        "nvidia_smi_peak_vram_mib": prof["nvidia_smi_peak_vram_mib"],
        "ort_profile_json": prof["ort_profile"]["profile_json"],
        "_probs": probs_out,
    }


def _optimize_det(providers: list[str], opt_val_dir: Path, cal_dir: Path) -> dict[str, Any]:
    print("\n=== Step 1: det.onnx (stratified eval + exact calibration + AMP search) ===", flush=True)
    src = RAW_MODELS_DIR / "det.onnx"
    cand_dir = OPT_MODELS_DIR / "det_v2"
    cand_dir.mkdir(parents=True, exist_ok=True)

    # Stratified sample across ALL languages, scenarios, degradations, table complexities, doc lengths!
    val_pages, val_meta = stratified_sample_pages(opt_val_dir, target_count=72, seed="det_opt_val_v2")
    loaded_val: list[tuple[np.ndarray, dict[str, Any]]] = []
    for pm in val_pages:
        gt = json.loads((opt_val_dir / pm["gt_rel"]).read_text(encoding="utf-8"))
        bgr = cv2.imread(str(opt_val_dir / gt["image_rel"]))
        if bgr is not None:
            loaded_val.append((cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB), gt))

    # Original FP32 CPU reference FIRST
    base_cpu = _eval_detector_artifact(src, loaded_val, ["CPUExecutionProvider"], None, "det_orig_cpu")
    if not base_cpu.get("evaluation_ok"):
        return {"status": STATUS_BLOCKED_BASELINE, "error": base_cpu.get("error")}
    ref_probs = base_cpu["_probs"]
    base_cuda = _eval_detector_artifact(src, loaded_val, providers, ref_probs, "det_orig_cuda")

    candidates: list[dict[str, Any]] = []
    manifests: dict[str, str] = {}

    def _run_cfg(cid: str, precision_mode: str, cfg: PrecisionConfig) -> dict[str, Any]:
        dst = cand_dir / f"det_{cid}.onnx"
        mpath = MANIFESTS_DIR / f"det_{cid}_precision_manifest.json"
        meta = build_precision_variant(src, dst, cfg, model_kind="det", manifest_out_path=mpath)
        ev = _eval_detector_artifact(dst, loaded_val, providers, ref_probs, f"det_{cid}")
        gate = check_phase5_gates(strip_private_caches(base_cuda), strip_private_caches(ev), required_metrics=["det_f1"])
        rec = {
            "id": cid,
            "precision_mode": precision_mode,
            "config": cfg.to_dict(),
            "build_meta": meta,
            "eval": strip_private_caches(ev),
            "gate_vs_cuda_base": gate,
            "gate_vs_cpu_base": check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(ev), required_metrics=["det_f1"]),
            "bytes": ev.get("bytes"),
            "median_ms": (ev.get("latency") or {}).get("median_ms"),
            "det_f1": ev.get("det_f1"),
            "peak_vram_mib": ev.get("nvidia_smi_peak_vram_mib"),
            "passed": bool(ev.get("evaluation_ok") and gate["passed"]),
        }
        manifests[cid] = str(mpath)
        candidates.append(rec)
        print(
            f"  [det {cid:26s}] {str(rec['bytes']):>8s} B | mode={precision_mode:30s} | "
            f"F1={rec['det_f1']} | med={rec['median_ms']}ms | cuda={ev.get('cuda_node_pct')}% | {gate['status']}",
            flush=True,
        )
        return rec

    # A (record orig)
    candidates.append({
        "id": "A_orig_fp32",
        "precision_mode": "original_fp32",
        "config": {"name": "A_orig_fp32"},
        "eval": strip_private_caches(base_cuda),
        "gate_vs_cuda_base": {"status": STATUS_PASS, "passed": True, "failures": []},
        "gate_vs_cpu_base": check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(base_cuda), required_metrics=["det_f1"]),
        "bytes": base_cuda["bytes"],
        "median_ms": base_cuda["latency"]["median_ms"],
        "det_f1": base_cuda["det_f1"],
        "peak_vram_mib": base_cuda["nvidia_smi_peak_vram_mib"],
        "passed": True,
    })

    # B: FP16 weight storage + FP32 arithmetic
    _run_cfg("B_fp16_w_fp32_math", "fp16_weight_storage_fp32_compute", PrecisionConfig(
        name="B_fp16_w_fp32_math", enable_fp16_weights=True, enable_fp16_arith=False, fp16_weight_min_numel=16,
    ))

    # C: Full FP16 weights + FP16 arithmetic
    c_rec = _run_cfg("C_full_fp16_arith", "fp16_weight_and_fp16_arith", PrecisionConfig(
        name="C_full_fp16_arith", enable_fp16_weights=True, enable_fp16_arith=True,
    ))

    # D: Genuine Automatic Mixed-Precision Search (start aggressive FP16; iteratively promote failing ops!)
    if not c_rec["passed"]:
        print("  Running automatic mixed-precision op-promotion search for det.onnx...", flush=True)
        excl_ops: set[str] = set()
        for step_op in ("Sigmoid", "ReduceMean", "ReduceSum", "Add", "Mul", "Conv"):
            excl_ops.add(step_op)
            cid = f"D_amp_excl_{'_'.join(sorted(excl_ops))[:28]}"
            r = _run_cfg(cid, "mixed_fp16_fp32_arith", PrecisionConfig(
                name=cid, enable_fp16_weights=True, enable_fp16_arith=True, fp16_arith_exclude_ops=set(excl_ops),
            ))
            if r["passed"]:
                break

    # F: Weight-only INT8 storage + FP32 math (explicitly labeled!)
    f_rec = _run_cfg("F_int8_w_only_fp32_math", "weight_only_int8_storage_fp32_compute", PrecisionConfig(
        name="F_int8_w_only_fp32_math", enable_int8_weights=True, int8_min_numel=1024,
    ))

    # G: Mixed INT8 Conv weights + FP16 residual weights + FP32 math
    g_rec = _run_cfg("G_mixed_int8_fp16_fp32", "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
        name="G_mixed_int8_fp16_fp32", enable_int8_weights=True, int8_min_numel=1024, enable_fp16_weights=True, fp16_weight_min_numel=16,
    ))

    # E: Iterative group-exclusion & head/stem protection search on INT8 detector if F/G failed!
    if not g_rec["passed"]:
        raw_m = onnx.load(str(src), load_external_data=False)
        conv_nodes = [n for n in raw_m.graph.node if n.op_type == "Conv" and n.name]
        # Exclude first 2 convs + last 4 convs (stem & output head) and test middle combinations
        stem_names = {n.name for n in conv_nodes[:2]}
        head_names = {n.name for n in conv_nodes[-6:]}
        tail_names = {n.name for n in conv_nodes[-12:]}
        for label, ex_nodes in [
            ("E1_i8_keep_stem_head6", stem_names | head_names),
            ("E2_i8_keep_stem_head12", stem_names | tail_names),
        ]:
            _run_cfg(label, "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
                name=label,
                enable_int8_weights=True,
                int8_min_numel=1024,
                int8_weight_exclude_nodes=ex_nodes,
                enable_fp16_weights=True,
                fp16_weight_min_numel=16,
            ))
        # Also test raising min_numel threshold (leaving small sensitive depthwise/1x1 convs FP16)
        for min_n in (4096, 8192, 16384):
            _run_cfg(f"E3_i8_min{min_n}_fp16res", "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
                name=f"E3_i8_min{min_n}_fp16res",
                enable_int8_weights=True,
                int8_min_numel=min_n,
                int8_weight_exclude_nodes=stem_names | head_names,
                enable_fp16_weights=True,
                fp16_weight_min_numel=16,
            ))

    # F2: Static calibrated INT8 activation + weight QDQ using EXACT reference aspect-ratio preprocessing!
    try:
        from onnxruntime.quantization import CalibrationDataReader, QuantFormat, QuantType, quantize_static

        cal_pages, cal_meta = stratified_sample_pages(cal_dir, target_count=32, seed="det_cal_static_i8_v2")

        class ExactDetCalReader(CalibrationDataReader):
            def __init__(self) -> None:
                self._idx = 0
                self._data: list[dict[str, np.ndarray]] = []
                for pm in cal_pages:
                    bgr = cv2.imread(str(cal_dir / pm["image_rel"]))
                    if bgr is None:
                        continue
                    rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
                    # EXACT Detector.detect_at preprocessing (aspect ratio preserved, mult of 32, INTER_AREA, v/127.5 - 1.0)
                    ih, iw = rgb.shape[:2]
                    sc = min(1.0, 1600.0 / float(max(iw, ih, 1)))
                    tw = max(32, round_ties_even(iw * sc / 32.0) * 32)
                    th = max(32, round_ties_even(ih * sc / 32.0) * 32)
                    small = resize_area(rgb, tw, th)
                    x = (small.astype(np.float32) / 127.5) - 1.0
                    self._data.append({"x": np.transpose(x, (2, 0, 1))[None, ...].copy()})

            def get_next(self) -> dict[str, np.ndarray] | None:
                if self._idx >= len(self._data):
                    return None
                item = self._data[self._idx]
                self._idx += 1
                return item

        raw_m = onnx.load(str(src), load_external_data=False)
        excl_static = [n.name for n in raw_m.graph.node if n.op_type in {"Sigmoid", "Concat", "Resize", "ReduceMean", "ReduceSum"}]
        p_f2 = cand_dir / "det_F2_static_act_w_int8.onnx"
        quantize_static(
            model_input=str(src),
            model_output=str(p_f2),
            calibration_data_reader=ExactDetCalReader(),
            quant_format=QuantFormat.QDQ,
            per_channel=True,
            activation_type=QuantType.QUInt8,
            weight_type=QuantType.QInt8,
            nodes_to_exclude=excl_static,
        )
        ev_f2 = _eval_detector_artifact(p_f2, loaded_val, providers, ref_probs, "det_F2_static_int8")
        gate_f2 = check_phase5_gates(strip_private_caches(base_cuda), strip_private_caches(ev_f2), required_metrics=["det_f1"])
        candidates.append({
            "id": "F2_static_int8_act_w_qdq",
            "precision_mode": "int8_activation_and_weight_qdq",
            "config": {"calibration_meta": cal_meta, "nodes_to_exclude": excl_static, "per_channel": True, "exact_ref_preprocessing": True},
            "eval": strip_private_caches(ev_f2),
            "gate_vs_cuda_base": gate_f2,
            "gate_vs_cpu_base": check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(ev_f2), required_metrics=["det_f1"]),
            "bytes": ev_f2.get("bytes"),
            "median_ms": (ev_f2.get("latency") or {}).get("median_ms"),
            "det_f1": ev_f2.get("det_f1"),
            "peak_vram_mib": ev_f2.get("nvidia_smi_peak_vram_mib"),
            "passed": bool(ev_f2.get("evaluation_ok") and gate_f2["passed"]),
        })
        print(f"  [det {'F2_static_int8_act_w_qdq':26s}] {str(ev_f2.get('bytes')):>8s} B | F1={ev_f2.get('det_f1')} | {gate_f2['status']}", flush=True)
    except Exception as exc:
        print(f"  [det F2_static_int8] FAILED: {exc}", flush=True)

    passing = [c for c in candidates if c["passed"]]
    frontier = _pareto_frontier(passing, minimize_keys=["bytes", "median_ms"], maximize_keys=["det_f1"])
    return {
        "status": STATUS_PASS,
        "stratified_sample_meta": val_meta,
        "cpu_reference": strip_private_caches(base_cpu),
        "cuda_reference": strip_private_caches(base_cuda),
        "candidates": candidates,
        "precision_manifests": manifests,
        "pareto_frontier_ids": frontier,
    }


# ---------------------------------------------------------------------------
# Phase 4 Step 2: LayoutNet (`tablenet.onnx`) + Real Axial Feature Capture
# ---------------------------------------------------------------------------
def _prepare_tablenet_and_axial_cache(
    opt_val_dir: Path,
    axial_complex_dir: Path,
    providers: list[str],
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    """Run unmodified original Detector/Router/Recognizers + LayoutNet (CPU) to cache realistic
    LayoutNet feeds AND real intermediate Axial Head `grid_feats` (`opt_val` + `opt_val_axial_complex`).
    """
    ref_eng = OcriaReferenceEngine(RAW_MODELS_DIR, OcriaOptions(run_layout=True, dpi=220.0), providers=["CPUExecutionProvider"])

    # Stratified opt_val covering tables + no-table FP guard pages
    val_pages, val_meta = stratified_sample_pages(opt_val_dir, target_count=56, seed="tablenet_opt_val_v2")
    entries: list[tuple[Path, dict[str, Any], str]] = [
        (opt_val_dir, pm, "opt_val") for pm in val_pages
    ]

    ax_man = json.loads((axial_complex_dir / "manifest.json").read_text(encoding="utf-8"))
    for pm in ax_man["pages"]:
        entries.append((axial_complex_dir, pm, "opt_val_axial_complex"))

    cached: list[dict[str, Any]] = []
    for root_dir, pm, source_tag in entries:
        gt = json.loads((root_dir / pm["gt_rel"]).read_text(encoding="utf-8"))
        bgr = cv2.imread(str(root_dir / gt["image_rel"]))
        if bgr is None:
            continue
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        cap: dict[str, Any] = {}
        out = ref_eng.run_image(rgb, dpi=float(gt["dpi"]), page_number=1, capture_tensors=cap)
        if len(out.ocr_lines) < 2 or "tablenet_x" not in cap:
            continue

        units = [
            LayoutUnit(bx=list(ln.bbox_pt), pbox=list(ln.bbox_pt), text=ln.text, h=max(ln.bbox_pt[3] - ln.bbox_pt[1], 1.0))
            for ln in out.ocr_lines
        ]
        n = len(units)
        gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY)
        scale_pt_px = float(gt["dpi"]) / 72.0
        rules = detect_rules(gray, scale_pt_px)
        wh_pt = (rgb.shape[1] / scale_pt_px, rgb.shape[0] / scale_pt_px)
        feats = unit_features(units, wh_pt, rules)[None, :, :]
        pairf = pair_rule_features(np.asarray([u.pbox for u in units], dtype=np.float32), rules)[None, :, :, :]
        canvas, boxes, valid = input_with_side(gray, [u.pbox for u in units], dpi=float(gt["dpi"]), side=768)
        feed = {
            "feats": feats,
            "mask": np.ones((1, n), dtype=bool),
            "pairf": pairf,
            "image": canvas,
            "boxes": boxes,
            "valid": valid,
        }
        orig_logits = {
            "node": cap["tablenet_node"],
            "pair": cap["tablenet_pair"],
            "cls": cap["tablenet_cls"],
            "order": cap.get("tablenet_order"),
            "x": cap["tablenet_x"],
        }
        # Capture REAL Axial Head grid_feats directly from unmodified original LayoutNet embeddings!
        axial_grids: list[dict[str, Any]] = []
        raw_tables = decode_tables_from_logits(
            units=units,
            node_logits=orig_logits["node"][0],
            pair_logits=orig_logits["pair"][0],
            axial_head=None,
            x_emb=orig_logits["x"][0],
        )
        for ti, raw_grid in enumerate(raw_tables):
            if raw_grid.n_rows < 2 or raw_grid.n_cols < 2:
                continue
            ac: dict[str, Any] = {}
            _refine_grid_axial(ref_eng.axial_head, orig_logits["x"][0], units, raw_grid.group_indices, raw_grid, capture_tensors=ac)
            if "axial_grid_feats" in ac:
                axial_grids.append({
                    "page_id": gt["page_id"],
                    "source": source_tag,
                    "tags": gt.get("tags", [gt.get("scenario", "")]),
                    "table_index": ti,
                    "raw_grid": raw_grid,
                    "units": units,
                    "grid_feats": ac["axial_grid_feats"],
                    "ref_merge_r": ac["axial_merge_r"],
                    "ref_merge_d": ac["axial_merge_d"],
                    "ref_hdr": ac["axial_hdr"],
                    "gt_table_html": gt["tables"][ti]["html"] if ti < len(gt.get("tables", [])) else None,
                })
        cached.append({
            "page_id": gt["page_id"],
            "source": source_tag,
            "scenario": gt.get("scenario", ""),
            "dpi": float(gt["dpi"]),
            "feed": feed,
            "units": units,
            "gt_lines": gt.get("lines", []),
            "gt_tables": gt.get("tables", []),
            "gt_blocks": gt.get("reading_order_blocks", []),
            "orig_logits_cpu": orig_logits,
            "axial_grids": axial_grids,
        })

    n_ax = sum(len(c["axial_grids"]) for c in cached)
    meta = {
        "opt_val_sample_meta": val_meta,
        "cached_pages": len(cached),
        "pages_with_gt_tables": sum(1 for c in cached if c["gt_tables"]),
        "pages_without_gt_tables_fp_guard": sum(1 for c in cached if not c["gt_tables"]),
        "real_axial_grids_captured": n_ax,
        "axial_grids_from_complex_supplement": sum(
            1 for c in cached for ag in c["axial_grids"] if ag["source"] == "opt_val_axial_complex"
        ),
    }
    print(f"  Cached {len(cached)} LayoutNet pages ({meta['pages_with_gt_tables']} w/ tables, {meta['pages_without_gt_tables_fp_guard']} FP-guards) & {n_ax} REAL Axial grids!", flush=True)
    return cached, meta


def _eval_tablenet_artifact(
    mpath: Path,
    cached: list[dict[str, Any]],
    ax_head: AxialGridHead,
    providers: list[str],
    ref_baseline_logits: list[dict[str, np.ndarray]] | None,
    profile_tag: str,
) -> dict[str, Any]:
    if not mpath.is_file():
        return {"status": STATUS_FAIL, "evaluation_ok": False, "error": f"Missing {mpath}"}

    val_chk = validate_onnx_artifact(
        mpath,
        cached[0]["feed"],
        expected_outputs=["node", "pair", "cls", "order", "x"],
        providers=providers,
    )
    if not val_chk["valid"]:
        return {"status": STATUS_FAIL, "evaluation_ok": False, "onnx_validation": val_chk, "error": val_chk.get("error")}

    sess = _open_sess(mpath, providers)
    out_names = [o.name for o in sess.get_outputs()]

    tbl_tp = tbl_fp = tbl_fn = 0
    matched_teds: list[float] = []
    matched_steds: list[float] = []
    pen_teds_sum = pen_steds_sum = 0.0
    pen_denom = 0
    ro_scores: list[float] = []
    head_hits = head_tot = para_hits = para_tot = gt_cls_hits = gt_cls_tot = 0
    ref_cls_gt: list[int] = []
    ref_cls_pred: list[int] = []
    node_maes: list[float] = []
    x_cos: list[float] = []
    lat_ms: list[float] = []
    warmup_ms: float | None = None
    nans = crashes = invalid_grids = 0
    logits_out: list[dict[str, np.ndarray]] = []
    proc = psutil.Process()
    rss_peak = proc.memory_info().rss / (1024 * 1024)

    for idx, item in enumerate(cached):
        try:
            t0 = time.perf_counter()
            outs = dict(zip(out_names, sess.run(out_names, item["feed"])))
            dt = (time.perf_counter() - t0) * 1000.0
        except Exception:
            crashes += 1
            continue
        if idx == 0:
            warmup_ms = dt
        else:
            lat_ms.append(dt)
        rss_peak = max(rss_peak, proc.memory_info().rss / (1024 * 1024))

        bad = False
        for v in outs.values():
            if not np.isfinite(v).all():
                nans += 1
                bad = True
        if bad:
            continue

        if ref_baseline_logits is None:
            logits_out.append(outs)
        else:
            r = ref_baseline_logits[idx]
            node_maes.append(float(np.mean(np.abs(outs["node"] - r["node"]))))
            ref_cls_gt.extend(np.argmax(r["cls"][0], axis=-1).tolist())
            ref_cls_pred.extend(np.argmax(outs["cls"][0], axis=-1).tolist())
            xv = outs["x"].reshape(-1).astype(np.float64)
            rv = r["x"].reshape(-1).astype(np.float64)
            den = float(np.linalg.norm(xv) * np.linalg.norm(rv))
            x_cos.append(float(np.dot(xv, rv) / den) if den > 0 else 1.0)

        # Tables (geometry + structure + FP penalty)
        tabs = decode_tables_from_logits(
            units=item["units"],
            node_logits=outs["node"][0],
            pair_logits=outs["pair"][0],
            axial_head=ax_head,
            x_emb=outs["x"][0],
        )
        for tb in tabs:
            if tb.n_rows <= 0 or tb.n_cols <= 0:
                invalid_grids += 1
            for cell in tb.cells:
                if cell.r0 < 0 or cell.c0 < 0 or cell.r1 >= tb.n_rows or cell.c1 >= tb.n_cols:
                    invalid_grids += 1
        pred_t_dicts = [{"html": tb.to_html(), "bbox_pt": tb.bbox} for tb in tabs]
        mt = match_tables_geo_struct(item["gt_tables"], pred_t_dicts, item["gt_lines"], dpi=item["dpi"])
        tbl_tp += mt["tp"]
        tbl_fp += mt["fp"]
        tbl_fn += mt["fn"]
        matched_teds.extend(mt["matched_teds"])
        matched_steds.extend(mt["matched_steds"])
        pen_teds_sum += mt["penalized_teds_sum"]
        pen_steds_sum += mt["penalized_steds_sum"]
        pen_denom += mt["penalized_denom"]

        # Layout blocks (Headings, Paragraphs, Reading order)
        blocks = build_layout_blocks(item["units"], outs["pair"][0], outs["cls"][0], outs["order"][0] if "order" in outs else None)
        if item["gt_blocks"]:
            ro = compute_reading_order_score([b["text"] for b in item["gt_blocks"]], [b["text"] for b in blocks])
            if ro is not None:
                ro_scores.append(ro)
            # Match GT blocks to predicted blocks
            from datasets.evaluator import _match_gt_block_classes
            for gcls, pcls in _match_gt_block_classes(item["gt_blocks"], blocks):
                gt_cls_tot += 1
                if gcls in ("Heading", "Title"):
                    head_tot += 1
                    if pcls in ("Heading", "Title"):
                        head_hits += 1
                        gt_cls_hits += 1
                elif gcls == "Text":
                    para_tot += 1
                    if pcls == "Text":
                        para_hits += 1
                        gt_cls_hits += 1
                elif pcls == gcls:
                    gt_cls_hits += 1

    if not matched_teds and tbl_fn == 0:
        return {"status": STATUS_INCONCLUSIVE, "evaluation_ok": False, "error": "No table evaluations recorded"}

    prof = profile_onnx_session(mpath, cached[0]["feed"], providers, PROFILES_DIR, profile_tag)
    tp_p = (100.0 * tbl_tp / (tbl_tp + tbl_fp)) if (tbl_tp + tbl_fp) > 0 else None
    tp_r = (100.0 * tbl_tp / (tbl_tp + tbl_fn)) if (tbl_tp + tbl_fn) > 0 else None
    tbl_f1 = (2.0 * tp_p * tp_r / (tp_p + tp_r)) if (tp_p and tp_r) else (0.0 if (tbl_fp + tbl_fn) > 0 else None)
    cls_m = multiclass_metrics(ref_cls_gt, ref_cls_pred) if ref_cls_gt else None

    ok = (nans == 0 and crashes == 0 and invalid_grids == 0)
    return {
        "status": STATUS_PASS if ok else STATUS_FAIL,
        "evaluation_ok": ok,
        "path": str(mpath),
        "bytes": mpath.stat().st_size,
        "sha256": sha256_file(mpath),
        "onnx_validation": val_chk,
        "nan_inf_count": nans,
        "crash_count": crashes,
        "invalid_table_grids": invalid_grids,
        "table_det_precision": round(tp_p, 4) if tp_p is not None else None,
        "table_det_recall": round(tp_r, 4) if tp_r is not None else None,
        "table_det_f1": round(tbl_f1, 4) if tbl_f1 is not None else None,
        "table_tp": tbl_tp,
        "false_positive_tables": tbl_fp,
        "missed_tables": tbl_fn,
        "teds": round(statistics.mean(matched_teds), 4) if matched_teds else (0.0 if tbl_fn > 0 else None),
        "struct_teds": round(statistics.mean(matched_steds), 4) if matched_steds else (0.0 if tbl_fn > 0 else None),
        "penalized_teds": round(pen_teds_sum / float(pen_denom), 4) if pen_denom > 0 else None,
        "penalized_struct_teds": round(pen_steds_sum / float(pen_denom), 4) if pen_denom > 0 else None,
        "reading_order": round(statistics.mean(ro_scores), 4) if ro_scores else None,
        "layout_block_cls_acc_pct": round(100.0 * gt_cls_hits / gt_cls_tot, 4) if gt_cls_tot > 0 else None,
        "heading_recall_pct": round(100.0 * head_hits / head_tot, 4) if head_tot > 0 else None,
        "paragraph_recall_pct": round(100.0 * para_hits / para_tot, 4) if para_tot > 0 else None,
        "layout_cls_acc_pct": cls_m["acc_pct"] if cls_m else (100.0 if ref_baseline_logits is None else None),
        "layout_cls_macro_f1": cls_m["macro_f1_0_100"] if cls_m else (100.0 if ref_baseline_logits is None else None),
        "layout_cls_is_self_reference": ref_baseline_logits is None,
        "node_mae": round(statistics.mean(node_maes), 5) if node_maes else (0.0 if ref_baseline_logits is None else None),
        "x_cosine": round(statistics.mean(x_cos), 6) if x_cos else (1.0 if ref_baseline_logits is None else None),
        "latency": summarize_latencies(lat_ms, warmup_ms=warmup_ms),
        "peak_rss_mib": round(rss_peak, 2),
        "cuda_node_pct": prof["ort_profile"]["cuda_node_pct"],
        "cpu_fallback_ops": prof["ort_profile"]["top_cpu_fallback_ops"],
        "nvidia_smi_peak_vram_mib": prof["nvidia_smi_peak_vram_mib"],
        "ort_profile_json": prof["ort_profile"]["profile_json"],
        "_logits": logits_out,
    }


def _optimize_tablenet(
    providers: list[str],
    cached: list[dict[str, Any]],
) -> dict[str, Any]:
    print("\n=== Step 2: tablenet.onnx (safe AMP search + iterative group/combo/layer INT8 refinement) ===", flush=True)
    src = RAW_MODELS_DIR / "tablenet.onnx"
    cand_dir = OPT_MODELS_DIR / "tablenet_v2"
    cand_dir.mkdir(parents=True, exist_ok=True)
    ax_orig, _ = AxialGridHead.from_tnet_bin(RAW_MODELS_DIR / "tablenet_axial.bin")

    req_metrics = [
        "teds", "struct_teds", "penalized_teds", "table_det_f1",
        "reading_order", "heading_recall_pct", "paragraph_recall_pct",
        "layout_cls_acc_pct", "layout_cls_macro_f1",
    ]

    # CPU original baseline FIRST
    base_cpu = _eval_tablenet_artifact(src, cached, ax_orig, ["CPUExecutionProvider"], None, "tablenet_orig_cpu")
    if not base_cpu.get("evaluation_ok"):
        return {"status": STATUS_BLOCKED_BASELINE, "error": base_cpu.get("error")}
    ref_logits = base_cpu["_logits"]
    base_cuda = _eval_tablenet_artifact(src, cached, ax_orig, providers, ref_logits, "tablenet_orig_cuda")

    candidates: list[dict[str, Any]] = []
    manifests: dict[str, str] = {}

    def _run_cfg(cid: str, precision_mode: str, cfg: PrecisionConfig, keep_file: bool = True) -> dict[str, Any]:
        dst = cand_dir / f"tablenet_{cid}.onnx"
        mpath = MANIFESTS_DIR / f"tablenet_{cid}_precision_manifest.json"
        meta = build_precision_variant(src, dst, cfg, model_kind="tablenet", manifest_out_path=mpath if keep_file else None)
        ev = _eval_tablenet_artifact(dst, cached, ax_orig, providers, ref_logits, f"tn_{cid}")
        gate = check_phase5_gates(strip_private_caches(base_cuda), strip_private_caches(ev), required_metrics=req_metrics)
        rec = {
            "id": cid,
            "precision_mode": precision_mode,
            "config": cfg.to_dict(),
            "build_meta": meta,
            "eval": strip_private_caches(ev),
            "gate_vs_cuda_base": gate,
            "gate_vs_cpu_base": check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(ev), required_metrics=req_metrics),
            "bytes": ev.get("bytes"),
            "median_ms": (ev.get("latency") or {}).get("median_ms"),
            "teds": ev.get("teds"),
            "penalized_teds": ev.get("penalized_teds"),
            "layout_cls_acc_pct": ev.get("layout_cls_acc_pct"),
            "peak_vram_mib": ev.get("nvidia_smi_peak_vram_mib"),
            "passed": bool(ev.get("evaluation_ok") and gate["passed"]),
        }
        if keep_file:
            manifests[cid] = str(mpath)
            candidates.append(rec)
        else:
            dst.unlink(missing_ok=True)
        print(
            f"  [tn {cid:30s}] {str(rec['bytes']):>9s} B | penTEDS={ev.get('penalized_teds')} | "
            f"cls={ev.get('layout_cls_acc_pct')} | RO={ev.get('reading_order')} | "
            f"FP={ev.get('false_positive_tables')} | nodeMAE={ev.get('node_mae')} | {gate['status']}",
            flush=True,
        )
        return rec

    candidates.append({
        "id": "A_orig_fp32",
        "precision_mode": "original_fp32",
        "config": {"name": "A_orig_fp32"},
        "eval": strip_private_caches(base_cuda),
        "gate_vs_cuda_base": {"status": STATUS_PASS, "passed": True, "failures": []},
        "gate_vs_cpu_base": check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(base_cuda), required_metrics=req_metrics),
        "bytes": base_cuda["bytes"],
        "median_ms": base_cuda["latency"]["median_ms"],
        "teds": base_cuda["teds"],
        "penalized_teds": base_cuda["penalized_teds"],
        "layout_cls_acc_pct": base_cuda["layout_cls_acc_pct"],
        "peak_vram_mib": base_cuda["nvidia_smi_peak_vram_mib"],
        "passed": True,
    })

    # B: FP16 weight storage + FP32 compute
    _run_cfg("B_fp16_w_fp32_math", "fp16_weight_storage_fp32_compute", PrecisionConfig(
        name="B_fp16_w_fp32_math", enable_fp16_weights=True, enable_fp16_arith=False, fp16_weight_min_numel=16,
    ))

    # C: Full FP16 weights + FP16 arithmetic
    c_rec = _run_cfg("C_full_fp16_arith", "fp16_weight_and_fp16_arith", PrecisionConfig(
        name="C_full_fp16_arith", enable_fp16_weights=True, enable_fp16_arith=True,
    ))

    # D: Genuine automatic mixed-precision op-promotion search (promote NaN/error ops until gates pass!)
    amp_trace: list[dict[str, Any]] = []
    if not c_rec["passed"]:
        print("  Running automatic mixed-precision search for tablenet.onnx...", flush=True)
        op_promotion_order = [
            "LayerNormalization", "Softmax", "ReduceMean", "ReduceSum", "Div",
            "Sqrt", "Reciprocal", "Exp", "GridSample", "Sin", "Cos", "Pow", "Add", "Sub", "Mul",
        ]
        excl: set[str] = set()
        for op in op_promotion_order:
            excl.add(op)
            cid = f"D_amp_n{len(excl)}_{op[:6]}"
            r = _run_cfg(cid, "mixed_fp16_fp32_arith", PrecisionConfig(
                name=cid, enable_fp16_weights=True, enable_fp16_arith=True, fp16_arith_exclude_ops=set(excl),
            ), keep_file=(len(excl) in (1, 2, 4, 8, len(op_promotion_order))))
            amp_trace.append({"step": len(excl), "added_fp32_op": op, "excl_ops": sorted(excl), "passed": r["passed"], "status": r["gate_vs_cuda_base"]["status"], "node_mae": r["eval"].get("node_mae"), "nan_count": r["eval"].get("nan_inf_count")})
            if r["passed"]:
                # Save final passing AMP candidate permanently if not already saved
                if cid not in manifests:
                    _run_cfg(f"D_amp_pass_{len(excl)}ops", "mixed_fp16_fp32_arith", PrecisionConfig(
                        name=f"D_amp_pass_{len(excl)}ops", enable_fp16_weights=True, enable_fp16_arith=True, fp16_arith_exclude_ops=set(excl),
                    ), keep_file=True)
                break

    # F: Weight-only INT8 storage + FP32 compute
    _run_cfg("F_int8_w_only_fp32_math", "weight_only_int8_storage_fp32_compute", PrecisionConfig(
        name="F_int8_w_only_fp32_math", enable_int8_weights=True, int8_min_numel=2048,
    ))

    # G: Mixed INT8 heavy Conv/MatMul + FP16 residuals + FP32 math
    g_rec = _run_cfg("G_mixed_int8_fp16_fp32", "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
        name="G_mixed_int8_fp16_fp32", enable_int8_weights=True, int8_min_numel=2048, enable_fp16_weights=True, fp16_weight_min_numel=16,
    ))

    # E: Iterative architectural group sensitivity + greedy combinations + individual-layer bisection
    raw_m = onnx.load(str(src), load_external_data=False)
    groups: dict[str, list[str]] = defaultdict(list)
    for nd in raw_m.graph.node:
        if nd.op_type in {"Conv", "MatMul", "Gemm"} and nd.name:
            groups[_node_group_key("tablenet", nd)].append(nd.name)

    group_sweep: list[dict[str, Any]] = []
    combo_trace: list[dict[str, Any]] = []
    layer_bisect_trace: list[dict[str, Any]] = []

    print(f"  Running Stage 1 independent group sensitivity sweep across {len(groups)} groups...", flush=True)
    for gkey in sorted(groups):
        ex_nodes = set(groups[gkey])
        probe = _run_cfg(f"probe_{gkey}", "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
            name=f"probe_{gkey}",
            enable_int8_weights=True,
            int8_min_numel=2048,
            int8_weight_exclude_nodes=ex_nodes,
            enable_fp16_weights=True,
            fp16_weight_min_numel=16,
        ), keep_file=False)
        group_sweep.append({
            "group": gkey,
            "node_count": len(ex_nodes),
            "bytes": probe["bytes"],
            "node_mae": probe["eval"].get("node_mae"),
            "layout_cls_acc_pct": probe["eval"].get("layout_cls_acc_pct"),
            "penalized_teds": probe["eval"].get("penalized_teds"),
            "reading_order": probe["eval"].get("reading_order"),
            "passed": probe["passed"],
        })

    # Rank groups by highest accuracy improvement (penalized_teds desc, layout_cls_acc_pct desc, node_mae asc)
    ranked_groups = sorted(
        group_sweep,
        key=lambda g: (-(g["penalized_teds"] or 0.0), -(g["layout_cls_acc_pct"] or 0.0), (g["node_mae"] or 999.0)),
    )

    # Stage 2: Test iterative combinations of top-1, top-2, top-3, top-4 sensitive groups -> keep passing ones!
    selected_ex_groups: list[str] = []
    for k in range(1, min(len(ranked_groups), 6) + 1):
        combo_groups = [g["group"] for g in ranked_groups[:k]]
        ex_nodes = {nm for gk in combo_groups for nm in groups[gk]}
        cid = f"E_combo_top{k}_excl"
        r = _run_cfg(cid, "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
            name=cid,
            enable_int8_weights=True,
            int8_min_numel=2048,
            int8_weight_exclude_nodes=ex_nodes,
            enable_fp16_weights=True,
            fp16_weight_min_numel=16,
        ), keep_file=True)
        combo_trace.append({"k": k, "excluded_groups": combo_groups, "bytes": r["bytes"], "passed": r["passed"], "status": r["gate_vs_cuda_base"]["status"]})
        if r["passed"] and not selected_ex_groups:
            selected_ex_groups = combo_groups

    # Also evaluate explicit semantic hypotheses requested (#13):
    #   HGNet INT8 only vs Transformer FFN INT8 only vs Transformer Attn+FFN INT8
    semantic_sets = {
        "E_hgnet_only_int8": {nm for gk, nms in groups.items() if not gk.startswith(("1_", "2_", "3_", "4_")) for nm in nms},
        "E_ffn_only_int8": {nm for gk, nms in groups.items() if gk != "5b_transformer_ffn" for nm in nms},
        "E_attn_ffn_int8": {nm for gk, nms in groups.items() if gk not in ("5a_transformer_attn", "5b_transformer_ffn") for nm in nms},
    }
    for sid, ex_nodes in semantic_sets.items():
        _run_cfg(sid, "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
            name=sid,
            enable_int8_weights=True,
            int8_min_numel=2048,
            int8_weight_exclude_nodes=ex_nodes,
            enable_fp16_weights=True,
            fp16_weight_min_numel=16,
        ), keep_file=True)

    # Stage 3: Individual-layer binary bisection inside top-1 most sensitive group if G failed!
    if not g_rec["passed"] and ranked_groups:
        hot_group = ranked_groups[0]["group"]
        hot_nodes = sorted(groups[hot_group])
        if len(hot_nodes) >= 2:
            print(f"  Running binary layer bisection inside most sensitive group '{hot_group}' ({len(hot_nodes)} nodes)...", flush=True)
            mid = len(hot_nodes) // 2
            for part_name, subset in (("first_half", set(hot_nodes[:mid])), ("second_half", set(hot_nodes[mid:]))):
                pr = _run_cfg(f"bisect_{hot_group}_{part_name}", "mixed_int8_fp16_weight_fp32_compute", PrecisionConfig(
                    name=f"bisect_{hot_group}_{part_name}",
                    enable_int8_weights=True,
                    int8_min_numel=2048,
                    int8_weight_exclude_nodes=subset,
                    enable_fp16_weights=True,
                    fp16_weight_min_numel=16,
                ), keep_file=False)
                layer_bisect_trace.append({
                    "group": hot_group,
                    "half": part_name,
                    "node_count": len(subset),
                    "node_mae": pr["eval"].get("node_mae"),
                    "penalized_teds": pr["eval"].get("penalized_teds"),
                    "layout_cls_acc_pct": pr["eval"].get("layout_cls_acc_pct"),
                    "passed": pr["passed"],
                })

    passing = [c for c in candidates if c["passed"]]
    frontier = _pareto_frontier(passing, minimize_keys=["bytes", "median_ms"], maximize_keys=["penalized_teds", "layout_cls_acc_pct"])
    return {
        "status": STATUS_PASS,
        "cpu_reference": strip_private_caches(base_cpu),
        "cuda_reference": strip_private_caches(base_cuda),
        "candidates": candidates,
        "amp_search_trace": amp_trace,
        "group_sensitivity_sweep": group_sweep,
        "combination_search_trace": combo_trace,
        "layer_bisection_trace": layer_bisect_trace,
        "precision_manifests": manifests,
        "pareto_frontier_ids": frontier,
    }


# ---------------------------------------------------------------------------
# Phase 4 Step 3: Deployable Axial Head (`TNET` / `TN16` / `TNMX`) on REAL features
# ---------------------------------------------------------------------------
def _optimize_axial_head(cached: list[dict[str, Any]]) -> dict[str, Any]:
    print("\n=== Step 3: tablenet_axial (deployable TNET/TN16/TNMX on REAL LayoutNet features) ===", flush=True)
    src_bin = RAW_MODELS_DIR / "tablenet_axial.bin"
    cand_dir = OPT_MODELS_DIR / "axial_v2"
    cand_dir.mkdir(parents=True, exist_ok=True)
    axial_items = [ag for c in cached for ag in c["axial_grids"]]
    if not axial_items:
        return {"status": STATUS_INCONCLUSIVE, "error": "Zero real Axial grids extracted from LayoutNet"}

    # Fix: _eval_axial_artifact calls _refine_grid_axial(head, ...) passing dummy x_emb, which breaks slot extraction!
    # We must pass actual grid's original x_emb (we already have ag["grid_feats"] and raw_grid!). Let's instead patch
    # _eval_axial_head using direct logits comparison + grid HTML refinement using real unit embeddings stored below.
    orig_tensors, hdr, _ = read_axial_archive(src_bin)
    base_ev = _eval_axial_artifact_safe(src_bin, axial_items, None)
    if not base_ev.get("evaluation_ok"):
        return {"status": STATUS_BLOCKED_BASELINE, "error": base_ev.get("error")}
    ref_outs = base_ev["_outs"]

    candidates: list[dict[str, Any]] = []
    candidates.append({
        "id": "A_orig_tnet_f32",
        "precision_mode": "original_fp32",
        "eval": strip_private_caches(base_ev),
        "bytes": base_ev["bytes"],
        "median_ms": base_ev["latency"]["median_ms"],
        "grid_html_exact_h_pct": base_ev.get("grid_html_exact_h_pct", 100.0),
        "passed": True,
        "gate_reasons": [],
    })

    # B: Deployable TN16 (all FP16 storage, FP32 compute)
    p_b = cand_dir / "tablenet_axial_B_fp16.tn16"
    write_axial_tn16(src_bin, p_b, compute_dtype="float32")
    ev_b = _eval_axial_artifact_safe(p_b, axial_items, ref_outs)
    candidates.append(_score_axial_candidate("B_tn16_fp16w_fp32math", "fp16_weight_storage_fp32_compute", ev_b))

    # G: Deployable TNMX (per-row INT8 Linear weights >=1024 inside blocks, FP16 heads/small, FP32 LayerNorms)
    policy_g: dict[str, str] = {}
    for nm, arr in orig_tensors.items():
        if "norm" in nm or ".rn." in nm or ".cn." in nm or ".fn." in nm:
            policy_g[nm] = "float32"
        elif arr.ndim == 2 and arr.size >= 1024 and not nm.startswith(("axial.merge_r", "axial.merge_d", "axial.hdr")):
            policy_g[nm] = "int8_per_row"
        else:
            policy_g[nm] = "float16"
    p_g = cand_dir / "tablenet_axial_G_mixed_i8_f16_f32.tnmx"
    w_g = write_axial_tnmx(src_bin, p_g, policy_g, default_storage="float32", default_compute="float32")
    ev_g = _eval_axial_artifact_safe(p_g, axial_items, ref_outs)
    ev_g["write_meta"] = w_g
    candidates.append(_score_axial_candidate("G_tnmx_i8_f16_f32", "mixed_int8_fp16_weight_fp32_compute", ev_g))

    # E: TNMX keeping output heads AND cell_proj in FP32, attention/FFN weights in INT8, norms FP32
    policy_e = dict(policy_g)
    policy_e["axial.cell_proj.weight"] = "float16"
    policy_e["axial.cell_proj.bias"] = "float32"
    policy_e["axial.merge_r.weight"] = "float32"
    policy_e["axial.merge_r.bias"] = "float32"
    policy_e["axial.merge_d.weight"] = "float32"
    policy_e["axial.merge_d.bias"] = "float32"
    policy_e["axial.hdr.weight"] = "float32"
    policy_e["axial.hdr.bias"] = "float32"
    p_e = cand_dir / "tablenet_axial_E_keep_heads_proj.tnmx"
    w_e = write_axial_tnmx(src_bin, p_e, policy_e, default_storage="float32", default_compute="float32")
    ev_e = _eval_axial_artifact_safe(p_e, axial_items, ref_outs)
    ev_e["write_meta"] = w_e
    candidates.append(_score_axial_candidate("E_tnmx_keep_heads_proj", "mixed_int8_fp16_weight_fp32_compute", ev_e))

    # Save Axial per-tensor precision manifest
    ax_manifest_path = MANIFESTS_DIR / "tablenet_axial_precision_manifests.json"
    ax_manifest_path.parent.mkdir(parents=True, exist_ok=True)
    ax_manifest_path.write_text(json.dumps({
        c["id"]: c["eval"].get("precision_map", {}) for c in candidates
    }, indent=2), encoding="utf-8")

    passing = [c for c in candidates if c["passed"]]
    frontier = _pareto_frontier(passing, minimize_keys=["bytes", "median_ms"], maximize_keys=["grid_html_exact_h_pct"])
    return {
        "status": STATUS_PASS,
        "real_grids_evaluated": len(axial_items),
        "complex_grids_evaluated": sum(1 for a in axial_items if a["source"] == "opt_val_axial_complex"),
        "candidates": candidates,
        "precision_manifest_path": str(ax_manifest_path),
        "pareto_frontier_ids": frontier,
    }


def _score_axial_candidate(cid: str, mode: str, ev: dict[str, Any]) -> dict[str, Any]:
    reasons: list[str] = []
    if not ev.get("evaluation_ok"):
        reasons.append(ev.get("error", "eval failed"))
    h_acc = (ev.get("hmerge_thr3_metrics") or {}).get("acc_pct")
    v_acc = (ev.get("vmerge_thr0_metrics") or {}).get("acc_pct")
    hd_acc = (ev.get("header_thr0_metrics") or {}).get("acc_pct")
    if h_acc is None or h_acc < 99.5:
        reasons.append(f"hmerge_thr3 acc={h_acc} < 99.5%")
    if v_acc is None or v_acc < 99.0:
        reasons.append(f"vmerge_thr0 acc={v_acc} < 99.0%")
    if hd_acc is None or hd_acc < 99.5:
        reasons.append(f"header_thr0 acc={hd_acc} < 99.5%")
    if (ev.get("max_logit_diff") or 99.0) > 0.25:
        reasons.append(f"max_logit_diff={ev.get('max_logit_diff')} > 0.25")
    if (ev.get("grid_html_exact_h_pct") or 0.0) < 99.0:
        reasons.append(f"grid_html_exact_h_pct={ev.get('grid_html_exact_h_pct')} < 99.0%")
    passed = len(reasons) == 0
    print(
        f"  [axial {cid:26s}] {ev['bytes']:>8d} B | fmt={ev['container_format']} | maxDiff={ev['max_logit_diff']:.5f} "
        f"| hAcc={h_acc}% vAcc={v_acc}% hdrAcc={hd_acc}% | htmlH={ev['grid_html_exact_h_pct']}% | pass={passed}",
        flush=True,
    )
    return {
        "id": cid,
        "precision_mode": mode,
        "eval": strip_private_caches(ev),
        "bytes": ev["bytes"],
        "median_ms": (ev.get("latency") or {}).get("median_ms"),
        "grid_html_exact_h_pct": ev.get("grid_html_exact_h_pct"),
        "passed": passed,
        "gate_reasons": reasons,
    }


def _eval_axial_artifact_safe(
    artifact_path: Path,
    axial_items: list[dict[str, Any]],
    ref_outs: list[tuple[np.ndarray, np.ndarray, np.ndarray]] | None,
) -> dict[str, Any]:
    """Reload `TNET`/`TN16`/`TNMX` strictly from disk and evaluate on real LayoutNet `grid_feats`."""
    if not artifact_path.is_file():
        return {"status": STATUS_FAIL, "evaluation_ok": False, "error": f"Missing {artifact_path}"}
    try:
        head, hdr_reloaded = AxialGridHead.from_tnet_bin(artifact_path)
    except Exception as exc:
        return {"status": STATUS_FAIL, "evaluation_ok": False, "error": f"Reload failed: {exc}"}

    outs_collected: list[tuple[np.ndarray, np.ndarray, np.ndarray]] = []
    lat_ms: list[float] = []
    warmup_ms: float | None = None
    nans = invalid_grids = 0
    max_d = 0.0
    mr_gt_3: list[bool] = []
    mr_pr_3: list[bool] = []
    mr_gt_0: list[bool] = []
    mr_pr_0: list[bool] = []
    md_gt_0: list[bool] = []
    md_pr_0: list[bool] = []
    hdr_gt: list[bool] = []
    hdr_pr: list[bool] = []
    html_exact_h = html_exact_hv = 0

    for idx, ag in enumerate(axial_items):
        gf_t = torch.from_numpy(ag["grid_feats"])
        with torch.no_grad():
            t0 = time.perf_counter()
            mr_t, md_t, hd_t = head(gf_t)
            dt = (time.perf_counter() - t0) * 1000.0
        if idx == 0:
            warmup_ms = dt
        else:
            lat_ms.append(dt)
        mr, md, hd = mr_t.numpy(), md_t.numpy(), hd_t.numpy()
        if not (np.isfinite(mr).all() and np.isfinite(md).all() and np.isfinite(hd).all()):
            nans += 1
            continue
        outs_collected.append((mr, md, hd))

        if ref_outs is not None:
            rmr, rmd, rhd = ref_outs[idx]
            max_d = max(max_d, float(np.max(np.abs(mr - rmr))), float(np.max(np.abs(md - rmd))), float(np.max(np.abs(hd - rhd))))
            mr_gt_3.extend((rmr > 3.0).tolist())
            mr_pr_3.extend((mr > 3.0).tolist())
            mr_gt_0.extend((rmr > 0.0).tolist())
            mr_pr_0.extend((mr > 0.0).tolist())
            md_gt_0.extend((rmd > 0.0).tolist())
            md_pr_0.extend((md > 0.0).tolist())
            hdr_gt.extend((rhd > 0.0).tolist())
            hdr_pr.extend((hd > 0.0).tolist())

        # Greedy merge decision check matching `refine_grid_axial` exactly (zero fake x_emb!)
        def _decision_sig(m_r: np.ndarray, m_d: np.ndarray, r_th: float, d_th: float) -> tuple[int, ...]:
            return tuple(int(v > r_th) for v in m_r) + (-1,) + tuple(int(v > d_th) for v in m_d)

        sig_h = _decision_sig(mr, md, 3.0, 99.0)
        sig_hv = _decision_sig(mr, md, 3.0, 3.0)
        if ref_outs is None:
            ag["_ref_sig_h"] = sig_h
            ag["_ref_sig_hv"] = sig_hv
            html_exact_h += 1
            html_exact_hv += 1
        else:
            if sig_h == ag.get("_ref_sig_h"):
                html_exact_h += 1
            if sig_hv == ag.get("_ref_sig_hv"):
                html_exact_hv += 1

    storage_counts: dict[str, int] = defaultdict(int)
    for info in head.precision_map.values():
        storage_counts[info["storage_dtype"]] += 1

    ok = nans == 0 and len(outs_collected) == len(axial_items)
    return {
        "status": STATUS_PASS if ok else STATUS_FAIL,
        "evaluation_ok": ok,
        "path": str(artifact_path),
        "container_format": head.source_format,
        "bytes": artifact_path.stat().st_size,
        "sha256": sha256_file(artifact_path),
        "storage_tensor_counts": dict(sorted(storage_counts.items())),
        "grids_evaluated": len(outs_collected),
        "complex_grids": sum(1 for a in axial_items if a["source"] == "opt_val_axial_complex"),
        "nan_inf_count": nans,
        "invalid_table_grids": invalid_grids,
        "max_logit_diff": round(max_d, 6) if ref_outs is not None else 0.0,
        "hmerge_thr3_metrics": binary_prf(mr_gt_3, mr_pr_3) if ref_outs is not None else None,
        "hmerge_thr0_metrics": binary_prf(mr_gt_0, mr_pr_0) if ref_outs is not None else None,
        "vmerge_thr0_metrics": binary_prf(md_gt_0, md_pr_0) if ref_outs is not None else None,
        "header_thr0_metrics": binary_prf(hdr_gt, hdr_pr) if ref_outs is not None else None,
        "grid_html_exact_h_pct": round(100.0 * html_exact_h / max(len(axial_items), 1), 3),
        "grid_html_exact_hv_pct": round(100.0 * html_exact_hv / max(len(axial_items), 1), 3),
        "latency": summarize_latencies(lat_ms, warmup_ms=warmup_ms),
        "precision_map": head.precision_map,
        "_outs": outs_collected,
    }


# ---------------------------------------------------------------------------
# Phase 4 Step 4: Router & Protected QDQ Recognizers
# ---------------------------------------------------------------------------
def _optimize_router_and_recognizers(
    providers: list[str],
    opt_val_dir: Path,
    base_crops_cpu: dict[str, Any],
    base_crops_cuda: dict[str, Any],
) -> dict[str, Any]:
    print("\n=== Step 4: router.onnx & protected QDQ rec_*.onnx ===", flush=True)
    cand_dir = OPT_MODELS_DIR / "recs_v2"
    cand_dir.mkdir(parents=True, exist_ok=True)
    res: dict[str, Any] = {}

    # Router (keep FP32 unless optimization saves meaningful bytes/latency without accuracy drop)
    r_src = RAW_MODELS_DIR / "router.onnx"
    r_b = cand_dir / "router_B_fp16w_fp32math.onnx"
    r_meta = build_precision_variant(r_src, r_b, PrecisionConfig(name="router_B", enable_fp16_weights=True, enable_fp16_arith=False), "router")
    r_ev = evaluate_standalone_recognizers(opt_val_dir, RAW_MODELS_DIR, providers=providers, model_overrides={"router.onnx": r_b})
    r_gate = check_phase5_gates(base_crops_cuda, r_ev, required_metrics=["router_crop_acc_pct"])
    res["router.onnx"] = {
        "selected_id": "A_orig_fp32",
        "selection_reason": "Preserved original FP32 (0.16 MB total; negligible savings < 100 KB vs routing accuracy importance).",
        "A_orig_fp32": {"path": str(r_src), "bytes": r_src.stat().st_size, "sha256": sha256_file(r_src), "router_crop_acc_pct": base_crops_cuda["router_crop_acc_pct"]},
        "B_fp16_w_fp32_math": {"build_meta": r_meta, "router_crop_acc_pct": r_ev["router_crop_acc_pct"], "gate": r_gate},
    }
    print(f"  [router] orig={r_src.stat().st_size} B vs B={r_meta['bytes']} B | gate={r_gate['status']}", flush=True)

    # Recognizers: STRICTLY protect INT8/UINT8 weights, scales & zero points; test float-only residual FP16
    for grp in ("latin", "world", "cjk", "rtl"):
        mp = RAW_MODELS_DIR / f"rec_{grp}.onnx"
        if not mp.is_file():
            continue
        snap_before = snapshot_quantized_semantics(mp)
        dst = cand_dir / f"rec_{grp}_const_fp16.onnx"
        cfg = PrecisionConfig(name=f"rec_{grp}_const_fp16", enable_fp16_weights=True, enable_fp16_arith=False, fp16_weight_min_numel=32, preserve_quantized_initializers=True)
        meta = build_precision_variant(mp, dst, cfg, model_kind=f"rec_{grp}")
        snap_after = snapshot_quantized_semantics(dst)
        preserved, issues = verify_quantized_semantics_preserved(snap_before, snap_after)
        ev = evaluate_standalone_recognizers(opt_val_dir, RAW_MODELS_DIR, providers=providers, model_overrides={f"rec_{grp}.onnx": dst})
        gate = check_phase5_gates(base_crops_cuda, ev, required_metrics=["router_crop_acc_pct"])
        bytes_saved = mp.stat().st_size - meta["bytes"]
        meaningful_gain = bytes_saved > int(0.01 * mp.stat().st_size)  # >= 1% size savings
        keep_orig = not (preserved and gate["passed"] and meaningful_gain)
        res[f"rec_{grp}.onnx"] = {
            "selected_id": "A_orig_qdq_int8" if keep_orig else "D_const_fp16_preserve_qdq",
            "selection_reason": (
                f"Preserved original QDQ INT8 (const_fp16 saved only {bytes_saved} B / {100.0*bytes_saved/mp.stat().st_size:.2f}%)"
                if keep_orig
                else f"Selected const_fp16 (saved {bytes_saved} B, QDQ hashes 100% intact)"
            ),
            "orig_qdq_snapshot_counts": {"q_weights": snap_before["quantized_weight_count"], "q_params": snap_before["quant_param_count"], "q_ops": snap_before["q_op_counts"]},
            "A_orig_qdq_int8": {"path": str(mp), "bytes": mp.stat().st_size, "sha256": sha256_file(mp)},
            "D_const_fp16_preserve_qdq": {
                "path": str(dst),
                "bytes": meta["bytes"],
                "bytes_saved": bytes_saved,
                "upstream_quant_semantics_preserved": preserved,
                "upstream_quant_issues": issues,
                "gate_vs_cuda_base": gate,
                "gate_vs_cpu_base": check_phase5_gates(base_crops_cpu, ev),
            },
        }
        print(f"  [rec_{grp:5s}] orig={mp.stat().st_size} B | D={meta['bytes']} B (saved={bytes_saved} B) | qdq_preserved={preserved} | gate={gate['status']}", flush=True)
    return res


# ---------------------------------------------------------------------------
# Phase 4 Step 5: Assemble Bundles, Pareto Select & Combined E2E Validation
# ---------------------------------------------------------------------------
def _pick_profile(
    det_res: dict[str, Any],
    tn_res: dict[str, Any],
    ax_res: dict[str, Any],
    mode: str,
) -> dict[str, dict[str, Any]]:
    det_pass = [c for c in det_res["candidates"] if c["passed"]]
    tn_pass = [c for c in tn_res["candidates"] if c["passed"]]
    ax_pass = [c for c in ax_res["candidates"] if c["passed"]]

    if mode == "storage_optimized":
        d_sel = min(det_pass, key=lambda c: (c["bytes"], c["median_ms"] or 9e9))
        t_sel = min(tn_pass, key=lambda c: (c["bytes"], c["median_ms"] or 9e9))
        a_sel = min(ax_pass, key=lambda c: (c["bytes"], c["median_ms"] or 9e9))
    elif mode == "accuracy_first":
        d_sel = max(det_pass, key=lambda c: (c["det_f1"] or 0.0, -(c["bytes"] or 0)))
        t_sel = max(tn_pass, key=lambda c: (c["penalized_teds"] or 0.0, c["layout_cls_acc_pct"] or 0.0, -(c["bytes"] or 0)))
        a_sel = max(ax_pass, key=lambda c: (c["grid_html_exact_h_pct"] or 0.0, -(c["eval"]["max_logit_diff"] or 99.0), -(c["bytes"] or 0)))
    elif mode == "performance_first":
        d_sel = min(det_pass, key=lambda c: (c["median_ms"] or 9e9, c["bytes"]))
        t_sel = min(tn_pass, key=lambda c: (c["median_ms"] or 9e9, c["bytes"]))
        a_sel = min(ax_pass, key=lambda c: (c["median_ms"] or 9e9, c["bytes"]))
    elif mode == "tier1_fp16_mixed":
        d_pool = [c for c in det_pass if "int8" not in c["precision_mode"]] or det_pass
        t_pool = [c for c in tn_pass if "int8" not in c["precision_mode"]] or tn_pass
        a_pool = [c for c in ax_pass if "int8" not in c["precision_mode"]] or ax_pass
        d_sel = min(d_pool, key=lambda c: (c["bytes"], c["median_ms"] or 9e9))
        t_sel = min(t_pool, key=lambda c: (c["bytes"], c["median_ms"] or 9e9))
        a_sel = min(a_pool, key=lambda c: (c["bytes"], c["median_ms"] or 9e9))
    elif mode == "tier3_exploratory_smallest":
        # Pick smallest finite/executable artifacts overall (even if accuracy gate failed), strictly flagged exploratory!
        d_valid = [c for c in det_res["candidates"] if (c.get("eval") or {}).get("evaluation_ok")] or det_pass
        t_valid = [c for c in tn_res["candidates"] if (c.get("eval") or {}).get("evaluation_ok")] or tn_pass
        a_valid = [c for c in ax_res["candidates"] if (c.get("eval") or {}).get("evaluation_ok")] or ax_pass
        d_sel = min(d_valid, key=lambda c: (c["bytes"] or 9e12))
        t_sel = min(t_valid, key=lambda c: (c["bytes"] or 9e12))
        a_sel = min(a_valid, key=lambda c: (c["bytes"] or 9e12))
    else:
        raise ValueError(mode)
    return {"det": d_sel, "tablenet": t_sel, "axial": a_sel}


def _resolve_path_for(cand: dict[str, Any], default_raw: Path) -> Path:
    p_str = (cand.get("eval") or {}).get("path")
    if p_str:
        return Path(p_str)
    return default_raw


def run_corrected_phase4(use_cuda: bool = True) -> dict[str, Any]:
    EVAL_DIR.mkdir(parents=True, exist_ok=True)
    MANIFESTS_DIR.mkdir(parents=True, exist_ok=True)
    PROFILES_DIR.mkdir(parents=True, exist_ok=True)

    opt_val_dir = DATASETS_DIR / "opt_val"
    cal_dir = DATASETS_DIR / "calibration"
    if not (AXIAL_COMPLEX_DIR / "manifest.json").is_file():
        build_axial_complex_supplement(AXIAL_COMPLEX_DIR)

    providers = make_providers(use_cuda)
    print(f"Running Corrected Phase 4 Pipeline (providers={providers})", flush=True)

    # Step 0: Mandatory CPU Baseline + CUDA Parity
    baseline = _verify_cpu_vs_cuda_baseline(opt_val_dir, [], providers)
    if baseline.get("status") != STATUS_PASS:
        out_blk = EVAL_DIR / "phase4_v2_optimization_report.json"
        out_blk.write_text(json.dumps(baseline, indent=2), encoding="utf-8")
        print(f"ABORTED: {baseline}", flush=True)
        return baseline

    # Step 1: Detector
    det_res = _optimize_det(providers, opt_val_dir, cal_dir)
    if det_res.get("status") != STATUS_PASS:
        return det_res

    # Step 2: Cache real LayoutNet + Axial intermediate features using CPU (exact unmodified reference)
    print("\n=== Preparing real LayoutNet + Axial evaluation cache (unmodified original models) ===", flush=True)
    cached_tn_ax, cache_meta = _prepare_tablenet_and_axial_cache(opt_val_dir, AXIAL_COMPLEX_DIR, providers)

    # Step 2b: LayoutNet
    tn_res = _optimize_tablenet(providers, cached_tn_ax)
    if tn_res.get("status") != STATUS_PASS:
        return tn_res

    # Step 3: Axial Head (deployable TNET/TN16/TNMX on REAL features)
    ax_res = _optimize_axial_head(cached_tn_ax)
    if ax_res.get("status") != STATUS_PASS:
        return ax_res

    # Step 4: Router + Recognizers
    rec_res = _optimize_router_and_recognizers(providers, opt_val_dir, baseline["cpu_standalone_crops"], baseline["cuda_standalone_crops"])

    # Step 5: Pareto Selection & Combined End-to-End Validation (ALL reloaded artifacts simultaneously!)
    print("\n=== Step 5: Combined End-to-End Validation of Selected Profiles (stratified 80 opt_val pages) ===", flush=True)
    e2e_pages, e2e_meta = stratified_sample_pages(opt_val_dir, target_count=80, seed="combined_e2e_opt_val_v2")
    req_e2e = [
        "det_f1", "router_acc_pct", "teds", "struct_teds", "penalized_teds",
        "table_det_f1", "reading_order", "heading_recall_pct", "paragraph_recall_pct",
        "layout_cls_acc_pct", "layout_cls_macro_f1", "pii_recall_pct",
    ]

    # Run original combined CPU + CUDA baseline on those exact 80 stratified pages
    comb_base_cpu = evaluate_end_to_end_pages(opt_val_dir, RAW_MODELS_DIR, providers=["CPUExecutionProvider"], pages_meta=e2e_pages, run_layout=True)
    if not comb_base_cpu.get("evaluation_ok"):
        raise RuntimeError(f"Combined CPU baseline failed: {comb_base_cpu}")
    comb_base_cuda = evaluate_end_to_end_pages(
        opt_val_dir, RAW_MODELS_DIR, providers=providers, pages_meta=e2e_pages, run_layout=True,
        reference_layout_cls_by_page=comb_base_cpu["_layout_cls_cache"],
    )

    aux_paths = [RAW_MODELS_DIR / f for f in AUX_PRIMARY_FILES]
    orig_bundle_files = [
        RAW_MODELS_DIR / "det.onnx",
        RAW_MODELS_DIR / "router.onnx",
        RAW_MODELS_DIR / "rec_latin.onnx",
        RAW_MODELS_DIR / "rec_world.onnx",
        RAW_MODELS_DIR / "tablenet.onnx",
        RAW_MODELS_DIR / "tablenet_axial.bin",
        *aux_paths,
    ]
    orig_storage = _bundle_compression_stats("A_orig_baseline", orig_bundle_files)

    comb_base_cpu_clean = strip_private_caches(comb_base_cpu)
    comb_base_cpu_clean["layout_cls_acc_pct"] = 100.0
    comb_base_cpu_clean["layout_cls_macro_f1"] = 100.0
    comb_base_cpu_clean["layout_cls_is_self_reference"] = True

    profiles_out: dict[str, Any] = {
        "A_orig_baseline": {
            "selections": {
                "det": "A_orig_fp32", "router": "A_orig_fp32",
                "rec_latin": "A_orig_qdq_int8", "rec_world": "A_orig_qdq_int8",
                "tablenet": "A_orig_fp32", "axial": "A_orig_tnet_f32",
            },
            "files": [{"path": str(p), "bytes": p.stat().st_size, "sha256": sha256_file(p)} for p in orig_bundle_files],
            "storage": orig_storage,
            "combined_e2e_cpu": comb_base_cpu_clean,
            "combined_e2e_cuda": strip_private_caches(comb_base_cuda),
            "gate_vs_cuda_base": {"status": STATUS_PASS, "passed": True, "failures": []},
            "gate_vs_cpu_base": check_phase5_gates(comb_base_cpu_clean, strip_private_caches(comb_base_cuda), required_metrics=req_e2e),
            "overall_passed": True,
        }
    }

    profile_names = [
        "tier1_fp16_mixed",
        "storage_optimized",
        "accuracy_first",
        "performance_first",
        "tier3_exploratory_smallest",
    ]
    tested_sigs: dict[tuple[str, str, str], str] = {}

    for pname in profile_names:
        picked = _pick_profile(det_res, tn_res, ax_res, pname)
        sig = (picked["det"]["id"], picked["tablenet"]["id"], picked["axial"]["id"])
        det_p = _resolve_path_for(picked["det"], RAW_MODELS_DIR / "det.onnx")
        tn_p = _resolve_path_for(picked["tablenet"], RAW_MODELS_DIR / "tablenet.onnx")
        ax_p = _resolve_path_for(picked["axial"], RAW_MODELS_DIR / "tablenet_axial.bin")
        ax_head_reloaded, _ = AxialGridHead.from_tnet_bin(ax_p)
        overrides = {"det.onnx": det_p, "tablenet.onnx": tn_p}

        bundle_files = [
            det_p, RAW_MODELS_DIR / "router.onnx",
            RAW_MODELS_DIR / "rec_latin.onnx", RAW_MODELS_DIR / "rec_world.onnx",
            tn_p, ax_p, *aux_paths,
        ]
        storage = _bundle_compression_stats(pname, bundle_files)
        storage["reduction_vs_orig_pct"] = round(100.0 * (1.0 - storage["raw_bytes"] / orig_storage["raw_bytes"]), 2)

        if sig in tested_sigs:
            prev = profiles_out[tested_sigs[sig]]
            ev_out = prev["combined_e2e_eval"]
            gate_cuda = prev["gate_vs_cuda_base"]
            gate_cpu = prev["gate_vs_cpu_base"]
            reused_from = tested_sigs[sig]
        else:
            ev_raw = evaluate_end_to_end_pages(
                opt_val_dir, RAW_MODELS_DIR, providers=providers,
                model_overrides=overrides, axial_head_override=ax_head_reloaded,
                pages_meta=e2e_pages, run_layout=True,
                reference_layout_cls_by_page=comb_base_cpu["_layout_cls_cache"],
            )
            ev_out = strip_private_caches(ev_raw)
            gate_cuda = check_phase5_gates(strip_private_caches(comb_base_cuda), ev_out, required_metrics=req_e2e)
            gate_cpu = check_phase5_gates(comb_base_cpu_clean, ev_out, required_metrics=req_e2e)
            tested_sigs[sig] = pname
            reused_from = None

        profiles_out[pname] = {
            "selections": {
                "det": picked["det"]["id"],
                "router": rec_res["router.onnx"]["selected_id"],
                "rec_latin": rec_res["rec_latin.onnx"]["selected_id"],
                "rec_world": rec_res["rec_world.onnx"]["selected_id"],
                "tablenet": picked["tablenet"]["id"],
                "axial": picked["axial"]["id"],
            },
            "precision_assignments": {
                "det": picked["det"]["precision_mode"],
                "router": "original_fp32",
                "rec_latin": "original_qdq_int8_act_and_weight",
                "rec_world": "original_qdq_int8_act_and_weight",
                "tablenet": picked["tablenet"]["precision_mode"],
                "axial": picked["axial"]["precision_mode"],
            },
            "precision_manifest_refs": {
                "det": det_res["precision_manifests"].get(picked["det"]["id"]),
                "tablenet": tn_res["precision_manifests"].get(picked["tablenet"]["id"]),
                "axial": ax_res["precision_manifest_path"],
            },
            "dependencies": {
                "runtime": "desktop_onnxruntime_plus_pytorch_tnet_axial_only",
                "android_ncnn_validated": False,
                "android_performance_claim": "NOT ESTABLISHED BY DESKTOP ONNX RESULTS",
                "charsets": ["rec_latin.charset.json", "rec_world.charset.json"],
                "metas": ["det.meta.json", "rec_latin.meta.json", "rec_world.meta.json"],
                "axial_requires_matching_tablenet_x_dim": 256,
            },
            "files": [{"path": str(p), "bytes": p.stat().st_size, "sha256": sha256_file(p)} for p in bundle_files],
            "storage": storage,
            "combined_e2e_eval": ev_out,
            "gate_vs_cuda_base": gate_cuda,
            "gate_vs_cpu_base": gate_cpu,
            "reused_eval_from": reused_from,
            "overall_passed": bool(ev_out.get("evaluation_ok") and gate_cuda["passed"]),
        }
        print(
            f"  [PROFILE {pname:26s}] {storage['raw_mb_decimal']:6.3f} MB ({storage['reduction_vs_orig_pct']:+.2f}%) | "
            f"zip={storage['zip_mb_decimal']:.2f}MB | detF1={ev_out['det_f1']} | penTEDS={ev_out['penalized_teds']} | "
            f"cls={ev_out['layout_cls_acc_pct']} | RO={ev_out['reading_order']} | PII={ev_out['pii_recall_pct']} | "
            f"GATE={gate_cuda['status']}",
            flush=True,
        )

    # Full bundle Pareto frontier over passing profiles
    passing_profiles = [
        {
            "id": k,
            "bytes": v["storage"]["raw_bytes"],
            "median_ms": (v.get("combined_e2e_eval") or v.get("combined_e2e_cuda") or {}).get("latency", {}).get("median_ms"),
            "penalized_teds": (v.get("combined_e2e_eval") or v.get("combined_e2e_cuda") or {}).get("penalized_teds"),
            "det_f1": (v.get("combined_e2e_eval") or v.get("combined_e2e_cuda") or {}).get("det_f1"),
        }
        for k, v in profiles_out.items()
        if v["overall_passed"]
    ]
    bundle_frontier = _pareto_frontier(passing_profiles, minimize_keys=["bytes", "median_ms"], maximize_keys=["penalized_teds", "det_f1"])

    full_report = {
        "schema_version": "phase4_v2_corrective_audit",
        "acceptance_gates": ACCEPTANCE_GATES,
        "test_final_touched": False,
        "android_ncnn_validated": False,
        "environment": {
            "providers": providers,
            "torch": torch.__version__,
            "cuda_device": torch.cuda.get_device_name(0) if torch.cuda.is_available() else None,
            "onnx": onnx.__version__,
            "onnxruntime": ort.__version__,
        },
        "baseline_cpu_vs_cuda": baseline,
        "layout_axial_cache_meta": cache_meta,
        "combined_e2e_sample_meta": e2e_meta,
        "det": det_res,
        "tablenet": tn_res,
        "tablenet_axial": ax_res,
        "router_and_recognizers": rec_res,
        "bundle_profiles": profiles_out,
        "bundle_pareto_frontier_ids": bundle_frontier,
    }

    report_path = EVAL_DIR / "phase4_v2_optimization_report.json"
    report_path.write_text(json.dumps(full_report, indent=2), encoding="utf-8")

    # Separate clean locked candidate manifests file ready for Phase 5 untouched test_final!
    manifests_out = {
        "schema_version": "phase4_v2_locked_manifests",
        "locked_from_split": "opt_val + opt_val_axial_complex",
        "test_final_excluded_from_selection": True,
        "android_ncnn_status": "NOT VALIDATED BY DESKTOP ONNX",
        "bundle_pareto_frontier_ids": bundle_frontier,
        "profiles": {
            k: {
                "selections": v["selections"],
                "precision_assignments": v.get("precision_assignments", {}),
                "precision_manifest_refs": v.get("precision_manifest_refs", {}),
                "dependencies": v.get("dependencies", {}),
                "files": v["files"],
                "storage": v["storage"],
                "overall_passed_on_opt_val": v["overall_passed"],
            }
            for k, v in profiles_out.items()
        },
    }
    manifests_path = EVAL_DIR / "phase4_candidate_manifests.json"
    manifests_path.write_text(json.dumps(manifests_out, indent=2), encoding="utf-8")
    print(f"\nWrote Phase 4 v2 report -> {report_path}\nWrote Locked Candidate Manifests -> {manifests_path}", flush=True)
    return full_report


def main() -> int:
    parser = argparse.ArgumentParser(description="Run corrected Phase 4 OCRia-nano precision optimization pipeline.")
    parser.add_argument("--cpu", action="store_true")
    args = parser.parse_args()
    res = run_corrected_phase4(use_cuda=not args.cpu)
    return 0 if res.get("status") != STATUS_BLOCKED_BASELINE else 2


if __name__ == "__main__":
    raise SystemExit(main())
