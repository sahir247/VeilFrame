@file:OptIn(ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.media.metadata.ImageDpiMetadata

/**
 * Shared M3 Expressive preset + custom DPI selector used by Image Studio,
 * Image to PDF, PDF to Image, and Document Scanner export.
 */
@Composable
fun VfDpiSelectorSection(
    label: String,
    selectedDpi: Int?,
    presets: List<Int> = ImageDpiMetadata.DPI_PRESETS,
    minDpi: Int = ImageDpiMetadata.MIN_PDF_DPI,
    maxDpi: Int = ImageDpiMetadata.MAX_PDF_DPI,
    includeDefaultOption: Boolean = false,
    enabled: Boolean = true,
    helperText: String? = null,
    onDpiSelected: (Int?) -> Unit,
) {
    var customMode by remember(selectedDpi == null, presets) {
        mutableStateOf(selectedDpi != null && selectedDpi !in presets)
    }
    var customText by remember {
        mutableStateOf(selectedDpi?.takeIf { it !in presets }?.toString().orEmpty())
    }
    androidx.compose.runtime.LaunchedEffect(selectedDpi, customMode) {
        if (!customMode) {
            customText = selectedDpi?.takeIf { it !in presets }?.toString().orEmpty()
        }
    }
    val parsedCustom = ImageDpiMetadata.parseCustomDpi(customText, minDpi, maxDpi)
    val customError = customMode && customText.isNotEmpty() && parsedCustom == null

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (includeDefaultOption) {
                FilterChip(
                    selected = !customMode && selectedDpi == null,
                    enabled = enabled,
                    onClick = {
                        customMode = false
                        onDpiSelected(null)
                    },
                    label = { Text(stringResource(R.string.vf_dpi_default)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
            presets.forEach { preset ->
                FilterChip(
                    selected = !customMode && selectedDpi == preset,
                    enabled = enabled,
                    onClick = {
                        customMode = false
                        onDpiSelected(preset)
                    },
                    label = { Text(stringResource(R.string.vf_dpi_chip_value, preset)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
            FilterChip(
                selected = customMode,
                enabled = enabled,
                onClick = {
                    customMode = true
                    if (customText.isBlank() && selectedDpi != null) {
                        customText = selectedDpi.toString()
                    }
                    ImageDpiMetadata.parseCustomDpi(customText, minDpi, maxDpi)?.let(onDpiSelected)
                },
                label = { Text(stringResource(R.string.vf_dpi_custom)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        VfExpressiveReveal(visible = customMode) {
            OutlinedTextField(
                value = customText,
                onValueChange = { raw ->
                    val filtered = raw.filter { it.isDigit() }.take(4)
                    customText = filtered
                    ImageDpiMetadata.parseCustomDpi(filtered, minDpi, maxDpi)?.let(onDpiSelected)
                },
                enabled = enabled,
                label = { Text(stringResource(R.string.vf_dpi_custom_label, minDpi, maxDpi)) },
                placeholder = { Text("300") },
                isError = customError,
                supportingText = {
                    if (customError) {
                        Text(stringResource(R.string.vf_dpi_custom_error, minDpi, maxDpi))
                    } else if (helperText != null) {
                        Text(helperText)
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (!customMode && helperText != null) {
            Text(
                text = helperText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
