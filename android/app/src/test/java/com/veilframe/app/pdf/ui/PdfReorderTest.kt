package com.veilframe.app.pdf.ui

import com.veilframe.app.pdf.PdfPagePreset
import com.veilframe.app.pdf.PdfPageSequenceParser
import com.veilframe.app.pdf.movePdfItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfReorderTest {
    @Test
    fun nonAdjacentMoveInsertsAtTargetAndLeavesInputIntact() {
        val files = listOf("a", "b", "c", "d")
        val end = files.movePdfItem(0, 3)
        assertEquals(listOf("b", "c", "d", "a"), end)
        assertEquals(listOf("b", "a", "c", "d"), end.movePdfItem(3, 1))
        assertEquals(listOf("a", "b", "c", "d"), files)
        assertEquals(listOf("a", "b", "a"), listOf("a", "a", "b").movePdfItem(1, 2))
    }

    @Test
    fun manualPrefixesKeepEveryPageAndRejectInvalidEdits() {
        val input = listOf(3, 2, 1, 4, 5)
        val result = PdfPageSequenceParser.resolveOrder(5, input, "5,2")
        assertEquals(listOf(5, 2, 3, 1, 4), result)
        assertTrue(PdfPageSequenceParser.resolveOrder(5, input, "5,5,2,-1,99").isEmpty())
        assertEquals(listOf(2, 3, 1, 4, 5), result.movePdfItem(0, 4))
        assertEquals(PdfPagePreset.ODD.first(5), PdfPageSequenceParser.resolveOrder(5, emptyList(), "odd"))
        assertEquals(listOf(2, 4, 1, 3, 5), PdfPagePreset.EVEN.first(5))
        assertEquals(listOf(1), PdfPagePreset.EVEN.first(1))
    }

    @Test
    fun bulkAndSparseChangesKeepStablePageIdentities() {
        val pages = (1..10_000).toList()
        assertSame(pages, pages.movePdfItem(2, 2))
        assertSame(pages, pages.movePdfItem(0, pages.size))
        val reordered = pages.movePdfItem(1, 0).movePdfItem(9998, 9999)
        assertEquals(listOf(0, 1, 9998, 9999), pages.indices.filter { pages[it] != reordered[it] })
        assertEquals(listOf(2, 9999), reordered.filter { it in setOf(2, 9999) })
        assertEquals(pages.reversed(), PdfPageSequenceParser.resolveOrder(10_000, pages, "reverse"))
        assertEquals(pages.toSet(), PdfPagePreset.ALL.pages(10_000))
        assertTrue(PdfPagePreset.ALL.pages(0).isEmpty())
    }
}
