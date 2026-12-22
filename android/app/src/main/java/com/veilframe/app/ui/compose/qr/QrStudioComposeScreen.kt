@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.veilframe.app.ui.compose.qr

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.veilframe.app.R
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.ui.QrStudioViewModel
import kotlinx.coroutines.delay

private enum class QrStudioTab(val label: String) {
    CONTENT("Content"),
    STYLE("Style"),
    COLORS("Colors"),
    GEOMETRY("Geometry"),
    EXPORT("Export"),
}

/**
 * Shared top app bar + animated pill Design/Scanner switcher rendered above either
 * the Compose Design workspace or the existing CameraX Scanner view.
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
                    text = "QR Studio",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = "Back",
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
                            contentDescription = "Reset options",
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
            listOf(false to "Design", true to "Scanner").forEachIndexed { idx, (scanner, label) ->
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
                        .heightIn(min = 42.dp)
                        .semantics { role = Role.RadioButton },
                ) {
                    Icon(
                        painter = painterResource(if (scanner) R.drawable.ic_camera else R.drawable.ic_tool_qr),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }

    if (showResetDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("Reset QR draft?", style = MaterialTheme.typography.titleLargeEmphasized) },
            text = {
                Text(
                    text = "Reset appearance restores default style and colors while keeping your content and media. Clear draft removes everything.",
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
                        Text("Clear draft")
                    }
                    androidx.compose.material3.Button(
                        onClick = {
                            showResetDialog = false
                            (onResetAppearance ?: onReset).invoke()
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("Reset appearance")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text("Cancel") }
            },
        )
    }
}

/**
 * Full Jetpack Compose + Material 3 Expressive QR Design workspace (`1.5.0-beta02`).
 * Sticky compact live hero preview (tap to expand), scanability pill + Auto-Repair,
 * and 5 animated tabs retaining 100% of VeilFrame's QR generation & export controls.
 */
@Composable
fun QrStudioDesignScreen(
    vm: QrStudioViewModel,
    actions: QrStudioActions,
    sessionEpoch: Int = 0,
) {
    val state by vm.state.collectAsState()
    var activeTab by remember(sessionEpoch) { mutableStateOf(QrStudioTab.CONTENT) }
    var expandPreview by remember(sessionEpoch) { mutableStateOf(false) }

    // Loop animated frames cleanly in Compose without separate View animation jobs.
    var animIdx by remember(state.previewAnimatedFrames) { mutableIntStateOf(0) }
    LaunchedEffect(state.previewAnimatedFrames) {
        val frames = state.previewAnimatedFrames
        if (frames.size <= 1) return@LaunchedEffect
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

    // Gentle M3 Expressive spatial bounce whenever a fresh QR bitmap completes rendering.
    val previewScale by animateFloatAsState(
        targetValue = if (state.isRenderingPreview) 0.96f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "qr_preview_scale",
    )

    val report = state.scanabilityReport
    val isScanValid = report?.isScanReady == true
    val hasContent = state.content.isNotBlank()
    val hasTransparency = state.imageAllowTransparent || android.graphics.Color.alpha(state.background) < 255 ||
        (state.style == QrStyle.IMAGE && android.graphics.Color.alpha(state.imageDataLightColor) < 255)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Compact Sticky Hero Stage + Scanability Strip
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(132.dp)
                        .scale(previewScale)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                        .clickable(enabled = displayImageBitmap != null) { expandPreview = true },
                ) {
                    if (hasTransparency && displayImageBitmap != null) {
                        QrCheckerboard(modifier = Modifier.fillMaxSize(), cellSize = 8.dp)
                    }
                    if (displayImageBitmap != null) {
                        Image(
                            bitmap = displayImageBitmap,
                            contentDescription = "QR preview. Tap to expand",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(6.dp),
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(10.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_tool_qr),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = "Preview",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (state.previewAnimatedFrames.size > 1) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            shape = CircleShape,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp),
                        ) {
                            Text(
                                text = "${state.previewAnimatedFrames.size}f",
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
                            LoadingIndicator(modifier = Modifier.size(36.dp))
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val statusTone = when {
                        state.isExporting -> com.veilframe.app.ui.compose.components.VfStatusTone.INFO
                        state.errorMessage != null -> com.veilframe.app.ui.compose.components.VfStatusTone.ERROR
                        !hasContent -> com.veilframe.app.ui.compose.components.VfStatusTone.NEUTRAL
                        report == null || state.isRenderingPreview -> com.veilframe.app.ui.compose.components.VfStatusTone.NEUTRAL
                        isScanValid -> com.veilframe.app.ui.compose.components.VfStatusTone.SUCCESS
                        else -> com.veilframe.app.ui.compose.components.VfStatusTone.WARNING
                    }
                    val (statusLabel, statusIcon) = when {
                        state.isExporting -> "Exporting…" to R.drawable.ic_action_save
                        state.errorMessage != null -> "Render error" to R.drawable.ic_info_outline
                        !hasContent -> "Enter content" to R.drawable.ic_tool_qr
                        report == null || state.isRenderingPreview -> "Checking…" to R.drawable.ic_visibility
                        isScanValid -> "Preview scanned" to R.drawable.ic_check_circle
                        else -> "Needs fix" to R.drawable.ic_info_outline
                    }
                    com.veilframe.app.ui.compose.components.VfStatusBadge(
                        label = statusLabel,
                        tone = statusTone,
                        iconRes = statusIcon,
                        announceChanges = true,
                    )

                    Text(
                        text = when {
                            state.errorMessage != null -> state.errorMessage.orEmpty()
                            report != null && isScanValid -> "Preview ≤512px OK · export verifies at ${state.outputSize}px"
                            report != null && !isScanValid -> report.warnings.firstOrNull() ?: "Adjust contrast or tap Auto-Repair"
                            hasContent -> "${state.outputSize}px · ${state.ecChoice.name}"
                            else -> "Tap any tab to customize"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (report != null && !isScanValid && report.repairSuggestions.isNotEmpty()) {
                            FilledTonalButton(
                                onClick = actions.onAutoRepair,
                                shapes = ButtonDefaults.shapes(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.heightIn(min = 32.dp),
                            ) {
                                Text("Auto-Repair", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        } else if (displayImageBitmap != null) {
                            TextButton(
                                onClick = { expandPreview = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.heightIn(min = 32.dp),
                            ) {
                                Text("Inspect", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (report != null) {
                            TextButton(
                                onClick = actions.onToggleScanDetails,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.heightIn(min = 32.dp),
                            ) {
                                Text(if (state.isScanDetailsExpanded) "Hide" else "Info", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = state.isScanDetailsExpanded && report != null) {
            report?.let { r ->
                val engine = r.decodeResult.decoderId.ifBlank { "WeChatQR" }
                val qz = state.design?.quietZoneModules ?: 4
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = if (r.isScanReady) {
                            "Engine: $engine · ${r.decodeResult.latencyMs}ms · Quiet zone: $qz mod"
                        } else {
                            "Diagnostic: ${r.decodeResult.error ?: "Unverified"}${if (r.warnings.isNotEmpty()) " · ${r.warnings.joinToString("; ")}" else ""}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Clean 5-Tab Bar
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
                    onClick = { activeTab = tab },
                    text = {
                        Text(
                            text = tab.label,
                            style = if (activeTab == tab) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    },
                )
            }
        }

        // Scrollable Tab Body with Smooth Slide + Fade Motion
        val bodyScroll = rememberScrollState()
        LaunchedEffect(activeTab, sessionEpoch) { bodyScroll.scrollTo(0) }

        val tabSpatialSpec = MaterialTheme.motionScheme.fastSpatialSpec<androidx.compose.ui.unit.IntOffset>()
        val tabEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

        AnimatedContent(
            targetState = activeTab,
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                (slideInHorizontally(tabSpatialSpec) { w -> if (forward) w / 6 else -w / 6 } +
                    fadeIn(tabEffectsSpec)) togetherWith
                    (slideOutHorizontally(tabSpatialSpec) { w -> if (forward) -w / 6 else w / 6 } +
                        fadeOut(tabEffectsSpec))
            },
            modifier = Modifier.weight(1f),
            label = "qr_studio_tab_body",
        ) { tab ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(bodyScroll)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                when (tab) {
                    QrStudioTab.CONTENT -> QrContentTab(state, vm)
                    QrStudioTab.STYLE -> QrStyleTab(state, vm, actions, sessionEpoch = sessionEpoch, onJumpToGeometry = { activeTab = QrStudioTab.GEOMETRY })
                    QrStudioTab.COLORS -> QrColorsMediaTab(state, vm, actions)
                    QrStudioTab.GEOMETRY -> QrGeometryTab(state, vm, actions)
                    QrStudioTab.EXPORT -> QrExportTab(state, actions)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Fullscreen Tap-to-Expand QR Inspection Dialog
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
                            .height(320.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (hasTransparency) QrCheckerboard(Modifier.fillMaxSize(), cellSize = 10.dp)
                        Image(
                            bitmap = displayImageBitmap,
                            contentDescription = "Expanded QR code preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(16.dp),
                        )
                    }
                    Text(
                        text = "Tap anywhere to close",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
