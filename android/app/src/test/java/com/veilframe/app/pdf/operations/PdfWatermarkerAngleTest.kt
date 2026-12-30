package com.veilframe.app.pdf.operations

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfWatermarkerAngleTest {

    @Test
    fun diagonalPatternsRespectCustomAngleAndSlopeDirection() {
        assertEquals(30f, PdfWatermarker.resolveDiagonalAngle(WatermarkFillPattern.FILL_DIAGONAL_LTR, 30f), 0.01f)
        assertEquals(30f, PdfWatermarker.resolveDiagonalAngle(WatermarkFillPattern.FILL_DIAGONAL_LTR, -30f), 0.01f)
        assertEquals(-30f, PdfWatermarker.resolveDiagonalAngle(WatermarkFillPattern.FILL_DIAGONAL_RTL, 30f), 0.01f)
        assertEquals(-60f, PdfWatermarker.resolveDiagonalAngle(WatermarkFillPattern.FILL_DIAGONAL_RTL, -60f), 0.01f)
        // Zero / near-zero falls back to 45 degrees so diagonal grids remain diagonal.
        assertEquals(45f, PdfWatermarker.resolveDiagonalAngle(WatermarkFillPattern.FILL_DIAGONAL_LTR, 0f), 0.01f)
        assertEquals(-45f, PdfWatermarker.resolveDiagonalAngle(WatermarkFillPattern.FILL_DIAGONAL_RTL, 0f), 0.01f)
        // Clamp extreme values and preserve cross-hatch magnitude.
        assertEquals(89f, PdfWatermarker.resolveCrossHatchMagnitude(120f), 0.01f)
        assertEquals(45f, PdfWatermarker.resolveCrossHatchMagnitude(Float.NaN), 0.01f)
    }

    @Test
    fun sanitizeWinAnsiNormalizesCommonPunctuation() {
        val raw = "CONFIDENTIAL — “Draft” v1.0… • Owner’s Copy"
        assertEquals(
            "CONFIDENTIAL - \"Draft\" v1.0... * Owner's Copy",
            PdfWatermarker.sanitizeWinAnsiText(raw),
        )
    }
}
