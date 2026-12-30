package com.veilframe.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolOperationRegistryTest {

    @Test
    fun lockAndSignatureSearchResultsAreDistinct() {
        assertEquals("lock", ToolOperationRegistry.search("lock").first().pdfOperationId)
        assertEquals(1, ToolOperationRegistry.search("unlock").count { it.destinationRoute == WorkspaceRoute.PDF_UNLOCK })
        assertEquals(1, ToolOperationRegistry.search("signature").count { it.destinationRoute == WorkspaceRoute.PDF_SIGNATURE })
        val results = ToolOperationRegistry.search("pdf")
        assertEquals(results.size, results.distinctBy { it.id }.size)
        assertTrue(ToolOperationRegistry.search("অজানা").isEmpty())
    }

    @Test
    fun fileActionsOnlyOfferCompatibleInputs() {
        val pdf = ToolOperationRegistry.pdfActionsFor("application/pdf").map { it.pdfOperationId }
        assertTrue("reorder" in pdf && "extract_text" in pdf)
        assertFalse(pdf.any { it in listOf("html_to_pdf", "doc_to_pdf", "image_to_pdf", "image_searchable_pdf") })
        val image = ToolOperationRegistry.pdfActionsFor("image/jpeg").map { it.pdfOperationId }.toSet()
        assertEquals(setOf("to_word", "to_excel", "extract_text", "image_to_pdf", "image_searchable_pdf"), image)
        assertTrue(ToolOperationRegistry.pdfActionsFor("video/mp4").isEmpty())
    }


    @Test
    fun `audit section 07 queries return intended operations without password false hit`() {
        val wordResults = ToolOperationRegistry.search("Word")
        assertTrue("Word must surface PDF/Image to Word", wordResults.any { it.pdfOperationId == "to_word" })
        assertTrue("Word must surface Word/Excel to PDF", wordResults.any { it.pdfOperationId == "doc_to_pdf" })
        assertFalse(
            "Word must NEVER match Unlock PDF via 'password'",
            wordResults.any { it.id == WorkspaceRoute.PDF_UNLOCK.id || it.pdfOperationId == "unlock" },
        )

        val excelResults = ToolOperationRegistry.search("Excel")
        assertTrue("Excel must surface PDF/Image to Excel", excelResults.any { it.pdfOperationId == "to_excel" })
        val xlsxResults = ToolOperationRegistry.search("XLSX")
        assertTrue("XLSX must surface PDF/Image to Excel", xlsxResults.any { it.pdfOperationId == "to_excel" })

        val pdfToWord = ToolOperationRegistry.search("PDF to Word")
        assertEquals("PDF to Word must rank to_word first", "to_word", pdfToWord.firstOrNull()?.pdfOperationId)

        val fillForms = ToolOperationRegistry.search("Fill forms")
        assertEquals("Fill forms must rank fill_forms first", "fill_forms", fillForms.firstOrNull()?.pdfOperationId)

        val searchable = ToolOperationRegistry.search("Searchable")
        assertEquals("Searchable must rank image_searchable_pdf first", "image_searchable_pdf", searchable.firstOrNull()?.pdfOperationId)

        val redact = ToolOperationRegistry.search("Redact")
        assertEquals("Redact must surface PII redaction", "image_redact_pii", redact.firstOrNull()?.id)

        val merge = ToolOperationRegistry.search("Merge")
        assertEquals("Merge must rank merge PDF op first", "merge", merge.firstOrNull()?.pdfOperationId)

        val ocr = ToolOperationRegistry.search("OCR")
        assertTrue("OCR must surface extract_text op directly", ocr.any { it.pdfOperationId == "extract_text" })

        val removeBg = ToolOperationRegistry.search("Remove background")
        assertEquals("Remove background must return BG Remover", WorkspaceRoute.BACKGROUND_REMOVER, removeBg.firstOrNull()?.destinationRoute)
    }

    @Test
    fun `registry avoids stale 21-in-1 copy and keeps motion lab in create and edit`() {
        val pdfHub = ToolOperationRegistry.topLevelOperations.first { it.id == WorkspaceRoute.PDF_STUDIO.id }
        assertFalse("Must not contain stale 21-in-1 count", pdfHub.description.contains("21-in-1"))
        assertTrue("Description must match real operation count", pdfHub.description.contains("${ToolOperationRegistry.pdfOperations.size}"))

        val motionLab = ToolOperationRegistry.topLevelOperations.first { it.id == WorkspaceRoute.MOTION_LAB.id }
        assertEquals(WorkspaceCategory.CREATE_EDIT, motionLab.category)
    }

    @Test
    fun `office and metadata queries match capabilities discovered in acrobat rea audit`() {
        assertTrue("PowerPoint must surface doc_to_pdf", ToolOperationRegistry.search("PowerPoint").any { it.pdfOperationId == "doc_to_pdf" })
        assertTrue("pptx must surface doc_to_pdf", ToolOperationRegistry.search("pptx").any { it.pdfOperationId == "doc_to_pdf" })
        assertTrue("presentation must surface doc_to_pdf", ToolOperationRegistry.search("presentation").any { it.pdfOperationId == "doc_to_pdf" })
        assertTrue("sanitize must surface metadata", ToolOperationRegistry.search("sanitize").any { it.pdfOperationId == "metadata" })
        assertTrue("target size must surface compress", ToolOperationRegistry.search("target size").any { it.pdfOperationId == "compress" })
    }
}
