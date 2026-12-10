package com.veilframe.app.pdf.operations

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.IOException

/** Supported saved solid chart ink, with independent fill and stroke opacity. */
internal object SharedChartInk {
    private fun children(n: Node?): List<Element> = buildList {
        var c=n?.firstChild
        while(c!=null) {
            if(c is Element) add(c)
            c=c.nextSibling
        }
    }
    private fun Node.name()=nodeName.substringAfterLast(':')
    private val drawingNamespaces=setOf("http://schemas.openxmlformats.org/drawingml/2006/main",
        "http://purl.oclc.org/ooxml/drawingml/main")

    /** The bounded OpenXmlDocumentParser deliberately parses its legacy
     * worksheet/chart grammar with namespace awareness off (including
     * historical inputs containing unbound a: prefixes). Adapt only the
     * selected paint subtree before invoking the strict DrawingML resolver.
     * Preserve explicitly declared namespaces; never relabel foreign XML. */
    private fun drawingNode(source: Element): Element {
        if(source.localName!=null) {
            require(source.namespaceURI in drawingNamespaces) { "Invalid chart paint namespace" }
            return source
        }
        var count=0
        fun namespace(n: Element): String {
            val prefix=n.nodeName.substringBefore(':',"")
            val declaration=if(prefix.isEmpty()) "xmlns" else "xmlns:"+prefix
            var owner: Node?=n
            while(owner is Element) {
                if(owner.hasAttribute(declaration)) {
                    val uri=owner.getAttribute(declaration)
                    require(uri in drawingNamespaces) { "Foreign chart paint namespace" }
                    return uri
                }
                owner=owner.parentNode
            }
            require(prefix.isEmpty() || prefix=="a") { "Unbound chart paint prefix" }
            return drawingNamespaces.first()
        }
        fun copy(n: Element,depth: Int): Element {
            require(depth<=16 && ++count<=4096) { "Chart paint subtree exceeds budget" }
            val node=n.ownerDocument.createElementNS(namespace(n),"a:"+n.name())
            for(i in 0 until n.attributes.length) {
                val a=n.attributes.item(i)
                if(a.nodeName!="xmlns" && !a.nodeName.startsWith("xmlns:"))
                    node.setAttribute(a.nodeName,a.nodeValue)
            }
            for(child in children(n)) node.appendChild(copy(child,depth+1))
            return node
        }
        return copy(source,0)
    }
    private fun one(n: Node?,name: String): Element? {
        val list=children(n).filter { it.name()==name }
        require(list.size<=1) { "Ambiguous chart ink: "+name }
        return list.singleOrNull()
    }
    private fun percent(value: String, signed: Boolean=false): Double {
        val v=if(value.endsWith("%")) value.dropLast(1).toDoubleOrNull()?.div(100)
            else value.toLongOrNull()?.toDouble()?.div(100000)
        require(v!=null && v.isFinite() && v in (if(signed) -100.0 else 0.0)..100.0) { "Invalid chart ink percentage" }
        return v
    }
    fun fill(n: Node?,theme: Map<String,Int>,allowVariableOpacity: Boolean=false): XlsxCachedChart.Ink? {
        val all=children(n).filter { it.name() in setOf("solidFill","noFill","gradFill","pattFill","blipFill","grpFill") }
        require(all.size<=1) { "Ambiguous chart fill" }
        val f=all.singleOrNull() ?: return null
        if(f.name()=="noFill") return XlsxCachedChart.Ink(null)
        if(f.name()=="gradFill") {
            val g=PptxTablePaint.parse(drawingNode(f),{ key -> theme[key]?.or(0xff000000.toInt()) })
            val raw=when(g) {
                is PptxTablePaint.Fill.Linear -> g.stops
                is PptxTablePaint.Fill.PathGradient -> {
                    if(g.kind!="circle") throw IOException("Unsupported chart gradient path")
                    g.stops
                }
                else -> throw IOException("Missing chart gradient")
            }
            val firstAlpha=raw.first().color ushr 24
            val variable=raw.any { it.color ushr 24!=firstAlpha }
            require(!variable || allowVariableOpacity) { "Variable chart gradient opacity unsupported by vector PDF chart renderer" }
            val alpha=if(variable) 255 else firstAlpha
            val stops=raw.map { XlsxCachedChart.GradientStop(it.fraction,it.color and 0xffffff,
                if(variable) it.color ushr 24 else null) }.toMutableList()
            if(stops.first().position>0f) stops.add(0,stops.first().copy(position=0f))
            if(stops.last().position<1f) stops.add(stops.last().copy(position=1f))
            if(alpha==0) return XlsxCachedChart.Ink(null)
            val linear=g as? PptxTablePaint.Fill.Linear
            return XlsxCachedChart.Ink(stops.first().rgb,alpha,XlsxCachedChart.LinearGradient(
                stops,linear?.angle ?: 0,linear?.scaled ?: false,radial=linear==null))
        }
        if(f.name()!="solidFill") throw IOException("Unsupported chart fill")
        val c=children(f).singleOrNull() ?: throw IOException("Missing chart solid color")
        // Share the same DrawingML color resolver as themed table fills;
        // this also preserves scRGB and saturation transforms.
        val argb=PptxTableStyle.colorNode(drawingNode(c),{ key -> theme[key]?.or(0xff000000.toInt()) })
        val alpha=argb ushr 24
        if(alpha==0) return XlsxCachedChart.Ink(null)
        return XlsxCachedChart.Ink(argb and 0xffffff,alpha)
    }

    fun stroke(n: Node?,theme: Map<String,Int>,inherited: XlsxCachedChart.Stroke?=null,
        allowGradient: Boolean=false): XlsxCachedChart.Stroke? {
        val ln=one(n,"ln") ?: return null
        require(ln.getAttribute("cmpd") in setOf("","sng") && ln.getAttribute("algn") in setOf("","ctr"))
        require(listOf("headEnd","tailEnd").all { one(ln,it)?.getAttribute("type") in setOf(null,"","none") })
        val cap=ln.getAttribute("cap").ifBlank { inherited?.cap ?: "flat" }
        require(cap in setOf("flat","rnd","sq"))
        val width=ln.getAttribute("w").takeIf { it.isNotEmpty() }?.let {
            val v=it.toLongOrNull() ?: throw IOException("Invalid chart stroke width")
            require(v in 1..914400) { "Chart stroke exceeds width budget" }
            (v/12700f)
        }
        val preset=one(ln,"prstDash"); val custom=one(ln,"custDash")
        require(preset==null || custom==null)
        val ratios=if(custom!=null) {
            val stops=children(custom)
            require(stops.size in 1..64 && stops.all { it.name()=="ds" })
            stops.flatMap { listOf(percent(it.getAttribute("d")).toFloat(),percent(it.getAttribute("sp")).toFloat()) }
        } else if(preset!=null) {
            val key=when(preset.getAttribute("val")) {
                "solid" -> "SOLID"; "dot" -> "DOT"; "dash" -> "DASH"; "lgDash" -> "LG_DASH"
                "dashDot" -> "DASH_DOT"; "lgDashDot" -> "LG_DASH_DOT"; "lgDashDotDot" -> "LG_DASH_DOT_DOT"
                "sysDash" -> "SYS_DASH"; "sysDot" -> "SYS_DOT"; "sysDashDot" -> "SYS_DASH_DOT"
                "sysDashDotDot" -> "SYS_DASH_DOT_DOT"
                else -> throw IOException("Unsupported chart stroke dash")
            }
            org.apache.poi.sl.usermodel.StrokeStyle.LineDash.valueOf(key).pattern?.map { it.toFloat() }.orEmpty()
        } else inherited?.dashRatios.orEmpty()
        require(ratios.all { it.isFinite() && it>0f })
        val joins=children(ln).filter { it.name() in setOf("round","bevel","miter") }
        require(joins.size<=1) { "Ambiguous chart line join" }
        val join=joins.singleOrNull()?.name() ?: inherited?.join ?: "round"
        val limit=if(join=="miter") {
            joins.singleOrNull()?.getAttribute("lim")?.takeIf { it.isNotBlank() }?.let { percent(it).toFloat() }
                ?: inherited?.takeIf { it.join=="miter" }?.miterLimit ?: 8f
        } else 8f
        require(limit.isFinite() && limit in 1f..100f) { "Invalid chart miter limit" }
        val strokeInk=fill(ln,theme,allowGradient) ?: inherited?.ink
        require(allowGradient || strokeInk?.gradient==null) { "Gradient vector PDF chart strokes unsupported" }
        return XlsxCachedChart.Stroke(strokeInk,width ?: inherited?.widthPt,ratios,cap,join,limit)
    }

    fun resolveInk(ink: XlsxCachedChart.Ink?,fallback: Int): XlsxCachedChart.Ink? =
        (ink ?: XlsxCachedChart.Ink(fallback and 0xffffff)).takeIf { it.rgb!=null && it.alpha>0 }

    // RGB compatibility accessor for cache tests and legacy callers.
    fun resolved(ink: XlsxCachedChart.Ink?,fallback: Int): Int? = resolveInk(ink,fallback)?.rgb
    fun argb(ink: XlsxCachedChart.Ink): Int = (ink.alpha shl 24) or requireNotNull(ink.rgb)

    fun pointInk(series: XlsxCachedChart.Series,index: Int,fallback: Int): XlsxCachedChart.Ink? =
        resolveInk(series.pointFills[index] ?: series.fill,fallback)
    fun pointFill(series: XlsxCachedChart.Series,index: Int,fallback: Int): Int? =
        pointInk(series,index,fallback)?.rgb
    fun pointStroke(series: XlsxCachedChart.Series,index: Int): XlsxCachedChart.Stroke? =
        series.pointStrokes[index] ?: series.stroke
    fun outlineInk(stroke: XlsxCachedChart.Stroke?,fallback: Int): XlsxCachedChart.Ink? =
        stroke?.let { resolveInk(it.ink,fallback) }

    fun dashes(stroke: XlsxCachedChart.Stroke?,width: Float): FloatArray {
        require(width.isFinite() && width>=0f) { "Invalid chart stroke width" }
        if(width==0f) return floatArrayOf()
        return stroke?.dashRatios.orEmpty().map { ratio ->
            (ratio*width).also { require(it.isFinite() && it>0f) { "Invalid chart dash geometry" } }
        }.toFloatArray()
    }
}
