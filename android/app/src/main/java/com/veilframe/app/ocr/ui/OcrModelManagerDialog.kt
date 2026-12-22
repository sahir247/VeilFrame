@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ocr.ui

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.ocr.packs.OcrPackDownloadManager
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackManifest
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrPackState
import com.veilframe.app.ui.compose.theme.createVeilFrameComposeView
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings -> Document Intelligence Models manager built with Compose + M3 Expressive (`1.5.0-beta02`).
 *
 * Displays Built-in Latin OCR, World & Indian Language Pack, Advanced Document Intelligence Pack,
 * and future extensible slots (honestly marked "PLANNED"). Every visible action executes real work.
 */
class OcrModelManagerDialog(
    private val activity: AppCompatActivity,
    private val scope: LifecycleCoroutineScope,
    private val repository: OcrPackRepository,
    private val downloadManager: OcrPackDownloadManager,
) {
    private val jobs = HashMap<OcrPackId, Job>()
    private var refreshTick by mutableIntStateOf(0)
    private val verifyingMap = mutableStateMapOf<OcrPackId, Boolean>()
    private val progressMap = mutableStateMapOf<OcrPackId, Float>()

    fun show(): AlertDialog {
        lateinit var dlg: AlertDialog
        val composeView = createVeilFrameComposeView(activity) {
            // Reading refreshTick triggers clean state recomposition after repository mutations.
            @Suppress("UNUSED_VARIABLE")
            val tick = refreshTick
            val breakdown = repository.getStorageBreakdown()
            OcrModelManagerContent(
                totalInstalledBytes = breakdown.totalInstalledBytes,
                stagingBytes = breakdown.stagingBytes,
                packs = OcrPackRegistry.ALL_PACKS,
                installedBytesFor = { breakdown.bytesByPack[it] ?: 0L },
                statusFor = { downloadManager.statusOf(it) },
                isVerifying = { verifyingMap[it] == true },
                liveProgress = { progressMap[it] },
                onClose = { dlg.dismiss() },
                onPause = { id ->
                    downloadManager.pause(id)
                    refreshTick++
                },
                onCancel = { id ->
                    jobs.remove(id)?.cancel()
                    downloadManager.cancel(id)
                    progressMap.remove(id)
                    verifyingMap.remove(id)
                    refreshTick++
                },
                onDownloadOrResume = { id -> startDownload(id) },
                onVerify = { manifest -> verifyPack(manifest) },
                onRemove = { manifest -> removePack(manifest) },
            )
        }

        dlg = MaterialAlertDialogBuilder(activity)
            .setView(composeView)
            .create()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.setOnDismissListener {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
        }
        dlg.show()
        return dlg
    }

    private fun startDownload(packId: OcrPackId) {
        progressMap[packId] = 0f
        verifyingMap[packId] = false
        jobs[packId]?.cancel()
        jobs[packId] = scope.launch {
            val res = downloadManager.downloadPack(packId) { st ->
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    verifyingMap[packId] = st.state == OcrPackState.VERIFYING
                    if (st.totalBytes > 0L) {
                        progressMap[packId] =
                            (st.bytesDownloaded.toFloat() / st.totalBytes.toFloat()).coerceIn(0f, 1f)
                    }
                    refreshTick++
                }
            }
            verifyingMap[packId] = false
            progressMap.remove(packId)
            val msg = when (res) {
                is OcrPackOperationResult.Success -> "Installed ${OcrPackRegistry.manifestFor(packId).displayName}"
                is OcrPackOperationResult.BusyInUse -> "Pack is actively in use by OCR."
                is OcrPackOperationResult.InsufficientStorage -> "Insufficient storage space."
                is OcrPackOperationResult.InvalidIntegrity -> res.reason
                is OcrPackOperationResult.Failed -> res.reason
            }
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
            refreshTick++
        }
    }

    private fun verifyPack(manifest: OcrPackManifest) {
        verifyingMap[manifest.packId] = true
        scope.launch {
            val st = withContext(Dispatchers.IO) { repository.inspectPackState(manifest.packId, verifyHashes = true) }
            verifyingMap[manifest.packId] = false
            Toast.makeText(activity, "${manifest.displayName}: ${st.name.replace('_', ' ')}", Toast.LENGTH_SHORT).show()
            refreshTick++
        }
    }

    private fun removePack(manifest: OcrPackManifest) {
        scope.launch {
            val res = withContext(Dispatchers.IO) { repository.deletePack(manifest.packId) }
            val msg = when (res) {
                is OcrPackOperationResult.Success -> "Removed ${manifest.displayName}"
                is OcrPackOperationResult.BusyInUse -> "Cannot remove while OCR is actively using this pack."
                is OcrPackOperationResult.Failed -> res.reason
                else -> "Unable to remove pack"
            }
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
            refreshTick++
        }
    }
}

@Composable
private fun OcrModelManagerContent(
    totalInstalledBytes: Long,
    stagingBytes: Long,
    packs: List<OcrPackManifest>,
    installedBytesFor: (OcrPackId) -> Long,
    statusFor: (OcrPackId) -> com.veilframe.app.ocr.packs.OcrPackTransferStatus,
    isVerifying: (OcrPackId) -> Boolean,
    liveProgress: (OcrPackId) -> Float?,
    onClose: () -> Unit,
    onPause: (OcrPackId) -> Unit,
    onCancel: (OcrPackId) -> Unit,
    onDownloadOrResume: (OcrPackId) -> Unit,
    onVerify: (OcrPackManifest) -> Unit,
    onRemove: (OcrPackManifest) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Document Intelligence Models",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Installed: ${formatBytes(totalInstalledBytes)} • Staging: ${formatBytes(stagingBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onClose, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                packs.forEachIndexed { index, manifest ->
                    val status = statusFor(manifest.packId)
                    val state = status.state
                    val installedBytes = installedBytesFor(manifest.packId)
                    val verifying = isVerifying(manifest.packId) || state == OcrPackState.VERIFYING
                    val progress = liveProgress(manifest.packId) ?: if (status.totalBytes > 0L) {
                        (status.bytesDownloaded.toFloat() / status.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val badgeText = if (manifest.isFuturePack) "PLANNED" else state.name.replace('_', ' ')
                    val badgeColor = when {
                        manifest.isFuturePack -> MaterialTheme.colorScheme.onSurfaceVariant
                        state == OcrPackState.INSTALLED -> MaterialTheme.colorScheme.primary
                        state == OcrPackState.CORRUPTED || state == OcrPackState.FAILED || state == OcrPackState.INCOMPATIBLE ->
                            MaterialTheme.colorScheme.error
                        state == OcrPackState.DOWNLOADING || verifying -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val meta = buildString {
                        append("v${manifest.version} • ${formatBytes(manifest.exactBytesTotal)}")
                        if (installedBytes > 0L) append(" • Installed ${formatBytes(installedBytes)}")
                        append("\n").append(manifest.description)
                        if (manifest.supportedScripts.isNotEmpty()) {
                            append("\nScripts: ").append(manifest.supportedScripts.joinToString(", "))
                        }
                        if (!manifest.licenseDistributionCleared && !manifest.isFuturePack) {
                            append("\nDistribution: pending license clearance.")
                        }
                        if (status.errorMessage != null) {
                            append("\nLast error: ").append(status.errorMessage)
                        }
                    }

                    SegmentedListItem(
                        onClick = {
                            if (!manifest.isFuturePack && !verifying && state != OcrPackState.DOWNLOADING) {
                                onVerify(manifest)
                            }
                        },
                        enabled = !manifest.isFuturePack,
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = packs.size),
                        colors = ListItemDefaults.segmentedColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        supportingContent = {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(meta, style = MaterialTheme.typography.bodySmall)
                                if (verifying) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        LoadingIndicator(modifier = Modifier.size(20.dp))
                                        Text("Verifying SHA-256…", style = MaterialTheme.typography.labelSmall)
                                    }
                                } else if (state == OcrPackState.DOWNLOADING) {
                                    LinearWavyProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (!manifest.isFuturePack && !verifying) {
                                    PackActionRow(
                                        manifest = manifest,
                                        state = state,
                                        onPause = { onPause(manifest.packId) },
                                        onCancel = { onCancel(manifest.packId) },
                                        onDownloadOrResume = { onDownloadOrResume(manifest.packId) },
                                        onVerify = { onVerify(manifest) },
                                        onRemove = { onRemove(manifest) },
                                    )
                                }
                            }
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = manifest.displayName,
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmallEmphasized,
                                color = badgeColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PackActionRow(
    manifest: OcrPackManifest,
    state: OcrPackState,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onDownloadOrResume: () -> Unit,
    onVerify: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        when (state) {
            OcrPackState.DOWNLOADING -> {
                TextButton(onClick = onPause, shapes = ButtonDefaults.shapes()) { Text("Pause") }
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = onCancel,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Cancel") }
            }
            OcrPackState.PAUSED -> {
                FilledTonalButton(onClick = onDownloadOrResume, shapes = ButtonDefaults.shapes()) { Text("Resume") }
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = onCancel,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Cancel") }
            }
            OcrPackState.INSTALLED -> {
                TextButton(onClick = onVerify, shapes = ButtonDefaults.shapes()) { Text("Verify") }
                if (manifest.isOptional) {
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        onClick = onRemove,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Remove") }
                }
            }
            OcrPackState.CORRUPTED, OcrPackState.INCOMPATIBLE, OcrPackState.FAILED -> {
                FilledTonalButton(onClick = onDownloadOrResume, shapes = ButtonDefaults.shapes()) { Text("Retry") }
                if (manifest.isOptional) {
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        onClick = onRemove,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Remove") }
                }
            }
            OcrPackState.UPDATE_AVAILABLE -> {
                Button(onClick = onDownloadOrResume, shapes = ButtonDefaults.shapes()) { Text("Update") }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onVerify, shapes = ButtonDefaults.shapes()) { Text("Verify") }
                if (manifest.isOptional) {
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        onClick = onRemove,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Remove") }
                }
            }
            OcrPackState.NOT_INSTALLED -> {
                if (manifest.artifacts.all { it.downloadUrl.isNotBlank() } && manifest.licenseDistributionCleared) {
                    Button(
                        onClick = onDownloadOrResume,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Text("Download (${formatBytes(manifest.exactBytesTotal)})")
                    }
                } else {
                    TextButton(onClick = onVerify, shapes = ButtonDefaults.shapes()) { Text("Check local") }
                }
            }
            OcrPackState.VERIFYING -> Unit
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    return if (bytes >= 1_000_000L) {
        String.format(Locale.US, "%.2f MB", bytes.toDouble() / 1_000_000.0)
    } else {
        String.format(Locale.US, "%.1f KB", bytes.toDouble() / 1_000.0)
    }
}
