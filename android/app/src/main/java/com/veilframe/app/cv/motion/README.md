# Motion Lab on Android

## Version 2.3.2

[MotionLabController](../../media/MotionLabController.kt) owns selection, off-main-thread inspection, source and output playback, cancellation and saving. Interpolation uses RIFE v4 or OpenCV optical flow. Target FPS and 2× or 4× cadence are independent of the backend.

- [Geometry](MotionLabSourceGeometry.kt) applies orientation, a 1920 px long-edge cap and encoder padding before the [storage estimate](MotionLabDiskBudget.kt).
- [Timing](MotionLabTimingContract.kt) streams interpolation fractions. [VFR muxing](MotionLabVfrMux.kt) preserves presentation timing. [Hardware encoding](MotionLabHardwareEncoder.kt) uses MediaCodec when available.
- [FrameSynthesizer](FrameSynthesizer.kt) uses [FlowEstimator](FlowEstimator.kt) and [FlowConsistency](FlowConsistency.kt) for optical flow and occlusion handling. `FlowInterpolator` and `MotionDetector` remain separate helpers.
- Preview plays the source or generated file. Frame synthesis runs during processing. Saving publishes the reviewed output to MediaStore.

## Contract Before Additional Wiring (Non-Negotiable)

1. Submit through `CvRuntime.engine` on the **VIDEO lane** with memory
   estimates (`CvRuntime.estimateBytes`) and a watchdog timeout.
2. Per-frame callers must use `ctx.ensureActive()` checkpoints and honor
   `ThermalGovernor` (skip frames when throttled, stop when critical).
3. Instrumented golden tests on arm64 + x86_64 (extend `CvNativeSubsystemTest`)
   and telemetry visible in `cv_runs.jsonl`.
4. Frame budgets: flow estimation ≤ 40 ms/frame at 480p working resolution on
   a mid-tier device; synthesis runs offline (export), never in preview.
