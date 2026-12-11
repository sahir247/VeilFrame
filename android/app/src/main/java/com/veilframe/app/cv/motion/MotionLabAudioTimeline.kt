package com.veilframe.app.cv.motion

/**
 * Fail-closed source/output compressed-audio stream integrity check.
 *
 * MP4 stream-copy audio is intentionally not resampled. Verify that a source
 * track survives and its first/last packet PTS stay aligned to video after
 * FFmpeg remuxing. Exact packet counts may differ at MP4 edit-list boundaries.
 * This does not measure perceptual acoustic sync or codec quality.
 */
object MotionLabAudioTimeline {
    const val MAX_AUDIO_SAMPLES = 500_000
    const val MAX_AUDIO_TRACKS = 16
    const val SYNC_TOLERANCE_US = 50_000L

    data class AudioSpan(
        val firstPtsUs: Long,
        val lastPtsUs: Long,
        val packets: Int,
        val largestGapUs: Long? = null
    ) {
        init {
            require(firstPtsUs >= 0L && lastPtsUs >= firstPtsUs && packets in 1..MAX_AUDIO_SAMPLES &&
                (largestGapUs==null || largestGapUs in 0L..lastPtsUs-firstPtsUs)) {
                "Audio samples must have valid ordered timestamps"
            }
        }
    }

    data class Track(val mime: String, val span: AudioSpan)

    fun verifyTracks(
        source: List<Track>, output: List<Track>, sourceVideoFirstUs: Long,
        outputVideoFirstUs: Long, durationMs: Long
    ) {
        require(source.size <= MAX_AUDIO_TRACKS && output.size <= MAX_AUDIO_TRACKS) {
            "Audio track count exceeds bounded verification budget"
        }
        check(source.size == output.size) { "Motion Lab audio track count changed" }
        for ((before, after) in source.zip(output)) {
            check(before.mime == after.mime) { "Motion Lab stream-copy audio codec changed" }
            verify(before.span, after.span, sourceVideoFirstUs, outputVideoFirstUs, durationMs)
        }
    }

    fun verify(
        source: AudioSpan?,
        output: AudioSpan?,
        sourceVideoFirstUs: Long,
        outputVideoFirstUs: Long,
        durationMs: Long
    ) {
        require(durationMs in 1..Long.MAX_VALUE/1000L &&
            sourceVideoFirstUs>=0L && outputVideoFirstUs>=0L) { "Invalid source duration or video timestamp" }
        fun withinTolerance(a: Long,b: Long): Boolean {
            val delta=try { Math.subtractExact(a,b) } catch(_: ArithmeticException) { return false }
            return delta in -SYNC_TOLERANCE_US..SYNC_TOLERANCE_US
        }
        if (source == null) {
            check(output == null) { "Motion Lab unexpectedly introduced an audio stream" }
            return
        }
        check(output != null) { "Motion Lab output is missing the source audio track" }
        // Audio leading the selected video may be clipped by an edit list.
        val sourceRelativeStart = maxOf(0L,source.firstPtsUs - sourceVideoFirstUs)
        val outputRelativeStart = output.firstPtsUs - outputVideoFirstUs
        check(withinTolerance(sourceRelativeStart,outputRelativeStart)) {
            "Motion Lab audio start shifted relative to video"
        }

        val requestedDurationUs = durationMs * 1_000L
        check(source.lastPtsUs>=sourceVideoFirstUs &&
            source.firstPtsUs-sourceVideoFirstUs<requestedDurationUs) {
            "Source audio does not overlap the selected video timeline"
        }
        val expectedAudioTail = minOf(
            source.lastPtsUs - sourceVideoFirstUs,
            requestedDurationUs
        )
        val actualAudioTail = output.lastPtsUs - outputVideoFirstUs
        check(withinTolerance(expectedAudioTail,actualAudioTail)) {
            "Motion Lab audio tail was truncated, extended, or shifted"
        }
        // Endpoints alone miss a long interior hole. Retain the largest
        // observed source gap, allowing the existing edit-list tolerance.
        // This is a coarse continuity check, not packet-content verification.
        val sourceGap=source.largestGapUs
        val outputGap=output.largestGapUs
        if(sourceGap!=null) {
            check(outputGap!=null) { "Motion Lab output audio continuity evidence is missing" }
            check(outputGap<=sourceGap || outputGap-sourceGap<=SYNC_TOLERANCE_US) {
                "Motion Lab output introduced an audio timestamp gap"
            }
        }
    }
}
