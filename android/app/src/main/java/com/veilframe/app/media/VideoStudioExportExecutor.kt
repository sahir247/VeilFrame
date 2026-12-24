package com.veilframe.app.media

import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.storage.SafStorageManager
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
    if (selectedMediaList.size > 1) {
        val count = selectedMediaList.size
        MaterialAlertDialogBuilder(activity)
            .setTitle("Export $count videos")
            .setMessage(
                "Each video keeps its own saved edits. Choose how to export this batch:",
            )
            .setNeutralButton("Cancel", null)
            .setNegativeButton("Save separately") { _, _ ->
                if (compressionJob?.isActive != true && selectedMediaList.isNotEmpty()) {
                    executeCompression(exportAsZip = false)
                }
            }
            .setPositiveButton("Export as ZIP") { _, _ ->
                if (compressionJob?.isActive != true && selectedMediaList.isNotEmpty()) {
                    executeCompression(exportAsZip = true)
                }
            }
            .show()
    } else {
        executeCompression(exportAsZip = true)
    }
}

internal fun VideoStudioController.executeCompression(exportAsZip: Boolean = true) {
    if (released) return
    currentItem?.editState?.copyFrom(editState)
    val itemsToProcess = selectedMediaList.toList()
    if (itemsToProcess.isEmpty()) return
    val capturedEdits = itemsToProcess.map { it.editState.copy(eisConfig = it.editState.eisConfig.copy()) }
    val config = outputConfig.copy()
    val destination = safManager.videoDestinationUri
    val destinationName = safManager.videoDestinationName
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
            val saveSeparatelyToGallery = total > 1 && !exportAsZip && destUri == null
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

                    if (destUri != null) {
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
                    } else if (saveSeparatelyToGallery) {
                        val cc = kotlin.coroutines.coroutineContext
                        try {
                            MotionGalleryPublisher.publishVideo(
                                activity.contentResolver,
                                outFile,
                                mime,
                            ) {
                                cc.ensureActive()
                                if (generation != activeGeneration) throw CancellationException("Stale video export")
                            }
                            exportedCount++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Log.w(TAG, "Video gallery publication failed", failure)
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "Failed for ${item.displayName}: ${result.error ?: "Encoding error"}", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val zipBatch = total > 1 && exportAsZip && encodedFiles.size > 1
            val resultArtifact: File? = if (zipBatch) {
                val archive = File(outDir, "$base.zip")
                withContext(Dispatchers.Main) {
                    if (generation == activeGeneration) {
                        uiState = uiState.copy(processingStatus = "Creating verified ZIP archive…")
                    }
                }
                val cc = kotlin.coroutines.coroutineContext
                ImageStudioBatchArchive.writeVerified(encodedFiles, archive) {
                    cc.ensureActive()
                    if (generation != activeGeneration) throw CancellationException("Stale video export")
                }
                archive
            } else {
                lastSavedFile
            }

            withContext(Dispatchers.Main) {
                if (generation != activeGeneration) return@withContext
                compressionJob = null
                uiState = uiState.copy(isProcessing = false, processingStatus = "")

                if (successCount > 0 && resultArtifact != null && resultArtifact.exists() && resultArtifact.length() > 0L) {
                    VideoStudioForegroundService.notifyComplete(
                        activity,
                        "Processed $successCount of $total videos",
                        resultArtifact.absolutePath,
                    )
                    lastResultFile = resultArtifact
                    val ratio = if (totalOriginalBytes > 0) {
                        (100.0 - (totalCompressedBytes.toDouble() / totalOriginalBytes.toDouble() * 100.0)).toInt().coerceIn(0, 99)
                    } else 0
                    val galleryFolder = if (ext == "gif") "Pictures/VeilFrame" else "Movies/VeilFrame"
                    afterStatsCache = when {
                        zipBatch -> "${formatBytes(resultArtifact.length())} (ZIP • ${encodedFiles.size} videos)"
                        total > 1 -> "${formatBytes(totalCompressedBytes)} (${encodedFiles.size} separate files)"
                        else -> "${formatBytes(resultArtifact.length())} • ${formatDuration(lastProcessedTrimMs)} • ${config.format}"
                    }
                    actualStatsCache = when {
                        zipBatch -> "Processed $successCount of $total • Exported $exportedCount • Saved $ratio% • Save/Share exports ZIP"
                        saveSeparatelyToGallery -> "Saved $exportedCount of $total separately to $galleryFolder • Saved $ratio%"
                        destUri != null && total > 1 -> "Saved $exportedCount of $total separately to $destinationName • Saved $ratio%"
                        else -> "Processed $successCount of $total videos • Exported $exportedCount • Saved $ratio%"
                    }
                    syncUiState()

                    val destMsg = when {
                        destUri != null -> "\nVerified destination copies: $exportedCount of $total"
                        saveSeparatelyToGallery -> "\nSaved separately to $galleryFolder ($exportedCount of $total)"
                        zipBatch -> "\nBundled as ZIP (${encodedFiles.size} videos)"
                        else -> ""
                    }
                    Toast.makeText(activity, "Compressed $successCount of $total video(s) (-$ratio%)$destMsg", Toast.LENGTH_LONG).show()
                } else {
                    VideoStudioForegroundService.stop(activity)
                    Toast.makeText(activity, "Video compression failed to produce output", Toast.LENGTH_LONG).show()
                    syncUiState()
                }
            }
        } catch (cancelled: CancellationException) {
            if (generation == activeGeneration) VideoStudioForegroundService.stop(activity)
            throw cancelled
        } catch (e: Exception) {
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
