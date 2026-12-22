package com.veilframe.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutImageStudioBinding
import com.veilframe.app.media.compression.ImageCompressionEngine
import com.veilframe.app.media.compression.LargeImageStripExporter
import com.veilframe.app.media.dialogs.ImageStudioDialogController
import com.veilframe.app.media.preview.ImagePreviewEngine
import com.veilframe.app.media.preview.IsolatedImagePreviewRenderer
import com.veilframe.app.media.ImageStudioBatchExportAcceptance
import com.veilframe.app.media.transform.ImageTransformEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiMultiModalDetector
import com.veilframe.app.privacy.PiiRedactionDialog
import com.veilframe.app.privacy.PiiRedactableItem
import com.veilframe.app.privacy.PiiRedactionStyle
import com.veilframe.app.ui.dialogs.M3ExpressiveProgressDialog
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import com.veilframe.app.ui.dock.FloatingActionState
import com.veilframe.app.ui.dock.FloatingDockStateController
import com.veilframe.app.ui.motion.ExpressiveMotion
import com.veilframe.app.ui.dock.imageDockOwnership

/**
 * Controller managing the Mobile Image Studio workspace.
 * Decomposed into specialized engines:
 * - ImagePreviewEngine (memory-safe preview loading and rendering)
 * - ImageTransformEngine (deterministic non-destructive pipeline)
 * - ImageCompressionEngine (iterative binary search target size & export)
 * - ImageStudioDialogController (isolated dialog state management)
 */
data class StudioImageItem(
    val uri: Uri,
    val file: File,
    val displayName: String,
    val originalBytes: Long,
    val origWidth: Int,
    val origHeight: Int,
    var previewBitmap: Bitmap? = null,
    val editState: ImageEditState = ImageEditState()
)

class ImageStudioController(
    private val activity: AppCompatActivity,
    private val binding: LayoutImageStudioBinding,
    private val safManager: SafDestinationManager,
    private val scope: CoroutineScope,
    private val onPickImageRequest: () -> Unit,
    private val onAddMoreImageRequest: () -> Unit = onPickImageRequest,
    private val onPickFolderRequest: () -> Unit,
    private val onExportFileRequest: (File) -> Unit,
    private val onShareFileRequest: (File, String) -> Unit,
    private val onNavigateHome: () -> Unit
) : com.veilframe.app.navigation.ToolWorkStateContract {
    // Authoritative state
    val editState = ImageEditState()
    val outputConfig = ImageOutputConfig()

    val selectedMediaList = mutableListOf<StudioImageItem>()
    var currentMediaIndex: Int = 0
        private set
    val currentItem: StudioImageItem? get() = selectedMediaList.getOrNull(currentMediaIndex)

    val selectedUri: Uri? get() = currentItem?.uri
    val originalFile: File? get() = currentItem?.file
    val originalBytes: Long get() = currentItem?.originalBytes ?: 0L

    // Fast downscaled copy (max 1280px) for smooth 60fps live preview & modal interactions
    private var previewSourceBitmap: Bitmap? = null
    private var currentResultPreviewBitmap: Bitmap? = null
    private var currentEditingPreviewBitmap: Bitmap? = null
    var lastResultFile: File? = null
        private set
    private var compressionJob: Job? = null
    private var piiJob: Job? = null
    private var estimateJob: Job? = null
    private var activeGeneration: Long = 0L
    private lateinit var floatingDockController: FloatingDockStateController
    private val dockLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateImageDockOwnership() }

    // Race-condition guard for async image loading
    private val loadToken = AtomicLong(0L)

    // On-device AI PII Detection Engine (UltraFace & YOLOv8 NCNN)
    private var piiEngine: PiiNcnnEngine? = null
    private val piiEngineLock = Any()

    @Volatile
    private var released = false
    private var piiReviewGeneration = 0L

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

    // Dialog coordinator delegating modal interactions
    private val dialogController = ImageStudioDialogController(
        activity = activity,
        scope = scope,
        editState = editState,
        getPreviewSourceBitmap = { previewSourceBitmap },
        getOriginalDimensions = {
            Pair(
                currentItem?.origWidth ?: previewSourceBitmap?.width ?: 1920,
                currentItem?.origHeight ?: previewSourceBitmap?.height ?: 1080
            )
        },
        renderLivePreview = { draftState -> renderLivePreview(draftState) },
        onEditsChanged = { refreshPreview() }
    )

    fun initWorkspace() {
        binding.btnImgStudioMenu.setOnClickListener { onNavigateHome() }
        binding.btnSelectImage.setOnClickListener { onPickImageRequest() }
        binding.btnImgAddMore.setOnClickListener { onAddMoreImageRequest() }
        binding.btnImgClearAll.setOnClickListener { clear() }
        binding.btnImgRemoveFile.setOnClickListener { removeCurrentItem() }

        binding.btnImgPrev.setOnClickListener {
            if (currentMediaIndex > 0) {
                selectMediaIndex(currentMediaIndex - 1)
            }
        }
        binding.btnImgNext.setOnClickListener {
            if (currentMediaIndex < selectedMediaList.size - 1) {
                selectMediaIndex(currentMediaIndex + 1)
            }
        }

        // SAF destination selection
        binding.tvImgDestinationPath.text = safManager.imageDestinationName
        binding.btnImgChangeDestination.setOnClickListener { onPickFolderRequest() }

        // Reset all edits button in edit summary card
        binding.btnImgResetAllEdits.setOnClickListener {
            val selected = currentItem ?: return@setOnClickListener
            if (isProcessing) return@setOnClickListener
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.confirm_reset_image_edits)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ui_reset) { _, _ ->
                    if (currentItem === selected && !isProcessing) resetEdits()
                }.show()
        }
        binding.btnImgResetPreview.setOnClickListener {
            binding.imgAfterPreview.scaleX = 1f
            binding.imgAfterPreview.scaleY = 1f
        }

        // In-place Format chips (JPG, PNG, WebP, HEIF, HEIC, AVIF, BMP, TIFF, GIF)
        binding.chipGroupImgFormat.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.isNotEmpty()) {
                val chip = binding.chipGroupImgFormat.findViewById<Chip>(checkedIds[0])
                outputConfig.format = when (chip?.id) {
                    R.id.chipImgPng -> "PNG"
                    R.id.chipImgWebp -> "WEBP"
                    R.id.chipImgHeif -> "HEIF"
                    R.id.chipImgHeic -> "HEIC"
                    R.id.chipImgAvif -> "AVIF"
                    R.id.chipImgBmp -> "BMP"
                    R.id.chipImgTiff -> "TIFF"
                    R.id.chipImgGif -> "GIF"
                    else -> "JPG"
                }
                val chosenFormat =
                    com.veilframe.app.media.compression.ImageFormatEncoder.Format.fromString(outputConfig.format)
                val hasLargeSource = selectedMediaList.any { item ->
                    ImagePreviewEngine.requiresStripExport(item.origWidth, item.origHeight)
                }
                if (hasLargeSource && !com.veilframe.app.media.compression.LargeImageStripExporter.supportsDirectStreamingFormat(
                        chosenFormat
                    )
                ) {
                    Toast.makeText(
                        activity,
                        "Large >heap photo loaded: full-res streaming supports JPEG, PNG, BMP, or TIFF. For ${outputConfig.format}, apply Resize/Crop under heap limit.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                refreshPreview()
            }
        }

        // Compression Goal (Percentage vs Target Size)
        binding.chipGroupImgGoal.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.isNotEmpty()) {
                val chip = binding.chipGroupImgGoal.findViewById<Chip>(checkedIds[0])
                val isTarget = chip?.id == R.id.chipGoalTargetSize
                outputConfig.compressionMode = if (isTarget) "target_size" else "percentage"

                if (isTarget) {
                    binding.layoutQualityContainer.visibility = View.GONE
                    binding.layoutTargetSizeContainer.visibility = View.VISIBLE
                    if (outputConfig.targetSizeKb == null) {
                        outputConfig.targetSizeKb = binding.sliderImgTargetSize.value.toInt()
                    }
                } else {
                    binding.layoutQualityContainer.visibility = View.VISIBLE
                    binding.layoutTargetSizeContainer.visibility = View.GONE
                }
                refreshPreview()
            }
        }

        // Quality slider
        binding.sliderImgQuality.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                outputConfig.quality = value.toInt()
                binding.tvImgQualityValue.text = "${outputConfig.quality}%"
                updateSizeEstimate()
            }
        }

        // Target size slider
        binding.sliderImgTargetSize.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                val kb = value.toInt()
                outputConfig.targetSizeKb = kb
                binding.tvImgTargetSizeValue.text = "$kb KB"
                updateSizeEstimate()
            }
        }

        // Target size preset chips
        binding.chipTarget50k.setOnClickListener {
            binding.sliderImgTargetSize.value = 50f
            outputConfig.targetSizeKb = 50
            binding.tvImgTargetSizeValue.text = "50 KB"
            updateSizeEstimate()
        }
        binding.chipTarget100k.setOnClickListener {
            binding.sliderImgTargetSize.value = 100f
            outputConfig.targetSizeKb = 100
            binding.tvImgTargetSizeValue.text = "100 KB"
            updateSizeEstimate()
        }
        binding.chipTarget250k.setOnClickListener {
            binding.sliderImgTargetSize.value = 250f
            outputConfig.targetSizeKb = 250
            binding.tvImgTargetSizeValue.text = "250 KB"
            updateSizeEstimate()
        }
        binding.chipTarget500k.setOnClickListener {
            binding.sliderImgTargetSize.value = 500f
            outputConfig.targetSizeKb = 500
            binding.tvImgTargetSizeValue.text = "500 KB"
            updateSizeEstimate()
        }
        binding.chipTarget1m.setOnClickListener {
            binding.sliderImgTargetSize.value = 1000f
            outputConfig.targetSizeKb = 1000
            binding.tvImgTargetSizeValue.text = "1000 KB"
            updateSizeEstimate()
        }

        // Tool modal triggers with origin views for transformational morphing
        binding.toolCrop.setOnClickListener { dialogController.showCropDialog(binding.toolCrop) }
        binding.toolResize.setOnClickListener { dialogController.showResizeDialog(binding.toolResize) }
        binding.toolRotate.setOnClickListener { dialogController.showRotateDialog(binding.toolRotate) }
        binding.toolColorFilter.setOnClickListener { dialogController.showColorFilterDialog(binding.toolColorFilter) }
        binding.toolExif.setOnClickListener { dialogController.showExifDialog(binding.toolExif) }
        binding.toolText.setOnClickListener { dialogController.showTextWatermarkDialog(binding.toolText) }
        binding.toolBlur.setOnClickListener { dialogController.showBlurDialog(binding.toolBlur) }
        binding.toolPiiRedact.setOnClickListener { runAutoPiiRedaction() }

        // Execute / cancel compression
        binding.btnImgExecute.setOnClickListener { handleExecute() }

        // Floating Action Dock state controller initialization
        floatingDockController = FloatingDockStateController(
            dockCard = binding.cardFloatingActionDock,
            primaryButton = binding.btnFloatingExecute,
            secondaryButton = binding.btnFloatingShare,
            onPrimaryClick = {
                when (floatingDockController.currentState) {
                    FloatingActionState.COMPLETED -> {
                        val f = lastResultFile
                        if (f != null && f.exists()) onExportFileRequest(f)
                    }

                    FloatingActionState.EMPTY -> {
                        onPickImageRequest()
                    }

                    else -> handleExecute()
                }
            },
            onSecondaryClick = {
                val f = lastResultFile
                if (f != null && f.exists()) onShareFileRequest(
                    f,
                    com.veilframe.app.storage.SafStorageManager.getExportMimeType(f)
                )
            },
            onCancelClick = { cancelExportFromUi() },
            onStateChanged = { updateImageDockOwnership() }
        )

        // Result save & share
        binding.btnImgSaveResult.setOnClickListener {
            val f = lastResultFile
            if (f != null && f.exists()) onExportFileRequest(f)
        }
        binding.btnImgShareResult.setOnClickListener {
            val f = lastResultFile
            if (f != null && f.exists()) onShareFileRequest(
                f,
                com.veilframe.app.storage.SafStorageManager.getExportMimeType(f)
            )
        }

        // Attach Material 3 Expressive tactile bounce to interactive controls
        val interactiveControls = listOf(
            binding.toolCrop,
            binding.toolResize,
            binding.toolRotate,
            binding.toolColorFilter,
            binding.toolExif,
            binding.toolText,
            binding.toolBlur,
            binding.toolPiiRedact,
            binding.btnImgExecute,
            binding.btnFloatingExecute,
            binding.btnFloatingShare,
            binding.btnImgSaveResult,
            binding.btnImgShareResult,
            binding.btnImgResetAllEdits,
            binding.btnImgResetPreview,
            binding.btnSelectImage,
            binding.btnImgAddMore,
            binding.btnImgClearAll,
            binding.btnImgRemoveFile
        )
        interactiveControls.forEach { view ->
            ExpressiveMotion.applyTouchBounce(view)
        }

        // Re-evaluate on every scroll/layout, including a short document or restored scroll.
        binding.scrollImageStudio.setOnScrollChangeListener { _, _, _, _, _ ->
            updateImageDockOwnership()
        }
        binding.scrollImageStudio.addOnLayoutChangeListener(dockLayoutListener)
        binding.scrollImageStudio.getChildAt(0)?.addOnLayoutChangeListener(dockLayoutListener)
        clear()
    }

    fun onDestinationFolderSelected(uri: Uri) {
        safManager.takePersistablePermission(uri)
        safManager.imageDestinationUri = uri
        val name = safManager.getFolderDisplayName(uri)
        safManager.imageDestinationName = name
        binding.tvImgDestinationPath.text = name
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
        binding.layoutImgProgress.visibility = View.VISIBLE
        binding.tvImgProgressStatus.text = "Loading ${uris.size} image(s)..."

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
                            activity.cacheDir, displayName,
                            { activity.contentResolver.openInputStream(uri) }) { cc.ensureActive() }
                        staged = cacheFile
                        val info = ImagePreviewEngine.probeInfo(cacheFile)
                            ?: throw java.io.IOException("Cannot determine source dimensions")
                        val decoded = ImagePreviewEngine.decodePreviewBitmap(cacheFile, maxDim = 1280)
                            ?: throw java.io.IOException("Cannot decode image preview")
                        preview = decoded
                        cc.ensureActive()
                        newItems.add(
                            StudioImageItem(
                                uri, cacheFile, displayName, cacheFile.length(),
                                info.displayWidth, info.displayHeight, decoded
                            )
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
                    if (currentToken != loadToken.get() || released || activity.isDestroyed || activity.isFinishing)
                        return@withContext
                    binding.layoutImgProgress.visibility = View.GONE

                    if (newItems.isEmpty()) {
                        if (!isAppend && selectedMediaList.isEmpty()) {
                            Toast.makeText(activity, "Failed to load image preview(s)", Toast.LENGTH_SHORT).show()
                        }
                        return@withContext
                    }

                    val previousSize = selectedMediaList.size
                    selectedMediaList.addAll(newItems)
                    adopted = true

                    binding.layoutImgEmptyState.visibility = View.GONE
                    binding.layoutImgSelectedState.visibility = View.VISIBLE
                    binding.btnImgClearAll.isEnabled = true
                    binding.toolCrop.isEnabled = true
                    binding.toolCrop.alpha = 1.0f
                    binding.toolResize.isEnabled = true
                    binding.toolResize.alpha = 1.0f
                    binding.toolRotate.isEnabled = true
                    binding.toolRotate.alpha = 1.0f
                    binding.toolColorFilter.isEnabled = true
                    binding.toolColorFilter.alpha = 1.0f
                    binding.toolExif.isEnabled = true
                    binding.toolExif.alpha = 1.0f
                    binding.toolText.isEnabled = true
                    binding.toolText.alpha = 1.0f
                    binding.toolBlur.isEnabled = true
                    binding.toolBlur.alpha = 1.0f
                    binding.toolPiiRedact.isEnabled = true
                    binding.toolPiiRedact.alpha = 1.0f
                    binding.btnImgExecute.isEnabled = true
                    binding.btnImgExecute.alpha = 1.0f
                    binding.btnFloatingExecute.isEnabled = true
                    binding.btnFloatingExecute.alpha = 1.0f

                    if (!isAppend || previousSize == 0) {
                        selectMediaIndexInternal(0, persistCurrent = false)
                        if (reviewPersonalInfo) runAutoPiiRedaction()
                    } else {
                        selectMediaIndex(previousSize)
                    }
                    binding.btnImgExecute.text = "Compress"
                }
            } finally {
                if (!adopted) newItems.forEach { item ->
                    item.previewBitmap?.recycle()
                    item.file.delete()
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
        lastResultFile = null
        // Detach the ImageView before retiring either owned preview bitmap.
        binding.imgAfterPreview.setImageDrawable(null)
        currentResultPreviewBitmap?.recycle()
        currentResultPreviewBitmap = null
        currentEditingPreviewBitmap?.recycle()
        currentEditingPreviewBitmap = null

        // The draft belongs to the previous selection, not the slot that
        // happens to occupy its index after removal or initial import.
        ImageStudioBatchEditContract.persistDraft(currentItem?.editState, editState, persistCurrent)

        currentMediaIndex = index
        val item = selectedMediaList[index]
        previewSourceBitmap = item.previewBitmap

        // Restore target item's edit state
        editState.copyFrom(item.editState)

        binding.tvImgFileName.text = item.displayName
        binding.tvImgFileSize.text = "${formatBytes(item.originalBytes)} • ${item.origWidth}x${item.origHeight}"
        binding.imgFileThumb.setImageBitmap(item.previewBitmap)
        binding.imgBeforePreview.setImageBitmap(item.previewBitmap)
        binding.tvImgBeforeSize.text = "${formatBytes(item.originalBytes)} (${item.origWidth} × ${item.origHeight} px)"

        val baseName = item.displayName.substringBeforeLast('.')
        binding.etImgOutputFilename.setText("compressed_${baseName}.${outputConfig.format.lowercase(Locale.US)}")

        updateNavigationUi()
        updateLargePhotoFormatConstraints()
        refreshPreview()
        syncFloatingDockState()
    }

    private fun updateNavigationUi() {
        val total = selectedMediaList.size
        if (total > 1) {
            binding.layoutImgNavRow.visibility = View.VISIBLE
            binding.scrollImgThumbnails.visibility = View.VISIBLE
            binding.tvImgPagination.text = "${currentMediaIndex + 1} / $total"
            binding.btnImgPrev.isEnabled = currentMediaIndex > 0
            binding.btnImgNext.isEnabled = currentMediaIndex < total - 1
            binding.tvImgSelectedCount.text = "$total images selected"
            renderThumbnailStrip()
        } else {
            binding.layoutImgNavRow.visibility = View.GONE
            binding.scrollImgThumbnails.visibility = View.GONE
            if (total == 1) {
                binding.tvImgSelectedCount.text = "1 image selected"
            }
        }
    }

    private fun renderThumbnailStrip() {
        val strip = binding.layoutImgThumbStrip
        strip.removeAllViews()
        val density = activity.resources.displayMetrics.density
        val sizePx = (48 * density).toInt()
        val marginPx = (4 * density).toInt()

        for ((idx, item) in selectedMediaList.withIndex()) {
            val card = com.google.android.material.card.MaterialCardView(activity).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    setMargins(marginPx, marginPx, marginPx, marginPx)
                }
                radius = 6 * density
                strokeWidth = if (idx == currentMediaIndex) (2 * density).toInt() else 0
                strokeColor = activity.getColor(R.color.vf_primary)
                cardElevation = if (idx == currentMediaIndex) 4 * density else 0f
            }
            val iv = android.widget.ImageView(activity).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                setImageBitmap(item.previewBitmap)
            }
            card.addView(iv)
            card.setOnClickListener { selectMediaIndex(idx) }
            strip.addView(card)
        }
    }

    fun removeCurrentItem() {
        if (selectedMediaList.isEmpty()) return
        val item = selectedMediaList.removeAt(currentMediaIndex)
        // Detach all view borrowers before retiring the removed preview.
        binding.imgFileThumb.setImageDrawable(null)
        binding.imgBeforePreview.setImageDrawable(null)
        binding.layoutImgThumbStrip.removeAllViews()
        previewSourceBitmap = null
        if (selectedMediaList.isEmpty()) clear()
        else {
            currentMediaIndex = currentMediaIndex.coerceAtMost(selectedMediaList.lastIndex)
            selectMediaIndexInternal(currentMediaIndex, persistCurrent = false)
        }
        item.previewBitmap?.recycle()
    }

    /**
     * Returns an owned preview bitmap. Never give a mutable selected-source
     * bitmap directly to redaction: it can mutate input pixels in place.
     * Full-resolution work is exclusively the explicit export pipeline.
     */
    fun renderLivePreview(state: ImageEditState = editState): Bitmap? {
        val item = currentItem ?: return null
        val src = previewSourceBitmap ?: return null
        return IsolatedImagePreviewRenderer.render(
            source = src,
            state = state,
            originalWidth = item.origWidth,
            originalHeight = item.origHeight
        )
    }

    fun refreshPreview() {
        updatePreviewBitmap()
    }

    fun updatePreviewBitmap() {
        val previewBmp = renderLivePreview(editState) ?: return
        // Treat rendered previews as owned buffers; replacing one must release
        // the old allocation after the view has been rebound.
        val old = currentEditingPreviewBitmap
        currentEditingPreviewBitmap = previewBmp
        binding.imgAfterPreview.setImageBitmap(previewBmp)
        if (old !== previewBmp) old?.recycle()
        val visualScale = (editState.resizeScale.toFloat() / 100f).coerceIn(0.2f, 2.5f)
        binding.imgAfterPreview.scaleX = visualScale
        binding.imgAfterPreview.scaleY = visualScale
        updateSizeEstimate()
    }

    fun updateSizeEstimate() {
        val item = currentItem
        val previewBmp = previewSourceBitmap
        val origFullW = item?.origWidth ?: previewBmp?.width ?: 1920
        val origFullH = item?.origHeight ?: previewBmp?.height ?: 1080

        val plan = ImageTransformEngine.calculateTransformPlan(origFullW, origFullH, editState, outputConfig)
        val targetW = plan.targetWidth
        val targetH = plan.targetHeight

        val isPassport = editState.cropAspect.contains("Passport", ignoreCase = true)
        val isPng = plan.outputFormat.equals("PNG", ignoreCase = true)

        if (isPassport) {
            val fallbackBytes = (targetW * targetH * 0.22).toLong()
            binding.tvImgQualityLabel.text = "Preset:"
            binding.tvImgQualityValue.text = "Passport Photo"
            binding.tvImgAfterSize.text = "~${formatBytes(fallbackBytes)} ($targetW × $targetH px • JPG)"
            estimateJob?.cancel()
            val bmp = previewSourceBitmap?.copy(Bitmap.Config.ARGB_8888, false)
            if (bmp != null) {
                val generation = activeGeneration
                val selected = currentItem
                val config = outputConfig.copy()
                val sourceBytes = originalBytes
                val job = scope.launch(Dispatchers.Default) {
                    kotlinx.coroutines.delay(100)
                    val probeBytes = ImageCompressionEngine.probeEncodeBytes(bmp, config)
                    if (probeBytes > 0) withContext(Dispatchers.Main) {
                        if (released || generation != activeGeneration || currentItem !== selected ||
                            !editState.cropAspect.contains("Passport", ignoreCase = true) || outputConfig != config
                        )
                            return@withContext
                        binding.tvImgAfterSize.text = "~${formatBytes(probeBytes)} ($targetW × $targetH px • JPG)"
                        val ratio = if (sourceBytes > 0) (100.0 - probeBytes.toDouble() / sourceBytes * 100.0).toInt()
                            .coerceIn(0, 99) else 0
                        binding.tvImgComparisonRatio.text =
                            "Total: ${formatBytes(sourceBytes)} → ~${formatBytes(probeBytes)} (-$ratio%)"
                    }
                }
                job.invokeOnCompletion { bmp.recycle() }
                estimateJob = job
            }
        } else if (outputConfig.compressionMode == "target_size") {
            val targetKb = outputConfig.targetSizeKb ?: 250
            val targetBytes = targetKb.toLong() * 1024L
            binding.tvImgQualityLabel.text = "Target Ceiling:"
            binding.tvImgQualityValue.text = "$targetKb KB"
            binding.tvImgAfterSize.text =
                "~${formatBytes(targetBytes)} ($targetW × $targetH px • ${outputConfig.format})"
            val ratio = if (originalBytes > 0) {
                (100.0 - (targetBytes.toDouble() / originalBytes.toDouble() * 100.0)).toInt().coerceIn(0, 99)
            } else 0
            binding.tvImgComparisonRatio.text =
                "Total: ${formatBytes(originalBytes)} → ~${formatBytes(targetBytes)} (-$ratio%)"
        } else if (isPng) {
            binding.tvImgQualityLabel.text = "Compression:"
            binding.tvImgQualityValue.text = "Deflate (Lossless)"
            binding.tvImgAfterSize.text = "$targetW × $targetH px • Deflate"
            binding.tvImgComparisonRatio.text = "PNG is lossless • Size determined by image complexity"
        } else {
            binding.tvImgQualityLabel.text = "Quality:"
            binding.tvImgQualityValue.text = "${outputConfig.quality}%"

            val estBytes = ImageCompressionEngine.estimateOutputBytes(
                originalBytes = originalBytes,
                origWidth = origFullW,
                origHeight = origFullH,
                targetWidth = targetW,
                targetHeight = targetH,
                outputConfig = outputConfig
            )

            binding.tvImgAfterSize.text = "~${formatBytes(estBytes)} ($targetW × $targetH px • ${outputConfig.format})"
            val ratio = if (originalBytes > 0) {
                (100.0 - (estBytes.toDouble() / originalBytes.toDouble() * 100.0)).toInt().coerceIn(0, 99)
            } else 0
            binding.tvImgComparisonRatio.text =
                "Total: ${formatBytes(originalBytes)} → ~${formatBytes(estBytes)} (-$ratio%)"
        }

        updateEditSummary()
        updateLargePhotoFormatConstraints()
    }

    private fun updateLargePhotoFormatConstraints() {
        val heapBudget = ImagePreviewEngine.safeHeapBudgetBytes()
        val requiresStreamOnly = selectedMediaList.indices.any { idx ->
            val item = selectedMediaList[idx]
            val stateForItem = if (idx == currentMediaIndex) editState else item.editState
            val plan = ImageTransformEngine.calculateTransformPlan(
                item.origWidth, item.origHeight, stateForItem, outputConfig
            )
            plan.targetWidth.toLong() * plan.targetHeight.toLong() * 4L > heapBudget
        }
        val nonStreamChips = listOf(
            binding.chipImgWebp,
            binding.chipImgHeif,
            binding.chipImgHeic,
            binding.chipImgAvif,
            binding.chipImgGif
        )
        nonStreamChips.forEach { chip ->
            chip.isEnabled = !requiresStreamOnly
            chip.alpha = if (requiresStreamOnly) 0.45f else 1.0f
        }
        if (requiresStreamOnly) {
            val currentFmt = com.veilframe.app.media.compression.ImageFormatEncoder.Format.fromString(outputConfig.format)
            if (!LargeImageStripExporter.supportsDirectStreamingFormat(currentFmt)) {
                val previousFormat = outputConfig.format
                outputConfig.format = "JPG"
                binding.chipImgJpg.isChecked = true
                currentItem?.let { item ->
                    val baseName = item.displayName.substringBeforeLast('.')
                    binding.etImgOutputFilename.setText("compressed_${baseName}.jpg")
                }
                Toast.makeText(
                    activity,
                    "Large >heap photo: switched from $previousFormat to JPG (full-res streaming supports JPG, PNG, BMP, TIFF; resize under heap limit to use $previousFormat).",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun updateEditSummary() {
        val hasEdits = editState.hasEdits()
        if (!hasEdits) {
            binding.tvImgSummaryEmpty.visibility = View.VISIBLE
            binding.layoutImgSummaryDetails.visibility = View.GONE
        } else {
            binding.tvImgSummaryEmpty.visibility = View.GONE
            binding.layoutImgSummaryDetails.visibility = View.VISIBLE

            if (editState.isCropped() || (editState.cropAspect != "Free" && editState.cropAspect != "Original")) {
                binding.tvImgSummaryCrop.visibility = View.VISIBLE
                binding.tvImgSummaryCrop.text = "Crop: ${editState.cropAspect}"
            } else {
                binding.tvImgSummaryCrop.visibility = View.GONE
            }

            if (editState.flipH || editState.flipV) {
                binding.tvImgSummaryRotate.visibility = View.VISIBLE
                val flipStr =
                    if (editState.flipH && editState.flipV) "Flip H+V" else if (editState.flipH) "Flip Horizontal" else "Flip Vertical"
                val rotStr =
                    if (editState.rotationAngle != 0f) "Rotate ${editState.rotationAngle.toInt()}° • $flipStr" else flipStr
                binding.tvImgSummaryRotate.text = rotStr
            } else if (editState.rotationAngle != 0f) {
                binding.tvImgSummaryRotate.visibility = View.VISIBLE
                binding.tvImgSummaryRotate.text = "Rotate: ${editState.rotationAngle.toInt()}°"
            } else {
                binding.tvImgSummaryRotate.visibility = View.GONE
            }

            if (editState.watermarkText.isNotEmpty()) {
                binding.tvImgSummaryCrop.visibility = View.VISIBLE
                val curCrop = if (editState.isCropped()) "Crop ${editState.cropAspect} • " else ""
                binding.tvImgSummaryCrop.text = "• ${curCrop}Watermark: \"${editState.watermarkText}\""
            }

            if (editState.resizeScale != 100 || editState.resizeWidth > 0) {
                binding.tvImgSummaryResize.visibility = View.VISIBLE
                binding.tvImgSummaryResize.text = if (editState.resizeWidth > 0) {
                    "• Resize: ${editState.resizeWidth}×${editState.resizeHeight} px"
                } else {
                    "• Resize: ${editState.resizeScale}%"
                }
            } else {
                binding.tvImgSummaryResize.visibility = View.GONE
            }

            if (editState.filter != "Default" && editState.filter != "None") {
                binding.tvImgSummaryFilter.visibility = View.VISIBLE
                binding.tvImgSummaryFilter.text = "• Filter: ${editState.filter}"
            } else {
                binding.tvImgSummaryFilter.visibility = View.GONE
            }

            val hasExifEdits = !editState.stripExif || editState.exifMake.isNotEmpty() ||
                    editState.exifModel.isNotEmpty() || editState.exifSoftware.isNotEmpty() ||
                    editState.exifDateTime.isNotEmpty() || editState.exifGps.isNotEmpty()
            if (hasExifEdits) {
                binding.tvImgSummaryExif.visibility = View.VISIBLE
                binding.tvImgSummaryExif.text =
                    if (editState.stripExif) "• EXIF: Privacy Scrubbed (Clean)" else "• EXIF: Custom Metadata"
            } else {
                binding.tvImgSummaryExif.visibility = View.GONE
            }

            if (editState.piiDetections.isNotEmpty()) {
                binding.tvImgSummaryPii.visibility = View.VISIBLE
                binding.tvImgSummaryPii.text =
                    "• AI Redact: ${editState.piiDetections.size} PII targets (${editState.piiRedactionStyle.label})"
            } else {
                binding.tvImgSummaryPii.visibility = View.GONE
            }

            if (editState.blurScope != ImageBlurScope.NONE) {
                binding.tvImgSummaryBlur.visibility = View.VISIBLE
                val brushInfo = if (editState.blurScope == ImageBlurScope.BRUSH) " (Custom Painted Mask)" else ""
                binding.tvImgSummaryBlur.text =
                    "• Blur: ${editState.blurScope.label} • ${editState.blurType.label} (r=${editState.blurRadius})$brushInfo"
            } else {
                binding.tvImgSummaryBlur.visibility = View.GONE
            }
        }
        syncFloatingDockState()
    }

    fun resetEdits() {
        editState.reset()
        outputConfig.quality = 85
        binding.sliderImgQuality.value = 85f
        binding.tvImgQualityValue.text = "85%"
        binding.chipImgJpg.isChecked = true
        outputConfig.format = "JPG"
        binding.imgAfterPreview.scaleX = 1f
        binding.imgAfterPreview.scaleY = 1f

        refreshPreview()
        Toast.makeText(activity, "Image edits reset to original", Toast.LENGTH_SHORT).show()
    }

    fun execute() {
        handleExecute()
    }

    /**
     * Executes multi-modal on-device AI PII detection across NCNN (UltraFace RFB-320 faces,
     * YOLOv8n vehicles/plates/screens/documents/people), WeChatQR/ML Kit barcodes, and ML Kit OCR text.
     */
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
            }
        )

        val gen = activeGeneration
        fun current() = !released && !activity.isDestroyed && !activity.isFinishing &&
                activeGeneration == gen && piiReviewGeneration == scanId && currentItem === item
        piiJob?.cancel()
        piiJob = scope.launch(Dispatchers.Default) {
            try {
                val engine = getOrInitPiiEngine()
                // Analyze the actual source pixels in bounded, overlapping native-size
                // regions. Scanning the 1280px preview used to erase small identifiers
                // that remain visible in the higher-resolution exported image.
                val scanContext = kotlin.coroutines.coroutineContext
                val summary = ImagePiiRegionScanner.scan(
                    context = activity,
                    file = item.file,
                    expectedWidth = item.origWidth,
                    expectedHeight = item.origHeight,
                    ncnnEngine = engine,
                    confThreshold = confThreshold,
                    checkActive = { scanContext.ensureActive() }
                )
                val detections = summary.detections

                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    if (!current()) return@withContext
                    if (summary.failedEngines.isNotEmpty()) {
                        // Engine failures on even ONE source-resolution tile mean the
                        // scan is incomplete. A short toast disappears too quickly
                        // and can make partial PII coverage appear fully verified.
                        // Require an explicit review decision, preserving any
                        // existing redaction boxes unless the user edits them.
                        val failedCount = summary.failedEngines.size
                        val failedExamples = summary.failedEngines.keys.take(4).joinToString(", ")
                        val remainder = if (failedCount > 4) " and ${failedCount - 4} more" else ""
                        val message = if (detections.isEmpty()) {
                            "No identifiers were confirmed, but $failedCount detector/tile " +
                                    "passes failed ($failedExamples$remainder). This is NOT a " +
                                    "clean scan. Existing redactions remain unchanged. " +
                                    "Retry or inspect the image manually."
                        } else {
                            "${detections.size} possible identifiers were found, but " +
                                    "$failedCount detector/tile passes failed " +
                                    "($failedExamples$remainder). Unscanned areas may still " +
                                    "contain private details. Review these boxes and inspect " +
                                    "the entire image before exporting."
                        }
                        val warning = MaterialAlertDialogBuilder(activity)
                            .setTitle("PII scan incomplete")
                            .setMessage(message)
                            .setPositiveButton("OK", null)
                        if (detections.isNotEmpty()) {
                            warning.setPositiveButton("Review available boxes") { _, _ ->
                                if (current()) {
                                    showPiiRedactionSelectionDialog(detections, item, summary.coverageNote, ::current)
                                }
                            }.setNegativeButton("Cancel", null)
                        }
                        warning.show()
                        return@withContext
                    }

                    if (detections.isEmpty()) {
                        val partialPrefix = summary.coverageNote?.let { "$it " } ?: ""
                        Toast.makeText(
                            activity,
                            "${partialPrefix}No additional PII targets detected; existing redactions preserved. Inspect the image before export.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@withContext
                    }

                    showPiiRedactionSelectionDialog(detections, item, summary.coverageNote, ::current)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { progressDialog.dismiss() }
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
        item: StudioImageItem,
        coverageNote: String? = null,
        isCurrent: () -> Boolean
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
                defaultChecked = (det.piiClass != PiiClass.PERSON)
            )
        }
        val subtitleText = buildString {
            append("Multi-modal scan: UltraFace, YOLOv8n objects/screens, QR/barcodes & sensitive OCR text. Select individual items to redact.")
            if (!coverageNote.isNullOrBlank()) {
                append("\n\nCoverage notice: ")
                append(coverageNote)
            }
        }

        PiiRedactionDialog.showItemSelectionDialog(
            context = activity,
            title = "Detected Sensitive Targets (${detections.size})",
            subtitle = subtitleText,
            items = items,
            availableStyles = PiiRedactionStyle.entries,
            initialStyle = editState.piiRedactionStyle,
            hasActiveRedactions = editState.piiDetections.isNotEmpty(),
            onApply = { chosenIds, chosenStyle ->
                if (!isCurrent()) return@showItemSelectionDialog
                val selectedDetections = detections.filterIndexed { idx, _ -> "pii_$idx" in chosenIds }
                if (selectedDetections.isEmpty()) {
                    Toast.makeText(activity, "No targets selected for redaction", Toast.LENGTH_SHORT).show()
                    return@showItemSelectionDialog
                }

                editState.piiDetections = selectedDetections
                editState.piiRedactionStyle = chosenStyle
                refreshPreview()

                // The preview may be cropped, rotated or filtered. It cannot
                // certify final exported pixels using untransformed source boxes.
                val statusSuffix = if (chosenStyle.isForensicLayerC)
                    "Solid redaction applied; inspect the exported image. Detection is not a privacy guarantee."
                else "Visual obfuscation (${chosenStyle.label}); original details may remain recoverable."
                Toast.makeText(
                    activity,
                    "Selected ${selectedDetections.size} redaction targets.\n$statusSuffix",
                    Toast.LENGTH_LONG
                ).show()

                // Do not persist or log sensitive recognition labels.
            },
            onClear = {
                if (!isCurrent()) return@showItemSelectionDialog
                editState.piiDetections = emptyList()
                refreshPreview()
                Toast.makeText(activity, "AI PII redactions cleared", Toast.LENGTH_SHORT).show()
            }
        )
    }

    fun release() {
        released = true
        binding.scrollImageStudio.removeOnLayoutChangeListener(dockLayoutListener)
        binding.scrollImageStudio.getChildAt(0)?.removeOnLayoutChangeListener(dockLayoutListener)
        binding.scrollImageStudio.setOnScrollChangeListener(null as androidx.core.widget.NestedScrollView.OnScrollChangeListener?)
        if (::floatingDockController.isInitialized) floatingDockController.destroy()
        loadToken.incrementAndGet()
        estimateJob?.cancel()
        estimateJob = null
        piiJob?.cancel()
        piiJob = null
        compressionJob?.cancel()
        compressionJob = null
        released = true
        piiReviewGeneration++
        val retired = synchronized(piiEngineLock) { piiEngine.also { piiEngine = null } }
        // Native close may wait for in-flight inference. Do not block UI teardown.
        if (retired != null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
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
        binding.layoutImgProgress.visibility = View.GONE
        binding.btnImgExecute.text = "Compress"
        Toast.makeText(activity, "Compression cancelled", Toast.LENGTH_SHORT).show()
        syncFloatingDockState()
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

        if (selectedMediaList.size > 1) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("Export individual image edits")
                .setMessage(
                    "Every image will use its own saved crop, rotation, filter, blur and PII redactions. " +
                            "Edits on the currently selected image are NOT copied to other images. " +
                            "Review and scan each image separately before exporting sensitive photos."
                )
                .setNegativeButton("Review images", null)
                .setPositiveButton("Export per-image edits") { _, _ ->
                    if (compressionJob?.isActive != true && selectedMediaList.isNotEmpty()) {
                        executeCompression()
                    }
                }
                .show()
        } else executeCompression()
    }

    private fun executeCompression() {
        val itemsToProcess = selectedMediaList.toList()
        if (itemsToProcess.isEmpty()) return
        // One authoritative edit model per source file. Snapshot synchronously
        // before launching IO so dialog/nav changes cannot mix revisions.
        currentItem?.editState?.copyFrom(editState)
        val editsAtExport = ImageStudioBatchEditContract.snapshot(
            itemsToProcess.map { it.editState },
            currentMediaIndex,
            editState
        )

        val exportConfig = outputConfig.copy()
        val destUri = safManager.imageDestinationUri
        val destName = safManager.imageDestinationName
        val ext = exportConfig.format.lowercase(Locale.US)
        val rawName = binding.etImgOutputFilename.text.toString().trim()
        val safeBase = ImageStudioBatchArchive.safeBaseName(rawName)

        val generation = ++activeGeneration
        binding.layoutImgProgress.visibility = View.VISIBLE
        binding.btnImgExecute.text = "Cancel"
        floatingDockController.transitionTo(FloatingActionState.PROCESSING)

        compressionJob = scope.launch(Dispatchers.IO) {
            var outDir: File? = null
            var resultPreview: Bitmap? = null
            var committed = false
            val createdDocuments = mutableListOf<Uri>()
            val encodedFiles = mutableListOf<File>()
            fun rollback(): Int = ImageStudioBatchExportAcceptance.rollbackCreated(
                createdDocuments, safManager::deleteCreatedDocument
            )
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
                        binding.tvImgProgressStatus.text = "Processing ${idx + 1} of $total: ${item.displayName}"
                    }

                    val outFilename = if (total == 1) "$safeBase.$ext" else "${safeBase}_${idx + 1}.$ext"
                    val outFile = File(ownedDir, outFilename)

                    // Never copy preview-space PII boxes or source-specific brush
                    // coordinates from another photograph during batch publication.
                    val itemEditState = editsAtExport[idx]

                    var fullResBmp: Bitmap? = null
                    var transformedBmp: Bitmap? = null
                    try {
                        // DEFERRED FULL RESOLUTION DECODE OR STRIP EXPORT (FOR 48-108 MP):
                        fullResBmp = ImagePreviewEngine.decodeFullResolutionExact(item.file)
                        val result = if (fullResBmp != null) {
                            ImageStudioBatchExportAcceptance.requireOriginalDimensions(
                                item.origWidth, item.origHeight, fullResBmp.width, fullResBmp.height
                            )
                            // Apply non-destructive transforms to full-res bitmap
                            transformedBmp = ImageTransformEngine.transform(
                                src = fullResBmp,
                                state = itemEditState,
                                origFullW = item.origWidth,
                                origFullH = item.origHeight,
                                useFullRes = true,
                                mutateInputAllowed = true
                            )
                            ImageCompressionEngine.compress(
                                srcFile = item.file,
                                outFile = outFile,
                                editState = itemEditState,
                                outputConfig = exportConfig,
                                processedBitmap = transformedBmp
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
                                checkpoint = { exportContext.ensureActive() }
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
                                "Could not encode ${item.displayName}: ${result.error ?: "empty output"}"
                            )
                        }
                    } finally {
                        if (transformedBmp !== fullResBmp) transformedBmp?.recycle()
                        fullResBmp?.recycle()
                    }
                }

                // Finish all encoding before creating any external document. A
                // later transfer failure rolls back only this batch's newly created URIs.
                ImageStudioBatchExportAcceptance.requireComplete(total, successCount, 0, false)
                // Save/Share accept a single artifact. For a multi-image job it
                // must contain the entire batch, not merely its final image.
                val resultArtifact = if (total == 1) encodedFiles.single() else {
                    File(ownedDir, "$safeBase.zip").also { archive ->
                        ImageStudioBatchArchive.writeVerified(encodedFiles, archive) {
                            coroutineContext.ensureActive()
                        }
                    }
                }
                if (destUri != null) {
                    val mime = com.veilframe.app.storage.SafStorageManager.getExportMimeType(encodedFiles.first())
                    for (file in encodedFiles) {
                        coroutineContext.ensureActive()
                        val created = safManager.copyVerifiedFileToDocumentTree(file, destUri, mime) {
                            coroutineContext.ensureActive()
                        }
                        createdDocuments.add(created)
                        exportedCount++
                    }
                }
                coroutineContext.ensureActive()
                ImageStudioBatchExportAcceptance.requireComplete(
                    requested = total,
                    encoded = successCount,
                    copiedToDestination = exportedCount,
                    destinationSelected = destUri != null
                )
                resultPreview = lastSavedFile?.let {
                    ImagePreviewEngine.decodePreviewBitmap(it, maxDim = 1280)
                }
                withContext(Dispatchers.Main) {
                    if (generation != activeGeneration) return@withContext
                    binding.layoutImgProgress.visibility = View.GONE
                    binding.btnImgExecute.text = "Compress again"

                    if (successCount > 0 && lastSavedFile != null && resultArtifact.isFile && resultArtifact.length() > 0L) {
                        lastResultFile = resultArtifact
                        committed = true
                        val oldResult = currentResultPreviewBitmap
                        val oldEditing = currentEditingPreviewBitmap
                        currentResultPreviewBitmap = resultPreview
                        resultPreview = null
                        currentEditingPreviewBitmap = null
                        if (currentResultPreviewBitmap != null) {
                            binding.imgAfterPreview.setImageBitmap(currentResultPreviewBitmap)
                        } else {
                            binding.imgAfterPreview.setImageDrawable(null)
                        }
                        oldResult?.recycle()
                        if (oldEditing !== oldResult) oldEditing?.recycle()
                        binding.tvImgAfterSize.text = if (total == 1)
                            "${formatBytes(lastSavedFile.length())} (${exportConfig.format})"
                        else "${formatBytes(resultArtifact.length())} (ZIP • $total images; last image preview)"
                        val ratio = if (totalOriginalBytes > 0) {
                            (100.0 - (totalCompressedBytes.toDouble() / totalOriginalBytes.toDouble() * 100.0)).toInt()
                                .coerceIn(0, 99)
                        } else 0
                        binding.tvImgComparisonRatio.text =
                            "Saved: ${formatBytes(totalOriginalBytes)} → ${formatBytes(totalCompressedBytes)} (-$ratio%)"
                        binding.tvImgActualStats.visibility = View.VISIBLE
                        binding.tvImgActualStats.text =
                            "Processed $successCount of $total images • Exported $exportedCount • Saved $ratio%" +
                                    if (total > 1) " • Save/Share: all images in ZIP" else ""
                        binding.layoutImgResultActions.visibility = View.VISIBLE

                        val destMsg = if (destUri != null) "\nSaved to: $destName" else ""
                        Toast.makeText(
                            activity,
                            "Successfully compressed $successCount image(s)! (-$ratio%)$destMsg",
                            Toast.LENGTH_SHORT
                        ).show()
                        ExpressiveMotion.playJellyBounce(binding.btnImgExecute)
                        ExpressiveMotion.playJellyBounce(binding.btnFloatingExecute)

                        floatingDockController.transitionTo(
                            FloatingActionState.COMPLETED,
                            actionTitle = "Save",
                            secondaryTitle = "Share"
                        )
                        if (destUri != null && exportedCount > 0) {
                            floatingDockController.onSaved()
                        }
                    } else {
                        Toast.makeText(activity, "Compression failed to produce valid outputs", Toast.LENGTH_LONG)
                            .show()
                        floatingDockController.transitionTo(FloatingActionState.READY, actionTitle = "Compress")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failedCleanup = if (!committed) rollback() else 0
                val cleanupNotice =
                    if (failedCleanup > 0) " Destination refused cleanup of $failedCleanup file(s)." else ""
                Log.e("VeilFrame.ImageStudioController", "Compression failure: ${e.message}$cleanupNotice", e)
                withContext(Dispatchers.Main) {
                    if (generation != activeGeneration) return@withContext
                    binding.layoutImgProgress.visibility = View.GONE
                    binding.btnImgExecute.text = "Compress"
                    Toast.makeText(activity, "Image compression error: ${e.message}$cleanupNotice", Toast.LENGTH_LONG)
                        .show()
                    syncFloatingDockState()
                }
            } finally {
                resultPreview?.recycle()
                if (!committed) {
                    val failedCleanup = rollback()
                    if (failedCleanup > 0) Log.e(
                        "VeilFrame.ImageStudioController",
                        "Destination refused rollback of $failedCleanup newly created file(s)"
                    )
                    outDir?.deleteRecursively()
                }
                // deepCopy() created separate owned mask bitmaps for export; do not
                // recycle the live per-image edit models still used by preview.
                editsAtExport.forEach { state ->
                    state.blurBrushMask?.recycle()
                    state.blurBgSubjectCutout?.recycle()
                }
            }
        }.also { job ->
            job.invokeOnCompletion {
                scope.launch(Dispatchers.Main.immediate) {
                    // Completion follows rollback/final cleanup. An old generation must
                    // never reset a newer export's controls or re-enable a released editor.
                    if (released || generation != activeGeneration || compressionJob !== job) return@launch
                    compressionJob = null
                    if (floatingDockController.currentState == FloatingActionState.PROCESSING) {
                        binding.layoutImgProgress.visibility = View.GONE
                        binding.btnImgExecute.text = "Compress"
                        syncFloatingDockState()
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
        binding.imgAfterPreview.setImageDrawable(null)
        binding.imgFileThumb.setImageDrawable(null)
        binding.imgBeforePreview.setImageDrawable(null)
        binding.layoutImgThumbStrip.removeAllViews()
        currentEditingPreviewBitmap?.recycle()
        currentEditingPreviewBitmap = null
        selectedMediaList.forEach { it.previewBitmap?.recycle() }
        selectedMediaList.clear()
        currentMediaIndex = 0
        previewSourceBitmap = null
        currentResultPreviewBitmap?.recycle()
        currentResultPreviewBitmap = null
        lastResultFile = null
        piiJob?.cancel()
        piiJob = null
        compressionJob?.cancel()
        compressionJob = null

        binding.layoutImgNavRow.visibility = View.GONE
        binding.scrollImgThumbnails.visibility = View.GONE
        binding.layoutImgThumbStrip.removeAllViews()

        binding.layoutImgEmptyState.visibility = View.VISIBLE
        binding.layoutImgSelectedState.visibility = View.GONE
        binding.btnImgClearAll.isEnabled = false
        binding.toolCrop.isEnabled = false
        binding.toolCrop.alpha = 0.5f
        binding.toolResize.isEnabled = false
        binding.toolResize.alpha = 0.5f
        binding.toolRotate.isEnabled = false
        binding.toolRotate.alpha = 0.5f
        binding.toolColorFilter.isEnabled = false
        binding.toolColorFilter.alpha = 0.5f
        binding.toolExif.isEnabled = false
        binding.toolExif.alpha = 0.5f
        binding.toolText.isEnabled = false
        binding.toolText.alpha = 0.5f
        binding.toolBlur.isEnabled = false
        binding.toolBlur.alpha = 0.5f
        binding.toolPiiRedact.isEnabled = false
        binding.toolPiiRedact.alpha = 0.5f
        listOf(
            binding.chipImgWebp,
            binding.chipImgHeif,
            binding.chipImgHeic,
            binding.chipImgAvif,
            binding.chipImgGif
        ).forEach { chip ->
            chip.isEnabled = true
            chip.alpha = 1.0f
        }
        binding.tvImgSummaryPii.visibility = View.GONE
        binding.tvImgSummaryBlur.visibility = View.GONE

        binding.imgFileThumb.setImageDrawable(null)
        binding.imgBeforePreview.setImageDrawable(null)
        binding.imgAfterPreview.setImageDrawable(null)
        binding.tvImgBeforeSize.text = "0 B • Original"
        binding.tvImgAfterSize.text = "~0 B (JPG)"
        binding.tvImgActualStats.visibility = View.GONE
        binding.layoutImgResultActions.visibility = View.GONE
        binding.btnImgExecute.text = "Select image"
        binding.btnImgExecute.isEnabled = false
        binding.btnImgExecute.alpha = 0.5f
        binding.btnFloatingExecute.isEnabled = false
        binding.btnFloatingExecute.alpha = 0.5f
        editState.reset()
        updateEditSummary()
        updateLargePhotoFormatConstraints()
        syncFloatingDockState()
    }

    // Helpers
    private fun queryFileSize(uri: Uri): Long {
        return try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst() && sizeIndex != -1) cursor.getLong(sizeIndex) else 0L
            } ?: 0L
        } catch (_: Exception) {
            0L
        }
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

    /**
     * Synchronizes the floating quick action dock with current media and execution state.
     */
    private fun updateImageDockOwnership() {
        if (released || !::floatingDockController.isInitialized) return
        val ownership = imageDockOwnership(
            floatingDockController.currentState,
            atBottom = !binding.scrollImageStudio.canScrollVertically(1)
        )
        // INVISIBLE preserves inline geometry, allowing the scroll position to converge
        // without a feedback loop; GONE removes the overlay from hit testing and TalkBack.
        binding.cardFloatingActionDock.visibility = if (ownership.floating) View.VISIBLE else View.GONE
        binding.btnImgExecute.visibility = if (ownership.inlineExecute) View.VISIBLE else View.INVISIBLE
        binding.layoutImgResultActions.visibility = when {
            ownership.inlineResult -> View.VISIBLE
            floatingDockController.currentState == FloatingActionState.COMPLETED -> View.INVISIBLE
            else -> View.GONE
        }
    }

    fun syncFloatingDockState() {
        if (!::floatingDockController.isInitialized) return
        val hasMedia = (selectedMediaList.isNotEmpty() && currentItem != null)
        val isBusy = (compressionJob?.isActive == true)
        val hasResult = (lastResultFile != null && lastResultFile?.exists() == true)

        if (!hasMedia) {
            floatingDockController.transitionTo(FloatingActionState.EMPTY, actionTitle = "Pick a File")
            return
        }

        if (isBusy) {
            floatingDockController.transitionTo(FloatingActionState.PROCESSING)
            return
        }

        if (hasResult) {
            floatingDockController.transitionTo(
                FloatingActionState.COMPLETED,
                actionTitle = "Save",
                actionIcon = R.drawable.ic_action_save,
                secondaryTitle = "Share",
                secondaryIcon = R.drawable.ic_action_share
            )
        } else {
            floatingDockController.transitionTo(
                FloatingActionState.READY,
                actionTitle = "Process Image",
                actionIcon = R.drawable.ic_compress
            )
        }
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
    }
}
