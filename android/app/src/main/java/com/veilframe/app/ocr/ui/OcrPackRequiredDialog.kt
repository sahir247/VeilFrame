package com.veilframe.app.ocr.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.databinding.DialogOcrPackRequiredBinding
import com.veilframe.app.ocr.packs.OcrPackDownloadEligibility
import com.veilframe.app.ocr.packs.OcrPackDownloadManager
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRequirement
import com.veilframe.app.ocr.packs.OcrPackState
import com.veilframe.app.ocr.packs.OcrPendingOperation
import com.veilframe.app.ocr.packs.OcrPendingOperationStore
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Combined, context-aware Material 3 download consent dialog for missing OCRia packs.
 *
 * - Supports Light, Dark, and AMOLED themes via Material theme attributes.
 * - Combines multiple missing packs into ONE dialog with individual checkboxes + live total.
 * - Persists [OcrPendingOperation] via [OcrPendingOperationStore] so activity recreation or
 *   process death can resume cleanly without restarting completed pages.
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
    private var isPaused = false

    fun show(): AlertDialog {
        val binding = DialogOcrPackRequiredBinding.inflate(LayoutInflater.from(activity))
        val selectablePacks = requirement.missingPacks
            .map { OcrPackRegistry.manifestFor(it) }
            .filter { it.validatedForProduction && !it.isFuturePack }
        val eligiblePacks = selectablePacks.filter {
            OcrPackRegistry.checkDownloadEligibility(it.packId) is OcrPackDownloadEligibility.Eligible
        }
        val unavailableReasons = selectablePacks.mapNotNull { m ->
            val e = OcrPackRegistry.checkDownloadEligibility(m.packId)
            if (e is OcrPackDownloadEligibility.Unavailable) "${m.displayName}: ${e.reason}" else null
        }

        val selected = LinkedHashSet(eligiblePacks.map { it.packId })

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
        binding.tvOcrReqContext.text = contextLines

        if (requirement.chartDisclaimer != null) {
            binding.tvOcrReqDisclaimer.text = requirement.chartDisclaimer
            binding.tvOcrReqDisclaimer.visibility = View.VISIBLE
        }

        val onSurface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar =
            MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant)

        fun updateTotal() {
            val total = selected.sumOf { OcrPackRegistry.manifestFor(it).exactBytesTotal }
            binding.tvOcrReqTotalSize.text = if (eligiblePacks.isEmpty()) {
                "Automatic download unavailable — continue with installed models."
            } else {
                "Selected download size: ${formatMb(total)} (${selected.size} pack${if (selected.size == 1) "" else "s"})"
            }
            binding.btnOcrReqDownloadContinue.isEnabled = selected.isNotEmpty()
        }

        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val checkBoxes = LinkedHashMap<OcrPackId, MaterialCheckBox>()
        for (manifest in selectablePacks) {
            val elig = OcrPackRegistry.checkDownloadEligibility(manifest.packId)
            val isEligible = elig is OcrPackDownloadEligibility.Eligible
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val cb = MaterialCheckBox(activity).apply {
                text = "${manifest.displayName} (${formatMb(manifest.exactBytesTotal)})"
                isChecked = isEligible
                isEnabled = isEligible
                if (isEligible) setTextColor(onSurface)
                setOnCheckedChangeListener { _, checked ->
                    if (checked && isEligible) selected += manifest.packId else selected -= manifest.packId
                    updateTotal()
                }
            }
            val reason = TextView(activity).apply {
                text = buildString {
                    requirement.reasonsByPack[manifest.packId]?.let { append(it) }
                    if (elig is OcrPackDownloadEligibility.Unavailable) {
                        append("\nUnavailable: ${elig.reason}")
                    } else if (manifest.supportedScripts.isNotEmpty() && manifest.packId == OcrPackId.LANG_WORLD) {
                        append("\nScripts: ${manifest.supportedScripts.joinToString(", ")}")
                    } else if (manifest.packId == OcrPackId.DOC_INTELLIGENCE) {
                        append("\nCapabilities: ${manifest.capabilities.joinToString(" • ")}")
                    }
                }.trim()
                setTextColor(onSurfaceVar)
                textSize = 12f
                setPadding(cb.paddingLeft + dp(28), 0, 0, 0)
            }
            row.addView(cb)
            row.addView(reason)
            binding.containerOcrReqPacks.addView(row)
            checkBoxes[manifest.packId] = cb
        }
        if (unavailableReasons.isNotEmpty()) {
            val joined = unavailableReasons.joinToString("\n")
            binding.tvOcrReqDisclaimer.text = if (requirement.chartDisclaimer != null) {
                "${requirement.chartDisclaimer}\n$joined"
            } else joined
            binding.tvOcrReqDisclaimer.visibility = View.VISIBLE
        }
        updateTotal()

        val dlg = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .setCancelable(false)
            .create()
        dialog = dlg
        val completedThisDialog = LinkedHashSet<OcrPackId>()

        dlg.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                if (binding.progressOcrReq.isIndeterminate && binding.progressOcrReq.visibility == View.VISIBLE) {
                    return@setOnKeyListener true // Wait for SHA-256 verification to finish atomically
                }
                downloadJob?.cancel()
                activePackId?.let { downloadManager.cancel(it) }
                dlg.dismiss()
                onCancel()
                true
            } else {
                false
            }
        }

        binding.btnOcrReqClose.setOnClickListener {
            downloadJob?.cancel()
            activePackId?.let { downloadManager.cancel(it) }
            dlg.dismiss()
            onCancel()
        }
        binding.btnOcrReqCancel.setOnClickListener {
            downloadJob?.cancel()
            activePackId?.let { downloadManager.cancel(it) }
            dlg.dismiss()
            onCancel()
        }
        binding.btnOcrReqContinueAvailable.setOnClickListener {
            downloadJob?.cancel()
            activePackId?.let { downloadManager.cancel(it) }
            val declined = requirement.missingPacks
            pendingStore.clear(pendingOperation?.operationId)
            dlg.dismiss()
            onContinueWithAvailable(declined)
        }
        binding.btnOcrReqPauseResume.setOnClickListener {
            val pid = activePackId ?: return@setOnClickListener
            if (!isPaused) {
                isPaused = true
                downloadManager.pause(pid)
                binding.btnOcrReqPauseResume.text = "Resume"
                binding.tvOcrReqProgressText.text = "Paused — partial download saved."
            } else {
                isPaused = false
                binding.btnOcrReqPauseResume.text = "Pause"
                startBatchDownload(binding, selected.toList(), completedThisDialog, checkBoxes, dlg)
            }
        }
        binding.btnOcrReqDownloadContinue.setOnClickListener {
            if (selected.isEmpty()) return@setOnClickListener
            isPaused = false
            binding.btnOcrReqPauseResume.text = "Pause"
            pendingOperation?.let { op ->
                pendingStore.save(op.copy(requestedPackIds = selected.toSet(), resumeAfterInstall = true))
            }
            startBatchDownload(binding, selected.toList(), completedThisDialog, checkBoxes, dlg)
        }

        dlg.show()
        return dlg
    }

    private fun startBatchDownload(
        binding: DialogOcrPackRequiredBinding,
        packsToInstall: List<OcrPackId>,
        installed: MutableSet<OcrPackId>,
        checkBoxes: Map<OcrPackId, MaterialCheckBox>,
        dlg: AlertDialog,
    ) {
        val remaining = packsToInstall.filterNot { it in installed }
        checkBoxes.values.forEach { it.isEnabled = false }
        binding.btnOcrReqDownloadContinue.isEnabled = false
        binding.btnOcrReqPauseResume.visibility = View.VISIBLE
        binding.progressOcrReq.visibility = View.VISIBLE
        binding.progressOcrReq.isIndeterminate = false
        binding.tvOcrReqProgressText.visibility = View.VISIBLE

        downloadJob?.cancel()
        downloadJob = scope.launch {
            for ((idx, packId) in remaining.withIndex()) {
                activePackId = packId
                val manifest = OcrPackRegistry.manifestFor(packId)
                val res = downloadManager.downloadPack(packId) { st ->
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        val pct = if (st.totalBytes > 0L) {
                            ((st.bytesDownloaded * 100L) / st.totalBytes).toInt().coerceIn(0, 100)
                        } else 0
                        val verifying = st.state == OcrPackState.VERIFYING
                        binding.progressOcrReq.isIndeterminate = verifying
                        binding.btnOcrReqCancel.isEnabled = !verifying
                        binding.btnOcrReqContinueAvailable.isEnabled = !verifying
                        binding.btnOcrReqClose.isEnabled = !verifying
                        if (!verifying) {
                            binding.progressOcrReq.setProgressCompat(pct, true)
                        }
                        binding.tvOcrReqProgressText.text = when (st.state) {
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
                    binding.progressOcrReq.isIndeterminate = false
                    binding.btnOcrReqCancel.isEnabled = true
                    binding.btnOcrReqContinueAvailable.isEnabled = true
                    binding.btnOcrReqClose.isEnabled = true
                    val errText = when (res) {
                        is OcrPackOperationResult.InsufficientStorage ->
                            "Insufficient storage (${res.requiredBytes / (1024 * 1024)} MB needed, ${res.availableBytes / (1024 * 1024)} MB free)."

                        is OcrPackOperationResult.InvalidIntegrity -> res.reason
                        is OcrPackOperationResult.BusyInUse -> "Pack is actively in use."
                        is OcrPackOperationResult.Failed -> res.reason
                        is OcrPackOperationResult.Success -> "Installed."
                    }
                    if (!isPaused) {
                        binding.tvOcrReqProgressText.text = errText
                        binding.btnOcrReqDownloadContinue.isEnabled = true
                        binding.btnOcrReqDownloadContinue.text = "Retry download"
                        binding.btnOcrReqPauseResume.visibility = View.GONE
                        checkBoxes.values.forEach { it.isEnabled = true }
                    }
                    return@launch
                }
            }
            activePackId = null
            binding.progressOcrReq.isIndeterminate = false
            binding.btnOcrReqCancel.isEnabled = true
            binding.btnOcrReqContinueAvailable.isEnabled = true
            binding.btnOcrReqClose.isEnabled = true
            val declined = requirement.missingPacks - installed
            if (activity.isFinishing || activity.isDestroyed) return@launch
            // Keep pendingOperation persisted until the caller's resumed extraction completes cleanly.
            if (dlg.isShowing) dlg.dismiss()
            onDownloadAndResume(installed.toSet(), declined)
        }
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.US, "%.2f MB", bytes.toDouble() / 1_000_000.0)
}
