@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.videostudio

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.veilframe.app.R
import com.veilframe.app.media.AudioExtractFormat
import com.veilframe.app.media.AudioExtractResult
import com.veilframe.app.media.VideoAudioExtractor
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private fun formatSecondsInput(ms: Long): String {
    val sec = ms / 1000.0
    val formatted = String.format(Locale.US, "%.1f", sec)
    return if (formatted.endsWith(".0")) formatted.dropLast(2) else formatted
}

private fun parseSecondsInputToMs(raw: String): Long? {
    val cleaned = raw.trim().replace(',', '.')
    if (cleaned.isEmpty()) return null
    val sec = cleaned.toDoubleOrNull() ?: return null
    if (!sec.isFinite() || sec < 0.0) return null
    return (sec * 1000.0).roundToLong()
}

private sealed interface ExtractPhase {
    data object Ready : ExtractPhase
    data object Extracting : ExtractPhase
    data class Done(val result: AudioExtractResult.Success) : ExtractPhase
    data class Failed(val message: String) : ExtractPhase
}

/**
 * Clean, conflict-free Extract Audio dialog for Video Studio.
 * Exports a standalone audio clip from the source video for any chosen range
 * (e.g., 5s to 20s of a 30s video) without modifying video trim or edits.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoExtractAudioDialogContent(
    player: ExoPlayer,
    videoDurationMs: Long,
    videoTrimStartMs: Long,
    videoTrimEndMs: Long,
    sourceHasAudio: Boolean,
    defaultStem: String,
    formatDuration: (Long) -> String,
    formatBytes: (Long) -> String,
    onRunExtract: suspend (startMs: Long, endMs: Long, format: AudioExtractFormat, stem: String) -> AudioExtractResult,
    onSaveExtracted: (File, String) -> Unit,
    onShareExtracted: (File, String) -> Unit,
    onCleanupTempFile: (File) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val scope = rememberCoroutineScope()

    val durMs = videoDurationMs.coerceAtLeast(1L)
    val durSec = (durMs / 1000f).coerceAtLeast(0.001f)
    val hasTrim = videoTrimStartMs > 0L || (videoTrimEndMs in 1 until durMs)
    val initStart = if (hasTrim) videoTrimStartMs.coerceIn(0L, durMs) else 0L
    val initEnd = if (hasTrim) videoTrimEndMs.coerceIn(initStart, durMs) else durMs

    var startMs by remember { mutableLongStateOf(initStart) }
    var endMs by remember { mutableLongStateOf(initEnd) }
    var startText by remember { mutableStateOf(formatSecondsInput(initStart)) }
    var endText by remember { mutableStateOf(formatSecondsInput(initEnd)) }
    var startTextInvalid by remember { mutableStateOf(false) }
    var endTextInvalid by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf(AudioExtractFormat.M4A) }
    var stemText by remember { mutableStateOf("${defaultStem}_audio") }

    var isPlaying by remember { mutableStateOf(false) }
    var playheadMs by remember { mutableLongStateOf(initStart) }
    var phase by remember { mutableStateOf<ExtractPhase>(ExtractPhase.Ready) }
    var extractJob by remember { mutableStateOf<Job?>(null) }

    val rangeState = remember(durSec) {
        RangeSliderState(
            startValue = initStart / 1000f,
            endValue = initEnd / 1000f,
            trackRange = 0f..durSec,
        )
    }

    val validationError = remember(startMs, endMs, durMs, startTextInvalid, endTextInvalid) {
        when {
            startTextInvalid -> "Enter a valid non-negative start time."
            endTextInvalid -> "Enter a valid non-negative end time."
            else -> VideoAudioExtractor.validateRange(startMs, endMs, durMs).exceptionOrNull()?.message
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            extractJob?.cancel()
            val done = phase as? ExtractPhase.Done
            if (done != null) onCleanupTempFile(done.result.file)
        }
    }

    LaunchedEffect(player, isPlaying, startMs, endMs) {
        while (isActive && isPlaying) {
            val pos = player.currentPosition
            if (pos >= endMs) {
                player.seekTo(startMs)
            }
            playheadMs = pos.coerceIn(0L, durMs)
            delay(80L)
        }
    }

    fun applyRange(newStart: Long, newEnd: Long, seekTo: Long? = null) {
        val s = newStart.coerceIn(0L, durMs)
        val e = newEnd.coerceIn(s, durMs)
        startMs = s
        endMs = e
        startText = formatSecondsInput(s)
        endText = formatSecondsInput(e)
        rangeState.startValue = s / 1000f
        rangeState.endValue = e / 1000f
        if (seekTo != null) {
            val clamped = seekTo.coerceIn(0L, durMs)
            player.pause()
            player.seekTo(clamped)
            playheadMs = clamped
        }
        if (phase is ExtractPhase.Done || phase is ExtractPhase.Failed) {
            (phase as? ExtractPhase.Done)?.let { onCleanupTempFile(it.result.file) }
            phase = ExtractPhase.Ready
        }
    }

    val busy = phase is ExtractPhase.Extracting
    val donePhase = phase as? ExtractPhase.Done

    Surface(
        color = colors.surfaceContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp),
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
                        text = stringResource(R.string.vf_vs_extract_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        color = colors.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.vf_vs_extract_scope_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = {
                        extractJob?.cancel()
                        onClose()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.vf_common_close_named, stringResource(R.string.vf_vs_extract_title)),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!sourceHasAudio) {
                    Text(
                        text = stringResource(R.string.vf_vs_extract_no_audio),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    // Range preview bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalIconButton(
                            onClick = {
                                if (player.isPlaying) {
                                    player.pause()
                                } else {
                                    if (player.currentPosition < startMs || player.currentPosition >= endMs) {
                                        player.seekTo(startMs)
                                    }
                                    player.play()
                                }
                            },
                            enabled = !busy && validationError == null,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painterResource(if (isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play),
                                contentDescription = stringResource(if (isPlaying) R.string.vf_vs_extract_pause_cd else R.string.vf_vs_extract_play_cd),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${formatDuration(startMs)} → ${formatDuration(endMs)}",
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = colors.onSurface,
                            )
                            Text(
                                text = stringResource(
                                    R.string.vf_vs_extract_meta,
                                    formatDuration((endMs - startMs).coerceAtLeast(0L)),
                                    formatDuration(durMs),
                                    formatDuration(playheadMs),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }

                    val rangeHaptics = rememberVfSliderHaptics()
                    RangeSlider(
                        state = rangeState,
                        enabled = !busy,
                        onValueChange = { next ->
                            val s = (next.start.coerceIn(0f, durSec) * 1000f).roundToLong()
                            val e = (next.endInclusive.coerceIn(next.start, durSec) * 1000f).roundToLong()
                            rangeState.startValue = s / 1000f
                            rangeState.endValue = e / 1000f
                            if (abs(s - startMs) > 20L) {
                                rangeHaptics.onValueChanged(s / 1000f, 0f..durSec, buckets = 24)
                                applyRange(s, e, seekTo = s)
                            } else if (abs(e - endMs) > 20L) {
                                rangeHaptics.onValueChanged(e / 1000f, 0f..durSec, buckets = 24)
                                applyRange(s, e, seekTo = e)
                            }
                        },
                        onValueChangeFinished = { rangeHaptics.reset() },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // Direct numeric start / end entry + steppers (e.g., 5s to 20s)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedTextField(
                                value = startText,
                                onValueChange = { raw ->
                                    startText = raw
                                    val parsed = parseSecondsInputToMs(raw)
                                    startTextInvalid = parsed == null
                                    if (parsed != null) {
                                        startMs = parsed
                                        if (parsed in 0L..durMs && parsed <= endMs) {
                                            rangeState.startValue = parsed / 1000f
                                        }
                                        if (phase is ExtractPhase.Done || phase is ExtractPhase.Failed) {
                                            (phase as? ExtractPhase.Done)?.let { onCleanupTempFile(it.result.file) }
                                            phase = ExtractPhase.Ready
                                        }
                                    }
                                },
                                label = { Text(stringResource(R.string.vf_vs_extract_start_sec)) },
                                singleLine = true,
                                enabled = !busy,
                                isError = validationError != null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = { applyRange(startMs - 500L, endMs, seekTo = startMs - 500L) },
                                    enabled = !busy && startMs > 0L,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) { Text("-0.5s") }
                                OutlinedButton(
                                    onClick = { applyRange((startMs + 500L).coerceAtMost(endMs - 200L), endMs, seekTo = startMs + 500L) },
                                    enabled = !busy && startMs + 200L < endMs,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) { Text("+0.5s") }
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedTextField(
                                value = endText,
                                onValueChange = { raw ->
                                    endText = raw
                                    val parsed = parseSecondsInputToMs(raw)
                                    endTextInvalid = parsed == null
                                    if (parsed != null) {
                                        endMs = parsed
                                        if (parsed in 0L..durMs && parsed >= startMs) {
                                            rangeState.endValue = parsed / 1000f
                                        }
                                        if (phase is ExtractPhase.Done || phase is ExtractPhase.Failed) {
                                            (phase as? ExtractPhase.Done)?.let { onCleanupTempFile(it.result.file) }
                                            phase = ExtractPhase.Ready
                                        }
                                    }
                                },
                                label = { Text(stringResource(R.string.vf_vs_extract_end_sec)) },
                                singleLine = true,
                                enabled = !busy,
                                isError = validationError != null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = { applyRange(startMs, (endMs - 500L).coerceAtLeast(startMs + 200L), seekTo = endMs - 500L) },
                                    enabled = !busy && endMs - 200L > startMs,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) { Text("-0.5s") }
                                OutlinedButton(
                                    onClick = { applyRange(startMs, (endMs + 500L).coerceAtMost(durMs), seekTo = endMs + 500L) },
                                    enabled = !busy && endMs < durMs,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) { Text("+0.5s") }
                            }
                        }
                    }

                    if (validationError != null) {
                        Text(
                            text = validationError,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    // Quick range presets
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(
                            selected = startMs == 0L && abs(endMs - minOf(15_000L, durMs)) < 100L,
                            onClick = { applyRange(0L, minOf(15_000L, durMs), seekTo = 0L) },
                            enabled = !busy,
                            label = { Text(stringResource(R.string.vf_vs_preset_15s)) },
                        )
                        FilterChip(
                            selected = false,
                            onClick = { applyRange(durMs / 4L, (durMs * 3L) / 4L, seekTo = durMs / 4L) },
                            enabled = !busy,
                            label = { Text(stringResource(R.string.vf_vs_preset_middle)) },
                        )
                        if (hasTrim) {
                            FilterChip(
                                selected = abs(startMs - videoTrimStartMs) < 50L && abs(endMs - videoTrimEndMs) < 50L,
                                onClick = { applyRange(videoTrimStartMs, videoTrimEndMs, seekTo = videoTrimStartMs) },
                                enabled = !busy,
                                label = { Text(stringResource(R.string.vf_vs_extract_use_trim)) },
                            )
                        }
                        FilterChip(
                            selected = startMs == 0L && abs(endMs - durMs) < 100L,
                            onClick = { applyRange(0L, durMs, seekTo = 0L) },
                            enabled = !busy,
                            label = { Text(stringResource(R.string.vf_vs_preset_full)) },
                        )
                    }

                    // Format selection
                    Text(stringResource(R.string.vf_common_format), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AudioExtractFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = format == fmt,
                                onClick = {
                                    format = fmt
                                    if (phase is ExtractPhase.Done || phase is ExtractPhase.Failed) {
                                        (phase as? ExtractPhase.Done)?.let { onCleanupTempFile(it.result.file) }
                                        phase = ExtractPhase.Ready
                                    }
                                },
                                enabled = !busy,
                                label = { Text(fmt.label, maxLines = 1) },
                            )
                        }
                    }
                    if (format == AudioExtractFormat.COPY) {
                        Text(
                            text = stringResource(R.string.vf_vs_extract_copy_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }

                    OutlinedTextField(
                        value = stemText,
                        onValueChange = { stemText = it },
                        label = { Text(stringResource(R.string.vf_common_output_filename)) },
                        suffix = {
                            if (format != AudioExtractFormat.COPY) {
                                Text(".${format.defaultExtension}")
                            }
                        },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // Status / Result area
                    AnimatedContent(
                        targetState = phase,
                        transitionSpec = {
                            fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                        },
                        label = "extract_audio_phase",
                    ) { cur ->
                        when (cur) {
                            ExtractPhase.Ready -> Unit
                            ExtractPhase.Extracting -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    Text(
                                        text = stringResource(R.string.vf_vs_extract_running),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            }
                            is ExtractPhase.Done -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    VfStatusBadge(
                                        label = stringResource(
                                            R.string.vf_vs_extract_done_badge,
                                            formatBytes(cur.result.sizeBytes),
                                            formatDuration(cur.result.durationMs),
                                            cur.result.extension.uppercase(Locale.US),
                                        ),
                                        tone = VfStatusTone.SUCCESS,
                                    )
                                    if (cur.result.fellBackFromCopy) {
                                        Text(
                                            text = stringResource(R.string.vf_vs_extract_copy_fallback),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            is ExtractPhase.Failed -> {
                                Surface(
                                    color = colors.errorContainer,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = cur.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onErrorContainer,
                                        modifier = Modifier
                                            .padding(12.dp)
                                            .semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    !sourceHasAudio -> {
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = onClose,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(android.R.string.ok)) }
                    }
                    busy -> {
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                extractJob?.cancel()
                                extractJob = null
                                phase = ExtractPhase.Ready
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.vf_common_cancel)) }
                    }
                    donePhase != null -> {
                        OutlinedButton(
                            onClick = {
                                onShareExtracted(donePhase.result.file, donePhase.result.mimeType)
                            },
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vf_common_share), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                        }
                        Button(
                            onClick = {
                                onSaveExtracted(donePhase.result.file, donePhase.result.mimeType)
                            },
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vf_vs_extract_save_btn), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    else -> {
                        OutlinedButton(
                            onClick = onClose,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.vf_common_cancel)) }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                player.pause()
                                phase = ExtractPhase.Extracting
                                val reqStart = startMs
                                val reqEnd = endMs
                                val reqFormat = format
                                val reqStem = stemText.ifBlank { "${defaultStem}_audio" }
                                extractJob = scope.launch {
                                    val res = onRunExtract(reqStart, reqEnd, reqFormat, reqStem)
                                    phase = when (res) {
                                        is AudioExtractResult.Success -> ExtractPhase.Done(res)
                                        is AudioExtractResult.Failure -> {
                                            if (res.cancelled) ExtractPhase.Ready else ExtractPhase.Failed(res.message)
                                        }
                                    }
                                    extractJob = null
                                }
                            },
                            enabled = validationError == null,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_file_download), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vf_vs_extract_action), maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
