@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.media

import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.findVfActivity
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-control M3 Expressive Compose dialog for two-pass `libvidstab` Electronic Image
 * Stabilization (EIS) with live ExoPlayer source preview and quantized slider haptics.
 */
object VideoEisDialog {

    private const val TAG = "VeilFrame.VideoEisDialog"

    fun show(
        context: Context,
        initialConfig: VideoEisConfig,
        isCurrentlyEnabled: Boolean,
        videoFile: File? = null,
        onApply: (VideoEisConfig) -> Unit,
        onDisable: () -> Unit,
        canDisable: Boolean = true,
    ) {
        val activity = context.findVfActivity() ?: return
        var previewPlayer: ExoPlayer? = null

        val dialog = showVfExpressiveDialogWindow(
            activity = activity,
            horizontalPadding = 12.dp,
        ) { dlg ->
            VideoEisDialogContent(
                context = activity,
                initialConfig = initialConfig.clamped(),
                isCurrentlyEnabled = isCurrentlyEnabled,
                canDisable = canDisable,
                videoFile = videoFile?.takeIf { it.exists() },
                onPlayerReady = { previewPlayer = it },
                onApply = { cfg ->
                    previewPlayer?.release()
                    previewPlayer = null
                    dlg.dismiss()
                    onApply(cfg.clamped())
                },
                onDisable = {
                    previewPlayer?.release()
                    previewPlayer = null
                    dlg.dismiss()
                    onDisable()
                },
                onCancel = {
                    previewPlayer?.release()
                    previewPlayer = null
                    dlg.dismiss()
                },
            )
        }
        dialog?.setOnDismissListener {
            previewPlayer?.release()
            previewPlayer = null
        }
    }

    @Composable
    private fun VideoEisDialogContent(
        context: Context,
        initialConfig: VideoEisConfig,
        isCurrentlyEnabled: Boolean,
        canDisable: Boolean,
        videoFile: File?,
        onPlayerReady: (ExoPlayer?) -> Unit,
        onApply: (VideoEisConfig) -> Unit,
        onDisable: () -> Unit,
        onCancel: () -> Unit,
    ) {
        val colors = MaterialTheme.colorScheme
        var draft by remember { mutableStateOf(initialConfig) }
        val hapticsSmooth = rememberVfSliderHaptics()
        val hapticsZoom = rememberVfSliderHaptics()
        val hapticsSharp = rememberVfSliderHaptics()

        fun markCustom(updated: VideoEisConfig) {
            draft = updated.copy(presetProfile = EisPresetProfile.CUSTOM).clamped()
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Pro Stabilization (2-Pass EIS)",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = colors.onSurface,
            )
            Text(
                text = "Two-pass FFmpeg libvidstab estimates camera motion and smooths the path. Scene cuts, moving subjects, and low-texture footage can reduce tracking quality." +
                    if (!canDisable) " Stabilization is already baked into this video; reopen the original to undo it." else "",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )

            if (videoFile != null) {
                EisSourcePreview(
                    context = context,
                    videoFile = videoFile,
                    onPlayerReady = onPlayerReady,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EisChipSection(
                    title = "Stabilization profile",
                    options = listOf(
                        "Handheld Walk" to EisPresetProfile.HANDHELD_WALK,
                        "Action / Run" to EisPresetProfile.ACTION_SPORT,
                        "Cinema Pan" to EisPresetProfile.GENTLE_CINEMA,
                        "Tripod Lock" to EisPresetProfile.TRIPOD_LOCK,
                        "Fast 540p" to EisPresetProfile.FAST_540P,
                        "Custom" to EisPresetProfile.CUSTOM,
                    ),
                    selected = draft.presetProfile,
                    onSelect = { profile ->
                        draft = if (profile != EisPresetProfile.CUSTOM) {
                            profile.createConfig().clamped()
                        } else {
                            draft.copy(presetProfile = EisPresetProfile.CUSTOM)
                        }
                    },
                )
                Text(
                    text = draft.presetProfile.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )

                HorizontalDivider(color = colors.outlineVariant)
                Text(
                    text = "Analyze pass (motion vector scan)",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = colors.onSurface,
                )

                EisChipSection(
                    title = "Shakiness sensitivity",
                    options = listOf("Low (1)" to 1, "Average (5)" to 5, "High (10)" to 10),
                    selected = closestValue(draft.shakiness, VideoEisConfig.SHAKINESS_PRESETS),
                    onSelect = { markCustom(draft.copy(shakiness = it)) },
                )
                EisChipSection(
                    title = "Detection accuracy",
                    options = listOf("Fast (1)" to 1, "Average (8)" to 8, "High (15)" to 15),
                    selected = closestValue(draft.accuracy, VideoEisConfig.ACCURACY_PRESETS),
                    onSelect = { markCustom(draft.copy(accuracy = it)) },
                )
                EisChipSection(
                    title = "Search step size",
                    options = listOf("1px Ultra" to 1, "6px Fine" to 6, "12px Med" to 12, "24px Fast" to 24, "32px Speed" to 32),
                    selected = closestValue(draft.stepSize, VideoEisConfig.STEP_SIZE_PRESETS),
                    onSelect = { markCustom(draft.copy(stepSize = it)) },
                )

                HorizontalDivider(color = colors.outlineVariant)
                Text(
                    text = "Stabilize pass (path & framing)",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = colors.onSurface,
                )

                EisSliderRow(
                    title = "Camera path smoothing",
                    valueText = "${draft.smoothing} frames",
                    value = draft.smoothing.toFloat(),
                    range = 0f..30f,
                    steps = 29,
                    enabled = !draft.tripodMode,
                    onValueChange = { v ->
                        hapticsSmooth.onValueChanged(v, 0f..30f, 30)
                        markCustom(draft.copy(smoothing = v.roundToInt()))
                    },
                )
                EisSliderRow(
                    title = "Additional static zoom",
                    valueText = if (draft.zoomPercent > 0) "+${draft.zoomPercent}%" else "${draft.zoomPercent}%",
                    value = draft.zoomPercent.toFloat(),
                    range = -5f..30f,
                    steps = 34,
                    enabled = true,
                    onValueChange = { v ->
                        hapticsZoom.onValueChanged(v, -5f..30f, 35)
                        markCustom(draft.copy(zoomPercent = v.roundToInt()))
                    },
                )

                EisChipSection(
                    title = "Adaptive edge zoom",
                    options = listOf(
                        "Off (Manual)" to EisOptZoomMode.OFF,
                        "Optimal Static" to EisOptZoomMode.OPTIMAL_STATIC,
                        "Adaptive Dynamic" to EisOptZoomMode.ADAPTIVE_DYNAMIC,
                    ),
                    selected = draft.optZoomMode,
                    onSelect = { markCustom(draft.copy(optZoomMode = it)) },
                )
                EisChipSection(
                    title = "Camera path solver",
                    options = listOf(
                        "Gaussian (Natural)" to EisCameraPathAlgorithm.GAUSS,
                        "Optimal L1 (Steady)" to EisCameraPathAlgorithm.OPT,
                    ),
                    selected = draft.cameraPathAlgorithm,
                    onSelect = { markCustom(draft.copy(cameraPathAlgorithm = it)) },
                )
                EisChipSection(
                    title = "Border edge fill",
                    options = listOf("Keep Prev / Edges" to false, "Crop Black" to true),
                    selected = draft.cropBlackBorders,
                    onSelect = { markCustom(draft.copy(cropBlackBorders = it)) },
                )
                EisChipSection(
                    title = "Warping interpolation",
                    options = listOf("Bilinear" to EisInterpolationMode.BILINEAR, "Bicubic (Crisp)" to EisInterpolationMode.BICUBIC),
                    selected = draft.interpolation,
                    onSelect = { markCustom(draft.copy(interpolation = it)) },
                )

                EisSliderRow(
                    title = "Post-warp sharpening",
                    valueText = if (draft.sharpenStrength < 0.05f) "Off" else String.format(Locale.US, "%.1fx", draft.sharpenStrength),
                    value = draft.sharpenStrength,
                    range = 0f..1.5f,
                    steps = 14,
                    enabled = true,
                    onValueChange = { v ->
                        hapticsSharp.onValueChanged(v, 0f..1.5f, 15)
                        markCustom(draft.copy(sharpenStrength = (v * 10f).roundToInt() / 10f))
                    },
                )

                EisSwitchRow(
                    title = "Virtual tripod lock",
                    subtitle = "Locks scene relative to opening frame for static talks or locked shots",
                    checked = draft.tripodMode,
                    onCheckedChange = { markCustom(draft.copy(tripodMode = it)) },
                )
                EisSwitchRow(
                    title = "Fast 540p pipeline",
                    subtitle = "Downscales analysis & transform to max 540p height for faster 4K/60fps renders",
                    checked = draft.downscaleTo540p,
                    onCheckedChange = { markCustom(draft.copy(downscaleTo540p = it)) },
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (isCurrentlyEnabled && canDisable) {
                    TextButton(
                        onClick = onDisable,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Turn Off EIS")
                    }
                }
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = { onApply(draft) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (isCurrentlyEnabled) "Re-stabilize" else "Stabilize")
                }
            }
        }
    }

    @Composable
    private fun EisSourcePreview(
        context: Context,
        videoFile: File,
        onPlayerReady: (ExoPlayer?) -> Unit,
    ) {
        val colors = MaterialTheme.colorScheme
        var isPlaying by remember { mutableStateOf(true) }
        val player = remember(videoFile) {
            try {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                    repeatMode = Player.REPEAT_MODE_ALL
                    volume = 0f
                    prepare()
                    playWhenReady = true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed creating in-dialog video preview: ${t.message}")
                null
            }
        }
        DisposableEffect(player) {
            onPlayerReady(player)
            onDispose {
                player?.release()
                onPlayerReady(null)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp)
                .clip(MaterialTheme.shapes.large)
                .background(colors.surfaceContainerLowest),
        ) {
            if (player != null) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { tv -> player.setVideoTextureView(tv) }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Surface(
                color = colors.scrim.copy(alpha = 0.65f),
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
            ) {
                Text(
                    text = "Source preview",
                    style = MaterialTheme.typography.labelSmallEmphasized,
                    color = colors.inverseOnSurface,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            IconButton(
                onClick = {
                    player?.let { p ->
                        if (p.isPlaying) {
                            p.pause()
                            isPlaying = false
                        } else {
                            p.play()
                            isPlaying = true
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(48.dp)
                    .background(colors.scrim.copy(alpha = 0.55f), CircleShape),
            ) {
                Icon(
                    painter = painterResource(if (isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play),
                    contentDescription = if (isPlaying) "Pause preview" else "Play preview",
                    tint = colors.inverseOnSurface,
                )
            }
        }
    }

    @Composable
    private fun <T> EisChipSection(
        title: String,
        options: List<Pair<String, T>>,
        selected: T,
        onSelect: (T) -> Unit,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                options.forEach { (label, value) ->
                    FilterChip(
                        selected = value == selected,
                        onClick = { onSelect(value) },
                        label = { Text(label) },
                    )
                }
            }
        }
    }

    @Composable
    private fun EisSliderRow(
        title: String,
        valueText: String,
        value: Float,
        range: ClosedFloatingPointRange<Float>,
        steps: Int,
        enabled: Boolean,
        onValueChange: (Float) -> Unit,
    ) {
        val clamped = value.coerceIn(range.start, range.endInclusive)
        val sliderState = remember(range, steps) {
            SliderState(value = clamped, steps = steps, trackRange = range)
        }
        LaunchedEffect(clamped) {
            if (sliderState.value != clamped) {
                sliderState.value = clamped
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Slider(
                state = sliderState,
                onValueChange = { next ->
                    sliderState.value = next
                    onValueChange(next)
                },
                enabled = enabled,
            )
        }
    }

    @Composable
    private fun EisSwitchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable { onCheckedChange(!checked) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = checked, onCheckedChange = null)
        }
    }

    private fun closestValue(value: Int, presets: List<Int>): Int =
        presets.minByOrNull { abs(it - value) } ?: presets.first()
}
