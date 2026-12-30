# System Architecture: VeilFrame

Authoritative architecture reference for **VeilFrame** (`2.3.2` Android source / build `232`, `minSdk = 33`, `targetSdk = 36`, `compileSdk = 37`, plus companion Python Desktop/CLI). For quick orientation start at [README.md](README.md); for feature workflows see [Android Workspaces](docs/guides/ANDROID_WORKSPACES.md) and [Desktop & CLI](docs/guides/DESKTOP_AND_CLI.md).

> **Core Invariant — "Providers measure. VeilFrame decides."**
> Transformation engines, neural models, and red-team detectors never control gate thresholds or declare their own success. Pass/fail verdicts belong exclusively to the independent, read-only **`QualityGate`**.

---

## 1. Platform Topology

VeilFrame separates native mobile execution from desktop/CLI pipelines so each platform uses its strongest local runtime with zero cloud uploads.

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'clusterBkg': '#0B0B0E', 'clusterBorder': '#27272A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart TD
    subgraph Core["Shared Principles"]
        INV["Sovereign QualityGate · Explicit Budgets · Fail-Closed IO"]
    end

    subgraph Android["Android App (API 33+ · ARM64-v8a · Kotlin / C++)"]
        SHELL["Compose M3 Expressive Shell\nHome · Tools · Library · 17 Routes"]
        MENG["Native Media & CV\nFFmpegKit 8.1.9 · Media3 1.11.1 · OpenCV 5.1.0"]
        ML["Neural Inference (Zero ONNX / Zero QNN)\nNCNN + Vulkan · LiteRT 2.5.0"]
        DOC["Documents & Web\nPDFBox 2.0.27 · POI 6.0.0 · WebView Sandbox"]
        UPD["Updates\nPlatform JCA Ed25519 Manifest Verifier"]
    end

    subgraph Desktop["Desktop GUI & CLI (Python 3.11+ · PySide6 / Qt)"]
        DENG["MediaBackend\nDesktop FFmpeg (NVENC/QSV/AMF/VT)"]
        IMG["Image Privacy Compiler\nLayers A/B/C · 7 Probes · 5 Contracts"]
        FS["Folder Forensics & .aibundle v1\nos.scandir() · SQLite · AST · Secret Masking"]
        SIG["Provenance\nRFC 8785 JCS + Ed25519 Signing"]
    end

    Core --> Android
    Core --> Desktop
    style INV fill:#18181B,stroke:#FF5520,stroke-width:1.75px,color:#F4F4F5
```

- **Zero Chaquopy, zero ONNX Runtime, zero QNN** in the Android APK (`ndkVersion = "27.2.12479018"`).
- **Scoped storage only:** SAF/system pickers (`content://`), no `WRITE_EXTERNAL_STORAGE` or `MANAGE_EXTERNAL_STORAGE`, fail-closed atomic export handoff.
- **Trust boundary:** Android verifies signed update manifests (`update.json`) via platform-native Ed25519 JCA; it does **not** generate Ed25519 signatures for media exports or authenticate individual ZIP members. Desktop/CLI signing is a separate contract.

---

## 2. Mobile Shell, Compose M3 Expressive & 24-Tool PDF Studio

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'clusterBkg': '#0B0B0E', 'clusterBorder': '#27272A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart TD
    Root["App Shell Root\nInsets · NavigationMotionController · BackSession"]
    Root --> H["Home\nIntent Launcher · Quick Tools"]
    Root --> T["Tools\n17 Routes · 24 PDF Ops · Search"]
    Root --> L["Library\nRecent · Scanner Sessions · Exports"]

    T --> IS["Image Studio\nMulti-Modal PII · Lanczos-3"]
    T --> VS["Video Studio\nAudio Mix · EIS · Auto-Reframe · PII"]
    T --> PDF["PDF Studio\n4 Categories · Vector Print · AES-128/256"]
    T --> QR["QR Studio\n12 Styles · Animated · WeChatQR/ML Kit"]
    T --> DS["Document Scanner\nOpenCV 5.1.0 · QuadStabilizer"]
    T --> ML["Motion Lab\nRIFE v4 60 FPS · Optical Flow"]
    PDF --> HV["HTML Viewer & PDF Renderer\nOfflineHtml Sandbox"]

    style Root fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
```

### Shell & Invariants
- **UI framework:** Jetpack Compose + Material 3 Expressive (`1.5.0-beta02`, `compose-bom:2026.09.00`), 4-tier tonal ladder (`vf_container_lowest` → `vf_container_highest`), responsive `FlowRow` wrapping, unified `VfDpiSelectorSection`, and `vfClearFocusOnTapOutside`. Hardware canvases (`SignaturePadView`, `PdfSignCanvasView`, `RefineBrushCanvasView`) stay wrapped via `AndroidView`.
- **Brand & launcher icons (`AppIconManager`):** 6 `<activity-alias>` entries (`Obsidian` default, `Bone`, `Floating`, `Capsule`, `Leica`, `Mono`) enabling the target alias before disabling others so a valid `LAUNCHER` always remains active, paired with automatic light/dark `ic_veilframe_brand.xml`.
- **Navigation decoupling:** `WorkspaceRoute` stays decoupled from batch-execution `ToolMode` state machines; `BackActionResolver` + `BackSession` + `NavigationMotionController` drive Predictive Back card reveals.
- **Verified save tickets (`PdfPendingSaveStore`, `HtmlImageSave`, `VideoStudioExportExecutor`):** Non-destructive `peek()`, off-UI-thread staging, readback integrity verification, and ZIP entry-set validation. Unverified saves keep their indexed retry ticket and report `verified = false` honestly instead of claiming success.
- **24-tool PDF Studio (`ToolOperationRegistry.pdfOperations`):**
  - `Organize` (6), `Convert & OCR` (9), `Security & Verify` (7), `Print & Forms` (2).
  - Real **AES-128 (`V4/R4`) & AES-256 (`V5/R6`)** via `PdfSecurityManager` (`StandardProtectionPolicy.isPreferAES = true`, split user/owner passwords, form-fill permissions).
  - **Print Studio (`ImpositionPdfExporter`):** PDFBox `LayerUtility` / `PDFormXObject` vector imposition preserving selectable text, `nonClosingOutput` stream safety, quarter-turn cropBox alignment, and raster bleed fallback (blocking vector export when bleed `> 0.5 pt`).
  - **DOCX rendering (`DocxStyledRunHelper`, `OpenXmlDocumentParser`, `DocxToPdfRenderer`):** Bundled `Carlito` metric-compatible fonts with fail-closed `OfficeVisibleFonts` fallback and `w:ind`/`w:numPr/w:ilvl` hanging bullet indentation.
  - **PDF to Image:** PNG/JPEG stream in `8 MiB` raster strips (`10,240 px` / `72 MP`); WebP uses full-page bitmaps (`8,192 px` / `40 MP`).
  - **Optional OCRia-nano `v1.5.2` (`OcrModelPack`):** 5 SHA-256-pinned packs on prerelease tag `ocria-models-v1.5.2`; ML Kit remains default (`MIGRATION_GATES_PASSED = false`).

---

## 3. Native AI, Matting, Motion & QR Subsystems

### AI Image Upscaler (`com.veilframe.app.upscale.*`)
- **Engine:** Native Tencent NCNN C++ (`realsr_jni.cpp`) with dual Vulkan compute queues (`queueC=0`, `queueC=1`), FP16/FP32 discovery, and multi-threaded CPU fallback. Zero ONNX / zero NNAPI / zero QNN.
- **Dynamic memory governor & streaming:** Evaluates live `MemAvailable` independently across Java and native budgets:
  $$\text{JavaSafeWorkers} = \max\!\left(0, \left\lfloor \frac{\text{JavaBudget}}{\text{JavaPerWorker}} \right\rfloor\right),\quad \text{NativeSafeWorkers} = \max\!\left(0, \left\lfloor \frac{\text{NativeBudget}}{\text{NativePerWorker}} \right\rfloor\right)$$
  $$\text{candidateWorkerUpperBound} = \min(\text{memorySafeWorkers}, \text{providerSafeWorkers}, \text{eligibleTileCount}, \text{benchmarkSearchLimit})$$
  Tracks $\text{scalingEfficiency}(N) = \frac{\text{throughput}(N)}{N \times \text{throughput}(1)}$. Large canvases stream horizontal bands directly to disk via `StreamingPngWriter`.

### Background Matting & Motion Lab
- **Matting (`RembgModel`):** Bundled `U^2-Net-P` (`matting_jni.cpp`) plus downloadable `MODNet` (`modnet.ncnn.{bin,param}`) and **ColorOS Lift & Shift** (`ColorOsMattingPlugin`, `image_matting_mobile.tflite` on LiteRT `2.5.0` GPU/XNNPACK).
- **Motion Lab:** RIFE v4 neural synthesis (default `60 FPS` target cadence) on Vulkan/OpenMP with OpenCV DIS/Farnebäck fallbacks, off-UI-thread metadata inspection, and planned-dimension disk budgeting (`≤ 1920 px` long edge).

### QR Code Studio (`com.veilframe.app.qr.*`)
- **12 styles (`QrStyleRegistry`):** 10 canonical EFQRCode styles plus `STYLE_FUNCTION` and `CONNECTED_ORGANIC`, capability-filtered controls, `BitmapShader` image fills, independent eye colors, and canonical IR-backed rendering.
- **Animated QR integrity (`AnimatedQrGenerator`, `QrExporter`, `AnimatedArtifactVerifier`):** Caps logo frame counts via `maxAnimationFrames`, validates disk budgets from `expectedFrameCount`, rejects incomplete dual-track LCM cycles (`isAnimationCycleFullyCovered`), preserves exact VFR timestamps via `buildExactPtsFilterScript` + `patchApngFrameDurations` (CRC32) and `patchMp4FinalDuration` (patching `edts`/`elst`/`mvhd`/`tkhd`/`mdhd`/`stts`), and uses exact rational CFR `-framerate 1000/$frameDurMs`.
- **Verification & defensive parsing:** WeChatQRCode CNN (`WeChatQrDecoder`) → ML Kit (`MlKitQrDecoder`) → ZXing host coverage. Safe payload parser covers 11 formats with IDN homograph/Punycode checks, opaque URI query parsing, and explicit confirmation before firing external intents. Pure vector SVG export alongside PNG/JPEG/GIF/APNG/MP4.

---

## HTML, QR and playback contracts

### HTML
- [HtmlDocument](android/app/src/main/java/com/veilframe/app/html/HtmlDocument.kt) separates the main document from related files. Open HTML requests one `text/html` or `application/xhtml+xml` document (`.html`/`.htm`/`.xhtml`, or HTML MIME when extensionless). Limits: `24 MiB` HTML, `64` linked files, `12 MiB` per linked file, `40 MiB` combined.
- [HtmlFileSetup](android/app/src/main/java/com/veilframe/app/html/HtmlFileSetup.kt) resolves local files before asking about internet access. [HtmlLinkedFiles](android/app/src/main/java/com/veilframe/app/html/HtmlLinkedFiles.kt) traverses detected references under a user-selected tree while preserving relative paths, bounding depth/entries, avoiding duplicates, and blocking traversal outside the tree.
- [HtmlViewerActivity](android/app/src/main/java/com/veilframe/app/html/HtmlViewerActivity.kt) handles `VIEW` intents; PDF Studio embeds the same viewer. [OfflineHtml](android/app/src/main/java/com/veilframe/app/html/OfflineHtml.kt) maps snapshots to a unique origin, disables direct filesystem/content URL access, denies non-`GET` external HTTPS, and routes allowed HTTPS intercepts through `fetchPublicHttpsFollowingSafeRedirects`. Embedded PNG saves (`≤ 6 MiB`) use confirmation, a UUID-keyed retry ticket, off-UI-thread staging, and readback verification.
- [HtmlPdfRenderer](android/app/src/main/java/com/veilframe/app/html/HtmlPdfRenderer.kt) bounds software viewports to `16 MP`, waits for stable layout/assets, checks page boundaries, supports A4/Letter in both orientations, and fails on unexpected missing local files, incomplete coverage, or `> 50` pages. Interactive printing uses the live WebView print adapter.

### QR Studio
ASCII and ASCII Image share the Image Resample renderer. Letter and Plain `##` render deterministic shapes around solid module centers while keeping function patterns intact. [AsciiProtection](android/app/src/main/java/com/veilframe/app/qr/model/AsciiProtection.kt) defines picture-based Auto fallback order (`⅓ → ½ → ½+25% → ⅔ → ⅔+40%`). ASCII defaults to `2048 px` (`4096 px` option), tracked separately from standard export sizes.

### Playback, Audio Mixing & Capture
- [VideoPlayerController](android/app/src/main/java/com/veilframe/app/media/VideoPlayerController.kt) pauses the workspace player even while buffering, grants playback exclusively to Trim until dismissed, and leaves the workspace paused on close.
- **Audio extraction & multi-track mixing (`WhatsappStatusFilterGraphBuilder`, `WhatsappStatusCommandBuilder`, `MediaProcessor`):** Applies playback speed (`appendAudioSpeedChain`) to source video and source audio in a pre-pass before mixing added tracks (`speed = 1.0f` downstream) so added tracks stay synced at `0.5×`, `1×`, and `2×`.
- **Document Scanner:** Submits immediately when focus/exposure are stable, otherwise allows up to `250 ms` for metering. Rotate left/right, hold-to-compare, general-first deblur with optional per-page Deep Unblur (`Deblurring_0209_BCHW.tflite`), commit only on successful render, and wait for all pending edits (`pageJobs.hasPending`) before export.
- **Image PII redaction (`ImagePiiRegionScanner`, `ImageStudioController`):** Chunks `mergeRegionDetections` beyond `MAX_DETECTIONS`, requires confirmation before downgrading solid masks to visual obfuscation, and retains per-item `piiCoverageNote` across export.

### Model and Release Identity
The [VeilNet evaluation](training/veilnet_v3/README.md) describes V3.1; the Android asset basename remains `veilnet_nano` for compatibility. Android source `2.3.2` uses `versionCode = 232`, `minSdk = 33`, `targetSdk = 36`, `compileSdk = 37`. Release CI signs the candidate `update.json`; the checked-in [update manifest](android/update.json) reflects the last published signed release.

---

## 5. Desktop/CLI Privacy Pipelines & Provenance

### Threat Model & Attack Vectors
| Vector | Example Leak | Mitigation |
|---|---|---|
| **Metadata & Containers** | `udta`/`moov`/`meta`, EXIF/XMP/IPTC, GPS, thumbnails | Strip metadata blocks, purge thumbnails, zero timestamps to Unix Epoch 0 |
| **Bitstream / Encoder** | SEI NAL user-data, x264/x265 strings | Drop unreferenced SEI packets, normalize headers |
| **Sensor PRNU** | Deterministic CMOS pixel noise mosaic | Desktop Bayer CFA synthetic perturbation (`veilframe/core/cfa_prnu.py`); Android uses temporal noise (**not proven PRNU removal**) |
| **Semantic PII** | Faces, plates, documents, QR/barcodes | Opaque `ConstantFill` blocks, binary alpha $\alpha \in \{0, 1\}$, safety margin expansion |
| **Perceptual Hashes** | pHash/aHash/dHash across frames | Desktop 2D DCT $8\times 8$ AC perturbation ($\|I_{\text{new}} - I_{\text{orig}}\|_\infty \le 0.02$, $\text{SSIM} \ge 0.95$) |
| **Acoustic ENF Hum** | `50/60 Hz` (+ `100/120 Hz` harmonics) | High-Q ($Q=30$) multi-order IIR notch filtering |

### Video Multi-Pass & Image Privacy Compiler

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'clusterBkg': '#0B0B0E', 'clusterBorder': '#27272A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart LR
    subgraph Video["Desktop Video Multi-Pass"]
        V1["1. Pre-Sanitize\nDemux · Drop SEI · SHA-256"] --> V2["2. Transform\nCFA · DCT · Drift · ENF"]
        V2 --> V3["3. Repack\nBitexact · Epoch 0"] --> V4["4. 3-Tier QualityGate\nPolicy · SSIM/PSNR · PTS"]
        V4 --> V5["5. Audit Bundle\nRFC 8785 + Ed25519"]
    end

    subgraph Image["Image Privacy Compiler"]
        I1["Layer A\nContainer Scrub"] --> I2["Layer B\n8-bit sRGB Norm"] --> I3["Layer C\nConstantFill α∈{0,1}"]
        I3 --> I4["7 Red-Team Probes\nFace·Plate·OCR·QR\nMeta·Alpha·Palette"] --> I5["5 Contracts\nPrivacy·Geometry·Fidelity\nIntegrity·Completeness"]
    end

    style V4 fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
    style I5 fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
```

- **Image 5 normative contracts (`veilframe/image/verification/`):** Privacy (`0` residual detections across 7 Level-3 independent probes), Geometry ($\|Observed - Expected\|_\infty = 0$), Fidelity ($D_{TV} \le \text{budget}$, $\text{SSIM} \ge \text{target}$), Integrity ($\alpha \in \{0, 1\}$, no anti-aliasing fringe), Completeness.
- **Target bitrate allocation (media compressor):**
  $$\text{Bitrate}_{\text{target}} = \frac{\text{TargetBytes} \times 8 \times \text{SafetyMargin}}{\text{Duration}} - \text{AudioBitrate}$$
- **Image target file size solver:** Iterative binary search across `5–95%` quality ($\le 7$ iterations).
- **Desktop/CLI Ed25519 signing:** RFC 8785 JCS canonicalization with ephemeral or persistent keypairs and standalone verification (`examples/verify_manifest.py`, `veilframe image verify`, `veilframe verify`).

---

## 6. Folder Forensics & `.aibundle` v1 Intelligence

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'clusterBkg': '#0B0B0E', 'clusterBorder': '#27272A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart LR
    Walk["Selective os.scandir()\nNo Unselected stat() I/O"] --> DB["SQLite3 Index\nFilters · Depth Rollups"]
    Walk --> T1["Tier 1\nExact Byte Size"] --> T2["Tier 2\n16 KiB Head/Tail"] --> T3["Tier 3\nStreaming SHA-256"]
    DB & T3 --> Rep["Reports\nHTML · MD · JSON · CSV · TXT"]
    Walk --> AIB["AST + Secret Engine\nLanguage-Family Detectors"] --> Out[".aibundle v1\nLayer A Index + Layer B Source"]
    style T3 fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
    style Out fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
```

- **Two-layer `.aibundle` v1 format:** Layer A (manifest, logical tree with labeled exclusions, dependency graph, master file index `F001..`) + Layer B (complete untruncated source wrapped in `@FILE` delimiters).
- **Language-family secret detectors:** `generic.py` (high-entropy tokens, JWTs, PEM blocks) plus `python.py`, `javascript.py`, `go.py`, `rust.py`, `jvm.py`, `c_family.py`, `php.py`, `shell.py`, `config.py` — syntax-preserving masking.
- **Multi-encoding reader (`TextReadResult`):** BOM → strict UTF-8 → null-rate UTF-16 → CP1252/Latin-1 with binary discrimination (`is_binary=True`).
- **10 `.aibundle` v1 invariants:** (1) Credential files excluded; (2) detected inline secrets masked; (3) token budget ceiling enforced; (4) deterministic normalized paths; (5) 1:1 file mapping; (6) core architecture files survive budget pressure; (7) no binary serialization; (8) `@SECURITY` segregated; (9) `@EXCLUDED` segregated; (10) valid UTF-8 output.

---

## 7. CI/CD, Packaging & Release Gate

Managed by `.github/workflows/ci.yml` and `scripts/assemble_release_assets.py`:

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart LR
    Test["Checks & Tests\nUnit · Lint · ELF 16 KiB\nandroid_test_inventory"] --> Build["Conditional Builds\nAndroid ARM64 (API 33+)\nDesktop/Py if changed"]
    Build --> Asm["assemble_release_assets.py\nExact Inventory · SHA256SUMS\nVersion-Scoped Changelog"]
    Asm --> Sign["Ed25519 Sign\nCandidate update.json"]
    Sign --> Pub["veilframe-release-publish\nRefuse Demotion · No main Auto-Publish"]
    style Sign fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
```

- **Strict ELF & ABI gate:** `scripts/verify_apk_packaging.py` enforces 16 KiB ELF page alignment by default (`--allow-legacy-lib` opt-in) and requires `libveilframe_jpeg.so`.
- **Android test inventory:** `android/scripts/android_test_inventory.py --expected-tier emulator` parses executed `<testcase>` counts excluding `<skipped/>` (fails on zero executed).
- **Update integrity (`AppUpdateManager.resolveReleaseAssetSelection`):** Refuses release assets whenever `identity.tagName != releaseTagName`.
- **Optional model extras:** Release packaging stages `image_matting_mobile.tflite`, `modnet.ncnn.bin`, and `modnet.ncnn.param` when available and verifies pinned SHA-256 digests.
- **Publication safety:** Unified `veilframe-release-publish` concurrency lock, `--min-sdk-version 33` APK verification, no `main`-push auto-publish, and refusal to demote already-published releases.

---

## 8. Research Benchmarks & Summary Invariants

- **Attribution benchmark layer (`research/attribution_benchmarks/`):** Layer 1 (PRNU PCE/NCC, ENF Welch PSD attenuation), Layer 2 (pHash/dHash Hamming distance), Layer 3 (multi-camera ROC/AUC).
- **Core invariants:**
  1. **Zero silent modification:** Every pixel/byte edit sits inside an explicit policy budget or privacy contract.
  2. **Quality separation:** Engines never grade their own output.
  3. **Honest provenance:** SHA-256 + Ed25519 manifest signing applies to Desktop/CLI audits and release updates; Android verifies signed update manifests only.
  4. **Platform independence:** RFC 8785 canonicalization ensures identical verification across Linux, macOS, and Windows.
