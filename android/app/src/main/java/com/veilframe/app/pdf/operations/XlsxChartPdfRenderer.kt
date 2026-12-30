package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.poi.ss.usermodel.CellType

import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTOnOff
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFSlide
import org.apache.poi.xslf.usermodel.XSLFShape
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.apache.poi.xslf.usermodel.XSLFSimpleShape
import org.apache.poi.xslf.usermodel.XSLFPictureShape
import org.apache.poi.xslf.usermodel.XSLFGroupShape
import org.apache.poi.sl.usermodel.Placeholder
import org.apache.poi.sl.usermodel.Shape
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream


internal object XlsxChartPdfRenderer {
    /** Cached-data appendix: preserve worksheet cells and never claim the original chart appearance. */
    internal fun renderCachedSpreadsheetChart(pdf: PDDocument, sheet: String, chart: XlsxCachedChart, checkpoint: () -> Unit,
        shapedCells: SpreadsheetShapedCells) {
        if (chart.kind == "pie") {
            renderCachedPieChart(pdf, sheet, chart, checkpoint,shapedCells)
            return
        }
        if (chart.kind == "scatter") {
            renderCachedScatterChart(pdf, sheet, chart, checkpoint,shapedCells)
            return
        }
        val palette = intArrayOf(0x2463A0, 0xD15A36, 0x36845B, 0x8354AA, 0xA47715, 0x247D82)
        val dual=SharedChartValueAxes.build(chart)
        val dates=SharedChartDates.build(chart)
        val primary=dual.values.singleOrNull { it.axis.position=="l" }
        val secondary=dual.values.singleOrNull { it.axis.position=="r" }
        val combo = chart.kind == "combo"
        val comboBarCount = if (combo) chart.series.count { it.chartKind == "column" } else 0
        val stacked = chart.kind in setOf("bar", "column") && chart.grouping in setOf("stacked", "percentStacked")
        val percentStacked = stacked && chart.grouping == "percentStacked"
        val maxAbs = chart.series.flatMap { it.values }.filterNotNull().maxOfOrNull { kotlin.math.abs(it) }
            ?.takeIf { it > 0.0 } ?: 1.0
        val stacks = if (stacked) XlsxStackedChart.segments(chart, maxAbs, percentStacked) else emptyList()
        val bounds = if (stacked) stacks.flatten().filterNotNull().flatMap { listOf(it.start, it.end) }
            else chart.series.flatMap { it.values }.filterNotNull().map { it / maxAbs }
        val min = minOf(0.0, bounds.minOrNull() ?: 0.0)
        val max = maxOf(0.0, bounds.maxOrNull() ?: 0.0)
        val high = if (max == min) min + 1.0 else max
        fun normalizedFraction(v: Double) = ((v - min) / (high - min)).toFloat().coerceIn(0f, 1f)
        fun fraction(v: Double) = normalizedFraction(v / maxAbs)
        for ((panel, indices) in chart.categories.indices.chunked(12).withIndex()) {
            checkpoint()
            require(pdf.numberOfPages < SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
            val page = PDPage(PDRectangle(842f, 595f))
            pdf.addPage(page)
            PDPageContentStream(pdf, page).use { stream ->
                val painter=PdfChartPaint(stream,pdf)
                fun label(value: String, x: Float, y: Float, size: Float = 9f, bold: Boolean = false) {
                    shapedCells.label(page,stream,value,x,y,size,812f-x,bold)
                }
                fun color(rgb: Int) { stream.setNonStrokingColor(rgb ushr 16 and 255, rgb ushr 8 and 255, rgb and 255) }
                fun stroke(rgb: Int) { stream.setStrokingColor(rgb ushr 16 and 255, rgb ushr 8 and 255, rgb and 255) }
                fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
                    stream.moveTo(x1,y1); stream.lineTo(x2,y2); stream.stroke()
                }
                label(sheet.take(70) + " / Cached chart " + (panel + 1), 30f, 565f, 11f, true)
                label(chart.title.take(80) + if (combo) " [column+line]" else
                    if (stacked) (if (percentStacked) " [100% stacked]" else " [stacked]") else "", 30f, 545f, 13f, true)
                label("Saved chart cache; reconstructed appearance, not recalculated" +
                    (chart.sourceAnchor?.let { " / cells $it" } ?: ""), 30f, 529f)
                val left = 100f; val bottom = 270f; val width = if(secondary!=null) 635f else 680f; val height = 235f
                val horizontal = chart.kind == "bar"
                val slot = (if (horizontal) height else width) / indices.size
                val zero = if (horizontal) left + normalizedFraction(0.0)*width else bottom + (primary?.zero() ?: normalizedFraction(0.0))*height
                stroke(0xB0B0B0); stream.setLineWidth(0.5f)
                if (horizontal) line(zero,bottom,zero,bottom+height) else line(left,zero,left+width,zero)
                fun ticksFor(spec: XlsxCachedChart.ValueAxis?,ticks: List<Float>,horizontalAxis: Boolean,
                    major: Boolean,far: Boolean=false) {
                    if(spec==null) return
                    val mode=if(major) spec.majorTickMark else spec.minorTickMark
                    val len=if(major) 4f else 3f
                    val inside=if(mode in setOf("in","cross")) len else 0f
                    val outside=if(mode in setOf("out","cross")) len else 0f
                    if(inside+outside<=0f) return
                    stroke(0x555555); stream.setLineWidth(0.5f)
                    for(f in ticks) {
                        val x=left+f*width; val y=bottom+f*height
                        if(horizontalAxis) line(x,bottom-outside,x,bottom+inside)
                        else if(far) line(left+width-inside,y,left+width+outside,y)
                        else line(left-outside,y,left+inside,y)
                    }
                }
                fun minorAxis(axis: SharedChartValueAxes.Scale?,far: Boolean) {
                    if(axis==null) return
                    val spec=axis.axis
                    val ticks=axis.minorTicks()
                    for(f in ticks) {
                        val x=left+f*width; val y=bottom+f*height
                        if(spec.minorGridlines) {
                            if(horizontal) painter.line(x,bottom,x,bottom+height,spec.minorGridStroke,0xECEFF1,0.4f)
                            else painter.line(left,y,left+width,y,spec.minorGridStroke,0xECEFF1,0.4f)
                        }
                    }
                    ticksFor(spec,ticks,horizontal && !far,major=false,far=far)
                }
                minorAxis(primary,false);minorAxis(secondary,true)
                val primaryTicks=primary?.ticks() ?: (0..4).map { it/4f }
                val primarySpec=primary?.axis
                for (f in primaryTicks) {
                    val normalized = min + (high - min)*f
                    val v = normalized * maxAbs
                    val value = primary?.tick(f) ?: if (percentStacked) String.format(java.util.Locale.US, "%.0f%%", normalized*100)
                        else if (v.isFinite()) String.format(java.util.Locale.US, "%.4g", v)
                        else String.format(java.util.Locale.US, "%.4g x %.4g", normalized, maxAbs)
                    if (horizontal) {
                        val x = left + f*width
                        if(primarySpec?.majorGridlines!=false)
                            painter.line(x,bottom,x,bottom+height,primarySpec?.majorGridStroke,0xE0E0E0,0.5f)
                        label(value,x-10f,bottom-25f,8f)
                    } else {
                        val y = bottom + f*height
                        if(primarySpec?.majorGridlines!=false)
                            painter.line(left,y,left+width,y,primarySpec?.majorGridStroke,0xE0E0E0,0.5f)
                        label(value,30f,y-3f,8f)
                    }
                }
                ticksFor(primarySpec,primaryTicks,horizontal,major=true,far=false)
                primarySpec?.axisStroke?.let {
                    if(horizontal) painter.line(left,bottom,left+width,bottom,it,0x555555,0.6f)
                    else painter.line(left,bottom,left,bottom+height,it,0x555555,0.6f)
                }
                secondary?.let { axis ->
                    val secTicks=axis.ticks()
                    for(f in secTicks) {
                        val y=bottom+f*height
                        if(axis.axis.majorGridlines && axis.axis.majorGridStroke!=null)
                            painter.line(left,y,left+width,y,axis.axis.majorGridStroke,0xE0E0E0,0.5f)
                        label(axis.tick(f),left+width+5f,y-3f,8f)
                    }
                    ticksFor(axis.axis,secTicks,horizontalAxis=false,major=true,far=true)
                    axis.axis.axisStroke?.let { painter.line(left+width,bottom,left+width,bottom+height,it,0x555555,0.6f) }
                }
                primarySpec?.displayUnitLabel?.let { lbl ->
                    if(horizontal) label(lbl,left+width/2f-20f,bottom-36f,8f,true)
                    else label(lbl,30f,bottom+height+10f,8f,true)
                }
                secondary?.axis?.displayUnitLabel?.let { lbl ->
                    label(lbl,left+width-30f,bottom+height+10f,8f,true)
                }
                stream.saveGraphicsState()
                try {
                if(dual.isNotEmpty() || dates!=null) {
                    stream.addRect(left,bottom,width,height)
                    stream.clip()
                }
                for ((seriesIndex, series) in chart.series.withIndex()) {
                    checkpoint()
                    val axis=dual[series.valueAxisId]
                    val points=mutableListOf<Pair<Float,Float>?>()
                    val barCount=if(combo) comboBarCount else chart.series.size
                    for ((local, index) in indices.withIndex()) {
                        val isLine = chart.kind == "line" || (combo && series.chartKind == "line")
                        val raw = series.values[index]
                        val v = if (isLine) chart.blankDisplay.lineValue(raw) else raw
                        if (v == null) {
                            if (isLine && chart.blankDisplay.breakOnMissing()) points.add(null)
                            continue
                        }
                        val position = if (horizontal) bottom + height - slot*(local+0.5f) else left + (dates?.let { it.fractionAt(index)*width } ?: (slot*(local+0.5f)))
                        if (isLine) {
                            val y = bottom + (axis?.fraction(v) ?: fraction(v))*height
                            points.add(position to y)
                        } else {
                            val fallback=series.rgb ?: palette[seriesIndex]
                            val ink=SharedChartInk.pointInk(series,index,fallback)
                            val outline=SharedChartInk.pointStroke(series,index)
                            val ordinal = if (combo) chart.series.take(seriesIndex).count { it.chartKind == "column" } else seriesIndex
                            val band=SharedChartCategoryBars.band(chart.categoryBars,ordinal,barCount,stacked)
                            val offset=if(horizontal) bottom+height-slot*(local+band.second) else left+slot*(local+band.first)
                            val bandWidth=slot*(band.second-band.first)
                            val segment = if (stacked) stacks[seriesIndex][index] ?: continue else
                                XlsxStackedChart.Segment(0.0, v / maxAbs)
                            val start = axis?.zero() ?: normalizedFraction(segment.start)
                            val end = axis?.fraction(v) ?: normalizedFraction(segment.end)
                            if (horizontal) {
                                val x1 = left + start*width; val x2 = left + end*width
                                painter.rect(minOf(x1,x2),offset,kotlin.math.abs(x2-x1),bandWidth,ink,outline,fallback)
                            } else {
                                val y1 = bottom + start*height; val y2 = bottom + end*height
                                val dateBand=dates?.columnBand(index,ordinal,chart.series.size,stacked)
                                val x=dateBand?.let { left+it.first*width } ?: offset
                                val barWidth=dateBand?.let { (it.second-it.first)*width } ?: bandWidth
                                painter.rect(x,minOf(y1,y2),barWidth,kotlin.math.abs(y2-y1),ink,outline,fallback)
                            }
                        }
                    }
                    val fallback=series.rgb ?: palette[seriesIndex]
                    painter.polyline(points,series,fallback,1.4f)
                    for(point in points.filterNotNull()) XlsxChartMarker.draw(stream,series.markerSymbol,series.markerSizePt,
                        point.first,point.second,4f,series.markerFill,series.markerStroke,fallback,painter)
                }
                } finally { stream.restoreGraphicsState() }
                if(dates!=null) for(day in dates.ticks) {
                    label(dates.label(day),left+dates.fraction(day)*width-22f,bottom-12f,8f)
                } else for ((local,index) in indices.withIndex()) {
                    if (horizontal) label((index+1).toString(),80f,bottom+height-slot*(local+0.5f)-3f,8f)
                    else label((index+1).toString(),left+slot*(local+0.5f)-3f,bottom-12f,8f)
                }
                // Index labels and a numeric cache table make small bars, missing values and
                // category order auditable independently from the simplified chart graphics.
                val column = 570f / chart.series.size
                for ((i,series) in chart.series.withIndex()) {
                    val fallback=series.rgb ?: palette[i]
                    val isLine=chart.kind=="line" || (combo && series.chartKind=="line")
                    val legendInk=SharedChartInk.resolveInk(if(isLine) series.stroke?.ink else series.fill,fallback)
                    painter.rect(230f+i*column,231f,8f,8f,legendInk,if(isLine) null else series.stroke,fallback)
                    label(series.name.take(if(dual.size<=1) 14 else 10)+(if(dual.size>1) dual[series.valueAxisId]?.let {
                        if(it.axis.position=="r") " (R)" else " (L)" } ?: "" else ""),241f+i*column,231f,8f)
                }
                for ((local,index) in indices.withIndex()) {
                    val y = 213f-local*14f
                    label((index+1).toString() + " " + (chart.categories[index] ?: "(missing category)").take(30),30f,y,8f)
                    for ((i,series) in chart.series.withIndex())
                        label(series.values[index]?.let { String.format(java.util.Locale.US,"%.7g",it) } ?: "(missing)",230f+i*column,y,8f)
                }
                label("Cache table preserves missing points; line blank display: " +
                    chart.blankDisplay.name.lowercase(java.util.Locale.ROOT) + ". Labels abbreviated.", 30f, 28f, 8f)
            }
        }
    }

    /** Saved numerical pairs are drawn on actual XY axes; no categorical spacing. */
    private fun renderCachedScatterChart(pdf: PDDocument, sheet: String, chart: XlsxCachedChart,
        checkpoint: () -> Unit,shapedCells: SpreadsheetShapedCells) {
        val palette = intArrayOf(0x2463A0,0xD15A36,0x36845B,0x8354AA,0xA47715)
        require(chart.series.size in 1..6 && chart.scatterStyle in setOf("marker","line","lineMarker"))
        val (xAxis,yAxis)=XlsxScatterGeometry.build(chart)
        val segments = chart.categories.indices.chunked(12)
        for ((panel, indices) in segments.withIndex()) {
            checkpoint()
            require(pdf.numberOfPages < SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
            val page = PDPage(PDRectangle(842f,595f))
            pdf.addPage(page)
            PDPageContentStream(pdf,page).use { stream ->
                val painter=PdfChartPaint(stream,pdf)
                fun textAt(s: String, x: Float, y: Float, size: Float = 9f) {
                    shapedCells.label(page,stream,s,x,y,size,812f-x)
                }
                textAt(sheet.take(70) + " / XY scatter (cached) " + (panel+1),30f,565f,11f)
                textAt(chart.title.take(95),30f,545f,13f)
                textAt("Numeric XY coordinates; cached data only, not recalculated" +
                    (chart.sourceAnchor?.let { " / cells $it" } ?: ""),30f,529f)
                val left = 98f; val bottom = 272f; val width = 672f; val height = 234f
                stream.setStrokingColor(210,210,210); stream.setLineWidth(0.6f)
                fun axisTicks(spec: XlsxCachedChart.ValueAxis?,ticks: List<Float>,horizontalAxis: Boolean,major: Boolean) {
                    if(spec==null) return
                    val mode=if(major) spec.majorTickMark else spec.minorTickMark
                    val len=if(major) 4f else 3f
                    val inside=if(mode in setOf("in","cross")) len else 0f
                    val outside=if(mode in setOf("out","cross")) len else 0f
                    if(inside+outside<=0f) return
                    stream.setStrokingColor(85,85,85); stream.setLineWidth(0.5f)
                    for(f in ticks) {
                        val x=left+f*width; val y=bottom+f*height
                        if(horizontalAxis) { stream.moveTo(x,bottom-outside); stream.lineTo(x,bottom+inside); stream.stroke() }
                        else { stream.moveTo(left-outside,y); stream.lineTo(left+inside,y); stream.stroke() }
                    }
                }
                fun minorAxis(spec: XlsxCachedChart.ValueAxis?,ticks: List<Float>,horizontalAxis: Boolean) {
                    if(spec==null) return
                    for(f in ticks) {
                        val x=left+f*width;val y=bottom+f*height
                        if(spec.minorGridlines) {
                            if(horizontalAxis) painter.line(x,bottom,x,bottom+height,spec.minorGridStroke,0xECEFF1,0.4f)
                            else painter.line(left,y,left+width,y,spec.minorGridStroke,0xECEFF1,0.4f)
                        }
                    }
                    axisTicks(spec,ticks,horizontalAxis,major=false)
                }
                val sxSpec=chart.scatterAxes?.x
                val sySpec=chart.scatterAxes?.y
                val xMajorTicks=xAxis.ticks()
                val yMajorTicks=yAxis.ticks()
                minorAxis(sxSpec,xAxis.minorTicks(),true)
                minorAxis(sySpec,yAxis.minorTicks(),false)
                for (f in xMajorTicks) {
                    val x=left+f*width
                    if(sxSpec?.majorGridlines!=false)
                        painter.line(x,bottom,x,bottom+height,sxSpec?.majorGridStroke,0xD2D2D2,0.5f)
                    textAt(xAxis.label(f),x-12f,bottom-20f,8f)
                }
                for (f in yMajorTicks) {
                    val y=bottom+f*height
                    if(sySpec?.majorGridlines!=false)
                        painter.line(left,y,left+width,y,sySpec?.majorGridStroke,0xD2D2D2,0.5f)
                    textAt(yAxis.label(f),30f,y-3f,8f)
                }
                axisTicks(sxSpec,xMajorTicks,true,major=true)
                axisTicks(sySpec,yMajorTicks,false,major=true)
                sxSpec?.axisStroke?.let { painter.line(left,bottom,left+width,bottom,it,0x555555,0.6f) }
                sySpec?.axisStroke?.let { painter.line(left,bottom,left,bottom+height,it,0x555555,0.6f) }
                sxSpec?.displayUnitLabel?.let { lbl -> textAt(lbl,left+width/2f-20f,bottom-34f,8f) }
                sySpec?.displayUnitLabel?.let { lbl -> textAt(lbl,30f,bottom+height+10f,8f) }
                for ((seriesIndex,series) in chart.series.withIndex()) {
                    checkpoint()
                    require(series.xValues.size == series.values.size)
                    val rgb = series.rgb ?: palette[seriesIndex%palette.size]
                    stream.setStrokingColor(rgb ushr 16 and 255,rgb ushr 8 and 255,rgb and 255)
                    stream.setNonStrokingColor(rgb ushr 16 and 255,rgb ushr 8 and 255,rgb and 255)
                    stream.setLineWidth(series.strokeWidthPt ?: 1.3f)
                    stream.saveGraphicsState()
                    try {
                    stream.addRect(left,bottom,width,height);stream.clip()
                    val points=mutableListOf<Pair<Float,Float>?>()
                    for (index in indices) {
                        checkpoint()
                        val x = series.xValues.getOrNull(index)
                        val y = series.values.getOrNull(index)
                        if (x == null || y == null) { points.add(null); continue }
                        val px = left+xAxis.fraction(x)*width
                        val py = bottom+yAxis.fraction(y)*height
                        points.add(px to py)
                    }
                    if(chart.scatterStyle!="marker") painter.polyline(points,series,rgb,1.3f)
                    if(chart.scatterStyle!="line") for(point in points.filterNotNull())
                        XlsxChartMarker.draw(stream,series.markerSymbol,series.markerSizePt,point.first,point.second,4f,
                            series.markerFill,series.markerStroke,rgb,painter)
                    } finally { stream.restoreGraphicsState() }
                    textAt(series.name.take(15),30f+seriesIndex*125f,238f,8f)
                }
                for ((local,index) in indices.withIndex()) {
                    val y = 215f - local*14f
                    textAt("Point " + (index+1),30f,y,8f)
                    for ((j,series) in chart.series.withIndex()) {
                        val x = series.xValues.getOrNull(index)
                        val v = series.values.getOrNull(index)
                        val pair = if (x == null || v == null) "(missing)" else
                            String.format(java.util.Locale.US,"%.3g, %.3g",x,v)
                        textAt(pair,150f+j*110f,y,8f)
                    }
                }
                textAt("Paired coordinates; gaps are not interpolated. Source axes and styling may differ.",30f,28f,8f)
            }
        }
    }

    /** Render a single complete pie; splitting the denominator across pages would mislead. */
    private fun renderCachedPieChart(pdf: PDDocument, sheet: String, chart: XlsxCachedChart, checkpoint: () -> Unit,
        shapedCells: SpreadsheetShapedCells) {
        checkpoint()
        val values = chart.series.first().values
        val shares = XlsxPieChartPainter.shares(values)
        val series=chart.series.first()
        val colors=values.indices.map { SharedChartInk.pointInk(series,it,XlsxPieChartPainter.palette[it]) }
        val outlines=values.indices.map { SharedChartInk.pointStroke(series,it) }
        require(pdf.numberOfPages < SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
        val page = PDPage(PDRectangle(842f, 595f))
        pdf.addPage(page)
        PDPageContentStream(pdf, page).use { stream ->
            fun label(text: String, x: Float, y: Float, size: Float = 10f) {
                shapedCells.label(page,stream,text,x,y,size,812f-x)
            }
            fun color(rgb: Int) = stream.setNonStrokingColor(rgb ushr 16 and 255, rgb ushr 8 and 255, rgb and 255)
            label(sheet.take(70) + " / Cached pie chart", 30f,565f,12f)
            label(chart.title.take(85),30f,543f,14f)
            label("Saved chart cache; reconstructed appearance, not recalculated",30f,523f)
            val cx = 225f; val cy = 300f; val radius = 170f
            val painter=PdfChartPaint(stream,pdf)
            XlsxPieChartPainter.drawChart(stream,chart,cx,cy,radius,checkpoint,pdf)
            if(chart.series.size>1) {
                val count=chart.series.size
                val colWidth=252f/count
                label("Ring order: inner to outer",430f,500f,9f)
                for((j,s) in chart.series.withIndex()) label((j+1).toString()+": "+s.name.take(12),
                    554f+j*colWidth,481f,7f)
                val ringShares=chart.series.map { XlsxPieChartPainter.shares(it.values) }
                for(i in chart.categories.indices) {
                    checkpoint()
                    val y=460f-i*26f
                    label((chart.categories[i] ?: "(missing)").take(16),430f,y,8f)
                    for((j,s) in chart.series.withIndex()) {
                        val x=554f+j*colWidth
                        val fallback=XlsxPieChartPainter.palette[i]
                        painter.rect(x,y-2f,6f,6f,SharedChartInk.pointInk(s,i,fallback),SharedChartInk.pointStroke(s,i),fallback)
                        label(if(s.values[i]==null) "-" else String.format(java.util.Locale.US,"%.0f%%",ringShares[j][i]*100),
                            x+8f,y,7f)
                    }
                }
                label("Each ring is normalized separately; missing values excluded.",30f,60f,9f)
                label("Category and series labels abbreviated for display.",30f,44f,9f)
                return@use
            }
            for ((i,v) in values.withIndex()) {
                checkpoint()
                val share=shares[i]
                val y = 481f - i * 26f
                painter.rect(430f,y-3f,10f,10f,colors[i],outlines[i],XlsxPieChartPainter.palette[i])
                label((i+1).toString() + " " + (chart.categories[i] ?: "(missing category)").take(27),447f,y)
                label(v?.let { String.format(java.util.Locale.US,"%.7g",it) } ?: "(missing)",650f,y,9f)
                label(if (v == null) "-" else String.format(java.util.Locale.US,"%.2f%%",share*100),750f,y,9f)
            }
            label("Shares are relative to nonnegative saved values; missing values are excluded.",30f,60f,9f)
            label("Category labels and values abbreviated for display.",30f,44f,9f)
        }
    }

}
