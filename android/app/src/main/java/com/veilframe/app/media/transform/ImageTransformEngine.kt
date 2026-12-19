package com.veilframe.app.media.transform

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import com.veilframe.app.media.CropSpec
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.watermark.WatermarkEngine
import com.veilframe.app.privacy.PiiNcnnEngine
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale

/**
 * Authoritative non-destructive image transformation engine.
 * Deterministic pipeline:
 * Crop -> Rotate/Flip -> Resize -> Background Fill -> Color Filter -> Watermark
 */
object ImageTransformEngine {
    private const val TAG = "ImageTransformEngine"

    fun calculateTransformPlan(
        origFullW: Int,
        origFullH: Int,
        state: ImageEditState,
        outputConfig: com.veilframe.app.media.ImageOutputConfig
    ): ImageTransformPlan {
        val isPassport = state.cropAspect.contains("Passport", ignoreCase = true)
        val cropRect: CropSpec? = if (isPassport) {
            val minDim = minOf(origFullW, origFullH).toFloat()
            val left = ((origFullW - minDim) / 2f) / origFullW.toFloat().coerceAtLeast(1f)
            val top = ((origFullH - minDim) / 2f) / origFullH.toFloat().coerceAtLeast(1f)
            CropSpec(left, top, 1f - left, 1f - top)
        } else if (state.isCropped()) {
            if (state.cropLeft > 0.001f || state.cropTop > 0.001f || state.cropRight < 0.999f || state.cropBottom < 0.999f) {
                CropSpec(state.cropLeft, state.cropTop, state.cropRight, state.cropBottom)
            } else {
                val ratio = when (state.cropAspect) {
                    "1:1" -> 1.0f
                    "4:3" -> 4f / 3f
                    "3:4" -> 3f / 4f
                    "16:9" -> 16f / 9f
                    "9:16" -> 9f / 16f
                    else -> null
                }
                if (ratio != null) {
                    var targetW = origFullW.toFloat()
                    var targetH = origFullW / ratio
                    if (targetH > origFullH) {
                        targetH = origFullH.toFloat()
                        targetW = origFullH * ratio
                    }
                    val left = ((origFullW - targetW) / 2f) / origFullW.toFloat().coerceAtLeast(1f)
                    val top = ((origFullH - targetH) / 2f) / origFullH.toFloat().coerceAtLeast(1f)
                    CropSpec(left, top, 1f - left, 1f - top)
                } else null
            }
        } else null

        val targetW: Int
        val targetH: Int
        if (isPassport) {
            targetW = 600
            targetH = 600
        } else if (state.resizeWidth > 0 && state.resizeHeight > 0) {
            targetW = state.resizeWidth.coerceIn(16, 16384)
            targetH = state.resizeHeight.coerceIn(16, 16384)
        } else if (state.resizeScale != 100) {
            val baseW = if (cropRect != null) (origFullW * cropRect.width).toInt() else origFullW
            val baseH = if (cropRect != null) (origFullH * cropRect.height).toInt() else origFullH
            targetW = ((baseW * state.resizeScale) / 100).coerceIn(16, 16384)
            targetH = ((baseH * state.resizeScale) / 100).coerceIn(16, 16384)
        } else {
            targetW = if (cropRect != null) (origFullW * cropRect.width).toInt().coerceAtLeast(16) else origFullW
            targetH = if (cropRect != null) (origFullH * cropRect.height).toInt().coerceAtLeast(16) else origFullH
        }

        return ImageTransformPlan(
            sourceWidth = origFullW,
            sourceHeight = origFullH,
            cropRect = cropRect,
            rotationDegrees = state.rotationAngle,
            flipH = state.flipH,
            flipV = state.flipV,
            targetWidth = targetW,
            targetHeight = targetH,
            outputFormat = if (isPassport) "JPG" else outputConfig.format,
            quality = outputConfig.quality,
            orientationPolicy = OrientationPolicy.NORMALIZE_EXIF,
            metadataPolicy = if (state.stripExif) MetadataPolicy.STRIP_ALL else MetadataPolicy.CUSTOM_EXIF
        )
    }

    fun transform(
        src: Bitmap,
        state: ImageEditState,
        origFullW: Int = src.width,
        origFullH: Int = src.height,
        useFullRes: Boolean = false,
        sourceExifOrientation: Int = androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL,
        mutateInputAllowed: Boolean = false
    ): Bitmap {
        // Export may not silently omit a user-selected crop, blur, resize or
        // color transform. Preview rendering can degrade visually and report a
        // warning; useFullRes=true is the strict, fail-closed export path.
        var result = src
        fun adopt(next: Bitmap) {
            val previous=result
            result=next
            if(previous!==src && previous!==next && !previous.isRecycled) previous.recycle()
        }
        var complete=false
        try {
            // -1. Bake EXIF orientation before coordinates/crops if caller supplied an unrotated raster.
            val normalizedOrientation = ExifOrientationTransform.normalizeCode(sourceExifOrientation)
            var displayFullW = origFullW
            var displayFullH = origFullH
            if (normalizedOrientation != androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL) {
                adopt(ExifOrientationTransform.applyToBitmap(result, normalizedOrientation, recycleSource = false))
                val (dw, dh) = ExifOrientationTransform.displayDimensions(origFullW, origFullH, normalizedOrientation)
                displayFullW = dw
                displayFullH = dh
            }

            // 0. Layer C Isolated Redaction (AI PII Auto-Redactor)
            if (state.piiDetections.isNotEmpty()) {
                val scaledDetections = PiiNcnnEngine.scaleDetections(
                    detections = state.piiDetections,
                    srcW = displayFullW,
                    srcH = displayFullH,
                    dstW = result.width,
                    dstH = result.height
                )
                val ownsMutableResult = (result !== src && result.isMutable) || (mutateInputAllowed && result.isMutable)
                if (!ownsMutableResult) {
                    adopt(requireNotNull(result.copy(Bitmap.Config.ARGB_8888, true)) { "Cannot allocate redaction bitmap" })
                }
                adopt(PiiNcnnEngine.applyRedaction(result, scaledDetections, state.piiRedactionStyle))
            }

            // 1. Crop
            if (state.isCropped()) {
                val cropL = (state.cropLeft * result.width).toInt().coerceIn(0, result.width - 1)
                val cropT = (state.cropTop * result.height).toInt().coerceIn(0, result.height - 1)
                val cropR = (state.cropRight * result.width).toInt().coerceIn(cropL + 1, result.width)
                val cropB = (state.cropBottom * result.height).toInt().coerceIn(cropT + 1, result.height)
                try {
                    adopt(Bitmap.createBitmap(result, cropL, cropT, cropR - cropL, cropB - cropT))
                } catch (e: Exception) {
                    if (useFullRes) throw IllegalStateException("Export crop failed; refusing an unedited image", e)
                    Log.w(TAG, "Crop preview error: ${e.message}", e)
                }
            } else if (state.cropAspect != "Free" && state.cropAspect != "Original") {
                val ratio = when {
                    state.cropAspect == "1:1" || state.cropAspect.contains("Passport", ignoreCase = true) -> 1.0f
                    state.cropAspect == "4:3" -> 4f / 3f
                    state.cropAspect == "3:4" -> 3f / 4f
                    state.cropAspect == "16:9" -> 16f / 9f
                    state.cropAspect == "9:16" -> 9f / 16f
                    else -> null
                }
                if (ratio != null) {
                    val origW = result.width.toFloat()
                    val origH = result.height.toFloat()
                    var targetW = origW
                    var targetH = origW / ratio
                    if (targetH > origH) {
                        targetH = origH
                        targetW = origH * ratio
                    }
                    val left = ((origW - targetW) / 2f).toInt().coerceAtLeast(0)
                    val top = ((origH - targetH) / 2f).toInt().coerceAtLeast(0)
                    val w = targetW.toInt().coerceIn(1, result.width - left)
                    val h = targetH.toInt().coerceIn(1, result.height - top)
                    try {
                        adopt(Bitmap.createBitmap(result, left, top, w, h))
                    } catch (e: Exception) {
                        if (useFullRes) throw IllegalStateException("Export aspect crop failed; refusing an unedited image", e)
                        Log.w(TAG, "Aspect crop preview error: ${e.message}", e)
                    }
                }
            }

            // 2. Rotate & Flip
            if (state.rotationAngle != 0f || state.flipH || state.flipV) {
                try {
                    val matrix = Matrix()
                    if (state.rotationAngle != 0f) {
                        matrix.postRotate(state.rotationAngle)
                    }
                    if (state.flipH || state.flipV) {
                        val sx = if (state.flipH) -1f else 1f
                        val sy = if (state.flipV) -1f else 1f
                        matrix.postScale(sx, sy)
                    }
                    adopt(Bitmap.createBitmap(result, 0, 0, result.width, result.height, matrix, true))
                } catch (e: Exception) {
                    if (useFullRes) throw IllegalStateException("Export rotation/flip failed; refusing an unedited image", e)
                    Log.w(TAG, "Rotation preview error: ${e.message}", e)
                }
            }

            // 2b. Photo Studio Blur (Full, Background, Brush Canvas)
            if (state.blurScope != com.veilframe.app.media.ImageBlurScope.NONE) {
                try {
                    adopt(when (state.blurScope) {
                        com.veilframe.app.media.ImageBlurScope.FULL -> {
                            com.veilframe.app.media.blur.ImageBlurEngine.applyBlur(result, state.blurType, state.blurRadius)
                        }
                        com.veilframe.app.media.ImageBlurScope.BACKGROUND -> {
                            com.veilframe.app.media.blur.ImageBlurEngine.applyBgBlur(result, state.blurType, state.blurRadius, state.blurBgSubjectCutout)
                        }
                        com.veilframe.app.media.ImageBlurScope.BRUSH -> {
                            val mask = state.blurBrushMask
                            if (mask != null) {
                                com.veilframe.app.media.blur.ImageBlurEngine.applyBrushMaskBlur(result, state.blurType, state.blurRadius, mask)
                            } else result
                        }
                        else -> result
                    })
                    // If brush strokes were painted on top of Background or Full blur, composite them on top
                    if (state.blurScope != com.veilframe.app.media.ImageBlurScope.BRUSH && state.blurBrushMask != null) {
                        adopt(com.veilframe.app.media.blur.ImageBlurEngine.applyBrushMaskBlur(
                            result,
                            state.blurType,
                            state.blurRadius,
                            state.blurBrushMask!!
                        ))
                    }
                } catch (e: Exception) {
                    if (useFullRes) throw IllegalStateException("Export blur failed; refusing an unblurred image", e)
                    Log.w(TAG, "Blur preview error: ${e.message}", e)
                }
            }

            // 3. Resize
            val targetWidth: Int
            val targetHeight: Int
            if (state.cropAspect.contains("Passport", ignoreCase = true) && state.resizeWidth <= 0 && state.resizeScale == 100) {
                targetWidth = if (useFullRes) 600 else (600f * (result.width.toFloat() / displayFullW.toFloat().coerceAtLeast(1f))).toInt().coerceIn(16, 600)
                targetHeight = targetWidth
            } else if (state.resizeWidth > 0 && state.resizeHeight > 0) {
                if (useFullRes) {
                    targetWidth = state.resizeWidth.coerceIn(16, 16384)
                    targetHeight = state.resizeHeight.coerceIn(16, 16384)
                } else {
                    val ratioW = result.width.toFloat() / displayFullW.toFloat().coerceAtLeast(1f)
                    val ratioH = result.height.toFloat() / displayFullH.toFloat().coerceAtLeast(1f)
                    targetWidth = (state.resizeWidth * ratioW).toInt().coerceIn(16, 16384)
                    targetHeight = (state.resizeHeight * ratioH).toInt().coerceIn(16, 16384)
                }
            } else if (state.resizeScale != 100) {
                targetWidth = ((result.width * state.resizeScale) / 100).coerceIn(16, 16384)
                targetHeight = ((result.height * state.resizeScale) / 100).coerceIn(16, 16384)
            } else {
                targetWidth = result.width.coerceAtLeast(16)
                targetHeight = result.height.coerceAtLeast(16)
            }
            if (targetWidth != result.width || targetHeight != result.height) {
                try {
                    adopt(result.scale(targetWidth, targetHeight))
                } catch (t: Throwable) {
                    if (useFullRes) throw IllegalStateException("Export resizing failed; refusing wrong dimensions", t)
                    Log.w(TAG, "Preview resizing failed: ${t.message}", t)
                }
            }

            // 4. Background Fill (for alpha transparency)
            if (state.bgType != "Transparent") {
                try {
                    val bgBmp = createBitmap(result.width, result.height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bgBmp)
                    val bgPaint = Paint().apply {
                        color = if (state.bgType.contains("White", ignoreCase = true)) Color.WHITE else Color.BLACK
                        style = Paint.Style.FILL
                    }
                    canvas.drawRect(0f, 0f, result.width.toFloat(), result.height.toFloat(), bgPaint)
                    canvas.drawBitmap(result, 0f, 0f, null)
                    adopt(bgBmp)
                } catch (e: Exception) {
                    if (useFullRes) throw IllegalStateException("Export background fill failed; refusing wrong background", e)
                    Log.w(TAG, "Background preview error: ${e.message}", e)
                }
            }

            // 5. Color filter
            if (state.filter != "Default" && state.filter != "None") {
                try {
                    val colorMatrix = resolveColorMatrix(state.filter)

                    if (colorMatrix == null && useFullRes) {
                        throw IllegalArgumentException("Unsupported export color filter: ${state.filter}")
                    }
                    if (colorMatrix != null) {
                        val filteredBmp = createBitmap(result.width, result.height, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(filteredBmp)
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            colorFilter = ColorMatrixColorFilter(colorMatrix)
                        }
                        canvas.drawBitmap(result, 0f, 0f, paint)
                        adopt(filteredBmp)
                    }
                } catch (e: Exception) {
                    if (useFullRes) throw IllegalStateException("Export color filter failed; refusing unfiltered image", e)
                    Log.w(TAG, "Color preview error: ${e.message}", e)
                }
            }

            // 6. Text Watermark Overlay via WatermarkEngine
            if (state.watermarkText.isNotBlank()) {
                adopt(WatermarkEngine.applyWatermark(result, state))
            }

            complete=true
            return result
        } finally {
            if(!complete && result!==src && !result.isRecycled) result.recycle()
        }
    }

    internal fun resolveColorMatrix(filter: String): ColorMatrix? {
        if (filter == "Default" || filter == "None") return null
        return com.veilframe.app.media.preview.VideoColorFilterHelper.getColorMatrix(filter)
            ?: when (filter) {
                "Grayscale" -> ColorMatrix().apply { setSaturation(0f) }
                "Sepia" -> ColorMatrix(floatArrayOf(
                    0.393f, 0.769f, 0.189f, 0f, 0f,
                    0.349f, 0.686f, 0.168f, 0f, 0f,
                    0.272f, 0.534f, 0.131f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                ))
                "Cool" -> ColorMatrix(floatArrayOf(
                    0.8f, 0f, 0f, 0f, 0f,
                    0f, 0.9f, 0f, 0f, 0f,
                    0f, 0f, 1.2f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                ))
                "Warm" -> ColorMatrix(floatArrayOf(
                    1.2f, 0f, 0f, 0f, 0f,
                    0f, 1.0f, 0f, 0f, 0f,
                    0f, 0f, 0.8f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                ))
                "Vintage" -> ColorMatrix(floatArrayOf(
                    0.9f, 0f, 0f, 0f, 10f,
                    0f, 0.8f, 0f, 0f, 10f,
                    0f, 0.6f, 0f, 0f, 20f,
                    0f, 0f, 0f, 1f, 0f
                ))
                else -> null
            }
    }
}
