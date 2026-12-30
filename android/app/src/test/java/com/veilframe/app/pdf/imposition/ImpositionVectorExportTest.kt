package com.veilframe.app.pdf.imposition

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
class ImpositionVectorExportTest {

    @Before
    fun initPdfBox() {
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createLabeledPdf(
        labels: List<String>,
        rect: PDRectangle = PDRectangle.A4,
        offsetCropBox: Boolean = false,
    ): ByteArray {
        val doc = PDDocument()
        try {
            labels.forEachIndexed { idx, label ->
                val page = PDPage(rect)
                if (offsetCropBox) {
                    page.cropBox = PDRectangle(
                        rect.lowerLeftX + 20f,
                        rect.lowerLeftY + 30f,
                        rect.width - 40f,
                        rect.height - 60f,
                    )
                }
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 24f)
                    cs.newLineAtOffset(rect.lowerLeftX + 60f, rect.lowerLeftY + rect.height / 2f)
                    cs.showText(label)
                    cs.endText()
                }
            }
            val bos = ByteArrayOutputStream()
            doc.save(bos)
            return bos.toByteArray()
        } finally {
            doc.close()
        }
    }

    @Test
    fun vectorTwoUpPreservesSelectableTextAndHandlesQuarterTurn() = runBlocking {
        // Landscape pages placed into 2-Up landscape A4 (portrait half-cells) trigger 90-degree auto-rotate.
        val landscapeA4 = PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width)
        val src = createLabeledPdf(listOf("PAGE_ONE", "PAGE_TWO"), rect = landscapeA4)
        val layouts = ImpositionEngine.calculateLayout(
            pageCount = 2,
            sourceWidthPt = landscapeA4.width,
            sourceHeightPt = landscapeA4.height,
            config = ImpositionConfig(
                mode = ImpositionToolMode.N_UP,
                targetPaperSize = PaperSize(PaperPreset.A4),
                isLandscape = true,
                gridCols = 2,
                gridRows = 1,
                autoRotateToFit = true,
                showCropMarks = true,
                showPageNumbers = true,
                showRegistrationTargets = true,
                showSafeZones = true,
            ),
        )
        assertEquals(1, layouts.size)
        // Confirm our test genuinely exercises 90-degree auto-rotation.
        assertTrue(layouts[0].placements.all { it.rotationDegrees == 90f })

        val outFile = tempFolder.newFile("two_up_vec.pdf")
        ImpositionPdfExporter.exportImposedPdfVectorStream(
            input = ByteArrayInputStream(src),
            sheetLayouts = layouts,
            outputFile = outFile,
        )
        assertTrue(outFile.length() > 0L)

        PDDocument.load(outFile).use { outDoc ->
            assertEquals(1, outDoc.numberOfPages)
            val text = PDFTextStripper().getText(outDoc)
            // Rotated 90-degree text may be emitted one glyph per line by PDFTextStripper.
            val compact = text.replace(Regex("\\s+"), "")
            assertTrue("Expected PAGE_ONE in selectable text, got: $text", compact.contains("PAGE_ONE"))
            assertTrue("Expected PAGE_TWO in selectable text, got: $text", compact.contains("PAGE_TWO"))
            val formCount = outDoc.getPage(0).resources.xObjectNames.count()
            assertEquals(2, formCount)
        }
    }

    @Test
    fun vectorMiniZineIncludesCutSlitAndAllPages() = runBlocking {
        val labels = (1..8).map { "ZINE_P$it" }
        val src = createLabeledPdf(labels, PDRectangle.A5)
        val layouts = ImpositionEngine.calculateLayout(
            pageCount = 8,
            sourceWidthPt = PDRectangle.A5.width,
            sourceHeightPt = PDRectangle.A5.height,
            config = ImpositionConfig(
                mode = ImpositionToolMode.ZINE,
                zineType = ZineType.ONE_SHEET_8PAGE,
                targetPaperSize = PaperSize(PaperPreset.A4),
                isLandscape = true,
                showCropMarks = true,
                showPageNumbers = true,
            ),
        )
        assertEquals(1, layouts.size)

        val outFile = tempFolder.newFile("zine_vec.pdf")
        ImpositionPdfExporter.exportImposedPdfVectorStream(
            input = ByteArrayInputStream(src),
            sheetLayouts = layouts,
            outputFile = outFile,
        )
        PDDocument.load(outFile).use { outDoc ->
            assertEquals(1, outDoc.numberOfPages)
            val text = PDFTextStripper().getText(outDoc)
            assertTrue("Expected CUT SLIT mark, got: $text", text.contains("CUT SLIT"))
            for (l in labels) {
                assertTrue("Missing $l in zine output", text.contains(l))
            }
        }
    }

    @Test
    fun vectorExportSupportsOffsetCropBoxAndCropMargins() = runBlocking {
        val src = createLabeledPdf(listOf("OFFSET_CROP"), PDRectangle.A4, offsetCropBox = true)
        val layouts = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = PDRectangle.A4.width - 40f,
            sourceHeightPt = PDRectangle.A4.height - 60f,
            config = ImpositionConfig(
                mode = ImpositionToolMode.CROP_RESIZE,
                cropBox = NormalizedCropBox(leftPct = 0.05f, topPct = 0.05f, rightPct = 0.05f, bottomPct = 0.05f),
            ),
        )
        val outFile = tempFolder.newFile("crop_vec.pdf")
        ImpositionPdfExporter.exportImposedPdfVectorStream(
            input = ByteArrayInputStream(src),
            sheetLayouts = layouts,
            outputFile = outFile,
        )
        PDDocument.load(outFile).use { outDoc ->
            assertEquals(1, outDoc.numberOfPages)
            val text = PDFTextStripper().getText(outDoc)
            assertTrue("Expected OFFSET_CROP, got: $text", text.contains("OFFSET_CROP"))
        }
    }

    @Test
    fun vectorExportRejectsEdgeBleedAboveThresholdAndAllowsZeroBleed() = runBlocking {
        val src = createLabeledPdf(listOf("BLEED_TEST"))
        val badExtend = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = PDRectangle.A4.width,
            sourceHeightPt = PDRectangle.A4.height,
            config = ImpositionConfig(
                mode = ImpositionToolMode.BLEED_GENERATOR,
                bleedMm = 3f,
                bleedMethod = BleedMethod.EXTEND_EDGE,
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ImpositionPdfExporter.exportImposedPdfVectorStream(
                    input = ByteArrayInputStream(src),
                    sheetLayouts = badExtend,
                    outputFile = tempFolder.newFile("bad_extend.pdf"),
                )
            }
        }

        val badMirror = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = PDRectangle.A4.width,
            sourceHeightPt = PDRectangle.A4.height,
            config = ImpositionConfig(
                mode = ImpositionToolMode.BLEED_GENERATOR,
                bleedMm = 3f,
                bleedMethod = BleedMethod.MIRROR_EDGE,
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ImpositionPdfExporter.exportImposedPdfVectorStream(
                    input = ByteArrayInputStream(src),
                    sheetLayouts = badMirror,
                    outputFile = tempFolder.newFile("bad_mirror.pdf"),
                )
            }
        }

        val zeroBleed = ImpositionEngine.calculateLayout(
            pageCount = 1,
            sourceWidthPt = PDRectangle.A4.width,
            sourceHeightPt = PDRectangle.A4.height,
            config = ImpositionConfig(
                mode = ImpositionToolMode.BLEED_GENERATOR,
                bleedMm = 0f,
                bleedMethod = BleedMethod.EXTEND_EDGE,
            ),
        )
        val okFile = tempFolder.newFile("ok_zero_bleed.pdf")
        ImpositionPdfExporter.exportImposedPdfVectorStream(
            input = ByteArrayInputStream(src),
            sheetLayouts = zeroBleed,
            outputFile = okFile,
        )
        assertTrue(okFile.length() > 0L)
    }
}
