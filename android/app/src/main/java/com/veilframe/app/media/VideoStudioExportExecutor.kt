package com.veilframe.app.media

import android.util.Log
import android.widget.Toast
import com.veilframe.app.R
import com.veilframe.app.media.compression.ImageCompressionEngine
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

internal fun VideoStudioController.trackEncodingSession(id: Long, ownerJob: Job) {
    videoSessionRegistry.register(ownerJob, id)
}

internal fun VideoStudioController.handleExecute() {
    if (selectedUri == null) {
        onPickVideoRequest()
        return
    }
    if (compressionJob?.isActive == true) {
        compressionJob?.cancel()
        videoSessionRegistry.cancel(compressionJob)
        compressionJob = null
        uiState = uiState.copy(isProcessing = false, processingStatus = "")
        Toast.makeText(activity, "Compression cancelled", Toast.LENGTH_SHORT).show()
        syncUiState()
        return
    }
    executeCompression()
}

internal fun VideoStudioController.handleSaveResult() {
    if (released || isProcessing || batchActionJob?.isActive == true) return
    val files = lastResultFiles.filter { it.isFile && it.length() > 0L }
    if (files.isEmpty()) {
        val single = lastResultFile?.takeIf { it.isFile && it.length() > 0L } ?: return
        onExportFileRequest(single)
        return
    }
    if (files.size == 1) {
        onExportFileRequest(files.single())
        return
    }
    val galleryFolder = if (lastResultExt == "gif") "Pictures/VeilFrame" else "Movies/VeilFrame"
    val destName = if (safManager.videoDestinationUri != null) {
        safManager.videoDestinationName
    } else {
        galleryFolder
    }
    showVfChoiceDialog(
        activity = activity,
        title = "Save ${files.size} videos",
        message = "Choose how to save this compressed batch:",
        options = listOf(
            VfDialogOption(
                title = "Save as ZIP",
                subtitle = "Single verified .zip archive",
                iconRes = R.drawable.ic_action_save,
                isPrimary = true,
                onClick = { prepareVideoBatchZip { zip -> onExportFileRequest(zip) } },
            ),
            VfDialogOption(
                title = "Save separately",
                subtitle = "Save each file to $destName",
                iconRes = R.drawable.ic_tab_video,
                onClick = { saveVideoBatchSeparately(files, destName) },
            ),
        ),
    )
}

internal fun VideoStudioController.handleShareResult() {
    if (released || isProcessing || batchActionJob?.isActive == true) return
    val files = lastResultFiles.filter { it.isFile && it.length() > 0L }
    if (files.isEmpty()) {
        val single = lastResultFile?.takeIf { it.isFile && it.length() > 0L } ?: return
        onShareFileRequest(single, SafStorageManager.getExportMimeType(single))
        return
    }
    if (files.size == 1) {
        onShareFileRequest(files.single(), SafStorageManager.getExportMimeType(files.single()))
        return
    }
    showVfChoiceDialog(
        activity = activity,
        title = "Share ${files.size} videos",
        message = "Share as a single archive or individual files:",
        options = listOf(
            VfDialogOption(
                title = "Share as ZIP",
                subtitle = "Single verified .zip archive",
                iconRes = R.drawable.ic_action_share,
                isPrimary = true,
                onClick = { prepareVideoBatchZip { zip -> onShareFileRequest(zip, "application/zip") } },
            ),
            VfDialogOption(
                title = "Share separately",
                subtitle = "Send all ${files.size} files at once",
                iconRes = R.drawable.ic_tab_video,
                onClick = {
                    BatchMediaShareHelper.shareMultiple(activity, files, "video/*", "Share videos")
                },
            ),
        ),
    )
}

private fun VideoStudioController.prepareVideoBatchZip(onReady: (File) -> Unit) {
    val files = lastResultFiles.filter { it.isFile && it.length() > 0L }
    val dir = lastResultDir ?: return
    val existingZip = lastResultZipFile?.takeIf { it.isFile && it.length() > 0L }
    if (existingZip != null) {
        onReady(existingZip)
        return
    }
    if (files.size < 2) return
    val generation = activeGeneration
    uiState = uiState.copy(isProcessing = true, processingStatus = "Creating verified ZIP archive…")
    batchActionJob = scope.launch(Dispatchers.IO) {
        try {
            val archive = File(dir, "$lastResultBaseName.zip")
            if (archive.exists()) archive.delete()
            ImageStudioBatchArchive.writeVerified(files, archive) {
                coroutineContext.ensureActive()
            }
            withContext(Dispatchers.Main) {
                if (released || generation != activeGeneration) return@withContext
                lastResultZipFile = archive
                lastResultFile = archive
                uiState = uiState.copy(isProcessing = false, processingStatus = "")
                onReady(archive)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                if (released || generation != activeGeneration) return@withContext
                uiState = uiState.copy(isProcessing = false, processingStatus = "")
                Toast.makeText(activity, "Could not create ZIP: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}

private fun VideoStudioController.saveVideoBatchSeparately(files: List<File>, destName: String) {
    val destUri = safManager.videoDestinationUri
    val generation = activeGeneration
    uiState = uiState.copy(isProcessing = true, processingStatus = "Saving ${files.size} videos to $destName…")
    batchActionJob = scope.launch(Dispatchers.IO) {
        try {
            var exportedCount = 0
            for ((idx, file) in files.withIndex()) {
                coroutineContext.ensureActive()
                withContext(Dispatchers.Main) {
                    if (!released && generation == activeGeneration) {
                        uiState = uiState.copy(processingStatus = "Saving ${idx + 1} of ${files.size}: ${file.name}")
                    }
                }
                val mime = SafStorageManager.getExportMimeType(file)
                val cc = kotlin.coroutines.coroutineContext
                if (destUri != null) {
                    safManager.copyVerifiedFileToDocumentTree(file, destUri, mime) {
                        cc.ensureActive()
                        if (generation != activeGeneration) throw CancellationException("Stale video save")
                    }
                } else {
                    MotionGalleryPublisher.publishVideo(
                        activity.contentResolver,
                        file,
                        mime,
                    ) {
                        cc.ensureActive()
                        if (generation != activeGeneration) throw CancellationException("Stale video save")
                    }
                }
                exportedCount++
            }
            val delta = ImageCompressionEngine.formatSizeDeltaPercent(lastResultOriginalBytes, lastResultCompressedBytes)
            withContext(Dispatchers.Main) {
                if (released || generation != activeGeneration) return@withContext
                uiState = uiState.copy(isProcessing = false, processingStatus = "")
                actualStatsCache = "Saved $exportedCount of ${files.size} files to $destName • $delta"
                syncUiState()
                Toast.makeText(activity, "Saved $exportedCount file(s) separately to $destName", Toast.LENGTH_SHORT).show()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                if (released || generation != activeGeneration) return@withContext
                uiState = uiState.copy(isProcessing = false, processingStatus = "")
                Toast.makeText(activity, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}

internal fun VideoStudioController.executeCompression() {
    if (released) return
    currentItem?.editState?.copyFrom(editState)
    val itemsToProcess = selectedMediaList.toList()
    if (itemsToProcess.isEmpty()) return
    val capturedEdits = itemsToProcess.map { it.editState.copy(eisConfig = it.editState.eisConfig.copy()) }
    val config = outputConfig.copy()
    val destination = safManager.videoDestinationUri
    val outDir = File(activity.cacheDir, "studio_output/${UUID.randomUUID()}").apply { mkdirs() }
    val ext = if (config.outputMode == VideoOutputMode.GIF) "gif" else config.format.lowercase(Locale.US)
    require(ext.matches(Regex("[a-z0-9]{1,8}")))
    val rawName = uiState.outputFilename.trim()
    val base = VideoStudioIntake.safeStem(rawName.substringBeforeLast('.', rawName))

    if (outputConfig.codec.equals("copy", ignoreCase = true) && editState.hasVideoTransforms()) {
        Toast.makeText(activity, "Notice: Active transforms require re-encoding. Stream copy promoted to H.264.", Toast.LENGTH_SHORT).show()
    }

    val generation = ++activeGeneration
    actualStatsCache = null
    uiState = uiState.copy(
        isProcessing = true,
        processingStatus = "Preparing encode…",
        hasResult = false,
        actualStatsText = null,
        executeLabel = "Cancel",
    )

    VideoStudioForegroundService.cancelHook = { cancelProcessing() }
    VideoStudioForegroundService.start(activity, "Compressing ${itemsToProcess.size} video(s)")

    compressionJob = launchVideoRead(itemsToProcess.map { it.file }) {
        val ownerJob = requireNotNull(kotlin.coroutines.coroutineContext[Job])
        ownerJob.invokeOnCompletion { videoSessionRegistry.forget(ownerJob) }
        try {
            var successCount = 0
            var exportedCount = 0
            val total = itemsToProcess.size
            val encodedFiles = mutableListOf<File>()
            var lastSavedFile: File? = null
            var lastProcessedTrimMs = capturedEdits.first().trimmedDurationMs
            var totalOriginalBytes = 0L
            var totalCompressedBytes = 0L
            val destUri = destination
            val autoCopySingleToSaf = total == 1 && destUri != null
            val mime = SafStorageManager.getExportMimeTypeForName("output.$ext")

            for ((idx, item) in itemsToProcess.withIndex()) {
                kotlin.coroutines.coroutineContext.ensureActive()
                check(item.file.isFile && item.file.length() > 0) { "Staged video missing; select it again" }
                val itemEditState = capturedEdits[idx]
                val outFilename = if (total == 1) "$base.$ext" else "${base}_${idx + 1}.$ext"
                val outFile = File(outDir, outFilename)

                withContext(Dispatchers.Main) {
                    if (generation == activeGeneration) {
                        uiState = uiState.copy(processingStatus = "Encoding [${idx + 1}/$total]: ${item.displayName}…")
                    }
                }

                val result = MediaProcessor.video.process(
                    srcFile = item.file,
                    outFile = outFile,
                    editState = itemEditState,
                    outputConfig = config,
                    onSessionId = { id -> trackEncodingSession(id, ownerJob) },
                    onProgressPhase = { phaseLabel, encMs, pct ->
                        val encSec = encMs / 1000.0
                        VideoStudioForegroundService.updateProgress(
                            activity,
                            "[${idx + 1}/$total] $phaseLabel • ${item.displayName}",
                            pct,
                        )
                        scope.launch(Dispatchers.Main) {
                            if (generation == activeGeneration) {
                                uiState = uiState.copy(
                                    processingStatus = "[${idx + 1}/$total] $phaseLabel • ${item.displayName} • ${String.format(Locale.US, "%.1f", encSec)}s ($pct%)",
                                )
                            }
                        }
                    },
                )

                kotlin.coroutines.coroutineContext.ensureActive()
                if (generation != activeGeneration) {
                    outFile.delete()
                    throw CancellationException("Stale video export")
                }
                if (result.success && outFile.exists() && outFile.length() > 0L) {
                    encodedFiles.add(outFile)
                    successCount++
                    lastSavedFile = outFile
                    lastProcessedTrimMs = itemEditState.trimmedDurationMs
                    totalOriginalBytes += item.originalBytes
                    totalCompressedBytes += outFile.length()

                    if (autoCopySingleToSaf) {
                        val cc = kotlin.coroutines.coroutineContext
                        try {
                            safManager.copyVerifiedFileToDocumentTree(outFile, destUri, mime) {
                                cc.ensureActive()
                                if (generation != activeGeneration) throw CancellationException("Stale video export")
                            }
                            exportedCount++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Log.w(TAG, "Video destination verification failed", failure)
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "Failed for ${item.displayName}: ${result.error ?: "Encoding error"}", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            withContext(Dispatchers.Main) {
                if (generation != activeGeneration) return@withContext
                compressionJob = null
                uiState = uiState.copy(isProcessing = false, processingStatus = "")

                if (successCount > 0 && lastSavedFile != null && lastSavedFile.exists() && lastSavedFile.length() > 0L) {
                    VideoStudioForegroundService.notifyComplete(
                        activity,
                        "Processed $successCount of $total videos",
                        lastSavedFile.absolutePath,
                    )
                    val staleDir = lastResultDir
                    lastResultDir = outDir
                    lastResultFiles = encodedFiles.toList()
                    lastResultBaseName = base
                    lastResultZipFile = null
                    lastResultExt = ext
                    lastResultOriginalBytes = totalOriginalBytes
                    lastResultCompressedBytes = totalCompressedBytes
                    lastResultFile = lastSavedFile
                    if (staleDir != null && staleDir != outDir) {
                        staleDir.deleteRecursively()
                    }
                    val delta = ImageCompressionEngine.formatSizeDeltaPercent(totalOriginalBytes, totalCompressedBytes)
                    afterStatsCache = if (encodedFiles.size > 1) {
                        "${formatBytes(totalCompressedBytes)} (${encodedFiles.size} ready)"
                    } else {
                        "${formatBytes(lastSavedFile.length())} • ${formatDuration(lastProcessedTrimMs)} • ${config.format}"
                    }
                    actualStatsCache = if (encodedFiles.size > 1) {
                        "Compressed $successCount of $total videos • $delta • Tap Save or Share"
                    } else {
                        "Processed $successCount of $total videos • Exported $exportedCount • $delta"
                    }
                    syncUiState()

                    val destMsg = if (autoCopySingleToSaf) "\nVerified destination copy saved" else ""
                    Toast.makeText(activity, "Compressed $successCount of $total video(s) ($delta)$destMsg", Toast.LENGTH_LONG).show()
                } else {
                    outDir.deleteRecursively()
                    VideoStudioForegroundService.stop(activity)
                    Toast.makeText(activity, "Video compression failed to produce output", Toast.LENGTH_LONG).show()
                    syncUiState()
                }
            }
        } catch (cancelled: CancellationException) {
            outDir.deleteRecursively()
            if (generation == activeGeneration) VideoStudioForegroundService.stop(activity)
            throw cancelled
        } catch (e: Exception) {
            outDir.deleteRecursively()
            if (generation == activeGeneration) VideoStudioForegroundService.stop(activity)
            withContext(Dispatchers.Main) {
                if (generation != activeGeneration) return@withContext
                compressionJob = null
                uiState = uiState.copy(isProcessing = false, processingStatus = "")
                Toast.makeText(activity, "Video compression error: ${e.message}", Toast.LENGTH_LONG).show()
                syncUiState()
            }
        }
    }
}
