package com.veilframe.app.cv.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.Point

class QuadDetectorSelectionTest {

    @Test
    fun prefersFullPageQuadWhenNeuralCollapsesOntoNarrowInkColumn() {
        // Exact observed CPH2767 coordinates on 1200x1599 handwritten notebook photo.
        val collapsedNeural = listOf(
            Point(487.3, 75.7),
            Point(775.1, 93.2),
            Point(862.2, 1434.6),
            Point(286.0, 1528.8),
        )
        val fullPageClassic = QuadDetector.Detection(
            corners = listOf(
                Point(312.3, 0.0),
                Point(1196.8, 0.0),
                Point(1196.8, 1596.5),
                Point(114.9, 1536.5),
            ),
            coverage = 0.78,
            confidence = 0.89,
            workingScale = 1.0,
        )

        val chosen = QuadDetector.choosePreferredQuad(
            neural = collapsedNeural,
            classic = fullPageClassic,
            imgW = 1200,
            imgH = 1599,
            minCoverage = 0.08,
        )
        assertNotNull(chosen)
        assertEquals(fullPageClassic.corners, chosen!!.first)
        assertEquals(fullPageClassic.confidence, chosen.second, 1e-6)
    }

    @Test
    fun retainsCleanSmallIdCardNeuralQuadWhenNoClassicCandidateExists() {
        val idCardQuad = listOf(
            Point(300.0, 400.0),
            Point(900.0, 400.0),
            Point(900.0, 780.0),
            Point(300.0, 780.0),
        )
        val chosen = QuadDetector.choosePreferredQuad(
            neural = idCardQuad,
            classic = null,
            imgW = 1200,
            imgH = 1600,
            minCoverage = 0.08,
        )
        assertNotNull(chosen)
        assertEquals(idCardQuad, chosen!!.first)
        assertTrue("Expected realistic high confidence >= 0.85, got ${chosen.second}", chosen.second >= 0.85)
    }

    @Test
    fun doesNotReportHardcoded95ForSeverelySkewedNeuralQuad() {
        val skewedQuad = listOf(
            Point(400.0, 100.0),
            Point(650.0, 150.0),
            Point(950.0, 1450.0),
            Point(150.0, 1400.0),
        )
        val chosen = QuadDetector.choosePreferredQuad(
            neural = skewedQuad,
            classic = null,
            imgW = 1200,
            imgH = 1600,
            minCoverage = 0.08,
        )
        assertNotNull(chosen)
        assertTrue("Skewed trapezoid must not claim 0.95 confidence, got ${chosen!!.second}", chosen.second < 0.90)
    }
}
