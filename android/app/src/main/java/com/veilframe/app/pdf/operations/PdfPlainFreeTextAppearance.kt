package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import java.io.IOException

/** A valid layout that does not fit the available box at the requested size. */
internal class PdfTextFitException(message: String): IOException(message)

/** Explicit plain FreeText: no arbitrary DA operators, font substitution or clipping. */
internal object PdfPlainFreeTextAppearance {
    private fun key(s: String)=COSName.getPDFName(s)
    private fun fail(message: String): Nothing=throw IOException(message)
    private fun num(v: Any?)=(v as? COSNumber)?.floatValue()?.takeIf { it.isFinite() }
        ?: fail("Invalid FreeText appearance number")
    internal data class ParsedDA(val font: PDFont,val size: Float,val color: List<Float>,val autoSize: Boolean=false)
    internal fun baseFont(name: String)=when(name) {
        "Helv","Helvetica" -> PDType1Font.HELVETICA
        "HeBo","Helvetica-Bold" -> PDType1Font.HELVETICA_BOLD
        "HeOb","Helvetica-Oblique" -> PDType1Font.HELVETICA_OBLIQUE
        "HeBO","Helvetica-BoldOblique" -> PDType1Font.HELVETICA_BOLD_OBLIQUE
        "TiRo","Times-Roman" -> PDType1Font.TIMES_ROMAN
        "TiBo","Times-Bold" -> PDType1Font.TIMES_BOLD
        "TiIt","Times-Italic" -> PDType1Font.TIMES_ITALIC
        "TiBI","Times-BoldItalic" -> PDType1Font.TIMES_BOLD_ITALIC
        "Cour","Courier" -> PDType1Font.COURIER
        "CoBo","Courier-Bold" -> PDType1Font.COURIER_BOLD
        "CoOb","Courier-Oblique" -> PDType1Font.COURIER_OBLIQUE
        "CoBO","Courier-BoldOblique" -> PDType1Font.COURIER_BOLD_OBLIQUE
        else -> fail("Unsupported FreeText font: "+name)
    }
    /** PDF 1.5+ permits /RC (or widget /RV) as a text stream as well as a text string.
     * Restrict the stream to local unfiltered/Flate data and cap decoded
     * bytes before the existing XHTML parser sees them. */
    internal fun parseRichContent(value: com.tom_roush.pdfbox.cos.COSBase?): String {
        if(value is com.tom_roush.pdfbox.cos.COSString) return value.string
        val stream=value as? COSStream ?: fail("Unsupported FreeText rich content representation")
        if(stream.containsKey(key("F")) || stream.containsKey(key("FFilter")) ||
            stream.containsKey(key("FDecodeParms"))) fail("External rich FreeText stream unsupported")
        val filter=stream.getDictionaryObject(key("Filter"))
        val admittedFilter=when(filter) {
            null -> true
            is COSName -> filter==key("FlateDecode")
            is COSArray -> filter.size()==1 && filter.getObject(0)==key("FlateDecode")
            else -> false
        }
        if(!admittedFilter) fail("Unsupported rich FreeText stream filter")
        val parameters=stream.getDictionaryObject(key("DecodeParms"))
        if(parameters!=null && parameters !is com.tom_roush.pdfbox.cos.COSNull &&
            !(filter is COSArray && parameters is COSArray && parameters.size()==1 &&
                parameters.get(0) is com.tom_roush.pdfbox.cos.COSNull))
            fail("Rich FreeText stream decode parameters unsupported")
        val bytes=stream.createInputStream().use { input ->
            val output=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true) {
                val n=input.read(buffer)
                if(n<0) break
                if(n==0 || n>262144-output.size()) fail("Rich FreeText stream exceeds decoded byte budget")
                output.write(buffer,0,n)
            }
            output.toByteArray()
        }
        fun unsigned(i: Int)=bytes.getOrNull(i)?.toInt()?.and(255)
        return when {
            unsigned(0)==0xfe && unsigned(1)==0xff ->
                Charsets.UTF_16BE.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes,2,bytes.size-2)).toString()
            unsigned(0)==0xef && unsigned(1)==0xbb && unsigned(2)==0xbf ->
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes,3,bytes.size-3)).toString()
            else -> com.tom_roush.pdfbox.cos.COSString(bytes).string
        }
    }

    private val simpleScripts=setOf(Character.UnicodeScript.LATIN,Character.UnicodeScript.GREEK,
        Character.UnicodeScript.CYRILLIC,Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,Character.UnicodeScript.HANGUL,Character.UnicodeScript.COMMON)
    internal fun requiresContextual(value: String): Boolean = value.codePoints().anyMatch { cp ->
        cp!=10 && cp!=13 && (Character.UnicodeScript.of(cp) !in simpleScripts ||
            Character.getType(cp) in setOf(Character.FORMAT.toInt(),Character.NON_SPACING_MARK.toInt(),
                Character.COMBINING_SPACING_MARK.toInt(),Character.ENCLOSING_MARK.toInt(),
                Character.SURROGATE.toInt(),Character.CONTROL.toInt()) ||
            Character.getDirectionality(cp) in setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,Character.DIRECTIONALITY_ARABIC_NUMBER))
    }

    internal fun resolveEmbeddedFonts(document: PDDocument): (String)->PDType0Font? {
        val resources=document.documentCatalog.getAcroForm(null)?.defaultResources
        val names=resources?.fontNames?.take(65).orEmpty()
        if(names.size>64) fail("Rich FreeText font resource budget exceeded")
        val embedded by lazy {
            names.mapNotNull { name ->
                val candidate=resources?.getFont(name) as? PDType0Font ?: return@mapNotNull null
                if(!candidate.isEmbedded || candidate.isDamaged || candidate.isVertical ||
                    candidate.cosObject.getDictionaryObject(key("ToUnicode")) !is COSStream) null
                else candidate
            }.groupBy { it.name.substringAfter('+').lowercase(java.util.Locale.ROOT) }
        }
        return { requested ->
            val matches=embedded[requested].orEmpty().distinctBy { it.cosObject }
            if(matches.size>1) fail("Ambiguous embedded rich FreeText face")
            matches.singleOrNull()
        }
    }

    internal fun parseDefaultAppearance(document: PDDocument,da: String,allowAutoSize: Boolean=false): ParsedDA {
        if(da.length !in 1..2048 || da.any { it.code>127 }) fail("Invalid FreeText default appearance")
        val parser=PDFStreamParser(da.toByteArray(Charsets.US_ASCII));parser.parse()
        var font: PDFont?=null
        var size=0f
        var rgb: List<Float>?=null
        val args=mutableListOf<Any>()
        for(token in parser.tokens) {
            if(token !is Operator) { args.add(token);continue }
            when(token.name) {
                "Tf" -> {
                    if(font!=null || args.size!=2) fail("Ambiguous FreeText font")
                    val name=args[0] as? COSName ?: fail("Invalid FreeText font name")
                    val actual=document.documentCatalog.getAcroForm(null)?.defaultResources?.getFont(name)
                    font=if(actual is PDType0Font) {
                        // Only reuse a verified, author-supplied horizontal font.
                        // Rich XHTML font-family substitution and complex shaping
                        // are not implied by the ability to encode individual glyphs.
                        if(!actual.isEmbedded || actual.isDamaged ||
                            actual.isVertical || actual.cosObject.getDictionaryObject(key("ToUnicode")) !is COSStream)
                            fail("Unsupported embedded FreeText font")
                        actual
                    } else {
                        val selected=baseFont(name.name)
                        if(actual!=null && (actual !is PDType1Font || actual.name!=selected.name || actual.isEmbedded))
                            fail("Unsupported custom FreeText font resource")
                        selected
                    }
                    size=num(args[1])
                    if(size==0f && allowAutoSize) {
                        // ISO 32000-1 §12.7.3.3 allows 0 Tf on widgets for auto-sizing.
                    } else if(size !in 1f..144f) fail("Unsupported FreeText font size")
                }
                "g","rg","k" -> {
                    if(rgb!=null || args.size!=(when(token.name) { "g" -> 1; "rg" -> 3; else -> 4 }))
                        fail("Ambiguous FreeText color")
                    val values=args.map(::num)
                    if(values.any { it !in 0f..1f }) fail("Invalid FreeText color")
                    rgb=values
                }
                else -> fail("Unsupported FreeText default appearance operator")
            }
            args.clear()
        }
        if(args.isNotEmpty()) fail("Incomplete FreeText appearance")
        return ParsedDA(font ?: fail("Missing FreeText font"),size,rgb ?: fail("Missing FreeText text color"))
    }

    internal fun paintInk(cs: PDAppearanceContentStream,values: List<Float>,stroke: Boolean) {
        when(values.size) {
            1 -> if(stroke) cs.setStrokingColor(values[0]) else cs.setNonStrokingColor(values[0])
            3 -> if(stroke) cs.setStrokingColor(values[0],values[1],values[2])
                else cs.setNonStrokingColor(values[0],values[1],values[2])
            4 -> if(stroke) cs.setStrokingColor(values[0],values[1],values[2],values[3])
                else cs.setNonStrokingColor(values[0],values[1],values[2],values[3])
            else -> fail("Invalid FreeText ink")
        }
    }

    internal data class MeasuredLine(val paragraphIndex: Int,val line: PdfRichFreeText.Line,
        val widths: List<Float>,val ascent: Float,val descent: Float)
    internal class TextPlan(
        val logicalLines: List<PdfRichFreeText.Line>,
        val shaped: List<PdfContextualFreeText.Line>,
        val shapedByParagraph: Map<Int,List<PdfContextualFreeText.Line>>,
        val measured: List<MeasuredLine>,
        val heights: List<Float>,
        val totalHeight: Float
    )

    internal fun prepareTextLayout(
        document: PDDocument,
        text: String,
        richXml: String?,
        defaultCss: String?,
        default: PdfRichFreeText.Style,
        maxTextWidth: Float,
        maxTextHeight: Float
    ): TextPlan {
        if(!maxTextWidth.isFinite() || !maxTextHeight.isFinite() || maxTextWidth<=0f || maxTextHeight<=0f)
            fail("FreeText contents exceed the visible box; refusing to clip")
        val normalized=text.replace("\r\n","\n").replace('\r','\n')
        val resolver=if(richXml!=null) resolveEmbeddedFonts(document) else { _: String -> null }
        val logicalLines=if(richXml!=null) {
            PdfRichFreeText.parse(richXml,defaultCss,default,normalized,resolver)
        } else normalized.split('\n').map { PdfRichFreeText.Line(listOf(PdfRichFreeText.Run(it,default)),default.align) }
        if(logicalLines.size>512) fail("FreeText paragraph budget exceeded")
        val contextualIndices=logicalLines.indices.filter { index ->
            val line=logicalLines[index]
            line.runs.any { it.style.font is PDType0Font } &&
                requiresContextual(line.runs.joinToString("") { it.text })
        }
        val shaped=if(contextualIndices.isNotEmpty()) {
            PdfContextualFreeText.prepare(contextualIndices.map { logicalLines[it] },default,
                maxTextWidth,maxTextHeight,contextualIndices)
        } else emptyList()
        val shapedByParagraph=shaped.groupBy { it.paragraphIndex }
        val lines=logicalLines.indices.filter { it !in shapedByParagraph }.flatMap { index ->
            PdfRichFreeText.wrap(listOf(logicalLines[index]),maxTextWidth).map { index to it }
        }
        val measured=lines.map { (index,line) ->
            val widths=line.runs.map { run -> PdfRichFreeText.width(run) }
            val styles=line.runs.map { it.style }.ifEmpty { listOf(line.paragraphStyle ?: default) }
            fun ascent(style: PdfRichFreeText.Style): Float {
                val descriptor=style.font.fontDescriptor ?: fail("Missing FreeText font metrics")
                val value=descriptor.ascent/1000f
                if(!value.isFinite() || kotlin.math.abs(value)>10f) fail("Invalid FreeText font ascent")
                return maxOf(0.8f,value)*style.size
            }
            fun descent(style: PdfRichFreeText.Style): Float {
                val descriptor=style.font.fontDescriptor ?: fail("Missing FreeText font metrics")
                val value=-descriptor.descent/1000f
                if(!value.isFinite() || kotlin.math.abs(value)>10f) fail("Invalid FreeText font descent")
                return maxOf(0.25f,value)*style.size
            }
            MeasuredLine(index,line,widths,styles.maxOf(::ascent),styles.maxOf(::descent))
        }
        val heights=measured.map { m ->
            val natural=m.ascent+m.descent
            val paragraph=m.line.paragraphStyle
            val fallback=maxOf(natural,1.2f*(m.line.runs.maxOfOrNull { run -> run.style.size } ?: paragraph?.size ?: default.size))
            val explicit=paragraph?.lineHeight?.points(paragraph.size)
            if(explicit==null) fallback else {
                // Do not paint overlapping glyphs or clip a tight explicit line box.
                if(!explicit.isFinite() || explicit<natural || explicit>720f) fail("Unsupported tight FreeText line-height")
                explicit
            }
        }
        val totalHeight=(heights.sum()+shaped.sumOf { it.advanceHeight.toDouble() }).toFloat()
        if(measured.size+shaped.size>512 || measured.any { it.widths.sum()>maxTextWidth } ||
            totalHeight>maxTextHeight)
            throw PdfTextFitException("FreeText contents exceed the visible box; refusing to clip")
        return TextPlan(logicalLines,shaped,shapedByParagraph,measured,heights,totalHeight)
    }

    internal fun paintTextLayout(
        document: PDDocument,
        cs: PDAppearanceContentStream,
        plan: TextPlan,
        boxX: Float,
        boxW: Float,
        padding: Float,
        startTop: Float
    ) {
        var top=startTop
        val measuredByParagraph=plan.measured.indices.groupBy { plan.measured[it].paragraphIndex }
        for(paragraphIndex in plan.logicalLines.indices) {
            val shapedLines=plan.shapedByParagraph[paragraphIndex].orEmpty()
            if (shapedLines.isNotEmpty()) {
                top=paintShapedParagraph(document,cs,shapedLines,boxX,boxW,padding,top)
            }
            for(i in measuredByParagraph[paragraphIndex].orEmpty()) {
                val m=plan.measured[i]
                val total=m.widths.sum()
                val extra=PdfRichFreeText.justificationExtra(m.line,total,boxW-2*padding)
                var x=boxX+when(m.line.align) { 1 -> (boxW-total)/2;2 -> boxW-padding-total;else -> padding }
                for((j,run) in m.line.runs.withIndex()) {
                    if(run.text.isNotEmpty()) {
                        paintInk(cs,run.style.color,false)
                        cs.beginText();cs.setFont(run.style.font,run.style.size)
                        val baseline=top-m.ascent-
                            (if(m.line.paragraphStyle?.lineHeight!=null) (plan.heights[i]-m.ascent-m.descent)/2 else 0f)
                        cs.newLineAtOffset(x,baseline)
                        if(extra>0f && ' ' in run.text) {
                            val positioned=mutableListOf<Any>()
                            var from=0
                            for(k in run.text.indices) if(run.text[k]==' ') {
                                positioned.add(run.text.substring(from,k+1))
                                positioned.add(-extra*1000f/run.style.size)
                                from=k+1
                            }
                            if(from<run.text.length) positioned.add(run.text.substring(from))
                            cs.showTextWithPositioning(positioned.toTypedArray())
                        } else cs.showText(run.text)
                        cs.endText()
                        if(run.style.underline || run.style.strike) {
                            // Base-14 text decoration remains vector ink, not raster text.
                            // Use bounded font-size-relative metrics and solid paint.
                            paintInk(cs,run.style.color,true)
                            cs.setLineDashPattern(floatArrayOf(),0f)
                            cs.setLineWidth(run.style.size*0.05f)
                            if(run.style.underline) {
                                val y=baseline-run.style.size*0.10f
                                cs.moveTo(x,y);cs.lineTo(x+m.widths[j]+extra*run.text.count { it==' ' },y);cs.stroke()
                            }
                            if(run.style.strike) {
                                val y=baseline+run.style.size*0.30f
                                cs.moveTo(x,y);cs.lineTo(x+m.widths[j]+extra*run.text.count { it==' ' },y);cs.stroke()
                            }
                        }
                    }
                    x+=m.widths[j]+extra*run.text.count { it==' ' }
                }
                top-=plan.heights[i]
            }
        }
    }

    fun generate(document: PDDocument,annotation: PDAnnotation) {
        val d=annotation.cosObject
        val text=annotation.contents ?: fail("Missing FreeText contents")
        if(text.length !in 1..8192 || text.isBlank() || text.any { it.isISOControl() && it!='\n' && it!='\r' })
            fail("Unsupported FreeText contents")
        val da=d.getString(key("DA")) ?: fail("Missing FreeText default appearance")
        val parsedDa=parseDefaultAppearance(document,da)
        val typeface=parsedDa.font
        val size=parsedDa.size
        val color=parsedDa.color
        val rect=annotation.rectangle
        val rotation=d.getInt(key("Rotate"),0)

        val bs=d.getDictionaryObject(key("BS")) as? COSDictionary
        val border=d.getDictionaryObject(key("Border")) as? COSArray
        val width=if(bs!=null) bs.getFloat(key("W"),1f) else border?.let { num(it.getObject(2)) } ?: 1f
        val dash=when {
            bs?.getNameAsString(key("S"),"S")=="D" ->
                (bs.getDictionaryObject(key("D")) as? COSArray)?.let { a ->
                    FloatArray(a.size()) { num(a.getObject(it)) }
                } ?: floatArrayOf(3f)
            bs==null && border?.size()==4 -> {
                val a=border.getObject(3) as? COSArray ?: fail("Invalid FreeText border dash")
                FloatArray(a.size()) { num(a.getObject(it)) }
            }
            else -> null
        }
        val differences=(d.getDictionaryObject(key("RD")) as? COSArray)?.let { a ->
            (0..3).map { num(a.getObject(it)) }
        } ?: listOf(0f,0f,0f,0f)
        // RD is expressed in default page space, in left/top/right/bottom order.
        // Map the inner rectangle to the inverse of the existing local rotation.
        // The leader remains in page space, independent of the rotated text box.
        val left=differences[0];val topInset=differences[1]
        val right=differences[2];val bottom=differences[3]
        val pageW=rect.width-left-right
        val pageH=rect.height-topInset-bottom
        val box=when(rotation) {
            90 -> floatArrayOf(bottom,right,pageH,pageW)
            180 -> floatArrayOf(right,topInset,pageW,pageH)
            270 -> floatArrayOf(topInset,left,pageH,pageW)
            else -> floatArrayOf(left,bottom,pageW,pageH)
        }
        val boxX=box[0];val boxY=box[1];val boxW=box[2];val boxH=box[3]
        val callout=(d.getDictionaryObject(key("CL")) as? COSArray)?.let { a ->
            (0 until a.size()).map { num(a.getObject(it)) }.chunked(2).map { p ->
                (p[0]-rect.lowerLeftX) to (p[1]-rect.lowerLeftY)
            }
        }.orEmpty()
        fun admitted(p: Pair<Float,Float>)=p.first in width/2..rect.width-width/2 &&
            p.second in width/2..rect.height-width/2
        if(callout.any { !admitted(it) }) fail("Callout extends beyond annotation appearance")
        val ending=d.getNameAsString(key("LE"),"None")
        val endpoint=if(callout.isNotEmpty()) PdfCalloutEnding.geometry(ending,callout[0],callout[1],width) else null
        if(endpoint!=null && (!admitted(endpoint.shaftStart) || endpoint.extent.any { !admitted(it) }))
            fail("Callout endpoint exceeds annotation appearance")
        val padding=maxOf(2f,width*2)
        val align=d.getInt(key("Q"),0)
        if(align !in 0..2) fail("Unsupported FreeText alignment")
        val default=PdfRichFreeText.Style(typeface,size,color,align)
        val richXml=if(d.containsKey(key("RC"))) parseRichContent(d.getDictionaryObject(key("RC"))) else null
        val ds=if(richXml!=null && d.containsKey(key("DS"))) d.getString(key("DS")) ?: fail("Invalid rich default style") else null
        val plan=prepareTextLayout(document,text,richXml,ds,default,boxW-2*padding,boxH-2*padding)
        val appearance=PDAppearanceStream(document).apply {
            resources=PDResources()
            bBox=PDRectangle(rect.width,rect.height)
        }
        PDAppearanceContentStream(appearance,true).use { cs ->
            val opacity=d.getFloat(key("CA"),1f)
            if(opacity<1f) cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply {
                setNonStrokingAlphaConstant(opacity);setStrokingAlphaConstant(opacity)
            })
            if(callout.isNotEmpty()) {
                paintInk(cs,color,true);cs.setLineWidth(width)
                if(dash!=null) cs.setLineDashPattern(dash,0f)
                val start=endpoint?.shaftStart ?: callout.first()
                cs.moveTo(start.first,start.second)
                for(p in callout.drop(1)) cs.lineTo(p.first,p.second)
                cs.stroke()
                if(endpoint!=null && endpoint.extent.isNotEmpty()) {
                    if(dash!=null) cs.setLineDashPattern(floatArrayOf(),0f)
                    val circle=endpoint.circle
                    if(circle!=null) {
                        val (cx,cy)=callout.first()
                        val k=circle*0.55228475f
                        cs.moveTo(cx+circle,cy)
                        cs.curveTo(cx+circle,cy+k,cx+k,cy+circle,cx,cy+circle)
                        cs.curveTo(cx-k,cy+circle,cx-circle,cy+k,cx-circle,cy)
                        cs.curveTo(cx-circle,cy-k,cx-k,cy-circle,cx,cy-circle)
                        cs.curveTo(cx+k,cy-circle,cx+circle,cy-k,cx+circle,cy)
                    } else {
                        cs.moveTo(endpoint.extent.first().first,endpoint.extent.first().second)
                        for(p in endpoint.extent.drop(1)) cs.lineTo(p.first,p.second)
                    }
                    if(endpoint.closed) {
                        cs.closePath()
                        val interior=d.getDictionaryObject(key("IC")) as? COSArray
                        val fill=if(interior!=null && interior.size()>0)
                            (0 until interior.size()).map { num(interior.getObject(it)) }
                            else if(ending=="ClosedArrow" || ending=="RClosedArrow") color else null
                        if(fill!=null) { paintInk(cs,fill,false);cs.fillAndStroke() } else cs.stroke()
                    } else cs.stroke()
                }
            }
            // /Rotate is counterclockwise in the local annotation frame;
            // keep the saved page rectangle and paint within its bounds.
            when(rotation) {
                90 -> cs.transform(com.tom_roush.pdfbox.util.Matrix(0f,1f,-1f,0f,rect.width,0f))
                180 -> cs.transform(com.tom_roush.pdfbox.util.Matrix(-1f,0f,0f,-1f,rect.width,rect.height))
                270 -> cs.transform(com.tom_roush.pdfbox.util.Matrix(0f,-1f,1f,0f,0f,rect.height))
            }
            val background=d.getDictionaryObject(key("C")) as? COSArray
            if(background!=null && background.size()>0) {
                paintInk(cs,(0 until background.size()).map { num(background.getObject(it)) },false)
                cs.addRect(boxX,boxY,boxW,boxH);cs.fill()
            }
            if(width>0f) {
                paintInk(cs,color,true);cs.setLineWidth(width)
                if(dash!=null) cs.setLineDashPattern(dash,0f)
                cs.addRect(boxX+width/2,boxY+width/2,boxW-width,boxH-width);cs.stroke()
            }
            paintTextLayout(document,cs,plan,boxX,boxW,padding,boxY+boxH-padding)
        }
        annotation.appearance=PDAppearanceDictionary().apply { setNormalAppearance(appearance) }
    }

    private fun paintShapedParagraph(
        document: PDDocument,
        cs: PDAppearanceContentStream,
        lines: List<PdfContextualFreeText.Line>,
        boxX: Float,
        boxW: Float,
        padding: Float,
        startTop: Float
    ): Float {
        var top=startTop
        for(line in lines) {
            val x=boxX+when(line.style.align) {
                1 -> (boxW-line.width)/2
                2 -> boxW-padding-line.width
                else -> padding
            }
            line.draw(document,cs,x,top-(line.advanceHeight-line.pixelsHigh/4f)/2)
            top-=line.advanceHeight
        }
        return top
    }
}
