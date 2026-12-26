package com.veilframe.app.cv.motion

import java.util.AbstractList
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Timestamp-aware interpolation: explicit CFR grid or cadence-preserving VFR multipliers.
 *
 * Uses lazy sequence views backed by a single primitive timestamp array so multi-hour clips
 * never materialize millions of boxed [Double] or [Long] lists up front.
 */
object MotionLabTimingContract {
    const val MAX_SOURCE_FRAMES = 500_000
    const val MAX_DURATION_MS = 21_600_000L
    const val MAX_OUTPUT_FRAMES = 2_000_000
    private const val MAX_GAP_US = 1_000_000L

    data class Plan(
        val sourceFrames: Int,
        val sourceFps: Double,
        val multiplier: Int,
        val outputFps: Double,
        val expectedOutputFrames: Int,
        val pairFractions: List<List<Double>>,
        val tailFrames: Int,
        val variableCadence: Boolean,
        val preservedPresentationUs: List<Long> = emptyList(),
        val preservedDurationUs: Long? = null
    ) {
        /** Streams fractions for source interval `[pairIndex, pairIndex + 1]` without list or lambda allocation. */
        inline fun forEachPairFraction(pairIndex: Int, consumer: (Double) -> Unit) {
            when (val m = pairFractions) {
                is VfrStreamingFractionMatrix -> {
                    val left = m.boundariesUs[pairIndex]
                    val right = m.boundariesUs[pairIndex + 1]
                    val deltaLong = right - left
                    val delta = deltaLong.toDouble()
                    val factor = m.factor
                    for (sub in 0 until factor) {
                        consumer((deltaLong * sub / factor).toDouble() / delta)
                    }
                }
                is CfrStreamingFractionMatrix -> {
                    val left = m.relativeUs[pairIndex]
                    val right = m.relativeUs[pairIndex + 1]
                    val span = (right - left).toDouble()
                    val period = m.periodUs
                    val count = m.count
                    var k = m.firstOutputIndexFor(pairIndex)
                    while (k < count) {
                        val instant = k * period
                        if (instant >= right) break
                        consumer(((instant - left) / span).coerceIn(0.0, 1.0))
                        k++
                    }
                }
                else -> {
                    val list = m[pairIndex]
                    for (idx in list.indices) {
                        consumer(list[idx])
                    }
                }
            }
        }

        /** Checks whether any intermediate timestep requires arbitrary fractional synthesis (`t !in {0, 0.5}`). */
        fun requiresArbitraryTimestep(): Boolean {
            when (val m = pairFractions) {
                is VfrStreamingFractionMatrix -> return m.requiresArbitraryTimestep()
                is CfrStreamingFractionMatrix -> return m.requiresArbitraryTimestep()
                else -> {
                    for (i in m.indices) {
                        val fracs = m[i]
                        for (j in fracs.indices) {
                            val t = fracs[j]
                            if (t != 0.0 && abs(t - 0.5) > 1e-4) return true
                        }
                    }
                    return false
                }
            }
        }
    }

    @PublishedApi
    internal class VfrStreamingFractionMatrix(
        @PublishedApi internal val boundariesUs: LongArray,
        @PublishedApi internal val factor: Int
    ) : AbstractList<List<Double>>() {
        override val size: Int = boundariesUs.size - 2

        override fun get(index: Int): List<Double> {
            require(index in 0 until size) { "Pair index $index out of range 0..<$size" }
            val deltaLong = boundariesUs[index + 1] - boundariesUs[index]
            val delta = deltaLong.toDouble()
            return List(factor) { sub -> (deltaLong * sub / factor).toDouble() / delta }
        }

        fun requiresArbitraryTimestep(): Boolean {
            if (factor != 2) return true
            for (i in 0 until size) {
                val deltaLong = boundariesUs[i + 1] - boundariesUs[i]
                val mid = (deltaLong / 2).toDouble() / deltaLong.toDouble()
                if (abs(mid - 0.5) > 1e-4) return true
            }
            return false
        }
    }

    @PublishedApi
    internal class CfrStreamingFractionMatrix(
        @PublishedApi internal val relativeUs: LongArray,
        @PublishedApi internal val count: Int,
        outputFps: Double
    ) : AbstractList<List<Double>>() {
        @PublishedApi
        internal val periodUs = 1_000_000.0 / outputFps
        override val size: Int = relativeUs.size - 1

        @PublishedApi
        internal fun firstOutputIndexFor(pairIndex: Int): Int {
            val left = relativeUs[pairIndex]
            var k = ((left / periodUs).toLong() - 1L).coerceAtLeast(0L).toInt()
            while (k < count && k * periodUs < left) {
                k++
            }
            return k
        }

        override fun get(index: Int): List<Double> {
            require(index in 0 until size) { "Pair index $index out of range 0..<$size" }
            val left = relativeUs[index]
            val right = relativeUs[index + 1]
            val out = ArrayList<Double>(4)
            var k = firstOutputIndexFor(index)
            while (k < count) {
                val instant = k * periodUs
                if (instant >= right) break
                out.add(((instant - left) / (right - left)).coerceIn(0.0, 1.0))
                k++
            }
            return out
        }

        fun requiresArbitraryTimestep(): Boolean {
            var next = 0
            for (i in 0 until size) {
                val left = relativeUs[i]
                val right = relativeUs[i + 1]
                val span = (right - left).toDouble()
                while (next < count) {
                    val instant = next * periodUs
                    if (instant >= right) break
                    val t = ((instant - left) / span).coerceIn(0.0, 1.0)
                    if (t != 0.0 && abs(t - 0.5) > 1e-4) return true
                    next++
                }
            }
            return false
        }
    }

    private class LazyVfrPresentationList(
        private val boundariesUs: LongArray,
        private val factor: Int
    ) : AbstractList<Long>() {
        override val size: Int = (boundariesUs.size - 1) * factor

        override fun get(index: Int): Long {
            require(index in 0 until size) { "Frame index $index out of range 0..<$size" }
            val pairIdx = index / factor
            val sub = index % factor
            val left = boundariesUs[pairIdx]
            val delta = boundariesUs[pairIdx + 1] - left
            return left + delta * sub / factor
        }
    }

    fun plan(
        presentationUs: List<Long>,
        durationMs: Long,
        target60Fps: Boolean,
        requestedMultiplier: Int,
        videoDurationUs: Long? = null,
        targetOutputFps: Double = 60.0
    ): Plan {
        require(durationMs in 1..MAX_DURATION_MS) {
            "Motion Lab supports valid clips up to 6 hours; trim or ensure sufficient storage"
        }
        val sourceCount = presentationUs.size
        require(sourceCount in 2..MAX_SOURCE_FRAMES) {
            "Motion Lab supports 2..$MAX_SOURCE_FRAMES input frames"
        }
        val sortedArr = LongArray(sourceCount) { idx ->
            val v = presentationUs[idx]
            require(v >= 0L) { "Invalid source presentation timestamps" }
            v
        }
        sortedArr.sort()

        val first = sortedArr[0]
        val containerUs = durationMs * 1000L
        val durationUs = videoDurationUs ?: containerUs
        require(
            durationUs in 1..MAX_DURATION_MS * 1000L &&
                abs(durationUs - containerUs) <= 200_000L
        ) { "Video and container duration disagree" }

        val boundariesUs = LongArray(sourceCount + 1)
        val deltaCopy = LongArray(sourceCount - 1)
        for (i in 0 until sourceCount) {
            val rel = sortedArr[i] - first
            boundariesUs[i] = rel
            if (i > 0) {
                val delta = rel - boundariesUs[i - 1]
                require(delta in 1..MAX_GAP_US) {
                    "Input has duplicate timestamps or an unsupported presentation gap"
                }
                deltaCopy[i - 1] = delta
            }
        }
        val lastRel = boundariesUs[sourceCount - 1]
        require(lastRel < durationUs && durationUs - lastRel <= MAX_GAP_US) {
            "Source timestamps disagree with video duration"
        }
        boundariesUs[sourceCount] = durationUs

        deltaCopy.sort()
        val nominalPeriod = deltaCopy[deltaCopy.size / 2].toDouble()
        val tail = durationUs - lastRel
        var variable = videoDurationUs != null && abs(tail - nominalPeriod) > 2.0
        if (!variable) {
            for (i in 0 until sourceCount - 1) {
                val delta = boundariesUs[i + 1] - boundariesUs[i]
                if (abs(delta - nominalPeriod) > 2.0) {
                    variable = true
                    break
                }
            }
        }

        fun atPeriodBoundary(fps: Double): Boolean =
            !variable && abs(nominalPeriod - 1_000_000.0 / fps) <= 1.0

        val measuredFps = if (variable) {
            sourceCount * 1_000_000.0 / durationUs
        } else {
            1_000_000.0 / nominalPeriod
        }
        val sourceFps = when {
            atPeriodBoundary(10.0) -> 10.0
            atPeriodBoundary(120.0) -> 120.0
            else -> measuredFps
        }
        require(sourceFps in 10.0..120.0) { "Source average FPS outside supported range" }

        if (target60Fps) {
            require(targetOutputFps.isFinite() && targetOutputFps in 10.0..120.0) {
                "Target CFR FPS outside supported range"
            }
        }
        val factor = if (target60Fps) {
            (targetOutputFps / sourceFps).roundToInt().coerceAtLeast(1)
        } else {
            require(requestedMultiplier == 2 || requestedMultiplier == 4) { "Choose 2x or 4x" }
            requestedMultiplier
        }
        val outputFps = when {
            target60Fps -> targetOutputFps
            atPeriodBoundary(120.0 / factor) -> 120.0
            else -> sourceFps * factor
        }
        require(outputFps in 10.0..120.5) { "Output would exceed supported FPS range" }

        if (!target60Fps) {
            val totalOutLong = sourceCount.toLong() * factor
            require(totalOutLong in 2L..MAX_OUTPUT_FRAMES.toLong()) {
                "Output frame count exceeds timing budget"
            }
            for (i in 0 until sourceCount) {
                val delta = boundariesUs[i + 1] - boundariesUs[i]
                require(delta >= factor) {
                    "Source interval is too short for distinct interpolated timestamps"
                }
            }
            val count = totalOutLong.toInt()
            return Plan(
                sourceFrames = sourceCount,
                sourceFps = sourceFps,
                multiplier = factor,
                outputFps = outputFps,
                expectedOutputFrames = count,
                pairFractions = VfrStreamingFractionMatrix(boundariesUs, factor),
                tailFrames = factor,
                variableCadence = variable,
                preservedPresentationUs = LazyVfrPresentationList(boundariesUs, factor),
                preservedDurationUs = durationUs
            )
        }

        val countLong = (durationUs * outputFps / 1_000_000.0).roundToInt()
        require(countLong in 2..MAX_OUTPUT_FRAMES) { "Output frame count exceeds timing budget" }
        val relativeOnly = boundariesUs.copyOf(sourceCount)
        val periodUs = 1_000_000.0 / outputFps
        var next = 0
        for (i in 0 until sourceCount - 1) {
            val right = relativeOnly[i + 1]
            while (next < countLong && next * periodUs < right) {
                next++
            }
        }
        return Plan(
            sourceFrames = sourceCount,
            sourceFps = sourceFps,
            multiplier = factor,
            outputFps = outputFps,
            expectedOutputFrames = countLong,
            pairFractions = CfrStreamingFractionMatrix(relativeOnly, countLong, outputFps),
            tailFrames = countLong - next,
            variableCadence = variable
        )
    }
}
