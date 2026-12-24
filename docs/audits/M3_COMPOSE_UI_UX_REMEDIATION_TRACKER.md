# VeilFrame · M3 Expressive Compose Migration & UI/UX Remediation Tracker

**Source audit:** `scratch/VeilFrame-PR47-UI-UX-Audit-d0354a89.md` (PR #47, v2.3.2, head `d0354a89`)  
**Created:** 2026-12-22  
**Branch:** `fix/workspace-integrity-audit-2026-11`  
**Target UI stack:** **100% Jetpack Compose + Material 3 Expressive (`androidx.compose.material3:1.5.0-beta02`)** — no new XML screens, adapters, dialogs, or View-based UI workarounds.

> **Architectural note:** This plan supersedes the earlier Views-only constraint in `docs/adr/0004-android-ui-redesign-architecture.md` and `docs/guides/M3_EXPRESSIVE_MIGRATION_PLAN.md` (which targeted Material Views `1.14.0`). Record the updated decision in **ADR 0009** during Wave 7 (or Wave 0).  
> **Honest interop exception:** Hardware/engine surfaces with no pure-Compose equivalent — CameraX `PreviewView`, Media3 `PlayerView`, `WebView`, and custom interactive pixel canvases (`InteractiveDocumentCropView`, `RefineBrushCanvasView`, `BeforeAfterSplitView`) — stay wrapped inside Compose `AndroidView` with Compose chrome and accessible non-gesture controls around them.

---

## Status Legend

- `[ ]` Not started
- `[~]` In progress
- `[x]` Done (verified at stated evidence level)
- `[!]` Blocked

**Evidence levels:** `NOT VERIFIED` · `SOURCE VERIFIED` · `CODE VERIFIED` · `UNIT TEST VERIFIED` · `COMPOSE UI TEST VERIFIED` · `RASTER VERIFIED` · `DEVICE VERIFIED` · `CI VERIFIED`

---

## Progress Dashboard

| Area | Total | Done | In Progress | Not Started |
|---|---:|---:|---:|---:|
| Audit findings (`#01`–`#19`) | 19 | 9 (`#01`, `#02`, `#03`, `#05`, `#06`, `#07`, `#09`, `#12`, `#17`) | 10 (`#04`, `#08`, `#10`, `#11`, `#13`, `#14`, `#15`, `#16`, `#18`, `#19`) | 0 |
| Migration waves (`Wave 0`–`Wave 7`) | 8 | 2 (`W5`, `W6`) | 6 (`W0`, `W1`, `W2`, `W3`, `W4`, `W7`) | 0 |
| XML layouts remaining (`res/layout/*.xml`) | 77 | 76 deleted (`W0`: 3 QR, `W2`: 7 shell/tabs, `W3`: 2 QR, `W4`: 23 PDF/catalogue/sheet/row adapters, `W5`: 8 picker/quality/markdown/scanner/workflow, `W6`: 27 Motion Lab + BG Remover + Upscaler + Image Studio + Video Studio, `W7`: 6 progress/dead-model/QR-shell/Provenance-shell) | 1 retained thin host shell (`activity_main.xml`, 424 lines) | 0 |
| Existing Compose UI files | 53 | — | — | — |

### Verified Toolchain Baseline (`d0354a89`)

| Item | Verified Value | Source |
|---|---|---|
| AGP | `9.3.3` | `android/build.gradle.kts` |
| Kotlin / Compose plugin | `2.4.21` (`org.jetbrains.kotlin.plugin.compose`) | `android/build.gradle.kts` |
| Compose BOM | `androidx.compose:compose-bom:2026.09.00` | `android/app/build.gradle.kts:308` |
| Material 3 | `androidx.compose.material3:material3:1.5.0-beta02` (explicit pin) | `android/app/build.gradle.kts:309` |
| SDKs | `compileSdk 37` · `targetSdk 36` · `minSdk 33` | `android/app/build.gradle.kts` |
| Compose UI test deps | **Missing** (`ui-test-junit4` / `ui-test-manifest` not configured) | `android/app/build.gradle.kts` |
| Existing bundled fonts | `font_sans.ttf` (197,976 B, static 400), `font_mono.ttf` (65,508 B, static 400), `font_serif.ttf` (198,796 B, Podkova variable 400–800) | `android/app/src/main/res/font/` |
| Existing Compose files | `MediaCleanerComposeScreen.kt` (877), `ModelRequiredComposeDialog.kt` (268), `QrStudioComposeComponents.kt` (466), `QrStudioComposeScreen.kt` (545), `QrStudioConfigTabs.kt` (544), `QrStudioContentTab.kt` (502), `QrStudioStyleTab.kt` (638), `SettingsComposeScreen.kt` (682), `VeilFrameExpressiveTheme.kt` (384) | `ui/compose/` |

---

## M3 Expressive (`1.5.0-beta02`) Guardrails for All New Compose Code

Apply both `/m3-expressive-compose` and `/android-ui-ux` rules to every migrated screen:

1. **Theme & tokens:** Root everything in `VeilFrameExpressiveTheme` (`MaterialExpressiveTheme`, `MotionScheme.expressive()`). Use `MaterialTheme.colorScheme`, `MaterialTheme.typography` (including `*Emphasized` styles selectively), and `MaterialTheme.shapes`. **No raw hex colors or hand-picked `sp` sizes** inside components (exception: semantic palette definitions inside `theme/`).
2. **Minimal opt-ins:** In `1.5.0-beta02`, almost all Expressive APIs are stable. Only add `@OptIn(ExperimentalMaterial3ExpressiveApi::class)` in files that use `LoadingIndicator`, `ContainedLoadingIndicator`, `LoadingIndicatorDefaults`, `MaterialShapes` / `toShape()` / `toPath()` / `Morph.toPath()`, `PullToRefreshDefaults.LoadingIndicator`, the checkable `DropdownMenuItem(checked, ...)` overload, or the Expressive slider `Thumb`. Use `@OptIn(ExperimentalMaterial3Api::class)` only for `ModalBottomSheet`, `TooltipBox`, `AppBarWithSearch`, etc.
3. **Avoid deprecated APIs:**
   - Use `ListItem(onClick = ..., supportingContent = ...) { Text(...) }` — NOT `ListItem(headlineContent = ...)`.
   - Use `SearchBar(state, inputField)` + `ExpandedFullScreenSearchBar` / `ExpandedDockedSearchBar` — NOT `SearchBar(query, onQueryChange, ...)`.
   - Use `Slider(state = ...)` / `RangeSlider(state = ...)` overloads for new sliders — NOT legacy value-only overloads.
   - Use `Button(shapes = ButtonDefaults.shapes())`, `ToggleButton` with `ButtonGroupDefaults.connected*ButtonShapes()`, `SegmentedListItem` + `ListItemDefaults.segmentedShapes(index, count)`, `ShortNavigationBar` / `WideNavigationRail`, `LinearWavyProgressIndicator` / `CircularWavyProgressIndicator`, `LoadingIndicator`, `MediumFlexibleTopAppBar` / `LargeFlexibleTopAppBar`, `HorizontalFloatingToolbar` where appropriate.
4. **Motion:** Use `MaterialTheme.motionScheme.*Spec()` springs (`fastSpatialSpec`, `defaultSpatialSpec`, `slowSpatialSpec` for position/size/corner morph; `*EffectsSpec` for color/alpha). Respect `animator_duration_scale == 0` / reduced motion. Never keep hidden animation loops running off-screen.
5. **Anti-card-overload (`android-ui-ux`):** Do not wrap every setting, action, or list row in a card. Use headings, spacing, `SegmentedListItem`, and clean aligned rows. Reserve cards for independently browsable objects, visual previews, or distinct primary action groups. Avoid nested cards (`max 2` nesting levels only when functional).
6. **Accessibility & truthfulness:**
   - Minimum `48 × 48 dp` touch targets for all interactive controls.
   - `contentDescription` on icon-only controls, `stateDescription` on toggles/split buttons/FAB menus, `LiveRegionMode.Polite` on status changes.
   - Small-text contrast `>= 4.5:1` across Light, Dark, OLED, and Dynamic themes (never hue alone — keep icon + text).
   - Every control maps to a real action; every status label describes only what was verified for the **current revision**.
   - Externalize all new user-facing copy to `res/values/strings.xml` (no new inline English strings in Compose).
7. **File size:** Keep each Compose screen/file `< 1,000` lines; decompose tabs, sheets, and reusable primitives cleanly.

---

## Complete Audit Findings Tracker (`#01`–`#19`)

| ID | Pri | Finding (from `d0354a89` audit) | Wave | Primary Compose / Code Targets | Status | Evidence |
|---|---|---|---|---|---|---|
| `#01` | P0 | CI failed resolving `org.jetbrains.kotlin.plugin.compose:2.4.21` plugin marker; APK job skipped | W0 | `android/settings.gradle.kts`, `android/build.gradle.kts`, `.github/workflows/build-opencv-sdk.yml` | `[x]` | `CI VERIFIED` (`77d25b56`; all 4 workflows green on `0beddc23`: Dep Compat `51132808694`, OpenCV 5.1.0 + x86_64 emulator `51132808737`, CI & Release Pipeline `51132808521`, Dependency Graph `51132787819`) |
| `#02` | P0 | Cleaner/Bundle can share stale output under newly edited privacy settings | W1 | `ToolDefinitions.kt`, `ToolSessionManager.kt`, `ToolExecutionController.kt`, `BundleReviewDialogCoordinator.kt`, `MediaCleanerComposeScreen.kt` | `[x]` | `UNIT TEST VERIFIED` + `CI VERIFIED` (real-artifact cancel/repeat check on phone pending) |
| `#03` | P0 | Library Undo cut short by second snackbar; filter change resurrects pending-deleted rows; stranded heading | W2 | `LibraryCoordinator.kt`, `ScanRemovalModel.kt`, `LibraryComposeScreen.kt` | `[x]` | `CODE VERIFIED` + `CI VERIFIED` (reopened by `18de120d` recheck; atomic grouped Undo across rotation + committing-ID guard fixed in `12b08b15`; live double-delete tap pending) |
| `#04` | P0 | Destructive one-tap actions: Doc Scanner final-page delete & QR `Reset` wipes draft/media | W1 / W5 | `QrStudioComposeScreen.kt`, `QrStudioController.kt`, `QrStudioViewModel.kt`, `DocumentScannerController.kt` → `DocumentScannerComposeScreen.kt` | `[~]` | `CODE VERIFIED` + `CI VERIFIED` (QR done; Doc Scanner confirmation dialog added in `12b08b15`; recoverable Undo pending W5.1) |
| `#05` | P0 | QR Wi-Fi password field is unmasked plain text (regression from XML) | W1 | `QrStudioContentTab.kt`, `QrStudioConfigTabs.kt` | `[x]` | `UNIT TEST VERIFIED` + `CI VERIFIED` (`nopass` payload + masked UI/Show-Hide; live device keyboard check pending) |
| `#06` | P1 | Home drops selected file on `See all` / tab swipe / fixed shortcut; `"Recent & Pinned Engines"` is 4 fixed shortcuts | W2 | `HomeFileIntakeCoordinator.kt`, `MainActivity.kt`, `HomeComposeScreen.kt`, `MainNavigationController.kt` | `[x]` | `CODE VERIFIED` + `CI VERIFIED` (reopened by `18de120d` recheck; `More actions` URI drop fixed in `2ffc6c05` via `showFileActions` + `pdfActionsFor`; live file-pick persistence check pending) |
| `#07` | P1 | Tools search misses `Excel`/`PDF to Word`/`Fill forms`/`Searchable`/`Redact`, matches `Word` → `Unlock PDF` (`password`); separate PDF registry; Motion Lab misplaced; stale `"21-in-1"` vs `24` | W0 / W2 / W4 | `ToolOperationRegistry.kt`, `ToolOperationDispatcher.kt`, `ImageStudioController.kt`, `ToolsComposeScreen.kt`, `PdfStudioComposeScreen.kt` | `[x]` | `CODE VERIFIED` + `CI VERIFIED` (`2ffc6c05` removed `lock` alias from Flatten, deduped Unlock/Verify, fixed `acceptedMimePrefixes`, Unicode normalization & `openForRedaction`) |
| `#08` | P1 | Card overload across Home, Tools, PDF Studio, Library, Image/Video Studios, and Cleaners | W2–W6 | All Compose screens (`SegmentedListItem`, aligned rows, headings, spacing) | `[~]` | `DEVICE VERIFIED` (Home, Tools, Library, Settings, PDF Hub migrated on `CPH2767`; W5–W6 pending) |
| `#09` | P1 | Library export row tap immediately shares without preview; 40dp touch targets (regressed from 48dp); ambiguous `X` delete icon; `PDF` chip includes non-PDFs | W2 | `LibraryComposeScreen.kt`, `LibraryExportIndex.kt` | `[x]` | `UNIT TEST VERIFIED` + `DEVICE VERIFIED` + `CI VERIFIED` |
| `#10` | P1 | Misleading action labels/wiring: Cleaner `Run again` only resets UI; Folder `Change` opens file picker; Quality Inspector ignores `Photos` vs `Files`; Video preview Reset likely unwired; Image Reset resets quality/format too | W1 / W5 / W6 | `MediaCleanerComposeScreen.kt`, `ToolExecutionController.kt`, `SharedSourcePickerComposeSheet.kt`, `ImageQualityComposeScreen.kt`, `ImageStudioController.kt`, `VideoStudioControlsBinder.kt` | `[~]` | `UNIT TEST VERIFIED` (Cleaner + Quality Compose `Photos`/`Files` + `SharedSourcePicker` Compose done; Image/Video Compose migration pending W6) |
| `#11` | P1 | QR Studio cramped at `320dp`, short landscape & IME; `Export` buried as 5th tab; shared scroll jumps to top on tab switch | W3 | `QrStudioComposeScreen.kt`, `QrStudioConfigTabs.kt`, `QrStudioStyleTab.kt` | `[~]` | `DEVICE VERIFIED` (normal OLED portrait verified on `CPH2767`; `320dp`/landscape/200% font/IME matrix pending W7.5) |
| `#12` | P1 | QR status badge contrast fails Light mode (`Scannable` 2.72:1, `Needs fix` 2.64:1) | W0 / W3 | `VeilFrameExpressiveTheme.kt`, `VfExpressivePrimitives.kt`, `QrStudioComposeScreen.kt`, `VeilFrameContrastTest.kt` | `[x]` | `UNIT TEST VERIFIED` + `CI VERIFIED` (lowest semantic ratio `7.68:1` independently confirmed in `18de120d` recheck) |
| `#13` | P2 | Static 400-weight `font_sans.ttf` / `font_mono.ttf` mapped as Medium/SemiBold/Bold; cramped single-row Settings choices (`Max` → `Unlimited`); inline English Compose strings (no i18n) | W0 / W2 / W7 | `res/font/`, `VeilFrameExpressiveTheme.kt`, `SettingsComposeScreen.kt`, `res/values/strings.xml` | `[~]` | `DEVICE VERIFIED` (responsive Settings verified on `CPH2767` OLED; static font weight files & string externalization pending W0.4/W7.3) |
| `#14` | P1 | Coarse dirty/saved/running Back contract; QR consumes `saveResult` message to infer dirty state; draft vs valid payload confused | W1 | `BackActionResolver.kt`, `ToolWorkStateContract.kt`, `QrStudioViewModel.kt`, `PdfQuickToolController.kt`, `MainWorkspaceRegistry.kt` | `[~]` | `CODE VERIFIED` + `CI VERIFIED` (`7fdc3e7e` bound all QR edits & export completions to captured `draftRevision`; `7156d1ed` & `9066b24a` fixed HTML-to-PDF dirty check, PDF reset guard, manual reorder validation & signature Back; media editors pending W5/W6) |
| `#15` | P2 | Touch-only editors lack keyboard & TalkBack adjustable controls (`BeforeAfterSplitView`, `InteractiveDocumentCropView`, `RefineBrushCanvasView`) | W5 / W6 | Compose wrapper chrome + custom view `AccessibilityNodeInfo` / key handlers | `[~]` | `UNIT TEST VERIFIED` (`BeforeAfterSplitView` keyboard a11y in `6d68c018` + `DocumentCropEditorComposeDialog` corner selector/nudge buttons; `RefineBrushCanvasView` pending W6) |
| `#16` | P2 | QR animated preview coroutine loop has no visibility/lifecycle/reduced-motion guard | W3 | `QrStudioComposeScreen.kt`, `QrStudioController.kt` | `[~]` | `CODE VERIFIED` + `CI VERIFIED` (`0beddc23` pauses under `containerSettings` overlay & preserves user Pause choice across renders; live off-screen tick check pending) |
| `#17` | P2 | Provider-backed file intake queries MIME/name/size synchronously on main thread before updating UI; stale async result race | W2 | `HomeFileIntakeCoordinator.kt`, `HomeIntakeStateHelpers.kt`, `PdfQuickToolController.kt`, `PdfQuickToolGrids.kt` | `[x]` | `UNIT TEST VERIFIED` + `CI VERIFIED` (Home IO token gate + `d009b7f0` off-main PDF merge names & bounded lazy grids) |
| `#18` | P2 | Interior editor/library screens don't adapt at medium (`600–839dp`) / expanded (`>=840dp`) widths; API 33–34 vs 35–37 edge-to-edge parity needs verification | W2–W7 | All Compose screens + `MainShellUiBinder.kt` / Compose shell | `[~]` | `CODE VERIFIED` (Home `680dp`, Tools `840dp`, Library dual-pane `840dp`, Settings `640dp`, QR `840dp`, PDF `840dp`; full device/window/API matrix pending W7.5) |
| `#19` | P1 | Generic/overstated status copy (Home `"No uploads • SHA-256 verified"`, planned vs completed claims, preview vs export QR check) | W0 / W2 / W5 | `strings.xml`, `HomeComposeScreen.kt`, `ProvenanceController.kt`, `MediaCleanerComposeScreen.kt`, `QrStudioComposeScreen.kt` | `[~]` | `SOURCE VERIFIED` / `DEVICE VERIFIED` (Home footer removed, Cleaner revision summaries, `ProvenanceController.kt` already Compose w/ honest `"Bitstream SHA-256 Computed"` & `"Standalone Artifact (Not Inspected for Signatures)"` copy; bare `layout_provenance.xml` host stays until W7) |

---

## Migration Waves (`Wave 0` → `Wave 7`)

### Wave 0 · CI Unblock, Compose Test Harness & Shared Design-System Foundations

**Goal:** Ensure green builds, Compose UI testing, accurate typography/semantic colors, one shared Operation Registry, and reusable M3 Expressive primitives before migrating screens.

- [x] **W0.1 — Unblock CI Compose plugin resolution (`#01`)**
  - Fixed in `77d25b56`: added CI Google Maven Central mirror to `buildscript` in `settings.gradle.kts`/`build.gradle.kts` and direct `compose-compiler-gradle-plugin` resolutionStrategy. All 4 workflows on `0beddc23` passed (`51132808694`, `51132808737`, `51132808521`, `51132787819`).
- [x] **W0.2 — Add Compose UI test dependencies**
  - Add `androidTestImplementation("androidx.compose.ui:ui-test-junit4")` and `debugImplementation("androidx.compose.ui:ui-test-manifest")` (plus Robolectric Compose test support if desired) using BOM `2026.09.00`.
- [x] **W0.3 — Semantic status color tokens & contrast test (`#12`)**
  - Add explicit brightness-aware `success` / `onSuccess` / `successContainer` / `onSuccessContainer`, `warning` / `onWarning` / `warningContainer` / `onWarningContainer`, and `info` pairs in `VeilFrameExpressiveTheme.kt` (Light, Dark, OLED, Dynamic).
  - Guarantee `>= 4.5:1` for small labels (fixing `#16A34A` on `#DAEEE4` = `2.72:1` and `#D97706` on `#F4E8DB` = `2.64:1`).
  - Add automated JVM contrast regression tests covering all 5 palettes × Light/Dark/OLED × status pairs + dynamic sample checks.
- [ ] **W0.4 — Font weights honesty & typography check (`#13`)**
  - Either bundle genuine variable/multi-weight fonts for Sans & Mono (check license compatibility!) or map static 400-weight files honestly and inspect synthesis side-by-side in Compose vs Views.
  - Ensure mono renders hashes, logs, and technical readouts legibly at 100% / 130% / 200% font scale.
- [x] **W0.5 — Build shared Compose M3 Expressive primitive kit (`ui/compose/components/`)**
  - `VfScreenScaffold.kt`: `MediumFlexibleTopAppBar` / `TopAppBar`, safe edge-to-edge/inset behavior, scroll state.
  - `VfActionDock.kt`: single primary pill action + secondary actions (`ButtonDefaults.shapes()`), responsive IME hiding/padding, `HorizontalFloatingToolbar` variant where appropriate.
  - `VfFileSummaryBar.kt`: thumbnail + elided name (preserving file extension!) + size + `Change` / `Remove` (`>= 48dp` targets).
  - `VfStatusBadge.kt`: semantic tonal container + icon + text (`LiveRegionMode.Polite` option), `>= 4.5:1`.
  - `VfProgressSection.kt`: `LinearWavyProgressIndicator` / `CircularWavyProgressIndicator` / `LoadingIndicator` (`@OptIn` isolated to this file only!), reduced-motion fallback.
  - `VfEmptyState.kt` & `VfConfirmDialog.kt`: clear empty states (no results vs no data vs partial index) and safe destructive confirmation dialogs.
  - `VfResponsivePane.kt`: compact (`< 600dp`), medium (`600–839dp`, reading-width clamp), expanded (`>= 840dp`, dual-pane preview + controls).
- [x] **W0.6 — Create single authoritative `ToolOperationRegistry.kt` (`#07`)**
  - Index every real top-level tool (17) AND every nested operation (24 PDF ops, Image PII redaction, Video cleaners, etc.) with: stable `id`, `parentRoute`, `actionLabel`, `category`, `synonyms`, `acceptedMimeTypes`, `inputDirection` (e.g., `Word → PDF` vs `PDF → Word`), `spokenDescription`.
  - Ranking rules: exact action name > word prefix > synonym > direction-aware match > bounded fuzzy fallback (NO arbitrary substring false hits like `word` matching `password`!).
  - Fix Motion Lab category mismatch (`Create & Edit` vs `Developer`) and remove stale `"21-in-1"` marketing count.
  - Unit tests asserting every query from Audit §07: `Word`, `Excel`, `XLSX`, `PDF to Word`, `Word to PDF`, `Fill forms`, `Searchable`, `Redact`, `Merge`, `OCR`, `Remove background`.
- [x] **W0.7 — Delete dead `layout_qr_generate_content.xml` (`4,628` lines)**
  - Confirm exact remaining references (`R.id.chip_preset_*`), move any still-used IDs into `res/values/ids.xml` (or Compose enum keys), delete `layout_qr_generate_content.xml`, `item_qr_spinner_dropdown.xml`, `item_qr_spinner_selected.xml`.
- [ ] **W0.8 — String externalization baseline (`#13`, `#19`)**
  - Establish naming convention in `res/values/strings.xml` (`vf_home_*`, `vf_tools_*`, `vf_lib_*`, `vf_qr_*`, `vf_cleaner_*`, `vf_pdf_*`, `vf_settings_*`, `vf_status_*`). Externalize all newly authored/modified Compose strings going forward.

**Exit gate:** CI green through APK build; contrast + operation-search unit tests pass; shared primitives compile against `1.5.0-beta02` with zero deprecated API warnings.

---

### Wave 1 · P0/P1 Trust, Data Safety & Destructive Action Fixes

**Goal:** Eliminate wrong-file sharing, lost work, unmasked passwords, and misleading buttons immediately — inside Compose and shared state contracts (zero XML edits).

- [x] **W1.1 — Revision-bound Cleaner & Bundle pipeline (`#02`, `#10`, `#19`)**
  - Add immutable `CleanerOutputRevision(revisionId, sourceUri, sourceFingerprint, optionsSnapshot, outputFormat, outputFile, appliedSummary)` to `ToolSessionManager.kt`.
  - Separate **planned claims** (`"Will remove audio"`, `"Will remove location and camera metadata"`) from **completed claims** (`"Audio removed"` — derived strictly from `outputRevision.optionsSnapshot`, never live switches!).
  - When any option changes after completion (`currentOptions != outputRevision.optionsSnapshot`):
    - Status banner: `"Settings changed. Apply them before sharing."`
    - Primary dock button becomes **`Apply changes`**.
    - Disable direct Save/Share of stale output (or require explicit secondary **`Share previous result`** with old-revision summary).
    - Re-validate revision match inside `ToolExecutionController` AND `BundleReviewDialogCoordinator` before transfer.
    - Guard late coroutine completions with `revisionId` so stale runs never overwrite newer revisions.
  - Replace misleading **`Run again`** (currently only flips `COMPLETE → IDLE`): make **`Save`** primary at completion, **`Adjust settings`** secondary (or genuine 1-tap repeat that keeps prior output if repeat fails).
  - Fix folder **`Change`** button (`MediaCleanerComposeScreen.kt:394–408`): reopen the same source type (folder vs file); for mixed tools offer `Change folder` + secondary `Choose file`.
  - Unit tests covering all 4 modes: complete A → edit option to B → block stale Share → cancel B → complete B → verify matching revision & summary.
- [~] **W1.2 — Explicit `selected` / `edited` / `exported` / `running` Back contract (`#14`)**
  - Upgrade `ToolWorkStateContract` to return a structured `WorkState(phase, hasUnsavedEdits, hasActiveDraft, runningOperationLabel, supportsBackgroundContinue, lastExportSummary)`.
  - Track `draftRevision` vs `exportedRevision` in `QrStudioViewModel`, `ImageStudioController`, `VideoStudioController`, `DocumentScannerController`.
  - Stop consuming `saveResult` toast message to determine QR dirty state (`QrStudioController.kt:504–523`).
  - Prompt only when leaving would actually lose an unsaved draft or interrupt running work; keep untouched selected files returning cleanly.
- [x] **W1.3 — Safe QR Reset (`#04`)**
  - Replace single ambiguous toolbar Reset icon in `QrStudioComposeScreen.kt` with a menu/dialog offering **`Reset appearance`** (keeps content & media!) vs **`Clear draft`** (confirmed, disabled while exporting, with optional Undo or clear consequence message).
- [x] **W1.4 — QR Wi-Fi password masking (`#05`)**
  - Update `QrStudioContentTab.kt:236–258`: default `PasswordVisualTransformation()`, `KeyboardType.Password`, explicitly labeled show/hide icon toggle (`>= 48dp`), disable/hide + clear from encoded payload when network security is Open (`nopass`), add brief credential notice on Share/Export when payload contains Wi-Fi password or OTPAuth secret.
  - Compose UI test covering default masking, reveal toggle, open-network exclusion, paste, and semantics.

**Exit gate:** State/unit tests + Compose UI tests for W1.1–W1.4 green; zero stale-output transfers possible in all 4 Cleaner modes.

---

### Wave 2 · Root Shell & Primary Tabs → M3 Expressive Compose

**Goal:** Migrate the entire primary app shell (`Home`, `Tools`, `Library`, nav chrome) to pure Compose, retiring `layout_home_dashboard.xml`, `layout_tools_catalogue.xml`, `layout_library*.xml`, `item_library_*.xml`, and `view_catalogue_*.xml`, while polishing `SettingsComposeScreen.kt`.

- [~] **W2.1 — Root Navigation Shell (`activity_main.xml` → Compose host)**
  - Completed `RootTabComposeHostView` opaque edge-swipe hosts (`hostHome`, `hostTools`, `hostLibrary`) with `appbar_scrolling_view_behavior` and `clipToPadding="false"`. Full replacement of shell `MaterialToolbar` / `FluidBottomNavigationView` / `NavigationRailView` with Compose `ShortNavigationBar` / `WideNavigationRail` remains scheduled for W7.
- [x] **W2.2 — `HomeComposeScreen.kt` (`layout_home_dashboard.xml`) (`#06`, `#08`, `#17`, `#18`, `#19`)**
- [x] **W2.3 — `ToolsComposeScreen.kt` (`layout_tools_catalogue.xml`) (`#07`, `#08`, `#18`)** *(Note: `view_catalogue_card_content.xml` and `view_catalogue_featured_content.xml` stay until W4 retires `layout_pdf_studio.xml`.)*
- [x] **W2.4 — `LibraryComposeScreen.kt` (`layout_library.xml`, `layout_library_header.xml`, `item_library_heading.xml`, `item_library_row.xml`) (`#03`, `#08`, `#09`, `#18`)**
- [x] **W2.5 — Polish `SettingsComposeScreen.kt` (`#13`, `#18`, `#19`)** *(layout/wrapping/`Unlimited`/`48dp` swatches & buttons done; string externalization & static font weights tracked in W0.4/W7.3.)*

**Exit gate:** `Home`, `Tools`, `Library`, `Settings` run 100% in Compose; targeted unit tests green; OLED screenshots verified on `CPH2767` (0 fatal/AndroidRuntime errors). Remaining: `320dp`/landscape/200% font/tablet/API matrix (W7.5) and full shell bar replacement in W7.

---

### Wave 3 · QR Studio Hardening & Full Compose Conversion

**Goal:** Resolve all remaining QR UX/a11y/lifecycle findings and retire the last QR XML layouts.

- [~] **W3.1 — Adaptive QR layout & per-tab scroll state (`#11`, `#18`)** *(implemented; live `320dp`/landscape/IME/`840dp` verification pending phone unlock)*
  - Portrait (`>= 360dp`): compact tappable preview + semantic status pill + primary action + visible **`Export`** action in header or compact action area (not hidden as 5th tab!).
  - Narrow (`320dp`), short landscape, or IME open: collapse preview row into sleek thumbnail + single status line (expand on tap); move diagnostic text inside scrollable body; stack action buttons when narrow so nothing clips.
  - Expanded (`>= 840dp`): persistent two-pane layout (preview + scan status + Export on left, tabbed controls on right).
  - Independent `ScrollState` per `QrStudioTab` keyed on `sessionEpoch` (switching `Style → Colors → Style` preserves scroll position; reopening QR Studio in a fresh session resets all tabs to 0).
- [x] **W3.2 — Semantic contrast badges & wording (`#12`, `#19`)** *(`UNIT TEST VERIFIED` — `QrColorPickerContrastAndAdaptiveTest` + `VeilFrameContrastTest`)*
  - Switch `Scannable` / `Needs fix` badges in `QrStudioComposeScreen.kt` to W0.3 semantic theme tokens (`>= 4.5:1` Light/Dark/OLED/Dynamic).
  - Distinguish **`Preview scanned successfully`** from full-resolution export verification.
- [~] **W3.3 — Lifecycle- and visibility-aware animated preview (`#16`)** *(`CODE VERIFIED`; live Scanner/background/reduced-motion check pending unlock)*
  - Guard the `animIdx` `LaunchedEffect` loop on: `isDesignVisible`, `Lifecycle.State.RESUMED`, and `!isReducedMotion` (under reduced motion show still frame + manual Play/Pause toggle). Export timing stays independent.
  - Verify zero ticks when switched to Scanner, behind Settings, or backgrounded.
- [~] **W3.4 — Migrate QR color picker dialog & Scanner chrome** *(`UNIT TEST VERIFIED` / `CODE VERIFIED`; live dialog & CameraX visual check pending unlock)*
  - `dialog_qr_color_picker.xml` (408 lines) → `QrColorPickerComposeDialog.kt` (real sliders, hex input, contrast readout using WCAG ratio, alpha slider, transparent preset).
  - `layout_qr_scan_content.xml` (366 lines) → `QrScannerComposeScreen.kt` (CameraX `PreviewView` in `AndroidView`, Compose reticle/torch/gallery/result sheet with masked Wi-Fi password summary!).
  - Delete `layout_qr_scan_content.xml`, `dialog_qr_color_picker.xml` (`[x]`); `layout_qr_studio.xml` kept as minimal 3-`ComposeView` host for `WorkspaceHost`'s `ViewStub` until Wave 7.

**Exit gate:** `320dp`, short landscape + IME, `200%` font, and `>= 840dp` tested on device; contrast test green; zero QR XML layouts remain.

---

### Wave 4 · PDF Studio Hub & All PDF Workspaces/Dialogs → Compose

**Goal:** Migrate PDF Studio hub, all 8 PDF tool screens, 6 PDF item rows, and 6 PDF dialogs/sheet to Compose (preserving all PDF rendering/crypto/OCR engines untouched).

- [x] **W4.1 — `PdfStudioComposeScreen.kt` (`layout_pdf_studio.xml`, 719 lines) (`#07`, `#08`)** *(`UNIT TEST VERIFIED` — `CatalogueCardContentTest` + `ArchitectureModularizationTest`; live OLED visual check pending unlock)*
  - Consumes `ToolOperationRegistry.pdfOperations` directly (1:1 single source of truth with `ToolsComposeScreen`).
  - Clean `SegmentedListItem` groups (Organize, Convert & OCR, Security & Verify, Print & Forms), featured `Verify PDF`, state-based `SearchBar` + `VfEmptyState` with **`Clear filters`**, `>= 840dp` two-column section grid.
  - Deleted `layout_pdf_studio.xml`, `view_catalogue_card_content.xml`, `view_catalogue_featured_content.xml`, `CatalogueCardContent.kt`, `catalogue_content_attrs.xml`.
- [~] **W4.2 — PDF Quick Tool & Page Operations** *(`UNIT TEST VERIFIED`; live device inspection pending unlock)*
  - `layout_pdf_quick_tool.xml` (1,768 lines) deleted; split into `PdfQuickToolUiState.kt`, `PdfQuickToolGrids.kt`, `PdfQuickToolOptions.kt`, `PdfQuickToolComposeScreen.kt` (all 14 modes, `>= 48dp` Up/Down/Move/Remove/Preview controls; `SignaturePadView` & `PdfSignCanvasView` in `AndroidView`). `PdfQuickToolController.kt` dropped `2,022 → 1,258` lines.
  - Removed the three legacy PDF row layouts and their RecyclerView adapters. The selection, replacement, and reorder tests now exercise the state and list transformations used by Compose.
  - Deleted & migrated `layout_pdf_extract_pages.xml` → `PdfExtractPagesComposeScreen.kt`, `layout_pdf_extract_text.xml` → `PdfExtractTextComposeScreen.kt`, `layout_pdf_flatten.xml` → `PdfFlattenComposeScreen.kt`, `layout_pdf_imposition.xml` → `PdfImpositionComposeScreen.kt`, `layout_pdf_watermark.xml` → `PdfWatermarkComposeScreen.kt`, `layout_pdf_unlock.xml` → `PdfUnlockComposeScreen.kt`.
- [~] **W4.3 — PDF Signature, Certificates & Shared PDF Dialogs** *(`UNIT TEST VERIFIED`; live device inspection pending unlock)*
  - Deleted & migrated `layout_pdf_signature.xml` + `item_pdf_signature_card.xml` → `PdfSignatureComposeScreen.kt`.
  - Deleted & migrated `dialog_pdf_cert_details.xml`, `dialog_pdf_page_preview.xml`, `dialog_pdf_password.xml` (masked w/ show/hide toggle), `dialog_pdf_quick_tool_picker.xml` + `item_pdf_quick_tool_option.xml`, `dialog_pdf_trust_manager.xml` + `item_pdf_trust_entry.xml` → `PdfComposeDialogs.kt`.
  - Deleted & migrated `sheet_document_export.xml` (489 lines) → `DocumentExportComposeSheet.kt` (`ModalBottomSheet`).

**Exit gate:** Zero PDF XML layouts remain; every operation from `ToolOperationRegistry` navigates cleanly and returns with preserved predictive Back; PDF OCR/extraction/signing/export flows verified on device.

---

### Wave 5 · Document Scanner, Quality, Provenance, Markdown & Shared Picker → Compose

**Goal:** Migrate remaining utility workspaces and eliminate legacy `layout_tool_workflow.xml`.

- [x] **W5.1 — `DocumentScannerComposeScreen.kt` + `DocumentScannerCameraScreen.kt` (`layout_document_scanner.xml` & `dialog_document_crop_editor.xml` deleted)** (`#04`, `#15`, `#18`)
  - Crop editor migrated to `DocumentCropEditorComposeDialog.kt` w/ `#15` `TL`/`TR`/`BR`/`BL` corner selector + `48dp` nudge controls + `Auto bounds`/`Revert`/`Full image` (`UNIT TEST VERIFIED`).
  - Full Document Scanner workspace migrated to Compose (`DocumentScannerUiState.kt`, `DocumentScannerComposeScreen.kt`, `DocumentScannerCameraScreen.kt`) keeping CameraX `PreviewView` (`FIT_CENTER` 4:3 FOV), `DocumentQuadOverlayView`, and `ScannerPagePreviewLoader` `ImageView` inside `AndroidView`, with `HorizontalFloatingToolbar` + vibrant Camera FAB, animated hold-to-compare `"Before"` pill, spring-animated thumbnail strip w/ `SoftBurst` `+ Add` badge, collapsible `Fine tuning` (6 `Slider(state)` controls) & `Watermark`, connected zoom `ToggleButton`s, animated focus ring, and morphing `Circle <-> Cookie9Sided` shutter button (`UNIT TEST VERIFIED`; live camera/device check pending reconnect).
  - Final-page deletion confirmation added in `12b08b15` (recoverable Undo snackbar remains optional follow-up).
- [x] **W5.2 — `ImageQualityComposeScreen.kt` (`layout_image_quality.xml` deleted)** (`#10`, `#18`)
  - Unclipped `ContentScale.Fit` preview, floating Share Report `FloatingActionButton` (never clips heading), `SegmentedListItem` diagnostics w/ honest `"—"` & resolution disclosure, distinct `Photos`/`Files` buttons + `SharedSourcePickerSheet`, `>= 840dp` 2-pane (`UNIT TEST VERIFIED`).
- [x] **W5.3 — `ProvenanceController.kt` (`layout_provenance.xml`, 15 lines — already Compose host) (`#19`)**
  - `SOURCE VERIFIED`: `ProvenanceController.kt` already renders a full M3 Expressive Compose screen inside the 15-line `layout_provenance.xml` wrapper with honest copy (`"Bitstream SHA-256 Computed"`, `"Standalone Artifact (Not Inspected for Signatures)"`, `"Manifest Signature Valid (App-Pinned Key)"`). XML host shell stays until W7.
- [x] **W5.4 — `MarkdownViewerComposeScreen.kt` (`layout_markdown_viewer.xml`, `dialog_markdown_toc.xml`, `item_markdown_toc.xml` deleted)**
  - Hardened offline `WebView` mounted in persistent `AndroidView` `FrameLayout` (kept hot across `Preview`/`Write` toggles), connected `ToggleButton`s, collapsible search bar, Compose monospace editor w/ `TextFieldValue` selection preservation, `DropdownMenu`, error recovery view, and Compose TOC `ModalBottomSheet` (`UNIT TEST VERIFIED`).
- [x] **W5.5 — `SharedSourcePickerComposeSheet.kt` (`sheet_shared_source_picker.xml` deleted)** (`#10`)
  - Pure M3 Expressive Compose UI hosted in `BottomSheetDialogFragment` (preserving `FragmentResult`, `Mode`, `MediaType`, `SourceType` APIs & distinct `Photos`/`Files`/`Camera` callbacks; adaptive vertical stack on `<312dp` / `fontScale >= 1.35f`) (`UNIT TEST VERIFIED`).
- [x] **W5.6 — Retire `layout_tool_workflow.xml` (1,155 lines)** *(`UNIT TEST VERIFIED`)*
  - Deleted `layout_tool_workflow.xml` (1,155 lines) and `ActivityMainBindingExtensions.kt` (208 lines); removed dead `toolbarTool`, `cardCleanerActionDock`, and `bottomActionDock` from `activity_main.xml`.
  - Converted `ConsoleLogController` to a thread-safe 64 KB in-memory buffer (zero View refs), reduced `ToolSessionManager` from `1,210` to `485` pure-Compose-state lines, stripped dead XML writes from `ToolExecutionController`, `MainActivity`, `MainShellUiBinder`, `MainNavigationController`, `PredictiveBackCoordinator`, `WorkspaceSurfaceRenderer`, `ShellThemeStyler`, and `VfFeedback`.
  - Fixed two real bugs uncovered during cleanup: `MainActivityStateCoordinator` restoring `ScreenState.TOOL` onto hidden XML instead of Compose, and `ToolTargetSelectionCoordinator` writing folder indexing/partial-index status and auto-format to hidden XML instead of Compose (`targetDetailsOverride` + `formatOptionIndex`).

**Exit gate:** Zero Document Scanner / Quality / Provenance / Markdown / Shared Picker / Tool Workflow XML layouts remain.

---

### Wave 6 · Heavy Media & AI Studios → Compose

**Goal:** Migrate the 5 remaining studios and their 17 dialogs/cards to Compose while keeping FFmpeg, NCNN, Media3, OpenCV, and bitmap pipelines untouched.

- [x] **W6.1 — `ImageStudioComposeScreen.kt` (`layout_image_studio.xml`, 1,353 lines + 8 dialogs deleted)** *(`UNIT TEST VERIFIED` + empty-state `DEVICE VERIFIED` on `CPH2767` API 37)*
  - Added `ImageStudioUiState.kt`, `ImageStudioComposeScreen.kt`, `ImageStudioGeometryDialogs.kt`, `ImageStudioEffectsDialogs.kt` (`fc61a052`, blur-brush bitmap leak guard `2a0d2659`).
  - Fixed watermark overwriting `tvImgSummaryCrop` via independent `buildImageEditSummaryItems` chips, separated `Reset view` vs `Reset edits` without wiping format/quality (`#10`), kept `CropOverlayView` & `BlurBrushCanvasView` inside `AndroidView` with non-gesture controls (`#15`), `>=840dp` 2-pane, `ComponentDialog` + `attachVeilFrameDialogOwners`. `review_design.py` returned `Counts {}`.
- [x] **W6.2 — `VideoStudioComposeScreen.kt` (`layout_video_studio.xml`, 1,719 lines + 7 dialogs + `VideoPresetDialogHelper.kt` deleted)** *(`UNIT TEST VERIFIED` + empty-state `DEVICE VERIFIED` on `CPH2767` API 37)*
  - Added `VideoStudioUiState.kt`, `VideoStudioComposeScreen.kt`, `VideoStudioDialogsCompose.kt` (`bcd1ed17`).
  - Added `VideoPlayerController.attachTextureView(TextureView?)`, kept Media3 `TextureView` & `PlayerView` inside `AndroidView` (`PredictiveBackNavigationRegressionTest` verifies `hasUnsafeCompositingSurface` still catches it inside Compose!), shared `VideoTrimDialogContent` with `MotionLabController`, fixed speed/orientation summary collision via independent chips, wired `Start` preview reset (`#10`), `>=840dp` 2-pane. `review_design.py` returned `Counts {}`.
- [x] **W6.3 — `ImageUpscalerComposeScreen.kt` (`layout_image_upscaler.xml`, 708 lines)** *(`UNIT TEST VERIFIED` + empty-state `DEVICE VERIFIED` on `CPH2767` API 37)*
  - Deleted `layout_image_upscaler.xml` (708 lines), `dialog_upscale_model_manager.xml` (165 lines), `dialog_upscale_model_selector.xml` (74 lines), and `item_upscale_model_card.xml` (95 lines).
  - Added `ImageUpscalerUiState.kt`, `ImageUpscalerComposeScreen.kt`, and `UpscaleModelDialogsCompose.kt` (single-window `ComponentDialog` + `attachVeilFrameDialogOwners`), preserving `SourceAccess` streaming, `ResourceLeases`, `ThermalGovernor`, `UpscaleForegroundService`, `PendingPublication`, atomic share staging, and `ModelRequiredComposeDialog`.
  - Features `VfMorphingIconBadge` hero empty state, `AnimatedContent`, `>=840dp` 2-pane, `ContentScale.Fit` safe-bitmap preview, connected `ToggleButton` scales, `LinearWavyProgressIndicator` strictly above primary action (`Save` sole primary once result ready), collapsible `Advanced settings & model` + `Performance diagnostics`, and `VfStatusBadge` semantics. `review_design.py` returned `Counts {}`.
- [x] **W6.4 — `BackgroundRemoverComposeScreen.kt` (`layout_background_remover.xml`, 820 lines)** *(`UNIT TEST VERIFIED` + empty-state `DEVICE VERIFIED` on `CPH2767` API 37; `NcnnMattingContractTest` + `OriginalResolutionCutoutDeviceTest` green)*
  - Follow-up fix: Save dialog now offers **Standard (`W×H`)** vs **Original (`W×H`)** with honest PNG-vs-JPEG size disclosure; 3-dot item labeled `"Export original resolution (W×H)"`; **Hybrid** now passes `allowModelRouting = (mode == RembgMode.HYBRID)`, returns `RembgMattingSummary` (actual model(s), human/object counts, RoI count, detector fallback), and updates badges truthfully (`"Hybrid (Auto)"` / `"U²-Net-P only"` / actual run summary).
  - Real-photo PNG benchmark (`IMG20260413171747.jpg`, `3072×4096`, `4,712,068 B`): original `0..2` filter heuristic at Deflater level 6 (`11,593,420 B` opaque / `5,709,657 B` 60%-transparent cutout) outperformed `0..4` Average/Paeth (`12,087,617 B` / `5,822,968 B`) in both size and speed; kept `0..2` level 6.
  - Deleted `layout_background_remover.xml` (820 lines) and `dialog_rembg_model_manager.xml` (487 lines).
  - Added `BackgroundRemoverUiState.kt`, `BackgroundRemoverComposeScreen.kt`, and `RembgModelManagerComposeDialog.kt` (`ComponentDialog` + `attachVeilFrameDialogOwners`, single-window dim scrim, truthful `RembgModel.sizeMbFormatted` replacing stale hardcoded `197 MB` / `13.5 MB` XML labels).
  - Wrapped `BeforeAfterSplitView` & `RefineBrushCanvasView` inside `AndroidView` with `#15` non-gesture controls (`Original` / `50/50` / `Cutout` + `Reset zoom`; `Erase` / `Restore` + `Undo` / `Redo` / `Reset zoom` + `Slider(state)` brush size + `Cancel` / `Apply`), `>=840dp` 2-pane, `VfMorphingIconBadge` hero, `LinearWavyProgressIndicator` overlay, and `DropdownMenu` actions. `review_design.py` returned `Counts {}`.
- [x] **W6.5 — `MotionLabComposeScreen.kt` (`layout_motion_lab.xml`, 391 lines)** *(`UNIT TEST VERIFIED`; live device check pending reconnect)*
  - Deleted `layout_motion_lab.xml`, `dialog_motion_long_video_warning.xml`, `dialog_motion_model_selector.xml`, `item_motion_model_card.xml` (`dialog_video_trim.xml` stays until `W6.2`).
  - Added `MotionLabComposeScreen.kt` (progress strictly above dual `Interpolate`/`Cancel` CTA, `LinearWavyProgressIndicator`, connected `ToggleButton` method & dynamic rate selectors, Result card w/ `Discard`/`Save video`, `>=840dp` 2-pane) and `MotionModelSelectorComposeDialog.kt` (`ModalBottomSheet` + `"Do not show again"` checkbox dialog).
  - Fixed standalone `Dialog` → `ComponentDialog` + `attachVeilFrameDialogOwners(...)` in `VeilFrameExpressiveTheme.kt` for `MotionLabDialogs`, `MotionModelSelectorDialog`, and `DocumentCropEditorComposeDialog` (eliminates `ViewTreeLifecycleOwner not found` crash on attach). Cleared `FLAG_DIM_BEHIND` on `MotionModelSelectorDialog` so `ModalBottomSheet` renders a single scrim (`DEVICE VERIFIED` on `CPH2767` API 37 — zero double-dimming).
  - Marked `WorkspaceRoute.MOTION_LAB` as `WorkspaceStatus.STABLE` (removed `"Experimental"` badge on Tools catalogue; `DEVICE VERIFIED` on `CPH2767`). Note: minor pre-existing copy quirk in `MotionModelSelectorSheet` marks `RIFE v4.25` as `"Active"` before any model is downloaded.

**Exit gate:** Zero studio/editor XML layouts remain; all media/AI pipelines verified end-to-end on real photo/video inputs on `CPH2767`.

---

### Wave 7 · Final Dialogs, XML/View Cleanup, i18n, A11y & Full Acceptance Matrix

- [x] **W7.1 — Remaining dialogs → Compose** *(`UNIT TEST VERIFIED`)*
  - Migrated `M3ExpressiveProgressDialog.kt` to `ComponentDialog` + `attachVeilFrameDialogOwners` + `CircularWavyProgressIndicator` (monotonic guard, ETA, single-dispatch cancel) and deleted `dialog_m3_expressive_progress.xml` (`63506b27`).
  - Confirmed zero code/`R.layout` refs and deleted `dialog_model_required.xml`, `dialog_ocr_model_manager.xml`, and `dialog_ocr_pack_required.xml`.
- [x] **W7.2 — XML, View & theme cleanup + ADR 0009** *(`CODE VERIFIED` + `UNIT TEST VERIFIED`)*
  - Deleted `layout_provenance.xml` and `layout_qr_studio.xml`; unified QR Studio onto 1 `composeQrStudio` `ComposeView` (keeping `QrStudioScannerCoordinator.kt` with `@Composable ScannerContent()` for `ArchitectureModularizationTest`) and Provenance onto `composeProvenance` (`63506b27`).
  - **76 / 77 XML layouts deleted**; retained thin `activity_main.xml` (424 lines) as the `CoordinatorLayout` navigation/predictive-back host shell.
  - Authored [ADR 0009](../../docs/adr/0009-jetpack-compose-m3-expressive-architecture.md) and updated `docs/adr/README.md`.
- [ ] **W7.3 — Localization & pseudolocale pass (`#13`)**
  - Verify zero stray inline English strings across `ui/compose/`.
  - Test Bengali filenames, Arabic mixed-direction RTL text, long German-style labels, pseudolocales (`en-XA`, `ar-XB`), and extension-preserving ellipsis.
- [~] **W7.4 — Static audits, lint & clean unit/UI tests** *(`UNIT TEST VERIFIED`; device UI/instrumentation tests pending reconnect)*
  - `review_design.py` across all `53` Compose files: `Counts {'empty-action': 2, 'parallel-actions': 1, 'gradient': 4}` — all 7 leads manually inspected and benign (disabled display rows, distinct `.docx`/`.xlsx`/`.pdf` exports, RGBA color-picker gradients).
  - `:app:lintDebug` passed: **0 errors**, **1,875 warnings** (`1,649` `UnusedResources` from deleted XML layouts, `84` `UseKtx`, `72` `SetTextI18n`; only `4` `UseKtx` hints in `W6.1`/`W6.2`/`W7` files).
  - `clean :app:testDebugUnitTest` passed: **311 suites, 2,342 tests, 0 failures, 0 errors, 2 skipped** (`MotionLabSequenceVerifierTest.sequenceCannotSubstituteSymlinkForOwnedFrame` Windows symlink privilege; `DocumentScannerFixesTest.denoiseHandlesFourChannelBgraAndReducesNoise` OpenCV native on JVM).
  - **QR Studio Dither update**: Renamed user-facing `"Image Resample"` → `"Dither"` (`strings.xml`, `QrStyleRegistry`, `QrStudioContentTab`, `QrStudioConfigTabs`; internal enum `QrStyle.IMAGE_RESAMPLE` retained). Added **Coloured dither** (`ResampleStyle.coloredDither`) using clean-room BT.601 luminance-bounded dark dots (`≤80/255`) and 15%-source / 85%-background light dots inside shared `QrGeometryIr` (Canvas + SVG + animated frames), informed by REA inspection of `hqrc.android.app` v3.4 (`ev_77579c67ec7db3f6b3748eddd0b1a4f5231d082a2f5faedf85119a096ef02e79`). `UNIT TEST VERIFIED` + `DECODE VERIFIED` (ZXing JVM for both `FLOYD_STEINBERG` and `STOCHASTIC_EF`) + UI `DEVICE VERIFIED` on `CPH2767`.
  - **Connected ARM64 checks (`CPH2767`, API 37, `arm64-v8a`)**: `32 / 34` passed across 8 suites (`OriginalResolutionCutoutDeviceTest`, `NcnnMattingContractTest`, `CanvasVsSvgPixelDifferentialTest`, `LibraryComposeDeviceTest`, `PredictiveBackDeviceTest`, `ImageStudioExifAndStripDeviceTest`, `StreamingJpegDeviceTest` all green; zero `AndroidRuntime:E` / JNI crashes). The 2 failures are in `QuickFileIntakeOnDeviceTest` (`expected:<VIDEO/PHOTO> but was:<OTHER>` — test calls `awaitState` with `Thread.sleep` inside `scenario.onActivity`, blocking the main thread).
  - **Post-edit unit test run**: Full suite compiled cleanly after `clean` (`2,348` tests, `2` badge-text failures in `BackgroundRemoverControllerTest`, `2` skipped); after updating those 2 assertions to `"Hybrid (Auto)"` / `"U²-Net-P only"`, `BackgroundRemoverControllerTest` passed `5 / 5`. (Full suite not re-run a second time after the 2-line test assertion edit.)
  - **Untested / open**: Live in-app photo/video exports across RemBG, Coloured Dither, Image/Video Studios, `320dp`/landscape/`200%` font/RTL matrix (`W7.3`, `W7.5`), and demo recordings (`W7.6`).
- [ ] **W7.5 — Physical device & window matrix**
  - API 33–34 (insets, gesture + 3-button nav, pickers, background/restore)
  - API 35 (edge-to-edge, landscape cutout, dock + IME, system icon contrast)
  - API 36 (both Back edges, gesture reversal at low/high progress, Settings dismissal, dirty editor, nested PDF tool, split screen)
  - API 37 (current `targetSdk 36` compat; resize, rotate, unfold, caption bar)
  - Windows: `320dp`, `360dp`, short landscape, `599/600dp` rail boundary, `840+dp` dual-pane
  - Input & accessibility: `100/130/200%` font scale, TalkBack focus order & adjustable controls, hardware keyboard, RTL, `animator_duration_scale = 0`
  - Themes & content: Light, Dark, OLED, 2 contrasting dynamic wallpapers, all bundled fonts, long filenames, `0 / 1 / 100+` items, real large media, failed exports, slow SAF provider (`pick A → pick B → clear`).
- [ ] **W7.6 — PR #47 demo recordings**
  - `pick → clean → change options → save`
  - `PDF search → operation → cancelled Back`
  - `two removals → undo`
  - `Wi-Fi QR → edit with keyboard → export`

---

## Complete 77-Layout XML Disposition Inventory

Every file in `android/app/src/main/res/layout/` accounted for (`1 + 32 + 13 + 27 + 2 + 2 = 77`):

### Shell (1)
| XML File | Lines | Disposition | Wave | Status |
|---|---:|---|---|---|
| `activity_main.xml` | 424 | Retained thin `CoordinatorLayout` host shell for `MainNavigationController` + `PredictiveBackCoordinator` (see ADR 0009) | W2 / W7 | `[~]` |

### Top-Level & Workspace Layouts (27)
| XML File | Lines | Disposition | Wave | Status |
|---|---:|---|---|---|
| `layout_home_dashboard.xml` | 595 | Migrate → `HomeComposeScreen.kt` | W2 | `[x]` |
| `layout_tools_catalogue.xml` | 622 | Migrate → `ToolsComposeScreen.kt` | W2 | `[x]` |
| `layout_library.xml` | 13 | Migrate → `LibraryComposeScreen.kt` | W2 | `[x]` |
| `layout_library_header.xml` | 132 | Migrate → `LibraryComposeScreen.kt` | W2 | `[x]` |
| `layout_settings_panel.xml` | 938 | Verify unused (`SettingsComposeScreen.kt` live) → Delete | W2 | `[x]` |
| `layout_qr_studio.xml` | 45 | Deleted; unified onto single `composeQrStudio` `ComposeView` (`63506b27`) | W3 / W7 | `[x]` |
| `layout_qr_scan_content.xml` | 366 | Migrate → `QrScannerComposeScreen.kt` (`PreviewView` in `AndroidView`) | W3 | `[x]` |
| `layout_qr_generate_content.xml` | 4,628 | **Delete (dead)** after extracting any remaining `R.id.chip_preset_*` IDs | W0 | `[x]` |
| `layout_pdf_studio.xml` | 719 | Migrate → `PdfStudioComposeScreen.kt` | W4 | `[x]` |
| `layout_pdf_quick_tool.xml` | 1,768 | Migrate → split `PdfQuickToolComposeScreen.kt` + merge/reorder subfiles | W4 | `[x]` |
| `layout_pdf_extract_pages.xml` | 437 | Migrate → `PdfExtractPagesComposeScreen.kt` | W4 | `[x]` |
| `layout_pdf_extract_text.xml` | 529 | Migrate → `PdfExtractTextComposeScreen.kt` | W4 | `[x]` |
| `layout_pdf_flatten.xml` | 289 | Migrate → `PdfFlattenComposeScreen.kt` | W4 | `[x]` |
| `layout_pdf_imposition.xml` | 430 | Migrate → `PdfImpositionComposeScreen.kt` | W4 | `[x]` |
| `layout_pdf_signature.xml` | 432 | Migrate → `PdfSignatureComposeScreen.kt` | W4 | `[x]` |
| `layout_pdf_unlock.xml` | 368 | Migrate → `PdfUnlockComposeScreen.kt` | W4 | `[x]` |
| `layout_pdf_watermark.xml` | 456 | Migrate → `PdfWatermarkComposeScreen.kt` | W4 | `[x]` |
| `layout_document_scanner.xml` | 947 | Migrate → `DocumentScannerComposeScreen.kt` + `DocumentScannerCameraScreen.kt` | W5 | `[x]` |
| `layout_image_quality.xml` | 260 | Migrate → `ImageQualityComposeScreen.kt` | W5 | `[x]` |
| `layout_provenance.xml` | 15 | Deleted; replaced by direct `composeProvenance` `ComposeView` (`63506b27`) | W5 / W7 | `[x]` |
| `layout_markdown_viewer.xml` | 354 | Migrate → `MarkdownViewerComposeScreen.kt` (`WebView` in `AndroidView`) | W5 | `[x]` |
| `layout_tool_workflow.xml` | 1,155 | Verify replaced by `MediaCleanerComposeScreen.kt` → Delete | W5 | `[x]` |
| `layout_image_studio.xml` | 1,353 | Deleted → `ImageStudioComposeScreen.kt` (`fc61a052`) | W6 | `[x]` |
| `layout_video_studio.xml` | 1,719 | Deleted → `VideoStudioComposeScreen.kt` (`bcd1ed17`) | W6 | `[x]` |
| `layout_image_upscaler.xml` | 708 | Migrate → `ImageUpscalerComposeScreen.kt` | W6 | `[x]` |
| `layout_background_remover.xml` | 820 | Migrate → `BackgroundRemoverComposeScreen.kt` (split/brush in `AndroidView`) | W6 | `[x]` |
| `layout_motion_lab.xml` | 391 | Migrate → `MotionLabComposeScreen.kt` | W6 | `[x]` |

### Dialogs (32)
| XML File | Lines | Disposition | Wave | Status |
|---|---:|---|---|---|
| `dialog_qr_color_picker.xml` | 408 | Migrate → `QrColorPickerComposeDialog.kt` | W3 | `[x]` |
| `dialog_pdf_cert_details.xml` | 190 | Migrate → `PdfComposeDialogs.kt` | W4 | `[x]` |
| `dialog_pdf_page_preview.xml` | 82 | Migrate → `PdfComposeDialogs.kt` | W4 | `[x]` |
| `dialog_pdf_password.xml` | 139 | Migrate → `PdfComposeDialogs.kt` (masked password) | W4 | `[x]` |
| `dialog_pdf_quick_tool_picker.xml` | 77 | Migrate → `PdfComposeDialogs.kt` (`ModalBottomSheet`) | W4 | `[x]` |
| `dialog_pdf_trust_manager.xml` | 143 | Migrate → `PdfComposeDialogs.kt` | W4 | `[x]` |
| `dialog_document_crop_editor.xml` | 100 | Migrate → `DocumentCropEditorComposeDialog.kt` (`InteractiveDocumentCropView` in `AndroidView` + nudge) | W5 | `[x]` |
| `dialog_markdown_toc.xml` | 61 | Migrate → Compose `ModalBottomSheet` | W5 | `[x]` |
| `dialog_crop.xml` | 222 | Deleted → `ImageStudioGeometryDialogs.kt` (`fc61a052`) | W6 | `[x]` |
| `dialog_rotate.xml` | 245 | Deleted → `ImageStudioGeometryDialogs.kt` (`fc61a052`) | W6 | `[x]` |
| `dialog_resize.xml` | 234 | Deleted → `ImageStudioGeometryDialogs.kt` (`fc61a052`) | W6 | `[x]` |
| `dialog_color_filter.xml` | 240 | Deleted → `ImageStudioEffectsDialogs.kt` (`fc61a052`) | W6 | `[x]` |
| `dialog_image_blur.xml` | 308 | Deleted → `ImageStudioEffectsDialogs.kt` (`fc61a052`) | W6 | `[x]` |
| `dialog_blur_brush_canvas.xml` | 165 | Deleted → `ImageStudioEffectsDialogs.kt` (`BlurBrushCanvasView` in `AndroidView`, `fc61a052`) | W6 | `[x]` |
| `dialog_exif.xml` | 218 | Deleted → `ImageStudioEffectsDialogs.kt` (`fc61a052`) | W6 | `[x]` |
| `dialog_text_watermark.xml` | 633 | Deleted → `ImageStudioEffectsDialogs.kt` (`fc61a052`) | W6 | `[x]` |
| `dialog_video_trim.xml` | 332 | Deleted → `VideoTrimDialogContent` shared w/ `MotionLabController` (`bcd1ed17`) | W6 | `[x]` |
| `dialog_video_scale.xml` | 172 | Deleted → `VideoStudioDialogsCompose.kt` (`bcd1ed17`) | W6 | `[x]` |
| `dialog_video_aspect.xml` | 302 | Deleted → `VideoStudioDialogsCompose.kt` (`bcd1ed17`) | W6 | `[x]` |
| `dialog_video_audio.xml` | 233 | Deleted → `VideoStudioDialogsCompose.kt` (`bcd1ed17`) | W6 | `[x]` |
| `dialog_video_color.xml` | 332 | Deleted → `VideoStudioDialogsCompose.kt` (`bcd1ed17`) | W6 | `[x]` |
| `dialog_video_speed.xml` | 171 | Deleted → `VideoStudioDialogsCompose.kt` (`bcd1ed17`) | W6 | `[x]` |
| `dialog_video_preset.xml` | 372 | Deleted unused XML + `VideoPresetDialogHelper.kt` (`bcd1ed17`) | W6 | `[x]` |
| `dialog_upscale_model_manager.xml` | 165 | Migrate → Compose dialog/sheet | W6 | `[x]` |
| `dialog_upscale_model_selector.xml` | 74 | Migrate → Compose dialog/sheet | W6 | `[x]` |
| `dialog_rembg_model_manager.xml` | 487 | Migrate → Compose dialog/sheet | W6 | `[x]` |
| `dialog_motion_long_video_warning.xml` | 29 | Migrate → Compose `AlertDialog` | W6 | `[x]` |
| `dialog_motion_model_selector.xml` | 138 | Migrate → Compose dialog/sheet | W6 | `[x]` |
| `dialog_m3_expressive_progress.xml` | 111 | Deleted → `M3ExpressiveProgressDialog.kt` (`ComponentDialog` + `CircularWavyProgressIndicator`, `63506b27`) | W7 | `[x]` |
| `dialog_model_required.xml` | 108 | Deleted (dead; superseded by `ModelRequiredComposeDialog.kt`, `63506b27`) | W7 | `[x]` |
| `dialog_ocr_model_manager.xml` | 98 | Deleted (dead; zero code or `R.layout` references, `63506b27`) | W7 | `[x]` |
| `dialog_ocr_pack_required.xml` | 154 | Deleted (dead; zero code or `R.layout` references, `63506b27`) | W7 | `[x]` |

### Items (13), Sheets (2), Content Views (2)
| XML File | Lines | Disposition | Wave | Status |
|---|---:|---|---|---|
| `item_qr_spinner_dropdown.xml` | 17 | **Delete (dead)** | W0 | `[x]` |
| `item_qr_spinner_selected.xml` | 15 | **Delete (dead)** | W0 | `[x]` |
| `item_library_heading.xml` | 13 | Replace by Compose `LazyColumn` sticky/section header | W2 | `[x]` |
| `item_library_row.xml` | 75 | Replace by Compose `SegmentedListItem` row | W2 | `[x]` |
| `view_catalogue_card_content.xml` | 54 | Deleted with `layout_pdf_studio.xml` (`CatalogueCardContent.kt` removed) | W4 | `[x]` |
| `view_catalogue_featured_content.xml` | 41 | Deleted with `layout_pdf_studio.xml` (`CatalogueCardContent.kt` removed) | W4 | `[x]` |
| `item_pdf_merge_file.xml` | 151 | Replaced by Compose rows and bounded lazy grids in `PdfQuickToolGrids.kt` | W4 / W7 | `[x]` |
| `item_pdf_merge_page.xml` | 90 | Replaced by Compose rows and bounded lazy grids in `PdfQuickToolGrids.kt` | W4 / W7 | `[x]` |
| `item_pdf_page_thumbnail.xml` | 162 | Replaced by Compose rows and bounded lazy grids in `PdfQuickToolGrids.kt` | W4 / W7 | `[x]` |
| `item_pdf_quick_tool_option.xml` | 69 | Replaced by `SegmentedListItem` in `PdfComposeDialogs.kt` | W4 | `[x]` |
| `item_pdf_signature_card.xml` | 109 | Replaced by `SegmentedListItem` in `PdfSignatureComposeScreen.kt` | W4 | `[x]` |
| `item_pdf_trust_entry.xml` | 58 | Replaced by `SegmentedListItem` in `PdfComposeDialogs.kt` | W4 | `[x]` |
| `sheet_document_export.xml` | 489 | Migrate → `DocumentExportComposeSheet.kt` | W4 | `[x]` |
| `item_markdown_toc.xml` | 20 | Replace by Compose `ListItem` | W5 | `[x]` |
| `sheet_shared_source_picker.xml` | 167 | Migrate → `SharedSourcePickerComposeSheet.kt` | W5 | `[x]` |
| `item_upscale_model_card.xml` | 95 | Replace by Compose model card/row | W6 | `[x]` |
| `item_motion_model_card.xml` | 164 | Replace by Compose model card/row | W6 | `[x]` |

---

## Live Session & Verification Log

| Date | Commit / Wave | Summary | Verified Evidence |
|---|---|---|---|
| 2026-12-22 | Tracker created (`d0354a89`) | Full M3 Expressive Compose migration & audit remediation tracker created from `scratch/VeilFrame-PR47-UI-UX-Audit-d0354a89.md` | `SOURCE VERIFIED` (77 XML layouts, 9 Compose files, `material3:1.5.0-beta02`, Gradle/font inventory verified in repo) |
| 2026-12-22 | Wave 0 + Wave 1 batch | CI `pluginManagement` mirror + `gradle-config-check`; Compose UI test deps; semantic status tokens + `VeilFrameContrastTest`; `VfExpressivePrimitives.kt`; `ToolOperationRegistry.kt` + `ToolOperationRegistryTest`; deleted 3 dead QR XMLs (`77 → 74` layouts, `4,660` lines); revision-bound Cleaner/Bundle pipeline + honest labels/planned vs applied copy; QR masked Wi-Fi password + credential notice; safe QR `Reset appearance` vs `Clear draft` dialog; QR `draftRevision`/`exportedRevision` | `UNIT TEST VERIFIED` (`274/274` targeted tests green across `ui.*`, `navigation.*`, `tools.*`, `qr.ui.*`, `qr.validation.*`); `:app:assembleDebug` green & installed on `CPH2767` (screen locked/dozing — live UI inspection pending unlock; remote CI pending push) |
| 2026-12-22 | Wave 2 batch | Migrated Home (`HomeComposeScreen` + `HomeIntakeStateHelpers` async IO token gate + persistent intake + `Remove location data` + rounded-rect tiles + `Cookie9Sided` icon badge + Medium 56dp primary CTA), Tools (`ToolsComposeScreen` + `ToolOperationDispatcher` + state-based `SearchBar` with `ic_close` clear + `SegmentedListItem` results + tonal icon grid), Library (`LibraryComposeScreen` + `LibraryStateHelpers` durable 6s Undo decoupled from Snackbar + `Scans`/`Documents` chips + `LoadingIndicator` preventing bottom-spacer scroll jump + `SoftBurst` inspection `ModalBottomSheet` / 340dp side pane + 48dp Share/Delete), and Settings polish (`FlowRow`, `Unlimited`, 48dp swatches/buttons). Retired 7 XMLs (`layout_home_dashboard`, `layout_tools_catalogue`, `layout_library`, `layout_library_header`, `item_library_heading`, `item_library_row`, `layout_settings_panel`) + `ToolsCatalogueCoordinator` + `LibraryRowsAdapter` (`74 → 67` layouts; `view_catalogue_*` retained for `layout_pdf_studio.xml` until W4). Device inspection caught & fixed `appbar_scrolling_view_behavior` overlap, oval Home buttons, 2-line Tools search placeholder, truncated Library dates, trash-can `ic_action_clear` in SearchBar, and initial Library `bottom_spacer` scroll jump. | `UNIT TEST VERIFIED` (`788/789` then `76/76` re-run after `CatalogueCardContentTest` title fix, 0 failures/errors/skipped) + `DEVICE VERIFIED` on `CPH2767` OLED (`w2c_home`, `w2d_tools_word`, `w2d_library_sheet`, `w2f_library_fresh`, `w2b_settings`, 0 fatal/AndroidRuntime errors; `320dp`/landscape/200% font/tablet/API matrix & remote CI pending) |
| 2026-12-22 | Settings dynamic groups + Wave 3 QR batch | Added `ResponsiveConnectedToggleGroup` in `SettingsComposeScreen.kt` (full-width weighted `Row` when space allows & `fontScale < 1.25f`, centered `FlowRow` fallback otherwise; `"Unlimited"` weighted `1.45f`). Completed Wave 3 QR Compose code: `QrStudioComposeScreen.kt` adaptive layout (`>=840dp` 2-pane, `<340dp` narrow, short landscape/IME ultra-compact hero, visible quick `Export` pill, `remember(sessionEpoch)` per-tab `ScrollState` map, `LocalLifecycleOwner` + `isVisible` + `ANIMATOR_DURATION_SCALE` animated loop guard w/ Play/Pause toggle); `QrColorPickerComposeDialog.kt` (`SliderState(..., trackRange = ...)`, 48dp slider height & preset swatches, alpha checkerboard, hex field, pure-ARGB `calculateWcagContrast` + `formatHex`, `PdfQuickToolController` direct overrides); `QrScannerComposeScreen.kt` (`PreviewView` + `QrScanOverlayView` in `AndroidView`, 48dp torch/zoom/gallery, permission/error states, masked Wi-Fi password toggle). Fixed `QrStudioUiState` → `QrStudioViewModel.UiState` and JVM `Color` stub in `calculateWcagContrast`. Deleted `dialog_qr_color_picker.xml` and `layout_qr_scan_content.xml` (`67 → 65` layouts; `layout_qr_studio.xml` stays minimal 3-`ComposeView` host until W7). Zero stale XML refs, zero compiler warnings in edited files. | `UNIT TEST VERIFIED` (`31` suites, `177` tests, `0` failures, `0` errors, `0` skipped across `ui.*`, `qr.ui.*`, `qr.validation.*`); `:app:assembleDebug` built & installed cleanly on `CPH2767` with zero `AndroidRuntime:E`/fatal launch errors. Live visual/CameraX/adaptive inspection **NOT VERIFIED** — device screen locked (`mDreamingLockscreen=true`) before capture; full suite/CI pending. |
| 2026-12-22 | Wave 4 PDF Suite batch | Migrated PDF Studio Hub (`PdfStudioComposeScreen.kt`, consuming `ToolOperationRegistry.pdfOperations` 1:1), 5 shared PDF dialogs (`PdfComposeDialogs.kt`: masked password, 16-tool `ModalBottomSheet` picker, page preview, X.509 cert details, live-refresh trust store), Document Scanner export sheet (`DocumentExportComposeSheet.kt`), shared `PdfWorkspaceChrome.kt`, all 7 dedicated PDF screens (`PdfUnlock`, `PdfFlatten`, `PdfWatermark`, `PdfSignature`, `PdfExtractPages`, `PdfImposition`, `PdfExtractText`), and all 14 PDF Quick Tool modes (`PdfQuickToolUiState.kt`, `PdfQuickToolGrids.kt`, `PdfQuickToolOptions.kt`, `PdfQuickToolComposeScreen.kt`, `>= 48dp` Up/Down/Move/Remove/Preview controls; `SignaturePadView` & `PdfSignCanvasView` in `AndroidView`). Replaced all 9 `stubPdf*` ViewStubs in `activity_main.xml` with direct `<ComposeView>` hosts in `WorkspaceHost.kt`; `PdfQuickToolController.kt` reduced `2,022 → 1,258` lines. Deleted 20 XML layouts (`65 → 45`; 3 `item_pdf_*` adapter XMLs have zero runtime callers, kept only for legacy adapter tests until W7) plus `CatalogueCardContent.kt` and `catalogue_content_attrs.xml`. Updated `ArchitectureModularizationTest.kt`, `CatalogueCardContentTest.kt`, and `QuickFileIntakeTest.kt`. Compose files now `30` (all `< 711` lines). | `UNIT TEST VERIFIED` (`112` suites, `752` tests, `0` failures, `0` errors, `0` skipped across `ui.*`, `pdf.*`, `navigation.*`); `:app:assembleDebug` built (`BUILD SUCCESSFUL in 10m 6s`, zero Compose deprecation warnings; 1 pre-existing `Bitmap.CompressFormat.WEBP` warning in `PdfExtractPagesController.kt:187`) and installed cleanly on `CPH2767` with zero `AndroidRuntime:E`/fatal launch errors. Live visual/interactive PDF inspection **NOT VERIFIED** (`mWakefulness=Dozing`, `mDreamingLockscreen=true`); full suite/CI pending. |
| 2026-12-22 | Live OLED device pass + 3 visual polish fixes | Verified live on unlocked `CPH2767` OLED: Home, Settings dynamic full-width `Appearance`/`Font`/`Cache limit` groups, Wave 3 QR Studio (`Design` + `Preview scanned` + visible `Export` pill, `Colors`, Compose Color Picker `21.00:1`, CameraX `Scanner` w/ low-light torch hint + `1×/2×/3×` + gallery pill, Back from Scanner → `Colors`, dirty-draft Back dialog), Wave 4 PDF Studio Hub (`SegmentedListItem` groups, `"Word"` search returning only `PDF / Image to Word` & `Word / Excel to PDF`), `Unlock PDF`, and `Watermark Studio`. Caught & fixed 3 visual defects: (1) double `statusBarTop`/`navBarBottom` padding via `WindowInsets(0)` on `Scaffold` + `TopAppBar` in `PdfStudioComposeScreen.kt` & `PdfWorkspaceChrome.kt`; (2) left-aligned `PdfEmptyPickerState` title/body → `TextAlign.Center`; (3) dimless transparent dialog window & scrolled-off `Cancel`/`Apply` → `FLAG_DIM_BEHIND` (`0.6f`) in `QrColorPickerDialog.kt` & `PdfComposeDialogs.kt` + pinned footer row in `QrColorPickerComposeDialog.kt`. Rebuilt (`:app:assembleDebug`, `1m 17s`), reinstalled, and re-verified `v_pdf_hub.png`, `v_pdf_watermark.png`, and `v_qr_picker_final.png`. Also noted minor pre-existing label mismatch in Settings (`VeilFrame v2.3.2` vs `What's new in v2.3.1`). | `DEVICE VERIFIED` on `CPH2767` OLED (zero `AndroidRuntime:E` / fatal logcat entries across entire session). Still `NOT VERIFIED`: real-PDF file load flows across Extract/Flatten/Imposition/Signature/QuickTool, `320dp`/landscape/IME/200% font/tablet/API matrix, full `:app:testDebugUnitTest`, `:app:lintDebug`, and remote CI. |
| 2026-12-23 | `18de120d` recheck + 10-commit stabilization batch (`77d25b56..0beddc23`) + CI check | Audited `scratch/VeilFrame-PR47-Compose-Recheck-18de120d.md` against all 10 follow-up commits: `77d25b56` (Compose plugin mirror + `RootTabComposeHostView` stable IDs + `LibraryComposeDeviceTest`), `7fdc3e7e` (QR `draftRevision` + export completion snapshot binding), `12b08b15` (atomic grouped Library Undo across rotation + Doc Scanner removal confirmation), `7156d1ed` (HTML-to-PDF dirty check + PDF reset confirmation + manual reorder validation + signature Back), `d009b7f0` (bounded lazy PDF grids + off-main merge source names), `2ffc6c05` (Home `More actions` URI handoff + `openForRedaction` + Quality `FILES`/`PHOTOS` + `lock` alias removal + Unlock/Verify dedup + Unicode normalization + `acceptedMimePrefixes`), `6d68c018` (Image/Video view-vs-edit reset + keyboard-accessible `BeforeAfterSplitView`), `9066b24a` (retired 3 PDF row XMLs + 3 `RecyclerView` adapters, `45 → 42` XML layouts, `35` deleted total), `9232aa8c` (`PdfComposeWorkspaceDeviceTest` + TalkBack state announcements), `0beddc23` (pause QR previews under `containerSettings` overlay & preserve user Pause across renders). Verified `"What's new in v2.3.1"` is truthful (`cached_changelog_tag` from last published release, not hardcoded). Verified `PdfWorkspaceScaffold` already consumes `WindowInsets.safeDrawing`, while `PdfStudioComposeScreen.kt` still double-pads bottom nav bar via `.navigationBarsPadding()` (next fix). Verified `ProvenanceController.kt` is already Compose inside 15-line `layout_provenance.xml` with honest status copy. | `CI VERIFIED` on `0beddc23`: ALL 4 GitHub Actions workflows passed (`51132808694` Dep Compat, `51132808737` OpenCV 5.1.0 + x86_64 emulator tests, `51132808521` CI & Release Pipeline incl. complete Android unit tests, CV Governance, ARM64 debug APK, Python 3.11–3.12 matrix & Motion Lab timing, `51132787819` Dependency Graph). `SOURCE VERIFIED` for diffs inspected locally. Live device inspection of `77d25b56..0beddc23` is `NOT VERIFIED` (`adb devices` empty — phone disconnected). |
| 2026-12-23 | PDF inset fix + Wave 5 batch (`6` XMLs deleted) | Fixed double bottom-inset padding in `PdfStudioComposeScreen.kt` (`consumeWindowInsets(WindowInsets.safeDrawing)` + removed redundant `.navigationBarsPadding()`). Added 4 M3 Expressive Compose modules (`SharedSourcePickerComposeSheet.kt`, `ImageQualityComposeScreen.kt`, `MarkdownViewerComposeScreen.kt`, `DocumentCropEditorComposeDialog.kt` w/ `#15` `TL`/`TR`/`BR`/`BL` corner selector + `48dp` nudge controls + `Auto bounds`/`Revert`/`Full image`), rewired `SharedSourcePickerSheet`, `ImageQualityController`, `MarkdownViewerController` (keeping hardened offline `WebView` mounted in `AndroidView` `FrameLayout`), `DocumentScannerController`, `activity_main.xml`, `MainNavigationController`, `MainShellUiBinder`, `MainWorkspaceRegistry`, and `PredictiveBackNavigationRegressionTest`. Deleted 6 XML layouts (`42 → 36`, **41** deleted total; Compose files **34**). Remaining W5: `layout_document_scanner.xml` (947 lines) and dead mirrored writes for `layout_tool_workflow.xml` (1,155 lines). | `UNIT TEST VERIFIED` (`143` suites, `977` tests, `0` failures, `0` errors, `1` skipped across `ui.*`, `qr.ui.*`, `qr.validation.*`, `pdf.*`, `navigation.*`, `tools.*`, `markdown.*`, `document.*`; zero new compiler warnings in migrated files). Device visual check **NOT VERIFIED** (`adb devices` empty — phone disconnected). |
| 2026-12-23 | Expressive motion & shapes kit + Document Scanner Compose | Added shared `VfExpressiveMotion.kt` (`VfMorphShape`, `VfMorphingIconBadge`, `vfPressScale`, `VfCollapsibleSection` using `MaterialTheme.motionScheme` spatial/effects springs & `androidx.graphics.shapes.Morph`). Animated core Compose screens with `MaterialShapes` & springs: `HomeComposeScreen` (`animateContentSize`, `VfMorphingIconBadge`, `vfPressScale` picker tiles), `ToolsComposeScreen` (`AnimatedContent`, `animateItem(placementSpec)`, category `MaterialShapes`, `vfPressScale`), `LibraryComposeScreen` (spring `AnimatedVisibility` + `animateItem(placementSpec)`), `PdfStudioComposeScreen` (`AnimatedContent`, `Cookie9Sided` featured `Verify PDF` badge), `ImageQualityComposeScreen` (spring `AnimatedVisibility` on metrics). Migrated `layout_document_scanner.xml` (947 lines) to `DocumentScannerUiState.kt`, `DocumentScannerComposeScreen.kt`, and `DocumentScannerCameraScreen.kt` (trimmed `DocumentScannerController.kt` `+295/-679` lines, removed `DocumentThumbnailAdapter`), preserving CameraX 4:3 FOV, `DocumentQuadOverlayView`, and `ScannerPagePreviewLoader` inside `AndroidView`. Remaining XMLs: **35** (**42** deleted); Compose files: **38**. `android-ui-ux` `review_design.py` returned `Counts {}` on all 5 checked screens. | `UNIT TEST VERIFIED` (`139` suites, `945` tests, `0` failures, `0` errors, `1` skipped — `DocumentScannerFixesTest.denoiseHandlesFourChannelBgraAndReducesNoise`, OpenCV native unavailable on JVM; zero warnings in all 10 edited/new files; `qr.validation.*` not included in this run). Live camera/motion device feel **NOT VERIFIED** (`adb devices` empty). |
| 2026-12-23 | `MarkdownRecreationDeviceTest` CI fix + Wave 6 Motion Lab Compose + standalone Dialog owner fix | Fixed `androidTest` compile break from deleted Markdown XML (`MarkdownRecreationDeviceTest.kt` → `setEditorContentForTest` + `snapshotDraft()`). Migrated Motion Lab (`layout_motion_lab`, `dialog_motion_long_video_warning`, `dialog_motion_model_selector`, `item_motion_model_card`) to `MotionLabComposeScreen.kt` and `MotionModelSelectorComposeDialog.kt` (`46` deleted, **`31` XMLs remaining**, **`40` Compose files**; `dialog_video_trim.xml` stays until `W6.2`). Fixed real crash bug caught by Robolectric: switched standalone `Dialog` hosts in `MotionLabDialogs`, `MotionModelSelectorDialog`, and `DocumentCropEditorComposeDialog` to `ComponentDialog` + shared `attachVeilFrameDialogOwners(...)` in `VeilFrameExpressiveTheme.kt`. `review_design.py` returned `Counts {}` on both new Motion Lab Compose files. | `UNIT TEST VERIFIED`: `:app:compileDebugAndroidTestKotlin` passed (`task-15725`); `task-15851` across `media.*`, `document.*`, `workspace.*`, `navigation.*`, `markdown.*`, `ui.*` ran `381` tests (`380` passed, `1` failed before test shadow fix, `1` skipped OpenCV native); follow-up `MotionLabAndBackgroundNavigationTest` (`task-15886`) passed `10/10` (`0` failures, `0` errors, `0` skipped). Live device visual/double-dimming check (`MotionModelSelectorDialog`) **NOT VERIFIED** (`adb devices` empty). |
| 2026-12-23 | Wave 5 complete: retired `layout_tool_workflow.xml` (`W5.6`) | Deleted `layout_tool_workflow.xml` (1,155 lines) and `ActivityMainBindingExtensions.kt` (208 lines); removed dead `toolbarTool`/`cardCleanerActionDock`/`bottomActionDock` from `activity_main.xml`. Rewrote `ConsoleLogController` as a pure 64 KB bounded buffer, trimmed `ToolSessionManager` (`1,210 → 485` lines), removed all dead XML writes from `ToolExecutionController`, `MainActivity`, `MainShellUiBinder`, `MainNavigationController`, `PredictiveBackCoordinator`, `WorkspaceSurfaceRenderer`, `ShellThemeStyler`, and `VfFeedback`. Fixed `MainActivityStateCoordinator` restoring `ScreenState.TOOL` onto hidden XML and `ToolTargetSelectionCoordinator` skipping Compose sync for folder indexing/auto-format (`targetDetailsOverride`). **47** XMLs deleted, **`30` remaining**, **`40` Compose files**. | `UNIT TEST VERIFIED` (`task-15956`: `:app:compileDebugAndroidTestKotlin` passed; `41` suites, `195` tests, `0` failures, `0` errors, `0` skipped across `tools.*`, `navigation.*`, `workspace.*`, `ui.*`; zero warnings in all edited files). |
| 2026-12-23 | Wave 6 Background Remover Compose (`W6.4`) | Migrated `layout_background_remover.xml` (820 lines) and `dialog_rembg_model_manager.xml` (487 lines) to `BackgroundRemoverUiState.kt`, `BackgroundRemoverComposeScreen.kt`, and `RembgModelManagerComposeDialog.kt` (single-window `ComponentDialog` + `attachVeilFrameDialogOwners`, truthful `RembgModel.sizeMbFormatted` replacing stale `197 MB`/`13.5 MB` XML labels). Added `#15` non-gesture comparison controls (`Original`/`50/50`/`Cutout` + `Reset zoom`) and accessible Refine brush controls (`Erase`/`Restore`, `Undo`/`Redo`/`Reset zoom`, `Slider(state)` brush size, `Cancel`/`Apply`), `>=840dp` 2-pane, `VfMorphingIconBadge` hero, `LinearWavyProgressIndicator`, and preserved all governed NCNN/LiteRT, original-res strip export, brush replay, and lease invariants. **49** XMLs deleted, **`28` remaining**, **`43` Compose files**. `review_design.py` returned `Counts {}`. | `UNIT TEST VERIFIED` (`task-16036`: `:app:compileDebugAndroidTestKotlin` passed; `72` suites, `337` tests, `0` failures, `0` errors, `0` skipped across `media.*`, `navigation.*`, `workspace.*`, `ui.*`, `tools.*`; zero warnings in all W6.4 files). Live device visual/interactive check **NOT VERIFIED** (`adb devices` empty). |
| 2026-12-24 | Wave 6 Image Upscaler Compose (`W6.3`) | Migrated `layout_image_upscaler.xml` (708 lines), `dialog_upscale_model_manager.xml` (165), `dialog_upscale_model_selector.xml` (74), and `item_upscale_model_card.xml` (95) to `ImageUpscalerUiState.kt`, `ImageUpscalerComposeScreen.kt`, and `UpscaleModelDialogsCompose.kt` (single-window `ComponentDialog` + `attachVeilFrameDialogOwners`). Preserved `SourceAccess` streaming, `ResourceLeases`, `ThermalGovernor`, `UpscaleForegroundService`, `PendingPublication`, atomic share staging, and `ModelRequiredComposeDialog`; added `VfMorphingIconBadge` hero, `>=840dp` 2-pane, `ContentScale.Fit` safe-bitmap preview, connected `ToggleButton` scales, `LinearWavyProgressIndicator` above primary action, and collapsible `Advanced settings & model` + `Performance diagnostics`. **53** XMLs deleted, **`24` remaining**, **`46` Compose files**. `review_design.py` returned `Counts {}`. Confirmed 3 remaining Wave 7 XMLs (`dialog_model_required`, `dialog_ocr_model_manager`, `dialog_ocr_pack_required`) have zero code or `R.layout` references. | `UNIT TEST VERIFIED` (`task-16107`: `:app:compileDebugAndroidTestKotlin` passed; `49` suites, `250` tests, `0` failures, `0` errors, `0` skipped across `upscale.*`, `workspace.*`, `navigation.*`, `ui.*`; zero warnings in all 3 new Compose files). Live device visual check **NOT VERIFIED** (`adb devices` empty). |
| 2026-12-24 | Wave 6 Image Studio Compose (`W6.1`) | Migrated `layout_image_studio.xml` (1,353 lines) + 8 dialog XMLs to `ImageStudioUiState.kt`, `ImageStudioComposeScreen.kt`, `ImageStudioGeometryDialogs.kt`, `ImageStudioEffectsDialogs.kt` (`fc61a052`, net `−2,820` lines) + owned blur-brush bitmap recycle guard (`2a0d2659`). Fixed watermark overwriting `tvImgSummaryCrop` and separated `Reset view` vs `Reset edits` without resetting format/quality (`#10`). `CropOverlayView` & `BlurBrushCanvasView` wrapped in `AndroidView` with non-gesture controls (`#15`). `review_design.py`: `Counts {}`. **62 / 77** XMLs deleted. | `UNIT TEST VERIFIED` (`65` suites, `297` tests, `0` failures, `0` errors, `0` skipped; `:app:compileDebugAndroidTestKotlin` passed; zero warnings in edited/new files). Live device check **NOT VERIFIED** (`adb devices` empty). |
| 2026-12-24 | Wave 6 Video Studio Compose (`W6.2`) | Migrated `layout_video_studio.xml` (1,719 lines) + 7 dialog XMLs + dead `VideoPresetDialogHelper.kt` to `VideoStudioUiState.kt`, `VideoStudioComposeScreen.kt`, `VideoStudioDialogsCompose.kt` (`bcd1ed17`, net `−3,364` lines). Added `VideoPlayerController.attachTextureView`, shared `VideoTrimDialogContent` with `MotionLabController` (`RangeSliderState(startValue, endValue, trackRange)`), fixed speed/orientation summary collision, wired `Start` preview reset (`#10`), and verified `WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface` still detects `TextureView` inside Compose `AndroidView`. `review_design.py`: `Counts {}`. **70 / 77** XMLs deleted. | `UNIT TEST VERIFIED` (`296/297` then `PredictiveBackNavigationRegressionTest` `19/19` after updating `addView()` test to `AndroidView`; zero warnings in edited/new files). Live device check **NOT VERIFIED** (`adb devices` empty). |
| 2026-12-24 | Wave 7 final dialogs/shells + ADR 0009 + final lint & clean suite | Migrated `M3ExpressiveProgressDialog.kt` to Compose (`ComponentDialog` + `CircularWavyProgressIndicator`, deleted `dialog_m3_expressive_progress.xml`), deleted 3 dead XMLs (`dialog_model_required`, `dialog_ocr_model_manager`, `dialog_ocr_pack_required`), deleted `layout_provenance.xml` and `layout_qr_studio.xml` (unified QR Studio onto single `composeQrStudio` `ComposeView` keeping `QrStudioScannerCoordinator.kt`; Provenance onto `composeProvenance`), retaining thin `activity_main.xml` (424 lines) as the predictive-back shell (`63506b27`, **76 / 77** XMLs deleted, **53** Compose files all `< 1,000` lines). Authored [ADR 0009](../../docs/adr/0009-jetpack-compose-m3-expressive-architecture.md) and updated `docs/adr/README.md`. | `UNIT TEST VERIFIED`: Wave 7 targeted `39` suites, `220` tests (`0` fail/err/skip); `:app:lintDebug` passed (**0 errors**, `1,875` warnings — `1,649` `UnusedResources`); `clean :app:testDebugUnitTest` passed (**311 suites, 2,342 tests, 0 failures, 0 errors, 2 skipped**). Live device matrix (`W7.5`), localization/pseudolocale (`W7.3`), demo recordings (`W7.6`), remote CI for `fc61a052..HEAD`, and GitHub Dependabot (`95` alerts) remain **NOT VERIFIED** / open. |
| 2026-12-24 | Post-W7 Wave 8 dialog/export/motion/estimation fixes | (1) Fixed `VideoStudio` & `DocumentScanner` Compose crash (`ic_focus_ring.xml` `<shape>` → `<vector>`, `c24dfbf6`). (2) Added debounced real probe-encode estimation (`JPEG`/`PNG`/`WEBP`/`HEIF`/`HEIC`), truthful `+X%`/`-X%` delta formatting, and source-bitrate-anchored Video Studio estimates (`55bfa716`). (3) Moved multi-file ZIP vs separate-file choice from `Compress` → `Save` (and `Share` via `BatchMediaShareHelper` `ACTION_SEND_MULTIPLE`) in Image Studio & Video Studio. (4) Added `VfExpressiveDialogs.kt` (`ComponentDialog` + spring scale/alpha) and migrated 15 legacy `AlertDialog`/`MaterialAlertDialogBuilder` calls across Image Studio, Video Studio, Markdown Studio, Motion Lab, Motion Model Selector (`64px padding` duplicate removed), and Document Scanner (`101 → 85` legacy dialog references repo-wide). (5) Added `AnimatedContent` / `animateContentSize` dock & summary transitions in Image Studio & Video Studio, plus `VfExpressiveReveal` across 13 Compose files & quantized `VfSliderHaptics` across all 20 Compose sliders (`61804895`). | `UNIT TEST VERIFIED`: targeted `49` tests (`0` fail/err/skip) across `BatchMediaShareHelperTest`, `ImageCompressionEstimationTest`, `ImageStudioBatchEditContractTest`, `MotionLabAndBackgroundNavigationTest`, and `markdown.*`; `:app:lintDebug` passed (**0 errors**, `1,883` warnings, `1` note); `:app:assembleDebug` passed; `review_design.py` returned `Counts {}` on all 4 checked Compose files. Live `CPH2767` verification of this latest APK is **NOT VERIFIED** (`adb devices` empty — phone disconnected). |
| 2026-12-24 | Post-W7 Wave 9 dialog migration & Markdown polish | (1) Extended `VfExpressiveDialogs.kt` with nullable `cancelLabel` (single-button notices), `monospace` + `selectable` console/raw text, and `FlowRow` action wrapping for 200% font scale. (2) Migrated standard/choice/confirmation View dialogs in `MainDialogHelper`, `VideoStudioControlsBinder`, `VideoStudioController`, `VideoStudioAiEffectsCoordinator`, `MainNavigationController`, `HomeFileIntakeCoordinator`, `BackgroundRemoverController`, `MainActivityLaunchers`, `ImageUpscalerController`, `PdfExtractTextController`, `PdfQuickToolController`, `MotionLabDialogs`, `QrActionExecutor` (with safe `Context.findActivity()` unwrap), and `AppUpdateManager` (notices/update confirm); removed unused `ThemedDialog.kt` (`showWithTypography`) and `MotionLabController`/`VideoStudioController`/`BackgroundRemoverController` imports (**85 → 29** `MaterialAlertDialogBuilder|AlertDialog.Builder` grep lines, 4 of which are doc comments — **11** custom-view/progress dialog files remain). (3) Sanitized reserved filename chars (`[<>:"|?*]`, incl. `:`) in `MarkdownViewerController.ensureMarkdownFileName` (+ unit test) and replaced misleading vertical/list Markdown width icons with `ic_width_wide.xml` / `ic_width_narrow.xml`. | `UNIT TEST VERIFIED`: `:app:assembleDebug` passed; targeted unit tests passed across **80 suites, 629 tests (0 failures, 0 errors, 0 skipped)** (updated `MotionLabAndBackgroundNavigationTest` from `AlertDialog` to `ComponentDialog`); `:app:lintDebug` passed (**0 errors**, `1,884` warnings, `0` info); `review_design.py` returned `Counts {}` on `VfExpressiveDialogs.kt` and `MarkdownViewerComposeScreen.kt`. **NOT VERIFIED**: live emulator/device execution (`adb devices` empty; `Pixel_10a` AVD fails to boot because `system-images\android-37.2\google_apis_playstore_ps16k\x86_64\` and `cmdline-tools` are not installed). |
| 2026-12-24 | Post-W7 Wave 10 — 100% legacy View dialog elimination | Exposed `showVfExpressiveDialogWindow`, `findVfActivity`, and `showVfDownloadProgressDialog` (`LinearWavyProgressIndicator`) in `VfExpressiveDialogs.kt` and migrated all **12** remaining View-dialog files to M3 Expressive Jetpack Compose (`1.5.0-beta02`): `OcrModelManagerDialog`, `OcrPackRequiredDialog` (atomic SHA-256 Back guard preserved), `ModelRequiredComposeDialog` (removed last `MaterialAlertDialogBuilder` + `MorphDialogController` wrapper), `AppUpdateManager` download progress (removed unused `TextView`/`LinearProgressIndicator`), `BundleFileSelectionDialog` (live `OutlinedTextField` filter + `LazyColumn`, 2,000-item cap preserved), `BundleReviewDialogCoordinator` (freeze/read/verify security gate & `SelectionContainer` monospace reader preserved), `PiiRedactionDialog` (tri-state `TriStateCheckbox` category masters + `SegmentedListItem` mode picker), `VideoReframeDialog` (source-aspect skip + `SegmentedListItem`), `VideoEisDialog` (full `libvidstab` controls + `SliderState` w/ `rememberVfSliderHaptics` + live `ExoPlayer` `TextureView` preview), `VideoEisComparisonDialog` (connected `ToggleButton` A/B switch + discard-on-dismiss cleanup), `PdfAcroFormEditor` (all 6 field types + required/flatten validation + `DropdownMenu`), and `PdfQuickSignatureDialogs` (`SignaturePadView` `AndroidView` + `SliderState` w/ haptics + `SignatureLibraryWindow` paging). **Legacy `MaterialAlertDialogBuilder`, `AlertDialog.Builder`, and `androidx.appcompat.app.AlertDialog` references in `android/app/src/main/java` = 0.** Upgraded both new `Slider` sites to `SliderState` (zero compiler warnings across all 15 touched files). | `UNIT TEST VERIFIED`: full `:app:testDebugUnitTest` passed (**316 suites, 2,357 tests, 0 failures, 0 errors, 2 skipped**: `MotionLabSequenceVerifierTest` Windows symlink, `DocumentScannerFixesTest` OpenCV native on JVM); `:app:assembleDebug` passed; `:app:lintDebug` passed (**0 errors**, `1,814` warnings — **−70** warnings vs `1,884`, **0** issues across all 12 Compose dialog files); `review_design.py` returned `Counts {}` on **12/12** files. **NOT VERIFIED**: live emulator/device visual & interactive execution (`adb devices` empty; `Pixel_10a` system image still missing), remote CI, and Dependabot (`95` alerts). Note: `MorphDialogController.kt` and `createVeilFrameComposeView` now have 0 callers (optional cleanup). |
| 2026-12-24 | Post-W7 Wave 11 — dead code, unused resources & lint cleanup | (1) Removed dead `MorphDialogController.kt`, `FloatingDockStateController.kt` (retained `FloatingActionState` enum in `ImageDockOwnership.kt` to preserve `ImageDockOwnershipTest` & `GenerationTokenGuardTest`), `R.id.vf_tag_morph_controller`, and unused `createVeilFrameComposeView`. (2) Fixed 4 real lint/correctness hits: `DefaultLocale` (`PdfQuickToolOptions.kt`), `AutoboxingStateCreation` (`ImageStudioDialogController.kt`), and 2 `EmptySuperCall`s (`MarkdownDraftStore.kt`, `ScannerCheckpoints.kt`). Intentionally kept `OcrPendingOperationStore.commit()` (process-death safety), `OcrBackendCoordinator`'s `applicationContext` fields (lint false positive), `activity_main.xml` opaque background (predictive-back sheet compositing), and View styles referenced by `themes.xml`. (3) Safely pruned **25** unused drawable/color XMLs, **1,589** unused value entries (`strings.xml` reduced to **33** active lines), **4** empty value files (`catalogue_content_strings.xml`, `library_phase29_strings.xml`, `pdf_page_accessibility.xml`, `arrays.xml`), and **6** matching orphaned night-mode colors in `values-night/colors.xml` after verifying zero references across `main`, `test`, `androidTest`, `AndroidManifest.xml`, and `res/`. Confirmed all 3 `TrustAllX509TrustManager` lint warnings belong to upstream JARs (`bcpkix-jdk18on:1.86`, `poi-ooxml:6.0.0`), not VeilFrame code. | `UNIT TEST VERIFIED`: full `:app:testDebugUnitTest` passed prior to removing the 6 orphaned `values-night` overrides (**316 suites, 2,357 tests, 0 failures, 0 errors, 2 skipped**); final `:app:lintDebug :app:assembleDebug` passed (**0 errors, 194 warnings, 0 info** — down **89.7%** from `1,884`; `UnusedResources` `1,653 → 47`, `SetTextI18n`/`EmptySuperCall`/`DefaultLocale`/`AutoboxingStateCreation`/`StringFormatCount`/`TypographyDashes` all **0**). **NOT VERIFIED**: live device/emulator execution (`adb devices` empty), remote CI, and Dependabot (`95` alerts). |
| 2026-12-24 | Post-W7 Wave 12 — real bug/leak fixes & API 33+/KTX modernization | (1) Fixed **8** verified bugs/leaks/cancellation issues: `MediaMetadataRetriever.use {}` native leak in `WhatsappStatusMediaAnalyzer`, `try/finally` native `BboxTracker` leak guard in `VideoReframeEngine`, `Before` preview upscaling bug in `ScannerPagePreviewLoader` (+ new `ScannerPagePreviewLoaderTest`, verified `savedOriginalBitmap` ownership), null-safe `byBottom.peek()` in `BrushBandIndex`, and swallowed `CancellationException` / stale-generation or stale-URI guards in `VideoStudioAiEffectsCoordinator`, `BackgroundRemoverController` (`saveAsSticker`/`copyImageToClipboard`/`shareCutoutImage`), `PdfExtractPagesController`, and `PdfSignatureController`. (2) Modernized API 33+ & Kotlin/KTX across **20+** files: `BitmapRegionDecoder.newInstance(descriptor/path)`, `Bitmap.CompressFormat.WEBP_LOSSY`, platform `Bundle`, dropped deprecated `TRIM_MEMORY_RUNNING_LOW`, guarded `isStatusBarContrastEnforced` on `SDK_INT < 35`, `TrackedTool.entries`, `SharedPreferences.edit`, `Int.toDrawable`, `Bitmap.scale`, `createBitmap`, `String.toColorInt`, `View.isVisible`, and redundant `!!`/`?.` cleanups (`MainActivityLaunchers`, `MediaProcessor`, `ModelDownloadBackgroundService`, `RifeModelManager`, `AnimatedQrGenerator`, `ScanabilityValidator`). (3) Verified `res/font/*.ttf` headers directly (`font_mono.ttf` & `font_sans.ttf` static Regular `400`, `font_serif.ttf` variable `fvar=True`). | `UNIT TEST VERIFIED`: full `:app:testDebugUnitTest` passed (**317 suites, 2,359 tests, 0 failures, 0 errors, 2 skipped**: `MotionLabSequenceVerifierTest` Windows symlink, `DocumentScannerFixesTest` OpenCV native on JVM); `:app:assembleDebug` passed; `:app:lintDebug` passed (**0 errors, 153 warnings, 0 info** — `UseKtx` `88 → 47`, `UnusedResources` `47 → 41`; overall **`−91.9%`** from `1,884`). **NOT VERIFIED**: live device/emulator execution (`adb devices` empty), remote CI, and Dependabot (`95` alerts). Note: `AppUpdateManager.kt` left uncommitted (unrelated IDE auto-reformat). |
