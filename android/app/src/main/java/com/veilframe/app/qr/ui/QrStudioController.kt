package com.veilframe.app.qr.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import com.veilframe.app.qr.scanner.QrScanner
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.qr.AnimatedMediaHelper
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.model.ErrorCorrectionChoice
import com.veilframe.app.qr.model.FinderStyle
import com.veilframe.app.qr.model.FunctionType
import com.veilframe.app.qr.model.GradientType
import com.veilframe.app.qr.model.ImageColorStrategy
import com.veilframe.app.qr.model.ImageScaleMode
import com.veilframe.app.qr.model.LineDirection
import com.veilframe.app.qr.model.LineVariant
import com.veilframe.app.qr.model.LogoShape
import com.veilframe.app.qr.model.ModuleShape
import com.veilframe.app.qr.model.QrFrame
import com.veilframe.app.qr.model.QrPresetFormatter
import com.veilframe.app.qr.renderer.RngMode
import com.veilframe.app.qr.model.VeilFunctionDataStyle
import com.veilframe.app.qr.model.VeilFunctionType
import com.veilframe.app.qr.scanner.PayloadParser
import com.veilframe.app.qr.scanner.QrAction
import com.veilframe.app.qr.scanner.action.QrActionExecutor
import com.veilframe.app.ui.motion.VeilFrameInteraction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Modern View-based secondary workspace controller for QR Studio.
 * Completely eliminates legacy Fragments and ViewPager2, while preserving 100% of the
 * artistic generator controls, customization parameters, animation capabilities, and camera scanner features.
 */
class QrStudioController(
    internal val activity: AppCompatActivity,
    val composeView: ComposeView,
    internal val vm: QrStudioViewModel,
    internal val onNavigateBack: () -> Unit
) : ToolWorkStateContract {

    val root: View get() = composeView

    enum class Mode {
        GENERATE,
        SCAN
    }

    internal var currentMode: Mode = Mode.GENERATE
    private val isScannerModeState = androidx.compose.runtime.mutableStateOf(false)
    private val sessionEpochState = androidx.compose.runtime.mutableIntStateOf(0)

    // =========================================================================
    // 1. GENERATE STATE & JOBS
    // =========================================================================
    internal var previewAnimJob: Job? = null
    internal var activePreviewFrames: List<QrFrame>? = null
    internal val mediaRequests = QrMediaRequestGate()
    private val mediaJobs = mutableMapOf<QrMediaSlot, Job>()
    internal var lastAnimatedSourceUri: Uri?
        get() = vm.animatedSourceUri
        set(value) { vm.animatedSourceUri = value }
    internal var lastAnimatedLogoUri: Uri?
        get() = vm.animatedLogoUri
        set(value) { vm.animatedLogoUri = value }
    internal var isProgrammaticUiUpdate = false
    internal var isUpdatingUpiAmount = false
    internal val MAX_UPI_AMOUNT = 100000f
    internal var lastAnnouncedScanReady: Boolean? = null

    // =========================================================================
    // 2. SCANNER STATE
    // =========================================================================
    internal enum class CameraUiState {
        INITIALIZING,
        PERMISSION_REQUIRED,
        PERMISSION_DENIED,
        READY,
        ERROR,
        RESULT_PRESENTED
    }

    internal var currentUiState: CameraUiState = CameraUiState.INITIALIZING
    internal var scannerUiState by androidx.compose.runtime.mutableStateOf(
        com.veilframe.app.ui.compose.qr.QrScannerUiState(),
    )
    internal var attachedPreviewView: PreviewView? = null
    internal val cameraExecutor = Executors.newSingleThreadExecutor()
    internal val cameraRequests = QrCameraRequestGate()
    internal var galleryJob: Job? = null
    internal var boundPreview: Preview? = null
    internal var boundAnalysis: ImageAnalysis? = null
    internal var destroyed = false
        private set

    internal fun acceptsCameraCallback(token: Long): Boolean =
        !destroyed && currentMode == Mode.SCAN && cameraRequests.isCurrent(token)
    internal var cameraProvider: ProcessCameraProvider? = null
    internal var activeCamera: Camera? = null
    internal var activeQrScanner: QrScanner? = null
    internal var isTorchOn: Boolean = false
    internal var isScanningPaused: Boolean = false
    internal var currentScannedAction: QrAction? = null
    internal var isPasswordMasked: Boolean = true
    internal var scaleGestureDetector: ScaleGestureDetector? = null

    internal var hasRequestedPermissionOnce: Boolean
        get() = activity.getSharedPreferences("qr_scan_prefs", Context.MODE_PRIVATE).getBoolean("has_req_cam", false)
        set(value) {
            activity.getSharedPreferences("qr_scan_prefs", Context.MODE_PRIVATE).edit { putBoolean("has_req_cam", value) }
        }

    // =========================================================================
    // 3. MEDIA & PERMISSION HANDLERS (Invoked by MainActivityLaunchers)
    // =========================================================================
    fun onCameraPermissionResult(isGranted: Boolean) {
        hasRequestedPermissionOnce = true
        if (!destroyed && currentMode == Mode.SCAN) checkPermissionState()
    }

    fun handleGalleryDecode(uri: Uri?) {
        if (destroyed || currentMode != Mode.SCAN) return
        val request = cameraRequests.pendingGallery ?: return
        if (uri == null) {
            cameraRequests.finishGallery(request)
            activeQrScanner?.resumeAnalysis()
            return
        }
        galleryJob = activity.lifecycleScope.launch(Dispatchers.IO) {
            val raw = try {
                decodeGalleryUri(activity, uri)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                if (destroyed || currentMode != Mode.SCAN || !cameraRequests.finishGallery(request)) return@withContext
                galleryJob = null
                if (!raw.isNullOrBlank()) {
                    handleScanResult(raw)
                } else {
                    activeQrScanner?.resumeAnalysis()
                    Snackbar.make(composeView, "No QR code found in image", Snackbar.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun handleLogoSelected(uri: Uri) = importMedia(QrMediaSlot.LOGO, uri)
    fun handleSourceSelected(uri: Uri) = importMedia(QrMediaSlot.SOURCE, uri)
    fun handleBackdropSelected(uri: Uri) = importMedia(QrMediaSlot.BACKDROP, uri)
    fun handleBgImageSelected(uri: Uri) = importMedia(QrMediaSlot.BACKGROUND, uri)
    fun handleResampleBackdropSelected(uri: Uri) = importMedia(QrMediaSlot.RESAMPLE_BACKDROP, uri)

    private fun importMedia(slot: QrMediaSlot, uri: Uri) {
        if (destroyed || currentMode != Mode.GENERATE) return
        val request = mediaRequests.begin(slot)
        mediaJobs.remove(slot)?.cancel()
        val limit = vm.state.value.maxAnimationFrames
        mediaJobs[slot] = activity.lifecycleScope.launch(Dispatchers.IO) {
            var frames = emptyList<QrFrame>()
            var bitmap: Bitmap? = null
            var adopted = false
            try {
                val animatedSlot = slot == QrMediaSlot.LOGO || slot == QrMediaSlot.SOURCE
                if (animatedSlot) {
                    val kind = AnimatedMediaHelper.detectMediaKind(activity, uri)
                    if (kind != AnimatedMediaHelper.MediaKind.STATIC_IMAGE) {
                        frames = AnimatedMediaHelper.extractFrames(activity, uri, maxFrames = limit)
                    }
                }
                if (frames.isEmpty()) {
                    val size = if (slot == QrMediaSlot.LOGO) 512 else 1024
                    bitmap = decodeSampledBitmapFromUri(activity, uri, size, size)
                }
                withContext(Dispatchers.Main) {
                    if (destroyed || !mediaRequests.isCurrent(slot, request)) return@withContext
                    val first = frames.firstOrNull()?.bitmap ?: bitmap
                    if (first == null) {
                        Toast.makeText(activity, "Could not load media: unsupported or corrupt file", Toast.LENGTH_SHORT).show()
                        return@withContext
                    }
                    // Transfer ownership before any ViewModel mutation. Only the ViewModel
                    // may retire adopted bitmaps, including during render/export cancellation.
                    adopted = true
                    when (slot) {
                        QrMediaSlot.LOGO -> {
                            lastAnimatedLogoUri = uri.takeIf { frames.size > 1 }
                            if (frames.size > 1) vm.updateLogoAnimatedFrames(frames.map { it.bitmap }, frames.map { it.durationMs })
                            else vm.updateLogo(first)
                        }
                        QrMediaSlot.SOURCE -> {
                            lastAnimatedSourceUri = uri.takeIf { frames.size > 1 }
                            if (frames.size > 1) vm.updateAnimatedFrames(frames)
                            else vm.updateSourceImage(first)
                        }
                        QrMediaSlot.BACKDROP -> vm.updateBackdropImage(first)
                        QrMediaSlot.BACKGROUND -> vm.updateBackgroundImage(first)
                        QrMediaSlot.RESAMPLE_BACKDROP -> vm.updateResampleBackdropImage(first)
                    }
                    if (frames.size > 1) Toast.makeText(activity, "Imported animation (${frames.size} frames)", Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                withContext(Dispatchers.Main) {
                    if (!destroyed && mediaRequests.isCurrent(slot, request)) {
                        Toast.makeText(activity, "Could not load media", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                if (!adopted) {
                    bitmap?.recycle()
                    frames.map { it.bitmap }.distinct().forEach { if (!it.isRecycled) it.recycle() }
                }
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (mediaRequests.isCurrent(slot, request)) mediaJobs.remove(slot)
                    mediaRequests.finish(slot, request)
                }
            }
        }
    }

    private fun retireAllMediaImports() {
        mediaRequests.retireAll()
        mediaJobs.values.forEach { it.cancel() }
        mediaJobs.clear()
    }

    internal fun retireMediaImport(slot: QrMediaSlot) {
        mediaRequests.retire(slot)
        mediaJobs.remove(slot)?.cancel()
        when (slot) {
            QrMediaSlot.LOGO -> lastAnimatedLogoUri = null
            QrMediaSlot.SOURCE -> lastAnimatedSourceUri = null
            else -> Unit
        }
    }

    internal fun decodeSampledBitmapFromUri(
        context: Context,
        uri: Uri,
        reqWidth: Int,
        reqHeight: Int
    ): Bitmap? {
        return try {
            val cr = context.contentResolver
            val decoded = try {
                // ImageDecoder handles all WebP variants (VP8/VP8L/VP8X/alpha), HEIC, AVIF, and EXIF rotation.
                val source = android.graphics.ImageDecoder.createSource(cr, uri)
                android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val sample = qrMediaSampleSize(info.size.width, info.size.height, reqWidth, reqHeight)
                    decoder.setTargetSampleSize(sample)
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val input = cr.openInputStream(uri) ?: return null
                input.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = qrMediaSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) } ?: return null
            }
            if (decoded.width > reqWidth || decoded.height > reqHeight) {
                val scale = minOf(reqWidth.toFloat() / decoded.width, reqHeight.toFloat() / decoded.height)
                val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                if (scaled !== decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun decodeGalleryUri(context: Context, uri: Uri): String? =
        com.veilframe.app.qr.scanner.QrGalleryRecovery.decode(context, uri)

    init {
        // The ViewModel is the in-memory draft owner. Do not serialize QR payloads or
        // Wi-Fi passwords through Android's automatic child-view state saving.
        composeView.isSaveFromParentEnabled = false
        VeilFrameInteraction.bindWorkspace(composeView)
        initScaleGestureDetector()
        bindUnifiedComposeWorkspace()
        observeNotifications()
    }

    // =========================================================================
    // 4. UNIFIED COMPOSE M3 EXPRESSIVE WORKSPACE (Header + Design + Scanner)
    // =========================================================================
    private fun bindUnifiedComposeWorkspace() {
        val actions = com.veilframe.app.ui.compose.qr.QrStudioActions(
            onNavigateBack = onNavigateBack,
            onReset = {
                discardAndReleaseAllResources()
                Toast.makeText(activity, "Reset QR settings to default", Toast.LENGTH_SHORT).show()
            },
            onSwitchMode = { scanner -> switchMode(if (scanner) Mode.SCAN else Mode.GENERATE) },
            onPickColor = { initial, contrastAgainst, isFg, onPicked ->
                pickColor(initial, contrastAgainst, isFg, onPicked)
            },
            onPickLogo = { (activity as? MainActivity)?.launchers?.launchQrLogoPicker() },
            onPickAnimatedLogo = { (activity as? MainActivity)?.launchers?.launchQrAnimatedLogoPicker() },
            onRemoveLogo = { retireMediaImport(QrMediaSlot.LOGO); vm.removeLogo() },
            onPickSource = { (activity as? MainActivity)?.launchers?.launchQrSourceImagePicker() },
            onPickAnimatedSource = { (activity as? MainActivity)?.launchers?.launchQrAnimatedSourcePicker() },
            onRemoveSource = { retireMediaImport(QrMediaSlot.SOURCE); vm.removeSourceImage() },
            onPickBgPhoto = { (activity as? MainActivity)?.launchers?.launchQrBgImagePicker() },
            onRemoveBgPhoto = { retireMediaImport(QrMediaSlot.BACKGROUND); vm.removeBackgroundImage() },
            onPickBackdrop = { (activity as? MainActivity)?.launchers?.launchQrBackdropPicker() },
            onRemoveBackdrop = { retireMediaImport(QrMediaSlot.BACKDROP); vm.updateBackdropImage(null) },
            onPickResampleBackdrop = { (activity as? MainActivity)?.launchers?.launchQrResampleBackdropPicker() },
            onRemoveResampleBackdrop = { retireMediaImport(QrMediaSlot.RESAMPLE_BACKDROP); vm.removeResampleBackdropImage() },
            onClearAnimation = {
                retireMediaImport(QrMediaSlot.SOURCE)
                retireMediaImport(QrMediaSlot.LOGO)
                vm.clearAnimation()
                Toast.makeText(activity, "Animation cleared", Toast.LENGTH_SHORT).show()
            },
            onReimportAnimatedMediaForLimit = {
                lastAnimatedSourceUri?.let(::handleSourceSelected)
                lastAnimatedLogoUri?.let(::handleLogoSelected)
            },
            onAutoRepair = { vm.autoRepair() },
            onToggleScanDetails = { vm.toggleScanDetailsExpanded() },
            onSavePng = { vm.saveToGallery() },
            onSaveSvg = { vm.saveSvg() },
            onSaveJpeg = { vm.saveJpeg() },
            onSavePdf = { vm.savePdf() },
            onSaveGif = {
                if (mediaJobs[QrMediaSlot.SOURCE]?.isActive == true || mediaJobs[QrMediaSlot.LOGO]?.isActive == true) {
                    Toast.makeText(activity, "Wait for animated media update to finish before saving.", Toast.LENGTH_SHORT).show()
                } else {
                    vm.saveGif()
                }
            },
            onSaveVideo = {
                if (mediaJobs[QrMediaSlot.SOURCE]?.isActive == true || mediaJobs[QrMediaSlot.LOGO]?.isActive == true) {
                    Toast.makeText(activity, "Wait for animated media update to finish before saving.", Toast.LENGTH_SHORT).show()
                } else {
                    vm.saveVideo()
                }
            },
            onSaveAnimatedSvg = {
                if (mediaJobs[QrMediaSlot.SOURCE]?.isActive == true || mediaJobs[QrMediaSlot.LOGO]?.isActive == true) {
                    Toast.makeText(activity, "Wait for animated media update to finish before saving.", Toast.LENGTH_SHORT).show()
                } else {
                    vm.saveAnimatedSvg()
                }
            },
            onShare = { vm.share() },
        )

        composeView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val qrUiState = vm.state.collectAsState().value
                val scannerMode = isScannerModeState.value
                com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme(context = activity) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        com.veilframe.app.ui.compose.qr.QrStudioHeader(
                            isScannerMode = scannerMode,
                            onBack = { onNavigateBack() },
                            onResetAppearance = {
                                vm.resetAppearance()
                                Toast.makeText(activity, "Appearance reset; content and media kept", Toast.LENGTH_SHORT).show()
                            },
                            onClearDraft = {
                                discardAndReleaseAllResources()
                                Toast.makeText(activity, "Draft cleared", Toast.LENGTH_SHORT).show()
                            },
                            isExporting = qrUiState.isExporting,
                            onSelectScanner = { scanner -> switchMode(if (scanner) Mode.SCAN else Mode.GENERATE) },
                        )
                        Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                            AnimatedContent(
                                targetState = scannerMode,
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "qr_studio_mode",
                            ) { isScan ->
                                if (isScan) {
                                    ScannerContent()
                                } else {
                                    com.veilframe.app.ui.compose.qr.QrStudioDesignScreen(
                                        vm = vm,
                                        actions = actions,
                                        sessionEpoch = sessionEpochState.intValue,
                                        isVisible = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun switchMode(mode: Mode) {
        if (currentMode == mode) return
        currentMode = mode
        isScannerModeState.value = (mode == Mode.SCAN)
        if (mode == Mode.GENERATE) {
            stopCamera()
        } else {
            checkPermissionState()
        }
    }

    private fun observeNotifications() {
        var lastShownError: String? = null
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { state ->
                    val isScanValid = state.scanabilityReport?.isScanReady
                    if (isScanValid != null && lastAnnouncedScanReady != isScanValid) {
                        lastAnnouncedScanReady = isScanValid
                    }
                    state.repairNotice?.let { notice ->
                        Snackbar.make(composeView, "Auto-Repair: $notice", Snackbar.LENGTH_LONG)
                            .setAction("Undo") { vm.undoAutoRepair() }
                            .show()
                        vm.clearRepairNotice()
                    }
                    state.saveResult?.let { msg ->
                        val snackbar = Snackbar.make(composeView, msg, Snackbar.LENGTH_LONG)
                        val uriToView = state.lastSavedUri
                        if (uriToView != null) {
                            snackbar.setAction("View") {
                                try {
                                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uriToView, activity.contentResolver.getType(uriToView) ?: "image/*")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    activity.startActivity(viewIntent)
                                } catch (_: Exception) {
                                    Toast.makeText(activity, "No application found to view file", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        snackbar.show()
                        vm.clearSaveResult()
                    }
                    val err = state.errorMessage
                    if (err == null) {
                        lastShownError = null
                    } else if (err != lastShownError) {
                        lastShownError = err
                        Snackbar.make(composeView, err, Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    internal fun showColorPaletteDialog(isForeground: Boolean) {
        val currentColor = if (isForeground) vm.state.value.foreground else vm.state.value.background
        val oppositeColor = if (isForeground) vm.state.value.background else vm.state.value.foreground
        QrColorPickerDialog(
            context = activity,
            initialColor = currentColor,
            contrastAgainstColor = oppositeColor,
            isForeground = isForeground
        ) { selectedColor ->
            if (isForeground) {
                vm.updateForeground(selectedColor)
            } else {
                vm.updateBackground(selectedColor)
            }
        }.show()
    }

    internal fun pickColor(
        initialColor: Int,
        contrastAgainstColor: Int = Color.WHITE,
        isForeground: Boolean = true,
        onColorPicked: (Int) -> Unit
    ) {
        QrColorPickerDialog(
            context = activity,
            initialColor = initialColor,
            contrastAgainstColor = contrastAgainstColor,
            isForeground = isForeground,
            onColorSelected = onColorPicked
        ).show()
    }


    // =========================================================================
    // 8. TOOL WORK STATE CONTRACT IMPLEMENTATION
    // =========================================================================
    override fun hasPickedMedia(): Boolean {
        val s = vm.state.value
        return s.logo != null ||
            s.backgroundImage != null ||
            s.sourceImage != null ||
            s.backdropImage != null ||
            s.resampleBackdropImage != null ||
            s.animatedFrames.isNotEmpty() ||
            s.logoAnimatedFrames.isNotEmpty()
    }

    override fun hasUnsavedWork(): Boolean = vm.state.value.hasUnsavedDraft(hasPickedMedia())

    override fun needsDiscardPrompt(): Boolean = hasUnsavedWork()

    override val isProcessing: Boolean
        get() = vm.state.value.isExporting || mediaRequests.hasPending

    fun startFreshSession() {
        discardAndReleaseAllResources()
    }

    override fun discardAndReleaseAllResources() {
        retireAllMediaImports()
        previewAnimJob?.cancel()
        previewAnimJob = null
        activePreviewFrames = null
        lastAnimatedSourceUri = null
        lastAnimatedLogoUri = null
        lastAnnouncedScanReady = null
        vm.terminateSession()
        sessionEpochState.intValue += 1
        switchMode(Mode.GENERATE)
        stopCamera()
    }


    fun canHandleInnerBack(): Boolean = currentMode == Mode.SCAN

    fun handleBackPressed(): Boolean {
        if (currentMode == Mode.SCAN) {
            if (currentUiState == CameraUiState.RESULT_PRESENTED) {
                dismissScanResult()
                return true
            }
            switchMode(Mode.GENERATE)
            return true
        }
        return false
    }

    internal fun Slider?.setSnappedValue(raw: Float) {
        val slider = this ?: return
        val min = slider.valueFrom
        val max = slider.valueTo
        val step = slider.stepSize
        val clamped = raw.coerceIn(min, max)
        val snapped = if (step > 0f) {
            val minBd = java.math.BigDecimal(min.toString())
            val maxBd = java.math.BigDecimal(max.toString())
            val stepBd = java.math.BigDecimal(step.toString())
            val clampedBd = java.math.BigDecimal(clamped.toString())
            val nSteps = clampedBd.subtract(minBd)
                .divide(stepBd, 0, java.math.RoundingMode.HALF_UP)
            minBd.add(nSteps.multiply(stepBd))
                .max(minBd)
                .min(maxBd)
                .toFloat()
        } else {
            clamped
        }
        if (kotlin.math.abs(slider.value - snapped) > 1e-4f) {
            slider.value = snapped
        }
    }

    fun onDestroy(preserveDraft: Boolean = false) {
        if (destroyed) return
        destroyed = true
        retireAllMediaImports()
        try {
            if (preserveDraft) {
                previewAnimJob?.cancel()
                previewAnimJob = null
                activePreviewFrames = null
                stopCamera()
            } else {
                discardAndReleaseAllResources()
            }
        } finally {
            cameraExecutor.shutdown()
        }
    }

    companion object {
        internal fun formatActionSummary(action: QrAction, maskWifiPassword: Boolean = true): String = when (action) {
            is QrAction.Url -> buildString {
                append(action.uri)
                if (!action.host.isNullOrBlank()) {
                    append("\nHost: " + action.host)
                }
            }
            is QrAction.Wifi -> buildString {
                append("Network: " + action.ssid)
                append("\nSecurity: " + action.type)
                if (action.password.isNotBlank()) {
                    val pass = if (maskWifiPassword) "••••••••" else action.password
                    append("\nPassword: " + pass)
                }
                if (action.hidden) {
                    append(" (Hidden)")
                }
            }
            is QrAction.Contact -> buildString {
                append(action.name ?: "Contact")
                if (!action.org.isNullOrBlank()) append("\nOrg: " + action.org)
                if (action.phones.isNotEmpty()) append("\nPhone: " + action.phones.joinToString(", "))
                if (action.emails.isNotEmpty()) append("\nEmail: " + action.emails.joinToString(", "))
            }
            is QrAction.UpiPayment -> buildString {
                if (!action.payeeName.isNullOrBlank()) {
                    append("Payee: " + action.payeeName + "\n")
                }
                append("VPA: " + action.payeeAddress)
                if (action.amount != null) {
                    append("\nAmount: ₹" + action.amount)
                }
                if (!action.note.isNullOrBlank()) {
                    append("\nNote: " + action.note)
                }
            }
            is QrAction.Phone -> "Phone: " + action.number
            is QrAction.Sms -> buildString {
                append("Recipient: " + action.number)
                if (!action.message.isNullOrBlank()) append("\nMessage: " + action.message)
            }
            is QrAction.Email -> buildString {
                append("To: " + action.address)
                if (!action.subject.isNullOrBlank()) append("\nSubject: " + action.subject)
                if (!action.body.isNullOrBlank()) append("\nBody: " + action.body)
            }
            is QrAction.Geo -> buildString {
                append("Coordinates: " + action.lat + ", " + action.lon)
                if (!action.label.isNullOrBlank()) append("\nLabel: " + action.label)
            }
            is QrAction.CalendarEvent -> buildString {
                append("Event: " + (action.title ?: "Calendar entry"))
                if (!action.location.isNullOrBlank()) append("\nLocation: " + action.location)
                if (!action.dtStart.isNullOrBlank()) append("\nStarts: " + action.dtStart)
                if (!action.description.isNullOrBlank()) append("\nDetails: " + action.description)
            }
            is QrAction.OtpAuth -> buildString {
                val label = listOfNotNull(action.issuer, action.account).joinToString(": ")
                append("Service: " + (if (label.isNotBlank()) label else "Authenticator"))
                append("\nType: " + action.type.uppercase(Locale.ROOT) + " (" + action.digits + " digits)")
            }
            is QrAction.Raw -> action.text
        }
    }
}
