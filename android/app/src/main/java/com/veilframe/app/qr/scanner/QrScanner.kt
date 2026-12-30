package com.veilframe.app.qr.scanner

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.veilframe.app.cv.qr.QrCvDetection
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.TimeUnit
import androidx.core.graphics.scale

/**
 * High-performance CameraX [ImageAnalysis.Analyzer] combining:
 * 1. OpenCV WeChatQRCode (detector + super-resolution) as PRIMARY decoder on
 *    camera luma plane.
 * 2. Bundled offline ML Kit Barcode Scanning with [enableAllPotentialBarcodes]
 *    as SECONDARY detector/localizer/decoder.
 * 3. Automatic zoom suggestion calculation when potential barcodes are distant/small.
 * 4. Localized Candidate ROI coordinate mapping from upright space to camera buffer space.
 * 5. Resilient ZXing fallback with 3-pass binarization (Hybrid, GlobalHistogram, Invert).
 * 6. Throttled frame gating to ~8–10 processed FPS via [ScannerController].
 */
class QrScanner(
    private val controller: ScannerController = ScannerController(
        frameThrottleMs = 80L,
        requiredStableFrames = 2,
        missGraceFrames = 4,
        candidateExpiryMs = 1500L,
    ),
    var onZoomSuggestion: ((zoomMultiplier: Float) -> Unit)? = null,
    var onLowLightDetected: ((isLowLight: Boolean) -> Unit)? = null,
    private val onResult: (String) -> Unit
) : ImageAnalysis.Analyzer, java.io.Closeable {

    // Bundled offline ML Kit barcode client with potential barcode localization enabled
    private val mlKitScanner by lazy {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAllPotentialBarcodes()
            .build()
        BarcodeScanning.getClient(options)
    }

    override fun close() {
        try {
            mlKitScanner.close()
        } catch (_: Exception) {}
    }

    // Secondary fallback ZXing reader
    private val zxingReader by lazy {
        MultiFormatReader().apply {
            setHints(mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            ))
        }
    }

    @Volatile
    private var cachedYBuffer: ByteArray? = null

    @Volatile
    private var lastZoomSuggestionTimeMs = 0L

    private fun getOrCreateYBuffer(size: Int): ByteArray {
        val current = cachedYBuffer
        return if (current != null && current.size >= size) {
            current
        } else {
            val newBuf = ByteArray(size)
            cachedYBuffer = newBuf
            newBuf
        }
    }

    @Volatile
    var isAnalysisPaused: Boolean = false

    fun pauseAnalysis() = synchronized(controller) {
        isAnalysisPaused = true
        controller.discardPendingFrames()
    }

    fun resumeAnalysis() {
        isAnalysisPaused = false
    }

    @ExperimentalGetImage
    override fun analyze(imageProxy: ImageProxy) {
        // A pause cannot fall between checking the flag and acquiring a frame.
        val token = synchronized(controller) {
            if (isAnalysisPaused) {
                imageProxy.close()
                return
            }
            controller.acquireFrameToken(imageProxy) ?: return
        }

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            controller.finishFrameProcessing(token)
            return
        }

        val rotationDegrees = imageProxy.imageInfo.rotationDegrees

        // Low-light ambient luminance check (Y-plane subsampling)
        if (onLowLightDetected != null && mediaImage.planes.isNotEmpty()) {
            try {
                val yPlane = mediaImage.planes[0]
                val yBuf = yPlane.buffer
                val rowStride = yPlane.rowStride
                val pixelStride = yPlane.pixelStride
                val w = mediaImage.width
                val h = mediaImage.height
                var sumLum = 0L
                var samples = 0
                val stepX = (w / 8).coerceAtLeast(1)
                val stepY = (h / 8).coerceAtLeast(1)
                for (y in 0 until h step stepY) {
                    for (x in 0 until w step stepX) {
                        val pos = y * rowStride + x * pixelStride
                        if (pos < yBuf.limit()) {
                            sumLum += (yBuf.get(pos).toInt() and 0xFF)
                            samples++
                        }
                    }
                }
                if (samples > 0) {
                    val avgLum = sumLum / samples
                    onLowLightDetected?.invoke(avgLum < 40)
                }
            } catch (_: Throwable) {}
        }

        // 2. PRIMARY engine: cv::wechat_qrcode::WeChatQRCode (detector + super
        //    resolution) on the camera luma plane. ML Kit below is the secondary
        //    fallback; ZXing stays as the last resort.
        if (tryWeChatDecode(mediaImage, rotationDegrees, token)) {
            return
        }

        if (!controller.isTokenActive(token)) {
            token.close()
            return
        }

        // 3. Secondary Path: Bundled ML Kit processing mediaImage directly
        try {
            val inputImage = InputImage.fromMediaImage(mediaImage, rotationDegrees)
            // Keep pixel packing and ZXing on the completing worker. Cancellation
            // also completes a Task, but never invokes success/failure listeners.
            mlKitScanner.process(inputImage)
                .addOnCompleteListener(java.util.concurrent.Executor { it.run() }) { task ->
                    if (!controller.isTokenActive(token) || task.isCanceled) {
                        controller.finishFrameProcessing(token)
                        return@addOnCompleteListener
                    }
                    if (!task.isSuccessful) {
                        fallbackToZxing(token, mediaImage, null, rotationDegrees)
                        return@addOnCompleteListener
                    }
                    val barcodes = task.result
                    // ML Kit boxes are upright, but InputImage dimensions describe the sensor buffer.
                    val rotated = rotationDegrees == 90 || rotationDegrees == 270
                    val frameW = if (rotated) inputImage.height else inputImage.width
                    val frameH = if (rotated) inputImage.width else inputImage.height
                    val payload = nearestBarcode(barcodes, frameW, frameH, decoded = true)?.rawValue
                    if (payload != null) {
                        try {
                            if (controller.onPayloadDecoded(payload, token)) onResult(payload)
                        } finally {
                            controller.finishFrameProcessing(token)
                        }
                        return@addOnCompleteListener
                    }

                    val candidateBox = nearestBarcode(barcodes, frameW, frameH, decoded = false)?.boundingBox
                    if (candidateBox != null) considerZoomSuggestion(candidateBox, frameW, frameH)
                    fallbackToZxing(token, mediaImage, candidateBox, rotationDegrees)
                }
        } catch (_: Exception) {
            fallbackToZxing(token, mediaImage, null, rotationDegrees)
        }
    }

    /**
     * PRIMARY decode stage — WeChatQRCode over the camera Y (luma) plane.
     *
     * @return true when the frame was fully handled (payload delivered and the
     *         frame token finished), false to let the secondary chain run.
     */
    private fun tryWeChatDecode(mediaImage: android.media.Image, rotationDegrees: Int, token: FrameToken): Boolean {
        val engine = com.veilframe.app.cv.qr.WeChatQrEngine.get()
        if (!engine.isAvailable) return false
        return try {
            val mat = yPlaneToMat(mediaImage, rotationDegrees) ?: return false
            var detection: QrCvDetection?
            try {
                detection = nearestDetection(engine.decode(mat), mat.cols(), mat.rows())
                // Single fast unsharp-mask retry rescues slight motion blur from shaky hands.
                if (detection == null && controller.isTokenActive(token)) {
                    val blurred = org.opencv.core.Mat()
                    val sharpened = org.opencv.core.Mat()
                    try {
                        org.opencv.imgproc.Imgproc.GaussianBlur(
                            mat, blurred, org.opencv.core.Size(0.0, 0.0), 1.6
                        )
                        org.opencv.core.Core.addWeighted(mat, 1.7, blurred, -0.7, 0.0, sharpened)
                        detection = nearestDetection(engine.decode(sharpened), mat.cols(), mat.rows())
                    } finally {
                        blurred.release()
                        sharpened.release()
                    }
                }
            } finally {
                mat.release()
            }
            if (detection != null && detection.rawValue.isNotBlank()) {
                if (controller.isTokenActive(token)) {
                    if (controller.onPayloadDecoded(detection.rawValue, token)) {
                        onResult(detection.rawValue)
                    }
                    controller.finishFrameProcessing(token)
                } else {
                    token.close()
                }
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** Camera Y plane -> upright CV_8UC1 Mat (pooled buffer, pixelStride-safe, <=1024px long edge). */
    private fun yPlaneToMat(mediaImage: android.media.Image, rotationDegrees: Int): org.opencv.core.Mat? {
        val plane = mediaImage.planes.firstOrNull() ?: return null
        val width = mediaImage.width
        val height = mediaImage.height
        if (width <= 0 || height <= 0) return null
        val buffer = plane.buffer.duplicate()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val data = getOrCreateYBuffer(width * height)
        try {
            if (rowStride == width && pixelStride == 1) {
                buffer.position(0)
                buffer.get(data, 0, width * height)
            } else if (pixelStride == 1) {
                var offset = 0
                for (row in 0 until height) {
                    buffer.position(row * rowStride)
                    buffer.get(data, offset, width)
                    offset += width
                }
            } else {
                for (row in 0 until height) {
                    val rowStart = row * rowStride
                    val rowDest = row * width
                    for (col in 0 until width) {
                        data[rowDest + col] = buffer.get(rowStart + col * pixelStride)
                    }
                }
            }
        } catch (_: Throwable) {
            return null
        }
        val full = org.opencv.core.Mat(height, width, org.opencv.core.CvType.CV_8UC1)
        full.put(0, 0, data, 0, width * height)
        val rotated = when (rotationDegrees) {
            90 -> org.opencv.core.Mat().also {
                org.opencv.core.Core.rotate(full, it, org.opencv.core.Core.ROTATE_90_CLOCKWISE)
                full.release()
            }
            180 -> org.opencv.core.Mat().also {
                org.opencv.core.Core.rotate(full, it, org.opencv.core.Core.ROTATE_180)
                full.release()
            }
            270 -> org.opencv.core.Mat().also {
                org.opencv.core.Core.rotate(full, it, org.opencv.core.Core.ROTATE_90_COUNTERCLOCKWISE)
                full.release()
            }
            else -> full
        }
        val rw = rotated.cols()
        val rh = rotated.rows()
        val maxEdge = maxOf(rw, rh)
        if (maxEdge <= 1024) {
            return rotated
        }
        val scaled = org.opencv.core.Mat()
        return try {
            val scale = 1024.0 / maxEdge
            org.opencv.imgproc.Imgproc.resize(
                rotated,
                scaled,
                org.opencv.core.Size(
                    maxOf(1, Math.round(rw * scale).toInt()).toDouble(),
                    maxOf(1, Math.round(rh * scale).toInt()).toDouble(),
                ),
                0.0, 0.0, org.opencv.imgproc.Imgproc.INTER_AREA,
            )
            scaled
        } catch (t: Throwable) {
            scaled.release()
            throw t
        } finally {
            rotated.release()
        }
    }

    private fun nearestBarcode(barcodes: List<Barcode>, frameW: Int, frameH: Int, decoded: Boolean): Barcode? =
        barcodes.asSequence()
            .filter { if (decoded) !it.rawValue.isNullOrBlank() else it.boundingBox != null }
            .minByOrNull { barcode ->
                val box = barcode.boundingBox ?: return@minByOrNull Double.POSITIVE_INFINITY
                distanceSquared(box.exactCenterX().toDouble(), box.exactCenterY().toDouble(), frameW, frameH)
            }

    private fun considerZoomSuggestion(box: Rect, frameWidth: Int, frameHeight: Int) {
        val now = System.currentTimeMillis()
        if (now - lastZoomSuggestionTimeMs < 1200L) return

        val boxW = box.right - box.left
        val boxH = box.bottom - box.top
        val boxSpan = maxOf(boxW, boxH)
        val frameSpan = minOf(frameWidth, frameHeight)
        if (frameSpan <= 0) return

        val coverage = boxSpan.toFloat() / frameSpan.toFloat()
        // If potential barcode occupies less than 28% of the viewfinder min-dimension, suggest zoom
        if (coverage in 0.03f..0.28f) {
            val targetCoverage = 0.50f
            val multiplier = (targetCoverage / coverage).coerceIn(1.2f, 3.0f)
            lastZoomSuggestionTimeMs = now
            onZoomSuggestion?.invoke(multiplier)
        }
    }

    private data class CropBounds(val left: Int, val top: Int, val width: Int, val height: Int)

    private fun fallbackToZxing(
        token: FrameToken,
        mediaImage: android.media.Image,
        candidateBox: Rect?,
        rotationDegrees: Int
    ) {
        if (!controller.isTokenActive(token)) {
            token.close()
            return
        }

        try {
            val width = mediaImage.width
            val height = mediaImage.height
            val yPlane = mediaImage.planes[0]
            val yBuffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val pixelStride = yPlane.pixelStride

            // Stride-aware Y-plane packing into pooled contiguous byte array (avoids ~2MB GC allocation/frame)
            val packedY = getOrCreateYBuffer(width * height)
            yBuffer.rewind()

            if (rowStride == width && pixelStride == 1) {
                yBuffer.get(packedY, 0, width * height)
            } else {
                for (row in 0 until height) {
                    val rowStart = row * rowStride
                    val rowDest = row * width
                    for (col in 0 until width) {
                        packedY[rowDest + col] = yBuffer.get(rowStart + (col * pixelStride))
                    }
                }
            }

            // Determine crop rectangle:
            // If candidateBox is present: crop localized ROI + 20% quiet-zone padding.
            // If candidateBox is null: process full frame (never discarding off-center QRs).
            val crop = if (candidateBox != null) {
                val uprightW = if (rotationDegrees == 90 || rotationDegrees == 270) height else width
                val uprightH = if (rotationDegrees == 90 || rotationDegrees == 270) width else height
                val candW = candidateBox.right - candidateBox.left
                val candH = candidateBox.bottom - candidateBox.top
                val padX = (candW * 0.20f).toInt().coerceAtLeast(8)
                val padY = (candH * 0.20f).toInt().coerceAtLeast(8)
                val expandedUpright = Rect(
                    (candidateBox.left - padX).coerceIn(0, uprightW),
                    (candidateBox.top - padY).coerceIn(0, uprightH),
                    (candidateBox.right + padX).coerceIn(0, uprightW),
                    (candidateBox.bottom + padY).coerceIn(0, uprightH)
                )
                val bufferRect = mapUprightRectToBuffer(expandedUpright, rotationDegrees, width, height)
                val cL = bufferRect.left.coerceIn(0, width - 1)
                val cT = bufferRect.top.coerceIn(0, height - 1)
                val cW = (bufferRect.right - bufferRect.left).coerceIn(1, width - cL)
                val cH = (bufferRect.bottom - bufferRect.top).coerceIn(1, height - cT)
                CropBounds(cL, cT, cW, cH)
            } else {
                CropBounds(0, 0, width, height)
            }

            val source = PlanarYUVLuminanceSource(
                packedY,
                width, height,
                crop.left, crop.top,
                crop.width, crop.height,
                false
            )

            var decodedText: String? = null

            // Pass 1: HybridBinarizer (adaptive thresholding)
            try {
                val binary = BinaryBitmap(HybridBinarizer(source))
                val result = zxingReader.decodeWithState(binary)
                decodedText = result.text
            } catch (_: Exception) {} finally {
                zxingReader.reset()
            }

            // Pass 2: GlobalHistogramBinarizer (resilient against soft gradients & complex background patterns)
            if (decodedText == null) {
                try {
                    val binary = BinaryBitmap(GlobalHistogramBinarizer(source))
                    val result = zxingReader.decodeWithState(binary)
                    decodedText = result.text
                } catch (_: Exception) {} finally {
                    zxingReader.reset()
                }
            }

            // Pass 3: Inverted luminance (for light-on-dark / inverted artistic QR codes)
            if (decodedText == null) {
                try {
                    val binary = BinaryBitmap(HybridBinarizer(source.invert()))
                    val result = zxingReader.decodeWithState(binary)
                    decodedText = result.text
                } catch (_: Exception) {} finally {
                    zxingReader.reset()
                }
            }

            if (!decodedText.isNullOrBlank()) {
                if (controller.onPayloadDecoded(decodedText, token)) {
                    onResult(decodedText)
                }
            } else {
                controller.onFrameMiss(token)
            }
        } catch (_: Exception) {
            controller.onFrameMiss(token)
        } finally {
            zxingReader.reset()
            controller.finishFrameProcessing(token)
        }
    }

    data class ScannerRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        fun toAndroidRect(): Rect = Rect(left, top, right, bottom)
    }

    companion object {
        private fun distanceSquared(x: Double, y: Double, width: Int, height: Int): Double {
            val dx = x - width / 2.0
            val dy = y - height / 2.0
            return dx * dx + dy * dy
        }

        // Rank in the same upright, resized space as the detector. Keep a lone
        // off-centre code and preserve decoder order when no locations are known.
        internal fun nearestDetection(hits: List<QrCvDetection>, width: Int, height: Int): QrCvDetection? =
            hits.asSequence().filter { it.rawValue.isNotBlank() }.minByOrNull { hit ->
                val points = hit.corners
                if (points.isNullOrEmpty()) return@minByOrNull Double.POSITIVE_INFINITY
                distanceSquared(
                    points.sumOf { it.x } / points.size,
                    points.sumOf { it.y } / points.size,
                    width, height,
                )
            }

        // A timed-out Tasks.await does not stop native ML Kit reading the input.
        // Allow only one outstanding gallery client, even across picker replacements.
        private val galleryMlKitBusy = java.util.concurrent.atomic.AtomicBoolean(false)
        /**
         * Transforms upright rectangle coordinates (from [InputImage] coordinate space)
         * back into the raw camera buffer coordinate space.
         */
        fun mapUprightCoordsToBuffer(
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            rotationDegrees: Int,
            bufferWidth: Int,
            bufferHeight: Int
        ): ScannerRect {
            val l = left
            val t = top
            val r = right
            val b = bottom
            val w = (r - l).coerceAtLeast(1)
            val h = (b - t).coerceAtLeast(1)

            return when (rotationDegrees) {
                90 -> {
                    val bufLeft = t.coerceIn(0, bufferWidth)
                    val bufTop = (bufferHeight - r).coerceIn(0, bufferHeight)
                    val bufRight = (t + h).coerceIn(bufLeft, bufferWidth)
                    val bufBottom = (bufferHeight - l).coerceIn(bufTop, bufferHeight)
                    ScannerRect(bufLeft, bufTop, bufRight, bufBottom)
                }
                180 -> {
                    val bufLeft = (bufferWidth - r).coerceIn(0, bufferWidth)
                    val bufTop = (bufferHeight - b).coerceIn(0, bufferHeight)
                    val bufRight = (bufferWidth - l).coerceIn(bufLeft, bufferWidth)
                    val bufBottom = (bufferHeight - t).coerceIn(bufTop, bufferHeight)
                    ScannerRect(bufLeft, bufTop, bufRight, bufBottom)
                }
                270 -> {
                    val bufLeft = (bufferWidth - b).coerceIn(0, bufferWidth)
                    val bufTop = l.coerceIn(0, bufferHeight)
                    val bufRight = (bufferWidth - t).coerceIn(bufLeft, bufferWidth)
                    val bufBottom = (l + w).coerceIn(bufTop, bufferHeight)
                    ScannerRect(bufLeft, bufTop, bufRight, bufBottom)
                }
                else -> {
                    ScannerRect(
                        l.coerceIn(0, bufferWidth),
                        t.coerceIn(0, bufferHeight),
                        r.coerceIn(0, bufferWidth),
                        b.coerceIn(0, bufferHeight)
                    )
                }
            }
        }

        /**
         * Transforms an upright rectangle (from [InputImage] coordinate space)
         * back into the raw camera buffer coordinate space.
         */
        fun mapUprightRectToBuffer(
            uprightRect: Rect,
            rotationDegrees: Int,
            bufferWidth: Int,
            bufferHeight: Int
        ): Rect {
            return mapUprightCoordsToBuffer(
                uprightRect.left,
                uprightRect.top,
                uprightRect.right,
                uprightRect.bottom,
                rotationDegrees,
                bufferWidth,
                bufferHeight
            ).toAndroidRect()
        }

        /**
         * Synchronously decodes a QR code from a [Bitmap] (e.g. gallery pick).
         * Multi-stage pipeline matching Scanner + Validator architecture:
         * 1. WeChatQRCode PRIMARY with QrRecoveryEngine retries (original, smooth 512px, padded upscale, CLAHE+adaptive, gaussian bridge, perspective, invert).
         * 2. ML Kit Barcode Scanning FALLBACK with [enableAllPotentialBarcodes] + ROI crops + contrast/invert retries.
         * 3. Multi-resolution ZXing emergency fallback for gallery photos if both native engines miss.
         */
        fun decode(bitmap: Bitmap): String? {
            // Stage 0: WeChatQRCode primary with staged preprocessing retries
            try {
                val wechatHit = com.veilframe.app.cv.qr.QrRecoveryEngine
                    .recoverWithWeChat(bitmap)
                    .detection
                    ?.rawValue
                if (!wechatHit.isNullOrBlank()) return wechatHit
            } catch (_: Throwable) {}

            // Stage 1: ML Kit gets its own leased bitmap; the caller may
            // recycle the original immediately after this function returns.
            if (galleryMlKitBusy.compareAndSet(false, true)) {
                var copy: Bitmap? = null
                var client: com.google.mlkit.vision.barcode.BarcodeScanner? = null
                var taskOwnsInput = false
                try {
                    val owned = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        ?: throw IllegalStateException("QR input copy unavailable")
                    copy = owned
                    val options = BarcodeScannerOptions.Builder()
                        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                        .enableAllPotentialBarcodes()
                        .build()
                    val scanner = BarcodeScanning.getClient(options)
                    client = scanner
                    val task = scanner.process(InputImage.fromBitmap(owned, 0))
                    task.addOnCompleteListener(java.util.concurrent.Executor { it.run() }) {
                        try { scanner.close() }
                        finally {
                            owned.recycle()
                            galleryMlKitBusy.set(false)
                        }
                    }
                    taskOwnsInput = true
                    val barcodes = Tasks.await(task, 2500, TimeUnit.MILLISECONDS)
                    val direct = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                    if (direct != null) return direct

                    val candidateBox = barcodes.firstOrNull { it.boundingBox != null }?.boundingBox
                    if (candidateBox != null) {
                        val candW = candidateBox.right - candidateBox.left
                        val candH = candidateBox.bottom - candidateBox.top
                        val padX = (candW * 0.20f).toInt().coerceAtLeast(8)
                        val padY = (candH * 0.20f).toInt().coerceAtLeast(8)
                        val cropL = (candidateBox.left - padX).coerceIn(0, bitmap.width - 1)
                        val cropT = (candidateBox.top - padY).coerceIn(0, bitmap.height - 1)
                        val cropR = (candidateBox.right + padX).coerceIn(cropL + 1, bitmap.width)
                        val cropB = (candidateBox.bottom + padY).coerceIn(cropT + 1, bitmap.height)
                        val roiBitmap = Bitmap.createBitmap(bitmap, cropL, cropT, cropR - cropL, cropB - cropT)
                        val roiResult = try { decodeInternal(roiBitmap) }
                        finally { if (roiBitmap !== bitmap) roiBitmap.recycle() }
                        if (roiResult != null) return roiResult
                    }
                } catch (_: Exception) {
                    // Timeout/failure falls through to local ZXing; task completion owns cleanup.
                } catch (_: OutOfMemoryError) {
                    // Avoid a second unbounded allocation in this optional fallback.
                } finally {
                    if (!taskOwnsInput) {
                        try { client?.close() }
                        finally {
                            copy?.recycle()
                            galleryMlKitBusy.set(false)
                        }
                    }
                }
            }

            // Stage 1: Try downscaled (<= 1280px)
            val scaledBmp = if (bitmap.width > 1280 || bitmap.height > 1280) {
                val scale = 1280f / maxOf(bitmap.width, bitmap.height)
                val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
                val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
                bitmap.scale(targetW, targetH)
            } else {
                bitmap
            }

            val stage1Result = decodeInternal(scaledBmp)
            if (scaledBmp != bitmap) {
                scaledBmp.recycle()
            }
            if (stage1Result != null) {
                return stage1Result
            }

            // Stage 2: Central 70% crop of full-res image
            if (bitmap.width > 1280 || bitmap.height > 1280) {
                try {
                    val cropW = (bitmap.width * 0.70f).toInt()
                    val cropH = (bitmap.height * 0.70f).toInt()
                    val cropX = (bitmap.width - cropW) / 2
                    val cropY = (bitmap.height - cropH) / 2
                    val centerCrop = Bitmap.createBitmap(bitmap, cropX, cropY, cropW, cropH)
                    val stage2Result = try { decodeInternal(centerCrop) }
                    finally { if (centerCrop !== bitmap) centerCrop.recycle() }
                    if (stage2Result != null) {
                        return stage2Result
                    }
                } catch (_: Exception) {}

                // Stage 3: Full-resolution pass capped to avoid giant IntArray allocations
                if (bitmap.width.toLong() * bitmap.height.toLong() <= 4_194_304L) {
                    try {
                        val stage3Result = decodeInternal(bitmap)
                        if (stage3Result != null) {
                            return stage3Result
                        }
                    } catch (_: Exception) {}
                }
            }

            return null
        }

        internal fun decodeRegionPixels(bmp: Bitmap): String? = decodeInternal(bmp)

        private fun decodeInternal(bmp: Bitmap): String? {
            return try {
                val pixels = IntArray(bmp.width * bmp.height)
                bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                val source = RGBLuminanceSource(bmp.width, bmp.height, pixels)
                val reader = MultiFormatReader().apply {
                    setHints(mapOf(
                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        DecodeHintType.TRY_HARDER to true
                    ))
                }

                // Pass 1: HybridBinarizer
                try {
                    val binary = BinaryBitmap(HybridBinarizer(source))
                    val res = reader.decode(binary)
                    reader.reset()
                    return res.text
                } catch (_: Exception) {
                    reader.reset()
                }

                // Pass 2: GlobalHistogramBinarizer
                try {
                    val binary = BinaryBitmap(GlobalHistogramBinarizer(source))
                    val res = reader.decode(binary)
                    reader.reset()
                    return res.text
                } catch (_: Exception) {
                    reader.reset()
                }

                // Pass 3: Inverted luminance
                try {
                    val binary = BinaryBitmap(HybridBinarizer(source.invert()))
                    val res = reader.decode(binary)
                    reader.reset()
                    return res.text
                } catch (_: Exception) {
                    reader.reset()
                }

                null
            } catch (_: Exception) {
                null
            }
        }
    }
}

