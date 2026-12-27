@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.core.graphics.drawable.toDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.veilframe.app.R
import com.veilframe.app.pdf.PdfPagePreviewResult
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme

data class PdfQuickToolOptionItem(
    val title: String,
    val subtitle: String,
    @DrawableRes val iconRes: Int,
    val onSelect: () -> Unit,
)

data class PdfCertDetailsUi(
    val subject: String,
    val issuer: String,
    val validity: String,
    val algorithm: String,
    val fingerprint: String,
    val isAlreadyTrusted: Boolean,
)

data class PdfTrustEntryUi(
    val fingerprint: String,
    val title: String,
    val isRemovable: Boolean,
)

data class PdfPasswordDialogHandle(
    val dialog: ComponentDialog,
    val setError: (String?) -> Unit,
    val setBusy: (Boolean) -> Unit,
)

private fun createTransparentComposeDialog(
    activity: AppCompatActivity,
    fullScreenSheet: Boolean = false,
    content: @Composable (ComponentDialog) -> Unit,
): ComponentDialog {
    val dialog = if (fullScreenSheet) {
        ComponentDialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
    } else {
        ComponentDialog(activity)
    }
    if (!fullScreenSheet) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    }
    val composeView = ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            VeilFrameExpressiveTheme(context = activity) {
                content(dialog)
            }
        }
    }
    dialog.window?.decorView?.let { decor ->
        decor.setViewTreeLifecycleOwner(activity)
        decor.setViewTreeViewModelStoreOwner(activity)
        decor.setViewTreeSavedStateRegistryOwner(activity)
    }
    if (fullScreenSheet) {
        dialog.setContentView(composeView)
    } else {
        dialog.setContentView(
            composeView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        dialog.window?.apply {
            setBackgroundDrawable(AndroidColor.TRANSPARENT.toDrawable())
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
    }
    dialog.show()
    return dialog
}

/**
 * Replaces `dialog_pdf_password.xml` with a masked M3 Expressive password dialog.
 * Call [PdfPasswordDialogHandle.setError] when async validation fails (keeps dialog open).
 */
fun showPdfPasswordComposeDialog(
    activity: AppCompatActivity,
    title: String,
    subtitle: String? = null,
    prompt: String,
    confirmLabel: String = "Unlock",
    onSubmit: (password: String, handle: PdfPasswordDialogHandle) -> Unit,
): PdfPasswordDialogHandle {
    val errorState = mutableStateOf<String?>(null)
    val busyState = mutableStateOf(false)
    lateinit var handle: PdfPasswordDialogHandle
    val dialog = createTransparentComposeDialog(activity) { dlg ->
        var password by remember { mutableStateOf("") }
        var showPassword by remember { mutableStateOf(false) }
        val error by errorState
        val isBusy by busyState

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_lock_open),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = { dlg.dismiss() }) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_pdf_close))
                    }
                }
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        errorState.value = null
                    },
                    label = { Text(stringResource(R.string.vf_pdf_doc_password_label)) },
                    singleLine = true,
                    enabled = !isBusy,
                    isError = error != null,
                    supportingText = if (error != null) {
                        { Text(error.orEmpty(), color = MaterialTheme.colorScheme.error) }
                    } else null,
                    visualTransformation = if (showPassword) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (!isBusy) onSubmit(password, handle)
                        },
                    ),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_visibility),
                                contentDescription = stringResource(
                                    if (showPassword) R.string.vf_pdf_hide_password else R.string.vf_pdf_show_password,
                                ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { dlg.dismiss() },
                        enabled = !isBusy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.vf_pdf_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSubmit(password, handle) },
                        enabled = !isBusy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(confirmLabel)
                    }
                }
            }
        }
    }
    handle = PdfPasswordDialogHandle(
        dialog = dialog,
        setError = { errorState.value = it },
        setBusy = { busyState.value = it },
    )
    return handle
}

/** Replaces `dialog_pdf_quick_tool_picker.xml` + `item_pdf_quick_tool_option.xml`. */
fun showFileActionsComposeSheet(
    activity: AppCompatActivity,
    displayName: String,
    tools: List<PdfQuickToolOptionItem>,
): ComponentDialog = createTransparentComposeDialog(activity, fullScreenSheet = true) { dialog ->
    ModalBottomSheet(
        onDismissRequest = { dialog.dismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.vf_pdf_file_actions),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = displayName,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                tools.forEachIndexed { index, tool ->
                    SegmentedListItem(
                        onClick = {
                            dialog.dismiss()
                            tool.onSelect()
                        },
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = tools.size),
                        colors = ListItemDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        leadingContent = {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    painter = painterResource(tool.iconRes),
                                    contentDescription = null,
                                    modifier = Modifier.padding(9.dp),
                                )
                            }
                        },
                        supportingContent = {
                            Text(
                                text = tool.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        trailingContent = {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_forward),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    ) {
                        Text(
                            text = tool.title,
                            style = MaterialTheme.typography.bodyLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/** Replaces `dialog_pdf_page_preview.xml`. */
internal fun showPdfPagePreviewComposeDialog(
    activity: AppCompatActivity,
    title: String,
    resultState: State<PdfPagePreviewResult?>,
    onDismissed: () -> Unit,
): ComponentDialog {
    val dialog = createTransparentComposeDialog(activity) { dlg ->
        val result = resultState.value
        val comparison = result?.comparison
        var before by remember { mutableStateOf(false) }
        var actualPixels by remember { mutableStateOf(false) }
        val bitmap = if (before) comparison?.original else result?.bitmap

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (bitmap != null) {
                        val zoomLabel = stringResource(
                            if (actualPixels) R.string.vf_pdf_export_fit else R.string.vf_pdf_preview_pixels_action,
                        )
                        TextButton(
                            onClick = { actualPixels = !actualPixels },
                            modifier = Modifier.semantics { contentDescription = zoomLabel },
                        ) {
                            Text(stringResource(if (actualPixels) R.string.vf_pdf_export_fit else R.string.vf_pdf_preview_pixels))
                        }
                    }
                    IconButton(onClick = { dlg.dismiss() }) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_pdf_close))
                    }
                }
                if (comparison != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (original in listOf(true, false)) {
                            val bytes = if (original) comparison.sourceBytes else comparison.outputBytes
                            val label = stringResource(
                                if (original) R.string.vf_pdf_compare_original else R.string.vf_pdf_compare_output,
                                android.text.format.Formatter.formatFileSize(activity, bytes),
                            )
                            FilterChip(
                                selected = before == original,
                                onClick = { before = original },
                                label = { Text(label, modifier = Modifier.padding(vertical = 6.dp)) },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            )
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 180.dp, max = 520.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                ) {
                    when {
                        result == null -> LoadingIndicator(modifier = Modifier.size(40.dp))
                        bitmap == null -> Text(
                            text = result.error ?: stringResource(R.string.vf_pdf_preview_unavailable),
                            modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        actualPixels -> PdfPixelPreview(bitmap, title)
                        else -> Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = title,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(8.dp),
                        )
                    }
                }
            }
        }
    }
    dialog.setOnDismissListener { onDismissed() }
    return dialog
}

/** Pan the bounded preview at native bitmap resolution. Switching sides
 * keeps the location, without asking PDFium for another decode on every drag. */
@Composable
private fun PdfPixelPreview(bitmap: Bitmap, title: String) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var pan by remember { mutableStateOf(Offset.Zero) }
    Canvas(
        Modifier.fillMaxSize()
            .semantics { contentDescription = title }
            .pointerInput(image.width, image.height) {
                detectDragGestures { change, delta ->
                    change.consume()
                    val maxX = ((image.width - size.width) / 2f).coerceAtLeast(0f)
                    val maxY = ((image.height - size.height) / 2f).coerceAtLeast(0f)
                    pan = Offset((pan.x + delta.x).coerceIn(-maxX, maxX), (pan.y + delta.y).coerceIn(-maxY, maxY))
                }
            },
    ) {
        val x = (size.width - image.width) / 2f
        val y = (size.height - image.height) / 2f
        drawImage(image, Offset(
            kotlin.math.round(x + pan.x.coerceIn(minOf(x, 0f), maxOf(-x, 0f))),
            kotlin.math.round(y + pan.y.coerceIn(minOf(y, 0f), maxOf(-y, 0f))),
        ))
    }
}

/** Replaces `dialog_pdf_cert_details.xml`. */
fun showPdfCertDetailsComposeDialog(
    activity: AppCompatActivity,
    details: PdfCertDetailsUi,
    onTrust: () -> Unit,
): ComponentDialog = createTransparentComposeDialog(activity) { dialog ->
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    painter = painterResource(R.drawable.ic_certificate),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vf_pdf_cert_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.vf_pdf_cert_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { dialog.dismiss() }) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_pdf_close))
                }
            }

            CertField(stringResource(R.string.vf_pdf_cert_subject), details.subject)
            CertField(stringResource(R.string.vf_pdf_cert_issuer), details.issuer)
            CertField(stringResource(R.string.vf_pdf_cert_validity), details.validity)
            CertField(stringResource(R.string.vf_pdf_cert_algorithm), details.algorithm)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.vf_pdf_cert_fingerprint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = details.fingerprint,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    dialog.dismiss()
                    onTrust()
                },
                enabled = !details.isAlreadyTrusted,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(
                        if (details.isAlreadyTrusted) R.string.vf_pdf_cert_already_trusted else R.string.vf_pdf_cert_trust,
                    ),
                )
            }
            TextButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vf_pdf_dismiss))
            }
        }
    }
}

@Composable
private fun CertField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Replaces `dialog_pdf_trust_manager.xml` + `item_pdf_trust_entry.xml`. */
fun showPdfTrustManagerComposeDialog(
    activity: AppCompatActivity,
    bundledRoots: List<PdfTrustEntryUi>,
    userPinsProvider: () -> List<PdfTrustEntryUi>,
    onRemovePin: (String) -> Unit,
    onImportCaCert: () -> Unit,
): ComponentDialog = createTransparentComposeDialog(activity) { dialog ->
    var userPins by remember { mutableStateOf(userPinsProvider()) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    painter = painterResource(R.drawable.ic_certificate),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vf_pdf_trust_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.vf_pdf_trust_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { dialog.dismiss() }) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_pdf_close))
                }
            }

            Text(
                text = stringResource(R.string.vf_pdf_trust_bundled),
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                bundledRoots.forEachIndexed { idx, entry ->
                    TrustEntryRow(entry = entry, index = idx, count = bundledRoots.size, onDelete = null)
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.vf_pdf_trust_user),
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (userPins.isEmpty()) {
                Text(
                    text = stringResource(R.string.vf_pdf_trust_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    userPins.forEachIndexed { idx, entry ->
                        TrustEntryRow(
                            entry = entry,
                            index = idx,
                            count = userPins.size,
                            onDelete = {
                                onRemovePin(entry.fingerprint)
                                userPins = userPinsProvider()
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            FilledTonalButton(
                onClick = {
                    dialog.dismiss()
                    onImportCaCert()
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_folder_open), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vf_pdf_trust_import))
            }
            TextButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vf_pdf_close))
            }
        }
    }
}

@Composable
private fun TrustEntryRow(
    entry: PdfTrustEntryUi,
    index: Int,
    count: Int,
    onDelete: (() -> Unit)?,
) {
    SegmentedListItem(
        onClick = {},
        enabled = false,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        supportingContent = {
            Text(
                text = "SHA-256: ${entry.fingerprint}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = if (entry.isRemovable && onDelete != null) {
            {
                IconButton(onClick = onDelete) {
                    Icon(
                        painter = painterResource(R.drawable.ic_delete),
                        contentDescription = stringResource(R.string.vf_pdf_cd_remove_pin),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        } else null,
    ) {
        Text(
            text = entry.title,
            style = MaterialTheme.typography.bodyMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
