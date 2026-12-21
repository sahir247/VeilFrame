#!/usr/bin/env python3
"""Independent complex-table supplement strictly inside `scratch/ocria_datasets/opt_val_axial_complex/`.

Covers horizontal merges (`colspan`), vertical merges (`rowspan`), multi-level headers,
empty cells, spanning body cells, multi-line cells, borderless grids, and no-table prose
for false-positive table checks. Never modifies `test_final/`.
"""

from __future__ import annotations

import io
import json
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import pymupdf

REPO_ROOT = Path(__file__).resolve().parents[3]
DEFAULT_DIR = REPO_ROOT / "scratch" / "ocria_datasets" / "opt_val_axial_complex"


def _render_spec(html_body: str, css: str, dpi: float = 200.0, w_pt: float = 612.0, h_pt: float = 792.0) -> tuple[np.ndarray, list[dict[str, Any]]]:
    full = f"<style>{css}</style><body>{html_body}</body>"
    story = pymupdf.Story(html=full)
    bio = io.BytesIO()
    writer = pymupdf.DocumentWriter(bio)
    dev = writer.begin_page(pymupdf.Rect(0, 0, w_pt, h_pt))
    story.place(pymupdf.Rect(34, 30, w_pt - 34, h_pt - 30))
    story.draw(dev, pymupdf.Identity)
    writer.end_page()
    writer.close()
    scale = dpi / 72.0
    lines: list[dict[str, Any]] = []
    with pymupdf.open(stream=bio.getvalue(), filetype="pdf") as pdf:
        pg = pdf[0]
        pix = pg.get_pixmap(matrix=pymupdf.Matrix(scale, scale), colorspace=pymupdf.csRGB, alpha=False)
        img = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width, 3).copy()
        for blk in pg.get_text("dict").get("blocks", []):
            if blk.get("type") != 0:
                continue
            for ln in blk.get("lines", []):
                txt = "".join(sp.get("text", "") for sp in ln.get("spans", [])).strip()
                if txt:
                    bx = ln["bbox"]
                    lines.append({"text": txt, "bbox_px": [bx[0] * scale, bx[1] * scale, bx[2] * scale, bx[3] * scale]})
    return img, lines


def build_axial_complex_supplement(out_dir: Path = DEFAULT_DIR) -> dict[str, Any]:
    out_dir.mkdir(parents=True, exist_ok=True)
    pages_dir = out_dir / "pages"
    pages_dir.mkdir(parents=True, exist_ok=True)

    base_css = (
        "body{font-family:'Arial',sans-serif;font-size:10.5pt;color:#111;margin:0;line-height:1.3;}"
        "h1{font-size:15pt;margin:0 0 6pt 0;} h2{font-size:12pt;margin:10pt 0 4pt 0;}"
        "p{margin:3pt 0;} table{width:100%;border-collapse:collapse;margin:8pt 0;font-size:9.5pt;}"
        "th,td{padding:4pt 6pt;text-align:left;vertical-align:top;}"
    )
    ruled = base_css + "table,th,td{border:1pt solid #222;}"
    booktabs = base_css + "table{border-top:1.5pt solid #111;border-bottom:1.5pt solid #111;} th{border-bottom:0.8pt solid #333;}"

    specs: list[dict[str, Any]] = [
        {
            "id": "ax_hmerge_multiheader",
            "tags": ["horizontal_merge", "multi_level_header", "colspan"],
            "css": ruled,
            "html": (
                "<h1>Quarterly Revenue Matrix</h1>"
                "<table>"
                '<tr><th rowspan="2">Region</th><th colspan="2">Q1 2026</th><th colspan="2">Q2 2026</th></tr>'
                "<tr><th>Hardware</th><th>Software</th><th>Hardware</th><th>Software</th></tr>"
                "<tr><td>North America</td><td>1200</td><td>3400</td><td>1350</td><td>3800</td></tr>"
                "<tr><td>Europe</td><td>950</td><td>2650</td><td>1020</td><td>2900</td></tr>"
                "<tr><td>Asia Pacific</td><td>1420</td><td>4100</td><td>1600</td><td>4550</td></tr>"
                '<tr><td colspan="3">Combined Regional Subtotal</td><td colspan="2">14,620</td></tr>'
                "</table>"
            ),
            "tables": [{
                "n_rows": 6, "n_cols": 5, "head_rows": [0, 1],
                "html": (
                    "<table>"
                    '<tr><th rowspan="2">Region</th><th colspan="2">Q1 2026</th><th colspan="2">Q2 2026</th></tr>'
                    "<tr><th>Hardware</th><th>Software</th><th>Hardware</th><th>Software</th></tr>"
                    "<tr><td>North America</td><td>1200</td><td>3400</td><td>1350</td><td>3800</td></tr>"
                    "<tr><td>Europe</td><td>950</td><td>2650</td><td>1020</td><td>2900</td></tr>"
                    "<tr><td>Asia Pacific</td><td>1420</td><td>4100</td><td>1600</td><td>4550</td></tr>"
                    '<tr><td colspan="3">Combined Regional Subtotal</td><td colspan="2">14,620</td></tr>'
                    "</table>"
                ),
            }],
        },
        {
            "id": "ax_vmerge_rowspan",
            "tags": ["vertical_merge", "rowspan", "grouped_rows"],
            "css": ruled,
            "html": (
                "<h1>Departmental Budget Allocation</h1>"
                "<table>"
                "<tr><th>Division</th><th>Team</th><th>CapEx</th><th>OpEx</th></tr>"
                '<tr><td rowspan="3">Engineering</td><td>Compiler</td><td>450</td><td>1200</td></tr>'
                "<tr><td>Runtime</td><td>320</td><td>980</td></tr>"
                "<tr><td>Mobile</td><td>210</td><td>860</td></tr>"
                '<tr><td rowspan="2">Security</td><td>Audit</td><td>180</td><td>640</td></tr>'
                "<tr><td>Crypto</td><td>150</td><td>590</td></tr>"
                "</table>"
            ),
            "tables": [{
                "n_rows": 6, "n_cols": 4, "head_rows": [0],
                "html": (
                    "<table>"
                    "<tr><th>Division</th><th>Team</th><th>CapEx</th><th>OpEx</th></tr>"
                    '<tr><td rowspan="3">Engineering</td><td>Compiler</td><td>450</td><td>1200</td></tr>'
                    "<tr><td>Runtime</td><td>320</td><td>980</td></tr>"
                    "<tr><td>Mobile</td><td>210</td><td>860</td></tr>"
                    '<tr><td rowspan="2">Security</td><td>Audit</td><td>180</td><td>640</td></tr>'
                    "<tr><td>Crypto</td><td>150</td><td>590</td></tr>"
                    "</table>"
                ),
            }],
        },
        {
            "id": "ax_sparse_empty_cells",
            "tags": ["empty_cells", "sparse", "horizontal_merge"],
            "css": ruled,
            "html": (
                "<h1>Clinical Observation Matrix</h1>"
                "<table>"
                '<tr><th>Patient</th><th colspan="2">Baseline</th><th colspan="2">Week 4</th><th>Notes</th></tr>'
                "<tr><th>ID</th><th>Systolic</th><th>Diastolic</th><th>Systolic</th><th>Diastolic</th><th>Comments</th></tr>"
                "<tr><td>P-101</td><td>124</td><td>82</td><td></td><td></td><td>Pending</td></tr>"
                "<tr><td>P-102</td><td>132</td><td></td><td>126</td><td>80</td><td></td></tr>"
                "<tr><td>P-103</td><td></td><td>78</td><td>118</td><td>76</td><td>Stable</td></tr>"
                "<tr><td>P-104</td><td>140</td><td>90</td><td></td><td>84</td><td>Follow-up</td></tr>"
                "</table>"
            ),
            "tables": [{
                "n_rows": 6, "n_cols": 6, "head_rows": [0, 1],
                "html": (
                    "<table>"
                    '<tr><th>Patient</th><th colspan="2">Baseline</th><th colspan="2">Week 4</th><th>Notes</th></tr>'
                    "<tr><th>ID</th><th>Systolic</th><th>Diastolic</th><th>Systolic</th><th>Diastolic</th><th>Comments</th></tr>"
                    "<tr><td>P-101</td><td>124</td><td>82</td><td></td><td></td><td>Pending</td></tr>"
                    "<tr><td>P-102</td><td>132</td><td></td><td>126</td><td>80</td><td></td></tr>"
                    "<tr><td>P-103</td><td></td><td>78</td><td>118</td><td>76</td><td>Stable</td></tr>"
                    "<tr><td>P-104</td><td>140</td><td>90</td><td></td><td>84</td><td>Follow-up</td></tr>"
                    "</table>"
                ),
            }],
        },
        {
            "id": "ax_three_level_header",
            "tags": ["multi_level_header", "horizontal_merge", "vertical_merge", "complex_grid"],
            "css": ruled,
            "html": (
                "<h1>Multi-Level Benchmark Ledger</h1>"
                "<table>"
                '<tr><th rowspan="3">Model</th><th colspan="4">Accuracy Metrics</th></tr>'
                '<tr><th colspan="2">Latin</th><th colspan="2">Indic</th></tr>'
                "<tr><th>CER</th><th>WER</th><th>CER</th><th>WER</th></tr>"
                "<tr><td>Baseline</td><td>0.42</td><td>1.18</td><td>1.35</td><td>3.12</td></tr>"
                "<tr><td>Mixed FP16</td><td>0.43</td><td>1.20</td><td>1.36</td><td>3.15</td></tr>"
                "<tr><td>Selective INT8</td><td>0.45</td><td>1.24</td><td>1.40</td><td>3.21</td></tr>"
                "</table>"
            ),
            "tables": [{
                "n_rows": 6, "n_cols": 5, "head_rows": [0, 1, 2],
                "html": (
                    "<table>"
                    '<tr><th rowspan="3">Model</th><th colspan="4">Accuracy Metrics</th></tr>'
                    '<tr><th colspan="2">Latin</th><th colspan="2">Indic</th></tr>'
                    "<tr><th>CER</th><th>WER</th><th>CER</th><th>WER</th></tr>"
                    "<tr><td>Baseline</td><td>0.42</td><td>1.18</td><td>1.35</td><td>3.12</td></tr>"
                    "<tr><td>Mixed FP16</td><td>0.43</td><td>1.20</td><td>1.36</td><td>3.15</td></tr>"
                    "<tr><td>Selective INT8</td><td>0.45</td><td>1.24</td><td>1.40</td><td>3.21</td></tr>"
                    "</table>"
                ),
            }],
        },
        {
            "id": "ax_borderless_spanning",
            "tags": ["borderless", "horizontal_merge", "empty_cells"],
            "css": booktabs,
            "html": (
                "<h1>Consolidated Financial Statement</h1>"
                "<table>"
                '<tr><th>Account</th><th colspan="2">FY 2025</th><th colspan="2">FY 2026</th></tr>'
                "<tr><th>Category</th><th>Actual</th><th>Budget</th><th>Actual</th><th>Budget</th></tr>"
                '<tr><td colspan="5">Operating Revenues</td></tr>'
                "<tr><td>Cloud Licensing</td><td>4200</td><td>4000</td><td>5100</td><td>4900</td></tr>"
                "<tr><td>Enterprise Support</td><td>1850</td><td></td><td>2240</td><td>2100</td></tr>"
                '<tr><td colspan="5">Operating Expenses</td></tr>'
                "<tr><td>Research</td><td>1900</td><td>2000</td><td>2300</td><td>2200</td></tr>"
                "<tr><td>Infrastructure</td><td>820</td><td>800</td><td></td><td>910</td></tr>"
                "</table>"
            ),
            "tables": [{
                "n_rows": 8, "n_cols": 5, "head_rows": [0, 1],
                "html": (
                    "<table>"
                    '<tr><th>Account</th><th colspan="2">FY 2025</th><th colspan="2">FY 2026</th></tr>'
                    "<tr><th>Category</th><th>Actual</th><th>Budget</th><th>Actual</th><th>Budget</th></tr>"
                    '<tr><td colspan="5">Operating Revenues</td></tr>'
                    "<tr><td>Cloud Licensing</td><td>4200</td><td>4000</td><td>5100</td><td>4900</td></tr>"
                    "<tr><td>Enterprise Support</td><td>1850</td><td></td><td>2240</td><td>2100</td></tr>"
                    '<tr><td colspan="5">Operating Expenses</td></tr>'
                    "<tr><td>Research</td><td>1900</td><td>2000</td><td>2300</td><td>2200</td></tr>"
                    "<tr><td>Infrastructure</td><td>820</td><td>800</td><td></td><td>910</td></tr>"
                    "</table>"
                ),
            }],
        },
        {
            "id": "ax_dense_multiline_empty",
            "tags": ["dense_grid", "multiline", "empty_cells", "vertical_merge"],
            "css": ruled,
            "html": (
                "<h1>Compliance Audit Schedule</h1>"
                "<table>"
                "<tr><th>Phase</th><th>Control Area</th><th>Owner</th><th>Q1</th><th>Q2</th><th>Q3</th><th>Q4</th></tr>"
                '<tr><td rowspan="2">P1</td><td>Static Code Analysis and Dependency Verification</td><td>AppSec</td><td>Done</td><td>Done</td><td></td><td>Review</td></tr>'
                "<tr><td>Cryptographic Key Rotation Check</td><td>Infra</td><td></td><td>Done</td><td>Done</td><td></td></tr>"
                '<tr><td rowspan="2">P2</td><td>On-device Privacy Redaction Coverage</td><td>CV Team</td><td>WIP</td><td>Done</td><td>Done</td><td>Done</td></tr>'
                "<tr><td>Offline Model Integrity Hashing</td><td>ML Ops</td><td>Done</td><td></td><td>Done</td><td>Done</td></tr>"
                "<tr><td>P3</td><td>Final Release Sign-off</td><td>Lead</td><td></td><td></td><td></td><td>Pending</td></tr>"
                "</table>"
            ),
            "tables": [{
                "n_rows": 6, "n_cols": 7, "head_rows": [0],
                "html": (
                    "<table>"
                    "<tr><th>Phase</th><th>Control Area</th><th>Owner</th><th>Q1</th><th>Q2</th><th>Q3</th><th>Q4</th></tr>"
                    '<tr><td rowspan="2">P1</td><td>Static Code Analysis and Dependency Verification</td><td>AppSec</td><td>Done</td><td>Done</td><td></td><td>Review</td></tr>'
                    "<tr><td>Cryptographic Key Rotation Check</td><td>Infra</td><td></td><td>Done</td><td>Done</td><td></td></tr>"
                    '<tr><td rowspan="2">P2</td><td>On-device Privacy Redaction Coverage</td><td>CV Team</td><td>WIP</td><td>Done</td><td>Done</td><td>Done</td></tr>'
                    "<tr><td>Offline Model Integrity Hashing</td><td>ML Ops</td><td>Done</td><td></td><td>Done</td><td>Done</td></tr>"
                    "<tr><td>P3</td><td>Final Release Sign-off</td><td>Lead</td><td></td><td></td><td></td><td>Pending</td></tr>"
                    "</table>"
                ),
            }],
        },
        {
            "id": "ax_two_tables_page",
            "tags": ["multi_table", "horizontal_merge", "empty_cells"],
            "css": ruled,
            "html": (
                "<h1>Dual Table Technical Summary</h1>"
                "<h2>Table 1: Precision Summary</h2>"
                "<table>"
                '<tr><th>Component</th><th colspan="2">Size</th></tr>'
                "<tr><td>Detector</td><td>1.84 MB</td><td>0.94 MB</td></tr>"
                "<tr><td>LayoutNet</td><td>25.3 MB</td><td>12.8 MB</td></tr>"
                "</table>"
                "<h2>Table 2: Validation Thresholds</h2>"
                "<table>"
                "<tr><th>Metric</th><th>Limit</th><th>Unit</th></tr>"
                "<tr><td>CER</td><td>0.1</td><td>pp</td></tr>"
                "<tr><td>Det F1</td><td>0.2</td><td></td></tr>"
                "</table>"
            ),
            "tables": [
                {"n_rows": 3, "n_cols": 3, "head_rows": [0], "html": '<table><tr><th>Component</th><th colspan="2">Size</th></tr><tr><td>Detector</td><td>1.84 MB</td><td>0.94 MB</td></tr><tr><td>LayoutNet</td><td>25.3 MB</td><td>12.8 MB</td></tr></table>'},
                {"n_rows": 3, "n_cols": 3, "head_rows": [0], "html": "<table><tr><th>Metric</th><th>Limit</th><th>Unit</th></tr><tr><td>CER</td><td>0.1</td><td>pp</td></tr><tr><td>Det F1</td><td>0.2</td><td></td></tr></table>"},
            ],
        },
        {
            "id": "ax_prose_no_table_fp_guard",
            "tags": ["no_table", "fp_guard"],
            "css": base_css,
            "html": (
                "<h1>Engineering Architecture Overview</h1>"
                "<h2>1. Offline Document Processing</h2>"
                "<p>VeilFrame processes scanned PDF documents, receipts, invoices, and multilingual images entirely on-device without transmitting user content to external servers. All inference models remain sandboxed in local storage.</p>"
                "<h2>2. Precision Verification</h2>"
                "<p>Quantization and mixed-precision conversion must preserve script-level accuracy across Latin, Devanagari, Bengali, Assamese, Gujarati, Punjabi, Odia, Tamil, Telugu, Kannada, and Malayalam text lines while keeping table structures consistent.</p>"
                "<h2>3. Security Boundaries</h2>"
                "<p>Model checksums and container headers are verified before deserialization so corrupted or truncated artifacts cannot enter active document workflows.</p>"
            ),
            "tables": [],
        },
    ]

    records: list[dict[str, Any]] = []
    for sp in specs:
        img, lines = _render_spec(sp["html"], sp["css"], dpi=200.0)
        pid = sp["id"]
        img_path = pages_dir / f"{pid}.png"
        cv2.imwrite(str(img_path), cv2.cvtColor(img, cv2.COLOR_RGB2BGR))
        gt = {
            "page_id": pid,
            "split": "opt_val_axial_complex",
            "scenario": pid,
            "tags": sp["tags"],
            "dpi": 200.0,
            "width_px": int(img.shape[1]),
            "height_px": int(img.shape[0]),
            "image_rel": f"pages/{pid}.png",
            "lines": lines,
            "full_text": "\n".join(ln["text"] for ln in lines),
            "tables": sp["tables"],
        }
        gt_path = pages_dir / f"{pid}.gt.json"
        gt_path.write_text(json.dumps(gt, ensure_ascii=False, indent=2), encoding="utf-8")
        records.append({
            "page_id": pid,
            "tags": sp["tags"],
            "image_rel": f"pages/{pid}.png",
            "gt_rel": f"pages/{pid}.gt.json",
            "gt_table_count": len(sp["tables"]),
        })

    manifest = {"split": "opt_val_axial_complex", "page_count": len(records), "pages": records}
    (out_dir / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    return manifest


if __name__ == "__main__":
    m = build_axial_complex_supplement()
    print(f"Built opt_val_axial_complex: {m['page_count']} pages")
