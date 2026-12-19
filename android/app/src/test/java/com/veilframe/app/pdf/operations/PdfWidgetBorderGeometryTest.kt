package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test

class PdfWidgetBorderGeometryTest {
    @Test fun independentRadiiAreClampedToHalfExtents() {
        assertEquals(8f to 4f, PdfWidgetBorderGeometry.radii(100f, 20f, 8f, 4f))
        assertEquals(50f to 10f, PdfWidgetBorderGeometry.radii(100f, 20f, 300f, 60f))
        assertEquals(0f to 0f, PdfWidgetBorderGeometry.radii(100f, 20f, 0f, 0f))
    }
    @Test fun rejectsInvalidGeometry() {
        assertThrows(IllegalArgumentException::class.java) { PdfWidgetBorderGeometry.radii(100f, 20f, -1f, 2f) }
        assertThrows(IllegalArgumentException::class.java) { PdfWidgetBorderGeometry.radii(100f, 20f, Float.NaN, 2f) }
    }
    @Test fun contentInsetKeepsCornersInsidePaintedEllipse() {
        assertEquals(2f, PdfWidgetBorderGeometry.contentInset(100f, 20f, 0f, 0f, 2f))
        val equal = PdfWidgetBorderGeometry.contentInset(100f, 40f, 10f, 10f, 2f)
        assertEquals(2f + 8f * (1f - kotlin.math.sqrt(.5f)), equal, .0001f)
        val unequal = PdfWidgetBorderGeometry.contentInset(100f, 20f, 40f, 8f, 2f)
        val dx = (1f - (unequal - 2f) / 38f).coerceAtLeast(0f)
        val dy = (1f - (unequal - 2f) / 6f).coerceAtLeast(0f)
        assertTrue(dx * dx + dy * dy <= 1.000001f)
        assertTrue(unequal < 8f)
    }
}
