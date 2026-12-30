package com.veilframe.app.cv.document

import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.geometry.Geometry
import com.veilframe.app.cv.geometry.toCv
import com.veilframe.app.cv.segmentation.DocumentSegmentation
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.CvType.CV_8UC1
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

/**
 * Color modes supported by the document scanner pipeline.
 */
enum class DocumentColorMode {
    COLOR,
    GRAYSCALE,
    BLACK_AND_WHITE,
    AUTO
}

/**
 * Three-tier document content classification for automatic scan enhancement:
 * - [MONOCHROME_TEXT]: nearly neutral text/lines (e.g., B&W printouts, receipts).
 * - [COLOR_TEXT]: mostly white paper with colored ink, highlights, or stamps.
 * - [COLOR_FIGURE]: photos, brochures, IDs, or colored backgrounds where white-clipping
 *   could wash out pastel regions.
 */
enum class DocumentContentClass {
    MONOCHROME_TEXT,
    COLOR_TEXT,
    COLOR_FIGURE,
}

/**
 * ColorDetector — CIELab/HSV chroma & Gray World automatic color detection.
 * Determines whether a document contains colored elements (e.g., logos, stamps, signatures, photos)
 * or is pure monochrome/grayscale text.
 */
object ColorDetector {

    /** Pure-Kotlin 3-tier classification from measured saturated-pixel proportion. */
    internal fun classifyColorProportion(
        proportion: Double,
        monochromeThreshold: Double = 0.008,
        colorFigureThreshold: Double = 0.10,
    ): DocumentContentClass = when {
        proportion >= colorFigureThreshold -> DocumentContentClass.COLOR_FIGURE
        proportion > monochromeThreshold -> DocumentContentClass.COLOR_TEXT
        else -> DocumentContentClass.MONOCHROME_TEXT
    }

    /**
     * Classifies a document image into [DocumentContentClass] at <= 400 px working size
     * using Gray World white balance inside an eroded document mask (6% inset when full-frame)
     * and HSV saturation/value gating (`S > 45 && V > 40`).
     *
     * Avoids falsely classifying blue-ink lined notebooks or minor border strips as full
     * color figures while preserving rich color processing for brochures, photos, and IDs.
     */
    fun classifyDocumentContent(
        img: Mat,
        quad: List<Point> = emptyList(),
        saturationThreshold: Int = 45,
        valueThreshold: Int = 40,
        monochromeThreshold: Double = 0.008,
        colorFigureThreshold: Double = 0.10,
    ): DocumentContentClass {
        if (!CvRuntime.isNativeAvailable || img.nativeObj == 0L || img.empty() || img.channels() < 3) {
            return DocumentContentClass.MONOCHROME_TEXT
        }
        val effectiveQuad = when {
            quad.size == 4 -> quad
            quad.isEmpty() -> listOf(
                Point(0.0, 0.0),
                Point(img.cols().toDouble(), 0.0),
                Point(img.cols().toDouble(), img.rows().toDouble()),
                Point(0.0, img.rows().toDouble()),
            )
            else -> return DocumentContentClass.COLOR_FIGURE
        }
        val maxDim = maxOf(img.cols(), img.rows()).toDouble()
        val scale = minOf(1.0, 400.0 / maxOf(1.0, maxDim))
        val workSize = Size(
            (img.cols() * scale).roundToInt().coerceAtLeast(1).toDouble(),
            (img.rows() * scale).roundToInt().coerceAtLeast(1).toDouble(),
        )
        var resized: Mat? = null
        var docMask: Mat? = null
        var wb: Mat? = null
        var bgr: Mat? = null
        var hsv: Mat? = null
        var colorMask: Mat? = null
        var restricted: Mat? = null
        return try {
            resized = Mat()
            Imgproc.resize(img, resized, workSize, 0.0, 0.0, Imgproc.INTER_AREA)
            docMask = createDocumentMask(
                workSize = workSize,
                quad = effectiveQuad,
                scale = scale,
                segmentation = null,
                borderInsetFraction = if (quad.isEmpty()) 0.06 else 0.04,
            )
            val totalPixels = Core.countNonZero(docMask)
            if (totalPixels == 0) return DocumentContentClass.MONOCHROME_TEXT

            wb = applyGrayWorldToDocument(resized, docMask)
            bgr = Mat()
            if (wb.channels() == 4) Imgproc.cvtColor(wb, bgr, Imgproc.COLOR_BGRA2BGR) else wb.copyTo(bgr)
            hsv = Mat()
            Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)
            colorMask = Mat()
            Core.inRange(
                hsv,
                Scalar(0.0, saturationThreshold.toDouble(), valueThreshold.toDouble()),
                Scalar(180.0, 255.0, 255.0),
                colorMask,
            )
            restricted = Mat()
            Core.bitwise_and(colorMask, docMask, restricted)
            val proportion = Core.countNonZero(restricted).toDouble() / totalPixels.toDouble()
            classifyColorProportion(proportion, monochromeThreshold, colorFigureThreshold)
        } finally {
            releaseMats(resized, docMask, wb, bgr, hsv, colorMask, restricted)
        }
    }

    /**
     * Determines whether the document inside [quad] contains color.
     *
     * @param img Full BGR OpenCV Mat.
     * @param quad 4 detected corner points in image coordinates.
     * @param segmentation Optional neural segmentation mask.
     * @param chromaThreshold CIELab chroma threshold (default 17.5).
     * @param proportionThreshold Minimum fraction of colored pixels to declare COLOR (default 0.0003).
     * @param luminanceMin Lower bound on L channel to reject dark ink (default 40.0).
     * @param luminanceMax Upper bound on L channel to reject white paper highlights (default 180.0).
     */
    fun autoColorMode(
        img: Mat,
        quad: List<Point>,
        segmentation: DocumentSegmentation? = null,
        chromaThreshold: Double = 17.5,
        proportionThreshold: Double = 0.0003,
        luminanceMin: Double = 40.0,
        luminanceMax: Double = 180.0,
        externalMask: Mat? = null
    ): DocumentColorMode {
        if (!CvRuntime.isNativeAvailable || img.nativeObj == 0L || img.empty()) {
            return DocumentColorMode.COLOR
        }
        val effectiveQuad = when {
            quad.size == 4 -> quad
            quad.isEmpty() -> listOf(
                Point(0.0, 0.0),
                Point(img.cols().toDouble(), 0.0),
                Point(img.cols().toDouble(), img.rows().toDouble()),
                Point(0.0, img.rows().toDouble())
            )
            else -> return DocumentColorMode.COLOR
        }

        // 0) Resize to work size for fast, consistent analysis
        val maxPixels = 1024.0 * 768.0
        val scale = if (img.cols() * img.rows() > maxPixels) {
            kotlin.math.sqrt(maxPixels / (img.cols() * img.rows()))
        } else {
            1.0
        }

        val workSize = Size((img.cols() * scale).roundToInt().toDouble(), (img.rows() * scale).roundToInt().toDouble())
        var resizedImg: Mat? = null
        var docMask: Mat? = null
        var whiteBalanced: Mat? = null
        var lab: Mat? = null
        val channels = ArrayList<Mat>(3)
        var chromaMat: Mat? = null
        var colorMask: Mat? = null
        var luminanceMask: Mat? = null
        var tmp: Mat? = null
        var restrictedMask: Mat? = null

        return try {
            resizedImg = Mat()
            Imgproc.resize(img, resizedImg, workSize, 0.0, 0.0, Imgproc.INTER_AREA)

            // 1) Compute document mask
            docMask = createDocumentMask(resizedImg.size(), effectiveQuad, scale, segmentation, externalMask)

            val totalPixels = Core.countNonZero(docMask)
            if (totalPixels == 0) {
                return DocumentColorMode.GRAYSCALE
            }

            // 2) Apply Gray World white balance inside document mask
            whiteBalanced = applyGrayWorldToDocument(resizedImg, docMask)

            // 3) Convert to CIELab
            lab = Mat()
            Imgproc.cvtColor(whiteBalanced, lab, Imgproc.COLOR_BGR2Lab)

            // 4) Split Lab channels
            Core.split(lab, channels)
            val luminance = channels[0]
            val a = channels[1]
            val b = channels[2]

            // 5) Compute Chroma = sqrt((a - 128)^2 + (b - 128)^2)
            chromaMat = computeChroma(a, b)

            colorMask = Mat()
            Imgproc.threshold(chromaMat, colorMask, chromaThreshold, 255.0, Imgproc.THRESH_BINARY)
            colorMask.convertTo(colorMask, CvType.CV_8U)

            // 6) Create luminance mask L in [luminanceMin..luminanceMax]
            luminanceMask = Mat()
            Core.inRange(luminance, Scalar(luminanceMin), Scalar(luminanceMax), luminanceMask)

            // 7) Intersect colorMask & luminanceMask & docMask
            tmp = Mat()
            Core.bitwise_and(colorMask, luminanceMask, tmp)

            restrictedMask = Mat()
            Core.bitwise_and(tmp, docMask, restrictedMask)

            val coloredPixels = Core.countNonZero(restrictedMask)
            val proportion = coloredPixels.toDouble() / totalPixels.toDouble()
            if (proportion > proportionThreshold) {
                DocumentColorMode.COLOR
            } else {
                DocumentColorMode.GRAYSCALE
            }
        } finally {
            releaseMats(
                resizedImg, docMask, whiteBalanced, lab, chromaMat,
                colorMask, luminanceMask, tmp, restrictedMask
            )
            channels.forEach { it.release() }
        }
    }

    /**
     * FairScan 1:1 autoColorMode overload accepting Mask and Quad, returning ColorMode.
     */
    fun autoColorMode(
        img: Mat,
        mask: Mask,
        quad: com.veilframe.app.cv.geometry.Quad,
        chromaThreshold: Double = 17.5,
        proportionThreshold: Double = 0.0003,
        luminanceMin: Double = 40.0,
        luminanceMax: Double = 180.0
    ): ColorMode {
        val maskMat = if (mask is DocumentSegmentation) null else mask.toMat()
        val docMode = try {
            autoColorMode(
                img = img,
                quad = listOf(quad.topLeft.toCv(), quad.topRight.toCv(), quad.bottomRight.toCv(), quad.bottomLeft.toCv()),
                segmentation = mask as? DocumentSegmentation,
                chromaThreshold = chromaThreshold,
                proportionThreshold = proportionThreshold,
                luminanceMin = luminanceMin,
                luminanceMax = luminanceMax,
                externalMask = maskMat
            )
        } finally {
            maskMat?.release()
        }
        return if (docMode == DocumentColorMode.COLOR) ColorMode.COLOR else ColorMode.GRAYSCALE
    }

    private fun computeChroma(a: Mat, b: Mat): Mat {
        val aFloat = Mat()
        val bFloat = Mat()
        val aShifted = Mat()
        val bShifted = Mat()
        val chroma = Mat()
        try {
            a.convertTo(aFloat, CvType.CV_32F)
            b.convertTo(bFloat, CvType.CV_32F)
            Core.subtract(aFloat, Scalar(128.0), aShifted)
            Core.subtract(bFloat, Scalar(128.0), bShifted)
            Core.magnitude(aShifted, bShifted, chroma)
            return chroma
        } catch (t: Throwable) {
            chroma.release()
            throw t
        } finally {
            releaseMats(aFloat, bFloat, aShifted, bShifted)
        }
    }

    private fun createDocumentMask(
        workSize: Size,
        quad: List<Point>,
        scale: Double,
        segmentation: DocumentSegmentation?,
        externalMask: Mat? = null,
        borderInsetFraction: Double = 0.02,
    ): Mat {
        var quadMask: Mat? = null
        var pts: MatOfPoint? = null
        var kernel: Mat? = null
        var erodedQuadMask: Mat? = null
        var maskSource: Mat? = null
        var resizedMask: Mat? = null
        var combined: Mat? = null
        var transferred = false
        try {
            quadMask = Mat.zeros(workSize, CV_8UC1)
            val scaledPoints = quad.map { Point(it.x * scale, it.y * scale) }
            pts = MatOfPoint(*scaledPoints.toTypedArray())
            Imgproc.fillConvexPoly(quadMask, pts, Scalar(255.0))

            // Erode quad edges to exclude background bleeding
            val edgeLengths = listOf(
                kotlin.math.hypot(scaledPoints[0].x - scaledPoints[1].x, scaledPoints[0].y - scaledPoints[1].y),
                kotlin.math.hypot(scaledPoints[1].x - scaledPoints[2].x, scaledPoints[1].y - scaledPoints[2].y),
                kotlin.math.hypot(scaledPoints[2].x - scaledPoints[3].x, scaledPoints[2].y - scaledPoints[3].y),
                kotlin.math.hypot(scaledPoints[3].x - scaledPoints[0].x, scaledPoints[3].y - scaledPoints[0].y)
            )
            val minDim = edgeLengths.minOrNull() ?: 100.0
            var k = (minDim * borderInsetFraction).roundToInt().coerceIn(3, 31)
            if (k % 2 == 0) k += 1

            kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(k.toDouble(), k.toDouble()))
            erodedQuadMask = Mat()
            Imgproc.morphologyEx(quadMask, erodedQuadMask, Imgproc.MORPH_ERODE, kernel)

            maskSource = when {
                segmentation != null && CvRuntime.isNativeAvailable -> segmentation.toBinaryMat(0.5f)
                externalMask != null && !externalMask.empty() -> {
                    val binary = Mat()
                    try {
                        val threshold = if (externalMask.depth() == CvType.CV_8U) {
                            if (Core.minMaxLoc(externalMask).maxVal <= 1.0) 0.0 else 127.0
                        } else {
                            0.5
                        }
                        Imgproc.threshold(externalMask, binary, threshold, 255.0, Imgproc.THRESH_BINARY)
                        if (binary.type() != CvType.CV_8UC1) binary.convertTo(binary, CvType.CV_8UC1)
                        binary
                    } catch (t: Throwable) {
                        binary.release()
                        throw t
                    }
                }
                else -> null
            }
            if (maskSource != null) {
                resizedMask = Mat()
                Imgproc.resize(maskSource, resizedMask, workSize, 0.0, 0.0, Imgproc.INTER_NEAREST)
                combined = Mat()
                Core.bitwise_and(erodedQuadMask, resizedMask, combined)
                transferred = true
                return combined
            }

            transferred = true
            return erodedQuadMask
        } finally {
            pts?.release()
            releaseMats(quadMask, kernel, maskSource, resizedMask)
            if (!transferred) {
                releaseMats(erodedQuadMask, combined)
            } else if (combined != null) {
                erodedQuadMask?.release()
            }
        }
    }

    private fun applyGrayWorldToDocument(img: Mat, docMask: Mat): Mat {
        val nonZero = Core.countNonZero(docMask)
        if (nonZero == 0) return img.clone()

        val meanScalar = Core.mean(img, docMask)
        val meanB = meanScalar.`val`[0].coerceAtLeast(1e-6)
        val meanG = meanScalar.`val`[1].coerceAtLeast(1e-6)
        val meanR = meanScalar.`val`[2].coerceAtLeast(1e-6)

        val meanGray = (meanB + meanG + meanR) / 3.0
        val scaleB = meanGray / meanB
        val scaleG = meanGray / meanG
        val scaleR = meanGray / meanR

        val srcBgr = Mat()
        val imgF = Mat()
        val scaledF = Mat()
        val scaled8 = Mat()
        val scaledOut = Mat()
        var result: Mat? = null
        var transferred = false
        try {
            if (img.channels() == 4) Imgproc.cvtColor(img, srcBgr, Imgproc.COLOR_BGRA2BGR)
            else img.copyTo(srcBgr)
            srcBgr.convertTo(imgF, CvType.CV_32FC3)
            val scales = Scalar(scaleB, scaleG, scaleR)
            Core.multiply(imgF, scales, scaledF)
            scaledF.convertTo(scaled8, CvType.CV_8UC3)
            if (img.channels() == 4) Imgproc.cvtColor(scaled8, scaledOut, Imgproc.COLOR_BGR2BGRA)
            else scaled8.copyTo(scaledOut)
            result = img.clone()
            scaledOut.copyTo(result, docMask)
            transferred = true
            return result
        } finally {
            releaseMats(srcBgr, imgF, scaledF, scaled8, scaledOut)
            if (!transferred) {
                result?.release()
            }
        }
    }

    private fun releaseMats(vararg mats: Mat?) {
        for (mat in mats) {
            mat?.release()
        }
    }
}
