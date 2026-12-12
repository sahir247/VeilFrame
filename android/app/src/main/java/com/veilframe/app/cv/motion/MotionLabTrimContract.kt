package com.veilframe.app.cv.motion

import java.util.Locale
import kotlin.math.abs

/** Pure trim command and admission contract, independent of UI ownership. */
internal object MotionLabTrimContract {
    fun arguments(input: String,output: String,startSec: Float,durationSec: Float): Array<String> {
        require(input.isNotBlank() && output.isNotBlank() && input!=output)
        require(startSec.isFinite() && startSec>=0f && durationSec.isFinite() &&
            durationSec in 0.001f..MotionLabTimingContract.MAX_DURATION_MS/1000f)
        val start=String.format(Locale.US,"%.3f",startSec)
        val duration=String.format(Locale.US,"%.3f",durationSec)
        // Accurate seek and explicit filter boundary. Emit integer PTS
        // evidence before encoding, then verify against the serialized clip.
        return arrayOf("-y","-nostdin","-xerror","-loglevel","info","-ss",start,"-i",input,"-t",duration,
            "-map","0:v:0","-map","0:a?","-c:v","libx264","-preset","ultrafast","-crf","18","-bf","0",
            "-vf","trim=end=$duration,settb=1/1000000,showinfo=checksum=0",
            "-fps_mode","passthrough","-enc_time_base","1:1000000","-video_track_timescale","1000000",
            "-movie_timescale","1000000","-c:a","aac","-avoid_negative_ts","disabled","-use_editlist","1",
            "-movflags","+faststart",output)
    }

    fun verifyCadence(log: String,outputPts: List<Long>,sourceAudioTracks: Int,outputAudioTracks: Int) {
        require(sourceAudioTracks in 0..MotionLabAudioTimeline.MAX_AUDIO_TRACKS)
        check(sourceAudioTracks==outputAudioTracks) { "Trim changed audio track count" }
        check(outputPts.size in 2..MotionLabTimingContract.MAX_SOURCE_FRAMES &&
            outputPts.zipWithNext().all { (a,b)->b>a }) { "Trim output has invalid frame cadence" }
        MotionLabDecodedTimeline.verify(log,outputPts)
    }

    fun verifyDuration(actualMs: Long,requestedSec: Float) {
        require(requestedSec.isFinite() && requestedSec in 0.001f..MotionLabTimingContract.MAX_DURATION_MS/1000f)
        val requestedMs=requestedSec.toDouble()*1000.0
        // Allow frame/audio packet boundaries, but not a materially shortened
        // or extended clip. This is not a frame-by-frame trim witness.
        check(actualMs in 1..MotionLabTimingContract.MAX_DURATION_MS &&
            abs(actualMs-requestedMs)<=300.0) { "Trimmed clip duration disagrees with selection" }
    }
}
