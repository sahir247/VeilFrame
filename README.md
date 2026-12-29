<p align="center">
  <img src="docs/images/veilframe_hero.svg" width="100%" alt="VeilFrame — Your world. Your control." />
  <br />
  <h1 align="center">VeilFrame</h1>
  <p align="center"><b>Offline-First Multimedia Engineering, Forensic Signal Transformation, AI Super-Resolution & Privacy Compilation Platform</b></p>
</p>

<p align="center">
  <a href="https://github.com/sahir247/VeilFrame/releases"><img src="https://img.shields.io/badge/Android%20source-2.3.2-FF5520?style=flat-square&labelColor=18181B" alt="Android source version 2.3.2" /></a>
  <a href="https://github.com/sahir247/VeilFrame"><img src="https://img.shields.io/badge/platform-Android%2013%2B%20%7C%20Desktop%20%7C%20CLI-27272A?style=flat-square&labelColor=18181B" alt="Platform Support" /></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/kotlin-API%2037-27272A?style=flat-square&labelColor=18181B" alt="Kotlin Android SDK 37" /></a>
  <a href="https://python.org/"><img src="https://img.shields.io/badge/python-3.11%2B-27272A?style=flat-square&labelColor=18181B" alt="Python 3.11+" /></a>
  <a href="https://github.com/Tencent/ncnn"><img src="https://img.shields.io/badge/inference-NCNN%20%C2%B7%20Vulkan%20%C2%B7%20LiteRT-27272A?style=flat-square&labelColor=18181B" alt="Tencent NCNN, Vulkan, LiteRT" /></a>
  <a href="https://ed25519.cr.yp.to/"><img src="https://img.shields.io/badge/updates-Ed25519%20Signed-27272A?style=flat-square&labelColor=18181B" alt="Ed25519 Signed Updates" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-FF5520?style=flat-square&labelColor=18181B" alt="GPL-3.0 License" /></a>
</p>

---

## <img src="docs/images/icons/overview.svg" width="22" height="22" alt="" /> Executive Overview

**VeilFrame** brings video and image editing, document conversion, QR generation and local privacy tools into one workspace. The Android source in this branch targets **2.3.2**. See the [release notes](RELEASE_NOTES.md) for the Android 13 minimum and other changes.

The Android [workspace catalogue](android/app/src/main/java/com/veilframe/app/navigation/WorkspaceRoute.kt) defines 17 routes, including PDF Studio, Verify PDF and Unlock PDF. The HTML viewer opens from a file manager or from PDF Studio.

> <img src="docs/images/icons/security.svg" width="16" height="16" alt="" /> **Offline-first processing**<br>
> Android media processing runs on the device. Updates and optional model downloads use the network. HTML opens offline by default. If you allow Internet for a document, its scripts can make external HTTPS requests. Only do this for trusted content. Local checks cannot guarantee anonymity or perfect visual fidelity.

---

## <img src="docs/images/icons/architecture.svg" width="22" height="22" alt="" /> The Five Core Domains

The five groups below illustrate common workflows.

```
                                  [ VeilFrame Core Engine ]
                                             │
      ┌──────────────────┬───────────────────┼───────────────────┬──────────────────┬
      ▼                  ▼                   ▼                   ▼                  ▼
[ AI & Vision ]    [ Media ]           [ Documents ]       [ Privacy ]        [ Dev & Provenance ]
• AI Upscaler      • Video Studio      • PDF Studio Hub    • Video Sanitizer  • AI Context Bundler
• Motion Lab       • Image Studio      • Vector Signature  • Image Compiler   • Folder Forensics
• Background Mat   • Visual Compress   • Document Scanner  • Quality Forensics• Ed25519 Provenance
• QR Code Studio                       • Markdown Studio
```

### 1. <img src="docs/images/icons/upscale.svg" width="18" height="18" alt="" /> AI & Neural Computer Vision
The Android app uses native Tencent NCNN, Vulkan and LiteRT 2.5.0. OpenCV 5.1.0 DNN reads the WeChat QR models. ML Kit remains the default OCR backend. See the [OCRia model notes](docs/guides/OCRIA_LICENSING_ARCHITECTURE.md) for the optional packs.
* **AI Image Upscaler:** Native Real-ESRGAN super-resolution (2×, 3×, 4×) with dual Vulkan compute queues, smoothstep Hermite tiled streaming, and dynamic memory governance.
* **Motion Lab:** AI neural frame synthesis powered by **RIFE v4** with a dedicated default **60 FPS target mode**, dynamic timestep scheduling, and OpenCV DIS/Farnebäck optical flow fallbacks.
* **Background Remover & Lift & Shift Matting:** High-speed U^2-Net-P / MODNet NCNN segmentation and **ColorOS Lift & Shift** (`RembgModel.COLOROS_LIFT_SHIFT`, `image_matting_mobile.tflite` LiteRT GPU/XNNPACK) strictly inside Background Remover, with morphological trimap generation, guided alpha filtering, and interactive touch brush/eraser refinement.
* **QR Code Studio:** Cleanroom QR code generation with **12 visual rendering modes** (`QrStyleRegistry`), capability-filtered controls, SVG export, configurable multi-frame animated QR generation (photo/GIF/WebP/video), and **WeChatQRCode CNN** + **ML Kit** verification/scanning.

### 2. <img src="docs/images/icons/video_studio.svg" width="18" height="18" alt="" /> Creative Media Processing & AI PII Redaction
Local-first video and image post-processing with zero loss of control:
* **Video Studio & Visual Compressor:** Powered by FFmpegKit 8.1.9 (`--enable-libvidstab`) and Media3 ExoPlayer. Features direct URI preview, YUV420p encoding, timeline range trimming, **two-pass Pro `libvidstab` EIS** stabilization with full analysis/transform presets, **source-aware multi-aspect AI Auto-Reframe** (`9:16`, `4:5`, `1:1`, `3:4`, `4:3`, `16:9`), adaptive bitrate presets, and **tracked multi-modal temporal AI PII Auto-Redaction** (`avgblur` / `pixelate` / `drawbox`).
* **Image Studio & Creative Compressor:** Continuous quality scaling (1–100%), multi-lobe Lanczos-3 resampling, aspect-ratio cropping, official Passport 600×600 preset, color grading filters, EXIF scrubbing, and **multi-modal AI PII Auto-Redaction** across faces, plates/vehicles, screens/laptops, phones/documents, barcodes/QR, and sensitive OCR text.

### 3. <img src="docs/images/icons/document.svg" width="18" height="18" alt="" /> Document & Vector Studios
Precision document manipulation and cryptographic signing:
* **PDF Studio Hub:** 24-tool PDF workspace (`Organize`, `Convert & OCR`, `Security & Verify`, `Print & Forms`) covering Merge, Split, Reorder, Rotate, Delete, Extract Pages, Compress, PDF to Image (ZIP or individual, DPI/scale/max-edge/custom px), Image to PDF, Extract Text & OCR (36–360 DPI), PDF/Image to Excel/Word, Image to Searchable PDF, HTML to PDF (file or pasted markup), Office to PDF (DOCX/XLSX/PPTX/TXT), Lock (real AES-128/AES-256 with split user/owner passwords), Unlock, Watermark Studio, Visual Signature, Flatten, Metadata Edit/Strip (with XMP clearing), Print Studio (vector `LayerUtility` + raster bleed imposition), Fill Forms, and Verify PDF.
* **Smooth Bézier Signature Pad:** Interactive on-screen signature pad with Catmull-Rom cubic Bézier curve smoothing, velocity-sensitive stroke width tapering, and 3.5× supersampled PDFBox vector export.
* **Document Scanner:** Real-time EMA corner stabilization ($\alpha=0.4$, 4-hit hysteresis) eliminating quad jitter, interactive per-page exposure/contrast/saturation adjustment, and progressive multi-page PDF export.
* **Offline Markdown Studio:** Offline GitHub Flavored Markdown (GFM) editor with live split-view preview, embedded KaTeX formulas, Mermaid diagrams, and one-click export to Markdown, PDF (with LibreOffice), and Word.

### 4. <img src="docs/images/icons/security.svg" width="18" height="18" alt="" /> Forensic Privacy & Sanitization
Mathematical privacy compilation and bounded signal disruption:
* **Video Privacy Sanitizer:** Metadata/bitstream sanitization and selectable FFmpeg temporal noise with optional scale/pad and audio handling. Noise injection is **not proven PRNU removal or camera unlinkability**; verify the selected mode's actual output.
* **Image Privacy Compiler:** Deterministic 3-layer compilation with ConstantFill solid redaction, 8-bit sRGB quantization normalization, 7 Level-3 adversarial red-team probes, and a 5-contract QualityGate.
* **Image Quality Forensics:** Independent computer vision evaluation analyzing Laplacian sharpness, Gaussian noise variance, dynamic range entropy, and exposure clipping without fabricated score fallbacks.

### 5. <img src="docs/images/icons/manifest.svg" width="18" height="18" alt="" /> Developer Intelligence & Cryptographic Provenance
Structured codebase compilation and zero-trust evidence validation:
* **AI Context Bundler (`.aibundle` v1):** Zero-truncation codebase packaging compiler for LLMs and autonomous agents with priority knapsack token budgeting (32k–1M), explicit depth bounding, and structured repository summarization.
* **Folder Forensics & Staged Duplicate Finder:** Selective `os.scandir()` traversal, SQLite3 indexing, and staged 3-tier duplicate detection (size $\to$ 16 KiB head/tail $\to$ full streaming SHA-256 verification).
* **Cryptographic Provenance:** Android computes file SHA-256 and can verify an archive's signed update-style `manifest.json` against the embedded VeilFrame update public key. This does **not** sign media exports or authenticate archive members. Desktop/CLI evidence tools have separate contracts; do not infer their guarantees for Android.

---

## <img src="docs/images/icons/architecture.svg" width="22" height="22" alt="" /> System Architecture

VeilFrame enforces a strict architectural invariant across all platforms:

> **"Providers measure. VeilFrame decides."**<br>
> Transformation engines, neural models, and red-team detectors never decide whether media passes. All pass/fail verdicts are owned exclusively by the independent, read-only **QualityGate**.

![VeilFrame System Architecture](docs/images/veilframe_architecture.svg)

```mermaid
flowchart TD
    subgraph Input[" Source Media "]
        SRC[Local Image / Video / Document / Directory]
    end

    subgraph Engines[" Local-Native Transformation Engines "]
        NCNN["Tencent NCNN C++ & Vulkan\n(Super-resolution, RIFE v4, U^2-Net-P)"]
        CV["OpenCV 5.1.0 Native\n(DIS/Farnebäck, QuadStabilizer, Laplacian)"]
        FFMPEG["FFmpegKit 8.1.9 & Media3\n(YUV420p, Trimming, Compression)"]
        DOC["PDFBox & Vector Engines\n(Bézier Signatures, GFM, KaTeX)"]
        SANITIZER["Forensic Signal Sanitizer\n(PRNU Dither, DCT Shift, ENF Notch)"]
    end

    subgraph QualityGate[" Sovereign QualityGate "]
        direction TB
        QG1{"Contract Audit\n(Privacy, Geometry, Fidelity)"}
        QG2{"Fidelity Thresholds\n(SSIM ≥ 0.95, PSNR ≥ 30dB)"}
        QG3{"Adversarial Probes\n(7 Level-3 Red-Team Detectors)"}
    end

    subgraph Output[" Verified Local Output "]
        OUT[Sanitized Media / Rendered Output]
        MANIFEST["RFC 8785 Canonical Manifest\n(Ed25519 Signed + SHA-256 Bound)"]
    end

    SRC --> Engines
    Engines --> QualityGate
    QualityGate -->|Pass| OUT
    QualityGate -->|Pass| MANIFEST
    QualityGate -->|Fail| REJECT[Atomic Rollback & Failure Report]
```

---

## <img src="docs/images/icons/pipelines.svg" width="22" height="22" alt="" /> Detailed Workspace Capabilities

### 1. <img src="docs/images/icons/upscale.svg" width="20" height="20" alt="" /> AI Image Super-Resolution (Native NCNN)
VeilFrame delivers 100% offline neural super-resolution executing exclusively on **native Tencent NCNN C++ binaries (`realsr_jni.cpp`)** accelerated via Vulkan GPU compute:
* **Models Available:** Real-ESRGAN x4plus (universal photo), Real-ESRGAN AnimeVideoV3 (2×, 3×, 4× compact anime), DF2K (high-fidelity photo), DF2K JPEG (artifact suppression), and a curated model fleet for face, document, and general denoising tasks.
* **Model-Aware Honest Scales:** Dynamic scale selector (`2×`, `3×`, `4×`) that enables only the native scales supported by the active model without artificial multi-pass interpolation.
* **Tiled Streaming & Memory Governor:** Configurable tile dimensions with smoothstep Hermite blending to eliminate seams, backed by disk streaming sinks for ultra-high-resolution images exceeding device memory budgets.
* **Broad Fleet Hardware Certification:** Fully validated on Qualcomm Snapdragon (Adreno 730/740) and MediaTek Dimensity (Dimensity 7300 Mali-G615 MC2) with dual Vulkan compute queues (`queueC=0`, `queueC=1`), 16-bit/32-bit float modes, and adaptive tiling.

### 2. <img src="docs/images/icons/motion.svg" width="20" height="20" alt="" /> Motion Lab: RIFE v4 AI Neural Frame Synthesis & 60 FPS Mode
Preview the source and the result before saving. Motion Lab inspects video metadata off the UI thread and estimates temporary space using the planned frame size, capped at 1920 px on the long edge.
* **RIFE v4 AI Neural Synthesis:** State-of-the-art Real-time Intermediate Flow Estimation running on hardware Vulkan compute alongside CPU OpenMP multi-threading.
* **Target frame rate.** The default is 60 FPS. The timing planner uses source timestamps and the selected cadence to choose intermediate frames. A target rate and a fixed 2× or 4× multiplier can yield different results.
* **Optical Flow Fallbacks:** High-speed DIS Optical Flow and dense Farnebäck Optical Flow algorithms.
* **Review and save.** Play the result before choosing whether to save it to the gallery or discard it.

### 3. <img src="docs/images/icons/image_studio.svg" width="20" height="20" alt="" /> Background Remover & ColorOS Lift & Shift
Portrait and object matting with transparent alpha output:
* **Multi-Engine Segmentation:** Quantized NCNN U^2-Net-P and MODNet (`matting_jni.cpp`) paired with **ColorOS Lift & Shift** (`ColorOsMattingPlugin` running `image_matting_mobile.tflite` via LiteRT GPU delegate with multi-threaded CPU XNNPACK fallback).
* **Adaptive Detail Enhancer:** Hybrid dual-model segmentation combining coarse masks with morphological trimap generation and a guided alpha filter to retain fine strands of hair and subtle edge contours.
* **Interactive Touch Refine Canvas (`RefineBrushCanvasView`):** On-screen touch brush and eraser tools with live concentric circle stroke preview, gesture isolation (smooth two-finger panning/zooming), and non-destructive alpha editing.
* **Direct Gallery Export:** Transparent PNGs saved to `Pictures/VeilFrame` with Android 10+ MediaStore compliance.

### 4. <img src="docs/images/icons/qr.svg" width="20" height="20" alt="" /> QR Code Studio (12 Modes, Animated QR & WeChatQR Verification)
Artistic QR code generation and decoding:
* **12 Visual Styles (`QrStyleRegistry`):** Basic, Bubble (default Circle finder), 2.5D Isometric, DSJ Cross (default DSJ finder), Image Fill, Image Backdrop, Image Resample (Floyd-Steinberg/subject dithering), Line Stripe (default Planets finder & independent inner/outer eye colors), Random Rectangle, Parametric Function, Style Function, and Connected Organic.
* **Style-Aware State Control & Guided UX:** Controls automatically adapt to the capabilities supported by each selected style, paired with inline contextual help tooltips (`i`), continuous looping animated QR preview, and configurable frame limits (12–360 frames).
* **ASCII** defaults to **Letter**. Choose **Plain `##`** for pairs of hashes. Both are rendered images, so the spacing and dark centres survive export. ASCII defaults to 2048 px and supports 4096 px. There is no TXT export.
* **ASCII Image** turns a picture into a QR. Choose a protection level or let Auto try ⅓, ½, ½ + 25% tint, ⅔ and ⅔ + 40% tint in order. Manual settings stay locked. The export is checked again at the requested size. Leaving this style clears the source image.
* **Controls and media.** Swipe horizontally between tabs. Sliders and other draggable controls keep their gestures. Still image inputs filter out videos. Animated inputs accept supported animations and videos.
* **Verification.** The scanner compares decoded content with the original payload. It can retry at another size and use a fallback decoder. This includes checks on encoded animation frames, preserving exact APNG/MP4 frame durations and rejecting incomplete dual-track animation cycles. Use a full-size PNG when fine characters matter.
* **Live CameraX Scanner:** Real-time WeChatQRCode CNN detector with animated corner-bracket reticle (`QrScanOverlayView`) and safe payload parsing across 11 formats (Wi-Fi, UPI payments, URLs with query strings, contact cards, and plain text).

### 5. <img src="docs/images/icons/document.svg" width="20" height="20" alt="" /> PDF Studio Hub, Print Studio & Smooth Vector Signature Pad
Document tools organized into 4 sections (24 tools in `ToolOperationRegistry.pdfOperations`):
* **Organize (6 tools):** Merge, Split, Reorder, Rotate, Delete, and Extract Pages (PDF or WebP/PNG/JPEG images with custom DPI in a single unified scroll layout and pinned export action).
* **Convert & OCR (9 tools):** Compress (lossless/raster), PDF to Image (ZIP archive or individual images, manual range/grid selection, custom DPI, scale %, max edge, custom px), Image to PDF (page sizes + custom DPI), Extract Text & OCR (36–360 DPI + page preview), PDF/Image to Excel/Word, Image to Searchable PDF, HTML to PDF (viewer and first-page preview), and Office to PDF (DOCX with bundled metric-compatible `Carlito` fonts and hanging bullet indents, XLSX, PPTX, TXT).
* **Security & Verify (7 tools):** Verify PDF (PKIX/digital signature validation), Lock PDF (real AES-128 `V4/R4` and AES-256 `V5/R6` via `StandardProtectionPolicy.isPreferAES = true`, split user/owner passwords, and granular form-fill permissions), Unlock PDF, Watermark Studio, Visual Signature, Flatten PDF, and PDF Metadata (DocInfo edit & XMP stripping).
* **Print & Forms (2 tools):** Print Studio (Booklet, 2-Up, 4-Up, Custom Grid, Cut & Stack, Cards, Mini-Zine, Crop & Resize, Bleed & Marks with vector `LayerUtility`/`PDFormXObject` export and raster DPI/JPEG/bleed fallback) and Fill Forms (AcroForm).
* **Smooth Bézier Signature Pad (`SignaturePadView`):** Replaces jagged touch lines with Catmull-Rom cubic Bézier curve smoothing, velocity-sensitive stroke width tapering, and single-tap dot generation.
* **3.5× Supersampled Vector Export:** Crisp anti-aliased PDFBox vector signature embedding, eliminating pixelation upon PDF placement.

#### Opening and converting HTML

1. Open a local file from a file manager with **VeilFrame HTML Viewer**, or go to **PDF Studio → HTML to PDF**. Use **Open HTML** for a single `.html`, `.htm` or `.xhtml` file. The converter also accepts pasted markup.
2. A self-contained page opens without questions. If the page needs local files, **This page needs other files** opens with **Auto** selected. Tap **Choose folder** and select the folder containing the page. VeilFrame looks for the linked pictures, styles, scripts and fonts, including those in subfolders.
3. To pick individual files, use **Show file names** and **Choose files myself**. If Android won’t let you select the folder, use this option. To leave missing items out, select **Continue without missing files**. You can revisit **Choose linked files** in PDF Studio or in the viewer’s ⋮ menu.
4. If the page requests internet access, VeilFrame asks after the file step. **Keep offline** leaves online content out. Only choose **Allow internet** for trusted pages. A page with scripts can send linked content to external sites.
5. **Open viewer** supports search, pinch zoom, text size, desktop layout, JavaScript controls and system printing. Embedded PNG downloads up to 6 MiB require confirmation and a save location. External HTTPS access is optional per document. Some pages depend on browser features or servers that the viewer cannot provide.
6. For direct conversion, choose A4 or US Letter and portrait or landscape. Preview the first page before saving. Preview and export render the source again. To print a live interaction, use **Print / PDF** in the viewer. Split documents exceeding 50 pages before direct export.

File limits are 24 MiB for HTML, 64 linked files, 12 MiB per linked file and 40 MiB combined. Auto follows detectable references. For scripts that build filenames while running, use manual selection. Auto preserves folders. Manual selection uses filenames, so use distinct names.

For high-resolution PDF to Image export, PNG and JPEG use 8 MiB raster strips with a 10,240 px edge limit and 72 MP page limit. WebP requires a full bitmap, with limits of 8192 px and 40 MP. Available memory can reduce the practical limit.

### 6. <img src="docs/images/icons/document.svg" width="20" height="20" alt="" /> Document Scanner & Progressive PDF Exporter
The camera submits immediately when focus and exposure are stable. Otherwise it allows up to 250 ms for metering. If the camera still reports a problem, refocus and tap again. The indicator continues through image capture and processing.

* **Page editing.** Rotate left or right and press and hold to compare with the original. General-purpose deblur runs first; **Deep Unblur** is an optional secondary per-page pass. A failed render leaves the previous adjustment intact, and export waits for all pending page edits.
* **Real-Time QuadStabilizer:** Exponential Moving Average (EMA, $\alpha=0.4$) corner filtering with 48px tolerance and 4-hit hysteresis, eliminating viewfinder quad jitter and strobing.
* **Per-Page Image Adjust Dialog:** Interactive adjustment for Exposure (−2..+2 stops), Contrast (0.5..2×), and Saturation (0..2×) backed by `cv/color/ColorEngine`.
* **Progressive Multi-Page PDF:** Configurable page dimensions (A4, Letter, Legal), margins, and orientation.

### 7. <img src="docs/images/icons/video_studio.svg" width="20" height="20" alt="" /> Video Studio & Visual Compressor
Dedicated video compression, editing, and privacy protection powered by FFmpegKit 8.1.9 (`ffmpeg-kit-full-gpl`) and Media3 ExoPlayer:
* **Preview controls.** Use the timeline to seek to any point, including the beginning. Opening an editing tool pauses the main preview. Trim has its own player and closing it leaves the main preview paused.
* **Universal YUV420p Compatibility:** Guaranteed `-pix_fmt yuv420p` encoding across all export paths for seamless playback on legacy hardware decoders and messaging apps.
* **Two-Pass Pro EIS (`VideoStabilizerEngine` / `VideoEisDialog`):** Full two-pass FFmpeg `libvidstab` pipeline (`vidstabdetect` motion scan → `.trf` trajectory file → `vidstabtransform` + `unsharp` sharpening) with presets (`Handheld Walk`, `Action / Run`, `Cinema Pan`, `Tripod Lock`, `Fast 540p Mode`), tunable shakiness/accuracy/step size, smoothing (`0–30`), adaptive edge zoom (`optzoom`), `gauss`/`opt` camera path solvers, border keep/black fill, `bilinear`/`bicubic` warping, and virtual tripod lock.
* **Source-Aware Smart AI Auto-Reframe (`VideoReframeEngine` / `VideoReframeDialog`):** Evaluates source dimensions before tracking, disables redundant targets already matching source aspect within 2.5% (e.g., skipping 9:16 on native 9:16 vertical video), recommends alternate ratios (`4:5`, `1:1`, `3:4`, `4:3`, `16:9`, `9:16`), and generates quoted piecewise FFmpeg `crop` trajectories.
* **Tracked Video PII Auto-Redaction (`VideoPiiRedactionEngine`):** Samples adaptive keyframes (`6–48` frames) across NCNN UltraFace/YOLOv8n, WeChatQRCode/ML Kit barcodes, and ML Kit OCR `PiiTextClassifier`, associates moving detections into identity tracks, bridges short dropouts, coalesces static boxes, subdivides moving targets with velocity-swept intervals, and compresses safely within filter budgets without dropping late-video timestamps.
* **Audio Extractor & Multi-Track Mixer:** Extract a selected time range of audio directly from video, or mix one or more added audio tracks onto a video with independent video/added-track volume controls and drag placement along the exported timeline. When playback speed differs from `1×`, speed is applied to both source video and source audio before mixing added tracks so audio stays synced on the final timeline.
* **Verified Exports & Retry Safety:** Document, HTML-image, and batch ZIP exports validate staged outputs before publication and retain retry state honestly when readback cannot be verified.
* **Visual Scrubber & Presets:** Dual-thumb timeline trimmer and target size budget presets (WhatsApp 16 MB, Discord 25/50 MB, Email 8/25 MB, Web faststart).
* **Multi-Codec Support:** H.264, H.265, VP9, and AV1 in MP4, MKV, WebM, MOV, and AVI containers.

### 8. <img src="docs/images/icons/image_studio.svg" width="20" height="20" alt="" /> Image Studio, Multi-Modal AI PII Redactor & Creative Compressor
Deep image transformation, compression, and offline PII sanitization studio:
* **Continuous Quality Compression:** Precision quality scaling (1% to 100%) with empirical output size estimation.
* **Dimension Scaling & Cropping:** Multi-lobe Lanczos-3 resampling, arbitrary scaling, and aspect-ratio cropping (Free, 1:1, 4:3, 16:9, 9:16).
* **Multi-Modal On-Device PII Auto-Redactor (`PiiMultiModalDetector`):** Combines **UltraFace RFB-320** (faces), **YOLOv8n** (people, vehicles/plates, monitors/TVs/laptop screens, phones/documents), **WeChatQRCode + ML Kit** (QR/barcodes), and **ML Kit TextRecognition + `PiiTextClassifier`** (emails, phones, Luhn-verified card numbers, UPI handles, SSN/PAN/national IDs, API keys/tokens, IPv4 addresses).
* **Selectable Redaction Styles & Verification (`PiiRedactionDialog`):** Supports Solid Black & Solid White (Layer C with `QualityGate` zero-residual verification) plus Pixelate & Blur obfuscation, with explicit confirmation before downgrading solid masks to visual obfuscation and per-item coverage notes retained across export.
* **Official Passport Preset & EXIF Scrubbing:** Dedicated 600×600 px 1:1 export preset, tone grading filters, and zero-leakage metadata scrubbing.

### 8b. <img src="docs/images/icons/overview.svg" width="20" height="20" alt="" /> Bone Monolith Brand Identity, Material 3 Expressive Hierarchy & Predictive Navigation
Modernized Android shell aligning tactile physics with visual hierarchy:
* **New `VF` Identity & 6 Selectable Launcher Icons:** Ships the **H4 Obsidian** Bone Monolith mark by default alongside **Bone**, **Floating**, **Capsule**, **Leica**, and **Mono** launcher icons selectable in Settings (`AppIconManager`), paired with an automatic light/dark in-app emblem (`ic_veilframe_brand.xml`).
* **4-Tier Borderless Tonal Ladder:** Structured `vf_container_lowest` → `vf_container_highest` surface separation with section headings and balanced card containment across studios, PDF tools, dashboards, and settings (`values/colors.xml`, `values-night/colors.xml`).
* **Stacked Card Navigation & Predictive Back:** `NavigationMotionController` delivers parallax-depth stacked page transitions synced with Android Predictive Back swipe previews across tool screens and nested studio modes.

### 9. <img src="docs/images/icons/security.svg" width="20" height="20" alt="" /> Video Privacy & Bounded Forensic Disruption
Bounded orthogonal signal perturbations disrupting machine re-identification while preserving perceptual quality:
* **Video sensor-pattern disruption (unverified):** Current Android video path uses FFmpeg temporal noise and optional scale/pad. It has **no independent camera-attribution resistance result**, and does not implement physical Bayer CFA PRNU subtraction.
* **2D DCT Transform Perturbation:** Modifies frequency-domain perceptual hashes.
* **Acoustic ENF Mains Filter:** High-Q multi-order IIR notch filters targeting 50 Hz, 60 Hz, 100 Hz, and 120 Hz power-grid hums.
* **Three-Tier QualityGate:** Enforces Mean SSIM $\ge 0.95$, Tail P5 SSIM $\ge 0.90$, Worst-Case SSIM $\ge 0.85$, Mean PSNR $\ge 30.0\text{ dB}$, and strictly monotonic presentation timestamps.

### 10. <img src="docs/images/icons/security.svg" width="20" height="20" alt="" /> Image Privacy Compiler
For Android sensor-noise processing, see [VeilNet training and evaluation](training/veilnet_v3/README.md). If the neural pass is skipped, the app reports it and continues the second stage. Results depend on the camera and detector.

The separate image privacy compiler includes the following checks.
* **Multi-Layer Pipeline:** Container metadata stripping $\to$ Quantization normalization (8-bit sRGB) $\to$ ConstantFill solid redaction.
* **Adversarial Red-Team Probes:** 7 independent Level-3 detectors (Face, License Plate, Text OCR, QR/Barcode, Boundary Fringe).
* **Five Normative Contracts:** Privacy (0 residual detections), Geometry ($\|Obs - Exp\|_\infty = 0$), Fidelity ($D_{TV} \le \text{budget}$), Integrity ($\alpha \in \{0, 1\}$), and Completeness.

### 11. <img src="docs/images/icons/benchmarks.svg" width="20" height="20" alt="" /> Image Quality Forensics & Visual Audit
Objective computer vision analysis evaluating image integrity and defects:
* **Metric Scoring:** Laplacian variance sharpness, Gaussian noise variance, dynamic range entropy, and exposure clipping.
* **Honest Diagnostics:** Structured scoring cards with categorized verdicts (Excellent, Good, Fair, Poor) without fabricated score fallbacks.

### 12. <img src="docs/images/icons/folder.svg" width="20" height="20" alt="" /> Folder Forensics & Staged Duplicate Finder
High-performance selective directory analyzer:
* **Fast Scanning:** Traversal via `os.scandir()` with SQLite3 persistent indexing.
* **Staged 3-Tier Duplicate Engine:** Exact byte-size partitioning $\to$ 16 KiB head/tail staged fingerprinting $\to$ Streaming full SHA-256 verification.
* **Comprehensive Reporting:** Full uncut 64-character SHA-256 reports exported to interactive HTML, Markdown, CSV, and JSON.

### 13. <img src="docs/images/icons/ai.svg" width="20" height="20" alt="" /> AI Project Intelligence & Context Bundler (`.aibundle`)
Deterministic codebase packaging compiler designed for Large Language Models and AI coding agents:
* **Zero-Truncation Guarantee:** Selected files are delivered in their entirety; no middle-slicing or truncated code fragments.
* **Priority Knapsack Budgeting:** Strict token ceilings (32k, 64k, 128k, 200k, 1M, or Unlimited).
* **Syntax-Preserving Secret Masking:** Shannon entropy scanners and regexes mask credentials (`[REDACTED]`) without breaking file syntax.
* **Structural Outlining:** AST signature extraction for Python, TypeScript, Go, Rust, Java, and C++.

### 14. <img src="docs/images/icons/markdown.svg" width="20" height="20" alt="" /> Offline Markdown Studio & Multi-Format Exporter
Integrated offline GitHub Flavored Markdown workspace:
* **Dual-Pane Live Preview:** Split-view or full-screen rendering of GFM documentation.
* **Offline Diagrams & Math:** Embedded Mermaid diagram synthesis and KaTeX mathematical typesetting without internet access.
* **Unified Export:** Single "Save As" menu for Markdown (`.md`), PDF (`.pdf`), and Word (`.docx`) with Light/Dark print styles.

---

## <img src="docs/images/icons/downloads.svg" width="22" height="22" alt="" /> Downloads & Installation

Get signed packages from [GitHub Releases](https://github.com/sahir247/VeilFrame/releases). Check the release tag before choosing a package. The Android build described here is 2.3.2 (232) and requires Android 13 or later on ARM64.

> Desktop, macOS and Python packaging is conditional on source changes. [Version 2.3.1](https://github.com/sahir247/VeilFrame/releases/tag/v2.3.1) contains the earlier desktop installers and wheel. Its Android APK is named `VeilFrame-android-arm64.apk` and supports API 26 and later.

| Platform | Package / Asset | Target Architecture | Notes |
|---|---|---|---|
| **Android** | `VeilFrame-android-arm64-v8a.apk` | ARM64-v8a (Android 13+ / API 33+) | Expected 2.3.2 package after signed release CI |
| **Windows** | `VeilFrame-windows-x86_64.exe` | x86_64 (Windows 10/11) | Available in `v2.3.1` |
| **Linux (Debian/Ubuntu)** | `VeilFrame-linux-x86_64.deb` | x86_64 (glibc 2.31+) | Available in `v2.3.1` |
| **Linux (Portable)** | `VeilFrame-linux-x86_64.tar.gz` | x86_64 | Available in `v2.3.1` |
| **macOS (Installer)** | `VeilFrame-macos-arm64.dmg` | Apple Silicon (M1/M2/M3/M4) | Available in `v2.3.1` |
| **macOS (Portable)** | `VeilFrame-macos-arm64.tar.gz` | Apple Silicon (M1/M2/M3/M4) | Available in `v2.3.1` |
| **Python Package** | `veilframe-2.3.1-py3-none-any.whl` | Universal (`pip install`) | Available in `v2.3.1` |

```bash
# Install last published Python package from wheel (desktop/CLI builds are paused)
pip install veilframe-2.3.1-py3-none-any.whl

# Or install from source
git clone https://github.com/sahir247/VeilFrame.git
cd VeilFrame
pip install -e .
```

### Optional Model Downloads (verified live 2026-12-29)

| Model Family | Delivery | Verified Status |
|---|---|---|
| **U^2-Net-P, Document Segmentation (`fairscan-segmentation-model.tflite`), Deep Unblur (`Deblurring_0209_BCHW.tflite`)** | Bundled in APK | Ready offline with no download |
| **OCRia-nano v1.5.2 (5 packs, 17 artifacts)** | [`ocria-models-v1.5.2`](https://github.com/sahir247/VeilFrame/releases/tag/ocria-models-v1.5.2) + pinned Hugging Face fallback | All `17/17` GitHub Release assets match expected byte sizes & SHA-256 digests; `15/15` HF fallbacks return `HTTP 200` (`DOC_INTELLIGENCE` is GitHub Release only). ML Kit stays default OCR backend. |
| **ColorOS Lift & Shift (`image_matting_mobile.tflite`) & MODNet (`modnet.ncnn.bin`/`.param`)** | On-demand pinned raw GitHub primary + release fallback | Primary URLs return `HTTP 200` with exact byte sizes. Current `v2.3.1` release fallback URLs return `HTTP 404` because those files were not uploaded to `v2.3.1` (release CI attaches them for future `v2.3.2` publication). |
| **RIFE v4 (4 packs + fallback) & Real-ESRGAN / Upscale NCNN models** | On-demand Hugging Face / GitHub | All checked primary and fallback URLs return `HTTP 200`. |

---

## <img src="docs/images/icons/gui.svg" width="22" height="22" alt="" /> Desktop Graphical Interface (GUI)

VeilFrame includes a modern, high-performance desktop GUI built with PySide6 / Qt:

![VeilFrame GUI Overview](docs/images/veilframe_gui_overview.svg)

```bash
# Launch the desktop GUI
veilframe gui
# or directly:
veilframe-gui
```

---

## <img src="docs/images/icons/cli.svg" width="22" height="22" alt="" /> Terminal Command-Line Interface (CLI)

![VeilFrame CLI Overview](docs/images/veilframe_cli_overview.svg)

### CLI Command Reference

| Command | Action |
|---|---|
| `veilframe sanitize <video> -o <out>` | Multi-pass video privacy sanitization with 3-tier QualityGate audit |
| `veilframe video compress <video> [opts]` | Video compression, visual range trimming, scaling & platform presets |
| `veilframe image sanitize <image> -o <out>` | Deterministic image compilation with 5-Contract QualityGate |
| `veilframe image compress <image> [opts]` | Image compression, Lanczos-3 resize, EXIF scrub, rotation & grading |
| `veilframe image verify <image> <manifest>` | Cryptographic image provenance and bitstream verification |
| `veilframe image inspect <image>` | Deep inspection of image EXIF, XMP, IPTC, and embedded thumbnails |
| `veilframe folder scan <dir>` | High-performance selective directory analysis with configurable presets |
| `veilframe folder dupes <dir>` | 3-stage duplicate file detection with wasted space calculations |
| `veilframe folder stats <dir>` | Statistical size rollups, file type distributions, and directory depth |
| `veilframe folder export <dir> -o <out>` | Export comprehensive reports to interactive HTML, MD, JSON, CSV, TXT |
| `veilframe folder ai <dir> -o <out>` | Compile codebase into `.aibundle` v1, Markdown, HTML, JSON, or ZIP |
| `veilframe inspect <video>` | Deep inspection of container atoms, elementary streams, and GPS tags |
| `veilframe audit <ref> <trans>` | Independent visual-fidelity audit of reference vs transformed media |
| `veilframe verify <manifest>` | Standalone Ed25519 signature and SHA-256 bitstream verification |
| `veilframe doctor` | System diagnostic check for OS, Python, FFmpeg, and GPU encoders |

---

## <img src="docs/images/icons/presets.svg" width="22" height="22" alt="" /> Forensic Disruption Policy Presets

VeilFrame provides three mathematically calibrated presets for forensic sanitization:

| Feature / Policy Dimension | 5% Forensic Disruption | 10% Forensic Disruption | Privacy Clean |
|---|:---:|:---:|:---:|
| **Aggregate Policy Ceiling ($S_{\text{policy}}$)** | $\le 5.0\%$ | $\le 10.0\%$ | $0.0\%$ |
| **Spatial Geometry Ceiling ($\Delta_{\text{spatial}}$)** | $\le 2.0\%$ (99.8% Lanczos) | $\le 4.0\%$ (99.5% Lanczos, 2-4px crop) | $0.0\%$ (No crop/scale) |
| **Temporal Dynamics Ceiling ($\Delta_{\text{temporal}}$)** | $\le 1.0\%$ ($\pm 0.2\%$ speed) | $\le 2.0\%$ ($\pm 0.5\%$ speed) | $0.0\%$ (Preserved) |
| **Luminance Drift Ceiling ($\Delta_{\text{luma}}$)** | $\le 1.0\%$ (0.5% luma, 1.5% gamma) | $\le 2.0\%$ (0.8% luma, 2.5% gamma) | $0.0\%$ (Original) |
| **Chrominance Drift Ceiling ($\Delta_{\text{chroma}}$)** | $\le 1.0\%$ (2.0% sat) | $\le 2.0\%$ (3.0% sat) | $0.0\%$ (Original) |
| **Frequency Noise Ceiling ($\Delta_{\text{freq}}$)** | $\le 1.0\%$ (Gaussian Noise) | $\le 2.0\%$ (Bayer CFA PRNU) | $0.0\%$ (Disabled) |
| **DCT Hash Perturbation** | Off | Enabled ($\text{SSIM} \ge 0.95$) | Off |
| **Audio ENF Notch Filtration** | 50/60/100/120 Hz | 50/60/100/120 Hz | Off |
| **QualityGate: Mean SSIM** | $\ge 0.9500$ | $\ge 0.9000$ | $\ge 0.9500$ |
| **QualityGate: Worst-Case SSIM** | $\ge 0.8500$ | $\ge 0.8000$ | $\ge 0.8500$ |
| **QualityGate: Mean PSNR** | $\ge 30.0\text{ dB}$ | $\ge 28.0\text{ dB}$ | $\ge 30.0\text{ dB}$ |
| **Metadata & SEI NAL Scrub** | Full scrub | Full scrub | Full scrub |

---

## <img src="docs/images/icons/manifest.svg" width="22" height="22" alt="" /> Cryptographic Evidence Manifest

The following is an **illustrative evidence-manifest schema**, not a statement that every Android export produces it. The Android app currently hashes files and verifies signed update-style manifests against its app-pinned public key using platform-native Ed25519 JCA support (`minSdk = 33`, Android 13+); **it does not generate Ed25519 signatures for exported photos/videos, sign arbitrary manifests, or verify the SHA-256 of every ZIP member against a manifest**. Desktop/CLI signing and canonicalization must be validated independently from this mobile workflow:

```json
{
  "schema_version": "2.0.0",
  "media_type": "image",
  "input_sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
  "output_sha256": "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b",
  "contracts": {
    "privacy": "PASS",
    "geometry": "PASS",
    "fidelity": "PASS",
    "integrity": "PASS",
    "completeness": "PASS"
  },
  "signature": {
    "algorithm": "Ed25519",
    "public_key_fingerprint": "SHA256:...",
    "signature_bytes_base64": "..."
  }
}
```

---

## <img src="docs/images/icons/quickstart.svg" width="22" height="22" alt="" /> Building & Verification

### Android Mobile App
```powershell
# Build debug APK
.\gradlew.bat assembleDebug

# Run comprehensive unit test suite
.\gradlew.bat :app:testDebugUnitTest
```

### Python Desktop & CLI
```bash
# Run Python test suite
pytest

# Type checking and linting
ruff check .
mypy veilframe
```

---

## <img src="docs/images/icons/limitations.svg" width="22" height="22" alt="" /> Limitations & Non-Guarantees

1. **Privacy limits:** Metadata scrubbing, optional temporal noise, and selected PII masks do not prove camera anonymity or removal of every identifier. In particular, video FFmpeg noise is not a validated sensor-fingerprint removal method; missed detections, speech and contextual visual cues can remain.
2. **Extreme Adversaries:** Against manual human analysts with out-of-band context, visual surroundings that are left unredacted may still provide contextual clues.
3. **Lossless Bit-for-Bit Identity:** Bounded forensic signal perturbation intentionally modifies pixel values within strict perceptual budgets; for 100% bitstream identity preservation, select the privacy-preserving or identity-preserving mode.

---

## <img src="docs/images/icons/license.svg" width="22" height="22" alt="" /> License & Security

* **License:** [GNU General Public License v3.0 (GPL-3.0)](LICENSE).
* **Security Policy:** See [SECURITY.md](SECURITY.md) for vulnerability disclosure procedures and threat model documentation.

**JPEG codec attribution:** This software is based in part on the work of the Independent JPEG Group. The original-resolution JPEG encoder uses the classic libjpeg API from [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo/tree/7b4993786d856cbccabfc0ed2f923ba000e326cc), built from its pinned upstream source.
