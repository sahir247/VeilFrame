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

    @Test fun targetPreservesResolutionWhenPossibleAndReducesOnlyAsNeeded() {
        assertEquals(4000 to 3000, ScannerImportBudget.target(4000, 3000, 48_000_000))
        val target = requireNotNull(ScannerImportBudget.target(4000, 3000, 43_200_000))
        val area = target.first.toLong() * target.second
        assertTrue(area in 10_790_000L..10_800_000L)
        assertTrue(kotlin.math.abs(target.first.toDouble() / target.second - 4.0/3) < .001)
        assertNull(ScannerImportBudget.target(4000, 3000, 1000))
    }

    @Test fun oversizedFirstPageDoesNotConsumeLaterPageReserve() {
        val mib = 1024L * 1024
        val allowance = ScannerImportBudget.pageAllowance(64*mib, 3)
        assertEquals(64*mib - 8_000_000L, allowance)
        assertEquals(4_000_000L, ScannerImportBudget.pageAllowance(12_000_000L, 3))
        assertEquals(64*mib, ScannerImportBudget.pageAllowance(64*mib, 1))
    }

    @Test fun narrowSourceRoundingDoesNotExceedBudget() {
        assertEquals(1_000_000 to 1, ScannerImportBudget.target(Int.MAX_VALUE, 1, 4_000_000))
        assertEquals(1 to 1_000_000, ScannerImportBudget.target(1, Int.MAX_VALUE, 4_000_000))
    }

    @Test fun batchBudgetReservesHeapForOtherWork() {
        assertEquals(64L * 1024 * 1024, ScannerImportBudget.initial(256L * 1024 * 1024))
        assertEquals(128L * 1024 * 1024, ScannerImportBudget.initial(1024L * 1024 * 1024))
        assertEquals(0L, ScannerImportBudget.initial(0))
    }
}
