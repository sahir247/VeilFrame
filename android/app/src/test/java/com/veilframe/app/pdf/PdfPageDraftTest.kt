package com.veilframe.app.pdf

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class PdfPageDraftTest {
    @Test fun acceptsExactPermutationAndEmptySelection() {
        assertTrue(PdfPageDraft(3, listOf(3, 1, 2)).matches(3, true))
        assertTrue(PdfPageDraft(3, emptyList()).matches(3, false))
    }
    @Test fun rejectsChangedCountDuplicatesAndIncompletePermutation() {
        assertFalse(PdfPageDraft(3, listOf(1)).matches(4, false))
        assertFalse(PdfPageDraft(3, listOf(2, 2)).matches(3, false))
        assertFalse(PdfPageDraft(3, listOf(2, 1)).matches(3, true))
        assertFalse(PdfPageDraft(3, listOf(4)).matches(3, false))
    }
}
