package com.veilframe.app.media.compression

import android.graphics.Bitmap
import android.util.Log
import com.veilframe.app.media.CompressionResult
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.ImageOutputConfig
import com.veilframe.app.media.metadata.ImageDpiMetadata
import com.veilframe.app.media.metadata.ImageMetadataWriter
import java.io.File
import java.util.Locale
import androidx.core.graphics.scale

/**
 * Dedicated compression engine for Image Studio.
 * Handles:
 * - Multi-format encoding (JPEG, PNG, WEBP, BMP, TIFF, GIF, HEIF, HEIC, AVIF)
 * - Iterative binary-search target-size solver (retains best under target + dimension fallback)
 * - Post-encode size verification
 * - Metadata dispatch (Sanitizer for strip, Writer for custom EXIF)
 */
object ImageCompressionEngine {

    private const val TAG = "VeilFrame.ImageCompressionEngine"

    fun compress(
        srcFile: File,
        outFile: File,
        editState: ImageEditState,
        outputConfig: ImageOutputConfig,
        processedBitmap: Bitmap
    ): CompressionResult {
        var workingBmp = processedBitmap
        var tempProbeFile: File? = null
        var committed = false
        return try {
            outFile.parentFile?.mkdirs()
            if (outFile.exists()) check(outFile.delete()) { "Cannot replace old encoded output" }

            val targetFormat = ImageFormatEncoder.Format.fromString(outputConfig.format)
            val targetSizeKb = outputConfig.targetSizeKb ?: 250
            val isTargetSizeMode = outputConfig.compressionMode == "target_size" && targetSizeKb > 0
            val targetBytes = targetSizeKb.toLong() * 1024L

            val probe = File.createTempFile("vf_probe_", ".${targetFormat.extension}", outFile.parentFile)
            tempProbeFile = probe

            if (isTargetSizeMode) {
                var bestFileUnderTarget = false
                // Lossless formats should try their original dimensions before any resize.
                if (!targetFormat.supportsQuality) {
                    val ok = ImageFormatEncoder.encodeImage(workingBmp, probe, targetFormat, 100, dpi = outputConfig.dpi)
                    if (ok && ImageContainerContract.matches(probe, targetFormat) && probe.length() <= targetBytes) {
                        probe.copyTo(outFile, overwrite = true)
                        bestFileUnderTarget = true
                    }
                }

                if (targetFormat.supportsQuality) {
                    var low = 5
                    var high = 95
                    for (iter in 0 until 8) {
                        val mid = (low + high) / 2
                        probe.delete()
                        val ok = ImageFormatEncoder.encodeImage(workingBmp, probe, targetFormat, mid, dpi = outputConfig.dpi)
                        if (ok && ImageContainerContract.matches(probe, targetFormat) && probe.length() <= targetBytes) {
                            probe.copyTo(outFile, overwrite = true)
                            bestFileUnderTarget = true
                            low = mid + 1 // try higher quality
                        } else {
                            high = mid - 1 // reduce quality
                        }
                        if (low > high) break
                    }
                }

                // If quality iteration was not enough or format is lossless, downscale dimensions
                if (!bestFileUnderTarget || (outFile.exists() && outFile.length() > targetBytes) || !outFile.exists()) {
                    var scale = 0.85f
                    for (downscaleAttempt in 0 until 6) {
                        // Every trial derives from the original processed pixels rather than
                        // successively resampling an already degraded image.
                        val newW = (processedBitmap.width * scale).toInt().coerceIn(1, processedBitmap.width)
                        val newH = (processedBitmap.height * scale).toInt().coerceIn(1, processedBitmap.height)
                        val downscaled = try {
                            processedBitmap.scale(newW, newH)
                        } catch (_: Exception) { null }

                        if (downscaled != null) {
                            if (workingBmp !== processedBitmap && workingBmp !== downscaled) workingBmp.recycle()
                            workingBmp = downscaled

                            probe.delete()
                            val probeQ = if (targetFormat.supportsQuality) 30 else 100
                            val ok = ImageFormatEncoder.encodeImage(workingBmp, probe, targetFormat, probeQ, dpi = outputConfig.dpi)
                            if (ok && ImageContainerContract.matches(probe, targetFormat) && probe.length() <= targetBytes) {
                                probe.copyTo(outFile, overwrite = true)
                                bestFileUnderTarget = true
                                break
                            }
                        }
                        scale -= 0.15f
                    }
                }

                probe.delete()

                if (!bestFileUnderTarget || !outFile.exists() || outFile.length() > targetBytes) {
                    // A finite search cannot prove a mathematical minimum, and a
                    // failed encode is not a measured file size.
                    probe.delete()
                    val ok = ImageFormatEncoder.encodeImage(workingBmp, probe, targetFormat, 15)
                    val minBytes = if (ok && ImageContainerContract.matches(probe, targetFormat)) probe.length() else 0L
                    probe.delete()
                    val detail = if (minBytes > 0) " Last valid trial: $minBytes bytes." else " Encoder could not produce a valid trial."
                    return CompressionResult(
                        success = false,
                        outputPath = outFile.absolutePath,
                        sizeBytes = minBytes,
                        error = "Target size ${targetSizeKb} KB was not achieved by the bounded ${targetFormat.displayName} search.$detail Try a larger target size or explicit resizing."
                    )
                }
            } else {
                // Quality mode: direct encode
                check(ImageFormatEncoder.encodeImage(workingBmp, outFile, targetFormat, outputConfig.quality, dpi = outputConfig.dpi)) {
                    "Encoder failed for ${targetFormat.displayName}"
                }
            }

            check(ImageContainerContract.matches(outFile, targetFormat)) {
                "Encoder output is not the requested ${targetFormat.displayName} container"
            }
            val requestedDpi = outputConfig.dpi
            if (requestedDpi != null && ImageDpiMetadata.supportsDpiMetadata(targetFormat.extension)) {
                check(ImageDpiMetadata.applyDpiToFile(outFile, targetFormat.extension, requestedDpi)) {
                    "Requested ${requestedDpi} DPI metadata could not be written for ${targetFormat.displayName}"
                }
            }
            // This is a fresh pixel encode, never a source-file copy. Do not run the
            // generic EXIF scrubber's format-changing pixel re-encode fallback.
            // Only explicitly requested custom metadata is written to supported JPEG.
            if (!editState.stripExif && ImageMetadataWriter.hasCustomTags(editState)) {
                check(targetFormat == ImageFormatEncoder.Format.JPEG) { "Custom EXIF is supported only for JPEG export" }
                check(ImageMetadataWriter.applyMetadata(outFile, editState, dpi = requestedDpi)) { "Requested EXIF metadata could not be written" }
            }
            check(ImageContainerContract.matches(outFile, targetFormat)) { "Metadata operation changed the requested image container" }

            val targetBytesLimit = if (isTargetSizeMode) targetSizeKb.toLong() * 1024L else Long.MAX_VALUE
            val isSuccess = outFile.exists() && outFile.length() > 0L && outFile.length() <= targetBytesLimit
            if (isSuccess) {
                val outSize = outFile.length()
                val origSize = srcFile.length()
                val savings = if (origSize > 0) ((origSize - outSize).toDouble() / origSize.toDouble() * 100.0) else 0.0
                committed = true
                CompressionResult(
                    success = true,
                    outputPath = outFile.absolutePath,
                    sizeBytes = outSize,
                    savingsPercent = savings,
                    error = null
                )
            } else {
                val outSize = if (outFile.exists()) outFile.length() else 0L
                try { outFile.delete() } catch (_: Exception) {}
                val errMsg = if (isTargetSizeMode && outSize > targetBytesLimit) {
                    "Target ceiling exceeded: output was ${outSize / 1024} KB (requested target: ${targetSizeKb} KB)"
                } else {
                    "Failed to write encoded image file"
                }
                CompressionResult(
                    success = false,
                    outputPath = outFile.absolutePath,
                    sizeBytes = 0L,
                    savingsPercent = 0.0,
                    error = errMsg
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Image compression failed: ${e.message}", e)
            try { outFile.delete() } catch (_: Exception) {}
            CompressionResult(
                success = false,
                outputPath = outFile.absolutePath,
                sizeBytes = 0L,
                savingsPercent = 0.0,
                error = e.message ?: "Unknown compression error"
            )
        } finally {
            if (workingBmp !== processedBitmap && !workingBmp.isRecycled) workingBmp.recycle()
            tempProbeFile?.delete()
            if (!committed) outFile.delete()
        }
    }

    /**
     * Performs a fast probe encode of a rendered bitmap (such as 600x600 Passport)
     * using the exact codec, quality, and metadata parameters to measure concrete size.
     */
    fun probeEncodeBytes(
        bitmap: Bitmap,
        outputConfig: ImageOutputConfig
    ): Long {
        val targetFormat = ImageFormatEncoder.Format.fromString(outputConfig.format)
        val quality = outputConfig.quality.coerceIn(5, 100)
        val tempFile = File.createTempFile("vf_probe_", ".${targetFormat.extension}")
        return try {
            val ok = ImageFormatEncoder.encodeImage(bitmap, tempFile, targetFormat, quality)
            if (ok && tempFile.exists()) tempFile.length() else 0L
        } catch (_: Throwable) {
            0L
        } finally {
            try { tempFile.delete() } catch (_: Throwable) {}
        }
    }

    /**
     * Formats byte size change truthfully: negative when shrunk ("-63%"),
     * positive when output grew ("+56%"), or "0%" when unchanged.
     */
    fun formatSizeDeltaPercent(originalBytes: Long, outputBytes: Long): String {
        if (originalBytes <= 0L || outputBytes <= 0L) return "0%"
        val pct = kotlin.math.round(((outputBytes - originalBytes).toDouble() / originalBytes.toDouble()) * 100.0).toInt()
        return when {
            pct < 0 -> "$pct%"
            pct > 0 -> "+$pct%"
            else -> "0%"
        }
    }

    /**
     * Scales a real probe-encode byte count from preview pixel area up/down to target pixel area.
     * Encoded size grows sublinearly with pixel count for photographic images and flat PNGs.
     */
    fun scaleProbeEstimate(
        probeBytes: Long,
        probeWidth: Int,
        probeHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        format: ImageFormatEncoder.Format,
    ): Long {
        if (probeBytes <= 0L) return 0L
        val probePixels = (probeWidth.toLong() * probeHeight.toLong()).coerceAtLeast(1L)
        val targetPixels = (targetWidth.toLong() * targetHeight.toLong()).coerceAtLeast(1L)
        if (probePixels == targetPixels) return probeBytes.coerceAtLeast(1024L)
        val exponent = when (format) {
            ImageFormatEncoder.Format.BMP -> 1.0
            ImageFormatEncoder.Format.PNG -> 0.80
            else -> 0.88
        }
        val ratio = targetPixels.toDouble() / probePixels.toDouble()
        val scaled = probeBytes.toDouble() * Math.pow(ratio, exponent)
        return scaled.toLong().coerceAtLeast(1024L)
    }

    /**
     * Computes empirical fallback size estimate while debounced probe encoding executes.
     */
    fun estimateOutputBytes(
        originalBytes: Long,
        origWidth: Int,
        origHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        outputConfig: ImageOutputConfig
    ): Long {
        if (outputConfig.compressionMode == "target_size") {
            val targetKb = outputConfig.targetSizeKb ?: 250
            return (targetKb * 1024L).coerceAtLeast(1024L)
        }

        val targetFormat = ImageFormatEncoder.Format.fromString(outputConfig.format)
        val targetPixels = (targetWidth.toLong() * targetHeight.toLong()).coerceAtLeast(1L)
        val origPixels = (origWidth.toLong() * origHeight.toLong()).coerceAtLeast(1L)
        val dimRatio = targetPixels.toDouble() / origPixels.toDouble()
        val quality = outputConfig.quality.coerceIn(5, 100)

        return when (targetFormat) {
            ImageFormatEncoder.Format.BMP -> {
                // Exact standard 24-bit uncompressed Windows DIB bitmap:
                // Row size is padded to 4-byte boundary: (width * 3 + 3) & ~3
                val rowBytes = ((targetWidth * 3L + 3) and 3.inv().toLong())
                rowBytes * targetHeight + 54L
            }
            ImageFormatEncoder.Format.JPEG -> {
                val qFactor = if (quality >= 85) {
                    1.0 + (quality - 85) * 0.035
                } else {
                    Math.pow(quality / 85.0, 1.35)
                }
                val pixelBaseline = (targetPixels * 0.16 * qFactor).toLong()
                if (originalBytes > 0) {
                    // Guard against wildly misleading scaling when source is a tiny PNG or huge BMP.
                    val srcScaled = (originalBytes * dimRatio * qFactor).toLong()
                    srcScaled.coerceIn(
                        minOf(pixelBaseline, (originalBytes * dimRatio * 0.45).toLong()).coerceAtLeast(1024L),
                        maxOf(pixelBaseline * 2L, 64L * 1024L),
                    )
                } else {
                    pixelBaseline.coerceAtLeast(1024L)
                }
            }
            ImageFormatEncoder.Format.WEBP -> {
                val qFactor = if (quality >= 85) {
                    1.0 + (quality - 85) * 0.03
                } else {
                    Math.pow(quality / 85.0, 1.3)
                }
                val pixelBaseline = (targetPixels * 0.11 * qFactor).toLong()
                if (originalBytes > 0) {
                    val srcScaled = (originalBytes * dimRatio * 0.72 * qFactor).toLong()
                    srcScaled.coerceIn(1024L, maxOf(pixelBaseline * 2L, 64L * 1024L))
                } else {
                    pixelBaseline.coerceAtLeast(1024L)
                }
            }
            ImageFormatEncoder.Format.PNG -> {
                // Deflate lossless compression for photographic content averages ~1.1 bytes/pixel;
                // graphics/screenshots can be far smaller, so prefer probe encode when available.
                if (originalBytes > 0) {
                    val candidate = (originalBytes * dimRatio).toLong()
                    minOf(candidate.coerceAtLeast(1024L), (targetPixels * 1.4).toLong().coerceAtLeast(1024L))
                } else {
                    (targetPixels * 1.1).toLong().coerceAtLeast(1024L)
                }
            }
            ImageFormatEncoder.Format.HEIF, ImageFormatEncoder.Format.HEIC, ImageFormatEncoder.Format.AVIF -> {
                // Advanced intra-coding achieves ~45-55% smaller size than JPEG
                val qFactor = Math.pow(quality / 85.0, 1.4)
                val pixelBaseline = (targetPixels * 0.08 * qFactor).toLong()
                if (originalBytes > 0) {
                    val srcScaled = (originalBytes * dimRatio * 0.50 * qFactor).toLong()
                    srcScaled.coerceIn(1024L, maxOf(pixelBaseline * 2L, 64L * 1024L))
                } else {
                    pixelBaseline.coerceAtLeast(1024L)
                }
            }
            ImageFormatEncoder.Format.TIFF -> {
                (targetPixels * 2.0).toLong().coerceAtLeast(1024L)
            }
            ImageFormatEncoder.Format.GIF -> {
                (targetPixels * 0.65).toLong().coerceAtLeast(1024L)
            }
        }
    }
}
