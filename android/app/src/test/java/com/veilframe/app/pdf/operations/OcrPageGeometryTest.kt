package com.veilframe.app.pdf.operations

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrPageGeometryTest {
    @Test fun mapsAllRotationsWithNonzeroCropOrigin() {
        val expected = listOf(
            OcrPageGeometry.Placement(30f, 260f, 1f, 0f, 40f, 64f),
            OcrPageGeometry.Placement(60f, 52f, 0f, 1f, 64f, 40f),
            OcrPageGeometry.Placement(190f, 100f, -1f, 0f, 40f, 64f),
            OcrPageGeometry.Placement(160f, 308f, 0f, -1f, 64f, 40f)
        )
        for ((i, rotation) in listOf(0,90,180,270).withIndex()) {
            val v = OcrPageGeometry(10f,20f,200f,320f,rotation,1000,800).place(100,40,300,200)
            val e = expected[i]
            assertEquals(e.x,v.x,0.001f); assertEquals(e.y,v.y,0.001f)
            assertEquals(e.ux,v.ux,0.001f); assertEquals(e.uy,v.uy,0.001f)
            // Height uses 160 of 800 pixels, not the nominal requested DPI.
            assertEquals(e.width,v.width,0.001f); assertEquals(e.height,v.height,0.001f)
        }
    }

    @org.junit.Test fun rejectsNonFiniteCropOriginsAndOverflowingEdges() {
        for(x in listOf(Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY)) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                OcrPageGeometry(x,0f,100f,100f,0,100,100)
            }
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            OcrPageGeometry(Float.MAX_VALUE,0f,Float.MAX_VALUE,100f,0,100,100)
        }
    }

    @Test fun collapsedCropAndUnderflowingWordExtentAreRejected() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            OcrPageGeometry(1e20f,0f,1f,100f,0,100,100)
        }
        val tiny=OcrPageGeometry(0f,0f,Float.MIN_VALUE,100f,0,100,100)
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            tiny.place(0,0,1,1)
        }
    }
}
