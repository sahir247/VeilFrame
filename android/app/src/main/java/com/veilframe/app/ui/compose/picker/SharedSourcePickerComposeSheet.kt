package com.veilframe.app.ui.compose.picker

import androidx.annotation.DrawableRes
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.vfPressScale
import com.veilframe.app.ui.picker.SharedSourcePickerSheet.SourceType

/**
 * M3 Expressive (`1.5.0-beta02`) source picker sheet body hosted inside [SharedSourcePickerSheet].
 * Keeps distinct [SourceType.CAMERA], [SourceType.PHOTOS], and [SourceType.FILES] actions,
 * adaptive stacked layout on narrow screens or high font scales, and `>= 48.dp` targets.
 */
@Composable
internal fun SharedSourcePickerContent(
    title: String,
    cameraLabel: String,
    photosLabel: String,
    filesLabel: String,
    isCameraEnabled: Boolean,
    cameraDisabledReason: String?,
    onSelect: (SourceType) -> Unit,
    onCancel: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(2.dp),
                modifier = Modifier.size(width = 32.dp, height = 4.dp),
            ) {}

            Spacer(Modifier.height(16.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(16.dp))

            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackVertically = maxWidth < 312.dp || fontScale >= 1.35f
                if (stackVertically) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SourceOptionRow(
                            label = cameraLabel,
                            iconRes = R.drawable.ic_camera,
                            enabled = isCameraEnabled,
                            disabledReason = cameraDisabledReason,
                            onClick = { onSelect(SourceType.CAMERA) },
                        )
                        SourceOptionRow(
                            label = photosLabel,
                            iconRes = R.drawable.ic_tab_image,
                            enabled = true,
                            disabledReason = null,
                            onClick = { onSelect(SourceType.PHOTOS) },
                        )
                        SourceOptionRow(
                            label = filesLabel,
                            iconRes = R.drawable.ic_file_pick,
                            enabled = true,
                            disabledReason = null,
                            onClick = { onSelect(SourceType.FILES) },
                        )
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SourceOptionTile(
                            label = cameraLabel,
                            iconRes = R.drawable.ic_camera,
                            enabled = isCameraEnabled,
                            disabledReason = cameraDisabledReason,
                            onClick = { onSelect(SourceType.CAMERA) },
                            modifier = Modifier.weight(1f),
                        )
                        SourceOptionTile(
                            label = photosLabel,
                            iconRes = R.drawable.ic_tab_image,
                            enabled = true,
                            disabledReason = null,
                            onClick = { onSelect(SourceType.PHOTOS) },
                            modifier = Modifier.weight(1f),
                        )
                        SourceOptionTile(
                            label = filesLabel,
                            iconRes = R.drawable.ic_file_pick,
                            enabled = true,
                            disabledReason = null,
                            onClick = { onSelect(SourceType.FILES) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            if (!isCameraEnabled && !cameraDisabledReason.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = cameraDisabledReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(12.dp))

            TextButton(
                onClick = onCancel,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vf_common_cancel))
            }
        }
    }
}

@Composable
private fun SourceOptionTile(
    label: String,
    @DrawableRes iconRes: Int,
    enabled: Boolean,
    disabledReason: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val unavailableCd = if (!enabled && !disabledReason.isNullOrBlank()) {
        stringResource(R.string.vf_picker_unavailable_cd, label, disabledReason)
    } else null
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .heightIn(min = 96.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .vfPressScale(interactionSource, pressedScale = 0.96f)
            .semantics {
                role = Role.Button
                if (!enabled) {
                    disabled()
                    if (unavailableCd != null) {
                        contentDescription = unavailableCd
                    }
                }
            },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 14.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLargeEmphasized,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SourceOptionRow(
    label: String,
    @DrawableRes iconRes: Int,
    enabled: Boolean,
    disabledReason: String?,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val unavailableCd = if (!enabled && !disabledReason.isNullOrBlank()) {
        stringResource(R.string.vf_picker_unavailable_cd, label, disabledReason)
    } else null
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .vfPressScale(interactionSource, pressedScale = 0.98f)
            .semantics {
                role = Role.Button
                if (!enabled) {
                    disabled()
                    if (unavailableCd != null) {
                        contentDescription = unavailableCd
                    }
                }
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmallEmphasized,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
