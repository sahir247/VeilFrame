package com.veilframe.app.html

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class HtmlDocumentTest {
    @Test fun handlesBomLegacyCharsetAndInvalidBytes() {
        val text = "<h1>東京</h1>"
        assertEquals(text, HtmlDocument.decode(("\uFEFF" + text).toByteArray(Charsets.UTF_16LE)))
        assertEquals(text, HtmlDocument.decode(("\uFEFF" + text).toByteArray(Charsets.UTF_8)))
        val legacy = "<meta charset='windows-1252'><p>€ 55</p>"
        assertEquals(legacy, HtmlDocument.decode(legacy.toByteArray(charset("windows-1252"))))
        assertThrows(IllegalArgumentException::class.java) { HtmlDocument.decode(byteArrayOf(1, 0, 9)) }
        assertThrows(IllegalArgumentException::class.java) { HtmlDocument.decode("   ".toByteArray()) }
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
}
