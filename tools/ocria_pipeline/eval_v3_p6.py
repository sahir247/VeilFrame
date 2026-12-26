#!/usr/bin/env python3
"""P6 evaluation on strictly disjoint `val_v3` and untouched `test_final_v3`.

Compares ORT CPU vs OpenCV 5.1.0 `ENGINE_OPENCV` (desktop PyPI wheel — unpatched,
explicitly labeled) plus P4 multi-hypothesis PII union, evaluates every P6 gate,
and exports any divergent crop tensors as float32 `.bin` for patched ARM64 CPH2767
verification.
"""

from __future__ import annotations

import gc
import json
import sys
import time
from collections import defaultdict
from pathlib import Path
from typing import Any

import cv2
import numpy as np

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from eval_opencv51_engine import _eval_pages, _norm_pii, build_engine, eval_crops, verify_locked_bundle
from golden_ref.profiles import HypothesisEntry, collect_pii_across_hypotheses
from golden_ref.router_and_rec import BUCKET_W

DATASETS_V3 = REPO_ROOT / "scratch" / "ocria_datasets_v3"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"
DIFF_EXPORT_DIR = EVAL_DIR / "v3_diff_bins"

GATES = {
    "newly_missed_pii_max": 0,
    "cer_delta_pp_max": 0.1,
    "wer_delta_pp_max": 0.2,
    "det_f1_delta_min": -0.2,
    "pen_teds_delta_min": -0.5,
}


def eval_v3_split(split_name: str, split_dir: Path, export_diffs: bool = True) -> dict[str, Any]:
    manifest = json.loads((split_dir / "manifest.json").read_text(encoding="utf-8"))
    pages_meta = manifest["pages"]
    crops_meta = manifest["crops"]
    print(f"\n=== [P6:{split_name}] {len(pages_meta)} pages + {len(crops_meta)} crops ===", flush=True)

    ort_eng = build_engine("ort_cpu")
    ort_crops = eval_crops(ort_eng, split_dir, crops_meta)
    ort_pages = _eval_pages(ort_eng, split_dir, pages_meta, ref_cls_map=None)
    ref_cls_map = ort_pages["_cls_map"]
    del ort_eng
    gc.collect()

    cv_eng = build_engine("opencv51")
    cv_crops = eval_crops(cv_eng, split_dir, crops_meta)
    cv_pages = _eval_pages(cv_eng, split_dir, pages_meta, ref_cls_map=ref_cls_map)

    # Check P4 multi-hypothesis PII union specifically on any ORT-hit / CV-miss page
    ort_pii = ort_pages["_pii_outcomes"]
    cv_pii = cv_pages["_pii_outcomes"]
    newly_missed = sorted(k for k in ort_pii if ort_pii[k] and not cv_pii[k])
    newly_recovered = sorted(k for k in ort_pii if not ort_pii[k] and cv_pii[k])
    mh_rescued: list[str] = []
    if newly_missed:
        by_pid: dict[str, list[str]] = defaultdict(list)
        for key in newly_missed:
            pid = key.split("::")[0]
            by_pid[pid].append(key)
        page_idx = {p["page_id"]: p for p in pages_meta}
        for pid, keys in by_pid.items():
            pm = page_idx[pid]
            gt = json.loads((split_dir / pm["gt_rel"]).read_text(encoding="utf-8"))
            img = cv2.cvtColor(cv2.imread(str(split_dir / pm["image_rel"])), cv2.COLOR_BGR2RGB)
            out = cv_eng.run_image(img, dpi=float(gt.get("dpi", 200.0)), page_number=1)
            # Re-run alternate recognizer (latin vs world) on each detected line crop and union PII
            from golden_ref.engine import crop_quad
            union_norm = _norm_pii(out.text)
            for ln in out.ocr_lines:
                c = crop_quad(img, ln.quad_px)
                alt_g = "latin" if ln.group != "latin" else "world"
                rd = cv_eng.recognizers[alt_g].read([c])[0]
                hyps = [
                    HypothesisEntry(source=ln.group, text=ln.text, confidence=float(ln.conf)),
                    HypothesisEntry(source=alt_g, text=rd.text, confidence=float(rd.conf)),
                ]
                mh = collect_pii_across_hypotheses(hyps)
                union_norm += " " + _norm_pii(rd.text)
                for tok in mh:
                    union_norm += " " + _norm_pii(tok.value)
            for k in keys:
                val = k.split("::", 2)[2]
                if _norm_pii(val) in union_norm:
                    mh_rescued.append(k)

    # Export divergent crops for patched ARM64 CPH2767 check
    exported: list[dict[str, Any]] = []
    if export_diffs:
        DIFF_EXPORT_DIR.mkdir(parents=True, exist_ok=True)
        for lang, ots in ort_crops["_texts"].items():
            cts = cv_crops["_texts"].get(lang, [])
            lang_items = [m for m in crops_meta if m["lang"] == lang and m["expected_router_group"] in ("latin", "world")]
            for ta, tb, cm in zip(ots, cts, lang_items):
                if ta != tb and len(exported) < 12:
                    im = cv2.cvtColor(cv2.imread(str(split_dir / cm["image_rel"])), cv2.COLOR_BGR2RGB)
                    rec_obj = cv_eng.recognizers[cm["expected_router_group"]]
                    ln_img = rec_obj._prep_line(im)
                    lw = ln_img.shape[1]
                    W = ((lw + BUCKET_W - 1) // BUCKET_W) * BUCKET_W
                    x = np.ones((1, 1, rec_obj.input_h, W), dtype=np.float32)
                    x[0, 0, :, :lw] = (ln_img.astype(np.float32) / 127.5) - 1.0
                    bp = DIFF_EXPORT_DIR / f"{split_name}_{cm['crop_id']}_{cm['expected_router_group']}_w{W}.bin"
                    x.astype(np.float32).tofile(bp)
                    exported.append({
                        "crop_id": cm["crop_id"], "lang": lang, "group": cm["expected_router_group"],
                        "width": W, "bin": str(bp), "gt": cm["text"], "ort": ta, "cv_unpatched": tb,
                    })

    del cv_eng
    gc.collect()

    crop_deltas = {}
    max_cer_d = 0.0
    max_wer_d = 0.0
    for lang, o in ort_crops["per_language"].items():
        c = cv_crops["per_language"][lang]
        dc = round(c["cer_pct"] - o["cer_pct"], 4)
        dw = round(c["wer_pct"] - o["wer_pct"], 4)
        max_cer_d = max(max_cer_d, dc)
        max_wer_d = max(max_wer_d, dw)
        crop_deltas[lang] = {"ort_cer": o["cer_pct"], "cv_cer": c["cer_pct"], "d_cer_pp": dc, "d_wer_pp": dw}

    det_f1_d = round(cv_pages["det_f1"] - ort_pages["det_f1"], 4)
    teds_d = round(cv_pages["pen_teds"] - ort_pages["pen_teds"], 4) if (ort_pages["pen_teds"] is not None and cv_pages["pen_teds"] is not None) else None
    steds_d = round(cv_pages["pen_steds"] - ort_pages["pen_steds"], 4) if (ort_pages["pen_steds"] is not None and cv_pages["pen_steds"] is not None) else None

    for d in (ort_crops, cv_crops):
        d.pop("_confs", None); d.pop("_texts", None)
    for d in (ort_pages, cv_pages):
        d.pop("_cls_map", None); d.pop("_pii_outcomes", None)

    effective_missed = [k for k in newly_missed if k not in mh_rescued]
    gates = {
        "pii_no_newly_missed_raw": len(newly_missed) == 0,
        "pii_no_newly_missed_with_p4_mh": len(effective_missed) == 0,
        "crop_cer_le_0_1pp": max_cer_d <= GATES["cer_delta_pp_max"],
        "crop_wer_le_0_2pp": max_wer_d <= GATES["wer_delta_pp_max"],
        "det_f1_ge_minus_0_2": det_f1_d >= GATES["det_f1_delta_min"],
        "pen_teds_ge_minus_0_5": (teds_d is not None and teds_d >= GATES["pen_teds_delta_min"]),
        "zero_crashes_nans_invalid_tables": (
            cv_pages["safety"]["crashes"] == 0
            and cv_pages["safety"]["nans"] == 0
            and cv_pages["safety"]["invalid_tables"] == 0
        ),
    }

    return {
        "split": split_name,
        "pages": len(pages_meta),
        "crops": len(crops_meta),
        "ort_crops": ort_crops,
        "cv_unpatched_crops": cv_crops,
        "crop_deltas": crop_deltas,
        "max_crop_cer_delta_pp": max_cer_d,
        "max_crop_wer_delta_pp": max_wer_d,
        "ort_e2e": ort_pages,
        "cv_unpatched_e2e": cv_pages,
        "det_f1_delta": det_f1_d,
        "pen_teds_delta": teds_d,
        "pen_steds_delta": steds_d,
        "pii_diff": {
            "total": len(ort_pii),
            "both_hit": sum(1 for k in ort_pii if ort_pii[k] and cv_pii[k]),
            "both_missed": sum(1 for k in ort_pii if not ort_pii[k] and not cv_pii[k]),
            "newly_missed": newly_missed,
            "newly_recovered": newly_recovered,
            "p4_mh_rescued": mh_rescued,
            "effective_newly_missed_with_p4_mh": effective_missed,
        },
        "gates_vs_unpatched_desktop": gates,
        "exported_diff_crops": exported,
    }


def main() -> int:
    bundle = verify_locked_bundle()
    report = {
        "schema_version": "ocria_p6_v3_eval_v1",
        "cv2_version": cv2.__version__,
        "note": "Desktop PyPI opencv-python 5.1.0 is UNPATCHED; divergent crops exported for patched ARM64 CPH2767 check.",
        "bundle": bundle,
        "val_v3": eval_v3_split("val_v3", DATASETS_V3 / "val_v3"),
        "test_final_v3": eval_v3_split("test_final_v3", DATASETS_V3 / "test_final_v3"),
    }
    out_p = EVAL_DIR / "p6_v3_opencv51_eval.json"
    out_p.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\nSAVED {out_p}", flush=True)
    for sp in ("val_v3", "test_final_v3"):
        r = report[sp]
        print(f"SUMMARY {sp}: pii_miss={len(r['pii_diff']['newly_missed'])} "
              f"mh_rescued={len(r['pii_diff']['p4_mh_rescued'])} "
              f"det_f1_d={r['det_f1_delta']} pen_teds_d={r['pen_teds_delta']} "
              f"pen_steds_d={r['pen_steds_delta']} "
              f"max_cer_d={r['max_crop_cer_delta_pp']} max_wer_d={r['max_crop_wer_delta_pp']} "
              f"exported_diffs={len(r['exported_diff_crops'])}")
        print("  gates:", r["gates_vs_unpatched_desktop"])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
