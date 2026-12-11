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
    private const val MAX_PIXELS=16_000_000L
    private fun fail(message: String): Nothing=throw IOException(message)
    private fun readFont(font: PDType0Font): Font {
        if(!font.isEmbedded || font.isDamaged || font.isVertical)
            fail("Contextual FreeText requires an embedded horizontal font")
        val file=font.fontDescriptor?.fontFile2 ?: fail("Contextual FreeText requires embedded TrueType outlines")
        val bytes=file.createInputStream().use { input ->
            val out=ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true) {
                val n=input.read(buffer)
                if(n<0) break
                if(n==0 || n>MAX_FONT_BYTES-out.size()) fail("Embedded shaping font exceeds byte budget")
                out.write(buffer,0,n)
            }
            out.toByteArray()
        }
        validateSfnt(bytes)
        val buffer=ByteBuffer.allocateDirect(bytes.size).apply { put(bytes);flip() }
        return try { Font.Builder(buffer).build() }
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

    private data class Glyph(val id: Int,val x: Float,val y: Float)
    internal class Line internal constructor(val text: String,val style: PdfRichFreeText.Style,
        private val face: Font?,private val paint: TextPaint?,private val ids: IntArray,
        private val positions: FloatArray,private val originX: Int,private val originY: Int,
        val pixelsWide: Int,val pixelsHigh: Int,val advanceHeight: Float) {
        val width: Float get()=pixelsWide/SCALE
        fun draw(document: PDDocument,cs: PDAppearanceContentStream,x: Float,top: Float) {
            if(text.isBlank()) return
            val bitmap=Bitmap.createBitmap(pixelsWide,pixelsHigh,Bitmap.Config.ARGB_8888)
            try {
                val canvas=Canvas(bitmap)
                canvas.translate(-originX.toFloat(),-originY.toFloat())
                canvas.drawGlyphs(ids,0,positions,0,ids.size,requireNotNull(face),requireNotNull(paint))
                val baseline=-originY.toFloat()
                val size=style.size*SCALE
                val stroke=Paint(requireNotNull(paint)).apply { strokeWidth=size*.05f }
                // Decoration ink is drawn within the same baseline-relative
                // image envelope, with a separate bound established in prepare.
                if(style.underline) canvas.drawLine(originX+2f,size*.10f,originX+pixelsWide-2f,size*.10f,stroke)
                if(style.strike) canvas.drawLine(originX+2f,-size*.30f,originX+pixelsWide-2f,-size*.30f,stroke)
                val row=IntArray(pixelsWide)
                var seen=false
                for(y in 0 until pixelsHigh) {
                    bitmap.getPixels(row,0,pixelsWide,0,y,pixelsWide,1)
                    for(i in row.indices) if(row[i] ushr 24>0) {
                        if(i==0 || i==pixelsWide-1 || y==0 || y==pixelsHigh-1)
                            fail("Shaped FreeText ink exceeds its admitted envelope")
                        seen=true
                    }
                }
                if(!seen) fail("Shaped FreeText produced no visible ink")
                val image=LosslessFactory.createFromImage(document,bitmap)
                image.cosObject.setBoolean(COSName.getPDFName("VFShapedAnnotation"),true)
                cs.drawImage(image,x,top-pixelsHigh/SCALE,width,pixelsHigh/SCALE)
                // Preserve source logical text using the exact saved PDF
                // font mapping, not the visual glyph order.
                cs.saveGraphicsState()
                cs.beginText()
                cs.setRenderingMode(RenderingMode.NEITHER)
                cs.setFont(style.font,style.size)
                cs.newLineAtOffset(x,top-baseline/SCALE)
                cs.showText(text)
                cs.endText()
                cs.restoreGraphicsState()
            } finally { bitmap.recycle() }
        }
    }

    fun prepare(lines: List<PdfRichFreeText.Line>,fallback: PdfRichFreeText.Style,
        width: Float,height: Float): List<Line> {
        if(!width.isFinite() || !height.isFinite() || width !in 4f..2048f || height !in 4f..2048f)
            fail("Contextual FreeText box exceeds shaping budget")
        val fonts=java.util.IdentityHashMap<PDType0Font,Font>()
        val result=mutableListOf<Line>()
        var pixels=0L
        var usedHeight=0f
        for(line in lines) {
            val value=line.runs.joinToString("") { it.text }
            val styles=line.runs.filter { it.text.isNotEmpty() }.map { it.style }.distinct()
            val style=styles.singleOrNull() ?: if(styles.isEmpty()) line.paragraphStyle ?: fallback
                else fail("Contextual FreeText with mixed inline styles is not yet supported")
            if(line.align !in 0..2 || style.color.size !in setOf(1,3))
                fail("Contextual FreeText requires left, center or right alignment and gray/RGB text")
            val actualStyle=style.copy(align=line.align)
            if(value.isBlank()) {
                val h=style.lineHeight?.points(style.size) ?: style.size*1.2f
                if(!h.isFinite() || h<style.size || h>720f) fail("Invalid contextual blank line height")
                usedHeight+=h
                result.add(Line(value,actualStyle,null,null,intArrayOf(),floatArrayOf(),0,0,0,0,h))
                continue
            }
            val pdfFont=style.font as? PDType0Font ?: fail("Contextual FreeText needs an author-embedded font")
            // Whole-run encoding/ToUnicode mapping must be exact; no fallback
            // glyph may stand in for text retained in the logical layer.
            PdfRichFreeText.width(PdfRichFreeText.Run(value,style))
            val font=fonts[pdfFont] ?: run {
                if(fonts.size>=8) fail("Contextual FreeText font count exceeds budget")
                readFont(pdfFont).also { fonts[pdfFont]=it }
            }
            val color=style.color.let { c ->
                fun channel(i: Int)=(c[if(c.size==1) 0 else i]*255f+0.5f).toInt().coerceIn(0,255)
                Color.rgb(channel(0),channel(1),channel(2))
            }
            val paint=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize=style.size*SCALE
                this.color=color
                typeface=Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setStyle(font.style).build()
            }
            val rtl=TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(value,0,value.length)
            val dir=if(rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR
            val layout=StaticLayout.Builder.obtain(value,0,value.length,paint,(width*SCALE).toInt())
                .setTextDirection(dir).setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()
            if(layout.lineCount !in 1..512 || result.size+layout.lineCount>512)
                fail("Contextual FreeText line budget exceeded")
            for(i in 0 until layout.lineCount) {
                val text=value.substring(layout.getLineStart(i),layout.getLineEnd(i))
                if(text.isBlank()) fail("Unsupported blank wrapped shaping line")
                PdfRichFreeText.width(PdfRichFreeText.Run(text,style))
                val glyphs=mutableListOf<Glyph>()
                var left=0f;var right=0f
                var top=minOf(0f,paint.fontMetrics.ascent)
                var bottom=maxOf(0f,paint.fontMetrics.descent)
                val bounds=RectF()
                TextShaper.shapeText(text,0,text.length,dir,paint) { _,_,shaped,_ ->
                    val advance=shaped.advance
                    if(!advance.isFinite() || advance<0f) fail("Invalid shaped advance")
                    left=minOf(left,if(rtl) -layout.getLineWidth(i) else 0f)
                    right=maxOf(right,if(rtl) 0f else layout.getLineWidth(i))
                    for(j in 0 until shaped.glyphCount()) {
                        val actual=shaped.getFont(j)
                        val id=shaped.getGlyphId(j)
                        val x=shaped.getGlyphX(j);val y=shaped.getGlyphY(j)
                        if(actual.sourceIdentifier!=font.sourceIdentifier || actual.ttcIndex!=font.ttcIndex ||
                            id==0 || !x.isFinite() || !y.isFinite() || glyphs.size>=16384)
                            fail("Missing embedded contextual glyph or substituted font")
                        font.getGlyphBounds(id,paint,bounds)
                        if(!listOf(bounds.left,bounds.right,bounds.top,bounds.bottom).all { it.isFinite() })
                            fail("Invalid shaped glyph bounds")
                        if(!bounds.isEmpty) {
                            left=minOf(left,x+bounds.left);right=maxOf(right,x+bounds.right)
                            top=minOf(top,y+bounds.top);bottom=maxOf(bottom,y+bounds.bottom)
                        }
                        glyphs.add(Glyph(id,x,y))
                    }
                }
                if(glyphs.isEmpty()) fail("Empty contextual glyph result")
                if(style.underline) bottom=maxOf(bottom,style.size*SCALE*.15f)
                if(style.strike) top=minOf(top,-style.size*SCALE*.35f)
                val x0=floor(left-3f).toInt();val y0=floor(top-3f).toInt()
                val w=ceil(right+3f).toInt()-x0;val h=ceil(bottom+3f).toInt()-y0
                val count=w.toLong()*h
                val natural=h/SCALE
                val lineHeight=style.lineHeight?.points(style.size) ?: natural
                if(w !in 1..8192 || h !in 1..8192 || count>2_000_000 || count>MAX_PIXELS-pixels ||
                    w/SCALE>width || !lineHeight.isFinite() || lineHeight<natural || lineHeight>720f)
                    fail("Contextual FreeText ink or line spacing exceeds the visible box")
                pixels+=count;usedHeight+=lineHeight
                val positions=FloatArray(glyphs.size*2)
                glyphs.forEachIndexed { index,glyph -> positions[index*2]=glyph.x;positions[index*2+1]=glyph.y }
                result.add(Line(text,actualStyle,font,paint,glyphs.map { it.id }.toIntArray(),positions,x0,y0,w,h,lineHeight))
            }
            if(usedHeight>height || result.size>512) fail("Contextual FreeText exceeds visible height")
        }
        if(usedHeight>height || result.size>512 || result.none { it.pixelsWide>0 })
            fail("Contextual FreeText has no admitted visible text")
        return result
    }
}
