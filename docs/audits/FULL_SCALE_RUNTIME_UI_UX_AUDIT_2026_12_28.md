# VeilFrame Full-Scale Runtime, UI/UX, and Improvement-Scope Audit (2026-12-28)

Scope: `android/app/src/main/java/com/veilframe/app/` and `android/app/src/main/cpp/` (including `html/`, `qr/`, `pdf/`, `cv/`, `media/`, `markdown/`, `upscale/`, `ui/`).
The original pass examined `5fbad8f5` and the working changes described in section 1. Those changes were subsequently committed.

The original pass used these evidence levels — `SOURCE VERIFIED`, `CODE VERIFIED`, `UNIT TEST VERIFIED`, `RASTER VERIFIED`, `DECODE VERIFIED`, `NOT VERIFIED`. No emojis.

---

## Follow-up status

The item numbers below refer to the original findings in sections 2 and 3. The descriptions preserve the state observed at the time. These later changes were identified in source. Device timing, memory, accessibility and final CI results must be checked separately.

| Revision | Changes since the original pass |
| --- | --- |
| [6106d84](https://github.com/sahir247/VeilFrame/commit/6106d84c020375177c7f7de8f9ac9a12e41ce013) | QR repair and undo, generation mode, gradient reset, event handling, static and animated image state, scanner and raster bounds. Includes regression tests for leaving ASCII Image. |
| [7f09cc7](https://github.com/sahir247/VeilFrame/commit/7f09cc76201cdcf37c4e6d397fba82be0b5d34d0) | Runtime items 1, 3, 5, 6, 10–14, 20–22 and 28 received changes in PRNU, Office, media, native detection and thumbnail paths. Validate peak memory and timing on representative devices. |
| [f551ae9](https://github.com/sahir247/VeilFrame/commit/f551ae9167d99c5364b4d9f58e0ca7114dfa4763) | HTML file scanning, buffer reuse, host caching, pagination, teardown and Markdown sanitization. Recheck responsiveness during long pasted edits and multi-page rendering. |
| [431d6a3](https://github.com/sahir247/VeilFrame/commit/431d6a36e0d39642dd322902551793c60b4e161c) and [ccca7a5](https://github.com/sahir247/VeilFrame/commit/ccca7a5c5a6dc251e58771254172fc7e90954cb9) | Scanner Back, accessibility and touch targets, PDF/loading layouts, rotate left/right and hold-to-compare. |
| [cbb7c1a](https://github.com/sahir247/VeilFrame/commit/cbb7c1a2c73da38b7a1f563d3d47c1e051e9dae2) and [7ebfc87](https://github.com/sahir247/VeilFrame/commit/7ebfc874b771797b65ef26bf22a0df6f3a3b18ee) | HTML-only single selection, separate linked assets, rejection of unrelated provider results and explicit PNG saving. |

Remaining review and verification steps are listed in [the PR overview](PR47_DESCRIPTION.md). No result here upgrades a whole row of the remediation matrix.

## 1. Fixed in This Branch (HTML Viewer, VeilNet, QR WebP & Image Scoping)

1. **HTML offline viewer, rendering, and user-controlled HTTPS** (`SOURCE VERIFIED`, `UNIT TEST VERIFIED`, `RASTER VERIFIED` on `Pixel_10a` Android 17 emulator)
   - Added `HtmlNetworkPolicy.kt` (linear scan distinguishing external subresources/JS network APIs from plain `<a href>`, `<link rel="canonical">`, comments, and `data:`/`blob:` URIs).
   - Default remains `blockNetworkLoads = true`. Opening a file that requires external resources (or hitting a runtime block) prompts the user with requested hosts to either keep offline or allow HTTPS for that document only (`HtmlToPdfConverter.validatePublicWebUrl` keeps private/loopback/link-local hosts blocked).
   - Modernized viewer into `HtmlViewerScreen.kt` (M3 Expressive `TopAppBar`, `VfStatusBadge`, animated inline Find bar with `OnBackPressedCallback`, `LinearWavyProgressIndicator`, `ModalBottomSheet` controls & security sheet with live `Text size` `SliderState`, scroll-to-top FAB, `Allow HTTPS` dialog with monospace host list, and `Retry` / `Reload without JS` error recovery).
   - Fixed `HtmlPdfRenderer` UI context (`activity`), `16 MP` software backing buffer cap (`computeViewSizePx`), double-rAF + bounded `postVisualStateCallback`, CSP `script-src 'none'` for JS-off PDF exports (keeping host `evaluateJavascript` working), `HtmlDocument` charset exception wrapping and HTML5 UTF-16-without-NUL sniffing, relative-path asset isolation preserving flat SAF basenames, `onHtmlInputChange` invalidation, and case-insensitive authority check.
   - Fixed `PdfQuickToolController.kt:681` where `vf_html_net_message` had lost `%1$s` after the viewer dialog split.
2. **VeilNet silent CPU fallback double-retry & halo fallback** (`SOURCE VERIFIED`, `UNIT TEST VERIFIED`)
   - `VeilNetNanoNative.kt` now records `requestedGpu` and `initializedWithGpu = ok && nativeIsVulkanEnabled()`, passes `isGpuActive` into `runVeilNetPass` so silent native CPU fallback never retries CPU twice, guards nullable `Bitmap.copy`, and reports active backend on error. Updated `veilnet_jni.cpp` out-of-range halo fallback from `16` to `32`.
3. **QR image selection scoping & WebP support** (`SOURCE VERIFIED`, `UNIT TEST VERIFIED`)
   - Root cause A: `launchQrLogoPicker()` and `launchQrSourceImagePicker()` launched `OpenDocument(arrayOf("image/*", "video/*"))` instead of image-scoped pickers, and `launchQrGalleryDecode()` used `GetContent("image/*")`. Split `MainActivityLaunchers.QR_IMAGE_MIME_TYPES` (strictly `image/*` with explicit `image/webp`, zero `video/*`) from `QR_ANIMATED_MEDIA_MIME_TYPES` (wired only to the Motion section buttons via `onPickAnimatedLogo` / `onPickAnimatedSource`). Image buttons now offer `PickVisualMedia(ImageOnly)` and image-scoped SAF `OpenDocument(QR_IMAGE_MIME_TYPES)`.
   - Root cause B: `AnimatedMediaHelper.detectMediaKind()` returned `MediaKind.WEBP` for every static `.webp` image, routing static photos through FFmpeg and `QrStudioController.kt:260` (`if (frames.isNotEmpty())`) turned single-frame results into animated QRs. Added `AnimatedMediaHelper.isAnimatedWebp()` (checks RIFF `VP8X` animation bit `0x02` or `ANMF` chunk) so static WebPs take `MediaKind.STATIC_IMAGE`, changed `SOURCE` to require `frames.size > 1`, and upgraded `decodeSampledBitmapFromUri` to `ImageDecoder` (VP8/VP8L/VP8X/alpha/HEIC/AVIF/EXIF) with `BitmapFactory` fallback and bounded downscaling.
4. **Static security scan (`semgrep scan --config auto`)**
   - Ran 64 rules across the 10 git-tracked changed files (`html/`, `AnimatedMediaHelper.kt`, `MainActivityLaunchers.kt`, `QrStudioController.kt`) plus `--no-git-ignore` on `HtmlNetworkPolicy.kt` and `HtmlViewerScreen.kt`: `0` findings (`0` blocking).

---

## 2. Runtime Performance & Memory Findings (original observations)

### P1 — High Impact (OOM, ANR, Leaks, Cold-Start Blocking)
1. **Unbounded full-res decode & 9 concurrent full-image buffers in PRNU sanitizer** — `cv/prnu/PrnuSanitizerEngine.kt:222,240-242,270-272,280-292,319,346-351,380,427-434`. Peak ~31 B/px (~372 MB at 12 MP; ~1.49 GB at 48 MP) because intermediates stay alive until `finally`. Fix: enforce admission cap and release `origRgba`, `srcBmp`, `purifiedBmp`, `rgbaMat`, `intermediateMat`, `remappedMat`, and `encodedBuf` immediately after their last use.
2. **Main-thread HTML network scan on large documents** — `html/HtmlViewerScreen.kt:80`, `html/HtmlPdfRenderer.kt:107`, `html/HtmlNetworkPolicy.kt:33-41,77-89,148-153,184-185`. Runs synchronously on Main during composition / PDF metrics for documents up to 24 MB / 40 MB total, allocates attribute maps and `Regex("\\s+")` per tag, and converts CSS/JS byte arrays to UTF-8 strings. Fix: scan once in `HtmlDocument.read()` (or `Dispatchers.Default`) and cache on `HtmlDocument`, hoist regexes, skip `parseAttrs()` on non-URL tags without `style`.
3. **Unbounded embedded image decode in DOCX to PDF** — `pdf/operations/DocxToPdfRenderer.kt:843-857`. Full-resolution `BitmapFactory.decodeByteArray` before downscaling. Fix: decode bounds first and compute `inSampleSize`.
4. **Main-thread Markdown sanitization & backtracking regex** — `markdown/MarkdownViewerController.kt:692,704,1104`, `markdown/MarkdownSecurityPolicy.kt:21,75,122-127,140,195,200,217`. `DANGEROUS_CONTAINER_PATTERN` uses `.*?` with `DOT_MATCHES_ALL` (risking quadratic backtracking on unclosed tags); 5 regexes recompile per call; entity decode runs up to 24 full-string passes. Fix: move to `Dispatchers.Default`, hoist regexes, replace paired-tag regex with linear scan and single-pass entity scanner.
5. **Bitmap leaks & per-frame full-size `saveLayer` in `BlurBrushCanvasView`** — `ui/views/BlurBrushCanvasView.kt:174-175,215,236,272,321,344`. Undo/redo stacks clear without `recycle()`, `redoStack` is uncapped, no `onDetachedFromWindow()` cleanup, `saveLayer` every frame, and `PointF` allocated per `ACTION_MOVE`. Fix: recycle helper, cap redo stack, clean up on detach, cache masked composite, reuse scratch `PointF`.
6. **Cold-start Main-thread loading of 4.44 MiB Office fonts** — `VeilFrameApplication.kt:16`, `pdf/operations/PptxTextLayout.kt:60-136`. `Application.onCreate()` synchronously loads 12 font assets (4,658,168 bytes) even though `PptxToPdfRenderer.kt:539` loads lazily. Fix: remove eager call from `onCreate()` and add `@Synchronized` lazy init.

### P2 — Medium-High Impact (Memory Spikes, Contention, Hot Loops)
7. **HTML buffer duplication & repeated UTF-8 re-encoding** — `html/HtmlDocument.kt:78,116-117`, `html/OfflineHtml.kt:79`. Pre-size from `OpenableColumns.SIZE` and cache UTF-8 bytes lazily.
8. **Uncached blocking DNS lookup per external subresource in `OfflineHtml`** — `html/OfflineHtml.kt:100`, `pdf/operations/HtmlToPdfConverter.kt:107-115`. Add bounded short-TTL (30–60 s) host validation cache.
9. **Heavy Main-thread multi-page PDF rendering** — `html/HtmlPdfRenderer.kt:69,134,194`, `html/HtmlPagination.kt:42-61`, `pdf/operations/HtmlToPdfConverter.kt:398-420`. Cap DOM traversal, tighten frame-commit polling, and yield per page.
10. **`VeilNetNanoNative` lock scope, failure copy, cache key & memory trim** — `cv/prnu/ncnn/VeilNetNanoNative.kt:93,100,121,158,178`, `VeilFrameApplication.kt:27-35`. Include `paramPath`/`binPath` in cache check, avoid full-res `src.copy()` on failure, and release weights/GPU lease on `onTrimMemory`/`onLowMemory` safely without blocking Main.
11. **672,000 redundant `exp()` calls per frame in YOLOv8 DFL decode** — `cpp/pii_ncnn_jni.cpp:424-428`. Filter by inverse-sigmoid logit threshold first.
12. **64 MiB `readBytes()` + duplicate buffer for JPEG/PNG DPI patching** — `media/metadata/ImageDpiMetadata.kt:31,109,171`. Stream through 64 KB buffers instead of reading whole files.
13. **Excessive allocations & 10k JNI `kernel.put()` calls in `ImageBlurEngine`** — `media/blur/ImageBlurEngine.kt:104,106,122,125,143,180`. Strip-process frosted glass and bulk-put kernel floats in one call.
14. **Mask/cutout cloning & leaks in `ImageEditState`** — `media/MediaEditState.kt:193-194,230-231`, `media/ImageStudioController.kt:133`, `media/dialogs/ImageStudioDialogController.kt:350,408`. Avoid `deepCopy()` when nulling blur fields; recycle replaced uniquely-owned bitmaps.
15. **Eager full-res decode & 5x SAF opens in `ImageUpscalerController`** — `upscale/ui/ImageUpscalerController.kt:303-355`. Defer `fullBitmap` decode until execution.
16. **Per-keystroke regex word-count allocation in Markdown editor** — `ui/compose/markdown/MarkdownViewerComposeScreen.kt:433-434`. Count whitespace transitions in one zero-allocation loop.
17. **Unbounded `file.readBytes()` for GIF/WebP delay parsing** — `qr/AnimatedMediaHelper.kt:232,258`. Stream/seek chunk headers instead.

### P3 — Low / Hygiene
18. `QrCheckerboard` draws ~2,500 individual `drawRect`s (`ui/compose/qr/QrStudioComposeComponents.kt:97-116`) — use tiled `ImageShader`.
19. Per-row `SimpleDateFormat` & `Date` allocation (`ui/compose/library/LibraryComposeScreen.kt:708-713`).
20. Full-res `getFrameAtTime` instead of `getScaledFrameAtTime` (`ui/library/LibraryThumbnailLoader.kt:154`).
21. Per-row JNI `getPixels`/`setPixels` loops (`pdf/operations/PptxTablePaint.kt:1269,1294-1302,1529-1537,1604-1628`).
22. `PdfSignCanvasView` scope cancellation & per-draw `RectF` allocation (`pdf/ui/PdfSignCanvasView.kt:65,499,975`).
23. `HtmlViewerScreen` WebView teardown (`stopLoading()`, clear clients, cancel `mainHandler` callbacks) & isolate `loadProgress` recomposition (`html/HtmlViewerScreen.kt:665,696-699`, `html/OfflineHtml.kt:86,119,122`).
24. Unbounded base64 image decode in `DeterministicSvgRasterizer.kt:764`.
25. Uncapped `IntArray(w * h)` fallback in `QrScanner.kt:679,691-702` (`Tasks.await(..., 2500 ms)` at `:621`).
26. `runBlocking` hazards on `QrGenerator.kt:454,635,710` and `WhatsappStatusMediaPipeline.kt:54,369`.
27. Large float temp planes in `cpp/realsr_jni.cpp:981,995,1181`.
28. `Thread.sleep(1L)` `EAGAIN` polling in `privacy/VideoPrnuHardwareSanitizer.kt:487` — prefer `Os.poll()`.

---

## 3. UI, UX, Accessibility & QR Functional Findings (original observations)

### P1 — Functional / Parity / Navigation Bugs
1. **`autoRepair()` drops 5 of 7 repairs from `UiState` (and `undoAutoRepair()` is incomplete)** — `qr/ui/QrStudioViewModel.kt:823-866`, `qr/validation/AutoRepairEngine.kt:34-135`. Quiet zone, eye style, module scale, logo scale, gradients, data colors, `allowTransparent`, `imageDataScale`, and module shape are not mapped back into `UiState`, so the next edit silently reverts them. Also re-encodes with `design.recommendedGenerationMode` instead of caller's selected `GenerationMode`.
2. **Animated QR exports override user's `GenerationMode`** — `qr/exporter/QrExporter.kt:1066-1078`, `qr/ui/QrStudioViewModel.kt:2127,2179,2236`. `exportTyped()` lacks a `mode` parameter and always resets to `QrGenerator.defaultModeFor(...)`.
3. **System Back does not close Document Scanner camera viewfinder** — `workspace/MainWorkspaceRegistry.kt:588-615`, `document/DocumentScannerController.kt:235,346,451,481`.
4. **`errorMessage` Snackbar replays indefinitely** — `qr/ui/QrStudioController.kt:487-489` never clears consumed `errorMessage`.
5. **`GradientType.NONE` leaves `ModuleFill.LINEAR_GRADIENT` active** — `qr/ui/QrStudioViewModel.kt:1053` checks nullability instead of `gradientType != GradientType.NONE`; `QrStudioConfigTabs.kt:143` collapses `SWEEP` into `LINEAR`.

### P2 — Accessibility, Touch Targets, Form Mismatches & Layout
6. Explicit sub-48dp controls: `QrStudioComposeComponents.kt:195,486,352,393`, `QrStudioStyleTab.kt:111,157,164,483`, `QrStudioComposeScreen.kt:655,667,676`, `SettingsComposeScreen.kt:532,542`, `MediaCleanerComposeScreen.kt:361,383,484,599,611`.
7. Accessibility/semantics gaps: depth steppers lack `contentDescription` (`MediaCleanerComposeScreen.kt:599-612`); hold-to-compare has no click toggle alternative (`DocumentScannerComposeScreen.kt:583`); color-only selection borders (`ImageStudioComposeScreen.kt:464`, `VideoStudioComposeScreen.kt:587`); visual icon missing on Delete/Select page grid (`PdfQuickToolGrids.kt:371`); QR zoom buttons lack `Role.RadioButton` & `selected` (`QrScannerComposeScreen.kt:190-210`); settings update row lacks `Role.Button` & 48dp height (`SettingsComposeScreen.kt:509-510`); static metrics misuse disabled `SegmentedListItem` (`ImageQualityComposeScreen.kt:426-427`).
8. QR form/slider mismatches: UPI text allows `100000f` while slider caps at `10000f` (`QrStudioContentTab.kt:111,444,489,498,500`); logo slider `8%..35%` vs clamp `10%..33%` (`QrStudioConfigTabs.kt:225` vs `QrStudioViewModel.kt:559`); `applyImageReferencePreset()` / `applyImageStandardEfDefaults()` omit syncing `dataScale` (`QrStudioViewModel.kt:1893,1912`).
9. Nested scrolling / blank loading / cramped landscape: `PdfQuickToolGrids.kt:144,248,334`, `PdfQuickToolComposeScreen.kt:173`, empty Markdown TOC sheet, `BackgroundRemoverComposeScreen.kt:218`, mixed-orientation aspect lock in `PdfQuickToolOptions.kt:461`.
10. Raw hex/literal colors bypassing theme tokens: `DocumentScannerCameraScreen.kt`, `DocumentCropEditorComposeDialog.kt:257`, `QrScannerComposeScreen.kt`, `QrStudioComposeScreen.kt:498,610`, `SettingsComposeScreen.kt:289`, `QrScanOverlayView.kt:24`, `BeforeAfterSplitView.kt`, `RefineBrushCanvasView.kt`.

### P3 — Hardcoded Strings & Legacy Cleanup
11. Hardcoded English Toasts/labels in `QrStudioController.kt`, `QrStudioComposeComponents.kt`, `QrStudioConfigTabs.kt`, `QrStudioContentTab.kt`, `PdfWatermarkComposeScreen.kt`, `PdfExtractTextComposeScreen.kt`, `PdfQuickToolComposeScreen.kt`, `PdfQuickToolOptions.kt`, `PdfImpositionComposeScreen.kt`, `MediaCleanerComposeScreen.kt:226`, `DocumentScannerComposeScreen.kt`, `DocumentScannerUiState.kt`, `M3ExpressiveProgressDialog.kt:165`, `SettingsComposeScreen.kt:89`, `PdfComposeDialogs.kt:172`, `QrScanOverlayView.kt`, `MainShellUiBinder.kt`, `MainDialogHelper.kt`.
12. Legacy remnants: `QrStudioController.kt:133,432,495,582`, `QrStudioComposeScreen.kt:303`, `PdfStudioComposeScreen.kt:64-103`, `ImageStudioComposeScreen.kt:699-701`.

---

## 4. Improvement Scope Priorities

1. Expose built-but-unwired QR features: `horizontalLineColor` / `verticalLineColor`, `lineLengthFraction` slider, `BackgroundStyle.LinearGradient(..., angleDegrees)`, `fractionalQuietZone` / `geometryPolicy`, and `GradientType.SWEEP`.
2. Migrate `PdfQuickToolComposeScreen` to a single `LazyVerticalGrid` (matching `PdfExtractPagesComposeScreen`) with an inspection `LoadingIndicator`.
3. Bring `MarkdownViewerComposeScreen` to parity with `HtmlViewerScreen` (status badge, Print/PDF export, `FocusRequester` auto-focus on Find, empty TOC state, stable menu labels with checkmarks, inline text-size sheet).
4. Add `verticalScroll` to `LibraryComposeScreen`'s `ExportInspectionPanel` sheet and locale-aware date formatting.
5. Unify camera HUD chrome (`QrScannerComposeScreen` vs `DocumentScannerCameraScreen`) and share an accessible `Before/After` toggle helper.
6. Remove unused legacy XML-era state (`isLowLight`, `isAdvancedExpanded`, dead View widget imports, unused `QrGenerator.generateBitmap` once tests migrate).

---

## 5. Verification Status & Limitations

- Sections 2–4 describe the original source review. See the follow-up table for subsequent implementation work.
- Physical device verification, TalkBack testing, and remote GitHub Actions CI are `NOT VERIFIED` here (`gh` is not installed on `PATH`).
