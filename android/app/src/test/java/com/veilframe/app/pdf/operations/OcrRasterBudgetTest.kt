package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ceil

class OcrRasterBudgetTest {
    @Test fun ordinaryPagesRetainUsefulResolutionAndLargePagesRespectHardBudget() {
        val letter = OcrDpiUtil.getSafeOcrDpi(612f, 792f)
        assertTrue(letter in 190f..200f)
        for ((w,h) in listOf(2384f to 3370f, 7000f to 120f, 120f to 7000f)) {
            val dpi = OcrDpiUtil.getSafeOcrDpi(w,h)
            val width = ceil((w * (dpi/72f)).toDouble()).toLong()
            val height = ceil((h * (dpi/72f)).toDouble()).toLong()
            assertTrue(width <= OcrDpiUtil.MAX_EDGE && height <= OcrDpiUtil.MAX_EDGE)
            assertTrue(width * height <= OcrDpiUtil.MAX_PIXELS)
        }
    }

    @Test fun explicitRequestedDpiUsesExpandedBudgetAndClampsBounds() {
        val defaultLetter = OcrDpiUtil.getSafeOcrDpi(612f, 792f, requestedDpi = null)
        assertTrue(defaultLetter <= 200f)

        val explicitA5 = OcrDpiUtil.getSafeOcrDpi(420f, 595f, requestedDpi = 300f)
        assertEquals(300f, explicitA5, 0.01f)

        val explicitLetter = OcrDpiUtil.getSafeOcrDpi(612f, 792f, requestedDpi = 300f)
        assertTrue("Expected explicit 300 DPI Letter to exceed 200 DPI, got $explicitLetter", explicitLetter > 280f && explicitLetter <= 300f)
        val w = ceil((612f * (explicitLetter / 72f)).toDouble()).toLong()
        val h = ceil((792f * (explicitLetter / 72f)).toDouble()).toLong()
        assertTrue(w * h <= 8_000_000L)

        val lowClamp = OcrDpiUtil.getSafeOcrDpi(420f, 595f, requestedDpi = 10f)
        assertEquals(36f, lowClamp, 0.01f)

        val highClamp = OcrDpiUtil.getSafeOcrDpi(200f, 200f, requestedDpi = 900f)
        assertEquals(360f, highClamp, 0.01f)

        val nanFallback = OcrDpiUtil.getSafeOcrDpi(612f, 792f, requestedDpi = Float.NaN)
        assertEquals(defaultLetter, nanFallback, 0.01f)
    }

    @Test fun hostileOrUnreadablyLargeGeometryFailsBeforeAllocating() {
        for ((w,h) in listOf(0f to 10f, Float.NaN to 10f, Float.POSITIVE_INFINITY to 10f,
            1_000_000f to 1_000_000f, 100_000f to 1f)) {
            assertThrows(IllegalArgumentException::class.java) { OcrDpiUtil.getSafeOcrDpi(w,h) }
        }
    }
}
