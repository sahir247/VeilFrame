package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PptxSmartArtConstraintsTest {
    private fun k(n: String,p: String)=PptxSmartArtConstraints.Key(n,p)
    private fun e(n: String,p: String,source: String,ref: String,factor: Double=1.0)=
        PptxSmartArtConstraints.Equation(k(n,p),k(source,ref),factor)
    private fun zero(n: String,p: String)=PptxSmartArtConstraints.Equation(k(n,p),null)
    @Test fun resolvesSiblingReferencesAndDerivesEdgesFromCenters() {
        val rules=listOf(e("detail","l","header","r"),e("detail","r","","r"),
            e("detail","ctrY","","ctrY"),e("detail","h","","h",.5),
            zero("header","l"),zero("header","t"),e("header","w","","w",.25),e("header","h","","h"))
        val r=PptxSmartArtConstraints.solve(800.0,400.0,listOf("header","detail"),rules)
        assertEquals(PptxSmartArtLayout.Box(0.0,0.0,200.0,400.0),r["header"])
        assertEquals(PptxSmartArtLayout.Box(200.0,100.0,600.0,200.0),r["detail"])
    }
    @Test fun refusesCyclesContradictionsAndMissingDimensions() {
        val base=listOf(zero("a","l"),zero("a","t"),e("a","w","","w"),e("a","h","","h"))
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),base+e("a","r","","w",.5))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),base.dropLast(1))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a","b"),listOf(e("a","w","b","w"),e("b","w","a","w")))
        }
    }
}
