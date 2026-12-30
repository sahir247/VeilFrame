package com.veilframe.app.document

import org.junit.Assert.*
import org.junit.Test

class ScannerThumbnailRowTest {
    @Test fun selectionAndReorderChangeContentButNotIdentity() {
        val page = ScannerThumbnailRow("s", "p", 0)
        val moved = page.copy(index = 1, selected = true)
        assertTrue(ScannerThumbnailRowDiff.areItemsTheSame(page, moved))
        assertFalse(ScannerThumbnailRowDiff.areContentsTheSame(page, moved))
        assertFalse(ScannerThumbnailRowDiff.areItemsTheSame(page, page.copy(sessionId = "other")))
        assertFalse(ScannerThumbnailRowDiff.areItemsTheSame(page, page.copy(pageId = null)))
    }

    @Test fun sampleSizeBoundsLargePortraitAndLandscapeImages() {
        assertEquals(1, ScannerThumbnailDecoder.sampleSize(200, 100))
        assertEquals(16, ScannerThumbnailDecoder.sampleSize(4000, 3000))
        assertEquals(32, ScannerThumbnailDecoder.sampleSize(3000, 8000))
        assertEquals(1, ScannerThumbnailDecoder.sampleSize(-1, -1))
    }
}
