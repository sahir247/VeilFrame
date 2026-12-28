package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.veilframe.app.html.HtmlDocument
import com.veilframe.app.media.metadata.ImageDpiMetadata
import com.veilframe.app.pdf.PdfQuickToolController.QuickMode
import com.veilframe.app.pdf.operations.ImageFormat
import com.veilframe.app.pdf.operations.MergePageItem
import com.veilframe.app.pdf.operations.PageSize
import com.veilframe.app.pdf.operations.RotationAngle

enum class HtmlSetupReason { OPEN, MANAGE }
enum class MergeArrangementMode { FILES, PAGES }
enum class SplitMode { ALL, SELECTED, RANGES }
enum class ReorderMode { VISUAL, MANUAL }
enum class SignPageTarget { FIRST, LAST, ALL, CUSTOM }
enum class PdfToImagePageScope { ALL, MANUAL }
enum class PdfToImagePackaging { ZIP_ARCHIVE, INDIVIDUAL_IMAGES }
enum class PdfToImageSizeMode { ORIGINAL, SCALE_PERCENT, MAX_EDGE_PX, CUSTOM_PX }

data class PdfQuickToolMergeFileUi(
    val id: String,
    val uri: Uri,
    val displayName: String,
    val isImage: Boolean,
)

data class PdfQuickToolUiState(
    val mode: QuickMode = QuickMode.MERGE,
    val hasSources: Boolean = false,
    val primaryDocName: String = "",
    val primaryDocMeta: String = "",
    val primaryPdfUri: Uri? = null,
    val totalPages: Int = 1,
    val firstPageWidthPt: Float = 0f,
    val firstPageHeightPt: Float = 0f,
    val pageBoxesPt: List<Pair<Float, Float>> = emptyList(),
    val isSourceReady: Boolean = false,
    val isExecuting: Boolean = false,
    val executeLabel: String = QuickMode.MERGE.buttonText,
    val restoreReviewWarning: Boolean = false,

    // Merge / Image-to-PDF
    val mergeMode: MergeArrangementMode = MergeArrangementMode.FILES,
    val fileNamesReady: Boolean = false,
    val mergeFiles: List<PdfQuickToolMergeFileUi> = emptyList(),
    val mergePageItems: List<MergePageItem> = emptyList(),
    val customMergeOrderText: String = "",
    val isMergePagesReady: Boolean = false,
    val imageToPdfPageSize: PageSize = PageSize.A4,
    val imageToPdfQuality: Int = 85,
    val imageToPdfDpi: Int = ImageDpiMetadata.DEFAULT_PDF_DPI,

    // Split
    val splitMode: SplitMode = SplitMode.ALL,
    val splitRangesText: String = "",
    val splitSelectedPages: Set<Int> = emptySet(),

    // Compress (default to structure-preserving per PdfCompressor & Acrobat Mobile.optimize)
    val compressImageOnly: Boolean = false,
    val compressQuality: Float = 65f,
    val compressTargetMbText: String = "",

    // PDF to Image
    val pdfToImageFormat: ImageFormat = ImageFormat.WEBP,
    val pdfToImageDpi: Int = ImageDpiMetadata.DEFAULT_PDF_DPI,
    val pdfToImagePageScope: PdfToImagePageScope = PdfToImagePageScope.ALL,
    val pdfToImagePageRangesText: String = "",
    val pdfToImageSelectedPages: Set<Int> = emptySet(),
    val pdfToImagePackaging: PdfToImagePackaging = PdfToImagePackaging.ZIP_ARCHIVE,
    val pdfToImageSizeMode: PdfToImageSizeMode = PdfToImageSizeMode.ORIGINAL,
    val pdfToImageScalePercent: Int = 100,
    val pdfToImageMaxEdgeText: String = "2048",
    val pdfToImageWidthText: String = "",
    val pdfToImageHeightText: String = "",
    val pdfToImageKeepAspect: Boolean = true,

    // Rotate / Reorder / Delete
    val rotateAngle: RotationAngle = RotationAngle.ROTATE_90,
    val rotateSelectedPages: Set<Int> = emptySet(),
    val deletedPages: Set<Int> = emptySet(),
    val pageOrder: List<Int> = emptyList(),
    val reorderMode: ReorderMode = ReorderMode.VISUAL,
    val manualOrderText: String = "",

    // Lock
    val lockPassword: String = "",
    val lockOwnerPassword: String = "",
    val lockAllowPrint: Boolean = true,
    val lockAllowCopy: Boolean = false,
    val lockAllowFillForms: Boolean = false,
    val lockAllowModify: Boolean = false,
    val lockAllowAnnotate: Boolean = false,
    val lockKeyLength: Int = 256,

    // Metadata
    val metaTitle: String = "",
    val metaAuthor: String = "",
    val metaSubject: String = "",
    val metaKeywords: String = "",
    val metaCreator: String = "",
    val metaProducer: String = "",
    val metaDocInfoSummary: String = "",

    // HTML / Office
    val htmlInput: String = "",
    val htmlFile: HtmlDocument? = null,
    val htmlLoading: Boolean = false,
    val htmlSetup: HtmlSetupReason? = null,
    val htmlNetworkDecided: Boolean = false,
    val htmlLetter: Boolean = false,
    val htmlLandscape: Boolean = false,
    val htmlAllowScripts: Boolean = true,
    val htmlAllowNetwork: Boolean = false,
    val officeSummary: String = "",
    val officePreviewText: String = "",
    val officePreviewBitmap: Bitmap? = null,
    val isOfficeLoading: Boolean = false,

    // Visual Signature
    val signColor: Int = Color.BLACK,
    val signOpacity: Float = 100f,
    val signStrokeDp: Float = 3.5f,
    val signScalePercent: Float = 100f,
    val signPosXPercent: Float = 70f,
    val signPosYPercent: Float = 10f,
    val signPageTarget: SignPageTarget = SignPageTarget.LAST,
    val signCustomPageText: String = "",
    val signPagePreview: Bitmap? = null,
    val signMiniPreview: Bitmap? = null,
    val isSignPreviewLoading: Boolean = false,
    val showSignCanvasOverlay: Boolean = false,
) {
    /** Drop source-specific edits before asynchronous inspection, even for a same-size replacement. */
    internal fun loadingDocument(uri: Uri) = PdfQuickToolUiState(
        mode = mode,
        hasSources = true,
        primaryDocName = "Reading name…",
        primaryDocMeta = "Reading document…",
        primaryPdfUri = uri,
        executeLabel = mode.buttonText,
    )

    internal val hasHtml: Boolean
        get() = !htmlLoading && htmlSetup == null && (htmlFile != null || htmlInput.isNotBlank())

    internal val htmlPageSizePt: Pair<Int, Int>
        get() {
            val (width, height) = if (htmlLetter) 612 to 792 else 595 to 842
            return if (htmlLandscape) height to width else width to height
        }

    internal fun currentHtml(): HtmlDocument {
        require(hasHtml) { "Choose an HTML file or enter markup." }
        return htmlFile ?: HtmlDocument(htmlInput, "html_document.html")
    }

    internal val validRotation: Boolean
        get() = rotateSelectedPages.isNotEmpty() && rotateSelectedPages.all { it in 1..totalPages }

    internal val validDeletion: Boolean
        get() = deletedPages.isNotEmpty() && deletedPages.size < totalPages &&
            deletedPages.all { it in 1..totalPages }
}

class PdfQuickToolCallbacks(
    val onBack: () -> Unit,
    val onReset: () -> Unit,
    val onPickSources: () -> Unit,
    val onAddMoreSources: () -> Unit,
    val onExecute: () -> Unit,
    val onPreviewPage: (Uri, Int) -> Unit,

    // Merge / Image-to-PDF
    val onMergeModeChange: (MergeArrangementMode) -> Unit,
    val onMoveFile: (Int, Int) -> Unit,
    val onRemoveFile: (Int) -> Unit,
    val onReverseFiles: () -> Unit,
    val onSortFilesByName: () -> Unit,
    val onClearFiles: () -> Unit,
    val onMoveMergePage: (Int, Int) -> Unit,
    val onCustomMergeOrderTextChange: (String) -> Unit,
    val onApplyCustomMergeOrder: () -> Unit,
    val onResetMergeOrder: () -> Unit,
    val onImageToPdfPageSizeChange: (PageSize) -> Unit = {},
    val onImageToPdfQualityChange: (Int) -> Unit = {},
    val onImageToPdfDpiChange: (Int) -> Unit = {},

    // Split
    val onSplitModeChange: (SplitMode) -> Unit,
    val onSplitRangesTextChange: (String) -> Unit,
    val onSplitTogglePage: (Int) -> Unit,
    val onSplitSelectPreset: (Set<Int>) -> Unit,
    val onSplitInvert: () -> Unit,

    // Compress
    val onCompareCompression: () -> Unit,
    val onCompressImageOnlyChange: (Boolean) -> Unit,
    val onCompressQualityChange: (Float) -> Unit,
    val onCompressTargetMbChange: (String) -> Unit,

    // PDF to Image
    val onPdfToImageFormatChange: (ImageFormat) -> Unit,
    val onPdfToImageDpiChange: (Int) -> Unit,
    val onPdfToImagePageScopeChange: (PdfToImagePageScope) -> Unit = {},
    val onPdfToImagePageRangesTextChange: (String) -> Unit = {},
    val onPdfToImageTogglePage: (Int) -> Unit = {},
    val onPdfToImageSelectPreset: (Set<Int>) -> Unit = {},
    val onPdfToImagePackagingChange: (PdfToImagePackaging) -> Unit = {},
    val onPdfToImageSizeModeChange: (PdfToImageSizeMode) -> Unit = {},
    val onPdfToImageScalePercentChange: (Int) -> Unit = {},
    val onPdfToImageMaxEdgeTextChange: (String) -> Unit = {},
    val onPdfToImageWidthTextChange: (String) -> Unit = {},
    val onPdfToImageHeightTextChange: (String) -> Unit = {},
    val onPdfToImageKeepAspectChange: (Boolean) -> Unit = {},

    // Rotate / Delete / Reorder
    val onRotateAngleChange: (RotationAngle) -> Unit,
    val onRotateTogglePage: (Int) -> Unit,
    val onRotateSelectPreset: (Set<Int>) -> Unit,
    val onDeleteTogglePage: (Int) -> Unit,
    val onDeleteSelectPreset: (Set<Int>) -> Unit,
    val onReorderModeChange: (ReorderMode) -> Unit,
    val onMovePageOrder: (Int, Int) -> Unit,
    val onManualOrderTextChange: (String) -> Unit,
    val onApplyManualOrder: () -> Unit,
    val onReversePageOrder: () -> Unit,
    val onResetPageOrder: () -> Unit,
    val onReorderPresetOdd: () -> Unit,
    val onReorderPresetEven: () -> Unit,

    // Lock
    val onLockPasswordChange: (String) -> Unit,
    val onLockOwnerPasswordChange: (String) -> Unit = {},
    val onLockAllowPrintChange: (Boolean) -> Unit,
    val onLockAllowCopyChange: (Boolean) -> Unit,
    val onLockAllowFillFormsChange: (Boolean) -> Unit,
    val onLockAllowModifyChange: (Boolean) -> Unit = {},
    val onLockAllowAnnotateChange: (Boolean) -> Unit,
    val onLockKeyLengthChange: (Int) -> Unit = {},

    // Metadata
    val onMetaTitleChange: (String) -> Unit,
    val onMetaAuthorChange: (String) -> Unit,
    val onMetaSubjectChange: (String) -> Unit,
    val onMetaKeywordsChange: (String) -> Unit,
    val onMetaCreatorChange: (String) -> Unit,
    val onMetaProducerChange: (String) -> Unit,
    val onStripAllMetadata: () -> Unit,

    // HTML
    val onHtmlInputChange: (String) -> Unit,
    val onPreviewHtml: () -> Unit,
    val onUseMarkup: () -> Unit,
    val onHtmlAssets: () -> Unit,
    val onHtmlSetupDone: (original: HtmlDocument, resolved: HtmlDocument?, network: Boolean?) -> Unit,
    val onHtmlPaper: (letter: Boolean, landscape: Boolean) -> Unit,
    val onHtmlScriptsChange: (Boolean) -> Unit = {},
    val onHtmlNetworkChange: (Boolean) -> Unit = {},

    // Sign
    val onSignColorPreset: (Int) -> Unit,
    val onPickCustomSignColor: () -> Unit,
    val onSignOpacityChange: (Float) -> Unit,
    val onSignStrokeDpChange: (Float) -> Unit,
    val onSignScaleChange: (Float) -> Unit,
    val onSignPositionChange: (Float, Float) -> Unit,
    val onSignPageTargetChange: (SignPageTarget) -> Unit,
    val onSignCustomPageTextChange: (String) -> Unit,
    val onClearSignaturePad: () -> Unit,
    val onSaveSignatureToLibrary: () -> Unit,
    val onOpenSignCanvasOverlay: () -> Unit,
    val onCloseSignCanvasOverlay: () -> Unit,
    val onSignCanvasPen: () -> Unit,
    val onSignCanvasCopy: () -> Unit,
    val onSignCanvasReuseSaved: () -> Unit,
    val onSignCanvasManageSaved: () -> Unit,
    val onSignCanvasExport: () -> Unit,
    val onSignPadReady: (com.veilframe.app.pdf.ui.SignaturePadView) -> Unit,
    val onSignCanvasReady: (com.veilframe.app.pdf.ui.PdfSignCanvasView) -> Unit,
)
