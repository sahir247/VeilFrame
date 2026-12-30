package com.veilframe.app.ui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryQrClassificationTest {
    @Test fun historicalProducerNamesAreRecognized() {
        assertTrue(isLegacyQrExportName("VeilFrame_QR_20261214_042500.png"))
        assertTrue(isLegacyQrExportName("VeilFrame_QR_20261214_042500 (1).svg"))
        assertTrue(isLegacyQrExportName("VeilFrame_QR_20261214_042500.pdf"))
    }
    @Test fun ordinarySvgAndSubstringAreNotQrExports() {
        assertFalse(isLegacyQrExportName("diagram.svg"))
        assertFalse(isLegacyQrExportName("qr_report.pdf"))
        assertFalse(isLegacyQrExportName("VeilFrame_QR_bad.png"))
    }
}
