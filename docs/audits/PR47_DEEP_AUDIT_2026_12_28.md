# PR #47 Android runtime and preview audit

28 December 2026 · [Reviewed revision](https://github.com/sahir247/VeilFrame/tree/1187ae534dd9d121b25d8f8a76ae0401b9657985) · [Live checks](https://github.com/sahir247/VeilFrame/pull/47/checks)

The review compared the branch against `1645a942` on main and traced selected high-impact paths through UI callbacks, native work, cancellation, storage, and result handoff. Of 1,275 paths in that diff, 1,072 were under Android. This is a targeted audit. The [ledger](WORKSPACE_INTEGRITY_AUDIT_2026_11.md) and [matrix](PR47_REMEDIATION_MATRIX.md) retain their existing findings and acceptance criteria. Each row below describes a separate trigger found in this pass. The code is patched. Device acceptance remains open.

## Backend findings

| Impact | How to trigger it on the reviewed revision | Change and regression check |
| --- | --- | --- |
| High · frozen UI or wrong pages | In Extract Pages paste `1-2147483647` or enter `1,3-5` for a four-page file. The old loop could iterate billions of times on Main or keep the valid subset. | [Extract controller](../../android/app/src/main/java/com/veilframe/app/pdf/PdfExtractPagesController.kt) uses the bounded parser, displays invalid input and blocks partial export. Check en dashes, overflow, duplicates and trailing separators in `QuickPdfExportIntegrityTest`. |
| High · exporting a different file | Replace the content behind a provider URI between inspection and extraction. A new PDF with the same page count could supply the exported pages. Provider display names could also inject path segments into ZIP entries. | Extract verifies the inspected digest while making a private snapshot, checks the output page count, and normalizes entry names. An image preview in Image to PDF also pins the bytes the user saw. Test a same-length substitution and a provider name containing `../`. |
| High · unintended bulk edit | In Rotate Pages, select one page, then tap Clear and export. An empty set invoked rotate-all. | [Executor](../../android/app/src/main/java/com/veilframe/app/pdf/PdfQuickOperationExecutor.kt) requires an explicit selection. All is selected visibly on first open. Clear disables export. Check the empty, subset and out-of-bounds cases in `PdfStudioEnhancementsTest`. |
| High · false edit confirmation | Trigger a render error after adjusting a crop or resetting adjustments. A trailing Kotlin lambda bound the success toast to the error callback. | [Scanner controller](../../android/app/src/main/java/com/veilframe/app/document/DocumentScannerController.kt) gives the wrapper a single completion callback. Force the worker to fail and verify there is no success toast. |
| High · failed edit survives a page switch | Start Deep Unblur on A, switch to B and let A fail. The opt-in had already been persisted. Cleanup depended on A still being selected, and another page could inherit the busy state. | Only a successful render for the original page and revision commits the flag and bitmap. [Page jobs](../../android/app/src/main/java/com/veilframe/app/document/ScannerPageJobs.kt) track active opt-ins by page. Export asks the user to wait if it includes a pending edit. Verify navigation, replacement, cancellation, restore and model failure. |
| High · stalls or stale video estimates | Pick a video from a slow provider. Metadata and provider queries ran on the UI thread. A rejected replacement left the old source active behind an error label. Trimming updated the duration but retained source size and geometry. | [Motion Lab](../../android/app/src/main/java/com/veilframe/app/media/MotionLabController.kt) reads metadata on IO. Only the newest selection commits. Failed replacements explicitly retain the previous clip. The trimmed file supplies its own size, dimensions, rotation and audio presence. Test slow A followed by fast B, discard during inspection and a rotated trim. |
| Medium · duplicate gallery video | Double-tap Save during a lengthy gallery copy, including after activity recreation. Each call could insert a row. | [Result ownership](../../android/app/src/main/java/com/veilframe/app/media/MotionResultOwner.kt) admits one writer per normalized file and still permits playback. Failure releases the reservation for retry. `MotionResultOwnerTest` exercises two owners, aliases and repeated release. |
| Medium · neural stage unnecessarily skipped | Let Vulkan model initialization fail before inference. Only inference failures retried. With no Vulkan device, native initialization could silently select CPU and still request a 1024-pixel tile. | [Bridge](../../android/app/src/main/java/com/veilframe/app/cv/prnu/ncnn/VeilNetNanoNative.kt) serializes the model transaction and retries initialization or inference once on CPU. [JNI](../../android/app/src/main/cpp/veilnet_jni.cpp) caps implicit CPU fallback at 480. The explicit CPU path remains selectable. Test policy with `VeilNetFallbackTest`, then confirm on GPU and CPU-only devices. |

## Native test coverage

[PrnuOnDeviceSanitizationTest](../../android/app/src/androidTest/java/com/veilframe/app/cv/PrnuOnDeviceSanitizationTest.kt) compared a 517 × 503 fixture at the new default 1,024 core against a 517 core. Both ran as one tile. A failed inference could also return an unchanged input copy, and the pipeline test accepted the start message even if the neural stage subsequently failed. The CPU test now forces a 480 core on the tiled side, checks actual inference success, and preserves the existing per-channel threshold. The pipeline checks the structured neural-stage result.

The GPU request can fall back to CPU during initialization or execution. Benchmark output now reports the configured backend after the pass. This does not measure individual kernel placement. All 12 MP passes and the three requested sweep sizes remain. A 1,024 × 1,024 photo that needs no scaling remains valid until comparison finishes. No attribution or speed result is inferred from a missing fixture or pending emulator run.

## Export memory and image fidelity

At 600 DPI the old bitmap and ZIP paths could retain a full RGBA page and several encoded byte arrays. The [file encoder](../../android/app/src/main/java/com/veilframe/app/pdf/operations/PdfPageImageEncoder.kt) uses one bitmap of at most 8 MiB for PNG and JPEG. Strips overlap by four rows on either side of an interior boundary. A 64 KiB buffer copies each completed file into the ZIP. These are buffer sizes, not a limit on total process memory. Complex page content, PDFium and codecs can allocate more.

- PNG and JPEG file export admit up to 72 MP and a 10,240 px edge. Legal, A3 and Tabloid fit at 600 DPI. Both tools use the inspected fractional crop boxes and rotation when computing pixel counts. The renderer checks the selection and memory before writing, then checks again at allocation.
- WebP and bitmap consumers retain the 40 MP and 8,192 px limits. Large WebP requests on low-RAM devices or without a memory reading get a PNG/JPEG suggestion. No silent reduction in DPI or format substitution occurs.
- JPEG uses quality 92 in both tools. Extract Pages previously used 90. WebP remains at 90. Output metadata records density. Compressed output and renderer sampling can differ from an earlier file.

## Preview and interaction coverage

| Tool | What the user can now inspect | Boundary |
| --- | --- | --- |
| Extract Pages | A separate preview button opens the full page without toggling selection. | This shows the source page. |
| Rotate Pages | The grid and expanded view apply 90°, 180° or 270° only to selected pages. | An existing page rotation is preserved by the renderer. |
| Image to PDF and mixed Merge | Photo taps open an orientation-aware image. Fixed-paper previews show margins and fit. Mixed image rows use an image decoder. File lists compose only visible rows. | Layout is a bounded preview. It does not simulate JPEG compression artifacts. |
| HTML to PDF | Preview first output page runs the export converter, then renders the staged PDF before cleanup. | Explicit action only. The staged file is never handed to a save destination. |
| Compress, Lock, Metadata and PDF to Image in All mode | Preview first source page confirms file identity. | This cannot demonstrate the compressed quality, permissions or metadata. |
| Motion Lab | Play source and Play interpolated video use the selected clip and actual output file. A saving label blocks repeat taps during publication. | Close, background or source replacement releases the decoder. Playback does not publish another gallery copy. |

## Evidence and remaining checks

- 75 distinct host checks passed. These comprised 36 PDF, scanner and fallback checks, 5 motion ownership checks, 23 capture and metering checks, and 11 additional PRNU engine checks. The 36 include a local stress fixture. Capture includes a local handoff harness. The PRNU suite used API 36 in the host harness, with CV startup stubbed, and repeated the 3 fallback tests already counted in the 36. The JNI translation unit passed a C++ syntax check with repository NCNN headers and Android API declarations. Both new or edited instrumentation test sources compiled in the Kotlin harness. The tests use Android 16 native graphics where applicable. Targeted Compose compilation used real Compose and Media3 libraries with surrounding app dependencies stubbed. The full Android app, JNI and connected tests still require the workflows on the updated commit.
- The host stress fixture wrote a 7,017 × 9,925 PNG in 35 strips and a 6,600 × 10,200 JPEG in 33. Both dimensions were read back. The host build of the JPEG JNI verifier decoded every row. The PNG row-order test checked every row of a 2,048 × 2,310 pattern and covered cancellation separately.
- A separate desktop PDFium comparison rendered a Letter page with text, circles and lines as a full page and as strips. Across 300 and 600 DPI, the maximum absolute channel difference was 2/255. This is a limited rendering comparison. Android `PdfDocument` could not start a page under the local Robolectric runner. [PdfPageRasterDeviceTest](../../android/app/src/androidTest/java/com/veilframe/app/pdf/operations/PdfPageRasterDeviceTest.kt) compares the real Android renderer across both strip boundaries on a vector fixture.
- Check the current GitHub run for ARM64, OpenCV connected tests, dependencies and the aggregate CodeQL result. The OpenCV workflow now declares a read-only contents token. A successful language analysis alone does not establish the aggregate result. Physical-device acceptance in [#57](https://github.com/sahir247/VeilFrame/issues/57) remains separate.

## Follow-up priorities

1. **Compression comparison.** Add a user-selected region at 1:1 with a before/after switch and the actual compressed file size. Use the staged output for comparison, especially for small type.
2. **Long-document review.** Add page navigation and zoom to the generated HTML preview and source previews. Preserve selection and move TalkBack focus back to the triggering row on close.
3. **Motion inspection.** A synchronized comparison at a single timestamp would make interpolation artifacts easier to spot. Measure decoder pressure before running two players concurrently.
4. **Device measurements.** Profile page render time and peak native memory on a low-RAM phone using scanned, vector-heavy and rotated documents. Exercise cancellation on a full storage volume, and verify that no partial ZIP, private staging file or gallery row survives.

The QR review traced the preview label through strict raster verification and did not establish a new failure beyond prior reports. No change to QR acceptance thresholds or the scanner’s capture settings was made in this pass.
