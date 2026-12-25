package com.veilframe.app.ocr

import com.veilframe.app.pdf.operations.OcrBoundingBox
import com.veilframe.app.pdf.operations.StructuredBlock
import com.veilframe.app.pdf.operations.StructuredBlockKind
import com.veilframe.app.pdf.operations.StructuredTable
import com.veilframe.app.pdf.operations.StructuredTableCellSpan
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.cos

data class OcriaLayoutUnit(
    val bx: FloatArray,   // reading-frame [x0, y0, x1, y1] in pt
    val pbox: FloatArray, // page-space [x0, y0, x1, y1] in pt
    val text: String,
    val h: Float,
    val bold: Boolean? = null,
)

data class OcriaRules(
    val h: List<FloatArray>, // [y_pt, x0_pt, x1_pt]
    val v: List<FloatArray>, // [x_pt, y0_pt, y1_pt]
)

data class OcriaGridCell(
    val r0: Int,
    val c0: Int,
    val r1: Int,
    val c1: Int,
    val text: String,
    val bx: FloatArray,
)

data class OcriaDecodedTable(
    val cells: List<OcriaGridCell>,
    val headRows: List<Int>,
    val nRows: Int,
    val nCols: Int,
    val bboxPt: FloatArray,
    val groupIndices: List<Int>,
) {
    /**
     * Converts the decoded table into VeilFrame's cross-exporter [StructuredTable], preserving:
     * - interior blank rows (only trims empty leading/trailing rows)
     * - explicit `rowSpan` / `colSpan` merge regions
     * - neural header decision strictly (`headRows.isNotEmpty()`) without forcing row 0 as header
     */
    fun toStructuredTable(pageNumber: Int, ptToPx: Float, usedAxial: Boolean): StructuredTable {
        if (nRows <= 0 || nCols <= 0) {
            return StructuredTable(emptyList(), false, null, if (usedAxial) "ocria-layoutnet-tnmx" else "ocria-layoutnet", pageNumber)
        }
        val grid = Array(nRows) { Array(nCols) { "" } }
        val rawSpans = ArrayList<StructuredTableCellSpan>()
        for (cell in cells) {
            val r0 = cell.r0.coerceIn(0, nRows - 1)
            val r1 = cell.r1.coerceIn(r0, nRows - 1)
            val c0 = cell.c0.coerceIn(0, nCols - 1)
            val c1 = cell.c1.coerceIn(c0, nCols - 1)
            grid[r0][c0] = if (grid[r0][c0].isEmpty()) cell.text else "${grid[r0][c0]} ${cell.text}"
            if (r1 > r0 || c1 > c0) {
                rawSpans += StructuredTableCellSpan(r0, c0, rowSpan = r1 - r0 + 1, colSpan = c1 - c0 + 1)
            }
        }
        val firstNonEmpty = grid.indexOfFirst { r -> r.any { it.isNotBlank() } }
        val lastNonEmpty = grid.indexOfLast { r -> r.any { it.isNotBlank() } }
        if (firstNonEmpty < 0 || lastNonEmpty < firstNonEmpty) {
            return StructuredTable(emptyList(), false, null, if (usedAxial) "ocria-layoutnet-tnmx" else "ocria-layoutnet", pageNumber)
        }
        val rows = (firstNonEmpty..lastNonEmpty).map { grid[it].toList() }
        val shiftedSpans = rawSpans.mapNotNull { sp ->
            val nr = sp.row - firstNonEmpty
            val endR = (nr + sp.rowSpan - 1).coerceAtMost(rows.lastIndex)
            if (nr < 0 || nr >= rows.size) null else sp.copy(row = nr, rowSpan = (endR - nr + 1).coerceAtLeast(1))
        }
        return StructuredTable(
            rows = rows,
            hasHeaderRow = headRows.any { it == firstNonEmpty },
            bbox = OcrBoundingBox(
                (bboxPt[0] * ptToPx).toInt(),
                (bboxPt[1] * ptToPx).toInt(),
                (bboxPt[2] * ptToPx).toInt(),
                (bboxPt[3] * ptToPx).toInt(),
            ),
            detectionMethod = if (usedAxial) "ocria-layoutnet-tnmx" else "ocria-layoutnet",
            pageNumber = pageNumber,
            spans = shiftedSpans,
        )
    }
}

data class OcriaLayoutBlock(
    val bboxPt: FloatArray,
    val classId: Int,
    val className: String,
    val text: String,
    val unitIndices: List<Int>,
) {
    fun toStructuredBlock(ptToPx: Float): StructuredBlock {
        val kind = when (className) {
            "Title" -> StructuredBlockKind.HEADING
            "Heading", "Caption" -> StructuredBlockKind.SUBHEADING
            "List" -> StructuredBlockKind.LIST_ITEM
            else -> StructuredBlockKind.PARAGRAPH
        }
        return StructuredBlock(
            kind = kind,
            text = text,
            bbox = OcrBoundingBox(
                (bboxPt[0] * ptToPx).toInt(),
                (bboxPt[1] * ptToPx).toInt(),
                (bboxPt[2] * ptToPx).toInt(),
                (bboxPt[3] * ptToPx).toInt(),
            ),
        )
    }
}

/**
 * Pure-Kotlin exact port of `tools/ocria_pipeline/golden_ref/table_pipeline.py`.
 * Zero Android or OpenCV dependencies — fully JVM unit-testable.
 */
object OcriaLayoutAndTableDecoder {
    val BLOCK_CLASSES = arrayOf(
        "Text", "Heading", "Title", "PageHeader", "PageFooter", "List", "Table",
        "Caption", "Footnote", "Formula", "Code", "FigureText", "KeyValue",
    )

    const val FEAT_DIM = 68
    const val N_FOURIER = 8
    const val DARK = 170
    const val DEFAULT_IMG_SIDE = 768
    const val CELL_MARGIN = 1.5f
    const val STACK_GAP = 0.8f
    const val GATE = 3.0f
    const val AXIAL_MERGE_R_TH = 3.0f
    const val AXIAL_MERGE_D_TH = 99.0f

    private fun isNumericText(t: String): Boolean {
        val s = t.trim().removeSuffix("%").replace(",", "").replace(" ", "")
        if (s.isEmpty()) return false
        var hasDigit = false
        for (ch in s) {
            if (ch.isDigit()) {
                hasDigit = true
            } else if (ch !in "+-.()$€£¥₹") {
                return false
            }
        }
        return hasDigit
    }

    /**
     * Exact 8-connected union-find port of `features.rs::detect_rules` (LiteParse) with
     * dark-background interior sliver suppression so solid dark banners and white-on-dark
     * header text never fragment into spurious thin rules.
     */
    fun detectRules(gray: ByteArray, wPx: Int, hPx: Int, scalePtToPx: Float): OcriaRules {
        if (wPx <= 0 || hPx <= 0 || gray.size < wPx * hPx) return OcriaRules(emptyList(), emptyList())
        val safeScale = scalePtToPx.coerceAtLeast(0.01f)
        val lh = max(15, (wPx * 0.03f).toInt())
        val lv = max(15, (hPx * 0.03f).toInt())
        val maxThick = 2.5f * safeScale
        val flankOff = max(2, Math.rint(1.2 * safeScale.toDouble()).toInt())

        val hRuns = Array(hPx) { ArrayList<Int>() } // flat pairs [s0, e0, s1, e1, ...]
        for (y in 0 until hPx) {
            val off = y * wPx
            var start = -1
            for (x in 0 until wPx) {
                val dark = (gray[off + x].toInt() and 0xFF) < DARK
                if (dark && start < 0) {
                    start = x
                } else if (!dark && start >= 0) {
                    if (x - start >= lh) {
                        hRuns[y].add(start)
                        hRuns[y].add(x - 1)
                    }
                    start = -1
                }
            }
            if (start >= 0 && wPx - start >= lh) {
                hRuns[y].add(start)
                hRuns[y].add(wPx - 1)
            }
        }

        val vRuns = Array(wPx) { ArrayList<Int>() }
        for (x in 0 until wPx) {
            var start = -1
            for (y in 0 until hPx) {
                val dark = (gray[y * wPx + x].toInt() and 0xFF) < DARK
                if (dark && start < 0) {
                    start = y
                } else if (!dark && start >= 0) {
                    if (y - start >= lv) {
                        vRuns[x].add(start)
                        vRuns[x].add(y - 1)
                    }
                    start = -1
                }
            }
            if (start >= 0 && hPx - start >= lv) {
                vRuns[x].add(start)
                vRuns[x].add(hPx - 1)
            }
        }

        fun hasLightFlank(isHorizontal: Boolean, l0: Int, l1: Int, a0: Int, a1: Int): Boolean {
            val orthoMax = if (isHorizontal) hPx - 1 else wPx - 1
            val pLow = l0 - flankOff
            val pHigh = l1 + flankOff
            val checkLow = pLow >= 0
            val checkHigh = pHigh <= orthoMax
            // Touching an image edge has no interior proof on that side; keep edge borders.
            if (!checkLow || !checkHigh) return true
            val span = (a1 - a0 + 1).coerceAtLeast(1)
            val step = max(1, span / 48)
            var lowLight = 0
            var highLight = 0
            var samples = 0
            var t = a0
            while (t <= a1) {
                val gLow = if (isHorizontal) gray[pLow * wPx + t].toInt() and 0xFF else gray[t * wPx + pLow].toInt() and 0xFF
                val gHigh = if (isHorizontal) gray[pHigh * wPx + t].toInt() and 0xFF else gray[t * wPx + pHigh].toInt() and 0xFF
                if (gLow >= DARK) lowLight++
                if (gHigh >= DARK) highLight++
                samples++
                t += step
            }
            if (samples == 0) return true
            val lowRatio = lowLight.toFloat() / samples.toFloat()
            val highRatio = highLight.toFloat() / samples.toFloat()
            // Keep if at least one side is substantially light paper (covers shaded-cell borders too).
            return lowRatio >= 0.35f || highRatio >= 0.35f
        }

        fun round1(v: Float): Float = Math.rint((v * 10f).toDouble()).toFloat() / 10f

        fun extractComponents(runsByLine: Array<ArrayList<Int>>, isHorizontal: Boolean): List<FloatArray> {
            val linesN = runsByLine.size
            val first = IntArray(linesN + 1)
            var total = 0
            for (line in 0 until linesN) {
                first[line] = total
                total += runsByLine[line].size / 2
            }
            first[linesN] = total
            if (total == 0) return emptyList()

            val runLine = IntArray(total)
            val runS = IntArray(total)
            val runE = IntArray(total)
            var k = 0
            for (line in 0 until linesN) {
                val rs = runsByLine[line]
                var ri = 0
                while (ri < rs.size) {
                    runLine[k] = line
                    runS[k] = rs[ri]
                    runE[k] = rs[ri + 1]
                    k++
                    ri += 2
                }
            }

            val parent = IntArray(total) { it }
            fun root(start: Int): Int {
                var x = start
                while (parent[x] != x) {
                    parent[x] = parent[parent[x]]
                    x = parent[x]
                }
                return x
            }

            // Two-pointer 8-connected merge over sorted runs on adjacent lines.
            for (line in 1 until linesN) {
                val aStart = first[line - 1]
                val aEnd = first[line]
                val bStart = first[line]
                val bEnd = first[line + 1]
                if (aStart == aEnd || bStart == bEnd) continue
                var ai = aStart
                var bi = bStart
                while (ai < aEnd && bi < bEnd) {
                    val s0 = runS[ai]
                    val e0 = runE[ai]
                    val s1 = runS[bi]
                    val e1 = runE[bi]
                    if (s1 <= e0 + 1 && e1 + 1 >= s0) {
                        val ra = root(ai)
                        val rb = root(bi)
                        if (ra != rb) parent[ra] = rb
                    }
                    if (e0 <= e1) ai++ else bi++
                }
            }

            val compL0 = IntArray(total) { Int.MAX_VALUE }
            val compL1 = IntArray(total) { -1 }
            val compS = IntArray(total) { Int.MAX_VALUE }
            val compE = IntArray(total) { -1 }
            for (i in 0 until total) {
                val r = root(i)
                val l = runLine[i]
                if (l < compL0[r]) compL0[r] = l
                if (l > compL1[r]) compL1[r] = l
                if (runS[i] < compS[r]) compS[r] = runS[i]
                if (runE[i] > compE[r]) compE[r] = runE[i]
            }

            val out = ArrayList<FloatArray>()
            for (i in 0 until total) {
                if (compL1[i] < 0) continue
                val l0 = compL0[i]
                val l1 = compL1[i]
                val s = compS[i]
                val e = compE[i]
                val thick = (l1 - l0 + 1).toFloat()
                if (thick > maxThick) continue
                if (!hasLightFlank(isHorizontal, l0, l1, s, e)) continue
                val mid = (l0.toFloat() + thick * 0.5f) / safeScale
                val a0 = s.toFloat() / safeScale
                val a1 = (e + 1).toFloat() / safeScale
                out += floatArrayOf(round1(mid), round1(a0), round1(a1))
            }
            return out
        }

        return OcriaRules(
            h = extractComponents(hRuns, isHorizontal = true),
            v = extractComponents(vRuns, isHorizontal = false),
        )
    }

    /** Exact `[N * 68]` float32 LayoutNet unit features (`features.rs::unit_features`). */
    fun buildUnitFeatures(units: List<OcriaLayoutUnit>, wPt: Float, hPt: Float, rules: OcriaRules?): FloatArray {
        val n = units.size
        if (n == 0) return FloatArray(0)
        val wPg = max(wPt, 1f)
        val hPg = max(hPt, 1f)
        val f = FloatArray(n * FEAT_DIM)
        val hs = FloatArray(n) { max(units[it].h, 0.5f) }
        val sortedHs = hs.sortedArray()
        val hm = max(sortedHs[n / 2], 0.5f)
        val mid = FloatArray(n) { 0.5f * (units[it].bx[1] + units[it].bx[3]) }

        // Per-unit rule proximity flags [N, 4]
        val rf = FloatArray(n * 4)
        if (rules != null) {
            for (i in 0 until n) {
                val pb = units[i].pbox
                val hh = hs[i]
                for (r in rules.h) {
                    if (min(pb[2], r[2]) - max(pb[0], r[1]) > 0f) {
                        val above = pb[1] - r[0]
                        val below = r[0] - pb[3]
                        if (above >= -0.3f * hh && above < 1.5f * hh) rf[i * 4] = 1f
                        if (below >= -0.3f * hh && below < 1.5f * hh) rf[i * 4 + 1] = 1f
                    }
                }
                for (r in rules.v) {
                    if (min(pb[3], r[2]) - max(pb[1], r[1]) > 0f) {
                        val left = pb[0] - r[0]
                        val right = r[0] - pb[2]
                        if (left >= -0.3f * hh && left < 2.0f * hh) rf[i * 4 + 2] = 1f
                        if (right >= -0.3f * hh && right < 2.0f * hh) rf[i * 4 + 3] = 1f
                    }
                }
            }
        }

        for (i in 0 until n) {
            val u = units[i]
            val bx = u.bx
            var nRow = 0f
            var maxLeftX1 = Float.NEGATIVE_INFINITY
            var minRightX0 = Float.POSITIVE_INFINITY
            for (j in 0 until n) {
                if (abs(mid[j] - mid[i]) < 0.5f * max(hs[j], hs[i])) {
                    nRow += 1f
                    if (j != i) {
                        if (units[j].bx[2] <= bx[0] + 0.5f * hs[i] && units[j].bx[2] > maxLeftX1) {
                            maxLeftX1 = units[j].bx[2]
                        }
                        if (units[j].bx[0] >= bx[2] - 0.5f * hs[i] && units[j].bx[0] < minRightX0) {
                            minRightX0 = units[j].bx[0]
                        }
                    }
                }
            }
            val gapL = if (maxLeftX1.isFinite()) min(20f, (bx[0] - maxLeftX1) / hm) else 20f
            val gapR = if (minRightX0.isFinite()) min(20f, (minRightX0 - bx[2]) / hm) else 20f

            val cx = (bx[0] + bx[2]) * 0.5f / wPg
            val cy = (bx[1] + bx[3]) * 0.5f / hPg
            val t = u.text
            val tlen = t.length.toFloat()
            val nAlpha = t.count { it.isLetter() }.toFloat()
            val nDig = t.count { it.isDigit() }.toFloat()
            val nUp = t.count { it.isUpperCase() }.toFloat()
            val tr = t.trimEnd()
            val words = t.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+"))?.size?.toFloat() ?: 0f

            val off = i * FEAT_DIM
            f[off + 0] = cx
            f[off + 1] = cy
            f[off + 2] = (bx[2] - bx[0]) / wPg
            f[off + 3] = (bx[3] - bx[1]) / hPg
            f[off + 4] = bx[0] / wPg
            f[off + 5] = bx[2] / wPg
            f[off + 6] = bx[1] / hPg
            f[off + 7] = bx[3] / hPg
            f[off + 8] = hs[i] / hm
            f[off + 9] = (ln(1.0 + tlen) / 5.0).toFloat()
            f[off + 10] = (ln(1.0 + words) / 3.0).toFloat()
            f[off + 11] = nDig / max(tlen, 1f)
            f[off + 12] = nAlpha / max(tlen, 1f)
            f[off + 13] = nUp / max(nAlpha, 1f)
            f[off + 14] = if (isNumericText(t)) 1f else 0f
            f[off + 15] = if (tr.isNotEmpty() && tr.last() in ".:;,") 1f else 0f
            f[off + 16] = (ln(1.0 + nRow) / 3.0).toFloat()
            f[off + 17] = gapL / 20f
            f[off + 18] = gapR / 20f
            f[off + 19] = if (u.bold == true) 1f else 0f
            f[off + 20] = if (u.bold != null) 1f else 0f

            var k = 21
            for (q in 0 until N_FOURIER) {
                val fr = (1 shl q).toDouble() * Math.PI
                f[off + k] = sin(fr * cx).toFloat()
                f[off + k + 1] = cos(fr * cx).toFloat()
                f[off + k + 2] = sin(fr * cy).toFloat()
                f[off + k + 3] = cos(fr * cy).toFloat()
                k += 4
            }
            // k == 53: 8 projection slots remain 0 for OCR units
            k += 8
            if (rules != null) {
                f[off + k] = rf[i * 4]
                f[off + k + 1] = rf[i * 4 + 1]
                f[off + k + 2] = rf[i * 4 + 2]
                f[off + k + 3] = rf[i * 4 + 3]
                f[off + k + 4] = 1f
            }
            k += 5
            f[off + k] = -1f
            f[off + k + 1] = -1f
        }
        return f
    }

    /** Exact `[N * N * 2]` rule-crossing pair feature tensor capped at 3 crossings. */
    fun buildPairRuleFeatures(units: List<OcriaLayoutUnit>, rules: OcriaRules?): FloatArray {
        val n = units.size
        val out = FloatArray(n * n * 2)
        if (rules == null || n == 0) return out
        val cx = FloatArray(n) { 0.5f * (units[it].pbox[0] + units[it].pbox[2]) }
        val cy = FloatArray(n) { 0.5f * (units[it].pbox[1] + units[it].pbox[3]) }
        for (i in 0 until n) {
            val bi = units[i].pbox
            for (j in i + 1 until n) {
                val bj = units[j].pbox
                val loY = min(cy[i], cy[j])
                val hiY = max(cy[i], cy[j])
                var hCross = 0
                for (r in rules.h) {
                    if (r[0] > loY && r[0] < hiY &&
                        r[1] <= bi[2] && r[2] >= bi[0] &&
                        r[1] <= bj[2] && r[2] >= bj[0]
                    ) {
                        hCross++
                        if (hCross >= 3) break
                    }
                }
                val loX = min(cx[i], cx[j])
                val hiX = max(cx[i], cx[j])
                var vCross = 0
                for (r in rules.v) {
                    if (r[0] > loX && r[0] < hiX &&
                        r[1] <= bi[3] && r[2] >= bi[1] &&
                        r[1] <= bj[3] && r[2] >= bj[1]
                    ) {
                        vCross++
                        if (vCross >= 3) break
                    }
                }
                val hv = hCross.toFloat() / 3f
                val vv = vCross.toFloat() / 3f
                val ij = (i * n + j) * 2
                val ji = (j * n + i) * 2
                out[ij] = hv; out[ij + 1] = vv
                out[ji] = hv; out[ji + 1] = vv
            }
        }
        return out
    }

    /** Exact `(canvas [1,1,side,side], boxes [1,N,4], valid [1,2])` input builder. */
    fun buildLayoutImageInputs(
        resizedGrayBytes: ByteArray,
        tw: Int,
        th: Int,
        origW: Int,
        origH: Int,
        units: List<OcriaLayoutUnit>,
        dpi: Float,
        side: Int = DEFAULT_IMG_SIDE,
    ): Triple<FloatArray, FloatArray, FloatArray> {
        val canvas = FloatArray(side * side)
        for (y in 0 until th) {
            val sOff = y * tw
            val dOff = y * side
            for (x in 0 until tw) {
                canvas[dOff + x] = (255f - (resizedGrayBytes[sOff + x].toInt() and 0xFF)) / 255f
            }
        }
        val s = side.toFloat() / max(max(origW, origH), 1).toFloat()
        val fBox = (dpi / 72f) * s / side.toFloat()
        val boxes = FloatArray(units.size * 4)
        for (i in units.indices) {
            val pb = units[i].pbox
            boxes[i * 4] = (pb[0] * fBox).coerceIn(0f, 1f)
            boxes[i * 4 + 1] = (pb[1] * fBox).coerceIn(0f, 1f)
            boxes[i * 4 + 2] = (pb[2] * fBox).coerceIn(0f, 1f)
            boxes[i * 4 + 3] = (pb[3] * fBox).coerceIn(0f, 1f)
        }
        val valid = floatArrayOf(tw.toFloat() / side.toFloat(), th.toFloat() / side.toFloat())
        return Triple(canvas, boxes, valid)
    }

    fun avgLink(
        p: DoubleArray,
        n: Int,
        thresh: Double = 0.0,
        cancelled: AtomicBoolean? = null,
        checkpoint: (() -> Unit)? = null,
    ): List<List<Int>> {
        if (n == 0) return emptyList()
        val groups = ArrayList<MutableList<Int>>(n)
        for (i in 0 until n) groups += mutableListOf(i)
        val s = p.copyOf()
        val cnt = DoubleArray(n * n) { 1.0 }
        val alive = ArrayList<Int>(n)
        for (i in 0 until n) alive += i

        var iter = 0
        while (alive.size > 1) {
            if ((iter++ and 15) == 0) {
                checkpoint?.invoke()
                if (cancelled?.get() == true) throw CancellationException("OCRia table clustering cancelled")
            }
            var bestVal = Double.NEGATIVE_INFINITY
            var bestIa = -1
            var bestIb = -1
            for (ia in alive.indices) {
                val ga = alive[ia]
                for (ib in ia + 1 until alive.size) {
                    val gb = alive[ib]
                    val v = s[ga * n + gb] / cnt[ga * n + gb]
                    if (v > bestVal) {
                        bestVal = v
                        bestIa = ia
                        bestIb = ib
                    }
                }
            }
            if (bestIa < 0 || bestVal <= thresh) break
            val ga = alive[bestIa]
            val gb = alive[bestIb]
            groups[ga].addAll(groups[gb])
            for (k in 0 until n) {
                s[ga * n + k] += s[gb * n + k]
                s[k * n + ga] += s[k * n + gb]
                cnt[ga * n + k] += cnt[gb * n + k]
                cnt[k * n + ga] += cnt[k * n + gb]
            }
            alive.removeAt(bestIb)
        }
        return alive.map { groups[it].sorted() }
    }

    private fun spanLink(p: DoubleArray, n: Int): List<List<Int>> {
        if (n <= 1) return List(n) { listOf(it) }
        val br = HashSet<Int>()
        for (i in 0 until n) {
            val nb = (0 until n).filter { it != i && p[i * n + it] > 0.0 }
            if (nb.size < 2) continue
            var tot = 0
            var negc = 0
            for (a in nb.indices) {
                for (b in a + 1 until nb.size) {
                    tot++
                    if (p[nb[a] * n + nb[b]] < -1.0) negc++
                }
            }
            if (tot > 0 && negc.toDouble() / tot.toDouble() > 0.3) br += i
        }
        val core = (0 until n).filter { it !in br }
        if (core.isEmpty()) return avgLink(p, n, 0.0)
        val m = core.size
        val sub = DoubleArray(m * m)
        for (a in 0 until m) {
            for (b in 0 until m) sub[a * m + b] = p[core[a] * n + core[b]]
        }
        val groups = avgLink(sub, m, 0.0).map { g -> g.map { core[it] }.toMutableList() }
        for (i in br) {
            val means = groups.map { g -> g.sumOf { p[i * n + it] } / max(g.size, 1).toDouble() }
            val hits = means.indices.filter { means[it] > 0.0 }.ifEmpty {
                listOf(means.indices.maxByOrNull { means[it] } ?: 0)
            }
            for (k in hits) groups[k] += i
        }
        return groups.map { it.sorted() }
    }

    private fun readingOrderIndices(boxes: List<FloatArray>): List<Int> {
        val order = boxes.indices.sortedBy { boxes[it][1] }
        val lines = ArrayList<Triple<FloatArray, MutableList<Int>, Int>>() // [y0,y1], idxs, dummy
        for (k in order) {
            val b = boxes[k]
            var placed = false
            for (ln in lines) {
                val ov = min(ln.first[1], b[3]) - max(ln.first[0], b[1])
                if (ov > 0.5f * min(ln.first[1] - ln.first[0], b[3] - b[1])) {
                    ln.second += k
                    ln.first[0] = min(ln.first[0], b[1])
                    ln.first[1] = max(ln.first[1], b[3])
                    placed = true
                    break
                }
            }
            if (!placed) lines += Triple(floatArrayOf(b[1], b[3]), mutableListOf(k), 0)
        }
        lines.sortBy { it.first[0] }
        val out = ArrayList<Int>(boxes.size)
        for (ln in lines) {
            ln.second.sortBy { boxes[it][0] }
            out.addAll(ln.second)
        }
        return out
    }

    private fun bboxOfUnits(units: List<OcriaLayoutUnit>, idxs: List<Int>): FloatArray {
        var x0 = Float.POSITIVE_INFINITY
        var y0 = Float.POSITIVE_INFINITY
        var x1 = Float.NEGATIVE_INFINITY
        var y1 = Float.NEGATIVE_INFINITY
        for (i in idxs) {
            val b = units[i].bx
            if (b[0] < x0) x0 = b[0]
            if (b[1] < y0) y0 = b[1]
            if (b[2] > x1) x1 = b[2]
            if (b[3] > y1) y1 = b[3]
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    /**
     * Exact port of `decode_tables_from_logits` + optional C++17 `TNMX E` axial head refinement.
     * `nodeLogits`: `[N, 2]`, `pairLogits`: `[5, N, N]`, `xEmb`: `[N, D]` (`D = 256`).
     */
    fun decodeTablesFromLogits(
        units: List<OcriaLayoutUnit>,
        nodeLogits: FloatArray,
        pairLogits: FloatArray,
        xEmb: FloatArray? = null,
        embDim: Int = 256,
        axialForward: ((gridFeatures: FloatArray, rows: Int, cols: Int) -> OcrAxialOutputs)? = null,
        rules: OcriaRules? = null,
        cancelled: AtomicBoolean? = null,
        checkpoint: (() -> Unit)? = null,
    ): Pair<List<OcriaDecodedTable>, Boolean> {
        checkpoint?.invoke()
        if (cancelled?.get() == true) throw CancellationException("OCRia table decode cancelled")
        val n = units.size
        val on = (0 until n).filter { nodeLogits[it * 2] > 0f }
        if (on.size < 2) return emptyList<OcriaDecodedTable>() to false
        val mOn = on.size
        val subP0 = DoubleArray(mOn * mOn)
        for (a in 0 until mOn) {
            for (b in 0 until mOn) subP0[a * mOn + b] = pairLogits[on[a] * n + on[b]].toDouble()
        }
        val groups = avgLink(subP0, mOn, 0.0, cancelled, checkpoint)
            .filter { it.size >= 2 }
            .map { g -> g.map { on[it] }.toMutableList() }
        if (groups.isEmpty()) return emptyList<OcriaDecodedTable>() to false

        val taken = BooleanArray(n)
        for (g in groups) for (i in g) taken[i] = true
        for (g in groups) {
            val gb = bboxOfUnits(units, g)
            for (i in 0 until n) {
                if (taken[i] || nodeLogits[i * 2] < -8f) continue
                val ux = 0.5f * (units[i].bx[0] + units[i].bx[2])
                val uy = 0.5f * (units[i].bx[1] + units[i].bx[3])
                if (ux in gb[0]..gb[2] && uy in gb[1]..gb[3]) {
                    g += i
                    taken[i] = true
                }
            }
            g.sort()
        }

        var usedAxial = false
        val tables = ArrayList<OcriaDecodedTable>(groups.size)
        for (g in groups) {
            checkpoint?.invoke()
            if (cancelled?.get() == true) throw CancellationException("OCRia table decode cancelled")
            var grid = decodeOneGrid(units, g, nodeLogits, pairLogits)
            if (axialForward != null && xEmb != null && grid.nRows >= 2 && grid.nCols >= 2) {
                val refined = refineGridAxial(xEmb, embDim, units, g, grid, axialForward)
                if (refined != null) {
                    grid = refined
                    usedAxial = true
                }
            }
            if (rules != null) {
                grid = refineGridWithPrintedRules(grid, rules)
            }
            tables += grid
        }
        tables.sortWith(compareBy<OcriaDecodedTable> { it.bboxPt[1] }.thenBy { it.bboxPt[0] })
        return tables to usedAxial
    }

    private fun decodeOneGrid(
        units: List<OcriaLayoutUnit>,
        idx: List<Int>,
        nodeLogits: FloatArray,
        pairLogits: FloatArray,
    ): OcriaDecodedTable {
        val n = units.size
        val m = idx.size
        val nn = n * n
        val bxs = idx.map { units[it].bx }
        val hh = FloatArray(m) { max(bxs[it][3] - bxs[it][1], 1e-3f) }
        val cellP = DoubleArray(m * m)
        for (a in 0 until m) {
            for (b in 0 until m) {
                val vgap = max(bxs[b][1] - bxs[a][3], bxs[a][1] - bxs[b][3])
                val xov = min(bxs[a][2], bxs[b][2]) - max(bxs[a][0], bxs[b][0])
                val lim = STACK_GAP * min(hh[a], hh[b])
                val f = if (vgap > -0.5f * hh[a] && vgap < lim && xov > 0f) {
                    val p1 = pairLogits[nn + idx[a] * n + idx[b]]
                    val p2 = pairLogits[2 * nn + idx[a] * n + idx[b]]
                    min(p1, p2) - CELL_MARGIN
                } else {
                    Float.NEGATIVE_INFINITY
                }
                val p3 = pairLogits[3 * nn + idx[a] * n + idx[b]]
                cellP[a * m + b] = max(p3, f).toDouble()
            }
        }
        val cellsIdx = avgLink(cellP, m, 0.0)
        val nc = cellsIdx.size
        val cb = cellsIdx.map { c -> bboxOfUnits(units, c.map { idx[it] }) }

        fun cellLogits(headK: Int, lo: Int, hi: Int): DoubleArray {
            val mat = DoubleArray(nc * nc)
            val base = headK * nn
            for (a in 0 until nc) {
                for (b in a + 1 until nc) {
                    var sum = 0.0
                    for (i in cellsIdx[a]) for (j in cellsIdx[b]) sum += pairLogits[base + idx[i] * n + idx[j]].toDouble()
                    var v = sum / (cellsIdx[a].size * cellsIdx[b].size).toDouble()
                    if (min(cb[a][hi], cb[b][hi]) - max(cb[a][lo], cb[b][lo]) <= 0f) v -= GATE
                    mat[a * nc + b] = v
                    mat[b * nc + a] = v
                }
            }
            return mat
        }

        val rows = (if (nc > 1) spanLink(cellLogits(1, 1, 3), nc) else listOf(listOf(0)))
            .sortedBy { g -> g.sumOf { (cb[it][1] + cb[it][3]) * 0.5 } / max(g.size, 1) }
        val cols = (if (nc > 1) spanLink(cellLogits(2, 0, 2), nc) else listOf(listOf(0)))
            .sortedBy { g -> g.sumOf { (cb[it][0] + cb[it][2]) * 0.5 } / max(g.size, 1) }

        val rIn = Array(nc) { ArrayList<Int>() }
        val cIn = Array(nc) { ArrayList<Int>() }
        rows.forEachIndexed { r, g -> for (c in g) rIn[c] += r }
        cols.forEachIndexed { col, g -> for (c in g) cIn[c] += col }

        val nRows0 = rows.size
        val nCols0 = cols.size
        val owner = Array(nRows0) { IntArray(nCols0) { -1 } }
        val placed = ArrayList<OcriaGridCell>(nc)
        val order = (0 until nc).sortedWith(compareBy<Int> { rIn[it].minOrNull() ?: 0 }.thenBy { cIn[it].minOrNull() ?: 0 })
        for (c in order) {
            var r0 = rIn[c].minOrNull() ?: 0
            var r1 = rIn[c].maxOrNull() ?: r0
            var c0 = cIn[c].minOrNull() ?: 0
            var c1 = cIn[c].maxOrNull() ?: c0
            val textBoxes = cellsIdx[c].map { units[idx[it]].bx }
            val txt = readingOrderIndices(textBoxes).joinToString(" ") { units[idx[cellsIdx[c][it]]].text }
            val occupied = (r0..r1).any { rr -> (c0..c1).any { cc -> owner[rr][cc] != -1 } }
            if (occupied) {
                var freeR = -1
                var freeC = -1
                loop@ for (rr in r0..r1) for (cc in c0..c1) if (owner[rr][cc] == -1) {
                    freeR = rr; freeC = cc; break@loop
                }
                if (freeR < 0) {
                    val o = owner[r0][c0]
                    val prev = placed[o]
                    placed[o] = prev.copy(text = "${prev.text} $txt".trim())
                    continue
                }
                r0 = freeR; r1 = freeR; c0 = freeC; c1 = freeC
            }
            val pi = placed.size
            placed += OcriaGridCell(r0, c0, r1, c1, txt, cb[c])
            for (rr in r0..r1) for (cc in c0..c1) owner[rr][cc] = pi
        }

        val headRows = ArrayList<Int>()
        rows.forEachIndexed { r, g ->
            val us = g.flatMap { cellsIdx[it] }
            if (us.isNotEmpty()) {
                val hdrCount = us.count { nodeLogits[idx[it] * 2 + 1] > 0f }
                if (hdrCount.toFloat() / us.size.toFloat() > 0.5f) headRows += r
            }
        }
        return OcriaDecodedTable(placed, headRows, nRows0, nCols0, bboxOfUnits(units, idx), idx)
    }

    private fun refineGridAxial(
        xEmb: FloatArray,
        d: Int,
        units: List<OcriaLayoutUnit>,
        group: List<Int>,
        grid: OcriaDecodedTable,
        axialForward: (gridFeatures: FloatArray, rows: Int, cols: Int) -> OcrAxialOutputs,
    ): OcriaDecodedTable? {
        val nRows = grid.nRows
        val nCols = grid.nCols
        if (nRows < 2 || nCols < 2 || nRows > 110 || nCols > 48) return null
        val tb = bboxOfUnits(units, group)
        val tw = max(tb[2] - tb[0], 1f)
        val th = max(tb[3] - tb[1], 1f)
        fun nx(v: Float) = ((v - tb[0]) / tw).coerceIn(0f, 1f)
        fun ny(v: Float) = ((v - tb[1]) / th).coerceIn(0f, 1f)

        val rowLo = FloatArray(nRows) { Float.POSITIVE_INFINITY }
        val rowHi = FloatArray(nRows) { Float.NEGATIVE_INFINITY }
        val colLo = FloatArray(nCols) { Float.POSITIVE_INFINITY }
        val colHi = FloatArray(nCols) { Float.NEGATIVE_INFINITY }
        for (c in grid.cells) {
            if (c.r0 == c.r1 && c.r0 < nRows) {
                rowLo[c.r0] = min(rowLo[c.r0], ny(c.bx[1]))
                rowHi[c.r0] = max(rowHi[c.r0], ny(c.bx[3]))
            }
            if (c.c0 == c.c1 && c.c0 < nCols) {
                colLo[c.c0] = min(colLo[c.c0], nx(c.bx[0]))
                colHi[c.c0] = max(colHi[c.c0], nx(c.bx[2]))
            }
        }
        fun fillBands(lo: FloatArray, hi: FloatArray) {
            val m = lo.size
            val valid = (0 until m).filter { lo[it].isFinite() && hi[it].isFinite() && hi[it] > lo[it] }
            if (valid.isEmpty()) {
                for (k in 0 until m) { lo[k] = k.toFloat() / m; hi[k] = (k + 1).toFloat() / m }
                return
            }
            for (k in 0 until m) {
                if (lo[k].isFinite() && hi[k].isFinite() && hi[k] > lo[k]) continue
                val lt = valid.lastOrNull { it < k }
                val rt = valid.firstOrNull { it > k }
                val (center, bandH) = when {
                    lt != null && rt != null -> {
                        val t = (k - lt).toFloat() / (rt - lt).toFloat()
                        ((1f - t) * 0.5f * (lo[lt] + hi[lt]) + t * 0.5f * (lo[rt] + hi[rt])) to
                            0.5f * ((hi[lt] - lo[lt]) + (hi[rt] - lo[rt]))
                    }
                    lt != null -> {
                        val bh = hi[lt] - lo[lt]
                        (hi[lt] + (k - lt) * bh - 0.5f * bh) to bh
                    }
                    rt != null -> {
                        val bh = hi[rt] - lo[rt]
                        (lo[rt] - (rt - k) * bh + 0.5f * bh) to bh
                    }
                    else -> 0.5f to (1f / m)
                }
                lo[k] = (center - 0.45f * bandH).coerceIn(0f, 1f)
                hi[k] = (center + 0.45f * bandH).coerceIn(min(1f, lo[k] + 1e-3f), 1f)
            }
            for (k in 0 until m - 1) {
                if (hi[k] > lo[k + 1]) {
                    val midV = 0.5f * (hi[k] + lo[k + 1])
                    hi[k] = max(lo[k] + 1e-4f, midV)
                    lo[k + 1] = min(hi[k + 1] - 1e-4f, midV)
                }
            }
        }
        fillBands(rowLo, rowHi)
        fillBands(colLo, colHi)
        val rowMid = FloatArray(nRows) { 0.5f * (rowLo[it] + rowHi[it]) }
        val colMid = FloatArray(nCols) { 0.5f * (colLo[it] + colHi[it]) }

        val featStride = d + 7
        val gf = FloatArray(nRows * nCols * featStride)
        val cnt = IntArray(nRows * nCols)
        for (ui in group) {
            val b = units[ui].bx
            val ux = nx(0.5f * (b[0] + b[2]))
            val uy = ny(0.5f * (b[1] + b[3]))
            val r = (0 until nRows).minBy { abs(rowMid[it] - uy) }
            val c = (0 until nCols).minBy { abs(colMid[it] - ux) }
            val gOff = (r * nCols + c) * featStride
            val eOff = ui * d
            for (k in 0 until d) gf[gOff + k] += xEmb[eOff + k]
            cnt[r * nCols + c]++
        }
        for (r in 0 until nRows) {
            for (c in 0 until nCols) {
                val cellIdx = r * nCols + c
                val gOff = cellIdx * featStride
                if (cnt[cellIdx] > 0) {
                    val inv = 1f / cnt[cellIdx].toFloat()
                    for (k in 0 until d) gf[gOff + k] *= inv
                    gf[gOff + d] = 1f
                }
                gf[gOff + d + 1] = colLo[c]
                gf[gOff + d + 2] = rowLo[r]
                gf[gOff + d + 3] = colHi[c]
                gf[gOff + d + 4] = rowHi[r]
                gf[gOff + d + 5] = colHi[c] - colLo[c]
                gf[gOff + d + 6] = rowHi[r] - rowLo[r]
            }
        }

        val ax = axialForward(gf, nRows, nCols)
        val total = nRows * nCols
        val owner = IntArray(total) { it }
        val comps = Array(total) { idx -> intArrayOf(idx / nCols, idx / nCols, idx % nCols, idx % nCols, 1) }
        val compOcc = BooleanArray(total)
        val cellSlots = arrayOfNulls<Pair<Int, Int>>(grid.cells.size)

        grid.cells.forEachIndexed { ci, cell ->
            if (cell.text.isBlank()) return@forEachIndexed
            val r0 = cell.r0.coerceAtMost(nRows - 1)
            val r1 = cell.r1.coerceIn(r0, nRows - 1)
            val c0 = cell.c0.coerceAtMost(nCols - 1)
            val c1 = cell.c1.coerceIn(c0, nCols - 1)
            val sr = if (r0 == r1) r0 else (r0..r1).minBy { abs(rowMid[it] - ny(0.5f * (cell.bx[1] + cell.bx[3]))) }
            val sc = if (c0 == c1) c0 else (c0..c1).minBy { abs(colMid[it] - nx(0.5f * (cell.bx[0] + cell.bx[2]))) }
            cellSlots[ci] = sr to sc
            if (r0 == r1 && c0 == c1) {
                compOcc[sr * nCols + sc] = true
            } else {
                val ok = (r0..r1).all { rr -> (c0..c1).all { cc ->
                    val idx = rr * nCols + cc
                    owner[idx] == idx && !compOcc[idx]
                } }
                if (ok) {
                    val root = r0 * nCols + c0
                    comps[root] = intArrayOf(r0, r1, c0, c1, (r1 - r0 + 1) * (c1 - c0 + 1))
                    compOcc[root] = true
                    for (rr in r0..r1) for (cc in c0..c1) {
                        val idx = rr * nCols + cc
                        if (idx != root) { owner[idx] = root; comps[idx][4] = 0 }
                    }
                } else {
                    compOcc[sr * nCols + sc] = true
                }
            }
        }

        val edges = ArrayList<Triple<Float, Int, Int>>()
        for (r in 0 until nRows) for (c in 0 until nCols - 1) {
            val w = ax.mergeRightLogits[r * (nCols - 1) + c]
            if (w > AXIAL_MERGE_R_TH) edges += Triple(w, r * nCols + c, r * nCols + c + 1)
        }
        for (r in 0 until nRows - 1) for (c in 0 until nCols) {
            val w = ax.mergeDownLogits[r * nCols + c]
            if (w > AXIAL_MERGE_D_TH) edges += Triple(w, r * nCols + c, (r + 1) * nCols + c)
        }
        edges.sortByDescending { it.first }
        for ((_, a, b) in edges) {
            val ca = owner[a]
            val cbId = owner[b]
            if (ca == cbId || (compOcc[ca] && compOcc[cbId])) continue
            val aR0 = comps[ca][0]; val aR1 = comps[ca][1]; val aC0 = comps[ca][2]; val aC1 = comps[ca][3]; val aN = comps[ca][4]
            val bR0 = comps[cbId][0]; val bR1 = comps[cbId][1]; val bC0 = comps[cbId][2]; val bC1 = comps[cbId][3]; val bN = comps[cbId][4]
            val sameRows = aR0 == bR0 && aR1 == bR1 && (aC1 + 1 == bC0 || bC1 + 1 == aC0)
            val sameCols = aC0 == bC0 && aC1 == bC1 && (aR1 + 1 == bR0 || bR1 + 1 == aR0)
            if (!sameRows && !sameCols) continue
            comps[ca] = intArrayOf(min(aR0, bR0), max(aR1, bR1), min(aC0, bC0), max(aC1, bC1), aN + bN)
            compOcc[ca] = compOcc[ca] || compOcc[cbId]
            comps[cbId][4] = 0
            for (rr in bR0..bR1) for (cc in bC0..bC1) owner[rr * nCols + cc] = ca
        }

        val compToIdx = HashMap<Int, Int>()
        val rects = ArrayList<IntArray>()
        for (cid in 0 until total) {
            if (comps[cid][4] > 0) {
                compToIdx[cid] = rects.size
                rects += intArrayOf(comps[cid][0], comps[cid][1], comps[cid][2], comps[cid][3])
            }
        }
        val buckets = Array(rects.size) { ArrayList<Int>() }
        cellSlots.forEachIndexed { ci, slot ->
            if (slot != null) {
                val bi = compToIdx[owner[slot.first * nCols + slot.second]] ?: return@forEachIndexed
                buckets[bi] += ci
            }
        }
        val newCells = ArrayList<OcriaGridCell>()
        for (ri in rects.indices) {
            val cis = buckets[ri]
            if (cis.isEmpty()) continue
            val (r0, r1, c0, c1) = rects[ri]
            if (cis.size == 1) {
                val src = grid.cells[cis[0]]
                newCells += OcriaGridCell(r0, c0, r1, c1, src.text, src.bx.copyOf())
            } else {
                val boxes = cis.map { grid.cells[it].bx }
                val txt = readingOrderIndices(boxes).joinToString(" ") { grid.cells[cis[it]].text }
                val union = floatArrayOf(
                    boxes.minOf { it[0] }, boxes.minOf { it[1] },
                    boxes.maxOf { it[2] }, boxes.maxOf { it[3] },
                )
                newCells += OcriaGridCell(r0, c0, r1, c1, txt, union)
            }
        }
        newCells.sortWith(compareBy<OcriaGridCell> { it.r0 }.thenBy { it.c0 })
        return grid.copy(cells = newCells)
    }

    /**
     * Hybrid neural + geometric refinement for strongly bordered tables (`>= 3` horizontal rules
     * AND `>= 3` vertical rules spanning >= 55% of the table region). Reassigns single-span cell
     * row/col indices to printed rule bands while retaining LayoutNet header flags and axial
     * multi-cell merges verbatim. Never hardcodes document-specific row counts.
     */
    fun refineGridWithPrintedRules(table: OcriaDecodedTable, rules: OcriaRules): OcriaDecodedTable {
        if (table.cells.isEmpty()) return table
        val tb = table.bboxPt
        val tw = max(tb[2] - tb[0], 1f)
        val th = max(tb[3] - tb[1], 1f)
        val padX = max(4f, tw * 0.03f)
        val padY = max(4f, th * 0.03f)

        val hLines = rules.h.filter { r ->
            r[0] in (tb[1] - padY)..(tb[3] + padY) &&
                (min(r[2], tb[2] + padX) - max(r[1], tb[0] - padX)) >= tw * 0.55f
        }.map { it[0] }.sorted()
        val vLines = rules.v.filter { r ->
            r[0] in (tb[0] - padX)..(tb[2] + padX) &&
                (min(r[2], tb[3] + padY) - max(r[1], tb[1] - padY)) >= th * 0.55f
        }.map { it[0] }.sorted()

        fun dedupe(vals: List<Float>, minGap: Float): List<Float> {
            val out = ArrayList<Float>(vals.size)
            for (v in vals) {
                if (out.isEmpty() || v - out.last() >= minGap) out += v
            }
            return out
        }
        val rowEdges = dedupe(hLines, max(3f, th * 0.015f))
        val colEdges = dedupe(vLines, max(3f, tw * 0.015f))
        // Require a genuine complete bordered grid using exact integer cross-multiplication
        // (avoids rounded-down truncation where 6 cols accepted 4 cols under float 0.8f).
        if (rowEdges.size < 4 || colEdges.size < 4) return table
        val nRows = rowEdges.size - 1
        val nCols = colEdges.size - 1
        if (nRows * 5 < table.nRows * 4 || nCols * 5 < table.nCols * 4) {
            return table
        }
        // Upper-bound sanity guard: double borders/underlines must not explode table dimensions.
        if (nRows > table.nRows * 2 + 2 || nCols > table.nCols * 2 + 2) {
            return table
        }

        fun bandOf(center: Float, edges: List<Float>): Int {
            for (i in 0 until edges.size - 1) {
                if (center < edges[i + 1]) return i
            }
            return edges.size - 2
        }

        val bucket = LinkedHashMap<Pair<Int, Int>, MutableList<OcriaGridCell>>()
        for (c in table.cells) {
            val anchorY = if (c.r1 > c.r0) c.bx[1] + 2f else 0.5f * (c.bx[1] + c.bx[3])
            val anchorX = if (c.c1 > c.c0) c.bx[0] + 2f else 0.5f * (c.bx[0] + c.bx[2])
            val r0 = bandOf(anchorY, rowEdges).coerceIn(0, nRows - 1)
            val c0 = bandOf(anchorX, colEdges).coerceIn(0, nCols - 1)
            bucket.getOrPut(r0 to c0) { ArrayList(2) }.add(c)
        }
        // Reject destructive collisions where distinct non-merged neural cells collapse together.
        val snapped = bucket.entries.map { (pos, items) ->
            val (r0, c0) = pos
            val text = if (items.size == 1) {
                items[0].text
            } else {
                readingOrderIndices(items.map { it.bx }).joinToString(" ") { items[it].text }
            }
            val union = floatArrayOf(
                items.minOf { it.bx[0] },
                items.minOf { it.bx[1] },
                items.maxOf { it.bx[2] },
                items.maxOf { it.bx[3] },
            )
            // Preserve BOTH vertical rowSpan and horizontal colSpan from neural predictions.
            val spanR1 = if (items.size == 1 && items[0].r1 > items[0].r0) {
                bandOf(items[0].bx[3] - 2f, rowEdges).coerceIn(r0, nRows - 1)
            } else {
                r0
            }
            val spanC1 = if (items.size == 1 && items[0].c1 > items[0].c0) {
                bandOf(items[0].bx[2] - 2f, colEdges).coerceIn(c0, nCols - 1)
            } else {
                c0
            }
            OcriaGridCell(r0, c0, spanR1, spanC1, text, union)
        }.sortedWith(compareBy<OcriaGridCell> { it.r0 }.thenBy { it.c0 })

        // Never replace a rich neural table with a coarser snapped grid (`85%` via exact integer math).
        if (snapped.size * 20 < table.cells.size * 17) {
            return table
        }

        // Re-map header rows by majority vote of original cells landing in each snapped row
        // so one collapsed neural header row can never mark an entire data table as headers.
        val totalByRow = IntArray(nRows)
        val hdrByRow = IntArray(nRows)
        val origHeadSet = table.headRows.toSet()
        for (mc in table.cells) {
            val anchorY = if (mc.r1 > mc.r0) mc.bx[1] + 2f else 0.5f * (mc.bx[1] + mc.bx[3])
            val mappedR = bandOf(anchorY, rowEdges).coerceIn(0, nRows - 1)
            totalByRow[mappedR]++
            if (mc.r0 in origHeadSet) hdrByRow[mappedR]++
        }
        val headSet = (0 until nRows).filter { r ->
            totalByRow[r] > 0 && hdrByRow[r] * 2 > totalByRow[r]
        }
        return table.copy(
            cells = snapped,
            headRows = headSet,
            nRows = nRows,
            nCols = nCols,
        )
    }

    /** Exact port of `build_layout_blocks` (same_block + cls + antisymmetric reading-order precedence). */
    fun buildLayoutBlocks(
        units: List<OcriaLayoutUnit>,
        pairLogits: FloatArray,
        clsLogits: FloatArray,
        orderLogits: FloatArray?,
        cancelled: AtomicBoolean? = null,
        checkpoint: (() -> Unit)? = null,
    ): List<OcriaLayoutBlock> {
        val n = units.size
        if (n == 0 || pairLogits.size < 5 * n * n) return emptyList()
        val nn = n * n
        val p4 = DoubleArray(nn) { pairLogits[4 * nn + it].toDouble() }
        val groups = avgLink(p4, n, 0.0, cancelled, checkpoint)
        var blocks = groups.map { g ->
            val b = bboxOfUnits(units, g)
            var bestCls = 0
            var bestScore = Float.NEGATIVE_INFINITY
            for (c in BLOCK_CLASSES.indices) {
                var sum = 0f
                for (i in g) sum += clsLogits[i * BLOCK_CLASSES.size + c]
                if (sum > bestScore) { bestScore = sum; bestCls = c }
            }
            val txt = readingOrderIndices(g.map { units[it].bx }).joinToString(" ") { units[g[it]].text }
            OcriaLayoutBlock(b, bestCls, BLOCK_CLASSES[bestCls], txt, g)
        }

        if (orderLogits != null && blocks.size > 1) {
            val m = blocks.size
            val wins = IntArray(m)
            for (a in 0 until m) {
                val ua = blocks[a].unitIndices
                for (b in 0 until m) {
                    if (a == b) continue
                    val ub = blocks[b].unitIndices
                    var sum = 0.0
                    for (i in ua) for (j in ub) sum += (orderLogits[i * n + j] - orderLogits[j * n + i]).toDouble()
                    if (sum > 0.0) wins[a]++
                }
            }
            blocks = blocks.indices
                .sortedWith(compareByDescending<Int> { wins[it] }.thenBy { blocks[it].bboxPt[1] }.thenBy { blocks[it].bboxPt[0] })
                .map { blocks[it] }
        }
        return blocks
    }
}
