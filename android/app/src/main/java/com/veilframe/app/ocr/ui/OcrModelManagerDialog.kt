package com.veilframe.app.ocr.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.veilframe.app.R
import com.veilframe.app.databinding.DialogOcrModelManagerBinding
import com.veilframe.app.ocr.packs.OcrPackDownloadManager
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackManifest
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrPackState
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings -> Document Intelligence Models manager.
 *
 * Displays Built-in Latin OCR, World & Indian Language Pack, Advanced Document Intelligence Pack,
 * and future extensible slots (honestly marked "Planned — disabled until validated").
 * Zero inactive or misleading buttons: every visible action executes real repository/downloader work.
 */
class OcrModelManagerDialog(
    private val activity: AppCompatActivity,
    private val scope: LifecycleCoroutineScope,
    private val repository: OcrPackRepository,
    private val downloadManager: OcrPackDownloadManager,
) {
    private val jobs = HashMap<OcrPackId, Job>()

    fun show(): AlertDialog {
        val binding = DialogOcrModelManagerBinding.inflate(LayoutInflater.from(activity))
        val dlg = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .create()

        binding.btnOcrMgrClose.setOnClickListener { dlg.dismiss() }

        fun rebuild() {
            if (activity.isFinishing || activity.isDestroyed) return
            val breakdown = repository.getStorageBreakdown()
            binding.tvOcrMgrStorageTotal.text =
                "Installed model storage: ${formatBytes(breakdown.totalInstalledBytes)} (Staging: ${
                    formatBytes(
                        breakdown.stagingBytes
                    )
                })"
            binding.containerOcrMgrPacks.removeAllViews()
            for (manifest in OcrPackRegistry.ALL_PACKS) {
                binding.containerOcrMgrPacks.addView(buildPackCard(manifest) { rebuild() })
            }
        }

        rebuild()
        dlg.setOnDismissListener {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
        }
        dlg.show()
        return dlg
    }

    private fun buildPackCard(manifest: OcrPackManifest, onChanged: () -> Unit): View {
        val status = downloadManager.statusOf(manifest.packId)
        val state = status.state
        val installedBytes = repository.getStorageBreakdown().bytesByPack[manifest.packId] ?: 0L

        val surfaceLow = MaterialColors.getColor(
            activity,
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            activity.getColor(R.color.vf_container_low)
        )
        val onSurface = MaterialColors.getColor(
            activity,
            com.google.android.material.R.attr.colorOnSurface,
            activity.getColor(R.color.vf_text_primary)
        )
        val onSurfaceVar = MaterialColors.getColor(
            activity,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            activity.getColor(R.color.vf_text_secondary)
        )
        val primary = MaterialColors.getColor(
            activity,
            androidx.appcompat.R.attr.colorPrimary,
            activity.getColor(R.color.vf_primary)
        )

        val card = MaterialCardView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
            radius = dp(16).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(surfaceLow)
            strokeWidth = 0
        }

        val inner = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(12))
        }

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val title = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = manifest.displayName
            setTextColor(onSurface)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val badge = TextView(activity).apply {
            text = if (manifest.isFuturePack) "PLANNED" else state.name.replace('_', ' ')
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(
                when {
                    manifest.isFuturePack -> onSurfaceVar
                    state == OcrPackState.INSTALLED -> activity.getColor(R.color.vf_accent_green)
                    state == OcrPackState.CORRUPTED || state == OcrPackState.FAILED || state == OcrPackState.INCOMPATIBLE ->
                        activity.getColor(R.color.vf_accent_red)

                    state == OcrPackState.DOWNLOADING || state == OcrPackState.VERIFYING -> primary
                    else -> onSurfaceVar
                },
            )
        }
        topRow.addView(title)
        topRow.addView(badge)
        inner.addView(topRow)

        val meta = TextView(activity).apply {
            setPadding(0, dp(4), 0, 0)
            textSize = 12f
            setTextColor(onSurfaceVar)
            text = buildString {
                append("Version ${manifest.version} • Download ${formatBytes(manifest.exactBytesTotal)}")
                if (installedBytes > 0L) append(" • Installed ${formatBytes(installedBytes)}")
                append("\n").append(manifest.description)
                if (manifest.supportedScripts.isNotEmpty()) {
                    append("\nScripts: ").append(manifest.supportedScripts.joinToString(", "))
                }
                if (!manifest.licenseDistributionCleared && !manifest.isFuturePack) {
                    append("\nDistribution: pending license clearance (local staging verified).")
                }
                if (status.errorMessage != null) {
                    append("\nLast error: ").append(status.errorMessage)
                }
            }
        }
        inner.addView(meta)

        val progress = LinearProgressIndicator(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            max = 100
            visibility =
                if (state == OcrPackState.DOWNLOADING || state == OcrPackState.VERIFYING) View.VISIBLE else View.GONE
            isIndeterminate = state == OcrPackState.VERIFYING
            if (status.totalBytes > 0L && state == OcrPackState.DOWNLOADING) {
                setProgressCompat(((status.bytesDownloaded * 100L) / status.totalBytes).toInt().coerceIn(0, 100), false)
            }
        }
        inner.addView(progress)

        if (!manifest.isFuturePack) {
            val actions = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.END
                setPadding(0, dp(8), 0, 0)
            }

            fun addAction(label: String, isDanger: Boolean = false, onClick: () -> Unit) {
                val btn = MaterialButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
                    text = label
                    textSize = 12f
                    setTextColor(if (isDanger) activity.getColor(R.color.vf_accent_red) else primary)
                    setOnClickListener { onClick() }
                }
                actions.addView(btn)
            }

            when (state) {
                OcrPackState.DOWNLOADING -> {
                    addAction("Pause") {
                        downloadManager.pause(manifest.packId)
                        onChanged()
                    }
                    addAction("Cancel", isDanger = true) {
                        jobs.remove(manifest.packId)?.cancel()
                        downloadManager.cancel(manifest.packId)
                        onChanged()
                    }
                }

                OcrPackState.PAUSED -> {
                    addAction("Resume") { startDownload(manifest.packId, progress, onChanged) }
                    addAction("Cancel", isDanger = true) {
                        downloadManager.cancel(manifest.packId)
                        onChanged()
                    }
                }

                OcrPackState.INSTALLED -> {
                    addAction("Verify") { verifyPack(manifest, onChanged) }
                    if (manifest.isOptional) {
                        addAction("Remove", isDanger = true) { removePack(manifest, onChanged) }
                    }
                }

                OcrPackState.CORRUPTED, OcrPackState.INCOMPATIBLE, OcrPackState.FAILED -> {
                    addAction("Retry") { startDownload(manifest.packId, progress, onChanged) }
                    if (manifest.isOptional) {
                        addAction("Remove", isDanger = true) { removePack(manifest, onChanged) }
                    }
                }

                OcrPackState.UPDATE_AVAILABLE -> {
                    addAction("Update") { startDownload(manifest.packId, progress, onChanged) }
                    addAction("Verify") { verifyPack(manifest, onChanged) }
                    if (manifest.isOptional) {
                        addAction("Remove", isDanger = true) { removePack(manifest, onChanged) }
                    }
                }

                OcrPackState.NOT_INSTALLED -> {
                    if (manifest.artifacts.all { it.downloadUrl.isNotBlank() } && manifest.licenseDistributionCleared) {
                        addAction("Download (${formatBytes(manifest.exactBytesTotal)})") {
                            startDownload(manifest.packId, progress, onChanged)
                        }
                    } else {
                        // Do NOT render a dead download button when no cleared host exists.
                        addAction("Check local") { verifyPack(manifest, onChanged) }
                    }
                }

                OcrPackState.VERIFYING -> {
                    // Active verification; no conflicting actions allowed.
                }
            }
            if (actions.childCount > 0) inner.addView(actions)
        }

        card.addView(inner)
        return card
    }

    private fun startDownload(packId: OcrPackId, progress: LinearProgressIndicator, onChanged: () -> Unit) {
        progress.visibility = View.VISIBLE
        jobs[packId]?.cancel()
        jobs[packId] = scope.launch {
            val res = downloadManager.downloadPack(packId) { st ->
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (st.state == OcrPackState.VERIFYING) {
                        progress.isIndeterminate = true
                    } else if (st.totalBytes > 0L) {
                        progress.isIndeterminate = false
                        progress.setProgressCompat(
                            ((st.bytesDownloaded * 100L) / st.totalBytes).toInt().coerceIn(0, 100), true
                        )
                    }
                }
            }
            val msg = when (res) {
                is OcrPackOperationResult.Success -> "Installed ${OcrPackRegistry.manifestFor(packId).displayName}"
                is OcrPackOperationResult.BusyInUse -> "Pack is actively in use by OCR."
                is OcrPackOperationResult.InsufficientStorage -> "Insufficient storage space."
                is OcrPackOperationResult.InvalidIntegrity -> res.reason
                is OcrPackOperationResult.Failed -> res.reason
            }
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
            onChanged()
        }
    }

    private fun verifyPack(manifest: OcrPackManifest, onChanged: () -> Unit) {
        scope.launch {
            val st = withContext(Dispatchers.IO) { repository.inspectPackState(manifest.packId, verifyHashes = true) }
            Toast.makeText(activity, "${manifest.displayName}: ${st.name.replace('_', ' ')}", Toast.LENGTH_SHORT).show()
            onChanged()
        }
    }

    private fun removePack(manifest: OcrPackManifest, onChanged: () -> Unit) {
        scope.launch {
            val res = withContext(Dispatchers.IO) { repository.deletePack(manifest.packId) }
            val msg = when (res) {
                is OcrPackOperationResult.Success -> "Removed ${manifest.displayName}"
                is OcrPackOperationResult.BusyInUse -> "Cannot remove while OCR is actively using this pack."
                is OcrPackOperationResult.Failed -> res.reason
                else -> "Unable to remove pack"
            }
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
            onChanged()
        }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        return if (bytes >= 1_000_000L) {
            String.format(Locale.US, "%.2f MB", bytes.toDouble() / 1_000_000.0)
        } else {
            String.format(Locale.US, "%.1f KB", bytes.toDouble() / 1_000.0)
        }
    }
}
