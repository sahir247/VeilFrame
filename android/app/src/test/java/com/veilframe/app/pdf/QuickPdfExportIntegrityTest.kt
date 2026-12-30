package com.veilframe.app.pdf

import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuickPdfExportIntegrityTest {
    @Test fun rangesRejectHugeAndPartialSelections() {
        assertEquals(listOf(1, 3, 4), PdfPageSequenceParser.parse("1, 3–4", 4))
        for (range in listOf("1-2147483647", "1, 3-5", "1, oops", "1, 1", "1,")) {
            assertTrue(range, PdfPageSequenceParser.parse(range, 4).isEmpty())
        }
    }

    @Test fun archivePreservesReusedPageFileAndRejectsEmptyEntry() = runBlocking {
        val zip = File.createTempFile("pages", ".zip")
        val stage = File.createTempFile("page", ".png")
        try {
            val bytes = ByteArray(150_000) { it.toByte() }
            ZipOutputStream(zip.outputStream()).use { output ->
                assertTrue(runCatching { output.appendPageImage("empty.png", stage) }.isFailure)
                stage.writeBytes(bytes)
                output.appendPageImage("page_2.png", stage)
                stage.writeBytes(byteArrayOf(9))
                output.appendPageImage("page_4.png", stage)
            }
            ZipFile(zip).use { file ->
                assertEquals(2, file.size())
                assertArrayEquals(bytes, file.getInputStream(file.getEntry("page_2.png")).use { it.readBytes() })
                assertArrayEquals(byteArrayOf(9), file.getInputStream(file.getEntry("page_4.png")).use { it.readBytes() })
            }
        } finally {
            zip.delete()
            stage.delete()
        }
    }

    @Test fun untrustedDisplayNamesCannotCreatePaths() {
        val stem = QuickPdfExportIntegrity.safeStem("../../private\\secret\n")
        assertFalse(stem.contains('/'))
        assertFalse(stem.contains('\\'))
        assertFalse(stem.contains('\n'))
        assertFalse(stem.startsWith("."))
        assertEquals("document", QuickPdfExportIntegrity.safeStem("..."))
        assertEquals(100, QuickPdfExportIntegrity.safeStem("a".repeat(400)).length)
    }

    @Test fun rejectsMissingDuplicateOutOfOrderAndExcessParts() {
        val sequence = QuickPdfExportIntegrity.Sequence(2)
        sequence.accept(1)
        assertTrue(runCatching { sequence.requireComplete(1) }.isFailure)
        assertTrue(runCatching { sequence.accept(1) }.isFailure)
        assertTrue(runCatching { sequence.accept(3) }.isFailure)
        sequence.accept(2)
        sequence.requireComplete(2)
        assertTrue(runCatching { sequence.requireComplete(3) }.isFailure)
        assertTrue(runCatching { sequence.accept(3) }.isFailure)
    }
}
