<p align="center">
  <img src="docs/images/veilframe_release_v232.svg" width="100%" alt="VeilFrame v2.3.2 Release — Android 13+, ARM64-v8a, Build 232" />
</p>

# VeilFrame Release Notes

## v2.3.2 — Android 13 and later

> [!IMPORTANT]
> **Compatibility change:** Android now requires **Android 13 (API 33+)** on **ARM64-v8a**. Android 8–12L cannot install this upgrade. Version `2.3.2` uses build number `232`, targets API `36`, and compiles against API `37`. Switching to selectable launcher icons moves `MAIN/LAUNCHER` onto an `<activity-alias>`, so existing `v2.3.1` home-screen shortcuts may need to be re-pinned once after upgrading.

### Highlights

- **Brand & Icons:** Bone Monolith `VF` identity with 6 selectable launcher icons (`Obsidian` default, `Bone`, `Floating`, `Capsule`, `Leica`, `Mono`) and an automatic light/dark in-app emblem.
- **Video Studio Audio & Mixer:** Range-based audio extraction and multi-track audio mixing with independent video/added-track volume controls and drag placement. Playback speed (`0.5×`–`2×`) applies to source video and audio before mixing so added tracks stay synced.
- **Video Studio Preview:** Opening a tool pauses main preview; Trim owns playback until dismissed; timeline seeks cleanly including `0:00`.
- **QR Studio Controls:** Swipe between tabs while sliders/controls keep drag gestures. Still image pickers filter out videos (static WebP uses still path); animated pickers remain separate.
- **QR ASCII & ASCII Image:** ASCII defaults to **Letter** (or **Plain `##`**) rendered as `2048 px` / `4096 px` images (TXT export removed to prevent broken scans). ASCII Image Auto tries `⅓`, `½`, `½ + 25% tint`, `⅔`, and `⅔ + 40% tint`; manual settings stay locked and leaving clears the source.
- **QR Verification & Timing:** Verification decodes encoded outputs against the payload, preserving exact APNG/MP4 frame durations and rejecting incomplete dual-track animation cycles. Fixed GIF89a LZW late code-size widening in `GifEncoder` (preventing frame corruption past dictionary code `511`), shortened the Animated Export `Anim SVG` button label to `SVG`, enabled full `600`-frame verification at `2048 px` using single-pass FFmpeg decode with bounded `512 MiB` rolling-window fallback (reporting limit/storage rejections as `ExecutionRejected`), and reduced GIF export/verification allocations via reusable `GifEncoder` scratch buffers and unboxed hash tables plus a single-copy native OpenCV alpha check and grayscale Stage 0 decode fast path in `QrRecoveryEngine`.
- **HTML Viewer & PDF Conversion:** Open local `.html`/`.htm`/`.xhtml` files or pasted markup; **Auto** resolves linked files in subfolders (manual selection and offline-only fallback available). Viewer adds Find, zoom, desktop layout, text size, JS toggle, system print, and confirmed PNG saving (`≤ 6 MiB`).
- **HTML Limits & Trust:** Files start offline; Internet is optional per trusted document. Direct PDF export supports A4/Letter portrait/landscape up to `50` pages (`24 MiB` HTML, `64` linked files, `12 MiB` each, `40 MiB` total).
- **Document Scanner:** Submits immediately when focus/exposure are stable (otherwise up to `250 ms` metering). Stabilized live detection (`MaskTemporalFilter` EMA, `RETR_EXTERNAL` + `7×7` morphology, `QuadStabilizer` hysteresis/outlier rejection, raw-sensor orientation analysis, and `OSS-DocumentScanner` multi-channel candidate) pairs with an Auto-Scan focus/same-document latch (`250 ms` dip grace, `1.5 s` haptic cooldown). Captures default to `ORIGINAL` (no silent auto-filtering); Crop adds a `3×` circular corner magnifier loupe. Rebuilt 10-mode filter pipeline adds shadow-flattened illumination normalization, `ENHANCED`, `RECEIPT`, `ID_DOCUMENT`, `WHITEBOARD` (`+38%` marker chroma boost), Magic Color (`+22%` foreground chroma), dark-screen and post-flatten background guards (`Ink Saver` also skips its tone lift off paper), highlight-safe `Sepia`/`Cool`/`Warm` and blue-preserving `Vintage` presets, filter-row scroll fades with auto-scroll and landscape-aware preview sizing, book spread splitting, flash/zoom presets, rename, apply-to-all, rotate left/right, hold to compare, and optional per-page Deep Unblur. Commits only on successful render and waits for all pending edits before export.
- **Dependencies & Security:** Updated Netty buildscript constraints (`4.2.21.Final`), BouncyCastle (`1.87`, fixing 12 CVEs), and Robolectric (`4.18.1`).
- **Verified Save Tickets:** Document, HTML-image, and batch ZIP exports retain indexed retry tickets until readback is verified; unverified saves stay marked unsaved and report why.
- **Motion Lab & VeilNet:** Motion Lab inspects metadata off the UI thread with source/result playback and planned-size storage checks. VeilNet caps CPU tiles, avoids redundant Vulkan→CPU retries, and reports skipped neural passes.
- **PDF & Office:** Rotation previews on thumbnails/viewer; Image to PDF placement preview; PDF to Image supports selected pages, ZIP/individual export, and strip streaming (`8 MiB` strips, `10,240 px` / `72 MP` for PNG/JPEG; `8,192 px` / `40 MP` for WebP). Print Studio offers vector imposition + raster bleed; Lock PDF enforces real AES-128/AES-256 with split user/owner passwords. DOCX adds `Carlito` fonts and improved hanging indents.
- **Image Studio PII:** Explicit confirmation before downgrading solid masks to pixelate/blur, with per-item coverage notes retained across export.
- **Settings & Updater:** Lowered the `Cache limit` connected toggle-row threshold to `280.dp` (with `1.55` weight for `Unlimited`) so all five options align on one row on `360 dp`-class phones. Replaced `JSONObject.quote(...)` with `quoteCanonicalJsonString(...)` (avoiding Android `libcore` `\/` escaping) and switched Ed25519 manifest verification to bundled BouncyCastle `Ed25519Signer`.
- **Models & Updates:** `Deblurring_0209_BCHW.tflite` ships in the APK; optional OCRia-nano `1.5.2` packs live on [`ocria-models-v1.5.2`](https://github.com/sahir247/VeilFrame/releases/tag/ocria-models-v1.5.2). Release automation attaches Lift & Shift and MODNet separately on release builds, queries draft releases by `databaseId` before publishing, and signs the raw `update.json` manifest with Ed25519.

### Distribution

Download published builds from [GitHub Releases](https://github.com/sahir247/VeilFrame/releases). Android `2.3.2` publishes as `VeilFrame-android-arm64-v8a.apk` alongside signed `update.json` and checksums. Desktop, macOS, and Python packaging runs when those sources change; [v2.3.1](https://github.com/sahir247/VeilFrame/releases/tag/v2.3.1) holds earlier installers and the wheel. See [Downloads, Models & Build Guide](docs/guides/MODELS_AND_DOWNLOADS.md) for the live model matrix.

---

## v2.3.1 — November 2026

**VeilNet-Nano neural sensor-noise pass, on-demand SHA-256 verified models, GPL-3.0 compliance & PR #45 hardening.**
Introduced VeilNet-Nano (`17 KB` sliding-tile pass) with geometric/color de-correlation and export status reporting, moved heavy matting/RIFE models to on-demand downloads with pinned SHA-256 checks, improved redaction categorization and native buffer cleanup, and standardized on GPL-3.0. Included the PR #45 maintenance refresh (file-backed PDF/ZIP exports, disk-backed unlock, job-owned FFmpeg cancellation, and native alignment checks — see [Android runtime optimization ledger](docs/audits/ANDROID_RUNTIME_OPTIMIZATION_PLAN_2026_11.md)). Downloads remain on the [v2.3.1 release page](https://github.com/sahir247/VeilFrame/releases/tag/v2.3.1) (API 26+ APK, Windows/Linux/macOS installers, and Python wheel).

---

## Previous Releases

| Version | Date | Summary |
|---|---|---|
| **v2.3.0** | November 2026 | Completed ONNX removal with native Tencent NCNN C++ migration (U^2-Net-P, UltraFace RFB-320, RealSR); added Motion Lab RIFE v4 60 FPS Vulkan synthesis, multi-modal photo/video AI PII auto-redaction, two-pass `libvidstab` EIS and auto-reframe, 12-style QR Studio with WeChatQR verification, and M3 Expressive 4-tier tonal hierarchy with predictive back motion. |
| **v2.2.9** | October 2026 | Material 3 Expressive UI foundation (`VfSprings v3.1`), centralized `WorkspaceInsets` across 14 roots, sub-100ms ExoPlayer preview, universal YUV420p encoding, EFQRCode 7.0.3 parity normalization with pure vector SVG export, `QuadStabilizer` document scanning, and CV cancellation checkpoints. |
| **v2.2.8** | September 2026 | Added QR Code Studio (11 styles + CameraX scanner), WhatsApp `16 MiB` video ceiling, AMOLED Dark styling, Passport `600×600` preset, and vector UI assets. |
| **v2.2.7** | August 2026 | Initial public release of the offline PrivacyVideoCleaner engine with Bayer CFA PRNU dither, 2D DCT disruption, ENF mains notch filtration, and 3-tier QualityGate checks. |
