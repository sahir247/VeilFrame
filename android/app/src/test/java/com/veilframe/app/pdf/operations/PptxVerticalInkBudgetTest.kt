package com.veilframe.app.pdf.operations

import org.junit.Assert.assertThrows
import org.junit.Test

class PptxVerticalInkBudgetTest {
    @Test fun cumulativePixelWorkCannotExceedBudget() {
        val budget=PptxVerticalText.InkBudget(100)
        budget.charge(40)
        budget.charge(60)
        assertThrows(OfficeTextEncodingException::class.java) { budget.charge(1) }
    }

    @Test fun malformedOrHugeChargesDoNotConsumeBudget() {
        val budget=PptxVerticalText.InkBudget(100)
        assertThrows(OfficeTextEncodingException::class.java) { budget.charge(0) }
        assertThrows(OfficeTextEncodingException::class.java) { budget.charge(Long.MAX_VALUE) }
        budget.charge(100)
    }
}
