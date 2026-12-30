package com.veilframe.app.cv.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.core.Point

class ColorDetectorTest {

    @Test
    fun testDocumentColorModeValues() {
        assertEquals("COLOR", DocumentColorMode.COLOR.name)
        assertEquals("GRAYSCALE", DocumentColorMode.GRAYSCALE.name)
        assertEquals("BLACK_AND_WHITE", DocumentColorMode.BLACK_AND_WHITE.name)
        assertEquals("AUTO", DocumentColorMode.AUTO.name)
    }

    @Test
    fun testAutoColorModeDegenerateQuadReturnsColorSafely() {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable) {
            return
        }
        val dummyMat = Mat()
        val mode = ColorDetector.autoColorMode(dummyMat, emptyList())
        assertEquals(DocumentColorMode.COLOR, mode)
    }

    @Test
    fun testAutoColorModeWithQuadOnJvmReturnsColorSafely() {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable) {
            return
        }
        val dummyMat = Mat()
        val quad = listOf(
            Point(0.0, 0.0),
            Point(100.0, 0.0),
            Point(100.0, 150.0),
            Point(0.0, 150.0)
        )
        val mode = ColorDetector.autoColorMode(dummyMat, quad)
        assertNotNull(mode)
    }

    @Test
    fun testThreeTierContentClassificationBoundaries() {
        assertEquals(DocumentContentClass.MONOCHROME_TEXT, ColorDetector.classifyColorProportion(0.0))
        assertEquals(DocumentContentClass.MONOCHROME_TEXT, ColorDetector.classifyColorProportion(0.008))
        assertEquals(DocumentContentClass.COLOR_TEXT, ColorDetector.classifyColorProportion(0.0081))
        // Matches measured blue-ink lined notebook proportion (~1.44%) at 400px HSV(S>45, V>40).
        assertEquals(DocumentContentClass.COLOR_TEXT, ColorDetector.classifyColorProportion(0.0144))
        assertEquals(DocumentContentClass.COLOR_TEXT, ColorDetector.classifyColorProportion(0.0999))
        assertEquals(DocumentContentClass.COLOR_FIGURE, ColorDetector.classifyColorProportion(0.10))
        assertEquals(DocumentContentClass.COLOR_FIGURE, ColorDetector.classifyColorProportion(0.55))

        assertEquals(DocumentScanner.DocumentMode.ENHANCED, DocumentScanner.autoModeFor(DocumentContentClass.COLOR_FIGURE))
        assertEquals(DocumentScanner.DocumentMode.CLEAN_SCAN, DocumentScanner.autoModeFor(DocumentContentClass.COLOR_TEXT))
        assertEquals(DocumentScanner.DocumentMode.GRAYSCALE, DocumentScanner.autoModeFor(DocumentContentClass.MONOCHROME_TEXT))
    }
}
