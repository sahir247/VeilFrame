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
        // Accurate decode seek, with no intentional CFR duplication/drop.
        // The encoder/muxer may still quantize timestamps; validate on device.
        return arrayOf("-y","-nostdin","-ss",start,"-i",input,"-t",duration,
            "-map","0:v:0","-map","0:a:0?","-c:v","libx264","-preset","ultrafast",
            "-crf","18","-fps_mode","passthrough","-c:a","aac","-movflags","+faststart",output)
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
