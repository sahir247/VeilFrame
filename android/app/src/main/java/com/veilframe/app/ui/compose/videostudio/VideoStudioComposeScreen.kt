@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.videostudio

import android.graphics.Bitmap
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.media.AudioMode
import com.veilframe.app.media.preview.VideoColorFilterHelper
import com.veilframe.app.media.whatsapp.WhatsappStatusResolution
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.vfPressScale
import kotlin.math.abs

@Composable
internal fun VideoStudioComposeScreen(
    state: VideoStudioUiState,
    thumbnailBitmap: Bitmap?,
    onAttachTextureView: (TextureView?) -> Unit,
    formatDuration: (Long) -> String,
    callbacks: VideoStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme

    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    titleContentColor = colors.onSurface,
                    navigationIconContentColor = colors.onSurface,
                    actionIconContentColor = colors.onSurface,
                ),
                navigationIcon = {
                    IconButton(onClick = callbacks.onBack, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_common_back))
                    }
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.vf_vs_title),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (state.totalCount > 1) {
                                stringResource(R.string.vf_common_n_of_m_selected, state.currentIndex + 1, state.totalCount)
                            } else {
                                stringResource(R.string.vf_vs_subtitle)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (state.hasMedia) {
                        IconButton(
                            onClick = callbacks.onAddMoreVideos,
                            enabled = !state.isProcessing,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.vf_vs_add_more_cd))
                        }
                        TextButton(
                            onClick = callbacks.onClearAll,
                            enabled = !state.isProcessing,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.vf_common_clear))
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (state.hasMedia) {
                VideoStudioBottomDock(state = state, callbacks = callbacks)
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val isExpanded = maxWidth >= 840.dp && state.hasMedia

            AnimatedContent(
                targetState = state.hasMedia,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f)) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.98f))
                },
                label = "video_studio_content",
            ) { hasMedia ->
                if (!hasMedia) {
                    VideoStudioEmptyPane(
                        isLoading = state.isLoading,
                        loadingStatus = state.loadingStatus,
                        onPickVideos = callbacks.onPickVideos,
                    )
                } else if (isExpanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            VideoStudioPlayerSection(
                                state = state,
                                thumbnailBitmap = thumbnailBitmap,
                                onAttachTextureView = onAttachTextureView,
                                formatDuration = formatDuration,
                                callbacks = callbacks,
                            )
                            VideoStudioBatchStrip(state = state, callbacks = callbacks)
                        }
                        Column(
                            modifier = Modifier
                                .width(400.dp)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            VideoStudioToolsSection(state, callbacks)
                            VideoStudioAiSection(state, callbacks)
                            VideoStudioSummarySection(state, callbacks)
                            VideoStudioOutputSection(state, callbacks)
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        VideoStudioPlayerSection(
                            state = state,
                            thumbnailBitmap = thumbnailBitmap,
                            onAttachTextureView = onAttachTextureView,
                            formatDuration = formatDuration,
                            callbacks = callbacks,
                        )
                        VideoStudioBatchStrip(state = state, callbacks = callbacks)
                        VideoStudioToolsSection(state, callbacks)
                        VideoStudioAiSection(state, callbacks)
                        VideoStudioSummarySection(state, callbacks)
                        VideoStudioOutputSection(state, callbacks)
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoStudioEmptyPane(
    isLoading: Boolean,
    loadingStatus: String,
    onPickVideos: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VfMorphingIconBadge(
            iconRes = R.drawable.ic_tab_video,
            active = true,
            size = 88.dp,
            iconSize = 40.dp,
            inactivePolygon = MaterialShapes.Circle,
            activePolygon = MaterialShapes.Cookie9Sided,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.vf_vs_empty_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.vf_vs_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        Spacer(Modifier.height(24.dp))
        VfExpressiveReveal(visible = isLoading) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.widthIn(max = 260.dp).padding(bottom = 16.dp),
            ) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(loadingStatus.ifBlank { stringResource(R.string.vf_common_loading) }, style = MaterialTheme.typography.bodySmall)
            }
        }
        val pickInteraction = remember { MutableInteractionSource() }
        Button(
            onClick = onPickVideos,
            enabled = !isLoading,
            shapes = ButtonDefaults.shapes(),
            interactionSource = pickInteraction,
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
            modifier = Modifier.heightIn(min = 52.dp).vfPressScale(pickInteraction),
        ) {
            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.vf_vs_choose_videos))
        }
    }
}

@Composable
private fun VideoStudioPlayerSection(
    state: VideoStudioUiState,
    thumbnailBitmap: Bitmap?,
    onAttachTextureView: (TextureView?) -> Unit,
    formatDuration: (Long) -> String,
    callbacks: VideoStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    val safeThumb = remember(thumbnailBitmap) { thumbnailBitmap?.takeUnless { it.isRecycled }?.asImageBitmap() }
    val minSec = (state.trimStartMs / 1000f).coerceAtLeast(0f)
    val maxSec = (state.trimEndMs.takeIf { it > state.trimStartMs } ?: state.totalDurationMs).div(1000f)
        .coerceAtLeast(minSec + 0.5f)
    var isDragging by remember { mutableStateOf(false) }
    val scrubberState = remember(minSec, maxSec) {
        SliderState(
            value = (state.positionMs / 1000f).coerceIn(minSec, maxSec),
            trackRange = minSec..maxSec,
        )
    }
    LaunchedEffect(state.positionMs, isDragging, minSec, maxSec) {
        if (!isDragging) {
            val target = (state.positionMs / 1000f).coerceIn(minSec, maxSec)
            if (abs(scrubberState.value - target) > 0.05f) {
                scrubberState.value = target
            }
        }
    }

    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 190.dp, max = 320.dp)
                    .aspectRatio(16f / 9f, matchHeightConstraintsFirst = false)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.surfaceContainerLowest),
                contentAlignment = Alignment.Center,
            ) {
                val aspect = state.previewAspectRatio.coerceIn(0.35f, 3.0f)
                val activeCrop = state.previewCropSpec?.takeUnless { it.isIdentity() }
                val cropFactor = if (activeCrop == null) state.previewCropFactor.coerceIn(0.25f, 1.0f) else 1f
                Box(
                    modifier = Modifier
                        .fillMaxHeight(cropFactor)
                        .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                        .clip(RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val cropScaleX = activeCrop?.let { (1f / it.widthFraction).coerceIn(1f, 12f) } ?: 1f
                    val cropScaleY = activeCrop?.let { (1f / it.heightFraction).coerceIn(1f, 12f) } ?: 1f
                    val shiftNormX = activeCrop?.let { 0.5f - (it.left + it.right) / 2f } ?: 0f
                    val shiftNormY = activeCrop?.let { 0.5f - (it.top + it.bottom) / 2f } ?: 0f
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (activeCrop != null) {
                                    scaleX = cropScaleX
                                    scaleY = cropScaleY
                                    translationX = shiftNormX * size.width * cropScaleX
                                    translationY = shiftNormY * size.height * cropScaleY
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                TextureView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    visibility = View.VISIBLE
                                    onAttachTextureView(this)
                                }
                            },
                            update = { tv ->
                                tv.rotation = state.previewRotationDeg
                                tv.scaleX = if (state.previewFlipH) -1f else 1f
                                tv.scaleY = if (state.previewFlipV) -1f else 1f
                                VideoColorFilterHelper.applyColorProfileToView(tv, state.colorProfile)
                            },
                            onRelease = { tv ->
                                onAttachTextureView(null)
                                tv.surfaceTextureListener = null
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (state.showThumbnailOverlay && safeThumb != null) {
                            Image(
                                bitmap = safeThumb,
                                contentDescription = stringResource(R.string.vf_vs_frame_preview_cd),
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        rotationZ = state.previewRotationDeg
                                        scaleX = if (state.previewFlipH) -1f else 1f
                                        scaleY = if (state.previewFlipV) -1f else 1f
                                    },
                            )
                        }
                    }
                }
                if (state.isBuffering) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(40.dp))
                }
                Box(modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    VfStatusBadge(label = state.speedBadgeText, tone = VfStatusTone.INFO)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilledTonalIconButton(onClick = callbacks.onTogglePlayPause, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painterResource(if (state.isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play),
                        contentDescription = stringResource(if (state.isPlaying) R.string.vf_vs_pause_cd else R.string.vf_vs_play_cd),
                    )
                }
                IconButton(onClick = callbacks.onReplay, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.vf_vs_replay_cd))
                }
                IconButton(onClick = callbacks.onToggleMute, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painterResource(if (state.isMuted) R.drawable.ic_audio_volume_off else R.drawable.ic_audio_volume),
                        contentDescription = stringResource(if (state.isMuted) R.string.vf_vs_unmute_cd else R.string.vf_vs_mute_cd),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = state.trimDurationLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    maxLines = 1,
                )
            }

            Column {
                val scrubHaptics = rememberVfSliderHaptics()
                Slider(
                    state = scrubberState,
                    onValueChange = { value ->
                        if (!isDragging) {
                            isDragging = true
                            callbacks.onScrubStarted()
                        }
                        scrubberState.value = value
                        scrubHaptics.onValueChanged(value, scrubberState.trackRange, buckets = 24)
                        callbacks.onScrubChanged((value * 1000f).toLong())
                    },
                    onValueChangeFinished = {
                        isDragging = false
                        scrubHaptics.reset()
                        callbacks.onScrubFinished((scrubberState.value * 1000f).toLong())
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = formatDuration(state.positionMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatDuration(state.trimEndMs.takeIf { it > 0L } ?: state.totalDurationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.currentFileName,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = state.beforeStatsText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = state.afterStatsText,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                IconButton(
                    onClick = callbacks.onRemoveCurrent,
                    enabled = !state.isProcessing,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.vf_vs_remove_current_cd))
                }
            }
        }
    }
}

@Composable
private fun VideoStudioBatchStrip(
    state: VideoStudioUiState,
    callbacks: VideoStudioCallbacks,
) {
    if (state.totalCount <= 1) return
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(
            onClick = { callbacks.onSelectIndex(state.currentIndex - 1) },
            enabled = state.currentIndex > 0 && !state.isProcessing,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_vs_prev_cd))
        }
        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.thumbnails, key = { it.index }) { thumb ->
                val selected = thumb.index == state.currentIndex
                val safeThumb = remember(thumb.thumbnailBitmap) {
                    thumb.thumbnailBitmap?.takeUnless { it.isRecycled }?.asImageBitmap()
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = if (selected) BorderStroke(2.dp, colors.primary) else null,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .semantics { this.selected = selected }
                        .clickable(enabled = !state.isProcessing) { callbacks.onSelectIndex(thumb.index) },
                ) {
                    if (safeThumb != null) {
                        Image(
                            bitmap = safeThumb,
                            contentDescription = thumb.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        IconButton(
            onClick = { callbacks.onSelectIndex(state.currentIndex + 1) },
            enabled = state.currentIndex < state.totalCount - 1 && !state.isProcessing,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = stringResource(R.string.vf_vs_next_cd))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoStudioToolsSection(
    state: VideoStudioUiState,
    callbacks: VideoStudioCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.vf_vs_edit_tools), style = MaterialTheme.typography.titleSmallEmphasized)
        val audioToolLabel = if (state.addedAudioTrackCount > 0) {
            stringResource(R.string.vf_vs_tool_audio_count, state.addedAudioTrackCount)
        } else {
            stringResource(R.string.vf_vs_tool_audio)
        }
        val tools = listOf(
            Triple(VideoStudioTool.TRIM, stringResource(R.string.vf_vs_tool_trim), R.drawable.ic_trim),
            Triple(VideoStudioTool.SCALE, stringResource(R.string.vf_vs_tool_scale), R.drawable.ic_resize),
            Triple(VideoStudioTool.COLOR, stringResource(R.string.vf_vs_tool_color), R.drawable.ic_color_filter),
            Triple(VideoStudioTool.SPEED, stringResource(R.string.vf_vs_tool_speed), R.drawable.ic_speed),
            Triple(VideoStudioTool.ASPECT, stringResource(R.string.vf_vs_tool_aspect), R.drawable.ic_aspect_ratio),
            Triple(VideoStudioTool.AUDIO, audioToolLabel, R.drawable.ic_audio_volume),
            Triple(VideoStudioTool.EXTRACT_AUDIO, stringResource(R.string.vf_vs_tool_extract_audio), R.drawable.ic_file_download),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tools.forEach { (tool, label, iconRes) ->
                val enabled = !state.isProcessing && when (tool) {
                    VideoStudioTool.SCALE -> !state.isWhatsappLocked
                    VideoStudioTool.AUDIO -> !state.isGifMode
                    VideoStudioTool.EXTRACT_AUDIO -> state.sourceHasAudio
                    else -> true
                }
                FilledTonalButton(
                    onClick = { callbacks.onOpenTool(tool) },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(iconRes), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(label, maxLines = 1)
                }
            }
        }
        if (!state.sourceHasAudio) {
            Text(
                text = stringResource(R.string.vf_vs_no_audio_source_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VideoStudioAiSection(
    state: VideoStudioUiState,
    callbacks: VideoStudioCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.vf_vs_ai_section), style = MaterialTheme.typography.titleSmallEmphasized)
        OutlinedButton(
            onClick = callbacks.onAutoReframe,
            enabled = !state.isProcessing,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(
                painterResource(if (state.reframeActive) R.drawable.ic_check_circle else R.drawable.ic_aspect_ratio),
                null,
                Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(state.reframeButtonLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = callbacks.onStabilize,
            enabled = !state.isProcessing,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(
                painterResource(if (state.stabilizeActive) R.drawable.ic_check_circle else R.drawable.ic_focus_ring),
                null,
                Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(state.stabilizeButtonLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = callbacks.onPiiRedact,
            enabled = !state.isProcessing,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(
                painterResource(if (state.piiActive) R.drawable.ic_check_circle else R.drawable.ic_shield_video),
                null,
                Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(state.piiButtonLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoStudioSummarySection(
    state: VideoStudioUiState,
    callbacks: VideoStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.vf_common_active_edits), style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.weight(1f))
            if (state.hasEdits) {
                TextButton(
                    onClick = callbacks.onResetEditsRequested,
                    enabled = !state.isProcessing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_reset_edits), color = colors.error)
                }
            }
        }
        val summaryMotion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.editSummaryItems,
            transitionSpec = {
                fadeIn(summaryMotion.fastEffectsSpec()) togetherWith
                    fadeOut(summaryMotion.fastEffectsSpec())
            },
            label = "video_edit_summary",
            modifier = Modifier.animateContentSize(summaryMotion.defaultSpatialSpec()),
        ) { items ->
            if (items.isEmpty()) {
                Text(stringResource(R.string.vf_vs_no_edits), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEach { item ->
                        VfStatusBadge(label = item, tone = VfStatusTone.NEUTRAL)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoStudioOutputSection(
    state: VideoStudioUiState,
    callbacks: VideoStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    val crfState = remember {
        SliderState(value = state.crf.toFloat().coerceIn(14f, 40f), steps = 25, trackRange = 14f..40f)
    }
    LaunchedEffect(state.crf) {
        if (abs(crfState.value - state.crf) > 0.5f) {
            crfState.value = state.crf.toFloat().coerceIn(14f, 40f)
        }
    }

    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.vf_vs_output_section), style = MaterialTheme.typography.titleSmallEmphasized)

        Text(stringResource(R.string.vf_common_format), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VIDEO_FORMATS.forEach { fmt ->
                FilterChip(
                    selected = state.format.equals(fmt, ignoreCase = true),
                    onClick = { callbacks.onSelectFormat(fmt) },
                    enabled = !state.isProcessing && !state.isWhatsappLocked,
                    label = { Text(fmt, maxLines = 1) },
                )
            }
        }

        Text(stringResource(R.string.vf_vs_target_preset), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VIDEO_TARGET_PRESETS.forEach { preset ->
                FilterChip(
                    selected = state.targetPreset == preset,
                    onClick = { callbacks.onSelectTargetPreset(preset) },
                    enabled = !state.isProcessing,
                    label = { Text(shortPresetLabel(preset), maxLines = 1) },
                )
            }
        }

        if (state.isWhatsappLocked) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                ToggleButton(
                    checked = state.whatsappResolution == WhatsappStatusResolution.HD_720P,
                    onCheckedChange = { callbacks.onSelectWhatsappResolution(WhatsappStatusResolution.HD_720P) },
                    enabled = !state.isProcessing,
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_vs_wa_720p)) }
                ToggleButton(
                    checked = state.whatsappResolution == WhatsappStatusResolution.FHD_1080P,
                    onCheckedChange = { callbacks.onSelectWhatsappResolution(WhatsappStatusResolution.FHD_1080P) },
                    enabled = !state.isProcessing,
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_vs_wa_1080p)) }
            }
            WhatsappPassthroughGuideCard()
        }

        if (state.targetPreset == "Custom") {
            OutlinedTextField(
                value = state.customTargetMbText,
                onValueChange = callbacks.onCustomTargetMbChange,
                label = { Text(stringResource(R.string.vf_vs_target_mb)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                enabled = !state.isProcessing,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (!state.isGifMode) {
            Text(stringResource(R.string.vf_vs_codec), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VIDEO_CODECS.forEach { codec ->
                    FilterChip(
                        selected = state.codec == codec,
                        onClick = { callbacks.onSelectCodec(codec) },
                        enabled = !state.isProcessing && !state.isWhatsappLocked,
                        label = { Text(codec, maxLines = 1) },
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.vf_vs_quality_crf), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.vf_vs_crf_value, state.crf), style = MaterialTheme.typography.labelLarge, color = colors.primary)
        }
        val crfHaptics = rememberVfSliderHaptics()
        Slider(
            state = crfState,
            onValueChange = {
                crfState.value = it
                crfHaptics.onValueChanged(it, crfState.trackRange, buckets = 20)
                callbacks.onCrfChange(it.toInt())
            },
            onValueChangeFinished = { crfHaptics.reset() },
            enabled = !state.isProcessing && !state.isWhatsappLocked,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(stringResource(R.string.vf_vs_encoder_speed), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VIDEO_SPEED_PRESETS.forEach { (id, label) ->
                FilterChip(
                    selected = state.compressionPreset == id,
                    onClick = { callbacks.onSelectSpeedPreset(id) },
                    enabled = !state.isProcessing && !state.isWhatsappLocked,
                    label = { Text(label, maxLines = 1) },
                )
            }
        }

        Text(stringResource(R.string.vf_vs_pixel_format), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VIDEO_PIXEL_FORMATS.forEach { (id, label) ->
                FilterChip(
                    selected = state.pixelFormat == id,
                    onClick = { callbacks.onSelectPixelFormat(id) },
                    enabled = !state.isProcessing && !state.isWhatsappLocked,
                    label = { Text(label, maxLines = 1) },
                )
            }
        }

        Text(stringResource(R.string.vf_vs_output_res), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VIDEO_SCALE_PRESETS.forEach { preset ->
                FilterChip(
                    selected = state.scalePreset == preset,
                    onClick = { callbacks.onSelectResolution(preset) },
                    enabled = !state.isProcessing && !state.isWhatsappLocked,
                    label = { Text(shortScaleLabel(preset), maxLines = 1) },
                )
            }
        }

        if (!state.isGifMode) {
            Text(stringResource(R.string.vf_vs_tool_audio), style = MaterialTheme.typography.labelLarge)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                ToggleButton(
                    checked = state.audioMode != AudioMode.MUTE,
                    onCheckedChange = { callbacks.onSelectAudioQuick(false) },
                    enabled = !state.isProcessing,
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (state.addedAudioTrackCount > 0) R.string.vf_vs_keep_original_audio
                            else R.string.vf_vs_keep_audio
                        ),
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ToggleButton(
                    checked = state.audioMode == AudioMode.MUTE,
                    onCheckedChange = { callbacks.onSelectAudioQuick(true) },
                    enabled = !state.isProcessing,
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (state.addedAudioTrackCount > 0) R.string.vf_vs_mute_original_audio
                            else R.string.vf_vs_remove_audio
                        ),
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        OutlinedTextField(
            value = state.outputFilename,
            onValueChange = callbacks.onOutputFilenameChange,
            label = { Text(stringResource(R.string.vf_common_output_filename)) },
            singleLine = true,
            enabled = !state.isProcessing,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.vf_common_save_folder), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(state.destinationName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(
                onClick = callbacks.onPickDestination,
                enabled = !state.isProcessing,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vf_common_change))
            }
        }
    }
}

@Composable
private fun WhatsappPassthroughGuideCard() {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.vf_wa_guide_title),
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = colors.onSurface,
            )
            WhatsappGuideStep(
                number = "1",
                title = stringResource(R.string.vf_wa_guide_step1_title),
                body = stringResource(R.string.vf_wa_guide_step1_body),
            )
            WhatsappGuideStep(
                number = "2",
                title = stringResource(R.string.vf_wa_guide_step2_title),
                body = stringResource(R.string.vf_wa_guide_step2_body),
            )
            WhatsappGuideStep(
                number = "3",
                title = stringResource(R.string.vf_wa_guide_step3_title),
                body = stringResource(R.string.vf_wa_guide_step3_body),
            )
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
            Text(
                text = stringResource(R.string.vf_wa_guide_footnote),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WhatsappGuideStep(
    number: String,
    title: String,
    body: String,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(colors.primaryContainer),
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onPrimaryContainer,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurface,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VideoStudioBottomDock(
    state: VideoStudioUiState,
    callbacks: VideoStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VfExpressiveReveal(visible = state.isProcessing || state.isLoading) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = (if (state.isProcessing) state.processingStatus else state.loadingStatus).ifBlank { stringResource(R.string.vf_common_processing) },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            if (!state.actualStatsText.isNullOrBlank() && state.hasResult && !state.isProcessing) {
                Text(
                    text = state.actualStatsText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val dockMotion = MaterialTheme.motionScheme
            AnimatedContent(
                targetState = state.hasResult && !state.isProcessing,
                transitionSpec = {
                    (fadeIn(dockMotion.fastEffectsSpec()) + scaleIn(dockMotion.fastSpatialSpec(), 0.96f)) togetherWith
                        (fadeOut(dockMotion.fastEffectsSpec()) + scaleOut(dockMotion.fastSpatialSpec(), 0.96f))
                },
                label = "video_studio_dock",
                modifier = Modifier.animateContentSize(dockMotion.defaultSpatialSpec()),
            ) { showResultActions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showResultActions) {
                        val saveInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = callbacks.onSaveResult,
                            shapes = ButtonDefaults.shapes(),
                            interactionSource = saveInteraction,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).vfPressScale(saveInteraction),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(if (state.totalCount > 1) R.string.vf_common_save_ellipsis else R.string.vf_vs_save_video), maxLines = 1)
                        }
                        val shareInteraction = remember { MutableInteractionSource() }
                        OutlinedButton(
                            onClick = callbacks.onShareResult,
                            shapes = ButtonDefaults.shapes(),
                            interactionSource = shareInteraction,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).vfPressScale(shareInteraction),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(if (state.totalCount > 1) R.string.vf_common_share_ellipsis else R.string.vf_common_share), maxLines = 1)
                        }
                        IconButton(onClick = callbacks.onExecuteOrCancel, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.vf_common_compress_again))
                        }
                    } else {
                        val ctaInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = callbacks.onExecuteOrCancel,
                            shapes = ButtonDefaults.shapes(),
                            colors = if (state.isProcessing) {
                                ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            interactionSource = ctaInteraction,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).vfPressScale(ctaInteraction),
                        ) {
                            Icon(
                                painterResource(if (state.isProcessing) R.drawable.ic_close else R.drawable.ic_compress),
                                null,
                                Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(state.executeLabel, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
