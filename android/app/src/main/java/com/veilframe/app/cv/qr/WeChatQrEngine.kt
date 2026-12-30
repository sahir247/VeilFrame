package com.veilframe.app.cv.qr

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.wechat_qrcode.WeChatQRCode

/**
 * WeChatQrEngine — the PRIMARY QR decoding engine for VeilFrame.
 *
 * Wraps `cv::wechat_qrcode::WeChatQRCode` (WeChat detector + super-resolution
 * models). This is the engine budgeted around the OpenCV dependency, and it is
 * the engine the QR validator/release gate exercises — not a proxy decoder.
 *
 * Deliberately NOT primary:
 *   - `cv::QRCodeDetector` — see [QrCodeDetectorDiagnostic], diagnostic use only.
 * Deliberately secondary:
 *   - Google ML Kit Barcode Scanning — fallback when WeChat fails to decode.
 *
 * Lifecycle: [install] once (VeilFrameApplication.onCreate). Model files are
 * extracted from `assets/cv/wechat_qr` to app storage because the Caffe loader
 * requires real file paths. All decode calls are serialized on [lock] because
 * the native WeChatQRCode instance is not thread-safe.
 */
class WeChatQrEngine private constructor(
    private val detector: WeChatQRCode?,
    val superResolutionEnabled: Boolean,
    val availability: Availability,
    /**
     * Non-null when the explicit [org.opencv.android.OpenCVLoader.initLocal]
     * call failed. Diagnostic only — the engine may still work when the
     * OpenCVInitProvider already loaded the native library.
     */
    val initError: Throwable? = null,
) {
    enum class Availability {
        /** Detector + super-resolution models loaded. */
        FULL,

        /** Detector loaded without super-resolution models. */
        DETECTOR_ONLY,

        /** Engine could not be initialised (native/model failure). */
        UNAVAILABLE,
    }

    val isAvailable: Boolean get() = detector != null

    private val lock = Any()

    /**
     * Decodes all QR codes visible in [image] (8-bit gray/BGR/BGRA).
     * Returns detections with payload and corner points (TL, TR, BR, BL order
     * is NOT guaranteed by WeChat; callers that need ordering should use
     * com.veilframe.app.cv.geometry.Geometry.orderCorners).
     */
    /**
     * Decodes all QR codes visible in [image] (8-bit gray/BGR/BGRA).
     * Convenience wrapper over [decodeReport] that discards diagnostics.
     */
    fun decode(image: Mat): List<QrCvDetection> = decodeReport(image).detections

    /**
     * Decodes and reports WHY nothing was found: a native/engine failure is
     * [QrDecodeReport.engineError], a clean scan with no QR is simply empty.
     * "Engine failed" and "no QR in frame" must never be indistinguishable —
     * release validation of artistic QR depends on that difference.
     */
    fun decodeReport(image: Mat): QrDecodeReport {
        val engine = detector ?: return QrDecodeReport(
            detections = emptyList(),
            engineError = initError ?: IllegalStateException("WeChat QR engine unavailable (availability=$availability)"),
        )
        if (image.empty()) return QrDecodeReport(emptyList(), null)
        return synchronized(lock) {
            val points = ArrayList<Mat>()
            var engineError: Throwable? = null
            val texts: List<String> = try {
                engine.detectAndDecode(image, points)
            } catch (e: org.opencv.core.CvException) {
                engineError = e
                emptyList()
            } catch (e: Exception) {
                engineError = e
                emptyList()
            }
            if (texts.isNullOrEmpty()) {
                points.forEach { runCatching { it.release() } }
                return@synchronized QrDecodeReport(emptyList(), engineError)
            }
            val detections = texts.mapIndexedNotNull { index, text ->
                if (text.isNullOrBlank()) return@mapIndexedNotNull null
                val corners = points.getOrNull(index)?.let { cornersOf(it) }
                QrCvDetection(
                    rawValue = text,
                    corners = corners,
                    source = QrDecodeSource.WECHAT,
                    confidence = null,
                )
            }.also {
                points.forEach { p -> runCatching { p.release() } }
            }
            QrDecodeReport(detections, engineError)
        }
    }

    private fun cornersOf(pointsMat: Mat): List<Point>? {
        return try {
            // WeChat returns four (x, y) pairs, normally a 4x2 CV_32FC1 matrix.
            // Some bindings use four two-channel points. A DoubleArray bulk read
            // only works for CV_64F and silently lost all float corners here.
            if (pointsMat.total() * pointsMat.channels() != 8L) return null
            val coords = when (pointsMat.depth()) {
                org.opencv.core.CvType.CV_32F -> {
                    val floats = FloatArray(8)
                    if (pointsMat.get(0, 0, floats) <= 0) return null
                    DoubleArray(8) { floats[it].toDouble() }
                }
                org.opencv.core.CvType.CV_64F -> DoubleArray(8).also {
                    if (pointsMat.get(0, 0, it) <= 0) return null
                }
                else -> return null
            }
            if (coords.any { !it.isFinite() }) return null
            List(4) { i -> Point(coords[2 * i], coords[2 * i + 1]) }
        } catch (e: org.opencv.core.CvException) {
            null
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val ASSET_DIR = "cv/wechat_qr"
        private const val DETECTOR_ONNX = "detect_2026april.onnx"
        private const val SR_ONNX = "sr_2026april_dynamic.onnx"

        /**
         * Expected cryptographic SHA-256 hashes for bundled WeChat QR ONNX models
         * (Apache-2.0, Copyright 2021 THL A29 Limited, a Tencent company).
         * `sr_2026april_dynamic.onnx` fixes upstream static Crop1 ends=[447,447] via
         * `tools/ocria_pipeline/fix_wechat_sr_dynamic.py` (weights unchanged).
         */
        val EXPECTED_MODEL_HASHES = mapOf(
            DETECTOR_ONNX to "a533c75ec6866759eb28ff8cfb11d30b4887f838124a9ff4ac477e25ad6c7f9f",
            SR_ONNX to "9044536ef276e9a453586eb3033124b99f88ffcedcfd7a02f6db943b4b08a989",
        )

        internal fun sha256Of(file: File): String? = try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    digest.update(buf, 0, r)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }

        @Volatile
        private var instance: WeChatQrEngine? = null

        /** Extracts models and initialises the engine. Idempotent and cheap after the first call. */
        @JvmStatic
        @Synchronized
        fun install(context: Context): WeChatQrEngine {
            instance?.let { return it }
            val appContext = context.applicationContext
            // Belt & braces: the OpenCVInitProvider loads the native library at
            // app start, but explicit init keeps engine setup self-contained.
            // The outcome is RECORDED, not swallowed: a failed initLocal() is a
            // diagnosis fact even when the provider already loaded the lib.
            com.veilframe.app.cv.core.CvRuntime.initialize()
            val initError: Throwable? = com.veilframe.app.cv.core.CvRuntime.initError
            val engine = try {
                val detectorModel = extractModel(appContext, DETECTOR_ONNX)
                val srModel = extractModel(appContext, SR_ONNX)

                if (detectorModel == null) {
                    WeChatQrEngine(null, false, Availability.UNAVAILABLE, initError)
                } else {
                    val srAvailable = srModel != null
                    // OpenCV 5.1 WeChatQRCode accepts ONNX model paths (2-arg constructor).
                    val detector = WeChatQRCode(
                        detectorModel.absolutePath,
                        srModel?.absolutePath ?: "",
                    )
                    WeChatQrEngine(
                        detector = detector,
                        superResolutionEnabled = srAvailable,
                        availability = if (srAvailable) Availability.FULL else Availability.DETECTOR_ONLY,
                        initError = initError,
                    )
                }
            } catch (e: LinkageError) {
                // Native OpenCV missing, JNI symbols absent, or ABI mismatch.
                WeChatQrEngine(null, false, Availability.UNAVAILABLE, initError ?: e)
            } catch (e: org.opencv.core.CvException) {
                WeChatQrEngine(null, false, Availability.UNAVAILABLE, initError ?: e)
            } catch (e: Exception) {
                // Corrupt models, IO errors, or initialization failure.
                WeChatQrEngine(null, false, Availability.UNAVAILABLE, initError ?: e)
            }
            instance = engine
            return engine
        }

        /** The installed engine, or an UNAVAILABLE placeholder when [install] never ran. */
        @JvmStatic
        fun get(): WeChatQrEngine = instance ?: WeChatQrEngine(null, false, Availability.UNAVAILABLE)

        fun isAvailable(): Boolean = get().isAvailable

        @JvmStatic
        internal fun resetForTests() {
            instance = null
        }

        /**
         * Copies one model asset to app storage. Returns null when the asset is
         * absent (e.g. stripped build) — callers degrade gracefully.
         *
         * Atomic: the copy lands on a .tmp file and is renamed into place only
         * after the size check passes, so a process death mid-copy can never
         * leave a corrupt model at the final path.
         */
        private fun extractModel(context: Context, name: String): File? {
            val dir = File(context.filesDir, "cv_models/wechat_qr")
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, name)
            val expectedHash = EXPECTED_MODEL_HASHES[name]

            // If target already exists and passes exact SHA-256 integrity, reuse immediately
            if (target.exists() && target.length() > 0L && expectedHash != null) {
                if (sha256Of(target).equals(expectedHash, ignoreCase = true)) {
                    return target
                }
            }

            val tmp = File(dir, "$name.tmp")
            return try {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                val expectedLen = context.assets.open("$ASSET_DIR/$name").use { input ->
                    FileOutputStream(tmp).use { out ->
                        val fd = out.fd
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            written += read
                        }
                        out.flush()
                        try { fd.sync() } catch (_: Exception) {}
                        written
                    }
                }
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                val hashValid = expectedHash == null || actualHash.equals(expectedHash, ignoreCase = true)

                if (expectedLen > 0 && tmp.length() == expectedLen && hashValid) {
                    try {
                        java.nio.file.Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        )
                    } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                        java.nio.file.Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                    target
                } else {
                    if (tmp.exists()) tmp.delete()
                    null
                }
            } catch (e: java.io.IOException) {
                if (tmp.exists()) tmp.delete()
                null
            } catch (e: Exception) {
                if (tmp.exists()) tmp.delete()
                null
            }
        }
    }
}

/** Where a QR payload was decoded. */
enum class QrDecodeSource {
    /** cv::wechat_qrcode::WeChatQRCode — primary engine. */
    WECHAT,

    /** Google ML Kit Barcode Scanning — secondary fallback. */
    ML_KIT,

    /** ZXing Java — generator-side/legacy coverage only. */
    ZXING,

    /** cv::QRCodeDetector — bounded recovery fallback when WeChatQRCode misses small/tight codes. */
    OPENCV_QR_DETECTOR,

    /** cv::QRCodeDetector — diagnostic use only, never authoritative. */
    OPENCV_DIAGNOSTIC,
}

/**
 * Unified QR detection result across engines.
 *
 * The rest of VeilFrame must never see three different decoder APIs — every
 * decoder (WeChat, ML Kit, ZXing, diagnostic) is normalised into this shape.
 */
data class QrCvDetection(
    val rawValue: String,
    val corners: List<Point>?,
    val source: QrDecodeSource,
    val confidence: Double? = null,
)

/**
 * Outcome of one WeChat decode attempt.
 *
 * [engineError] non-null means the native engine failed (missing symbols,
 * corrupt model, JNI fault) — NOT that the frame lacked a QR code. Diagnostic
 * callers should surface this instead of reporting a bare "no QR found".
 */
data class QrDecodeReport(
    val detections: List<QrCvDetection>,
    val engineError: Throwable?,
) {
    val engineHealthy: Boolean get() = engineError == null
}
