package com.veilframe.app.html

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class HtmlDocumentTest {
    @Test fun imageSaveOnlyAcceptsBoundedInlinePngData() {
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        val prefix = "data:image/png;base64,"
        assertArrayEquals(java.util.Base64.getDecoder().decode(png), HtmlImageSave.decode(prefix + png))
        for (bad in listOf("file:///a.png", "content://demo/a.png", "https://example.org/a.png",
            "data:text/html;base64,$png", prefix + "dGV4dA==", prefix + png.take(80))) {
            assertThrows(IllegalArgumentException::class.java) { HtmlImageSave.decode(bad) }
        }
        assertFalse(HtmlImageSave.accepts(prefix + "A".repeat(8 * 1024 * 1024 + 1)))
    }

    @Test fun openHtmlUsesOnlyWebDocumentTypes() {
        assertArrayEquals(arrayOf("text/html", "application/xhtml+xml"), HtmlDocument.pickerTypes)
        assertFalse(HtmlDocument.assetTypes.any { it in HtmlDocument.pickerTypes })
        assertTrue("image/png" in HtmlDocument.assetTypes)
        assertTrue("text/css" in HtmlDocument.assetTypes)
    }

    @Test fun rejectIncorrectSelectionsEvenWhenTheProviderIgnoresTheMimeFilter() {
        for (name in listOf("photo.jpg", "page.html.txt", "script.js", "file.pdf", "x.css", "a.json", "x.svg")) {
            assertFalse(name, HtmlDocument.acceptsPage(name, "text/html"))
        }
        for (name in listOf("a.html", "REPORT.HTM", "diagram.XHTML", "a.b.HTML")) {
            assertTrue(name, HtmlDocument.acceptsPage(name, "application/octet-stream"))
        }
        assertFalse(HtmlDocument.acceptsPage("123", "text/plain"))
        assertTrue(HtmlDocument.acceptsPage("123", "text/html; charset=utf-8"))
    }

    @Test fun handlesBomLegacyCharsetAndInvalidBytes() {
        val text = "<h1>東京</h1>"
        assertEquals(text, HtmlDocument.decode(("\uFEFF" + text).toByteArray(Charsets.UTF_16LE)))
        assertEquals(text, HtmlDocument.decode(("\uFEFF" + text).toByteArray(Charsets.UTF_8)))
        val legacy = "<meta charset='windows-1252'><p>€ 55</p>"
        assertEquals(legacy, HtmlDocument.decode(legacy.toByteArray(charset("windows-1252"))))
        val fakeUtf16 = "<meta charset='utf-16'><p>Saved as UTF-8</p>"
        assertEquals(fakeUtf16, HtmlDocument.decode(fakeUtf16.toByteArray(Charsets.UTF_8)))
        assertThrows(IllegalArgumentException::class.java) { HtmlDocument.decode(byteArrayOf(1, 0, 9)) }
        assertThrows(IllegalArgumentException::class.java) { HtmlDocument.decode("   ".toByteArray()) }
    }

    @Test fun rejectsUnknownOrMalformedDeclaredCharsetsWithIllegalArgument() {
        val unknown = "<meta charset='nonexistent-charset-xyz'><p>hi</p>".toByteArray(Charsets.UTF_8)
        val unknownErr = assertThrows(IllegalArgumentException::class.java) { HtmlDocument.decode(unknown) }
        assertTrue(unknownErr.message.orEmpty().contains("nonexistent-charset-xyz"))

        val malformed = "<meta charset='-bad-name'><p>hi</p>".toByteArray(Charsets.UTF_8)
        val malformedErr = assertThrows(IllegalArgumentException::class.java) { HtmlDocument.decode(malformed) }
        assertTrue(malformedErr.message.orEmpty().contains("-bad-name"))
    }

    @Test fun boundedProviderReadCannotSilentlyTruncateTheEndOfAScript() {
        val source = "<script>run()</script>".toByteArray()
        assertArrayEquals(source, runBlocking {
            HtmlDocument.readBounded(ByteArrayInputStream(source), source.size)
        })
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { HtmlDocument.readBounded(ByteArrayInputStream(source), source.size - 1) }
        }
    }

    @Test fun providerNamesStayInsideOutputDirectory() {
        val name = HtmlDocument("hello", "../../report:31.html").stem
        assertFalse(name.contains('/'))
        assertFalse(name.startsWith('.'))
        assertFalse(name.contains(':'))
    }

    @Test fun paginationRequiresCompleteCoverageAndRespectsTheLimit() {
        HtmlPagination.validate(listOf(0, 1067, 2133, 2826), 2826, 1074, 3)
        HtmlPagination.validate((0..50).toList(), 50, 1, 50)
        for (ends in listOf(listOf(0, 4, 8), listOf(0, 1, 8, 9), listOf(0, 4, 4, 9),
            listOf(1, 5, 9), listOf(0, 1, 3, 5, 9))) {
            assertThrows(IllegalArgumentException::class.java) { HtmlPagination.validate(ends, 9, 5, 3) }
        }
    }

    @Test fun assetLookupPrefersExactPathAndPreventsCrossDirectoryLeakage() {
        val cssA = HtmlDocument.Resource("text/css", "a".toByteArray())
        val cssB = HtmlDocument.Resource("text/css", "b".toByteArray())
        val flat = HtmlDocument.Resource("text/css", "flat".toByteArray())
        val resources = mapOf("css/app.css" to cssA, "other/unique.css" to cssB, "paper.css" to flat)

        assertSame(cssA, OfflineHtml.resolveAsset(resources, "/css/app.css", "app.css"))
        assertNull(OfflineHtml.resolveAsset(resources, "/css/unique.css", "unique.css"))
        assertSame(flat, OfflineHtml.resolveAsset(resources, "/assets/paper.css", "paper.css"))
        assertNull(OfflineHtml.resolveAsset(resources, "/css/../other/unique.css", "unique.css"))
    }

    @Test fun softwareWebViewBufferStaysWithinMemoryBudget() {
        val (a4W, a4H) = HtmlPdfRenderer.computeViewSizePx(595 - 36, 842 - 36, 4f)
        assertEquals(2981, a4W)
        assertEquals(4283, a4H)
        assertTrue(a4W.toLong() * a4H.toLong() <= HtmlPdfRenderer.MAX_VIEW_PIXELS)

        val (bigW, bigH) = HtmlPdfRenderer.computeViewSizePx(2400 - 36, 2400 - 36, 4f)
        assertTrue("Expected capped buffer, got ${bigW}x${bigH}", bigW.toLong() * bigH.toLong() <= HtmlPdfRenderer.MAX_VIEW_PIXELS)
        assertEquals(1.0, bigW.toDouble() / bigH.toDouble(), 0.02)
    }
}
