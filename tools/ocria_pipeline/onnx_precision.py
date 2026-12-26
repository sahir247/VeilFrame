"""Precision conversion, validation, independent exclusion lists, and per-tensor/op manifests.

Distinguishes explicitly:
- `weight_only_int8_storage`: per-channel symmetric INT8 weights + `DequantizeLinear` -> FP32 math.
- `int8_activation_and_weight_qdq`: static calibrated INT8 activations + weights (`quantize_static`).
- `fp16_weight_storage`: FP16 initializers + `Cast -> FP32` read sites (zero FP16 arithmetic).
- `fp16_arithmetic`: eligible float ops executed in IEEE FP16 with safe boundary `Cast`s.
- `fp32_arithmetic`: ops/nodes kept strictly in FP32.

Also protects existing INT8/UINT8 recognizers (`rec_*`): hashes every quantized initializer,
scale, and zero-point and verifies zero mutation unless explicitly permitted.
"""

from __future__ import annotations

import hashlib
import json
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper, shape_inference
import onnxruntime as ort


ELEM_NAMES = {
    TensorProto.FLOAT: "float32",
    TensorProto.FLOAT16: "float16",
    TensorProto.BFLOAT16: "bfloat16",
    TensorProto.DOUBLE: "float64",
    TensorProto.INT8: "int8",
    TensorProto.UINT8: "uint8",
    TensorProto.INT16: "int16",
    TensorProto.UINT16: "uint16",
    TensorProto.INT32: "int32",
    TensorProto.UINT32: "uint32",
    TensorProto.INT64: "int64",
    TensorProto.UINT64: "uint64",
    TensorProto.BOOL: "bool",
    TensorProto.STRING: "string",
}

ELEM_BYTES = {
    TensorProto.FLOAT: 4,
    TensorProto.FLOAT16: 2,
    TensorProto.BFLOAT16: 2,
    TensorProto.DOUBLE: 8,
    TensorProto.INT8: 1,
    TensorProto.UINT8: 1,
    TensorProto.INT16: 2,
    TensorProto.UINT16: 2,
    TensorProto.INT32: 4,
    TensorProto.UINT32: 4,
    TensorProto.INT64: 8,
    TensorProto.UINT64: 8,
    TensorProto.BOOL: 1,
}

# Ops whose FP16 arithmetic is never safe without explicit verification or which are integer/shape ops
NON_FLOAT_OR_STRUCTURAL_OPS = {
    "Shape", "Constant", "ConstantOfShape", "Reshape", "Transpose", "Unsqueeze", "Squeeze",
    "Slice", "Gather", "GatherElements", "GatherND", "Concat", "Split", "Expand", "Tile",
    "Pad", "Range", "NonZero", "Where", "Equal", "Greater", "GreaterOrEqual", "Less",
    "LessOrEqual", "And", "Or", "Not", "Cast", "ArgMax", "ArgMin", "TopK", "ScatterND",
    "QuantizeLinear", "DequantizeLinear", "DynamicQuantizeLinear",
}

# Ops whose inputs must never have FP16 initializer replacement directly (shape/index/scale safety)
UNSAFE_WEIGHT_CAST_OPS = {
    "ConstantOfShape", "Resize", "Reshape", "Slice", "Gather", "Range", "Pad",
    "DequantizeLinear", "QuantizeLinear", "Split", "Expand", "Tile",
}

# Default ops eligible for FP16 arithmetic (heavy MAC / pointwise / activation)
FP16_ARITH_CANDIDATE_OPS = {
    "Conv", "ConvTranspose", "MatMul", "Gemm", "Add", "Sub", "Mul", "Relu",
    "LeakyRelu", "Clip", "HardSwish", "HardSigmoid", "Tanh", "Sigmoid", "Elu",
    "AveragePool", "GlobalAveragePool", "MaxPool", "BatchNormalization",
    "LayerNormalization", "Softmax", "Div", "Sqrt", "Pow", "ReduceMean", "ReduceSum",
    "ReduceMax", "Min", "Max", "Abs", "Cos", "Sin", "Exp", "Reciprocal", "GridSample",
}


@dataclass
class PrecisionConfig:
    """Independent exclusion lists separating INT8 weights, FP16 weights, and FP16 arithmetic."""

    name: str = "custom"
    # Weight storage policies
    enable_int8_weights: bool = False
    int8_min_numel: int = 1024
    int8_weight_exclude_ops: set[str] = field(default_factory=set)
    int8_weight_exclude_nodes: set[str] = field(default_factory=set)

    enable_fp16_weights: bool = False
    fp16_weight_min_numel: int = 16
    fp16_weight_exclude_ops: set[str] = field(default_factory=set)
    fp16_weight_exclude_nodes: set[str] = field(default_factory=set)

    # Activation / operator arithmetic policy
    enable_fp16_arith: bool = False
    fp16_arith_exclude_ops: set[str] = field(default_factory=set)
    fp16_arith_exclude_nodes: set[str] = field(default_factory=set)

    # Safety guards
    preserve_quantized_initializers: bool = True
    fp16_abs_max: float = 60000.0
    fp16_abs_min_nonzero: float = 1e-4

    def to_dict(self) -> dict[str, Any]:
        return {
            "name": self.name,
            "enable_int8_weights": self.enable_int8_weights,
            "int8_min_numel": self.int8_min_numel,
            "int8_weight_exclude_ops": sorted(self.int8_weight_exclude_ops),
            "int8_weight_exclude_nodes": sorted(self.int8_weight_exclude_nodes),
            "enable_fp16_weights": self.enable_fp16_weights,
            "fp16_weight_min_numel": self.fp16_weight_min_numel,
            "fp16_weight_exclude_ops": sorted(self.fp16_weight_exclude_ops),
            "fp16_weight_exclude_nodes": sorted(self.fp16_weight_exclude_nodes),
            "enable_fp16_arith": self.enable_fp16_arith,
            "fp16_arith_exclude_ops": sorted(self.fp16_arith_exclude_ops),
            "fp16_arith_exclude_nodes": sorted(self.fp16_arith_exclude_nodes),
            "preserve_quantized_initializers": self.preserve_quantized_initializers,
            "fp16_abs_max": self.fp16_abs_max,
            "fp16_abs_min_nonzero": self.fp16_abs_min_nonzero,
        }


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 16):
            h.update(chunk)
    return h.hexdigest()


def snapshot_quantized_semantics(onnx_path: Path) -> dict[str, Any]:
    """Hash every INT8/UINT8 initializer and every QDQ scale/zero-point tensor for protection checks."""
    model = onnx.load(str(onnx_path), load_external_data=True)
    graph = model.graph
    inits = {i.name: i for i in graph.initializer}

    q_weight_hashes: dict[str, str] = {}
    q_param_hashes: dict[str, str] = {}
    q_op_counts: Counter[str] = Counter()

    q_param_names: set[str] = set()
    for node in graph.node:
        if node.op_type in {"QuantizeLinear", "DequantizeLinear", "QLinearConv", "QLinearMatMul", "ConvInteger", "MatMulInteger"}:
            q_op_counts[node.op_type] += 1
            if node.op_type in {"QuantizeLinear", "DequantizeLinear"}:
                for idx in (1, 2):
                    if len(node.input) > idx and node.input[idx]:
                        q_param_names.add(node.input[idx])
            elif node.op_type in {"QLinearConv", "QLinearMatMul"}:
                for idx in (1, 2, 4, 5, 6, 7):
                    if len(node.input) > idx and node.input[idx]:
                        q_param_names.add(node.input[idx])

    for name, init in sorted(inits.items()):
        arr = numpy_helper.to_array(init)
        digest = hashlib.sha256(arr.tobytes() + str(arr.dtype).encode() + str(arr.shape).encode()).hexdigest()
        if init.data_type in (TensorProto.INT8, TensorProto.UINT8):
            q_weight_hashes[name] = digest
        if name in q_param_names:
            q_param_hashes[name] = digest

    return {
        "q_op_counts": dict(sorted(q_op_counts.items())),
        "quantized_weight_count": len(q_weight_hashes),
        "quant_param_count": len(q_param_hashes),
        "q_weight_hashes": q_weight_hashes,
        "q_param_hashes": q_param_hashes,
    }


def verify_quantized_semantics_preserved(before: dict[str, Any], after: dict[str, Any]) -> tuple[bool, list[str]]:
    issues: list[str] = []
    for k, h in before["q_weight_hashes"].items():
        if k not in after["q_weight_hashes"]:
            issues.append(f"Quantized initializer removed: {k}")
        elif after["q_weight_hashes"][k] != h:
            issues.append(f"Quantized initializer modified: {k}")
    for k, h in before["q_param_hashes"].items():
        if k not in after["q_param_hashes"]:
            issues.append(f"Quantization scale/zp removed: {k}")
        elif after["q_param_hashes"][k] != h:
            issues.append(f"Quantization scale/zp modified: {k}")
    return len(issues) == 0, issues


def validate_onnx_artifact(
    onnx_path: Path,
    sample_feed: dict[str, np.ndarray],
    expected_outputs: list[str] | None = None,
    providers: list[str] | None = None,
) -> dict[str, Any]:
    """Run full `onnx.checker.check_model` + live ORT inference checking shapes/dtypes/finiteness."""
    if not onnx_path.is_file():
        return {"valid": False, "error": f"Artifact missing: {onnx_path}"}
    try:
        model = onnx.load(str(onnx_path), load_external_data=True)
        onnx.checker.check_model(model, full_check=True)
    except Exception as exc:
        return {"valid": False, "stage": "onnx.checker", "error": str(exc)}

    try:
        opts = ort.SessionOptions()
        opts.log_severity_level = 3
        sess = ort.InferenceSession(str(onnx_path), sess_options=opts, providers=providers or ["CPUExecutionProvider"])
        out_names = [o.name for o in sess.get_outputs()]
        if expected_outputs:
            missing = [e for e in expected_outputs if e not in out_names]
            if missing:
                return {"valid": False, "stage": "output_names", "error": f"Missing outputs: {missing}"}
        outs = sess.run(out_names, sample_feed)
        out_info = []
        for nm, arr in zip(out_names, outs):
            np_a = np.asarray(arr)
            if np.issubdtype(np_a.dtype, np.floating) and not np.isfinite(np_a).all():
                return {"valid": False, "stage": "finite_check", "error": f"Non-finite values in output {nm}"}
            out_info.append({"name": nm, "shape": list(np_a.shape), "dtype": str(np_a.dtype)})
    except Exception as exc:
        return {"valid": False, "stage": "ort_inference", "error": str(exc)}

    return {
        "valid": True,
        "bytes": onnx_path.stat().st_size,
        "sha256": sha256_file(onnx_path),
        "active_providers": sess.get_providers(),
        "outputs": out_info,
    }


def _safe_for_fp16_storage(arr: np.ndarray, abs_max: float, abs_min_nz: float) -> tuple[bool, str]:
    if not np.isfinite(arr).all():
        return False, "non_finite"
    if arr.size == 0:
        return False, "empty"
    aabs = np.abs(arr)
    vmax = float(np.max(aabs))
    if vmax > abs_max:
        return False, f"overflow_risk(max={vmax:.3g})"
    nz = aabs[aabs > 0]
    if nz.size > 0 and float(np.min(nz)) < abs_min_nz and arr.size < 64:
        return False, f"tiny_constant(min_nz={float(np.min(nz)):.3g})"
    return True, "ok"


def _infer_value_dtypes(model: onnx.ModelProto) -> dict[str, int]:
    """Infer element dtype enum per tensor using `shape_inference` + initializers + graph inputs."""
    dtypes: dict[str, int] = {}
    try:
        inferred = shape_inference.infer_shapes(model, check_type=False, strict_mode=False)
    except Exception:
        inferred = model
    g = inferred.graph
    for vi in list(g.input) + list(g.value_info) + list(g.output):
        if vi.type.HasField("tensor_type"):
            dtypes[vi.name] = int(vi.type.tensor_type.elem_type)
    for init in g.initializer:
        dtypes[init.name] = int(init.data_type)
    for node in g.node:
        if node.op_type == "Constant" and len(node.output) == 1:
            for a in node.attribute:
                if a.name == "value" and a.HasField("t"):
                    dtypes[node.output[0]] = int(a.t.data_type)
        elif node.op_type == "Cast" and len(node.output) == 1:
            for a in node.attribute:
                if a.name == "to":
                    dtypes[node.output[0]] = int(a.i)
    return dtypes


def _node_group_key(model_kind: str, node: onnx.NodeProto) -> str:
    nm = node.name or node.op_type
    if model_kind == "tablenet":
        if "/bb/stem" in nm or "/inp" in nm:
            return "0_stem_and_input_proj"
        if "/bb/stages_0" in nm:
            return "1_hgnet_stage0"
        if "/bb/stages_1" in nm:
            return "2_hgnet_stage1"
        if "/bb/stages_2" in nm:
            return "3_hgnet_stage2"
        if "/bb/stages_3" in nm:
            return "4_hgnet_stage3"
        if "/layers." in nm:
            if any(k in nm for k in ("/mlp", "/linear1", "/linear2", "/lin1", "/lin2", "/fc")):
                return "5b_transformer_ffn"
            return "5a_transformer_attn"
        if "xattn" in nm:
            return "6_img_text_xattn"
        if "/pair_ref" in nm:
            return "7_pair_refiner"
        return "8_output_heads_and_qk"
    if model_kind == "det":
        if "/stem" in nm or nm.startswith("/c1") or "stage1" in nm:
            return "0_det_stem_early"
        if "stage2" in nm or "stage3" in nm:
            return "1_det_backbone_mid"
        if "stage4" in nm or "fpn" in nm or "pan" in nm or "neck" in nm:
            return "2_det_neck_late"
        if "head" in nm or "Sigmoid" in nm:
            return "3_det_head"
        return "1_det_backbone_mid"
    return "default"


def build_precision_variant(
    src_path: Path,
    dst_path: Path,
    cfg: PrecisionConfig,
    model_kind: str = "generic",
    manifest_out_path: Path | None = None,
) -> dict[str, Any]:
    """Build a strictly type-valid ONNX model matching `PrecisionConfig` with full per-tensor/op manifest.

    Uses explicit edge-dtype tracking so FP16 arithmetic boundaries NEVER produce type mismatches
    like `onnxconverter_common.float16` did on `tablenet.onnx`'s `Cast` nodes.
    """
    model = onnx.load(str(src_path), load_external_data=True)
    orig_q_snap = snapshot_quantized_semantics(src_path)
    orig_dtypes = _infer_value_dtypes(model)
    graph = model.graph

    init_map = {init.name: init for init in graph.initializer}
    q_protected_names = set(orig_q_snap["q_weight_hashes"].keys()) | set(orig_q_snap["q_param_hashes"].keys())

    # Identify initializer consumers
    consumers: dict[str, list[tuple[onnx.NodeProto, int]]] = defaultdict(list)
    unsafe_init_names: set[str] = set()
    for node in graph.node:
        for idx, inp in enumerate(node.input):
            if inp in init_map:
                consumers[inp].append((node, idx))
            if node.op_type in UNSAFE_WEIGHT_CAST_OPS:
                unsafe_init_names.add(inp)

    # Track per-tensor manifest info
    tensor_manifest: list[dict[str, Any]] = []
    op_manifest: list[dict[str, Any]] = []

    # Step 1: Decide initializer storage format (int8_per_ch / float16 / float32)
    # Note: quantized initializers stay untouched when preserve_quantized_initializers=True.
    cast_cache: dict[tuple[str, int], str] = {}
    new_prefix_nodes: list[onnx.NodeProto] = []
    replaced_inits: dict[str, tuple[str, int]] = {}  # orig_init_name -> (live_tensor_name, live_dtype)
    init_reason: dict[str, str] = {}

    int8_count = 0
    fp16_w_count = 0
    fp32_w_count = 0
    kept_q_count = 0

    for name, init in list(init_map.items()):
        arr = numpy_helper.to_array(init)
        orig_dt_name = ELEM_NAMES.get(init.data_type, str(init.data_type))
        used = consumers.get(name, [])
        single_consumer = used[0] if len(used) == 1 else None

        if init.data_type in (TensorProto.INT8, TensorProto.UINT8) or (
            cfg.preserve_quantized_initializers and name in q_protected_names
        ):
            kept_q_count += 1
            replaced_inits[name] = (name, init.data_type)
            init_reason[name] = "preserved_quantized"
            tensor_manifest.append({
                "name": name,
                "shape": list(arr.shape),
                "orig_dtype": orig_dt_name,
                "storage_dtype": orig_dt_name,
                "quantization_scheme": "preserved_upstream_qdq",
                "bytes": int(arr.nbytes),
                "reason": "preserved_quantized",
            })
            continue

        if init.data_type != TensorProto.FLOAT:
            replaced_inits[name] = (name, init.data_type)
            tensor_manifest.append({
                "name": name,
                "shape": list(arr.shape),
                "orig_dtype": orig_dt_name,
                "storage_dtype": orig_dt_name,
                "quantization_scheme": "none",
                "bytes": int(arr.nbytes),
                "reason": "non_float",
            })
            continue

        # Check INT8 per-channel weight-only quantization eligibility
        do_int8 = False
        int8_excl_reason = ""
        if cfg.enable_int8_weights:
            if name in unsafe_init_names:
                int8_excl_reason = "unsafe_consumer_op"
            elif single_consumer is None:
                int8_excl_reason = "shared_initializer"
            else:
                cnode, cidx = single_consumer
                if cnode.op_type not in {"Conv", "MatMul", "Gemm"} or cidx != 1:
                    int8_excl_reason = f"non_weight_role({cnode.op_type}:in{cidx})"
                elif cnode.op_type in cfg.int8_weight_exclude_ops:
                    int8_excl_reason = f"excluded_op({cnode.op_type})"
                elif cnode.name in cfg.int8_weight_exclude_nodes:
                    int8_excl_reason = "excluded_node"
                elif arr.size < cfg.int8_min_numel or arr.ndim < 2:
                    int8_excl_reason = f"below_min_numel({arr.size})"
                elif not np.isfinite(arr).all():
                    int8_excl_reason = "non_finite"
                else:
                    do_int8 = True

        if do_int8 and single_consumer is not None:
            cnode, _ = single_consumer
            if cnode.op_type == "Conv":
                ch_axis = 0
            elif cnode.op_type == "Gemm":
                trans_b = any(a.name == "transB" and a.i == 1 for a in cnode.attribute)
                ch_axis = 0 if trans_b else 1
            else:
                ch_axis = arr.ndim - 1
            reduce_axes = tuple(i for i in range(arr.ndim) if i != ch_axis)
            max_abs = np.max(np.abs(arr), axis=reduce_axes)
            scales = np.maximum(max_abs / 127.0, 1e-8).astype(np.float32)
            bshape = [1] * arr.ndim
            bshape[ch_axis] = arr.shape[ch_axis]
            q_arr = np.clip(np.round(arr / scales.reshape(bshape)), -127, 127).astype(np.int8)
            zp_arr = np.zeros_like(scales, dtype=np.int8)

            q_name, s_name, z_name = f"{name}__i8", f"{name}__scale", f"{name}__zp"
            graph.initializer.remove(init)
            graph.initializer.extend([
                numpy_helper.from_array(q_arr, name=q_name),
                numpy_helper.from_array(scales, name=s_name),
                numpy_helper.from_array(zp_arr, name=z_name),
            ])
            dq_out = f"{name}__dq_f32"
            new_prefix_nodes.append(
                helper.make_node("DequantizeLinear", [q_name, s_name, z_name], [dq_out], axis=ch_axis, name=f"DQ_w_{int8_count}")
            )
            replaced_inits[name] = (dq_out, TensorProto.FLOAT)
            int8_count += 1
            init_reason[name] = "int8_weight_only_storage"
            tensor_manifest.append({
                "name": name,
                "shape": list(arr.shape),
                "orig_dtype": orig_dt_name,
                "storage_dtype": "int8",
                "quantization_scheme": f"weight_only_int8_per_channel(axis={ch_axis})",
                "bytes": int(q_arr.nbytes + scales.nbytes + zp_arr.nbytes),
                "scale_min": float(np.min(scales)),
                "scale_max": float(np.max(scales)),
                "reason": "quantized_int8",
            })
            continue

        # Check FP16 weight storage eligibility
        do_fp16_w = False
        fp16_excl_reason = ""
        if cfg.enable_fp16_weights:
            if name in unsafe_init_names:
                fp16_excl_reason = "unsafe_consumer_op"
            elif any(n.op_type in cfg.fp16_weight_exclude_ops for n, _ in used):
                fp16_excl_reason = "excluded_op"
            elif any(n.name in cfg.fp16_weight_exclude_nodes for n, _ in used):
                fp16_excl_reason = "excluded_node"
            elif arr.size < cfg.fp16_weight_min_numel:
                fp16_excl_reason = f"below_min_numel({arr.size})"
            else:
                ok, why = _safe_for_fp16_storage(arr, cfg.fp16_abs_max, cfg.fp16_abs_min_nonzero)
                if not ok:
                    fp16_excl_reason = why
                else:
                    do_fp16_w = True

        if do_fp16_w:
            arr_f16 = arr.astype(np.float16)
            f16_name = f"{name}__f16"
            graph.initializer.remove(init)
            graph.initializer.append(numpy_helper.from_array(arr_f16, name=f16_name))
            replaced_inits[name] = (f16_name, TensorProto.FLOAT16)
            fp16_w_count += 1
            init_reason[name] = "fp16_weight_storage"
            tensor_manifest.append({
                "name": name,
                "shape": list(arr.shape),
                "orig_dtype": orig_dt_name,
                "storage_dtype": "float16",
                "quantization_scheme": "none",
                "bytes": int(arr_f16.nbytes),
                "reason": "fp16_storage",
            })
        else:
            replaced_inits[name] = (name, TensorProto.FLOAT)
            fp32_w_count += 1
            reason = fp16_excl_reason or int8_excl_reason or "kept_fp32"
            init_reason[name] = reason
            tensor_manifest.append({
                "name": name,
                "shape": list(arr.shape),
                "orig_dtype": orig_dt_name,
                "storage_dtype": "float32",
                "quantization_scheme": "none",
                "bytes": int(arr.nbytes),
                "reason": reason,
            })

    # Step 2: Walk nodes topologically and enforce exact dtype consistency across FP16/FP32 boundaries
    live_name: dict[str, str] = {}
    live_dtype: dict[str, int] = {}

    for inp in graph.input:
        if inp.name not in init_map:
            dt = int(inp.type.tensor_type.elem_type) if inp.type.HasField("tensor_type") else TensorProto.FLOAT
            live_name[inp.name] = inp.name
            live_dtype[inp.name] = dt
    for orig_nm, (lnm, ldt) in replaced_inits.items():
        live_name[orig_nm] = lnm
        live_dtype[orig_nm] = ldt

    def get_casted(orig_tensor: str, desired_float_dt: int) -> str:
        cur_nm = live_name.get(orig_tensor, orig_tensor)
        cur_dt = live_dtype.get(orig_tensor, orig_dtypes.get(orig_tensor, TensorProto.FLOAT))
        if cur_dt not in (TensorProto.FLOAT, TensorProto.FLOAT16):
            return cur_nm
        if cur_dt == desired_float_dt:
            return cur_nm
        key = (cur_nm, desired_float_dt)
        if key in cast_cache:
            return cast_cache[key]
        out_nm = f"{cur_nm}__cast_{ELEM_NAMES[desired_float_dt]}"
        c_node = helper.make_node("Cast", [cur_nm], [out_nm], to=desired_float_dt, name=f"Cast_{len(cast_cache)}")
        cast_cache[key] = out_nm
        new_nodes.append(c_node)
        return out_nm

    def _safe_input_dt(orig_tensor: str) -> int:
        # Check live_dtype first, fallback to orig_dtypes; never assume float if unknown bool/int tensor!
        return live_dtype.get(orig_tensor, orig_dtypes.get(orig_tensor, TensorProto.UNDEFINED))

    new_nodes: list[onnx.NodeProto] = list(new_prefix_nodes)
    # Track arithmetic stats
    arith_counts = Counter()

    for node in graph.node:
        op = node.op_type
        grp = _node_group_key(model_kind, node)

        # Constants stay as-is (safe against -1e9 mask truncation)
        if op == "Constant":
            new_nodes.append(node)
            for out in node.output:
                live_name[out] = out
                live_dtype[out] = orig_dtypes.get(out, TensorProto.UNDEFINED)
            arith_counts["constant"] += 1
            continue

        # Decide whether this node executes in FP16 arithmetic or FP32 arithmetic
        exec_dt: int | None = None  # None means structural/pass-through
        excl_hit: list[str] = []
        if op in FP16_ARITH_CANDIDATE_OPS:
            if not cfg.enable_fp16_arith:
                exec_dt = TensorProto.FLOAT
            elif op in cfg.fp16_arith_exclude_ops:
                exec_dt = TensorProto.FLOAT
                excl_hit.append("fp16_arith_exclude_ops")
            elif node.name in cfg.fp16_arith_exclude_nodes:
                exec_dt = TensorProto.FLOAT
                excl_hit.append("fp16_arith_exclude_nodes")
            else:
                exec_dt = TensorProto.FLOAT16

        if op in {"Reshape", "Transpose", "Unsqueeze", "Squeeze", "Slice", "Gather", "Split", "Expand", "Tile", "Pad", "Where"}:
            if op == "Where":
                d1 = _safe_input_dt(node.input[1])
                d2 = _safe_input_dt(node.input[2])
                target = TensorProto.FLOAT16 if (d1 == d2 == TensorProto.FLOAT16) else TensorProto.FLOAT
                cloned = onnx.NodeProto()
                cloned.CopyFrom(node)
                cloned.input[0] = live_name.get(node.input[0], node.input[0])
                if d1 in (TensorProto.FLOAT, TensorProto.FLOAT16):
                    cloned.input[1] = get_casted(node.input[1], target)
                else:
                    cloned.input[1] = live_name.get(node.input[1], node.input[1])
                if d2 in (TensorProto.FLOAT, TensorProto.FLOAT16):
                    cloned.input[2] = get_casted(node.input[2], target)
                else:
                    cloned.input[2] = live_name.get(node.input[2], node.input[2])
                new_nodes.append(cloned)
                for out in node.output:
                    live_name[out] = out
                    live_dtype[out] = target if orig_dtypes.get(out) in (TensorProto.FLOAT, TensorProto.FLOAT16) else orig_dtypes.get(out, target)
                arith_counts["structural_passthrough"] += 1
                continue

            cloned = onnx.NodeProto()
            cloned.CopyFrom(node)
            for idx, inp in enumerate(node.input):
                if inp:
                    cloned.input[idx] = live_name.get(inp, inp)
            new_nodes.append(cloned)
            in0_dt = _safe_input_dt(node.input[0]) if node.input else TensorProto.UNDEFINED
            for out in node.output:
                live_name[out] = out
                if orig_dtypes.get(out) in (TensorProto.FLOAT, TensorProto.FLOAT16) and in0_dt in (TensorProto.FLOAT, TensorProto.FLOAT16):
                    live_dtype[out] = in0_dt
                else:
                    live_dtype[out] = orig_dtypes.get(out, in0_dt)
            arith_counts["structural_passthrough"] += 1
            continue

        if op == "Concat":
            cloned = onnx.NodeProto()
            cloned.CopyFrom(node)
            in_dts = {_safe_input_dt(inp) for inp in node.input if inp}
            if in_dts & {TensorProto.FLOAT, TensorProto.FLOAT16}:
                target = TensorProto.FLOAT16 if (in_dts == {TensorProto.FLOAT16}) else TensorProto.FLOAT
                for idx, inp in enumerate(node.input):
                    if inp:
                        dt = _safe_input_dt(inp)
                        cloned.input[idx] = get_casted(inp, target) if dt in (TensorProto.FLOAT, TensorProto.FLOAT16) else live_name.get(inp, inp)
                out_dt = target
            else:
                for idx, inp in enumerate(node.input):
                    if inp:
                        cloned.input[idx] = live_name.get(inp, inp)
                out_dt = orig_dtypes.get(node.output[0], TensorProto.UNDEFINED)
            new_nodes.append(cloned)
            for out in node.output:
                live_name[out] = out
                live_dtype[out] = out_dt
            arith_counts["structural_passthrough"] += 1
            continue

        if op == "Cast":
            cloned = onnx.NodeProto()
            cloned.CopyFrom(node)
            if node.input and node.input[0]:
                cloned.input[0] = live_name.get(node.input[0], node.input[0])
            to_dt = TensorProto.FLOAT
            for a in cloned.attribute:
                if a.name == "to":
                    to_dt = int(a.i)
            new_nodes.append(cloned)
            for out in node.output:
                live_name[out] = out
                live_dtype[out] = to_dt
            arith_counts["cast_original"] += 1
            continue

        if exec_dt is not None:
            # Guard binary/activation ops if all inputs are non-float (e.g. INT64 Add/Sub/Mul for shape arithmetic!)
            float_in_count = sum(1 for inp in node.input if inp and _safe_input_dt(inp) in (TensorProto.FLOAT, TensorProto.FLOAT16))
            if float_in_count == 0:
                cloned = onnx.NodeProto()
                cloned.CopyFrom(node)
                for idx, inp in enumerate(node.input):
                    if inp:
                        cloned.input[idx] = live_name.get(inp, inp)
                new_nodes.append(cloned)
                for out in node.output:
                    live_name[out] = out
                    live_dtype[out] = orig_dtypes.get(out, TensorProto.UNDEFINED)
                arith_counts["non_float_arith"] += 1
                continue

            cloned = onnx.NodeProto()
            cloned.CopyFrom(node)
            for idx, inp in enumerate(node.input):
                if not inp:
                    continue
                cur_dt = _safe_input_dt(inp)
                if cur_dt in (TensorProto.FLOAT, TensorProto.FLOAT16):
                    cloned.input[idx] = get_casted(inp, exec_dt)
                else:
                    cloned.input[idx] = live_name.get(inp, inp)

            # NOTE: ONNX opset 17 LayerNormalization outputs [Y(exec_dt), Mean(stash_type), InvStdDev(stash_type)].
            # Default stash_type is FLOAT(1). Handle Identity propagation separately below.
            new_nodes.append(cloned)
            ln_stash = TensorProto.FLOAT
            if op == "LayerNormalization":
                for a in cloned.attribute:
                    if a.name == "stash_type":
                        ln_stash = int(a.i)
            for oi, out in enumerate(node.output):
                if not out:
                    continue
                live_name[out] = out
                odt = orig_dtypes.get(out, TensorProto.FLOAT)
                if op == "LayerNormalization" and oi >= 1:
                    live_dtype[out] = ln_stash
                else:
                    live_dtype[out] = exec_dt if odt in (TensorProto.FLOAT, TensorProto.FLOAT16) else odt
            arith_counts[ELEM_NAMES[exec_dt]] += 1
            op_manifest.append({
                "name": node.name,
                "op_type": op,
                "group": grp,
                "activation_compute_dtype": ELEM_NAMES[exec_dt],
                "weight_storage_dtype": (
                    "int8" if (len(node.input) > 1 and init_reason.get(node.input[1]) == "int8_weight_only_storage")
                    else "float16" if (len(node.input) > 1 and init_reason.get(node.input[1]) == "fp16_weight_storage")
                    else "float32" if (len(node.input) > 1 and node.input[1] in init_map)
                    else "n/a"
                ),
                "exclusion_lists_hit": excl_hit,
            })
        else:
            cloned = onnx.NodeProto()
            cloned.CopyFrom(node)
            for idx, inp in enumerate(node.input):
                if not inp:
                    continue
                cur_dt = _safe_input_dt(inp)
                if cur_dt == TensorProto.FLOAT16 and op not in {"Identity"}:
                    cloned.input[idx] = get_casted(inp, TensorProto.FLOAT)
                else:
                    cloned.input[idx] = live_name.get(inp, inp)
            new_nodes.append(cloned)
            in0_dt = _safe_input_dt(node.input[0]) if node.input else TensorProto.UNDEFINED
            for out in node.output:
                live_name[out] = out
                if op == "Identity" and in0_dt != TensorProto.UNDEFINED:
                    live_dtype[out] = in0_dt
                else:
                    live_dtype[out] = orig_dtypes.get(out, TensorProto.UNDEFINED)
            arith_counts["fp32_or_nonfloat_other"] += 1

    # Step 3: Preserve original graph output dtypes (keep IO strictly FP32/INT64/etc.) without SSA cycles
    for out in graph.output:
        want_dt = int(out.type.tensor_type.elem_type) if out.type.HasField("tensor_type") else TensorProto.FLOAT
        cur_dt = live_dtype.get(out.name, want_dt)
        if want_dt in (TensorProto.FLOAT, TensorProto.FLOAT16) and cur_dt != want_dt:
            cur_nm = live_name.get(out.name, out.name)
            if cur_nm == out.name:
                pre_nm = f"{out.name}__pre_io_cast"
                # Rename producer output and any downstream internal consumer references to pre_nm
                for nd in new_nodes:
                    for oi, o_n in enumerate(nd.output):
                        if o_n == out.name:
                            nd.output[oi] = pre_nm
                    for ii, i_n in enumerate(nd.input):
                        if i_n == out.name:
                            nd.input[ii] = pre_nm
                cur_nm = pre_nm
            new_nodes.append(helper.make_node("Cast", [cur_nm], [out.name], to=want_dt, name=f"OutCast_{out.name}"))
            live_name[out.name] = out.name
            live_dtype[out.name] = want_dt

    # Clear stale value_info so onnx.checker recomputes exact types cleanly
    del graph.value_info[:]
    del graph.node[:]
    graph.node.extend(new_nodes)

    dst_path.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(model, str(dst_path))

    # Re-verify quantized initializer preservation when applicable
    q_preserved = True
    q_issues: list[str] = []
    if cfg.preserve_quantized_initializers and orig_q_snap["quantized_weight_count"] > 0:
        after_q = snapshot_quantized_semantics(dst_path)
        q_preserved, q_issues = verify_quantized_semantics_preserved(orig_q_snap, after_q)

    summary = {
        "config": cfg.to_dict(),
        "path": str(dst_path),
        "bytes": dst_path.stat().st_size,
        "sha256": sha256_file(dst_path),
        "model_kind": model_kind,
        "initializer_counts": {
            "int8_weight_only": int8_count,
            "fp16_storage": fp16_w_count,
            "fp32_storage": fp32_w_count,
            "preserved_upstream_quantized": kept_q_count,
        },
        "operator_arith_counts": dict(sorted(arith_counts.items())),
        "upstream_quant_semantics_preserved": q_preserved,
        "upstream_quant_issues": q_issues,
        "precision_manifest_path": str(manifest_out_path) if manifest_out_path else None,
    }

    if manifest_out_path is not None:
        manifest_out_path.parent.mkdir(parents=True, exist_ok=True)
        full_manifest = {
            **summary,
            "tensors": tensor_manifest,
            "operators": op_manifest,
        }
        manifest_out_path.write_text(json.dumps(full_manifest, indent=2), encoding="utf-8")

    return summary
