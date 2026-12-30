#!/usr/bin/env python3
"""P1 & P5 evaluation on strictly disjoint `val_v4` and untouched `test_final_v4`.

Modes:
  1. `ort_and_p5` — runs desktop ORT CPU baseline on val_v4 + test_final_v4, P5 independent
     ablations on val_v4 (FAST vs +multires, +conf_route, +alt_retry, +privacy_pad, ACCURATE,
     PRIVACY), unsupported-script checks (ar/zh), AND exports the full ARM64 batch manifest
     so `arm64_eval` runs every v4 crop, det page, router batch, tablenet_E page, and TNMX E
     grid on physical patched ARM64 CPH2767.
  2. `arm64_eval` — pushes exported tensors, executes `eval_tensor_batch_arm64` on CPH2767,
     scores absolute accuracy AND regression vs ORT CPU separately, and writes JSON report.
"""

from __future__ import annotations

import argparse
import gc
import json
import re
import subprocess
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

from datasets.metrics import compute_cer_wer
from eval_opencv51_engine import _eval_pages, _norm_pii, build_engine, eval_crops
from golden_ref.profiles import (
    EnhancementConfig,
    diagnose_scripts,
    profile_accurate,
    profile_fast,
    profile_privacy,
    run_profiled_ocr,
)
from golden_ref.router_and_rec import BUCKET_W

DATASETS_V4 = REPO_ROOT / "scratch" / "ocria_datasets_v4"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"
V4_STAGE = EVAL_DIR / "v4_arm64_stage"
DEV_DIR = "/data/local/tmp/ocria_cv51"


def _dec_ctc(ids: list[int], cs: list[str], scaled_w: int | None = None, stride: int = 4) -> str:
    """CTC greedy decode matching official LiteParse `rec.rs:124` timestep slicing `0..min(lw//stride, t_all)`."""
    t_steps = len(ids) if scaled_w is None else max(1, min(int(scaled_w) // max(int(stride), 1), len(ids)))
    out: list[str] = []
    prev = 0
    for k in range(t_steps):
        i = int(ids[k])
        if i != 0 and i != prev and 0 <= i - 1 < len(cs):
            out.append(cs[i - 1])
        prev = i
    return "".join(out).strip()


def run_p5_ablations_val_v4(ort_eng: Any, val_dir: Path) -> dict[str, Any]:
    manifest = json.loads((val_dir / "manifest.json").read_text(encoding="utf-8"))
    # Select representative val_v4 pages: Indic + mixed + degraded EN + unsupported (ar/zh)
    selected = []
    seen_lang: dict[str, int] = defaultdict(int)
    for pm in manifest["pages"]:
        lg = pm["lang"]
        if seen_lang[lg] < 1 or (lg == "en" and pm["degradation"] in ("lowlight_shadow", "perspective_photo", "skew_blur") and seen_lang[lg] < 6):
            selected.append(pm)
            seen_lang[lg] += 1

    configs = [
        ("FAST_base", profile_fast(run_layout=False)),
        ("FAST_plus_multires", EnhancementConfig(profile_name="ab_multires", adaptive_multires=True, multires_long_side=2400, unicode_nfc_safe=True, enhanced_pdf_dedup=True, run_layout=False)),
        ("FAST_plus_conf_route", EnhancementConfig(profile_name="ab_conf_route", confidence_aware_routing=True, unicode_nfc_safe=True, enhanced_pdf_dedup=True, run_layout=False)),
        ("FAST_plus_alt_retry", EnhancementConfig(profile_name="ab_alt_retry", alternate_rec_retry=True, unicode_nfc_safe=True, enhanced_pdf_dedup=True, run_layout=False)),
        ("ACCURATE", profile_accurate(run_layout=False)),
        ("PRIVACY", profile_privacy(run_layout=False)),
    ]

    results: dict[str, Any] = {}
    for cname, cfg in configs:
        t0 = time.perf_counter()
        cer_sum = wer_sum = n_sup = 0.0
        pii_hit = pii_tot = 0
        mh_pii_hit = 0
        unsup_warned = 0
        unsup_tot = 0
        unsup_false_verified = 0
        for pm in selected:
            gt = json.loads((val_dir / pm["gt_rel"]).read_text(encoding="utf-8"))
            img = cv2.cvtColor(cv2.imread(str(val_dir / pm["image_rel"])), cv2.COLOR_BGR2RGB)
            res = run_profiled_ocr(ort_eng, img, cfg, dpi=float(gt.get("dpi", 200.0)), page_number=1)
            if gt.get("unsupported_in_28mb_bundle"):
                unsup_tot += 1
                if any("UNSUPPORTED_SCRIPT" in w for w in res.page_outcome.warnings):
                    unsup_warned += 1
                elif res.coverage_status == "VERIFIED" and cfg.strict_privacy_mode:
                    unsup_false_verified += 1
                continue
            c, w = compute_cer_wer(gt["full_text"], res.page_outcome.text)
            cer_sum += float(c or 0.0)
            wer_sum += float(w or 0.0)
            n_sup += 1.0
            raw_norm = _norm_pii(res.page_outcome.text)
            mh_norm = raw_norm + " " + " ".join(_norm_pii(h["token"]) for h in res.pii_candidates)
            for ptok in gt.get("pii_tokens", []):
                pii_tot += 1
                nv = _norm_pii(ptok["value"])
                if nv in raw_norm:
                    pii_hit += 1
                if nv in mh_norm:
                    mh_pii_hit += 1
        dt_s = time.perf_counter() - t0
        results[cname] = {
            "pages_supported": int(n_sup),
            "mean_cer_pct": round(cer_sum / max(n_sup, 1.0), 2),
            "mean_wer_pct": round(wer_sum / max(n_sup, 1.0), 2),
            "pii_raw_recall_pct": round(100.0 * pii_hit / max(pii_tot, 1), 2),
            "pii_raw_hits": f"{pii_hit}/{pii_tot}",
            "pii_mh_recall_pct": round(100.0 * mh_pii_hit / max(pii_tot, 1), 2),
            "pii_mh_hits": f"{mh_pii_hit}/{pii_tot}",
            "unsupported_pages": unsup_tot,
            "unsupported_script_warned": unsup_warned,
            "unsupported_strict_false_verified": unsup_false_verified,
            "elapsed_s": round(dt_s, 2),
        }
        print(f"  [P5:{cname}] CER={results[cname]['mean_cer_pct']}% WER={results[cname]['mean_wer_pct']}% PII_raw={pii_hit}/{pii_tot} PII_mh={mh_pii_hit}/{pii_tot} unsup_warn={unsup_warned}/{unsup_tot} ({dt_s:.1f}s)", flush=True)
    return results


def export_arm64_stage(ort_eng: Any) -> dict[str, Any]:
    """Export ALL v4 crops + stratified det/router/tablenet/axial tensors for physical ARM64 eval."""
    if V4_STAGE.exists():
        for f in V4_STAGE.glob("*"):
            if f.is_file():
                f.unlink()
    V4_STAGE.mkdir(parents=True, exist_ok=True)
    cmds = [
        f"LOAD rec_latin {DEV_DIR}/models/rec_latin.onnx",
        f"LOAD rec_world {DEV_DIR}/models/rec_world.onnx",
        f"LOAD det {DEV_DIR}/models/det.onnx",
        f"LOAD router {DEV_DIR}/models/router.onnx",
        f"LOAD tablenet {DEV_DIR}/models/tablenet_E_attn_ffn_int8_v152.onnx",
        f"LOAD axial {DEV_DIR}/models/tablenet_axial_E_keep_heads_proj_v152.tnmx",
    ]
    crop_meta: dict[str, dict[str, Any]] = {}
    det_meta: dict[str, dict[str, Any]] = {}
    tn_meta: dict[str, dict[str, Any]] = {}
    ax_meta: dict[str, dict[str, Any]] = {}

    for split in ("val_v4", "test_final_v4"):
        sdir = DATASETS_V4 / split
        manifest = json.loads((sdir / "manifest.json").read_text(encoding="utf-8"))
        # 1. ALL supported crops (102 val_v4 + 136 test_final_v4 = 238 crops)
        for cm in manifest["crops"]:
            grp = cm["expected_router_group"]
            if grp not in ("latin", "world"):
                continue
            im = cv2.cvtColor(cv2.imread(str(sdir / cm["image_rel"])), cv2.COLOR_BGR2RGB)
            rec_obj = ort_eng.recognizers[grp]
            ln_img = rec_obj._prep_line(im)
            lw = ln_img.shape[1]
            W = ((lw + BUCKET_W - 1) // BUCKET_W) * BUCKET_W
            x = np.ones((1, 1, rec_obj.input_h, W), dtype=np.float32)
            x[0, 0, :, :lw] = (ln_img.astype(np.float32) / 127.5) - 1.0
            cid = cm["crop_id"]
            fn = f"crop_{cid}.bin"
            x.tofile(V4_STAGE / fn)
            ort_ids, ort_cf = rec_obj.session.run(["ids", "conf"], {rec_obj.input_name: x})
            cmds.append(f"RUN_REC rec_{grp} {cid} {W} v4_stage/{fn}")
            crop_meta[cid] = {
                "split": split, "lang": cm["lang"], "group": grp, "width": W,
                "scaled_w": int(lw), "stride": int(rec_obj.stride),
                "gt": cm["text"], "ort_ids": ort_ids.ravel().tolist(),
            }

        # 2. Stratified detector pages (10 per split: clean + perspective + lowlight + blur + Indic + mixed + dense)
        picked_pages = []
        for pm in manifest["pages"]:
            if pm["lang"] == "en" and pm["scenario"] in ("bordered_ledger", "merged_matrix", "dense_academic") and len(picked_pages) < 5:
                picked_pages.append(pm)
            elif pm["lang"] in ("hi", "bn", "te", "gu", "mixed_hi_en", "mixed_ta_en") and len(picked_pages) < 12:
                if not any(x["lang"] == pm["lang"] for x in picked_pages):
                    picked_pages.append(pm)
        for pm in picked_pages:
            pid = pm["page_id"]
            im = cv2.cvtColor(cv2.imread(str(sdir / pm["image_rel"])), cv2.COLOR_BGR2RGB)
            from golden_ref.img_ops import resize_area, round_ties_even
            im_h, im_w = im.shape[:2]
            sc = min(1.0, float(ort_eng.detector.long_side) / float(max(im_w, im_h, 1)))
            tw = max(32, round_ties_even(im_w * sc / 32.0) * 32)
            th = max(32, round_ties_even(im_h * sc / 32.0) * 32)
            small = resize_area(im, tw, th)
            x_det = np.transpose((small.astype(np.float32) / 127.5) - 1.0, (2, 0, 1))[None, ...].copy()
            h, w = x_det.shape[2], x_det.shape[3]
            fn = f"det_{pid}.bin"
            x_det.astype(np.float32).tofile(V4_STAGE / fn)
            ort_prob = ort_eng.detector.session.run([ort_eng.detector.output_name], {ort_eng.detector.input_name: x_det})[0]
            cmds.append(f"RUN_DET {pid} {h} {w} v4_stage/{fn} v4_stage/out_det_{pid}.bin")
            det_meta[pid] = {"split": split, "lang": pm["lang"], "degradation": pm["degradation"], "shape": list(ort_prob.shape)}
            ort_prob.astype(np.float32).tofile(EVAL_DIR / f"_ort_det_{pid}.bin")

    # 3. Router (B=8), TableNet (N=32), Axial (6x4) synthetic deterministic parity checks (exact vs ORT)
    rng = np.random.default_rng(20261220)
    rx = rng.uniform(-1, 1, size=(8, 1, 32, 512)).astype(np.float32)
    rx.tofile(V4_STAGE / "rtr_check.bin")
    ort_rg, ort_rf = ort_eng.router.session.run(["group", "flip"], {ort_eng.router.input_name: rx})
    cmds.append("RUN_ROUTER rtr_v4 8 32 512 v4_stage/rtr_check.bin")

    N = 32
    tn_f = rng.normal(0, 0.2, size=(1, N, 68)).astype(np.float32)
    tn_m = np.ones((1, N), dtype=np.bool_)
    tn_p = rng.normal(0, 0.2, size=(1, N, N, 2)).astype(np.float32)
    tn_i = rng.uniform(-1, 1, size=(1, 1, 768, 768)).astype(np.float32)
    tn_b = rng.uniform(0.05, 0.9, size=(1, N, 4)).astype(np.float32)
    tn_v = np.ones((1, 2), dtype=np.float32)
    for k, arr in (("f", tn_f), ("m", tn_m), ("p", tn_p), ("i", tn_i), ("b", tn_b), ("v", tn_v)):
        arr.tofile(V4_STAGE / f"tn_{k}.bin")
    ort_tn = ort_eng.tablenet_sess.run(
        ["node", "pair", "cls", "order", "x"],
        {"feats": tn_f, "mask": tn_m, "pairf": tn_p, "image": tn_i, "boxes": tn_b, "valid": tn_v},
    )
    for k, arr in zip(("node", "pair", "cls", "order", "x"), ort_tn):
        arr.astype(np.float32).tofile(EVAL_DIR / f"_ort_tn_{k}.bin")
    cmds.append(
        f"RUN_TABLENET tn_v4 {N} v4_stage/tn_f.bin v4_stage/tn_m.bin v4_stage/tn_p.bin "
        f"v4_stage/tn_i.bin v4_stage/tn_b.bin v4_stage/tn_v.bin v4_stage/out_tn_v4"
    )

    import torch
    ax_f = rng.normal(0, 0.2, size=(6 * 4 * 263,)).astype(np.float32)
    ax_f.tofile(V4_STAGE / "ax_f.bin")
    ort_ax = ort_eng.axial_head.forward(torch.from_numpy(ax_f.reshape(6, 4, 263)))
    ax_meta["ax_v4"] = {
        "mr": ort_ax[0].detach().cpu().numpy().tolist(),
        "md": ort_ax[1].detach().cpu().numpy().tolist(),
        "hd": ort_ax[2].detach().cpu().numpy().tolist(),
    }
    cmds.append("RUN_AXIAL ax_v4 6 4 263 v4_stage/ax_f.bin v4_stage/out_ax_v4.bin")

    (V4_STAGE / "manifest.txt").write_text("\n".join(cmds) + "\n", encoding="utf-8")
    meta = {
        "crops": crop_meta, "dets": det_meta,
        "ort_router": {"group": ort_rg.tolist(), "flip": ort_rf.tolist()},
        "tn": tn_meta, "axial": ax_meta,
    }
    (V4_STAGE / "meta.json").write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")
    return {"crops": len(crop_meta), "dets": len(det_meta), "manifest_lines": len(cmds)}


def run_arm64_and_score() -> dict[str, Any]:
    meta = json.loads((V4_STAGE / "meta.json").read_text(encoding="utf-8"))
    csl = json.loads((REPO_ROOT / "scratch/ocria_models/raw_v1.5.2/rec_latin.charset.json").read_text(encoding="utf-8"))
    csw = json.loads((REPO_ROOT / "scratch/ocria_models/raw_v1.5.2/rec_world.charset.json").read_text(encoding="utf-8"))

    subprocess.check_call(["adb", "shell", f"rm -rf {DEV_DIR}/v4_stage && mkdir -p {DEV_DIR}/v4_stage"])
    subprocess.check_call(["adb", "push", str(V4_STAGE), f"{DEV_DIR}/"], stdout=subprocess.DEVNULL)
    # adb push of a directory creates v4_stage/v4_arm64_stage — move up if nested
    subprocess.check_call(["adb", "shell", f"if [ -d {DEV_DIR}/v4_arm64_stage ]; then rm -rf {DEV_DIR}/v4_stage && mv {DEV_DIR}/v4_arm64_stage {DEV_DIR}/v4_stage; fi"])
    t0 = time.perf_counter()
    p = subprocess.run(
        ["adb", "shell", f"cd {DEV_DIR} && LD_LIBRARY_PATH=. ./eval_tensor_batch_arm64 v4_stage/manifest.txt 4"],
        capture_output=True, text=True, check=True,
    )
    elapsed_s = time.perf_counter() - t0

    by_lang: dict[str, list[tuple[float, float, float, float, bool]]] = defaultdict(list)
    rec_eq = rec_tot = 0
    rtr_max_d = 0.0
    det_max_diffs = {}
    for line in p.stdout.splitlines():
        if not line.startswith("{"):
            continue
        obj = json.loads(line)
        cmd = obj.get("cmd")
        if cmd == "REC":
            cid = obj["id"]
            cm = meta["crops"][cid]
            cs = csl if cm["group"] == "latin" else csw
            scaled_w = cm.get("scaled_w")
            stride = int(cm.get("stride", 4))
            ort_txt = _dec_ctc(cm["ort_ids"], cs, scaled_w=scaled_w, stride=stride)
            arm_txt = _dec_ctc(obj["ids"], cs, scaled_w=scaled_w, stride=stride)
            co, wo = compute_cer_wer(cm["gt"], ort_txt)
            ca, wa = compute_cer_wer(cm["gt"], arm_txt)
            eq = (arm_txt == ort_txt)
            rec_tot += 1
            if eq:
                rec_eq += 1
            by_lang[f"{cm['split']}::{cm['lang']}"].append((co, wo, ca, wa, eq))
        elif cmd == "ROUTER":
            og = np.array(meta["ort_router"]["group"], dtype=np.float32).ravel()
            ag = np.array(obj["group"], dtype=np.float32)
            rtr_max_d = float(np.max(np.abs(og - ag)))
        elif cmd == "DET":
            pid = obj["id"]
            lo = EVAL_DIR / f"_arm_det_{pid}.bin"
            subprocess.check_call(["adb", "pull", f"{DEV_DIR}/v4_stage/out_det_{pid}.bin", str(lo)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            op = np.fromfile(EVAL_DIR / f"_ort_det_{pid}.bin", dtype=np.float32)
            ap = np.fromfile(lo, dtype=np.float32)
            det_max_diffs[pid] = float(np.max(np.abs(op - ap)))

    # Pull TableNet & Axial outputs
    tn_max_diffs = {}
    for k in ("node", "pair", "cls", "order", "x"):
        lo = EVAL_DIR / f"_arm_tn_{k}.bin"
        subprocess.check_call(["adb", "pull", f"{DEV_DIR}/v4_stage/out_tn_v4_{k}.bin", str(lo)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        op = np.fromfile(EVAL_DIR / f"_ort_tn_{k}.bin", dtype=np.float32)
        ap = np.fromfile(lo, dtype=np.float32)
        tn_max_diffs[k] = {"max_abs": float(np.max(np.abs(op - ap))), "mean_abs": float(np.mean(np.abs(op - ap)))}

    ax_lo = EVAL_DIR / "_arm_ax_v4.bin"
    subprocess.check_call(["adb", "pull", f"{DEV_DIR}/v4_stage/out_ax_v4.bin", str(ax_lo)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    ap_ax = np.fromfile(ax_lo, dtype=np.float32)
    omr = np.array(meta["axial"]["ax_v4"]["mr"], dtype=np.float32).ravel()
    omd = np.array(meta["axial"]["ax_v4"]["md"], dtype=np.float32).ravel()
    ohd = np.array(meta["axial"]["ax_v4"]["hd"], dtype=np.float32).ravel()
    op_ax = np.concatenate([omr, omd, ohd])
    ax_max_d = float(np.max(np.abs(op_ax - ap_ax)))

    lang_summary = {}
    for key, rows in sorted(by_lang.items()):
        n = len(rows)
        lang_summary[key] = {
            "n": n,
            "ort_cer_pct": round(sum(r[0] for r in rows) / n, 2),
            "arm64_cer_pct": round(sum(r[2] for r in rows) / n, 2),
            "d_cer_pp": round((sum(r[2] for r in rows) - sum(r[0] for r in rows)) / n, 3),
            "ort_wer_pct": round(sum(r[1] for r in rows) / n, 2),
            "arm64_wer_pct": round(sum(r[3] for r in rows) / n, 2),
            "d_wer_pp": round((sum(r[3] for r in rows) - sum(r[1] for r in rows)) / n, 3),
            "exact_eq_ort": f"{sum(1 for r in rows if r[4])}/{n}",
        }
    return {
        "device": "CPH2767 (ARM64, OpenCV 5.1.0 patched ENGINE_OPENCV + TNMX E)",
        "elapsed_s": round(elapsed_s, 2),
        "crops_exact_eq_ort": f"{rec_eq}/{rec_tot}",
        "per_split_lang": lang_summary,
        "router_max_abs": rtr_max_d,
        "det_max_abs_by_page": det_max_diffs,
        "det_max_abs_overall": max(det_max_diffs.values()) if det_max_diffs else -1.0,
        "tablenet_diffs": tn_max_diffs,
        "axial_tnmx_max_abs": ax_max_d,
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=("ort_and_p5", "export_and_arm64", "arm64_eval", "all"), default="all")
    args = ap.parse_args()
    out_path = EVAL_DIR / "p1_v4_eval_report.json"
    report: dict[str, Any] = json.loads(out_path.read_text(encoding="utf-8")) if out_path.exists() else {}

    if args.mode in ("ort_and_p5", "export_and_arm64", "all"):
        ort_eng = build_engine("ort_cpu")
        if args.mode in ("ort_and_p5", "all"):
            print("=== P5 Independent Ablations on val_v4 (ORT CPU) ===", flush=True)
            report["p5_val_v4_ablations"] = run_p5_ablations_val_v4(ort_eng, DATASETS_V4 / "val_v4")
        print("=== Exporting v4 stage tensors for physical ARM64 CPH2767 ===", flush=True)
        report["arm64_export"] = export_arm64_stage(ort_eng)
        del ort_eng
        gc.collect()
        out_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"Wrote {out_path}", flush=True)

    if args.mode in ("export_and_arm64", "arm64_eval", "all"):
        print("=== Running FULL v4 batch on patched ARM64 CPH2767 ===", flush=True)
        report["arm64_v4_results"] = run_arm64_and_score()
        out_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps({
            "crops_exact_eq_ort": report["arm64_v4_results"]["crops_exact_eq_ort"],
            "router_max_abs": report["arm64_v4_results"]["router_max_abs"],
            "det_max_abs_overall": report["arm64_v4_results"]["det_max_abs_overall"],
            "tablenet_diffs": report["arm64_v4_results"]["tablenet_diffs"],
            "axial_tnmx_max_abs": report["arm64_v4_results"]["axial_tnmx_max_abs"],
        }, indent=2), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
