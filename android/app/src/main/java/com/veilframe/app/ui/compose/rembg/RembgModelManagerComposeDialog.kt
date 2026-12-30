@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.rembg

import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RembgModelManagerContent(
    storageSummary: String,
    readySummary: String,
    rows: List<RembgModelRowUi>,
    onSelect: (String) -> Unit,
    onDownload: (String) -> Unit,
    onRedownload: (String) -> Unit,
    onDelete: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.vf_bg_model_mgr_cd),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.vf_bg_close_mgr_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = storageSummary,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = colors.onSurface,
                        )
                        Text(
                            text = readySummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.vf_bg_mgr_models),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )

                rows.forEachIndexed { index, row ->
                    val shape = when {
                        rows.size == 1 -> RoundedCornerShape(18.dp)
                        index == 0 -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                        index == rows.lastIndex -> RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
                        else -> RoundedCornerShape(6.dp)
                    }
                    Surface(
                        color = if (row.isActive) colors.secondaryContainer.copy(alpha = 0.45f) else colors.surfaceContainerLow,
                        shape = shape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = row.displayName,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${row.sizeMbFormatted} · ${row.description}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                VfStatusBadge(
                                    label = when {
                                        row.isDownloading -> if (row.isVerifying) stringResource(R.string.vf_bg_verifying) else "${row.progressPercent}%"
                                        row.isActive && row.isReady -> stringResource(R.string.vf_bg_active)
                                        row.isBundled -> stringResource(R.string.vf_bg_bundled)
                                        row.isReady -> stringResource(R.string.vf_bg_installed)
                                        else -> stringResource(R.string.vf_bg_not_installed)
                                    },
                                    tone = when {
                                        row.isDownloading -> VfStatusTone.INFO
                                        row.isReady || row.isBundled -> VfStatusTone.SUCCESS
                                        else -> VfStatusTone.NEUTRAL
                                    },
                                )
                            }

                            VfExpressiveReveal(visible = row.isDownloading) {
                                if (row.isVerifying || row.progressPercent <= 0) {
                                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                                } else {
                                    LinearWavyProgressIndicator(
                                        progress = { (row.progressPercent / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (row.isDownloading) {
                                    TextButton(
                                        onClick = { onCancelDownload(row.modelId) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_common_cancel), color = colors.error)
                                    }
                                } else if (row.isBundled) {
                                    if (!row.isActive) {
                                        FilledTonalButton(
                                            onClick = { onSelect(row.modelId) },
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(stringResource(R.string.vf_bg_select))
                                        }
                                    }
                                } else if (row.isReady) {
                                    TextButton(
                                        onClick = { onDelete(row.modelId) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_bg_delete), color = colors.error)
                                    }
                                    TextButton(
                                        onClick = { onRedownload(row.modelId) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_bg_redownload))
                                    }
                                    if (!row.isActive) {
                                        FilledTonalButton(
                                            onClick = { onSelect(row.modelId) },
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(stringResource(R.string.vf_bg_select))
                                        }
                                    }
                                } else {
                                    Button(
                                        onClick = { onDownload(row.modelId) },
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_system_update),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.vf_bg_download_size, row.sizeMbFormatted))
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
