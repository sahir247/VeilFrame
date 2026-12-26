package com.veilframe.app.navigation

import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.pdf.operations.DocumentExportPreset

/**
 * Exhaustive, testable dispatch target derived from [ToolOperationRegistry].
 * Ensures every nested PDF operation and utility shortcut routes directly to its exact screen
 * without silently dumping users onto the hub.
 */
sealed interface ToolDispatchTarget {
    data class Workspace(val route: WorkspaceRoute) : ToolDispatchTarget
    data class PdfQuick(val mode: PdfQuickToolController.QuickMode) : ToolDispatchTarget
    data class PdfExtractText(val preset: DocumentExportPreset) : ToolDispatchTarget
    data object PdfExtractPages : ToolDispatchTarget
    data object PdfWatermark : ToolDispatchTarget
    data object PdfFlatten : ToolDispatchTarget
    data object PdfImposition : ToolDispatchTarget
    data object PdfUnlock : ToolDispatchTarget
    data object PdfSignature : ToolDispatchTarget
}

object ToolOperationDispatcher {

    fun resolve(operation: ToolOperation): ToolDispatchTarget {
        val pdfOpId = operation.pdfOperationId
        if (pdfOpId != null) {
            return resolvePdfOperation(pdfOpId)
                ?: throw IllegalStateException("Unhandled pdfOperationId: $pdfOpId")
        }
        return when (operation.id) {
            "image_redact_pii" -> ToolDispatchTarget.Workspace(WorkspaceRoute.IMAGE_STUDIO)
            "image_strip_gps" -> ToolDispatchTarget.Workspace(WorkspaceRoute.IMAGE_CLEANER)
            else -> ToolDispatchTarget.Workspace(operation.destinationRoute)
        }
    }

    fun resolvePdfOperation(pdfOpId: String): ToolDispatchTarget? = when (pdfOpId) {
        "merge" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.MERGE)
        "split" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.SPLIT)
        "reorder" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.REORDER)
        "rotate" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.ROTATE)
        "delete" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.DELETE)
        "extract_pages" -> ToolDispatchTarget.PdfExtractPages
        "compress" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.COMPRESS)
        "pdf_to_image" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.PDF_TO_IMAGE)
        "image_to_pdf" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.IMAGE_TO_PDF)
        "extract_text" -> ToolDispatchTarget.PdfExtractText(DocumentExportPreset.TEXT_AND_OCR)
        "to_excel" -> ToolDispatchTarget.PdfExtractText(DocumentExportPreset.EXCEL)
        "to_word" -> ToolDispatchTarget.PdfExtractText(DocumentExportPreset.WORD)
        "image_searchable_pdf" -> ToolDispatchTarget.PdfExtractText(DocumentExportPreset.SEARCHABLE_PDF)
        "html_to_pdf" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.HTML_TO_PDF)
        "doc_to_pdf" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.DOC_TO_PDF)
        "lock" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.LOCK)
        "unlock" -> ToolDispatchTarget.PdfUnlock
        "watermark" -> ToolDispatchTarget.PdfWatermark
        "sign" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.SIGN)
        "flatten" -> ToolDispatchTarget.PdfFlatten
        "metadata" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.METADATA)
        "imposition" -> ToolDispatchTarget.PdfImposition
        "fill_forms" -> ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.FILL_FORMS)
        "signature_validator" -> ToolDispatchTarget.PdfSignature
        else -> null
    }
}
