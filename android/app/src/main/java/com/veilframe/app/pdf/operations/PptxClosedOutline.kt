package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import java.io.IOException
import kotlin.math.abs

/** Construct closed stroke ink from nested offset envelopes; no background
 * erasure and only one compositing operation, even for translucent compound ink.
 * Asymmetric band placement is defined outer-to-inner. */
internal object PptxClosedOutline {
    internal data class Interval(val low: Float,val high: Float)
    internal fun intervals(spec: PptxStrokeStyle.Spec): List<Interval> {
        val shift=if(spec.alignment=="in") spec.width/2 else 0f
        return PptxConnectorRenderer.bands(spec.compound).map {
            Interval((it.center-it.fraction/2)*spec.width+shift,(it.center+it.fraction/2)*spec.width+shift)
        }
    }
    /** Each dash has caps except a continuous painted join across the
     * closed contour seam. Distances refer to the original centerline. */
    internal data class Cap(val distance: Float,val start: Boolean,val runLength: Float=0f)
    internal fun dashCaps(length: Float,dash: List<Float>): List<Cap> {
        require(length.isFinite() && length>0f && dash.isNotEmpty() && dash.size%2==0 &&
            dash.all { it.isFinite() && it>0f })
        val runs=mutableListOf<Pair<Float,Float>>()
        var at=0f;var n=0
        while(at<length) {
            require(n<8192) { "Closed compound dash budget exceeded" }
            val next=minOf(length,at+dash[n%dash.size])
            require(next>at)
            if(n%2==0) runs.add(at to next)
            at=next;n++
        }
        val seam=runs.first().first==0f && runs.last().second==length
        return buildList {
            for((i,r) in runs.withIndex()) {
                if(!seam || i!=0) add(Cap(r.first,true,r.second-r.first))
                if(!seam || i!=runs.lastIndex) add(Cap(r.second,false,r.second-r.first))
            }
        }
    }
    fun draw(canvas: Canvas,path: Path,spec: PptxStrokeStyle.Spec,color: Int,
        shader: android.graphics.Shader?=null) {
        if(spec.width<=0f) return
        if(spec.compound=="sng" && spec.alignment=="ctr") {
            canvas.drawPath(path,spec.paint(color).apply { this.shader=shader });return
        }
        canvas.drawPath(ink(path,spec,color),Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color=color;style=Paint.Style.FILL;this.shader=shader
        })
    }
    internal fun ink(path: Path,spec: PptxStrokeStyle.Spec,color: Int): Path {
        if(spec.width<=0f) return Path()
        val measure=PathMeasure(path,false)
        var contours=0
        do {
            if(++contours>256 || !measure.isClosed || !measure.length.isFinite() || measure.length<=0f)
                throw IOException("Inset/compound outline requires bounded closed contours")
        } while(measure.nextContour())
        val capped=(spec.compound!="sng" || spec.alignment=="in") &&
            spec.dash.isNotEmpty() && spec.cap!="flat"
        fun combine(a: Path,b: Path,op: Path.Op): Path {
            val result=Path()
            if(!result.op(a,b,op)) throw IOException("Cannot resolve closed outline ink")
            return result
        }
        fun envelope(distance: Float): Path {
            if(distance<=0f) return Path()
            val out=Path()
            // Nested envelopes must share flat dash ends. Applying a round
            // cap to each envelope then subtracting yields crescent ends,
            // not individual caps on the actual bands.
            val pen=spec.paint(color).apply {
                strokeWidth=distance*2
                if(capped) strokeCap=Paint.Cap.BUTT
            }
            if(!pen.getFillPath(path,out)) throw IOException("Cannot expand closed outline")
            return out
        }
        fun side(a: Float,b: Float,inside: Boolean): Path {
            val outer=envelope(b)
            val ring=if(a>0f) combine(outer,envelope(a),Path.Op.DIFFERENCE) else outer
            return combine(ring,path,if(inside) Path.Op.INTERSECT else Path.Op.DIFFERENCE)
        }
        var ink=Path()
        for(band in intervals(spec)) {
            if(band.low<0) ink=combine(ink,side(abs(minOf(0f,band.high)),abs(band.low),false),Path.Op.UNION)
            if(band.high>0) ink=combine(ink,side(maxOf(0f,band.low),band.high,true),Path.Op.UNION)
        }
        if(capped) {
            measure.setPath(path,false)
            var totalCaps=0
            val pos=FloatArray(2);val tan=FloatArray(2);val probePos=FloatArray(2)
            val caps=Path()
            val bands=intervals(spec)
            val symmetric=spec.alignment=="ctr" && spec.compound in setOf("dbl","tri")
            var probes=0
            fun inward(): Float {
                // Determine which normal faces the filled region, including
                // holes and reversed contours. Tiny disks avoid integer Region
                // quantization. Ambiguous coincident boundaries fail closed.
                for(distance in listOf(.125f,.25f,.5f,1f,2f)) {
                    val step=minOf(distance,spec.width/4)
                    if(step<=0f) continue
                    fun classify(sign: Float): Int {
                        require(++probes<=65536) { "Closed outline normal probe budget exceeded" }
                        val probe=Path().apply {
                            addCircle(probePos[0]-tan[1]*step*sign,probePos[1]+tan[0]*step*sign,
                                step/8,Path.Direction.CW)
                        }
                        if(combine(probe,path,Path.Op.DIFFERENCE).isEmpty) return 1
                        if(combine(probe,path,Path.Op.INTERSECT).isEmpty) return -1
                        return 0
                    }
                    val left=classify(1f);val right=classify(-1f)
                    if(left==1 && right==-1) return 1f
                    if(left==-1 && right==1) return -1f
                }
                throw IOException("Ambiguous compound outline inward normal")
            }
            do {
                val ends=dashCaps(measure.length,spec.dash)
                totalCaps+=ends.size
                require(totalCaps<=8192) { "Closed compound cap budget exceeded" }
                for(end in ends) {
                    // At a corner, sample just inside the painted run rather
                    // than using the tangent of the next unpainted segment.
                    val step=minOf(0.5f,end.runLength/4)
                    val at=(end.distance+if(end.start) step else -step).coerceIn(0f,measure.length)
                    if(!measure.getPosTan(end.distance,pos,null) ||
                        !measure.getPosTan(at,probePos,tan) || (pos+tan+probePos).any { !it.isFinite() })
                        throw IOException("Cannot resolve closed compound cap tangent")
                    val inwardSign=if(symmetric) 1f else inward()
                    for(band in bands) {
                        val half=(band.high-band.low)/2
                        val offset=(band.low+band.high)/2*inwardSign
                        val x=pos[0]-tan[1]*offset
                        val y=pos[1]+tan[0]*offset
                        if(spec.cap=="rnd") caps.addCircle(x,y,half,Path.Direction.CW)
                        else {
                            val direction=if(end.start) -1f else 1f
                            val dx=tan[0]*half*direction;val dy=tan[1]*half*direction
                            val nx=-tan[1]*half;val ny=tan[0]*half
                            // Keep all cap subpaths clockwise, independent
                            // of the direction of the contour and cap.
                            val a=if(end.start) -1f else 1f
                            caps.moveTo(x+nx*a,y+ny*a)
                            caps.lineTo(x+dx+nx*a,y+dy+ny*a)
                            caps.lineTo(x+dx-nx*a,y+dy-ny*a)
                            caps.lineTo(x-nx*a,y-ny*a)
                            caps.close()
                        }
                    }
                }
            } while(measure.nextContour())
            val capInk=if(spec.alignment=="in") combine(caps,path,Path.Op.INTERSECT) else caps
            ink=combine(ink,capInk,Path.Op.UNION)
        }
        return ink
    }
}
