# VeilFrame Release Notes

## v2.3.2 — Android 13 and later

**Compatibility change.** The Android app now requires Android 13 (API 33) and an ARM64 device. Android 8 through 12L cannot install this upgrade. Version 2.3.2 uses build number 232, targets API 36 and compiles against API 37.

### QR Studio

- Swipe between tabs. Dragging a slider or editing a control keeps the gesture in that control.
- Choose **ASCII** for **Letter** (default) or **Plain `##`**. Both render directly into the QR image with solid position and timing patterns. Text copy and TXT export have been removed because font metrics and line spacing can break the code.
- Choose **ASCII Image** for a picture. Auto tries ⅓, ½, ½ with 25% tint, ⅔ and ⅔ with 40% tint, in that order. Select a level manually to lock it. Leaving ASCII Image clears its source.
- ASCII exports default to 2048 px with a 4096 px option. Verification checks the encoded output against the original content, including animated frames. A scan in one app cannot guarantee a scan at every size or with every camera.
- Still image pickers now request images only. Static WebP files follow the still image path. Animated pickers remain separate.

### HTML viewer and PDF conversion

- Open one HTML, HTM or XHTML file from a file manager or **PDF Studio → HTML to PDF**. Pasted markup is still supported.
- Standalone pages need no setup. When files are missing, **Auto** is selected first. Choose the containing folder once and VeilFrame finds referenced files in that folder and its subfolders. You can also select files yourself or continue without them. **Show file names** gives the details.
- If internet access is needed too, the internet question waits for the file step. PDF Studio reuses the choice for the viewer, preview and export. Check the preview if you chose to leave content out.
- Use Find, zoom, desktop layout, text size, reload, the JavaScript switch and system print in the viewer. Embedded PNGs can be saved through a confirmation and the Android document picker.
- Files start offline. Enabling Internet lets page scripts request external HTTPS resources for that document. Only enable it for files you trust. Complex sites that require sign-in, frames or browser storage may render differently.
- Preview page one or export using the same A4 or US Letter layout in portrait or landscape. The converter waits for assets and layout, respects page breaks and reports a failure if the document exceeds 50 pages. A file can contain up to 24 MiB of HTML and 64 linked files, with 12 MiB per linked file and 40 MiB total.

### Document Scanner, video and image tools

- A stable camera submits the shot immediately. Otherwise focus and exposure can settle for up to 250 ms. If the camera still reports a problem, refocus and tap again. The shutter animates during capture and processing. The time limit covers the metering decision only.
- Rotate pages left or right and hold to compare a scan with its original. General-purpose deblur runs first; Deep Unblur is an optional secondary per-page pass that loads the bundled model on demand. The scanner commits the change after a successful render and waits for all pending page edits before exporting.
- Video Studio pauses the main preview when a tool opens. Trim owns playback until dismissed. Use the timeline to seek, including to the beginning.
- Video Studio adds range-based audio extraction and multi-track audio mixing with independent video/added-track volume controls and drag placement on the exported timeline. When playback speed differs from 1×, speed is applied to both source video and source audio before mixing added tracks on the final timeline.
- Document and HTML image exports retain an indexed retry ticket until destination readback is verified (or explicitly discarded). Unverified saves stay marked unsaved and report the reason rather than falsely claiming verified completion.
- Motion Lab inspects video off the UI thread and offers source and result playback. Streaming timing and a storage check based on the planned encode dimensions reduce failures on long clips.
- VeilNet limits CPU tile size, avoids a redundant retry when Vulkan falls back to CPU and reports a skipped neural pass. Other changes reduce memory pressure during blur edits, photo metadata updates and Office rendering.

### PDF, Office and navigation

- Preview rotation on thumbnails and the larger page view. Clearing all pages disables rotation export. Image to PDF previews paper placement.
- PDF to Image supports selected pages, ZIP or individual outputs and custom dimensions. PNG and JPEG file exports stream in strips of up to 8 MiB and allow 10,240 px per edge and 72 MP per page. WebP uses a full-page bitmap with limits of 8192 px and 40 MP. Every selected page is checked before export. Individual images are staged before publication and failed publication triggers cleanup.
- Print Studio offers vector imposition for selectable content and raster output for bleed. PDF locking now applies the selected AES-128 or AES-256 setting, with independent owner and user passwords and form-fill permissions.
- DOCX rendering adds Carlito fonts and improves hanging indents. OCR previews have separate navigation and loading state. Narrow layouts and predictive Back handling have been updated across the workspace.

### Optional models and updates

- Motion Lab and background removal can download model assets as needed. Release automation can attach the Lift & Shift and MODNet files separately. The scanner includes `Deblurring_0209_BCHW.tflite` in the APK.
- The five OCRia-nano 1.5.2 model packs have separate licensing and delivery. See [the model release](https://github.com/sahir247/VeilFrame/releases/tag/ocria-models-v1.5.2).
- The Android updater requires an Ed25519 signature on the raw update manifest.

### Distribution

See [GitHub Releases](https://github.com/sahir247/VeilFrame/releases) for published builds. The 2.3.2 Android artifact is named `VeilFrame-android-arm64-v8a.apk`. The updater rejects unsigned or invalid manifests. Release CI generates the signed `update.json` and checksums. The repository keeps the last signed manifest until publication.

Desktop, macOS and Python packaging runs only when the corresponding sources change. [Version 2.3.1](https://github.com/sahir247/VeilFrame/releases/tag/v2.3.1) includes earlier installers and the wheel. Optional model downloads are separate from the base APK.

---

## v2.3.1 — November 2026

**VeilNet-Nano On-Device Neural Sensor Purification, Lightweight On-Demand Model Delivery, Real-Time Forensic Verification, and Enhanced Stability.**

---

### Overview

VeilFrame **v2.3.1** introduces an advanced on-device neural sensor fingerprint purification engine (**VeilNet-Nano**), designed to protect user privacy against physical sensor identification and deep camera attribution models without compromising image quality. To deliver these powerful features while keeping installation sizes minimal, advanced frame synthesis and matting models are delivered on demand via an in-app Model Manager with cryptographic integrity verification. This release also brings enhanced privacy scanner reliability, real-time export verification, comprehensive memory optimizations, and full GNU General Public License v3.0 (GPL-3.0) compliance.

---

### Key Improvements in v2.3.1

#### 1. VeilNet-Nano On-Device Neural Protection
- **Ultra-Compact Neural Architecture:** Integrated a lightweight 17 KB neural model directly into the app for real-time camera attribution and sensor fingerprint scrambling.
- **High-Fidelity Visual Preservation:** Applies subtle sub-pixel adjustments across wide receptive fields to eliminate identifiable sensor signatures while maintaining sharp visual details (PSNR > 39.5 dB).
- **Seam-Free High-Resolution Processing:** Native sliding-tile processing handles high-resolution captures (4K, 8K, 50MP+) seamlessly without boundary artifacts or memory exhaustion.

#### 2. Advanced Geometric & Color De-correlation
- **Isotropic Grid Remapping:** Implements uniform inward scaling and coarse-grid spatial shifts that neutralize localized sensor pattern matching across images.
- **Sub-Pixel Color Balance:** Subtle non-linear chroma and luminance adjustments prevent machine-learning classifiers from extracting demosaicing patterns.

#### 3. Lightweight On-Demand Model Architecture
- **Minimal Base Download:** Heavy AI models (RIFE video frame interpolation and high-precision subject matting) are downloaded on demand when selected, keeping initial app downloads lean and fast.
- **Cryptographic Verification:** Every downloaded model is verified against pinned SHA-256 checksums before loading, protecting against corrupted or interrupted downloads.
- **Multi-Source Reliability:** Automatic fallback between high-speed CDN and repository mirrors ensures dependable model downloads worldwide.

#### 4. Real-Time Export Verification
- **Automated Verification:** The sanitization pipeline measures residual sensor correlation directly on exported images, confirming effective privacy protection before sharing.
- **Transparent Status:** Clear, honest status indicators distinguish between active protection passes and fallback processing modes.

#### 5. Enhanced Privacy & Redaction Engine
- **Accurate Object Categorization:** Refined vision models distinguish vehicles and handheld electronic devices accurately for privacy redaction.
- **Transparent Scanner Health:** Multimodal scan diagnostics clearly alert users if a background scanner engine encounters an issue, preventing false clean-scan assumptions.

#### 6. Performance & Reliability Hardening
- **Native Memory Optimization:** Comprehensive lifecycle management across native image buffers and computer vision matrices eliminates memory leaks during high-volume batch processing.
- **GPL-3.0 Compliance:** Standardized project licensing under the GNU General Public License v3.0, ensuring full legal clarity across all multimedia and forensic modules.

---

### Maintenance refresh — 17 November 2026 (PR #45)

This main-branch maintenance update improves existing Android workflows without introducing a new tool or changing the Android minimum version. The changes below are included in the latest source and become available in the refreshed release assets when the `main` release workflow finishes.

- **PDF exports and saves:** Large PDF operations now use file-backed handoff instead of retaining entire encoded results in memory, including split/merge, image ZIP, standard signing, form filling, metadata sanitization, and HTML/Office conversion. Save state is confirmed only after the Android system document picker successfully writes the output.
- **PDF unlock and printing:** Disk-backed PDF decryption and bounded previews reduce in-memory copies. Print layout and rendering run off the UI thread, with improved cancellation, signature overlay cleanup, and repeated-write handling.
- **PDF page management:** Reordering uses stable insert-style moves; manual page orders reject duplicates; drag operations avoid unnecessary thumbnail rerenders. Stale recycled-holder results and slow document-provider name lookups are handled more safely.
- **Document Scanner:** Page-by-page image/PDF ZIP output and temporary bitmap ownership reduce retained full-resolution images. Incomplete files are removed on cancellation or failure.
- **Video Studio:** FFmpeg sessions are owned by their respective jobs, so cancelling compression, EIS stabilization, or PII redaction targets the correct encoder. Late native session startup, discarded output files, and stale stabilization review actions are handled more safely.
- **Image and AI processing:** Refined multi-person alpha masks preserve OpenCV morphological cleanup; image export and native resource handling are more defensive.
- **Diagnostics and validation:** Added targeted regression coverage, profiling instrumentation, and Android-native alignment checks. PR #45 passed Android unit tests, ARM64 debug assembly, NCNN/OpenCV checks, and the applicable CI matrix. Real-device performance gains have not been quantified.

These notes describe the refreshed app code, not a claim of measured speedup. See [the Android runtime optimization ledger](docs/audits/ANDROID_RUNTIME_OPTIMIZATION_PLAN_2026_11.md) for validation limits and remaining device-level work.

---

### Downloads & Installation

Download production release packages from the [GitHub Releases page](https://github.com/Sahir247/VeilFrame/releases/tag/v2.3.1):

| Platform | Package / Asset | Architecture & Requirements |
|---|---|---|
| **Android** | `VeilFrame-android-arm64.apk` | ARM64-v8a (Android 8.0+ / API 26+) |
| **Windows** | `VeilFrame-windows-x86_64.exe` | x86_64 (Windows 10/11 64-bit) |
| **Linux (Debian/Ubuntu)** | `VeilFrame-linux-x86_64.deb` | x86_64 (glibc 2.31+) |
| **Linux (Portable)** | `VeilFrame-linux-x86_64.tar.gz` | x86_64 (Standalone executable) |
| **macOS (Installer)** | `VeilFrame-macos-arm64.dmg` | Apple Silicon (macOS 11.0+) |
| **macOS (Portable)** | `VeilFrame-macos-arm64.tar.gz` | Apple Silicon (macOS 11.0+) |
| **Python Package** | `veilframe-2.3.1-py3-none-any.whl` | Python 3.10+ Universal Wheel |

```bash
# Install Python package
pip install veilframe-2.3.1-py3-none-any.whl
```

### Verification & Privacy
- **Cryptographic Provenance:** SHA-256 digests and Ed25519 signatures are published with every release package.
- **Zero Cloud Guarantee:** 100% offline, on-device processing with zero analytics, telemetry, or external network connections.

---

## Previous releases

### v2.3.0 — November 2026
**Multi-Modal Photo & Video AI PII Auto-Redaction, Motion Lab RIFE v4 AI 60 FPS Synthesis, ColorOS Lift & Shift Matting, QR Code Studio Overhaul, Material 3 Expressive Tonal Hierarchy.**  
Shipped complete ONNX elimination with native Tencent NCNN C++ migration across U^2-Net-P, UltraFace RFB-320, and RealSR; introduced Motion Lab RIFE v4 neural frame interpolation targeting smooth 60 FPS video with Vulkan GPU acceleration; integrated multi-modal AI PII auto-redaction (faces, plates, screens, text/Luhn credentials) for photos and tracked videos; added two-pass `libvidstab` EIS stabilization and multi-aspect auto-reframe; updated QR Code Studio with 12 visual styles and WeChatQRCode verification; and implemented Material 3 Expressive 4-tier surface containers and predictive back gesture motion.

### v2.2.9 — October 2026
**Material 3 Expressive UI v3.0, Motion Lab (Optical Flow 2×/4× FPS), Video Studio Instant Preview & YUV420p, QR Code Studio EF Parity, Document Scanner Adjust & Insets.**  
Introduced Material 3 Expressive UI foundation with spring physics dynamics (`VfSprings v3.1`), centralized `WorkspaceInsets` contract across all 14 workspace roots, sub-100ms instant ExoPlayer preview, universal YUV420p video encoding, EFQRCode 7.0.3 parity normalization with pure vector SVG export, real-time QuadStabilizer document scanning, and Phase B6 CV cancellation checkpoints.

### v2.2.8 — September 2026
**QR Code Studio (8th native tool), AMOLED Dark mode, WhatsApp 16 MiB ceiling & Passport 600x600 preset.**  
Added QR Code Studio with 11 visual styles and CameraX scanner; enforced 16 MiB video size ceiling for WhatsApp Status; added AMOLED Dark styling, Passport 600x600 px export preset, and vector UI assets.

### v2.2.7 — August 2026
**Initial release of the offline PrivacyVideoCleaner engine with Bayer CFA PRNU dither and 2D DCT shift.**  
Initial public release delivering offline-first video sanitization with Bayer CFA sensor fingerprint removal, 2D DCT frequency-domain disruption, acoustic ENF mains notch filtration, and 3-Tier QualityGate certification.
