"""Regression tests for Stage 3/4 PII preservation guard during Latin -> World retries."""

from __future__ import annotations

import sys
from pathlib import Path

PIPELINE_DIR = Path(__file__).resolve().parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from golden_ref.profiles import (
    HypothesisEntry,
    collect_pii_across_hypotheses,
    extract_protected_ascii_pii,
    preserves_protected_ascii_pii,
)


def test_pan_four_digit_token_is_protected() -> None:
    toks = extract_protected_ascii_pii("Tax Ref: XMGJQ6295C")
    assert "XMGJQ6295C" in toks
    # World recognizer drops trailing characters -> MUST block swap
    assert not preserves_protected_ascii_pii("Tax Ref: XMGJQ6295C", "करRef: XMGJQ629", 0.99, 0.80)
    # World recognizer preserves exact PAN -> MAY swap
    assert preserves_protected_ascii_pii("XMGJQ6295C", "कर संदर्भ XMGJQ6295C", 0.92, 0.80)


def test_email_gstin_ifsc_and_digit_runs_protected() -> None:
    assert not preserves_protected_ascii_pii(
        "billing.513@kestrel-22.org", "billing@kestrel.org", 0.99, 0.80
    )
    assert not preserves_protected_ascii_pii("IFSC: HDFC0001234", "IFSC: HDFC00012", 0.99, 0.70)
    assert not preserves_protected_ascii_pii("GST: 27AAPFU0939F1ZV", "GST: 27AAPFU", 0.99, 0.70)
    assert not preserves_protected_ascii_pii("ID: 5242 4808 9124", "ID: 5242 4808", 0.99, 0.70)
    assert preserves_protected_ascii_pii("59", "ગુજરાતી 5920", 0.95, 0.82)


def test_multi_hypothesis_union_recovers_pii_dropped_by_winner() -> None:
    line0 = [
        HypothesisEntry(text="Contact: billing.901@kestrel-65.org", conf=0.81, source="primary_latin"),
        HypothesisEntry(text="Contact: biling.901@kestrel-65.org", conf=0.92, source="alt_world"),
    ]
    line1 = [
        HypothesisEntry(text="Ref: 7645 4104 8688 | RMXYM9898Y", conf=0.79, source="primary_latin"),
        HypothesisEntry(text="Ref: 7645 4104 8688 | RMXY9898Y", conf=0.91, source="alt_world"),
    ]
    found = collect_pii_across_hypotheses([line0, line1])
    toks = {f["token"] for f in found}
    assert "billing.901@kestrel-65.org" in toks
    assert "RMXYM9898Y" in toks
    assert "764541048688" in toks
