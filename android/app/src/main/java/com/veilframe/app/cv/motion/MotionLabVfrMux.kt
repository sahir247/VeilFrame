package com.veilframe.app.cv.motion

import kotlin.math.abs

/** Assign encoded packets to the planned source interval subdivisions.
 * libx264 without B frames produces packets in presentation order. MP4
 * derives nonterminal sample durations from consecutive DTS; specify the
 * last packet duration explicitly. Use a balanced expression tree per
 * source interval rather than one nested branch per output frame.
 */
internal object MotionLabVfrMux {
    const val MAX_SETTS_TREE_FRAMES = 1800

    fun arguments(plan: MotionLabTimingContract.Plan): Array<String> {
        val duration = plan.preservedDurationUs ?: return emptyArray()
        val pts = plan.preservedPresentationUs
        val factor = plan.multiplier
        require(factor in listOf(2,4) && plan.sourceFrames in 2..MAX_SETTS_TREE_FRAMES &&
            pts.size == plan.sourceFrames*factor && pts.size == plan.expectedOutputFrames &&
            pts.first()==0L && duration in 1..MotionLabTimingContract.MAX_DURATION_MS*1000 &&
            pts.all { it in 0 until duration })
        val starts = pts.filterIndexed { index,_ -> index%factor == 0 } + duration
        require(starts.zipWithNext().all { (a,b) -> b-a >= factor })
        // The generated bitstream filter reconstructs intermediate points.
        // Verify every point against that formula rather than only starts.
        for(i in 0 until plan.sourceFrames) {
            val delta=starts[i+1]-starts[i]
            for(sub in 0 until factor)
                require(pts[i*factor+sub]==starts[i]+delta*sub/factor) { "VFR subdivision plan changed" }
        }
        fun expression(lo: Int, hi: Int): String {
            if (hi-lo == 1) {
                val delta = starts[lo+1]-starts[lo]
                return "${starts[lo]}+floor(mod(N,$factor)*$delta/$factor)"
            }
            val mid = (lo+hi)/2
            return "if(lt(N,${mid*factor}),${expression(lo,mid)},${expression(mid,hi)})"
        }
        val formula = expression(0,plan.sourceFrames)
        // In-process FFmpegKit passes argv directly. These single quotes
        // protect commas from the bitstream-filter chain parser, not a shell.
        val lastDuration = duration-pts.last()
        require(lastDuration > 0)
        return arrayOf("-bf","0","-enc_time_base","1:1000000",
            "-bsf:v","setts=ts='$formula':duration=$lastDuration:time_base=1/1000000",
            "-video_track_timescale","1000000","-movie_timescale","1000000")
    }

    fun verify(presentationUs: List<Long>, durationUs: Long?, plan: MotionLabTimingContract.Plan) {
        val duration = plan.preservedDurationUs
        check(presentationUs.isNotEmpty() &&
            presentationUs.all { it in 0..MotionLabTimingContract.MAX_DURATION_MS*1000+2_000L } &&
            durationUs!=null && durationUs in 1..MotionLabTimingContract.MAX_DURATION_MS*1000+2_000L) {
            "Invalid output presentation clock"
        }
        if (duration == null) {
            MotionLabSequenceVerifier.verifyPresentation(presentationUs,plan.expectedOutputFrames,plan.outputFps)
            check((presentationUs.minOrNull() ?: -1L) in 0L..2L) { "CFR output does not start at zero" }
            val expectedDuration=kotlin.math.round(plan.expectedOutputFrames*1_000_000.0/plan.outputFps).toLong()
            check(durationUs > 0 && abs(durationUs-expectedDuration)<=2_000L) {
                "CFR output track duration changed"
            }
            return
        }
        val expected = plan.preservedPresentationUs
        check(duration in 1..MotionLabTimingContract.MAX_DURATION_MS*1000 &&
            expected.all { it in 0 until duration }) { "Invalid expected VFR clock" }
        check(presentationUs.size == expected.size) { "VFR output frame count changed" }
        // Exact microsecond MP4 track timebase; tolerate only extractor rounding.
        val ptsTol = if (plan.sourceFrames <= MAX_SETTS_TREE_FRAMES) 1L else 25L
        check(presentationUs.zip(expected).all { (actual,wanted) -> abs(actual-wanted) <= ptsTol } &&
            presentationUs.zipWithNext().all { (a,b) -> b>a }) { "VFR output presentation timeline changed" }
        val maxEndDelta = if (plan.sourceFrames <= MAX_SETTS_TREE_FRAMES) {
            1L
        } else {
            val prevDelta = if (expected.size >= 2) expected.last() - expected[expected.lastIndex - 1] else duration - expected.last()
            val tailDelta = duration - expected.last()
            maxOf(1L, abs(prevDelta - tailDelta) + 2_000L)
        }
        check(durationUs > presentationUs.last() && abs(durationUs-duration) <= maxEndDelta) {
            "VFR output track duration changed"
        }
    }

    /** Align original audio to the zero-based video clock, rather than
     * normalizing the separate input container start times independently. */
    fun audioRemuxArguments(video: String,source: String,output: String,sourceVideoFirstUs: Long,
        plan: MotionLabTimingContract.Plan): Array<String> {
        require(sourceVideoFirstUs>=0L && sourceVideoFirstUs<=Long.MAX_VALUE/1000 &&
            listOf(video,source,output).all { it.isNotBlank() } && output!=video && output!=source)
        fun seconds(us: Long)=java.math.BigDecimal.valueOf(us,6).toPlainString()
        val duration=plan.preservedDurationUs ?: kotlin.math.round(durationSeconds(plan)*1_000_000).toLong()
        return arrayOf("-nostdin","-y","-copyts","-i",video,
            "-itsoffset",seconds(-sourceVideoFirstUs),"-i",source,
            "-map","0:v:0","-map","1:a","-c","copy","-t",seconds(duration),
            "-avoid_negative_ts","disabled","-use_editlist","1","-video_track_timescale","1000000",
            "-movie_timescale","1000000","-movflags","+faststart",output)
    }

    fun durationSeconds(plan: MotionLabTimingContract.Plan): Double =
        plan.preservedDurationUs?.let { it/1_000_000.0 } ?: plan.expectedOutputFrames/plan.outputFps
}
