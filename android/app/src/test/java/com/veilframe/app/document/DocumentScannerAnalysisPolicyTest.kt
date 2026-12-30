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
    fun `scanner controller uses still capture policy and bounded 640x480 analysis`() {
        val candidates = listOf(
            File("src/main/java/com/veilframe/app/document/DocumentScannerController.kt"),
            File("android/app/src/main/java/com/veilframe/app/document/DocumentScannerController.kt")
        )
        val source = candidates.first { it.exists() }.readText()
        assertTrue(source.contains("ScannerStillCapture.builder()"))
        assertTrue(source.contains("Size(640, 480)"))
        assertTrue(source.contains("prepareAnalysisBitmap(rawBitmap, 0)"))
        assertTrue(source.contains("rotateCornersClockwise("))
    }

    @Test
    fun `rotateCornersClockwise maps all four orientations cleanly preserving TL TR BR BL order`() {
        val raw = listOf(
            org.opencv.core.Point(60.0, 40.0),   // TL in 640x480
            org.opencv.core.Point(580.0, 40.0),  // TR
            org.opencv.core.Point(580.0, 440.0), // BR
            org.opencv.core.Point(60.0, 440.0),  // BL
        )
        val r0 = DocumentScannerController.rotateCornersClockwise(raw, 640, 480, 0)
        assertEquals(60.0, r0[0].x, 1e-6)
        assertEquals(40.0, r0[0].y, 1e-6)

        // 90 deg CW: 640x480 -> 480x640, (x, y) -> (H - y, x)
        val r90 = DocumentScannerController.rotateCornersClockwise(raw, 640, 480, 90)
        assertEquals(40.0, r90[0].x, 1e-6) // old BL (60,440) -> (40,60) becomes new TL
        assertEquals(60.0, r90[0].y, 1e-6)
        assertEquals(440.0, r90[1].x, 1e-6) // old TL (60,40) -> (440,60) becomes new TR
        assertEquals(60.0, r90[1].y, 1e-6)
        assertEquals(440.0, r90[2].x, 1e-6) // old TR (580,40) -> (440,580) becomes new BR
        assertEquals(580.0, r90[2].y, 1e-6)
        assertEquals(40.0, r90[3].x, 1e-6) // old BR (580,440) -> (40,580) becomes new BL
        assertEquals(580.0, r90[3].y, 1e-6)

        val r180 = DocumentScannerController.rotateCornersClockwise(raw, 640, 480, 180)
        assertEquals(60.0, r180[0].x, 1e-6)
        assertEquals(40.0, r180[0].y, 1e-6)

        val r270 = DocumentScannerController.rotateCornersClockwise(raw, 640, 480, 270)
        assertEquals(40.0, r270[0].x, 1e-6)
        assertEquals(60.0, r270[0].y, 1e-6)
    }
}
