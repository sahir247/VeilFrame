package com.veilframe.app.cv.motion

import java.io.IOException

/** showinfo follows settb=1/1000000. Compare integer PTS, never rounded pts_time. */
internal object MotionLabDecodedTimeline {
    private val config = Regex("""\bconfig in time_base:\s*1/1000000(?:,|\s|$)""")
    private val frame = Regex("""\bn:\s*(\d+)\s+pts:\s*(-?\d+)\s+pts_time:""")
    private const val MIN_LOG_CHARS = 4 * 1024 * 1024
    private const val MAX_LOG_CHARS_CEILING = 128 * 1024 * 1024
    private const val TOLERANCE_US = 2L

    fun verify(log: String, presentationUs: List<Long>) {
        val dynamicBudget = maxOf(MIN_LOG_CHARS, (presentationUs.size.toLong() * 256L).coerceAtMost(MAX_LOG_CHARS_CEILING.toLong()).toInt())
        if (log.length > dynamicBudget) throw IOException("Decoder timestamp evidence exceeds safety budget")
        if(config.findAll(log).count()!=1) throw IOException("Missing or ambiguous decoder microsecond time base")
        val expected = presentationUs.sorted()
        val firstExpected = expected.firstOrNull() ?: throw IOException("No source timestamps")
        if(firstExpected<0 || expected.zipWithNext().any { (a,b)->b<=a })
            throw IOException("Invalid admitted source timeline")
        var firstObserved: Long? = null
        var previous: Long?=null
        var count = 0
        for (match in frame.findAll(log)) {
            if (count >= expected.size || match.groupValues[1].toIntOrNull() != count)
                throw IOException("Decoder presentation sequence changed")
            val timestamp = match.groupValues[2].toLongOrNull() ?: throw IOException("Invalid decoded timestamp")
            if(previous?.let { timestamp<=it }==true) throw IOException("Decoder presentation order changed")
            previous=timestamp
            val origin = firstObserved ?: timestamp.also { firstObserved = it }
            val error=try { Math.subtractExact(Math.subtractExact(timestamp,origin),expected[count]-firstExpected) }
                catch(_: ArithmeticException) { throw IOException("Decoder timestamp overflow") }
            if(error !in -TOLERANCE_US..TOLERANCE_US)
                throw IOException("Decoded frame presentation time disagrees with admitted source at frame "+(count+1))
            count++
        }
        if (count != expected.size) throw IOException("Missing decoder timestamp evidence ($count of "+expected.size+")")
    }
}
