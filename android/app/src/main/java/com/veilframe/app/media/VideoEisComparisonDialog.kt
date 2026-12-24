@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.media

import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.TextureView
import androidx.compose.foundation.background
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
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.findVfActivity
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow
import java.io.File

/**
 * Dedicated Before/After M3 Expressive Compose video comparison dialog for verified EIS
 * stabilization review with synchronized A/B playback and safe discard-on-dismiss cleanup.
 */
object VideoEisComparisonDialog {

    private const val TAG = "VeilFrame.EisCompare"

    fun show(
        context: Context,
        originalFile: File,
        stabilizedFile: File,
        config: VideoEisConfig,
        onAccept: () -> Unit,
        onDiscard: () -> Unit,
    ) {
        val activity = context.findVfActivity() ?: run {
            onDiscard()
            return
        }
        var decisionHandled = false
        var exoPlayer: ExoPlayer? = null

        val dialog = showVfExpressiveDialogWindow(
            activity = activity,
            horizontalPadding = 16.dp,
        ) { dlg ->
            ComparisonDialogContent(
                context = activity,
                originalFile = originalFile,
                stabilizedFile = stabilizedFile,
                config = config,
                onPlayerReady = { exoPlayer = it },
                onAccept = {
                    decisionHandled = true
                    exoPlayer?.release()
                    exoPlayer = null
                    dlg.dismiss()
                    onAccept()
                },
                onDiscard = {
                    decisionHandled = true
                    exoPlayer?.release()
                    exoPlayer = null
                    dlg.dismiss()
                    onDiscard()
                },
            )
        } ?: run {
            onDiscard()
            return
        }
        dialog.setOnDismissListener {
            exoPlayer?.release()
            exoPlayer = null
            // Back/outside dismiss is also a discard: never orphan a large MP4.
            if (!decisionHandled) {
                decisionHandled = true
                onDiscard()
            }
        }
    }

    @Composable
    private fun ComparisonDialogContent(
        context: Context,
        originalFile: File,
        stabilizedFile: File,
        config: VideoEisConfig,
        onPlayerReady: (ExoPlayer?) -> Unit,
        onAccept: () -> Unit,
        onDiscard: () -> Unit,
    ) {
        val colors = MaterialTheme.colorScheme
        val originalUri = remember(originalFile) { Uri.fromFile(originalFile) }
        val stabilizedUri = remember(stabilizedFile) { Uri.fromFile(stabilizedFile) }
        var showStabilized by remember { mutableStateOf(true) }
        var isPlaying by remember { mutableStateOf(true) }

        val player = remember(stabilizedUri) {
            try {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(stabilizedUri))
                    repeatMode = Player.REPEAT_MODE_ALL
                    volume = 0f
                    prepare()
                    playWhenReady = true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed initializing comparison player: ${t.message}")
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

        fun switchMode(stabilized: Boolean) {
            if (showStabilized == stabilized) return
            showStabilized = stabilized
            player?.let { p ->
                val currentPos = p.currentPosition
                val wasPlaying = p.isPlaying
                p.setMediaItem(MediaItem.fromUri(if (stabilized) stabilizedUri else originalUri))
                p.prepare()
                p.seekTo(currentPos)
                p.playWhenReady = wasPlaying
            }
        }

        val origKb = originalFile.length() / 1024
        val stabKb = stabilizedFile.length() / 1024

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Stabilization Review",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = colors.onSurface,
            )
            Text(
                text = "Compare the raw shaky original against the two-pass stabilized result before applying.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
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
                    color = if (showStabilized) colors.primaryContainer else colors.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = if (showStabilized) "Stabilized (smooth)" else "Original (raw)",
                        style = MaterialTheme.typography.labelSmallEmphasized,
                        color = if (showStabilized) colors.onPrimaryContainer else colors.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                ToggleButton(
                    checked = showStabilized,
                    onCheckedChange = { switchMode(true) },
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text("Stabilized", maxLines = 1)
                }
                ToggleButton(
                    checked = !showStabilized,
                    onCheckedChange = { switchMode(false) },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text("Original", maxLines = 1)
                }
            }
            Surface(
                color = colors.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Stabilization summary",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "Profile: ${config.presetProfile.label} • Smoothing: ${config.smoothing} frames\n" +
                            "Camera path: ${config.cameraPathAlgorithm.label} • Zoom: ${config.zoomPercent}%\n" +
                            "Original: $origKb KB → Stabilized: $stabKb KB",
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDiscard,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Revert")
                }
                Button(
                    onClick = onAccept,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Use Stabilized")
                }
            }
        }
    }
}
