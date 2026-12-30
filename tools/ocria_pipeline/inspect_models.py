#!/usr/bin/env python3
"""Phase 1 deep inspection of pinned OCRia-nano-1.5 ONNX models and tablenet_axial.bin.

Measures and records:
- SHA-256 and exact byte sizes
- ONNX opset, producer metadata, inputs, outputs, dynamic axes
- Complete operator inventory (including Loop/If/Scan subgraphs)
- Parameter counts and initializer dtype distributions (weights/constants)
- QuantizeLinear / DequantizeLinear / DynamicQuantizeLinear / Integer-op scales & zero-points
- NCNN compatibility cross-check against VeilFrame ARM64 layer_type_enum.h
- Analytical topological liveness peak activation memory across representative input shapes
- Exact binary format audit of tablenet_axial.bin (TNET header, cfg, tensor offsets, f32 stats)

Outputs a full JSON report inside gitignored scratch/ and prints a concise summary.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import struct
import sys
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

import numpy as np
import onnx
from onnx import TensorProto, numpy_helper, shape_inference


ELEM_TYPE_NAMES = {
    TensorProto.FLOAT: "FLOAT32",
    TensorProto.UINT8: "UINT8",
    TensorProto.INT8: "INT8",
    TensorProto.UINT16: "UINT16",
    TensorProto.INT16: "INT16",
    TensorProto.INT32: "INT32",
    TensorProto.INT64: "INT64",
    TensorProto.STRING: "STRING",
    TensorProto.BOOL: "BOOL",
    TensorProto.FLOAT16: "FLOAT16",
    TensorProto.DOUBLE: "FLOAT64",
    TensorProto.UINT32: "UINT32",
    TensorProto.UINT64: "UINT64",
    TensorProto.BFLOAT16: "BFLOAT16",
}

ELEM_TYPE_BYTES = {
    TensorProto.FLOAT: 4,
    TensorProto.UINT8: 1,
    TensorProto.INT8: 1,
    TensorProto.UINT16: 2,
    TensorProto.INT16: 2,
    TensorProto.INT32: 4,
    TensorProto.INT64: 8,
    TensorProto.BOOL: 1,
    TensorProto.FLOAT16: 2,
    TensorProto.DOUBLE: 8,
    TensorProto.UINT32: 4,
    TensorProto.UINT64: 8,
    TensorProto.BFLOAT16: 2,
}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 16):
            h.update(chunk)
    return h.hexdigest()


def parse_ncnn_layer_enum(header_path: Path) -> list[str]:
    if not header_path.is_file():
        return []
    text = header_path.read_text(encoding="utf-8")
    layers = []
    for match in re.finditer(r"^\s*([A-Za-z0-9_]+)\s*=\s*\d+", text, flags=re.MULTILINE):
        name = match.group(1)
        if name not in {"CustomBit"}:
            layers.append(name)
    return layers


# Conservative classification of ONNX ops relative to PNNX -> NCNN 1.0.20260526 ARM64 support.
# Note: Static PNNX lowering resolves Shape/Constant/ConstantOfShape when concrete shapes are traced,
# whereas dynamic control flow, in-graph CTC decoding, or QDQ patterns need explicit Phase 6 verification.
DIRECT_NCNN_FRIENDLY_OPS = {
    "Abs", "Acos", "Add", "And", "ArgMax", "Asin", "Atan", "AveragePool", "BatchNormalization",
    "Cast", "Ceil", "Clip", "Concat", "Constant", "ConstantOfShape", "Conv", "ConvTranspose",
    "Cos", "Div", "Dropout", "Elu", "Equal", "Erf", "Exp", "Expand", "Flatten", "Floor",
    "Gather", "Gemm", "GlobalAveragePool", "GlobalMaxPool", "Greater", "GreaterOrEqual",
    "GridSample", "GRU", "HardSigmoid", "HardSwish", "InstanceNormalization",
    "LayerNormalization", "LeakyRelu", "Less", "LessOrEqual", "Log", "LogSoftmax",
    "LSTM", "MatMul", "Max", "MaxPool", "Mean", "Min", "Mish", "Mod", "Mul", "Neg",
    "Not", "OneHot", "Or", "Pad", "Pow", "PRelu", "Range", "Reciprocal", "ReduceMax",
    "ReduceMean", "ReduceMin", "ReduceProd", "ReduceSum", "Relu", "Reshape", "Resize",
    "RNN", "Round", "ScatterND", "Shape", "Sigmoid", "Sign", "Sin", "Slice", "Softmax",
    "Softplus", "Split", "Sqrt", "Squeeze", "Sub", "Sum", "Tan", "Tanh", "Tile",
    "TopK", "Transpose", "Unsqueeze", "Where",
}

QUANT_OR_RUNTIME_SENSITIVE_OPS = {
    "QuantizeLinear",
    "DequantizeLinear",
    "DynamicQuantizeLinear",
    "QLinearConv",
    "QLinearMatMul",
    "ConvInteger",
    "MatMulInteger",
    "Loop",
    "If",
    "Scan",
    "NonZero",
    "Unique",
    "Einsum",
    "CumSum",
    "ScatterElements",
    "GatherElements",
    "GatherND",
}


def format_value_info(vi: onnx.ValueInfoProto) -> dict[str, Any]:
    tt = vi.type.tensor_type
    elem_type = ELEM_TYPE_NAMES.get(tt.elem_type, f"UNKNOWN({tt.elem_type})")
    dims: list[int | str | None] = []
    dynamic_axes: list[dict[str, Any]] = []
    if tt.HasField("shape"):
        for idx, d in enumerate(tt.shape.dim):
            if d.HasField("dim_value"):
                dims.append(int(d.dim_value))
            elif d.HasField("dim_param"):
                dims.append(d.dim_param)
                dynamic_axes.append({"axis": idx, "param": d.dim_param})
            else:
                dims.append(None)
                dynamic_axes.append({"axis": idx, "param": "?"})
    return {
        "name": vi.name,
        "dtype": elem_type,
        "shape": dims,
        "dynamic_axes": dynamic_axes,
    }


def collect_ops_recursive(graph: onnx.GraphProto, counter: Counter[str], prefix: str = "") -> list[dict[str, Any]]:
    subgraph_hits: list[dict[str, Any]] = []
    for node in graph.node:
        op_name = f"{prefix}{node.op_type}" if prefix else node.op_type
        counter[op_name] += 1
        for attr in node.attribute:
            if attr.HasField("g"):
                subgraph_hits.append({"parent_op": node.op_type, "node": node.name, "attr": attr.name})
                collect_ops_recursive(attr.g, counter, prefix=f"{prefix}[{node.op_type}].")
            elif len(attr.graphs) > 0:
                for idx, g in enumerate(attr.graphs):
                    subgraph_hits.append({"parent_op": node.op_type, "node": node.name, "attr": f"{attr.name}[{idx}]"})
                    collect_ops_recursive(g, counter, prefix=f"{prefix}[{node.op_type}#{idx}].")
    return subgraph_hits


def inspect_quantization(model: onnx.ModelProto) -> dict[str, Any]:
    graph = model.graph
    inits = {init.name: init for init in graph.initializer}
    const_map: dict[str, np.ndarray] = {}
    for node in graph.node:
        if node.op_type == "Constant" and len(node.output) == 1:
            for attr in node.attribute:
                if attr.name == "value" and attr.HasField("t"):
                    const_map[node.output[0]] = numpy_helper.to_array(attr.t)

    def get_tensor(name: str) -> np.ndarray | None:
        if name in inits:
            return numpy_helper.to_array(inits[name])
        if name in const_map:
            return const_map[name]
        return None

    qdq_summary: dict[str, Any] = {
        "op_counts": {},
        "scales": {
            "count": 0,
            "per_tensor_count": 0,
            "per_channel_count": 0,
            "min_scale": None,
            "max_scale": None,
        },
        "zero_points": {
            "dtypes": Counter(),
            "symmetric_zero_count": 0,
            "asymmetric_nonzero_count": 0,
        },
        "quantized_initializers": {
            "INT8": 0,
            "UINT8": 0,
        },
        "samples": [],
    }

    for init in graph.initializer:
        if init.data_type == TensorProto.INT8:
            qdq_summary["quantized_initializers"]["INT8"] += 1
        elif init.data_type == TensorProto.UINT8:
            qdq_summary["quantized_initializers"]["UINT8"] += 1

    scale_mins: list[float] = []
    scale_maxs: list[float] = []
    quant_ops = {
        "QuantizeLinear", "DequantizeLinear", "DynamicQuantizeLinear",
        "QLinearConv", "QLinearMatMul", "ConvInteger", "MatMulInteger",
    }
    op_counter: Counter[str] = Counter()

    for node in graph.node:
        if node.op_type not in quant_ops:
            continue
        op_counter[node.op_type] += 1

        # Determine scale & zero_point input indices per ONNX spec
        scale_inputs: list[str] = []
        zp_inputs: list[str] = []
        if node.op_type in {"QuantizeLinear", "DequantizeLinear"}:
            if len(node.input) >= 2:
                scale_inputs.append(node.input[1])
            if len(node.input) >= 3 and node.input[2]:
                zp_inputs.append(node.input[2])
        elif node.op_type == "DynamicQuantizeLinear":
            pass
        elif node.op_type in {"QLinearConv", "QLinearMatMul"}:
            # QLinearMatMul: a, a_scale, a_zp, b, b_scale, b_zp, y_scale, y_zp
            # QLinearConv: x, x_scale, x_zp, w, w_scale, w_zp, y_scale, y_zp, [B]
            for idx in (1, 4, 6):
                if len(node.input) > idx and node.input[idx]:
                    scale_inputs.append(node.input[idx])
            for idx in (2, 5, 7):
                if len(node.input) > idx and node.input[idx]:
                    zp_inputs.append(node.input[idx])
        elif node.op_type in {"ConvInteger", "MatMulInteger"}:
            for idx in (2, 3):
                if len(node.input) > idx and node.input[idx]:
                    zp_inputs.append(node.input[idx])

        for sname in scale_inputs:
            arr = get_tensor(sname)
            if arr is not None and arr.size > 0:
                qdq_summary["scales"]["count"] += 1
                if arr.ndim == 0 or arr.size == 1:
                    qdq_summary["scales"]["per_tensor_count"] += 1
                else:
                    qdq_summary["scales"]["per_channel_count"] += 1
                scale_mins.append(float(np.min(arr)))
                scale_maxs.append(float(np.max(arr)))

        for zname in zp_inputs:
            arr = get_tensor(zname)
            if arr is not None and arr.size > 0:
                qdq_summary["zero_points"]["dtypes"][str(arr.dtype)] += 1
                if np.all(arr == 0):
                    qdq_summary["zero_points"]["symmetric_zero_count"] += 1
                else:
                    qdq_summary["zero_points"]["asymmetric_nonzero_count"] += 1

        if len(qdq_summary["samples"]) < 8:
            attrs = {a.name: (int(a.i) if a.type == onnx.AttributeProto.INT else None) for a in node.attribute}
            qdq_summary["samples"].append({
                "op": node.op_type,
                "name": node.name,
                "inputs": list(node.input),
                "outputs": list(node.output),
                "attrs": attrs,
            })

    qdq_summary["op_counts"] = dict(op_counter)
    qdq_summary["zero_points"]["dtypes"] = dict(qdq_summary["zero_points"]["dtypes"])
    if scale_mins:
        qdq_summary["scales"]["min_scale"] = float(min(scale_mins))
        qdq_summary["scales"]["max_scale"] = float(max(scale_maxs))
    return qdq_summary


def estimate_activation_memory(model_path: Path, model_name: str) -> dict[str, Any]:
    """Estimate peak live activation memory via topological tensor liveness after symbolic shape binding."""
    model = onnx.load(str(model_path), load_external_data=False)
    # Build exact model-input test shape presets matching actual graph.input names
    if model_name == "det.onnx":
        shape_presets = {
            "det_1024x1024": {"x": [1, 3, 1024, 1024]},
            "det_1600x1152": {"x": [1, 3, 1152, 1600]},
        }
    elif model_name == "router.onnx":
        shape_presets = {
            "router_B32": {"x": [32, 1, 32, 512]},
        }
    elif model_name.startswith("rec_"):
        shape_presets = {
            "rec_B32_W256": {"x": [32, 1, 48, 256]},
            "rec_B32_W1024": {"x": [32, 1, 48, 1024]},
        }
    elif model_name == "tablenet.onnx":
        shape_presets = {
            "tablenet_768_N128": {
                "feats": [1, 128, 68],
                "mask": [1, 128],
                "pairf": [1, 128, 128, 2],
                "image": [1, 1, 768, 768],
                "boxes": [1, 128, 4],
                "valid": [1, 2],
            },
            "tablenet_768_N512": {
                "feats": [1, 512, 68],
                "mask": [1, 512],
                "pairf": [1, 512, 512, 2],
                "image": [1, 1, 768, 768],
                "boxes": [1, 512, 4],
                "valid": [1, 2],
            },
        }
    else:
        shape_presets = {}

    results: dict[str, Any] = {}
    for preset_name, binding in shape_presets.items():
        try:
            cloned = onnx.ModelProto()
            cloned.CopyFrom(model)
            for inp in cloned.graph.input:
                if inp.name in binding:
                    shape = inp.type.tensor_type.shape
                    del shape.dim[:]
                    for val in binding[inp.name]:
                        d = shape.dim.add()
                        d.dim_value = int(val)
            inferred = shape_inference.infer_shapes(cloned, check_type=False, strict_mode=False)

            tensor_bytes: dict[str, int] = {}
            init_names = {init.name for init in inferred.graph.initializer}

            def record_vi(vi: onnx.ValueInfoProto) -> None:
                tt = vi.type.tensor_type
                bpe = ELEM_TYPE_BYTES.get(tt.elem_type, 4)
                if not tt.HasField("shape") or len(tt.shape.dim) == 0:
                    return
                prod = 1
                for dim in tt.shape.dim:
                    if dim.HasField("dim_value") and dim.dim_value > 0:
                        prod *= int(dim.dim_value)
                    else:
                        return
                tensor_bytes[vi.name] = prod * bpe

            for vi in inferred.graph.input:
                record_vi(vi)
            for vi in inferred.graph.value_info:
                record_vi(vi)
            for vi in inferred.graph.output:
                record_vi(vi)

            # Topological liveness simulation
            last_use: dict[str, int] = {}
            nodes = list(inferred.graph.node)
            for idx, node in enumerate(nodes):
                for inp_name in node.input:
                    if inp_name and inp_name not in init_names:
                        last_use[inp_name] = idx
            for out in inferred.graph.output:
                last_use[out.name] = len(nodes)

            live: set[str] = {vi.name for vi in inferred.graph.input if vi.name not in init_names}
            peak_bytes = sum(tensor_bytes.get(t, 0) for t in live)
            unknown_shape_tensors = 0

            for idx, node in enumerate(nodes):
                for out_name in node.output:
                    if out_name and out_name not in init_names:
                        live.add(out_name)
                        if out_name not in tensor_bytes and node.op_type != "Constant":
                            unknown_shape_tensors += 1
                cur = sum(tensor_bytes.get(t, 0) for t in live)
                if cur > peak_bytes:
                    peak_bytes = cur
                # Release dead inputs after node executes
                to_drop = [t for t in live if last_use.get(t, -1) <= idx]
                for t in to_drop:
                    live.discard(t)

            results[preset_name] = {
                "inputs": binding,
                "analytical_liveness_peak_bytes": int(peak_bytes),
                "analytical_liveness_peak_mib": round(peak_bytes / (1024 * 1024), 3),
                "known_shape_activations": len(tensor_bytes),
                "unknown_dynamic_shape_activations": int(unknown_shape_tensors),
            }
        except Exception as exc:
            results[preset_name] = {"inputs": binding, "error": str(exc)}
    return results


def inspect_onnx_model(path: Path, ncnn_layers: set[str]) -> dict[str, Any]:
    file_size = path.stat().st_size
    file_sha = sha256_file(path)
    model = onnx.load(str(path), load_external_data=False)
    graph = model.graph

    init_names = {i.name for i in graph.initializer}
    inputs = [format_value_info(vi) for vi in graph.input if vi.name not in init_names]
    outputs = [format_value_info(vi) for vi in graph.output]

    op_counter: Counter[str] = Counter()
    subgraphs = collect_ops_recursive(graph, op_counter)

    dtype_stats: dict[str, dict[str, int]] = defaultdict(lambda: {"tensors": 0, "params": 0, "raw_bytes": 0})
    total_params = 0
    total_init_bytes = 0
    external_data_count = 0

    for init in graph.initializer:
        if init.data_location == onnx.TensorProto.EXTERNAL:
            external_data_count += 1
        dname = ELEM_TYPE_NAMES.get(init.data_type, f"UNKNOWN({init.data_type})")
        numel = 1
        for dim in init.dims:
            numel *= int(dim)
        bpe = ELEM_TYPE_BYTES.get(init.data_type, 0)
        nbytes = numel * bpe
        dtype_stats[dname]["tensors"] += 1
        dtype_stats[dname]["params"] += int(numel)
        dtype_stats[dname]["raw_bytes"] += int(nbytes)
        total_params += int(numel)
        total_init_bytes += int(nbytes)

    quant_info = inspect_quantization(model)

    # Check NCNN compatibility flags by base op name (strip subgraph prefix if any)
    raw_ops = {op.split(".")[-1] for op in op_counter}
    ncnn_flag_ops = sorted(raw_ops & QUANT_OR_RUNTIME_SENSITIVE_OPS)
    unclassified_ops = sorted(raw_ops - DIRECT_NCNN_FRIENDLY_OPS - QUANT_OR_RUNTIME_SENSITIVE_OPS)

    peak_activation = estimate_activation_memory(path, path.name)

    opsets = [{"domain": o.domain or "ai.onnx", "version": int(o.version)} for o in model.opset_import]
    return {
        "file": path.name,
        "bytes": file_size,
        "mib": round(file_size / (1024 * 1024), 4),
        "sha256": file_sha,
        "ir_version": int(model.ir_version),
        "producer": f"{model.producer_name} {model.producer_version}".strip(),
        "opsets": opsets,
        "inputs": inputs,
        "outputs": outputs,
        "node_count_top": len(graph.node),
        "operator_inventory": dict(sorted(op_counter.items(), key=lambda kv: (-kv[1], kv[0]))),
        "subgraphs": subgraphs,
        "initializer_count": len(graph.initializer),
        "external_data_tensors": external_data_count,
        "total_parameters": int(total_params),
        "total_initializer_bytes": int(total_init_bytes),
        "initializer_dtypes": {k: dict(v) for k, v in sorted(dtype_stats.items())},
        "quantization": quant_info,
        "ncnn_sensitive_or_risk_ops": ncnn_flag_ops,
        "ncnn_unclassified_ops": unclassified_ops,
        "ncnn_arm64_layer_enum_count": len(ncnn_layers),
        "estimated_peak_activation": peak_activation,
    }


def inspect_tnet_bin(path: Path) -> dict[str, Any]:
    raw = path.read_bytes()
    file_size = len(raw)
    file_sha = sha256_file(path)
    if raw[:4] != b"TNET":
        raise ValueError(f"{path.name}: unexpected magic {raw[:4]!r}, expected b'TNET'")
    hlen = struct.unpack_from("<I", raw, 4)[0]
    hdr_json = raw[8 : 8 + hlen].decode("utf-8")
    hdr = json.loads(hdr_json)
    data = raw[8 + hlen :]
    payload_len = len(data)

    tensors = hdr.get("tensors", [])
    total_params = 0
    max_byte_end = 0
    tensor_details = []
    all_finite = True
    global_min = float("inf")
    global_max = float("-inf")

    for tm in tensors:
        shape = [int(d) for d in tm["shape"]]
        numel = 1
        for d in shape:
            numel *= d
        byte_off = int(tm["offset"])
        byte_len = numel * 4
        byte_end = byte_off + byte_len
        max_byte_end = max(max_byte_end, byte_end)
        if byte_end > payload_len:
            raise ValueError(f"{tm['name']}: byte_end={byte_end} exceeds payload_len={payload_len}")
        arr = np.frombuffer(data, dtype="<f4", count=numel, offset=byte_off)
        finite = bool(np.all(np.isfinite(arr)))
        all_finite = all_finite and finite
        vmin = float(np.min(arr)) if arr.size else 0.0
        vmax = float(np.max(arr)) if arr.size else 0.0
        global_min = min(global_min, vmin)
        global_max = max(global_max, vmax)
        total_params += numel
        tensor_details.append({
            "name": tm["name"],
            "shape": shape,
            "numel": numel,
            "byte_offset": byte_off,
            "byte_len": byte_len,
            "min": round(vmin, 6),
            "max": round(vmax, 6),
            "std": round(float(np.std(arr)), 6) if arr.size else 0.0,
        })

    # Compute exact theoretical FP16 size (header + f16 payload)
    fp16_payload_bytes = total_params * 2
    return {
        "file": path.name,
        "format": "TNET (custom binary header + UTF-8 JSON + raw little-endian float32 payload)",
        "is_ncnn_weight_file": False,
        "bytes": file_size,
        "mib": round(file_size / (1024 * 1024), 4),
        "sha256": file_sha,
        "header_json_bytes": int(hlen),
        "payload_bytes": int(payload_len),
        "offset_unit_verified": "bytes (max_byte_end == payload_len)" if max_byte_end == payload_len else f"bytes (max_byte_end={max_byte_end}, payload_len={payload_len})",
        "cfg": hdr.get("cfg"),
        "feat_dim": hdr.get("feat_dim"),
        "tensor_count": len(tensors),
        "total_parameters": int(total_params),
        "weight_dtype": "FLOAT32 (little-endian IEEE-754)",
        "all_weights_finite": all_finite,
        "weight_value_range": [round(global_min, 6), round(global_max, 6)],
        "theoretical_fp16_total_bytes": int(8 + hlen + fp16_payload_bytes),
        "tensors": tensor_details,
    }


def inspect_aux_files(models_dir: Path) -> dict[str, Any]:
    aux: dict[str, Any] = {}
    for p in sorted(models_dir.glob("*.json")):
        sha = sha256_file(p)
        data = json.loads(p.read_text(encoding="utf-8"))
        info: dict[str, Any] = {"bytes": p.stat().st_size, "sha256": sha}
        if isinstance(data, list):
            info["kind"] = "charset_list"
            info["length"] = len(data)
        elif isinstance(data, dict):
            info["kind"] = "metadata_dict"
            info["keys"] = sorted(data.keys())
            if "thresh" in data or "visual_rtl" in data or "input_h" in data:
                info["values"] = data
            elif "versions" in data:
                info["versions_keys"] = sorted(data["versions"].keys()) if isinstance(data["versions"], dict) else None
        aux[p.name] = info
    return aux


def main() -> int:
    parser = argparse.ArgumentParser(description="Inspect OCRia-nano-1.5 ONNX models and tablenet_axial.bin.")
    parser.add_argument("--models-dir", type=Path, default=Path("scratch/ocria_models/raw_v1.5.0"))
    parser.add_argument("--ncnn-enum", type=Path, default=Path("android/app/src/main/cpp/ncnn/arm64-v8a/include/ncnn/layer_type_enum.h"))
    parser.add_argument("--out-json", type=Path, default=Path("scratch/ocria_eval/phase1_inspection.json"))
    args = parser.parse_args()

    ncnn_layers = set(parse_ncnn_layer_enum(args.ncnn_enum))
    onnx_reports = []
    for p in sorted(args.models_dir.glob("*.onnx")):
        print(f"Inspecting ONNX: {p.name} ({p.stat().st_size} bytes)...")
        onnx_reports.append(inspect_onnx_model(p, ncnn_layers))

    tnet_path = args.models_dir / "tablenet_axial.bin"
    tnet_report = inspect_tnet_bin(tnet_path) if tnet_path.is_file() else None
    aux_reports = inspect_aux_files(args.models_dir)

    report = {
        "ncnn_arm64_enum_header": str(args.ncnn_enum),
        "ncnn_arm64_layer_count": len(ncnn_layers),
        "onnx_models": onnx_reports,
        "tablenet_axial": tnet_report,
        "aux_json_stats": aux_reports,
    }
    args.out_json.parent.mkdir(parents=True, exist_ok=True)
    args.out_json.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"\nWrote Phase 1 inspection report -> {args.out_json}")

    # Compact console summary
    print("\n=== ONNX SUMMARY ===")
    for r in onnx_reports:
        opset = r["opsets"][0]["version"] if r["opsets"] else "?"
        dtypes = ", ".join(f"{k}:{v['params']}" for k, v in r["initializer_dtypes"].items())
        qops = ", ".join(f"{k}={v}" for k, v in r["quantization"]["op_counts"].items()) or "none"
        risk = ", ".join(r["ncnn_sensitive_or_risk_ops"] + r["ncnn_unclassified_ops"]) or "none"
        print(
            f"- {r['file']:18s} | {r['bytes']:9d} B | opset={opset} | params={r['total_parameters']:9d} | "
            f"dtypes=[{dtypes}] | qops=[{qops}] | ncnn_flags=[{risk}]"
        )
    if tnet_report:
        print(
            f"\n=== TNET SUMMARY ===\n- {tnet_report['file']}: {tnet_report['bytes']} B, "
            f"params={tnet_report['total_parameters']}, cfg={tnet_report['cfg']}, "
            f"offset_check={tnet_report['offset_unit_verified']}"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
