package com.veilframe.app.pdf.imposition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImpositionEngineTest {

    @Test
    fun bookletHorizontalAndVerticalFoldMetadata() {
        val left = ImpositionEngine.calculateLayout(
            pageCount = 6,
            sourceWidthPt = 595f,
            sourceHeightPt = 842f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.BOOKLET,
                bindingDirection = BindingDirection.LEFT_WESTERN,
                showPageNumbers = true,
                bleedMethod = BleedMethod.EXTEND_EDGE,
            ),
        )
        assertEquals(4, left.size)
        assertTrue(left.all { it.isHorizontalFold == false })
        assertTrue(left.all { it.showPageNumbers })
        assertTrue(left.all { it.bleedMethod == BleedMethod.EXTEND_EDGE })
        // 6 pages padded to 8 -> 2 blank pad placements (-1)
        assertEquals(2, left.flatMap { it.placements }.count { it.sourcePageIndex == -1 })

        val top = ImpositionEngine.calculateLayout(
            pageCount = 4,
            sourceWidthPt = 595f,
            sourceHeightPt = 842f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.BOOKLET,
                bindingDirection = BindingDirection.TOP_CALENDAR,
                showPageNumbers = true,
            ),
        )
        assertEquals(2, top.size)
        assertTrue(top.all { it.isHorizontalFold == true })
        assertTrue(top.all { it.showPageNumbers })
    }

    @Test
    fun bookletSignatureSplitting() {
        val sheets = ImpositionEngine.calculateLayout(
            pageCount = 12,
            sourceWidthPt = 595f,
            sourceHeightPt = 842f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.BOOKLET,
                signatureSize = 8,
            ),
        )
        // 12 pages -> 2 signatures (8 + 4 padded to 8? totalPadded=12 -> sig1=8 (4 sides), sig2=4 (2 sides))
        assertEquals(6, sheets.size)
        val firstSigPages = sheets.take(4).flatMap { it.placements }.map { it.sourcePageIndex }.toSet()
        assertEquals((0..7).toSet(), firstSigPages)
        val secondSigPages = sheets.drop(4).flatMap { it.placements }.map { it.sourcePageIndex }.toSet()
        assertEquals((8..11).toSet(), secondSigPages)
    }

    @Test
    fun cutStackLtrAndRtlOrders() {
        val ltr = ImpositionEngine.buildCutStackOrder(8, NUpLayoutMode.CUT_STACK_LTR)
        assertEquals(listOf(0, 2, 4, 6, 3, 1, 7, 5), ltr)

        val rtl = ImpositionEngine.buildCutStackOrder(8, NUpLayoutMode.CUT_STACK_RTL)
        assertEquals(listOf(2, 0, 6, 4, 1, 3, 5, 7), rtl)

        val partial = ImpositionEngine.buildCutStackOrder(5, NUpLayoutMode.CUT_STACK_LTR)
        assertEquals(8, partial.size)
        assertEquals(3, partial.count { it == -1 })
    }

    @Test
    fun cardsDuplexMirrorsBackColumnsAndPassesFlags() {
        val sheets = ImpositionEngine.calculateLayout(
            pageCount = 4,
            sourceWidthPt = 300f,
            sourceHeightPt = 200f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.CARDS,
                cardMode = CardMode.DUPLEX,
                gridCols = 2,
                gridRows = 1,
                showPageNumbers = true,
                bleedMethod = BleedMethod.MIRROR_EDGE,
            ),
        )
        assertEquals(2, sheets.size)
        val front = sheets[0]
        val back = sheets[1]
        assertTrue(front.showPageNumbers && back.showPageNumbers)
        assertEquals(BleedMethod.MIRROR_EDGE, back.bleedMethod)
        // Front: col 0 = page 0, col 1 = page 2
        val frontP0 = front.placements.first { it.sourcePageIndex == 0 }
        val frontP2 = front.placements.first { it.sourcePageIndex == 2 }
        assertTrue(frontP0.xPt < frontP2.xPt)
        // Back mirrored: col 1 = page 1 (behind p0), col 0 = page 3 (behind p2)
        val backP1 = back.placements.first { it.sourcePageIndex == 1 }
        val backP3 = back.placements.first { it.sourcePageIndex == 3 }
        assertTrue(backP3.xPt < backP1.xPt)
    }

    @Test
    fun cardsRepeatProducesOneFullSheetPerSourcePage() {
        val sheets = ImpositionEngine.calculateLayout(
            pageCount = 2,
            sourceWidthPt = 250f,
            sourceHeightPt = 150f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.CARDS,
                cardMode = CardMode.REPEAT,
                gridCols = 2,
                gridRows = 3,
                showPageNumbers = true,
            ),
        )
        assertEquals(2, sheets.size)
        assertEquals(6, sheets[0].placements.size)
        assertTrue(sheets[0].placements.all { it.sourcePageIndex == 0 })
        assertTrue(sheets[1].placements.all { it.sourcePageIndex == 1 })
        assertTrue(sheets.all { it.showPageNumbers })
    }

    @Test
    fun miniZineMultiSheetAndHonorsMarkFlags() {
        val sheets = ImpositionEngine.calculateLayout(
            pageCount = 10,
            sourceWidthPt = 595f,
            sourceHeightPt = 842f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.ZINE,
                zineType = ZineType.ONE_SHEET_8PAGE,
                showCropMarks = false,
                showSafeZones = false,
                showRegistrationTargets = true,
                showPageNumbers = true,
                bleedMm = -2f,
            ),
        )
        assertEquals(2, sheets.size)
        assertTrue(sheets.all { it.isMiniZine8Page })
        assertTrue(sheets.all { !it.showCropMarks })
        assertTrue(sheets.all { !it.showSafeZone })
        assertTrue(sheets.all { it.showRegistrationTargets })
        assertTrue(sheets.all { it.showPageNumbers })
        assertTrue(sheets.all { it.bleedPt == 0f })
        assertNull(sheets[0].isHorizontalFold)
        // Top row rotated 180 deg, bottom row 0 deg
        assertEquals(180f, sheets[0].placements.first().rotationDegrees, 0.01f)
        assertEquals(0f, sheets[0].placements.last().rotationDegrees, 0.01f)
        assertEquals(6, sheets[1].placements.count { it.sourcePageIndex == -1 })
    }

    @Test
    fun cropResizeClampsExtremeCropAndBleedMarksClampsNegative() {
        val cropped = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = 600f,
            sourceHeightPt = 800f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.CROP_RESIZE,
                cropBox = NormalizedCropBox(leftPct = 0.6f, topPct = 0.6f, rightPct = 0.6f, bottomPct = 0.6f),
                showPageNumbers = true,
            ),
        )
        assertEquals(1, cropped.size)
        assertTrue(cropped[0].showPageNumbers)
        val p = cropped[0].placements.single()
        assertTrue(p.widthPt.isFinite() && p.widthPt > 0f)
        assertTrue(p.heightPt.isFinite() && p.heightPt > 0f)

        val bleed = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = 500f,
            sourceHeightPt = 700f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.BLEED_GENERATOR,
                bleedMm = -5f,
                bleedMethod = BleedMethod.EXTEND_EDGE,
                showPageNumbers = true,
            ),
        )
        assertEquals(0f, bleed[0].bleedPt, 0.001f)
        assertEquals(BleedMethod.EXTEND_EDGE, bleed[0].bleedMethod)
        assertTrue(bleed[0].showPageNumbers)
    }

    @Test
    fun customPaperAndAutoRotateAndFitModes() {
        val customW = PaperSize.mmToPoints(300f)
        val customH = PaperSize.mmToPoints(450f)
        val paper = PaperSize(PaperPreset.CUSTOM, customW, customH)
        assertEquals(customW, paper.width(isLandscape = false), 0.1f)
        assertEquals(customH, paper.height(isLandscape = false), 0.1f)
        assertEquals(customH, paper.width(isLandscape = true), 0.1f)
        assertEquals(customW, paper.height(isLandscape = true), 0.1f)

        val rotated = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = 842f,
            sourceHeightPt = 595f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.N_UP,
                targetPaperSize = PaperSize(PaperPreset.A4),
                isLandscape = false,
                gridCols = 1,
                gridRows = 1,
                fitMode = FitMode.FIT,
                autoRotateToFit = true,
            ),
        )
        assertEquals(90f, rotated[0].placements.single().rotationDegrees, 0.01f)

        val stretched = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = 400f,
            sourceHeightPt = 200f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.N_UP,
                targetPaperSize = PaperSize(PaperPreset.A4),
                isLandscape = false,
                gridCols = 1,
                gridRows = 1,
                marginTopMm = 0f,
                marginBottomMm = 0f,
                marginLeftMm = 0f,
                marginRightMm = 0f,
                fitMode = FitMode.STRETCH,
            ),
        )
        val sp = stretched[0].placements.single()
        assertNotNull(sp)
        assertFalse(sp.rotationDegrees != 0f)
        assertEquals(PaperPreset.A4.widthPt, sp.widthPt, 0.5f)
        assertEquals(PaperPreset.A4.heightPt, sp.heightPt, 0.5f)
    }
}
