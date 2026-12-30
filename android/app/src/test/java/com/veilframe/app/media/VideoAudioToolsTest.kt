package com.veilframe.app.media

import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.videostudio.buildVideoEditSummaryItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoAudioToolsTest {

    private fun track(
        id: String,
        path: String = "/cache/$id.m4a",
        durationMs: Long = 15_000L,
        startOnVideoMs: Long = 0L,
        clipStartMs: Long = 0L,
        clipEndMs: Long = durationMs,
        volume: Float = 1.0f,
        muted: Boolean = false,
    ) = AudioOverlayTrack(
        id = id,
        uriString = "content://audio/$id",
        stagedFilePath = path,
        displayName = "$id.m4a",
        durationMs = durationMs,
        startOnVideoMs = startOnVideoMs,
        clipStartMs = clipStartMs,
        clipEndMs = clipEndMs,
        volume = volume,
        muted = muted,
    )

    @Test
    fun mixPlanNoAddedTracksKeepsLegacySingleStreamPath() {
        val keepPlan = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 30_000L,
            speed = 1.0f,
            sourceHasAudio = true,
            audioAction = "keep",
            audioVolume = 1.0f,
            audioChannels = "keep",
            isGifMode = false,
            addedTracks = emptyList(),
        )
        assertNull(keepPlan.filterComplex)
        assertTrue(keepPlan.includeOriginalAudio)
        assertFalse(keepPlan.shouldMuteOutput)
        assertTrue(keepPlan.inputPaths.isEmpty())

        val mutePlan = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 30_000L,
            speed = 1.0f,
            sourceHasAudio = true,
            audioAction = "mute",
            audioVolume = 1.0f,
            audioChannels = "keep",
            isGifMode = false,
            addedTracks = emptyList(),
        )
        assertNull(mutePlan.filterComplex)
        assertFalse(mutePlan.includeOriginalAudio)
        assertTrue(mutePlan.shouldMuteOutput)
    }

    @Test
    fun mixPlanCombinesOriginalAndMultipleOverlappingTracksWithDelays() {
        val plan = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 30_000L,
            speed = 1.0f,
            sourceHasAudio = true,
            audioAction = "keep",
            audioVolume = 0.6f,
            audioChannels = "stereo",
            isGifMode = false,
            addedTracks = listOf(
                track("music", durationMs = 20_000L, startOnVideoMs = 2_000L, clipStartMs = 1_000L, clipEndMs = 16_000L, volume = 0.8f),
                track("sfx", startOnVideoMs = 5_000L, durationMs = 4_000L, volume = 1.4f),
                track("muted", startOnVideoMs = 1_000L, muted = true),
            ),
        )
        assertEquals(listOf("/cache/music.m4a", "/cache/sfx.m4a"), plan.inputPaths)
        assertEquals("[a_out]", plan.outputAudioMap)
        assertTrue(plan.includeOriginalAudio)
        assertFalse(plan.shouldMuteOutput)
        assertTrue(plan.requiresAudioEncode)
        val graph = requireNotNull(plan.filterComplex)
        assertTrue(graph.contains("[0:a:0]volume=0.60"))
        assertTrue(graph.contains("[1:a:0]atrim=start=1.000:end=16.000"))
        assertTrue(graph.contains("volume=0.80"))
        assertTrue(graph.contains("adelay=2000:all=1"))
        assertTrue(graph.contains("[2:a:0]atrim=start=0.000:end=4.000"))
        assertTrue(graph.contains("volume=1.40"))
        assertTrue(graph.contains("adelay=5000:all=1"))
        assertTrue(graph.contains("amix=inputs=3:duration=longest:dropout_transition=0:normalize=0"))
        assertTrue(graph.contains("apad=whole_dur=30.000,atrim=end=30.000,alimiter=limit=0.98:level=0[a_out]"))
        assertFalse(graph.contains("[3:a:0]"))
    }

    @Test
    fun mixPlanOmitsOriginalStreamWhenMutedOrSourceHasNoAudio() {
        val noSourcePlan = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 20_000L,
            speed = 1.0f,
            sourceHasAudio = false,
            audioAction = "keep",
            audioVolume = 1.0f,
            audioChannels = "mono",
            isGifMode = false,
            addedTracks = listOf(track("voice", startOnVideoMs = 3_000L, durationMs = 10_000L)),
        )
        val noSourceGraph = requireNotNull(noSourcePlan.filterComplex)
        assertFalse(noSourceGraph.contains("[0:a:0]"))
        assertFalse(noSourcePlan.includeOriginalAudio)
        assertFalse(noSourcePlan.shouldMuteOutput)
        assertTrue(noSourceGraph.contains("channel_layouts=mono"))
        assertTrue(noSourceGraph.contains("adelay=3000:all=1"))
        assertFalse(noSourceGraph.contains("amix="))

        val mutedOrigPlan = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 20_000L,
            speed = 1.0f,
            sourceHasAudio = true,
            audioAction = "mute",
            audioVolume = 1.0f,
            audioChannels = "keep",
            isGifMode = false,
            addedTracks = listOf(
                track("a", startOnVideoMs = 0L, durationMs = 10_000L),
                track("b", startOnVideoMs = 4_000L, durationMs = 10_000L),
            ),
        )
        val mutedGraph = requireNotNull(mutedOrigPlan.filterComplex)
        assertFalse(mutedGraph.contains("[0:a:0]"))
        assertFalse(mutedOrigPlan.shouldMuteOutput)
        assertTrue(mutedGraph.contains("amix=inputs=2"))
    }

    @Test
    fun mixPlanClampsOverrunSpeedGifAndTrackLimit() {
        // Track starts at 25s of a 30s video with 15s clip -> trimmed to 5s playable.
        val overrun = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 30_000L,
            speed = 1.0f,
            sourceHasAudio = false,
            audioAction = "keep",
            audioVolume = 1.0f,
            audioChannels = "keep",
            isGifMode = false,
            addedTracks = listOf(
                track("tail", startOnVideoMs = 25_000L, durationMs = 15_000L, volume = 5.0f),
                track("pastEnd", startOnVideoMs = 30_000L, durationMs = 5_000L),
            ),
        )
        assertEquals(1, overrun.inputPaths.size)
        val overrunGraph = requireNotNull(overrun.filterComplex)
        assertTrue(overrunGraph.contains("atrim=start=0.000:end=5.000"))
        assertTrue(overrunGraph.contains("volume=2.00"))

        // Speed 2.0x halves output timeline and applies atempo to original audio only.
        val fast = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 30_000L,
            speed = 2.0f,
            sourceHasAudio = true,
            audioAction = "keep",
            audioVolume = 1.0f,
            audioChannels = "keep",
            isGifMode = false,
            addedTracks = listOf(track("bed", startOnVideoMs = 2_000L, durationMs = 10_000L)),
        )
        assertEquals(15_000L, fast.effectiveDurationMs)
        val fastGraph = requireNotNull(fast.filterComplex)
        assertTrue(fastGraph.contains("[0:a:0]atempo=2"))
        assertTrue(fastGraph.contains("apad=whole_dur=15.000,atrim=end=15.000"))

        // GIF strips everything.
        val gif = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 30_000L,
            speed = 1.0f,
            sourceHasAudio = true,
            audioAction = "keep",
            audioVolume = 1.0f,
            audioChannels = "keep",
            isGifMode = true,
            addedTracks = listOf(track("bed")),
        )
        assertNull(gif.filterComplex)
        assertTrue(gif.shouldMuteOutput)

        // Cap at MAX_ADDED_AUDIO_TRACKS (8).
        val many = (1..12).map { track("t$it", durationMs = 5_000L) }
        val capped = VideoAudioMixPlanner.buildPlan(
            videoTimelineMs = 30_000L,
            speed = 1.0f,
            sourceHasAudio = false,
            audioAction = "keep",
            audioVolume = 1.0f,
            audioChannels = "keep",
            isGifMode = false,
            addedTracks = many,
        )
        assertEquals(VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS, capped.inputPaths.size)

        // NaN volume sanitizes safely to 1.0f.
        val sanitized = VideoAudioMixPlanner.sanitizeTrack(track("bad", volume = Float.NaN), 10_000L)
        assertEquals(1.0f, sanitized.volume, 0.001f)
    }

    @Test
    fun videoEditStateAndSummaryTrackAddedAudioWithoutForcingVideoReencode() {
        val state = VideoEditState(durationMs = 30_000L, trimEndMs = 30_000L, sourceHasAudio = false)
        assertFalse(state.hasEdits())
        assertFalse(state.hasVideoTransforms())

        val t = track("bgm", startOnVideoMs = 5_000L)
        state.addedAudioTracks = listOf(t)
        state.audioMode = AudioMode.MUTE
        assertTrue(state.hasEdits())
        assertFalse(state.hasVideoTransforms())

        val summary = buildVideoEditSummaryItems(state, VideoOutputConfig()) { "${it / 1000}s" }
        assertTrue(summary.any { it.contains("Original muted") })
        assertTrue(summary.any { it.contains("Added audio: 1/1") })

        val copy = VideoEditState()
        copy.copyFrom(state)
        assertFalse(copy.sourceHasAudio)
        assertEquals(1, copy.addedAudioTracks.size)

        state.reset(30_000L)
        assertTrue(state.addedAudioTracks.isEmpty())
        assertFalse("reset must preserve probed sourceHasAudio", state.sourceHasAudio)
        assertEquals(1, copy.addedAudioTracks.size)
    }

    @Test
    fun extractRangeValidationAndPlanMatchRequestedWindowAndFormats() {
        val valid = VideoAudioExtractor.validateRange(5_000L, 20_000L, 30_000L)
        assertTrue(valid.isSuccess)
        assertEquals(5_000L to 20_000L, valid.getOrThrow())

        assertTrue(VideoAudioExtractor.validateRange(-1L, 10_000L, 30_000L).isFailure)
        assertTrue(VideoAudioExtractor.validateRange(20_000L, 5_000L, 30_000L).isFailure)
        assertTrue(VideoAudioExtractor.validateRange(5_000L, 5_100L, 30_000L).isFailure)
        assertTrue(VideoAudioExtractor.validateRange(0L, 35_000L, 30_000L).isFailure)
        assertTrue(VideoAudioExtractor.validateRange(0L, 5_000L, 0L).isFailure)

        val aacInfo = SourceAudioInfo(hasAudio = true, codecMime = "audio/mp4a-latm", durationMs = 30_000L)
        val m4aPlan = VideoAudioExtractor.buildPlan(
            srcPath = "/in.mp4",
            outPath = "/out.m4a",
            videoDurationMs = 30_000L,
            startMs = 5_000L,
            endMs = 20_000L,
            format = AudioExtractFormat.M4A,
            sourceAudio = aacInfo,
        )
        assertEquals(15_000L, m4aPlan.durationMs)
        assertFalse(m4aPlan.fellBackFromCopy)
        assertTrue(m4aPlan.args.contains("-ss"))
        assertTrue(m4aPlan.args.contains("5.000"))
        assertTrue(m4aPlan.args.contains("-t"))
        assertTrue(m4aPlan.args.contains("15.000"))
        assertTrue(m4aPlan.args.contains("-vn"))
        assertTrue(m4aPlan.args.contains("0:a:0"))
        assertTrue(m4aPlan.args.contains("aac"))
        assertEquals("audio/mp4", m4aPlan.mimeType)

        val mp3Plan = VideoAudioExtractor.buildPlan(
            "/in.mp4", "/out.mp3", 30_000L, 5_000L, 20_000L, AudioExtractFormat.MP3, aacInfo,
        )
        assertTrue(mp3Plan.args.contains("libmp3lame"))
        assertEquals("audio/mpeg", mp3Plan.mimeType)

        val wavPlan = VideoAudioExtractor.buildPlan(
            "/in.mp4", "/out.wav", 30_000L, 5_000L, 20_000L, AudioExtractFormat.WAV, aacInfo,
        )
        assertTrue(wavPlan.args.contains("pcm_s16le"))
        assertEquals("audio/wav", wavPlan.mimeType)

        val copyMp3 = VideoAudioExtractor.buildPlan(
            "/in.mp4", "/out.mp3", 30_000L, 5_000L, 20_000L, AudioExtractFormat.COPY,
            SourceAudioInfo(hasAudio = true, codecMime = "audio/mpeg", durationMs = 30_000L),
        )
        assertEquals("mp3", copyMp3.extension)
        assertFalse(copyMp3.fellBackFromCopy)
        assertTrue(copyMp3.args.contains("copy"))

        val copyFallback = VideoAudioExtractor.buildPlan(
            "/in.mp4", "/out.m4a", 30_000L, 5_000L, 20_000L, AudioExtractFormat.COPY,
            SourceAudioInfo(hasAudio = true, codecMime = "audio/amr-wb", durationMs = 30_000L),
        )
        assertTrue(copyFallback.fellBackFromCopy)
        assertEquals("m4a", copyFallback.extension)
        assertTrue(copyFallback.args.contains("aac"))

        assertEquals("audio/mp4", SafStorageManager.getExportMimeTypeForName("clip.m4a"))
        assertEquals("audio/mpeg", SafStorageManager.getExportMimeTypeForName("clip.mp3"))
        assertEquals("audio/wav", SafStorageManager.getExportMimeTypeForName("clip.wav"))
        assertEquals("audio/ogg", SafStorageManager.getExportMimeTypeForName("clip.ogg"))
        assertEquals("audio/flac", SafStorageManager.getExportMimeTypeForName("clip.flac"))
    }
}
