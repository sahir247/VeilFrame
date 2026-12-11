# PR #47 full remediation matrix

Baseline: 3515b0a6e977ba457df7a0f6fbe5bcdef072d903. Scope is all 43 findings, not just issue #57's supported-contract acceptance. Historical source status is not proof of independent acceptance. 28 source-patched, 15 partial; no whole-finding verification promotion. Exact-head CI is mandatory after any source change.

## Inventory and planned evidence

| ID | Source status | Next implementation or acceptance |
|---|---|---|
| A01 | patched | Fault-injected null/throwing/truncated SAF output; exact readback. |
| A02 | partial | Existing OCR only: broader embeddable Unicode/script coverage, contextual visual/extraction fixtures; unsupported glyph refusal. |
| A03 | patched | Rotated/cropped OCR box geometry independent extraction. |
| A04 | patched | Known/unknown confidence device/UI fixtures. |
| A05 | partial | Independent PDF object/raw-byte audit of declared metadata scope; provider fault tests; opaque payloads explicitly out of scope. |
| A06 | partial | Saved/generated appearance parity, embedded font variants, contextual shaping and complex widget support. |
| A07 | partial | Independent action/name-tree/attachment corpus, XFA and unsupported graph refusal. |
| A08 | partial | Physical 48/108 MP codec, EXIF/ICC, region decode and alpha/memory parity. |
| A09 | patched | Rapid import/recreate/stale job fault stress. |
| A10 | patched | Concurrent bitmap lease export/discard/pressure acceptance. |
| A11 | patched | Structural/raster opt-in, signed/encrypted document and visual parity. |
| A12 | patched | Concurrent isolated scratch cleanup and unrelated-file survival. |
| A13 | patched | Native Office render parity and malformed input refusal. |
| A14 | patched | Device crop/preview/export and native cancellation injection. |
| A15 | patched | Process-death, multiwriter, exhausted-storage and legacy recovery. |
| A16 | partial | Synthetic/held-out credential corpus, review and provider identity; no guarantee all secrets detected. |
| A17 | partial | Independent named-tokenizer/parser interoperability and large-provider packing/TOCTOU tests. |
| A18 | patched | Real MediaStore and SAF null/partial/write-denial/cancel/rollback. |
| A19 | partial | Annotated consented full-frame PII recall, VFR/rotated output, long-clip budget; report limitations. |
| A20 | patched | Embedded-key vs trusted-signer wording, tamper and unsupported API tests. |
| A21 | partial | Repeated save/share/discard/recreate/process-death, ownership and memory slope. |
| A22 | partial | Independent consented multi-camera validation; no unlinkability/attribution guarantee. |
| A23 | patched | Difficult stabilization footage, audio/crop/jitter/cancellation. |
| A24 | patched | CPU/Vulkan model output parity and repeated switches across devices. |
| A25 | partial | Simultaneous real native workloads, cancellation latency, GPU and memory contention. |
| A26 | partial | Region-backed 20-photo benchmark, seam/quality/PSS, intentional 100 MP refusal. |
| A27 | patched | Real print/display/camera/animated QR payload round trip. |
| A28 | partial | SmartArt conditions, transitions, assistants, rule solver; Office typography/geometry/gradient strokes/table/chart/print fidelity; reference corpus. |
| A29 | partial | Controller seams, export ownership and lifecycle regression; avoid big-bang rewrite. |
| A30 | patched | Visual overlay vs cryptographic signature UI and validation. |
| A31 | patched | Recognizer failure/no-text/cancel and simultaneous OCR. |
| A32 | patched | Raster compression corrupt page/codec failure and page-count parity. |
| B01 | patched | Corrupt frame/native failure, no unqualified success, cleanup. |
| B02 | patched | CFR/VFR duration, PTS, AAC/absent audio, >60 s policy. |
| B03 | partial | Raw-pipe vs alternative pipeline representative-device throughput/storage/PSS/visual quality. |
| B04 | patched | High-res region PII synthetic targets at boundaries/rotation; exported pixels. |
| B05 | patched | Per-image edit and exported pixel isolation; picker/source identity. |
| B06 | patched | Slider frame timing, stale preview and memory on physical device. |
| B07 | patched | Provenance wording and unsupported-API validation; no blanket guarantees. |
| C01 | patched | Dynamic Color on/off light/dark/AMOLED, contrast and touch targets. |
| C02 | patched | Toolbar, rail/bar, navigation insets and selected-state contrast. |
| C03 | patched | Settings theme switches and recreation, font scale and flashes. |
| C04 | patched | Mode switching, protection-state semantics and disabled badge contrast. |

## Dependency-ordered execution

1. Integrity contracts first: A01/A05/A06/A07/A11/A12/A15/A18/A20/A30/A32/B01/B02/B05/B07. Byte identity, cancellation and fail-closed unsupported inputs before output acceptance.
2. Shared ownership seams: A09/A10/A14/A21/A24/A25/A29/B06. Small, tested extraction from controllers without changing behavior.
3. Rendering and geometry: A02/A03/A04/A08/A13/A19/A23/A26/A27/A28/A31/B03/B04. Data-driven standards, bounded algorithms, independent fixture oracles; OCR engine unchanged.
4. Bundle identity and interoperability: A16/A17. Synthetic credential corpus, exact token counts, same-size mutation and provider errors.
5. Device and independent acceptance: A22/C01–C04 and all other rows. Collect source/app/test APK hashes, fixture hashes, hardware/API/ABI, commands, XML/logcat, quantitative output checks, screenshots; no user private content. Emulators are functional evidence, not physical GPU/performance evidence.
6. Final review: exact HEAD workflows, required reviews and branch protection, independent issue #57 supported-contract evidence; merge/release separate authorization.

## Research references

- DiagramML iterator and conditional semantics: https://c-rex.net/samples/ooxml/e1/Part4/OOXML_P4_DOCX_forEach_topic_ID0EM5KSB.html ; https://c-rex.net/samples/ooxml/e1/Part3/OOXML_P3_Primer_Function_topic_ID0E6SXO.html ; https://learn.microsoft.com/en-us/archive/msdn-magazine/2007/february/create-custom-smartart-graphics-for-use-in-the-2007-office-system .
- Android shaping returns glyph IDs and positions, not a PDF glyph-to-Unicode mapping: https://developer.android.com/reference/android/text/TextShaper .
- Android SAF URI/provider contract: https://developer.android.com/reference/android/content/Intent .
- Physical benchmark evidence: https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview .
- FreeText RD default-space order: https://api.itextpdf.com/iText/java/9.1.0/com/itextpdf/kernel/pdf/annot/PdfFreeTextAnnotation.html .

## Current batch boundary

Implemented code and tests: nested hierarchy count conditions, explicit embedded FreeText variants, verified legacy export pickers/ownership, extra credential heuristics. General SmartArt and complex PDF shaping not completed; all physical/independent acceptance remains open. No locally available Android SDK/device or network checkout in this environment. CI must validate this source. Do not infer a status upgrade from the plan.

## CI infrastructure remediation

Observed on 3515b0a: dependency compatibility failed with HTTP 429 on net.java:jvnet-parent:3, a parent POM of the mirrored annotation dependency; Ubuntu 3.12 failed during apt update with HTTP 403 from an unrelated Microsoft repository. Android ARM64 hardening, eight other Python jobs and the artifact contract passed. The subsequent CI configuration uses the official Central mirror for the full CI dependency graph (Google Android repository first, canonical Central fallback; local repositories unchanged), and scopes Ubuntu package installation to the runner's signed Ubuntu sources. Neither change skips tests or relaxes signature verification. Fresh exact-head CI required.

### Linear sibling transitions (A28)
Implemented bounded explicit followSib/sibTrans iteration for linear layouts. Transition point identity is checked against its parent/child connection; separately sized visible shapes or invisible slots are contain-fitted in data order, with group and cross-axis alignment. Explicit dimensions can reference the primary node. Tests cover visible/invisible/reverse order and mismatched connections. This does not admit general assistant, cycle-transition, or rule semantics; PowerPoint reference acceptance remains open.

## Independent artifact checks (A05/A06/A07/A17/A19/B02)

Python 3.11+; install pypdf for PDF checks and tiktoken for bundle checks; FFmpeg/ffprobe on PATH for video. Run only on consented, controlled fixtures; do not interpret structural success as content privacy or rendering parity.

- `python scripts/verify_pr47_artifacts.py pdf output.pdf source.pdf --metadata --scripts --attachments --flattened` (select only the contracts requested). Independent pypdf traversal, fresh trailer ID, page boxes/rotation, zero fields/annotations, reachable structural markers. No opaque-stream or visual guarantee.
- `python scripts/verify_pr47_artifacts.py video output.mp4 plan.json` uses actual decoded frame PTS and integer/rational time bases. Plan supplied independently from fixture specification, e.g. `{"audio_streams":0,"duration_seconds":"1","pts_seconds":["0","1/4","1/2","3/4"],"tolerance_us":0}`. With audio, provide `audio_duration_seconds` in stream order. This checks timeline/durations, not audio content or video pixels.
- `python scripts/verify_pr47_artifacts.py bundle output.json o200k_base 8192 --json-format --expected-tokens 1234` (replace 1234 with actual app whole-artifact token count). Independent ordinary BPE counting, duplicate JSON keys and included-file count; requires installed tiktoken and encoding data. Not a secret-detection guarantee.

Local oracle self-tests: four tests passed using pypdf 5.9.0, including genuine FFmpeg CFR fixture, synthetic VFR/audio cases and adverse PDF structures. No VeilFrame-produced artifacts or tiktoken available locally; exact bundle-token acceptance is pending. The Ubuntu Python 3.12 CI gate now also runs the oracle self-tests with pypdf 7.3.1; fresh CI required. Record output JSON and fixture hashes alongside exact APK/HEAD/device evidence.

## Batch 2 — exact-head validation correction and additional implementation

Baseline d2599a0: OpenCV/connected, Android dependency compatibility, Android ARM64 hardening, eight Python matrix jobs and release artifact contract passed. Main CI failed only in the independent PDF oracle self-test: pypdf 7.3.1 uses a different private writer ID field. Replace the fixture producer with explicit PDF object/xref/trailer serialization, preserving the exact 16-byte ID invariant without weakening the verifier. Reference https://pypdf.readthedocs.io/en/stable/_modules/pypdf/_writer.html . Add tiktoken 0.14.0 to the independent CI gate and test both named encodings against the same published vectors as Android, plus JSON structure and duplicate key checks. Add optional independent audio start-PTS verification (plan audio_start_seconds) as well as duration.

- A28: execute conditional direct terminal hierarchy shape branches only when no descendants remain; actual recursive hierarchy fixture checks different terminal geometry. No general DiagramML assistant/rule solver claim.
- A06: admit bounded root XFA producer metadata (spec/APIVersion) while rejecting unknown attributes, arbitrary markup and unsupported styles. This is descriptive metadata only, not execution of XFA forms. Reference https://www.verydoc.com/documents/pdf-xfa/pg_0187.htm . Contextual glyph shaping remains open.
- A01/A18/A21/A29: Markdown direct save and Save As use exact destination readback, including explicitly admitted empty text; preserve nonempty media/PDF contract. Local text writes stage and verify before atomic replacement. Guard stale document reads and save callbacks with document generation and current content, retain dirty state on failure or newer edits, avoid navigation before verified direct save. Save As remains in viewer until outcome; no atomicity claim for external providers. Tests for cancelled staging, empty text and document identity. Full device lifecycle acceptance still pending.
- No OCR replacement or merge/release. Fresh CI required; no whole-finding verification upgrade.

Batch 2 integration follow-up: serialize direct save and Save As through the same document-scoped admission guard, retry failed document loads from the selected URI/file instead of rendering stale content, and clear document identity on reset. Markdown file/provider intake now has a strict UTF-8, 8 MiB cap and refuses zero-progress streams; new text and empty documents remain valid. Move provider name lookup off Main. Root rich-text version metadata admits bounded 2.x/3.x numeric forms (including 2.0.2), not arbitrary attributes or CSS. Local smoke at 6ceeb9d: four directly serialized PDF fixtures validated under pypdf 5.9.0; six pure Kotlin smoke assertions passed against exact Git blobs 1d598fe214d7018ac69b3cf5a9314c98455ef3e2 and 8c25c6c52b4f2c54bc1b362b3d889e40c31f0437. New source and Android/tiktoken tests still require CI.

### Phase 3 — explicit assistant tiers, numeric range statistics and FreeText leading (A06/A28)

Baseline cfac600: main CI and dependency compatibility passed; connected run 48775802647 active at inspection. A28: admit explicit ordered hierChild assistant tier (ch/asst before ch/node) with shared saved alignment, separate level and disjoint subtree extent; reject root assistants, assistant subtrees, omitted roles, duplicate groups, unsupported ordering and arbitrary hanging/side layouts. Assistant count condition uses the actual assistant children separately from ordinary children. References https://c-rex.net/samples/ooxml/e1/part4/OOXML_P4_DOCX_ST_PtType_topic_ID0EG5QTB.html and https://support.microsoft.com/en-us/office/graphics-visuals/create-an-organization-chart-in-office-by-using-smartart . This is a bounded reconstruction subset, not established Office parity. Regression covers placement across orientations and reconstruction identity. A28: numeric saved-value LARGE/SMALL, RANK/EQ/AVG and PERCENTILE/QUARTILE INC/EXC preserve range/scalar separation, ties, interpolation and missing-value refusal. Reference https://support.microsoft.com/en-us/excel/functions/percentile-inc-function and https://support.microsoft.com/en-us/excel/functions/rank-eq-function . A06: explicit block-level FreeText line-height (points, ratio, percent, normal) preserved across wraps, including paragraph metrics for blank lines; tight line boxes and inline line-height remain refused. Contextual shaping, general rules and physical/independent acceptance remain open. No OCR replacement or gate relaxation; tests added, exact-head verification pending.

### Phase 3 — name-tree integrity and independent production-engine output gate (A05/A06/A07/A16/A17)

All three exact cfac600 workflows passed, including the independent synthetic oracle step. Repair missing or incorrect non-root PDF name-tree Limits even where no pair was removed; verify exact bytewise first/last bounds on subsequent traversal. Normalize empty root Kids to empty Names only when mutating. Unordered/overlapping trees remain refused. Reference https://pdf-issues.pdfa.org/32000-2-2020/clause07.html . Added regression covering preexisting stale/missing bounds and serialized verification.

Add Robolectric fixture generation using actual PDF metadata stripping, active-content sanitization, annotation flattening, and AI Bundle single-file generation for both encodings; only synthetic input. Main Android job now requires independent pypdf and tiktoken acceptance on the resulting files, including preserved public text/Unicode, unrelated name-tree entries, specific synthetic credential masking, regenerated ID, source/output hashes and exact complete artifact token count. Upload synthetic output evidence and report. This validates engine output, not Android UI, arbitrary provider behavior, broad visual fidelity, actual private-data absence or physical-device acceptance. New gate not yet run; no whole-finding status upgrade. No release, merge or OCR replacement.

### Phase 4 — saved categorical chart spacing and standard rich text syntax (A06/A28/A29)

The shared cached-chart model now preserves ordinary bar/column/combo gapWidth and overlap, validates their bounds and rejects unsupported stacked overlap/series lines. SharedChartCategoryBars computes category-relative edges from saved width ratios, replacing three inconsistent fixed spacing implementations in slide, worksheet-anchored and separate-sheet PDF rendering. Horizontal bars use top-to-bottom series order on both coordinate systems. Date-axis column geometry retains its separate calendar slot contract. Defaults: gap 150%, clustered overlap 0%, stacked overlap 100% when absent; explicit non-100 stacked overlap refused. Reference https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.drawing.charts.gapwidth and https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.drawing.charts.overlap . Tests check exact band geometry, overlapping/negative overlap and malformed XML. FreeText admits PDF-reference CSS2 four-component font shorthand and decimal rgb() syntax; rejects duplicate shorthand/longhand, fallback family lists and out-of-range values. Reference Adobe PDF 1.5 Table 8.65 https://opensource.adobe.com/dc-acrobat-sdk-docs/pdfstandards/pdfreference1.5_v6.pdf . No claim of general CSS or contextual shaping. New exact-head CI required; no physical or independent Office parity claim.

### Phase 4 — shared picker-owned immutable export staging (A01/A18/A21/A29/B05)

Replaced five duplicated generic/media/scanner/cutout file Save As picker state machines with FileExportPicker and ExportFileSnapshot. A source-length/mtime admission check and verified private copy run off Main before external picker launch. The admitted SHA-256 persists through picker return; stage mutation is rejected before opening the destination, transfer and reopened bytes are checked against the original digest. Caller-owned reviewed files, scanner exports and explicitly owned cutouts are cleaned after staging or cancellation, even when the coroutine never starts. Controller-owned originals are never deleted by the picker. Stage cleanup follows pending/transfer ownership and activity destruction. Removed Video Studio premature Saved indication on picker launch. Acceptance Boolean now means staging request admitted (ownership accepted), not external picker launch success. This uses extra temporary disk space and rejects inaccessible or changed sources, and still cannot guarantee external-provider atomicity or detect same-length/same-mtime mutation before the initial IO snapshot. Physical lifecycle/provider acceptance remains open. Tests cover original mutation/removal, stage mutation before destination opening, corrupted readback and cancellation; new exact-head CI required. Reference Android SAF https://developer.android.com/training/data-storage/shared/documents-files . No OCR replacement, merge, release or finding-status promotion.

### Phase 5 — cadence-preserving Motion Lab across all methods (B02/B03/A19/A21/A25/A29)

Enable 2x/4x on all bundled RIFE v4 models and retain rate selection across backend switches; label CFR vs cadence explicitly. JNI already takes arbitrary v4 timestep (https://github.com/nihui/rife-ncnn-vulkan/blob/master/src/main.cpp). Explicit multipliers preserve every admitted source boundary for near-CFR and VFR, exact frame count N*factor and exact track tail; 60 fps stays CFR. Use exact video-track duration rather than container duration including audio/edit-list lead-in; refuse ambiguous multiplier duration for offset/audio-bearing sources without exact track duration. Decoder appends settb=1/1000000 and verifies integer showinfo PTS with 2 us relative tolerance. Remux explicitly uses copyts, offset by negative first source video PTS, disables automatic timestamp shifting, enables edit lists and microsecond movie/video scales; preflight audio overlap and verify relative start/tail/continuity within 50 ms. Audio outside video span may be clipped, with unsupported edit-list cases refused. References https://ffmpeg.org/ffmpeg.html and https://ffmpeg.org/ffmpeg-bitstream-filters.html . Unit/device regression additions include irregular 2x and 4x, nondivisible tail and AAC remux. New exact-head CI and real ARM64 acceptance required; no universal codec/container or performance/quality claim.

### Phase 5 — independent executable Motion Lab command witnesses and YAML credential ordering

The JVM suite exports actual production timing/mux argv for seven synthetic cases. A mandatory Ubuntu 24.04 independent FFmpeg/ffprobe job consumes those witnesses, checks every decoded PTS and exact video duration, and compares retained delayed-AAC packet hashes and normalized timestamps. Release build/publish dependencies include the new job. Desktop local FFmpeg 7.1.5 execution passed all seven cases (7,528 frames, including 7,200-frame maximum) and six aligned byte-identical AAC packets. Kotlin timing, mux and decoder evidence sources matched Git blobs 53c92080db9d8232e9018863ffca4dc4088bba8d, f384eb4ef6424f0718fd7d4d4f297311d9086c5c, bf56db1203e841c64abb610fe4ed54f5a75ccdf6; actual FFmpeg showinfo log passed integer decoder verification. This is synthetic desktop timing, not physical Android RIFE quality/throughput or general codec support. Android CI still required.

A16: move YAML block masking before named scalar rules and extend its admitted credential names to Azure/Vault/NuGet/Docker/Anthropic/etc.; add 21 synthetic multiline regressions including quoted keys and chomping/indent modifiers. Conservative heuristic still may overmask nested neighboring lines and is not a confidentiality guarantee.

### Phase 5 — trim cadence and track inspection integration (B02/B03/A29)

Extract a common first-video timeline/track count reader from the processing service, so source, video-only encode, post-remux, and trim admission use the same bounded extractor and cancellation contract. The trim command now preserves microsecond PTS with explicit encoder/movie/video time scales, no B-frame reordering, a bounded trim filter and integer showinfo evidence; map all audio streams rather than only the first. Before adopting the clip, verify actual output presentation intervals against decoder evidence and reject changed audio track count, unexpected frame count or order. Terminal trim duration remains subject to frame/audio packet boundaries and the existing 300 ms UI selection tolerance; no frame-exact trim-tail or re-encoded audio payload guarantee. Extend the independent Kotlin-command witness to a real between-frame VFR trim with retained delayed AAC. Tests added; desktop and CI verification recorded separately. No OCR change, merge, release or blanket acceptance status upgrade.

### Phase 6 — retained AAC payload witnesses and CFR terminal clock (B02/B03/A29)

Exact b56e9b8 main CI including independent Motion Lab command/trim gate, Android hardening, nine Python jobs and dependency compatibility passed; connected workflow was running at inspection. Retain bounded AAC sample PTS and SHA-256 witnesses around the planned output interval (16,000 samples per track, 1 MiB maximum sample). Require at least one matching packet and reject missing, changed or injected interior packets; allow 50 ms edit-list boundary differences and 50 us matched timestamp tolerance. Non-AAC tracks retain prior span/codec verification. CFR mux verification requires zero-based start and track duration within 2 ms of planned duration. New unit regressions added; exact-head Android CI and device extractor/remux acceptance required. No decoded acoustic equivalence or general codec support claim.

### Phase 6 — shared audio inspection/device integration and embedded font families (B02/B03/A06/A29)

Extract the production encoded-audio reader into MotionLabAudioInspection; actual device fixture now stream-copies AAC using MotionLabVfrMux.audioRemuxArguments and verifies source/output sample digests through the same reader for 2x and 4x. Only in-window matching samples count toward required retained evidence. Reference https://developer.android.com/reference/android/media/MediaExtractor . FreeText distinguishes conventional embedded family stems (including space-normalized aliases) from explicit saved PostScript faces. Family aliases preserve inherited CSS style and weight, with actual available embedded variant selection; ambiguous or missing variants fail closed. Regression uses bundled real NotoSans regular/bold fonts and checks individual run faces plus missing italic refusal. Reference https://www.w3.org/TR/CSS2/fonts.html . This does not provide contextual script shaping or general system font substitution. New exact-head CI and physical acceptance remain required.


### Phase 7 — numeric conditional aggregates and mandatory AAC witness admission (A28/B02)

Implement bounded saved-numeric COUNTIF/SUMIF/AVERAGEIF and COUNTIFS/SUMIFS/AVERAGEIFS. Admit numeric equality expressions and quoted numeric comparison criteria only in criterion argument positions, requiring equal-shaped explicit ranges (up to 256 cells per range, existing total expression-cost budget). Missing saved numeric values, text/wildcards, mismatched ranges, unsupported syntax and empty averages remain unavailable; empty sums/counts return zero. Microsoft documents single-function result-range expansion, which remains deliberately refused in this subset: https://support.microsoft.com/en-us/excel/functions/averageif-function ; https://support.microsoft.com/en-us/excel/functions/sumifs-function ; https://support.microsoft.com/en-us/excel/get-started/use-the-countif-function-in-microsoft-excel . Require AAC packet evidence even if both lists are absent; retain existing packet matching and non-AAC timeline behavior. Added regressions, not yet executed on Android. No whole-finding verification promotion, OCR replacement, merge, release or gate weakening.


### Phase 8 — coordinated Office/PDF, audio and export storage remediation

A28: positive one-dimensional SmartArt conditional iterator start/count/step, including bounded subset counts; flat reconstruction admits explicit attributes only when every point is represented. Negative/vector iterators, multi-iterator partial selection and general post-layout rules remain refused. Reference https://c-rex.net/samples/ooxml/e1/Part4/OOXML_P4_DOCX_forEach_topic_ID0EM5KSB.html . A06: rich FreeText CSS justify for ordinary single-space soft-wrapped lines using PDF TJ spacing with preserved font and text runs, decoration extents, final line left-aligned; ambiguous whitespace and East Asian justification refused. General contextual shaping remains open. B02: AAC packet hashes now also require identical bounded decoder configuration (csd-0 SHA-256, channel count, sample rate); reject encrypted/partial audio samples and mismatched sample size when API provides it. Reference https://developer.android.com/reference/android/media/MediaExtractor . A01/A18/A21/A29: verified export staging checks full copy space and maintains a 32 MiB reserve during staging; external provider atomicity remains outside contract. Added unit regressions. Exact-head CI required, no physical/desktop acceptance claimed, no finding status promotion, OCR replacement, merge, release or gate weakening.


### Phase 8 — physical ARM64 evidence runner (A06/A18/A19/A21/A25/A28/A29/B01/B02/B03/B04/B06)

Added `scripts/run_pr47_arm64_acceptance.py`: preinstalled exact app/test APK SHA-256 match, ARM64-only APK and physical-device properties, exact checkout SHA and clean tracked tree, runner target validation, explicit allowlist of synthetic instrumentation methods, per-method raw evidence hashes and fail-closed status parsing (ignored/assumption/failure/zero-tests/transport failure never pass). No install, user data clearing, raw logcat collection or private fixture scanning. Run on dedicated device after installing matching debug APKs: `python scripts/run_pr47_arm64_acceptance.py --serial DEVICE --app-apk app-debug.apk --test-apk app-debug-androidTest.apk --source-sha FULL_SHA --out acceptance-evidence` (override app/test package if build variant differs). Verify APK provenance separately; the runner cannot prove that a supplied APK was built from the declared checkout. Instrumentation may restart the target and synthetic gallery tests create/remove test rows. The report covers only selected synthetic methods, stops on first failure and does not certify physical performance, real-model quality, device UI, external provider faults or Office reference parity. Added parser/device-admission unit tests to mandatory independent oracle CI. No hardware available here; no acceptance status promoted.


### Phase 9 — grapheme-preserving mixed-font searchable OCR layer (A02/A03/A31)

Keep the existing recognizer. When no single compatible font covers an OCR word, select bundled/already-loaded embeddable fonts for entire ICU extended grapheme clusters (maximum 256 on fallback), merge adjacent same-face runs and retain exact source word order. Write multiple fonts along one invisible PDF baseline with a private marked-content word boundary; verify saved ToUnicode code mappings and regroup actual decoded runs before length-prefixed SHA-256 comparison, rejecting malformed/empty/truncated groups. The common single-font path remains unchanged in meaning. Validate finite crop origin/edges and OCR matrix scales. Added serialized mixed Devanagari/Bengali word regression and malformed marker/geometry regressions. No guarantee of third-party extraction reading order or visual contextual shaping; missing glyphs and unsupported clusters fail closed. Reference https://developer.android.com/reference/android/icu/text/BreakIterator . No OCR model replacement. Exact-head CI required; no whole-finding verification promotion.


### Phase 9 — saved SmartArt rounded-corner guide and shape attribute admission (A28)

Admit the documented roundRect single one-based adjustment index with finite normalized 0..0.5 linear corner value; convert to DrawingML preset guide adj (100000 units per 1, rounded to integer). Preserve through reconstruction and existing POI preset-path evaluator, with XML/geometry regression. Empty adjustment lists are harmless; unsupported index, preset, actual rotation, stacking offset, image placeholder or nonempty blip/foreign shape attributes now refuse instead of being silently ignored in leaf reconstruction. Ordinary rectangular preset no longer ignores supplied adjustment guides. Reference https://learn.microsoft.com/en-us/archive/msdn-magazine/2007/february/create-custom-smartart-graphics-for-use-in-the-2007-office-system and https://learn.microsoft.com/en-us/office/vba/api/powerpoint.adjustments.item . General multi-handle/angular mappings and dynamic rules remain open. Exact-head CI required; no Office parity or whole-finding verification claim.


### Phase 10 — phase 9 CI regression repair, shared invisible-word verification and recreation-safe Motion Lab ownership

Exact phase 9 head ce5c1a50237ac4e87326f06d56bbec9c195e1a5f: dependency and all nine Python matrix jobs passed; Android unit suite 1918 tests / 1 failed. Job 150025189751 stack: Robolectric native SystemFonts.getAvailableFonts NPE during mixed-script word fallback. Fix ordering: try bundled/already loaded full word, then complete grapheme runs before enumerating system fonts; optional device enumeration handles platform RuntimeException with static /system/fonts fallback. The regression injects an enumeration that throws AssertionError if invoked, proving the bundled path does not depend on native enumeration. A02/A03/A28/A31: Office shaped search layer now uses the same multi-font word writer and production OCR/Office readback require explicit invisible rendering mode, finite nondegenerate matrix, positive font size and balanced text/group state; legacy digest helper retained for existing fixture tests. A21/A29: Motion Lab process-shared path retirement/leases persist across activity controller recreation, with cross-owner deferred deletion regression. No OCR replacement, physical proof, full contextual annotation shaping or whole-finding promotion. New tests require exact-head CI.


### Phase 11 — shared signature/unlock save snapshot pipeline and saved annotation geometry (A01/A06/A18/A21/A29/A30)

Recovered phase 10 commit dbc8dfcd79bae3139d4806db1b85a11f0c053bf4. Phase 11 removes duplicate PDF signature/unlock launcher byte/file state and unlock hardlink staging (which did not retain an admission digest). Both now use the shared FileExportPicker, including immutable byte admission and verified private staging with retained SHA-256, capacity reserve, one pending/in-flight slot and completion cleanup; unlock receives cancellation/failure callbacks and ignores repeat requests while a generation is pending. Staging failure rather than silent substitution if source disappears before admission. Recreated activity deliberately expires untransferred payload, no external-provider atomicity or process-death resume claim. A06: validate raw six-operand saved appearance matrix and nonzero determinant before page append, also apply geometry preflight to visible form widgets; hidden widgets no longer alone trigger appearance refresh; generated ink verifier admits nonempty positioned TJ text. Added snapshot mutation/cancel and singular saved annotation/widget matrix regression tests. No contextual glyph-shaping or reference parity claim. Exact-head CI and device acceptance required; no whole-finding promotion.


### Phase 12 — ten-fix coordinated batch (A05/A11/A17/A28/B02/B03)

1. Physical ARM64 installed APK hashing now uses disk-spooled subprocess.run with a whole-command timeout (rather than blocking pipe read before wait timeout). 2. Reject out-of-order final instrumentation code and dangling status fields. 3. Exact bundle token validation reads with cancellation checkpoints, validates size/mtime and re-reads bytes after counting to catch same-size mutation; no promise of atomicity against concurrent writers after validation. 4. Reject malformed UTF-16 before tokenization. 5. Numeric MINIFS/MAXIFS with equal-shape bounded ranges, zero when no matches, missing saved values refuse. 6. SmartArt identical opposing affine bounds imply equality; distinct bounds still do not invent geometry. 7. Automatic single-date line axes expand one base period; reject degenerate/unbounded coordinates and explicit equal bounds. 8. Log axes with only explicit maximum and equal automatic minimum expand one log unit below it; finite positive ordered log endpoints required. 9. AAC packet witness requires canonical base64 SHA-256, evidence within observed span/count and valid clock even for silent tracks. 10. PDF verified export rejects invalid expected page count before staging and malformed digest before copying. Focused regressions for each; no general rule solver, third-party Office parity, physical performance or whole-finding verification promotion. New tests require exact-head CI. OCR replacement remains out of scope.


### Phase 13a — CI recovery (A21/A25/B02)

Phase 12 main CI 48804590001 worker SIGSEGV in librobolectric-nativeruntime Bitmap::getAllocationByteCount; connected run 48804589887 failed MotionLabRawFramePipeDeviceTest.explicitMultiplierPreservesVariablePacketCadenceThroughAudioRemux at source AAC inspection (line 413), 1 failed / 1 external-reference skipped. Remove Unsafe-allocated fake native Bitmap fixtures from both QR view-model suites, use real Robolectric-managed bitmaps and application; bound test JVM lifetime to 25 classes with serial forks, log starts and retain hs_err diagnostics. This is a crash mitigation and plausible fixture repair, exact native crash origin not established from available log. MediaExtractor EOF now uses sampleTrackIndex; admit only ordered bounded negative leading AAC priming, not arbitrary negative timestamps, and require actual nonnegative readable samples. Relative evidence uses a separate signed clock value rather than constructing invalid negative absolute Packet. Added relative-clock regression; existing connected test retained unchanged. All gates retained. Exact-head CI must establish repair; no claim of green yet.


### Phase 13b — ten coordinated fixes after CI recovery patch (A01/A02/A03/A11/A18/A21/A28/B02)

1. Shared verified transfer rechecks source digest before external destination open, and retains copy/readback checks. 2. Freeze caller byte arrays and admitted digest before checkpoints. 3. Numeric saved-value COUNT (missing/unsupported values refuse). 4. Numeric SUMPRODUCT of same-shape explicit ranges with bounded decimal accumulation. 5. Strict OCR marked word must contain exactly one text object. 6. Strict OCR layer rejects unknown/painting operators and misplaced graphics-state operators; generated prefix graphics state admitted. 7. Bound decoded text per operator and reject empty invisible words. 8. VFR mux validates every planned subdivision against its actual bitstream formula and bounds. 9. Reject invalid or overflowing output and expected VFR clocks. 10. Admit exact supported PowerPoint numbering schemes, not arbitrary matching prefixes. Regression coverage for each. Preflight adds a sequential source read; no atomicity against external concurrent mutation after check, no complete Office parity or contextual annotation shaping claim. CI repair commit 52bc456 remains unverified until CI completes; no gate weakening or whole-finding promotion.


### Phase 14 — deterministic QR CI repair and ownership / font admission

Phase 13 main Android job 150146714513 completed all 1940 tests with one failing assertion and no native JVM crash. The QR stale-preview test assumed headless rendering fails, but now runs with real Robolectric bitmaps. Inject an explicit structured renderer failure at the production share boundary, assert exact error and retained preview, and snapshot share content/design/mode consistently. Fix a separate QR lifecycle defect: terminating a session reset the active export count before cancelled readers finished; preserve actual reader count until finally, derive isExporting from remaining readers, and revise the old unsafe immediate-recycle expectation. OCR font fallback can now admit missing graphemes via bounded installed static-face discovery (16 attempts per word, existing loaded-face caps retained), with no OCR engine replacement. Reject CFF2 in standalone TrueType admission and duplicate TTC face offsets before FontBox parse. Full installed mixed-script device evidence and contextual annotation shaping still outstanding. No gate weakening or whole-finding promotion; new exact-head CI required.
