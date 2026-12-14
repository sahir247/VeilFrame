package com.veilframe.app.pdf

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class PdfPageDraftTest {
    @Test fun validatesModeSpecificOptionsWithoutPersistingSecrets() {
        assertTrue(PdfPageDraft(3, listOf(1), "RANGES", "1-2").hasValidOptions("SPLIT"))
        assertTrue(PdfPageDraft(3, listOf(2), "270").hasValidOptions("ROTATE"))
        assertTrue(PdfPageDraft(3, listOf(3, 2, 1), "MANUAL").hasValidOptions("REORDER"))
        assertFalse(PdfPageDraft(3, listOf(1), "RANGES", "1".repeat(4097)).hasValidOptions("SPLIT"))
        assertFalse(PdfPageDraft(3, listOf(1), "270", "unexpected").hasValidOptions("ROTATE"))
        assertFalse(PdfPageDraft(3, listOf(1), "270").hasValidOptions("DELETE"))
        assertFalse(PdfPageDraft(3, listOf(1), "ALL").hasValidOptions("LOCK"))
    }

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
