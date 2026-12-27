# PR #47: VeilFrame v2.3.2 — Workspace Integrity, Streaming Motion Lab, Opaque Edge-Reveal Navigation, PDF/Office & Security Hardening

> **Suggested PR Title:** `feat(android): harden workspace integrity, predictive back edge-reveal, streaming Motion Lab, security & v2.3.2 (minSdk 33)`

## ⚠️ Breaking Change: Minimum Android Version Raised to API 33 (Android 13+)

- **`minSdk` raised from `26` (Android 8.0) to `33` (Android 13)** (`targetSdk = 36`).
- **App version bumped:** `versionCode` `231 -> 232`, `versionName` `"2.3.1" -> "2.3.2"` (`android/app/build.gradle.kts`, `README.md`, `RELEASE_NOTES.md`).
- Devices on Android 8–12 (API 26–32) can no longer install upgrades from v2.3.2 onward.
- Ed25519 manifest verification now uses the platform `java.security` `Ed25519` provider natively available on API 33+, removing legacy `< 33` compatibility shims.

---

## Summary of Changes Since `main` (`1645a94`)

### 1. Predictive Back Navigation Redesign (`feat(nav)`)
- Replaced legacy crossfade/scale transitions with solid, stationary, opaque stacked-sheet edge-reveal navigation in `PredictiveBackCoordinator`, `NavigationMotionController`, `MainNavigationController`, `BackActionResolver`, `NavigationTransitionSession`, and `WorkspaceSurfaceRenderer`.
- Restored opaque themed workspace backgrounds across layouts so underlying toolbars, text, and cards cannot bleed through during gestures.
- Shared horizontal displacement + directional clip contract across preview, cancel, and commit; camera/video surfaces fall back cleanly to ordinary back transitions rather than miscompositing; exit-confirmation prompts normalize preview state first.
- Added `PredictiveBackDeviceTest` hardware `PixelCopy` instrumentation verification covering both standard animation scale (`1.0`) and CI reduced-motion (`disable-animations: true`).

### 2. Motion Lab Streaming Timing, Unbypassable Disk Budget & Dynamic UI
- **Streaming Timing Plan (`MotionLabTimingContract`):** Replaced eager multi-million-element `ArrayList<List<Double>>` and boxed `Long` allocations inside `plan()` with `AbstractList`-backed `VfrStreamingFractionMatrix`, `CfrStreamingFractionMatrix`, and `LazyVfrPresentationList` views plus `forEachPairFraction` / `requiresArbitraryTimestep()`, supporting uncapped duration up to `MAX_DURATION_S = 21_600` (6h) / `MAX_FRAMES = 500_000` without OOM.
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

### 5. Architecture Modularization & Lint Hygiene
- Refactored monolithic UI/domain files behind their facades:
  - `MainActivity.kt`: `543` lines (previously `2,014`)
  - `MainNavigationController.kt`: `949` lines (previously `1,343`)
  - `OfficeConverter.kt`: `227` lines (previously `3,319`)
  - `QrStudioController.kt`: `589` lines (previously `3,104`; dead `QrStudioFragment` removed)
  - `VideoStudioController.kt`: `883` lines (previously `3,086`)
- Extracted hardcoded XML strings, resolved structural/KTX/resource lint issues, reducing `:app:lintDebug` to **0 errors / 1,162 warnings** (down from ~3,799).

### 6. CI Workflow Updates (`.github/workflows/build-opencv-sdk.yml`)
- Updated `reactivecircus/android-emulator-runner@v2` from `api-level: 30` to `api-level: 33` to match `minSdk = 33`.
- Added `com.veilframe.app.navigation` to the `connectedDebugAndroidTest` instrumentation package filter so `PredictiveBackDeviceTest` runs in CI.

---

## Verification Evidence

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

## Pre-Merge & Release Checklist
- **Remote CI:** Remote GitHub Actions workflows (`ci.yml`, `build-opencv-sdk.yml`) must pass on the pushed final commit SHA before merging PR #47 (`NOT VERIFIED` locally until pushed and observed).
- **Release Signing (`android/update.json`):** `android/update.json` remains cryptographically signed for `2.3.1` (`231`); do not hand-edit without `UPDATE_SIGNING_ED25519_PRIVATE_KEY_B64` (re-signed automatically when releasing `v2.3.2`). Note model downloads (`RifeModelRegistry`, `RembgModel`) remain intentionally pinned to `@v2.3.1` artifacts.
