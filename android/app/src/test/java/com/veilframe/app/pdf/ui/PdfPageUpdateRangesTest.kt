package com.veilframe.app.pdf.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfPageUpdateRangesTest {
    @Test fun unchangedMarksDoNotInvalidateRows() {
        assertEquals(emptyList<IntRange>(), changedPdfPageRanges(listOf(3, 1, 2), setOf(1), setOf(1)))
    }
    @Test fun rangesFollowReorderedPagesAndCoalesceAdjacentChanges() {
        assertEquals(listOf(0..1, 3..3), changedPdfPageRanges(listOf(4, 2, 1, 3), setOf(2), setOf(4, 3)))
    }
    @Test fun largeBulkSelectionAndEmptyDocument() {
        assertEquals(listOf(0..9999), changedPdfPageRanges((1..10000).toList(), emptySet(), (1..10000).toSet()))
        assertEquals(emptyList<IntRange>(), changedPdfPageRanges(emptyList(), emptySet(), setOf(1)))
    }
}
