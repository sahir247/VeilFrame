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
    }
}
