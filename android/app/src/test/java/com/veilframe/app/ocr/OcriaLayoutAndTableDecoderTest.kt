package com.veilframe.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcriaLayoutAndTableDecoderTest {

    @Test
    fun detectRulesAndPairFeatures_captureGridCrossings() {
        val w = 200
        val h = 100
        val gray = ByteArray(w * h) { 255.toByte() }
        // Draw one horizontal rule at y=50 and one vertical rule at x=100
        for (x in 10..190) gray[50 * w + x] = 20.toByte()
        for (y in 10..90) gray[y * w + 100] = 20.toByte()

        val rules = OcriaLayoutAndTableDecoder.detectRules(gray, w, h, scalePtToPx = 1f)
        assertEquals(1, rules.h.size)
        assertEquals(1, rules.v.size)

        val units = listOf(
            OcriaLayoutUnit(floatArrayOf(20f, 15f, 80f, 35f), floatArrayOf(20f, 15f, 80f, 35f), "A1", 20f),
            OcriaLayoutUnit(floatArrayOf(120f, 15f, 180f, 35f), floatArrayOf(120f, 15f, 180f, 35f), "B1", 20f),
            OcriaLayoutUnit(floatArrayOf(20f, 65f, 80f, 85f), floatArrayOf(20f, 65f, 80f, 85f), "123", 20f),
        )
        val feats = OcriaLayoutAndTableDecoder.buildUnitFeatures(units, w.toFloat(), h.toFloat(), rules)
        assertEquals(3 * OcriaLayoutAndTableDecoder.FEAT_DIM, feats.size)
        assertEquals(1f, feats[2 * OcriaLayoutAndTableDecoder.FEAT_DIM + 14], 0.001f) // numeric flag
        assertEquals(1f, feats[65], 0.001f) // rule presence flag

        val pairf = OcriaLayoutAndTableDecoder.buildPairRuleFeatures(units, rules)
        // A1 vs B1 crosses vertical rule only (index 1)
        assertEquals(0f, pairf[(0 * 3 + 1) * 2], 0.001f)
        assertTrue(pairf[(0 * 3 + 1) * 2 + 1] > 0f)
        // A1 vs 123 crosses horizontal rule only (index 0)
        assertTrue(pairf[(0 * 3 + 2) * 2] > 0f)
        assertEquals(0f, pairf[(0 * 3 + 2) * 2 + 1], 0.001f)
    }

    @Test
    fun avgLinkAndTableDecode_reconstructsGridAndRefinesWithAxialStub() {
        val units = listOf(
            OcriaLayoutUnit(floatArrayOf(10f, 10f, 60f, 25f), floatArrayOf(10f, 10f, 60f, 25f), "SL NO", 15f),
            OcriaLayoutUnit(floatArrayOf(100f, 10f, 220f, 25f), floatArrayOf(100f, 10f, 220f, 25f), "Name", 15f),
            OcriaLayoutUnit(floatArrayOf(10f, 40f, 60f, 55f), floatArrayOf(10f, 40f, 60f, 55f), "01", 15f),
            OcriaLayoutUnit(floatArrayOf(100f, 40f, 220f, 55f), floatArrayOf(100f, 40f, 220f, 55f), "Object", 15f),
        )
        val n = 4
        val nn = n * n
        val node = FloatArray(n * 2)
        // All 4 belong to table; row 0 (units 0,1) are headers
        node[0] = 3f; node[1] = 2f
        node[2] = 3f; node[3] = 2f
        node[4] = 3f; node[5] = -2f
        node[6] = 3f; node[7] = -2f

        val pair = FloatArray(5 * nn) { -4f }
        fun sym(head: Int, a: Int, b: Int, v: Float) {
            pair[head * nn + a * n + b] = v
            pair[head * nn + b * n + a] = v
        }
        // Same table (head 0)
        for (a in 0 until n) for (b in 0 until n) sym(0, a, b, 3f)
        // Same row (head 1)
        sym(1, 0, 1, 3f); sym(1, 2, 3, 3f)
        // Same col (head 2)
        sym(2, 0, 2, 3f); sym(2, 1, 3, 3f)

        val (tables, usedAxial) = OcriaLayoutAndTableDecoder.decodeTablesFromLogits(
            units = units,
            nodeLogits = node,
            pairLogits = pair,
            xEmb = FloatArray(n * 4) { 0.1f },
            embDim = 4,
            axialForward = { gf, rows, cols ->
                assertEquals(2, rows)
                assertEquals(2, cols)
                assertEquals(2 * 2 * 11, gf.size)
                OcrAxialOutputs(
                    mergeRightLogits = FloatArray(rows * (cols - 1)) { -5f },
                    mergeDownLogits = FloatArray((rows - 1) * cols) { -5f },
                    headerLogits = floatArrayOf(2f, 2f, -2f, -2f),
                )
            },
        )
        assertTrue(usedAxial)
        assertEquals(1, tables.size)
        val t = tables[0]
        assertEquals(2, t.nRows)
        assertEquals(2, t.nCols)
        assertEquals(listOf(0), t.headRows)
        val st = t.toStructuredTable(pageNumber = 1, ptToPx = 2f, usedAxial = true)
        assertEquals(listOf("SL NO", "Name"), st.rows[0])
        assertEquals(listOf("01", "Object"), st.rows[1])
        assertEquals("ocria-layoutnet-tnmx", st.detectionMethod)
    }

    @Test
    fun buildLayoutBlocks_sortsByReadingOrderPrecedence() {
        val units = listOf(
            OcriaLayoutUnit(floatArrayOf(10f, 100f, 200f, 120f), floatArrayOf(10f, 100f, 200f, 120f), "Body", 20f),
            OcriaLayoutUnit(floatArrayOf(10f, 10f, 200f, 35f), floatArrayOf(10f, 10f, 200f, 35f), "Title", 25f),
        )
        val n = 2
        val pair = FloatArray(5 * n * n) { -3f }
        val cls = FloatArray(n * OcriaLayoutAndTableDecoder.BLOCK_CLASSES.size) { -2f }
        cls[0 * OcriaLayoutAndTableDecoder.BLOCK_CLASSES.size + 0] = 4f // Text
        cls[1 * OcriaLayoutAndTableDecoder.BLOCK_CLASSES.size + 2] = 4f // Title
        val order = floatArrayOf(0f, -2f, 2f, 0f) // unit 1 precedes unit 0

        val blocks = OcriaLayoutAndTableDecoder.buildLayoutBlocks(units, pair, cls, order)
        assertEquals(2, blocks.size)
        assertEquals("Title", blocks[0].text)
        assertEquals("Title", blocks[0].className)
        assertEquals("Body", blocks[1].text)
    }

    @Test
    fun pureGeometryHelpers_matchGoldenReferenceSemantics() {
        assertEquals(2, OcriaGeometryAndOps.roundTiesEven(2.5))
        assertEquals(4, OcriaGeometryAndOps.roundTiesEven(3.5))
        val sm = OcriaGeometryAndOps.softmax(floatArrayOf(10f, 10f))
        assertEquals(2, sm.size)
        assertEquals(0.5f, sm[0], 0.001f)
        assertEquals(0.5f, sm[1], 0.001f)

        val spans = OcriaGeometryAndOps.extractWordSpans(
            ids = intArrayOf(1, 1, 2, 0, 3, 4, 0, 5),
            charset = listOf("H", "i", " ", "o", "k"),
            scaledWidthPx = 32,
            stride = 4,
        )
        assertEquals(2, spans.size)
        assertTrue(spans[0].first < spans[0].second)
        assertTrue(spans[1].first >= spans[0].second)

        assertTrue(OcriaGeometryAndOps.isTableSymbol("+", 0.9f))
        assertTrue(OcriaGeometryAndOps.isJunk("+", 0.9f))
        assertFalse(OcriaGeometryAndOps.isJunk("01", 0.9f))
        assertTrue(OcriaGeometryAndOps.isShortToken("01"))
        assertTrue(OcriaGeometryAndOps.isJunk("a", 0.5f))
        assertFalse(OcriaGeometryAndOps.isJunk("Object", 0.9f))
    }

    @Test
    fun splitByVerticalRules_splitsAcrossTallTableBorderAndExcludesRulePixels() {
        val w = 300
        val h = 160
        val gray = ByteArray(w * h) { 255.toByte() }
        // Draw dark text blobs in two columns at y=60..80
        for (y in 64..76) {
            for (x in 30..85) gray[y * w + x] = 20.toByte()
            for (x in 150..240) gray[y * w + x] = 20.toByte()
        }
        // Draw tall vertical table rule at x=120
        for (y in 10..150) gray[y * w + 120] = 0.toByte()
        val wideBox = OcriaQuad(
            org.opencv.core.Point(25.0, 60.0),
            org.opencv.core.Point(245.0, 60.0),
            org.opencv.core.Point(245.0, 80.0),
            org.opencv.core.Point(25.0, 80.0),
        )
        val split = OcriaGeometryAndOps.splitByVerticalRules(
            gray = gray,
            imgW = w,
            imgH = h,
            boxes = listOf(wideBox),
            verticalRulesPt = listOf(floatArrayOf(120f, 10f, 150f)),
            scalePtToPx = 1f,
        )
        assertEquals(2, split.size)
        val b0 = OcriaGeometryAndOps.boundsOfQuad(split[0])
        val b1 = OcriaGeometryAndOps.boundsOfQuad(split[1])
        assertTrue("Expected left crop to stop before rule at 120, got ${b0.x1}", b0.x1 <= 117f)
        assertTrue("Expected right crop to start after rule at 120, got ${b1.x0}", b1.x0 >= 123f)

        // Short vertical stroke (e.g. a letter 'I') must NOT split the box
        val unchanged = OcriaGeometryAndOps.splitByVerticalRules(
            gray = gray,
            imgW = w,
            imgH = h,
            boxes = listOf(wideBox),
            verticalRulesPt = listOf(floatArrayOf(120f, 60f, 80f)),
            scalePtToPx = 1f,
        )
        assertEquals(1, unchanged.size)
    }

    @Test
    fun detectRules_rejectsSolidDarkBannerAndInteriorWhiteGlyphSlivers() {
        val w = 400
        val h = 300
        val gray = ByteArray(w * h) { 255.toByte() }
        // Solid dark navy banner (#173049 -> luma 43) across top 110 px with white letter-like cutouts
        for (y in 0 until 110) {
            for (x in 0 until w) gray[y * w + x] = 43.toByte()
        }
        // Cut tall white strokes leaving narrow 1-2 px and 6 px dark slivers strictly inside the banner
        for (bx in listOf(40, 62, 65, 90, 120, 150)) {
            for (y in 18..92) {
                for (x in bx until (bx + 16)) gray[y * w + x] = 250.toByte()
            }
        }
        // Real 2px dark table rule below the banner on white paper (must remain detected!)
        for (x in 40..280) {
            gray[180 * w + x] = 20.toByte()
            gray[181 * w + x] = 20.toByte()
        }
        for (y in 160..260) {
            gray[y * w + 200] = 20.toByte()
            gray[y * w + 201] = 20.toByte()
        }
        // Real 1px border separated by a 3px white gap from a dark shaded block (right)
        for (y in 160..260) {
            for (x in 300..340) gray[y * w + x] = 60.toByte()
        }
        for (y in 160..260) gray[y * w + 296] = 15.toByte()

        val rules = OcriaLayoutAndTableDecoder.detectRules(gray, w, h, scalePtToPx = 1f)
        assertEquals("Expected only the real horizontal rule below the banner, got ${rules.h.map { it.toList() }}", 1, rules.h.size)
        assertTrue(rules.h[0][0] in 179f..183f)
        // Every detected vertical rule must be below the dark banner (y0 >= 150), never inside y=[0..110]
        assertTrue("Banner produced spurious vertical rules: ${rules.v.map { it.toList() }}", rules.v.none { it[1] < 120f })
        assertTrue("Expected real vertical rule at x=200", rules.v.any { it[0] in 199f..203f })
        assertTrue("Expected shaded-adjacent border at x=296", rules.v.any { it[0] in 295f..298f })
    }

    @Test
    fun splitByVerticalRules_skipsInvertedWhiteOnDarkBannerBox() {
        val w = 300
        val h = 160
        val gray = ByteArray(w * h) { 43.toByte() } // dark banner
        // White text strokes inside the banner with a dark gap at x=120
        for (y in 64..76) {
            for (x in 30..110) gray[y * w + x] = 250.toByte()
            for (x in 130..240) gray[y * w + x] = 250.toByte()
        }
        val bannerLine = OcriaQuad(
            org.opencv.core.Point(25.0, 58.0),
            org.opencv.core.Point(245.0, 58.0),
            org.opencv.core.Point(245.0, 82.0),
            org.opencv.core.Point(25.0, 82.0),
        )
        val result = OcriaGeometryAndOps.splitByVerticalRules(
            gray = gray,
            imgW = w,
            imgH = h,
            boxes = listOf(bannerLine),
            verticalRulesPt = listOf(floatArrayOf(120f, 0f, 159f)),
            scalePtToPx = 1f,
        )
        assertEquals("White-on-dark banner line must never be shredded by dark vertical runs", 1, result.size)
    }
}
