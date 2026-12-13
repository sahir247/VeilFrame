package com.veilframe.app.cv.motion

import kotlin.math.roundToInt

/**
 * Resolution bounding for Motion Lab interpolation pipelines (both RIFE and Optical Flow).
 * Caps the long edge at exact [MAX_EDGE] (1920 px) preserving aspect ratio rather than
 * dropping oversized inputs (e.g. 2000 px) down to the next power of two (1000 px).
 */
object MotionLabFrameSampling {
    const val MAX_EDGE = 1920
    private const val MAX_SAMPLE = 64

    fun fitWithinMaxEdge(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        require(width > 0 && height > 0) { "Invalid video frame dimensions" }
        require(maxEdge >= 2) { "Invalid maxEdge cap" }
        val larger = maxOf(width, height)
        require(larger <= 65536) { "Source video exceeds safe decoder bounds" }
        if (larger <= maxEdge) return width to height
        return if (width >= height) {
            val scaledH = (height.toDouble() * maxEdge / width.toDouble()).roundToInt().coerceAtLeast(2)
            maxEdge to scaledH
        } else {
            val scaledW = (width.toDouble() * maxEdge / height.toDouble()).roundToInt().coerceAtLeast(2)
            scaledW to maxEdge
        }
    }

    /** Legacy power-of-two sample factor retained for BitmapFactory subsampling callers. */
    fun sampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0) { "Invalid video frame dimensions" }
        var sample = 1
        val larger = maxOf(width, height).toLong()
        while ((larger + sample - 1L) / sample > MAX_EDGE) {
            check(sample < MAX_SAMPLE) {
                "Source video exceeds safe RIFE decoder sampling capacity"
            }
            sample *= 2
        }
        return sample
    }
}
