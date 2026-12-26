#!/usr/bin/env python3
"""Fix hardcoded Crop1 ends=[447, 447] in upstream WeChatQRCode sr_2026april.onnx.

Upstream `opencv/opencv_contribution` exported `sr_2026april.onnx` with static
`Crop1_ends22 = [447, 447]` matching only 224x224 inputs. Whenever
WeChatQRCode feeds a smaller QR crop (e.g. 68x68 -> upsample/rec 135x135 vs
nearest 136x136), Slice emits clamping warnings or shape mismatches.

This script preserves 100% of original weights and replaces `Crop1_ends22`
with `Shape(upsample/rec)[2:4]`, matching Caffe `Crop` dynamic semantics.
"""

from __future__ import annotations

import hashlib
import sys
from pathlib import Path

import onnx
from onnx import TensorProto, helper

UPSTREAM_SR_SHA256 = "125ab273d59717c5bf4c5dfb674aa9630d3df42e05b99d2d6fa5ffea32fe34f6"


def main(src_path: Path, dst_path: Path) -> None:
    raw = src_path.read_bytes()
    actual = hashlib.sha256(raw).hexdigest()
    if actual != UPSTREAM_SR_SHA256:
        raise SystemExit(f"Unexpected upstream SR SHA-256: {actual} (expected {UPSTREAM_SR_SHA256})")

    model = onnx.load(str(src_path))
    init_names = {t.name for t in model.graph.initializer}
    keep_inputs = [i for i in model.graph.input if i.name not in init_names]
    del model.graph.input[:]
    model.graph.input.extend(keep_inputs)

    model.graph.input[0].type.tensor_type.shape.dim[2].dim_param = "H"
    model.graph.input[0].type.tensor_type.shape.dim[3].dim_param = "W"
    model.graph.output[0].type.tensor_type.shape.dim[2].dim_param = "Ho"
    model.graph.output[0].type.tensor_type.shape.dim[3].dim_param = "Wo"
    del model.graph.value_info[:]

    for t in list(model.graph.initializer):
        if t.name == "Crop1_ends22":
            model.graph.initializer.remove(t)

    model.graph.initializer.extend([
        helper.make_tensor("dyn_idx_2", TensorProto.INT64, [1], [2]),
        helper.make_tensor("dyn_idx_4", TensorProto.INT64, [1], [4]),
    ])
    sh_node = helper.make_node("Shape", ["upsample/rec"], ["rec_shape"], name="dyn_rec_shape")
    sl_node = helper.make_node(
        "Slice", ["rec_shape", "dyn_idx_2", "dyn_idx_4"], ["dyn_crop_ends"], name="dyn_crop_ends_slice"
    )
    idx = next(i for i, n in enumerate(model.graph.node) if n.op_type == "Slice" and "Crop1" in n.name)
    model.graph.node[idx].input[2] = "dyn_crop_ends"
    model.graph.node.insert(idx, sl_node)
    model.graph.node.insert(idx, sh_node)

    onnx.checker.check_model(model)
    dst_path.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(model, str(dst_path))
    out_raw = dst_path.read_bytes()
    print(f"Wrote {dst_path} ({len(out_raw)} bytes, sha256={hashlib.sha256(out_raw).hexdigest()})")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(f"Usage: {sys.argv[0]} <sr_2026april.onnx> <sr_2026april_dynamic.onnx>")
    main(Path(sys.argv[1]), Path(sys.argv[2]))
