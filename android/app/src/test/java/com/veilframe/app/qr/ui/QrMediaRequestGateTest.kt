package com.veilframe.app.qr.ui

import org.junit.Assert.*
import org.junit.Test

class QrMediaRequestGateTest {
    @Test fun replacementAndRemovalCannotAdoptStaleResults() {
        val gate = QrMediaRequestGate()
        val first = gate.begin(QrMediaSlot.LOGO)
        val second = gate.begin(QrMediaSlot.LOGO)
        val source = gate.begin(QrMediaSlot.SOURCE)
        gate.finish(QrMediaSlot.LOGO, first)
        assertFalse(gate.isCurrent(QrMediaSlot.LOGO, first))
        assertTrue(gate.isCurrent(QrMediaSlot.LOGO, second))
        gate.retire(QrMediaSlot.LOGO)
        assertFalse(gate.isCurrent(QrMediaSlot.LOGO, second))
        assertTrue(gate.isCurrent(QrMediaSlot.SOURCE, source))
        gate.retireAll()
        assertFalse(gate.hasPending)
        assertFalse(gate.isCurrent(QrMediaSlot.SOURCE, source))
    }

    @Test fun panoramicAndOddDimensionsRespectBothBounds() {
        assertEquals(16, qrMediaSampleSize(8192, 256, 512, 512))
        assertEquals(16, qrMediaSampleSize(256, 8192, 512, 512))
        assertEquals(2, qrMediaSampleSize(513, 512, 512, 512))
        assertEquals(1, qrMediaSampleSize(512, 512, 512, 512))
    }
}
