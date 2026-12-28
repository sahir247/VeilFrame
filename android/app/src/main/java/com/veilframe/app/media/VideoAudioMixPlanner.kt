package com.veilframe.app.media

import java.util.Locale
import kotlin.math.abs

/**
 * Pure, unit-testable planner for multi-track Video Studio audio mixing.
 *
 * Timeline coordinates on [AudioOverlayTrack.startOnVideoMs] are relative to the
 * exported video timeline (after trim and speed adjustment), keeping drag placement
 * unambiguous and conflict-free.
 */
object VideoAudioMixPlanner {

    const val MAX_ADDED_AUDIO_TRACKS = 8
    const val MIN_VOLUME = 0.0f
    const val MAX_VOLUME = 2.0f
    const val MIN_CLIP_DURATION_MS = 100L
    const val MIX_SAMPLE_RATE = 44100

    data class PlannedMix(
        val inputPaths: List<String>,
        val filterComplex: String?,
        val outputAudioMap: String?,
        val effectiveDurationMs: Long,
        val activeTracks: List<AudioOverlayTrack>,
        val includeOriginalAudio: Boolean,
        val shouldMuteOutput: Boolean,
        val requiresAudioEncode: Boolean,
    )

    fun effectiveOutputDurationMs(videoTimelineMs: Long, speed: Float): Long {
        if (videoTimelineMs <= 0L) return 0L
        val safeSpeed = if (speed.isFinite() && speed > 0.05f) speed else 1.0f
        return (videoTimelineMs / safeSpeed.toDouble()).toLong().coerceAtLeast(1L)
    }

    fun sanitizeTrack(track: AudioOverlayTrack, videoTimelineMs: Long): AudioOverlayTrack {
        val safeDur = track.durationMs.coerceAtLeast(0L)
        val safeClipStart = track.clipStartMs.coerceIn(0L, safeDur)
        val safeClipEnd = track.clipEndMs.coerceIn(safeClipStart, safeDur)
        val maxStart = videoTimelineMs.coerceAtLeast(0L)
        val safeStartOnVideo = track.startOnVideoMs.coerceIn(0L, maxStart)
        val safeVol = if (track.volume.isFinite()) track.volume.coerceIn(MIN_VOLUME, MAX_VOLUME) else 1.0f
        return track.copy(
            startOnVideoMs = safeStartOnVideo,
            clipStartMs = safeClipStart,
            clipEndMs = safeClipEnd,
            volume = safeVol,
        )
    }

    /**
     * Plans the FFmpeg audio filter graph and extra inputs for video export.
     *
     * Rules:
     * - GIF mode always strips all audio.
     * - When [addedTracks] has no active unmuted tracks, [filterComplex] is null so the
     *   caller preserves the exact single-stream `-af` / stream-copy fast path.
     * - When [sourceHasAudio] is false, `[0:a:0]` is never referenced.
     * - When [audioAction] is `"mute"`, original video audio is silenced, while active
     *   unmuted added tracks are still mixed into the exported video.
     * - Multiple overlapping tracks use `normalize=0` + `alimiter=limit=0.98:level=0`
     *   so adding a second track never unexpectedly halves existing loudness or clips.
     * - Output audio is padded/trimmed to the exact effective video duration so short
     *   overlays never truncate the video and long overlays never extend past it.
     */
    fun buildPlan(
        videoTimelineMs: Long,
        speed: Float,
        sourceHasAudio: Boolean,
        audioAction: String,
        audioVolume: Float,
        audioChannels: String,
        isGifMode: Boolean,
        addedTracks: List<AudioOverlayTrack>,
    ): PlannedMix {
        val safeSpeed = if (speed.isFinite() && speed > 0.05f) speed else 1.0f
        val effectiveDurMs = effectiveOutputDurationMs(videoTimelineMs, safeSpeed)
        if (isGifMode) {
            return PlannedMix(
                inputPaths = emptyList(),
                filterComplex = null,
                outputAudioMap = null,
                effectiveDurationMs = effectiveDurMs,
                activeTracks = emptyList(),
                includeOriginalAudio = false,
                shouldMuteOutput = true,
                requiresAudioEncode = false,
            )
        }

        val originalMuted = audioAction.equals("mute", ignoreCase = true)
        val includeOriginal = sourceHasAudio && !originalMuted
        val activeTracks = addedTracks
            .take(MAX_ADDED_AUDIO_TRACKS)
            .map { sanitizeTrack(it, effectiveDurMs.takeIf { d -> d > 0L } ?: Long.MAX_VALUE) }
            .filter { track ->
                !track.muted &&
                    track.stagedFilePath.isNotBlank() &&
                    track.durationMs > 0L &&
                    track.clipEndMs - track.clipStartMs >= MIN_CLIP_DURATION_MS &&
                    track.volume > 0.001f &&
                    (effectiveDurMs <= 0L || track.startOnVideoMs < effectiveDurMs)
            }

        if (activeTracks.isEmpty()) {
            return PlannedMix(
                inputPaths = emptyList(),
                filterComplex = null,
                outputAudioMap = null,
                effectiveDurationMs = effectiveDurMs,
                activeTracks = emptyList(),
                includeOriginalAudio = includeOriginal,
                shouldMuteOutput = !includeOriginal,
                requiresAudioEncode = false,
            )
        }

        val targetLayout = if (audioChannels.equals("mono", ignoreCase = true)) "mono" else "stereo"
        val filterParts = mutableListOf<String>()
        val mixLabels = mutableListOf<String>()

        if (includeOriginal) {
            val origChain = mutableListOf<String>()
            val safeOrigVol = if (audioVolume.isFinite()) audioVolume.coerceIn(MIN_VOLUME, MAX_VOLUME) else 1.0f
            if (abs(safeOrigVol - 1.0f) > 0.01f) {
                origChain.add(String.format(Locale.US, "volume=%.2f", safeOrigVol))
            }
            if (abs(safeSpeed - 1.0f) >= 0.01f) {
                val atempo = VideoProcessor.buildAtempoChain(safeSpeed)
                if (atempo.isNotEmpty()) origChain.add(atempo)
            }
            origChain.add("asetpts=PTS-STARTPTS")
            origChain.add("aformat=sample_fmts=fltp:sample_rates=$MIX_SAMPLE_RATE:channel_layouts=$targetLayout")
            filterParts.add("[0:a:0]${origChain.joinToString(",")}[a_orig]")
            mixLabels.add("[a_orig]")
        }

        val inputPaths = mutableListOf<String>()
        activeTracks.forEachIndexed { idx, track ->
            val inputIdx = idx + 1
            inputPaths.add(track.stagedFilePath)
            val availableMs = if (effectiveDurMs > 0L) {
                (effectiveDurMs - track.startOnVideoMs).coerceAtLeast(0L)
            } else {
                track.clipDurationMs
            }
            val playableMs = minOf(track.clipDurationMs, availableMs).coerceAtLeast(MIN_CLIP_DURATION_MS)
            val startSec = track.clipStartMs / 1000.0
            val endSec = (track.clipStartMs + playableMs) / 1000.0
            val chain = mutableListOf<String>()
            chain.add(String.format(Locale.US, "atrim=start=%.3f:end=%.3f", startSec, endSec))
            chain.add("asetpts=PTS-STARTPTS")
            if (abs(track.volume - 1.0f) > 0.01f) {
                chain.add(String.format(Locale.US, "volume=%.2f", track.volume))
            }
            chain.add("aformat=sample_fmts=fltp:sample_rates=$MIX_SAMPLE_RATE:channel_layouts=$targetLayout")
            if (track.startOnVideoMs > 0L) {
                chain.add("adelay=${track.startOnVideoMs}:all=1")
            }
            val label = "a_add_$idx"
            filterParts.add("[$inputIdx:a:0]${chain.joinToString(",")}[$label]")
            mixLabels.add("[$label]")
        }

        val durationTail = if (effectiveDurMs > 0L) {
            val durSec = effectiveDurMs / 1000.0
            String.format(Locale.US, "apad=whole_dur=%.3f,atrim=end=%.3f", durSec, durSec)
        } else {
            null
        }

        val finalPost = mutableListOf<String>()
        if (durationTail != null) finalPost.add(durationTail)
        finalPost.add("alimiter=limit=0.98:level=0")

        if (mixLabels.size == 1) {
            val onlyLabel = mixLabels.single()
            filterParts.add("${onlyLabel}${finalPost.joinToString(",")}[a_out]")
        } else {
            val amix = "amix=inputs=${mixLabels.size}:duration=longest:dropout_transition=0:normalize=0"
            filterParts.add("${mixLabels.joinToString("")}$amix,${finalPost.joinToString(",")}[a_out]")
        }

        return PlannedMix(
            inputPaths = inputPaths,
            filterComplex = filterParts.joinToString(";"),
            outputAudioMap = "[a_out]",
            effectiveDurationMs = effectiveDurMs,
            activeTracks = activeTracks,
            includeOriginalAudio = includeOriginal,
            shouldMuteOutput = false,
            requiresAudioEncode = true,
        )
    }

    fun countActiveUnmutedTracks(tracks: List<AudioOverlayTrack>, videoTimelineMs: Long): Int {
        return tracks.take(MAX_ADDED_AUDIO_TRACKS).count { track ->
            val clean = sanitizeTrack(track, videoTimelineMs.coerceAtLeast(0L))
            !clean.muted &&
                clean.clipDurationMs >= MIN_CLIP_DURATION_MS &&
                clean.volume > 0.001f &&
                (videoTimelineMs <= 0L || clean.startOnVideoMs < videoTimelineMs)
        }
    }
}
