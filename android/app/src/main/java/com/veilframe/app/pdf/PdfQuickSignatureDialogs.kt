@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.pdf

import android.app.Dialog
import android.graphics.Bitmap
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.pdf.operations.PdfSigner
import com.veilframe.app.pdf.operations.SavedSignature
import com.veilframe.app.pdf.ui.SignaturePadView
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SignatureLibraryWindow(val page: Int, val pages: Int, val start: Int, val endExclusive: Int) {
    companion object {
        const val PAGE_SIZE = 16
        fun at(count: Int, requestedPage: Int): SignatureLibraryWindow {
            require(count in 0..2048) { "Signature library exceeds supported size" }
            val pages = maxOf(1, (count + PAGE_SIZE - 1) / PAGE_SIZE)
            val page = requestedPage.coerceIn(0, pages - 1)
            val start = page * PAGE_SIZE
            return SignatureLibraryWindow(page, pages, start, minOf(count, start + PAGE_SIZE))
        }
    }
}

/** All quick-sign Compose dialogs and IO jobs belong to one main-thread lifecycle. */
internal class PdfQuickSignatureDialogs(
    private val activity: AppCompatActivity,
    private val scope: CoroutineScope,
    private val signer: PdfSigner,
) {
    private var current: Dialog? = null
    private var generation = 0L
    private var job: Job? = null
    private var busy by mutableStateOf(false)

    private fun notify(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()

    fun invalidate() {
        generation++
        job?.cancel()
        job = null
        busy = false
        val old = current
        current = null
        old?.dismiss()
    }

    private fun register(dialog: Dialog?): Dialog? {
        val dlg = dialog ?: return null
        current = dlg
        dlg.setOnDismissListener {
            if (current === dlg) {
                generation++
                current = null
                job?.cancel()
                job = null
                busy = false
            }
        }
        return dlg
    }

    private fun owns(dialog: Dialog, request: Long) =
        current === dialog && generation == request && dialog.isShowing && !activity.isDestroyed

    private fun execute(dialog: Dialog, block: suspend (Long) -> Unit) {
        if (current !== dialog || busy) return
        val request = ++generation
        job?.cancel()
        busy = true
        job = scope.launch(Dispatchers.Main) {
            try {
                block(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (owns(dialog, request)) notify(failure.message ?: "Signature library operation failed")
            } finally {
                if (owns(dialog, request)) busy = false
            }
        }
    }

    fun draw(color: Int, thickness: Float, onThickness: (Float) -> Unit, onSignature: (Bitmap) -> Unit) {
        invalidate()
        var padRef: SignaturePadView? = null
        register(
            showVfExpressiveDialogWindow(activity = activity, horizontalPadding = 16.dp) { dlg ->
                val colors = MaterialTheme.colorScheme
                var strokeDp by remember { mutableFloatStateOf(thickness.coerceIn(1f, 12f)) }
                val strokeSlider = remember {
                    SliderState(value = thickness.coerceIn(1f, 12f), steps = 21, trackRange = 1f..12f)
                }
                val haptics = rememberVfSliderHaptics()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Draw New Signature",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        color = colors.onSurface,
                    )
                    AndroidView(
                        factory = { ctx ->
                            SignaturePadView(ctx).apply {
                                setInkColor(color)
                                setStrokeThicknessDp(strokeDp)
                                padRef = this
                            }
                        },
                        update = { pad ->
                            pad.setInkColor(color)
                            pad.setStrokeThicknessDp(strokeDp)
                            padRef = pad
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp)
                            .clip(MaterialTheme.shapes.large)
                            .background(colors.surfaceContainerLowest),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Stroke thickness", style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                        Text(
                            text = String.format(Locale.US, "%.1f dp", strokeDp),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Slider(
                        state = strokeSlider,
                        onValueChange = { next ->
                            val snapped = ((next * 2f).toInt() / 2f).coerceIn(1f, 12f)
                            strokeSlider.value = next
                            haptics.onValueChanged(snapped, 1f..12f, 22)
                            strokeDp = snapped
                            onThickness(snapped)
                        },
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { padRef?.clear() },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Clear ink")
                        }
                        TextButton(
                            onClick = { dlg.dismiss() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = {
                                if (current !== dlg) return@Button
                                val bitmap = padRef?.getSignatureBitmap(targetColor = color)
                                if (bitmap == null) {
                                    notify("Signature is empty")
                                } else {
                                    onSignature(bitmap)
                                    dlg.dismiss()
                                }
                            },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Add to PDF")
                        }
                    }
                }
            },
        )
    }

    fun save(bitmap: Bitmap) {
        nameDialog("Save Signature to Library", "", true, null) { name ->
            signer.saveSignatureBitmap(bitmap, name)
        }
    }

    private fun nameDialog(
        title: String,
        initial: String,
        allowEmpty: Boolean,
        back: (() -> Unit)?,
        action: suspend (String) -> Unit,
    ) {
        invalidate()
        register(
            showVfExpressiveDialogWindow(activity = activity) { dlg ->
                val colors = MaterialTheme.colorScheme
                var name by remember { mutableStateOf(initial) }
                var errorText by remember { mutableStateOf<String?>(null) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        color = colors.onSurface,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            errorText = null
                        },
                        enabled = !busy,
                        singleLine = true,
                        isError = errorText != null,
                        label = { Text(if (allowEmpty) "Signature name (optional)" else "Signature name") },
                        supportingText = errorText?.let { err -> { Text(err) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (busy) LoadingIndicator(modifier = Modifier.size(24.dp))
                        TextButton(
                            onClick = {
                                if (!busy) {
                                    dlg.dismiss()
                                    back?.invoke()
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = {
                                val trimmed = name.trim()
                                if (trimmed.length > 256 || (!allowEmpty && trimmed.isEmpty())) {
                                    errorText = "Enter a valid name (maximum 256 characters)"
                                    return@Button
                                }
                                execute(dlg) { request ->
                                    action(trimmed)
                                    if (owns(dlg, request)) {
                                        notify("Signature saved")
                                        dlg.dismiss()
                                        back?.invoke()
                                    }
                                }
                            },
                            enabled = !busy,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Save")
                        }
                    }
                }
            },
        )
    }

    private data class RowItem(val signature: SavedSignature, val thumbnail: Bitmap?)
    private data class PageData(val window: SignatureLibraryWindow, val count: Int, val rows: List<RowItem>)

    fun reuse(onSignature: (Bitmap) -> Unit) = library(false, 0, onSignature)
    fun manage() = library(true, 0, {})

    private fun library(manage: Boolean, requested: Int, onSignature: (Bitmap) -> Unit) {
        invalidate()
        var statusText by mutableStateOf("Loading signatures…")
        var pageState by mutableStateOf<PageData?>(null)
        var dialogRef: Dialog? = null

        fun load(requestedPage: Int) {
            val dlg = dialogRef ?: return
            execute(dlg) { request ->
                statusText = "Loading signatures…"
                pageState = null
                val page = try {
                    withContext(Dispatchers.IO) {
                        val all = signer.getSavedSignatures()
                        val window = SignatureLibraryWindow.at(all.size, requestedPage)
                        val pageRows = all.subList(window.start, window.endExclusive).map { signature ->
                            ensureActive()
                            RowItem(signature, signer.loadSavedSignatureBitmap(signature.bitmapPath, thumbnail = true))
                        }
                        PageData(window, all.size, pageRows)
                    }
                } catch (failure: Exception) {
                    if (owns(dlg, request)) statusText = "Cannot load signatures"
                    throw failure
                }
                if (!owns(dlg, request)) return@execute
                pageState = page
                statusText = if (page.count == 0) {
                    "No saved signatures"
                } else {
                    "Page ${page.window.page + 1} of ${page.window.pages} · ${page.count} signatures"
                }
            }
        }

        val shown = register(
            showVfExpressiveDialogWindow(activity = activity, horizontalPadding = 16.dp) { dlg ->
                val colors = MaterialTheme.colorScheme
                val page = pageState
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 640.dp)
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (manage) "Manage Saved Signatures" else "Reuse Saved Signature",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        color = colors.onSurface,
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.onSurfaceVariant,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                    ) {
                        if (busy && page == null) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                LoadingIndicator(modifier = Modifier.size(32.dp))
                            }
                        } else if (page != null) {
                            page.rows.forEachIndexed { index, row ->
                                val sig = row.signature
                                val back = { library(true, page.window.page, onSignature) }
                                SegmentedListItem(
                                    onClick = {
                                        if (!manage) {
                                            execute(dlg) { selectedRequest ->
                                                val bitmap = withContext(Dispatchers.IO) {
                                                    signer.loadSavedSignatureBitmap(sig.bitmapPath)
                                                } ?: error("Cannot read saved signature")
                                                if (owns(dlg, selectedRequest)) {
                                                    onSignature(bitmap)
                                                    dlg.dismiss()
                                                }
                                            }
                                        }
                                    },
                                    enabled = !manage || !busy,
                                    shapes = ListItemDefaults.segmentedShapes(index = index, count = page.rows.size),
                                    colors = ListItemDefaults.segmentedColors(containerColor = colors.surfaceContainerLow),
                                    leadingContent = {
                                        val bmp = row.thumbnail
                                        if (bmp != null && !bmp.isRecycled) {
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = sig.name,
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier
                                                    .size(width = 64.dp, height = 44.dp)
                                                    .clip(MaterialTheme.shapes.small)
                                                    .background(colors.surfaceContainerLowest),
                                            )
                                        }
                                    },
                                    trailingContent = if (manage) {
                                        {
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                TextButton(
                                                    onClick = {
                                                        if (!busy) {
                                                            nameDialog("Rename Signature", sig.name, false, back) { nextName ->
                                                                check(withContext(Dispatchers.IO) { signer.renameSignature(sig.id, nextName) }) {
                                                                    "Signature rename failed"
                                                                }
                                                            }
                                                        }
                                                    },
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) { Text("Rename") }
                                                TextButton(
                                                    onClick = { if (!busy) confirmDelete(sig, back) },
                                                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) { Text("Delete") }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                ) {
                                    Text(sig.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = { page?.let { load(it.window.page - 1) } },
                                enabled = !busy && (page?.window?.page ?: 0) > 0,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Previous") }
                            FilledTonalButton(
                                onClick = { page?.let { load(it.window.page + 1) } },
                                enabled = !busy && page != null && page.window.page + 1 < page.window.pages,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Next") }
                        }
                        TextButton(
                            onClick = { dlg.dismiss() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (manage) "Done" else "Cancel")
                        }
                    }
                }
            },
        ) ?: return
        dialogRef = shown
        load(requested)
    }

    private fun confirmDelete(signature: SavedSignature, back: () -> Unit) {
        invalidate()
        register(
            showVfExpressiveDialogWindow(activity = activity) { dlg ->
                val colors = MaterialTheme.colorScheme
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Delete saved signature?",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        color = colors.onSurface,
                    )
                    Text(
                        text = signature.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (busy) LoadingIndicator(modifier = Modifier.size(24.dp))
                        TextButton(
                            onClick = {
                                if (!busy) {
                                    dlg.dismiss()
                                    back()
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Cancel") }
                        Button(
                            onClick = {
                                execute(dlg) { request ->
                                    check(withContext(Dispatchers.IO) { signer.deleteSignatureById(signature.id) }) {
                                        "Signature deletion failed"
                                    }
                                    if (owns(dlg, request)) {
                                        notify("Signature deleted")
                                        dlg.dismiss()
                                        back()
                                    }
                                }
                            },
                            enabled = !busy,
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Delete") }
                    }
                }
            },
        )
    }
}
