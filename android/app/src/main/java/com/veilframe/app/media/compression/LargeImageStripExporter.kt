package com.veilframe.app.media.compression

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import com.veilframe.app.media.CompressionResult
import com.veilframe.app.media.ImageBlurScope
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.ImageOutputConfig
import com.veilframe.app.media.blur.ImageBlurEngine
import com.veilframe.app.media.metadata.ImageDpiMetadata
import com.veilframe.app.media.metadata.ImageMetadataWriter
import com.veilframe.app.media.preview.ImagePreviewEngine
import com.veilframe.app.media.transform.ExifOrientationTransform
import com.veilframe.app.media.transform.ExifRasterGeometry
import com.veilframe.app.media.transform.ImageTransformEngine
import com.veilframe.app.media.watermark.WatermarkEngine
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.privacy.PiiNcnnEngine
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Strip/tile exporter for 48-108+ MP images that cannot fit as a single 1:1 ARGB_8888
 * heap bitmap without triggering downsampling. Never substitutes a low-res preview:
 * decodes exact 1:1 source regions via BitmapRegionDecoder + EXIF geometry, applies
 * non-destructive transforms per strip/tile in bounded ~4-8 MiB memory, and streams
 * directly to JPEG (libjpeg-turbo), PNG, BMP, or TIFF — or into a downscaled target bitmap
 * when output resize/crop fits comfortably in heap.
 */
object LargeImageStripExporter {
    private const val TAG = "VeilFrame.StripExport"
    private const val STRIP_PIXELS = 512 * 1024
    private const val TILE_WIDTH = 1024

    internal fun supportsDirectStreamingFormat(format: ImageFormatEncoder.Format): Boolean =
        format == ImageFormatEncoder.Format.JPEG ||
            format == ImageFormatEncoder.Format.PNG ||
            format == ImageFormatEncoder.Format.BMP ||
            format == ImageFormatEncoder.Format.TIFF

    internal data class ExportGeometry(
        val displayWidth: Int,
        val displayHeight: Int,
        val outWidth: Int,
        val outHeight: Int,
        val outputFormat: ImageFormatEncoder.Format,
        val forward: Matrix,
        val inverse: Matrix
    )

    internal fun planGeometry(
        displayWidth: Int,
        displayHeight: Int,
        state: ImageEditState,
        outputConfig: ImageOutputConfig
    ): ExportGeometry {
        require(displayWidth > 0 && displayHeight > 0)
        val plan = ImageTransformEngine.calculateTransformPlan(displayWidth, displayHeight, state, outputConfig)
        val cropL: Int
        val cropT: Int
        val cropR: Int
        val cropB: Int
        if (plan.cropRect != null) {
            cropL = (plan.cropRect.left * displayWidth).toInt().coerceIn(0, displayWidth - 1)
            cropT = (plan.cropRect.top * displayHeight).toInt().coerceIn(0, displayHeight - 1)
            cropR = (plan.cropRect.right * displayWidth).toInt().coerceIn(cropL + 1, displayWidth)
            cropB = (plan.cropRect.bottom * displayHeight).toInt().coerceIn(cropT + 1, displayHeight)
        } else {
            cropL = 0
            cropT = 0
            cropR = displayWidth
            cropB = displayHeight
        }
        val cropW = (cropR - cropL).toFloat()
        val cropH = (cropB - cropT).toFloat()

        // Match ImageTransformEngine rotate/flip bounding semantics before resize
        val rotFlip = Matrix()
        if (state.rotationAngle != 0f) rotFlip.postRotate(state.rotationAngle)
        if (state.flipH || state.flipV) {
            rotFlip.postScale(if (state.flipH) -1f else 1f, if (state.flipV) -1f else 1f)
        }
        val rotBounds = RectF(0f, 0f, cropW, cropH)
        rotFlip.mapRect(rotBounds)
        val rotW = rotBounds.width().roundToInt().coerceAtLeast(1)
        val rotH = rotBounds.height().roundToInt().coerceAtLeast(1)

        val isPassport = state.cropAspect.contains("Passport", ignoreCase = true)
        val outW: Int
        val outH: Int
        when {
            isPassport && state.resizeWidth <= 0 && state.resizeScale == 100 -> {
                outW = 600
                outH = 600
            }
            state.resizeWidth > 0 && state.resizeHeight > 0 -> {
                outW = state.resizeWidth.coerceIn(16, 16384)
                outH = state.resizeHeight.coerceIn(16, 16384)
            }
            state.resizeScale != 100 -> {
                outW = ((rotW * state.resizeScale) / 100).coerceIn(16, 16384)
                outH = ((rotH * state.resizeScale) / 100).coerceIn(16, 16384)
            }
            else -> {
                outW = rotW.coerceAtLeast(16)
                outH = rotH.coerceAtLeast(16)
            }
        }

        val forward = Matrix().apply {
            postTranslate(-cropL.toFloat(), -cropT.toFloat())
            postConcat(rotFlip)
            postTranslate(-rotBounds.left, -rotBounds.top)
            postScale(outW.toFloat() / rotW.toFloat(), outH.toFloat() / rotH.toFloat())
        }
        val inverse = Matrix()
        check(forward.invert(inverse)) { "Non-invertible image export transform matrix" }

        val fmt = ImageFormatEncoder.Format.fromString(
            if (isPassport) "JPG" else outputConfig.format
        )
        return ExportGeometry(displayWidth, displayHeight, outW, outH, fmt, forward, inverse)
    }

    @Suppress("DEPRECATION")
    fun export(
        srcFile: File,
        outFile: File,
        editState: ImageEditState,
        outputConfig: ImageOutputConfig,
        expectedWidth: Int,
        expectedHeight: Int,
        checkpoint: () -> Unit = {},
        forceStreamed: Boolean = false
    ): CompressionResult {
        checkpoint()
        val probe = ImagePreviewEngine.probeInfo(srcFile)
            ?: return CompressionResult(false, outFile.absolutePath, 0L, error = "Cannot read image dimensions")
        if (probe.displayWidth != expectedWidth || probe.displayHeight != expectedHeight) {
            return CompressionResult(
                false, outFile.absolutePath, 0L,
                error = "Source geometry changed (${probe.displayWidth}x${probe.displayHeight} vs ${expectedWidth}x${expectedHeight})"
            )
        }

        val geometryPlan = planGeometry(probe.displayWidth, probe.displayHeight, editState, outputConfig)
        val decoder = try {
            BitmapRegionDecoder.newInstance(srcFile.absolutePath, false)
        } catch (e: Exception) {
            null
        } ?: return CompressionResult(
            false,
            outFile.absolutePath,
            0L,
            error = "${srcFile.name} exceeds safe heap budget and its container does not support striped region decoding"
        )

        val rasterGeo = ExifRasterGeometry(decoder.width, decoder.height, probe.exifOrientation)
        var compactedBitmap: Bitmap? = null
        try {
            check(rasterGeo.width == probe.displayWidth && rasterGeo.height == probe.displayHeight) {
                "Region decoder geometry disagrees with image bounds"
            }

            val outputHeapBytes = geometryPlan.outWidth.toLong() * geometryPlan.outHeight.toLong() * 4L
            val fitsCompactBitmap = !forceStreamed && outputHeapBytes <= ImagePreviewEngine.safeHeapBudgetBytes()

            if (fitsCompactBitmap) {
                val targetBmp = createBitmap(geometryPlan.outWidth, geometryPlan.outHeight)
                compactedBitmap = targetBmp
                renderRegionToBitmap(
                    decoder = decoder,
                    rasterGeo = rasterGeo,
                    geometry = geometryPlan,
                    state = editState,
                    dstOutRect = Rect(0, 0, geometryPlan.outWidth, geometryPlan.outHeight),
                    dstBitmap = targetBmp,
                    checkpoint = checkpoint
                )
                decoder.recycle()
                return ImageCompressionEngine.compress(
                    srcFile = srcFile,
                    outFile = outFile,
                    editState = editState,
                    outputConfig = outputConfig,
                    processedBitmap = targetBmp
                )
            }

            // Full/large output exceeds heap: must stream row-by-row to StreamingJpeg, StreamingRgbaPng, or BMP.
            val targetFormat = geometryPlan.outputFormat
            if (!supportsDirectStreamingFormat(targetFormat)) {
                return CompressionResult(
                    false,
                    outFile.absolutePath,
                    0L,
                    error = "Export size ${geometryPlan.outWidth}×${geometryPlan.outHeight} exceeds device heap for ${targetFormat.displayName}. Choose JPEG, PNG, BMP, or TIFF, or downscale first."
                )
            }

            if (editState.filter != "Default" && editState.filter != "None" &&
                ImageTransformEngine.resolveColorMatrix(editState.filter) == null
            ) {
                return CompressionResult(
                    false, outFile.absolutePath, 0L,
                    error = "Unsupported export color filter: ${editState.filter}"
                )
            }

            val isTargetSizeMode = outputConfig.compressionMode == "target_size" && (outputConfig.targetSizeKb ?: 0) > 0
            if (isTargetSizeMode && targetFormat != ImageFormatEncoder.Format.JPEG) {
                return CompressionResult(
                    false, outFile.absolutePath, 0L,
                    error = "Target size mode at ${geometryPlan.outWidth}×${geometryPlan.outHeight} requires JPEG output."
                )
            }

            return exportStreamed(
                srcFile = srcFile,
                outFile = outFile,
                decoder = decoder,
                rasterGeo = rasterGeo,
                geometry = geometryPlan,
                state = editState,
                outputConfig = outputConfig,
                targetFormat = targetFormat,
                checkpoint = checkpoint
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG, "Striped large-image export failed: ${t.message}", t)
            outFile.delete()
            return CompressionResult(
                false, outFile.absolutePath, 0L,
                error = t.message ?: "Large image strip export failed"
            )
        } finally {
            compactedBitmap?.let { if (!it.isRecycled) it.recycle() }
            try { decoder.recycle() } catch (_: Throwable) {}
        }
    }

    private fun exportStreamed(
        srcFile: File,
        outFile: File,
        decoder: BitmapRegionDecoder,
        rasterGeo: ExifRasterGeometry,
        geometry: ExportGeometry,
        state: ImageEditState,
        outputConfig: ImageOutputConfig,
        targetFormat: ImageFormatEncoder.Format,
        checkpoint: () -> Unit
    ): CompressionResult {
        outFile.parentFile?.mkdirs()
        val stage = File.createTempFile("vf_strip_stage_", ".${targetFormat.extension}", outFile.parentFile)
        val outW = geometry.outWidth
        val outH = geometry.outHeight
        val stripRows = (STRIP_PIXELS / outW).coerceIn(1, outH)
        val stripBmp = createBitmap(outW, stripRows)
        val stripPixels = IntArray(outW * stripRows)

        var bandStartY = -1
        var bandEndY = -1
        fun ensureStrip(y: Int) {
            if (y in bandStartY until bandEndY) return
            checkpoint()
            val bandTop = if (targetFormat == ImageFormatEncoder.Format.BMP) {
                // BMP reads y from bottom to top: align band so sequential downward scan within a band hits cache!
                (y - stripRows + 1).coerceAtLeast(0)
            } else {
                y
            }
            val actualRows = minOf(stripRows, outH - bandTop)
            renderRegionToBitmap(
                decoder = decoder,
                rasterGeo = rasterGeo,
                geometry = geometry,
                state = state,
                dstOutRect = Rect(0, bandTop, outW, bandTop + actualRows),
                dstBitmap = stripBmp,
                checkpoint = checkpoint
            )
            stripBmp.getPixels(stripPixels, 0, outW, 0, 0, outW, actualRows)
            bandStartY = bandTop
            bandEndY = bandTop + actualRows
        }

        fun provideOpaqueRgbRow(y: Int, row: IntArray) {
            ensureStrip(y)
            val localOffset = (y - bandStartY) * outW
            for (x in 0 until outW) {
                row[x] = stripPixels[localOffset + x] or (0xFF shl 24)
            }
        }

        fun provideRgbaRow(y: Int, row: IntArray) {
            ensureStrip(y)
            System.arraycopy(stripPixels, (y - bandStartY) * outW, row, 0, outW)
        }

        var committed = false
        try {
            when (targetFormat) {
                ImageFormatEncoder.Format.JPEG -> {
                    val isTargetSize = outputConfig.compressionMode == "target_size" && (outputConfig.targetSizeKb ?: 0) > 0
                    val quality = if (isTargetSize) {
                        val targetBytes = (outputConfig.targetSizeKb ?: 250).toLong() * 1024L
                        encodeJpegTargetSizeStreamed(
                            stage, outW, outH, targetBytes, checkpoint
                        ) { q ->
                            bandStartY = -1; bandEndY = -1
                            StreamingJpeg.write(stage, outW, outH, q, checkpoint, ::provideOpaqueRgbRow)
                            StreamingJpeg.verify(stage, outW, outH, checkpoint)
                        }
                    } else {
                        val q = outputConfig.quality.coerceIn(5, 100)
                        StreamingJpeg.write(stage, outW, outH, q, checkpoint, ::provideOpaqueRgbRow)
                        StreamingJpeg.verify(stage, outW, outH, checkpoint)
                        true
                    }
                    check(quality && stage.isFile && stage.length() > 0L) {
                        "Target size ${outputConfig.targetSizeKb ?: 250} KB was not achieved for ${outW}×${outH} JPEG."
                    }
                }
                ImageFormatEncoder.Format.PNG -> {
                    stage.outputStream().buffered().use { fos ->
                        StreamingRgbaPng.write(fos, outW, outH, dpi = outputConfig.dpi, checkpoint = checkpoint, readRow = ::provideRgbaRow)
                    }
                    checkpoint()
                    stage.inputStream().buffered().use { fis ->
                        StreamingPngVerifier.verify(fis, outW, outH, checkpoint)
                    }
                }
                ImageFormatEncoder.Format.BMP -> {
                    check(ImageFormatEncoder.writeBmpStream(stage, outW, outH, dpi = outputConfig.dpi, checkpoint = checkpoint, readRow = ::provideOpaqueRgbRow)) {
                        "Streaming BMP encoding failed"
                    }
                }
                ImageFormatEncoder.Format.TIFF -> {
                    val includeAlpha = state.bgType == "Transparent"
                    val rowProvider = if (includeAlpha) ::provideRgbaRow else ::provideOpaqueRgbRow
                    StreamingTiff.write(
                        outFile = stage,
                        width = outW,
                        height = outH,
                        includeAlpha = includeAlpha,
                        dpi = outputConfig.dpi ?: 72,
                        checkpoint = checkpoint,
                        readRow = rowProvider
                    )
                    checkpoint()
                    StreamingTiff.verify(
                        file = stage,
                        expectedWidth = outW,
                        expectedHeight = outH,
                        expectedAlpha = includeAlpha,
                        checkpoint = checkpoint
                    )
                }
                else -> error("Unsupported streaming format $targetFormat")
            }

            check(ImageContainerContract.matches(stage, targetFormat)) {
                "Encoder output is not the requested ${targetFormat.displayName} container"
            }
            val requestedDpi = outputConfig.dpi
            if (requestedDpi != null && targetFormat == ImageFormatEncoder.Format.JPEG) {
                check(ImageDpiMetadata.applyDpiToFile(stage, targetFormat.extension, requestedDpi)) {
                    "Requested $requestedDpi DPI metadata could not be written for JPEG"
                }
            }
            if (!state.stripExif && ImageMetadataWriter.hasCustomTags(state)) {
                check(targetFormat == ImageFormatEncoder.Format.JPEG) { "Custom EXIF is supported only for JPEG export" }
                check(ImageMetadataWriter.applyMetadata(stage, state, dpi = requestedDpi)) { "Requested EXIF metadata could not be written" }
                check(ImageContainerContract.matches(stage, targetFormat)) { "Metadata operation altered container" }
            }
            if (outFile.exists()) check(outFile.delete()) { "Cannot replace old encoded output" }
            check(stage.renameTo(outFile) || stage.copyTo(outFile, overwrite = true).let { true }) {
                "Cannot finalize striped output file"
            }
            stage.delete()
            committed = true
            val outSize = outFile.length()
            val origSize = srcFile.length()
            val savings = if (origSize > 0) ((origSize - outSize).toDouble() / origSize.toDouble() * 100.0) else 0.0
            return CompressionResult(
                success = outSize > 0L,
                outputPath = outFile.absolutePath,
                sizeBytes = outSize,
                savingsPercent = savings,
                error = if (outSize > 0L) null else "Encoded output file is empty"
            )
        } finally {
            if (!stripBmp.isRecycled) stripBmp.recycle()
            if (!committed) stage.delete()
        }
    }

    private fun encodeJpegTargetSizeStreamed(
        stage: File,
        width: Int,
        height: Int,
        targetBytes: Long,
        checkpoint: () -> Unit,
        renderAtQuality: (Int) -> Unit
    ): Boolean {
        val candidateBest = File.createTempFile("vf_strip_best_", ".jpg", stage.parentFile)
        var bestFound = false
        try {
            // Bounded search: 5 iterations converges within ~3 quality points on massive JPEGs without excessive re-decodes.
            var lo = 10
            var hi = 92
            for (step in 0 until 5) {
                checkpoint()
                val mid = (lo + hi) / 2
                stage.delete()
                renderAtQuality(mid)
                if (stage.isFile && stage.length() in 1L..targetBytes) {
                    stage.copyTo(candidateBest, overwrite = true)
                    bestFound = true
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
                if (lo > hi) break
            }
            if (bestFound && candidateBest.isFile && candidateBest.length() <= targetBytes) {
                candidateBest.copyTo(stage, overwrite = true)
                return true
            }
            return false
        } finally {
            candidateBest.delete()
        }
    }

    /**
     * Renders output region [dstOutRect] (`0..outW x 0..outH`) into top-left `[0..dstOutRect.width, 0..dstOutRect.height]`
     * of [dstBitmap] using bounded decoded raw patches in memory.
     */
    private fun renderRegionToBitmap(
        decoder: BitmapRegionDecoder,
        rasterGeo: ExifRasterGeometry,
        geometry: ExportGeometry,
        state: ImageEditState,
        dstOutRect: Rect,
        dstBitmap: Bitmap,
        checkpoint: () -> Unit
    ) {
        val outCanvas = Canvas(dstBitmap)
        dstBitmap.eraseColor(Color.TRANSPARENT)

        val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val colorMatrix = ImageTransformEngine.resolveColorMatrix(state.filter)
        if (colorMatrix != null) {
            tilePaint.colorFilter = ColorMatrixColorFilter(colorMatrix)
        }

        val blurActive = state.blurScope != ImageBlurScope.NONE
        val halo = if (blurActive) minOf(96, state.blurRadius.coerceIn(1, 100) * 2 + 4) else 4
        val regionOpts = BitmapFactory.Options().apply {
            inSampleSize = 1
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        // Break wide strips into bounded X-tiles so decoded raw patch stays small even on panoramic 108MP sources.
        val bandH = dstOutRect.height()
        val ySteps = (bandH + 511) / 512
        for (ys in 0 until ySteps) {
            val subTop = dstOutRect.top + ys * 512
            val subBottom = minOf(dstOutRect.bottom, subTop + 512)
            var subLeft = dstOutRect.left
            while (subLeft < dstOutRect.right) {
                checkpoint()
                val subRight = minOf(dstOutRect.right, subLeft + TILE_WIDTH)

                val mappedSrc = RectF(subLeft.toFloat(), subTop.toFloat(), subRight.toFloat(), subBottom.toFloat())
                geometry.inverse.mapRect(mappedSrc)

                val srcL = floor(mappedSrc.left - halo).toInt().coerceIn(0, geometry.displayWidth - 1)
                val srcT = floor(mappedSrc.top - halo).toInt().coerceIn(0, geometry.displayHeight - 1)
                val srcR = ceil(mappedSrc.right + halo).toInt().coerceIn(srcL + 1, geometry.displayWidth)
                val srcB = ceil(mappedSrc.bottom + halo).toInt().coerceIn(srcT + 1, geometry.displayHeight)

                val rawRect = rasterGeo.rawBounds(srcL, srcT, srcR, srcB)
                val rawPatch = decoder.decodeRegion(rawRect, regionOpts)
                    ?: throw IOException("Region decode returned null at raw rect $rawRect")
                var patch = try {
                    ExifOrientationTransform.applyToBitmap(rawPatch, rasterGeo.orientation, recycleSource = true)
                } catch (t: Throwable) {
                    if (!rawPatch.isRecycled) rawPatch.recycle()
                    throw t
                }
                if (!patch.isMutable && state.piiDetections.isNotEmpty()) {
                    val mut = patch.copy(Bitmap.Config.ARGB_8888, true) ?: patch
                    if (mut !== patch) patch.recycle()
                    patch = mut
                }

                try {
                    // Apply intersecting PII detections inside source patch coordinates
                    if (state.piiDetections.isNotEmpty()) {
                        val patchRectF = RectF(srcL.toFloat(), srcT.toFloat(), srcR.toFloat(), srcB.toFloat())
                        val localDetections = mutableListOf<PiiDetection>()
                        for (det in state.piiDetections) {
                            if (RectF.intersects(patchRectF, det.rect)) {
                                val clipped = RectF(det.rect)
                                if (clipped.intersect(patchRectF)) {
                                    clipped.offset(-srcL.toFloat(), -srcT.toFloat())
                                    if (clipped.width() > 0f && clipped.height() > 0f) {
                                        localDetections += det.copy(rect = clipped)
                                    }
                                }
                            }
                        }
                        if (localDetections.isNotEmpty()) {
                            val redacted = PiiNcnnEngine.applyRedaction(patch, localDetections, state.piiRedactionStyle)
                            if (redacted !== patch) {
                                patch.recycle()
                                patch = redacted
                            }
                        }
                    }

                    // Apply requested blur effect cleanly on source patch (halo guarantees seam-free borders)
                    if (blurActive) {
                        val blurred: Bitmap = when (state.blurScope) {
                            ImageBlurScope.FULL -> ImageBlurEngine.applyBlur(patch, state.blurType, state.blurRadius)
                            ImageBlurScope.BACKGROUND -> ImageBlurEngine.applyBgBlur(
                                patch, state.blurType, state.blurRadius,
                                cropMaskToSourcePatch(state.blurBgSubjectCutout, srcL, srcT, srcR, srcB, geometry.displayWidth, geometry.displayHeight)
                            )
                            ImageBlurScope.BRUSH -> {
                                val mask = state.blurBrushMask
                                if (mask != null) {
                                    val patchBrush = cropMaskToSourcePatch(mask, srcL, srcT, srcR, srcB, geometry.displayWidth, geometry.displayHeight)
                                    if (patchBrush != null) {
                                        ImageBlurEngine.applyBrushMaskBlur(patch, state.blurType, state.blurRadius, patchBrush).also {
                                            patchBrush.recycle()
                                        }
                                    } else patch
                                } else patch
                            }
                            else -> patch
                        }
                        if (blurred !== patch) {
                            patch.recycle()
                            patch = blurred
                        }
                        if (state.blurScope != ImageBlurScope.BRUSH && state.blurBrushMask != null) {
                            val patchBrush = cropMaskToSourcePatch(
                                state.blurBrushMask, srcL, srcT, srcR, srcB, geometry.displayWidth, geometry.displayHeight
                            )
                            val composed = if (patchBrush != null) {
                                ImageBlurEngine.applyBrushMaskBlur(patch, state.blurType, state.blurRadius, patchBrush).also {
                                    patchBrush.recycle()
                                }
                            } else patch
                            if (composed !== patch) {
                                patch.recycle()
                                patch = composed
                            }
                        }
                    }

                    // Apply background fill before drawing filtered tile when needed (color filter applies to composite)
                    if (state.bgType != "Transparent") {
                        val bgPaint = Paint().apply {
                            color = if (state.bgType.contains("White", ignoreCase = true)) Color.WHITE else Color.BLACK
                            style = Paint.Style.FILL
                            colorFilter = tilePaint.colorFilter
                        }
                        outCanvas.withSave {
                            clipRect(
                                (subLeft - dstOutRect.left).toFloat(),
                                (subTop - dstOutRect.top).toFloat(),
                                (subRight - dstOutRect.left).toFloat(),
                                (subBottom - dstOutRect.top).toFloat()
                            )
                            drawRect(
                                (subLeft - dstOutRect.left).toFloat(),
                                (subTop - dstOutRect.top).toFloat(),
                                (subRight - dstOutRect.left).toFloat(),
                                (subBottom - dstOutRect.top).toFloat(),
                                bgPaint
                            )
                        }
                    }

                    val tileMatrix = Matrix().apply {
                        postTranslate(srcL.toFloat(), srcT.toFloat())
                        postConcat(geometry.forward)
                        postTranslate(-dstOutRect.left.toFloat(), -dstOutRect.top.toFloat())
                    }
                    outCanvas.withSave {
                        clipRect(
                            (subLeft - dstOutRect.left).toFloat(),
                            (subTop - dstOutRect.top).toFloat(),
                            (subRight - dstOutRect.left).toFloat(),
                            (subBottom - dstOutRect.top).toFloat()
                        )
                        drawBitmap(patch, tileMatrix, tilePaint)
                    }
                } finally {
                    if (!patch.isRecycled) patch.recycle()
                }

                subLeft = subRight
            }
        }

        // Composite text watermark on any output strip overlapping its global coordinates
        val watermark = WatermarkEngine.prepareWatermark(geometry.outWidth, geometry.outHeight, state)
        if (watermark != null) {
            outCanvas.withSave {
                translate(-dstOutRect.left.toFloat(), -dstOutRect.top.toFloat())
                drawText(watermark.text, watermark.baselineX, watermark.baselineY, watermark.paint)
            }
        }
    }

    private fun cropMaskToSourcePatch(
        fullMask: Bitmap?,
        srcL: Int,
        srcT: Int,
        srcR: Int,
        srcB: Int,
        displayWidth: Int,
        displayHeight: Int
    ): Bitmap? {
        if (fullMask == null || fullMask.isRecycled) return null
        val patchW = (srcR - srcL).coerceAtLeast(1)
        val patchH = (srcB - srcT).coerceAtLeast(1)
        val scaleX = fullMask.width.toFloat() / displayWidth.toFloat().coerceAtLeast(1f)
        val scaleY = fullMask.height.toFloat() / displayHeight.toFloat().coerceAtLeast(1f)
        val out = createBitmap(patchW, patchH)
        val canvas = Canvas(out)
        val srcRectF = RectF(srcL * scaleX, srcT * scaleY, srcR * scaleX, srcB * scaleY)
        val srcRect = Rect(
            floor(srcRectF.left).toInt().coerceIn(0, fullMask.width - 1),
            floor(srcRectF.top).toInt().coerceIn(0, fullMask.height - 1),
            ceil(srcRectF.right).toInt().coerceIn(1, fullMask.width),
            ceil(srcRectF.bottom).toInt().coerceIn(1, fullMask.height)
        )
        canvas.drawBitmap(fullMask, srcRect, Rect(0, 0, patchW, patchH), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
