#!/usr/bin/env python3
"""Locked blind final evaluation on untouched 1,040-page `test_final/` + 1,140 script crops.

Reads ONLY `scratch/ocria_eval/phase4_candidate_manifests.json` produced by corrected Phase 4.
Reloads every model file directly from disk with SHA-256 verification before running.
Never tunes against `test_final/`. Reports exact PASS / FAIL / INCONCLUSIVE statuses.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from axial_codec import sha256_file
from datasets.evaluator import (
    evaluate_end_to_end_pages,
    evaluate_standalone_recognizers,
    make_providers,
    strip_private_caches,
)
from datasets.metrics import STATUS_BLOCKED_BASELINE, STATUS_FAIL, STATUS_PASS, check_phase5_gates
from golden_ref.engine import OcriaOptions, OcriaReferenceEngine
from golden_ref.table_pipeline import AxialGridHead

RAW_MODELS_DIR = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0"
DATASETS_DIR = REPO_ROOT / "scratch" / "ocria_datasets"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"


def _verify_and_map_files(file_entries: list[dict[str, Any]]) -> tuple[dict[str, Path], Path]:
    overrides: dict[str, Path] = {}
    axial_path: Path | None = None
    for entry in file_entries:
        p = Path(entry["path"])
        if not p.is_file():
            raise FileNotFoundError(f"Locked artifact missing: {p}")
        actual_sha = sha256_file(p)
        if actual_sha != entry["sha256"]:
            raise ValueError(f"SHA-256 mismatch for {p}: actual={actual_sha} != locked={entry['sha256']}")
        nm = p.name
        if nm.startswith("det") and nm.endswith(".onnx"):
            overrides["det.onnx"] = p
        elif nm.startswith("tablenet") and nm.endswith(".onnx"):
            overrides["tablenet.onnx"] = p
        elif nm.startswith("router") and nm.endswith(".onnx"):
            overrides["router.onnx"] = p
        elif nm.startswith("rec_latin") and nm.endswith(".onnx"):
            overrides["rec_latin.onnx"] = p
        elif nm.startswith("rec_world") and nm.endswith(".onnx"):
            overrides["rec_world.onnx"] = p
        elif nm.startswith("tablenet_axial"):
            axial_path = p
    if axial_path is None:
        raise ValueError("Missing Axial Head file in locked manifest")
    return overrides, axial_path


def _evaluate_hybrid_pdfs(split_dir: Path, overrides: dict[str, Path], axial_head: AxialGridHead, providers: list[str], max_pdfs: int = 20) -> dict[str, Any]:
    pdf_paths = sorted((split_dir / "pdfs").glob("*.pdf"))[:max_pdfs]
    if not pdf_paths:
        return {"status": "INCONCLUSIVE", "count": 0, "native_and_text_ok": 0}
    eng = OcriaReferenceEngine(
        RAW_MODELS_DIR,
        OcriaOptions(run_layout=True, dpi=250.0),
        providers=providers,
        model_overrides=overrides,
        axial_head_override=axial_head,
    )
    ok = 0
    for pp in pdf_paths:
        out = eng.run_pdf_page(pp, page_index=0)
        if out.native_units_count >= 1 and out.text.strip():
            ok += 1
    return {"status": STATUS_PASS if ok == len(pdf_paths) else STATUS_FAIL, "count": len(pdf_paths), "native_and_text_ok": ok}


def run_locked_final_test(profiles_to_run: list[str] | None = None, max_pages: int | None = None, use_cuda: bool = True) -> dict[str, Any]:
    manifests_path = EVAL_DIR / "phase4_candidate_manifests.json"
    if not manifests_path.is_file():
        raise FileNotFoundError(f"Missing locked Phase 4 manifest: {manifests_path}")
    locked = json.loads(manifests_path.read_text(encoding="utf-8"))
    providers = make_providers(use_cuda)
    test_dir = DATASETS_DIR / "test_final"
    manifest_test = json.loads((test_dir / "manifest.json").read_text(encoding="utf-8"))
    pages_meta = manifest_test["pages"][:max_pages] if max_pages else manifest_test["pages"]

    all_profiles = locked["profiles"]
    chosen = profiles_to_run or [
        k for k in ("A_orig_baseline", "tier1_fp16_mixed", "storage_optimized", "accuracy_first", "performance_first")
        if k in all_profiles and (k == "A_orig_baseline" or all_profiles[k].get("overall_passed_on_opt_val"))
    ]
    if "A_orig_baseline" not in chosen:
        chosen.insert(0, "A_orig_baseline")

    req_e2e = [
        "det_f1", "router_acc_pct", "teds", "struct_teds", "penalized_teds",
        "table_det_f1", "reading_order", "heading_recall_pct", "paragraph_recall_pct",
        "layout_cls_acc_pct", "layout_cls_macro_f1", "pii_recall_pct",
    ]

    report: dict[str, Any] = {
        "schema_version": "phase5_locked_final_test_v2",
        "test_split": "test_final",
        "pages_tested": len(pages_meta),
        "providers": providers,
        "android_ncnn_validated": False,
        "note": "Desktop ONNX Runtime validation only; Android NCNN parity and mobile speed/RAM require Phase 6/8.",
        "profiles": {},
    }

    base_crops: dict[str, Any] | None = None
    base_e2e: dict[str, Any] | None = None
    base_cls_cache: dict[str, Any] | None = None
    tested_sigs: dict[tuple[str, ...], str] = {}

    for pname in chosen:
        prof_cfg = all_profiles[pname]
        sig = tuple(sorted(prof_cfg["selections"].items()))
        if sig in tested_sigs and pname != "A_orig_baseline":
            prev_name = tested_sigs[sig]
            prev = report["profiles"][prev_name]
            report["profiles"][pname] = {**prev, "reused_eval_from": prev_name}
            print(f"\n=== Blind Final Test (`test_final`): {pname} (identical selection to {prev_name}; reused exact result) ===", flush=True)
            continue
        print(f"\n=== Blind Final Test (`test_final`): {pname} ({len(pages_meta)} pages + {len(manifest_test.get('crops', []))} crops) ===", flush=True)
        overrides, axial_path = _verify_and_map_files(prof_cfg["files"])
        axial_head, _ = AxialGridHead.from_tnet_bin(axial_path)

        crop_eval = evaluate_standalone_recognizers(test_dir, RAW_MODELS_DIR, providers=providers, model_overrides=overrides)
        e2e_raw = evaluate_end_to_end_pages(
            test_dir,
            RAW_MODELS_DIR,
            providers=providers,
            model_overrides=overrides,
            axial_head_override=axial_head,
            pages_meta=pages_meta,
            run_layout=True,
            reference_layout_cls_by_page=base_cls_cache,
        )
        e2e_clean = strip_private_caches(e2e_raw)
        if pname == "A_orig_baseline":
            if not crop_eval.get("evaluation_ok") or not e2e_clean.get("evaluation_ok"):
                report["status"] = STATUS_BLOCKED_BASELINE
                report["error"] = "Baseline failed on test_final"
                return report
            base_crops = crop_eval
            base_e2e = e2e_clean
            base_cls_cache = e2e_raw["_layout_cls_cache"]
            # For baseline self-reference, populate 100.0 self-agreement for cls checks
            base_e2e["layout_cls_acc_pct"] = 100.0
            base_e2e["layout_cls_macro_f1"] = 100.0
            base_e2e["layout_cls_is_self_reference"] = True
            crop_gate = {"status": STATUS_PASS, "passed": True, "failures": []}
            e2e_gate = {"status": STATUS_PASS, "passed": True, "failures": []}
        else:
            crop_gate = check_phase5_gates(base_crops, crop_eval, required_metrics=["router_crop_acc_pct"])
            e2e_gate = check_phase5_gates(base_e2e, e2e_clean, required_metrics=req_e2e)

        hybrid = _evaluate_hybrid_pdfs(test_dir, overrides, axial_head, providers, max_pdfs=20)
        passed = bool(crop_gate["passed"] and e2e_gate["passed"] and hybrid["status"] == STATUS_PASS)
        tested_sigs[sig] = pname
        report["profiles"][pname] = {
            "selections": prof_cfg["selections"],
            "storage": prof_cfg["storage"],
            "standalone_crops_eval": crop_eval,
            "end_to_end_eval": e2e_clean,
            "hybrid_pdf_check": hybrid,
            "standalone_crops_gate": crop_gate,
            "end_to_end_gate": e2e_gate,
            "overall_passed": passed,
        }
        print(
            f"  storage={prof_cfg['storage']['raw_mb_decimal']:.3f} MB | detF1={e2e_clean['det_f1']} | "
            f"penTEDS={e2e_clean['penalized_teds']} | FP_tbl={e2e_clean['false_positive_tables']} | "
            f"cls={e2e_clean['layout_cls_acc_pct']} | RO={e2e_clean['reading_order']} | "
            f"PII={e2e_clean['pii_recall_pct']} | crops={crop_gate['status']} | e2e={e2e_gate['status']}",
            flush=True,
        )

    out_path = EVAL_DIR / "phase5_v2_final_test_report.json"
    out_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"\nWrote Blind Final Test Report -> {out_path}", flush=True)
    return report


def main() -> int:
    parser = argparse.ArgumentParser(description="Run locked blind Phase 5 final test on untouched test_final/.")
    parser.add_argument("--profiles", nargs="*", default=None)
    parser.add_argument("--max-pages", type=int, default=None)
    parser.add_argument("--cpu", action="store_true")
    args = parser.parse_args()
    run_locked_final_test(profiles_to_run=args.profiles, max_pages=args.max_pages, use_cuda=not args.cpu)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
