package com.veilframe.app.pdf

import android.annotation.SuppressLint
import android.util.Log
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.content.res.ColorStateList
import com.veilframe.app.qr.ui.QrColorPickerDialog
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.ui.dialogs.showWithTypography
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.veilframe.app.pdf.ui.PdfMergeFileListAdapter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.veilframe.app.R
import com.veilframe.app.databinding.ItemPdfMergeFileBinding
import com.veilframe.app.databinding.LayoutPdfQuickToolBinding
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.MergePageItem
import com.veilframe.app.pdf.operations.MergeItem
import com.veilframe.app.pdf.operations.loadMergePdf
import com.veilframe.app.pdf.operations.OfficeSourceFormat
import com.veilframe.app.pdf.operations.PdfFormFiller
import com.veilframe.app.pdf.operations.PdfMetadataManager
import com.veilframe.app.pdf.operations.PdfSecurityOptions
import com.veilframe.app.pdf.operations.PdfSigner
import com.veilframe.app.pdf.operations.RotationAngle
import com.veilframe.app.pdf.ui.PdfMergePageAdapter
import com.veilframe.app.pdf.ui.PdfPageThumbnailAdapter
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import androidx.core.graphics.toColorInt

/**
 * Controller managing specialized single-action quick tools in the PDF Suite:
 * Merge, Split, Compress (dual engine), Rotate, Reorder, Delete, Lock, Sign (touch Bézier),
 * Form Filling, HTML/Office to PDF, and Metadata Sanitization.
 * Enhanced with interactive page previews, merge reordering, and visual split/delete controls.
 */
class PdfQuickToolController(
    private val activity: AppCompatActivity,
    private val binding: LayoutPdfQuickToolBinding,
    private val scope: CoroutineScope,
    private val onPickFileRequest: (mimeTypes: Array<String>, multiple: Boolean) -> Unit,
    private val onSaveFileRequest: (ByteArray, String) -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onSaveFileFromDiskRequest: ((File, String) -> Unit)? = null
) : ToolWorkStateContract {

    enum class QuickMode(val title: String, val subtitle: String, val buttonText: String) {
        MERGE("Merge PDF", "Combine multiple documents into one", "Merge & Export PDF"),
        SPLIT("Split PDF", "Extract pages into separate documents", "Split & Export"),
        COMPRESS("Compress PDF", "Preserve document structure, or explicitly choose image-only output", "Compress & Export PDF"),
        ROTATE("Rotate Pages", "Modulo 90°, 180°, 270° orientation fix", "Rotate & Export PDF"),
        REORDER("Reorder Pages", "Rearrange page sequence order", "Reorder & Export PDF"),
        DELETE("Delete Pages", "Purge unwanted sheets from document", "Delete Pages & Export"),
        LOCK("Lock PDF", "256-bit AES encryption & permissions", "Encrypt & Save PDF"),
        SIGN("Add Visual Signature", "Drawn signature overlay; not cryptographically signed", "Stamp Signature & Export"),
        FILL_FORMS("Fill Forms", "Interactive AcroForm values editing", "Apply Form Values & Export"),
        HTML_TO_PDF("HTML to PDF", "Convert HTML code to PDF document", "Convert HTML to PDF"),
        DOC_TO_PDF("DOC to PDF", "Offline DOCX & XLSX conversion", "Convert Office to PDF"),
        PDF_TO_IMAGE("PDF to Image", "Batch export pages to WebP/PNG/JPG", "Export Page Images"),
        IMAGE_TO_PDF("Image to PDF", "Compile gallery photos into PDF", "Compile PDF"),
        METADATA("PDF Metadata", "Inspect Info; remove explicit PDF metadata and private application tags", "Save PDF Metadata")
    }

    private var activeMode: QuickMode = QuickMode.MERGE
    val currentMode: QuickMode get() = activeMode
    internal fun snapshotSourceUris(): List<Uri> = selectedUris.toList()
    internal fun snapshotPageDraft(): PdfPageDraft? {
        pendingRestoredDraft?.let { return it }
        if (activeMode == QuickMode.MERGE && !binding.chipMergeModePages.isChecked && selectedUris.isNotEmpty()) {
            val admitted = mergeInspectedSources.takeIf { it.map { item -> item.uri } == selectedUris }
            return PdfPageDraft(admitted?.size ?: 0, emptyList(), "FILES",
                sourceHashes = admitted?.mapNotNull { it.sourceSha256 }.orEmpty())
        }
        if (activeMode == QuickMode.MERGE && binding.chipMergeModePages.isChecked) {
            val items = mergePageAdapter?.getItems().orEmpty()
            val hashes = mergeSourceHashes(items)
            // Keep an invalid marker for an unfinished plan; never restore as file-order merge.
            if (mergePageReadySources != selectedUris.toList() || hashes == null) {
                return PdfPageDraft(0, emptyList(), "PAGES")
            }
            return PdfPageDraft(items.size, items.map { it.overallPageNumber }, "PAGES", sourceHashes = hashes)
        }
        if (!isSourceReady || primaryDocPages !in 1..10_000) return null
        val pages = when (activeMode) {
            QuickMode.SPLIT -> splitThumbnailAdapter?.getSelectedPages()?.sorted()
            QuickMode.REORDER -> rotateThumbnailAdapter?.getPageOrder()
            QuickMode.DELETE -> rotateThumbnailAdapter?.getDeletedPages()?.sorted()
            QuickMode.ROTATE -> rotateThumbnailAdapter?.getSelectedPages()?.sorted()
            else -> null
        } ?: return null
        val option = when (activeMode) {
            QuickMode.SPLIT -> when (binding.chipGroupSplitMode.checkedChipId) {
                R.id.chipSplitSelected -> "SELECTED"
                R.id.chipSplitFixedRanges -> "RANGES"
                else -> "ALL"
            }
            QuickMode.ROTATE -> when (binding.chipGroupRotateAngle.checkedChipId) {
                R.id.chipRotate180 -> "180"
                R.id.chipRotate270 -> "270"
                else -> "90"
            }
            QuickMode.REORDER -> if (binding.chipReorderManual.isChecked) "MANUAL" else "DRAG"
            else -> ""
        }
        val range = if (activeMode == QuickMode.SPLIT && option == "RANGES")
            binding.etSplitRanges.text?.toString().orEmpty() else ""
        // Preserve a marker for an oversized draft instead of silently changing its meaning.
        return PdfPageDraft(primaryDocPages, pages, option, if (range.length <= 4096) range else " ".repeat(4097),
            primarySourceHash?.let(::listOf).orEmpty())
    }

    internal fun restoreSources(uris: List<Uri>, draft: PdfPageDraft?) = handleFilesSelectedInternal(uris, draft)
    private val selectedUris = mutableListOf<Uri>()
    private var primaryDocName: String = "document.pdf"
    private var primaryDocPages: Int = 1
    private var primarySourceHash: String? = null
    private var pendingRestoredDraft: PdfPageDraft? = null
    private var restoreReviewRequired = false
    private var isExecuting: Boolean = false
    private var isSaved: Boolean = false
    private var isSourceReady: Boolean = false
    private var activeJob: Job? = null
    private var selectionGeneration: Long = 0L
    private var pendingSaveGeneration: Long? = null
    private var officePreviewBitmap: Bitmap? = null
    private var officePreviewIdentity: OfficeSourceSnapshot.Identity? = null
    private var mergePageRequest = 0L
    private var mergePageLoadJob: Job? = null
    private var mergePageReadySources: List<Uri>? = null
    private var mergeInspectedSources: List<MergeItem> = emptyList()

    private fun clearOfficePreview() {
        binding.ivDocVisualPreview.setImageDrawable(null)
        officePreviewBitmap?.recycle()
        officePreviewBitmap = null
        officePreviewIdentity = null
    }

    /** The document picker is not a save: only a completed SAF copy may mark the output saved. */
    fun onSaveResult(success: Boolean) {
        if (pendingSaveGeneration == selectionGeneration && success) isSaved = true
        pendingSaveGeneration = null
    }

    private fun markExportPending() {
        pendingSaveGeneration = selectionGeneration
        isSaved = false
    }
    private val transientJobs = Collections.synchronizedSet(mutableSetOf<Job>())

    private class ExecutionGeneration(val value: Long) :
        kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<ExecutionGeneration>
    }

    private fun launchTransient(
        owner: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
        block: suspend CoroutineScope.() -> Unit
    ): Job {
        val job = scope.launch(Dispatchers.IO + owner, block = block)
        transientJobs.add(job)
        job.invokeOnCompletion { transientJobs.remove(job) }
        return job
    }

    private fun cancelTransientJobs() {
        synchronized(transientJobs) {
            transientJobs.toList().forEach { it.cancel() }
            transientJobs.clear()
        }
    }

    private val pdfSigner by lazy { PdfSigner(activity) }
    private val quickExecutor by lazy { PdfQuickOperationExecutor(activity.applicationContext, pdfSigner) }
    private val pdfFormFiller by lazy { PdfFormFiller() }
    private val formEditor = PdfAcroFormEditor(activity)
    private val metadataManager by lazy { PdfMetadataManager() }
    private val thumbnailLoader by lazy { PdfThumbnailLoader(activity) }
    private val pagePreviews by lazy { PdfQuickPagePreviews(activity,scope,thumbnailLoader) }
    private val signatureDialogs by lazy { PdfQuickSignatureDialogs(activity,scope,pdfSigner) }

    private var splitThumbnailAdapter: PdfPageThumbnailAdapter? = null
    private var rotateThumbnailAdapter: PdfPageThumbnailAdapter? = null
    private var mergePageAdapter: PdfMergePageAdapter? = null
    private var mergeFileListAdapter: com.veilframe.app.pdf.ui.PdfMergeFileListAdapter? = null
    private var rotateItemTouchHelper: ItemTouchHelper? = null
    private var mergeItemTouchHelper: ItemTouchHelper? = null
    private var mergeFilesItemTouchHelper: ItemTouchHelper? = null
    private var selectedSignColor: Int = Color.BLACK
    private var signPosXPercent: Float = 70f
    private var signPosYPercent: Float = 10f
    private var signScaleFactor: Float = 1.0f
    private var scaleGestureDetector: ScaleGestureDetector? = null

    override fun hasPickedMedia(): Boolean = selectedUris.isNotEmpty()
    override fun hasUnsavedWork(): Boolean = selectedUris.isNotEmpty() && !isSaved
    override val isProcessing: Boolean get() = isExecuting

    override fun discardAndReleaseAllResources() {
        formEditor.dismiss()
        pagePreviews.invalidate()
        signatureDialogs.invalidate()
        selectionGeneration++
        pendingSaveGeneration = null
        activeJob?.cancel()
        activeJob = null
        cancelTransientJobs()
        invalidateMergePagePlan()
        selectedUris.clear()
        primaryDocName = "document.pdf"
        primaryDocPages = 1
        primarySourceHash = null
        pendingRestoredDraft = null
        restoreReviewRequired = false
        mergeInspectedSources = emptyList()
        isExecuting = false
        isSaved = false
        isSourceReady = false
        binding.btnSignCanvasSave.isEnabled = true
        splitThumbnailAdapter?.clear()
        rotateThumbnailAdapter?.clear()
        thumbnailLoader.clearCache()
        binding.pdfSignCanvasView.reset()
        binding.layoutPdfSignCanvasOverlay.visibility = View.GONE
        binding.viewSignaturePad.clear()
        binding.viewSignaturePad.isDrawingEnabled = false
        binding.ivSignMiniaturePreview.setImageDrawable(null)
        binding.ivSignMiniaturePreview.visibility = View.GONE
        binding.tvSignIndicatorPlaceholder.visibility = View.VISIBLE
        binding.ivSignPagePreview.setImageDrawable(null)
        binding.pbSignPreviewLoading.visibility = View.GONE
        binding.containerQuickToolDocInfo.visibility = View.GONE
        binding.containerQuickToolEmptyState.visibility = View.VISIBLE
        binding.btnPdfQuickToolReset.visibility = View.GONE
        binding.panelParamDocPreview.visibility = View.GONE
        binding.cardDocVisualPreview.visibility = View.GONE
        clearOfficePreview()
        binding.pbDocVisualLoading.visibility = View.GONE
        binding.tvDocPreviewSummary.text = ""
        binding.tvDocPreviewContent.text = ""
        binding.etCustomMergeOrder.setText("")
        binding.etCustomPageOrder.setText("")
        mergeFileListAdapter?.clearAll()
        mergePageAdapter?.setItems(emptyList())
        binding.tvQuickToolDocName.text = ""
        binding.tvQuickToolDocMeta.text = ""
        binding.tvMultiFileCount.text = "SELECTED FILES (0)"
        binding.btnQuickToolExecute.isEnabled = true
    }

    fun init() {
        setupToolbar()
        setupPicker()
        setupCompressControls()
        setupSplitControls()
        setupRotateControls()
        setupMergeControls()
        setupSignControls()
        setupExecuteButton()
    }

    fun setMode(mode: QuickMode) {
        activeMode = mode
        resetWorkspace()

        binding.toolbarPdfQuickTool.title = mode.title
        binding.toolbarPdfQuickTool.subtitle = mode.subtitle
        binding.btnQuickToolExecute.text = mode.buttonText

        // Hide all parameter panels first
        binding.containerMultiFileList.visibility = View.GONE
        binding.panelParamCompress.visibility = View.GONE
        binding.panelParamLock.visibility = View.GONE
        binding.panelParamRotate.visibility = View.GONE
        binding.panelParamSplit.visibility = View.GONE
        binding.panelParamSign.visibility = View.GONE
        binding.panelParamMetadata.visibility = View.GONE
        binding.panelParamSourceInput.visibility = View.GONE
        binding.panelParamDocPreview.visibility = View.GONE
        binding.cardQuickToolPicker.visibility = View.VISIBLE

        when (mode) {
            QuickMode.MERGE -> {
                binding.tvQuickToolPickPrompt.text = "Select PDFs to Merge"
                binding.tvQuickToolPickSubtitle.text = "Choose 2 or more documents to combine"
                binding.containerMultiFileList.visibility = View.VISIBLE
                binding.chipGroupMergeMode.visibility = View.VISIBLE
            }
            QuickMode.IMAGE_TO_PDF -> {
                binding.tvQuickToolPickPrompt.text = "Select Images"
                binding.tvQuickToolPickSubtitle.text = "Choose images to compile into a PDF"
                binding.containerMultiFileList.visibility = View.VISIBLE
                binding.chipGroupMergeMode.visibility = View.GONE
                binding.layoutMergePageInterleave.visibility = View.GONE
                binding.rvMergeFiles.visibility = View.VISIBLE
                binding.layoutMergeArrangeBar.visibility = View.VISIBLE
                binding.tvMergeDragTip.visibility = View.VISIBLE
                binding.btnAddMoreFiles.visibility = View.VISIBLE
            }
            QuickMode.SPLIT -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF to Split"
                binding.tvQuickToolPickSubtitle.text = "Choose document to split, burst, or extract"
                binding.panelParamSplit.visibility = View.VISIBLE
            }
            QuickMode.COMPRESS -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF to Compress"
                binding.panelParamCompress.visibility = View.VISIBLE
                binding.chipGroupCompressEngine.check(R.id.chipCompressImages)
            }
            QuickMode.LOCK -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF to Encrypt"
                binding.panelParamLock.visibility = View.VISIBLE
            }
            QuickMode.ROTATE -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF to Rotate"
                binding.panelParamRotate.visibility = View.VISIBLE
                binding.tvRotateAngleLabel.visibility = View.VISIBLE
                binding.chipGroupRotateAngle.visibility = View.VISIBLE
                binding.tilRotatePages.visibility = View.VISIBLE
                binding.layoutReorderControls.visibility = View.GONE
                binding.layoutRotateFastButtons.visibility = View.VISIBLE
                binding.layoutDeleteFastButtons.visibility = View.GONE
                binding.tvRotateHint.visibility = View.GONE
                binding.tvRotateGridTitle.text = "PAGES TO ROTATE (SELECT SPECIFIC OR ALL)"
                rotateThumbnailAdapter?.isDeleteMode = false
                rotateThumbnailAdapter?.isReorderMode = false
            }
            QuickMode.DELETE -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF to Prune"
                binding.panelParamRotate.visibility = View.VISIBLE
                binding.tvRotateAngleLabel.visibility = View.GONE
                binding.chipGroupRotateAngle.visibility = View.GONE
                binding.tilRotatePages.visibility = View.GONE
                binding.layoutReorderControls.visibility = View.GONE
                binding.layoutRotateFastButtons.visibility = View.GONE
                binding.layoutDeleteFastButtons.visibility = View.VISIBLE
                binding.tvRotateHint.visibility = View.GONE
                binding.tvRotateGridTitle.text = "TAP PAGES TO MARK FOR DELETION (RED CROSS)"
                rotateThumbnailAdapter?.isDeleteMode = true
                rotateThumbnailAdapter?.isReorderMode = false
            }
            QuickMode.REORDER -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF to Reorder"
                binding.panelParamRotate.visibility = View.VISIBLE
                binding.tvRotateAngleLabel.visibility = View.GONE
                binding.chipGroupRotateAngle.visibility = View.GONE
                binding.tilRotatePages.visibility = View.GONE
                binding.layoutReorderControls.visibility = View.VISIBLE
                binding.layoutRotateFastButtons.visibility = View.GONE
                binding.layoutDeleteFastButtons.visibility = View.GONE
                binding.tvRotateHint.visibility = View.GONE
                binding.tvRotateGridTitle.text = "PAGES SEQUENCE (DRAG TO ARRANGE)"
                rotateThumbnailAdapter?.isDeleteMode = false
                rotateThumbnailAdapter?.isReorderMode = true
                binding.chipGroupReorderMode.check(R.id.chipReorderDrag)
                binding.layoutReorderDragTip.visibility = View.VISIBLE
                binding.containerManualSequence.visibility = View.GONE
            }
            QuickMode.SIGN -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF to Sign"
                binding.panelParamSign.visibility = View.VISIBLE
                binding.viewSignaturePad.isDrawingEnabled = selectedUris.isNotEmpty()
                binding.btnQuickToolExecute.setIconResource(R.drawable.ic_sd_card)
                if (selectedUris.isNotEmpty()) {
                    refreshSignPagePreview()
                }
                updateSignPlacementIndicator(signPosXPercent, signPosYPercent)
            }
            QuickMode.METADATA -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF for Metadata"
                binding.panelParamMetadata.visibility = View.VISIBLE
            }
            QuickMode.HTML_TO_PDF -> {
                binding.cardQuickToolPicker.visibility = View.GONE
                binding.panelParamSourceInput.visibility = View.VISIBLE
                binding.tilSourceInput.hint = "HTML Code (e.g. <h1>Title</h1><p>...</p>)"
                binding.etSourceInput.hint = "Type or paste raw HTML markup code here..."
            }
            QuickMode.DOC_TO_PDF -> {
                binding.tvQuickToolPickPrompt.text = "Select Office Document"
                binding.tvQuickToolPickSubtitle.text = "DOCX, XLSX, PPTX, or TXT file"
                binding.panelParamDocPreview.visibility = if (selectedUris.isNotEmpty()) View.VISIBLE else View.GONE
            }
            else -> {
                binding.tvQuickToolPickPrompt.text = "Select PDF Document"
            }
        }
    }

    private fun setupToolbar() {
        binding.toolbarPdfQuickTool.setNavigationOnClickListener {
            onNavigateBack()
        }
        binding.btnPdfQuickToolReset.setOnClickListener {
            resetWorkspace()
        }
    }

    private fun setupPicker() {
        binding.cardQuickToolPicker.setOnClickListener {
            requestPickForActiveMode()
        }
        binding.btnQuickToolChangeDoc.setOnClickListener {
            requestPickForActiveMode()
        }
        binding.btnAddMoreFiles.setOnClickListener {
            requestPickForActiveMode()
        }
    }

    private fun setupSplitControls() {
        splitThumbnailAdapter = PdfPageThumbnailAdapter(
            context = activity,
            scope = scope,
            thumbnailLoader = thumbnailLoader,
            onPageSelectionChanged = { selectedPages ->
                binding.tvSplitSelectionCount.text = "${selectedPages.size} of $primaryDocPages selected"
            }
        ).apply {
            onPagePreviewRequested = { pageNum ->
                selectedUris.firstOrNull()?.let { uri ->
                    showFullScreenPagePreview(uri, pageNum - 1)
                }
            }
        }
        binding.rvSplitPagesThumbnails.layoutManager = GridLayoutManager(activity, 3)
        binding.rvSplitPagesThumbnails.adapter = splitThumbnailAdapter

        binding.chipGroupSplitMode.setOnCheckedStateChangeListener { _, checkedIds ->
            val isCustomRanges = checkedIds.contains(R.id.chipSplitFixedRanges)
            val isSelected = checkedIds.contains(R.id.chipSplitSelected)

            binding.tilSplitRanges.visibility = if (isCustomRanges) View.VISIBLE else View.GONE
            binding.layoutSplitFastButtons.visibility = if (isSelected) View.VISIBLE else View.GONE

            if (checkedIds.contains(R.id.chipSplitAllPages)) {
                binding.tvSplitSelectionCount.text = "All pages will be split to separate PDFs"
                splitThumbnailAdapter?.selectAll()
            } else if (isSelected) {
                binding.tvSplitSelectionCount.text = "${splitThumbnailAdapter?.getSelectedPages()?.size ?: 0} of $primaryDocPages selected"
            } else {
                binding.tvSplitSelectionCount.text = "Split by ranges entered above"
            }
        }

        binding.btnSplitSelectAll.setOnClickListener {
            splitThumbnailAdapter?.selectAll()
        }
        binding.btnSplitOdd.setOnClickListener {
            splitThumbnailAdapter?.selectOdd()
        }
        binding.btnSplitEven.setOnClickListener {
            splitThumbnailAdapter?.selectEven()
        }
        binding.btnSplitInvert.setOnClickListener {
            splitThumbnailAdapter?.invertSelection()
        }
        binding.btnSplitDeselectAll.setOnClickListener {
            splitThumbnailAdapter?.deselectAll()
        }
    }

    private fun setupRotateControls() {
        rotateThumbnailAdapter = PdfPageThumbnailAdapter(
            context = activity,
            scope = scope,
            thumbnailLoader = thumbnailLoader,
            onPageSelectionChanged = { _ -> }
        ).apply {
            onPageOrderChanged = { order ->
                if (activeMode == QuickMode.REORDER) {
                    binding.etCustomPageOrder.setText(order.joinToString(" > "))
                }
            }
            onStartDragListener = { holder ->
                if (activeMode == QuickMode.REORDER) {
                    rotateItemTouchHelper?.startDrag(holder)
                }
            }
            onPagePreviewRequested = { pageNum ->
                selectedUris.firstOrNull()?.let { uri ->
                    showFullScreenPagePreview(uri, pageNum - 1)
                }
            }
        }
        binding.rvRotatePagesThumbnails.layoutManager = GridLayoutManager(activity, 3)
        binding.rvRotatePagesThumbnails.adapter = rotateThumbnailAdapter

        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                if (activeMode != QuickMode.REORDER) return false
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                rotateThumbnailAdapter?.moveItem(from, to)
                return true
            }
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
            override fun isLongPressDragEnabled(): Boolean = false

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    binding.rvRotatePagesThumbnails.parent?.requestDisallowInterceptTouchEvent(true)
                    viewHolder.itemView.animate()
                        .scaleX(1.05f)
                        .scaleY(1.05f)
                        .alpha(0.88f)
                        .setDuration(120)
                        .start()
                    viewHolder.itemView.elevation = 20f
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .alpha(1.0f)
                    .setDuration(120)
                    .start()
                viewHolder.itemView.elevation = 0f
            }
        }
        rotateItemTouchHelper = ItemTouchHelper(callback).also {
            it.attachToRecyclerView(binding.rvRotatePagesThumbnails)
        }

        binding.chipGroupReorderMode.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.contains(R.id.chipReorderManual)) {
                binding.layoutReorderDragTip.visibility = View.GONE
                binding.containerManualSequence.visibility = View.VISIBLE
                val current = rotateThumbnailAdapter?.getPageOrder() ?: emptyList()
                if (current.isNotEmpty() && binding.etCustomPageOrder.text.isNullOrBlank()) {
                    binding.etCustomPageOrder.setText(current.joinToString(" > "))
                }
            } else {
                binding.layoutReorderDragTip.visibility = View.VISIBLE
                binding.containerManualSequence.visibility = View.GONE
            }
        }

        binding.btnApplyPageOrder.setOnClickListener {
            val input = binding.etCustomPageOrder.text?.toString().orEmpty()
            val total = primaryDocPages
            val order = parsePageSequence(input, total)
            if (order.isNotEmpty()) {
                rotateThumbnailAdapter?.setPageOrder(order)
            } else {
                Toast.makeText(activity, "Use valid, unique page numbers or ranges (max 10,000 entries)", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnReversePageOrder.setOnClickListener {
            val current = rotateThumbnailAdapter?.getPageOrder() ?: emptyList()
            if (current.isNotEmpty()) {
                rotateThumbnailAdapter?.setPageOrder(current.reversed())
            }
        }

        binding.btnResetPageOrder.setOnClickListener {
            rotateThumbnailAdapter?.resetOrder()
        }

        binding.chipPresetReset.setOnClickListener {
            rotateThumbnailAdapter?.resetOrder()
        }

        binding.chipPresetReverse.setOnClickListener {
            val current = rotateThumbnailAdapter?.getPageOrder() ?: emptyList()
            if (current.isNotEmpty()) {
                rotateThumbnailAdapter?.setPageOrder(current.reversed())
            }
        }

        binding.chipPresetOdd.setOnClickListener {
            val total = primaryDocPages
            if (total > 0) {
                val oddOrder = (1..total step 2).toList()
                rotateThumbnailAdapter?.setPageOrder(oddOrder)
            }
        }

        binding.chipPresetEven.setOnClickListener {
            val total = primaryDocPages
            if (total > 0) {
                val evenOrder = (2..total step 2).toList()
                rotateThumbnailAdapter?.setPageOrder(evenOrder)
            }
        }

        // Delete mode quick selection buttons
        binding.btnDeleteOdd.setOnClickListener {
            rotateThumbnailAdapter?.markOddForDeletion()
        }
        binding.btnDeleteEven.setOnClickListener {
            rotateThumbnailAdapter?.markEvenForDeletion()
        }
        binding.btnDeleteAll.setOnClickListener {
            rotateThumbnailAdapter?.markAllForDeletion()
        }
        binding.btnDeleteClear.setOnClickListener {
            rotateThumbnailAdapter?.clearDeletionMarks()
        }

        // Rotate mode quick selection buttons
        binding.btnRotateSelectAll.setOnClickListener {
            rotateThumbnailAdapter?.selectAll()
        }
        binding.btnRotateOdd.setOnClickListener {
            rotateThumbnailAdapter?.selectOdd()
        }
        binding.btnRotateEven.setOnClickListener {
            rotateThumbnailAdapter?.selectEven()
        }
        binding.btnRotateClear.setOnClickListener {
            rotateThumbnailAdapter?.deselectAll()
        }
    }

    private fun setupMergeControls() {
        mergeFileListAdapter = PdfMergeFileListAdapter(
            context = activity,
            scope = scope,
            thumbnailLoader = thumbnailLoader
        ).apply {
            onOrderChanged = { newOrder ->
                val changed = selectedUris != newOrder
                selectedUris.clear()
                selectedUris.addAll(newOrder)
                if (changed) {
                    if (pendingRestoredDraft != null) rejectRestoredDraft()
                    invalidateMergePagePlan()
                    if (activeMode == QuickMode.MERGE) refreshMergePageItems()
                }
                binding.tvMultiFileCount.text = "SELECTED FILES (${selectedUris.size})"
                if (selectedUris.isEmpty()) {
                    binding.containerQuickToolEmptyState.visibility = View.VISIBLE
                    binding.btnPdfQuickToolReset.visibility = View.GONE
                }
            }
            onItemRemoved = { _ ->
                if (selectedUris.isEmpty()) {
                    binding.containerQuickToolEmptyState.visibility = View.VISIBLE
                    binding.btnPdfQuickToolReset.visibility = View.GONE
                }
            }
            onStartDrag = { holder ->
                mergeFilesItemTouchHelper?.startDrag(holder)
            }
        }
        binding.rvMergeFiles.layoutManager = LinearLayoutManager(activity)
        binding.rvMergeFiles.adapter = mergeFileListAdapter

        val filesCallback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                mergeFileListAdapter?.moveItem(from, to)
                return true
            }
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
            override fun isLongPressDragEnabled(): Boolean = true

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    binding.rvMergeFiles.parent?.requestDisallowInterceptTouchEvent(true)
                    viewHolder.itemView.animate()
                        .scaleX(1.02f)
                        .scaleY(1.02f)
                        .alpha(0.92f)
                        .setDuration(120)
                        .start()
                    viewHolder.itemView.elevation = 16f
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .alpha(1.0f)
                    .setDuration(120)
                    .start()
                viewHolder.itemView.elevation = 0f
            }
        }
        mergeFilesItemTouchHelper = ItemTouchHelper(filesCallback).also {
            it.attachToRecyclerView(binding.rvMergeFiles)
        }

        binding.chipMergeReverse.setOnClickListener {
            mergeFileListAdapter?.reverseOrder()
        }
        binding.chipMergeSortName.setOnClickListener {
            mergeFileListAdapter?.sortByName()
        }
        binding.chipMergeClear.setOnClickListener {
            invalidateMergePagePlan()
            mergeInspectedSources = emptyList()
            pendingRestoredDraft = null
            restoreReviewRequired = false
            selectedUris.clear()
            isSourceReady = false
            binding.btnQuickToolExecute.isEnabled = false
            mergeFileListAdapter?.clearAll()
            mergePageAdapter?.setItems(emptyList())
            binding.containerQuickToolEmptyState.visibility = View.VISIBLE
            binding.btnPdfQuickToolReset.visibility = View.GONE
        }

        mergePageAdapter = PdfMergePageAdapter(
            context = activity,
            scope = scope,
            thumbnailLoader = thumbnailLoader
        ).apply {
            onPageOrderChanged = { items ->
                val orderStr = items.map { it.overallPageNumber }.joinToString(", ")
                binding.etCustomMergeOrder.setText(orderStr)
            }
            onPagePreviewRequested = { uri, pageIndex ->
                showFullScreenPagePreview(uri, pageIndex)
            }
        }
        binding.rvMergePageItems.layoutManager = GridLayoutManager(activity, 3)
        binding.rvMergePageItems.adapter = mergePageAdapter

        val mergeCallback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                mergePageAdapter?.moveItem(from, to)
                return true
            }
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
        }
        mergeItemTouchHelper = ItemTouchHelper(mergeCallback).also {
            it.attachToRecyclerView(binding.rvMergePageItems)
        }

        binding.chipGroupMergeMode.setOnCheckedStateChangeListener { _, checkedIds ->
            val isPages = checkedIds.contains(R.id.chipMergeModePages)
            binding.rvMergeFiles.visibility = if (isPages) View.GONE else View.VISIBLE
            binding.layoutMergeArrangeBar.visibility = if (isPages) View.GONE else View.VISIBLE
            binding.tvMergeDragTip.visibility = if (isPages) View.GONE else View.VISIBLE
            binding.btnAddMoreFiles.visibility = if (isPages) View.GONE else View.VISIBLE
            binding.layoutMergePageInterleave.visibility = if (isPages) View.VISIBLE else View.GONE
            if (activeMode == QuickMode.MERGE) {
                refreshMergePageItems()
            }
        }

        binding.btnApplyMergeOrder.setOnClickListener {
            applyCustomMergeOrderText()
        }

        binding.btnResetMergeOrder.setOnClickListener {
            refreshMergePageItems()
        }
    }

    private fun invalidateMergePagePlan() {
        mergePageRequest++
        mergePageLoadJob?.cancel()
        mergePageLoadJob = null
        mergePageReadySources = null
        mergePageAdapter?.setItems(emptyList())
    }

    /** Source slots, not URI uniqueness: the same document may intentionally occur twice. */
    private fun mergeSourceHashes(items: List<MergePageItem>): List<String>? {
        val bySlot = items.sortedBy { it.overallPageNumber }.distinctBy { it.sourceItem.id }
        if (bySlot.size != selectedUris.size || bySlot.map { it.sourceItem.uri } != selectedUris) return null
        return bySlot.map { it.sourceItem.sourceSha256 ?: return null }
    }

    private fun rejectRestoredDraft() {
        restoreReviewRequired = true
        isSourceReady = false
        binding.btnQuickToolExecute.isEnabled = false
        binding.tvQuickToolDocMeta.setText(R.string.pdf_restore_review_required)
        Toast.makeText(activity, R.string.pdf_restore_review_required, Toast.LENGTH_LONG).show()
    }

    private fun refreshMergePageItems(draft: PdfPageDraft? = pendingRestoredDraft) {
        invalidateMergePagePlan()
        if (activeMode != QuickMode.MERGE) return
        binding.btnQuickToolExecute.isEnabled = false
        isSourceReady = false
        if (selectedUris.isEmpty()) {
            mergeInspectedSources = emptyList()
            return
        }
        val pageMode = binding.chipMergeModePages.isChecked
        val generation = selectionGeneration
        val request = mergePageRequest
        val sourceUris = selectedUris.toList()
        fun isCurrent() = request == mergePageRequest && generation == selectionGeneration &&
            activeMode == QuickMode.MERGE && pageMode == binding.chipMergeModePages.isChecked &&
            sourceUris == selectedUris.toList()
        val previous = mergeInspectedSources
        mergePageLoadJob = launchTransient {
            try {
                // Reorder already admitted slots without rereading provider contents.
                val remaining = previous.toMutableList()
                val inspected = sourceUris.mapIndexed { index, uri ->
                    val old = remaining.indexOfFirst { it.uri == uri }
                    val item = if (old >= 0) remaining.removeAt(old)
                        else PdfMergePagePlanner.inspect(activity, listOf(uri), ::queryDocumentName).single()
                    item.copy(id = "doc_$index")
                }
                val pageItems = if (pageMode) PdfMergePagePlanner.pages(inspected) else emptyList()
                withContext(Dispatchers.Main) {
                    if (isCurrent()) {
                        val restoredItems = if (draft != null) {
                            val hashes = inspected.mapNotNull { it.sourceSha256 }
                            val modeMatches = draft.option == if (pageMode) "PAGES" else "FILES"
                            val countMatches = if (pageMode) draft.matches(pageItems.size, true)
                                else draft.count == inspected.size && draft.pages.isEmpty()
                            if (!modeMatches || !draft.hasValidOptions("MERGE") || !countMatches ||
                                hashes.size != inspected.size || !draft.matchesSources(hashes)) {
                                rejectRestoredDraft()
                                return@withContext
                            }
                            if (pageMode) PdfPageSequenceParser.reorderPrefix(pageItems, draft.pages) { it.overallPageNumber }
                            else emptyList()
                        } else pageItems
                        if (restoredItems.size != pageItems.size) {
                            rejectRestoredDraft()
                            return@withContext
                        }
                        mergeInspectedSources = inspected
                        mergePageAdapter?.setItems(restoredItems)
                        mergePageReadySources = if (pageMode) sourceUris else null
                        pendingRestoredDraft = null
                        isSourceReady = !restoreReviewRequired
                        binding.btnQuickToolExecute.isEnabled = !isExecuting && isSourceReady
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                withContext(Dispatchers.Main) {
                    if (isCurrent()) {
                        Toast.makeText(activity, "Cannot prepare complete page list: ${failure.message ?: "unreadable source"}",
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun applyCustomMergeOrderText() {
        if (mergePageReadySources != selectedUris.toList()) {
            Toast.makeText(activity, "Wait for the complete page list", Toast.LENGTH_SHORT).show()
            return
        }
        val input = binding.etCustomMergeOrder.text?.toString().orEmpty()
        val currentItems = mergePageAdapter?.getItems() ?: emptyList()
        val requestedOrder = parsePageSequence(input, currentItems.size)
        if (requestedOrder.isEmpty() || currentItems.isEmpty()) {
            Toast.makeText(activity, "Use valid, unique page numbers or ranges (max 10,000 entries)", Toast.LENGTH_SHORT).show()
            return
        }

        val reordered = PdfPageSequenceParser.reorderPrefix(currentItems, requestedOrder) { it.overallPageNumber }
        if (reordered.isEmpty()) {
            Toast.makeText(activity, "Invalid page order; previous order retained", Toast.LENGTH_SHORT).show()
            return
        }
        mergePageAdapter?.setItems(reordered)
    }

    private fun requestPickForActiveMode() {
        when (activeMode) {
            QuickMode.IMAGE_TO_PDF -> onPickFileRequest(arrayOf("image/*"), true)
            QuickMode.DOC_TO_PDF -> onPickFileRequest(DOC_MIME_TYPES, false)
            QuickMode.MERGE -> onPickFileRequest(arrayOf("application/pdf"), true)
            else -> onPickFileRequest(arrayOf("application/pdf"), false)
        }
    }

    fun handleFilesSelected(uris: List<Uri>) = handleFilesSelectedInternal(uris, null)

    private fun handleFilesSelectedInternal(uris: List<Uri>, draft: PdfPageDraft?) {
        if (uris.isEmpty()) return
        pendingRestoredDraft = draft
        mergeInspectedSources = emptyList()
        primarySourceHash = null
        restoreReviewRequired = false
        formEditor.dismiss()
        pagePreviews.invalidate()
        signatureDialogs.invalidate()
        selectionGeneration++
        pendingSaveGeneration = null
        val generation = selectionGeneration
        activeJob?.cancel()
        activeJob = null
        cancelTransientJobs()
        isExecuting = false
        isSourceReady = false
        binding.btnQuickToolExecute.isEnabled = false
        binding.btnQuickToolExecute.text = activeMode.buttonText
        binding.btnSignCanvasSave.isEnabled = true
        binding.pdfSignCanvasView.reset()
        binding.layoutPdfSignCanvasOverlay.visibility = View.GONE
        binding.ivSignPagePreview.setImageDrawable(null)
        binding.pbSignPreviewLoading.visibility = View.GONE
        primaryDocPages = 1
        isSaved = false
        splitThumbnailAdapter?.clear()
        rotateThumbnailAdapter?.clear()
        thumbnailLoader.clearCache()

        if (activeMode == QuickMode.MERGE || activeMode == QuickMode.IMAGE_TO_PDF) {
            if (draft != null && activeMode == QuickMode.MERGE) {
                // Restore the page-mode chip before admitting sources; its listener cannot
                // start a plan while the fresh workspace has no sources.
                binding.chipGroupMergeMode.check(if (draft.option == "FILES") R.id.chipMergeModeFiles else R.id.chipMergeModePages)
            }
            selectedUris.addAll(uris)
            isSourceReady = selectedUris.isNotEmpty()
            binding.btnQuickToolExecute.isEnabled = isSourceReady
            updateMultiFileList()
            binding.containerQuickToolEmptyState.visibility = View.GONE
            binding.btnPdfQuickToolReset.visibility = View.VISIBLE
        } else {
            selectedUris.clear()
            selectedUris.add(uris.first())
            val uri = uris.first()
            primaryDocName = queryDocumentName(uri)

            binding.containerQuickToolEmptyState.visibility = View.GONE
            binding.containerQuickToolDocInfo.visibility = View.VISIBLE
            binding.btnPdfQuickToolReset.visibility = View.VISIBLE
            binding.tvQuickToolDocName.text = primaryDocName

            if (activeMode == QuickMode.DOC_TO_PDF) {
                isSourceReady = false
                binding.btnQuickToolExecute.isEnabled = false
                binding.tvQuickToolDocMeta.text = "Reading document..."
                binding.panelParamDocPreview.visibility = View.VISIBLE
                binding.cardDocVisualPreview.visibility = View.VISIBLE
                binding.pbDocVisualLoading.visibility = View.VISIBLE
                clearOfficePreview()
                inspectAndPreviewOfficeDoc(uri, generation)
            } else {
                binding.tvQuickToolDocMeta.text = "Reading document..."
                launchTransient {
                    try {
                        val (pageCount, sourceHash) = loadMergePdf(activity, uri).use { source ->
                            val count = source.document.numberOfPages
                            require(count in 1..10_000) { "Unsupported PDF page count" }
                            count to source.sha256
                        }
                        val metadata = if (activeMode == QuickMode.METADATA) {
                            PdfExecutionSource.open(activity, uri, sourceHash).use { source ->
                                metadataManager.readMetadata(activity, source.uri).getOrThrow()
                            }
                        } else null
                        withContext(Dispatchers.Main) {
                            if (generation != selectionGeneration || selectedUris.firstOrNull() != uri) return@withContext
                            metadata?.let {
                                binding.etMetaTitle.setText(it.title ?: "")
                                binding.etMetaAuthor.setText(it.author ?: "")
                                binding.etMetaKeywords.setText(it.keywords ?: "")
                            }
                            primaryDocPages = pageCount
                            primarySourceHash = sourceHash
                            isSourceReady = pageCount > 0
                            binding.btnQuickToolExecute.isEnabled = isSourceReady
                            binding.tvQuickToolDocMeta.text = "$pageCount pages total"
                            when (activeMode) {
                                QuickMode.SPLIT -> splitThumbnailAdapter?.setDocument(uri, pageCount, (1..pageCount).toSet())
                                QuickMode.REORDER, QuickMode.ROTATE, QuickMode.DELETE ->
                                    rotateThumbnailAdapter?.setDocument(uri, pageCount, emptySet())
                                else -> Unit
                            }
                            if (draft != null) {
                                if (!draft.matches(pageCount, activeMode == QuickMode.REORDER) ||
                                    !draft.hasValidOptions(activeMode.name) || !draft.matchesSources(listOf(sourceHash))) {
                                    rejectRestoredDraft()
                                    return@withContext
                                }
                                when (activeMode) {
                                    QuickMode.SPLIT -> {
                                        when (draft.option) {
                                            "ALL" -> binding.chipGroupSplitMode.check(R.id.chipSplitAllPages)
                                            "SELECTED" -> binding.chipGroupSplitMode.check(R.id.chipSplitSelected)
                                            "RANGES" -> {
                                                binding.chipGroupSplitMode.check(R.id.chipSplitFixedRanges)
                                                binding.etSplitRanges.setText(draft.rangeText)
                                            }
                                        }
                                        splitThumbnailAdapter?.selectPages(draft.pages.toSet())
                                    }
                                    QuickMode.REORDER -> {
                                        when (draft.option) {
                                            "DRAG" -> binding.chipGroupReorderMode.check(R.id.chipReorderDrag)
                                            "MANUAL" -> binding.chipGroupReorderMode.check(R.id.chipReorderManual)
                                        }
                                        rotateThumbnailAdapter?.setPageOrder(draft.pages)
                                    }
                                    QuickMode.DELETE -> rotateThumbnailAdapter?.restoreDeletionMarks(draft.pages.toSet())
                                    QuickMode.ROTATE -> {
                                        when (draft.option) {
                                            "90" -> binding.chipGroupRotateAngle.check(R.id.chipRotate90)
                                            "180" -> binding.chipGroupRotateAngle.check(R.id.chipRotate180)
                                            "270" -> binding.chipGroupRotateAngle.check(R.id.chipRotate270)
                                        }
                                        rotateThumbnailAdapter?.selectPages(draft.pages.toSet())
                                    }
                                    else -> Unit
                                }
                            }
                            pendingRestoredDraft = null
                            if (activeMode == QuickMode.SIGN) {
                                binding.viewSignaturePad.isDrawingEnabled = true
                                refreshSignPagePreview()
                                updateSignPlacementIndicator(signPosXPercent, signPosYPercent)
                            }
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        withContext(Dispatchers.Main) {
                            if (generation == selectionGeneration && selectedUris.firstOrNull() == uri) {
                                isSourceReady = false
                                binding.btnQuickToolExecute.isEnabled = false
                                binding.tvQuickToolDocMeta.text = "Unable to read page count"
                            }
                        }
                    }
                }
            }


        }
    }

    private fun inspectAndPreviewOfficeDoc(uri: Uri, generation: Long) {
        val selectedName = primaryDocName
        launchTransient {
            var preview: OfficePreviewEngine.Preview? = null
            var adopted = false
            try {
                val result = OfficePreviewEngine.inspect(activity, uri, selectedName)
                preview = result
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration || selectedUris.firstOrNull() != uri ||
                        activeMode != QuickMode.DOC_TO_PDF) return@withContext
                    isSourceReady = true
                    binding.btnQuickToolExecute.isEnabled = true
                    binding.tvQuickToolDocMeta.text = "${result.format.label} • content inspected"
                    binding.panelParamDocPreview.visibility = View.VISIBLE
                    binding.tvDocPreviewSummary.text = "${result.summary} — content sample, not PDF layout"
                    binding.tvDocPreviewContent.text = result.text.ifBlank { "No text in this sample; conversion may contain graphical content." }
                    clearOfficePreview()
                    officePreviewBitmap = result.bitmap
                    officePreviewIdentity = result.sourceIdentity
                    adopted = true
                    binding.ivDocVisualPreview.setImageBitmap(result.bitmap)
                    binding.cardDocVisualPreview.visibility = if (result.bitmap != null) View.VISIBLE else View.GONE
                    binding.pbDocVisualLoading.visibility = View.GONE
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is LinkageError) throw failure
                Log.w(TAG, "Office source inspection failed", failure)
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration || selectedUris.firstOrNull() != uri ||
                        activeMode != QuickMode.DOC_TO_PDF) return@withContext
                    isSourceReady = false
                    binding.btnQuickToolExecute.isEnabled = false
                    binding.tvQuickToolDocMeta.text = "Document inspection failed"
                    binding.tvDocPreviewSummary.text = "Cannot convert this selection"
                    binding.tvDocPreviewContent.text = failure.message ?: "Unreadable or unsupported document."
                    clearOfficePreview()
                    binding.cardDocVisualPreview.visibility = View.GONE
                    binding.pbDocVisualLoading.visibility = View.GONE
                }
            } finally {
                if (!adopted) preview?.bitmap?.recycle()
            }
        }
    }

    private fun updateMultiFileList() {
        binding.tvMultiFileCount.text = "SELECTED FILES (${selectedUris.size})"
        mergeFileListAdapter?.setUris(selectedUris)
        if (activeMode == QuickMode.MERGE) refreshMergePageItems()
    }

    private fun setupCompressControls() {
        binding.chipGroupCompressEngine.setOnCheckedStateChangeListener { _, checked ->
            binding.tvCompressionScope.text = if (R.id.chipCompressFullRender in checked) {
                "Image-only output: text, vectors, forms, links, attachments and other interactive content are lost. Confirmation required."
            } else {
                "Optimizes eligible images; retains page drawing commands and document structure. Size reduction is not guaranteed."
            }
        }
        binding.sliderCompressQuality.addOnChangeListener { _, value, _ ->
            val label = when {
                value <= 35f -> "Maximum Compression (${value.toInt()}%)"
                value <= 65f -> "Balanced (${value.toInt()}%)"
                else -> "High Quality (${value.toInt()}%)"
            }
            binding.tvCompressQualityVal.text = label
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSignControls() {
        binding.viewSignaturePad.isDrawingEnabled = selectedUris.isNotEmpty()
        binding.viewSignaturePad.onDisabledTouchListener = {
            Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
        }

        binding.btnSignSaveToLibrary.setOnClickListener {
            if (selectedUris.isEmpty()) {
                Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (binding.viewSignaturePad.isEmpty()) {
                Toast.makeText(activity, "Please draw a signature first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val bmp = binding.viewSignaturePad.getSignatureBitmap(
                targetColor = selectedSignColor,
                opacity = (binding.sliderSignOpacity.value / 100f).coerceIn(0.1f, 1.0f)
            )
            if (bmp != null) {
                showSaveSignatureNameDialog(bmp)
            } else {
                Toast.makeText(activity, "Signature is empty", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSignClear.setOnClickListener {
            binding.viewSignaturePad.clear()
            updateMiniatureSignaturePreview()
        }

        binding.viewSignaturePad.onStrokeCompleted = {
            updateMiniatureSignaturePreview()
        }

        binding.chipGroupSignColor.setOnCheckedStateChangeListener { _, checkedIds ->
            when {
                checkedIds.contains(R.id.chipSignColorBlue) -> {
                    selectedSignColor = "#1D4ED8".toColorInt()
                    binding.viewSignaturePad.setInkColor(selectedSignColor)
                    updateMiniatureSignaturePreview()
                }
                checkedIds.contains(R.id.chipSignColorRed) -> {
                    selectedSignColor = "#DC2626".toColorInt()
                    binding.viewSignaturePad.setInkColor(selectedSignColor)
                    updateMiniatureSignaturePreview()
                }
                checkedIds.contains(R.id.chipSignColorWhite) -> {
                    selectedSignColor = Color.WHITE
                    binding.viewSignaturePad.setInkColor(selectedSignColor)
                    updateMiniatureSignaturePreview()
                }
                checkedIds.contains(R.id.chipSignColorBlack) -> {
                    selectedSignColor = Color.BLACK
                    binding.viewSignaturePad.setInkColor(selectedSignColor)
                    updateMiniatureSignaturePreview()
                }
            }
        }

        binding.chipSignColorCustom.setOnClickListener {
            val dialog = QrColorPickerDialog(
                context = activity,
                initialColor = selectedSignColor,
                contrastAgainstColor = Color.WHITE,
                isForeground = true
            ) { newColor ->
                selectedSignColor = newColor
                binding.chipSignColorCustom.text = String.format("#%06X", (0xFFFFFF and newColor))
                binding.chipSignColorCustom.chipIconTint = ColorStateList.valueOf(newColor)
                binding.chipSignColorCustom.isChecked = true
                binding.viewSignaturePad.setInkColor(selectedSignColor)
                updateMiniatureSignaturePreview()
            }.show()
            dialog.findViewById<TextView>(R.id.picker_title)?.text = "Select Ink Color"
            dialog.findViewById<TextView>(R.id.picker_subtitle)?.text = "Choose any custom ink color for your signature"
        }

        binding.sliderSignOpacity.addOnChangeListener { _, value, _ ->
            binding.tvSignOpacityVal.text = "${value.toInt()}%"
            updateMiniatureSignaturePreview()
        }

        binding.sliderSignStrokeThickness.addOnChangeListener { _, value, _ ->
            val label = when {
                value <= 2.0f -> "Fine (${value} dp)"
                value <= 5.0f -> "Medium (${value} dp)"
                value <= 8.5f -> "Thick (${value} dp)"
                else -> "Bold (${value} dp)"
            }
            binding.tvSignStrokeThicknessVal.text = label
            binding.viewSignaturePad.setStrokeThicknessDp(value)
            updateMiniatureSignaturePreview()
        }

        binding.sliderSignScale.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                applySignScale(value / 100f, updateSlider = false)
            }
        }

        binding.chipGroupSignPage.setOnCheckedStateChangeListener { _, checkedIds ->
            val isCustom = checkedIds.contains(R.id.chipSignPageCustom)
            binding.tilSignCustomPage.visibility = if (isCustom) View.VISIBLE else View.GONE
            refreshSignPagePreview()
        }

        binding.etSignCustomPage.doAfterTextChanged {
            refreshSignPagePreview()
        }

        // Initialize ScaleGestureDetector for intuitive pinch-to-zoom resizing
        scaleGestureDetector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val newScale = (signScaleFactor * detector.scaleFactor).coerceIn(0.5f, 2.5f)
                applySignScale(newScale, updateSlider = true)
                return true
            }
        })

        binding.cardSignInteractivePlacement.setOnClickListener {
            openPdfSignCanvas()
        }

        var isScaling = false
        var downX = 0f
        var downY = 0f
        var isDrag = false

        binding.frameSignInteractiveContainer.setOnTouchListener { v, event ->
            try {
                scaleGestureDetector?.onTouchEvent(event)
                if (event.pointerCount > 1) {
                    isScaling = true
                    return@setOnTouchListener true
                }
                if (event.action == MotionEvent.ACTION_DOWN) {
                    downX = event.x
                    downY = event.y
                    isDrag = false
                }
                if (event.action == MotionEvent.ACTION_MOVE) {
                    if (kotlin.math.hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) > 10) {
                        isDrag = true
                    }
                }
                if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                    isScaling = false
                    binding.viewSignPlacementIndicator.animate()
                        .scaleX(signScaleFactor)
                        .scaleY(signScaleFactor)
                        .setDuration(120)
                        .start()

                    if (!isDrag && event.action == MotionEvent.ACTION_UP) {
                        openPdfSignCanvas()
                        return@setOnTouchListener true
                    }
                }
                if (!isScaling && (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE)) {
                    val containerW = v.width.toFloat()
                    val containerH = v.height.toFloat()
                    if (containerW > 0 && containerH > 0) {
                        val indicatorW = binding.viewSignPlacementIndicator.width.toFloat()
                        val indicatorH = binding.viewSignPlacementIndicator.height.toFloat()

                        val left = (event.x - indicatorW / 2f).coerceIn(0f, (containerW - indicatorW).coerceAtLeast(0f))
                        val top = (event.y - indicatorH / 2f).coerceIn(0f, (containerH - indicatorH).coerceAtLeast(0f))

                        val xPct = if (containerW > indicatorW) (left / (containerW - indicatorW)) * 100f else 0f
                        val yPct = if (containerH > indicatorH) (1.0f - (top / (containerH - indicatorH))) * 100f else 0f

                        updateSignPlacementIndicator(xPct, yPct)
                    }
                }
            } catch (ignored: Exception) {
            }
            true
        }

        setupSignCanvasOverlay()
    }

    private fun applySignScale(scale: Float, updateSlider: Boolean) {
        signScaleFactor = scale.coerceIn(0.5f, 2.5f)
        binding.viewSignPlacementIndicator.scaleX = signScaleFactor
        binding.viewSignPlacementIndicator.scaleY = signScaleFactor
        binding.tvSignScaleVal.text = "${(signScaleFactor * 100).toInt()}%"
        if (updateSlider) {
            binding.sliderSignScale.value = (signScaleFactor * 100f).coerceIn(50f, 250f)
        }
        updateSignPlacementIndicator(signPosXPercent, signPosYPercent)
    }

    private fun updateSignPlacementIndicator(xPct: Float, yPct: Float) {
        signPosXPercent = xPct.coerceIn(0f, 100f)
        signPosYPercent = yPct.coerceIn(0f, 100f)
        binding.tvSignCoordBadge.text = "X: ${signPosXPercent.toInt()}% | Y: ${signPosYPercent.toInt()}% • ${(signScaleFactor * 100).toInt()}%"
        binding.frameSignInteractiveContainer.post {
            val containerW = binding.frameSignInteractiveContainer.width.toFloat()
            val containerH = binding.frameSignInteractiveContainer.height.toFloat()
            val indicatorW = binding.viewSignPlacementIndicator.width.toFloat()
            val indicatorH = binding.viewSignPlacementIndicator.height.toFloat()

            if (containerW > indicatorW && containerH > indicatorH) {
                val transX = (containerW - indicatorW) * (signPosXPercent / 100f)
                val transY = (containerH - indicatorH) * (1.0f - (signPosYPercent / 100f))
                binding.viewSignPlacementIndicator.translationX = transX
                binding.viewSignPlacementIndicator.translationY = transY
            }
        }
    }

    private fun updateMiniatureSignaturePreview() {
        val opacity = (binding.sliderSignOpacity.value / 100f).coerceIn(0.1f, 1.0f)
        val bmp = binding.viewSignaturePad.getSignatureBitmap(targetColor = selectedSignColor, opacity = opacity)
        if (bmp != null) {
            binding.ivSignMiniaturePreview.setImageBitmap(bmp)
            binding.ivSignMiniaturePreview.visibility = View.VISIBLE
            binding.tvSignIndicatorPlaceholder.visibility = View.GONE
        } else {
            binding.ivSignMiniaturePreview.setImageDrawable(null)
            binding.ivSignMiniaturePreview.visibility = View.GONE
            binding.tvSignIndicatorPlaceholder.visibility = View.VISIBLE
        }
    }

    private fun refreshSignPagePreview() {
        val uri = selectedUris.firstOrNull() ?: return
        if (primaryDocPages <= 0) return
        val targetPageIdx = when {
            binding.chipSignPageFirst.isChecked || binding.chipSignPageAll.isChecked -> 0
            binding.chipSignPageCustom.isChecked -> {
                val p = binding.etSignCustomPage.text?.toString()?.toIntOrNull()
                if (p == null || p !in 1..primaryDocPages) {
                    pagePreviews.clearSignature(binding.ivSignPagePreview,binding.pbSignPreviewLoading)
                    return
                }
                p - 1
            }
            else -> primaryDocPages - 1
        }
        pagePreviews.showSignature(uri,targetPageIdx,binding.ivSignPagePreview,binding.pbSignPreviewLoading)
    }

    private fun openPdfSignCanvas() {
        val uri = selectedUris.firstOrNull()
        if (uri == null) {
            Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
            return
        }

        binding.layoutPdfSignCanvasOverlay.visibility = View.VISIBLE

        val currentSigBmp = binding.viewSignaturePad.getSignatureBitmap(
            targetColor = selectedSignColor,
            opacity = (binding.sliderSignOpacity.value / 100f).coerceIn(0.1f, 1.0f)
        ) ?: pdfSigner.getSavedSignatures().firstOrNull()?.bitmapPath?.let {
            pdfSigner.loadSavedSignatureBitmap(it)
        }

        binding.pdfSignCanvasView.setDocument(uri, initialSignature = currentSigBmp)
    }

    private fun setupSignCanvasOverlay() {
        binding.btnSignCanvasClose.setOnClickListener {
            signatureDialogs.invalidate()
            binding.layoutPdfSignCanvasOverlay.visibility = View.GONE
            binding.pdfSignCanvasView.reset()
        }

        binding.btnSignCanvasPen.setOnClickListener {
            showDrawSignatureDialog()
        }

        binding.btnSignCanvasCopy.setOnClickListener {
            val copied = binding.pdfSignCanvasView.copySelectedBox()
            if (!copied) {
                Toast.makeText(activity, "Tap a signature to select and copy", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSignCanvasSavedDropdown.setOnClickListener {
            showReuseSavedSignaturesMenu()
        }

        binding.btnSignCanvasManage.setOnClickListener {
            showManageSignaturesDialog()
        }

        binding.btnSignCanvasSave.setOnClickListener {
            executeCanvasSignExport()
        }

        binding.pdfSignCanvasView.onSaveSignatureClicked = { bitmap ->
            showSaveSignatureNameDialog(bitmap)
        }
    }

    private fun showDrawSignatureDialog() {
        if (selectedUris.isEmpty()) {
            Toast.makeText(activity,"Please select a PDF document first",Toast.LENGTH_SHORT).show()
            return
        }
        signatureDialogs.draw(selectedSignColor,binding.sliderSignStrokeThickness.value,
            { binding.sliderSignStrokeThickness.value=it },
            { binding.pdfSignCanvasView.addSignature(it) })
    }

    private fun addNewOrDuplicateSignature() {
        val selected = binding.pdfSignCanvasView.selectedBox
        if (selected != null) {
            binding.pdfSignCanvasView.addSignature(selected.bitmap, selected.pageIndex)
            return
        }
        val currentSigBmp = binding.viewSignaturePad.getSignatureBitmap(
            targetColor = selectedSignColor,
            opacity = (binding.sliderSignOpacity.value / 100f).coerceIn(0.1f, 1.0f)
        )
        if (currentSigBmp != null) {
            binding.pdfSignCanvasView.addSignature(currentSigBmp)
        } else {
            showDrawSignatureDialog()
        }
    }

    private fun showSaveSignatureNameDialog(bitmap: Bitmap) = signatureDialogs.save(bitmap)

    private fun showReuseSavedSignaturesMenu() = signatureDialogs.reuse {
        binding.pdfSignCanvasView.addSignature(it)
    }

    private fun showManageSignaturesDialog() = signatureDialogs.manage()

    private fun executeCanvasSignExport() {
        val uri = selectedUris.firstOrNull() ?: return
        val hash = primarySourceHash ?: return
        if (!isSourceReady || restoreReviewRequired) return
        val placements = binding.pdfSignCanvasView.getAllPlacements()
        if (placements.isEmpty()) {
            Toast.makeText(activity, "Please place at least one signature on the document", Toast.LENGTH_SHORT).show()
            return
        }

        if (isExecuting) return
        isExecuting = true
        binding.btnSignCanvasSave.isEnabled = false
        val origText = binding.btnQuickToolExecute.text.toString()

        val generation = selectionGeneration
        val base = primaryDocName.removeSuffix(".pdf")
        activeJob = launchTransient(ExecutionGeneration(generation)) {
            try {
                finishPdfOutputOnDisk("${base}_signed.pdf", origText) { output ->
                    val result = PdfExecutionSource.open(activity, uri, hash).use { source ->
                        pdfSigner.signPdfWithItems(inputUri = source.uri, outputStream = output, items = placements)
                    }
                    withContext(Dispatchers.Main) {
                        if (generation != selectionGeneration) return@withContext
                        binding.btnSignCanvasSave.isEnabled = true
                        if (result.success) {
                            binding.layoutPdfSignCanvasOverlay.visibility = View.GONE
                        } else {
                            Toast.makeText(activity, "Export failed: ${result.errorMessage}", Toast.LENGTH_LONG).show()
                        }
                    }
                    result.success
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                        if (generation != selectionGeneration) return@withContext
                    binding.btnSignCanvasSave.isEnabled = true
                    isExecuting = false
                    Toast.makeText(activity, "Export error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setupExecuteButton() {
        binding.btnQuickToolExecute.setOnClickListener {
            executeActiveOperation()
        }

        binding.btnStripAllMetadata.setOnClickListener {
            val uri = selectedUris.firstOrNull() ?: return@setOnClickListener
            val generation = selectionGeneration
            val sourceName = primaryDocName
            val hash = primarySourceHash ?: return@setOnClickListener
            if (!isSourceReady || restoreReviewRequired) return@setOnClickListener
            launchTransient {
                val exportName = "${sourceName.removeSuffix(".pdf")}_sanitized.pdf"
                try {
                    PdfQuickExportStage.generateOwnedResult(activity.cacheDir,
                        generate={ output ->
                            PdfExecutionSource.open(activity, uri, hash).use { source ->
                                metadataManager.removeMetadata(activity, source.uri, output)
                            }
                        },
                        successful={ it.isSuccess }
                    ) { _,complete,file,handoff ->
                        val legacyBytes=if(complete && onSaveFileFromDiskRequest==null)
                            PdfQuickExportStage.legacyBytes(file) else null
                        withContext(Dispatchers.Main) {
                            if(generation!=selectionGeneration || selectedUris.firstOrNull()!=uri ||
                                activeMode!=QuickMode.METADATA) return@withContext
                            if(!complete) {
                                Toast.makeText(activity,"Failed to remove PDF metadata",Toast.LENGTH_SHORT).show()
                                return@withContext
                            }
                            val diskSave=onSaveFileFromDiskRequest
                            if(diskSave!=null) {
                                diskSave(file,exportName)
                                handoff.claim()
                            } else onSaveFileRequest(requireNotNull(legacyBytes),exportName)
                            markExportPending()
                        }
                    }
                } catch(cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch(error: Exception) {
                    withContext(Dispatchers.Main) {
                        if(generation==selectionGeneration && selectedUris.firstOrNull()==uri &&
                            activeMode==QuickMode.METADATA)
                            Toast.makeText(activity,"Metadata export failed: ${error.message}",Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun executeActiveOperation(rasterConfirmed: Boolean = false, xlsxPrintLayout: Boolean? = null) {
        if (restoreReviewRequired || pendingRestoredDraft != null) {
            Toast.makeText(activity, R.string.pdf_restore_review_required, Toast.LENGTH_LONG).show()
            return
        }
        if (activeMode != QuickMode.HTML_TO_PDF && !isSourceReady) {
            Toast.makeText(activity, "Wait for the selected document to finish loading", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeMode == QuickMode.FILL_FORMS) {
            openFillFormEditor()
            return
        }
        if (activeMode != QuickMode.HTML_TO_PDF && selectedUris.isEmpty()) {
            Toast.makeText(activity, "Please select document(s) first", Toast.LENGTH_SHORT).show()
            return
        }

        if (isExecuting) return
        if (activeMode == QuickMode.MERGE && binding.chipMergeModePages.isChecked &&
            (mergePageReadySources != selectedUris.toList() || (mergePageAdapter?.itemCount ?: 0) == 0)) {
            Toast.makeText(activity, "Complete page list required for page-by-page merge", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeMode == QuickMode.DOC_TO_PDF && OfficeSourceFormat.fromName(primaryDocName) == OfficeSourceFormat.XLSX && xlsxPrintLayout == null) {
            val generation = selectionGeneration
            val source = selectedUris.firstOrNull()
            MaterialAlertDialogBuilder(activity)
                .setTitle("Spreadsheet PDF layout")
                .setMessage("Full worksheet preserves wide columns and all stored cells. Saved print layout uses the workbook print area, paper, margins and scaling where supported; cells outside the saved print area are omitted. Excel-specific headers, hidden cells, titles, charts and other features may differ.")
                .setPositiveButton("Full worksheet") { _, _ ->
                    if (generation == selectionGeneration && activeMode == QuickMode.DOC_TO_PDF && selectedUris.firstOrNull() == source)
                        executeActiveOperation(xlsxPrintLayout = false)
                }
                .setNeutralButton("Saved print layout") { _, _ ->
                    if (generation == selectionGeneration && activeMode == QuickMode.DOC_TO_PDF && selectedUris.firstOrNull() == source)
                        executeActiveOperation(xlsxPrintLayout = true)
                }
                .setNegativeButton("Cancel", null).showWithTypography()
            return
        }
        val rasterSelected = activeMode == QuickMode.COMPRESS && binding.chipCompressFullRender.isChecked
        if (rasterSelected && !rasterConfirmed) {
            val generation = selectionGeneration
            val source = selectedUris.firstOrNull()
            MaterialAlertDialogBuilder(activity)
                .setTitle("Create an image-only PDF?")
                .setMessage("Every page will be rendered to a JPEG at the selected quality. Searchable and selectable text, vector graphics, editable forms, links, attachments, signatures and other PDF objects will not be preserved. Fine details can blur. The original file is unchanged. Signed or encrypted sources are refused.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create image-only PDF") { _, _ ->
                    if (generation == selectionGeneration && activeMode == QuickMode.COMPRESS &&
                        selectedUris.firstOrNull() == source && binding.chipCompressFullRender.isChecked) {
                        executeActiveOperation(rasterConfirmed = true)
                    }
                }.showWithTypography()
            return
        }
        if (activeMode == QuickMode.SIGN && binding.pdfSignCanvasView.getAllPlacements().isEmpty() &&
            binding.chipSignPageCustom.isChecked &&
            (binding.etSignCustomPage.text?.toString()?.toIntOrNull() ?: 0) !in 1..primaryDocPages) {
            Toast.makeText(activity, "Enter a valid signature page number", Toast.LENGTH_SHORT).show()
            return
        }
        val quality = if (activeMode == QuickMode.COMPRESS) binding.sliderCompressQuality.value.toInt() else 65
        isExecuting = true
        binding.btnQuickToolExecute.isEnabled = false
        val origText = binding.btnQuickToolExecute.text.toString()
        binding.btnQuickToolExecute.text = "Processing..."
        // Never read split controls from a background thread.
        val splitAllPages = binding.chipSplitAllPages.isChecked
        val splitSelectedMode = binding.chipSplitSelected.isChecked
        val splitSelectedPages = splitThumbnailAdapter?.getSelectedPages()?.toList()?.sorted().orEmpty()
        val splitRangeText = binding.etSplitRanges.text?.toString().orEmpty()
        val sourcePageCount = primaryDocPages
        val operationMode = activeMode
        val operationUris = selectedUris.toList()
        val operationFileName = primaryDocName
        val officeIdentity = officePreviewIdentity
        val expectedSourceHash = primarySourceHash
        val operationBase = primaryDocName.removeSuffix(".pdf")
        val generation = selectionGeneration
        val interleaved = operationMode == QuickMode.MERGE && binding.chipMergeModePages.isChecked
        val mergePlan = if (interleaved) mergePageAdapter?.getItems()?.toList().orEmpty() else emptyList()
        val deletePages = if (operationMode == QuickMode.DELETE) rotateThumbnailAdapter?.getDeletedPages()?.toSet().orEmpty() else emptySet()
        val rotatePages = if (operationMode == QuickMode.ROTATE) rotateThumbnailAdapter?.getSelectedPages()?.toSet().orEmpty() else emptySet()
        val rotateAngle = when (binding.chipGroupRotateAngle.checkedChipId) {
            R.id.chipRotate180 -> RotationAngle.ROTATE_180
            R.id.chipRotate270 -> RotationAngle.ROTATE_270
            else -> RotationAngle.ROTATE_90
        }
        val reorderPages = if (operationMode == QuickMode.REORDER)
            rotateThumbnailAdapter?.getPageOrder()?.toList() ?: (1..primaryDocPages).toList() else emptyList()
        val lockOptions = if (operationMode == QuickMode.LOCK) PdfSecurityOptions(
            password = binding.etLockPassword.text?.toString().orEmpty(),
            allowPrinting = binding.cbLockAllowPrint.isChecked,
            allowCopying = binding.cbLockAllowCopy.isChecked,
            allowModifying = binding.cbLockAllowFillForms.isChecked,
            allowAnnotations = binding.cbLockAllowAnnotate.isChecked
        ) else null
        val htmlInput = if (operationMode == QuickMode.HTML_TO_PDF) binding.etSourceInput.text?.toString()?.trim().orEmpty() else ""
        val signatureItems = if (operationMode == QuickMode.SIGN) binding.pdfSignCanvasView.getAllPlacements().toList() else emptyList()

        val signX = (signPosXPercent / 100f).coerceIn(0f, 1f)
        val signY = (signPosYPercent / 100f).coerceIn(0f, 1f)
        val signScale = signScaleFactor
        val signatureInput = if (operationMode == QuickMode.SIGN && signatureItems.isEmpty()) {
            val opacity = (binding.sliderSignOpacity.value / 100f).coerceIn(0.1f, 1.0f)
            val bitmap = binding.viewSignaturePad.getSignatureBitmap(
                targetColor = selectedSignColor, opacity = opacity
            )
            val lastPage = (primaryDocPages - 1).coerceAtLeast(0)
            val pages = when {
                binding.chipSignPageFirst.isChecked -> listOf(0)
                binding.chipSignPageAll.isChecked -> (0..lastPage).toList()
                binding.chipSignPageCustom.isChecked -> {
                    val requested = requireNotNull(binding.etSignCustomPage.text?.toString()?.toIntOrNull())
                    listOf(requested - 1)
                }
                else -> listOf(lastPage)
            }
            bitmap to pages
        } else null

        val request = try {
            when (operationMode) {
                QuickMode.MERGE -> QuickPdfRequest.Merge(operationUris, if (interleaved) mergePlan else null,
                    mergeInspectedSources.toList())
                QuickMode.SPLIT -> {
                    val uri = operationUris.first()
                    when {
                        splitAllPages -> QuickPdfRequest.SplitAll(uri, sourcePageCount)
                        splitSelectedMode -> {
                            require(splitSelectedPages.isNotEmpty()) { "Select at least one page to split" }
                            QuickPdfRequest.SplitSelected(uri, splitSelectedPages)
                        }
                        else -> {
                            val ranges = PdfSplitRangeParser.parse(splitRangeText, sourcePageCount)
                            require(ranges.isNotEmpty()) { "Enter valid page ranges (e.g. 1-2, 3-5)" }
                            QuickPdfRequest.SplitRanges(uri, ranges)
                        }
                    }
                }
                QuickMode.DELETE -> {
                    require(deletePages.isNotEmpty()) { "Select at least one page to delete" }
                    QuickPdfRequest.Delete(operationUris.first(), deletePages)
                }
                QuickMode.ROTATE -> QuickPdfRequest.Rotate(operationUris.first(), rotatePages, rotateAngle)
                QuickMode.REORDER -> QuickPdfRequest.Reorder(operationUris.first(), reorderPages)
                QuickMode.IMAGE_TO_PDF -> QuickPdfRequest.Images(operationUris)
                QuickMode.COMPRESS -> QuickPdfRequest.Compress(operationUris.first(), quality, rasterSelected && rasterConfirmed)
                QuickMode.LOCK -> {
                    val options = requireNotNull(lockOptions)
                    require(options.password.isNotEmpty()) { "Enter an encryption password" }
                    QuickPdfRequest.Lock(operationUris.first(), options)
                }
                QuickMode.SIGN -> if (signatureItems.isNotEmpty()) {
                    QuickPdfRequest.SignCanvas(operationUris.first(), signatureItems)
                } else {
                    val inputs = requireNotNull(signatureInput)
                    QuickPdfRequest.SignRelative(operationUris.first(),
                        requireNotNull(inputs.first) { "Draw a signature first" },
                        inputs.second, signX, signY, signScale)
                }
                QuickMode.HTML_TO_PDF -> {
                    require(htmlInput.isNotEmpty()) { "Enter HTML code" }
                    QuickPdfRequest.Html(htmlInput)
                }
                QuickMode.DOC_TO_PDF -> QuickPdfRequest.Office(operationUris.first(), operationFileName,
                    requireNotNull(officeIdentity) { "Inspect the Office document again before converting" },
                    xlsxPrintLayout == true)
                QuickMode.PDF_TO_IMAGE -> QuickPdfRequest.PdfImages(operationUris.first(), sourcePageCount)
                else -> error("Unsupported quick export mode")
            }
        } catch (e: Exception) {
            signatureInput?.first?.recycle()
            isExecuting = false
            binding.btnQuickToolExecute.isEnabled = true
            binding.btnQuickToolExecute.text = origText
            Toast.makeText(activity, e.message ?: "Invalid export request", Toast.LENGTH_SHORT).show()
            return
        }
        activeJob = launchTransient(ExecutionGeneration(generation)) {
            try {
                quickExecutor.execute(request, operationBase, expectedSourceHash) { success,file,name,handoff ->
                    finishDiskExecution(success,file,name,origText,handoff)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration) return@withContext
                    isExecuting = false
                    binding.btnQuickToolExecute.isEnabled = true
                    binding.btnQuickToolExecute.text = origText
                    Toast.makeText(activity, "Operation failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.also { job -> job.invokeOnCompletion { signatureInput?.first?.recycle() } }
    }

    /**
     * Analyze the selected PDF and present its actual AcroForm fields for editing.
     * PDFs without editable AcroForm fields are reported explicitly instead of showing
     * an empty form-filling screen.
     */
    private fun openFillFormEditor() {
        val uri = selectedUris.firstOrNull()
        if (uri == null) {
            Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
            return
        }
        if (isExecuting || !isSourceReady || restoreReviewRequired) return
        val hash = primarySourceHash ?: return
        val generation = selectionGeneration
        isExecuting = true
        binding.btnQuickToolExecute.isEnabled = false
        binding.btnQuickToolExecute.text = "Inspecting form..."
        activeJob = launchTransient {
            val analysis = try {
                PdfExecutionSource.open(activity, uri, hash).use { source ->
                    pdfFormFiller.analyzeForm(activity, source.uri)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation == selectionGeneration && selectedUris.firstOrNull() == uri) {
                        isExecuting = false
                        binding.btnQuickToolExecute.text = QuickMode.FILL_FORMS.buttonText
                        rejectRestoredDraft()
                    }
                }
                return@launchTransient
            }
            withContext(Dispatchers.Main) {
                if (generation != selectionGeneration || selectedUris.firstOrNull() != uri) return@withContext
                isExecuting = false
                binding.btnQuickToolExecute.isEnabled = true
                binding.btnQuickToolExecute.text = QuickMode.FILL_FORMS.buttonText
                if (analysis.errorMessage != null) {
                    Toast.makeText(activity, analysis.errorMessage, Toast.LENGTH_LONG).show()
                    return@withContext
                }
                if (!analysis.hasForm || analysis.fields.isEmpty()) {
                    Toast.makeText(
                        activity,
                        "This PDF has no editable AcroForm fields. Scanned or XFA-only forms are not editable here.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@withContext
                }
                if (analysis.fillableFields == 0) {
                    Toast.makeText(activity, "This PDF contains no editable form fields.", Toast.LENGTH_LONG).show()
                    return@withContext
                }
                showAcroFormEditor(uri, generation, hash, analysis.fields)
            }
        }
    }

    private fun showAcroFormEditor(
        uri: Uri, generation: Long, hash: String,
        fields: List<com.veilframe.app.pdf.operations.FormField>
    ) {
        formEditor.show(fields,
            isCurrent = { generation == selectionGeneration && selectedUris.firstOrNull() == uri }
        ) { values, shouldFlatten, closeEditor ->
            if (isExecuting) return@show
            isExecuting = true
            binding.btnQuickToolExecute.isEnabled = false
            binding.btnQuickToolExecute.text = "Applying form values..."
            val outputName = "${primaryDocName.substringBeforeLast('.', primaryDocName)}_filled.pdf"
            activeJob = launchTransient {
                try {
                    PdfQuickExportStage.generateOwnedResult(activity.cacheDir,
                        generate={ output ->
                            PdfExecutionSource.open(activity, uri, hash).use { source ->
                                pdfFormFiller.fillFormToStream(activity, source.uri, output, values, shouldFlatten)
                            }
                        },
                        successful={ result -> result.success }
                    ) { result,complete,file,handoff ->
                        val legacyBytes=if(complete && onSaveFileFromDiskRequest==null)
                            PdfQuickExportStage.legacyBytes(file) else null
                        withContext(Dispatchers.Main) {
                            if(generation!=selectionGeneration || selectedUris.firstOrNull()!=uri ||
                                activeMode!=QuickMode.FILL_FORMS) return@withContext
                            isExecuting=false
                            binding.btnQuickToolExecute.isEnabled=true
                            binding.btnQuickToolExecute.text=QuickMode.FILL_FORMS.buttonText
                            if(!complete) {
                                Toast.makeText(activity,result.errorMessage ?: "Unable to fill this PDF form",Toast.LENGTH_LONG).show()
                                return@withContext
                            }
                            val diskSave=onSaveFileFromDiskRequest
                            if(diskSave!=null) {
                                diskSave(file,outputName)
                                handoff.claim()
                            } else onSaveFileRequest(requireNotNull(legacyBytes),outputName)
                            markExportPending()
                            closeEditor()
                            Toast.makeText(activity,"${result.fieldsUpdated} field(s) filled",Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch(cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch(error: Exception) {
                    withContext(Dispatchers.Main) {
                        if(generation==selectionGeneration && selectedUris.firstOrNull()==uri &&
                            activeMode==QuickMode.FILL_FORMS) {
                            isExecuting=false
                            binding.btnQuickToolExecute.isEnabled=true
                            binding.btnQuickToolExecute.text=QuickMode.FILL_FORMS.buttonText
                            Toast.makeText(activity,"Form export failed: ${error.message}",Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    /**
     * Deliver a generated export to the SAF picker without reading large PDFs or ZIPs
     * back into heap. Returns true only when picker ownership is transferred.
     */
    /**
     * Run the existing PDF engine against a buffered, disk-backed sink.
     * The SAF picker takes ownership only after a complete successful export;
     * otherwise the temporary PDF is removed, including on cancellation.
     */
    private suspend fun finishPdfOutputOnDisk(
        fileName: String,
        originalButtonText: String,
        generate: suspend (java.io.OutputStream) -> Boolean
    ) {
        PdfQuickExportStage.generateOwnedResult(activity.cacheDir,generate,{ it }) { _,success,file,handoff ->
            finishDiskExecution(success,file,fileName,originalButtonText,handoff)
        }
    }

    private suspend fun finishDiskExecution(
        success: Boolean,file: File,fileName: String,origBtnText: String,
        handoff: PdfQuickExportStage.Handoff
    ) {
        val owner = requireNotNull(kotlin.coroutines.coroutineContext[ExecutionGeneration])
        val complete = success && file.isFile && file.length() > 0L
        val legacyBytes = if (complete && onSaveFileFromDiskRequest == null) PdfQuickExportStage.legacyBytes(file) else null
        withContext(Dispatchers.Main) {
            if(owner.value!=selectionGeneration) return@withContext
            isExecuting = false
            binding.btnQuickToolExecute.isEnabled = true
            binding.btnQuickToolExecute.text = origBtnText
            if (!complete) {
                Toast.makeText(activity, "Operation completed with errors or empty output", Toast.LENGTH_LONG).show()
            } else {
                val diskSave=onSaveFileFromDiskRequest
                if(diskSave!=null) {
                    diskSave(file,fileName)
                    handoff.claim()
                } else onSaveFileRequest(requireNotNull(legacyBytes),fileName)
                markExportPending()
            }
        }
    }

    private fun finishExecution(success: Boolean, data: ByteArray, fileName: String, origBtnText: String) {
        isExecuting = false
        binding.btnQuickToolExecute.isEnabled = true
        binding.btnQuickToolExecute.text = origBtnText

        if (success && data.isNotEmpty()) {
            onSaveFileRequest(data, fileName)
            markExportPending()
        } else {
            Toast.makeText(activity, "Operation completed with errors or empty output", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        private const val TAG = "VeilFrame.PdfQuickTool"

        val DOC_MIME_TYPES = arrayOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "text/plain"
        )

        /** Parse a bounded manual page-order prefix without silently ignoring errors. */
        fun parsePageSequence(input: String, totalPages: Int = 0): List<Int> =
            PdfPageSequenceParser.parse(input, totalPages)

    }

    private fun showFullScreenPagePreview(uri: Uri, pageIndex: Int) {
        pagePreviews.showDialog(uri,pageIndex)
    }

    private fun resetWorkspace() {
        discardAndReleaseAllResources()
        binding.containerQuickToolDocInfo.visibility = View.GONE
        binding.containerQuickToolEmptyState.visibility = View.VISIBLE
        binding.btnPdfQuickToolReset.visibility = View.GONE
        mergeFileListAdapter?.clearAll()
        binding.viewSignaturePad.clear()
        binding.ivSignMiniaturePreview.setImageDrawable(null)
        binding.ivSignMiniaturePreview.visibility = View.GONE
        binding.tvSignIndicatorPlaceholder.visibility = View.VISIBLE
        binding.ivSignPagePreview.setImageDrawable(null)
        signPosXPercent = 70.0f
        signPosYPercent = 10.0f
        updateSignPlacementIndicator(70.0f, 10.0f)
        mergePageAdapter?.setItems(emptyList())
        binding.etCustomMergeOrder.setText("")
        binding.etCustomPageOrder.setText("")
    }

    private fun queryDocumentName(uri: Uri): String {
        var name = "document.pdf"
        try {
            activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    name = cursor.getString(nameIndex) ?: name
                }
            }
        } catch (_: Exception) {}
        return name
    }
}
