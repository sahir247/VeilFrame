package com.veilframe.app.ui.preview

import org.junit.Assert.assertEquals
import org.junit.Test

class ResponsivePreviewFrameTest {
    @Test fun comparisonFollowsColumnWidth() {
        assertEquals(120, comparisonPreviewHeight(160, 700))
        assertEquals(225, comparisonPreviewHeight(300, 900))
    }
    @Test fun landscapeAndSplitWindowCapHeight() {
        assertEquals(112, comparisonPreviewHeight(600, 280))
        assertEquals(0, comparisonPreviewHeight(0, 280))
    }
}
