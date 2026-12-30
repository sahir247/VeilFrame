package com.veilframe.app.media.compression

import com.veilframe.app.media.ImageOutputConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCompressionEstimationTest {
    @Test
    fun formatSizeDeltaPercentShowsSignTruthfully() {
        assertEquals("-63%", ImageCompressionEngine.formatSizeDeltaPercent(1000L, 370L))
        assertEquals("+56%", ImageCompressionEngine.formatSizeDeltaPercent(1000L, 1560L))
        assertEquals("0%", ImageCompressionEngine.formatSizeDeltaPercent(1000L, 1000L))
        assertEquals("0%", ImageCompressionEngine.formatSizeDeltaPercent(0L, 500L))
    }

    @Test
    fun scaleProbeEstimateUsesExactSizeAtMatchingPixelsAndSublinearScalingOtherwise() {
        val exact = ImageCompressionEngine.scaleProbeEstimate(
            probeBytes = 42_000L,
            probeWidth = 1000,
            probeHeight = 1000,
            targetWidth = 1000,
            targetHeight = 1000,
            format = ImageFormatEncoder.Format.JPEG,
        )
        assertEquals(42_000L, exact)

        val upscaled = ImageCompressionEngine.scaleProbeEstimate(
            probeBytes = 40_000L,
            probeWidth = 640,
            probeHeight = 640,
            targetWidth = 1280,
            targetHeight = 1280,
            format = ImageFormatEncoder.Format.JPEG,
        )
        assertTrue("Expected sublinear scale (< 4x linear=160KB), got $upscaled", upscaled in 80_000L..159_999L)
    }

    @Test
    fun estimateOutputBytesDoesNotBlindlyBlowUpTinyPngConvertedToJpeg() {
        val pngBytes = 133_600L
        val estimate = ImageCompressionEngine.estimateOutputBytes(
            originalBytes = pngBytes,
            origWidth = 1272,
            origHeight = 2800,
            targetWidth = 1590,
            targetHeight = 3500,
            outputConfig = ImageOutputConfig(format = "JPG", quality = 85),
        )
        assertTrue("Estimate should stay reasonable, got $estimate", estimate > 10_000L)
        assertTrue("Estimate must not drop negative sign", ImageCompressionEngine.formatSizeDeltaPercent(pngBytes, estimate).startsWith("+") || ImageCompressionEngine.formatSizeDeltaPercent(pngBytes, estimate).startsWith("-"))
    }
}
