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

    @Test fun pickerOwnsResultUntilCancellationOrDecodeCompletes() {
        val gate = QrCameraRequestGate()
        val camera = gate.begin()
        val first = gate.beginGallery()
        assertFalse(gate.isCurrent(camera))
        val replacement = gate.beginGallery()
        assertFalse(gate.finishGallery(first))
        assertFalse(gate.isCurrent(camera))
        assertTrue(gate.finishGallery(replacement))
        assertTrue(gate.isCurrent(camera))
        assertFalse(gate.finishGallery(replacement))
    }

    @Test fun galleryCompletionCannotCreateALiveCameraOrOutliveScanMode() {
        val gate = QrCameraRequestGate()
        val withoutCamera = gate.beginGallery()
        assertTrue(gate.finishGallery(withoutCamera))
        assertFalse(gate.isCurrent(gate.currentToken))
        val pending = gate.beginGallery()
        gate.retire()
        assertFalse(gate.finishGallery(pending))
    }
}
