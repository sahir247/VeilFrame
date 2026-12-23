# ADR 0009: Jetpack Compose + Material 3 Expressive UI Architecture

## Status

Status: Accepted  
Supersedes: Views-only constraint in [ADR 0004](0004-android-ui-redesign-architecture.md) and MDC-Views scope in [ADR 0005](0005-m3-expressive-design-system.md)  
Implementation Baseline: `v2.3.2` (branch `fix/workspace-integrity-audit-2026-11`)  
Date: December 2026

---

## 1. Context

ADR 0004 intentionally deferred Jetpack Compose to avoid rewriting mature View-based editors prematurely. Over subsequent development cycles, maintaining 77 XML layouts, custom View adapters, duplicated dialogs, and MDC `1.14.0` approximations of Material 3 Expressive diverged from modern Android capabilities and introduced concrete defects:
- Inconsistent headers, card overload, and clipped controls across compact/landscape widths and 200% font scale.
- Manual contrast/state bugs (`Scannable` / `Needs fix` semantic badges below 4.5:1 on Light mode, unwired resets, stale summary overwrites such as Image Studio watermark overwriting crop text, and Video Studio orientation hiding speed).
- Fragile modal hosts and duplicated XML layouts (including 4,628-line dead `layout_qr_generate_content.xml` and 3 orphaned OCR/model dialog XMLs).

At the same time, VeilFrame depends on hardware/engine rendering surfaces that have no pure-Compose replacement (`PreviewView`, `TextureView`, `PlayerView`, `WebView`, and custom pixel/gesture canvases).

---

## 2. Decision

1. **Jetpack Compose + Material 3 Expressive (`androidx.compose.material3:1.5.0-beta02`) is the canonical UI layer** for all VeilFrame screens, hubs, editors, settings, sheets, and dialogs (`53` Kotlin files under `android/app/src/main/java/com/veilframe/app/ui/compose/`, each `< 1,000` lines).
2. **Single root theme**: `VeilFrameExpressiveTheme` wraps every Compose host in `MaterialExpressiveTheme` with `MotionScheme.expressive()`, reactive typography (`VeilFrameTypographyBus`), 5 accent palettes + dynamic color across Light/Dark/AMOLED, and brightness-aware semantic status colors (`>= 4.5:1`).
3. **Standalone Compose dialogs** use `androidx.activity.ComponentDialog` + `attachVeilFrameDialogOwners(dialog, context)` so `ViewTreeLifecycleOwner` and `SavedStateRegistryOwner` are always installed cleanly on both device and Robolectric.
4. **Honest `AndroidView` interop boundary** for hardware/engine/canvas views only, surrounded by Compose chrome and accessible non-gesture controls:
   - CameraX `PreviewView` (`DocumentScannerCameraScreen`, `QrScannerComposeScreen`) + `DocumentQuadOverlayView` / `QrScanOverlayView`
   - Media3 `TextureView` (`VideoStudioComposeScreen`) and `PlayerView` (`VideoTrimDialogContent`)
   - Hardened offline `WebView` (`MarkdownViewerComposeScreen`)
   - Custom interactive canvases: `BeforeAfterSplitView`, `RefineBrushCanvasView`, `InteractiveDocumentCropView`, `CropOverlayView`, `BlurBrushCanvasView`, `SignaturePadView`, `PdfSignCanvasView`
   - `ImageView` inside `VideoColorDialogContent` to preserve exact `ColorMatrix` preview parity with `VideoColorFilterHelper`
5. **Retained thin host shell**: `activity_main.xml` (424 lines) is the **only** remaining file in `android/app/src/main/res/layout/` (**76 of 77** XML layouts deleted). It remains a thin `CoordinatorLayout` shell owning `AppBarLayout`, `FluidBottomNavigationView`, `NavigationRailView`, `RootTabComposeHostView` tabs, and direct `<ComposeView>` slots so `MainNavigationController` and `PredictiveBackCoordinator` edge-reveal sheet transitions stay intact with zero compositing regressions.
6. **Workspace surface safety**: `WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface` recursively inspects view trees, so mounting `TextureView` inside Compose `AndroidView` continues to fall back safely from predictive-back edge reveal.

---

## 3. Consequences

### Positive
- Eliminated 76 of 77 XML layouts (including massive multi-thousand-line editors and dead templates), custom `RecyclerView` adapters, and `ViewStub` indirection for QR Studio and Provenance.
- Unified expressive shapes, springs (`MaterialTheme.motionScheme`), wavy progress indicators, adaptive `>= 840dp` two-pane layouts, and `>= 48dp` interactive targets across the app.
- Fixed real functional defects during migration (Image Studio watermark/crop summary overwrite, Image Studio format/quality reset separation, Video Studio speed/orientation summary collision, standalone dialog lifecycle owner crashes, and blur brush canvas bitmap leak on dismiss).

### Negative / Trade-offs
- `activity_main.xml` remains a thin View-based navigation/predictive-back host rather than a pure `setContent {}` activity root until predictive-back sheet transitions are re-architected in Compose.
- Live visual verification on physical hardware across all widths/orientations/font scales (`320dp`, landscape, IME, 200% font, tablets) and API levels remains required for final release sign-off.
