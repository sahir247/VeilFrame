package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState

/** Per-content-stream paint state cache. Scoped graphics state prevents
 * translucent marks from leaking opacity, dash or color to unrelated content. */
internal class PdfChartPaint(private val stream: PDPageContentStream) {
    private val states=mutableMapOf<Pair<Int,Int>,PDExtendedGraphicsState>()
    private fun alpha(fill: Int,stroke: Int) {
        if(fill==255 && stroke==255) return
        val state=states.getOrPut(fill to stroke) {
            PDExtendedGraphicsState().apply {
                setNonStrokingAlphaConstant(fill/255f)
                setStrokingAlphaConstant(stroke/255f)
            }
        }
        stream.setGraphicsStateParameters(state)
    }
    private fun fillColor(ink: XlsxCachedChart.Ink) {
        val rgb=requireNotNull(ink.rgb)
        stream.setNonStrokingColor(rgb ushr 16 and 255,rgb ushr 8 and 255,rgb and 255)
    }
    private fun strokeColor(ink: XlsxCachedChart.Ink,spec: XlsxCachedChart.Stroke?,width: Float) {
        val rgb=requireNotNull(ink.rgb)
        stream.setStrokingColor(rgb ushr 16 and 255,rgb ushr 8 and 255,rgb and 255)
        stream.setLineWidth(width)
        stream.setLineCapStyle(when(spec?.cap) { "rnd" -> 1; "sq" -> 2; else -> 0 })
        stream.setLineJoinStyle(when(spec?.join) { "round" -> 1; "bevel" -> 2; else -> 0 })
        stream.setMiterLimit(spec?.miterLimit ?: 4f)
        stream.setLineDashPattern(SharedChartInk.dashes(spec,width),0f)
    }
    data class Bounds(val x: Float,val y: Float,val width: Float,val height: Float)
    private fun gradient(g: XlsxCachedChart.LinearGradient,b: Bounds): com.tom_roush.pdfbox.pdmodel.graphics.shading.PDShadingType2 {
        fun key(s: String)=com.tom_roush.pdfbox.cos.COSName.getPDFName(s)
        fun array(values: List<Float>)=com.tom_roush.pdfbox.cos.COSArray().apply {
            for(v in values) add(com.tom_roush.pdfbox.cos.COSFloat(v))
        }
        fun rgb(color: Int)=array(listOf(((color ushr 16) and 255)/255f,((color ushr 8) and 255)/255f,(color and 255)/255f))
        val functions=com.tom_roush.pdfbox.cos.COSArray()
        val encode=mutableListOf<Float>()
        for((a,z) in g.stops.zipWithNext()) {
            functions.add(com.tom_roush.pdfbox.cos.COSDictionary().apply {
                setInt(key("FunctionType"),2);setItem(key("Domain"),array(listOf(0f,1f)))
                setItem(key("C0"),rgb(a.rgb));setItem(key("C1"),rgb(z.rgb));setInt(key("N"),1)
            })
            encode.add(0f);encode.add(1f)
        }
        val fn=com.tom_roush.pdfbox.cos.COSDictionary().apply {
            setInt(key("FunctionType"),3);setItem(key("Domain"),array(listOf(0f,1f)))
            setItem(key("Functions"),functions);setItem(key("Encode"),array(encode))
            setItem(key("Bounds"),array(g.stops.drop(1).dropLast(1).map { it.position }))
        }
        require(b.width.isFinite() && b.height.isFinite() && b.width>0f && b.height>0f)
        val dictionary=com.tom_roush.pdfbox.cos.COSDictionary().apply { setItem(key("Function"),fn) }
        val shading=if(g.radial) com.tom_roush.pdfbox.pdmodel.graphics.shading.PDShadingType3(dictionary)
            else com.tom_roush.pdfbox.pdmodel.graphics.shading.PDShadingType2(dictionary)
        return shading.apply {
            setShadingType(if(g.radial) 3 else 2)
            setColorSpace(com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
            if(g.radial) setCoords(array(listOf(0f,0f,0f,0f,0f,1f)))
            else {
                val e=PptxTablePaint.endpoints(b.x,0f,b.width,b.height,g.angle,g.scaled)
                setCoords(array(listOf(e[0],b.y+b.height-e[1],e[2],b.y+b.height-e[3])))
            }
            setExtend(com.tom_roush.pdfbox.cos.COSArray().apply {
                add(com.tom_roush.pdfbox.cos.COSBoolean.TRUE);add(com.tom_roush.pdfbox.cos.COSBoolean.TRUE)
            })
        }
    }
    fun closed(fill: XlsxCachedChart.Ink?,outline: XlsxCachedChart.Stroke?,fallback: Int,
        bounds: Bounds?=null,path: ()->Unit) {
        val border=SharedChartInk.outlineInk(outline,fallback)
        if(fill==null && border==null) return
        if(fill?.gradient!=null) {
            val box=requireNotNull(bounds) { "Missing chart gradient bounds" }
            val shading=gradient(fill.gradient,box)
            stream.saveGraphicsState()
            try {
                alpha(fill.alpha,255)
                path()
                stream.clip()
                // The clipping path is already in page coordinates. Map the
                // unit radial shading into the same elliptical paint bounds.
                if(fill.gradient.radial) stream.transform(com.tom_roush.pdfbox.util.Matrix(
                    box.width/2,0f,0f,box.height/2,box.x+box.width/2,box.y+box.height/2))
                stream.shadingFill(shading)
            } finally { stream.restoreGraphicsState() }
            if(border!=null) closed(null,outline,fallback,bounds,path)
            return
        }
        stream.saveGraphicsState()
        try {
            alpha(fill?.alpha ?: 255,border?.alpha ?: 255)
            fill?.let(::fillColor)
            border?.let { strokeColor(it,outline,outline?.widthPt ?: 1f) }
            path()
            when {
                fill!=null && border!=null -> stream.fillAndStroke()
                fill!=null -> stream.fill()
                else -> stream.stroke()
            }
        } finally { stream.restoreGraphicsState() }
    }
    fun rect(x: Float,y: Float,w: Float,h: Float,fill: XlsxCachedChart.Ink?,
        outline: XlsxCachedChart.Stroke?,fallback: Int) {
        if(w<=0f || h<=0f) return
        closed(fill,outline,fallback,Bounds(x,y,w,h)) { stream.addRect(x,y,w,h) }
    }
    /** Paint all contiguous subpaths in one operation; alpha is not applied
     * again at every vertex and dash phase is continuous within each subpath. */
    fun polyline(points: List<Pair<Float,Float>?>,series: XlsxCachedChart.Series,fallback: Int,defaultWidth: Float) {
        val ink=SharedChartInk.resolveInk(series.stroke?.ink,fallback) ?: return
        if(points.zipWithNext().none { (a,b) -> a!=null && b!=null }) return
        stream.saveGraphicsState()
        try {
            alpha(255,ink.alpha)
            strokeColor(ink,series.stroke,series.stroke?.widthPt ?: series.strokeWidthPt ?: defaultWidth)
            var previous: Pair<Float,Float>?=null
            for(point in points) {
                if(point!=null) {
                    if(previous==null) stream.moveTo(point.first,point.second)
                    else stream.lineTo(point.first,point.second)
                }
                previous=point
            }
            stream.stroke()
        } finally { stream.restoreGraphicsState() }
    }
}
