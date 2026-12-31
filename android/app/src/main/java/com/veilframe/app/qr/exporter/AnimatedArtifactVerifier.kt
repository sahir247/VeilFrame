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

/**
 * Validate decoded output pixels, never regenerate a QR from those pixels.
 *
 * - [VerificationMode.SAMPLED] (default for animated exports, designed for live looping playback
 *   where pause-and-scan is not intended):
 *     1. Single-pass FFmpeg `-filter_complex` `split` stream-checks **100%** of frames with
 *        `-xerror -err_detect explode` (exact frame count, corruption, dimensions).
 *     2. Decodes `6..16` evenly spaced keyframes (endpoints guaranteed, blind gap <= 13 frames /
 *        `<= 0.87s` at 15 fps for sequences up to 210 frames) with **zero Pass-2 overhead** when
 *        keyframes are clean.
 *     3. Rejects immediately if `> 25%` of keyframes fail or any 2 consecutive keyframes fail.
 *        If only isolated keyframe(s) fail, runs a targeted Pass-2 neighbor probe at
 *        `(f - 3, f + 3) mod N`: any failing neighbor rejects as a sustained dead zone; if both
 *        neighbors pass, it is treated as a brief `1..3`-frame blink tolerated during live playback.
 *     Animations with `<= [FULL_THRESHOLD_FRAMES]` frames decode every frame.
 * - [VerificationMode.FULL]: decodes and strictly validates every single frame using single-pass
 *   FFmpeg decode when headroom permits, else bounded [DISK_BUDGET] rolling windows.
 */
internal object AnimatedArtifactVerifier {
    enum class VerificationMode { SAMPLED, FULL }

    internal const val MAX_FRAMES = 600
    internal const val FULL_THRESHOLD_FRAMES = 8
    internal const val SAMPLED_MAX_STRIDE = 14
    internal const val SAMPLED_MIN_UNIFORM_FRAMES = 6
    internal const val SAMPLED_MAX_UNIFORM_FRAMES = 16
    internal const val BLINK_PROBE_RADIUS = 3
    internal const val MAX_SAMPLED_FAIL_FRACTION = 0.25
    internal const val THUMB_SIZE = 128
    private const val DISK_BUDGET = 512L * 1024 * 1024

    internal data class VerificationWindow(
        val startIndex: Int,
        val maxFramesToVerify: Int,
        val isFinal: Boolean,
        val ffmpegFrameCap: Int,
        val selectExpr: String?,
    )

    internal data class SampleDecision(
        val accept: Boolean,
        val rejectImmediately: Boolean,
        val probeIndices: List<Int>,
        val isolatedFailIndices: List<Int>,
        val reason: String? = null,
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

    internal fun sampledDiskRequirement(artifactLength: Long, outputSize: Int, frameCount: Int): Long {
        val sampleCount = minOf(frameCount.coerceAtLeast(1), SAMPLED_MAX_UNIFORM_FRAMES)
        val thumbBytes = (frameCount.toLong() + 1L) * THUMB_SIZE * THUMB_SIZE
        return artifactLength + thumbBytes + sampleCount.toLong() * bytesPerFrame(outputSize)
    }

    internal fun requireCompleteFrameCount(count: Int, limit: Int) {
        require(count in 1..limit) {
            if (count > limit) "Animation exceeds complete verification budget; shorten it or reduce resolution"
            else "Animation contained no decodable frames"
        }
    }

    /**
     * Uniformly spaced frame indices covering both endpoints (`0` and `frameCount - 1`).
     * - `frameCount <= 8`: all frames (`0 until frameCount`).
     * - `frameCount > 8`: `6..16` evenly spaced frames keeping stride `<= 14` (blind gap `<= 13f`,
     *   `< 0.9s` at 15 fps) for all `frameCount <= 210`.
     */
    internal fun buildUniformSampleIndices(frameCount: Int): List<Int> {
        require(frameCount in 1..MAX_FRAMES) {
            if (frameCount > MAX_FRAMES) "Animation exceeds complete verification budget; shorten it or reduce resolution"
            else "Animation contained no decodable frames"
        }
        if (frameCount <= FULL_THRESHOLD_FRAMES) {
            return (0 until frameCount).toList()
        }
        val intervalsNeeded = (frameCount - 1 + SAMPLED_MAX_STRIDE - 1) / SAMPLED_MAX_STRIDE
        val count = (intervalsNeeded + 1)
            .coerceAtLeast(minOf(frameCount, SAMPLED_MIN_UNIFORM_FRAMES))
            .coerceAtMost(minOf(frameCount, SAMPLED_MAX_UNIFORM_FRAMES))
        val last = (frameCount - 1).toLong()
        val denom = (count - 1).toLong()
        return (0 until count)
            .map { i -> ((i.toLong() * last + denom / 2L) / denom).toInt() }
            .distinct()
            .sorted()
    }

    /**
     * Evaluates primary keyframe results for live looping playback:
     * - All pass -> accept immediately with zero Pass-2 probes.
     * - `> 25%` fail or any two consecutive keyframes fail -> reject immediately (dead zone / broken style).
     * - Otherwise -> return loop-wrapped neighbor probe indices `(f ± [probeRadius]) mod frameCount`
     *   (skipping indices already verified in [results]).
     */
    internal fun evaluateSampledPass(
        frameCount: Int,
        uniformIndices: List<Int>,
        results: Map<Int, Boolean>,
        probeRadius: Int = BLINK_PROBE_RADIUS,
    ): SampleDecision {
        val failPositions = uniformIndices.indices.filter { results[uniformIndices[it]] != true }
        if (failPositions.isEmpty()) {
            return SampleDecision(accept = true, rejectImmediately = false, probeIndices = emptyList(), isolatedFailIndices = emptyList())
        }
        val failFraction = failPositions.size.toDouble() / uniformIndices.size.toDouble()
        if (failFraction > MAX_SAMPLED_FAIL_FRACTION) {
            val firstBad = uniformIndices[failPositions.first()] + 1
            return SampleDecision(
                accept = false,
                rejectImmediately = true,
                probeIndices = emptyList(),
                isolatedFailIndices = failPositions.map { uniformIndices[it] },
                reason = "Encoded frame $firstBad and ${failPositions.size}/${uniformIndices.size} sampled frames failed strict verification",
            )
        }
        for (i in 0 until failPositions.lastIndex) {
            if (failPositions[i + 1] == failPositions[i] + 1) {
                val f1 = uniformIndices[failPositions[i]] + 1
                val f2 = uniformIndices[failPositions[i + 1]] + 1
                return SampleDecision(
                    accept = false,
                    rejectImmediately = true,
                    probeIndices = emptyList(),
                    isolatedFailIndices = failPositions.map { uniformIndices[it] },
                    reason = "Consecutive sampled frames $f1 and $f2 failed strict verification",
                )
            }
        }
        // Check circular seam (last & first sampled frame both failing in a looping GIF).
        if (uniformIndices.size >= 3 && failPositions.first() == 0 && failPositions.last() == uniformIndices.lastIndex) {
            return SampleDecision(
                accept = false,
                rejectImmediately = true,
                probeIndices = emptyList(),
                isolatedFailIndices = failPositions.map { uniformIndices[it] },
                reason = "Loop-seam sampled frames ${uniformIndices.last() + 1} and ${uniformIndices.first() + 1} failed strict verification",
            )
        }

        val failFrames = failPositions.map { uniformIndices[it] }
        val toProbe = linkedSetOf<Int>()
        for (f in failFrames) {
            for (delta in listOf(-probeRadius, probeRadius)) {
                val nb = ((f + delta) % frameCount + frameCount) % frameCount
                if (nb != f) {
                    val already = results[nb]
                    if (already == false) {
                        return SampleDecision(
                            accept = false,
                            rejectImmediately = true,
                            probeIndices = emptyList(),
                            isolatedFailIndices = failFrames,
                            reason = "Sustained unreadable segment near frame ${f + 1}",
                        )
                    }
                    if (already == null) {
                        toProbe.add(nb)
                    }
                }
            }
        }
        return SampleDecision(
            accept = toProbe.isEmpty(),
            rejectImmediately = false,
            probeIndices = toProbe.sorted(),
            isolatedFailIndices = failFrames,
        )
    }

    internal fun buildSelectExpression(indices: List<Int>): String {
        require(indices.isNotEmpty()) { "Selected frame indices cannot be empty" }
        return indices.joinToString("+") { "eq(n,$it)" }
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

    internal fun buildSplitArgs(
        artifactPath: String,
        thumbPath: String,
        pngPattern: String,
        outputSize: Int,
        thumbFrameCap: Int,
        uniformIndices: List<Int>,
    ): Array<String> {
        val selectExpr = buildSelectExpression(uniformIndices)
        return arrayOf(
            "-nostdin", "-y", "-xerror", "-err_detect", "explode",
            "-max_pixels", (outputSize.toLong() * outputSize).toString(),
            "-i", artifactPath,
            "-filter_complex", "[0:v:0]split[a][b];[a]scale=$THUMB_SIZE:$THUMB_SIZE:flags=area[t];[b]select='$selectExpr'[s]",
            "-map", "[t]", "-fps_mode", "passthrough", "-frames:v", thumbFrameCap.toString(),
            "-f", "rawvideo", "-pix_fmt", "gray", thumbPath,
            "-map", "[s]", "-fps_mode", "passthrough", "-frames:v", uniformIndices.size.toString(),
            "-pix_fmt", "rgba", "-f", "image2", pngPattern,
        )
    }

    internal fun buildThumbOnlyArgs(
        artifactPath: String,
        thumbPath: String,
        outputSize: Int,
        thumbFrameCap: Int,
    ): Array<String> = arrayOf(
        "-nostdin", "-y", "-xerror", "-err_detect", "explode",
        "-max_pixels", (outputSize.toLong() * outputSize).toString(),
        "-i", artifactPath, "-map", "0:v:0", "-an", "-sn", "-dn",
        "-vf", "scale=$THUMB_SIZE:$THUMB_SIZE:flags=area",
        "-fps_mode", "passthrough", "-frames:v", thumbFrameCap.toString(),
        "-f", "rawvideo", "-pix_fmt", "gray", thumbPath,
    )

    internal fun buildSelectPngArgs(
        artifactPath: String,
        pngPattern: String,
        outputSize: Int,
        indices: List<Int>,
    ): Array<String> = arrayOf(
        "-nostdin", "-y", "-xerror", "-err_detect", "explode",
        "-max_pixels", (outputSize.toLong() * outputSize).toString(),
        "-i", artifactPath, "-map", "0:v:0", "-an", "-sn", "-dn",
        "-vf", "select='${buildSelectExpression(indices)}'",
        "-fps_mode", "passthrough", "-frames:v", indices.size.toString(),
        "-pix_fmt", "rgba", "-f", "image2", pngPattern,
    )

    suspend fun verify(
        context: Context,
        artifact: File,
        matrix: QrMatrix,
        design: QrDesign,
        expectedContent: String,
        expectedFrameCount: Int? = null,
        mode: VerificationMode = VerificationMode.SAMPLED,
    ): AnimatedScanabilityReport =
        withContext(Dispatchers.IO) {
            if (mode == VerificationMode.SAMPLED &&
                (expectedFrameCount == null || expectedFrameCount > FULL_THRESHOLD_FRAMES)
            ) {
                verifySampled(context, artifact, matrix, design, expectedContent, expectedFrameCount)
            } else {
                verifyFull(context, artifact, matrix, design, expectedContent, expectedFrameCount)
            }
        }

    private suspend fun verifySampled(
        context: Context,
        artifact: File,
        matrix: QrMatrix,
        design: QrDesign,
        expectedContent: String,
        expectedFrameCount: Int?,
    ): AnimatedScanabilityReport {
        val reports = mutableListOf<ScanabilityReport>()
        val errors = mutableListOf<String>()
        val perFrameOk = mutableMapOf<Int, Boolean>()
        val toleratedBlinks = mutableListOf<Int>()
        var decodedFrameCount = 0
        var acceptedByPlaybackRule = false
        var directory: File? = null
        try {
            val batchLimit = frameLimit(design.outputSize)
            require(batchLimit > 0 && artifact.isFile && artifact.length() > 0) { "Invalid encoded animation" }
            if (expectedFrameCount != null) {
                requireCompleteFrameCount(expectedFrameCount, MAX_FRAMES)
            }
            val scratch = Files.createTempDirectory(context.cacheDir.toPath(), "qr_verify_").toFile()
            directory = scratch
            val required = sampledDiskRequirement(
                artifactLength = artifact.length(),
                outputSize = design.outputSize,
                frameCount = expectedFrameCount ?: MAX_FRAMES,
            )
            require(scratch.usableSpace >= required) { "Not enough temporary storage for animation verification" }

            val thumbFile = File(scratch, "thumb.gray")
            val thumbBytesPerFrame = THUMB_SIZE.toLong() * THUMB_SIZE
            val uniformPattern = File(scratch, "frame_%06d.png").absolutePath
            val probePattern = File(scratch, "probe_%06d.png").absolutePath

            val uniformIndices: List<Int>
            if (expectedFrameCount != null) {
                uniformIndices = buildUniformSampleIndices(expectedFrameCount)
                val session = executeOwnedFfmpeg(
                    buildSplitArgs(
                        artifactPath = artifact.absolutePath,
                        thumbPath = thumbFile.absolutePath,
                        pngPattern = uniformPattern,
                        outputSize = design.outputSize,
                        thumbFrameCap = expectedFrameCount + 1,
                        uniformIndices = uniformIndices,
                    )
                )
                if (!ReturnCode.isSuccess(session.returnCode)) {
                    throw IOException("Encoded animation could not be completely decoded")
                }
                require(thumbFile.length() % thumbBytesPerFrame == 0L) { "Corrupt thumbnail stream" }
                decodedFrameCount = (thumbFile.length() / thumbBytesPerFrame).toInt()
                thumbFile.delete()
                requireCompleteFrameCount(decodedFrameCount, MAX_FRAMES)
                require(decodedFrameCount == expectedFrameCount) {
                    "Decoded animation frame count ($decodedFrameCount) did not match planned count ($expectedFrameCount)"
                }
                verifyExtractedPngs(
                    scratch = scratch,
                    prefix = "frame_",
                    expectedIndices = uniformIndices,
                    design = design,
                    matrix = matrix,
                    expectedContent = expectedContent,
                    reports = reports,
                    results = perFrameOk,
                )
            } else {
                val thumbSession = executeOwnedFfmpeg(
                    buildThumbOnlyArgs(
                        artifactPath = artifact.absolutePath,
                        thumbPath = thumbFile.absolutePath,
                        outputSize = design.outputSize,
                        thumbFrameCap = MAX_FRAMES + 1,
                    )
                )
                if (!ReturnCode.isSuccess(thumbSession.returnCode)) {
                    throw IOException("Encoded animation could not be completely decoded")
                }
                require(thumbFile.length() % thumbBytesPerFrame == 0L) { "Corrupt thumbnail stream" }
                decodedFrameCount = (thumbFile.length() / thumbBytesPerFrame).toInt()
                thumbFile.delete()
                requireCompleteFrameCount(decodedFrameCount, MAX_FRAMES)
                uniformIndices = buildUniformSampleIndices(decodedFrameCount)
                currentCoroutineContext().ensureActive()
                val sampleSession = executeOwnedFfmpeg(
                    buildSelectPngArgs(
                        artifactPath = artifact.absolutePath,
                        pngPattern = uniformPattern,
                        outputSize = design.outputSize,
                        indices = uniformIndices,
                    )
                )
                if (!ReturnCode.isSuccess(sampleSession.returnCode)) {
                    throw IOException("Encoded animation keyframes could not be decoded")
                }
                verifyExtractedPngs(
                    scratch = scratch,
                    prefix = "frame_",
                    expectedIndices = uniformIndices,
                    design = design,
                    matrix = matrix,
                    expectedContent = expectedContent,
                    reports = reports,
                    results = perFrameOk,
                )
            }

            // Evaluate keyframes: 0 extra FFmpeg passes when clean or clearly broken.
            val decision = evaluateSampledPass(decodedFrameCount, uniformIndices, perFrameOk)
            when {
                decision.accept -> {
                    acceptedByPlaybackRule = true
                    toleratedBlinks.addAll(decision.isolatedFailIndices)
                }
                decision.rejectImmediately -> {
                    errors.add(decision.reason ?: "Encoded animation failed sampled verification")
                }
                else -> {
                    currentCoroutineContext().ensureActive()
                    val probeSession = executeOwnedFfmpeg(
                        buildSelectPngArgs(
                            artifactPath = artifact.absolutePath,
                            pngPattern = probePattern,
                            outputSize = design.outputSize,
                            indices = decision.probeIndices,
                        )
                    )
                    if (!ReturnCode.isSuccess(probeSession.returnCode)) {
                        throw IOException("Encoded animation neighbor probe failed to decode")
                    }
                    verifyExtractedPngs(
                        scratch = scratch,
                        prefix = "probe_",
                        expectedIndices = decision.probeIndices,
                        design = design,
                        matrix = matrix,
                        expectedContent = expectedContent,
                        reports = reports,
                        results = perFrameOk,
                    )
                    val badNeighbor = decision.probeIndices.firstOrNull { perFrameOk[it] != true }
                    if (badNeighbor != null) {
                        val origin = decision.isolatedFailIndices.firstOrNull()?.plus(1) ?: (badNeighbor + 1)
                        errors.add("Sustained unreadable segment near frame $origin (neighbor frame ${badNeighbor + 1} also failed)")
                    } else {
                        // Every isolated failing keyframe had passing +-3f neighbors: brief blink
                        // during live looping playback (pause-and-scan not intended for GIF/animation).
                        acceptedByPlaybackRule = true
                        toleratedBlinks.addAll(decision.isolatedFailIndices)
                    }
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
        return AnimatedScanabilityReport(
            isAllFramesScanReady = decodedFrameCount > 0 && acceptedByPlaybackRule && errors.isEmpty(),
            totalFrames = decodedFrameCount,
            passedFrames = passed,
            frameReports = reports,
            worstSeparation = reports.minOfOrNull { it.contrast.separation } ?: 0f,
            worstQuietZoneMargin = reports.minOfOrNull { it.quietZone.minMargin } ?: 0f,
            failureReasons = errors,
            sampledOnly = decodedFrameCount > reports.size,
            verifiedFrameCount = reports.size,
            transientBlinkFrames = toleratedBlinks,
        )
    }

    private suspend fun verifyExtractedPngs(
        scratch: File,
        prefix: String,
        expectedIndices: List<Int>,
        design: QrDesign,
        matrix: QrMatrix,
        expectedContent: String,
        reports: MutableList<ScanabilityReport>,
        results: MutableMap<Int, Boolean>,
    ) {
        val files = scratch.listFiles()
            ?.filter { it.extension == "png" && it.name.startsWith(prefix) }
            ?.sortedBy { it.name }
            ?: throw IOException("Cannot read decoded animation frames")
        require(files.size == expectedIndices.size) {
            "Expected ${expectedIndices.size} extracted frame(s), found ${files.size}"
        }
        for ((idx, file) in files.withIndex()) {
            currentCoroutineContext().ensureActive()
            val expectedName = String.format(java.util.Locale.US, "%s%06d.png", prefix, idx + 1)
            require(file.name == expectedName) { "Missing decoded animation frame" }
            val frameIndex = expectedIndices[idx]
            val globalFrameNumber = frameIndex + 1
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
                results[frameIndex] = QrExporter.isVerified(report, expectedContent)
            } finally {
                bitmap.recycle()
                file.delete()
            }
        }
    }

    private suspend fun verifyFull(
        context: Context,
        artifact: File,
        matrix: QrMatrix,
        design: QrDesign,
        expectedContent: String,
        expectedFrameCount: Int?,
    ): AnimatedScanabilityReport {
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
        return AnimatedScanabilityReport(
            isAllFramesScanReady = totalFrames > 0 && passed == totalFrames && errors.isEmpty(),
            totalFrames = totalFrames,
            passedFrames = passed,
            frameReports = reports,
            worstSeparation = reports.minOfOrNull { it.contrast.separation } ?: 0f,
            worstQuietZoneMargin = reports.minOfOrNull { it.quietZone.minMargin } ?: 0f,
            failureReasons = errors,
            sampledOnly = false,
            verifiedFrameCount = reports.size,
        )
    }
}
