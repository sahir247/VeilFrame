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

    const val MAX_PACKET_WITNESSES = 16_000
    const val MAX_PACKET_BYTES = 1024 * 1024
    private const val PACKET_PTS_TOLERANCE_US = 50L

    data class Packet(val ptsUs: Long,val sha256: String) {
        init {
            require(ptsUs>=0)
            val bytes=try { java.util.Base64.getDecoder().decode(sha256) }
                catch(_: IllegalArgumentException) { throw IllegalArgumentException("Invalid AAC packet digest") }
            require(bytes.size==32 && java.util.Base64.getEncoder().encodeToString(bytes)==sha256) {
                "Invalid AAC packet SHA-256 witness"
            }
        }
    }
    data class AacFormat(val sampleRate: Int,val channels: Int,val configSha256: String) {
        init {
            require(sampleRate in 1..384_000 && channels in 1..32 &&
                configSha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid AAC configuration witness" }
        }
    }
    data class Track(val mime: String, val span: AudioSpan,val packets: List<Packet>?=null,
        val aacFormat: AacFormat?=null)

    /** Retained compressed AAC samples must match in order and content.
     * Allow only edit-list differences within 50 ms of either boundary. */
    internal fun verifyPackets(source: List<Packet>,output: List<Packet>,sourceOrigin: Long,
        outputOrigin: Long,durationUs: Long) {
        require(sourceOrigin>=0 && outputOrigin>=0 && durationUs in 1..60_100_000L)
        for(list in listOf(source,output)) {
            require(list.size<=MAX_PACKET_WITNESSES && list.all { it.ptsUs>=0 && it.sha256.isNotBlank() } &&
                list.zipWithNext().all { (a,b)->b.ptsUs>=a.ptsUs })
        }
        data class RelativePacket(val ptsUs: Long,val sha256: String)
        fun relative(list: List<Packet>,origin: Long)=list.map { RelativePacket(it.ptsUs-origin,it.sha256) }
            .filter { it.ptsUs in -SYNC_TOLERANCE_US..durationUs+SYNC_TOLERANCE_US }
        val before=relative(source,sourceOrigin);val after=relative(output,outputOrigin)
        fun interior(t: Long)=t>SYNC_TOLERANCE_US && t<durationUs-SYNC_TOLERANCE_US
        var i=0;var j=0;var matches=0
        while(i<before.size || j<after.size) {
            val a=before.getOrNull(i);val b=after.getOrNull(j)
            when {
                a!=null && b!=null && kotlin.math.abs(a.ptsUs-b.ptsUs)<=PACKET_PTS_TOLERANCE_US -> {
                    if(a.sha256==b.sha256) {
                        if(b.ptsUs in 0L until durationUs) matches++
                    }
                    else check(!interior(a.ptsUs) && !interior(b.ptsUs)) { "Motion Lab AAC packet payload changed" }
                    i++;j++
                }
                a!=null && (b==null || a.ptsUs<b.ptsUs) -> {
                    check(!interior(a.ptsUs)) { "Motion Lab lost an interior AAC packet" };i++
                }
                b!=null -> {
                    check(!interior(b.ptsUs)) { "Motion Lab introduced an interior AAC packet" };j++
                }
            }
        }
        check(matches>0) { "Motion Lab has no matching retained AAC packets" }
    }

    fun verifyTracks(
        source: List<Track>, output: List<Track>, sourceVideoFirstUs: Long,
        outputVideoFirstUs: Long, durationMs: Long
    ) {
        require(sourceVideoFirstUs>=0 && outputVideoFirstUs>=0 && durationMs in 1..60_100L) {
            "Invalid Motion Lab audio verification clock"
        }
        require(source.size <= MAX_AUDIO_TRACKS && output.size <= MAX_AUDIO_TRACKS) {
            "Audio track count exceeds bounded verification budget"
        }
        check(source.size == output.size) { "Motion Lab audio track count changed" }
        for ((before, after) in source.zip(output)) {
            check(before.mime == after.mime) { "Motion Lab stream-copy audio codec changed" }
            verify(before.span, after.span, sourceVideoFirstUs, outputVideoFirstUs, durationMs)
            if(before.mime=="audio/mp4a-latm") {
                check(before.aacFormat!=null && before.aacFormat==after.aacFormat) {
                    "Missing or changed AAC decoder configuration"
                }
            }
            if(before.mime=="audio/mp4a-latm" || before.packets!=null || after.packets!=null) {
                check(before.packets!=null && after.packets!=null) { "Missing AAC packet evidence" }
                for(track in listOf(before,after)) {
                    val packets=requireNotNull(track.packets)
                    check(packets.size<=track.span.packets &&
                        packets.all { it.ptsUs in track.span.firstPtsUs..track.span.lastPtsUs }) {
                        "AAC packet evidence contradicts observed track span"
                    }
                }
                verifyPackets(before.packets,after.packets,sourceVideoFirstUs,outputVideoFirstUs,durationMs*1000L)
            }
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
