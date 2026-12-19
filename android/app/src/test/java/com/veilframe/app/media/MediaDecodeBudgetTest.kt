package com.veilframe.app.media
import org.junit.Assert.*
import org.junit.Test

class MediaDecodeBudgetTest {
    @Test fun oddDimensionsAreRoundedUpBeforeAdmission() {
        assertEquals(4, MediaDecodeBudget.sample(5, 5, 8))
        assertEquals(2, MediaDecodeBudget.sample(4097, 4097, 16_000_000))
        assertEquals(1, MediaDecodeBudget.sample(100, 100, 10000))
    }
    @Test fun extremeAspectRatioAndInvalidCapDoNotOverflow() {
        assertEquals(4, MediaDecodeBudget.sample(9, 1, 3))
        assertThrows(IllegalArgumentException::class.java) { MediaDecodeBudget.sample(1, 1, 0) }
        assertThrows(IllegalArgumentException::class.java) { MediaDecodeBudget.sample(Int.MAX_VALUE, Int.MAX_VALUE, 1) }
    }
}
