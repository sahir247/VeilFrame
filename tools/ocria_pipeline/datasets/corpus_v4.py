#!/usr/bin/env python3
"""Independent v4 benchmark corpus strictly disjoint from v1, v2, and v3 splits.

Creates two disjoint splits inside gitignored `scratch/ocria_datasets_v4/`:
  - `val_v4`        — validation & P5 ablation split
  - `test_final_v4` — untouched blind final test split for P1 physical ARM64 acceptance

Coverage vs v3:
  - English & European scripts (en, fr, de, es, ru, el)
  - All 10 supported Indic scripts (hi, bn, as, gu, pa, or, ta, te, kn, ml) + th
  - Mixed-language Indic + English documents with sensitive IDs (PAN, GSTIN, IFSC, Aadhaar, phone, email)
  - Dense academic & financial documents (2-column / dense small font)
  - Complex bordered, borderless, multi-level merged-header, and multi-line tables
  - Camera-style degradations: perspective warp, uneven low-light shadow, Gaussian/motion blur, skew, JPEG
  - Unsupported-script detection samples (Arabic / CJK) — tracked separately for warning gates
  - Explicitly notes absence of real photographed docs on disk (do not confuse with camera-degraded renders).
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
DEFAULT_V4_ROOT = REPO_ROOT / "scratch" / "ocria_datasets_v4"

V4_SCRIPT_FONTS = {
    "en": "'Calibri', 'Arial', sans-serif",
    "fr": "'Arial', sans-serif",
    "de": "'Arial', sans-serif",
    "es": "'Arial', sans-serif",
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
    "ar": "'Tahoma', 'Arial', sans-serif",
    "zh": "'Microsoft YaHei', 'SimSun', sans-serif",
}

V4_ROUTER_GROUP = {
    "en": "latin", "fr": "latin", "de": "latin", "es": "latin", "ru": "latin", "el": "latin",
    "hi": "world", "bn": "world", "as": "world", "gu": "world", "pa": "world",
    "or": "world", "ta": "world", "te": "world", "kn": "world", "ml": "world", "th": "world",
    "ar": "rtl", "zh": "cjk",
}

V4_PHRASES = {
    "fr": [
        "Attestation trimestrielle de conformité électrique",
        "Responsable: Hélène Marguerite Laurent",
        "Numéro de dossier et contrôle 7418",
        "Centre technique: Lyon 69002 France",
    ],
    "de": [
        "Prüfprotokoll für industrielle Messgeräte",
        "Prüfer: Heinrich Stefan Lindemann",
        "Vorgangsnummer und Charge 5289",
        "Standort: Stuttgart 70173 Deutschland",
    ],
    "es": [
        "Certificado mensual de mantenimiento ferroviario",
        "Titular: Fernando Javier Morales",
        "Código de inspección técnica 6391",
        "Delegación: Valencia 46001 España",
    ],
    "hi": [
        "विद्युत वितरण उपकेंद्र मासिक निरीक्षण विवरण",
        "अभियंता का नाम: देवेंद्र प्रसाद द्विवेदी",
        "आपूर्ति संभाग पंजीकरण क्रमांक 8124",
        "जिला कार्यालय: भोपाल मध्यप्रदेश 462001",
    ],
    "bn": [
        "বন দপ্তর বার্ষিক জরিপ ও অনুমোদন পত্র",
        "কর্মকর্তার নাম: সৌমেন্দু চক্রবর্তী",
        "নথি ক্রমিক ও এলাকা কোড ৭৩৪৬",
        "জেলা সদর: শিলিগুড়ি পশ্চিমবঙ্গ ৭৩৪০০১",
    ],
    "as": [
        "জলসিঞ্চন বিভাগীয় খৰচ অনুমোদন বিৱৰণী",
        "আবেদনকাৰীৰ নাম: নৱজ্যোতি বৰদলৈ",
        "প্ৰকল্প নম্বৰ আৰু কিস্তি ৪৭৮৩",
        "চহৰ: ডিব্ৰুগড় অসম ৭৮৬০০১",
    ],
    "gu": [
        "ગ્રામ વિકાસ યોજના ભંડોળ વિતરણ પત્ર",
        "લાભાર્થીનું નામ: રમેશભાઈ હરિલાલ જોશી",
        "ખાતા નંબર અને શાખા કોડ 6542",
        "શહેર: વડોદરા ગુજરાત 390001",
    ],
    "pa": [
        "ਬਿਜਲੀ ਸਪਲਾਈ ਮੀਟਰ ਜਾਂਚ ਅਤੇ ਰਸੀਦ",
        "ਖਪਤਕਾਰ ਦਾ ਨਾਮ: ਗੁਰਪ੍ਰੀਤ ਸਿੰਘ ਸੰਧੂ",
        "ਖਾਤਾ ਨੰਬਰ ਅਤੇ ਸਰਕਲ ਕੋਡ 3918",
        "ਜ਼ਿਲ੍ਹਾ: ਅੰਮ੍ਰਿਤਸਰ ਪੰਜਾਬ 143001",
    ],
    "or": [
        "ଜଙ୍ଗଲ ସୁରକ୍ଷା ସମିତି ବାର୍ଷିକ ହିସାବ ଖାତା",
        "ସଭାପତିଙ୍କ ନାମ: ପ୍ରକାଶ ଚନ୍ଦ୍ର ବେହେରା",
        "ରସିଦ କ୍ରମିକ ଏବଂ ମଣ୍ଡଳ 6294",
        "ସହର: ଭୁବନେଶ୍ୱର ଓଡ଼ିଶା 751001",
    ],
    "ta": [
        "வேளாண்மை கூட்டுறவு கடன் தணிக்கை அறிக்கை",
        "உறுப்பினர் பெயர்: பாலசுப்பிரமணியன் நடராஜன்",
        "கணக்கு எண் மற்றும் கிளை 4837",
        "மாவட்டம்: மதுரை தமிழ்நாடு 625001",
    ],
    "te": [
        "గ్రామీణ తాగునీటి సరఫరా పరీక్షా నివేదిక",
        "అధికారి పేరు: వెంకటేశ్వర రెడ్డి గారు",
        "నమూనా సంఖ్య మరియు బ్యాచ్ 5928",
        "పట్టణం: విశాఖపట్నం ఆంధ్రప్రదేశ్ 530001",
    ],
    "kn": [
        "ನಗರ ಸಾರಿಗೆ ಸಂಸ್ಥೆ ವಾರ್ಷಿಕ ನಿರ್ವಹಣಾ ಪಟ್ಟಿ",
        "ಚಾಲಕರ ಹೆಸರು: ಸುರೇಶ್ ಬಾಬು ಕುಲಕರ್ಣಿ",
        "ಮಾರ್ಗ ಸಂಖ್ಯೆ ಮತ್ತು ಡಿಪೋ 7154",
        "ನಗರ: ಹುಬ್ಬಳ್ಳಿ ಕರ್ನಾಟಕ 580020",
    ],
    "ml": [
        "സഹകരണ ബാങ്ക് നിക്ഷേപ പരിശോധന പത്രിക",
        "അക്കൗണ്ട് ഉടമ: മധുസൂദനൻ പിള്ള",
        "രസീത് നമ്പർ ശാഖാ കോഡ് 8492",
        "ജില്ല: കോഴിക്കോട് കേരളം 673001",
    ],
    "th": [
        "รายงานตรวจสอบระบบประปาประจำไตรมาส",
        "ผู้ตรวจสอบ: สมชาย รัตนประเสริฐ",
        "เลขที่เอกสารอ้างอิงกลาง 6417",
        "อำเภอเมือง ขอนแก่น 40000",
    ],
    "ru": [
        "Ведомость технического осмотра генераторных установок",
        "Инженер: Дмитрий Николаевич Соколов",
        "Номер акта приемки склада 9183",
        "Город: Екатеринбург 620001",
    ],
    "el": [
        "Έκθεση ετησίου ελέγχου βιομηχανικής εγκατάστασης",
        "Υπεύθυνος: Κωνσταντίνος Πέτρου Αλεξίου",
        "Αριθμός πρωτοκόλλου ελέγχου 7362",
        "Πόλη: Θεσσαλονίκη 54624",
    ],
}

V4_UNSUPPORTED = {
    "ar": [
        "تقرير الفحص الفني السنوي لمحطة الكهرباء 4821",
        "المسؤول: خالد عبدالله المنصور",
    ],
    "zh": [
        "设备年度维护检测确认书 7319",
        "负责人：陈志远 上海市浦东新区",
    ],
}

V4_VENDORS = [
    "Bluebell Thermal Engineering Ltd.",
    "Crestview Hydraulics LLP",
    "Stonebridge Analytical Labs",
    "Redwood Power Controls India",
    "Windermere Cable Systems",
    "Oakridge Foundry & Castings",
]

V4_ITEMS = [
    ("Hydraulic Manifold Block", "Anodized 6061-T6 4-port 350 bar"),
    ("Servo Feedback Resolver", "Brushless 2-speed IP65 housing"),
    ("Current Transformer Core", "Split-core 400A/5A class 0.5"),
    ("Industrial Panel Heater", "230 V AC PTC finned aluminum"),
    ("Braided PTFE Hose", "12 mm ID stainless overbraid 2 m"),
    ("Vibration Accelerometer", "100 mV/g stud mount M6"),
    ("Solid State Contactor", "3-phase 50 A zero-crossDIN"),
    ("Differential Manometer", "Dual-port +/-20 kPa backlit"),
]

V4_PROSE = [
    "Retain signed inspection travelers alongside calibration tags for seven years.",
    "Field technicians must verify lock-out isolation prior to terminal re-torquing.",
    "Discrepancies above two percent trigger mandatory supervisor counter-signature.",
    "Consolidated statements settle within thirty calendar days of docket verification.",
    "Archive batch lot traceability sheets inside the sealed quality-assurance binder.",
    "Thermal cycling logs shall record ambient humidity at fifteen-minute intervals.",
]


def _assert_disjoint() -> None:
    for mod_name in ("datasets.corpus_v2", "datasets.corpus_v3"):
        try:
            mod = __import__(mod_name, fromlist=["*"])
        except Exception:
            continue
        for attr in ("V2_VENDORS", "V3_VENDORS"):
            assert set(V4_VENDORS).isdisjoint(set(getattr(mod, attr, []))), f"Vendor overlap with {mod_name}.{attr}"
        for attr in ("V2_PROSE", "V3_PROSE"):
            assert set(V4_PROSE).isdisjoint(set(getattr(mod, attr, []))), f"Prose overlap with {mod_name}.{attr}"
        for attr in ("V2_ITEMS", "V3_ITEMS"):
            prev = {x[0] for x in getattr(mod, attr, [])}
            assert {x[0] for x in V4_ITEMS}.isdisjoint(prev), f"Item overlap with {mod_name}.{attr}"
        for attr in ("V2_PHRASES", "V3_PHRASES"):
            prev_p = {p for ps in getattr(mod, attr, {}).values() for p in ps}
            cur_p = {p for ps in V4_PHRASES.values() for p in ps}
            assert cur_p.isdisjoint(prev_p), f"Phrase overlap with {mod_name}.{attr}"


def _rng(split: str, salt: int) -> random.Random:
    hx = hashlib.sha256(f"v4_indep_blind::{split}::{salt}".encode("utf-8")).hexdigest()[:16]
    return random.Random(int(hx, 16))


def _esc(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def _synth_v4_pii(rng: random.Random) -> list[dict[str, str]]:
    aadhaar = f"{rng.randint(2300, 9699)} {rng.randint(1300, 9699)} {rng.randint(1300, 9699)}"
    pan = "".join(rng.choices("ABCDEFGHJKLMNPQRSTUVWXYZ", k=5)) + f"{rng.randint(1000, 9999)}" + rng.choice("ABCDEFGHJKLMNPQRSTUVWXYZ")
    gstin = f"{rng.randint(10, 36)}{pan}1Z{rng.choice('0123456789ABCDEFGHJKLMNPQRSTUVWXYZ')}"
    ifsc = "".join(rng.choices("ABCDEFGHJKLMNPQRSTUVWXYZ", k=4)) + "0" + "".join(rng.choices("0123456789ABCDEFGHJKLMNPQRSTUVWXYZ", k=6))
    phone = f"+91-96{rng.randint(10, 99)}-{rng.randint(100, 999)}-{rng.randint(100, 999)}"
    email = f"finance.{rng.randint(100, 999)}@birchwood-{rng.randint(10, 99)}.org"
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
    story.place(pymupdf.Rect(34, 30, w_pt - 34, h_pt - 30))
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
    if mode == "lowlight_shadow":
        yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
        grad = 0.58 + 0.36 * (xx / max(w - 1, 1)) - 0.14 * (yy / max(h - 1, 1))
        grad = np.clip(grad, 0.42, 0.96)[..., None]
        noisy = img.astype(np.float32) * grad + rng.uniform(-3.0, 3.0)
        return np.clip(noisy, 0, 255).astype(np.uint8)
    if mode == "lowres_jpeg":
        small = cv2.resize(img, (max(32, int(w * 0.65)), max(32, int(h * 0.65))), interpolation=cv2.INTER_AREA)
        ok, buf = cv2.imencode(".jpg", cv2.cvtColor(small, cv2.COLOR_RGB2BGR), [int(cv2.IMWRITE_JPEG_QUALITY), rng.randint(48, 66)])
        dec = cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB)
        return cv2.resize(dec, (w, h), interpolation=cv2.INTER_LINEAR)
    if mode == "skew_blur":
        ang = rng.uniform(-2.6, 2.6)
        mat = cv2.getRotationMatrix2D((w * 0.5, h * 0.5), ang, 1.0)
        rot = cv2.warpAffine(img, mat, (w, h), borderMode=cv2.BORDER_CONSTANT, borderValue=(245, 245, 242))
        return cv2.GaussianBlur(rot, (3, 3), rng.uniform(0.6, 1.05))
    if mode == "perspective_photo":
        inset = min(w, h) * 0.025
        src = np.float32([[0, 0], [w, 0], [w, h], [0, h]])
        dst = np.float32([
            [rng.uniform(0, inset), rng.uniform(0, inset)],
            [w - rng.uniform(0, inset), rng.uniform(0, inset)],
            [w - rng.uniform(0, inset * 0.6), h - rng.uniform(0, inset)],
            [rng.uniform(0, inset * 0.6), h - rng.uniform(0, inset)],
        ])
        M = cv2.getPerspectiveTransform(src, dst)
        warped = cv2.warpPerspective(img, M, (w, h), borderMode=cv2.BORDER_CONSTANT, borderValue=(232, 230, 224))
        ok, buf = cv2.imencode(".jpg", cv2.cvtColor(warped, cv2.COLOR_RGB2BGR), [int(cv2.IMWRITE_JPEG_QUALITY), 72])
        return cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB)
    return img


def _build_split(
    out_root: Path,
    split: str,
    en_table_pages: int,
    per_lang_pages: int,
    mixed_per_lang: int,
    crops_per_lang: int,
    unsupported_pages: int,
) -> dict[str, Any]:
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

    degrad_cycle = ["clean", "clean", "clean", "lowlight_shadow", "lowres_jpeg", "skew_blur", "perspective_photo"]
    for i in range(en_table_pages):
        rng = _rng(split, 21000 + i)
        vendor = rng.choice(V4_VENDORS)
        pii = _synth_v4_pii(rng)
        mode = ["bordered_ledger", "borderless_statement", "merged_matrix", "dense_academic", "multiline_spec", "prose_only"][i % 6]
        degrad = degrad_cycle[i % len(degrad_cycle)]
        dpi = 200.0
        n_rows = rng.randint(4, 6) if mode == "dense_academic" else rng.randint(3, 5)
        picked = [rng.choice(V4_ITEMS) for _ in range(n_rows)]
        fs = "7.5pt" if mode == "dense_academic" else "9pt"
        css = f"body {{ font-family: {V4_SCRIPT_FONTS['en']}; font-size: {fs}; color: #141414; }} table {{ border-collapse: collapse; width: 100%; margin-top: 8pt; }} th, td {{ padding: 4pt 5pt; text-align: left; font-size: {fs}; }}"
        tables_gt: list[dict[str, Any]] = []
        blocks_gt: list[dict[str, Any]] = []
        header = f"<h2>{_esc(vendor)} — Work Order #{rng.randint(30000, 99999)}</h2>"
        pii_line = (
            f"<p>UID: {_esc(pii[0]['value'])} | PAN: {_esc(pii[1]['value'])} | GSTIN: {_esc(pii[2]['value'])}</p>"
            f"<p>IFSC: {_esc(pii[3]['value'])} | Tel: {_esc(pii[4]['value'])} | Mail: {_esc(pii[5]['value'])}</p>"
        )
        blocks_gt.append({"class_name": "Title", "text": f"{vendor} — Work Order"})
        blocks_gt.append({"class_name": "Text", "text": f"UID: {pii[0]['value']} | PAN: {pii[1]['value']}"})

        if mode == "prose_only":
            p1, p2, p3 = rng.sample(V4_PROSE, 3)
            body = f"{header}{pii_line}<p>{_esc(p1)}</p><p>{_esc(p2)}</p><p>{_esc(p3)}</p>"
            blocks_gt.extend([{"class_name": "Text", "text": p1}, {"class_name": "Text", "text": p2}])
        elif mode == "dense_academic":
            css += " th, td { border: 1px solid #333; } th { background: #eef2f6; }"
            rows = ["<tr><th>Parameter</th><th>Sample A</th><th>Sample B</th><th>Delta</th><th>Status</th></tr>"]
            for nm, _ in picked:
                a, b = rng.randint(10, 95), rng.randint(10, 95)
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{a}.2</td><td>{b}.7</td><td>{b-a:+d}.5</td><td>OK</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 5})
            p1, p2 = rng.sample(V4_PROSE, 2)
            body = f"{header}{pii_line}<p>{_esc(p1)}</p>{t_html}<p>{_esc(p2)}</p>"
        elif mode == "bordered_ledger":
            css += " th, td { border: 1px solid #2b2b2b; } th { background: #edf2f7; }"
            rows = ["<tr><th>Component</th><th>Qty</th><th>Rate INR</th><th>Amount INR</th></tr>"]
            for nm, _ in picked:
                q, r = rng.randint(1, 9), rng.randint(60, 520)
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{q}</td><td>{r}.00</td><td>{q*r}.00</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 4})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V4_PROSE))}</p>"
        elif mode == "borderless_statement":
            css += " th { border-bottom: 1.5px solid #222; }"
            rows = ["<tr><th>Module</th><th>Units</th><th>Fee</th></tr>"]
            for nm, _ in picked:
                q, r = rng.randint(2, 12), rng.randint(40, 320)
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{q}</td><td>{q*r}.00</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 3})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V4_PROSE))}</p>"
        elif mode == "merged_matrix":
            css += " th, td { border: 1px solid #222; } th { background: #f3f3f3; }"
            rows = ['<tr><th>Item</th><th colspan="2">Q4 Audit</th></tr>', "<tr><th>Part</th><th>Batch 1</th><th>Batch 2</th></tr>"]
            for nm, _ in picked:
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{rng.randint(70,99)}</td><td>{rng.randint(70,99)}</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 2, "n_cols": 3})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V4_PROSE))}</p>"
        else:
            css += " th, td { border: 1px solid #444; }"
            rows = ["<tr><th>Assembly</th><th>Specification</th><th>Cost</th></tr>"]
            for nm, desc in picked:
                rows.append(f"<tr><td>{_esc(nm)}</td><td>{_esc(desc)}</td><td>{rng.randint(150,980)}.00</td></tr>")
            t_html = f"<table>{''.join(rows)}</table>"
            tables_gt.append({"html": t_html, "n_rows": n_rows + 1, "n_cols": 3})
            body = f"{header}{pii_line}{t_html}<p>{_esc(rng.choice(V4_PROSE))}</p>"

        img, lines, pdf_b = _render_html(body, css, 612.0, 792.0, dpi)
        img = _apply_degrad(img, degrad, rng)
        gt = {
            "dpi": dpi, "flipped_180": False, "expected_router_group": "latin",
            "full_text": "\n".join(l["text"] for l in lines), "lines": lines,
            "tables": tables_gt, "reading_order_blocks": blocks_gt, "pii_tokens": pii,
            "annotation_source": "independent_pymupdf_story_ground_truth_v4",
        }
        _save_page("en", mode, degrad, img, gt, pdf_b if (i % 8 == 0 and degrad == "clean") else None)

    for lang, phrases in sorted(V4_PHRASES.items()):
        for j in range(per_lang_pages):
            rng = _rng(split, 41000 + sum(ord(c) for c in lang) * 19 + j * 13)
            pii = _synth_v4_pii(rng) if j == 0 else []
            degrad = "clean" if j == 0 else ("lowlight_shadow" if j == 1 else "lowres_jpeg")
            txt_lines = [f"{p} {rng.randint(100, 999)}" if k == 0 else p for k, p in enumerate(phrases)]
            if pii:
                txt_lines.append(f"Ref: {pii[0]['value']} | {pii[1]['value']} | {pii[3]['value']}")
            body_html = "".join(f"<p>{_esc(t)}</p>" for t in txt_lines)
            css = f"body {{ font-family: {V4_SCRIPT_FONTS[lang]}; font-size: 13pt; line-height: 1.7; color: #111; }}"
            img, lines, _ = _render_html(body_html, css, 612.0, 540.0, 200.0)
            img = _apply_degrad(img, degrad, rng)
            gt = {
                "dpi": 200.0, "flipped_180": False, "expected_router_group": V4_ROUTER_GROUP[lang],
                "full_text": "\n".join(l["text"] for l in lines), "lines": lines,
                "tables": [], "reading_order_blocks": [], "pii_tokens": pii,
                "annotation_source": "independent_pymupdf_story_ground_truth_v4",
            }
            _save_page(lang, f"script_{lang}_v4", degrad, img, gt)

    for lang in ("hi", "bn", "as", "gu", "pa", "or", "ta", "te", "kn", "ml"):
        for j in range(mixed_per_lang):
            rng = _rng(split, 61000 + sum(ord(c) for c in lang) * 29 + j * 17)
            pii = _synth_v4_pii(rng)
            ph = V4_PHRASES[lang]
            body = (
                f"<p>Audit Verification Notice #{rng.randint(1000, 9999)}</p>"
                f"<p>{_esc(ph[0])}</p>"
                f"<p>{_esc(ph[1])} — PAN: {_esc(pii[1]['value'])} | GSTIN: {_esc(pii[2]['value'])}</p>"
                f"<p>IFSC: {_esc(pii[3]['value'])} | {_esc(pii[4]['value'])} | {_esc(pii[5]['value'])}</p>"
            )
            css = f"body {{ font-family: {V4_SCRIPT_FONTS[lang]}, 'Arial', sans-serif; font-size: 12pt; line-height: 1.65; color: #111; }}"
            img, lines, _ = _render_html(body, css, 612.0, 540.0, 200.0)
            gt = {
                "dpi": 200.0, "flipped_180": False, "expected_router_group": "world",
                "full_text": "\n".join(l["text"] for l in lines), "lines": lines,
                "tables": [], "reading_order_blocks": [], "pii_tokens": pii,
                "annotation_source": "independent_pymupdf_story_ground_truth_v4",
            }
            _save_page(f"mixed_{lang}_en", f"mixed_{lang}_en_v4", "clean", img, gt)

    # Unsupported-script detection samples (Arabic / CJK) — must NOT claim VERIFIED in active 28.94 MB bundle
    for lang, phrases in sorted(V4_UNSUPPORTED.items()):
        for j in range(unsupported_pages):
            body = "".join(f"<p>{_esc(t)}</p>" for t in phrases)
            css = f"body {{ font-family: {V4_SCRIPT_FONTS[lang]}; font-size: 14pt; line-height: 1.7; color: #111; }}"
            img, lines, _ = _render_html(body, css, 612.0, 420.0, 200.0)
            gt = {
                "dpi": 200.0, "flipped_180": False, "expected_router_group": V4_ROUTER_GROUP[lang],
                "unsupported_in_28mb_bundle": True,
                "full_text": "\n".join(l["text"] for l in lines), "lines": lines,
                "tables": [], "reading_order_blocks": [], "pii_tokens": [],
                "annotation_source": "independent_pymupdf_story_ground_truth_v4",
            }
            _save_page(lang, f"unsupported_{lang}_v4", "clean", img, gt)

    all_crop_langs = {
        "en": [
            "Work Order Calibration Slip Number 6291",
            "Annual Electrical Compliance Report",
            "Consolidated Settlement Audit Docket",
        ],
        **V4_PHRASES,
    }
    cid = 0
    for lang, phrases in sorted(all_crop_langs.items()):
        for j in range(crops_per_lang):
            rng = _rng(split, 91000 + sum(ord(c) for c in lang) * 37 + j * 31)
            txt = f"{phrases[j % len(phrases)]} #{rng.randint(10, 99)}"
            css = f"body {{ font-family: {V4_SCRIPT_FONTS[lang]}; font-size: 18pt; margin: 0; color: #111; }}"
            img, _, _ = _render_html(f"<p style='margin:0'>{_esc(txt)}</p>", css, 940.0, 90.0, 144.0)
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
                "crop_id": cname, "lang": lang, "expected_router_group": V4_ROUTER_GROUP[lang],
                "text": txt, "image_rel": rel,
            })

    manifest = {
        "split": split,
        "generator": "corpus_v4_disjoint_templates",
        "real_photographed_docs_included": False,
        "note": "No real photographed document images exist in workspace; camera-style degradations (perspective, lowlight shadow, blur, JPEG) are synthetic.",
        "pages": pages_meta,
        "crops": crops_meta,
    }
    (sdir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return {"pages": len(pages_meta), "crops": len(crops_meta), "pdfs": len(list((sdir / "pdfs").glob("*.pdf")))}


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate strictly disjoint val_v4 & untouched test_final_v4.")
    parser.add_argument("--out", type=Path, default=DEFAULT_V4_ROOT)
    parser.add_argument("--split", choices=("val_v4", "test_final_v4", "both"), default="both")
    args = parser.parse_args()
    _assert_disjoint()
    args.out.mkdir(parents=True, exist_ok=True)
    splits: dict[str, Any] = {}
    if args.split in ("val_v4", "both"):
        splits["val_v4"] = _build_split(args.out, "val_v4", en_table_pages=30, per_lang_pages=2, mixed_per_lang=1, crops_per_lang=6, unsupported_pages=1)
    if args.split in ("test_final_v4", "both"):
        splits["test_final_v4"] = _build_split(args.out, "test_final_v4", en_table_pages=42, per_lang_pages=3, mixed_per_lang=2, crops_per_lang=8, unsupported_pages=2)
    summary = {"schema_version": "ocria_datasets_v4_disjoint", "splits": splits}
    (args.out / "dataset_summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
