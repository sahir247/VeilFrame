package com.veilframe.app.document

import org.junit.Assert.*
import org.junit.Test

class ScannerPreviewEpochTest {
    @Test fun delayedDecodeCannotReplaceSelectionOrClearedPreview() {
        val epoch = ScannerPreviewEpoch()
        val first = epoch.advance()
        val second = epoch.advance()
        assertFalse(epoch.matches(first))
        assertTrue(epoch.matches(second))
        epoch.advance()
        assertFalse(epoch.matches(second))
    }
}
