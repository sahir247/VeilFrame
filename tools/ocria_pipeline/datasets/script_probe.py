#!/usr/bin/env python3
"""Verify HarfBuzz font rendering and OCRia-nano-1.5 baseline across all target Indic/World scripts."""

from __future__ import annotations

import sys
from pathlib import Path

import numpy as np
import pymupdf

PIPELINE_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from golden_ref.engine import OcriaOptions, OcriaReferenceEngine


SAMPLES = [
    ("en_latin", "'Arial'", "latin", "Invoice Total $4,829.50 Due 2026-12-31"),
    ("hi_deva", "'Nirmala UI'", "world", "भारत सरकार पहचान पत्र संख्या 4829"),
    ("bn_beng", "'Nirmala UI'", "world", "পশ্চিমবঙ্গ সরকারি নথি সংখ্যা ১২৩৪"),
    ("as_beng", "'Nirmala UI'", "world", "অসমীয়া ডিজিটেল নথি পৰীক্ষা ২০২৬"),
    ("gu_gujr", "'Nirmala UI'", "world", "ગુજરાત સરકાર દસ્તાવેજ ક્રમાંક 5920"),
    ("pa_guru", "'Nirmala UI'", "world", "ਪੰਜਾਬ ਸਰਕਾਰੀ ਦਸਤਾਵੇਜ਼ ਨੰਬਰ 8472"),
    ("or_orya", "'Nirmala UI'", "world", "ଓଡ଼ିଆ ସରକାରୀ ଦଲିଲ ସଂଖ୍ୟା 3109"),
    ("ta_taml", "'Nirmala UI'", "world", "தமிழ்நாடு அரசு ஆவண எண் 6482"),
    ("te_telu", "'Nirmala UI'", "world", "తెలంగాణ ప్రభుత్వ పత్రం సంఖ్య 9514"),
    ("kn_knda", "'Nirmala UI'", "world", "ಕರ್ನಾಟಕ ಸರ್ಕಾರಿ ದಾಖಲೆ ಸಂಖ್ಯೆ 2763"),
    ("ml_mlym", "'Nirmala UI'", "world", "കേരള സർക്കാർ രേഖ നമ്പർ 1845"),
    ("th_thai", "'Tahoma'", "world", "เอกสารราชการไทย หมายเลข 2026"),
    ("ru_cyrl", "'Arial'", "world", "Документ номер 9042 проверка"),
    ("ar_arab", "'Tahoma'", "rtl", "اختبار المستند الرقمي 2026"),
    ("zh_hans", "'Microsoft YaHei'", "cjk", "文档智能识别测试 2026"),
]


def _cer(gt: str, pred: str) -> float:
    a = " ".join(gt.split())
    b = " ".join(pred.split())
    if not a:
        return 0.0 if not b else 1.0
    dp = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        prev = dp[0]
        dp[0] = i
        for j, cb in enumerate(b, 1):
            cur = dp[j]
            dp[j] = prev if ca == cb else 1 + min(prev, dp[j], dp[j - 1])
            prev = cur
    return dp[-1] / float(len(a))


def main() -> int:
    html = "<style>body{font-size:15pt;margin:0;}</style>" + "".join(
        f'<p style="font-family:{font};margin:5pt 0;">{text}</p>' for _, font, _, text in SAMPLES
    )
    out_pdf = REPO_ROOT / "scratch" / "ocria_eval" / "script_probe.pdf"
    out_pdf.parent.mkdir(parents=True, exist_ok=True)

    story = pymupdf.Story(html=html)
    w = pymupdf.DocumentWriter(str(out_pdf))
    dev = w.begin_page(pymupdf.Rect(0, 0, 760, 780))
    story.place(pymupdf.Rect(30, 20, 730, 760))
    story.draw(dev, pymupdf.Identity)
    w.end_page()
    w.close()

    with pymupdf.open(str(out_pdf)) as doc:
        pix = doc[0].get_pixmap(dpi=250, colorspace=pymupdf.csRGB, alpha=False)
        img = np.frombuffer(pix.samples, np.uint8).reshape(pix.height, pix.width, 3).copy()

    # Probe via recognizers directly on per-line rendered crops AND via full detector pipeline
    eng = OcriaReferenceEngine(
        REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0",
        OcriaOptions(run_layout=False, dpi=250.0),
        providers=["CPUExecutionProvider"],
    )
    out = eng.run_image(img, dpi=250.0)
    print(f"Detected {len(out.ocr_lines)} lines (expected {len(SAMPLES)}):")
    for idx, (lang, _, exp_grp, gt) in enumerate(SAMPLES):
        pred = out.ocr_lines[idx] if idx < len(out.ocr_lines) else None
        if pred is None:
            print(f"  {lang:8s} | MISSING")
        else:
            cer = _cer(gt, pred.text) * 100.0
            print(f"  {lang:8s} | [{pred.group:5s}/{exp_grp:5s} conf={pred.conf:.3f} CER={cer:5.2f}%] GT={gt} || PRED={pred.text}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
