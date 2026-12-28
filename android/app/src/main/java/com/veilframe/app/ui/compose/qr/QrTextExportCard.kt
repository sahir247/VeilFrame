package com.veilframe.app.ui.compose.qr

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.qr.exporter.QrText
import com.veilframe.app.qr.exporter.QrTextFormat
import com.veilframe.app.qr.model.QrMatrix

@Composable
internal fun QrTextExportCard(matrix: QrMatrix?) {
    val context = LocalContext.current
    var format by remember { mutableStateOf(QrTextFormat.UNICODE) }
    val grid = remember(matrix, format) { matrix?.let { QrText.from(it, format) } }
    val html = remember(grid) { grid?.html() }
    var copied by remember(grid) { mutableStateOf<Boolean?>(null) }
    val unicode = stringResource(R.string.vf_qr_text_unicode)
    val ascii = stringResource(R.string.vf_qr_text_ascii)
    val title = stringResource(R.string.vf_qr_text_title)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QrSectionHeader(title)
            QrConnectedToggleRow(
                options = QrTextFormat.entries,
                selected = format,
                labelOf = { if (it == QrTextFormat.UNICODE) unicode else ascii },
                onSelect = { format = it },
            )
            if (grid != null) {
                Text(
                    text = stringResource(
                        if (copied == true) R.string.vf_qr_text_copied else R.string.vf_qr_text_width,
                        grid.columns, grid.rows,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Text(
                text = stringResource(
                    when {
                        grid != null && html == null -> R.string.vf_qr_text_plain_only
                        format == QrTextFormat.ASCII_PAIRS -> R.string.vf_qr_text_pairs_help
                        else -> R.string.vf_qr_text_help
                    },
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(
                enabled = grid != null,
                modifier = Modifier.fillMaxWidth().testTag("qr_copy_text"),
                onClick = {
                    if (grid != null) {
                        copied = try {
                            val clip = if (html == null) ClipData.newPlainText(title, grid.clipboardText)
                                else ClipData.newHtmlText(title, grid.clipboardText, html)
                            // Encoded credentials are still credentials. Avoid system previews.
                            clip.description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                            checkNotNull(context.getSystemService(ClipboardManager::class.java))
                                .setPrimaryClip(clip)
                            true
                        } catch (_: RuntimeException) {
                            false
                        }
                    }
                },
            ) {
                Text(stringResource(R.string.vf_qr_text_copy))
            }
            if (copied == false) {
                Text(stringResource(R.string.vf_qr_text_failed), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
