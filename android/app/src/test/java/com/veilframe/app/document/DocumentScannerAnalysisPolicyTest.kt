package com.veilframe.app.document

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DocumentScannerAnalysisPolicyTest {

    @Test
    fun `prepareAnalysisBitmap bounds 12MP capture stream to 640px in single pass with rotation`() {
        val raw = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        val out = DocumentScannerController.prepareAnalysisBitmap(raw, rotationDegrees = 90)
        try {
            assertTrue("Original oversized bitmap must be recycled", raw.isRecycled)
            assertEquals(480, out.width)
            assertEquals(640, out.height)
            assertFalse(out.isRecycled)
        } finally {
            out.recycle()
        }
    }

    @Test
    fun `prepareAnalysisBitmap avoids allocation when stream already bounded and upright`() {
        val raw = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        try {
            val out = DocumentScannerController.prepareAnalysisBitmap(raw, rotationDegrees = 0)
            assertSame(raw, out)
            assertFalse(out.isRecycled)
        } finally {
            raw.recycle()
        }
    }

    @Test
    fun `scanner controller uses CAPTURE_MODE_MAXIMIZE_QUALITY and bounded 640x480 analysis`() {
        val candidates = listOf(
            File("src/main/java/com/veilframe/app/document/DocumentScannerController.kt"),
            File("android/app/src/main/java/com/veilframe/app/document/DocumentScannerController.kt")
        )
        val source = candidates.first { it.exists() }.readText()
        assertTrue(source.contains("CAPTURE_MODE_MAXIMIZE_QUALITY"))
        assertFalse(source.contains("CAPTURE_MODE_MINIMIZE_LATENCY"))
        assertTrue(source.contains("Size(640, 480)"))
        assertTrue(source.contains("prepareAnalysisBitmap(rawBitmap, rotation)"))
    }
}
