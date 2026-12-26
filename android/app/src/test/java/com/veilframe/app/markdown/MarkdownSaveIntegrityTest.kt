package com.veilframe.app.markdown

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MarkdownSaveIntegrityTest {
    @Test fun previousGenerationCannotBeReused() {
        val epoch=MarkdownDocumentEpoch()
        val first=epoch.advance()
        assertTrue(epoch.matches(first))
        val second=epoch.advance()
        assertFalse(epoch.matches(first))
        assertTrue(epoch.matches(second))
    }

    @Test fun cancelledStagingRetainsOriginalAndEmptyTextCanReplace() {
        val dir=kotlin.io.path.createTempDirectory("markdown-save").toFile()
        try {
            val target=File(dir,"note.md").apply { writeText("old") }
            var calls=0
            assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                MarkdownAtomicSave.write(target,"new".toByteArray()) {
                    if(++calls==4) throw kotlinx.coroutines.CancellationException("cancel")
                }
            }
            assertEquals("old",target.readText())
            assertEquals(listOf("note.md"),dir.list()!!.toList())
            MarkdownAtomicSave.write(target,byteArrayOf()) {}
            assertEquals(0L,target.length())
        } finally { dir.deleteRecursively() }
    }

    @Test fun strictReadRejectsMalformedOversizedAndStalledSources() {
        assertEquals("",MarkdownTextInput.read(byteArrayOf().inputStream()) {})
        assertEquals("বাংলা 😀",MarkdownTextInput.read("বাংলা 😀".toByteArray().inputStream()) {})
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            MarkdownTextInput.read(byteArrayOf(0xc0.toByte(),0x80.toByte()).inputStream()) {}
        }
        assertThrows(java.io.IOException::class.java) {
            MarkdownTextInput.read(ByteArray(MarkdownTextInput.MAX_BYTES+1).inputStream()) {}
        }
        assertThrows(java.io.IOException::class.java) {
            MarkdownTextInput.read(object: java.io.InputStream() {
                override fun read()=0
                override fun read(b: ByteArray,off: Int,len: Int)=0
            }) {}
        }
    }

    @Test fun markdownShareFilenameSanitizesReservedCharsAndAppendsExtension() {
        assertEquals("document_111973.md", MarkdownViewerController.ensureMarkdownFileName("document:111973"))
        assertEquals("report.md", MarkdownViewerController.ensureMarkdownFileName("report.md"))
        assertEquals("a_b_c_d_e_f_g_h.md", MarkdownViewerController.ensureMarkdownFileName("a<b>c:d\"e|f?g*h"))
    }
}
