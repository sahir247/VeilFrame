package com.veilframe.app.media

import android.util.Log
import android.widget.Toast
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
            var lastSavedFile: File? = null
            var lastProcessedTrimMs = capturedEdits.first().trimmedDurationMs
            var totalOriginalBytes = 0L
            var totalCompressedBytes = 0L
            val destUri = destination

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
                    successCount++
                    lastSavedFile = outFile
                    lastProcessedTrimMs = itemEditState.trimmedDurationMs
                    totalOriginalBytes += item.originalBytes
                    totalCompressedBytes += outFile.length()

                    if (destUri != null) {
                        val mime = when (config.format.uppercase(Locale.US)) {
                            "MKV" -> "video/x-matroska"
                            "WEBM" -> "video/webm"
                            "MOV" -> "video/quicktime"
                            "AVI" -> "video/x-msvideo"
                            "GIF" -> "image/gif"
                            else -> "video/mp4"
                        }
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
                    lastResultFile = lastSavedFile
                    val ratio = if (totalOriginalBytes > 0) {
                        (100.0 - (totalCompressedBytes.toDouble() / totalOriginalBytes.toDouble() * 100.0)).toInt().coerceIn(0, 99)
                    } else 0
                    afterStatsCache = "${formatBytes(lastSavedFile.length())} • ${formatDuration(lastProcessedTrimMs)} • ${config.format}"
                    actualStatsCache = "Processed $successCount of $total videos • Exported $exportedCount • Saved $ratio%"
                    syncUiState()

                    val destMsg = if (destUri != null) "\nVerified destination copies: $exportedCount of $total" else ""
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
