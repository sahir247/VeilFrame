#!/usr/bin/env python3
"""Hardened evaluator for standalone models and full end-to-end OCRia pipelines.

Guarantees:
- No optimistic defaults on empty datasets, absent tensors, or missing GT.
- Geometry + structure optimal table matching with explicit FP (extra table) & FN penalties.
- Complete LayoutNet metrics: 13-class accuracy/macro-F1 (against reference baseline logits AND
  GT block class matching for Headings/Titles and Paragraphs/Text), table detection P/R/F1,
  false-positive table counts, and reading-order concordance.
- Explicit warmup / median / mean / P95 latency, peak RSS, and VRAM reporting.
"""

from __future__ import annotations

import json
import statistics
import sys
import time
from collections import defaultdict
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import onnxruntime as ort
import psutil
import torch  # Must import before ort.preload_dlls

PIPELINE_DIR = Path(__file__).resolve().parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from datasets.metrics import (
    STATUS_FAIL,
    STATUS_INCONCLUSIVE,
    STATUS_PASS,
    compute_cer_wer,
    compute_reading_order_score,
    detection_prf,
    match_tables_geo_struct,
    multiclass_metrics,
    normalize_text,
)
from golden_ref.engine import OcriaOptions, OcriaReferenceEngine
from golden_ref.router_and_rec import Recognizer, Router
from golden_ref.table_pipeline import BLOCK_CLASSES
from profiling import query_nvidia_smi_used_mib, summarize_latencies


def make_providers(use_cuda: bool) -> list[str]:
    if use_cuda:
        ort.preload_dlls(cuda=True, cudnn=True)
        return ["CUDAExecutionProvider", "CPUExecutionProvider"]
    return ["CPUExecutionProvider"]


def _match_gt_block_classes(
    gt_blocks: list[dict[str, Any]],
    pred_blocks: list[dict[str, Any]],
) -> list[tuple[str, str | None]]:
    """Match each GT layout block (`Title`/`Heading`/`Text`/`Table`) to best overlapping/text-matching pred block."""
    results: list[tuple[str, str | None]] = []
    pred_norm = [normalize_text(b.get("text", "")).lower() for b in pred_blocks]
    for gb in gt_blocks:
        gcls = str(gb.get("class_name", "Text"))
        gtxt = normalize_text(gb.get("text", "")).lower()
        gtoks = set(gtxt.split())
        best_cls: str | None = None
        best_score = 0.0
        for pb, ptxt in zip(pred_blocks, pred_norm):
            if not ptxt:
                continue
            if gtxt and (gtxt in ptxt or ptxt in gtxt):
                score = 1.0
            else:
                ptoks = set(ptxt.split())
                union = gtoks | ptoks
                score = (len(gtoks & ptoks) / float(len(union))) if union else 0.0
            if score > best_score:
                best_score = score
                best_cls = str(pb.get("class_name", ""))
        results.append((gcls, best_cls if best_score >= 0.35 else None))
    return results


def evaluate_standalone_recognizers(
    split_dir: Path,
    models_dir: Path,
    providers: list[str],
    model_overrides: dict[str, Path] | None = None,
    crops_meta: list[dict[str, Any]] | None = None,
    include_optional_cjk_rtl: bool = True,
) -> dict[str, Any]:
    """Evaluate Router + Recognizers (`latin`, `world`, `cjk`, `rtl`) independently per language."""
    if crops_meta is None:
        manifest = json.loads((split_dir / "manifest.json").read_text(encoding="utf-8"))
        crops_meta = manifest.get("crops", [])
    if not crops_meta:
        return {
            "status": STATUS_INCONCLUSIVE,
            "evaluation_ok": False,
            "error": "No crops available for standalone recognizer evaluation",
            "crops_evaluated": 0,
            "per_language": {},
        }

    overrides = model_overrides or {}
    groups = ("latin", "world", "cjk", "rtl") if include_optional_cjk_rtl else ("latin", "world")
    router = Router.from_model_dir(models_dir, providers=providers, onnx_path=overrides.get("router.onnx"))
    recs: dict[str, Recognizer] = {}
    for grp in groups:
        mp = overrides.get(f"rec_{grp}.onnx") or (models_dir / f"rec_{grp}.onnx")
        if mp.is_file():
            recs[grp] = Recognizer.from_model_dir(models_dir, grp, providers=providers, onnx_path=mp)

    by_lang: dict[str, list[tuple[np.ndarray, dict[str, Any]]]] = defaultdict(list)
    missing_images = 0
    for item in crops_meta:
        if item["expected_router_group"] not in recs:
            continue
        img = cv2.imread(str(split_dir / item["image_rel"]))
        if img is None:
            missing_images += 1
            continue
        by_lang[item["lang"]].append((cv2.cvtColor(img, cv2.COLOR_BGR2RGB), item))

    if not by_lang:
        return {
            "status": STATUS_INCONCLUSIVE,
            "evaluation_ok": False,
            "error": "No readable crop images matched active recognizers",
            "crops_evaluated": 0,
            "per_language": {},
        }

    per_language: dict[str, Any] = {}
    router_correct = 0
    router_total = 0
    all_cer: list[float] = []
    all_wer: list[float] = []
    nan_inf_count = 0
    crash_count = 0
    batch_latencies: list[float] = []
    grp_map = {"latin": 0, "cjk": 1, "rtl": 2, "world": 3}

    for lang, items in sorted(by_lang.items()):
        imgs = [it[0] for it in items]
        metas = [it[1] for it in items]
        exp_grp = metas[0]["expected_router_group"]
        cap: dict[str, Any] = {}
        try:
            t0 = time.perf_counter()
            pred_grps, _, _, _ = router.route(imgs, capture_tensors=cap)
            reads = recs[exp_grp].read(imgs, capture_tensors=cap)
            batch_latencies.append((time.perf_counter() - t0) * 1000.0)
        except Exception as exc:
            crash_count += 1
            per_language[lang] = {"samples": len(items), "error": str(exc), "cer_pct": None, "wer_pct": None}
            continue

        for k, v in cap.items():
            arr = np.asarray(v)
            if np.issubdtype(arr.dtype, np.floating) and not np.isfinite(arr).all():
                nan_inf_count += 1

        for pg in pred_grps:
            router_total += 1
            if pg == grp_map[exp_grp]:
                router_correct += 1

        cers: list[float] = []
        wers: list[float] = []
        for meta, rd in zip(metas, reads):
            c, w = compute_cer_wer(meta["text"], rd.text)
            if c is not None and w is not None:
                cers.append(c)
                wers.append(w)
                all_cer.append(c)
                all_wer.append(w)

        per_language[lang] = {
            "samples": len(items),
            "expected_group": exp_grp,
            "router_acc_pct": round(100.0 * sum(1 for pg in pred_grps if pg == grp_map[exp_grp]) / len(items), 4),
            "cer_pct": round(statistics.mean(cers), 4) if cers else None,
            "wer_pct": round(statistics.mean(wers), 4) if wers else None,
            "p95_cer_pct": round(float(np.percentile(cers, 95)), 4) if cers else None,
        }

    status = STATUS_PASS if (crash_count == 0 and nan_inf_count == 0 and missing_images == 0 and all_cer) else STATUS_FAIL
    return {
        "status": status,
        "evaluation_ok": status == STATUS_PASS,
        "crops_evaluated": len(all_cer),
        "missing_images": missing_images,
        "nan_inf_count": nan_inf_count,
        "crash_count": crash_count,
        "missing_pages": 0,
        "invalid_table_grids": 0,
        "latency": summarize_latencies(batch_latencies[1:], warmup_ms=batch_latencies[0] if batch_latencies else None),
        "overall_cer_pct": round(statistics.mean(all_cer), 4) if all_cer else None,
        "overall_wer_pct": round(statistics.mean(all_wer), 4) if all_wer else None,
        "router_crop_acc_pct": round(100.0 * router_correct / router_total, 4) if router_total > 0 else None,
        "per_language": per_language,
    }


def evaluate_end_to_end_pages(
    split_dir: Path,
    models_dir: Path,
    providers: list[str],
    model_overrides: dict[str, Path] | None = None,
    axial_head_override: Any | None = None,
    pages_meta: list[dict[str, Any]] | None = None,
    run_layout: bool = True,
    reference_layout_cls_by_page: dict[str, np.ndarray] | None = None,
    enable_optional_cjk_rtl: bool = True,
) -> dict[str, Any]:
    """Run full 17-stage OCRia pipeline across pages with zero optimistic defaults."""
    if pages_meta is None:
        manifest = json.loads((split_dir / "manifest.json").read_text(encoding="utf-8"))
        pages_meta = manifest.get("pages", [])
    if not pages_meta:
        return {
            "status": STATUS_INCONCLUSIVE,
            "evaluation_ok": False,
            "error": "Empty page set passed to evaluate_end_to_end_pages",
            "pages_evaluated": 0,
            "per_language": {},
        }

    engine = OcriaReferenceEngine(
        models_dir=models_dir,
        options=OcriaOptions(
            run_layout=run_layout,
            dpi=220.0,
            enable_optional_cjk_rtl=enable_optional_cjk_rtl,
        ),
        providers=providers,
        model_overrides=model_overrides,
        axial_head_override=axial_head_override,
    )

    det_tp_tot = det_fp_tot = det_fn_tot = 0
    det_f1s: list[float] = []
    router_hits = router_tot = 0
    flip_hits = flip_tot = 0
    rot180_hits = rot180_tot = 0

    tbl_tp_tot = tbl_fp_tot = tbl_fn_tot = 0
    matched_teds_all: list[float] = []
    matched_steds_all: list[float] = []
    pen_teds_sum = 0.0
    pen_steds_sum = 0.0
    pen_denom_tot = 0
    match_modes: defaultdict[str, int] = defaultdict(int)

    ro_scores: list[float] = []
    heading_hits = heading_tot = 0
    para_hits = para_tot = 0
    gt_cls_hits = gt_cls_tot = 0
    ref_cls_gt: list[int] = []
    ref_cls_pred: list[int] = []

    pii_total = pii_hits = 0
    lang_cers: dict[str, list[float]] = defaultdict(list)
    lang_wers: dict[str, list[float]] = defaultdict(list)
    latencies_ms: list[float] = []
    warmup_ms: float | None = None
    nan_inf_count = 0
    crash_count = 0
    missing_pages = 0
    absent_tensors_count = 0
    invalid_table_grids = 0
    proc = psutil.Process()
    rss_peak_mb = proc.memory_info().rss / (1024 * 1024)
    vram_peak = query_nvidia_smi_used_mib()
    layout_cls_out: dict[str, np.ndarray] = {}

    for p_idx, p_meta in enumerate(pages_meta):
        if len(pages_meta) >= 200 and p_idx > 0 and p_idx % 200 == 0:
            print(f"    [e2e progress] {p_idx}/{len(pages_meta)} pages ({time.strftime('%H:%M:%S')})", flush=True)
        gt = json.loads((split_dir / p_meta["gt_rel"]).read_text(encoding="utf-8"))
        bgr = cv2.imread(str(split_dir / gt["image_rel"]))
        if bgr is None:
            missing_pages += 1
            continue
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        t0 = time.perf_counter()
        cap: dict[str, Any] = {}
        try:
            out = engine.run_image(rgb, dpi=float(gt["dpi"]), page_number=1, capture_tensors=cap)
        except Exception:
            crash_count += 1
            continue
        dt_ms = (time.perf_counter() - t0) * 1000.0
        if p_idx == 0:
            warmup_ms = dt_ms
        else:
            latencies_ms.append(dt_ms)

        rss_peak_mb = max(rss_peak_mb, proc.memory_info().rss / (1024 * 1024))
        cur_vram = query_nvidia_smi_used_mib()
        if cur_vram is not None:
            vram_peak = cur_vram if vram_peak is None else max(vram_peak, cur_vram)

        if "det_prob" not in cap:
            absent_tensors_count += 1
        for v in cap.values():
            arr = np.asarray(v)
            if np.issubdtype(arr.dtype, np.floating) and not np.isfinite(arr).all():
                nan_inf_count += 1

        if gt.get("lines") and not out.ocr_lines:
            missing_pages += 1

        # Detection (0..100 scale, micro + macro)
        gt_boxes = [ln["bbox_px"] for ln in gt.get("lines", [])]
        pred_boxes = [ln.bbox_px for ln in out.ocr_lines]
        _, _, f1, tp, fp, fn = detection_prf(gt_boxes, pred_boxes, iou_thresh=0.45)
        det_tp_tot += tp
        det_fp_tot += fp
        det_fn_tot += fn
        if f1 is not None:
            det_f1s.append(f1)

        # Router orientation & script routing
        flip_tot += 1
        if out.flipped_180 == bool(gt.get("flipped_180", False)):
            flip_hits += 1
        if gt.get("flipped_180", False):
            rot180_tot += 1
            if out.flipped_180:
                rot180_hits += 1

        if not gt["lang"].startswith("mixed_"):
            router_tot += 1
            exp_g = gt["expected_router_group"]
            idx_g = {"latin": 0, "cjk": 1, "rtl": 2, "world": 3}[exp_g]
            if out.group_share[idx_g] >= 0.45 or any(ln.group == exp_g for ln in out.ocr_lines):
                router_hits += 1

        # Per-language CER/WER
        c, w = compute_cer_wer(gt.get("full_text", ""), out.text)
        if c is not None and w is not None:
            lang_cers[gt["lang"]].append(c)
            lang_wers[gt["lang"]].append(w)

        # Tables: geometry + structure matching + FP table penalty
        gt_tables = gt.get("tables", [])
        pred_tbl_dicts = [{"html": tb.html, "bbox_pt": tb.bbox_pt} for tb in out.tables]
        for tb in out.tables:
            if tb.n_rows <= 0 or tb.n_cols <= 0:
                invalid_table_grids += 1
                continue
            for cell in tb.cells:
                if cell["r0"] < 0 or cell["c0"] < 0 or cell["r1"] >= tb.n_rows or cell["c1"] >= tb.n_cols:
                    invalid_table_grids += 1

        if run_layout:
            if gt_tables and "tablenet_cls" not in cap and len(out.ocr_lines) >= 2:
                absent_tensors_count += 1
            m_tbl = match_tables_geo_struct(
                gt_tables=gt_tables,
                pred_tables=pred_tbl_dicts,
                gt_lines=gt.get("lines", []),
                dpi=float(gt["dpi"]),
            )
            tbl_tp_tot += m_tbl["tp"]
            tbl_fp_tot += m_tbl["fp"]
            tbl_fn_tot += m_tbl["fn"]
            matched_teds_all.extend(m_tbl["matched_teds"])
            matched_steds_all.extend(m_tbl["matched_steds"])
            pen_teds_sum += m_tbl["penalized_teds_sum"]
            pen_steds_sum += m_tbl["penalized_steds_sum"]
            pen_denom_tot += m_tbl["penalized_denom"]
            for mm in m_tbl["match_modes"]:
                match_modes[mm] += 1

            # LayoutNet 13-class tensor agreement vs baseline if reference provided
            if "tablenet_cls" in cap:
                cls_logits = np.asarray(cap["tablenet_cls"])[0]
                layout_cls_out[gt["page_id"]] = cls_logits
                if reference_layout_cls_by_page and gt["page_id"] in reference_layout_cls_by_page:
                    ref_l = reference_layout_cls_by_page[gt["page_id"]]
                    if ref_l.shape == cls_logits.shape:
                        ref_cls_gt.extend(np.argmax(ref_l, axis=-1).tolist())
                        ref_cls_pred.extend(np.argmax(cls_logits, axis=-1).tolist())

            # GT layout block classification (Headings/Titles & Paragraphs/Text) + Reading order
            gt_blocks = gt.get("reading_order_blocks", [])
            if gt_blocks:
                pred_block_texts = [b["text"] for b in out.layout_blocks] if out.layout_blocks else [ln.text for ln in out.ocr_lines]
                ro = compute_reading_order_score([b["text"] for b in gt_blocks], pred_block_texts)
                if ro is not None:
                    ro_scores.append(ro)
                for gcls, pcls in _match_gt_block_classes(gt_blocks, out.layout_blocks):
                    gt_cls_tot += 1
                    if gcls in ("Heading", "Title"):
                        heading_tot += 1
                        if pcls in ("Heading", "Title"):
                            heading_hits += 1
                            gt_cls_hits += 1
                    elif gcls == "Text":
                        para_tot += 1
                        if pcls == "Text":
                            para_hits += 1
                            gt_cls_hits += 1
                    elif pcls == gcls:
                        gt_cls_hits += 1

        # Critical PII retention
        norm_gt = normalize_text(gt.get("full_text", "")).replace(" ", "")
        norm_out = normalize_text(out.text).replace(" ", "")
        for pii in gt.get("pii_tokens", []):
            val = normalize_text(pii["value"]).replace(" ", "")
            if val and val in norm_gt:
                pii_total += 1
                if val in norm_out:
                    pii_hits += 1

    # Compute aggregates strictly WITHOUT optimistic 100.0 fallbacks
    det_p = (100.0 * det_tp_tot / (det_tp_tot + det_fp_tot)) if (det_tp_tot + det_fp_tot) > 0 else None
    det_r = (100.0 * det_tp_tot / (det_tp_tot + det_fn_tot)) if (det_tp_tot + det_fn_tot) > 0 else None
    det_f1_micro = (2.0 * det_p * det_r / (det_p + det_r)) if (det_p is not None and det_r is not None and (det_p + det_r) > 0) else (0.0 if (det_fp_tot + det_fn_tot) > 0 else None)
    det_f1_macro = round(statistics.mean(det_f1s), 4) if det_f1s else None

    tbl_p = (100.0 * tbl_tp_tot / (tbl_tp_tot + tbl_fp_tot)) if (tbl_tp_tot + tbl_fp_tot) > 0 else None
    tbl_r = (100.0 * tbl_tp_tot / (tbl_tp_tot + tbl_fn_tot)) if (tbl_tp_tot + tbl_fn_tot) > 0 else None
    tbl_f1 = (2.0 * tbl_p * tbl_r / (tbl_p + tbl_r)) if (tbl_p is not None and tbl_r is not None and (tbl_p + tbl_r) > 0) else (0.0 if (tbl_fp_tot + tbl_fn_tot) > 0 else None)

    pen_teds = round(pen_teds_sum / float(pen_denom_tot), 4) if pen_denom_tot > 0 else None
    pen_steds = round(pen_steds_sum / float(pen_denom_tot), 4) if pen_denom_tot > 0 else None
    matched_teds_mean = round(statistics.mean(matched_teds_all), 4) if matched_teds_all else (0.0 if tbl_fn_tot > 0 else None)
    matched_steds_mean = round(statistics.mean(matched_steds_all), 4) if matched_steds_all else (0.0 if tbl_fn_tot > 0 else None)

    per_language = {
        lg: {
            "pages": len(lang_cers[lg]),
            "cer_pct": round(statistics.mean(lang_cers[lg]), 4) if lang_cers[lg] else None,
            "wer_pct": round(statistics.mean(lang_wers[lg]), 4) if lang_wers[lg] else None,
        }
        for lg in sorted(lang_cers)
    }

    cls_ref_metrics = multiclass_metrics(ref_cls_gt, ref_cls_pred) if ref_cls_gt else None
    overall_ok = (
        crash_count == 0
        and nan_inf_count == 0
        and missing_pages == 0
        and absent_tensors_count == 0
        and invalid_table_grids == 0
        and bool(per_language)
    )
    status = STATUS_PASS if overall_ok else STATUS_FAIL

    return {
        "status": status,
        "evaluation_ok": overall_ok,
        "pages_evaluated": len(pages_meta),
        "nan_inf_count": nan_inf_count,
        "crash_count": crash_count,
        "missing_pages": missing_pages,
        "absent_tensors_count": absent_tensors_count,
        "invalid_table_grids": invalid_table_grids,
        "det_precision": round(det_p, 4) if det_p is not None else None,
        "det_recall": round(det_r, 4) if det_r is not None else None,
        "det_f1": det_f1_macro,
        "det_f1_micro": round(det_f1_micro, 4) if det_f1_micro is not None else None,
        "det_f1_0_1": round(det_f1_macro / 100.0, 6) if det_f1_macro is not None else None,
        "router_acc_pct": round(100.0 * router_hits / router_tot, 4) if router_tot > 0 else None,
        "flip_acc_pct": round(100.0 * flip_hits / flip_tot, 4) if flip_tot > 0 else None,
        "rot180_recall_pct": round(100.0 * rot180_hits / rot180_tot, 4) if rot180_tot > 0 else None,
        "table_det_precision": round(tbl_p, 4) if tbl_p is not None else None,
        "table_det_recall": round(tbl_r, 4) if tbl_r is not None else None,
        "table_det_f1": round(tbl_f1, 4) if tbl_f1 is not None else None,
        "table_tp": tbl_tp_tot,
        "false_positive_tables": tbl_fp_tot,
        "missed_tables": tbl_fn_tot,
        "table_match_modes": dict(match_modes),
        "teds": matched_teds_mean,
        "struct_teds": matched_steds_mean,
        "penalized_teds": pen_teds,
        "penalized_struct_teds": pen_steds,
        "reading_order": round(statistics.mean(ro_scores), 4) if ro_scores else None,
        "layout_block_cls_acc_pct": round(100.0 * gt_cls_hits / gt_cls_tot, 4) if gt_cls_tot > 0 else None,
        "heading_recall_pct": round(100.0 * heading_hits / heading_tot, 4) if heading_tot > 0 else None,
        "paragraph_recall_pct": round(100.0 * para_hits / para_tot, 4) if para_tot > 0 else None,
        "layout_cls_acc_pct": cls_ref_metrics["acc_pct"] if cls_ref_metrics else None,
        "layout_cls_macro_f1": cls_ref_metrics["macro_f1_0_100"] if cls_ref_metrics else None,
        "pii_recall_pct": round(100.0 * pii_hits / pii_total, 4) if pii_total > 0 else None,
        "pii_hits": pii_hits,
        "pii_total": pii_total,
        "latency": summarize_latencies(latencies_ms, warmup_ms=warmup_ms),
        "peak_rss_mib": round(rss_peak_mb, 2),
        "nvidia_smi_peak_vram_mib": round(vram_peak, 1) if vram_peak is not None else None,
        "per_language": per_language,
        "_layout_cls_cache": layout_cls_out,  # stripped before JSON dump
    }


def strip_private_caches(report: dict[str, Any]) -> dict[str, Any]:
    return {k: v for k, v in report.items() if not k.startswith("_")}
