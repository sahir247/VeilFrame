#!/usr/bin/env python3
"""Exact QDQ-as-Clip (+ optional Round) ONNX->PNNX->NCNN verification for rec_latin & rec_world v1.5.2.

Proves and fixes the root cause found in Stage 2:
`rec_*.onnx` contains ZERO `Relu` nodes because ORT quantization folded all ReLUs into
UINT8 `QuantizeLinear -> DequantizeLinear` (`zp=0 -> [0.0, 255*scale]`).
Replacing each activation Q->DQ pair with `Clip((qmin-zp)*s, (qmax-zp)*s)` restores exact ReLU/clamp
semantics for NCNN CPU & Vulkan conversion (removing raw `DequantizeLinear`/`QuantizeLinear` AND
cutting before the invalid fused `Reduction(1->2)` output).
"""

from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

import ncnn
import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper
import onnxruntime as ort

PIPELINE_DIR = Path(__file__).resolve().parent
REPO_ROOT = PIPELINE_DIR.parents[1]
if str(PIPELINE_DIR) not in sys.path:
    sys.path.insert(0, str(PIPELINE_DIR))

from convert_ncnn import _arm64_layer_types, inspect_ncnn_param, run_pnnx
from stage2_verify_fixed_ncnn import _ctc_ids_conf_from_logits, _ncnn_run_owning

RAW_V152 = REPO_ROOT / "scratch" / "ocria_models" / "raw_v1.5.2"
OUT_ROOT = REPO_ROOT / "scratch" / "ocria_models" / "ncnn_v152_fixed"
FIXTURES_DIR = REPO_ROOT / "scratch" / "ocria_eval" / "golden_fixtures"
EVAL_DIR = REPO_ROOT / "scratch" / "ocria_eval"


def rewrite_rec_qdq_clip(src: Path, dst: Path, num_classes: int, with_round: bool = False) -> dict[str, Any]:
    m = onnx.load(str(src), load_external_data=True)
    g = m.graph
    inits = {i.name: numpy_helper.to_array(i) for i in g.initializer}
    const_vals = dict(inits)
    for n in g.node:
        if n.op_type == "Constant" and len(n.output) == 1:
            for a in n.attribute:
                if a.name == "value" and a.HasField("t"):
                    const_vals[n.output[0]] = numpy_helper.to_array(a.t)

    # 1. Fold constant weight DequantizeLinear -> FP32 initializers
    nodes_1 = []
    w_folded = 0
    for n in g.node:
        if n.op_type == "DequantizeLinear" and n.input[0] in const_vals:
            qa = const_vals[n.input[0]].astype(np.float32)
            sa = const_vals[n.input[1]].astype(np.float32)
            za = const_vals[n.input[2]].astype(np.float32) if len(n.input) >= 3 and n.input[2] else np.zeros(1, np.float32)
            axis = 1
            for a in n.attribute:
                if a.name == "axis":
                    axis = int(a.i)
            if axis < 0:
                axis += qa.ndim
            if sa.ndim == 1 and qa.ndim > 1:
                bs = [1] * qa.ndim
                bs[axis] = sa.shape[0]
                sa = sa.reshape(bs)
                za = za.reshape(bs) if za.ndim == 1 else za
            g.initializer.append(numpy_helper.from_array(((qa - za) * sa).astype(np.float32), name=n.output[0]))
            w_folded += 1
            continue
        nodes_1.append(n)

    # 2. Replace activation Q->DQ with exact Clip (preserving folded ReLU zp=0!) (+ optional Round)
    q_map = {}
    nodes_2 = []
    clip_count = 0
    for n in nodes_1:
        if n.op_type == "QuantizeLinear":
            q_map[n.output[0]] = n
            continue
        if n.op_type == "DequantizeLinear" and n.input[0] in q_map:
            qn = q_map[n.input[0]]
            sa = float(const_vals[qn.input[1]].ravel()[0])
            za_arr = const_vals[qn.input[2]]
            za = float(za_arr.ravel()[0])
            qmin, qmax = (0.0, 255.0) if za_arr.dtype == np.uint8 else (-128.0, 127.0)
            if n.output[0] == "/m/head/Conv_output_0_DequantizeLinear_Output":
                continue
            if with_round:
                inv_s = f"q_invs_{clip_count}"; s_nm = f"q_s_{clip_count}"; zp_nm = f"q_zp_{clip_count}"
                lo_nm = f"q_qlo_{clip_count}"; hi_nm = f"q_qhi_{clip_count}"
                g.initializer.extend([
                    numpy_helper.from_array(np.array(1.0 / sa, dtype=np.float32), name=inv_s),
                    numpy_helper.from_array(np.array(sa, dtype=np.float32), name=s_nm),
                    numpy_helper.from_array(np.array(za, dtype=np.float32), name=zp_nm),
                    numpy_helper.from_array(np.array(qmin, dtype=np.float32), name=lo_nm),
                    numpy_helper.from_array(np.array(qmax, dtype=np.float32), name=hi_nm),
                ])
                t1, t2, t3, t4, t5 = f"qt1_{clip_count}", f"qt2_{clip_count}", f"qt3_{clip_count}", f"qt4_{clip_count}", f"qt5_{clip_count}"
                nodes_2.extend([
                    helper.make_node("Mul", [qn.input[0], inv_s], [t1], name=f"QM_{clip_count}"),
                    helper.make_node("Add", [t1, zp_nm], [t2], name=f"QAZ_{clip_count}"),
                    helper.make_node("Round", [t2], [t3], name=f"QR_{clip_count}"),
                    helper.make_node("Clip", [t3, lo_nm, hi_nm], [t4], name=f"QC_{clip_count}"),
                    helper.make_node("Sub", [t4, zp_nm], [t5], name=f"QSZ_{clip_count}"),
                    helper.make_node("Mul", [t5, s_nm], [n.output[0]], name=f"QD_{clip_count}"),
                ])
            else:
                lo_nm, hi_nm = f"clip_lo_{clip_count}", f"clip_hi_{clip_count}"
                g.initializer.append(numpy_helper.from_array(np.array((qmin - za) * sa, dtype=np.float32), name=lo_nm))
                g.initializer.append(numpy_helper.from_array(np.array((qmax - za) * sa, dtype=np.float32), name=hi_nm))
                nodes_2.append(helper.make_node("Clip", [qn.input[0], lo_nm, hi_nm], [n.output[0]], name=f"QDQClip_{clip_count}"))
            clip_count += 1
            continue
        nodes_2.append(n)

    cut = {"/ReduceLogSumExp", "/ReduceMax", "/ArgMax", "/Sub", "/Exp"}
    nodes_3 = [n for n in nodes_2 if n.name not in cut]
    del g.node[:]
    g.node.extend(nodes_3)
    del g.output[:]
    g.output.append(helper.make_tensor_value_info("/m/head/Conv_output_0", TensorProto.FLOAT, ["N", num_classes, "T"]))
    used = {i for n in g.node for i in n.input}
    kept = [it for it in g.initializer if it.name in used]
    del g.initializer[:]
    g.initializer.extend(kept)
    dst.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(m, str(dst))
    return {"weights_folded": w_folded, "activation_clips": clip_count, "with_round": with_round}


def _decode_ctc(ids: np.ndarray, charset: list[str]) -> str:
    out = []
    prev = 0
    for c in ids.tolist():
        if c != 0 and c != prev and (c - 1) < len(charset):
            out.append(charset[c - 1])
        prev = c
    return "".join(out)


def main() -> int:
    arm64 = _arm64_layer_types()
    ms = np.load(FIXTURES_DIR / "golden_multiscript_cpu_tensors.npz")
    report: dict[str, Any] = {}
    for grp, ncls in (("latin", 819), ("world", 1712)):
        src = RAW_V152 / f"rec_{grp}.onnx"
        cs = json.loads((RAW_V152 / f"rec_{grp}.charset.json").read_text(encoding="utf-8"))
        rb = ms[f"rec_{grp}_input"]
        one = np.ascontiguousarray(rb[:1, :, :, :256]) if rb.shape[3] >= 256 else np.ascontiguousarray(rb[:1])
        if one.shape[3] < 256:
            one = np.ascontiguousarray(np.pad(one, ((0, 0), (0, 0), (0, 0), (0, 256 - one.shape[3])), constant_values=1.0))

        s_orig = ort.InferenceSession(str(src), providers=["CPUExecutionProvider"])
        oi, oc = s_orig.run(["ids", "conf"], {"x": one})
        o_txt = _decode_ctc(oi.ravel(), cs)

        # Verify ONNX QDQ-Clip vs QDQ-Clip+Round
        rew_clip = OUT_ROOT / "onnx" / f"rec_{grp}_qdq_clip.onnx"
        rew_rnd = OUT_ROOT / "onnx" / f"rec_{grp}_qdq_clip_round.onnx"
        m_clip = rewrite_rec_qdq_clip(src, rew_clip, ncls, with_round=False)
        m_rnd = rewrite_rec_qdq_clip(src, rew_rnd, ncls, with_round=True)
        lg_c = ort.InferenceSession(str(rew_clip), providers=["CPUExecutionProvider"]).run(None, {"x": one})[0][0]
        lg_r = ort.InferenceSession(str(rew_rnd), providers=["CPUExecutionProvider"]).run(None, {"x": one})[0][0]
        id_c = np.argmax(lg_c, axis=0)
        id_r = np.argmax(lg_r, axis=0)

        # Convert QDQ-Clip -> NCNN CPU & Vulkan (use single canonical input shape [1,1,48,256] first to avoid baked reshape_38!)
        pref_ref = OUT_ROOT / f"rec_{grp}_clip_ref_fp32" / f"rec_{grp}"
        pref_opt = OUT_ROOT / f"rec_{grp}_clip_opt_fp16" / f"rec_{grp}"
        c_ref = run_pnnx(rew_clip, pref_ref, "[1,1,48,256]f32", None, fp16=False)
        c_opt = run_pnnx(rew_clip, pref_opt, "[1,1,48,256]f32", None, fp16=True)
        aud = inspect_ncnn_param(Path(c_ref["ncnn_param"]), arm64)

        no_c, ms_c = _ncnn_run_owning(Path(c_ref["ncnn_param"]), Path(c_ref["ncnn_bin"]), one[0], use_vulkan=False)
        no_v, ms_v = _ncnn_run_owning(Path(c_opt["ncnn_param"]), Path(c_opt["ncnn_bin"]), one[0], use_vulkan=True)
        ni_c, nc_c = _ctc_ids_conf_from_logits(list(no_c.values())[0])
        ni_v, nc_v = _ctc_ids_conf_from_logits(list(no_v.values())[0])

        report[grp] = {
            "orig_text": o_txt,
            "onnx_clip_only": {"meta": m_clip, "ids_match_pct": round(100.0 * float(np.mean(oi.ravel() == id_c)), 2), "exact": bool(np.array_equal(oi.ravel(), id_c)), "text": _decode_ctc(id_c, cs)},
            "onnx_clip_round": {"meta": m_rnd, "ids_match_pct": round(100.0 * float(np.mean(oi.ravel() == id_r)), 2), "exact": bool(np.array_equal(oi.ravel(), id_r)), "text": _decode_ctc(id_r, cs)},
            "ncnn_clip_ref_pnnx_rc": c_ref["returncode"],
            "ncnn_param_audit": aud,
            "ncnn_cpu_vs_onnx_orig": {"ids_match_pct": round(100.0 * float(np.mean(oi.ravel() == ni_c)), 2), "exact_vs_clip_onnx": bool(np.array_equal(id_c, ni_c)), "text": _decode_ctc(ni_c, cs), "ms": ms_c},
            "ncnn_vulkan_fp16_vs_onnx_orig": {"ids_match_pct": round(100.0 * float(np.mean(oi.ravel() == ni_v)), 2), "text": _decode_ctc(ni_v, cs), "ms": ms_v},
            "ncnn_bin_bytes": {"fp32": c_ref["bin_bytes"], "fp16": c_opt["bin_bytes"]},
        }
        print(f"=== rec_{grp} ===")
        print(f"  ORIG TEXT  : {o_txt!r}")
        print(f"  ONNX CLIP  : match={report[grp]['onnx_clip_only']['ids_match_pct']}% text={report[grp]['onnx_clip_only']['text']!r}")
        print(f"  ONNX ROUND : match={report[grp]['onnx_clip_round']['ids_match_pct']}% exact={report[grp]['onnx_clip_round']['exact']} text={report[grp]['onnx_clip_round']['text']!r}")
        print(f"  NCNN CPU   : rc={c_ref['returncode']} unlowered={aud['pnnx_unlowered_ops']} match_vs_orig={report[grp]['ncnn_cpu_vs_onnx_orig']['ids_match_pct']}% exact_vs_clip={report[grp]['ncnn_cpu_vs_onnx_orig']['exact_vs_clip_onnx']} ({ms_c}ms) text={report[grp]['ncnn_cpu_vs_onnx_orig']['text']!r}")
        print(f"  NCNN VULKAN: match_vs_orig={report[grp]['ncnn_vulkan_fp16_vs_onnx_orig']['ids_match_pct']}% ({ms_v}ms) text={report[grp]['ncnn_vulkan_fp16_vs_onnx_orig']['text']!r}")

    out_p = EVAL_DIR / "stage2_rec_qdq_clip_ncnn_report.json"
    out_p.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Wrote {out_p}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
