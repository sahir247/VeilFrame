#!/usr/bin/env python3
"""Rigorous evaluation of OpenCV 5.1.0 native DNN engine (`ENGINE_OPENCV`)
on the exact locked 28,938,689-byte OCRia-nano v1.5.2 model bundle.

Zero ONNX Runtime fallback: explicitly passes `cv2.dnn.ENGINE_OPENCV`,
`DNN_BACKEND_OPENCV`, `DNN_TARGET_CPU`, and verifies all outputs against
the locked ORT CPU reference.

Subcommands:
  --mode rss_probe   Run isolated subprocess RAM/weight-expansion & latency probes
  --mode eval_split  Run full crops + E2E + PII diff + tables/layout on val_v2 & test_final_v2
  --mode all         Run both and save JSON report to scratch/ocria_eval/
"""

from __future__ import annotations

import argparse
import gc
import json
import os
import re
import subprocess
import sys
import time
from collections import defaultdict
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import cv2
import numpy as np
import onnx
import psutil

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from datasets.metrics import (
    compute_cer_wer,
    compute_reading_order_score,
    detection_prf,
    match_tables_geo_struct,
    multiclass_metrics,
    normalize_text,
)
from golden_ref.engine import OcriaOptions, OcriaReferenceEngine
from golden_ref.table_pipeline import AxialGridHead, BLOCK_CLASSES
from profiling import summarize_latencies

RAW_V152 = REPO_ROOT / "scratch/ocria_models/raw_v1.5.2"
OPT_V152 = REPO_ROOT / "scratch/ocria_models/opt_v152"
DATASETS_V2 = REPO_ROOT / "scratch/ocria_datasets_v2"
EVAL_DIR = REPO_ROOT / "scratch/ocria_eval"

LOCKED_MANIFEST = EVAL_DIR / "candidate_v152_28_9mb_manifest.json"
EXPECTED_RAW_BYTES = 28938689

MODEL_PATHS = {
    "det.onnx": RAW_V152 / "det.onnx",
    "router.onnx": RAW_V152 / "router.onnx",
    "rec_latin.onnx": RAW_V152 / "rec_latin.onnx",
    "rec_world.onnx": RAW_V152 / "rec_world.onnx",
    "tablenet.onnx": OPT_V152 / "tablenet_E_attn_ffn_int8_v152.onnx",
    "tablenet_axial.tnmx": OPT_V152 / "tablenet_axial_E_keep_heads_proj_v152.tnmx",
}


class OpenCvDnnSession:
    """Drop-in ORT-like adapter backed strictly by OpenCV 5.1 `ENGINE_OPENCV`."""

    def __init__(self, onnx_path: Path) -> None:
        if not hasattr(cv2.dnn, "ENGINE_OPENCV"):
            raise RuntimeError(f"cv2 {cv2.__version__} lacks ENGINE_OPENCV")
        assert cv2.dnn.ENGINE_OPENCV != cv2.dnn.ENGINE_ORT
        self.path = Path(onnx_path)
        t0 = time.perf_counter()
        self.net = cv2.dnn.readNetFromONNX(str(self.path), cv2.dnn.ENGINE_OPENCV)
        self.net.setPreferableBackend(cv2.dnn.DNN_BACKEND_OPENCV)
        self.net.setPreferableTarget(cv2.dnn.DNN_TARGET_CPU)
        self.load_ms = (time.perf_counter() - t0) * 1000.0
        # Read input/output names & metadata from ONNX protobuf only (no ORT runtime)
        model = onnx.load(str(self.path), load_external_data=False)
        init_names = {init.name for init in model.graph.initializer}
        self._inputs = [
            SimpleNamespace(name=i.name, type=str(i.type))
            for i in model.graph.input
            if i.name not in init_names
        ]
        self._outputs = [SimpleNamespace(name=o.name) for o in model.graph.output]
        self._meta = {p.key: p.value for p in model.metadata_props}
        self._out_names = [o.name for o in self._outputs]

    def get_inputs(self) -> list[SimpleNamespace]:
        return self._inputs

    def get_outputs(self) -> list[SimpleNamespace]:
        return self._outputs

    def get_modelmeta(self) -> SimpleNamespace:
        return SimpleNamespace(custom_metadata_map=self._meta)

    def run(self, output_names: list[str] | None, feeds: dict[str, np.ndarray]) -> list[np.ndarray]:
        req_outs = list(output_names) if output_names else self._out_names
        for k, v in feeds.items():
            arr = v.astype(np.uint8) if v.dtype == np.bool_ else np.ascontiguousarray(v)
            self.net.setInput(arr, k)
        res = self.net.forward(req_outs)
        return list(res) if isinstance(res, (list, tuple)) else [res]


def verify_locked_bundle() -> dict[str, Any]:
    manifest = json.loads(LOCKED_MANIFEST.read_text(encoding="utf-8"))
    assert manifest["storage"]["raw_bytes"] == EXPECTED_RAW_BYTES, manifest["storage"]
    total = 0
    for f in manifest["files"]:
        p = Path(f["path"])
        sz = p.stat().st_size
        assert sz == f["bytes"], f"Size mismatch for {p}: {sz} != {f['bytes']}"
        total += sz
    assert total == EXPECTED_RAW_BYTES, f"Sum mismatch: {total}"
    return {"raw_bytes": total, "version": manifest["version"], "hf_commit": manifest["hf_commit"]}


def _make_sample_feeds(name: str) -> dict[str, np.ndarray]:
    rng = np.random.RandomState(42)
    if name == "det":
        return {"x": rng.uniform(-1, 1, (1, 3, 1600, 1248)).astype(np.float32)}
    if name == "router":
        return {"x": rng.uniform(-1, 1, (16, 1, 32, 512)).astype(np.float32)}
    if name in ("rec_latin", "rec_world"):
        return {"x": rng.uniform(-1, 1, (8, 1, 48, 512)).astype(np.float32)}
    if name == "tablenet":
        n = 64
        mask = np.zeros((1, n), dtype=bool)
        mask[0, :50] = True
        return {
            "feats": rng.uniform(-1, 1, (1, n, 68)).astype(np.float32),
            "mask": mask,
            "pairf": rng.uniform(-1, 1, (1, n, n, 2)).astype(np.float32),
            "image": rng.uniform(0, 1, (1, 1, 768, 768)).astype(np.float32),
            "boxes": np.clip(rng.uniform(0, 1, (1, n, 4)), 0, 1).astype(np.float32),
            "valid": np.array([[1.0, 1.0]], dtype=np.float32),
        }
    raise ValueError(name)


def _single_rss_worker(engine_kind: str, model_key: str) -> dict[str, Any]:
    """Executed in a clean subprocess so RSS deltas are unpolluted."""
    proc = psutil.Process(os.getpid())
    path_map = {
        "det": MODEL_PATHS["det.onnx"],
        "router": MODEL_PATHS["router.onnx"],
        "rec_latin": MODEL_PATHS["rec_latin.onnx"],
        "rec_world": MODEL_PATHS["rec_world.onnx"],
        "tablenet": MODEL_PATHS["tablenet.onnx"],
    }
    mp = path_map[model_key]
    feeds = _make_sample_feeds(model_key)
    gc.collect()
    rss_before = proc.memory_info().rss

    if engine_kind == "opencv51":
        sess = OpenCvDnnSession(mp)
        load_ms = sess.load_ms
        rss_after_load = proc.memory_info().rss
        t0 = time.perf_counter()
        _ = sess.run(None, feeds)
        cold_ms = (time.perf_counter() - t0) * 1000.0
        rss_after_cold = proc.memory_info().rss
        warm = []
        for _ in range(5):
            t1 = time.perf_counter()
            _ = sess.run(None, feeds)
            warm.append((time.perf_counter() - t1) * 1000.0)
        rss_after_warm = proc.memory_info().rss
    elif engine_kind == "ort_cpu":
        import onnxruntime as ort
        sopts = ort.SessionOptions()
        sopts.log_severity_level = 3
        t0 = time.perf_counter()
        sess = ort.InferenceSession(str(mp), sess_options=sopts, providers=["CPUExecutionProvider"])
        load_ms = (time.perf_counter() - t0) * 1000.0
        rss_after_load = proc.memory_info().rss
        t1 = time.perf_counter()
        _ = sess.run(None, feeds)
        cold_ms = (time.perf_counter() - t1) * 1000.0
        rss_after_cold = proc.memory_info().rss
        warm = []
        for _ in range(5):
            t2 = time.perf_counter()
            _ = sess.run(None, feeds)
            warm.append((time.perf_counter() - t2) * 1000.0)
        rss_after_warm = proc.memory_info().rss
    else:
        raise ValueError(engine_kind)

    mib = 1024.0 * 1024.0
    file_mb = mp.stat().st_size / (1000.0 * 1000.0)
    load_delta_mib = (rss_after_load - rss_before) / mib
    peak_delta_mib = (max(rss_after_load, rss_after_cold, rss_after_warm) - rss_before) / mib
    return {
        "engine": engine_kind,
        "model": model_key,
        "file_bytes": mp.stat().st_size,
        "file_mb": round(file_mb, 3),
        "load_ms": round(load_ms, 2),
        "cold_forward_ms": round(cold_ms, 2),
        "warm_median_ms": round(float(np.median(warm)), 2),
        "warm_mean_ms": round(float(np.mean(warm)), 2),
        "warm_p95_ms": round(float(np.percentile(warm, 95)), 2),
        "rss_before_mib": round(rss_before / mib, 2),
        "rss_load_delta_mib": round(load_delta_mib, 2),
        "rss_cold_delta_mib": round((rss_after_cold - rss_before) / mib, 2),
        "rss_peak_delta_mib": round(peak_delta_mib, 2),
        "ram_to_file_ratio": round(load_delta_mib / max(mp.stat().st_size / mib, 0.01), 2),
    }


def run_rss_probes() -> list[dict[str, Any]]:
    rows = []
    for mk in ("det", "router", "rec_latin", "rec_world", "tablenet"):
        for eng in ("ort_cpu", "opencv51"):
            cmd = [
                sys.executable,
                str(Path(__file__).resolve()),
                "--worker-engine",
                eng,
                "--worker-model",
                mk,
            ]
            out = subprocess.check_output(cmd, text=True)
            row = json.loads(out.strip().splitlines()[-1])
            rows.append(row)
            print(
                f"  [{eng:8s}] {mk:10s} file={row['file_mb']:6.3f}MB "
                f"load={row['load_ms']:6.1f}ms cold={row['cold_forward_ms']:6.1f}ms "
                f"warm_med={row['warm_median_ms']:6.1f}ms "
                f"loadRSS+{row['rss_load_delta_mib']:6.2f}MiB ({row['ram_to_file_ratio']:4.2f}x) "
                f"peakRSS+{row['rss_peak_delta_mib']:6.2f}MiB",
                flush=True,
            )
    return rows


def build_engine(backend: str) -> OcriaReferenceEngine:
    ax, _ = AxialGridHead.from_tnet_bin(MODEL_PATHS["tablenet_axial.tnmx"])
    overrides = {
        "det.onnx": MODEL_PATHS["det.onnx"],
        "router.onnx": MODEL_PATHS["router.onnx"],
        "rec_latin.onnx": MODEL_PATHS["rec_latin.onnx"],
        "rec_world.onnx": MODEL_PATHS["rec_world.onnx"],
        "tablenet.onnx": MODEL_PATHS["tablenet.onnx"],
    }
    opts = OcriaOptions(run_layout=True, enable_optional_cjk_rtl=False)
    if backend == "ort_cpu":
        return OcriaReferenceEngine(
            RAW_V152,
            options=opts,
            providers=["CPUExecutionProvider"],
            model_overrides=overrides,
            axial_head_override=ax,
        )
    if backend == "opencv51":
        # Construct engine shell without touching ORT InferenceSession at all!
        import golden_ref.detector as det_mod
        import golden_ref.router_and_rec as rr_mod
        import golden_ref.engine as eng_mod

        orig_det_ort = det_mod.ort.InferenceSession
        orig_rr_ort = rr_mod.ort.InferenceSession
        orig_eng_ort = eng_mod.ort.InferenceSession
        factory = lambda path, sess_options=None, providers=None: OpenCvDnnSession(Path(path))
        det_mod.ort.InferenceSession = factory
        rr_mod.ort.InferenceSession = factory
        eng_mod.ort.InferenceSession = factory
        try:
            eng = OcriaReferenceEngine(
                RAW_V152,
                options=opts,
                providers=["CPUExecutionProvider"],
                model_overrides=overrides,
                axial_head_override=ax,
            )
        finally:
            det_mod.ort.InferenceSession = orig_det_ort
            rr_mod.ort.InferenceSession = orig_rr_ort
            eng_mod.ort.InferenceSession = orig_eng_ort

        # Fail-closed check: verify every single loaded session is OpenCvDnnSession!
        assert isinstance(eng.detector.session, OpenCvDnnSession)
        assert isinstance(eng.router.session, OpenCvDnnSession)
        assert isinstance(eng.recognizers["latin"].session, OpenCvDnnSession)
        assert isinstance(eng.recognizers["world"].session, OpenCvDnnSession)
        assert isinstance(eng.tablenet_sess, OpenCvDnnSession)
        return eng
    raise ValueError(backend)


def _norm_pii(s: str) -> str:
    return re.sub(r"[^a-z0-9]", "", s.lower())


def eval_crops(engine: OcriaReferenceEngine, split_dir: Path, crops_meta: list[dict[str, Any]]) -> dict[str, Any]:
    by_lang: dict[str, list[tuple[np.ndarray, dict[str, Any]]]] = defaultdict(list)
    for item in crops_meta:
        if item["expected_router_group"] not in ("latin", "world"):
            continue
        p = split_dir / item["image_rel"]
        img = cv2.imread(str(p), cv2.IMREAD_COLOR)
        if img is not None:
            by_lang[item["lang"]].append((cv2.cvtColor(img, cv2.COLOR_BGR2RGB), item))

    per_lang: dict[str, Any] = {}
    all_cers, all_wers = [], []
    router_ok = 0
    router_tot = 0
    lat_ms = []
    conf_samples: dict[str, list[float]] = {}
    text_samples: dict[str, list[str]] = {}
    for lang, items in sorted(by_lang.items()):
        imgs = [im for im, _ in items]
        exp_g = items[0][1]["expected_router_group"]
        t0 = time.perf_counter()
        groups, _, _, _ = engine.router.route(imgs)
        gi = 0 if exp_g == "latin" else 3
        reads = engine._rec_for(gi).read(imgs)
        lat_ms.append((time.perf_counter() - t0) * 1000.0)
        refs = [m["text"] for _, m in items]
        hyps = [r.text for r in reads]
        confs = [float(r.conf) for r in reads]
        conf_samples[lang] = confs
        text_samples[lang] = hyps
        for g in groups:
            router_tot += 1
            if g == gi:
                router_ok += 1
        cers, wers = [], []
        for rf, hp in zip(refs, hyps):
            c_v, w_v = compute_cer_wer(rf, hp)
            if c_v is not None:
                cers.append(c_v)
            if w_v is not None:
                wers.append(w_v)
        lang_cer = float(np.mean(cers)) if cers else 0.0
        lang_wer = float(np.mean(wers)) if wers else 0.0
        per_lang[lang] = {
            "n": len(items),
            "cer_pct": round(lang_cer, 4),
            "wer_pct": round(lang_wer, 4),
            "mean_conf": round(float(np.mean(confs)), 5),
            "min_conf": round(float(np.min(confs)), 5),
        }
        all_cers.append(lang_cer)
        all_wers.append(lang_wer)
    return {
        "crops_evaluated": router_tot,
        "router_acc_pct": round(100.0 * router_ok / max(router_tot, 1), 4),
        "macro_cer_pct": round(float(np.mean(all_cers)), 4),
        "macro_wer_pct": round(float(np.mean(all_wers)), 4),
        "per_language": per_lang,
        "total_ms": round(sum(lat_ms), 2),
        "_confs": conf_samples,
        "_texts": text_samples,
    }


def eval_split(split_name: str, split_dir: Path) -> dict[str, Any]:
    manifest = json.loads((split_dir / "manifest.json").read_text(encoding="utf-8"))
    pages_meta = manifest["pages"]
    crops_meta = manifest["crops"]

    print(f"\n=== [{split_name}] Evaluating {len(pages_meta)} pages + {len(crops_meta)} crops ===", flush=True)
    # 1. Run ORT CPU reference
    ort_eng = build_engine("ort_cpu")
    ort_crops = eval_crops(ort_eng, split_dir, crops_meta)
    ort_pages = _eval_pages(ort_eng, split_dir, pages_meta, ref_cls_map=None)
    ref_cls_map = ort_pages["_cls_map"]
    del ort_eng
    gc.collect()

    # 2. Run OpenCV 5.1 ENGINE_OPENCV (zero ORT sessions)
    cv_eng = build_engine("opencv51")
    cv_crops = eval_crops(cv_eng, split_dir, crops_meta)
    cv_pages = _eval_pages(cv_eng, split_dir, pages_meta, ref_cls_map=ref_cls_map)
    del cv_eng
    gc.collect()

    # Compare per-crop conf diffs & text exact matches
    conf_diffs = []
    exact_text = 0
    total_text = 0
    for lang, ocs in ort_crops["_confs"].items():
        ccs = cv_crops["_confs"].get(lang, [])
        ots = ort_crops["_texts"].get(lang, [])
        cts = cv_crops["_texts"].get(lang, [])
        for a, b in zip(ocs, ccs):
            conf_diffs.append(abs(a - b))
        for ta, tb in zip(ots, cts):
            total_text += 1
            if ta == tb:
                exact_text += 1

    # Per-instance PII diff
    ort_pii = ort_pages["_pii_outcomes"]
    cv_pii = cv_pages["_pii_outcomes"]
    assert set(ort_pii.keys()) == set(cv_pii.keys())
    newly_missed = sorted(k for k in ort_pii if ort_pii[k] and not cv_pii[k])
    newly_recovered = sorted(k for k in ort_pii if not ort_pii[k] and cv_pii[k])
    both_hit = sum(1 for k in ort_pii if ort_pii[k] and cv_pii[k])
    both_missed = sum(1 for k in ort_pii if not ort_pii[k] and not cv_pii[k])

    # Strip internal keys
    for d in (ort_crops, cv_crops):
        d.pop("_confs", None)
        d.pop("_texts", None)
    for d in (ort_pages, cv_pages):
        d.pop("_cls_map", None)
        d.pop("_pii_outcomes", None)

    # Per-language crop deltas
    crop_deltas = {}
    for lang in sorted(ort_crops["per_language"]):
        o = ort_crops["per_language"][lang]
        c = cv_crops["per_language"][lang]
        crop_deltas[lang] = {
            "d_cer_pp": round(c["cer_pct"] - o["cer_pct"], 4),
            "d_wer_pp": round(c["wer_pct"] - o["wer_pct"], 4),
            "d_mean_conf": round(c["mean_conf"] - o["mean_conf"], 5),
            "ort_cer": o["cer_pct"],
            "cv_cer": c["cer_pct"],
        }

    e2e_lang_deltas = {}
    for lang in sorted(ort_pages["per_language"]):
        o = ort_pages["per_language"][lang]
        c = cv_pages["per_language"][lang]
        e2e_lang_deltas[lang] = {
            "n": o["n"],
            "ort_cer": o["cer_pct"],
            "cv_cer": c["cer_pct"],
            "d_cer_pp": round(c["cer_pct"] - o["cer_pct"], 4),
            "d_wer_pp": round(c["wer_pct"] - o["wer_pct"], 4),
        }

    res = {
        "split": split_name,
        "pages": len(pages_meta),
        "crops_evaluated": cv_crops["crops_evaluated"],
        "ort_crops": ort_crops,
        "opencv51_crops": cv_crops,
        "crop_conf_diff": {
            "max": round(max(conf_diffs), 6) if conf_diffs else None,
            "mean": round(float(np.mean(conf_diffs)), 6) if conf_diffs else None,
            "p95": round(float(np.percentile(conf_diffs, 95)), 6) if conf_diffs else None,
            "exact_text_matches": exact_text,
            "total_text_crops": total_text,
        },
        "crop_deltas": crop_deltas,
        "ort_e2e": ort_pages,
        "opencv51_e2e": cv_pages,
        "e2e_lang_deltas": e2e_lang_deltas,
        "pii_instance_diff": {
            "total": len(ort_pii),
            "both_hit": both_hit,
            "both_missed": both_missed,
            "newly_missed_count": len(newly_missed),
            "newly_recovered_count": len(newly_recovered),
            "newly_missed": newly_missed[:20],
            "newly_recovered": newly_recovered[:20],
        },
    }
    print(
        f"  [{split_name}] CROPS: ORT CER={ort_crops['macro_cer_pct']:.4f}% router={ort_crops['router_acc_pct']:.2f}% | "
        f"CV5.1 CER={cv_crops['macro_cer_pct']:.4f}% router={cv_crops['router_acc_pct']:.2f}% | "
        f"conf_diff max={res['crop_conf_diff']['max']} mean={res['crop_conf_diff']['mean']}",
        flush=True,
    )
    print(
        f"  [{split_name}] E2E: ORT detF1={ort_pages['det_f1']:.4f} penTEDS={ort_pages['pen_teds']} "
        f"PII={ort_pages['pii_hits']}/{ort_pages['pii_total']} med={ort_pages['latency']['median_ms']:.1f}ms | "
        f"CV5.1 detF1={cv_pages['det_f1']:.4f} penTEDS={cv_pages['pen_teds']} clsAgree={cv_pages['layout_cls_agree_pct']} "
        f"PII={cv_pages['pii_hits']}/{cv_pages['pii_total']} (miss={len(newly_missed)}, rec={len(newly_recovered)}) "
        f"med={cv_pages['latency']['median_ms']:.1f}ms",
        flush=True,
    )
    return res


def _eval_pages(
    engine: OcriaReferenceEngine,
    split_dir: Path,
    pages_meta: list[dict[str, Any]],
    ref_cls_map: dict[str, list[int]] | None,
) -> dict[str, Any]:
    det_ps, det_rs, det_f1s = [], [], []
    by_lang_refs: dict[str, list[str]] = defaultdict(list)
    by_lang_hyps: dict[str, list[str]] = defaultdict(list)
    table_tp = table_fp = table_fn = 0
    matched_teds_all, matched_steds_all = [], []
    pteds_sum = psteds_sum = 0.0
    p_denom = 0
    cls_map: dict[str, list[int]] = {}
    cls_ref_all, cls_pred_all = [], []
    pii_outcomes: dict[str, bool] = {}
    flip_ok = flip_tot = 0
    ro_scores = []
    latencies = []
    crashes = nans = missing = invalid_tbl = 0

    for item in pages_meta:
        pid = item["page_id"]
        img_p = split_dir / item["image_rel"]
        img_bgr = cv2.imread(str(img_p), cv2.IMREAD_COLOR)
        if img_bgr is None:
            missing += 1
            continue
        img_rgb = cv2.cvtColor(img_bgr, cv2.COLOR_BGR2RGB)
        gt_p = split_dir / item["gt_rel"]
        gt = json.loads(gt_p.read_text(encoding="utf-8"))
        lang = item["lang"]
        dpi = float(gt.get("dpi", 200.0))

        try:
            t0 = time.perf_counter()
            out = engine.run_image(img_rgb, dpi=dpi, page_number=1)
            latencies.append((time.perf_counter() - t0) * 1000.0)
        except Exception as exc:
            crashes += 1
            if crashes <= 3:
                print(f"    [CRASH] {pid}: {exc!r}", flush=True)
            continue

        # Check finite confs
        if any(not np.isfinite(ln.conf) for ln in out.ocr_lines):
            nans += 1

        # Orientation
        if "flipped_180" in gt:
            flip_tot += 1
            if bool(out.flipped_180) == bool(gt["flipped_180"]):
                flip_ok += 1

        # Detection P/R/F1
        gt_boxes = [ln["bbox_px"] for ln in gt.get("lines", []) if ln.get("bbox_px")]
        pred_boxes = [ln.bbox_px for ln in out.ocr_lines]
        if gt_boxes:
            p_v, r_v, f1_v, _, _, _ = detection_prf(gt_boxes, pred_boxes, iou_thresh=0.5)
            if p_v is not None:
                det_ps.append(p_v)
            if r_v is not None:
                det_rs.append(r_v)
            if f1_v is not None:
                det_f1s.append(f1_v)

        # E2E CER/WER
        by_lang_refs[lang].append(gt.get("full_text", ""))
        by_lang_hyps[lang].append(out.text)

        # Reading order
        gt_ro = [ln.get("text", "") for ln in gt.get("lines", []) if ln.get("text")]
        pred_ro = [ln.text for ln in out.ocr_lines]
        if len(gt_ro) >= 2 and pred_ro:
            ro_v = compute_reading_order_score(gt_ro, pred_ro)
            if ro_v is not None:
                ro_scores.append(ro_v)

        # Tables
        gt_tbls = gt.get("tables", [])
        pred_tbls = [{"html": t.html, "bbox_pt": t.bbox_pt, "n_rows": t.n_rows, "n_cols": t.n_cols} for t in out.tables]
        for t in out.tables:
            if t.n_rows <= 0 or t.n_cols <= 0:
                invalid_tbl += 1
        if gt_tbls or pred_tbls:
            tm = match_tables_geo_struct(gt_tbls, pred_tbls, gt_lines=gt.get("lines", []), dpi=dpi)
            table_tp += tm["tp"]
            table_fp += tm["fp"]
            table_fn += tm["fn"]
            matched_teds_all.extend(tm["matched_teds"])
            matched_steds_all.extend(tm["matched_steds"])
            pteds_sum += tm["penalized_teds_sum"]
            psteds_sum += tm["penalized_steds_sum"]
            p_denom += tm["penalized_denom"]

        # Layout cls agreement vs ORT CPU reference
        block_cls = [BLOCK_CLASSES.index(b["class_name"]) if b.get("class_name") in BLOCK_CLASSES else -1 for b in out.layout_blocks]
        cls_map[pid] = block_cls
        if ref_cls_map is not None and pid in ref_cls_map:
            rc = ref_cls_map[pid]
            if len(rc) == len(block_cls):
                cls_ref_all.extend(rc)
                cls_pred_all.extend(block_cls)
            else:
                m_len = max(len(rc), len(block_cls))
                for k in range(m_len):
                    cls_ref_all.append(rc[k] if k < len(rc) else -2)
                    cls_pred_all.append(block_cls[k] if k < len(block_cls) else -3)

        # PII recall (only rendered tokens inside full_text!)
        norm_gt = _norm_pii(gt.get("full_text", ""))
        norm_pred = _norm_pii(out.text)
        for idx, tok in enumerate(gt.get("pii_tokens", [])):
            val = tok.get("value", "") if isinstance(tok, dict) else str(tok)
            nv = _norm_pii(val)
            if nv and nv in norm_gt:
                key = f"{pid}::pii{idx}::{val}"
                pii_outcomes[key] = nv in norm_pred

    per_lang = {}
    for lang in sorted(by_lang_refs):
        cs, ws = [], []
        for rf, hp in zip(by_lang_refs[lang], by_lang_hyps[lang]):
            c_v, w_v = compute_cer_wer(rf, hp)
            if c_v is not None:
                cs.append(c_v)
            if w_v is not None:
                ws.append(w_v)
        per_lang[lang] = {
            "n": len(by_lang_refs[lang]),
            "cer_pct": round(float(np.mean(cs)), 4) if cs else None,
            "wer_pct": round(float(np.mean(ws)), 4) if ws else None,
        }

    cls_agree = None
    if cls_ref_all:
        ok = sum(1 for a, b in zip(cls_ref_all, cls_pred_all) if a == b)
        cls_agree = round(100.0 * ok / len(cls_ref_all), 4)

    pii_hits = sum(1 for v in pii_outcomes.values() if v)
    pii_tot = len(pii_outcomes)
    return {
        "det_precision": round(float(np.mean(det_ps)), 4) if det_ps else None,
        "det_recall": round(float(np.mean(det_rs)), 4) if det_rs else None,
        "det_f1": round(float(np.mean(det_f1s)), 4) if det_f1s else None,
        "flip_acc_pct": round(100.0 * flip_ok / flip_tot, 4) if flip_tot else None,
        "tables_tp_fp_fn": [table_tp, table_fp, table_fn],
        "teds": round(float(np.mean(matched_teds_all)), 4) if matched_teds_all else None,
        "steds": round(float(np.mean(matched_steds_all)), 4) if matched_steds_all else None,
        "pen_teds": round(pteds_sum / p_denom, 4) if p_denom else None,
        "pen_steds": round(psteds_sum / p_denom, 4) if p_denom else None,
        "ro_score": round(float(np.mean(ro_scores)), 4) if ro_scores else None,
        "layout_cls_agree_pct": cls_agree,
        "pii_hits": pii_hits,
        "pii_total": pii_tot,
        "pii_recall_pct": round(100.0 * pii_hits / pii_tot, 4) if pii_tot else None,
        "safety": {"crashes": crashes, "nans": nans, "missing": missing, "invalid_tables": invalid_tbl},
        "latency": summarize_latencies(latencies),
        "per_language": per_lang,
        "_cls_map": cls_map,
        "_pii_outcomes": pii_outcomes,
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=["rss_probe", "eval_split", "all"], default="all")
    ap.add_argument("--worker-engine", default=None)
    ap.add_argument("--worker-model", default=None)
    args = ap.parse_args()

    if args.worker_engine and args.worker_model:
        print(json.dumps(_single_rss_worker(args.worker_engine, args.worker_model)))
        return 0

    bundle_info = verify_locked_bundle()
    print(f"Verified locked bundle: {bundle_info}", flush=True)
    report: dict[str, Any] = {
        "schema_version": "opencv51_engine_eval_v1",
        "cv2_version": cv2.__version__,
        "engine_explicit": "cv2.dnn.ENGINE_OPENCV (zero ORT fallback)",
        "bundle": bundle_info,
    }

    if args.mode in ("rss_probe", "all"):
        print("\n=== Isolated Subprocess RSS / Weight Expansion & Latency Probes ===", flush=True)
        report["rss_probes"] = run_rss_probes()

    if args.mode in ("eval_split", "all"):
        report["val_v2"] = eval_split("val_v2", DATASETS_V2 / "val_v2")
        report["test_final_v2"] = eval_split("test_final_v2", DATASETS_V2 / "test_final_v2")

    out_p = EVAL_DIR / "opencv51_ocria_v152_full_report.json"
    out_p.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"\nSAVED {out_p}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
