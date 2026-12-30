package com.veilframe.app.cv.document

import kotlin.math.sqrt

/**
 * QuadStabilizer — Phase-3 temporal stabilization for live document detection.
 *
 * Root problem (production-readiness audit): per-frame QuadDetector output
 * jitters — frame 1 quad A, frame 2 quad B, frame 3 nothing, frame 4 quad C —
 * so the overlay flickers and "detected" never means "hold still and shoot".
 *
 * Model:
 *   raw quad ──matches previous?──► EMA-smooth corners (alpha), hits++
 *                 │ no / null
 *                 ▼
 *             restart tracking (hits = 1) or SEARCHING (null)
 *
 *   SEARCHING → no plausible quad this frame
 *   TRACKING  → quad acquired, still converging (hits < stableHits)
 *   STABLE    → smoothed quad held for [stableHits] consecutive matched frames
 *
 * Corners are ordered TL, TR, BR, BL by QuadDetector, so corner-wise matching
 * needs no re-assignment. Tolerance is expressed in ANALYSIS-frame pixels
 * (frames are decimated to ≤1024px before detection).
 *
 * Pure Kotlin/OpenCV-point math — unit-testable on the JVM, no Android deps
 * beyond org.opencv.core.Point.
 */
class QuadStabilizer(
    /** EMA weight of the newest frame while acquiring (higher = snappier). */
    private val alpha: Float = 0.24f,
    /** Max single-corner distance (analysis px) under which a quad continues the track. */
    private val matchTolerancePx: Double = 36.0,
    /** Consecutive matched frames before STABLE. */
    private val stableHits: Int = 6,
    /** Maximum consecutive frames without detection before resetting track. */
    private val maxConsecutiveMisses: Int = 4,
    /** Maximum duration in ms a stale track can be held before expiring. */
    private val maxAgeMs: Long = 700L,
    /** Per-corner micro-jitter deadband (analysis px) held completely frozen while locked. */
    private val deadbandPx: Double = 2.5,
    /** Lower EMA weight applied once locked in STABLE so edges feel glued to paper. */
    private val stableAlpha: Float = alpha.coerceAtMost(0.14f),
    /** Missed frames tolerated while keeping STABLE state before dropping to TRACKING. */
    private val holdStableMisses: Int = 0,
    /** Consecutive matching outlier frames required to abandon an active track (rejects 1-frame glitches). */
    private val outlierResetFrames: Int = 1,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
) {

    enum class State { SEARCHING, TRACKING, STABLE }

    var state: State = State.SEARCHING
        private set

    /** True if the returned quad was carried over from a previous frame rather than observed freshly. */
    var isPredicted: Boolean = false
        private set

    private var smoothed: Array<DoubleArray>? = null
    private var pendingCandidate: Array<DoubleArray>? = null
    private var pendingCount = 0
    private var hits = 0
    private var consecutiveMisses = 0
    private var lastDetectionTimestampMs = 0L

    /**
     * Feeds one frame's detection result.
     * @param raw 4 ordered corners, or null/other-size when nothing was found.
     * @return the smoothed quad (4 points) while tracking/stable, else null.
     */
    fun update(raw: List<org.opencv.core.Point>?): List<org.opencv.core.Point>? {
        val now = timeProvider()
        if (raw == null || raw.size != 4) {
            consecutiveMisses++
            pendingCandidate = null
            pendingCount = 0
            val ageMs = if (lastDetectionTimestampMs > 0L) now - lastDetectionTimestampMs else Long.MAX_VALUE
            // Hold briefly across transient detector blips so the overlay doesn't flicker;
            // consecutive misses > maxConsecutiveMisses or elapsed time > maxAgeMs reset cleanly.
            if (smoothed != null && hits > 0 && consecutiveMisses <= maxConsecutiveMisses && ageMs <= maxAgeMs) {
                val stayStable = state == State.STABLE && consecutiveMisses <= holdStableMisses
                if (!stayStable) {
                    hits = (hits - 1).coerceAtLeast(1)
                    state = State.TRACKING
                }
                isPredicted = true
                return smoothed?.let { toPoints(it) }
            }
            reset()
            return null
        }

        consecutiveMisses = 0
        lastDetectionTimestampMs = now
        isPredicted = false

        val prev = smoothed
        if (prev == null) {
            smoothed = toArray(raw)
            pendingCandidate = null
            pendingCount = 0
            hits = 1
            state = State.TRACKING
        } else if (!matches(prev, raw)) {
            if (outlierResetFrames > 1 && hits >= 2) {
                // Reject isolated 1-frame detector teleports: require consecutive matching
                // jumped frames before discarding the active steady track.
                val pending = pendingCandidate
                if (pending != null && matches(pending, raw)) {
                    pendingCount++
                    for (i in 0 until 4) {
                        pending[i][0] = 0.5 * pending[i][0] + 0.5 * raw[i].x
                        pending[i][1] = 0.5 * pending[i][1] + 0.5 * raw[i].y
                    }
                } else {
                    pendingCandidate = toArray(raw)
                    pendingCount = 1
                }
                if (pendingCount >= outlierResetFrames) {
                    smoothed = pendingCandidate
                    pendingCandidate = null
                    pendingCount = 0
                    hits = 1
                    state = State.TRACKING
                } else {
                    isPredicted = true
                }
            } else {
                smoothed = toArray(raw)
                pendingCandidate = null
                pendingCount = 0
                hits = 1
                state = State.TRACKING
            }
        } else {
            pendingCandidate = null
            pendingCount = 0
            val curAlpha = if (state == State.STABLE) stableAlpha else alpha
            for (i in 0 until 4) {
                val dx = raw[i].x - prev[i][0]
                val dy = raw[i].y - prev[i][1]
                // Freeze corners inside the deadband so a steady page stays rock-solid.
                if (sqrt(dx * dx + dy * dy) > deadbandPx) {
                    prev[i][0] += curAlpha * dx
                    prev[i][1] += curAlpha * dy
                }
            }
            hits++
            state = if (hits >= stableHits) State.STABLE else State.TRACKING
        }
        return smoothed?.let { toPoints(it) }
    }

    fun reset() {
        smoothed = null
        pendingCandidate = null
        pendingCount = 0
        hits = 0
        consecutiveMisses = 0
        lastDetectionTimestampMs = 0L
        isPredicted = false
        state = State.SEARCHING
    }

    private fun toArray(raw: List<org.opencv.core.Point>): Array<DoubleArray> = arrayOf(
        doubleArrayOf(raw[0].x, raw[0].y),
        doubleArrayOf(raw[1].x, raw[1].y),
        doubleArrayOf(raw[2].x, raw[2].y),
        doubleArrayOf(raw[3].x, raw[3].y),
    )

    private fun matches(prev: Array<DoubleArray>, raw: List<org.opencv.core.Point>): Boolean {
        for (i in 0 until 4) {
            val dx = prev[i][0] - raw[i].x
            val dy = prev[i][1] - raw[i].y
            if (sqrt(dx * dx + dy * dy) > matchTolerancePx) return false
        }
        return true
    }

    fun updateQuad(rawQuad: com.veilframe.app.cv.geometry.Quad?): com.veilframe.app.cv.geometry.Quad? {
        val cvPts: List<org.opencv.core.Point>? = if (rawQuad != null) {
            listOf(
                org.opencv.core.Point(rawQuad.topLeft.x, rawQuad.topLeft.y),
                org.opencv.core.Point(rawQuad.topRight.x, rawQuad.topRight.y),
                org.opencv.core.Point(rawQuad.bottomRight.x, rawQuad.bottomRight.y),
                org.opencv.core.Point(rawQuad.bottomLeft.x, rawQuad.bottomLeft.y)
            )
        } else null
        val res = update(cvPts)
        return if (res != null && res.size == 4) {
            com.veilframe.app.cv.geometry.createQuad(res.map { com.veilframe.app.cv.geometry.Point(it.x, it.y) })
        } else null
    }

    private fun toPoints(pts: Array<DoubleArray>): List<org.opencv.core.Point> =
        pts.map { org.opencv.core.Point(it[0], it[1]) }
}

fun lerp(a: com.veilframe.app.cv.geometry.Point, b: com.veilframe.app.cv.geometry.Point, alpha: Float): com.veilframe.app.cv.geometry.Point {
    return com.veilframe.app.cv.geometry.Point(
        x = a.x + alpha * (b.x - a.x),
        y = a.y + alpha * (b.y - a.y)
    )
}

fun lerpQuad(a: com.veilframe.app.cv.geometry.Quad, b: com.veilframe.app.cv.geometry.Quad, alpha: Float): com.veilframe.app.cv.geometry.Quad {
    return com.veilframe.app.cv.geometry.Quad(
        topLeft = lerp(a.topLeft, b.topLeft, alpha),
        topRight = lerp(a.topRight, b.topRight, alpha),
        bottomRight = lerp(a.bottomRight, b.bottomRight, alpha),
        bottomLeft = lerp(a.bottomLeft, b.bottomLeft, alpha),
    )
}
