package com.veilframe.app.pdf.operations

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

/** Executes bounded flat DiagramML linear, cycle and snake layouts. Explicit
 * layout constraints, node order, style labels, and cached point text are
 * used; unknown layout semantics fail rather than being guessed. */
internal object PptxSmartArtLayout {
    private const val D="http://schemas.openxmlformats.org/drawingml/2006/diagram"
    private const val A="http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val DSP="http://schemas.microsoft.com/office/drawing/2008/diagram"
    private fun fail(s: String): Nothing=throw IOException("SmartArt layout: "+s)
    private fun children(n: Node?): List<Element> = buildList {
        var c=n?.firstChild
        while(c!=null) {
            if(c is Element) {
                require(size<4096) { "SmartArt layout child budget exceeded" }
                add(c)
            }
            c=c.nextSibling
        }
    }
    private fun one(n: Node?,name: String,ns: String=D): Element? {
        val found=children(n).filter { it.namespaceURI==ns && it.localName==name }
        if(found.size>1) fail("duplicate "+name)
        return found.singleOrNull()
    }
    private fun attr(n: Element?,name: String): String?=n?.getAttribute(name)?.takeIf { it.isNotEmpty() }
    private fun root(d: Document,name: String): Element=d.documentElement.also {
        if(it.namespaceURI!=D || it.localName!=name) fail("invalid "+name)
    }
    private fun allowed(n: Element?,names: Set<String>) {
        if(children(n).any { it.namespaceURI!=D || it.localName !in names }) fail("unsupported "+n?.localName+" children")
    }
    private fun empty(n: Element?) { if(children(n).isNotEmpty()) fail("unsupported "+n?.localName) }
    private fun identity(n: Element,key: String): String=attr(n,key)?.takeIf { it.length<=128 }
        ?: fail("missing "+key)

    internal data class Box(val x: Double,val y: Double,val w: Double,val h: Double)
    internal fun linear(width: Double,height: Double,count: Int,direction: String,
        desiredW: Double,desiredH: Double,spacing: Double): List<Box> {
        require(count in 1..256 && listOf(width,height,desiredW,desiredH,spacing).all { it.isFinite() } &&
            width>0 && height>0 && desiredW>0 && desiredH>0 && spacing>=0)
        val horizontal=direction in setOf("fromL","fromR")
        require(direction in setOf("fromL","fromR","fromT","fromB"))
        val needW=if(horizontal) count*desiredW+(count-1)*spacing else desiredW
        val needH=if(horizontal) desiredH else count*desiredH+(count-1)*spacing
        val scale=minOf(1.0,width/needW,height/needH)
        val w=desiredW*scale;val h=desiredH*scale;val gap=spacing*scale
        val x0=(width-needW*scale)/2;val y0=(height-needH*scale)/2
        return List(count) { i ->
            val index=if(direction=="fromR" || direction=="fromB") count-1-i else i
            Box(x0+if(horizontal) index*(w+gap) else 0.0,
                y0+if(horizontal) 0.0 else index*(h+gap),w,h)
        }
    }

    /** Equal-angle ring positions; choose a radius that avoids overlap of
     * the enclosing node circles, then contain-fit the whole layout. */
    internal fun cycle(width: Double,height: Double,count: Int,desiredW: Double,desiredH: Double,
        spacing: Double,start: Double,span: Double): List<Box> {
        require(count in 1..256 && listOf(width,height,desiredW,desiredH,spacing,start,span).all { it.isFinite() } &&
            width>0 && height>0 && desiredW>0 && desiredH>0 && spacing>=0 &&
            start in -360.0..360.0 && kotlin.math.abs(span) in 1.0..360.0)
        if(count==1) return linear(width,height,1,"fromL",desiredW,desiredH,spacing)
        val full=kotlin.math.abs(span)==360.0
        val step=span/(if(full) count else count-1)
        val angles=List(count) { Math.toRadians(start+it*step) }
        val points=angles.map { kotlin.math.sin(it) to -kotlin.math.cos(it) }
        var chord=Double.POSITIVE_INFINITY
        for(i in points.indices) for(j in i+1 until points.size)
            chord=minOf(chord,kotlin.math.hypot(points[i].first-points[j].first,points[i].second-points[j].second))
        require(chord>1e-6)
        val r=(kotlin.math.hypot(desiredW,desiredH)+spacing)/chord
        val minX=points.minOf { it.first*r }-desiredW/2
        val maxX=points.maxOf { it.first*r }+desiredW/2
        val minY=points.minOf { it.second*r }-desiredH/2
        val maxY=points.maxOf { it.second*r }+desiredH/2
        val scale=minOf(1.0,width/(maxX-minX),height/(maxY-minY))
        return points.map { (x,y) ->
            Box(width/2+(x*r-(minX+maxX)/2-desiredW/2)*scale,
                height/2+(y*r-(minY+maxY)/2-desiredH/2)*scale,desiredW*scale,desiredH*scale)
        }
    }

    /** Fixed-break snake, with a shared size for every child. A partial
     * terminal track remains anchored at the correct continuation edge. */
    internal fun snake(width: Double,height: Double,count: Int,desiredW: Double,desiredH: Double,
        spacing: Double,flow: String,grow: String,reverse: Boolean,breakAt: Int): List<Box> {
        require(count in 1..256 && breakAt in 1..256 &&
            listOf(width,height,desiredW,desiredH,spacing).all { it.isFinite() } &&
            width>0 && height>0 && desiredW>0 && desiredH>0 && spacing>=0)
        require(flow in setOf("row","col") && grow in setOf("tL","tR","bL","bR"))
        val slots=minOf(count,breakAt)
        val tracks=(count+slots-1)/slots
        val rows=if(flow=="row") tracks else slots
        val cols=if(flow=="row") slots else tracks
        val needW=cols*desiredW+(cols-1)*spacing
        val needH=rows*desiredH+(rows-1)*spacing
        val fit=minOf(1.0,width/needW,height/needH)
        val w=desiredW*fit;val h=desiredH*fit;val gap=spacing*fit
        val x=(width-needW*fit)/2;val y=(height-needH*fit)/2
        return List(count) { i ->
            val track=i/slots
            val slot=i%slots
            val position=if(reverse && track%2==1) slots-1-slot else slot
            var row=if(flow=="row") track else position
            var col=if(flow=="row") position else track
            if(grow.startsWith("b")) row=rows-1-row
            if(grow.endsWith("R")) col=cols-1-col
            Box(x+col*(w+gap),y+row*(h+gap),w,h)
        }
    }

    fun reconstruct(data: Document,layout: Document,quick: Document,colors: Document,
        frame: PptxShapeTransform.Rect): Document {
        val dm=root(data,"dataModel")
        val lo=root(layout,"layoutDef")
        val qs=root(quick,"styleDef")
        val cs=root(colors,"colorsDef")
        val node=one(lo,"layoutNode") ?: fail("missing layout node")
        allowed(node,setOf("alg","presOf","shape","constrLst","ruleLst","forEach","varLst"))
        empty(one(node,"presOf"));empty(one(node,"shape"));empty(one(node,"ruleLst"));empty(one(node,"varLst"))
        if(attr(one(node,"shape"),"type")!=null) fail("visible root shape")
        val alg=one(node,"alg") ?: fail("missing root algorithm")
        val algorithm=attr(alg,"type")
        if(algorithm !in setOf("lin","cycle","snake")) fail("unsupported root algorithm")
        allowed(alg,setOf("param"))
        val params=children(alg)
        val supported=when(algorithm) {
            "lin" -> setOf("linDir","horzAlign","vertAlign","nodeHorzAlign","nodeVertAlign")
            "cycle" -> setOf("stAng","spanAng","rotPath","ctrShpMap")
            else -> setOf("grDir","flowDir","contDir","bkpt","bkPtFixedVal")
        }
        if(params.any { attr(it,"type") !in supported }) fail("unsupported layout parameter")
        if(params.groupBy { attr(it,"type") }.any { it.value.size>1 }) fail("duplicate linear parameter")
        if(algorithm=="lin" && params.any { attr(it,"type")!="linDir" && attr(it,"val") !in setOf("ctr","mid") })
            fail("noncentered linear alignment")
        fun param(key: String)=params.singleOrNull { attr(it,"type")==key }?.let { attr(it,"val") }
        if(algorithm=="cycle" && (param("rotPath") !in setOf(null,"none") || param("ctrShpMap") !in setOf(null,"none")))
            fail("unsupported rotated or centered cycle node")
        fun angleParam(key: String,default: Double): Double =
            param(key)?.let { it.toDoubleOrNull() ?: fail("invalid cycle angle") } ?: default
        val direction=params.singleOrNull { attr(it,"type")=="linDir" }?.let { attr(it,"val") }
            ?: "fromL"
        val loop=one(node,"forEach") ?: fail("missing data iterator")
        allowed(loop,setOf("layoutNode"))
        if(attr(loop,"axis")!="ch" || attr(loop,"ptType")!="node" ||
            listOf("ref","st","cnt","step","hideLastTrans").any { attr(loop,it)!=null }) fail("unsupported iterator")
        val leaf=one(loop,"layoutNode") ?: fail("missing leaf")
        allowed(leaf,setOf("alg","presOf","shape","constrLst","ruleLst"))
        empty(one(leaf,"ruleLst"));empty(one(leaf,"constrLst"))
        val leafAlg=one(leaf,"alg")
        if(attr(leafAlg,"type") !in setOf("sp","tx")) fail("unsupported leaf algorithm")
        empty(leafAlg)
        val pres=one(leaf,"presOf")
        if(attr(pres,"axis")!="self" || attr(pres,"ptType") !in setOf(null,"node","all")) fail("unsupported presentation mapping")
        empty(pres)
        val shape=one(leaf,"shape") ?: fail("missing leaf shape")
        empty(shape)
        val kind=identity(shape,"type")
        if(kind !in setOf("rect","roundRect","ellipse","diamond","hexagon","triangle","chevron","rightArrow"))
            fail("unsupported shape preset")
        if(attr(shape,"hideGeom") !in setOf(null,"0","false")) fail("hidden geometry")
        val name=identity(leaf,"name")
        val label=attr(leaf,"styleLbl") ?: "node1"
        // Solve explicit child dimensions against the root. Missing sizes
        // use the linear algorithm's full-area natural child dimensions.
        var dw=frame.width;var dh=frame.height;var gap=0.0
        val seen=mutableSetOf<String>()
        for(c in children(one(node,"constrLst"))) {
            if(c.namespaceURI!=D || c.localName!="constr" || attr(c,"op") !in setOf(null,"equ"))
                fail("unsupported constraint")
            val type=identity(c,"type")
            if(!seen.add(type)) fail("duplicate constraint")
            if(type in setOf("w","h")) {
                if(attr(c,"for")!="ch" || attr(c,"forName")!=name || attr(c,"refFor") !in setOf(null,"self") ||
                    attr(c,"refForName")!=null || attr(c,"val")!=null) fail("unsupported child dimension constraint")
                val base=when(attr(c,"refType")) { "w" -> frame.width;"h" -> frame.height;else -> fail("unknown dimension reference") }
                val factor=attr(c,"fact")?.toDoubleOrNull() ?: if(attr(c,"fact")==null) 1.0 else fail("bad factor")
                require(factor.isFinite() && factor>0 && factor<=100)
                if(type=="w") dw=base*factor else dh=base*factor
            } else if(type=="sibSp") {
                if(attr(c,"for") !in setOf(null,"self") || attr(c,"refFor") !in setOf(null,"self") ||
                    attr(c,"refForName")!=null || attr(c,"val")!=null) fail("unsupported sibling spacing")
                val base=when(attr(c,"refType")) { "w" -> frame.width;"h" -> frame.height;else -> fail("unknown spacing reference") }
                val factor=attr(c,"fact")?.toDoubleOrNull() ?: fail("bad spacing factor")
                require(factor.isFinite() && factor in 0.0..1.0)
                gap=base*factor
            } else fail("unsupported constraint "+type)
        }
        val pts=children(one(dm,"ptLst"))
        if(pts.any { it.namespaceURI!=D || it.localName!="pt" }) fail("unsupported data point")
        val byId=pts.associateBy { identity(it,"modelId") }
        if(byId.size!=pts.size) fail("duplicate point identity")
        val doc=pts.singleOrNull { attr(it,"type")=="doc" } ?: fail("missing document point")
        val docId=identity(doc,"modelId")
        val content=pts.filter { attr(it,"type") in setOf(null,"node") }
        if(content.size !in 1..256) fail("unsupported content count")
        val edges=children(one(dm,"cxnLst"))
        val childEdges=edges.filter { attr(it,"type") in setOf(null,"parOf") }
        if(childEdges.any { attr(it,"srcId")!=docId }) fail("nested content requires another algorithm")
        val ordered=childEdges.map {
            val id=identity(it,"destId")
            val point=byId[id] ?: fail("unknown child")
            if(point !in content) fail("noncontent child")
            val order=attr(it,"srcOrd")?.toIntOrNull() ?: fail("missing child order")
            require(order>=0)
            order to point
        }.sortedBy { it.first }
        if(ordered.size!=content.size || ordered.map { it.first }.distinct().size!=ordered.size ||
            ordered.map { it.second }.distinct().size!=ordered.size) fail("ambiguous or disconnected data")
        val boxes=when(algorithm) {
            "cycle" -> cycle(frame.width,frame.height,ordered.size,dw,dh,gap,
                angleParam("stAng",0.0),angleParam("spanAng",360.0))
            "snake" -> {
                if(param("bkpt")!="fixed") fail("only explicit fixed snake break supported")
                val limit=param("bkPtFixedVal")?.toIntOrNull() ?: fail("missing fixed snake break")
                val flow=param("flowDir") ?: fail("missing snake flow direction")
                val grow=param("grDir") ?: fail("missing snake grow direction")
                val continuation=param("contDir") ?: fail("missing snake continuation direction")
                if(continuation !in setOf("sameDir","revDir")) fail("invalid snake continuation direction")
                snake(frame.width,frame.height,ordered.size,dw,dh,gap,flow,grow,continuation=="revDir",limit)
            }
            else -> linear(frame.width,frame.height,ordered.size,direction,dw,dh,gap)
        }

        // Preserve source style references and apply single saved color-list
        // entries. Indexed/gradient color cycles are not silently flattened.
        fun labelIn(n: Element): Element=children(n).filter {
            it.namespaceURI==D && it.localName=="styleLbl" && attr(it,"name")==label
        }.singleOrNull() ?: fail("missing or ambiguous style label "+label)
        val quickLabel=labelIn(qs);val colorLabel=labelIn(cs)
        val style=one(quickLabel,"style") ?: fail("missing shape style")
        if(children(quickLabel).any { it.localName !in setOf("style","scene3d","sp3d","txPr") } ||
            children(one(quickLabel,"scene3d")).isNotEmpty() || children(one(quickLabel,"sp3d")).isNotEmpty() ||
            children(one(quickLabel,"txPr")).isNotEmpty()) fail("unsupported quick style effects/text")
        val out=DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }.newDocumentBuilder().newDocument()
        fun add(parent: Node,ns: String,n: String): Element=out.createElementNS(ns,
            (if(ns==DSP) "dsp:" else "a:")+n).also { parent.appendChild(it) }
        val drawing=add(out,DSP,"drawing")
        val tree=add(drawing,DSP,"spTree")
        add(tree,DSP,"grpSpPr")
        for((i,entry) in ordered.withIndex()) {
            val point=entry.second;val box=boxes[i]
            val props=one(point,"prSet")
            if(props!=null && (0 until props.attributes.length).any {
                val at=props.attributes.item(it);at.nodeName.startsWith("cust") &&
                    at.nodeValue !in setOf("0","false","")
            }) fail("custom point geometry")
            val sourceProps=one(point,"spPr")
            if(children(sourceProps).any { it.namespaceURI!=A || it.localName !in setOf("solidFill","noFill","ln") })
                fail("unsupported point shape overrides")
            val sp=add(tree,DSP,"sp")
            val nv=add(sp,DSP,"nvSpPr")
            add(nv,DSP,"cNvPr").apply { setAttribute("id",(i+1).toString());setAttribute("name","SmartArt "+(i+1)) }
            add(nv,DSP,"cNvSpPr")
            val p=add(sp,DSP,"spPr")
            val xf=add(p,A,"xfrm")
            add(xf,A,"off").apply { setAttribute("x",box.x.roundToLong().toString());setAttribute("y",box.y.roundToLong().toString()) }
            add(xf,A,"ext").apply { setAttribute("cx",box.w.roundToLong().coerceAtLeast(1).toString());setAttribute("cy",box.h.roundToLong().coerceAtLeast(1).toString()) }
            add(p,A,"prstGeom").apply { setAttribute("prst",kind);add(this,A,"avLst") }
            for(c in children(sourceProps)) p.appendChild(out.importNode(c,true))
            val destStyle=add(sp,DSP,"style")
            for(c in children(style)) {
                if(c.namespaceURI!=A || c.localName !in setOf("lnRef","fillRef","effectRef","fontRef"))
                    fail("unsupported style reference")
                val copy=out.importNode(c,true) as Element
                val listName=when(c.localName) { "lnRef" -> "linClrLst";"fillRef" -> "fillClrLst";"effectRef" -> "effectClrLst";else -> "txFillClrLst" }
                val palette=children(one(colorLabel,listName))
                if(palette.size>1) fail("unsupported varying color list")
                if(palette.isNotEmpty()) {
                    for(old in children(copy)) copy.removeChild(old)
                    copy.appendChild(out.importNode(palette.single(),true))
                }
                destStyle.appendChild(copy)
            }
            val body=one(point,"t")
            if(body!=null) {
                val tx=add(sp,DSP,"txBody")
                if(one(body,"bodyPr",A)==null) add(tx,A,"bodyPr")
                for(c in children(body)) {
                    if(c.namespaceURI!=A || c.localName !in setOf("bodyPr","lstStyle","p")) fail("unsupported point text")
                    tx.appendChild(out.importNode(c,true))
                }
            }
        }
        return out
    }
}
