#!/usr/bin/env python3
"""Stage 1: Build deployable ~28.97 MB candidate, run controlled detector-only PII attribution,
and validate independently on `val_v2/` + blind untouched `test_final_v2/` with per-instance PII diffs.

NEVER modifies `scratch/ocria_datasets/test_final/` or `phase5_v2_final_test_report.json`.
"""

from __future__ import annotations

import json
import math
import sys
import tarfile
import zipfile
from pathlib import Path
from typing import Any

import cv2
import numpy as np

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from axial_codec import sha256_file
from datasets.corpus_v2 import DEFAULT_V2_ROOT, build_v2_datasets
from datasets.evaluator import evaluate_standalone_recognizers, strip_private_caches
from datasets.metrics import (
    STATUS_FAIL,
    STATUS_PASS,
    check_phase5_gates,
    compute_cer_wer,
    compute_reading_order_score,
    detection_prf,
    match_tables_geo_struct,
    multiclass_metrics,
    normalize_text,
)
from datasets.evaluator import _match_gt_block_classes
from golden_ref.engine import OcriaOptions, OcriaReferenceEngine
from golden_ref.table_pipeline import AxialGridHead
from profiling import summarize_latencies

RAW_MODELS_DIR = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0"
OPT_MODELS_DIR = REPO_ROOT / "scratch" / "ocria_models" / "opt_candidates"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"
V1_TEST_DIR = REPO_ROOT / "scratch" / "ocria_datasets" / "test_final"

AUX_PRIMARY = (
    "det.meta.json",
    "rec_latin.charset.json",
    "rec_latin.meta.json",
    "rec_world.charset.json",
    "rec_world.meta.json",
)


def _bundle_stats(name: str, files: list[Path]) -> dict[str, Any]:
    pkg_dir = EVAL_DIR / "bundle_packages_stage1"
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


def _mcnemar_exact_p(b_newly_missed: int, c_newly_recovered: int) -> float | None:
    n = b_newly_missed + c_newly_recovered
    if n == 0:
        return 1.0
    k = min(b_newly_missed, c_newly_recovered)
    prob = sum(math.comb(n, i) for i in range(k + 1)) / (2.0 ** n)
    return round(min(1.0, 2.0 * prob), 6)


def _eval_pages_with_pii_instances(
    split_dir: Path,
    overrides: dict[str, Path],
    axial_path: Path,
    providers: list[str],
    ref_cls_cache: dict[str, np.ndarray] | None = None,
) -> tuple[dict[str, Any], dict[str, bool], dict[str, np.ndarray]]:
    """Run E2E returning `(metrics_dict, per_instance_pii_hit_map, layout_cls_cache)`."""
    import statistics, time, psutil

    man = json.loads((split_dir / "manifest.json").read_text(encoding="utf-8"))
    pages_meta = man["pages"]
    axial_head, _ = AxialGridHead.from_tnet_bin(axial_path)
    eng = OcriaReferenceEngine(
        RAW_MODELS_DIR,
        OcriaOptions(run_layout=True, dpi=200.0),
        providers=providers,
        model_overrides=overrides,
        axial_head_override=axial_head,
    )

    pii_map: dict[str, bool] = {}
    cls_cache: dict[str, np.ndarray] = {}
    det_f1s: list[float] = []
    tbl_tp = tbl_fp = tbl_fn = 0
    matched_teds: list[float] = []
    matched_steds: list[float] = []
    pen_teds_sum = pen_steds_sum = 0.0
    pen_denom = 0
    ro_scores: list[float] = []
    head_hits = head_tot = para_hits = para_tot = gt_cls_hits = gt_cls_tot = 0
    ref_cls_gt: list[int] = []
    ref_cls_pred: list[int] = []
    lang_cers: dict[str, list[float]] = {}
    lang_wers: dict[str, list[float]] = {}
    lat_ms: list[float] = []
    warmup_ms: float | None = None
    router_hits = router_tot = flip_hits = flip_tot = 0
    nan_inf = crashes = miss_p = abs_t = inv_tbl = 0
    rss_peak = psutil.Process().memory_info().rss / (1024 * 1024)

    for idx, pm in enumerate(pages_meta):
        gt = json.loads((split_dir / pm["gt_rel"]).read_text(encoding="utf-8"))
        bgr = cv2.imread(str(split_dir / gt["image_rel"]))
        if bgr is None:
            miss_p += 1
            continue
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        cap: dict[str, Any] = {}
        try:
            t0 = time.perf_counter()
            out = eng.run_image(rgb, dpi=float(gt["dpi"]), page_number=1, capture_tensors=cap)
            dt = (time.perf_counter() - t0) * 1000.0
        except Exception:
            crashes += 1
            continue
        if idx == 0:
            warmup_ms = dt
        else:
            lat_ms.append(dt)
        rss_peak = max(rss_peak, psutil.Process().memory_info().rss / (1024 * 1024))
        if "det_prob" not in cap:
            abs_t += 1
        for v in cap.values():
            a = np.asarray(v)
            if np.issubdtype(a.dtype, np.floating) and not np.isfinite(a).all():
                nan_inf += 1
        if gt.get("lines") and not out.ocr_lines:
            miss_p += 1

        _, _, f1, _, _, _ = detection_prf([l["bbox_px"] for l in gt.get("lines", [])], [l.bbox_px for l in out.ocr_lines], iou_thresh=0.45)
        if f1 is not None:
            det_f1s.append(f1)

        flip_tot += 1
        if out.flipped_180 == bool(gt.get("flipped_180", False)):
            flip_hits += 1
        if not gt["lang"].startswith("mixed_"):
            router_tot += 1
            eg = gt["expected_router_group"]
            ig = {"latin": 0, "cjk": 1, "rtl": 2, "world": 3}[eg]
            if out.group_share[ig] >= 0.45 or any(l.group == eg for l in out.ocr_lines):
                router_hits += 1

        c, w = compute_cer_wer(gt.get("full_text", ""), out.text)
        if c is not None and w is not None:
            lang_cers.setdefault(gt["lang"], []).append(c)
            lang_wers.setdefault(gt["lang"], []).append(w)

        pred_t = [{"html": tb.html, "bbox_pt": tb.bbox_pt} for tb in out.tables]
        for tb in out.tables:
            if tb.n_rows <= 0 or tb.n_cols <= 0:
                inv_tbl += 1
        mt = match_tables_geo_struct(gt.get("tables", []), pred_t, gt.get("lines", []), dpi=float(gt["dpi"]))
        tbl_tp += mt["tp"]; tbl_fp += mt["fp"]; tbl_fn += mt["fn"]
        matched_teds.extend(mt["matched_teds"]); matched_steds.extend(mt["matched_steds"])
        pen_teds_sum += mt["penalized_teds_sum"]; pen_steds_sum += mt["penalized_steds_sum"]; pen_denom += mt["penalized_denom"]

        if "tablenet_cls" in cap:
            cl = np.asarray(cap["tablenet_cls"])[0]
            cls_cache[gt["page_id"]] = cl
            if ref_cls_cache and gt["page_id"] in ref_cls_cache and ref_cls_cache[gt["page_id"]].shape == cl.shape:
                ref_cls_gt.extend(np.argmax(ref_cls_cache[gt["page_id"]], axis=-1).tolist())
                ref_cls_pred.extend(np.argmax(cl, axis=-1).tolist())

        gb = gt.get("reading_order_blocks", [])
        if gb:
            ptexts = [b["text"] for b in out.layout_blocks] if out.layout_blocks else [l.text for l in out.ocr_lines]
            ro = compute_reading_order_score([b["text"] for b in gb], ptexts)
            if ro is not None:
                ro_scores.append(ro)
            for gc, pc in _match_gt_block_classes(gb, out.layout_blocks):
                gt_cls_tot += 1
                if gc in ("Heading", "Title"):
                    head_tot += 1
                    if pc in ("Heading", "Title"):
                        head_hits += 1; gt_cls_hits += 1
                elif gc == "Text":
                    para_tot += 1
                    if pc == "Text":
                        para_hits += 1; gt_cls_hits += 1
                elif pc == gc:
                    gt_cls_hits += 1

        # Individual PII instance tracking (never concealed in aggregate recall!)
        norm_gt = normalize_text(gt.get("full_text", "")).replace(" ", "")
        norm_out = normalize_text(out.text).replace(" ", "")
        for ti, tok in enumerate(gt.get("pii_tokens", [])):
            val = normalize_text(tok["value"]).replace(" ", "")
            if val and val in norm_gt:
                pii_key = f"{gt['page_id']}::{ti}::{tok['kind']}::{tok['value']}"
                pii_map[pii_key] = (val in norm_out)

    pii_tot = len(pii_map)
    pii_hits = sum(1 for v in pii_map.values() if v)
    tp_p = (100.0 * tbl_tp / (tbl_tp + tbl_fp)) if (tbl_tp + tbl_fp) > 0 else None
    tp_r = (100.0 * tbl_tp / (tbl_tp + tbl_fn)) if (tbl_tp + tbl_fn) > 0 else None
    tbl_f1 = (2.0 * tp_p * tp_r / (tp_p + tp_r)) if (tp_p and tp_r) else (0.0 if (tbl_fp + tbl_fn) > 0 else None)
    cls_m = multiclass_metrics(ref_cls_gt, ref_cls_pred) if ref_cls_gt else None

    per_lang = {
        lg: {
            "pages": len(lang_cers[lg]),
            "cer_pct": round(statistics.mean(lang_cers[lg]), 4),
            "wer_pct": round(statistics.mean(lang_wers[lg]), 4),
        }
        for lg in sorted(lang_cers)
    }
    ok = (nan_inf == 0 and crashes == 0 and miss_p == 0 and abs_t == 0 and inv_tbl == 0 and bool(per_lang))
    res = {
        "status": STATUS_PASS if ok else STATUS_FAIL,
        "evaluation_ok": ok,
        "pages_evaluated": len(pages_meta),
        "nan_inf_count": nan_inf,
        "crash_count": crashes,
        "missing_pages": miss_p,
        "absent_tensors_count": abs_t,
        "invalid_table_grids": inv_tbl,
        "det_f1": round(statistics.mean(det_f1s), 4) if det_f1s else None,
        "router_acc_pct": round(100.0 * router_hits / router_tot, 4) if router_tot else None,
        "flip_acc_pct": round(100.0 * flip_hits / flip_tot, 4) if flip_tot else None,
        "table_tp": tbl_tp, "false_positive_tables": tbl_fp, "missed_tables": tbl_fn,
        "table_det_f1": round(tbl_f1, 4) if tbl_f1 is not None else None,
        "teds": round(statistics.mean(matched_teds), 4) if matched_teds else None,
        "struct_teds": round(statistics.mean(matched_steds), 4) if matched_steds else None,
        "penalized_teds": round(pen_teds_sum / float(pen_denom), 4) if pen_denom else None,
        "reading_order": round(statistics.mean(ro_scores), 4) if ro_scores else None,
        "layout_block_cls_acc_pct": round(100.0 * gt_cls_hits / gt_cls_tot, 4) if gt_cls_tot else None,
        "heading_recall_pct": round(100.0 * head_hits / head_tot, 4) if head_tot else None,
        "paragraph_recall_pct": round(100.0 * para_hits / para_tot, 4) if para_tot else None,
        "layout_cls_acc_pct": cls_m["acc_pct"] if cls_m else (100.0 if ref_cls_cache is None else None),
        "layout_cls_macro_f1": cls_m["macro_f1_0_100"] if cls_m else (100.0 if ref_cls_cache is None else None),
        "layout_cls_is_self_reference": ref_cls_cache is None,
        "pii_hits": pii_hits,
        "pii_total": pii_tot,
        "pii_recall_pct": round(100.0 * pii_hits / pii_tot, 4) if pii_tot else None,
        "latency": summarize_latencies(lat_ms, warmup_ms=warmup_ms),
        "peak_rss_mib": round(rss_peak, 2),
        "per_language": per_lang,
    }
    return res, pii_map, cls_cache


def _diff_pii_maps(base_map: dict[str, bool], cand_map: dict[str, bool]) -> dict[str, Any]:
    keys = sorted(set(base_map) | set(cand_map))
    both_hit = both_miss = newly_missed = newly_recovered = 0
    missed_examples: list[str] = []
    recov_examples: list[str] = []
    for k in keys:
        b = base_map.get(k, False)
        c = cand_map.get(k, False)
        if b and c:
            both_hit += 1
        elif not b and not c:
            both_miss += 1
        elif b and not c:
            newly_missed += 1
            if len(missed_examples) < 10:
                missed_examples.append(k)
        else:
            newly_recovered += 1
            if len(recov_examples) < 10:
                recov_examples.append(k)
    return {
        "total_instances": len(keys),
        "both_hit": both_hit,
        "both_miss": both_miss,
        "newly_missed": newly_missed,
        "newly_recovered": newly_recovered,
        "net_delta": newly_recovered - newly_missed,
        "mcnemar_exact_p": _mcnemar_exact_p(newly_missed, newly_recovered),
        "newly_missed_examples": missed_examples,
        "newly_recovered_examples": recov_examples,
        "strict_zero_new_misses_pass": (newly_missed == 0),
    }


def _controlled_v1_detector_ablation() -> dict[str, Any]:
    """Read-only diagnostic attribution on v1 `test_final/` ONLY to prove whether `det_B` alone
    caused the 1/1,902 PII miss — NO tuning performed. Scans ONLY pages carrying PII tokens."""
    print("\n=== Controlled Detector-Only PII Attribution (read-only diagnostic on v1 test_final/) ===", flush=True)
    man = json.loads((V1_TEST_DIR / "manifest.json").read_text(encoding="utf-8"))
    pii_pages = []
    for pm in man["pages"]:
        gt = json.loads((V1_TEST_DIR / pm["gt_rel"]).read_text(encoding="utf-8"))
        if gt.get("pii_tokens"):
            pii_pages.append((pm, gt))

    det_b = OPT_MODELS_DIR / "det_v2" / "det_B_fp16_w_fp32_math.onnx"
    tn_e = OPT_MODELS_DIR / "tablenet_v2" / "tablenet_E_attn_ffn_int8.onnx"
    ax_e = OPT_MODELS_DIR / "axial_v2" / "tablenet_axial_E_keep_heads_proj.tnmx"
    ax_orig_h, _ = AxialGridHead.from_tnet_bin(RAW_MODELS_DIR / "tablenet_axial.bin")
    ax_e_h, _ = AxialGridHead.from_tnet_bin(ax_e)

    eng_orig = OcriaReferenceEngine(RAW_MODELS_DIR, OcriaOptions(run_layout=False), providers=["CPUExecutionProvider"])
    eng_det_b = OcriaReferenceEngine(RAW_MODELS_DIR, OcriaOptions(run_layout=False), providers=["CPUExecutionProvider"], model_overrides={"det.onnx": det_b})
    eng_28_97_chk = OcriaReferenceEngine(RAW_MODELS_DIR, OcriaOptions(run_layout=True), providers=["CPUExecutionProvider"], model_overrides={"tablenet.onnx": tn_e}, axial_head_override=ax_e_h)

    maps: dict[str, dict[str, bool]] = {"orig_no_layout": {}, "det_B_only": {}, "cand_28_97_det_fp32_spotcheck": {}}
    layout_text_invariance_checked = 0
    layout_text_invariance_ok = 0
    for idx, (pm, gt) in enumerate(pii_pages):
        if idx > 0 and idx % 100 == 0:
            print(f"    [ablation progress] {idx}/{len(pii_pages)} PII pages", flush=True)
        rgb = cv2.cvtColor(cv2.imread(str(V1_TEST_DIR / gt["image_rel"])), cv2.COLOR_BGR2RGB)
        norm_gt = normalize_text(gt.get("full_text", "")).replace(" ", "")
        valid_toks = [(i, t) for i, t in enumerate(gt["pii_tokens"]) if normalize_text(t["value"]).replace(" ", "") in norm_gt]
        if not valid_toks:
            continue
        t_orig = eng_orig.run_image(rgb, dpi=float(gt["dpi"]), page_number=1).text
        t_det_b = eng_det_b.run_image(rgb, dpi=float(gt["dpi"]), page_number=1).text
        nt_orig = normalize_text(t_orig).replace(" ", "")
        nt_det_b = normalize_text(t_det_b).replace(" ", "")
        for i, tok in valid_toks:
            k = f"{gt['page_id']}::{i}::{tok['kind']}::{tok['value']}"
            val = normalize_text(tok["value"]).replace(" ", "")
            maps["orig_no_layout"][k] = val in nt_orig
            maps["det_B_only"][k] = val in nt_det_b
        # Spot-check 10 pages with full layout (tablenet_E + axial_E + det FP32) proving layout never alters OCR text
        if layout_text_invariance_checked < 10:
            t_ly = eng_28_97_chk.run_image(rgb, dpi=float(gt["dpi"]), page_number=1).text
            layout_text_invariance_checked += 1
            if t_ly == t_orig:
                layout_text_invariance_ok += 1
            nt_ly = normalize_text(t_ly).replace(" ", "")
            for i, tok in valid_toks:
                k = f"{gt['page_id']}::{i}::{tok['kind']}::{tok['value']}"
                maps["cand_28_97_det_fp32_spotcheck"][k] = normalize_text(tok["value"]).replace(" ", "") in nt_ly

    diff_det_b = _diff_pii_maps(maps["orig_no_layout"], maps["det_B_only"])
    print(f"  [det_B ONLY vs orig] missed={diff_det_b['newly_missed']} recovered={diff_det_b['newly_recovered']} ex_miss={diff_det_b['newly_missed_examples'][:3]}", flush=True)
    print(f"  [layout text invariance spot-check] {layout_text_invariance_ok}/{layout_text_invariance_checked} exact", flush=True)
    return {
        "purpose": "read_only_controlled_ablation_no_tuning",
        "v1_pii_pages_checked": len(pii_pages),
        "orig_hits": sum(maps["orig_no_layout"].values()),
        "orig_total": len(maps["orig_no_layout"]),
        "det_B_only_vs_orig": diff_det_b,
        "layout_text_invariance_spotcheck": f"{layout_text_invariance_ok}/{layout_text_invariance_checked}",
    }


def main() -> int:
    EVAL_DIR.mkdir(parents=True, exist_ok=True)
    # 1. Build 28.97 MB primary candidate manifest with verified SHA-256
    cand_files = [
        RAW_MODELS_DIR / "det.onnx",
        RAW_MODELS_DIR / "router.onnx",
        RAW_MODELS_DIR / "rec_latin.onnx",
        RAW_MODELS_DIR / "rec_world.onnx",
        OPT_MODELS_DIR / "tablenet_v2" / "tablenet_E_attn_ffn_int8.onnx",
        OPT_MODELS_DIR / "axial_v2" / "tablenet_axial_E_keep_heads_proj.tnmx",
        *[RAW_MODELS_DIR / f for f in AUX_PRIMARY],
    ]
    orig_files = [
        RAW_MODELS_DIR / "det.onnx",
        RAW_MODELS_DIR / "router.onnx",
        RAW_MODELS_DIR / "rec_latin.onnx",
        RAW_MODELS_DIR / "rec_world.onnx",
        RAW_MODELS_DIR / "tablenet.onnx",
        RAW_MODELS_DIR / "tablenet_axial.bin",
        *[RAW_MODELS_DIR / f for f in AUX_PRIMARY],
    ]
    storage_cand = _bundle_stats("candidate_28_97mb", cand_files)
    storage_orig = _bundle_stats("orig_45_04mb", orig_files)
    storage_cand["reduction_vs_orig_pct"] = round(100.0 * (1.0 - storage_cand["raw_bytes"] / storage_orig["raw_bytes"]), 2)
    print(f"Primary candidate storage: {storage_cand['raw_bytes']} B ({storage_cand['raw_mb_decimal']:.3f} MB, {storage_cand['reduction_vs_orig_pct']:+.2f}% vs orig; zip={storage_cand['zip_mb_decimal']:.3f} MB, xz={storage_cand['tar_xz_mb_decimal']:.3f} MB)", flush=True)

    cand_manifest = {
        "schema_version": "ocria_candidate_28_97mb_v1",
        "name": "storage_optimized_det_fp32_28_97mb",
        "selections": {
            "det": "A_orig_fp32",
            "router": "A_orig_fp32",
            "rec_latin": "A_orig_qdq_int8",
            "rec_world": "A_orig_qdq_int8",
            "tablenet": "E_attn_ffn_int8",
            "axial": "E_tnmx_keep_heads_proj",
        },
        "storage": storage_cand,
        "files": [{"path": str(p), "bytes": p.stat().st_size, "sha256": sha256_file(p)} for p in cand_files],
        "android_ncnn_status": "NOT VALIDATED BY ONNX STAGE 1",
    }
    cand_man_path = EVAL_DIR / "candidate_28_97mb_manifest.json"
    cand_man_path.write_text(json.dumps(cand_manifest, indent=2), encoding="utf-8")

    # 2. Generate NEW disjoint val_v2/ and untouched test_final_v2/ FIRST
    if not (DEFAULT_V2_ROOT / "dataset_summary.json").is_file():
        print("\n=== Generating fresh disjoint val_v2/ and test_final_v2/ datasets ===", flush=True)
        build_v2_datasets(DEFAULT_V2_ROOT)

    # 3. Controlled detector-only attribution (read-only diagnostic on old v1 PII pages)
    ablation = _controlled_v1_detector_ablation()

    # 4. Validate on val_v2/ and blind once on test_final_v2/ with per-instance PII comparison
    overrides_28_97 = {"tablenet.onnx": OPT_MODELS_DIR / "tablenet_v2" / "tablenet_E_attn_ffn_int8.onnx"}
    ax_orig_p = RAW_MODELS_DIR / "tablenet_axial.bin"
    ax_e_p = OPT_MODELS_DIR / "axial_v2" / "tablenet_axial_E_keep_heads_proj.tnmx"
    req_e2e = [
        "det_f1", "router_acc_pct", "teds", "struct_teds", "penalized_teds",
        "table_det_f1", "reading_order", "heading_recall_pct", "paragraph_recall_pct",
        "layout_cls_acc_pct", "layout_cls_macro_f1", "pii_recall_pct",
    ]
    split_reports: dict[str, Any] = {}
    for split in ("val_v2", "test_final_v2"):
        sdir = DEFAULT_V2_ROOT / split
        print(f"\n=== Stage 1 Evaluating {split}: A_orig_baseline vs candidate_28_97mb (CPU) ===", flush=True)
        base_m, base_pii, base_cls = _eval_pages_with_pii_instances(sdir, {}, ax_orig_p, ["CPUExecutionProvider"], None)
        cand_m, cand_pii, _ = _eval_pages_with_pii_instances(sdir, overrides_28_97, ax_e_p, ["CPUExecutionProvider"], base_cls)
        pii_diff = _diff_pii_maps(base_pii, cand_pii)
        e2e_gate = check_phase5_gates(base_m, cand_m, required_metrics=req_e2e)
        base_crops = evaluate_standalone_recognizers(sdir, RAW_MODELS_DIR, providers=["CPUExecutionProvider"])
        cand_crops = evaluate_standalone_recognizers(sdir, RAW_MODELS_DIR, providers=["CPUExecutionProvider"], model_overrides=overrides_28_97)
        crop_gate = check_phase5_gates(base_crops, cand_crops, required_metrics=["router_crop_acc_pct"])
        split_reports[split] = {
            "baseline_e2e": base_m,
            "candidate_28_97mb_e2e": cand_m,
            "e2e_gate": e2e_gate,
            "pii_per_instance_diff": pii_diff,
            "baseline_crops": base_crops,
            "candidate_28_97mb_crops": cand_crops,
            "crop_gate": crop_gate,
            "overall_passed": bool(e2e_gate["passed"] and crop_gate["passed"] and pii_diff["strict_zero_new_misses_pass"]),
        }
        print(
            f"  [{split}] detF1 {base_m['det_f1']}->{cand_m['det_f1']} | penTEDS {base_m['penalized_teds']}->{cand_m['penalized_teds']} | "
            f"cls={cand_m['layout_cls_acc_pct']}% | PII {base_m['pii_hits']}/{base_m['pii_total']}->{cand_m['pii_hits']}/{cand_m['pii_total']} "
            f"(newly_missed={pii_diff['newly_missed']}, newly_recov={pii_diff['newly_recovered']}) | "
            f"e2e={e2e_gate['status']} crops={crop_gate['status']} OVERALL={split_reports[split]['overall_passed']}",
            flush=True,
        )

    out = {
        "schema_version": "stage1_recovery_report_v1",
        "candidate_manifest_path": str(cand_man_path),
        "candidate_storage": storage_cand,
        "original_storage": storage_orig,
        "v1_test_final_preserved_unchanged": True,
        "controlled_v1_detector_ablation": ablation,
        "independent_v2_splits": split_reports,
    }
    out_path = EVAL_DIR / "stage1_28_97mb_recovery_report.json"
    out_path.write_text(json.dumps(out, indent=2), encoding="utf-8")
    print(f"\nWrote Stage 1 report -> {out_path}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
