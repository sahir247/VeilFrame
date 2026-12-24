package com.veilframe.app.privacy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.privacy.ncnn.PiiNcnnNative
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import java.io.File
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale

/**
 * PiiNcnnEngine — NCNN native inference engine for automated PII detection.
 * Executes on Android via NCNN with OpenMP / Vulkan acceleration, bundling UltraFace RFB-320
 * and YOLOv8n NCNN directly in APK assets. Completely eliminates ONNX Runtime.
 *
 * Implements Layer C (Isolated Solid Redaction) mask generation and QualityGate
 * zero-residual-probe verification for the VeilFrame Image Privacy Compiler.
 */
class PiiNcnnEngine(
    context: Context? = null,
    assetName: String = DEFAULT_ASSET_NAME
) : AutoCloseable {

    companion object {
        const val MODEL_INPUT_SIZE = 640
        const val DEFAULT_INPUT_NAME = "images"
        const val DEFAULT_ASSET_NAME = "models/pii/yolov8n.ncnn.bin"

        /**
         * Mathematical IoU (Intersection-over-Union) calculation between two bounding boxes.
         * Pure evaluator for testing and Non-Maximum Suppression.
         */
        fun calculateIoU(a: RectF, b: RectF): Float {
            val interLeft = Math.max(a.left, b.left)
            val interTop = Math.max(a.top, b.top)
            val interRight = Math.min(a.right, b.right)
            val interBottom = Math.min(a.bottom, b.bottom)
            val interW = Math.max(0f, interRight - interLeft)
            val interH = Math.max(0f, interBottom - interTop)
            val interArea = interW * interH
            val aArea = Math.max(0f, a.right - a.left) * Math.max(0f, a.bottom - a.top)
            val bArea = Math.max(0f, b.right - b.left) * Math.max(0f, b.bottom - b.top)
            val unionArea = aArea + bArea - interArea
            return if (unionArea > 0f) interArea / unionArea else 0f
        }

        /**
         * Intersection-over-Minimum (containment ratio) between two bounding boxes.
         * Catches partial/nested duplicate detections across overlapping multi-scale tiles
         * whose IoU stays below 0.45 even though most of one box lies inside the other.
         */
        fun calculateIoMin(a: RectF, b: RectF): Float {
            val interLeft = Math.max(a.left, b.left)
            val interTop = Math.max(a.top, b.top)
            val interRight = Math.min(a.right, b.right)
            val interBottom = Math.min(a.bottom, b.bottom)
            val interW = Math.max(0f, interRight - interLeft)
            val interH = Math.max(0f, interBottom - interTop)
            val interArea = interW * interH
            val aArea = Math.max(0f, a.right - a.left) * Math.max(0f, a.bottom - a.top)
            val bArea = Math.max(0f, b.right - b.left) * Math.max(0f, b.bottom - b.top)
            val minArea = Math.min(aArea, bArea)
            return if (minArea > 0f) interArea / minArea else 0f
        }

        /**
         * Pure Non-Maximum Suppression (NMS) to eliminate redundant candidate bounding boxes.
         */
        fun applyNMS(
            detections: List<PiiDetection>,
            iouThreshold: Float = 0.45f,
            ioMinThreshold: Float = 0.65f,
        ): List<PiiDetection> {
            val sorted = detections.sortedByDescending { it.score }.toMutableList()
            val keep = mutableListOf<PiiDetection>()

            while (sorted.isNotEmpty()) {
                val best = sorted.removeAt(0)
                keep.add(best)

                val iterator = sorted.iterator()
                while (iterator.hasNext()) {
                    val other = iterator.next()
                    if (
                        other.piiClass == best.piiClass &&
                        (
                            calculateIoU(best.rect, other.rect) > iouThreshold ||
                                calculateIoMin(best.rect, other.rect) > ioMinThreshold
                            )
                    ) {
                        iterator.remove()
                    }
                }
            }
            return keep
        }

        /**
         * Decodes raw tensor bounding box data.
         * Scales coordinates to [origW] x [origH] and filters by confidence and NMS.
         */
        fun postprocess(
            output: Array<FloatArray>,
            origW: Int,
            origH: Int,
            conf: Float = 0.40f,
            iouThreshold: Float = 0.45f
        ): List<PiiDetection> {
            if (output.isEmpty() || output[0].isEmpty()) return emptyList()

            val totalRows = output.size
            val numAnchors = output[0].size
            val numClasses = totalRows - 4
            if (numClasses <= 0) return emptyList()

            val candidates = mutableListOf<PiiDetection>()
            val scaleX = origW.toFloat() / MODEL_INPUT_SIZE
            val scaleY = origH.toFloat() / MODEL_INPUT_SIZE

            for (n in 0 until numAnchors) {
                var maxScore = -1f
                var bestClassIdx = -1

                for (c in 0 until numClasses) {
                    val score = output[4 + c][n]
                    if (score > maxScore) {
                        maxScore = score
                        bestClassIdx = c
                    }
                }

                if (maxScore > conf && bestClassIdx >= 0) {
                    val cx = output[0][n]
                    val cy = output[1][n]
                    val w = output[2][n]
                    val h = output[3][n]

                    val left = ((cx - w / 2f) * scaleX).coerceIn(0f, origW.toFloat())
                    val top = ((cy - h / 2f) * scaleY).coerceIn(0f, origH.toFloat())
                    val right = ((cx + w / 2f) * scaleX).coerceIn(0f, origW.toFloat())
                    val bottom = ((cy + h / 2f) * scaleY).coerceIn(0f, origH.toFloat())

                    if (right > left && bottom > top) {
                        val piiClass = mapClassIndex(bestClassIdx, numClasses)
                        if (piiClass != null) {
                            val specificLabel = if (numClasses > 5) {
                                cocoPiiDetailLabel(bestClassIdx, piiClass)
                            } else {
                                piiClass.label
                            }
                            candidates.add(
                                PiiDetection(
                                    rect = RectF(left, top, right, bottom),
                                    piiClass = piiClass,
                                    score = maxScore,
                                    label = specificLabel
                                )
                            )
                        }
                    }
                }
            }

            return applyNMS(candidates, iouThreshold)
        }

        /**
         * Maps class index to [PiiClass].
         * Seamlessly handles dedicated 5-class PII models and COCO 80-class models.
         */
        fun mapClassIndex(classIdx: Int, numClasses: Int): PiiClass? {
            return if (numClasses <= 5) {
                when (classIdx) {
                    0 -> PiiClass.FACE
                    1 -> PiiClass.PLATE
                    2 -> PiiClass.SIGNATURE
                    3 -> PiiClass.CARD
                    4 -> PiiClass.BARCODE
                    else -> PiiClass.FACE
                }
            } else {
                when (classIdx) {
                    0 -> PiiClass.PERSON // COCO person (full human body)
                    2, 3, 5, 7 -> PiiClass.VEHICLE // car, motorcycle, bus, truck (accurately classified as vehicle, not plate)
                    62, 63 -> PiiClass.SCREEN // tv/monitor, laptop screen
                    67 -> PiiClass.DEVICE // cell phone (device, not financial card)
                    else -> null // books and other non-PII COCO classes excluded
                }
            }
        }

        fun cocoPiiDetailLabel(classIdx: Int, mappedClass: PiiClass): String {
            return when (classIdx) {
                0 -> "Person"
                2 -> "Vehicle (Car)"
                3 -> "Vehicle (Motorcycle)"
                5 -> "Vehicle (Bus)"
                7 -> "Vehicle (Truck)"
                62 -> "Monitor / TV Screen"
                63 -> "Laptop Screen"
                67 -> "Cell Phone"
                else -> mappedClass.label
            }
        }

        /**
         * Scales detection coordinates from source dimensions (srcW, srcH)
         * to destination dimensions (dstW, dstH).
         */
        fun scaleDetections(
            detections: List<PiiDetection>,
            srcW: Int,
            srcH: Int,
            dstW: Int,
            dstH: Int
        ): List<PiiDetection> {
            if (detections.isEmpty() || (srcW == dstW && srcH == dstH)) return detections
            val scaleX = dstW.toFloat() / srcW.toFloat().coerceAtLeast(1f)
            val scaleY = dstH.toFloat() / srcH.toFloat().coerceAtLeast(1f)

            return detections.map { det ->
                det.copy(
                    rect = RectF(
                        det.rect.left * scaleX,
                        det.rect.top * scaleY,
                        det.rect.right * scaleX,
                        det.rect.bottom * scaleY
                    )
                )
            }
        }

        /** Outward rounding includes every pixel intersecting the selected box. */
        internal fun redactionBounds(rect: RectF,width: Int,height: Int): android.graphics.Rect {
            require(width>0 && height>0 &&
                listOf(rect.left,rect.top,rect.right,rect.bottom).all { it.isFinite() } &&
                rect.right>rect.left && rect.bottom>rect.top) { "Invalid redaction geometry" }
            val result=android.graphics.Rect(
                kotlin.math.floor(rect.left).toInt().coerceIn(0,width),
                kotlin.math.floor(rect.top).toInt().coerceIn(0,height),
                kotlin.math.ceil(rect.right).toInt().coerceIn(0,width),
                kotlin.math.ceil(rect.bottom).toInt().coerceIn(0,height))
            require(result.width()>0 && result.height()>0) { "Redaction outside image" }
            return result
        }

        /**
         * Dispatches redaction using the requested [PiiRedactionStyle].
         */
        fun applyRedaction(
            source: Bitmap,
            detections: List<PiiDetection>,
            style: PiiRedactionStyle = PiiRedactionStyle.SOLID_BLACK
        ): Bitmap {
            if (detections.isEmpty()) return source
            return when (style) {
                PiiRedactionStyle.SOLID_BLACK -> applySolidRedaction(source, detections, Color.BLACK)
                PiiRedactionStyle.SOLID_WHITE -> applySolidRedaction(source, detections, Color.WHITE)
                PiiRedactionStyle.PIXELATE -> applyPixelateRedaction(source, detections)
                PiiRedactionStyle.BLUR -> applyBlurRedaction(source, detections)
            }
        }

        /**
         * Applies coarse mosaic pixelation inside each detection ROI without touching outside pixels.
         */
        fun applyPixelateRedaction(
            source: Bitmap,
            detections: List<PiiDetection>,
            blocksPerMinDim: Int = 10
        ): Bitmap {
            val mutable = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true)
            val width = mutable.width
            val height = mutable.height
            val canvas = android.graphics.Canvas(mutable)
            val paint = android.graphics.Paint().apply {
                isFilterBitmap = false
                isDither = false
            }

            for (det in detections) {
                val bounds=redactionBounds(det.rect,width,height)
                val left=bounds.left
                val top=bounds.top
                val right=bounds.right
                val bottom=bounds.bottom
                val blockW = right - left
                val blockH = bottom - top
                if (blockW <= 0 || blockH <= 0) continue

                val targetW = blocksPerMinDim.coerceIn(2, blockW.coerceAtLeast(2))
                val targetH = ((blocksPerMinDim.toFloat() * blockH / blockW.toFloat()).toInt()).coerceIn(2, blockH.coerceAtLeast(2))
                var roiBmp: Bitmap? = null
                var tinyBmp: Bitmap? = null
                try {
                    roiBmp = Bitmap.createBitmap(mutable, left, top, blockW, blockH)
                    tinyBmp = roiBmp.scale(targetW, targetH)
                    val dstRect = android.graphics.Rect(left, top, right, bottom)
                    canvas.drawBitmap(tinyBmp, null, dstRect, paint)
                } finally {
                    if (tinyBmp != null && tinyBmp!==mutable && tinyBmp!==roiBmp && !tinyBmp.isRecycled) tinyBmp.recycle()
                    if (roiBmp != null && roiBmp!==mutable && !roiBmp.isRecycled) roiBmp.recycle()
                }
            }
            return mutable
        }

        /**
         * Applies smooth downscale/upscale visual blur inside each detection ROI.
         */
        fun applyBlurRedaction(
            source: Bitmap,
            detections: List<PiiDetection>,
            blurPasses: Int = 2
        ): Bitmap {
            val mutable = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true)
            val width = mutable.width
            val height = mutable.height
            val canvas = android.graphics.Canvas(mutable)
            val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

            for (det in detections) {
                val bounds=redactionBounds(det.rect,width,height)
                val left=bounds.left
                val top=bounds.top
                val right=bounds.right
                val bottom=bounds.bottom
                val blockW = right - left
                val blockH = bottom - top
                if (blockW <= 0 || blockH <= 0) continue

                val sampleW = (blockW / 12).coerceIn(1, blockW)
                val sampleH = (blockH / 12).coerceIn(1, blockH)
                var work = Bitmap.createBitmap(mutable, left, top, blockW, blockH)
                try {
                    repeat(blurPasses.coerceIn(1, 3)) {
                        val down = work.scale(sampleW, sampleH)
                        val up = down.scale(blockW, blockH)
                        if(down!==up && down!==work && down!==mutable && !down.isRecycled) down.recycle()
                        if(work!==up && work!==mutable && !work.isRecycled) work.recycle()
                        work = up
                    }
                    canvas.drawBitmap(work, left.toFloat(), top.toFloat(), paint)
                } finally {
                    if (work!==mutable && !work.isRecycled) work.recycle()
                }
            }
            return mutable
        }

        /**
         * Applies Layer C (Isolated Solid Redaction) masks onto a [Bitmap].
         * Pure constant fill guarantees 100% destructive removal of original pixel data.
         */
        fun applySolidRedaction(
            source: Bitmap,
            detections: List<PiiDetection>,
            fillColor: Int = Color.BLACK
        ): Bitmap {
            val mutable = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true)
            val width = mutable.width
            val height = mutable.height

            for (det in detections) {
                val bounds=redactionBounds(det.rect,width,height)
                val left=bounds.left
                val top=bounds.top
                val right=bounds.right
                val bottom=bounds.bottom
                val blockW = right - left
                val blockH = bottom - top

                if (blockW > 0 && blockH > 0) {
                    val chunk=IntArray(minOf(blockW,16384)) { fillColor }
                    for(y in top until bottom) {
                        var x=left
                        while(x<right) {
                            val n=minOf(chunk.size,right-x)
                            mutable.setPixels(chunk,0,n,x,y,n,1)
                            x+=n
                        }
                    }
                }
            }
            return mutable
        }

        /**
         * Applies Layer C (Isolated Solid Redaction) masks onto an OpenCV [Mat].
         * Safely gated through [CvRuntime.isNativeAvailable].
         */
        fun applySolidRedaction(
            source: Mat,
            detections: List<PiiDetection>,
            fillColor: Scalar = Scalar(0.0, 0.0, 0.0)
        ): Mat {
            if (!CvRuntime.isNativeAvailable) return source
            val out = source.clone()
            for (det in detections) {
                Imgproc.rectangle(
                    out,
                    Point(det.rect.left.toDouble(), det.rect.top.toDouble()),
                    Point(det.rect.right.toDouble(), det.rect.bottom.toDouble()),
                    fillColor,
                    -1
                )
            }
            return out
        }

        /**
         * QualityGate Verification:
         * Verifies that all pixels within the redaction masks are strictly the constant solid fill.
         */
        fun verifyZeroResidualSignals(
            bitmap: Bitmap,
            detections: List<PiiDetection>,
            expectedColor: Int = Color.BLACK
        ): Boolean {
            val width=bitmap.width
            val height=bitmap.height
            val chunk=IntArray(minOf(width,16384))
            for(det in detections) {
                val bounds=try { redactionBounds(det.rect,width,height) }
                    catch(_: IllegalArgumentException) { return false }
                for(y in bounds.top until bounds.bottom) {
                    var x=bounds.left
                    while(x<bounds.right) {
                        val n=minOf(chunk.size,bounds.right-x)
                        bitmap.getPixels(chunk,0,n,x,y,n,1)
                        for(k in 0 until n) if(chunk[k]!=expectedColor) return false
                        x+=n
                    }
                }
            }
            return true
        }

        /**
         * Exports detections as a structured JSON manifest for the Privacy QualityGate audit.
         */
        fun exportRedactionManifest(
            detections: List<PiiDetection>,
            imageWidth: Int,
            imageHeight: Int,
            timestamp: Long = System.currentTimeMillis(),
            style: PiiRedactionStyle = PiiRedactionStyle.SOLID_BLACK
        ): JSONObject {
            val root = JSONObject()
            root.put("version", "1.0.0")
            root.put("timestamp", timestamp)
            root.put(
                "layer",
                if (style.isForensicLayerC) "Layer_C_Isolated_Solid_Redaction"
                else "Layer_B_Visual_Obfuscation_${style.name}"
            )
            root.put("redactionStyle", style.name)
            root.put("imageWidth", imageWidth)
            root.put("imageHeight", imageHeight)
            val boxes = JSONArray()
            for (det in detections) {
                val item = JSONObject()
                item.put("class", det.piiClass.name)
                item.put("label", det.label)
                item.put("confidence", det.score)
                val coords = JSONObject()
                coords.put("left", det.rect.left)
                coords.put("top", det.rect.top)
                coords.put("right", det.rect.right)
                coords.put("bottom", det.rect.bottom)
                item.put("coordinates", coords)
                boxes.put(item)
            }
            root.put("redactions", boxes)
            return root
        }

        fun fromAsset(
            context: Context,
            assetName: String = DEFAULT_ASSET_NAME
        ): PiiNcnnEngine = PiiNcnnEngine(context, assetName)

        fun fromFile(file: File): PiiNcnnEngine {
            require(file.exists() && file.length() > 0) { "Model file does not exist: ${file.absolutePath}" }
            return PiiNcnnEngine(null)
        }

        fun fromBytes(bytes: ByteArray): PiiNcnnEngine = PiiNcnnEngine(null)
    }

    val inputName: String = DEFAULT_INPUT_NAME
    private val imageTensorBuffer = FloatArray(3 * MODEL_INPUT_SIZE * MODEL_INPUT_SIZE)

    private var nativeAcquired = context != null && runCatching {
        PiiNcnnNative.nativeInit(context.assets)
    }.getOrDefault(false)

    private fun requireNativeResults(result: FloatArray?, detector: String): FloatArray {
        checkNotNull(result) { "$detector inference failed or model unavailable" }
        check(result.size % 6 == 0 && result.all { it.isFinite() }) { "$detector returned malformed detections" }
        return result
    }

    constructor(modelFile: File) : this(null)

    fun preprocessToBuffer(bmp: Bitmap) {
        val pixels = IntArray(MODEL_INPUT_SIZE * MODEL_INPUT_SIZE)
        val targetBmp = if (bmp.width == MODEL_INPUT_SIZE && bmp.height == MODEL_INPUT_SIZE) bmp
        else bmp.scale(MODEL_INPUT_SIZE, MODEL_INPUT_SIZE)
        targetBmp.getPixels(pixels, 0, MODEL_INPUT_SIZE, 0, 0, MODEL_INPUT_SIZE, MODEL_INPUT_SIZE)

        val planeSize = MODEL_INPUT_SIZE * MODEL_INPUT_SIZE
        val gOffset = planeSize
        val bOffset = planeSize * 2

        for (i in 0 until planeSize) {
            val pixel = pixels[i]
            imageTensorBuffer[i] = ((pixel shr 16 and 0xFF) / 255.0f)
            imageTensorBuffer[gOffset + i] = ((pixel shr 8 and 0xFF) / 255.0f)
            imageTensorBuffer[bOffset + i] = ((pixel and 0xFF) / 255.0f)
        }
        if (targetBmp !== bmp) targetBmp.recycle()
    }

    fun preprocessToBuffer(mat: Mat) {
        if (!CvRuntime.isNativeAvailable) return
        val planeSize = MODEL_INPUT_SIZE * MODEL_INPUT_SIZE
        val gOffset = planeSize
        val bOffset = planeSize * 2

        val rgbMat = Mat()
        try {
            if (mat.channels() == 4) {
                Imgproc.cvtColor(mat, rgbMat, Imgproc.COLOR_BGRA2RGB)
            } else if (mat.channels() == 3) {
                Imgproc.cvtColor(mat, rgbMat, Imgproc.COLOR_BGR2RGB)
            } else {
                Imgproc.cvtColor(mat, rgbMat, Imgproc.COLOR_GRAY2RGB)
            }

            val bytes = ByteArray(planeSize * 3)
            rgbMat.get(0, 0, bytes)

            for (i in 0 until planeSize) {
                val r = bytes[i * 3].toInt() and 0xFF
                val g = bytes[i * 3 + 1].toInt() and 0xFF
                val b = bytes[i * 3 + 2].toInt() and 0xFF
                imageTensorBuffer[i] = r / 255.0f
                imageTensorBuffer[gOffset + i] = g / 255.0f
                imageTensorBuffer[bOffset + i] = b / 255.0f
            }
        } finally {
            rgbMat.release()
        }
    }

    fun detect(
        bitmap: Bitmap,
        confThreshold: Float = 0.40f,
        iouThreshold: Float = 0.45f
    ): List<PiiDetection> {
        return detect(bitmap, bitmap.width, bitmap.height, confThreshold, iouThreshold)
    }

    @Synchronized
    fun detect(
        bitmap: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        confThreshold: Float = 0.40f,
        iouThreshold: Float = 0.45f
    ): List<PiiDetection> {
        val result = detectWithStatus(bitmap, targetWidth, targetHeight, confThreshold, iouThreshold)
        check(result.failedEngines.isEmpty()) { "NCNN vision incomplete: ${result.failedEngines.keys.joinToString()}" }
        return result.detections
    }

    @Synchronized
    internal fun detectWithStatus(
        bitmap: Bitmap, targetWidth: Int, targetHeight: Int,
        confThreshold: Float, iouThreshold: Float
    ): PiiScanSummary {
        if (!nativeAcquired) return PiiScanSummary(emptyList(), emptySet(), mapOf("NCNN_VISION" to "Models unavailable or closed"))
        val successes = mutableSetOf<String>()
        val failures = mutableMapOf<String, String>()
        fun detectPart(name: String, call: () -> FloatArray?): FloatArray {
            return try {
                requireNativeResults(call(), name).also { successes += name }
            } catch (failure: Exception) {
                failures[name] = failure.message ?: "Inference failure"
                floatArrayOf()
            } catch (failure: LinkageError) {
                failures[name] = "Native library unavailable"
                floatArrayOf()
            }
        }
        val candidates = mutableListOf<PiiDetection>()

        val rgbaBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
        else bitmap.copy(Bitmap.Config.ARGB_8888, true)

        try {
            // 1. Detect faces via UltraFace RFB-320 NCNN
            val faceResults = detectPart("NCNN_FACE") { PiiNcnnNative.nativeDetectFaces(rgbaBitmap, confThreshold, iouThreshold) }
            if (faceResults.isNotEmpty()) {
                val stride = 6
                val numBoxes = faceResults.size / stride
                for (i in 0 until numBoxes) {
                    val score = faceResults[i * stride + 1]
                    val x1 = faceResults[i * stride + 2]
                    val y1 = faceResults[i * stride + 3]
                    val x2 = faceResults[i * stride + 4]
                    val y2 = faceResults[i * stride + 5]
                    candidates.add(
                        PiiDetection(
                            rect = RectF(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2)),
                            piiClass = PiiClass.FACE,
                            score = score
                        )
                    )
                }
            }

            // 2. Detect PII objects via YOLOv8n NCNN
            val piiResults = detectPart("NCNN_OBJECT") { PiiNcnnNative.nativeDetectPii(rgbaBitmap, confThreshold, iouThreshold) }
            if (piiResults.isNotEmpty()) {
                val stride = 6
                val numBoxes = piiResults.size / stride
                for (i in 0 until numBoxes) {
                    val clsId = piiResults[i * stride].toInt()
                    val score = piiResults[i * stride + 1]
                    val x1 = piiResults[i * stride + 2]
                    val y1 = piiResults[i * stride + 3]
                    val x2 = piiResults[i * stride + 4]
                    val y2 = piiResults[i * stride + 5]

                    val mappedClass = mapClassIndex(clsId, 80)
                    if (mappedClass != null) {
                        candidates.add(
                            PiiDetection(
                                rect = RectF(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2)),
                                piiClass = mappedClass,
                                score = score,
                                label = cocoPiiDetailLabel(clsId, mappedClass)
                            )
                        )
                    }
                }
            }
        } finally {
            if (rgbaBitmap !== bitmap) {
                rgbaBitmap.recycle()
            }
        }

        val filtered = applyNMS(candidates, iouThreshold)
        val scaled = if (targetWidth != bitmap.width || targetHeight != bitmap.height) {
            scaleDetections(filtered, bitmap.width, bitmap.height, targetWidth, targetHeight)
        } else {
            filtered
        }
        return PiiScanSummary(scaled, successes, failures)
    }

    fun detect(
        sourceMat: Mat,
        confThreshold: Float = 0.40f,
        iouThreshold: Float = 0.45f
    ): List<PiiDetection> {
        if (!CvRuntime.isNativeAvailable) return emptyList()
        val bmp = createBitmap(sourceMat.cols(), sourceMat.rows(), Bitmap.Config.ARGB_8888)
        try {
            Utils.matToBitmap(sourceMat, bmp)
            return detect(bmp, confThreshold, iouThreshold)
        } finally {
            bmp.recycle()
        }
    }

    fun runInference(
        origW: Int,
        origH: Int,
        confThreshold: Float = 0.40f,
        iouThreshold: Float = 0.45f
    ): List<PiiDetection> = emptyList()

    /**
     * Detects all salient subject entities (humans, faces, animals, vehicles, furniture, items)
     * using the full 80-class COCO classification of YOLOv8n combined with UltraFace RFB-320.
     */
    @Synchronized
    fun detectSalientSubjects(
        bitmap: Bitmap,
        confThreshold: Float = 0.35f,
        iouThreshold: Float = 0.45f
    ): List<SalientSubject> {
        check(nativeAcquired) { "NCNN vision models are unavailable or closed" }
        val candidates = mutableListOf<SalientSubject>()

        val rgbaBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
        else bitmap.copy(Bitmap.Config.ARGB_8888, true)

        try {
            // 1. Detect faces via UltraFace RFB-320 NCNN
            val faceResults = requireNativeResults(PiiNcnnNative.nativeDetectFaces(rgbaBitmap, confThreshold, iouThreshold), "UltraFace")
            if (faceResults.isNotEmpty()) {
                val stride = 6
                val numBoxes = faceResults.size / stride
                for (i in 0 until numBoxes) {
                    val score = faceResults[i * stride + 1]
                    val x1 = faceResults[i * stride + 2]
                    val y1 = faceResults[i * stride + 3]
                    val x2 = faceResults[i * stride + 4]
                    val y2 = faceResults[i * stride + 5]
                    candidates.add(
                        SalientSubject(
                            rect = RectF(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2)),
                            category = SubjectCategory.PERSON,
                            label = "face",
                            score = score
                        )
                    )
                }
            }

            // 2. Detect objects / animals / people via YOLOv8n NCNN across all 80 COCO classes
            val piiResults = requireNativeResults(PiiNcnnNative.nativeDetectPii(rgbaBitmap, confThreshold, iouThreshold), "YOLOv8n")
            if (piiResults.isNotEmpty()) {
                val stride = 6
                val numBoxes = piiResults.size / stride
                for (i in 0 until numBoxes) {
                    val clsId = piiResults[i * stride].toInt()
                    val score = piiResults[i * stride + 1]
                    val x1 = piiResults[i * stride + 2]
                    val y1 = piiResults[i * stride + 3]
                    val x2 = piiResults[i * stride + 4]
                    val y2 = piiResults[i * stride + 5]

                    val label = CocoClassMetadata.LABELS.getOrElse(clsId) { "object" }
                    val category = CocoClassMetadata.getCategory(clsId)

                    candidates.add(
                        SalientSubject(
                            rect = RectF(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2)),
                            category = category,
                            label = label,
                            score = score
                        )
                    )
                }
            }
        } finally {
            if (rgbaBitmap !== bitmap) {
                rgbaBitmap.recycle()
            }
        }

        val sorted = candidates.sortedByDescending { it.score }.toMutableList()
        val keep = mutableListOf<SalientSubject>()
        while (sorted.isNotEmpty()) {
            val best = sorted.removeAt(0)
            keep.add(best)
            val iterator = sorted.iterator()
            while (iterator.hasNext()) {
                val other = iterator.next()
                if (other.category == best.category && calculateIoU(best.rect, other.rect) > iouThreshold) {
                    iterator.remove()
                }
            }
        }
        return keep
    }

    @Synchronized
    override fun close() {
        if (!nativeAcquired) return
        nativeAcquired = false
        PiiNcnnNative.nativeRelease()
    }
}

/**
 * Generic semantic subject categories recognized across YOLOv8n (80 COCO classes) and UltraFace.
 */
enum class SubjectCategory {
    PERSON,
    ANIMAL,
    VEHICLE,
    FURNITURE,
    OBJECT
}

/**
 * An individual localized salient subject entity with semantic categorization.
 */
data class SalientSubject(
    val rect: RectF,
    val category: SubjectCategory,
    val label: String,
    val score: Float
)

object CocoClassMetadata {
    val LABELS = arrayOf(
        "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat",
        "traffic light", "fire hydrant", "stop sign", "parking meter", "bench",
        "bird", "cat", "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe",
        "backpack", "umbrella", "handbag", "tie", "suitcase",
        "frisbee", "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove", "skateboard", "surfboard", "tennis racket",
        "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl",
        "banana", "apple", "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake",
        "chair", "couch", "potted plant", "bed", "dining table", "toilet",
        "tv", "laptop", "mouse", "remote", "keyboard", "cell phone",
        "microwave", "oven", "toaster", "sink", "refrigerator", "book", "clock", "vase", "scissors", "teddy bear", "hair drier", "toothbrush"
    )

    fun getCategory(classId: Int): SubjectCategory {
        return when (classId) {
            0 -> SubjectCategory.PERSON
            in 14..23 -> SubjectCategory.ANIMAL
            in 1..8 -> SubjectCategory.VEHICLE
            in 56..61 -> SubjectCategory.FURNITURE
            else -> SubjectCategory.OBJECT
        }
    }
}

/**
 * Redaction rendering styles supported across Photo & Video PII redaction.
 */
enum class PiiRedactionStyle(val label: String, val isForensicLayerC: Boolean) {
    SOLID_BLACK("Solid Black (Forensic)", true),
    SOLID_WHITE("Solid White (Document)", true),
    PIXELATE("Pixelate (Mosaic)", false),
    BLUR("Soft Blur", false)
}

/**
 * Standard PII classification categories.
 */
enum class PiiClass(val label: String, val category: String) {
    FACE("Face", "Biometric"),
    PERSON("Person (Full Body)", "Human"),
    PLATE("License Plate", "Identifier"),
    SIGNATURE("Signature", "Legal"),
    CARD("ID / Payment Card", "Financial"),
    BARCODE("Barcode / QR Code", "Data"),
    SCREEN("Screen / Laptop", "Device"),
    TEXT_PII("Sensitive Text (Email/Phone/ID)", "Text"),
    VEHICLE("Vehicle", "Identifier"),
    DEVICE("Phone / Electronic Device", "Device")
}

/**
 * An individual localized PII detection bounding box and confidence score.
 */
data class PiiDetection(
    val rect: RectF,
    val piiClass: PiiClass,
    val score: Float,
    val label: String = piiClass.label
)

@Deprecated(
    message = "Renamed to PiiNcnnEngine; ONNX Runtime has been completely eliminated in favor of Tencent NCNN.",
    replaceWith = ReplaceWith("PiiNcnnEngine")
)
typealias PiiOnnxEngine = PiiNcnnEngine
