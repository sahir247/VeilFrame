@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.pdf

import android.app.Dialog
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.operations.FieldValue
import com.veilframe.app.pdf.operations.FormField
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow

/** Owns AcroForm editing Compose dialog lifetime, never source or export jobs. */
internal class PdfAcroFormEditor(private val activity: AppCompatActivity) {
    private var dialog: Dialog? = null

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    fun show(
        fields: List<FormField>,
        isCurrent: () -> Boolean,
        onApply: (Map<String, FieldValue>, Boolean, () -> Unit) -> Unit,
    ) {
        dismiss()
        val shown = showVfExpressiveDialogWindow(
            activity = activity,
            horizontalPadding = 16.dp,
        ) { dlg ->
            AcroFormEditorContent(
                fields = fields,
                onCancel = { dlg.dismiss() },
                onApply = { values, flatten ->
                    val missing = fields.firstOrNull { field ->
                        if (!field.isRequired || field.isReadOnly) return@firstOrNull false
                        when (field) {
                            is FormField.TextField -> (values[field.name] as? FieldValue.Text)?.value.isNullOrBlank()
                            is FormField.CheckBoxField -> (values[field.name] as? FieldValue.CheckBox)?.checked != true
                            is FormField.RadioButtonField -> field.options.isEmpty() || (values[field.name] as? FieldValue.Radio)?.selected.isNullOrEmpty()
                            is FormField.ComboBoxField -> if (field.isEditable) {
                                (values[field.name] as? FieldValue.Combo)?.selected.isNullOrBlank()
                            } else {
                                field.options.isEmpty() || (values[field.name] as? FieldValue.Combo)?.selected.isNullOrEmpty()
                            }
                            is FormField.ListBoxField -> (values[field.name] as? FieldValue.ListValue)?.selected.isNullOrEmpty()
                            is FormField.UnknownField -> false
                        }
                    }
                    if (missing != null) {
                        Toast.makeText(activity, "Complete required field: ${missing.name}", Toast.LENGTH_SHORT).show()
                        return@AcroFormEditorContent
                    }
                    if (!isCurrent()) {
                        dlg.dismiss()
                        return@AcroFormEditorContent
                    }
                    onApply(values, flatten) {
                        if (this.dialog === dlg) dismiss()
                    }
                },
            )
        } ?: return
        this.dialog = shown
        shown.setOnDismissListener { if (this.dialog === shown) this.dialog = null }
    }
}

@Composable
private fun AcroFormEditorContent(
    fields: List<FormField>,
    onCancel: () -> Unit,
    onApply: (Map<String, FieldValue>, Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val values = remember(fields) {
        mutableStateMapOf<String, FieldValue>().apply {
            fields.forEach { field ->
                if (field.isReadOnly) return@forEach
                when (field) {
                    is FormField.TextField -> put(field.name, FieldValue.Text(field.value))
                    is FormField.CheckBoxField -> put(field.name, FieldValue.CheckBox(field.isChecked))
                    is FormField.RadioButtonField -> put(field.name, FieldValue.Radio(field.selectedOption.orEmpty()))
                    is FormField.ComboBoxField -> put(field.name, FieldValue.Combo(field.selectedValue.orEmpty()))
                    is FormField.ListBoxField -> put(field.name, FieldValue.ListValue(field.selectedValues))
                    is FormField.UnknownField -> Unit
                }
            }
        }
    }
    var flatten by remember { mutableStateOf(false) }
    val editableCount = remember(fields) {
        fields.count { it !is FormField.UnknownField && !it.isReadOnly }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 660.dp)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Fill PDF Form",
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = colors.onSurface,
        )
        Text(
            text = "$editableCount editable field(s) • * required",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            fields.forEach { field ->
                val label = field.name + if (field.isRequired) " *" else ""
                when (field) {
                    is FormField.UnknownField -> {
                        Text(
                            text = "${field.name} — unsupported field (${field.fieldType})",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    is FormField.TextField -> {
                        val current = (values[field.name] as? FieldValue.Text)?.value ?: field.value
                        OutlinedTextField(
                            value = current,
                            onValueChange = { next ->
                                val capped = field.maxLength?.let { next.take(it) } ?: next
                                values[field.name] = FieldValue.Text(capped)
                            },
                            label = { Text(label) },
                            enabled = !field.isReadOnly,
                            singleLine = !field.isMultiline,
                            minLines = if (field.isMultiline) 2 else 1,
                            maxLines = if (field.isMultiline) 5 else 1,
                            supportingText = if (field.isReadOnly) {
                                { Text("Read-only") }
                            } else {
                                field.maxLength?.let { max -> { Text("${current.length} / $max") } }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    is FormField.CheckBoxField -> {
                        val checked = (values[field.name] as? FieldValue.CheckBox)?.checked ?: field.isChecked
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = !field.isReadOnly) {
                                        values[field.name] = FieldValue.CheckBox(!checked)
                                    },
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null, enabled = !field.isReadOnly)
                                Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                            }
                            if (field.isReadOnly) {
                                Text("Read-only", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                    is FormField.RadioButtonField -> {
                        val current = (values[field.name] as? FieldValue.Radio)?.selected ?: field.selectedOption.orEmpty()
                        AcroDropdownField(
                            label = label,
                            options = field.options,
                            selected = current,
                            enabled = !field.isReadOnly && field.options.isNotEmpty(),
                            readOnly = field.isReadOnly,
                            onSelect = { values[field.name] = FieldValue.Radio(it) },
                        )
                    }
                    is FormField.ComboBoxField -> {
                        if (field.isEditable) {
                            val current = (values[field.name] as? FieldValue.Combo)?.selected ?: field.selectedValue.orEmpty()
                            OutlinedTextField(
                                value = current,
                                onValueChange = { values[field.name] = FieldValue.Combo(it) },
                                label = { Text(label) },
                                enabled = !field.isReadOnly,
                                singleLine = true,
                                supportingText = if (field.isReadOnly) ({ Text("Read-only") }) else null,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            val current = (values[field.name] as? FieldValue.Combo)?.selected ?: field.selectedValue.orEmpty()
                            AcroDropdownField(
                                label = label,
                                options = field.options,
                                selected = current,
                                enabled = !field.isReadOnly && field.options.isNotEmpty(),
                                readOnly = field.isReadOnly,
                                onSelect = { values[field.name] = FieldValue.Combo(it) },
                            )
                        }
                    }
                    is FormField.ListBoxField -> {
                        if (field.isMultiSelect) {
                            val currentSet = ((values[field.name] as? FieldValue.ListValue)?.selected ?: field.selectedValues).toSet()
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                                field.options.forEach { option ->
                                    val isChecked = option in currentSet
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable(enabled = !field.isReadOnly) {
                                                val updated = if (isChecked) currentSet - option else currentSet + option
                                                values[field.name] = FieldValue.ListValue(updated.toList())
                                            },
                                    ) {
                                        Checkbox(checked = isChecked, onCheckedChange = null, enabled = !field.isReadOnly)
                                        Text(option, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                                    }
                                }
                                if (field.isReadOnly) {
                                    Text("Read-only", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                }
                            }
                        } else {
                            val current = (values[field.name] as? FieldValue.ListValue)?.selected?.firstOrNull()
                                ?: field.selectedValues.firstOrNull().orEmpty()
                            AcroDropdownField(
                                label = label,
                                options = field.options,
                                selected = current,
                                enabled = !field.isReadOnly && field.options.isNotEmpty(),
                                readOnly = field.isReadOnly,
                                onSelect = { values[field.name] = FieldValue.ListValue(listOf(it)) },
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = colors.outlineVariant)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { flatten = !flatten },
        ) {
            Checkbox(checked = flatten, onCheckedChange = null)
            Text(
                text = "Flatten form after filling (fields become non-editable)",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurface,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = { onApply(values.toMap(), flatten) },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Apply & Export")
            }
        }
    }
}

@Composable
private fun AcroDropdownField(
    label: String,
    options: List<String>,
    selected: String,
    enabled: Boolean,
    readOnly: Boolean,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = selected.ifEmpty { if (options.isEmpty()) "No options" else "Select an option" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        painter = painterResource(R.drawable.ic_expand_more),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = {
                            onSelect(option)
                            expanded = false
                        },
                    )
                }
            }
        }
        if (readOnly) {
            Text("Read-only", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}
