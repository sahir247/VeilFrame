package com.veilframe.app.qr.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCameraRequestGateTest {
    @Test fun leavingScanInvalidatesPendingProviderAndScannerCallbacks() {
        val gate = QrCameraRequestGate()
        val initial = gate.begin()
        assertTrue(gate.isCurrent(initial))
        gate.retire()
        assertFalse(gate.isCurrent(initial))
        assertFalse(gate.isCurrent(gate.currentToken))
    }

    @Test fun reopeningOrRetryingCannotAcceptAnOldRequest() {
        val gate = QrCameraRequestGate()
        val initial = gate.begin()
        gate.retire()
        val retry = gate.begin()
        assertFalse(gate.isCurrent(initial))
        assertTrue(gate.isCurrent(retry))
    }
}
