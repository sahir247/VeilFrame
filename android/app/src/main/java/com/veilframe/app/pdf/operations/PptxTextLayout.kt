package com.veilframe.app.pdf.operations

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.text.style.StrikethroughSpan
import android.text.style.SuperscriptSpan
import android.text.style.SubscriptSpan

/** Android-native attributed slide text: no per-word measurement or manual bidi reversal. */
internal object PptxTextLayout {
    data class Run(val text: String,val size: Float,val color: Int,val family: String? = null,
        val bold: Boolean = false,val italic: Boolean = false,val underline: Boolean = false,
        val strike: Boolean = false,val superscript: Boolean = false,val subscript: Boolean = false,
        val trackingPx: Float=0f,val verticalOrientation: String? = null)

    data class Paragraph(val runs: List<Run>,val alignment: String = "LEFT",
        val marginLeft: Float = 0f,val marginRight: Float = 0f,
        val before: Float = 0f,val after: Float = 0f,val lineMultiplier: Float = 1f,
        val firstIndent: Float = 0f,val verticalAdvancePx: Float?=null,val rightToLeft: Boolean?=null)

    private class ResolvedTypefaceSpan(private val resolved: Typeface) : MetricAffectingSpan() {
        override fun updateMeasureState(tp: TextPaint) { tp.typeface = resolved }
        override fun updateDrawState(tp: TextPaint) { tp.typeface = resolved }
    }

    private data class FontFamilyFaces(
        val regular: Typeface,
        val bold: Typeface,
        val italic: Typeface,
        val boldItalic: Typeface
    ) {
        fun forStyle(isBold: Boolean, isItalic: Boolean): Typeface = when {
            isBold && isItalic -> boldItalic
            isBold -> bold
            isItalic -> italic
            else -> regular
        }
    }

    @Volatile private var liberationSansFaces: FontFamilyFaces? = null
    @Volatile private var carlitoFaces: FontFamilyFaces? = null
    @Volatile private var caladeaFaces: FontFamilyFaces? = null

    /** Load bundled metric-compatible Office fonts once (Carlito = Calibri, Caladea = Cambria,
     * Liberation Sans = Arial) across all 4 font styles so slide titles, labels, charts,
     * and mixed-script runs match Microsoft Office line wraps rather than Android Roboto width drift. */
    internal fun initPlatformFonts(context: Context) {
        if (liberationSansFaces != null && carlitoFaces != null && caladeaFaces != null) return
        synchronized(this) {
            if (liberationSansFaces != null && carlitoFaces != null && caladeaFaces != null) return
            val assets = context.applicationContext.assets
            fun buildFace(assetPath: String, weight: Int, slant: Int, fallbackFamily: String): Typeface {
                val font = android.graphics.fonts.Font.Builder(assets, assetPath).build()
                val family = android.graphics.fonts.FontFamily.Builder(font).build()
                return Typeface.CustomFallbackBuilder(family)
                    .setSystemFallback(fallbackFamily)
                    .setStyle(android.graphics.fonts.FontStyle(weight, slant))
                    .build()
            }
            fun loadFamily(
                regPath: String,
                boldPath: String,
                italicPath: String,
                boldItalicPath: String,
                fallbackFamily: String
            ): FontFamilyFaces? = runCatching {
                FontFamilyFaces(
                    regular = buildFace(
                        regPath,
                        android.graphics.fonts.FontStyle.FONT_WEIGHT_NORMAL,
                        android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT,
                        fallbackFamily
                    ),
                    bold = buildFace(
                        boldPath,
                        android.graphics.fonts.FontStyle.FONT_WEIGHT_BOLD,
                        android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT,
                        fallbackFamily
                    ),
                    italic = buildFace(
                        italicPath,
                        android.graphics.fonts.FontStyle.FONT_WEIGHT_NORMAL,
                        android.graphics.fonts.FontStyle.FONT_SLANT_ITALIC,
                        fallbackFamily
                    ),
                    boldItalic = buildFace(
                        boldItalicPath,
                        android.graphics.fonts.FontStyle.FONT_WEIGHT_BOLD,
                        android.graphics.fonts.FontStyle.FONT_SLANT_ITALIC,
                        fallbackFamily
                    )
                )
            }.getOrNull()

            if (liberationSansFaces == null) {
                liberationSansFaces = loadFamily(
                    "fonts/Helvetica-Regular.ttf",
                    "fonts/Helvetica-Bold.ttf",
                    "fonts/office/LiberationSans-Italic.ttf",
                    "fonts/office/LiberationSans-BoldItalic.ttf",
                    "sans-serif"
                )
            }
            if (carlitoFaces == null) {
                carlitoFaces = loadFamily(
                    "fonts/office/Carlito-Regular.ttf",
                    "fonts/office/Carlito-Bold.ttf",
                    "fonts/office/Carlito-Italic.ttf",
                    "fonts/office/Carlito-BoldItalic.ttf",
                    "sans-serif"
                )
            }
            if (caladeaFaces == null) {
                caladeaFaces = loadFamily(
                    "fonts/office/Caladea-Regular.ttf",
                    "fonts/office/Caladea-Bold.ttf",
                    "fonts/office/Caladea-Italic.ttf",
                    "fonts/office/Caladea-BoldItalic.ttf",
                    "serif"
                )
            }
        }
    }

    internal fun resolveOfficeCompatibleFace(familyName: String?, bold: Boolean, italic: Boolean): Typeface? {
        val norm = familyName?.trim()?.lowercase(java.util.Locale.ROOT) ?: return null
        val faces = when (norm) {
            "arial", "helvetica", "liberation sans", "arial mt" -> liberationSansFaces
            "calibri", "calibri light", "carlito" -> carlitoFaces
            "cambria", "caladea", "cambria math" -> caladeaFaces
            else -> null
        }
        return faces?.forStyle(bold, italic)
    }

    internal data class FixedLine(val top: Float,val bottom: Float,val shift: Float)
    private data class Positioned(val layout: StaticLayout,val x: Float,val y: Float,
        val fixed: List<FixedLine>?)

    /** Baseline-to-baseline distance in saved point units; retain each
     * platform line's native shaped metrics rather than scaling its font. */
    internal fun fixedLines(tops: List<Int>,baselines: List<Int>,advance: Float): List<FixedLine> {
        if(baselines.isEmpty() || baselines.size>4096 || tops.size!=baselines.size+1 ||
            !advance.isFinite() || advance !in 1f..8192f ||
            tops.zipWithNext().any { (a,b) -> b<=a })
            throw OfficeTextEncodingException("Invalid fixed slide line spacing")
        val result=baselines.mapIndexed { i,baseline ->
            if(baseline !in tops[i]..tops[i+1])
                throw OfficeTextEncodingException("Invalid native slide baseline")
            val shift=baselines.first()+i*advance-baseline
            FixedLine(tops[i]+shift,tops[i+1]+shift,shift)
        }
        val origin=result.minOf { it.top }
        return result.map { it.copy(top=it.top-origin,bottom=it.bottom-origin,shift=it.shift-origin) }
    }

    /** Preserve fractional point sizes and DrawingML absolute tracking
     * in the platform's shaped text measurement and drawing passes. */
    internal class RunMetricsSpan(private val size: Float,private val trackingPx: Float): MetricAffectingSpan() {
        private fun apply(paint: TextPaint) {
            paint.textSize=size
            paint.letterSpacing=trackingPx/size
        }
        override fun updateMeasureState(tp: TextPaint)=apply(tp)
        override fun updateDrawState(tp: TextPaint)=apply(tp)
    }

    internal fun prepare(paragraph: Paragraph,width: Float): StaticLayout {
        val available = width-paragraph.marginLeft-paragraph.marginRight
        if (!available.isFinite() || available !in 4f..8192f ||
            !paragraph.lineMultiplier.isFinite() ||
            (paragraph.verticalAdvancePx==null && paragraph.lineMultiplier !in 0.5f..5f) ||
            (paragraph.verticalAdvancePx!=null && (!paragraph.verticalAdvancePx.isFinite() ||
                paragraph.verticalAdvancePx !in 1f..8192f)) ||
            !paragraph.firstIndent.isFinite() || kotlin.math.abs(paragraph.firstIndent)>available-4f)
            throw OfficeTextEncodingException("Unsupported slide paragraph geometry")
        val (content,paint) = attributed(paragraph.runs)
        val value = content.toString()
        val direction=when(paragraph.rightToLeft) {
            true -> TextDirectionHeuristics.RTL
            false -> TextDirectionHeuristics.LTR
            null -> TextDirectionHeuristics.FIRSTSTRONG_LTR
        }
        val rtl = direction.isRtl(value,0,value.length)
        val align = when(paragraph.alignment) {
            "CENTER" -> Layout.Alignment.ALIGN_CENTER
            "RIGHT" -> if(rtl) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
            "LEFT" -> if(rtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL
            "JUSTIFY" -> Layout.Alignment.ALIGN_NORMAL
            else -> throw OfficeTextEncodingException("Unsupported slide paragraph alignment: ${paragraph.alignment}")
        }
        val builder = StaticLayout.Builder.obtain(content,0,content.length,paint,available.toInt())
            .setAlignment(align).setTextDirection(direction)
            .setIncludePad(true).setLineSpacing(0f,if(paragraph.verticalAdvancePx==null) paragraph.lineMultiplier else 1f)
            .applyDeterministicWrapping(justify = paragraph.alignment == "JUSTIFY")
        if (paragraph.firstIndent != 0f) builder.setIndents(
            if (rtl) null else intArrayOf(paragraph.firstIndent.toInt(),0),
            if (rtl) intArrayOf(paragraph.firstIndent.toInt(),0) else null)
        builder.setUseLineSpacingFromFallbacks(true)
        val result = builder.build()
        if (result.lineCount !in 1..4096 || result.height<=0 ||
            (0 until result.lineCount).any { result.getLineWidth(it)>available+1f })
            throw OfficeTextEncodingException("Slide paragraph exceeds visible width")
        return result
    }

    internal fun attributed(runs: List<Run>): Pair<SpannableStringBuilder,TextPaint> {
        val content = SpannableStringBuilder()
        val baseSize = runs.firstOrNull()?.size ?: 14f
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = baseSize
            typeface = Typeface.DEFAULT
        }
        for (run in runs) {
            if (!run.size.isFinite() || run.size !in 1f..2048f)
                throw OfficeTextEncodingException("Slide font size exceeds rendering budget")
            if(!run.trackingPx.isFinite() || run.trackingPx/run.size !in -0.5f..4f)
                throw OfficeTextEncodingException("Slide character spacing exceeds rendering budget")
            val value = run.text.replace("\r\n","\n").replace('\r','\n').replace('\u000b','\n').replace('\t',' ')
            if (value.length > 16384-content.length)
                throw OfficeTextEncodingException("Slide paragraph exceeds text budget")
            val style = when {
                run.bold && run.italic -> Typeface.BOLD_ITALIC
                run.bold -> Typeface.BOLD
                run.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            val resolvedCustom = resolveOfficeCompatibleFace(run.family, run.bold, run.italic)
            val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = resolvedCustom ?: createStyledTypeface(run.family ?: "sans-serif", run.bold, run.italic)
                textSize = run.size
            }
            val mongolian=value.codePoints().anyMatch { Character.UnicodeScript.of(it)==Character.UnicodeScript.MONGOLIAN }
            if (!value.codePoints().allMatch { cp ->
                    val type = Character.getType(cp)
                    when {
                        cp == 0x200c || cp == 0x200d || Character.isWhitespace(cp) ||
                            mongolian && cp in setOf(0x180e,0x202f) -> true
                        !Character.isDefined(cp) || Character.isISOControl(cp) ||
                            type == Character.SURROGATE.toInt() -> false
                        type == Character.NON_SPACING_MARK.toInt() ||
                            type == Character.COMBINING_SPACING_MARK.toInt() ||
                            type == Character.ENCLOSING_MARK.toInt() -> true
                        else -> glyphPaint.hasGlyph(String(Character.toChars(cp)))
                    }
                }) throw OfficeTextEncodingException("Slide font fallback cannot render all source characters")
            val start = content.length
            content.append(value)
            if (start == content.length) continue
            fun span(value: Any) = content.setSpan(value,start,content.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span(RunMetricsSpan(run.size,run.trackingPx))
            span(ForegroundColorSpan(run.color))
            if (resolvedCustom != null) {
                span(ResolvedTypefaceSpan(resolvedCustom))
            } else {
                run.family?.takeIf { it.isNotBlank() }?.let { span(TypefaceSpan(it)) }
                if (style != 0) span(StyleSpan(style))
            }
            if (run.underline) span(UnderlineSpan())
            if (run.strike) span(StrikethroughSpan())
            if (run.superscript) span(SuperscriptSpan())
            if (run.subscript) span(SubscriptSpan())
        }
        return content to paint
    }

    private data class StackGlyph(val layout: StaticLayout,val width: Float)
    private data class StackColumn(val glyphs: List<StackGlyph>,val width: Float,val height: Float,
        val offset: Float,val inlineStart: Float,val available: Float,val alignment: String)

    /** WordArt stacking uses grapheme boundaries, not UTF-16 or individual codepoints.
     * Keep original run styling even where a cluster crosses a run boundary.
     */
    internal fun stackedRuns(runs: List<Run>): List<List<Run>> {
        val value = runs.joinToString("") { it.text }
        if(value.length>16384) throw OfficeTextEncodingException("Stacked slide paragraph exceeds text budget")
        val boundaries = android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        boundaries.setText(value)
        val result = mutableListOf<List<Run>>()
        var runIndex = 0
        var runStart = 0
        var start = boundaries.first()
        while(true) {
            val end = boundaries.next()
            if(end==android.icu.text.BreakIterator.DONE) break
            val cluster = mutableListOf<Run>()
            while(runIndex<runs.size && runStart<end) {
                val run = runs[runIndex]
                val runEnd = runStart+run.text.length
                val from = maxOf(start,runStart)
                val to = minOf(end,runEnd)
                if(to>from) cluster.add(run.copy(text=run.text.substring(from-runStart,to-runStart)))
                if(runEnd<=end) { runStart=runEnd; runIndex++ } else break
            }
            if(cluster.isNotEmpty()) result.add(cluster)
            start=end
        }
        return result
    }

    /** One grapheme per row; explicit paragraphs/newlines and height overflow start new columns.
     * Column order follows wordArtVert or wordArtVertRtl, with all geometry admitted before drawing.
     */
    fun drawStacked(canvas: Canvas,paragraphs: List<Paragraph>,left: Float,top: Float,
        width: Float,height: Float,vertical: String,rtlColumns: Boolean) {
        if(!listOf(left,top,width,height).all { it.isFinite() } || width !in 4f..8192f ||
            height !in 1f..8192f || paragraphs.size>1024 ||
            paragraphs.sumOf { p -> p.runs.sumOf { it.text.length.toLong() } }>16384L)
            throw OfficeTextEncodingException("Stacked slide text exceeds rendering budget")
        val columns = mutableListOf<StackColumn>()
        var count = 0
        val flow=PptxVerticalText.ColumnFlow(width)
        for(p in paragraphs) {
            if(!listOf(p.before,p.after,p.marginLeft,p.marginRight,p.firstIndent,p.lineMultiplier).all { it.isFinite() } ||
                p.before<0 || p.after<0 || p.marginLeft<0 || p.marginRight<0 ||
                (p.verticalAdvancePx==null && p.lineMultiplier !in 0.5f..5f) || p.alignment !in setOf("LEFT","CENTER","RIGHT"))
                throw OfficeTextEncodingException("Unsupported stacked paragraph geometry")
            PptxVerticalText.inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,true)
            PptxVerticalText.inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,false)
            var first=true
            var glyphs=mutableListOf<StackGlyph>()
            var columnWidth=0f
            var columnHeight=0f
            fun bounds()=PptxVerticalText.inlineBounds(height,p.marginLeft,p.marginRight,p.firstIndent,first)
            fun flush(last: Boolean) {
                if(columns.size>=128) throw OfficeTextEncodingException("Stacked slide column budget exceeded")
                val (inlineStart,available)=bounds()
                val w=if(glyphs.isEmpty()) (p.runs.maxOfOrNull { it.size } ?: 14f).coerceAtLeast(1f) else columnWidth
                val position=flow.admit(w,if(first) p.before else 0f,
                    if(last) p.after else PptxVerticalText.columnGap(w,p.lineMultiplier,p.verticalAdvancePx))
                columns.add(StackColumn(glyphs.toList(),w,columnHeight,position,inlineStart,available,p.alignment))
                glyphs=mutableListOf(); columnWidth=0f; columnHeight=0f
                first=false
            }
            val normalized=p.runs.map { it.copy(text=it.text.replace("\r\n","\n").replace('\r','\n').replace('\u000b','\n').replace('\t',' ')) }
            for(cluster in stackedRuns(normalized)) {
                if(++count>2048) throw OfficeTextEncodingException("Stacked slide grapheme budget exceeded")
                if(cluster.joinToString("") { it.text }=="\n") {
                    flush(false)
                    continue
                }
                val layout=prepare(Paragraph(cluster,"LEFT"),width)
                if(layout.lineCount!=1) throw OfficeTextEncodingException("Stacked grapheme exceeds visible width")
                val w=layout.getLineWidth(0).coerceAtLeast(1f)
                val h=layout.height.toFloat()
                if(glyphs.isNotEmpty() && columnHeight+h>bounds().second) flush(false)
                if(h>bounds().second) throw OfficeTextEncodingException("Stacked grapheme exceeds visible height")
                glyphs.add(StackGlyph(layout,w))
                columnWidth=maxOf(columnWidth,w); columnHeight+=h
            }
            flush(true)
        }
        val spareX=(width-flow.extent).coerceAtLeast(0f)
        val xOffset=when(vertical) {
            "TOP" -> 0f
            "MIDDLE" -> spareX/2f
            "BOTTOM" -> spareX
            else -> throw OfficeTextEncodingException("Unsupported stacked text anchor")
        }
        // Stack column placement starts at the leading side of the frame.
        val x=if(rtlColumns) left+width-xOffset else left+xOffset
        for(column in columns) {
            val columnX=if(rtlColumns) x-column.offset-column.width else x+column.offset
            val spareY=(column.available-column.height).coerceAtLeast(0f)
            var y=top+column.inlineStart+when(column.alignment) { "CENTER" -> spareY/2f; "RIGHT" -> spareY; else -> 0f }
            for(glyph in column.glyphs) {
                val save=canvas.save()
                try {
                    canvas.translate(columnX+(column.width-glyph.width)/2f-glyph.layout.getLineLeft(0),y)
                    glyph.layout.draw(canvas)
                } finally { canvas.restoreToCount(save) }
                y+=glyph.layout.height
            }
        }
    }

    /** Preflight the entire text box before drawing any paragraph. */
    fun draw(canvas: Canvas,paragraphs: List<Paragraph>,left: Float,top: Float,width: Float,height: Float,
        vertical: String = "TOP",allowAutoFitOverflow: Boolean = false) {
        if (paragraphs.isEmpty()) return
        if (!left.isFinite() || !top.isFinite() || !width.isFinite() || !height.isFinite() ||
            width !in 4f..8192f || height !in 1f..8192f || paragraphs.size>1024 ||
            paragraphs.sumOf { p -> p.runs.sumOf { it.text.length.toLong() } }>131072L)
            throw OfficeTextEncodingException("Slide text box exceeds rendering budget")
        val positions = mutableListOf<Positioned>()
        var y = 0f
        for (p in paragraphs) {
            if (!p.before.isFinite() || !p.after.isFinite() || p.before<0f || p.after<0f)
                throw OfficeTextEncodingException("Invalid slide paragraph spacing")
            val layout = prepare(p,width)
            y += p.before
            val fixed=p.verticalAdvancePx?.let { advance ->
                fixedLines((0..layout.lineCount).map(layout::getLineTop),
                    (0 until layout.lineCount).map(layout::getLineBaseline),advance)
            }
            positions.add(Positioned(layout,p.marginLeft,y,fixed))
            y += (fixed?.maxOf { it.bottom } ?: layout.height.toFloat())+p.after
            if (!allowAutoFitOverflow && y>height+1f) {
                throw OfficeTextEncodingException("Slide text exceeds its visible text box; export refused instead of omitting text")
            }
            if (allowAutoFitOverflow && y>8192f) {
                throw OfficeTextEncodingException("Slide auto-fit text box exceeds rendering budget")
            }
        }
        val spare = (height-y).coerceAtLeast(0f)
        val offset = when(vertical) {
            "TOP" -> 0f
            "MIDDLE" -> spare/2f
            "BOTTOM" -> spare
            else -> throw OfficeTextEncodingException("Unsupported slide vertical alignment: $vertical")
        }
        for (position in positions) {
            val save = canvas.save()
            try {
                canvas.translate(left+position.x,top+offset+position.y)
                val fixed=position.fixed
                if(fixed==null) position.layout.draw(canvas)
                else for((i,line) in fixed.withIndex()) {
                    val lineSave=canvas.save()
                    try {
                        canvas.translate(0f,line.shift)
                        // Restrict draw to this original native line box.
                        canvas.clipRect(-8192f,position.layout.getLineTop(i).toFloat(),
                            16384f,position.layout.getLineTop(i+1).toFloat())
                        position.layout.draw(canvas)
                    } finally { canvas.restoreToCount(lineSave) }
                }
            } finally { canvas.restoreToCount(save) }
        }
    }
}
