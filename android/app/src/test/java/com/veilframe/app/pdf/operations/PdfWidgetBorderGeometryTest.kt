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
}
