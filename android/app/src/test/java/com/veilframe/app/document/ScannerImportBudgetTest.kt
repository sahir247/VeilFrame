package com.veilframe.app.document

import org.junit.Assert.*
import org.junit.Test

class ScannerImportBudgetTest {
    @Test fun fullResolutionAdmissionRejectsOversizedAndOverflowingDimensions() {
        assertTrue(ScannerImportBudget.accepts(4000, 3000, 48_000_000))
        assertFalse(ScannerImportBudget.accepts(4000, 3000, 47_999_999))
        assertFalse(ScannerImportBudget.accepts(8000, 8000, Long.MAX_VALUE))
        assertFalse(ScannerImportBudget.accepts(Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE))
        assertFalse(ScannerImportBudget.accepts(0, 20, 1000))
    }

    @Test fun batchBudgetReservesHeapForOtherWork() {
        assertEquals(64L * 1024 * 1024, ScannerImportBudget.initial(256L * 1024 * 1024))
        assertEquals(128L * 1024 * 1024, ScannerImportBudget.initial(1024L * 1024 * 1024))
        assertEquals(0L, ScannerImportBudget.initial(0))
    }
}
