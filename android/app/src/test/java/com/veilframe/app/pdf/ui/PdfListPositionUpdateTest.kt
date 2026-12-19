package com.veilframe.app.pdf.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfListPositionUpdateTest {
    @Test fun sparseLargeChangesAreCoalesced() {
        val old = (1..10_000).toList()
        val next = old.toMutableList().apply { this[0] = 2; this[1] = 1; this[9998] = 10000; this[9999] = 9999 }
        assertEquals(listOf(0..1, 9998..9999), changedPdfPositions(old, next))
    }
    @Test fun sizeChangesOnlyCompareCommonPositions() {
        assertEquals(listOf(1..1), changedPdfPositions(listOf(1, 2, 3), listOf(1, 3)))
        assertEquals(emptyList<IntRange>(), changedPdfPositions(listOf(1, 2), listOf(1, 2, 3)))
    }
    @Test fun fullReverseLeavesMiddleUnchanged() {
        assertEquals(listOf(0..4998, 5000..9998), changedPdfPositions((1..9999).toList(), (9999 downTo 1).toList()))
    }
}
