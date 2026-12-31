@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.upscale

import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.upscale.model.UpscaleModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpscaleModelManagerContent(
    storageSummary: String,
    countSummary: String,
    rows: List<UpscaleModelManagerRowUi>,
    onImportCustom: () -> Unit,
    onDownload: (UpscaleModel) -> Unit,
    onDelete: (UpscaleModel) -> Unit,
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
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = storageSummary,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = colors.onSurface,
                        )
                        Text(
                            text = countSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        FilledTonalButton(
                            onClick = onImportCustom,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_file_pick), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.vf_up_import_custom), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.vf_up_downloadable),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )

                rows.forEachIndexed { idx, row ->
                    val shape = when {
                        rows.size == 1 -> RoundedCornerShape(18.dp)
                        idx == 0 -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                        idx == rows.lastIndex -> RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
                        else -> RoundedCornerShape(6.dp)
                    }
                    Surface(
                        color = colors.surfaceContainerLow,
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
                                        text = "${row.model.name} (${row.model.nativeScale}×)",
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = "${row.sizeFormatted} · ${row.model.description}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                VfStatusBadge(
                                    label = stringResource(
                                        when {
                                            row.isInstalled -> R.string.vf_bg_installed
                                            row.isDownloading -> R.string.vf_up_downloading
                                            else -> R.string.vf_bg_not_installed
                                        },
                                    ),
                                    tone = when {
                                        row.isInstalled -> VfStatusTone.SUCCESS
                                        row.isDownloading -> VfStatusTone.INFO
                                        else -> VfStatusTone.NEUTRAL
                                    },
                                )
                            }

                            VfExpressiveReveal(visible = row.isDownloading) {
                                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            ) {
                                if (row.isInstalled) {
                                    TextButton(
                                        onClick = { onDelete(row.model) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(18.dp), tint = colors.error)
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.vf_bg_delete), color = colors.error)
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = { onDownload(row.model) },
                                        enabled = !row.isDownloading,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(painterResource(R.drawable.ic_file_download), null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.vf_up_download_paren, row.sizeFormatted))
                                    }
                                }
                            }
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.vf_up_builtin_header),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 6.dp),
                )
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.vf_up_builtin_names),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = colors.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.vf_up_builtin_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun UpscaleModelSelectorContent(
    ncnnOptions: List<UpscaleSelectorOptionUi>,
    algorithmicOptions: List<UpscaleSelectorOptionUi>,
    selectedModelId: String?,
    onSelectOption: (String?) -> Unit,
    onApply: () -> Unit,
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
                    text = stringResource(R.string.vf_up_selector_title),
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
                        contentDescription = stringResource(R.string.vf_common_close),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
            ) {
                SelectorRadioRow(
                    title = stringResource(R.string.vf_up_auto_title),
                    subtitle = stringResource(R.string.vf_up_auto_sub),
                    selected = selectedModelId == null,
                    onClick = { onSelectOption(null) },
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                    color = colors.outlineVariant.copy(alpha = 0.5f),
                )

                ncnnOptions.forEach { opt ->
                    SelectorRadioRow(
                        title = opt.title,
                        subtitle = opt.subtitle,
                        selected = selectedModelId == opt.model.id,
                        onClick = { onSelectOption(opt.model.id) },
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                    color = colors.outlineVariant.copy(alpha = 0.5f),
                )

                algorithmicOptions.forEach { opt ->
                    SelectorRadioRow(
                        title = opt.title,
                        subtitle = opt.subtitle,
                        selected = selectedModelId == opt.model.id,
                        onClick = { onSelectOption(opt.model.id) },
                    )
                }
            }

            Button(
                onClick = onApply,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .heightIn(min = 50.dp),
            ) {
                Text(stringResource(R.string.vf_up_select_model))
            }
        }
    }
}

@Composable
private fun SelectorRadioRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}
