package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import com.veilframe.app.cv.core.CvRuntime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Size
import org.opencv.geometry.Geometry
import org.opencv.imgproc.Imgproc

/**
 * Pixel-space edges of a detected ruled table grid.
 * `colEdges` has `numCols + 1` monotonically increasing X coordinates;
 * `rowEdges` has `numRows + 1` monotonically increasing Y coordinates.
 */
data class RuledTableGrid(
    val colEdges: List<Int>,
    val rowEdges: List<Int>,
    val bbox: OcrBoundingBox,
) {
    val rowCount: Int get() = (rowEdges.size - 1).coerceAtLeast(0)
    val colCount: Int get() = (colEdges.size - 1).coerceAtLeast(0)
}

/**
 * OpenCV 5.1.0 ruled-table detector, small-angle deskew estimator, and pure-Kotlin cell mapper.
 * Uses `CvRuntime.requireAvailable()` and releases every intermediate `Mat` deterministically.
 */
object TableGridExtractor {

    /**
     * Rotates [source] clockwise by 90/180/270 degrees. Returns [source] unchanged for 0 degrees.
     */
    fun rotateBitmap(source: Bitmap, degreesClockwise: Int): Bitmap {
        val norm = ((degreesClockwise % 360) + 360) % 360
        if (norm == 0) return source
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /**
     * Applies a small deskew correction (clockwise degrees) with solid white background fill so
     * photographed table borders align cleanly along pixel axes without black corner artifacts.
     */
    fun deskewBitmap(source: Bitmap, correctionDegrees: Float): Bitmap {
        if (abs(correctionDegrees) < 0.35f || abs(correctionDegrees) > 12f) return source
        val matrix = Matrix().apply {
            postRotate(correctionDegrees, source.width * 0.5f, source.height * 0.5f)
        }
        val out = createBitmap(source.width, source.height)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(source, matrix, null)
        return out
    }

    /**
     * Estimates the dominant interior horizontal-line skew in degrees (`[-8, +8]`, positive = sloped
     * downward to the right so `deskewBitmap(bmp, -angle)` levels it via Android `Matrix.postRotate`).
     * Crops the outer 6% margins first so straight scanner/page borders never drown out a tilted table.
     */
    fun estimateHorizontalSkewDegrees(bitmap: Bitmap): Float {
        if (!CvRuntime.isNativeAvailable) return 0f
        CvRuntime.requireAvailable()
        val rgba = Mat()
        val gray = Mat()
        val bin = Mat()
        val hKernel = Mat()
        val hMask = Mat()
        var roi: Mat? = null
        val small = Mat()
        val rotated = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val cols = gray.cols()
            val rows = gray.rows()
            if (cols < 120 || rows < 120) return 0f
            val block = (min(cols, rows) / 55).let { if (it % 2 == 0) it + 1 else it }.coerceIn(15, 35)
            Imgproc.adaptiveThreshold(
                gray, bin, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, block, 10.0
            )
            val hkLen = (cols / 28).coerceIn(20, 72)
            val hk = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(hkLen.toDouble(), 1.0))
            hk.copyTo(hKernel)
            hk.release()
            Imgproc.morphologyEx(bin, hMask, Imgproc.MORPH_OPEN, hKernel)

            // Crop outer 6% frame so flat PDF/desk borders cannot lock skew to 0.0°.
            val x0 = (cols * 0.06).toInt()
            val y0 = (rows * 0.06).toInt()
            val x1 = (cols * 0.94).toInt().coerceAtLeast(x0 + 16)
            val y1 = (rows * 0.94).toInt().coerceAtLeast(y0 + 16)
            roi = hMask.submat(y0, y1, x0, x1).clone()

            val scale = min(1.0, 420.0 / roi.cols().toDouble())
            val sw = (roi.cols() * scale).toInt().coerceAtLeast(64)
            val sh = (roi.rows() * scale).toInt().coerceAtLeast(64)
            Imgproc.resize(roi, small, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)

            val buf = ByteArray(sw * sh)
            val center = org.opencv.core.Point(sw * 0.5, sh * 0.5)
            val dstSize = Size(sw.toDouble(), sh.toDouble())
            fun varianceForCorrection(correctionDeg: Double): Double {
                val rotMat = Geometry.getRotationMatrix2D(center, -correctionDeg, 1.0)
                try {
                    Imgproc.warpAffine(small, rotated, rotMat, dstSize)
                } finally {
                    rotMat.release()
                }
                rotated.get(0, 0, buf)
                var sum = 0.0
                val rowSums = DoubleArray(sh)
                for (r in 0 until sh) {
                    val off = r * sw
                    var s = 0
                    for (c in 0 until sw) {
                        if (buf[off + c].toInt() != 0) s++
                    }
                    val v = s.toDouble()
                    rowSums[r] = v
                    sum += v
                }
                val mean = sum / sh
                var varSum = 0.0
                for (v in rowSums) {
                    val d = v - mean
                    varSum += d * d
                }
                return varSum / sh
            }

            val scoreZero = varianceForCorrection(0.0)
            var bestCorrection = 0.0
            var bestScore = scoreZero
            var coarse = -8.0
            while (coarse <= 8.001) {
                val sc = varianceForCorrection(coarse)
                if (sc > bestScore) {
                    bestScore = sc
                    bestCorrection = coarse
                }
                coarse += 0.5
            }
            var fine = bestCorrection - 0.6
            val fineEnd = bestCorrection + 0.601
            while (fine <= fineEnd) {
                val sc = varianceForCorrection(fine)
                if (sc > bestScore) {
                    bestScore = sc
                    bestCorrection = fine
                }
                fine += 0.15
            }
            val ratio = if (scoreZero > 1e-6) bestScore / scoreZero else 1.0
            android.util.Log.i(
                "TableGridExtractor",
                "interiorSkew correction=${"%.2f".format(bestCorrection)} score0=${"%.0f".format(scoreZero)} best=${"%.0f".format(bestScore)} ratio=${"%.2f".format(ratio)}"
            )
            // Return observed skew (-correction) so callers pass -skew = correction to deskewBitmap.
            return if (abs(bestCorrection) >= 0.4 && abs(bestCorrection) <= 8.0 && ratio >= 1.15) {
                (-bestCorrection).toFloat()
            } else {
                0f
            }
        } finally {
            roi?.release()
            listOf(rgba, gray, bin, hKernel, hMask, small, rotated).forEach { it.release() }
        }
    }

    /**
     * Detects ruled multi-cell tables (`>= 2` rows AND `>= 2` columns of grid dividers).
     * Single outer page borders (`2` H-lines, `2` V-lines) are explicitly rejected.
     */
    fun detectRuledTableGrids(bitmap: Bitmap): List<RuledTableGrid> {
        if (!CvRuntime.isNativeAvailable) return emptyList()
        CvRuntime.requireAvailable()
        val rgba = Mat()
        val gray = Mat()
        val bin = Mat()
        val hKernel = Mat()
        val vKernel = Mat()
        val hDilateKernel = Mat()
        val vDilateKernel = Mat()
        val hMask = Mat()
        val vMask = Mat()
        val hClosed = Mat()
        val vClosed = Mat()
        val gridMask = Mat()
        val hier = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val cols = gray.cols()
            val rows = gray.rows()
            if (cols < 120 || rows < 120) return emptyList()

            val block = (min(cols, rows) / 55).let { if (it % 2 == 0) it + 1 else it }.coerceIn(15, 35)
            Imgproc.adaptiveThreshold(
                gray, bin, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, block, 10.0
            )
            val hkLen = (cols / 28).coerceIn(20, 72)
            val vkLen = (rows / 22).coerceIn(24, 96)
            val hk = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(hkLen.toDouble(), 1.0))
            val vk = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(1.0, vkLen.toDouble()))
            val hd = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 3.0))
            val vd = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 5.0))
            hk.copyTo(hKernel); hk.release()
            vk.copyTo(vKernel); vk.release()
            hd.copyTo(hDilateKernel); hd.release()
            vd.copyTo(vDilateKernel); vd.release()

            Imgproc.morphologyEx(bin, hMask, Imgproc.MORPH_OPEN, hKernel)
            Imgproc.morphologyEx(bin, vMask, Imgproc.MORPH_OPEN, vKernel)
            Imgproc.dilate(hMask, hClosed, hDilateKernel)
            Imgproc.dilate(vMask, vClosed, vDilateKernel)
            Core.bitwise_or(hClosed, vClosed, gridMask)

            Imgproc.findContours(gridMask, contours, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val grids = mutableListOf<RuledTableGrid>()
            for (c in contours) {
                val rect = Geometry.boundingRect(c)
                if (rect.width < cols * 0.25 || rect.height < rows * 0.08) continue
                val x0 = rect.x.coerceIn(0, cols - 1)
                val y0 = rect.y.coerceIn(0, rows - 1)
                val x1 = (rect.x + rect.width).coerceIn(x0 + 1, cols)
                val y1 = (rect.y + rect.height).coerceIn(y0 + 1, rows)
                val roiW = x1 - x0
                val roiH = y1 - y0

                val hSub = hClosed.submat(y0, y1, x0, x1).clone()
                val vSub = vClosed.submat(y0, y1, x0, x1).clone()
                try {
                    val hBuf = ByteArray(roiW * roiH)
                    val vBuf = ByteArray(roiW * roiH)
                    hSub.get(0, 0, hBuf)
                    vSub.get(0, 0, vBuf)

                    val rowProj = IntArray(roiH)
                    val colProj = IntArray(roiW)
                    for (ry in 0 until roiH) {
                        val rowOffset = ry * roiW
                        var hOn = 0
                        for (rx in 0 until roiW) {
                            if (hBuf[rowOffset + rx].toInt() != 0) hOn++
                            if (vBuf[rowOffset + rx].toInt() != 0) colProj[rx]++
                        }
                        rowProj[ry] = hOn
                    }

                    // Require >= 35% continuous horizontal rule width and >= 22% vertical rule height
                    // (camera perspective keystone slightly fans inner vertical dividers; gridCols still
                    // validates that each kept divider crosses >= 2 row bands with >= 40% vertical ink).
                    val rowPeaks = StructuredDocumentLayout.clusterLinePeaks(
                        projection = rowProj,
                        threshold = max(24, (roiW * 0.35).toInt()),
                        minGapPx = max(10, roiH / 90),
                    )
                    val colPeaks = StructuredDocumentLayout.clusterLinePeaks(
                        projection = colProj,
                        threshold = max(24, (roiH * 0.22).toInt()),
                        minGapPx = max(12, roiW / 55),
                    )

                    android.util.Log.i("TableGridExtractor", "contour=($x0,$y0,${roiW}x${roiH}) rowPeaks=${rowPeaks.size} colPeaks=${colPeaks.size} cols=$colPeaks")
                    if (rowPeaks.size < 3 || colPeaks.size < 3) continue

                    // Keep only vertical column dividers that actually cross >= 40% of at least 2 row bands,
                    // eliminating binder seams and single page-frame margins.
                    val gridCols = colPeaks.filter { cx ->
                        var rowCrossings = 0
                        for (ri in 0 until rowPeaks.size - 1) {
                            val bt = rowPeaks[ri]
                            val bb = rowPeaks[ri + 1]
                            val bh = (bb - bt).coerceAtLeast(1)
                            var vOn = 0
                            for (ry in bt until bb) {
                                if (vBuf[ry * roiW + cx].toInt() != 0) vOn++
                            }
                            if (vOn >= bh * 0.40) rowCrossings++
                        }
                        rowCrossings >= 2
                    }
                    if (gridCols.size < 3) continue

                    // Trim outer unsplit banner rows (e.g. "INDEX" title bar above headers) and stray
                    // top/bottom paper borders where internal vertical dividers do not span the band.
                    val rowHasGrid = (0 until rowPeaks.size - 1).map { ri ->
                        val bandTop = rowPeaks[ri]
                        val bandBot = rowPeaks[ri + 1]
                        val bandH = (bandBot - bandTop).coerceAtLeast(1)
                        var internalCrossings = 0
                        for (ci in 1 until gridCols.size - 1) {
                            val cx = gridCols[ci]
                            var vOn = 0
                            for (ry in bandTop until bandBot) {
                                if (vBuf[ry * roiW + cx].toInt() != 0) vOn++
                            }
                            if (vOn >= bandH * 0.45) internalCrossings++
                        }
                        internalCrossings
                    }
                    val requiredInternal = if (gridCols.size >= 4) 2 else 1
                    val firstGridBand = rowHasGrid.indexOfFirst { it >= requiredInternal }
                    val lastGridBand = rowHasGrid.indexOfLast { it >= requiredInternal }
                    if (firstGridBand < 0 || lastGridBand < firstGridBand) continue
                    // Require at least 2 real grid-divided rows so a single header box is ignored.
                    val realBandCount = rowHasGrid.subList(firstGridBand, lastGridBand + 1).count { it >= requiredInternal }
                    if (realBandCount < 2) continue

                    val activeRowPeaks = rowPeaks.subList(firstGridBand, lastGridBand + 2)
                    if (activeRowPeaks.size < 3) continue

                    // Drop outer border colPeak if there are zero horizontal rules inside its narrow margin strip
                    val activeColPeaks = gridCols.toMutableList()
                    while (activeColPeaks.size > 3) {
                        val gapL = activeColPeaks[1] - activeColPeaks[0]
                        if (gapL < roiW * 0.04) {
                            val sampleY = activeRowPeaks.drop(1).dropLast(1)
                            val crossed = sampleY.count { ry ->
                                var hOn = 0
                                for (rx in activeColPeaks[0]..activeColPeaks[1]) {
                                    if (hBuf[ry * roiW + rx].toInt() != 0) hOn++
                                }
                                hOn >= gapL * 0.5
                            }
                            if (crossed == 0) activeColPeaks.removeAt(0) else break
                        } else break
                    }

                    val absCols = activeColPeaks.map { x0 + it }
                    val absRows = activeRowPeaks.map { y0 + it }
                    grids += RuledTableGrid(
                        colEdges = absCols,
                        rowEdges = absRows,
                        bbox = OcrBoundingBox(absCols.first(), absRows.first(), absCols.last(), absRows.last()),
                    )
                } finally {
                    hSub.release()
                    vSub.release()
                }
            }
            // Dedupe heavily overlapping nested detections, preferring the tighter grid with more cells.
            val deduped = mutableListOf<RuledTableGrid>()
            for (g in grids.sortedByDescending { it.rowCount * it.colCount }) {
                val overlaps = deduped.any { d ->
                    val ix = max(0, min(g.bbox.right, d.bbox.right) - max(g.bbox.left, d.bbox.left))
                    val iy = max(0, min(g.bbox.bottom, d.bbox.bottom) - max(g.bbox.top, d.bbox.top))
                    val interArea = ix.toLong() * iy.toLong()
                    val gArea = ((g.bbox.right - g.bbox.left).coerceAtLeast(1)).toLong() *
                        ((g.bbox.bottom - g.bbox.top).coerceAtLeast(1)).toLong()
                    interArea * 2 >= gArea
                }
                if (!overlaps) deduped += g
            }
            return deduped.sortedBy { it.bbox.top }
        } finally {
            contours.forEach { it.release() }
            listOf(rgba, gray, bin, hKernel, vKernel, hDilateKernel, vDilateKernel, hMask, vMask, hClosed, vClosed, gridMask, hier)
                .forEach { it.release() }
        }
    }

    /**
     * Pure-Kotlin word-to-cell mapping for a detected [RuledTableGrid].
     */
    fun mapWordsToRuledGrid(
        grid: RuledTableGrid,
        words: List<OcrWord>,
        pageNumber: Int,
        padPx: Int = 5,
    ): StructuredTable {
        val rowCount = grid.rowCount
        val colCount = grid.colCount
        val cells = Array(rowCount) { Array(colCount) { mutableListOf<OcrWord>() } }

        for (word in words) {
            val b = word.boundingBox ?: continue
            if (word.text.isBlank()) continue
            val cx = (b.left + b.right) * 0.5f
            val cy = (b.top + b.bottom) * 0.5f
            if (cx < grid.colEdges.first() - padPx || cx > grid.colEdges.last() + padPx ||
                cy < grid.rowEdges.first() - padPx || cy > grid.rowEdges.last() + padPx
            ) continue
            val rIdx = findBand(grid.rowEdges, cy, padPx)
            val cIdx = findBand(grid.colEdges, cx, padPx)
            if (rIdx in 0 until rowCount && cIdx in 0 until colCount) {
                cells[rIdx][cIdx] += word
            }
        }

        val rows = cells.map { row ->
            row.map { cellWords ->
                if (cellWords.isEmpty()) {
                    ""
                } else {
                    val lines = StructuredDocumentLayout.groupWordsIntoLines(cellWords)
                    lines.joinToString("\n") { line -> line.joinToString(" ") { it.text.trim() } }.trim()
                }
            }
        }

        // Preserve original column count (even if a column like "Marks" only has a header)
        // while dropping completely blank rows and any ultra-narrow empty outer edge strips
        // (e.g. a plastic binder seam sitting just outside the left or right table border).
        val nonEmptyRows = rows.filter { row -> row.any { it.isNotBlank() } }
        val tableWidth = (grid.bbox.right - grid.bbox.left).coerceAtLeast(1)
        var startCol = 0
        var endCol = colCount - 1
        while (endCol - startCol >= 2 &&
            (grid.colEdges[startCol + 1] - grid.colEdges[startCol]) < tableWidth * 0.04 &&
            nonEmptyRows.all { it[startCol].isBlank() }
        ) {
            startCol++
        }
        while (endCol - startCol >= 2 &&
            (grid.colEdges[endCol + 1] - grid.colEdges[endCol]) < tableWidth * 0.04 &&
            nonEmptyRows.all { it[endCol].isBlank() }
        ) {
            endCol--
        }
        val finalRows = if (startCol > 0 || endCol < colCount - 1) {
            nonEmptyRows.map { it.subList(startCol, endCol + 1) }
        } else {
            nonEmptyRows
        }
        return StructuredTable(
            rows = finalRows,
            hasHeaderRow = finalRows.firstOrNull()?.any { it.isNotBlank() } == true,
            bbox = grid.bbox,
            detectionMethod = "opencv-ruled-grid",
            pageNumber = pageNumber,
        )
    }

    private fun findBand(edges: List<Int>, pos: Float, padPx: Int): Int {
        if (edges.size < 2) return -1
        for (i in 0 until edges.size - 1) {
            val low = if (i == 0) edges[i] - padPx else edges[i]
            val high = if (i == edges.size - 2) edges[i + 1] + padPx else edges[i + 1]
            if (pos >= low && pos < high) return i
        }
        return if (pos >= edges[edges.size - 2] && pos <= edges.last() + padPx) edges.size - 2 else -1
    }

    /**
     * Extracts ruled tables (via OpenCV when available), falling back to pure-Kotlin borderless
     * column alignment when no ruled grid is present, plus non-table headings/paragraphs/lists.
     */
    fun extractTablesAndBlocks(
        bitmap: Bitmap?,
        words: List<OcrWord>,
        pageNumber: Int,
    ): Pair<List<StructuredTable>, List<StructuredBlock>> {
        val ruledTables = if (bitmap != null && CvRuntime.isNativeAvailable) {
            detectRuledTableGrids(bitmap).mapNotNull { grid ->
                val table = mapWordsToRuledGrid(grid, words, pageNumber)
                if (table.rowCount >= 2 && table.columnCount >= 2 && table.nonEmptyCellCount >= 3) {
                    table
                } else {
                    null
                }
            }
        } else {
            emptyList()
        }

        if (ruledTables.isNotEmpty()) {
            val excluded = ruledTables.mapNotNull { it.bbox }
            val blocks = StructuredDocumentLayout.buildStructuredBlocksFromWords(words, excluded)
            return ruledTables to blocks
        }

        val borderless = StructuredDocumentLayout.buildBorderlessTable(words, pageNumber)
        if (borderless != null) {
            val excluded = listOfNotNull(borderless.bbox)
            val blocks = StructuredDocumentLayout.buildStructuredBlocksFromWords(words, excluded)
            return listOf(borderless) to blocks
        }

        return emptyList<StructuredTable>() to StructuredDocumentLayout.buildStructuredBlocksFromWords(words)
    }
}
