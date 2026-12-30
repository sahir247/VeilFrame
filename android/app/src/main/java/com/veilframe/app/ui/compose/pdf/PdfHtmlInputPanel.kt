package com.veilframe.app.ui.compose.pdf

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import com.veilframe.app.R
import com.veilframe.app.html.HtmlDocument
import com.veilframe.app.html.HtmlFileSetup
import com.veilframe.app.html.HtmlSetupStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.veilframe.app.html.HtmlViewerPane

/** Retains provisional HTML setup state across configuration changes in PDF Studio (H03). */
internal class PdfHtmlSetupRetentionViewModel : ViewModel() {
    var original: HtmlDocument? = null
    var provisionalDoc: HtmlDocument? = null
    var provisionalStep: HtmlSetupStep? = null

    fun retain(orig: HtmlDocument, doc: HtmlDocument, step: HtmlSetupStep) {
        original = orig
        provisionalDoc = doc
        provisionalStep = step
    }

    fun clear() {
        original = null
        provisionalDoc = null
        provisionalStep = null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfHtmlInputPanel(state: PdfQuickToolUiState, cb: PdfQuickToolCallbacks) {
    val file = state.htmlFile
    val editable = !state.isExecuting && !state.htmlLoading && state.htmlSetup == null
    var viewer by remember(file) { mutableStateOf<HtmlDocument?>(null) }
    val context = LocalContext.current
    val owner = remember(context) {
        generateSequence<Context>(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ViewModelStoreOwner>()
            .firstOrNull()
    }
    val setupSession = remember(owner) {
        owner?.let { ViewModelProvider(it)[PdfHtmlSetupRetentionViewModel::class.java] }
            ?: PdfHtmlSetupRetentionViewModel()
    }
    LaunchedEffect(file, state.htmlSetup) {
        if (file == null || state.htmlSetup == null) {
            setupSession.clear()
        }
    }
    if (file != null && state.htmlSetup != null) {
        val matchesOriginal = setupSession.original?.sourceUri == file.sourceUri && setupSession.original?.name == file.name
        HtmlFileSetup(
            original = file,
            forceFiles = state.htmlSetup == HtmlSetupReason.MANAGE,
            retainedDocument = if (matchesOriginal) setupSession.provisionalDoc else null,
            retainedStep = if (matchesOriginal) setupSession.provisionalStep else null,
            onRetainState = { doc, step -> setupSession.retain(file, doc, step) },
            onCancel = {
                setupSession.clear()
                cb.onHtmlSetupDone(file, null, null)
            },
            onReady = { page, network ->
                setupSession.clear()
                cb.onHtmlSetupDone(file, page, network)
            },
        )
    }
    val networkNeeded by produceState(false, file, state.htmlInput) {
        value = file?.cachedNetworkInfo?.needed == true
        if (file == null && state.htmlInput.isNotBlank()) {
            delay(250)
            value = withContext(Dispatchers.Default) { HtmlDocument(state.htmlInput).ensureNetworkInfo().needed }
        }
    }
    viewer?.let { document ->
        val close = { viewer = null }
        Dialog(
            onDismissRequest = close,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(Modifier.fillMaxSize()) {
                HtmlViewerPane(
                    document = document,
                    onClose = close,
                    letter = state.htmlLetter,
                    landscape = state.htmlLandscape,
                    initialAllowNetwork = state.htmlAllowNetwork,
                    initialAllowScripts = state.htmlAllowScripts,
                    initialNetworkDecided = state.htmlNetworkDecided,
                    onNetworkDecision = cb.onHtmlNetworkChange,
                    onScriptsDecision = cb.onHtmlScriptsChange,
                )
            }
        }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = cb.onPickSources, enabled = editable) {
            Text(stringResource(R.string.vf_html_open))
        }
        if (file != null) {
            TextButton(onClick = cb.onHtmlAssets, enabled = editable) {
                Text(stringResource(R.string.vf_html_choose_assets))
            }
            TextButton(onClick = cb.onUseMarkup, enabled = editable) { Text(stringResource(R.string.vf_html_paste)) }
        }
    }
    Text(stringResource(R.string.vf_html_pick_hint), style = MaterialTheme.typography.bodySmall)
    if (state.htmlLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    if (file != null) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                stringResource(R.string.vf_html_files, file.name, file.resources.size),
                modifier = Modifier.padding(14.dp),
                style = MaterialTheme.typography.titleSmall,
            )
        }
    } else {
        OutlinedTextField(
            value = state.htmlInput,
            onValueChange = cb.onHtmlInputChange,
            label = { Text(stringResource(R.string.vf_pdf_html_label)) },
            placeholder = { Text(stringResource(R.string.vf_pdf_html_placeholder)) },
            minLines = 6,
            maxLines = 16,
            enabled = editable,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                !state.htmlLetter,
                { cb.onHtmlPaper(false, state.htmlLandscape) },
                { Text(stringResource(R.string.vf_html_paper_a4)) },
                enabled = editable,
            )
            FilterChip(
                state.htmlLetter,
                { cb.onHtmlPaper(true, state.htmlLandscape) },
                { Text(stringResource(R.string.vf_html_paper_letter)) },
                enabled = editable,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                !state.htmlLandscape,
                { cb.onHtmlPaper(state.htmlLetter, false) },
                { Text(stringResource(R.string.vf_html_portrait)) },
                enabled = editable,
            )
            FilterChip(
                state.htmlLandscape,
                { cb.onHtmlPaper(state.htmlLetter, true) },
                { Text(stringResource(R.string.vf_html_landscape)) },
                enabled = editable,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                state.htmlAllowScripts,
                { cb.onHtmlScriptsChange(!state.htmlAllowScripts) },
                { Text(stringResource(R.string.vf_html_scripts)) },
                enabled = editable,
            )
            FilterChip(
                state.htmlAllowNetwork,
                { cb.onHtmlNetworkChange(!state.htmlAllowNetwork) },
                { Text(stringResource(R.string.vf_html_internet)) },
                enabled = editable,
            )
        }
    }
    if (!file?.omittedFiles.isNullOrEmpty() && state.htmlSetup == null) {
        Text(stringResource(R.string.vf_html_skipped_banner), style = MaterialTheme.typography.bodySmall)
    }
    if (networkNeeded && !state.htmlAllowNetwork && state.htmlSetup == null) {
        Text(
            stringResource(R.string.vf_html_net_blocked_banner),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalButton(onClick = { viewer = state.currentHtml() }, enabled = state.hasHtml && editable) {
            Text(stringResource(R.string.vf_html_view))
        }
        OutlinedButton(onClick = cb.onPreviewHtml, enabled = state.hasHtml && editable) {
            Text(stringResource(R.string.vf_pdf_preview_output_first))
        }
    }
}
