package com.veilframe.app.pdf

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class PdfExecutionSourceTest {
    private val source = "%PDF-example".toByteArray()
    private val hash = MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun copiesExactlyTheVerifiedBytes() {
        val output = ByteArrayOutputStream()
        PdfExecutionSource.copyVerified(ByteArrayInputStream(source), output, hash, 1024)
        assertArrayEquals(source, output.toByteArray())
    }

    @Test(expected = IOException::class)
    fun rejectsChangedBytesEvenWhenSizeMatches() {
        val changed = source.copyOf().apply { this[lastIndex] = 0 }
        PdfExecutionSource.copyVerified(ByteArrayInputStream(changed), ByteArrayOutputStream(), hash, 1024)
    }

    @Test(expected = IOException::class)
    fun rejectsInsufficientTemporarySpace() {
        PdfExecutionSource.copyVerified(ByteArrayInputStream(source), ByteArrayOutputStream(), hash, 1)
    }
}
