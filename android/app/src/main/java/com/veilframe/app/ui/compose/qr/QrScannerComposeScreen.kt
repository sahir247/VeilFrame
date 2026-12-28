@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.qr

import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.qr.ui.QrScanOverlayView
import com.veilframe.app.ui.compose.components.VfEmptyState

enum class QrScannerScreenState {
    INITIALIZING,
    PERMISSION_REQUIRED,
    PERMISSION_DENIED,
    READY,
    ERROR,
    RESULT_PRESENTED,
}

data class QrScannerUiState(
    val mode: QrScannerScreenState = QrScannerScreenState.INITIALIZING,
    val guidanceText: String = "Point camera at a QR code",
    val zoomRatio: Float = 1.0f,
    val hasFlash: Boolean = false,
    val isTorchOn: Boolean = false,
    val errorText: String = "Camera failed to initialize. Try retrying or picking from gallery.",
    val resultType: String = "",
    val resultSummary: String = "",
    val resultActionLabel: String = "Open",
    val hasMaskedWifiPassword: Boolean = false,
    val isPasswordMasked: Boolean = true,
)

/**
 * Pure Compose M3 Expressive QR Scanner chrome wrapping CameraX [PreviewView] and
 * [QrScanOverlayView] inside [AndroidView]. Replaces `layout_qr_scan_content.xml`.
 */
@Composable
fun QrScannerComposeScreen(
    state: QrScannerUiState,
    onAttachPreviewView: (PreviewView) -> Unit,
    onDetachPreviewView: () -> Unit,
    scaleGestureDetectorProvider: () -> ScaleGestureDetector?,
    onTapToFocus: (Float, Float) -> Unit = { _, _ -> },
    onToggleTorch: () -> Unit,
    onSelectZoom: (Float) -> Unit,
    onPickFromGallery: () -> Unit,
    onAllowCamera: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetryCamera: () -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onScanAnother: () -> Unit,
    onExecuteResultAction: () -> Unit,
) {
    val isReady = state.mode == QrScannerScreenState.READY
    val isResult = state.mode == QrScannerScreenState.RESULT_PRESENTED && state.resultSummary.isNotBlank()
    val isPerm = state.mode == QrScannerScreenState.PERMISSION_REQUIRED || state.mode == QrScannerScreenState.PERMISSION_DENIED
    val isError = state.mode == QrScannerScreenState.ERROR

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Hardware CameraX preview + scan reticle overlay
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).also { previewView ->
                    previewView.setOnTouchListener { v, event ->
                        val detector = scaleGestureDetectorProvider()
                        detector?.onTouchEvent(event)
                        if (event.action == MotionEvent.ACTION_UP && detector?.isInProgress != true) {
                            onTapToFocus(event.x, event.y)
                            v.performClick()
                        }
                        true
                    }
                    onAttachPreviewView(previewView)
                }
            },
            onRelease = { onDetachPreviewView() },
            modifier = Modifier.fillMaxSize(),
        )

        if (isReady) {
            AndroidView(
                factory = { ctx -> QrScanOverlayView(ctx) },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Torch button
        AnimatedVisibility(
            visible = isReady && state.hasFlash,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 16.dp, end = 16.dp),
        ) {
            FilledTonalIconButton(
                onClick = onToggleTorch,
                shapes = IconButtonDefaults.shapes(),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (state.isTorchOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.88f),
                    contentColor = if (state.isTorchOn) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painter = painterResource(if (state.isTorchOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off),
                    contentDescription = stringResource(if (state.isTorchOn) R.string.vf_qr_scan_torch_off else R.string.vf_qr_scan_torch_on),
                )
            }
        }

        // Bottom HUD controls
        if (isReady || isResult) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isReady) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.88f),
                        shape = CircleShape,
                    ) {
                        Text(
                            text = state.guidanceText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.88f),
                        shape = CircleShape,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(1.0f to "1×", 2.0f to "2×", 3.0f to "3×").forEach { (ratio, label) ->
                                val active = when (ratio) {
                                    1.0f -> kotlin.math.abs(state.zoomRatio - 1.0f) < 0.35f
                                    2.0f -> kotlin.math.abs(state.zoomRatio - 2.0f) < 0.45f
                                    else -> state.zoomRatio >= 2.65f
                                }
                                TextButton(
                                    onClick = { onSelectZoom(ratio) },
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier
                                        .size(48.dp)
                                        .semantics {
                                            role = Role.RadioButton
                                            selected = active
                                        },
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    ElevatedButton(
                        onClick = onPickFromGallery,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_tab_image), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.vf_qr_scan_import_gallery))
                    }
                }

                if (isResult) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = state.resultType.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            Text(
                                text = state.resultSummary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (state.hasMaskedWifiPassword) {
                                    TextButton(
                                        onClick = onTogglePasswordVisibility,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(painterResource(R.drawable.ic_visibility), null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(if (state.isPasswordMasked) R.string.vf_qr_show else R.string.vf_qr_hide))
                                    }
                                    Spacer(Modifier.weight(1f))
                                }
                                TextButton(
                                    onClick = onScanAnother,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_qr_scan_another))
                                }
                                Spacer(Modifier.width(8.dp))
                                FilledTonalButton(
                                    onClick = onExecuteResultAction,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(state.resultActionLabel)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Permission overlay
        if (isPerm) {
            val isPermanent = state.mode == QrScannerScreenState.PERMISSION_DENIED
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    VfEmptyState(
                        title = stringResource(if (isPermanent) R.string.vf_qr_scan_perm_required_title else R.string.vf_qr_scan_perm_needed_title),
                        body = stringResource(if (isPermanent) R.string.vf_qr_scan_perm_required_body else R.string.vf_qr_scan_perm_needed_body),
                        iconRes = R.drawable.ic_tool_qr,
                        actionLabel = stringResource(if (isPermanent) R.string.vf_qr_scan_open_settings else R.string.vf_qr_scan_allow_camera),
                        onAction = if (isPermanent) onOpenSettings else onAllowCamera,
                    )
                    TextButton(
                        onClick = onPickFromGallery,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_tab_image), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vf_qr_scan_import_gallery))
                    }
                }
            }
        }

        // Error overlay
        if (isError) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    VfEmptyState(
                        title = stringResource(R.string.vf_qr_scan_error_title),
                        body = state.errorText,
                        iconRes = R.drawable.ic_info_outline,
                        actionLabel = stringResource(R.string.vf_qr_scan_retry),
                        onAction = onRetryCamera,
                    )
                    TextButton(
                        onClick = onPickFromGallery,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_tab_image), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vf_qr_scan_import_gallery))
                    }
                }
            }
        }
    }
}
