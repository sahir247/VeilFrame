package com.veilframe.app.pdf.operations

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln

/** Ordinary powers of the author-selected base, not quartiles of the log range. */
internal object LogChartTicks {
    private const val EPS = 1e-10
    private fun position(exponent: Double, low: Double, high: Double, reversed: Boolean): Float {
        val fraction = ((exponent - low) / (high - low)).coerceIn(0.0, 1.0)
        return (if (reversed) 1.0 - fraction else fraction).toFloat()
    }

    fun major(base: Double, low: Double, high: Double, reversed: Boolean): List<Pair<Float, Double>> {
        require(base.isFinite() && base in 2.0..1000.0 && low.isFinite() && high.isFinite() &&
            low < high && low >= -1100 && high <= 1100)
        val first = ceil(low - EPS).toInt()
        val last = floor(high + EPS).toInt()
        // A window narrower than one logarithmic interval may contain no power.
        // Keep explicit boundary labels in that case, rather than invent interior marks.
        val exponents = if (first > last) listOf(low, high) else {
            val stride = maxOf(1, ceil((last - first + 1) / 10.0).toInt())
            (first..last step stride).map { it.toDouble() }
        }
        return exponents.map { e ->
            val value = Math.pow(base, e)
            require(value.isFinite() && value > 0.0)
            position(e, low, high, reversed) to value
        }.sortedBy { it.first }.also { ticks ->
            require(ticks.map { it.first }.distinct().size == ticks.size)
        }
    }

    fun minor(base: Double, low: Double, high: Double, reversed: Boolean): List<Float> {
        require(base in 2.0..10.0 && base == floor(base)) { "Automatic logarithmic minor grid needs integer base 2–10" }
        require(low.isFinite() && high.isFinite() && low < high && low >= -1100 && high <= 1100)
        val first = floor(low).toInt()
        val last = floor(high).toInt()
        require((last - first + 1) * (base.toInt() - 2) <= 100) { "Logarithmic minor grid exceeds budget" }
        val majors = major(base, low, high, reversed).map { it.first }.toSet()
        val result = mutableListOf<Float>()
        for (exponent in first..last) {
            for (multiple in 2 until base.toInt()) {
                val coordinate = exponent + ln(multiple.toDouble()) / ln(base)
                if (coordinate > low + EPS && coordinate < high - EPS) {
                    val p = position(coordinate, low, high, reversed)
                    require(p > 0f && p < 1f && p !in majors) { "Collapsed logarithmic minor position" }
                    result += p
                }
            }
        }
        require(result.size <= 80 && result.distinct().size == result.size) { "Logarithmic minor grid exceeds budget" }
        return result.sorted()
    }
}
