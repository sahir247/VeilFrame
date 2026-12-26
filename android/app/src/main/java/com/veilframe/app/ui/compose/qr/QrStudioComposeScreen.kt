@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.qr

import android.graphics.Bitmap
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.annotation.StringRes
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.veilframe.app.R
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.ui.QrStudioViewModel
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import kotlinx.coroutines.delay

private enum class QrStudioTab(@StringRes val labelRes: Int) {
    CONTENT(R.string.vf_qr_tab_content),
    STYLE(R.string.vf_qr_tab_style),
    COLORS(R.string.vf_qr_tab_colors),
    GEOMETRY(R.string.vf_qr_tab_geometry),
    EXPORT(R.string.vf_qr_tab_export),
}

/**
 * Shared top app bar + animated pill Design/Scanner switcher.
 */
@Composable
fun QrStudioHeader(
    isScannerMode: Boolean,
    onBack: () -> Unit,
    onReset: () -> Unit = {},
    onResetAppearance: (() -> Unit)? = null,
    onClearDraft: (() -> Unit)? = null,
    isExporting: Boolean = false,
    onSelectScanner: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var showResetDialog by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopAppBar(
            windowInsets = WindowInsets(0, 0, 0, 0),
            title = {
                Text(
                    text = stringResource(R.string.vf_qr_studio_title),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = stringResource(R.string.vf_qr_back),
                    )
                }
            },
            actions = {
                AnimatedVisibility(
                    visible = !isScannerMode,
                    enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                ) {
                    IconButton(
                        onClick = {
                            if (onResetAppearance != null || onClearDraft != null) showResetDialog = true
                            else onReset()
                        },
                        enabled = !isExporting,
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_reset),
                            contentDescription = stringResource(R.string.vf_qr_reset_options),
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            listOf(false to R.string.vf_qr_mode_design, true to R.string.vf_qr_mode_scanner).forEachIndexed { idx, (scanner, labelRes) ->
                val checked = isScannerMode == scanner
                ToggleButton(
                    checked = checked,
                    onCheckedChange = {
                        if (it && !checked) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectScanner(scanner)
                        }
                    },
                    shapes = if (idx == 0) {
                        ButtonGroupDefaults.connectedLeadingButtonShapes()
                    } else {
                        ButtonGroupDefaults.connectedTrailingButtonShapes()
                    },
                    colors = ToggleButtonDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        checkedContainerColor = MaterialTheme.colorScheme.primary,
                        checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { role = Role.RadioButton },
                ) {
                    Icon(
                        painter = painterResource(if (scanner) R.drawable.ic_camera else R.drawable.ic_tool_qr),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(labelRes), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text(stringResource(R.string.vf_qr_reset_title), style = MaterialTheme.typography.titleLargeEmphasized) },
            text = {
                Text(
                    text = stringResource(R.string.vf_qr_reset_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            showResetDialog = false
                            (onClearDraft ?: onReset).invoke()
                        },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(stringResource(R.string.vf_qr_clear_draft))
                    }
                    Button(
                        onClick = {
                            showResetDialog = false
                            (onResetAppearance ?: onReset).invoke()
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(R.string.vf_qr_reset_appearance))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text(stringResource(R.string.vf_qr_cancel)) }
            },
        )
    }
}

/**
 * Adaptive Material 3 Expressive QR Design workspace (`1.5.0-beta02`).
 * - Per-tab independent scroll positions keyed on [sessionEpoch] (W3.1).
 * - Visible quick `Export` action alongside preview status (W3.1).
 * - Two-pane layout at `>= 840dp`, ultra-compact header during IME/short landscape, safe `320dp` stack.
 * - Lifecycle-, visibility-, and reduced-motion-aware animation preview loop (W3.3).
 */
@Composable
fun QrStudioDesignScreen(
    vm: QrStudioViewModel,
    actions: QrStudioActions,
    sessionEpoch: Int = 0,
    isVisible: Boolean = true,
) {
    val state by vm.state.collectAsState()
    var activeTab by remember(sessionEpoch) { mutableStateOf(QrStudioTab.CONTENT) }
    var expandPreview by remember(sessionEpoch) { mutableStateOf(false) }

    // Per-tab ScrollState preserves scroll position across tab switches while resetting on fresh reopen.
    val tabScrolls = remember(sessionEpoch) {
        QrStudioTab.entries.associateWith { ScrollState(0) }
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isReducedMotion = remember(context, isResumed) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    // A new render must not start playback again after the user pressed Pause.
    var userPlayingOverride by remember(sessionEpoch, isReducedMotion) { mutableStateOf(!isReducedMotion) }
    val host = LocalView.current
    val focused = LocalWindowInfo.current.isWindowFocused
    var workspaceShown by remember(host) { mutableStateOf(false) }
    if (state.previewAnimatedFrames.size > 1 && isVisible && isResumed) {
        // Settings lives in the same window. The Activity stays resumed behind it.
        DisposableEffect(host) {
            val overlay = host.rootView.findViewById<View>(R.id.containerSettings)
            val observer = host.viewTreeObserver
            val listener = ViewTreeObserver.OnGlobalLayoutListener {
                workspaceShown = host.isShown && overlay?.isShown != true
            }
            listener.onGlobalLayout()
            observer.addOnGlobalLayoutListener(listener)
            onDispose {
                if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
                workspaceShown = false
            }
        }
    }
    val playPreview = isVisible && isResumed && userPlayingOverride && workspaceShown &&
        (focused || expandPreview)

    var animIdx by remember(state.previewAnimatedFrames) { mutableIntStateOf(0) }
    LaunchedEffect(state.previewAnimatedFrames, playPreview) {
        val frames = state.previewAnimatedFrames
        if (frames.size <= 1 || !playPreview) return@LaunchedEffect
        while (true) {
            val frame = frames[animIdx % frames.size]
            delay(frame.durationMs.toLong().coerceIn(25L, 2000L))
            animIdx = (animIdx + 1) % frames.size
        }
    }

    val displayBitmap: Bitmap? = remember(state.previewAnimatedFrames, animIdx, state.bitmap) {
        val frames = state.previewAnimatedFrames
        if (frames.isNotEmpty()) {
            frames[animIdx % frames.size].bitmap.takeUnless { it.isRecycled }
        } else {
            state.bitmap?.takeUnless { it.isRecycled }
        }
    }
    val displayImageBitmap = remember(displayBitmap) {
        displayBitmap?.let { runCatching { it.asImageBitmap() }.getOrNull() }
    }

    val previewScale by animateFloatAsState(
        targetValue = if (state.isRenderingPreview) 0.96f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "qr_preview_scale",
    )

    val report = state.scanabilityReport
    val hasTransparency = state.imageAllowTransparent || android.graphics.Color.alpha(state.background) < 255 ||
        (state.style == QrStyle.IMAGE && android.graphics.Color.alpha(state.imageDataLightColor) < 255)

    val tabSpatialSpec = MaterialTheme.motionScheme.fastSpatialSpec<androidx.compose.ui.unit.IntOffset>()
    val tabEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val dualPane = maxWidth >= 840.dp
        val imeOpen = WindowInsets.isImeVisible
        val compactHeight = maxHeight < 480.dp || imeOpen
        val narrowWidth = maxWidth < 340.dp

        if (dualPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .width(340.dp)
                        .fillMaxHeight()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    QrPreviewHeroCard(
                        state = state,
                        displayImageBitmap = displayImageBitmap,
                        previewScale = previewScale,
                        hasTransparency = hasTransparency,
                        compact = false,
                        narrow = false,
                        isReducedMotion = isReducedMotion,
                        isPlaying = userPlayingOverride,
                        onTogglePlay = { userPlayingOverride = !userPlayingOverride },
                        onExpand = { expandPreview = true },
                        onAutoRepair = actions.onAutoRepair,
                        onToggleScanDetails = actions.onToggleScanDetails,
                        onQuickExport = { activeTab = QrStudioTab.EXPORT },
                        previewSizeDp = 260,
                        verticalLayout = true,
                    )
                }
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    QrTabBarAndBody(
                        activeTab = activeTab,
                        onSelectTab = { activeTab = it },
                        tabScrolls = tabScrolls,
                        state = state,
                        vm = vm,
                        actions = actions,
                        sessionEpoch = sessionEpoch,
                        spatialSpec = tabSpatialSpec,
                        effectsSpec = tabEffectsSpec,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    QrPreviewHeroCard(
                        state = state,
                        displayImageBitmap = displayImageBitmap,
                        previewScale = previewScale,
                        hasTransparency = hasTransparency,
                        compact = compactHeight,
                        narrow = narrowWidth,
                        isReducedMotion = isReducedMotion,
                        isPlaying = userPlayingOverride,
                        onTogglePlay = { userPlayingOverride = !userPlayingOverride },
                        onExpand = { expandPreview = true },
                        onAutoRepair = actions.onAutoRepair,
                        onToggleScanDetails = actions.onToggleScanDetails,
                        onQuickExport = { activeTab = QrStudioTab.EXPORT },
                        previewSizeDp = when {
                            compactHeight -> 64
                            narrowWidth -> 92
                            else -> 118
                        },
                        verticalLayout = false,
                    )
                }

                VfExpressiveReveal(visible = state.isScanDetailsExpanded && report != null && !compactHeight) {
                    report?.let { r ->
                        val engine = r.decodeResult.decoderId.ifBlank { "WeChatQR" }
                        val qz = r.quietZone.quietZoneModules
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = if (r.decodeResult.success && r.decodeResult.text == state.content && !r.validationSkipped) {
                                    val decoded = pluralStringResource(R.plurals.vf_qr_diag_ok, qz, engine, r.decodeResult.latencyMs, qz)
                                    if (r.isScanReady || r.warnings.isEmpty()) decoded else "$decoded · ${r.warnings.joinToString(" · ")}"
                                } else {
                                    val base = stringResource(R.string.vf_qr_diag_fail, r.decodeResult.error ?: stringResource(R.string.vf_qr_unverified))
                                    if (r.warnings.isNotEmpty()) "$base · ${r.warnings.joinToString(" · ")}" else base
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(if (compactHeight) 4.dp else 8.dp))

                QrTabBarAndBody(
                    activeTab = activeTab,
                    onSelectTab = { activeTab = it },
                    tabScrolls = tabScrolls,
                    state = state,
                    vm = vm,
                    actions = actions,
                    sessionEpoch = sessionEpoch,
                    spatialSpec = tabSpatialSpec,
                    effectsSpec = tabEffectsSpec,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (expandPreview && displayImageBitmap != null) {
        Dialog(
            onDismissRequest = { expandPreview = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
                    .clickable { expandPreview = false },
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (hasTransparency) QrCheckerboard(Modifier.fillMaxSize(), cellSize = 10.dp)
                        Image(
                            bitmap = displayImageBitmap,
                            contentDescription = stringResource(R.string.vf_qr_preview_expanded_cd),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(16.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.vf_qr_tap_to_close),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun QrPreviewHeroCard(
    state: QrStudioViewModel.UiState,
    displayImageBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    previewScale: Float,
    hasTransparency: Boolean,
    compact: Boolean,
    narrow: Boolean,
    isReducedMotion: Boolean,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onExpand: () -> Unit,
    onAutoRepair: () -> Unit,
    onToggleScanDetails: () -> Unit,
    onQuickExport: () -> Unit,
    previewSizeDp: Int,
    verticalLayout: Boolean,
) {
    val report = state.scanabilityReport
    val isScanValid = report?.isScanReady == true
    val hasContent = state.content.isNotBlank()

    val statusTone = when {
        state.isExporting -> VfStatusTone.INFO
        state.errorMessage != null -> VfStatusTone.ERROR
        !hasContent -> VfStatusTone.NEUTRAL
        report == null || state.isRenderingPreview -> VfStatusTone.NEUTRAL
        isScanValid -> VfStatusTone.SUCCESS
        else -> VfStatusTone.WARNING
    }
    val (statusLabel, statusIcon) = when {
        state.isExporting -> stringResource(R.string.vf_qr_status_exporting) to R.drawable.ic_action_save
        state.errorMessage != null -> stringResource(R.string.vf_qr_status_error) to R.drawable.ic_info_outline
        !hasContent -> stringResource(R.string.vf_qr_status_enter_content) to R.drawable.ic_tool_qr
        report == null || state.isRenderingPreview -> stringResource(R.string.vf_qr_status_checking) to R.drawable.ic_visibility
        isScanValid -> stringResource(R.string.vf_qr_status_scanned) to R.drawable.ic_check_circle
        else -> stringResource(R.string.vf_qr_status_needs_fix) to R.drawable.ic_info_outline
    }

    val previewBox: @Composable () -> Unit = {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(previewSizeDp.dp)
                .scale(previewScale)
                .clip(RoundedCornerShape(if (compact) 12.dp else 18.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(if (compact) 12.dp else 18.dp))
                .clickable(enabled = displayImageBitmap != null, onClick = onExpand),
        ) {
            if (hasTransparency && displayImageBitmap != null) {
                QrCheckerboard(modifier = Modifier.fillMaxSize(), cellSize = 8.dp)
            }
            if (displayImageBitmap != null) {
                Image(
                    bitmap = displayImageBitmap,
                    contentDescription = stringResource(R.string.vf_qr_preview_cd),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(if (compact) 4.dp else 6.dp),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_tool_qr),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(if (compact) 24.dp else 32.dp),
                )
            }
            if (state.previewAnimatedFrames.size > 1 && !compact) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = CircleShape,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clickable { onTogglePlay() },
                ) {
                    Text(
                        text = if (isPlaying) "${state.previewAnimatedFrames.size}f" else stringResource(if (isReducedMotion) R.string.vf_qr_play else R.string.vf_qr_paused),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (state.isRenderingPreview || state.isExporting) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f)),
                ) {
                    LoadingIndicator(modifier = Modifier.size(if (compact) 24.dp else 36.dp))
                }
            }
        }
    }

    val infoAndActions: @Composable (Modifier) -> Unit = { mod ->
        Column(
            modifier = mod,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        ) {
            VfStatusBadge(
                label = statusLabel,
                tone = statusTone,
                iconRes = statusIcon,
                announceChanges = true,
            )

            if (!compact) {
                Text(
                    text = when {
                        state.errorMessage != null -> state.errorMessage.orEmpty()
                        report != null && isScanValid -> stringResource(R.string.vf_qr_preview_ok, state.outputSize)
                        report != null && !isScanValid -> report.warnings.firstOrNull() ?: stringResource(R.string.vf_qr_preview_fix_hint)
                        hasContent -> "${state.outputSize}px · ${state.ecChoice.name}"
                        else -> stringResource(R.string.vf_qr_preview_empty_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (narrow) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (hasContent) {
                    FilledTonalButton(
                        onClick = onQuickExport,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.vf_qr_export), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
                if (report != null && !isScanValid && report.repairSuggestions.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = onAutoRepair,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Text(stringResource(R.string.vf_qr_auto_repair), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
                if (!compact && report != null) {
                    TextButton(
                        onClick = onToggleScanDetails,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Text(stringResource(if (state.isScanDetailsExpanded) R.string.vf_qr_hide else R.string.vf_qr_info), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(if (compact) 18.dp else 24.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (verticalLayout) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                previewBox()
                infoAndActions(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.padding(if (compact) 8.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                previewBox()
                infoAndActions(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun QrTabBarAndBody(
    activeTab: QrStudioTab,
    onSelectTab: (QrStudioTab) -> Unit,
    tabScrolls: Map<QrStudioTab, ScrollState>,
    state: QrStudioViewModel.UiState,
    vm: QrStudioViewModel,
    actions: QrStudioActions,
    sessionEpoch: Int,
    spatialSpec: androidx.compose.animation.core.FiniteAnimationSpec<androidx.compose.ui.unit.IntOffset>,
    effectsSpec: androidx.compose.animation.core.FiniteAnimationSpec<Float>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        PrimaryScrollableTabRow(
            selectedTabIndex = activeTab.ordinal,
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.primary,
            edgePadding = 16.dp,
            divider = {},
        ) {
            QrStudioTab.entries.forEach { tab ->
                Tab(
                    selected = activeTab == tab,
                    onClick = { onSelectTab(tab) },
                    text = {
                        Text(
                            text = stringResource(tab.labelRes),
                            style = if (activeTab == tab) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    },
                )
            }
        }

        AnimatedContent(
            targetState = activeTab,
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                (slideInHorizontally(spatialSpec) { w -> if (forward) w / 6 else -w / 6 } +
                    fadeIn(effectsSpec)) togetherWith
                    (slideOutHorizontally(spatialSpec) { w -> if (forward) -w / 6 else w / 6 } +
                        fadeOut(effectsSpec))
            },
            modifier = Modifier.weight(1f),
            label = "qr_studio_tab_body",
        ) { tab ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(tabScrolls.getValue(tab))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                when (tab) {
                    QrStudioTab.CONTENT -> QrContentTab(state, vm)
                    QrStudioTab.STYLE -> QrStyleTab(state, vm, actions, sessionEpoch = sessionEpoch, onJumpToGeometry = { onSelectTab(QrStudioTab.GEOMETRY) })
                    QrStudioTab.COLORS -> QrColorsMediaTab(state, vm, actions)
                    QrStudioTab.GEOMETRY -> QrGeometryTab(state, vm, actions)
                    QrStudioTab.EXPORT -> QrExportTab(state, actions)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
