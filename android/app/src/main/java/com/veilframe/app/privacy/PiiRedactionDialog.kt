@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.privacy

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.veilframe.app.ui.compose.components.findVfActivity
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow

/**
 * Granular redactable item representation allowing individual target selection
 * (e.g., hiding one specific email or phone number or face while leaving others visible).
 */
data class PiiRedactableItem(
    val id: String,
    val piiClass: PiiClass,
    val label: String,
    val subtext: String = "",
    val defaultChecked: Boolean = (piiClass != PiiClass.PERSON),
)

/**
 * Shared M3 Expressive Compose selection dialog for both Image Studio and Video Studio
 * PII auto-redaction. Supports tri-state category checkboxes, granular item toggles,
 * and redaction mode choice.
 */
object PiiRedactionDialog {

    fun showItemSelectionDialog(
        context: Context,
        title: String,
        subtitle: String?,
        items: List<PiiRedactableItem>,
        availableStyles: List<PiiRedactionStyle>,
        initialStyle: PiiRedactionStyle,
        hasActiveRedactions: Boolean,
        existingRedactionCount: Int = 0,
        onApply: (Set<String>, PiiRedactionStyle) -> Unit,
        onApplyWithReplace: ((Set<String>, PiiRedactionStyle, Boolean) -> Unit)? = null,
        onClear: (() -> Unit)? = null,
    ) {
        val activity = context.findVfActivity() ?: return
        showVfExpressiveDialogWindow(
            activity = activity,
            horizontalPadding = 16.dp,
        ) { dialog ->
            PiiRedactionDialogContent(
                title = title,
                subtitle = subtitle,
                items = items,
                availableStyles = availableStyles,
                initialStyle = initialStyle,
                hasActiveRedactions = hasActiveRedactions && onClear != null,
                existingRedactionCount = existingRedactionCount,
                supportsMergeChoice = onApplyWithReplace != null && existingRedactionCount > 0,
                onApply = { selectedIds, chosenStyle, replaceExisting ->
                    if (selectedIds.isEmpty()) {
                        Toast.makeText(activity, "Select at least one PII target to redact", Toast.LENGTH_SHORT).show()
                    } else {
                        dialog.dismiss()
                        if (onApplyWithReplace != null) {
                            onApplyWithReplace(selectedIds, chosenStyle, replaceExisting)
                        } else {
                            onApply(selectedIds, chosenStyle)
                        }
                    }
                },
                onClear = {
                    dialog.dismiss()
                    onClear?.invoke()
                },
                onCancel = { dialog.dismiss() },
            )
        }
    }

    /** Legacy category-level adapter for backward compatibility. */
    fun showSelectionDialog(
        context: Context,
        title: String,
        subtitle: String?,
        countsByClass: Map<PiiClass, Int>,
        detailExamples: Map<PiiClass, String> = emptyMap(),
        availableStyles: List<PiiRedactionStyle>,
        initialStyle: PiiRedactionStyle,
        hasActiveRedactions: Boolean,
        onApply: (Set<PiiClass>, PiiRedactionStyle) -> Unit,
        onClear: (() -> Unit)? = null,
    ) {
        val syntheticItems = mutableListOf<PiiRedactableItem>()
        for ((piiClass, count) in countsByClass) {
            val detail = detailExamples[piiClass].orEmpty()
            for (i in 0 until count) {
                syntheticItems += PiiRedactableItem(
                    id = "${piiClass.name}_$i",
                    piiClass = piiClass,
                    label = if (count == 1) piiClass.label else "${piiClass.label} #${i + 1}",
                    subtext = detail,
                )
            }
        }
        showItemSelectionDialog(
            context = context,
            title = title,
            subtitle = subtitle,
            items = syntheticItems,
            availableStyles = availableStyles,
            initialStyle = initialStyle,
            hasActiveRedactions = hasActiveRedactions,
            onApply = { selectedIds, chosenStyle ->
                val chosenClasses = syntheticItems.filter { it.id in selectedIds }.map { it.piiClass }.toSet()
                onApply(chosenClasses, chosenStyle)
            },
            onClear = onClear,
        )
    }
}

@Composable
private fun PiiRedactionDialogContent(
    title: String,
    subtitle: String?,
    items: List<PiiRedactableItem>,
    availableStyles: List<PiiRedactionStyle>,
    initialStyle: PiiRedactionStyle,
    hasActiveRedactions: Boolean,
    existingRedactionCount: Int,
    supportsMergeChoice: Boolean,
    onApply: (Set<String>, PiiRedactionStyle, Boolean) -> Unit,
    onClear: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val checkedMap = remember(items) {
        mutableStateMapOf<String, Boolean>().apply {
            items.forEach { put(it.id, it.defaultChecked) }
        }
    }
    var chosenStyle by remember(availableStyles, initialStyle) {
        mutableStateOf(availableStyles.firstOrNull { it == initialStyle } ?: availableStyles.first())
    }
    // S07: Preserve prior redactions by default; replace requires explicit opt-in.
    var replaceExisting by remember(existingRedactionCount) { mutableStateOf(false) }
    val grouped = remember(items) {
        items.groupBy { it.piiClass }.entries.sortedBy { it.key.ordinal }
    }
    val selectedCount = checkedMap.values.count { it }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 640.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = colors.onSurface,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Detected targets (${items.size})",
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = colors.onSurface,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = { items.forEach { checkedMap[it.id] = true } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("All") }
                TextButton(
                    onClick = { items.forEach { checkedMap[it.id] = false } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("None") }
            }
        }
        grouped.forEach { (piiClass, classItems) ->
            val classCheckedCount = classItems.count { checkedMap[it.id] == true }
            val triState = when (classCheckedCount) {
                0 -> ToggleableState.Off
                classItems.size -> ToggleableState.On
                else -> ToggleableState.Indeterminate
            }
            Surface(
                color = colors.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable {
                                val next = triState != ToggleableState.On
                                classItems.forEach { checkedMap[it.id] = next }
                            }
                            .padding(horizontal = 12.dp),
                    ) {
                        TriStateCheckbox(state = triState, onClick = null)
                        Text(
                            text = "${piiClass.label} (${classItems.size})",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = colors.onSurface,
                        )
                    }
                    classItems.forEach { item ->
                        val isChecked = checkedMap[item.id] == true
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { checkedMap[item.id] = !isChecked }
                                .padding(start = 32.dp, end = 12.dp, top = 2.dp, bottom = 2.dp),
                        ) {
                            Checkbox(checked = isChecked, onCheckedChange = null)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurface,
                                )
                                if (item.subtext.isNotBlank()) {
                                    Text(
                                        text = item.subtext,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Text(
            text = "Redaction mode",
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = colors.onSurface,
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            availableStyles.forEachIndexed { index, style ->
                val isSelected = style == chosenStyle
                SegmentedListItem(
                    checked = isSelected,
                    onCheckedChange = { chosenStyle = style },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = availableStyles.size),
                    colors = ListItemDefaults.segmentedColors(
                        containerColor = colors.surfaceContainerLow,
                        selectedContainerColor = colors.secondaryContainer,
                        contentColor = colors.onSurface,
                        selectedContentColor = colors.onSecondaryContainer,
                    ),
                    leadingContent = {
                        RadioButton(selected = isSelected, onClick = null)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = style.label,
                        style = if (isSelected) {
                            MaterialTheme.typography.titleSmallEmphasized
                        } else {
                            MaterialTheme.typography.bodyMedium
                        },
                    )
                }
            }
        }
        if (supportsMergeChoice) {
            Surface(
                color = if (replaceExisting) colors.errorContainer else colors.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { replaceExisting = !replaceExisting },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Checkbox(checked = replaceExisting, onCheckedChange = null)
                    Text(
                        text = if (replaceExisting) {
                            "Replace existing masks (removes $existingRedactionCount prior mask(s))"
                        } else {
                            "Keep $existingRedactionCount existing mask(s) and merge new selections (default)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (replaceExisting) colors.onErrorContainer else colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasActiveRedactions) {
                TextButton(
                    onClick = onClear,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Clear Active")
                }
            }
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = { onApply(checkedMap.filterValues { it }.keys.toSet(), chosenStyle, replaceExisting) },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (selectedCount > 0) "Redact ($selectedCount)" else "Redact Selected")
            }
        }
    }
}
