# OCRia-nano Optional Model Pack — Licensing & Provenance Architecture

> **Status:** Updated `2026-12-22` per repository owner confirmation (`LEGAL_DISTRIBUTION_CLEARED = true` and `licenseDistributionCleared = true` on `CORE_LATIN`, `LANG_WORLD`, and `DOC_INTELLIGENCE`). No written LlamaIndex letter or external counsel memo is stored in this repository.
> `OcrBackendCoordinator.MIGRATION_GATES_PASSED` **remains `false`**, and unvalidated future packs (`LANG_CJK_FUTURE`, `LANG_RTL_FUTURE`) keep `licenseDistributionCleared = false` and `validatedForProduction = false`.

## 1. Component License Matrix

| Component | License | Included in Git / APK? | Notes |
| --- | --- | --- | --- |
| VeilFrame Android & desktop app | GPL-3.0 (`LICENSE`) | Yes | Own application code |
| VeilFrame OCR inference pipeline (`android/app/src/main/java/com/veilframe/app/ocr/`, `tools/ocria_pipeline/native/tnet_axial_ref.hpp`, `tnet_axial_jni.cpp`) | GPL-3.0 (incorporating Apache-2.0 ports from LiteParse) | Yes | Apache-2.0 is one-way compatible with GPL-3.0 |
| LiteParse reference algorithms (`run-llama/liteparse @ 41e03948`) | Apache-2.0 | Ported logic only | Explicitly excluded from OCRia `Licensed Code` by §1(p) |
| OpenCV 5.1.0 (`:opencv-sdk`, DNN module) | Apache-2.0 | Yes | General-purpose CV/DNN runtime |
| FFmpegKit (`ffmpeg-kit-full-gpl:8.1.9`, `libx264`/`libx265`) | GPL-3.0 (third-party) | Yes (media pipeline only) | Separate from OCRia model loader; VeilFrame cannot waive upstream GPL rights |
| OCRia-nano-1.5.2 original weights (`det.onnx`, `router.onnx`, `rec_latin.onnx`, `rec_world.onnx`) | OCRia-nano Model License (`licenses/OCRia-LICENSE.txt`) | **No** | Optional downloaded pack (data only) |
| Quantized/derived OCRia artifacts (`tablenet_E_attn_ffn_int8_v152.onnx`, `tablenet_axial_E_keep_heads_proj_v152.tnmx`) | OCRia-nano Model License (§8 Share-a-Like) | **No** | Derivatives remain under OCRia license to the exclusion of all others |
| OCRia character dictionaries & model metadata (`*.charset.json`, `*.meta.json`, `config.json`) | OCRia-nano Model License (§1(p), §1A) | **No** | Treated as non-open-source `Licensed Code`; ship only inside the separately licensed pack |

## 2. Reasoned §1(o) Market-Differentiation Classification

Attachment A §2(c) bars using or distributing Licensed Materials or Output:

> "to provide, or as part of, a Competing Service, whatever Your revenue or funding, except for Research Purposes."

Section 1(o) defines `"Competing Service"` with a **two-prong test** (joined by `"and"`):

> "any product or service, including any API, hosted service or software, that offers document parsing, optical character recognition, or extraction of text, tables, charts or fields from documents, **and** that competes with any product or service offered by Licensor or its affiliates, including LlamaParse and LlamaCloud."

**VeilFrame's reasoned position (for legal review, not conclusive clearance):**

- **LlamaIndex / LlamaParse / LlamaCloud:** Developer infrastructure, hosted/API document-intelligence pipelines, enterprise automated extraction, and RAG/AI agent integration.
- **VeilFrame:** Free, offline, on-device consumer multimedia, privacy, and everyday file utility (metadata wiping, QR tools, video/image tools, local PDF/document utilities).
- **Assessment:** Shared OCR functionality establishes *functional overlap* under prong 1, not automatically *market competition* under prong 2. Different target audiences, deployment model (air-gapped mobile app vs. developer/cloud API), and core purpose support a **defensible non-competing-service classification under §1(o)**.
- **Honest limitation:** Different audiences do not conclusively exclude every competitive overlap (for example, mobile PDF-to-Word/Excel conversion overlaps conceptually with LlamaParse document parsing). Only written confirmation from LlamaIndex (`https://www.llamaindex.ai/contact`) or qualified IP counsel can conclusively settle prong 2.
- **Revenue / funding (§2(a)–(b)):** Being under \$2,000,000 prior-year gross revenue and funding clears §2(a) and §2(b) only; it does **not** override §2(c).

## 3. GPL-3.0 §5 Mere Aggregation & Optional Pack Boundary

- Under **GPL-3.0 Section 5**, distributing independently licensed data/asset packs alongside a GPL-3.0 program does not extend GPL-3.0 to those assets when they remain genuinely separate works (analogous to separately licensed game assets loaded by a GPL engine).
- VeilFrame keeps its GPL-3.0 inference engine independent of OCRia weights:
  - No OCRia weights, quantized derivatives, dictionaries, or `*.meta.json` `Licensed Code` are committed to Git or bundled into release APKs while legal clearance is pending.
  - Optional downloadable packs carry their own `LICENSE`, `ATTRIBUTION`, `MODIFICATIONS`, and `manifest.json` (`optional-model-packs/ocria/` holds documentation templates only).
  - If distributed in the future, §4(a) and §5 require notifying downstream recipients that the model pack itself is subject to OCRia's Attachment A use restrictions, while VeilFrame's GPL-3.0 source rights remain unaffected.

## 4. GPL-3.0 §7 Additional Permission Caveats

A narrowly scoped GPL-3.0 Section 7 exception (allowing VeilFrame's GPL-3.0 code to load specifically named, separately licensed model packs) can provide extra clarity, **subject to two hard limits**:

1. It can only be granted by the copyright holders of the covered VeilFrame source code (including any external contributors who submit covered changes).
2. It cannot alter or waive license terms of upstream third-party GPL dependencies (such as `dev.ffmpegkit-maintained:ffmpeg-kit-full-gpl:8.1.9` / `libx264` / `libx265`, used in VeilFrame's separate media pipeline).

## 5. Source Provenance Verification (`SOURCE VERIFIED`)

Direct inspection of headers and references on `2026-12-22`:

- `tools/ocria_pipeline/golden_ref/detector.py` — ported directly from `run-llama/liteparse` (`ocr/ocria/det.rs`, `ocr/ocria/page.rs`), Apache-2.0.
- `tools/ocria_pipeline/golden_ref/table_pipeline.py` — ported directly from `run-llama/liteparse` (`table_model/{features.rs,net.rs,decode.rs,mod.rs}`), Apache-2.0.
- `android/app/src/main/java/com/veilframe/app/ocr/OcriaGeometryAndOps.kt` — Kotlin + OpenCV 5.1.0 port of `tools/ocria_pipeline/golden_ref/{img_ops.py,detector.py,router_and_rec.py}`.
- `android/app/src/main/java/com/veilframe/app/ocr/OcrConfidenceRoutingPolicy.kt` — cites LiteParse `rec.rs:124` CTC slicing and `golden_ref/profiles.py`.
- `tools/ocria_pipeline/native/tnet_axial_ref.hpp` & `android/app/src/main/cpp/tnet_axial_jni.cpp` — independent C++17 implementation reading the `TNET`/`TNMX` weight format.
- **No restricted OCRia `Licensed Code` source files were copied into `android/app/src/`.**

## 6. Required Steps Before Flipping Distribution Gates

1. Obtain written confirmation from LlamaIndex (`https://www.llamaindex.ai/contact`) confirming VeilFrame's offline consumer mobile app is permitted (or non-competing under §1(o)), or obtain a separate commercial/non-profit license.
2. Complete a full file-by-file provenance sign-off for `Ocria*.kt`, `tools/ocria_pipeline/golden_ref/*.py`, and `tnet_axial_ref.hpp`.
3. Decide whether to add a contributor-approved GPL-3.0 §7 exception notice in `LICENSE` / `COPYING.EXCEPTION`.
4. Populate the optional release pack with `licenses/OCRia-LICENSE.txt`, completed `ATTRIBUTION`, `MODIFICATIONS`, and SHA-256-pinned `manifest.json`, with §4(a)/§5 downstream notice visible in-app before download.
5. Only after items 1–4 AND accuracy/privacy migration gates pass, update `LEGAL_DISTRIBUTION_CLEARED`, `licenseDistributionCleared`, and `MIGRATION_GATES_PASSED`.
