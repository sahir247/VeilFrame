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
| Audit findings (`#01`–`#19`) | 19 | 3 (`#02`, `#05`, `#12`) | 6 (`#01`, `#04`, `#07`, `#10`, `#14`, `#19`) | 10 |
| Migration waves (`Wave 0`–`Wave 7`) | 8 | 0 | 2 (`W0`, `W1`) | 6 |
| XML layouts remaining (`res/layout/*.xml`) | 77 | 3 deleted (`4,660` lines) | 0 | 74 |
| Existing Compose UI files | 10 (`5,355` lines) | — | — | — |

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
| `#01` | P0 | CI failed resolving `org.jetbrains.kotlin.plugin.compose:2.4.21` plugin marker; APK job skipped | W0 | `android/settings.gradle.kts`, `android/build.gradle.kts`, `.github/workflows/build-opencv-sdk.yml` | `[~]` | `CODE VERIFIED` (marker HTTP 200 on GCS mirror; CI run pending push) |
| `#02` | P0 | Cleaner/Bundle can share stale output under newly edited privacy settings | W1 | `ToolDefinitions.kt`, `ToolSessionManager.kt`, `ToolExecutionController.kt`, `BundleReviewDialogCoordinator.kt`, `MediaCleanerComposeScreen.kt` | `[x]` | `UNIT TEST VERIFIED` (device transfer check pending) |
| `#03` | P0 | Library Undo cut short by second snackbar; filter change resurrects pending-deleted rows; stranded heading | W2 | `LibraryCoordinator.kt` → `LibraryComposeScreen.kt` + durable ViewModel pending-removal state | `[ ]` | `NOT VERIFIED` |
| `#04` | P0 | Destructive one-tap actions: Doc Scanner final-page delete & QR `Reset` wipes draft/media | W1 / W5 | `QrStudioComposeScreen.kt`, `QrStudioController.kt`, `QrStudioViewModel.kt`, `DocumentScannerController.kt` → `DocumentScannerComposeScreen.kt` | `[~]` | `UNIT TEST VERIFIED` (QR done; Doc Scanner pending W5) |
| `#05` | P0 | QR Wi-Fi password field is unmasked plain text (regression from XML) | W1 | `QrStudioContentTab.kt`, `QrStudioConfigTabs.kt` | `[x]` | `UNIT TEST VERIFIED` (`nopass` payload) / `CODE VERIFIED` (masked UI + Show/Hide; device check pending) |
| `#06` | P1 | Home drops selected file on `See all` / tab swipe / fixed shortcut; `"Recent & Pinned Engines"` is 4 fixed shortcuts | W2 | `HomeFileIntakeCoordinator.kt` → `HomeComposeScreen.kt`, `MainWorkspaceRegistry.kt`, `strings.xml` | `[ ]` | `NOT VERIFIED` |
| `#07` | P1 | Tools search misses `Excel`/`PDF to Word`/`Fill forms`/`Searchable`/`Redact`, matches `Word` → `Unlock PDF` (`password`); separate PDF registry; Motion Lab misplaced; stale `"21-in-1"` vs `24` | W0 / W2 / W4 | `ToolOperationRegistry.kt`, `WorkspaceRoute.kt`, `ToolsComposeScreen.kt`, `PdfStudioComposeScreen.kt` | `[~]` | `UNIT TEST VERIFIED` (registry done; Tools/PDF UI wiring pending W2/W4) |
| `#08` | P1 | Card overload across Home, Tools, PDF Studio, Library, Image/Video Studios, and Cleaners | W2–W6 | All Compose screens (`SegmentedListItem`, aligned rows, headings, spacing) | `[ ]` | `NOT VERIFIED` |
| `#09` | P1 | Library export row tap immediately shares without preview; 40dp touch targets (regressed from 48dp); ambiguous `X` delete icon; `PDF` chip includes non-PDFs | W2 | `LibraryComposeScreen.kt`, `LibraryExportIndex.kt` | `[ ]` | `NOT VERIFIED` |
| `#10` | P1 | Misleading action labels/wiring: Cleaner `Run again` only resets UI; Folder `Change` opens file picker; Quality Inspector ignores `Photos` vs `Files`; Video preview Reset likely unwired; Image Reset resets quality/format too | W1 / W5 / W6 | `MediaCleanerComposeScreen.kt`, `ToolExecutionController.kt`, `SharedSourcePickerSheet` (Compose), `ImageQualityComposeScreen.kt`, `VideoStudioComposeScreen.kt`, `ImageStudioComposeScreen.kt` | `[~]` | `CODE VERIFIED` (Cleaner done; Quality/Video/Image pending W5/W6) |
| `#11` | P1 | QR Studio cramped at `320dp`, short landscape & IME; `Export` buried as 5th tab; shared scroll jumps to top on tab switch | W3 | `QrStudioComposeScreen.kt`, `QrStudioConfigTabs.kt`, `QrStudioStyleTab.kt` | `[ ]` | `NOT VERIFIED` |
| `#12` | P1 | QR status badge contrast fails Light mode (`Scannable` 2.72:1, `Needs fix` 2.64:1) | W0 / W3 | `VeilFrameExpressiveTheme.kt`, `VfExpressivePrimitives.kt`, `QrStudioComposeScreen.kt`, `VeilFrameContrastTest.kt` | `[x]` | `UNIT TEST VERIFIED` (all semantic + 5×2×6 palette pairs `>= 4.5:1`) |
| `#13` | P2 | Static 400-weight `font_sans.ttf` / `font_mono.ttf` mapped as Medium/SemiBold/Bold; cramped single-row Settings choices (`Max` → `Unlimited`); inline English Compose strings (no i18n) | W0 / W2 / W7 | `res/font/`, `VeilFrameExpressiveTheme.kt`, `SettingsComposeScreen.kt`, `res/values/strings.xml` | `[ ]` | `NOT VERIFIED` |
| `#14` | P1 | Coarse dirty/saved/running Back contract; QR consumes `saveResult` message to infer dirty state; draft vs valid payload confused | W1 | `BackActionResolver.kt`, `ToolWorkStateContract`, `QrStudioViewModel.kt`, `QrStudioController.kt`, `ImageStudioController.kt`, `VideoStudioController.kt` | `[~]` | `UNIT TEST VERIFIED` (QR `draftRevision`/`exportedRevision` done; other studios pending) |
| `#15` | P2 | Touch-only editors lack keyboard & TalkBack adjustable controls (`BeforeAfterSplitView`, `InteractiveDocumentCropView`, `RefineBrushCanvasView`) | W5 / W6 | Compose wrapper chrome + custom view `AccessibilityNodeInfo` / key handlers | `[ ]` | `NOT VERIFIED` |
| `#16` | P2 | QR animated preview coroutine loop has no visibility/lifecycle/reduced-motion guard | W3 | `QrStudioComposeScreen.kt`, `QrStudioController.kt` | `[ ]` | `NOT VERIFIED` |
| `#17` | P2 | Provider-backed file intake queries MIME/name/size synchronously on main thread before updating UI; stale async result race | W2 | `HomeFileIntakeCoordinator.kt`, `SafStorageManager.kt`, `MainActivityLaunchers.kt`, `HomeComposeScreen.kt` | `[ ]` | `NOT VERIFIED` |
| `#18` | P2 | Interior editor/library screens don't adapt at medium (`600–839dp`) / expanded (`>=840dp`) widths; API 33–34 vs 35–37 edge-to-edge parity needs verification | W2–W7 | All Compose screens + `MainShellUiBinder.kt` / Compose shell | `[ ]` | `NOT VERIFIED` |
| `#19` | P1 | Generic/overstated status copy (Home `"No uploads • SHA-256 verified"`, planned vs completed claims, preview vs export QR check) | W0 / W2 / W5 | `strings.xml`, `HomeComposeScreen.kt`, `ProvenanceComposeScreen.kt`, `MediaCleanerComposeScreen.kt`, `QrStudioComposeScreen.kt` | `[~]` | `CODE VERIFIED` (Cleaner planned/applied + QR preview copy updated; Home/Provenance pending W2/W5) |

---

## Migration Waves (`Wave 0` → `Wave 7`)

### Wave 0 · CI Unblock, Compose Test Harness & Shared Design-System Foundations

**Goal:** Ensure green builds, Compose UI testing, accurate typography/semantic colors, one shared Operation Registry, and reusable M3 Expressive primitives before migrating screens.

- [~] **W0.1 — Unblock CI Compose plugin resolution (`#01`)**
  - Diagnose why `org.jetbrains.kotlin.plugin.compose:2.4.21` marker lookup failed in GitHub Actions OpenCV job (`android/settings.gradle.kts` `pluginManagement` does not include the CI Google Maven Central mirror, whereas `dependencyResolutionManagement` does). Verify actual failure log before changing versions.
  - Add a fast Gradle configuration check job ahead of the long native OpenCV build.
  - Verify clean `:app:compileDebugKotlin`, `:app:testDebugUnitTest`, and `:app:assembleDebug` in CI.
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

- [ ] **W2.1 — Root Navigation Shell (`activity_main.xml` → Compose host)**
  - Keep `MainActivity` hosting a single root Compose container (`VeilFrameExpressiveTheme`) with `ShortNavigationBar` (`< 600dp`) and `WideNavigationRail` (`>= 600dp`, matching `AdaptiveNavigationPolicy`), retaining spring-animated active indicator, horizontal tab swipe (respecting system edges, interactive children, RTL), and predictive Back sheet stack (`BackActionResolver` + `PredictiveBackCoordinator`).
  - Keep `AndroidView` slots cleanly bridged while Waves 3–6 finish migrating secondary workspaces.
  - Verify edge-to-edge + cutouts + IME + API 33–34 vs 35–37 parity (`#18`).
- [ ] **W2.2 — `HomeComposeScreen.kt` (`layout_home_dashboard.xml`) (`#06`, `#08`, `#17`, `#18`, `#19`)**
  - **Persistent selected-file intake bar (`#06`):** Thumbnail, extension-preserving filename, size, `Change`, `Remove`. Keep selection across `More actions for this photo` / Tools launch / tab swipe / Back until explicitly cleared, revoked, or replaced.
  - Show **1 primary action + 2 contextual actions + `More actions for this file`** — e.g., photo intake surfaces **`Remove location data`** (opens Image Cleaner with photo pre-selected!).
  - **Async SAF intake (`#17`):** Show lightweight placeholder immediately; fetch MIME/name/size off main thread via single projected query where supported; guard with selection token (`pick A → pick B → clear` race safe; revoked permissions handled cleanly).
  - Rename `"Recent & Pinned Engines"` → **`Quick tools`** (or derive genuine recents without storing sensitive filenames by default). Replace `"Recommended engines"` → **`What would you like to do?`**.
  - Remove `"No uploads • SHA-256 verified"` permanent footer (`#19`); keep privacy claim concise and accurate.
  - Constrain reading width on medium/expanded screens (`#18`); drop decorative cards (`#08`).
- [ ] **W2.3 — `ToolsComposeScreen.kt` (`layout_tools_catalogue.xml`, `view_catalogue_*.xml`) (`#07`, `#08`, `#18`)**
  - Driven entirely by `ToolOperationRegistry` (W0.6) — **zero** duplicated hardcoded section layouts or stale counts.
  - Use M3 `SearchBar(state, inputField)` + `ExpandedFullScreenSearchBar` (non-deprecated `1.5.0-beta02` API!).
  - Active search switches to compact operation rows (operation title + parent hub subtitle + direction clarity). Category filter chips preserve filter with **`Search all tools`** action when results are excluded.
  - Browsing mode: clean grid where labels fit; auto-switch to list at large font scale (`>= 130%` / `200%`) or narrow width (`320dp`).
  - Surface concise experimental notice on the affected action only (not badge clutter).
- [ ] **W2.4 — `LibraryComposeScreen.kt` (`layout_library.xml`, `layout_library_header.xml`, `item_library_heading.xml`, `item_library_row.xml`) (`#03`, `#08`, `#09`, `#18`)**
  - **Durable pending removals (`#03`):** Move pending-delete session IDs into `LibraryViewModel` state with explicit expiry deadlines (or recoverable Trash filter). Snackbar merely displays Undo — dismissal/replacement **never** authorizes disk deletion! Filter changes, scroll, rotation, and rapid double-delete A → B behave deterministically. Derive headings, rows, and empty state from ONE immutable snapshot (no stranded heading!).
  - **Inspect before Share (`#09`):** Export row tap opens in-app preview/detail sheet (or side preview pane at `>= 840dp` per `#18`!). Keep explicit **`Share`** button (`>= 48dp` target) and clearly separated delete action (trash icon, NOT `X`, `>= 48dp` target or overflow menu). Scan rows still resume session directly.
  - Fix **`PDF`** filter chip: either true PDF-only or rename to **`Documents`**, with **`Scans`** as its own scope. Distinguish **`No exports yet`**, **`No videos match this filter` (`Show all`)**, and partial-index states.
- [ ] **W2.5 — Polish `SettingsComposeScreen.kt` (`#13`, `#18`, `#19`)**
  - Replace single-line overflowing rows (Appearance 4-up, Fonts 4-up, Cache 5-up, Footer 4-up) with wrapping `FlowRow` or current-value `SegmentedListItem` opening a clean radio picker when labels don't fit at `320dp` or `200%` font scale.
  - Spell out **`Unlimited`** instead of **`Max`**.
  - Constrain max reading width (`600–680dp` centered) on medium/expanded windows.
  - Externalize remaining inline English labels to `strings.xml`.
  - Delete dead `layout_settings_panel.xml` once confirmed unused.

**Exit gate:** `Home`, `Tools`, `Library`, `Settings`, and nav chrome run 100% in Compose; Compose UI tests pass for double-delete Undo, filter mismatch, operation search, and file intake persistence; screenshots inspected on `CPH2767` (320dp/phone, Light/Dark/OLED, 200% font).

---

### Wave 3 · QR Studio Hardening & Full Compose Conversion

**Goal:** Resolve all remaining QR UX/a11y/lifecycle findings and retire the last QR XML layouts.

- [ ] **W3.1 — Adaptive QR layout & per-tab scroll state (`#11`, `#18`)**
  - Portrait (`>= 360dp`): compact tappable preview + semantic status pill + primary action + visible **`Export`** action in header or compact action area (not hidden as 5th tab!).
  - Narrow (`320dp`), short landscape, or IME open: collapse preview row into sleek thumbnail + single status line (expand on tap); move diagnostic text inside scrollable body; stack action buttons when narrow so nothing clips.
  - Expanded (`>= 840dp`): persistent two-pane layout (preview + scan status + Export on left, tabbed controls on right).
  - Independent `ScrollState` per `QrStudioTab` keyed on `sessionEpoch` (switching `Style → Colors → Style` preserves scroll position; reopening QR Studio in a fresh session resets all tabs to 0).
- [ ] **W3.2 — Semantic contrast badges & wording (`#12`, `#19`)**
  - Switch `Scannable` / `Needs fix` badges in `QrStudioComposeScreen.kt` to W0.3 semantic theme tokens (`>= 4.5:1` Light/Dark/OLED/Dynamic).
  - Distinguish **`Preview scanned successfully`** from full-resolution export verification.
- [ ] **W3.3 — Lifecycle- and visibility-aware animated preview (`#16`)**
  - Guard the `animIdx` `LaunchedEffect` loop on: `isDesignVisible`, `Lifecycle.State.RESUMED`, and `!isReducedMotion` (under reduced motion show still frame + manual Play/Pause toggle). Export timing stays independent.
  - Verify zero ticks when switched to Scanner, behind Settings, or backgrounded.
- [ ] **W3.4 — Migrate QR color picker dialog & Scanner chrome**
  - `dialog_qr_color_picker.xml` (408 lines) → `QrColorPickerComposeDialog.kt` (real sliders, hex input, contrast readout using WCAG ratio, alpha slider, transparent preset).
  - `layout_qr_scan_content.xml` (366 lines) → `QrScannerComposeScreen.kt` (CameraX `PreviewView` in `AndroidView`, Compose reticle/torch/gallery/result sheet with masked Wi-Fi password summary!).
  - Delete `layout_qr_studio.xml`, `layout_qr_scan_content.xml`, `dialog_qr_color_picker.xml`.

**Exit gate:** `320dp`, short landscape + IME, `200%` font, and `>= 840dp` tested on device; contrast test green; zero QR XML layouts remain.

---

### Wave 4 · PDF Studio Hub & All PDF Workspaces/Dialogs → Compose

**Goal:** Migrate PDF Studio hub, all 8 PDF tool screens, 6 PDF item rows, and 6 PDF dialogs/sheet to Compose (preserving all PDF rendering/crypto/OCR engines untouched).

- [ ] **W4.1 — `PdfStudioComposeScreen.kt` (`layout_pdf_studio.xml`, 719 lines) (`#07`, `#08`)**
  - Consume `ToolOperationRegistry` (same source as Tools!).
  - Group ordinary page operations into clean `SegmentedListItem` rows; keep previews/visual tiles only where appearance matters.
  - Non-deprecated `SearchBar` + genuine empty search state with **`Clear filters`**.
- [ ] **W4.2 — PDF Quick Tool & Page Operations**
  - `layout_pdf_quick_tool.xml` (1,768 lines!) → split cleanly into focused Compose files (`< 600` lines each): `PdfQuickToolComposeScreen.kt`, merge/reorder grid (`item_pdf_merge_file.xml`, `item_pdf_merge_page.xml`, `item_pdf_page_thumbnail.xml`), and `PdfQuickToolPickerSheet.kt` (`dialog_pdf_quick_tool_picker.xml`, `item_pdf_quick_tool_option.xml`).
  - `layout_pdf_extract_pages.xml` (437 lines) → `PdfExtractPagesComposeScreen.kt`.
  - `layout_pdf_extract_text.xml` (529 lines) → `PdfExtractTextComposeScreen.kt`.
  - `layout_pdf_flatten.xml` (289 lines) → `PdfFlattenComposeScreen.kt`.
  - `layout_pdf_imposition.xml` (430 lines) → `PdfImpositionComposeScreen.kt`.
  - `layout_pdf_watermark.xml` (456 lines) → `PdfWatermarkComposeScreen.kt`.
  - `layout_pdf_unlock.xml` (368 lines) → `PdfUnlockComposeScreen.kt` (masked password field!).
- [ ] **W4.3 — PDF Signature, Certificates & Shared PDF Dialogs**
  - `layout_pdf_signature.xml` (432 lines) + `item_pdf_signature_card.xml` → `PdfSignatureComposeScreen.kt` (clear distinction between drawing a visual signature vs cryptographic verification!).
  - `dialog_pdf_cert_details.xml`, `dialog_pdf_page_preview.xml`, `dialog_pdf_password.xml`, `dialog_pdf_trust_manager.xml` + `item_pdf_trust_entry.xml` → Compose dialogs/sheets.
  - `sheet_document_export.xml` (489 lines) → `DocumentExportComposeSheet.kt` (`ModalBottomSheet`).

**Exit gate:** Zero PDF XML layouts remain; every operation from `ToolOperationRegistry` navigates cleanly and returns with preserved predictive Back; PDF OCR/extraction/signing/export flows verified on device.

---

### Wave 5 · Document Scanner, Quality, Provenance, Markdown & Shared Picker → Compose

**Goal:** Migrate remaining utility workspaces and eliminate legacy `layout_tool_workflow.xml`.

- [ ] **W5.1 — `DocumentScannerComposeScreen.kt` (`layout_document_scanner.xml`, 930 lines; `dialog_document_crop_editor.xml`) (`#04`, `#15`, `#18`)**
  - Wrap CameraX `PreviewView` and `InteractiveDocumentCropView` in `AndroidView` with Compose shutter/controls/page strip/editor chrome.
  - **Recoverable final-page deletion (`#04`):** Retain source until Undo expires; restore exact page position & crop on Undo; confirm final-page deletion if irreversible (test 1-page scan resumed from Library!).
  - **Non-gesture crop access (`#15`):** Corner selector (`TL` / `TR` / `BR` / `BL`) + directional nudge buttons + **`Auto bounds`** + **`Revert`** (works via TalkBack & keyboard).
  - Verify `1x` FOV, Enhanced/Denoise mode, and crop-editor preview stability (no flash back to uncropped).
- [ ] **W5.2 — `ImageQualityComposeScreen.kt` (`layout_image_quality.xml`, 260 lines) (`#10`, `#18`)**
  - Fix unclipped image preview and floating/top Share action (no heading clipping!).
  - Wire distinct **`Photos`** (visual picker) vs **`Files`** (document picker) via W5.5 `SharedSourcePickerComposeSheet`.
- [ ] **W5.3 — `ProvenanceComposeScreen.kt` (`layout_provenance.xml`, 15 lines — check backing code) (`#19`)**
  - Ensure pure Compose screen with exact status copy: **`File hash calculated`** (`Copy hash`) vs manifest checked vs signature verified (with limitations stated honestly).
- [ ] **W5.4 — `MarkdownViewerComposeScreen.kt` (`layout_markdown_viewer.xml`, 354 lines; `dialog_markdown_toc.xml`; `item_markdown_toc.xml`)**
  - Wrap hardened offline `WebView` in `AndroidView` inside Compose scaffold + Compose TOC `ModalBottomSheet`.
- [ ] **W5.5 — `SharedSourcePickerComposeSheet.kt` (`sheet_shared_source_picker.xml`, 167 lines) (`#10`)**
  - Replace XML bottom sheet with Compose `ModalBottomSheet`. Preserve distinct `Photos` vs `Files` callbacks and verify every caller dispatches the right system picker (`MainActivity.kt:510–520`).
- [ ] **W5.6 — Retire `layout_tool_workflow.xml` (1,155 lines)**
  - Confirm all 4 modes (`Video Cleaner`, `Image Cleaner`, `Code Bundler`, `Folder Scanner`) use `MediaCleanerComposeScreen.kt` exclusively; delete `layout_tool_workflow.xml` and dead binder code.

**Exit gate:** Zero Document Scanner / Quality / Provenance / Markdown / Shared Picker / Tool Workflow XML layouts remain.

---

### Wave 6 · Heavy Media & AI Studios → Compose

**Goal:** Migrate the 5 remaining studios and their 17 dialogs/cards to Compose while keeping FFmpeg, NCNN, Media3, OpenCV, and bitmap pipelines untouched.

- [ ] **W6.1 — `ImageStudioComposeScreen.kt` (`layout_image_studio.xml`, 1,353 lines) (`#08`, `#10`, `#15`, `#18`)**
  - Decompose into `< 600`-line files (canvas host, tool rail/sheet, adjustments panel, export panel).
  - Wrap `BeforeAfterSplitView` & `RefineBrushCanvasView` in `AndroidView` with **non-gesture controls (`#15`)**: adjustable comparison range semantics, **`Show original`**, **`Show result`**, **`Reset zoom`**, keyboard arrow nudge, focusable region selection + Undo/Redo.
  - Separate **`Reset view`** (preserves edits/redactions/format/quality) from **`Reset edits`** (reversible/confirmed) (`#10`).
  - Expanded (`>= 840dp`): side-by-side canvas + adjustments pane (`#18`).
  - Migrate 8 dialogs: `dialog_crop.xml`, `dialog_rotate.xml`, `dialog_resize.xml`, `dialog_color_filter.xml`, `dialog_image_blur.xml`, `dialog_blur_brush_canvas.xml`, `dialog_exif.xml`, `dialog_text_watermark.xml` (633 lines) → Compose sheets/dialogs (keep preview live behind sheets!).
- [ ] **W6.2 — `VideoStudioComposeScreen.kt` (`layout_video_studio.xml`, 1,719 lines) (`#08`, `#10`, `#18`)**
  - Wrap Media3 `PlayerView` in `AndroidView`; decompose timeline, controls, and export summary cleanly.
  - Wire or remove the unwired preview Reset control (`layout_video_studio.xml:347–382`, `#10`).
  - Expanded (`>= 840dp`): side-by-side video canvas + adjustment/export pane.
  - Migrate 7 dialogs: `dialog_video_trim.xml`, `dialog_video_scale.xml`, `dialog_video_aspect.xml`, `dialog_video_audio.xml`, `dialog_video_color.xml`, `dialog_video_speed.xml`, `dialog_video_preset.xml` → Compose sheets/dialogs.
- [ ] **W6.3 — `ImageUpscalerComposeScreen.kt` (`layout_image_upscaler.xml`, 708 lines)**
  - Migrate screen + `dialog_upscale_model_manager.xml`, `dialog_upscale_model_selector.xml`, `item_upscale_model_card.xml` → Compose.
- [ ] **W6.4 — `BackgroundRemoverComposeScreen.kt` (`layout_background_remover.xml`, 820 lines)**
  - Migrate screen (wrapping `BeforeAfterSplitView`/`RefineBrushCanvasView` with `#15` non-gesture controls) + `dialog_rembg_model_manager.xml` (487 lines) → Compose.
- [ ] **W6.5 — `MotionLabComposeScreen.kt` (`layout_motion_lab.xml`, 391 lines)**
  - Migrate screen (keep progress bar above Cancel/Interpolate, confirmation on Cancel, Result tab + Save button, dynamic FPS, VFR support, 30s warning w/ do-not-show-again, storage budget check) + `dialog_motion_long_video_warning.xml`, `dialog_motion_model_selector.xml`, `item_motion_model_card.xml` → Compose.

**Exit gate:** Zero studio/editor XML layouts remain; all media/AI pipelines verified end-to-end on real photo/video inputs on `CPH2767`.

---

### Wave 7 · Final Dialogs, XML/View Cleanup, i18n, A11y & Full Acceptance Matrix

- [ ] **W7.1 — Remaining dialogs → Compose**
  - `dialog_m3_expressive_progress.xml` → Compose progress dialog using `VfProgressSection`.
  - `dialog_model_required.xml` (verify superseded by `ModelRequiredComposeDialog.kt`, then delete).
  - `dialog_ocr_model_manager.xml` & `dialog_ocr_pack_required.xml` → Compose dialogs (`OcrModelManagerComposeDialog.kt`, `OcrPackRequiredComposeDialog.kt`), preserving partial-progress continuation, cancellation, and retry.
- [ ] **W7.2 — XML, View & theme cleanup**
  - Delete all migrated XML layouts, obsolete View adapters/binders, unused drawables/styles, and redundant XML color selectors.
  - Check `activity_main.xml` reduced to bare Compose host (or replaced via `setContent {}` completely!).
  - Author **ADR 0009** documenting the completed M3 Expressive Compose architecture and explicit `AndroidView` interop boundaries.
- [ ] **W7.3 — Localization & pseudolocale pass (`#13`)**
  - Verify zero stray inline English strings across `ui/compose/`.
  - Test Bengali filenames, Arabic mixed-direction RTL text, long German-style labels, pseudolocales (`en-XA`, `ar-XB`), and extension-preserving ellipsis.
- [ ] **W7.4 — Static audits, lint & clean unit/UI tests**
  - Run `review_design.py`, `review_ui.py`, `contrast.py` across Compose sources.
  - Run `.\gradlew.bat :app:lintDebug` and `.\gradlew.bat clean :app:testDebugUnitTest`.
  - Run Compose UI tests + connected instrumentation smoke tests on physical hardware.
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
| `activity_main.xml` | 525 | Migrate to `setContent {}` Compose root shell (`AndroidView` slots during W2–W6) | W2 / W7 | `[ ]` |

### Top-Level & Workspace Layouts (27)
| XML File | Lines | Disposition | Wave | Status |
|---|---:|---|---|---|
| `layout_home_dashboard.xml` | 595 | Migrate → `HomeComposeScreen.kt` | W2 | `[ ]` |
| `layout_tools_catalogue.xml` | 622 | Migrate → `ToolsComposeScreen.kt` | W2 | `[ ]` |
| `layout_library.xml` | 13 | Migrate → `LibraryComposeScreen.kt` | W2 | `[ ]` |
| `layout_library_header.xml` | 132 | Migrate → `LibraryComposeScreen.kt` | W2 | `[ ]` |
| `layout_settings_panel.xml` | 938 | Verify unused (`SettingsComposeScreen.kt` live) → Delete | W2 | `[ ]` |
| `layout_qr_studio.xml` | 46 | Migrate → `QrStudioComposeScreen.kt` host | W3 | `[ ]` |
| `layout_qr_scan_content.xml` | 366 | Migrate → `QrScannerComposeScreen.kt` (`PreviewView` in `AndroidView`) | W3 | `[ ]` |
| `layout_qr_generate_content.xml` | 4,628 | **Delete (dead)** after extracting any remaining `R.id.chip_preset_*` IDs | W0 | `[x]` |
| `layout_pdf_studio.xml` | 719 | Migrate → `PdfStudioComposeScreen.kt` | W4 | `[ ]` |
| `layout_pdf_quick_tool.xml` | 1,768 | Migrate → split `PdfQuickToolComposeScreen.kt` + merge/reorder subfiles | W4 | `[ ]` |
| `layout_pdf_extract_pages.xml` | 437 | Migrate → `PdfExtractPagesComposeScreen.kt` | W4 | `[ ]` |
| `layout_pdf_extract_text.xml` | 529 | Migrate → `PdfExtractTextComposeScreen.kt` | W4 | `[ ]` |
| `layout_pdf_flatten.xml` | 289 | Migrate → `PdfFlattenComposeScreen.kt` | W4 | `[ ]` |
| `layout_pdf_imposition.xml` | 430 | Migrate → `PdfImpositionComposeScreen.kt` | W4 | `[ ]` |
| `layout_pdf_signature.xml` | 432 | Migrate → `PdfSignatureComposeScreen.kt` | W4 | `[ ]` |
| `layout_pdf_unlock.xml` | 368 | Migrate → `PdfUnlockComposeScreen.kt` | W4 | `[ ]` |
| `layout_pdf_watermark.xml` | 456 | Migrate → `PdfWatermarkComposeScreen.kt` | W4 | `[ ]` |
| `layout_document_scanner.xml` | 930 | Migrate → `DocumentScannerComposeScreen.kt` (`PreviewView` / crop in `AndroidView`) | W5 | `[ ]` |
| `layout_image_quality.xml` | 260 | Migrate → `ImageQualityComposeScreen.kt` | W5 | `[ ]` |
| `layout_provenance.xml` | 15 | Migrate → `ProvenanceComposeScreen.kt` | W5 | `[ ]` |
| `layout_markdown_viewer.xml` | 354 | Migrate → `MarkdownViewerComposeScreen.kt` (`WebView` in `AndroidView`) | W5 | `[ ]` |
| `layout_tool_workflow.xml` | 1,155 | Verify replaced by `MediaCleanerComposeScreen.kt` → Delete | W5 | `[ ]` |
| `layout_image_studio.xml` | 1,353 | Migrate → decomposed `ImageStudioComposeScreen.kt` (split/brush in `AndroidView`) | W6 | `[ ]` |
| `layout_video_studio.xml` | 1,719 | Migrate → decomposed `VideoStudioComposeScreen.kt` (`PlayerView` in `AndroidView`) | W6 | `[ ]` |
| `layout_image_upscaler.xml` | 708 | Migrate → `ImageUpscalerComposeScreen.kt` | W6 | `[ ]` |
| `layout_background_remover.xml` | 820 | Migrate → `BackgroundRemoverComposeScreen.kt` (split/brush in `AndroidView`) | W6 | `[ ]` |
| `layout_motion_lab.xml` | 391 | Migrate → `MotionLabComposeScreen.kt` | W6 | `[ ]` |

### Dialogs (32)
| XML File | Lines | Disposition | Wave | Status |
|---|---:|---|---|---|
| `dialog_qr_color_picker.xml` | 408 | Migrate → `QrColorPickerComposeDialog.kt` | W3 | `[ ]` |
| `dialog_pdf_cert_details.xml` | 190 | Migrate → Compose dialog/sheet | W4 | `[ ]` |
| `dialog_pdf_page_preview.xml` | 82 | Migrate → Compose dialog | W4 | `[ ]` |
| `dialog_pdf_password.xml` | 139 | Migrate → Compose dialog (masked password) | W4 | `[ ]` |
| `dialog_pdf_quick_tool_picker.xml` | 77 | Migrate → `PdfQuickToolPickerSheet.kt` | W4 | `[ ]` |
| `dialog_pdf_trust_manager.xml` | 143 | Migrate → Compose dialog/sheet | W4 | `[ ]` |
| `dialog_document_crop_editor.xml` | 100 | Migrate → Compose chrome (`InteractiveDocumentCropView` in `AndroidView` + nudge) | W5 | `[ ]` |
| `dialog_markdown_toc.xml` | 61 | Migrate → Compose `ModalBottomSheet` | W5 | `[ ]` |
| `dialog_crop.xml` | 222 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_rotate.xml` | 245 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_resize.xml` | 234 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_color_filter.xml` | 240 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_image_blur.xml` | 308 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_blur_brush_canvas.xml` | 165 | Migrate → Compose chrome (`RefineBrushCanvasView` in `AndroidView`) | W6 | `[ ]` |
| `dialog_exif.xml` | 218 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_text_watermark.xml` | 633 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_video_trim.xml` | 332 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_video_scale.xml` | 172 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_video_aspect.xml` | 302 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_video_audio.xml` | 233 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_video_color.xml` | 332 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_video_speed.xml` | 171 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_video_preset.xml` | 372 | Migrate → Compose sheet/dialog | W6 | `[ ]` |
| `dialog_upscale_model_manager.xml` | 165 | Migrate → Compose dialog/sheet | W6 | `[ ]` |
| `dialog_upscale_model_selector.xml` | 74 | Migrate → Compose dialog/sheet | W6 | `[ ]` |
| `dialog_rembg_model_manager.xml` | 487 | Migrate → Compose dialog/sheet | W6 | `[ ]` |
| `dialog_motion_long_video_warning.xml` | 29 | Migrate → Compose `AlertDialog` | W6 | `[ ]` |
| `dialog_motion_model_selector.xml` | 138 | Migrate → Compose dialog/sheet | W6 | `[ ]` |
| `dialog_m3_expressive_progress.xml` | 111 | Migrate → Compose dialog (`VfProgressSection`) | W7 | `[ ]` |
| `dialog_model_required.xml` | 108 | Verify superseded by `ModelRequiredComposeDialog.kt` → Delete | W7 | `[ ]` |
| `dialog_ocr_model_manager.xml` | 98 | Migrate → `OcrModelManagerComposeDialog.kt` | W7 | `[ ]` |
| `dialog_ocr_pack_required.xml` | 154 | Migrate → `OcrPackRequiredComposeDialog.kt` | W7 | `[ ]` |

### Items (13), Sheets (2), Content Views (2)
| XML File | Lines | Disposition | Wave | Status |
|---|---:|---|---|---|
| `item_qr_spinner_dropdown.xml` | 17 | **Delete (dead)** | W0 | `[x]` |
| `item_qr_spinner_selected.xml` | 15 | **Delete (dead)** | W0 | `[x]` |
| `item_library_heading.xml` | 13 | Replace by Compose `LazyColumn` sticky/section header | W2 | `[ ]` |
| `item_library_row.xml` | 75 | Replace by Compose `ListItem` row | W2 | `[ ]` |
| `view_catalogue_card_content.xml` | 54 | Replace by Compose Tools item | W2 | `[ ]` |
| `view_catalogue_featured_content.xml` | 41 | Replace by Compose Tools featured item | W2 | `[ ]` |
| `item_pdf_merge_file.xml` | 151 | Replace by Compose row | W4 | `[ ]` |
| `item_pdf_merge_page.xml` | 90 | Replace by Compose grid cell | W4 | `[ ]` |
| `item_pdf_page_thumbnail.xml` | 162 | Replace by Compose thumbnail cell | W4 | `[ ]` |
| `item_pdf_quick_tool_option.xml` | 69 | Replace by Compose `SegmentedListItem` | W4 | `[ ]` |
| `item_pdf_signature_card.xml` | 109 | Replace by Compose card | W4 | `[ ]` |
| `item_pdf_trust_entry.xml` | 58 | Replace by Compose `ListItem` | W4 | `[ ]` |
| `sheet_document_export.xml` | 489 | Migrate → `DocumentExportComposeSheet.kt` | W4 | `[ ]` |
| `item_markdown_toc.xml` | 20 | Replace by Compose `ListItem` | W5 | `[ ]` |
| `sheet_shared_source_picker.xml` | 167 | Migrate → `SharedSourcePickerComposeSheet.kt` | W5 | `[ ]` |
| `item_upscale_model_card.xml` | 95 | Replace by Compose model card/row | W6 | `[ ]` |
| `item_motion_model_card.xml` | 164 | Replace by Compose model card/row | W6 | `[ ]` |

---

## Live Session & Verification Log

| Date | Commit / Wave | Summary | Verified Evidence |
|---|---|---|---|
| 2026-12-22 | Tracker created (`d0354a89`) | Full M3 Expressive Compose migration & audit remediation tracker created from `scratch/VeilFrame-PR47-UI-UX-Audit-d0354a89.md` | `SOURCE VERIFIED` (77 XML layouts, 9 Compose files, `material3:1.5.0-beta02`, Gradle/font inventory verified in repo) |
| 2026-12-22 | Wave 0 + Wave 1 batch | CI `pluginManagement` mirror + `gradle-config-check`; Compose UI test deps; semantic status tokens + `VeilFrameContrastTest`; `VfExpressivePrimitives.kt`; `ToolOperationRegistry.kt` + `ToolOperationRegistryTest`; deleted 3 dead QR XMLs (`77 → 74` layouts, `4,660` lines); revision-bound Cleaner/Bundle pipeline + honest labels/planned vs applied copy; QR masked Wi-Fi password + credential notice; safe QR `Reset appearance` vs `Clear draft` dialog; QR `draftRevision`/`exportedRevision` | `UNIT TEST VERIFIED` (`274/274` targeted tests green across `ui.*`, `navigation.*`, `tools.*`, `qr.ui.*`, `qr.validation.*`); `:app:assembleDebug` green & installed on `CPH2767` (screen locked/dozing — live UI inspection pending unlock; remote CI pending push) |
