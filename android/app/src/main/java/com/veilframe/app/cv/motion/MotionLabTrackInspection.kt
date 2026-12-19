package com.veilframe.app.cv.motion

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Read the same first video track used by FFmpeg's 0:v:0 mapping.
 * Count every audio track, not merely the first. No metadata FPS fallback. */
internal object MotionLabTrackInspection {
    data class Timeline(val presentationUs: List<Long>,val durationUs: Long?,val audioTracks: Int)

    private fun audioCount(extractor: MediaExtractor): Int {
        val count=(0 until extractor.trackCount).count {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
        }
        require(count<=MotionLabAudioTimeline.MAX_AUDIO_TRACKS) { "Too many audio tracks" }
        return count
    }

    fun audioTrackCount(file: File): Int {
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            return audioCount(extractor)
        } finally { extractor.release() }
    }

    suspend fun read(file: File,maxFrames: Int=MotionLabTimingContract.MAX_SOURCE_FRAMES): Timeline {
        require(maxFrames in 2..MotionLabTimingContract.MAX_OUTPUT_FRAMES)
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val index=(0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true
            } ?: error("Input has no video track")
            val format=extractor.getTrackFormat(index)
            val duration=if(format.containsKey(MediaFormat.KEY_DURATION))
                format.getLong(MediaFormat.KEY_DURATION) else null
            val audio=audioCount(extractor)
            extractor.selectTrack(index)
            val timestamps=ArrayList<Long>()
            while(true) {
                coroutineContext.ensureActive()
                val pts=extractor.sampleTime
                if(pts<0L) break
                check(timestamps.size<maxFrames) { "Video exceeds $maxFrames frame timing budget" }
                timestamps.add(pts)
                if(!extractor.advance()) break
            }
            check(timestamps.size>=2) { "Video has too few readable frames" }
            return Timeline(timestamps,duration,audio)
        } finally { extractor.release() }
    }
}
