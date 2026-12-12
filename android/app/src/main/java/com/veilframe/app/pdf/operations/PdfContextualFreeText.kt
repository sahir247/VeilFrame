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
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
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

    internal data class Segment(val face: Font,val paint: TextPaint,val ids: IntArray,
        val positions: FloatArray,val startX: Float,val endX: Float,val style: PdfRichFreeText.Style)
    internal class Line internal constructor(val runs: List<PdfRichFreeText.Run>,val style: PdfRichFreeText.Style,
        private val segments: List<Segment>,private val originX: Int,private val originY: Int,
        val pixelsWide: Int,val pixelsHigh: Int,val advanceHeight: Float,val paragraphIndex: Int) {
        val width: Float get()=pixelsWide/SCALE
        fun draw(document: PDDocument,cs: PDAppearanceContentStream,x: Float,top: Float) {
            if(segments.isEmpty()) return
            val bitmap=Bitmap.createBitmap(pixelsWide,pixelsHigh,Bitmap.Config.ARGB_8888)
            try {
                val inks=segments.map { it.style.color }.distinct()
                val layers=if(inks.any { it.size==4 } && inks.size>1)
                    segments.groupBy { it.style.color }.values.toList() else listOf(segments)
                val occupied=if(layers.size>1) java.util.BitSet(pixelsWide*pixelsHigh) else null
                var seen=false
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
                        if(occupied?.get(index)==true)
                            fail("Overlapping contextual inks require a color-managed transparency group")
                        occupied?.set(index)
                        layerSeen=true;seen=true
                    }
                }
                if(!layerSeen) continue // space-only runs have no ink
                val cmyk=layer.first().style.color.takeIf { it.size==4 }
                val image=if(cmyk!=null) cmykImage(document,bitmap,cmyk)
                    else LosslessFactory.createFromImage(document,bitmap)
                image.cosObject.setBoolean(COSName.getPDFName("VFShapedAnnotation"),true)
                cs.drawImage(image,x,top-pixelsHigh/SCALE,width,pixelsHigh/SCALE)
                }
                if(!seen) fail("Shaped FreeText produced no visible ink")
                // Logical source order, independent of visual bidi order.
                // Fit invisible glyph advances to the admitted line width.
                val logicalWidth=runs.sumOf { PdfRichFreeText.width(it).toDouble() }.toFloat()
                if(!logicalWidth.isFinite() || logicalWidth<=0f) fail("Invalid contextual logical width")
                cs.saveGraphicsState()
                cs.beginText()
                cs.setRenderingMode(RenderingMode.NEITHER)
                cs.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(width/logicalWidth,0f,0f,1f,
                    x,top+originY/SCALE))
                for(run in runs) {
                    cs.setFont(run.style.font,run.style.size)
                    cs.showText(run.text)
                }
                cs.endText()
                cs.restoreGraphicsState()
            } finally { bitmap.recycle() }
        }
    }

    private data class Face(val font: Font,val typeface: Typeface)
    private class ExactSpan(private val face: Face,private val style: PdfRichFreeText.Style):
        android.text.style.MetricAffectingSpan() {
        private fun apply(p: TextPaint) {
            p.typeface=face.typeface;p.textSize=style.size*SCALE
            p.isFakeBoldText=false;p.textSkewX=0f
            val c=style.color
            fun channel(i: Int)=(c[if(c.size==1) 0 else i]*255f+0.5f).toInt().coerceIn(0,255)
            p.color=if(c.size==4) Color.BLACK else Color.rgb(channel(0),channel(1),channel(2))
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
        fun face(style: PdfRichFreeText.Style): Face {
            if(style.color.size !in setOf(1,3,4) || style.color.any { !it.isFinite() || it !in 0f..1f })
                fail("Invalid contextual FreeText ink")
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
                result.add(Line(emptyList(),paragraph,emptyList(),0,0,0,0,h,paragraphIndices[index]))
                continue
            }
            // A formatting boundary inside a grapheme cannot be mapped to
            // one exact face without changing the author's character cluster.
            val graphemes=android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
            graphemes.setText(value)
            val attributed=android.text.SpannableStringBuilder()
            data class Span(val start: Int,val end: Int,val run: PdfRichFreeText.Run,val face: Face)
            val spans=source.map { run ->
                val start=attributed.length
                if(!graphemes.isBoundary(start)) fail("FreeText style divides a grapheme cluster")
                PdfRichFreeText.width(run)
                val f=face(run.style)
                attributed.append(run.text)
                val end=attributed.length
                attributed.setSpan(ExactSpan(f,run.style),start,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Span(start,end,run,f)
            }
            val base=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize=paragraph.size*SCALE
                typeface=spans.first().face.typeface
            }
            val rtl=TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(value,0,value.length)
            val dir=if(rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR
            // Leave a small raster envelope for actual glyph ink overhang.
            val paragraphBidi=if(line.align==3) java.text.Bidi(value,if(rtl)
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
                val inks=pieces.map { it.style.color }.distinct()
                val layerCount=if(inks.any { it.size==4 }) inks.size else 1
                if(layerCount>8) fail("Contextual ink layer count exceeds budget")
                val justified=line.align==3 && i<layout.lineCount-1
                val covered=BooleanArray(to-from)
                // Justify ordinary inter-word spaces using the resolved
                // paragraph bidi levels. Shape whole words with a uniform
                // resolved level; reject words containing internal level changes.
                val lineBidi=if(justified) requireNotNull(paragraphBidi).createLineBidi(from,to) else null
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
                val groups=mutableListOf<List<Segment>>()
                var glyphCount=0
                var left=if(justified) 0f else if(rtl) -layout.getLineWidth(i) else 0f
                var right=if(justified || rtl) 0f else layout.getLineWidth(i)
                var top=0f;var bottom=0f
                val bounds=RectF()
                for(chunk in chunks) {
                    val group=mutableListOf<Segment>()
                    val word=text.subSequence(chunk.first,chunk.last+1)
                    val wordDirection=if(lineBidi==null) dir else if(lineBidi.getLevelAt(chunk.first)%2==0)
                        TextDirectionHeuristics.LTR else TextDirectionHeuristics.RTL
                    TextShaper.shapeText(word,0,word.length,wordDirection,base) { start,count,shaped,paint ->
                    if(start<0 || count<=0 || count>word.length-start) fail("Invalid shaped source range")
                    val relative=chunk.first+start
                    val absolute=from+relative
                    val sp=spans.firstOrNull { absolute>=it.start && absolute+count<=it.end }
                        ?: fail("Shaped run crosses saved style boundary")
                    for(k in relative until relative+count) {
                        if(covered[k]) fail("Duplicate shaped source range")
                        covered[k]=true
                    }
                    val font=sp.face.font
                    val stable=TextPaint(paint)
                    val advance=shaped.advance
                    val x0=shaped.offsetX
                    val x1=x0+advance
                    if(!advance.isFinite() || advance<0f || !x0.isFinite() || !x1.isFinite() ||
                        stable.isFakeBoldText || stable.textSkewX!=0f ||
                        kotlin.math.abs(stable.textSize-sp.run.style.size*SCALE)>.01f)
                        fail("Invalid or synthetic shaped font metrics")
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
                    group.add(Segment(font,stable,ids,positions,x0,x1,sp.run.style))
                    }
                    if(group.isEmpty()) fail("Missing shaped contextual word")
                    groups.add(group)
                }
                val segments=if(justified) {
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
                if(glyphCount==0 || covered.any { !it } ||
                    !listOf(left,right,top,bottom).all { it.isFinite() && kotlin.math.abs(it)<32768f })
                    fail("Incomplete or unbounded contextual glyph result")
                val x0=floor(left-3f).toInt();val y0=floor(top-3f).toInt()
                val w=ceil(right+3f).toInt()-x0;val h=ceil(bottom+3f).toInt()-y0
                val count=w.toLong()*h
                val natural=h/SCALE
                val lineHeight=paragraph.lineHeight?.points(paragraph.size) ?: natural
                if(w !in 1..8192 || h !in 1..8192 || count>2_000_000 || count*layerCount>MAX_PIXELS-pixels ||
                    w/SCALE>width || !lineHeight.isFinite() || lineHeight<natural || lineHeight>720f)
                    fail("Contextual FreeText ink or line spacing exceeds the visible box")
                if(lineHeight>height-usedHeight) fail("Contextual FreeText exceeds visible height")
                pixels+=count*layerCount;usedHeight+=lineHeight
                val lineStyle=if(line.align==3) paragraph.copy(align=
                    if(rtl && (!justified || chunks.size==1)) 2 else 0) else paragraph
                result.add(Line(pieces,lineStyle,segments,x0,y0,w,h,lineHeight,paragraphIndices[index]))
            }
            if(usedHeight>height || result.size>MAX_LINES) fail("Contextual FreeText exceeds visible height")
        }
        if(usedHeight>height || result.size>MAX_LINES || result.none { it.pixelsWide>0 })
            fail("Contextual FreeText has no admitted visible text")
        return result
    }
}
