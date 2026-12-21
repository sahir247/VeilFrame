"""Phase 2 verification tests & golden fixture capture for OCRia-nano-1.5."""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import pymupdf
import pytest
from PIL import Image, ImageDraw, ImageFont

PIPELINE_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PIPELINE_DIR.parents[1]
MODELS_DIR = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0"
FIXTURES_DIR = REPO_ROOT / "scratch" / "ocria_eval" / "golden_fixtures"

if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from golden_ref.engine import OcriaOptions, OcriaReferenceEngine, save_golden_fixture
from golden_ref.img_ops import crop_quad, rgb_to_gray
from golden_ref.router_and_rec import clean_latin, is_junk, visual_to_logical
from golden_ref.table_pipeline import (
    AxialGridHead,
    LayoutUnit,
    detect_rules,
    input_with_side,
    unit_features,
)


def _skip_if_no_models() -> None:
    if not (MODELS_DIR / "det.onnx").is_file():
        pytest.skip("OCRia-nano-1.5 models not present in scratch/ocria_models/raw_v1.5.0")


def _font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = (
        [r"C:\Windows\Fonts\arialbd.ttf", r"C:\Windows\Fonts\calibrib.ttf"]
        if bold
        else [r"C:\Windows\Fonts\arial.ttf", r"C:\Windows\Fonts\calibri.ttf"]
    )
    for c in candidates:
        if Path(c).is_file():
            return ImageFont.truetype(c, size)
    return ImageFont.load_default()


def test_unicode_cleanup_and_bidi() -> None:
    assert clean_latin("REPՍBLQՍE") == "REPUBLQUE"
    assert clean_latin("(UA०८)") == "(UA08)"
    assert clean_latin("α = 0.05") == "α = 0.05"
    assert is_junk("...", 0.99)
    assert is_junk("a", 0.50)
    assert not is_junk("a", 0.92)
    logical = visual_to_logical("ןחבמ םולש")
    assert logical == "שלום מבחן"


def test_axial_tnet_and_feature_dimensions() -> None:
    _skip_if_no_models()
    head, hdr = AxialGridHead.from_tnet_bin(MODELS_DIR / "tablenet_axial.bin")
    assert hdr["feat_dim"] == 68
    import torch

    gf = torch.zeros((3, 4, 263), dtype=torch.float32)
    with torch.no_grad():
        mr, md, hd = head(gf)
    assert mr.shape == (3 * 3,)
    assert md.shape == (2 * 4,)
    assert hd.shape == (3 * 4,)
    assert torch.isfinite(mr).all()
    assert torch.isfinite(md).all()
    assert torch.isfinite(hd).all()

    gray = np.full((600, 500), 255, dtype=np.uint8)
    gray[150:153, 50:450] = 0
    gray[200:203, 50:450] = 0
    rules = detect_rules(gray, scale=2.0)
    assert len(rules.h) >= 2
    u1 = LayoutUnit(bx=[40.0, 60.0, 180.0, 74.0], pbox=[40.0, 60.0, 180.0, 74.0], text="Item Price", h=14.0, bold=True)
    u2 = LayoutUnit(bx=[190.0, 60.0, 260.0, 74.0], pbox=[190.0, 60.0, 260.0, 74.0], text="125.00", h=14.0, bold=False)
    feats = unit_features([u1, u2], (250.0, 300.0), rules)
    assert feats.shape == (2, 68)
    assert np.isfinite(feats).all()
    canvas, boxes, valid = input_with_side(gray, [u1.pbox, u2.pbox], dpi=144.0, side=768)
    assert canvas.shape == (1, 1, 768, 768)
    assert boxes.shape == (1, 2, 4)
    assert valid.shape == (1, 2)


def _render_invoice_image() -> np.ndarray:
    img = Image.new("RGB", (1400, 1800), (255, 255, 255))
    draw = ImageDraw.Draw(img)
    draw.text((100, 80), "ACME CLOUD ANALYTICS INVOICE", fill=(0, 0, 0), font=_font(44, bold=True))
    draw.text((100, 160), "Invoice Number: INV-2026-0419   Date: December 14, 2026", fill=(20, 20, 20), font=_font(28))
    draw.text((100, 210), "Billed To: VeilFrame Privacy Research Group", fill=(20, 20, 20), font=_font(28))

    # Draw bordered 4x3 table
    x_cols = [100, 560, 820, 1080, 1300]
    y_rows = [320, 410, 500, 590, 680]
    for y in y_rows:
        draw.line([(x_cols[0], y), (x_cols[-1], y)], fill=(0, 0, 0), width=3)
    for x in x_cols:
        draw.line([(x, y_rows[0]), (x, y_rows[-1])], fill=(0, 0, 0), width=3)

    rows_txt = [
        ["Description", "Qty", "Unit Price", "Total"],
        ["Document AI License", "2", "$450.00", "$900.00"],
        ["GPU Compute Quota", "10", "$25.50", "$255.00"],
        ["Audit Verification", "1", "$120.00", "$120.00"],
    ]
    for ri, row in enumerate(rows_txt):
        for ci, val in enumerate(row):
            draw.text((x_cols[ci] + 18, y_rows[ri] + 24), val, fill=(0, 0, 0), font=_font(26, bold=(ri == 0)))

    draw.text((100, 770), "Subtotal: $1,275.00 USD — Status: PAID ON RECEIPT", fill=(0, 0, 0), font=_font(28))
    return np.asarray(img, dtype=np.uint8)


def test_end_to_end_cpu_golden_pipeline_and_capture() -> None:
    _skip_if_no_models()
    engine = OcriaReferenceEngine(
        models_dir=MODELS_DIR,
        options=OcriaOptions(run_layout=True, dpi=200.0),
        providers=["CPUExecutionProvider"],
    )

    # 1) Full invoice image with table + text -> capture golden tensors
    inv_img = _render_invoice_image()
    tensors_inv: dict[str, np.ndarray] = {}
    outcome = engine.run_image(inv_img, dpi=150.0, page_number=1, capture_tensors=tensors_inv)
    assert "ACME CLOUD ANALYTICS INVOICE" in outcome.text.upper()
    assert "INV-2026-0419" in outcome.text
    assert len(outcome.tables) >= 1, f"Expected >= 1 decoded table, got {outcome.tables}"
    assert outcome.tables[0].n_rows >= 4 and outcome.tables[0].n_cols >= 4
    assert "License" in outcome.tables[0].html and "$900.00" in outcome.tables[0].html
    assert "GPU Compute Quota" in outcome.tables[0].html
    assert "det_prob" in tensors_inv and np.isfinite(tensors_inv["det_prob"]).all()
    assert "tablenet_x" in tensors_inv and np.isfinite(tensors_inv["tablenet_x"]).all()

    save_golden_fixture(FIXTURES_DIR, "golden_invoice_cpu", outcome, tensors_inv)

    # 2) Upside-down 180-degree rotated document -> router flip + accurate recovery
    rotated_img = np.ascontiguousarray(np.rot90(inv_img, 2))
    rot_tensors: dict[str, np.ndarray] = {}
    rot_outcome = engine.run_image(rotated_img, dpi=150.0, page_number=1, capture_tensors=rot_tensors)
    assert rot_outcome.flipped_180, f"Expected 180 flip detection, orient_share={rot_outcome.orient_share}"
    assert "INVOICE" in rot_outcome.text.upper()
    save_golden_fixture(FIXTURES_DIR, "golden_rotated180_cpu", rot_outcome, rot_tensors)

    # 3) PDF hybrid native + scanned image body -> verify Stage 11 PDF merge + 250 DPI render
    hybrid_pdf = FIXTURES_DIR / "hybrid_sample.pdf"
    hybrid_pdf.parent.mkdir(parents=True, exist_ok=True)
    # Render raster section separately as PNG image embedded in lower half of PDF page
    raster_body = Image.new("RGB", (1100, 500), (255, 255, 255))
    rdraw = ImageDraw.Draw(raster_body)
    rdraw.text((40, 60), "SCANNED ATTACHMENT RECEIPT #88412", fill=(0, 0, 0), font=_font(32, bold=True))
    rdraw.text((40, 140), "Contact Phone: +1-555-019-4821", fill=(0, 0, 0), font=_font(28))
    png_bytes_path = FIXTURES_DIR / "_tmp_raster_body.png"
    raster_body.save(png_bytes_path)

    doc = pymupdf.open()
    pg = doc.new_page(width=595, height=842)
    pg.insert_text((50, 72), "Born-Digital Confidential Report Header", fontsize=16)
    pg.insert_image(pymupdf.Rect(50, 180, 545, 420), filename=str(png_bytes_path))
    doc.save(str(hybrid_pdf))
    doc.close()
    png_bytes_path.unlink(missing_ok=True)

    pdf_tensors: dict[str, np.ndarray] = {}
    pdf_out = engine.run_pdf_page(hybrid_pdf, page_index=0, capture_tensors=pdf_tensors)
    assert pdf_out.native_units_count >= 1
    assert "Born-Digital Confidential Report Header" in pdf_out.text
    assert "88412" in pdf_out.text
    assert "019-4821" in pdf_out.text
    save_golden_fixture(FIXTURES_DIR, "golden_hybrid_pdf_cpu", pdf_out, pdf_tensors)


def test_multiscript_and_spanning_table_golden_fixtures() -> None:
    _skip_if_no_models()
    engine = OcriaReferenceEngine(
        models_dir=MODELS_DIR,
        options=OcriaOptions(run_layout=True, dpi=250.0),
        providers=["CPUExecutionProvider"],
    )

    # Multi-script Indic + RTL + CJK rendered via PyMuPDF Story (HarfBuzz shaping) + spanned table
    html = """
    <style>
      body { font-family: Arial, sans-serif; font-size: 16pt; color: #111; }
      h2 { font-size: 20pt; margin-bottom: 8pt; }
      p { margin: 6pt 0; }
      table { width: 100%; border-collapse: collapse; margin-top: 12pt; }
      th, td { border: 1pt solid #222; padding: 6pt 10pt; font-size: 13pt; }
    </style>
    <h2>Multilingual &amp; Merged-Cell Golden Fixture</h2>
    <p style="font-family:'Nirmala UI'">हिन्दी: भारतीय पहचान पत्र संख्या 4829</p>
    <p style="font-family:'Nirmala UI'">বাংলা: ডিজিটাল নথি ২০২৬ পরীক্ষা</p>
    <p style="font-family:'Nirmala UI'">தமிழ்: ஆவண எண் 7391 சோதனை</p>
    <p style="font-family:'Tahoma'">العربية: اختبار المستند الرقمي 2026</p>
    <p style="font-family:'Microsoft YaHei'">中文：文档智能识别测试 2026</p>
    <table>
      <tr><th rowspan="2">Metric</th><th colspan="2">2026 Performance</th></tr>
      <tr><th>Q1</th><th>Q2</th></tr>
      <tr><td>Precision Recall F1</td><td>98.4%</td><td>99.1%</td></tr>
      <tr><td>Latency ms</td><td>142</td><td>118</td></tr>
    </table>
    """
    pdf_path = FIXTURES_DIR / "multiscript_table_sample.pdf"
    pdf_path.parent.mkdir(parents=True, exist_ok=True)
    story = pymupdf.Story(html=html)
    writer = pymupdf.DocumentWriter(str(pdf_path))
    mediabox = pymupdf.Rect(0, 0, 720, 620)
    dev = writer.begin_page(mediabox)
    story.place(pymupdf.Rect(40, 36, 680, 580))
    story.draw(dev, pymupdf.Identity)
    writer.end_page()
    writer.close()

    with pymupdf.open(str(pdf_path)) as doc:
        pix = doc[0].get_pixmap(dpi=250, colorspace=pymupdf.csRGB, alpha=False)
        img = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width, 3).copy()

    tensors_multi: dict[str, np.ndarray] = {}
    out = engine.run_image(img, dpi=250.0, page_number=1, capture_tensors=tensors_multi)
    print("\nMULTI_OCR_LINES:", [(ln.group, round(ln.conf, 3), ln.text) for ln in out.ocr_lines])
    assert any(ln.group == "world" for ln in out.ocr_lines)
    assert any(ln.group == "rtl" for ln in out.ocr_lines)
    assert any(ln.group == "cjk" for ln in out.ocr_lines)
    assert len(out.tables) >= 1
    assert "Precision" in out.tables[0].html
    save_golden_fixture(FIXTURES_DIR, "golden_multiscript_cpu", out, tensors_multi)

