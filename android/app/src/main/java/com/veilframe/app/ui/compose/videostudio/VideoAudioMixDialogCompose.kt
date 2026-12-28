@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.videostudio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.veilframe.app.R
import com.veilframe.app.media.AudioMode
import com.veilframe.app.media.AudioOverlayTrack
import com.veilframe.app.media.VideoAudioMixPlanner
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val ORIGINAL_LANE_ID = "__original__"
private const val SNAP_THRESHOLD_MS = 250L
private const val GRID_STEP_MS = 500L

private val AUDIO_MODE_CHOICES = listOf(
    AudioMode.KEEP to "Keep",
    AudioMode.COMPRESS_AAC_128K to "AAC 128k",
    AudioMode.VOICE_64K to "Voice 64k",
    AudioMode.MUTE to "Mute",
)

private val AUDIO_CHANNELS = listOf("keep" to "Keep", "stereo" to "Stereo", "mono" to "Mono")

/**
 * Multi-track Audio Mixer & timeline dialog for Video Studio.
 *
 * Users can adjust the video's original audio independently, add up to
 * [VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS] external audio files, drag any
 * added clip horizontally across the exported video timeline, trim individual
 * clips, mute/adjust volumes (0%–200%), and audition the aligned mix in real time.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoAudioMixDialogContent(
    videoPlayer: ExoPlayer,
    videoTimelineMs: Long,
    trimStartMs: Long,
    isTrimmed: Boolean,
    videoSpeed: Float,
    sourceHasAudio: Boolean,
    initialMode: AudioMode,
    initialChannels: String,
    initialVolume: Float,
    initialAddedTracks: List<AudioOverlayTrack>,
    isImportingAudio: Boolean,
    importError: String?,
    formatDuration: (Long) -> String,
    onRegisterImportListener: (((List<AudioOverlayTrack>) -> Unit)?) -> Unit,
    onAddAudioClicked: () -> Unit,
    onSyncPreview: (playheadMs: Long, isPlaying: Boolean, origMuted: Boolean, origVol: Float, tracks: List<AudioOverlayTrack>) -> Unit,
    onApply: (mode: AudioMode, channels: String, volume: Float, tracks: List<AudioOverlayTrack>) -> Unit,
    onCancelWithNewTracks: (unappliedTrackPaths: Set<String>) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticFeedback.current

    val effectiveTimelineMs = remember(videoTimelineMs, videoSpeed) {
        VideoAudioMixPlanner.effectiveOutputDurationMs(videoTimelineMs, videoSpeed).coerceAtLeast(1000L)
    }

    var origMode by remember { mutableStateOf(initialMode) }
    var origChannels by remember { mutableStateOf(initialChannels.lowercase()) }
    var origVolumePct by remember { mutableIntStateOf((initialVolume * 100f).toInt().coerceIn(0, 200)) }
    val origVolumeState = remember { SliderState(value = origVolumePct.toFloat(), trackRange = 0f..200f) }

    var tracks by remember { mutableStateOf(initialAddedTracks.map { it.copy() }) }
    val initialTrackIds = remember { initialAddedTracks.mapTo(mutableSetOf()) { it.id } }
    var selectedLaneId by remember { mutableStateOf(ORIGINAL_LANE_ID) }
    var localLimitWarning by remember { mutableStateOf<String?>(null) }
    var trimExpandedTrackId by remember { mutableStateOf<String?>(null) }

    var isPlaying by remember { mutableStateOf(false) }
    var playheadMs by remember { mutableLongStateOf(0L) }
    val latestTracks by rememberUpdatedState(tracks)
    val latestOrigMode by rememberUpdatedState(origMode)
    val latestOrigVolumePct by rememberUpdatedState(origVolumePct)

    // Wire live import callback so picking more audio files appends cleanly without losing edits/drags.
    LaunchedEffect(Unit) {
        onRegisterImportListener { incoming ->
            val current = latestTracks
            val room = (VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS - current.size).coerceAtLeast(0)
            if (room <= 0) {
                localLimitWarning = "Track limit reached (${VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS} max)."
                onCancelWithNewTracks(incoming.mapTo(mutableSetOf()) { it.stagedFilePath })
                return@onRegisterImportListener
            }
            val accepted = incoming.take(room).map { t ->
                VideoAudioMixPlanner.sanitizeTrack(t.copy(startOnVideoMs = playheadMs.coerceIn(0L, effectiveTimelineMs)), effectiveTimelineMs)
            }
            val overflow = incoming.drop(room)
            if (overflow.isNotEmpty()) {
                localLimitWarning = "Added ${accepted.size} track(s); ${overflow.size} skipped (max ${VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS})."
                onCancelWithNewTracks(overflow.mapTo(mutableSetOf()) { it.stagedFilePath })
            } else {
                localLimitWarning = null
            }
            tracks = current + accepted
            accepted.lastOrNull()?.let { selectedLaneId = it.id }
        }
    }

    DisposableEffect(Unit) {
        onDispose { onRegisterImportListener(null) }
    }

    DisposableEffect(videoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        videoPlayer.addListener(listener)
        onDispose { videoPlayer.removeListener(listener) }
    }

    val safeSpeed = if (videoSpeed.isFinite() && videoSpeed > 0.05f) videoSpeed else 1.0f
    LaunchedEffect(videoPlayer, isPlaying, trimStartMs, effectiveTimelineMs, safeSpeed) {
        while (isActive && isPlaying) {
            val srcPos = videoPlayer.currentPosition
            val relOutMs = ((srcPos - trimStartMs).coerceAtLeast(0L) / safeSpeed.toDouble()).roundToLong()
            if (relOutMs >= effectiveTimelineMs) {
                videoPlayer.seekTo(trimStartMs)
                playheadMs = 0L
            } else {
                playheadMs = relOutMs
            }
            onSyncPreview(
                playheadMs,
                true,
                !sourceHasAudio || latestOrigMode == AudioMode.MUTE,
                latestOrigVolumePct / 100f,
                latestTracks,
            )
            delay(50L)
        }
    }

    LaunchedEffect(origMode, origVolumePct, tracks, isPlaying, playheadMs) {
        onSyncPreview(
            playheadMs,
            isPlaying,
            !sourceHasAudio || origMode == AudioMode.MUTE,
            origVolumePct / 100f,
            tracks,
        )
    }

    fun seekOutputPlayhead(targetOutMs: Long) {
        val clamped = targetOutMs.coerceIn(0L, effectiveTimelineMs)
        playheadMs = clamped
        val sourceTarget = trimStartMs + (clamped * safeSpeed.toDouble()).roundToLong()
        videoPlayer.seekTo(sourceTarget)
    }

    fun updateTrack(id: String, transform: (AudioOverlayTrack) -> AudioOverlayTrack) {
        tracks = tracks.map { track ->
            if (track.id == id) VideoAudioMixPlanner.sanitizeTrack(transform(track), effectiveTimelineMs) else track
        }
    }

    fun dismissCancelling() {
        val unappliedPaths = tracks
            .filter { it.id !in initialTrackIds }
            .mapTo(mutableSetOf()) { it.stagedFilePath }
        onCancelWithNewTracks(unappliedPaths)
        onClose()
    }

    val hasBoost = origVolumePct > 100 || tracks.any { !it.muted && it.volume > 1.01f }
    val selectedTrack = tracks.find { it.id == selectedLaneId }

    Surface(
        color = colors.surfaceContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 16.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vf_vs_audio_mix_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (isTrimmed) {
                            stringResource(R.string.vf_vs_audio_timeline_trimmed, formatDuration(effectiveTimelineMs))
                        } else {
                            stringResource(R.string.vf_vs_audio_timeline_full, formatDuration(effectiveTimelineMs))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                IconButton(onClick = ::dismissCancelling, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.vf_common_close_named, stringResource(R.string.vf_vs_audio_mix_title)),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .animateContentSize(motion.defaultSpatialSpec()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Playback & add-track bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = {
                            if (videoPlayer.isPlaying) {
                                videoPlayer.pause()
                            } else {
                                if (playheadMs >= effectiveTimelineMs - 100L) seekOutputPlayhead(0L)
                                videoPlayer.play()
                            }
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painterResource(if (isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play),
                            contentDescription = stringResource(if (isPlaying) R.string.vf_vs_audio_preview_pause_cd else R.string.vf_vs_audio_preview_play_cd),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${formatDuration(playheadMs)} / ${formatDuration(effectiveTimelineMs)}",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = colors.onSurface,
                        )
                        if (abs(safeSpeed - 1.0f) >= 0.01f) {
                            Text(
                                text = stringResource(R.string.vf_vs_audio_speed_note, safeSpeed),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        } else if (hasBoost) {
                            Text(
                                text = stringResource(R.string.vf_vs_audio_boost_preview_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onAddAudioClicked,
                        enabled = !isImportingAudio && tracks.size < VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.vf_vs_audio_add_btn), maxLines = 1)
                    }
                }

                AnimatedVisibility(visible = isImportingAudio) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = stringResource(R.string.vf_vs_audio_importing),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                val activeNotice = localLimitWarning ?: importError
                if (!activeNotice.isNullOrBlank()) {
                    Text(
                        text = activeNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                // Multi-track Timeline
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.vf_vs_audio_timeline_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = stringResource(R.string.vf_vs_audio_track_count, tracks.size, VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }

                    AudioTimelineRuler(
                        timelineDurationMs = effectiveTimelineMs,
                        playheadMs = playheadMs,
                        formatDuration = formatDuration,
                        onSeek = ::seekOutputPlayhead,
                    )

                    // Lane 0: Original Video Audio
                    OriginalAudioTimelineLane(
                        selected = selectedLaneId == ORIGINAL_LANE_ID,
                        sourceHasAudio = sourceHasAudio,
                        muted = origMode == AudioMode.MUTE,
                        volumePct = origVolumePct,
                        timelineDurationMs = effectiveTimelineMs,
                        playheadMs = playheadMs,
                        onSelect = { selectedLaneId = ORIGINAL_LANE_ID },
                    )

                    // Lanes 1..N: Added Audio Clips (draggable)
                    if (tracks.isEmpty()) {
                        Text(
                            text = stringResource(R.string.vf_vs_audio_empty_tracks_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    } else {
                        tracks.forEach { track ->
                            AddedAudioTimelineLane(
                                track = track,
                                selected = selectedLaneId == track.id,
                                timelineDurationMs = effectiveTimelineMs,
                                playheadMs = playheadMs,
                                formatDuration = formatDuration,
                                onSelect = { selectedLaneId = track.id },
                                onStartChanged = { newStartMs ->
                                    val snapped = snapPositionMs(newStartMs, playheadMs, effectiveTimelineMs)
                                    val prev = track.startOnVideoMs
                                    if (snapped != prev && (snapped == 0L || snapped == playheadMs || abs(snapped - prev) >= GRID_STEP_MS)) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    updateTrack(track.id) { it.copy(startOnVideoMs = snapped) }
                                },
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))

                // Selected Track / Original Inspector (single calm section, no nested card soup)
                if (selectedTrack == null) {
                    OriginalAudioInspector(
                        sourceHasAudio = sourceHasAudio,
                        mode = origMode,
                        channels = origChannels,
                        volumePct = origVolumePct,
                        volumeState = origVolumeState,
                        onModeChange = { origMode = it },
                        onChannelsChange = { origChannels = it },
                        onVolumeChange = { pct -> origVolumePct = pct },
                    )
                } else {
                    AddedAudioTrackInspector(
                        track = selectedTrack,
                        timelineDurationMs = effectiveTimelineMs,
                        playheadMs = playheadMs,
                        trimExpanded = trimExpandedTrackId == selectedTrack.id,
                        formatDuration = formatDuration,
                        onToggleTrimExpanded = {
                            trimExpandedTrackId = if (trimExpandedTrackId == selectedTrack.id) null else selectedTrack.id
                        },
                        onToggleMute = {
                            updateTrack(selectedTrack.id) { it.copy(muted = !it.muted) }
                        },
                        onVolumeChange = { newVol ->
                            updateTrack(selectedTrack.id) { it.copy(volume = newVol) }
                        },
                        onNudgeStart = { deltaMs ->
                            updateTrack(selectedTrack.id) {
                                it.copy(startOnVideoMs = (it.startOnVideoMs + deltaMs).coerceIn(0L, effectiveTimelineMs))
                            }
                        },
                        onAlignToPlayhead = {
                            updateTrack(selectedTrack.id) {
                                it.copy(startOnVideoMs = playheadMs.coerceIn(0L, effectiveTimelineMs))
                            }
                        },
                        onClipTrimChange = { cStart, cEnd ->
                            updateTrack(selectedTrack.id) {
                                it.copy(clipStartMs = cStart, clipEndMs = cEnd)
                            }
                        },
                        onRemove = {
                            val removed = selectedTrack
                            tracks = tracks.filterNot { it.id == removed.id }
                            selectedLaneId = ORIGINAL_LANE_ID
                            if (trimExpandedTrackId == removed.id) trimExpandedTrackId = null
                            if (removed.id !in initialTrackIds) {
                                onCancelWithNewTracks(setOf(removed.stagedFilePath))
                            }
                        },
                    )
                }
            }

            // Footer actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        origMode = AudioMode.KEEP
                        origChannels = "keep"
                        origVolumePct = 100
                        origVolumeState.value = 100f
                        val newPaths = tracks.filter { it.id !in initialTrackIds }.mapTo(mutableSetOf()) { it.stagedFilePath }
                        tracks = emptyList()
                        selectedLaneId = ORIGINAL_LANE_ID
                        trimExpandedTrackId = null
                        if (newPaths.isNotEmpty()) onCancelWithNewTracks(newPaths)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_common_reset)) }
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = ::dismissCancelling,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_common_cancel)) }
                Button(
                    onClick = { onApply(origMode, origChannels, origVolumePct / 100f, tracks) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_common_apply)) }
            }
        }
    }
}

private fun snapPositionMs(rawMs: Long, playheadMs: Long, timelineMs: Long): Long {
    val clamped = rawMs.coerceIn(0L, timelineMs.coerceAtLeast(0L))
    if (clamped < SNAP_THRESHOLD_MS) return 0L
    if (abs(clamped - playheadMs) < SNAP_THRESHOLD_MS) return playheadMs.coerceIn(0L, timelineMs)
    return clamped
}

@Composable
private fun AudioTimelineRuler(
    timelineDurationMs: Long,
    playheadMs: Long,
    formatDuration: (Long) -> String,
    onSeek: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val safeDur = timelineDurationMs.coerceAtLeast(1L)
    val playFraction = (playheadMs.toFloat() / safeDur).coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text("00:00.0", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(formatDuration(safeDur / 2L), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(formatDuration(safeDur), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.surfaceContainerHigh)
                .pointerInput(safeDur) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onSeek((frac * safeDur).roundToLong())
                    }
                }
                .pointerInput(safeDur) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val frac = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onSeek((frac * safeDur).roundToLong())
                    }
                },
        ) {
            val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
            val xPx = (playFraction * widthPx).roundToInt()
            Box(
                modifier = Modifier
                    .offset { IntOffset((xPx - 2).coerceAtLeast(0), 0) }
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(colors.primary),
            )
        }
    }
}

@Composable
private fun OriginalAudioTimelineLane(
    selected: Boolean,
    sourceHasAudio: Boolean,
    muted: Boolean,
    volumePct: Int,
    timelineDurationMs: Long,
    playheadMs: Long,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val safeDur = timelineDurationMs.coerceAtLeast(1L)
    val playFraction = (playheadMs.toFloat() / safeDur).coerceIn(0f, 1f)
    val laneBg = if (selected) colors.primaryContainer else colors.surfaceContainerLow
    val contentColor = when {
        !sourceHasAudio || muted -> colors.onSurfaceVariant
        selected -> colors.onPrimaryContainer
        else -> colors.onSurface
    }
    Surface(
        color = laneBg,
        shape = RoundedCornerShape(12.dp),
        border = if (selected) BorderStroke(1.5.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics {
                this.selected = selected
                stateDescription = when {
                    !sourceHasAudio -> "No audio track"
                    muted -> "Muted"
                    else -> "Volume $volumePct percent"
                }
            }
            .clickable(onClick = onSelect),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(48.dp)) {
            val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painterResource(if (!sourceHasAudio || muted) R.drawable.ic_audio_volume_off else R.drawable.ic_audio_volume),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (!sourceHasAudio) stringResource(R.string.vf_vs_audio_original_none)
                    else stringResource(R.string.vf_vs_audio_original_lane),
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = when {
                        !sourceHasAudio -> "—"
                        muted -> stringResource(R.string.vf_vs_audio_muted_badge)
                        else -> "$volumePct%"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor,
                )
            }
            Box(
                modifier = Modifier
                    .offset { IntOffset((playFraction * widthPx).roundToInt().coerceAtLeast(0), 0) }
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(colors.primary.copy(alpha = 0.7f)),
            )
        }
    }
}

@Composable
private fun AddedAudioTimelineLane(
    track: AudioOverlayTrack,
    selected: Boolean,
    timelineDurationMs: Long,
    playheadMs: Long,
    formatDuration: (Long) -> String,
    onSelect: () -> Unit,
    onStartChanged: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val safeDur = timelineDurationMs.coerceAtLeast(1L)
    val visibleClipMs = minOf(track.clipDurationMs, (safeDur - track.startOnVideoMs).coerceAtLeast(0L))
    val pastEnd = track.startOnVideoMs >= safeDur
    val startFrac = (track.startOnVideoMs.toFloat() / safeDur).coerceIn(0f, 1f)
    val widthFrac = (visibleClipMs.toFloat() / safeDur).coerceIn(0.08f, (1f - startFrac).coerceAtLeast(0.08f))
    val playFrac = (playheadMs.toFloat() / safeDur).coerceIn(0f, 1f)

    val latestStartMs by rememberUpdatedState(track.startOnVideoMs)
    var dragAccumMs by remember(track.id) { mutableFloatStateOf(0f) }

    val clipBg = when {
        track.muted || pastEnd -> colors.surfaceContainerHighest
        selected -> colors.primaryContainer
        else -> colors.secondaryContainer
    }
    val clipFg = when {
        track.muted || pastEnd -> colors.onSurfaceVariant
        selected -> colors.onPrimaryContainer
        else -> colors.onSecondaryContainer
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceContainerLow)
                .clickable(onClick = onSelect),
        ) {
            val laneWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val offsetPx = (startFrac * laneWidthPx).roundToInt()
            val clipWidthPx = (widthFrac * laneWidthPx).roundToInt().coerceAtLeast(with(density) { 48.dp.roundToPx() })
            val clipWidthDp = with(density) { clipWidthPx.toDp() }
            val maxStartX = (laneWidthPx - with(density) { 24.dp.toPx() }).coerceAtLeast(0f)

            Surface(
                color = clipBg,
                shape = RoundedCornerShape(10.dp),
                border = if (selected) BorderStroke(1.5.dp, colors.primary) else null,
                modifier = Modifier
                    .offset { IntOffset(offsetPx.coerceIn(0, maxStartX.roundToInt()), 0) }
                    .width(clipWidthDp)
                    .fillMaxHeight()
                    .semantics {
                        this.selected = selected
                        contentDescription = track.displayName
                        stateDescription = if (track.muted) {
                            "Muted, starts at ${formatDuration(track.startOnVideoMs)}"
                        } else {
                            "Starts at ${formatDuration(track.startOnVideoMs)}, volume ${(track.volume * 100).roundToInt()} percent"
                        }
                    }
                    .pointerInput(track.id, safeDur, laneWidthPx) {
                        detectTapGestures(onTap = { onSelect() })
                    }
                    .pointerInput(track.id, safeDur, laneWidthPx) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                onSelect()
                                dragAccumMs = latestStartMs.toFloat()
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val deltaMs = (dragAmount / laneWidthPx) * safeDur
                                dragAccumMs = (dragAccumMs + deltaMs).coerceIn(0f, safeDur.toFloat())
                                onStartChanged(dragAccumMs.roundToLong())
                            },
                        )
                    },
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        painterResource(if (track.muted) R.drawable.ic_audio_volume_off else R.drawable.ic_audio_volume),
                        contentDescription = null,
                        tint = clipFg,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = track.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = clipFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Playhead line over lane
            Box(
                modifier = Modifier
                    .offset { IntOffset((playFrac * laneWidthPx).roundToInt().coerceAtLeast(0), 0) }
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(colors.primary.copy(alpha = 0.7f)),
            )
        }

        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (pastEnd) {
                    stringResource(R.string.vf_vs_audio_past_end)
                } else {
                    "${formatDuration(track.startOnVideoMs)} → ${formatDuration(minOf(track.endOnVideoMs, safeDur))}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (pastEnd) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (track.muted) stringResource(R.string.vf_vs_audio_muted_badge) else "${(track.volume * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OriginalAudioInspector(
    sourceHasAudio: Boolean,
    mode: AudioMode,
    channels: String,
    volumePct: Int,
    volumeState: SliderState,
    onModeChange: (AudioMode) -> Unit,
    onChannelsChange: (String) -> Unit,
    onVolumeChange: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.vf_vs_audio_original_lane),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = colors.onSurface,
        )
        if (!sourceHasAudio) {
            Text(
                text = stringResource(R.string.vf_vs_audio_no_source_msg),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        } else {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.vf_vs_audio_volume), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                Text("$volumePct%", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
            val volumeHaptics = rememberVfSliderHaptics()
            Slider(
                state = volumeState,
                onValueChange = {
                    volumeState.value = it
                    volumeHaptics.onValueChanged(it, 0f..200f, buckets = 20)
                    onVolumeChange(it.roundToInt())
                },
                onValueChangeFinished = { volumeHaptics.reset() },
                enabled = mode != AudioMode.MUTE,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.vf_vs_audio_mode), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AUDIO_MODE_CHOICES.forEach { (m, label) ->
                    FilterChip(selected = mode == m, onClick = { onModeChange(m) }, label = { Text(label) })
                }
            }
            Text(stringResource(R.string.vf_vs_audio_channels), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AUDIO_CHANNELS.forEach { (id, label) ->
                    FilterChip(selected = channels == id, onClick = { onChannelsChange(id) }, label = { Text(label) })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddedAudioTrackInspector(
    track: AudioOverlayTrack,
    timelineDurationMs: Long,
    playheadMs: Long,
    trimExpanded: Boolean,
    formatDuration: (Long) -> String,
    onToggleTrimExpanded: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onNudgeStart: (Long) -> Unit,
    onAlignToPlayhead: () -> Unit,
    onClipTrimChange: (Long, Long) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val volPct = (track.volume * 100f).roundToInt().coerceIn(0, 200)
    val volState = remember(track.id) { SliderState(value = volPct.toFloat(), trackRange = 0f..200f) }
    LaunchedEffect(volPct) {
        if (abs(volState.value - volPct) > 1f) volState.value = volPct.toFloat()
    }

    val clipDurSec = (track.durationMs / 1000f).coerceAtLeast(0.5f)
    val clipTrimState = remember(track.id, clipDurSec) {
        RangeSliderState(
            startValue = (track.clipStartMs / 1000f).coerceIn(0f, clipDurSec),
            endValue = (track.clipEndMs / 1000f).coerceIn(0f, clipDurSec),
            trackRange = 0f..clipDurSec,
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = track.displayName,
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onToggleMute, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(if (track.muted) R.drawable.ic_audio_volume_off else R.drawable.ic_audio_volume),
                    contentDescription = stringResource(if (track.muted) R.string.vf_vs_audio_unmute_track_cd else R.string.vf_vs_audio_mute_track_cd),
                )
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.vf_vs_audio_remove_track_cd),
                    tint = colors.error,
                )
            }
        }

        // Non-gesture accessible position controls
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            VfStatusBadge(
                label = stringResource(R.string.vf_vs_audio_start_badge, formatDuration(track.startOnVideoMs)),
                tone = VfStatusTone.INFO,
            )
            OutlinedButton(
                onClick = { onNudgeStart(-500L) },
                enabled = track.startOnVideoMs > 0L,
                shapes = ButtonDefaults.shapes(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("-0.5s") }
            OutlinedButton(
                onClick = { onNudgeStart(500L) },
                enabled = track.startOnVideoMs < timelineDurationMs,
                shapes = ButtonDefaults.shapes(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("+0.5s") }
            FilterChip(
                selected = abs(track.startOnVideoMs - playheadMs) < 50L,
                onClick = onAlignToPlayhead,
                label = { Text(stringResource(R.string.vf_vs_audio_at_playhead)) },
            )
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.vf_vs_audio_track_volume), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text("$volPct%", style = MaterialTheme.typography.labelLarge, color = colors.primary)
        }
        val trackVolHaptics = rememberVfSliderHaptics()
        Slider(
            state = volState,
            onValueChange = {
                volState.value = it
                trackVolHaptics.onValueChanged(it, 0f..200f, buckets = 20)
                onVolumeChange(it / 100f)
            },
            onValueChangeFinished = { trackVolHaptics.reset() },
            enabled = !track.muted,
            modifier = Modifier.fillMaxWidth(),
        )

        TextButton(
            onClick = onToggleTrimExpanded,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_trim), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(
                    if (trimExpanded) R.string.vf_vs_audio_hide_trim else R.string.vf_vs_audio_trim_clip,
                ),
            )
        }
        AnimatedVisibility(visible = trimExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "${formatDuration(track.clipStartMs)} → ${formatDuration(track.clipEndMs)} (${formatDuration(track.clipDurationMs)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                val trimHaptics = rememberVfSliderHaptics()
                RangeSlider(
                    state = clipTrimState,
                    onValueChange = { next ->
                        val minLenSec = (VideoAudioMixPlanner.MIN_CLIP_DURATION_MS / 1000f)
                        val s = next.start.coerceIn(0f, (clipDurSec - minLenSec).coerceAtLeast(0f))
                        val e = next.endInclusive.coerceIn((s + minLenSec).coerceAtMost(clipDurSec), clipDurSec)
                        clipTrimState.startValue = s
                        clipTrimState.endValue = e
                        trimHaptics.onValueChanged(s, 0f..clipDurSec, buckets = 20)
                        onClipTrimChange((s * 1000f).roundToLong(), (e * 1000f).roundToLong())
                    },
                    onValueChangeFinished = { trimHaptics.reset() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
