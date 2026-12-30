package com.veilframe.app.ocr.packs

import android.graphics.RectF
import com.veilframe.app.cv.core.CvRuntime
import kotlin.math.abs
import kotlin.math.max
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Size
import org.opencv.geometry.Geometry
import org.opencv.imgproc.Imgproc

data class StructureBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerY: Float get() = (top + bottom) * 0.5f
}

data class DocumentStructureMetrics(
    val horizontalRuleCount: Int,
    val verticalRuleCount: Int,
    val rowClusterCount: Int,
    val columnClusterCount: Int,
    val repeatedAlignmentScore: Float,
    val borderlessTableScore: Float,
    val multiColumnGutterScore: Float,
    val formLikeScore: Float,
    val figureOrChartRegionCount: Int,
)

/**
 * Advisory-only OpenCV heuristic assessment used solely to suggest downloading the optional
 * LayoutNet + TNMX E pack. Never represented as equivalent to LayoutNet output, and chart
 * region detection never implies chart data extraction.
 */
data class DocumentStructureAssessment(
    val metrics: DocumentStructureMetrics,
    val recommendsDocIntelligencePack: Boolean,
    val potentialChartOrFigureRegions: Boolean,
    val summaryReasons: List<String>,
    val advisoryOnly: Boolean = true,
    val isChartDataExtractionSupported: Boolean = false,
)

object OpenCvDocumentStructureDetector {

    /** Convenience Android overload converting [RectF] boxes into platform-independent [StructureBox]. */
    fun analyzeStructureMetrics(
        horizontalRuleCount: Int,
        verticalRuleCount: Int,
        lineBoxes: List<RectF>,
        pageWidth: Float,
        pageHeight: Float,
        figureOrChartRegionCount: Int = 0,
    ): DocumentStructureAssessment = analyzeStructureBoxes(
        horizontalRuleCount = horizontalRuleCount,
        verticalRuleCount = verticalRuleCount,
        lineBoxes = lineBoxes.map { StructureBox(it.left, it.top, it.right, it.bottom) },
        pageWidth = pageWidth,
        pageHeight = pageHeight,
        figureOrChartRegionCount = figureOrChartRegionCount,
    )

    /**
     * Pure-Kotlin heuristic scoring from extracted geometric cues (unit-testable without Android stubs).
     */
    fun analyzeStructureBoxes(
        horizontalRuleCount: Int,
        verticalRuleCount: Int,
        lineBoxes: List<StructureBox>,
        pageWidth: Float,
        pageHeight: Float,
        figureOrChartRegionCount: Int = 0,
    ): DocumentStructureAssessment {
        val safeW = pageWidth.coerceAtLeast(1f)
        val safeH = pageHeight.coerceAtLeast(1f)

        // Row clustering by vertical center proximity
        val sortedY = lineBoxes.sortedBy { it.centerY }
        val rowCenters = mutableListOf<Float>()
        val rowItems = mutableListOf<MutableList<StructureBox>>()
        for (b in sortedY) {
            val h = max(b.height, 8f)
            val idx = rowCenters.indexOfFirst { abs(it - b.centerY) <= h * 0.65f }
            if (idx >= 0) {
                rowItems[idx] += b
                rowCenters[idx] = (rowCenters[idx] + b.centerY) * 0.5f
            } else {
                rowCenters += b.centerY
                rowItems += mutableListOf(b)
            }
        }
        val rowClusters = rowItems.size
        val multiCellRows = rowItems.count { it.size >= 2 }

        // Column alignment histogram (quantize left edges into 24 horizontal bins)
        val bins = IntArray(24)
        for (b in lineBoxes) {
            val bin = ((b.left / safeW) * 23f).toInt().coerceIn(0, 23)
            bins[bin]++
        }
        val alignedColumns = bins.count { it >= 3 }
        val repeatedAlignScore = if (lineBoxes.isEmpty()) 0f else {
            (bins.filter { it >= 3 }.sum().toFloat() / lineBoxes.size.toFloat()).coerceIn(0f, 1f)
        }

        // Borderless table score: >= 3 multi-cell rows with aligned columns and few rules
        val borderlessScore = if (multiCellRows >= 3 && alignedColumns >= 2) {
            ((multiCellRows.toFloat() / max(rowClusters, 1).toFloat()) * 0.6f + repeatedAlignScore * 0.4f).coerceIn(
                0f,
                1f
            )
        } else {
            0f
        }

        // Multi-column vertical whitespace gutter heuristic (central 35%..65% X band mostly clear)
        val leftCount = lineBoxes.count { it.right < safeW * 0.52f }
        val rightCount = lineBoxes.count { it.left > safeW * 0.48f }
        val spanningCount = lineBoxes.count { it.left < safeW * 0.40f && it.right > safeW * 0.60f }
        val gutterScore = if (leftCount >= 3 && rightCount >= 3 && lineBoxes.isNotEmpty()) {
            (1f - (spanningCount.toFloat() / lineBoxes.size.toFloat())).coerceIn(0f, 1f)
        } else {
            0f
        }

        // Form-like arrangement: repeated short boxes (label: value) + horizontal underlines
        val shortBoxes = lineBoxes.count { it.width < safeW * 0.35f }
        val shortRatio = if (lineBoxes.isEmpty()) 0f else shortBoxes.toFloat() / lineBoxes.size.toFloat()
        val formScore = (
                (if (horizontalRuleCount >= 3) 0.45f else 0f) +
                        (if (shortRatio >= 0.55f && lineBoxes.size >= 6) 0.40f else 0f) +
                        (if (multiCellRows >= 2) 0.15f else 0f)
                ).coerceIn(0f, 1f)

        val reasons = mutableListOf<String>()
        if (horizontalRuleCount >= 2 && verticalRuleCount >= 2) reasons += "ruled table grid"
        if (borderlessScore >= 0.50f) reasons += "aligned borderless table"
        if (gutterScore >= 0.65f) reasons += "multi-column layout"
        if (formScore >= 0.55f) reasons += "form-like fields"
        if (figureOrChartRegionCount > 0) reasons += "figure/chart region (layout only, no chart data extraction)"

        val metrics = DocumentStructureMetrics(
            horizontalRuleCount = horizontalRuleCount,
            verticalRuleCount = verticalRuleCount,
            rowClusterCount = rowClusters,
            columnClusterCount = alignedColumns,
            repeatedAlignmentScore = repeatedAlignScore,
            borderlessTableScore = borderlessScore,
            multiColumnGutterScore = gutterScore,
            formLikeScore = formScore,
            figureOrChartRegionCount = figureOrChartRegionCount,
        )
        return DocumentStructureAssessment(
            metrics = metrics,
            recommendsDocIntelligencePack = reasons.any { !it.startsWith("figure/chart") },
            potentialChartOrFigureRegions = figureOrChartRegionCount > 0,
            summaryReasons = reasons,
            advisoryOnly = true,
            isChartDataExtractionSupported = false,
        )
    }

    /**
     * Runs lightweight OpenCV 5.1.0 morphological ruling-line and figure/chart box extraction on
     * a page image [image]. Releases every intermediate [Mat]. Advisory only.
     */
    fun detectFromMat(image: Mat, textLineBoxes: List<RectF> = emptyList()): DocumentStructureAssessment {
        CvRuntime.requireAvailable()
        if (image.empty()) {
            return analyzeStructureMetrics(0, 0, textLineBoxes, 1f, 1f, 0)
        }
        val gray = Mat()
        val bin = Mat()
        val hKernel = Mat()
        val vKernel = Mat()
        val hMask = Mat()
        val vMask = Mat()
        val combined = Mat()
        val hHier = Mat()
        val vHier = Mat()
        val fHier = Mat()
        try {
            if (image.channels() == 1) {
                image.copyTo(gray)
            } else {
                val code = if (image.channels() == 4) Imgproc.COLOR_RGBA2GRAY else Imgproc.COLOR_BGR2GRAY
                Imgproc.cvtColor(image, gray, code)
            }
            Imgproc.adaptiveThreshold(
                gray,
                bin,
                255.0,
                Imgproc.ADAPTIVE_THRESH_MEAN_C,
                Imgproc.THRESH_BINARY_INV,
                15,
                8.0,
            )
            val cols = gray.cols()
            val rows = gray.rows()
            val hkLen = (cols / 16).coerceIn(24, 96)
            val vkLen = (rows / 16).coerceIn(24, 96)
            val hk = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(hkLen.toDouble(), 1.0))
            val vk = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(1.0, vkLen.toDouble()))
            hk.copyTo(hKernel); hk.release()
            vk.copyTo(vKernel); vk.release()

            Imgproc.morphologyEx(bin, hMask, Imgproc.MORPH_OPEN, hKernel)
            Imgproc.morphologyEx(bin, vMask, Imgproc.MORPH_OPEN, vKernel)

            val hContours = ArrayList<MatOfPoint>()
            val vContours = ArrayList<MatOfPoint>()
            var hCount = 0
            var vCount = 0
            try {
                Imgproc.findContours(hMask, hContours, hHier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
                hCount = hContours.count { Geometry.boundingRect(it).width >= hkLen * 2 }
                Imgproc.findContours(vMask, vContours, vHier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
                vCount = vContours.count { Geometry.boundingRect(it).height >= vkLen * 2 }
            } finally {
                hContours.forEach { it.release() }
                vContours.forEach { it.release() }
            }

            // Detect large non-text dense rectangular regions as advisory potential figures/charts
            Core.bitwise_or(hMask, vMask, combined)
            val pageArea = (cols.toDouble() * rows.toDouble()).coerceAtLeast(1.0)
            val figContours = ArrayList<MatOfPoint>()
            var figCount = 0
            try {
                Imgproc.findContours(combined, figContours, fHier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
                for (c in figContours) {
                    val r = Geometry.boundingRect(c)
                    val areaFrac = (r.width.toDouble() * r.height.toDouble()) / pageArea
                    val aspect = r.width.toDouble() / max(r.height, 1).toDouble()
                    if (areaFrac in 0.04..0.55 && aspect in 0.4..3.2 && hCount + vCount >= 2) {
                        val overlapsManyTextLines = textLineBoxes.count { b ->
                            b.right > r.x && b.left < r.x + r.width && b.bottom > r.y && b.top < r.y + r.height
                        }
                        if (overlapsManyTextLines <= 4) {
                            figCount++
                        }
                    }
                }
            } finally {
                figContours.forEach { it.release() }
            }

            return analyzeStructureMetrics(
                horizontalRuleCount = hCount,
                verticalRuleCount = vCount,
                lineBoxes = textLineBoxes,
                pageWidth = cols.toFloat(),
                pageHeight = rows.toFloat(),
                figureOrChartRegionCount = figCount,
            )
        } finally {
            listOf(gray, bin, hKernel, vKernel, hMask, vMask, combined, hHier, vHier, fHier).forEach { it.release() }
        }
    }
}
