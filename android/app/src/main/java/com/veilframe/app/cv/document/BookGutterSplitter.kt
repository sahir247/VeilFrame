package com.veilframe.app.cv.document

import com.veilframe.app.cv.core.CvRuntime
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Pure OpenCV two-page book spread splitter.
 *
 * Adapted from `ossappscollective/OSS-DocumentScanner` `DocumentDetector::detectGutterAndSplit` (MIT):
 * computes absolute horizontal Sobel gradient energy summed per column, smooths across a box
 * window, and locates the lowest-energy vertical crease within the middle `[25%, 75%]` band.
 */
object BookGutterSplitter {

    data class SplitResult(
        val foundGutter: Boolean,
        val gutterX: Int,
        val leftPage: Rect?,
        val rightPage: Rect?,
    ) {
        val canSplit: Boolean get() = foundGutter && leftPage != null && rightPage != null
    }

    /** Pure-Kotlin gutter index search over smoothed per-column vertical edge energy. */
    internal fun findGutterColumn(
        columnEnergy: FloatArray,
        minPageWidthRatio: Float = 0.20f,
        smoothRadius: Int = 15,
    ): SplitResult {
        val width = columnEnergy.size
        if (width < 4) return SplitResult(false, -1, null, null)
        val radius = smoothRadius.coerceIn(0, width / 4)
        val smooth = FloatArray(width)
        val prefix = DoubleArray(width + 1)
        for (i in 0 until width) {
            prefix[i + 1] = prefix[i] + columnEnergy[i].toDouble()
        }
        for (i in 0 until width) {
            val lo = (i - radius).coerceAtLeast(0)
            val hi = (i + radius + 1).coerceAtMost(width)
            val count = (hi - lo).coerceAtLeast(1)
            smooth[i] = ((prefix[hi] - prefix[lo]) / count).toFloat()
        }

        val searchMin = (width * 0.25f).toInt().coerceIn(0, width - 1)
        val searchMax = (width * 0.75f).toInt().coerceIn(searchMin + 1, width)
        var gutterX = -1
        var bestScore = Float.MAX_VALUE
        for (i in searchMin until searchMax) {
            val score = smooth[i]
            if (score.isFinite() && score < bestScore) {
                bestScore = score
                gutterX = i
            }
        }
        if (gutterX <= 0 || gutterX >= width - 1) return SplitResult(false, -1, null, null)

        val minWidth = (width * minPageWidthRatio.coerceIn(0.05f, 0.45f)).toInt().coerceAtLeast(1)
        val left = if (gutterX > minWidth) Rect(0, 0, gutterX, 1) else null
        val right = if (width - gutterX > minWidth) Rect(gutterX, 0, width - gutterX, 1) else null
        return SplitResult(
            foundGutter = left != null && right != null,
            gutterX = gutterX,
            leftPage = left,
            rightPage = right,
        )
    }

    /** Detects a vertical center fold in [input] and returns full-height left/right crop ROIs. */
    fun detect(
        input: Mat,
        minPageWidthRatio: Float = 0.20f,
        blurSize: Int = 5,
    ): SplitResult {
        if (!CvRuntime.isNativeAvailable || input.empty() || input.cols() < 4 || input.rows() < 4) {
            return SplitResult(false, -1, null, null)
        }
        val kSize = (blurSize.coerceAtLeast(3) or 1).toDouble()
        val gray = Mat()
        val blurred = Mat()
        val gradX = Mat()
        val absGradX = Mat()
        val colEnergy = Mat()
        try {
            when (input.channels()) {
                4 -> Imgproc.cvtColor(input, gray, Imgproc.COLOR_BGRA2GRAY)
                3 -> Imgproc.cvtColor(input, gray, Imgproc.COLOR_BGR2GRAY)
                else -> input.copyTo(gray)
            }
            Imgproc.GaussianBlur(gray, blurred, Size(kSize, kSize), 0.0)
            Imgproc.Sobel(blurred, gradX, CvType.CV_32F, 1, 0, 3)
            Core.absdiff(gradX, org.opencv.core.Scalar.all(0.0), absGradX)
            Core.reduce(absGradX, colEnergy, 0, Core.REDUCE_SUM, CvType.CV_32F)
            val energy = FloatArray(colEnergy.cols())
            colEnergy.get(0, 0, energy)
            val raw = findGutterColumn(energy, minPageWidthRatio = minPageWidthRatio)
            if (!raw.canSplit) return raw
            return raw.copy(
                leftPage = Rect(0, 0, raw.gutterX, input.rows()),
                rightPage = Rect(raw.gutterX, 0, input.cols() - raw.gutterX, input.rows()),
            )
        } finally {
            colEnergy.release()
            absGradX.release()
            gradX.release()
            blurred.release()
            gray.release()
        }
    }
}
