package com.veilframe.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class PdfFileExportVerificationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun writeAndVerifyDeletesStageWhenReadbackMatches() {
        val src = tmp.newFile("source.pdf").apply { writeBytes("%PDF-1.4\nhello world\n".toByteArray()) }
        val sink = ByteArrayOutputStream()

        val result = PdfFileExport.writeAndVerify(
            file = src,
            openOutput = { sink },
            openReadback = { ByteArrayInputStream(sink.toByteArray()) },
            deleteOnVerified = true,
        )

        assertTrue(result is PdfFileExport.VerifiedWriteResult.Verified)
        assertFalse("Verified transfer should delete staged file", src.exists())
    }

    @Test
    fun writeAndVerifyKeepsStageAndThrowsWhenProviderKeepsTrailingTail() {
        val payload = "%PDF-1.4\nshort\n".toByteArray()
        val src = tmp.newFile("source.pdf").apply { writeBytes(payload) }
        val sink = ByteArrayOutputStream()

        var failed = false
        try {
            PdfFileExport.writeAndVerify(
                file = src,
                openOutput = { sink },
                openReadback = { ByteArrayInputStream(payload + "OLDTAIL".toByteArray()) },
                deleteOnVerified = true,
            )
        } catch (_: IOException) {
            failed = true
        }

        assertTrue("Non-truncating write must fail verification", failed)
        assertTrue("Staged file must survive verification failure for retry", src.exists())
    }

    @Test
    fun writeAndVerifyKeepsStageAndThrowsOnShortWriteReadback() {
        val payload = "%PDF-1.4\ncomplete content\n".toByteArray()
        val src = tmp.newFile("source.pdf").apply { writeBytes(payload) }
        val sink = ByteArrayOutputStream()

        var failed = false
        try {
            PdfFileExport.writeAndVerify(
                file = src,
                openOutput = { sink },
                openReadback = { ByteArrayInputStream(payload.copyOf(8)) },
                deleteOnVerified = true,
            )
        } catch (_: IOException) {
            failed = true
        }

        assertTrue("Short readback must fail verification", failed)
        assertTrue("Staged file must remain for retry", src.exists())
    }

    @Test
    fun writeAndVerifyReportsUnverifiedWhenReadbackDenied() {
        val payload = "%PDF-1.4\nunverified\n".toByteArray()
        val src = tmp.newFile("source.pdf").apply { writeBytes(payload) }
        val sink = ByteArrayOutputStream()

        val result = PdfFileExport.writeAndVerify(
            file = src,
            openOutput = { sink },
            openReadback = { throw SecurityException("denied") },
            deleteOnVerified = true,
        )

        assertTrue(result is PdfFileExport.VerifiedWriteResult.Unverified)
        assertEquals(payload.size.toLong(), (result as PdfFileExport.VerifiedWriteResult.Unverified).bytesWritten)
        assertTrue("Unverified write keeps staged copy until explicit cleanup", src.exists())
    }
}
