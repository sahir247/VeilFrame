package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.icu.lang.UCharacter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import androidx.text.vertical.FontShearSpan
import androidx.text.vertical.TextOrientation
import androidx.text.vertical.TextOrientationSpan
import androidx.text.vertical.VerticalTextLayout
import kotlin.math.ceil
import androidx.core.graphics.createBitmap

/** Real mixed-orientation vertical shaping. The AndroidX engine draws right-to-left
 * columns; lay out single columns for both directions to preserve Mongolian order
 * without reflecting the glyphs or reversing the logical source text.
 */
internal object PptxVerticalText {
    private data class SegmentDraw(val layout: VerticalTextLayout,val topOffset: Float,val inkTop: Int)
    private data class Column(val segments: List<SegmentDraw>,val width: Float,val offset: Float)

    /** Track the occupied envelope independently of advance: tight spacing may
     * overlap columns, but cannot allow the final ink beyond the frame. */
    internal class ColumnFlow(private val limit: Float) {
        var cursor=0f
            private set
        var extent=0f
            private set
        fun admit(width: Float,before: Float,after: Float): Float {
            require(listOf(width,before,after).all { it.isFinite() } && width>0 && before>=0 && width+after>0)
            val start=cursor+before
            val next=start+width+after
            val occupied=maxOf(extent,start+width,next)
            if(occupied>limit+0.05f) throw OfficeTextEncodingException("Vertical columns exceed visible width")
            cursor=next
            extent=occupied
            return start
        }
        fun room(before: Float)=limit-cursor-before
    }

    /** OOXML point spacing is an absolute column advance for vertical text;
     * a percentage remains relative to the measured column width. */
    internal fun columnGap(width: Float,multiplier: Float,absoluteAdvance: Float?): Float {
        if(!width.isFinite() || width<=0f || !multiplier.isFinite() ||
            (absoluteAdvance!=null && (!absoluteAdvance.isFinite() || absoluteAdvance !in 0.5f..8192f)))
            throw OfficeTextEncodingException("Invalid vertical line spacing")
        return absoluteAdvance?.minus(width) ?: width*(multiplier-1f)
    }

    internal fun inlineBounds(height: Float,marginStart: Float,marginEnd: Float,indent: Float,first: Boolean): Pair<Float,Float> {
        val start=marginStart+if(first) indent else 0f
        val available=height-start-marginEnd
        if(!listOf(height,start,marginEnd,available).all { it.isFinite() } ||
            start<0f || marginEnd<0f || available<4f)
            throw OfficeTextEncodingException("Vertical paragraph has no visible height")
        return start to available
    }

    internal fun safeVerticalBreak(text: String,index: Int): Boolean {
        if(index<=0 || index>=text.length) return true
        val before=text.codePointBefore(index);val after=text.codePointAt(index)
        fun joins(cp: Int)=cp in setOf(0x180e,0x200c,0x200d,0x202f,0x2060) ||
            cp in 0x180b..0x180d || cp==0x180f
        return !joins(before) && !joins(after) && !Character.isHighSurrogate(text[index-1])
    }

    private fun layout(text: CharSequence,paint: TextPaint,start: Int,end: Int,height: Float,
        orientation: TextOrientation = TextOrientation.Mixed): VerticalTextLayout =
        VerticalTextLayout(text,start,end,paint,height,orientation).also {
            if(!it.isVerticalTextSupported() || it.lineCount<1 || !it.width.isFinite() || it.width<=0)
                throw OfficeTextEncodingException("Vertical text shaping unavailable on this device")
        }

    private fun prepareSpans(runs: List<PptxTextLayout.Run>): Pair<SpannableStringBuilder,TextPaint> {
        val (content,paint)=PptxTextLayout.attributed(runs)
        var cursor=0
        for(run in runs) {
            val len=run.text.replace("\r\n","\n").replace('\r','\n').replace('\u000b','\n').replace('\t',' ').length
            if(len<=0) continue
            val end=(cursor+len).coerceAtMost(content.length)
            if(run.italic && end>cursor) {
                content.setSpan(FontShearSpan(),cursor,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            when(run.verticalOrientation) {
                "upright" -> content.setSpan(TextOrientationSpan.Upright(),cursor,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                "sideways" -> content.setSpan(TextOrientationSpan.Sideways(),cursor,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                "combineUpright" -> content.setSpan(TextOrientationSpan.CombineUpright(),cursor,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                null -> {}
                else -> throw OfficeTextEncodingException("Unsupported run vertical orientation: ${run.verticalOrientation}")
            }
            cursor=end
        }
        return content to paint
    }

    /** Check actual ink extent, including an overlong unbreakable run. The
     * public beta API exposes width/column count, but not laid-out height.
     * Do not publish a clipped column or infer success from a nonempty layout.
     */
    internal class InkBudget(private val limit: Long=64_000_000L) {
        private var used=0L
        fun charge(pixels: Long) {
            if(pixels<=0 || pixels>limit-used)
                throw OfficeTextEncodingException("Vertical text exceeds cumulative ink verification budget")
            used+=pixels
        }
    }

    private fun ink(column: VerticalTextLayout,height: Float,maxSize: Float,budget: InkBudget,
        xSlack: Int=2,topSlack: Int=2,bottomSlack: Int=2): Pair<Int,Int> {
        val pad=ceil(maxSize*2+8).toInt()
        val w=ceil(column.width).toInt()
        val h=ceil(height).toInt()
        val bw=w+2*pad
        val bh=h+2*pad
        if(bw !in 1..8192 || bh !in 1..8192 || bw.toLong()*bh>4_000_000L)
            throw OfficeTextEncodingException("Vertical text verification exceeds pixel budget")
        budget.charge(bw.toLong()*bh)
        val bitmap=createBitmap(bw,bh,Bitmap.Config.ARGB_8888)
        try {
            column.draw(Canvas(bitmap),(pad+w).toFloat(),pad.toFloat())
            val row=IntArray(bw)
            var first=Int.MAX_VALUE
            var last=-1
            for(y in 0 until bh) {
                bitmap.getPixels(row,0,bw,0,y,bw,1)
                for(x in row.indices) if((row[x] ushr 24)>8) {
                    if(x<pad-xSlack || x>=pad+w+xSlack || y<pad-topSlack || y>=pad+h+bottomSlack)
                        throw OfficeTextEncodingException("Vertical glyph ink exceeds visible column")
                    first=minOf(first,y-pad); last=maxOf(last,y-pad)
                }
            }
            if(last<first) throw OfficeTextEncodingException("Vertical text produced no visible ink")
            if(last+1-first>h+bottomSlack)
                throw OfficeTextEncodingException("Vertical glyph ink exceeds visible column")
            return first to last+1
        } finally { bitmap.recycle() }
    }

    private fun justifySegments(section: SpannableStringBuilder,paint: TextPaint,start: Int,end: Int,
        available: Float,orientation: TextOrientation,maxSize: Float,budget: InkBudget,
        xSlack: Int,topSlack: Int,bottomSlack: Int,inlineStart: Float): List<SegmentDraw>? {
        val wordRanges=mutableListOf<IntRange>()
        var cursor=start
        while(cursor<end) {
            while(cursor<end && (section[cursor]==' ' || section[cursor]=='\u3000')) cursor++
            if(cursor>=end) break
            var next=cursor
            while(next<end && section[next]!=' ' && section[next]!='\u3000') next++
            wordRanges.add(cursor until next)
            cursor=next
        }
        val ranges=if(wordRanges.size>=2) wordRanges else {
            val str=section.subSequence(start,end).toString()
            val uprightOnly=str.codePoints().allMatch { cp ->
                Character.isWhitespace(cp) ||
                    UCharacter.getIntPropertyValue(cp, 4120) == 1
            }
            if(!uprightOnly) return null
            val clusters=mutableListOf<IntRange>()
            val it=android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
            it.setText(str)
            var s=it.first(); var e=it.next()
            while(e!=android.icu.text.BreakIterator.DONE) {
                clusters.add((start+s) until (start+e))
                s=e; e=it.next()
            }
            if(clusters.size<2) return null else clusters
        }
        val laidOut=ranges.map { range ->
            val segLayout=layout(section,paint,range.first,range.last+1,available,orientation)
            val (segTop,segBottom)=ink(segLayout,available,maxSize,budget,xSlack,topSlack,bottomSlack)
            Triple(segLayout,segTop,segBottom-segTop)
        }
        val sumInk=laidOut.sumOf { it.third }
        if(sumInk>available) return null
        val gap=(available-sumInk)/(laidOut.size-1).toFloat()
        var y=inlineStart
        return laidOut.map { (segLayout,segTop,segInkH) ->
            SegmentDraw(segLayout,y,segTop).also { y+=segInkH+gap }
        }
    }

    fun draw(canvas: Canvas,paragraphs: List<PptxTextLayout.Paragraph>,left: Float,top: Float,
        width: Float,height: Float,anchor: String,rtlColumns: Boolean,
        orientation: TextOrientation = TextOrientation.Mixed) {
        if(!listOf(left,top,width,height).all { it.isFinite() } || width !in 4f..8192f ||
            height !in 4f..8192f || paragraphs.size>512 ||
            paragraphs.sumOf { p -> p.runs.sumOf { it.text.length.toLong() } }>16384L)
            throw OfficeTextEncodingException("Vertical text exceeds layout budget")
        val columns=mutableListOf<Column>()
        val flow=ColumnFlow(width)
        var attempts=0
        val inkBudget=InkBudget()
        for(p in paragraphs) {
            if(!listOf(p.before,p.after,p.marginLeft,p.marginRight,p.firstIndent,p.lineMultiplier).all { it.isFinite() } ||
                p.before<0 || p.after<0 || p.marginLeft<0 || p.marginRight<0 ||
                (p.verticalAdvancePx==null && p.lineMultiplier !in 0.5f..5f) ||
                p.alignment !in setOf("LEFT","CENTER","RIGHT","JUSTIFY"))
                throw OfficeTextEncodingException("Unsupported vertical paragraph spacing or indentation")
            val (text,paint)=prepareSpans(p.runs)
            inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,true)
            inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,false)
            val maxSize=p.runs.maxOfOrNull { it.size } ?: 14f
            val hasDecorations=p.runs.any { it.italic || it.underline || it.strike }
            val hasShift=p.runs.any { it.superscript || it.subscript }
            val xSlack=if(hasDecorations) maxOf(2,ceil(maxSize*0.45f).toInt()+4) else 2
            // Pre-API 36 fallback VerticalTextLayout may anchor tall glyphs/TateChuYoko slightly above y=0 before inkTop compensation.
            val topSlack=maxOf(2,ceil(maxSize*0.5f).toInt()+4)
            val bottomSlack=if(hasShift) maxOf(2,ceil(maxSize*0.25f).toInt()+4) else 2
            var start=0
            fun addBlank(first: Boolean,last: Boolean) {
                if(columns.size>=512) throw OfficeTextEncodingException("Vertical text exceeds column budget")
                inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,first)
                val w=maxSize.coerceAtLeast(1f)
                val position=flow.admit(w,if(first) p.before else 0f,
                    if(last) p.after else columnGap(w,p.lineMultiplier,p.verticalAdvancePx))
                columns.add(Column(emptyList(),w,position))
            }
            while(start<=text.length) {
                val newline=text.indexOf('\n',start).let { if(it<0) text.length else it }
                val section=SpannableStringBuilder(text,start,newline)
                if(section.isBlank()) {
                    addBlank(start==0,newline==text.length)
                    if(newline==text.length) break
                    start=newline+1
                    continue
                }
                val source=section.toString()
                val mongolian=source.codePoints().anyMatch { Character.UnicodeScript.of(it)==Character.UnicodeScript.MONGOLIAN }
                val locale=if(mongolian) java.util.Locale.forLanguageTag("mn-Mong") else java.util.Locale.ROOT
                val iterator=android.icu.text.BreakIterator.getLineInstance(locale)
                iterator.setText(source)
                val graphemes=android.icu.text.BreakIterator.getCharacterInstance(locale)
                graphemes.setText(source)
                val ends=mutableListOf<Int>()
                var next=iterator.next()
                while(next!=android.icu.text.BreakIterator.DONE) {
                    if(graphemes.isBoundary(next) && safeVerticalBreak(source,next)) ends.add(next)
                    next=iterator.next()
                }
                if(ends.lastOrNull()!=source.length) ends.add(source.length)
                var offset=0
                var boundary=0
                while(offset<section.length) {
                    if(columns.size>=512) throw OfficeTextEncodingException("Vertical text exceeds column budget")
                    val first=offset==0 && start==0
                    val (inlineStart,available)=inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,first)
                    var low=boundary; var high=ends.lastIndex
                    var best=-1
                    var chosen: VerticalTextLayout?=null
                    while(low<=high) {
                        if(++attempts>4096) throw OfficeTextEncodingException("Vertical line search exceeds budget")
                        val mid=(low+high)/2
                        val candidate=layout(section,paint,offset,ends[mid],available,orientation)
                        if(candidate.lineCount==1 && candidate.width<=flow.room(if(first) p.before else 0f)+0.05f) {
                            best=mid; chosen=candidate; low=mid+1
                        } else high=mid-1
                    }
                    var column=chosen ?: throw OfficeTextEncodingException("Unbreakable vertical text does not fit")
                    var trimEnd=ends[best]
                    while(trimEnd>offset+1 && section[trimEnd-1]==' ') trimEnd--
                    if(trimEnd<ends[best] && section.subSequence(offset,trimEnd).isNotBlank()) {
                        column=layout(section,paint,offset,trimEnd,available,orientation)
                    } else {
                        trimEnd=ends[best]
                    }
                    val softWrapped=ends[best]<section.length
                    val justifiedSegments=if(p.alignment=="JUSTIFY" && softWrapped) {
                        justifySegments(section,paint,offset,trimEnd,available,orientation,maxSize,inkBudget,xSlack,topSlack,bottomSlack,inlineStart)
                    } else null
                    val colWidth=if(justifiedSegments!=null) {
                        maxOf(column.width,justifiedSegments.maxOf { it.layout.width })
                    } else column.width
                    val segments=justifiedSegments ?: run {
                        val (inkTop,inkBottom)=ink(column,available,maxSize,inkBudget,xSlack,topSlack,bottomSlack)
                        val spare=(available-(inkBottom-inkTop)).coerceAtLeast(0f)
                        val y=inlineStart+when(p.alignment) {
                            "CENTER" -> spare/2f
                            "RIGHT" -> spare
                            else -> 0f
                        }
                        listOf(SegmentDraw(column,y,inkTop))
                    }
                    val before=if(first) p.before else 0f
                    val last=ends[best]==section.length && newline==text.length
                    val after=if(last) p.after else columnGap(colWidth,p.lineMultiplier,p.verticalAdvancePx)
                    val position=flow.admit(colWidth,before,after)
                    columns.add(Column(segments,colWidth,position))
                    offset=ends[best]; boundary=best+1
                }
                if(newline==text.length) break
                start=newline+1
            }
        }
        val spare=(width-flow.extent).coerceAtLeast(0f)
        val nonBlank=columns.filter { it.segments.isNotEmpty() }
        val blockShift=when(anchor) {
            "TOP" -> 0f
            "MIDDLE" -> spare/2f
            "BOTTOM" -> spare
            "JUSTIFIED","DISTRIBUTED" -> if(columns.size<2) spare/2f else 0f
            else -> throw OfficeTextEncodingException("Unsupported vertical text anchor")
        }
        val extraColGap=if((anchor=="JUSTIFIED" || anchor=="DISTRIBUTED") && columns.size>=2 && nonBlank.isNotEmpty()) {
            spare/(columns.size-1).toFloat()
        } else 0f
        val x=if(rtlColumns) left+width-blockShift else left+blockShift
        for((idx,c) in columns.withIndex()) {
            val colShift=c.offset+idx*extraColGap
            val right=if(rtlColumns) x-colShift else x+colShift+c.width
            for(seg in c.segments) {
                val segAlign=(c.width-seg.layout.width)/2f
                seg.layout.draw(canvas,right-segAlign,top+seg.topOffset-seg.inkTop)
            }
        }
    }
}
