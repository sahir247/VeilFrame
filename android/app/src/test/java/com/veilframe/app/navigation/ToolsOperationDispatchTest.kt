package com.veilframe.app.navigation

import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.pdf.operations.DocumentExportPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsOperationDispatchTest {

    @Test
    fun `every pdfOperationId in ToolOperationRegistry maps to a direct non-hub target`() {
        assertTrue(ToolOperationRegistry.pdfOperations.size >= 24)
        for (op in ToolOperationRegistry.pdfOperations) {
            val pdfId = op.pdfOperationId
            assertNotNull("PDF operation ${op.id} must declare pdfOperationId", pdfId)
            val resolved = ToolOperationDispatcher.resolve(op)
            assertTrue(
                "PDF operation ${op.id} ($pdfId) must resolve directly, not back to PDF_STUDIO hub, got $resolved",
                resolved !is ToolDispatchTarget.Workspace || resolved.route != WorkspaceRoute.PDF_STUDIO,
            )
        }
    }

    @Test
    fun `nested utility shortcuts route to their owning studios`() {
        val redact = ToolOperationRegistry.allOperations.single { it.id == "image_redact_pii" }
        val stripGps = ToolOperationRegistry.allOperations.single { it.id == "image_strip_gps" }
        val toWord = ToolOperationRegistry.allOperations.single { it.id == "pdf_to_word" }
        val toExcel = ToolOperationRegistry.allOperations.single { it.id == "pdf_to_excel" }
        val fillForms = ToolOperationRegistry.allOperations.single { it.id == "pdf_fill_forms" }

        assertEquals(ToolDispatchTarget.Workspace(WorkspaceRoute.IMAGE_STUDIO), ToolOperationDispatcher.resolve(redact))
        assertEquals(ToolDispatchTarget.Workspace(WorkspaceRoute.IMAGE_CLEANER), ToolOperationDispatcher.resolve(stripGps))
        assertEquals(ToolDispatchTarget.PdfExtractText(DocumentExportPreset.WORD), ToolOperationDispatcher.resolve(toWord))
        assertEquals(ToolDispatchTarget.PdfExtractText(DocumentExportPreset.EXCEL), ToolOperationDispatcher.resolve(toExcel))
        assertEquals(ToolDispatchTarget.PdfQuick(PdfQuickToolController.QuickMode.FILL_FORMS), ToolOperationDispatcher.resolve(fillForms))
    }

    @Test
    fun `every top-level route resolves cleanly`() {
        for (op in ToolOperationRegistry.topLevelOperations) {
            assertEquals(
                ToolDispatchTarget.Workspace(op.destinationRoute),
                ToolOperationDispatcher.resolve(op),
            )
        }
    }
}
