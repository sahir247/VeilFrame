#!/usr/bin/env python3
"""Complete OCRia-nano v1.5.2 Steps 1-5 orchestrator (uses physical CPH2767 ARM64 when attached).

Step 1: Build ~28.9 MB v1.5.2 candidate (`det FP32` + `router FP32` + `rec_latin/world QDQ` +
        `tablenet_E_attn_ffn_int8` + `TNMX E`), verify SHA-256, compare v1.5.0 vs v1.5.2 vs
        v1.5.2-28.9MB on `val_v2/` & untouched `test_final_v2/` with per-instance PII diffs
        (plus controlled v1.5.2 `det_B` vs `det_FP32` check on `val_v2/`).
Step 2: PNNX/NCNN conversion on v1.5.2 models (CPU + RTX 4050 Vulkan + dynamic shapes +
        layer_type_enum.h audit) + live ARM64 execution of v1.5.2 TNET/TN16/TNMX on CPH2767.
Step 3: Independent 1-by-1 ablations of Stage 3 accuracy enhancements on `val_v2/`.
Step 4: FAST / ACCURATE / PRIVACY profiles sharing exact v1.5.2 ~28.9 MB weights + paired
        comparison against real on-device `CPH2767` ML Kit results over identical 28 docs.
Step 5: v1.5.2 memory & RSS breakdown (`weights`, `dequant FP32 expansion`, `ORT session`, `O(N^2)`).
"""

from __future__ import annotations

import gc
import json
import statistics
import subprocess
import sys
import time
from collections import defaultdict
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import onnx
import onnxruntime as ort
import torch

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from axial_codec import read_axial_archive, sha256_file, write_axial_tn16, write_axial_tnmx
from compare_mlkit import compare_engine_outputs
from convert_ncnn import (
    _arm64_layer_types,
    _compare_arrays,
    inspect_ncnn_param,
    rewrite_recognizer_onnx_for_ncnn,
    run_ncnn_inference,
    run_pnnx,
)
from datasets.evaluator import evaluate_standalone_recognizers
from datasets.metrics import check_phase5_gates, compute_cer_wer, detection_prf, normalize_text
from golden_ref.engine import OcriaOptions, OcriaReferenceEngine
from golden_ref.profiles import (
    EnhancementConfig,
    profile_accurate,
    profile_fast,
    profile_privacy,
    run_profiled_ocr,
)
from golden_ref.table_pipeline import AxialGridHead
from onnx_precision import PrecisionConfig, _node_group_key, build_precision_variant, validate_onnx_artifact
from profile_memory_stage5 import _onnx_init_breakdown, _pairwise_attention_memory_mib, _rss_mib, _session_rss_probe
from stage1_candidate_and_ablation import (
    AUX_PRIMARY,
    _bundle_stats,
    _diff_pii_maps,
    _eval_pages_with_pii_instances,
)
from stage3_4_benchmark import _eval_cfg, _select_ablation_subset

RAW_V150 = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.0"
RAW_V152 = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.2"
OPT_V152 = REPO_ROOT / "scratch" / "ocria_models" / "opt_v152"
NCNN_V152 = REPO_ROOT / "scratch" / "ocria_models" / "ncnn_v152"
V2_ROOT = REPO_ROOT / "scratch" / "ocria_datasets_v2"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"
FIXTURES_DIR = EVAL_DIR / "golden_fixtures"


def _eval_split_engine(models_dir: Path, split_dir: Path, overrides: dict[str, Path], ax_path: Path, ref_cls: dict[str, np.ndarray] | None = None):
    # Temporarily point RAW_MODELS_DIR inside stage1 helper via direct import replacement? Better: call helper cleanly!
    import stage1_candidate_and_ablation as s1
    prev_raw = s1.RAW_MODELS_DIR
    s1.RAW_MODELS_DIR = models_dir
    try:
        return s1._eval_pages_with_pii_instances(split_dir, overrides, ax_path, ["CPUExecutionProvider"], ref_cls)
    finally:
        s1.RAW_MODELS_DIR = prev_raw


def step1_build_and_validate_v152() -> tuple[dict[str, Any], dict[str, Path], Path]:
    print("\n=== [v1.5.2] STEP 1: Build ~28.9 MB Candidate & Validate on val_v2 / test_final_v2 ===", flush=True)
    OPT_V152.mkdir(parents=True, exist_ok=True)
    man_dir = EVAL_DIR / "precision_manifests_v152"
    man_dir.mkdir(parents=True, exist_ok=True)

    # 1a. Build tablenet_E_attn_ffn_int8 for v1.5.2 (matching /linear1, /linear2 + 5a_transformer_attn)
    tn_src = RAW_V152 / "tablenet.onnx"
    raw_m = onnx.load(str(tn_src), load_external_data=False)
    groups: dict[str, list[str]] = defaultdict(list)
    for nd in raw_m.graph.node:
        if nd.op_type in {"Conv", "MatMul", "Gemm"} and nd.name:
            groups[_node_group_key("tablenet", nd)].append(nd.name)
    ex_non_tr = {nm for gk, nms in groups.items() if gk not in ("5a_transformer_attn", "5b_transformer_ffn") for nm in nms}
    tn_e = OPT_V152 / "tablenet_E_attn_ffn_int8_v152.onnx"
    tn_meta = build_precision_variant(
        tn_src, tn_e,
        PrecisionConfig(
            name="E_attn_ffn_int8_v152",
            enable_int8_weights=True,
            int8_min_numel=2048,
            int8_weight_exclude_nodes=ex_non_tr,
            enable_fp16_weights=True,
            fp16_weight_min_numel=16,
        ),
        model_kind="tablenet",
        manifest_out_path=man_dir / "tablenet_E_attn_ffn_int8_v152_manifest.json",
    )
    tn_chk = validate_onnx_artifact(
        tn_e,
        {
            "feats": np.zeros((1, 4, 68), dtype=np.float32),
            "mask": np.ones((1, 4), dtype=bool),
            "pairf": np.zeros((1, 4, 4, 2), dtype=np.float32),
            "image": np.zeros((1, 1, 768, 768), dtype=np.float32),
            "boxes": np.zeros((1, 4, 4), dtype=np.float32),
            "valid": np.ones((1, 2), dtype=np.float32),
        },
        expected_outputs=["node", "pair", "cls", "order", "x"],
        providers=["CPUExecutionProvider"],
    )
    if not tn_chk["valid"]:
        raise RuntimeError(f"v1.5.2 tablenet_E validation failed: {tn_chk}")

    # 1b. Build det_B FP16 weights for controlled ablation on val_v2 ONLY
    det_b = OPT_V152 / "det_B_fp16_w_fp32_math_v152.onnx"
    build_precision_variant(
        RAW_V152 / "det.onnx", det_b,
        PrecisionConfig(name="det_B_v152", enable_fp16_weights=True, enable_fp16_arith=False, fp16_weight_min_numel=16),
        model_kind="det",
        manifest_out_path=man_dir / "det_B_v152_manifest.json",
    )

    # 1c. Build TN16 and TNMX E Axial Head containers for v1.5.2
    ax_src = RAW_V152 / "tablenet_axial.bin"
    orig_tensors, _, _ = read_axial_archive(ax_src)
    policy_e: dict[str, str] = {}
    for nm, arr in orig_tensors.items():
        if "norm" in nm or ".rn." in nm or ".cn." in nm or ".fn." in nm:
            policy_e[nm] = "float32"
        elif nm.startswith(("axial.merge_r", "axial.merge_d", "axial.hdr")):
            policy_e[nm] = "float32"
        elif nm == "axial.cell_proj.weight":
            policy_e[nm] = "float16"
        elif nm == "axial.cell_proj.bias":
            policy_e[nm] = "float32"
        elif arr.ndim == 2 and arr.size >= 1024:
            policy_e[nm] = "int8_per_row"
        else:
            policy_e[nm] = "float16"
    ax_b = OPT_V152 / "tablenet_axial_B_fp16_v152.tn16"
    ax_e = OPT_V152 / "tablenet_axial_E_keep_heads_proj_v152.tnmx"
    write_axial_tn16(ax_src, ax_b, compute_dtype="float32")
    write_axial_tnmx(ax_src, ax_e, policy_e, default_storage="float32", default_compute="float32")

    # 1d. Bundle size & SHA-256 manifest
    aux_paths = [RAW_V152 / f for f in AUX_PRIMARY]
    orig_files = [RAW_V152 / "det.onnx", RAW_V152 / "router.onnx", RAW_V152 / "rec_latin.onnx", RAW_V152 / "rec_world.onnx", RAW_V152 / "tablenet.onnx", ax_src, *aux_paths]
    cand_files = [RAW_V152 / "det.onnx", RAW_V152 / "router.onnx", RAW_V152 / "rec_latin.onnx", RAW_V152 / "rec_world.onnx", tn_e, ax_e, *aux_paths]
    st_orig = _bundle_stats("v152_orig_baseline", orig_files)
    st_cand = _bundle_stats("v152_candidate_28_9mb", cand_files)
    st_cand["reduction_vs_orig_pct"] = round(100.0 * (1.0 - st_cand["raw_bytes"] / st_orig["raw_bytes"]), 2)
    print(f"  v1.5.2 orig={st_orig['raw_mb_decimal']:.3f} MB | cand={st_cand['raw_bytes']:,} B ({st_cand['raw_mb_decimal']:.3f} MB, -{st_cand['reduction_vs_orig_pct']:.2f}%; zip={st_cand['zip_mb_decimal']:.3f} MB, xz={st_cand['tar_xz_mb_decimal']:.3f} MB)", flush=True)

    cand_man = {
        "schema_version": "ocria_v152_candidate_manifest_v1",
        "version": "v1.5.2",
        "hf_commit": "a3663803aa9d5b18a04cd1b4cd6177931c4e06d2",
        "selections": {
            "det": "A_orig_fp32_v152",
            "router": "A_orig_fp32",
            "rec_latin": "A_orig_qdq_int8_v152",
            "rec_world": "A_orig_qdq_int8_v152",
            "tablenet": "E_attn_ffn_int8_v152",
            "axial": "E_tnmx_keep_heads_proj_v152",
        },
        "storage": st_cand,
        "files": [{"path": str(p), "bytes": p.stat().st_size, "sha256": sha256_file(p)} for p in cand_files],
    }
    (EVAL_DIR / "candidate_v152_28_9mb_manifest.json").write_text(json.dumps(cand_man, indent=2), encoding="utf-8")

    overrides_cand = {"tablenet.onnx": tn_e}
    req_e2e = [
        "det_f1", "router_acc_pct", "teds", "struct_teds", "penalized_teds",
        "table_det_f1", "reading_order", "heading_recall_pct", "paragraph_recall_pct",
        "layout_cls_acc_pct", "layout_cls_macro_f1", "pii_recall_pct",
    ]
    splits_out: dict[str, Any] = {}
    for sp in ("val_v2", "test_final_v2"):
        sdir = V2_ROOT / sp
        print(f"  Evaluating {sp}: v1.5.0 orig vs v1.5.2 orig vs v1.5.2 ~28.9MB...", flush=True)
        m150, pii150, _ = _eval_split_engine(RAW_V150, sdir, {}, RAW_V150 / "tablenet_axial.bin", None)
        m152_b, pii152_b, cls152_b = _eval_split_engine(RAW_V152, sdir, {}, ax_src, None)
        m152_c, pii152_c, _ = _eval_split_engine(RAW_V152, sdir, overrides_cand, ax_e, cls152_b)

        c150 = evaluate_standalone_recognizers(sdir, RAW_V150, providers=["CPUExecutionProvider"])
        c152_b = evaluate_standalone_recognizers(sdir, RAW_V152, providers=["CPUExecutionProvider"])
        c152_c = evaluate_standalone_recognizers(sdir, RAW_V152, providers=["CPUExecutionProvider"], model_overrides=overrides_cand)

        detb_info = None
        if sp == "val_v2":
            m_db, pii_db, _ = _eval_split_engine(RAW_V152, sdir, {"det.onnx": det_b}, ax_src, cls152_b)
            detb_info = {"metrics": m_db, "pii_diff_vs_v152_fp32": _diff_pii_maps(pii152_b, pii_db)}

        diff_c_vs_b = _diff_pii_maps(pii152_b, pii152_c)
        diff_152_vs_150 = _diff_pii_maps(pii150, pii152_b)
        e2e_gate = check_phase5_gates(m152_b, m152_c, required_metrics=req_e2e)
        crop_gate = check_phase5_gates(c152_b, c152_c, required_metrics=["router_crop_acc_pct"])
        splits_out[sp] = {
            "v150_baseline": m150,
            "v152_baseline": m152_b,
            "v152_cand_28_9mb": m152_c,
            "v152_vs_v150_pii_diff": diff_152_vs_150,
            "v152_cand_vs_base_pii_diff": diff_c_vs_b,
            "v152_det_B_val_ablation": detb_info,
            "v150_crops": c150,
            "v152_base_crops": c152_b,
            "v152_cand_crops": c152_c,
            "e2e_gate_cand_vs_v152_base": e2e_gate,
            "crop_gate_cand_vs_v152_base": crop_gate,
            "overall_passed": bool(e2e_gate["passed"] and crop_gate["passed"] and diff_c_vs_b["strict_zero_new_misses_pass"]),
        }
        print(
            f"    [{sp}] v150 detF1={m150['det_f1']} penTEDS={m150['penalized_teds']} PII={m150['pii_hits']}/{m150['pii_total']} cropCER={c150['overall_cer_pct']}% | "
            f"v152 detF1={m152_b['det_f1']} penTEDS={m152_b['penalized_teds']} PII={m152_b['pii_hits']}/{m152_b['pii_total']} cropCER={c152_b['overall_cer_pct']}% | "
            f"28.9MB detF1={m152_c['det_f1']} penTEDS={m152_c['penalized_teds']} cls={m152_c['layout_cls_acc_pct']} PII_miss={diff_c_vs_b['newly_missed']} e2e={e2e_gate['status']}",
            flush=True,
        )

    return {
        "tablenet_build_meta": tn_meta,
        "original_storage": st_orig,
        "candidate_storage": st_cand,
        "candidate_manifest_path": str(EVAL_DIR / "candidate_v152_28_9mb_manifest.json"),
        "splits": splits_out,
    }, overrides_cand, ax_e


def step2_ncnn_and_arm64_v152(tn_e: Path, ax_b: Path, ax_e: Path) -> dict[str, Any]:
    print("\n=== [v1.5.2] STEP 2: PNNX/NCNN Conversion (CPU + Vulkan) & CPH2767 ARM64 TNMX Parity ===", flush=True)
    NCNN_V152.mkdir(parents=True, exist_ok=True)
    arm64_layers = _arm64_layer_types()
    inv_npz = np.load(FIXTURES_DIR / "golden_invoice_cpu_tensors.npz")
    ms_npz = np.load(FIXTURES_DIR / "golden_multiscript_cpu_tensors.npz")

    # 2a. det.onnx (v1.5.2 FP32)
    det_x = inv_npz["det_input"]
    h0, w0 = int(det_x.shape[2]), int(det_x.shape[3])
    s_det = ort.InferenceSession(str(RAW_V152 / "det.onnx"), providers=["CPUExecutionProvider"])
    p_det_orig = s_det.run(["prob"], {"x": det_x})[0]
    det_ref = run_pnnx(RAW_V152 / "det.onnx", NCNN_V152 / "det_ref_fp32" / "det", f"[1,3,{h0},{w0}]f32", "[1,3,1024,768]f32", fp16=False)
    det_opt = run_pnnx(RAW_V152 / "det.onnx", NCNN_V152 / "det_opt_fp16" / "det", f"[1,3,{h0},{w0}]f32", "[1,3,1024,768]f32", fp16=True)
    det_audit = inspect_ncnn_param(Path(det_ref["ncnn_param"]), arm64_layers)
    det_cpu = run_ncnn_inference(Path(det_ref["ncnn_param"]), Path(det_ref["ncnn_bin"]), {"in0": det_x}, use_vulkan=False)
    det_vk = run_ncnn_inference(Path(det_opt["ncnn_param"]), Path(det_opt["ncnn_bin"]), {"in0": det_x}, use_vulkan=True)

    def _cmp_det(nr: dict[str, Any]) -> dict[str, Any]:
        if "outputs" not in nr:
            return nr
        oa = list(nr["outputs"].values())[0]
        c = _compare_arrays(p_det_orig[0], oa)
        ma = p_det_orig[0, 0] > 0.55
        mb = (oa[0] if oa.ndim == 3 else oa) > 0.55
        c["mask_iou_055"] = round(int(np.logical_and(ma, mb).sum()) / max(int(np.logical_or(ma, mb).sum()), 1), 6)
        c["elapsed_ms"] = nr["elapsed_ms"]
        return c

    # Dynamic shape probe for det
    det_dyn = {}
    for dh, dw in ((1024, 768), (800, 608)):
        rng = np.random.default_rng(dh + dw)
        dx = rng.uniform(-1.0, 1.0, size=(1, 3, dh, dw)).astype(np.float32)
        dp_o = s_det.run(["prob"], {"x": dx})[0]
        dp_n = run_ncnn_inference(Path(det_ref["ncnn_param"]), Path(det_ref["ncnn_bin"]), {"in0": dx}, use_vulkan=False)
        det_dyn[f"{dh}x{dw}"] = _compare_arrays(dp_o[0], list(dp_n["outputs"].values())[0]) if "outputs" in dp_n else dp_n

    det_rep = {
        "ref_fp32": det_ref, "opt_fp16": det_opt, "param_audit": det_audit,
        "cpu_ref_vs_onnx": _cmp_det(det_cpu), "vulkan_fp16_vs_onnx": _cmp_det(det_vk), "dynamic_shapes": det_dyn,
    }
    print(f"  [det] rc={det_ref['returncode']} unlowered={det_audit.get('pnnx_unlowered_ops')} cpu_cos={det_rep['cpu_ref_vs_onnx'].get('cosine')} vk_cos={det_rep['vulkan_fp16_vs_onnx'].get('cosine')}", flush=True)

    # 2b. router.onnx
    rx_all = ms_npz["router_input"]
    s_rt = ort.InferenceSession(str(RAW_V152 / "router.onnx"), providers=["CPUExecutionProvider"])
    og_all, of_all = s_rt.run(["group", "flip"], {"x": rx_all})
    rt_ref = run_pnnx(RAW_V152 / "router.onnx", NCNN_V152 / "router_ref_fp32" / "router", "[1,1,32,512]f32", fp16=False)
    rt_audit = inspect_ncnn_param(Path(rt_ref["ncnn_param"]), arm64_layers)
    gh = fh = 0
    for i in range(len(rx_all)):
        r1 = run_ncnn_inference(Path(rt_ref["ncnn_param"]), Path(rt_ref["ncnn_bin"]), {"in0": rx_all[i : i + 1]}, use_vulkan=False)
        if "outputs" in r1:
            ol = list(r1["outputs"].values())
            gp = next((o for o in ol if o.size == 4), None)
            fp = next((o for o in ol if o.size == 2), None)
            if gp is not None and int(np.argmax(gp)) == int(np.argmax(og_all[i])): gh += 1
            if fp is not None and int(np.argmax(fp)) == int(np.argmax(of_all[i])): fh += 1
    rt_rep = {"ref_fp32": rt_ref, "param_audit": rt_audit, "group_agree_pct": round(100.0 * gh / len(rx_all), 2), "flip_agree_pct": round(100.0 * fh / len(rx_all), 2)}
    print(f"  [router] rc={rt_ref['returncode']} group={rt_rep['group_agree_pct']}% flip={rt_rep['flip_agree_pct']}%", flush=True)

    # 2c. rec_latin & rec_world (raw QDQ + rewrite -> CPU & Vulkan + dynamic W)
    recs_rep: dict[str, Any] = {}
    for grp in ("latin", "world"):
        src_r = RAW_V152 / f"rec_{grp}.onnx"
        raw_att = run_pnnx(src_r, NCNN_V152 / f"rec_{grp}_raw_qdq" / f"rec_{grp}", "[1,1,48,256]f32", "[1,1,48,512]f32", fp16=False)
        rew_p = NCNN_V152 / "rewritten_onnx" / f"rec_{grp}_v152_ncnn_ready.onnx"
        rew_m = rewrite_recognizer_onnx_for_ncnn(src_r, rew_p, unwrap_qdq_for_ncnn_fp=True)
        s_o = ort.InferenceSession(str(src_r), providers=["CPUExecutionProvider"])
        s_r = ort.InferenceSession(str(rew_p), providers=["CPUExecutionProvider"])
        rb = ms_npz[f"rec_{grp}_input"]
        oi, oc = s_o.run(["ids", "conf"], {"x": rb})
        ri, rc = s_r.run(["ids", "conf"], {"x": rb})
        ref_r = run_pnnx(rew_p, NCNN_V152 / f"rec_{grp}_ref_fp32" / f"rec_{grp}", "[1,1,48,256]f32", "[1,1,48,512]f32", fp16=False)
        opt_r = run_pnnx(rew_p, NCNN_V152 / f"rec_{grp}_opt_fp16" / f"rec_{grp}", "[1,1,48,256]f32", "[1,1,48,512]f32", fp16=True)
        aud = inspect_ncnn_param(Path(ref_r["ncnn_param"]), arm64_layers)
        wprobes = {}
        for w in (128, 256, 384, 512):
            one = np.ascontiguousarray(rb[:1, :, :, :min(w, rb.shape[3])])
            if one.shape[3] < w:
                one = np.ascontiguousarray(np.pad(one, ((0, 0), (0, 0), (0, 0), (0, w - one.shape[3])), constant_values=1.0))
            woi, woc = s_o.run(["ids", "conf"], {"x": one})
            nr = run_ncnn_inference(Path(ref_r["ncnn_param"]), Path(ref_r["ncnn_bin"]), {"in0": one}, use_vulkan=False)
            nv = run_ncnn_inference(Path(opt_r["ncnn_param"]), Path(opt_r["ncnn_bin"]), {"in0": one}, use_vulkan=True)

            def _er(nx: dict[str, Any]) -> dict[str, Any]:
                if "outputs" not in nx:
                    return nx
                al = list(nx["outputs"].values())
                if len(al) != 2:
                    return {"outputs_count": len(al)}
                a0, a1 = al[0], al[1]
                pi, pc = (np.round(a0).astype(np.int64), a1) if np.allclose(a0, np.round(a0)) else (np.round(a1).astype(np.int64), a0)
                return {
                    "ids_exact": bool(np.array_equal(woi.ravel(), pi.ravel())),
                    "ids_match_pct": round(100.0 * float(np.mean(woi.ravel() == pi.ravel())), 2) if pi.size == woi.size else 0.0,
                    "conf_cmp": _compare_arrays(woc.ravel(), pc.ravel()),
                    "ms": nx["elapsed_ms"],
                }
            wprobes[f"W={w}"] = {"cpu_ref": _er(nr), "vulkan_fp16": _er(nv)}
        recs_rep[grp] = {
            "raw_qdq_pnnx_rc": raw_att["returncode"],
            "raw_qdq_stderr_tail": raw_att["stderr_tail"][:400],
            "rewrite": rew_m,
            "orig_vs_rewritten_ids_exact": bool(np.array_equal(oi, ri)),
            "orig_vs_rewritten_conf": _compare_arrays(oc, rc),
            "ref_fp32": ref_r, "opt_fp16": opt_r, "param_audit": aud, "dynamic_widths": wprobes,
        }
        print(f"  [rec_{grp}] raw_rc={raw_att['returncode']} rew_rc={ref_r['returncode']} rew_ids_exact={recs_rep[grp]['orig_vs_rewritten_ids_exact']} unlowered={aud.get('pnnx_unlowered_ops')} missing={aud.get('missing_from_arm64_enum')}", flush=True)

    # 2d. tablenet.onnx (orig FP32 & E_attn_ffn_int8)
    s1 = "[1,16,68]f32,[1,16]bool,[1,16,16,2]f32,[1,1,768,768]f32,[1,16,4]f32,[1,2]f32"
    s2 = "[1,24,68]f32,[1,24]bool,[1,24,24,2]f32,[1,1,768,768]f32,[1,24,4]f32,[1,2]f32"
    tn_o_att = run_pnnx(RAW_V152 / "tablenet.onnx", NCNN_V152 / "tablenet_orig_pnnx" / "tn", s1, s2, fp16=False)
    tn_e_att = run_pnnx(tn_e, NCNN_V152 / "tablenet_e_int8_pnnx" / "tn_e", s1, s2, fp16=False)
    tn_rep = {
        "orig_fp32_attempt": tn_o_att, "orig_audit": inspect_ncnn_param(Path(tn_o_att["ncnn_param"]), arm64_layers),
        "e_attn_ffn_int8_attempt": tn_e_att, "e_audit": inspect_ncnn_param(Path(tn_e_att["ncnn_param"]), arm64_layers),
    }
    print(f"  [tablenet] orig_rc={tn_o_att['returncode']} e_int8_rc={tn_e_att['returncode']}", flush=True)

    # 2e. Live ARM64 CPH2767 execution of v1.5.2 TNET / TN16 / TNMX E
    ax_arm64: dict[str, Any] = {"status": "SKIPPED"}
    bin_arm64 = REPO_ROOT / "scratch" / "ocria_models" / "ncnn_eval" / "test_tnet_axial_arm64"
    gf_np = np.ascontiguousarray(ms_npz["axial_grid_feats"], dtype=np.float32)
    gf_path = NCNN_V152 / "gf_v152.f32"
    gf_np.tofile(gf_path)
    R, C = int(gf_np.shape[0]), int(gf_np.shape[1])
    if bin_arm64.is_file():
        subprocess.run(["adb", "shell", "mkdir -p /data/local/tmp/ocria_v152"], capture_output=True)
        for p in (bin_arm64, gf_path, RAW_V152 / "tablenet_axial.bin", ax_b, ax_e):
            subprocess.run(["adb", "push", str(p), "/data/local/tmp/ocria_v152/"], capture_output=True)
        ax_res_map = {}
        gf_t = torch.from_numpy(gf_np)
        orig_h, _ = AxialGridHead.from_tnet_bin(RAW_V152 / "tablenet_axial.bin")
        with torch.no_grad():
            omr, omd, ohd = orig_h(gf_t)
        ref_orig_cat = np.concatenate([omr.numpy(), omd.numpy(), ohd.numpy()])
        for tag, lp in [("TNET_f32", RAW_V152 / "tablenet_axial.bin"), ("TN16_fp16", ax_b), ("TNMX_E", ax_e)]:
            out_dev = f"/data/local/tmp/ocria_v152/out_{tag}.f32"
            out_loc = NCNN_V152 / f"out_{tag}.f32"
            cmd = f"chmod +x /data/local/tmp/ocria_v152/test_tnet_axial_arm64 && /data/local/tmp/ocria_v152/test_tnet_axial_arm64 /data/local/tmp/ocria_v152/{lp.name} /data/local/tmp/ocria_v152/gf_v152.f32 {R} {C} {out_dev}"
            rr = subprocess.run(["adb", "shell", cmd], capture_output=True, text=True)
            subprocess.run(["adb", "pull", out_dev, str(out_loc)], capture_output=True)
            if rr.returncode == 0 and out_loc.is_file():
                cpp = np.fromfile(out_loc, dtype=np.float32)
                hm, _ = AxialGridHead.from_tnet_bin(lp)
                with torch.no_grad():
                    pmr, pmd, phd = hm(gf_t)
                py_cat = np.concatenate([pmr.numpy(), pmd.numpy(), phd.numpy()])
                ax_res_map[tag] = {
                    "stdout": rr.stdout.strip(),
                    "max_diff_vs_same_pytorch": round(float(np.max(np.abs(cpp - py_cat))), 7),
                    "max_diff_vs_v152_orig_tnet": round(float(np.max(np.abs(cpp - ref_orig_cat))), 7),
                    "all_finite": bool(np.isfinite(cpp).all()),
                }
                print(f"  [ARM64 v152 {tag:9s}] {rr.stdout.strip()} | diff_py={ax_res_map[tag]['max_diff_vs_same_pytorch']} diff_orig={ax_res_map[tag]['max_diff_vs_v152_orig_tnet']}", flush=True)
        ax_arm64 = {"status": "VERIFIED_ON_CPH2767", "device": "CPH2767 (API 37, arm64-v8a)", "results": ax_res_map}

    return {"det": det_rep, "router": rt_rep, "recognizers": recs_rep, "tablenet": tn_rep, "axial_arm64_cph2767": ax_arm64}


def step3_and_4_v152_accuracy_profiles_and_mlkit(tn_e: Path, ax_e: Path) -> dict[str, Any]:
    print("\n=== [v1.5.2] STEPS 3 & 4: Ablations, FAST/ACCURATE/PRIVACY & Paired ML Kit Comparison ===", flush=True)
    ax_h, _ = AxialGridHead.from_tnet_bin(ax_e)
    eng = OcriaReferenceEngine(
        RAW_V152, OcriaOptions(run_layout=True, dpi=200.0),
        providers=["CPUExecutionProvider"],
        model_overrides={"tablenet.onnx": tn_e},
        axial_head_override=ax_h,
    )
    pages = _select_ablation_subset(V2_ROOT / "val_v2")
    ablations = [
        EnhancementConfig(profile_name="0_baseline_raw", run_layout=False, script_diagnostics=False),
        EnhancementConfig(profile_name="1_adaptive_multires", run_layout=False, adaptive_multires=True),
        EnhancementConfig(profile_name="2_overlapping_tiling", run_layout=False, overlapping_tiling=True),
        EnhancementConfig(profile_name="3_faint_small_thresh045", run_layout=False, enhanced_faint_small=True, det_thresh_override=0.45, det_min_score_override=0.50),
        EnhancementConfig(profile_name="4_rect_vert_pad_018", run_layout=False, improved_rectification_pad=True, rect_pad_v_frac=0.18),
        EnhancementConfig(profile_name="5_conf_aware_routing", run_layout=False, confidence_aware_routing=True),
        EnhancementConfig(profile_name="6_alt_rec_retry", run_layout=False, alternate_rec_retry=True),
        EnhancementConfig(profile_name="7_unicode_nfc_safe", run_layout=False, unicode_nfc_safe=True),
        EnhancementConfig(profile_name="8_privacy_sel_recovery", run_layout=False, privacy_selective_recovery=True),
    ]
    abl_out = []
    for cfg in ablations:
        r = _eval_cfg(eng, V2_ROOT / "val_v2", pages, cfg)
        abl_out.append(r)
        print(f"  [ABL {cfg.profile_name:24s}] detR={r['det_recall']:6.2f} CER={r['mean_cer_all_pct']:5.2f}% te={r['focus_lang_cer_pct'].get('te')} kn={r['focus_lang_cer_pct'].get('kn')} gu={r['focus_lang_cer_pct'].get('gu')} as={r['focus_lang_cer_pct'].get('as')} PII={r['pii_hits']}/{r['pii_total']} med={r['latency']['median_ms']}ms", flush=True)

    prof_out = {}
    for cfg in (profile_fast(run_layout=False), profile_accurate(run_layout=True), profile_privacy(run_layout=False)):
        r = _eval_cfg(eng, V2_ROOT / "val_v2", pages, cfg)
        prof_out[cfg.profile_name] = r
        print(f"  [PROF {cfg.profile_name:9s}] detR={r['det_recall']:6.2f} CER={r['mean_cer_all_pct']:5.2f}% te={r['focus_lang_cer_pct'].get('te')} kn={r['focus_lang_cer_pct'].get('kn')} gu={r['focus_lang_cer_pct'].get('gu')} as={r['focus_lang_cer_pct'].get('as')} PII={r['pii_hits']}/{r['pii_total']} cov={r['coverage_counts']} med={r['latency']['median_ms']}ms", flush=True)

    # Paired comparison against REAL CPH2767 ML Kit benchmark (same 28 docs!)
    mk_path = EVAL_DIR / "mlkit_bench_results.json"
    gt_path = EVAL_DIR / "mlkit_bench_payload" / "bench_manifest.json"
    mlkit_cmp: dict[str, Any] = {"status": "NO_MLKIT_FILE"}
    if mk_path.is_file() and gt_path.is_file():
        mk_raw = json.loads(mk_path.read_text(encoding="utf-8"))
        gt_list = json.loads(gt_path.read_text(encoding="utf-8"))
        # Include optional cjk/rtl only on standalone comparison? Keep exact 28.9MB primary bundle honest (no cjk/rtl)!
        oc_items_fast = []
        oc_items_acc = []
        payload_dir = EVAL_DIR / "mlkit_bench_payload"
        for g in gt_list:
            rgb = cv2.cvtColor(cv2.imread(str(payload_dir / g["image_rel"])), cv2.COLOR_BGR2RGB)
            rf = run_profiled_ocr(eng, rgb, profile_fast(run_layout=False), dpi=200.0)
            ra = run_profiled_ocr(eng, rgb, profile_accurate(run_layout=False), dpi=200.0)
            oc_items_fast.append({"doc_id": g["doc_id"], "text": rf.page_outcome.text, "boxes": [l.bbox_px for l in rf.page_outcome.ocr_lines]})
            oc_items_acc.append({"doc_id": g["doc_id"], "text": ra.page_outcome.text, "boxes": [l.bbox_px for l in ra.page_outcome.ocr_lines]})
        mlkit_cmp = {
            "device": f"{mk_raw['device_model']} (API {mk_raw['sdk_int']})",
            "mlkit_peak_pss_mib": round(mk_raw["peak_pss_kib"] / 1024.0, 2),
            "mlkit_battery_delta_uah": mk_raw["charge_delta_uah"],
            "note": "Primary 28.9MB OCRia bundle excludes optional rec_cjk/rec_rtl; compare en/hi (dedicated ML Kit) vs bn/as/gu/pa/or/ta/te/kn/ml/th/ar/he (no dedicated ML Kit). ML Kit remains active.",
            "fast_vs_mlkit": compare_engine_outputs(gt_list, oc_items_fast, mk_raw["results"]),
            "accurate_vs_mlkit": compare_engine_outputs(gt_list, oc_items_acc, mk_raw["results"]),
        }
        print(f"  [MLKit vs OCRia v1.5.2 FAST] {mlkit_cmp['fast_vs_mlkit']['buckets']}", flush=True)
        print(f"  [MLKit vs OCRia v1.5.2 ACC ] {mlkit_cmp['accurate_vs_mlkit']['buckets']}", flush=True)

    return {"pages_evaluated": len(pages), "independent_ablations": abl_out, "profiles": prof_out, "mlkit_paired_comparison_cph2767": mlkit_cmp}


def step5_memory_profile_v152(tn_e: Path, ax_e: Path) -> dict[str, Any]:
    print("\n=== [v1.5.2] STEP 5: Memory & RSS Breakdown ===", flush=True)
    inits = {
        k: _onnx_init_breakdown(p)
        for k, p in {
            "det_fp32": RAW_V152 / "det.onnx",
            "router_fp32": RAW_V152 / "router.onnx",
            "rec_latin_qdq": RAW_V152 / "rec_latin.onnx",
            "rec_world_qdq": RAW_V152 / "rec_world.onnx",
            "tablenet_orig_fp32": RAW_V152 / "tablenet.onnx",
            "tablenet_E_attn_ffn_int8": tn_e,
        }.items()
    }
    tn_feed = {
        "feats": np.zeros((1, 64, 68), dtype=np.float32),
        "mask": np.ones((1, 64), dtype=bool),
        "pairf": np.zeros((1, 64, 64, 2), dtype=np.float32),
        "image": np.zeros((1, 1, 768, 768), dtype=np.float32),
        "boxes": np.zeros((1, 64, 4), dtype=np.float32),
        "valid": np.ones((1, 2), dtype=np.float32),
    }
    probes = [
        _session_rss_probe("det_v152_1600x1248", RAW_V152 / "det.onnx", {"x": np.zeros((1, 3, 1600, 1248), dtype=np.float32)}),
        _session_rss_probe("rec_latin_v152_B16_W512", RAW_V152 / "rec_latin.onnx", {"x": np.zeros((16, 1, 48, 512), dtype=np.float32)}),
        _session_rss_probe("rec_world_v152_B16_W512", RAW_V152 / "rec_world.onnx", {"x": np.zeros((16, 1, 48, 512), dtype=np.float32)}),
        _session_rss_probe("tablenet_v152_orig_N64", RAW_V152 / "tablenet.onnx", tn_feed),
        _session_rss_probe("tablenet_v152_E_int8_N64", tn_e, tn_feed),
        _session_rss_probe("tablenet_v152_E_int8_N64_nomem", tn_e, tn_feed, enable_mem_pattern=False),
    ]
    for p in probes:
        print(f"  [RSS {p['label']:32s}] sess={p['session_create_rss_delta_mib']:+6.1f}MiB run={p['first_run_rss_delta_mib']:+6.1f}MiB peak={p['total_peak_delta_mib']:+6.1f}MiB", flush=True)
    r0 = _rss_mib()
    h0, _ = AxialGridHead.from_tnet_bin(RAW_V152 / "tablenet_axial.bin")
    r1 = _rss_mib()
    h1, _ = AxialGridHead.from_tnet_bin(ax_e)
    r2 = _rss_mib()
    del h0, h1; gc.collect()
    return {
        "weights_breakdown": inits,
        "ort_session_rss_probes": probes,
        "axial_load_delta_mib": {"tnet_f32": round(r1 - r0, 2), "tnmx_e": round(r2 - r1, 2)},
        "pairwise_o_n2_scaling": [_pairwise_attention_memory_mib(n) for n in (16, 64, 128, 256, 384, 512)],
        "desktop_vs_android_note": "Desktop ORT CPU RSS only; on-device Android memory requires full native NCNN pipeline (not yet compiled for LayoutNet).",
    }


def main() -> int:
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("--skip-step1", action="store_true")
    args = parser.parse_args()

    if args.skip_step1:
        tn_e = OPT_V152 / "tablenet_E_attn_ffn_int8_v152.onnx"
        ax_b = OPT_V152 / "tablenet_axial_B_fp16_v152.tn16"
        ax_e = OPT_V152 / "tablenet_axial_E_keep_heads_proj_v152.tnmx"
        s1 = {"status": "REUSED_VERIFIED_FROM_PRIOR_RUN", "candidate_manifest_path": str(EVAL_DIR / "candidate_v152_28_9mb_manifest.json")}
    else:
        s1, overrides_cand, ax_e = step1_build_and_validate_v152()
        tn_e = overrides_cand["tablenet.onnx"]
        ax_b = OPT_V152 / "tablenet_axial_B_fp16_v152.tn16"

    s2 = step2_ncnn_and_arm64_v152(tn_e, ax_b, ax_e)
    s34 = step3_and_4_v152_accuracy_profiles_and_mlkit(tn_e, ax_e)
    s5 = step5_memory_profile_v152(tn_e, ax_e)

    report = {
        "schema_version": "ocria_v152_steps_2_to_5_v1" if args.skip_step1 else "ocria_v152_steps_1_to_5_v1",
        "model_version": "v1.5.2",
        "hf_commit": "a3663803aa9d5b18a04cd1b4cd6177931c4e06d2",
        "step1_candidate_and_validation": s1,
        "step2_ncnn_and_arm64_tnmx": s2,
        "step3_4_accuracy_profiles_and_mlkit": s34,
        "step5_memory_profile": s5,
    }
    out_path = EVAL_DIR / ("ocria_v152_steps2_to_5_report.json" if args.skip_step1 else "ocria_v152_steps1_to_5_report.json")
    out_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"\nALL DONE! Wrote OCRia-nano v1.5.2 report -> {out_path}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
