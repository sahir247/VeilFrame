package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Shared cached pie geometry for appendix and in-place chart renderers. */
internal object XlsxPieChartPainter {
    val palette = intArrayOf(0x2463A0,0xD15A36,0x36845B,0x8354AA,0xA47715,0x247D82,
        0xAA4167,0x6D7C35,0x5264B4,0x9B653C,0x557D83,0x777777)

    fun shares(values: List<Double?>): List<Double> {
        require(values.size in 1..12 && values.all { it == null || (it.isFinite() && it>=0.0) })
        val max = values.filterNotNull().maxOrNull() ?: 0.0
        require(max>0.0) { "Pie has no positive cached value" }
        val total = values.sumOf { (it ?: 0.0)/max }
        return values.map { (it ?: 0.0)/max/total }
    }

    fun draw(stream: PDPageContentStream,shares: List<Double>,cx: Float,cy: Float,radius: Float,checkpoint: ()->Unit) =
        draw(stream,shares,cx,cy,radius,checkpoint,shares.indices.map { palette[it] },0)

    fun draw(stream: PDPageContentStream,shares: List<Double>,cx: Float,cy: Float,radius: Float,checkpoint: ()->Unit,
        colors: List<Int?>,firstSliceAngle: Int) {
        drawStyled(stream,shares,cx,cy,radius,checkpoint,colors.map { it?.let { rgb -> XlsxCachedChart.Ink(rgb) } },
            List(shares.size) { null },firstSliceAngle)
    }

    internal fun explosions(series: XlsxCachedChart.Series): List<Int> =
        series.values.indices.map { series.pointExplosions[it] ?: series.explosion }
    internal fun fittedRadius(radius: Float,explosions: List<Int>): Float {
        require(radius.isFinite() && radius>0f && explosions.all { it in 0..400 })
        return radius/(1f+(explosions.maxOrNull() ?: 0)/100f)
    }

    fun drawStyled(stream: PDPageContentStream,shares: List<Double>,cx: Float,cy: Float,radius: Float,checkpoint: ()->Unit,
        colors: List<XlsxCachedChart.Ink?>,outlines: List<XlsxCachedChart.Stroke?>,firstSliceAngle: Int,
        hole: Int=0,explosions: List<Int> = List(shares.size) { 0 }) {
        require(radius.isFinite() && radius>0f && colors.size==shares.size && outlines.size==shares.size && firstSliceAngle in 0..360)
        require(hole==0 || hole in 10..90)
        require(explosions.size==shares.size)
        val r=fittedRadius(radius,explosions)
        val inner=r*hole/100f
        val painter=PdfChartPaint(stream)
        var angle = Math.PI/2-Math.toRadians(firstSliceAngle.toDouble())
        for ((index,share) in shares.withIndex()) {
            checkpoint()
            if (share<=0.0) continue
            val sweep = -2*Math.PI*share
            val start=angle
            angle+=sweep
            val fill=colors[index]
            val outline=outlines[index]
            val offset=r*explosions[index]/100f
            val mid=start+sweep/2
            val xCenter=cx+offset*cos(mid).toFloat()
            val yCenter=cy+offset*sin(mid).toFloat()
            painter.closed(fill,outline,palette[index]) {
                fun x(rad: Float,a: Double)=xCenter+rad*cos(a).toFloat()
                fun y(rad: Float,a: Double)=yCenter+rad*sin(a).toFloat()
                fun arc(rad: Float,from: Double,extent: Double) {
                    var cursor=from
                    val segments=ceil(abs(extent)/(Math.PI/2)).toInt().coerceAtLeast(1)
                    val delta=extent/segments
                    repeat(segments) {
                        val end=cursor+delta
                        val k=(4.0/3.0*tan(delta/4.0)).toFloat()
                        val x0=cos(cursor).toFloat();val y0=sin(cursor).toFloat()
                        val x1=cos(end).toFloat();val y1=sin(end).toFloat()
                        stream.curveTo(xCenter+rad*(x0-k*y0),yCenter+rad*(y0+k*x0),
                            xCenter+rad*(x1+k*y1),yCenter+rad*(y1-k*x1),xCenter+rad*x1,yCenter+rad*y1)
                        cursor=end
                    }
                }
                val full=share>=1.0-1e-12
                if(inner==0f && !full) {
                    stream.moveTo(xCenter,yCenter);stream.lineTo(x(r,start),y(r,start))
                } else stream.moveTo(x(r,start),y(r,start))
                arc(r,start,sweep)
                if(inner>0f) {
                    if(full) { stream.closePath();stream.moveTo(x(inner,start+sweep),y(inner,start+sweep)) }
                    else stream.lineTo(x(inner,start+sweep),y(inner,start+sweep))
                    arc(inner,start+sweep,-sweep)
                }
                stream.closePath()
            }
        }
    }
}
