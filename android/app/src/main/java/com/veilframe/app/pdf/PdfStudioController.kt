package com.veilframe.app.pdf

import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.platform.ComposeView
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.ui.compose.pdf.PdfStudioComposeScreen
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme

/**
 * Controller mounting the Compose M3 Expressive PDF Studio Hub (`ToolOperationRegistry` source of truth).
 */
class PdfStudioController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val onOpenMerge: () -> Unit,
    private val onOpenSplit: () -> Unit,
    private val onOpenReorder: () -> Unit,
    private val onOpenRotate: () -> Unit,
    private val onOpenDelete: () -> Unit,
    private val onOpenExtractPages: () -> Unit,
    private val onOpenCompress: () -> Unit,
    private val onOpenPdfToImage: () -> Unit,
    private val onOpenImageToPdf: () -> Unit,
    private val onOpenExtractText: () -> Unit,
    private val onOpenToExcel: () -> Unit = onOpenExtractText,
    private val onOpenToWord: () -> Unit = onOpenExtractText,
    private val onOpenImageSearchablePdf: () -> Unit = onOpenExtractText,
    private val onOpenHtmlToPdf: () -> Unit,
    private val onOpenDocToPdf: () -> Unit,
    private val onOpenLock: () -> Unit,
    private val onOpenUnlock: () -> Unit,
    private val onOpenWatermark: () -> Unit,
    private val onOpenSign: () -> Unit,
    private val onOpenFlatten: () -> Unit,
    private val onOpenMetadata: () -> Unit,
    private val onOpenImposition: () -> Unit,
    private val onOpenFillForms: () -> Unit,
    private val onOpenSignatureValidator: () -> Unit,
    private val onNavigateBack: () -> Unit,
) : ToolWorkStateContract {

    override fun hasPickedMedia(): Boolean = false
    override fun hasUnsavedWork(): Boolean = false
    override val isProcessing: Boolean get() = false
    override fun discardAndReleaseAllResources() {}

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfStudioComposeScreen(
                    onBack = onNavigateBack,
                    onOpenOperation = ::dispatchOperation,
                )
            }
        }
    }

    private fun dispatchOperation(pdfOpId: String) {
        when (pdfOpId) {
            "merge" -> onOpenMerge()
            "split" -> onOpenSplit()
            "reorder" -> onOpenReorder()
            "rotate" -> onOpenRotate()
            "delete" -> onOpenDelete()
            "extract_pages" -> onOpenExtractPages()
            "compress" -> onOpenCompress()
            "pdf_to_image" -> onOpenPdfToImage()
            "image_to_pdf" -> onOpenImageToPdf()
            "extract_text" -> onOpenExtractText()
            "to_excel" -> onOpenToExcel()
            "to_word" -> onOpenToWord()
            "image_searchable_pdf" -> onOpenImageSearchablePdf()
            "html_to_pdf" -> onOpenHtmlToPdf()
            "doc_to_pdf" -> onOpenDocToPdf()
            "lock" -> onOpenLock()
            "unlock" -> onOpenUnlock()
            "watermark" -> onOpenWatermark()
            "sign" -> onOpenSign()
            "flatten" -> onOpenFlatten()
            "metadata" -> onOpenMetadata()
            "imposition" -> onOpenImposition()
            "fill_forms" -> onOpenFillForms()
            "signature_validator" -> onOpenSignatureValidator()
        }
    }
}
