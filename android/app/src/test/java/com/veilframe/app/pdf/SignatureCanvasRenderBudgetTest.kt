package com.veilframe.app.pdf

import com.veilframe.app.pdf.ui.SignatureCanvasRenderBudget
import org.junit.Assert.*
import org.junit.Test

class SignatureCanvasRenderBudgetTest {
    @Test fun normalPageKeepsExistingPreviewScale() {
        assertEquals(952 to 1347,SignatureCanvasRenderBudget.dimensions(595,842))
    }

    @Test fun hostilePageGeometryCannotTriggerUnboundedBitmapAllocation() {
        for ((w,h) in listOf(50000 to 50000,Int.MAX_VALUE to 1,1 to Int.MAX_VALUE,100000 to 400)) {
            val (bw,bh) = SignatureCanvasRenderBudget.dimensions(w,h)
            assertTrue(bw in 1..4096 && bh in 1..4096)
            assertTrue(bw.toLong()*bh <= 4_000_000)
        }
        assertThrows(IllegalArgumentException::class.java) { SignatureCanvasRenderBudget.dimensions(0,100) }
    }

    @Test fun giantPdfPreviewFitsCacheAndRetriesAtLowerResolution() {
        val sizes=SignatureCanvasRenderBudget.attempts(12000,8000,8192)
        assertTrue(sizes.size>1)
        assertTrue(sizes.all { (w,h)-> w.toLong()*h*4<=4L*1024*1024 })
        val tried=mutableListOf<Pair<Int,Int>>()
        val result=SignatureCanvasRenderBudget.renderWithFallback(sizes) { size ->
            tried.add(size)
            if(tried.size==1) throw OutOfMemoryError("fixture")
            size
        }
        assertEquals(sizes[1],result)
        assertEquals(sizes.take(2),tried)
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            SignatureCanvasRenderBudget.renderWithFallback(sizes) { throw kotlinx.coroutines.CancellationException("cancel") }
        }
        val thin=SignatureCanvasRenderBudget.dimensions(1,Int.MAX_VALUE,20)
        assertTrue(thin.first.toLong()*thin.second<=20)
    }
}
