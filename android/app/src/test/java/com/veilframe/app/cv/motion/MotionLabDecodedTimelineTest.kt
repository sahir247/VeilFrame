package com.veilframe.app.cv.motion

import org.junit.Assert.*
import org.junit.Test

class MotionLabDecodedTimelineTest {
    @Test fun acceptsExactIntegerVfrPresentationAndRejectsMismatch() {
        val log = """[Parsed_showinfo_1] config in time_base: 1/1000000, frame_rate: 30/1
[Parsed_showinfo_1] n: 0 pts: 0 pts_time:0
[Parsed_showinfo_1] n: 1 pts: 33000 pts_time:0.033
[Parsed_showinfo_1] n: 2 pts: 110000 pts_time:0.11
[Parsed_showinfo_1] n: 3 pts: 145000 pts_time:0.145"""
        val expected = listOf(1_000_000L,1_033_000L,1_145_000L,1_110_000L)
        MotionLabDecodedTimeline.verify(log,expected)
        for (bad in listOf(log.replace("pts: 110000","pts: 109997"),log.substringBeforeLast("\n"),
            log.replace("n: 2","n: 0"),log+"\nn: 4 pts: 200000 pts_time:0.2",
            log.replace("1/1000000","1/1000"),log.substringAfter("\n"))) {
            assertThrows(java.io.IOException::class.java) { MotionLabDecodedTimeline.verify(bad,expected) }
        }
        val precise="""config in time_base: 1/1000000, frame_rate: 25/1
n: 0 pts: 59000000 pts_time:59
n: 1 pts: 59033333 pts_time:59.0333
n: 2 pts: 59033337 pts_time:59.0333"""
        MotionLabDecodedTimeline.verify(precise,listOf(0L,33333L,33337L))
        assertThrows(java.io.IOException::class.java) {
            MotionLabDecodedTimeline.verify(precise.replace("59033337","59033333"),listOf(0L,33333L,33337L))
        }
    }
}
