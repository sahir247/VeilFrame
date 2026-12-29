package com.veilframe.app.cv.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.opencv.core.Mat

class DocumentPostProcessorTest {

    private fun allocateDummyMat(): Mat {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, Mat::class.java) as Mat
    }

    @Test
    fun testSauvolaWindowCalculation() {
        val w1 = DocumentPostProcessor.sauvolaWindow(1000)
        assertEquals(101, w1) // (1000 / 10) = 100 or 1 = 101

        val w2 = DocumentPostProcessor.sauvolaWindow(50)
        assertEquals(15, w2) // coerced to min 15

        val w3 = DocumentPostProcessor.sauvolaWindow(20000)
        assertEquals(1001, w3) // coerced to max 1001
    }

    @Test
    fun testMultiScaleRetinexJvmFallbackOnEmpty() {
        val dummy = allocateDummyMat()
        val result = DocumentPostProcessor.multiScaleRetinexOnL(dummy)
        assertNotNull(result)
    }

    @Test
    fun testGrayscaleJvmFallbackOnEmpty() {
        val dummy = allocateDummyMat()
        val result = DocumentPostProcessor.enhanceGrayscaleImage(dummy)
        assertNotNull(result)
    }

    @Test
    fun testBinarizeJvmFallbackOnEmpty() {
        val dummy = allocateDummyMat()
        val result = DocumentPostProcessor.binarizeDocument(dummy)
        assertNotNull(result)
    }

    @Test
    fun testCrispTonePointsAndMonotonicSoftWhiteClipLut() {
        val (bPt, wPt) = DocumentPostProcessor.computeCrispTonePoints(p01 = 60.0, p50 = 252.0, p85 = 255.0)
        assertEquals(42.0, bPt, 0.01)
        assertEquals(222.0, wPt, 0.01)

        val (bDim, wDim) = DocumentPostProcessor.computeCrispTonePoints(p01 = 90.0, p50 = 210.0, p85 = 240.0)
        assertEquals(63.0, bDim, 0.01)
        assertEquals(216.0, wDim, 0.01)

        val lut = DocumentPostProcessor.buildCrispToneLut(blackPoint = bPt, whitePoint = wPt, gamma = 1.25)
        assertEquals(256, lut.size)
        var prev = 0
        for (i in 0 until 256) {
            val v = lut[i].toInt() and 0xFF
            org.junit.Assert.assertTrue("LUT must be monotonic at $i ($prev -> $v)", v >= prev)
            prev = v
        }
        // Ink dark region <= blackPoint maps to 0; background & faint bleed-through >= whitePoint clip to 255.
        assertEquals(0, lut[bPt.toInt()].toInt() and 0xFF)
        assertEquals(255, lut[wPt.toInt() + 1].toInt() and 0xFF)
        assertEquals(255, lut[255].toInt() and 0xFF)
        // Mid-tone ink stroke remains smooth anti-aliased gray (not hard binary 0/255).
        val mid = lut[132].toInt() and 0xFF
        org.junit.Assert.assertTrue("Expected anti-aliased midtone in 20..220, got $mid", mid in 20..220)
    }

    @Test
    fun testEnhanceCrispAndEstimateSharpnessJvmFallback() {
        val dummy = allocateDummyMat()
        assertNotNull(DocumentPostProcessor.enhanceCrispDocument(dummy, preserveInkColor = true))
        assertNotNull(DocumentPostProcessor.enhanceCrispDocument(dummy, preserveInkColor = false))
        assertEquals(-1.0, DocumentPostProcessor.estimateSharpness(dummy), 0.001)
    }

    @Test
    fun testInkSavingLutMonotonicAndPaperPreserved() {
        val lut = DocumentPostProcessor.buildInkSavingLut(inkFloor = 58, gamma = 0.65)
        assertEquals(256, lut.size)
        assertEquals(58, lut[0].toInt() and 0xFF)
        assertEquals(255, lut[255].toInt() and 0xFF)
        var prev = 0
        for (i in 0 until 256) {
            val v = lut[i].toInt() and 0xFF
            org.junit.Assert.assertTrue("Ink-saving LUT must be monotonic at $i ($prev -> $v)", v >= prev)
            prev = v
        }
        val dummy = allocateDummyMat()
        assertNotNull(DocumentPostProcessor.enhanceInkSaving(dummy))
        assertNotNull(DocumentPostProcessor.enhanceSharpText(dummy, preserveInkColor = true))
        assertNotNull(DocumentPostProcessor.enhanceSharpText(dummy, preserveInkColor = true, adaptiveToBlur = false))
    }

    @Test
    fun testAdaptiveSharpParamsGateByBlurAndMotionAnisotropy() {
        val sharp = DocumentPostProcessor.computeAdaptiveSharpParams(
            com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics(
                varianceOfLaplacian = 1200.0,
                gradientEnergy = 18.0,
                tenengrad = 600.0,
                gradientEnergyX = 17.0,
                gradientEnergyY = 19.0,
            )
        )
        assertEquals(0.65, sharp.amount, 0.001)
        assertEquals(1.0, sharp.sigma, 0.001)
        assertEquals(10.0, sharp.edgeThreshold, 0.001)

        val mildDefocus = DocumentPostProcessor.computeAdaptiveSharpParams(
            com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics(
                varianceOfLaplacian = 120.0,
                gradientEnergy = 6.0,
                tenengrad = 80.0,
                gradientEnergyX = 6.0,
                gradientEnergyY = 6.2,
            )
        )
        org.junit.Assert.assertTrue("Mild defocus should boost amount > 1.2, got ${mildDefocus.amount}", mildDefocus.amount > 1.2)
        org.junit.Assert.assertTrue("Mild defocus should widen sigma > 1.3, got ${mildDefocus.sigma}", mildDefocus.sigma > 1.3)
        org.junit.Assert.assertTrue("Mild defocus should lower edge threshold < 7.0, got ${mildDefocus.edgeThreshold}", mildDefocus.edgeThreshold < 7.0)

        val heavyDefocus = DocumentPostProcessor.computeAdaptiveSharpParams(
            com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics(
                varianceOfLaplacian = 25.0,
                gradientEnergy = 3.0,
                tenengrad = 20.0,
                gradientEnergyX = 3.0,
                gradientEnergyY = 3.0,
            )
        )
        assertEquals(1.75, heavyDefocus.amount, 0.001)
        assertEquals(1.7, heavyDefocus.sigma, 0.001)
        assertEquals(4.0, heavyDefocus.edgeThreshold, 0.001)

        val motionBlur = DocumentPostProcessor.computeAdaptiveSharpParams(
            com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics(
                varianceOfLaplacian = 120.0,
                gradientEnergy = 6.0,
                tenengrad = 80.0,
                gradientEnergyX = 2.0,
                gradientEnergyY = 10.0,
            )
        )
        org.junit.Assert.assertTrue(
            "Directional motion blur (${motionBlur.amount}) must damp boost below isotropic defocus (${mildDefocus.amount})",
            motionBlur.amount < mildDefocus.amount,
        )

        val unavailable = DocumentPostProcessor.computeAdaptiveSharpParams(
            com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics(
                varianceOfLaplacian = -1.0,
                gradientEnergy = 5.0,
                tenengrad = 50.0,
                gradientEnergyX = 5.0,
                gradientEnergyY = 5.0,
            )
        )
        assertEquals(DocumentPostProcessor.DEFAULT_SHARP_PARAMS, unavailable)

        val blank = DocumentPostProcessor.computeAdaptiveSharpParams(
            com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics(
                varianceOfLaplacian = 0.0,
                gradientEnergy = 0.0,
                tenengrad = 0.0,
                gradientEnergyX = 0.0,
                gradientEnergyY = 0.0,
            )
        )
        assertEquals(DocumentPostProcessor.DEFAULT_SHARP_PARAMS, blank)
    }

    @Test
    fun testPaperPresenceGuardAcceptsPaperAndRejectsDarkScreen() {
        // Real uncropped page on wooden desk (img01_wood measured stats)
        org.junit.Assert.assertTrue(
            DocumentPostProcessor.isPaperLike(
                DocumentPostProcessor.PaperPresenceMetrics(
                    p25 = 54.8, p50 = 69.0, p75 = 130.0,
                    neutralFraction = 0.95, neutralBrightFraction = 0.39, neutralP80 = 140.2,
                ),
            ),
        )
        // Real low-contrast creased page (img03_lowc measured stats)
        org.junit.Assert.assertTrue(
            DocumentPostProcessor.isPaperLike(
                DocumentPostProcessor.PaperPresenceMetrics(
                    p25 = 106.5, p50 = 122.0, p75 = 139.1,
                    neutralFraction = 1.0, neutralBrightFraction = 0.88, neutralP80 = 143.1,
                ),
            ),
        )
        // Dark laptop IDE screen (laptop_scr measured stats) — must NOT trigger paper blowout
        org.junit.Assert.assertFalse(
            DocumentPostProcessor.isPaperLike(
                DocumentPostProcessor.PaperPresenceMetrics(
                    p25 = 14.9, p50 = 45.2, p75 = 138.8,
                    neutralFraction = 0.96, neutralBrightFraction = 0.35, neutralP80 = 141.1,
                ),
            ),
        )
        // Richly saturated non-paper photo
        org.junit.Assert.assertFalse(
            DocumentPostProcessor.isPaperLike(
                DocumentPostProcessor.PaperPresenceMetrics(
                    p25 = 80.0, p50 = 120.0, p75 = 160.0,
                    neutralFraction = 0.12, neutralBrightFraction = 0.10, neutralP80 = 170.0,
                ),
            ),
        )
    }

    @Test
    fun testDocumentToneLutIsMonotonicAndBounded() {
        val lut = DocumentPostProcessor.buildDocumentToneLut(blackPoint = 24.0, whitePoint = 212.0, gamma = 1.22)
        assertEquals(256, lut.size)
        assertEquals(0, lut[0].toInt() and 0xFF)
        assertEquals(0, lut[24].toInt() and 0xFF)
        assertEquals(255, lut[212].toInt() and 0xFF)
        assertEquals(255, lut[255].toInt() and 0xFF)
        var prev = 0
        for (i in 0 until 256) {
            val v = lut[i].toInt() and 0xFF
            org.junit.Assert.assertTrue("Document tone LUT must be monotonic at $i ($prev -> $v)", v >= prev)
            prev = v
        }
    }

    @Test
    fun testColorReceiptAndIdDocJvmFallback() {
        val dummy = allocateDummyMat()
        assertNotNull(DocumentPostProcessor.enhanceColorDocument(dummy))
        assertNotNull(DocumentPostProcessor.enhanceReceiptDocument(dummy))
        assertNotNull(DocumentPostProcessor.enhanceIdDocument(dummy))
        assertNotNull(DocumentPostProcessor.enhanceWhiteboardDocument(dummy))
    }
}
