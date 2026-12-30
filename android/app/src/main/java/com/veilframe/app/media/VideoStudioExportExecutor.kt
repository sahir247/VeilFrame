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
    if (batchActionJob?.isActive == true) {
        batchActionJob?.cancel()
        batchActionJob = null
        uiState = uiState.copy(isProcessing = false, processingStatus = "")
        Toast.makeText(activity, "Batch save cancelled", Toast.LENGTH_SHORT).show()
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
    val candidateZip = lastResultZipFile
    if (candidateZip == null && files.size < 2) return
    val expectedNames = files.map { it.name }.toSet()
    val baseName = lastResultBaseName
    val generation = activeGeneration
    uiState = uiState.copy(isProcessing = true, processingStatus = "Checking ZIP archive…")
    batchActionJob = scope.launch(Dispatchers.IO) {
        try {
            val existingZip = candidateZip?.takeIf { zip ->
                zip.isFile && zip.length() > 0L && runCatching {
                    java.util.zip.ZipFile(zip).use { zf ->
                        zf.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toSet() == expectedNames
                    }
                }.getOrDefault(false)
            }
            if (existingZip != null) {
                withContext(Dispatchers.Main) {
                    if (released || generation != activeGeneration) return@withContext
                    uiState = uiState.copy(isProcessing = false, processingStatus = "")
                    onReady(existingZip)
                }
                return@launch
            }
            if (files.size < 2) {
                withContext(Dispatchers.Main) {
                    if (released || generation != activeGeneration) return@withContext
                    lastResultZipFile = null
                    uiState = uiState.copy(isProcessing = false, processingStatus = "")
                }
                return@launch
            }
            val stillActive = withContext(Dispatchers.Main) {
                if (released || generation != activeGeneration) return@withContext false
                // Invalidate stale cached ZIP when remaining file membership changed (S02).
                lastResultZipFile = null
                uiState = uiState.copy(processingStatus = "Creating verified ZIP archive…")
                true
            }
            if (!stillActive) return@launch
            val archive = File(dir, "$baseName.zip")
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
        val savedItems = mutableListOf<Pair<File, String>>()
        try {
            for ((idx, file) in files.withIndex()) {
                coroutineContext.ensureActive()
                withContext(Dispatchers.Main) {
                    if (!released && generation == activeGeneration) {
                        uiState = uiState.copy(processingStatus = "Saving ${idx + 1} of ${files.size}: ${file.name}")
                    }
                }
                val mime = SafStorageManager.getExportMimeType(file)
                val cc = kotlin.coroutines.coroutineContext
                val savedId = if (destUri != null) {
                    val copied = safManager.copyVerifiedFileToDocumentTree(file, destUri, mime) {
                        cc.ensureActive()
                        if (generation != activeGeneration) throw CancellationException("Stale video save")
                    }
                    copied.toString()
                } else {
                    val published = MotionGalleryPublisher.publishVideo(
                        activity.contentResolver,
                        file,
                        mime,
                    ) {
                        cc.ensureActive()
                        if (generation != activeGeneration) throw CancellationException("Stale video save")
                    }
                    published.toString()
                }
                savedItems.add(file to savedId)
            }
            val exportedCount = savedItems.size
            val delta = ImageCompressionEngine.formatSizeDeltaPercent(lastResultOriginalBytes, lastResultCompressedBytes)
            withContext(Dispatchers.Main) {
                if (released || generation != activeGeneration) return@withContext
                uiState = uiState.copy(isProcessing = false, processingStatus = "")
                actualStatsCache = "Saved $exportedCount of ${files.size} files to $destName • $delta"
                syncUiState()
                Toast.makeText(activity, "Saved $exportedCount file(s) separately to $destName", Toast.LENGTH_SHORT).show()
            }
        } catch (cancelled: CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                if (!released && generation == activeGeneration) {
                    uiState = uiState.copy(isProcessing = false, processingStatus = "")
                    if (savedItems.isNotEmpty()) {
                        val savedSet = savedItems.mapTo(mutableSetOf()) { it.first }
                        lastResultFiles = files.filterNot { it in savedSet }
                        lastResultZipFile = null
                        lastResultFile = null
                        actualStatsCache = "Cancelled after saving ${savedItems.size} of ${files.size} file(s) to $destName. Remaining: ${lastResultFiles.size}"
                    }
                    syncUiState()
                }
            }
            throw cancelled
        } catch (e: Exception) {
            val savedSet = savedItems.mapTo(mutableSetOf()) { it.first }
            val remaining = files.filterNot { it in savedSet }
            withContext(Dispatchers.Main) {
                if (released || generation != activeGeneration) return@withContext
                uiState = uiState.copy(isProcessing = false, processingStatus = "")
                if (savedItems.isNotEmpty()) {
                    // S02: Retain only unsaved files for retry and invalidate any stale batch ZIP.
                    lastResultFiles = remaining
                    lastResultZipFile = null
                    lastResultFile = null
                    val summary = "Saved ${savedItems.size} of ${files.size} file(s) to $destName; ${remaining.size} remaining (tap Save to retry remaining)."
                    actualStatsCache = summary
                    syncUiState()
                    Toast.makeText(activity, "$summary\nError: ${e.message}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(activity, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

internal fun VideoStudioController.executeCompression() {
    if (released) return
    currentItem?.editState?.copyFrom(editState)
    val itemsToProcess = selectedMediaList.toList()
    if (itemsToProcess.isEmpty()) return
    val capturedEdits = itemsToProcess.map {
        it.editState.copy(
            eisConfig = it.editState.eisConfig.copy(),
            addedAudioTracks = it.editState.addedAudioTracks.map { t -> t.copy() },
        )
    }
    val config = outputConfig.copy()
    val destination = safManager.videoDestinationUri
    val outDir = File(activity.cacheDir, "studio_output/${UUID.randomUUID()}").apply { mkdirs() }
    val ext = if (config.outputMode == VideoOutputMode.GIF) "gif" else config.format.lowercase(Locale.US)
    require(ext.matches(Regex("[a-z0-9]{1,8}")))
    val rawName = uiState.outputFilename.trim()
    val base = VideoStudioIntake.safeStem(rawName.substringBeforeLast('.', rawName))

    if (outputConfig.codec.contains("copy", ignoreCase = true) && editState.hasVideoTransforms()) {
        Toast.makeText(activity, "Notice: Active transforms require re-encoding. Stream copy promoted to H.264.", Toast.LENGTH_SHORT).show()
    } else if (outputConfig.codec.contains("copy", ignoreCase = true) && editState.addedAudioTracks.any { !it.muted }) {
        Toast.makeText(activity, "Video stream will be copied while added audio is mixed to AAC.", Toast.LENGTH_SHORT).show()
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

    val readFiles = itemsToProcess.map { it.file } +
        capturedEdits.flatMap { edit -> edit.addedAudioTracks.map { File(it.stagedFilePath) } }
    compressionJob = launchVideoRead(readFiles) {
        val ownerJob = requireNotNull(kotlin.coroutines.coroutineContext[Job])
        ownerJob.invokeOnCompletion { videoSessionRegistry.forget(ownerJob) }
        try {
            var successCount = 0
            var exportedCount = 0
            var destCopyFailure: Throwable? = null
            var verifiedDestUri: String? = null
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
                            val copiedUri = safManager.copyVerifiedFileToDocumentTree(outFile, destUri, mime) {
                                cc.ensureActive()
                                if (generation != activeGeneration) throw CancellationException("Stale video export")
                            }
                            verifiedDestUri = copiedUri.toString()
                            exportedCount++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            destCopyFailure = failure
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
                        scope.launch(Dispatchers.IO) { staleDir.deleteRecursively() }
                    }
                    val delta = ImageCompressionEngine.formatSizeDeltaPercent(totalOriginalBytes, totalCompressedBytes)
                    afterStatsCache = if (encodedFiles.size > 1) {
                        "${formatBytes(totalCompressedBytes)} (${encodedFiles.size} ready)"
                    } else {
                        "${formatBytes(lastSavedFile.length())} • ${formatDuration(lastProcessedTrimMs)} • ${config.format}"
                    }
                    val destVerified = autoCopySingleToSaf && exportedCount > 0 && verifiedDestUri != null
                    actualStatsCache = when {
                        encodedFiles.size > 1 ->
                            "Compressed $successCount of $total videos • $delta • Tap Save or Share"
                        autoCopySingleToSaf && !destVerified ->
                            "Encoded ($delta) • Destination copy FAILED — temp output kept; tap Save As to retry"
                        destVerified ->
                            "Processed $successCount of $total • Verified copy saved • $delta"
                        else ->
                            "Processed $successCount of $total videos • Exported $exportedCount • $delta"
                    }
                    syncUiState()

                    // S01: Drive the confirmation strictly from the verified destination result.
                    val destMsg = when {
                        destVerified -> "\nVerified destination copy saved"
                        autoCopySingleToSaf -> "\nWARNING: Destination copy failed (${destCopyFailure?.message ?: "unverified"}). Output kept temporarily — tap Save As to retry."
                        else -> ""
                    }
                    Toast.makeText(activity, "Compressed $successCount of $total video(s) ($delta)$destMsg", Toast.LENGTH_LONG).show()
                } else {
                    scope.launch(Dispatchers.IO) { outDir.deleteRecursively() }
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
