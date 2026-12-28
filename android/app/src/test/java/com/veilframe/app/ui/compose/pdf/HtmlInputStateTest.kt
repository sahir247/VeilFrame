package com.veilframe.app.ui.compose.pdf

import com.veilframe.app.html.HtmlDocument
import com.veilframe.app.pdf.PdfQuickToolController.QuickMode
import org.junit.Assert.*
import org.junit.Test

class HtmlInputStateTest {
    private val state = PdfQuickToolUiState(mode = QuickMode.HTML_TO_PDF)

    @Test fun fileAndMarkupStaySeparateAndAnImportCannotExportThePriorDocument() {
        assertFalse(state.hasHtml)
        assertFalse(state.copy(htmlInput = " \t ").hasHtml)
        val pasted = state.copy(htmlInput = "<pre>  pasted  </pre>")
        val source = HtmlDocument("file", "page.htm",
            mapOf("index.css" to HtmlDocument.Resource("text/css", byteArrayOf(12))))
        val selected = pasted.copy(htmlFile = source)
        assertTrue(selected.hasHtml)
        assertSame(source, selected.currentHtml())
        val importing = selected.copy(htmlLoading = true)
        assertFalse(importing.hasHtml)
        assertThrows(IllegalArgumentException::class.java) { importing.currentHtml() }
        assertEquals(pasted.htmlInput, selected.copy(htmlFile = null).currentHtml().markup)
    }

    @Test fun noPreviewOrExportWhileAskingForFilesOrInternet() {
        val file = HtmlDocument("""<img src="photo.png"><img src="https://example.org/icon.png">""")
        file.ensureNetworkInfo()
        val prompt = state.copy(htmlFile = file, htmlSetup = HtmlSetupReason.OPEN)
        assertFalse(prompt.hasHtml)
        assertThrows(IllegalArgumentException::class.java) { prompt.currentHtml() }
        assertFalse(prompt.copy(htmlSetup = HtmlSetupReason.MANAGE).hasHtml)
        val skipped = prompt.copy(htmlSetup = null, htmlFile = file.withoutMissingFiles(), htmlNetworkDecided = true)
        assertTrue(skipped.hasHtml)
        assertFalse(skipped.htmlAllowNetwork)
        assertEquals(setOf("photo.png"), skipped.currentHtml().omittedFiles)
        assertTrue(file.omittedFiles.isEmpty())
        assertTrue(skipped.currentHtml().withResources(emptyMap()).omittedFiles.isEmpty())
    }

    @Test fun paperOrientationAndPrivacyDefaultsApplyCleanly() {
        assertEquals(595 to 842, state.htmlPageSizePt)
        assertEquals(842 to 595, state.copy(htmlLandscape = true).htmlPageSizePt)
        assertEquals(612 to 792, state.copy(htmlLetter = true).htmlPageSizePt)
        assertEquals(792 to 612, state.copy(htmlLetter = true, htmlLandscape = true).htmlPageSizePt)
        assertTrue(state.htmlAllowScripts)
        assertFalse(state.htmlAllowNetwork)
    }
}
