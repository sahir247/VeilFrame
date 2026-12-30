"""ONNX Runtime profiling, CPU/CUDA provider placement auditing, VRAM/RAM & latency telemetry."""

from __future__ import annotations

import json
import statistics
import subprocess
import time
from collections import Counter
from pathlib import Path
from typing import Any, Callable

import numpy as np
import onnxruntime as ort
import psutil
import torch


def query_nvidia_smi_used_mib() -> float | None:
    try:
        res = subprocess.run(
            ["nvidia-smi", "--query-gpu=memory.used", "--format=csv,noheader,nounits"],
            capture_output=True,
            text=True,
            timeout=5,
        )
        if res.returncode == 0 and res.stdout.strip():
            return float(res.stdout.strip().splitlines()[0].strip())
    except Exception:
        return None
    return None


def parse_ort_profile_json(profile_path: Path) -> dict[str, Any]:
    """Parse ONNX Runtime trace JSON into exact EP placement counts and CPU fallback ops."""
    if not profile_path.is_file():
        return {"error": f"Profile file missing: {profile_path}"}
    events = json.loads(profile_path.read_text(encoding="utf-8"))
    if not isinstance(events, list):
        return {"error": "Unexpected ORT profile JSON format"}

    ep_counts: Counter[str] = Counter()
    cpu_fallback_ops: Counter[str] = Counter()
    cuda_ops: Counter[str] = Counter()
    memcpy_nodes = 0
    total_dur_us = 0.0
    cuda_dur_us = 0.0
    cpu_dur_us = 0.0

    for ev in events:
        if ev.get("cat") != "Node":
            continue
        args = ev.get("args", {})
        provider = str(args.get("provider", "UNKNOWN"))
        op_name = str(args.get("op_name", "UNKNOWN"))
        dur = float(ev.get("dur", 0.0))
        ep_counts[provider] += 1
        total_dur_us += dur
        if "Memcpy" in op_name:
            memcpy_nodes += 1
        if provider == "CUDAExecutionProvider":
            cuda_ops[op_name] += 1
            cuda_dur_us += dur
        elif provider == "CPUExecutionProvider":
            cpu_fallback_ops[op_name] += 1
            cpu_dur_us += dur

    total_nodes = sum(ep_counts.values())
    cuda_nodes = ep_counts.get("CUDAExecutionProvider", 0)
    cpu_nodes = ep_counts.get("CPUExecutionProvider", 0)
    cuda_node_pct = (100.0 * cuda_nodes / float(total_nodes)) if total_nodes > 0 else 0.0
    cuda_time_pct = (100.0 * cuda_dur_us / float(total_dur_us)) if total_dur_us > 0 else 0.0

    return {
        "profile_json": str(profile_path),
        "total_kernel_events": total_nodes,
        "provider_counts": dict(sorted(ep_counts.items())),
        "cuda_node_events": cuda_nodes,
        "cpu_node_events": cpu_nodes,
        "memcpy_node_events": memcpy_nodes,
        "cuda_node_pct": round(cuda_node_pct, 2),
        "cuda_time_pct": round(cuda_time_pct, 2),
        "cpu_time_ms": round(cpu_dur_us / 1000.0, 3),
        "cuda_time_ms": round(cuda_dur_us / 1000.0, 3),
        "top_cpu_fallback_ops": dict(cpu_fallback_ops.most_common(12)),
        "top_cuda_ops": dict(cuda_ops.most_common(12)),
    }


def profile_onnx_session(
    model_path: Path,
    feed: dict[str, np.ndarray],
    providers: list[str],
    profile_dir: Path,
    tag: str,
    warmup_runs: int = 2,
    timed_runs: int = 8,
) -> dict[str, Any]:
    """Create a profiled ORT session, measure warm-up/median/P95/VRAM/RAM and exact CUDA placement."""
    profile_dir.mkdir(parents=True, exist_ok=True)
    prof_prefix = str(profile_dir / f"ort_{tag}")

    opts = ort.SessionOptions()
    opts.log_severity_level = 3
    opts.enable_profiling = True
    opts.profile_file_prefix = prof_prefix

    vram_before = query_nvidia_smi_used_mib()
    if torch.cuda.is_available():
        torch.cuda.reset_peak_memory_stats()
    proc = psutil.Process()
    rss_before = proc.memory_info().rss / (1024 * 1024)

    sess = ort.InferenceSession(str(model_path), sess_options=opts, providers=providers)
    active_providers = sess.get_providers()
    out_names = [o.name for o in sess.get_outputs()]

    # Warm-up
    warmup_ms_list: list[float] = []
    for _ in range(max(1, warmup_runs)):
        t0 = time.perf_counter()
        outs = sess.run(out_names, feed)
        warmup_ms_list.append((time.perf_counter() - t0) * 1000.0)

    # Check output finiteness during profiling
    all_finite = True
    for o in outs:
        arr = np.asarray(o)
        if np.issubdtype(arr.dtype, np.floating) and not np.isfinite(arr).all():
            all_finite = False

    # Timed steady-state runs
    lat_ms: list[float] = []
    peak_rss = max(rss_before, proc.memory_info().rss / (1024 * 1024))
    peak_vram = query_nvidia_smi_used_mib()
    for _ in range(max(1, timed_runs)):
        t0 = time.perf_counter()
        sess.run(out_names, feed)
        lat_ms.append((time.perf_counter() - t0) * 1000.0)
        peak_rss = max(peak_rss, proc.memory_info().rss / (1024 * 1024))
        cur_vram = query_nvidia_smi_used_mib()
        if cur_vram is not None:
            peak_vram = cur_vram if peak_vram is None else max(peak_vram, cur_vram)

    prof_file = Path(sess.end_profiling())
    ep_report = parse_ort_profile_json(prof_file)
    # Remove giant trace JSON after parsing to keep scratch tidy? No, keep compact summary & path!
    torch_peak_vram = (torch.cuda.max_memory_allocated() / (1024 * 1024)) if torch.cuda.is_available() else None

    return {
        "model": str(model_path),
        "bytes": model_path.stat().st_size,
        "requested_providers": providers,
        "active_providers": active_providers,
        "outputs_finite": all_finite,
        "warmup_ms": round(warmup_ms_list[0], 3),
        "median_ms": round(float(statistics.median(lat_ms)), 3),
        "mean_ms": round(float(statistics.mean(lat_ms)), 3),
        "p95_ms": round(float(np.percentile(lat_ms, 95)), 3),
        "peak_rss_mib": round(peak_rss, 2),
        "rss_delta_mib": round(max(0.0, peak_rss - rss_before), 2),
        "nvidia_smi_vram_before_mib": round(vram_before, 1) if vram_before is not None else None,
        "nvidia_smi_peak_vram_mib": round(peak_vram, 1) if peak_vram is not None else None,
        "nvidia_smi_vram_delta_mib": round(peak_vram - vram_before, 1) if (peak_vram is not None and vram_before is not None) else None,
        "torch_cuda_peak_alloc_mib": round(torch_peak_vram, 2) if torch_peak_vram is not None else None,
        "ort_profile": ep_report,
    }


def summarize_latencies(lat_ms: list[float], warmup_ms: float | None = None) -> dict[str, Any]:
    if not lat_ms:
        return {"warmup_ms": warmup_ms, "median_ms": None, "mean_ms": None, "p95_ms": None, "count": 0}
    return {
        "warmup_ms": round(warmup_ms, 2) if warmup_ms is not None else None,
        "median_ms": round(float(statistics.median(lat_ms)), 2),
        "mean_ms": round(float(statistics.mean(lat_ms)), 2),
        "p95_ms": round(float(np.percentile(lat_ms, 95)), 2),
        "count": len(lat_ms),
    }


def measure_fn_with_memory(fn: Callable[[], Any]) -> tuple[Any, float, float, float | None]:
    """Run `fn()` and return `(result, elapsed_ms, peak_rss_mib, cur_vram_mib)`."""
    proc = psutil.Process()
    t0 = time.perf_counter()
    res = fn()
    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    rss = proc.memory_info().rss / (1024 * 1024)
    vram = query_nvidia_smi_used_mib()
    return res, elapsed_ms, rss, vram
