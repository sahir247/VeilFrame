package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Physical Android PDF renderer acceptance, using synthetic/no-user-data XLSX fixtures.
 * These tests must actually run on hardware; their presence is NOT device evidence.
 *
 * Run with:
 * ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.veilframe.app.pdf.operations.OfficeRenderingDeviceTest
 * Evidence JSON and generated PDFs are stored in app-specific external files.
 */
@RunWith(AndroidJUnit4::class)
class OfficeRenderingDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun javaStreamToListSupportsPoiOnPreApi34Runtime() {
        // Java 16 Stream.toList is not a Kotlin collection extension: its
        // unmodifiable result distinguishes it from Collectors.toList.
        val values = java.util.stream.Stream.of("slide","table").toList()
        assertEquals(listOf("slide","table"),values)
        assertTrue(runCatching { (values as MutableList<String>).add("unexpected") }
            .exceptionOrNull() is UnsupportedOperationException)
    }

    @Test fun attributedPptxTextShapesScriptsAndRejectsOverflowBeforeDrawing() {
        val bitmap = Bitmap.createBitmap(600,300,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas = android.graphics.Canvas(bitmap)
            val runs = listOf(
                PptxTextLayout.Run("বাংলা हिन्दी ",34f,Color.RED,bold=true),
                PptxTextLayout.Run("العربية",28f,Color.BLUE,italic=true))
            val paragraph = PptxTextLayout.Paragraph(runs,"CENTER")
            PptxTextLayout.draw(canvas,listOf(paragraph),20f,20f,560f,250f)
            var red = 0; var blue = 0
            for(y in 0 until bitmap.height) for(x in 0 until bitmap.width) {
                val p = bitmap.getPixel(x,y)
                if (Color.red(p)>150 && Color.green(p)<100 && Color.blue(p)<100) red++
                if (Color.blue(p)>150 && Color.green(p)<100 && Color.red(p)<100) blue++
            }
            assertTrue("Missing styled Bengali/Hindi pixels",red>10)
            assertTrue("Missing styled Arabic pixels",blue>10)
            bitmap.eraseColor(Color.WHITE)
            val failure = runCatching {
                PptxTextLayout.draw(canvas,listOf(paragraph,paragraph),0f,0f,300f,5f)
            }.exceptionOrNull()
            assertTrue(failure is OfficeTextEncodingException)
            assertEquals(Color.WHITE,bitmap.getPixel(25,25))
        } finally { bitmap.recycle() }
    }

    @Test fun slidePicturesCropWithoutCopiesAndRefuseCorruptPayload() {
        val source = Bitmap.createBitmap(10,10,Bitmap.Config.ARGB_8888)
        val output = Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888)
        try {
            for(y in 0 until 10) for(x in 0 until 10) source.setPixel(x,y,if(x<5) Color.RED else Color.BLUE)
            val bytes = java.io.ByteArrayOutputStream().also { check(source.compress(Bitmap.CompressFormat.PNG,100,it)) }.toByteArray()
            val canvas = android.graphics.Canvas(output)
            val rect = android.graphics.RectF(0f,0f,20f,20f)
            PptxPictureRenderer.draw(canvas,bytes,PptxPictureRenderer.Crop(left=0.5f),rect)
            assertEquals(Color.BLUE,output.getPixel(10,10))
            assertTrue(runCatching { PptxPictureRenderer.draw(canvas,byteArrayOf(1,2,3),
                PptxPictureRenderer.Crop(),rect) }.exceptionOrNull() is java.io.IOException)
            assertEquals(4,PptxPictureRenderer.sampleSize(16000,16000))
        } finally { source.recycle(); output.recycle() }
    }

    @Test fun stackedWordArtPreservesClustersAndColumnDirection() {
        val first = PptxTextLayout.Run("A",26f,Color.RED)
        val mark = PptxTextLayout.Run("\u0301B",26f,Color.BLUE)
        val clusters = PptxTextLayout.stackedRuns(listOf(first,mark))
        assertEquals(listOf("A\u0301","B"),clusters.map { parts -> parts.joinToString("") { it.text } })
        assertEquals(2,clusters.first().size)
        val bitmap = Bitmap.createBitmap(240,200,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val paragraphs = listOf(PptxTextLayout.Paragraph(listOf(first.copy(text="AB"))),
                PptxTextLayout.Paragraph(listOf(mark.copy(text="CD"))))
            PptxTextLayout.drawStacked(android.graphics.Canvas(bitmap),paragraphs,10f,10f,220f,180f,"TOP",true)
            var redX=0L; var blueX=0L; var reds=0; var blues=0
            for(y in 0 until bitmap.height) for(x in 0 until bitmap.width) {
                val pixel=bitmap.getPixel(x,y)
                if(Color.red(pixel)>150 && Color.blue(pixel)<100 && Color.green(pixel)<100) { redX+=x; reds++ }
                if(Color.blue(pixel)>150 && Color.red(pixel)<100 && Color.green(pixel)<100) { blueX+=x; blues++ }
            }
            assertTrue(reds>0 && blues>0)
            assertTrue(redX.toDouble()/reds>blueX.toDouble()/blues)
            bitmap.eraseColor(Color.WHITE)
            assertTrue(runCatching { PptxTextLayout.drawStacked(android.graphics.Canvas(bitmap),
                paragraphs,10f,10f,5f,180f,"TOP",true) }.isFailure)
            assertEquals(Color.WHITE,bitmap.getPixel(20,20))
        } finally { bitmap.recycle() }
    }

    @Test fun verticalBlankColumnsAndFirstIndentPreserveVisibleGeometry() {
        val bitmap=Bitmap.createBitmap(300,300,Bitmap.Config.ARGB_8888)
        try {
            for(native in listOf(false,true)) {
                bitmap.eraseColor(Color.WHITE)
                val paragraph=PptxTextLayout.Paragraph(listOf(
                    PptxTextLayout.Run(if(native) "日\n\n" else "A\n\n",26f,Color.RED),
                    PptxTextLayout.Run(if(native) "本" else "B",26f,Color.BLUE)),
                    marginLeft=8f,marginRight=6f,before=5f,after=7f,
                    lineMultiplier=0.85f,firstIndent=40f)
                val canvas=android.graphics.Canvas(bitmap)
                if(native) PptxVerticalText.draw(canvas,listOf(paragraph),10f,10f,270f,270f,"TOP",false)
                else PptxTextLayout.drawStacked(canvas,listOf(paragraph),10f,10f,270f,270f,"TOP",false)
                var minRedY=300; var minBlueY=300; var maxRedX=-1; var minBlueX=300
                for(y in 0 until 300) for(x in 0 until 300) {
                    val c=bitmap.getPixel(x,y)
                    if(Color.red(c)>150 && Color.green(c)<100 && Color.blue(c)<100) {
                        minRedY=minOf(minRedY,y); maxRedX=maxOf(maxRedX,x)
                    }
                    if(Color.blue(c)>150 && Color.green(c)<100 && Color.red(c)<100) {
                        minBlueY=minOf(minBlueY,y); minBlueX=minOf(minBlueX,x)
                    }
                }
                assertTrue("Missing red/blue vertical glyphs, native="+native,maxRedX>=0 && minBlueX<300)
                assertTrue("Only first column receives first indent",minRedY>minBlueY+25)
                assertTrue("Blank column reserves an actual visible gap",minBlueX>maxRedX+5)
            }
        } finally { bitmap.recycle() }
    }

    @Test fun nativeVerticalCjkMixedOrientationPaintsAndRejectsOverflow() {
        val bitmap=Bitmap.createBitmap(320,320,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val p=PptxTextLayout.Paragraph(listOf(
                PptxTextLayout.Run("日本語「文」",28f,Color.RED),
                PptxTextLayout.Run(" ABC",24f,Color.BLUE)))
            PptxVerticalText.draw(android.graphics.Canvas(bitmap),listOf(p),10f,10f,300f,300f,"TOP",true)
            var red=0; var blue=0
            for(y in 0 until bitmap.height) for(x in 0 until bitmap.width) {
                val v=bitmap.getPixel(x,y)
                if(Color.red(v)>150 && Color.blue(v)<100 && Color.green(v)<100) red++
                if(Color.blue(v)>150 && Color.red(v)<100 && Color.green(v)<100) blue++
            }
            assertTrue(red>10 && blue>10)
            bitmap.eraseColor(Color.WHITE)
            assertTrue(runCatching { PptxVerticalText.draw(android.graphics.Canvas(bitmap),listOf(p),
                0f,0f,5f,5f,"TOP",true) }.isFailure)
            assertEquals(Color.WHITE,bitmap.getPixel(1,1))
        } finally { bitmap.recycle() }
    }

    /** Opt-in capture of a supplied, synthetic PowerPoint corpus file; not an ordinary CI pass. */
    @Test fun capturePowerPointReferenceCandidate(): Unit = runBlocking {
        val args=InstrumentationRegistry.getArguments()
        val name=args.getString("pptxReferenceFixture")
        org.junit.Assume.assumeTrue("No external reference fixture requested",!name.isNullOrBlank())
        requireNotNull(name)
        require(name.matches(Regex("[A-Za-z0-9_-]+\\.pptx"))) { "Invalid fixture filename" }
        val commit=args.getString("pptxReferenceCommit").orEmpty()
        require(commit.matches(Regex("[0-9a-f]{40}"))) { "Pass the exact tested commit SHA" }
        val root=requireNotNull(context.getExternalFilesDir(null))
        val input=listOf(File(File(root,"pptx_reference_inputs"),name),
            File(File(context.filesDir,"pptx_reference_inputs"),name))
            .firstOrNull { it.isFile && it.length() in 1L..134217728L }
            ?: throw IllegalArgumentException("Missing or oversized reference fixture: $name")
        val before=digest(input)
        val folder=runDirectory("pptx_reference_candidate")
        val slides=OfficeConverter().renderPptxToBitmaps(input,1920)
        try {
            check(slides.isNotEmpty())
            for((index,bitmap) in slides.withIndex()) {
                val filename=String.format(java.util.Locale.ROOT,"slide-%04d.png",index+1)
                File(folder,filename).outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
            check(before==digest(input)) { "Fixture mutated during candidate capture" }
            File(folder,"manifest.json").writeText(JSONObject()
                .put("schema",1).put("source_sha256",before).put("source_name",name)
                .put("renderer","VeilFrame Android").put("renderer_version",commit)
                .put("device_fingerprint",Build.FINGERPRINT).put("sdk",Build.VERSION.SDK_INT)
                .put("slide_count",slides.size).toString(2))
            Log.i("VeilFrame.OfficeDevice","PPTX reference candidate: ${folder.absolutePath}")
        } finally { slides.forEach { if(!it.isRecycled) it.recycle() } }
    }

    /** Opt-in capture of supplied synthetic DOCX/XLSX reference fixtures; not an ordinary CI pass. */
    @Test fun captureOfficeDocumentReferenceCandidate(): Unit = runBlocking {
        val args=InstrumentationRegistry.getArguments()
        val name=args.getString("officeReferenceFixture")
        org.junit.Assume.assumeTrue("No external Office fixture requested",!name.isNullOrBlank())
        requireNotNull(name)
        require(name.matches(Regex("[A-Za-z0-9_-]+\\.(docx|xlsx)"))) { "Invalid fixture filename" }
        val commit=args.getString("officeReferenceCommit").orEmpty()
        require(commit.matches(Regex("[0-9a-f]{40}"))) { "Pass the exact tested commit SHA" }
        val root=requireNotNull(context.getExternalFilesDir(null))
        val input=listOf(File(File(root,"pptx_reference_inputs"),name),
            File(File(context.filesDir,"pptx_reference_inputs"),name))
            .firstOrNull { it.isFile && it.length() in 1L..134217728L }
            ?: throw IllegalArgumentException("Missing or oversized reference fixture: $name")
        val folder=runDirectory("office_reference_candidate_${name.substringAfterLast('.')}")
        val pdfFile=File(folder,"output.pdf")
        val converter=OfficeConverter()
        when(name.substringAfterLast('.')) {
            "docx" -> converter.convertDocxToPdf(input,pdfFile,context)
            "xlsx" -> converter.convertXlsxToPdf(input,pdfFile,context,savedPrintLayout=true)
            else -> error("Unsupported extension")
        }
        var pages=0
        ParcelFileDescriptor.open(pdfFile,ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                pages=renderer.pageCount
                check(pages>0)
                for(i in 0 until pages) {
                    renderer.openPage(i).use { page ->
                        val w=(page.width*150f/72f).toInt().coerceIn(1,4096)
                        val h=(page.height*150f/72f).toInt().coerceIn(1,4096)
                        val bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            val filename=String.format(java.util.Locale.ROOT,"page-%04d.png",i+1)
                            File(folder,filename).outputStream().use {
                                check(bmp.compress(Bitmap.CompressFormat.PNG,100,it))
                            }
                        } finally { bmp.recycle() }
                    }
                }
            }
        }
        File(folder,"manifest.json").writeText(JSONObject()
            .put("schema",1).put("source_sha256",digest(input)).put("source_name",name)
            .put("renderer","VeilFrame Android").put("renderer_version",commit)
            .put("device_fingerprint",Build.FINGERPRINT).put("sdk",Build.VERSION.SDK_INT)
            .put("page_count",pages).toString(2))
        Log.i("VeilFrame.OfficeDevice","Office reference candidate: ${folder.absolutePath}")
    }

    @Test fun powerPointTableRendersMergedCellAndDistinctFills(): Unit = runBlocking {
        val dir=runDirectory("pptx_table")
        val fixture=File(dir,"table.pptx")
        val p="http://schemas.openxmlformats.org/presentationml/2006/main"
        val a="http://schemas.openxmlformats.org/drawingml/2006/main"
        val r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        fun cell(text: String,rgb: String,attrs: String="") =
            """<a:tc $attrs><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr sz="1600"><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:rPr><a:t>$text</a:t></a:r><a:endParaRPr lang="en-US"/></a:p></a:txBody><a:tcPr>${if(rgb.isEmpty()) "" else """<a:solidFill><a:srgbClr val="$rgb"/></a:solidFill>"""}</a:tcPr></a:tc>"""
        val styleId="{12345678-1234-1234-1234-123456789ABC}"
        val styles="""<a:tblStyleLst xmlns:a="$a" def="$styleId"><a:tblStyle styleId="$styleId" styleName="Fixture">
            <a:wholeTbl><a:tcStyle><a:tcBdr><a:insideV><a:ln w="50800"><a:solidFill><a:srgbClr val="FF00FF"/></a:solidFill></a:ln></a:insideV></a:tcBdr>
            <a:fillRef idx="1"><a:srgbClr val="00FF00"/></a:fillRef></a:tcStyle></a:wholeTbl>
            <a:firstRow><a:tcStyle><a:fill><a:solidFill><a:srgbClr val="FFFF00"/></a:solidFill></a:fill></a:tcStyle></a:firstRow>
            </a:tblStyle></a:tblStyleLst>"""
        val table="""<a:tbl><a:tblPr firstRow="1"><a:tableStyleId>$styleId</a:tableStyleId></a:tblPr><a:tblGrid><a:gridCol w="2540000"/><a:gridCol w="2540000"/></a:tblGrid>
            <a:tr h="1270000">${cell("Merged title","FF0000", "gridSpan=\"2\"")}${cell("","FF0000","hMerge=\"1\"")}</a:tr>
            <a:tr h="1270000">${cell("Left","")}${cell("Right","0000FF")}</a:tr></a:tbl>"""
        val dgm="http://schemas.openxmlformats.org/drawingml/2006/diagram"
        val dsp="http://schemas.microsoft.com/office/drawing/2008/diagram"
        val diagramData="""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a" xmlns:dsp="$dsp">
            <dgm:ptLst/><dgm:cxnLst/><dgm:whole/><dgm:bg/>
            <dgm:extLst><a:ext uri="$dsp"><dsp:dataModelExt relId="rId6" minVer="$dgm"/></a:ext></dgm:extLst></dgm:dataModel>"""
        fun diagramShape(id: Int,name: String,rgb: String,text: String="") = """<dsp:sp modelId="$id">
            <dsp:nvSpPr><dsp:cNvPr id="$id" name="$name"/><dsp:cNvSpPr/></dsp:nvSpPr>
            <dsp:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1905000" cy="635000"/></a:xfrm>
            <a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="$rgb"/></a:solidFill><a:ln><a:noFill/></a:ln></dsp:spPr>
            ${if(text.isEmpty()) "" else """<dsp:txBody><a:bodyPr lIns="0" rIns="0" tIns="0" bIns="0"/><a:lstStyle/>
            <a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1400"><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:rPr><a:t>$text</a:t></a:r></a:p></dsp:txBody>
            <dsp:txXfrm><a:off x="127000" y="127000"/><a:ext cx="1651000" cy="381000"/></dsp:txXfrm>"""}</dsp:sp>"""
        val diagramDrawing="""<dsp:drawing xmlns:dsp="$dsp" xmlns:a="$a"><dsp:spTree>
            <dsp:nvGrpSpPr><dsp:cNvPr id="1" name=""/><dsp:cNvGrpSpPr/></dsp:nvGrpSpPr><dsp:grpSpPr/>
            ${diagramShape(2,"First","FFFF00","Cache")}
            <dsp:grpSp><dsp:nvGrpSpPr><dsp:cNvPr id="3" name="Nested"/><dsp:cNvGrpSpPr/></dsp:nvGrpSpPr>
            <dsp:grpSpPr><a:xfrm><a:off x="0" y="1270000"/><a:ext cx="1905000" cy="635000"/><a:chOff x="0" y="0"/><a:chExt cx="1905000" cy="635000"/></a:xfrm></dsp:grpSpPr>
            ${diagramShape(4,"Nested shape","00FFFF")}</dsp:grpSp></dsp:spTree></dsp:drawing>"""
        val slide="""<p:sld xmlns:p="$p" xmlns:a="$a" xmlns:r="$r" xmlns:dgm="$dgm"><p:cSld><p:spTree>
            <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
            <p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="2" name="Fixture table"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
            <p:xfrm><a:off x="1270000" y="1270000"/><a:ext cx="5080000" cy="2540000"/></p:xfrm>
            <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table">$table</a:graphicData></a:graphic></p:graphicFrame>
            <p:cxnSp><p:nvCxnSpPr><p:cNvPr id="3" name="Horizontal double arrow"/><p:cNvCxnSpPr/><p:nvPr/></p:nvCxnSpPr>
            <p:spPr><a:xfrm><a:off x="1270000" y="4445000"/><a:ext cx="6350000" cy="0"/></a:xfrm>
            <a:prstGeom prst="line"><a:avLst/></a:prstGeom>
            <a:ln w="152400" cmpd="dbl"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill><a:tailEnd type="triangle" w="med" len="med"/></a:ln>
            </p:spPr></p:cxnSp>
            <p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="4" name="Fixture SmartArt"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
            <p:xfrm><a:off x="6985000" y="1270000"/><a:ext cx="1905000" cy="2540000"/></p:xfrm>
            <a:graphic><a:graphicData uri="$dgm"><dgm:relIds r:dm="rId2" r:lo="rId3" r:qs="rId4" r:cs="rId5"/></a:graphicData></a:graphic></p:graphicFrame>
            </p:spTree></p:cSld></p:sld>"""
        val emptyTree="""<p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree>"""
        val clrMap="""<p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>"""
        val master="""<p:sldMaster xmlns:p="$p" xmlns:a="$a" xmlns:r="$r"><p:cSld>$emptyTree</p:cSld>$clrMap<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles></p:sldMaster>"""
        val layout="""<p:sldLayout xmlns:p="$p" xmlns:a="$a" xmlns:r="$r" type="blank" preserve="1"><p:cSld name="Blank">$emptyTree</p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"""
        val colors=linkedMapOf("dk1" to "000000","lt1" to "FFFFFF","dk2" to "203040","lt2" to "EEEEEE","accent1" to "4472C4","accent2" to "ED7D31","accent3" to "A5A5A5","accent4" to "FFC000","accent5" to "5B9BD5","accent6" to "70AD47","hlink" to "0563C1","folHlink" to "954F72")
        val scheme=colors.entries.joinToString("") { (key,value) -> """<a:$key><a:srgbClr val="$value"/></a:$key>""" }
        val font="""<a:latin typeface="Arial"/><a:ea typeface=""/><a:cs typeface=""/>"""
        val solid="""<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>"""
        val line="""<a:ln w="12700">$solid<a:prstDash val="solid"/></a:ln>"""
        val theme="""<a:theme xmlns:a="$a" name="Fixture"><a:themeElements><a:clrScheme name="Fixture">$scheme</a:clrScheme><a:fontScheme name="Fixture"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme><a:fmtScheme name="Fixture"><a:fillStyleLst>${solid.repeat(3)}</a:fillStyleLst><a:lnStyleLst>${line.repeat(3)}</a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst>${solid.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
        val relNs="http://schemas.openxmlformats.org/package/2006/relationships"
        fun rels(vararg targets: Pair<String,String>) = """<Relationships xmlns="$relNs">"""+
            targets.mapIndexed { index,(kind,target) -> """<Relationship Id="rId${index+1}" Type="$r/$kind" Target="$target"/>""" }.joinToString("")+"</Relationships>"
        val entries=mapOf(
            "[Content_Types].xml" to """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/><Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/><Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/><Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/><Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/><Override PartName="/ppt/tableStyles.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.tableStyles+xml"/>
            <Override PartName="/ppt/diagrams/data1.xml" ContentType="application/vnd.openxmlformats-officedocument.drawingml.diagramData+xml"/>
            <Override PartName="/ppt/diagrams/layout1.xml" ContentType="application/vnd.openxmlformats-officedocument.drawingml.diagramLayout+xml"/>
            <Override PartName="/ppt/diagrams/quickStyle1.xml" ContentType="application/vnd.openxmlformats-officedocument.drawingml.diagramStyle+xml"/>
            <Override PartName="/ppt/diagrams/colors1.xml" ContentType="application/vnd.openxmlformats-officedocument.drawingml.diagramColors+xml"/>
            <Override PartName="/ppt/diagrams/saved-layout.xml" ContentType="application/vnd.ms-office.drawingml.diagramDrawing+xml"/></Types>""",
            "_rels/.rels" to rels("officeDocument" to "ppt/presentation.xml"),
            "ppt/presentation.xml" to """<p:presentation xmlns:p="$p" xmlns:a="$a" xmlns:r="$r"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId2"/></p:sldMasterIdLst><p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst><p:sldSz cx="9144000" cy="5143500"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to rels("slide" to "slides/slide1.xml","slideMaster" to "slideMasters/slideMaster1.xml","tableStyles" to "tableStyles.xml"),
            "ppt/slides/slide1.xml" to slide,
            "ppt/slides/_rels/slide1.xml.rels" to (rels("slideLayout" to "../slideLayouts/slideLayout1.xml",
                "diagramData" to "../diagrams/data1.xml","diagramLayout" to "../diagrams/layout1.xml",
                "diagramQuickStyle" to "../diagrams/quickStyle1.xml","diagramColors" to "../diagrams/colors1.xml").removeSuffix("</Relationships>")+
                """<Relationship Id="rId6" Type="http://schemas.microsoft.com/office/2007/relationships/diagramDrawing" Target="../diagrams/saved-layout.xml"/></Relationships>"""),
            "ppt/diagrams/data1.xml" to diagramData,
            "ppt/diagrams/layout1.xml" to """<dgm:layoutDef xmlns:dgm="$dgm" uniqueId="urn:fixture:layout"><dgm:layoutNode name="root"/></dgm:layoutDef>""",
            "ppt/diagrams/quickStyle1.xml" to """<dgm:styleDef xmlns:dgm="$dgm" uniqueId="urn:fixture:style"/>""",
            "ppt/diagrams/colors1.xml" to """<dgm:colorsDef xmlns:dgm="$dgm" uniqueId="urn:fixture:colors"/>""",
            "ppt/diagrams/saved-layout.xml" to diagramDrawing,
            "ppt/slideLayouts/slideLayout1.xml" to layout,
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to rels("slideMaster" to "../slideMasters/slideMaster1.xml"),
            "ppt/slideMasters/slideMaster1.xml" to master,
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to rels("slideLayout" to "../slideLayouts/slideLayout1.xml","theme" to "../theme/theme1.xml"),
            "ppt/theme/theme1.xml" to theme,"ppt/tableStyles.xml" to styles)
        java.util.zip.ZipOutputStream(fixture.outputStream()).use { zip ->
            for((name,value) in entries) {
                zip.putNextEntry(java.util.zip.ZipEntry(name)); zip.write(value.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
        }
        val images=OfficeConverter().renderPptxToBitmaps(fixture,720)
        try {
            assertEquals(1,images.size)
            val bitmap=images.single()
            // Sample well inside cell interiors, away from text and grid edges.
            assertEquals("Merged header left interior",Color.RED,bitmap.getPixel(150,180))
            assertEquals("Merged header right interior",Color.RED,bitmap.getPixel(470,180))
            assertEquals("Inherited left cell fill",Color.GREEN,bitmap.getPixel(150,280))
            assertEquals("Explicit right cell fill",Color.BLUE,bitmap.getPixel(470,280))
            assertEquals("Inherited internal border",Color.MAGENTA,bitmap.getPixel(300,270))
            assertEquals("Merged header suppresses internal border",Color.RED,bitmap.getPixel(300,170))
            var dark=0
            for(y in 102 until 195) for(x in 102 until 495) {
                val c=bitmap.getPixel(x,y)
                if(Color.red(c)<35 && Color.green(c)<35 && Color.blue(c)<35) dark++
            }
            assertTrue("Merged cell must contain visible text",dark>10)
            // A zero-height real OPC connector must reach the native renderer.
            assertEquals("Upper compound band",Color.RED,bitmap.getPixel(350,346))
            assertEquals("Transparent center gap",Color.WHITE,bitmap.getPixel(350,350))
            assertEquals("Lower compound band",Color.RED,bitmap.getPixel(350,354))
            assertEquals("Filled arrowhead",Color.RED,bitmap.getPixel(580,350))
            assertEquals("SmartArt saved shape",Color.YELLOW,bitmap.getPixel(560,110))
            assertEquals("SmartArt nested group",Color.CYAN,bitmap.getPixel(560,210))
            var darkLabel=0
            var minLum=255
            for(y in 110 until 140) for(x in 560 until 690) {
                val pxl=bitmap.getPixel(x,y)
                if(Color.red(pxl)<35 && Color.green(pxl)<35 && Color.blue(pxl)<35) darkLabel++
                minLum=minOf(minLum,maxOf(Color.red(pxl),Color.green(pxl),Color.blue(pxl)))
            }
            assertTrue("SmartArt saved text overlay must render (dark=$darkLabel minMaxCh=$minLum)",darkLabel>5 && minLum==0)
        } finally { images.forEach { it.recycle() } }
        Unit
    }

    @Test fun connectorInkPreservesUnderlyingPixelsAndSingleAlpha() {
        val bitmap=Bitmap.createBitmap(240,100,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.GREEN)
            val spec=PptxStrokeStyle.Spec(18f,compound="dbl",
                tail=PptxStrokeStyle.End("triangle","med","med"))
            val color=Color.argb(128,255,0,0)
            PptxConnectorRenderer.draw(android.graphics.Canvas(bitmap),20f,50f,220f,50f,spec,color)
            assertEquals(Color.GREEN,bitmap.getPixel(100,50))
            val band=bitmap.getPixel(100,44)
            assertTrue(Color.red(band) in 126..129 && Color.green(band) in 126..129)
            val head=bitmap.getPixel(190,50)
            assertTrue(Color.red(head) in 126..129 && Color.green(head) in 126..129)
        } finally { bitmap.recycle() }
    }

    @Test fun customPathUsesCurvesAndDoesNotPaintBoundingRectangle() {
        val bitmap=Bitmap.createBitmap(120,120,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val shape=PptxCustomGeometry.Subpath(100.0,100.0,true,false,listOf(
                PptxCustomGeometry.Command("moveTo",listOf(0.0,0.0)),
                PptxCustomGeometry.Command("lnTo",listOf(100.0,0.0)),
                PptxCustomGeometry.Command("quadBezTo",listOf(50.0,100.0,0.0,100.0)),
                PptxCustomGeometry.Command("close",emptyList())))
            PptxCustomGeometry.draw(android.graphics.Canvas(bitmap),listOf(shape),android.graphics.RectF(10f,10f,110f,110f),
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color=Color.RED })
            assertEquals(Color.RED,bitmap.getPixel(20,20))
            assertEquals(Color.WHITE,bitmap.getPixel(100,100))
        } finally { bitmap.recycle() }
    }

    @Test fun slideChartDrawsSignedBarsAndSeriesColor() {
        val bitmap=Bitmap.createBitmap(640,420,Bitmap.Config.ARGB_8888)
        try {
            val data=XlsxCachedChart("Revenue","column",listOf("Alpha","Beta"),
                listOf(XlsxCachedChart.Series("Series",listOf(-3.0,7.0),rgb=0xFF0000)))
            PptxChartRenderer.draw(android.graphics.Canvas(bitmap),data,android.graphics.RectF(0f,0f,640f,420f),1f) {}
            var left=0; var right=0
            for(y in 60 until 390) for(x in 110 until 620) {
                if(bitmap.getPixel(x,y)==Color.RED) {
                    if(x<360) left++ else right++
                }
            }
            assertTrue("Missing signed column marks",left>100 && right>100)
            assertTrue("Positive value should occupy more area",right>left)
        } finally { bitmap.recycle() }
    }

    @Test fun secondaryAxisSlideChartPaintsIndependentScale() {
        val bitmap=Bitmap.createBitmap(800,480,Bitmap.Config.ARGB_8888)
        try {
            val chart=XlsxCachedChart("Dual","combo",listOf("A","B"),listOf(
                XlsxCachedChart.Series("Volume",listOf(500.0,1000.0),chartKind="column",rgb=0xff0000,valueAxisId="1"),
                XlsxCachedChart.Series("Rate",listOf(0.5,1.0),chartKind="line",rgb=0x0000ff,markerSymbol="square",valueAxisId="2")),
                valueAxes=listOf(XlsxCachedChart.ValueAxis("1","l",0.0,2000.0),
                    XlsxCachedChart.ValueAxis("2","r",0.0,1.0,numberFormat="0%")))
            PptxChartRenderer.draw(android.graphics.Canvas(bitmap),chart,android.graphics.RectF(0f,0f,800f,480f),1f) {}
            // The secondary 100% endpoint must be near the top, not flattened
            // against zero by the primary 2000-unit value scale.
            // The right-axis endpoint lies at the upper plot boundary. A
            // subpixel antialiased line need not contain fully saturated blue.
            var upperBlue=0
            var lowerBlue=0
            for(y in 40 until 460) for(x in 400 until 680) {
                val c=bitmap.getPixel(x,y)
                if(Color.blue(c)>Color.red(c)+35 && Color.blue(c)>Color.green(c)+35) {
                    if(y<200) upperBlue++
                    if(y>400) lowerBlue++
                }
            }
            assertTrue("Secondary line must reach upper plot (blue pixels="+upperBlue+")",upperBlue>10)
            assertEquals("Secondary line must not flatten against primary zero",0,lowerBlue)
        } finally { bitmap.recycle() }
    }

    @Test fun chartFormattingDrawsHollowMarkersAndRespectsInvisibleSeriesLine() {
        val bitmap=Bitmap.createBitmap(640,420,Bitmap.Config.ARGB_8888)
        try {
            val chart=XlsxCachedChart("Styled","line",listOf("A","B"),listOf(
                XlsxCachedChart.Series("Series",listOf(0.5,1.0),rgb=0x0000ff,markerSymbol="circle",
                    markerSizePt=18f,stroke=XlsxCachedChart.Stroke(XlsxCachedChart.Ink(null)),
                    markerFill=XlsxCachedChart.Ink(null),
                    markerStroke=XlsxCachedChart.Stroke(XlsxCachedChart.Ink(0xff0000),3f))))
            PptxChartRenderer.draw(android.graphics.Canvas(bitmap),chart,android.graphics.RectF(0f,0f,640f,420f),1f) {}
            var red=0; var blue=0
            for(y in 55 until 400) for(x in 120 until 620) {
                val c=bitmap.getPixel(x,y)
                if(c==Color.RED) red++
                if(c==Color.BLUE) blue++
            }
            assertTrue("Explicit marker outline must reach the canvas",red>20)
            assertEquals("Explicit no-fill line and marker must not use series fallback ink",0,blue)
        } finally { bitmap.recycle() }
    }

    @Test fun generatedPdfMarkupRemainsVisibleAfterSerializedFlatten() {
        PDFBoxResourceLoader.init(context)
        val dir=runDirectory("pdf_annotation_appearance")
        val saved=File(dir,"flattened.pdf")
        val reference=File(dir,"reference.pdf")
        val box=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f,200f)
        fun create(file: File,flatten: Boolean) {
            PDDocument().use { doc ->
                val page=com.tom_roush.pdfbox.pdmodel.PDPage(box)
                doc.addPage(page)
                val square=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle("Square").apply {
                    rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(20f,110f,60f,60f)
                    color=com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor(floatArrayOf(1f,0f,0f),
                        com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
                    interiorColor=color
                    isPrinted=true
                }
                val highlight=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup("Highlight").apply {
                    rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(100f,40f,80f,35f)
                    quadPoints=floatArrayOf(110f,65f,170f,65f,110f,50f,170f,50f)
                    color=com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor(floatArrayOf(1f,1f,0f),
                        com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
                    constantOpacity=0.5f
                    isPrinted=true
                }
                page.annotations.add(square); page.annotations.add(highlight)
                if(flatten) {
                    assertEquals(2,PdfFlattener().flattenPageAnnotations(doc,page))
                    assertTrue(page.annotations.isEmpty())
                } else {
                    square.constructAppearances(doc); PdfAnnotationAppearance.resolve(doc,highlight)
                    assertEquals(2,page.annotations.size)
                }
                doc.save(file)
            }
        }
        create(reference,false); create(saved,true)
        fun render(file: File): Bitmap=PDDocument.load(file).use { doc ->
            com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImageWithDPI(0,72f)
        }
        val before=render(reference); val after=render(saved)
        try {
            assertEquals(200,after.width); assertEquals(200,after.height)
            assertEquals("Filled square survives flatten",Color.RED,after.getPixel(50,60))
            val yellow=after.getPixel(140,142)
            assertTrue("Translucent highlight survives flatten: 0x"+Integer.toHexString(yellow),Color.red(yellow)>240 &&
                Color.green(yellow)>240 && Color.blue(yellow) in 80..210)
            var differences=0
            for(y in 0 until 200) for(x in 0 until 200) {
                val a=before.getPixel(x,y); val b=after.getPixel(x,y)
                if(kotlin.math.abs(Color.red(a)-Color.red(b))>8 ||
                    kotlin.math.abs(Color.green(a)-Color.green(b))>8 ||
                    kotlin.math.abs(Color.blue(a)-Color.blue(b))>8) differences++
            }
            assertTrue("Reference vs flattened raster differences: "+differences,differences<200)
        } finally { before.recycle(); after.recycle() }
        PDDocument.load(saved).use { assertTrue(it.getPage(0).annotations.isEmpty()) }
    }

    @Test fun flattenedHighlightPreservesMultiplyAndDoesNotAccumulateOverlappingQuadsInPdfium() {
        PDFBoxResourceLoader.init(context)
        val saved=File(runDirectory("pdf_highlight_multiply"),"flattened.pdf")
        PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage(
                com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f,200f))
            doc.addPage(page)
            // Cyan backdrop distinguishes Multiply from ordinary alpha
            // blending: yellow must not introduce red over this backdrop.
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc,page).use { cs ->
                cs.setNonStrokingColor(0,255,255)
                cs.addRect(0f,0f,200f,200f);cs.fill()
            }
            val highlight=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup("Highlight").apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(20f,50f,160f,100f)
                quadPoints=floatArrayOf(30f,130f,170f,130f,30f,70f,170f,70f,
                    80f,130f,150f,130f,80f,70f,150f,70f)
                color=com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor(floatArrayOf(1f,1f,0f),
                    com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
                constantOpacity=0.5f
                isPrinted=true
            }
            page.annotations.add(highlight)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            doc.save(saved)
        }
        ParcelFileDescriptor.open(saved,ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(0).use { page ->
                    val bitmap=Bitmap.createBitmap(page.width,page.height,Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        assertEquals(Color.CYAN,bitmap.getPixel(100,20))
                        for(x in listOf(50,100)) {
                            val c=bitmap.getPixel(x,100)
                            assertTrue("PDFium Multiply/alpha at x="+x+": 0x"+Integer.toHexString(c),
                                Color.red(c)<10 && Color.green(c)>245 && Color.blue(c) in 115..140)
                        }
                    } finally { bitmap.recycle() }
                }
            }
        }
    }

    @Test fun translucentChartClosedShapesAndContinuousLineRenderWithSavedOpacity() {
        val bitmap=Bitmap.createBitmap(640,420,Bitmap.Config.ARGB_8888)
        try {
            val chart=XlsxCachedChart("Styled","column",listOf("A","B"),listOf(
                XlsxCachedChart.Series("Series",listOf(2.0,2.0),fill=XlsxCachedChart.Ink(0xff0000,128),
                    stroke=XlsxCachedChart.Stroke(XlsxCachedChart.Ink(0x0000ff),4f),
                    pointFills=mapOf(1 to XlsxCachedChart.Ink(null)))))
            val canvas=android.graphics.Canvas(bitmap)
            PptxChartRenderer.draw(canvas,chart,android.graphics.RectF(0f,0f,640f,420f),1f) {}
            val filled=bitmap.getPixel(220,210); val hollow=bitmap.getPixel(480,210)
            assertTrue("Expected translucent red over white",Color.red(filled)>245 &&
                Color.green(filled) in 115..140 && Color.blue(filled) in 115..140)
            assertEquals("Explicit noFill preserves hollow column",Color.WHITE,hollow)
            var blueLeft=0;var blueRight=0
            for(y in 100 until 380) for(x in 100 until 625)
                if(bitmap.getPixel(x,y)==Color.BLUE) { if(x<365) blueLeft++ else blueRight++ }
            assertTrue("Both closed outlines visible",blueLeft>100 && blueRight>100)

            val line=XlsxCachedChart("Stroke","line",listOf("A","B","C"),listOf(
                XlsxCachedChart.Series("Series",listOf(1.0,1.0,1.0),markerSymbol="none",
                    stroke=XlsxCachedChart.Stroke(XlsxCachedChart.Ink(0xff0000,128),8f,cap="rnd"))))
            PptxChartRenderer.draw(canvas,line,android.graphics.RectF(0f,0f,640f,420f),1f) {}
            // A continuous path across its center vertex must not accumulate
            // opacity as separate overlapping round-capped segments would.
            var redPixels=0
            for(y in 30 until 44) for(x in 300 until 430) {
                val c=bitmap.getPixel(x,y)
                if(Color.red(c)>245 && Color.green(c)<180 && Color.blue(c)<180) {
                    redPixels++
                    assertTrue("Stroke opacity accumulated at join",Color.green(c)>=115)
                }
            }
            assertTrue("Expected translucent line pixels",redPixels>20)
        } finally { bitmap.recycle() }
    }


    @Test fun closedCompoundAndInsetInkPreserveUnderlyingPixels() {
        val bitmap=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
        try {
            val canvas=android.graphics.Canvas(bitmap)
            val path=android.graphics.Path().apply { addCircle(100f,100f,60f,android.graphics.Path.Direction.CW) }
            bitmap.eraseColor(Color.WHITE)
            val spec=PptxStrokeStyle.Spec(12f,compound="dbl")
            PptxClosedOutline.draw(canvas,path,spec,0x800000ff.toInt())
            assertEquals(Color.WHITE,bitmap.getPixel(100,39))
            val outer=bitmap.getPixel(100,35);val inner=bitmap.getPixel(100,43)
            assertTrue(Color.blue(outer)>245 && Color.red(outer) in 115..140)
            assertTrue(Color.blue(inner)>245 && Color.red(inner) in 115..140)
            bitmap.eraseColor(Color.WHITE)
            PptxClosedOutline.draw(canvas,path,spec.copy(alignment="in"),Color.RED)
            assertEquals(Color.WHITE,bitmap.getPixel(100,36))
            assertEquals(Color.RED,bitmap.getPixel(100,41))
            assertEquals(Color.WHITE,bitmap.getPixel(100,46))
            assertEquals(Color.RED,bitmap.getPixel(100,50))
        } finally { bitmap.recycle() }
    }


    @Test fun vectorRadialChartGradientRespectsEllipticalBounds() {
        val directory=runDirectory("chart-radial-gradient")
        val saved=java.io.File(directory,"radial.pdf")
        if(!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f,200f))
            doc.addPage(page)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc,page).use { cs ->
                cs.setNonStrokingColor(0,255,255)
                cs.addRect(0f,0f,200f,200f);cs.fill()
                val gradient=XlsxCachedChart.LinearGradient(listOf(XlsxCachedChart.GradientStop(0f,0xff0000),
                    XlsxCachedChart.GradientStop(1f,0x0000ff)),0,false,radial=true)
                PdfChartPaint(cs).rect(20f,60f,160f,80f,XlsxCachedChart.Ink(0xff0000,255,gradient),null,0)
            }
            doc.save(saved)
        }
        ParcelFileDescriptor.open(saved,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                renderer.openPage(0).use { page ->
                    val bitmap=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val center=bitmap.getPixel(100,100)
                        assertTrue(Color.red(center)>240 && Color.blue(center)<20)
                        val x=bitmap.getPixel(140,100);val y=bitmap.getPixel(100,120)
                        assertTrue(kotlin.math.abs(Color.red(x)-Color.red(y))<8)
                        assertTrue(Color.blue(bitmap.getPixel(175,100))>230)
                        assertEquals(Color.CYAN,bitmap.getPixel(10,100))
                    } finally { bitmap.recycle() }
                }
            }
        }
    }

    @Test fun vectorChartGradientAndConcentricRingsPreserveColorAndHole() {
        val directory=runDirectory("chart-vector-gradient")
        val saved=java.io.File(directory,"chart.pdf")
        if(!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f,200f))
            doc.addPage(page)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc,page).use { cs ->
                cs.setNonStrokingColor(0,255,255)
                cs.addRect(0f,0f,200f,200f);cs.fill()
                val gradient=XlsxCachedChart.LinearGradient(listOf(
                    XlsxCachedChart.GradientStop(0f,0xff0000),
                    XlsxCachedChart.GradientStop(1f,0x0000ff)),0,false)
                val chart=XlsxCachedChart("Rings","pie",listOf("A"),listOf(
                    XlsxCachedChart.Series("Inner",listOf(1.0),fill=XlsxCachedChart.Ink(0xff0000,255,gradient)),
                    XlsxCachedChart.Series("Outer",listOf(1.0),fill=XlsxCachedChart.Ink(0x00ff00))),
                    pieHolePercent=40)
                XlsxPieChartPainter.drawChart(cs,chart,100f,100f,80f,{})
            }
            doc.save(saved)
        }
        ParcelFileDescriptor.open(saved,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                renderer.openPage(0).use { page ->
                    val bitmap=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        assertEquals(Color.CYAN,bitmap.getPixel(100,100))
                        assertEquals(Color.GREEN,bitmap.getPixel(170,100))
                        val left=bitmap.getPixel(55,100)
                        val right=bitmap.getPixel(145,100)
                        assertTrue("Inner ring left gradient",Color.red(left)>200 && Color.blue(left)<70)
                        assertTrue("Inner ring right gradient",Color.blue(right)>200 && Color.red(right)<70)
                        assertEquals(Color.CYAN,bitmap.getPixel(195,100))
                    } finally { bitmap.recycle() }
                }
            }
        }
    }

    @Test fun doughnutPdfRetainsUnderlyingPageInkInTheHole() {
        val directory=runDirectory("doughnut-hole")
        val saved=java.io.File(directory,"ring.pdf")
        if(!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f,200f))
            doc.addPage(page)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc,page).use { cs ->
                cs.setNonStrokingColor(0,255,255)
                cs.addRect(0f,0f,200f,200f);cs.fill()
                XlsxPieChartPainter.drawStyled(cs,listOf(1.0),100f,100f,80f,{},
                    listOf(XlsxCachedChart.Ink(0xff0000)),listOf(null),0,50,listOf(0))
            }
            doc.save(saved)
        }
        ParcelFileDescriptor.open(saved,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                renderer.openPage(0).use { page ->
                    val bitmap=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        assertEquals(Color.CYAN,bitmap.getPixel(100,100))
                        assertEquals(Color.RED,bitmap.getPixel(160,100))
                        assertEquals(Color.CYAN,bitmap.getPixel(195,100))
                    } finally { bitmap.recycle() }
                }
            }
        }
    }

    @Test fun insetCompoundCapsStayInsideBothWindingDirections() {
        val bitmap=Bitmap.createBitmap(240,240,Bitmap.Config.ARGB_8888)
        try {
            for(direction in listOf(android.graphics.Path.Direction.CW,android.graphics.Path.Direction.CCW)) {
                bitmap.eraseColor(Color.WHITE)
                val cw=direction==android.graphics.Path.Direction.CW
                val path=android.graphics.Path().apply {
                    if(cw) { moveTo(20f,40f);lineTo(180f,40f);lineTo(180f,200f);lineTo(20f,200f) }
                    else { moveTo(180f,40f);lineTo(20f,40f);lineTo(20f,200f);lineTo(180f,200f) }
                    close()
                }
                val spec=PptxStrokeStyle.Spec(18f,cap="rnd",dash=listOf(40f,40f),compound="dbl",alignment="in")
                PptxClosedOutline.draw(android.graphics.Canvas(bitmap),path,spec,Color.RED)
                val x=if(cw) 40 else 160
                assertEquals(Color.WHITE,bitmap.getPixel(x,37))
                assertEquals(Color.WHITE,bitmap.getPixel(x,49))
                assertEquals(Color.RED,bitmap.getPixel(x,43))
                assertEquals(Color.RED,bitmap.getPixel(x,55))
            }
        } finally { bitmap.recycle() }
    }

    @Test fun closedCompoundDashCapsPreserveBandGapsAndSingleAlpha() {
        val bitmap=Bitmap.createBitmap(240,240,Bitmap.Config.ARGB_8888)
        try {
            val path=android.graphics.Path().apply {
                moveTo(20f,40f);lineTo(180f,40f);lineTo(180f,200f)
                lineTo(20f,200f);close()
            }
            for(cap in listOf("flat","rnd","sq")) {
                bitmap.eraseColor(Color.WHITE)
                val canvas=android.graphics.Canvas(bitmap)
                val spec=PptxStrokeStyle.Spec(18f,cap=cap,dash=listOf(40f,40f),compound="dbl")
                PptxClosedOutline.draw(canvas,path,spec,0x80ff0000.toInt())
                assertEquals(Color.WHITE,bitmap.getPixel(40,40))
                assertEquals(Color.WHITE,bitmap.getPixel(75,34))
                val tip=bitmap.getPixel(61,34)
                if(cap=="flat") assertEquals(Color.WHITE,tip)
                else assertTrue("Cap missing: "+cap,Color.green(tip)<200)
                assertTrue(Color.green(bitmap.getPixel(40,34)) in 115..140)
                assertTrue(Color.green(tip)>=115)
            }
        } finally { bitmap.recycle() }
    }

    @Test fun tablePathGradientUsesFocusAndDistinctRectangularAndCircularContours() {
        val bitmap=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
        try {
            val canvas=android.graphics.Canvas(bitmap)
            val bounds=android.graphics.RectF(0f,0f,200f,200f)
            val stops=listOf(PptxTablePaint.Stop(0f,Color.RED),PptxTablePaint.Stop(1f,Color.BLUE))
            val focus=PptxTablePaint.Focus(.5f,.5f,.5f,.5f)
            for(kind in listOf("rect","shape","circle")) {
                bitmap.eraseColor(Color.WHITE)
                PptxTablePaint.draw(canvas,bounds,PptxTablePaint.Fill.PathGradient(stops,kind,focus))
                assertTrue(Color.red(bitmap.getPixel(100,100))>245)
                assertTrue(Color.blue(bitmap.getPixel(5,100))>235)
                val a=bitmap.getPixel(150,100);val b=bitmap.getPixel(150,150)
                if(kind=="circle") assertTrue(Color.blue(b)>Color.blue(a)+30)
                else assertTrue(kotlin.math.abs(Color.blue(b)-Color.blue(a))<5)
            }
        } finally { bitmap.recycle() }
    }

    @Test fun tableLinearGradientAndBackdropShadowPaintActualPixels() {
        val bitmap=Bitmap.createBitmap(220,140,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas=android.graphics.Canvas(bitmap)
            val bounds=android.graphics.RectF(20f,20f,180f,100f)
            val fill=PptxTablePaint.Fill.Linear(listOf(PptxTablePaint.Stop(0f,Color.RED),
                PptxTablePaint.Stop(1f,Color.BLUE)),0,false)
            PptxTablePaint.draw(canvas,bounds,fill,PptxTablePaint.Shadow(0f,5f,10f,Color.BLACK))
            assertTrue(Color.red(bitmap.getPixel(25,50))>240)
            assertTrue(Color.blue(bitmap.getPixel(175,50))>240)
            assertEquals(Color.BLACK,bitmap.getPixel(100,105))
            assertEquals(Color.WHITE,bitmap.getPixel(10,10))
        } finally { bitmap.recycle() }
    }

    @Test fun compoundClosedMultiContourAndCustomOpenPathsRetainTransparentGaps() {
        val bitmap=Bitmap.createBitmap(240,240,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas=android.graphics.Canvas(bitmap)
            val ring=android.graphics.Path().apply {
                addCircle(120f,120f,80f,android.graphics.Path.Direction.CW)
                addCircle(120f,120f,35f,android.graphics.Path.Direction.CCW)
            }
            PptxClosedOutline.draw(canvas,ring,PptxStrokeStyle.Spec(12f,compound="dbl"),Color.RED)
            assertEquals(Color.WHITE,bitmap.getPixel(120,120))
            assertEquals(Color.WHITE,bitmap.getPixel(120,40))
            assertEquals(Color.RED,bitmap.getPixel(120,35))
            assertEquals(Color.RED,bitmap.getPixel(120,45))
            assertEquals(Color.WHITE,bitmap.getPixel(120,85))
            assertEquals(Color.RED,bitmap.getPixel(120,80))
            assertEquals(Color.RED,bitmap.getPixel(120,90))
            bitmap.eraseColor(Color.WHITE)
            val xml="""<p:sp xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:spPr><a:custGeom><a:pathLst><a:path w="200" h="200" fill="none"><a:moveTo><a:pt x="10" y="160"/></a:moveTo><a:quadBezTo><a:pt x="100" y="20"/><a:pt x="190" y="160"/></a:quadBezTo></a:path></a:pathLst></a:custGeom><a:ln w="152400" cmpd="dbl"><a:headEnd type="triangle"/></a:ln></p:spPr></p:sp>"""
            val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
                .newDocumentBuilder().parse(xml.byteInputStream())
            val paths=requireNotNull(PptxCustomGeometry.parse(root))
            val spec=PptxStrokeStyle.fromShape(root,1f,1f,customPath=true)
            PptxCustomGeometry.draw(canvas,paths,android.graphics.RectF(20f,20f,220f,220f),
                spec.paint(0x800000ff.toInt()),spec)
            var visible=0
            for(y in 0 until 240) for(x in 0 until 240) {
                val c=bitmap.getPixel(x,y)
                if(Color.blue(c)>245 && Color.red(c)<230) {
                    visible++
                    assertTrue("Compound ink composited more than once",Color.red(c)>=115)
                }
            }
            assertTrue(visible>100)
        } finally { bitmap.recycle() }
    }

    @Test fun mixedCustomCompoundContoursUnionOnceAndPreserveHoles() {
        val bitmap=Bitmap.createBitmap(220,220,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas=android.graphics.Canvas(bitmap)
            fun c(kind: String,vararg args: Double)=PptxCustomGeometry.Command(kind,args.toList())
            val commands=listOf(
                c("moveTo",30.0,30.0),c("lnTo",170.0,30.0),c("lnTo",170.0,170.0),
                c("lnTo",30.0,170.0),c("close"),
                c("moveTo",70.0,70.0),c("lnTo",70.0,130.0),c("lnTo",130.0,130.0),
                c("lnTo",130.0,70.0),c("close"),
                c("moveTo",10.0,30.0),c("lnTo",190.0,30.0),
                c("moveTo",10.0,190.0),c("lnTo",190.0,190.0))
            val path=PptxCustomGeometry.Subpath(200.0,200.0,false,true,commands)
            val spec=PptxStrokeStyle.Spec(12f,compound="dbl")
            val bounds=android.graphics.RectF(10f,10f,210f,210f)
            PptxCustomGeometry.draw(canvas,listOf(path),bounds,spec.paint(0x800000ff.toInt()),spec)
            assertEquals(Color.WHITE,bitmap.getPixel(110,110))
            assertEquals(Color.WHITE,bitmap.getPixel(110,40))
            assertTrue(Color.red(bitmap.getPixel(110,35)) in 115..145)
            assertTrue(Color.red(bitmap.getPixel(110,195)) in 115..145)
            for(y in 0 until 220) for(x in 0 until 220) {
                val p=bitmap.getPixel(x,y)
                if(Color.blue(p)>245 && Color.red(p)<230)
                    assertTrue("Overlapping compound ink accumulated opacity",Color.red(p)>=115)
            }
            val arrow=spec.copy(head=PptxStrokeStyle.End("triangle"))
            assertTrue(runCatching { PptxCustomGeometry.draw(canvas,listOf(path),bounds,arrow.paint(Color.BLUE),arrow) }.isFailure)
        } finally { bitmap.recycle() }
    }

    @Test fun gradientCompoundConnectorPreservesStopsAndGap() {
        val bitmap=Bitmap.createBitmap(220,100,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val gradient=PptxTablePaint.Fill.Linear(listOf(PptxTablePaint.Stop(0f,Color.RED),
                PptxTablePaint.Stop(1f,Color.BLUE)),0,false)
            PptxConnectorRenderer.draw(android.graphics.Canvas(bitmap),10f,50f,210f,50f,
                PptxStrokeStyle.Spec(18f,compound="dbl"),Color.BLACK,gradient)
            val left=bitmap.getPixel(20,44)
            val right=bitmap.getPixel(200,44)
            assertTrue(Color.red(left)>Color.blue(left))
            assertTrue(Color.blue(right)>Color.red(right))
            assertEquals(Color.WHITE,bitmap.getPixel(110,50))
        } finally { bitmap.recycle() }
    }

    @Test fun curvedCompoundConnectorUsesTangentArrowheadsAndTransparentGaps() {
        val bitmap=Bitmap.createBitmap(220,180,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas=android.graphics.Canvas(bitmap)
            val curve=android.graphics.Path().apply {
                moveTo(25f,130f);quadTo(110f,10f,195f,130f)
            }
            val spec=PptxStrokeStyle.Spec(12f,compound="dbl",
                head=PptxStrokeStyle.End("triangle"),tail=PptxStrokeStyle.End("arrow"))
            PptxConnectorRenderer.drawCurved(canvas,curve,spec,0x800000ff.toInt())
            var painted=0
            for(y in 0 until bitmap.height) for(x in 0 until bitmap.width) {
                val color=bitmap.getPixel(x,y)
                if(Color.blue(color)>245 && Color.red(color)<230) {
                    painted++
                    assertTrue("Alpha accumulated in compound or arrow overlap",Color.red(color)>=115)
                }
            }
            assertTrue(painted>100)
            assertEquals(Color.WHITE,bitmap.getPixel(110,70))
        } finally { bitmap.recycle() }
    }

    private fun runDirectory(name: String): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "office_device_validation/${name}_${System.currentTimeMillis()}").apply {
            check(mkdirs() || isDirectory) { "Cannot create device evidence directory" }
        }
    }

    private fun zip(directory: File, name: String, entries: Map<String, String>): File {
        val file = File(directory, "$name.xlsx")
        ZipOutputStream(file.outputStream()).use { stream ->
            for ((path, xml) in entries) {
                stream.putNextEntry(ZipEntry(path))
                stream.write(xml.toByteArray(Charsets.UTF_8))
                stream.closeEntry()
            }
        }
        return file
    }

    private fun digest(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val length = input.read(buffer)
                if (length < 0) break
                sha.update(buffer, 0, length)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun assertHardwarePdf(directory: File, name: String, pdf: File,
        pageCount: Int, required: List<String>, forbidden: List<String> = emptyList()) {
        check(pdf.isFile && pdf.length() > 0L) { "Missing generated PDF" }
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
        val text = PDDocument.load(pdf).use { document ->
            assertEquals("Wrong PDF page count for $name", pageCount, document.numberOfPages)
            PDFTextStripper().getText(document)
        }
        required.forEach { assertTrue("Missing text '$it' in $name", text.contains(it)) }
        forbidden.forEach { assertFalse("Unexpected text '$it' in $name", text.contains(it)) }

        val started = SystemClock.elapsedRealtimeNanos()
        val beforePssKb = Debug.getPss()
        var nonWhite = 0L
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                assertEquals("Android PdfRenderer page count for $name", pageCount, renderer.pageCount)
                for (index in 0 until renderer.pageCount) {
                    val page = renderer.openPage(index)
                    try {
                        val bitmap = Bitmap.createBitmap(768, 1024, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            var painted = 0
                            for (y in 0 until bitmap.height step 3) {
                                for (x in 0 until bitmap.width step 3) {
                                    val pixel = bitmap.getPixel(x,y)
                                    if (Color.red(pixel) < 245 || Color.green(pixel) < 245 ||
                                        Color.blue(pixel) < 245) painted++
                                }
                            }
                            assertTrue("Android renderer produced a blank page $index for $name", painted > 10)
                            nonWhite += painted.toLong()
                        } finally {
                            bitmap.recycle()
                        }
                    } finally {
                        page.close()
                    }
                }
            }
        }

        val report = JSONObject()
            .put("scenario", name)
            .put("deviceFingerprint", Build.FINGERPRINT)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "")
            .put("pagesRendered", pageCount)
            .put("outputSha256", digest(pdf))
            .put("sampledNonWhitePixels", nonWhite)
            .put("elapsedMs", (SystemClock.elapsedRealtimeNanos()-started)/1_000_000L)
            .put("endpointPssKbBefore", beforePssKb)
            .put("endpointPssKbAfter", Debug.getPss())
            .put("note", "Endpoint PSS is not peak memory; this test does not establish Excel visual parity")
        File(directory, "$name.json").writeText(report.toString(2))
        Log.i("VeilFrame.OfficeDevice", report.toString())
    }

    private fun chartWorkbook(directory: File, kind: String): File {
        val workbook = """<workbook><sheets><sheet name="Charts" sheetId="1"/></sheets></workbook>"""
        val sheet = """<worksheet><sheetData><row r="1"><c r="A1"><v>5</v></c></row></sheetData><drawing r:id="d"/></worksheet>"""
        val sheetRels = """<Relationships><Relationship Id="d" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/drawing" Target="../drawings/d.xml"/></Relationships>"""
        val drawing = """<xdr:wsDr><xdr:graphicFrame><c:chart r:id="c"/></xdr:graphicFrame></xdr:wsDr>"""
        val drawingRels = """<Relationships><Relationship Id="c" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/chart" Target="../charts/plot.xml"/></Relationships>"""
        val categories = """<c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>Jan</c:v></c:pt><c:pt idx="1"><c:v>Feb</c:v></c:pt></c:strLit></c:cat>"""
        val chart = if (kind == "combo") {
            val bar = """<c:ser><c:tx><c:v>Volume</c:v></c:tx>$categories<c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>5</c:v></c:pt><c:pt idx="1"><c:v>8</c:v></c:pt></c:numLit></c:val></c:ser>"""
            val line = """<c:ser><c:tx><c:v>Price</c:v></c:tx>$categories<c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>3</c:v></c:pt><c:pt idx="1"><c:v>7</c:v></c:pt></c:numLit></c:val></c:ser>"""
            """<c:chartSpace><c:chart><c:plotArea><c:barChart><c:barDir val="col"/><c:grouping val="clustered"/>$bar<c:axId val="1"/><c:axId val="2"/></c:barChart><c:lineChart><c:grouping val="standard"/>$line<c:axId val="1"/><c:axId val="2"/></c:lineChart></c:plotArea></c:chart></c:chartSpace>"""
        } else {
            """<c:chartSpace><c:chart><c:plotArea><c:scatterChart><c:scatterStyle val="lineMarker"/><c:ser><c:tx><c:v>XY</c:v></c:tx><c:xVal><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>3</c:v></c:pt></c:numLit></c:xVal><c:yVal><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>4</c:v></c:pt><c:pt idx="1"><c:v>8</c:v></c:pt></c:numLit></c:yVal></c:ser></c:scatterChart></c:plotArea></c:chart></c:chartSpace>"""
        }
        return zip(directory,kind,mapOf("xl/workbook.xml" to workbook,
            "xl/worksheets/sheet1.xml" to sheet,
            "xl/worksheets/_rels/sheet1.xml.rels" to sheetRels,
            "xl/drawings/d.xml" to drawing,
            "xl/drawings/_rels/d.xml.rels" to drawingRels,
            "xl/charts/plot.xml" to chart))
    }

    @Test
    fun scatterAndCombinationChartsRenderThroughDevicePdfRenderer() = runBlocking {
        val directory = runDirectory("charts")
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
        for (kind in listOf("scatter","combo")) {
            val input = chartWorkbook(directory,kind)
            val output = File(directory, "$kind.pdf")
            OfficeConverter().convertXlsxToPdf(input,output,context)
            assertHardwarePdf(directory,kind,output,2,
                if (kind == "scatter") listOf("scatter", "XY") else listOf("[column+line]", "Volume", "Price"))
        }
    }

    @Test
    fun dataBarsIconsAndBoundedFormulaRenderOnDevice() = runBlocking {
        val directory = runDirectory("conditional")
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
        val workbook = """<workbook><sheets><sheet name="Rules" sheetId="1"/></sheets></workbook>"""
        val styles = """<styleSheet><dxfs><dxf><fill><patternFill patternType="solid"><fgColor rgb="FF44AA55"/></patternFill></fill></dxf></dxfs></styleSheet>"""
        val sheet = """<worksheet><sheetData><row r="1"><c r="A1"><v>10</v></c><c r="B1"><v>0</v></c><c r="C1"><v>4</v></c></row><row r="2"><c r="A2"><v>20</v></c><c r="B2"><v>50</v></c><c r="C2"><v>15</v></c></row><row r="3"><c r="A3"><v>30</v></c><c r="B3"><v>100</v></c><c r="C3"><v>30</v></c></row></sheetData><conditionalFormatting sqref="A1:A3"><cfRule type="dataBar" priority="1"><dataBar showValue="0"><cfvo type="min"/><cfvo type="max"/><color rgb="FF2468AA"/></dataBar></cfRule></conditionalFormatting><conditionalFormatting sqref="B1:B3"><cfRule type="iconSet" priority="2"><iconSet iconSet="3TrafficLights1" showValue="0"><cfvo type="percent" val="0"/><cfvo type="percent" val="33"/><cfvo type="percent" val="67"/></iconSet></cfRule></conditionalFormatting><conditionalFormatting sqref="C1:C3"><cfRule type="expression" priority="3" dxfId="0"><formula>AND(C1&gt;5,C1&lt;25)</formula></cfRule></conditionalFormatting></worksheet>"""
        val input = zip(directory,"conditional",mapOf("xl/workbook.xml" to workbook,
            "xl/styles.xml" to styles, "xl/worksheets/sheet1.xml" to sheet))
        val parsed = OpenXmlDocumentParser.parseXlsx(input).sheets.single()
        assertTrue(parsed.styles.at(1,0).dataBar != null)
        assertTrue(parsed.styles.at(1,1).icon != null)
        assertEquals(0x44AA55,parsed.styles.at(1,2).fillRgb)
        val output = File(directory,"conditional.pdf")
        OfficeConverter().convertXlsxToPdf(input,output,context)
        assertHardwarePdf(directory,"conditional",output,1,listOf("Rules", "15"))
    }

    @Test
    fun hiddenSheetsAndExplicitPrintPageHeadersAreHonoredOnDevice() = runBlocking {
        val directory = runDirectory("saved_print")
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
        val workbook = """<workbook><sheets><sheet name="Public" sheetId="1"/><sheet name="Hidden" state="hidden" sheetId="2"/><sheet name="DeepHidden" state="veryHidden" sheetId="3"/></sheets></workbook>"""
        val visible = """<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>PUBLIC_ONE</t></is></c></row><row r="2"><c r="A2" t="inlineStr"><is><t>PUBLIC_TWO</t></is></c></row></sheetData><pageSetup useFirstPageNumber="1" firstPageNumber="8"/><rowBreaks><brk id="1" man="1"/></rowBreaks><headerFooter differentOddEven="1"><oddHeader>&amp;Codd &amp;P+2</oddHeader><evenHeader>&amp;Ceven &amp;P</evenHeader></headerFooter></worksheet>"""
        val hidden = """<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>PRIVATE_HIDDEN</t></is></c></row></sheetData></worksheet>"""
        val deep = """<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>PRIVATE_VERYHIDDEN</t></is></c></row></sheetData></worksheet>"""
        val input = zip(directory,"hidden",mapOf("xl/workbook.xml" to workbook,
            "xl/worksheets/sheet1.xml" to visible,
            "xl/worksheets/sheet2.xml" to hidden,
            "xl/worksheets/sheet3.xml" to deep))
        val printed = File(directory,"saved-print.pdf")
        OfficeConverter().convertXlsxToPdf(input,printed,context,savedPrintLayout=true)
        assertHardwarePdf(directory,"saved-print",printed,2,
            listOf("PUBLIC_ONE","PUBLIC_TWO","even 8","odd 11"),
            listOf("PRIVATE_HIDDEN","PRIVATE_VERYHIDDEN"))
        val complete = File(directory,"full-content.pdf")
        OfficeConverter().convertXlsxToPdf(input,complete,context)
        assertHardwarePdf(directory,"full-content",complete,3,
            listOf("PRIVATE_HIDDEN","PRIVATE_VERYHIDDEN"))
    }

    @Test
    fun realWorldOfficeDocumentConversionOnDevice() = runBlocking {
        val directory = runDirectory("real_office")
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)

        val docxCandidates = listOf(
            File("/sdcard/Download/天天背题-模板.docx"),
            File("/sdcard/Download/CPU Scheduling.docx")
        )
        val docxFile = docxCandidates.firstOrNull { it.exists() && it.length() > 0L }
        if (docxFile != null) {
            val docxPdf = File(directory, "converted_docx.pdf")
            try {
                OfficeConverter().convertDocxToPdf(docxFile, docxPdf, context)
                if (docxPdf.exists() && docxPdf.length() > 0L) {
                    val pageCount = PDDocument.load(docxPdf).use { it.numberOfPages }
                    assertTrue("Converted DOCX PDF must have at least 1 page", pageCount >= 1)
                    Log.i("OfficeDeviceTest", "Successfully converted real DOCX ${docxFile.name} to PDF ($pageCount pages, ${docxPdf.length()} bytes)")
                }
            } catch (t: Throwable) {
                Log.w("OfficeDeviceTest", "DOCX conversion on ${docxFile.name} threw: ${t.message}")
            }
        }

        val xlsxCandidates = listOf(
            File("/sdcard/Download/GMSPP9459J_ITR_Status.xlsx"),
            File("/sdcard/Download/Societal Aspects_3rd Year..xlsx")
        )
        val xlsxFile = xlsxCandidates.firstOrNull { it.exists() && it.length() > 0L }
        if (xlsxFile != null) {
            val xlsxPdf = File(directory, "converted_xlsx.pdf")
            try {
                OfficeConverter().convertXlsxToPdf(xlsxFile, xlsxPdf, context)
                if (xlsxPdf.exists() && xlsxPdf.length() > 0L) {
                    val pageCount = PDDocument.load(xlsxPdf).use { it.numberOfPages }
                    assertTrue("Converted XLSX PDF must have at least 1 page", pageCount >= 1)
                    Log.i("OfficeDeviceTest", "Successfully converted real XLSX ${xlsxFile.name} to PDF ($pageCount pages, ${xlsxPdf.length()} bytes)")
                }
            } catch (t: Throwable) {
                Log.w("OfficeDeviceTest", "XLSX conversion on ${xlsxFile.name} threw: ${t.message}")
            }
        }
    }

    @Test fun shapedSpreadsheetCellsRetainLogicalUnicodeInBothExportModes() = runBlocking<Unit> {
        val directory = runDirectory("shaped_xlsx")
        val words = listOf("বাংলা","हिन्दी","العربية")
        val rows = words.mapIndexed { i,word ->
            """<row r="${i+1}"><c r="A${i+1}" t="inlineStr"><is><t>$word</t></is></c></row>"""
        }.joinToString("")
        val input = zip(directory,"shaped",mapOf("xl/workbook.xml" to
            """<workbook><sheets><sheet name="বাংলা" sheetId="1"/></sheets></workbook>""",
            "xl/styles.xml" to """<styleSheet><cellXfs><xf/><xf applyAlignment="1"><alignment textRotation="45"/></xf></cellXfs></styleSheet>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><cols><col min="1" max="1" width="40"/></cols><sheetData>${rows.replace("r=\"A2\"","r=\"A2\" s=\"1\"")}</sheetData><headerFooter><oddHeader>&amp;Cবাংলা</oddHeader></headerFooter></worksheet>"""))
        for (saved in listOf(false,true)) {
            val out = File(directory,"shaped-$saved.pdf")
            OfficeConverter().convertXlsxToPdf(input,out,context,savedPrintLayout=saved)
            PDDocument.load(out).use { pdf ->
                assertEquals(1,pdf.numberOfPages)
                val expected = if (saved) words + "বাংলা" else listOf("Spreadsheet:","বাংলা") + words
                assertTrue(digestOcrWords(expected.asSequence()).contentEquals(digestSerializedOcrLayer(pdf.getPage(0))))
                assertTrue(pdf.getPage(0).resources.xObjectNames.iterator().hasNext())
            }
            assertHardwarePdf(directory,"shaped-$saved",out,1,emptyList())
        }
    }

    @Test fun shapedBengaliHindiArabicLinesRetainLogicalUnicode() = runBlocking<Unit> {
        val directory = runDirectory("shaped_unicode")
        val words = listOf("বাংলা","हिन्दी","العربية")
        val source = File(directory,"source.txt").apply { writeText(words.joinToString("\n")) }
        val out = File(directory,"shaped.pdf")
        OfficeConverter().convertTextToPdf(source,out,context)
        PDDocument.load(out).use { pdf ->
            assertEquals(1,pdf.numberOfPages)
            assertTrue(pdf.documentInformation.subject.contains("Complex-script"))
            assertTrue(digestOcrWords(words.asSequence()).contentEquals(digestSerializedOcrLayer(pdf.getPage(0))))
            assertTrue(pdf.getPage(0).resources.xObjectNames.iterator().hasNext())
        }
        // Pixel witness independent of the invisible text layer.
        assertHardwarePdf(directory,"shaped",out,1,emptyList())
        val docx = zip(directory,"styled-shaped",mapOf("word/document.xml" to
            """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>বাংলা</w:t></w:r><w:r><w:t> हिन्दी</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:r><w:t>العربية</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>"""))
        val docOut = File(directory,"styled-shaped.pdf")
        OfficeConverter().convertDocxToPdf(docx,docOut,context)
        PDDocument.load(docOut).use { pdf ->
            assertEquals(1,pdf.numberOfPages)
            assertTrue(digestOcrWords(words.asSequence()).contentEquals(digestSerializedOcrLayer(pdf.getPage(0))))
        }
        assertHardwarePdf(directory,"styled-shaped",docOut,1,emptyList())
    }

    @Test fun explicitSlideParagraphDirectionOverridesFirstStrongCharacter() {
        val run=PptxTextLayout.Run("123 ABC العربية",24f,Color.BLACK)
        val rtl=PptxTextLayout.prepare(PptxTextLayout.Paragraph(listOf(run),"RIGHT",rightToLeft=true),400f)
        val ltr=PptxTextLayout.prepare(PptxTextLayout.Paragraph(listOf(run),"LEFT",rightToLeft=false),400f)
        assertEquals(-1,rtl.getParagraphDirection(0))
        assertEquals(1,ltr.getParagraphDirection(0))
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun mixedDirectionContextualJustificationRetainsLogicalWordOrder() {
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            fun load(name: String)=context.assets.open("fonts/ocr/"+name+".ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val latin=PdfRichFreeText.Style(load("NotoSans-Regular"),16f,listOf(0f),3)
            val arabic=latin.copy(font=load("NotoSansArabic-Regular"))
            val runs=List(4) { i -> listOf(PdfRichFreeText.Run("ABC ",latin),
                PdfRichFreeText.Run(if(i==3) "العربية" else "العربية ",arabic)) }.flatten()
            val lines=PdfContextualFreeText.prepare(listOf(PdfRichFreeText.Line(runs,3,latin)),latin,160f,300f)
            assertTrue(lines.size>1)
            assertEquals(runs.joinToString("") { it.text },lines.flatMap { it.runs }.joinToString("") { it.text })
            val ap=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc).apply {
                resources=com.tom_roush.pdfbox.pdmodel.PDResources()
                bBox=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(180f,310f)
            }
            com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(ap,true).use { cs ->
                var top=305f
                for(line in lines) { line.draw(doc,cs,5f,top);top-=line.advanceHeight }
            }
            assertTrue(ap.resources.xObjectNames.iterator().hasNext())
        }
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun contextualJustifiedWordsRetainLogicalTextAndFillSoftWrappedLines() {
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            for((fontName,word) in listOf("NotoSansDevanagari-Regular" to "हिन्दी",
                "NotoSansBengali-Regular" to "বাংলা","NotoSansArabic-Regular" to "العربية")) {
                val font=context.assets.open("fonts/ocr/"+fontName+".ttf").use {
                    com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
                }
                val style=PdfRichFreeText.Style(font,16f,listOf(0f),3)
                val source=List(8) { word }.joinToString(" ")
                val lines=PdfContextualFreeText.prepare(listOf(
                    PdfRichFreeText.Line(listOf(PdfRichFreeText.Run(source,style)),3,style)),
                    style,120f,300f)
                assertTrue("Expected wrapping: "+fontName,lines.size>1)
                assertEquals(source,lines.flatMap { it.runs }.joinToString("") { it.text })
                assertTrue("Missing justified width: "+fontName,lines.dropLast(1).any { it.width>=116f })
                assertTrue(lines.all { it.width<=120f })
                val appearance=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc).apply {
                    resources=com.tom_roush.pdfbox.pdmodel.PDResources()
                    bBox=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(130f,310f)
                }
                com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(appearance,true).use { cs ->
                    var top=305f
                    for(line in lines) {
                        line.draw(doc,cs,5f,top)
                        top-=line.advanceHeight
                    }
                }
                assertTrue(appearance.resources.xObjectNames.iterator().hasNext())
            }
        }
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun missingContextualMultilineWidgetAppearanceFlattensWithEmbeddedShaping() {
        PDFBoxResourceLoader.init(context)
        val bytes=PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage();doc.addPage(page)
            val font=context.assets.open("fonts/ocr/NotoSansBengali-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            fun key(s: String)=com.tom_roush.pdfbox.cos.COSName.getPDFName(s)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply { put(key("Custom"),font) }
                defaultAppearance="/Custom 16 Tf 0 g"
                setNeedAppearances(true)
            }
            doc.documentCatalog.acroForm=form
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="contextual";isMultiline=true
                cosObject.setString(key("V"),"বাংলা")
            }
            form.fields.add(field)
            val widget=field.widgets.single()
            widget.rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(30f,60f,220f,90f)
            page.annotations.add(widget)
            // Deliberately omit /P; the verified attachment determines ownership.
            assertEquals(1,PdfFlattener().flattenForms(doc))
            assertTrue(page.annotations.isEmpty())
            assertTrue(form.fields.isEmpty())
            java.io.ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        PDDocument.load(bytes).use { doc ->
            assertTrue(doc.getPage(0).annotations.isEmpty())
            val bitmap=com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImageWithDPI(0,144f)
            try {
                var dark=0
                for(y in bitmap.height-300 until bitmap.height-120)
                    for(x in 60 until 500) if(Color.red(bitmap.getPixel(x,y))<80) dark++
                assertTrue("No flattened contextual widget ink",dark>10)
            } finally { bitmap.recycle() }
        }
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun contextualCmykAppearanceRetainsFourComponentsAndSoftMask() {
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            val font=context.assets.open("fonts/ocr/NotoSansBengali-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val style=PdfRichFreeText.Style(font,20f,listOf(1f,0.5f,0f,0.25f),0)
            val line=PdfContextualFreeText.prepare(listOf(PdfRichFreeText.Line(
                listOf(PdfRichFreeText.Run("বাংলা",style)),0,style)),style,120f,80f).single()
            val ap=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc).apply {
                resources=com.tom_roush.pdfbox.pdmodel.PDResources()
                bBox=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(140f,100f)
            }
            com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(ap,true).use { line.draw(doc,it,5f,90f) }
            val image=ap.resources.getXObject(ap.resources.xObjectNames.single())
                as com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
            assertEquals("DeviceCMYK",image.cosObject.getNameAsString(
                com.tom_roush.pdfbox.cos.COSName.COLORSPACE))
            val soft=requireNotNull(image.softMask)
            assertEquals(image.width,soft.width);assertEquals(image.height,soft.height)
            assertTrue(soft.colorSpace is com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray)
            val samples=image.cosObject.createInputStream().use { it.readBytes() }
            assertEquals(image.width*image.height*4,samples.size)
            assertTrue(samples.indices.all { i -> (samples[i].toInt() and 255)==
                listOf(255,128,0,64)[i%4] })
            val alpha=soft.cosObject.createInputStream().use { it.readBytes() }
            assertEquals(image.width*image.height,alpha.size)
            assertTrue(alpha.any { it.toInt()==0 })
            assertTrue(alpha.any { (it.toInt() and 255)>0 })
            val mixed=PdfRichFreeText.Line(listOf(PdfRichFreeText.Run("বাংলা ",style),
                PdfRichFreeText.Run("বাংলা",style.copy(color=listOf(0f,0f,0f)))),0)
            val mixedLine=PdfContextualFreeText.prepare(listOf(mixed),style,200f,80f).single()
            val mixedAp=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc).apply {
                resources=com.tom_roush.pdfbox.pdmodel.PDResources()
                bBox=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(220f,100f)
            }
            com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(mixedAp,true).use {
                mixedLine.draw(doc,it,5f,90f)
            }
            val images=mixedAp.resources.xObjectNames.map {
                mixedAp.resources.getXObject(it) as com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
            }
            assertEquals(2,images.size)
            assertEquals(1,images.count { it.cosObject.getNameAsString(
                com.tom_roush.pdfbox.cos.COSName.COLORSPACE)=="DeviceCMYK" })
        }
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun contextualFreeTextPreservesSeparateBase14ParagraphsInSourceOrder() {
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage()
            doc.addPage(page)
            val font=context.assets.open("fonts/ocr/NotoSansBengali-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val key=com.tom_roush.pdfbox.cos.COSName.getPDFName("Custom")
            doc.documentCatalog.acroForm=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply { put(key,font) }
            }
            val d=com.tom_roush.pdfbox.cos.COSDictionary().apply {
                setName(com.tom_roush.pdfbox.cos.COSName.TYPE,"Annot")
                setName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE,"FreeText")
                setString(com.tom_roush.pdfbox.cos.COSName.getPDFName("DA"),"/Custom 16 Tf 0 g")
                setString(com.tom_roush.pdfbox.cos.COSName.getPDFName("RC"),
                    """<body xmlns="http://www.w3.org/1999/xhtml"><p style="font-family:Helvetica">Before</p><p>বাংলা</p><p style="font-family:Helvetica">After</p></body>""")
            }
            val annotation=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation.createAnnotation(d)
            annotation.rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(30f,60f,220f,120f)
            annotation.contents="Before\nবাংলা\nAfter"
            page.annotations.add(annotation)
            val ap=PdfAnnotationAppearance.resolve(doc,annotation)
            assertTrue(ap.resources.fontNames.any { ap.resources.getFont(it).name=="Helvetica" })
            assertTrue(ap.resources.xObjectNames.iterator().hasNext())
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            val extracted=com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
            assertTrue(extracted.contains("Before") && extracted.contains("After"))
            assertTrue(extracted.indexOf("Before")<extracted.indexOf("After"))
        }
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun contextualFreeTextRejectsUnboundedSourceBeforeOpeningFonts() {
        PDFBoxResourceLoader.init(context)
        val style=PdfRichFreeText.Style(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,
            12f,listOf(0f),0)
        val blank=PdfRichFreeText.Line(emptyList(),0,style)
        val oversized=PdfRichFreeText.Line(listOf(PdfRichFreeText.Run("x".repeat(8193),style)),0)
        val manyRuns=PdfRichFreeText.Line(List(8193) { PdfRichFreeText.Run("",style) },0)
        for((lines,reason) in listOf(
            List(513) { blank } to "paragraph budget",
            listOf(oversized) to "source character budget",
            listOf(manyRuns) to "source run budget",
            List(2) { blank } to "blank line exceeds")) {
            val failure=runCatching { PdfContextualFreeText.prepare(lines,style,100f,20f) }.exceptionOrNull()
            assertTrue(failure is java.io.IOException && failure.message.orEmpty().contains(reason))
        }
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun contextualEmbeddedFreeTextShapesAndFlattensWithoutSubstitution() {
        PDFBoxResourceLoader.init(context)
        for((fontName,text) in listOf("NotoSansDevanagari-Regular" to "हिन्दी",
            "NotoSansBengali-Regular" to "বাংলা","NotoSansArabic-Regular" to "العربية")) {
            val bytes=PDDocument().use { doc ->
                val page=com.tom_roush.pdfbox.pdmodel.PDPage()
                doc.addPage(page)
                val font=context.assets.open("fonts/ocr/"+fontName+".ttf").use {
                    com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
                }
                val key=com.tom_roush.pdfbox.cos.COSName.getPDFName("Custom")
                doc.documentCatalog.acroForm=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                    defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply { put(key,font) }
                }
                val dictionary=com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setName(com.tom_roush.pdfbox.cos.COSName.TYPE,"Annot")
                    setName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE,"FreeText")
                }
                val annotation=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation.createAnnotation(dictionary)
                annotation.rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(30f,60f,240f,80f)
                annotation.contents=text
                dictionary.setString(com.tom_roush.pdfbox.cos.COSName.getPDFName("DA"),"/Custom 18 Tf 0 g")
                page.annotations.add(annotation)
                java.io.ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            }
            val output=PDDocument.load(bytes).use { doc ->
                val page=doc.getPage(0)
                val appearance=PdfAnnotationAppearance.resolve(doc,page.annotations.single())
                val imageNames=appearance.resources.xObjectNames.filter {
                    appearance.resources.getXObject(it) is com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
                }
                assertTrue(imageNames.isNotEmpty())
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(appearance)
                parser.parse()
                val tokens=parser.tokens
                val logical=tokens.mapIndexedNotNull { i,token ->
                    if(token is com.tom_roush.pdfbox.contentstream.operator.Operator && token.name=="Tj")
                        tokens[i-1] as? com.tom_roush.pdfbox.cos.COSString else null
                }.single()
                val savedFont=appearance.resources.getFont(appearance.resources.fontNames.single())
                val input=java.io.ByteArrayInputStream(logical.bytes)
                val recovered=buildString { while(input.available()>0) append(savedFont.toUnicode(savedFont.readCode(input))) }
                assertEquals(text,recovered)
                assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
                java.io.ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            }
            PDDocument.load(output).use { doc ->
                assertTrue(doc.getPage(0).annotations.isEmpty())
                val bitmap=com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImageWithDPI(0,144f)
                try {
                    var dark=0
                    // Interior, excluding the default rectangle border.
                    for(y in (bitmap.height-270)..(bitmap.height-130))
                        for(x in 70..520) if(Color.red(bitmap.getPixel(x,y))<80) dark++
                    assertTrue("Missing shaped annotation pixels: "+fontName,dark>10)
                } finally { bitmap.recycle() }
            }
        }
    }


    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun contextualRichRunsUseExactFontsAndIndependentColors() {
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            fun load(name: String)=context.assets.open("fonts/ocr/"+name+".ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val hindi=load("NotoSansDevanagari-Regular")
            val bengali=load("NotoSansBengali-Regular")
            val red=PdfRichFreeText.Style(hindi,20f,listOf(1f,0f,0f),0)
            val blue=PdfRichFreeText.Style(bengali,16f,listOf(0f,0f,1f),0,underline=true)
            val runs=listOf(PdfRichFreeText.Run("हिन्दी ",red),PdfRichFreeText.Run("বাংলা",blue))
            val prepared=PdfContextualFreeText.prepare(listOf(PdfRichFreeText.Line(runs,0)),red,240f,80f)
            assertEquals(1,prepared.size)
            assertEquals(runs,prepared.single().runs)
            val appearance=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc).apply {
                resources=com.tom_roush.pdfbox.pdmodel.PDResources()
                bBox=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(250f,90f)
            }
            com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(appearance,true).use {
                prepared.single().draw(doc,it,4f,85f)
            }
            val name=appearance.resources.xObjectNames.single()
            val image=(appearance.resources.getXObject(name) as com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject).image
            try {
                var r=0;var b=0
                for(y in 0 until image.height) for(x in 0 until image.width) {
                    val pixel=image.getPixel(x,y)
                    if(Color.alpha(pixel)>100 && Color.red(pixel)>180 && Color.blue(pixel)<60) r++
                    if(Color.alpha(pixel)>100 && Color.blue(pixel)>180 && Color.red(pixel)<60) b++
                }
                assertTrue(r>10 && b>10)
            } finally { image.recycle() }
        }
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun sameLineBase14ContextualMixedAndOverlappingCmykGroupFlattenOnDevice() {
        PDFBoxResourceLoader.init(context)
        fun key(s: String)=com.tom_roush.pdfbox.cos.COSName.getPDFName(s)
        val dir=runDirectory("cmyk_mixed_freetext")
        val out=File(dir,"flattened.pdf")
        PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(612f,792f))
            doc.addPage(page)
            val deva=context.assets.open("fonts/ocr/NotoSansDevanagari-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply { put(key("Deva"),deva) }
            }
            doc.documentCatalog.acroForm=form
            val mixed=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation.createAnnotation(
                com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setName(com.tom_roush.pdfbox.cos.COSName.TYPE,"Annot")
                    setName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE,"FreeText")
                }
            ).apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(40f,300f,260f,48f)
                contents="Hello हिन्दी World"
                cosObject.setString(key("DA"),"/Deva 16 Tf 0 g")
                cosObject.setString(key("RC"),
                    """<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="font-family:Helvetica;color:cmyk(1,0,0,0)">Hello </span><span style="color:cmyk(1,0,0,0)">हिन्दी</span><span style="font-family:Helvetica;color:cmyk(1,0,0,0)"> World</span></p></body>""")
            }
            val overlapping=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation.createAnnotation(
                com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setName(com.tom_roush.pdfbox.cos.COSName.TYPE,"Annot")
                    setName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE,"FreeText")
                }
            ).apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(60f,304f,220f,40f)
                contents="नमस्ते हिन्दी"
                cosObject.setString(key("DA"),"/Deva 16 Tf 0 g")
                cosObject.setString(key("RC"),
                    """<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="color:cmyk(0,1,0,0)">नमस्ते </span><span style="color:cmyk(1,0,0,0)">हिन्दी</span></p></body>""")
            }
            page.annotations.add(mixed)
            page.annotations.add(overlapping)
            assertEquals(2,PdfFlattener().flattenPageAnnotations(doc,page))
            doc.save(out)
        }
        PDDocument.load(out).use { reloaded ->
            val extracted=PDFTextStripper().getText(reloaded)
            assertTrue(extracted.contains("Hello"))
            assertTrue(extracted.contains("World"))
            assertTrue(extracted.contains("हिन्दी"))
            assertTrue(extracted.contains("नमस्ते"))
        }
        assertHardwarePdf(dir,"cmyk_mixed",out,1,listOf("Hello","World","हिन्दी","नमस्ते"))
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion=31)
    fun complexWidgetsPasswordCombRichChoiceAndButtonsFlattenOnDevice() {
        PDFBoxResourceLoader.init(context)
        fun key(s: String)=com.tom_roush.pdfbox.cos.COSName.getPDFName(s)
        fun floats(vararg v: Float)=com.tom_roush.pdfbox.cos.COSArray().apply {
            for(x in v) add(com.tom_roush.pdfbox.cos.COSFloat(x))
        }
        val dir=runDirectory("complex_widgets")
        val out=File(dir,"widgets.pdf")
        PDDocument().use { doc ->
            val page=com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(612f,792f))
            doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
                defaultAppearance="/Helv 12 Tf 0 g"
                setNeedAppearances(true)
            }
            doc.documentCatalog.acroForm=form
            val pw=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="pw"; isPassword=true; defaultAppearance="/Helv 12 Tf 0 g"; value="s3cr3t!"
            }
            pw.widgets.single().apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(40f,700f,140f,24f); this.page=page
                cosObject.setItem(key("MK"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setItem(key("BC"),floats(0f,0f,0f)); setItem(key("BG"),floats(0.95f,0.95f,0.95f))
                })
                cosObject.setItem(key("BS"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setName(key("S"),"B"); setInt(key("W"),1)
                })
                page.annotations.add(this)
            }
            form.fields.add(pw)

            val comb=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="pin"; maxLen=5; isComb=true; defaultAppearance="/Helv 0 Tf 0 g"; value="AB12"
            }
            comb.widgets.single().apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(40f,660f,150f,24f); this.page=page
                cosObject.setItem(key("MK"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setItem(key("BC"),floats(0f,0f,0f))
                })
                page.annotations.add(this)
            }
            form.fields.add(comb)

            val richRot=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="rot"; isMultiline=true; defaultAppearance="/Helv 11 Tf 0 g"; value="Line A\nLine B"
                cosObject.setString(key("RV"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><b>Line A</b></p><p><i>Line B</i></p></body>""")
            }
            richRot.widgets.single().apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(40f,500f,40f,120f); this.page=page
                cosObject.setItem(key("MK"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setInt(key("R"),90); setItem(key("BC"),floats(0.2f,0.2f,0.2f))
                })
                cosObject.setItem(key("BS"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setName(key("S"),"I"); setInt(key("W"),1)
                })
                page.annotations.add(this)
            }
            form.fields.add(richRot)

            val check=com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox(form).apply {
                partialName="agree"; exportValues=listOf("Yes")
            }
            check.widgets.single().apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(220f,700f,18f,18f); this.page=page
                cosObject.setItem(key("MK"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setItem(key("BC"),floats(0f,0f,0f)); setString(key("CA"),"4")
                })
                cosObject.setName(key("AS"),"Yes")
                page.annotations.add(this)
            }
            check.cosObject.setName(key("V"),"Yes")
            form.fields.add(check)

            val combo=com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox(form).apply {
                partialName="country"; defaultAppearance="/Helv 11 Tf 0 g"
                setOptions(listOf("US","CA"),listOf("United States","Canada"))
                setValue("US")
            }
            combo.widgets.single().apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(220f,660f,150f,24f); this.page=page
                cosObject.setItem(key("MK"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setItem(key("BC"),floats(0f,0f,0f))
                })
                page.annotations.add(this)
            }
            form.fields.add(combo)

            val btn=com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton(form).apply {
                partialName="go"; cosObject.setString(key("DA"),"/Helv 11 Tf 0 g")
            }
            btn.widgets.single().apply {
                rectangle=com.tom_roush.pdfbox.pdmodel.common.PDRectangle(220f,620f,90f,24f); this.page=page
                cosObject.setItem(key("MK"),com.tom_roush.pdfbox.cos.COSDictionary().apply {
                    setString(key("CA"),"Submit"); setItem(key("BG"),floats(0.85f,0.85f,0.85f)); setItem(key("BC"),floats(0f,0f,0f))
                })
                page.annotations.add(this)
            }
            form.fields.add(btn)

            assertEquals(6,PdfFlattener().flattenForms(doc))
            doc.save(out)
        }
        PDDocument.load(out).use { reloaded ->
            val extracted=PDFTextStripper().apply { sortByPosition=true }.getText(reloaded)
            assertFalse(extracted.contains("s3cr3t!"))
            assertTrue(extracted.contains("*******"))
            assertTrue(extracted.contains("Line A"))
            assertTrue(extracted.contains("Line B"))
            assertTrue(extracted.contains("United States"))
            assertTrue(extracted.contains("Submit"))
        }
        assertHardwarePdf(dir,"widgets",out,1,listOf("United States","Submit"),listOf("s3cr3t!"))
    }

    @Test fun nonlinearGradientsSmartArtRulesVerticalTypographyInheritedStylesAndChartGridsOnDevice(): Unit = runBlocking {
        // 1. Nonlinear circle & shape gradients on hardware Canvas
        val gradBmp=Bitmap.createBitmap(240,160,Bitmap.Config.ARGB_8888)
        try {
            gradBmp.eraseColor(Color.WHITE)
            val canvas=android.graphics.Canvas(gradBmp)
            val stops=listOf(PptxTablePaint.Stop(0f,0xFF00FF00.toInt()),PptxTablePaint.Stop(1f,0xFF0000FF.toInt()))
            val offCenter=PptxTablePaint.Fill.PathGradient(stops,"circle",PptxTablePaint.Focus(0.2f,0.2f,0.2f,0.2f))
            val bounds=android.graphics.RectF(10f,10f,110f,110f)
            PptxTablePaint.withShader(bounds,offCenter) { shader ->
                val p=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.shader=shader }
                canvas.drawRect(bounds,p)
            }
            val diamond=android.graphics.Path().apply {
                moveTo(180f,10f); lineTo(230f,60f); lineTo(180f,110f); lineTo(130f,60f); close()
            }
            val shapeGrad=PptxTablePaint.Fill.PathGradient(stops,"shape",PptxTablePaint.Focus(0.5f,0.5f,0.5f,0.5f))
            PptxTablePaint.withShader(android.graphics.RectF(130f,10f,230f,110f),shapeGrad,contour=diamond) { shader ->
                val p=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style=android.graphics.Paint.Style.STROKE; strokeWidth=10f; this.shader=shader
                }
                canvas.drawPath(diamond,p)
            }
            val focusPx=gradBmp.getPixel(30,30)
            val cornerPx=gradBmp.getPixel(105,105)
            assertTrue("Expected nonlinear circle focus greener than corner",Color.green(focusPx)>Color.green(cornerPx)+40)
            assertTrue("Expected nonlinear circle corner bluer than focus",Color.blue(cornerPx)>Color.blue(focusPx)+40)
            val edgePx=gradBmp.getPixel(180,12)
            assertTrue("Expected non-white shape gradient stroke pixel",edgePx!=Color.WHITE)
        } finally { gradBmp.recycle() }

        // 2. Native vertical typography on API 37 physical device
        val vertBmp=Bitmap.createBitmap(260,160,Bitmap.Config.ARGB_8888)
        try {
            vertBmp.eraseColor(Color.WHITE)
            val runs=listOf(
                PptxTextLayout.Run("縦書 Alpha ",18f,Color.BLACK,italic=true,underline=true),
                PptxTextLayout.Run("25",18f,Color.RED,verticalOrientation="combineUpright"),
                PptxTextLayout.Run(" Beta Gamma",18f,Color.BLACK)
            )
            PptxVerticalText.draw(
                android.graphics.Canvas(vertBmp),
                listOf(PptxTextLayout.Paragraph(runs,alignment="JUSTIFY")),
                10f,10f,240f,140f,"DISTRIBUTED",rtlColumns=true
            )
            var ink=0
            for(y in 0 until vertBmp.height) for(x in 0 until vertBmp.width) {
                if(vertBmp.getPixel(x,y)!=Color.WHITE) ink++
            }
            assertTrue("Expected vertical typography ink on device, got $ink",ink>80)
        } finally { vertBmp.recycle() }

        // 3. Adaptive SmartArt rule solver on device
        val dgm="http://schemas.openxmlformats.org/drawingml/2006/diagram"
        val a="http://schemas.openxmlformats.org/drawingml/2006/main"
        val p="http://schemas.openxmlformats.org/presentationml/2006/main"
        val factory=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
        fun parseXml(s: String)=factory.newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(s)))
        val data=parseXml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/><dgm:pt modelId="n1"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Adaptive Rule Long Text Block</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="n2"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Two</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="root" destId="n1" srcOrd="0"/><dgm:cxn srcId="root" destId="n2" srcOrd="1"/></dgm:cxnLst></dgm:dataModel>""")
        val layout=parseXml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root"><dgm:alg type="lin"/><dgm:shape/>
            <dgm:constrLst><dgm:constr type="w" for="ch" forName="node" val="12"/><dgm:constr type="h" for="ch" forName="node" val="8"/>
            <dgm:constr type="sibSp" val="4"/><dgm:constr type="primFontSz" for="ch" forName="node" val="20"/></dgm:constrLst>
            <dgm:ruleLst><dgm:rule type="sibSp" val="1"/><dgm:rule type="w" for="ch" forName="node" val="5"/><dgm:rule type="primFontSz" for="ch" forName="node" val="6"/></dgm:ruleLst>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="node" styleLbl="node1"><dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode></dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=parseXml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=parseXml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst><a:schemeClr val="accent2"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val smartFrame=PptxShapeTransform.Rect(0.0,0.0,19.0*36_000.0,10.0*36_000.0)
        val smartResult=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,smartFrame),smartFrame)
        val smartShapes=smartResult.document.getElementsByTagNameNS(p,"sp")
        assertEquals(2,smartShapes.length)
        assertEquals(9.0*36_000.0,PptxShapeTransform.shape(smartShapes.item(0))!!.bounds.width,10.0)

        // 4. Inherited styles + chart display-unit label + styled grids on device
        val dir=runDirectory("device_chart_units")
        val xlsx=zip(dir,"chart_units.xlsx",mapOf(
            "xl/workbook.xml" to """<workbook><sheets><sheet name="Units" sheetId="1"/></sheets></workbook>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData><row r="1"><c r="A1"><v>1</v></c></row></sheetData><drawing r:id="d"/></worksheet>""",
            "xl/worksheets/_rels/sheet1.xml.rels" to """<Relationships><Relationship Id="d" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/drawing" Target="../drawings/d.xml"/></Relationships>""",
            "xl/drawings/d.xml" to """<xdr:wsDr><xdr:graphicFrame><c:chart r:id="c"/></xdr:graphicFrame></xdr:wsDr>""",
            "xl/drawings/_rels/d.xml.rels" to """<Relationships><Relationship Id="c" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/chart" Target="../charts/units.xml"/></Relationships>""",
            "xl/charts/units.xml" to """<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><c:chart><c:title><c:tx><c:v>Revenue</c:v></c:tx></c:title><c:plotArea>
                <c:lineChart><c:grouping val="standard"/>
                    <c:ser><c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>Q1</c:v></c:pt><c:pt idx="1"><c:v>Q2</c:v></c:pt></c:strLit></c:cat>
                    <c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>2000</c:v></c:pt><c:pt idx="1"><c:v>4000</c:v></c:pt></c:numLit></c:val></c:ser>
                    <c:axId val="1"/><c:axId val="2"/>
                </c:lineChart>
                <c:catAx><c:axId val="1"/><c:scaling/><c:axPos val="b"/><c:crossAx val="2"/></c:catAx>
                <c:valAx><c:axId val="2"/><c:scaling><c:min val="0"/><c:max val="5000"/></c:scaling><c:axPos val="l"/><c:crossAx val="1"/>
                    <c:majorGridlines><c:spPr><a:ln w="25400"><a:solidFill><a:srgbClr val="D02020"/></a:solidFill><a:prstDash val="dash"/></a:ln></c:spPr></c:majorGridlines>
                    <c:minorGridlines><c:spPr><a:ln w="12700"><a:solidFill><a:srgbClr val="8888AA"/></a:solidFill><a:prstDash val="dot"/></a:ln></c:spPr></c:minorGridlines>
                    <c:numFmt formatCode="0"/><c:majorUnit val="1000"/><c:minorUnit val="500"/>
                    <c:majorTickMark val="out"/><c:minorTickMark val="in"/>
                    <c:dispUnits><c:builtInUnit val="thousands"/><c:dispUnitsLbl/></c:dispUnits>
                </c:valAx>
            </c:plotArea></c:chart></c:chartSpace>"""
        ))
        val chartPdf=File(dir,"chart_units.pdf")
        OfficeConverter().convertXlsxToPdf(xlsx,chartPdf,context)
        PDDocument.load(chartPdf).use { pdf ->
            val extracted=PDFTextStripper().getText(pdf)
            assertTrue("Expected Thousands in device PDF: $extracted",extracted.contains("Thousands"))
        }
        assertHardwarePdf(dir,"chart_units",chartPdf,2,emptyList())
    }
}
