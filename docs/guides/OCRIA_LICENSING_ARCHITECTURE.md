# OCRia-nano Optional Model Pack — Licensing & Provenance Architecture

> **Status (`2026-12-27`):** `LEGAL_DISTRIBUTION_CLEARED = true` and `licenseDistributionCleared = true` across all 5 packs in `OcrModelPack.kt` (`CORE_LATIN`, `LANG_WORLD`, `DOC_INTELLIGENCE`, `LANG_CJK`, and `LANG_RTL`, all `validatedForProduction = true`). All 17 artifacts plus `OCRia-LICENSE.txt` (`18` assets total) are published under prerelease tag `ocria-models-v1.5.2`.
> `OcrBackendCoordinator.MIGRATION_GATES_PASSED` stays `false` until accuracy and migration gates complete (ML Kit remains the default production backend).

## 1. Component License Matrix

| Component | License | Included in Git / APK? | Notes |
| --- | --- | --- | --- |
| VeilFrame Android & desktop app | GPL-3.0 (`LICENSE`) | Yes | VeilFrame application code |
| VeilFrame OCR inference pipeline (`android/app/src/main/java/com/veilframe/app/ocr/`, `tools/ocria_pipeline/native/tnet_axial_ref.hpp`, `tnet_axial_jni.cpp`) | GPL-3.0 (incorporating Apache-2.0 ports from LiteParse) | Yes | Apache-2.0 is one-way compatible with GPL-3.0 |
| LiteParse reference algorithms (`run-llama/liteparse @ 41e03948`) | Apache-2.0 | Ported logic only | Excluded from OCRia `Licensed Code` under §1(p) |
| OpenCV 5.1.0 (`:opencv-sdk`, DNN module) | Apache-2.0 | Yes | General-purpose CV/DNN runtime |
| FFmpegKit (`ffmpeg-kit-full-gpl:8.1.9`, `libx264`/`libx265`) | GPL-3.0 (third-party) | Yes (media pipeline only) | Separate from OCRia model loader |
| OCRia-nano-1.5.2 weights (`det.onnx`, `router.onnx`, `rec_latin.onnx`, `rec_world.onnx`, `rec_cjk.onnx`, `rec_rtl.onnx`) | OCRia-nano Model License (`OCRia-LICENSE.txt`) | No | Optional downloaded pack (published on `ocria-models-v1.5.2`) |
| Quantized/derived OCRia artifacts (`tablenet_E_attn_ffn_int8_v152.onnx`, `tablenet_axial_E_keep_heads_proj_v152.tnmx`) | OCRia-nano Model License (§8 Share-a-Like) | No | Derivatives stay under OCRia license |
| OCRia character dictionaries & model metadata (`*.charset.json`, `*.meta.json`, `config.json`) | OCRia-nano Model License (§1(p), §1A) | No | Shipped only inside the optional model pack |

## 2. §1(o) Non-Competing Classification

Attachment A §2(c) restricts using or distributing Licensed Materials as part of a `"Competing Service"`, defined under §1(o) with a two-prong test:

1. Offers document parsing, OCR, or extraction of text, tables, charts, or fields from documents, **and**
2. Competes with a product or service offered by Licensor or its affiliates (such as LlamaParse and LlamaCloud).

VeilFrame is not in competition with LlamaIndex:

- **LlamaIndex / LlamaParse / LlamaCloud:** Enterprise and developer infrastructure, hosted cloud APIs, automated RAG pipelines, and B2B document-intelligence services.
- **VeilFrame:** A free, offline, on-device consumer utility for everyday privacy, media, QR, and local PDF/file tasks.

Because VeilFrame serves individual users locally rather than companies via cloud/developer APIs, it does not meet the market-competition prong of §1(o). Prior-year revenue and funding also sit below the §2(a)–(b) thresholds.

## 3. GPL-3.0 §5 Mere Aggregation & Optional Pack Separation

VeilFrame keeps its GPL-3.0 application code cleanly separated from the separately licensed OCRia model packs:

- OCRia weights, quantized derivatives, dictionaries, and `*.meta.json` files are not committed to Git or bundled into the VeilFrame APK.
- All 5 packs are downloaded optionally from `ocria-models-v1.5.2` alongside `OCRia-LICENSE.txt`, verified by exact byte size and SHA-256.
- Downstream notices identify the model pack as governed by the OCRia-nano Model License while VeilFrame application code remains GPL-3.0.

## 4. GPL-3.0 §7 Note

If a formal GPL-3.0 §7 exception notice is ever added in `LICENSE` / `COPYING.EXCEPTION` for loading named optional model packs, it covers only VeilFrame-authored code (subject to contributor agreement) and does not modify third-party GPL dependencies such as `ffmpeg-kit-full-gpl:8.1.9` / `libx264` / `libx265`.

## 5. Source Provenance (`SOURCE VERIFIED`)

- `tools/ocria_pipeline/golden_ref/detector.py` — ported from `run-llama/liteparse` (`ocr/ocria/det.rs`, `ocr/ocria/page.rs`), Apache-2.0.
- `tools/ocria_pipeline/golden_ref/table_pipeline.py` — ported from `run-llama/liteparse` (`table_model/{features.rs,net.rs,decode.rs,mod.rs}`), Apache-2.0.
- `android/app/src/main/java/com/veilframe/app/ocr/OcriaGeometryAndOps.kt` — Kotlin + OpenCV 5.1.0 port of `tools/ocria_pipeline/golden_ref/{img_ops.py,detector.py,router_and_rec.py}`.
- `android/app/src/main/java/com/veilframe/app/ocr/OcrConfidenceRoutingPolicy.kt` — references LiteParse `rec.rs:124` CTC slicing and `golden_ref/profiles.py`.
- `tools/ocria_pipeline/native/tnet_axial_ref.hpp` & `android/app/src/main/cpp/tnet_axial_jni.cpp` — independent C++17 implementation reading the `TNET`/`TNMX` weight format.
- No restricted OCRia `Licensed Code` source files are copied into `android/app/src/`.

## 6. Remaining Technical Steps Before Default Rollout

1. Update the `ocria-models-v1.5.2` release description to list `LANG_CJK` and `LANG_RTL` alongside the other 3 published packs.
2. Complete accuracy, regression, and on-device migration gate checks.
3. Flip `OcrBackendCoordinator.MIGRATION_GATES_PASSED` to `true` once those technical checks pass.
