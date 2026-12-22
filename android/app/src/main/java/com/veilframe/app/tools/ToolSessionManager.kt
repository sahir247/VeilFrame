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
        get() = currentToolMode == ToolMode.VIDEO_CLEANER || currentToolMode == ToolMode.IMAGE_CLEANER

    /** Declarative state backing the Compose M3 Expressive Video & Image Cleaner workspace. */
    var cleanerComposeState: MediaCleanerUiState by mutableStateOf(MediaCleanerUiState())
        private set

    private var cleanerProgressIndeterminate: Boolean = false

    val currentState: ToolSessionState
        get() = toolStates.getOrPut(currentToolMode) { ToolSessionState() }

    fun selectPrimaryOption(index: Int) {
        currentState.primaryOptionIndex = index.coerceAtLeast(0)
        if (!isComposeCleanerMode) selectChipByIndex(binding.chipGroupPrimaryOptions, index)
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
        val isBusy = s.jobState in setOf(
            JobState.PREPARING,
            JobState.SCANNING,
            JobState.PROCESSING,
            JobState.FINALIZING,
        )
        val hasResult = s.jobState == JobState.COMPLETE && s.lastGeneratedFile?.exists() == true
        val sliderMin = if (isVideo) 18f else 50f
        val sliderMax = if (isVideo) 36f else 100f
        val sliderSteps = if (isVideo) 17 else 9
        val sliderVal = s.sliderValue.coerceIn(sliderMin, sliderMax)

        val (badgeText, badgeTone, imp1, imp2, imp3) = if (isVideo) {
            val noiseLevel = when (s.primaryOptionIndex) {
                0 -> "Standard"
                1 -> "High"
                2 -> "Stealth"
                else -> "None"
            }
            val enabled = noiseLevel != "None"
            CleanerImpactSnapshot(
                badge = if (enabled) "$noiseLevel noise" else "No noise",
                tone = if (enabled) CleanerBadgeTone.PASS else CleanerBadgeTone.NEUTRAL,
                i1 = if (s.switch1Checked) "• Camera EXIF, GPS coordinates & device serials purged" else "• EXIF & GPS retained",
                i2 = if (s.switch2Checked) "• Audio stream stripped completely" else "• Audio stream preserved (metadata tags scrubbed)",
                i3 = if (s.switch3Checked) "• Bitstream repacked with temporal dithering & asymmetric scaling" else "• Stream remuxed without pixel alteration",
            )
        } else {
            val modeLabel = when (s.primaryOptionIndex) {
                0 -> "Stealth 2-Stage"
                1 -> "Fused Remap"
                2 -> "High Suppression"
                else -> "Metadata only"
            }
            val metaOnly = s.primaryOptionIndex == 3
            CleanerImpactSnapshot(
                badge = modeLabel,
                tone = if (metaOnly) CleanerBadgeTone.NEUTRAL else CleanerBadgeTone.PASS,
                i1 = if (s.switch1Checked) "• EXIF, GPS location & camera maker notes scrubbed" else "• EXIF retained",
                i2 = if (s.switch2Checked) "• Neural/geometric perturbation applied; camera PRNU not independently verified" else "• Neural/geometric perturbation skipped",
                i3 = if (s.switch3Checked) "• Clean IJG quantization re-encoding applied" else "• Container re-encode skipped",
            )
        }

        val targetDetails = if (s.selectedUri != null) {
            if (s.isFolderSelected) "${s.targetFileCount} files • ${safStorageManager.formatBytes(s.targetTotalBytes)} • Ready"
            else "${safStorageManager.formatBytes(s.targetTotalBytes)} • Ready"
        } else {
            ""
        }
        val execLabel = when {
            isBusy -> "Cancel processing"
            s.jobState == JobState.COMPLETE -> "Run another task"
            s.selectedUri == null -> "Select target to begin"
            else -> getToolExecuteText(currentToolMode)
        }
        val resultFile = s.lastGeneratedFile?.takeIf { hasResult }
        val resultDetails = if (resultFile != null) {
            "${safStorageManager.formatBytes(resultFile.length())} • ${resultFile.extension.uppercase()} • Output ready in local cache"
        } else {
            null
        }

        cleanerComposeState = MediaCleanerUiState(
            mode = currentToolMode,
            title = if (isVideo) "Video Cleaner" else "Image Cleaner",
            subtitle = if (isVideo) "Metadata & noise control" else "EXIF & pixel sanitization",
            folderPickLabel = "Batch Folder",
            filePickLabel = if (isVideo) "Single Video" else "Single Image",
            targetSelected = s.selectedUri != null,
            targetPath = s.selectedPathDisplay,
            targetDetails = targetDetails,
            sliderLabel = if (isVideo) "CRF compression factor (lower = higher quality)" else "Image fidelity & quality",
            sliderValue = sliderVal,
            sliderMin = sliderMin,
            sliderMax = sliderMax,
            sliderSteps = sliderSteps,
            sliderReadout = if (isVideo) "CRF ${sliderVal.toInt()}" else "${sliderVal.toInt()}%",
            presetHeader = if (isVideo) "Video Noise Treatment" else "Suppression Preset",
            presetDesc = if (isVideo) {
                "Select temporal noise processing (not validated camera anonymity)"
            } else {
                "Image transformation and metadata privacy options"
            },
            presetOptions = if (isVideo) {
                listOf("Standard", "High", "Stealth", "None")
            } else {
                listOf("Stealth (2-Stage)", "Standard (Remap)", "High Suppression", "Metadata Only")
            },
            selectedPresetIndex = s.primaryOptionIndex,
            formatHeader = if (isVideo) "Container Format" else "Image Format",
            formatDesc = if (isVideo) "Output video container encoding" else "Output image encoding container",
            formatOptions = if (isVideo) {
                listOf("Original / Auto", "MP4 (.mp4)", "MKV (.mkv)", "WebM (.webm)")
            } else {
                listOf(
                    "Original / Auto", "JPEG (.jpg)", "PNG (.png)", "WebP (.webp)",
                    "BMP (.bmp)", "TIFF (.tiff)", "GIF (.gif)", "HEIF (.heif)",
                )
            },
            selectedFormatIndex = s.formatOptionIndex,
            switch1Title = if (isVideo) "Strip Location & Camera EXIF" else "Strip EXIF, GPS & Camera Maker Notes",
            switch1Desc = if (isVideo) {
                "Removes GPS coordinates, device serials, and timestamps"
            } else {
                "Eliminates location, aperture, camera serials, and timestamps"
            },
            switch1Checked = s.switch1Checked,
            switch2Title = if (isVideo) "Sanitize Audio Metadata & Tags" else "Neural & Geometric Image Perturbation",
            switch2Desc = if (isVideo) {
                "Audio stripping OFF by default (preserves original audio)"
            } else {
                "VeilNet-Nano NCNN + fused remap; camera PRNU removal is not independently verified"
            },
            switch2Checked = s.switch2Checked,
            switch3Title = if (isVideo) "Re-encode Bitstream (Watermark Defense)" else "Clean IJG Re-Encode",
            switch3Desc = if (isVideo) {
                "Repacks video bitstream while preserving source original"
            } else {
                "Randomized IJG quantization tables (86-91 / 82-88), purges vendor matrices"
            },
            switch3Checked = s.switch3Checked,
            privacyBadge = badgeText,
            privacyBadgeTone = badgeTone,
            privacyImpact1 = imp1,
            privacyImpact2 = imp2,
            privacyImpact3 = imp3,
            jobState = s.jobState,
            statusMessage = s.statusMessage,
            progressPercent = s.progressPercent,
            progressIndeterminate = cleanerProgressIndeterminate,
            progressDetails = s.progressDetailsText,
            resultName = resultFile?.name,
            resultDetails = resultDetails,
            consoleLogs = s.consoleLogs,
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
        if (currentToolMode == ToolMode.AI_BUNDLE) {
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
            binding.switchBundleFullDepth.isChecked = state.bundleFullDepth
            binding.etBundleCustomDepth.setText(state.bundleCustomDepth.toString())
            binding.btnBundleDepthDecrement.isEnabled = !state.bundleFullDepth
            binding.btnBundleDepthIncrement.isEnabled = !state.bundleFullDepth
            binding.etBundleCustomDepth.isEnabled = !state.bundleFullDepth
            binding.layoutBundleCustomDepthRow.alpha = if (state.bundleFullDepth) 0.5f else 1.0f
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
                binding.layoutToolSlider.visibility = View.GONE
                binding.tvToolTitle.text = "Code Bundler"
                binding.tvToolSubtitle.text = "Local LLM context bundles"
                binding.btnPickFolder.text = "Project Folder"
                binding.btnPickFile.text = "Single File"

                configureOptions(
                    paramHeader = "AI bundle options",
                    primaryLabel = "Token Budget",
                    primaryDesc = "Choose o200k_base or cl100k_base artifact tokens (2 MiB cap); chat overhead differs. Byte-only: 32 MiB.",
                    primaryChips = BundleBudgetOptions.choices.map { it.label },
                    primaryDefaultIndex = 1,
                    formatLabel = "Bundle Format",
                    formatDesc = "Output archive extension and structured packaging",
                    formatChips = listOf(".aibundle", "Markdown (.md)", "JSON (.json)"),
                    formatDefaultIndex = 0,
                    switch1Title = "Mask Leaked Secrets & API Keys",
                    switch1Desc = "Redact passwords, AWS/OpenAI keys, and sensitive tokens",
                    switch1Checked = true,
                    switch2Title = "Exclude Test Suites & Fixtures",
                    switch2Desc = "Omit test suites, mocks, and heavy fixtures from context",
                    switch2Checked = true,
                    switch3Title = "Compress Dependency Manifests",
                    switch3Desc = "Condense package-lock, poetry.lock, and cargo.lock files",
                    switch3Checked = true,
                    executeText = "Generate AI bundle"
                )
            }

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

            ToolMode.FOLDER_SCANNER -> {
                binding.layoutToolSlider.visibility = View.GONE
                binding.tvToolTitle.text = "Folder Scanner"
                binding.tvToolSubtitle.text = "Structure & duplicate audit"
                binding.btnPickFolder.text = "Select Folder"
                binding.btnPickFile.text = "Select File"

                configureOptions(
                    paramHeader = "Folder audit options",
                    primaryLabel = "Scan Mode",
                    primaryDesc = "Task-driven forensic inspection and analysis mode",
                    primaryChips = listOf("Quick Audit", "Deep Forensic", "Duplicate Hunt"),
                    primaryDefaultIndex = 0,
                    formatLabel = "Report Format",
                    formatDesc = "Multi-format report export for forensic audit findings",
                    formatChips = listOf(
                        "HTML (.html)",
                        "JSON (.json)",
                        "Markdown (.md)",
                        "CSV (.csv)",
                        "TXT (.txt)",
                        "ZIP (.zip)"
                    ),
                    formatDefaultIndex = 0,
                    switch1Title = "Scan Recursive Subdirectories",
                    switch1Desc = "Traverse all nested folders and subprojects",
                    switch1Checked = true,
                    switch2Title = "Calculate SHA-256 Hashing",
                    switch2Desc = "OFF by default (saves CPU & battery on large projects)",
                    switch2Checked = false,
                    switch3Title = "Detect Leaked Secrets & API Keys",
                    switch3Desc = "Scan bitstreams for high-entropy tokens and credentials",
                    switch3Checked = false,
                    executeText = "Start forensic audit",
                    onPrimaryChipSelected = { selectedIndex ->
                        when (selectedIndex) {
                            0 -> { // Quick Audit
                                binding.switchOption1.isChecked = true
                                binding.switchOption2.isChecked = false
                                binding.switchOption3.isChecked = false
                            }

                            1 -> { // Deep Forensic
                                binding.switchOption1.isChecked = true
                                binding.switchOption2.isChecked = true
                                binding.switchOption3.isChecked = true
                            }

                            2 -> { // Duplicate Hunt
                                binding.switchOption1.isChecked = true
                                binding.switchOption2.isChecked = true
                                binding.switchOption3.isChecked = false
                            }
                        }
                    }
                )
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
