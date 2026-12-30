package com.veilframe.app.pdf.operations

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class XlsxEmbeddedImageAndRichTextTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun initPdfBox() {
        PDFBoxResourceLoader.init(context)
    }

    private fun createBinaryZip(entries: Map<String, ByteArray>): File {
        val file = File(tempFolder.root, "fixture_${System.nanoTime()}.xlsx")
        ZipOutputStream(file.outputStream()).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return file
    }

    private fun tinyPngBytes(): ByteArray {
        val bmp = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.argb(255, 24, 119, 242))
        val out = ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun tinyJpegBytes(color: Int): ByteArray {
        val bmp = android.graphics.Bitmap.createBitmap(12, 16, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun parsesEmbeddedImagesAndRichTextWithoutMarkingUnsupported() = runBlocking {
        val logo = tinyPngBytes()
        val photo1 = tinyJpegBytes(android.graphics.Color.RED)
        val photo2 = tinyJpegBytes(android.graphics.Color.GREEN)

        val wb = """
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="Cert1" sheetId="1" r:id="rId1"/>
                <sheet name="Cert2" sheetId="2" r:id="rId2"/>
              </sheets>
            </workbook>
        """.trimIndent()
        val wbRels = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
              <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
            </Relationships>
        """.trimIndent()
        val styles = """
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <fonts count="2">
                <font><sz val="10"/><name val="Arial"/></font>
                <font><b/><sz val="12"/><name val="Arial"/></font>
              </fonts>
              <fills count="1"><fill><patternFill patternType="none"/></fill></fills>
              <borders count="3">
                <border><left/><right/><top/><bottom/></border>
                <border><left style="thin"/><top style="thin"/><bottom style="thin"/></border>
                <border><right style="thin"/><top style="thin"/><bottom style="thin"/></border>
              </borders>
              <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
              <cellXfs count="4">
                <xf fontId="0" fillId="0" borderId="0"/>
                <xf applyFont="1" applyAlignment="1" fontId="0" fillId="0" borderId="0"><alignment horizontal="center" vertical="top" wrapText="1"/></xf>
                <xf applyBorder="1" fontId="0" fillId="0" borderId="1"/>
                <xf applyBorder="1" fontId="0" fillId="0" borderId="2"/>
              </cellXfs>
            </styleSheet>
        """.trimIndent()

        fun sheetXml(name: String) = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                       xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheetViews><sheetView workbookViewId="0" showGridLines="0"/></sheetViews>
              <cols>
                <col min="1" max="1" customWidth="1" width="20"/>
                <col min="2" max="2" customWidth="1" width="20"/>
                <col min="3" max="3" customWidth="1" width="16"/>
                <col min="4" max="4" customWidth="1" width="0.0234375"/>
              </cols>
              <sheetData>
                <row r="1" ht="40" customHeight="1">
                  <c r="A1" s="1" t="inlineStr"><is>
                    <r><rPr><b/><sz val="16"/><color rgb="FF112233"/><rFont val="Arial"/></rPr><t xml:space="preserve">University Header&#10;</t></r>
                    <r><rPr><b val="0"/><i/><sz val="12"/><rFont val="Arial"/></rPr><t xml:space="preserve">(Subtitle Line)</t></r>
                  </is></c>
                </row>
                <row r="2" ht="90" customHeight="1">
                  <c r="A2" s="0" t="inlineStr"><is><t>$name</t></is></c>
                  <c r="C2" s="2" t="str"/>
                  <c r="D2" s="3" t="str"/>
                </row>
              </sheetData>
              <mergeCells>
                <mergeCell ref="A1:C1"/>
                <mergeCell ref="C2:D2"/>
              </mergeCells>
              <pageMargins left="0.3937" right="0.3937" top="0.3937" bottom="0.3937" header="0.3937" footer="0.3937"/>
              <pageSetup paperSize="0" orientation="landscape"/>
              <drawing r:id="rIdD"/>
            </worksheet>
        """.trimIndent()

        fun drawingXml() = """
            <xdr:wsDr xmlns:xdr="http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing"
                      xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <xdr:twoCellAnchor>
                <xdr:from><xdr:col>0</xdr:col><xdr:colOff>0</xdr:colOff><xdr:row>1</xdr:row><xdr:rowOff>0</xdr:rowOff></xdr:from>
                <xdr:to><xdr:col>0</xdr:col><xdr:colOff>762000</xdr:colOff><xdr:row>1</xdr:row><xdr:rowOff>762000</xdr:rowOff></xdr:to>
                <xdr:pic>
                  <xdr:blipFill><a:blip r:embed="rIdLogo"/></xdr:blipFill>
                </xdr:pic>
                <xdr:clientData/>
              </xdr:twoCellAnchor>
              <xdr:oneCellAnchor>
                <xdr:from><xdr:col>2</xdr:col><xdr:colOff>12700</xdr:colOff><xdr:row>1</xdr:row><xdr:rowOff>12700</xdr:rowOff></xdr:from>
                <xdr:ext cx="635000" cy="889000"/>
                <xdr:pic>
                  <xdr:blipFill><a:blip r:embed="rIdPhoto"/></xdr:blipFill>
                </xdr:pic>
                <xdr:clientData/>
              </xdr:oneCellAnchor>
              <xdr:absoluteAnchor>
                <xdr:pos x="127000" y="127000"/>
                <xdr:ext cx="254000" cy="254000"/>
                <xdr:pic>
                  <xdr:blipFill><a:blip r:embed="rIdLogo"/></xdr:blipFill>
                </xdr:pic>
                <xdr:clientData fPrintsWithSheet="0"/>
              </xdr:absoluteAnchor>
            </xdr:wsDr>
        """.trimIndent()

        fun rels(photo: String) = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdLogo" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/logo.png"/>
              <Relationship Id="rIdPhoto" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/$photo"/>
            </Relationships>
        """.trimIndent()

        val sheetRel = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdD" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/drawing" Target="../drawings/d.xml"/>
            </Relationships>
        """.trimIndent()

        val xlsx = createBinaryZip(
            mapOf(
                "xl/workbook.xml" to wb.toByteArray(),
                "xl/_rels/workbook.xml.rels" to wbRels.toByteArray(),
                "xl/styles.xml" to styles.toByteArray(),
                "xl/worksheets/sheet1.xml" to sheetXml("Candidate One").toByteArray(),
                "xl/worksheets/sheet2.xml" to sheetXml("Candidate Two").toByteArray(),
                "xl/worksheets/_rels/sheet1.xml.rels" to sheetRel.toByteArray(),
                "xl/worksheets/_rels/sheet2.xml.rels" to """
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rIdD" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/drawing" Target="../drawings/d2.xml"/>
                    </Relationships>
                """.trimIndent().toByteArray(),
                "xl/drawings/d.xml" to drawingXml().toByteArray(),
                "xl/drawings/d2.xml" to drawingXml().toByteArray(),
                "xl/drawings/_rels/d.xml.rels" to rels("p1.jpg").toByteArray(),
                "xl/drawings/_rels/d2.xml.rels" to rels("p2.jpg").toByteArray(),
                "xl/media/logo.png" to logo,
                "xl/media/p1.jpg" to photo1,
                "xl/media/p2.jpg" to photo2,
            ),
        )

        val parsed = OpenXmlDocumentParser.parseXlsx(xlsx)
        assertEquals(2, parsed.sheets.size)
        for (sheet in parsed.sheets) {
            assertEquals("Expected zero unsupported drawings", 0, sheet.unsupportedDrawings)
            assertEquals(3, sheet.images.size)
            assertEquals(true, sheet.images[0].printsWithSheet)
            assertEquals(false, sheet.images[2].printsWithSheet)
            val rich = sheet.richCells[0L]
            assertNotNull("Expected inline rich text runs on A1", rich)
            assertEquals(true, rich!![0].bold)
            assertEquals(16f, rich[0].fontSizePt)
            assertEquals(0x112233, rich[0].textRgb)
            assertEquals(false, rich[1].bold)
            assertEquals(true, rich[1].italic)
            assertEquals(12f, rich[1].fontSizePt)
        }

        // Saved print layout: US Letter Landscape (792 x 612 pt), 0 pt spacer col allowed, fPrintsWithSheet=0 omitted, logo deduplicated!
        val printedPdf = File(tempFolder.root, "printed.pdf")
        OfficeConverter().convertXlsxToPdf(xlsx, printedPdf, context, savedPrintLayout = true)
        PDDocument.load(printedPdf).use { doc ->
            assertEquals(2, doc.numberOfPages)
            assertEquals(792f, doc.getPage(0).mediaBox.width, 0.5f)
            assertEquals(612f, doc.getPage(0).mediaBox.height, 0.5f)
            val text = PDFTextStripper().getText(doc)
            assertTrue(text.contains("University Header"))
            assertTrue(text.contains("(Subtitle Line)"))
            assertTrue(text.contains("Candidate One"))
            assertTrue(text.contains("Candidate Two"))

            val p0Images = doc.getPage(0).resources.xObjectNames
                .mapNotNull { doc.getPage(0).resources.getXObject(it) as? PDImageXObject }
            val p1Images = doc.getPage(1).resources.xObjectNames
                .mapNotNull { doc.getPage(1).resources.getXObject(it) as? PDImageXObject }
            // Only the 2 printsWithSheet=true images appear per page
            assertEquals(2, p0Images.size)
            assertEquals(2, p1Images.size)
            val p0Logo = p0Images.first { it.width == 8 }.cosObject as COSStream
            val p1Logo = p1Images.first { it.width == 8 }.cosObject as COSStream
            assertSame("Shared logo image stream must be deduplicated across pages", p0Logo, p1Logo)
        }

        // Full worksheet export also retains all 3 images (no unsupported drawing warning banner).
        val fullPdf = File(tempFolder.root, "full.pdf")
        OfficeConverter().convertXlsxToPdf(xlsx, fullPdf, context, savedPrintLayout = false)
        PDDocument.load(fullPdf).use { doc ->
            assertEquals(2, doc.numberOfPages)
            val text = PDFTextStripper().getText(doc)
            assertTrue(!text.contains("unsupported"))
            val p0Images = doc.getPage(0).resources.xObjectNames
                .mapNotNull { doc.getPage(0).resources.getXObject(it) as? PDImageXObject }
            assertEquals(2, p0Images.size) // logo.png is referenced twice -> 1 deduplicated XObject + 1 photo = 2 unique XObjects
        }
    }

    @Test
    fun richTextLayoutWrapsAcrossRunBoundariesAndDropsTrailingNewline() {
        val runs = listOf(
            XlsxRichRun("ALPHA NAME ", bold = true, fontSizePt = 10f),
            XlsxRichRun("middle regular words ", bold = false, fontSizePt = 10f),
            XlsxRichRun("END.\n", bold = true, fontSizePt = 10f),
        )
        val lines = XlsxRichTextLayout.layoutLines(
            runs = runs,
            baseStyle = XlsxCellStyle(),
            baseFont = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,
            defaultFontSizePt = 10f,
            maxWidthPt = 120f,
            wrapEnabled = true,
        )
        assertTrue("Expected wrapping across lines, got ${lines.size}", lines.size >= 2)
        val joined = lines.joinToString(" ") { l -> l.segments.joinToString("") { it.text } }
        assertTrue(joined.contains("ALPHA NAME"))
        assertTrue(joined.contains("END."))
        assertTrue("Trailing empty paragraph must be dropped", lines.last().segments.isNotEmpty())
    }
}
