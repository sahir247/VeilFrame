package com.veilframe.app.tools

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.veilframe.app.R
import com.veilframe.app.databinding.*
import com.veilframe.app.logging.ConsoleLogController
import com.veilframe.app.storage.SafStorageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Coordinates single-file mounting and SAF directory indexing for generic tool workspaces
 * (Video Cleaner, Image Cleaner, Folder Scanner, AI Bundle).
 */
class ToolTargetSelectionCoordinator(
    private val context: Context,
    private val binding: ActivityMainBinding,
    private val safStorageManager: SafStorageManager,
    private val toolSessionManager: ToolSessionManager,
    private val toolExecutionController: ToolExecutionController,
    private val consoleLogController: ConsoleLogController,
    private val scope: CoroutineScope
) {
    private var genericTargetIndexJob: Job? = null

    fun cancelIndexing() {
        genericTargetIndexJob?.cancel()
    }

    fun clearSelectedTargetWithCancel() {
        genericTargetIndexJob?.cancel()
        if (toolExecutionController.isExecuting) toolExecutionController.cancelExecution()
        toolSessionManager.clearSelectedTarget(logMessage = true)
    }

    private fun beginGenericTargetSelection(): ToolSessionState {
        genericTargetIndexJob?.cancel()
        if (toolExecutionController.isExecuting) toolExecutionController.cancelExecution()
        // The previous artifact and COMPLETE state belong to the previous selection.
        toolSessionManager.clearSelectedTarget(logMessage = false)
        return toolSessionManager.currentState
    }

    fun handleSingleFileSelected(uri: Uri) {
        val state = beginGenericTargetSelection()
        state.selectedUri = uri
        state.isFolderSelected = false
        state.selectedPathDisplay = safStorageManager.getDisplayName(uri)
        state.targetFileCount = 1
        state.targetTotalBytes = safStorageManager.queryFileSize(uri)

        val ext = state.selectedPathDisplay.substringAfterLast('.', "").lowercase(Locale.ROOT)
        resolveFormatChipIndex(toolSessionManager.currentToolMode, ext)?.let { chipIdx ->
            toolSessionManager.selectChipByIndex(binding.chipGroupFormat, chipIdx)
        }
        state.formatOptionIndex = toolSessionManager.getSelectedFormatIndex()

        toolSessionManager.updateTargetCardUI(state)
        toolSessionManager.updatePrivacySummaryUI()
        toolSessionManager.updatePrimaryActionDock(state)
        consoleLogController.log(
            "[TARGET] Mounted file: ${state.selectedPathDisplay} (${safStorageManager.formatBytes(state.targetTotalBytes)})"
        )
    }

    @SuppressLint("SetTextI18n")
    fun handleFolderSelected(uri: Uri) {
        val state = beginGenericTargetSelection()
        state.selectedUri = uri
        state.isFolderSelected = true
        state.selectedPathDisplay = safStorageManager.getDisplayName(uri)

        val mode = toolSessionManager.currentToolMode
        if (mode == ToolMode.VIDEO_CLEANER || mode == ToolMode.IMAGE_CLEANER) {
            toolSessionManager.selectChipByIndex(binding.chipGroupFormat, 0)
            state.formatOptionIndex = 0
        }

        toolSessionManager.updateTargetCardUI(state)
        binding.tvTargetDetails.text = "Indexing directory contents..."
        binding.tvTargetDetails.setTextColor(context.getColor(R.color.vf_accent_amber))

        val owner = ToolTargetOwner(state)
        genericTargetIndexJob = scope.launch(Dispatchers.IO) {
            val cc = coroutineContext
            var count = 0
            var totalBytes = 0L
            var entries = 0
            var incomplete = false
            val visited = HashSet<String>()

            fun inspectDoc(doc: DocumentFile, depth: Int) {
                cc.ensureActive()
                if (entries >= MAX_INDEXED_ENTRIES || depth > MAX_DIRECTORY_DEPTH) {
                    incomplete = true
                    return
                }
                entries++
                if (doc.isDirectory) {
                    if (!visited.add(doc.uri.toString())) {
                        incomplete = true
                        return
                    }
                    for (child in doc.listFiles()) {
                        if (entries >= MAX_INDEXED_ENTRIES) {
                            incomplete = true
                            break
                        }
                        inspectDoc(child, depth + 1)
                    }
                } else if (doc.isFile) {
                    count++
                    val size = doc.length().coerceAtLeast(0)
                    totalBytes = if (size > Long.MAX_VALUE - totalBytes) Long.MAX_VALUE else totalBytes + size
                } else {
                    incomplete = true
                }
            }

            try {
                val rootDoc = DocumentFile.fromTreeUri(context, uri)
                if (rootDoc == null) incomplete = true else inspectDoc(rootDoc, 0)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                incomplete = true
            }

            withContext(Dispatchers.Main) {
                if (toolSessionManager.currentToolMode != mode || !owner.owns(toolSessionManager.currentState)) {
                    return@withContext
                }
                state.targetFileCount = count
                state.targetTotalBytes = totalBytes
                binding.tvTargetDetails.text = "$count indexed files • ${safStorageManager.formatBytes(totalBytes)}" +
                    if (incomplete) " • Partial index" else " • Ready"
                binding.tvTargetDetails.setTextColor(
                    context.getColor(if (incomplete) R.color.vf_accent_amber else R.color.vf_accent_green)
                )
                toolSessionManager.updatePrivacySummaryUI()
                toolSessionManager.updatePrimaryActionDock(state)
                consoleLogController.log(
                    "[TARGET] Mounted directory: ${state.selectedPathDisplay} ($count indexed files, ${safStorageManager.formatBytes(totalBytes)})" +
                        if (incomplete) " — index incomplete" else ""
                )
            }
        }
    }

    private fun resolveFormatChipIndex(mode: ToolMode, ext: String): Int? = when (mode) {
        ToolMode.VIDEO_CLEANER -> when (ext) {
            "mp4" -> 1
            "mkv" -> 2
            "webm" -> 3
            else -> 0
        }
        ToolMode.IMAGE_CLEANER -> when (ext) {
            "jpg", "jpeg" -> 1
            "png" -> 2
            "webp" -> 3
            else -> 0
        }
        else -> null
    }

    companion object {
        private const val MAX_INDEXED_ENTRIES = 50_000
        private const val MAX_DIRECTORY_DEPTH = 128
    }
}
