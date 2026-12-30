# Android Workspaces & Studios

Detailed reference for the Android **2.3.2** app (API 33+ / ARM64-v8a). The [workspace catalogue](../../android/app/src/main/java/com/veilframe/app/navigation/WorkspaceRoute.kt) defines 17 routes; the HTML viewer opens from a file manager or from PDF Studio.

> **Offline-first:** Media processing runs on the device. Updates and optional model downloads use the network. HTML opens offline by default — only enable Internet for trusted content.

---

## Navigation Map

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'secondaryColor': '#111115', 'tertiaryColor': '#0E0E11', 'clusterBkg': '#0B0B0E', 'clusterBorder': '#27272A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart LR
    Home["VeilFrame Shell"]

    subgraph AI["AI & Vision"]
        UP["AI Upscaler"]
        ML["Motion Lab"]
        BG["Background Remover"]
        QR["QR Code Studio"]
    end

    subgraph Media["Media"]
        VS["Video Studio"]
        IS["Image Studio"]
        DS["Document Scanner"]
    end

    subgraph Docs["Documents"]
        PDF["PDF Studio (24 tools)"]
        HV["HTML Viewer"]
        MD["Markdown Studio"]
    end

    subgraph Privacy["Privacy"]
        VP["Video Sanitizer"]
        IP["Image Compiler"]
    end

    Home --> AI
    Home --> Media
    Home --> Docs
    Home --> Privacy
    PDF --> HV
```

---

## Brand Identity & Material 3 Expressive Shell

- **Bone Monolith `VF` identity:** Ships the **Obsidian** default launcher icon alongside **Bone**, **Floating**, **Capsule**, **Leica**, and **Mono** editions selectable in Settings (`AppIconManager`), paired with an automatic light/dark in-app emblem (`ic_veilframe_brand.xml`).
- **4-tier tonal ladder:** Borderless surface separation (`vf_container_lowest` → `vf_container_highest`) across studios, PDF tools, dashboards, and settings (`values/colors.xml`, `values-night/colors.xml`).
- **Predictive navigation:** `NavigationMotionController` delivers parallax-depth stacked page transitions synced with Android Predictive Back swipe previews.

---

## 1. AI Image Super-Resolution (Native NCNN)

Runs offline on **native Tencent NCNN C++ (`realsr_jni.cpp`)** with Vulkan GPU compute.

- **Models:** Real-ESRGAN x4plus, Real-ESRGAN AnimeVideoV3 (`2×`, `3×`, `4×`), DF2K, DF2K JPEG, and specialized face/document/denoise models. See [AI Upscale Model Catalog](AI_UPSCALE_MODEL_CATALOG.md).
- **Model-aware honest scales:** Enables only native scales supported by the active model without artificial multi-pass interpolation.
- **Tiled streaming & memory governor:** Smoothstep Hermite blending eliminates tile seams, backed by disk streaming sinks for ultra-high-resolution images.
- **Hardware coverage:** Validated on Qualcomm Snapdragon (Adreno 730/740) and MediaTek Dimensity (Dimensity 7300 Mali-G615 MC2) with dual Vulkan compute queues (`queueC=0`, `queueC=1`), FP16/FP32 modes, and adaptive tiling.

---

## 2. Motion Lab (RIFE v4 & Optical Flow)

Inspects video metadata off the UI thread and estimates temporary space using the planned frame size (capped at 1920 px on the long edge).

- **RIFE v4 neural synthesis:** Hardware Vulkan compute with CPU OpenMP fallback.
- **Target frame rate:** Defaults to **60 FPS**; the timing planner uses source timestamps and the selected cadence to place intermediate frames. Fixed `2×` or `4×` multipliers can yield different counts.
- **Optical flow fallbacks:** DIS and dense Farnebäck optical flow.
- **Review before saving:** Preview source and result playback before saving to the gallery or discarding.

---

## 3. Background Remover & ColorOS Lift & Shift

- **Multi-engine segmentation:** Bundled quantized NCNN U^2-Net-P plus downloadable MODNet (`matting_jni.cpp`) and **ColorOS Lift & Shift** (`RembgModel.COLOROS_LIFT_SHIFT`, `image_matting_mobile.tflite` via LiteRT 2.5.0 GPU delegate with XNNPACK CPU fallback).
- **Detail enhancement:** Morphological trimap generation and guided alpha filtering preserve fine hair and soft edge contours.
- **Interactive touch refine (`RefineBrushCanvasView`):** Brush and eraser tools with concentric stroke preview, two-finger pan/zoom gesture isolation, and non-destructive alpha editing.
- **Gallery export:** Transparent PNGs saved via Android 10+ MediaStore to `Pictures/VeilFrame`.

---

## 4. QR Code Studio (12 Modes, Animated QR & WeChatQR)

- **12 visual styles (`QrStyleRegistry`):** Basic, Bubble (default Circle finder), 2.5D Isometric, DSJ Cross (default DSJ finder), Image Fill, Image Backdrop, Image Resample (Floyd-Steinberg/subject dithering), Line Stripe (default Planets finder & independent inner/outer eye colors), Random Rectangle, Parametric Function, Style Function, and Connected Organic.
- **Style-aware controls:** Capability-filtered controls with inline tooltips (`i`), looping animated QR preview, and configurable frame limits (`12–360` frames).
- **ASCII & ASCII Image:**
  - **ASCII** defaults to **Letter** (or **Plain `##`**) rendered as an image so spacing and dark centers survive export. Defaults to `2048 px` (`4096 px` option). No TXT export.
  - **ASCII Image** converts a picture into a QR. Auto tries `⅓`, `½`, `½ + 25% tint`, `⅔`, and `⅔ + 40% tint` in order; manual settings stay locked. Leaving this style clears the source image.
- **Input & gestures:** Horizontal tab swipe; sliders and draggable controls keep their gestures. Still image pickers filter out videos; animated pickers accept animations and videos.
- **Verification:** Compares decoded output against the original payload with size retry and fallback decoding, including animated frames — preserving exact APNG/MP4 frame durations and rejecting incomplete dual-track animation cycles. Use full-size PNG when fine characters matter.
- **Live CameraX scanner:** OpenCV 5.1.0 DNN WeChatQRCode detector with animated corner-bracket reticle (`QrScanOverlayView`) and safe payload parsing across 11 formats (Wi-Fi, UPI, URLs, contacts, plain text).

---

## 5. PDF Studio Hub (24 Tools) & Vector Signature Pad

Organized into 4 sections (`ToolOperationRegistry.pdfOperations`):

| Section | Count | Tools |
|---|---|---|
| **Organize** | 6 | Merge, Split, Reorder, Rotate, Delete, Extract Pages (PDF or WebP/PNG/JPEG with custom DPI) |
| **Convert & OCR** | 9 | Compress, PDF to Image (ZIP or individual), Image to PDF, Extract Text & OCR (`36–360` DPI), PDF/Image to Excel/Word, Image to Searchable PDF, HTML to PDF, Office to PDF (DOCX with bundled metric-compatible `Carlito` fonts and hanging bullet indents, XLSX, PPTX, TXT) |
| **Security & Verify** | 7 | Verify PDF (PKIX/signature checks), Lock PDF (real AES-128 `V4/R4` & AES-256 `V5/R6` with split user/owner passwords and form-fill permissions), Unlock PDF, Watermark Studio, Visual Signature, Flatten PDF, PDF Metadata (DocInfo edit & XMP stripping) |
| **Print & Forms** | 2 | Print Studio (Booklet, 2-Up, 4-Up, Custom Grid, Cut & Stack, Cards, Mini-Zine, Crop & Resize, Bleed & Marks via vector `LayerUtility`/`PDFormXObject` + raster fallback), Fill Forms (AcroForm) |

- **Smooth Bézier signature pad (`SignaturePadView`):** Catmull-Rom cubic Bézier smoothing, velocity-sensitive stroke width tapering, single-tap dots, and `3.5×` supersampled PDFBox vector export.
- **High-res PDF to Image limits:** PNG/JPEG stream in `8 MiB` raster strips (up to `10,240 px` edge / `72 MP` per page). WebP requires a full bitmap (`8,192 px` / `40 MP`). Available memory can lower practical limits.
- **OCR backend:** ML Kit remains the default OCR backend; see [OCRia licensing & pack architecture](OCRIA_LICENSING_ARCHITECTURE.md) for optional OCRia packs.

### Opening and Converting HTML

1. Open a local `.html`, `.htm`, or `.xhtml` file via **VeilFrame HTML Viewer**, or go to **PDF Studio → HTML to PDF** (also accepts pasted markup).
2. Standalone pages open immediately. If linked local files are needed, **This page needs other files** opens with **Auto** selected — tap **Choose folder** to pick the containing folder (subfolders included).
3. To pick manually, choose **Show file names** → **Choose files myself** (useful when Android restricts folder selection), or **Continue without missing files**. Revisit via **Choose linked files** in PDF Studio or the viewer `⋮` menu.
4. If internet access is requested, VeilFrame asks after the file step. **Keep offline** blocks external fetches; only pick **Allow internet** for trusted pages (page scripts can send linked content externally).
5. **Open viewer** supports search, pinch zoom, text size, desktop layout, JavaScript toggle, and system print. Embedded PNG downloads up to `6 MiB` require confirmation and a save location.
6. For direct PDF export, pick A4 or US Letter in portrait or landscape and preview page one. Preview and export re-render the source. Use **Print / PDF** in the viewer for live DOM states. Split documents exceeding `50` pages.

**HTML limits:** `24 MiB` HTML, `64` linked files, `12 MiB` per linked file, `40 MiB` combined. Auto preserves folders; manual selection matches distinct filenames.

---

## 6. Document Scanner

- **Capture:** Submits immediately when focus/exposure are stable, otherwise allows up to `250 ms` for metering. The indicator stays active through capture and processing.
- **Page editing:** Rotate left/right and hold to compare with the original. General-purpose deblur runs first; **Deep Unblur** is an optional secondary per-page pass. Failed renders preserve the previous adjustment, and export waits for all pending edits.
- **QuadStabilizer:** EMA corner filtering ($\alpha = 0.4$, `48 px` tolerance, 4-hit hysteresis) eliminates viewfinder quad jitter.
- **Per-page adjust (`cv/color/ColorEngine`):** Exposure (`-2..+2` stops), Contrast (`0.5..2×`), Saturation (`0..2×`).
- **Progressive PDF export:** A4, Letter, or Legal with configurable margins and orientation.

---

## 7. Video Studio & Visual Compressor

Powered by FFmpegKit 8.1.9 (`ffmpeg-kit-full-gpl`, `--enable-libvidstab`) and Media3 ExoPlayer.

- **Preview behavior:** Seek anywhere on the timeline including `0:00`. Opening any tool pauses the main preview; Trim owns playback until dismissed.
- **Audio Extractor & Multi-Track Mixer:** Extract a selected time range of audio from video, or mix one or more added audio tracks onto a video with independent video/added-track volume controls and drag placement along the exported timeline. When playback speed differs from `1×`, speed is applied to both source video and source audio before mixing added tracks so tracks stay synced.
- **Universal YUV420p:** All export paths encode `-pix_fmt yuv420p` for broad hardware decoder and messaging-app compatibility.
- **Two-pass Pro EIS (`VideoStabilizerEngine`):** `vidstabdetect` → `.trf` trajectory → `vidstabtransform` + `unsharp`, with presets (`Handheld Walk`, `Action / Run`, `Cinema Pan`, `Tripod Lock`, `Fast 540p Mode`), tunable shakiness/accuracy/step/smoothing (`0–30`), `optzoom`, `gauss`/`opt` solvers, border keep/black fill, `bilinear`/`bicubic` warping, and virtual tripod lock.
- **Source-aware AI Auto-Reframe (`VideoReframeEngine`):** Skips targets already matching source aspect within `2.5%`, recommends alternate ratios (`4:5`, `1:1`, `3:4`, `4:3`, `16:9`, `9:16`), and writes quoted piecewise FFmpeg `crop` trajectories.
- **Tracked Video PII Auto-Redaction (`VideoPiiRedactionEngine`):** Adaptive keyframe sampling (`6–48` frames) across NCNN UltraFace/YOLOv8n, WeChatQRCode/ML Kit barcodes, and ML Kit OCR `PiiTextClassifier`; tracks moving targets, bridges short dropouts, coalesces static boxes, and stays inside filter budgets.
- **Verified exports & retry safety:** Document, HTML-image, and batch ZIP exports validate staged outputs before publication and keep retry tickets honestly when destination readback cannot be verified.
- **Presets & codecs:** Dual-thumb trimmer, size budgets (WhatsApp `16 MB`, Discord `25/50 MB`, Email `8/25 MB`, Web faststart), H.264 / H.265 / VP9 / AV1 in MP4, MKV, WebM, MOV, and AVI.

---

## 8. Image Studio & Multi-Modal AI PII Redactor

- **Compression & scaling:** Continuous quality (`1–100%`) with size estimation, multi-lobe Lanczos-3 resampling, aspect cropping (`Free`, `1:1`, `4:3`, `16:9`, `9:16`), Passport `600×600` preset, color grading, and EXIF scrubbing.
- **PII auto-detector (`PiiMultiModalDetector`):** UltraFace RFB-320 (faces), YOLOv8n (people, vehicles/plates, screens/laptops, phones/documents), WeChatQRCode + ML Kit (QR/barcodes), and ML Kit TextRecognition + `PiiTextClassifier` (emails, phones, Luhn-verified cards, UPI handles, SSN/PAN/national IDs, API keys/tokens, IPv4).
- **Redaction styles (`PiiRedactionDialog`):** Solid Black & Solid White (Layer C with `QualityGate` zero-residual check) plus Pixelate & Blur, with explicit confirmation before downgrading solid masks to visual obfuscation and per-item coverage notes retained across export.
