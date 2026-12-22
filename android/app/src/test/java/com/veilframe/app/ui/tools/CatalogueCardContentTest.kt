package com.veilframe.app.ui.tools

import com.veilframe.app.navigation.ToolOperationRegistry
import com.veilframe.app.navigation.WorkspaceRoute
import com.veilframe.app.ui.compose.pdf.PdfStudioSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueCardContentTest {
    @Test
    fun registryExposesCleanTitlesForImageBgAndQrTools() {
        val byId = ToolOperationRegistry.topLevelOperations.associateBy { it.destinationRoute }
        assertEquals("Image Studio", byId.getValue(WorkspaceRoute.IMAGE_STUDIO).title)
        assertEquals("BG Remover", byId.getValue(WorkspaceRoute.BACKGROUND_REMOVER).title)
        assertEquals("QR Code Studio", byId.getValue(WorkspaceRoute.QR_STUDIO).title)
        assertEquals("PDF Studio Hub", byId.getValue(WorkspaceRoute.PDF_STUDIO).title)
    }

    @Test
    fun pdfStudioSectionsCoverEveryRegisteredPdfOperationWithoutDuplicates() {
        val registryIds = ToolOperationRegistry.pdfOperations.mapNotNull { it.pdfOperationId }.toSet()
        val sectionLists = PdfStudioSection.entries.flatMap { it.opIds }
        assertEquals("Duplicate PDF op across sections", sectionLists.size, sectionLists.toSet().size)
        assertEquals(
            "PdfStudioSection must match ToolOperationRegistry.pdfOperations 1:1",
            registryIds,
            sectionLists.toSet()
        )
    }

    @Test
    fun verifyPdfOperationIsFeaturedInSecuritySection() {
        assertTrue(PdfStudioSection.SECURITY.opIds.contains("signature_validator"))
        val verify = ToolOperationRegistry.pdfOperations.first { it.pdfOperationId == "signature_validator" }
        assertEquals(WorkspaceRoute.PDF_SIGNATURE, verify.destinationRoute)
    }
}
