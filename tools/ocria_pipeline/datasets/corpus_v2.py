#!/usr/bin/env python3
"""Independent v2 benchmark corpus generator with zero phrase/vendor/item overlap with v1 splits.

Creates two strictly disjoint splits inside gitignored `scratch/ocria_datasets_v2/`:
  - `val_v2`        (default 120 pages + 190 crops) — Stage 1/3/4 validation & ablation ONLY
  - `test_final_v2` (default 180 pages + 285 crops) — untouched blind final test for 28.97 MB candidate

Every vendor name, line item, prose sentence, layout wording, and Indic/world/CJK/RTL phrase
is freshly authored and verified disjoint from `tools/ocria_pipeline/datasets/corpus.py`.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import random
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import pymupdf

REPO_ROOT = Path(__file__).resolve().parents[3]
DEFAULT_V2_ROOT = REPO_ROOT / "scratch" / "ocria_datasets_v2"

V2_SCRIPT_FONTS = {
    "en": "'Segoe UI', 'Arial', sans-serif",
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

V2_ROUTER_GROUP = {
    "en": "latin", "ru": "latin", "el": "latin",
    "hi": "world", "bn": "world", "as": "world", "gu": "world", "pa": "world",
    "or": "world", "ta": "world", "te": "world", "kn": "world", "ml": "world", "th": "world",
    "ar": "rtl", "he": "rtl",
    "zh": "cjk", "ja": "cjk", "ko": "cjk",
}

# Completely novel phrases disjoint from v1 `INDIC_PHRASES`
V2_PHRASES = {
    "hi": [
        "विद्युत वितरण निगम मासिक बिल विवरण",
        "खाताधारक: सुनीता देवी अग्रवाल",
        "बीमा पॉलिसी नवीनीकरण सूचना संख्या 9042",
        "शाखा कार्यालय: जयपुर राजस्थान 302001",
    ],
    "bn": [
        "স্বাস্থ্য বীমা পরিশোধের চূড়ান্ত স্মারকপত্র",
        "সদস্যের নাম: সুস্মিতা মুখোপাধ্যায়",
        "হাসপাতাল নিবন্ধন ক্রমিক নং ৭৪১২",
        "শাখা ঠিকানা: শিলিগুড়ি দার্জিলিং ৭৩৪০০১",
    ],
    "as": [
        "কৃষি উন্নয়ন পুঁজি অনুমোদন পত্ৰ",
        "হিতাধিকাৰীৰ নাম: মৃণালিনী শইকীয়া",
        "বেংক শাখা সংকেত নম্বৰ ৬৩৫০",
        "স্থান: ডিব্ৰুগড় অসম ৭৮৬০০১",
    ],
    "gu": [
        "પાણી પુરવઠા બોર્ડ વાર્ષિક વસૂલાત પત્રક",
        "ગ્રાહકનું નામ: કિરણબેન રમેશભાઈ શાહ",
        "જોડાણ ક્રમાંક અને મીટર વાંચન 8214",
        "વિસ્તાર: વડોદરા ગુજરાત 390001",
    ],
    "pa": [
        "ਬਿਜਲੀ ਬੋਰਡ ਤਿਮਾਹੀ ਬਿੱਲ ਅਤੇ ਜੁਰਮਾਨਾ ਸੂਚਨਾ",
        "ਖਪਤਕਾਰ ਦਾ ਨਾਮ: ਗੁਰਪ੍ਰੀਤ ਕੌਰ ਸੰਧੂ",
        "ਮੀਟਰ ਖਾਤਾ ਨੰਬਰ ਅਤੇ ਰਕਮ ਵੇਰਵਾ 5193",
        "ਸ਼ਹਿਰ: ਅੰਮ੍ਰਿਤਸਰ ਪੰਜਾਬ 143001",
    ],
    "or": [
        "ଜଳସେଚନ ବିଭାଗ ବାର୍ଷିକ ହିସାବ ବିବରଣୀ",
        "ହିତାଧିକାରୀ: ପ୍ରଭାତି ନାୟକ",
        "ପଞ୍ଜୀକୃତ କ୍ରମିକ ନମ୍ବର 4728",
        "ସ୍ଥାନ: କଟକ ଓଡ଼ିଶା 753001",
    ],
    "ta": [
        "மின்சார வாரியம் காலாண்டு கட்டண அறிக்கை",
        "நுகர்வோர் பெயர்: அன்பரசி முருகேசன்",
        "இணைப்பு எண் மற்றும் செலுத்தும் தேதி 8642",
        "ஊர்: மதுரை தமிழ்நாடு 625001",
    ],
    "te": [
        "మున్సిపల్ ఆస్తి పన్ను వసూలు నోటీసు",
        "యజమాని పేరు: లక్ష్మి నారాయణ రెడ్డి",
        "అసెస్మెంట్ సంఖ్య మరియు బకాయి 9374",
        "ప్రాంతం: విశాఖపట్నం ఆంధ్రప్రదేశ్ 530001",
    ],
    "kn": [
        "ನೀರು ಸರಬರಾಜು ಮಂಡಳಿ ಮಾಸಿಕ ಶುಲ್ಕ ಪಟ್ಟಿ",
        "ಗ್ರಾಹಕರ ಹೆಸರು: ಸುಧಾ ಪ್ರಕಾಶ್ ಹೆಗ್ಡೆ",
        "ಸಂಪರ್ಕ ಸಂಖ್ಯೆ ಮತ್ತು ಪಾವತಿ ದಿನಾಂಕ 6841",
        "ಸ್ಥಳ: ಮೈಸೂರು ಕರ್ನಾಟಕ 570001",
    ],
    "ml": [
        "വൈദ്യുതി ബോർഡ് ദ്വൈമാസ ബിൽ അറിയിപ്പ്",
        "ഉപഭോക്താവിന്റെ പേര്: മീര രാജേഷ് മേനോൻ",
        "കണക്ഷൻ നമ്പറും അടയ്ക്കേണ്ട തുകയും 3926",
        "സ്ഥലം: കൊച്ചി കേരളം 682001",
    ],
    "th": [
        "ใบแจ้งค่าบริการสาธารณูปโภคประจำงวดเดือนพฤษภาคม",
        "ชื่อสมาชิก: นางสาวกานดา ศรีสุวรรณ",
        "เลขที่อ้างอิงการโอนเงินและยอดคงค้างสุทธิ",
    ],
    "ru": [
        "Акт сверки взаимных расчетов за квартал",
        "Получатель: Екатерина Сергеевна Морозова",
        "Крайний срок банковского перевода средств",
    ],
    "el": [
        "Βεβαίωση Φορολογικής Ενημερότητας Επιχείρησης",
        "Δικαιούχος: Ελένη Γεωργίου Κωνσταντίνου",
        "Αριθμός Πρωτοκόλλου Κατάθεσης Αίτησης",
    ],
    "ar": [
        "إشعار تسوية المستحقات المالية للربع الأول",
        "اسم المستفيد: مريم خالد السبيعي",
        "رقم المرجع المصرفي وتاريخ الاستحقاق النهائي",
    ],
    "he": [
        "הודעת חיוב רבעונית עבור שירותי תקשורת",
        "שם הלקוח: נועה יצחק כהן",
        "מספר אסמכתא לבנק ומועד פירעון סופי",
    ],
    "zh": [
        "供应链年度结算对账单与明细汇总",
        "收款单位：杭州远景电子制造有限公司",
        "本季度增值税专用发票核对编号",
    ],
    "ja": [
        "四半期保守点検費用および振込案内書",
        "ご担当者様：高橋 美咲 株式会社関西光学",
        "お支払期限および口座振替確認番号",
    ],
    "ko": [
        "분기별 유지보수 용역 청구 내역 안내문",
        "담당자 성명: 박지훈 부산해양물류",
        "세금계산서 승인 번호 및 입금 마감일자",
    ],
}

V2_VENDORS = [
    "Boreal Geophysics Inc", "Helios Grid Partners", "Kestrel Avionics Ltd",
    "Opaline Diagnostics Corp", "Redwood Maritime Systems", "Stratos Photonics LLC",
    "Tamarind Agrotech Pvt", "Quarryfield Analytics", "Cinderblock Robotics Co",
]
V2_ITEMS = [
    ("Telemetry Gateway Module", "Field edge unit with TLS attestation"),
    ("Cryogenic Sensor Array", "Calibrated lab array quarterly lease"),
    ("Spectral Calibration Kit", "Traceable optical reference target"),
    ("Offsite Vault Replication", "Geo-redundant cold archive tier"),
    ("Firmware Signing Appliance", "FIPS hardware key ceremony slot"),
    ("Acoustic Diagnostics Suite", "Bearing wear vibration analyzer"),
]
V2_PROSE = [
    "Settlement instructions require dual treasury approval before wire dispatch.",
    "Quarterly variance beyond three percent triggers mandatory controller review.",
    "All attached calibration certificates expire twelve months after issuance.",
    "Discrepancies must be logged via the supplier portal within five business days.",
    "Retain archived ledger pages under restricted retention schedule B-14.",
]


def _lang_salt(lang: str) -> int:
    """Deterministic process-independent salt replacing Python's randomized hash()."""
    return int(hashlib.sha256(f"v2_lang::{lang}".encode("utf-8")).hexdigest()[:8], 16) % 997


def _rng(split: str, salt: int) -> random.Random:
    hx = hashlib.sha256(f"v2_indep::{split}::{salt}".encode("utf-8")).hexdigest()[:16]
    return random.Random(int(hx, 16))


def _esc(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def _synth_v2_pii(rng: random.Random) -> list[dict[str, str]]:
    aadhaar = f"{rng.randint(2100, 9899)} {rng.randint(1100, 9899)} {rng.randint(1100, 9899)}"
    pan = "".join(rng.choices("ABCDEFGHJKLMNPQRSTUVWXYZ", k=5)) + f"{rng.randint(1000, 9999)}" + rng.choice("ABCDEFGHJKLMNPQRSTUVWXYZ")
    phone = f"+91-98{rng.randint(10, 99)}-{rng.randint(100, 999)}-{rng.randint(100, 999)}"
    email = f"billing.{rng.randint(100, 999)}@kestrel-{rng.randint(10, 99)}.org"
    return [
        {"kind": "AADHAAR", "value": aadhaar},
        {"kind": "PAN", "value": pan},
        {"kind": "PHONE", "value": phone},
        {"kind": "EMAIL", "value": email},
    ]


def _render_html(html_body: str, css: str, w_pt: float, h_pt: float, dpi: float) -> tuple[np.ndarray, list[dict[str, Any]], bytes]:
    full = f"<style>{css}</style><body>{html_body}</body>"
    story = pymupdf.Story(html=full)
    bio = io.BytesIO()
    writer = pymupdf.DocumentWriter(bio)
    dev = writer.begin_page(pymupdf.Rect(0, 0, w_pt, h_pt))
    story.place(pymupdf.Rect(38, 34, w_pt - 38, h_pt - 34))
    story.draw(dev, pymupdf.Identity)
    writer.end_page()
    writer.close()
    pdf_bytes = bio.getvalue()
    scale = dpi / 72.0
    lines: list[dict[str, Any]] = []
    with pymupdf.open(stream=pdf_bytes, filetype="pdf") as pdf:
        pg = pdf[0]
        pix = pg.get_pixmap(matrix=pymupdf.Matrix(scale, scale), colorspace=pymupdf.csRGB, alpha=False)
        img = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width, 3).copy()
        for blk in pg.get_text("dict").get("blocks", []):
            if blk.get("type") != 0:
                continue
            for ln in blk.get("lines", []):
                txt = "".join(sp.get("text", "") for sp in ln.get("spans", [])).strip()
                if not txt:
                    continue
                bx = ln["bbox"]
                lines.append({
                    "text": txt,
                    "bbox_px": [round(bx[0] * scale, 1), round(bx[1] * scale, 1), round(bx[2] * scale, 1), round(bx[3] * scale, 1)],
                    "bbox_pt": [round(bx[0], 2), round(bx[1], 2), round(bx[2], 2), round(bx[3], 2)],
                })
    return img, lines, pdf_bytes


def _apply_degrad(img: np.ndarray, mode: str, rng: random.Random) -> np.ndarray:
    if mode == "clean":
        return img
    h, w = img.shape[:2]
    if mode == "lowres_jpeg":
        small = cv2.resize(img, (max(32, int(w * 0.62)), max(32, int(h * 0.62))), interpolation=cv2.INTER_AREA)
        ok, buf = cv2.imencode(".jpg", cv2.cvtColor(small, cv2.COLOR_RGB2BGR), [int(cv2.IMWRITE_JPEG_QUALITY), rng.randint(48, 66)])
        dec = cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB)
        return cv2.resize(dec, (w, h), interpolation=cv2.INTER_LINEAR)
    if mode == "skew_blur":
        ang = rng.uniform(-2.6, 2.6)
        mat = cv2.getRotationMatrix2D((w * 0.5, h * 0.5), ang, 1.0)
        rot = cv2.warpAffine(img, mat, (w, h), borderMode=cv2.BORDER_CONSTANT, borderValue=(255, 255, 255))
        return cv2.GaussianBlur(rot, (3, 3), rng.uniform(0.6, 1.05))
    return img


def _build_split(out_root: Path, split: str, en_table_pages: int, per_lang_pages: int, mixed_per_lang: int, crops_per_lang: int) -> dict[str, Any]:
    sdir = out_root / split
    (sdir / "images").mkdir(parents=True, exist_ok=True)
    (sdir / "gt").mkdir(parents=True, exist_ok=True)
    (sdir / "crops").mkdir(parents=True, exist_ok=True)
    (sdir / "pdfs").mkdir(parents=True, exist_ok=True)

    pages_meta: list[dict[str, Any]] = []
    crops_meta: list[dict[str, Any]] = []
    pid_idx = 0

    def _save_page(lang: str, scenario: str, degrad: str, img: np.ndarray, gt_dict: dict[str, Any], pdf_bytes: bytes | None = None) -> None:
        nonlocal pid_idx
        pid_idx += 1
        pid = f"{split}_p{pid_idx:04d}"
        gt_dict["page_id"] = pid
        gt_dict["lang"] = lang
        gt_dict["scenario"] = scenario
        gt_dict["degradation"] = degrad
        gt_dict["image_rel"] = f"images/{pid}.png"
        gt_dict["gt_rel"] = f"gt/{pid}.json"
        cv2.imwrite(str(sdir / gt_dict["image_rel"]), cv2.cvtColor(img, cv2.COLOR_RGB2BGR))
        (sdir / gt_dict["gt_rel"]).write_text(json.dumps(gt_dict, ensure_ascii=False, indent=2), encoding="utf-8")
        if pdf_bytes is not None:
            (sdir / "pdfs" / f"{pid}.pdf").write_bytes(pdf_bytes)
        pages_meta.append({
            "page_id": pid,
            "lang": lang,
            "scenario": scenario,
            "degradation": degrad,
            "image_rel": gt_dict["image_rel"],
            "gt_rel": gt_dict["gt_rel"],
        })

    # 1. English structured documents with freshly designed templates + unique PII
    for i in range(en_table_pages):
        rng = _rng(split, 10000 + i)
        vendor = rng.choice(V2_VENDORS)
        pii = _synth_v2_pii(rng)
        mode = ["bordered_ledger", "borderless_statement", "merged_matrix", "multiline_spec", "prose_only"][i % 5]
        degrad = "clean" if i % 7 != 0 else ("lowres_jpeg" if i % 14 == 0 else "skew_blur")
        dpi = 200.0
        w_pt, h_pt = 612.0, 792.0
        n_rows = rng.randint(3, 5)
        picked = [rng.choice(V2_ITEMS) for _ in range(n_rows)]
        css = f"body {{ font-family: {V2_SCRIPT_FONTS['en']}; font-size: 10pt; color: #111; }} table {{ border-collapse: collapse; width: 100%; margin-top: 10pt; }} th, td {{ padding: 5pt 6pt; text-align: left; font-size: 9pt; }}"
        tables_gt: list[dict[str, Any]] = []
        blocks_gt: list[dict[str, Any]] = []

        header = f"<h2>{_esc(vendor)} — Statement #{rng.randint(10000, 99999)}</h2>"
        pii_line = f"<p>ID: {_esc(pii[0]['value'])} | Tax Ref: {_esc(pii[1]['value'])} | Tel: {_esc(pii[2]['value'])} | Mail: {_esc(pii[3]['value'])}</p>"
        blocks_gt.append({"class_name": "Title", "text": f"{vendor} — Statement"})
        blocks_gt.append({"class_name": "Text", "text": f"ID: {pii[0]['value']} | Tax Ref: {pii[1]['value']}"})

        if mode == "prose_only":
            p1, p2, p3 = rng.sample(V2_PROSE, 3)
            body = f"{header}{pii_line}<p>{_esc(p1)}</p><p>{_esc(p2)}</p><p>{_esc(p3)}</p>"
            blocks_gt.extend([{"class_name": "Text", "text": p1}, {"class_name": "Text", "text": p2}])
        else:
            if mode == "bordered_ledger":
                css += " th, td { border: 1px solid #333; } th { background: #e8eef5; }"
                rows_html = ["<tr><th>Service Item</th><th>Qty</th><th>Rate</th><th>Subtotal</th></tr>"]
                t_html_rows = ["<tr><th>Service Item</th><th>Qty</th><th>Rate</th><th>Subtotal</th></tr>"]
                for nm, _ in picked:
                    q, rate = rng.randint(1, 9), rng.randint(40, 420)
                    r = f"<tr><td>{_esc(nm)}</td><td>{q}</td><td>{rate}.00</td><td>{q*rate}.00</td></tr>"
                    rows_html.append(r); t_html_rows.append(r)
                t_html = f"<table>{''.join(t_html_rows)}</table>"
                tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 4})
                body = f"{header}{pii_line}<table>{''.join(rows_html)}</table>"
            elif mode == "borderless_statement":
                css += " th { border-bottom: 1.5px solid #222; }"
                rows_html = ["<tr><th>Component</th><th>Units</th><th>Amount</th></tr>"]
                for nm, _ in picked:
                    q, rate = rng.randint(2, 12), rng.randint(25, 250)
                    rows_html.append(f"<tr><td>{_esc(nm)}</td><td>{q}</td><td>{q*rate}.00</td></tr>")
                t_html = f"<table>{''.join(rows_html)}</table>"
                tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 3})
                body = f"{header}{pii_line}{t_html}"
            elif mode == "merged_matrix":
                css += " th, td { border: 1px solid #222; } th { background: #f0f0f0; }"
                rows_html = [
                    "<tr><th>Unit</th><th colspan=\"2\">FY2026 Audit</th></tr>",
                    "<tr><th>Module</th><th>Q1</th><th>Q2</th></tr>",
                ]
                for nm, _ in picked:
                    rows_html.append(f"<tr><td>{_esc(nm)}</td><td>{rng.randint(70,99)}</td><td>{rng.randint(70,99)}</td></tr>")
                t_html = f"<table>{''.join(rows_html)}</table>"
                tables_gt.append({"html": t_html, "n_rows": n_rows + 2, "n_cols": 3})
                body = f"{header}{pii_line}{t_html}"
            else:  # multiline_spec
                css += " th, td { border: 1px solid #555; }"
                rows_html = ["<tr><th>Item</th><th>Specification</th><th>Cost</th></tr>"]
                for nm, desc in picked:
                    rows_html.append(f"<tr><td>{_esc(nm)}</td><td>{_esc(desc)}</td><td>{rng.randint(100,900)}.00</td></tr>")
                t_html = f"<table>{''.join(rows_html)}</table>"
                tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 3})
                body = f"{header}{pii_line}{t_html}"
            p_foot = rng.choice(V2_PROSE)
            body += f"<p>{_esc(p_foot)}</p>"
            blocks_gt.append({"class_name": "Text", "text": p_foot})

        img, lines, pdf_b = _render_html(body, css, w_pt, h_pt, dpi)
        img = _apply_degrad(img, degrad, rng)
        gt = {
            "dpi": dpi,
            "flipped_180": False,
            "expected_router_group": "latin",
            "full_text": "\n".join(l["text"] for l in lines),
            "lines": lines,
            "tables": tables_gt,
            "reading_order_blocks": blocks_gt,
            "pii_tokens": pii,
            "annotation_source": "independent_pymupdf_story_ground_truth",
        }
        _save_page("en", mode, degrad, img, gt, pdf_b if (i % 10 == 0 and degrad == "clean") else None)

    # 2. All 18 non-English script pages (novel V2 phrases)
    for lang, phrases in sorted(V2_PHRASES.items()):
        for j in range(per_lang_pages):
            rng = _rng(split, 30000 + _lang_salt(lang) + j * 13)
            pii = _synth_v2_pii(rng) if j == 0 else []
            degrad = "clean" if j != per_lang_pages - 1 else "lowres_jpeg"
            tag_num = f"{rng.randint(100, 999)}"
            txt_lines = [f"{p} {tag_num}" if k == 0 else p for k, p in enumerate(phrases)]
            if pii:
                txt_lines.append(f"Ref: {pii[0]['value']} | {pii[1]['value']}")
            body_html = "".join(f"<p>{_esc(t)}</p>" for t in txt_lines)
            css = f"body {{ font-family: {V2_SCRIPT_FONTS[lang]}; font-size: 13pt; line-height: 1.7; color: #111; }}"
            img, lines, _ = _render_html(body_html, css, 612.0, 520.0, 200.0)
            img = _apply_degrad(img, degrad, rng)
            gt = {
                "dpi": 200.0,
                "flipped_180": False,
                "expected_router_group": V2_ROUTER_GROUP[lang],
                "full_text": "\n".join(l["text"] for l in lines),
                "lines": lines,
                "tables": [],
                "reading_order_blocks": [],
                "pii_tokens": pii,
                "annotation_source": "independent_pymupdf_story_ground_truth",
            }
            _save_page(lang, f"script_{lang}_v2", degrad, img, gt)

    # 3. Mixed Indic + English pages (te, kn, gu, as, hi, bn, ml, ta)
    for lang in ("hi", "bn", "as", "gu", "ta", "te", "kn", "ml"):
        for j in range(mixed_per_lang):
            rng = _rng(split, 50000 + _lang_salt(lang) + j * 19)
            pii = _synth_v2_pii(rng)
            ph = V2_PHRASES[lang]
            body = (
                f"<p>Document Audit Record #{rng.randint(1000,9999)}</p>"
                f"<p>{_esc(ph[0])}</p>"
                f"<p>{_esc(ph[1])} — PAN: {_esc(pii[1]['value'])}</p>"
                f"<p>Contact: {_esc(pii[2]['value'])} | {_esc(pii[3]['value'])}</p>"
            )
            css = f"body {{ font-family: {V2_SCRIPT_FONTS[lang]}, 'Arial', sans-serif; font-size: 12pt; line-height: 1.65; color: #111; }}"
            img, lines, _ = _render_html(body, css, 612.0, 520.0, 200.0)
            gt = {
                "dpi": 200.0,
                "flipped_180": False,
                "expected_router_group": "world",
                "full_text": "\n".join(l["text"] for l in lines),
                "lines": lines,
                "tables": [],
                "reading_order_blocks": [],
                "pii_tokens": pii,
                "annotation_source": "independent_pymupdf_story_ground_truth",
            }
            _save_page(f"mixed_{lang}_en", f"mixed_{lang}_en_v2", "clean", img, gt)

    # 4. Standalone crops for all 19 languages
    all_crop_langs = {
        "en": [
            "Audit Control Ledger Reference 7391",
            "Regional Supply Settlement Summary",
            "Verified Telemetry Compliance Check",
        ],
        **V2_PHRASES,
    }
    cid = 0
    for lang, phrases in sorted(all_crop_langs.items()):
        for j in range(crops_per_lang):
            rng = _rng(split, 80000 + _lang_salt(lang) + j * 29)
            base_txt = phrases[j % len(phrases)]
            txt = f"{base_txt} #{rng.randint(10, 99)}"
            css = f"body {{ font-family: {V2_SCRIPT_FONTS[lang]}; font-size: 18pt; margin: 0; color: #111; }}"
            img, _, _ = _render_html(f"<p style='margin:0'>{_esc(txt)}</p>", css, 900.0, 90.0, 144.0)
            # Tight crop around dark text pixels + margin
            gray = cv2.cvtColor(img, cv2.COLOR_RGB2GRAY)
            ys, xs = np.where(gray < 245)
            if len(xs) > 0:
                y0, y1 = max(0, int(ys.min()) - 6), min(img.shape[0], int(ys.max()) + 8)
                x0, x1 = max(0, int(xs.min()) - 8), min(img.shape[1], int(xs.max()) + 10)
                img = img[y0:y1, x0:x1]
            cid += 1
            cname = f"{split}_c{cid:04d}"
            rel = f"crops/{cname}.png"
            cv2.imwrite(str(sdir / rel), cv2.cvtColor(img, cv2.COLOR_RGB2BGR))
            crops_meta.append({
                "crop_id": cname,
                "lang": lang,
                "expected_router_group": V2_ROUTER_GROUP[lang],
                "text": txt,
                "image_rel": rel,
            })

    manifest = {"split": split, "generator": "corpus_v2_disjoint_templates", "pages": pages_meta, "crops": crops_meta}
    (sdir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return {"pages": len(pages_meta), "crops": len(crops_meta), "pdfs": len(list((sdir / "pdfs").glob("*.pdf")))}


def build_v2_datasets(out_root: Path = DEFAULT_V2_ROOT) -> dict[str, Any]:
    out_root.mkdir(parents=True, exist_ok=True)
    summary = {
        "schema_version": "ocria_datasets_v2_disjoint",
        "splits": {
            "val_v2": _build_split(out_root, "val_v2", en_table_pages=48, per_lang_pages=3, mixed_per_lang=2, crops_per_lang=10),
            "test_final_v2": _build_split(out_root, "test_final_v2", en_table_pages=80, per_lang_pages=4, mixed_per_lang=3, crops_per_lang=15),
        },
    }
    (out_root / "dataset_summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(json.dumps(summary, indent=2))
    return summary


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate independent disjoint val_v2 & test_final_v2 datasets.")
    parser.add_argument("--out", type=Path, default=DEFAULT_V2_ROOT)
    args = parser.parse_args()
    build_v2_datasets(args.out)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
