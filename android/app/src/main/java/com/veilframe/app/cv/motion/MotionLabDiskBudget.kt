package com.veilframe.app.cv.motion

import com.veilframe.app.storage.VideoSourceStaging
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * Storage capacity estimator and runtime reserve guard for Motion Lab.
 *
 * Refuses jobs up front before decoding/encoding starts whenever estimated temporary + final
 * workspace bytes exceed `usableSpace - [RESERVED_FREE_BYTES]` (256 MiB), and continuously
 * monitors active workspace directories so the device cannot fill storage mid-render.
 */
object MotionLabDiskBudget {
    const val RESERVED_FREE_BYTES: Long = VideoSourceStaging.RESERVED_FREE_BYTES

    /**
     * Matches MotionLabHardwareEncoder bitrate calculation (`0.14 bpp`, `[2..28] Mbps`).
     * Callers must pass post-scale encoded dimensions (`MotionLabSourceGeometry.Plan.paddedWidth/Height`),
     * not raw source dimensions (e.g. 4K clips are scaled to a 1920 px long edge before encoding).
     * Software `libx264` CRF 21 on noisy 1080p sources can exceed this nominal 28 Mbps cap, so the
     * 250 ms [monitor] free-space poll remains the hard runtime backstop.
     */
    fun estimateTargetBitrateBps(width: Int, height: Int, outputFps: Double): Long {
        val safeW = width.coerceAtLeast(16)
        val safeH = height.coerceAtLeast(16)
        val safeFps = if (outputFps.isFinite()) outputFps.coerceIn(10.0, 120.0) else 60.0
        val pixelsPerSec = safeW.toDouble() * safeH.toDouble() * safeFps
        return (pixelsPerSec * 0.14).roundToLong().coerceIn(2_000_000L, 28_000_000L)
    }

    /**
     * Conservatively estimates peak workspace storage required to decode, encode, optionally remux
     * audio alongside the encoded video track, and stage the final MP4.
     */
    fun estimateJobWorkspaceBytes(
        width: Int,
        height: Int,
        outputFps: Double,
        durationMs: Long,
        sourceFileBytes: Long,
        hasAudio: Boolean,
        includesInputStage: Boolean
    ): Long {
        val bitrateBps = estimateTargetBitrateBps(width, height, outputFps)
        val durationSec = durationMs.coerceAtLeast(1L) / 1000.0
        // 25% muxer / VFR / CRF variance headroom above nominal target bitrate
        val estimatedVideoBytes = ceil((bitrateBps / 8.0) * durationSec * 1.25).toLong().coerceAtLeast(1L)
        val estimatedAudioBytes = if (hasAudio) {
            sourceFileBytes.coerceAtLeast(0L).div(4L).coerceAtMost(estimatedVideoBytes)
        } else {
            0L
        }
        // Remux path writes both encoded_video.mp4 and staged final .mp4 before cleanup.
        val coexistenceMultiplier = if (hasAudio) 2.0 else 1.15
        val inputStageBytes = if (includesInputStage) sourceFileBytes.coerceAtLeast(0L) else 0L
        val total = inputStageBytes.toDouble() + (estimatedVideoBytes + estimatedAudioBytes) * coexistenceMultiplier
        return if (total >= Long.MAX_VALUE.toDouble()) Long.MAX_VALUE else ceil(total).toLong()
    }

    private fun existingDirectoryOrAncestor(dir: File): File {
        var current: File? = if (dir.isAbsolute) dir else dir.absoluteFile
        while (current != null && !current.exists()) {
            current = current.parentFile
        }
        return current ?: dir
    }

    /**
     * Checks whether usable free space minus [RESERVED_FREE_BYTES] accommodates [estimatedJobBytes].
     */
    fun canFitJobUpfront(usableBytes: Long, estimatedJobBytes: Long): Boolean {
        if (estimatedJobBytes < 0L) return false
        return hasHeadroom(usableBytes, estimatedJobBytes)
    }

    /**
     * Upfront refusal gate: fails immediately before frame extraction or encoding begins when
     * free space cannot safely fit the estimated job output alongside [RESERVED_FREE_BYTES].
     */
    fun requireUpfrontJobFit(
        workDirectory: File,
        destinationDirectory: File,
        estimatedJobBytes: Long
    ) {
        val workTarget = existingDirectoryOrAncestor(workDirectory)
        val destTarget = existingDirectoryOrAncestor(destinationDirectory)
        val minUsable = minOf(workTarget.usableSpace, destTarget.usableSpace)
        check(canFitJobUpfront(minUsable, estimatedJobBytes)) {
            val needBytes = if (estimatedJobBytes > Long.MAX_VALUE - RESERVED_FREE_BYTES) {
                Long.MAX_VALUE
            } else {
                estimatedJobBytes + RESERVED_FREE_BYTES
            }
            val needMiB = needBytes / (1024L * 1024L)
            val freeMiB = minUsable / (1024L * 1024L)
            "Insufficient storage for Motion Lab: ~${needMiB} MiB required (including 256 MiB safety reserve), ~${freeMiB} MiB available. Trim the clip or free storage."
        }
    }

    fun requireHeadroom(workDirectory: File, upcomingBytes: Long = 0) =
        VideoSourceStaging.requireHeadroom(workDirectory, upcomingBytes)

    fun hasHeadroom(usableBytes: Long, upcomingBytes: Long = 0): Boolean =
        VideoSourceStaging.hasHeadroom(usableBytes, upcomingBytes)

    suspend fun stageInput(input: InputStream, output: File, directory: File): Long =
        VideoSourceStaging.stageInput(input, output, directory)

    /** Runtime reserve guard sampled periodically while writing temporary and output files. */
    internal suspend fun <T> monitor(
        check: () -> Unit,
        intervalMs: Long = 250,
        block: suspend () -> T
    ): T = coroutineScope {
        require(intervalMs > 0)
        check()
        val watcher = launch {
            while (isActive) {
                delay(intervalMs)
                check()
            }
        }
        try {
            block().also { check() }
        } finally {
            watcher.cancel()
        }
    }
}
