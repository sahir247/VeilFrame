# VeilFrame Public Roadmap

## Architectural Invariant (Permanent)

> **Providers measure. VeilFrame decides.**
>
> No transformation engine or metric measurement provider ever decides whether media passes. Pass/fail verdicts are owned strictly and exclusively by the independent, read-only `QualityGate`.

---

## Release Milestones & Architecture Status

### v2.3.2 — Android release candidate

The [release notes](RELEASE_NOTES.md) describe this branch. Published downloads are listed on [GitHub Releases](https://github.com/sahir247/VeilFrame/releases).

- **HTML and PDF.** Open a single HTML, HTM or XHTML document. Auto looks up references inside a selected folder. Manual selection and skipping are available. Optional internet access is decided after file selection. The viewer includes Find, zoom, desktop layout, script controls, PNG saving and printing. PDF preview and export share the same settings and 50-page limit.
- **QR Studio.** Swipe between tabs without stealing slider gestures. ASCII offers Letter and Plain `##`. ASCII Image adds automatic or manual protection. Both default to 2048 px. Static image pickers are separate from animated inputs.
- **Video and scanner.** Editing tools pause the main video. Stable focus and exposure permit immediate capture. Unsettled shots prompt a retry after the decision window. Page editing includes rotation, hold-to-compare and opt-in Deep Unblur.
- **Runtime.** Reduce transient buffers in photo and PDF workflows, limit VeilNet CPU tile sizes, and avoid double retries after a backend fallback.
- **Android 13+ Platform Baseline (`minSdk = 33`, `versionCode = 232`)**:
  - Raised minimum SDK from API 26 to API 33, requiring native JCA Ed25519 signature verification and scoped Android 13+ media permissions without legacy fallbacks.
  - Rejects raw update manifests missing a valid Ed25519 signature (`ManifestSignatureStatus.Absent` / `Invalid`).
- **24-Tool PDF Studio, Vector Print Studio & Security Hardening**:
  - Fixed real AES-128 encryption (`StandardProtectionPolicy.isPreferAES = true`) with split user/owner passwords and independent form-fill permissions.
  - Added PDFBox `LayerUtility` / `PDFormXObject` vector imposition in Print Studio alongside raster DPI/JPEG/bleed export (`36–600 DPI`, `4,096 px` edge cap).
  - Upgraded PDF to Image (manual selection, ZIP/individual export, DPI/scale/max-edge/custom px) and shared `VfDpiSelectorSection` across Image Studio (`36–1200 DPI`), Image to PDF, Document Scanner, and Extract Text & OCR (`36–360 DPI`).
  - Hardened `PdfFormFiller`, `PdfSigner`, `PdfUnlocker`, `TextExtractor`, `PdfMetadataManager` (XMP clear), `PdfMerger`, `PdfCompressor`, and `PdfWatermarker`.
  - Closed DOCX `Carlito` (Calibri metric-compatible) font and `w:ind`/`w:numPr/w:ilvl` hanging bullet indent gaps.
- **Compose UI Truncation Fixes, Keyboard Dismiss & Motion Lab Capacity**:
  - Eliminated fixed-height inner scroll clipping in portrait `PdfExtractPagesComposeScreen` (unified `LazyVerticalGrid` header + pinned footer) and narrow-row truncation in Print Studio margin/gutter fields, Background Remover engine chips/portrait drawer, Image Studio flip/blur chips, and Video Studio crop flip chips.
  - Added global IME hide + clear focus on outside tap and inline search fields.
  - Enforced Motion Lab streaming timing (`StreamingFractionMatrix` / `LazyVfrPresentationList`) and upfront disk capacity checks (`MotionLabDiskBudget.requireUpfrontJobFit`).
- **Release packaging.** The Android target is ARM64. Desktop, macOS and Python builds depend on changes to those sources. The prior packages remain on the 2.3.1 release page.

### v2.3.1 (Previous Release)
- **VeilNet-Nano On-Device Neural PRNU Purification (`VeilNetNanoNative`, `veilnet_jni.cpp`)**:
  - 8,643-parameter FP16 NCNN model (17.62 KB binary) bundled directly in assets, operating with dilation-4 wide-band de-correlation to scramble camera-specific sensor fingerprints and AI attribution manifolds.
  - Seam-free 480px core sliding tiling with 16px reflection halos supporting arbitrary 4K/8K/50MP+ resolutions.
- **Fused Coarse-Grid Isotropic Remap & Chroma Decorrelation**:
  - Uniform isotropic 0.8% inward scaling ($s_x = s_y = 0.992$) eliminating 6-strip block sPCE leakage from 113.04 down to 4.08 (< 8.0 ceiling) with 100% native resolution and zero aspect distortion.
  - Sub-pixel $3\times 3, \sigma=0.65$ Cr/Cb chroma Gaussian smoothing and luminance S-curve micro-contrast LUT defeating ResNet50 surrogate juries.
- **Zero-Bundle On-Demand Model Policy**:
  - RIFE optical flow models (v4.15-lite, v4.22-lite, v4.25, v4.26) and ColorOS Lift & Shift (`image_matting_mobile.tflite`) hosted on GitHub and downloaded on demand via Model Manager or mode selection, eliminating ~55 MB of APK bloat.
- **Bundled In-App Forensic Validation Report (`VEILFRAME_FORENSIC_VALIDATION_REPORT.md`)**:
  - Comprehensive Dresden camera database audit proving |sPCE| < 5.0 and strip sPCE < 8.0 with PSNR > 39.5 dB and SSIM > 0.975.
- **Native Memory Hardening & Zero-Emoji Standard**:
  - Scoped OpenCV Mat and Bitmap recycling, thread-safe JNI mutex synchronization, and strict zero-emoji SVG icon standard across documentation.

### v2.3.0 — November 2026 Post-Release Enhancements
- **Multi-Modal Photo & Video PII Auto-Redaction (`PiiMultiModalDetector`, `VideoPiiRedactionEngine`)**:
  - Unified UltraFace RFB-320 + YOLOv8n (`FACE`, `PLATE`, `SCREEN`, `CARD`, `PERSON`) + WeChatQRCode/ML Kit barcodes (`BARCODE`) + ML Kit OCR `PiiTextClassifier` (`TEXT_PII`) across Photo Studio and dense keyframe tracking in Video Studio (velocity-predicted association, dropout bridging, swept sub-intervals, and late-frame preservation).
  - Selectable obfuscation modes (`Solid Black`, `Solid White`, `Pixelate`, `Blur`) via shared `PiiRedactionDialog`, plus removal of upscaler model-manager shortcut buttons from Photo and Video Studios.
- **Two-Pass Pro Video Stabilization (EIS) & Source-Aware AI Auto-Reframe**:
  - Upgraded EIS (`VideoStabilizerEngine`, `VideoEisConfig`, `VideoEisDialog`, `MediaProcessor`) to full two-pass FFmpeg `libvidstab` (`vidstabdetect` → `vidstabtransform` + `unsharp`) with 6 scenario presets, `gauss`/`opt` path solvers, virtual tripod lock, `optzoom`, `bilinear`/`bicubic` interpolation, and 540p fast mode.
  - Upgraded `VideoReframeEngine` & `VideoReframeDialog` to inspect source aspect ratios, disable redundant same-ratio options (such as 9:16 on 9:16 video), offer multi-target ratios (`9:16`, `4:5`, `1:1`, `3:4`, `4:3`, `16:9`), and quote piecewise expressions safely for FFmpeg `-vf`.
- **Background Remover ColorOS Lift & Shift Mode (`ColorOsMattingPlugin`)**:
  - Added `RembgModel.COLOROS_LIFT_SHIFT` (`RembgMode.LIFT_AND_SHIFT`) backed by `image_matting_mobile.tflite` on LiteRT GPU delegate with CPU XNNPACK fallback exclusively inside Background Remover (isolated from Video Studio).
- **QR Code Studio Overhaul (`QrStyleRegistry`, `ScanabilityValidator`, `AnimatedMediaHelper`)**:
  - 12 capability-gated styles with corrected defaults (`Bubble` Circle, `Line` Planets, `DSJ`), `Line` inner/outer eye color split fix, improved `IMAGE_RESAMPLE` subject dithering & `D25` scannability, pure SVG vector export fixes, `WeChatQRCode` primary + ML Kit fallback verification, calibrated contrast reporting, continuous looping animated preview with configurable `12–360` frame budget, inline `i` tooltips, `OpenDocument` multi-media picker (photo/GIF/WebP/video), `"Animated"` naming, and full exit teardown.
- **M3 Expressive Tonal Hierarchy & Stacked Predictive Back (`NavigationMotionController`)**:
  - Applied a 4-tier surface-container tonal ladder across all Android layouts with stacked-page navigation transitions synchronized to Predictive Back gestures.

### v2.3.0 — Release history
- **Motion Lab RIFE v4 AI Neural Frame Synthesis & 60 FPS Target**:
  - Neural frame interpolation powered by RIFE v4 model, pairing with OpenCV DIS and Farnebäck algorithms.
  - Dedicated default 60 FPS interpolation mode with dynamic temporal spacing ($t=0.5$ or $t=0.25, 0.5, 0.75$).
- **Complete NCNN Native C++ Migration & ONNX Elimination**:
  - Full eradication of ONNX Runtime dependencies across Android.
  - Quantized U^2-Net-P matting and UltraFace PII detection running natively via NCNN JNI C++ binaries.
- **Physical Hardware & Vulkan Compute Validation**:
  - Validated on Qualcomm Snapdragon (Adreno 730/740) and MediaTek Dimensity 7300 (Mali-G615 MC2).
- **PDF Studio & Signature Smoothing**:
  - Expanded PDF Studio Hub into a 24-tool Compose workspace (4 sections; earlier v2.3.0 launched as a 10-card XML grid).
  - High-precision Catmull-Rom / Bézier vector signature pad with velocity-based stroke tapering and 3.5× supersampling.
- **Background Download Engine & Permission Hardening**:
  - Foreground download service with silent in-dialog progress and auto-promotion to notifications on backgrounding.
  - Native Android 13+ runtime notification prompt on initial launch.

### v2.2.9 (Archived)
- **14 Canonical Workspaces & Modular Shell Architecture ([ADR 0004](docs/adr/0004-android-ui-redesign-architecture.md))**:
  - Full catalog: Image Studio, Video Studio, QR Code Studio, Document Scanner, Background Remover, AI Image Upscaler, Image Cleaner, Video Cleaner, Image Quality, Folder Scanner, AI Context Bundler, Offline Markdown Studio, Cryptographic Provenance, and Motion Lab.
  - Intent-first launcher, responsive 2-column catalog grid with keyword synonym search, and unified Library.
- **Material 3 Expressive UI v3.0 ("Quiet Intensity") ([ADR 0005](docs/adr/0005-m3-expressive-design-system.md))**:
  - Material Components 1.14.0 foundation with surface-container ladders (Lowest to Highest) across light, dark, and true `#000000` AMOLED modes.
  - Physics-based spring dynamics (`VfSprings v3.1` with immutable `SpringSpec` architecture) and reduced-motion contract.
  - Centralized `WorkspaceInsets` contract applying edge-to-edge padding across all 14 workspace roots.
- **Motion Lab (14th Native Workspace — Alpha) ([ADR 0007](docs/adr/0007-motion-lab-optical-flow-synthesis.md))**:
  - Optical flow frame synthesis (DIS & Farnebäck) generating 2× and 4× FPS video interpolation.
  - Pairwise flat memory management, temporary scratch cleanup, and direct export to MediaStore (`Movies/VeilFrame`).
- **Video Studio & Compressor Modernization**:
  - Sub-100ms instant preview via direct URI handoff to Media3 ExoPlayer.
  - Guaranteed YUV420p output encoding (`-pix_fmt yuv420p`) across all export paths.
- **QR Code Studio EFQRCode 7.0.3 Parity & Vector SVG ([ADR 0003](docs/adr/0003-efqrcode-parity-architecture-and-verification.md))**:
  - Parity normalization (`effectiveDesignForMode()`), pure XML Vector SVG and Animated SVG export, on-device decode-first fallback, and 2×2 responsive action grid.
- **Document Scanner QuadStabilizer & Adjust Dialog ([ADR 0008](docs/adr/0008-insets-contract-and-camera-stabilization.md))**:
  - Real-time EMA corner smoothing (α=0.4) with 48px tolerance, and per-page interactive Adjust dialog (`ColorEngine`).
- **AI Image Upscaler Native NCNN / RealSR Engine & Model-Aware UI ([ADR 0006](docs/adr/0006-cv-governance-dynamic-memory.md))**:
  - Native Tencent NCNN Vulkan C++ engine (`realsr_jni.cpp`) with multi-threaded CPU fallback and zero ONNX runtime in upscale.
  - Pinned verified models (`Real-ESRGAN x4plus`, `AnimeVideoV3` 2×/3×/4×, `RealSR DF2K 4×`, `RealSR DF2K JPEG 4×`, `Real-ESRGAN HFA2k 4×`).
  - Model-aware honest scale factors (2×, 3×, 4×), fail-closed downloads, and SHA-256 verification.
- **AI Context Bundler Depth Bounds & Markdown Multi-Format Export**:
  - Explicit `--max-depth` controls bounding recursive directory traversal.
  - Unified "Save As" menu (MD/PDF/DOCX) and light/dark PDF theming.
- **In-Tree Custom OpenCV SDK & WeChatQRCode Integration**:
  - Native build targeting NDK r27b (`27.2.12479018`) for `arm64-v8a` and `x86_64` (upgraded to OpenCV `5.1.0` in `:opencv-sdk`) with fail-closed SHA-256 verification.
  - 34 Phase B6 cancellation checkpoints across heavy vision loops.

### v2.2.8 (Previous Release)
- **QR Code Studio (8th Tool)**: 11 artistic visual rendering styles, live CameraX viewfinder scanner, and 11-format safe payload parser.
- **WhatsApp Status 16 MiB Ceiling**: Iterative dynamic rate control loop and bounded DAR validation guaranteeing outputs under 16 MiB.
- **AMOLED Dark Theming & UI**: Per-Activity lifecycle theming with true `#000000` dark surfaces and pure vector SVG iconography.
- **Image Studio Passport Preset**: 600×600 px document export preset with strict 1:1 cropping and proactive bitmap recycling.
- **Floating Action Dock**: 4-stage reactive controller with bottom-scroll auto-hide and folder picker bindings.

### v2.2.7 (Previous Release)
- **WhatsApp Status Bounded Resolution Architecture**:
  - Decoupled resolution scaling from forced 9:16 aspect ratio: HD (1280×720) and FHD (1920×1080) bounded limits.
  - Deterministic DAR preservation for Original aspect mode across all standard ratios without cropping or distortion.
  - On-demand aspect cropping for explicit target ratios and strict even integer dimensions invariant `(dimension / 2) * 2`.
- **Video Studio Constraints & State Invariants**:
  - Honest estimation: eliminated phantom calculations when empty, displaying "No video selected" and "Select a video to calculate".
  - Rigid mutual exclusivity: WhatsApp Status enforces MP4 + H.264 locking; GIF reverts to Auto (CRF) and disables/mutes audio.
  - Empty state tool gray-out: edit tools and audio chip group disabled with `alpha = 0.38f`.
- **Floating Action Dock State Machine**:
  - 4-stage reactive controller (`EMPTY` $\to$ `READY` $\to$ `PROCESSING` $\to$ `COMPLETED`).
  - Saved state indicator with 2.5s auto-revert timer and `onEditApplied()` state reset.
- **Image Studio Passport (600×600) Preset**:
  - Dedicated 1:1 aspect constraint and exact 600×600 px document export sizing for official compliance.
- **AMOLED Dark Theming & UI Modernization**:
  - Strict "AMOLED Dark" styling, Dynamic Color awareness notice, post-inflation theme application.
  - 24dp card corner radii and categorical reorganization (`MEDIA STUDIOS`, `PRIVACY CLEANERS`, `FORENSICS & AI`).
- **2025–2026 AI Super-Resolution Catalog**:
  - Expanded lineup: SAT-light 2×/4×, SAFMNv3 2×/4×, Real-SAFMN++ 4×, ESPAN 4×, PFT-light 4×, DRCT 4×, PlainUSR 4×.
  - Real-ESRGAN General 4× re-labeled to "Legacy Standard", with reference-only models filtered from device pickers.
- **Adaptive AI Inference Architecture (Zero QNN)**:
  - Benchmark-driven execution planning across NNAPI and CPU/XNNPACK backends.
  - Progressive worker concurrency and adaptive thermal step-downs.
  - Decoupled Java heap and native memory budgets with zero-worker edge-case rejection.
  - Complete elimination of Qualcomm QNN SDK code, headers, and dependencies.

### v2.2.6 (Previous Release)
- **AI Image Upscaler Subsystem**: 7th tool running on-device super-resolution with Point 7 models (Real-ESRGAN 2×/4×, Anime 4×, Lanczos, Bicubic, Nearest) and tiled Hermite feathering.
- **Accurate File Size Estimation**: Exact 24-bit DWORD scanline padding (`((24 * w + 31) / 32) * 4`), resolving BMP size over-estimation bugs, and calibrated multi-format models.
- **Video Studio & Compressor**: Added Slow, Medium, and Fast compression presets, video rotation, canvas flip, 4:3/3:4 aspect, and custom margin crop slider (0–40%).
- **Image Studio Scale > 100%**: Main workspace live preview zoom with full-resolution export memory safeguards.

### v2.2.5 (Previous Release)
- **Native GPL FFmpegKit**: Upgraded Android video engine to native GPL `FFmpegKit 8.1.7` bundling `libx264` and `libx265`, dropping Python/Chaquopy from Android.
- **Video Studio Colour Grading**: 15 cinematic profiles with 60fps hardware-accelerated live preview rendering.
- **Target File Size Quality Solver**: Automated iterative binary search optimizer under non-negotiable size ceilings.
- **Studio Modernization**: Reorganized output settings card, text watermark studio (12 fonts, 16 colors, 9-point anchoring), multi-container export (MP4, MOV, MKV, WebM, AVI, GIF), multi-codec suite, and audio channel remixing.

### v2.2.4 (Previous Release)
- **APK Signature Scheme V2/V3**: Exclusively uses V2/V3 block-level signing, disabling legacy V1 JAR signatures and preventing `META-INF/MANIFEST.MF` verification failures.
- **Strict Release Pipeline Integrity**: Build pipeline rejects unsigned APK fallbacks and validates release signatures against actual `minSdkVersion 26`.
- **Mobile Image Studio**: Comprehensive mobile image editing studio with smart compression, aspect-ratio cropping, custom scaling, EXIF scrubbing, artistic color grading, and lossless rotation.
- **Mobile Video Compressor**: Interactive video compression suite featuring visual timeline range trimming (with dual-thumb controls for arbitrary span selection), platform target presets, resolution scaling, and playback speed adjustment.
- **Target Compression Profiles**: Preconfigured compression targets for Web, Discord, Email, and WhatsApp with real-time target estimation.
- **Unified Cross-Platform Core Engine**: Complete parity across Android Chaquopy runtime, desktop PySide6, and terminal CLI.

### v2.2.3 (Previous Release)
- **Status Bar Window Inset Handling**: Zero toolbar clipping under system status bars, camera cutouts, and display notches.
- **Dedicated Release Signing Identity**: Configurable release keystore preventing package update conflicts on manual and in-app updates.
- **In-App Updater CDN Redirect Following**: Follows multi-hop AWS S3 CDN redirects and automatically resumes install upon unknown sources authorization.
- **Dynamic Container Format Matching**: Format chips dynamically match selected video (.mp4, .mkv, .webm) and image (.jpg, .png, .webp) extensions.
- **Batch Folder Processing**: Cleans folders with mixed media formats and packages results into organized ZIP archives.
- **Dynamic Privacy Impact Card**: Real-time privacy profile and sanitization preview before execution.
- **Empty vs. Mounted Target UI**: Clean empty state and mounted details with active Change/Clear controls (no disabled Clear buttons).
- **Collapsible Execution Monitor**: Clean telemetry progress metrics with expandable monospace console.
- **Context-Aware Action Dock**: Transitions through Select Target, Execute, Cancel, and Run Another.
- **Persistent Tool Preferences**: Remembers configured options per engine across app launches.

### v2.2.2 (Previous Release)
- **Mobile Usability & UX Refinements (v2.2.2)**:
  - **Adaptive Mobile HTML Reports**: CSS `@media` breakpoints, `.table-responsive` touch-scroll wrappers, compact directory tree padding, and mobile hash truncation.
  - **Real Target Path Reporting**: Scanned directory display path preserved end-to-end without internal Android sandbox cache leakage.
  - **High-Contrast State Affordances**: Dynamic `ColorStateList` with luminous checked chip highlights, high-contrast text, checkmark icons, and clear switch states.
  - **Zero-Clipping Action Buttons**: Responsive wrapping action controls and compact padding across all mobile device viewports.
  - **Dynamic GitHub Changelog Sync**: Automatic release notes sync from repository manifests and GitHub Releases with offline caching.
  - **System-Wide Light / Dark Mode**: Full Material 3 `DayNight` theme toggle with persistent preferences.
- **Mobile Architecture & In-App Updates (v2.2.1)**:
  - **App Shell & 4 Dedicated Tool Workflows**: Home launcher dashboard with isolated workflows for AI Bundle, Video Cleaner, Image Cleaner, and Folder Scanner.
  - **In-App Update Engine**: Monotonic integer `versionCode` comparison, streaming SHA-256 integrity verification, and package archive inspection.
  - **JobState Machine & Persistent Sessions**: 8-phase state machine with session preservation across Home navigation.
  - **True SAF Recursive Directory Traversal**: Recursive document streaming into local staging workspace.
- **Quad-Domain Architecture (Video, Image, Storage, AI Context)**:
  - **Video Sanitization Pipeline**: Multi-pass container atom stripping, SEI NAL removal, Bayer CFA PRNU dither, 2D DCT block perturbation, and acoustic ENF mains notch filtration.
  - **Image Privacy Compiler**: Multi-layer deterministic compilation pipeline (Layer A Container Sanitization, Layer B Representation Normalization, Layer C Isolated Semantic Redaction).
  - **Folder Analyzer & Duplicate Scanner**: High-performance selective directory analysis with zero unselected I/O overhead, SQLite indexing repository, parallel streaming cryptographic hashing, and 3-tier staged duplicate detection.
- **Independent 5-Contract QualityGate**:
  - Privacy Contract: Zero residual facial, plate, text, or QR/barcode detections across independent probes.
  - Geometry Contract: Exact preservation of spatial canvas dimensions ($\|Observed - Expected\|_\infty = 0$).
  - Fidelity Contract: Strict pixel preservation in non-redacted areas ($D_{TV} \le \text{budget}$, $\text{SSIM} \ge \text{target}$).
  - Integrity Contract: Strict alpha binary quantization ($\alpha \in \{0, 1\}$) with zero anti-aliasing edge leaks.
  - Completeness Contract: Complete structural bounding-box coverage across all requested regions.
- **Independent Red-Team Probe Suite**:
  - 7 Level-3 Fingerprint-Distinct probes (Face, License Plate, OCR Text, QR/Barcode, Container Residuals, Alpha Fringe, Palette Indexing).
- **3-Mode Segmented PySide6 GUI**:
  - Modern desktop interface with real-time `Video Sanitizer`, `Image Privacy`, and `Folder Analyzer` mode switchers, live animated progressive directory tree, pulsing telemetry progress bar, and clipboard context menus.
- **Full SHA-256 Cryptographic Integrity & Multi-Format Reporting**:
  - Full 64-character SHA-256 hash preservation across all reports with interactive one-click copying.
  - Interactive HTML dashboard reports with client-side live search, Markdown inventory tables, JSON, CSV, and formatted text.
  - Automated standard folder naming: `<scanned_folder_name>_scan_report.<ext>`.
- **Cryptographic Provenance**:
  - RFC 8785 Canonical JCS JSON manifests bound with Ed25519 digital signatures and SHA-256 bitstream digests.
  - Ephemeral and persistent signing modes with pinned public key fingerprints.
- **Unified CLI Suite**:
  - Complete CLI commands (`veilframe sanitize`, `veilframe image sanitize`, `veilframe image verify`, `veilframe image inspect`, `veilframe folder scan`, `veilframe folder dupes`, `veilframe folder stats`, `veilframe folder export`, `veilframe doctor`, `veilframe presets`).

---

### Longer-term milestones for Hardware Acceleration, ML Segmentation & Desktop Architecture
- **Hardware Security Module (HSM) Integration**: Direct PKCS#11 HSM support for enterprise cryptographic audit signing of RFC 8785 manifests.
- **Deep Learning Portrait Segmentation**: Completed via NCNN `U^2-Net-P` / `MODNet` and LiteRT `2.5.0` ColorOS Lift & Shift (`image_matting_mobile.tflite`), superseding earlier ONNX plans.
- **Multi-Parser Container Consensus**: Multi-engine cross-validation of container syntax using `ffprobe`, `MediaInfo`, and native Rust bitstream parsers.
- **Zero-Copy GPU Paths**: Direct GPU texture sharing and shader-based color transforms for high-throughput batch media processing.
- **Audit Reproducibility CLI**: `veilframe audit-reproduce <audit_bundle_dir>` for 1-click deterministic re-verification of transformation manifests.


---

## Desktop Evolution & Native Architecture Planning

### Cross-Platform Desktop UI Complete Redesign (Windows, macOS, Linux)
- **Complete Client Re-architecture in a Native/Systems Language**:
  - Planning an end-to-end rewrite of the desktop user interface and core runtime in a dedicated systems language (such as Rust / Swift / C++ / Flutter) to replace Python/PySide6.
  - **Native OS Integration**: Native titlebars, Mica/Fluent design on Windows 11, Liquid Glass/Cocoa integration on macOS, and native Wayland/GTK4 client decorations on Linux.
  - **Zero-Copy Native Media Pipelines**: Direct GPU-accelerated video decoding/encoding pipelines (DirectX 12 / VideoToolbox / VA-API) with zero intermediate memory copying.
  - **Minimal Distribution Footprint**: Self-contained, statically-linked native executables with near-instant startup time and ultra-low RAM footprint.
