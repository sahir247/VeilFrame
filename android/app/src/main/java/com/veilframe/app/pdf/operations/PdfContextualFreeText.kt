package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextShaper
import androidx.annotation.RequiresApi
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayInputStream
import java.util.zip.DeflaterOutputStream
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor

/** Full embedded static TrueType face; native shaping with no system-font
 * substitution. Only shaped line strips are rasterized (288 dpi); logical
 * source Unicode remains in the same appearance as invisible text. */
@RequiresApi(31)
internal object PdfContextualFreeText {
    private const val SCALE=4f
    private const val MAX_FONT_BYTES=16*1024*1024
    private const val MAX_TOTAL_FONT_BYTES=32*1024*1024
    private const val MAX_LINES=512
    private const val MAX_SOURCE_CHARS=8192
    private const val MAX_PIXELS=16_000_000L
    private fun fail(message: String): Nothing=throw IOException(message)
    private fun readFont(font: PDType0Font, remainingBytes: Int): Pair<Font,Int> {
        val limit=minOf(MAX_FONT_BYTES,remainingBytes)
        if(limit<12) fail("Contextual FreeText aggregate font budget exhausted")
        if(!font.isEmbedded || font.isDamaged || font.isVertical)
            fail("Contextual FreeText requires an embedded horizontal font")
        val file=font.fontDescriptor?.fontFile2 ?: fail("Contextual FreeText requires embedded TrueType outlines")
        val bytes=file.createInputStream().use { input ->
            val out=ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true) {
                val n=input.read(buffer)
                if(n<0) break
                if(n==0 || n>limit-out.size()) fail("Embedded shaping font exceeds byte budget")
                out.write(buffer,0,n)
            }
            out.toByteArray()
        }
        validateSfnt(bytes)
        val buffer=ByteBuffer.allocateDirect(bytes.size).apply { put(bytes);flip() }
        return try { Font.Builder(buffer).build() to bytes.size }
        catch(e: Exception) { throw IOException("Cannot open embedded shaping font",e) }
    }

    /** Check the table directory before handing untrusted font bytes to the
     * native shaper. Android performs the detailed font validation. */
    internal fun validateSfnt(bytes: ByteArray) {
        if(bytes.size !in 12..MAX_FONT_BYTES) fail("Invalid embedded shaping font length")
        val b=ByteBuffer.wrap(bytes)
        if(b.int!=0x00010000) fail("Only static TrueType sfnt fonts are supported")
        val count=b.short.toInt() and 65535
        if(count !in 1..128 || 12+count*16>bytes.size) fail("Invalid font table directory")
        val tags=hashSetOf<String>()
        repeat(count) { i ->
            val at=12+i*16
            val tag=String(bytes,at,4,Charsets.US_ASCII)
            val offset=b.getInt(at+8).toLong() and 0xffffffffL
            val length=b.getInt(at+12).toLong() and 0xffffffffL
            if(!tags.add(tag) || offset<12+count*16 || offset>bytes.size || length>bytes.size-offset)
                fail("Invalid embedded font table bounds")
        }
        if(!tags.containsAll(setOf("head","maxp","cmap","hhea","hmtx","loca","glyf")) ||
            tags.any { it in setOf("fvar","CFF ","CFF2","COLR","CBDT","sbix","SVG ") })
            fail("Unsupported variable, color or non-TrueType shaping font")
    }

    // Native shaping produces coverage; do not approximate DeviceCMYK
    // inks through an RGB conversion. For a single solid ink, serialize
    // uniform four-component samples and the antialiased alpha soft mask.
    private fun cmykImage(document: PDDocument,bitmap: Bitmap,ink: List<Float>): PDImageXObject {
        if(ink.size!=4 || ink.any { !it.isFinite() || it !in 0f..1f } ||
            bitmap.width.toLong()*bitmap.height>2_000_000L) fail("Invalid contextual CMYK image")
        val w=bitmap.width;val h=bitmap.height
        val colors=ByteArray(w*4) { i -> (ink[i%4]*255f+0.5f).toInt().toByte() }
        val alpha=ByteArray(w)
        val row=IntArray(w)
        fun compressedRows(write: (DeflaterOutputStream)->Unit): ByteArray {
            val bytes=ByteArrayOutputStream()
            DeflaterOutputStream(bytes).use(write)
            return bytes.toByteArray()
        }
        val samples=compressedRows { out -> repeat(h) { out.write(colors) } }
        val mask=compressedRows { out ->
            for(y in 0 until h) {
                bitmap.getPixels(row,0,w,0,y,w,1)
                for(x in 0 until w) alpha[x]=(row[x] ushr 24).toByte()
                out.write(alpha)
            }
        }
        // The pinned Android artifact does not expose PDDeviceCMYK as a
        // compile-time type. Set the PDF image dictionary directly before
        // resource registration; never label four samples as DeviceRGB.
        val image=PDImageXObject(document).apply {
            width=w;height=h;bitsPerComponent=8
            cosObject.createRawOutputStream().use { it.write(samples) }
            cosObject.setItem(COSName.FILTER,COSName.FLATE_DECODE)
            cosObject.setItem(COSName.COLORSPACE,COSName.getPDFName("DeviceCMYK"))
        }
        val soft=PDImageXObject(document,ByteArrayInputStream(mask),COSName.FLATE_DECODE,
            w,h,8,PDDeviceGray.INSTANCE)
        image.cosObject.setItem(COSName.SMASK,soft)
        return image
    }

    private fun paintInk(cs: PDAppearanceContentStream,values: List<Float>,stroke: Boolean) {
        when(values.size) {
            1 -> if(stroke) cs.setStrokingColor(values[0]) else cs.setNonStrokingColor(values[0])
            3 -> if(stroke) cs.setStrokingColor(values[0],values[1],values[2])
                else cs.setNonStrokingColor(values[0],values[1],values[2])
            4 -> if(stroke) cs.setStrokingColor(values[0],values[1],values[2],values[3])
                else cs.setNonStrokingColor(values[0],values[1],values[2],values[3])
            else -> fail("Invalid FreeText ink")
        }
    }

    internal data class Segment(val face: Font,val paint: TextPaint,val ids: IntArray,
        val positions: FloatArray,val startX: Float,val endX: Float,val style: PdfRichFreeText.Style)
    internal data class VectorSegment(val font: PDType1Font,val text: String,val style: PdfRichFreeText.Style,
        val startX: Float,val endX: Float,val pdfWidth: Float)
    internal data class SearchTarget(val runs: List<PdfRichFreeText.Run>,val startX: Float,val endX: Float)
    internal class Line internal constructor(val runs: List<PdfRichFreeText.Run>,val style: PdfRichFreeText.Style,
        private val segments: List<Segment>,private val vectors: List<VectorSegment>,
        private val searchTargets: List<SearchTarget>,private val originX: Int,private val originY: Int,
        val pixelsWide: Int,val pixelsHigh: Int,val advanceHeight: Float,val paragraphIndex: Int) {
        val width: Float get()=pixelsWide/SCALE
        val hasVisibleContent: Boolean get()=segments.isNotEmpty() || vectors.any { it.text.isNotEmpty() }
        fun draw(document: PDDocument,cs: PDAppearanceContentStream,x: Float,top: Float) {
            if(segments.isEmpty() && vectors.isEmpty()) return
            val baseline=top+originY/SCALE
            if(segments.isNotEmpty()) {
                val bitmap=Bitmap.createBitmap(pixelsWide,pixelsHigh,Bitmap.Config.ARGB_8888)
                try {
                    val inks=segments.map { it.style.color }.distinct()
                    val layers=if(inks.any { it.size==4 } && inks.size>1)
                        segments.groupBy { it.style.color }.values.toList() else listOf(segments)
                    val occupied=if(layers.size>1) java.util.BitSet(pixelsWide*pixelsHigh) else null
                    var seen=false
                    var overlap=false
                    val built=mutableListOf<PDImageXObject>()
                    for(layer in layers) {
                        bitmap.eraseColor(Color.TRANSPARENT)
                        val canvas=Canvas(bitmap)
                        canvas.translate(-originX.toFloat(),-originY.toFloat())
                        for(segment in layer) {
                            if(segment.ids.isNotEmpty()) canvas.drawGlyphs(segment.ids,0,segment.positions,0,
                                segment.ids.size,segment.face,segment.paint)
                            val size=segment.style.size*SCALE
                            val stroke=Paint(segment.paint).apply { strokeWidth=size*.05f }
                            if(segment.style.underline) canvas.drawLine(segment.startX,size*.10f,segment.endX,size*.10f,stroke)
                            if(segment.style.strike) canvas.drawLine(segment.startX,-size*.30f,segment.endX,-size*.30f,stroke)
                        }
                        val row=IntArray(pixelsWide)
                        var layerSeen=false
                        for(y in 0 until pixelsHigh) {
                            bitmap.getPixels(row,0,pixelsWide,0,y,pixelsWide,1)
                            for(i in row.indices) if(row[i] ushr 24>0) {
                                if(i==0 || i==pixelsWide-1 || y==0 || y==pixelsHigh-1)
                                    fail("Shaped FreeText ink exceeds its admitted envelope")
                                val index=y*pixelsWide+i
                                if(occupied?.get(index)==true) overlap=true
                                occupied?.set(index)
                                layerSeen=true;seen=true
                            }
                        }
                        if(!layerSeen) continue // space-only runs have no ink
                        val cmyk=layer.first().style.color.takeIf { it.size==4 }
                        val image=if(cmyk!=null) cmykImage(document,bitmap,cmyk)
                            else LosslessFactory.createFromImage(document,bitmap)
                        image.cosObject.setBoolean(COSName.getPDFName("VFShapedAnnotation"),true)
                        built.add(image)
                    }
                    if(!seen) fail("Shaped FreeText produced no visible ink")
                    if(overlap) {
                        // Multiple DeviceCMYK-involved ink layers overlap pixel-wise:
                        // isolate inside a DeviceCMYK transparency group so blending
                        // happens in CMYK rather than direct overprint or RGB collapse.
                        val boxW=width;val boxH=pixelsHigh/SCALE
                        val group=PDFormXObject(document).apply {
                            resources=PDResources()
                            bBox=PDRectangle(boxW,boxH)
                            cosObject.setItem(COSName.getPDFName("Group"),COSDictionary().apply {
                                setName(COSName.TYPE,"Group")
                                setName(COSName.S,"Transparency")
                                setName(COSName.getPDFName("CS"),"DeviceCMYK")
                                setBoolean(COSName.getPDFName("I"),true)
                                setBoolean(COSName.getPDFName("K"),false)
                            })
                        }
                        PDPageContentStream(document,group,group.cosObject.createOutputStream(COSName.FLATE_DECODE)).use { gcs ->
                            for(image in built) gcs.drawImage(image,0f,0f,boxW,boxH)
                        }
                        cs.saveGraphicsState()
                        cs.transform(Matrix.getTranslateInstance(x,top-boxH))
                        cs.drawForm(group)
                        cs.restoreGraphicsState()
                    } else {
                        for(image in built) cs.drawImage(image,x,top-pixelsHigh/SCALE,width,pixelsHigh/SCALE)
                    }
                } finally { bitmap.recycle() }
            }
            for(v in vectors) {
                if(v.text.isEmpty()) continue
                val pdfX=x+(v.startX-originX)/SCALE
                paintInk(cs,v.style.color,false)
                cs.beginText();cs.setFont(v.font,v.style.size)
                cs.newLineAtOffset(pdfX,baseline)
                cs.showText(v.text);cs.endText()
                if(v.style.underline || v.style.strike) {
                    paintInk(cs,v.style.color,true)
                    cs.setLineDashPattern(floatArrayOf(),0f)
                    cs.setLineWidth(v.style.size*0.05f)
                    if(v.style.underline) {
                        val yLine=baseline-v.style.size*0.10f
                        cs.moveTo(pdfX,yLine);cs.lineTo(pdfX+v.pdfWidth,yLine);cs.stroke()
                    }
                    if(v.style.strike) {
                        val yLine=baseline+v.style.size*0.30f
                        cs.moveTo(pdfX,yLine);cs.lineTo(pdfX+v.pdfWidth,yLine);cs.stroke()
                    }
                }
            }
            if(segments.isNotEmpty()) {
                // Logical source order, independent of visual bidi order.
                // Fit invisible glyph advances to the admitted target width,
                // omitting Base-14 runs already drawn as searchable vector text.
                val targets=if(vectors.isEmpty()) {
                    listOf(SearchTarget(runs,originX.toFloat(),originX.toFloat()+pixelsWide))
                } else searchTargets
                for(target in targets) {
                    val targetW=(target.endX-target.startX)/SCALE
                    val logicalWidth=target.runs.sumOf { PdfRichFreeText.width(it).toDouble() }.toFloat()
                    if(!logicalWidth.isFinite() || logicalWidth<=0f || !targetW.isFinite() || targetW<=0f)
                        fail("Invalid contextual logical width")
                    cs.saveGraphicsState()
                    cs.beginText()
                    cs.setRenderingMode(RenderingMode.NEITHER)
                    cs.setTextMatrix(Matrix(targetW/logicalWidth,0f,0f,1f,
                        x+(target.startX-originX)/SCALE,baseline))
                    for(run in target.runs) {
                        cs.setFont(run.style.font,run.style.size)
                        cs.showText(run.text)
                    }
                    cs.endText()
                    cs.restoreGraphicsState()
                }
            }
        }
    }

    private data class Face(val font: Font,val typeface: Typeface)
    private fun base14Typeface(font: PDType1Font): Typeface {
        val name=font.name
        val family=when {
            name.startsWith("Times") || name.startsWith("Ti") -> Typeface.SERIF
            name.startsWith("Courier") || name.startsWith("Co") -> Typeface.MONOSPACE
            else -> Typeface.SANS_SERIF
        }
        val bold="Bold" in name || "Bo" in name || "BI" in name || "BO" in name
        val italic="Italic" in name || "Oblique" in name || "It" in name || "Ob" in name || "BI" in name || "BO" in name
        val style=(if(bold) Typeface.BOLD else 0) or (if(italic) Typeface.ITALIC else 0)
        return Typeface.create(family,style)
    }
    private fun mirrorAscii(text: String): String {
        val sb=StringBuilder(text.length)
        for(ch in text) sb.append(when(ch) {
            '(' -> ')'; ')' -> '('
            '[' -> ']'; ']' -> '['
            '{' -> '}'; '}' -> '{'
            '<' -> '>'; '>' -> '<'
            else -> ch
        })
        return sb.toString()
    }
    private class ExactSpan(private val face: Face,private val style: PdfRichFreeText.Style):
        android.text.style.MetricAffectingSpan() {
        private fun apply(p: TextPaint) {
            p.typeface=face.typeface;p.textSize=style.size*SCALE
            p.isFakeBoldText=false;p.textSkewX=0f;p.textScaleX=1f
            val c=style.color
            fun channel(i: Int)=(c[if(c.size==1) 0 else i]*255f+0.5f).toInt().coerceIn(0,255)
            p.color=if(c.size==4) Color.BLACK else Color.rgb(channel(0),channel(1),channel(2))
        }
        override fun updateDrawState(tp: TextPaint)=apply(tp)
        override fun updateMeasureState(tp: TextPaint)=apply(tp)
    }
    private class VectorSpan(private val typeface: Typeface,private val style: PdfRichFreeText.Style,
        private val scaleX: Float): android.text.style.MetricAffectingSpan() {
        private fun apply(p: TextPaint) {
            p.typeface=typeface;p.textSize=style.size*SCALE
            p.isFakeBoldText=false;p.textSkewX=0f;p.textScaleX=scaleX
        }
        override fun updateDrawState(tp: TextPaint)=apply(tp)
        override fun updateMeasureState(tp: TextPaint)=apply(tp)
    }

    fun prepare(lines: List<PdfRichFreeText.Line>,fallback: PdfRichFreeText.Style,
        width: Float,height: Float,paragraphIndices: List<Int> = lines.indices.toList()): List<Line> {
        if(!width.isFinite() || !height.isFinite() || width !in 4f..2048f || height !in 4f..2048f)
            fail("Contextual FreeText box exceeds shaping budget")
        if(lines.size !in 1..MAX_LINES) fail("Contextual FreeText paragraph budget exceeded")
        if(paragraphIndices.size!=lines.size || paragraphIndices.any { it<0 } ||
            paragraphIndices.distinct().size!=lines.size) fail("Invalid contextual paragraph mapping")
        var sourceChars=0
        var sourceRuns=0
        for(line in lines) {
            if(line.runs.size>MAX_SOURCE_CHARS-sourceRuns) fail("Contextual FreeText source run budget exceeded")
            sourceRuns+=line.runs.size
            for(run in line.runs) {
                if(run.text.length>MAX_SOURCE_CHARS-sourceChars) fail("Contextual FreeText source character budget exceeded")
                sourceChars+=run.text.length
            }
        }
        var fontBytes=0
        val faces=java.util.IdentityHashMap<PDType0Font,Face>()
        fun validateInk(style: PdfRichFreeText.Style) {
            if(style.color.size !in setOf(1,3,4) || style.color.any { !it.isFinite() || it !in 0f..1f })
                fail("Invalid contextual FreeText ink")
        }
        fun face(style: PdfRichFreeText.Style): Face {
            validateInk(style)
            val pdfFont=style.font as? PDType0Font ?: fail("Contextual FreeText needs author-embedded fonts")
            return faces[pdfFont] ?: run {
                if(faces.size>=8) fail("Contextual FreeText font count exceeds budget")
                val (font,bytes)=readFont(pdfFont,MAX_TOTAL_FONT_BYTES-fontBytes)
                fontBytes+=bytes
                Face(font,Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setStyle(font.style).build())
                    .also { faces[pdfFont]=it }
            }
        }
        val result=mutableListOf<Line>()
        var pixels=0L
        var usedHeight=0f
        for((index,line) in lines.withIndex()) {
            val source=line.runs.filter { it.text.isNotEmpty() }
            val value=source.joinToString("") { it.text }
            val paragraph=(line.paragraphStyle ?: source.firstOrNull()?.style ?: fallback).copy(align=line.align)
            if(line.align !in 0..3) fail("Unsupported contextual FreeText alignment")
            if(value.isBlank()) {
                val h=paragraph.lineHeight?.points(paragraph.size) ?: paragraph.size*1.2f
                if(!h.isFinite() || h<paragraph.size || h>720f) fail("Invalid contextual blank line height")
                if(result.size>=MAX_LINES || h>height-usedHeight)
                    fail("Contextual FreeText blank line exceeds visible box or line budget")
                usedHeight+=h
                result.add(Line(emptyList(),paragraph,emptyList(),emptyList(),emptyList(),0,0,0,0,h,paragraphIndices[index]))
                continue
            }
            // A formatting boundary inside a grapheme cannot be mapped to
            // one exact face without changing the author's character cluster.
            val graphemes=android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
            graphemes.setText(value)
            val attributed=android.text.SpannableStringBuilder()
            data class Span(val start: Int,val end: Int,val run: PdfRichFreeText.Run,
                val face: Face?,val vectorFont: PDType1Font?,val vectorTypeface: Typeface?) {
                val isVector: Boolean get()=vectorFont!=null
            }
            val tokenRegex=Regex(" +|[^ ]+")
            val scratch=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
            val spans=source.map { run ->
                val start=attributed.length
                if(!graphemes.isBoundary(start)) fail("FreeText style divides a grapheme cluster")
                PdfRichFreeText.width(run)
                validateInk(run.style)
                attributed.append(run.text)
                val end=attributed.length
                when(val f=run.style.font) {
                    is PDType0Font -> {
                        val loaded=face(run.style)
                        attributed.setSpan(ExactSpan(loaded,run.style),start,end,
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        Span(start,end,run,loaded,null,null)
                    }
                    is PDType1Font -> {
                        val tf=base14Typeface(f)
                        scratch.typeface=tf;scratch.textSize=run.style.size*SCALE
                        scratch.isFakeBoldText=false;scratch.textSkewX=0f;scratch.textScaleX=1f
                        for(match in tokenRegex.findAll(run.text)) {
                            val tok=match.value
                            val pdfW=PdfRichFreeText.width(run.copy(text=tok))*SCALE
                            val androidW=scratch.measureText(tok)
                            val sx=if(pdfW>0f && androidW>0f) (pdfW/androidW).coerceIn(0.1f,10f) else 1f
                            attributed.setSpan(VectorSpan(tf,run.style,sx),start+match.range.first,
                                start+match.range.last+1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        Span(start,end,run,null,f,tf)
                    }
                    else -> fail("Unsupported FreeText font")
                }
            }
            val baseTypeface=spans.firstNotNullOfOrNull { it.face?.typeface } ?: spans.first().vectorTypeface
            val base=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize=paragraph.size*SCALE
                typeface=baseTypeface
            }
            val hasAnyVector=spans.any { it.isVector }
            val rtl=TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(value,0,value.length)
            val dir=if(rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR
            // Leave a small raster envelope for actual glyph ink overhang.
            val paragraphBidi=if(line.align==3 || hasAnyVector) java.text.Bidi(value,if(rtl)
                java.text.Bidi.DIRECTION_RIGHT_TO_LEFT else java.text.Bidi.DIRECTION_LEFT_TO_RIGHT) else null
            val layoutWidth=(width*SCALE).toInt()-if(line.align==3) 12 else 0
            if(layoutWidth<4) fail("Contextual FreeText justification box too narrow")
            val layout=StaticLayout.Builder.obtain(attributed,0,attributed.length,base,layoutWidth)
                .setTextDirection(dir).setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()
            if(layout.lineCount !in 1..MAX_LINES || layout.lineCount>MAX_LINES-result.size)
                fail("Contextual FreeText line budget exceeded")
            for(i in 0 until layout.lineCount) {
                val from=layout.getLineStart(i);val to=layout.getLineEnd(i)
                if(!graphemes.isBoundary(from) || !graphemes.isBoundary(to)) fail("FreeText wrap divides a grapheme")
                val text=attributed.subSequence(from,to)
                if(text.isBlank()) fail("Unsupported blank wrapped shaping line")
                val pieces=spans.mapNotNull { sp ->
                    val lo=maxOf(from,sp.start);val hi=minOf(to,sp.end)
                    if(hi<=lo) null else sp.run.copy(text=value.substring(lo,hi))
                }
                pieces.forEach { PdfRichFreeText.width(it) }
                val shapedInks=pieces.filter { it.style.font is PDType0Font }.map { it.style.color }.distinct()
                val layerCount=if(shapedInks.any { it.size==4 }) maxOf(1,shapedInks.size) else 1
                if(layerCount>8) fail("Contextual ink layer count exceeds budget")
                val lineHasVector=spans.any { it.isVector && maxOf(from,it.start)<minOf(to,it.end) }
                val justified=line.align==3 && i<layout.lineCount-1
                val covered=BooleanArray(to-from)
                // Justify ordinary inter-word spaces using the resolved
                // paragraph bidi levels. Shape whole words with a uniform
                // resolved level; reject words containing internal level changes.
                val lineBidi=if(justified || lineHasVector) requireNotNull(paragraphBidi).createLineBidi(from,to) else null
                val chunks=if(justified) {
                    val visible=text.toString().trimEnd(' ')
                    val scripts=setOf(Character.UnicodeScript.LATIN,Character.UnicodeScript.GREEK,
                        Character.UnicodeScript.CYRILLIC,Character.UnicodeScript.ARABIC,
                        Character.UnicodeScript.HEBREW,Character.UnicodeScript.DEVANAGARI,
                        Character.UnicodeScript.BENGALI,Character.UnicodeScript.COMMON,
                        Character.UnicodeScript.INHERITED)
                    if(visible.isEmpty() || visible.startsWith(' ') || "  " in visible ||
                        text.length-visible.length>1 || text.any { it.isWhitespace() && it!=' ' } ||
                        pieces.any { it.style.underline || it.style.strike } ||
                        visible.codePoints().anyMatch { cp -> Character.UnicodeScript.of(cp) !in scripts ||
                            Character.getType(cp)==Character.FORMAT.toInt() && cp !in setOf(0x200c,0x200d) } ||
                        to<value.length && value[to-1]!=' ' && value[to]!=' ')
                        fail("Unsupported contextual justified line boundary, style or direction")
                    for(k in text.indices) if(text[k]==' ') covered[k]=true
                    Regex("[^ ]+").findAll(visible).map { match ->
                        val range=match.range
                        val bidi=requireNotNull(lineBidi)
                        val level=bidi.getLevelAt(range.first)
                        if(range.any { bidi.getLevelAt(it)!=level })
                            fail("Contextual justification word contains mixed bidi levels")
                        range
                    }.toList()
                } else listOf(text.indices)
                var glyphCount=0
                var left=if(justified || lineHasVector) 0f else if(rtl) -layout.getLineWidth(i) else 0f
                var right=if(justified || lineHasVector || rtl) 0f else layout.getLineWidth(i)
                var top=0f;var bottom=0f
                val bounds=RectF()
                fun shapeSlice(sliceStart: Int,sliceEnd: Int,sliceDir: android.text.TextDirectionHeuristic,
                    outSegments: MutableList<Segment>) {
                    val word=text.subSequence(sliceStart,sliceEnd)
                    TextShaper.shapeText(word,0,word.length,sliceDir,base) { start,count,shaped,paint ->
                        if(start<0 || count<=0 || count>word.length-start) fail("Invalid shaped source range")
                        val relative=sliceStart+start
                        val absolute=from+relative
                        val sp=spans.firstOrNull { !it.isVector && absolute>=it.start && absolute+count<=it.end }
                            ?: fail("Shaped run crosses saved style boundary")
                        val font=requireNotNull(sp.face).font
                        for(k in relative until relative+count) {
                            if(covered[k]) fail("Duplicate shaped source range")
                            covered[k]=true
                        }
                        val stable=TextPaint(paint)
                        val advance=shaped.advance
                        val x0=shaped.offsetX
                        val x1=x0+advance
                        if(!advance.isFinite() || advance<0f || !x0.isFinite() || !x1.isFinite() ||
                            stable.isFakeBoldText || stable.textSkewX!=0f ||
                            kotlin.math.abs(stable.textScaleX-1f)>.01f ||
                            kotlin.math.abs(stable.textSize-sp.run.style.size*SCALE)>.01f)
                            fail("Invalid or synthetic shaped font metrics: adv=$advance x0=$x0 x1=$x1 fakeBold=${stable.isFakeBoldText} skew=${stable.textSkewX} scaleX=${stable.textScaleX} size=${stable.textSize} expected=${sp.run.style.size*SCALE}")
                        top=minOf(top,stable.fontMetrics.ascent);bottom=maxOf(bottom,stable.fontMetrics.descent)
                        if(sp.run.style.underline) bottom=maxOf(bottom,stable.textSize*.15f)
                        if(sp.run.style.strike) top=minOf(top,-stable.textSize*.35f)
                        val n=shaped.glyphCount()
                        if(n<0 || n>16384-glyphCount) fail("Contextual glyph budget exceeded")
                        glyphCount+=n
                        val ids=IntArray(n);val positions=FloatArray(n*2)
                        for(j in 0 until n) {
                            val actual=shaped.getFont(j)
                            val id=shaped.getGlyphId(j)
                            val x=shaped.getGlyphX(j);val y=shaped.getGlyphY(j)
                            if(actual.sourceIdentifier!=font.sourceIdentifier || actual.ttcIndex!=font.ttcIndex ||
                                actual.style!=font.style || id==0 || !x.isFinite() || !y.isFinite())
                                fail("Missing embedded contextual glyph or substituted font")
                            ids[j]=id;positions[2*j]=x;positions[2*j+1]=y
                        }
                        outSegments.add(Segment(font,stable,ids,positions,x0,x1,sp.run.style))
                    }
                }
                fun embeddedRunsFor(absFrom: Int,absTo: Int): List<PdfRichFreeText.Run> =
                    spans.mapNotNull { sp ->
                        if(sp.isVector) null else {
                            val lo=maxOf(absFrom,sp.start);val hi=minOf(absTo,sp.end)
                            if(hi<=lo) null else sp.run.copy(text=value.substring(lo,hi))
                        }
                    }
                val segments: List<Segment>
                val vectors: List<VectorSegment>
                val searchTargets: List<SearchTarget>
                if(!lineHasVector) {
                    val groups=mutableListOf<List<Segment>>()
                    for(chunk in chunks) {
                        val group=mutableListOf<Segment>()
                        val wordDirection=if(lineBidi==null) dir else if(lineBidi.getLevelAt(chunk.first)%2==0)
                            TextDirectionHeuristics.LTR else TextDirectionHeuristics.RTL
                        shapeSlice(chunk.first,chunk.last+1,wordDirection,group)
                        if(group.isEmpty()) fail("Missing shaped contextual word")
                        groups.add(group)
                    }
                    vectors=emptyList()
                    searchTargets=emptyList()
                    segments=if(justified) {
                        val origins=groups.map { group -> group.minOf { it.startX } }
                        val widths=groups.mapIndexed { index,group ->
                            (group.maxOf { it.endX }-origins[index]).also {
                                if(!it.isFinite() || it<=0f) fail("Invalid contextual word advance")
                            }
                        }
                        val gaps=chunks.dropLast(1).map { chunk ->
                            val space=chunk.last+1
                            if(space>=text.length || text[space]!=' ') fail("Invalid contextual gap")
                            Layout.getDesiredWidth(text,space,space+1,base).also {
                                if(!it.isFinite() || it<=0f) fail("Invalid contextual space advance")
                            }
                        }
                        val natural=widths.sum()+gaps.sum()
                        val extra=if(gaps.isEmpty()) 0f else (layoutWidth-natural)/gaps.size
                        if(!natural.isFinite() || natural>layoutWidth || !extra.isFinite() || extra<0f || extra>SCALE*144f)
                            fail("Contextual justification exceeds line or spacing budget")
                        var cursor=0f
                        // Include the inter-word spaces in the bidi reordering,
                        // otherwise a mixed RTL/LTR line can move a styled gap
                        // to the wrong visual boundary.
                        val bidi=requireNotNull(lineBidi)
                        val tokenCount=groups.size*2-1
                        val levels=ByteArray(tokenCount) { token ->
                            val offset=if(token%2==0) chunks[token/2].first else chunks[token/2].last+1
                            bidi.getLevelAt(offset).toByte()
                        }
                        val order=Array<Any>(tokenCount) { it }
                        java.text.Bidi.reorderVisually(levels,0,order,0,tokenCount)
                        val placed=mutableListOf<Segment>()
                        for(tokenValue in order) {
                            val token=tokenValue as Int
                            val index=token/2
                            if(token%2!=0) { cursor+=gaps[index]+extra;continue }
                            val shift=cursor-origins[index]
                            for(segment in groups[index]) {
                                val positions=segment.positions.copyOf()
                                for(k in positions.indices step 2) positions[k]+=shift
                                placed.add(segment.copy(positions=positions,startX=segment.startX+shift,
                                    endX=segment.endX+shift))
                            }
                            cursor+=widths[index]
                        }
                        right=cursor
                        placed
                    } else groups.flatten()
                } else {
                    data class Slice(val start: Int,val end: Int,val span: Span,val level: Int)
                    val bidi=requireNotNull(lineBidi)
                    fun splitSlices(rangeStart: Int,rangeEnd: Int): List<Slice> {
                        val out=mutableListOf<Slice>()
                        var pos=rangeStart
                        while(pos<rangeEnd) {
                            val abs=from+pos
                            val sp=spans.first { abs>=it.start && abs<it.end }
                            val lvl=bidi.getLevelAt(pos)
                            var endPos=pos+1
                            while(endPos<rangeEnd) {
                                val nextAbs=from+endPos
                                val nextSp=spans.first { nextAbs>=it.start && nextAbs<it.end }
                                val nextLvl=bidi.getLevelAt(endPos)
                                if(nextLvl!=lvl || sp.isVector!=nextSp.isVector || (sp.isVector && nextSp!==sp)) break
                                endPos++
                            }
                            out.add(Slice(pos,endPos,sp,lvl))
                            pos=endPos
                        }
                        return out
                    }
                    fun layoutRange(rangeStart: Int,rangeEnd: Int): Pair<Float,Triple<List<Segment>,List<VectorSegment>,List<SearchTarget>>> {
                        val slices=splitSlices(rangeStart,rangeEnd)
                        val levels=ByteArray(slices.size) { slices[it].level.toByte() }
                        val order=Array<Any>(slices.size) { it }
                        if(slices.size>1) java.text.Bidi.reorderVisually(levels,0,order,0,slices.size)
                        val segs=mutableListOf<Segment>()
                        val vecs=mutableListOf<VectorSegment>()
                        val targs=mutableListOf<SearchTarget>()
                        var cursor=0f
                        for(v in order) {
                            val sl=slices[v as Int]
                            if(sl.span.isVector) {
                                for(k in sl.start until sl.end) {
                                    if(covered[k]) fail("Duplicate Base14 source range")
                                    covered[k]=true
                                }
                                val raw=value.substring(from+sl.start,from+sl.end)
                                val visual=if(sl.level%2==1) mirrorAscii(raw) else raw
                                val pdfW=PdfRichFreeText.width(sl.span.run.copy(text=visual))*SCALE
                                val font=requireNotNull(sl.span.vectorFont)
                                val desc=font.fontDescriptor ?: fail("Missing FreeText font metrics")
                                val asc=desc.ascent/1000f;val dsc=-desc.descent/1000f
                                if(!asc.isFinite() || !dsc.isFinite() || kotlin.math.abs(asc)>10f || kotlin.math.abs(dsc)>10f)
                                    fail("Invalid FreeText font metrics")
                                top=minOf(top,-maxOf(0.8f,asc)*sl.span.run.style.size*SCALE)
                                bottom=maxOf(bottom,maxOf(0.25f,dsc)*sl.span.run.style.size*SCALE)
                                if(sl.span.run.style.underline) bottom=maxOf(bottom,sl.span.run.style.size*SCALE*.15f)
                                if(sl.span.run.style.strike) top=minOf(top,-sl.span.run.style.size*SCALE*.35f)
                                left=minOf(left,cursor);right=maxOf(right,cursor+pdfW)
                                vecs.add(VectorSegment(font,visual,sl.span.run.style,cursor,cursor+pdfW,pdfW/SCALE))
                                cursor+=pdfW
                            } else {
                                val sliceDir=if(sl.level%2==0) TextDirectionHeuristics.LTR else TextDirectionHeuristics.RTL
                                val local=mutableListOf<Segment>()
                                shapeSlice(sl.start,sl.end,sliceDir,local)
                                if(local.isEmpty()) fail("Missing shaped contextual slice")
                                val segOrigin=local.minOf { it.startX }
                                val segEnd=local.maxOf { it.endX }
                                val segW=segEnd-segOrigin
                                val shift=cursor-segOrigin
                                for(segment in local) {
                                    val positions=segment.positions.copyOf()
                                    for(k in positions.indices step 2) positions[k]+=shift
                                    segs.add(segment.copy(positions=positions,startX=segment.startX+shift,
                                        endX=segment.endX+shift))
                                }
                                val runsSlice=embeddedRunsFor(from+sl.start,from+sl.end)
                                if(runsSlice.any { it.text.isNotEmpty() } && segW>0f)
                                    targs.add(SearchTarget(runsSlice,cursor,cursor+segW))
                                cursor+=segW
                            }
                        }
                        return cursor to Triple(segs,vecs,targs)
                    }
                    if(justified) {
                        val wordData=chunks.map { chunk -> layoutRange(chunk.first,chunk.last+1) }
                        val widths=wordData.map { (w,_) ->
                            w.also { if(!it.isFinite() || it<=0f) fail("Invalid contextual word advance") }
                        }
                        val gaps=chunks.dropLast(1).map { chunk ->
                            val space=chunk.last+1
                            if(space>=text.length || text[space]!=' ') fail("Invalid contextual gap")
                            val sp=spans.first { from+space>=it.start && from+space<it.end }
                            (if(sp.isVector) PdfRichFreeText.width(sp.run.copy(text=" "))*SCALE
                            else Layout.getDesiredWidth(text,space,space+1,base)).also {
                                if(!it.isFinite() || it<=0f) fail("Invalid contextual space advance")
                            }
                        }
                        val natural=widths.sum()+gaps.sum()
                        val extra=if(gaps.isEmpty()) 0f else (layoutWidth-natural)/gaps.size
                        if(!natural.isFinite() || natural>layoutWidth || !extra.isFinite() || extra<0f || extra>SCALE*144f)
                            fail("Contextual justification exceeds line or spacing budget")
                        val tokenCount=wordData.size*2-1
                        val levels=ByteArray(tokenCount) { token ->
                            val offset=if(token%2==0) chunks[token/2].first else chunks[token/2].last+1
                            bidi.getLevelAt(offset).toByte()
                        }
                        val order=Array<Any>(tokenCount) { it }
                        java.text.Bidi.reorderVisually(levels,0,order,0,tokenCount)
                        val placedSegs=mutableListOf<Segment>()
                        val placedVecs=mutableListOf<VectorSegment>()
                        val placedTargs=mutableListOf<SearchTarget>()
                        var cursor=0f
                        for(tokenValue in order) {
                            val token=tokenValue as Int
                            val idx=token/2
                            if(token%2!=0) { cursor+=gaps[idx]+extra;continue }
                            val (_,triple)=wordData[idx]
                            val shift=cursor
                            for(segment in triple.first) {
                                val positions=segment.positions.copyOf()
                                for(k in positions.indices step 2) positions[k]+=shift
                                placedSegs.add(segment.copy(positions=positions,startX=segment.startX+shift,
                                    endX=segment.endX+shift))
                            }
                            for(v in triple.second) {
                                placedVecs.add(v.copy(startX=v.startX+shift,endX=v.endX+shift))
                            }
                            for(t in triple.third) {
                                placedTargs.add(t.copy(startX=t.startX+shift,endX=t.endX+shift))
                            }
                            cursor+=widths[idx]
                        }
                        right=cursor
                        segments=placedSegs;vectors=placedVecs;searchTargets=placedTargs
                    } else {
                        val renderEnd=if(i<layout.lineCount-1 && text.endsWith(' ') && text.length>1) text.length-1 else text.length
                        for(k in renderEnd until text.length) covered[k]=true
                        val (totalW,triple)=layoutRange(0,renderEnd)
                        right=maxOf(right,totalW)
                        segments=triple.first;vectors=triple.second;searchTargets=triple.third
                    }
                }
                // Validate the actual shifted ink envelope, not the logical
                // word widths or the unpositioned native glyph bounds.
                for(segment in segments) {
                    left=minOf(left,segment.startX);right=maxOf(right,segment.endX)
                    for(j in segment.ids.indices) {
                        val x=segment.positions[2*j];val y=segment.positions[2*j+1]
                        segment.face.getGlyphBounds(segment.ids[j],segment.paint,bounds)
                        if(!listOf(x,y,bounds.left,bounds.right,bounds.top,bounds.bottom).all { it.isFinite() })
                            fail("Invalid shaped glyph bounds")
                        if(!bounds.isEmpty) {
                            left=minOf(left,x+bounds.left);right=maxOf(right,x+bounds.right)
                            top=minOf(top,y+bounds.top);bottom=maxOf(bottom,y+bounds.bottom)
                        }
                    }
                }
                for(v in vectors) {
                    left=minOf(left,v.startX);right=maxOf(right,v.endX)
                }
                if((glyphCount==0 && vectors.all { it.text.isBlank() }) || covered.any { !it } ||
                    !listOf(left,right,top,bottom).all { it.isFinite() && kotlin.math.abs(it)<32768f })
                    fail("Incomplete or unbounded contextual glyph result")
                val padPx=if(segments.isEmpty()) 0f else 3f
                val x0=floor(left-padPx).toInt();val y0=floor(top-padPx).toInt()
                val w=(ceil(right+padPx).toInt()-x0).coerceAtLeast(1)
                val h=(ceil(bottom+padPx).toInt()-y0).coerceAtLeast(1)
                val count=w.toLong()*h
                val natural=h/SCALE
                val lineHeight=paragraph.lineHeight?.points(paragraph.size) ?: natural
                if(w !in 1..8192 || h !in 1..8192 || (segments.isNotEmpty() && (count>2_000_000 || count*layerCount>MAX_PIXELS-pixels)) ||
                    w/SCALE>width+0.02f || !lineHeight.isFinite() || lineHeight<natural || lineHeight>720f)
                    fail("Contextual FreeText ink or line spacing exceeds the visible box")
                if(lineHeight>height-usedHeight) fail("Contextual FreeText exceeds visible height")
                if(segments.isNotEmpty()) pixels+=count*layerCount
                usedHeight+=lineHeight
                val lineStyle=if(line.align==3) paragraph.copy(align=
                    if(rtl && (!justified || chunks.size==1)) 2 else 0) else paragraph
                result.add(Line(pieces,lineStyle,segments,vectors,searchTargets,x0,y0,w,h,lineHeight,paragraphIndices[index]))
            }
            if(usedHeight>height || result.size>MAX_LINES) fail("Contextual FreeText exceeds visible height")
        }
        if(usedHeight>height || result.size>MAX_LINES || result.none { it.hasVisibleContent })
            fail("Contextual FreeText has no admitted visible text")
        return result
    }
}
