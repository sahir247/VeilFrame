package com.veilframe.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.veilframe.app.R
import com.veilframe.app.html.HtmlDocument
import com.veilframe.app.html.HtmlSetupStep
import com.veilframe.app.html.setupStep
import com.veilframe.app.ui.compose.pdf.HtmlSetupReason
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.EditableMetadata
import com.veilframe.app.pdf.operations.MergeItem
import com.veilframe.app.pdf.operations.MergeItemType
import com.veilframe.app.pdf.operations.MergePageItem
import com.veilframe.app.pdf.operations.OfficeSourceFormat
import com.veilframe.app.pdf.operations.PdfFormFiller
import com.veilframe.app.pdf.operations.PdfMetadataManager
import com.veilframe.app.pdf.operations.PdfSecurityOptions
import com.veilframe.app.pdf.operations.PdfSigner
import com.veilframe.app.pdf.operations.RotationAngle
import com.veilframe.app.pdf.operations.loadMergePdf
import com.veilframe.app.pdf.ui.PdfSignCanvasView
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import com.veilframe.app.pdf.ui.SignaturePadView
import com.veilframe.app.qr.ui.QrColorPickerDialog
import com.veilframe.app.ui.compose.pdf.MergeArrangementMode
import com.veilframe.app.ui.compose.pdf.PdfQuickToolCallbacks
import com.veilframe.app.ui.compose.pdf.PdfQuickToolComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfQuickToolMergeFileUi
import com.veilframe.app.ui.compose.pdf.PdfQuickToolUiState
import com.veilframe.app.ui.compose.pdf.PdfToImagePackaging
import com.veilframe.app.ui.compose.pdf.PdfToImagePageScope
import com.veilframe.app.ui.compose.pdf.PdfToImageSizeMode
import com.veilframe.app.ui.compose.pdf.ReorderMode
import com.veilframe.app.pdf.operations.PdfImageOutputSize
import com.veilframe.app.pdf.operations.PdfImageRasterBudget
import com.veilframe.app.ui.compose.pdf.SignPageTarget
import com.veilframe.app.ui.compose.pdf.SplitMode
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import kotlin.math.roundToInt

/**
 * Controller managing all 14 specialized PDF Suite quick tools backed by pure Compose M3 Expressive UI.
 * Hardware canvas views (`SignaturePadView`, `PdfSignCanvasView`) are hosted in `AndroidView`.
 */
class PdfQuickToolController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickFileRequest: (mimeTypes: Array<String>, multiple: Boolean) -> Unit,
    private val onSaveFileRequest: (ByteArray, String) -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onSaveFileFromDiskRequest: ((File, String) -> Unit)? = null,
) : ToolWorkStateContract {

    enum class QuickMode(
        val title: String,
        val subtitle: String,
        val buttonText: String,
        @param:StringRes val titleRes: Int,
        @param:StringRes val subtitleRes: Int,
        @param:StringRes val buttonTextRes: Int,
    ) {
        MERGE(
            "Merge PDF",
            "Combine multiple documents into one",
            "Merge & Export PDF",
            R.string.vf_pdf_mode_merge_title,
            R.string.vf_pdf_mode_merge_sub,
            R.string.vf_pdf_mode_merge_btn
        ),
        SPLIT(
            "Split PDF",
            "Extract pages into separate documents",
            "Split & Export",
            R.string.vf_pdf_mode_split_title,
            R.string.vf_pdf_mode_split_sub,
            R.string.vf_pdf_mode_split_btn
        ),
        COMPRESS(
            "Compress PDF",
            "Preserve document structure, or choose image-only output",
            "Compress & Export PDF",
            R.string.vf_pdf_mode_compress_title,
            R.string.vf_pdf_mode_compress_sub,
            R.string.vf_pdf_mode_compress_btn
        ),
        ROTATE(
            "Rotate Pages",
            "Modulo 90°, 180°, 270° orientation fix",
            "Rotate & Export PDF",
            R.string.vf_pdf_mode_rotate_title,
            R.string.vf_pdf_mode_rotate_sub,
            R.string.vf_pdf_mode_rotate_btn
        ),
        REORDER(
            "Reorder Pages",
            "Rearrange page sequence order",
            "Reorder & Export PDF",
            R.string.vf_pdf_mode_reorder_title,
            R.string.vf_pdf_mode_reorder_sub,
            R.string.vf_pdf_mode_reorder_btn
        ),
        DELETE(
            "Delete Pages",
            "Purge unwanted sheets from document",
            "Delete Pages & Export",
            R.string.vf_pdf_mode_delete_title,
            R.string.vf_pdf_mode_delete_sub,
            R.string.vf_pdf_mode_delete_btn
        ),
        LOCK(
            "Lock PDF",
            "256-bit AES encryption & permissions",
            "Encrypt & Save PDF",
            R.string.vf_pdf_mode_lock_title,
            R.string.vf_pdf_mode_lock_sub,
            R.string.vf_pdf_mode_lock_btn
        ),
        SIGN(
            "Add Visual Signature",
            "Drawn signature overlay; not cryptographically signed",
            "Stamp Signature & Export",
            R.string.vf_pdf_mode_sign_title,
            R.string.vf_pdf_mode_sign_sub,
            R.string.vf_pdf_mode_sign_btn
        ),
        FILL_FORMS(
            "Fill Forms",
            "Interactive AcroForm values editing",
            "Apply Form Values & Export",
            R.string.vf_pdf_mode_fill_forms_title,
            R.string.vf_pdf_mode_fill_forms_sub,
            R.string.vf_pdf_mode_fill_forms_btn
        ),
        HTML_TO_PDF(
            "HTML to PDF",
            "Convert HTML code to PDF document",
            "Convert HTML to PDF",
            R.string.vf_pdf_mode_html_title,
            R.string.vf_pdf_mode_html_sub,
            R.string.vf_pdf_mode_html_btn
        ),
        DOC_TO_PDF(
            "Office to PDF",
            "Offline DOCX, XLSX, PPTX & TXT conversion",
            "Convert Office to PDF",
            R.string.vf_pdf_mode_office_title,
            R.string.vf_pdf_mode_office_sub,
            R.string.vf_pdf_mode_office_btn
        ),
        PDF_TO_IMAGE(
            "PDF to Image",
            "Batch export pages to WebP/PNG/JPG",
            "Export Page Images",
            R.string.vf_pdf_mode_pdf_to_img_title,
            R.string.vf_pdf_mode_pdf_to_img_sub,
            R.string.vf_pdf_mode_pdf_to_img_btn
        ),
        IMAGE_TO_PDF(
            "Image to PDF",
            "Compile gallery photos into PDF",
            "Compile PDF",
            R.string.vf_pdf_mode_img_to_pdf_title,
            R.string.vf_pdf_mode_img_to_pdf_sub,
            R.string.vf_pdf_mode_img_to_pdf_btn
        ),
        METADATA(
            "PDF Metadata",
            "Inspect, edit, or strip PDF metadata tags",
            "Save PDF Metadata",
            R.string.vf_pdf_mode_metadata_title,
            R.string.vf_pdf_mode_metadata_sub,
            R.string.vf_pdf_mode_metadata_btn
        ),
    }

    private var uiState by mutableStateOf(PdfQuickToolUiState())
    private var activeMode: QuickMode = QuickMode.MERGE
    val currentMode: QuickMode get() = activeMode

    private val selectedUris = mutableListOf<Uri>()
    private val fileNames = mutableMapOf<Uri, String>()
    private val previewedImages = mutableMapOf<Uri, String>()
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
    private var editRevision: Long = 0L
    val currentEditRevision: Long get() = editRevision
    private var pendingSaveGeneration: Long? = null
    private var pendingSaveRevision: Long? = null
    private var pendingHtml: String? = null
    private var savedHtml: String? = null

    private fun markOutputDirty() {
        editRevision++
        isSaved = false
    }

    private var officePreviewBitmap: Bitmap? = null
    private var officePreviewIdentity: OfficeSourceSnapshot.Identity? = null
    private var mergePageRequest = 0L
    private var mergePageLoadJob: Job? = null
    private var mergePageReadySources: List<Uri>? = null
    private var mergeInspectedSources: List<MergeItem> = emptyList()
    private val transientJobs = Collections.synchronizedSet(mutableSetOf<Job>())

    private var attachedSignPad: SignaturePadView? = null
    private var attachedSignCanvas: PdfSignCanvasView? = null

    private val pdfSigner by lazy { PdfSigner(activity) }
    private val quickExecutor by lazy { PdfQuickOperationExecutor(activity, pdfSigner) }
    private val pdfFormFiller by lazy { PdfFormFiller() }
    private val formEditor = PdfAcroFormEditor(activity)
    private val metadataManager by lazy { PdfMetadataManager() }
    private val thumbnailLoader by lazy { PdfThumbnailLoader(activity) }
    private val pagePreviews by lazy { PdfQuickPagePreviews(activity, scope, thumbnailLoader) }
    private val signatureDialogs by lazy { PdfQuickSignatureDialogs(activity, scope, pdfSigner) }

    private class ExecutionGeneration(val value: Long) :
        kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<ExecutionGeneration>
    }

    private fun launchTransient(
        owner: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
        block: suspend CoroutineScope.() -> Unit,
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

    internal fun snapshotSourceUris(): List<Uri> = selectedUris.toList()

    internal fun snapshotPageDraft(): PdfPageDraft? {
        pendingRestoredDraft?.let { return it }
        if (activeMode == QuickMode.MERGE && uiState.mergeMode == MergeArrangementMode.FILES && selectedUris.isNotEmpty()) {
            val admitted = mergeInspectedSources.takeIf { it.map { item -> item.uri } == selectedUris }
            return PdfPageDraft(
                admitted?.size ?: 0,
                emptyList(),
                "FILES",
                sourceHashes = admitted?.mapNotNull { it.sourceSha256 }.orEmpty()
            )
        }
        if (activeMode == QuickMode.MERGE && uiState.mergeMode == MergeArrangementMode.PAGES) {
            val items = uiState.mergePageItems
            val hashes = mergeSourceHashes(items)
            if (mergePageReadySources != selectedUris.toList() || hashes == null) return PdfPageDraft(
                0,
                emptyList(),
                "PAGES"
            )
            return PdfPageDraft(items.size, items.map { it.overallPageNumber }, "PAGES", sourceHashes = hashes)
        }
        if (!isSourceReady || primaryDocPages !in 1..10_000) return null
        val pages = when (activeMode) {
            QuickMode.SPLIT -> uiState.splitSelectedPages.sorted()
            QuickMode.REORDER -> currentPageOrder()
            QuickMode.DELETE -> uiState.deletedPages.sorted()
            QuickMode.ROTATE -> uiState.rotateSelectedPages.sorted()
            else -> null
        } ?: return null
        val option = when (activeMode) {
            QuickMode.SPLIT -> when (uiState.splitMode) {
                SplitMode.SELECTED -> "SELECTED"
                SplitMode.RANGES -> "RANGES"
                SplitMode.ALL -> "ALL"
            }

            QuickMode.ROTATE -> when (uiState.rotateAngle) {
                RotationAngle.ROTATE_180 -> "180"
                RotationAngle.ROTATE_270 -> "270"
                RotationAngle.ROTATE_90 -> "90"
            }

            QuickMode.REORDER -> if (uiState.reorderMode == ReorderMode.MANUAL) "MANUAL" else "DRAG"
            else -> ""
        }
        val range = if (activeMode == QuickMode.SPLIT && option == "RANGES") uiState.splitRangesText else ""
        return PdfPageDraft(
            primaryDocPages,
            pages,
            option,
            if (range.length <= 4096) range else " ".repeat(4097),
            primarySourceHash?.let(::listOf).orEmpty(),
        )
    }

    internal fun restoreSources(uris: List<Uri>, draft: PdfPageDraft?) = handleFilesSelectedInternal(uris, draft)

    fun onSaveResult(success: Boolean, saveRevision: Long? = null) {
        if (saveRevision != null && pendingSaveRevision != null && saveRevision != pendingSaveRevision) {
            // Ignore stale save callback belonging to an earlier export (A-P1-8).
            return
        }
        val expectedRev = saveRevision ?: pendingSaveRevision
        val matchesCurrent = (pendingSaveGeneration == null || pendingSaveGeneration == selectionGeneration) &&
                (expectedRev == null || expectedRev == editRevision)
        if (matchesCurrent && success) {
            isSaved = true
            savedHtml = pendingHtml
        }
        pendingHtml = null
        pendingSaveGeneration = null
        pendingSaveRevision = null
    }

    private fun markExportPending(html: String? = null) {
        pendingSaveGeneration = selectionGeneration
        pendingSaveRevision = editRevision
        pendingHtml = html
        isSaved = false
    }

    override fun hasPickedMedia(): Boolean = selectedUris.isNotEmpty() || uiState.htmlFile != null
    override fun hasUnsavedWork(): Boolean = if (activeMode == QuickMode.HTML_TO_PDF) {
        uiState.hasHtml && uiState.currentHtml().markup != savedHtml
    } else selectedUris.isNotEmpty() && !isSaved

    override val isProcessing: Boolean get() = isExecuting || uiState.htmlLoading

    override fun discardAndReleaseAllResources() {
        formEditor.dismiss()
        pagePreviews.invalidate()
        signatureDialogs.invalidate()
        selectionGeneration++
        pendingSaveGeneration = null
        savedHtml = null
        pendingHtml = null
        activeJob?.cancel()
        activeJob = null
        cancelTransientJobs()
        invalidateMergePagePlan()
        selectedUris.clear()
        fileNames.clear()
        previewedImages.clear()
        primaryDocName = "document.pdf"
        primaryDocPages = 1
        primarySourceHash = null
        pendingRestoredDraft = null
        restoreReviewRequired = false
        mergeInspectedSources = emptyList()
        isExecuting = false
        isSaved = false
        isSourceReady = false
        attachedSignCanvas?.reset()
        attachedSignPad?.clear()
        attachedSignPad?.isDrawingEnabled = false
        val oldOffice = officePreviewBitmap
        officePreviewBitmap = null
        officePreviewIdentity = null
        thumbnailLoader.clearCache()
        uiState = PdfQuickToolUiState(mode = activeMode, executeLabel = activeMode.buttonText)
        oldOffice?.takeUnless { it.isRecycled }?.recycle()
    }

    fun init() {
        val callbacks = PdfQuickToolCallbacks(
            onBack = onNavigateBack,
            onReset = ::discardAndReleaseAllResources,
            onPickSources = ::requestPickForActiveMode,
            onAddMoreSources = ::requestPickForActiveMode,
            onExecute = { executeActiveOperation() },
            onPreviewPage = { uri, idx ->
                val item = mergeInspectedSources.firstOrNull { it.uri == uri }
                if (activeMode == QuickMode.IMAGE_TO_PDF || item?.type == MergeItemType.IMAGE) {
                    pagePreviews.showImage(
                        uri, fileNames[uri] ?: activity.getString(R.string.vf_pdf_preview), item?.sourceSha256,
                        paper = uiState.imageToPdfPageSize.takeIf { activeMode == QuickMode.IMAGE_TO_PDF },
                    ) { hash ->
                        if (activeMode == QuickMode.IMAGE_TO_PDF && uri in selectedUris) previewedImages[uri] = hash
                    }
                } else {
                    val angle = if (activeMode == QuickMode.ROTATE && idx + 1 in uiState.rotateSelectedPages)
                        uiState.rotateAngle.degrees else 0
                    pagePreviews.showDialog(uri, idx, angle)
                }
            },
            onMergeModeChange = { mode ->
                if (mode != uiState.mergeMode) markOutputDirty()
                uiState = uiState.copy(mergeMode = mode)
                if (activeMode == QuickMode.MERGE) refreshMergePageItems()
            },
            onMoveFile = { from, to -> markOutputDirty(); moveMergeFile(from, to) },
            onRemoveFile = { idx -> markOutputDirty(); removeMergeFile(idx) },
            onReverseFiles = { markOutputDirty(); reverseMergeFiles() },
            onSortFilesByName = { markOutputDirty(); sortMergeFilesByName() },
            onClearFiles = { markOutputDirty(); clearMergeFiles() },
            onMoveMergePage = { from, to -> markOutputDirty(); moveMergePage(from, to) },
            onCustomMergeOrderTextChange = { uiState = uiState.copy(customMergeOrderText = it) },
            onApplyCustomMergeOrder = { markOutputDirty(); applyCustomMergeOrderText() },
            onResetMergeOrder = { markOutputDirty(); refreshMergePageItems() },
            onImageToPdfPageSizeChange = { markOutputDirty(); uiState = uiState.copy(imageToPdfPageSize = it) },
            onImageToPdfQualityChange = {
                markOutputDirty(); uiState = uiState.copy(imageToPdfQuality = it.coerceIn(10, 100))
            },
            onImageToPdfDpiChange = {
                markOutputDirty(); uiState = uiState.copy(
                imageToPdfDpi = it.coerceIn(
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MIN_PDF_DPI,
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MAX_PDF_DPI
                )
            )
            },
            onSplitModeChange = { mode ->
                if (mode != uiState.splitMode) markOutputDirty()
                uiState = uiState.copy(splitMode = mode)
                if (mode == SplitMode.ALL) uiState = uiState.copy(splitSelectedPages = (1..primaryDocPages).toSet())
            },
            onSplitRangesTextChange = { markOutputDirty(); uiState = uiState.copy(splitRangesText = it) },
            onSplitTogglePage = { p ->
                markOutputDirty(); toggleInSet(uiState.splitSelectedPages, p) {
                uiState = uiState.copy(splitSelectedPages = it)
            }
            },
            onSplitSelectPreset = { markOutputDirty(); uiState = uiState.copy(splitSelectedPages = it) },
            onSplitInvert = {
                markOutputDirty()
                val all = (1..primaryDocPages).toSet()
                uiState = uiState.copy(splitSelectedPages = all - uiState.splitSelectedPages)
            },
            onCompareCompression = { executeActiveOperation(previewCompression = true) },
            onCompressImageOnlyChange = { markOutputDirty(); uiState = uiState.copy(compressImageOnly = it) },
            onCompressQualityChange = { markOutputDirty(); uiState = uiState.copy(compressQuality = it) },
            onCompressTargetMbChange = { markOutputDirty(); uiState = uiState.copy(compressTargetMbText = it) },
            onPdfToImageFormatChange = { markOutputDirty(); uiState = uiState.copy(pdfToImageFormat = it) },
            onPdfToImageDpiChange = {
                markOutputDirty(); uiState = uiState.copy(
                pdfToImageDpi = it.coerceIn(
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MIN_PDF_DPI,
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MAX_PDF_DPI
                )
            )
            },
            onPdfToImagePageScopeChange = { scope ->
                markOutputDirty()
                uiState = uiState.copy(
                    pdfToImagePageScope = scope,
                    pdfToImageSelectedPages = if (scope == PdfToImagePageScope.MANUAL && uiState.pdfToImageSelectedPages.isEmpty()) {
                        (1..primaryDocPages).toSet()
                    } else uiState.pdfToImageSelectedPages,
                )
            },
            onPdfToImagePageRangesTextChange = { raw ->
                markOutputDirty()
                val parsed = PdfPageSequenceParser.parse(raw, primaryDocPages)
                uiState = uiState.copy(
                    pdfToImagePageRangesText = raw,
                    pdfToImageSelectedPages = if (parsed.isNotEmpty()) parsed.toSet() else uiState.pdfToImageSelectedPages,
                )
            },
            onPdfToImageTogglePage = { p ->
                markOutputDirty()
                val next = uiState.pdfToImageSelectedPages.toMutableSet().apply { if (!add(p)) remove(p) }
                uiState = uiState.copy(
                    pdfToImageSelectedPages = next,
                    pdfToImagePageRangesText = next.sorted().joinToString(", "),
                )
            },
            onPdfToImageSelectPreset = { next ->
                markOutputDirty()
                uiState = uiState.copy(
                    pdfToImageSelectedPages = next,
                    pdfToImagePageRangesText = next.sorted().joinToString(", "),
                )
            },
            onPdfToImagePackagingChange = { markOutputDirty(); uiState = uiState.copy(pdfToImagePackaging = it) },
            onPdfToImageSizeModeChange = { mode ->
                markOutputDirty()
                val defaultDims = if (mode == PdfToImageSizeMode.CUSTOM_PX &&
                    uiState.pdfToImageWidthText.isBlank() && uiState.pdfToImageHeightText.isBlank() &&
                    uiState.firstPageWidthPt > 0f && uiState.firstPageHeightPt > 0f
                ) {
                    runCatching {
                        PdfImageRasterBudget.resolveDimensions(
                            uiState.firstPageWidthPt, uiState.firstPageHeightPt, uiState.pdfToImageDpi,
                            fileFormat = uiState.pdfToImageFormat,
                        )
                    }.getOrNull()
                } else null
                uiState = uiState.copy(
                    pdfToImageSizeMode = mode,
                    pdfToImageWidthText = defaultDims?.first?.toString() ?: uiState.pdfToImageWidthText,
                    pdfToImageHeightText = defaultDims?.second?.toString() ?: uiState.pdfToImageHeightText,
                )
            },
            onPdfToImageScalePercentChange = {
                markOutputDirty(); uiState = uiState.copy(pdfToImageScalePercent = it.coerceIn(10, 400))
            },
            onPdfToImageMaxEdgeTextChange = { markOutputDirty(); uiState = uiState.copy(pdfToImageMaxEdgeText = it) },
            onPdfToImageWidthTextChange = { markOutputDirty(); uiState = uiState.copy(pdfToImageWidthText = it) },
            onPdfToImageHeightTextChange = { markOutputDirty(); uiState = uiState.copy(pdfToImageHeightText = it) },
            onPdfToImageKeepAspectChange = { markOutputDirty(); uiState = uiState.copy(pdfToImageKeepAspect = it) },
            onRotateAngleChange = { markOutputDirty(); uiState = uiState.copy(rotateAngle = it) },
            onRotateTogglePage = { p ->
                markOutputDirty(); toggleInSet(uiState.rotateSelectedPages, p) {
                uiState = uiState.copy(rotateSelectedPages = it)
            }
            },
            onRotateSelectPreset = { markOutputDirty(); uiState = uiState.copy(rotateSelectedPages = it) },
            onDeleteTogglePage = { p ->
                markOutputDirty(); toggleInSet(uiState.deletedPages, p) {
                uiState = uiState.copy(deletedPages = it)
            }
            },
            onDeleteSelectPreset = { markOutputDirty(); uiState = uiState.copy(deletedPages = it) },
            onReorderModeChange = change@{ mode ->
                if (uiState.reorderMode == ReorderMode.MANUAL && !applyManualPageOrder()) return@change
                markOutputDirty()
                uiState = uiState.copy(
                    reorderMode = mode,
                    manualOrderText = if (mode == ReorderMode.MANUAL && uiState.manualOrderText.isBlank()) {
                        uiState.pageOrder.joinToString(" > ")
                    } else uiState.manualOrderText,
                )
            },
            onMovePageOrder = { from, to -> markOutputDirty(); movePageOrder(from, to) },
            onManualOrderTextChange = { uiState = uiState.copy(manualOrderText = it) },
            onApplyManualOrder = { markOutputDirty(); applyManualPageOrder() },
            onReversePageOrder = {
                markOutputDirty()
                val rev = currentPageOrder().reversed()
                uiState = uiState.copy(pageOrder = rev, manualOrderText = rev.joinToString(" > "))
            },
            onResetPageOrder = {
                markOutputDirty()
                val base = (1..primaryDocPages).toList()
                uiState = uiState.copy(pageOrder = base, manualOrderText = base.joinToString(" > "))
            },
            onReorderPresetOdd = {
                markOutputDirty()
                val odd = PdfPagePreset.ODD.first(primaryDocPages)
                uiState = uiState.copy(pageOrder = odd, manualOrderText = odd.joinToString(" > "))
            },
            onReorderPresetEven = {
                markOutputDirty()
                val even = PdfPagePreset.EVEN.first(primaryDocPages)
                uiState = uiState.copy(pageOrder = even, manualOrderText = even.joinToString(" > "))
            },
            onLockPasswordChange = { markOutputDirty(); uiState = uiState.copy(lockPassword = it) },
            onLockOwnerPasswordChange = { markOutputDirty(); uiState = uiState.copy(lockOwnerPassword = it) },
            onLockAllowPrintChange = { markOutputDirty(); uiState = uiState.copy(lockAllowPrint = it) },
            onLockAllowCopyChange = { markOutputDirty(); uiState = uiState.copy(lockAllowCopy = it) },
            onLockAllowFillFormsChange = { markOutputDirty(); uiState = uiState.copy(lockAllowFillForms = it) },
            onLockAllowModifyChange = { markOutputDirty(); uiState = uiState.copy(lockAllowModify = it) },
            onLockAllowAnnotateChange = { markOutputDirty(); uiState = uiState.copy(lockAllowAnnotate = it) },
            onLockKeyLengthChange = { markOutputDirty(); uiState = uiState.copy(lockKeyLength = it) },
            onMetaTitleChange = { markOutputDirty(); uiState = uiState.copy(metaTitle = it) },
            onMetaAuthorChange = { markOutputDirty(); uiState = uiState.copy(metaAuthor = it) },
            onMetaSubjectChange = { markOutputDirty(); uiState = uiState.copy(metaSubject = it) },
            onMetaKeywordsChange = { markOutputDirty(); uiState = uiState.copy(metaKeywords = it) },
            onMetaCreatorChange = { markOutputDirty(); uiState = uiState.copy(metaCreator = it) },
            onMetaProducerChange = { markOutputDirty(); uiState = uiState.copy(metaProducer = it) },
            onStripAllMetadata = { markOutputDirty(); stripAllMetadata() },
            onHtmlInputChange = {
                if (it != uiState.htmlInput) {
                    invalidateHtmlExport()
                    uiState = uiState.copy(htmlInput = it, htmlAllowNetwork = false, htmlNetworkDecided = false)
                }
            },
            onHtmlAssets = {
                if (!isExecuting && !uiState.htmlLoading && uiState.htmlFile != null) {
                    uiState = uiState.copy(htmlSetup = HtmlSetupReason.MANAGE)
                }
            },
            onHtmlSetupDone = { original, resolved, network ->
                if (activeMode == QuickMode.HTML_TO_PDF && uiState.htmlFile === original && uiState.htmlSetup != null) {
                    if (resolved == null) {
                        // Back while managing existing files preserves the last working document.
                        uiState = if (uiState.htmlSetup == HtmlSetupReason.MANAGE) uiState.copy(htmlSetup = null)
                        else uiState.copy(htmlSetup = null, htmlFile = null)
                    } else {
                        invalidateHtmlExport()
                        uiState = uiState.copy(
                            htmlSetup = null, htmlFile = resolved,
                            htmlAllowNetwork = network == true, htmlNetworkDecided = network != null
                        )
                    }
                }
            },
            onUseMarkup = {
                if (!isExecuting && !uiState.htmlLoading) {
                    invalidateHtmlExport()
                    uiState = uiState.copy(
                        htmlFile = null,
                        htmlAllowNetwork = false,
                        htmlNetworkDecided = false,
                        htmlSetup = null
                    )
                }
            },
            onHtmlPaper = { letter, landscape ->
                if (!isExecuting && !uiState.htmlLoading && (letter != uiState.htmlLetter || landscape != uiState.htmlLandscape)) {
                    invalidateHtmlExport()
                    uiState = uiState.copy(htmlLetter = letter, htmlLandscape = landscape)
                }
            },
            onHtmlScriptsChange = { allow ->
                if (!isExecuting && !uiState.htmlLoading && allow != uiState.htmlAllowScripts) {
                    invalidateHtmlExport()
                    uiState = uiState.copy(htmlAllowScripts = allow)
                }
            },
            onHtmlNetworkChange = { allow ->
                if (!isExecuting && !uiState.htmlLoading && (!uiState.htmlNetworkDecided || allow != uiState.htmlAllowNetwork)) {
                    invalidateHtmlExport()
                    uiState = uiState.copy(htmlAllowNetwork = allow, htmlNetworkDecided = true)
                }
            },
            onPreviewHtml = {
                if (activeMode == QuickMode.HTML_TO_PDF && !isExecuting && uiState.hasHtml) {
                    withHtmlNetworkDecision { allowNetwork ->
                        val request = htmlRequest(allowNetwork)
                        pagePreviews.showGeneratedFirstPage {
                            withContext(Dispatchers.IO) {
                                var bitmap: Bitmap? = null
                                // Use the export converter and render inside the staging callback.
                                // No handoff is claimed, so the PDF is deleted even on cancellation.
                                quickExecutor.execute(request, "preview") { complete, file, _, _ ->
                                    if (complete) bitmap = thumbnailLoader.loadPageThumbnail(
                                        Uri.fromFile(file), 0, 1080, useCache = false,
                                    )
                                }
                                bitmap
                            }
                        }
                    }
                }
            },
            onSignColorPreset = ::applySignColor,
            onPickCustomSignColor = {
                QrColorPickerDialog(
                    context = activity,
                    initialColor = uiState.signColor,
                    contrastAgainstColor = Color.WHITE,
                    isForeground = true,
                    titleOverride = "Select Ink Color",
                    subtitleOverride = "Choose any custom ink color for your signature",
                    onColorSelected = ::applySignColor,
                ).show()
            },
            onSignOpacityChange = {
                markOutputDirty()
                uiState = uiState.copy(signOpacity = it)
                updateMiniSignaturePreview()
            },
            onSignStrokeDpChange = {
                markOutputDirty()
                uiState = uiState.copy(signStrokeDp = it)
                attachedSignPad?.setStrokeThicknessDp(it)
                updateMiniSignaturePreview()
            },
            onSignScaleChange = {
                markOutputDirty(); uiState = uiState.copy(signScalePercent = it.coerceIn(50f, 250f))
            },
            onSignPositionChange = { x, y ->
                markOutputDirty(); uiState =
                uiState.copy(signPosXPercent = x.coerceIn(0f, 100f), signPosYPercent = y.coerceIn(0f, 100f))
            },
            onSignPageTargetChange = {
                markOutputDirty()
                uiState = uiState.copy(signPageTarget = it)
                refreshSignPagePreview()
            },
            onSignCustomPageTextChange = {
                markOutputDirty()
                uiState = uiState.copy(signCustomPageText = it)
                refreshSignPagePreview()
            },
            onClearSignaturePad = {
                markOutputDirty()
                attachedSignPad?.clear()
                updateMiniSignaturePreview()
            },
            onSaveSignatureToLibrary = ::saveCurrentSignatureToLibrary,
            onOpenSignCanvasOverlay = ::openSignCanvasOverlay,
            onCloseSignCanvasOverlay = { handlePlacementBack() },
            onSignCanvasPen = ::showDrawSignatureDialog,
            onSignCanvasCopy = {
                if (attachedSignCanvas?.copySelectedBox() != true) {
                    Toast.makeText(activity, "Tap a signature to select and copy", Toast.LENGTH_SHORT).show()
                }
            },
            onSignCanvasReuseSaved = { signatureDialogs.reuse { attachedSignCanvas?.addSignature(it) } },
            onSignCanvasManageSaved = { signatureDialogs.manage() },
            onSignCanvasExport = ::executeCanvasSignExport,
            onSignPadReady = { pad ->
                attachedSignPad = pad
                pad.setInkColor(uiState.signColor)
                pad.setStrokeThicknessDp(uiState.signStrokeDp)
                pad.isDrawingEnabled = selectedUris.isNotEmpty()
                pad.onStrokeCompleted = { updateMiniSignaturePreview() }
                pad.onDisabledTouchListener = {
                    Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
                }
            },
            onSignCanvasReady = { canvas ->
                attachedSignCanvas = canvas
                canvas.onSaveSignatureClicked = { bmp -> signatureDialogs.save(bmp) }
                val uri = selectedUris.firstOrNull()
                if (uri != null) {
                    val sigBmp = attachedSignPad?.getSignatureBitmap(
                        uiState.signColor,
                        (uiState.signOpacity / 100f).coerceIn(0.1f, 1f)
                    )
                        ?: pdfSigner.getSavedSignatures()
                            .firstOrNull()?.bitmapPath?.let(pdfSigner::loadSavedSignatureBitmap)
                    canvas.setDocument(uri, initialSignature = sigBmp)
                }
            },
        )
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfQuickToolComposeScreen(state = uiState, thumbnailLoader = thumbnailLoader, cb = callbacks)
            }
        }
    }

    fun setMode(mode: QuickMode) {
        activeMode = mode
        discardAndReleaseAllResources()
        attachedSignPad?.isDrawingEnabled = selectedUris.isNotEmpty()
        uiState = PdfQuickToolUiState(mode = mode, executeLabel = mode.buttonText)
    }

    private fun toggleInSet(current: Set<Int>, item: Int, update: (Set<Int>) -> Unit) {
        val next = current.toMutableSet().apply { if (!add(item)) remove(item) }
        update(next)
    }

    private fun applySignColor(color: Int) {
        uiState = uiState.copy(signColor = color)
        attachedSignPad?.setInkColor(color)
        updateMiniSignaturePreview()
    }

    private fun updateMiniSignaturePreview() {
        val bmp =
            attachedSignPad?.getSignatureBitmap(uiState.signColor, (uiState.signOpacity / 100f).coerceIn(0.1f, 1f))
        uiState = uiState.copy(signMiniPreview = bmp)
    }

    private fun saveCurrentSignatureToLibrary() {
        if (selectedUris.isEmpty()) {
            Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
            return
        }
        val pad = attachedSignPad ?: return
        if (pad.isEmpty()) {
            Toast.makeText(activity, "Please draw a signature first", Toast.LENGTH_SHORT).show()
            return
        }
        pad.getSignatureBitmap(uiState.signColor, (uiState.signOpacity / 100f).coerceIn(0.1f, 1f))?.let {
            signatureDialogs.save(it)
        }
    }

    val placingSignatures: Boolean get() = uiState.showSignCanvasOverlay

    fun handlePlacementBack(): Boolean {
        if (!placingSignatures) return false
        if (isExecuting) {
            Toast.makeText(activity, "Wait for the signed PDF to finish exporting", Toast.LENGTH_SHORT).show()
            return true
        }
        val canvas = attachedSignCanvas
        fun close() {
            if (!placingSignatures || isExecuting || canvas !== attachedSignCanvas) return
            signatureDialogs.invalidate()
            canvas?.reset()
            attachedSignCanvas = null
            uiState = uiState.copy(showSignCanvasOverlay = false)
        }
        if (canvas?.getAllPlacements().isNullOrEmpty()) close()
        else showVfConfirmDialog(
            activity = activity,
            title = "Discard signature placements?",
            message = "This removes the signatures placed on these pages. Saved signatures stay in your collection.",
            confirmLabel = "Discard",
            cancelLabel = "Keep editing",
            isDestructive = true,
            onConfirm = { close() },
        )
        return true
    }

    private fun openSignCanvasOverlay() {
        if (selectedUris.isEmpty()) {
            Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
            return
        }
        uiState = uiState.copy(showSignCanvasOverlay = true)
    }

    private fun showDrawSignatureDialog() {
        if (selectedUris.isEmpty()) {
            Toast.makeText(activity, "Please select a PDF document first", Toast.LENGTH_SHORT).show()
            return
        }
        signatureDialogs.draw(
            uiState.signColor,
            uiState.signStrokeDp,
            { uiState = uiState.copy(signStrokeDp = it) },
            { attachedSignCanvas?.addSignature(it) },
        )
    }

    private fun refreshSignPagePreview() {
        val uri = selectedUris.firstOrNull() ?: return
        if (primaryDocPages <= 0) return
        val targetIdx = when (uiState.signPageTarget) {
            SignPageTarget.FIRST, SignPageTarget.ALL -> 0
            SignPageTarget.LAST -> primaryDocPages - 1
            SignPageTarget.CUSTOM -> {
                val p = uiState.signCustomPageText.toIntOrNull()
                if (p == null || p !in 1..primaryDocPages) {
                    pagePreviews.clearSignature()
                    uiState = uiState.copy(signPagePreview = null, isSignPreviewLoading = false)
                    return
                }
                p - 1
            }
        }
        uiState = uiState.copy(isSignPreviewLoading = true)
        pagePreviews.loadSignatureBitmap(uri, targetIdx) { bmp ->
            uiState = uiState.copy(signPagePreview = bmp, isSignPreviewLoading = false)
        }
    }

    private fun htmlRequest(allowNetwork: Boolean = uiState.htmlAllowNetwork): QuickPdfRequest.Html {
        val (width, height) = uiState.htmlPageSizePt
        return QuickPdfRequest.Html(
            document = uiState.currentHtml(),
            width = width,
            height = height,
            scripts = uiState.htmlAllowScripts,
            allowNetwork = allowNetwork,
            omitRemote = uiState.htmlNetworkDecided && !allowNetwork,
        )
    }

    private fun withHtmlNetworkDecision(proceed: (allowNetwork: Boolean) -> Unit) {
        if (!uiState.hasHtml) return
        if (uiState.htmlNetworkDecided || uiState.htmlAllowNetwork) {
            proceed(uiState.htmlAllowNetwork)
            return
        }
        val generation = selectionGeneration
        val source = uiState.htmlFile
        val snapshot = uiState.currentHtml()
        fun current() = generation == selectionGeneration && activeMode == QuickMode.HTML_TO_PDF &&
                uiState.hasHtml && uiState.htmlFile === source && !isExecuting

        fun decide(allow: Boolean) {
            if (!current()) return
            if (allow) invalidateHtmlExport()
            uiState = uiState.copy(htmlAllowNetwork = allow, htmlNetworkDecided = true)
            proceed(allow)
        }

        val info = snapshot.ensureNetworkInfo()
        if (!info.needed) {
            proceed(false)
            return
        }
        showVfConfirmDialog(
            activity = activity,
            title = activity.getString(R.string.vf_html_net_title),
            message = activity.getString(R.string.vf_html_net_message) + "\n\n" + info.summary(),
            confirmLabel = activity.getString(R.string.vf_html_net_allow),
            cancelLabel = activity.getString(R.string.vf_html_net_keep_offline),
            onCancel = { decide(false) },
            onConfirm = { decide(true) },
        )
    }

    private fun invalidateHtmlExport() {
        pagePreviews.invalidate()
        selectionGeneration++
        pendingSaveGeneration = null
        pendingHtml = null
        savedHtml = null
        isSaved = false
    }

    private fun importHtml(uris: List<Uri>) {
        if (isExecuting || uiState.htmlSetup != null) return
        pagePreviews.invalidate()
        activeJob?.cancel()
        val generation = ++selectionGeneration
        uiState = uiState.copy(htmlLoading = true)
        activeJob = launchTransient {
            try {
                val document = HtmlDocument.read(activity.applicationContext, uris)
                val needsSetup = document.ensureNetworkInfo().setupStep() != HtmlSetupStep.DONE
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration || activeMode != QuickMode.HTML_TO_PDF) return@withContext
                    invalidateHtmlExport()
                    // Preserve pasted markup separately. Large file contents never enter a TextField or Bundle.
                    uiState = uiState.copy(
                        htmlLoading = false, htmlFile = document,
                        htmlSetup = if (needsSetup) HtmlSetupReason.OPEN else null,
                        htmlAllowNetwork = false, htmlNetworkDecided = false
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration || activeMode != QuickMode.HTML_TO_PDF) return@withContext
                    uiState = uiState.copy(htmlLoading = false)
                    Toast.makeText(
                        activity, failure.message ?: activity.getString(R.string.vf_html_read_error),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun requestPickForActiveMode() {
        when (activeMode) {
            QuickMode.HTML_TO_PDF -> onPickFileRequest(HtmlDocument.pickerTypes, false)
            QuickMode.IMAGE_TO_PDF -> onPickFileRequest(arrayOf("image/*"), true)
            QuickMode.DOC_TO_PDF -> onPickFileRequest(DOC_MIME_TYPES, false)
            QuickMode.MERGE -> onPickFileRequest(arrayOf("application/pdf"), true)
            else -> onPickFileRequest(arrayOf("application/pdf"), false)
        }
    }

    fun handleFilesSelected(uris: List<Uri>) = handleFilesSelectedInternal(uris, null)

    private fun handleFilesSelectedInternal(uris: List<Uri>, draft: PdfPageDraft?) {
        if (uris.isEmpty()) return
        if (activeMode == QuickMode.HTML_TO_PDF) return importHtml(uris)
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
        primaryDocPages = 1
        isSaved = false
        thumbnailLoader.clearCache()
        attachedSignCanvas?.reset()

        if (activeMode == QuickMode.MERGE || activeMode == QuickMode.IMAGE_TO_PDF) {
            val mergeMode = if (draft != null && activeMode == QuickMode.MERGE) {
                if (draft.option == "FILES") MergeArrangementMode.FILES else MergeArrangementMode.PAGES
            } else uiState.mergeMode
            selectedUris.addAll(uris)
            isSourceReady = selectedUris.isNotEmpty()
            uiState = uiState.copy(
                hasSources = true,
                mergeMode = mergeMode,
                isExecuting = false,
                isSourceReady = isSourceReady,
                restoreReviewWarning = false,
                mergeFiles = buildMergeFileUiList(),
                fileNamesReady = false,
                executeLabel = activeMode.buttonText,
            )
            if (activeMode == QuickMode.MERGE) refreshMergePageItems(draft)
            else {
                val missing = selectedUris.distinct().filterNot(fileNames::containsKey)
                launchTransient {
                    val names = missing.associateWith(::queryDocumentName)
                    withContext(Dispatchers.Main) {
                        if (generation != selectionGeneration) return@withContext
                        fileNames.putAll(names.filterKeys { it in selectedUris })
                        uiState = uiState.copy(mergeFiles = buildMergeFileUiList(), fileNamesReady = true)
                    }
                }
            }
        } else {
            selectedUris.clear()
            selectedUris.add(uris.first())
            val uri = uris.first()
            primaryDocName = "document.pdf"
            attachedSignPad?.clear()
            attachedSignPad?.isDrawingEnabled = false
            officePreviewIdentity = null
            uiState = uiState.loadingDocument(uri)

            if (activeMode == QuickMode.DOC_TO_PDF) {
                inspectAndPreviewOfficeDoc(uri, generation)
            } else {
                launchTransient {
                    try {
                        val name = queryDocumentName(uri)
                        val (pageCount, sourceHash, pageBoxesPt) = loadMergePdf(activity, uri).use { source ->
                            val boxes = source.pageBoxes()
                            Triple(boxes.size, source.sha256, boxes)
                        }
                        val firstPagePts = pageBoxesPt.first()
                        val metadata = if (activeMode == QuickMode.METADATA) {
                            PdfExecutionSource.open(activity, uri, sourceHash).use { source ->
                                metadataManager.readMetadata(activity, source.uri).getOrThrow()
                            }
                        } else null
                        withContext(Dispatchers.Main) {
                            if (generation != selectionGeneration || selectedUris.firstOrNull() != uri) return@withContext
                            primaryDocName = name
                            primaryDocPages = pageCount
                            primarySourceHash = sourceHash
                            isSourceReady = pageCount > 0
                            val defaultOrder = (1..pageCount).toList()
                            uiState = uiState.copy(
                                primaryDocName = name,
                                totalPages = pageCount,
                                firstPageWidthPt = firstPagePts.first,
                                firstPageHeightPt = firstPagePts.second,
                                pageBoxesPt = pageBoxesPt,
                                primaryDocMeta = "$pageCount pages total",
                                isSourceReady = isSourceReady,
                                rotateSelectedPages = if (activeMode == QuickMode.ROTATE) defaultOrder.toSet() else emptySet(),
                                splitSelectedPages = if (activeMode == QuickMode.SPLIT) defaultOrder.toSet() else emptySet(),
                                pdfToImageSelectedPages = if (activeMode == QuickMode.PDF_TO_IMAGE) defaultOrder.toSet() else emptySet(),
                                pdfToImagePageRangesText = if (activeMode == QuickMode.PDF_TO_IMAGE) "1-$pageCount" else "",
                                pageOrder = defaultOrder,
                                manualOrderText = defaultOrder.joinToString(" > "),
                                metaTitle = metadata?.title.orEmpty(),
                                metaAuthor = metadata?.author.orEmpty(),
                                metaSubject = metadata?.subject.orEmpty(),
                                metaKeywords = metadata?.keywords.orEmpty(),
                                metaCreator = metadata?.creator.orEmpty(),
                                metaProducer = metadata?.producer.orEmpty(),
                                metaDocInfoSummary = metadata?.let { m ->
                                    buildList {
                                        add("${m.pageCount} page${if (m.pageCount == 1) "" else "s"}")
                                        if (m.fileSize >= 0L) add(
                                            String.format(
                                                java.util.Locale.US,
                                                "%.2f MB",
                                                m.fileSize / (1024.0 * 1024.0)
                                            )
                                        )
                                        m.pdfVersion?.takeIf { it.isNotBlank() }?.let { add("PDF $it") }
                                        if (m.isEncrypted) add("Encrypted")
                                        m.creationDate?.let { add("Created: $it") }
                                        m.modificationDate?.let { add("Modified: $it") }
                                    }.joinToString(" • ")
                                }.orEmpty(),
                            )
                            if (draft != null) {
                                if (!draft.matches(pageCount, activeMode == QuickMode.REORDER) ||
                                    !draft.hasValidOptions(activeMode.name) || !draft.matchesSources(listOf(sourceHash))
                                ) {
                                    rejectRestoredDraft()
                                    return@withContext
                                }
                                applyRestoredDraft(draft)
                            }
                            pendingRestoredDraft = null
                            if (activeMode == QuickMode.SIGN) {
                                attachedSignPad?.isDrawingEnabled = true
                                refreshSignPagePreview()
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        withContext(Dispatchers.Main) {
                            if (generation == selectionGeneration && selectedUris.firstOrNull() == uri) {
                                isSourceReady = false
                                uiState = uiState.copy(
                                    isSourceReady = false,
                                    primaryDocName = "Selected PDF",
                                    primaryDocMeta = "Cannot read this PDF. Change the file to try again.",
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun applyRestoredDraft(draft: PdfPageDraft) {
        when (activeMode) {
            QuickMode.SPLIT -> uiState = uiState.copy(
                splitMode = when (draft.option) {
                    "SELECTED" -> SplitMode.SELECTED
                    "RANGES" -> SplitMode.RANGES
                    else -> SplitMode.ALL
                },
                splitRangesText = if (draft.option == "RANGES") draft.rangeText else uiState.splitRangesText,
                splitSelectedPages = draft.pages.toSet(),
            )

            QuickMode.REORDER -> uiState = uiState.copy(
                reorderMode = if (draft.option == "MANUAL") ReorderMode.MANUAL else ReorderMode.VISUAL,
                pageOrder = draft.pages,
                manualOrderText = draft.pages.joinToString(" > "),
            )

            QuickMode.DELETE -> uiState = uiState.copy(deletedPages = draft.pages.toSet())
            QuickMode.ROTATE -> uiState = uiState.copy(
                rotateAngle = when (draft.option) {
                    "180" -> RotationAngle.ROTATE_180
                    "270" -> RotationAngle.ROTATE_270
                    else -> RotationAngle.ROTATE_90
                },
                rotateSelectedPages = draft.pages.toSet(),
            )

            else -> Unit
        }
    }

    private fun buildMergeFileUiList(): List<PdfQuickToolMergeFileUi> = selectedUris.mapIndexed { idx, uri ->
        PdfQuickToolMergeFileUi(
            id = "file_${idx}_${uri.hashCode()}",
            uri = uri,
            displayName = fileNames[uri] ?: "File #" + (idx + 1),
            isImage = activeMode == QuickMode.IMAGE_TO_PDF,
        )
    }

    private fun moveMergeFile(from: Int, to: Int) {
        val moved = selectedUris.movePdfItem(from, to)
        if (moved === selectedUris) return
        selectedUris.clear()
        selectedUris.addAll(moved)
        if (pendingRestoredDraft != null) rejectRestoredDraft()
        invalidateMergePagePlan()
        uiState = uiState.copy(mergeFiles = buildMergeFileUiList())
        if (activeMode == QuickMode.MERGE) refreshMergePageItems()
    }

    private fun removeMergeFile(index: Int) {
        if (index !in selectedUris.indices) return
        val removed = selectedUris.removeAt(index)
        if (removed !in selectedUris) {
            previewedImages.remove(removed)
            fileNames.remove(removed)
        }
        invalidateMergePagePlan()
        val hasAny = selectedUris.isNotEmpty()
        isSourceReady = hasAny
        uiState = uiState.copy(hasSources = hasAny, isSourceReady = hasAny, mergeFiles = buildMergeFileUiList())
        if (activeMode == QuickMode.MERGE && hasAny) refreshMergePageItems()
    }

    private fun reverseMergeFiles() {
        selectedUris.reverse()
        if (pendingRestoredDraft != null) rejectRestoredDraft()
        invalidateMergePagePlan()
        uiState = uiState.copy(mergeFiles = buildMergeFileUiList())
        if (activeMode == QuickMode.MERGE) refreshMergePageItems()
    }

    private fun sortMergeFilesByName() {
        if (!uiState.fileNamesReady) return
        selectedUris.sortBy { fileNames[it].orEmpty().lowercase() }
        if (pendingRestoredDraft != null) rejectRestoredDraft()
        invalidateMergePagePlan()
        uiState = uiState.copy(mergeFiles = buildMergeFileUiList())
        if (activeMode == QuickMode.MERGE) refreshMergePageItems()
    }

    private fun clearMergeFiles() {
        if (isExecuting || selectedUris.isEmpty()) return
        val selected = selectedUris.toList()
        showVfConfirmDialog(
            activity = activity,
            title = "Clear the file list?",
            message = "Your selection and page order will be cleared. Original files will stay on your device.",
            confirmLabel = "Clear list",
            cancelLabel = activity.getString(android.R.string.cancel),
            isDestructive = true,
            onConfirm = {
                if (!isExecuting && selected == selectedUris) discardAndReleaseAllResources()
            },
        )
    }

    private fun moveMergePage(from: Int, to: Int) {
        val before = uiState.mergePageItems
        val list = before.movePdfItem(from, to)
        if (list === before) return
        uiState = uiState.copy(
            mergePageItems = list,
            customMergeOrderText = list.joinToString(", ") { it.overallPageNumber.toString() },
        )
    }

    private fun movePageOrder(from: Int, to: Int) {
        val before = currentPageOrder()
        val list = before.movePdfItem(from, to)
        if (list === before) return
        uiState = uiState.copy(pageOrder = list, manualOrderText = list.joinToString(" > "))
    }

    private fun currentPageOrder(): List<Int> = PdfPageSequenceParser.resolveOrder(
        totalPages = primaryDocPages,
        visualOrder = uiState.pageOrder,
        manualInput = uiState.manualOrderText.takeIf { uiState.reorderMode == ReorderMode.MANUAL },
    )

    private fun applyManualPageOrder(): Boolean {
        val order = currentPageOrder()
        if (order.isNotEmpty()) {
            uiState = uiState.copy(pageOrder = order, manualOrderText = order.joinToString(" > "))
            return true
        } else {
            Toast.makeText(
                activity,
                "Use valid, unique page numbers or ranges (max 10,000 entries)",
                Toast.LENGTH_SHORT
            ).show()
        }
        return false
    }

    private fun invalidateMergePagePlan() {
        mergePageRequest++
        mergePageLoadJob?.cancel()
        mergePageLoadJob = null
        mergePageReadySources = null
        uiState = uiState.copy(mergePageItems = emptyList(), isMergePagesReady = false)
    }

    private fun mergeSourceHashes(items: List<MergePageItem>): List<String>? {
        val bySlot = items.sortedBy { it.overallPageNumber }.distinctBy { it.sourceItem.id }
        if (bySlot.size != selectedUris.size || bySlot.map { it.sourceItem.uri } != selectedUris) return null
        return bySlot.map { it.sourceItem.sourceSha256 ?: return null }
    }

    private fun rejectRestoredDraft() {
        restoreReviewRequired = true
        isSourceReady = false
        uiState = uiState.copy(
            isSourceReady = false,
            restoreReviewWarning = true,
            primaryDocMeta = activity.getString(R.string.pdf_restore_review_required)
        )
        Toast.makeText(activity, R.string.pdf_restore_review_required, Toast.LENGTH_LONG).show()
    }

    private fun refreshMergePageItems(draft: PdfPageDraft? = pendingRestoredDraft) {
        invalidateMergePagePlan()
        if (activeMode != QuickMode.MERGE) return
        isSourceReady = false
        uiState = uiState.copy(isSourceReady = false)
        if (selectedUris.isEmpty()) {
            mergeInspectedSources = emptyList()
            return
        }
        val pageMode = uiState.mergeMode == MergeArrangementMode.PAGES
        val generation = selectionGeneration
        val request = mergePageRequest
        val sourceUris = selectedUris.toList()
        fun isCurrent() = request == mergePageRequest && generation == selectionGeneration &&
                activeMode == QuickMode.MERGE && pageMode == (uiState.mergeMode == MergeArrangementMode.PAGES) &&
                sourceUris == selectedUris.toList()

        val previous = mergeInspectedSources
        mergePageLoadJob = launchTransient {
            try {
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
                            val countMatches = if (pageMode) draft.matches(
                                pageItems.size,
                                true
                            ) else draft.count == inspected.size && draft.pages.isEmpty()
                            if (!modeMatches || !draft.hasValidOptions("MERGE") || !countMatches ||
                                hashes.size != inspected.size || !draft.matchesSources(hashes)
                            ) {
                                rejectRestoredDraft()
                                return@withContext
                            }
                            if (pageMode) PdfPageSequenceParser.reorderPrefix(
                                pageItems,
                                draft.pages
                            ) { it.overallPageNumber } else emptyList()
                        } else pageItems
                        if (restoredItems.size != pageItems.size) {
                            rejectRestoredDraft()
                            return@withContext
                        }
                        inspected.forEach { fileNames[it.uri] = it.name }
                        mergeInspectedSources = inspected
                        mergePageReadySources = if (pageMode) sourceUris else null
                        pendingRestoredDraft = null
                        isSourceReady = !restoreReviewRequired
                        uiState = uiState.copy(
                            mergeFiles = buildMergeFileUiList(),
                            fileNamesReady = true,
                            mergePageItems = restoredItems,
                            isMergePagesReady = pageMode,
                            customMergeOrderText = restoredItems.joinToString(", ") { it.overallPageNumber.toString() },
                            isSourceReady = isSourceReady,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                withContext(Dispatchers.Main) {
                    if (isCurrent()) {
                        Toast.makeText(
                            activity,
                            "Cannot prepare complete page list: ${failure.message ?: "unreadable source"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun applyCustomMergeOrderText(): Boolean {
        if (mergePageReadySources != selectedUris.toList()) {
            Toast.makeText(activity, "Wait for the complete page list", Toast.LENGTH_SHORT).show()
            return false
        }
        val currentItems = uiState.mergePageItems
        val requested = parsePageSequence(uiState.customMergeOrderText, currentItems.size)
        val reordered = PdfPageSequenceParser.reorderPrefix(currentItems, requested) { it.overallPageNumber }
        if (requested.isEmpty() || reordered.isEmpty()) {
            Toast.makeText(
                activity,
                "Use valid, unique page numbers or ranges (max 10,000 entries)",
                Toast.LENGTH_SHORT
            ).show()
            return false
        }
        uiState = uiState.copy(mergePageItems = reordered)
        return true
    }

    private fun inspectAndPreviewOfficeDoc(uri: Uri, generation: Long) {
        uiState = uiState.copy(isOfficeLoading = true)
        launchTransient {
            var preview: OfficePreviewEngine.Preview? = null
            var adopted = false
            try {
                val selectedName = queryDocumentName(uri)
                val result = OfficePreviewEngine.inspect(activity, uri, selectedName)
                preview = result
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration || selectedUris.firstOrNull() != uri || activeMode != QuickMode.DOC_TO_PDF) return@withContext
                    isSourceReady = true
                    primaryDocName = selectedName
                    val old = officePreviewBitmap
                    officePreviewBitmap = result.bitmap
                    officePreviewIdentity = result.sourceIdentity
                    adopted = true
                    uiState = uiState.copy(
                        isSourceReady = true,
                        primaryDocName = selectedName,
                        primaryDocMeta = "${result.format.label} • content inspected",
                        officeSummary = "${result.summary} — content sample, not PDF layout",
                        officePreviewText = result.text.ifBlank { "No text in this sample; conversion may contain graphical content." },
                        officePreviewBitmap = result.bitmap,
                        isOfficeLoading = false,
                    )
                    old?.takeUnless { it.isRecycled }?.recycle()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is LinkageError) throw failure
                Log.w(TAG, "Office source inspection failed", failure)
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration || selectedUris.firstOrNull() != uri || activeMode != QuickMode.DOC_TO_PDF) return@withContext
                    isSourceReady = false
                    uiState = uiState.copy(
                        isSourceReady = false,
                        primaryDocName = "Selected document",
                        primaryDocMeta = "Document inspection failed",
                        officeSummary = "Cannot convert this selection",
                        officePreviewText = failure.message ?: "Unreadable or unsupported document.",
                        officePreviewBitmap = null,
                        isOfficeLoading = false,
                    )
                }
            } finally {
                if (!adopted) preview?.bitmap?.recycle()
            }
        }
    }

    private fun stripAllMetadata() {
        val uri = selectedUris.firstOrNull() ?: return
        val generation = selectionGeneration
        val hash = primarySourceHash ?: return
        if (isExecuting || !isSourceReady || restoreReviewRequired) return
        val exportName = "${primaryDocName.removeSuffix(".pdf")}_sanitized.pdf"
        isExecuting = true
        uiState = uiState.copy(isExecuting = true)
        launchTransient {
            try {
                PdfQuickExportStage.generateOwnedResult(
                    activity.cacheDir,
                    generate = { output ->
                        PdfExecutionSource.open(activity, uri, hash).use { source ->
                            metadataManager.removeMetadata(activity, source.uri, output)
                        }
                    },
                    successful = { it.isSuccess },
                ) { _, complete, file, handoff ->
                    val legacyBytes =
                        if (complete && onSaveFileFromDiskRequest == null) PdfQuickExportStage.legacyBytes(file) else null
                    withContext(Dispatchers.Main) {
                        if (generation != selectionGeneration || selectedUris.firstOrNull() != uri || activeMode != QuickMode.METADATA) return@withContext
                        if (!complete) {
                            Toast.makeText(activity, "Failed to remove PDF metadata", Toast.LENGTH_SHORT).show()
                            return@withContext
                        }
                        val diskSave = onSaveFileFromDiskRequest
                        if (diskSave != null) {
                            diskSave(file, exportName); handoff.claim()
                        } else onSaveFileRequest(requireNotNull(legacyBytes), exportName)
                        markExportPending()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation == selectionGeneration && selectedUris.firstOrNull() == uri && activeMode == QuickMode.METADATA) {
                        Toast.makeText(activity, "Metadata export failed: ${error.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (generation == selectionGeneration) {
                        isExecuting = false
                        uiState = uiState.copy(isExecuting = false)
                    }
                }
            }
        }
    }

    private fun executeCanvasSignExport() {
        val uri = selectedUris.firstOrNull() ?: return
        val hash = primarySourceHash ?: return
        if (!isSourceReady || restoreReviewRequired) return
        val placements = attachedSignCanvas?.getAllPlacements().orEmpty()
        if (placements.isEmpty()) {
            Toast.makeText(activity, "Please place at least one signature on the document", Toast.LENGTH_SHORT).show()
            return
        }
        if (isExecuting) return
        isExecuting = true
        uiState = uiState.copy(isExecuting = true)
        val generation = selectionGeneration
        val base = primaryDocName.removeSuffix(".pdf")
        activeJob = launchTransient(ExecutionGeneration(generation)) {
            try {
                PdfQuickExportStage.generateOwnedResult(
                    activity.cacheDir,
                    generate = { output ->
                        val result = PdfExecutionSource.open(activity, uri, hash).use { source ->
                            pdfSigner.signPdfWithItems(source.uri, output, placements)
                        }
                        withContext(Dispatchers.Main) {
                            if (generation != selectionGeneration) return@withContext
                            if (result.success) uiState = uiState.copy(showSignCanvasOverlay = false)
                            else Toast.makeText(activity, "Export failed: ${result.errorMessage}", Toast.LENGTH_LONG)
                                .show()
                        }
                        result.success
                    },
                    successful = { it },
                ) { _, success, file, handoff -> finishDiskExecution(success, file, "${base}_signed.pdf", handoff) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration) return@withContext
                    isExecuting = false
                    uiState = uiState.copy(isExecuting = false)
                    Toast.makeText(activity, "Export error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun executeActiveOperation(
        rasterConfirmed: Boolean = false,
        xlsxPrintLayout: Boolean? = null,
        previewCompression: Boolean = false,
        htmlNetworkDecided: Boolean = false,
        htmlAllowNetworkOverride: Boolean? = null,
    ) {
        if (previewCompression && activeMode != QuickMode.COMPRESS) return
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
        if (activeMode == QuickMode.MERGE && uiState.mergeMode == MergeArrangementMode.PAGES &&
            (mergePageReadySources != selectedUris.toList() || uiState.mergePageItems.isEmpty())
        ) {
            Toast.makeText(activity, "Complete page list required for page-by-page merge", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeMode == QuickMode.MERGE && uiState.mergeMode == MergeArrangementMode.PAGES &&
            !applyCustomMergeOrderText()
        ) return
        if (activeMode == QuickMode.DOC_TO_PDF && OfficeSourceFormat.fromName(primaryDocName) == OfficeSourceFormat.XLSX && xlsxPrintLayout == null) {
            val generation = selectionGeneration
            val source = selectedUris.firstOrNull()
            showVfChoiceDialog(
                activity = activity,
                title = "Spreadsheet PDF layout",
                message = "Both modes preserve embedded images and logos. Full worksheet keeps wide columns and all stored cells. Saved print layout matches the workbook's paper size, margins, images and scaling where supported; cells outside the saved print area are omitted.",
                options = listOf(
                    VfDialogOption(
                        title = "Full worksheet",
                        subtitle = "Keep wide columns, images and every stored cell",
                        onClick = {
                            if (generation == selectionGeneration && activeMode == QuickMode.DOC_TO_PDF && selectedUris.firstOrNull() == source) {
                                executeActiveOperation(xlsxPrintLayout = false)
                            }
                        },
                    ),
                    VfDialogOption(
                        title = "Saved print layout",
                        subtitle = "Match workbook paper, margins, images & scaling",
                        onClick = {
                            if (generation == selectionGeneration && activeMode == QuickMode.DOC_TO_PDF && selectedUris.firstOrNull() == source) {
                                executeActiveOperation(xlsxPrintLayout = true)
                            }
                        },
                    ),
                ),
            )
            return
        }
        if (activeMode == QuickMode.COMPRESS && uiState.compressImageOnly && !rasterConfirmed) {
            val generation = selectionGeneration
            val source = selectedUris.firstOrNull()
            showVfConfirmDialog(
                activity = activity,
                title = if (previewCompression) activity.getString(R.string.vf_pdf_compare_raster) else "Create an image-only PDF?",
                message = "Every page will be rendered to a JPEG at the selected quality. Searchable text, vectors, forms, links, attachments, and signatures will not be preserved.",
                confirmLabel = if (previewCompression) activity.getString(R.string.vf_pdf_preview) else "Create image-only PDF",
                cancelLabel = "Cancel",
                isDestructive = true,
                onConfirm = {
                    if (generation == selectionGeneration && activeMode == QuickMode.COMPRESS && selectedUris.firstOrNull() == source && uiState.compressImageOnly) {
                        executeActiveOperation(rasterConfirmed = true, previewCompression = previewCompression)
                    }
                },
            )
            return
        }
        if (activeMode == QuickMode.HTML_TO_PDF && !htmlNetworkDecided) {
            withHtmlNetworkDecision { allow ->
                executeActiveOperation(
                    rasterConfirmed = rasterConfirmed,
                    xlsxPrintLayout = xlsxPrintLayout,
                    previewCompression = previewCompression,
                    htmlNetworkDecided = true,
                    htmlAllowNetworkOverride = allow,
                )
            }
            return
        }
        if (activeMode == QuickMode.SIGN && attachedSignCanvas?.getAllPlacements().orEmpty().isEmpty() &&
            uiState.signPageTarget == SignPageTarget.CUSTOM && (uiState.signCustomPageText.toIntOrNull()
                ?: 0) !in 1..primaryDocPages
        ) {
            Toast.makeText(activity, "Enter a valid signature page number", Toast.LENGTH_SHORT).show()
            return
        }

        val generation = selectionGeneration
        val operationBase = primaryDocName.removeSuffix(".pdf")
        val expectedSourceHash = primarySourceHash
        var recycledBitmap: Bitmap? = null
        val request = try {
            when (activeMode) {
                QuickMode.MERGE -> QuickPdfRequest.Merge(
                    selectedUris.toList(),
                    if (uiState.mergeMode == MergeArrangementMode.PAGES) uiState.mergePageItems.toList() else null,
                    mergeInspectedSources.toList(),
                )

                QuickMode.SPLIT -> {
                    val uri = selectedUris.first()
                    when (uiState.splitMode) {
                        SplitMode.ALL -> QuickPdfRequest.SplitAll(uri, primaryDocPages)
                        SplitMode.SELECTED -> {
                            val pages = uiState.splitSelectedPages.sorted()
                            require(pages.isNotEmpty()) { "Select at least one page to split" }
                            QuickPdfRequest.SplitSelected(uri, pages)
                        }

                        SplitMode.RANGES -> {
                            val ranges = PdfSplitRangeParser.parse(uiState.splitRangesText, primaryDocPages)
                            require(ranges.isNotEmpty()) { "Enter valid page ranges (e.g. 1-2, 3-5)" }
                            QuickPdfRequest.SplitRanges(uri, ranges)
                        }
                    }
                }

                QuickMode.DELETE -> {
                    require(uiState.validDeletion) { "Select pages to delete and keep at least one page" }
                    QuickPdfRequest.Delete(selectedUris.first(), uiState.deletedPages.toSet())
                }

                QuickMode.ROTATE -> {
                    require(uiState.validRotation) { activity.getString(R.string.vf_pdf_rotate_select_pages) }
                    QuickPdfRequest.Rotate(
                        selectedUris.first(),
                        uiState.rotateSelectedPages.toSet(),
                        uiState.rotateAngle
                    )
                }

                QuickMode.REORDER -> {
                    val order = currentPageOrder()
                    require(order.isNotEmpty()) { "Enter valid, unique page numbers or ranges before exporting" }
                    uiState = uiState.copy(pageOrder = order)
                    QuickPdfRequest.Reorder(selectedUris.first(), order)
                }

                QuickMode.IMAGE_TO_PDF -> QuickPdfRequest.Images(
                    uris = selectedUris.toList(),
                    pageSize = uiState.imageToPdfPageSize,
                    quality = uiState.imageToPdfQuality,
                    dpi = uiState.imageToPdfDpi,
                    previewedHashes = previewedImages.toMap(),
                )

                QuickMode.COMPRESS -> {
                    val rawTarget = uiState.compressTargetMbText.trim()
                    val targetBytes = if (!uiState.compressImageOnly && rawTarget.isNotEmpty()) {
                        val mb = rawTarget.toDoubleOrNull()
                        require(mb != null && mb.isFinite() && mb > 0.0) { "Enter a valid positive target size in MB" }
                        val bytes = mb * 1024.0 * 1024.0
                        require(bytes >= 1.0 && bytes < Long.MAX_VALUE.toDouble()) {
                            activity.getString(R.string.vf_pdf_target_size_invalid)
                        }
                        bytes.toLong()
                    } else null
                    QuickPdfRequest.Compress(
                        uri = selectedUris.first(),
                        quality = uiState.compressQuality.roundToInt(),
                        raster = uiState.compressImageOnly && rasterConfirmed,
                        targetSizeBytes = targetBytes,
                    )
                }

                QuickMode.LOCK -> {
                    require(uiState.lockPassword.isNotEmpty()) { "Enter an encryption password" }
                    QuickPdfRequest.Lock(
                        selectedUris.first(),
                        PdfSecurityOptions(
                            password = uiState.lockPassword,
                            allowPrinting = uiState.lockAllowPrint,
                            allowCopying = uiState.lockAllowCopy,
                            allowModifying = uiState.lockAllowModify,
                            allowFillForms = uiState.lockAllowFillForms,
                            allowAnnotations = uiState.lockAllowAnnotate,
                            keyLength = uiState.lockKeyLength,
                            ownerPasswordOverride = uiState.lockOwnerPassword.takeIf { it.isNotEmpty() },
                        ),
                    )
                }

                QuickMode.METADATA -> QuickPdfRequest.Metadata(
                    uri = selectedUris.first(),
                    metadata = EditableMetadata(
                        title = uiState.metaTitle,
                        author = uiState.metaAuthor,
                        subject = uiState.metaSubject,
                        keywords = uiState.metaKeywords,
                        creator = uiState.metaCreator,
                        producer = uiState.metaProducer,
                    ),
                )

                QuickMode.SIGN -> {
                    val items = attachedSignCanvas?.getAllPlacements().orEmpty()
                    if (items.isNotEmpty()) QuickPdfRequest.SignCanvas(selectedUris.first(), items)
                    else {
                        val bmp = requireNotNull(
                            attachedSignPad?.getSignatureBitmap(
                                uiState.signColor,
                                (uiState.signOpacity / 100f).coerceIn(0.1f, 1f)
                            )
                        ) {
                            "Draw a signature first"
                        }
                        recycledBitmap = bmp
                        val last = (primaryDocPages - 1).coerceAtLeast(0)
                        val pages = when (uiState.signPageTarget) {
                            SignPageTarget.FIRST -> listOf(0)
                            SignPageTarget.ALL -> (0..last).toList()
                            SignPageTarget.CUSTOM -> listOf(requireNotNull(uiState.signCustomPageText.toIntOrNull()) - 1)
                            SignPageTarget.LAST -> listOf(last)
                        }
                        QuickPdfRequest.SignRelative(
                            selectedUris.first(),
                            bmp,
                            pages,
                            (uiState.signPosXPercent / 100f).coerceIn(0f, 1f),
                            (uiState.signPosYPercent / 100f).coerceIn(0f, 1f),
                            uiState.signScalePercent / 100f,
                        )
                    }
                }

                QuickMode.HTML_TO_PDF -> htmlRequest(htmlAllowNetworkOverride ?: uiState.htmlAllowNetwork)
                QuickMode.DOC_TO_PDF -> QuickPdfRequest.Office(
                    selectedUris.first(),
                    primaryDocName,
                    requireNotNull(officePreviewIdentity) { "Inspect the Office document again before converting" },
                    xlsxPrintLayout == true,
                )

                QuickMode.PDF_TO_IMAGE -> {
                    val selectedPages = if (uiState.pdfToImagePageScope == PdfToImagePageScope.ALL) {
                        null
                    } else {
                        val fromText = if (uiState.pdfToImagePageRangesText.isNotBlank()) {
                            val parsed = PdfPageSequenceParser.parse(uiState.pdfToImagePageRangesText, primaryDocPages)
                            require(parsed.isNotEmpty()) { "Enter valid unique page numbers or ranges within 1–$primaryDocPages" }
                            parsed
                        } else {
                            uiState.pdfToImageSelectedPages.sorted()
                        }
                        require(fromText.isNotEmpty()) { "Select at least one page to export" }
                        fromText
                    }
                    val edgeLimit = PdfImageRasterBudget.maxEdge(uiState.pdfToImageFormat)
                    val sizeSpec = when (uiState.pdfToImageSizeMode) {
                        PdfToImageSizeMode.ORIGINAL -> PdfImageOutputSize.Original
                        PdfToImageSizeMode.SCALE_PERCENT -> PdfImageOutputSize.ScalePercent(uiState.pdfToImageScalePercent)
                        PdfToImageSizeMode.MAX_EDGE_PX -> {
                            val edge = uiState.pdfToImageMaxEdgeText.trim().toIntOrNull()
                            require(edge != null && edge in 64..edgeLimit) {
                                "Enter a max edge between 64 and $edgeLimit px"
                            }
                            PdfImageOutputSize.MaxEdgePx(edge)
                        }

                        PdfToImageSizeMode.CUSTOM_PX -> {
                            val w = uiState.pdfToImageWidthText.trim().toIntOrNull()
                            val h = uiState.pdfToImageHeightText.trim().toIntOrNull()
                            require(w != null && h != null && w in 16..edgeLimit && h in 16..edgeLimit) {
                                "Enter width and height between 16 and $edgeLimit px"
                            }
                            PdfImageOutputSize.CustomPx(w, h, uiState.pdfToImageKeepAspect)
                        }
                    }
                    if (uiState.pageBoxesPt.isNotEmpty()) {
                        PdfImageRasterBudget.validateAllSelectedPages(
                            pageBoxesPt = uiState.pageBoxesPt,
                            selectedPages = selectedPages,
                            dpi = uiState.pdfToImageDpi,
                            outputSize = sizeSpec,
                            fileFormat = uiState.pdfToImageFormat,
                        ).getOrThrow()
                    } else if (uiState.firstPageWidthPt > 0f && uiState.firstPageHeightPt > 0f) {
                        PdfImageRasterBudget.resolveDimensions(
                            uiState.firstPageWidthPt, uiState.firstPageHeightPt, uiState.pdfToImageDpi,
                            sizeSpec, uiState.pdfToImageFormat,
                        )
                    }
                    QuickPdfRequest.PdfImages(
                        uri = selectedUris.first(),
                        expectedPages = primaryDocPages,
                        format = uiState.pdfToImageFormat,
                        dpi = uiState.pdfToImageDpi,
                        pageNumbers = selectedPages,
                        outputSize = sizeSpec,
                        pageBoxesPt = uiState.pageBoxesPt,
                        saveIndividually = uiState.pdfToImagePackaging == PdfToImagePackaging.INDIVIDUAL_IMAGES,
                    )
                }

                else -> error("Unsupported quick export mode")
            }
        } catch (e: Exception) {
            recycledBitmap?.recycle()
            Toast.makeText(activity, e.message ?: "Invalid export request", Toast.LENGTH_SHORT).show()
            return
        }

        if (previewCompression) {
            if (request is QuickPdfRequest.Compress && expectedSourceHash != null) {
                pagePreviews.showCompression(quickExecutor, request, expectedSourceHash)
            } else {
                Toast.makeText(activity, R.string.vf_pdf_preview_unavailable, Toast.LENGTH_SHORT).show()
            }
            return
        }

        isExecuting = true
        uiState = uiState.copy(isExecuting = true)
        activeJob = launchTransient(ExecutionGeneration(generation)) {
            try {
                quickExecutor.execute(
                    request = request,
                    displayStem = operationBase,
                    expectedSourceHash = expectedSourceHash,
                    onIndividualImagesSaved = { savedCount, totalCount, folderLabel ->
                        withContext(Dispatchers.Main) {
                            if (generation != selectionGeneration) return@withContext
                            isExecuting = false
                            isSaved = savedCount == totalCount
                            uiState = uiState.copy(isExecuting = false)
                            Toast.makeText(
                                activity,
                                activity.getString(
                                    R.string.vf_pdf_to_img_saved_toast,
                                    savedCount,
                                    totalCount,
                                    folderLabel
                                ),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                ) { success, file, name, handoff ->
                    finishDiskExecution(
                        success,
                        file,
                        name,
                        handoff,
                        (request as? QuickPdfRequest.Html)?.document?.markup
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation != selectionGeneration) return@withContext
                    isExecuting = false
                    uiState = uiState.copy(isExecuting = false)
                    Toast.makeText(activity, "Operation failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.also { job -> job.invokeOnCompletion { recycledBitmap?.recycle() } }
    }

    private fun openFillFormEditor() {
        val uri = selectedUris.firstOrNull() ?: return
        if (isExecuting || !isSourceReady || restoreReviewRequired) return
        val hash = primarySourceHash ?: return
        val generation = selectionGeneration
        isExecuting = true
        uiState = uiState.copy(isExecuting = true)
        activeJob = launchTransient {
            val analysis = try {
                PdfExecutionSource.open(activity, uri, hash).use { pdfFormFiller.analyzeForm(activity, it.uri) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation == selectionGeneration && selectedUris.firstOrNull() == uri) {
                        isExecuting = false
                        uiState = uiState.copy(isExecuting = false)
                        rejectRestoredDraft()
                    }
                }
                return@launchTransient
            }
            withContext(Dispatchers.Main) {
                if (generation != selectionGeneration || selectedUris.firstOrNull() != uri) return@withContext
                isExecuting = false
                uiState = uiState.copy(isExecuting = false)
                when {
                    analysis.errorMessage != null -> Toast.makeText(activity, analysis.errorMessage, Toast.LENGTH_LONG)
                        .show()

                    !analysis.hasForm || analysis.fields.isEmpty() -> Toast.makeText(
                        activity,
                        "This PDF has no editable AcroForm fields.",
                        Toast.LENGTH_LONG
                    ).show()

                    analysis.fillableFields == 0 -> Toast.makeText(
                        activity,
                        "This PDF contains no editable form fields.",
                        Toast.LENGTH_LONG
                    ).show()

                    else -> showAcroFormEditor(uri, generation, hash, analysis.fields)
                }
            }
        }
    }

    private fun showAcroFormEditor(
        uri: Uri,
        generation: Long,
        hash: String,
        fields: List<com.veilframe.app.pdf.operations.FormField>,
    ) {
        formEditor.show(
            fields,
            isCurrent = { generation == selectionGeneration && selectedUris.firstOrNull() == uri }) { values, shouldFlatten, closeEditor ->
            if (isExecuting) return@show
            isExecuting = true
            uiState = uiState.copy(isExecuting = true)
            val outputName = "${primaryDocName.substringBeforeLast('.', primaryDocName)}_filled.pdf"
            activeJob = launchTransient {
                try {
                    PdfQuickExportStage.generateOwnedResult(
                        activity.cacheDir,
                        generate = { output ->
                            PdfExecutionSource.open(activity, uri, hash)
                                .use { pdfFormFiller.fillFormToStream(activity, it.uri, output, values, shouldFlatten) }
                        },
                        successful = { it.success },
                    ) { result, complete, file, handoff ->
                        val legacyBytes =
                            if (complete && onSaveFileFromDiskRequest == null) PdfQuickExportStage.legacyBytes(file) else null
                        withContext(Dispatchers.Main) {
                            if (generation != selectionGeneration || selectedUris.firstOrNull() != uri || activeMode != QuickMode.FILL_FORMS) return@withContext
                            isExecuting = false
                            uiState = uiState.copy(isExecuting = false)
                            if (!complete) {
                                Toast.makeText(
                                    activity,
                                    result.errorMessage ?: "Unable to fill this PDF form",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@withContext
                            }
                            val diskSave = onSaveFileFromDiskRequest
                            if (diskSave != null) {
                                diskSave(file, outputName); handoff.claim()
                            } else onSaveFileRequest(requireNotNull(legacyBytes), outputName)
                            markExportPending()
                            closeEditor()
                            Toast.makeText(activity, "${result.fieldsUpdated} field(s) filled", Toast.LENGTH_SHORT)
                                .show()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    withContext(Dispatchers.Main) {
                        if (generation == selectionGeneration && selectedUris.firstOrNull() == uri && activeMode == QuickMode.FILL_FORMS) {
                            isExecuting = false
                            uiState = uiState.copy(isExecuting = false)
                            Toast.makeText(activity, "Form export failed: ${error.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private suspend fun finishDiskExecution(
        success: Boolean,
        file: File,
        fileName: String,
        handoff: PdfQuickExportStage.Handoff,
        html: String? = null,
    ) {
        val owner = requireNotNull(kotlin.coroutines.coroutineContext[ExecutionGeneration])
        val complete = success && file.isFile && file.length() > 0L
        val legacyBytes =
            if (complete && onSaveFileFromDiskRequest == null) PdfQuickExportStage.legacyBytes(file) else null
        withContext(Dispatchers.Main) {
            if (owner.value != selectionGeneration) return@withContext
            isExecuting = false
            uiState = uiState.copy(isExecuting = false)
            if (!complete) {
                Toast.makeText(activity, "Operation completed with errors or empty output", Toast.LENGTH_LONG).show()
            } else {
                val diskSave = onSaveFileFromDiskRequest
                if (diskSave != null) {
                    diskSave(file, fileName); handoff.claim()
                } else onSaveFileRequest(requireNotNull(legacyBytes), fileName)
                markExportPending(html)
            }
        }
    }

    private fun queryDocumentName(uri: Uri): String {
        var name = "document.pdf"
        try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx != -1 && cursor.moveToFirst()) name = cursor.getString(idx) ?: name
                }
        } catch (_: Exception) {
        }
        return name
    }

    companion object {
        private const val TAG = "VeilFrame.PdfQuickTool"
        val DOC_MIME_TYPES = arrayOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "text/plain",
        )

        fun parsePageSequence(input: String, totalPages: Int = 0): List<Int> =
            PdfPageSequenceParser.parse(input, totalPages)
    }
}
