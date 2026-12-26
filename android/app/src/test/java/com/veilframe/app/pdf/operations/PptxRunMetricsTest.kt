package com.veilframe.app.pdf.operations

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextPaint
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PptxRunMetricsTest {
    @Test fun fixedPointSpacingUsesSavedBaselineAdvanceAcrossDifferentFontMetrics() {
        val tops=listOf(0,22,55,79)
        val baselines=listOf(15,45,70)
        val result=PptxTextLayout.fixedLines(tops,baselines,30.5f)
        val shifted=baselines.mapIndexed { i,v -> v+result[i].shift }
        assertEquals(30.5f,shifted[1]-shifted[0],0.001f)
        assertEquals(30.5f,shifted[2]-shifted[1],0.001f)
        assertEquals(0f,result.minOf { it.top },0.001f)
        assertEquals(33f,result[1].bottom-result[1].top,0.001f)
        assertThrows(OfficeTextEncodingException::class.java) {
            PptxTextLayout.fixedLines(tops,baselines,Float.NaN)
        }
    }

    @Test fun fractionalSizeAndAbsoluteTrackingUseSameDrawAndMeasureState() {
        val span=PptxTextLayout.RunMetricsSpan(12.25f,1.5f)
        val measure=TextPaint()
        val draw=TextPaint()
        span.updateMeasureState(measure)
        span.updateDrawState(draw)
        assertEquals(12.25f,measure.textSize,0f)
        assertEquals(12.25f,draw.textSize,0f)
        assertEquals(1.5f,measure.letterSpacing*measure.textSize,0.001f)
        assertEquals(measure.letterSpacing,draw.letterSpacing,0f)
        assertThrows(OfficeTextEncodingException::class.java) {
            PptxTextLayout.attributed(listOf(PptxTextLayout.Run("a",12f,Color.BLACK,trackingPx=Float.NaN)))
        }
    }

    @Test fun bundledMetricCompatibleOfficeFontsResolveForAllStyles() {
        val ctx = RuntimeEnvironment.getApplication()
        PptxTextLayout.initPlatformFonts(ctx)
        for (family in listOf("Calibri", "Calibri Light", "Cambria", "Arial", "Liberation Sans")) {
            val reg = PptxTextLayout.resolveOfficeCompatibleFace(family, bold = false, italic = false)
            val bold = PptxTextLayout.resolveOfficeCompatibleFace(family, bold = true, italic = false)
            val italic = PptxTextLayout.resolveOfficeCompatibleFace(family, bold = false, italic = true)
            val boldItalic = PptxTextLayout.resolveOfficeCompatibleFace(family, bold = true, italic = true)
            assertNotNull("Expected bundled typeface for $family regular", reg)
            assertNotNull("Expected bundled typeface for $family bold", bold)
            assertNotNull("Expected bundled typeface for $family italic", italic)
            assertNotNull("Expected bundled typeface for $family boldItalic", boldItalic)
            assertNotSame(reg, bold)
            assertNotSame(reg, italic)
        }
        val calibri = PptxTextLayout.resolveOfficeCompatibleFace("Calibri", false, false)!!
        val cambria = PptxTextLayout.resolveOfficeCompatibleFace("Cambria", false, false)!!
        val arial = PptxTextLayout.resolveOfficeCompatibleFace("Arial", false, false)!!
        assertNotSame(calibri, cambria)
        assertNotSame(calibri, arial)
    }
}
