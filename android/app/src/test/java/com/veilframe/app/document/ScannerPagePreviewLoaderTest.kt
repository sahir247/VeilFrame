package com.veilframe.app.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerPagePreviewLoaderTest {
    @Test fun smallBitmapIsNeverUpscaledToPreviewCap() {
        val cap = 2_000_000L
        assertEquals(800 to 600, ScannerPagePreviewLoader.fitPreviewWithinCap(800, 600, cap))
        assertEquals(1000 to 2000, ScannerPagePreviewLoader.fitPreviewWithinCap(1000, 2000, cap))
    }

    @Test fun oversizedBitmapDownscalesWithinCapPreservingAspect() {
        val cap = 2_000_000L
        val (w, h) = ScannerPagePreviewLoader.fitPreviewWithinCap(4000, 3000, cap)
        assertTrue("Expected downscaled pixels ($w x $h) <= $cap", w.toLong() * h <= cap)
        assertTrue("Expected width smaller than original", w < 4000)
        assertTrue("Expected aspect ratio preserved", kotlin.math.abs((w.toDouble() / h) - (4.0 / 3.0)) < 0.02)
    }
}
