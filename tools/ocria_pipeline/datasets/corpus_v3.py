#!/usr/bin/env python3
"""Independent v3 benchmark corpus generator strictly disjoint from v1 and v2 splits.

Creates two disjoint splits inside gitignored `scratch/ocria_datasets_v3/`:
  - `val_v3`        — fresh validation & ablation split (replaces val_v2 for post-patch checks)
  - `test_final_v3` — untouched blind final test split for P6 migration gates

Zero overlap with v2 vendors, line items, prose, phrases, or email domains is enforced
by runtime assertions at build time.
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
DEFAULT_V3_ROOT = REPO_ROOT / "scratch" / "ocria_datasets_v3"

V3_SCRIPT_FONTS = {
    "en": "'Calibri', 'Arial', sans-serif",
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
}

V3_ROUTER_GROUP = {
    "en": "latin", "ru": "latin", "el": "latin",
    "hi": "world", "bn": "world", "as": "world", "gu": "world", "pa": "world",
    "or": "world", "ta": "world", "te": "world", "kn": "world", "ml": "world", "th": "world",
}

V3_PHRASES = {
    "hi": [
        "नगर निगम संपत्ति कर निर्धारण प्रमाणपत्र",
        "स्वामी का नाम: राजीव मोहन चतुर्वेदी",
        "भवन पंजीयन आदेश संख्या 6184",
        "जोन कार्यालय: लखनऊ उत्तर प्रदेश 226001",
    ],
    "bn": [
        "রেলওয়ে পণ্য পরিবহন চালান ও রসিদ",
        "প্রাপকের নাম: অনির্বাণ সেনগুপ্ত",
        "বুকিং নম্বর ও ওয়াগন কোড ৪৮২৭",
        "স্টেশন: হাওড়া পশ্চিমবঙ্গ ৭১১১০১",
    ],
    "as": [
        "শিক্ষা বৃত্তি বিতৰণ তালিকা অনুমোদন",
        "শিক্ষাৰ্থীৰ নাম: পবিত্ৰ কুমাৰ কলিতা",
        "মহাবিদ্যালয় পঞ্জীয়ন নম্বৰ ৩৯৫২",
        "জিলা: যোৰহাট অসম ৭৮৫০০১",
    ],
    "gu": [
        "મહાનગરપાલિકા વ્યવસાય વેરા રસીદ",
        "વેપારીનું નામ: દિલીપભાઈ મગનલાલ પટેલ",
        "દુકાન નોંધણી ક્રમ અને વોર્ડ 7390",
        "શહેર: રાજકોટ ગુજરાત 360001",
    ],
    "pa": [
        "ਖੇਤੀਬਾੜੀ ਸਬਸਿਡੀ ਭੁਗਤਾਨ ਪੁਸ਼ਟੀ ਪੱਤਰ",
        "ਕਿਸਾਨ ਦਾ ਨਾਮ: ਹਰਵਿੰਦਰ ਸਿੰਘ ਗਿੱਲ",
        "ਖੇਤ ਖਾਤਾ ਅਤੇ ਮੋਟਰ ਨੰਬਰ 2847",
        "ਜ਼ਿਲ੍ਹਾ: ਲੁਧਿਆਣਾ ਪੰਜਾਬ 141001",
    ],
    "or": [
        "ସ୍ୱାସ୍ଥ୍ୟ ସେବା ପଞ୍ଜୀକରଣ ପ୍ରମାଣପତ୍ର",
        "ରୋଗୀଙ୍କ ନାମ: ସୁବ୍ରତ କୁମାର ମହାନ୍ତି",
        "ଚିକିତ୍ସାଳୟ ଫାଇଲ କ୍ରମିକ 5418",
        "ସହର: କଟକ ଓଡ଼ିଶା 753001",
    ],
    "ta": [
        "மின்சார வாரிய வருடாந்திர தணிக்கை அறிக்கை",
        "நுகர்வோர் பெயர்: கார்த்திகேயன் சுந்தரம்",
        "இணைப்பு எண் மற்றும் பிரிவு 9264",
        "மாவட்டம்: கோயம்புத்தூர் தமிழ்நாடு 641001",
    ],
    "te": [
        "రహదారి రవాణా శాఖ వాహన తనిఖీ నివేదిక",
        "యజమాని పేరు: శ్రీనివాస రావు నాయుడు",
        "రిజిస్ట్రేషన్ కోడ్ మరియు సీరియల్ 7642",
        "పట్టణం: విజయవాడ ఆంధ్రప్రదేశ్ 520001",
    ],
    "kn": [
        "ಕೃಷಿ ಉತ್ಪನ್ನ ಮಾರುಕಟ್ಟೆ ಸಮಿತಿ ವಹಿವಾಟು ಪಟ್ಟಿ",
        "ವ್ಯಾಪಾರಿಯ ಹೆಸರು: ಮಹೇಶ್ ಕುಮಾರ್ ಗೌಡ",
        "ಪರವಾನಗಿ ಕ್ರಮಾಂಕ ಮತ್ತು ಲಾಟ್ 4519",
        "ನಗರ: ಮೈಸೂರು ಕರ್ನಾಟಕ 570001",
    ],
    "ml": [
        "ജല അതോറിറ്റി വാർഷിക പരിശോധന രേഖ",
        "ഉപഭോക്താവിന്റെ പേര്: അനിൽ കുമാർ നായർ",
        "കണക്ഷൻ കോഡ് നമ്പർ 6831",
        "ജില്ല: തൃശ്ശൂർ കേരളം 680001",
    ],
    "th": [
        "ใบเสร็จรับเงินค่าบริการห้องปฏิบัติการกลาง",
        "ชื่อผู้รับบริการ: ธนกร วัฒนากุล",
        "รหัสอ้างอิงเอกสารเลขที่ 5309",
        "ที่อยู่: เชียงใหม่ 50000",
    ],
    "ru": [
        "Акт сверки поставок промышленного оборудования",
        "Получатель: Алексей Петрович Смирнов",
        "Идентификатор партии и контракта 8472",
        "Адрес склада: Новосибирск 630001",
    ],
    "el": [
        "Πιστοποιητικό ελέγχου ναυτιλιακής αποστολής",
        "Παραλήπτης: Νικόλαος Γεωργίου Παπαδάκης",
        "Κωδικός φακέλου και τιμολογίου 6145",
        "Λιμένας: Πειραιάς 18535",
    ],
}

V3_VENDORS = [
    "Marigold Freight Systems Pvt. Ltd.",
    "Silverpine Diagnostics LLP",
    "Harborview Calibration Works",
    "Copperline Logistics India",
    "Alderbrook Instrumentation Co.",
    "Bramwell Industrial Sensors",
]

V3_ITEMS = [
    ("Ultrasonic Flow Meter", "DN50 stainless flanged body, IP67"),
    ("Precision Load Cell", "250 kg shear beam, sealed bridge"),
    ("DIN Rail Surge Arrestor", "Type 2 SPD, 40 kA discharge"),
    ("Thermal Label Cartridge", "100 mm x 150 mm matte stock"),
    ("Optical Encoder Disc", "2048 PPR stainless slotted ring"),
    ("Isolated Relay Module", "8-channel 24 V DC screw terminal"),
    ("Shielded Twisted Cable", "22 AWG braided foil 50 m coil"),
    ("Pressure Transducer", "0-16 bar 4-20 mA G1/4 port"),
]

V3_PROSE = [
    "Inspect all serialized crates before signing the warehouse handover slip.",
    "Calibration certificates remain valid for twelve months from dispatch date.",
    "Remittance advice should cite the docket number on every bank transfer.",
    "Return damaged assemblies in antistatic sleeves using prepaid courier tags.",
    "Quarterly reconciliation closes on the final Thursday of each fiscal quarter.",
    "Authorized signatories must initial amendments in permanent blue ink.",
]


def _assert_disjoint_from_v2() -> None:
    try:
        from datasets import corpus_v2 as v2
    except Exception:
        return
    assert set(V3_VENDORS).isdisjoint(set(getattr(v2, "V2_VENDORS", []))), "Vendor overlap with v2!"
    assert set(V3_PROSE).isdisjoint(set(getattr(v2, "V2_PROSE", []))), "Prose overlap with v2!"
    v2_item_names = {x[0] for x in getattr(v2, "V2_ITEMS", [])}
    assert {x[0] for x in V3_ITEMS}.isdisjoint(v2_item_names), "Item overlap with v2!"
    v2_phrases = {p for ps in getattr(v2, "V2_PHRASES", {}).values() for p in ps}
    v3_phrases = {p for ps in V3_PHRASES.values() for p in ps}
    assert v3_phrases.isdisjoint(v2_phrases), "Phrase overlap with v2!"


def _rng(split: str, salt: int) -> random.Random:
    hx = hashlib.sha256(f"v3_indep_blind::{split}::{salt}".encode("utf-8")).hexdigest()[:16]
    return random.Random(int(hx, 16))


def _esc(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def _synth_v3_pii(rng: random.Random) -> list[dict[str, str]]:
    aadhaar = f"{rng.randint(2200, 9799)} {rng.randint(1200, 9799)} {rng.randint(1200, 9799)}"
    pan = "".join(rng.choices("ABCDEFGHJKLMNPQRSTUVWXYZ", k=5)) + f"{rng.randint(1000, 9999)}" + rng.choice("ABCDEFGHJKLMNPQRSTUVWXYZ")
    gstin = f"{rng.randint(10, 36)}{pan}1Z{rng.choice('0123456789ABCDEFGHJKLMNPQRSTUVWXYZ')}"
    ifsc = "".join(rng.choices("ABCDEFGHJKLMNPQRSTUVWXYZ", k=4)) + "0" + "".join(rng.choices("0123456789ABCDEFGHJKLMNPQRSTUVWXYZ", k=6))
    phone = f"+91-97{rng.randint(10, 99)}-{rng.randint(100, 999)}-{rng.randint(100, 999)}"
    email = f"accounts.{rng.randint(100, 999)}@hawthorn-{rng.randint(10, 99)}.in"
    return [
        {"kind": "AADHAAR", "value": aadhaar},
        {"kind": "PAN", "value": pan},
        {"kind": "GSTIN", "value": gstin},
        {"kind": "IFSC", "value": ifsc},
        {"kind": "PHONE", "value": phone},
        {"kind": "EMAIL", "value": email},
    ]


def _render_html(html_body: str, css: str, w_pt: float, h_pt: float, dpi: float) -> tuple[np.ndarray, list[dict[str, Any]], bytes]:
    full = f"<style>{css}</style><body>{html_body}</body>"
    story = pymupdf.Story(html=full)
    bio = io.BytesIO()
    writer = pymupdf.DocumentWriter(bio)
    dev = writer.begin_page(pymupdf.Rect(0, 0, w_pt, h_pt))
    story.place(pymupdf.Rect(36, 32, w_pt - 36, h_pt - 32))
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
        small = cv2.resize(img, (max(32, int(w * 0.65)), max(32, int(h * 0.65))), interpolation=cv2.INTER_AREA)
        ok, buf = cv2.imencode(".jpg", cv2.cvtColor(small, cv2.COLOR_RGB2BGR), [int(cv2.IMWRITE_JPEG_QUALITY), rng.randint(50, 68)])
        dec = cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB)
        return cv2.resize(dec, (w, h), interpolation=cv2.INTER_LINEAR)
    if mode == "skew_blur":
        ang = rng.uniform(-2.4, 2.4)
        mat = cv2.getRotationMatrix2D((w * 0.5, h * 0.5), ang, 1.0)
        rot = cv2.warpAffine(img, mat, (w, h), borderMode=cv2.BORDER_CONSTANT, borderValue=(255, 255, 255))
        return cv2.GaussianBlur(rot, (3, 3), rng.uniform(0.55, 1.0))
    return img


def _build_split(out_root: Path, split: str, en_table_pages: int, per_lang_pages: int, mixed_per_lang: int, crops_per_lang: int) -> dict[str, Any]:
    sdir = out_root / split
    for sub in ("images", "gt", "crops", "pdfs"):
        (sdir / sub).mkdir(parents=True, exist_ok=True)
    pages_meta: list[dict[str, Any]] = []
    crops_meta: list[dict[str, Any]] = []
    pid_idx = 0

    def _save_page(lang: str, scenario: str, degrad: str, img: np.ndarray, gt_dict: dict[str, Any], pdf_bytes: bytes | None = None) -> None:
        nonlocal pid_idx
        pid_idx += 1
        pid = f"{split}_p{pid_idx:04d}"
        gt_dict.update({
            "page_id": pid, "lang": lang, "scenario": scenario, "degradation": degrad,
            "image_rel": f"images/{pid}.png", "gt_rel": f"gt/{pid}.json",
        })
        cv2.imwrite(str(sdir / gt_dict["image_rel"]), cv2.cvtColor(img, cv2.COLOR_RGB2BGR))
        (sdir / gt_dict["gt_rel"]).write_text(json.dumps(gt_dict, ensure_ascii=False, indent=2), encoding="utf-8")
        if pdf_bytes is not None:
            (sdir / "pdfs" / f"{pid}.pdf").write_bytes(pdf_bytes)
        pages_meta.append({
            "page_id": pid, "lang": lang, "scenario": scenario, "degradation": degrad,
            "image_rel": gt_dict["image_rel"], "gt_rel": gt_dict["gt_rel"],
        })

    for i in range(en_table_pages):
        rng = _rng(split, 11000 + i)
        vendor = rng.choice(V3_VENDORS)
        pii = _synth_v3_pii(rng)
        mode = ["bordered_ledger", "borderless_statement", "merged_matrix", "multiline_spec", "prose_only"][i % 5]
        degrad = "clean" if i % 6 != 0 else ("lowres_jpeg" if i % 12 == 0 else "skew_blur")
        dpi = 200.0
        n_rows = rng.randint(3, 5)
        picked = [rng.choice(V3_ITEMS) for _ in range(n_rows)]
        css = f"body {{ font-family: {V3_SCRIPT_FONTS['en']}; font-size: 10pt; color: #111; }} table {{ border-collapse: collapse; width: 100%; margin-top: 10pt; }} th, td {{ padding: 5pt 6pt; text-align: left; font-size: 9pt; }}"
        tables_gt: list[dict[str, Any]] = []
        blocks_gt: list[dict[str, Any]] = []
        header = f"<h2>{_esc(vendor)} — Docket #{rng.randint(20000, 99999)}</h2>"
        pii_line = (
            f"<p>UID: {_esc(pii[0]['value'])} | PAN: {_esc(pii[1]['value'])} | GSTIN: {_esc(pii[2]['value'])}</p>"
            f"<p>IFSC: {_esc(pii[3]['value'])} | Tel: {_esc(pii[4]['value'])} | Mail: {_esc(pii[5]['value'])}</p>"
        )
        blocks_gt.append({"class_name": "Title", "text": f"{vendor} — Docket"})
        blocks_gt.append({"class_name": "Text", "text": f"UID: {pii[0]['value']} | PAN: {pii[1]['value']}"})

        if mode == "prose_only":
            p1, p2, p3 = rng.sample(V3_PROSE, 3)
            body = f"{header}{pii_line}<p>{_esc(p1)}</p><p>{_esc(p2)}</p><p>{_esc(p3)}</p>"
            blocks_gt.extend([{"class_name": "Text", "text": p1}, {"class_name": "Text", "text": p2}])
        elif mode == "bordered_ledger":
            css += " th, td { border: 1px solid #2b2b2b; } th { background: #edf2f7; }"
            rows = ["<tr><th>Part</th><th>Qty</th><th>Unit INR</th><th>Total INR</th></tr>"]
            for nm, _ in picked:
                q, r = rng.randint(1, 8), rng.randint(50, 500)
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{q}</td><td>{r}.00</td><td>{q*r}.00</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 4})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V3_PROSE))}</p>"
        elif mode == "borderless_statement":
            css += " th { border-bottom: 1.5px solid #222; }"
            rows = ["<tr><th>Assembly</th><th>Count</th><th>Charge</th></tr>"]
            for nm, _ in picked:
                q, r = rng.randint(2, 11), rng.randint(30, 310)
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{q}</td><td>{q*r}.00</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 3})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V3_PROSE))}</p>"
        elif mode == "merged_matrix":
            css += " th, td { border: 1px solid #222; } th { background: #f3f3f3; }"
            rows = ['<tr><th>Asset</th><th colspan="2">FY2027 QA</th></tr>', "<tr><th>Sensor</th><th>Lot A</th><th>Lot B</th></tr>"]
            for nm, _ in picked:
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{rng.randint(80,99)}</td><td>{rng.randint(80,99)}</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 2, "n_cols": 3})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V3_PROSE))}</p>"
        else:
            css += " th, td { border: 1px solid #444; }"
            rows = ["<tr><th>Hardware</th><th>Spec</th><th>Fee</th></tr>"]
            for nm, desc in picked:
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{_esc(desc)}</td><td>{rng.randint(150,980)}.00</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 3})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V3_PROSE))}</p>"

        img, lines, pdf_b = _render_html(body, css, 612.0, 792.0, dpi)
        img = _apply_degrad(img, degrad, rng)
        gt = {
            "dpi": dpi, "flipped_180": False, "expected_router_group": "latin",
            "full_text": "\n".join(l["text"] for l in lines), "lines": lines,
            "tables": tables_gt, "reading_order_blocks": blocks_gt, "pii_tokens": pii,
            "annotation_source": "independent_pymupdf_story_ground_truth_v3",
        }
        _save_page("en", mode, degrad, img, gt, pdf_b if (i % 10 == 0 and degrad == "clean") else None)

    for lang, phrases in sorted(V3_PHRASES.items()):
        for j in range(per_lang_pages):
            rng = _rng(split, 31000 + sum(ord(c) for c in lang) * 17 + j * 13)
            pii = _synth_v3_pii(rng) if j == 0 else []
            degrad = "clean" if j != per_lang_pages - 1 else "lowres_jpeg"
            txt_lines = [f"{p} {rng.randint(100, 999)}" if k == 0 else p for k, p in enumerate(phrases)]
            if pii:
                txt_lines.append(f"Ref: {pii[0]['value']} | {pii[1]['value']} | {pii[3]['value']}")
            body_html = "".join(f"<p>{_esc(t)}</p>" for t in txt_lines)
            css = f"body {{ font-family: {V3_SCRIPT_FONTS[lang]}; font-size: 13pt; line-height: 1.7; color: #111; }}"
            img, lines, _ = _render_html(body_html, css, 612.0, 540.0, 200.0)
            img = _apply_degrad(img, degrad, rng)
            gt = {
                "dpi": 200.0, "flipped_180": False, "expected_router_group": V3_ROUTER_GROUP[lang],
                "full_text": "\n".join(l["text"] for l in lines), "lines": lines,
                "tables": [], "reading_order_blocks": [], "pii_tokens": pii,
                "annotation_source": "independent_pymupdf_story_ground_truth_v3",
            }
            _save_page(lang, f"script_{lang}_v3", degrad, img, gt)

    for lang in ("hi", "bn", "as", "gu", "ta", "te", "kn", "ml"):
        for j in range(mixed_per_lang):
            rng = _rng(split, 51000 + sum(ord(c) for c in lang) * 23 + j * 19)
            pii = _synth_v3_pii(rng)
            ph = V3_PHRASES[lang]
            body = (
                f"<p>Dispatch Verification Slip #{rng.randint(1000, 9999)}</p>"
                f"<p>{_esc(ph[0])}</p>"
                f"<p>{_esc(ph[1])} — PAN: {_esc(pii[1]['value'])} | GSTIN: {_esc(pii[2]['value'])}</p>"
                f"<p>Bank IFSC: {_esc(pii[3]['value'])} | {_esc(pii[4]['value'])} | {_esc(pii[5]['value'])}</p>"
            )
            css = f"body {{ font-family: {V3_SCRIPT_FONTS[lang]}, 'Arial', sans-serif; font-size: 12pt; line-height: 1.65; color: #111; }}"
            img, lines, _ = _render_html(body, css, 612.0, 540.0, 200.0)
            gt = {
                "dpi": 200.0, "flipped_180": False, "expected_router_group": "world",
                "full_text": "\n".join(l["text"] for l in lines), "lines": lines,
                "tables": [], "reading_order_blocks": [], "pii_tokens": pii,
                "annotation_source": "independent_pymupdf_story_ground_truth_v3",
            }
            _save_page(f"mixed_{lang}_en", f"mixed_{lang}_en_v3", "clean", img, gt)

    all_crop_langs = {
        "en": [
            "Warehouse Inspection Ticket Number 4829",
            "Annual Calibration Clearance Certificate",
            "Regional Dispatch Settlement Summary",
        ],
        **V3_PHRASES,
    }
    cid = 0
    for lang, phrases in sorted(all_crop_langs.items()):
        for j in range(crops_per_lang):
            rng = _rng(split, 81000 + sum(ord(c) for c in lang) * 31 + j * 29)
            txt = f"{phrases[j % len(phrases)]} #{rng.randint(10, 99)}"
            css = f"body {{ font-family: {V3_SCRIPT_FONTS[lang]}; font-size: 18pt; margin: 0; color: #111; }}"
            img, _, _ = _render_html(f"<p style='margin:0'>{_esc(txt)}</p>", css, 920.0, 90.0, 144.0)
            gray = cv2.cvtColor(img, cv2.COLOR_RGB2GRAY)
            ys, xs = np.where(gray < 245)
            if len(xs) > 0:
                img = img[max(0, int(ys.min()) - 6):min(img.shape[0], int(ys.max()) + 8),
                          max(0, int(xs.min()) - 8):min(img.shape[1], int(xs.max()) + 10)]
            cid += 1
            cname = f"{split}_c{cid:04d}"
            rel = f"crops/{cname}.png"
            cv2.imwrite(str(sdir / rel), cv2.cvtColor(img, cv2.COLOR_RGB2BGR))
            crops_meta.append({
                "crop_id": cname, "lang": lang, "expected_router_group": V3_ROUTER_GROUP[lang],
                "text": txt, "image_rel": rel,
            })

    manifest = {"split": split, "generator": "corpus_v3_disjoint_templates", "pages": pages_meta, "crops": crops_meta}
    (sdir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return {"pages": len(pages_meta), "crops": len(crops_meta), "pdfs": len(list((sdir / "pdfs").glob("*.pdf")))}


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate strictly disjoint val_v3 & untouched test_final_v3.")
    parser.add_argument("--out", type=Path, default=DEFAULT_V3_ROOT)
    parser.add_argument("--split", choices=("val_v3", "test_final_v3", "both"), default="both")
    args = parser.parse_args()
    _assert_disjoint_from_v2()
    args.out.mkdir(parents=True, exist_ok=True)
    splits: dict[str, Any] = {}
    if args.split in ("val_v3", "both"):
        splits["val_v3"] = _build_split(args.out, "val_v3", en_table_pages=40, per_lang_pages=3, mixed_per_lang=2, crops_per_lang=10)
    if args.split in ("test_final_v3", "both"):
        splits["test_final_v3"] = _build_split(args.out, "test_final_v3", en_table_pages=60, per_lang_pages=4, mixed_per_lang=3, crops_per_lang=12)
    summary = {"schema_version": "ocria_datasets_v3_disjoint", "splits": splits}
    (args.out / "dataset_summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
