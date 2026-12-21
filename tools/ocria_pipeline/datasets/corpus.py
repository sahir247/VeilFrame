#!/usr/bin/env python3
"""Deterministic multi-script, multi-genre benchmark & calibration corpus generator.

Creates three strictly disjoint dataset splits inside gitignored `scratch/ocria_datasets/`:
  - `calibration` (default 128 pages + 256 standalone script line crops)
  - `opt_val`     (default 240 pages + 480 standalone script line crops)
  - `test_final`  (default 1,040 untouched pages + 1,140 standalone script line crops)
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import random
from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import pymupdf

REPO_ROOT = Path(__file__).resolve().parents[3]
DEFAULT_OUT_ROOT = REPO_ROOT / "scratch" / "ocria_datasets"

# Verified Windows HarfBuzz fonts mapped to each script family
SCRIPT_FONTS = {
    "en": "'Arial', sans-serif",
    "hi": "'Nirmala UI', sans-serif",
    "bn": "'Nirmala UI', sans-serif",
    "as": "'Nirmala UI', sans-serif",
    "gu": "'Nirmala UI', sans-serif",
    "pa": "'Nirmala UI', sans-serif",
    "or": "'Nirmala UI', sans-serif",
    "ta": "'Nirmala UI', sans-serif",
    "te": "'Nirmala UI', sans-serif",
    "kn": "'Nirmala UI', sans-serif",
    "ml": "'Nirmala UI', sans-serif",
    "th": "'Tahoma', sans-serif",
    "ru": "'Arial', sans-serif",
    "el": "'Arial', sans-serif",
    "ar": "'Tahoma', sans-serif",
    "he": "'Arial', sans-serif",
    "zh": "'Microsoft YaHei', sans-serif",
    "ja": "'Yu Gothic', sans-serif",
    "ko": "'Malgun Gothic', sans-serif",
}

EXPECTED_ROUTER_GROUP = {
    "en": "latin",
    "hi": "world",
    "bn": "world",
    "as": "world",
    "gu": "world",
    "pa": "world",
    "or": "world",
    "ta": "world",
    "te": "world",
    "kn": "world",
    "ml": "world",
    "th": "world",
    "ru": "latin",
    "el": "latin",
    "ar": "rtl",
    "he": "rtl",
    "zh": "cjk",
    "ja": "cjk",
    "ko": "cjk",
}

INDIC_PHRASES = {
    "hi": [
        "भारत सरकार पहचान पत्र पंजीकरण आवेदन",
        "ग्राहक का नाम: राजेश कुमार शर्मा",
        "मासिक आय विवरण एवं कर भुगतान रसीद",
        "कार्यालय पता: नई दिल्ली पिन कोड 110001",
    ],
    "bn": [
        "পশ্চিমবঙ্গ পৌর কর আদায় রসিদ",
        "আবেদনকারীর নাম: অনির্বাণ চট্টোপাধ্যায়",
        "ডিজিটাল নথি যাচাইকরণ সংখ্যা ২০২৬",
        "ঠিকানা: বিধাননগর কলকাতা পিন ৭০০০৯১",
    ],
    "as": [
        "অসম চৰকাৰ ডিজিটেল নথি পৰীক্ষা কেন্দ্ৰ",
        "আবেদনকাৰীৰ নাম: ভাস্কৰ জ্যোতি বৰুৱা",
        "মাহিলী হিচাপ তালিকা আৰু ৰচিদ নং ৪৮২১",
        "কাৰ্যালয় ঠিকনা: গুৱাহাটী পিন ৭৮১০০১",
    ],
    "gu": [
        "ગુજરાત સરકાર નાગરિક નોંધણી પ્રમાણપત્ર",
        "અરજદારનું નામ: પાર્થ મહેન્દ્રભાઈ પટેલ",
        "માસિક હિસાબ અને ચુકવણી વિગત 2026",
        "સરનામું: ગાંધીનગર પિન કોડ 382010",
    ],
    "pa": [
        "ਪੰਜਾਬ ਸਰਕਾਰ ਨਾਗਰਿਕ ਸੇਵਾ ਕੇਂਦਰ ਰਸੀਦ",
        "ਬਿਨੈਕਾਰ ਦਾ ਨਾਮ: ਹਰਪ੍ਰੀਤ ਸਿੰਘ ਗਿੱਲ",
        "ਮਾਸਿਕ ਖਾਤਾ ਵੇਰਵਾ ਅਤੇ ਭੁਗਤਾਨ 2026",
        "ਪਤਾ: ਚੰਡੀਗੜ੍ਹ ਪਿੰਨ ਕੋਡ 160017",
    ],
    "or": [
        "ଓଡ଼ିଆ ସରକାରୀ ନାଗରିକ ପଞ୍ଜୀକରଣ ପ୍ରମାଣପତ୍ର",
        "ଆବେଦନକାରୀଙ୍କ ନାମ: ସୁବ୍ରତ କୁମାର ମହାନ୍ତି",
        "ମାସିକ ଦେୟ ବିବରଣୀ ଏବଂ ରସିଦ ସଂଖ୍ୟା 3109",
        "ଠିକଣା: ଭୁବନେଶ୍ୱର ପିନ କୋଡ 751001",
    ],
    "ta": [
        "தமிழ்நாடு அரசு ஆவண பதிவு சான்றிதழ்",
        "விண்ணப்பதாரர் பெயர்: கதிரவன் சுந்தரம்",
        "மாதாந்திர கட்டண விவரம் மற்றும் ரசீது 2026",
        "முகவரி: சென்னை அஞ்சல் குறியீடு 600001",
    ],
    "te": [
        "తెలంగాణ ప్రభుత్వ పౌర నమోదు ధృవీకరణ పత్రం",
        "దరఖాస్తుదారు పేరు: శ్రీనివాస రావు గారు",
        "నెలవారీ బిల్లు మరియు చెల్లింపు వివరాలు 2026",
        "చిరునామా: హైదరాబాద్ పిన్ కోడ్ 500001",
    ],
    "kn": [
        "ಕರ್ನಾಟಕ ಸರ್ಕಾರ ನಾಗರಿಕ ದಾಖಲೆ ಪ್ರಮಾಣಪತ್ರ",
        "ಅರ್ಜಿದಾರರ ಹೆಸರು: ವಿಕ್ರಮ್ ಆನಂದ್ ಕುಲಕರ್ಣಿ",
        "ಮಾಸಿಕ ಪಾವತಿ ವಿವರ ಮತ್ತು ರಶೀದಿ ಸಂಖ್ಯೆ 2763",
        "ವಿಳାସ: ಬೆಂಗಳೂರು ಪಿನ್ ಕೋಡ್ 560001",
    ],
    "ml": [
        "കേരള സർക്കാർ ഡിജിറ്റൽ രേഖ പരിശോധന",
        "അപേക്ഷകന്റെ പേര്: അരുൺ കുമാർ നായർ",
        "പ്രതിമാസ ബിൽ തുകയും രസീത് നമ്പറും 1845",
        "വിലാസം: തിരുവനന്തപുരം പിൻ കോഡ് 695001",
    ],
    "th": [
        "แบบฟอร์มลงทะเบียนเอกสารราชการไทย ประจำปี 2026",
        "ชื่อผู้ยื่นคำขอ: สมชาย วัฒนากูล แผนกบัญชี",
        "รายละเอียดการชำระเงินค่าธรรมเนียมรวมทั้งสิ้น",
    ],
    "ru": [
        "Свидетельство о регистрации документа от 2026",
        "Заявитель: Алексей Петрович Соколов",
        "Итоговая сумма к оплате по счету руб.",
    ],
    "el": [
        "Επίσημο Πιστοποιητικό Ψηφιακού Εγγράφου 2026",
        "Όνομα Αιτούντος: Νικόλαος Παπαδόπουλος",
        "Συνολικό Ποσό Πληρωμής Τιμολογίου",
    ],
    "ar": [
        "شهادة تسجيل المستند الرقمي الرسمي لعام 2026",
        "اسم مقدم الطلب: طارق عبد الرحمن المنصور",
        "إجمالي المبلغ المستحق للدفع وفق الفاتورة",
    ],
    "he": [
        "אישור רישום מסמך דיגיטלי רשמי לשנת 2026",
        "שם המבקש: דניאל אברהם לוי",
        "סכום סופי לתשלום בחשבונית המס",
    ],
    "zh": [
        "企业数字化文档识别与审核报告 2026",
        "客户名称：上海智云科技有限公司",
        "本期应缴金额合计人民币元整",
    ],
    "ja": [
        "デジタル文書解析および検証報告書 2026",
        "申請者名：佐藤 健太 株式会社東京システム",
        "請求合計金額および消費税明細表",
    ],
    "ko": [
        "디지털 문서 인식 및 무결성 검증 보고서 2026",
        "신청인 성명: 김민수 한국데이터연구소",
        "총 청구 금액 및 세부 결제 내역서",
    ],
}

SAMPLE_VENDORS = [
    "Apex Cloud Technologies", "Meridian BioLabs", "Veritas Financial Systems",
    "Solstice Energy Corp", "Vanguard Logistics Group", "Northstar Semiconductors",
    "Horizon Precision Tools", "Cobalt Medical Instruments", "Silverline Freight Ltd",
]
SAMPLE_ITEMS = [
    ("Document Intelligence Engine", "API seat license with offline audit"),
    ("Encrypted Archive Storage", "Annual encrypted volume retention"),
    ("Tensor Inference Node", "Dedicated batch compute acceleration"),
    ("Compliance Security Review", "Independent verification protocol"),
    ("Cloud Storage Snapshot", "Compressed immutable object store"),
    ("Hardware Kernel Driver", "Native ARM64 accelerator pipeline"),
]


def _stable_id(s: str) -> int:
    return int(hashlib.sha256(s.encode("utf-8")).hexdigest()[:8], 16)


def _rng_for(split: str, salt: int) -> random.Random:
    seed_hex = hashlib.sha256(f"{split}::{salt}".encode("utf-8")).hexdigest()[:16]
    return random.Random(int(seed_hex, 16))


def _esc(s: str) -> str:
    return (
        s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
    )


def _synth_pii(rng: random.Random) -> list[dict[str, str]]:
    aadhaar = f"{rng.randint(2000, 9999)} {rng.randint(1000, 9999)} {rng.randint(1000, 9999)}"
    pan = "".join(rng.choices("ABCDEFGHJKLMNPQRSTUVWXYZ", k=5)) + f"{rng.randint(1000, 9999)}" + rng.choice("ABCDEFGHJKLMNPQRSTUVWXYZ")
    phone = f"+1-555-{rng.randint(100, 999)}-{rng.randint(1000, 9999)}"
    email = f"audit{rng.randint(100, 999)}@veiltest{rng.randint(10, 99)}.example"
    return [
        {"kind": "AADHAAR", "value": aadhaar},
        {"kind": "PAN", "value": pan},
        {"kind": "PHONE", "value": phone},
        {"kind": "EMAIL", "value": email},
    ]


def _render_html_page(
    html_body: str,
    css: str,
    width_pt: float,
    height_pt: float,
    dpi: float,
    extract_native_boxes: bool = True,
) -> tuple[np.ndarray, list[dict[str, Any]], bytes | None]:
    """Render HTML Story via PyMuPDF HarfBuzz and return `(rgb_uint8, line_boxes_px, pdf_bytes)`."""
    import io

    full_html = f"<style>{css}</style><body>{html_body}</body>"
    story = pymupdf.Story(html=full_html)
    bio = io.BytesIO()
    writer = pymupdf.DocumentWriter(bio)
    dev = writer.begin_page(pymupdf.Rect(0, 0, width_pt, height_pt))
    story.place(pymupdf.Rect(34, 30, width_pt - 34, height_pt - 30))
    story.draw(dev, pymupdf.Identity)
    writer.end_page()
    writer.close()
    pdf_bytes = bio.getvalue()

    scale = dpi / 72.0
    line_boxes: list[dict[str, Any]] = []
    with pymupdf.open(stream=pdf_bytes, filetype="pdf") as pdf:
        page = pdf[0]
        pix = page.get_pixmap(matrix=pymupdf.Matrix(scale, scale), colorspace=pymupdf.csRGB, alpha=False)
        img = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width, 3).copy()
        if extract_native_boxes:
            tdict = page.get_text("dict")
            for blk in tdict.get("blocks", []):
                if blk.get("type") != 0:
                    continue
                for line in blk.get("lines", []):
                    ltxt = "".join(sp.get("text", "") for sp in line.get("spans", [])).strip()
                    if not ltxt:
                        continue
                    bx = line["bbox"]
                    line_boxes.append({
                        "text": ltxt,
                        "bbox_px": [bx[0] * scale, bx[1] * scale, bx[2] * scale, bx[3] * scale],
                    })
    return img, line_boxes, pdf_bytes


def _apply_degradation(
    img: np.ndarray,
    line_boxes: list[dict[str, Any]],
    mode: str,
    rng: random.Random,
) -> tuple[np.ndarray, list[dict[str, Any]], bool]:
    """Apply photometric/geometric degradation while transforming ground-truth boxes."""
    h, w = img.shape[:2]
    flipped_180 = False
    boxes_out = [dict(b, bbox_px=list(b["bbox_px"])) for b in line_boxes]

    if mode == "clean":
        return img, boxes_out, False

    if mode == "rot180":
        rot = np.ascontiguousarray(np.rot90(img, 2))
        for b in boxes_out:
            x0, y0, x1, y1 = b["bbox_px"]
            b["bbox_px"] = [float(w) - x1, float(h) - y1, float(w) - x0, float(h) - y0]
        return rot, boxes_out, True

    if mode == "rot90":
        rot = np.ascontiguousarray(cv2.rotate(img, cv2.ROTATE_90_CLOCKWISE))
        for b in boxes_out:
            x0, y0, x1, y1 = b["bbox_px"]
            b["bbox_px"] = [float(h) - y1, x0, float(h) - y0, x1]
        return rot, boxes_out, False

    out = img.astype(np.float32)
    # 1) Optional skew/affine warp
    if mode in ("skew_blur", "lowres_phone"):
        angle = rng.choice([-1.0, 1.0]) * rng.uniform(2.0, 6.2)
        mat = cv2.getRotationMatrix2D((w * 0.5, h * 0.5), angle, 1.0)
        warped = cv2.warpAffine(img, mat, (w, h), flags=cv2.INTER_LINEAR, borderValue=(255, 255, 255))
        out = warped.astype(np.float32)
        for b in boxes_out:
            x0, y0, x1, y1 = b["bbox_px"]
            corners = np.array([[x0, y0, 1.0], [x1, y0, 1.0], [x1, y1, 1.0], [x0, y1, 1.0]], dtype=np.float64)
            tc = (mat @ corners.T).T
            b["bbox_px"] = [
                float(max(0.0, np.min(tc[:, 0]))),
                float(max(0.0, np.min(tc[:, 1]))),
                float(min(float(w), np.max(tc[:, 0]))),
                float(min(float(h), np.max(tc[:, 1]))),
            ]

    # 2) Directional illumination / shadow gradient
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    gx = rng.uniform(-0.14, 0.14)
    gy = rng.uniform(-0.12, 0.12)
    shade = 1.0 - 0.12 + gx * (xx / max(w, 1) - 0.5) + gy * (yy / max(h, 1) - 0.5)
    out = np.clip(out * np.clip(shade[:, :, None], 0.72, 1.05), 0, 255).astype(np.uint8)

    # 3) Optical blur / motion blur + sensor noise
    if mode in ("skew_blur", "lowres_phone"):
        k = rng.choice([3, 3, 5])
        out = cv2.GaussianBlur(out, (k, k), rng.uniform(0.65, 1.15))

    # 4) Low-res downscale + JPEG artifacts
    if mode == "lowres_phone":
        s = rng.uniform(0.72, 0.85)
        nw = max(int(round(w * s)), 320)
        nh = max(int(round(h * s)), 320)
        small = cv2.resize(out, (nw, nh), interpolation=cv2.INTER_AREA)
        out = cv2.resize(small, (w, h), interpolation=cv2.INTER_LINEAR)
        ok, enc = cv2.imencode(".jpg", out, [cv2.IMWRITE_JPEG_QUALITY, rng.randint(44, 58)])
        if ok:
            out = cv2.imdecode(enc, cv2.IMREAD_COLOR)

    return out, boxes_out, flipped_180


def _build_scenario_spec(split: str, idx: int, scenario: str) -> dict[str, Any]:
    rng = _rng_for(split, idx * 97 + _stable_id(scenario) % 10000)
    pii = _synth_pii(rng)
    vendor = rng.choice(SAMPLE_VENDORS)
    inv_no = f"VF-{rng.randint(2024, 2027)}-{10000 + idx}"

    tables_gt: list[dict[str, Any]] = []
    blocks_gt: list[dict[str, str]] = []
    degrad = "clean"
    lang = "en"
    dpi = 190.0
    width_pt, height_pt = 612.0, 792.0
    css = (
        "body{font-family:'Arial',sans-serif;font-size:11pt;color:#111;margin:0;line-height:1.35;}"
        "h1{font-size:16pt;margin:0 0 6pt 0;} h2{font-size:12.5pt;margin:10pt 0 4pt 0;}"
        "p{margin:3pt 0;} table{width:100%;border-collapse:collapse;margin:8pt 0;font-size:10pt;}"
        "th,td{padding:4pt 6pt;text-align:left;} ul{margin:4pt 0 4pt 16pt;}"
    )

    if scenario in ("en_invoice_bordered", "lowres_phone_invoice", "skew_blur_invoice", "rot180_invoice"):
        if scenario == "lowres_phone_invoice":
            degrad = "lowres_phone"
        elif scenario == "skew_blur_invoice":
            degrad = "skew_blur"
        elif scenario == "rot180_invoice":
            degrad = "rot180"
        css += "table,th,td{border:1pt solid #222;}"
        n_items = rng.randint(3, 5)
        picked = [rng.choice(SAMPLE_ITEMS) for _ in range(n_items)]
        rows_html = ["<tr><th>Item</th><th>Qty</th><th>Rate</th><th>Amount</th></tr>"]
        gt_cells = [
            {"r0": 0, "c0": 0, "r1": 0, "c1": 0, "text": "Item", "is_header": True},
            {"r0": 0, "c0": 1, "r1": 0, "c1": 1, "text": "Qty", "is_header": True},
            {"r0": 0, "c0": 2, "r1": 0, "c1": 2, "text": "Rate", "is_header": True},
            {"r0": 0, "c0": 3, "r1": 0, "c1": 3, "text": "Amount", "is_header": True},
        ]
        total = 0.0
        for r_i, (nm, _) in enumerate(picked, start=1):
            q = rng.randint(1, 9)
            rate = rng.choice([45.0, 120.0, 250.0, 310.5])
            amt = q * rate
            total += amt
            row_vals = [nm, str(q), f"${rate:,.2f}", f"${amt:,.2f}"]
            rows_html.append("<tr>" + "".join(f"<td>{_esc(v)}</td>" for v in row_vals) + "</tr>")
            for c_i, v in enumerate(row_vals):
                gt_cells.append({"r0": r_i, "c0": c_i, "r1": r_i, "c1": c_i, "text": v, "is_header": False})
        t_html = "<table>\n" + "\n".join(rows_html) + "\n</table>"
        tables_gt.append({"n_rows": n_items + 1, "n_cols": 4, "head_rows": [0], "html": t_html, "cells": gt_cells})

        title = f"{vendor} Invoice {inv_no}"
        meta = f"Email: {pii[3]['value']} | Phone: {pii[2]['value']}"
        footer = f"PAN: {pii[1]['value']} | Net Payable: ${total:,.2f} USD"
        body = f"<h1>{_esc(title)}</h1><p>{_esc(meta)}</p>{t_html}<p>{_esc(footer)}</p>"
        blocks_gt = [{"class_name": "Title", "text": title}, {"class_name": "Text", "text": meta}, {"class_name": "Table", "text": "Item Qty Rate"}, {"class_name": "Text", "text": footer}]

    elif scenario == "en_marksheet_merged":
        css += "table,th,td{border:1pt solid #222;text-align:center;}"
        t_html = (
            "<table>\n"
            '<tr><th rowspan="2">Subject</th><th colspan="2">Assessment</th><th rowspan="2">Grade</th></tr>\n'
            "<tr><th>Theory</th><th>Practical</th></tr>\n"
            f"<tr><td>Mathematics</td><td>{rng.randint(70,95)}</td><td>{rng.randint(20,30)}</td><td>A</td></tr>\n"
            f"<tr><td>Computer Science</td><td>{rng.randint(70,95)}</td><td>{rng.randint(20,30)}</td><td>A+</td></tr>\n"
            f"<tr><td>Physics Lab</td><td>{rng.randint(65,90)}</td><td>{rng.randint(20,30)}</td><td>A</td></tr>\n"
            "</table>"
        )
        tables_gt.append({"n_rows": 5, "n_cols": 4, "head_rows": [0, 1], "html": t_html, "cells": []})
        hdr = f"University Academic Transcript {inv_no}"
        stu = f"Candidate ID: {pii[1]['value']} | Contact: {pii[2]['value']}"
        body = f"<h1>{_esc(hdr)}</h1><p>{_esc(stu)}</p>{t_html}<p>Status: Verified Transcript</p>"
        blocks_gt = [{"class_name": "Title", "text": hdr}, {"class_name": "Text", "text": stu}, {"class_name": "Table", "text": "Subject Assessment Grade"}]

    elif scenario in ("en_borderless_financial", "en_bank_statement"):
        is_ruled = scenario == "en_bank_statement"
        if is_ruled:
            css += "table{border-top:1.5pt solid #000;border-bottom:1.5pt solid #000;} th{border-bottom:1pt solid #000;}"
        rows = [("Date", "Transaction", "Debit", "Balance")]
        bal = 14500.0
        for m in range(rng.randint(4, 6)):
            deb = rng.choice([125.0, 412.5, 89.25, 310.0])
            bal -= deb
            rows.append((f"2026-11-{10+m}", f"Transfer Ref {rng.randint(100,999)}", f"{deb:.2f}", f"{bal:,.2f}"))
        r_html = ["<tr>" + "".join(f"<th>{_esc(c)}</th>" for c in rows[0]) + "</tr>"]
        for r in rows[1:]:
            r_html.append("<tr>" + "".join(f"<td>{_esc(c)}</td>" for c in r) + "</tr>")
        t_html = "<table>\n" + "\n".join(r_html) + "\n</table>"
        tables_gt.append({"n_rows": len(rows), "n_cols": 4, "head_rows": [0], "html": t_html, "cells": []})
        title = f"{vendor} Ledger Summary {inv_no}"
        acct = f"Account Ref: {pii[0]['value']} | Email: {pii[3]['value']}"
        body = f"<h1>{_esc(title)}</h1><p>{_esc(acct)}</p>{t_html}"
        blocks_gt = [{"class_name": "Title", "text": title}, {"class_name": "Text", "text": acct}, {"class_name": "Table", "text": "Date Transaction Debit Balance"}]

    elif scenario == "en_multiline_table":
        css += "table,th,td{border:1pt solid #222;vertical-align:top;}"
        t_html = (
            "<table>\n"
            "<tr><th>Module</th><th>Technical Description</th><th>Status</th></tr>\n"
            "<tr><td>Detector Pipeline</td><td>RepVGG segmentation network for multi-scale text lines</td><td>Active</td></tr>\n"
            "<tr><td>Layout Solver</td><td>Axial self-attention table reconstruction with merged cells</td><td>Verified</td></tr>\n"
            "</table>"
        )
        tables_gt.append({"n_rows": 3, "n_cols": 3, "head_rows": [0], "html": t_html, "cells": []})
        body = f"<h1>Engineering Matrix {inv_no}</h1><p>Lead: {pii[3]['value']}</p>{t_html}"
        blocks_gt = [{"class_name": "Title", "text": f"Engineering Matrix {inv_no}"}, {"class_name": "Table", "text": "Module Technical Description Status"}]

    elif scenario in ("en_multicol_reading", "en_dense_small"):
        is_dense = scenario == "en_dense_small"
        fs = "8pt" if is_dense else "10.5pt"
        css += f"body{{font-size:{fs};}} .cols{{display:flex;gap:18pt;}} .col{{flex:1;}}"
        title = f"Annual Security Bulletin {inv_no}"
        h_left = "1. Threat Overview"
        p_left = f"Private user documents contain phone {pii[2]['value']} and tax identifier {pii[1]['value']} requiring on-device redaction before sharing."
        h_right = "2. Runtime Controls"
        p_right = f"Offline verification operates at {pii[3]['value']} without remote network telemetry or cloud persistence."
        body = (
            f"<h1>{_esc(title)}</h1>"
            f"<div class='cols'><div class='col'><h2>{h_left}</h2><p>{_esc(p_left)}</p></div>"
            f"<div class='col'><h2>{h_right}</h2><p>{_esc(p_right)}</p></div></div>"
        )
        if is_dense:
            css += "table,th,td{border:0.8pt solid #333;font-size:8pt;padding:2pt 4pt;}"
            extra_t = (
                "<table>\n<tr><th>Metric</th><th>Baseline</th><th>Target</th><th>Delta</th></tr>\n"
                + "\n".join(
                    f"<tr><td>Benchmark {k}</td><td>{95+k}.{k}%</td><td>{95+k}.{k}%</td><td>0.00%</td></tr>"
                    for k in range(1, 5)
                )
                + "\n</table>"
            )
            body += extra_t
            tables_gt.append({"n_rows": 5, "n_cols": 4, "head_rows": [0], "html": extra_t, "cells": []})
        blocks_gt = [
            {"class_name": "Title", "text": title},
            {"class_name": "Heading", "text": h_left},
            {"class_name": "Text", "text": p_left},
            {"class_name": "Heading", "text": h_right},
            {"class_name": "Text", "text": p_right},
        ]

    elif scenario in (
        "hi", "bn", "as", "gu", "pa", "or", "ta", "te", "kn", "ml",
        "th", "ru", "el", "ar", "he", "zh", "ja", "ko", "mixed_indic_en",
    ):
        dpi = 250.0
        if scenario == "mixed_indic_en":
            sub_lang = rng.choice(["hi", "bn", "ta", "gu", "te", "ml"])
            lang = f"mixed_{sub_lang}_en"
            font_sub = SCRIPT_FONTS[sub_lang]
            phrases = INDIC_PHRASES[sub_lang]
            t_html = (
                "<table>\n"
                "<tr><th>Field</th><th>Details</th></tr>\n"
                f"<tr><td>Document ID</td><td>{inv_no}</td></tr>\n"
                f"<tr><td>Applicant Ref</td><td>{pii[0]['value']}</td></tr>\n"
                f"<tr><td>Email</td><td>{pii[3]['value']}</td></tr>\n"
                "</table>"
            )
            css += "table,th,td{border:1pt solid #222;}"
            body = (
                f"<h1>Bilingual KYC Verification {inv_no}</h1>"
                + "".join(f"<p style=\"font-family:{font_sub};font-size:14pt;\">{_esc(p)}</p>" for p in phrases[:3])
                + t_html
            )
            tables_gt.append({"n_rows": 4, "n_cols": 2, "head_rows": [0], "html": t_html, "cells": []})
        else:
            lang = scenario
            font_sub = SCRIPT_FONTS[lang]
            phrases = INDIC_PHRASES[lang]
            dir_attr = " dir='rtl'" if lang in ("ar", "he") else ""
            body = f"<div style=\"font-family:{font_sub};font-size:15pt;\"{dir_attr}>"
            body += f"<h1 style=\"font-size:17pt;\">{_esc(phrases[0])}</h1>"
            for p in phrases[1:]:
                body += f"<p style=\"margin:8pt 0;\">{_esc(p)}</p>"
            body += f"<p style=\"font-family:'Arial';font-size:12pt;\">ID: {pii[1]['value']} | Ref: {inv_no}</p>"
            body += "</div>"

    else:
        raise ValueError(f"Unknown scenario {scenario}")

    return {
        "lang": lang,
        "expected_router_group": EXPECTED_ROUTER_GROUP.get(lang.split("_")[0], "world") if not lang.startswith("mixed_") else "world",
        "degrad": degrad,
        "dpi": dpi,
        "width_pt": width_pt,
        "height_pt": height_pt,
        "css": css,
        "html_body": body,
        "tables": tables_gt,
        "reading_order_blocks": blocks_gt,
        "pii_tokens": pii,
    }


def _crop_distribution(split: str) -> list[tuple[str, int]]:
    # Standalone script recognition sample counts per split
    langs = ["en", "hi", "bn", "as", "gu", "pa", "or", "ta", "te", "kn", "ml", "th", "ru", "el", "ar", "he", "zh", "ja", "ko"]
    if split == "calibration":
        per = 14
    elif split == "opt_val":
        per = 25
    else:
        per = 60  # 19 * 60 = 1,140 script crops in test_final!
    return [(lg, per) for lg in langs]


def _page_distribution(split: str, scale_factor: float = 1.0) -> list[str]:
    scenarios_weights = [
        ("en_invoice_bordered", 8),
        ("en_bank_statement", 6),
        ("en_marksheet_merged", 6),
        ("en_borderless_financial", 6),
        ("en_multiline_table", 5),
        ("en_multicol_reading", 6),
        ("en_dense_small", 5),
        ("lowres_phone_invoice", 6),
        ("skew_blur_invoice", 6),
        ("rot180_invoice", 4),
        ("mixed_indic_en", 10),
        ("hi", 5), ("bn", 4), ("as", 3), ("gu", 3), ("pa", 3),
        ("or", 3), ("ta", 3), ("te", 3), ("kn", 3), ("ml", 3),
        ("th", 2), ("ru", 2), ("el", 2),
        ("ar", 3), ("he", 2),
        ("zh", 2), ("ja", 2), ("ko", 2),
    ]
    base_list: list[str] = []
    for sc, wt in scenarios_weights:
        base_list.extend([sc] * wt)
    # Total weight = 112 scenarios per cycle
    if split == "calibration":
        target = 128
    elif split == "opt_val":
        target = 240
    else:
        target = 1040
    target = max(16, int(round(target * scale_factor)))
    rng = _rng_for(split, 424242)
    out: list[str] = []
    while len(out) < target:
        block = list(base_list)
        rng.shuffle(block)
        out.extend(block)
    return out[:target]


def _generate_one_page(args: tuple[str, int, str, Path]) -> dict[str, Any]:
    split, idx, scenario, out_split_dir = args
    spec = _build_scenario_spec(split, idx, scenario)
    rng = _rng_for(split, idx * 313 + 7)
    img, lines, pdf_bytes = _render_html_page(
        spec["html_body"],
        spec["css"],
        spec["width_pt"],
        spec["height_pt"],
        spec["dpi"],
    )
    img, lines, flipped_180 = _apply_degradation(img, lines, spec["degrad"], rng)

    page_id = f"{split}_p{idx:04d}"
    img_path = out_split_dir / "pages" / f"{page_id}.png"
    img_path.parent.mkdir(parents=True, exist_ok=True)
    cv2.imwrite(str(img_path), cv2.cvtColor(img, cv2.COLOR_RGB2BGR), [cv2.IMWRITE_PNG_COMPRESSION, 3])

    save_pdf = (idx % 10 == 0) and spec["degrad"] == "clean" and pdf_bytes is not None
    pdf_rel: str | None = None
    if save_pdf and pdf_bytes is not None:
        pdf_path = out_split_dir / "pdfs" / f"{page_id}.pdf"
        pdf_path.parent.mkdir(parents=True, exist_ok=True)
        pdf_path.write_bytes(pdf_bytes)
        pdf_rel = f"pdfs/{page_id}.pdf"

    gt_doc = {
        "page_id": page_id,
        "split": split,
        "scenario": scenario,
        "lang": spec["lang"],
        "expected_router_group": spec["expected_router_group"],
        "degradation": spec["degrad"],
        "flipped_180": flipped_180,
        "dpi": spec["dpi"],
        "width_px": int(img.shape[1]),
        "height_px": int(img.shape[0]),
        "width_pt": spec["width_pt"],
        "height_pt": spec["height_pt"],
        "image_rel": f"pages/{page_id}.png",
        "pdf_rel": pdf_rel,
        "lines": lines,
        "full_text": "\n".join(ln["text"] for ln in lines),
        "tables": spec["tables"],
        "reading_order_blocks": spec["reading_order_blocks"],
        "pii_tokens": spec["pii_tokens"],
    }
    gt_path = out_split_dir / "pages" / f"{page_id}.gt.json"
    gt_path.write_text(json.dumps(gt_doc, ensure_ascii=False), encoding="utf-8")
    return {
        "page_id": page_id,
        "scenario": scenario,
        "lang": spec["lang"],
        "degradation": spec["degrad"],
        "gt_rel": f"pages/{page_id}.gt.json",
        "image_rel": f"pages/{page_id}.png",
    }


def _generate_crop_batch(split: str, out_split_dir: Path, scale_factor: float = 1.0) -> list[dict[str, Any]]:
    dist = _crop_distribution(split)
    crops_dir = out_split_dir / "crops"
    crops_dir.mkdir(parents=True, exist_ok=True)
    records: list[dict[str, Any]] = []

    for lang, count in dist:
        n_items = max(2, int(round(count * scale_factor)))
        rng = _rng_for(split, _stable_id(lang) % 99991)
        font = SCRIPT_FONTS[lang]
        phrases = INDIC_PHRASES.get(lang, [
            "Invoice Verification Amount USD",
            "Confidential Document Analysis Report",
            "Hardware Neural Tensor Pipeline",
        ])
        for k in range(n_items):
            num_tag = rng.randint(1000, 999999)
            base_phrase = phrases[k % len(phrases)]
            txt = f"{base_phrase} {num_tag}"
            dir_attr = " dir='rtl'" if lang in ("ar", "he") else ""
            html = f"<div style=\"font-family:{font};font-size:17pt;color:#000;\"{dir_attr}>{_esc(txt)}</div>"
            img, _, _ = _render_html_page(html, "body{margin:0;}", 700.0, 92.0, dpi=220.0, extract_native_boxes=False)
            # Crop tightly around non-white pixels + padding matching detector crops
            ink = np.any(img < 245, axis=2)
            ys, xs = np.where(ink)
            if ys.size > 0:
                y0 = max(0, int(ys.min()) - 6)
                y1 = min(img.shape[0], int(ys.max()) + 7)
                x0 = max(0, int(xs.min()) - 8)
                x1 = min(img.shape[1], int(xs.max()) + 9)
                crop = img[y0:y1, x0:x1]
            else:
                crop = img[:64, :400]
            cid = f"{split}_{lang}_c{k:03d}"
            rel = f"crops/{cid}.png"
            cv2.imwrite(str(out_split_dir / rel), cv2.cvtColor(crop, cv2.COLOR_RGB2BGR))
            records.append({
                "crop_id": cid,
                "split": split,
                "lang": lang,
                "expected_router_group": EXPECTED_ROUTER_GROUP[lang],
                "text": txt,
                "image_rel": rel,
            })
    return records


def build_all_splits(out_root: Path = DEFAULT_OUT_ROOT, scale_factor: float = 1.0, workers: int = 8) -> dict[str, Any]:
    """Build disjoint calibration, opt_val, and test_final datasets."""
    out_root.mkdir(parents=True, exist_ok=True)
    summary: dict[str, Any] = {"out_root": str(out_root), "splits": {}}

    for split in ("calibration", "opt_val", "test_final"):
        split_dir = out_root / split
        split_dir.mkdir(parents=True, exist_ok=True)
        scenarios = _page_distribution(split, scale_factor=scale_factor)
        tasks = [(split, i, sc, split_dir) for i, sc in enumerate(scenarios)]
        with ThreadPoolExecutor(max_workers=workers) as pool:
            page_records = list(pool.map(_generate_one_page, tasks))
        crop_records = _generate_crop_batch(split, split_dir, scale_factor=scale_factor)

        manifest = {
            "split": split,
            "page_count": len(page_records),
            "crop_count": len(crop_records),
            "pages": page_records,
            "crops": crop_records,
        }
        (split_dir / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")

        lang_counts: dict[str, int] = {}
        degrad_counts: dict[str, int] = {}
        for pr in page_records:
            lang_counts[pr["lang"]] = lang_counts.get(pr["lang"], 0) + 1
            degrad_counts[pr["degradation"]] = degrad_counts.get(pr["degradation"], 0) + 1
        summary["splits"][split] = {
            "pages": len(page_records),
            "crops": len(crop_records),
            "languages": lang_counts,
            "degradations": degrad_counts,
        }
        print(f"Generated split={split:12s}: {len(page_records):4d} pages, {len(crop_records):4d} script crops")

    (out_root / "dataset_summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    return summary


def main() -> int:
    parser = argparse.ArgumentParser(description="Build disjoint OCRia-nano-1.5 calibration/val/test datasets.")
    parser.add_argument("--out-root", type=Path, default=DEFAULT_OUT_ROOT)
    parser.add_argument("--scale", type=float, default=1.0, help="Dataset size multiplier (1.0 -> 1040 test_final pages)")
    parser.add_argument("--workers", type=int, default=8)
    args = parser.parse_args()
    build_all_splits(args.out_root, scale_factor=args.scale, workers=args.workers)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
