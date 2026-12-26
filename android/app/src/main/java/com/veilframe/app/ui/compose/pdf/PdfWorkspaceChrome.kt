@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.vfClearFocusOnTapOutside

/**
 * Shared M3 Expressive (`1.5.0-beta02`) scaffold for every PDF workspace screen.
 * Keeps top bar, back/reset actions, adaptive width clamp, and IME/nav-bar padding unified.
 */
@Composable
internal fun PdfWorkspaceScaffold(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    showReset: Boolean = false,
    onReset: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (isWide: Boolean) -> Unit,
) {
    var confirmReset by remember(title, showReset) { mutableStateOf(false) }
    if (confirmReset && showReset && onReset != null) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.vf_pdf_reset_dialog_title)) },
            text = { Text(stringResource(R.string.vf_pdf_reset_dialog_body)) },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.vf_pdf_cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    onReset()
                }) { Text(stringResource(R.string.vf_pdf_reset)) }
            },
        )
    }
    Scaffold(
        // WorkspaceHost already pads the ComposeView for system bars and the IME.
        modifier = Modifier
            .consumeWindowInsets(WindowInsets.safeDrawing)
            .vfClearFocusOnTapOutside(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = {
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_pdf_back))
                    }
                },
                actions = {
                    actions()
                    if (showReset && onReset != null) {
                        IconButton(onClick = { confirmReset = true }) {
                            Icon(painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.vf_pdf_cd_reset))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val isWide = maxWidth >= 840.dp
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = if (isWide) 1080.dp else 720.dp),
            ) {
                content(isWide)
            }
        }
    }
}

/** Calm centered empty-state intake surface for PDF workspaces with no document picked yet. */
@Composable
internal fun PdfEmptyPickerState(
    @DrawableRes iconRes: Int,
    title: String,
    body: String,
    primaryLabel: String,
    onPickPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onPickSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.size(72.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.padding(20.dp),
            )
        }
        Spacer(Modifier.heightIn(min = 18.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.heightIn(min = 6.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.heightIn(min = 24.dp))
        Button(
            onClick = onPickPrimary,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.heightIn(min = 52.dp),
        ) {
            Icon(painterResource(R.drawable.ic_folder_open), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(primaryLabel)
        }
        if (secondaryLabel != null && onPickSecondary != null) {
            Spacer(Modifier.heightIn(min = 8.dp))
            TextButton(
                onClick = onPickSecondary,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(secondaryLabel)
            }
        }
    }
}

/** Selected PDF summary row preserving extension with `MiddleEllipsis` and a 48dp Change action. */
@Composable
internal fun PdfDocumentSummaryRow(
    fileName: String,
    meta: String,
    onChange: (() -> Unit)? = null,
    changeLabel: String = stringResource(R.string.vf_pdf_change),
    enabled: Boolean = true,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_pdf_file),
                    contentDescription = null,
                    modifier = Modifier.padding(9.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodyMediumEmphasized.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            if (onChange != null) {
                TextButton(
                    onClick = onChange,
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(changeLabel)
                }
            }
        }
    }
}

/** Shared preview frame with Expressive [LoadingIndicator] and optional caption / badge overlay. */
@Composable
internal fun PdfPreviewFrame(
    bitmap: Bitmap?,
    isLoading: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    minHeightDp: Int = 220,
    maxHeightDp: Int = 380,
    overlay: @Composable (() -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minHeightDp.dp, max = maxHeightDp.dp)
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest),
        ) {
            if (bitmap != null && !bitmap.isRecycled) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                )
            } else if (!isLoading) {
                Icon(
                    painter = painterResource(R.drawable.ic_pdf_file),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(44.dp),
                )
            }
            if (isLoading) {
                LoadingIndicator(modifier = Modifier.size(36.dp))
            }
            overlay?.invoke()
        }
        if (!caption.isNullOrBlank()) {
            Text(
                text = caption,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}
