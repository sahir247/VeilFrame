# PR 47 · VeilFrame 2.3.2 for Android

[Changes and checks](https://github.com/sahir247/VeilFrame/pull/47) · [Release notes](../../RELEASE_NOTES.md) · [Audit ledger](WORKSPACE_INTEGRITY_AUDIT_2026_11.md) · [Remediation matrix](PR47_REMEDIATION_MATRIX.md)

**Android 13 (API 33) is the new minimum.** The source moves from 2.3.1 (231) to 2.3.2 (232), targets API 36 and compiles against API 37. Production APKs target ARM64. Android 8 through 12L cannot install this upgrade.

## Final review areas

| Area | Current behaviour | Regression check |
| --- | --- | --- |
| HTML selection | **Open HTML** selects one HTML, HTM or XHTML file. Missing dependencies trigger Auto, manual or skip. Internet access is decided second. | Check a standalone file, nested stylesheets, a cancelled folder picker and a mixed local/online page. Check that the two prompts never overlap and that preview and export keep the same decision. |
| HTML rendering | Viewer and PDF Studio share the imported document. Files start offline. JavaScript and HTTPS have independent controls. | Test embedded and selected images, an offline script, a blocked request, the PNG confirmation and a missing stylesheet. Switch files after granting HTTPS. Check it starts off again. |
| PDF output | Direct preview and export share A4 or US Letter settings. The limit is 50 pages. PNG and JPEG page files use 8 MiB strips with limits of 72 MP and 10,240 px per edge. WebP uses a whole bitmap capped at 40 MP and 8192 px. | Check different content on consecutive pages, explicit breaks, a 51-page rejection, rotated pages with fractional dimensions, mixed sizes, failed writes and cancellation. Verify that clearing Rotate disables export. |
| QR Studio | Swipe between tabs. ASCII offers Letter and Plain `##`. ASCII Image has Auto and locked manual protection. Default ASCII size is 2048 px. | Drag a slider without changing tabs. Switch from ASCII Image to Letter. Try static WebP and animated files separately. Decode the exported PNG and each animation frame against the original content. |
| Document Scanner | Stable readings submit immediately. Otherwise the decision window is 250 ms. Explicit poor focus or exposure prompts a retry. Capture and processing take additional time. | Check fine print, torch changes, zoom, double taps and Back. Rotate in both directions, hold to compare and switch pages during optional Deep Unblur. A failed edit must leave the last successful render intact. |
| Video and Motion Lab | Trim pauses the workspace player even during buffering. Dismissing the tool leaves playback paused. Motion Lab offers source and result playback. | Listen for overlapping audio. Seek to the beginning, background and resume, cancel a slow import, then double-tap Save. Verify source replacement and audio timing. |
| Sensor-noise processing | VeilNet uses a 1024 px Vulkan core and 32 px halo. A GPU failure can retry on CPU with a core of at most 480 px. A native CPU fallback should run once. | Check initialization failure, a software Vulkan adapter, cancellation and low memory. A skipped neural pass must be reported. Attribution can still succeed. |

See the [runtime and preview audit](PR47_DEEP_AUDIT_2026_12_28.md) and [later runtime and UI findings](FULL_SCALE_RUNTIME_UI_UX_AUDIT_2026_12_28.md). The HTML-only picker and PNG save prompt landed in [cbb7c1a](https://github.com/sahir247/VeilFrame/commit/cbb7c1a2c73da38b7a1f563d3d47c1e051e9dae2) and [7ebfc87](https://github.com/sahir247/VeilFrame/commit/7ebfc874b771797b65ef26bf22a0df6f3a3b18ee). [Folder lookup](https://github.com/sahir247/VeilFrame/commit/0e68d658cee7b12b7366c529d4fdbd680f140380), [prompt ordering](https://github.com/sahir247/VeilFrame/commit/ed966cc0d07e703ab4d71ebba372d3df778f5b81) and [PDF export choices](https://github.com/sahir247/VeilFrame/commit/49b4bea0ff61db6ca8dc1c80d741372cc110fefd) followed.

## Summary of Changes Since `main` (`1645a94`)

### 1. Predictive Back Navigation Redesign (`feat(nav)`)
- Replaced legacy crossfade/scale transitions with solid, stationary, opaque stacked-sheet edge-reveal navigation in `PredictiveBackCoordinator`, `NavigationMotionController`, `MainNavigationController`, `BackActionResolver`, `NavigationTransitionSession`, and `WorkspaceSurfaceRenderer`.
- Restored opaque themed workspace backgrounds across layouts so underlying toolbars, text, and cards cannot bleed through during gestures.
- Shared horizontal displacement + directional clip contract across preview, cancel, and commit; camera/video surfaces fall back cleanly to ordinary back transitions rather than miscompositing; exit-confirmation prompts normalize preview state first.
- Added `PredictiveBackDeviceTest` hardware `PixelCopy` instrumentation verification covering both standard animation scale (`1.0`) and CI reduced-motion (`disable-animations: true`).

### 2. Motion Lab Streaming Timing, Unbypassable Disk Budget & Dynamic UI
- **Streaming Timing Plan (`MotionLabTimingContract`):** Replaced eager multi-million-element `ArrayList<List<Double>>` and boxed `Long` allocations inside `plan()` with `AbstractList`-backed `VfrStreamingFractionMatrix`, `CfrStreamingFractionMatrix`, and `LazyVfrPresentationList` views plus `forEachPairFraction` / `requiresArbitraryTimestep()`, supporting plans up to `MAX_DURATION_S = 21_600` (6h) / `MAX_FRAMES = 500_000` without allocating an entry per output frame.
- **Unbypassable Upfront Storage Gate (`MotionLabDiskBudget`, `MotionLabController`, `VeilFrameProcessingService`):** Estimates target bitrate, encoded track size, audio mux coexistence, and optional input cache staging (`estimateJobWorkspaceBytes`), enforcing `requireUpfrontJobFit` (`free >= estimated + 256 MiB`) before launching or executing jobs—even when the user checks "Do not show again" on the `> 30s` duration warning (`WARN_DURATION_S = 30`).
- **Native Zero-Copy Pipe & Hardware Encode:** Direct `ByteBuffer` JNI transport (`MotionLabRawFramePipe`), proportional `1920px` long-edge cap for both RIFE and Optical Flow, VFR-preserving muxing (`MotionLabVfrMux`), and `MediaCodec` AVC hardware encoding (`MotionLabHardwareEncoder`) with software fallback.
- **UI & Cadence Decoupling:** Target rate selection (`MotionLabCadencePlanner`: dynamic CFR target / 2x / 4x capped at 120 fps, VFR aware) stays independent of method switches; progress UI sits above the run/cancel button with cancellation confirmation and single Result card.

### 3. Security, Privacy & Model Integrity Hardening
- **Signed Update Manifest Enforcement (`AppUpdateManager`):** Raw `update.json` manifest parsing now rejects both `ManifestSignatureStatus.Absent` and `ManifestSignatureStatus.Invalid`, requiring `ManifestSignatureStatus.Valid` (`shouldAcceptManifestSignatureStatus`).
- **PRNU Sanitization (`VideoStudio` / `Prnu`):** Routed video sanitization through hardware `MediaCodec` + C++ YUV420 temporal noise rather than CPU `libx264` software transcode.
- **Markdown, HTML-to-PDF & Intake Hardening:** HTML-entity-aware Markdown sanitization prior to WebView script/URL stripping; HTML-to-PDF SSRF restrictions; bounded XML parsing; eliminated raw notification trampoline leaks and commit-pinned matting model weights (`@10481d0a`) rather than floating `main`.
- **Licensing Hygiene:** Replaced extracted GDI+ lookup table with an analytical clean-room curve.

### 4. Media, Camera, PDF & Office Integrity
- **Image Studio & Large Photo Export:** All 8 EXIF orientations are normalized cleanly at import/transform; 48–108 MP exports stream in bounded bands via `StreamingJpeg`, `StreamingPng`, BMP, and Deflate `StreamingTiff` (`media.compression`), cleanly refusing non-streamable large formats rather than OOMing or silently saving previews.
- **PII detection** uses bounded tiles and reports partial coverage. The document camera uses `CAPTURE_MODE_MINIMIZE_LATENCY`, JPEG quality 100 and the existing 4:3, 4400×3300 resolution target. Live 256×256 segmentation still uses a bounded 640×480 analysis stream.
  - Two settled preview results within the last 200 ms allow immediate submission. Otherwise the scanner watches focus, lens motion and exposure for up to 250 ms from the tap. The ring animates through capture and page insertion. If the camera is still unsettled, the shutter unlocks and prompts for refocus or more light. A fresh tap is required. Fixed-focus lenses skip autofocus checks and LEGACY cameras may omit state values. Explicit failures still block capture.
  - Check bright light, dim light, tap-to-focus, zoom and rapid double taps. Confirm fine print remains legible and closing during adjustment adds no page. Run `adb logcat -s VeilFrame.DocScanner:D` to compare time from tap to submission (`meteringMs`), capture start callback (`tapToStartMs`), image delivery (`tapToImageMs`) and page insertion (`totalMs`). The 250 ms limit applies only to the metering decision. Camera hardware and image processing take additional time.
- **PDF & Office Rendering:** Mixed Base14 / contextual embedded font shaping, overlapping CMYK transparency groups, complex widget appearances (`PdfWidgetAppearance`), bundled SIL/Apache metric-compatible fonts (`Carlito`, `Caladea`, `Liberation Sans`), inherited PowerPoint styles (`PptxInheritedStyle`), SmartArt adaptive rule solver, uncached XLSX formula tolerance, and `JPEGFactory` PPTX PDF export.
  - *Honest parity note:* PowerPoint rendering remains a bounded subset; earlier phase-23/27 captures against Microsoft PowerPoint 16.0 showed remaining pixel deltas (e.g., ~4.30% and ~6.82% on the reference deck).

### 5. UI and runtime

The Compose screens share responsive controls. Scanner Back handling, touch targets, semantic labels and narrow layouts received follow-up fixes. Runtime updates bound document image decoding, reduce repeated photo and video allocations, defer Office font loading, and cache HTML network inspection. The active Android dependencies are listed in the [build matrix](../guides/runtime-optimization-and-dependency-matrix.md).

### 6. CI Workflow Updates (`.github/workflows/build-opencv-sdk.yml`)
- Updated `reactivecircus/android-emulator-runner@v2` from `api-level: 30` to `api-level: 33` to match `minSdk = 33`.
- Added `com.veilframe.app.navigation` to the `connectedDebugAndroidTest` instrumentation package filter so `PredictiveBackDeviceTest` runs in CI.

---

## Focused checks on 28 December 2026

- A local Kotlin harness compiled the HTML viewer and PDF input panel using Android APIs and stand-ins for surrounding app UI. Twenty-seven HTML, network policy, PDF and input-state checks passed with the original 4,854,193-byte QR gallery present. Six separate Robolectric checks on API 33 and 34 covered the picker and file providers, including nested files and duplicate names. Both QR galleries required no file or internet prompt in the static scan. Ten release-asset contract tests and the CV governance script passed separately.
- Chromium exercised the original gallery offline and printed three A4 pages. The follow-up gallery exposed seven 2048 px PNGs. ZXing and WeChat returned the project URL from all seven at full resolution. At 128 px, the ⅓ image sample failed in ZXing. The Kotlin image helper recovered all seven PNG files byte-for-byte.
- The [Android HTML rendering tests](../../android/app/src/androidTest/java/com/veilframe/app/pdf/operations/HtmlRenderingDeviceTest.kt) cover distinct page content, disabled scripts, blocked requests, explicit omissions and excessive page counts. The [prompt test](../../android/app/src/androidTest/java/com/veilframe/app/pdf/operations/HtmlFileSetupDeviceTest.kt) checks the default option and file-before-internet ordering. Desktop Chromium and local Kotlin checks do not establish Android WebView or physical-camera behaviour.

## Earlier build and hardware evidence

The figures below were recorded before the later QR, viewer, runtime and scanner commits. Keep them as historical evidence. Use the checks and device results for the revision being reviewed to decide readiness.

### Clean Local Build, Lint, Governance & JVM Suite
- **`.\gradlew.bat clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon`:**
  - **UNIT TEST VERIFIED:** `2,054` total unit tests across `265` suites — `0` failures, `0` errors, `1` skipped (`MotionLabSequenceVerifierTest#sequenceCannotSubstituteSymlinkForOwnedFrame`, Windows symlink privilege skip).
  - **CODE VERIFIED (`:app:lintDebug`):** `0` errors, `1,162` warnings.
  - **CODE VERIFIED (`android/scripts/check_cv_governance.sh`):** `PASS`.
  - **BUILD VERIFIED:** `:app:assembleDebug` and `:app:assembleDebugAndroidTest` succeeded.

### Physical Device Instrumentation (`CPH2767`, Android API 37, `arm64-v8a`)
- **`PredictiveBackDeviceTest`** (`1/1` passed under normal `animator_duration_scale = 1.0`, and `1/1` passed under simulated CI `animator_duration_scale = 0`, restored to `1.0`).
- **`QuickFileIntakeOnDeviceTest`:** `8/8` passed.
- **`MotionLabRawFramePipeDeviceTest`:** `13/13` passed.
- **`MotionFlowReuseDeviceTest`:** `3/3` passed.
- **`MotionLabRealVideoEndToEndDeviceTest`:** `2/2` passed (real 1080p audio MP4 RIFE + hardware AVC encode, and real 4K optical-flow 1920px cap).
- **`VeilFrameProcessingServiceTest`:** `1/1` passed.
- **Logcat (`-b crash`, `AndroidRuntime:E`, `DEBUG:E`, `libc:F`):** `0` fatal crashes or runtime errors observed across all runs.

---

## Pre-merge and release checklist

- [ ] Review [checks for the current PR revision](https://github.com/sahir247/VeilFrame/pull/47/checks). Check the Android ARM64 job, custom OpenCV SDK build and connected tests, dependency compatibility, the release pipeline and aggregate CodeQL separately. Skipped or superseded work supplies no passing result.
- [ ] Exercise the hardware checks above and record the build revision, device, API and test results. The emulator cannot establish physical focus, Vulkan throughput or thermal behaviour.
- [ ] Verify provenance and distribution terms for `Deblurring_0209_BCHW.tflite` before publishing. The [asset commit](https://github.com/sahir247/VeilFrame/commit/c9118af8c749423258e12b6d6a96c44702fd6557) records inclusion. The checked-in notices do not identify its source or terms.
- [ ] Verify the signed ARM64 package, optional downloads, upgrade from the last release, signed manifest and checksums. The checked-in [update manifest](../../android/update.json) remains on signed 2.3.1 until release automation publishes the successor.
