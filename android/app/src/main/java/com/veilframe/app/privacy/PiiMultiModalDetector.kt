package com.veilframe.app.privacy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.qr.WeChatQrEngine
import com.veilframe.app.ocr.OcrBackendCoordinator
import com.veilframe.app.ocr.OcrBackendKind
import org.opencv.android.Utils
import org.opencv.core.Mat

/**
 * Unified offline PII detector leveraging all bundled Vision & Neural subsystems:
 * 1. NCNN UltraFace RFB-320 (faces) & YOLOv8n (people, vehicles/plates, screens/laptops, phones/documents)
 * 2. WeChatQRCode + ML Kit Barcode Scanning (QR codes, 1D/2D barcodes)
 * 3. ML Kit Text Recognition + [PiiTextClassifier] (emails, phones, card numbers, SSN/PAN/National IDs, API keys/tokens)
 */
data class PiiScanSummary(
    val detections: List<PiiDetection>,
    val successfulEngines: Set<String>,
    val failedEngines: Map<String, String>,
    val isFullySuccessful: Boolean = failedEngines.isEmpty(),
    val partialCoverage: Boolean = false,
    val scannedRegions: Int = 1,
    val totalRegions: Int = 1,
    val coverageNote: String? = null,
    /** Always false: successful detector execution never guarantees zero remaining sensitive content. */
    val residualPiiGuaranteedAbsent: Boolean = false,
    val ocrBackend: OcrBackendKind = OcrBackendCoordinator.defaultBackend(),
    val missingOcrPacks: Set<com.veilframe.app.ocr.packs.OcrPackId> = emptySet(),
)

object PiiMultiModalDetector {

    private const val TAG = "VeilFrame.PiiMultiModal"

    fun detectAllSummary(
        context: Context,
        ncnnEngine: PiiNcnnEngine?,
        bitmap: Bitmap,
        targetWidth: Int = bitmap.width,
        targetHeight: Int = bitmap.height,
        confThreshold: Float = 0.38f,
        iouThreshold: Float = 0.45f,
        includeNcnn: Boolean = true,
        includeBarcodes: Boolean = true,
        includeOcrText: Boolean = true
    ): PiiScanSummary {
        val srcW = bitmap.width.coerceAtLeast(1)
        val srcH = bitmap.height.coerceAtLeast(1)
        val candidates = mutableListOf<PiiDetection>()
        val successfulEngines = mutableSetOf<String>()
        val failedEngines = mutableMapOf<String, String>()

        // 1. NCNN: Faces (UltraFace RFB-320) + Vehicles, Screens, Phones, People (YOLOv8n)
        if (includeNcnn) {
            if (ncnnEngine != null) {
                runCatching {
                    val result = ncnnEngine.detectWithStatus(
                        bitmap = bitmap,
                        targetWidth = srcW,
                        targetHeight = srcH,
                        confThreshold = confThreshold,
                        iouThreshold = iouThreshold
                    )
                    candidates += result.detections
                    successfulEngines += result.successfulEngines
                    failedEngines.putAll(result.failedEngines)
                    if (result.failedEngines.isEmpty()) successfulEngines += "NCNN_VISION"
                }.onFailure {
                    Log.w(TAG, "NCNN PII pass failed: ${it.message}")
                    failedEngines["NCNN_VISION"] = it.message ?: "Inference failure"
                }
            } else {
                failedEngines["NCNN_VISION"] = "NCNN Engine not initialized"
            }
        }

        // 2. QR Codes & Barcodes (WeChatQRCode + ML Kit BarcodeScanning)
        if (includeBarcodes) {
            val barcodeResult = detectBarcodesAndQr(bitmap)
            candidates += barcodeResult.detections
            successfulEngines += barcodeResult.successfulEngines
            failedEngines.putAll(barcodeResult.failedEngines)
            if (barcodeResult.successfulEngines.isNotEmpty()) {
                successfulEngines += "BARCODE_SCANNER"
            }
        }

        // 3. Sensitive OCR Text (Emails, Phones, Card Numbers, National IDs, Tokens/Credentials, IPs)
        if (includeOcrText) {
            runCatching {
                candidates += detectSensitiveTextPii(bitmap)
                successfulEngines += "OCR_TEXT"
            }.onFailure {
                Log.w(TAG, "OCR pass failed: ${it.message}")
                failedEngines["OCR_TEXT"] = it.message ?: "OCR failure"
            }
        }

        val deduplicated = PiiNcnnEngine.applyNMS(candidates, iouThreshold)
        val scaled = if (targetWidth != srcW || targetHeight != srcH) {
            PiiNcnnEngine.scaleDetections(deduplicated, srcW, srcH, targetWidth, targetHeight)
        } else {
            deduplicated
        }

        val activeOcrBackend = OcrBackendCoordinator.defaultBackend()
        val missingPacks = if (includeOcrText && activeOcrBackend == OcrBackendKind.OCRIA_OPENCV51) {
            OcrBackendCoordinator.resolveFeatureCapabilities(
                context = context,
                feature = com.veilframe.app.ocr.packs.OcrFeatureKind.PRIVACY_SCAN,
            ).missingPacks
        } else {
            emptySet()
        }

        return PiiScanSummary(
            detections = scaled,
            successfulEngines = successfulEngines,
            failedEngines = failedEngines,
            partialCoverage = missingPacks.isNotEmpty(),
            coverageNote = when {
                failedEngines.isNotEmpty() ->
                    "Scan incomplete: ${failedEngines.keys.sorted().joinToString(", ")} failed."
                missingPacks.isNotEmpty() ->
                    "Scan incomplete: optional OCR pack(s) not installed (${missingPacks.sortedBy { it.id }.joinToString(", ") { it.id }}); manual review is required."
                else ->
                    "Automated multi-modal scan completed; manual review is still recommended because heuristic detection cannot prove zero remaining PII."
            },
            residualPiiGuaranteedAbsent = false,
            ocrBackend = activeOcrBackend,
            missingOcrPacks = missingPacks,
        )
    }

    fun detectAll(
        context: Context,
        ncnnEngine: PiiNcnnEngine?,
        bitmap: Bitmap,
        targetWidth: Int = bitmap.width,
        targetHeight: Int = bitmap.height,
        confThreshold: Float = 0.38f,
        iouThreshold: Float = 0.45f,
        includeNcnn: Boolean = true,
        includeBarcodes: Boolean = true,
        includeOcrText: Boolean = true
    ): List<PiiDetection> {
        return detectAllSummary(
            context, ncnnEngine, bitmap, targetWidth, targetHeight,
            confThreshold, iouThreshold, includeNcnn, includeBarcodes, includeOcrText
        ).detections
    }

    private data class BarcodeDetectionResult(
        val detections: List<PiiDetection>,
        val successfulEngines: Set<String>,
        val failedEngines: Map<String, String>
    )

    private fun detectBarcodesAndQr(bitmap: Bitmap): BarcodeDetectionResult {
        val found = mutableListOf<PiiDetection>()
        val successful = mutableSetOf<String>()
        val failed = mutableMapOf<String, String>()
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        // Run WeChat and ML Kit independently. A successful result from one must not
        // conceal a failure in the other because that would overstate scan coverage.
        if (CvRuntime.isNativeAvailable) {
            try {
                val engine = WeChatQrEngine.get()
                if (!engine.isAvailable) {
                    failed["BARCODE_WECHAT"] = "WeChat QR engine unavailable"
                } else {
                    val mat = Mat()
                    try {
                        Utils.bitmapToMat(bitmap, mat)
                        for (det in engine.decode(mat)) {
                            val corners = det.corners
                            if (!corners.isNullOrEmpty()) {
                                val left = corners.minOf { it.x }.toFloat().coerceIn(0f, w)
                                val top = corners.minOf { it.y }.toFloat().coerceIn(0f, h)
                                val right = corners.maxOf { it.x }.toFloat().coerceIn(0f, w)
                                val bottom = corners.maxOf { it.y }.toFloat().coerceIn(0f, h)
                                if (right > left && bottom > top) {
                                    found += PiiDetection(
                                        rect = padRect(RectF(left, top, right, bottom), 0.04f, w, h),
                                        piiClass = PiiClass.BARCODE,
                                        score = 0.96f,
                                        label = "QR Code"
                                    )
                                }
                            }
                        }
                        successful += "BARCODE_WECHAT"
                    } finally {
                        mat.release()
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "WeChat QR scan failure: ${t.message}")
                failed["BARCODE_WECHAT"] = t.message ?: "WeChat QR scan failure"
            }
        } else {
            failed["BARCODE_WECHAT"] = "OpenCV native runtime unavailable"
        }

        var scanner: com.google.mlkit.vision.barcode.BarcodeScanner? = null
        try {
            val options = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                .build()
            scanner = BarcodeScanning.getClient(options)
            val client=requireNotNull(scanner)
            scanner=null // task owner closes the client, including on timeout
            val barcodes = PiiTaskBitmapOwner.await(bitmap,3500L,{ client.close() }) { owned ->
                client.process(InputImage.fromBitmap(owned,0))
            }
            for (bc in barcodes) {
                val box: Rect = bc.boundingBox ?: continue
                if (box.right > box.left && box.bottom > box.top) {
                    val label = if (bc.format == Barcode.FORMAT_QR_CODE) "QR Code" else "Barcode"
                    found += PiiDetection(
                        rect = padRect(RectF(box), 0.04f, w, h),
                        piiClass = PiiClass.BARCODE,
                        score = 0.92f,
                        label = label
                    )
                }
            }
            successful += "BARCODE_MLKIT"
        } catch (t: Throwable) {
            Log.w(TAG, "ML Kit barcode scan failure: ${t.message}")
            failed["BARCODE_MLKIT"] = t.message ?: "ML Kit barcode scan failure"
        } finally {
            runCatching { scanner?.close() }
        }

        return BarcodeDetectionResult(found, successful, failed)
    }

    private fun detectSensitiveTextPii(bitmap: Bitmap): List<PiiDetection> {
        val found = mutableListOf<PiiDetection>()
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        var recognizer: com.google.mlkit.vision.text.TextRecognizer? = null
        try {
            recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val client=requireNotNull(recognizer)
            recognizer=null
            val result = PiiTaskBitmapOwner.await(bitmap,4000L,{ client.close() }) { owned ->
                client.process(InputImage.fromBitmap(owned,0))
            }
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val lineLabel = PiiTextClassifier.classifySensitiveText(line.text)
                    val lineBox = line.boundingBox
                    if (lineLabel != null && lineBox != null && lineBox.right > lineBox.left && lineBox.bottom > lineBox.top) {
                        val snippet = line.text.trim().take(36)
                        found += PiiDetection(
                            rect = padRect(RectF(lineBox), 0.04f, w, h),
                            piiClass = PiiClass.TEXT_PII,
                            score = 0.90f,
                            label = "$lineLabel: $snippet"
                        )
                    } else {
                        // Also check dense multi-field lines token by token
                        for (element in line.elements) {
                            val elemLabel = PiiTextClassifier.classifySensitiveText(element.text) ?: continue
                            val elemBox = element.boundingBox ?: continue
                            if (elemBox.right > elemBox.left && elemBox.bottom > elemBox.top) {
                                val snippet = element.text.trim().take(30)
                                found += PiiDetection(
                                    rect = padRect(RectF(elemBox), 0.05f, w, h),
                                    piiClass = PiiClass.TEXT_PII,
                                    score = 0.88f,
                                    label = "$elemLabel: $snippet"
                                )
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ML Kit text PII scan failure: ${t.message}")
            throw t
        } finally {
            runCatching { recognizer?.close() }
        }
        return found
    }

    private fun padRect(rect: RectF, padFraction: Float, maxW: Float, maxH: Float): RectF {
        val padX = rect.width() * padFraction
        val padY = rect.height() * padFraction
        return RectF(
            (rect.left - padX).coerceIn(0f, maxW),
            (rect.top - padY).coerceIn(0f, maxH),
            (rect.right + padX).coerceIn(0f, maxW),
            (rect.bottom + padY).coerceIn(0f, maxH)
        )
    }
}

