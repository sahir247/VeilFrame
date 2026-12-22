@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ocr.ui

import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.ocr.packs.OcrPackDownloadEligibility
import com.veilframe.app.ocr.packs.OcrPackDownloadManager
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackManifest
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRequirement
import com.veilframe.app.ocr.packs.OcrPackState
import com.veilframe.app.ocr.packs.OcrPendingOperation
import com.veilframe.app.ocr.packs.OcrPendingOperationStore
import com.veilframe.app.ui.compose.theme.createVeilFrameComposeView
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Combined M3 Expressive (Compose `1.5.0-beta02`) download consent dialog for missing OCRia packs.
 *
 * - Supports Light, Dark, AMOLED true-black, Dynamic Color, and all 5 accent palettes.
 * - Combines multiple missing packs into ONE dialog using `SegmentedListItem` rows.
 * - Persists [OcrPendingOperation] via [OcrPendingOperationStore] for process-death resume.
 * - Never starts downloads without explicit user consent.
 */
class OcrPackRequiredDialog(
    private val activity: AppCompatActivity,
    private val scope: LifecycleCoroutineScope,
    private val downloadManager: OcrPackDownloadManager,
    private val pendingStore: OcrPendingOperationStore,
    private val requirement: OcrPackRequirement,
    private val pendingOperation: OcrPendingOperation? = null,
    private val onDownloadAndResume: (installedPacks: Set<OcrPackId>, declinedPacks: Set<OcrPackId>) -> Unit,
    private val onContinueWithAvailable: (declinedPacks: Set<OcrPackId>) -> Unit,
    private val onCancel: () -> Unit = {},
) {
    private var dialog: AlertDialog? = null
    private var downloadJob: Job? = null
    private var activePackId: OcrPackId? = null
    private var isPaused by mutableStateOf(false)
    private var isDownloading by mutableStateOf(false)
    private var isVerifying by mutableStateOf(false)
    private var progressFraction by mutableFloatStateOf(0f)
    private var progressMessage by mutableStateOf<String?>(null)
    private var downloadButtonLabel by mutableStateOf("Download & continue")
    private val selectedMap = mutableStateMapOf<OcrPackId, Boolean>()

    fun show(): AlertDialog {
        val selectablePacks = requirement.missingPacks
            .map { OcrPackRegistry.manifestFor(it) }
            .filter { it.validatedForProduction && !it.isFuturePack }
        val eligiblePacks = selectablePacks.filter {
            OcrPackRegistry.checkDownloadEligibility(it.packId) is OcrPackDownloadEligibility.Eligible
        }
        val eligibleIds = eligiblePacks.map { it.packId }.toSet()
        selectablePacks.forEach { selectedMap[it.packId] = it.packId in eligibleIds }

        val unavailableReasons = selectablePacks.mapNotNull { m ->
            val e = OcrPackRegistry.checkDownloadEligibility(m.packId)
            if (e is OcrPackDownloadEligibility.Unavailable) "${m.displayName}: ${e.reason}" else null
        }

        val contextLines = buildString {
            append("Feature: ${requirement.feature.userLabel}\n")
            requirement.detectedScriptSummary?.let { append("Detected content: $it\n") }
            if (requirement.futureUnsupportedScripts.isNotEmpty()) {
                append("Unsupported future script(s) detected: ${requirement.futureUnsupportedScripts.joinToString(", ")} (not available yet).\n")
            }
            if (pendingOperation != null && pendingOperation.completedPageCount > 0) {
                append("Progress preserved: ${pendingOperation.completedPageCount} page(s) already completed.")
            }
        }.trim()

        val disclaimerText = buildList {
            requirement.chartDisclaimer?.let { add(it) }
            addAll(unavailableReasons)
        }.joinToString("\n").takeIf { it.isNotBlank() }

        val completedThisDialog = LinkedHashSet<OcrPackId>()
        lateinit var dlg: AlertDialog

        val cancelAndDismiss = {
            if (!isVerifying) {
                downloadJob?.cancel()
                activePackId?.let { downloadManager.cancel(it) }
                dlg.dismiss()
                onCancel()
            }
        }

        val composeView = createVeilFrameComposeView(activity) {
            OcrPackRequiredContent(
                contextLines = contextLines,
                disclaimerText = disclaimerText,
                selectablePacks = selectablePacks,
                eligibleIds = eligibleIds,
                reasonsByPack = requirement.reasonsByPack,
                selectedMap = selectedMap,
                isDownloading = isDownloading,
                isVerifying = isVerifying,
                isPaused = isPaused,
                progressFraction = progressFraction,
                progressMessage = progressMessage,
                downloadButtonLabel = downloadButtonLabel,
                onTogglePack = { id, checked ->
                    if (id in eligibleIds && !isDownloading) selectedMap[id] = checked
                },
                onCloseOrCancel = cancelAndDismiss,
                onContinueWithAvailable = {
                    if (!isVerifying) {
                        downloadJob?.cancel()
                        activePackId?.let { downloadManager.cancel(it) }
                        pendingStore.clear(pendingOperation?.operationId)
                        dlg.dismiss()
                        onContinueWithAvailable(requirement.missingPacks)
                    }
                },
                onPauseResume = {
                    val pid = activePackId ?: return@OcrPackRequiredContent
                    if (!isPaused) {
                        isPaused = true
                        downloadManager.pause(pid)
                        progressMessage = "Paused — partial download saved."
                    } else {
                        isPaused = false
                        val targets = selectedMap.filterValues { it }.keys.toList()
                        startBatchDownload(targets, completedThisDialog, dlg)
                    }
                },
                onDownloadContinue = {
                    val targets = selectedMap.filterValues { it }.keys.toList()
                    if (targets.isEmpty()) return@OcrPackRequiredContent
                    isPaused = false
                    pendingOperation?.let { op ->
                        pendingStore.save(op.copy(requestedPackIds = targets.toSet(), resumeAfterInstall = true))
                    }
                    startBatchDownload(targets, completedThisDialog, dlg)
                },
            )
        }

        dlg = MaterialAlertDialogBuilder(activity)
            .setView(composeView)
            .setCancelable(false)
            .create()
        dialog = dlg

        dlg.onBackPressedDispatcher.addCallback(dlg, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isVerifying) return // Wait for SHA-256 verification to finish atomically
                cancelAndDismiss()
            }
        })

        dlg.show()
        return dlg
    }

    private fun startBatchDownload(
        packsToInstall: List<OcrPackId>,
        installed: MutableSet<OcrPackId>,
        dlg: AlertDialog,
    ) {
        val remaining = packsToInstall.filterNot { it in installed }
        if (remaining.isEmpty()) return
        isDownloading = true
        isVerifying = false
        progressFraction = 0f
        progressMessage = "Starting download…"

        downloadJob?.cancel()
        downloadJob = scope.launch {
            for ((idx, packId) in remaining.withIndex()) {
                activePackId = packId
                val manifest = OcrPackRegistry.manifestFor(packId)
                val res = downloadManager.downloadPack(packId) { st ->
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        val verifying = st.state == OcrPackState.VERIFYING
                        isVerifying = verifying
                        val frac = if (st.totalBytes > 0L) {
                            (st.bytesDownloaded.toFloat() / st.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        if (!verifying) progressFraction = frac
                        val pct = (frac * 100f).toInt()
                        progressMessage = when (st.state) {
                            OcrPackState.DOWNLOADING -> "(${idx + 1}/${remaining.size}) ${manifest.displayName}: $pct%"
                            OcrPackState.VERIFYING -> "Verifying SHA-256 for ${manifest.displayName}…"
                            OcrPackState.PAUSED -> "Paused — partial download saved."
                            OcrPackState.INSTALLED -> "Installed ${manifest.displayName}"
                            else -> st.errorMessage ?: st.state.name
                        }
                    }
                }
                if (res is OcrPackOperationResult.Success) {
                    installed += packId
                } else {
                    isVerifying = false
                    val errText = when (res) {
                        is OcrPackOperationResult.InsufficientStorage ->
                            "Insufficient storage (${res.requiredBytes / (1024 * 1024)} MB needed, ${res.availableBytes / (1024 * 1024)} MB free)."

                        is OcrPackOperationResult.InvalidIntegrity -> res.reason
                        is OcrPackOperationResult.BusyInUse -> "Pack is actively in use."
                        is OcrPackOperationResult.Failed -> res.reason
                        is OcrPackOperationResult.Success -> "Installed."
                    }
                    if (!isPaused) {
                        isDownloading = false
                        progressMessage = errText
                        downloadButtonLabel = "Retry download"
                    }
                    return@launch
                }
            }
            activePackId = null
            isVerifying = false
            isDownloading = false
            val declined = requirement.missingPacks - installed
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (dlg.isShowing) dlg.dismiss()
            onDownloadAndResume(installed.toSet(), declined)
        }
    }
}

@Composable
private fun OcrPackRequiredContent(
    contextLines: String,
    disclaimerText: String?,
    selectablePacks: List<OcrPackManifest>,
    eligibleIds: Set<OcrPackId>,
    reasonsByPack: Map<OcrPackId, String>,
    selectedMap: Map<OcrPackId, Boolean>,
    isDownloading: Boolean,
    isVerifying: Boolean,
    isPaused: Boolean,
    progressFraction: Float,
    progressMessage: String?,
    downloadButtonLabel: String,
    onTogglePack: (OcrPackId, Boolean) -> Unit,
    onCloseOrCancel: () -> Unit,
    onContinueWithAvailable: () -> Unit,
    onPauseResume: () -> Unit,
    onDownloadContinue: () -> Unit,
) {
    val selectedBytes = selectablePacks
        .filter { selectedMap[it.packId] == true }
        .sumOf { it.exactBytesTotal }
    val selectedCount = selectablePacks.count { selectedMap[it.packId] == true }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Additional OCR Pack Required",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onCloseOrCancel,
                    enabled = !isVerifying,
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (contextLines.isNotBlank()) {
                Text(
                    text = contextLines,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (disclaimerText != null) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = disclaimerText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                selectablePacks.forEachIndexed { index, manifest ->
                    val eligible = manifest.packId in eligibleIds
                    val checked = selectedMap[manifest.packId] == true
                    val elig = OcrPackRegistry.checkDownloadEligibility(manifest.packId)
                    val supporting = buildString {
                        reasonsByPack[manifest.packId]?.let { append(it) }
                        if (elig is OcrPackDownloadEligibility.Unavailable) {
                            if (isNotEmpty()) append("\n")
                            append("Unavailable: ${elig.reason}")
                        } else if (manifest.supportedScripts.isNotEmpty() && manifest.packId != OcrPackId.DOC_INTELLIGENCE) {
                            if (isNotEmpty()) append("\n")
                            append("Scripts: ${manifest.supportedScripts.joinToString(", ")}")
                        } else if (manifest.packId == OcrPackId.DOC_INTELLIGENCE) {
                            if (isNotEmpty()) append("\n")
                            append("Capabilities: ${manifest.capabilities.joinToString(" • ")}")
                        }
                    }.trim()

                    SegmentedListItem(
                        checked = checked,
                        onCheckedChange = { onTogglePack(manifest.packId, it) },
                        enabled = eligible && !isDownloading,
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = selectablePacks.size),
                        colors = ListItemDefaults.segmentedColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        supportingContent = if (supporting.isNotBlank()) {
                            { Text(supporting, style = MaterialTheme.typography.bodySmall) }
                        } else {
                            null
                        },
                        trailingContent = {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                                enabled = eligible && !isDownloading,
                            )
                        },
                    ) {
                        Text(
                            text = "${manifest.displayName} (${formatMb(manifest.exactBytesTotal)})",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                        )
                    }
                }
            }

            Text(
                text = if (eligibleIds.isEmpty()) {
                    "Automatic download unavailable — continue with installed models."
                } else {
                    "Selected download size: ${formatMb(selectedBytes)} ($selectedCount pack${if (selectedCount == 1) "" else "s"})"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            AnimatedVisibility(visible = isDownloading || isVerifying || progressMessage != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isVerifying) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            LoadingIndicator(modifier = Modifier.size(28.dp))
                            Text(
                                text = progressMessage ?: "Verifying SHA-256…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    } else if (isDownloading) {
                        LinearWavyProgressIndicator(
                            progress = { progressFraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        progressMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    } else if (progressMessage != null) {
                        Text(
                            text = progressMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }

            Spacer(Modifier.height(2.dp))

            Button(
                onClick = onDownloadContinue,
                enabled = selectedCount > 0 && !isDownloading,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(downloadButtonLabel)
            }

            if (isDownloading) {
                FilledTonalButton(
                    onClick = onPauseResume,
                    enabled = !isVerifying,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = if (isPaused) "Resume download" else "Pause download" },
                ) {
                    Text(if (isPaused) "Resume" else "Pause")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onCloseOrCancel,
                    enabled = !isVerifying,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Cancel")
                }
                Spacer(Modifier.width(4.dp))
                FilledTonalButton(
                    onClick = onContinueWithAvailable,
                    enabled = !isVerifying,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .weight(1.4f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Use available")
                }
            }
        }
    }
}

private fun formatMb(bytes: Long): String =
    String.format(Locale.US, "%.2f MB", bytes.toDouble() / 1_000_000.0)
