package com.veilframe.app.pdf

import android.net.Uri
import com.veilframe.app.pdf.operations.EditableMetadata
import com.veilframe.app.pdf.operations.ImageFormat
import com.veilframe.app.ui.compose.pdf.PdfQuickToolUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PdfQuickToolHubAuditTest {

    @Test
    fun compressDefaultsToStructurePreservingNotDestructiveRasterization() {
        val state = PdfQuickToolUiState(mode = PdfQuickToolController.QuickMode.COMPRESS)
        assertFalse("Compress must default to preserve-structure", state.compressImageOnly)
        assertEquals("", state.compressTargetMbText)
    }

    @Test
    fun docToPdfAdvertisesPowerPointAndPlainText() {
        val mode = PdfQuickToolController.QuickMode.DOC_TO_PDF
        assertTrue(mode.title.contains("Office"))
        assertTrue(mode.subtitle.contains("PPTX"))
        assertTrue(mode.subtitle.contains("TXT"))
    }

    @Test
    fun pdfToImageAndMetadataRequestsPreserveAllSelectedOptions() {
        val uri = Uri.parse("content://test/sample.pdf")
        val imgReq = QuickPdfRequest.PdfImages(uri, expectedPages = 4, format = ImageFormat.PNG, dpi = 300)
        assertEquals(ImageFormat.PNG, imgReq.format)
        assertEquals(300, imgReq.dpi)

        val meta = EditableMetadata(
            title = "Title",
            author = "Author",
            subject = "Subject",
            keywords = "k1, k2",
            creator = "CreatorApp",
            producer = "ProducerLib",
        )
        val metaReq = QuickPdfRequest.Metadata(uri, meta)
        assertEquals(meta, metaReq.metadata)

        val targetReq = QuickPdfRequest.Compress(uri, quality = 65, raster = false, targetSizeBytes = 2L * 1024 * 1024)
        assertEquals(2L * 1024 * 1024, targetReq.targetSizeBytes)
    }
}
