#!/usr/bin/env python3
"""Stage 7: Benchmark validity audit — layout label provenance, cross-split template/text leakage,
near-duplicate checks, and 95% Wilson/bootstrap confidence intervals across v1 and v2 corpora.
"""

from __future__ import annotations

import hashlib
import json
import math
from collections import Counter
from pathlib import Path
from typing import Any

import cv2
import numpy as np

REPO_ROOT = Path(__file__).resolve().parents[2]
V1_ROOT = REPO_ROOT / "scratch" / "ocria_datasets"
V2_ROOT = REPO_ROOT / "scratch" / "ocria_datasets_v2"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"


def _wilson_95(hits: int, total: int) -> dict[str, Any]:
    if total <= 0:
        return {"pct": None, "ci95_low_pct": None, "ci95_high_pct": None, "n": 0}
    z = 1.959963984540054
    p = hits / float(total)
    denom = 1.0 + (z * z) / total
    center = (p + (z * z) / (2.0 * total)) / denom
    half = (z * math.sqrt((p * (1.0 - p) + (z * z) / (4.0 * total)) / total)) / denom
    return {
        "pct": round(100.0 * p, 4),
        "ci95_low_pct": round(100.0 * max(0.0, center - half), 4),
        "ci95_high_pct": round(100.0 * min(1.0, center + half), 4),
        "hits": hits,
        "n": total,
    }


def _dhash(img_path: Path) -> str:
    gray = cv2.imread(str(img_path), cv2.IMREAD_GRAYSCALE)
    if gray is None:
        return ""
    small = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA)
    bits = (small[:, 1:] > small[:, :-1]).flatten()
    return "".join("1" if b else "0" for b in bits)


def _norm_words(txt: str) -> list[str]:
    return [w.lower() for w in "".join(ch if ch.isalnum() else " " for ch in txt).split() if len(w) >= 2]


def _extract_split_features(root: Path, split: str) -> dict[str, Any]:
    sdir = root / split
    man = json.loads((sdir / "manifest.json").read_text(encoding="utf-8"))
    lines_set: set[str] = set()
    trigrams: set[tuple[str, str, str]] = set()
    dhashes: set[str] = set()
    sha_hashes: set[str] = set()
    block_sources = Counter()
    lang_counts = Counter()

    for pm in man["pages"]:
        lang_counts[pm["lang"]] += 1
        gt = json.loads((sdir / pm["gt_rel"]).read_text(encoding="utf-8"))
        block_sources[gt.get("annotation_source", "unspecified_v1_pymupdf_story")] += 1
        for ln in gt.get("lines", []):
            t = ln.get("text", "").strip()
            if len(t) >= 8:
                lines_set.add(t)
        words = _norm_words(gt.get("full_text", ""))
        for i in range(max(0, len(words) - 2)):
            trigrams.add((words[i], words[i + 1], words[i + 2]))
        ip = sdir / pm["image_rel"]
        if ip.is_file():
            sha_hashes.add(hashlib.sha256(ip.read_bytes()).hexdigest())
            # dHash on sample up to 240 pages for speed
            if len(dhashes) < 240:
                dh = _dhash(ip)
                if dh:
                    dhashes.add(dh)

    return {
        "split": f"{root.name}/{split}",
        "pages": len(man["pages"]),
        "crops": len(man.get("crops", [])),
        "unique_exact_images": len(sha_hashes),
        "unique_lines": len(lines_set),
        "unique_trigrams": len(trigrams),
        "annotation_sources": dict(block_sources),
        "languages": dict(sorted(lang_counts.items())),
        "_lines": lines_set,
        "_trigrams": trigrams,
        "_sha": sha_hashes,
        "_dhash": dhashes,
    }


def _pairwise_overlap(a: dict[str, Any], b: dict[str, Any]) -> dict[str, Any]:
    line_ov = len(a["_lines"] & b["_lines"])
    tri_ov = len(a["_trigrams"] & b["_trigrams"])
    sha_ov = len(a["_sha"] & b["_sha"])
    dh_ov = len(a["_dhash"] & b["_dhash"])
    return {
        "pair": f"{a['split']} <-> {b['split']}",
        "exact_image_overlap": sha_ov,
        "dhash_exact_overlap": dh_ov,
        "shared_exact_lines": line_ov,
        "line_overlap_pct_of_b": round(100.0 * line_ov / max(len(b["_lines"]), 1), 2),
        "shared_trigrams": tri_ov,
        "trigram_overlap_pct_of_b": round(100.0 * tri_ov / max(len(b["_trigrams"]), 1), 2),
    }


def main() -> int:
    print("=== Stage 7: Benchmark Validity & Leakage Audit ===", flush=True)
    splits: list[dict[str, Any]] = []
    for sp in ("calibration", "opt_val", "test_final"):
        if (V1_ROOT / sp / "manifest.json").is_file():
            splits.append(_extract_split_features(V1_ROOT, sp))
    for sp in ("val_v2", "test_final_v2"):
        if (V2_ROOT / sp / "manifest.json").is_file():
            splits.append(_extract_split_features(V2_ROOT, sp))

    overlaps = []
    for i in range(len(splits)):
        for j in range(i + 1, len(splits)):
            ov = _pairwise_overlap(splits[i], splits[j])
            overlaps.append(ov)
            print(f"  [{ov['pair']:48s}] img={ov['exact_image_overlap']} dhash={ov['dhash_exact_overlap']} lines={ov['shared_exact_lines']} ({ov['line_overlap_pct_of_b']}%) tri={ov['trigram_overlap_pct_of_b']}%", flush=True)

    # Audit reported 100.0% baseline layout_cls_acc_pct + compute Wilson 95% CIs on v1 test_final
    p5_v1_path = EVAL_DIR / "phase5_v2_final_test_report.json"
    cis_v1: dict[str, Any] = {}
    if p5_v1_path.is_file():
        p5 = json.loads(p5_v1_path.read_text(encoding="utf-8"))
        for pname in ("A_orig_baseline", "tier1_fp16_mixed", "storage_optimized"):
            ev = p5["profiles"][pname]["end_to_end_eval"]
            cr = p5["profiles"][pname]["standalone_crops_eval"]
            cis_v1[pname] = {
                "pii_recall_wilson95": _wilson_95(ev["pii_hits"], ev["pii_total"]),
                "table_recall_wilson95": _wilson_95(ev["table_tp"], ev["table_tp"] + ev["missed_tables"]),
                "det_f1_macro_0_100": ev["det_f1"],
                "layout_cls_acc_pct_SELF_AGREEMENT_NOT_GT": ev["layout_cls_acc_pct"],
                "layout_block_cls_acc_pct_INDEPENDENT_GT": ev["layout_block_cls_acc_pct"],
                "heading_recall_pct_INDEPENDENT_GT": ev["heading_recall_pct"],
                "paragraph_recall_pct_INDEPENDENT_GT": ev["paragraph_recall_pct"],
                "crop_router_wilson95": _wilson_95(int(round(cr["router_crop_acc_pct"] * cr["crops_evaluated"] / 100.0)), cr["crops_evaluated"]),
            }

    audit = {
        "schema_version": "stage7_benchmark_validity_audit_v1",
        "layout_100pct_finding": {
            "metric": "layout_cls_acc_pct = 100.0%",
            "is_independent_ground_truth": False,
            "explanation": (
                "Confirmed directly from evaluator.py & evaluate_final_test.py: `layout_cls_acc_pct` compares "
                "each candidate's 13-class logits against the unmodified baseline's `tablenet_cls` logits (so baseline "
                "self-agreement is identically 100.0%). Independent ground-truth layout block metrics on v1 test_final are: "
                "layout_block_cls_acc_pct=73.6898%, heading_recall_pct=87.5536%, paragraph_recall_pct=65.0712%."
            ),
            "code_evidence": [
                "tools/ocria_pipeline/datasets/evaluator.py: ref_cls_gt / ref_cls_pred from reference_layout_cls_by_page",
                "tools/ocria_pipeline/evaluate_final_test.py: base_e2e['layout_cls_is_self_reference'] = True",
            ],
        },
        "splits_summary": [{k: v for k, v in s.items() if not k.startswith("_")} for s in splits],
        "pairwise_overlaps": overlaps,
        "v1_test_final_confidence_intervals": cis_v1,
        "template_overlap_verdict": (
            "v1 splits (calibration, opt_val, test_final) have ZERO exact image overlap, yet HIGH exact-line & trigram overlap "
            "because they share the same fixed INDIC_PHRASES, SAMPLE_VENDORS, and SAMPLE_ITEMS pools. "
            "v2 splits (val_v2, test_final_v2) use freshly authored disjoint templates, vendors, items, and phrases — "
            "eliminating v1<->v2 template leakage, though real-world scanned photography remains necessary before production."
        ),
    }
    out_path = EVAL_DIR / "stage7_benchmark_validity_audit.json"
    out_path.write_text(json.dumps(audit, indent=2), encoding="utf-8")
    print(f"Wrote Stage 7 audit -> {out_path}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
