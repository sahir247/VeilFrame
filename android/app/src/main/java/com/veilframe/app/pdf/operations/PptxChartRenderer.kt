package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Reconstructs supported saved caches in their graphic-frame bounds.
 * Not an Office chart-layout engine; no workbook recalculation or external fetch.
 */
internal object PptxChartRenderer {
    private val palette=intArrayOf(0xff2463a0.toInt(),0xffd15a36.toInt(),0xff36845b.toInt(),
        0xff8354aa.toInt(),0xffa47715.toInt(),0xff247d82.toInt(),0xffab4574.toInt(),
        0xff6d7e35.toInt(),0xff478caa.toInt(),0xff7f6c52.toInt(),0xffba8743.toInt(),0xff797979.toInt())
    private fun color(series: XlsxCachedChart.Series,i: Int)=series.rgb?.let { it or 0xff000000.toInt() } ?: palette[i%palette.size]
    private fun format(v: Double)=String.format(java.util.Locale.ROOT,"%.4g",v)

    fun draw(canvas: Canvas,chart: XlsxCachedChart,box: RectF,scale: Float,
             transparentBackground: Boolean=false,checkpoint: ()->Unit) {
        require(box.width() in 100f..8192f && box.height() in 70f..8192f &&
            scale.isFinite() && scale>0f && chart.series.size in 1..6 &&
            chart.categories.size in 1..240) { "Slide chart exceeds supported frame geometry" }
        val dual=SharedChartValueAxes.build(chart)
        val primary=dual.values.singleOrNull { it.axis.position=="l" }
        val secondary=dual.values.singleOrNull { it.axis.position=="r" }
        val showDualTags=primary!=null && secondary!=null
        val chartFontFamily=if(transparentBackground) "Arial" else null
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val w=box.width(); val h=box.height()
        val font=(9f*scale).coerceIn(7f,minOf(w,h)/8)
        val pad=maxOf(4f,font*0.5f)
        val lineH=font*1.55f
        val axisTextColor=chart.axisTextRgb?.let { it or 0xff000000.toInt() } ?: Color.BLACK
        val titleSize=chart.titleSizePt?.let { (it*scale).coerceIn(7f,minOf(w,h)/4f) } ?: font
        val titleLineH=if(chart.titleSizePt!=null) titleSize*1.45f else lineH
        val titleBold=chart.titleBold ?: (chart.titleSizePt==null)
        fun label(value: String,x: Float,y: Float,width: Float,height: Float=lineH,align: String="LEFT",
                  bold: Boolean=false,textSize: Float=font,textColor: Int=axisTextColor) {
            if(value.isBlank()) return
            if(width<4f || height<1f) throw IOException("Slide chart label has no visible rectangle")
            PptxTextLayout.draw(canvas,listOf(PptxTextLayout.Paragraph(listOf(
                PptxTextLayout.Run(value,textSize,textColor,family=chartFontFamily,bold=bold)),align)),x,y,width,height)
        }
        fun rect(x1: Float,y1: Float,x2: Float,y2: Float,rgb: Int) {
            paint.color=rgb; paint.style=Paint.Style.FILL
            canvas.drawRect(min(x1,x2),min(y1,y2),max(x1,x2),max(y1,y2),paint)
        }
        fun line(x: Float,y: Float,x2: Float,y2: Float,rgb: Int,stroke: Float=1f) {
            paint.color=rgb; paint.style=Paint.Style.STROKE; paint.strokeWidth=stroke
            canvas.drawLine(x,y,x2,y2,paint)
        }
        fun applyGradient(paint: Paint,ink: XlsxCachedChart.Ink,bounds: RectF) {
            val g=ink.gradient ?: return
            require(bounds.width()>0f && bounds.height()>0f) { "Invalid chart gradient bounds" }
            val colors=g.stops.map { ((it.alpha ?: ink.alpha) shl 24) or it.rgb }.toIntArray()
            val stops=g.stops.map { it.position }.toFloatArray()
            paint.shader=if(g.radial) android.graphics.RadialGradient(0f,0f,1f,colors,stops,
                android.graphics.Shader.TileMode.CLAMP).apply {
                setLocalMatrix(android.graphics.Matrix().apply {
                    setScale(bounds.width()/2,bounds.height()/2)
                    postTranslate(bounds.centerX(),bounds.centerY())
                })
            } else {
                val e=PptxTablePaint.endpoints(bounds.left,bounds.top,bounds.width(),bounds.height(),g.angle,g.scaled)
                android.graphics.LinearGradient(e[0],e[1],e[2],e[3],colors,stops,android.graphics.Shader.TileMode.CLAMP)
            }
            paint.alpha=255
        }
        fun pen(ink: XlsxCachedChart.Ink,spec: XlsxCachedChart.Stroke?,width: Float,path: Path)=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=SharedChartInk.argb(ink);style=Paint.Style.STROKE;strokeWidth=width
            strokeCap=when(spec?.cap) { "rnd" -> Paint.Cap.ROUND;"sq" -> Paint.Cap.SQUARE;else -> Paint.Cap.BUTT }
            strokeJoin=when(spec?.join) { "round" -> Paint.Join.ROUND;"bevel" -> Paint.Join.BEVEL;else -> Paint.Join.MITER }
            strokeMiter=spec?.miterLimit ?: 4f
            val dash=SharedChartInk.dashes(spec,width)
            if(dash.isNotEmpty()) pathEffect=android.graphics.DashPathEffect(dash,0f)
            if(ink.gradient!=null) {
                val bounds=RectF().also { path.computeBounds(it,true) }
                if(bounds.width()<=0f) { bounds.left-=width/2;bounds.right+=width/2 }
                if(bounds.height()<=0f) { bounds.top-=width/2;bounds.bottom+=width/2 }
                applyGradient(this,ink,bounds)
            }
        }
        fun styledLine(x1: Float,y1: Float,x2: Float,y2: Float,spec: XlsxCachedChart.Stroke?,
            fallbackRgb: Int,defaultWidth: Float) {
            val ink=SharedChartInk.resolveInk(spec?.ink,fallbackRgb) ?: return
            val path=Path().apply { moveTo(x1,y1); lineTo(x2,y2) }
            canvas.drawPath(path,pen(ink,spec,(spec?.widthPt ?: defaultWidth)*scale,path))
        }
        fun closed(path: Path,fill: XlsxCachedChart.Ink?,outline: XlsxCachedChart.Stroke?,fallback: Int,
            gradientBounds: RectF?=null) {
            fill?.let { ink -> canvas.drawPath(path,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color=SharedChartInk.argb(ink)
                if(ink.gradient!=null) applyGradient(this,ink,
                    gradientBounds ?: RectF().also { path.computeBounds(it,true) })
            }) }
            SharedChartInk.outlineInk(outline,fallback)?.let {
                canvas.drawPath(path,pen(it,outline,(outline?.widthPt ?: 1f)*scale,path))
            }
        }
        fun closedRect(x1: Float,y1: Float,x2: Float,y2: Float,fill: XlsxCachedChart.Ink?,
            outline: XlsxCachedChart.Stroke?,fallback: Int) {
            if(x1==x2 || y1==y2) return
            val path=Path().apply { addRect(min(x1,x2),min(y1,y2),max(x1,x2),max(y1,y2),Path.Direction.CW) }
            closed(path,fill,outline,fallback)
        }
        fun marker(x: Float,y: Float,s: XlsxCachedChart.Series,rgb: Int) {
            val size=((s.markerSizePt ?: 4f)*scale).coerceIn(2f,36f)
            val r=size/2
            if(s.markerSymbol=="none") return
            val path=Path()
            val half=size/10
            fun bar(x1: Float,y1: Float,x2: Float,y2: Float) {
                path.addRect(x1,y1,x2,y2,Path.Direction.CW)
            }
            fun diagonal(up: Boolean) {
                val sign=if(up) -1 else 1
                path.moveTo(x-r,y+sign*(r-2*half))
                path.lineTo(x-r+2*half,y+sign*r)
                path.lineTo(x+r,y-sign*(r-2*half))
                path.lineTo(x+r-2*half,y-sign*r)
                path.close()
            }
            when(s.markerSymbol ?: "square") {
                "circle" -> path.addCircle(x,y,r,Path.Direction.CW)
                "square" -> bar(x-r,y-r,x+r,y+r)
                "diamond" -> { path.moveTo(x,y-r); path.lineTo(x+r,y); path.lineTo(x,y+r); path.lineTo(x-r,y); path.close() }
                "triangle" -> { path.moveTo(x,y-r); path.lineTo(x+r,y+r); path.lineTo(x-r,y+r); path.close() }
                "dot" -> bar(x-r/2,y-half,x+r/2,y+half)
                "dash" -> bar(x-r,y-half,x+r,y+half)
                "plus","x","star" -> {
                    if(s.markerSymbol!="x") { bar(x-r,y-half,x+r,y+half); bar(x-half,y-r,x+half,y+r) }
                    if(s.markerSymbol!="plus") { diagonal(true); diagonal(false) }
                }
                else -> throw IOException("Unsupported chart marker")
            }
            closed(path,SharedChartInk.resolveInk(s.markerFill,rgb),s.markerStroke,rgb)
        }

        val saved=canvas.save()
        try {
            canvas.clipRect(box)
            if(chart.chartFill!=null) {
                if(chart.chartFill.rgb!=null) closedRect(box.left,box.top,box.right,box.bottom,chart.chartFill,null,chart.chartFill.rgb)
            } else if(!transparentBackground) {
                rect(box.left,box.top,box.right,box.bottom,Color.WHITE)
            }
            val titleY=if(chart.titleSizePt!=null) box.top+pad*1.5f else box.top+pad
            label(chart.title,box.left+pad,titleY,w-2*pad,titleLineH,"CENTER",titleBold,titleSize,Color.BLACK)
            val legendTop=titleY+titleLineH+(if(chart.titleSizePt!=null) pad*1.5f else 0f)
            if(chart.kind=="pie") {
                val pieWidth=w*0.55f-2*pad
                val pieHeight=box.bottom-legendTop-2*pad
                val diameter=minOf(pieWidth,pieHeight)
                val multi=chart.series.size>1
                val rows=chart.categories.size+if(multi) 1 else 0
                require(diameter>12f && lineH*rows<=pieHeight) { "Slide pie legend exceeds frame" }
                val cx=box.left+pad+pieWidth/2
                val cy=legendTop+pad+pieHeight/2
                val rings=XlsxPieChartPainter.rings(chart,diameter/2)
                for(ring in rings) {
                    val radius=ring.outer;val inner=ring.inner
                    var angle=-90f+chart.firstSliceAngle
                    for((i,share) in ring.shares.withIndex()) {
                        checkpoint()
                        val sweep=(share*360).toFloat()
                        val fallback=XlsxPieChartPainter.palette[i]
                        val ink=SharedChartInk.pointInk(ring.series,i,fallback)
                        val outline=SharedChartInk.pointStroke(ring.series,i)
                        if(sweep>0) {
                            val mid=Math.toRadians((angle+sweep/2).toDouble())
                            val offset=radius*ring.explosions[i]/100f
                            val x=cx+offset*kotlin.math.cos(mid).toFloat()
                            val y=cy+offset*kotlin.math.sin(mid).toFloat()
                            val oval=RectF(x-radius,y-radius,x+radius,y+radius)
                            val hole=RectF(x-inner,y-inner,x+inner,y+inner)
                            val wedge=Path()
                            if(share>=1.0-1e-12) {
                                wedge.addOval(oval,Path.Direction.CW)
                                if(inner>0f) wedge.addOval(hole,Path.Direction.CCW)
                            } else {
                                if(inner==0f) wedge.moveTo(x,y)
                                wedge.arcTo(oval,angle,sweep,inner>0f)
                                if(inner>0f) wedge.arcTo(hole,angle+sweep,-sweep,false)
                                wedge.close()
                            }
                            closed(wedge,ink,outline,fallback,oval)
                        }
                        angle+=sweep
                    }
                }
                val x=box.left+w*0.55f
                val swatch=font+pad
                if(multi) label("Rings: "+chart.series.joinToString(" / ") { it.name },
                    x,legendTop+pad,box.right-x-pad)
                for(i in chart.categories.indices) {
                    val y=legendTop+pad+(i+if(multi) 1 else 0)*lineH
                    for((j,ring) in rings.withIndex()) {
                        val fallback=XlsxPieChartPainter.palette[i]
                        closedRect(x+j*swatch,y+pad,x+j*swatch+font,y+pad+font,
                            SharedChartInk.pointInk(ring.series,i,fallback),SharedChartInk.pointStroke(ring.series,i),fallback)
                    }
                    val tx=x+rings.size*swatch
                    label(chart.categories[i].orEmpty(),tx,y,box.right-tx-pad)
                }
                return
            }
            val legendSpec=chart.legend
            val legendPos=legendSpec?.position ?: "t"
            val legendVisible=legendPos!="none"
            val legendOverlay=legendSpec?.overlay==true
            val horizontal=chart.kind=="bar"
            val leftDisplayLabel=if(!horizontal) primary?.axis?.displayUnitLabel else null
            val scatterYDisplayLabel=if(chart.kind=="scatter") chart.scatterAxes?.y?.displayUnitLabel else null
            val hasLeftYUnit=(leftDisplayLabel!=null || scatterYDisplayLabel!=null)
            val hasRightYUnit=(!horizontal && secondary?.axis?.displayUnitLabel!=null)
            val hasXUnit=(horizontal && primary?.axis?.displayUnitLabel!=null) ||
                chart.scatterAxes?.x?.displayUnitLabel!=null
            val measurePaint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=font }
            val yTickBand=if(primary!=null && !horizontal && chart.kind!="scatter") {
                val maxTickW=primary.ticks().maxOfOrNull { measurePaint.measureText(primary.tick(it)) } ?: 0f
                maxOf(font*2.8f,maxTickW+pad*2.5f+4f)
            } else maxOf(font*4.2f,w*0.12f)
            val leftUnitBand=if(hasLeftYUnit) font*1.45f+pad*0.6f else 0f
            val rightUnitBand=if(hasRightYUnit) lineH+pad*0.4f else 0f
            val xUnitBanner=if(hasXUnit) lineH+pad*0.4f else 0f
            val legendTopBand=if(legendVisible && !legendOverlay && legendPos in setOf("t","tr")) lineH+pad*0.6f else 0f
            val legendBottomBand=if(legendVisible && !legendOverlay && legendPos=="b") lineH+pad*3.3f else 0f
            val legendSideW=if(legendVisible && !legendOverlay && legendPos in setOf("l","r")) maxOf(font*7f,w*0.18f) else 0f
            val left=box.left+leftUnitBand+yTickBand+(if(legendPos=="l") legendSideW else 0f)
            val top=legendTop+pad*0.5f+legendTopBand
            val right=box.right-(if(secondary!=null) rightUnitBand+maxOf(font*4.2f,w*0.12f) else pad*1.3f+font*0.5f)-(if(legendPos=="r") legendSideW else 0f)
            val bottom=box.bottom-pad-lineH-xUnitBanner-legendBottomBand
            val pw=right-left; val ph=bottom-top
            require(pw>12f && ph>12f)
            if(chart.plotFill?.rgb!=null) {
                closedRect(left,top,right,bottom,chart.plotFill,null,chart.plotFill.rgb)
            }
            if(legendVisible) {
                fun seriesTitle(s: XlsxCachedChart.Series)=s.name+(if(showDualTags) dual[s.valueAxisId]?.let {
                    if(it.axis.position=="r") " (R)" else " (L)" } ?: "" else "")
                if(legendPos in setOf("l","r")) {
                    val lx=if(legendPos=="l") box.left+pad else right+pad+(if(secondary!=null) rightUnitBand+maxOf(font*4.2f,w*0.12f) else font)
                    val lw=(legendSideW-2*pad).coerceAtLeast(font*3f)
                    for((i,s) in chart.series.withIndex()) {
                        val y=top+i*lineH
                        val fallback=color(s,i)
                        val isLine=chart.kind in setOf("line","scatter") || chart.kind=="combo" && s.chartKind=="line"
                        val ink=SharedChartInk.resolveInk(if(isLine) s.stroke?.ink else s.fill,fallback)
                        closedRect(lx,y+pad*0.6f,lx+font,y+pad*0.6f+font,ink,if(isLine) null else s.stroke,fallback)
                        label(seriesTitle(s),lx+font+pad,y,lw-font-pad)
                    }
                } else if(legendSpec==null) {
                    val legendWidth=(w-2*pad)/chart.series.size
                    for((i,s) in chart.series.withIndex()) {
                        val x=box.left+pad+legendWidth*i
                        val fallback=color(s,i)
                        val isLine=chart.kind in setOf("line","scatter") || chart.kind=="combo" && s.chartKind=="line"
                        val ink=SharedChartInk.resolveInk(if(isLine) s.stroke?.ink else s.fill,fallback)
                        closedRect(x,legendTop+pad,x+font,legendTop+pad+font,ink,if(isLine) null else s.stroke,fallback)
                        label(seriesTitle(s),x+font+pad,legendTop,legendWidth-font-2*pad)
                    }
                } else {
                    val itemGap=pad*2f
                    val items=chart.series.mapIndexed { i, s ->
                        val title=seriesTitle(s)
                        val textW=measurePaint.measureText(title)+pad*0.5f
                        Triple(i,s,font+pad+textW)
                    }
                    val totalW=items.sumOf { it.third.toDouble() }.toFloat()+itemGap*maxOf(0,items.size-1)
                    var cursorX=box.left+maxOf(pad,(w-totalW)/2f)
                    val ly=if(legendPos=="b") box.bottom-pad*1.5f-lineH else legendTop+pad*0.2f
                    for((i,s,itemW) in items) {
                        val fallback=color(s,i)
                        val isLine=chart.kind in setOf("line","scatter") || chart.kind=="combo" && s.chartKind=="line"
                        val ink=SharedChartInk.resolveInk(if(isLine) s.stroke?.ink else s.fill,fallback)
                        closedRect(cursorX,ly+(lineH-font)/2f,cursorX+font,ly+(lineH+font)/2f,ink,if(isLine) null else s.stroke,fallback)
                        label(seriesTitle(s),cursorX+font+pad*0.6f,ly,itemW-font-pad*0.4f)
                        cursorX+=itemW+itemGap
                    }
                }
            }
            val scatter=chart.kind=="scatter"
            val maxAbs=chart.series.flatMap { it.values }.filterNotNull().maxOfOrNull { abs(it) }?.takeIf { it>0.0 } ?: 1.0
            val stacked=chart.kind in setOf("bar","column") && chart.grouping in setOf("stacked","percentStacked")
            val percent=stacked && chart.grouping=="percentStacked"
            val stacks=if(stacked) XlsxStackedChart.segments(chart,maxAbs,percent) else emptyList()
            val values=if(stacked) stacks.flatten().filterNotNull().flatMap { listOf(it.start,it.end) }
                else chart.series.flatMap { it.values }.filterNotNull().map { it/maxAbs }
            val low=minOf(0.0,values.minOrNull() ?: 0.0)
            val high=maxOf(0.0,values.maxOrNull() ?: 0.0)
            val span=(high-low).takeIf { it>0 } ?: 1.0
            fun f(value: Double)=((value-low)/span).toFloat().coerceIn(0f,1f)
            val xy=if(scatter) XlsxScatterGeometry.build(chart) else null
            val xAxis=xy?.first
            val yAxis=xy?.second
            fun drawUnitLabels(leftSpec: XlsxCachedChart.ValueAxis?,rightSpec: XlsxCachedChart.ValueAxis?,
                xSpec: XlsxCachedChart.ValueAxis?) {
                leftSpec?.displayUnitLabel?.let { lbl ->
                    val saveRot=canvas.save()
                    try {
                        canvas.translate(box.left+pad*2.7f,bottom)
                        canvas.rotate(-90f)
                        label(lbl,0f,0f,ph,lineH,"RIGHT",bold=false)
                    } finally {
                        canvas.restoreToCount(saveRot)
                    }
                }
                rightSpec?.displayUnitLabel?.let { lbl ->
                    val saveRot=canvas.save()
                    try {
                        canvas.translate(box.right-pad,top)
                        canvas.rotate(90f)
                        label(lbl,0f,0f,ph,lineH,"LEFT",bold=false)
                    } finally {
                        canvas.restoreToCount(saveRot)
                    }
                }
                xSpec?.displayUnitLabel?.let { lbl ->
                    label(lbl,left,bottom+pad+lineH,pw,lineH,"CENTER")
                }
            }
            fun tickMarks(spec: XlsxCachedChart.ValueAxis?,ticks: List<Float>,horizontalAxis: Boolean,
                major: Boolean,atFarEdge: Boolean=false) {
                if(spec==null) return
                val mode=if(major) spec.majorTickMark else spec.minorTickMark
                val len=if(major) 4f else 3f
                val inside=if(mode in setOf("in","cross")) len else 0f
                val outside=if(mode in setOf("out","cross")) len else 0f
                if(inside+outside<=0f) return
                for(ratio in ticks) {
                    val x=left+ratio*pw; val y=bottom-ratio*ph
                    if(horizontalAxis) line(x,bottom-inside,x,bottom+outside,Color.DKGRAY)
                    else if(atFarEdge) line(right-inside,y,right+outside,y,Color.DKGRAY)
                    else line(left-outside,y,left+inside,y,Color.DKGRAY)
                }
            }
            fun minorAxis(spec: XlsxCachedChart.ValueAxis?,ticks: List<Float>,horizontalAxis: Boolean,atFarEdge: Boolean=false) {
                if(spec==null) return
                for(ratio in ticks) {
                    val x=left+ratio*pw;val y=bottom-ratio*ph
                    if(spec.minorGridlines) {
                        if(horizontalAxis) styledLine(x,top,x,bottom,spec.minorGridStroke,0xffeceff1.toInt(),0.8f)
                        else styledLine(left,y,right,y,spec.minorGridStroke,0xffeceff1.toInt(),0.8f)
                    }
                }
                tickMarks(spec,ticks,horizontalAxis,major=false,atFarEdge=atFarEdge)
            }
            if(scatter) {
                minorAxis(chart.scatterAxes?.x,xAxis?.minorTicks().orEmpty(),true)
                minorAxis(chart.scatterAxes?.y,yAxis?.minorTicks().orEmpty(),false)
            } else {
                minorAxis(primary?.axis,primary?.minorTicks().orEmpty(),horizontal)
                minorAxis(secondary?.axis,secondary?.minorTicks().orEmpty(),false,true)
            }
            if(!scatter) {
                val primaryTicks=primary?.ticks() ?: (0..4).map { it/4f }
                val primarySpec=primary?.axis
                for(ratio in primaryTicks) {
                    val value=low+span*ratio
                    val v=primary?.tick(ratio) ?: if(percent) "${(value*100).toInt()}%" else {
                        val absolute=value*maxAbs
                        if(absolute.isFinite()) format(absolute) else format(value)+" x "+format(maxAbs)
                    }
                    if(horizontal) {
                        val x=left+ratio*pw
                        if(primarySpec?.majorGridlines!=false)
                            styledLine(x,top,x,bottom,primarySpec?.majorGridStroke,0xffd8dde2.toInt(),1f)
                        label(v,(x-font*2).coerceAtLeast(box.left),bottom+pad,font*4,lineH,"CENTER")
                    } else {
                        val y=bottom-ratio*ph
                        if(primarySpec?.majorGridlines!=false)
                            styledLine(left,y,right,y,primarySpec?.majorGridStroke,0xffd8dde2.toInt(),1f)
                        label(v,box.left+leftUnitBand+pad*0.5f,y-lineH/2,left-(box.left+leftUnitBand)-pad*1.4f,lineH,"RIGHT")
                    }
                }
                tickMarks(primarySpec,primaryTicks,horizontal,major=true,atFarEdge=false)
                primarySpec?.axisStroke?.let { axStroke ->
                    if(horizontal) styledLine(left,bottom,right,bottom,axStroke,Color.DKGRAY,1f)
                    else styledLine(left,top,left,bottom,axStroke,Color.DKGRAY,1f)
                }
                secondary?.let { axis ->
                    val secTicks=axis.ticks()
                    for(ratio in secTicks) {
                        val y=bottom-ratio*ph
                        if(axis.axis.majorGridlines && axis.axis.majorGridStroke!=null)
                            styledLine(left,y,right,y,axis.axis.majorGridStroke,0xffd8dde2.toInt(),1f)
                        label(axis.tick(ratio),right+pad,y-lineH/2,box.right-rightUnitBand-right-2*pad-(if(legendPos=="r") legendSideW else 0f),lineH,"LEFT")
                    }
                    tickMarks(axis.axis,secTicks,false,major=true,atFarEdge=true)
                    axis.axis.axisStroke?.let { styledLine(right,top,right,bottom,it,Color.DKGRAY,1f) }
                }
                drawUnitLabels(
                    if(!horizontal) primarySpec else null,
                    secondary?.axis,
                    if(horizontal) primarySpec else null
                )
            } else {
                val sxSpec=chart.scatterAxes?.x
                val sySpec=chart.scatterAxes?.y
                val xt=requireNotNull(xAxis)
                val yt=requireNotNull(yAxis)
                val explicitX=sxSpec?.majorUnit!=null || sxSpec?.logBase!=null
                val explicitY=sySpec?.majorUnit!=null || sySpec?.logBase!=null
                val xTicks=if(explicitX) xt.ticks() else listOf(0f,1f)
                val yTicks=if(explicitY) yt.ticks() else listOf(0f,1f)
                if(sxSpec?.majorGridlines==true && (sxSpec.majorGridStroke!=null || sxSpec.logBase!=null)) {
                    for(ratio in xt.ticks()) {
                        val x=left+ratio*pw
                        styledLine(x,top,x,bottom,sxSpec.majorGridStroke,0xffd8dde2.toInt(),1f)
                    }
                }
                if(sySpec?.majorGridlines==true && (sySpec.majorGridStroke!=null || sySpec.logBase!=null)) {
                    for(ratio in yt.ticks()) {
                        val y=bottom-ratio*ph
                        styledLine(left,y,right,y,sySpec.majorGridStroke,0xffd8dde2.toInt(),1f)
                    }
                }
                styledLine(left,bottom,right,bottom,sxSpec?.axisStroke,Color.DKGRAY,1f)
                styledLine(left,top,left,bottom,sySpec?.axisStroke,Color.DKGRAY,1f)
                tickMarks(sxSpec,xTicks,horizontalAxis=true,major=true)
                tickMarks(sySpec,yTicks,horizontalAxis=false,major=true)
                val labelW=minOf(pw/xTicks.size,font*5)
                for(ratio in xTicks) {
                    val x=left+ratio*pw
                    label(xt.label(ratio),(x-labelW/2).coerceIn(box.left,box.right-labelW),bottom+pad,labelW,lineH,"CENTER")
                }
                for(ratio in yTicks) {
                    val y=bottom-ratio*ph
                    label(yt.label(ratio),box.left+leftUnitBand+pad,y-lineH/2,left-(box.left+leftUnitBand)-2*pad,lineH,"RIGHT")
                }
                drawUnitLabels(sySpec,null,sxSpec)
            }
            val dates=SharedChartDates.build(chart)
            val slot=(if(horizontal) ph else pw)/chart.categories.size
            if(dates!=null) {
                val labelWidth=minOf(pw/dates.ticks.size,font*9)
                for(day in dates.ticks) {
                    val x=left+dates.fraction(day)*pw
                    label(dates.label(day),(x-labelWidth/2).coerceIn(box.left,box.right-labelWidth),bottom+pad,labelWidth,lineH,"CENTER")
                }
            } else if(!scatter) {
                if(horizontal && slot<lineH) throw IOException("Slide chart category labels overlap")
                // No silent category truncation: reject frames too small for their labels.
                for((i,category) in chart.categories.withIndex()) {
                    if(horizontal) label(category.orEmpty(),box.left+pad,top+slot*i+(slot-lineH)/2,left-box.left-2*pad,lineH,"RIGHT")
                    else label(category.orEmpty(),left+slot*i,bottom+pad,slot,lineH,"CENTER")
                }
            }
            val barCount=if(chart.kind=="combo") chart.series.count { it.chartKind=="column" } else chart.series.size
            var barIndex=0
            val plotSave=canvas.save()
            try {
            if(dual.isNotEmpty() || scatter || dates!=null) canvas.clipRect(left,top,right,bottom)
            for((i,s) in chart.series.withIndex()) {
                val axis=dual[s.valueAxisId]
                fun seriesFraction(v: Double)=axis?.fraction(v) ?: f(v/maxAbs)
                val rgb=color(s,i)
                val stroke=((s.stroke?.widthPt ?: s.strokeWidthPt ?: 1.2f)*scale).coerceIn(0.01f,72f)
                val linePath=Path()
                val markers=mutableListOf<Pair<Float,Float>>()
                var previous: Pair<Float,Float>?=null
                var hasLine=false
                fun connect(x: Float,y: Float) {
                    if(previous==null) linePath.moveTo(x,y)
                    else { linePath.lineTo(x,y); hasLine=true }
                    previous=x to y
                }
                val isLine=chart.kind=="line" || chart.kind=="combo" && s.chartKind=="line"
                for((j,cached) in s.values.withIndex()) {
                    checkpoint()
                    if(scatter) {
                        val x=s.xValues[j]
                        if(x==null || cached==null) { previous=null; continue }
                        val px=left+requireNotNull(xAxis).fraction(x)*pw
                        val py=bottom-requireNotNull(yAxis).fraction(cached)*ph
                        if(chart.scatterStyle!="marker") connect(px,py)
                        if(chart.scatterStyle!="line") markers.add(px to py)
                        continue
                    }
                    val v=if(isLine) chart.blankDisplay.lineValue(cached) else cached
                    if(v==null) { if(!isLine || chart.blankDisplay.breakOnMissing()) previous=null; continue }
                    if(isLine) {
                        val px=left+(dates?.let { it.fractionAt(j)*pw } ?: (slot*(j+0.5f))); val py=bottom-seriesFraction(v)*ph
                        connect(px,py)
                        markers.add(px to py)
                    } else {
                        val ink=SharedChartInk.pointInk(s,j,rgb)
                        val outline=SharedChartInk.pointStroke(s,j)
                        val segment=if(stacked) stacks[i][j] ?: continue else XlsxStackedChart.Segment(0.0,v/maxAbs)
                        val band=SharedChartCategoryBars.band(chart.categoryBars,barIndex,barCount,stacked)
                        val startOffset=slot*(j+band.first)
                        val endOffset=slot*(j+band.second)
                        if(horizontal) closedRect(left+f(segment.start)*pw,top+startOffset,left+f(segment.end)*pw,top+endOffset,ink,outline,rgb)
                        else {
                            val start=axis?.zero() ?: f(segment.start)
                            val end=axis?.fraction(v) ?: f(segment.end)
                            val dateBand=dates?.columnBand(j,barIndex,barCount,stacked)
                            val x1=dateBand?.let { left+it.first*pw } ?: (left+startOffset)
                            val x2=dateBand?.let { left+it.second*pw } ?: (left+endOffset)
                            closedRect(x1,bottom-start*ph,x2,bottom-end*ph,ink,outline,rgb)
                        }
                    }
                }
                if(hasLine) SharedChartInk.resolveInk(s.stroke?.ink,rgb)?.let {
                    canvas.drawPath(linePath,pen(it,s.stroke,stroke,linePath))
                }
                for((x,y) in markers) marker(x,y,s,rgb)
                if(!isLine && !scatter) barIndex++
            }
            } finally { canvas.restoreToCount(plotSave) }
        } finally { canvas.restoreToCount(saved) }
    }
}
