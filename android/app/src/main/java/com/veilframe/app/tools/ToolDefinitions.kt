package com.veilframe.app.tools

import android.net.Uri
import java.io.File

/**
 * Dedicated independent tool workflows inside the VeilFrame shell.
 */
enum class ToolMode {
    AI_BUNDLE,
    VIDEO_CLEANER,
    IMAGE_CLEANER,
    FOLDER_SCANNER,
    IMAGE_COMPRESSOR,
    VIDEO_COMPRESSOR,
    IMAGE_UPSCALER
}

/**
 * Formal telemetry and execution lifecycle state machine.
 */
enum class JobState {
    IDLE,
    PREPARING,
    SCANNING,
    PROCESSING,
    FINALIZING,
    COMPLETE,
    FAILED,
    CANCELLED
}

/**
 * Immutable snapshot of every setting that affects a Cleaner / Bundler / Scanner artifact.
 * Comparing against [CleanerOutputRevision.options] prevents sharing stale output under
 * newly edited privacy choices (Audit `#02`).
 */
data class CleanerOptionsSnapshot(
    val mode: ToolMode,
    val primaryOptionIndex: Int,
    val formatOptionIndex: Int,
    val switch1Checked: Boolean,
    val switch2Checked: Boolean,
    val switch3Checked: Boolean,
    val sliderValue: Float,
    val bundleFullDepth: Boolean,
    val bundleCustomDepth: Int,
)

/** Binds a finished artifact to the exact source target revision and options that produced it. */
data class CleanerOutputRevision(
    val runId: Long,
    val sourceUri: Uri?,
    val targetRevision: Long,
    val options: CleanerOptionsSnapshot,
    val outputFile: File,
    val details: String,
    val fallbackNote: String? = null,
)

/**
 * Persistent per-tool session state across navigation.
 */
data class ToolSessionState(
    var selectedUri: Uri? = null,
    var selectedPathDisplay: String = "No file or folder selected",
    var isFolderSelected: Boolean = false,
    var targetFileCount: Int = 0,
    var targetTotalBytes: Long = 0L,
    var targetDetailsOverride: String? = null,
    var primaryOptionIndex: Int = 0,
    var formatOptionIndex: Int = 0,
    var switch1Checked: Boolean = false,
    var switch2Checked: Boolean = false,
    var switch3Checked: Boolean = false,
    var jobState: JobState = JobState.IDLE,
    var statusMessage: String = "Ready for execution.",
    var progressPercent: Int = 0,
    var progressDetailsText: String = "",
    var lastGeneratedFile: File? = null,
    var consoleLogs: String = "[SYS] Ready for execution.",
    var sliderValue: Float = 95f,
    var bundleFullDepth: Boolean = true,
    var bundleCustomDepth: Int = 3,
    var resultDetailsOverride: String? = null,
    var targetRevision: Long = 0L,
    var lastRunId: Long = 0L,
    var outputRevision: CleanerOutputRevision? = null,
)

fun ToolSessionState.snapshotOptions(mode: ToolMode): CleanerOptionsSnapshot = CleanerOptionsSnapshot(
    mode = mode,
    primaryOptionIndex = primaryOptionIndex,
    formatOptionIndex = formatOptionIndex,
    switch1Checked = switch1Checked,
    switch2Checked = switch2Checked,
    switch3Checked = switch3Checked,
    sliderValue = sliderValue,
    bundleFullDepth = bundleFullDepth,
    bundleCustomDepth = bundleCustomDepth,
)

fun ToolSessionState.isOutputStale(mode: ToolMode): Boolean {
    val rev = outputRevision ?: return false
    return rev.targetRevision != targetRevision ||
        rev.sourceUri != selectedUri ||
        rev.options != snapshotOptions(mode) ||
        !rev.outputFile.exists()
}

/** Captures the identity and revision of the selected target; even a re-pick of the same URI invalidates it. */
internal class ToolTargetOwner(private val state: ToolSessionState) {
    private val revision = state.targetRevision
    fun owns(current: ToolSessionState): Boolean =
        state === current && current.targetRevision == revision
}
