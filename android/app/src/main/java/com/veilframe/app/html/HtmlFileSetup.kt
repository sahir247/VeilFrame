package com.veilframe.app.html

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class HtmlSetupStep { FILES, INTERNET, DONE }

internal fun ExternalNetworkInfo.setupStep(filesDecided: Boolean = false): HtmlSetupStep = when {
    !filesDecided && missingFiles.isNotEmpty() -> HtmlSetupStep.FILES
    needed -> HtmlSetupStep.INTERNET
    else -> HtmlSetupStep.DONE
}

private enum class FileChoice { AUTO, MANUAL, SKIP }

/** Both entry points finish file selection before requesting Internet access or starting a WebView. */
@Composable
internal fun HtmlFileSetup(
    original: HtmlDocument,
    forceFiles: Boolean,
    retainedDocument: HtmlDocument? = null,
    retainedStep: HtmlSetupStep? = null,
    onRetainState: (HtmlDocument, HtmlSetupStep) -> Unit = { _, _ -> },
    onCancel: () -> Unit,
    onReady: (HtmlDocument, Boolean?) -> Unit,
) = key(original) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var document by remember { mutableStateOf(retainedDocument ?: original) }
    // Input snapshots have already been scanned on the import worker.
    val info = requireNotNull(document.cachedNetworkInfo)
    var step by remember { mutableStateOf(retainedStep ?: if (forceFiles) HtmlSetupStep.FILES else info.setupStep()) }
    var choice by rememberSaveable {
        mutableStateOf(if (info.missingFiles.isEmpty()) FileChoice.MANUAL else FileChoice.AUTO)
    }
    var loading by remember { mutableStateOf<Job?>(null) }
    var notice by remember { mutableIntStateOf(0) }
    var details by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(document, step) {
        onRetainState(document, step)
    }

    fun load(read: suspend (HtmlDocument) -> HtmlDocument) {
        if (loading != null || step != HtmlSetupStep.FILES) return
        notice = 0
        loading = scope.launch {
            try {
                val updated = read(document)
                val next = requireNotNull(updated.cachedNetworkInfo)
                notice = when {
                    next.missingFiles.isEmpty() -> 0
                    updated.resources.size == document.resources.size -> R.string.vf_html_no_matches
                    else -> R.string.vf_html_partial
                }
                document = updated
                step = next.setupStep()
                if (notice != 0) choice = FileChoice.MANUAL
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = R.string.vf_html_link_failed
                choice = FileChoice.MANUAL
            } finally {
                loading = null
            }
        }
    }

    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) load { HtmlLinkedFiles.fromFolder(context, it, tree) }
    }
    val manual = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) load { HtmlDocument.attachAssets(context, it, files) }
    }

    when {
        loading != null -> AlertDialog(
            onDismissRequest = { loading?.cancel() },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.vf_html_finding))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = { loading?.cancel() }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
        step == HtmlSetupStep.FILES -> AlertDialog(
            onDismissRequest = onCancel,
            title = {
                Text(stringResource(if (forceFiles && info.missingFiles.isEmpty()) R.string.vf_html_choose_assets
                    else R.string.vf_html_files_title))
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.vf_html_files_message))
                    if (notice != 0) Text(stringResource(notice), color = MaterialTheme.colorScheme.error)
                    if (info.missingFiles.isNotEmpty()) {
                        TextButton(onClick = { details = !details }) {
                            Text(stringResource(if (details) R.string.vf_html_hide_files else R.string.vf_html_show_files))
                        }
                        if (details) {
                            SelectionList(info.missingFiles)
                        }
                    }
                    Column(Modifier.selectableGroup()) {
                        @Composable fun option(value: FileChoice, title: Int, subtitle: Int) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(choice == value, role = Role.RadioButton, onClick = { choice = value })
                                    .heightIn(min = 56.dp).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = choice == value, onClick = null)
                                Column {
                                    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                                    Text(stringResource(subtitle), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (info.missingFiles.isNotEmpty()) option(FileChoice.AUTO, R.string.vf_html_auto, R.string.vf_html_auto_desc)
                        option(FileChoice.MANUAL, R.string.vf_html_manual, R.string.vf_html_manual_desc)
                        option(FileChoice.SKIP, R.string.vf_html_skip, R.string.vf_html_skip_desc)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    try {
                        when (choice) {
                            FileChoice.AUTO -> folder.launch(original.sourceUri)
                            FileChoice.MANUAL -> manual.launch(HtmlDocument.assetTypes)
                            FileChoice.SKIP -> {
                                document = document.withoutMissingFiles()
                                step = info.setupStep(filesDecided = true)
                            }
                        }
                    } catch (_: ActivityNotFoundException) {
                        notice = R.string.vf_html_link_failed
                        choice = FileChoice.MANUAL
                    } catch (_: SecurityException) {
                        notice = R.string.vf_html_link_failed
                        choice = FileChoice.MANUAL
                    }
                }) {
                    Text(stringResource(when (choice) {
                        FileChoice.AUTO -> R.string.vf_html_folder
                        FileChoice.MANUAL -> R.string.vf_html_pick_files
                        FileChoice.SKIP -> R.string.vf_html_continue_files
                    }))
                }
            },
            dismissButton = {
                TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
            },
        )
        step == HtmlSetupStep.INTERNET -> HtmlInternetPrompt(
            hosts = info.hosts,
            dynamic = info.hasDynamicRequests,
            hostsOverflow = info.hostsOverflow,
            totalDetectedHosts = info.totalDetectedHosts,
        ) {
            onReady(document, it)
        }
        else -> LaunchedEffect(document) { onReady(document, null) }
    }
}

@Composable
private fun SelectionList(files: List<String>) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.small) {
        Text(files.joinToString("\n"), modifier = Modifier.fillMaxWidth().padding(12.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
    }
}

@Composable
internal fun HtmlInternetPrompt(
    hosts: List<String>,
    dynamic: Boolean,
    hostsOverflow: Boolean = false,
    totalDetectedHosts: Int = hosts.size,
    decide: (Boolean) -> Unit,
) {
    val entries = buildList {
        addAll(hosts)
        if (hostsOverflow) {
            val extra = (totalDetectedHosts - hosts.size).coerceAtLeast(1)
            add(stringResource(R.string.vf_html_net_more_hosts, extra))
        }
        if (dynamic || hosts.isEmpty()) {
            add(stringResource(R.string.vf_html_net_dynamic))
        }
    }
    AlertDialog(
        onDismissRequest = { decide(false) },
        title = { Text(stringResource(R.string.vf_html_net_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.vf_html_net_message))
                Text(
                    text = stringResource(R.string.vf_html_net_detected_scope),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectionList(entries)
            }
        },
        confirmButton = {
            Button(onClick = { decide(true) }) { Text(stringResource(R.string.vf_html_net_allow)) }
        },
        dismissButton = {
            TextButton(onClick = { decide(false) }) { Text(stringResource(R.string.vf_html_net_keep_offline)) }
        },
    )
}
