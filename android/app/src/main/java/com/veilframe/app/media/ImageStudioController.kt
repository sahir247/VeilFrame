package com.veilframe.app.media

import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.R
import com.veilframe.app.media.compression.ImageCompressionEngine
import com.veilframe.app.media.compression.ImageFormatEncoder
import com.veilframe.app.media.compression.LargeImageStripExporter
import com.veilframe.app.media.dialogs.ImageStudioDialogController
import com.veilframe.app.media.preview.ImagePreviewEngine
import com.veilframe.app.media.preview.IsolatedImagePreviewRenderer
import com.veilframe.app.media.transform.ImageTransformEngine
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.privacy.PiiRedactableItem
import com.veilframe.app.privacy.PiiRedactionDialog
import com.veilframe.app.privacy.PiiRedactionStyle
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.imagestudio.ImageStudioCallbacks
import com.veilframe.app.ui.compose.imagestudio.ImageStudioComposeScreen
import com.veilframe.app.ui.compose.imagestudio.ImageStudioTool
import com.veilframe.app.ui.compose.imagestudio.ImageStudioUiState
import com.veilframe.app.ui.compose.imagestudio.StudioThumbUi
import com.veilframe.app.ui.compose.imagestudio.buildImageEditSummaryItems
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.dialogs.M3ExpressiveProgressDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class StudioImageItem(
    val uri: Uri,
    val file: File,
    val displayName: String,
    val originalBytes: Long,
    val origWidth: Int,
    val origHeight: Int,
    var previewBitmap: Bitmap? = null,
    var piiCoverageNote: String? = null,
    val editState: ImageEditState = ImageEditState(),
)

/**
 * Controller managing the M3 Expressive Compose Mobile Image Studio workspace.
 * Keeps all source-resolution decoding, strip export, EXIF handling, per-image batch acceptance,
 * rollback cleanup, and native PII scanning intact.
 */
class ImageStudioController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val safManager: SafDestinationManager,
    private val scope: CoroutineScope,
    private val onPickImageRequest: () -> Unit,
    private val onAddMoreImageRequest: () -> Unit = onPickImageRequest,
    private val onPickFolderRequest: () -> Unit,
    private val onExportFileRequest: (File) -> Unit,
    private val onShareFileRequest: (File, String) -> Unit,
    private val onNavigateHome: () -> Unit,
) : ToolWorkStateContract {

    val editState = ImageEditState()
    val outputConfig = ImageOutputConfig()

    val selectedMediaList = mutableListOf<StudioImageItem>()
    var currentMediaIndex: Int = 0
        private set
    val currentItem: StudioImageItem? get() = selectedMediaList.getOrNull(currentMediaIndex)

    val selectedUri: Uri? get() = currentItem?.uri
    val originalFile: File? get() = currentItem?.file
    val originalBytes: Long get() = currentItem?.originalBytes ?: 0L

    private var previewSourceBitmap: Bitmap? = null
    private var currentResultPreviewBitmap: Bitmap? = null
    private var currentEditingPreviewBitmap: Bitmap? = null
    var lastResultFile: File? = null
        private set
    private var lastResultFiles: List<File> = emptyList()
    private var lastResultBaseName: String = "compressed_image"
    private var lastResultDir: File? = null
    private var lastResultZipFile: File? = null
    private var lastResultOriginalBytes: Long = 0L
    private var lastResultCompressedBytes: Long = 0L
    private var batchActionJob: Job? = null

    private var compressionJob: Job? = null
    private var piiJob: Job? = null
    private var estimateJob: Job? = null
    private var activeGeneration: Long = 0L
    private val loadToken = AtomicLong(0L)

    private var piiEngine: PiiNcnnEngine? = null
    private val piiEngineLock = Any()

    @Volatile
    private var released = false
    private var piiReviewGeneration = 0L

    private var uiState by mutableStateOf(ImageStudioUiState(destinationName = safManager.imageDestinationName))
    private var beforeBitmapState by mutableStateOf<Bitmap?>(null)
    private var afterBitmapState by mutableStateOf<Bitmap?>(null)

    private val editHistoryByItem = IdentityHashMap<StudioImageItem, ImageEditHistory<ImageEditState>>()

    private fun currentHistory(): ImageEditHistory<ImageEditState>? {
        val item = currentItem ?: return null
        return editHistoryByItem.getOrPut(item) {
            ImageEditHistory(
                maxDepth = 12,
                clone = { it.deepCopy() },
                release = { snapshot ->
                    snapshot.blurBrushMask?.takeUnless { it.isRecycled }?.recycle()
                    snapshot.blurBgSubjectCutout?.takeUnless { it.isRecycled }?.recycle()
                },
            )
        }
    }

    private fun pushUndoSnapshot() {
        currentHistory()?.pushBeforeEdit(editState)
        syncUndoRedoState()
    }

    private fun syncUndoRedoState() {
        val history = currentItem?.let { editHistoryByItem[it] }
        uiState = uiState.copy(
            canUndo = history?.canUndo == true,
            canRedo = history?.canRedo == true,
        )
    }

    private fun undoEdit() {
        if (released || isProcessing) return
        val history = currentHistory() ?: return
        val previous = history.undo(editState) ?: return
        try {
            editState.copyFrom(previous)
        } finally {
            previous.blurBrushMask?.takeUnless { it.isRecycled }?.recycle()
            previous.blurBgSubjectCutout?.takeUnless { it.isRecycled }?.recycle()
        }
        refreshPreview()
        syncUndoRedoState()
    }

    private fun redoEdit() {
        if (released || isProcessing) return
        val history = currentHistory() ?: return
        val next = history.redo(editState) ?: return
        try {
            editState.copyFrom(next)
        } finally {
            next.blurBrushMask?.takeUnless { it.isRecycled }?.recycle()
            next.blurBgSubjectCutout?.takeUnless { it.isRecycled }?.recycle()
        }
        refreshPreview()
        syncUndoRedoState()
    }

    private val dialogController = ImageStudioDialogController(
        activity = activity,
        scope = scope,
        editState = editState,
        getPreviewSourceBitmap = { previewSourceBitmap },
        getOriginalDimensions = {
            Pair(
                currentItem?.origWidth ?: previewSourceBitmap?.width ?: 1920,
                currentItem?.origHeight ?: previewSourceBitmap?.height ?: 1080,
            )
        },
        renderLivePreview = { draftState -> renderLivePreview(draftState) },
        onBeforeEdit = { pushUndoSnapshot() },
        onEditsChanged = { refreshPreview() },
    )

    private fun getOrInitPiiEngine(): PiiNcnnEngine? = synchronized(piiEngineLock) {
        if (released) return@synchronized null
        try {
            if (piiEngine == null) {
                piiEngine = PiiNcnnEngine(activity)
            }
            piiEngine
        } catch (e: Exception) {
            Log.e("VeilFrame.ImageStudio", "Failed to initialize PII NCNN engine: ${e.message}", e)
            null
        }
    }

    fun initWorkspace() {
        val callbacks = ImageStudioCallbacks(
            onBack = { onNavigateHome() },
            onPickImages = { onPickImageRequest() },
            onAddMoreImages = { onAddMoreImageRequest() },
            onClearAll = { clear() },
            onRemoveCurrent = { removeCurrentItem() },
            onSelectIndex = { idx -> selectMediaIndex(idx) },
            onPickDestination = { onPickFolderRequest() },
            onOpenTool = { tool ->
                when (tool) {
                    ImageStudioTool.CROP -> dialogController.showCropDialog()
                    ImageStudioTool.RESIZE -> dialogController.showResizeDialog()
                    ImageStudioTool.ROTATE -> dialogController.showRotateDialog()
                    ImageStudioTool.FILTER -> dialogController.showColorFilterDialog()
                    ImageStudioTool.BLUR -> dialogController.showBlurDialog()
                    ImageStudioTool.WATERMARK -> dialogController.showTextWatermarkDialog()
                    ImageStudioTool.EXIF -> dialogController.showExifDialog()
                    ImageStudioTool.PII_REDACT -> runAutoPiiRedaction()
                }
            },
            onResetView = {
                uiState = uiState.copy(previewScale = 1f)
            },
            onUndo = { undoEdit() },
            onRedo = { redoEdit() },
            onResetEditsRequested = {
                val selected = currentItem ?: return@ImageStudioCallbacks
                if (isProcessing) return@ImageStudioCallbacks
                showVfConfirmDialog(
                    activity = activity,
                    title = activity.getString(R.string.confirm_reset_image_edits),
                    message = "Crop, rotation, filters, blur, watermark, EXIF, and PII edits on this photo will be cleared. You can tap Undo to restore them.",
                    confirmLabel = activity.getString(R.string.ui_reset),
                    isDestructive = true,
                    onConfirm = {
                        if (currentItem === selected && !isProcessing) resetEdits()
                    },
                )
            },
            onSelectFormat = { fmt ->
                outputConfig.format = fmt
                val chosenFormat = ImageFormatEncoder.Format.fromString(outputConfig.format)
                val hasLargeSource = selectedMediaList.any { item ->
                    ImagePreviewEngine.requiresStripExport(item.origWidth, item.origHeight)
                }
                if (hasLargeSource && !LargeImageStripExporter.supportsDirectStreamingFormat(chosenFormat)) {
                    Toast.makeText(
                        activity,
                        "Large >heap photo loaded: full-res streaming supports JPEG, PNG, BMP, or TIFF. Resize or crop under heap limit for ${outputConfig.format}.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                currentItem?.let { item ->
                    val base = uiState.outputFilename.substringBeforeLast('.')
                        .ifBlank { "compressed_${item.displayName.substringBeforeLast('.')}" }
                    uiState = uiState.copy(outputFilename = "$base.${fmt.lowercase(Locale.US)}")
                }
                refreshPreview()
            },
            onSelectCompressionMode = { isTarget ->
                outputConfig.compressionMode = if (isTarget) "target_size" else "percentage"
                if (isTarget && outputConfig.targetSizeKb == null) {
                    outputConfig.targetSizeKb = uiState.targetSizeKb
                }
                refreshPreview()
            },
            onQualityChange = { q ->
                outputConfig.quality = q.coerceIn(10, 100)
                updateSizeEstimate()
            },
            onTargetSizeKbChange = { kb ->
                outputConfig.targetSizeKb = kb.coerceIn(10, 2000)
                updateSizeEstimate()
            },
            onDpiChange = { dpi ->
                outputConfig.dpi = dpi?.coerceIn(
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MIN_IMAGE_DPI,
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MAX_IMAGE_DPI,
                )
                uiState = uiState.copy(outputDpi = outputConfig.dpi)
            },
            onOutputFilenameChange = { next ->
                uiState = uiState.copy(outputFilename = next)
            },
            onExecuteOrCancel = { handleExecute() },
            onSaveResult = { handleSaveResult() },
            onShareResult = { handleShareResult() },
        )

        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                ImageStudioComposeScreen(
                    state = uiState,
                    beforeBitmap = beforeBitmapState,
                    afterBitmap = afterBitmapState,
                    callbacks = callbacks,
                )
            }
        }
        clear()
    }

    fun onDestinationFolderSelected(uri: Uri) {
        safManager.takePersistablePermission(uri)
        safManager.imageDestinationUri = uri
        val name = safManager.getFolderDisplayName(uri)
        safManager.imageDestinationName = name
        uiState = uiState.copy(destinationName = name)
    }

    fun handleImageSelected(uri: Uri) {
        handleImagesSelected(listOf(uri))
    }

    fun handleImagesSelected(uris: List<Uri>) {
        if (uris.isEmpty() || released) return
        clear()
        loadImages(uris, isAppend = false)
    }

    fun handleImagesAdded(uris: List<Uri>) {
        if (uris.isEmpty() || released) return
        loadImages(uris, isAppend = true)
    }

    fun openForRedaction(uri: Uri) {
        if (released) return
        clear()
        loadImages(listOf(uri), isAppend = false, reviewPersonalInfo = true)
    }

    private fun loadImages(uris: List<Uri>, isAppend: Boolean, reviewPersonalInfo: Boolean = false) {
        val currentToken = loadToken.incrementAndGet()
        uiState = uiState.copy(isLoading = true, loadingStatus = "Loading ${uris.size} image(s)…")

        scope.launch(Dispatchers.IO) {
            val newItems = mutableListOf<StudioImageItem>()
            var adopted = false
            val cc = kotlin.coroutines.coroutineContext
            try {
                for (uri in uris) {
                    cc.ensureActive()
                    if (currentToken != loadToken.get() || released) break
                    var staged: File? = null
                    var preview: Bitmap? = null
                    try {
                        val displayName = getDisplayName(uri)
                        val cacheFile = ImageStudioInputStager.stage(
                            activity.cacheDir,
                            displayName,
                            { activity.contentResolver.openInputStream(uri) },
                        ) { cc.ensureActive() }
                        staged = cacheFile
                        val info = ImagePreviewEngine.probeInfo(cacheFile)
                            ?: throw java.io.IOException("Cannot determine source dimensions")
                        val decoded = ImagePreviewEngine.decodePreviewBitmap(cacheFile, maxDim = 1280)
                            ?: throw java.io.IOException("Cannot decode image preview")
                        preview = decoded
                        cc.ensureActive()
                        newItems.add(
                            StudioImageItem(
                                uri,
                                cacheFile,
                                displayName,
                                cacheFile.length(),
                                info.displayWidth,
                                info.displayHeight,
                                decoded,
                            ),
                        )
                        staged = null
                        preview = null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        Log.e("VeilFrame.ImageStudio", "Failed loading image", e)
                    } finally {
                        preview?.recycle()
                        staged?.delete()
                    }
                }

                withContext(Dispatchers.Main) {
                    if (currentToken != loadToken.get() || released || activity.isDestroyed || activity.isFinishing) {
                        return@withContext
                    }
                    uiState = uiState.copy(isLoading = false, loadingStatus = "")
                    if (newItems.isEmpty()) {
                        if (!isAppend && selectedMediaList.isEmpty()) {
                            Toast.makeText(activity, "Failed to load image preview(s)", Toast.LENGTH_SHORT).show()
                        }
                        return@withContext
                    }

                    val previousSize = selectedMediaList.size
                    selectedMediaList.addAll(newItems)
                    adopted = true

                    if (!isAppend || previousSize == 0) {
                        selectMediaIndexInternal(0, persistCurrent = false)
                        if (reviewPersonalInfo) runAutoPiiRedaction()
                    } else {
                        selectMediaIndex(previousSize)
                    }
                }
            } finally {
                if (!adopted) {
                    newItems.forEach { item ->
                        item.previewBitmap?.recycle()
                        item.file.delete()
                    }
                }
            }
        }
    }

    fun selectMediaIndex(index: Int) = selectMediaIndexInternal(index, persistCurrent = true)

    private fun selectMediaIndexInternal(index: Int, persistCurrent: Boolean) {
        if (released || index !in selectedMediaList.indices) return
        estimateJob?.cancel()
        estimateJob = null
        activeGeneration++
        piiJob?.cancel()
        piiJob = null
        compressionJob?.cancel()
        compressionJob = null
        batchActionJob?.cancel()
        batchActionJob = null
        lastResultDir?.deleteRecursively()
        lastResultDir = null
        lastResultFiles = emptyList()
        lastResultZipFile = null
        lastResultFile = null

        afterBitmapState = null
        currentResultPreviewBitmap?.recycle()
        currentResultPreviewBitmap = null
        currentEditingPreviewBitmap?.recycle()
        currentEditingPreviewBitmap = null

        ImageStudioBatchEditContract.persistDraft(currentItem?.editState, editState, persistCurrent)

        currentMediaIndex = index
        val item = selectedMediaList[index]
        previewSourceBitmap = item.previewBitmap
        beforeBitmapState = item.previewBitmap
        editState.copyFrom(item.editState)

        val baseName = item.displayName.substringBeforeLast('.')
        uiState = uiState.copy(
            hasMedia = true,
            isProcessing = false,
            processingStatus = "",
            hasResult = false,
            actualStatsText = null,
            totalCount = selectedMediaList.size,
            currentIndex = index,
            thumbnails = selectedMediaList.mapIndexed { idx, entry ->
                StudioThumbUi(idx, entry.displayName, entry.previewBitmap)
            },
            currentFileName = item.displayName,
            currentFileSpecs = "${formatBytes(item.originalBytes)} • ${item.origWidth}×${item.origHeight}",
            beforeSizeText = "${formatBytes(item.originalBytes)} (${item.origWidth}×${item.origHeight})",
            outputFilename = "compressed_${baseName}.${outputConfig.format.lowercase(Locale.US)}",
            executeLabel = "Compress",
        )
        updateLargePhotoFormatConstraints()
        syncUndoRedoState()
        refreshPreview()
    }

    fun removeCurrentItem() {
        if (selectedMediaList.isEmpty()) return
        val item = selectedMediaList.removeAt(currentMediaIndex)
        editHistoryByItem.remove(item)?.clear()
        beforeBitmapState = null
        afterBitmapState = null
        previewSourceBitmap = null
        if (selectedMediaList.isEmpty()) {
            clear()
        } else {
            currentMediaIndex = currentMediaIndex.coerceAtMost(selectedMediaList.lastIndex)
            selectMediaIndexInternal(currentMediaIndex, persistCurrent = false)
        }
        item.previewBitmap?.recycle()
    }

    fun renderLivePreview(state: ImageEditState = editState): Bitmap? {
        val item = currentItem ?: return null
        val src = previewSourceBitmap ?: return null
        return IsolatedImagePreviewRenderer.render(
            source = src,
            state = state,
            originalWidth = item.origWidth,
            originalHeight = item.origHeight,
        )
    }

    fun refreshPreview() {
        updatePreviewBitmap()
    }

    fun updatePreviewBitmap() {
        val previewBmp = renderLivePreview(editState) ?: return
        val old = currentEditingPreviewBitmap
        currentEditingPreviewBitmap = previewBmp
        afterBitmapState = previewBmp
        if (old !== previewBmp) old?.recycle()
        uiState = uiState.copy(previewScale = (editState.resizeScale.toFloat() / 100f).coerceIn(0.2f, 2.5f))
        updateSizeEstimate()
    }

    fun updateSizeEstimate() {
        val item = currentItem
        val previewBmp = previewSourceBitmap
        val origFullW = item?.origWidth ?: previewBmp?.width ?: 1920
        val origFullH = item?.origHeight ?: previewBmp?.height ?: 1080

        estimateJob?.cancel()
        estimateJob = null
        val isBatch = selectedMediaList.size > 1
        val scopeLabel = if (isBatch) "This image" else "Total"
        val plan = ImageTransformEngine.calculateTransformPlan(origFullW, origFullH, editState, outputConfig)
        val targetW = plan.targetWidth
        val targetH = plan.targetHeight
        val isPassport = editState.cropAspect.contains("Passport", ignoreCase = true)
        val isPng = plan.outputFormat.equals("PNG", ignoreCase = true)
        val targetFmt = ImageFormatEncoder.Format.fromString(plan.outputFormat)
        val supportsFastProbe = targetFmt in setOf(
            ImageFormatEncoder.Format.JPEG,
            ImageFormatEncoder.Format.PNG,
            ImageFormatEncoder.Format.WEBP,
            ImageFormatEncoder.Format.HEIF,
            ImageFormatEncoder.Format.HEIC,
        )

        var qLabel = "Quality"
        var qReadout = "${outputConfig.quality}%"
        var afterText = ""
        var ratioText = ""

        val effectiveConfig = if (isPassport) outputConfig.copy(format = "JPG", compressionMode = "percentage") else outputConfig.copy()
        val estBytes = ImageCompressionEngine.estimateOutputBytes(
            originalBytes = originalBytes,
            origWidth = origFullW,
            origHeight = origFullH,
            targetWidth = targetW,
            targetHeight = targetH,
            outputConfig = effectiveConfig,
        )

        if (isPassport) {
            qLabel = "Preset"
            qReadout = "Passport photo"
            val delta = ImageCompressionEngine.formatSizeDeltaPercent(originalBytes, estBytes)
            afterText = "~${formatBytes(estBytes)} ($targetW×$targetH · JPG)"
            ratioText = "$scopeLabel: ${formatBytes(originalBytes)} → ~${formatBytes(estBytes)} ($delta)"
        } else if (outputConfig.compressionMode == "target_size") {
            val targetKb = outputConfig.targetSizeKb ?: 250
            val targetBytes = targetKb.toLong() * 1024L
            qLabel = "Target ceiling"
            qReadout = "$targetKb KB"
            val delta = ImageCompressionEngine.formatSizeDeltaPercent(originalBytes, targetBytes)
            afterText = "≤${formatBytes(targetBytes)} ($targetW×$targetH · ${outputConfig.format})"
            ratioText = "$scopeLabel: ${formatBytes(originalBytes)} → ≤${formatBytes(targetBytes)} ($delta)"
        } else if (isPng) {
            qLabel = "Compression"
            qReadout = "Deflate (lossless)"
            val delta = ImageCompressionEngine.formatSizeDeltaPercent(originalBytes, estBytes)
            afterText = "~${formatBytes(estBytes)} ($targetW×$targetH · PNG)"
            ratioText = "$scopeLabel: ${formatBytes(originalBytes)} → ~${formatBytes(estBytes)} ($delta · est.)"
        } else {
            val delta = ImageCompressionEngine.formatSizeDeltaPercent(originalBytes, estBytes)
            afterText = "~${formatBytes(estBytes)} ($targetW×$targetH · ${outputConfig.format})"
            ratioText = "$scopeLabel: ${formatBytes(originalBytes)} → ~${formatBytes(estBytes)} ($delta)"
        }

        val summaryItems = buildImageEditSummaryItems(editState)
        val history = currentItem?.let { editHistoryByItem[it] }
        uiState = uiState.copy(
            format = outputConfig.format,
            isTargetSizeMode = outputConfig.compressionMode == "target_size",
            quality = outputConfig.quality,
            qualityLabel = qLabel,
            qualityReadout = qReadout,
            targetSizeKb = outputConfig.targetSizeKb ?: uiState.targetSizeKb,
            outputDpi = outputConfig.dpi,
            supportsDpiMetadata = com.veilframe.app.media.metadata.ImageDpiMetadata.supportsDpiMetadata(outputConfig.format),
            afterSizeText = afterText,
            comparisonRatioText = ratioText,
            editSummaryItems = summaryItems,
            hasEdits = editState.hasEdits(),
            canUndo = history?.canUndo == true,
            canRedo = history?.canRedo == true,
        )
        updateLargePhotoFormatConstraints()

        if (supportsFastProbe && outputConfig.compressionMode != "target_size") {
            val probeSource = (currentEditingPreviewBitmap ?: previewSourceBitmap)
                ?.takeUnless { it.isRecycled }
                ?.copy(Bitmap.Config.ARGB_8888, false)
            if (probeSource != null) {
                val generation = activeGeneration
                val selected = currentItem
                val sourceBytes = originalBytes
                val snapshotFormat = outputConfig.format
                val snapshotQuality = outputConfig.quality
                val snapshotMode = outputConfig.compressionMode
                val snapshotPassport = isPassport
                val fmtLabel = if (isPassport) "JPG" else outputConfig.format
                val job = scope.launch(Dispatchers.Default) {
                    delay(180)
                    val probeBytes = ImageCompressionEngine.probeEncodeBytes(probeSource, effectiveConfig)
                    if (probeBytes <= 0L) return@launch
                    val scaled = ImageCompressionEngine.scaleProbeEstimate(
                        probeBytes = probeBytes,
                        probeWidth = probeSource.width,
                        probeHeight = probeSource.height,
                        targetWidth = targetW,
                        targetHeight = targetH,
                        format = targetFmt,
                    )
                    withContext(Dispatchers.Main) {
                        if (
                            released ||
                            generation != activeGeneration ||
                            currentItem !== selected ||
                            outputConfig.format != snapshotFormat ||
                            outputConfig.quality != snapshotQuality ||
                            outputConfig.compressionMode != snapshotMode ||
                            editState.cropAspect.contains("Passport", ignoreCase = true) != snapshotPassport
                        ) {
                            return@withContext
                        }
                        val delta = ImageCompressionEngine.formatSizeDeltaPercent(sourceBytes, scaled)
                        uiState = uiState.copy(
                            afterSizeText = "~${formatBytes(scaled)} ($targetW×$targetH · $fmtLabel)",
                            comparisonRatioText = "$scopeLabel: ${formatBytes(sourceBytes)} → ~${formatBytes(scaled)} ($delta · probed)",
                        )
                    }
                }
                job.invokeOnCompletion { probeSource.recycle() }
                estimateJob = job
            }
        }
    }

    private fun updateLargePhotoFormatConstraints() {
        val heapBudget = ImagePreviewEngine.safeHeapBudgetBytes()
        val requiresStreamOnly = selectedMediaList.indices.any { idx ->
            val item = selectedMediaList[idx]
            val stateForItem = if (idx == currentMediaIndex) editState else item.editState
            val plan = ImageTransformEngine.calculateTransformPlan(
                item.origWidth,
                item.origHeight,
                stateForItem,
                outputConfig,
            )
            plan.targetWidth.toLong() * plan.targetHeight.toLong() * 4L > heapBudget
        }
        val disabled = if (requiresStreamOnly) setOf("WEBP", "HEIF", "HEIC", "AVIF", "GIF") else emptySet()
        var notice: String? = null
        if (requiresStreamOnly) {
            notice = "Large >heap photo: full-res streaming supports JPG, PNG, BMP, and TIFF. Resize or crop under heap limit for other formats."
            val currentFmt = ImageFormatEncoder.Format.fromString(outputConfig.format)
            if (!LargeImageStripExporter.supportsDirectStreamingFormat(currentFmt)) {
                val previousFormat = outputConfig.format
                outputConfig.format = "JPG"
                currentItem?.let { item ->
                    val baseName = item.displayName.substringBeforeLast('.')
                    uiState = uiState.copy(outputFilename = "compressed_${baseName}.jpg", format = "JPG")
                }
                Toast.makeText(
                    activity,
                    "Large >heap photo: switched from $previousFormat to JPG (streaming supports JPG, PNG, BMP, TIFF).",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        uiState = uiState.copy(disabledFormats = disabled, streamConstraintNotice = notice)
    }

    /**
     * Resets only the image edits (`editState`). Intentionally preserves output format and
     * quality preferences so users do not lose compression settings when clearing crops/filters.
     */
    fun resetEdits() {
        if (editState.hasEdits()) {
            pushUndoSnapshot()
        }
        editState.reset()
        uiState = uiState.copy(previewScale = 1f)
        refreshPreview()
        Toast.makeText(activity, "Image edits reset to original (tap Undo to restore)", Toast.LENGTH_SHORT).show()
    }

    fun execute() {
        handleExecute()
    }

    fun runAutoPiiRedaction(confThreshold: Float = 0.38f) {
        val item = currentItem ?: run {
            Toast.makeText(activity, "Please select an image first", Toast.LENGTH_SHORT).show()
            return
        }
        if (previewSourceBitmap == null) {
            Toast.makeText(activity, "No preview available", Toast.LENGTH_SHORT).show()
            return
        }
        if (released) return
        val scanId = ++piiReviewGeneration
        val progressDialog = M3ExpressiveProgressDialog(activity)
        progressDialog.show(
            title = "AI PII Redaction Scan",
            initialStatus = "Scanning faces, vehicles, devices, barcodes & text…",
            isIndeterminate = true,
            cancelable = true,
            onCancel = {
                if (piiReviewGeneration == scanId) {
                    piiReviewGeneration++
                    piiJob?.cancel()
                    piiJob = null
                }
            },
        )

        val gen = activeGeneration
        fun current() = !released && !activity.isDestroyed && !activity.isFinishing &&
            activeGeneration == gen && piiReviewGeneration == scanId && currentItem === item

        piiJob?.cancel()
        piiJob = scope.launch(Dispatchers.Default) {
            try {
                val engine = getOrInitPiiEngine()
                val scanContext = kotlin.coroutines.coroutineContext
                val summary = ImagePiiRegionScanner.scan(
                    context = activity,
                    file = item.file,
                    expectedWidth = item.origWidth,
                    expectedHeight = item.origHeight,
                    ncnnEngine = engine,
                    confThreshold = confThreshold,
                    checkActive = { scanContext.ensureActive() },
                )
                val detections = summary.detections

                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    if (!current()) return@withContext
                    // S08: Retain coverage/truncation notice per image item rather than a shared transient field.
                    item.piiCoverageNote = summary.coverageNote
                    summary.coverageNote?.let { note ->
                        uiState = uiState.copy(actualStatsText = note)
                    }
                    if (summary.failedEngines.isNotEmpty()) {
                        val failedCount = summary.failedEngines.size
                        val failedExamples = summary.failedEngines.keys.take(4).joinToString(", ")
                        val remainder = if (failedCount > 4) " and ${failedCount - 4} more" else ""
                        val message = if (detections.isEmpty()) {
                            "No identifiers were confirmed, but $failedCount detector/tile passes failed ($failedExamples$remainder). " +
                                "This is NOT a clean scan. Existing redactions remain unchanged. Retry or inspect manually."
                        } else {
                            "${detections.size} possible identifiers found, but $failedCount detector/tile passes failed ($failedExamples$remainder). " +
                                "Unscanned areas may still contain private details. Review boxes and inspect before exporting."
                        }
                        if (detections.isNotEmpty()) {
                            showVfConfirmDialog(
                                activity = activity,
                                title = "PII scan incomplete",
                                message = message,
                                confirmLabel = "Review available boxes",
                                cancelLabel = "Cancel",
                                onConfirm = {
                                    if (current()) {
                                        showPiiRedactionSelectionDialog(detections, item, summary.coverageNote, ::current)
                                    }
                                },
                            )
                        } else {
                            showVfConfirmDialog(
                                activity = activity,
                                title = "PII scan incomplete",
                                message = message,
                                confirmLabel = "OK",
                                cancelLabel = "Dismiss",
                                onConfirm = {},
                            )
                        }
                        return@withContext
                    }

                    if (detections.isEmpty()) {
                        val partialPrefix = summary.coverageNote?.let { "$it " } ?: ""
                        Toast.makeText(
                            activity,
                            "${partialPrefix}No additional PII targets detected; existing redactions preserved. Inspect before export.",
                            Toast.LENGTH_LONG,
                        ).show()
                        return@withContext
                    }

                    showPiiRedactionSelectionDialog(detections, item, summary.coverageNote, ::current)
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main) { progressDialog.dismiss() }
                throw e
            } catch (e: Exception) {
                Log.e("VeilFrame.ImageStudio", "PII detection failed: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    if (!current()) return@withContext
                    Toast.makeText(activity, "PII detection error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showPiiRedactionSelectionDialog(
        detections: List<PiiDetection>,
        @Suppress("UNUSED_PARAMETER") item: StudioImageItem,
        coverageNote: String? = null,
        isCurrent: () -> Boolean,
    ) {
        if (!isCurrent()) return
        val items = detections.mapIndexed { idx, det ->
            val subtext =
                "Confidence: ${(det.score * 100).toInt()}% • Box: [${det.rect.left.toInt()}, ${det.rect.top.toInt()}, ${det.rect.right.toInt()}, ${det.rect.bottom.toInt()}]"
            PiiRedactableItem(
                id = "pii_$idx",
                piiClass = det.piiClass,
                label = det.label,
                subtext = subtext,
                defaultChecked = (det.piiClass != PiiClass.PERSON),
            )
        }
        val subtitleText = buildString {
            append("Multi-modal scan: UltraFace, YOLOv8n objects/screens, QR/barcodes & sensitive OCR text. Select items to redact.")
            if (!coverageNote.isNullOrBlank()) {
                append("\n\nCoverage notice: ")
                append(coverageNote)
            }
        }

        val priorCount = editState.piiDetections.size
        PiiRedactionDialog.showItemSelectionDialog(
            context = activity,
            title = "Detected Sensitive Targets (${detections.size})",
            subtitle = subtitleText,
            items = items,
            availableStyles = PiiRedactionStyle.entries,
            initialStyle = editState.piiRedactionStyle,
            hasActiveRedactions = priorCount > 0,
            existingRedactionCount = priorCount,
            onApply = { _, _ -> },
            onApplyWithReplace = { chosenIds, chosenStyle, replaceExisting ->
                if (!isCurrent()) return@showItemSelectionDialog
                val selectedDetections = detections.filterIndexed { idx, _ -> "pii_$idx" in chosenIds }
                if (selectedDetections.isEmpty()) {
                    Toast.makeText(activity, "No targets selected for redaction", Toast.LENGTH_SHORT).show()
                    return@showItemSelectionDialog
                }
                val applySelection = { styleToApply: PiiRedactionStyle ->
                    pushUndoSnapshot()
                    // S07: Preserve existing redactions by default; only replace when user explicitly checks Replace.
                    val finalDetections = if (replaceExisting || editState.piiDetections.isEmpty()) {
                        selectedDetections
                    } else {
                        ImagePiiRegionScanner.mergeRegionDetections(editState.piiDetections + selectedDetections)
                    }
                    editState.piiDetections = finalDetections
                    editState.piiRedactionStyle = styleToApply
                    refreshPreview()
                    val modeDesc = if (replaceExisting && priorCount > 0) {
                        "Replaced $priorCount prior mask(s) with ${selectedDetections.size} selected target(s)."
                    } else if (priorCount > 0) {
                        "Preserved existing masks; ${finalDetections.size} total active redaction target(s)."
                    } else {
                        "Selected ${selectedDetections.size} redaction targets."
                    }
                    val statusSuffix = if (styleToApply.isForensicLayerC) {
                        "Solid redaction applied; inspect the exported image. Detection is not a privacy guarantee."
                    } else {
                        "Visual obfuscation (${styleToApply.label}); original details may remain recoverable."
                    }
                    Toast.makeText(
                        activity,
                        "$modeDesc\n$statusSuffix",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                val wouldDowngradeSolid = priorCount > 0 &&
                    !replaceExisting &&
                    editState.piiRedactionStyle.isForensicLayerC &&
                    !chosenStyle.isForensicLayerC
                if (wouldDowngradeSolid) {
                    showVfConfirmDialog(
                        activity = activity,
                        title = "Downgrade solid redaction masks?",
                        message = "Existing $priorCount mask(s) use solid redaction. Switching to ${chosenStyle.label} applies visual obfuscation to ALL masks, and details may remain recoverable.",
                        confirmLabel = "Downgrade all to ${chosenStyle.label}",
                        cancelLabel = "Keep solid masks",
                        callOnCancelOnDismiss = true,
                        onConfirm = {
                            if (isCurrent()) applySelection(chosenStyle)
                        },
                        onCancel = {
                            if (isCurrent()) applySelection(editState.piiRedactionStyle)
                        },
                    )
                } else {
                    applySelection(chosenStyle)
                }
            },
            onClear = {
                if (!isCurrent()) return@showItemSelectionDialog
                if (editState.piiDetections.isNotEmpty()) {
                    pushUndoSnapshot()
                }
                editState.piiDetections = emptyList()
                currentItem?.piiCoverageNote = null
                refreshPreview()
                Toast.makeText(activity, "AI PII redactions cleared", Toast.LENGTH_SHORT).show()
            },
        )
    }

    fun release() {
        released = true
        loadToken.incrementAndGet()
        estimateJob?.cancel()
        estimateJob = null
        piiJob?.cancel()
        piiJob = null
        compressionJob?.cancel()
        compressionJob = null
        piiReviewGeneration++
        val retired = synchronized(piiEngineLock) { piiEngine.also { piiEngine = null } }
        if (retired != null) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { retired.close() }.onFailure {
                    Log.w("VeilFrame.ImageStudio", "Error closing PII engine", it)
                }
            }
        }
    }

    private fun cancelExportFromUi() {
        if (released || compressionJob?.isActive != true) return
        activeGeneration++
        compressionJob?.cancel()
        compressionJob = null
        uiState = uiState.copy(isProcessing = false, processingStatus = "", executeLabel = "Compress")
        Toast.makeText(activity, "Compression cancelled", Toast.LENGTH_SHORT).show()
    }

    private fun handleExecute() {
        if (released) return
        if (selectedUri == null) {
            onPickImageRequest()
            return
        }
        if (compressionJob?.isActive == true) {
            cancelExportFromUi()
            return
        }
        if (batchActionJob?.isActive == true) {
            batchActionJob?.cancel()
            batchActionJob = null
            uiState = uiState.copy(isProcessing = false, processingStatus = "", executeLabel = "Compress")
            Toast.makeText(activity, "Batch save cancelled", Toast.LENGTH_SHORT).show()
            return
        }
        if (selectedMediaList.size > 1) {
            Toast.makeText(
                activity,
                "Compressing ${selectedMediaList.size} images with their individual edits",
                Toast.LENGTH_SHORT,
            ).show()
        }
        executeCompression()
    }

    private fun handleSaveResult() {
        if (released || isProcessing || batchActionJob?.isActive == true) return
        val files = lastResultFiles.filter { it.isFile && it.length() > 0L }
        if (files.isEmpty()) {
            val single = lastResultFile?.takeIf { it.isFile && it.length() > 0L } ?: return
            onExportFileRequest(single)
            return
        }
        if (files.size == 1) {
            onExportFileRequest(files.single())
            return
        }
        val destName = if (safManager.imageDestinationUri != null) {
            safManager.imageDestinationName
        } else {
            "Pictures/VeilFrame"
        }
        showVfChoiceDialog(
            activity = activity,
            title = "Save ${files.size} images",
            message = "Choose how to save this compressed batch:",
            options = listOf(
                VfDialogOption(
                    title = "Save as ZIP",
                    subtitle = "Single verified .zip archive",
                    iconRes = R.drawable.ic_action_save,
                    isPrimary = true,
                    onClick = { prepareBatchZip { zip -> onExportFileRequest(zip) } },
                ),
                VfDialogOption(
                    title = "Save separately",
                    subtitle = "Save each photo to $destName",
                    iconRes = R.drawable.ic_tab_image,
                    onClick = { saveBatchSeparately(files, destName) },
                ),
            ),
        )
    }

    private fun handleShareResult() {
        if (released || isProcessing || batchActionJob?.isActive == true) return
        val files = lastResultFiles.filter { it.isFile && it.length() > 0L }
        if (files.isEmpty()) {
            val single = lastResultFile?.takeIf { it.isFile && it.length() > 0L } ?: return
            onShareFileRequest(single, SafStorageManager.getExportMimeType(single))
            return
        }
        if (files.size == 1) {
            onShareFileRequest(files.single(), SafStorageManager.getExportMimeType(files.single()))
            return
        }
        showVfChoiceDialog(
            activity = activity,
            title = "Share ${files.size} images",
            message = "Share as a single archive or individual photos:",
            options = listOf(
                VfDialogOption(
                    title = "Share as ZIP",
                    subtitle = "Single verified .zip archive",
                    iconRes = R.drawable.ic_action_share,
                    isPrimary = true,
                    onClick = { prepareBatchZip { zip -> onShareFileRequest(zip, "application/zip") } },
                ),
                VfDialogOption(
                    title = "Share separately",
                    subtitle = "Send all ${files.size} photos at once",
                    iconRes = R.drawable.ic_tab_image,
                    onClick = {
                        BatchMediaShareHelper.shareMultiple(activity, files, "image/*", "Share images")
                    },
                ),
            ),
        )
    }

    private fun prepareBatchZip(onReady: (File) -> Unit) {
        val files = lastResultFiles.filter { it.isFile && it.length() > 0L }
        val dir = lastResultDir ?: return
        val existingZip = lastResultZipFile?.takeIf { it.isFile && it.length() > 0L }
        if (existingZip != null) {
            onReady(existingZip)
            return
        }
        if (files.size < 2) return
        val generation = activeGeneration
        uiState = uiState.copy(isProcessing = true, processingStatus = "Creating verified ZIP archive…")
        batchActionJob = scope.launch(Dispatchers.IO) {
            try {
                val archive = File(dir, "$lastResultBaseName.zip")
                if (archive.exists()) archive.delete()
                ImageStudioBatchArchive.writeVerified(files, archive) {
                    coroutineContext.ensureActive()
                }
                withContext(Dispatchers.Main) {
                    if (released || generation != activeGeneration) return@withContext
                    lastResultZipFile = archive
                    lastResultFile = archive
                    uiState = uiState.copy(isProcessing = false, processingStatus = "")
                    onReady(archive)
                }
            } catch (cancelled: CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (!released && generation == activeGeneration) {
                        uiState = uiState.copy(isProcessing = false, processingStatus = "")
                    }
                }
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (released || generation != activeGeneration) return@withContext
                    uiState = uiState.copy(isProcessing = false, processingStatus = "")
                    Toast.makeText(activity, "Could not create ZIP: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun saveBatchSeparately(files: List<File>, destName: String) {
        val destUri = safManager.imageDestinationUri
        val generation = activeGeneration
        uiState = uiState.copy(isProcessing = true, processingStatus = "Saving ${files.size} images to $destName…")
        batchActionJob = scope.launch(Dispatchers.IO) {
            val createdDocuments = mutableListOf<Uri>()
            val createdGalleryUris = mutableListOf<Uri>()
            var committed = false
            fun rollback(): Int {
                val safFailed = ImageStudioBatchExportAcceptance.rollbackCreated(
                    createdDocuments,
                    safManager::deleteCreatedDocument,
                )
                val galleryFailed = ImageStudioBatchExportAcceptance.rollbackCreated(
                    createdGalleryUris,
                ) { uri -> activity.contentResolver.delete(uri, null, null) == 1 }
                return safFailed + galleryFailed
            }
            try {
                var exportedCount = 0
                for ((idx, file) in files.withIndex()) {
                    coroutineContext.ensureActive()
                    withContext(Dispatchers.Main) {
                        if (!released && generation == activeGeneration) {
                            uiState = uiState.copy(processingStatus = "Saving ${idx + 1} of ${files.size}: ${file.name}")
                        }
                    }
                    val mime = SafStorageManager.getExportMimeType(file)
                    if (destUri != null) {
                        val created = safManager.copyVerifiedFileToDocumentTree(file, destUri, mime) {
                            coroutineContext.ensureActive()
                        }
                        createdDocuments.add(created)
                    } else {
                        val created = MotionGalleryPublisher.publishImage(
                            activity.contentResolver,
                            file,
                            mime,
                        ) { coroutineContext.ensureActive() }
                        createdGalleryUris.add(created)
                    }
                    exportedCount++
                }
                ImageStudioBatchExportAcceptance.requireComplete(
                    requested = files.size,
                    encoded = files.size,
                    copiedToDestination = exportedCount,
                    destinationSelected = true,
                )
                committed = true
                val delta = ImageCompressionEngine.formatSizeDeltaPercent(lastResultOriginalBytes, lastResultCompressedBytes)
                withContext(Dispatchers.Main) {
                    if (released || generation != activeGeneration) return@withContext
                    uiState = uiState.copy(
                        isProcessing = false,
                        processingStatus = "",
                        actualStatsText = "Saved $exportedCount of ${files.size} images to $destName • $delta",
                    )
                    Toast.makeText(
                        activity,
                        "Saved $exportedCount image(s) separately to $destName",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            } catch (cancelled: CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (!released && generation == activeGeneration) {
                        uiState = uiState.copy(isProcessing = false, processingStatus = "")
                    }
                }
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (released || generation != activeGeneration) return@withContext
                    uiState = uiState.copy(isProcessing = false, processingStatus = "")
                    Toast.makeText(activity, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                if (!committed) {
                    val failedCleanup = rollback()
                    if (failedCleanup > 0) {
                        Log.e("VeilFrame.ImageStudioController", "Rollback failed for $failedCleanup file(s)")
                    }
                }
            }
        }
    }

    private fun executeCompression() {
        val itemsToProcess = selectedMediaList.toList()
        if (itemsToProcess.isEmpty()) return
        currentItem?.editState?.copyFrom(editState)
        val editsAtExport = ImageStudioBatchEditContract.snapshot(
            itemsToProcess.map { it.editState },
            currentMediaIndex,
            editState,
        )

        val exportConfig = outputConfig.copy()
        val destUri = safManager.imageDestinationUri
        val destName = safManager.imageDestinationName
        val ext = exportConfig.format.lowercase(Locale.US)
        val safeBase = ImageStudioBatchArchive.safeBaseName(uiState.outputFilename.trim())

        val generation = ++activeGeneration
        uiState = uiState.copy(
            isProcessing = true,
            processingStatus = "Preparing export…",
            executeLabel = "Cancel",
            hasResult = false,
            actualStatsText = null,
        )

        compressionJob = scope.launch(Dispatchers.IO) {
            var outDir: File? = null
            var resultPreview: Bitmap? = null
            var committed = false
            val createdDocuments = mutableListOf<Uri>()
            val createdGalleryUris = mutableListOf<Uri>()
            val encodedFiles = mutableListOf<File>()
            fun rollback(): Int {
                val safFailed = ImageStudioBatchExportAcceptance.rollbackCreated(
                    createdDocuments,
                    safManager::deleteCreatedDocument,
                )
                val galleryFailed = ImageStudioBatchExportAcceptance.rollbackCreated(
                    createdGalleryUris,
                ) { uri -> activity.contentResolver.delete(uri, null, null) == 1 }
                return safFailed + galleryFailed
            }
            try {
                val parent = File(activity.cacheDir, "studio_output")
                check(parent.isDirectory || parent.mkdirs()) { "Cannot create export cache" }
                val ownedDir = java.nio.file.Files.createTempDirectory(parent.toPath(), "batch_").toFile()
                outDir = ownedDir
                var successCount = 0
                var exportedCount = 0
                val total = itemsToProcess.size
                var lastSavedFile: File? = null
                var totalOriginalBytes = 0L
                var totalCompressedBytes = 0L

                for ((idx, item) in itemsToProcess.withIndex()) {
                    coroutineContext.ensureActive()
                    withContext(Dispatchers.Main) {
                        if (generation == activeGeneration) {
                            uiState = uiState.copy(processingStatus = "Processing ${idx + 1} of $total: ${item.displayName}")
                        }
                    }

                    val outFilename = if (total == 1) "$safeBase.$ext" else "${safeBase}_${idx + 1}.$ext"
                    val outFile = File(ownedDir, outFilename)
                    val itemEditState = editsAtExport[idx]

                    var fullResBmp: Bitmap? = null
                    var transformedBmp: Bitmap? = null
                    try {
                        fullResBmp = ImagePreviewEngine.decodeFullResolutionExact(item.file)
                        val result = if (fullResBmp != null) {
                            ImageStudioBatchExportAcceptance.requireOriginalDimensions(
                                item.origWidth,
                                item.origHeight,
                                fullResBmp.width,
                                fullResBmp.height,
                            )
                            transformedBmp = ImageTransformEngine.transform(
                                src = fullResBmp,
                                state = itemEditState,
                                origFullW = item.origWidth,
                                origFullH = item.origHeight,
                                useFullRes = true,
                                mutateInputAllowed = true,
                            )
                            ImageCompressionEngine.compress(
                                srcFile = item.file,
                                outFile = outFile,
                                editState = itemEditState,
                                outputConfig = exportConfig,
                                processedBitmap = transformedBmp,
                            )
                        } else {
                            val exportContext = coroutineContext
                            LargeImageStripExporter.export(
                                srcFile = item.file,
                                outFile = outFile,
                                editState = itemEditState,
                                outputConfig = exportConfig,
                                expectedWidth = item.origWidth,
                                expectedHeight = item.origHeight,
                                checkpoint = { exportContext.ensureActive() },
                            )
                        }

                        if (result.success && outFile.isFile && outFile.length() > 0L) {
                            encodedFiles.add(outFile)
                            successCount++
                            lastSavedFile = outFile
                            totalOriginalBytes += item.originalBytes
                            totalCompressedBytes += outFile.length()
                        } else {
                            throw IllegalStateException(
                                "Could not encode ${item.displayName}: ${result.error ?: "empty output"}",
                            )
                        }
                    } finally {
                        if (transformedBmp !== fullResBmp) transformedBmp?.recycle()
                        fullResBmp?.recycle()
                    }
                }

                ImageStudioBatchExportAcceptance.requireComplete(total, successCount, 0, false)
                val resultArtifact = encodedFiles.last()
                // Only auto-copy single-file exports when a custom SAF folder is already chosen.
                // Multi-file batches wait until the user taps Save to choose ZIP vs separate files.
                val autoCopySingleToSaf = total == 1 && destUri != null
                if (autoCopySingleToSaf) {
                    val mime = SafStorageManager.getExportMimeType(encodedFiles.single())
                    coroutineContext.ensureActive()
                    val created = safManager.copyVerifiedFileToDocumentTree(encodedFiles.single(), destUri, mime) {
                        coroutineContext.ensureActive()
                    }
                    createdDocuments.add(created)
                    exportedCount++
                }
                coroutineContext.ensureActive()
                ImageStudioBatchExportAcceptance.requireComplete(
                    requested = total,
                    encoded = successCount,
                    copiedToDestination = exportedCount,
                    destinationSelected = autoCopySingleToSaf,
                )
                resultPreview = lastSavedFile?.let { ImagePreviewEngine.decodePreviewBitmap(it, maxDim = 1280) }

                withContext(Dispatchers.Main) {
                    if (generation != activeGeneration) return@withContext
                    if (successCount > 0 && lastSavedFile != null && resultArtifact.isFile && resultArtifact.length() > 0L) {
                        val staleDir = lastResultDir
                        lastResultDir = ownedDir
                        lastResultFiles = encodedFiles.toList()
                        lastResultBaseName = safeBase
                        lastResultZipFile = null
                        lastResultOriginalBytes = totalOriginalBytes
                        lastResultCompressedBytes = totalCompressedBytes
                        lastResultFile = resultArtifact
                        committed = true
                        if (staleDir != null && staleDir != ownedDir) {
                            scope.launch(Dispatchers.IO) { staleDir.deleteRecursively() }
                        }
                        val oldResult = currentResultPreviewBitmap
                        val oldEditing = currentEditingPreviewBitmap
                        currentResultPreviewBitmap = resultPreview
                        resultPreview = null
                        currentEditingPreviewBitmap = null
                        afterBitmapState = currentResultPreviewBitmap
                        oldResult?.recycle()
                        if (oldEditing !== oldResult) oldEditing?.recycle()

                        val delta = ImageCompressionEngine.formatSizeDeltaPercent(totalOriginalBytes, totalCompressedBytes)
                        val afterText = if (total == 1) {
                            "${formatBytes(lastSavedFile.length())} (${exportConfig.format})"
                        } else {
                            "${formatBytes(totalCompressedBytes)} ($total compressed • last preview)"
                        }
                        val baseStats = if (total > 1) {
                            "Compressed $successCount of $total images • $delta • Tap Save or Share"
                        } else {
                            "Processed $successCount of $total • Exported $exportedCount • $delta"
                        }
                        // S08: Preserve per-item PII coverage/incomplete-scan warnings across export completion.
                        val coverageWarnings = itemsToProcess.mapNotNull { item ->
                            val note = item.piiCoverageNote?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                            if (total > 1) "${item.displayName}: $note" else note
                        }.distinct()
                        val stats = if (coverageWarnings.isNotEmpty()) {
                            "$baseStats\n${coverageWarnings.joinToString(" • ")}"
                        } else {
                            baseStats
                        }
                        uiState = uiState.copy(
                            isProcessing = false,
                            processingStatus = "",
                            hasResult = true,
                            executeLabel = "Compress again",
                            afterSizeText = afterText,
                            comparisonRatioText = "Ready: ${formatBytes(totalOriginalBytes)} → ${formatBytes(totalCompressedBytes)} ($delta)",
                            actualStatsText = stats,
                        )
                        val destMsg = if (autoCopySingleToSaf) "\nSaved to: $destName" else ""
                        Toast.makeText(
                            activity,
                            "Compressed $successCount image(s) ($delta)$destMsg",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        uiState = uiState.copy(isProcessing = false, processingStatus = "", executeLabel = "Compress")
                        Toast.makeText(activity, "Compression failed to produce valid outputs", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failedCleanup = if (!committed) rollback() else 0
                val cleanupNotice = if (failedCleanup > 0) " Destination refused cleanup of $failedCleanup file(s)." else ""
                Log.e("VeilFrame.ImageStudioController", "Compression failure: ${e.message}$cleanupNotice", e)
                withContext(Dispatchers.Main) {
                    if (generation != activeGeneration) return@withContext
                    uiState = uiState.copy(isProcessing = false, processingStatus = "", executeLabel = "Compress")
                    Toast.makeText(activity, "Image compression error: ${e.message}$cleanupNotice", Toast.LENGTH_LONG).show()
                }
            } finally {
                resultPreview?.recycle()
                if (!committed) {
                    val failedCleanup = rollback()
                    if (failedCleanup > 0) {
                        Log.e("VeilFrame.ImageStudioController", "Destination refused rollback of $failedCleanup file(s)")
                    }
                    outDir?.deleteRecursively()
                }
                editsAtExport.forEach { state ->
                    state.blurBrushMask?.recycle()
                    state.blurBgSubjectCutout?.recycle()
                }
            }
        }.also { job ->
            job.invokeOnCompletion {
                scope.launch(Dispatchers.Main.immediate) {
                    if (released || generation != activeGeneration || compressionJob !== job) return@launch
                    compressionJob = null
                    if (uiState.isProcessing) {
                        uiState = uiState.copy(isProcessing = false, processingStatus = "", executeLabel = "Compress")
                    }
                }
            }
        }
    }

    fun clear() {
        activeGeneration++
        piiReviewGeneration++
        loadToken.incrementAndGet()
        estimateJob?.cancel()
        estimateJob = null
        beforeBitmapState = null
        afterBitmapState = null
        currentEditingPreviewBitmap?.recycle()
        currentEditingPreviewBitmap = null
        editHistoryByItem.values.forEach { it.clear() }
        editHistoryByItem.clear()
        selectedMediaList.forEach { it.previewBitmap?.recycle() }
        selectedMediaList.clear()
        currentMediaIndex = 0
        previewSourceBitmap = null
        currentResultPreviewBitmap?.recycle()
        currentResultPreviewBitmap = null
        batchActionJob?.cancel()
        batchActionJob = null
        lastResultDir?.deleteRecursively()
        lastResultDir = null
        lastResultFiles = emptyList()
        lastResultZipFile = null
        lastResultFile = null
        piiJob?.cancel()
        piiJob = null
        compressionJob?.cancel()
        compressionJob = null
        editState.reset()
        uiState = ImageStudioUiState(
            destinationName = safManager.imageDestinationName,
            format = outputConfig.format,
            isTargetSizeMode = outputConfig.compressionMode == "target_size",
            quality = outputConfig.quality,
            qualityReadout = "${outputConfig.quality}%",
            targetSizeKb = outputConfig.targetSizeKb ?: 250,
            outputDpi = outputConfig.dpi,
            supportsDpiMetadata = com.veilframe.app.media.metadata.ImageDpiMetadata.supportsDpiMetadata(outputConfig.format),
            executeLabel = "Select image",
        )
    }

    private fun getDisplayName(uri: Uri): String {
        return try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && nameIndex != -1) cursor.getString(nameIndex) else "image.jpg"
                } ?: "image.jpg"
        } catch (_: Exception) {
            "image.jpg"
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var size = bytes.toDouble()
        var unitIndex = 0
        while (size >= 1024.0 && unitIndex < units.size - 1) {
            size /= 1024.0
            unitIndex++
        }
        return String.format(Locale.US, "%.1f %s", size, units[unitIndex])
    }

    override fun hasPickedMedia(): Boolean = selectedMediaList.isNotEmpty()
    override fun hasUnsavedWork(): Boolean = selectedMediaList.isNotEmpty() || lastResultFile != null
    override val isProcessing: Boolean
        get() = compressionJob?.isActive == true || piiJob?.isActive == true
    override val supportsBackgroundExecution: Boolean
        get() = false

    override fun discardAndReleaseAllResources() {
        clear()
    }

    fun cancelProcessing() {
        activeGeneration++
        piiReviewGeneration++
        piiJob?.cancel()
        piiJob = null
        compressionJob?.cancel()
        compressionJob = null
        uiState = uiState.copy(isProcessing = false, processingStatus = "", executeLabel = if (hasPickedMedia()) "Compress" else "Select image")
    }
}
