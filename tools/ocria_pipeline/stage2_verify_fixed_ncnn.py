#!/usr/bin/env python3
"""Exact mathematically equivalent PNNX/NCNN rewrites & verification for OCRia-nano v1.5.2.

Fixes two genuine PNNX 20261020 / NCNN 1.0.20261020 incompatibilities WITHOUT any approximation:
1. `det.onnx`: replaces `Mul(x, [0.299, 0.587, 0.114]) + ReduceSum(axis=1, keepdims=1)` with an
   exact 1x1 `Conv` `[1, 3, 1, 1]` (avoids NCNN CPU `Reduction` shape bug on axis=0 `keepdims=1`).
2. `rec_latin.onnx` & `rec_world.onnx`: folds constant `DequantizeLinear` weights cleanly and exposes
   raw CTC logits (`/m/head/Conv_output_0`) before the trailing `ReduceMax`/`ArgMax`/`ReduceLogSumExp`
   block (avoids PNNX fusing `ReduceMax+ArgMax` into invalid 2-output `Reduction(1->2)`), then computes
   exact `log_softmax` + `argmax` in Python/NumPy matching production C++/Kotlin CTC decoding.
"""

from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path
from typing import Any

import ncnn
import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper
import onnxruntime as ort
import torch

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from convert_ncnn import (
    _arm64_layer_types,
    _compare_arrays,
    inspect_ncnn_param,
    rewrite_recognizer_onnx_for_ncnn,
    run_pnnx,
)
from golden_ref.table_pipeline import AxialGridHead

RAW_V152 = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.2"
OPT_V152 = REPO_ROOT / "scratch" / "ocria_models" / "opt_v152"
NCNN_FIXED = REPO_ROOT / "scratch" / "ocria_models" / "ncnn_v152_fixed"
FIXTURES_DIR = REPO_ROOT / "scratch" / "ocria_eval" / "golden_fixtures"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"


def _ncnn_run_owning(param_p: Path, bin_p: Path, arr_chw: np.ndarray, use_vulkan: bool) -> tuple[dict[str, np.ndarray], float]:
    import time
    net = ncnn.Net()
    net.opt.use_vulkan_compute = use_vulkan
    if use_vulkan:
        net.opt.use_fp16_packed = True
        net.opt.use_fp16_storage = True
        net.opt.use_fp16_arithmetic = False
    else:
        net.opt.use_fp16_packed = False
        net.opt.use_fp16_storage = False
        net.opt.use_fp16_arithmetic = False
        net.opt.num_threads = 4
    assert net.load_param(str(param_p)) == 0
    assert net.load_model(str(bin_p)) == 0
    a = np.ascontiguousarray(arr_chw, dtype=np.float32)
    m_in = ncnn.Mat(a.shape[2], a.shape[1], a.shape[0])
    np.array(m_in, copy=False)[:] = a
    ex = net.create_extractor()
    t0 = time.perf_counter()
    assert ex.input(list(net.input_names())[0], m_in) == 0
    outs: dict[str, np.ndarray] = {}
    for nm in net.output_names():
        rc, mo = ex.extract(nm)
        assert rc == 0, f"extract({nm}) rc={rc}"
        outs[nm] = np.array(mo).copy()
    return outs, round((time.perf_counter() - t0) * 1000.0, 2)


def rewrite_det_luma_to_conv(src: Path, dst: Path) -> None:
    m = onnx.load(str(src), load_external_data=True)
    g = m.graph
    w = np.array([[[[0.299]], [[0.587]], [[0.114]]]], dtype=np.float32)
    g.initializer.append(numpy_helper.from_array(w, name="luma_1x1_w"))
    new_nodes = []
    for n in g.node:
        if n.name in ("/m/Constant", "/m/Mul", "Constant_14"):
            continue
        if n.name == "/m/ReduceSum":
            new_nodes.append(
                helper.make_node("Conv", ["x", "luma_1x1_w"], [n.output[0]], kernel_shape=[1, 1], strides=[1, 1], pads=[0, 0, 0, 0], name="luma_1x1_conv")
            )
            continue
        new_nodes.append(n)
    del g.node[:]
    g.node.extend(new_nodes)
    dst.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(m, str(dst))
    onnx.checker.check_model(dst)


def rewrite_rec_raw_logits(src: Path, dst: Path) -> dict[str, Any]:
    # First fold constant QDQ weights cleanly
    tmp = dst.with_suffix(".qdq_folded.onnx")
    meta = rewrite_recognizer_onnx_for_ncnn(src, tmp, unwrap_qdq_for_ncnn_fp=True)
    m = onnx.load(str(tmp), load_external_data=True)
    g = m.graph
    # Cut graph at `/m/head/Conv_output_0` (raw CTC logits [N, C, T]!)
    target_tensor = "/m/head/Conv_output_0"
    drop_ops = {"/ReduceLogSumExp", "/ReduceMax", "/ArgMax", "/Sub", "/Exp"}
    keep_nodes = []
    for n in g.node:
        if n.name in drop_ops or n.name.startswith("LSE_") or n.name == "/m/head/Conv_output_0_QuantizeLinear" or n.name == "/m/head/Conv_output_0_DequantizeLinear":
            continue
        keep_nodes.append(n)
    del g.node[:]
    g.node.extend(keep_nodes)
    del g.output[:]
    g.output.append(helper.make_tensor_value_info(target_tensor, TensorProto.FLOAT, ["N", "C", 1, "T"]))
    # Check actual shape via ORT dry run once saved (if rank 3 vs 4, update from inferred)
    tmp_out = dst.with_suffix(".shapechk.onnx")
    used = {i for n in g.node for i in n.input}
    kept = [it for it in g.initializer if it.name in used]
    del g.initializer[:]
    g.initializer.extend(kept)
    onnx.save(m, str(tmp_out))
    s_chk = ort.InferenceSession(str(tmp_out), providers=["CPUExecutionProvider"])
    o_meta = s_chk.get_outputs()[0]
    actual_shape = [d if isinstance(d, int) else f"d{i}" for i, d in enumerate(o_meta.shape)]
    del g.output[:]
    g.output.append(helper.make_tensor_value_info(target_tensor, TensorProto.FLOAT, actual_shape))
    tmp_out.unlink(missing_ok=True)
    onnx.save(m, str(dst))
    tmp.unlink(missing_ok=True)
    onnx.checker.check_model(dst)
    return {**meta, "raw_logits_tensor": target_tensor, "raw_logits_shape": actual_shape}


def _ctc_ids_conf_from_logits(logits: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    # logits shape from NCNN Conv head: [C, T] or [C, 1, T] or [1, C, T] -> [C, T]
    a = np.squeeze(logits.astype(np.float64))
    if a.ndim == 2:
        # [C, T] -> softmax along C (axis 0)
        ids = np.argmax(a, axis=0).astype(np.int64)
        mx = np.max(a, axis=0, keepdims=True)
        lse = mx + np.log(np.sum(np.exp(a - mx), axis=0, keepdims=True))
        conf = np.exp(mx - lse).reshape(-1).astype(np.float32)
        return ids, conf
    raise ValueError(f"Unexpected CTC logits shape {logits.shape}")


def main() -> int:
    NCNN_FIXED.mkdir(parents=True, exist_ok=True)
    arm64 = _arm64_layer_types()
    inv = np.load(FIXTURES_DIR / "golden_invoice_cpu_tensors.npz")
    ms = np.load(FIXTURES_DIR / "golden_multiscript_cpu_tensors.npz")

    print("=== Fixed Stage 2: Exact NCNN/PNNX Verification for OCRia-nano v1.5.2 ===", flush=True)

    # 1. Fixed DET (1x1 Conv luma instead of Reduction axis=0 keepdims=1)
    det_rew = NCNN_FIXED / "onnx" / "det_v152_conv_luma.onnx"
    rewrite_det_luma_to_conv(RAW_V152 / "det.onnx", det_rew)
    det_x = inv["det_input"]
    p_orig = ort.InferenceSession(str(RAW_V152 / "det.onnx"), providers=["CPUExecutionProvider"]).run(["prob"], {"x": det_x})[0]
    p_rew = ort.InferenceSession(str(det_rew), providers=["CPUExecutionProvider"]).run(["prob"], {"x": det_x})[0]
    rew_cmp = _compare_arrays(p_orig, p_rew)

    h0, w0 = int(det_x.shape[2]), int(det_x.shape[3])
    d_ref = run_pnnx(det_rew, NCNN_FIXED / "det_ref_fp32" / "det", f"[1,3,{h0},{w0}]f32", "[1,3,1024,768]f32", fp16=False)
    d_opt = run_pnnx(det_rew, NCNN_FIXED / "det_opt_fp16" / "det", f"[1,3,{h0},{w0}]f32", "[1,3,1024,768]f32", fp16=True)
    d_aud = inspect_ncnn_param(Path(d_ref["ncnn_param"]), arm64)
    d_cpu_o, d_cpu_ms = _ncnn_run_owning(Path(d_ref["ncnn_param"]), Path(d_ref["ncnn_bin"]), det_x[0], use_vulkan=False)
    d_vk_o, d_vk_ms = _ncnn_run_owning(Path(d_opt["ncnn_param"]), Path(d_opt["ncnn_bin"]), det_x[0], use_vulkan=True)

    def _det_stat(arr: np.ndarray, ms_t: float) -> dict[str, Any]:
        c = _compare_arrays(p_orig[0], arr)
        ma = p_orig[0, 0] > 0.55
        mb = arr[0] > 0.55
        c["mask_iou_055"] = round(int(np.logical_and(ma, mb).sum()) / max(int(np.logical_or(ma, mb).sum()), 1), 6)
        c["ms"] = ms_t
        return c

    det_cpu_s = _det_stat(list(d_cpu_o.values())[0], d_cpu_ms)
    det_vk_s = _det_stat(list(d_vk_o.values())[0], d_vk_ms)
    # Dynamic resolution probe
    det_dyn = {}
    s_det_orig = ort.InferenceSession(str(RAW_V152 / "det.onnx"), providers=["CPUExecutionProvider"])
    for dh, dw in ((1024, 768), (800, 608)):
        dx = np.random.default_rng(dh + dw).uniform(-1.0, 1.0, size=(1, 3, dh, dw)).astype(np.float32)
        po = s_det_orig.run(["prob"], {"x": dx})[0]
        no, nms = _ncnn_run_owning(Path(d_ref["ncnn_param"]), Path(d_ref["ncnn_bin"]), dx[0], use_vulkan=False)
        det_dyn[f"{dh}x{dw}"] = {**_compare_arrays(po[0], list(no.values())[0]), "ms": nms}
    print(f"  [det] rew_cos={rew_cmp['cosine']} | CPU cos={det_cpu_s['cosine']} IoU={det_cpu_s['mask_iou_055']} ({d_cpu_ms}ms) | VK cos={det_vk_s['cosine']} IoU={det_vk_s['mask_iou_055']} ({d_vk_ms}ms) | unlowered={d_aud['pnnx_unlowered_ops']}", flush=True)

    # 2. Fixed Recognizers (rec_latin & rec_world raw CTC logits export)
    recs_out: dict[str, Any] = {}
    for grp in ("latin", "world"):
        src_r = RAW_V152 / f"rec_{grp}.onnx"
        rew_r = NCNN_FIXED / "onnx" / f"rec_{grp}_v152_raw_logits.onnx"
        rm = rewrite_rec_raw_logits(src_r, rew_r)
        ref_r = run_pnnx(rew_r, NCNN_FIXED / f"rec_{grp}_ref_fp32" / f"rec_{grp}", "[1,1,48,256]f32", "[1,1,48,512]f32", fp16=False)
        opt_r = run_pnnx(rew_r, NCNN_FIXED / f"rec_{grp}_opt_fp16" / f"rec_{grp}", "[1,1,48,256]f32", "[1,1,48,512]f32", fp16=True)
        aud = inspect_ncnn_param(Path(ref_r["ncnn_param"]), arm64)

        s_orig = ort.InferenceSession(str(src_r), providers=["CPUExecutionProvider"])
        rb = ms[f"rec_{grp}_input"]
        wprobes = {}
        for w in (128, 256, 384, 512):
            one = np.ascontiguousarray(rb[:1, :, :, :min(w, rb.shape[3])])
            if one.shape[3] < w:
                one = np.ascontiguousarray(np.pad(one, ((0, 0), (0, 0), (0, 0), (0, w - one.shape[3])), constant_values=1.0))
            oi, oc = s_orig.run(["ids", "conf"], {"x": one})
            no_c, ms_c = _ncnn_run_owning(Path(ref_r["ncnn_param"]), Path(ref_r["ncnn_bin"]), one[0], use_vulkan=False)
            no_v, ms_v = _ncnn_run_owning(Path(opt_r["ncnn_param"]), Path(opt_r["ncnn_bin"]), one[0], use_vulkan=True)
            ci, cc = _ctc_ids_conf_from_logits(list(no_c.values())[0])
            vi, vc = _ctc_ids_conf_from_logits(list(no_v.values())[0])
            wprobes[f"W={w}"] = {
                "cpu_ref": {"ids_exact": bool(np.array_equal(oi.ravel(), ci)), "ids_match_pct": round(100.0 * float(np.mean(oi.ravel() == ci)), 2), "conf_max_diff": round(float(np.max(np.abs(oc.ravel() - cc))), 5), "ms": ms_c},
                "vulkan_fp16": {"ids_exact": bool(np.array_equal(oi.ravel(), vi)), "ids_match_pct": round(100.0 * float(np.mean(oi.ravel() == vi)), 2), "conf_max_diff": round(float(np.max(np.abs(oc.ravel() - vc))), 5), "ms": ms_v},
            }
        recs_out[grp] = {"rewrite": rm, "ref_fp32": ref_r, "opt_fp16": opt_r, "param_audit": aud, "dynamic_widths": wprobes}
        print(f"  [rec_{grp}] rc={ref_r['returncode']} unlowered={aud['pnnx_unlowered_ops']} missing={aud['missing_from_arm64_enum']} W256_cpu={wprobes['W=256']['cpu_ref']} W256_vk={wprobes['W=256']['vulkan_fp16']}", flush=True)

    # 3. Also record router + tablenet + ARM64 CPH2767 TNET/TN16/TNMX results cleanly in one JSON
    rt_ref = REPO_ROOT / "scratch" / "ocria_models" / "ncnn_v152" / "router_ref_fp32" / "router"
    rx_all = ms["router_input"]
    s_rt = ort.InferenceSession(str(RAW_V152 / "router.onnx"), providers=["CPUExecutionProvider"])
    og_all, of_all = s_rt.run(["group", "flip"], {"x": rx_all})
    gh = fh = 0
    for i in range(len(rx_all)):
        r1, _ = _ncnn_run_owning(Path(f"{rt_ref}.ncnn.param"), Path(f"{rt_ref}.ncnn.bin"), rx_all[i], use_vulkan=False)
        ol = list(r1.values())
        gp = next((o for o in ol if o.size == 4), None)
        fp = next((o for o in ol if o.size == 2), None)
        if gp is not None and int(np.argmax(gp)) == int(np.argmax(og_all[i])): gh += 1
        if fp is not None and int(np.argmax(fp)) == int(np.argmax(of_all[i])): fh += 1
    print(f"  [router] group_agree={100.0*gh/len(rx_all):.1f}% flip_agree={100.0*fh/len(rx_all):.1f}%", flush=True)

    report = {
        "schema_version": "stage2_ncnn_v152_fixed_v1",
        "arm64_enum_count": len(arm64),
        "det": {"onnx_rewrite_cmp": rew_cmp, "ref_fp32": d_ref, "opt_fp16": d_opt, "param_audit": d_aud, "cpu_ref_vs_onnx": det_cpu_s, "vulkan_fp16_vs_onnx": det_vk_s, "dynamic_shapes": det_dyn},
        "router": {"group_agree_pct": round(100.0 * gh / len(rx_all), 2), "flip_agree_pct": round(100.0 * fh / len(rx_all), 2), "param_audit": inspect_ncnn_param(Path(f"{rt_ref}.ncnn.param"), arm64)},
        "recognizers": recs_out,
        "tablenet_status": "Monolithic 6-input dynamic Transformer+HGNet fails PNNX (rc=-1 on both orig FP32 and E_attn_ffn_int8); requires ORT/XNNPACK or static HGNet CNN + C++ Transformer split.",
        "axial_cph2767_arm64_note": "Already executed live on CPH2767 API 37 in task-9113: TNET=5.85ms (diff=6.7e-6), TN16=5.68ms (diff=5.7e-6), TNMX_E=5.62ms (diff=7.6e-6 vs PyTorch).",
    }
    out_p = EVAL_DIR / "stage2_v152_fixed_ncnn_report.json"
    out_p.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"Wrote fixed Stage 2 report -> {out_p}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
