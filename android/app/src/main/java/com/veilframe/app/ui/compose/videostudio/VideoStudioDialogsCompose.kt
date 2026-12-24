package com.veilframe.app.ui.compose.videostudio

import android.graphics.Bitmap
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.media.AudioMode
import com.veilframe.app.media.preview.VideoColorFilterHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs

@Composable
internal fun VideoDialogShell(
    title: String,
    onClose: () -> Unit,
    onReset: (() -> Unit)? = null,
    resetLabel: String = "Reset",
    applyLabel: String = "Apply",
    onApply: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = "Close $title")
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                content()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onReset != null) {
                    TextButton(onClick = onReset, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(resetLabel)
                    }
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = onClose,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Cancel") }
                Button(
                    onClick = onApply,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(applyLabel) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun VideoTrimDialogContent(
    player: ExoPlayer,
    durationMs: Long,
    initialStartMs: Long,
    initialEndMs: Long,
    middleDurationSec: Float? = null,
    formatDuration: (Long) -> String,
    onApply: (startMs: Long, endMs: Long) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    val durSec = (durationMs / 1000.0).toFloat().coerceAtLeast(1f)
    val start0 = (initialStartMs / 1000.0).toFloat().coerceIn(0f, durSec)
    val end0 = (initialEndMs / 1000.0).toFloat().coerceIn(start0, durSec)

    var startSec by remember { mutableFloatStateOf(start0) }
    var endSec by remember { mutableFloatStateOf(end0) }
    var playheadMs by remember { mutableLongStateOf(initialStartMs) }
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }

    val rangeState = remember {
        RangeSliderState(
            startValue = start0,
            endValue = end0,
            steps = 0,
            trackRange = 0f..durSec,
        )
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
        }
    }

    LaunchedEffect(player, isPlaying, startSec, endSec) {
        while (isActive && isPlaying) {
            val pos = player.currentPosition
            val sMs = (startSec * 1000f).toLong()
            val eMs = (endSec * 1000f).toLong()
            if (pos >= eMs) {
                player.seekTo(sMs)
            }
            playheadMs = pos
            delay(100L)
        }
    }

    fun applyPreset(s: Float, e: Float) {
        val safeS = s.coerceIn(0f, durSec)
        val safeE = e.coerceIn(safeS, durSec)
        startSec = safeS
        endSec = safeE
        rangeState.startValue = safeS
        rangeState.endValue = safeE
        val seekMs = (safeS * 1000f).toLong()
        player.seekTo(seekMs)
        playheadMs = seekMs
    }

    VideoDialogShell(
        title = "Trim video",
        onClose = onClose,
        onReset = {
            applyPreset(0f, durSec)
            onReset()
        },
        onApply = { onApply((startSec * 1000f).toLong(), (endSec * 1000f).toLong()) },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        this.player = player
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                update = { pv -> if (pv.player !== player) pv.player = player },
                onRelease = { pv -> pv.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            if (isBuffering) {
                CircularWavyProgressIndicator(modifier = Modifier.size(36.dp))
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalIconButton(
                onClick = {
                    if (player.isPlaying) {
                        player.pause()
                    } else {
                        val sMs = (startSec * 1000f).toLong()
                        val eMs = (endSec * 1000f).toLong()
                        if (player.currentPosition < sMs || player.currentPosition >= eMs) {
                            player.seekTo(sMs)
                        }
                        player.play()
                    }
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painterResource(if (isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play),
                    contentDescription = if (isPlaying) "Pause trim preview" else "Play trim preview",
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${formatDuration((startSec * 1000f).toLong())} → ${formatDuration((endSec * 1000f).toLong())}",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
                Text(
                    text = "Length ${formatDuration(((endSec - startSec) * 1000f).toLong().coerceAtLeast(0L))} · Playhead ${formatDuration(playheadMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val trimHaptics = rememberVfSliderHaptics()
        RangeSlider(
            state = rangeState,
            onValueChange = { next ->
                val nextStart = next.start.coerceIn(0f, durSec)
                val nextEnd = next.endInclusive.coerceIn(nextStart, durSec)
                rangeState.startValue = nextStart
                rangeState.endValue = nextEnd
                if (abs(nextStart - startSec) > 0.02f) {
                    trimHaptics.onValueChanged(nextStart, 0f..durSec, buckets = 24)
                    val seekMs = (nextStart * 1000f).toLong()
                    player.pause()
                    player.seekTo(seekMs)
                    playheadMs = seekMs
                } else if (abs(nextEnd - endSec) > 0.02f) {
                    trimHaptics.onValueChanged(nextEnd, 0f..durSec, buckets = 24)
                    val seekMs = (nextEnd * 1000f).toLong()
                    player.pause()
                    player.seekTo(seekMs)
                    playheadMs = seekMs
                }
                startSec = nextStart
                endSec = nextEnd
            },
            modifier = Modifier.fillMaxWidth(),
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = abs(startSec) < 0.05f && abs(endSec - 15f.coerceAtMost(durSec)) < 0.1f,
                onClick = { applyPreset(0f, 15f.coerceAtMost(durSec)) },
                label = { Text("15s Story") },
            )
            FilterChip(
                selected = abs(startSec) < 0.05f && abs(endSec - 30f.coerceAtMost(durSec)) < 0.1f,
                onClick = { applyPreset(0f, 30f.coerceAtMost(durSec)) },
                label = { Text("30s Status") },
            )
            FilterChip(
                selected = false,
                onClick = {
                    if (middleDurationSec != null) {
                        val len = middleDurationSec.coerceAtMost(durSec)
                        val ms = ((durSec - len) / 2f).coerceAtLeast(0f)
                        applyPreset(ms, (ms + len).coerceAtMost(durSec))
                    } else {
                        applyPreset(durSec * 0.25f, durSec * 0.75f)
                    }
                },
                label = { Text("Middle") },
            )
            FilterChip(
                selected = abs(startSec) < 0.05f && abs(endSec - durSec) < 0.1f,
                onClick = { applyPreset(0f, durSec) },
                label = { Text("Full") },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoScaleDialogContent(
    initialScale: String,
    onApply: (String) -> Unit,
    onClose: () -> Unit,
) {
    var scale by remember { mutableStateOf(initialScale) }
    VideoDialogShell(
        title = "Output resolution",
        onClose = onClose,
        onReset = { scale = "Original (No scaling)" },
        onApply = { onApply(scale) },
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            VIDEO_SCALE_PRESETS.forEach { preset ->
                FilterChip(selected = scale == preset, onClick = { scale = preset }, label = { Text(preset) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoColorDialogContent(
    thumbnailBitmap: Bitmap?,
    initialProfile: String,
    onPreviewProfile: (String) -> Unit,
    onApply: (String) -> Unit,
    onClose: () -> Unit,
) {
    var profileId by remember { mutableStateOf(initialProfile) }
    val activeProfile = remember(profileId) {
        VideoColorFilterHelper.PROFILES.find { it.id.equals(profileId, ignoreCase = true) }
            ?: VideoColorFilterHelper.PROFILES.first()
    }
    LaunchedEffect(profileId) { onPreviewProfile(profileId) }

    val categories = remember {
        VideoColorFilterHelper.PROFILES.groupBy { it.category }
    }

    VideoDialogShell(
        title = "Color grade",
        onClose = onClose,
        onReset = { profileId = "Original" },
        onApply = { onApply(profileId) },
    ) {
        if (thumbnailBitmap != null && !thumbnailBitmap.isRecycled) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 210.dp),
            ) {
                AndroidView(
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            setImageBitmap(thumbnailBitmap)
                            VideoColorFilterHelper.applyColorProfileToImageView(this, profileId)
                        }
                    },
                    update = { iv ->
                        VideoColorFilterHelper.applyColorProfileToImageView(iv, profileId)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Text(activeProfile.name, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
        Text(activeProfile.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        categories.forEach { (cat, list) ->
            Text(cat, style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                list.forEach { prof ->
                    FilterChip(
                        selected = profileId.equals(prof.id, ignoreCase = true),
                        onClick = { profileId = prof.id },
                        label = { Text(prof.name, maxLines = 1) },
                    )
                }
            }
        }
    }
}

private val SPEED_CHOICES = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoSpeedDialogContent(
    initialSpeed: Float,
    onApply: (Float) -> Unit,
    onClose: () -> Unit,
) {
    var speed by remember { mutableFloatStateOf(initialSpeed) }
    VideoDialogShell(
        title = "Playback & export speed",
        onClose = onClose,
        onReset = { speed = 1.0f },
        onApply = { onApply(speed) },
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SPEED_CHOICES.forEach { s ->
                FilterChip(
                    selected = abs(speed - s) < 0.01f,
                    onClick = { speed = s },
                    label = { Text("${s}×") },
                )
            }
        }
    }
}

private val VIDEO_ASPECT_CHOICES = listOf(
    "Original",
    "Smart Auto-Reframe",
    "9:16 (Reel / Shorts / TikTok)",
    "1:1 (Square Feed)",
    "16:9 (Landscape YouTube)",
    "4:3 (Standard)",
    "3:4 (Portrait)",
    "Custom Crop",
)

private val VIDEO_ROTATIONS = listOf(0, 90, 180, 270)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoAspectDialogContent(
    initialAspect: String,
    initialCustomCrop: Int,
    initialRotation: Int,
    initialFlipH: Boolean,
    initialFlipV: Boolean,
    onApply: (aspect: String, customCrop: Int, rotation: Int, flipH: Boolean, flipV: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var aspect by remember {
        mutableStateOf(
            when {
                initialAspect.startsWith("Smart Auto-Reframe") -> "Smart Auto-Reframe"
                initialAspect in VIDEO_ASPECT_CHOICES -> initialAspect
                initialAspect.startsWith("4:3") -> "4:3 (Standard)"
                initialAspect.startsWith("3:4") -> "3:4 (Portrait)"
                else -> "Original"
            },
        )
    }
    var customCrop by remember { mutableIntStateOf(initialCustomCrop.coerceIn(0, 40)) }
    var rotation by remember { mutableIntStateOf(initialRotation) }
    var flipH by remember { mutableStateOf(initialFlipH) }
    var flipV by remember { mutableStateOf(initialFlipV) }

    val cropSlider = remember { SliderState(value = customCrop.toFloat(), steps = 39, trackRange = 0f..40f) }

    VideoDialogShell(
        title = "Aspect, crop & orientation",
        onClose = onClose,
        onReset = {
            aspect = "Original"
            customCrop = 0
            cropSlider.value = 0f
            rotation = 0
            flipH = false
            flipV = false
        },
        onApply = { onApply(aspect, customCrop, rotation, flipH, flipV) },
    ) {
        Text("Aspect ratio", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VIDEO_ASPECT_CHOICES.forEach { choice ->
                FilterChip(selected = aspect == choice, onClick = { aspect = choice }, label = { Text(choice) })
            }
        }
        if (aspect == "Custom Crop") {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text("Crop per side", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                Text("$customCrop%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            val cropHaptics = rememberVfSliderHaptics()
            Slider(
                state = cropSlider,
                onValueChange = {
                    cropSlider.value = it
                    cropHaptics.onValueChanged(it, cropSlider.trackRange, buckets = 20)
                    customCrop = it.toInt()
                },
                onValueChangeFinished = { cropHaptics.reset() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text("Rotation", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VIDEO_ROTATIONS.forEach { deg ->
                FilterChip(selected = rotation == deg, onClick = { rotation = deg }, label = { Text("${deg}°") })
            }
        }
        Text("Mirror", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = flipH, onClick = { flipH = !flipH }, label = { Text("Flip horizontal") })
            FilterChip(selected = flipV, onClick = { flipV = !flipV }, label = { Text("Flip vertical") })
        }
    }
}

private val AUDIO_MODE_CHOICES = listOf(
    AudioMode.KEEP to "Keep original",
    AudioMode.COMPRESS_AAC_128K to "AAC 128k",
    AudioMode.VOICE_64K to "Voice 64k",
    AudioMode.MUTE to "Mute / strip",
)

private val AUDIO_CHANNELS = listOf("keep" to "Keep", "stereo" to "Stereo", "mono" to "Mono")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoAudioDialogContent(
    initialMode: AudioMode,
    initialChannels: String,
    initialVolume: Float,
    onApply: (mode: AudioMode, channels: String, volume: Float) -> Unit,
    onClose: () -> Unit,
) {
    var mode by remember { mutableStateOf(initialMode) }
    var channels by remember { mutableStateOf(initialChannels.lowercase()) }
    var volumePct by remember { mutableIntStateOf((initialVolume * 100f).toInt().coerceIn(0, 200)) }
    val volumeState = remember { SliderState(value = volumePct.toFloat(), trackRange = 0f..200f) }

    VideoDialogShell(
        title = "Audio settings",
        onClose = onClose,
        onReset = {
            mode = AudioMode.KEEP
            channels = "keep"
            volumePct = 100
            volumeState.value = 100f
        },
        onApply = { onApply(mode, channels, volumePct / 100f) },
    ) {
        Text("Mode", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AUDIO_MODE_CHOICES.forEach { (m, label) ->
                FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(label) })
            }
        }
        Text("Channels", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AUDIO_CHANNELS.forEach { (id, label) ->
                FilterChip(selected = channels == id, onClick = { channels = id }, label = { Text(label) })
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Text("Volume", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text("$volumePct%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        val volumeHaptics = rememberVfSliderHaptics()
        Slider(
            state = volumeState,
            onValueChange = {
                volumeState.value = it
                volumeHaptics.onValueChanged(it, 0f..200f, buckets = 20)
                volumePct = it.toInt()
            },
            onValueChangeFinished = { volumeHaptics.reset() },
            enabled = mode != AudioMode.MUTE,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
