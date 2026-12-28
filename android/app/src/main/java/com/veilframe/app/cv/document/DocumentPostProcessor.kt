package com.veilframe.app.cv.document

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * State-of-the-art document enhancement algorithms ported and adapted from FairScan.
 *
 * Implements:
 * 1. Multi-scale Retinex on L channel in Lab space with percentile normalization for Color mode.
 *    Flattens shadows and illumination variation without shifting document colors or washing out ink.
 * 2. Log-space Retinex with exp() tone compensation, white stretching, and bilateral smoothing for Grayscale.
 * 3. Sauvola local dynamic binarization with flatFill hole protection for crisp Black & White text,
 *    preventing solid black headers/logos from turning white in the center.
 */
enum class ColorMode {
    COLOR,
    GRAYSCALE,
    BLACK_AND_WHITE,
}

fun enhanceCapturedImage(img: Mat, colorMode: ColorMode, maxPixels: Long = 0L): Mat {
    return when (colorMode) {
        ColorMode.COLOR -> DocumentPostProcessor.multiScaleRetinexOnL(img)
        ColorMode.GRAYSCALE -> DocumentPostProcessor.enhanceGrayscaleImage(img)
        ColorMode.BLACK_AND_WHITE -> DocumentPostProcessor.binarizeDocument(img, maxPixels)
    }
}

object DocumentPostProcessor {

    /**
     * Color document enhancement using multi-scale Retinex strictly on the Lab L channel.
     * Preserves chrominance (a and b channels) while flattening harsh shadows and balancing contrast.
     */
    fun multiScaleRetinexOnL(src: Mat): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L) {
            return if (src.nativeObj != 0L) src.clone() else src
        }

        val is4Channel = src.channels() == 4
        val bgrRaw = Mat()
        if (is4Channel) {
            Imgproc.cvtColor(src, bgrRaw, Imgproc.COLOR_BGRA2BGR)
        } else if (src.channels() == 1) {
            Imgproc.cvtColor(src, bgrRaw, Imgproc.COLOR_GRAY2BGR)
        } else {
            src.copyTo(bgrRaw)
        }
        // FairScan WhiteBalance: bright-paper median + CIELab top-chroma smoothstep ramp
        val bgr = applyPaperWhiteBalance(bgrRaw)
        bgrRaw.release()

        val lab = Mat()
        Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)
        bgr.release()

        val labChannels = ArrayList<Mat>(3)
        Core.split(lab, labChannels)
        val l = labChannels[0] // CV_8U [0..255]

        val lFloat = Mat()
        l.convertTo(lFloat, CvType.CV_32F)
        Core.add(lFloat, Scalar(1.0), lFloat)

        // Downscale for efficient multi-scale filtering
        val scaleFactor = 2.0
        val smallSize = Size(
            max(1.0, lFloat.cols() / scaleFactor),
            max(1.0, lFloat.rows() / scaleFactor)
        )
        val lSmall = Mat()
        Imgproc.resize(lFloat, lSmall, smallSize, 0.0, 0.0, Imgproc.INTER_AREA)

        val logLSmall = Mat()
        Core.log(lSmall, logLSmall)
        lSmall.release()

        val maxDimSmall = max(smallSize.width, smallSize.height)
        val kernelSizes = listOf(
            maxDimSmall / 80.0,
            maxDimSmall / 10.0,
            maxDimSmall / 2.0,
        )

        val weight = 1.0 / kernelSizes.size
        val retinexSmall = Mat.zeros(smallSize, CvType.CV_32F)
        val blurLog = Mat()
        val diff = Mat()

        for (ks in kernelSizes) {
            val k = ks.toInt().coerceAtLeast(3) or 1
            Imgproc.boxFilter(logLSmall, blurLog, -1, Size(k.toDouble(), k.toDouble()))
            Core.subtract(logLSmall, blurLog, diff)
            Core.addWeighted(retinexSmall, 1.0, diff, weight, 0.0, retinexSmall)
        }
        logLSmall.release()
        blurLog.release()
        diff.release()

        // Normalize Retinex relative to [0..1]
        val minMax = Core.minMaxLoc(retinexSmall)
        val retinexNormSmall = Mat()
        Core.subtract(retinexSmall, Scalar(minMax.minVal), retinexNormSmall)
        retinexSmall.release()

        val range = minMax.maxVal - minMax.minVal
        if (range > 1e-6) {
            Core.multiply(retinexNormSmall, Scalar(1.0 / range), retinexNormSmall)
        }

        // Upscale Retinex back to full resolution
        val retinexNorm = Mat()
        Imgproc.resize(retinexNormSmall, retinexNorm, lFloat.size(), 0.0, 0.0, Imgproc.INTER_CUBIC)
        retinexNormSmall.release()

        // Re-center around original luminance
        val lOriginalFloat = Mat()
        l.convertTo(lOriginalFloat, CvType.CV_32F)
        lFloat.release()

        val meanL = Core.mean(lOriginalFloat).`val`[0]
        val amplitude = 60.0

        val correctedL = Mat()
        Core.multiply(retinexNorm, Scalar(amplitude), correctedL)
        retinexNorm.release()
        Core.add(correctedL, Scalar(meanL - amplitude / 2.0), correctedL)

        // Blend with original L (alpha = 0.6)
        val alpha = 0.6
        Core.addWeighted(lOriginalFloat, 1.0 - alpha, correctedL, alpha, 0.0, correctedL)

        // Contrast restoration with percentiles
        val (pLowOrig, _) = percentiles(lOriginalFloat, 0.001, 0.995)
        val (pLow, pHigh) = percentiles(correctedL, 0.001, 0.995)
        lOriginalFloat.release()

        val targetLow = min(pLow, pLowOrig)
        val targetHigh = 245.0
        val scale = (targetHigh - targetLow) / (pHigh - pLow + 1e-6)

        Core.subtract(correctedL, Scalar(pLow), correctedL)
        Core.multiply(correctedL, Scalar(scale), correctedL)
        Core.add(correctedL, Scalar(targetLow), correctedL)

        Core.min(correctedL, Scalar(255.0), correctedL)
        Core.max(correctedL, Scalar(0.0), correctedL)

        correctedL.convertTo(labChannels[0], CvType.CV_8U)
        correctedL.release()

        Core.merge(labChannels, lab)
        labChannels.forEach { it.release() }

        val resultBgr = Mat()
        Imgproc.cvtColor(lab, resultBgr, Imgproc.COLOR_Lab2BGR)
        lab.release()

        if (is4Channel) {
            val resultBgra = Mat()
            Imgproc.cvtColor(resultBgr, resultBgra, Imgproc.COLOR_BGR2BGRA)
            resultBgr.release()
            return resultBgra
        }
        return resultBgr
    }

    /**
     * Clean-room crisp document enhancement (Apache-2.0 OpenCV 5.1.0 math):
     * 1. Estimates smooth illumination envelope on a downscaled copy via morphological close
     *    followed by Gaussian blur (ignores ink strokes and small show-through rings).
     * 2. Divides luminance by the envelope to flatten uneven shadows and vignette.
     * 3. Applies an adaptive soft white-point Hermite/gamma LUT so paper grain and faint
     *    reverse-page bleed-through fade smoothly to pure white (255) while preserving
     *    anti-aliased stroke edges and thin ruling lines (no jagged binary thresholding).
     * 4. When [preserveInkColor] is true, gates attenuated YCrCb chrominance strictly onto
     *    darker ink pixels so white paper stays neutral (255,255,255) while blue pen,
     *    stamps, and signatures retain subtle natural color.
     */
    fun enhanceCrispDocument(src: Mat, preserveInkColor: Boolean = false): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }

        val is4Channel = src.channels() == 4
        val is1Channel = src.channels() == 1
        val bgr = Mat()
        val gray = Mat()
        val small = Mat()
        val bgSmall = Mat()
        val bg = Mat()
        val grayF = Mat()
        val flatGrayF = Mat()
        val flatGrayU8 = Mat()
        val lut = Mat(1, 256, CvType.CV_8UC1)
        val outGray = Mat()
        try {
            when {
                is4Channel -> {
                    Imgproc.cvtColor(src, bgr, Imgproc.COLOR_BGRA2BGR)
                    Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
                }
                is1Channel -> {
                    src.copyTo(gray)
                    Imgproc.cvtColor(gray, bgr, Imgproc.COLOR_GRAY2BGR)
                }
                else -> {
                    src.copyTo(bgr)
                    Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
                }
            }

            // Step 1: Smooth illumination envelope at <= 640px working edge.
            val maxDim = max(gray.cols(), gray.rows()).toDouble()
            val workScale = min(1.0, 640.0 / max(1.0, maxDim))
            val sw = max(1.0, (gray.cols() * workScale).roundToInt().toDouble())
            val sh = max(1.0, (gray.rows() * workScale).roundToInt().toDouble())
            Imgproc.resize(gray, small, Size(sw, sh), 0.0, 0.0, Imgproc.INTER_AREA)

            val smallMax = max(sw, sh)
            val kClose = (smallMax * 0.025).roundToInt().coerceIn(9, 27) or 1
            val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kClose.toDouble(), kClose.toDouble()))
            try {
                Imgproc.morphologyEx(small, bgSmall, Imgproc.MORPH_CLOSE, closeKernel)
            } finally {
                closeKernel.release()
            }
            val kBlur = (smallMax * 0.055).roundToInt().coerceIn(15, 51) or 1
            Imgproc.GaussianBlur(bgSmall, bgSmall, Size(kBlur.toDouble(), kBlur.toDouble()), 0.0)
            Imgproc.resize(bgSmall, bg, gray.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)

            // Step 2: Illumination division normalization.
            gray.convertTo(grayF, CvType.CV_32F)
            val bgF = Mat()
            try {
                bg.convertTo(bgF, CvType.CV_32F)
                Core.max(bgF, Scalar(12.0), bgF)
                Core.divide(grayF, bgF, flatGrayF, 255.0)
            } finally {
                bgF.release()
            }
            Core.min(flatGrayF, Scalar(255.0), flatGrayF)
            Core.max(flatGrayF, Scalar(0.0), flatGrayF)
            flatGrayF.convertTo(flatGrayU8, CvType.CV_8U)

            // Step 3: Adaptive soft white-point Hermite/gamma LUT.
            val q = quantiles(flatGrayF, doubleArrayOf(0.01, 0.50, 0.85))
            val (bPt, wPt) = computeCrispTonePoints(p01 = q[0], p50 = q[1], p85 = q[2])
            if (wPt - bPt < 25.0) {
                flatGrayU8.copyTo(outGray)
            } else {
                val lutData = buildCrispToneLut(blackPoint = bPt, whitePoint = wPt, gamma = 1.25)
                lut.put(0, 0, lutData)
                Core.LUT(flatGrayU8, lut, outGray)
            }

            if (!preserveInkColor || is1Channel) {
                val result = Mat()
                when {
                    is4Channel -> Imgproc.cvtColor(outGray, result, Imgproc.COLOR_GRAY2BGRA)
                    is1Channel -> outGray.copyTo(result)
                    else -> Imgproc.cvtColor(outGray, result, Imgproc.COLOR_GRAY2BGR)
                }
                return result
            }

            // Step 4: YCrCb dark-ink chroma preservation (pure neutral paper at whitePoint..255).
            val ycrcb = Mat()
            val outBgr = Mat()
            val planes = ArrayList<Mat>(3)
            val crF = Mat()
            val cbF = Mat()
            val gate = Mat()
            val oneMinusGate = Mat()
            val invSpan = 1.0 / max(1.0, wPt - 105.0)
            try {
                Imgproc.cvtColor(bgr, ycrcb, Imgproc.COLOR_BGR2YCrCb)
                Core.split(ycrcb, planes)
                // gate = smoothstep(clamp((flatGray - 105) / (wPt - 105), 0, 1))
                Core.subtract(flatGrayF, Scalar(105.0), gate)
                Core.multiply(gate, Scalar(invSpan), gate)
                Core.min(gate, Scalar(1.0), gate)
                Core.max(gate, Scalar(0.0), gate)
                val gateSq = Mat()
                val threeMinusTwo = Mat()
                try {
                    Core.multiply(gate, gate, gateSq)
                    Core.multiply(gate, Scalar(-2.0), threeMinusTwo)
                    Core.add(threeMinusTwo, Scalar(3.0), threeMinusTwo)
                    Core.multiply(gateSq, threeMinusTwo, gate)
                } finally {
                    gateSq.release()
                    threeMinusTwo.release()
                }
                Core.multiply(gate, Scalar(-0.75), oneMinusGate)
                Core.add(oneMinusGate, Scalar(0.75), oneMinusGate)

                planes[1].convertTo(crF, CvType.CV_32F)
                planes[2].convertTo(cbF, CvType.CV_32F)
                Core.subtract(crF, Scalar(128.0), crF)
                Core.subtract(cbF, Scalar(128.0), cbF)
                Core.multiply(crF, oneMinusGate, crF)
                Core.multiply(cbF, oneMinusGate, cbF)
                Core.add(crF, Scalar(128.0), crF)
                Core.add(cbF, Scalar(128.0), cbF)
                Core.min(crF, Scalar(255.0), crF)
                Core.max(crF, Scalar(0.0), crF)
                Core.min(cbF, Scalar(255.0), cbF)
                Core.max(cbF, Scalar(0.0), cbF)

                outGray.copyTo(planes[0])
                crF.convertTo(planes[1], CvType.CV_8U)
                cbF.convertTo(planes[2], CvType.CV_8U)
                Core.merge(planes, ycrcb)
                Imgproc.cvtColor(ycrcb, outBgr, Imgproc.COLOR_YCrCb2BGR)

                if (is4Channel) {
                    val resultBgra = Mat()
                    Imgproc.cvtColor(outBgr, resultBgra, Imgproc.COLOR_BGR2BGRA)
                    outBgr.release()
                    return resultBgra
                }
                return outBgr
            } finally {
                ycrcb.release()
                planes.forEach { it.release() }
                crF.release()
                cbF.release()
                gate.release()
                oneMinusGate.release()
            }
        } finally {
            bgr.release()
            gray.release()
            small.release()
            bgSmall.release()
            bg.release()
            grayF.release()
            flatGrayF.release()
            flatGrayU8.release()
            lut.release()
            outGray.release()
        }
    }

    /**
     * Pure-Kotlin adaptive tone points for [enhanceCrispDocument].
     * Light paper and faint show-through sit near 215..255 after illumination division;
     * ink strokes sit below ~140. Clamps safely across blank, dim, and high-contrast pages.
     */
    internal fun computeCrispTonePoints(p01: Double, p50: Double, p85: Double): Pair<Double, Double> {
        val whitePoint = if (p50 > 225.0) {
            min(222.0, p50 - 18.0).coerceIn(195.0, 232.0)
        } else {
            (p85 - 24.0).coerceIn(195.0, 238.0)
        }
        val blackPoint = max(42.0, p01 * 0.7).coerceIn(18.0, 85.0)
        return blackPoint to whitePoint
    }

    /** Pure-Kotlin monotonic 256-entry soft white-clipping Hermite/gamma LUT. */
    internal fun buildCrispToneLut(blackPoint: Double, whitePoint: Double, gamma: Double = 1.25): ByteArray {
        val span = max(1.0, whitePoint - blackPoint)
        return ByteArray(256) { i ->
            val t = ((i - blackPoint) / span).coerceIn(0.0, 1.0)
            val tg = Math.pow(t, gamma)
            val ts = tg * tg * (3.0 - 2.0 * tg)
            val out = (0.55 * tg + 0.45 * ts).coerceIn(0.0, 1.0) * 255.0
            out.roundToInt().coerceIn(0, 255).toByte()
        }
    }

    /**
     * Estimates document sharpness using Laplacian variance on a bounded grayscale image.
     * Higher values indicate crisper text edges; values below ~40–60 on normal text pages
     * generally indicate motion blur or defocus. Returns -1.0 when native OpenCV is unavailable.
     */
    fun estimateSharpness(src: Mat): Double {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return -1.0
        }
        val gray = Mat()
        val small = Mat()
        val lap = Mat()
        val mean = org.opencv.core.MatOfDouble()
        val std = org.opencv.core.MatOfDouble()
        return try {
            when (src.channels()) {
                4 -> Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGRA2GRAY)
                3 -> Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY)
                else -> src.copyTo(gray)
            }
            val maxDim = max(gray.cols(), gray.rows()).toDouble()
            if (maxDim > 800.0) {
                val sc = 800.0 / maxDim
                Imgproc.resize(
                    gray,
                    small,
                    Size(max(1.0, gray.cols() * sc), max(1.0, gray.rows() * sc)),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA,
                )
            } else {
                gray.copyTo(small)
            }
            Imgproc.Laplacian(small, lap, CvType.CV_64F)
            Core.meanStdDev(lap, mean, std)
            val s = std.toArray().firstOrNull() ?: 0.0
            s * s
        } finally {
            gray.release()
            small.release()
            lap.release()
            mean.release()
            std.release()
        }
    }

    /**
     * Clean-room ink-saving document scan: starts from pure-white illumination-flattened
     * grayscale and lifts dark ink toward economical charcoal via a monotonic concave LUT
     * so printed text stays crisp while using substantially less toner.
     */
    fun enhanceInkSaving(src: Mat, inkFloor: Int = 58, gamma: Double = 0.65): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }
        val crisp = enhanceCrispDocument(src, preserveInkColor = false)
        val gray = Mat()
        val lut = Mat(1, 256, CvType.CV_8UC1)
        val mapped = Mat()
        return try {
            when (crisp.channels()) {
                4 -> Imgproc.cvtColor(crisp, gray, Imgproc.COLOR_BGRA2GRAY)
                3 -> Imgproc.cvtColor(crisp, gray, Imgproc.COLOR_BGR2GRAY)
                else -> crisp.copyTo(gray)
            }
            lut.put(0, 0, buildInkSavingLut(inkFloor = inkFloor, gamma = gamma))
            Core.LUT(gray, lut, mapped)
            val result = Mat()
            when {
                src.channels() == 4 -> Imgproc.cvtColor(mapped, result, Imgproc.COLOR_GRAY2BGRA)
                src.channels() == 3 -> Imgproc.cvtColor(mapped, result, Imgproc.COLOR_GRAY2BGR)
                else -> mapped.copyTo(result)
            }
            result
        } finally {
            crisp.release()
            gray.release()
            lut.release()
            mapped.release()
        }
    }

    /** Pure-Kotlin monotonic 256-entry LUT lifting dark ink while keeping paper at 255. */
    internal fun buildInkSavingLut(inkFloor: Int = 58, gamma: Double = 0.65): ByteArray {
        val floor = inkFloor.coerceIn(0, 140).toDouble()
        val span = 255.0 - floor
        return ByteArray(256) { i ->
            val t = (i / 255.0).coerceIn(0.0, 1.0)
            val out = if (i == 255) 255.0 else floor + span * Math.pow(t, gamma)
            out.roundToInt().coerceIn(0, 255).toByte()
        }
    }

    /** Tuned edge-gated unsharp parameters selected by [computeAdaptiveSharpParams]. */
    data class AdaptiveSharpParams(
        val amount: Double,
        val sigma: Double,
        val edgeThreshold: Double,
    )

    internal val DEFAULT_SHARP_PARAMS = AdaptiveSharpParams(
        amount = 0.65,
        sigma = 1.0,
        edgeThreshold = 10.0,
    )

    /**
     * Pure, unit-testable blur-adaptive unsharp parameter selector backed by [com.veilframe.app.cv.analysis.BlurAnalyzer].
     *
     * - Sharp pages (`laplacianVar >= 280`) stay at gentle baseline `(0.65, 1.0, 10.0)`.
     * - Defocused pages smoothly ramp toward `(1.75, 1.70, 4.0)` (calibrated on synthetic +
     *   real printed/handwritten scans; zero tiling or checkerboard artifacts).
     * - Directional motion blur (high Sobel anisotropy) damps the boost so horizontal/vertical
     *   smear edges do not accumulate harsh ringing halos.
     */
    internal fun computeAdaptiveSharpParams(
        rawMetrics: com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics,
        baseAmount: Double = DEFAULT_SHARP_PARAMS.amount,
        baseSigma: Double = DEFAULT_SHARP_PARAMS.sigma,
        baseThreshold: Double = DEFAULT_SHARP_PARAMS.edgeThreshold,
    ): AdaptiveSharpParams {
        val lapVar = rawMetrics.varianceOfLaplacian
        val gx = rawMetrics.gradientEnergyX
        val gy = rawMetrics.gradientEnergyY
        if (!lapVar.isFinite() || lapVar < 0.0 || (gx + gy) < 1.0) {
            return AdaptiveSharpParams(baseAmount, baseSigma, baseThreshold)
        }
        val report = com.veilframe.app.cv.analysis.BlurAnalyzer.combine(rawMetrics)
        // Skip boost on pages already scored SHARP unless Laplacian variance itself dipped low.
        if (lapVar >= 280.0) {
            return AdaptiveSharpParams(baseAmount, baseSigma, baseThreshold)
        }
        val blurRatio = ((280.0 - lapVar) / (280.0 - 45.0)).coerceIn(0.0, 1.0)
        val maxDir = max(gx, gy)
        val anisotropy = if (maxDir <= 1e-9) 0.0 else kotlin.math.abs(gx - gy) / maxDir
        // High anisotropy indicates directional motion blur rather than isotropic defocus.
        val motionDamp = (1.0 - 0.7 * max(0.0, anisotropy - 0.25) / 0.55).coerceIn(0.35, 1.0)
        // Ensure BlurAnalyzer's combined score agrees the page is not crisp before aggressive boost.
        val effective = (blurRatio * motionDamp * if (report.sharpnessScore >= 95) 0.0 else 1.0).coerceIn(0.0, 1.0)
        return AdaptiveSharpParams(
            amount = baseAmount + (1.75 - baseAmount) * effective,
            sigma = baseSigma + (1.7 - baseSigma) * effective,
            edgeThreshold = baseThreshold - (baseThreshold - 4.0) * effective,
        )
    }

    /**
     * General-purpose blur-adaptive edge-gated unsharp deblur/sharpening for documents.
     * Operates directly on [src] luminance (preserving chroma/hue on color images and white
     * paper neutrality) using [com.veilframe.app.cv.analysis.BlurAnalyzer] and directional
     * gradient anisotropy damping on a bounded working copy (`<= 800 px`).
     */
    fun applyAdaptiveUnblur(
        src: Mat,
        preserveInkColor: Boolean = true,
        amount: Double = DEFAULT_SHARP_PARAMS.amount,
        sigma: Double = DEFAULT_SHARP_PARAMS.sigma,
        edgeThreshold: Double = DEFAULT_SHARP_PARAMS.edgeThreshold,
        adaptiveToBlur: Boolean = true,
    ): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }
        val is4Channel = src.channels() == 4
        val is1Channel = src.channels() == 1
        val bgr = Mat()
        val ycrcb = Mat()
        val planes = ArrayList<Mat>(3)
        val yF = Mat()
        val blurF = Mat()
        val detail = Mat()
        val absDetail = Mat()
        val gate = Mat()
        val boost = Mat()
        val outY = Mat()
        return try {
            val lumaSrc: Mat
            if (!preserveInkColor || is1Channel) {
                when (src.channels()) {
                    4 -> Imgproc.cvtColor(src, bgr, Imgproc.COLOR_BGRA2BGR)
                    3 -> src.copyTo(bgr)
                    else -> src.copyTo(bgr)
                }
                if (bgr.channels() == 3) {
                    val g = Mat()
                    Imgproc.cvtColor(bgr, g, Imgproc.COLOR_BGR2GRAY)
                    lumaSrc = g
                } else {
                    lumaSrc = bgr.clone()
                }
            } else {
                if (is4Channel) Imgproc.cvtColor(src, bgr, Imgproc.COLOR_BGRA2BGR) else src.copyTo(bgr)
                Imgproc.cvtColor(bgr, ycrcb, Imgproc.COLOR_BGR2YCrCb)
                Core.split(ycrcb, planes)
                lumaSrc = planes[0].clone()
            }
            try {
                val chosen = if (adaptiveToBlur) {
                    val small = Mat()
                    try {
                        val maxDim = max(lumaSrc.cols(), lumaSrc.rows()).toDouble()
                        if (maxDim > 800.0) {
                            val sc = 800.0 / maxDim
                            Imgproc.resize(
                                lumaSrc,
                                small,
                                Size(max(1.0, lumaSrc.cols() * sc), max(1.0, lumaSrc.rows() * sc)),
                                0.0,
                                0.0,
                                Imgproc.INTER_AREA,
                            )
                        } else {
                            lumaSrc.copyTo(small)
                        }
                        val lapVar = estimateSharpness(small)
                        val (gx, gy) = com.veilframe.app.cv.edges.EdgeDetector.directionalGradientEnergy(small)
                        val raw = com.veilframe.app.cv.analysis.BlurAnalyzer.RawMetrics(
                            varianceOfLaplacian = lapVar.coerceAtLeast(0.0),
                            gradientEnergy = (gx + gy) / 2.0,
                            tenengrad = gx * gx + gy * gy,
                            gradientEnergyX = gx,
                            gradientEnergyY = gy,
                        )
                        computeAdaptiveSharpParams(raw, amount, sigma, edgeThreshold)
                    } finally {
                        small.release()
                    }
                } else {
                    AdaptiveSharpParams(amount, sigma, edgeThreshold)
                }

                lumaSrc.convertTo(yF, CvType.CV_32F)
                Imgproc.GaussianBlur(yF, blurF, Size(0.0, 0.0), chosen.sigma)
                Core.subtract(yF, blurF, detail)
                Core.absdiff(yF, blurF, absDetail)
                Core.subtract(absDetail, Scalar(chosen.edgeThreshold), gate)
                Core.multiply(gate, Scalar(1.0 / 16.0), gate)
                Core.min(gate, Scalar(1.0), gate)
                Core.max(gate, Scalar(0.0), gate)
                Core.multiply(detail, gate, boost)
                Core.addWeighted(yF, 1.0, boost, chosen.amount, 0.0, yF)
                Core.min(yF, Scalar(255.0), yF)
                Core.max(yF, Scalar(0.0), yF)
                yF.convertTo(outY, CvType.CV_8U)
            } finally {
                lumaSrc.release()
            }

            val result = Mat()
            if (!preserveInkColor || is1Channel) {
                when {
                    is4Channel -> Imgproc.cvtColor(outY, result, Imgproc.COLOR_GRAY2BGRA)
                    is1Channel -> outY.copyTo(result)
                    else -> Imgproc.cvtColor(outY, result, Imgproc.COLOR_GRAY2BGR)
                }
            } else {
                outY.copyTo(planes[0])
                Core.merge(planes, ycrcb)
                val outBgr = Mat()
                try {
                    Imgproc.cvtColor(ycrcb, outBgr, Imgproc.COLOR_YCrCb2BGR)
                    if (is4Channel) Imgproc.cvtColor(outBgr, result, Imgproc.COLOR_BGR2BGRA) else outBgr.copyTo(result)
                } finally {
                    outBgr.release()
                }
            }
            result
        } finally {
            bgr.release()
            ycrcb.release()
            planes.forEach { it.release() }
            yF.release()
            blurF.release()
            detail.release()
            absDetail.release()
            gate.release()
            boost.release()
            outY.release()
        }
    }

    /**
     * Clean-room blur-adaptive edge-gated unsharp sharpening on top of [enhanceCrispDocument].
     * Delegates the adaptive deblur pass to [applyAdaptiveUnblur].
     */
    fun enhanceSharpText(
        src: Mat,
        preserveInkColor: Boolean = true,
        amount: Double = DEFAULT_SHARP_PARAMS.amount,
        sigma: Double = DEFAULT_SHARP_PARAMS.sigma,
        edgeThreshold: Double = DEFAULT_SHARP_PARAMS.edgeThreshold,
        adaptiveToBlur: Boolean = true,
    ): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }
        val crisp = enhanceCrispDocument(src, preserveInkColor = preserveInkColor)
        return try {
            applyAdaptiveUnblur(
                src = crisp,
                preserveInkColor = preserveInkColor,
                amount = amount,
                sigma = sigma,
                edgeThreshold = edgeThreshold,
                adaptiveToBlur = adaptiveToBlur,
            )
        } finally {
            crisp.release()
        }
    }

    /**
     * Grayscale document enhancement using clean-room morphological illumination division
     * and soft white-point clipping to eliminate shadows and faint show-through while
     * keeping smooth anti-aliased strokes.
     */
    fun enhanceGrayscaleImage(img: Mat): Mat = enhanceCrispDocument(img, preserveInkColor = false)

    /**
     * Crisp black-and-white binarization using Wolf-Jolion dynamic local thresholding
     * with flatFill protection, hole filling, and connected-component tiny-speckle removal.
     */
    fun binarizeDocument(img: Mat, upscaleTo: Long = 0L): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || img.nativeObj == 0L) {
            return if (img.nativeObj != 0L) img.clone() else img
        }

        val flattened = flattenedGrayscale(img)
        val gray = upscaleToPixels(flattened, upscaleTo)
        flattened.release()
        val window = sauvolaWindow(max(gray.cols(), gray.rows()))

        val src = Mat()
        gray.convertTo(src, CvType.CV_32F)
        gray.release()

        val binary = sauvolaThreshold(src, window)
        val fill = flatFill(src, window)
        src.release()

        // Protect solid flat fills from turning white
        Core.subtract(binary, fill, binary)
        fillHoles(binary, fill, window)
        fill.release()
        removeTinySpeckles(binary)

        val is4Channel = img.channels() == 4
        val result = Mat()
        if (is4Channel) {
            Imgproc.cvtColor(binary, result, Imgproc.COLOR_GRAY2BGRA)
        } else if (img.channels() == 3) {
            Imgproc.cvtColor(binary, result, Imgproc.COLOR_GRAY2BGR)
        } else {
            binary.copyTo(result)
        }
        binary.release()
        return result
    }

    /**
     * Removes isolated tiny dark dust speckles on white binary documents via
     * 8-connected component stats (`area <= maxAreaPx && w <= maxBoxDimPx && h <= maxBoxDimPx`).
     * Preserves punctuation, diacritics, and thin glyph strokes.
     */
    private fun removeTinySpeckles(binary: Mat, maxAreaPx: Int = 4, maxBoxDimPx: Int = 3) {
        if (binary.empty() || binary.type() != CvType.CV_8UC1) return
        val inv = Mat()
        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        try {
            Core.bitwise_not(binary, inv)
            val numLabels = Imgproc.connectedComponentsWithStats(inv, labels, stats, centroids, 8, CvType.CV_32S)
            if (numLabels <= 1) return
            val statsCols = stats.cols()
            val statsBuf = IntArray(numLabels * statsCols)
            stats.get(0, 0, statsBuf)
            val remove = BooleanArray(numLabels)
            var anyRemove = false
            for (lbl in 1 until numLabels) {
                val off = lbl * statsCols
                val w = statsBuf[off + Imgproc.CC_STAT_WIDTH]
                val h = statsBuf[off + Imgproc.CC_STAT_HEIGHT]
                val area = statsBuf[off + Imgproc.CC_STAT_AREA]
                if (area <= maxAreaPx && w <= maxBoxDimPx && h <= maxBoxDimPx) {
                    remove[lbl] = true
                    anyRemove = true
                }
            }
            if (!anyRemove) return
            val count = binary.rows() * binary.cols()
            val labelsBuf = IntArray(count)
            val binBuf = ByteArray(count)
            labels.get(0, 0, labelsBuf)
            binary.get(0, 0, binBuf)
            for (i in 0 until count) {
                val lbl = labelsBuf[i]
                if (lbl > 0 && remove[lbl]) {
                    binBuf[i] = 255.toByte()
                }
            }
            binary.put(0, 0, binBuf)
        } finally {
            inv.release()
            labels.release()
            stats.release()
            centroids.release()
        }
    }

    private fun flattenedGrayscale(img: Mat): Mat {
        val gray = Mat()
        when (img.channels()) {
            4 -> Imgproc.cvtColor(img, gray, Imgproc.COLOR_BGRA2GRAY)
            3 -> Imgproc.cvtColor(img, gray, Imgproc.COLOR_BGR2GRAY)
            else -> img.copyTo(gray)
        }

        val maxDim = max(gray.cols(), gray.rows()).toDouble()
        val imgFloat = Mat()
        gray.convertTo(imgFloat, CvType.CV_32F)
        Core.add(imgFloat, Scalar(1.0), imgFloat)

        val logImg = Mat()
        Core.log(imgFloat, logImg)

        val kernelSizes = listOf(maxDim / 6.0, maxDim / 50.0)
        val weight = 1.0 / kernelSizes.size
        val retinex = Mat.zeros(gray.size(), CvType.CV_32F)
        val blur = Mat()
        val logBlur = Mat()
        val diff = Mat()

        for (ks in kernelSizes) {
            val k = ks.toInt().coerceAtLeast(3) or 1
            Imgproc.boxFilter(imgFloat, blur, -1, Size(k.toDouble(), k.toDouble()))
            Core.add(blur, Scalar(1.0), blur)
            Core.log(blur, logBlur)
            Core.subtract(logImg, logBlur, diff)
            Core.addWeighted(retinex, 1.0, diff, weight, 0.0, retinex)
        }
        imgFloat.release()
        logImg.release()
        blur.release()
        logBlur.release()
        diff.release()

        // exp() tone compensation
        val retinexExp = Mat()
        Core.exp(retinex, retinexExp)
        retinex.release()

        val (pLow, pHigh) = percentiles(retinexExp, 0.004, 0.99)
        val normalized = Mat()
        Core.subtract(retinexExp, Scalar(pLow), normalized)
        retinexExp.release()

        val scale = if (pHigh > pLow) 255.0 / (pHigh - pLow) else 1.0
        Core.multiply(normalized, Scalar(scale), normalized)
        Core.min(normalized, Scalar(255.0), normalized)
        Core.max(normalized, Scalar(0.0), normalized)

        val result8u = Mat()
        normalized.convertTo(result8u, CvType.CV_8U)
        normalized.release()

        // Stretch toward white
        val hist = Mat()
        val channels = MatOfInt(0)
        val maskEmpty = Mat()
        val histSize = MatOfInt(256)
        val histRange = MatOfFloat(0f, 256f)
        val bins = try {
            Imgproc.calcHist(ArrayList(listOf(result8u)), channels, maskEmpty, hist, histSize, histRange)
            readHistogramBins256(hist)
        } finally {
            channels.release()
            maskEmpty.release()
            histSize.release()
            histRange.release()
            hist.release()
        }

        var modeVal = 220
        var modeCount = 0.0
        for (i in 180 until 256) {
            val c = bins[i].toDouble()
            if (c > modeCount) {
                modeCount = c
                modeVal = i
            }
        }

        val stretched8u = Mat()
        if (modeVal >= 254) {
            val grayF = Mat()
            gray.convertTo(grayF, CvType.CV_32F)
            val (gLow, gHigh) = percentiles(grayF, 0.01, 0.99)
            Core.subtract(grayF, Scalar(gLow), grayF)
            Core.multiply(grayF, Scalar(255.0 / (gHigh - gLow + 1e-6)), grayF)
            Core.min(grayF, Scalar(255.0), grayF)
            Core.max(grayF, Scalar(0.0), grayF)
            grayF.convertTo(stretched8u, CvType.CV_8U)
            grayF.release()
        } else {
            val stretchedF = Mat()
            result8u.convertTo(stretchedF, CvType.CV_32F)
            Core.multiply(stretchedF, Scalar(255.0 / modeVal), stretchedF)
            Core.min(stretchedF, Scalar(255.0), stretchedF)
            stretchedF.convertTo(stretched8u, CvType.CV_8U)
            stretchedF.release()
        }
        result8u.release()
        gray.release()

        // Bilateral denoising: smooths background texture while preserving character edges
        val denoised = Mat()
        Imgproc.bilateralFilter(stretched8u, denoised, 9, 20.0, 10.0)
        stretched8u.release()
        return denoised
    }

    private const val WOLF_K = 0.25

    /**
     * Clean-room Wolf-Jolion adaptive thresholding (C. Wolf & J.-M. Jolion, 2003, IJDAR):
     * `T(x, y) = (1 - k) * m + k * M + k * (s / R) * (m - M)` where `M` is global minimum
     * intensity and `R` is maximum local standard deviation. Suppresses speckle noise in
     * uniform low-contrast paper areas better than fixed-R Sauvola.
     */
    private fun sauvolaThreshold(src: Mat, window: Int): Mat {
        val windowSize = Size(window.toDouble(), window.toDouble())
        val mean = Mat()
        val squares = Mat()
        val deviation = Mat()
        val meanSquared = Mat()
        val threshold = Mat()
        val binary = Mat()
        try {
            Imgproc.boxFilter(src, mean, CvType.CV_32F, windowSize)
            Core.multiply(src, src, squares)
            Imgproc.boxFilter(squares, deviation, CvType.CV_32F, windowSize)
            Core.multiply(mean, mean, meanSquared)
            Core.subtract(deviation, meanSquared, deviation)
            Core.max(deviation, Scalar(0.0), deviation)
            Core.sqrt(deviation, deviation)

            val globalMin = Core.minMaxLoc(src).minVal
            val maxStd = max(Core.minMaxLoc(deviation).maxVal, 1.0)
            // term2 = k * (s / R) * (mean - globalMin)
            val ratio = Mat()
            val meanMinusMin = Mat()
            try {
                Core.multiply(deviation, Scalar(WOLF_K / maxStd), ratio)
                Core.subtract(mean, Scalar(globalMin), meanMinusMin)
                Core.multiply(ratio, meanMinusMin, threshold)
            } finally {
                ratio.release()
                meanMinusMin.release()
            }
            Core.addWeighted(mean, 1.0 - WOLF_K, threshold, 1.0, WOLF_K * globalMin, threshold)
            Core.compare(src, threshold, binary, Core.CMP_GT)
            return binary.clone()
        } finally {
            mean.release()
            squares.release()
            deviation.release()
            meanSquared.release()
            threshold.release()
            binary.release()
        }
    }

    internal fun sauvolaWindow(maxDim: Int): Int = (maxDim / 10).coerceIn(15, 1001) or 1

    private const val FILL_WINDOW = 9.0
    private const val FILL_DEVIATION = 12.0
    private const val FILL_LEVEL = 155.0

    private fun flatFill(src: Mat, window: Int): Mat {
        val dark = Mat()
        Core.compare(src, Scalar(FILL_LEVEL), dark, Core.CMP_LT)

        val deviation = localDeviation(src, FILL_WINDOW)
        val seeds = Mat()
        Core.compare(deviation, Scalar(FILL_DEVIATION), seeds, Core.CMP_LT)
        deviation.release()
        Core.bitwise_and(seeds, dark, seeds)

        val reach = (window / 2).coerceAtLeast(3).toDouble()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(reach, reach))
        val fill = Mat()
        Imgproc.dilate(seeds, fill, kernel)
        seeds.release()
        kernel.release()

        Core.bitwise_and(fill, dark, fill)
        dark.release()
        return fill
    }

    private fun localDeviation(src: Mat, window: Double): Mat {
        val windowSize = Size(window, window)
        val mean = Mat()
        Imgproc.boxFilter(src, mean, CvType.CV_32F, windowSize)
        val squares = Mat()
        Core.multiply(src, src, squares)
        val deviation = Mat()
        Imgproc.boxFilter(squares, deviation, CvType.CV_32F, windowSize)
        squares.release()
        Core.multiply(mean, mean, mean)
        Core.subtract(deviation, mean, deviation)
        mean.release()
        Core.max(deviation, Scalar(0.0), deviation)
        Core.sqrt(deviation, deviation)
        return deviation
    }

    private fun despeckleMinArea(maxDim: Int): Int {
        val scale = maxDim / 3508.0
        return max(2, (12.0 * scale * scale).roundToInt())
    }

    private const val FILL_HOLE_FACTOR = 5
    private const val LETTER_AREA_FACTOR = 4

    private fun fillHoles(binary: Mat, fill: Mat, window: Int) {
        val minArea = despeckleMinArea(max(binary.cols(), binary.rows()))
        val letters = binary.clone()
        removeSpecks(letters, minArea * LETTER_AREA_FACTOR, ink = false)

        val nearLetters = Mat()
        val dotGap = (8.0 * sqrt(minArea.toDouble())).coerceAtLeast(3.0)
        val dotKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(dotGap, dotGap))
        Imgproc.dilate(letters, nearLetters, dotKernel)
        letters.release()
        dotKernel.release()

        val reach = (window / 4).coerceAtLeast(3).toDouble()
        val inside = Mat()
        val reachKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(reach, reach))
        Imgproc.dilate(fill, inside, reachKernel)
        reachKernel.release()

        val lonely = Mat()
        Core.bitwise_not(nearLetters, lonely)
        nearLetters.release()
        Core.bitwise_and(inside, lonely, inside)
        lonely.release()

        removeSpecks(binary, minArea * FILL_HOLE_FACTOR, ink = false, within = inside)
        inside.release()
    }

    private fun removeSpecks(binary: Mat, minArea: Int, ink: Boolean, within: Mat? = null) {
        val subject = Mat()
        if (ink) Core.bitwise_not(binary, subject) else binary.copyTo(subject)

        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        val count = Imgproc.connectedComponentsWithStats(subject, labels, stats, centroids, 8, CvType.CV_32S)
        subject.release()

        if (count > 1) {
            val statsData = IntArray(count * 5)
            stats.get(0, 0, statsData)
            val centres = DoubleArray(count * 2)
            centroids.get(0, 0, centres)
            val replacement = Scalar(if (ink) 255.0 else 0.0)

            for (label in 1 until count) {
                val offset = label * 5
                if (statsData[offset + Imgproc.CC_STAT_AREA] >= minArea) continue
                val cx = centres[label * 2]
                val cy = centres[label * 2 + 1]
                if (within != null && !isSet(within, cx, cy)) continue

                val box = Rect(
                    statsData[offset + Imgproc.CC_STAT_LEFT],
                    statsData[offset + Imgproc.CC_STAT_TOP],
                    statsData[offset + Imgproc.CC_STAT_WIDTH],
                    statsData[offset + Imgproc.CC_STAT_HEIGHT],
                )
                val labelBox = labels.submat(box)
                val speck = Mat()
                Core.compare(labelBox, Scalar(label.toDouble()), speck, Core.CMP_EQ)
                val target = binary.submat(box)
                target.setTo(replacement, speck)
                labelBox.release()
                speck.release()
                target.release()
            }
        }
        labels.release()
        stats.release()
        centroids.release()
    }

    private fun isSet(mask: Mat, x: Double, y: Double): Boolean {
        val col = x.toInt().coerceIn(0, mask.cols() - 1)
        val row = y.toInt().coerceIn(0, mask.rows() - 1)
        return mask.get(row, col)[0] != 0.0
    }

    fun percentileL(l: Mat, p: Double): Double {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || l.nativeObj == 0L) return 255.0
        return percentiles(l, p, p).first
    }

    private fun percentiles(src: Mat, low: Double, high: Double): Pair<Double, Double> {
        val vals = quantiles(src, doubleArrayOf(low, high))
        return vals[0] to vals[1]
    }

    private fun quantiles(src: Mat, probs: DoubleArray): DoubleArray {
        val sample = resizeForMaxPixels(src, 500_000.0)
        val flat = Mat()
        val sorted = Mat()
        return try {
            sample.reshape(1, 1).copyTo(flat)
            Core.sort(flat, sorted, Core.SORT_ASCENDING)
            val n = sorted.cols()
            DoubleArray(probs.size) { i ->
                sorted.get(0, (n * probs[i]).toInt().coerceIn(0, n - 1))[0]
            }
        } finally {
            sample.release()
            flat.release()
            sorted.release()
        }
    }

    private fun resizeForMaxPixels(img: Mat, maxPixels: Double): Mat {
        val pixels = img.cols().toDouble() * img.rows().toDouble()
        if (pixels <= maxPixels) return img.clone()
        val scale = sqrt(maxPixels / pixels)
        val out = Mat()
        Imgproc.resize(img, out, Size(img.cols() * scale, img.rows() * scale), 0.0, 0.0, Imgproc.INTER_NEAREST)
        return out
    }

    /**
     * Bright-paper white-balance estimation ported from FairScan WhiteBalance.kt.
     * Computes median RGB of the brightest 15% pixels, evaluates corrected top-8%
     * CIELab chroma, and applies a smoothstep-gated per-channel LUT so warm/cool
     * lighting casts become neutral paper while colored book covers stay faithful.
     */
    private fun applyPaperWhiteBalance(bgr: Mat): Mat {
        if (bgr.empty() || bgr.channels() != 3) return bgr.clone()
        val small = resizeForMaxPixels(bgr, 250_000.0)
        val gray = Mat()
        val mask = Mat()
        try {
            Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY)
            val brightThresh = percentiles(gray, 0.85, 0.99).first
            Core.compare(gray, Scalar(brightThresh), mask, Core.CMP_GE)
            if (Core.countNonZero(mask) == 0) return bgr.clone()

            val bgrPlanes = ArrayList<Mat>(3)
            Core.split(small, bgrPlanes)
            val medians = bgrPlanes.map { ch ->
                val hist = Mat()
                val channels = MatOfInt(0)
                val histSize = MatOfInt(256)
                val histRange = MatOfFloat(0f, 256f)
                try {
                    Imgproc.calcHist(listOf(ch), channels, mask, hist, histSize, histRange)
                    val bins = readHistogramBins256(hist)
                    var total = 0.0
                    for (i in 0 until 256) total += bins[i].toDouble()
                    var sum = 0.0
                    var med = 255
                    for (i in 0 until 256) {
                        sum += bins[i].toDouble()
                        if (sum >= total * 0.5) {
                            med = i
                            break
                        }
                    }
                    med.toDouble()
                } finally {
                    channels.release()
                    histSize.release()
                    histRange.release()
                    hist.release()
                }
            }
            bgrPlanes.forEach { it.release() }

            val target = (medians[0] + medians[1] + medians[2]) / 3.0
            if (target < 40.0) return bgr.clone()

            fun rawGain(ch: Double): Double = (target / max(ch, 1.0)).coerceIn(0.75, 1.33)
            val fullGains = doubleArrayOf(rawGain(medians[0]), rawGain(medians[1]), rawGain(medians[2]))

            // Evaluate residual chroma on brightest 8% after full gain correction.
            val correctedSmall = applyChannelLut(small, fullGains)
            val lab = Mat()
            val labPlanes = ArrayList<Mat>(3)
            val topMask = Mat()
            val aF = Mat()
            val bF = Mat()
            val chroma = Mat()
            val topChroma = try {
                Imgproc.cvtColor(correctedSmall, lab, Imgproc.COLOR_BGR2Lab)
                Core.split(lab, labPlanes)
                val topThresh = percentiles(labPlanes[0], 0.92, 0.99).first
                Core.compare(labPlanes[0], Scalar(topThresh), topMask, Core.CMP_GE)
                labPlanes[1].convertTo(aF, CvType.CV_32F)
                labPlanes[2].convertTo(bF, CvType.CV_32F)
                Core.subtract(aF, Scalar(128.0), aF)
                Core.subtract(bF, Scalar(128.0), bF)
                Core.magnitude(aF, bF, chroma)
                Core.mean(chroma, topMask).`val`[0]
            } finally {
                correctedSmall.release()
                lab.release()
                labPlanes.forEach { it.release() }
                topMask.release()
                aF.release()
                bF.release()
                chroma.release()
            }

            // Smoothstep ramp matching FairScan TOP_CHROMA_FULL = 4.0, TOP_CHROMA_NONE = 6.0.
            val t = ((6.0 - topChroma) / (6.0 - 4.0)).coerceIn(0.0, 1.0)
            val strength = t * t * (3.0 - 2.0 * t)
            if (strength <= 0.005) return bgr.clone()

            val gains = doubleArrayOf(
                1.0 + (fullGains[0] - 1.0) * strength,
                1.0 + (fullGains[1] - 1.0) * strength,
                1.0 + (fullGains[2] - 1.0) * strength,
            )
            if (gains.all { kotlin.math.abs(it - 1.0) < 0.005 }) return bgr.clone()
            return applyChannelLut(bgr, gains)
        } finally {
            small.release()
            gray.release()
            mask.release()
        }
    }

    private fun applyChannelLut(bgr: Mat, gains: DoubleArray): Mat {
        val data = ByteArray(256 * 3)
        for (i in 0 until 256) {
            data[i * 3] = (i * gains[0]).roundToInt().coerceIn(0, 255).toByte()
            data[i * 3 + 1] = (i * gains[1]).roundToInt().coerceIn(0, 255).toByte()
            data[i * 3 + 2] = (i * gains[2]).roundToInt().coerceIn(0, 255).toByte()
        }
        val lut = Mat(1, 256, CvType.CV_8UC3)
        val out = Mat()
        try {
            lut.put(0, 0, data)
            Core.LUT(bgr, lut, out)
            return out
        } finally {
            lut.release()
        }
    }

    /** OpenCV 5.1 returns a 1D (256,) histogram Mat whereas 4.x returned (256, 1). */
    internal fun readHistogramBins256(hist: Mat): FloatArray {
        val bins = FloatArray(256)
        if (!hist.empty()) {
            hist.get(IntArray(hist.dims().coerceAtLeast(1)), bins)
        }
        return bins
    }

    private fun upscaleToPixels(img: Mat, targetPixels: Long): Mat {
        if (targetPixels <= 0L) return img.clone()
        val pixels = img.cols().toLong() * img.rows().toLong()
        if (targetPixels <= pixels) return img.clone()
        val scale = sqrt(targetPixels.toDouble() / pixels)
        val out = Mat()
        Imgproc.resize(img, out, Size(img.cols() * scale, img.rows() * scale), 0.0, 0.0, Imgproc.INTER_CUBIC)
        return out
    }
}
