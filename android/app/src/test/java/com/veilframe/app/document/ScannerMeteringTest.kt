package com.veilframe.app.document

import android.hardware.camera2.CameraMetadata as Camera
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScannerMeteringTest {
    private val focused = Camera.CONTROL_AF_STATE_PASSIVE_FOCUSED
    private val exposed = Camera.CONTROL_AE_STATE_CONVERGED

    @Test fun freshStablePreviewIsImmediateAndExpiresWithoutFrames() = runTest {
        val meter = ScannerMetering { currentTime }
        meter.observe(1, focused, exposed)
        meter.observe(1, focused, exposed)
        assertFalse(meter.isReady())
        advanceTimeBy(33)
        meter.observe(2, focused, exposed)
        assertTrue(meter.isReady())
        assertTrue(meter.awaitReady(currentTime))
        assertEquals(33L, currentTime)
        advanceTimeBy(201)
        assertFalse(meter.isReady())
        meter.observe(3, focused, exposed)
        assertFalse(meter.isReady())
    }

    @Test fun settlingFinishesAtSecondGoodFrameWithoutWaitingOutTheBudget() = runTest {
        val meter = ScannerMetering { currentTime }
        val shot = async { meter.awaitReady(0) }
        runCurrent()
        advanceTimeBy(30)
        meter.observe(1, Camera.CONTROL_AF_STATE_ACTIVE_SCAN, exposed)
        advanceTimeBy(30)
        meter.observe(2, focused, Camera.CONTROL_AE_STATE_SEARCHING)
        advanceTimeBy(30)
        meter.observe(3, Camera.CONTROL_AF_STATE_FOCUSED_LOCKED, Camera.CONTROL_AE_STATE_LOCKED)
        runCurrent()
        assertFalse(shot.isCompleted)
        advanceTimeBy(30)
        meter.observe(4, Camera.CONTROL_AF_STATE_FOCUSED_LOCKED, Camera.CONTROL_AE_STATE_LOCKED)
        assertTrue(shot.await())
        assertEquals(120L, currentTime)
    }

    @Test fun movingLensFailedFocusOrExposureLossBreaksTheStreak() = runTest {
        val meter = ScannerMetering { currentTime }
        var frame = 0L
        fun observe(af: Int? = focused, ae: Int? = exposed, lens: Int? = null) {
            advanceTimeBy(10)
            meter.observe(++frame, af, ae, lens)
        }
        observe()
        observe()
        assertTrue(meter.isReady())
        observe(lens = Camera.LENS_STATE_MOVING)
        assertFalse(meter.isReady())
        for (af in listOf(null, Camera.CONTROL_AF_STATE_INACTIVE, Camera.CONTROL_AF_STATE_PASSIVE_SCAN,
            Camera.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, Camera.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)) {
            observe()
            observe(af = af)
            assertFalse(meter.isReady())
        }
        for (ae in listOf(null, Camera.CONTROL_AE_STATE_INACTIVE, Camera.CONTROL_AE_STATE_PRECAPTURE,
            Camera.CONTROL_AE_STATE_SEARCHING, Camera.CONTROL_AE_STATE_FLASH_REQUIRED)) {
            observe()
            observe(ae = ae)
            assertFalse(meter.isReady())
        }
        observe()
        assertFalse(meter.isReady())
        observe()
        assertTrue(meter.isReady())
    }

    @Test fun failureTimesOutFromTapAndLateFocusRequiresANewTap() = runTest {
        val meter = ScannerMetering { currentTime }
        advanceTimeBy(40)
        val shot = async { meter.awaitReady(0) }
        for (frame in 1L..6L) {
            advanceTimeBy(33)
            meter.observe(frame, Camera.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED, exposed)
        }
        assertFalse(shot.isCompleted)
        assertFalse(shot.await())
        assertEquals(250L, currentTime)
        meter.observe(7, focused, exposed)
        advanceTimeBy(30)
        meter.observe(8, focused, exposed)
        assertFalse(shot.await())
        assertTrue(meter.awaitReady(currentTime))
    }

    @Test fun missingResultsAndPersistentExposureHuntingCannotTriggerCapture() = runTest {
        val meter = ScannerMetering { currentTime }
        assertFalse(meter.awaitReady(currentTime))
        assertEquals(250L, currentTime)
        meter.observe(1, focused, Camera.CONTROL_AE_STATE_SEARCHING)
        assertFalse(meter.awaitReady(currentTime))
        assertEquals(500L, currentTime)
    }

    @Test fun controlEditsRejectInFlightFramesAndOutOfOrderResults() = runTest {
        val meter = ScannerMetering { currentTime }
        meter.observe(1, focused, exposed)
        advanceTimeBy(30)
        meter.observe(2, focused, exposed)
        assertTrue(meter.isReady())
        meter.invalidate()
        assertFalse(meter.isReady())
        advanceTimeBy(50)
        meter.observe(3, focused, exposed, sensorTimeMs = 25)
        meter.observe(4, focused, exposed, sensorTimeMs = 60)
        assertFalse(meter.isReady())
        meter.observe(5, focused, exposed, sensorTimeMs = 80)
        assertTrue(meter.isReady())
        meter.observe(6, Camera.CONTROL_AF_STATE_ACTIVE_SCAN, exposed)
        meter.observe(4, focused, exposed)
        meter.observe(5, focused, exposed)
        assertFalse(meter.isReady())
        meter.frameStarted(7)
        meter.invalidate()
        advanceTimeBy(30)
        meter.observe(7, focused, exposed)
        advanceTimeBy(40)
        meter.observe(8, focused, exposed)
        assertFalse(meter.isReady())
        advanceTimeBy(30)
        meter.observe(9, focused, exposed)
        assertTrue(meter.isReady())
    }

    @Test fun exposureNeedsLightOnlyWhileTheWarningIsFresh() = runTest {
        val meter = ScannerMetering { currentTime }
        meter.observe(1, focused, Camera.CONTROL_AE_STATE_FLASH_REQUIRED)
        advanceTimeBy(30)
        meter.observe(2, focused, Camera.CONTROL_AE_STATE_FLASH_REQUIRED)
        assertFalse(meter.isReady())
        assertTrue(meter.needsLight())
        advanceTimeBy(201)
        assertFalse(meter.needsLight())
    }

    @Test fun delayedMainThreadCannotSubmitAfterDeadlineOrFocusLoss() = runTest {
        var clock = 0L
        val meter = ScannerMetering { clock }
        val shot = async { meter.awaitReady(0) }
        runCurrent()
        clock = 30
        meter.observe(1, focused, exposed)
        clock = 60
        meter.observe(2, focused, exposed)
        clock = 90
        meter.observe(3, Camera.CONTROL_AF_STATE_ACTIVE_SCAN, exposed)
        runCurrent()
        assertFalse(shot.isCompleted)
        clock = 180
        meter.observe(4, focused, exposed)
        clock = 220
        meter.observe(5, focused, exposed)
        clock = 250
        assertFalse(shot.await())
        assertFalse(meter.awaitReady(0))
    }

    @Test fun fixedFocusAndLegacySupportNeverOverrideExplicitFailures() = runTest {
        val fixed = ScannerMetering(fixedFocus = true) { currentTime }
        val legacy = ScannerMetering(legacy = true) { currentTime }
        for (frame in 1L..2L) {
            advanceTimeBy(30)
            fixed.observe(frame, Camera.CONTROL_AF_STATE_INACTIVE, exposed)
            legacy.observe(frame, null, null)
        }
        assertTrue(fixed.isReady())
        assertTrue(legacy.isReady())
        advanceTimeBy(30)
        fixed.observe(3, null, Camera.CONTROL_AE_STATE_SEARCHING)
        legacy.observe(3, Camera.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, null)
        assertFalse(fixed.isReady())
        assertFalse(legacy.isReady())
    }

    @Test fun cancellationRetiresWaitEvenIfCameraContinues() = runTest {
        val meter = ScannerMetering { currentTime }
        val shot = async { meter.awaitReady(0) }
        runCurrent()
        shot.cancelAndJoin()
        meter.observe(1, focused, exposed)
        advanceTimeBy(30)
        meter.observe(2, focused, exposed)
        assertTrue(shot.isCancelled)
        assertTrue(meter.isReady())
    }
}
