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
 * Document enhancement algorithms using smooth paper-illumination normalization
 * (paper-presence guard adapted conceptually from MIT OSS-DocumentScanner CleanColorTransform)
 * and gentle Wolf-Jolion local binarization.
 *
 * Implements:
 * 1. Smooth per-channel morphological-close/median/Gaussian illumination envelope with a
 *    paper-presence guard so dark screens, night photos, and richly colored media are never
 *    blown out into white artifacts.
 * 2. Luminance-ratio tone mapping that preserves full ink, stamp, and graphic hue/saturation.
 * 3. Gentle Wolf-Jolion local dynamic binarization (`k = 0.14`) with median pre-smoothing,
 *    uniform-white guard, flatFill protection, and tiny-speckle removal.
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
     * Pure-Kotlin paper-presence metrics computed on a bounded working copy.
     * Prevents aggressive white-paper normalization from nuking dark screens,
     * IDE screenshots, or night scenes.
     */
    internal data class PaperPresenceMetrics(
        val p25: Double,
        val p50: Double,
        val p75: Double,
        val neutralFraction: Double,
        val neutralBrightFraction: Double,
        val neutralP80: Double,
    )

    internal fun isPaperLike(metrics: PaperPresenceMetrics): Boolean {
        if (metrics.neutralFraction < 0.20) return false
        if (metrics.neutralBrightFraction < 0.25) return false
        if (metrics.p75 < 110.0 || metrics.neutralP80 < 115.0) return false
        return metrics.p50 >= 78.0 || (metrics.p50 >= 60.0 && metrics.p25 >= 35.0)
    }

    /**
     * Post-flatten guard rejecting cropped dark-mode screens, IDEs, and non-paper scenes
     * where morphological closing latches onto bright text/borders and inflates the estimated
     * illumination envelope far above the real background luminance. On real paper (even
     * shadowed, creased, or densely printed), most pixels inside `paperMask` flatten near 245.
     */
    internal fun isFlattenedBackgroundPaperLike(
        flatP50: Double,
        flatP75: Double,
        nearWhiteFraction: Double,
    ): Boolean {
        if (flatP50 < 200.0 && nearWhiteFraction < 0.40) return false
        if (nearWhiteFraction < 0.32) return false
        if (flatP50 < 208.0 && (flatP75 - flatP50) > 22.0) return false
        return true
    }

    internal data class PaperIlluminationParams(
        val bgStrength: Double,
        val neutralWb: Double,
        val whitePointPct: Double,
        val whiteClipFloor: Double,
        val blackLift: Double,
        val gamma: Double,
        val paperChromaClean: Double,
        val minGain: Double = 0.75,
        val maxGain: Double = 2.8,
    )

    /** Pure-Kotlin monotonic luminance tone LUT mapping `[blackPoint, whitePoint]` with gamma. */
    internal fun buildDocumentToneLut(
        blackPoint: Double,
        whitePoint: Double,
        gamma: Double,
    ): ByteArray {
        val span = max(1.0, whitePoint - blackPoint)
        return ByteArray(256) { i ->
            val t = ((i - blackPoint) / span).coerceIn(0.0, 1.0)
            (Math.pow(t, gamma) * 255.0).roundToInt().coerceIn(0, 255).toByte()
        }
    }

    private fun computeSmoothstepMat(src: Mat, lo: Double, hi: Double, dst: Mat) {
        val invSpan = 1.0 / max(1e-6, hi - lo)
        val tmp = Mat()
        val sq = Mat()
        val threeMinusTwo = Mat()
        try {
            Core.subtract(src, Scalar(lo), tmp)
            Core.multiply(tmp, Scalar(invSpan), tmp)
            Core.min(tmp, Scalar(1.0), tmp)
            Core.max(tmp, Scalar(0.0), tmp)
            Core.multiply(tmp, tmp, sq)
            Core.multiply(tmp, Scalar(-2.0), threeMinusTwo)
            Core.add(threeMinusTwo, Scalar(3.0), threeMinusTwo)
            Core.multiply(sq, threeMinusTwo, dst)
        } finally {
            tmp.release()
            sq.release()
            threeMinusTwo.release()
        }
    }

    private fun measurePaperPresence(bgr: Mat): PaperPresenceMetrics {
        val w = bgr.cols()
        val h = bgr.rows()
        val maxDim = max(w, h).toDouble()
        val scale = min(1.0, 320.0 / max(1.0, maxDim))
        val sm = Mat()
        val smF = Mat()
        val channels = ArrayList<Mat>(3)
        val luma = Mat()
        val maxC = Mat()
        val minC = Mat()
        val sat = Mat()
        val neutralMask = Mat()
        val brightMask = Mat()
        val neutralBrightMask = Mat()
        try {
            if (scale < 1.0) {
                Imgproc.resize(
                    bgr,
                    sm,
                    Size(max(1.0, (w * scale).roundToInt().toDouble()), max(1.0, (h * scale).roundToInt().toDouble())),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA,
                )
            } else {
                bgr.copyTo(sm)
            }
            sm.convertTo(smF, CvType.CV_32F)
            Core.split(smF, channels) // B, G, R
            Core.addWeighted(channels[0], 0.0722, channels[1], 0.7152, 0.0, luma)
            Core.addWeighted(luma, 1.0, channels[2], 0.2126, 0.0, luma)
            Core.max(channels[0], channels[1], maxC)
            Core.max(maxC, channels[2], maxC)
            Core.min(channels[0], channels[1], minC)
            Core.min(minC, channels[2], minC)
            Core.subtract(maxC, minC, sat)

            val total = (luma.rows() * luma.cols()).coerceAtLeast(1).toDouble()
            Core.compare(sat, Scalar(45.0), neutralMask, Core.CMP_LT)
            val neutralCount = Core.countNonZero(neutralMask)
            val neutralFraction = neutralCount / total
            val lumaQ = quantiles(luma, doubleArrayOf(0.25, 0.50, 0.75))
            if (neutralCount <= 0) {
                return PaperPresenceMetrics(lumaQ[0], lumaQ[1], lumaQ[2], neutralFraction, 0.0, 0.0)
            }
            Core.compare(luma, Scalar(95.0), brightMask, Core.CMP_GE)
            Core.bitwise_and(neutralMask, brightMask, neutralBrightMask)
            val neutralBrightFraction = Core.countNonZero(neutralBrightMask) / total

            // Compute neutral p80 strictly over neutral pixels without allocating per-pixel Kotlin loops.
            val neutralP80 = computeMaskedPercentile(luma, neutralMask, 0.80)
            return PaperPresenceMetrics(
                p25 = lumaQ[0],
                p50 = lumaQ[1],
                p75 = lumaQ[2],
                neutralFraction = neutralFraction,
                neutralBrightFraction = neutralBrightFraction,
                neutralP80 = neutralP80,
            )
        } finally {
            sm.release()
            smF.release()
            channels.forEach { it.release() }
            luma.release()
            maxC.release()
            minC.release()
            sat.release()
            neutralMask.release()
            brightMask.release()
            neutralBrightMask.release()
        }
    }

    private fun computeMaskedPercentile(valuesF: Mat, maskU8: Mat, prob: Double): Double {
        val clamped = Mat()
        val valuesU8 = Mat()
        val hist = Mat()
        val ch = MatOfInt(0)
        val size = MatOfInt(256)
        val range = MatOfFloat(0f, 256f)
        try {
            Core.min(valuesF, Scalar(255.0), clamped)
            Core.max(clamped, Scalar(0.0), clamped)
            clamped.convertTo(valuesU8, CvType.CV_8U)
            Imgproc.calcHist(listOf(valuesU8), ch, maskU8, hist, size, range)
            val bins = readHistogramBins256(hist)
            var total = 0.0
            for (b in bins) total += b.toDouble()
            if (total <= 0.0) return 0.0
            val target = total * prob.coerceIn(0.0, 1.0)
            var sum = 0.0
            for (i in 0 until 256) {
                sum += bins[i].toDouble()
                if (sum >= target) return i.toDouble()
            }
            return 255.0
        } finally {
            clamped.release()
            valuesU8.release()
            hist.release()
            ch.release()
            size.release()
            range.release()
        }
    }

    private fun estimateIlluminationBgr(
        bgr: Mat,
        workEdge: Int = 480,
        closePct: Double = 0.055,
        blurPct: Double = 0.14,
    ): Mat {
        val w = bgr.cols()
        val h = bgr.rows()
        val maxDim = max(w, h).toDouble()
        val scale = min(1.0, workEdge.toDouble() / max(1.0, maxDim))
        val sw = max(8, (w * scale).roundToInt())
        val sh = max(8, (h * scale).roundToInt())
        val small = Mat()
        val closed = Mat()
        val med = Mat()
        val blurred = Mat()
        val bgU8 = Mat()
        val bgF = Mat()
        val smallMax = max(sw, sh).toDouble()
        val kClose = (smallMax * closePct).roundToInt().coerceIn(11, 35) or 1
        val kMed = (smallMax * 0.03).roundToInt().coerceIn(5, 13) or 1
        val kBlur = (smallMax * blurPct).roundToInt().coerceIn(21, 71) or 1
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kClose.toDouble(), kClose.toDouble()))
        try {
            Imgproc.resize(bgr, small, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.morphologyEx(small, closed, Imgproc.MORPH_CLOSE, kernel)
            Imgproc.medianBlur(closed, med, kMed)
            Imgproc.GaussianBlur(med, blurred, Size(kBlur.toDouble(), kBlur.toDouble()), 0.0)
            Imgproc.resize(blurred, bgU8, bgr.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
            bgU8.convertTo(bgF, CvType.CV_32F)
            Core.max(bgF, Scalar.all(1.0), bgF)
            return bgF
        } finally {
            kernel.release()
            small.release()
            closed.release()
            med.release()
            blurred.release()
            bgU8.release()
        }
    }

    /**
     * Smooth, halo-free, shadow-free paper illumination normalizer.
     * Returns `(normalizedBgr, foundPaper)` where `normalizedBgr` is always a fresh BGR `CV_8UC3` Mat.
     * When no bright neutral paper background exists (dark screens, night shots), returns an
     * untouched copy so dark UI and photos are never blown out.
     */
    private fun normalizePaperIllumination(
        bgr: Mat,
        params: PaperIlluminationParams,
    ): Pair<Mat, Boolean> {
        val metrics = measurePaperPresence(bgr)
        if (!isPaperLike(metrics)) {
            return bgr.clone() to false
        }

        val bg = estimateIlluminationBgr(bgr)
        val bgrF = Mat()
        val bgCh = ArrayList<Mat>(3)
        val bgLuma = Mat()
        val bgLuma3 = Mat()
        val targetBg = Mat()
        val deskMask = Mat()
        val deskMask3 = Mat()
        val denom = Mat()
        val rawGain = Mat()
        val gain = Mat()
        val flat = Mat()
        val flatCh = ArrayList<Mat>(3)
        val flatLuma = Mat()
        val lut = Mat(1, 256, CvType.CV_8UC1)
        val flatLumaU8 = Mat()
        val dstLumaU8 = Mat()
        val dstLumaF = Mat()
        val srcLumaSafe = Mat()
        val lumaScale = Mat()
        val lumaScale3 = Mat()
        val tonedF = Mat()
        val resultU8 = Mat()
        val paperMask = Mat()
        try {
            bgr.convertTo(bgrF, CvType.CV_32F)
            Core.split(bg, bgCh)
            Core.addWeighted(bgCh[0], 0.114, bgCh[1], 0.587, 0.0, bgLuma)
            Core.addWeighted(bgLuma, 1.0, bgCh[2], 0.299, 0.0, bgLuma)
            Core.merge(listOf(bgLuma, bgLuma, bgLuma), bgLuma3)
            Core.addWeighted(bg, 1.0 - params.neutralWb, bgLuma3, params.neutralWb, 0.0, targetBg)

            val refLuma = quantiles(bgLuma, doubleArrayOf(0.80))[0]
            computeSmoothstepMat(bgLuma, refLuma * 0.28, refLuma * 0.62, deskMask)
            Core.merge(listOf(deskMask, deskMask, deskMask), deskMask3)

            // rawGain = clamp(245 / max(targetBg, 28), minGain, maxGain)
            // Always use Scalar.all() on 3-channel Mats; Scalar(x) zeros G and R channels!
            Core.max(targetBg, Scalar.all(28.0), denom)
            val numer = Mat(denom.size(), denom.type(), Scalar.all(245.0))
            try {
                Core.divide(numer, denom, rawGain)
            } finally {
                numer.release()
            }
            Core.min(rawGain, Scalar.all(params.maxGain), rawGain)
            Core.max(rawGain, Scalar.all(params.minGain), rawGain)

            // gain = 1 + (rawGain - 1) * (bgStrength * deskMask)
            Core.subtract(rawGain, Scalar.all(1.0), gain)
            val blendMask = Mat()
            try {
                Core.multiply(deskMask3, Scalar.all(params.bgStrength), blendMask)
                Core.multiply(gain, blendMask, gain)
            } finally {
                blendMask.release()
            }
            Core.add(gain, Scalar.all(1.0), gain)
            Core.multiply(bgrF, gain, flat)
            Core.min(flat, Scalar.all(255.0), flat)
            Core.max(flat, Scalar.all(0.0), flat)

            // Measure tone percentiles strictly inside paper-like regions (deskMask > 0.5).
            Core.split(flat, flatCh)
            Core.addWeighted(flatCh[0], 0.114, flatCh[1], 0.587, 0.0, flatLuma)
            Core.addWeighted(flatLuma, 1.0, flatCh[2], 0.299, 0.0, flatLuma)
            Core.compare(deskMask, Scalar(0.5), paperMask, Core.CMP_GT)
            val hasPaperPixels = Core.countNonZero(paperMask) >= 200
            val flatP50: Double
            val flatP75: Double
            val nearWhiteFraction: Double
            val nearWhiteMask = Mat()
            val maskedNearWhite = Mat()
            try {
                if (hasPaperPixels) {
                    val paperCount = Core.countNonZero(paperMask).coerceAtLeast(1).toDouble()
                    flatP50 = computeMaskedPercentile(flatLuma, paperMask, 0.50)
                    flatP75 = computeMaskedPercentile(flatLuma, paperMask, 0.75)
                    Core.compare(flatLuma, Scalar(220.0), nearWhiteMask, Core.CMP_GE)
                    Core.bitwise_and(nearWhiteMask, paperMask, maskedNearWhite)
                    nearWhiteFraction = Core.countNonZero(maskedNearWhite) / paperCount
                } else {
                    val fq = quantiles(flatLuma, doubleArrayOf(0.50, 0.75))
                    flatP50 = fq[0]
                    flatP75 = fq[1]
                    Core.compare(flatLuma, Scalar(220.0), nearWhiteMask, Core.CMP_GE)
                    val total = (flatLuma.rows() * flatLuma.cols()).coerceAtLeast(1).toDouble()
                    nearWhiteFraction = Core.countNonZero(nearWhiteMask) / total
                }
            } finally {
                nearWhiteMask.release()
                maskedNearWhite.release()
            }
            if (!isFlattenedBackgroundPaperLike(flatP50, flatP75, nearWhiteFraction)) {
                return bgr.clone() to false
            }

            val p02 = if (hasPaperPixels) computeMaskedPercentile(flatLuma, paperMask, 0.015) else quantiles(
                flatLuma,
                doubleArrayOf(0.015)
            )[0]
            val pWp = if (hasPaperPixels) computeMaskedPercentile(
                flatLuma,
                paperMask,
                params.whitePointPct / 100.0
            ) else quantiles(flatLuma, doubleArrayOf(params.whitePointPct / 100.0))[0]
            val bp = (if (params.blackLift > 0.0) params.blackLift else p02 * 0.55).coerceIn(0.0, 52.0)
            val wp = pWp.coerceIn(params.whiteClipFloor, 252.0)
            if (wp - bp < 60.0) {
                flat.convertTo(resultU8, CvType.CV_8U)
                return resultU8.clone() to true
            }

            // Apply smooth gamma tone curve via luminance ratio so colored ink/banners keep full hue.
            val lutData = buildDocumentToneLut(blackPoint = bp, whitePoint = wp, gamma = params.gamma)
            lut.put(0, 0, lutData)
            flatLuma.convertTo(flatLumaU8, CvType.CV_8U)
            Core.LUT(flatLumaU8, lut, dstLumaU8)
            dstLumaU8.convertTo(dstLumaF, CvType.CV_32F)
            Core.max(flatLuma, Scalar(1.0), srcLumaSafe)
            Core.divide(dstLumaF, srcLumaSafe, lumaScale)
            // Keep very dark surrounding desk natural.
            Core.subtract(lumaScale, Scalar(1.0), lumaScale)
            Core.multiply(lumaScale, deskMask, lumaScale)
            Core.add(lumaScale, Scalar(1.0), lumaScale)
            Core.merge(listOf(lumaScale, lumaScale, lumaScale), lumaScale3)
            Core.multiply(flat, lumaScale3, tonedF)
            Core.min(tonedF, Scalar.all(255.0), tonedF)
            Core.max(tonedF, Scalar.all(0.0), tonedF)

            // Optional neutrality cleanup strictly on bright nearly-achromatic paper pixels.
            if (params.paperChromaClean > 0.0) {
                val tonedCh = ArrayList<Mat>(3)
                val maxC = Mat()
                val minC = Mat()
                val sat = Mat()
                val tl = Mat()
                val tl3 = Mat()
                val lumaW = Mat()
                val satW = Mat()
                val cleanW = Mat()
                val cleanW3 = Mat()
                val oneMinusW = Mat()
                val neutralPart = Mat()
                try {
                    Core.split(tonedF, tonedCh)
                    Core.max(tonedCh[0], tonedCh[1], maxC)
                    Core.max(maxC, tonedCh[2], maxC)
                    Core.min(tonedCh[0], tonedCh[1], minC)
                    Core.min(minC, tonedCh[2], minC)
                    Core.subtract(maxC, minC, sat)
                    Core.addWeighted(tonedCh[0], 0.114, tonedCh[1], 0.587, 0.0, tl)
                    Core.addWeighted(tl, 1.0, tonedCh[2], 0.299, 0.0, tl)
                    computeSmoothstepMat(tl, 205.0, 240.0, lumaW)
                    computeSmoothstepMat(sat, 14.0, 38.0, satW)
                    Core.multiply(satW, Scalar(-1.0), satW)
                    Core.add(satW, Scalar(1.0), satW)
                    Core.multiply(lumaW, satW, cleanW)
                    Core.multiply(cleanW, deskMask, cleanW)
                    Core.multiply(cleanW, Scalar(params.paperChromaClean), cleanW)
                    Core.merge(listOf(cleanW, cleanW, cleanW), cleanW3)
                    Core.multiply(cleanW3, Scalar.all(-1.0), oneMinusW)
                    Core.add(oneMinusW, Scalar.all(1.0), oneMinusW)
                    Core.merge(listOf(tl, tl, tl), tl3)
                    Core.multiply(tonedF, oneMinusW, tonedF)
                    Core.multiply(tl3, cleanW3, neutralPart)
                    Core.add(tonedF, neutralPart, tonedF)
                    Core.min(tonedF, Scalar.all(255.0), tonedF)
                    Core.max(tonedF, Scalar.all(0.0), tonedF)
                } finally {
                    tonedCh.forEach { it.release() }
                    maxC.release()
                    minC.release()
                    sat.release()
                    tl.release()
                    tl3.release()
                    lumaW.release()
                    satW.release()
                    cleanW.release()
                    cleanW3.release()
                    oneMinusW.release()
                    neutralPart.release()
                }
            }

            tonedF.convertTo(resultU8, CvType.CV_8U)
            return resultU8.clone() to true
        } finally {
            bg.release()
            bgrF.release()
            bgCh.forEach { it.release() }
            bgLuma.release()
            bgLuma3.release()
            targetBg.release()
            deskMask.release()
            deskMask3.release()
            denom.release()
            rawGain.release()
            gain.release()
            flat.release()
            flatCh.forEach { it.release() }
            flatLuma.release()
            lut.release()
            flatLumaU8.release()
            dstLumaU8.release()
            dstLumaF.release()
            srcLumaSafe.release()
            lumaScale.release()
            lumaScale3.release()
            tonedF.release()
            resultU8.release()
            paperMask.release()
        }
    }

    private fun toWorkingBgr(src: Mat): Mat {
        val bgr = Mat()
        when (src.channels()) {
            4 -> Imgproc.cvtColor(src, bgr, Imgproc.COLOR_BGRA2BGR)
            1 -> Imgproc.cvtColor(src, bgr, Imgproc.COLOR_GRAY2BGR)
            else -> src.copyTo(bgr)
        }
        return bgr
    }

    private fun matchOutputChannels(bgr: Mat, srcChannels: Int, grayscale: Boolean = false): Mat {
        val out = Mat()
        if (grayscale) {
            val gray = Mat()
            try {
                if (bgr.channels() == 1) bgr.copyTo(gray) else Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
                when (srcChannels) {
                    4 -> Imgproc.cvtColor(gray, out, Imgproc.COLOR_GRAY2BGRA)
                    1 -> gray.copyTo(out)
                    else -> Imgproc.cvtColor(gray, out, Imgproc.COLOR_GRAY2BGR)
                }
            } finally {
                gray.release()
            }
            return out
        }
        when (srcChannels) {
            4 -> Imgproc.cvtColor(bgr, out, Imgproc.COLOR_BGR2BGRA)
            1 -> Imgproc.cvtColor(bgr, out, Imgproc.COLOR_BGR2GRAY)
            else -> bgr.copyTo(out)
        }
        return out
    }

    private val ENHANCED_PARAMS = PaperIlluminationParams(
        bgStrength = 0.72,
        neutralWb = 0.65,
        whitePointPct = 92.0,
        whiteClipFloor = 228.0,
        blackLift = 0.0,
        gamma = 1.05,
        paperChromaClean = 0.35,
        maxGain = 2.1,
    )

    private val CRISP_PARAMS = PaperIlluminationParams(
        bgStrength = 1.0,
        neutralWb = 0.90,
        whitePointPct = 78.0,
        whiteClipFloor = 208.0,
        blackLift = 24.0,
        gamma = 1.22,
        paperChromaClean = 0.85,
    )

    private val GRAYSCALE_PARAMS = PaperIlluminationParams(
        bgStrength = 0.95,
        neutralWb = 1.0,
        whitePointPct = 84.0,
        whiteClipFloor = 216.0,
        blackLift = 14.0,
        gamma = 1.18,
        paperChromaClean = 0.0,
    )

    private val BW_PARAMS = PaperIlluminationParams(
        bgStrength = 1.0,
        neutralWb = 1.0,
        whitePointPct = 80.0,
        whiteClipFloor = 212.0,
        blackLift = 12.0,
        gamma = 1.18,
        paperChromaClean = 0.0,
    )

    private val RECEIPT_PARAMS = PaperIlluminationParams(
        bgStrength = 1.0,
        neutralWb = 0.95,
        whitePointPct = 74.0,
        whiteClipFloor = 206.0,
        blackLift = 30.0,
        gamma = 1.35,
        paperChromaClean = 0.90,
    )

    private val ID_DOC_PARAMS = PaperIlluminationParams(
        bgStrength = 0.45,
        neutralWb = 0.35,
        whitePointPct = 96.0,
        whiteClipFloor = 238.0,
        blackLift = 0.0,
        gamma = 1.03,
        paperChromaClean = 0.0,
        maxGain = 1.6,
    )

    private val WHITEBOARD_PARAMS = PaperIlluminationParams(
        bgStrength = 1.0,
        neutralWb = 0.96,
        whitePointPct = 70.0,
        whiteClipFloor = 202.0,
        blackLift = 18.0,
        gamma = 1.28,
        paperChromaClean = 0.92,
        maxGain = 3.0,
    )

    /**
     * Selective foreground chroma boost ("Magic Color" technique):
     * boosts saturation strictly on non-neutral, non-white ink, stamps, highlighters,
     * and dry-erase markers while leaving neutral white paper untouched (`#FFFFFF`).
     * Always uses `Scalar.all(...)` on 3-channel Mats.
     */
    private fun boostForegroundChroma(bgr: Mat, boost: Double): Mat {
        if (boost <= 0.0 || bgr.empty() || bgr.channels() != 3) return bgr.clone()
        val f = Mat()
        val ch = ArrayList<Mat>(3)
        val luma = Mat()
        val luma3 = Mat()
        val maxC = Mat()
        val minC = Mat()
        val sat = Mat()
        val satW = Mat()
        val lumaW = Mat()
        val w = Mat()
        val w3 = Mat()
        val diff = Mat()
        val boosted = Mat()
        val out = Mat()
        try {
            bgr.convertTo(f, CvType.CV_32F)
            Core.split(f, ch)
            Core.addWeighted(ch[0], 0.114, ch[1], 0.587, 0.0, luma)
            Core.addWeighted(luma, 1.0, ch[2], 0.299, 0.0, luma)
            Core.max(ch[0], ch[1], maxC)
            Core.max(maxC, ch[2], maxC)
            Core.min(ch[0], ch[1], minC)
            Core.min(minC, ch[2], minC)
            Core.subtract(maxC, minC, sat)
            // Zero boost on neutral paper (sat < 14) and pure white (luma > 248); full on colored ink (sat >= 42).
            computeSmoothstepMat(sat, 14.0, 42.0, satW)
            computeSmoothstepMat(luma, 225.0, 248.0, lumaW)
            Core.multiply(lumaW, Scalar(-1.0), lumaW)
            Core.add(lumaW, Scalar(1.0), lumaW)
            Core.multiply(satW, lumaW, w)
            Core.multiply(w, Scalar(boost), w)
            Core.add(w, Scalar(1.0), w)
            Core.merge(listOf(w, w, w), w3)
            Core.merge(listOf(luma, luma, luma), luma3)
            Core.subtract(f, luma3, diff)
            Core.multiply(diff, w3, boosted)
            Core.add(luma3, boosted, boosted)
            Core.min(boosted, Scalar.all(255.0), boosted)
            Core.max(boosted, Scalar.all(0.0), boosted)
            boosted.convertTo(out, CvType.CV_8U)
            return out.clone()
        } finally {
            f.release()
            ch.forEach { it.release() }
            luma.release()
            luma3.release()
            maxC.release()
            minC.release()
            sat.release()
            satW.release()
            lumaW.release()
            w.release()
            w3.release()
            diff.release()
            boosted.release()
            out.release()
        }
    }

    /**
     * Glossy whiteboard / dry-erase marker enhancement: strong glare/shadow flattening
     * plus vivid selective marker chroma boost (+38%) while keeping board white neutral.
     * Leaves dark screens and non-paper photos untouched.
     */
    fun enhanceWhiteboardDocument(src: Mat): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }
        val bgr = toWorkingBgr(src)
        val (normalized, ok) = try {
            normalizePaperIllumination(bgr, WHITEBOARD_PARAMS)
        } finally {
            bgr.release()
        }
        return try {
            val boosted = if (ok) boostForegroundChroma(normalized, boost = 0.38) else normalized.clone()
            try {
                matchOutputChannels(boosted, src.channels(), grayscale = false)
            } finally {
                boosted.release()
            }
        } finally {
            normalized.release()
        }
    }

    /**
     * Color document enhancement using smooth illumination normalization (zero Retinex halos).
     * Leaves dark screens and photos untouched.
     */
    fun enhanceColorDocument(src: Mat): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }
        val bgr = toWorkingBgr(src)
        val (normalized, _) = try {
            normalizePaperIllumination(bgr, ENHANCED_PARAMS)
        } finally {
            bgr.release()
        }
        return try {
            matchOutputChannels(normalized, src.channels(), grayscale = false)
        } finally {
            normalized.release()
        }
    }

    /** Kept for source compatibility; delegates to the halo-free [enhanceColorDocument] pipeline. */
    fun multiScaleRetinexOnL(src: Mat): Mat = enhanceColorDocument(src)

    /**
     * Thermal receipt enhancement: smooth paper illumination flattening with strong faint-ink
     * contrast recovery and gentle edge-gated unsharp (no stacked CLAHE noise amplification).
     */
    fun enhanceReceiptDocument(src: Mat): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }
        val bgr = toWorkingBgr(src)
        val (normalized, ok) = try {
            normalizePaperIllumination(bgr, RECEIPT_PARAMS)
        } finally {
            bgr.release()
        }
        return try {
            val sharpened = if (ok) {
                applyAdaptiveUnblur(
                    src = normalized,
                    preserveInkColor = true,
                    amount = 0.55,
                    sigma = 1.0,
                    edgeThreshold = 6.0,
                    adaptiveToBlur = false,
                )
            } else {
                normalized.clone()
            }
            try {
                matchOutputChannels(sharpened, src.channels(), grayscale = false)
            } finally {
                sharpened.release()
            }
        } finally {
            normalized.release()
        }
    }

    /**
     * ID document enhancement: subtle shadow balance preserving pastel card backgrounds,
     * holograms, and skin tones, paired with gentle luminance-only sharpening.
     */
    fun enhanceIdDocument(src: Mat): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return if (src.nativeObj != 0L) src.clone() else src
        }
        val bgr = toWorkingBgr(src)
        val (normalized, _) = try {
            normalizePaperIllumination(bgr, ID_DOC_PARAMS)
        } finally {
            bgr.release()
        }
        return try {
            val sharpened = applyAdaptiveUnblur(
                src = normalized,
                preserveInkColor = true,
                amount = 0.45,
                sigma = 1.0,
                edgeThreshold = 4.0,
                adaptiveToBlur = false,
            )
            try {
                matchOutputChannels(sharpened, src.channels(), grayscale = false)
            } finally {
                sharpened.release()
            }
        } finally {
            normalized.release()
        }
    }

    /**
     * Crisp ("Magic Color") document enhancement using smooth illumination normalization,
     * neutral white paper, and selective foreground ink/stamp chroma boost (+22%) when
     * [preserveInkColor] is true. Leaves dark screens and non-paper photos untouched.
     */
    private fun enhanceCrispDocumentInternal(src: Mat, preserveInkColor: Boolean): Pair<Mat, Boolean> {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || src.nativeObj == 0L || src.empty()) {
            return (if (src.nativeObj != 0L) src.clone() else src) to false
        }
        val bgr = toWorkingBgr(src)
        val (normalized, ok) = try {
            normalizePaperIllumination(bgr, CRISP_PARAMS)
        } finally {
            bgr.release()
        }
        return try {
            if (!preserveInkColor || !ok) {
                matchOutputChannels(normalized, src.channels(), grayscale = !preserveInkColor && ok) to ok
            } else {
                val boosted = boostForegroundChroma(normalized, boost = 0.22)
                try {
                    matchOutputChannels(boosted, src.channels(), grayscale = false) to true
                } finally {
                    boosted.release()
                }
            }
        } finally {
            normalized.release()
        }
    }

    fun enhanceCrispDocument(src: Mat, preserveInkColor: Boolean = false): Mat =
        enhanceCrispDocumentInternal(src, preserveInkColor).first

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
        val (crisp, foundPaper) = enhanceCrispDocumentInternal(src, preserveInkColor = false)
        if (!foundPaper) {
            return crisp
        }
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
     * Natural paper-normalized grayscale enhancement: flattens paper shadows smoothly
     * when a bright paper background is detected, or falls back to plain luminance
     * grayscale on dark screens and photos.
     */
    fun enhanceGrayscaleImage(img: Mat): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || img.nativeObj == 0L || img.empty()) {
            return if (img.nativeObj != 0L) img.clone() else img
        }
        val bgr = toWorkingBgr(img)
        val (normalized, _) = try {
            normalizePaperIllumination(bgr, GRAYSCALE_PARAMS)
        } finally {
            bgr.release()
        }
        return try {
            matchOutputChannels(normalized, img.channels(), grayscale = true)
        } finally {
            normalized.release()
        }
    }

    /**
     * Crisp black-and-white binarization using smooth paper normalization, fast median
     * denoising, gentle Wolf-Jolion dynamic thresholding (`k = 0.14`) with uniform-white
     * protection, flatFill protection, hole filling, and tiny-speckle removal.
     */
    fun binarizeDocument(img: Mat, upscaleTo: Long = 0L): Mat {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable || img.nativeObj == 0L || img.empty()) {
            return if (img.nativeObj != 0L) img.clone() else img
        }

        val bgr = toWorkingBgr(img)
        val (normalized, foundPaper) = try {
            normalizePaperIllumination(bgr, BW_PARAMS)
        } finally {
            bgr.release()
        }
        val grayRaw = Mat()
        try {
            Imgproc.cvtColor(normalized, grayRaw, Imgproc.COLOR_BGR2GRAY)
        } finally {
            normalized.release()
        }
        val gray = upscaleToPixels(grayRaw, upscaleTo)
        grayRaw.release()
        val smoothed = Mat()
        Imgproc.medianBlur(gray, smoothed, 3)
        gray.release()
        val window = ((max(smoothed.cols(), smoothed.rows()) / 16).coerceIn(25, 81)) or 1

        val src = Mat()
        smoothed.convertTo(src, CvType.CV_32F)
        smoothed.release()

        val binary = sauvolaThreshold(src, window, clampBelowMean = foundPaper)
        val fill = flatFill(src, window)
        src.release()

        // Protect solid flat fills from turning white
        Core.subtract(binary, fill, binary)
        fillHoles(binary, fill, window)
        fill.release()
        removeTinySpeckles(binary, maxAreaPx = 5, maxBoxDimPx = 4)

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

    private const val WOLF_K = 0.14

    /**
     * Clean-room Wolf-Jolion adaptive thresholding (C. Wolf & J.-M. Jolion, 2003, IJDAR):
     * `T(x, y) = (1 - k) * m + k * M + k * (s / R) * (m - M)` where `M` is global minimum
     * intensity and `R` is maximum local standard deviation. Includes a uniform-white guard
     * so flat paper stays pure white instead of speckling.
     */
    private fun sauvolaThreshold(src: Mat, window: Int, clampBelowMean: Boolean = true): Mat {
        val windowSize = Size(window.toDouble(), window.toDouble())
        val mean = Mat()
        val squares = Mat()
        val deviation = Mat()
        val meanSquared = Mat()
        val threshold = Mat()
        val binary = Mat()
        val flatMask = Mat()
        val brightMask = Mat()
        val keepWhite = Mat()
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
            if (clampBelowMean) {
                val meanFloor = Mat()
                try {
                    Core.subtract(mean, Scalar(8.0), meanFloor)
                    Core.min(threshold, meanFloor, threshold)
                } finally {
                    meanFloor.release()
                }
            }
            Core.compare(src, threshold, binary, Core.CMP_GT)
            Core.compare(deviation, Scalar(8.5), flatMask, Core.CMP_LT)
            Core.compare(src, Scalar(135.0), brightMask, Core.CMP_GT)
            Core.bitwise_and(flatMask, brightMask, keepWhite)
            Core.bitwise_or(binary, keepWhite, binary)
            return binary.clone()
        } finally {
            mean.release()
            squares.release()
            deviation.release()
            meanSquared.release()
            threshold.release()
            binary.release()
            flatMask.release()
            brightMask.release()
            keepWhite.release()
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
