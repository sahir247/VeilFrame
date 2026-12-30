package com.veilframe.app.ui.compose.qr

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrColorPickerContrastAndAdaptiveTest {

    @Test
    fun `black on white gives 21 to 1 contrast`() {
        val ratio = calculateWcagContrast(Color.BLACK, Color.WHITE)
        assertEquals(21f, ratio, 0.05f)
    }

    @Test
    fun `identical colors give 1 to 1 contrast`() {
        val ratio = calculateWcagContrast(0xFF39C5BC.toInt(), 0xFF39C5BC.toInt())
        assertEquals(1f, ratio, 0.01f)
    }

    @Test
    fun `mid gray on white falls below 4_5 AA threshold`() {
        val ratio = calculateWcagContrast(0xFF94A3B8.toInt(), Color.WHITE)
        assertTrue("Expected low contrast ratio < 4.5, got $ratio", ratio < 4.5f)
    }
}
