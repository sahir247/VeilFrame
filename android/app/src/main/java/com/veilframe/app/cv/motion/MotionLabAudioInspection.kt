package com.veilframe.app.cv.motion

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import kotlinx.coroutines.ensureActive

/** Shared production/test reader for bounded encoded audio sample witnesses. */
internal object MotionLabAudioInspection {
    suspend fun read(input: File,videoOrigin: Long,durationUs: Long): List<MotionLabAudioTimeline.Track> {
        require(videoOrigin>=0 && durationUs in 1..60_100_000L)
        val tracks = MediaExtractor().let { extractor ->
            try {
                extractor.setDataSource(input.absolutePath)
                (0 until extractor.trackCount).mapNotNull { index ->
                    val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    if (mime?.startsWith("audio/") == true) index to mime else null
                }
            } finally {
                extractor.release()
            }
        }
        check(tracks.size <= MotionLabAudioTimeline.MAX_AUDIO_TRACKS) { "Too many audio tracks" }
        return tracks.map { (index, mime) ->
            kotlin.coroutines.coroutineContext.ensureActive()
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(input.absolutePath)
                val format=extractor.getTrackFormat(index)
                check(format.getString(MediaFormat.KEY_MIME)==mime) { "Audio track identity changed" }
                val aacFormat=if(mime=="audio/mp4a-latm") {
                    val config=format.getByteBuffer("csd-0")?.duplicate()
                        ?: error("AAC decoder configuration is missing")
                    check(config.remaining() in 1..4096) { "AAC decoder configuration exceeds budget" }
                    val digest=java.security.MessageDigest.getInstance("SHA-256")
                    digest.update(config)
                    val hex=digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
                    MotionLabAudioTimeline.AacFormat(format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),hex)
                } else null
                extractor.selectTrack(index)
                var firstPts = Long.MAX_VALUE
                var lastPts = -1L
                var largestGap = 0L
                var previousPts = -1L
                var count = 0
                var scanned=0
                var previousPriming: Long?=null
                val witnesses=if(mime=="audio/mp4a-latm") mutableListOf<MotionLabAudioTimeline.Packet>() else null
                val packetBuffer=witnesses?.let { java.nio.ByteBuffer.allocate(MotionLabAudioTimeline.MAX_PACKET_BYTES) }
                val packetDigest=witnesses?.let { java.security.MessageDigest.getInstance("SHA-256") }
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    // sampleTime may be negative for an actual AAC priming
                    // packet. Only sampleTrackIndex identifies end of input.
                    val sampleTrack=extractor.sampleTrackIndex
                    if(sampleTrack<0) break
                    check(sampleTrack==index) { "Unexpected selected audio track" }
                    val ptsUs = extractor.sampleTime
                    check(scanned++ < MotionLabAudioTimeline.MAX_AUDIO_SAMPLES) {
                        "Audio track exceeds bounded verification budget"
                    }
                    if(previousPts>=0L) {
                        check(ptsUs>=previousPts) { "Audio packet timestamps are not ordered" }
                        largestGap=maxOf(largestGap,ptsUs-previousPts)
                    }
                    val flags=extractor.sampleFlags
                    check(flags>=0 && (flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED)==0 &&
                        (flags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0) {
                        "Encrypted or partial audio packets are unsupported"
                    }
                    if(ptsUs<0L) {
                        check(mime=="audio/mp4a-latm" && count==0 &&
                            ptsUs>=-MotionLabAudioTimeline.SYNC_TOLERANCE_US &&
                            (previousPriming?.let { ptsUs>=it } ?: true)) {
                            "Unsupported negative audio packet timestamp"
                        }
                        previousPriming=ptsUs
                        if(!extractor.advance()) break
                        continue
                    }
                    if(witnesses!=null && (ptsUs-videoOrigin) in
                        -MotionLabAudioTimeline.SYNC_TOLERANCE_US..(durationUs+MotionLabAudioTimeline.SYNC_TOLERANCE_US)) {
                        check(witnesses.size<MotionLabAudioTimeline.MAX_PACKET_WITNESSES) { "AAC witness budget exceeded" }
                        val buffer=requireNotNull(packetBuffer)
                        val expected=if(android.os.Build.VERSION.SDK_INT>=28) extractor.sampleSize else null
                        check(expected==null || expected in 1L..buffer.capacity().toLong()) { "AAC packet exceeds verification budget" }
                        buffer.clear()
                        val size=extractor.readSampleData(buffer,0)
                        check(size in 1..buffer.capacity() && (expected==null || size.toLong()==expected)) {
                            "Unreadable or truncated AAC packet"
                        }
                        buffer.position(0);buffer.limit(size)
                        val digest=requireNotNull(packetDigest)
                        digest.reset();digest.update(buffer)
                        witnesses.add(MotionLabAudioTimeline.Packet(ptsUs,
                            java.util.Base64.getEncoder().encodeToString(digest.digest())))
                    }
                    previousPts=ptsUs
                    firstPts = minOf(firstPts, ptsUs)
                    lastPts = maxOf(lastPts, ptsUs)
                    count++
                    if (!extractor.advance()) break
                }
                check(count > 0 && firstPts >= 0L) { "Audio stream has no readable samples" }
                MotionLabAudioTimeline.Track(mime, MotionLabAudioTimeline.AudioSpan(firstPts, lastPts, count,largestGap),witnesses,aacFormat)
            } finally {
                extractor.release()
            }
        }
    }
}
