package com.veilframe.app.tools

import android.app.Dialog
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow

/** Metadata-only Compose file exclusion chooser; no provider reads are performed by the dialog. */
internal object BundleFileSelectionDialog {
    private const val MAX_EXCLUSIONS = 2000

    fun show(
        activity: AppCompatActivity,
        files: List<String>,
        onGenerate: (Set<String>) -> Unit,
    ): Dialog? {
        val selected = mutableStateMapOf<String, Boolean>()
        return showVfExpressiveDialogWindow(
            activity = activity,
            horizontalPadding = 16.dp,
        ) { dialog ->
            BundleFileSelectionContent(
                files = files,
                selected = selected,
                onToggle = { path ->
                    val currentlySelected = selected[path] == true
                    if (currentlySelected) {
                        selected.remove(path)
                    } else if (selected.size >= MAX_EXCLUSIONS) {
                        Toast.makeText(
                            activity,
                            "Maximum 2,000 file exclusions. Select a narrower folder.",
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        selected[path] = true
                    }
                },
                onCancel = { dialog.dismiss() },
                onGenerate = {
                    val excluded = selected.filterValues { it }.keys.toSet()
                    dialog.dismiss()
                    onGenerate(excluded)
                },
            )
        }
    }
}

@Composable
private fun BundleFileSelectionContent(
    files: List<String>,
    selected: Map<String, Boolean>,
    onToggle: (String) -> Unit,
    onCancel: () -> Unit,
    onGenerate: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val filtered = remember(files, query) {
        if (query.isBlank()) files else files.filter { it.contains(query, ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 620.dp)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Exclude files from AI bundle",
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = colors.onSurface,
        )
        Text(
            text = "Check files to exclude before reading contents. This reviews file names, not bytes. Included contents are checked again before generation completes; automatic filters still apply.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Filter relative paths") },
            singleLine = true,
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close),
                            contentDescription = "Clear filter",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "Excluded: ${selected.size} / ${files.size} · ${filtered.size} matching",
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = colors.onSurfaceVariant,
        )
        HorizontalDivider(color = colors.outlineVariant)
        if (filtered.isEmpty()) {
            Text(
                text = "No paths match \"$query\".",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 24.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp),
            ) {
                itemsIndexed(filtered, key = { _, path -> path }) { index, path ->
                    val checked = selected[path] == true
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { onToggle(path) }
                            .padding(vertical = 4.dp),
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                        )
                        Text(
                            text = path,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = colors.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (index < filtered.lastIndex) {
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.45f))
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = onGenerate,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Generate")
            }
        }
    }
}
