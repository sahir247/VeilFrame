#!/usr/bin/env python3
"""Minimal reproducible ONNX-spec verification for QuantizeLinear(Softmax) & QDQ rounding.

Compares:
  1. Pure NumPy ONNX-spec reference (float64 Softmax + float32 Softmax -> round-half-to-even + zp, clip)
  2. ORT CPU (`ORT_ENABLE_ALL` — fuses Softmax+QuantizeLinear into QLinearSoftmax)
  3. ORT CPU (`ORT_DISABLE_ALL` — executes unfused Softmax then QuantizeLinear)
  4. OpenCV 5.1.0 `ENGINE_OPENCV`

Proves whether differences come from OpenCV deviating from the ONNX specification or from
ORT's fused `QLinearSoftmax` kernel optimization. Does NOT alter any model weights.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import onnx
import onnxruntime as ort
from onnx import TensorProto, helper, numpy_helper


def _build_softmax_ql_fixture(scale: float = 1.0 / 255.0, zp: int = 0) -> bytes:
    """Minimal ONNX opset-19 graph: float32 -> Softmax(axis=-1) -> QuantizeLinear(u8)."""
    x_vi = helper.make_tensor_value_info("x", TensorProto.FLOAT, [1, 4, 8])
    sm_vi = helper.make_tensor_value_info("sm", TensorProto.FLOAT, [1, 4, 8])
    y_vi = helper.make_tensor_value_info("y", TensorProto.UINT8, [1, 4, 8])
    sc_init = numpy_helper.from_array(np.array(scale, dtype=np.float32), name="sc")
    zp_init = numpy_helper.from_array(np.array(zp, dtype=np.uint8), name="zp")
    sm_node = helper.make_node("Softmax", ["x"], ["sm"], axis=-1, name="Softmax_0")
    ql_node = helper.make_node("QuantizeLinear", ["sm", "sc", "zp"], ["y"], name="QuantizeLinear_0")
    graph = helper.make_graph([sm_node, ql_node], "qlinear_softmax_repro", [x_vi], [y_vi], [sc_init, zp_init])
    model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 19)])
    model.ir_version = 9
    onnx.checker.check_model(model)
    return model.SerializeToString()


def _spec_softmax(x: np.ndarray, dtype: type) -> np.ndarray:
    xa = x.astype(dtype)
    m = np.max(xa, axis=-1, keepdims=True)
    e = np.exp(xa - m)
    return e / np.sum(e, axis=-1, keepdims=True)


def _spec_quantize_u8(x: np.ndarray, scale: float, zp: int) -> np.ndarray:
    # ONNX QuantizeLinear spec: Saturate(RoundHalfToEven(x / y_scale) + y_zero_point)
    scaled = x.astype(np.float32) / np.float32(scale)
    rounded = np.rint(scaled).astype(np.int32) + np.int32(zp)
    return np.clip(rounded, 0, 255).astype(np.uint8)


def _run_ort(model_bytes: bytes, x: np.ndarray, opt_level: ort.GraphOptimizationLevel, out_name: str = "y") -> np.ndarray:
    so = ort.SessionOptions()
    so.log_severity_level = 3
    so.graph_optimization_level = opt_level
    sess = ort.InferenceSession(model_bytes, so, providers=["CPUExecutionProvider"])
    return sess.run([out_name], {"x": x})[0]


def _run_cv(model_bytes: bytes, tmp_path: Path, x: np.ndarray) -> np.ndarray:
    tmp_path.write_bytes(model_bytes)
    net = cv2.dnn.readNetFromONNX(str(tmp_path), cv2.dnn.ENGINE_OPENCV)
    net.setPreferableBackend(cv2.dnn.DNN_BACKEND_OPENCV)
    net.setPreferableTarget(cv2.dnn.DNN_TARGET_CPU)
    net.setInput(x, "x")
    return net.forward("y")


def verify_minimal_qlinear_softmax(out_json: Path | None = None) -> dict[str, Any]:
    scale = float(np.float32(1.0 / 255.0))
    zp = 0
    model_bytes = _build_softmax_ql_fixture(scale=scale, zp=zp)

    # Craft logits hitting half-step boundaries near k/255 + 0.5/255 (e.g., 2.5/255, 7.5/255, 12.5/255)
    rng = np.random.default_rng(20261221)
    x = rng.normal(0.0, 2.2, size=(1, 4, 8)).astype(np.float32)
    # Row 0 specifically targets exact half-to-even ties around 7.5 / 255, 2.5 / 255, 0.5 / 255
    p_target = np.array([7.5, 2.5, 12.5, 0.5, 35.5, 50.5, 64.5, 81.5], dtype=np.float64) / 255.0
    x[0, 0, :] = np.log(p_target).astype(np.float32)

    sm64 = _spec_softmax(x, np.float64)
    sm32 = _spec_softmax(x, np.float32)
    ref64 = _spec_quantize_u8(sm64.astype(np.float32), scale, zp)
    ref32 = _spec_quantize_u8(sm32, scale, zp)

    ort_opt = _run_ort(model_bytes, x, ort.GraphOptimizationLevel.ORT_ENABLE_ALL)
    ort_noopt = _run_ort(model_bytes, x, ort.GraphOptimizationLevel.ORT_DISABLE_ALL)

    tmp_onnx = Path("scratch/ocria_eval/_tmp_qlsm_fixture.onnx")
    tmp_onnx.parent.mkdir(parents=True, exist_ok=True)
    cv_y = _run_cv(model_bytes, tmp_onnx, x).reshape(ref32.shape).astype(np.uint8)
    tmp_onnx.unlink(missing_ok=True)

    # Check if exact half-to-even quantization agrees with spec vs ORT
    # Also check float32 mul-by-(1/scale) vs div-by-scale
    inv_sc = np.float32(1.0) / np.float32(scale)
    ref32_mul = np.clip(np.rint(sm32 * inv_sc).astype(np.int32) + zp, 0, 255).astype(np.uint8)

    report: dict[str, Any] = {
        "fixture": "Softmax(axis=-1)->QuantizeLinear(u8, scale=1/255, zp=0), shape=[1,4,8]",
        "opencv_version": cv2.__version__,
        "ort_version": ort.__version__,
        "scale_f32": scale,
        "inv_scale_f32": float(inv_sc),
        "diffs_vs_spec_f64": {
            "spec_f32": int((ref32 != ref64).sum()),
            "spec_f32_mul_inv": int((ref32_mul != ref64).sum()),
            "ort_enable_all": int((ort_opt != ref64).sum()),
            "ort_disable_all": int((ort_noopt != ref64).sum()),
            "opencv_51_engine_opencv": int((cv_y != ref64).sum()),
        },
        "diffs_vs_spec_f32": {
            "ort_enable_all": int((ort_opt != ref32).sum()),
            "ort_disable_all": int((ort_noopt != ref32).sum()),
            "opencv_51_engine_opencv": int((cv_y != ref32).sum()),
        },
        "ort_opt_vs_ort_noopt": int((ort_opt != ort_noopt).sum()),
        "cv_vs_ort_opt": int((cv_y != ort_opt).sum()),
        "cv_vs_ort_noopt": int((cv_y != ort_noopt).sum()),
        "row0_scaled_f64": [round(float(v / scale), 6) for v in sm64[0, 0]],
        "row0_values": {
            "spec_f64": ref64[0, 0].tolist(),
            "spec_f32": ref32[0, 0].tolist(),
            "ort_enable_all": ort_opt[0, 0].tolist(),
            "ort_disable_all": ort_noopt[0, 0].tolist(),
            "opencv_51": cv_y[0, 0].tolist(),
        },
        "policy": (
            "Separate numerical conformance (vs ONNX spec rint(x/scale)+zp) from ground-truth "
            "accuracy. Do NOT introduce mathematically incorrect rounding to mimic ORT fused QLinearSoftmax."
        ),
    }

    # Check real v4/v3 recognizer QuantizeLinear(Softmax) if local models exist
    real_checks: list[dict[str, Any]] = []
    for label, mp, bp, width, sm_node_idx in [
        ("TE_val_v3_c0123", "scratch/ocria_models/raw_v1.5.2/rec_world.onnx",
         "scratch/ocria_eval/v3_diff_bins/val_v3_val_v3_c0123_world_w512.bin", 512, 316),
        ("RU_test_final_v3_c0123", "scratch/ocria_models/raw_v1.5.2/rec_latin.onnx",
         "scratch/ocria_eval/v3_diff_bins/test_final_v3_test_final_v3_c0123_latin_w896.bin", 896, 274),
    ]:
        if not (Path(mp).is_file() and Path(bp).is_file()):
            continue
        m = onnx.load(mp)
        nodes = list(m.graph.node)
        init = {t.name: numpy_helper.to_array(t) for t in m.graph.initializer}
        ql = nodes[sm_node_idx + 1]
        sc = float(np.float32(init[ql.input[1]]))
        zpv = int(init[ql.input[2]])
        rx = np.fromfile(bp, dtype=np.float32).reshape(1, 1, 48, width)

        def _cut(k: int, et: int) -> bytes:
            sub = onnx.ModelProto()
            sub.CopyFrom(m)
            sub.ir_version = min(sub.ir_version, 13)
            del sub.graph.output[:]
            del sub.graph.node[:]
            sub.graph.node.extend(nodes[: k + 1])
            del sub.graph.value_info[:]
            sub.graph.output.append(helper.make_tensor_value_info(nodes[k].output[0], et, None))
            return sub.SerializeToString()

        sm_b = _cut(sm_node_idx, TensorProto.FLOAT)
        ql_b = _cut(sm_node_idx + 1, TensorProto.UINT8)
        sm_name = nodes[sm_node_idx].output[0]
        ql_name = nodes[sm_node_idx + 1].output[0]

        y_sm_opt = _run_ort(sm_b, rx, ort.GraphOptimizationLevel.ORT_ENABLE_ALL, sm_name)
        y_sm_no = _run_ort(sm_b, rx, ort.GraphOptimizationLevel.ORT_DISABLE_ALL, sm_name)
        y_ql_opt = _run_ort(ql_b, rx, ort.GraphOptimizationLevel.ORT_ENABLE_ALL, ql_name)
        y_ql_no = _run_ort(ql_b, rx, ort.GraphOptimizationLevel.ORT_DISABLE_ALL, ql_name)
        spec_from_opt = _spec_quantize_u8(y_sm_opt, sc, zpv)
        spec_from_no = _spec_quantize_u8(y_sm_no, sc, zpv)
        real_checks.append({
            "case": label,
            "ql_node": ql.name,
            "scale": sc,
            "zp": zpv,
            "sm_opt_vs_noopt_max_abs": float(np.max(np.abs(y_sm_opt - y_sm_no))),
            "ort_opt_ql_vs_spec_of_own_sm": int((y_ql_opt != spec_from_opt).sum()),
            "ort_noopt_ql_vs_spec_of_own_sm": int((y_ql_no != spec_from_no).sum()),
            "ort_opt_ql_vs_ort_noopt_ql": int((y_ql_opt != y_ql_no).sum()),
        })
    report["real_model_qlinear_softmax_checks"] = real_checks

    if out_json is not None:
        out_json.parent.mkdir(parents=True, exist_ok=True)
        out_json.write_text(json.dumps(report, indent=2), encoding="utf-8")
    return report


if __name__ == "__main__":
    rep = verify_minimal_qlinear_softmax(Path("scratch/ocria_eval/qlinear_softmax_spec_report.json"))
    print(json.dumps(rep, indent=2))
