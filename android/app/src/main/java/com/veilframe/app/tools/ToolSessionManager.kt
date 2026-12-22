package com.veilframe.app.tools

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.veilframe.app.R
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.databinding.*
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.cleaner.CleanerBadgeTone
import com.veilframe.app.ui.compose.cleaner.MediaCleanerUiState
import com.veilframe.app.ui.motion.ExpressiveMotion

/**
 * Manages per-tool session states, parameter configuration chips,
 * options switches, target card binding, and privacy impact summaries.
 */
class ToolSessionManager(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val safStorageManager: SafStorageManager,
    private val onLog: (String) -> Unit,
    private val onOpenFilePicker: () -> Unit
) {
    // Persistent tool session states with smart defaults
    val toolStates: MutableMap<ToolMode, ToolSessionState> = mutableMapOf(
        ToolMode.AI_BUNDLE to ToolSessionState(
            primaryOptionIndex = 1, // 64K
            formatOptionIndex = 0,  // .aibundle by default!
            switch1Checked = true,  // Mask secrets
            switch2Checked = true,  // Exclude tests
            switch3Checked = true   // Compress manifests
        ),
        ToolMode.VIDEO_CLEANER to ToolSessionState(
            primaryOptionIndex = 0, // Standard
            formatOptionIndex = 0,  // Original / Auto
            switch1Checked = true,  // Strip EXIF
            switch2Checked = false, // Audio stripping OFF by default!
            switch3Checked = true   // Re-encode bitstream
        ),
        ToolMode.IMAGE_CLEANER to ToolSessionState(
            primaryOptionIndex = 0, // Stealth (2-Stage)
            formatOptionIndex = 0,  // Original / Auto
            switch1Checked = true,  // Strip EXIF
            switch2Checked = true,  // PRNU Sensor Pattern Defense
            switch3Checked = true   // Clean IJG Re-Encode
        ),
        ToolMode.FOLDER_SCANNER to ToolSessionState(
            primaryOptionIndex = 0, // Quick Audit
            formatOptionIndex = 0,  // HTML
            switch1Checked = true,  // Recursive scan
            switch2Checked = false, // SHA-256 OFF by default
            switch3Checked = false  // Secret detection OFF in quick audit
        ),
        ToolMode.IMAGE_COMPRESSOR to ToolSessionState(
            primaryOptionIndex = 0,
            formatOptionIndex = 0
        ),
        ToolMode.VIDEO_COMPRESSOR to ToolSessionState(
            primaryOptionIndex = 0,
            formatOptionIndex = 0
        ),
        ToolMode.IMAGE_UPSCALER to ToolSessionState(
            primaryOptionIndex = 0,
            formatOptionIndex = 0
        )
    )

    var currentToolMode: ToolMode = ToolMode.AI_BUNDLE

    val isComposeCleanerMode: Boolean
        get() = currentToolMode in setOf(
            ToolMode.VIDEO_CLEANER,
            ToolMode.IMAGE_CLEANER,
            ToolMode.AI_BUNDLE,
            ToolMode.FOLDER_SCANNER,
        )

    /** Declarative state backing the Compose M3 Expressive Video & Image Cleaner workspace. */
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
        if (!isComposeCleanerMode) selectChipByIndex(binding.chipGroupPrimaryOptions, index)
        updatePrivacySummaryUI()
        syncCleanerComposeState()
    }

    fun setBundleFullDepth(checked: Boolean) {
        currentState.bundleFullDepth = checked
        if (!isComposeCleanerMode) {
            binding.switchBundleFullDepth.isChecked = checked
        }
        updatePrivacySummaryUI()
        syncCleanerComposeState()
    }

    fun stepBundleDepth(delta: Int) {
        val next = (currentState.bundleCustomDepth + delta).coerceIn(1, 100)
        currentState.bundleCustomDepth = next
        if (!isComposeCleanerMode) {
            binding.etBundleCustomDepth.setText(next.toString())
        }
        updatePrivacySummaryUI()
        syncCleanerComposeState()
    }

    fun selectFormatOption(index: Int) {
        currentState.formatOptionIndex = index.coerceAtLeast(0)
        if (!isComposeCleanerMode) selectChipByIndex(binding.chipGroupFormat, index)
        updatePrivacySummaryUI()
        syncCleanerComposeState()
    }

    fun setSwitchOption(slot: Int, checked: Boolean) {
        when (slot) {
            1 -> currentState.switch1Checked = checked
            2 -> currentState.switch2Checked = checked
            3 -> currentState.switch3Checked = checked
        }
        if (!isComposeCleanerMode) {
            when (slot) {
                1 -> binding.switchOption1.isChecked = checked
                2 -> binding.switchOption2.isChecked = checked
                3 -> binding.switchOption3.isChecked = checked
            }
        }
        updatePrivacySummaryUI()
        syncCleanerComposeState()
    }

    fun setCleanerSliderValue(value: Float) {
        val clamped = when (currentToolMode) {
            ToolMode.VIDEO_CLEANER -> kotlin.math.round(value).coerceIn(18f, 36f)
            ToolMode.IMAGE_CLEANER -> (kotlin.math.round(value / 5f) * 5f).coerceIn(50f, 100f)
            else -> value
        }
        currentState.sliderValue = clamped
        syncCleanerComposeState()
    }

    fun updateCleanerProgress(percent: Int, details: String, indeterminate: Boolean) {
        currentState.progressPercent = percent.coerceIn(0, 100)
        currentState.progressDetailsText = details
        cleanerProgressIndeterminate = indeterminate
        if (!isComposeCleanerMode) {
            binding.progressIndicator.visibility = View.VISIBLE
            binding.progressIndicator.isIndeterminate = indeterminate
            if (!indeterminate) binding.progressIndicator.progress = currentState.progressPercent
            binding.tvProgressDetails.text = details
        }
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

        val impact = when (currentToolMode) {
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

        val targetDetails = if (s.selectedUri != null) {
            if (s.isFolderSelected) "${s.targetFileCount} files • ${safStorageManager.formatBytes(s.targetTotalBytes)}"
            else safStorageManager.formatBytes(s.targetTotalBytes)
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

    private data class CleanerImpactSnapshot(
        val badge: String,
        val tone: CleanerBadgeTone,
        val i1: String,
        val i2: String,
        val i3: String,
    )

    fun init() {
        binding.chipGroupPrimaryOptions.setOnCheckedStateChangeListener { _, _ ->
            currentState.primaryOptionIndex = getSelectedOptionIndex()
            updatePrivacySummaryUI()
        }
        binding.chipGroupFormat.setOnCheckedStateChangeListener { _, _ ->
            currentState.formatOptionIndex = getSelectedFormatIndex()
            updatePrivacySummaryUI()
        }
        binding.switchOption1.setOnCheckedChangeListener { _, isChecked ->
            currentState.switch1Checked = isChecked
            updatePrivacySummaryUI()
        }
        binding.switchOption2.setOnCheckedChangeListener { _, isChecked ->
            currentState.switch2Checked = isChecked
            updatePrivacySummaryUI()
        }
        binding.switchOption3.setOnCheckedChangeListener { _, isChecked ->
            currentState.switch3Checked = isChecked
            updatePrivacySummaryUI()
        }
        binding.sliderToolIntensity.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                binding.sliderToolIntensity.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            currentState.sliderValue = value
            if (currentToolMode == ToolMode.IMAGE_CLEANER) {
                binding.tvToolSliderValue.text = "${value.toInt()}%"
            } else if (currentToolMode == ToolMode.VIDEO_CLEANER) {
                binding.tvToolSliderValue.text = "CRF ${value.toInt()}"
            }
        }

        binding.switchBundleFullDepth.setOnCheckedChangeListener { _, isChecked ->
            currentState.bundleFullDepth = isChecked
            binding.btnBundleDepthDecrement.isEnabled = !isChecked
            binding.btnBundleDepthIncrement.isEnabled = !isChecked
            binding.etBundleCustomDepth.isEnabled = !isChecked
            binding.layoutBundleCustomDepthRow.alpha = if (isChecked) 0.5f else 1.0f
            updatePrivacySummaryUI()
        }
        binding.btnBundleDepthDecrement.setOnClickListener {
            val curr = binding.etBundleCustomDepth.text.toString().toIntOrNull() ?: 3
            if (curr > 1) {
                val newVal = curr - 1
                binding.etBundleCustomDepth.setText(newVal.toString())
                currentState.bundleCustomDepth = newVal
                updatePrivacySummaryUI()
            }
        }
        binding.btnBundleDepthIncrement.setOnClickListener {
            val curr = binding.etBundleCustomDepth.text.toString().toIntOrNull() ?: 3
            if (curr < 100) {
                val newVal = curr + 1
                binding.etBundleCustomDepth.setText(newVal.toString())
                currentState.bundleCustomDepth = newVal
                updatePrivacySummaryUI()
            }
        }

        ExpressiveMotion.applyTouchBounce(binding.btnPickFolder)
        ExpressiveMotion.applyTouchBounce(binding.btnPickFile)
        ExpressiveMotion.applyTouchBounce(binding.btnChangeTarget)
        ExpressiveMotion.applyTouchBounce(binding.btnClearTarget)
        ExpressiveMotion.applyTouchBounce(binding.btnExecute)
        ExpressiveMotion.applyTouchBounce(binding.btnExportResult)
        ExpressiveMotion.applyTouchBounce(binding.btnShareResult)
        ExpressiveMotion.applyTouchBounce(binding.btnResultSave)
        ExpressiveMotion.applyTouchBounce(binding.btnResultShare)
    }

    fun saveCurrentToolState() {
        val state = currentState
        if (!isComposeCleanerMode) {
            state.primaryOptionIndex = getSelectedOptionIndex()
            state.formatOptionIndex = getSelectedFormatIndex()
            state.switch1Checked = binding.switchOption1.isChecked
            state.switch2Checked = binding.switchOption2.isChecked
            state.switch3Checked = binding.switchOption3.isChecked
            state.sliderValue = binding.sliderToolIntensity.value
            state.consoleLogs = binding.tvConsoleLog.text.toString()
        }
        if (currentToolMode == ToolMode.AI_BUNDLE && !isComposeCleanerMode) {
            state.bundleFullDepth = binding.switchBundleFullDepth.isChecked
            state.bundleCustomDepth = binding.etBundleCustomDepth.text.toString().toIntOrNull() ?: 3
        }

        val prefs = activity.getSharedPreferences("veilframe_tool_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putInt("${currentToolMode.name}_primary", state.primaryOptionIndex)
            .putInt("${currentToolMode.name}_format", state.formatOptionIndex)
            .putBoolean("${currentToolMode.name}_switch1", state.switch1Checked)
            .putBoolean("${currentToolMode.name}_switch2", state.switch2Checked)
            .putBoolean("${currentToolMode.name}_switch3", state.switch3Checked)
            .putFloat("${currentToolMode.name}_slider", state.sliderValue)
        if (currentToolMode == ToolMode.AI_BUNDLE) {
            editor.putBoolean("AI_BUNDLE_full_depth", state.bundleFullDepth)
            editor.putInt("AI_BUNDLE_custom_depth", state.bundleCustomDepth)
        }
        editor.apply()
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
        if (currentToolMode == ToolMode.AI_BUNDLE) {
            state.bundleFullDepth = prefs.getBoolean("AI_BUNDLE_full_depth", state.bundleFullDepth)
            state.bundleCustomDepth = prefs.getInt("AI_BUNDLE_custom_depth", state.bundleCustomDepth)
            syncCleanerComposeState()
            return
        }
        if (currentToolMode == ToolMode.FOLDER_SCANNER) {
            syncCleanerComposeState()
            return
        }

        if (currentToolMode == ToolMode.VIDEO_CLEANER) {
            val clamped = state.sliderValue.coerceIn(18f, 36f)
            state.sliderValue = if (state.sliderValue < 18f || state.sliderValue > 36f) 23f else clamped
            syncCleanerComposeState()
            return
        }
        if (currentToolMode == ToolMode.IMAGE_CLEANER) {
            val clamped = state.sliderValue.coerceIn(50f, 100f)
            state.sliderValue = if (state.sliderValue < 50f || state.sliderValue > 100f) 90f else clamped
            syncCleanerComposeState()
            return
        }
        // Restore Target Card (Empty vs Mounted state)
        updateTargetCardUI(state)

        // Restore Options
        selectChipByIndex(binding.chipGroupPrimaryOptions, state.primaryOptionIndex)
        selectChipByIndex(binding.chipGroupFormat, state.formatOptionIndex)
        binding.switchOption1.isChecked = state.switch1Checked
        binding.switchOption2.isChecked = state.switch2Checked
        binding.switchOption3.isChecked = state.switch3Checked

        if (currentToolMode == ToolMode.IMAGE_CLEANER) {
            val clamped = state.sliderValue.coerceIn(50f, 100f)
            binding.sliderToolIntensity.value = clamped
            binding.tvToolSliderValue.text = "${clamped.toInt()}%"
        } else if (currentToolMode == ToolMode.VIDEO_CLEANER) {
            val clamped = state.sliderValue.coerceIn(18f, 36f)
            binding.sliderToolIntensity.value = clamped
            binding.tvToolSliderValue.text = "CRF ${clamped.toInt()}"
        }

        // Restore Privacy Summary
        updatePrivacySummaryUI()

        // Restore Primary Action Dock
        updatePrimaryActionDock(state)

        // Restore Telemetry & JobState
        updateJobState(state.jobState, state.statusMessage)
        binding.tvConsoleLog.text = state.consoleLogs
        binding.progressIndicator.progress = state.progressPercent
        binding.tvProgressDetails.text = state.progressDetailsText

        // Restore Result Card & Dock
        if (state.jobState == JobState.COMPLETE && state.lastGeneratedFile != null && state.lastGeneratedFile!!.exists()) {
            val file = state.lastGeneratedFile!!
            binding.cardResultSummary.visibility = View.VISIBLE
            binding.tvResultTitle.text = file.name
            binding.tvResultDetails.text =
                "${safStorageManager.formatBytes(file.length())} • ${file.extension.uppercase()} • Output ready in local cache"
            binding.btnExportResult.isEnabled = true
            binding.btnShareResult.isEnabled = true
            val isMarkdown =
                file.extension.equals("md", ignoreCase = true) || file.extension.equals("markdown", ignoreCase = true)
            binding.btnResultPreview.visibility = if (isMarkdown) View.VISIBLE else View.GONE
        } else {
            binding.cardResultSummary.visibility = View.GONE
            binding.btnResultPreview.visibility = View.GONE
            binding.btnExportResult.isEnabled = false
            binding.btnShareResult.isEnabled = false
        }
    }

    fun selectChipByIndex(group: ChipGroup, index: Int) {
        if (index in 0 until group.childCount) {
            val chip = group.getChildAt(index) as? Chip
            chip?.isChecked = true
        }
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
        updateUtilityWorkspaceHero(mode)
        binding.layoutBundleDepthControl.visibility = if (mode == ToolMode.AI_BUNDLE) View.VISIBLE else View.GONE
        when (mode) {
            ToolMode.AI_BUNDLE -> {
                syncCleanerComposeState()
            }

            ToolMode.VIDEO_CLEANER -> {
                val clamped = currentState.sliderValue.coerceIn(18f, 36f)
                currentState.sliderValue =
                    if (currentState.sliderValue < 18f || currentState.sliderValue > 36f) 23f else clamped
                syncCleanerComposeState()
            }

            ToolMode.IMAGE_CLEANER -> {
                val clamped = currentState.sliderValue.coerceIn(50f, 100f)
                currentState.sliderValue =
                    if (currentState.sliderValue < 50f || currentState.sliderValue > 100f) 90f else clamped
                syncCleanerComposeState()
            }

            ToolMode.FOLDER_SCANNER -> {
                syncCleanerComposeState()
            }

            ToolMode.IMAGE_COMPRESSOR,
            ToolMode.VIDEO_COMPRESSOR,
            ToolMode.IMAGE_UPSCALER -> {
                // Media Studio workspaces use dedicated layouts
            }
        }
    }

    /**
     * The four utility tools share one layout; update its entire introduction
     * on every mode switch rather than leaking the previous screen's identity.
     */
    private fun updateUtilityWorkspaceHero(mode: ToolMode) {
        val hero = binding.layoutToolWorkflow
        val (eyebrow, title, description, icon) = when (mode) {
            ToolMode.AI_BUNDLE -> UtilityHero(
                "Developer workspace", "Code Bundler",
                "Turn project files into locally prepared context bundles.",
                R.drawable.ic_tab_bundle
            )

            ToolMode.FOLDER_SCANNER -> UtilityHero(
                "File intelligence", "Folder Scanner",
                "Inspect structure, duplicates and optional secret indicators.",
                R.drawable.ic_tab_folder
            )

            ToolMode.IMAGE_CLEANER -> UtilityHero(
                "Image privacy", "Image Cleaner",
                "Control metadata removal and optional image transformations.",
                R.drawable.ic_tab_image
            )

            ToolMode.VIDEO_CLEANER -> UtilityHero(
                "VIDEO PRIVACY", "Video Cleaner",
                "Control video metadata, noise treatment and re-encoding.",
                R.drawable.ic_tab_video
            )

            else -> return
        }
        hero.tvToolHeroEyebrow.text = eyebrow
        hero.tvToolHeroTitle.text = title
        hero.tvToolHeroDescription.text = description
        hero.ivToolHeroIcon.setImageResource(icon)
    }

    private data class UtilityHero(
        val eyebrow: String,
        val title: String,
        val description: String,
        val icon: Int
    )

    /** Resolve active M3 overlay roles (Dynamic Color, accents, Dark, AMOLED). */
    private fun role(attr: Int, fallback: Int): Int =
        MaterialColors.getColor(activity, attr, activity.getColor(fallback))

    private fun createChipBackgroundStateList(): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(
            role(androidx.appcompat.R.attr.colorPrimary, R.color.vf_primary),
            role(com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.vf_surface_variant)
        )
    )

    private fun createChipTextStateList(): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(
            role(com.google.android.material.R.attr.colorOnPrimary, R.color.vf_on_primary),
            role(com.google.android.material.R.attr.colorOnSurface, R.color.vf_text_primary)
        )
    )

    private fun createExpressiveOptionChip(title: String, checked: Boolean): Chip {
        val density = activity.resources.displayMetrics.density
        val unselectedRadius = 12f * density
        val selectedRadius = 24f * density
        return Chip(activity).apply {
            text = title
            isCheckable = true
            isChecked = checked
            chipBackgroundColor = createChipBackgroundStateList()
            setTextColor(createChipTextStateList())
            chipStrokeWidth = 0f
            isCheckedIconVisible = false
            textSize = 13.5f
            minHeight = (44 * density).toInt()
            setEnsureMinTouchTargetSize(true)
            shapeAppearanceModel = shapeAppearanceModel.toBuilder()
                .setAllCornerSizes(if (checked) selectedRadius else unselectedRadius)
                .build()
            ExpressiveMotion.applyTouchBounce(this)
        }
    }

    private fun morphChipShape(chip: Chip, isChecked: Boolean) {
        val density = activity.resources.displayMetrics.density
        val target = (if (isChecked) 24f else 12f) * density
        if (ExpressiveMotion.isReducedMotion(activity)) {
            chip.shapeAppearanceModel = chip.shapeAppearanceModel.toBuilder().setAllCornerSizes(target).build()
            return
        }
        val start = (if (isChecked) 12f else 24f) * density
        android.animation.ValueAnimator.ofFloat(start, target).apply {
            duration = 180L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { anim ->
                val r = anim.animatedValue as Float
                chip.shapeAppearanceModel = chip.shapeAppearanceModel.toBuilder().setAllCornerSizes(r).build()
            }
            start()
        }
    }

    fun configureOptions(
        paramHeader: String,
        primaryLabel: String,
        primaryDesc: String,
        primaryChips: List<String>,
        primaryDefaultIndex: Int,
        formatLabel: String,
        formatDesc: String,
        formatChips: List<String>,
        formatDefaultIndex: Int,
        switch1Title: String,
        switch1Desc: String,
        switch1Checked: Boolean,
        switch2Title: String,
        switch2Desc: String,
        switch2Checked: Boolean,
        switch3Title: String,
        switch3Desc: String,
        switch3Checked: Boolean,
        executeText: String,
        onPrimaryChipSelected: ((Int) -> Unit)? = null
    ) {
        binding.tvParamHeader.text = paramHeader
        binding.tvPrimaryOptionTitle.text = primaryLabel
        binding.tvPrimaryOptionDesc.text = primaryDesc

        binding.chipGroupPrimaryOptions.removeAllViews()
        primaryChips.forEachIndexed { index, title ->
            val chip = createExpressiveOptionChip(title, checked = (index == primaryDefaultIndex)).apply {
                setOnCheckedChangeListener { buttonView, isChecked ->
                    morphChipShape(buttonView as Chip, isChecked)
                    if (isChecked) {
                        onPrimaryChipSelected?.invoke(index)
                    }
                }
            }
            binding.chipGroupPrimaryOptions.addView(chip)
        }

        binding.tvFormatOptionTitle.text = formatLabel
        binding.tvFormatOptionDesc.text = formatDesc

        binding.chipGroupFormat.removeAllViews()
        formatChips.forEachIndexed { index, format ->
            val chip = createExpressiveOptionChip(format, checked = (index == formatDefaultIndex)).apply {
                setOnCheckedChangeListener { buttonView, isChecked ->
                    morphChipShape(buttonView as Chip, isChecked)
                }
            }
            binding.chipGroupFormat.addView(chip)
        }

        binding.tvSwitch1Title.text = switch1Title
        binding.tvSwitch1Desc.text = switch1Desc
        binding.switchOption1.isChecked = switch1Checked

        binding.tvSwitch2Title.text = switch2Title
        binding.tvSwitch2Desc.text = switch2Desc
        binding.switchOption2.isChecked = switch2Checked

        binding.tvSwitch3Title.text = switch3Title
        binding.tvSwitch3Desc.text = switch3Desc
        binding.switchOption3.isChecked = switch3Checked

        binding.btnExecute.text = executeText
    }

    fun clearSelectedTarget(logMessage: Boolean = true) {
        val state = currentState
        state.targetRevision++
        state.selectedUri = null
        state.selectedPathDisplay = "No file or folder selected"
        state.isFolderSelected = false
        state.targetFileCount = 0
        state.targetTotalBytes = 0L
        state.lastGeneratedFile = null
        state.outputRevision = null
        state.resultDetailsOverride = null

        updateTargetCardUI(state)
        updatePrivacySummaryUI()
        updatePrimaryActionDock(state)

        binding.cardResultSummary.visibility = View.GONE
        binding.btnExportResult.isEnabled = false
        binding.btnShareResult.isEnabled = false
        binding.progressIndicator.progress = 0
        binding.progressIndicator.visibility = View.INVISIBLE
        binding.tvProgressDetails.text = ""
        updateJobState(JobState.IDLE, "Ready for execution.")

        if (logMessage) {
            onLog("[TARGET] Target selection cleared.")
        }
    }

    fun clearCurrentTool() {
        clearSelectedTarget(logMessage = false)
    }

    fun updateTargetCardUI(state: ToolSessionState) {
        if (isComposeCleanerMode) {
            syncCleanerComposeState()
            return
        }
        if (state.selectedUri != null) {
            binding.layoutTargetEmpty.visibility = View.GONE
            binding.layoutTargetMounted.visibility = View.VISIBLE
            binding.tvSelectedPath.text = state.selectedPathDisplay
            binding.tvSelectedPath.setTextColor(
                role(
                    com.google.android.material.R.attr.colorOnSurface,
                    R.color.vf_text_primary
                )
            )
            binding.tvTargetDetails.text = if (state.isFolderSelected) {
                "${state.targetFileCount} files • ${safStorageManager.formatBytes(state.targetTotalBytes)} • Ready"
            } else {
                "${safStorageManager.formatBytes(state.targetTotalBytes)} • Ready"
            }
            binding.tvTargetDetails.setTextColor(activity.getColor(R.color.vf_accent_green))
        } else {
            binding.layoutTargetEmpty.visibility = View.VISIBLE
            binding.layoutTargetMounted.visibility = View.GONE
        }
    }

    fun updatePrimaryActionDock(state: ToolSessionState) {
        if (isComposeCleanerMode) {
            syncCleanerComposeState()
            return
        }
        when (state.jobState) {
            JobState.PREPARING, JobState.SCANNING, JobState.PROCESSING, JobState.FINALIZING -> {
                binding.btnExecute.text = "Cancel processing"
                binding.btnExecute.setIconResource(R.drawable.ic_action_clear)
                binding.btnExecute.isEnabled = true
                binding.btnExecute.alpha = 1.0f
                binding.btnExportResult.isEnabled = false
                binding.btnShareResult.isEnabled = false
                binding.btnExportResult.visibility = android.view.View.GONE
                binding.btnShareResult.visibility = android.view.View.GONE
            }

            JobState.COMPLETE -> {
                binding.btnExecute.text = "Run another task"
                binding.btnExecute.setIconResource(R.drawable.ic_action_play)
                binding.btnExecute.isEnabled = true
                binding.btnExecute.alpha = 1.0f
                val hasValidOutput = (state.lastGeneratedFile != null && state.lastGeneratedFile!!.exists())
                binding.btnExportResult.isEnabled = hasValidOutput
                binding.btnShareResult.isEnabled = hasValidOutput
                binding.btnExportResult.visibility =
                    if (hasValidOutput) android.view.View.VISIBLE else android.view.View.GONE
                binding.btnShareResult.visibility =
                    if (hasValidOutput) android.view.View.VISIBLE else android.view.View.GONE
            }

            else -> {
                binding.btnExportResult.isEnabled = false
                binding.btnShareResult.isEnabled = false
                binding.btnExportResult.visibility = android.view.View.GONE
                binding.btnShareResult.visibility = android.view.View.GONE
                if (state.selectedUri == null) {
                    binding.btnExecute.text = "Select target to begin"
                    binding.btnExecute.setIconResource(R.drawable.ic_folder_pick)
                    binding.btnExecute.isEnabled = true
                    binding.btnExecute.alpha = 1.0f
                } else {
                    binding.btnExecute.text = getToolExecuteText(currentToolMode)
                    binding.btnExecute.setIconResource(R.drawable.ic_action_play)
                    binding.btnExecute.isEnabled = true
                    binding.btnExecute.alpha = 1.0f
                }
            }
        }
    }

    fun updatePrivacySummaryUI() {
        when (currentToolMode) {
            ToolMode.AI_BUNDLE -> {
                val maskingEnabled = binding.switchOption1.isChecked
                binding.tvPrivacyProfileBadge.text =
                    if (maskingEnabled) "Masked" else "Unmasked"
                binding.tvPrivacyProfileBadge.setTextColor(
                    activity.getColor(
                        if (maskingEnabled) R.color.vf_accent_green else R.color.vf_accent_amber
                    )
                )
                binding.tvPrivacyProfileBadge.setBackgroundResource(
                    if (maskingEnabled) R.drawable.bg_badge_pass else R.drawable.bg_badge_warn
                )
                binding.tvPrivacyImpact1.text =
                    if (binding.switchOption1.isChecked) "• Sensitive passwords, OpenAI/AWS tokens & credentials masked" else "• Raw credentials unmasked (masking disabled)"
                binding.tvPrivacyImpact2.text =
                    if (binding.switchOption2.isChecked) "• Test suites, mocks & fixtures excluded from context" else "• Full source directory included"
                binding.tvPrivacyImpact3.text =
                    if (binding.switchOption3.isChecked) "• Dependency manifests compressed to reduce prompt tokens" else "• Manifest compression disabled"
            }

            ToolMode.VIDEO_CLEANER -> {
                val noiseLevel = when (getSelectedOptionIndex()) {
                    0 -> "Standard"
                    1 -> "High"
                    2 -> "Stealth"
                    else -> "None"
                }
                // None is a user-selected disablement, not a passed privacy test.
                val noiseEnabled = noiseLevel != "None"
                binding.tvPrivacyProfileBadge.text = if (noiseEnabled) {
                    "$noiseLevel noise"
                } else "No noise"
                binding.tvPrivacyProfileBadge.setTextColor(
                    if (noiseEnabled) activity.getColor(R.color.vf_accent_green)
                    else role(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.vf_text_secondary)
                )
                binding.tvPrivacyProfileBadge.setBackgroundResource(
                    if (noiseEnabled) R.drawable.bg_badge_pass else R.drawable.bg_badge_neutral
                )
                binding.tvPrivacyImpact1.text =
                    if (binding.switchOption1.isChecked) "• Camera EXIF, GPS coordinates & device serials purged" else "• EXIF & GPS retained"
                binding.tvPrivacyImpact2.text =
                    if (binding.switchOption2.isChecked) "• Audio stream stripped completely" else "• Audio stream preserved (metadata tags scrubbed)"
                binding.tvPrivacyImpact3.text =
                    if (binding.switchOption3.isChecked) "• Bitstream repacked with temporal dithering & asymmetric scaling" else "• Stream remuxed without pixel alteration"
            }

            ToolMode.IMAGE_CLEANER -> {
                val mode = when (getSelectedOptionIndex()) {
                    0 -> "Stealth 2-Stage"
                    1 -> "Fused Remap"
                    2 -> "High Suppression"
                    else -> "Metadata Strip"
                }
                val metadataOnly = getSelectedOptionIndex() == 3
                binding.tvPrivacyProfileBadge.text = if (metadataOnly) {
                    "Metadata only"
                } else mode
                binding.tvPrivacyProfileBadge.setTextColor(
                    if (metadataOnly) role(
                        com.google.android.material.R.attr.colorOnSurfaceVariant,
                        R.color.vf_text_secondary
                    )
                    else activity.getColor(R.color.vf_accent_green)
                )
                binding.tvPrivacyProfileBadge.setBackgroundResource(
                    if (metadataOnly) R.drawable.bg_badge_neutral else R.drawable.bg_badge_pass
                )
                binding.tvPrivacyImpact1.text =
                    if (binding.switchOption1.isChecked) "• EXIF, GPS location & camera maker notes scrubbed" else "• EXIF retained"
                binding.tvPrivacyImpact2.text =
                    if (binding.switchOption2.isChecked) "• Neural/geometric image perturbation applied; camera PRNU not independently verified" else "• Neural/geometric perturbation skipped"
                binding.tvPrivacyImpact3.text =
                    if (binding.switchOption3.isChecked) "• Clean IJG quantization re-encoding applied" else "• Container re-encode skipped"
            }

            ToolMode.FOLDER_SCANNER -> {
                val mode = when (getSelectedOptionIndex()) {
                    0 -> "Quick Audit"
                    1 -> "Deep Forensic"
                    else -> "Duplicate Hunt"
                }
                val quick = mode == "Quick Audit"
                binding.tvPrivacyProfileBadge.text = mode
                binding.tvPrivacyProfileBadge.setTextColor(
                    if (quick) role(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.vf_text_secondary)
                    else activity.getColor(R.color.vf_accent_green)
                )
                binding.tvPrivacyProfileBadge.setBackgroundResource(
                    if (quick) R.drawable.bg_badge_neutral else R.drawable.bg_badge_pass
                )
                binding.tvPrivacyImpact1.text =
                    if (binding.switchOption1.isChecked) "• Recursive directory traversal across all subprojects" else "• Top-level directory only"
                binding.tvPrivacyImpact2.text =
                    if (binding.switchOption2.isChecked) "• SHA-256 cryptographic hashing active" else "• SHA-256 calculation skipped (low CPU/battery)"
                // All three rows share one view across four modes. Failing to
                // update this row leaves unrelated cleaner/AI-bundle copy on
                // Folder Analyzer when the user switches tools.
                binding.tvPrivacyImpact3.text = if (binding.switchOption3.isChecked) {
                    "• Heuristic credential and token scan enabled (review matches)"
                } else {
                    "• Heuristic credential and token scan disabled"
                }
            }

            ToolMode.IMAGE_COMPRESSOR,
            ToolMode.VIDEO_COMPRESSOR,
            ToolMode.IMAGE_UPSCALER -> {
                binding.tvPrivacyProfileBadge.text = "Media Studio"
                binding.tvPrivacyProfileBadge.setTextColor(activity.getColor(R.color.vf_accent_green))
                binding.tvPrivacyProfileBadge.setBackgroundResource(R.drawable.bg_badge_pass)
                binding.tvPrivacyImpact1.text = "• Visual optimization & size reduction"
                binding.tvPrivacyImpact2.text = "• Metadata scrubbing & privacy protection"
                binding.tvPrivacyImpact3.text = "• Target platform profile matching"
            }
        }
    }

    fun updateJobState(state: JobState, statusMessage: String = "") {
        val toolState = currentState
        toolState.jobState = state
        if (statusMessage.isNotEmpty()) {
            toolState.statusMessage = statusMessage
            binding.tvStatusText.text = statusMessage
        }
        if (isComposeCleanerMode) {
            syncCleanerComposeState()
            if (state == JobState.COMPLETE || state == JobState.FAILED || state == JobState.CANCELLED || state == JobState.IDLE) {
                cleanerProgressIndeterminate = false
                syncCleanerComposeState()
            }
            return
        }

        val displayState = state.name.lowercase().replaceFirstChar { it.uppercase() }
        binding.tvPhaseBadge.text = displayState
        binding.tvToolStatusBadge.text = displayState

        when (state) {
            JobState.IDLE -> {
                binding.tvPhaseBadge.setTextColor(activity.getColor(R.color.vf_secondary))
                binding.tvPhaseBadge.setBackgroundResource(R.drawable.bg_badge_neutral)
                binding.tvToolStatusBadge.setTextColor(activity.getColor(R.color.vf_secondary))
            }

            JobState.PREPARING, JobState.SCANNING, JobState.PROCESSING, JobState.FINALIZING -> {
                binding.tvPhaseBadge.setTextColor(activity.getColor(R.color.vf_accent_amber))
                binding.tvPhaseBadge.setBackgroundResource(R.drawable.bg_badge_warn)
                binding.tvToolStatusBadge.setTextColor(activity.getColor(R.color.vf_accent_amber))
            }

            JobState.COMPLETE -> {
                binding.tvPhaseBadge.setTextColor(activity.getColor(R.color.vf_accent_green))
                binding.tvPhaseBadge.setBackgroundResource(R.drawable.bg_badge_pass)
                binding.tvToolStatusBadge.setTextColor(activity.getColor(R.color.vf_accent_green))
                ExpressiveMotion.playJellyBounce(binding.btnExecute)
            }

            JobState.FAILED, JobState.CANCELLED -> {
                binding.tvPhaseBadge.setTextColor(activity.getColor(R.color.vf_accent_red))
                binding.tvPhaseBadge.setBackgroundResource(R.drawable.bg_badge_fail)
                binding.tvToolStatusBadge.setTextColor(activity.getColor(R.color.vf_accent_red))
            }
        }
    }

    fun getSelectedOptionIndex(): Int {
        if (isComposeCleanerMode) return currentState.primaryOptionIndex
        val checkedId = binding.chipGroupPrimaryOptions.checkedChipId
        if (checkedId == View.NO_ID) return 0
        val chip = binding.chipGroupPrimaryOptions.findViewById<Chip>(checkedId)
        return binding.chipGroupPrimaryOptions.indexOfChild(chip).coerceAtLeast(0)
    }

    fun getSelectedFormatIndex(): Int {
        if (isComposeCleanerMode) return currentState.formatOptionIndex
        val checkedId = binding.chipGroupFormat.checkedChipId
        if (checkedId == View.NO_ID) return 0
        val chip = binding.chipGroupFormat.findViewById<Chip>(checkedId)
        return binding.chipGroupFormat.indexOfChild(chip).coerceAtLeast(0)
    }
}
