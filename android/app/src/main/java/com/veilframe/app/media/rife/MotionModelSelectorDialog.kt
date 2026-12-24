package com.veilframe.app.media.rife

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import androidx.core.graphics.drawable.toDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.ui.compose.motion.MotionModelRowUi
import com.veilframe.app.ui.compose.motion.MotionModelSelectorSheet
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * M3 Expressive Compose Model Selector & Manager for Motion Lab RIFE models.
 */
class MotionModelSelectorDialog(
    private val activity: Activity,
    private val coroutineScope: CoroutineScope,
    private val rifeManager: RifeModelManager,
    private val onModelSelected: (RifeModelSpec) -> Unit,
) {
    private var dialog: Dialog? = null
    private var downloadJob: Job? = null
    private var downloadingModelId by mutableStateOf<String?>(null)
    private var progressPercent by mutableIntStateOf(0)
    private var progressIndeterminate by mutableStateOf(true)
    private var progressMessage by mutableStateOf("")
    private var refreshTick by mutableIntStateOf(0)

    fun show() {
        val hwText = if (RifeNcnnNative.isEmulator()) {
            "CPU Mode (Android Emulator Detected)"
        } else {
            val gpu = RifeNcnnNative.getGpuDeviceName()
            if (gpu.isNotBlank() && gpu != "Vulkan GPU") {
                "Vulkan GPU Accelerated • $gpu"
            } else {
                "Vulkan GPU Accelerated • Cross-Platform Compute"
            }
        }

        val dlg = ComponentDialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setOnDismissListener {
                downloadJob?.cancel()
                downloadingModelId = null
            }
        }
        dialog = dlg

        val composeView = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val ignored = refreshTick
                val totalBytes = rifeManager.getTotalStorageUsedBytes()
                val totalMb = String.format(Locale.US, "%.1f", totalBytes / (1024.0 * 1024.0))
                val active = rifeManager.getSelectedModel()
                val activeStatus = if (rifeManager.isModelDownloaded(active)) {
                    "Active: ${active.displayName}"
                } else {
                    "No active model downloaded"
                }
                val rows = RifeModelRegistry.ALL_MODELS.map { spec ->
                    val isDl = downloadingModelId == spec.id
                    MotionModelRowUi(
                        spec = spec,
                        isDownloaded = rifeManager.isModelDownloaded(spec),
                        isSelected = active.id == spec.id,
                        isDownloading = isDl,
                        progressPercent = if (isDl) progressPercent else 0,
                        progressIndeterminate = isDl && progressIndeterminate,
                        progressMessage = if (isDl) progressMessage else "",
                    )
                }
                VeilFrameExpressiveTheme(context = activity) {
                    MotionModelSelectorSheet(
                        hardwareSubtitle = hwText,
                        storageSummary = "Installed Models: $totalMb MB used",
                        activeModelInfo = activeStatus,
                        rows = rows,
                        anyDownloading = downloadingModelId != null,
                        onSelect = { spec ->
                            rifeManager.setSelectedModel(spec)
                            refreshTick++
                            onModelSelected(spec)
                            dlg.dismiss()
                        },
                        onDownload = { spec ->
                            startDownload(spec) {
                                refreshTick++
                                onModelSelected(spec)
                            }
                        },
                        onDelete = { spec -> confirmDelete(spec) },
                        onDismiss = { dlg.dismiss() },
                    )
                }
            }
        }

        attachVeilFrameDialogOwners(dlg, activity)
        dlg.setContentView(composeView)
        dlg.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // ModalBottomSheet supplies its own Compose scrim; avoid stacking a window dim behind it.
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dlg.show()
    }

    private fun startDownload(spec: RifeModelSpec, onSuccess: () -> Unit) {
        if (downloadJob?.isActive == true) {
            Toast.makeText(activity, "A download is already in progress", Toast.LENGTH_SHORT).show()
            return
        }
        downloadingModelId = spec.id
        progressPercent = 0
        progressIndeterminate = true
        progressMessage = "Connecting to download server…"

        downloadJob = coroutineScope.launch(Dispatchers.IO) {
            val result = rifeManager.downloadModel(spec, forceRedownload = true) { pct, msg ->
                coroutineScope.launch(Dispatchers.Main) {
                    if (dialog?.isShowing == true && downloadingModelId == spec.id) {
                        progressIndeterminate = false
                        progressPercent = pct
                        progressMessage = msg
                    }
                }
            }
            withContext(Dispatchers.Main) {
                downloadingModelId = null
                if (result.isSuccess) {
                    Toast.makeText(activity, "${spec.displayName} downloaded & activated!", Toast.LENGTH_SHORT).show()
                    rifeManager.setSelectedModel(spec)
                    refreshTick++
                    onSuccess()
                } else {
                    val err = result.exceptionOrNull()?.message ?: "Download failed"
                    Toast.makeText(activity, "Download failed: $err", Toast.LENGTH_LONG).show()
                    refreshTick++
                }
            }
        }
    }

    private fun confirmDelete(spec: RifeModelSpec) {
        val isSelected = rifeManager.getSelectedModel().id == spec.id
        val confirmMsg = if (isSelected) {
            "Delete ${spec.displayName} (${spec.sizeFormatted})? This is currently your active model. You can redownload it anytime."
        } else {
            "Remove downloaded weights for ${spec.displayName} (${spec.sizeFormatted})? You can redownload them anytime."
        }
        showVfConfirmDialog(
            activity = activity,
            title = "Delete model?",
            message = confirmMsg,
            confirmLabel = "Delete ${spec.sizeFormatted}",
            isDestructive = true,
            onConfirm = {
                rifeManager.deleteModel(spec)
                Toast.makeText(activity, "Deleted ${spec.displayName}", Toast.LENGTH_SHORT).show()
                onModelSelected(rifeManager.getSelectedModel())
                refreshTick++
            },
        )
    }
}
