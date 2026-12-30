package com.veilframe.app.cv.motion

import java.io.File
import java.util.Locale

/** Export the actual production argv for independent desktop execution. */
internal object MotionLabCommandWitness {
    fun write(directory: File) {
        check(directory.isDirectory || directory.mkdirs())
        fun case(name: String, starts: List<Long>, duration: Long, factor: Int, origin: Long=0L) {
            val plan=MotionLabTimingContract.plan(starts.map { it+origin },(duration+999)/1000,false,factor,duration)
            val folder=File(directory,name)
            check(folder.isDirectory || folder.mkdirs())
            File(folder,"encode.args").writeText((arrayOf("-framerate",String.format(Locale.ROOT,"%.8f",plan.outputFps)) +
                MotionLabVfrMux.arguments(plan)).joinToString("\n",postfix="\n"))
            if(origin!=0L) File(folder,"remux.args").writeText(MotionLabVfrMux.audioRemuxArguments(
                "video.mp4","source.mp4","muxed.mp4",origin,plan).joinToString("\n",postfix="\n"))
            if(origin!=0L) File(folder,"trim.args").writeText(MotionLabTrimContract.arguments(
                "muxed.mp4","trimmed.mp4",.020f,.100f).joinToString("\n",postfix="\n"))
        }
        case("cfr24-2",List(24) { it*1_000_000L/24 },1_000_000L,2)
        case("ntsc-4",List(30) { it*1_001_000L/30 },1_001_000L,4)
        case("cfr30-4",List(30) { it*1_000_000L/30 },1_000_000L,4)
        val irregular=listOf(0L,31_111L,81_234L,120_001L)
        case("irregular-2",irregular,160_001L,2)
        case("irregular-4",irregular,160_001L,4,700_000L)
        case("held-tail-4",listOf(0L,40_000L,80_000L,120_000L),230_003L,4)
        case("maximum-4",List(1800) { it*33_000L+(it%2)*1000L },60_000_000L,4)
    }
}
