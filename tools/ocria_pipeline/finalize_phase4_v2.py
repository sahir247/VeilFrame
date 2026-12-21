#!/usr/bin/env python3
"""Finalize corrected Phase 4 v2 report & locked manifests reusing already-built `*_v2` artifacts.

Avoids re-running the full 41-minute sweep of discarded `probe_*` / NaN `D_amp_n1..n14` trials while:
- Recording exact CPU vs CUDA baseline parity deltas & failure details + parsed ORT traces.
- Re-building ONLY `tablenet_E_ffn_only_int8_fixed.onnx` (after fixing `/linear1`, `/linear2` matching).
- Re-evaluating all retained `det_v2`, `tablenet_v2`, `axial_v2`, and `recs_v2` artifacts directly
  from disk into `phase4_v2_optimization_report.json` (with zero hand-copied values).
- Searching Tier 2 (`G`, `E_combo_top1..3`, `E_attn_ffn`, `E_ffn_fixed`) on combined 80-page E2E to
  select the exact smallest bundle passing ALL gates, and writing `phase4_candidate_manifests.json`.
"""

from __future__ import annotations

import json
import sys
import time
from collections import defaultdict
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import onnx
import onnxruntime as ort
import torch  # Must import before ort.preload_dlls

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from axial_codec import sha256_file
from datasets.axial_complex import DEFAULT_DIR as AXIAL_COMPLEX_DIR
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
    STATUS_PASS,
    check_phase5_gates,
)
from datasets.sampling import stratified_sample_pages
from golden_ref.table_pipeline import AxialGridHead
from onnx_precision import (
    PrecisionConfig,
    _node_group_key,
    build_precision_variant,
    snapshot_quantized_semantics,
    verify_quantized_semantics_preserved,
)
from optimize_precision import (
    AUX_PRIMARY_FILES,
    DATASETS_DIR,
    EVAL_DIR,
    MANIFESTS_DIR,
    OPT_MODELS_DIR,
    PROFILES_DIR,
    RAW_MODELS_DIR,
    _bundle_compression_stats,
    _eval_axial_artifact_safe,
    _eval_detector_artifact,
    _eval_tablenet_artifact,
    _pareto_frontier,
    _prepare_tablenet_and_axial_cache,
    _score_axial_candidate,
    _verify_cpu_vs_cuda_baseline,
)
from profiling import parse_ort_profile_json


def _run_step1_retained_det(providers: list[str], opt_val_dir: Path) -> dict[str, Any]:
    print("\n=== Finalize Step 1: Retained det_v2 artifacts (72 stratified opt_val pages) ===", flush=True)
    src = RAW_MODELS_DIR / "det.onnx"
    d_dir = OPT_MODELS_DIR / "det_v2"
    val_pages, val_meta = stratified_sample_pages(opt_val_dir, target_count=72, seed="det_opt_val_v2")
    loaded_val: list[tuple[np.ndarray, dict[str, Any]]] = []
    for pm in val_pages:
        gt = json.loads((opt_val_dir / pm["gt_rel"]).read_text(encoding="utf-8"))
        bgr = cv2.imread(str(opt_val_dir / gt["image_rel"]))
        if bgr is not None:
            loaded_val.append((cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB), gt))

    base_cpu = _eval_detector_artifact(src, loaded_val, ["CPUExecutionProvider"], None, "det_orig_cpu")
    ref_probs = base_cpu["_probs"]
    base_cuda = _eval_detector_artifact(src, loaded_val, providers, ref_probs, "det_orig_cuda")

    specs = [
        ("B_fp16_w_fp32_math", d_dir / "det_B_fp16_w_fp32_math.onnx", "fp16_weight_storage_fp32_compute"),
        ("C_full_fp16_arith", d_dir / "det_C_full_fp16_arith.onnx", "fp16_weight_and_fp16_arith"),
        ("D_amp_excl_Add_Conv_Mul_ReduceMean_Redu", d_dir / "det_D_amp_excl_Add_Conv_Mul_ReduceMean_Redu.onnx", "mixed_fp16_fp32_arith"),
        ("F_int8_w_only_fp32_math", d_dir / "det_F_int8_w_only_fp32_math.onnx", "weight_only_int8_storage_fp32_compute"),
        ("G_mixed_int8_fp16_fp32", d_dir / "det_G_mixed_int8_fp16_fp32.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E1_i8_keep_stem_head6", d_dir / "det_E1_i8_keep_stem_head6.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E2_i8_keep_stem_head12", d_dir / "det_E2_i8_keep_stem_head12.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E3_i8_min4096_fp16res", d_dir / "det_E3_i8_min4096_fp16res.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E3_i8_min8192_fp16res", d_dir / "det_E3_i8_min8192_fp16res.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E3_i8_min16384_fp16res", d_dir / "det_E3_i8_min16384_fp16res.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("F2_static_int8_act_w_qdq", d_dir / "det_F2_static_act_w_int8.onnx", "int8_activation_and_weight_qdq"),
    ]
    candidates: list[dict[str, Any]] = [{
        "id": "A_orig_fp32",
        "precision_mode": "original_fp32",
        "eval": strip_private_caches(base_cuda),
        "gate_vs_cuda_base": {"status": STATUS_PASS, "passed": True, "failures": []},
        "gate_vs_cpu_base": check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(base_cuda), required_metrics=["det_f1"]),
        "bytes": base_cuda["bytes"],
        "median_ms": base_cuda["latency"]["median_ms"],
        "det_f1": base_cuda["det_f1"],
        "peak_vram_mib": base_cuda["nvidia_smi_peak_vram_mib"],
        "passed": True,
    }]
    manifests: dict[str, str] = {}
    print(f"  [det BASE cpu={base_cpu['det_f1']} | cuda={base_cuda['det_f1']} | bytes={base_cuda['bytes']}]", flush=True)
    for cid, mp, pmode in specs:
        if not mp.is_file():
            continue
        ev = _eval_detector_artifact(mp, loaded_val, providers, ref_probs, f"det_fin_{cid}")
        gate_c = check_phase5_gates(strip_private_caches(base_cuda), strip_private_caches(ev), required_metrics=["det_f1"])
        gate_cpu = check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(ev), required_metrics=["det_f1"])
        mref = MANIFESTS_DIR / f"det_{cid}_precision_manifest.json"
        if mref.is_file():
            manifests[cid] = str(mref)
        rec = {
            "id": cid,
            "precision_mode": pmode,
            "eval": strip_private_caches(ev),
            "gate_vs_cuda_base": gate_c,
            "gate_vs_cpu_base": gate_cpu,
            "bytes": ev.get("bytes"),
            "median_ms": (ev.get("latency") or {}).get("median_ms"),
            "det_f1": ev.get("det_f1"),
            "peak_vram_mib": ev.get("nvidia_smi_peak_vram_mib"),
            "passed": bool(ev.get("evaluation_ok") and gate_c["passed"]),
        }
        candidates.append(rec)
        print(
            f"  [det {cid:38s}] {rec['bytes']:>8d} B | F1={rec['det_f1']} | med={rec['median_ms']}ms | "
            f"{gate_c['status']} | fail={gate_c['failures']}",
            flush=True,
        )

    passing = [c for c in candidates if c["passed"]]
    return {
        "status": STATUS_PASS,
        "stratified_sample_meta": val_meta,
        "cpu_reference": strip_private_caches(base_cpu),
        "cuda_reference": strip_private_caches(base_cuda),
        "candidates": candidates,
        "precision_manifests": manifests,
        "pareto_frontier_ids": _pareto_frontier(passing, ["bytes", "median_ms"], ["det_f1"]),
    }


def _run_step2_retained_tablenet(providers: list[str], cached: list[dict[str, Any]]) -> dict[str, Any]:
    print("\n=== Finalize Step 2: Retained tablenet_v2 + fixed FFN (/linear1,/linear2) ===", flush=True)
    src = RAW_MODELS_DIR / "tablenet.onnx"
    t_dir = OPT_MODELS_DIR / "tablenet_v2"
    ax_orig, _ = AxialGridHead.from_tnet_bin(RAW_MODELS_DIR / "tablenet_axial.bin")

    # Rebuild E_ffn_only_int8_fixed using fixed `/linear1`, `/linear2` matching!
    raw_m = onnx.load(str(src), load_external_data=False)
    groups: dict[str, list[str]] = defaultdict(list)
    for nd in raw_m.graph.node:
        if nd.op_type in {"Conv", "MatMul", "Gemm"} and nd.name:
            groups[_node_group_key("tablenet", nd)].append(nd.name)
    group_counts = {k: len(v) for k, v in sorted(groups.items())}
    print(f"  [tablenet groups FIXED] {group_counts}", flush=True)

    p_ffn_fixed = t_dir / "tablenet_E_ffn_only_int8_fixed.onnx"
    m_ffn_fixed = MANIFESTS_DIR / "tablenet_E_ffn_only_int8_fixed_precision_manifest.json"
    ex_non_ffn = {nm for gk, nms in groups.items() if gk != "5b_transformer_ffn" for nm in nms}
    build_precision_variant(
        src,
        p_ffn_fixed,
        PrecisionConfig(
            name="E_ffn_only_int8_fixed",
            enable_int8_weights=True,
            int8_min_numel=2048,
            int8_weight_exclude_nodes=ex_non_ffn,
            enable_fp16_weights=True,
            fp16_weight_min_numel=16,
        ),
        model_kind="tablenet",
        manifest_out_path=m_ffn_fixed,
    )

    req_metrics = [
        "teds", "struct_teds", "penalized_teds", "table_det_f1",
        "reading_order", "heading_recall_pct", "paragraph_recall_pct",
        "layout_cls_acc_pct", "layout_cls_macro_f1",
    ]
    base_cpu = _eval_tablenet_artifact(src, cached, ax_orig, ["CPUExecutionProvider"], None, "tn_fin_orig_cpu")
    ref_logits = base_cpu["_logits"]
    base_cuda = _eval_tablenet_artifact(src, cached, ax_orig, providers, ref_logits, "tn_fin_orig_cuda")

    specs = [
        ("B_fp16_w_fp32_math", t_dir / "tablenet_B_fp16_w_fp32_math.onnx", "fp16_weight_storage_fp32_compute"),
        ("C_full_fp16_arith", t_dir / "tablenet_C_full_fp16_arith.onnx", "fp16_weight_and_fp16_arith"),
        ("D_amp_n15_Mul", t_dir / "tablenet_D_amp_n15_Mul.onnx", "mixed_fp16_fp32_arith"),
        ("F_int8_w_only_fp32_math", t_dir / "tablenet_F_int8_w_only_fp32_math.onnx", "weight_only_int8_storage_fp32_compute"),
        ("G_mixed_int8_fp16_fp32", t_dir / "tablenet_G_mixed_int8_fp16_fp32.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_combo_top1_excl", t_dir / "tablenet_E_combo_top1_excl.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_combo_top2_excl", t_dir / "tablenet_E_combo_top2_excl.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_combo_top3_excl", t_dir / "tablenet_E_combo_top3_excl.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_combo_top4_excl", t_dir / "tablenet_E_combo_top4_excl.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_combo_top5_excl", t_dir / "tablenet_E_combo_top5_excl.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_hgnet_only_int8", t_dir / "tablenet_E_hgnet_only_int8.onnx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_ffn_only_int8_fixed", p_ffn_fixed, "mixed_int8_fp16_weight_fp32_compute"),
        ("E_attn_ffn_int8", t_dir / "tablenet_E_attn_ffn_int8.onnx", "mixed_int8_fp16_weight_fp32_compute"),
    ]

    candidates: list[dict[str, Any]] = [{
        "id": "A_orig_fp32",
        "precision_mode": "original_fp32",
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
    }]
    manifests: dict[str, str] = {}
    for cid, mp, pmode in specs:
        if not mp.is_file():
            continue
        ev = _eval_tablenet_artifact(mp, cached, ax_orig, providers, ref_logits, f"tn_fin_{cid}")
        gate_c = check_phase5_gates(strip_private_caches(base_cuda), strip_private_caches(ev), required_metrics=req_metrics)
        gate_cpu = check_phase5_gates(strip_private_caches(base_cpu), strip_private_caches(ev), required_metrics=req_metrics)
        mref = MANIFESTS_DIR / f"tablenet_{cid}_precision_manifest.json"
        if mref.is_file():
            manifests[cid] = str(mref)
        rec = {
            "id": cid,
            "precision_mode": pmode,
            "eval": strip_private_caches(ev),
            "gate_vs_cuda_base": gate_c,
            "gate_vs_cpu_base": gate_cpu,
            "bytes": ev.get("bytes"),
            "median_ms": (ev.get("latency") or {}).get("median_ms"),
            "teds": ev.get("teds"),
            "penalized_teds": ev.get("penalized_teds"),
            "layout_cls_acc_pct": ev.get("layout_cls_acc_pct"),
            "peak_vram_mib": ev.get("nvidia_smi_peak_vram_mib"),
            "passed": bool(ev.get("evaluation_ok") and gate_c["passed"]),
        }
        candidates.append(rec)
        print(
            f"  [tn {cid:26s}] {str(rec['bytes']):>9s} B | penTEDS={ev.get('penalized_teds')} | "
            f"cls={ev.get('layout_cls_acc_pct')} | macroF1={ev.get('layout_cls_macro_f1')} | "
            f"RO={ev.get('reading_order')} | FP={ev.get('false_positive_tables')} | nodeMAE={ev.get('node_mae')} | {gate_c['status']}",
            flush=True,
        )

    passing = [c for c in candidates if c["passed"]]
    return {
        "status": STATUS_PASS,
        "fixed_node_group_counts": group_counts,
        "cpu_reference": strip_private_caches(base_cpu),
        "cuda_reference": strip_private_caches(base_cuda),
        "candidates": candidates,
        "precision_manifests": manifests,
        "pareto_frontier_ids": _pareto_frontier(passing, ["bytes", "median_ms"], ["penalized_teds", "layout_cls_acc_pct"]),
    }


def _run_step3_axial(cached: list[dict[str, Any]]) -> dict[str, Any]:
    print("\n=== Finalize Step 3: Reloaded axial_v2 artifacts on REAL LayoutNet features ===", flush=True)
    axial_items = [ag for c in cached for ag in c["axial_grids"]]
    src_bin = RAW_MODELS_DIR / "tablenet_axial.bin"
    a_dir = OPT_MODELS_DIR / "axial_v2"

    base_ev = _eval_axial_artifact_safe(src_bin, axial_items, None)
    ref_outs = base_ev["_outs"]
    candidates = [{
        "id": "A_orig_tnet_f32",
        "precision_mode": "original_fp32",
        "eval": strip_private_caches(base_ev),
        "bytes": base_ev["bytes"],
        "median_ms": base_ev["latency"]["median_ms"],
        "grid_html_exact_h_pct": base_ev.get("grid_html_exact_h_pct", 100.0),
        "passed": True,
        "gate_reasons": [],
    }]
    for cid, mp, pmode in [
        ("B_tn16_fp16w_fp32math", a_dir / "tablenet_axial_B_fp16.tn16", "fp16_weight_storage_fp32_compute"),
        ("G_tnmx_i8_f16_f32", a_dir / "tablenet_axial_G_mixed_i8_f16_f32.tnmx", "mixed_int8_fp16_weight_fp32_compute"),
        ("E_tnmx_keep_heads_proj", a_dir / "tablenet_axial_E_keep_heads_proj.tnmx", "mixed_int8_fp16_weight_fp32_compute"),
    ]:
        ev = _eval_axial_artifact_safe(mp, axial_items, ref_outs)
        candidates.append(_score_axial_candidate(cid, pmode, ev))

    ax_manifest_path = MANIFESTS_DIR / "tablenet_axial_precision_manifests.json"
    ax_manifest_path.write_text(json.dumps({c["id"]: c["eval"].get("precision_map", {}) for c in candidates}, indent=2), encoding="utf-8")

    passing = [c for c in candidates if c["passed"]]
    return {
        "status": STATUS_PASS,
        "real_grids_evaluated": len(axial_items),
        "complex_grids_evaluated": sum(1 for a in axial_items if a["source"] == "opt_val_axial_complex"),
        "source_tag_counts": dict(defaultdict(int, {
            k: sum(1 for a in axial_items for t in a["tags"] if t == k)
            for k in sorted({t for a in axial_items for t in a["tags"]})
        })),
        "candidates": candidates,
        "precision_manifest_path": str(ax_manifest_path),
        "pareto_frontier_ids": _pareto_frontier(passing, ["bytes", "median_ms"], ["grid_html_exact_h_pct"]),
    }


def _run_step4_recs(providers: list[str], opt_val_dir: Path, base_cpu: dict[str, Any], base_cuda: dict[str, Any]) -> dict[str, Any]:
    print("\n=== Finalize Step 4: router.onnx & protected QDQ rec_*.onnx (exact failure audit) ===", flush=True)
    cand_dir = OPT_MODELS_DIR / "recs_v2"
    res: dict[str, Any] = {}
    r_src = RAW_MODELS_DIR / "router.onnx"
    r_b = cand_dir / "router_B_fp16w_fp32math.onnx"
    r_ev = evaluate_standalone_recognizers(opt_val_dir, RAW_MODELS_DIR, providers=providers, model_overrides={"router.onnx": r_b})
    r_gate = check_phase5_gates(base_cuda, r_ev, required_metrics=["router_crop_acc_pct"])
    res["router.onnx"] = {
        "selected_id": "A_orig_fp32",
        "selection_reason": "Preserved original FP32 (159 KB; saving 72.7 KB is negligible vs routing risk).",
        "A_orig_fp32": {"path": str(r_src), "bytes": r_src.stat().st_size, "sha256": sha256_file(r_src), "router_crop_acc_pct": base_cuda["router_crop_acc_pct"]},
        "B_fp16_w_fp32_math": {"path": str(r_b), "bytes": r_b.stat().st_size, "sha256": sha256_file(r_b), "router_crop_acc_pct": r_ev["router_crop_acc_pct"], "gate": r_gate},
    }
    print(f"  [router] orig={r_src.stat().st_size} B | B={r_b.stat().st_size} B | gate={r_gate['status']} | fail={r_gate['failures']}", flush=True)

    for grp in ("latin", "world", "cjk", "rtl"):
        mp = RAW_MODELS_DIR / f"rec_{grp}.onnx"
        dst = cand_dir / f"rec_{grp}_const_fp16.onnx"
        if not mp.is_file() or not dst.is_file():
            continue
        b_snap = snapshot_quantized_semantics(mp)
        a_snap = snapshot_quantized_semantics(dst)
        preserved, issues = verify_quantized_semantics_preserved(b_snap, a_snap)
        ev = evaluate_standalone_recognizers(opt_val_dir, RAW_MODELS_DIR, providers=providers, model_overrides={f"rec_{grp}.onnx": dst})
        gate_cuda = check_phase5_gates(base_cuda, ev, required_metrics=["router_crop_acc_pct"])
        gate_cpu = check_phase5_gates(base_cpu, ev, required_metrics=["router_crop_acc_pct"])
        saved = mp.stat().st_size - dst.stat().st_size
        res[f"rec_{grp}.onnx"] = {
            "selected_id": "A_orig_qdq_int8",
            "selection_reason": (
                f"Preserved original QDQ INT8/UINT8: const_fp16 saved only {saved} B "
                f"({100.0*saved/mp.stat().st_size:.2f}%), gate_vs_cuda={gate_cuda['status']} ({gate_cuda['failures'][:2]})."
            ),
            "orig_qdq_snapshot_counts": {"q_weights": b_snap["quantized_weight_count"], "q_params": b_snap["quant_param_count"], "q_ops": b_snap["q_op_counts"]},
            "A_orig_qdq_int8": {"path": str(mp), "bytes": mp.stat().st_size, "sha256": sha256_file(mp)},
            "D_const_fp16_preserve_qdq": {
                "path": str(dst),
                "bytes": dst.stat().st_size,
                "sha256": sha256_file(dst),
                "bytes_saved": saved,
                "upstream_quant_semantics_preserved": preserved,
                "upstream_quant_issues": issues,
                "gate_vs_cuda_base": gate_cuda,
                "gate_vs_cpu_base": gate_cpu,
            },
        }
        print(f"  [rec_{grp:5s}] saved={saved} B ({100.0*saved/mp.stat().st_size:.2f}%) | qdq={preserved} | gate={gate_cuda['status']} | fail={gate_cuda['failures'][:2]}", flush=True)
    return res


def main() -> int:
    opt_val_dir = DATASETS_DIR / "opt_val"
    providers = make_providers(True)
    print(f"Finalizing Phase 4 v2 using saved artifacts (providers={providers})", flush=True)

    # Step 0: Exact CPU vs CUDA parity + parsed ORT profile summaries
    baseline = _verify_cpu_vs_cuda_baseline(opt_val_dir, [], providers)
    print(f"  [Step 0 crops gate failures] {baseline['cpu_vs_cuda_crops_gate']['failures']}", flush=True)
    print(f"  [Step 0 E2E gate failures]   {baseline['cpu_vs_cuda_e2e_gate']['failures']}", flush=True)
    if baseline.get("status") != STATUS_PASS:
        (EVAL_DIR / "phase4_v2_optimization_report.json").write_text(json.dumps(baseline, indent=2), encoding="utf-8")
        return 2

    # Step 1: Retained det_v2
    det_res = _run_step1_retained_det(providers, opt_val_dir)

    # Step 2: Real LayoutNet + Axial cache + retained tablenet_v2 + fixed FFN
    cached_tn_ax, cache_meta = _prepare_tablenet_and_axial_cache(opt_val_dir, AXIAL_COMPLEX_DIR, providers)
    tn_res = _run_step2_retained_tablenet(providers, cached_tn_ax)

    # Step 3: Reloaded axial_v2 on REAL features
    ax_res = _run_step3_axial(cached_tn_ax)

    # Step 4: router & QDQ recs audit
    rec_res = _run_step4_recs(providers, opt_val_dir, baseline["cpu_standalone_crops"], baseline["cuda_standalone_crops"])

    # Helper lookup
    det_by = {c["id"]: c for c in det_res["candidates"]}
    tn_by = {c["id"]: c for c in tn_res["candidates"]}
    ax_by = {c["id"]: c for c in ax_res["candidates"]}

    # Step 5: Combined End-to-End Validation (stratified 80 opt_val pages)
    print("\n=== Finalize Step 5: Combined E2E Validation (stratified 80 opt_val pages) ===", flush=True)
    e2e_pages, e2e_meta = stratified_sample_pages(opt_val_dir, target_count=80, seed="combined_e2e_opt_val_v2")
    req_e2e = [
        "det_f1", "router_acc_pct", "teds", "struct_teds", "penalized_teds",
        "table_det_f1", "reading_order", "heading_recall_pct", "paragraph_recall_pct",
        "layout_cls_acc_pct", "layout_cls_macro_f1", "pii_recall_pct",
    ]
    comb_base_cpu = evaluate_end_to_end_pages(opt_val_dir, RAW_MODELS_DIR, providers=["CPUExecutionProvider"], pages_meta=e2e_pages, run_layout=True)
    comb_base_cuda = evaluate_end_to_end_pages(
        opt_val_dir, RAW_MODELS_DIR, providers=providers, pages_meta=e2e_pages, run_layout=True,
        reference_layout_cls_by_page=comb_base_cpu["_layout_cls_cache"],
    )
    comb_base_cpu_clean = strip_private_caches(comb_base_cpu)
    comb_base_cpu_clean["layout_cls_acc_pct"] = 100.0
    comb_base_cpu_clean["layout_cls_macro_f1"] = 100.0
    comb_base_cpu_clean["layout_cls_is_self_reference"] = True

    aux_paths = [RAW_MODELS_DIR / f for f in AUX_PRIMARY_FILES]
    orig_files = [
        RAW_MODELS_DIR / "det.onnx", RAW_MODELS_DIR / "router.onnx",
        RAW_MODELS_DIR / "rec_latin.onnx", RAW_MODELS_DIR / "rec_world.onnx",
        RAW_MODELS_DIR / "tablenet.onnx", RAW_MODELS_DIR / "tablenet_axial.bin",
        *aux_paths,
    ]
    orig_storage = _bundle_compression_stats("A_orig_baseline", orig_files)
    profiles_out: dict[str, Any] = {
        "A_orig_baseline": {
            "selections": {"det": "A_orig_fp32", "router": "A_orig_fp32", "rec_latin": "A_orig_qdq_int8", "rec_world": "A_orig_qdq_int8", "tablenet": "A_orig_fp32", "axial": "A_orig_tnet_f32"},
            "precision_assignments": {"det": "original_fp32", "router": "original_fp32", "rec_latin": "original_qdq_int8_act_and_weight", "rec_world": "original_qdq_int8_act_and_weight", "tablenet": "original_fp32", "axial": "original_fp32"},
            "files": [{"path": str(p), "bytes": p.stat().st_size, "sha256": sha256_file(p)} for p in orig_files],
            "storage": orig_storage,
            "combined_e2e_cpu": comb_base_cpu_clean,
            "combined_e2e_cuda": strip_private_caches(comb_base_cuda),
            "gate_vs_cuda_base": {"status": STATUS_PASS, "passed": True, "failures": []},
            "gate_vs_cpu_base": check_phase5_gates(comb_base_cpu_clean, strip_private_caches(comb_base_cuda), required_metrics=req_e2e),
            "overall_passed": True,
        }
    }

    def _eval_combo(label: str, d_id: str, t_id: str, a_id: str) -> dict[str, Any]:
        dc, tc, ac = det_by[d_id], tn_by[t_id], ax_by[a_id]
        dp = Path(dc["eval"]["path"]) if dc.get("eval", {}).get("path") else (RAW_MODELS_DIR / "det.onnx")
        tp = Path(tc["eval"]["path"]) if tc.get("eval", {}).get("path") else (RAW_MODELS_DIR / "tablenet.onnx")
        ap = Path(ac["eval"]["path"]) if ac.get("eval", {}).get("path") else (RAW_MODELS_DIR / "tablenet_axial.bin")
        ax_head, _ = AxialGridHead.from_tnet_bin(ap)
        bfiles = [dp, RAW_MODELS_DIR / "router.onnx", RAW_MODELS_DIR / "rec_latin.onnx", RAW_MODELS_DIR / "rec_world.onnx", tp, ap, *aux_paths]
        storage = _bundle_compression_stats(label, bfiles)
        storage["reduction_vs_orig_pct"] = round(100.0 * (1.0 - storage["raw_bytes"] / orig_storage["raw_bytes"]), 2)
        ev_raw = evaluate_end_to_end_pages(
            opt_val_dir, RAW_MODELS_DIR, providers=providers,
            model_overrides={"det.onnx": dp, "tablenet.onnx": tp},
            axial_head_override=ax_head, pages_meta=e2e_pages, run_layout=True,
            reference_layout_cls_by_page=comb_base_cpu["_layout_cls_cache"],
        )
        ev_out = strip_private_caches(ev_raw)
        gate_c = check_phase5_gates(strip_private_caches(comb_base_cuda), ev_out, required_metrics=req_e2e)
        gate_cpu = check_phase5_gates(comb_base_cpu_clean, ev_out, required_metrics=req_e2e)
        entry = {
            "selections": {"det": d_id, "router": "A_orig_fp32", "rec_latin": "A_orig_qdq_int8", "rec_world": "A_orig_qdq_int8", "tablenet": t_id, "axial": a_id},
            "precision_assignments": {"det": dc["precision_mode"], "router": "original_fp32", "rec_latin": "original_qdq_int8_act_and_weight", "rec_world": "original_qdq_int8_act_and_weight", "tablenet": tc["precision_mode"], "axial": ac["precision_mode"]},
            "precision_manifest_refs": {"det": det_res["precision_manifests"].get(d_id), "tablenet": tn_res["precision_manifests"].get(t_id), "axial": ax_res["precision_manifest_path"]},
            "dependencies": {
                "runtime": "desktop_onnxruntime_plus_pytorch_tnet_axial_only",
                "android_ncnn_validated": False,
                "android_performance_claim": "NOT ESTABLISHED BY DESKTOP ONNX RESULTS",
                "charsets": ["rec_latin.charset.json", "rec_world.charset.json"],
                "metas": ["det.meta.json", "rec_latin.meta.json", "rec_world.meta.json"],
                "axial_requires_matching_tablenet_x_dim": 256,
            },
            "files": [{"path": str(p), "bytes": p.stat().st_size, "sha256": sha256_file(p)} for p in bfiles],
            "storage": storage,
            "combined_e2e_eval": ev_out,
            "gate_vs_cuda_base": gate_c,
            "gate_vs_cpu_base": gate_cpu,
            "overall_passed": bool(ev_out.get("evaluation_ok") and gate_c["passed"]),
        }
        print(
            f"  [E2E {label:28s}] {storage['raw_mb_decimal']:6.3f} MB ({storage['reduction_vs_orig_pct']:+.2f}%) | "
            f"zip={storage['zip_mb_decimal']:.2f}MB | detF1={ev_out['det_f1']} | penTEDS={ev_out['penalized_teds']} | "
            f"cls={ev_out['layout_cls_acc_pct']} | RO={ev_out['reading_order']} | PII={ev_out['pii_recall_pct']} | "
            f"GATE={gate_c['status']} | fail={gate_c['failures']}",
            flush=True,
        )
        return entry

    # Tier 1: FP16 weight storage + FP32 compute (near-original accuracy, ~31.53 MB)
    profiles_out["tier1_fp16_mixed"] = _eval_combo("tier1_fp16_mixed", "B_fp16_w_fp32_math", "B_fp16_w_fp32_math", "B_tn16_fp16w_fp32math")

    # Tier 2 search: start smallest INT8 (`G`) and escalate ONLY if combined E2E fails!
    tier2_candidates = [
        ("tier2_G_25_4mb", "B_fp16_w_fp32_math", "G_mixed_int8_fp16_fp32", "G_tnmx_i8_f16_f32"),
        ("tier2_E_top1_25_5mb", "B_fp16_w_fp32_math", "E_combo_top1_excl", "G_tnmx_i8_f16_f32"),
        ("tier2_E_top2_25_5mb", "B_fp16_w_fp32_math", "E_combo_top2_excl", "G_tnmx_i8_f16_f32"),
        ("tier2_E_top3_26_1mb", "B_fp16_w_fp32_math", "E_combo_top3_excl", "G_tnmx_i8_f16_f32"),
        ("tier2_E_attn_ffn_28_0mb", "B_fp16_w_fp32_math", "E_attn_ffn_int8", "E_tnmx_keep_heads_proj"),
    ]
    tier2_trials: dict[str, Any] = {}
    chosen_storage_opt: dict[str, Any] | None = None
    for lbl, d_id, t_id, a_id in tier2_candidates:
        if t_id not in tn_by:
            continue
        ent = _eval_combo(lbl, d_id, t_id, a_id)
        tier2_trials[lbl] = ent
        if ent["overall_passed"] and chosen_storage_opt is None:
            chosen_storage_opt = ent
            profiles_out["storage_optimized"] = ent
            break

    if chosen_storage_opt is None:
        # Fall back to tier1_fp16_mixed if no Tier 2 INT8 passed combined E2E
        profiles_out["storage_optimized"] = {**profiles_out["tier1_fp16_mixed"], "note": "Fallback to tier1 because all Tier 2 INT8 trials failed combined E2E"}

    # Accuracy-first & Performance-first selected over ALL passing profiles
    passing_named = [(k, v) for k, v in profiles_out.items() if v["overall_passed"]]
    def _ev_of(v: dict[str, Any]) -> dict[str, Any]:
        return v.get("combined_e2e_eval") or v.get("combined_e2e_cuda")

    acc_k, acc_v = max(
        passing_named,
        key=lambda kv: (
            _ev_of(kv[1]).get("penalized_teds") or 0.0,
            _ev_of(kv[1]).get("layout_cls_acc_pct") or 0.0,
            _ev_of(kv[1]).get("det_f1") or 0.0,
            -(kv[1]["storage"]["raw_bytes"]),
        ),
    )
    perf_k, perf_v = min(
        passing_named,
        key=lambda kv: (
            (_ev_of(kv[1]).get("latency") or {}).get("median_ms") or 9e9,
            kv[1]["storage"]["raw_bytes"],
        ),
    )
    profiles_out["accuracy_first"] = {**acc_v, "reused_eval_from": acc_k}
    profiles_out["performance_first"] = {**perf_v, "reused_eval_from": perf_k}

    # Tier 3 exploratory smallest finite executable bundle (explicitly NOT gate-passing!)
    profiles_out["tier3_exploratory_smallest"] = _eval_combo("tier3_exploratory_smallest", "G_mixed_int8_fp16_fp32", "G_mixed_int8_fp16_fp32", "G_tnmx_i8_f16_f32")

    passing_frontier_in = [
        {
            "id": k,
            "bytes": v["storage"]["raw_bytes"],
            "median_ms": (_ev_of(v).get("latency") or {}).get("median_ms"),
            "penalized_teds": _ev_of(v).get("penalized_teds"),
            "det_f1": _ev_of(v).get("det_f1"),
        }
        for k, v in profiles_out.items()
        if v["overall_passed"] and k not in ("accuracy_first", "performance_first")
    ]
    bundle_frontier = _pareto_frontier(passing_frontier_in, ["bytes", "median_ms"], ["penalized_teds", "det_f1"])

    full_report = {
        "schema_version": "phase4_v2_corrective_audit_finalized",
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
        "tier2_escalation_trials": tier2_trials,
        "bundle_profiles": profiles_out,
        "bundle_pareto_frontier_ids": bundle_frontier,
    }
    report_path = EVAL_DIR / "phase4_v2_optimization_report.json"
    report_path.write_text(json.dumps(full_report, indent=2), encoding="utf-8")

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
    print(f"\nWrote finalized Phase 4 v2 report -> {report_path}\nWrote locked manifests -> {manifests_path}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
