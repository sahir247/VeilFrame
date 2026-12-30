package com.veilframe.app.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.os.Build
import android.util.Size
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

internal object ScannerStillCapture {
    // Serialize full-size decodes across rebinds without occupying the preview analyzer
    // or creating an executor thread for every Activity.
    val executor = Dispatchers.Default.limitedParallelism(1).asExecutor()

    fun builder(): ImageCapture.Builder = ImageCapture.Builder()
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(4400, 3300),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
        )
        // Use ongoing preview metering instead of forcing a new 3A lock on each tap.
        // Keep the previous JPEG encoding quality and full document resolution.
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .setJpegQuality(100)

    fun decodeAndClose(image: ImageProxy, onReleased: () -> Unit): Bitmap? {
        val rotation: Int
        val jpeg: ByteArray?
        val fallback: Bitmap?
        try {
            rotation = image.imageInfo.rotationDegrees
            if (image.format == ImageFormat.JPEG ||
                (Build.VERSION.SDK_INT >= 34 && image.format == ImageFormat.JPEG_R)
            ) {
                val buffer = image.planes.singleOrNull()?.buffer?.duplicate() ?: return null
                jpeg = ByteArray(buffer.remaining()).also { buffer.get(it) }
                fallback = null
            } else {
                // CameraX handles row/pixel strides for non-JPEG buffers.
                jpeg = null
                fallback = image.toBitmap()
            }
        } finally {
            // Release the camera buffer before full-resolution JPEG decode and rotation.
            image.close()
        }
        onReleased()
        val decoded = if (jpeg != null) BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) else fallback
        if (decoded == null || rotation == 0) return decoded

        // CameraX supplies the remaining clockwise rotation after any in-camera rotation.
        var result: Bitmap? = null
        try {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            result = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, false)
            return result
        } finally {
            if (decoded !== result) decoded.recycle()
        }
    }
}
