package com.veilframe.app.qr.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.veilframe.app.qr.AnimatedQrGenerator
import com.veilframe.app.qr.GenerationMode
import com.veilframe.app.qr.QrGenerator
import com.veilframe.app.qr.QrRenderResult
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.validation.AutoRepairEngine
import com.veilframe.app.qr.validation.ScanabilityReport
import com.veilframe.app.qr.error.QrError
import com.veilframe.app.qr.exporter.QrExporter
import com.veilframe.app.qr.image.ImageSourceLoader
import com.veilframe.app.qr.model.*
import com.veilframe.app.qr.registry.QrStyleRegistry
import com.veilframe.app.qr.renderer.RngMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class QrStudioViewModel(app: Application) : AndroidViewModel(app) {

    data class UiState(
        val content: String = "",
        val style: QrStyle = QrStyle.BASIC,
        val outputSize: Int = 512,
        val ecChoice: ErrorCorrectionChoice = ErrorCorrectionChoice.AUTO,
        val foreground: Int = Color.BLACK,
        val background: Int = Color.WHITE,
        val logo: Bitmap? = null,
        val logoFraction: Float = 0.20f,
        val backgroundImage: Bitmap? = null,
        val backgroundImageAlpha: Float = 0.25f,
        val sourceImage: Bitmap? = null,
        val sourceImageScaleMode: ImageScaleMode = ImageScaleMode.ASPECT_FILL,
        val sourceImageOpacity: Float = 1.0f,
        val sourceImageContrast: Float = 0.0f,
        val sourceImageExposure: Float = 0.0f,
        val imageAllowTransparent: Boolean = false,
        val imageDataScale: Float = 1.0f,
        val resampleBackdropImage: Bitmap? = null,
        val resampleUseSourceAsBackdrop: Boolean = false,
        val resampleBackdropOpacity: Float = 1.0f,
        val resampleSeed: Long = 42L,
        val animatedFrames: List<QrFrame> = emptyList(),
        val previewAnimatedFrames: List<QrFrame> = emptyList(),
        val bitmap: Bitmap? = null,
        val matrix: QrMatrix? = null,
        val design: QrDesign? = null,
        val scanabilityReport: ScanabilityReport? = null,
        val isRenderingPreview: Boolean = false,
        val isExporting: Boolean = false,
        val exportProgress: Float? = null,
        val saveResult: String? = null,
        val lastSavedUri: Uri? = null,
        // Tracks draft edits independently from transient saveResult toast messages (Audit #14).
        val draftRevision: Long = 0L,
        val exportedRevision: Long? = null,
        val errorMessage: String? = null,
        val repairNotice: String? = null,

        // Complete Structured Form State (Hydrated on Fragment restoration)
        val activePresetId: Int = com.veilframe.app.R.id.chip_preset_text,
        val plainTextDraft: String = "",
        val wifiSsid: String = "",
        val wifiPassword: String = "",
        val wifiSecurityPos: Int = 0,
        val wifiHidden: Boolean = false,
        val vcardFirst: String = "",
        val vcardLast: String = "",
        val vcardPhone: String = "",
        val vcardEmail: String = "",
        val vcardOrg: String = "",
        val vcardUrl: String = "",
        val emailRecipient: String = "",
        val emailSubject: String = "",
        val emailBody: String = "",
        val smsPhone: String = "",
        val smsBody: String = "",
        val upiVpa: String = "",
        val upiAmount: String = "",
        val upiPayeeName: String = "",
        val upiNote: String = "",

        // Geometry & Zone Shapes / Colors
        val dataShape: ModuleShape = ModuleShape.SQUARE,
        val dataScale: Float = 1.0f,
        val finderStyle: FinderStyle = FinderStyle.CLASSIC,
        val finderOuterColor: Int? = null,
        val finderInnerColor: Int? = null,
        val timingShape: ModuleShape = ModuleShape.SQUARE,
        val timingColor: Int? = null,
        val alignShape: ModuleShape = ModuleShape.SQUARE,
        val alignmentColor: Int? = null,

        // Style-Specific Customization Parameters
        val d25Depth: Float = 0.40f,
        val d25PositionDepth: Float = 0.30f,
        val d25Angle: Float = 45f,
        val d25TopColor: Int? = null,
        val d25LeftColor: Int = 0x22000000,
        val d25RightColor: Int = 0x42000000.toInt(),
        val lineDirection: LineDirection = LineDirection.X,
        val lineThickness: Float = 0.75f,
        val lineVariant: LineVariant = LineVariant.CIRCUIT,
        val lineLengthFraction: Float = 1.0f,
        val lineColor: Int? = null,
        val lineHorizontalColor: Int? = null,
        val lineVerticalColor: Int? = null,
        val lineAccentRings: Boolean = true,
        val lineCircuitBridges: Boolean = true,
        val dsjLineSize: Float = 0.7f,
        val dsjXSize: Float = 0.7f,
        val dsjHorizontalColor: Int = 0xFFF6B506.toInt(),
        val dsjVerticalColor: Int = 0xFFE02020.toInt(),
        val dsjXColor: Int = 0xFF0B2D97.toInt(),
        val randomRectColor: Int? = null,
        val randomRectSeed: Long = 42L,
        val randomJitterScale: Float = 0.25f,
        val randomJitterOffset: Float = 0.0f,
        val randomJitterColor: Float = 0.1f,
        val bubbleAmbient: Boolean = true,
        val bubbleDensity: Float = 0.15f,
        val bubbleOutlineColor: Int? = null,
        val bubbleCenterColor: Int? = null,
        val bubblePositionColor: Int? = null,
        val veilFunctionType: VeilFunctionType = VeilFunctionType.FADE,
        val veilFunctionDataStyle: VeilFunctionDataStyle = VeilFunctionDataStyle.ROUND,
        val functionDataColor: Int? = null,
        val functionCircleColor: Int? = null,
        val paramFunctionType: FunctionType = FunctionType.WAVE,
        val styleFunctionFrequency: Float = 0.5f,
        val styleFunctionAmplitude: Float = 0.25f,
        val connectedLineThickness: Float = 0.2f,
        val imageFillBackgroundColor: Int = Color.WHITE,
        val imageFillMaskColor: Int = 0x1A000000,
        val imageColorStrategy: ImageColorStrategy = ImageColorStrategy.FIXED,
        val imageDataDarkColor: Int = Color.BLACK,
        val imageDataLightColor: Int = Color.WHITE,
        val imagePositionDarkColor: Int = Color.BLACK,
        val imagePositionLightColor: Int = Color.WHITE,
        val imagePositionSize: Float = 1.0f,
        val imageTimingDarkColor: Int = Color.BLACK,
        val imageTimingLightColor: Int = Color.WHITE,
        val imageTimingSize: Float = 1.0f,
        val imageAlignDarkColor: Int = Color.BLACK,
        val imageAlignLightColor: Int = Color.WHITE,
        val imageAlignSize: Float = 1.0f,
        val resampleBackdropScaleMode: ImageScaleMode = ImageScaleMode.ASPECT_FILL,
        val resampleBackdropTint: Int? = null,
        val resampleBackdropCornerRadius: Float = 0.0f,
        val resampleRngMode: RngMode = RngMode.SYSTEM_UNSEEDED,
        val resampleDitherMode: ResampleDitherMode = ResampleDitherMode.FLOYD_STEINBERG,
        val resampleMinVersion: Int = 6,
        val resampleColoredDither: Boolean = false,
        val asciiEnabled: Boolean = false,
        val asciiImage: Boolean = false,
        val asciiGlyph: AsciiGlyph = AsciiGlyph.LETTER,
        val asciiSize: Int = 2048,
        val standardSize: Int = 512,
        val asciiProtection: AsciiProtection = AsciiProtection.AUTO,
        val backdropColor: Int? = null,
        val backdropCornerRadius: Float = 0.0f,
        val backdropImage: Bitmap? = null,
        val backdropImageAlpha: Float = 1.0f,
        val backdropImageScaleMode: ImageScaleMode = ImageScaleMode.ASPECT_FILL,
        val logoShape: LogoShape = LogoShape.SQUIRCLE,
        val logoAlpha: Float = 1.0f,
        val logoBorderWidth: Float = 0.0f,
        val logoBorderColor: Int? = null,
        val logoScaleMode: ImageScaleMode = ImageScaleMode.ASPECT_FILL,
        val gradientStart: Int? = null,
        val gradientEnd: Int? = null,
        val gradientType: GradientType = GradientType.NONE,
        val directionalQuietZone: DirectionalInsets? = null,
        val fractionalQuietZone: FractionalInsets? = null,
        val quietZoneChoice: Int? = null,
        val useAsymmetricQuietZone: Boolean = false,
        val quietZoneLeft: Float = 4f,
        val quietZoneTop: Float = 4f,
        val quietZoneRight: Float = 4f,
        val quietZoneBottom: Float = 4f,
        val timingOnlyWhite: Boolean = false,
        val alignOnlyWhite: Boolean = false,
        val positionSize: Float = 1.0f,
        val timingSize: Float = 1.0f,
        val alignSize: Float = 1.0f,
        val resampleDataColor: Int? = null,
        val logoAnimatedFrames: List<Bitmap> = emptyList(),
        val logoFrameDelaysMs: List<Int> = emptyList(),
        val maxAnimationFrames: Int = 120,
        val verifyAllAnimationFrames: Boolean = false,
        val geometryPolicy: com.veilframe.app.qr.model.QrGeometryPolicy = com.veilframe.app.qr.model.QrGeometryPolicy.SafeProduction,
        val generationMode: GenerationMode = GenerationMode.PARITY_EF,
        val isAdvancedExpanded: Boolean = false,
        val isScanDetailsExpanded: Boolean = false,
        val isLowLight: Boolean = false
    ) {
        val isAscii: Boolean get() = style == QrStyle.IMAGE_RESAMPLE && asciiEnabled
        val isAsciiSymbols: Boolean get() = isAscii && !asciiImage
        val isAsciiImage: Boolean get() = isAscii && asciiImage
        val isLoading: Boolean get() = isRenderingPreview || isExporting

        fun hasUnsavedDraft(hasMedia: Boolean): Boolean {
            if (exportedRevision == draftRevision) return false
            return hasMedia || listOf(
                content, plainTextDraft, wifiSsid, wifiPassword, vcardFirst, vcardLast,
                vcardPhone, vcardEmail, vcardOrg, vcardUrl, emailRecipient, emailSubject,
                emailBody, smsPhone, smsBody, upiVpa, upiAmount, upiPayeeName, upiNote,
            ).any { it.isNotBlank() }
        }
    }

    // In-memory only: allow changing animation frame limits after recreation.
    internal var animatedSourceUri: Uri? = null
    internal var animatedLogoUri: Uri? = null
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    // Only user changes go through this path. Recomposition, preview completion,
    // export feedback and UI-only toggles leave the draft identity unchanged.
    private fun editDraft(change: (UiState) -> UiState) {
        _state.update { current ->
            val changed = change(current)
            if (changed == current) current else changed.copy(
                draftRevision = current.draftRevision + 1L,
                exportedRevision = current.exportedRevision,
            )
        }
    }

    internal var generateJob: Job? = null
    internal var exportJob: Job? = null
    private val renderGeneration = java.util.concurrent.atomic.AtomicLong(0)
    private var preRepairSnapshot: UiState? = null

    enum class BitmapOwnership {
        VIEW_MODEL,
        USER_SUPPLIED
    }

    internal data class SupersededBitmap(
        val bitmap: Bitmap,
        val generation: Long,
        val ownership: BitmapOwnership = BitmapOwnership.VIEW_MODEL
    )

    private val activeRenderGenerations = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val activeExportCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val supersededBitmaps = java.util.concurrent.ConcurrentLinkedQueue<SupersededBitmap>()

    internal fun getSupersededBitmapsCount(): Int = supersededBitmaps.size
    internal fun getActiveRenderGenerations(): Set<Long> = activeRenderGenerations.toSet()
    internal fun getActiveExportCount(): Int = activeExportCount.get()
    internal fun isBitmapQueuedForRetirement(bitmap: Bitmap): Boolean = supersededBitmaps.any { it.bitmap === bitmap }
    internal fun registerActiveRenderGeneration(gen: Long) {
        activeRenderGenerations.add(gen)
    }
    internal fun unregisterActiveRenderGeneration(gen: Long) {
        activeRenderGenerations.remove(gen)
        drainSupersededBitmaps()
    }
    internal fun incrementActiveExportCount(): Int = activeExportCount.incrementAndGet()
    internal fun decrementActiveExportCount(): Int {
        val count = activeExportCount.decrementAndGet()
        drainSupersededBitmaps()
        return count
    }

    internal fun retireBitmap(
        bitmap: Bitmap?,
        generation: Long,
        ownership: BitmapOwnership = BitmapOwnership.VIEW_MODEL
    ) {
        if (bitmap == null || bitmap.isRecycled) return
        if (supersededBitmaps.none { it.bitmap === bitmap }) {
            supersededBitmaps.add(SupersededBitmap(bitmap, generation, ownership))
        }
        drainSupersededBitmaps()
    }

    internal fun drainSupersededBitmaps() {
        val iterator = supersededBitmaps.iterator()
        val currentState = _state.value
        val snapshot = preRepairSnapshot
        val activeExports = activeExportCount.get()

        while (iterator.hasNext()) {
            val item = iterator.next()
            val bmp = item.bitmap

            if (bmp.isRecycled) {
                iterator.remove()
                continue
            }

            // Never recycle while an export is active (exports read state snapshots)
            if (activeExports > 0) {
                continue
            }

            // Never recycle while any active render began at or before this bitmap was superseded
            val hasActiveReferencingRender = activeRenderGenerations.any { it <= item.generation }
            if (hasActiveReferencingRender) {
                continue
            }

            // Never recycle if currently held in UI state or undo snapshot
            val isCurrentInState = currentState.bitmap === bmp ||
                currentState.sourceImage === bmp ||
                currentState.backgroundImage === bmp ||
                currentState.logo === bmp ||
                currentState.resampleBackdropImage === bmp ||
                currentState.backdropImage === bmp ||
                currentState.previewAnimatedFrames.any { it.bitmap === bmp } ||
                currentState.animatedFrames.any { it.bitmap === bmp } ||
                currentState.logoAnimatedFrames.any { it === bmp } ||
                snapshot?.bitmap === bmp ||
                snapshot?.sourceImage === bmp ||
                snapshot?.backgroundImage === bmp ||
                snapshot?.logo === bmp ||
                snapshot?.resampleBackdropImage === bmp ||
                snapshot?.backdropImage === bmp ||
                snapshot?.previewAnimatedFrames?.any { it.bitmap === bmp } == true ||
                snapshot?.animatedFrames?.any { it.bitmap === bmp } == true ||
                snapshot?.logoAnimatedFrames?.any { it === bmp } == true

            if (isCurrentInState) {
                continue
            }

            iterator.remove()
            try {
                bmp.recycle()
            } catch (_: Throwable) {
                // Ignore concurrent recycle errors
            }
        }
    }

    internal fun launchExportJob(block: suspend () -> Unit): Job {
        return viewModelScope.launch {
            activeExportCount.incrementAndGet()
            _state.value = _state.value.copy(isExporting = true)
            try {
                block()
            } finally {
                val remaining=activeExportCount.decrementAndGet()
                check(remaining>=0) { "Unbalanced QR export ownership" }
                _state.value = _state.value.copy(isExporting = remaining>0)
                drainSupersededBitmaps()
            }
        }
    }

    init {
        regenerate(debounceMs = 0)
    }

    fun toggleAdvancedExpanded() {
        _state.update { it.copy(isAdvancedExpanded = !it.isAdvancedExpanded) }
    }

    fun toggleScanDetailsExpanded() {
        _state.update { it.copy(isScanDetailsExpanded = !it.isScanDetailsExpanded) }
    }

    fun updateLowLight(lowLight: Boolean) {
        if (_state.value.isLowLight != lowLight) {
            _state.update { it.copy(isLowLight = lowLight) }
        }
    }

    fun resolveEffectiveQuietZone(): Int {
        val s = _state.value
        if (s.quietZoneChoice != null) return s.quietZoneChoice
        if (s.isAscii) return 4
        return when (s.generationMode) {
            GenerationMode.PARITY_EF -> 1
            GenerationMode.SAFE -> 4
            GenerationMode.ARTISTIC_ENGINE -> s.geometryPolicy.defaultQuietZoneModules(s.style)
        }
    }

    fun updateContent(text: String) {
        val current = _state.value
        editDraft {
            current.copy(
                content = text,
                repairNotice = null,
                plainTextDraft = if (current.activePresetId == com.veilframe.app.R.id.chip_preset_text) text else current.plainTextDraft,
            )
        }
        regenerate(debounceMs = 250)
    }

    fun updateGeometryPolicy(policy: com.veilframe.app.qr.model.QrGeometryPolicy) {
        editDraft { it.copy(geometryPolicy = policy) }
        regenerate(debounceMs = 0)
    }

    fun updateGenerationMode(mode: GenerationMode) {
        editDraft { it.copy(generationMode = mode) }
        regenerate(debounceMs = 0)
    }

    fun updateAsciiProtection(level: AsciiProtection) {
        if (_state.value.asciiProtection == level) return
        editDraft { it.copy(asciiProtection = level, repairNotice = null) }
        regenerate()
    }

    fun updateAsciiGlyph(glyph: AsciiGlyph) {
        if (glyph == _state.value.asciiGlyph) return
        editDraft { it.copy(asciiGlyph = glyph, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun updateStyle(style: QrStyle, ascii: Boolean = false, image: Boolean = false) {
        val nextDef = com.veilframe.app.qr.registry.QrStyleRegistry.get(style)
        val cur = _state.value
        val updatedState = when (style) {
            QrStyle.LINE -> cur.copy(
                style = style,
                finderStyle = nextDef.defaultFinderStyle,
                dataShape = nextDef.defaultModuleShape,
                lineVariant = LineVariant.CIRCUIT,
                lineAccentRings = true,
                lineCircuitBridges = true,
                lineThickness = if (cur.style != QrStyle.LINE) 0.75f else cur.lineThickness,
                repairNotice = null
            )
            QrStyle.D25 -> cur.copy(
                style = style,
                finderStyle = nextDef.defaultFinderStyle,
                dataShape = nextDef.defaultModuleShape,
                d25Depth = if (cur.style != QrStyle.D25 && cur.d25Depth >= 0.99f) 0.40f else cur.d25Depth,
                d25PositionDepth = if (cur.style != QrStyle.D25 && cur.d25PositionDepth >= 0.99f) 0.30f else cur.d25PositionDepth,
                d25LeftColor = if (cur.style != QrStyle.D25 && cur.d25LeftColor == 0x33000000) 0x22000000 else cur.d25LeftColor,
                d25RightColor = if (cur.style != QrStyle.D25 && cur.d25RightColor == 0x99000000.toInt()) 0x42000000.toInt() else cur.d25RightColor,
                repairNotice = null
            )
            else -> cur.copy(
                style = style,
                finderStyle = nextDef.defaultFinderStyle,
                dataShape = nextDef.defaultModuleShape,
                repairNotice = null
            )
        }
        val useAscii = ascii && style == QrStyle.IMAGE_RESAMPLE
        val nextIsAsciiImage = useAscii && image
        val leavingAsciiImage = cur.isAsciiImage && !nextIsAsciiImage
        val asciiSize = if (cur.isAscii) cur.outputSize else cur.asciiSize
        val standardSize = if (cur.isAscii) cur.standardSize else cur.outputSize
        val retiredSource = if (leavingAsciiImage) cur.sourceImage else null
        val retiredFrames = if (leavingAsciiImage) cur.animatedFrames else emptyList()
        if (leavingAsciiImage) animatedSourceUri = null
        editDraft {
            updatedState.copy(
                asciiEnabled = useAscii,
                asciiImage = nextIsAsciiImage,
                asciiSize = asciiSize,
                standardSize = standardSize,
                outputSize = if (useAscii) asciiSize else standardSize,
                sourceImage = if (leavingAsciiImage) null else updatedState.sourceImage,
                animatedFrames = if (leavingAsciiImage) emptyList() else updatedState.animatedFrames,
                previewAnimatedFrames = if (leavingAsciiImage) emptyList() else updatedState.previewAnimatedFrames,
            )
        }
        val gen = renderGeneration.get()
        if (retiredSource != null) {
            retireBitmap(retiredSource, gen, BitmapOwnership.USER_SUPPLIED)
        }
        for (frame in retiredFrames) {
            if (frame.bitmap !== retiredSource) {
                retireBitmap(frame.bitmap, gen, BitmapOwnership.USER_SUPPLIED)
            }
        }
        regenerate(debounceMs = 0)
    }

    fun updateVerifyAllAnimationFrames(enabled: Boolean) {
        if (_state.value.verifyAllAnimationFrames == enabled) return
        _state.value = _state.value.copy(verifyAllAnimationFrames = enabled)
    }

    fun updateMaxAnimationFrames(maxFrames: Int) {
        val clamped = maxFrames.coerceIn(12, 360)
        if (_state.value.maxAnimationFrames == clamped) return
        // Q01: Immediately cap in-memory animated lists AND delays so reimport/export cannot drift.
        editDraft { current ->
            current.copy(
                maxAnimationFrames = clamped,
                animatedFrames = current.animatedFrames.take(clamped),
                logoAnimatedFrames = current.logoAnimatedFrames.take(clamped),
                logoFrameDelaysMs = current.logoFrameDelaysMs.take(clamped),
            )
        }
        if (isStyleAnimationActive(_state.value)) {
            regenerate(debounceMs = 0)
        }
    }

    fun isStyleAnimationActive(s: UiState = _state.value): Boolean {
        val def = com.veilframe.app.qr.registry.QrStyleRegistry.get(s.style)
        val sourceAnim = !s.isAsciiSymbols && def.supportsAnimatedSource && s.animatedFrames.size > 1
        val logoAnim = def.supportsAnimatedLogo && s.logoAnimatedFrames.size > 1
        return sourceAnim || logoAnim
    }

    fun updateOutputSize(size: Int) {
        editDraft { it.copy(outputSize = size.coerceIn(256, 4096)) }
        regenerate(debounceMs = 0)
    }

    fun updateErrorCorrection(choice: ErrorCorrectionChoice) {
        editDraft { it.copy(ecChoice = choice) }
        regenerate(debounceMs = 0)
    }

    fun updateForeground(color: Int) {
        editDraft { it.copy(foreground = color, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun updateBackground(color: Int) {
        editDraft { it.copy(background = color, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun updateLogo(bmp: Bitmap?, autoRecycleSuperseded: Boolean = true) {
        val oldLogo = _state.value.logo
        val oldFrames = _state.value.logoAnimatedFrames
        editDraft {
            it.copy(
                logo = bmp,
                logoAnimatedFrames = emptyList(),
                logoFrameDelaysMs = emptyList(),
                repairNotice = null
            )
        }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldLogo != null && oldLogo !== bmp) {
            retireBitmap(oldLogo, gen, BitmapOwnership.USER_SUPPLIED)
        }
        if (autoRecycleSuperseded) {
            for (f in oldFrames) {
                if (f !== bmp) {
                    retireBitmap(f, gen, BitmapOwnership.USER_SUPPLIED)
                }
            }
        }
        regenerate(debounceMs = 0)
    }

    fun removeLogo(autoRecycleSuperseded: Boolean = true) {
        val oldLogo = _state.value.logo
        val oldFrames = _state.value.logoAnimatedFrames
        editDraft {
            it.copy(
                logo = null,
                logoAnimatedFrames = emptyList(),
                logoFrameDelaysMs = emptyList(),
                repairNotice = null
            )
        }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldLogo != null) {
            retireBitmap(oldLogo, gen, BitmapOwnership.USER_SUPPLIED)
        }
        if (autoRecycleSuperseded) {
            for (f in oldFrames) {
                retireBitmap(f, gen, BitmapOwnership.USER_SUPPLIED)
            }
        }
        regenerate(debounceMs = 0)
    }

    fun updateLogoFraction(fraction: Float) {
        editDraft { it.copy(logoFraction = fraction.coerceIn(0.10f, 0.33f)) }
        regenerate(debounceMs = 120)
    }

    fun updateBackgroundImage(bmp: Bitmap?, autoRecycleSuperseded: Boolean = true) {
        val oldBg = _state.value.backgroundImage
        editDraft { it.copy(backgroundImage = bmp, repairNotice = null) }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldBg != null && oldBg !== bmp) {
            retireBitmap(oldBg, gen, BitmapOwnership.USER_SUPPLIED)
        }
        regenerate(debounceMs = 0)
    }

    fun removeBackgroundImage(autoRecycleSuperseded: Boolean = true) {
        val oldBg = _state.value.backgroundImage
        editDraft { it.copy(backgroundImage = null, repairNotice = null) }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldBg != null) {
            retireBitmap(oldBg, gen, BitmapOwnership.USER_SUPPLIED)
        }
        regenerate(debounceMs = 0)
    }

    fun updateBackgroundImageAlpha(alpha: Float) {
        editDraft { it.copy(backgroundImageAlpha = alpha.coerceIn(0.05f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateSourceImage(bmp: Bitmap?, autoRecycleSuperseded: Boolean = true) {
        val oldSrc = _state.value.sourceImage
        val oldFrames = _state.value.animatedFrames
        editDraft { it.copy(sourceImage = bmp, animatedFrames = emptyList(), repairNotice = null) }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldSrc != null && oldSrc !== bmp) {
            retireBitmap(oldSrc, gen, BitmapOwnership.USER_SUPPLIED)
        }
        if (autoRecycleSuperseded) {
            for (f in oldFrames) {
                if (f.bitmap !== bmp) {
                    retireBitmap(f.bitmap, gen, BitmapOwnership.USER_SUPPLIED)
                }
            }
        }
        regenerate(debounceMs = 0)
    }

    fun updateAnimatedFrames(frames: List<QrFrame>, autoRecycleSuperseded: Boolean = true) {
        val cap = _state.value.maxAnimationFrames.coerceIn(12, 360)
        val cappedFrames = frames.take(cap)
        val firstBmp = cappedFrames.firstOrNull()?.bitmap
        val oldSrc = _state.value.sourceImage
        val oldFrames = _state.value.animatedFrames
        editDraft {
            it.copy(
                sourceImage = firstBmp ?: it.sourceImage,
                animatedFrames = cappedFrames,
                repairNotice = null
            )
        }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldSrc != null && oldSrc !== firstBmp && cappedFrames.none { it.bitmap === oldSrc }) {
            retireBitmap(oldSrc, gen, BitmapOwnership.USER_SUPPLIED)
        }
        if (autoRecycleSuperseded) {
            for (f in oldFrames) {
                if (f.bitmap !== firstBmp && cappedFrames.none { it.bitmap === f.bitmap }) {
                    retireBitmap(f.bitmap, gen, BitmapOwnership.USER_SUPPLIED)
                }
            }
            for (f in frames.drop(cap)) {
                if (cappedFrames.none { it.bitmap === f.bitmap }) {
                    retireBitmap(f.bitmap, gen, BitmapOwnership.USER_SUPPLIED)
                }
            }
        }
        regenerate(debounceMs = 0)
    }

    fun removeSourceImage(autoRecycleSuperseded: Boolean = true) {
        val oldSrc = _state.value.sourceImage
        val oldFrames = _state.value.animatedFrames
        editDraft { it.copy(sourceImage = null, animatedFrames = emptyList(), repairNotice = null) }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldSrc != null) {
            retireBitmap(oldSrc, gen, BitmapOwnership.USER_SUPPLIED)
        }
        if (autoRecycleSuperseded) {
            for (f in oldFrames) {
                retireBitmap(f.bitmap, gen, BitmapOwnership.USER_SUPPLIED)
            }
        }
        regenerate(debounceMs = 0)
    }

    fun updateSourceImageUri(uri: Uri?) {
        if (uri == null) {
            updateSourceImage(null)
            return
        }
        val loaded = ImageSourceLoader.loadBitmap(getApplication(), ImageSource.Uri(uri.toString()), 1024, 1024)
        updateSourceImage(loaded)
    }

    fun updateLogoUri(uri: Uri?) {
        if (uri == null) {
            updateLogo(null)
            return
        }
        val loaded = ImageSourceLoader.loadBitmap(getApplication(), ImageSource.Uri(uri.toString()), 512, 512)
        updateLogo(loaded)
    }

    fun updateBackgroundImageUri(uri: Uri?) {
        if (uri == null) {
            updateBackgroundImage(null)
            return
        }
        val loaded = ImageSourceLoader.loadBitmap(getApplication(), ImageSource.Uri(uri.toString()), 1024, 1024)
        updateBackgroundImage(loaded)
    }

    fun updateSourceImageScaleMode(mode: ImageScaleMode) {
        editDraft { it.copy(sourceImageScaleMode = mode) }
        regenerate(debounceMs = 0)
    }

    fun updateSourceImageOpacity(opacity: Float) {
        editDraft { it.copy(sourceImageOpacity = opacity.coerceIn(0.05f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateSourceImageContrast(contrast: Float) {
        editDraft { it.copy(sourceImageContrast = contrast.coerceIn(-1.0f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateSourceImageExposure(exposure: Float) {
        editDraft { it.copy(sourceImageExposure = exposure.coerceIn(-1.0f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateImageAllowTransparent(enabled: Boolean) {
        editDraft { it.copy(imageAllowTransparent = enabled, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun updateImageDataScale(scale: Float) {
        val clamped = maxOf(0f, scale)
        editDraft {
            it.copy(
                imageDataScale = clamped,
                dataScale = clamped.coerceIn(0.1f, 1.0f),
                repairNotice = null
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateResampleUseSourceAsBackdrop(use: Boolean) {
        editDraft { it.copy(resampleUseSourceAsBackdrop = use, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun updateResampleBackdropOpacity(opacity: Float) {
        editDraft { it.copy(resampleBackdropOpacity = opacity.coerceIn(0.0f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateResampleBackdropImage(bmp: Bitmap?, autoRecycleSuperseded: Boolean = true) {
        val oldBmp = _state.value.resampleBackdropImage
        editDraft { it.copy(resampleBackdropImage = bmp, repairNotice = null) }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldBmp != null && oldBmp !== bmp) {
            retireBitmap(oldBmp, gen, BitmapOwnership.USER_SUPPLIED)
        }
        regenerate(debounceMs = 0)
    }

    fun removeResampleBackdropImage(autoRecycleSuperseded: Boolean = true) {
        val oldBmp = _state.value.resampleBackdropImage
        editDraft { it.copy(resampleBackdropImage = null, repairNotice = null) }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded && oldBmp != null) {
            retireBitmap(oldBmp, gen, BitmapOwnership.USER_SUPPLIED)
        }
        regenerate(debounceMs = 0)
    }

    fun updateTimingOnlyWhite(onlyWhite: Boolean) {
        editDraft { it.copy(timingOnlyWhite = onlyWhite, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun updateAlignOnlyWhite(onlyWhite: Boolean) {
        editDraft { it.copy(alignOnlyWhite = onlyWhite, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun randomizeResampleSeed() {
        val newSeed = kotlin.random.Random.nextLong()
        editDraft { it.copy(resampleSeed = newSeed, repairNotice = null) }
        regenerate(debounceMs = 0)
    }

    fun terminateSession() {
        animatedSourceUri = null
        animatedLogoUri = null
        val currentGen = renderGeneration.incrementAndGet()
        generateJob?.cancel()
        generateJob = null
        exportJob?.cancel()
        exportJob = null
        // Cancel requests, not readers: their finally blocks own the
        // count and may still be using native bitmaps during cancellation.
        val s = _state.value
        val candidates = listOfNotNull(
            s.bitmap,
            s.logo,
            s.backgroundImage,
            s.sourceImage,
            s.resampleBackdropImage,
            s.backdropImage
        ) + s.previewAnimatedFrames.map { it.bitmap } + s.animatedFrames.map { it.bitmap } + s.logoAnimatedFrames

        val distinctBitmaps = candidates.distinct()
        for (b in distinctBitmaps) {
            retireBitmap(b, currentGen, BitmapOwnership.VIEW_MODEL)
        }

        _state.value = UiState(content = "")
        preRepairSnapshot = null
        drainSupersededBitmaps()
    }

    fun clearAnimation(autoRecycleSuperseded: Boolean = true) {
        val oldAnimated = _state.value.animatedFrames
        val oldLogoAnimated = _state.value.logoAnimatedFrames
        val oldPreviewFrames = _state.value.previewAnimatedFrames
        val currentSrc = _state.value.sourceImage
        val currentBmp = _state.value.bitmap
        editDraft {
            it.copy(
                animatedFrames = emptyList(),
                logoAnimatedFrames = emptyList(),
                previewAnimatedFrames = emptyList(),
                repairNotice = null
            )
        }
        val gen = renderGeneration.get()
        if (autoRecycleSuperseded) {
            for (f in oldAnimated) {
                if (f.bitmap !== currentSrc && f.bitmap !== currentBmp) {
                    retireBitmap(f.bitmap, gen, BitmapOwnership.USER_SUPPLIED)
                }
            }
            for (f in oldLogoAnimated) {
                retireBitmap(f, gen, BitmapOwnership.USER_SUPPLIED)
            }
            for (f in oldPreviewFrames) {
                if (f.bitmap !== currentSrc && f.bitmap !== currentBmp) {
                    retireBitmap(f.bitmap, gen, BitmapOwnership.VIEW_MODEL)
                }
            }
        }
        regenerate(debounceMs = 0)
    }

    fun canUndoAutoRepair(): Boolean = preRepairSnapshot != null

    fun undoAutoRepair() {
        val snapshot = preRepairSnapshot ?: return
        preRepairSnapshot = null
        editDraft { current ->
            // Restore every field AutoRepairEngine can mutate while keeping unrelated later edits.
            current.copy(
                ecChoice = snapshot.ecChoice,
                foreground = snapshot.foreground,
                background = snapshot.background,
                quietZoneChoice = snapshot.quietZoneChoice,
                directionalQuietZone = snapshot.directionalQuietZone,
                fractionalQuietZone = snapshot.fractionalQuietZone,
                useAsymmetricQuietZone = snapshot.useAsymmetricQuietZone,
                finderStyle = snapshot.finderStyle,
                dataScale = snapshot.dataScale,
                imageDataScale = snapshot.imageDataScale,
                logoFraction = snapshot.logoFraction,
                gradientStart = snapshot.gradientStart,
                gradientEnd = snapshot.gradientEnd,
                gradientType = snapshot.gradientType,
                imageDataDarkColor = snapshot.imageDataDarkColor,
                imageDataLightColor = snapshot.imageDataLightColor,
                imageFillBackgroundColor = snapshot.imageFillBackgroundColor,
                imageFillMaskColor = snapshot.imageFillMaskColor,
                imageAllowTransparent = snapshot.imageAllowTransparent,
                dataShape = snapshot.dataShape,
                repairNotice = "Auto-Repair undone",
            )
        }
        regenerate(debounceMs = 0)
    }

    fun autoRepair() {
        val s = _state.value
        val effectiveContent = s.content
        if (effectiveContent.isBlank()) return
        val report = s.scanabilityReport ?: return
        val currentDesign = s.design ?: return

        val repairResult = AutoRepairEngine.repair(currentDesign, report, effectiveContent, mode = s.generationMode)
        if (repairResult.changesApplied.isEmpty()) {
            _state.value = s.copy(repairNotice = "No adjustments needed")
            return
        }

        // Store pre-repair snapshot for Undo
        preRepairSnapshot = s

        val notice = repairResult.changesApplied.joinToString("; ")
        val repaired = repairResult.repairedDesign
        val gradientCleared = repaired.palette.gradientStart == null && repaired.palette.gradientEnd == null
        editDraft { current ->
            current.copy(
                ecChoice = repaired.correction,
                foreground = repaired.palette.foreground,
                background = when (val bg = repaired.background) {
                    is BackgroundStyle.Solid -> bg.color
                    else -> current.background
                },
                quietZoneChoice = repaired.explicitQuietZone,
                directionalQuietZone = repaired.directionalQuietZone,
                fractionalQuietZone = repaired.backdropStyle.fractionalQuietZone,
                useAsymmetricQuietZone = repaired.directionalQuietZone != null,
                finderStyle = repaired.eyeStyle.style,
                dataScale = repaired.moduleStyle.scale,
                imageDataScale = repaired.imageDataScale ?: current.imageDataScale,
                logoFraction = repaired.logo?.scaleFraction ?: current.logoFraction,
                gradientStart = repaired.palette.gradientStart,
                gradientEnd = repaired.palette.gradientEnd,
                gradientType = if (gradientCleared) GradientType.NONE else current.gradientType,
                imageDataDarkColor = repaired.dataColorDark,
                imageDataLightColor = repaired.dataColorLight,
                imageFillBackgroundColor = repaired.imageFillBackgroundColor,
                imageFillMaskColor = repaired.imageFillMaskColor,
                imageAllowTransparent = repaired.allowTransparent,
                dataShape = repaired.moduleStyle.shape,
                design = repaired,
                repairNotice = notice,
            )
        }
        regenerate(customDesign = repaired, debounceMs = 0)
    }

    internal fun setScanabilityReportForTesting(report: ScanabilityReport, design: QrDesign) {
        _state.value = _state.value.copy(
            scanabilityReport = report,
            design = design
        )
    }

    fun regenerate(customDesign: QrDesign? = null, debounceMs: Long = 0) {
        val s = _state.value
        val effectiveContent = s.content
        if (effectiveContent.isBlank()) {
            val gen = renderGeneration.incrementAndGet()
            generateJob?.cancel()
            generateJob = null
            val oldPreview = _state.value.bitmap
            val oldFrames = _state.value.previewAnimatedFrames
            _state.update {
                it.copy(
                    bitmap = null,
                    matrix = null,
                    design = null,
                    scanabilityReport = null,
                    previewAnimatedFrames = emptyList(),
                    isRenderingPreview = false,
                    errorMessage = null
                )
            }
            if (oldPreview != null) retireBitmap(oldPreview, gen, BitmapOwnership.VIEW_MODEL)
            for (f in oldFrames) retireBitmap(f.bitmap, gen, BitmapOwnership.VIEW_MODEL)
            drainSupersededBitmaps()
            return
        }
        val generation = renderGeneration.incrementAndGet()
        activeRenderGenerations.add(generation)

        generateJob?.cancel()
        // Don't show the previous design's advice during the input debounce.
        _state.update { it.copy(scanabilityReport = null, errorMessage = null) }
        generateJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                if (debounceMs > 0) {
                    delay(debounceMs)
                }
                ensureActive()
                if (generation != renderGeneration.get()) return@launch

                _state.update { it.copy(isRenderingPreview = true, errorMessage = null) }

                val latestState = _state.value
                val design = customDesign ?: buildDesignFromState(latestState)
                ensureActive()
                if (generation != renderGeneration.get()) return@launch

                // Ensure primary WeChatQR engine is installed on Android before running ScanabilityValidator
                val fp = android.os.Build.FINGERPRINT ?: ""
                if (!fp.contains("robolectric", ignoreCase = true) &&
                    com.veilframe.app.cv.core.CvRuntime.isNativeAvailable &&
                    !com.veilframe.app.cv.qr.WeChatQrEngine.isAvailable()
                ) {
                    runCatching { com.veilframe.app.cv.qr.WeChatQrEngine.install(getApplication()) }
                }

                val mode = latestState.generationMode
                val renderResult = QrGenerator.generateWithResultSuspend(effectiveContent, design, mode = mode)
                ensureActive()
                if (generation != renderGeneration.get()) return@launch

                val styleDef = com.veilframe.app.qr.registry.QrStyleRegistry.get(design.style)
                val hasSupportedAnimSource = styleDef.supportsAnimatedSource &&
                    (design.imageSource.isAnimated || design.imageSource.animatedFrames?.isNotEmpty() == true)
                val hasSupportedAnimLogo = styleDef.supportsAnimatedLogo &&
                    (design.logo?.isAnimated == true || design.logo?.animatedFrames?.isNotEmpty() == true)

                val animPreviewFrames: List<QrFrame> = if (
                    renderResult is QrRenderResult.Success &&
                    (hasSupportedAnimSource || hasSupportedAnimLogo)
                ) {
                    try {
                        val previewAnimDesign = if (!styleDef.supportsAnimatedSource && design.imageSource.isAnimated) {
                            design.copy(
                                imageSource = design.imageSource.copy(
                                    source = design.imageSource.bitmap?.let { ImageSource.Memory(it) },
                                    overrideAnimatedFrames = null
                                )
                            )
                        } else {
                            renderResult.design
                        }
                        val previewOutSize = if (latestState.maxAnimationFrames > 150) {
                            minOf(design.outputSize, 256)
                        } else {
                            minOf(design.outputSize, 320)
                        }
                        val animResult = QrGenerator.generateAnimatedFramesResult(
                            content = effectiveContent,
                            design = previewAnimDesign,
                            outputSize = previewOutSize,
                            mode = mode,
                            policy = AnimatedQrGenerator.FrameDropPolicy.SkipFailedFrames
                        )
                        if (animResult is QrOutputResult.Success) {
                            animResult.value.take(latestState.maxAnimationFrames.coerceIn(12, 360))
                        } else {
                            emptyList()
                        }
                    } catch (_: Exception) {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                ensureActive()
                if (generation != renderGeneration.get()) return@launch

                withContext(Dispatchers.Main) {
                    if (generation != renderGeneration.get()) return@withContext
                    when (renderResult) {
                        is QrRenderResult.Success -> {
                            val oldPreview = _state.value.bitmap
                            val oldFrames = _state.value.previewAnimatedFrames
                            _state.update {
                                it.copy(
                                    bitmap = renderResult.bitmap,
                                    previewAnimatedFrames = animPreviewFrames,
                                    matrix = renderResult.matrix,
                                    design = renderResult.design,
                                    scanabilityReport = renderResult.report,
                                    isRenderingPreview = false,
                                    errorMessage = null
                                )
                            }
                            if (oldPreview != null && oldPreview !== renderResult.bitmap) {
                                retireBitmap(oldPreview, generation, BitmapOwnership.VIEW_MODEL)
                            }
                            for (f in oldFrames) {
                                if (f.bitmap !== renderResult.bitmap && animPreviewFrames.none { it.bitmap === f.bitmap }) {
                                    retireBitmap(f.bitmap, generation, BitmapOwnership.VIEW_MODEL)
                                }
                            }
                        }
                        is QrRenderResult.Failure -> {
                            val oldPreview = _state.value.bitmap
                            val oldFrames = _state.value.previewAnimatedFrames
                            _state.update {
                                it.copy(
                                    bitmap = null,
                                    matrix = null,
                                    design = null,
                                    scanabilityReport = null,
                                    previewAnimatedFrames = emptyList(),
                                    isRenderingPreview = false,
                                    errorMessage = renderResult.error
                                )
                            }
                            if (oldPreview != null) {
                                retireBitmap(oldPreview, generation, BitmapOwnership.VIEW_MODEL)
                            }
                            for (f in oldFrames) {
                                retireBitmap(f.bitmap, generation, BitmapOwnership.VIEW_MODEL)
                            }
                        }
                    }
                }
            } finally {
                activeRenderGenerations.remove(generation)
                drainSupersededBitmaps()
            }
        }
    }

    override fun onCleared() {
        terminateSession()
    }

    internal fun currentDesign(): QrDesign = buildDesignFromState(_state.value, isPreview = false)

    internal fun buildDesignFromState(s: UiState, isPreview: Boolean = true): QrDesign {
        val def = com.veilframe.app.qr.registry.QrStyleRegistry.get(s.style)

        val moduleFill = when {
            s.style == QrStyle.IMAGE_RESAMPLE -> ModuleFill.IMAGE_SAMPLED
            s.style == QrStyle.IMAGE_FILL -> ModuleFill.IMAGE
            s.gradientType != GradientType.NONE && s.gradientStart != null && s.gradientEnd != null -> ModuleFill.LINEAR_GRADIENT
            else -> ModuleFill.SOLID
        }
        val moduleShape = when (s.style) {
            QrStyle.BUBBLE -> ModuleShape.BUBBLE_CLUSTER
            QrStyle.D25 -> ModuleShape.SQUARE
            QrStyle.LINE -> ModuleShape.LINE
            QrStyle.DSJ -> ModuleShape.CONNECTED
            QrStyle.CONNECTED_ORGANIC -> ModuleShape.ORGANIC
            else -> s.dataShape
        }

        // Staged resolution tiering (M-04):
        // - Interactive preview tier: clamped to minOf(size, 512) for smooth 60fps gesture rendering and low memory overhead.
        // - Production export tier: full user-selected resolution (256..4096px).
        // Geometric and subpixel structural isomorphism is guaranteed by QrGeometry module-relative calculations.
        val sanitizedSize = s.outputSize.coerceIn(256, 4096)
        val effectiveSize = if (isPreview) minOf(sanitizedSize, 512) else sanitizedSize

        val baseDesign = QrDesign(
            correction = s.ecChoice,
            moduleStyle = ModuleStyle(
                shape = moduleShape,
                fill = moduleFill,
                // EFQRCode parity: BASIC, D25, and IMAGE use 1.0 data-module scale (or user configured).
                // Other styles use 0.85 as VeilFrame's default.
                scale = when (s.style) {
                    QrStyle.D25 -> s.dataScale
                    QrStyle.IMAGE -> s.imageDataScale
                    else -> s.dataScale
                },
                cornerRadiusFraction = if (moduleShape == ModuleShape.ROUNDED) 0.35f else 0.0f,
                connected = s.style == QrStyle.DSJ
            ),
            eyeStyle = EyeStyle(
                style = s.finderStyle,
                outerColor = if (s.style == QrStyle.BUBBLE) s.finderOuterColor else (s.finderOuterColor ?: s.foreground),
                innerColor = if (s.style == QrStyle.BUBBLE) s.finderInnerColor else (s.finderInnerColor ?: s.foreground)
            ),
            palette = PaletteStyle(
                foreground = s.foreground,
                background = s.background,
                gradientStart = s.gradientStart,
                gradientEnd = s.gradientEnd,
                gradientType = s.gradientType
            ),
            background = if (!s.isAscii && def.supportsBackgroundImage && s.backgroundImage != null) {
                BackgroundStyle.Image(s.backgroundImage, s.backgroundImageAlpha)
            } else {
                BackgroundStyle.Solid(s.background)
            },
            logo = if (s.logo != null || s.logoAnimatedFrames.isNotEmpty()) {
                LogoStyle(
                    bitmap = s.logo ?: s.logoAnimatedFrames.firstOrNull(),
                    source = if (s.logoAnimatedFrames.isNotEmpty()) {
                        ImageSource.Animated(s.logoAnimatedFrames, s.logoFrameDelaysMs)
                    } else if (s.logo != null) {
                        ImageSource.Memory(s.logo)
                    } else null,
                    scaleFraction = s.logoFraction,
                    shape = s.logoShape,
                    borderColor = s.logoBorderColor,
                    borderWidth = s.logoBorderWidth,
                    alpha = s.logoAlpha,
                    scaleMode = s.logoScaleMode
                )
            } else null,
            effects = EffectStyle(
                is25D = def.is25D,
                topColor = s.d25TopColor ?: s.foreground,
                leftColor = s.d25LeftColor,
                rightColor = s.d25RightColor,
                dataHeightRatio = s.d25Depth,
                positionHeightRatio = s.d25PositionDepth
            ),
            depthStyle = DepthStyle(
                depth = s.d25Depth,
                positionDepth = s.d25PositionDepth,
                angleDegrees = s.d25Angle,
                topColor = s.d25TopColor ?: s.foreground,
                leftColor = s.d25LeftColor,
                rightColor = s.d25RightColor
            ),
            timingColor = s.timingColor,
            alignmentColor = s.alignmentColor,
            timingStyle = TimingStyle(
                shape = s.timingShape,
                color = s.timingColor,
                scale = s.timingSize,
                onlyWhite = s.timingOnlyWhite
            ),
            alignmentStyle = AlignmentStyle(
                shape = s.alignShape,
                color = s.alignmentColor,
                scale = s.alignSize,
                onlyWhite = s.alignOnlyWhite
            ),
            lineStyle = LineStyle(
                direction = s.lineDirection,
                thicknessFraction = s.lineThickness,
                lengthFraction = s.lineLengthFraction,
                color = s.lineColor ?: s.foreground,
                positionStyle = s.finderStyle,
                positionSize = s.positionSize,
                positionColor = s.finderOuterColor,
                variant = s.lineVariant,
                accentRingsEnabled = s.lineAccentRings || s.lineVariant == LineVariant.CIRCUIT,
                circuitBridgesEnabled = s.lineCircuitBridges || s.lineVariant == LineVariant.CIRCUIT
            ),
            veilDsjStyle = VeilDsjStyle(
                lineSize = s.dsjLineSize,
                xSize = s.dsjXSize,
                horizontalLineColor = s.dsjHorizontalColor,
                verticalLineColor = s.dsjVerticalColor,
                xColor = s.dsjXColor
            ),
            jitterStyle = RandomJitterStyle(
                seed = s.randomRectSeed,
                scaleJitter = s.randomJitterScale,
                offsetJitter = s.randomJitterOffset,
                colorJitter = s.randomJitterColor
            ),
            clusterStyle = BubbleClusterStyle(
                seed = s.resampleSeed,
                ambientBubbles = s.bubbleAmbient,
                ambientDensity = s.bubbleDensity,
                dataColor = s.bubbleOutlineColor ?: (if (s.style == QrStyle.BUBBLE && s.foreground == Color.BLACK) 0xFF8ED1FC.toInt() else s.foreground),
                dataCenterColor = s.bubbleCenterColor ?: (if (s.style == QrStyle.BUBBLE && s.background == Color.WHITE) 0xFFFFFFFF.toInt() else s.background),
                positionColor = s.bubblePositionColor ?: (if (s.style == QrStyle.BUBBLE && s.foreground == Color.BLACK) 0xFF0693E3.toInt() else s.foreground)
            ),
            veilFunctionStyle = VeilFunctionStyle(
                functionType = s.veilFunctionType,
                dataStyle = s.veilFunctionDataStyle,
                dataColor = s.functionDataColor ?: s.foreground,
                circleColor = s.functionCircleColor ?: s.foreground
            ),
            functionStyle = FunctionStyle(
                type = s.paramFunctionType,
                frequency = s.styleFunctionFrequency,
                amplitude = s.styleFunctionAmplitude,
                seed = s.randomRectSeed
            ),
            compositeStyle = CompositePrimitiveStyle(
                primitives = listOf(ModulePrimitive.CROSS, ModulePrimitive.X),
                lineThickness = s.connectedLineThickness,
                crossScale = 1.0f
            ),
            directionalQuietZone = s.directionalQuietZone,
            quietZoneModules = s.quietZoneChoice ?: s.geometryPolicy.defaultQuietZoneModules(s.style),
            explicitQuietZone = s.quietZoneChoice,
            outputSize = effectiveSize,
            backgroundImage = if (!s.isAscii && def.supportsBackgroundImage) s.backgroundImage else null,
            backgroundImageAlpha = s.backgroundImageAlpha,
            imageFillMode = def.imageFillMode,
            style = s.style,
            allowTransparent = s.imageAllowTransparent,
            // EFQRCode parity: IMAGE data scale defaults to 1.0 (or customized via UI), not hardcoded 0.33.
            imageDataScale = if (s.style == QrStyle.IMAGE) s.imageDataScale else 0.85f,
            dataColorDark = if (s.style == QrStyle.IMAGE_RESAMPLE && s.resampleDataColor != null) {
                s.resampleDataColor!!
            } else if (s.style == QrStyle.IMAGE) {
                s.imageDataDarkColor
            } else {
                s.foreground
            },
            dataColorLight = s.imageDataLightColor,
            positionDarkColor = s.imagePositionDarkColor,
            positionLightColor = s.imagePositionLightColor,
            positionSize = s.positionSize,
            timingDarkColor = s.imageTimingDarkColor,
            timingLightColor = s.imageTimingLightColor,
            timingSize = s.timingSize,
            alignDarkColor = s.imageAlignDarkColor,
            alignLightColor = s.imageAlignLightColor,
            alignSize = s.alignSize,
            imageFillBackgroundColor = s.imageFillBackgroundColor,
            imageFillMaskColor = s.imageFillMaskColor,
            randomRectColor = s.randomRectColor ?: (if (s.style == QrStyle.RANDOM_RECTANGLE && s.foreground == Color.BLACK) 0xFF14AA3C.toInt() else s.foreground),
            imageSource = ImageSourceStyle(
                source = if (s.isAsciiSymbols || !def.supportsSourceImage) null else if (s.animatedFrames.size > 1) {
                    val capped = s.animatedFrames.take(s.maxAnimationFrames)
                    ImageSource.Animated(
                        frames = capped.map { it.bitmap },
                        delaysMs = capped.map { it.durationMs }
                    )
                } else if (s.sourceImage != null) {
                    ImageSource.Memory(s.sourceImage)
                } else null,
                scaleMode = s.sourceImageScaleMode,
                opacity = s.sourceImageOpacity,
                contrast = s.sourceImageContrast,
                exposure = s.sourceImageExposure,
                allowTransparent = s.imageAllowTransparent
            ),
            imageColorStrategy = s.imageColorStrategy,
            backgroundLayer = BackgroundLayer(
                enabled = !s.isAscii && def.supportsBackgroundImage && s.backgroundImage != null,
                color = s.background,
                bitmap = if (!s.isAscii && def.supportsBackgroundImage) s.backgroundImage else null,
                opacity = s.backgroundImageAlpha
            ),
            resampleStyle = ResampleStyle(
                seed = s.resampleSeed,
                backdropBitmap = if (s.style == QrStyle.IMAGE_RESAMPLE && !s.isAscii) s.resampleBackdropImage else null,
                useSourceAsBackdrop = s.style == QrStyle.IMAGE_RESAMPLE && !s.isAscii && s.resampleUseSourceAsBackdrop,
                backdropOpacity = s.resampleBackdropOpacity,
                backdropScaleMode = s.resampleBackdropScaleMode,
                backdropTint = s.resampleBackdropTint,
                backdropCornerRadius = s.resampleBackdropCornerRadius,
                rngMode = s.resampleRngMode,
                ditherMode = s.resampleDitherMode,
                minVersion = s.resampleMinVersion,
                asciiProtection = s.asciiProtection.takeIf { s.isAsciiImage },
                asciiGlyph = s.asciiGlyph.takeIf { s.isAsciiSymbols },
                coloredDither = !s.isAscii && s.resampleColoredDither
            ),
            backdropStyle = BackdropStyle(
                color = s.backdropColor,
                cornerRadius = s.backdropCornerRadius,
                // Keep resample/ASCII images strictly scoped to their own style so they never bleed behind other styles.
                image = when {
                    s.isAscii || !def.supportsBackdropCard -> null
                    s.style == QrStyle.IMAGE_RESAMPLE -> s.backdropImage ?: s.resampleBackdropImage
                    else -> s.backdropImage
                },
                imageAlpha = s.backdropImageAlpha,
                imageScaleMode = s.backdropImageScaleMode,
                fractionalQuietZone = s.fractionalQuietZone
            )
        )
        return if (s.style == QrStyle.IMAGE_RESAMPLE) {
            com.veilframe.app.qr.renderer.ArtisticResampleProfile.applyProfile(baseDesign)
        } else {
            baseDesign
        }
    }

    // --- Structured Form State Updaters ---

    fun updateActivePreset(presetId: Int) {
        editDraft { it.copy(activePresetId = presetId) }
    }

    /**
     * Resets style, colors, and geometry back to defaults while keeping user content,
     * structured form fields, and picked media/animation frames (Audit #04).
     */
    fun resetAppearance() {
        val cur = _state.value
        val fresh = UiState(
            content = cur.content,
            activePresetId = cur.activePresetId,
            plainTextDraft = cur.plainTextDraft,
            wifiSsid = cur.wifiSsid,
            wifiPassword = cur.wifiPassword,
            wifiSecurityPos = cur.wifiSecurityPos,
            wifiHidden = cur.wifiHidden,
            vcardFirst = cur.vcardFirst,
            vcardLast = cur.vcardLast,
            vcardPhone = cur.vcardPhone,
            vcardEmail = cur.vcardEmail,
            vcardOrg = cur.vcardOrg,
            vcardUrl = cur.vcardUrl,
            emailRecipient = cur.emailRecipient,
            emailSubject = cur.emailSubject,
            emailBody = cur.emailBody,
            smsPhone = cur.smsPhone,
            smsBody = cur.smsBody,
            upiVpa = cur.upiVpa,
            upiAmount = cur.upiAmount,
            upiPayeeName = cur.upiPayeeName,
            upiNote = cur.upiNote,
            logo = cur.logo,
            sourceImage = cur.sourceImage,
            backgroundImage = cur.backgroundImage,
            backdropImage = cur.backdropImage,
            resampleBackdropImage = cur.resampleBackdropImage,
            animatedFrames = cur.animatedFrames,
            logoAnimatedFrames = cur.logoAnimatedFrames,
            logoFrameDelaysMs = cur.logoFrameDelaysMs,
            maxAnimationFrames = cur.maxAnimationFrames,
            draftRevision = cur.draftRevision + 1L,
            exportedRevision = null,
        )
        _state.value = fresh
        preRepairSnapshot = null
        regenerate(debounceMs = 0)
    }

    fun updateWifiForm(ssid: String, pass: String, secPos: Int, hidden: Boolean) {
        val cur = _state.value
        editDraft {
            cur.copy(
                wifiSsid = ssid,
                wifiPassword = pass,
                wifiSecurityPos = secPos,
                wifiHidden = hidden,
            )
        }
    }

    fun updateVcardForm(first: String, last: String, phone: String, email: String, org: String, url: String = "") {
        editDraft {
            it.copy(
                vcardFirst = first,
                vcardLast = last,
                vcardPhone = phone,
                vcardEmail = email,
                vcardOrg = org,
                vcardUrl = url
            )
        }
    }

    fun updateEmailForm(recipient: String, subject: String, body: String) {
        editDraft {
            it.copy(
                emailRecipient = recipient,
                emailSubject = subject,
                emailBody = body
            )
        }
    }

    fun updateSmsForm(phone: String, body: String) {
        editDraft {
            it.copy(
                smsPhone = phone,
                smsBody = body
            )
        }
    }

    fun updateUpiForm(vpa: String, amount: String, payeeName: String = "", note: String = "") {
        editDraft {
            it.copy(
                upiVpa = vpa,
                upiAmount = amount,
                upiPayeeName = payeeName,
                upiNote = note
            )
        }
    }

    // --- Style-Specific Updaters ---

    fun updateD25Depth(depth: Float) {
        editDraft { it.copy(d25Depth = depth.coerceIn(0.2f, 2.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateD25PositionDepth(posDepth: Float) {
        editDraft { it.copy(d25PositionDepth = posDepth.coerceIn(0.2f, 2.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateD25Angle(angle: Float) {
        editDraft { it.copy(d25Angle = angle.coerceIn(0f, 90f)) }
        regenerate(debounceMs = 120)
    }

    fun updateD25Colors(leftColor: Int, rightColor: Int) {
        editDraft { it.copy(d25LeftColor = leftColor, d25RightColor = rightColor) }
        regenerate(debounceMs = 0)
    }

    fun updateLineDirection(direction: LineDirection) {
        editDraft { it.copy(lineDirection = direction) }
        regenerate(debounceMs = 0)
    }

    fun updateLineThickness(thickness: Float) {
        editDraft { it.copy(lineThickness = thickness.coerceIn(0.1f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateLineVariant(variant: LineVariant) {
        val currentFinder = _state.value.finderStyle
        val updatedFinder = if (variant == LineVariant.CIRCUIT && currentFinder == FinderStyle.CLASSIC) {
            FinderStyle.PLANETS
        } else {
            currentFinder
        }
        editDraft {
            it.copy(
                lineVariant = variant,
                finderStyle = updatedFinder
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateLineLengthFraction(fraction: Float) {
        editDraft { it.copy(lineLengthFraction = fraction.coerceIn(0.1f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateLineTopology(accentRings: Boolean, circuitBridges: Boolean) {
        editDraft { it.copy(lineAccentRings = accentRings, lineCircuitBridges = circuitBridges) }
        regenerate(debounceMs = 0)
    }

    fun updateDsjSizes(lineSize: Float, xSize: Float) {
        editDraft {
            it.copy(
                dsjLineSize = lineSize.coerceIn(0.1f, 1.0f),
                dsjXSize = xSize.coerceIn(0.1f, 1.0f)
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateDsjLineSize(lineSize: Float) {
        editDraft { it.copy(dsjLineSize = lineSize.coerceIn(0.1f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateDsjXSize(xSize: Float) {
        editDraft { it.copy(dsjXSize = xSize.coerceIn(0.1f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateDsjColors(hColor: Int, vColor: Int, xColor: Int) {
        editDraft {
            it.copy(
                dsjHorizontalColor = hColor,
                dsjVerticalColor = vColor,
                dsjXColor = xColor
            )
        }
        regenerate(debounceMs = 0)
    }

    fun randomizeRandomRectSeed() {
        val newSeed = kotlin.random.Random.nextLong()
        editDraft { it.copy(randomRectSeed = newSeed) }
        regenerate(debounceMs = 0)
    }

    fun updateRandomJitter(scale: Float, offset: Float, color: Float = 0.1f) {
        editDraft {
            it.copy(
                randomJitterScale = scale.coerceIn(0f, 1f),
                randomJitterOffset = offset.coerceIn(0f, 1f),
                randomJitterColor = color.coerceIn(0f, 1f)
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateBubbleCluster(ambient: Boolean, density: Float) {
        editDraft {
            it.copy(
                bubbleAmbient = ambient,
                bubbleDensity = density.coerceIn(0f, 1f)
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateVeilFunction(type: VeilFunctionType, dataStyle: VeilFunctionDataStyle) {
        editDraft { it.copy(veilFunctionType = type, veilFunctionDataStyle = dataStyle) }
        regenerate(debounceMs = 0)
    }

    fun updateParamFunction(type: FunctionType) {
        editDraft { it.copy(paramFunctionType = type) }
        regenerate(debounceMs = 0)
    }

    fun updateConnectedLineThickness(thickness: Float) {
        editDraft { it.copy(connectedLineThickness = thickness.coerceIn(0.05f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun isSourcePhotoRequired(style: QrStyle, sourceImage: Bitmap?): Boolean {
        return QrStyleRegistry.get(style).requiresSourceImage && sourceImage == null &&
            !(style == QrStyle.IMAGE_RESAMPLE && _state.value.isAsciiSymbols)
    }

    fun updateGradient(start: Int?, end: Int?, type: GradientType = GradientType.LINEAR) {
        editDraft { it.copy(gradientStart = start, gradientEnd = end, gradientType = type) }
        regenerate(debounceMs = 0)
    }

    fun updateDirectionalQuietZone(insets: DirectionalInsets?) {
        editDraft { it.copy(directionalQuietZone = insets) }
        regenerate(debounceMs = 0)
    }

    fun updateQuietZone(modules: Int?) {
        editDraft { it.copy(quietZoneChoice = modules) }
        regenerate(debounceMs = 0)
    }

    // --- Geometry & Module Shape / Scale Updaters ---

    fun updateDataShape(shape: ModuleShape) {
        editDraft { it.copy(dataShape = shape) }
        regenerate(debounceMs = 0)
    }

    fun updateDataScale(scale: Float) {
        val clamped = scale.coerceIn(0.1f, 1.0f)
        editDraft {
            it.copy(
                dataScale = clamped,
                imageDataScale = clamped
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateFinderStyle(style: FinderStyle) {
        editDraft { it.copy(finderStyle = style) }
        regenerate(debounceMs = 0)
    }

    fun updateFinderColors(outer: Int?, inner: Int?) {
        editDraft { it.copy(finderOuterColor = outer, finderInnerColor = inner) }
        regenerate(debounceMs = 0)
    }

    fun updateTimingShape(shape: ModuleShape) {
        editDraft { it.copy(timingShape = shape) }
        regenerate(debounceMs = 0)
    }

    fun updateTimingColor(color: Int?) {
        editDraft { it.copy(timingColor = color) }
        regenerate(debounceMs = 0)
    }

    fun updatePositionSize(size: Float) {
        val nonNegative = maxOf(0f, size)
        editDraft {
            it.copy(
                positionSize = nonNegative,
                imagePositionSize = nonNegative
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateTimingSize(size: Float) {
        val nonNegative = maxOf(0f, size)
        editDraft {
            it.copy(
                timingSize = nonNegative,
                imageTimingSize = nonNegative
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateAlignSize(size: Float) {
        val nonNegative = maxOf(0f, size)
        editDraft {
            it.copy(
                alignSize = nonNegative,
                imageAlignSize = nonNegative
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateResampleDataColor(color: Int?) {
        editDraft { it.copy(resampleDataColor = color) }
        regenerate(debounceMs = 0)
    }

    fun updateAsymmetricQuietZone(enabled: Boolean, left: Float = 4f, top: Float = 4f, right: Float = 4f, bottom: Float = 4f) {
        if (!enabled) {
            editDraft {
                it.copy(
                    useAsymmetricQuietZone = false,
                    directionalQuietZone = null,
                    fractionalQuietZone = null
                )
            }
        } else {
            editDraft {
                it.copy(
                    useAsymmetricQuietZone = true,
                    quietZoneLeft = left,
                    quietZoneTop = top,
                    quietZoneRight = right,
                    quietZoneBottom = bottom,
                    directionalQuietZone = DirectionalInsets(left, top, right, bottom),
                    fractionalQuietZone = null
                )
            }
        }
        regenerate(debounceMs = 120)
    }

    fun updateLogoAnimatedFrames(frames: List<Bitmap>, delays: List<Int> = emptyList()) {
        val previous = _state.value
        val cap = previous.maxAnimationFrames.coerceIn(12, 360)
        val cappedFrames = frames.take(cap)
        val cappedDelays = delays.take(cappedFrames.size)
        editDraft {
            previous.copy(
                logo = cappedFrames.firstOrNull(),
                logoAnimatedFrames = cappedFrames,
                logoFrameDelaysMs = cappedDelays,
                repairNotice = null
            )
        }
        val generation = renderGeneration.get()
        (listOfNotNull(previous.logo) + previous.logoAnimatedFrames).distinct().forEach { old ->
            if (cappedFrames.none { it === old }) retireBitmap(old, generation, BitmapOwnership.USER_SUPPLIED)
        }
        regenerate(debounceMs = 0)
    }

    // Strict verification belongs to the requested output, which may differ in
    // resolution or even content from the preview now on screen.
    private fun reportExportFailure(revision: Long, failure: QrError, action: String) {
        _state.update { current ->
            val message = when {
                current.draftRevision != revision ->
                    "The previous QR could not be exported. The current design has changed."
                failure is QrError.Validation.ScanabilityFailed -> "Export rejected: ${failure.reason}"
                else -> "$action failed: ${failure.description}"
            }
            current.copy(saveResult = message, lastSavedUri = null)
        }
    }

    fun saveJpeg() = saveStatic(QrOutputFormat.Jpeg(95))

    fun saveToGallery() = saveStatic(QrOutputFormat.Png)

    fun savePdf() = saveStatic(QrOutputFormat.Pdf())

    private fun saveStatic(format: QrOutputFormat) {
        val requested = _state.value
        val content = requested.content
        if (content.isBlank()) {
            _state.update { it.copy(saveResult = "Content is required to export QR code", isExporting = false) }
            return
        }
        if (exportJob?.isActive == true) return
        exportJob = launchExportJob {
            val design = buildDesignFromState(requested, isPreview = false)
            val result = withContext(Dispatchers.Default) {
                val materialized = ImageSourceLoader.materializeDesign(getApplication(), design)
                QrExporter.saveStatic(getApplication(), content, materialized, requested.generationMode, format)
            }
            when (result) {
                is QrOutputResult.Success -> {
                    val message = when (format) {
                        is QrOutputFormat.Pdf -> "Printable PDF saved to Downloads"
                        else -> {
                            val type = if (format is QrOutputFormat.Jpeg) "JPEG" else "PNG"
                            "$type saved to Gallery (${design.outputSize}x${design.outputSize})"
                        }
                    }
                    _state.update { it.copy(
                        saveResult = message,
                        lastSavedUri = result.value,
                        exportedRevision = requested.draftRevision,
                    ) }
                }
                is QrOutputResult.Failure -> reportExportFailure(
                    requested.draftRevision, result.error, if (format is QrOutputFormat.Pdf) "PDF export" else "Save"
                )
            }
        }
    }

    fun updateAlignShape(shape: ModuleShape) {
        editDraft { it.copy(alignShape = shape) }
        regenerate(debounceMs = 0)
    }

    fun updateAlignmentColor(color: Int?) {
        editDraft { it.copy(alignmentColor = color) }
        regenerate(debounceMs = 0)
    }

    // --- Style Colors & Parameter Updaters ---

    fun updateBubbleColors(outline: Int?, center: Int?, position: Int?) {
        editDraft {
            it.copy(
                bubbleOutlineColor = outline,
                bubbleCenterColor = center,
                bubblePositionColor = position
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateD25TopColor(color: Int?) {
        editDraft { it.copy(d25TopColor = color) }
        regenerate(debounceMs = 0)
    }

    fun updateLineColors(lineColor: Int?, hColor: Int? = null, vColor: Int? = null) {
        editDraft {
            it.copy(
                lineColor = lineColor,
                lineHorizontalColor = hColor,
                lineVerticalColor = vColor
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateLineAccentRings(enabled: Boolean) {
        editDraft { it.copy(lineAccentRings = enabled) }
        regenerate(debounceMs = 0)
    }

    fun updateLineCircuitBridges(enabled: Boolean) {
        editDraft { it.copy(lineCircuitBridges = enabled) }
        regenerate(debounceMs = 0)
    }

    fun updateRandomRectColor(color: Int?) {
        editDraft { it.copy(randomRectColor = color) }
        regenerate(debounceMs = 0)
    }

    fun updateRandomRectSeed(seed: Long) {
        editDraft { it.copy(randomRectSeed = seed) }
        regenerate(debounceMs = 0)
    }

    fun updateRandomJitterColor(color: Float) {
        editDraft { it.copy(randomJitterColor = color.coerceIn(0f, 1f)) }
        regenerate(debounceMs = 120)
    }

    fun updateVeilFunctionDataStyle(dataStyle: VeilFunctionDataStyle) {
        editDraft { it.copy(veilFunctionDataStyle = dataStyle) }
        regenerate(debounceMs = 0)
    }

    fun updateFunctionColors(dataColor: Int?, circleColor: Int?) {
        editDraft { it.copy(functionDataColor = dataColor, functionCircleColor = circleColor) }
        regenerate(debounceMs = 0)
    }

    fun updateStyleFunctionParams(type: FunctionType, freq: Float, amp: Float) {
        editDraft {
            it.copy(
                paramFunctionType = type,
                styleFunctionFrequency = freq.coerceIn(0.1f, 2.0f),
                styleFunctionAmplitude = amp.coerceIn(0.05f, 1.0f)
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateImageFillParams(bgColor: Int, maskColor: Int) {
        editDraft { it.copy(imageFillBackgroundColor = bgColor, imageFillMaskColor = maskColor) }
        regenerate(debounceMs = 0)
    }

    fun updateImageDataColors(darkColor: Int, lightColor: Int) {
        editDraft { it.copy(imageDataDarkColor = darkColor, imageDataLightColor = lightColor) }
        regenerate(debounceMs = 0)
    }

    fun analyzeImageColors(bitmap: Bitmap? = state.value.sourceImage): com.veilframe.app.qr.image.ResolvedImageColors {
        return if (bitmap != null) {
            com.veilframe.app.qr.image.ImageColorAnalyzer.analyze(bitmap)
        } else if (_state.value.animatedFrames.isNotEmpty()) {
            com.veilframe.app.qr.image.ImageColorAnalyzer.analyzeAnimated(_state.value.animatedFrames.map { it.bitmap })
        } else {
            com.veilframe.app.qr.image.ImageColorAnalyzer.analyze(null)
        }
    }

    fun updateImageColorStrategy(strategy: ImageColorStrategy) {
        val nextColors = if (strategy == ImageColorStrategy.ADAPTIVE_PALETTE) {
            val resolved = if (_state.value.sourceImage != null) {
                com.veilframe.app.qr.image.ImageColorAnalyzer.analyze(_state.value.sourceImage)
            } else if (_state.value.animatedFrames.isNotEmpty()) {
                com.veilframe.app.qr.image.ImageColorAnalyzer.analyzeAnimated(_state.value.animatedFrames.map { it.bitmap })
            } else null
            if (resolved != null) Pair(resolved.darkColor, resolved.lightColor) else null
        } else null

        editDraft {
            it.copy(
                imageColorStrategy = strategy,
                imageDataDarkColor = nextColors?.first ?: _state.value.imageDataDarkColor,
                imageDataLightColor = nextColors?.second ?: _state.value.imageDataLightColor
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateImageDataLightTransparent(transparent: Boolean) {
        val lightColor = if (transparent) Color.TRANSPARENT else Color.WHITE
        val allowTrans = if (transparent) true else _state.value.imageAllowTransparent
        editDraft {
            it.copy(
                imageDataLightColor = lightColor,
                imageAllowTransparent = allowTrans,
                repairNotice = null
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateImagePositionParams(darkColor: Int, lightColor: Int, size: Float) {
        val nonNegative = maxOf(0f, size)
        editDraft {
            it.copy(
                imagePositionDarkColor = darkColor,
                imagePositionLightColor = lightColor,
                imagePositionSize = nonNegative,
                positionSize = nonNegative
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateImageTimingParams(darkColor: Int, lightColor: Int, size: Float) {
        val nonNegative = maxOf(0f, size)
        editDraft {
            it.copy(
                imageTimingDarkColor = darkColor,
                imageTimingLightColor = lightColor,
                imageTimingSize = nonNegative,
                timingSize = nonNegative
            )
        }
        regenerate(debounceMs = 120)
    }

    fun updateImageAlignParams(darkColor: Int, lightColor: Int, size: Float) {
        val nonNegative = maxOf(0f, size)
        editDraft {
            it.copy(
                imageAlignDarkColor = darkColor,
                imageAlignLightColor = lightColor,
                imageAlignSize = nonNegative,
                alignSize = nonNegative
            )
        }
        regenerate(debounceMs = 120)
    }

    fun applyImageReferencePreset() {
        editDraft {
            it.copy(
                imageDataScale = 0.35f,
                dataScale = 0.35f,
                imageDataDarkColor = 0xFF39C5BC.toInt(),
                imageDataLightColor = Color.WHITE,
                imageAllowTransparent = true,
                imagePositionDarkColor = 0xFF39C5BC.toInt(),
                imagePositionLightColor = Color.WHITE,
                imageTimingDarkColor = 0xFF39C5BC.toInt(),
                imageTimingLightColor = Color.TRANSPARENT,
                imageAlignDarkColor = 0xFF39C5BC.toInt(),
                imageAlignLightColor = Color.TRANSPARENT,
                repairNotice = null
            )
        }
        regenerate(debounceMs = 0)
    }

    fun applyImageStandardEfDefaults() {
        editDraft {
            it.copy(
                imageDataScale = 1.0f,
                dataScale = 1.0f,
                imageDataDarkColor = Color.BLACK,
                imageDataLightColor = Color.WHITE,
                imageAllowTransparent = false,
                imagePositionDarkColor = Color.BLACK,
                imagePositionLightColor = Color.WHITE,
                imageTimingDarkColor = Color.BLACK,
                imageTimingLightColor = Color.WHITE,
                imageAlignDarkColor = Color.BLACK,
                imageAlignLightColor = Color.WHITE,
                repairNotice = null
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateResampleAdvanced(
        scaleMode: ImageScaleMode,
        tint: Int?,
        cornerRadius: Float,
        rngMode: RngMode
    ) {
        editDraft {
            it.copy(
                resampleBackdropScaleMode = scaleMode,
                resampleBackdropTint = tint,
                resampleBackdropCornerRadius = cornerRadius.coerceIn(0f, 64f),
                resampleRngMode = rngMode
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateBackdrop(color: Int?, cornerRadius: Float, image: Bitmap?, alpha: Float, scaleMode: ImageScaleMode) {
        editDraft {
            it.copy(
                backdropColor = color,
                backdropCornerRadius = cornerRadius.coerceIn(0f, 64f),
                backdropImage = image,
                backdropImageAlpha = alpha.coerceIn(0f, 1f),
                backdropImageScaleMode = scaleMode
            )
        }
        regenerate(debounceMs = 0)
    }

    fun updateBackdropColor(color: Int?) {
        editDraft { it.copy(backdropColor = color) }
        regenerate(debounceMs = 0)
    }

    fun updateBackdropRadius(radius: Float) {
        editDraft { it.copy(backdropCornerRadius = radius.coerceIn(0f, 64f)) }
        regenerate(debounceMs = 120)
    }

    fun updateBackdropImage(image: Bitmap?) {
        val previous = _state.value.backdropImage
        editDraft { it.copy(backdropImage = image) }
        if (previous !== image) retireBitmap(previous, renderGeneration.get(), BitmapOwnership.USER_SUPPLIED)
        regenerate(debounceMs = 0)
    }

    fun updateBackdropImageAlpha(alpha: Float) {
        editDraft { it.copy(backdropImageAlpha = alpha.coerceIn(0f, 1f)) }
        regenerate(debounceMs = 120)
    }

    fun updateBackdropScaleMode(mode: ImageScaleMode) {
        editDraft { it.copy(backdropImageScaleMode = mode) }
        regenerate(debounceMs = 0)
    }

    fun updateResampleBackdropScaleMode(mode: ImageScaleMode) {
        editDraft { it.copy(resampleBackdropScaleMode = mode) }
        regenerate(debounceMs = 0)
    }

    fun updateResampleBackdropTint(tint: Int?) {
        editDraft { it.copy(resampleBackdropTint = tint) }
        regenerate(debounceMs = 0)
    }

    fun updateResampleBackdropRadius(radius: Float) {
        editDraft { it.copy(resampleBackdropCornerRadius = radius.coerceIn(0f, 64f)) }
        regenerate(debounceMs = 120)
    }

    fun updateResampleRngMode(mode: RngMode) {
        editDraft { it.copy(resampleRngMode = mode) }
        regenerate(debounceMs = 0)
    }

    fun updateResampleDitherMode(mode: ResampleDitherMode) {
        editDraft { it.copy(resampleDitherMode = mode) }
        regenerate(debounceMs = 0)
    }

    fun updateResampleColoredDither(enabled: Boolean) {
        editDraft { it.copy(resampleColoredDither = enabled) }
        regenerate(debounceMs = 0)
    }

    fun updateResampleMinVersion(minVersion: Int) {
        val clamped = minVersion.coerceIn(1, 10)
        if (_state.value.resampleMinVersion == clamped) return
        editDraft { it.copy(resampleMinVersion = clamped) }
        regenerate(debounceMs = 120)
    }

    fun updateLogoShape(shape: LogoShape) {
        editDraft { it.copy(logoShape = shape) }
        regenerate(debounceMs = 0)
    }

    fun updateLogoAlpha(alpha: Float) {
        editDraft { it.copy(logoAlpha = alpha.coerceIn(0.1f, 1.0f)) }
        regenerate(debounceMs = 120)
    }

    fun updateLogoBorderWidth(width: Float) {
        editDraft { it.copy(logoBorderWidth = width.coerceIn(0f, 32f)) }
        regenerate(debounceMs = 120)
    }

    fun updateLogoBorderColor(color: Int?) {
        editDraft { it.copy(logoBorderColor = color) }
        regenerate(debounceMs = 0)
    }

    fun updateLogoScaleMode(mode: ImageScaleMode) {
        editDraft { it.copy(logoScaleMode = mode) }
        regenerate(debounceMs = 0)
    }

    // --- Export Actions (Serialized with single-flight Job execution) ---

    fun saveSvg() {
        val requested = _state.value
        val content = requested.content
        if (content.isBlank()) {
            _state.value = _state.value.copy(
                saveResult = "Content is required to export QR code",
                isExporting = false
            )
            return
        }
        if (exportJob?.isActive == true) return
        exportJob = launchExportJob {
            val exportDesign = buildDesignFromState(requested, isPreview = false)
            val mode = requested.generationMode
            val effectiveExportDesign = QrGenerator.effectiveDesignForMode(exportDesign, mode)
            val matrix = withContext(Dispatchers.Default) {
                QrGenerator.generateMatrix(content, effectiveExportDesign, mode = mode)
            }
            val exportResult = withContext(Dispatchers.IO) {
                QrExporter.saveSvgTyped(getApplication(), matrix, effectiveExportDesign, content)
            }
            _state.value = _state.value.copy(
                saveResult = if (exportResult.isSuccess) {
                    "Vector SVG saved to Downloads"
                } else {
                    "SVG export rejected: ${exportResult.errorOrNull()?.description}"
                },
                lastSavedUri = exportResult.getOrNull(),
                exportedRevision = if (exportResult.isSuccess) requested.draftRevision else _state.value.exportedRevision,
            )
        }
    }

    internal fun resolveExportFrames(
        s: UiState,
        def: com.veilframe.app.qr.registry.QrStyleDefinition,
        repeatStaticCount: Int = 1,
        repeatStaticDurationMs: Int = 100,
    ): List<QrFrame> {
        val hasSourceAnim = !s.isAsciiSymbols && def.supportsAnimatedSource && s.animatedFrames.isNotEmpty()
        val hasLogoAnim = def.supportsAnimatedLogo && s.logoAnimatedFrames.isNotEmpty()
        return when {
            hasSourceAnim -> s.animatedFrames.take(s.maxAnimationFrames)
            hasLogoAnim -> s.logoAnimatedFrames.mapIndexed { idx, bmp ->
                QrFrame(bmp, s.logoFrameDelaysMs.getOrElse(idx) { s.logoFrameDelaysMs.lastOrNull() ?: 100 })
            }.take(s.maxAnimationFrames)
            else -> {
                val baseBmp = if (def.supportsSourceImage) s.sourceImage ?: s.backgroundImage else null
                if (baseBmp != null) List(repeatStaticCount) { QrFrame(baseBmp, repeatStaticDurationMs) } else emptyList()
            }
        }
    }

    internal fun attachExportSourceFrames(
        exportDesign: QrDesign,
        frames: List<QrFrame>,
        hasSourceAnim: Boolean,
        hasLogoAnim: Boolean,
        attachStaticHold: Boolean,
    ): QrDesign {
        // Q01: Always apply the immutable capped frame plan (and static-photo hold frames for MP4 export).
        val shouldAttach = hasSourceAnim || (attachStaticHold && !hasLogoAnim && frames.isNotEmpty())
        return if (shouldAttach) {
            exportDesign.copy(
                imageSource = exportDesign.imageSource.copy(
                    source = ImageSource.Animated(frames.map { it.bitmap }, frames.map { it.durationMs }),
                    overrideAnimatedFrames = null,
                )
            )
        } else {
            exportDesign
        }
    }

    fun saveGif() {
        val requested = _state.value
        val content = requested.content
        if (content.isBlank()) {
            _state.value = _state.value.copy(
                saveResult = "Content is required to export QR code",
                isExporting = false
            )
            return
        }
        if (exportJob?.isActive == true) return
        exportJob = launchExportJob {
            val s = requested
            val def = com.veilframe.app.qr.registry.QrStyleRegistry.get(s.style)
            val exportDesign = buildDesignFromState(s, isPreview = false)
            val hasSourceAnim = !s.isAsciiSymbols && def.supportsAnimatedSource && s.animatedFrames.isNotEmpty()
            val hasLogoAnim = def.supportsAnimatedLogo && s.logoAnimatedFrames.isNotEmpty()
            val frames = resolveExportFrames(s, def)

            if (frames.isEmpty()) {
                _state.value = _state.value.copy(
                    saveResult = "GIF export requires a photo, background image, or animated frames"
                )
                return@launchExportJob
            }

            val designWithFrames = attachExportSourceFrames(
                exportDesign = exportDesign,
                frames = frames,
                hasSourceAnim = hasSourceAnim,
                hasLogoAnim = hasLogoAnim,
                attachStaticHold = false,
            )

            val exportResult = withContext(Dispatchers.IO) {
                QrExporter.exportTyped(
                    getApplication(),
                    content,
                    designWithFrames,
                    QrOutputFormat.Gif(),
                    mode = s.generationMode,
                    verifyAllAnimationFrames = s.verifyAllAnimationFrames,
                )
            }
            val gifMsg = when {
                !exportResult.isSuccess -> "GIF export failed: ${exportResult.errorOrNull()?.description}"
                hasSourceAnim && hasLogoAnim -> "Animated GIF saved to Gallery"
                else -> "Animated GIF saved to Gallery (${frames.size} frames)"
            }
            _state.value = _state.value.copy(
                saveResult = gifMsg,
                lastSavedUri = exportResult.getOrNull(),
                exportedRevision = if (exportResult.isSuccess) requested.draftRevision else _state.value.exportedRevision,
            )
        }
    }

    fun saveVideo() {
        val requested = _state.value
        val content = requested.content
        if (content.isBlank()) {
            _state.value = _state.value.copy(
                saveResult = "Content is required to export QR code",
                isExporting = false
            )
            return
        }
        if (exportJob?.isActive == true) return
        exportJob = launchExportJob {
            val s = requested
            val def = com.veilframe.app.qr.registry.QrStyleRegistry.get(s.style)
            val exportDesign = buildDesignFromState(s, isPreview = false)
            val hasSourceAnim = !s.isAsciiSymbols && def.supportsAnimatedSource && s.animatedFrames.isNotEmpty()
            val hasLogoAnim = def.supportsAnimatedLogo && s.logoAnimatedFrames.isNotEmpty()
            val frames = resolveExportFrames(s, def, repeatStaticCount = 15, repeatStaticDurationMs = 66)

            if (frames.isEmpty()) {
                _state.value = _state.value.copy(
                    saveResult = "Video export requires a photo, background image, or video frames"
                )
                return@launchExportJob
            }

            val designWithFrames = attachExportSourceFrames(
                exportDesign = exportDesign,
                frames = frames,
                hasSourceAnim = hasSourceAnim,
                hasLogoAnim = hasLogoAnim,
                attachStaticHold = true,
            )

            val exportResult = withContext(Dispatchers.IO) {
                QrExporter.exportTyped(
                    getApplication(),
                    content,
                    designWithFrames,
                    QrOutputFormat.Video(fps = 15, container = QrOutputFormat.VideoContainer.MP4),
                    mode = s.generationMode,
                    verifyAllAnimationFrames = s.verifyAllAnimationFrames,
                )
            }
            _state.value = _state.value.copy(
                saveResult = if (exportResult.isSuccess) "MP4 Video saved to Movies" else "Video export failed: ${exportResult.errorOrNull()?.description}",
                lastSavedUri = exportResult.getOrNull(),
                exportedRevision = if (exportResult.isSuccess) requested.draftRevision else _state.value.exportedRevision,
            )
        }
    }

    fun saveAnimatedSvg() {
        val requested = _state.value
        val content = requested.content
        if (content.isBlank()) {
            _state.value = _state.value.copy(
                saveResult = "Content is required to export QR code",
                isExporting = false
            )
            return
        }
        if (exportJob?.isActive == true) return
        exportJob = launchExportJob {
            val s = requested
            val def = com.veilframe.app.qr.registry.QrStyleRegistry.get(s.style)
            val exportDesign = buildDesignFromState(s, isPreview = false)
            val hasSourceAnim = !s.isAsciiSymbols && def.supportsAnimatedSource && s.animatedFrames.isNotEmpty()
            val hasLogoAnim = def.supportsAnimatedLogo && s.logoAnimatedFrames.isNotEmpty()
            val frames = resolveExportFrames(s, def)

            if (frames.isEmpty()) {
                _state.value = _state.value.copy(
                    saveResult = "Animated SVG requires frames"
                )
                return@launchExportJob
            }

            val designWithFrames = if (exportDesign.imageSource.source !is ImageSource.Animated && hasSourceAnim) {
                exportDesign.copy(
                    imageSource = exportDesign.imageSource.copy(
                        source = ImageSource.Animated(frames.map { it.bitmap }, frames.map { it.durationMs })
                    )
                )
            } else exportDesign

            val exportResult = withContext(Dispatchers.IO) {
                QrExporter.exportTyped(getApplication(), content, designWithFrames, QrOutputFormat.Svg, mode = s.generationMode)
            }
            _state.value = _state.value.copy(
                saveResult = if (exportResult.isSuccess) "Animated SVG saved to Downloads" else "Animated SVG export failed: ${exportResult.errorOrNull()?.description}",
                lastSavedUri = exportResult.getOrNull(),
                exportedRevision = if (exportResult.isSuccess) requested.draftRevision else _state.value.exportedRevision,
            )
        }
    }

    fun share() = shareWithRenderer { app,content,design,mode ->
        QrGenerator.generateStrictWithResult(app,content,design,mode=mode)
    }

    /** Inject the strict renderer at the ownership boundary, so failure
     * paths can be verified without relying on a broken headless Bitmap. */
    internal fun shareWithRenderer(render: (Application,String,QrDesign,GenerationMode)->QrRenderResult) {
        val requested=_state.value
        val content = requested.content
        if (content.isBlank()) {
            _state.value = _state.value.copy(
                saveResult = "Content is required to share QR code",
                isExporting = false
            )
            return
        }
        if (exportJob?.isActive == true) return
        exportJob = launchExportJob {
            val exportDesign = buildDesignFromState(requested, isPreview = false)
            val mode = requested.generationMode
            val result = QrExporter.withVerifiedOutput(
                content, exportDesign,
                render = { candidate ->
                    withContext(Dispatchers.Default) { render(getApplication(), content, candidate, mode) }
                },
                release = { bitmap ->
                    if (bitmap !== _state.value.bitmap && bitmap !== preRepairSnapshot?.bitmap) bitmap.recycle()
                },
            ) { bitmap, verified ->
                QrExporter.shareVerifiedRaster(getApplication(), bitmap, content, verified.design, verified.matrix)
            }
            if (result is QrOutputResult.Failure) {
                reportExportFailure(requested.draftRevision, result.error, "Share")
            }
        }
    }

    fun clearSaveResult() {
        _state.value = _state.value.copy(saveResult = null, lastSavedUri = null)
    }

    fun clearRepairNotice() {
        _state.value = _state.value.copy(repairNotice = null)
    }
}
