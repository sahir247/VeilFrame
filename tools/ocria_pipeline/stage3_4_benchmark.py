#!/usr/bin/env python3
"""Stage 3 independent 1-by-1 accuracy enhancement ablation + Stage 4 FAST/ACCURATE/PRIVACY benchmark.

Runs strictly on `scratch/ocria_datasets_v2/val_v2/` (NEVER touches old `test_final/` or `test_final_v2/`!).
Uses the exact same `28.97 MB` candidate weights across every ablation & profile.
"""

from __future__ import annotations

import json
import statistics
import sys
import time
from pathlib import Path
from typing import Any

import cv2
import numpy as np

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from datasets.metrics import compute_cer_wer, detection_prf, normalize_text
from golden_ref.engine import OcriaOptions, OcriaReferenceEngine
from golden_ref.profiles import (
    EnhancementConfig,
    profile_accurate,
    profile_fast,
    profile_privacy,
    run_profiled_ocr,
)
from golden_ref.table_pipeline import AxialGridHead
from profiling import summarize_latencies

RAW_DIR = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0"
OPT_DIR = REPO_ROOT / "scratch" / "ocria_models" / "opt_candidates"
VAL_V2 = REPO_ROOT / "scratch" / "ocria_datasets_v2" / "val_v2"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"

FOCUS_LANGS = ("te", "kn", "gu", "as", "mixed_te_en", "mixed_kn_en", "mixed_gu_en", "mixed_as_en", "hi", "bn", "en")


def _select_ablation_subset(sdir: Path) -> list[dict[str, Any]]:
    """Deterministic representative subset of `val_v2` covering all focus scripts, mixed, degradations & tables."""
    man = json.loads((sdir / "manifest.json").read_text(encoding="utf-8"))
    by_lang: dict[str, list[dict[str, Any]]] = {}
    for pm in man["pages"]:
        by_lang.setdefault(pm["lang"], []).append(pm)
    chosen: list[dict[str, Any]] = []
    # Up to 10 EN table/degraded pages + ALL focus Indic/mixed pages + 1 of every remaining language
    for lg in sorted(by_lang):
        items = by_lang[lg]
        if lg == "en":
            chosen.extend(items[:10])
        elif lg in FOCUS_LANGS:
            chosen.extend(items)
        else:
            chosen.append(items[0])
    return chosen


def _eval_cfg(engine: OcriaReferenceEngine, sdir: Path, pages: list[dict[str, Any]], cfg: EnhancementConfig) -> dict[str, Any]:
    det_r: list[float] = []
    det_f1: list[float] = []
    lang_cer: dict[str, list[float]] = {}
    pii_hits = pii_tot = 0
    lat_ms: list[float] = []
    warmup_ms: float | None = None
    cov_counts: dict[str, int] = {}
    warn_count = 0
    alt_rescued = 0
    multires_trig = 0
    tiles_tot = 0
    priv_improved = 0

    for idx, pm in enumerate(pages):
        gt = json.loads((sdir / pm["gt_rel"]).read_text(encoding="utf-8"))
        rgb = cv2.cvtColor(cv2.imread(str(sdir / gt["image_rel"])), cv2.COLOR_BGR2RGB)
        t0 = time.perf_counter()
        res = run_profiled_ocr(engine, rgb, cfg, dpi=float(gt["dpi"]), page_number=1)
        dt = (time.perf_counter() - t0) * 1000.0
        if idx == 0:
            warmup_ms = dt
        else:
            lat_ms.append(dt)
        cov_counts[res.coverage_status] = cov_counts.get(res.coverage_status, 0) + 1
        warn_count += len(res.page_outcome.warnings)
        alt_rescued += res.diagnostics["alt_rescued"]
        multires_trig += int(res.diagnostics["multires_triggered"])
        tiles_tot += res.diagnostics["tiles_run"]
        priv_improved += res.diagnostics["privacy_improved"]

        _, r, f1, _, _, _ = detection_prf(
            [l["bbox_px"] for l in gt.get("lines", [])],
            [l.bbox_px for l in res.page_outcome.ocr_lines],
            iou_thresh=0.45,
        )
        if r is not None:
            det_r.append(r)
        if f1 is not None:
            det_f1.append(f1)
        c, _ = compute_cer_wer(gt.get("full_text", ""), res.page_outcome.text)
        if c is not None:
            lang_cer.setdefault(gt["lang"], []).append(c)

        norm_gt = normalize_text(gt.get("full_text", "")).replace(" ", "")
        norm_out = normalize_text(res.page_outcome.text).replace(" ", "")
        for ptok in gt.get("pii_tokens", []):
            val = normalize_text(ptok["value"]).replace(" ", "")
            if val and val in norm_gt:
                pii_tot += 1
                if val in norm_out:
                    pii_hits += 1

    focus_cer = {
        lg: round(statistics.mean(lang_cer[lg]), 3)
        for lg in FOCUS_LANGS
        if lg in lang_cer
    }
    all_cer_vals = [v for vs in lang_cer.values() for v in vs]
    return {
        "profile": cfg.profile_name,
        "pages": len(pages),
        "det_recall": round(statistics.mean(det_r), 3) if det_r else None,
        "det_f1": round(statistics.mean(det_f1), 3) if det_f1 else None,
        "mean_cer_all_pct": round(statistics.mean(all_cer_vals), 3) if all_cer_vals else None,
        "focus_lang_cer_pct": focus_cer,
        "pii_hits": pii_hits,
        "pii_total": pii_tot,
        "pii_recall_pct": round(100.0 * pii_hits / pii_tot, 3) if pii_tot else None,
        "coverage_counts": cov_counts,
        "warnings_total": warn_count,
        "multires_triggered": multires_trig,
        "tiles_total": tiles_tot,
        "alt_rescued": alt_rescued,
        "privacy_improved": priv_improved,
        "latency": summarize_latencies(lat_ms, warmup_ms=warmup_ms),
    }


def main() -> int:
    print("=== Stage 3 Independent Ablations & Stage 4 Profiles on val_v2/ (28.97 MB weights) ===", flush=True)
    ax_e, _ = AxialGridHead.from_tnet_bin(OPT_DIR / "axial_v2" / "tablenet_axial_E_keep_heads_proj.tnmx")
    eng = OcriaReferenceEngine(
        RAW_DIR,
        OcriaOptions(run_layout=True, dpi=200.0),
        providers=["CPUExecutionProvider"],
        model_overrides={"tablenet.onnx": OPT_DIR / "tablenet_v2" / "tablenet_E_attn_ffn_int8.onnx"},
        axial_head_override=ax_e,
    )
    pages = _select_ablation_subset(VAL_V2)
    print(f"Selected {len(pages)} val_v2 pages (disjoint from v1 test_final and v2 test_final_v2)", flush=True)

    # Independent 1-by-1 ablations (layout off during OCR-only ablations for apples-to-apples speed/attribution)
    base_raw = EnhancementConfig(profile_name="0_baseline_raw", run_layout=False, script_diagnostics=False)
    ablations = [
        base_raw,
        EnhancementConfig(profile_name="1_adaptive_multires", run_layout=False, adaptive_multires=True),
        EnhancementConfig(profile_name="2_overlapping_tiling", run_layout=False, overlapping_tiling=True),
        EnhancementConfig(profile_name="3_faint_small_thresh045", run_layout=False, enhanced_faint_small=True, det_thresh_override=0.45, det_min_score_override=0.50),
        EnhancementConfig(profile_name="4_rect_vert_pad_018", run_layout=False, improved_rectification_pad=True, rect_pad_v_frac=0.18),
        EnhancementConfig(profile_name="5_conf_aware_routing", run_layout=False, confidence_aware_routing=True),
        EnhancementConfig(profile_name="6_alt_rec_retry", run_layout=False, alternate_rec_retry=True),
        EnhancementConfig(profile_name="7_unicode_nfc_safe", run_layout=False, unicode_nfc_safe=True),
        EnhancementConfig(profile_name="8_privacy_sel_recovery", run_layout=False, privacy_selective_recovery=True),
    ]
    ablation_res: list[dict[str, Any]] = []
    for cfg in ablations:
        r = _eval_cfg(eng, VAL_V2, pages, cfg)
        ablation_res.append(r)
        print(
            f"  [ABL {cfg.profile_name:24s}] detR={r['det_recall']:6.2f} detF1={r['det_f1']:6.2f} "
            f"| CER={r['mean_cer_all_pct']:5.2f}% | te={r['focus_lang_cer_pct'].get('te')} kn={r['focus_lang_cer_pct'].get('kn')} "
            f"gu={r['focus_lang_cer_pct'].get('gu')} as={r['focus_lang_cer_pct'].get('as')} "
            f"| PII={r['pii_hits']}/{r['pii_total']} | resc={r['alt_rescued']} | med={r['latency']['median_ms']}ms",
            flush=True,
        )

    # Combined Stage 4 profiles using the EXACT same 28.97 MB weights
    print("\n=== Stage 4 Combined Profiles (FAST / ACCURATE / PRIVACY) ===", flush=True)
    profiles = [profile_fast(run_layout=False), profile_accurate(run_layout=True), profile_privacy(run_layout=False)]
    profile_res: dict[str, Any] = {}
    for cfg in profiles:
        r = _eval_cfg(eng, VAL_V2, pages, cfg)
        profile_res[cfg.profile_name] = r
        print(
            f"  [PROF {cfg.profile_name:10s}] detR={r['det_recall']:6.2f} detF1={r['det_f1']:6.2f} "
            f"| CER={r['mean_cer_all_pct']:5.2f}% | te={r['focus_lang_cer_pct'].get('te')} kn={r['focus_lang_cer_pct'].get('kn')} "
            f"gu={r['focus_lang_cer_pct'].get('gu')} as={r['focus_lang_cer_pct'].get('as')} "
            f"| PII={r['pii_hits']}/{r['pii_total']} | cov={r['coverage_counts']} | med={r['latency']['median_ms']}ms",
            flush=True,
        )

    out = {
        "schema_version": "stage3_4_ablation_and_profiles_v1",
        "dataset": "scratch/ocria_datasets_v2/val_v2",
        "weights_candidate": "28.97 MB (det FP32 + router FP32 + rec_latin/world QDQ + tablenet E_attn_ffn_int8 + TNMX E)",
        "pages_evaluated": len(pages),
        "independent_ablations": ablation_res,
        "profiles": profile_res,
    }
    out_path = EVAL_DIR / "stage3_4_accuracy_and_profiles_report.json"
    out_path.write_text(json.dumps(out, indent=2), encoding="utf-8")
    print(f"\nWrote Stage 3/4 report -> {out_path}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
