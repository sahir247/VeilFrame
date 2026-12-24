package com.veilframe.app.tools

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.veilframe.app.storage.ActiveCacheDirectory
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.cleaner.CleanerBadgeTone
import com.veilframe.app.ui.compose.cleaner.MediaCleanerUiState
import kotlin.math.round

/**
 * Manages per-tool session states and projects them directly into the M3 Expressive Compose
 * [MediaCleanerUiState] backing Video Cleaner, Image Cleaner, Code Bundler, and Folder Scanner.
 */
class ToolSessionManager(
    private val activity: AppCompatActivity,
    private val safStorageManager: SafStorageManager,
    private val onLog: (String) -> Unit,
) {
    private val workspaces = mutableMapOf<ToolMode, ActiveCacheDirectory>()

    init {
        activity.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                workspaces.values.forEach { it.close() }
                workspaces.clear()
            }
        })
    }

    /** Keep each tool's unsaved result available while visiting other workspaces. */
    internal fun beginRun(): ActiveCacheDirectory {
        val next = ActiveCacheDirectory()
        workspaces.put(currentToolMode, next)?.close()
        return next
    }

    // Persistent tool session states with smart defaults
    val toolStates: MutableMap<ToolMode, ToolSessionState> = mutableMapOf(
        ToolMode.AI_BUNDLE to ToolSessionState(
            primaryOptionIndex = 1, // 64K
            formatOptionIndex = 0,  // .aibundle
            switch1Checked = true,  // Mask secrets
            switch2Checked = true,  // Exclude tests
            switch3Checked = true,  // Compress manifests
        ),
        ToolMode.VIDEO_CLEANER to ToolSessionState(
            primaryOptionIndex = 0, // Standard
            formatOptionIndex = 0,  // Auto
            switch1Checked = true,  // Strip EXIF
            switch2Checked = false, // Audio stripping OFF by default
            switch3Checked = true,  // Re-encode bitstream
        ),
        ToolMode.IMAGE_CLEANER to ToolSessionState(
            primaryOptionIndex = 0, // Stealth (2-Stage)
            formatOptionIndex = 0,  // Auto
            switch1Checked = true,  // Strip EXIF
            switch2Checked = true,  // PRNU perturbation
            switch3Checked = true,  // Clean IJG re-encode
        ),
        ToolMode.FOLDER_SCANNER to ToolSessionState(
            primaryOptionIndex = 0, // Quick Audit
            formatOptionIndex = 0,  // HTML
            switch1Checked = true,  // Recursive scan
            switch2Checked = false, // SHA-256 OFF by default
            switch3Checked = false, // Secret detection OFF in quick audit
        ),
        ToolMode.IMAGE_COMPRESSOR to ToolSessionState(primaryOptionIndex = 0, formatOptionIndex = 0),
        ToolMode.VIDEO_COMPRESSOR to ToolSessionState(primaryOptionIndex = 0, formatOptionIndex = 0),
        ToolMode.IMAGE_UPSCALER to ToolSessionState(primaryOptionIndex = 0, formatOptionIndex = 0),
    )

    var currentToolMode: ToolMode = ToolMode.AI_BUNDLE

    val isComposeCleanerMode: Boolean
        get() = currentToolMode in setOf(
            ToolMode.VIDEO_CLEANER,
            ToolMode.IMAGE_CLEANER,
            ToolMode.AI_BUNDLE,
            ToolMode.FOLDER_SCANNER,
        )

    /** Declarative state backing the Compose M3 Expressive cleaner/bundler/scanner workspace. */
    var cleanerComposeState: MediaCleanerUiState by mutableStateOf(MediaCleanerUiState())
        private set

    private var cleanerProgressIndeterminate: Boolean = false

    val currentState: ToolSessionState
        get() = toolStates.getOrPut(currentToolMode) { ToolSessionState() }

    fun selectPrimaryOption(index: Int) {
        currentState.primaryOptionIndex = index.coerceAtLeast(0)
        if (currentToolMode == ToolMode.FOLDER_SCANNER) {
            when (currentState.primaryOptionIndex) {
                0 -> {
                    currentState.switch1Checked = true
                    currentState.switch2Checked = false
                    currentState.switch3Checked = false
                }
                1 -> {
                    currentState.switch1Checked = true
                    currentState.switch2Checked = true
                    currentState.switch3Checked = true
                }
                2 -> {
                    currentState.switch1Checked = true
                    currentState.switch2Checked = true
                    currentState.switch3Checked = false
                }
            }
        }
        syncCleanerComposeState()
    }

    fun setBundleFullDepth(checked: Boolean) {
        currentState.bundleFullDepth = checked
        syncCleanerComposeState()
    }

    fun stepBundleDepth(delta: Int) {
        currentState.bundleCustomDepth = (currentState.bundleCustomDepth + delta).coerceIn(1, 100)
        syncCleanerComposeState()
    }

    fun selectFormatOption(index: Int) {
        currentState.formatOptionIndex = index.coerceAtLeast(0)
        syncCleanerComposeState()
    }

    fun setSwitchOption(slot: Int, checked: Boolean) {
        when (slot) {
            1 -> currentState.switch1Checked = checked
            2 -> currentState.switch2Checked = checked
            3 -> currentState.switch3Checked = checked
        }
        syncCleanerComposeState()
    }

    fun setCleanerSliderValue(value: Float) {
        val clamped = when (currentToolMode) {
            ToolMode.VIDEO_CLEANER -> round(value).coerceIn(18f, 36f)
            ToolMode.IMAGE_CLEANER -> (round(value / 5f) * 5f).coerceIn(50f, 100f)
            else -> value
        }
        currentState.sliderValue = clamped
        syncCleanerComposeState()
    }

    fun updateCleanerProgress(percent: Int, details: String, indeterminate: Boolean) {
        currentState.progressPercent = percent.coerceIn(0, 100)
        currentState.progressDetailsText = details
        cleanerProgressIndeterminate = indeterminate
        syncCleanerComposeState()
    }

    fun appendCleanerLog(line: String) {
        if (!isComposeCleanerMode) return
        val existing = currentState.consoleLogs
        currentState.consoleLogs = if (existing.isBlank()) line else "$existing\n$line"
        syncCleanerComposeState()
    }

    fun syncCleanerComposeState() {
        if (!isComposeCleanerMode) return
        val s = currentState
        val isVideo = currentToolMode == ToolMode.VIDEO_CLEANER
        val isImage = currentToolMode == ToolMode.IMAGE_CLEANER
        val isBundle = currentToolMode == ToolMode.AI_BUNDLE
        val isBusy = s.jobState in setOf(
            JobState.PREPARING,
            JobState.SCANNING,
            JobState.PROCESSING,
            JobState.FINALIZING,
        )
        val hasResult = s.jobState == JobState.COMPLETE && s.lastGeneratedFile?.exists() == true
        val outputStale = hasResult && s.isOutputStale(currentToolMode)
        val hasFreshResult = hasResult && !outputStale
        val showSlider = isVideo || isImage
        val sliderMin = if (isVideo) 18f else 50f
        val sliderMax = if (isVideo) 36f else 100f
        val sliderSteps = if (isVideo) 17 else 9
        val sliderVal = s.sliderValue.coerceIn(sliderMin, sliderMax)

        // Completed summaries MUST describe the exact options stored on outputRevision, never live switches.
        val summaryOpts = if (hasFreshResult) s.outputRevision?.options else null
        val sumPrimary = summaryOpts?.primaryOptionIndex ?: s.primaryOptionIndex
        val sumSw1 = summaryOpts?.switch1Checked ?: s.switch1Checked
        val sumSw2 = summaryOpts?.switch2Checked ?: s.switch2Checked
        val sumSw3 = summaryOpts?.switch3Checked ?: s.switch3Checked
        val sumFullDepth = summaryOpts?.bundleFullDepth ?: s.bundleFullDepth
        val sumCustomDepth = summaryOpts?.bundleCustomDepth ?: s.bundleCustomDepth

        val impact = buildImpactSnapshot(
            mode = currentToolMode,
            hasFreshResult = hasFreshResult,
            sumPrimary = sumPrimary,
            sumSw1 = sumSw1,
            sumSw2 = sumSw2,
            sumSw3 = sumSw3,
            sumFullDepth = sumFullDepth,
            sumCustomDepth = sumCustomDepth,
        )

        val targetDetails = if (s.selectedUri != null) {
            s.targetDetailsOverride ?: if (s.isFolderSelected) {
                "${s.targetFileCount} files • ${safStorageManager.formatBytes(s.targetTotalBytes)}"
            } else {
                safStorageManager.formatBytes(s.targetTotalBytes)
            }
        } else {
            ""
        }
        val execLabel = when {
            isBusy -> "Cancel"
            outputStale -> "Apply changes"
            s.jobState == JobState.COMPLETE -> "Adjust settings"
            s.selectedUri == null -> "Select target"
            else -> getToolExecuteText(currentToolMode)
        }
        val resultFile = s.lastGeneratedFile?.takeIf { hasResult }
        val resultCanPreviewMarkdown = resultFile != null && !outputStale && (
            resultFile.extension.equals("md", ignoreCase = true) ||
                resultFile.extension.equals("markdown", ignoreCase = true)
            )
        val resultDetails = if (resultFile != null) {
            s.resultDetailsOverride
                ?: "${safStorageManager.formatBytes(resultFile.length())} • ${resultFile.extension.uppercase()}"
        } else {
            null
        }

        cleanerComposeState = MediaCleanerUiState(
            mode = currentToolMode,
            title = getToolTitle(currentToolMode),
            subtitle = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Metadata & noise control"
                ToolMode.IMAGE_CLEANER -> "EXIF & pixel sanitization"
                ToolMode.AI_BUNDLE -> "Local LLM context bundles"
                ToolMode.FOLDER_SCANNER -> "Structure & duplicate audit"
                else -> ""
            },
            folderPickLabel = if (isBundle) "Project" else "Folder",
            filePickLabel = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Video"
                ToolMode.IMAGE_CLEANER -> "Image"
                else -> "File"
            },
            targetSelected = s.selectedUri != null,
            targetIsFolder = s.isFolderSelected,
            targetPath = s.selectedPathDisplay,
            targetDetails = targetDetails,
            showSlider = showSlider,
            sliderLabel = if (isVideo) "CRF (lower = sharper)" else "Quality",
            sliderValue = sliderVal,
            sliderMin = sliderMin,
            sliderMax = sliderMax,
            sliderSteps = sliderSteps,
            sliderReadout = if (isVideo) "CRF ${sliderVal.toInt()}" else "${sliderVal.toInt()}%",
            showDepthControl = isBundle,
            bundleFullDepth = s.bundleFullDepth,
            bundleCustomDepth = s.bundleCustomDepth,
            presetHeader = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Noise treatment"
                ToolMode.IMAGE_CLEANER -> "Preset"
                ToolMode.AI_BUNDLE -> "Token budget"
                ToolMode.FOLDER_SCANNER -> "Scan mode"
                else -> "Preset"
            },
            presetOptions = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> listOf("Standard", "High", "Stealth", "None")
                ToolMode.IMAGE_CLEANER -> listOf("Stealth", "Remap", "High", "Metadata")
                ToolMode.AI_BUNDLE -> BundleBudgetOptions.choices.map { it.label }
                ToolMode.FOLDER_SCANNER -> listOf("Quick", "Deep", "Duplicates")
                else -> emptyList()
            },
            selectedPresetIndex = s.primaryOptionIndex,
            formatHeader = when (currentToolMode) {
                ToolMode.AI_BUNDLE -> "Bundle format"
                ToolMode.FOLDER_SCANNER -> "Report format"
                else -> "Format"
            },
            formatOptions = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> listOf("Auto", "MP4", "MKV", "WebM")
                ToolMode.IMAGE_CLEANER -> listOf("Auto", "JPEG", "PNG", "WebP", "BMP", "TIFF", "GIF", "HEIF")
                ToolMode.AI_BUNDLE -> listOf(".aibundle", "Markdown", "JSON")
                ToolMode.FOLDER_SCANNER -> listOf("HTML", "JSON", "Markdown", "CSV", "TXT", "ZIP")
                else -> emptyList()
            },
            selectedFormatIndex = s.formatOptionIndex,
            switch1Title = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Strip EXIF & GPS"
                ToolMode.IMAGE_CLEANER -> "Strip EXIF & maker notes"
                ToolMode.AI_BUNDLE -> "Mask secrets & API keys"
                ToolMode.FOLDER_SCANNER -> "Recursive scan"
                else -> ""
            },
            switch1Desc = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "GPS, device serials, timestamps"
                ToolMode.IMAGE_CLEANER -> "Location, camera info, timestamps"
                ToolMode.AI_BUNDLE -> "Heuristic redaction; review before sharing"
                ToolMode.FOLDER_SCANNER -> "Include nested folders"
                else -> ""
            },
            switch1Checked = s.switch1Checked,
            switch2Title = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Strip audio track"
                ToolMode.IMAGE_CLEANER -> "Neural & geometric perturbation"
                ToolMode.AI_BUNDLE -> "Exclude tests & fixtures"
                ToolMode.FOLDER_SCANNER -> "SHA-256 hashing"
                else -> ""
            },
            switch2Desc = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Off keeps audio (tags scrubbed)"
                ToolMode.IMAGE_CLEANER -> "VeilNet-Nano + remap"
                ToolMode.AI_BUNDLE -> "Skip test suites and mocks"
                ToolMode.FOLDER_SCANNER -> "For duplicate detection"
                else -> ""
            },
            switch2Checked = s.switch2Checked,
            switch3Title = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Re-encode bitstream"
                ToolMode.IMAGE_CLEANER -> "Clean IJG re-encode"
                ToolMode.AI_BUNDLE -> "Compress lockfiles"
                ToolMode.FOLDER_SCANNER -> "Detect secrets"
                else -> ""
            },
            switch3Desc = when (currentToolMode) {
                ToolMode.VIDEO_CLEANER -> "Temporal dither & asymmetric scale"
                ToolMode.IMAGE_CLEANER -> "Purges vendor quant tables"
                ToolMode.AI_BUNDLE -> "Condense package/cargo/poetry locks"
                ToolMode.FOLDER_SCANNER -> "Heuristic token scan"
                else -> ""
            },
            switch3Checked = s.switch3Checked,
            privacyBadge = impact.badge,
            privacyBadgeTone = impact.tone,
            privacyImpact1 = impact.i1,
            privacyImpact2 = impact.i2,
            privacyImpact3 = impact.i3,
            jobState = s.jobState,
            statusMessage = s.statusMessage,
            progressPercent = s.progressPercent,
            progressIndeterminate = cleanerProgressIndeterminate,
            progressDetails = s.progressDetailsText,
            resultName = resultFile?.name,
            resultDetails = resultDetails,
            resultCanPreviewMarkdown = resultCanPreviewMarkdown,
            outputStale = outputStale,
            consoleLogs = if (s.jobState == JobState.IDLE && s.consoleLogs.trim() == "[SYS] Ready for execution.") "" else s.consoleLogs,
            executeLabel = execLabel,
        )
    }

    private fun buildImpactSnapshot(
        mode: ToolMode,
        hasFreshResult: Boolean,
        sumPrimary: Int,
        sumSw1: Boolean,
        sumSw2: Boolean,
        sumSw3: Boolean,
        sumFullDepth: Boolean,
        sumCustomDepth: Int,
    ): CleanerImpactSnapshot = when (mode) {
        ToolMode.VIDEO_CLEANER -> {
            val noiseLevel = when (sumPrimary) {
                0 -> "Standard"
                1 -> "High"
                2 -> "Stealth"
                else -> "None"
            }
            val enabled = noiseLevel != "None"
            CleanerImpactSnapshot(
                badge = if (enabled) "$noiseLevel noise" else "No noise",
                tone = if (enabled) CleanerBadgeTone.PASS else CleanerBadgeTone.NEUTRAL,
                i1 = if (sumSw1) {
                    if (hasFreshResult) "• Camera EXIF, GPS & serials purged" else "• Will purge camera EXIF, GPS & serials"
                } else {
                    if (hasFreshResult) "• EXIF & GPS retained" else "• Will retain EXIF & GPS"
                },
                i2 = if (sumSw2) {
                    if (hasFreshResult) "• Audio stream stripped" else "• Will strip audio stream"
                } else {
                    if (hasFreshResult) "• Audio preserved (tags scrubbed)" else "• Will keep audio (tags scrubbed)"
                },
                i3 = if (sumSw3) {
                    if (hasFreshResult) "• Bitstream repacked with dithering" else "• Will repack bitstream with dithering"
                } else {
                    if (hasFreshResult) "• Remuxed without pixel change" else "• Will remux without pixel change"
                },
            )
        }
        ToolMode.IMAGE_CLEANER -> {
            val modeLabel = when (sumPrimary) {
                0 -> "Stealth"
                1 -> "Remap"
                2 -> "High"
                else -> "Metadata only"
            }
            val metaOnly = sumPrimary == 3
            CleanerImpactSnapshot(
                badge = modeLabel,
                tone = if (metaOnly) CleanerBadgeTone.NEUTRAL else CleanerBadgeTone.PASS,
                i1 = if (sumSw1) {
                    if (hasFreshResult) "• EXIF, GPS & maker notes scrubbed" else "• Will scrub EXIF, GPS & maker notes"
                } else {
                    if (hasFreshResult) "• EXIF retained" else "• Will retain EXIF"
                },
                i2 = if (sumSw2) {
                    if (hasFreshResult) "• VeilNet-Nano + remap (PRNU not independently verified)" else "• Will apply VeilNet-Nano + remap (PRNU not verified)"
                } else {
                    if (hasFreshResult) "• Perturbation skipped" else "• Will skip perturbation"
                },
                i3 = if (sumSw3) {
                    if (hasFreshResult) "• Clean IJG re-encode" else "• Will run clean IJG re-encode"
                } else {
                    if (hasFreshResult) "• Container re-encode skipped" else "• Will skip container re-encode"
                },
            )
        }
        ToolMode.AI_BUNDLE -> {
            val masked = sumSw1
            CleanerImpactSnapshot(
                badge = if (masked) "Masked" else "Unmasked",
                tone = if (masked) CleanerBadgeTone.PASS else CleanerBadgeTone.WARN,
                i1 = if (masked) {
                    if (hasFreshResult) "• Heuristic secret masking applied" else "• Will apply heuristic secret masking"
                } else {
                    if (hasFreshResult) "• Raw credentials unmasked" else "• Will leave raw credentials unmasked"
                },
                i2 = if (sumSw2) {
                    if (hasFreshResult) "• Tests, mocks & fixtures excluded" else "• Will exclude tests, mocks & fixtures"
                } else {
                    if (hasFreshResult) "• Full directory included" else "• Will include full directory"
                },
                i3 = if (sumFullDepth) {
                    if (hasFreshResult) "• Full recursion depth used" else "• Will scan full recursion depth"
                } else {
                    if (hasFreshResult) "• Max depth $sumCustomDepth used" else "• Will cap recursion at depth $sumCustomDepth"
                },
            )
        }
        ToolMode.FOLDER_SCANNER -> {
            val modeLabel = when (sumPrimary) {
                0 -> "Quick Audit"
                1 -> "Deep Audit"
                else -> "Duplicates"
            }
            CleanerImpactSnapshot(
                badge = modeLabel,
                tone = if (sumPrimary == 0) CleanerBadgeTone.NEUTRAL else CleanerBadgeTone.PASS,
                i1 = if (sumSw1) {
                    if (hasFreshResult) "• Recursive traversal completed" else "• Will traverse subfolders recursively"
                } else {
                    if (hasFreshResult) "• Top-level only" else "• Will scan top-level only"
                },
                i2 = if (sumSw2 || sumPrimary == 2) {
                    if (hasFreshResult) "• SHA-256 hashing applied" else "• Will compute SHA-256 hashes"
                } else {
                    if (hasFreshResult) "• Hashing skipped" else "• Will skip SHA-256 hashing"
                },
                i3 = if (sumSw3) {
                    if (hasFreshResult) "• Heuristic secret scan applied" else "• Will run heuristic secret scan"
                } else {
                    if (hasFreshResult) "• Secret scan skipped" else "• Will skip secret scan"
                },
            )
        }
        else -> CleanerImpactSnapshot("", CleanerBadgeTone.NEUTRAL, "", "", "")
    }

    private data class CleanerImpactSnapshot(
        val badge: String,
        val tone: CleanerBadgeTone,
        val i1: String,
        val i2: String,
        val i3: String,
    )

    fun saveCurrentToolState() {
        val state = currentState
        val prefs = activity.getSharedPreferences("veilframe_tool_prefs", Context.MODE_PRIVATE)
        prefs.edit {
            putInt("${currentToolMode.name}_primary", state.primaryOptionIndex)
            putInt("${currentToolMode.name}_format", state.formatOptionIndex)
            putBoolean("${currentToolMode.name}_switch1", state.switch1Checked)
            putBoolean("${currentToolMode.name}_switch2", state.switch2Checked)
            putBoolean("${currentToolMode.name}_switch3", state.switch3Checked)
            putFloat("${currentToolMode.name}_slider", state.sliderValue)
            if (currentToolMode == ToolMode.AI_BUNDLE) {
                putBoolean("AI_BUNDLE_full_depth", state.bundleFullDepth)
                putInt("AI_BUNDLE_custom_depth", state.bundleCustomDepth)
            }
        }
    }

    fun restoreToolState(state: ToolSessionState) {
        val prefs = activity.getSharedPreferences("veilframe_tool_prefs", Context.MODE_PRIVATE)
        if (prefs.contains("${currentToolMode.name}_primary")) {
            state.primaryOptionIndex = prefs.getInt("${currentToolMode.name}_primary", state.primaryOptionIndex)
            state.formatOptionIndex = prefs.getInt("${currentToolMode.name}_format", state.formatOptionIndex)
            state.switch1Checked = prefs.getBoolean("${currentToolMode.name}_switch1", state.switch1Checked)
            state.switch2Checked = prefs.getBoolean("${currentToolMode.name}_switch2", state.switch2Checked)
            state.switch3Checked = prefs.getBoolean("${currentToolMode.name}_switch3", state.switch3Checked)
            state.sliderValue = prefs.getFloat("${currentToolMode.name}_slider", state.sliderValue)
        }
        when (currentToolMode) {
            ToolMode.AI_BUNDLE -> {
                state.bundleFullDepth = prefs.getBoolean("AI_BUNDLE_full_depth", state.bundleFullDepth)
                state.bundleCustomDepth = prefs.getInt("AI_BUNDLE_custom_depth", state.bundleCustomDepth)
            }
            ToolMode.VIDEO_CLEANER -> {
                val clamped = state.sliderValue.coerceIn(18f, 36f)
                state.sliderValue = if (state.sliderValue < 18f || state.sliderValue > 36f) 23f else clamped
            }
            ToolMode.IMAGE_CLEANER -> {
                val clamped = state.sliderValue.coerceIn(50f, 100f)
                state.sliderValue = if (state.sliderValue < 50f || state.sliderValue > 100f) 90f else clamped
            }
            else -> Unit
        }
        syncCleanerComposeState()
    }

    fun getToolTitle(mode: ToolMode): String = when (mode) {
        ToolMode.AI_BUNDLE -> "Code Bundler"
        ToolMode.VIDEO_CLEANER -> "Video Cleaner"
        ToolMode.IMAGE_CLEANER -> "Image Cleaner"
        ToolMode.FOLDER_SCANNER -> "Folder Scanner"
        ToolMode.IMAGE_COMPRESSOR -> "Image Studio"
        ToolMode.VIDEO_COMPRESSOR -> "Video Studio"
        ToolMode.IMAGE_UPSCALER -> "Image Upscaler"
    }

    fun getToolExecuteText(mode: ToolMode): String = when (mode) {
        ToolMode.AI_BUNDLE -> "Generate AI bundle"
        ToolMode.VIDEO_CLEANER -> "Sanitize video"
        ToolMode.IMAGE_CLEANER -> "Scrub image metadata"
        ToolMode.FOLDER_SCANNER -> "Start forensic audit"
        ToolMode.IMAGE_COMPRESSOR -> "Compress image"
        ToolMode.VIDEO_COMPRESSOR -> "Compress video"
        ToolMode.IMAGE_UPSCALER -> "Upscale image"
    }

    fun configureToolUI(mode: ToolMode) {
        currentToolMode = mode
        when (mode) {
            ToolMode.VIDEO_CLEANER -> {
                val clamped = currentState.sliderValue.coerceIn(18f, 36f)
                currentState.sliderValue = if (currentState.sliderValue < 18f || currentState.sliderValue > 36f) 23f else clamped
                syncCleanerComposeState()
            }
            ToolMode.IMAGE_CLEANER -> {
                val clamped = currentState.sliderValue.coerceIn(50f, 100f)
                currentState.sliderValue = if (currentState.sliderValue < 50f || currentState.sliderValue > 100f) 90f else clamped
                syncCleanerComposeState()
            }
            ToolMode.AI_BUNDLE,
            ToolMode.FOLDER_SCANNER,
            -> syncCleanerComposeState()
            ToolMode.IMAGE_COMPRESSOR,
            ToolMode.VIDEO_COMPRESSOR,
            ToolMode.IMAGE_UPSCALER,
            -> Unit
        }
    }

    fun clearSelectedTarget(logMessage: Boolean = true) {
        workspaces.remove(currentToolMode)?.close()
        val state = currentState
        state.targetRevision++
        state.selectedUri = null
        state.selectedPathDisplay = "No file or folder selected"
        state.isFolderSelected = false
        state.targetFileCount = 0
        state.targetTotalBytes = 0L
        state.targetDetailsOverride = null
        state.lastGeneratedFile = null
        state.outputRevision = null
        state.resultDetailsOverride = null
        updateCleanerProgress(0, "", indeterminate = false)
        updateJobState(JobState.IDLE, "Ready for execution.")
        if (logMessage) {
            onLog("[TARGET] Target selection cleared.")
        }
    }

    fun clearCurrentTool() {
        clearSelectedTarget(logMessage = false)
    }

    fun updateTargetCardUI(@Suppress("UNUSED_PARAMETER") state: ToolSessionState) {
        syncCleanerComposeState()
    }

    fun updatePrimaryActionDock(@Suppress("UNUSED_PARAMETER") state: ToolSessionState) {
        syncCleanerComposeState()
    }

    fun updatePrivacySummaryUI() {
        syncCleanerComposeState()
    }

    fun updateJobState(state: JobState, statusMessage: String = "") {
        val toolState = currentState
        toolState.jobState = state
        if (statusMessage.isNotEmpty()) {
            toolState.statusMessage = statusMessage
        }
        if (state == JobState.COMPLETE || state == JobState.FAILED || state == JobState.CANCELLED || state == JobState.IDLE) {
            cleanerProgressIndeterminate = false
        }
        syncCleanerComposeState()
    }

    fun getSelectedOptionIndex(): Int = currentState.primaryOptionIndex

    fun getSelectedFormatIndex(): Int = currentState.formatOptionIndex
}
