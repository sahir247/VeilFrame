package com.veilframe.app.pdf.operations

import android.graphics.Color
import kotlinx.coroutines.runBlocking
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PptxInheritedStyleTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildPptx(entries: Map<String, String>): File {
        val out = File(tempFolder.root, "inherited_${System.nanoTime()}.pptx")
        FileOutputStream(out).use { fos ->
            ZipOutputStream(fos).use { zos ->
                for ((name, text) in entries) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(text.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }
        return out
    }

    private fun minimalPackage(
        slideXml: String,
        layoutXml: String,
        masterXml: String,
        themeXml: String
    ): Map<String, String> = mapOf(
        "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
              <Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
              <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>
              <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>
              <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>
            </Types>""",
        "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
            </Relationships>""",
        "ppt/presentation.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
              <p:sldIdLst><p:sldId id="256" r:id="rId2"/></p:sldIdLst>
              <p:sldSz cx="9144000" cy="5143500" type="screen16x9"/>
              <p:notesSz cx="6858000" cy="9144000"/>
              <p:defaultTextStyle><a:defPPr><a:defRPr lang="en-US"/></a:defPPr></p:defaultTextStyle>
            </p:presentation>""",
        "ppt/_rels/presentation.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
            </Relationships>""",
        "ppt/slides/slide1.xml" to slideXml,
        "ppt/slides/_rels/slide1.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
            </Relationships>""",
        "ppt/slideLayouts/slideLayout1.xml" to layoutXml,
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
            </Relationships>""",
        "ppt/slideMasters/slideMaster1.xml" to masterXml,
        "ppt/slideMasters/_rels/slideMaster1.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
            </Relationships>""",
        "ppt/theme/theme1.xml" to themeXml
    )

    @Test
    fun slidePlaceholderAndThemeShapeStyleInheritAcrossLayoutMasterAndTheme() = runBlocking {
        val theme = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Custom">
              <a:themeElements>
                <a:clrScheme name="Custom">
                  <a:dk1><a:srgbClr val="112233"/></a:dk1>
                  <a:lt1><a:srgbClr val="F0F4F8"/></a:lt1>
                  <a:dk2><a:srgbClr val="223344"/></a:dk2>
                  <a:lt2><a:srgbClr val="DDEEFF"/></a:lt2>
                  <a:accent1><a:srgbClr val="108020"/></a:accent1>
                  <a:accent2><a:srgbClr val="C02020"/></a:accent2>
                  <a:accent3><a:srgbClr val="2040C0"/></a:accent3>
                  <a:accent4><a:srgbClr val="8040A0"/></a:accent4>
                  <a:accent5><a:srgbClr val="008080"/></a:accent5>
                  <a:accent6><a:srgbClr val="D06010"/></a:accent6>
                  <a:hlink><a:srgbClr val="0000FF"/></a:hlink>
                  <a:folHlink><a:srgbClr val="800080"/></a:folHlink>
                </a:clrScheme>
                <a:fontScheme name="CustomFonts">
                  <a:majorFont><a:latin typeface="sans-serif"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont>
                  <a:minorFont><a:latin typeface="serif"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont>
                </a:fontScheme>
                <a:fmtScheme name="CustomFmt">
                  <a:fillStyleLst>
                    <a:solidFill><a:schemeClr val="phClr"/></a:solidFill>
                    <a:gradFill><a:gsLst>
                      <a:gs pos="0"><a:schemeClr val="phClr"><a:tint val="70000"/></a:schemeClr></a:gs>
                      <a:gs pos="100000"><a:schemeClr val="phClr"><a:shade val="60000"/></a:schemeClr></a:gs>
                    </a:gsLst><a:lin ang="5400000" scaled="1"/></a:gradFill>
                  </a:fillStyleLst>
                  <a:lnStyleLst>
                    <a:ln w="50800"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln>
                  </a:lnStyleLst>
                  <a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>
                  <a:bgFillStyleLst>
                    <a:solidFill><a:schemeClr val="phClr"/></a:solidFill>
                  </a:bgFillStyleLst>
                </a:fmtScheme>
              </a:themeElements>
            </a:theme>"""
        val master = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sldMaster xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:cSld>
                <p:bg><p:bgRef idx="1001"><a:schemeClr val="lt2"/></p:bgRef></p:bg>
                <p:spTree>
                  <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                  <p:sp><p:nvSpPr><p:cNvPr id="2" name="Master Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                    <p:spPr><a:xfrm><a:off x="457200" y="274320"/><a:ext cx="8229600" cy="1143000"/></a:xfrm><a:prstGeom prst="rect"/><a:solidFill><a:schemeClr val="accent3"/></a:solidFill></p:spPr>
                    <p:txBody><a:bodyPr anchor="ctr"/><a:lstStyle/><a:p><a:r><a:t>Master</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
              <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
              <p:txStyles>
                <p:titleStyle><a:lvl1pPr algn="ctr"><a:defRPr sz="3600" b="1"><a:solidFill><a:schemeClr val="lt1"/></a:solidFill><a:latin typeface="+mj-lt"/></a:defRPr></a:lvl1pPr></p:titleStyle>
                <p:bodyStyle><a:lvl1pPr><a:defRPr sz="2000"/></a:lvl1pPr></p:bodyStyle>
                <p:otherStyle><a:lvl1pPr><a:defRPr sz="1800"/></a:lvl1pPr></p:otherStyle>
              </p:txStyles>
            </p:sldMaster>"""
        val layout = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sldLayout xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" type="title">
              <p:cSld><p:spTree>
                <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                <p:sp><p:nvSpPr><p:cNvPr id="2" name="Layout Title"/><p:cNvSpPr/><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr>
                  <p:spPr><a:xfrm><a:off x="457200" y="274320"/><a:ext cx="8229600" cy="1143000"/></a:xfrm></p:spPr>
                  <p:txBody><a:bodyPr anchor="ctr"/><a:lstStyle><a:lvl1pPr><a:defRPr><a:solidFill><a:schemeClr val="accent1"/></a:solidFill></a:defRPr></a:lvl1pPr></a:lstStyle><a:p><a:r><a:t>Layout</a:t></a:r></a:p></p:txBody>
                </p:sp>
              </p:spTree></p:cSld>
            </p:sldLayout>"""
        val slide = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:cSld><p:spTree>
                <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                <p:sp>
                  <p:nvSpPr><p:cNvPr id="2" name="Slide Title"/><p:cNvSpPr/><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr>
                  <p:spPr><a:xfrm><a:off x="457200" y="274320"/><a:ext cx="8229600" cy="1143000"/></a:xfrm></p:spPr>
                  <p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Title Text</a:t></a:r></a:p></p:txBody>
                </p:sp>
                <p:sp>
                  <p:nvSpPr><p:cNvPr id="3" name="Themed Card"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                  <p:spPr><a:xfrm><a:off x="914400" y="2000000"/><a:ext cx="7315200" cy="2000000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>
                  <p:style>
                    <a:lnRef idx="1"><a:schemeClr val="accent2"/></a:lnRef>
                    <a:fillRef idx="2"><a:schemeClr val="accent2"/></a:fillRef>
                    <a:effectRef idx="0"><a:schemeClr val="accent2"/></a:effectRef>
                    <a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef>
                  </p:style>
                  <p:txBody><a:bodyPr anchor="ctr"/><a:lstStyle/><a:p><a:r><a:t>Themed Card</a:t></a:r></a:p></p:txBody>
                </p:sp>
              </p:spTree></p:cSld>
            </p:sld>"""

        val file = buildPptx(minimalPackage(slide, layout, master, theme))
        XMLSlideShow(file.inputStream()).use { ppt ->
            val slideObj = ppt.slides.single()
            val titleShape = slideObj.shapes[0] as org.apache.poi.xslf.usermodel.XSLFTextShape
            val cardShape = slideObj.shapes[1] as org.apache.poi.xslf.usermodel.XSLFTextShape
            val themeMap = PptxTableStyle.themeColors(
                slideObj.theme.xmlObject.domNode,
                slideObj.xmlObject.domNode,
                slideObj.slideLayout.xmlObject.domNode,
                slideObj.slideLayout.slideMaster.xmlObject.domNode
            )
            val titleCtx = PptxInheritedStyle.textContext(titleShape, slideObj, PptxInheritedStyle.safeDefaultTextStyleNode(ppt), themeMap::get)
            val titlePara = PptxInheritedStyle.resolveParagraph(titleCtx, titleShape.textParagraphs.single(), 0)
            val titleRun = PptxInheritedStyle.resolveRunStyle(titleCtx, titleShape.textParagraphs.single(), titleShape.textParagraphs.single().textRuns.single(), 0, 14f, Color.BLACK, themeMap::get)
            assertEquals("CENTER", titlePara.alignment)
            assertEquals(36f, titleRun.sizePt, 0.01f)
            assertTrue(titleRun.bold)
            assertEquals("sans-serif", titleRun.family)
            assertEquals(0xFF108020.toInt(), titleRun.color)

            val cardCtx = PptxInheritedStyle.textContext(cardShape, slideObj, PptxInheritedStyle.safeDefaultTextStyleNode(ppt), themeMap::get)
            val cardRun = PptxInheritedStyle.resolveRunStyle(cardCtx, cardShape.textParagraphs.single(), cardShape.textParagraphs.single().textRuns.single(), 0, 14f, Color.BLACK, themeMap::get)
            assertEquals("serif", cardRun.family)
            assertEquals(0xFFF0F4F8.toInt(), cardRun.color)
            assertEquals(18f, cardRun.sizePt, 0.01f)
        }

        val bitmaps = OfficeConverter().renderPptxToBitmaps(file, 640)
        try {
            val bmp = bitmaps.single()
            // Master bgRef idx=1001 lt2 = #DDEEFF
            val corner = bmp.getPixel(5, 5)
            assertEquals(0xFF, Color.red(corner).let { if (it in 0xDC..0xDF) 0xFF else it })
            assertEquals(0xDD, Color.red(corner))
            assertEquals(0xEE, Color.green(corner))
            assertEquals(0xFF, Color.blue(corner))
            // Title box at y~20..80 inherited solid accent3 fill (#2040C0) from master placeholder
            val titleFillPx = bmp.getPixel(45, 50)
            assertEquals(0x20, Color.red(titleFillPx))
            assertEquals(0x40, Color.green(titleFillPx))
            assertEquals(0xC0, Color.blue(titleFillPx))
            // Themed card at x~64..576, y~140..280 uses gradient from p:style fillRef idx=2 with accent2 (#C02020)
            val topCard = bmp.getPixel(80, 150)
            val bottomCard = bmp.getPixel(80, 265)
            assertTrue("Expected vertical gradient on themed card: top=$topCard bottom=$bottomCard", Color.red(topCard) > Color.red(bottomCard) + 20)
        } finally {
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }
    @org.junit.Test fun scriptRunsKeepCjkMongolianAndLatinFontSlotsSeparate() {
        val source="ABC漢字ᠮᠣᠩᠭᠣᠯ\u180B\u202Fᠤᠨ"
        val segments=PptxInheritedStyle.scriptRuns(source)
        org.junit.Assert.assertEquals(listOf("latin","ea","cs"),segments.map { it.slot })
        org.junit.Assert.assertEquals(source,segments.joinToString("") { it.text })
        org.junit.Assert.assertTrue(segments.last().text.contains("\u180B\u202F"))
    }
}
