<p align="center">
  <img src="docs/images/veilframe_release_v233.svg" width="100%" alt="VeilFrame v2.3.3 Release — Android 13+, ARM64-v8a, Build 233" />
</p>

# VeilFrame Release Notes

## v2.3.3 — Android 13 and later

> [!IMPORTANT]
> **One-time manual upgrade from v2.3.2:** `v2.3.2` escapes `/` characters inside canonical update JSON strings via Android `libcore`, so installed `v2.3.2` builds reject valid Ed25519 update manifests. Install `VeilFrame-android-arm64-v8a.apk` from GitHub Releases once; from `v2.3.3` onward, in-app update verification uses canonical quoting and BouncyCastle `Ed25519Signer`. Android remains **Android 13 (API 33+)** on **ARM64-v8a** (build `233`).

### Highlights

- **In-App Updater Ed25519 Verification:** Replaced `JSONObject.quote(...)` with `quoteCanonicalJsonString(...)` matching Python `json.dumps(..., ensure_ascii=False)` byte-for-byte without `\/` escaping, and switched signature verification to bundled BouncyCastle `Ed25519Signer`.
- **Document Scanner Dark-Screen Guard:** Added post-flatten background validation (`isFlattenedBackgroundPaperLike`) in `DocumentPostProcessor` so cropped backlit dark-mode screens and IDEs are no longer washed out by paper-illumination normalization in `Crisp`, `Sharp`, `Receipt`, `Whiteboard`, `Grayscale`, or `Ink Saver` (with `Ink Saver` also skipping its concave tone lift when no paper background is found).
- **Document Scanner Color Presets:** Scaled `Sepia` row sums to prevent highlight clipping, capped `Cool` and `Warm` channel gains at `1.0`, and updated `Vintage` to preserve the blue channel instead of discarding it.
- **Document Scanner Review UX:** Added leading and trailing horizontal scroll fades plus automatic scroll-to-selected-chip on the filter palette row, and sized portrait preview cards more compactly for landscape scans so the filter palette stays visible alongside the image.
- **Settings Cache Limit Alignment:** Lowered the `Cache limit` `ResponsiveConnectedToggleGroup` full-row threshold to `280.dp` (with `1.55` weight for `Unlimited` and tighter button padding) so all five options stay aligned on one connected row on `360 dp`-class phones.
- **Release Automation:** Release publication now queries draft releases by `databaseId` before publishing instead of the tag endpoint.

### Distribution

Download published builds from [GitHub Releases](https://github.com/sahir247/VeilFrame/releases). Android `2.3.3` publishes as `VeilFrame-android-arm64-v8a.apk` alongside signed `update.json` and checksums. Desktop, macOS, and Python packaging remains paused unless those sources change; [v2.3.1](https://github.com/sahir247/VeilFrame/releases/tag/v2.3.1) holds earlier installers and the wheel.

---

## v2.3.2 — Android 13 and later

> [!IMPORTANT]
> **Compatibility change:** Android now requires **Android 13 (API 33+)** on **ARM64-v8a**. Android 8–12L cannot install this upgrade. Version `2.3.2` uses build number `232`, targets API `36`, and compiles against API `37`. Switching to selectable launcher icons moves `MAIN/LAUNCHER` onto an `<activity-alias>`, so existing `v2.3.1` home-screen shortcuts may need to be re-pinned once after upgrading.

### Highlights

- **Brand & Icons:** Bone Monolith `VF` identity with 6 selectable launcher icons (`Obsidian` default, `Bone`, `Floating`, `Capsule`, `Leica`, `Mono`) and an automatic light/dark in-app emblem.
- **Video Studio Audio & Mixer:** Range-based audio extraction and multi-track audio mixing with independent video/added-track volume controls and drag placement. Playback speed (`0.5×`–`2×`) applies to source video and audio before mixing so added tracks stay synced.
- **Video Studio Preview:** Opening a tool pauses main preview; Trim owns playback until dismissed; timeline seeks cleanly including `0:00`.
- **QR Studio Controls:** Swipe between tabs while sliders/controls keep drag gestures. Still image pickers filter out videos (static WebP uses still path); animated pickers remain separate.
- **QR ASCII & ASCII Image:** ASCII defaults to **Letter** (or **Plain `##`**) rendered as `2048 px` / `4096 px` images (TXT export removed to prevent broken scans). ASCII Image Auto tries `⅓`, `½`, `½ + 25% tint`, `⅔`, and `⅔ + 40% tint`; manual settings stay locked and leaving clears the source.
- **QR Verification & Timing:** Verification decodes encoded outputs against the payload, preserving exact APNG/MP4 frame durations and rejecting incomplete dual-track animation cycles.
- **HTML Viewer & PDF Conversion:** Open local `.html`/`.htm`/`.xhtml` files or pasted markup; **Auto** resolves linked files in subfolders (manual selection and offline-only fallback available). Viewer adds Find, zoom, desktop layout, text size, JS toggle, system print, and confirmed PNG saving (`≤ 6 MiB`).
- **HTML Limits & Trust:** Files start offline; Internet is optional per trusted document. Direct PDF export supports A4/Letter portrait/landscape up to `50` pages (`24 MiB` HTML, `64` linked files, `12 MiB` each, `40 MiB` total).
- **Document Scanner:** Submits immediately when focus/exposure are stable (otherwise up to `250 ms` metering). Stabilized live detection (`MaskTemporalFilter` EMA, `RETR_EXTERNAL` + `7×7` morphology, `QuadStabilizer` hysteresis/outlier rejection, raw-sensor orientation analysis, and `OSS-DocumentScanner` multi-channel candidate) pairs with an Auto-Scan focus/same-document latch (`250 ms` dip grace, `1.5 s` haptic cooldown). Captures default to `ORIGINAL` (no silent auto-filtering); Crop adds a `3×` circular corner magnifier loupe. Rebuilt 10-mode filter pipeline adds shadow-flattened illumination normalization, `ENHANCED`, `RECEIPT`, `ID_DOCUMENT`, `WHITEBOARD` (`+38%` marker chroma boost), Magic Color (`+22%` foreground chroma), and a dark-screen guard, plus book spread splitting, flash/zoom presets, rename, apply-to-all, rotate left/right, hold to compare, and optional per-page Deep Unblur. Commits only on successful render and waits for all pending edits before export.
- **Dependencies & Security:** Updated Netty buildscript constraints (`4.2.21.Final`), BouncyCastle (`1.87`, fixing 12 CVEs), and Robolectric (`4.18.1`).
- **Verified Save Tickets:** Document, HTML-image, and batch ZIP exports retain indexed retry tickets until readback is verified; unverified saves stay marked unsaved and report why.
- **Motion Lab & VeilNet:** Motion Lab inspects metadata off the UI thread with source/result playback and planned-size storage checks. VeilNet caps CPU tiles, avoids redundant Vulkan→CPU retries, and reports skipped neural passes.
- **PDF & Office:** Rotation previews on thumbnails/viewer; Image to PDF placement preview; PDF to Image supports selected pages, ZIP/individual export, and strip streaming (`8 MiB` strips, `10,240 px` / `72 MP` for PNG/JPEG; `8,192 px` / `40 MP` for WebP). Print Studio offers vector imposition + raster bleed; Lock PDF enforces real AES-128/AES-256 with split user/owner passwords. DOCX adds `Carlito` fonts and improved hanging indents.
- **Image Studio PII:** Explicit confirmation before downgrading solid masks to pixelate/blur, with per-item coverage notes retained across export.
- **Models & Updates:** `Deblurring_0209_BCHW.tflite` ships in the APK; optional OCRia-nano `1.5.2` packs live on [`ocria-models-v1.5.2`](https://github.com/sahir247/VeilFrame/releases/tag/ocria-models-v1.5.2). Release automation attaches Lift & Shift and MODNet separately on release builds. The Android updater requires an Ed25519 signature on the raw `update.json` manifest.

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
