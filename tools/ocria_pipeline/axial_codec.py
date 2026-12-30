"""Deployable binary codecs for OCRia-nano-1.5 AxialGridHead (`TNET`, `TN16`, `TNMX`).

Supports exact round-trip serialization, strict bounds validation, SHA-256 verification,
and exact deserialized-precision execution (no optimistic unrounded parameter evaluation):

- `TNET` (original upstream format):
    b"TNET" + u32 LE header_len + UTF-8 JSON + raw little-endian float32 payload.
- `TN16` (uniform FP16 weight storage):
    b"TN16" + u32 LE header_len + UTF-8 JSON + raw little-endian float16 payload.
- `TNMX` (mixed INT8 / FP16 / FP32 container):
    b"TNMX" + u32 LE header_len + UTF-8 JSON manifest + 4-byte-aligned binary payload.
    Each tensor descriptor records exact:
      `name`, `shape`, `storage_dtype` ("int8_per_row" | "float16" | "float32"),
      `compute_dtype` ("float16" | "float32"), `offset`, `byte_len`,
      and optional `scale_offset`/`scale_len` (FP32 per-row scales for `int8_per_row`),
      `zp_offset`/`zp_len` (INT8 per-row zero points, currently symmetric 0 or explicit),
      `quant_axis` (default 0 for Linear `[out, in]`).
"""

from __future__ import annotations

import hashlib
import json
import struct
from pathlib import Path
from typing import Any

import numpy as np
import torch


MAGIC_TNET = b"TNET"
MAGIC_TN16 = b"TN16"
MAGIC_TNMX = b"TNMX"

VALID_STORAGE_DTYPES = {"float32", "float16", "int8_per_row"}
VALID_COMPUTE_DTYPES = {"float32", "float16"}


def _align4(n: int) -> int:
    return (n + 3) & ~3


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 16):
            h.update(chunk)
    return h.hexdigest()


def _prod(shape: list[int] | tuple[int, ...]) -> int:
    p = 1
    for d in shape:
        if d <= 0:
            raise ValueError(f"Invalid tensor dimension in shape {shape}")
        p *= int(d)
    return p


def _dequantize_int8_per_row(
    q: np.ndarray,
    scales: np.ndarray,
    zp: np.ndarray | None,
    axis: int = 0,
) -> np.ndarray:
    qf = q.astype(np.float32)
    bshape = [1] * q.ndim
    bshape[axis] = scales.shape[0]
    if zp is not None:
        qf = qf - zp.astype(np.float32).reshape(bshape)
    return (qf * scales.astype(np.float32).reshape(bshape)).astype(np.float32)


def _quantize_int8_per_row_symmetric(arr: np.ndarray, axis: int = 0) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    if arr.ndim < 2:
        raise ValueError(f"int8_per_row requires ndim>=2, got shape {arr.shape}")
    reduce_axes = tuple(i for i in range(arr.ndim) if i != axis)
    max_abs = np.max(np.abs(arr.astype(np.float32)), axis=reduce_axes)
    scales = np.maximum(max_abs / 127.0, 1e-8).astype(np.float32)
    bshape = [1] * arr.ndim
    bshape[axis] = arr.shape[axis]
    q = np.clip(np.round(arr.astype(np.float32) / scales.reshape(bshape)), -127, 127).astype(np.int8)
    zp = np.zeros(arr.shape[axis], dtype=np.int8)
    return q, scales, zp


def read_axial_archive(path: Path) -> tuple[dict[str, np.ndarray], dict[str, Any], dict[str, dict[str, Any]]]:
    """Read `TNET`, `TN16`, or `TNMX` file strictly into `(tensors_f32, header_meta, precision_map)`.

    Values returned in `tensors_f32` are EXACTLY the decoded representation stored on disk
    (no hidden unrounded FP32 weights). `precision_map[name]` records exact `storage_dtype`,
    `compute_dtype`, `stored_bytes`, and quantization metadata.
    """
    raw = path.read_bytes()
    if len(raw) < 8:
        raise ValueError(f"{path}: truncated header ({len(raw)} bytes)")
    magic = raw[:4]
    hlen = struct.unpack_from("<I", raw, 4)[0]
    if 8 + hlen > len(raw):
        raise ValueError(f"{path}: header length {hlen} exceeds file size {len(raw)}")
    hdr = json.loads(raw[8 : 8 + hlen].decode("utf-8"))
    payload = raw[8 + hlen :]
    payload_len = len(payload)

    tensors_out: dict[str, np.ndarray] = {}
    precision_map: dict[str, dict[str, Any]] = {}

    if magic in (MAGIC_TNET, MAGIC_TN16):
        is_f16 = magic == MAGIC_TN16
        elem_bytes = 2 if is_f16 else 4
        np_dt = "<f2" if is_f16 else "<f4"
        s_dt = "float16" if is_f16 else "float32"
        comp_dt = str(hdr.get("compute_dtype", "float32"))
        if comp_dt not in VALID_COMPUTE_DTYPES:
            raise ValueError(f"{path}: invalid compute_dtype {comp_dt}")
        # Support byte offsets matching upstream load_axial_only (verified in Phase 1).
        # For TN16 created from TNET header, byte_offset is scaled by 2/4 = 0.5!
        for tm in hdr["tensors"]:
            name = str(tm["name"])
            shape = tuple(int(v) for v in tm["shape"])
            numel = _prod(shape)
            raw_off = int(tm["offset"])
            if is_f16 and "f16_offset" not in tm:
                if raw_off % 2 != 0:
                    raise ValueError(f"{path}: unaligned legacy TNET offset {raw_off} for TN16 tensor {name}")
                byte_off = raw_off // 2
            else:
                byte_off = int(tm.get("f16_offset", raw_off))
            byte_len = numel * elem_bytes
            if byte_off < 0 or byte_off + byte_len > payload_len:
                raise ValueError(f"{path}: tensor {name} out of bounds ({byte_off}+{byte_len} > {payload_len})")
            arr = np.frombuffer(payload, dtype=np_dt, count=numel, offset=byte_off).copy().reshape(shape)
            if not np.isfinite(arr).all():
                raise ValueError(f"{path}: non-finite values in tensor {name}")
            arr_f32 = arr.astype(np.float32)
            tensors_out[name] = arr_f32
            precision_map[name] = {
                "shape": list(shape),
                "numel": numel,
                "storage_dtype": s_dt,
                "compute_dtype": comp_dt,
                "stored_bytes": byte_len,
                "quant_scheme": "none",
            }
        hdr["_container_magic"] = magic.decode("ascii")
        hdr["_file_bytes"] = len(raw)
        hdr["_header_bytes"] = 8 + hlen
        hdr["_payload_bytes"] = payload_len
        return tensors_out, hdr, precision_map

    if magic == MAGIC_TNMX:
        for tm in hdr["tensors"]:
            name = str(tm["name"])
            shape = tuple(int(v) for v in tm["shape"])
            numel = _prod(shape)
            s_dt = str(tm["storage_dtype"])
            c_dt = str(tm.get("compute_dtype", "float32"))
            if s_dt not in VALID_STORAGE_DTYPES:
                raise ValueError(f"{path}: unknown storage_dtype {s_dt} for {name}")
            if c_dt not in VALID_COMPUTE_DTYPES:
                raise ValueError(f"{path}: unknown compute_dtype {c_dt} for {name}")
            byte_off = int(tm["offset"])
            byte_len = int(tm["byte_len"])
            if byte_off < 0 or byte_off + byte_len > payload_len:
                raise ValueError(f"{path}: tensor {name} out of bounds ({byte_off}+{byte_len} > {payload_len})")

            if s_dt == "float32":
                if byte_len != numel * 4:
                    raise ValueError(f"{path}: {name} expected {numel*4} f32 bytes, got {byte_len}")
                arr_f32 = np.frombuffer(payload, dtype="<f4", count=numel, offset=byte_off).copy().reshape(shape)
                stored_bytes = byte_len
                q_scheme = "none"
            elif s_dt == "float16":
                if byte_len != numel * 2:
                    raise ValueError(f"{path}: {name} expected {numel*2} f16 bytes, got {byte_len}")
                arr_f16 = np.frombuffer(payload, dtype="<f2", count=numel, offset=byte_off).copy().reshape(shape)
                if not np.isfinite(arr_f16).all():
                    raise ValueError(f"{path}: non-finite fp16 tensor {name}")
                arr_f32 = arr_f16.astype(np.float32)
                stored_bytes = byte_len
                q_scheme = "none"
            else:  # int8_per_row
                if byte_len != numel:
                    raise ValueError(f"{path}: {name} expected {numel} int8 bytes, got {byte_len}")
                axis = int(tm.get("quant_axis", 0))
                n_ch = shape[axis]
                s_off = int(tm["scale_offset"])
                s_len = int(tm["scale_len"])
                if s_len != n_ch * 4 or s_off < 0 or s_off + s_len > payload_len:
                    raise ValueError(f"{path}: {name} invalid scale span ({s_off}+{s_len})")
                q_arr = np.frombuffer(payload, dtype=np.int8, count=numel, offset=byte_off).copy().reshape(shape)
                scales = np.frombuffer(payload, dtype="<f4", count=n_ch, offset=s_off).copy()
                zp_arr: np.ndarray | None = None
                zp_bytes = 0
                if "zp_offset" in tm and tm["zp_len"] > 0:
                    z_off = int(tm["zp_offset"])
                    z_len = int(tm["zp_len"])
                    if z_len != n_ch or z_off < 0 or z_off + z_len > payload_len:
                        raise ValueError(f"{path}: {name} invalid zp span ({z_off}+{z_len})")
                    zp_arr = np.frombuffer(payload, dtype=np.int8, count=n_ch, offset=z_off).copy()
                    zp_bytes = z_len
                if not np.isfinite(scales).all() or np.any(scales <= 0):
                    raise ValueError(f"{path}: {name} invalid scales")
                arr_f32 = _dequantize_int8_per_row(q_arr, scales, zp_arr, axis=axis)
                stored_bytes = byte_len + s_len + zp_bytes
                q_scheme = "symmetric_int8_per_row" if (zp_arr is None or not np.any(zp_arr)) else "asymmetric_int8_per_row"

            if not np.isfinite(arr_f32).all():
                raise ValueError(f"{path}: decoded non-finite values in tensor {name}")
            tensors_out[name] = arr_f32
            precision_map[name] = {
                "shape": list(shape),
                "numel": numel,
                "storage_dtype": s_dt,
                "compute_dtype": c_dt,
                "stored_bytes": stored_bytes,
                "quant_scheme": q_scheme,
            }
        hdr["_container_magic"] = "TNMX"
        hdr["_file_bytes"] = len(raw)
        hdr["_header_bytes"] = 8 + hlen
        hdr["_payload_bytes"] = payload_len
        return tensors_out, hdr, precision_map

    raise ValueError(f"{path}: unsupported axial container magic {magic!r}")


def write_axial_tn16(src_tnet_path: Path, dst_path: Path, compute_dtype: str = "float32") -> dict[str, Any]:
    """Serialize exact `TN16` container with explicit `f16_offset` entries and IEEE FP16 rounding check."""
    if compute_dtype not in VALID_COMPUTE_DTYPES:
        raise ValueError(f"Unsupported compute_dtype: {compute_dtype}")
    tensors, hdr, _ = read_axial_archive(src_tnet_path)
    payload = bytearray()
    out_entries: list[dict[str, Any]] = []
    for tm in hdr["tensors"]:
        name = str(tm["name"])
        arr = tensors[name]
        if float(np.max(np.abs(arr))) > 65000.0:
            raise ValueError(f"{name}: value exceeds FP16 safe range")
        arr_f16 = arr.astype("<f2")
        if not np.isfinite(arr_f16).all():
            raise ValueError(f"{name}: non-finite after FP16 cast")
        off = len(payload)
        payload.extend(arr_f16.tobytes())
        out_entries.append({
            "name": name,
            "shape": [int(v) for v in tm["shape"]],
            "offset": off * 2,  # backwards-compatible TNET byte offset
            "f16_offset": off,
        })
    out_hdr = {
        "cfg": hdr["cfg"],
        "feat_dim": hdr["feat_dim"],
        "compute_dtype": compute_dtype,
        "tensors": out_entries,
    }
    hdr_bytes = json.dumps(out_hdr, separators=(",", ":")).encode("utf-8")
    dst_path.parent.mkdir(parents=True, exist_ok=True)
    dst_path.write_bytes(MAGIC_TN16 + struct.pack("<I", len(hdr_bytes)) + hdr_bytes + bytes(payload))
    return {
        "path": str(dst_path),
        "bytes": dst_path.stat().st_size,
        "sha256": sha256_file(dst_path),
        "format": "TN16",
        "compute_dtype": compute_dtype,
    }


def write_axial_tnmx(
    src_tnet_path: Path,
    dst_path: Path,
    tensor_storage_policy: dict[str, str],
    tensor_compute_policy: dict[str, str] | None = None,
    default_storage: str = "float32",
    default_compute: str = "float32",
) -> dict[str, Any]:
    """Serialize deployable mixed-precision `TNMX` container with exact tensor metadata."""
    tensors, hdr, _ = read_axial_archive(src_tnet_path)
    comp_policy = tensor_compute_policy or {}
    payload = bytearray()
    out_entries: list[dict[str, Any]] = []
    counts = {"float32": 0, "float16": 0, "int8_per_row": 0}
    byte_breakdown = {"header": 0, "float32": 0, "float16": 0, "int8_per_row": 0, "alignment_pad": 0}

    def _pad_to_4() -> None:
        rem = len(payload) % 4
        if rem:
            pad = 4 - rem
            payload.extend(b"\x00" * pad)
            byte_breakdown["alignment_pad"] += pad

    for tm in hdr["tensors"]:
        name = str(tm["name"])
        arr = tensors[name]
        s_dt = tensor_storage_policy.get(name, default_storage)
        c_dt = comp_policy.get(name, default_compute)
        if s_dt not in VALID_STORAGE_DTYPES:
            raise ValueError(f"Invalid storage dtype {s_dt} for {name}")
        if c_dt not in VALID_COMPUTE_DTYPES:
            raise ValueError(f"Invalid compute dtype {c_dt} for {name}")

        if s_dt == "int8_per_row" and arr.ndim < 2:
            raise ValueError(f"Cannot apply int8_per_row to 1D tensor {name}")

        _pad_to_4()
        entry: dict[str, Any] = {
            "name": name,
            "shape": [int(v) for v in arr.shape],
            "storage_dtype": s_dt,
            "compute_dtype": c_dt,
        }

        if s_dt == "float32":
            off = len(payload)
            b = arr.astype("<f4").tobytes()
            payload.extend(b)
            entry["offset"] = off
            entry["byte_len"] = len(b)
            byte_breakdown["float32"] += len(b)
        elif s_dt == "float16":
            if float(np.max(np.abs(arr))) > 65000.0:
                raise ValueError(f"{name}: value exceeds FP16 range")
            arr_f16 = arr.astype("<f2")
            if not np.isfinite(arr_f16).all():
                raise ValueError(f"{name}: non-finite after FP16 cast")
            off = len(payload)
            b = arr_f16.tobytes()
            payload.extend(b)
            entry["offset"] = off
            entry["byte_len"] = len(b)
            byte_breakdown["float16"] += len(b)
        else:  # int8_per_row
            q_arr, scales, zp_arr = _quantize_int8_per_row_symmetric(arr, axis=0)
            off = len(payload)
            qb = q_arr.tobytes()
            payload.extend(qb)
            _pad_to_4()
            s_off = len(payload)
            sb = scales.astype("<f4").tobytes()
            payload.extend(sb)
            z_off = len(payload)
            zb = zp_arr.tobytes()
            payload.extend(zb)
            entry.update({
                "quant_axis": 0,
                "offset": off,
                "byte_len": len(qb),
                "scale_offset": s_off,
                "scale_len": len(sb),
                "zp_offset": z_off,
                "zp_len": len(zb),
            })
            byte_breakdown["int8_per_row"] += len(qb) + len(sb) + len(zb)

        counts[s_dt] += 1
        out_entries.append(entry)

    out_hdr = {
        "format_version": 1,
        "cfg": hdr["cfg"],
        "feat_dim": hdr["feat_dim"],
        "default_compute_dtype": default_compute,
        "tensors": out_entries,
    }
    hdr_bytes = json.dumps(out_hdr, separators=(",", ":")).encode("utf-8")
    # Ensure payload starts 4-byte aligned relative to buffer start if desired (pad header JSON with spaces)
    pad_hdr = (4 - ((8 + len(hdr_bytes)) % 4)) % 4
    if pad_hdr:
        hdr_bytes += b" " * pad_hdr
    byte_breakdown["header"] = 8 + len(hdr_bytes)

    dst_path.parent.mkdir(parents=True, exist_ok=True)
    dst_path.write_bytes(MAGIC_TNMX + struct.pack("<I", len(hdr_bytes)) + hdr_bytes + bytes(payload))
    actual_bytes = dst_path.stat().st_size
    assert actual_bytes == byte_breakdown["header"] + len(payload)
    return {
        "path": str(dst_path),
        "bytes": actual_bytes,
        "sha256": sha256_file(dst_path),
        "format": "TNMX",
        "tensor_counts": counts,
        "byte_breakdown": byte_breakdown,
    }


def apply_axial_compute_dtypes(model: torch.nn.Module, precision_map: dict[str, dict[str, Any]]) -> dict[str, str]:
    """Attach per-module compute dtype metadata matching deserialized `precision_map`.

    When a tensor's `compute_dtype == "float16"`, `AxialGridHead.forward` executes that module
    in simulated/native float16 arithmetic (cast input/weights to float16, run op, keep output dtype),
    otherwise float32 arithmetic.
    """
    module_compute: dict[str, str] = {}
    name_map = {
        "cell_proj": "axial.cell_proj.weight",
        "merge_r": "axial.merge_r.weight",
        "merge_d": "axial.merge_d.weight",
        "hdr": "axial.hdr.weight",
    }
    for mname, _ in model.named_modules():
        if not mname:
            continue
        if mname in name_map:
            tkey = name_map[mname]
        elif mname.startswith("blocks."):
            parts = mname.split(".")
            if len(parts) == 3:
                li, sub = parts[1], parts[2]
                sub_map = {
                    "rn": f"axial.blocks.{li}.rn.weight",
                    "ra_in": f"axial.blocks.{li}.ra.in_proj_weight",
                    "ra_out": f"axial.blocks.{li}.ra.out_proj.weight",
                    "cn": f"axial.blocks.{li}.cn.weight",
                    "ca_in": f"axial.blocks.{li}.ca.in_proj_weight",
                    "ca_out": f"axial.blocks.{li}.ca.out_proj.weight",
                    "fn_norm": f"axial.blocks.{li}.fn.weight",
                    "ff0": f"axial.blocks.{li}.ff.0.weight",
                    "ff2": f"axial.blocks.{li}.ff.2.weight",
                }
                tkey = sub_map.get(sub, "")
            else:
                continue
        else:
            continue
        if tkey in precision_map:
            module_compute[mname] = precision_map[tkey]["compute_dtype"]
    return module_compute
