package com.veilframe.app.cv.motion

import org.junit.Assert.assertThrows
import org.junit.Test

class MotionLabAudioTimelineTest {
    private fun hash(value: String)=java.util.Base64.getEncoder().encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
    private val config=MotionLabAudioTimeline.AacFormat(48_000,2,"a".repeat(64))
    private fun span(first: Long, last: Long) =
        MotionLabAudioTimeline.AudioSpan(first, last, 120)

    @Test fun everyStreamCopyTrackMustSurviveWithTheSameCodecAndTimeline() {
        val aac = MotionLabAudioTimeline.Track("audio/mp4a-latm", span(0, 1_900_000),
            listOf(MotionLabAudioTimeline.Packet(100_000,hash("retained"))),config)
        val opus = MotionLabAudioTimeline.Track("audio/opus", span(10_000, 1_850_000))
        val source = listOf(aac, opus)
        MotionLabAudioTimeline.verifyTracks(source, source, 0, 0, 2_000)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyTracks(source, listOf(aac), 0, 0, 2_000)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyTracks(source, listOf(aac, opus.copy(mime = "audio/mpeg")), 0, 0, 2_000)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyTracks(source, listOf(aac, opus.copy(span = span(0, 800_000))), 0, 0, 2_000)
        }
    }

    @Test fun sourceWithoutAudioRequiresAudioFreeOutput() {
        MotionLabAudioTimeline.verify(null, null, 0, 0, 2_000)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(null, span(0, 1_900_000), 0, 0, 2_000)
        }
    }

    @Test fun sourceAudioMustRemainPresentAndSynchronized() {
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(span(0, 1_900_000), null, 0, 0, 2_000)
        }
        MotionLabAudioTimeline.verify(span(10_000, 1_950_000),
            span(20_000, 1_945_000), 0, 0, 2_000)
    }

    @Test fun relativeVideoClockIsPreservedAcrossContainerStartOffsets() {
        MotionLabAudioTimeline.verify(
            span(600_000, 2_400_000),
            span(100_000, 1_900_000),
            sourceVideoFirstUs = 500_000,
            outputVideoFirstUs = 0L,
            durationMs = 2_000
        )
    }

    @Test fun missingTailAndLargeAudioStartShiftFailClosed() {
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(
                span(0, 2_000_000), span(0, 1_400_000), 0, 0, 2_000)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(
                span(0, 2_000_000), span(400_000, 2_000_000), 0, 0, 2_000)
        }
    }

    @Test fun sameEndpointsCannotHideLargeNewInteriorGap() {
        val source=span(0,1_900_000).copy(largestGapUs=23_000)
        MotionLabAudioTimeline.verify(source,source.copy(largestGapUs=24_000),0,0,2_000)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(source,source.copy(largestGapUs=600_000),0,0,2_000)
        }
        // Preserve an actual source discontinuity rather than requiring CFR audio.
        val discontinuous=source.copy(largestGapUs=600_000)
        MotionLabAudioTimeline.verify(discontinuous,discontinuous,0,0,2_000)
    }

    @Test fun invalidClockAndMissingContinuityEvidenceFailClosed() {
        val source=span(0,1_900_000).copy(largestGapUs=23_000)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(source,source.copy(largestGapUs=null),0,0,2_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabAudioTimeline.verify(source,source,0,0,Long.MAX_VALUE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabAudioTimeline.verify(source,source,-1,0,2_000)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(span(0,1_900_000),
                span(Long.MAX_VALUE-1,Long.MAX_VALUE),Long.MAX_VALUE,0,2_000)
        }
    }

    @Test fun endOfClipAudioIsAllowedToBeTrimmedByTargetDuration() {
        MotionLabAudioTimeline.verify(
            span(0, 2_100_000), span(0, 1_990_000), 0, 0, 2_000)
    }

    @Test fun strictAudioSyncRejectsSmallButMaterialShiftAndClipsLeadingAudio() {
        MotionLabAudioTimeline.verify(span(100_000,850_000),span(0,650_000),200_000,0,700)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(span(300_000,850_000),span(180_000,650_000),200_000,0,700)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verify(span(0,100_000),span(0,100_000),200_000,0,700)
        }
    }

    @Test fun retainedAacPacketsDetectInteriorChangesEvenWithSameEndpoints() {
        fun packet(t: Long,h: String)=MotionLabAudioTimeline.Packet(t,hash(h))
        val source=(0..10).map { packet(700_000L+it*20_000L,"packet"+it) }
        val output=source.map { it.copy(ptsUs=it.ptsUs-700_000L) }
        MotionLabAudioTimeline.verifyPackets(source,output,700_000,0,220_000)
        MotionLabAudioTimeline.verifyPackets(source,output.drop(1),700_000,0,220_000)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyPackets(source,output.mapIndexed { i,p->if(i==5) p.copy(sha256=hash("changed")) else p },700_000,0,220_000)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyPackets(source,output.filterIndexed { i,_->i!=5 },700_000,0,220_000)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyPackets(source,output.map { it.copy(sha256=hash("changed")) },700_000,0,220_000)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyPackets(listOf(packet(0,"a")),listOf(packet(0,"b")),0,0,20_000)
        }
    }

    @Test fun aacCannotBypassPacketEvidenceWhenBothListsAreAbsent() {
        val noEvidence=MotionLabAudioTimeline.Track("audio/mp4a-latm",span(0,1_900_000),aacFormat=config)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyTracks(listOf(noEvidence),listOf(noEvidence),0,0,2_000)
        }
        val witnessed=noEvidence.copy(packets=listOf(MotionLabAudioTimeline.Packet(100_000,hash("retained"))))
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyTracks(listOf(witnessed),listOf(noEvidence),0,0,2_000)
        }
        MotionLabAudioTimeline.verifyTracks(listOf(witnessed),listOf(witnessed),0,0,2_000)
    }

    @Test fun unchangedPayloadDoesNotExcuseChangedOrMissingDecoderConfig() {
        val track=MotionLabAudioTimeline.Track("audio/mp4a-latm",span(0,1_900_000),
            listOf(MotionLabAudioTimeline.Packet(100_000,hash("retained"))),config)
        MotionLabAudioTimeline.verifyTracks(listOf(track),listOf(track),0,0,2_000)
        for(changed in listOf(null,config.copy(sampleRate=44_100),config.copy(channels=1),
            config.copy(configSha256="b".repeat(64)))) {
            assertThrows(IllegalStateException::class.java) {
                MotionLabAudioTimeline.verifyTracks(listOf(track),listOf(track.copy(aacFormat=changed)),0,0,2_000)
            }
        }
    }

    @Test fun rejectsNonCanonicalPacketDigestAndContradictoryTrackWitness() {
        assertThrows(IllegalArgumentException::class.java) { MotionLabAudioTimeline.Packet(0,"not-a-digest") }
        assertThrows(IllegalArgumentException::class.java) { MotionLabAudioTimeline.Packet(0,hash("x").trimEnd('=')) }
        val track=MotionLabAudioTimeline.Track("audio/mp4a-latm",span(0,100_000),
            listOf(MotionLabAudioTimeline.Packet(110_000,hash("outside"))),config)
        assertThrows(IllegalStateException::class.java) {
            MotionLabAudioTimeline.verifyTracks(listOf(track),listOf(track),0,0,200)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabAudioTimeline.verifyTracks(emptyList(),emptyList(),-1,0,200)
        }
    }

    @Test fun relativePacketEvidenceCanPrecedePositiveVideoOrigin() {
        val packets=listOf(MotionLabAudioTimeline.Packet(80_000,hash("priming")),
            MotionLabAudioTimeline.Packet(120_000,hash("first")),
            MotionLabAudioTimeline.Packet(180_000,hash("interior")))
        val output=listOf(MotionLabAudioTimeline.Packet(20_000,hash("first")),
            MotionLabAudioTimeline.Packet(80_000,hash("interior")))
        MotionLabAudioTimeline.verifyPackets(packets,output,100_000,0,200_000)
    }
}
