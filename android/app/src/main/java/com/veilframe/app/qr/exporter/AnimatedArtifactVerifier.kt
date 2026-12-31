package com.veilframe.app.qr.exporter

import android.content.Context
import android.graphics.BitmapFactory
import com.arthenica.ffmpegkit.ReturnCode
import com.veilframe.app.media.executeOwnedFfmpeg
import com.veilframe.app.qr.AnimatedQrGenerator.AnimatedScanabilityReport
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrMatrix
import com.veilframe.app.qr.validation.ScanabilityReport
import com.veilframe.app.qr.validation.ScanabilityValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Validate decoded output pixels in bounded disk windows, never regenerate a QR from those pixels. */
internal object AnimatedArtifactVerifier {
    internal const val MAX_FRAMES = 600
    private const val DISK_BUDGET = 512L * 1024 * 1024

    internal data class VerificationWindow(
        val startIndex: Int,
        val maxFramesToVerify: Int,
        val isFinal: Boolean,
        val ffmpegFrameCap: Int,
        val selectExpr: String?,
    )

    internal fun bytesPerFrame(size: Int): Long = size.toLong() * size * 5L + 64L * 1024L

    /** Per-window frame budget bounded by [DISK_BUDGET] (reserves 1 sentinel frame). */
    internal fun frameLimit(size: Int): Int {
        require(size in 1..4096) { "Unsupported animation dimensions" }
        // Conservative PNG output bound, including per-file overhead. Reserve
        // one extra frame to distinguish a complete decode from a truncated one.
        return minOf(MAX_FRAMES.toLong(), DISK_BUDGET / bytesPerFrame(size) - 1)
            .toInt().coerceAtLeast(0)
    }

    internal fun requireCompleteFrameCount(count: Int, limit: Int) {
        require(count in 1..limit) {
            if (count > limit) "Animation exceeds complete verification budget; shorten it or reduce resolution"
            else "Animation contained no decodable frames"
        }
    }

    /**
     * Partitions a known [expectedFrameCount] into sequential windows of at most [batchLimit] frames.
     * Single-window runs omit `select`; multi-window runs keep a +1 sentinel on the final window
     * so extra unexpected frames still fail verification.
     */
    internal fun buildWindows(expectedFrameCount: Int, batchLimit: Int): List<VerificationWindow> {
        require(expectedFrameCount in 1..MAX_FRAMES) {
            if (expectedFrameCount > MAX_FRAMES) "Animation exceeds complete verification budget; shorten it or reduce resolution"
            else "Animation contained no decodable frames"
        }
        require(batchLimit > 0) { "Invalid verification window size" }
        if (expectedFrameCount <= batchLimit) {
            return listOf(
                VerificationWindow(
                    startIndex = 0,
                    maxFramesToVerify = expectedFrameCount,
                    isFinal = true,
                    ffmpegFrameCap = expectedFrameCount + 1,
                    selectExpr = null,
                )
            )
        }
        val windows = mutableListOf<VerificationWindow>()
        var start = 0
        while (start < expectedFrameCount) {
            val remaining = expectedFrameCount - start
            val count = minOf(batchLimit, remaining)
            val isFinal = start + count >= expectedFrameCount
            windows.add(
                VerificationWindow(
                    startIndex = start,
                    maxFramesToVerify = count,
                    isFinal = isFinal,
                    ffmpegFrameCap = if (isFinal) count + 1 else count,
                    selectExpr = if (isFinal) "gte(n,$start)" else "between(n,$start,${start + count - 1})",
                )
            )
            start += count
        }
        return windows
    }

    internal fun buildFfmpegArgs(
        artifactPath: String,
        outputPattern: String,
        outputSize: Int,
        window: VerificationWindow,
    ): Array<String> {
        val args = mutableListOf(
            "-nostdin", "-y", "-xerror", "-err_detect", "explode",
            "-max_pixels", (outputSize.toLong() * outputSize).toString(),
            "-i", artifactPath, "-map", "0:v:0", "-an", "-sn", "-dn",
        )
        if (window.selectExpr != null) {
            args.add("-vf")
            args.add("select='${window.selectExpr}'")
        }
        args.addAll(
            listOf(
                "-fps_mode", "passthrough",
                "-frames:v", window.ffmpegFrameCap.toString(),
                "-pix_fmt", "rgba",
                "-f", "image2",
                outputPattern,
            )
        )
        return args.toTypedArray()
    }

    suspend fun verify(context: Context, artifact: File, matrix: QrMatrix,
                       design: QrDesign, expectedContent: String,
                       expectedFrameCount: Int? = null): AnimatedScanabilityReport =
        withContext(Dispatchers.IO) {
            val reports = mutableListOf<ScanabilityReport>()
            val errors = mutableListOf<String>()
            var totalFrames = 0
            var directory: File? = null
            try {
                val batchLimit = frameLimit(design.outputSize)
                require(batchLimit > 0 && artifact.isFile && artifact.length() > 0) { "Invalid encoded animation" }
                if (expectedFrameCount != null) {
                    requireCompleteFrameCount(expectedFrameCount, MAX_FRAMES)
                }
                val scratch = Files.createTempDirectory(context.cacheDir.toPath(), "qr_verify_").toFile()
                directory = scratch
                // Reserve only one window's worth of temporary PNGs on disk at a time while
                // still decoding and strictly validating every single frame of the animation.
                val reserveCount = expectedFrameCount?.coerceIn(1, batchLimit) ?: batchLimit
                val required = artifact.length() + (reserveCount + 1L) * bytesPerFrame(design.outputSize)
                require(scratch.usableSpace >= required) { "Not enough temporary storage for full animation verification" }

                val outputPattern = File(scratch, "frame_%06d.png").absolutePath
                // When generous free space exists, run a single FFmpeg pass with the exact +1 sentinel
                // instead of re-decoding the input from frame 0 per window; fall back to bounded 512 MiB
                // windows when storage is tighter. Every single frame is deleted immediately after verify.
                val singlePassBytes = expectedFrameCount?.let {
                    artifact.length() + (it + 1L) * bytesPerFrame(design.outputSize) + DISK_BUDGET
                }
                val effectiveBatch = if (expectedFrameCount != null && singlePassBytes != null && scratch.usableSpace >= singlePassBytes) {
                    expectedFrameCount
                } else {
                    batchLimit
                }
                val knownWindows = expectedFrameCount?.let { buildWindows(it, effectiveBatch) }
                var windowIdx = 0
                var unknownStart = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val window = if (knownWindows != null) {
                        if (windowIdx >= knownWindows.size) break
                        knownWindows[windowIdx++]
                    } else {
                        VerificationWindow(
                            startIndex = unknownStart,
                            maxFramesToVerify = batchLimit,
                            isFinal = false,
                            ffmpegFrameCap = batchLimit + 1,
                            selectExpr = if (unknownStart == 0) null else "gte(n,$unknownStart)",
                        )
                    }
                    val session = executeOwnedFfmpeg(
                        buildFfmpegArgs(artifact.absolutePath, outputPattern, design.outputSize, window)
                    )
                    if (!ReturnCode.isSuccess(session.returnCode)) {
                        throw IOException("Encoded animation could not be completely decoded")
                    }
                    val frames = scratch.listFiles()?.filter { it.extension == "png" }?.sortedBy { it.name }
                        ?: throw IOException("Cannot read decoded animation")
                    if (frames.isEmpty()) break

                    val hasMoreUnknown = knownWindows == null && frames.size > batchLimit
                    val toVerify = if (hasMoreUnknown) frames.take(batchLimit) else frames
                    totalFrames += toVerify.size
                    if (knownWindows == null && totalFrames > MAX_FRAMES) {
                        frames.forEach { it.delete() }
                        requireCompleteFrameCount(totalFrames, MAX_FRAMES)
                    }

                    for ((index, file) in toVerify.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        val globalFrameNumber = window.startIndex + index + 1
                        require(file.name == String.format(java.util.Locale.US, "frame_%06d.png", index + 1)) {
                            "Missing decoded animation frame"
                        }
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, options)
                        require(options.outWidth == design.outputSize && options.outHeight == design.outputSize) {
                            "Encoded animation frame dimensions changed"
                        }
                        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
                            ?: throw IOException("Cannot read decoded frame $globalFrameNumber")
                        try {
                            val report = ScanabilityValidator.validateStrict(bitmap, design, matrix, expectedContent)
                            reports.add(report)
                            if (!QrExporter.isVerified(report, expectedContent)) {
                                errors.add("Encoded frame $globalFrameNumber failed strict verification")
                            }
                        } finally {
                            bitmap.recycle()
                            file.delete()
                        }
                    }
                    if (hasMoreUnknown) {
                        // Delete the sentinel frame before advancing to the next window.
                        frames.drop(batchLimit).forEach { it.delete() }
                        unknownStart += batchLimit
                    } else if (knownWindows == null) {
                        break
                    }
                }
                requireCompleteFrameCount(totalFrames, MAX_FRAMES)
                if (expectedFrameCount != null) {
                    require(totalFrames == expectedFrameCount) {
                        "Decoded animation frame count ($totalFrames) did not match planned count ($expectedFrameCount)"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                errors.add(failure.message ?: "Animation verification failed")
            } finally {
                directory?.deleteRecursively()
            }
            val passed = reports.count { QrExporter.isVerified(it, expectedContent) }
            AnimatedScanabilityReport(
                isAllFramesScanReady = totalFrames > 0 && passed == totalFrames && errors.isEmpty(),
                totalFrames = totalFrames, passedFrames = passed, frameReports = reports,
                worstSeparation = reports.minOfOrNull { it.contrast.separation } ?: 0f,
                worstQuietZoneMargin = reports.minOfOrNull { it.quietZone.minMargin } ?: 0f,
                failureReasons = errors
            )
        }
}
