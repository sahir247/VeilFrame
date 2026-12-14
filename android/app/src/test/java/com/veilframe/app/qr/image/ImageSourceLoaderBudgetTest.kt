package com.veilframe.app.qr.image

import android.graphics.BitmapFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImageSourceLoaderBudgetTest {
    private fun sample(w: Int, h: Int, tw: Int, th: Int): Int =
        ImageSourceLoader.calculateInSampleSize(BitmapFactory.Options().apply {
            outWidth = w
            outHeight = h
        }, tw, th)

    @Test fun noReductionForAdmittedDimensions() {
        assertEquals(1, sample(1024, 768, 1024, 1024))
    }

    @Test fun bothAxesAreIndependentlyBounded() {
        assertEquals(16, sample(16000, 200, 1024, 1024))
        assertEquals(16, sample(200, 16000, 1024, 1024))
        assertEquals(4, sample(2049, 100, 1024, 1024))
    }

    @Test fun extremeDimensionsDoNotOverflow() {
        val factor = sample(Int.MAX_VALUE, 1, 2, 1)
        assertEquals(1 shl 30, factor)
        assertTrue((Int.MAX_VALUE.toLong() + factor - 1) / factor <= 2)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidBoundsAreRejected() {
        sample(-1, 100, 1024, 1024)
    }
}
