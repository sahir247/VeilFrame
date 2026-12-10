package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.SpannableStringBuilder
import android.text.TextPaint
import androidx.text.vertical.TextOrientation
import androidx.text.vertical.VerticalTextLayout
import kotlin.math.ceil

/** Real mixed-orientation vertical shaping. The AndroidX engine draws right-to-left
 * columns; lay out single columns for both directions to preserve Mongolian order
 * without reflecting the glyphs or reversing the logical source text.
 */
internal object PptxVerticalText {
    private data class Column(val layout: VerticalTextLayout?,val width: Float,val offset: Float,
        val top: Float,val inkTop: Int)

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

    private fun layout(text: CharSequence,paint: TextPaint,start: Int,end: Int,height: Float): VerticalTextLayout =
        VerticalTextLayout(text,start,end,paint,height,TextOrientation.Mixed).also {
            if(!it.isVerticalTextSupported() || it.lineCount<1 || !it.width.isFinite() || it.width<=0)
                throw OfficeTextEncodingException("Vertical text shaping unavailable on this device")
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

    private fun ink(column: VerticalTextLayout,height: Float,maxSize: Float,budget: InkBudget): Pair<Int,Int> {
        val pad=ceil(maxSize*2+8).toInt()
        val w=ceil(column.width).toInt()
        val h=ceil(height).toInt()
        val bw=w+2*pad
        val bh=h+2*pad
        if(bw !in 1..8192 || bh !in 1..8192 || bw.toLong()*bh>4_000_000L)
            throw OfficeTextEncodingException("Vertical text verification exceeds pixel budget")
        budget.charge(bw.toLong()*bh)
        val bitmap=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888)
        try {
            column.draw(Canvas(bitmap),(pad+w).toFloat(),pad.toFloat())
            val row=IntArray(bw)
            var first=Int.MAX_VALUE
            var last=-1
            for(y in 0 until bh) {
                bitmap.getPixels(row,0,bw,0,y,bw,1)
                for(x in row.indices) if((row[x] ushr 24)>8) {
                    // Allow two pixels of antialiasing overhang.
                    if(x<pad-2 || x>=pad+w+2 || y<pad-2 || y>=pad+h+2)
                        throw OfficeTextEncodingException("Vertical glyph ink exceeds visible column")
                    first=minOf(first,y-pad); last=maxOf(last,y-pad)
                }
            }
            if(last<first) throw OfficeTextEncodingException("Vertical text produced no visible ink")
            return first to last+1
        } finally { bitmap.recycle() }
    }

    fun draw(canvas: Canvas,paragraphs: List<PptxTextLayout.Paragraph>,left: Float,top: Float,
        width: Float,height: Float,anchor: String,rtlColumns: Boolean) {
        if(!listOf(left,top,width,height).all { it.isFinite() } || width !in 4f..8192f ||
            height !in 4f..8192f || paragraphs.size>256 ||
            paragraphs.sumOf { p -> p.runs.sumOf { it.text.length.toLong() } }>8192L)
            throw OfficeTextEncodingException("Vertical text exceeds layout budget")
        val columns=mutableListOf<Column>()
        val flow=ColumnFlow(width)
        var attempts=0
        val inkBudget=InkBudget()
        for(p in paragraphs) {
            if(!listOf(p.before,p.after,p.marginLeft,p.marginRight,p.firstIndent,p.lineMultiplier).all { it.isFinite() } ||
                p.before<0 || p.after<0 || p.marginLeft<0 || p.marginRight<0 ||
                (p.verticalAdvancePx==null && p.lineMultiplier !in 0.5f..5f) || p.alignment !in setOf("LEFT","CENTER","RIGHT"))
                throw OfficeTextEncodingException("Unsupported vertical paragraph spacing or indentation")
            val (text,paint)=PptxTextLayout.attributed(p.runs)
            inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,true)
            inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,false)
            val maxSize=p.runs.maxOfOrNull { it.size } ?: 14f
            var start=0
            fun addBlank(first: Boolean,last: Boolean) {
                if(columns.size>=128) throw OfficeTextEncodingException("Vertical text exceeds column budget")
                val (inlineStart,_)=inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,first)
                // Empty columns reserve the current font's nominal em without
                // manufacturing a visible glyph or invoking ink verification.
                val w=maxSize.coerceAtLeast(1f)
                val position=flow.admit(w,if(first) p.before else 0f,
                    if(last) p.after else columnGap(w,p.lineMultiplier,p.verticalAdvancePx))
                columns.add(Column(null,w,position,inlineStart,0))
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
                val iterator=android.icu.text.BreakIterator.getLineInstance(java.util.Locale.ROOT)
                iterator.setText(section.toString())
                val ends=mutableListOf<Int>()
                var next=iterator.next()
                while(next!=android.icu.text.BreakIterator.DONE) { ends.add(next); next=iterator.next() }
                var offset=0
                var boundary=0
                while(offset<section.length) {
                    if(columns.size>=128) throw OfficeTextEncodingException("Vertical text exceeds column budget")
                    val first=offset==0 && start==0
                    val (inlineStart,available)=inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,first)
                    // Find longest legal line-break prefix that fits one column.
                    // Never split a contextual Mongolian word into isolated letters.
                    var low=boundary; var high=ends.lastIndex
                    var best=-1
                    var chosen: VerticalTextLayout?=null
                    while(low<=high) {
                        if(++attempts>2048) throw OfficeTextEncodingException("Vertical line search exceeds budget")
                        val mid=(low+high)/2
                        val candidate=layout(section,paint,offset,ends[mid],available)
                        if(candidate.lineCount==1 && candidate.width<=flow.room(if(first) p.before else 0f)+0.05f) {
                            best=mid; chosen=candidate; low=mid+1
                        } else high=mid-1
                    }
                    val column=chosen ?: throw OfficeTextEncodingException("Unbreakable vertical text does not fit")
                    val (inkTop,inkBottom)=ink(column,available,maxSize,inkBudget)
                    val spare=(available-(inkBottom-inkTop)).coerceAtLeast(0f)
                    val y=inlineStart+when(p.alignment) { "CENTER" -> spare/2; "RIGHT" -> spare; else -> 0f }
                    val before=if(first) p.before else 0f
                    val last=ends[best]==section.length && newline==text.length
                    val after=if(last) p.after else columnGap(column.width,p.lineMultiplier,p.verticalAdvancePx)
                    val position=flow.admit(column.width,before,after)
                    columns.add(Column(column,column.width,position,y,inkTop))
                    offset=ends[best]; boundary=best+1
                }
                if(newline==text.length) break
                start=newline+1
                // A trailing break reserves one final empty column.
            }
        }
        val spare=(width-flow.extent).coerceAtLeast(0f)
        val shift=when(anchor) {
            "TOP" -> 0f
            "MIDDLE" -> spare/2f
            "BOTTOM" -> spare
            else -> throw OfficeTextEncodingException("Unsupported vertical text anchor")
        }
        val x=if(rtlColumns) left+width-shift else left+shift
        for(c in columns) {
            val right=if(rtlColumns) x-c.offset else x+c.offset+c.width
            c.layout?.draw(canvas,right,top+c.top-c.inkTop)
        }
    }
}
