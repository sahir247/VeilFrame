package com.veilframe.app.ocr

import com.veilframe.app.cv.core.CvRuntime
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.geometry.Geometry
import org.opencv.imgproc.Imgproc

/** Canonical TL, TR, BR, BL text-line quadrilateral in pixel coordinates. */
data class OcriaQuad(
    val tl: Point,
    val tr: Point,
    val br: Point,
    val bl: Point,
) {
    fun toList(): List<Point> = listOf(tl, tr, br, bl)
}

data class OcriaBounds(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val width: Float get() = (x1 - x0).coerceAtLeast(0f)
    val height: Float get() = (y1 - y0).coerceAtLeast(0f)
}

data class OcriaDetectorOutput(
    val mainBoxes: List<OcriaQuad>,
    val faintBoxes: List<OcriaQuad>,
)

/** Axis-aligned pixel tile window for selective overlapping detector recovery. */
data class OcriaDetectorTile(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
) {
    val width: Int get() = (x1 - x0).coerceAtLeast(0)
    val height: Int get() = (y1 - y0).coerceAtLeast(0)
}

/** Rectified crop plus inverse `3x3` perspective homography mapping crop pixels back to source image. */
data class OcriaCropWithTransform(
    val rgb: Mat,
    val invHomography: DoubleArray,
    val rotated90Cw: Boolean,
    val preRotW: Int,
    val preRotH: Int,
)

data class OcriaProjectedWordQuad(
    val quadPx: List<Pair<Float, Float>>,
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
)

/**
 * Exact Kotlin + OpenCV 5.1.0 port of `tools/ocria_pipeline/golden_ref/{img_ops.py,detector.py,router_and_rec.py}`.
 * All OpenCV entry points are gated by [CvRuntime.requireAvailable] and deterministically release `Mat`s.
 */
object OcriaGeometryAndOps {
    const val SHRINK = 0.3f
    const val DET_MERGE = 0.6f
    const val ADAPTIVE_MIN_GAIN = 1.15f
    const val ADAPTIVE_MIN_TEXT_H = 6.0f
    const val ADAPTIVE_MIN_H = 14.0f
    const val ADAPTIVE_TARGET_H = 22.0f
    const val ADAPTIVE_MAX_SIDE = 3200
    const val ADAPTIVE_QUANTILE = 0.25f
    const val ADAPTIVE_MIN_COVER = 0.003f
    const val DISPLAY_RATIO = 3.0f
    const val FAINT_THRESH = 0.1f
    const val FAINT_MAX_COUNT = 24
    const val ROUTER_H = 32
    const val ROUTER_W = 512
    const val H_BASE = 32
    const val MAX_W_BASE = 1280
    const val BUCKET_W = 128
    const val JUNK_CONF = 0.8f
    const val SYMBOL_CONF = 0.7f

    val GROUPS = arrayOf("latin", "cjk", "rtl", "world")

    /** IEEE round-ties-to-even matching Rust `f64::round_ties_even` and Python `round()`. */
    fun roundTiesEven(x: Double): Int = Math.rint(x).toInt()

    /** BT.601 fixed-point grayscale matching `img_ops.py::rgb_to_gray`. */
    fun rgbBytesToGray(rgb: ByteArray, width: Int, height: Int): ByteArray {
        val count = width * height
        require(rgb.size >= count * 3) { "RGB buffer too small: ${rgb.size} < ${count * 3}" }
        val out = ByteArray(count)
        var si = 0
        for (di in 0 until count) {
            val r = rgb[si].toInt() and 0xFF
            val g = rgb[si + 1].toInt() and 0xFF
            val b = rgb[si + 2].toInt() and 0xFF
            out[di] = ((77 * r + 150 * g + 29 * b + 128) ushr 8).toByte()
            si += 3
        }
        return out
    }

    fun orderQuad(pts: List<Point>): OcriaQuad {
        require(pts.size == 4)
        val sortedX = pts.sortedWith(compareBy<Point> { it.x }.thenBy { it.y })
        val left = sortedX.subList(0, 2).sortedWith(compareBy<Point> { it.y }.thenBy { it.x })
        val right = sortedX.subList(2, 4).sortedWith(compareBy<Point> { it.y }.thenBy { it.x })
        return OcriaQuad(left[0], right[0], right[1], left[1])
    }

    fun boundsOfQuad(q: OcriaQuad): OcriaBounds {
        val x0 = min(min(q.tl.x, q.tr.x), min(q.br.x, q.bl.x)).toFloat()
        val y0 = min(min(q.tl.y, q.tr.y), min(q.br.y, q.bl.y)).toFloat()
        val x1 = max(max(q.tl.x, q.tr.x), max(q.br.x, q.bl.x)).toFloat()
        val y1 = max(max(q.tl.y, q.tr.y), max(q.br.y, q.bl.y)).toFloat()
        return OcriaBounds(x0, y0, x1, y1)
    }

    fun readingFrameTopLeft(q: OcriaQuad, flip: Boolean, sideways: Boolean, imgW: Int): Pair<Double, Double> =
        when {
            sideways -> q.tl.y to (imgW.toDouble() - q.tl.x)
            flip -> -q.tl.x to -q.tl.y
            else -> q.tl.x to q.tl.y
        }

    fun looksSideways(boxes: List<OcriaQuad>): Boolean {
        var total = 0
        var tall = 0
        for (q in boxes) {
            val b = boundsOfQuad(q)
            val w = max(b.width, 1f)
            val h = max(b.height, 1f)
            if (max(w / h, h / w) < 2f || max(w, h) < 25f) continue
            total++
            if (h > w) tall++
        }
        return total >= 3 && tall > total / 2
    }

    /**
     * Zero-recognition detector geometry check catching heavily fragmented sideways scans
     * (e.g. `scan_04` at 0°: 865 boxes, tallFrac=0.20, medAsp=1.38, p75Asp=1.58) so auto-rotate
     * skips cropping/routing/recognizing hundreds of vertical shards.
     */
    fun looksSidewaysDetectorGeometry(widths: List<Float>, heights: List<Float>): Boolean {
        val n = min(widths.size, heights.size)
        if (n < 25) return false
        val aspects = FloatArray(n)
        var tall = 0
        for (i in 0 until n) {
            val w = max(widths[i], 1f)
            val h = max(heights[i], 1f)
            aspects[i] = w / h
            if (h > w) tall++
        }
        aspects.sort()
        val tallFrac = tall.toFloat() / n
        val medAsp = aspects[n / 2]
        val p75Asp = aspects[(n * 3) / 4]
        return tallFrac >= 0.16f && medAsp < 2.2f && p75Asp < 3.0f
    }

    fun looksSidewaysDetectorGeometry(boxes: List<OcriaQuad>): Boolean {
        if (boxes.size < 25) return false
        val widths = ArrayList<Float>(boxes.size)
        val heights = ArrayList<Float>(boxes.size)
        for (q in boxes) {
            val b = boundsOfQuad(q)
            widths += b.width
            heights += b.height
        }
        return looksSidewaysDetectorGeometry(widths, heights)
    }

    /**
     * Detects sideways scans whose text detector fragmented vertical lines into many short
     * square-ish boxes (evading [looksSideways] and the `<8 words` sparse gate).
     */
    fun looksFragmentedSideways(
        lineTexts: List<String>,
        lineWidths: List<Float>,
        lineHeights: List<Float>,
    ): Boolean {
        val n = lineTexts.size
        if (n < 8) return false
        var charSum = 0
        var wordSum = 0
        var tallCount = 0
        for (i in 0 until n) {
            val t = lineTexts[i].trim()
            charSum += t.length
            wordSum += t.split(Regex("""\s+""")).count { it.isNotEmpty() }
            val w = lineWidths.getOrNull(i) ?: 0f
            val h = lineHeights.getOrNull(i) ?: 0f
            if (h > w && h >= 12f) tallCount++
        }
        val avgChars = charSum.toFloat() / n
        val avgWords = wordSum.toFloat() / n
        val tallFrac = tallCount.toFloat() / n
        return (n >= 10 && avgChars < 6.0f && avgWords < 1.5f) ||
            (tallFrac >= 0.20f && avgChars < 8.0f)
    }

    /**
     * Pure candidate acceptance check for OCRia auto-rotation so fragmented sideways scans
     * accept an upright rotation even when total word count less than doubles (line merges
     * turn 1-word vertical shards into coherent multi-word horizontal lines).
     */
    fun shouldAcceptOrientationCandidate(
        origWords: Int,
        origScore: Float,
        origAvgCharsPerLine: Float,
        origSidewaysOrFragmented: Boolean,
        candWords: Int,
        candScore: Float,
        candAvgCharsPerLine: Float,
        candSidewaysOrFragmented: Boolean,
        isFlipped180Only: Boolean,
        origWasAbortedPrecheck: Boolean = false,
        candLines: Int = 0,
        candMeanConfidence: Float = 0f,
    ): Boolean {
        if (isFlipped180Only) {
            return candScore >= origScore * 0.9f && candWords >= origWords
        }
        // When pass 0 aborted before recognition (origScore=0, origWords=0), require strong
        // coherent horizontal prose so a rotated margin snippet (e.g. 23 words / 63 chars)
        // can never preempt running full recognition at 0°.
        if (origWasAbortedPrecheck) {
            return !candSidewaysOrFragmented &&
                candLines >= 10 &&
                candWords >= 25 &&
                candAvgCharsPerLine >= 10.0f &&
                candMeanConfidence >= 0.72f &&
                candScore >= 150f
        }
        if (candWords >= maxOf(4, origWords * 2) && candScore >= maxOf(origScore * 1.8f, 15f)) {
            return true
        }
        return origSidewaysOrFragmented &&
            !candSidewaysOrFragmented &&
            candScore >= maxOf(origScore * 2.0f, 30f) &&
            candAvgCharsPerLine >= maxOf(origAvgCharsPerLine * 2.0f, 8.0f)
    }

    fun sortReading(boxes: List<OcriaQuad>): List<OcriaQuad> =
        boxes.sortedWith(compareBy<OcriaQuad> { Math.rint(it.tl.y / 10.0) }.thenBy { it.tl.x })

    fun mergeCollinear(boxes: List<OcriaQuad>, maxGapH: Float = DET_MERGE): List<OcriaQuad> {
        if (boxes.isEmpty()) return emptyList()
        val items = boxes.map { q ->
            val b = boundsOfQuad(q)
            floatArrayOf(b.x0, b.y0, b.x1, b.y1, max(b.height, 1f))
        }.sortedWith(compareBy<FloatArray> { (it[1] + it[3]) * 0.5f }.thenBy { it[0] })

        val merged = ArrayList<FloatArray>()
        for (cur in items) {
            var placed = false
            for (mi in merged.lastIndex downTo 0) {
                val m = merged[mi]
                val ov = min(m[3], cur[3]) - max(m[1], cur[1])
                val mh = min(m[4], cur[4])
                if (ov > 0.5f * mh) {
                    val gap = max(cur[0] - m[2], m[0] - cur[2])
                    val maxH = max(m[4], cur[4])
                    // Merge slightly overlapping duplicates as well as small collinear gaps.
                    if (gap >= -0.5f * maxH && gap <= maxGapH * maxH) {
                        m[0] = min(m[0], cur[0])
                        m[1] = min(m[1], cur[1])
                        m[2] = max(m[2], cur[2])
                        m[3] = max(m[3], cur[3])
                        m[4] = max(m[3] - m[1], 1f)
                        placed = true
                        break
                    }
                }
            }
            if (!placed) merged += cur
        }
        return merged.map { b ->
            OcriaQuad(
                Point(b[0].toDouble(), b[1].toDouble()),
                Point(b[2].toDouble(), b[1].toDouble()),
                Point(b[2].toDouble(), b[3].toDouble()),
                Point(b[0].toDouble(), b[3].toDouble()),
            )
        }
    }

    /** Computes Otsu threshold for a grayscale byte patch without OpenCV overhead. */
    private fun otsuThresholdPatch(gray: ByteArray, imgW: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        val hist = IntArray(256)
        var total = 0
        for (y in y0 until y1) {
            val off = y * imgW
            for (x in x0 until x1) {
                hist[gray[off + x].toInt() and 0xFF]++
                total++
            }
        }
        if (total == 0) return 128
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i].toDouble()
        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var thr = 128
        for (i in 0..255) {
            wB += hist[i]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += i * hist[i].toDouble()
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val diff = mB - mF
            val between = wB.toDouble() * wF.toDouble() * diff * diff
            if (between > maxVar) {
                maxVar = between
                thr = i
            }
        }
        return thr
    }

    /** Splits wide horizontal line boxes crossing a blank vertical column gutter (>= 2.2 * bh). */
    fun splitGutters(gray: ByteArray, imgW: Int, imgH: Int, boxes: List<OcriaQuad>): List<OcriaQuad> {
        if (boxes.isEmpty()) return boxes
        val out = ArrayList<OcriaQuad>(boxes.size)
        for (q in boxes) {
            val b = boundsOfQuad(q)
            val bh = max(b.height, 1f)
            val ix0 = max(floor(b.x0).toInt(), 0)
            val iy0 = max(floor(b.y0).toInt(), 0)
            val ix1 = min(ceil(b.x1).toInt(), imgW)
            val iy1 = min(ceil(b.y1).toInt(), imgH)
            if (b.width < 6f * bh || ix1 - ix0 < 20 || iy1 - iy0 < 4) {
                out += q
                continue
            }
            val thr = min(otsuThresholdPatch(gray, imgW, ix0, iy0, ix1, iy1), 220)
            val sw = ix1 - ix0
            val colInk = BooleanArray(sw)
            for (y in iy0 until iy1) {
                val off = y * imgW
                for (cx in 0 until sw) {
                    if ((gray[off + ix0 + cx].toInt() and 0xFF) <= thr) colInk[cx] = true
                }
            }
            val minGap = max(ceil(2.2 * bh).toInt(), 12)
            val gaps = ArrayList<Pair<Int, Int>>()
            var runStart = -1
            for (cx in 0 until sw) {
                if (!colInk[cx]) {
                    if (runStart < 0) runStart = cx
                } else if (runStart >= 0) {
                    if (runStart > 0 && cx - runStart >= minGap) gaps += runStart to cx
                    runStart = -1
                }
            }
            if (gaps.isEmpty()) {
                out += q
                continue
            }
            val cuts = IntArray(gaps.size + 2)
            cuts[0] = 0
            for (i in gaps.indices) cuts[i + 1] = (gaps[i].first + gaps[i].second) / 2
            cuts[cuts.lastIndex] = sw
            var added = false
            for (i in 0 until cuts.lastIndex) {
                val a = cuts[i]
                val end = cuts[i + 1]
                var firstInk = -1
                var lastInk = -1
                for (cx in a until end) {
                    if (colInk[cx]) {
                        if (firstInk < 0) firstInk = cx
                        lastInk = cx
                    }
                }
                if (firstInk < 0) continue
                val sx0 = max(b.x0, min((ix0 + firstInk - 1).toFloat(), b.x1))
                val sx1 = min(b.x1, max((ix0 + lastInk + 2).toFloat(), sx0 + 2f))
                if (sx1 - sx0 >= 3f) {
                    out += OcriaQuad(
                        Point(sx0.toDouble(), b.y0.toDouble()),
                        Point(sx1.toDouble(), b.y0.toDouble()),
                        Point(sx1.toDouble(), b.y1.toDouble()),
                        Point(sx0.toDouble(), b.y1.toDouble()),
                    )
                    added = true
                }
            }
            if (!added) out += q
        }
        return out
    }

    /** Returns true when a text box is light-on-dark (inverted banner/header), so dark runs are background, not rules. */
    private fun isDarkBackgroundBox(gray: ByteArray, imgW: Int, imgH: Int, x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
        val bx0 = x0.coerceIn(0, (imgW - 1).coerceAtLeast(0))
        val by0 = y0.coerceIn(0, (imgH - 1).coerceAtLeast(0))
        val bx1 = x1.coerceIn(bx0 + 1, imgW.coerceAtLeast(bx0 + 1))
        val by1 = y1.coerceIn(by0 + 1, imgH.coerceAtLeast(by0 + 1))
        val w = bx1 - bx0
        val h = by1 - by0
        if (w < 4 || h < 4) return false

        val hist = IntArray(256)
        var borderCount = 0
        fun addPixel(x: Int, y: Int) {
            hist[gray[y * imgW + x].toInt() and 0xFF]++
            borderCount++
        }
        for (x in bx0 until bx1) {
            addPixel(x, by0)
            if (by1 - 1 > by0) addPixel(x, by1 - 1)
        }
        for (y in (by0 + 1) until (by1 - 1)) {
            addPixel(bx0, y)
            if (bx1 - 1 > bx0) addPixel(bx1 - 1, y)
        }
        if (borderCount == 0) return false
        var acc = 0
        var borderMedian = 255
        val target = borderCount / 2
        for (v in 0..255) {
            acc += hist[v]
            if (acc > target) {
                borderMedian = v
                break
            }
        }
        if (borderMedian >= 128) return false
        var darkBorder = 0
        for (v in 0 until 128) darkBorder += hist[v]
        return darkBorder.toFloat() / borderCount.toFloat() >= 0.55f
    }

    /**
     * Splits wide horizontal line boxes crossing tall vertical table borders (`rules.v` in pt)
     * while trimming a narrow band around each border so dark vertical rules never corrupt
     * cell edge characters (e.g. turning borders into spurious `1` / `I` / `|`) and never glue
     * adjacent table columns into one recognizer crop.
     */
    fun splitByVerticalRules(
        gray: ByteArray,
        imgW: Int,
        imgH: Int,
        boxes: List<OcriaQuad>,
        verticalRulesPt: List<FloatArray>,
        scalePtToPx: Float,
    ): List<OcriaQuad> {
        if (boxes.isEmpty() || verticalRulesPt.isEmpty()) return boxes
        val safeScale = scalePtToPx.coerceAtLeast(0.01f)
        val rulePad = max(2, roundTiesEven(1.1 * safeScale))
        val out = ArrayList<OcriaQuad>(boxes.size)
        for (q in boxes) {
            val b = boundsOfQuad(q)
            val bh = max(b.height, 1f)
            if (b.width < 3.0f * bh) {
                out += q
                continue
            }
            val crossingX = verticalRulesPt.mapNotNull { r ->
                val rx = r[0] * safeScale
                val ry0 = r[1] * safeScale
                val ry1 = r[2] * safeScale
                val ruleLen = ry1 - ry0
                val insideX = rx > b.x0 + 0.5f * bh && rx < b.x1 - 0.5f * bh
                val spansBox = ry0 <= b.y0 + 0.25f * bh && ry1 >= b.y1 - 0.25f * bh
                if (insideX && spansBox && ruleLen >= 3.5f * bh) rx else null
            }.sorted().fold(ArrayList<Float>()) { acc, rx ->
                if (acc.isEmpty() || rx - acc.last() >= 0.45f * bh) acc += rx
                acc
            }
            if (crossingX.isEmpty()) {
                out += q
                continue
            }
            val iy0 = max(floor(b.y0).toInt(), 0)
            val iy1 = min(ceil(b.y1).toInt(), imgH)
            val boxX0 = max(floor(b.x0).toInt(), 0)
            val boxX1 = min(ceil(b.x1).toInt(), imgW)
            // White-on-dark banners have dark background across the box perimeter; dark vertical
            // strokes inside them are background, never table cell borders.
            if (isDarkBackgroundBox(gray, imgW, imgH, boxX0, iy0, boxX1, iy1)) {
                out += q
                continue
            }
            val thr = min(otsuThresholdPatch(gray, imgW, boxX0, iy0, boxX1, iy1), 220)
            val segments = ArrayList<Pair<Float, Float>>(crossingX.size + 1)
            var cur = b.x0
            for (rx in crossingX) {
                segments += cur to (rx - rulePad)
                cur = rx + rulePad
            }
            segments += cur to b.x1

            var added = false
            for ((raw0, raw1) in segments) {
                val sx0 = max(b.x0, raw0)
                val sx1 = min(b.x1, raw1)
                if (sx1 - sx0 < 4f) continue
                val ix0 = max(floor(sx0).toInt(), 0)
                val ix1 = min(ceil(sx1).toInt(), imgW)
                var darkCols = 0
                var firstInk = -1
                var lastInk = -1
                for (x in ix0 until ix1) {
                    var hit = false
                    for (y in iy0 until iy1) {
                        if ((gray[y * imgW + x].toInt() and 0xFF) <= thr) {
                            hit = true
                            break
                        }
                    }
                    if (hit) {
                        darkCols++
                        if (firstInk < 0) firstInk = x
                        lastInk = x
                    }
                }
                if (darkCols < 2 || firstInk < 0) continue
                val tx0 = max(sx0, (firstInk - 2).toFloat())
                val tx1 = min(sx1, (lastInk + 3).toFloat())
                if (tx1 - tx0 >= 4f) {
                    out += OcriaQuad(
                        Point(tx0.toDouble(), b.y0.toDouble()),
                        Point(tx1.toDouble(), b.y0.toDouble()),
                        Point(tx1.toDouble(), b.y1.toDouble()),
                        Point(tx0.toDouble(), b.y1.toDouble()),
                    )
                    added = true
                }
            }
            if (!added) out += q
        }
        return out
    }

    /** Computes detector input target `(tw, th, sx, sy)` rounded to multiples of 32. */
    fun detectorTargetSize(imgW: Int, imgH: Int, longSide: Int): IntArray {
        val big = max(max(imgW, imgH), 1)
        val scale = min(1.0, longSide.toDouble() / big.toDouble())
        val tw = max(32, roundTiesEven(imgW * scale / 32.0) * 32)
        val th = max(32, roundTiesEven(imgH * scale / 32.0) * 32)
        return intArrayOf(tw, th)
    }

    /** Builds NCHW `[1, 3, th, tw]` float32 Mat normalized `(v / 127.5 - 1.0)`. */
    fun buildDetectorInputMat(rgbMat: Mat, tw: Int, th: Int): Mat {
        CvRuntime.requireAvailable()
        val resized = Mat()
        try {
            if (rgbMat.cols() == tw && rgbMat.rows() == th) {
                rgbMat.copyTo(resized)
            } else {
                Imgproc.resize(rgbMat, resized, Size(tw.toDouble(), th.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            }
            val u8 = ByteArray(tw * th * 3)
            resized.get(0, 0, u8)
            val plane = tw * th
            val nchw = FloatArray(plane * 3)
            var si = 0
            for (p in 0 until plane) {
                nchw[p] = ((u8[si].toInt() and 0xFF) / 127.5f) - 1.0f
                nchw[plane + p] = ((u8[si + 1].toInt() and 0xFF) / 127.5f) - 1.0f
                nchw[2 * plane + p] = ((u8[si + 2].toInt() and 0xFF) / 127.5f) - 1.0f
                si += 3
            }
            val mat = Mat(intArrayOf(1, 3, th, tw), CvType.CV_32F)
            mat.put(intArrayOf(0, 0, 0, 0), nchw)
            return mat
        } finally {
            resized.release()
        }
    }

    /**
     * Exact port of `detector.py::detect_at` post-processing (`components4`, `minAreaRect`,
     * `SHRINK=0.3`, `mergeCollinear`, reading sort, and faint short-token recovery).
     */
    fun extractDetectorBoxes(
        pmap: FloatArray,
        ph: Int,
        pw: Int,
        tw: Int,
        th: Int,
        imgW: Int,
        imgH: Int,
        thresh: Float = 0.55f,
        minScore: Float = 0.6f,
        mergeGap: Float = DET_MERGE,
        extractFaint: Boolean = true,
    ): OcriaDetectorOutput {
        CvRuntime.requireAvailable()
        val sx = tw.toFloat() / imgW.toFloat()
        val sy = th.toFloat() / imgH.toFloat()
        val stride = th.toFloat() / ph.toFloat()
        val maskBytes = ByteArray(pw * ph)
        for (i in maskBytes.indices) {
            if (pmap[i] > thresh) maskBytes[i] = 1
        }
        val maskMat = Mat(ph, pw, CvType.CV_8U)
        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        val ptsMat = MatOfPoint2f()
        val boxMat = Mat()
        try {
            maskMat.put(0, 0, maskBytes)
            val numLabels = Imgproc.connectedComponentsWithStats(maskMat, labels, stats, centroids, 4, CvType.CV_32S)
            val labelArr = IntArray(pw * ph)
            labels.get(0, 0, labelArr)
            val statsArr = IntArray(numLabels * 5)
            stats.get(0, 0, statsArr)

            val boxes = ArrayList<OcriaQuad>()
            for (lbl in 1 until numLabels) {
                val base = lbl * 5
                val x0 = statsArr[base + Imgproc.CC_STAT_LEFT]
                val y0 = statsArr[base + Imgproc.CC_STAT_TOP]
                val w = statsArr[base + Imgproc.CC_STAT_WIDTH]
                val h = statsArr[base + Imgproc.CC_STAT_HEIGHT]
                val area = statsArr[base + Imgproc.CC_STAT_AREA]
                if (area < 2) continue

                var sumProb = 0.0
                val spanMin = IntArray(h) { Int.MAX_VALUE }
                val spanMax = IntArray(h) { -1 }
                for (ry in 0 until h) {
                    val py = y0 + ry
                    val rowOff = py * pw
                    for (rx in 0 until w) {
                        val px = x0 + rx
                        if (labelArr[rowOff + px] == lbl) {
                            sumProb += pmap[rowOff + px].toDouble()
                            if (px < spanMin[ry]) spanMin[ry] = px
                            if (px > spanMax[ry]) spanMax[ry] = px
                        }
                    }
                }
                if ((sumProb / area.toDouble()) < minScore) continue

                val pts = ArrayList<Point>(h * 4)
                for (ry in 0 until h) {
                    val lx0 = spanMin[ry]
                    val lx1 = spanMax[ry]
                    if (lx0 > lx1) continue
                    val fy = (y0 + ry).toDouble()
                    val ds = stride.toDouble()
                    pts += Point(lx0 * ds, fy * ds)
                    pts += Point(lx0 * ds, (fy + 1.0) * ds)
                    pts += Point((lx1 + 1) * ds, fy * ds)
                    pts += Point((lx1 + 1) * ds, (fy + 1.0) * ds)
                }
                ptsMat.fromList(pts)
                val rect = Geometry.minAreaRect(ptsMat)
                val angleNorm = (((rect.angle + 90.0) % 180.0) + 180.0) % 180.0 - 90.0
                val wIsHoriz = abs(angleNorm) < 45.0
                val kernelH = if (wIsHoriz) rect.size.height else rect.size.width
                val lineH = kernelH / (1.0 - 2.0 * SHRINK)
                val pad = SHRINK * lineH
                val padded = org.opencv.core.RotatedRect(
                    rect.center,
                    Size(rect.size.width + 2.0 * pad, rect.size.height + 2.0 * pad),
                    rect.angle,
                )
                Geometry.boxPoints(padded, boxMat)
                val rawPts = FloatArray(8)
                boxMat.get(0, 0, rawPts)
                val mapped = (0 until 4).map { ci ->
                    Point(
                        (rawPts[ci * 2] / sx).toDouble().coerceIn(0.0, imgW.toDouble()),
                        (rawPts[ci * 2 + 1] / sy).toDouble().coerceIn(0.0, imgH.toDouble()),
                    )
                }
                boxes += orderQuad(mapped)
            }

            val merged = if (mergeGap > 0f) mergeCollinear(boxes, mergeGap) else boxes
            val sorted = sortReading(merged)
            val faint = if (extractFaint) {
                extractFaintBoxes(pmap, maskBytes, ph, pw, stride, sx, sy, sorted, imgW, imgH)
            } else {
                emptyList()
            }
            return OcriaDetectorOutput(sorted, faint)
        } finally {
            listOf(maskMat, labels, stats, centroids, ptsMat, boxMat).forEach { it.release() }
        }
    }

    private fun extractFaintBoxes(
        pmap: FloatArray,
        strongMask: ByteArray,
        ph: Int,
        pw: Int,
        stride: Float,
        sx: Float,
        sy: Float,
        boxes: List<OcriaQuad>,
        imgW: Int,
        imgH: Int,
    ): List<OcriaQuad> {
        val lineB = boxes.map { boundsOfQuad(it) }
        val rows = boxes.zip(lineB).filter { (q, b) ->
            abs(q.tr.y - q.tl.y) <= 0.1 * max(b.width, 1e-3f)
        }.map { it.second }
        if (rows.isEmpty()) return emptyList()

        val weakBytes = ByteArray(pw * ph)
        var anyWeak = false
        for (i in weakBytes.indices) {
            if (pmap[i] > FAINT_THRESH) {
                weakBytes[i] = 1
                anyWeak = true
            }
        }
        if (!anyWeak) return emptyList()

        val weakMat = Mat(ph, pw, CvType.CV_8U)
        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        try {
            weakMat.put(0, 0, weakBytes)
            val numLabels = Imgproc.connectedComponentsWithStats(weakMat, labels, stats, centroids, 4, CvType.CV_32S)
            val labelArr = IntArray(pw * ph)
            labels.get(0, 0, labelArr)
            val statsArr = IntArray(numLabels * 5)
            stats.get(0, 0, statsArr)

            val padFrac = 0.35f
            val cands = ArrayList<Pair<Float, OcriaQuad>>()
            for (lbl in 1 until numLabels) {
                val base = lbl * 5
                val x0 = statsArr[base + Imgproc.CC_STAT_LEFT]
                val y0 = statsArr[base + Imgproc.CC_STAT_TOP]
                val w = statsArr[base + Imgproc.CC_STAT_WIDTH]
                val h = statsArr[base + Imgproc.CC_STAT_HEIGHT]
                var inLine = false
                var peak = 0f
                for (ry in 0 until h) {
                    val py = y0 + ry
                    val rowOff = py * pw
                    for (rx in 0 until w) {
                        val px = x0 + rx
                        val idx = rowOff + px
                        if (labelArr[idx] != lbl) continue
                        if (pmap[idx] > peak) peak = pmap[idx]
                        if (strongMask[idx].toInt() != 0) {
                            val cx = ((px + 0.5f) * stride) / sx
                            val cy = ((py + 0.5f) * stride) / sy
                            if (lineB.any { cx in it.x0..it.x1 && cy in it.y0..it.y1 }) {
                                inLine = true
                                break
                            }
                        }
                    }
                    if (inLine) break
                }
                if (inLine) continue

                val fx0 = x0 * stride / sx
                val fy0 = y0 * stride / sy
                val fx1 = (x0 + w) * stride / sx
                val fy1 = (y0 + h) * stride / sy
                val fcy = 0.5f * (fy0 + fy1)
                val rowHits = rows.filter { r ->
                    val rh = r.height
                    fcy >= r.y0 + 0.25f * rh && fcy <= r.y1 - 0.25f * rh
                }
                if (rowHits.isEmpty()) continue
                val rb = rowHits.minBy { r -> abs(r.y0 + r.y1 - 2f * fcy) }
                val rh = rb.height
                if ((fy1 - fy0) > 0.8f * rh || (fx1 - fx0) > 1.5f * rh) continue

                val bx0 = max(0f, fx0 - padFrac * rh)
                val bx1 = min(imgW.toFloat(), fx1 + padFrac * rh)
                val by0 = max(0f, rb.y0)
                val by1 = min(imgH.toFloat(), rb.y1)
                val area = max((bx1 - bx0) * (by1 - by0), 1e-6f)
                val covered = lineB.any { l ->
                    val iw = max(0f, min(bx1, l.x1) - max(bx0, l.x0))
                    val ih = max(0f, min(by1, l.y1) - max(by0, l.y0))
                    iw * ih > 0.2f * area
                }
                if (covered) continue
                cands += peak to OcriaQuad(
                    Point(bx0.toDouble(), by0.toDouble()),
                    Point(bx1.toDouble(), by0.toDouble()),
                    Point(bx1.toDouble(), by1.toDouble()),
                    Point(bx0.toDouble(), by1.toDouble()),
                )
            }
            cands.sortByDescending { it.first }
            return cands.take(FAINT_MAX_COUNT).map { it.second }
        } finally {
            listOf(weakMat, labels, stats, centroids).forEach { it.release() }
        }
    }

    fun adaptiveScale(boxes: List<OcriaQuad>, s1: Float, baseLongSide: Int, imgW: Int, imgH: Int): Int? {
        if (boxes.size < 8) return null
        val lensHs = ArrayList<Pair<Float, Float>>()
        var smallArea = 0.0
        for (q in boxes) {
            val b = boundsOfQuad(q)
            val hIn = b.height * s1
            val wIn = b.width * s1
            if (hIn < ADAPTIVE_MIN_TEXT_H) continue
            lensHs += wIn to hIn
            if (hIn < ADAPTIVE_MIN_H) smallArea += (b.width * b.height).toDouble()
        }
        if (lensHs.size < 8) return null
        if (smallArea / max(imgW * imgH, 1).toDouble() < ADAPTIVE_MIN_COVER) return null
        lensHs.sortBy { it.second }
        val targetW = lensHs.sumOf { it.first.toDouble() } * ADAPTIVE_QUANTILE
        var acc = 0.0
        var qh = lensHs.last().second
        for ((w, h) in lensHs) {
            acc += w.toDouble()
            if (acc >= targetW) {
                qh = h
                break
            }
        }
        if (qh >= ADAPTIVE_MIN_H) return null
        val big = max(imgW, imgH)
        val newLong = min(min(big, ADAPTIVE_MAX_SIDE), roundTiesEven(baseLongSide * (ADAPTIVE_TARGET_H / max(qh, 1f)).toDouble()))
        return if (newLong >= roundTiesEven((baseLongSide * ADAPTIVE_MIN_GAIN).toDouble())) newLong else null
    }

    const val TILE_MIN_LONG_SIDE_PX = 1800
    const val TILE_MIN_AVAILABLE_RAM_MIB = 512L
    const val TILE_OVERLAP_FRACTION = 0.14f
    const val TILE_MAX_COUNT = 4

    /**
     * Enables selective overlapping detector tiling only on high-resolution images where
     * single-pass downscaling can erase small text AND RAM headroom safely covers tile inference.
     */
    fun shouldRunOverlappingTiles(
        imgW: Int,
        imgH: Int,
        availableRamMib: Long,
        minLongSidePx: Int = TILE_MIN_LONG_SIDE_PX,
        minAvailableRamMib: Long = TILE_MIN_AVAILABLE_RAM_MIB,
    ): Boolean = max(imgW, imgH) >= minLongSidePx &&
        imgW >= 512 &&
        imgH >= 512 &&
        availableRamMib >= minAvailableRamMib

    /**
     * Computes deterministic overlapping detector tiles (capped at [TILE_MAX_COUNT]):
     * - Extreme wide strips (`w / h >= 2.2`): 2x1 horizontal overlap
     * - Extreme tall strips (`h / w >= 2.2`): 1x2 vertical overlap
     * - Standard pages: 2x2 grid covering 100% of the image with [overlapFraction] seam margin
     */
    fun computeDetectorTiles(
        imgW: Int,
        imgH: Int,
        overlapFraction: Float = TILE_OVERLAP_FRACTION,
    ): List<OcriaDetectorTile> {
        if (imgW <= 0 || imgH <= 0) return emptyList()
        val frac = overlapFraction.coerceIn(0.05f, 0.30f)
        val aspect = max(imgW, imgH).toFloat() / max(min(imgW, imgH), 1).toFloat()
        val cols = if (aspect >= 2.2f && imgH > imgW) 1 else 2
        val rows = if (aspect >= 2.2f && imgW > imgH) 1 else 2
        val tileW = ceil(imgW * (1f + (cols - 1) * frac) / cols).toInt().coerceIn(1, imgW)
        val tileH = ceil(imgH * (1f + (rows - 1) * frac) / rows).toInt().coerceIn(1, imgH)
        val out = ArrayList<OcriaDetectorTile>(rows * cols)
        for (r in 0 until rows) {
            val y0 = if (rows == 1 || r == 0) 0 else (imgH - tileH).coerceAtLeast(0)
            val y1 = min(imgH, y0 + tileH)
            for (c in 0 until cols) {
                val x0 = if (cols == 1 || c == 0) 0 else (imgW - tileW).coerceAtLeast(0)
                val x1 = min(imgW, x0 + tileW)
                out += OcriaDetectorTile(x0, y0, x1, y1)
            }
        }
        return out.take(TILE_MAX_COUNT)
    }

    /** Translates a tile-local quad back to full-image pixel coordinates. */
    fun offsetQuad(q: OcriaQuad, dx: Int, dy: Int): OcriaQuad = OcriaQuad(
        tl = Point(q.tl.x + dx, q.tl.y + dy),
        tr = Point(q.tr.x + dx, q.tr.y + dy),
        br = Point(q.br.x + dx, q.br.y + dy),
        bl = Point(q.bl.x + dx, q.bl.y + dy),
    )

    /**
     * Merges full-image [existing] boxes with high-resolution [tiledBoxes] while suppressing
     * seam duplicates (IoU >= 0.45 or >= 60% containment inside an existing box).
     */
    fun mergeTiledBoxes(existing: List<OcriaQuad>, tiledBoxes: List<OcriaQuad>): List<OcriaQuad> {
        if (tiledBoxes.isEmpty()) return existing
        if (existing.isEmpty()) return sortReading(tiledBoxes)
        val merged = ArrayList<OcriaQuad>(existing.size + tiledBoxes.size / 2)
        merged.addAll(existing)
        val bounds = ArrayList<OcriaBounds>(merged.size)
        for (q in existing) bounds += boundsOfQuad(q)

        for (cand in tiledBoxes) {
            val cb = boundsOfQuad(cand)
            val cArea = max(cb.width * cb.height, 1f)
            var isDup = false
            for (eb in bounds) {
                val iw = max(0f, min(cb.x1, eb.x1) - max(cb.x0, eb.x0))
                val ih = max(0f, min(cb.y1, eb.y1) - max(cb.y0, eb.y0))
                val inter = iw * ih
                if (inter <= 0f) continue
                val eArea = max(eb.width * eb.height, 1f)
                val union = max(cArea + eArea - inter, 1f)
                val iou = inter / union
                val containedInExisting = inter / cArea
                if (iou >= 0.45f || containedInExisting >= 0.60f) {
                    isDup = true
                    break
                }
            }
            if (!isDup) {
                merged += cand
                bounds += cb
            }
        }
        return sortReading(merged)
    }

    fun mergeScales(coarse: List<OcriaQuad>, fine: List<OcriaQuad>): List<OcriaQuad> {
        if (coarse.isEmpty()) return fine
        if (fine.isEmpty()) return coarse
        val hs = fine.map { boundsOfQuad(it).height }.sorted()
        val medH = hs[hs.size / 2]
        val keep = ArrayList<OcriaQuad>(fine)
        val fb = fine.map { boundsOfQuad(it) }
        for (q in coarse) {
            val b = boundsOfQuad(q)
            val area = max(b.width * b.height, 1f)
            var ovSum = 0f
            for (f in fb) {
                val iw = max(0f, min(b.x1, f.x1) - max(b.x0, f.x0))
                val ih = max(0f, min(b.y1, f.y1) - max(b.y0, f.y0))
                ovSum += iw * ih
            }
            if ((b.height >= DISPLAY_RATIO * medH && ovSum < 0.7f * area) || ovSum < 0.1f * area) {
                keep += q
            }
        }
        return sortReading(keep)
    }

    /** Perspective-crops quad from RGB [src] using `INTER_CUBIC` + `BORDER_REPLICATE`. */
    fun cropQuad(src: Mat, q: OcriaQuad): Mat = cropQuadWithTransform(src, q).rgb

    /**
     * Perspective-crops quad AND retains the exact inverse `3x3` homography (`dst -> src`)
     * so recognized word spans project accurately back onto skewed/perspective-distorted quads.
     */
    fun cropQuadWithTransform(src: Mat, q: OcriaQuad): OcriaCropWithTransform {
        CvRuntime.requireAvailable()
        val w = max(
            max(hypot(q.tl.x - q.tr.x, q.tl.y - q.tr.y), hypot(q.br.x - q.bl.x, q.br.y - q.bl.y)).toInt(),
            2,
        )
        val h = max(
            max(hypot(q.tl.x - q.bl.x, q.tl.y - q.bl.y), hypot(q.tr.x - q.br.x, q.tr.y - q.br.y)).toInt(),
            2,
        )
        val srcPts = MatOfPoint2f(q.tl, q.tr, q.br, q.bl)
        val dstPts = MatOfPoint2f(
            Point(0.0, 0.0),
            Point(w.toDouble(), 0.0),
            Point(w.toDouble(), h.toDouble()),
            Point(0.0, h.toDouble()),
        )
        val persp = Geometry.getPerspectiveTransform(srcPts, dstPts)
        val invPersp = Geometry.getPerspectiveTransform(dstPts, srcPts)
        val cropped = Mat()
        try {
            val invArr = DoubleArray(9)
            invPersp.get(0, 0, invArr)
            Imgproc.warpPerspective(
                src,
                cropped,
                persp,
                Size(w.toDouble(), h.toDouble()),
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE,
            )
            if (h.toFloat() / w.toFloat() >= 1.5f) {
                val rot = Mat()
                Core.rotate(cropped, rot, Core.ROTATE_90_CLOCKWISE)
                cropped.release()
                return OcriaCropWithTransform(rot, invArr, rotated90Cw = true, preRotW = w, preRotH = h)
            }
            return OcriaCropWithTransform(cropped, invArr, rotated90Cw = false, preRotW = w, preRotH = h)
        } finally {
            srcPts.release()
            dstPts.release()
            persp.release()
            invPersp.release()
        }
    }

    /**
     * Pure-Kotlin projection of a normalized horizontal word span `[s0, s1]` in rectified crop
     * coordinates back into original image pixel coordinates using the saved `3x3` inverse homography.
     */
    fun projectCropSpanToImageQuad(
        invHomography: DoubleArray,
        rotated90Cw: Boolean,
        preRotW: Int,
        preRotH: Int,
        s0: Float,
        s1: Float,
        imgW: Int,
        imgH: Int,
    ): OcriaProjectedWordQuad {
        val postW = if (rotated90Cw) preRotH.toDouble() else preRotW.toDouble()
        val postH = if (rotated90Cw) preRotW.toDouble() else preRotH.toDouble()
        val cx0 = (s0.coerceIn(0f, 1f) * postW)
        val cx1 = (s1.coerceIn(s0.coerceIn(0f, 1f), 1f) * postW)
        val corners = listOf(cx0 to 0.0, cx1 to 0.0, cx1 to postH, cx0 to postH)
        val mapped = corners.map { (xp, yp) ->
            // Invert ROTATE_90_CLOCKWISE: (x', y') = (preRotH - 1 - y, x) => (x, y) = (y', preRotH - 1 - x')
            val rx = if (rotated90Cw) yp else xp
            val ry = if (rotated90Cw) (preRotH - 1.0 - xp) else yp
            val denom = invHomography[6] * rx + invHomography[7] * ry + invHomography[8]
            val safeD = if (abs(denom) < 1e-9) 1.0 else denom
            val sx = ((invHomography[0] * rx + invHomography[1] * ry + invHomography[2]) / safeD)
                .toFloat().coerceIn(0f, imgW.toFloat())
            val sy = ((invHomography[3] * rx + invHomography[4] * ry + invHomography[5]) / safeD)
                .toFloat().coerceIn(0f, imgH.toFloat())
            sx to sy
        }
        val minX = floor(mapped.minOf { it.first }.toDouble()).toInt().coerceIn(0, max(imgW - 1, 0))
        val minY = floor(mapped.minOf { it.second }.toDouble()).toInt().coerceIn(0, max(imgH - 1, 0))
        val maxX = ceil(mapped.maxOf { it.first }.toDouble()).toInt().coerceIn(minX + 1, max(imgW, minX + 1))
        val maxY = ceil(mapped.maxOf { it.second }.toDouble()).toInt().coerceIn(minY + 1, max(imgH, minY + 1))
        return OcriaProjectedWordQuad(mapped, minX, minY, maxX, maxY)
    }

    /** Converts an RGB crop Mat to single-channel BT.601 grayscale Mat. */
    fun cropToGrayMat(cropRgb: Mat): Mat {
        CvRuntime.requireAvailable()
        if (cropRgb.channels() == 1) return cropRgb.clone()
        val w = cropRgb.cols()
        val h = cropRgb.rows()
        val rgb = ByteArray(w * h * 3)
        cropRgb.get(0, 0, rgb)
        val gray = rgbBytesToGray(rgb, w, h)
        val out = Mat(h, w, CvType.CV_8U)
        out.put(0, 0, gray)
        return out
    }

    /** Builds `[ROUTER_H * ROUTER_W]` normalized float32 crop tiled horizontally. */
    fun prepRouterCrop(grayMat: Mat): FloatArray {
        CvRuntime.requireAvailable()
        val h0 = grayMat.rows()
        val w0 = grayMat.cols()
        val nw = roundTiesEven(w0 * ROUTER_H.toDouble() / max(h0, 1).toDouble()).coerceIn(1, ROUTER_W)
        val resized = Mat()
        try {
            val interp = if (h0 > ROUTER_H) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR
            Imgproc.resize(grayMat, resized, Size(nw.toDouble(), ROUTER_H.toDouble()), 0.0, 0.0, interp)
            val bytes = ByteArray(nw * ROUTER_H)
            resized.get(0, 0, bytes)
            val out = FloatArray(ROUTER_H * ROUTER_W)
            for (r in 0 until ROUTER_H) {
                val srcOff = r * nw
                val dstOff = r * ROUTER_W
                for (c in 0 until ROUTER_W) {
                    val v = bytes[srcOff + (c % nw)].toInt() and 0xFF
                    out[dstOff + c] = (v / 127.5f) - 1.0f
                }
            }
            return out
        } finally {
            resized.release()
        }
    }

    /** Resizes grayscale line crop for recognizer `[inputH, lw]` returning `(grayBytes, lw)`. */
    fun prepRecognizerLine(
        grayMat: Mat,
        inputH: Int = 48,
        xscale: Float = 1.0f,
        stride: Int = 4,
    ): Pair<ByteArray, Int> {
        CvRuntime.requireAvailable()
        val effScale = max((inputH * xscale) / H_BASE.toFloat(), 1.0f)
        val maxW = max(ceil(MAX_W_BASE * effScale).toInt(), MAX_W_BASE)
        val minW = max(stride * 2, 8)
        val h0 = grayMat.rows()
        val w0 = grayMat.cols()
        val nw = roundTiesEven(w0.toDouble() * inputH * xscale / max(h0, 1).toDouble()).coerceIn(minW, maxW)
        val resized = Mat()
        try {
            val interp = if (h0 > inputH) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR
            Imgproc.resize(grayMat, resized, Size(nw.toDouble(), inputH.toDouble()), 0.0, 0.0, interp)
            val bytes = ByteArray(nw * inputH)
            resized.get(0, 0, bytes)
            return bytes to nw
        } finally {
            resized.release()
        }
    }

    fun softmax(logits: FloatArray): FloatArray {
        if (logits.isEmpty()) return FloatArray(0)
        var maxV = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > maxV) maxV = v
        val out = FloatArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val e = exp((logits[i] - maxV).toDouble())
            out[i] = e.toFloat()
            sum += e
        }
        val inv = if (sum > 0.0) (1.0 / sum).toFloat() else 0f
        for (i in out.indices) out[i] *= inv
        return out
    }

    /** Normalized `[x0, x1]` word spans matching `router_and_rec.py::Recognizer.read`. */
    fun extractWordSpans(
        ids: IntArray,
        charset: List<String>,
        scaledWidthPx: Int,
        stride: Int = 4,
    ): List<Pair<Float, Float>> {
        val tSteps = min(scaledWidthPx / max(stride, 1), ids.size)
        var prev = 0
        val spans = ArrayList<IntArray>()
        var inWord = false
        for (k in 0 until tSteps) {
            val cid = ids[k]
            if (cid != 0 && cid != prev) {
                val idx = cid - 1
                if (idx in charset.indices) {
                    val s = charset[idx]
                    if (s.isBlank()) {
                        inWord = false
                    } else if (inWord && spans.isNotEmpty()) {
                        spans[spans.lastIndex][1] = k
                    } else {
                        spans += intArrayOf(k, k)
                        inWord = true
                    }
                }
            }
            prev = cid
        }
        val wl = max(scaledWidthPx, 1).toFloat()
        val px = stride.toFloat()
        return spans.map { (a, b) ->
            max(0f, a * px - px) / wl to min(wl, (b + 1) * px + px) / wl
        }
    }

    fun majorityGroup(groups: List<Int>): Int {
        val counts = IntArray(4)
        for (g in groups) if (g in 0..3) counts[g]++
        var best = 0
        for (i in 1..3) if (counts[i] > counts[best]) best = i
        return best
    }

    fun isShortToken(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.length <= 6 && t.none { it.isWhitespace() } && t.any { it.isLetterOrDigit() }
    }

    fun isTableSymbol(text: String, conf: Float): Boolean {
        val symbols = "-–—*%#+=/~"
        val t = text.trim()
        return conf >= SYMBOL_CONF && t.length in 1..3 && t.all { it in symbols }
    }

    fun isJunk(text: String, conf: Float): Boolean {
        val alnum = text.count { it.isLetterOrDigit() }
        return alnum == 0 || (alnum <= 2 && conf < JUNK_CONF)
    }

    /** Clean helper matching `page.rs::clean_latin` (extends `OcrConfidenceRoutingPolicy`). */
    fun cleanLatinLine(text: String): String =
        OcrConfidenceRoutingPolicy.normalizeUnicodeSafe(text, "latin")
}
