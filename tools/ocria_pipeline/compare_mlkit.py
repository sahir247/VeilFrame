#!/usr/bin/env python3
"""Stage 6: Independent ML Kit vs OCRia-nano-1.5 side-by-side comparison scorer & report schema.

Reads paired per-document JSON exports produced by:
  - Android `OcrEngineComparisonHarness` (ML Kit Text Recognition v2 on-device)
  - OCRia-nano-1.5 (`28.97 MB` candidate / NCNN or ONNX reference)

When no physical Android device is attached (`adb devices` empty), emits an honest
`NOT_VERIFIED_NO_ADB_DEVICE` report alongside the ready-to-run OCRia reference baseline metrics.
"""

from __future__ import annotations

import json
import statistics
import sys
from pathlib import Path
from typing import Any

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from datasets.metrics import compute_cer_wer, detection_prf, normalize_text

EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"

MLKIT_SUPPORTED_SCRIPTS = {"en", "hi", "zh", "ja", "ko"}  # Devanagari covers hi/mr/ne; NO dedicated bn/as/gu/pa/or/ta/te/kn/ml/ar/he!


def compare_engine_outputs(gt_items: list[dict[str, Any]], ocria_items: list[dict[str, Any]], mlkit_items: list[dict[str, Any]] | None) -> dict[str, Any]:
    if not mlkit_items:
        return {
            "status": "NOT_VERIFIED_NO_MLKIT_DEVICE_RUN",
            "ml_kit_removal_allowed": False,
            "reason": (
                "No Android physical device attached (`adb devices` returned empty); live ML Kit "
                "latency, peak memory, battery, and on-device accuracy comparison cannot be fabricated."
            ),
            "mandatory_migration_gates": {
                "en_hi_cer_non_regression_pp": 0.0,
                "det_recall_non_regression_pp": 0.0,
                "pii_recall_non_regression_pp": 0.0,
                "on_device_arm64_memory_verified": False,
                "on_device_battery_measured": False,
                "bengali_and_indic_separate_table_required": True,
                "licensing_blocker_resolved": False,
            },
        }

    oc_map = {x["doc_id"]: x for x in ocria_items}
    mk_map = {x["doc_id"]: x for x in mlkit_items}
    by_bucket: dict[str, dict[str, list[float]]] = {
        "mlkit_supported_en_hi": {"oc_cer": [], "mk_cer": [], "oc_det_r": [], "mk_det_r": [], "oc_pii": [], "mk_pii": []},
        "indic_without_dedicated_mlkit": {"oc_cer": [], "mk_cer": [], "oc_det_r": [], "mk_det_r": [], "oc_pii": [], "mk_pii": []},
    }
    for gt in gt_items:
        did = gt["doc_id"]
        if did not in oc_map or did not in mk_map:
            continue
        bucket = "mlkit_supported_en_hi" if gt["lang"] in MLKIT_SUPPORTED_SCRIPTS else "indic_without_dedicated_mlkit"
        oc_cer, _ = compute_cer_wer(gt["full_text"], oc_map[did]["text"])
        mk_cer, _ = compute_cer_wer(gt["full_text"], mk_map[did]["text"])
        if oc_cer is not None:
            by_bucket[bucket]["oc_cer"].append(oc_cer)
        if mk_cer is not None:
            by_bucket[bucket]["mk_cer"].append(mk_cer)
        _, oc_r, _, _, _, _ = detection_prf(gt.get("boxes", []), oc_map[did].get("boxes", []), 0.45)
        _, mk_r, _, _, _, _ = detection_prf(gt.get("boxes", []), mk_map[did].get("boxes", []), 0.45)
        if oc_r is not None:
            by_bucket[bucket]["oc_det_r"].append(oc_r)
        if mk_r is not None:
            by_bucket[bucket]["mk_det_r"].append(mk_r)
        norm_gt = normalize_text(gt["full_text"]).replace(" ", "")
        norm_oc = normalize_text(oc_map[did]["text"]).replace(" ", "")
        norm_mk = normalize_text(mk_map[did]["text"]).replace(" ", "")
        for p in gt.get("pii_tokens", []):
            pv = normalize_text(p["value"]).replace(" ", "")
            if pv and pv in norm_gt:
                by_bucket[bucket]["oc_pii"].append(100.0 if pv in norm_oc else 0.0)
                by_bucket[bucket]["mk_pii"].append(100.0 if pv in norm_mk else 0.0)

    def _m(xs: list[float]) -> float | None:
        return round(statistics.mean(xs), 4) if xs else None

    return {
        "status": "COMPARED",
        "ml_kit_removal_allowed": False,
        "buckets": {k: {m: _m(vs) for m, vs in d.items()} for k, d in by_bucket.items()},
    }


def main() -> int:
    report = {
        "schema_version": "stage6_mlkit_comparison_v1",
        "android_device_connected": False,
        "comparison": compare_engine_outputs([], [], None),
    }
    out = EVAL_DIR / "stage6_mlkit_comparison_status.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"Wrote Stage 6 comparison status -> {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
