"""Unit tests for Phase 3 dataset splits and ground-truth evaluation metrics."""

from __future__ import annotations

import json
import sys
from pathlib import Path

PIPELINE_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PIPELINE_DIR.parents[1]
DATASETS_DIR = REPO_ROOT / "scratch" / "ocria_datasets"

if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from datasets.metrics import (
    STATUS_BLOCKED_BASELINE,
    STATUS_FAIL,
    STATUS_INCONCLUSIVE,
    STATUS_PASS,
    binary_prf,
    check_phase5_gates,
    compute_cer_wer,
    compute_reading_order_score,
    compute_teds,
    detection_prf,
    match_tables_geo_struct,
    multiclass_metrics,
)


def test_cer_wer_and_detection_metrics() -> None:
    cer, wer = compute_cer_wer("भारत सरकार 2026", "भारत सरकार 2026")
    assert cer == 0.0 and wer == 0.0
    cer2, wer2 = compute_cer_wer("abc def", "axc def")
    assert 10.0 < cer2 < 20.0 and 40.0 < wer2 < 60.0
    # Strict anti-optimism: empty GT and empty pred returns (None, None), NOT (0.0, 0.0)!
    assert compute_cer_wer("", "") == (None, None)

    p, r, f1, tp, fp, fn = detection_prf(
        [[0, 0, 100, 20], [0, 40, 100, 60]],
        [[1, 1, 99, 19], [0, 40, 100, 60]],
    )
    assert p == 100.0 and r == 100.0 and f1 == 100.0
    assert (tp, fp, fn) == (2, 0, 0)
    # Empty GT and empty pred must NOT return 100.0!
    assert detection_prf([], []) == (None, None, None, 0, 0, 0)
    # Extra FP boxes with empty GT penalize precision/F1 to 0.0
    p_fp, r_fp, f1_fp, tp_fp, fp_fp, fn_fp = detection_prf([], [[0, 0, 10, 10]])
    assert p_fp == 0.0 and r_fp is None and f1_fp == 0.0 and fp_fp == 1


def test_teds_table_matching_and_strict_gates() -> None:
    gt = '<table><tr><th>A</th><th colspan="2">B</th></tr><tr><td>1</td><td>2</td><td>3</td></tr></table>'
    assert compute_teds(gt, gt) == 100.0
    bad = '<table><tr><th>A</th><th>B</th></tr><tr><td>1</td><td>2</td></tr></table>'
    assert compute_teds(gt, bad) < 85.0
    ro = compute_reading_order_score(["Header One", "Body Paragraph"], ["Header One", "Body Paragraph"])
    assert ro == 100.0
    assert compute_reading_order_score(["Only One Block"], ["Only One Block"]) is None

    # Geometry+structure matching penalizes extra FP table!
    m_fp = match_tables_geo_struct(
        gt_tables=[{"html": gt, "bbox_pt": [10, 10, 200, 100]}],
        pred_tables=[
            {"html": gt, "bbox_pt": [10, 10, 200, 100]},
            {"html": bad, "bbox_pt": [10, 140, 200, 220]},
        ],
    )
    assert m_fp["tp"] == 1 and m_fp["fp"] == 1 and m_fp["fn"] == 0
    assert m_fp["penalized_denom"] == 2
    assert m_fp["penalized_teds_sum"] / m_fp["penalized_denom"] == 50.0

    # Binary & multiclass metrics refuse optimistic 100% on empty inputs
    assert binary_prf([], [])["status"] == STATUS_INCONCLUSIVE
    assert binary_prf([False, False], [False, False])["f1_0_100"] is None
    assert multiclass_metrics([], [])["status"] == STATUS_INCONCLUSIVE

    base = {
        "status": STATUS_PASS,
        "evaluation_ok": True,
        "nan_inf_count": 0,
        "crash_count": 0,
        "det_f1": 95.0,
        "router_acc_pct": 99.0,
        "teds": 96.0,
        "struct_teds": 98.0,
        "false_positive_tables": 0,
        "reading_order": 97.0,
        "pii_recall_pct": 99.0,
        "per_language": {"en": {"cer_pct": 0.5, "wer_pct": 1.2}, "hi": {"cer_pct": 1.1, "wer_pct": 2.4}, "bn": {"cer_pct": 2.0, "wer_pct": 4.0}},
    }
    good = {**base, "per_language": {"en": {"cer_pct": 0.55, "wer_pct": 1.3}, "hi": {"cer_pct": 1.15, "wer_pct": 2.5}, "bn": {"cer_pct": 2.05, "wer_pct": 4.1}}}
    assert check_phase5_gates(base, good)["passed"]

    # Bengali/Hindi regression must FAIL independently even if aggregate looks fine
    bad_hi = {**base, "per_language": {"en": {"cer_pct": 0.5, "wer_pct": 1.2}, "hi": {"cer_pct": 1.35, "wer_pct": 2.4}, "bn": {"cer_pct": 2.0, "wer_pct": 4.0}}}
    res = check_phase5_gates(base, bad_hi)
    assert res["status"] == STATUS_FAIL and not res["passed"]
    assert res["worst_language"] == "hi"

    # Missing language must FAIL
    missing_bn = {**base, "per_language": {"en": {"cer_pct": 0.5, "wer_pct": 1.2}, "hi": {"cer_pct": 1.1, "wer_pct": 2.4}}}
    assert check_phase5_gates(base, missing_bn)["status"] == STATUS_FAIL

    # Extra FP table must FAIL
    extra_fp = {**base, "false_positive_tables": 1}
    assert check_phase5_gates(base, extra_fp)["status"] == STATUS_FAIL

    # Missing required metric -> INCONCLUSIVE (never PASS)
    inconc = check_phase5_gates(base, {**base, "teds": None}, required_metrics=["teds"])
    assert inconc["status"] == STATUS_INCONCLUSIVE and not inconc["passed"]

    # Failed baseline -> BLOCKED_BASELINE_FAILED
    blocked = check_phase5_gates({"status": STATUS_FAIL, "evaluation_ok": False, "error": "boom"}, good)
    assert blocked["status"] == STATUS_BLOCKED_BASELINE and not blocked["passed"]

    # PII drop -> FAIL (0.0 pp max allowed)
    pii_drop = {**base, "pii_recall_pct": 98.5}
    assert check_phase5_gates(base, pii_drop)["status"] == STATUS_FAIL


def test_disjoint_dataset_splits_and_counts() -> None:
    if not (DATASETS_DIR / "dataset_summary.json").is_file():
        return
    summary = json.loads((DATASETS_DIR / "dataset_summary.json").read_text(encoding="utf-8"))
    assert summary["splits"]["calibration"]["pages"] >= 120
    assert summary["splits"]["opt_val"]["pages"] >= 200
    assert summary["splits"]["test_final"]["pages"] >= 1000

    # Enforce zero text/page-id leakage across calibration, opt_val, and test_final
    seen_ids: set[str] = set()
    for split in ("calibration", "opt_val", "test_final"):
        man = json.loads((DATASETS_DIR / split / "manifest.json").read_text(encoding="utf-8"))
        for p in man["pages"]:
            assert p["page_id"] not in seen_ids
            seen_ids.add(p["page_id"])
