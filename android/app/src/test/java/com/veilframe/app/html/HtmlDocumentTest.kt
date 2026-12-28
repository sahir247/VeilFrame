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
}
