@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import androidx.activity.ComponentDialog
import androidx.appcompat.app.AppCompatActivity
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.veilframe.app.R
import com.veilframe.app.document.DocumentExportEngine
import com.veilframe.app.ui.compose.components.VfDpiSelectorSection
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme

/**
 * Pure M3 Expressive Compose export sheet replacing `sheet_document_export.xml` (489 lines).
 * Preserves scope, output format, image format/ZIP packaging, and progressive-disclosure
 * paper/orientation/fit/margin/quality options.
 */
fun showDocumentExportComposeSheet(
    activity: AppCompatActivity,
    title: String,
    pageCount: Int,
    activePageIndex: Int,
    onExport: (DocumentExportEngine.ExportOptions, isCurrentPageOnly: Boolean) -> Unit,
): ComponentDialog {
    val dialog = ComponentDialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
    val composeView = ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            VeilFrameExpressiveTheme(context = activity) {
                ModalBottomSheet(
                    onDismissRequest = { dialog.dismiss() },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    DocumentExportSheetBody(
                        title = title,
                        pageCount = pageCount,
                        activePageIndex = activePageIndex,
                        onCancel = { dialog.dismiss() },
                        onExport = { options, currentOnly ->
                            dialog.dismiss()
                            onExport(options, currentOnly)
                        },
                    )
                }
            }
        }
    }
    dialog.window?.decorView?.let { decor ->
        decor.setViewTreeLifecycleOwner(activity)
        decor.setViewTreeViewModelStoreOwner(activity)
        decor.setViewTreeSavedStateRegistryOwner(activity)
    }
    dialog.setContentView(composeView)
    dialog.show()
    return dialog
}

private enum class ExportFormatChoice { SINGLE_PDF, SEPARATE_PDFS, IMAGES }

@Composable
private fun DocumentExportSheetBody(
    title: String,
    pageCount: Int,
    activePageIndex: Int,
    onCancel: () -> Unit,
    onExport: (DocumentExportEngine.ExportOptions, Boolean) -> Unit,
) {
    val isSinglePage = pageCount <= 1
    var isCurrentPageOnly by remember { mutableStateOf(false) }
    var formatChoice by remember { mutableStateOf(ExportFormatChoice.SINGLE_PDF) }
    var imageFormat by remember { mutableStateOf(DocumentExportEngine.ImageFormat.JPEG) }
    var isZipArchive by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var paperSize by remember { mutableStateOf(DocumentExportEngine.PaperSize.A4) }
    var orientation by remember { mutableStateOf(DocumentExportEngine.Orientation.AUTO) }
    var fit by remember { mutableStateOf(DocumentExportEngine.PageFit.FIT_PAGE) }
    var margin by remember { mutableStateOf(DocumentExportEngine.Margin.NORMAL) }
    var quality by remember { mutableStateOf(DocumentExportEngine.ExportQuality.ORIGINAL) }
    var exportDpi by remember { mutableStateOf<Int?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.vf_pdf_export_title),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = pluralStringResource(R.plurals.vf_pdf_export_doc_summary, pageCount, title, pageCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (!isSinglePage) {
            SheetSectionHeader(stringResource(R.string.vf_pdf_export_scope))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = !isCurrentPageOnly,
                    onClick = { isCurrentPageOnly = false },
                    label = { Text(pluralStringResource(R.plurals.vf_pdf_export_all_pages, pageCount, pageCount)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = isCurrentPageOnly,
                    onClick = { isCurrentPageOnly = true },
                    label = { Text(stringResource(R.string.vf_pdf_export_page_only, activePageIndex + 1)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }

        SheetSectionHeader(stringResource(R.string.vf_pdf_export_format))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = formatChoice == ExportFormatChoice.SINGLE_PDF,
                onClick = { formatChoice = ExportFormatChoice.SINGLE_PDF },
                label = { Text(stringResource(if (isSinglePage) R.string.vf_pdf_export_single_pdf else R.string.vf_pdf_export_combined_pdf)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            if (!isSinglePage) {
                FilterChip(
                    selected = formatChoice == ExportFormatChoice.SEPARATE_PDFS,
                    onClick = { formatChoice = ExportFormatChoice.SEPARATE_PDFS },
                    label = { Text(stringResource(R.string.vf_pdf_export_separate_pdfs)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
            FilterChip(
                selected = formatChoice == ExportFormatChoice.IMAGES,
                onClick = { formatChoice = ExportFormatChoice.IMAGES },
                label = { Text(stringResource(R.string.vf_pdf_export_images)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }

        VfExpressiveReveal(visible = formatChoice == ExportFormatChoice.IMAGES) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionHeader(stringResource(R.string.vf_pdf_export_image_format))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        DocumentExportEngine.ImageFormat.JPEG to stringResource(R.string.vf_pdf_format_jpeg),
                        DocumentExportEngine.ImageFormat.PNG to "PNG",
                        DocumentExportEngine.ImageFormat.WEBP to stringResource(R.string.vf_pdf_format_webp),
                    ).forEach { (fmt, label) ->
                        FilterChip(
                            selected = imageFormat == fmt,
                            onClick = { imageFormat = fmt },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                SheetSectionHeader(stringResource(R.string.vf_pdf_export_packaging))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = !isZipArchive,
                        onClick = { isZipArchive = false },
                        label = { Text(stringResource(R.string.vf_pdf_export_individual_files)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = isZipArchive,
                        onClick = { isZipArchive = true },
                        label = { Text(stringResource(R.string.vf_pdf_export_zip_archive)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        TextButton(
            onClick = { showAdvanced = !showAdvanced },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(
                painter = painterResource(if (showAdvanced) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(if (showAdvanced) R.string.vf_pdf_export_fewer else R.string.vf_pdf_export_more))
        }

        VfExpressiveReveal(visible = showAdvanced) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionHeader(stringResource(R.string.vf_pdf_export_paper_size))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        DocumentExportEngine.PaperSize.A4 to "A4",
                        DocumentExportEngine.PaperSize.LETTER to "Letter",
                        DocumentExportEngine.PaperSize.LEGAL to "Legal",
                        DocumentExportEngine.PaperSize.A3 to "A3",
                        DocumentExportEngine.PaperSize.A5 to "A5",
                        DocumentExportEngine.PaperSize.TABLOID to "Tabloid",
                        DocumentExportEngine.PaperSize.ORIGINAL_IMAGE to stringResource(R.string.vf_pdf_export_original),
                    ).forEach { (size, label) ->
                        FilterChip(
                            selected = paperSize == size,
                            onClick = { paperSize = size },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                SheetSectionHeader(stringResource(R.string.vf_pdf_export_orientation))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        DocumentExportEngine.Orientation.AUTO to stringResource(R.string.vf_pdf_export_orient_auto),
                        DocumentExportEngine.Orientation.PORTRAIT to stringResource(R.string.vf_pdf_export_orient_portrait),
                        DocumentExportEngine.Orientation.LANDSCAPE to stringResource(R.string.vf_pdf_export_orient_landscape),
                    ).forEach { (o, label) ->
                        FilterChip(
                            selected = orientation == o,
                            onClick = { orientation = o },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                SheetSectionHeader(stringResource(R.string.vf_pdf_export_fitting))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        DocumentExportEngine.PageFit.FIT_PAGE to stringResource(R.string.vf_pdf_export_fit),
                        DocumentExportEngine.PageFit.FILL_PAGE to stringResource(R.string.vf_pdf_export_fill),
                        DocumentExportEngine.PageFit.ORIGINAL to stringResource(R.string.vf_pdf_export_original),
                    ).forEach { (f, label) ->
                        FilterChip(
                            selected = fit == f,
                            onClick = { fit = f },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                SheetSectionHeader(stringResource(R.string.vf_pdf_export_margins))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        DocumentExportEngine.Margin.NORMAL to stringResource(R.string.vf_pdf_export_margin_normal),
                        DocumentExportEngine.Margin.COMPACT to stringResource(R.string.vf_pdf_export_margin_compact),
                        DocumentExportEngine.Margin.NONE to stringResource(R.string.vf_pdf_export_margin_none),
                    ).forEach { (m, label) ->
                        FilterChip(
                            selected = margin == m,
                            onClick = { margin = m },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                SheetSectionHeader(stringResource(R.string.vf_pdf_export_quality))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        DocumentExportEngine.ExportQuality.ORIGINAL to stringResource(R.string.vf_pdf_export_original),
                        DocumentExportEngine.ExportQuality.HIGH to stringResource(R.string.vf_pdf_export_quality_high),
                        DocumentExportEngine.ExportQuality.MEDIUM to stringResource(R.string.vf_pdf_export_quality_balanced),
                        DocumentExportEngine.ExportQuality.LOW to stringResource(R.string.vf_pdf_export_quality_compact),
                    ).forEach { (q, label) ->
                        FilterChip(
                            selected = quality == q,
                            onClick = { quality = q },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                VfDpiSelectorSection(
                    label = stringResource(R.string.vf_pdf_resolution),
                    selectedDpi = exportDpi,
                    includeDefaultOption = true,
                    helperText = stringResource(R.string.vf_doc_export_dpi_hint),
                    onDpiSelected = { exportDpi = it },
                )
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vf_pdf_cancel))
            }
            Button(
                onClick = {
                    val format = when (formatChoice) {
                        ExportFormatChoice.SEPARATE_PDFS -> DocumentExportEngine.OutputFormat.SEPARATE_PDFS
                        ExportFormatChoice.IMAGES -> if (isZipArchive) {
                            DocumentExportEngine.OutputFormat.IMAGES_ZIP
                        } else {
                            DocumentExportEngine.OutputFormat.IMAGES
                        }
                        ExportFormatChoice.SINGLE_PDF -> DocumentExportEngine.OutputFormat.SINGLE_PDF
                    }
                    onExport(
                        DocumentExportEngine.ExportOptions(
                            format = format,
                            imageFormat = imageFormat,
                            isZipArchive = isZipArchive,
                            paperSize = paperSize,
                            orientation = orientation,
                            fit = fit,
                            margin = margin,
                            quality = quality,
                            dpi = exportDpi,
                        ),
                        isCurrentPageOnly && !isSinglePage,
                    )
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp),
            ) {
                Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vf_pdf_export))
            }
        }
    }
}

@Composable
private fun SheetSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLargeEmphasized,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
