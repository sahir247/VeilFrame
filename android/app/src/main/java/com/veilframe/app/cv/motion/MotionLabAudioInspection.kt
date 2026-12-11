package com.veilframe.app.cv.motion

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import kotlinx.coroutines.ensureActive

/** Shared production/test reader for bounded encoded audio sample witnesses. */
internal object MotionLabAudioInspection {
    suspend fun read(input: File,videoOrigin: Long,durationUs: Long): List<MotionLabAudioTimeline.Track> {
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
                extractor.selectTrack(index)
                var firstPts = Long.MAX_VALUE
                var lastPts = -1L
                var largestGap = 0L
                var previousPts = -1L
                var count = 0
                val witnesses=if(mime=="audio/mp4a-latm") mutableListOf<MotionLabAudioTimeline.Packet>() else null
                val packetBuffer=witnesses?.let { java.nio.ByteBuffer.allocate(MotionLabAudioTimeline.MAX_PACKET_BYTES) }
                val packetDigest=witnesses?.let { java.security.MessageDigest.getInstance("SHA-256") }
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val ptsUs = extractor.sampleTime
                    if (ptsUs < 0L) break
                    check(count < MotionLabAudioTimeline.MAX_AUDIO_SAMPLES) {
                        "Audio track exceeds bounded verification budget"
                    }
                    if(previousPts>=0L) {
                        check(ptsUs>=previousPts) { "Audio packet timestamps are not ordered" }
                        largestGap=maxOf(largestGap,ptsUs-previousPts)
                    }
                    if(witnesses!=null && (ptsUs-videoOrigin) in
                        -MotionLabAudioTimeline.SYNC_TOLERANCE_US..(durationUs+MotionLabAudioTimeline.SYNC_TOLERANCE_US)) {
                        check(witnesses.size<MotionLabAudioTimeline.MAX_PACKET_WITNESSES) { "AAC witness budget exceeded" }
                        val buffer=requireNotNull(packetBuffer)
                        if(android.os.Build.VERSION.SDK_INT>=28)
                            check(extractor.sampleSize in 1L..buffer.capacity().toLong()) { "AAC packet exceeds verification budget" }
                        check((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED)==0) { "Encrypted AAC is unsupported" }
                        buffer.clear()
                        val size=extractor.readSampleData(buffer,0)
                        check(size in 1..buffer.capacity()) { "Unreadable AAC packet" }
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
                MotionLabAudioTimeline.Track(mime, MotionLabAudioTimeline.AudioSpan(firstPts, lastPts, count,largestGap),witnesses)
            } finally {
                extractor.release()
            }
        }
    }
}
