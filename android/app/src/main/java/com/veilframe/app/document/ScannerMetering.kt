package com.veilframe.app.document

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** One preview stream. Camera2 publishes from its callback thread, the shutter reads on main. */
internal class ScannerMetering(
    private val fixedFocus: Boolean = false,
    private val legacy: Boolean = false,
    private val realtimeTimestamps: Boolean = false,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class Reading(
        val timeMs: Long,
        val settled: Boolean,
        val previousMs: Long?,
        val needsLight: Boolean,
    )

    private val latest = MutableStateFlow<Reading?>(null)
    private var lastFrame = -1L
    private var lastStarted = -1L
    private var invalidatedAt = -1L

    @Synchronized
    fun frameStarted(frame: Long) {
        lastStarted = maxOf(lastStarted, frame)
    }

    @Synchronized
    fun invalidate() {
        // Discard in-flight results even when the sensor uses a different timebase.
        lastFrame = maxOf(lastFrame, lastStarted)
        invalidatedAt = nowMs()
        latest.value = null
    }

    fun observe(result: CaptureResult) {
        // Only REALTIME sensor timestamps share elapsedRealtime's timebase.
        val timestamp = if (realtimeTimestamps) result.get(CaptureResult.SENSOR_TIMESTAMP) else null
        observe(
            frame = result.frameNumber,
            af = result.get(CaptureResult.CONTROL_AF_STATE),
            ae = result.get(CaptureResult.CONTROL_AE_STATE),
            lens = result.get(CaptureResult.LENS_STATE),
            afMode = result.get(CaptureResult.CONTROL_AF_MODE),
            aeMode = result.get(CaptureResult.CONTROL_AE_MODE),
            sensorTimeMs = timestamp?.div(1_000_000L),
        )
    }

    @Synchronized
    fun observe(
        frame: Long,
        af: Int?,
        ae: Int?,
        lens: Int? = null,
        afMode: Int? = null,
        aeMode: Int? = null,
        sensorTimeMs: Long? = null,
    ) {
        if (frame <= lastFrame) return
        lastFrame = frame
        val now = nowMs()
        val time = sensorTimeMs ?: now
        if (time <= invalidatedAt || time > now) {
            latest.value = null
            return
        }

        // Fixed-focus lenses have no AF cycle. LEGACY cameras can omit AF/AE states.
        // An explicit scan or failed lock always wins, even on those cameras.
        val focus = when (af) {
            CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED,
            CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED -> true
            null, CameraMetadata.CONTROL_AF_STATE_INACTIVE ->
                fixedFocus || afMode == CameraMetadata.CONTROL_AF_MODE_EDOF || (legacy && af == null)
            else -> false
        }
        val exposure = when (ae) {
            CameraMetadata.CONTROL_AE_STATE_CONVERGED, CameraMetadata.CONTROL_AE_STATE_LOCKED -> true
            null, CameraMetadata.CONTROL_AE_STATE_INACTIVE ->
                aeMode == CameraMetadata.CONTROL_AE_MODE_OFF || (legacy && ae == null)
            else -> false
        }
        val prior = latest.value
        val settled = focus && exposure && lens != CameraMetadata.LENS_STATE_MOVING
        latest.value = Reading(
            timeMs = time,
            settled = settled,
            previousMs = prior?.takeIf { it.settled && it.timeMs < time }?.timeMs,
            needsLight = ae == CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED,
        )
    }

    fun needsLight(): Boolean {
        val reading = latest.value ?: return false
        return reading.needsLight && nowMs() - reading.timeMs in 0L..MAX_AGE_MS
    }

    // Require two distinct recent, jointly settled results. A steady document outline
    // alone says nothing about lens motion or exposure.
    fun isReady(): Boolean {
        val reading = latest.value ?: return false
        val previous = reading.previousMs ?: return false
        return reading.settled && nowMs() - previous in 0L..MAX_AGE_MS
    }

    suspend fun awaitReady(tappedAt: Long): Boolean {
        val remaining = MAX_WAIT_MS - (nowMs() - tappedAt)
        if (remaining <= 0L) return false
        if (isReady()) return true
        // Wake on preview results without polling, restarting AF or extending the tap budget.
        return withTimeoutOrNull(remaining) {
            latest.first { isReady() }
            true
        } == true && nowMs() - tappedAt < MAX_WAIT_MS && isReady()
    }

    private companion object {
        const val MAX_AGE_MS = 200L
        const val MAX_WAIT_MS = 250L
    }
}
