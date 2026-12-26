package com.veilframe.app.pdf.operations

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class XlsxMergedRichTextLayoutRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun init() {
        PDFBoxResourceLoader.init(context)
    }

    @Test
    fun mergedCertificateRichTextDoesNotInflateColAOrClipRow7OrOverlapTitle() = runBlocking {
        val wb = """
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets>
            </workbook>
        """.trimIndent()
        val wbRels = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
            </Relationships>
        """.trimIndent()
        val styles = """
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <fonts count="3">
                <font><sz val="10"/><name val="Arial"/></font>
                <font><b/><sz val="10"/><name val="Arial"/></font>
                <font><sz val="16"/><name val="Arial"/></font>
              </fonts>
              <fills count="1"><fill><patternFill patternType="none"/></fill></fills>
              <borders count="1"><border><left/><right/><top/><bottom/></border></borders>
              <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
              <cellXfs count="3">
                <xf applyFont="1" applyAlignment="1" fontId="0" fillId="0" borderId="0"><alignment horizontal="left" vertical="top" wrapText="1"/></xf>
                <xf applyFont="1" applyAlignment="1" fontId="1" fillId="0" borderId="0"><alignment horizontal="left" vertical="top" wrapText="1"/></xf>
                <xf applyFont="1" applyAlignment="1" fontId="2" fillId="0" borderId="0"><alignment horizontal="center" vertical="top" wrapText="1"/></xf>
              </cellXfs>
            </styleSheet>
        """.trimIndent()
        val sheet = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <cols>
                <col min="1" max="1" customWidth="1" width="16.6"/>
                <col min="2" max="2" customWidth="1" width="22.2"/>
                <col min="3" max="3" customWidth="1" width="17.2"/>
                <col min="4" max="4" customWidth="1" width="14.8"/>
                <col min="5" max="5" customWidth="1" width="16.5"/>
                <col min="6" max="6" customWidth="1" width="16.3"/>
              </cols>
              <sheetData>
                <row r="2" ht="42.5" customHeight="1">
                  <c r="A2" s="2" t="inlineStr"><is>
                    <r><rPr><b val="0"/><sz val="16"/><rFont val="Arial"/></rPr><t xml:space="preserve">University Name Heading&#10;</t></r>
                    <r><rPr><i/><sz val="12"/><rFont val="Arial"/></rPr><t xml:space="preserve">(Formerly Known as State University)</t></r>
                  </is></c>
                </row>
                <row r="7" ht="66" customHeight="1">
                  <c r="A7" s="1" t="inlineStr"><is>
                    <r><rPr><b/><sz val="10"/><rFont val="Arial"/></rPr><t xml:space="preserve">STUDENT NAME</t></r>
                    <r><rPr><b val="0"/><sz val="10"/><rFont val="Arial"/></rPr><t xml:space="preserve"> (Aadhaar No.: 123456789012) son/daughter of PARENT ONE and PARENT TWO has been registered provisionally at this University.&#10;&#10;</t></r>
                    <r><rPr><b val="0"/><sz val="10"/><rFont val="Arial"/></rPr><t xml:space="preserve">His/Her provisionally Student Registration Number is </t></r>
                    <r><rPr><b/><sz val="10"/><rFont val="Arial"/></rPr><t xml:space="preserve">241230110463</t></r>
                    <r><rPr><b val="0"/><sz val="10"/><rFont val="Arial"/></rPr><t xml:space="preserve"> of 2024-25.&#10;&#10;</t></r>
                    <r><rPr><b/><sz val="10"/><rFont val="Arial"/></rPr><t xml:space="preserve">Registered provisionaliy through :</t></r>
                  </is></c>
                </row>
                <row r="8" ht="17" customHeight="0">
                  <c r="A8" s="0" t="inlineStr"><is><t>College Code</t></is></c>
                  <c r="B8" s="0" t="inlineStr"><is><t>: 123</t></is></c>
                </row>
              </sheetData>
              <mergeCells>
                <mergeCell ref="A2:F2"/>
                <mergeCell ref="A7:F7"/>
                <mergeCell ref="B8:F8"/>
              </mergeCells>
              <pageMargins left="0.3937" right="0.3937" top="0.3937" bottom="0.3937" header="0.3937" footer="0.3937"/>
              <pageSetup paperSize="0" orientation="landscape"/>
            </worksheet>
        """.trimIndent()

        val xlsx = File(tempFolder.root, "cert_regression.xlsx")
        ZipOutputStream(xlsx.outputStream()).use { zos ->
            mapOf(
                "xl/workbook.xml" to wb,
                "xl/_rels/workbook.xml.rels" to wbRels,
                "xl/styles.xml" to styles,
                "xl/worksheets/sheet1.xml" to sheet,
            ).forEach { (name, xml) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(xml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }

        val parsed = OpenXmlDocumentParser.parseXlsx(xlsx).sheets.single()
        val fullLayout = SpreadsheetLayoutEngine.buildSheetLayout(parsed, 0, PDType1Font.HELVETICA, LayoutLimits(), respectSavedDimensions = false)
        assertTrue(
            "Merged A7:F7 must NOT inflate column A width (was ${fullLayout.colWidths[0]})",
            fullLayout.colWidths[0] < 150f,
        )
        assertTrue(
            "Full worksheet page width must stay compact (was ${fullLayout.naturalPageWidth})",
            fullLayout.naturalPageWidth < 900f,
        )

        // All 6 lines (including blank paragraphs) in A7:F7 must fit inside saved 66 pt height with >= 2 pt top margin.
        val spanW = (0..5).sumOf { fullLayout.colWidths[it].toDouble() }.toFloat()
        val lines = XlsxRichTextLayout.layoutLines(
            runs = parsed.richCells.getValue(6L shl 32),
            baseStyle = parsed.styles.at(6, 0),
            baseFont = PDType1Font.HELVETICA,
            defaultFontSizePt = 9f,
            maxWidthPt = spanW - 8f,
            wrapEnabled = true,
        )
        val totalH = lines.sumOf { it.lineHeightPt.toDouble() }.toFloat()
        assertTrue("Rich text block (${totalH}pt) + 2pt top pad must fit inside 66pt row so final line cannot bleed onto College Code", totalH + 2f <= 66f)

        // Mixed-size title lines (16pt above 12pt) must leave clean baseline spacing (>= 15 pt).
        val titleLines = XlsxRichTextLayout.layoutLines(
            runs = parsed.richCells.getValue(1L shl 32),
            baseStyle = parsed.styles.at(1, 0),
            baseFont = PDType1Font.HELVETICA,
            defaultFontSizePt = 9f,
            maxWidthPt = spanW - 8f,
            wrapEnabled = true,
        )
        val b0 = -(titleLines[0].maxFontSizePt * 0.90f)
        val b1 = -titleLines[0].lineHeightPt - (titleLines[1].maxFontSizePt * 0.90f)
        assertTrue("Title baseline gap must be >= 15pt, was ${b0 - b1}", (b0 - b1) >= 15f)
    }
}
