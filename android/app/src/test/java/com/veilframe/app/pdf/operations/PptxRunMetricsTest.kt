package com.veilframe.app.pdf.operations

import android.graphics.Color
import android.text.TextPaint
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PptxRunMetricsTest {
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
}
