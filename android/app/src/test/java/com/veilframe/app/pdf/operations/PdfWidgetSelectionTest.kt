package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test

class PdfWidgetSelectionTest {
    @Test fun combUsesWholeCellAlignment() {
        assertEquals(0, PdfWidgetSelection.combStart(8, 3, 0))
        assertEquals(2, PdfWidgetSelection.combStart(8, 3, 1))
        assertEquals(5, PdfWidgetSelection.combStart(8, 3, 2))
        assertEquals(0, PdfWidgetSelection.combStart(3, 3, 2))
    }

    @Test fun duplicateExportsUseMatchingSavedIndexWithoutHighlightingFirst() {
        val exports = listOf("A", "A", "B")
        val displays = listOf("First", "Second", "Third")
        assertEquals(setOf(1), PdfWidgetSelection.selectedIndices(exports, displays, listOf("A"), listOf(1)))
        assertEquals("Second", PdfWidgetSelection.comboDisplay(exports, displays, "A", listOf(1), false))
        assertEquals(setOf(0, 1), PdfWidgetSelection.selectedIndices(exports, displays, listOf("A", "A"), listOf(0, 1)))
    }

    @Test fun unambiguousValueOverridesStaleIndexAndEmptyValueClearsSelection() {
        val values = listOf("A", "B")
        assertEquals(setOf(1), PdfWidgetSelection.selectedIndices(values, values, listOf("B"), listOf(0)))
        assertEquals(emptySet<Int>(), PdfWidgetSelection.selectedIndices(values, values, emptyList(), listOf(0)))
        assertEquals("custom", PdfWidgetSelection.comboDisplay(values, values, "custom", emptyList(), true))
    }

    @Test fun ambiguousOrInvalidIndicesFailClosed() {
        val exports = listOf("A", "A")
        val displays = listOf("First", "Second")
        assertThrows(IllegalArgumentException::class.java) {
            PdfWidgetSelection.selectedIndices(exports, displays, listOf("A"), emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PdfWidgetSelection.selectedIndices(exports, displays, listOf("A"), listOf(2))
        }
    }
}
