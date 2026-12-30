"""Regression tests for ONNX-spec QLinearSoftmax check and LiteParse CTC timestep slicing."""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

PIPELINE_DIR = Path(__file__).resolve().parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from eval_v4_p1 import _dec_ctc


def test_dec_ctc_slices_right_edge_bucket_padding() -> None:
    # Suppose scaled width lw=16, stride=4 -> valid timesteps = 4 (indices 0..3).
    # Indices 4..7 lie inside right-edge white bucket padding and hold hallucinated glyphs.
    charset = ["A", "B", "մ", "ি"]
    ids = [1, 0, 2, 0, 0, 3, 0, 4]
    assert _dec_ctc(ids, charset, scaled_w=16, stride=4) == "AB"
    # Without slicing, trailing padding hallucinations leak into the decoded output.
    assert _dec_ctc(ids, charset, scaled_w=None, stride=4) == "ABմি"


def test_dec_ctc_clamps_to_at_least_one_step_and_sequence_len() -> None:
    charset = ["X", "Y"]
    assert _dec_ctc([1, 2], charset, scaled_w=1, stride=4) == "X"
    assert _dec_ctc([1, 2], charset, scaled_w=400, stride=4) == "XY"


def test_minimal_qlinear_softmax_spec_fixture() -> None:
    pytest.importorskip("cv2")
    pytest.importorskip("onnx")
    pytest.importorskip("onnxruntime")
    from verify_qlinear_softmax_spec import verify_minimal_qlinear_softmax

    rep = verify_minimal_qlinear_softmax(out_json=None)
    # Minimal unfused fixture: ORT_ENABLE_ALL, ORT_DISABLE_ALL, and OpenCV 5.1.0 must agree identically.
    assert rep["ort_opt_vs_ort_noopt"] == 0
    assert rep["cv_vs_ort_opt"] == 0
    assert rep["cv_vs_ort_noopt"] == 0
