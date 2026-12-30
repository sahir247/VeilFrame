package com.veilframe.app.media

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.Toast
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.motion.ReframeTarget
import com.veilframe.app.cv.motion.VideoPiiRedactionEngine
import com.veilframe.app.cv.motion.VideoReframeEngine
import com.veilframe.app.privacy.PiiRedactableItem
import com.veilframe.app.privacy.PiiRedactionDialog
import com.veilframe.app.privacy.PiiRedactionStyle
import com.veilframe.app.ui.dialogs.M3ExpressiveProgressDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

internal fun VideoStudioController.applySmartAutoReframeInternal(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    val item = currentItem ?: run {
        Toast.makeText(activity, "Please select a video first", Toast.LENGTH_SHORT).show()
        return
    }
    val srcW = item.width.takeIf { it > 0 } ?: 1920
    val srcH = item.height.takeIf { it > 0 } ?: 1080
    VideoReframeDialog.show(
        context = activity,
        sourceWidth = srcW,
        sourceHeight = srcH,
        currentAspectLabel = editState.aspect,
        hasActiveReframe = editState.aspect.startsWith("Smart Auto-Reframe"),
        onSelectTarget = { target -> executeSmartAutoReframe(item, target) },
        onClearReframe = {
            reframeJob?.cancel()
            editState.aspect = "Original"
            editState.dynamicCropFilter = null
            currentItem?.editState?.copyFrom(editState)
            applyAspectRatioPreview()
            refreshStats()
            Toast.makeText(activity, "Smart Auto-Reframe cleared", Toast.LENGTH_SHORT).show()
        },
    )
}

internal fun VideoStudioController.executeSmartAutoReframe(item: StudioVideoItem, target: ReframeTarget) {
    val isNative = CvRuntime.isNativeAvailable
    Log.d(TAG, "Initiating Smart Auto-Reframe (${target.ratioLabel}) [CvRuntime native: $isNative]")

    val gen = activeGeneration
    editState.aspect = "Smart Auto-Reframe (${target.ratioLabel})"
    editState.dynamicCropFilter = null
    currentItem?.editState?.copyFrom(editState)
    applyAspectRatioPreview()
    refreshStats()

    reframeJob?.cancel()
    uiState = uiState.copy(isProcessing = true, processingStatus = "Analyzing subject trajectory for ${target.ratioLabel}…")

    reframeJob = launchVideoRead(listOf(item.file)) {
        try {
            check(item.file.isFile && item.file.length() > 0) { "Staged video missing; select it again" }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(item.file.absolutePath)
                val pii = getOrInitPiiEngine()
                val reframeEngine = VideoReframeEngine(piiEngine = pii, targetAspect = target.aspect)
                val startMs = editState.trimStartMs.coerceAtLeast(0L)
                val endMs = editState.trimEndMs.takeIf { it > startMs } ?: item.durationMs
                val spanMs = (endMs - startMs).coerceAtLeast(1000L)
                val trajectory = reframeEngine.generateTrajectoryFromRetriever(
                    retriever = retriever,
                    durationMs = spanMs,
                    fps = 30.0,
                    sampleIntervalMs = 500L,
                    startMs = startMs,
                )
                if (trajectory.isNotEmpty() && isActive && activeGeneration == gen) {
                    val cropFilter = VideoReframeEngine.generateFfmpegCropFilter(
                        trajectory = trajectory,
                        origW = item.width.takeIf { it > 0 } ?: 1920,
                        origH = item.height.takeIf { it > 0 } ?: 1080,
                        targetAspect = target.aspect,
                    )
                    editState.dynamicCropFilter = cropFilter
                    currentItem?.editState?.copyFrom(editState)
                    withContext(Dispatchers.Main) {
                        if (activeGeneration != gen) return@withContext
                        reframeJob = null
                        uiState = uiState.copy(processingStatus = "")
                        syncUiState()
                        Toast.makeText(activity, "Smart Auto-Reframe (${target.ratioLabel}) trajectory ready", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        if (activeGeneration != gen) return@withContext
                        reframeJob = null
                        uiState = uiState.copy(processingStatus = "")
                        syncUiState()
                    }
                }
            } finally {
                retriever.release()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "Trajectory generation failed, falling back to static ${target.ratioLabel} crop", e)
            withContext(Dispatchers.Main) {
                if (activeGeneration != gen) return@withContext
                reframeJob = null
                editState.dynamicCropFilter = null
                uiState = uiState.copy(processingStatus = "")
                syncUiState()
            }
        }
    }
}

internal fun VideoStudioController.toggleStabilizationInternal(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    val item = currentItem ?: run {
        Toast.makeText(activity, "Please select a video first", Toast.LENGTH_SHORT).show()
        return
    }
    val dialogGeneration = activeGeneration
    val baked = editState.isStabilizationBaked
    VideoEisDialog.show(
        context = activity,
        initialConfig = editState.eisConfig,
        isCurrentlyEnabled = editState.isStabilized,
        videoFile = item.file,
        onApply = { config ->
            if (activeGeneration == dialogGeneration && currentItem === item) {
                executeImmediateStabilization(item, config)
            }
        },
        onDisable = {
            if (activeGeneration == dialogGeneration && currentItem === item && !editState.isStabilizationBaked) {
                editState.isStabilized = false
                currentItem?.editState?.copyFrom(editState)
                refreshStats()
                Toast.makeText(activity, "Stabilization disabled", Toast.LENGTH_SHORT).show()
            }
        },
        canDisable = !baked,
    )
}

internal fun VideoStudioController.executeImmediateStabilization(item: StudioVideoItem, config: VideoEisConfig) {
    if (stabilizationJob?.isActive == true) {
        stabilizationJob?.cancel()
        Toast.makeText(activity, "Cancelled previous stabilization job", Toast.LENGTH_SHORT).show()
        return
    }

    val gen = activeGeneration
    val sourceIndex = currentMediaIndex
    val progressDialog = M3ExpressiveProgressDialog(activity)
    progressDialog.show(
        title = "Video EIS Stabilization",
        initialStatus = "Step 1/2: Analyzing camera motion (vidstabdetect)…",
        isIndeterminate = false,
        cancelable = true,
        onCancel = {
            val jobToCancel = stabilizationJob
            jobToCancel?.cancel()
            videoSessionRegistry.cancel(jobToCancel)
            stabilizationJob = null
        },
    )

    val tempStabilizedFile = File(activity.cacheDir, "vf_stabilized_${UUID.randomUUID()}.mp4")

    stabilizationJob = launchVideoRead(listOf(item.file)) {
        var outputHandedToComparison = false
        val ownerJob = requireNotNull(kotlin.coroutines.coroutineContext[Job])
        ownerJob.invokeOnCompletion { videoSessionRegistry.forget(ownerJob) }
        try {
            check(item.file.isFile && item.file.length() > 0) { "Staged video missing; select it again" }
            val result = MediaProcessor.video.stabilizeVideoStandalone(
                srcFile = item.file,
                outFile = tempStabilizedFile,
                eisConfig = config,
                onSessionId = { sid -> trackEncodingSession(sid, ownerJob) },
                onProgressPhase = { phaseLabel, _, pct ->
                    if (activeGeneration != gen) return@stabilizeVideoStandalone
                    launch(Dispatchers.Main) {
                        if (progressDialog.isShowing) {
                            progressDialog.updateProgress(pct, "$phaseLabel ($pct%)")
                        }
                    }
                },
            )

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (activeGeneration != gen || currentItem !== item) return@withContext

                if (result.success && tempStabilizedFile.exists() && tempStabilizedFile.length() > 0L) {
                    VideoEisComparisonDialog.show(
                        context = activity,
                        originalFile = item.file,
                        stabilizedFile = tempStabilizedFile,
                        config = config,
                        onAccept = {
                            if (gen != activeGeneration || currentMediaIndex != sourceIndex ||
                                selectedMediaList.getOrNull(sourceIndex) !== item
                            ) {
                                tempStabilizedFile.delete()
                            } else {
                                val updatedItem = item.copy(
                                    file = tempStabilizedFile,
                                    originalBytes = tempStabilizedFile.length(),
                                    thumbnailBitmap = null,
                                )
                                ownedVideoFiles.add(tempStabilizedFile)
                                selectedMediaList[currentMediaIndex] = updatedItem
                                thumbnailBitmapState = null
                                item.thumbnailBitmap?.recycle()
                                editState.isStabilized = true
                                editState.isStabilizationBaked = true
                                editState.eisConfig = config
                                editState.stabilizationMarginPercent = config.zoomPercent.coerceAtLeast(0)
                                updatedItem.editState.copyFrom(editState)

                                playerController.setDataSource(Uri.fromFile(tempStabilizedFile))
                                refreshStats()
                                Toast.makeText(activity, "Stabilized footage applied to workspace!", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDiscard = {
                            if (tempStabilizedFile.exists()) tempStabilizedFile.delete()
                            Toast.makeText(activity, "Stabilized footage discarded", Toast.LENGTH_SHORT).show()
                        },
                    )
                    outputHandedToComparison = true
                } else {
                    if (tempStabilizedFile.exists()) tempStabilizedFile.delete()
                    Toast.makeText(activity, "Stabilization failed: ${result.error ?: "Unknown error"}", Toast.LENGTH_LONG).show()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Immediate stabilization error", e)
            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (activeGeneration != gen) return@withContext
                if (tempStabilizedFile.exists()) tempStabilizedFile.delete()
                Toast.makeText(activity, "Stabilization failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } finally {
            if (!outputHandedToComparison) tempStabilizedFile.delete()
            withContext(NonCancellable + Dispatchers.Main) {
                if (progressDialog.isShowing) progressDialog.dismiss()
            }
        }
    }
}

internal fun VideoStudioController.runVideoPiiRedactionInternal() {
    val item = currentItem ?: run {
        Toast.makeText(activity, "Please select a video first", Toast.LENGTH_SHORT).show()
        return
    }
    if (piiScanJob?.isActive == true) {
        piiScanJob?.cancel()
        Toast.makeText(activity, "Cancelled AI video PII scan", Toast.LENGTH_SHORT).show()
        return
    }

    val generation = activeGeneration
    fun promptCoverage(mode: VideoPiiRedactionEngine.ScanDensity) {
        if (generation != activeGeneration || currentItem !== item) return
        showVfConfirmDialog(
            activity = activity,
            title = "Scan coverage",
            message = if (mode == VideoPiiRedactionEngine.ScanDensity.EVERY_FRAME) {
                "Sequentially streams every decoded frame without a full-video raster spool. Up to 216,000 frames and a bounded region budget; crowded or longer clips may need splitting. Detection can still miss targets; audio is not scanned."
            } else {
                "Samples frames rather than decoding every frame. Brief targets and detector failures can still be missed; audio is not scanned."
            },
            confirmLabel = "Scan",
            onConfirm = {
                if (generation == activeGeneration && currentItem === item) startVideoPiiScan(mode)
            },
        )
    }
    showVfChoiceDialog(
        activity = activity,
        title = "Video PII scan coverage",
        options = listOf(
            VfDialogOption("Standard", "Sampled frames (fastest)", onClick = { promptCoverage(VideoPiiRedactionEngine.ScanDensity.STANDARD) }),
            VfDialogOption("Dense", "More sampled frames", onClick = { promptCoverage(VideoPiiRedactionEngine.ScanDensity.DENSE) }),
            VfDialogOption("Every decoded frame", "Short clips, slower", onClick = { promptCoverage(VideoPiiRedactionEngine.ScanDensity.EVERY_FRAME) }),
        ),
    )
}

internal fun VideoStudioController.startVideoPiiScan(density: VideoPiiRedactionEngine.ScanDensity) {
    val item = currentItem ?: return
    if (piiScanJob?.isActive == true) return
    val gen = activeGeneration
    val scanProgressDialog = M3ExpressiveProgressDialog(activity)
    scanProgressDialog.show(
        title = "AI Video PII Scanning",
        initialStatus = if (density == VideoPiiRedactionEngine.ScanDensity.EVERY_FRAME) {
            "Sequentially decoding the full source video…"
        } else {
            "Scanning the full source video for faces, text, screens, plates & barcodes…"
        },
        isIndeterminate = false,
        cancelable = true,
        onCancel = {
            piiScanJob?.cancel()
            piiScanJob = null
        },
    )

    piiScanJob = launchVideoRead(listOf(item.file)) {
        try {
            check(item.file.isFile && item.file.length() > 0) { "Staged video missing; select it again" }
            MediaProcessor.video.requireSingleVideoTrack(item.file)
            val retriever = MediaMetadataRetriever()
            val scanResult = try {
                retriever.setDataSource(item.file.absolutePath)
                val sourceDuration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0L }
                    ?: throw IllegalStateException("Could not determine source video duration")
                val scanContext = kotlin.coroutines.coroutineContext
                val cancelled = { activeGeneration != gen || !scanContext.isActive }
                val progress: (Int, Int) -> Unit = { sampled, total ->
                    scope.launch(Dispatchers.Main) {
                        if (!cancelled() && scanProgressDialog.isShowing) {
                            val pct = if (total > 0) ((sampled.toFloat() / total) * 100).toInt().coerceIn(0, 100) else 0
                            val unit = if (density == VideoPiiRedactionEngine.ScanDensity.EVERY_FRAME) "frame" else "sample"
                            if (total > 0) scanProgressDialog.updateProgress(pct, "Scanning $unit $sampled of $total ($pct%)")
                            else scanProgressDialog.updateProgress(0, "Scanned $sampled frames (total unknown until decode completes)")
                        }
                    }
                }
                val engine = getOrInitPiiEngine()
                if (density == VideoPiiRedactionEngine.ScanDensity.EVERY_FRAME) {
                    val encodedW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: item.width
                    val encodedH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: item.height
                    val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val (width, height) = VideoPiiRedactionEngine.displayDimensions(encodedW, encodedH, rotation)
                    VideoPiiRedactionEngine.scanEveryDecodedFrame(
                        activity,
                        item.file,
                        engine,
                        sourceDuration,
                        width,
                        height,
                        isCancelled = cancelled,
                        onProgress = progress,
                    )
                } else {
                    VideoPiiRedactionEngine.scanVideo(
                        context = activity,
                        retriever = retriever,
                        piiEngine = engine,
                        trimStartMs = 0L,
                        trimEndMs = sourceDuration,
                        fallbackWidth = item.width,
                        fallbackHeight = item.height,
                        includeOcrText = true,
                        density = density,
                        isCancelled = cancelled,
                        onProgress = progress,
                    )
                }
            } finally {
                retriever.release()
            }

            withContext(Dispatchers.Main) {
                scanProgressDialog.dismiss()
                if (activeGeneration != gen || currentItem !== item) return@withContext

                if (scanResult.isCancelled) {
                    Toast.makeText(activity, "Video PII scan cancelled. Results are incomplete; existing redactions were kept.", Toast.LENGTH_LONG).show()
                    return@withContext
                }

                if (scanResult.regions.isEmpty()) {
                    if (scanResult.isScanDegraded) {
                        val failedList = if (scanResult.failedEngines.isNotEmpty()) " (${scanResult.failedEngines.keys.joinToString(", ")})" else ""
                        val decodeInfo = if (scanResult.failedFrameExtractions > 0) " (${scanResult.failedFrameExtractions} frames failed decode)" else ""
                        val samplingInfo = if (scanResult.isSamplingCapped) " (sparse sampling: ~${scanResult.actualSampleIntervalMs} ms interval)" else ""
                        Toast.makeText(activity, "Video PII scan incomplete$failedList$decodeInfo$samplingInfo. 0 targets confirmed; existing redactions were kept.", Toast.LENGTH_LONG).show()
                    } else {
                        val coverage = if (scanResult.isEveryFrameScan) "decoded frames" else "sampled frames"
                        Toast.makeText(activity, "No PII detected in $coverage. Existing edits were kept; review the full video.", Toast.LENGTH_LONG).show()
                    }
                    return@withContext
                }

                val items = scanResult.regions.mapIndexed { idx, region ->
                    val timeSpan = String.format(Locale.US, "%.1fs - %.1fs", region.startSec, region.endSec)
                    PiiRedactableItem(
                        id = "vid_pii_$idx",
                        piiClass = region.piiClass,
                        label = region.label,
                        subtext = "$timeSpan • Box: [${region.rect.left.toInt()}, ${region.rect.top.toInt()}, ${region.rect.right.toInt()}, ${region.rect.bottom.toInt()}]",
                        defaultChecked = true,
                    )
                }

                val scanCaveats = buildList {
                    if (scanResult.isScanDegraded) {
                        add("INCOMPLETE SCAN")
                        if (scanResult.failedFrameExtractions > 0) add("${scanResult.failedFrameExtractions} frame decode failures")
                        if (scanResult.failedEngines.isNotEmpty()) add("detectors unavailable: ${scanResult.failedEngines.keys.joinToString(", ")}")
                    }
                    if (scanResult.isSamplingCapped) {
                        add("sparse sampling: ~${scanResult.actualSampleIntervalMs} ms between samples")
                    }
                }
                val scanSubtitle = buildString {
                    if (scanResult.isEveryFrameScan) {
                        append("Scanned all ${scanResult.sampledFrames} admitted decoded frames of the full source video. Detection can still miss PII. ")
                    } else {
                        append("Scanned ${scanResult.sampledFrames}/${scanResult.attemptedFrames} samples of the full source video. ")
                        append("Short-lived PII between sampled frames may be missed. ")
                    }
                    append("Audio is unchanged. Solid masks are safer than blur or pixelation. Selected masks are baked into the working video and cannot be cleared here. Review the full output before sharing.")
                    if (scanCaveats.isNotEmpty()) append(" WARNING: ${scanCaveats.joinToString("; ")}.")
                }

                PiiRedactionDialog.showItemSelectionDialog(
                    context = activity,
                    title = if (scanResult.isEveryFrameScan) "Detected Video PII (${scanResult.regions.size} regions)"
                    else "Detected Video PII (${scanResult.trackCount} tracks)",
                    subtitle = scanSubtitle,
                    items = items,
                    availableStyles = listOf(
                        PiiRedactionStyle.SOLID_BLACK,
                        PiiRedactionStyle.SOLID_WHITE,
                        PiiRedactionStyle.BLUR,
                        PiiRedactionStyle.PIXELATE,
                    ),
                    initialStyle = PiiRedactionStyle.SOLID_BLACK,
                    hasActiveRedactions = !editState.isPiiBaked && !editState.piiRedactionFilter.isNullOrBlank(),
                    onApply = { chosenIds, chosenStyle ->
                        if (activeGeneration != gen || currentItem !== item) return@showItemSelectionDialog
                        val selectedRegions = scanResult.regions.filterIndexed { idx, _ -> "vid_pii_$idx" in chosenIds }
                        if (selectedRegions.isEmpty()) {
                            Toast.makeText(activity, "No targets selected for redaction", Toast.LENGTH_SHORT).show()
                            return@showItemSelectionDialog
                        }
                        val filterChain = try {
                            VideoPiiRedactionEngine.generateFfmpegRedactionFilters(
                                regions = selectedRegions,
                                frameW = scanResult.frameWidth,
                                frameH = scanResult.frameHeight,
                                style = chosenStyle,
                            )
                        } catch (e: IllegalArgumentException) {
                            Toast.makeText(activity, "Cannot apply masks: ${e.message}", Toast.LENGTH_LONG).show()
                            return@showItemSelectionDialog
                        }
                        if (filterChain.isNullOrBlank()) {
                            Toast.makeText(activity, "No valid temporal regions generated", Toast.LENGTH_SHORT).show()
                            return@showItemSelectionDialog
                        }
                        executeImmediateVideoPiiRedaction(item, filterChain, chosenStyle, selectedRegions.size)
                    },
                    onClear = {
                        if (activeGeneration != gen || currentItem !== item || editState.isPiiBaked) return@showItemSelectionDialog
                        editState.piiRedactionFilter = null
                        editState.piiRedactionSummary = ""
                        editState.isPiiBaked = false
                        currentItem?.editState?.copyFrom(editState)
                        refreshStats()
                        Toast.makeText(activity, "Video PII redaction cleared", Toast.LENGTH_SHORT).show()
                    },
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "Video PII scan failed: ${e.message}", e)
            withContext(Dispatchers.Main) {
                if (activeGeneration == gen && currentItem === item) {
                    Toast.makeText(activity, "Video PII scan failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                scanProgressDialog.dismiss()
            }
        }
    }
}

internal fun VideoStudioController.executeImmediateVideoPiiRedaction(
    item: StudioVideoItem,
    filterChain: String,
    style: PiiRedactionStyle,
    targetCount: Int,
) {
    if (videoRedactionJob?.isActive == true) {
        videoRedactionJob?.cancel()
        Toast.makeText(activity, "Cancelled previous redaction job", Toast.LENGTH_SHORT).show()
        return
    }

    val gen = activeGeneration
    val progressDialog = M3ExpressiveProgressDialog(activity)
    progressDialog.show(
        title = "AI Video PII Redaction",
        initialStatus = "Redacting $targetCount targets (${style.label})…",
        isIndeterminate = false,
        cancelable = true,
        onCancel = {
            val jobToCancel = videoRedactionJob
            jobToCancel?.cancel()
            videoSessionRegistry.cancel(jobToCancel)
            videoRedactionJob = null
        },
    )

    val tempRedactedFile = File(activity.cacheDir, "vf_redacted_${UUID.randomUUID()}.mp4")

    videoRedactionJob = launchVideoRead(listOf(item.file)) {
        var outputHandedToWorkspace = false
        val ownerJob = requireNotNull(kotlin.coroutines.coroutineContext[Job])
        ownerJob.invokeOnCompletion { videoSessionRegistry.forget(ownerJob) }
        try {
            check(item.file.isFile && item.file.length() > 0) { "Staged video missing; select it again" }
            val result = MediaProcessor.video.redactVideoStandalone(
                srcFile = item.file,
                outFile = tempRedactedFile,
                filterChain = filterChain,
                onSessionId = { sid -> trackEncodingSession(sid, ownerJob) },
                onProgress = { phaseLabel, _, pct ->
                    if (activeGeneration != gen) return@redactVideoStandalone
                    launch(Dispatchers.Main) {
                        if (progressDialog.isShowing) {
                            progressDialog.updateProgress(pct, "$phaseLabel ($pct%)")
                        }
                    }
                },
            )

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (activeGeneration != gen || currentItem !== item) return@withContext

                if (result.success && tempRedactedFile.exists() && tempRedactedFile.length() > 0L) {
                    val updatedItem = item.copy(
                        file = tempRedactedFile,
                        originalBytes = tempRedactedFile.length(),
                        thumbnailBitmap = null,
                    )
                    ownedVideoFiles.add(tempRedactedFile)
                    selectedMediaList[currentMediaIndex] = updatedItem
                    thumbnailBitmapState = null
                    item.thumbnailBitmap?.recycle()
                    outputHandedToWorkspace = true
                    editState.isPiiBaked = true
                    editState.piiRedactionFilter = null
                    editState.piiRedactionSummary = "$targetCount target(s) • ${style.label}"
                    updatedItem.editState.copyFrom(editState)

                    playerController.setDataSource(Uri.fromFile(tempRedactedFile))
                    playerController.seekTo(0)
                    playerController.play()

                    refreshStats()
                    Toast.makeText(activity, "Selected masks applied. Review the full video before sharing; audio is unchanged.", Toast.LENGTH_LONG).show()
                } else {
                    if (tempRedactedFile.exists()) tempRedactedFile.delete()
                    Toast.makeText(activity, "Video redaction failed: ${result.error ?: "Unknown error"}", Toast.LENGTH_LONG).show()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Immediate video redaction error", e)
            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (activeGeneration != gen) return@withContext
                if (tempRedactedFile.exists()) tempRedactedFile.delete()
                Toast.makeText(activity, "Video redaction failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } finally {
            if (!outputHandedToWorkspace) tempRedactedFile.delete()
            withContext(NonCancellable + Dispatchers.Main) {
                progressDialog.dismiss()
            }
        }
    }
}
