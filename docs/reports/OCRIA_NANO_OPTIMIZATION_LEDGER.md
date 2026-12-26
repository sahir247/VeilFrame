# VeilFrame — OCRia-nano-1.5 Native Document Intelligence Audit & Optimization Ledger

- **Status:** Active Engineering & Evaluation (`Phases 0–6` target)
- **Repository:** VeilFrame (`PrivacyVideoCleaner_v1_source`), Android `arm64-v8a` (`minSdk = 33`, `targetSdk = 36`, `versionCode = 232` / `v2.3.2`)
- **Starting Repo HEAD:** `9f82847dd7d0b0db2520b9513f0fa5b001df122c`
- **Host Hardware:** Intel Core i5-12450HX, NVIDIA GeForce RTX 4050 Laptop GPU (6 GiB VRAM, Driver `621.47`, CUDA UMD `13.5`)
- **Pinned Upstream References:**
  - `llamaindex/OCRia-nano` weights (`v1.5.0`): commit `ed2c3847a05b3e3294244d3efa2b027dcdae8c02` (`https://huggingface.co/llamaindex/OCRia-nano/resolve/v1.5.0`)
  - `llamaindex/OCRia-nano` `LICENSE` & `README.md`: commit `333fa66aa46147c2b87f00e68d2323e85c18a559`
  - `run-llama/liteparse` reference implementation: commit `41e039488c56ebcb50fd33e192a41f2d1dac69eb` (immediately following tag `v2.24.4`)

---

## Phase 0 — Repository, NCNN & Legal Compliance Audit

### 1. Existing OCR & ML Kit Consumers in VeilFrame Android (`SOURCE VERIFIED`)

Google ML Kit dependencies in `android/app/build.gradle.kts` (`lines 338, 358–364`):
- **Text Recognition (target for replacement after Phase 10 acceptance gates):**
  - `com.google.mlkit:text-recognition:16.0.1`
  - `com.google.mlkit:text-recognition-chinese:16.0.1`
  - `com.google.mlkit:text-recognition-devanagari:16.0.1`
  - `com.google.mlkit:text-recognition-japanese:16.0.1`
  - `com.google.mlkit:text-recognition-korean:16.0.1`
- **Barcode Scanning (out of OCR replacement scope, retain alongside WeChatQRCode):**
  - `com.google.mlkit:barcode-scanning:17.3.0`

Active Kotlin production callers of ML Kit Text Recognition:

| Component | File | Current ML Kit Usage & Limitations | Downstream Dependencies / Contracts |
|---|---|---|---|
| Core OCR wrapper | `pdf/operations/OcrEngine.kt` | Explicit manual `OcrLanguage` (`LATIN`, `DEVANAGARI`, `CHINESE`, `JAPANESE`, `KOREAN` only). No Bengali, Assamese, Gujarati, Punjabi, Odia, Tamil, Telugu, Kannada, Malayalam, Arabic, Hebrew, etc. Non-cancellable ML Kit task wait retains bitmap until callback. | Emits `List<OcrWord>` (`text`, `OcrBoundingBox?`, `confidence?`) or `String`. |
| Searchable PDF & Image OCR | `pdf/operations/PdfOcrProcessor.kt` | Wraps `OcrEngine(context, language)`. `makeSearchable` renders pages with PDFBox (`OcrDpiUtil.getSafeOcrDpi`), lays invisible glyphs via `OcrPageGeometry` & `SearchableOcrFonts`, and verifies invisible layer digest (`OcrLayerVerification`). Throws if no readable text or missing glyph. `extractTextWithOcr` builds naive height-heuristic Markdown (`1.6x`/`1.3x` headings, no tables/reading-order). | Requires `SearchableOcrFonts` (`NotoSans*` regular/Devanagari/Bengali/Arabic/Hebrew + static system font discovery) for Unicode-to-PDF preservation. |
| PDF Extract Text | `pdf/PdfExtractTextController.kt` | Runs `TextExtractor` (PDFBox embedded text); on empty/scanned PDFs shows script picker (`OcrLanguage.entries`) calling `OcrEngine.recognizeFullText()`. | 8M character limit, inline results & `.txt` export. |
| PII Multimodal Detector | `privacy/PiiMultiModalDetector.kt` | `detectSensitiveTextPii(bitmap)` creates **Latin-only** `TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)` via `PiiTaskBitmapOwner.await(..., 4000ms)` (2-permit semaphore, `< 4MP` limit, copies bitmap to `ARGB_8888`), then runs `PiiTextClassifier.classifySensitiveText` per line & element. | Used by `ImagePiiRegionScanner` (two-stage EXIF-aligned tiled scan), `ImageStudioController`, `VideoPiiRedactionEngine` (fail-closed keyframe scan). Non-Latin PII (e.g., Devanagari/Bengali Aadhaar/PAN/phones) is blind on Latin-only client! |

Related non-ML-Kit document modules inspected (`SOURCE VERIFIED`):
- **Office conversion (`pdf/operations/OfficeConverter.kt`, `DocxToPdfRenderer.kt`, `XlsxToPdfRenderer.kt`, `PptxToPdfRenderer.kt`):** Converts Office/Markdown *to* PDF (`apache.poi:6.0.0`, bundled `Carlito`/`Caladea`/`LiberationSans` TTFs). No PDF-to-Excel or PDF-to-Word table parser exists yet (Phase 10 integration target).
- **Document Scanner (`document/DocumentScannerController.kt`, `DocumentExportEngine.kt`):** CameraX stills (`CAPTURE_MODE_MAXIMIZE_QUALITY`) + 256×256 segmentation (`DocumentSegmentationService`) + PDF/image export; does not run OCR today.

### 2. Existing Native NCNN, Vulkan & Model Management Infrastructure (`SOURCE VERIFIED`)

- **Native C++ Build (`android/app/src/main/cpp/CMakeLists.txt`):**
  - Target `veilframe_ncnn` (`SHARED`, C++17, `-fexceptions`, 16 KB ELF page alignment `-Wl,-z,max-page-size=16384`), links `ncnn`, `vulkan`, `log`, `jnigraphics`.
  - Prebuilt static `ncnn` `arm64-v8a` version **`1.0.20260526`** (`NCNN_VERSION_NUMBER 20260526`).
  - Enabled NCNN capabilities (`ncnn/arm64-v8a/include/ncnn/platform.h`):
    - `NCNN_VULKAN = 1` (`NCNN_SIMPLEVK = 1`)
    - `NCNN_INT8 = 1`, `NCNN_BF16 = 1`
    - ARMv8.2–v8.6 extensions: `NCNN_ARM82 = 1`, `NCNN_ARM82DOT = 1`, `NCNN_ARM82FP16FML = 1`, `NCNN_ARM84BF16 = 1`, `NCNN_ARM84I8MM = 1`, `NCNN_ARM86SVE = 1`, `NCNN_ARM86SVE2 = 1`, `NCNN_ARM86SVEI8MM = 1`.
  - Key NCNN operator enums compiled (`layer_type_enum.h`):
    - Includes `ArgMax (1)`, `Convolution (6)`, `ConvolutionDepthWise (42)`, `InnerProduct (15)`, `Gemm (74)`, `MatMul (87)`, `MultiHeadAttention (79)`, `SDPA (108)`, `LayerNorm (76)`, `RMSNorm (104)`, `GroupNorm (75)`, `InstanceNorm (53)`, `GridSample (97)`, `Einsum (92)`, `Quantize (57)`, `Dequantize (58)`, `Requantize (63)`, `Cast (64)`, `Reduction (25)`, `BinaryOp (40)`, `UnaryOp (41)`, `Interp (50)`, `Permute (47)`, `Reshape (27)`, `Slice (31)`, `Split (33)`, `Tile (37)`, `Clip (54)`, `Swish (73)`, `HardSwish (67)`, `HardSigmoid (65)`, `GLU (94)`, `Erf (100)`, `GELU (80)`.
  - Established C++ safety helpers: `vulkan_gpu_lifecycle.h` (`veilframe::GpuInstanceLease` ref-counted Vulkan instance RAII), `bitmap_scope.h`, `jni_utf_scope.h`, `PiiNcnnNative` (paired rollback init), `matting_jni.cpp` (`UnlockedPoolAllocator` + `PoolAllocator`).
- **Model Verification & Download Infrastructure:**
  - `RifeModelRegistry.kt`, `RembgModel.kt`, `UpscaleModelRegistry.kt`, `ModelDownloadBackgroundService.kt`: Pinned URLs, byte sizes, SHA-256 verification before activation, atomic staging directories, fail-closed integrity checks.

### 3. Official OCRia-nano-1.5 Architecture Summary (`SOURCE VERIFIED` against `liteparse @ 41e03948`)

From `llamaindex/OCRia-nano` `config.json`, `README.md`, and `crates/liteparse/src/{ocr/ocria,table_model}`:
- **`det.onnx`** (~0.45M params): RepVGG-style FPN text-line detector (`prob` map, `det.meta.json` `{"thresh": 0.55}`). Long side `1600`, shrinks `SHRINK = 0.3` min-area rects, collinear merge `0.6`, optional adaptive fine pass (`min_h=14, target_h=22, max_side=3200`) and faint-token recovery, plus `1024` / `overlap=300` dense tiling and gutter splitting.
- **`router.onnx`** (~0.04M params): `[B, 1, 32, 512]` grayscale crops (`v/127.5 - 1.0`, short crops tiled horizontally modulo width), outputs `"group"` (4 script classes: `["latin", "cjk", "rtl", "world"]`) and `"flip"` (4-way orientation `[0°, 90°, 180°, 270°]` or 2-way legacy).
- **Recognizers (`rec_latin.onnx` / `rec_latin.u8.onnx`, `rec_world.onnx`, `rec_cjk.onnx`, `rec_rtl.onnx`):**
  - Input height from `rec_<group>.meta.json`: all 4 groups in v1.5.0 use `"input_h": 48`, width scaled preserving aspect ratio & padded to multiples of `BUCKET_W = 128` (`v/127.5 - 1.0`, padded right with `+1.0f` white).
  - Graphs emit **in-graph decoded CTC `"ids"` (`i64`) and `"conf"` (`f32`)**!
  - `rec_latin.u8.onnx` stores uint8 (`u8`, zp=128) weights strictly for non-VNNI x86-64 CPUs where U8S8 saturates `VPMADDUBSW`; ARM64 Android should evaluate standard INT8/FP16 paths, not duplicate both Latin variants.
- **`tablenet.onnx`** (~6.28M params): Multimodal LayoutNet (HGNetV2-B0 image backbone on `768×768` canvas + 6-layer transformer over `68`-dim or `(68+76)`-dim unit/pair features) predicting `node` `[1,N,2]`, `pair` `[1,P,N,N]`, `cls` `[1,N,13]` (`13` layout classes), `order` `[1,N,N]` (reading order), and contextualized embeddings `x` `[1,N,d]`. Metadata stored in ONNX `custom_metadata_map["liteparse.tablenet"]`.
- **`tablenet_axial.bin`** (~0.43M params, `1,731,674` bytes): **NOT an NCNN weight file**. Custom `TNET` binary format (`b"TNET"` + `u32 LE` JSON header len + JSON `{cfg, feat_dim, tensors}` + LE `f32` weights) holding `AxialGridHead` (`cell_proj`, 2D row/column axial self-attention + FFN blocks, `merge_r`, `merge_d`, `hdr` linear heads) run over `[R*C, d+7]` unruled table grid features!

### 4. Licensing & Redistribution Compliance (`SOURCE VERIFIED` against verbatim texts)

- **LiteParse Reference Software:** Apache License 2.0 (excludes weights).
- **ONNX Runtime / tract:** MIT / Apache-2.0.
- **OCRia-nano-1.5 Weights & `Licensed Code` (`det.*`, `router.*`, `rec_*`, `tablenet.onnx`, `tablenet_axial.bin`, `*.charset.json`, `*.meta.json`, `config.json`):**
  - Governed by **OCRia-nano MODEL LICENSE** (modified AI Pubs Open RAIL-M v0.1). Section 1A explicitly makes config/charset/meta/binaries non-open-source (`"The Licensed Code is not open-source software"`), and Section 8 applies Share-a-Like to all `Derivatives of the Model` (including quantized/converted NCNN artifacts).
  - **Permitted Today (`Phases 0–6`):** Section 1(n)(ii)–(iii) explicitly permits evaluation, benchmarking (including publishing results), and internal R&D not reaching a product/third-party workflow.
  - **BLOCKERS BEFORE PRODUCTION PACKAGING / REDISTRIBUTION (`Phase 10+`):**
    1. **Attachment A §2(c) Competing Service Prohibition:** Prohibits using or distributing Licensed Materials or Output `"to provide, or as part of, a Competing Service [any product or service, including software, offering document parsing, OCR, or extraction of text, tables, charts or fields from documents competing with LlamaParse or LlamaCloud], whatever Your revenue or funding, except for Research Purposes"`.
    2. **Attachment A §2(a)/(b) Commercial Threshold:** $2M prior-year gross revenue / $2M total equity or debt funding cap.
    3. **GPL-3.0 Copyleft Incompatibility:** VeilFrame is licensed under GNU GPL v3 (`LICENSE`), which prohibits distributing a Combined Work encumbered by Attachment A field-of-use/competing-service restrictions or non-open `Licensed Code`.
  - **Engineering Control Enforced:** All OCRia-nano downloads, converted models, and evaluation datasets reside exclusively under gitignored `scratch/` and are **never committed, bundled into APKs, or published** unless written permission / commercial licensing from LlamaIndex (`https://www.llamaindex.ai/contact`) is obtained.

---

## Phase 1 — Acquired Asset & Binary Inspection (`SOURCE VERIFIED` / `CODE VERIFIED`)

All 18 pinned package files and 3 repository docs (`config.json`, `LICENSE`, `README.md`) were downloaded into gitignored `scratch/ocria_models/raw_v1.5.0/` and SHA-256 verified against `liteparse/crates/liteparse/src/ocr/ocria/package.rs`. Full JSON inspection written to `scratch/ocria_eval/phase1_inspection.json`.

- **Total all 18 package files:** `60,279,839` bytes (`60.28 MB` / `57.49 MiB`)
- **Primary VeilFrame bundle (`det`, `router`, `rec_latin`, `rec_world`, `tablenet`, `tablenet_axial.bin`, `.charset`/`.meta`):** `45,037,006` bytes (`45.04 MB` / `42.95 MiB`; excluding `rec_latin.u8.onnx`, `rec_cjk.*`, `rec_rtl.*`)
- **Environment verified:** `torch==2.11.0+cu128` (`CUDA: True`, NVIDIA GeForce RTX 4050 Laptop GPU), `onnx==1.23.2`, `onnxruntime-gpu==1.24.4` (`CUDAExecutionProvider` + `CPUExecutionProvider` verified on all 8 `.onnx` models), `pnnx==20261020`, `ncnn==1.0.20261020`.

### 1. ONNX Model Inventory & Precision Audit

Every `.onnx` model uses **opset 17**. **Crucial empirical finding:** storage is split between **3 unquantized FLOAT32 graphs** (`det.onnx`, `router.onnx`, `tablenet.onnx`, totaling `27,319,840 B` / `27.32 MB`) and **5 already-quantized QDQ INT8/UINT8 recognizers** (`rec_*`):

| File | Bytes | SHA-256 (prefix) | Params | Initializer Byte Breakdown | QDQ / Special NCNN Risk Ops | Analytical Live Activation Bound |
|---|---:|---|---:|---|---|---|
| `det.onnx` | 1,841,590 | `1b02389ed66947ee` | 454,017 | `FLOAT32: 1,816,068` | None flagged (`Conv`, `Relu`, `Resize`, `ReduceMean`, `Sigmoid`) | `72.00 MiB` @ `[1,3,1024,1024]`, `126.56 MiB` @ `[1,3,1152,1600]` (0 unknown) |
| `router.onnx` | 159,029 | `daccb2e3ce3891b7` | 38,054 | `FLOAT32: 152,216` | None flagged (`Conv`, `Relu`, `Gemm`, `ReduceMean`, `ReduceMax`) | `16.00 MiB` @ `[32,1,32,512]` (0 unknown) |
| `rec_latin.onnx` | 4,923,509 | `5e97fcd6a2ce80dc` | 4,620,589 | `INT8: 4,561,109`, `UINT8: 67`, `INT32: 117,152`, `FLOAT32: 120,500` | `DequantizeLinear=164`, `QuantizeLinear=86`, `ReduceLogSumExp=1`, `ArgMax=1`, `MatMul=4`, dynamic `Shape`/`Slice` | `>= 71.38 MiB` @ `B32,W256`, `>= 233.38 MiB` @ `B32,W1024` (224 dynamic unknown) |
| `rec_latin.u8.onnx` | 4,923,509 | `30cae919d054ab25` | 4,620,589 | `UINT8: 4,561,176`, `INT32: 117,152`, `FLOAT32: 120,500` | Identical graph topology to `rec_latin.onnx` with unsigned UINT8 weights (`u8` for non-VNNI x86-64; skip on ARM64) | `>= 71.38 MiB` @ `B32,W256`, `>= 233.38 MiB` @ `B32,W1024` (224 dynamic unknown) |
| `rec_world.onnx` | 11,045,186 | `48ecf28f1643f8a6` | 10,613,650 | `INT8: 10,515,506`, `UINT8: 77`, `INT32: 193,928`, `FLOAT32: 198,340` | `DequantizeLinear=186`, `QuantizeLinear=96`, `ReduceLogSumExp=1`, `ArgMax=1`, `MatMul=4`, dynamic `Shape`/`Slice` | `>= 112.08 MiB` @ `B32,W256`, `>= 328.08 MiB` @ `B32,W1024` (254 dynamic unknown) |
| `rec_cjk.onnx` | 5,549,085 | `369272ef08815c47` | 5,178,254 | `INT8: 5,096,680`, `UINT8: 68`, `INT32: 161,336`, `FLOAT32: 164,688` | `DequantizeLinear=167`, `QuantizeLinear=87`, `ReduceLogSumExp=1`, `ArgMax=1`, dynamic `Shape`/`Slice` | `>= 73.42 MiB` @ `B32,W256`, `>= 235.42 MiB` @ `B32,W1024` (227 dynamic unknown) |
| `rec_rtl.onnx` | 4,725,018 | `672586fdadcd5666` | 4,428,034 | `INT8: 4,370,534`, `UINT8: 67`, `INT32: 113,192`, `FLOAT32: 116,540` | `DequantizeLinear=164`, `QuantizeLinear=86`, `ReduceLogSumExp=1`, `ArgMax=1`, dynamic `Shape`/`Slice` | `>= 70.65 MiB` @ `B32,W256`, `>= 232.65 MiB` @ `B32,W1024` (224 dynamic unknown) |
| `tablenet.onnx` | 25,319,221 | `29835cbe0fb30eef` | 6,282,192 | `FLOAT32: 25,128,768` | `LayerNormalization=22`, `GridSample=1`, `Where=4`, `Range=3`, `ConstantOfShape=6`, `Shape=40`, `Sin/Cos=4/4` (multimodal fusion + RoPE) | `>= 18.29 MiB` @ `N=128`, `>= 111.00 MiB` @ `N=512` (651 dynamic unknown) |

### 2. Model Inputs, Outputs, Quantization Parameters & Auxiliary Configs (`CODE VERIFIED`)

- **`det.onnx`**: `x: FLOAT32[N, 3, H, W]` -> `prob: FLOAT32[N, 1, h, w]` (`h=H/2, w=W/2` verified empirically at `256x256 -> 128x128`). `det.meta.json`: `{"thresh": 0.55}` (`17 B`).
- **`router.onnx`**: `x: FLOAT32[N, 1, 32, 512]` -> `group: FLOAT32[N, 4]`, `flip: FLOAT32[N, 2]` (NOTE: verify `flip` semantics in `router.onnx` vs 2-way `[0, 180]` in v1.5.0—outputs confirmed `[N, 2]`, NOT 4!).
- **`rec_*.onnx`**: `x: FLOAT32[N, 1, 48, W]` -> `ids: INT64[N, T]`, `conf: FLOAT32[N, T]` (`T = W / 4` verified at `W=128 -> T=32`).
  - Trailing in-graph CTC decoding structure observed on nodes `[-8:]`: `head/Conv -> QuantizeLinear -> DequantizeLinear -> ReduceMax + ArgMax(ids) + ReduceLogSumExp -> Sub -> Exp(conf)`.
  - Quantization details (`rec_latin` / `rec_world`): `250` (`rec_world`: `282`) scale tensors (`176` per-tensor + `74` per-channel; `min=2.91e-9..8.61e-9`, `max=2.61..4.08`), mixed symmetric `INT8` weights (`INT32` bias scales, `UINT8` asymmetric activations). Note ORT CUDA inserts `39–45` Memcpy nodes for CPU/GPU QDQ bridges.
  - Charset lengths & metadata (`meta.json` `input_h=48`): `latin=818` (`visual_rtl=false`), `world=1711` (`visual_rtl=false`), `cjk=6213` (`visual_rtl=false`), `rtl=323` (`visual_rtl=true`).
- **`tablenet.onnx`**: Inputs `feats: FLOAT32[1, N, 68]`, `mask: BOOL[1, N]`, `pairf: FLOAT32[1, N, N, 2]`, `image: FLOAT32[1, 1, H, W]` (grayscale!), `boxes: FLOAT32[1, N, 4]`, `valid: FLOAT32[1, 2]`. Outputs: `node: [1, N, 2]`, `pair: [1, 5, N, N]` (**5 pair channels**, verified live!), `cls: [1, N, 13]`, `order: [1, N, N]`, `x: [1, N, 256]`. Metadata `liteparse.tablenet`: `feat_dim=68`, `side=768`, `d=256`, `layers=6`, `heads=4`, `pair_d=48`, `n_cls=13`.

### 3. Binary Format Audit of `tablenet_axial.bin` (`CODE VERIFIED`)

- **Format:** Custom `TNET` binary (magic `b"TNET"` + `u32 LE` JSON header length `3,654` bytes + `1,728,012`-byte little-endian `FLOAT32` payload = `1,731,674` bytes total; SHA-256 `de72d28d308d8fac...`). **Not** an NCNN `.bin`.
- **Empirical Offset Verification:** Header lists `44` tensors totaling `432,003` `FLOAT32` parameters; `max(offset + numel*4) == 1,728,012 == payload_bytes`, proving offsets inside `tablenet_axial.bin` are **exact byte offsets** (consistent with `load_axial_only` in `table_model/net.rs:1409`). All 432,003 weights are finite (`[-0.386026, 1.066753]`).
- **`cfg`:** `{'d': 256, 'layers': 6, 'heads': 4, 'pair_d': 48, 'stack_feats': True, 'rule_feats': True, 'layout': True, 'n_cls': 13, 'img': {'c': 64, 'xattn': 2, 'fpn': False, 'hgnet': True}, 'order': True, 'hdepth': True, 'pair_bias': True, 'pair_ref': True, 'axial': {'d': 128, 'layers': 2, 'heads': 4}}`, `feat_dim: 68`.
- **Android Integration Implication (for Phases 4–6):**
  - **28.89 MB (`64%`) of the primary 45.04 MB bundle (`det`, `tablenet`, `router`, `tablenet_axial.bin`) is pure unquantized FP32**, offering massive validation-safe compression headroom (FP16 weights/mixed precision or selective INT8) *without touching* the already INT8-quantized `rec_*` models unless NCNN requires QDQ lowering.
  - Because `rec_world` at `BATCH=32, W=1024` requires `>= 328.08 MiB` just for CNN activation buffers, mobile deployment will need smaller dynamic width-aware batch sizes (`B <= 8..16` for wide lines) + FP16 activations in Phase 8.

---

## Phase 2 — Golden Reference Engine & Fixture Verification (`CODE VERIFIED` / `UNIT TEST VERIFIED`)

Implemented modular 17-stage desktop reference engine inside `tools/ocria_pipeline/golden_ref/` porting upstream constants & algorithms directly from `run-llama/liteparse @ 41e03948`:
- `golden_ref/img_ops.py`: BT.601 fixed-point grayscale, `resize_area`/`resize_linear`, `crop_quad` (`INTER_CUBIC` + `BORDER_REPLICATE`, vertical 90° CW), `components4`, `min_area_rect`, `order_quad`, `reading_frame`, `otsu_threshold`.
- `golden_ref/detector.py`: `det.onnx` `(v/127.5 - 1.0)` NCHW normalization, `det.meta.json["thresh"] = 0.55`, `SHRINK = 0.3`, `merge_collinear = 0.6`, adaptive fine pass (`min_h=14, target_h=22, max_side=3200, quantile=0.25, min_cover=0.003`), row-expanded faint short-token recovery (`thresh = 0.1`, `PAD = 0.35`, `max = 24`), `split_gutters`.
- `golden_ref/router_and_rec.py`: `Router` (`[B, 1, 32, 512]`, `OTHER_SHARE = 0.65`, `OVERRIDE = 0.9`, `MIN_ASPECT = 4.0`, `FLIP_MIN_LINES = 3`, `FLIP_VOTE = 0.7`), width-bucketed `Recognizer` (`input_h=48`, `BUCKET_W=128`, `BATCH=32`, `max_w=1920`, `+1.0f` white pad), CTC decode (`c != 0 && c != prev -> chars[c - 1]`), `visual_to_logical` via `python-bidi`, exact `clean_latin` lookalikes & 18 `DIGIT_ZEROS` folding, `is_junk` / `is_short_token` / `is_table_symbol`, `dedup_tiled`.
- `golden_ref/table_pipeline.py`: `detect_rules` (`DARK=170`), `68`-dim `unit_features`, `pair_rule_features`, `input_with_side(768)` (`(255 - gray)/255`), `AxialGridHead.from_tnet_bin` (`tablenet_axial.bin`), `decode_tables_from_logits`, `refine_grid_axial`, `build_layout_blocks` (`BLOCK_CLASSES` 13 classes + `order` precedence), HTML table emitter.
- `golden_ref/engine.py`: PyMuPDF 250 DPI PDF renderer, native PDF text + Stage 11 overlap-filter merge, rescue passes (`RESCUE_CONF=0.75`, `RESCUE_MARGIN=0.15`, `LINE_CONF=0.80`), faint token bypass (`FAINT_CONF=0.9`), and `.npz`/`.json` golden fixture serializer.

**Phase 2 Verification (`pytest -v tools/ocria_pipeline/tests/test_phase2_golden_ref.py`):** **4/4 PASSED** on unmodified ONNX Runtime CPU:
1. `test_unicode_cleanup_and_bidi` — Passed (`clean_latin`, `is_junk`, Hebrew `visual_to_logical`).
2. `test_axial_tnet_and_feature_dimensions` — Passed (`tablenet_axial.bin` 44 tensors, `68`-dim features, `768×768` image branch).
3. `test_end_to_end_cpu_golden_pipeline_and_capture` — Passed:
   - Bordered 4×4 invoice table recovered **`4×4` with `head=[0]`**, faint token `"1"` recovered, reading blocks `Title -> Text -> Table -> Text` in exact order.
   - 180°-rotated page detected `flipped_180 = True` and recovered `"INVOICE"` text accurately.
   - Hybrid native+image PDF (`hybrid_sample.pdf`) preserved `native_units_count = 1` + merged OCR scanned body (`merged_units_count = 3`).
4. `test_multiscript_and_spanning_table_golden_fixtures` — Passed on PyMuPDF `Story` HarfBuzz-rendered multi-script page:
   - **Hindi (`world`, 0.988):** `"हिन्दी: भारतीय पहचान पत्र संख्या 4829"` (100% exact)
   - **Bengali (`world`, 0.992):** `"বাংলা: ডিজিটাল নথি ২০২৬ পরীক্ষা"` (100% exact)
   - **Tamil (`world`, 0.996):** `"தமிழ்: ஆவண எண் 7391 சோதனை"` (100% exact)
   - **Arabic (`rtl`, 0.975):** `"العربية: اختبار المستند الرقمي 2026"` (100% exact)
   - **Chinese (`cjk`, 0.993):** `"中文：文档智能识别测试2026"` (100% exact)
   - **Spanning table:** **`4×3`, `head=[0, 1]`, `<th colspan="2">2026 Performance</th>`**.
- Captured golden fixtures in `scratch/ocria_eval/golden_fixtures/`: `golden_invoice_cpu`, `golden_rotated180_cpu`, `golden_hybrid_pdf_cpu`, `golden_multiscript_cpu` (`_tensors.npz` covering `det`, `router`, `rec_latin`, `rec_world`, `rec_cjk`, `rec_rtl`, `tablenet`).

---

## Phase 3 — Multi-Script Calibration, Validation & 1,040-Page Evaluation Corpus (`CODE VERIFIED` / `UNIT TEST VERIFIED`)

Built deterministic HarfBuzz-shaped (`pymupdf.Story` over `Nirmala UI`, `Arial`, `Tahoma`, `Microsoft YaHei`, `Yu Gothic`, `Malgun Gothic`) dataset generator (`tools/ocria_pipeline/datasets/corpus.py`) and true ground-truth metrics/gates suite (`datasets/metrics.py`, `datasets/evaluator.py`) stored strictly in gitignored `scratch/ocria_datasets/` (`328,823,131` bytes total).

### 1. Baseline Script Capabilities & Upstream Routing Discovery (`CODE VERIFIED`)

Probing all 11 Indian scripts + World/RTL/CJK via `datasets/script_probe.py` against unmodified CPU ONNX models established:
- **Direct recognizer accuracy (`rec_world.onnx`, `1,711` classes):** All 10 Indian target scripts (`hi`, `bn`, `as`, `gu`, `pa`, `or`, `ta`, `te`, `kn`, `ml`) + Thai are fully supported in `rec_world.charset.json` (`47–85` code points per Indic block) and achieve **`0.00%–3.45%` CER** when routed directly to `rec_world`. (`hi`, `bn`, `pa`, `ta`, `te`, `ml`, `th` achieved `0.00%` CER on clean probe lines.)
- **Observed Upstream Routing/Rescue Limitation:** On mixed multi-script pages where `gu` (`5920`), `or` (`3109`), or `ml` (`1845`) appear alongside English/Latin digits, `router.onnx` misrouted those mixed lines to `latin`; `rec_latin.onnx` dropped the non-Latin prefix and scored `0.902–0.991` confidence on the trailing ASCII digits alone, blocking `LINE_MARGIN = 0.1` rescue. Consequently, Phase 4–5 evaluates **both** standalone per-script recognizer accuracy (`475` / `1,140` line crops) **and** end-to-end document pages (`240` / `1,040` pages).

### 2. Disjoint Corpus Split Distribution (`pytest test_phase3_metrics.py`: 3/3 PASSED)

| Split | Pages | Line Crops | Purpose | Stress & Script Coverage |
|---|---:|---:|---|---|
| `calibration/` | 128 | 266 | Static INT8 activation calibration only | All 19 languages, mixed Indic+EN, invoices, ledgers, mark sheets, borderless, phone JPEG/blur/skew, 180° flip |
| `opt_val/` | 240 | 475 | Phase 4 precision selection & bisection | 205 clean, 13 skew/blur, 13 lowres phone JPEG, 9 rot180° across `en`, 10 Indic langs + `as`/`or`/`ml`, mixed Indic+EN, `th`/`ru`/`el`/`ar`/`he`/`zh`/`ja`/`ko` |
| `test_final/` | **1,040** | **1,140** | **Untouched** Phase 5 blind evaluation | 900 clean, 53 lowres phone JPEG, 52 skew/blur, 35 rot180° across all 19 languages (`26–511` pages per group) + bordered/borderless/merged/multi-line/dense tables + synthetic PII |

Note: Hybrid native+OCR PDF files (`pdfs/`) are additionally saved on every 10th clean page across splits to validate Stage 11 native+OCR merging.

---

## Phase 4 — Corrective Audit, Re-Implementation & Re-Execution (`CODE VERIFIED` / `UNIT TEST VERIFIED` / `DESKTOP ONNX RUNTIME VERIFIED`)

**Strict Evidence Boundary:** All numbers in Phases 4–5 below are **desktop ONNX Runtime (`1.24.4`) + PyTorch (`2.11.0+cu128`) `TNET`/`TN16`/`TNMX` Axial Head results** on `NVIDIA GeForce RTX 4050 Laptop GPU` and `Intel Core i5-12450HX`. **Android NCNN conversion compatibility, operator parity, APK size impact, mobile Vulkan speed, and mobile RAM/thermal behavior are `NOT VERIFIED` by these results** (reserved for Phases 6 & 8).

### 1. Pre-Audit Defects Identified & Fixed (`CODE VERIFIED`)

| Defect in pre-audit Phase 4 | Corrective Fix Implemented | Verification |
|---|---|---|
| Strategy `G` Axial Head never serialized; FP16 branch omitted rounding during evaluation | Built `tools/ocria_pipeline/axial_codec.py` implementing real deployable `TNET` / `TN16` / `TNMX` binary containers with 4-byte alignment, per-row symmetric INT8 + FP32 scales + INT8 zero points, SHA-256 checks, and exact deserialized reload via `AxialGridHead.from_tnet_bin` | `test_axial_codec_tn16_and_tnmx_roundtrip` (`UNIT TEST VERIFIED`) |
| Synthetic random Gaussian tensors used for Axial Head eval | Created `datasets/axial_complex.py` (8 complex grids: h-merge, v-merge, sparse empty cells, 3-level header, borderless spanning, dense multiline, multi-table, no-table FP guard) and captured **32 real `grid_feats`** directly from unmodified `tablenet.onnx` embeddings | `DESKTOP ONNX RUNTIME VERIFIED` |
| Optimistic `100.0` defaults on empty datasets/missing tensors, index-based table matching, no FP-table or LayoutNet block gates | Rewrote `datasets/metrics.py` & `datasets/evaluator.py`: `None` on empty/missing (`INCONCLUSIVE` / `FAIL` / `BLOCKED_BASELINE_FAILED`), explicit `0..100` units (`0.2` on `0..100` == `0.002` on `0..1`), Hungarian `match_tables_geo_struct` (IoU + S-TEDS + token Jaccard, penalizing FN & FP tables), LayoutNet 13-class acc/macro-F1 + GT Heading/Paragraph recall + RO + `pii_recall_pct` (`0.0 pp` drop limit) | `test_teds_table_matching_and_strict_gates` (`UNIT TEST VERIFIED`) |
| First-N page sampling & aspect-ratio-distorted `(1024, 1024)` detector INT8 calibration | Added deterministic SHA-256 stratified sampling (`datasets/sampling.py`) covering all languages/scenarios/degradations/table complexities/doc lengths; switched `F2` static INT8 calibration to exact `Detector.detect_at` aspect-ratio preprocessing (`scale=min(1,1600/max)`, mult-of-32 `round_ties_even`, `INTER_AREA`, `v/127.5 - 1.0`) | `test_stratified_sampling_determinism_and_coverage` (`UNIT TEST VERIFIED`) |
| `onnxconverter_common.float16` broke `tablenet.onnx` `Cast` nodes | Built custom edge-dtype-tracking `onnx_precision.py` with independent `int8_weight_exclude_*`, `fp16_weight_exclude_*`, `fp16_arith_exclude_*` lists, `LayerNormalization` `stash_type` handling, `Identity` dtype propagation, `onnx.checker.check_model(full_check=True)` + live ORT dry-run, QDQ initializer/scale/zp SHA-256 protection, and per-tensor/op JSON manifests | `test_onnx_precision_exclusion_and_qdq_preservation` (`UNIT TEST VERIFIED`) |
| No CPU-vs-CUDA baseline parity, no ORT CUDA trace profiling, no combined E2E reload, hardcoded first-passing selection | Added Step 0 unmodified CPU baseline + separate CUDA parity + `profiling.py` ORT JSON parser; Step 5 combined E2E reloading all selected files simultaneously; Pareto frontier selection (`accuracy_first`, `performance_first`, `storage_optimized`, `tier1_fp16_mixed`, `tier3_exploratory_smallest`) | `DESKTOP ONNX RUNTIME VERIFIED` |
| Initial `onnx_precision._node_group_key` checked `/lin1`/`/lin2` instead of PyTorch `/linear1`/`/linear2` (so `E_ffn_only_int8` matched 0 nodes) | Fixed `_node_group_key` to match `/linear1`/`/linear2` (12 nodes in `5b_transformer_ffn`) and rebuilt/re-evaluated `tablenet_E_ffn_only_int8_fixed.onnx` (`12,024,633 B`) | `DESKTOP ONNX RUNTIME VERIFIED` (`finalize_phase4_v2.py`) |

Note on `tools/ocria_pipeline/optimize_precision.py`: initial full run (`phase4_v2_run.log`, 41m52s) completed Steps 0–4 and Step 5's `tier1_fp16_mixed` & `tier2_G`, then hit a 1-line `KeyError: 'grid_html_exact_h_pct'` on `A_orig_tnet_f32` when selecting `accuracy_first`. Fixed in `optimize_precision.py` and finalized cleanly over saved `*_v2` artifacts via `tools/ocria_pipeline/finalize_phase4_v2.py` (`phase4_v2_finalize.log`, 40m57s, exit code 0).

### 2. Step 0 — Unmodified CPU Baseline vs CUDA Numerical Parity & ORT Profiling (`DESKTOP ONNX RUNTIME VERIFIED`)

Parsed ORT trace JSONs (`scratch/ocria_eval/profiles/ort_baseline_cuda_*.json`):

| Model | Total Events | CUDA Node % | CUDA Time % | `Memcpy` Events | Top CPU Fallback Ops | CUDA vs CPU Tensor Parity (`cosine` / `max_abs_diff`) | Median (ms) | VRAM Δ (MiB) |
|---|---:|---:|---:|---:|---|---|---:|---:|
| `det.onnx` | 1,270 | **100.0%** | **100.0%** | **0** | none | `1.0000000` / `0.00183` (`mean 2e-6`) | 39.29 | 532.0 |
| `router.onnx` | 390 | **100.0%** | **100.0%** | **0** | none | `group 0.9999989` / `0.00192` | 2.37 | 22.0 |
| `rec_latin.onnx` | 4,570 | 83.37% | 98.99% | **390** | `DequantizeLinear:390, Slice:180, Concat:90` | `ids exact` / `conf 0.99962` (`max 0.152`) | 13.51 | 46.0 |
| `rec_world.onnx` | 5,090 | 83.89% | 98.91% | **450** | `DequantizeLinear:450, Slice:180, Concat:90` | **`ids exact` / `conf 0.99017` (`max 0.468`, `mean 0.061`)** | 23.79 | 87.0 |
| `tablenet.onnx` | 8,860 | 84.76% | 94.46% | 30 | `Unsqueeze:360, Gather:310, Concat:300, Div:120` | `0.999996–0.999999` / `0.0028–0.0215` | 35.92 | 142.0 |

- **Critical Parity Discovery (unmodified originals):**
  - Standalone crops (475 crops): CPU `16.0 s` vs CUDA `27.4 s` (CUDA slower due to 390–450 QDQ `MemcpyFromHost` hops). **`crops_status = FAIL`**: `kn` (+0.2226 pp CER / +2.3333 pp WER), `or` (+1.0086 pp / +4.6666 pp), `ta` (+1.6000 pp WER), `te` (+0.5428 pp / +4.1905 pp).
  - E2E parity (35 stratified pages): CPU `59.7 s` (`det_f1=81.4365`) vs CUDA `99.7 s` (`det_f1=81.3984`). **`e2e_status = FAIL`**: `struct_teds` −0.6904 pts, `pii_recall_pct` −1.7241 pp, `hi` (+0.5714/+2.6316 pp), `mixed_gu_en` (+0.3984 pp CER), `ml` (+1.0929/+5.0000 pp), `or` (+0.5618/+3.1250 pp), `te` (+0.6369 pp CER), `th` (+0.5848 pp CER).
  - **Root cause:** ORT `CUDAExecutionProvider` QDQ integer rounding/partitioning on `rec_world.onnx` diverges numerically from ORT `CPUExecutionProvider`. Consequently, Phase 5 blind `test_final/` ran on `--cpu` (`CPUExecutionProvider`) to match the Phase 2 golden CPU reference without CUDA QDQ artifacts.

### 3. Component Optimization Results (`opt_val/` + `opt_val_axial_complex/`)

#### A. `det.onnx` (72 stratified pages; `base_cpu=82.1057`, `base_cuda=82.2600`, `1,841,590 B`, `det_v2/`)

| Candidate | Bytes | Mode | `det_f1` (0–100) | Med (ms) | Gate vs CUDA | Notes |
|---|---:|---|---:|---:|---|---|
| `A_orig_fp32` | 1,841,590 | `original_fp32` | 82.2600 | — | PASS | `det_orig_cpu`: `1028.45 ms` / 10 runs vs CUDA `105.98 ms` (9.7× faster) |
| **`B_fp16_w_fp32_math`** | **944,247** | `fp16_weight_storage_fp32_compute` | **82.0805** | 69.57 | **PASS** | −0.1795 drop (`<= 0.2`); **100% CUDA, 0 memcpy** |
| `C_full_fp16_arith` | 936,184 | `fp16_weight_and_fp16_arith` | 81.9482 | 66.04 | FAIL | −0.3118 drop; profiled trace `cuda_ms=5844.22` (55× warmup/kernel overhead) |
| **`D_amp_excl_Add_Conv_Mul_ReduceMean_Redu`** | **954,153** | `mixed_fp16_fp32_arith` | **82.1025** | 70.34 | **PASS** | Automatic op-promotion stopped after promoting 6 op types |
| `F_int8_w_only_fp32_math` | 538,947 | `weight_only_int8_storage_fp32_compute` | 81.8020 | 67.21 | FAIL | −0.4580 drop |
| `G_mixed_int8_fp16_fp32` | 526,080 | `mixed_int8_fp16_weight_fp32_compute` | 81.8020 | 69.68 | FAIL | −0.4580 drop |
| `E1_i8_keep_stem_head6` | 530,354 | `mixed_int8_fp16_weight_fp32_compute` | 81.8020 | 68.49 | FAIL | −0.4580 drop |
| `E2_i8_keep_stem_head12` | 533,174 | `mixed_int8_fp16_weight_fp32_compute` | 81.7805 | 68.18 | FAIL | −0.4795 drop |
| `E3_i8_min4096_fp16res` | 544,104 | `mixed_int8_fp16_weight_fp32_compute` | 81.8417 | 69.17 | FAIL | −0.4183 drop |
| `E3_i8_min8192_fp16res` | 556,486 | `mixed_int8_fp16_weight_fp32_compute` | 81.7238 | 68.91 | FAIL | −0.5362 drop |
| `E3_i8_min16384_fp16res` | 681,629 | `mixed_int8_fp16_weight_fp32_compute` | 82.0113 | 69.15 | FAIL | −0.2487 drop vs CUDA (note −0.0944 vs CPU; gate kept strict!) |
| `F2_static_int8_act_w_qdq` | 639,559 | `int8_activation_and_weight_qdq` | 81.6765 | 73.86 | FAIL | −0.5835 drop even with exact aspect-ratio calibration |

#### B. `tablenet.onnx` (64 cached real pages: 31 w/ tables, 33 FP-guards; `tablenet_v2/`)

Fixed node-group counts: `0_stem_and_input_proj: 8`, `1_hgnet_stage0: 5`, `2_hgnet_stage1: 6`, `3_hgnet_stage2: 17`, `4_hgnet_stage3: 9`, `5a_transformer_attn: 24`, `5b_transformer_ffn: 12`, `7_pair_refiner: 15`, `8_output_heads_and_qk: 32`.

| Candidate | Bytes | `penTEDS` | `cls_acc` / `macroF1` | `RO` | FP tbl | `nodeMAE` | Standalone Gate |
|---|---:|---:|---|---:|---:|---:|---|
| `B_fp16_w_fp32_math` | 13,573,153 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.00212 | PASS |
| `C_full_fp16_arith` | — | — | — | — | — | — | FAIL (non-finite NaN/Inf) |
| `D_amp_n1..n14` | — | — | — | — | — | — | FAIL (NaN/Inf until `Mul` promoted) |
| `D_amp_n15_Mul` | 13,598,121 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.00554 | PASS (`cuda_ms=4656.53`, 17× slower) |
| `F_int8_w_only_fp32_math` | 7,910,123 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.02683 | PASS |
| `G_mixed_int8_fp16_fp32` | 7,836,010 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.02692 | PASS (failed combined 80p E2E `macroF1`) |
| `E_combo_top1_excl` | 7,920,094 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.02050 | PASS (failed combined 80p E2E `macroF1`) |
| `E_combo_top2_excl` | 7,929,898 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.01593 | PASS (failed combined 80p E2E `macroF1`) |
| `E_combo_top3_excl` | 8,542,816 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.01260 | PASS (failed combined 80p E2E `macroF1`) |
| `E_combo_top4_excl` | 11,632,156 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.01047 | PASS |
| `E_combo_top5_excl` | 12,405,371 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.00527 | PASS |
| `E_hgnet_only_int8` | 11,782,649 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.01564 | PASS |
| `E_ffn_only_int8_fixed` | 12,024,633 | 79.0699 | 100.0 / 100.0 | 64.5833 | 0 | 0.00718 | PASS |
| **`E_attn_ffn_int8`** | **10,483,803** | **79.0699** | **100.0 / 100.0** | **64.5833** | **0** | **0.00747** | **PASS (and passed 80p combined E2E!)** |

#### C. `tablenet_axial` Deployable Containers (32 real LayoutNet grids incl. 8 complex grids; `axial_v2/`)

All 32 grids covered `horizontal_merge:6`, `vertical_merge:3`, `empty_cells:5`, `multi_level_header:2`, `multi_table:2`, `mixed_indic_en:7`, `borderless`, `colspan`, `rowspan`, `dense_grid`, `sparse`, `grouped_rows`, `multiline`. Positive counts: `hmerge_thr3` (`tp=10, tn=449`), `hmerge_thr0` (`tp=30, tn=429`), `vmerge_thr0` (`tp=11, tn=495`), `header_thr0` (`tp=156, tn=466`).

| Candidate | Format | Bytes | Tensor Storage Counts | `max_logit_diff` | `h3`/`h0`/`v0`/`hd0` Acc & F1 | `htmlH` | Pass |
|---|---|---:|---|---:|---|---:|---|
| `A_orig_tnet_f32` | `TNET` | 1,731,674 | `fp32: 44` | 0.000000 | ref | 100.0% | YES |
| **`B_tn16_fp16w_fp32math`** | **`TN16`** | **868,242** | `fp16: 44` | 0.002293 | **100.0% / 100.0%** | 100.0% | **YES** |
| **`E_tnmx_keep_heads_proj`** | **`TNMX`** | **496,908** | `int8_per_row: 12, fp16: 13, fp32: 19` | 0.034019 | **100.0% / 100.0%** | 100.0% | **YES** |
| `G_tnmx_i8_f16_f32` | `TNMX` | 462,430 | `int8_per_row: 13, fp16: 19, fp32: 12` | 0.062051 | 100.0% / 100.0% | 100.0% | YES |

#### D. `router.onnx` & Protected QDQ Recognizers (`recs_v2/`)

All `rec_*` QDQ weights, scales, and zero-points verified **100% SHA-256 unchanged** (`qdq_preserved=True`):
- `router.onnx`: `159,029 B` vs `B` `86,359 B` (`PASS`, kept original FP32 — 72.7 KB negligible).
- `rec_latin.onnx`: `const_fp16` saved `16,948 B` (`0.34%`), **FAILED** `[el]` WER `+0.8000 pp` → preserved original QDQ.
- `rec_world.onnx`: `const_fp16` saved `18,933 B` (`0.17%`), **FAILED** `[gu]` WER `+0.6667 pp`, `[kn]` WER `+2.0000 pp` → preserved original QDQ.
- `rec_cjk.onnx`: `const_fp16` saved `16,993 B` (`0.31%`), **FAILED** `[zh]` CER `+0.1538 pp`, WER `+1.3333 pp` → preserved original QDQ.
- `rec_rtl.onnx`: `const_fp16` saved `16,948 B` (`0.36%`), `PASS` → preserved original QDQ (negligible < 0.4% saving).

### 4. Step 5 — Combined 80-Page E2E Validation & Pareto Selection (`opt_val/`)

| Profile / Trial | Raw MB (Δ%) | Zip MB | `tar.xz` MB | `detF1` | `penTEDS` | `cls_acc` | `RO` | `PII` | Gate vs CUDA | Gate vs CPU | Failure Summary |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---|---|
| `A_orig_baseline` | 45.037 (0.00%) | 40.859 | 40.639 | 81.3217 | — | 100.0 | — | 84.7826 (CPU) | PASS | FAIL (EP drift) | CUDA EP drift: `struct_teds` −0.5068, `pii` −0.7246, `hi` +0.2857 |
| **`tier1_fp16_mixed`** (= `accuracy_first`) | **31.530 (−29.99%)** | 28.231 | 27.765 | 81.3395 | 78.2811 | **100.0** | 68.3036 | 84.0580 | **PASS** | FAIL (same EP drift) | `det_B` + `tn_B` + `axial_B (TN16)` |
| `tier2_G_25_4mb` | 25.387 (−43.63%) | 22.42 | — | 81.3395 | 78.2811 | 99.8729 | 68.3036 | 84.0580 | FAIL | FAIL | `layout_cls_macro_f1` −0.8393 > 0.5 |
| `tier2_E_top1..3` | 25.471–26.094 | 22.50–23.09 | — | 81.3395 | 78.2811 | 99.8729 | 68.3036 | 84.0580 | FAIL | FAIL | `layout_cls_macro_f1` −0.8393 > 0.5 |
| **`storage_optimized`** (= `performance_first`, **Pareto**) | **28.069 (−37.67%)** | **24.980** | **24.685** | 81.3395 | 78.2811 | 99.8729 | 68.3036 | 84.0580 | **PASS** | FAIL (same EP drift) | `det_B` + `tn_E_attn_ffn_int8` + `axial_E (TNMX)` |
| `tier3_exploratory_smallest` | 24.969 (−44.56%) | 22.026 | 21.881 | 80.7286 | 78.0840 | 99.1176 | 66.9643 | 85.5072 | **FAIL** | **FAIL** | `det_f1` −0.5931, `macroF1` −9.3474, `heading` −2.7778, **`[bn]` CER +9.9048 pp, `[or]` CER +7.3034 pp, `[th]` WER +7.6923 pp** |

Locked manifests & reports written to gitignored `scratch/ocria_eval/`:
- `phase4_v2_optimization_report.json`
- `phase4_candidate_manifests.json`
- `precision_manifests/*.json` (34 files)
- `profiles/ort_*.json` (46+ ORT trace profiles)
- `bundle_packages_phase4/*.{zip,tar.xz}`

---

## Phase 5 — Locked Blind Final Test on Untouched `test_final/` (`DESKTOP ONNX RUNTIME VERIFIED`)

Executed **once** via `tools/ocria_pipeline/evaluate_final_test.py --cpu` (`phase5_v2_run.log`, `1h28m49s`, zero tuning against `test_final/`, SHA-256 verified reload of every artifact from `phase4_candidate_manifests.json`). Covers all **1,040 untouched pages + 1,140 script crops + 20 hybrid PDFs** on `CPUExecutionProvider`. Report written to `scratch/ocria_eval/phase5_v2_final_test_report.json`.

### 1. Summary Table (Strict Unvarnished Blind Verdict)

| Metric | `A_orig_baseline` (45.037 MB) | `tier1_fp16_mixed` / `accuracy_first` (31.530 MB, −29.99%) | `storage_optimized` / `performance_first` (28.069 MB, −37.67%) |
|---|---:|---:|---:|
| Zip / `tar.xz` (MB) | 40.859 / 40.639 | 28.231 / 27.765 | 24.980 / 24.685 |
| Standalone crops (`1,140`) | `PASS` (router `95.0877%`, CER `2.001%`, WER `15.1079%`) | **`PASS`** (**`0.000/0.000` Δ on all 19 langs**) | **`PASS`** (**`0.000/0.000` Δ on all 19 langs**) |
| Hybrid PDF check (`20`) | `PASS` (`20/20`) | `PASS` (`20/20`) | `PASS` (`20/20`) |
| `det_precision` / `det_recall` / `det_f1` (macro) | 93.3946 / 71.3828 / 80.9802 | 93.3704 / 71.3644 / **80.9559** (−0.0243) | 93.3704 / 71.3644 / **80.9559** (−0.0243) |
| `router` / `flip` / `rot180` | 100.0% / 100.0% / 100.0% | 100.0% / 100.0% / 100.0% | 100.0% / 100.0% / 100.0% |
| Tables `TP / FP / FN` (`tblF1`) | `549 / 1 / 0` (99.909) | **`549 / 1 / 0`** (99.909) | **`549 / 1 / 0`** (99.909) |
| `TEDS` / `S-TEDS` / `penTEDS` / `penSTEDS` | 74.2877 / 85.814 / 74.1527 / 85.658 | 74.3073 / 85.8661 / **74.1722** (+0.0195) / 85.7099 | 74.2849 / 85.8324 / **74.1498** (−0.0029) / 85.6763 |
| Layout `cls_acc` / `cls_macroF1` (vs ref) | 100.0 / 100.0 | **99.9918 / 99.9855** | **99.9836 / 99.9710** |
| GT block `acc` / `heading` / `para` / `RO` | 73.6898 / 87.5536 / 65.0712 / 76.6145 | 73.6898 / 87.5536 / 65.0712 / **76.6145** | 73.6898 / 87.5536 / 65.0712 / **76.6145** |
| **`pii_recall_pct` (`hits/total`)** | **`83.4385%` (`1587/1902`)** | **`83.3859%` (`1586/1902`, −0.0526 pp)** | **`83.3859%` (`1586/1902`, −0.0526 pp)** |
| Safety (`nan`/`crash`/`miss_p`/`abs_t`/`inv_tbl`) | `0 / 0 / 0 / 0 / 0` | `0 / 0 / 0 / 0 / 0` | `0 / 0 / 0 / 0 / 0` |
| Page latency `warmup / med / mean / p95` (ms) | `1777.08 / 1412.23 / 1430.01 / 2127.64` | `1654.62 / 1405.55 / 1420.19 / 2068.24` | `1858.51 / 1470.13 / 1467.89 / 2134.96` |
| Peak RSS (MiB) | 2,446.60 | 2,557.87 | 2,661.34 |
| **Strict Blind Verdict** | **PASS (baseline)** | **`FAIL` (sole reason: −1/1,902 PII token)** | **`FAIL` (sole reason: −1/1,902 PII token)** |

> **Honest Blind-Test Finding (NO tuning against `test_final/` performed):** Both Tier 1 (`31.530 MB`) and Tier 2 (`28.069 MB`) passed every detection, table, layout, reading-order, hybrid-PDF, crop, safety, and per-language CER/WER gate across all 25 language buckets and 1,040 untouched pages. Both failed **strictly and solely** because `det_B_fp16_w_fp32_math.onnx` (shared by Tier 1 and Tier 2) dropped **`1` of `1,902` PII tokens (`−0.0526 pp` vs `0.0 pp` limit)**. Follow-up hypothesis (**untested** — must be evaluated on a *new* independent validation set, never tuned on `test_final/`): keeping `det.onnx` at original FP32 (`+0.90 MB`, giving ~`32.43 MB` Tier 1 and ~`28.97 MB` Tier 2).

### 2. Per-Language Blind Results (All 25 E2E Buckets & All 19 Crop Languages)

- **Standalone crops (`1,140`, `60`/lang):** `T1` and `T2` achieved **`+0.000 / +0.000` CER/WER delta on every single language** (`en`, `ru`, `pa`, `gu`, `ta`, `ml` `0.000%` baseline; `ar 0.233%`, `bn 0.414%`, `el 0.656%`, `he 0.036%`, `hi 0.397%`, `kn 0.373%`, `or 1.365%`, `te 1.007%`, `th 1.295%`, `ja 3.496%`, `zh 4.340%`, `as 8.505%`, `ko 15.901%`).
- **E2E (`1,040` pages):** All 25 buckets passed (`+0.1 pp` CER / `+0.2 pp` WER gates):
  - Zero delta (`+0.000 / +0.000`) on: `ar (n=27)`, `bn (36)`, `el (18)`, `gu (27)`, `he (17)`, `hi (44)`, `ja (18)`, `kn (27)`, `ko (18)`, `ml (26)`, `pa (25)`, `ru (17)`, `ta (27)`, `zh (17)`, and **all 6 `mixed_*_en`** (`mixed_bn_en`, `mixed_gu_en`, `mixed_hi_en`, `mixed_ml_en`, `mixed_ta_en`, `mixed_te_en`).
  - Minor positive deltas (all passing): `as (n=27, base 28.315/74.435)`: **`+0.060/+0.181`**; `or (n=27, base 18.123/53.241)`: **`+0.042/+0.000`**.
  - Minor improvements: `en (n=511)`: `−0.002/−0.006`; `te (n=26)`: `−0.123/−0.427`; `th (n=16)`: `−0.110/−0.962`.
  - Note: Large baseline E2E CER on Indic scripts (`te 53.3%`, `kn 42.5%`, `gu 28.8%`, `as 28.3%`) reflects unmodified upstream `OCRia-nano-1.5` `det` recall (`71.38%`) and `router` misrouting on short/mixed crops (`95.09%`), **not** precision quantization loss.

---

---

## `OCRia-nano v1.5.2` — Acquisition, Steps 1–5 Recovery, Native ARM64/NCNN Parity, Live `CPH2767` ML Kit Benchmark & Stage 7 Validity Audit

- **Repository HEAD (fast-forwarded from PR #47):** `c917b67d66f75559d9b837461f096871421c0e6f` (`215` commits pulled cleanly)
- **Pinned `v1.5.2` Upstream References:**
  - `llamaindex/OCRia-nano` tag **`v1.5.2`**: commit `a3663803aa9d5b18a04cd1b4cd6177931c4e06d2` (identical tree to `main` `10a92129` on 2026-12-15)
  - `run-llama/liteparse` tag **`crates-v2.26.0`** (`2026-12-17`): `crates/liteparse/src/ocr/ocria/package.rs`
  - **`LICENSE` byte-identical to `v1.5.0`** (`18,676 B`, SHA-256 `e371da791402bf95...`): Attachment A §2(c) Competing Service clause and GPL-3.0 incompatibility remain **UNRESOLVED** external legal blockers.
  - All 17 `v1.5.2` package files + 3 docs SHA-256 verified into gitignored `scratch/ocria_models/raw_v1.5.2/` (primary bundle = `45,008,876 B` / `45.009 MB`). `v1.5.2` updates all weights except `router.onnx` and adds `.u8.onnx` x86 non-VNNI variants for all 4 recognizers (skipped on ARM64).
- **Physical Android Hardware Verified:** **`CPH2767`** (`3C161H0023500000`), Android **API 37**, `arm64-v8a`, `11.15 GB` RAM.

### Step 1 — `v1.5.2` `28.939 MB` Primary Candidate & Independent `v2` Validation (`DESKTOP ONNX RUNTIME VERIFIED`)

Existing locked `v1` `test_final/` (`phase5_v2_final_test_report.json`) was preserved completely unchanged. Generated fresh disjoint splits via `tools/ocria_pipeline/datasets/corpus_v2.py` (`scratch/ocria_datasets_v2/`: **`val_v2`** `118` pages / `190` crops / `4` PDFs; **`test_final_v2`** `176` pages / `285` crops / `6` PDFs).

**Primary `v1.5.2` candidate (`scratch/ocria_eval/candidate_v152_28_9mb_manifest.json`):**
- `det.onnx` (`v1.5.2` orig FP32): `1,841,589 B`
- `router.onnx` (orig FP32): `159,029 B`
- `rec_latin.onnx` (`v1.5.2` orig QDQ INT8): `4,908,333 B`
- `rec_world.onnx` (`v1.5.2` orig QDQ INT8): `11,030,166 B`
- `tablenet_E_attn_ffn_int8_v152.onnx`: `10,485,831 B` (`sha256: 1b7f7eafd0c2ac05...`)
- `tablenet_axial_E_keep_heads_proj_v152.tnmx`: `496,944 B` (`sha256: d6eca747266803c0...`)
- 5 aux JSON files (`det.meta.json` `17 B`, `rec_latin.charset.json` `5,106 B`, `rec_latin.meta.json` `36 B`, `rec_world.charset.json` `11,602 B`, `rec_world.meta.json` `36 B`; total `16,797 B`)
- **Total raw bundle:** **`28,938,689 B` (`28.939 MB`, `−35.70%` vs `45.009 MB`; `zip = 25.812 MB`, `tar.xz = 25.537 MB`)**. *(v1.5.0 variant also built: `28,966,822 B` / `28.967 MB`, `zip = 25.823 MB`, `tar.xz = 25.548 MB`.)*

| Split | Engine | `detF1` (0–100) | `penTEDS` | `cls` (self-agree) | PII (`hits/total`) | `newly_missed` | `cropCER` | Gate |
|---|---|---:|---:|---:|---:|---:|---:|---|
| **`val_v2`** (118p / 190c) | `v1.5.0` orig (45.04 MB) | 79.2413 | 98.4511 | — | `264/276` | — | `2.8645%` | baseline |
| **`val_v2`** (118p / 190c) | `v1.5.2` orig (45.01 MB) | **80.9029** (+1.66) | **98.6363** | 100.0 | **`267/276`** (+3) | — | `3.1581%` | baseline |
| **`val_v2`** (118p / 190c) | **`v1.5.2` 28.939 MB** | **80.9029** | **98.6363** | **100.0** | **`267/276`** | **`0`** | `3.1581%` | **`PASS`** |
| **`test_final_v2`** (176p / 285c) | `v1.5.0` orig (45.04 MB) | 80.7942 | 97.1019 | — | `415/428` | — | `2.8896%` | baseline |
| **`test_final_v2`** (176p / 285c) | `v1.5.2` orig (45.01 MB) | **82.1402** (+1.35) | **98.3617** (+1.26) | 100.0 | **`417/428`** (+2) | — | **`2.6019%`** | baseline |
| **`test_final_v2`** (176p / 285c) | **`v1.5.2` 28.939 MB** | **82.1402** | **98.5976** (+0.24) | **100.0** | **`417/428`** | **`0`** | **`2.6019%`** | **`PASS`** |

*(Note: `run_v152_steps1_to_5.py` exited during Step 2 on an opset-17 `ReduceSum` bug before writing the JSON file; Step 1 stdout values are recorded verbatim above from `v152_steps1_to_5.log`, and `candidate_v152_28_9mb_manifest.json` + all `opt_v152/*` artifacts exist on disk.)*

### Step 2 — `v1.5.2` NCNN/PNNX Conversion & Physical `CPH2767` ARM64 `TNMX` Execution

Three genuine PNNX/NCNN root causes discovered and fixed **without approximation**:
1. **`ncnn.Mat(np_arr)` dangling borrow** in `convert_ncnn.py` — fixed with `.clone()` / owning `ncnn.Mat(w, h, c)`.
2. **`det.onnx` `Reduction(axis=0, keepdims=1)` CPU bug** — x86 NCNN CPU failed to reduce `[3, H, W] -> [1, H, W]`, causing OOB read (`1.54e16`, `cos = 0.28`). Replacing `Mul([0.299, 0.587, 0.114]) + ReduceSum` with an exact **1×1 `Conv`** fixed CPU to **`cos = 1.0000000, IoU = 1.000000`**.
3. **`rec_latin.onnx` / `rec_world.onnx` folded ReLUs + invalid `Reduction(1->2)`** — both graphs have **zero `Relu` nodes** (ORT folded ReLUs into `UINT8` `Q->DQ`, `zp=0 -> [0.0, 255*scale]`), and PNNX fused `ReduceMax+ArgMax` into an illegal 2-output `Reduction`. Rewriting activation `Q->DQ` to exact `Clip((qmin-zp)*s, (qmax-zp)*s)` and cutting at raw CTC logits `/m/head/Conv_output_0` achieved **`pnnx_unlowered_ops: []`** and **`missing_from_arm64_enum: []`**.

| Model (`v1.5.2`) | PNNX / NCNN Status | CPU Parity | Vulkan FP16 Parity (RTX 4050) | NCNN `.bin` Size Note |
|---|---|---|---|---|
| `det.onnx` (1×1 Conv luma) | `rc=0`, `unlowered=[]` | **`cos=1.0000000`, `IoU=1.000000`** (`175 ms`) | **`cos=0.9999999`, `IoU=0.999547`** (`24.1 ms`) | FP32/FP16 supported |
| `router.onnx` | `rc=0`, `unlowered=[]` | **`group=100.0%`, `flip=100.0%`** | — | FP32/FP16 tiny |
| `rec_latin.onnx` (QDQ-Clip) | `rc=0`, `unlowered=[]`, `missing=[]` | **`96.88%` vs orig (`exact_vs_clip=True`, `41.15 ms`, `'Q2'`)** | **`96.88%` (`'Q2'`, `2967 ms` compile)** | **Unfolded: `18.25 MB` FP32 / `9.16 MB` FP16** (vs `4.91 MB` QDQ INT8!) |
| `rec_latin.onnx` (QDQ-Clip+Round) | ONNX verified | **`100.0%` EXACT CTC IDs** (`'Q2'`) | — | — |
| `rec_world.onnx` (QDQ-Clip) | `rc=0`, `unlowered=[]`, `missing=[]` | **`98.44%` vs orig (`exact_vs_clip=True`, `28.77 ms`, `'বাংলা: ডিজিটাল নথি ২'`)** | **`98.44%` (exact Bengali!, `876 ms`)** | **Unfolded: `42.07 MB` FP32 / `21.09 MB` FP16** (vs `11.03 MB` QDQ INT8!) |
| `tablenet.onnx` (orig & `E_attn_ffn_int8`) | **`rc=-1` (FAIL)** | Monolithic 6-input dynamic Transformer+HGNet unsupported by PNNX | — | Needs ORT/XNNPACK or static HGNet + C++ Transformer |
| **`tablenet_axial` (`TNET`/`TN16`/`TNMX E`)** | **Pure C++17 (`NDK 27.2`, `-Wall -Wextra`, 16 KB align)** | **LIVE `CPH2767` ARM64 API 37:** `TNET` **`5.85 ms`** (`diff=6.7e-6`), `TN16` **`5.68 ms`** (`diff=5.7e-6`), **`TNMX E` `5.62 ms`** (`diff=7.6e-6` vs PyTorch) | — | **`TNMX E`: `497 KB` (~71% smaller)** |

*Also tested earlier on `v1.5.0` on `CPH2767`: `TNET=8.19 ms (diff=4.8e-6)`, `TN16=4.67 ms (diff=2.9e-6)`, `TNMX E=3.79 ms (diff=4.8e-6)`. Note: Android **Vulkan** NCNN runtime for `det`/`rec` is `NOT VERIFIED` yet (only desktop RTX 4050 Vulkan was tested).*

### Steps 3 & 4 — Independent 1-by-1 Ablations & Refined `FAST`/`ACCURATE`/`PRIVACY` Profiles (`val_v2/`, 52 pages, `v1.5.2 28.939 MB`)

| Experiment | `detR` | Mean CER | `te` | `kn` | `gu` | `as` | PII | Med (ms) | Outcome |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| `0_baseline_raw` | 65.33 | 22.93% | 65.25 | 40.97 | 43.75 | 26.25 | 109/112 | 854 | Baseline |
| `1_adaptive_multires` | 65.33 | 22.93% | 65.25 | 40.97 | 43.75 | 26.25 | 109/112 | 908 | Kept (safe guard) |
| `2_overlapping_tiling` | 65.05 | 23.98% | 63.75 | 40.97 | 61.38 | 27.00 | 109/112 | 1158 | **DROPPED** (fragmented boxes) |
| `3_faint_small_thresh045` | 65.64 | 25.04% | 69.32 | 55.61 | 68.62 | 26.52 | 110/112 | 893 | **DROPPED** (+14.6 pp `kn`, +24.9 pp `gu`) |
| `4_rect_vert_pad_018` | 57.54 | **46.01%** | 79.88 | 82.25 | 83.40 | 61.44 | 107/112 | 738 | **DROPPED** (bleeds adjacent lines!) |
| **`5_conf_aware_routing`** | **67.29** | **19.12%** (−3.81 pp) | **62.24** | 40.97 | **15.84** (−27.9 pp) | 26.25 | 106/112 | 914 | **KEPT** |
| **`6_alt_rec_retry`** | **67.37** | **21.89%** (−1.04 pp) | 65.25 | 40.97 | **31.57** (−12.2 pp) | 26.25 | **109/112** | 876 | **KEPT** |
| `7_unicode_nfc_safe` | 65.33 | 22.93% | 65.25 | 40.97 | 43.75 | 26.25 | 109/112 | 873 | **KEPT** |
| `8_privacy_sel_recovery` | 65.41 | 22.92% | 65.25 | 40.97 | 43.75 | 26.25 | 109/112 | 881 | **KEPT** (`PRIVACY`) |
| **Refined `FAST`** (no layout) | 65.33 | 22.93% | 65.25 | 40.97 | 43.75 | 26.25 | **109/112** | **879** | `VERIFIED: 52` |
| **Refined `ACCURATE`** (+ layout) | **67.37** | **19.11%** | **62.24** | 40.97 | **15.84** | 26.25 | 106/112* | 1381 | `VERIFIED: 52` |
| **Refined `PRIVACY`** (no layout) | **67.37** | **19.11%** | **62.24** | 40.97 | **15.84** | 26.25 | 106/112* | 1026 | **`PARTIAL: 5, VERIFIED: 47`** |

*\*Note: 3 `PAN` tokens (alphanumeric with only 4 digits) slipped past the `len(orig_digits) < 6` ASCII PII guard during `rec_latin -> rec_world` retry; extending the guard to regex `PAN`/email/alnum IDs is an open Stage 3 polish item.*

### Step 5 — Memory Breakdown & Desktop RSS Root Cause (`stage5` / `ocria_v152_steps3_4_5_report.json`)

- **Isolated ORT CPU session RSS probes (`v1.5.2`):**
  - `det_v152` (`1600×1248`): sess `+4.4 MiB`, run `+201.9 MiB`, **`peak +206.3 MiB`** (largest single spike).
  - `rec_latin_v152` (`B16, W512`): `peak +30.2 MiB` (file `4.91 MB`, FP32-equiv `18.48 MB`, `163` DQ nodes, `+12.95 MiB` if expanded).
  - `rec_world_v152` (`B16, W512`): `peak +52.8 MiB` (file `11.03 MB`, FP32-equiv `42.45 MB`, `185` DQ nodes, `+29.97 MiB` if expanded).
  - `tablenet_v152_orig` (`N=64`): sess `+44.7 MiB`, run `+82.6 MiB`, **`peak +127.3 MiB`**.
  - **`tablenet_v152_E_attn_ffn_int8` (`N=64`): `peak +116.1 MiB` (`+109.7 MiB` with `enable_mem_pattern=False`) — 11.2–17.6 MiB *LOWER* than FP32!** (file `10.49 MB`, `24` DQ nodes).
  - Axial load delta: `TNET` `+1.70 MiB`, `TNMX E` `+2.01 MiB` (temporary decode overhead).
- **Root cause of desktop `2,447 → 2,661 MiB` (+214.7 MiB):** Sequential execution of 3 full 1,040-page profiles inside a single Python process (`base_cls_cache` + allocator high-water mark), NOT `tablenet_E_attn_ffn_int8` bloat.
- **`O(N^2)` LayoutNet pairwise attention peak (FP32 / FP16):** `N=64` `2.44/1.22 MiB`, `N=128` `9.75/4.88 MiB`, `N=256` `39.0/19.5 MiB`, `N=384` `87.75/43.88 MiB`, `N=512` **`156.0/78.0 MiB`**. Android Kotlin policy (`OcrMemoryBudget.kt`) partitions `N > 256` into overlapping windows (`size=192, overlap=48`).

### Stage 6 — Live Physical-Device `CPH2767` Google ML Kit vs `OCRia-nano v1.5.2 (28.939 MB)` (`28` identical `val_v2` docs)

Executed bundled ML Kit (`MlKitBenchmarkDeviceTest.kt`, `4.833 s`, `OK (1 test)`) on **`CPH2767` (API 37, `arm64-v8a`)**: peak PSS **`414.7 MiB`**, battery delta **`1,000 µAh`**, latency **`54–148 ms/doc`**.

| Bucket | Engine | CER (%) | `det_recall` (%) | PII Recall (%) |
|---|---|---:|---:|---:|
| **ML Kit dedicated (`en`, `hi`, `zh`, `ja`, `ko`)** | Google ML Kit (on-device) | 20.0045 | 77.7169 | **`100.0`** |
| **ML Kit dedicated (`en`, `hi`, `zh`, `ja`, `ko`)** | OCRia `v1.5.2 FAST` / `ACCURATE` *(excl. `rec_cjk`)* | **9.1314** / **9.1535** | **90.0160** / **90.3948** | `96.875` |
| **No dedicated ML Kit (`bn`, `as`, `gu`, `pa`, `or`, `ta`, `te`, `kn`, `ml`, `th`, `ar`, `he`)** | Google ML Kit (Latin fallback) | 77.6704 | 28.6902 | `100.0` (ASCII) |
| **No dedicated ML Kit** | **OCRia `v1.5.2 FAST` / `ACCURATE`** | **27.1750** / **25.2245** | **54.5621** / **55.2974** | **`100.0`** |

**Migration Decision:** **DO NOT REMOVE ML Kit yet.** ML Kit achieved `100.0%` PII recall, `0.00%` `ko`, `2.17%` `ja`, `2.35%` `zh`, `54–148 ms/doc`, and `414.7 MiB` PSS, and OCRia remains blocked on (a) full on-device NCNN/LayoutNet Android memory/battery profiling, (b) alphanumeric `PAN` guard fix in `ACCURATE`/`PRIVACY`, and (c) LlamaIndex licensing resolution.

### Stage 7 — Benchmark Validity & Leakage Audit (`stage7_benchmark_validity_audit.json`)

- **`layout_cls_acc_pct = 100.0%`** is **baseline self-agreement**, NOT independent ground truth. Independent GT layout block metrics on `v1 test_final`: **`73.69%` class acc, `87.55%` heading recall, `65.07%` paragraph recall**.
- **Cross-split overlap:** `v1 ↔ v2` has **`0` exact images, `0` dHash collisions, `1` shared line (`0.25–0.33%`), `0.08–0.09%` trigrams**. Within `v1` (`opt_val ↔ test_final`: `8.62%` lines, `10.66%` trigrams) and within `v2` (`val_v2 ↔ test_final_v2`: `21.67%` lines, `14.76%` trigrams) template pools are shared; real-world photographed documents remain required before production claims.
- **Wilson 95% CIs on `v1 test_final`:** baseline PII `83.44% [81.70%, 85.04%]` (`1587/1902`), table recall `100.0% [99.31%, 100.0%]` (`549/549`), crop router `95.09% [93.67%, 96.20%]` (`1084/1140`).

### Phase 6–10 Remaining Blockers (`NOT VERIFIED`)
- Legal/licensing blocker unchanged: **Attachment A §2(c) Competing Service clause + GPL-3.0 incompatibility** (`LICENSE` byte-identical in `v1.5.2`). Keep all restricted binaries/datasets strictly inside gitignored `scratch/`.

---

## OpenCV 5.1.0 Native ONNX Inference Evaluation (`ENGINE_OPENCV`, Zero ONNX Runtime)

### 1. Current SDK & 4.14.0 → 5.1.0 Breaking API Audit (`SOURCE VERIFIED`)

- **Current in-tree SDK:** `OpenCV 4.14.0` (`0654a42e19215ef25b1d367d822f3c630447e7c7`), `opencv_contrib` (`a8e9acd62cabd30419dba83007f2ac0d07de5e2c`), `NDK 27.2.12479018`, `c++_static`, `arm64-v8a` (`libopencv_java4.so` = **`25,520,392 B` / `25.52 MB`**) + `x86_64` (`61,278,920 B`). `BUILD_MODULES` already enables `dnn` (`core,imgproc,imgcodecs,video,videoio,photo,objdetect,dnn,wechat_qrcode,java`). `android/app/src/main/cpp/CMakeLists.txt` links NCNN + libjpeg-turbo only (no direct OpenCV C++ JNI).
- **Upstream 5.1.0 release SHAs verified:** `opencv/opencv` `5.1.0` = `e4f78fbcf1a773fbed69e14500e8b734963eb585`; `opencv/opencv_contrib` `5.1.0` = `b67a855188a3d683813731010f6d39ac614733a4`.
- **In-place `android/opencv-sdk` upgrade NOT performed** due to 3 verified breaking blockers below (evaluated cleanly inside gitignored `scratch/opencv51_android_arm64_dnn/` and `scratch/opencv51_src/`):
  1. **`WeChatQRCode` Caffe → ONNX break:** `opencv_contrib` `5.1.0` (`wechat_qrcode.hpp`, `ssd_detector.cpp`, `super_scale.cpp`) removed the 4-argument Caffe constructor and calls `dnn::readNetFromONNX` (2-arg ONNX constructor). VeilFrame ships Caffe assets (`android/app/src/main/assets/cv/wechat_qr/{detect,sr}.{caffemodel,prototxt}`). `opencv/opencv_extra`'s `testdata/dnn/wechat_2021-01` returned HTTP 404, `WeChatCV/opencv_3rdparty` has no ONNX branch, and `opencv_contrib 5.1.0`'s own `test_qrcode.cpp:58–63` comments out model loading.
  2. **7 moved Java APIs + native library rename:** `libopencv_java4.so` → **`libopencv_java5.so`** (`StaticHelper.java:19`). Moved symbols used in VeilFrame: `Calib3d.estimateAffinePartial2D`, `Imgproc.approxPolyDP`, `Imgproc.arcLength`, `Imgproc.contourArea`, `Imgproc.getRotationMatrix2D`, `Imgproc.isContourConvex` → `org.opencv.geometry.Geometry`; `Imgproc.goodFeaturesToTrack` → `org.opencv.features.Features`. (`DISOpticalFlow`, `TrackerMIL`, `QRCodeDetector`, `Imgcodecs` constants remain.)
  3. **Transitive module dependency shift:** `modules/dnn/CMakeLists.txt:21` requires `opencv_geometry`; in split ARM64 builds, `libopencv_features.so`, `libopencv_objdetect.so`, `libopencv_video.so`, and `libopencv_wechat_qrcode.so` all declare `DT_NEEDED: libopencv_dnn.so`.

### 2. Operator, Backend & Dynamic-Shape Compatibility (`SOURCE VERIFIED` / `DESKTOP VERIFIED`)

- **Explicit engine selection:** `cv2.dnn.readNetFromONNX(path, cv2.dnn.ENGINE_OPENCV)` with `DNN_BACKEND_OPENCV` + `DNN_TARGET_CPU` (verified `ENGINE_OPENCV != ENGINE_ORT`; zero ORT fallback).
- **Non-CPU backend status (`net_impl_backend.cpp:376–390`, `net_impl2.cpp:612–709`):** `ENGINE_OPENCV` supports CPU and (when built with `WITH_CUDA=ON` + cuBLAS + cuDNN) **all-or-nothing whole-graph CUDA** (if any single op lacks a CUDA exec or dynamic shape handler, the entire graph falls back to CPU). OpenCL/Vulkan/NPU are unsupported in the new graph engine (`"Targets are not supported by the new graph engine for now"`). Standard PyPI `opencv-python==5.1.0` reports `cuda count: 0`, and CUDA Toolkit (`nvcc`) is not installed on this Windows host → **RTX 4050 CUDA benchmarking for OpenCV 5.1 is `NOT VERIFIED`**.
- **Dynamic shapes on reused `Net` (`scratch/ocria_eval/opencv51_dynamic_shapes.json`):**
  - `det.onnx` (`256×320` → `1600×1248`, 5 shapes): all `cos=1.0000000`, `max ≤ 1.16e-6`, `8.2–136.6 ms`.
  - `router.onnx` (`B=1, 4, 16, 32`): all `cos=1.0000000`, `max ≤ 1.67e-6`, `0.94–20.67 ms`.
  - `rec_latin.onnx` (QDQ INT8, 8 `(B, W)` from `1×128` → `1×1920` → `1×128`): **all 8 `ids exact=100.00%`** (`8.0–104.3 ms`).
  - `rec_world.onnx` (QDQ INT8, 8 `(B, W)` from `1×128` → `1×1920` → `1×128`): 7/8 `ids exact=100.00%`, `(4, 512)` `99.8047%` (`13.0–155.0 ms`).
  - `tablenet_E_attn_ffn_int8_v152.onnx` (6-input dynamic Transformer+HGNet+`GridSample`+`LayerNormalization`+INT8 Attn/FFN, `N=4 → 512` with `uint8` `mask` padding): **all 8 `N` values**: `node`/`pair`/`cls`/`order`/`x` **`cos=1.0000000`, `max ≤ 2.29e-5`**, `N=512: 305.3 ms`.

### 3. Desktop Full Real-Data Parity (`val_v2` & `test_final_v2`, Locked `28,938,689 B` Bundle)

Report: `scratch/ocria_eval/opencv51_ocria_v152_full_report.json` (zero ORT sessions in `OpenCvDnnSession`; `-ffast-math` / `/fp:fast` in OpenCV DNN `CMakeLists.txt:43–47`).

| Split | Engine | Crop `CER` (`exact`) | `router` | `conf` diff max/mean | `detF1` | Tables `TP/FP/FN` (`penTEDS` / `penSTEDS`) | `clsAgree` | `PII` (`miss`/`rec`) | Med / P95 (ms) | Safety |
|---|---|---:|---:|---:|---:|---|---:|---:|---:|---|
| `val_v2` (118p / 140c) | ORT CPU | `1.7287%` | 100.0% | ref | 78.2321 | `[39,0,0]` (`98.6363` / `99.7253`) | ref | `266/276` | `1891.6 / 3999.7` | 0/0/0/0 |
| **`val_v2` (118p / 140c)** | **CV 5.1 `ENGINE_OPENCV`** | `1.8445%` (`131/140`) | 100.0% | `0.0345 / 0.0049` | 77.8620 | **`[39,0,0]` (`98.3158` / `99.7253`)** | 98.19% | **`265/276` (`1`/`0`)** | **`756.8 / 3593.3` (2.50× faster)** | **0/0/0/0** |
| `test_final_v2` (176p / 210c) | ORT CPU | `1.1331%` | 100.0% | ref | 78.8400 | `[64,0,0]` (`98.5976` / `99.4028`) | ref | `415/428` | `1445.1 / 2264.7` | 0/0/0/0 |
| **`test_final_v2` (176p / 210c)** | **CV 5.1 `ENGINE_OPENCV`** | `1.1486%` (`198/210`) | 100.0% | `0.0212 / 0.0043` | 78.6323 | **`[64,0,0]` (`97.8468` / `99.4028`)** | 99.69% | **`414/428` (`1`/`0`)** | **`430.9 / 2339.6` (3.35× faster)** | **0/0/0/0** |

- **Crops exceeding ±0.1 pp CER / ±0.2 pp WER:** `val_v2`: `gu +0.2381`, `or +0.3333`, `ru +0.6563`, `th +0.3922` (`en`/`hi`/`bn`/`as`/`kn`/`ml`/`pa`/`ta`/`te`/`el`: `0.0000` Δ). `test_final_v2`: `kn +0.1754`, `or +0.5826` (`as -0.1802`, `te -0.3508`, `ru -0.0104` improved).
- **Exact root cause of both PII misses (`CODE VERIFIED`):** Both single-character drops occurred inside `rec_world` QDQ INT8 rounding (`val_v2_p0115`: `billing.901@kestrel-65.org` → `biling.901@kestrel-65.org`; `test_final_v2_p0125`: `RMXYM9898Y` → `RMXY9898Y`). **`det`, `router`, and `tablenet_E` produced identical table detections and `penSTEDS`.**

### 4. Isolated Desktop RSS & Weight Expansion (Uncontended, `task-9279`)

| Model (`v1.5.2`) | File MB | ORT Load / Warm Med (ms) | CV5.1 Load / Warm Med (ms) | ORT Load / Peak RSS Δ (MiB) | CV5.1 Load / Peak RSS Δ (MiB) |
|---|---:|---:|---:|---:|---:|
| `det.onnx` (`1600×1248`) | 1.842 | `29.3 / 68.1` | **`24.0`** / `78.9` | `+16.19 / +358.00` | **`+11.90 / +320.68`** |
| `router.onnx` (`B=16`) | 0.159 | `10.8 / 0.7` | **`9.0`** / `2.2` | `+10.43 / +22.74` | **`+9.41`** / `+25.07` |
| `rec_latin.onnx` (QDQ INT8, `B=8, W=512`) | 4.908 | `63.4 / 24.3` | **`41.3`** / `99.5` (4.1× slower) | `+21.95 / +38.61` | **`+8.66` / `+75.72`** |
| `rec_world.onnx` (QDQ INT8, `B=8, W=512`) | 11.030 | `87.5 / 43.0` | **`76.4`** / `212.0` (4.9× slower) | `+35.46 / +50.23` | **`+17.03` / `+111.90`** |
| `tablenet_E` (`N=64`, 6-in) | 10.486 | `515.9 / 74.1` | **`340.1 / 68.2` (faster)** | `+39.79 / +147.38` | `+41.17` / **`+135.91`** |

### 5. Native Android `arm64-v8a` Build, Binary Size & Live `CPH2767` Execution (`PHYSICAL ARM64 HARDWARE VERIFIED`)

- **OpenCV 5.1.0 ARM64 build (`NDK 27.2.12479018`, `android-33`, `c++_static`, `WITH_ONNXRUNTIME=OFF`, `16 KB` `p_align=0x4000`):** `1,175/1,175` targets succeeded. **`DNN MLAS: YES (ARM64: NEON SGEMM, NEON SGEMV)`**. Zero `onnxruntime` in `DT_NEEDED`.
- **Native size comparison (uncompressed in APK):**
  - Existing `app-debug.apk`: **`235,332,802 B` (`235.33 MB`)**; `lib/arm64-v8a/` total = `106,348,920 B` (`libopencv_java4.so` = `25,520,392 B`, `libmlkit_google_ocr_pipeline.so` = `11,064,544 B`, `libveilframe_ncnn.so` = `15,834,240 B`).
  - OpenCV 5.1.0 split stripped ARM64 `.so`s: **`30,315,016 B` (`30.32 MB`)** total (`libopencv_dnn.so` = `10,616,448 B`; excl. `dnn`+`wechat_qrcode` = `19,148,864 B`) → **`+4.79 MB`** vs `libopencv_java4.so` (and likely smaller as a single fat `libopencv_java5.so`).
  - Latest Maven Central **`onnxruntime-android 1.32.0`**: AAR `59,335,382 B`; `jni/arm64-v8a/libonnxruntime.so` = **`36,307,784 B`** + `libonnxruntime4j_jni.so` `122,192 B` = **`+36.43 MB`** uncompressed (`13.78 MB` compressed) → **OpenCV 5.1.0 saves ~`31.64 MB` uncompressed APK vs adding full `onnxruntime-android`**.
- **Live `CPH2767` (API 37, `arm64-v8a`, `6×3.32 GHz + 2×3.80 GHz`, isolated process per model, `test_opencv51_ocria_arm64`):**

| Component (`v1.5.2`) | `t=2` Med (ms) | `t=4` Med (ms) | **`t=8` Med (ms)** | Load `VmRSS` Δ (MiB) | Cold `VmRSS` Δ (MiB) | `Pss` (MiB) | `mallinfo2` Cold Δ (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|
| `det` (`1600×1248`) | 223.04 | 193.38 | **`109.94`** | +5.90 | +315.53 | 345.87 | +326.80 |
| `router` (`B=16`) | 11.55 | 9.95 | **`3.03`** | +3.49 | +19.01 | 27.64 | +15.81 |
| `rec_latin` (`B=8, W=512`) | 805.98 | 509.36 | **`296.90`** | +9.08 | +68.15 | 76.61 | +67.54 |
| `rec_world` (`B=8, W=512`) | 1,634.74 | 823.33 | **`518.75`** | +15.15 | +103.65 | 111.74 | +99.40 |
| `tablenet_E` (`N=64`, 6-in) | 149.89 | 91.87 | **`72.20`** | +36.63 | +154.70 | 164.82 | +159.56 |
| `axial_tnmx_E` (`6×4`) | **`10.00`** | — | — | — | — | — | — |

- **Real text crops on `CPH2767` (`test_opencv51_real_crops`, `ENGINE_OPENCV`, zero ORT):**
  - English (`rec_latin`, `W=768`): **`97.92%` exact CTC IDs**, **exact text** `'Audit Control Ledger Reference 7391 #35'`, `t=1: 298.64`, `t=2: 155.63`, `t=4: 110.49`, **`t=8: 60.47 ms`**.
  - Bengali (`rec_world`, `W=512`): **`98.44%` exact CTC IDs**, **exact text** `'স্বাস্থ্য বীমা পরিশোধের চূড়ান্ত স্মারকপত্র #41'`, `t=1: 405.19`, `t=2: 211.36`, `t=4: 108.77`, **`t=8: 76.25 ms`**.
- **Battery & Thermal (`CPH2767`):** `t=2` burst: `charge_counter -1,000 µAh`, `thermal_zone0 43.6 → 50.2 °C`; `t=4` burst: `0 µAh` delta, `41.7 → 54.8 °C`; `t=8` burst: `0 µAh` delta, `54.0 → 61.0 °C`. Production should default to `cv::setNumThreads(4)` (or thermal-adaptive `4..6`) rather than OpenCV's conservative `2` or hot `8`.

### 6. Privacy Guard Fix & Architectural Recommendation (`CODE VERIFIED` / `UNIT TEST VERIFIED`)

- **Fixed PAN/GSTIN/IFSC/email/alnum ID guard** in `tools/ocria_pipeline/golden_ref/profiles.py` (`extract_protected_ascii_pii`, `preserves_protected_ascii_pii`) and `android/app/src/main/java/com/veilframe/app/ocr/OcrProcessingProfile.kt` (`OcrPiiPreservationGuard`). Verified: `pytest tools/ocria_pipeline/tests/` (**`12 passed`**), `:app:testDebugUnitTest --tests "com.veilframe.app.ocr.OcrEnginePolicyTest"` (**`BUILD SUCCESSFUL`**). Apples-to-apples 52-page `val_v2` check (`stage4_pan_guard_verified.json`): `FAST = 108/112`, `ACCURATE = 108/112`, `PRIVACY = 108/112` (`rescued: 23 → 20`, blocking the 3 PAN-corrupting swaps while keeping `gu 43.745 → 15.836%`).
- **Recommended architecture (do NOT bundle full `onnxruntime-android 36.43 MB`):**
  1. **Use OpenCV 5.1.0 `ENGINE_OPENCV` for `det.onnx`, `router.onnx`, and `tablenet_E_attn_ffn_int8_v152.onnx` + pure C++17 `TNMX E` axial head** — verified `cos=1.0`, identical table counts, faster than ORT CPU on `tablenet_E` and 2.5–3.35× faster E2E desktop, only `+4.79 MB` split `.so` delta over 4.14.0.
  2. **For `rec_latin.onnx` & `rec_world.onnx` (QDQ INT8):** evaluate either (a) a **reduced custom-op ORT Mobile build** (CNN/QDQ/CTC ops only; exact `.so` size `NOT VERIFIED`) OR (b) **strict-FP32/QDQ-int8 NCNN (`ncnn2int8`)** — because `ENGINE_OPENCV` currently expands `rec_*` ~7× in forward RAM and drops 1 char on 2 PII tokens (`billing`→`biling`, `RMXYM9898Y`→`RMXY9898Y`).
  3. **Keep NCNN** for existing VeilFrame features (RIFE, RealSR, matting, PII detectors).
  4. **Keep Google ML Kit** until `WeChatQRCode` ONNX assets + 7 moved OpenCV 5.x APIs + `rec_*` QDQ parity + on-device full-pipeline regression gates + LlamaIndex licensing are resolved.

---

## OpenCV 5.1.0 Production Migration, Patched ARM64 `NEON_DOTPROD` & P0–P7 Status

### P0 — `WeChatQRCode` ONNX Migration (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- **Upstream Apache-2.0 ONNX models acquired** from `opencv/opencv_contribution/tree/main/wechat_qr` (`LICENSE`: Apache-2.0, Copyright (C) 2021 THL A29 Limited, a Tencent company — GPL-3.0 compatible):
  - `detect_2026april.onnx` (`985,788 B`, SHA-256 `a533c75ec6866759eb28ff8cfb11d30b4887f838124a9ff4ac477e25ad6c7f9f`). Numerical parity vs 4.14.0 `detect.caffemodel`: **`dets>0.1: 1/1`, `max diff top10 = 2.384e-07`**.
  - Upstream `sr_2026april.onnx` (`26,467 B`, SHA-256 `125ab273d59717c5bf4c5dfb674aa9630d3df42e05b99d2d6fa5ffea32fe34f6`) hardcoded `Crop1_ends22 = [447, 447]`, emitting clamping warnings for crops `< 224×224`.
  - Fixed reproducibly via `tools/ocria_pipeline/fix_wechat_sr_dynamic.py` (weights 100% untouched; replaces static `Crop1_ends22` with `Shape(upsample/rec)[2:4]` and strips stale `value_info` / initializer inputs) → **`sr_2026april_dynamic.onnx`** (`24,871 B`, SHA-256 `9044536ef276e9a453586eb3033124b99f88ffcedcfd7a02f6db943b4b08a989`). Parity vs 4.14.0 `sr.caffemodel`: `224×224`: `6.795e-06` (`ORT vs CV5.1 = 8.64e-07`); `68×68`: `6.199e-06` (`ORT vs CV5.1 = 7.30e-07`); `300×300`: `ORT vs CV5.1 = 1.31e-06`. Zero clamping warnings; init latency dropped `58.39 → 36.76 ms`.
- **Apples-to-apples 8-PNG stress parity on `CPH2767` (`WeChatQrStressParityTest`):**
  - OpenCV **4.14.0 Caffe**: **`5/8`** (`clean_256` `7.38 ms`, `blur_gauss7` `7.02 ms`, `rot_37deg` `7.65 ms`, `dense_512` `8.82 ms`, `oversized_2400` `16.20 ms`; failed `small_80`, `tiny_48_in_640` [24×24 px], `damaged_15pct`).
  - OpenCV **5.1.0 ONNX** (inside `com.veilframe.app.debug` over `libopencv_java5.so`): **`5/8`** — **exact zero-regression parity** (`clean_256` `9.47 ms`, `blur_gauss7` `11.28 ms`, `rot_37deg` `15.23 ms`, `dense_512` `20.60 ms`, `oversized_2400` `19.21 ms`).
  - Overview-first + native-res + tile recovery verified: `QrGalleryRegionDeviceTest` **2/2 PASS**, `WeChatQrRoundTripTest` **5/5 PASS**.

### P1 — Full In-Tree OpenCV 5.1.0 SDK Migration (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- **Monolithic `libopencv_java5.so` built for BOTH ABIs** (`NDK 27.2.12479018`, `android-33`, `c++_static`, `WITH_ONNXRUNTIME=OFF`, `WITH_OPENCL=OFF`, `WITH_OPENEXR/JASPER/OPENJPEG/ITT=OFF`, `-ffunction-sections -fdata-sections`, `-Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL`, applying `tools/ocria_pipeline/patches/opencv51_qdq_and_arm64_int8.patch`):
  - **`arm64-v8a/libopencv_java5.so`**: **`28,980,056 B` (`27.64 MiB`)**, SHA-256 `8cf4078d722ed05916ea3d84c664408ab5e07b811420c786fec3585aa30a9408`, **all 4 ELF LOAD segments `p_align=0x4000`**, `DT_NEEDED` = NDK system libs only (zero ORT, zero `libc++_shared`), **`2,776` dynamic exports** (down from `10,070` in `4.14.0`, `2,726` `Java_org_opencv` JNI functions), **`+3.46 MB`** vs `libopencv_java4.so` (`25,520,392 B`), saving **`1.33 MB`** vs split OpenCV 5.1 (`30.32 MB`) and **`32.97 MB`** vs adding full `onnxruntime-android 1.32.0` (`+36.43 MB`).
  - **`x86_64/libopencv_java5.so`**: **`71,787,464 B`**, SHA-256 `7a4ad1c57ab47181d4aaa89f26a5aa6367568a2f1841b39513550fcb69a742a1`, all 4 ELF LOAD segments `0x4000`.
  - Updated `android/opencv-sdk/src/main/java/`, `android/opencv-sdk/build.gradle.kts`, `android/scripts/build_opencv_contrib_sdk.sh` (auto-applies UTF-8 patch, `ndk_api_level=33`), `.github/workflows/build-opencv-sdk.yml`, `.github/workflows/ci.yml`.
- **Relocated APIs & OpenCV 5.1.0 behavioral breaking changes discovered and fixed:**
  - Relocated to `org.opencv.geometry.Geometry` / `org.opencv.features.Features`: `contourArea`, `arcLength`, `approxPolyDP`, `isContourConvex`, `getRotationMatrix2D`, `estimateAffinePartial2D`, `getPerspectiveTransform`, `DIST_L2`, and `goodFeaturesToTrack` across `DocumentDetection.kt`, `PerspectiveCorrector.kt`, `QuadDetector.kt`, `VideoStabilizerEngine.kt`, `QrStressMatrix.kt`, `Geometry.kt`, `Perspective.kt`, `MaskOps.kt`, `OpenCvSdkBuildConfigurationTest.kt`.
  - `WeChatQrEngine.kt` + `WeChatQrEngineContractTest.kt` migrated to 2-arg ONNX constructor + pinned SHA-256s; Apache-2.0 `LICENSE` bundled in `assets/cv/wechat_qr/`.
  - **1D `calcHist` break (caught on `CPH2767`):** OpenCV 5.1.0 returns `(256,)` instead of `(256, 1)`, causing `hist.get(bin, 0)` NPEs. Fixed all 3 sites (`ImageQualityAnalyzer.kt` ×2, `DocumentPostProcessor.kt` ×1) with `FloatArray(256)` + `hist.get(IntArray(hist.dims()), bins)` and `ArrayList(listOf(...))`; also wrapped `Imgproc.fillPoly` in `DocumentDetection.kt`.
  - **Channel auto-broadcast break (caught on `CPH2767`):** OpenCV 5.1.0 `Core.absdiff(CV_8UC1, CV_8UC3)` auto-broadcasts instead of throwing. Added explicit `require(frameA.type() == frameB.type())` in `FrameSynthesizer.kt`.
  - **Kotlin `SingletonList` CheckJNI abort (caught on `CPH2767`):** `Java_org_opencv_dnn_Net_forward_14` calls `ArrayList.size()` on `List<String>`; fixed by passing `ArrayList(outputNames)` in `OcrNativeOcriaEngine.kt`.
- **Physical-device verification (`CPH2767`, API 37, `arm64-v8a`):** **`45/45` PASS, `0` FAIL** (`CvAuditRegressionTest` 7/7, `MotionFlowReuseDeviceTest` 3/3, `MotionLabRawFramePipeDeviceTest` 13/13, `PrnuOnDeviceSanitizationTest` 3/3, `ImageRegionExportAcceptanceTest` 1/1, `CvNativeSubsystemTest` 7/7, `WeChatQrRoundTripTest` 5/5, `WeChatQrStressParityTest` 1/1, `QrGalleryRegionDeviceTest` 2/2, `OcrNativeOcriaDeviceTest` 1/1, `NcnnMattingContractTest` 2/2).
- **JVM unit tests (`UNIT TEST VERIFIED`):** `com.veilframe.app.cv.*` + `com.veilframe.app.ocr.*` (`52` suites): **`392` total, `0` failures, `0` errors, `1` skipped**. Python `pytest -q tools/ocria_pipeline/tests/`: **`13` passed**. Full `:app:testDebugUnitTest` hit `java.lang.OutOfMemoryError` because 19 existing `java.exe` host processes held ~10 GB commit (`NOT VERIFIED` full-suite rerun in this session).
- **Debug APK native footprint:** `lib/arm64-v8a/` = `111,925,016 B` (vs old `106,348,920 B`, **`+5.58 MB`** total incl. `+3.46 MB` `libopencv_java5.so` and `+1.59 MB` `--gc-sections` debug `libveilframe_ocria_axial.so`, which strips to `899,624 B`). Note: WSL `/bin/bash` is unavailable on this Windows host, so `check_cv_governance.sh` was NOT executed locally (`OcrNativeOcriaEngine.kt` explicitly calls `CvRuntime.requireAvailable()`).

### P2 & P3 — Patched OpenCV 5.1.0 QDQ Rounding + `NEON_DOTPROD` (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- **Patch:** `tools/ocria_pipeline/patches/opencv51_qdq_and_arm64_int8.patch` (re-exported cleanly as UTF-8, `10,833 B`):
  1. `conv2_int8_kernels.simd.hpp`: round `acc * mult` **before** adding integer `out_zp` (fixes float32 mantissa loss flipping half-to-even ties across ARM64 NEON, scalar, and 5 AVX2 paths).
  2. `graph_fusion_qdq.cpp:630`: compute `outputMultiplier` in `double` before narrowing to `float`.
  3. `modules/dnn/CMakeLists.txt:16`: enable **`NEON_DOTPROD`** (`SDOT` `vdotq_s32`) for `conv2_int8_kernels` on Android ARM64 (`5 files`).
- **Root-cause proof on previously failing items (`SOURCE VERIFIED` / `PHYSICAL ARM64 HARDWARE VERIFIED`):**
  - `det.onnx` across **118/118** `val_v2` pages: **`ORT r=86.2321 F1=78.5879` vs `CV5.1 r=86.2321 F1=78.5879`, `diff=0`**. Prior `-0.37 / -0.21` `det_f1` delta came from `eval_opencv51_engine.py` scoring post-recognition `ocr_lines`.
  - `router.onnx` matched to **`7e-8`**. `rec_world` uses **`43/43 Conv2Int8`**, zero `Eltwise2Int8`/`Pool2Int8`/`MatMulInt8` (remaining `13 Add` + `6 MatMul` are unfused float ops).
  - `test_final_v2_p0125` (`RMXYM9898Y`): **FIXED** on patched ARM64 `CPH2767`.
  - `val_v2_p0115` (`billing` → `biling`): proved caused by unpatched `rec_*` QDQ flipping the `rescue` confidence tiebreaker (`ORT: latin 0.99331 > world 0.99013` vs `unpatched CV5.1: latin 0.99093 < world 0.99254`). Both ORT and patched ARM64 `rec_latin` decode `billing.901@kestrel-65.org` cleanly (`191/192` frame ID match).
  - Weight-expansion check: `rec_latin` (`4.91 MB`) load PSS `+9.1 MiB`, `rec_world` (`11.03 MB`) load PSS `+15.1 MiB` (keeps `weights` + `weightsVNNI` 2× INT8 copy, NOT persistent FP32; cold forward peaks come from float activation/scratch arenas).

### P4 — Multi-Hypothesis Privacy Reliability (`UNIT TEST VERIFIED`)

- Added `HypothesisEntry`, `collect_pii_across_hypotheses`, and `processing_succeeded` in `tools/ocria_pipeline/golden_ref/profiles.py`, mirrored by `OcrTextHypothesis`, `OcrDetectedPiiToken`, `OcrMultiHypothesisPiiAnalyzer`, and `processingSucceeded` in `android/app/src/main/java/com/veilframe/app/ocr/OcrProcessingProfile.kt`.
- Verified: `pytest -q tools/ocria_pipeline/tests/` (**`13 passed`**), `OcrEnginePolicyTest` (**PASS**).

### P5 — Android Native Integration & 20-Page Sustained Thread Benchmark (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- Added standalone pure C++17 `android/app/src/main/cpp/tnet_axial_jni.cpp` (`libveilframe_ocria_axial.so`, zero OpenCV/NCNN dep, `--gc-sections`, `16 KB` aligned; `libveilframe_ncnn.so` untouched) and `android/app/src/main/java/com/veilframe/app/ocr/OcrNativeOcriaEngine.kt` (`Dnn.ENGINE_OPENCV` + `OcrAxialHeadNative`, lazy loading, eviction, cancellation, `v1.5.2` exact manifest byte counts `28,921,892` core + `16,797` aux = `28,938,689 B`).
- **20-page sustained 6-model pipeline on `CPH2767`** (`bench_ocria_sustained.cpp`, `scratch/ocria_eval/cph2767_patched/sustained_20page_threads.jsonl`):

| Threads | Load (ms) | Cold p0 (ms) | Warm med (ms/page) | p95 (ms) | Last p19 (ms) | Throttle | Throughput | Peak PSS (MiB) | Max Temp (°C) |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 243.78 | 1175.44 | 1037.28 | 1062.84 | 1040.27 | 1.01× | 0.96 p/s | 519.4 | 58.1 |
| 2 | 243.21 | 715.88 | 557.51 | 578.56 | 559.44 | 1.02× | 1.77 p/s | 519.6 | 68.2 |
| 4 | 235.00 | 469.74 | 380.93 | 389.68 | 385.83 | 1.03× | 2.59 p/s | 520.1 | 75.2 |
| **6** | 300.23 | 420.04 | **303.25** | **306.94** | **304.01** | **1.02×** | **3.24 p/s** | 520.2 | 80.6 |
| 8 | 279.84 | 404.49 | 310.91 | 333.90 | 319.42 | 1.07× | 3.16 p/s | 520.4 | 80.2 |

- **Thermal-adaptive thread policy applied in `OcrMemoryBudget.kt`:** `6` nominal (`>=8` cores), `4` moderate thermal, `2` severe thermal / low RAM. Load-only PSS for all 6 models = `60.2 MiB` (`2.08×` disk size); holding all 6 nets warm peaks at `520 MiB` (lazy load/eviction remains mandatory). Note: `charge_counter` returned `-1` (SELinux-blocked for unprivileged `adb shell`).

### P6 — Fresh Strictly Disjoint `v3` Evaluation (`val_v3` & Untouched `test_final_v3`)

- Generated via `tools/ocria_pipeline/datasets/corpus_v3.py` (enforces zero overlap with `v2` vendors, items, prose, and phrases): `val_v3` (`95p / 140c / 2 pdfs`), `test_final_v3` (`136p / 168c / 4 pdfs`).
- **E2E ORT CPU vs OpenCV 5.1.0 `ENGINE_OPENCV` (`scratch/ocria_eval/p6_v3_opencv51_eval.json`; desktop PyPI wheel is unpatched):**
  - `val_v3`: **`newly_missed PII = 0`** (`356/359`), **`det_f1_d = +0.0256`** (`77.0338 → 77.0594`), **`pen_teds_d = +0.1302`** (`95.8053 → 95.9355`), **`pen_steds_d = 0.0`**, `tables [32,0,0]`, `clsAgree = 99.54%`, `0 crashes / 0 NaNs / 0 invalid tables`.
  - `test_final_v3`: **`newly_missed PII = 0`** (`512/519`), **`det_f1_d = -0.0177`** (`77.5426 → 77.5249`), **`pen_teds_d = +0.1157`** (`95.4550 → 95.5707`), **`pen_steds_d = 0.0`**, `tables [48,0,0]`, `clsAgree = 100.0%`, `0 crashes / 0 NaNs / 0 invalid tables`.
- **All 16 exported unpatched-desktop divergent crops verified on patched ARM64 `CPH2767` (`scratch/ocria_eval/p6_v3_patched_arm64_diffs.json`):**
  - **5/5 `test_final_v3` Indic diffs (`gu c0055/c0059`, `hi c0063`, `or c0101/c0105`) recovered to exact ORT text (`eq_ort=True`)!** On `val_v3_c0057 (hi)`, patched ARM64 outperformed ORT (`CER 0.00%` vs `3.23%`).
  - **STILL FAILING strict `<= +0.1 pp` CER / `<= +0.2 pp` WER gate (reason ML Kit MUST stay active):**
    - `val_v3_c0123 (te/world)`: `CER ort=2.44%` → `patched=4.88%`.
    - Cyrillic `ru` (`rec_latin` borderline tokens): `test_final_v3_c0123` `24.39 → 34.15%`, `test_final_v3_c0128` `16.67 → 25.00%`, `val_v3_c0107` `12.20 → 19.51%`, `test_final_v3_c0121` `2.00 → 4.00%`, `test_final_v3_c0124` `2.78 → 5.56%`.
    - Residual likely stems from unfused `MatMul`/`QuantizeLinear`/NEON FMA differences on borderline low-logit tokens.

### P7 — Gate Verdict, Fallback Options & Remaining Blockers

- **ML Kit removal status: `BLOCKED / DO NOT REMOVE`.** Three open gates remain:
  1. Strict per-language `<= +0.1 pp` CER / `<= +0.2 pp` WER gate not cleared on `ru` (`rec_latin`) and `val_v3_c0123 (te)`. Next step if pursuing full parity: isolate first divergent op in `test_final_v3_c0123 (ru)` on patched ARM64 **or** benchmark a **reduced custom-op ORT Mobile** recognizer-only build (never full `36.43 MB` `onnxruntime-android` AAR).
  2. Real-world photographed multilingual document corpus and sustained `dumpsys batterystats` energy delta (`charge_counter` blocked by SELinux).
  3. **External legal blocker unchanged:** `OCRia-nano v1.5.2` `LICENSE` (Attachment A §2(c) Competing Service clause + GPL-3.0). Keep all restricted weights and datasets strictly inside gitignored `scratch/`.

---

## Production Readiness Execution Pass (P0–P8, Frozen `28,938,689 B` `v1.5.2` Bundle)

### P0 — Root-Cause Resolution: `Conv2Int8` Tail Rounding & `ORT_ENABLE_ALL` `QLinearSoftmax` (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- **5 additional unpatched `cvRound(val)` tail sites found and fixed** in `scratch/opencv51_src/opencv/modules/dnn/src/int8layers/conv2_int8_kernels.simd.hpp` (lines `949` RVV, `1375` Depthwise tail, `1755` VNNI k×k tail, `1972` VNNI 1×1 tail, `2861` `convInt8BlockImpl` scalar tail) — all now compute `cvRound(val) + out_zp` matching `CONV_NEON_STORE` (line `68`) and `convInt8BlockNEON` scalar tail (line `543`).
  - Re-exported clean UTF-8 patch: `tools/ocria_pipeline/patches/opencv51_qdq_and_arm64_int8.patch` (**`14,691 B`**).
  - Rebuilt, stripped, and verified 16 KB (`0x4000`) alignment for both ABIs (`android/opencv-sdk/src/main/.opencv-sdk-complete` updated):
    - `arm64-v8a/libopencv_java5.so`: **`28,980,104 B`**, SHA-256 `a86da6ccbfad3e4552a6b606b9423e1124d08308eaba2d0eeb26ec2aa0886578` (4 `LOAD` segments `0x4000`).
    - `x86_64/libopencv_java5.so`: **`71,790,472 B`**, SHA-256 `2226a4a4f842b8c30b07f886a090381378f51693a2670e884b7c45f5a52dab67` (4 `LOAD` segments `0x4000`).
    - Split ARM64 `libopencv_dnn.so` (stripped): **`10,675,744 B`**.
- **ARM64 cross-ISA determinism verified (`NEON_DOTPROD` vs `OPENCV_CPU_DISABLE=NEON_DOTPROD`):**
  - Before patching the 5 tail sites: `TE val_v3_c0123` (`W=512`) and `RU test_final_v3_c0123` (`W=896`) diverged between `NEON_DOTPROD` and `BASELINE`.
  - After patching all 5 tail sites (`task-10133`): **bit-identical `ids` AND `conf`** on `CPH2767`:
    - `TE (W=512, t=4)`: `NEON_DOTPROD = 31.55 ms` vs `BASELINE = 111.96 ms` (**`3.55×` faster**), `conf0=0.99965 conf_end=0.999559`, **0/128 diffs**.
    - `RU (W=896, t=4)`: `NEON_DOTPROD = 40.18 ms` vs `BASELINE = 100.92 ms` (**`2.51×` faster**), `conf0=0.999967 conf_end=1`, **0/224 diffs**.
- **Exact first divergent op vs ORT CPU proven by on-device ARM64 bisection (`bisect_p0_arm64.py`, `verify_p0_ort_fusion.py`):**
  - `TE val_v3_c0123` (`rec_world.onnx`, `node[317] /m/mix/mix.6/Softmax_output_0_QuantizeLinear`, `scale=0.003921568859`):
    - `cv_sm vs ort_opt_sm max_abs = 2.98e-08` (exact Softmax parity!).
    - `cv_ql vs np.rint(cv_sm / sc) = 0` and **`cv_ql vs np.rint(ort_opt_sm / sc) = 0`** (OpenCV 5.1 **strictly obeys** the ONNX `QuantizeLinear` spec!).
    - **`ort_opt_ql vs np.rint(ort_opt_sm / sc) = 468`** (`ORT_ENABLE_ALL` fused QLinearSoftmax **self-mismatch** vs its own Softmax output, e.g. `y/sc=7.50216 → ort_opt=7, cv=8, rint=8`); `ort_no_ql vs rint(no_sm/sc) = 0` (but `ort_noopt_sm` differs from `ort_opt_sm` by `max=0.0686`!).
  - `RU test_final_v3_c0123` (`rec_latin.onnx`, `node[275] /m/mix/mix.4/Softmax_output_0_QuantizeLinear`):
    - `cv_sm vs ort_opt_sm max_abs = 2.98e-08`; **`cv_ql vs np.rint(cv_sm / sc) = 0`**; **`ort_opt_ql vs np.rint(ort_opt_sm / sc) = 994`** (e.g. `y/sc=2.50977 → ort_opt=2, cv=3, rint=3`).
  - Across all 16 `v3` diff crops: `CPH2767 NEON_DOTPROD` matched `ORT_ENABLE_ALL` **`6/16`**, matched `ORT_DISABLE_ALL` **`8/16`**, while **`ORT_ENABLE_ALL` only matched `ORT_DISABLE_ALL` `7/16`!**
  - **Honest verdict:** Remaining `rec_*` deltas vs `ORT_ENABLE_ALL` are **NOT** an OpenCV `Conv2Int8` rounding bug (nor a `NEON_DOTPROD` bug); they arise from `ORT_ENABLE_ALL`'s fused `QLinearSoftmax` / graph-optimization differences relative to spec-exact `rint(Softmax / scale)` (`ORT_DISABLE_ALL` itself disagrees with `ORT_ENABLE_ALL` on `9/16` borderline crops). No model weights or dictionaries were modified, and no extra runtime was added.

### P1 — Fresh Strictly Disjoint `v4` Corpus & Full Physical ARM64 Evaluation (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- Generated `scratch/ocria_datasets_v4/` via `tools/ocria_pipeline/datasets/corpus_v4.py` (enforces zero overlap with `v2` & `v3` vendors, items, prose, and phrases; does NOT reuse `test_final_v3`):
  - `val_v4`: `74` pages (`en` bordered/borderless/merged/dense-academic/multiline/prose + `fr/de/es/ru/el` + all 10 Indic + `th` + mixed Indic+EN w/ PII + `ar`/`zh` unsupported), `102` crops, `3` PDFs.
  - `test_final_v4`: `114` pages, `136` crops, `3` PDFs.
  - **Honest limitation:** `real_photographed_docs_included = false` — no real photographed document images exist in this workspace; camera-style degradations (`lowlight_shadow`, `lowres_jpeg`, `skew_blur`, `perspective_photo`) are synthetic.
- **Full `v4` tensor batch executed on patched ARM64 `CPH2767` (`tools/ocria_pipeline/eval_v4_p1.py`, `eval_tensor_batch_arm64.cpp`, `scratch/ocria_eval/p1_v4_eval_report.json`):**
  - `det.onnx`: **`max_abs = 5.36e-06`** across stratified `v4` pages.
  - `router.onnx` (`B=8, 32×512`): **`max_abs = 1.22e-06`**.
  - `tablenet_E` (`N=32`, 6-input): `node 6.44e-06`, `pair 7.39e-06`, `cls 5.99e-06`, `order 5.25e-06`, `x 4.77e-06` (mean `6.27e-07..2.18e-06`).
  - `axial_TNMX_E` (`6×4×263`): **`max_abs = 6.20e-06`**.
  - Recognizer crops: **`217/238`** exact text match vs `ORT_ENABLE_ALL` (`0.00%` CER and `8/8` / `6/6` exact on `en`, `fr`, `de`, `es`, `el`, `hi`, `ml`, `pa`, `ta`, `th` in `test_final_v4`).
  - **Languages still exceeding `<= +0.1 pp` CER vs `ORT_ENABLE_ALL` (small `n=6..8` slices) cross-checked against `ORT_DISABLE_ALL`:**

| Split::Lang (`n`) | `ORT_OPT` CER | `ORT_NOOPT` CER | `ARM64` CER | `Δ(ARM − OPT)` | `Δ(ARM − NOOPT)` | `OPT==NOOPT` |
|---|---:|---:|---:|---:|---:|---:|
| `test_final_v4::as` (8) | 11.07% | 10.64% | **10.64%** | **−0.431 pp** | −0.001 pp | 7/8 |
| `test_final_v4::bn` (8) | 1.58% | 1.27% | **2.55%** | **+0.970 pp** | +1.284 pp | 7/8 |
| `test_final_v4::gu` (8) | 0.64% | 1.28% | **0.31%** | **−0.329 pp** | −0.973 pp | 6/8 |
| `test_final_v4::or` (8) | 5.14% | 5.11% | **4.50%** | **−0.641 pp** | −0.614 pp | 5/8 |
| `test_final_v4::ru` (8) | 22.62% | 23.36% | **23.43%** | **+0.806 pp** | +0.075 pp | 5/8 |
| `test_final_v4::te` (8) | 1.19% | 1.82% | **1.50%** | **+0.313 pp** | −0.315 pp | 6/8 |
| `val_v4::bn` (6) | 2.13% | 2.98% | **2.98%** | **+0.855 pp** | −0.002 pp | 4/6 |
| `val_v4::kn` (6) | 0.88% | 1.26% | **1.39%** | **+0.505 pp** | +0.127 pp | 5/6 |
| `val_v4::or` (6) | 6.63% | 6.23% | **7.03%** | **+0.397 pp** | +0.797 pp | 4/6 |
| `val_v4::ru` (6) | 13.04% | 13.33% | **13.33%** | **+0.292 pp** | +0.000 pp | 5/6 |
| `val_v4::te` (6) | 2.02% | 2.02% | **2.42%** | **+0.397 pp** | +0.396 pp | 6/6 |

  - Notice `as`, `kn`, `gu`, `or` (test) either matched `ORT_NOOPT` within `0.002 pp` or beat both ORT modes; however **`test_final_v4::bn` (`+0.970 pp` / `+1.284 pp`) and `val_v4::te` (`+0.397 pp`)** mean strict `<= +0.1 pp` vs ORT is **NOT formally cleared** on this corpus.

### P2 — Privacy Reliability, Coordinates/Provenance & Status Audit (`CODE VERIFIED` / `UNIT TEST VERIFIED`)

- Extended `OcrTextHypothesis` / `OcrDetectedPiiToken` (`OcrProcessingProfile.kt`) and `HypothesisEntry` / `collect_pii_across_hypotheses` (`golden_ref/profiles.py`) to retain **`pageNumber`, `routeGroup`, `reason`, `bboxPx`, `bboxPt`, `quadPx`, and merged `hypothesisSources`**.
- Added **`residualPiiGuaranteedAbsent: Boolean = false`** (plus explicit non-guarantee `coverageNote` / `coverageWarnings`) across `OcrCoverageAssessment`, `PiiScanSummary` (`PiiMultiModalDetector.kt`), `ImagePiiRegionScanner.kt`, and `OcrResult` (`PdfOcrProcessor.kt`). Even `OcrCoverageStatus.VERIFIED` never claims zero remaining sensitive information.
- Fixed unsupported-script detection in `profiles.py` to also trigger on **router CJK/RTL share `>= 0.30`** so Arabic/CJK pages mis-decoded as Latin junk still emit `UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE` (**`2/2` warned** on `val_v4` vs `1/2` previously).
- Verified: `OcrEnginePolicyTest` PASS (in full `:app:testDebugUnitTest`), `pytest -q tools/ocria_pipeline/tests/` (**`13 passed`**).

### P3 — Memory Optimization: Peak PSS `517.53 → 221.25 MiB` (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- Stage-by-stage `smaps_rollup` PSS profiling (`bench_ocria_sustained --mode profile`, `det=1280×960`, `tablenet_E N=48`, `axial 6×4`) proved **all-resident accumulation of OpenCV activation arenas** was the culprit (`load` = `83.47 MiB` → `det` `274.93` → `router` `285.10` → `rec_latin` `330.71` → `rec_world` `402.09` → `tablenet_E` **`517.42`** → `axial` **`517.53 MiB`** / `VmHWM=520.21 MiB`).
- **Sequential stage release + Bionic `mallopt(M_PURGE, 0)`** (`OcrAxialHeadNative.nativePurgeAllocator()`, `OcrNativeOcriaSessionManager.releaseStageAndPurge()` / `onTrimMemory()`, `OcrMemoryBudget.widthBucketPx()` / `maxConcurrentPages() = 1`):

| Policy (`t=4`) | `rec_batch` | `det` Input | Peak `Pss` (MiB) | `VmHWM` (MiB) | Final `Pss` (MiB) | Single-Pass Time (ms) | `< 350 MiB` Target |
|---|---:|---|---:|---:|---:|---:|---|
| Simultaneous (all-resident) | 8 | `1280×960` | 517.53 | 520.21 | 35.21 | 1493.97 | FAIL |
| **Sequential + `M_PURGE`** | 8 | `1280×960` | **222.19** | **224.51** | **31.32** | 1158.64 | **PASS (−57.1%)** |
| **Sequential + `M_PURGE`** | **4** | **`1280×960`** | **221.25** | **223.49** | **30.83** | **1026.69** | **PASS (−57.2%)** |
| **Sequential + `M_PURGE`** | 4 | `960×736` | **171.46** | **174.20** | **24.55** | **986.12** | **PASS (−66.9%)** |
| **Sequential + `M_PURGE`** | 2 | `1280×960` | **221.03** | **223.25** | **30.09** | **959.27** | **PASS (−57.3%)** |

- Peak PSS dropped **`517.53 → 221.25 MiB` (`−296.28 MiB`, `−57.2%`)** at full `1280×960` with `B=4` (`−128.75 MiB` below the `350 MiB` target). Steady-state sequential per-page reload tradeoff is measured below in P4 (`~3.1×` slower than keeping all 6 models resident).

### P4 — Sustained 100-Page Sweep & 10-Minute (1,126-Page) Soak + Thermal Hysteresis (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- **100-page sweep (`scratch/ocria_eval/cph2767_patched/p4_100p.jsonl`, `rec_batch=4`, `det=1280×960`, `with_layout=true`):**
  *(Note: `p4_100p.jsonl` `max_zone` logged static hardware trip-point `cpu-hw-trip-0 = 95.00 °C`; fixed in `bench_ocria_sustained.cpp` before the 10-min soak below so trip zones are skipped.)*

| Mode (`100` pages) | Warm Med (ms) | p95 (ms) | `head10→tail10` (Throttle) | Throughput | End `Pss` / `VmHWM` (MiB) | `all_finite` |
|---|---:|---:|---:|---:|---:|---|
| `t=2` resident | 520.98 | 537.08 | `520.80→410.98` (0.79×) | 1.96 p/s | 474.22 / 478.26 | true |
| `t=4` resident | 336.99 | 519.89 | `334.35→374.09` (1.12×) | 2.81 p/s | 474.26 / 478.47 | true |
| `t=6` resident | 294.76 | 342.45 | `336.26→246.99` (0.73×) | 3.35 p/s | 474.56 / 478.32 | true |
| `t=8` resident | 291.37 | 318.05 | `280.36→294.59` (1.05×) | 3.42 p/s | 474.74 / 478.64 | true |
| **`t=4` sequential** | 1054.96 | 1131.68 | `1050.69→1000.44` (0.95×) | 0.96 p/s | **31.42 / 226.69** | true |
| **`t=6` sequential** | 968.41 | 1008.71 | `949.37→985.20` (1.04×) | 1.04 p/s | **31.55 / 226.97** | true |

  - `dumpsys battery` across all 600 pages (`p4_batt_before/after.txt`): `level 64% → 62%` (`−2%`), `charge_counter 4,254,000 → 4,139,000 µAh` (**`−115 mAh`**, USB 5.1 V / 500 mA max plugged in), `battery temp 33.7 → 36.6 °C`, `PhoneTemp 34.0 → 39.0 °C`.
- **10-minute sustained soak (`p4_10m_t4.jsonl`, `t=4` resident, `599.02 s`, `1,126` pages, `all_finite=true`):**
  - `warm_med_ms = 520.35`, `warm_mean_ms = 531.89`, `warm_p95_ms = 692.76`, `head10 = 518.97 → tail10 = 602.27` (**`throttle_ratio = 1.16×`**), **`1.88 p/s`**.
  - Thermal sensors (trip zones excluded): `temp_start_c = 48.15 °C` (started warm after 100p sweep), peak **`74.40 °C`** (`cpu-1-1-1`), end `69.00 °C`; `skin_c`: `38.56 → 44.80 °C` peak (`43.81 °C` end). CPU freqs stepped dynamically down to `1.04–1.15 GHz` little / `806 MHz` prime.
  - `pss_end_mib = 467.98 MiB`, `vm_hwm_mib = 477.27 MiB` (**zero memory leak over 1,126 pages**).
  - `dumpsys battery` (`p4_10m_batt_before/after.txt`): `level 62% → 59%` (`−3%`), `charge_counter 4,099,000 → 3,895,000 µAh` (**`−204 mAh`**, `181.2 µAh/page` net drain while plugged into 500 mA USB), `battery temp 36.4 → 40.7 °C`, `PhoneTemp 37.0 → 43.0 °C`.
- **Android Thermal API Integration (`CODE VERIFIED` / `UNIT TEST VERIFIED`):** Added `OcrThermalThreadScheduler` (10 s step-up hysteresis, immediate step-down) and `PowerManager.OnThermalStatusChangedListener` in `OcrMemoryBudget.kt` + `OcrNativeOcriaEngine.kt`: **`4` threads balanced default**, **`6` threads opt-in burst** (`THERMAL_STATUS_NONE/LIGHT` & `>=1024 MiB` RAM), **`2` threads severe/low-RAM**.

### P5 — Independent Ablations on `val_v4` (`DESKTOP VERIFIED`, ORT CPU)

| Config (`val_v4` subset incl. Indic, mixed, degraded EN, `ar`, `zh`) | Mean CER | Mean WER | `PII` Raw / Multi-Hyp | Unsupported Warned | Elapsed (s) |
|---|---:|---:|---:|---:|---:|
| `FAST_base` | 16.82% | 36.13% | 131/192 / 131/192 | **2/2** | 32.9 |
| `FAST_plus_multires` | 16.82% | 36.13% | 131/192 / 131/192 | **2/2** | 38.8 |
| **`FAST_plus_conf_route`** | **14.99%** | **35.42%** | 131/192 / 131/192 | **2/2** | 38.4 |
| `FAST_plus_alt_retry` | 16.19% | 36.00% | 131/192 / 131/192 | **2/2** | 34.1 |
| `ACCURATE` | 15.00% | 35.47% | 131/192 / 131/192 | **2/2** | 36.3 |
| `PRIVACY` | 15.00% | 35.47% | 131/192 / 131/192 | **2/2** | 39.2 |

- `FAST_plus_conf_route` delivered the entire **`−1.83 pp` CER / `−0.71 pp` WER** improvement on `val_v4`. Note `PII` remained `131/192` (`68.2%`) across all profiles because missed tokens are degraded/small-font lines missed by the **detector**, confirming detector recall on degraded/mixed pages remains the primary absolute accuracy bottleneck (without modifying weights).

### P6 — Unified Coordinator & ML Kit Consumer Wiring (`CODE VERIFIED` / `UNIT TEST VERIFIED`)

- All 4 ML Kit OCR consumer files wired through single authoritative **`OcrBackendCoordinator`** (`android/app/src/main/java/com/veilframe/app/ocr/OcrBackendCoordinator.kt`, ref-counted shared `OcrNativeOcriaSessionManager`, zero duplicate sessions):
  1. `pdf/operations/OcrEngine.kt` (explicit `OcrBackendResolution`, fail-closed on missing bundle / unsupported script / unready OCRia).
  2. `pdf/operations/PdfOcrProcessor.kt` (explicit `residualPiiGuaranteedAbsent = false` & `coverageWarnings`).
  3. `pdf/PdfExtractTextController.kt` (calls `OcrBackendCoordinator.preferNativePdfText(text)` and checks `ocrEngine.initialize()`).
  4. `privacy/PiiMultiModalDetector.kt` + `media/ImagePiiRegionScanner.kt` (exposes `ocrBackend` + `residualPiiGuaranteedAbsent = false` + honest non-guarantee `coverageNote`).
- **`MIGRATION_GATES_PASSED = false`** keeps **Google ML Kit active as the default backend** (`LEGAL_DISTRIBUTION_CLEARED` was subsequently set to `true` per owner confirmation; it was `false` when this P6 pass ran). `DocumentScannerController.kt` and Office converters were checked and contain no ML Kit OCR consumer paths.

### P7 — Full Verification, APK Size Audit, QR Failure Analysis & Commit Hygiene

- **CV Governance Ratchet** (`"C:\Program Files\Git\bin\bash.exe" android/scripts/check_cv_governance.sh`): **`PASS`**.
- **Python tests** (`scratch\ocria_venv\Scripts\pytest.exe -q tools/ocria_pipeline/tests/`): **`13 passed`**.
- **Physical `CPH2767` instrumentation tests (rebuilt APK w/ updated `libopencv_java5.so` + `libveilframe_ocria_axial.so`):** **`45/45` PASS, `0` FAIL** (`OcrNativeOcriaDeviceTest` 1/1, `WeChatQrStressParityTest` 1/1, `WeChatQrRoundTripTest` 5/5, `QrGalleryRegionDeviceTest` 2/2, `CvAuditRegressionTest` 7/7, `CvNativeSubsystemTest` 7/7, `PrnuOnDeviceSanitizationTest` 3/3, `MotionFlowReuseDeviceTest` 3/3, `MotionLabRawFramePipeDeviceTest` 13/13, `ImageRegionExportAcceptanceTest` 1/1, `NcnnMattingContractTest` 2/2).
- **Full JVM test suite (`:app:testDebugUnitTest`):** Fixed local OOM by enabling `maxHeapSize = "1g"`, `forkEvery = 10`, `maxParallelForks = 1` unconditionally in `android/app/build.gradle.kts` (previously gated on `CI=true`). Result: **`2,270` total, `2,268` passed, `1` skipped, `1` failed** — the sole failure is **`DocumentSessionPersistenceTest.duplicateSharesImmutableOriginalButNotEditMetadataOrRenderPaths`**, caused by Windows NTFS `AtomicFile.finishWrite()` failing `File.renameTo()` over an existing `manifest.json` (`E/AtomicFile: Failed to rename ... manifest.json.new to ... manifest.json`), **NOT** an OpenCV/OCRia regression.
- **Release APK build (`:app:assembleRelease`):** **Failed closed as designed** (`Release keystore credentials missing!`). Not bypassed.
- **Debug APK size analysis (`app-debug.apk = 260,010,174 B`, `lib/arm64-v8a/ = 111,400,704 B`):** `libopencv_java5.so = 28,980,104 B`, `libavcodec.so = 22,054,608 B`, `libveilframe_ncnn.so = 15,834,240 B`, `libmlkit_google_ocr_pipeline.so = 11,064,544 B`, `libveilframe_ocria_axial.so = 1,592,072 B` (unstripped debug; strips to `899,624 B`). Zero OCRia weights bundled.
- **3 failed QR stress fixtures diagnosed separately from OpenCV 5.1 parity (`4.14 Caffe 5/8 == 5.1 ONNX 5/8`):**
  - `tiny_48_in_640.png` (`640×640`): dark QR box is `25×25 px` (**`0.76–0.86 px/module`**, strictly sub-Nyquist aliasing — unrecoverable by any decoder).
  - `damaged_15pct.png` (`320×320`): dark QR box `163×163 px`, biggest contiguous white component `13,037 px` (`49.1%` of box — exceeds Level M error correction; unrecoverable in raw `QRCodeDetector` and both WeChat engines).
  - `small_80.png` (`80×80`): dark QR box `41×41 px` (`1.24–1.41 px/module`, binary `[0, 255]`). **`cv2.QRCodeDetector` decodes raw (`True`), while BOTH `WeChatQRCode 4.14.0 Caffe` AND `5.1.0 ONNX` fail bare** (pre-existing WeChat detector limitation, not a 5.1 regression).
- **Repo hygiene:** `220` modified/untracked files (`181` `android/opencv-sdk/src`, `32` `android/app/src`, `tools/ocria_pipeline/`, `docs/OCRIA_NANO_OPTIMIZATION_LEDGER.md`, `android/scripts/build_opencv_contrib_sdk.sh`, `android/opencv-sdk/build.gradle.kts`, `android/app/build.gradle.kts`, `.github/workflows/{ci,build-opencv-sdk}.yml`). Only Apache-2.0 WeChat QR ONNX assets appear under `assets/`; zero restricted OCRia weights or datasets appear in `git status`. Recommended 3-commit split (not committed/pushed yet pending user authorization):
  1. `build(cv): migrate in-tree OpenCV SDK to 5.1.0 and WeChatQR ONNX`
  2. `feat(ocr): add OCRia native runtime, memory/thermal scheduling, and ML Kit coordinator`
  3. `docs(ocr): add P0-P8 evaluation harnesses and optimization ledger`

### P8 — Separate Engineering Readiness vs Legal Release Readiness

| Track | Status | Blocking Items |
|---|---|---|
| **OpenCV 5.1.0 SDK Migration** | **READY (`PHYSICAL ARM64 HARDWARE VERIFIED`, `REMOTE CI` pending)** | Prior hardware run `45/45` PASS, `16 KB` aligned, `CV governance: PASS`; new `QrRecoveryEngine` fallback + `DocumentSessionDevicePersistenceTest` verified on JVM/compile and awaiting remote CI + physical reconnect |
| **OCRia Engineering Readiness** | **PARTIAL (ML Kit stays active)** | (1) `v4` timestep-sliced ARM64 re-run (`eval_v4_p1.py` updated; desktop `cv2 5.1.0` resolved `bn`/`te` to `0.000 pp`, remaining `or`/`pa`/`ru`/`val_v4::as` diffs documented below), (2) Real photographed multilingual document corpus (`NOT VERIFIED` — none present in workspace), (3) Release APK signing/size verification requires keystore credentials |
| **Legal / Distribution Readiness** | **BLOCKED** | Upstream `OCRia-nano v1.5.2` `LICENSE` (**Attachment A §2(c) Competing Service clause + GPL-3.0 incompatibility**). Do NOT distribute weights directly or via optional downloads until resolved |

---

## Final Closure Pass — Numerical Policy, Timestep Slicing, Routing, QR Fallback, Persistence & Scheduling

### 1. Numerical Correctness Policy (`DESKTOP VERIFIED` / `UNIT TEST VERIFIED`)

- **Independent ONNX-spec fixture** (`tools/ocria_pipeline/verify_qlinear_softmax_spec.py`, report `scratch/ocria_eval/qlinear_softmax_spec_report.json`):
  - Minimal 2-node graph `Softmax(axis=-1) -> QuantizeLinear(u8, scale=1/255, zp=0)`, shape `[1, 4, 8]`, `OpenCV 5.1.0` vs `ORT 1.24.4`:
    - `ort_opt_vs_ort_noopt = 0/32`, `cv_vs_ort_opt = 0/32`, `cv_vs_ort_noopt = 0/32` (all three agree identically and differ `2/32` vs NumPy `spec_f64`/`spec_f32` from float32 `exp` near exact half-steps).
  - Real recognizer `Softmax -> QuantizeLinear` nodes:
    - `TE_val_v3_c0123` (`/m/mix/mix.6/Softmax_output_0_QuantizeLinear`): `sm_opt_vs_noopt_max_abs = 0.068622`, `ort_opt_ql_vs_spec_of_own_sm = 468`, **`ort_noopt_ql_vs_spec_of_own_sm = 0`**, `ort_opt_ql_vs_ort_noopt_ql = 7276`.
    - `RU_test_final_v3_c0123` (`/m/mix/mix.4/Softmax_output_0_QuantizeLinear`): `sm_opt_vs_noopt_max_abs = 0.036053`, `ort_opt_ql_vs_spec_of_own_sm = 994`, **`ort_noopt_ql_vs_spec_of_own_sm = 0`**, `ort_opt_ql_vs_ort_noopt_ql = 8283`.
- **Official LiteParse config (`SOURCE VERIFIED`)**: `crates/liteparse/src/ocr/ocria/pool.rs:217-233` inherits ORT's default optimization level (`ORT_ENABLE_ALL`), sets `with_arena_allocator(false)`, and documents numerical divergence under CoreML on macOS.
- **Policy enforced**: Numerical conformance is evaluated against the ONNX specification (`rint(x / scale) + zp`), NOT ORT's fused `QLinearSoftmax`. Zero artificial rounding hacks were introduced; scalar vs `NEON_DOTPROD` bit-exactness remains preserved from the pre-disconnect `CPH2767` run.

### 2. Root Cause of `v4` `bn`/`te` Regressions — Missing LiteParse Timestep Slicing (`SOURCE VERIFIED` / `DESKTOP VERIFIED`)

- **Root cause**: Official LiteParse (`crates/liteparse/src/ocr/ocria/rec.rs:124`) slices recognizer timesteps to `min(scaled_w // stride, t_all)`. `golden_ref/router_and_rec.py:385` already sliced correctly, whereas the standalone `tools/ocria_pipeline/eval_v4_p1.py` decoded ALL `t_all` timesteps, allowing right-edge `BUCKET_W=128` white padding to hallucinate trailing glyphs (`մ`, `ি`, `်`, `ի`, `ህ`).
- **Fix**: `tools/ocria_pipeline/eval_v4_p1.py` `_dec_ctc` updated to accept `scaled_w` + `stride` and persist both in `meta.json`. Unit-tested in `tools/ocria_pipeline/tests/test_qlinear_softmax_and_slicing.py`.
- **17-language `v4` rescore (`DESKTOP VERIFIED`, unpatched `cv2 5.1.0 ENGINE_OPENCV`, `stride=4`, `238` crops across `val_v4` + `test_final_v4`):**
  - **`eq_cv_opt = 226/238`, `eq_cv_no = 226/238`, `eq_opt_no = 226/238`** (OpenCV 5.1.0 agrees with `ORT_ENABLE_ALL` at the exact same rate `ORT_DISABLE_ALL` agrees with `ORT_ENABLE_ALL`).
  - `bn` and `te` are **fully resolved (`0.000 pp`, `28/28` exact across both splits)**: `val_v4::bn` `0.000%` (was `+1.294 pp` unsliced), `test_final_v4::bn` `0.329%` (was `+0.641 pp` desktop / `+0.970 pp` ARM64 unsliced), `val_v4::te` `1.230%`, `test_final_v4::te` `0.000%` (was `+0.313 pp` unsliced).
  - Remaining non-zero desktop unpatched `cv2 5.1.0` vs `ORT_ENABLE_ALL` deltas (reported verbatim, thresholds NOT weakened):
    - Improvements: `test_final_v4::as` `9.571%` vs `9.883%` (`−0.312 pp`, `7/8`), `test_final_v4::gu` `0.000%` vs `0.312%` (`−0.312 pp`, `7/8`), `val_v4::gu` `0.417%` vs `0.833%` (`−0.417 pp`, `5/6`).
    - Regressions vs `ORT_ENABLE_ALL`: `test_final_v4::or` `4.794%` vs `4.496%` (`+0.298 pp`, **`0.000 pp` vs `ORT_DISABLE_ALL`**), `test_final_v4::ru` `23.355%` vs `22.620%` (`+0.735 pp`, **`0.000 pp` vs `ORT_DISABLE_ALL`**), `test_final_v4::pa` `0.403%` vs `0.000%` (`+0.403 pp`, single `#`→`4` on `c0103`), `val_v4::as` `10.008%` vs `9.591%` (`+0.417 pp`, single `#99`→`#ও9` on `c0005`).
    - Exact (`0.000 pp` vs `ORT_ENABLE_ALL`): **`12/17` `test_final_v4`** (`bn, de, el, en, es, fr, hi, kn, ml, ta, te, th`; plus `2/17` improved and `3/17` regressed) and **`15/17` `val_v4`** (`bn, de, el, en, es, fr, hi, kn, ml, or, pa, ru, ta, te, th`; plus `1/17` improved `gu` and `1/17` regressed `as`).
  - **Physical ARM64 `CPH2767` (`3C161H0023500000`, `NEON_DOTPROD`, patched OpenCV 5.1.0 `ENGINE_OPENCV`, `22.48 s`, `scratch/ocria_eval/v4_arm64_cph2767_sliced.json`):**
    - **`sliced_eq = 229/238 (96.22%)`** (vs `unsliced_eq = 217/238`), **`router_max_abs = 1.221895e-06`**.
    - **`16/17` `test_final_v4` languages are `0.000 pp` exact vs `ORT_ENABLE_ALL`** (`as, bn, de, el, en, es, fr, gu, hi, kn, ml, or, pa, ta, te, th` — ONLY `ru` differs: `23.426%` vs `22.620%`, `+0.806 pp`, `4/8`). `as`, `bn`, `gu`, `hi`, `kn`, `ml`, `pa`, `ta`, `te`, `th` are ALL `8/8` exact (`or` `6/8`, mean `0.000 pp`).
    - **`15/17` `val_v4` languages are `0.000 pp` exact (`6/6` each)** (`as, bn, de, el, en, es, fr, gu, hi, kn, ml, pa, ta, te, th`); ONLY `or` (`7.027%` vs `6.630%`, `+0.397 pp`, `4/6`) and `ru` (`13.330%` vs `13.037%`, `+0.292 pp`, `5/6`) differ.
    - Note `bn` (`0.000 pp`, `14/14` exact across both splits) and `te` (`0.000 pp`, `14/14` exact across both splits) are **`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`** fully resolved!

### 3. Production Kotlin Routing Policy, QR Fallback, Persistence & Resource Scheduling

- **Confidence-aware routing (`CODE VERIFIED` / `UNIT TEST VERIFIED`)**: Added `android/app/src/main/java/com/veilframe/app/ocr/OcrConfidenceRoutingPolicy.kt` (`sliceValidTimesteps`, `decodeCtcSliced`, Indic-safe `normalizeUnicodeSafe` NFC + ZWNJ/ZWJ preservation, `calibrateConfidence`, `detectUnsupportedScriptsFromRouter` `>= 0.30f`, `decideAlternateRetry`, `selectPreferredLine` retaining all valid hypotheses and enforcing `OcrPiiPreservationGuard`). Note: `OcrEngine.kt` still keeps `ML_KIT_ACTIVE` default; full end-to-end OCRia text execution remains gated behind `MIGRATION_GATES_PASSED=false` (`LEGAL_DISTRIBUTION_CLEARED` was subsequently set to `true` per owner confirmation; it was `false` during this closure pass).
- **QR fallback (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)**: Added `QrDecodeSource.OPENCV_QR_DETECTOR` (`WeChatQrEngine.kt`) and bounded `Stage.OPENCV_QR_FALLBACK` (`QrRecoveryEngine.kt`) invoking `org.opencv.objdetect.QRCodeDetector` (raw, then quiet-zone-padded grayscale upscale) between `ALTERNATIVE` and `ML_KIT_FALLBACK`. `QrReliabilityGate` remains strict (`OPENCV_QR_DETECTOR` does NOT count as `wechatMatch` or `fallbackMatch`). `WeChatQrStressParityTest` `2/2` PASS on `CPH2767`: bare WeChat `5/8`, `small_80.png` recovered via `WECHAT` at `Stage.GRAY_UPSCALE`, and `tiny_48_in_640.png` (sub-Nyquist) + `damaged_15pct.png` (exceeds Level M ECC) honestly reported `recovered=false` through `Stage.OPENCV_QR_FALLBACK`.
- **Android POSIX persistence (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`, awaiting Linux CI)**: Added `android/app/src/androidTest/java/com/veilframe/app/document/DocumentSessionDevicePersistenceTest.kt` (duplicate-page atomic double-save, SHA-256 tamper/missing-digest rejection, concurrent older-snapshot race, failed-save preservation) and added `com.veilframe.app.document,com.veilframe.app.ocr` to `connectedDebugAndroidTest` in `.github/workflows/build-opencv-sdk.yml`. Initial `CPH2767` run caught Android's `/data/user/0` vs canonical `/data/data` symlink path comparison on line 52; updated lines 52 & 61 to compare `File.canonicalPath` and verified **`OK (3 tests)` in `0.084 s`** with zero `AtomicFile:E` / `AndroidRuntime:E` errors on `CPH2767`. `DocumentSessionPersistenceTest` remains unskipped and `AtomicFile` unchanged.
- **4-thread balanced default & coordinator lease (`PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)**: Flipped `OcrMemoryBudget.computeThreadPlan` default to **`allowBurst = false`** (`4` balanced, `6` opt-in burst, `2` severe/low RAM). Added `OcrBackendCoordinator.shouldPreferSequential(...)` and scoped `withSharedSession(...)` ref-counted lease helper guaranteeing release in `finally`. `OcrNativeOcriaDeviceTest` `2/2` PASS on `CPH2767` (`defaultThreads=4`, `refCount=0`, `det 62.27 ms`, `REC_LATIN 65.75 ms`, `REC_WORLD 125.20 ms`, `tablenet_E N=16`, `axial TNMX E 6x4 finite=true`).
- **Build reproducibility hardening**: `android/scripts/build_opencv_contrib_sdk.sh` now fails closed if `opencv51_qdq_and_arm64_int8.patch` is missing and updates stale `4.14.0` references to `5.1.0`; `.github/workflows/build-opencv-sdk.yml` and `.github/workflows/ci.yml` now assert `libveilframe_ocria_axial.so` presence and 16 KB ELF alignment.
- **Real photographed multilingual document corpus (`NOT VERIFIED`)**: Workspace contains camera PRNU photos (`scratch/real_photos_source/cam_00..11.jpg`), one English receipt (`scratch/liteparse_ref/integration_tests_data/receipt.png`), and rendered/generated document images — NO real photographed multilingual document corpus with ground-truth transcriptions exists yet, and NO real-world `OCRia` vs `ML Kit` physical comparison has been executed.

### 4. Local Closure Verification

- `pytest -q tools/ocria_pipeline/tests/`: **`16 passed`** (`47.52 s`, incl. `test_qlinear_softmax_and_slicing.py`).
- `android/scripts/check_cv_governance.sh`: **`PASS`**.
- Targeted Gradle `:app:testDebugUnitTest --tests "com.veilframe.app.ocr.*" --tests "com.veilframe.app.cv.*" :app:compileDebugAndroidTestKotlin`: **`BUILD SUCCESSFUL`**, **`395` total, `0` failures, `0` errors, `1` skipped** across `52` test suites.
- `git diff --check`: exit `0`; zero restricted OCRia weights, datasets, scratch artifacts, credentials, or `.so`/`.apk` binaries staged (only Apache-2.0 WeChat QR ONNX models under `assets/cv/wechat_qr/`).
- Remote CI & final 3-commit hashes are observed after push on `fix/workspace-integrity-audit-2026-11`.

---

## Modular OCRia-nano-1.5.2 Deployment & Final Integration

### 1. Exact Locked Modular Pack Manifest (`28,938,689 B`, Zero Restricted Weights Bundled in Repo/APK)

| Pack ID | Display Name | Bundled Default | Exact Bytes | Artifacts (SHA-256 Verified in `OcrPackRegistry`) | Validation Status |
|---|---|---:|---:|---|---|
| `core_latin` | Built-in Latin OCR | Asset-ready (not committed in repo pending license) | `6,914,110 B` (`6.91 MB`) | `det.onnx`, `det.meta.json`, `router.onnx`, `rec_latin.onnx`, `rec_latin.charset.json`, `rec_latin.meta.json` | `PHYSICAL ARM64 HARDWARE VERIFIED` |
| `lang_world` | World & Indian Language Pack | Optional (`false`) | `11,041,804 B` (`11.04 MB`) | `rec_world.onnx`, `rec_world.charset.json`, `rec_world.meta.json` | `PHYSICAL ARM64 HARDWARE VERIFIED` |
| `doc_intelligence` | Advanced Document Intelligence Pack | Optional (`false`) | `10,982,775 B` (`10.98 MB`) | `tablenet_E_attn_ffn_int8_v152.onnx`, `tablenet_axial_E_keep_heads_proj_v152.tnmx` | `PHYSICAL ARM64 HARDWARE VERIFIED` |
| **Combined Active** | **All 3 locked packs** | — | **`28,938,689 B`** | **11 verified files** | **Exact match to locked manifest** |
| `lang_cjk` | CJK Language Pack (Planned) | Future (`false`) | `5,577,273 B` | `rec_cjk.onnx`, `rec_cjk.charset.json`, `rec_cjk.meta.json` | **UNVALIDATED** (`supportedScripts = []`) |
| `lang_rtl` | RTL Language Pack (Planned) | Future (`false`) | `4,711,754 B` | `rec_rtl.onnx`, `rec_rtl.charset.json`, `rec_rtl.meta.json` | **UNVALIDATED** (`supportedScripts = []`) |

### 2. Reused Infrastructure & New Modular Components (`CODE VERIFIED` / `UNIT TEST VERIFIED` / `PHYSICAL ARM64 HARDWARE VERIFIED (CPH2767)`)

- **Reused existing VeilFrame subsystems (zero duplicate downloaders)**:
  - `ModelDownloadManager.isAllowedModelUrl(...)` (HTTPS allowlist, port 443, DNS-only, redirect checks).
  - `ModelDownloadVerifier.verify(...)` (constant-time SHA-256 verification).
  - `ModelDownloadBackgroundService` extended with `modelType = "OCR_PACK"`.
  - Material 3 Settings slide-over (`SettingsOverlayCoordinator` + `layout_settings_panel.xml` `cardSettingsOcrModels`).
- **New modular pack & UI components**:
  - `ocr/packs/OcrModelPack.kt` — `OcrPackId`, 9 explicit `OcrPackState` values, versioned JSON manifest + strict validator, `OcrPackRegistry`, and durable `OcrPendingOperationStore` (activity recreation & process-death recovery).
  - `ocr/packs/OcrPackRepository.kt` — `filesDir/ocria_packs/<packId>/` persistent storage, asset-without-duplication check for `core_latin`, `OcrPackLease` active-inference protection blocking `deletePack()` / `swapStagingDirAtomically()` with `BusyInUse`, atomic backup+rollback swaps, safe ZIP extraction (path traversal, symlink, entry-count, decompressed-size limits, archive deleted post-install), storage breakdown.
  - `ocr/packs/OcrPackDownloadManager.kt` — resumable `Range` HTTP downloads, Pause/Resume/Cancel/Retry, storage headroom gate, concurrency guard, license/host fail-closed guard. Fixed `statusOf()` to retain `FAILED`/`PAUSED` instead of masking them with disk `NOT_INSTALLED`.
  - `ocr/packs/OcrPackRequirementDetector.kt` — multi-line area/confidence weighted router evidence aggregator (ignores single low-confidence outliers, detects mixed Latin+Indic, flags CJK/RTL honestly as unvalidated future scripts), `OcrSessionRequirementAggregator` (one combined prompt per multipage session, respects declined packs), direct `DOC_INTELLIGENCE` rule for `PDF_TO_EXCEL`/`TABLE_EXTRACTION`/`FORM_EXTRACTION`/`STRUCTURED_EXPORT`, chart disclaimer.
  - `ocr/packs/OpenCvDocumentStructureDetector.kt` — advisory OpenCV 5.1.0 morphological ruling lines (`org.opencv.geometry.Geometry.boundingRect`), row/column clustering, borderless table, multi-column gutter, form-like fields, and figure/chart region detection (`isChartDataExtractionSupported = false`) + pure-Kotlin `StructureBox` / `analyzeStructureBoxes(...)`.
  - `ocr/ui/OcrPackRequiredDialog.kt` + `dialog_ocr_pack_required.xml` — combined Material 3 consent dialog (Light/Dark/AMOLED via `?attr/*`), per-pack checkboxes, live total download size, offline/once-only disclosure, Pause/Resume/Cancel/Retry, auto-resume preserving completed pages.
  - `ocr/ui/OcrModelManagerDialog.kt` + `dialog_ocr_model_manager.xml` — Settings → Document Intelligence Models sheet with storage summary, state badges, and live contextual actions (zero dead buttons; planned CJK/RTL slots clearly disabled).
  - `OcrNativeOcriaEngine.kt` + `OcrBackendCoordinator.kt` — pack-aware slot resolution holding real `OcrPackLease` per loaded pack (released on `releaseStageAndPurge`, `evictUnderPressure`, `close`), unified `resolveFeatureCapabilities(...)`, and `evaluatePartialPrivacyAssessment(...)` (never returns `VERIFIED` when required packs are missing, always `residualPiiGuaranteedAbsent = false`).
  - Consumer wiring: `OcrEngine.kt`, `PdfOcrProcessor.kt`, `PdfExtractTextController.kt`, `PiiMultiModalDetector.kt` (+ `ImagePiiRegionScanner.kt`). `DocumentScannerController.kt` and `OfficeConverter.kt` were audited and currently contain no scanned-OCR / PDF-to-Word / PDF-to-Excel inference paths.

### 3. Actual Measured Debug APK & Component Sizes (`app-debug.apk`, zero OCRia weights bundled)

| Artifact | Uncompressed Bytes | Notes |
|---|---:|---|
| `app-debug.apk` | `260,010,344 B` | `+170 B` vs previous build (`260,010,174 B`) |
| `lib/arm64-v8a/` total | `111,400,704 B` | All native libs stored uncompressed (16 KB aligned) |
| `libopencv_java5.so` | `28,980,104 B` | Patched OpenCV 5.1.0 + `WeChatQRCode` + `DNN ENGINE_OPENCV` |
| `libmlkit_google_ocr_pipeline.so` | `11,064,544 B` | Still retained until migration & legal gates clear |
| `libveilframe_ocria_axial.so` | `1,592,072 B` | Unstripped debug (`899,624 B` stripped) |
| Bundled OCRia weights | **`0 B` (`[]`)** | None committed or bundled while legal clearance is pending |
| Apache-2.0 WeChat QR ONNX assets | `1,030,932 B` | `LICENSE` (`20,273 B`) + `detect_2026april.onnx` (`985,788 B`) + `sr_2026april_dynamic.onnx` (`24,871 B`) |

*(Release APK signing/measurement remains blocked cleanly on missing keystore credentials; not bypassed.)*

### 4. Verification Results (Modular Integration Pass)

- **CV Governance Ratchet** (`android/scripts/check_cv_governance.sh`): **`PASS`**.
- **OCR JVM Tests** (`com.veilframe.app.ocr.*`): **`17` total, `0` failures, `0` errors, `0` skipped** (`2` suites: `OcrEnginePolicyTest` + `OcrModularPacksTest`).
- **Physical `CPH2767` Instrumentation Tests (`30/30` PASS, `0` FAIL, clean logcat)**:
  - `OcrModularPacksDeviceTest`: **`2/2`** (OpenCV 5.1.0 ruled-table heuristic + blank negative control, `OcrPendingOperationStore` persistence, exact `28,938,689 B` modular staging, `OcrPackLease` blocking `deletePack(LANG_WORLD)` with `BusyInUse`, single-byte tamper → `CORRUPTED`, clean delete post-release).
  - `OcrNativeOcriaDeviceTest`: **`2/2`** (`defaultThreads=4`, `refCount=0`, `det 43.21 ms`, `router B=4`, `REC_LATIN 100.24 ms`, `REC_WORLD 122.00 ms`, `tablenet_E N=16`, `axial TNMX E 6x4 finite=true`).
  - `WeChatQrStressParityTest`: **`2/2`** (bare `5/8`, `small_80.png` recovered via `WECHAT` `GRAY_UPSCALE`, `tiny_48_in_640.png` + `damaged_15pct.png` honestly reported `recovered=false` through `Stage.OPENCV_QR_FALLBACK`).
  - `DocumentSessionDevicePersistenceTest`: **`3/3`**.
  - `CvNativeSubsystemTest`: **`7/7`**.
  - `NcnnMattingContractTest`: **`2/2`**.
  - `CvAuditRegressionTest`: **`7/7`**.
  - `WeChatQrRoundTripTest`: **`5/5`**.

### 5. Remaining Gaps & Wave 24 Sync Status (Reported Honestly)

- **Code vs historical flag alignment (`SOURCE VERIFIED` on `ebea5f15` + Wave 24):** `OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED = true` and `OcrModelPack.kt` `licenseDistributionCleared = true` on all 5 pack entries (updated previously per owner confirmation; historical `P8`/Closure lines above reflect the state prior to that flip). **`OcrBackendCoordinator.MIGRATION_GATES_PASSED` remains `false`**, so **Google ML Kit remains the production default backend** (`defaultBackend() == ML_KIT_ACTIVE`).
- **Per-page digital PDF text identity fix (`CODE VERIFIED` / `UNIT TEST VERIFIED` / Wave 24):** `TextExtractor.kt` now records exact per-page strings via `PDFTextStripper.writePageEnd()` and `PdfExtractTextController.kt` builds one `StructuredPage` per digital page instead of flattening all pages into `pageNumber = 1`.
- **`1cfc9a20` audit status cross-check (`SOURCE VERIFIED`):** Core asset materialization before read lease (`OcrPackRepository.acquireGenerationSnapshots`), safe `recoverInterruptedUpdates()` (never wipes generations on missing/corrupt pointer), strict 4-group routing (`OcriaEndToEndPipeline`), honest `PiiMultiModalDetector` backend reporting (`ML_KIT_ACTIVE`), and redacted `RealDocumentConversionDeviceTest` logs are all verified present in current `HEAD`.
- Real photographed multilingual document corpus (`OCRia` vs `ML Kit` side-by-side on identical real photos with ground truth) remains **`NOT VERIFIED`** — no real photographed multilingual corpus exists in the workspace, blocking `MIGRATION_GATES_PASSED = true`.
- Release APK size/signing remains unverified (keystore credentials absent).
- Remote CI for `ebea5f15` (`Wave 23`) passed all 4 workflows (`51839475002`, `51839474916`, `51839474961`, `51839465163`); on `68ec09d9` (`Wave 25`), `51891072989`, `51891072978`, `51891065251`, and every executable job in `51891073057` passed (`macos-latest` Py 3.11 runner `160432491287` was cancelled).
- **Wave 26 doc-drift sync (`SOURCE VERIFIED`)**: Annotated historical `P6`/closure lines (`721`, `782`) and updated `OcrModelPack.kt` KDoc to match `OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED = true` (owner-confirmed); `MIGRATION_GATES_PASSED` stays `false` until a real photographed multilingual ground-truth corpus is evaluated against ML Kit.
