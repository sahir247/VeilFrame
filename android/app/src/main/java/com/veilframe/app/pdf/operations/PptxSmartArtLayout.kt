package com.veilframe.app.pdf.operations

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

/** Executes bounded DiagramML linear, cycle, snake and nested composite layouts. Explicit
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

    /** DiagramML absolute geometric lengths are millimetres; the drawing
     * frame and reconstructed shape transforms use EMUs (36,000 per mm). */
    internal fun absoluteLength(raw: String): Double {
        val value=raw.toDoubleOrNull() ?: fail("invalid absolute length")
        if(!value.isFinite() || kotlin.math.abs(value)>100_000.0) fail("absolute length outside budget")
        return value*36_000.0
    }

    private fun dimension(c: Element,frame: PptxShapeTransform.Rect,maxFactor: Double): Double {
        val ref=attr(c,"refType")
        val value=attr(c,"val")
        val factor=attr(c,"fact")?.let { it.toDoubleOrNull() ?: fail("invalid dimension factor") } ?: 1.0
        if(ref==null || ref=="none") {
            if(factor!=1.0 || value==null) fail("unsupported absolute dimension")
            return absoluteLength(value)
        }
        if(value!=null && value.toDoubleOrNull()!=0.0) fail("mixed absolute and reference dimension")
        require(factor.isFinite() && factor in 0.0..maxFactor)
        return (when(ref) { "w" -> frame.width; "h" -> frame.height; else -> fail("unknown dimension reference") })*factor
    }

    internal data class Box(val x: Double,val y: Double,val w: Double,val h: Double)
    internal fun linear(width: Double,height: Double,count: Int,direction: String,
        desiredW: Double,desiredH: Double,spacing: Double,
        horizontalAlignment: String="ctr",verticalAlignment: String="mid"): List<Box> {
        require(count in 1..256 && listOf(width,height,desiredW,desiredH,spacing).all { it.isFinite() } &&
            width>0 && height>0 && desiredW>0 && desiredH>0 && spacing>=0)
        val horizontal=direction in setOf("fromL","fromR")
        require(direction in setOf("fromL","fromR","fromT","fromB"))
        val needW=if(horizontal) count*desiredW+(count-1)*spacing else desiredW
        val needH=if(horizontal) desiredH else count*desiredH+(count-1)*spacing
        val scale=minOf(1.0,width/needW,height/needH)
        val w=desiredW*scale;val h=desiredH*scale;val gap=spacing*scale
        val freeW=maxOf(0.0,width-needW*scale)
        val freeH=maxOf(0.0,height-needH*scale)
        val x0=when(horizontalAlignment) {
            "l" -> 0.0
            "ctr" -> freeW/2
            "r" -> freeW
            else -> throw IllegalArgumentException("Unsupported SmartArt horizontal alignment")
        }
        val y0=when(verticalAlignment) {
            "t" -> 0.0
            "mid" -> freeH/2
            "b" -> freeH
            else -> throw IllegalArgumentException("Unsupported SmartArt vertical alignment")
        }
        return List(count) { i ->
            val index=if(direction=="fromR" || direction=="fromB") count-1-i else i
            Box(x0+if(horizontal) index*(w+gap) else 0.0,
                y0+if(horizontal) 0.0 else index*(h+gap),w,h)
        }
    }

    /** Contain-fit differently sized linear slots without changing data order.
     * Group alignment positions the row/column; node alignment positions
     * individual slots along the cross axis. */
    internal fun linearSlots(width: Double,height: Double,sizes: List<Pair<Double,Double>>,
        direction: String,spacing: Double,horizontalAlignment: String,verticalAlignment: String,
        nodeHorizontalAlignment: String,nodeVerticalAlignment: String): List<Box> {
        require(sizes.size in 1..511 && width.isFinite() && height.isFinite() &&
            width>0 && height>0 && spacing.isFinite() && spacing>=0 &&
            sizes.all { (w,h) -> w.isFinite() && h.isFinite() && w>0 && h>0 })
        require(direction in setOf("fromL","fromR","fromT","fromB"))
        val horizontal=direction in setOf("fromL","fromR")
        val reversed=direction in setOf("fromR","fromB")
        val needW=if(horizontal) sizes.sumOf { it.first }+(sizes.size-1)*spacing else sizes.maxOf { it.first }
        val needH=if(horizontal) sizes.maxOf { it.second } else sizes.sumOf { it.second }+(sizes.size-1)*spacing
        require(needW.isFinite() && needH.isFinite())
        val scale=minOf(1.0,width/needW,height/needH)
        fun offset(free: Double,alignment: String): Double=when(alignment) {
            "l","t" -> 0.0
            "ctr","mid" -> free/2
            "r","b" -> free
            else -> fail("unsupported linear slot alignment")
        }
        val usedW=needW*scale;val usedH=needH*scale
        val baseX=offset(maxOf(0.0,width-usedW),horizontalAlignment)
        val baseY=offset(maxOf(0.0,height-usedH),verticalAlignment)
        var cursor=0.0
        return sizes.map { (naturalW,naturalH) ->
            val w=naturalW*scale;val h=naturalH*scale
            val x=if(horizontal) baseX+(if(reversed) usedW-cursor-w else cursor)
                else baseX+offset(maxOf(0.0,usedW-w),nodeHorizontalAlignment)
            val y=if(!horizontal) baseY+(if(reversed) usedH-cursor-h else cursor)
                else baseY+offset(maxOf(0.0,usedH-h),nodeVerticalAlignment)
            cursor+=(if(horizontal) w else h)+spacing*scale
            Box(x,y,w,h)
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

    /** Standard snake break modes for the admitted identical-size slots.
     * Balanced chooses a near-square grid; end-of-canvas packs the
     * requested natural child size until the next one would not fit.
     * The existing contain-fit step then handles the orthogonal extent. */
    internal fun snakeBreak(width: Double,height: Double,count: Int,desiredW: Double,desiredH: Double,
        spacing: Double,flow: String,mode: String,fixed: Int?=null): Int {
        require(count in 1..256 && width.isFinite() && height.isFinite() &&
            desiredW.isFinite() && desiredH.isFinite() && spacing.isFinite() &&
            width>0 && height>0 && desiredW>0 && desiredH>0 && spacing>=0 &&
            flow in setOf("row","col"))
        return when(mode) {
            "fixed" -> requireNotNull(fixed).also { require(it in 1..256) }
            "bal" -> {
                require(fixed==null)
                kotlin.math.ceil(kotlin.math.sqrt(count.toDouble())).toInt()
            }
            "endCnv" -> {
                require(fixed==null)
                val available=if(flow=="row") width else height
                val size=if(flow=="row") desiredW else desiredH
                kotlin.math.floor((available+spacing)/(size+spacing)).toInt().coerceIn(1,count)
            }
            else -> fail("unsupported snake breakpoint")
        }
    }

    private data class Item(val point: Element?,val box: Box,val kind: String,val label: String,
        val textOnly: Boolean=false,val paintText: Boolean=true,val colorIndex: Int=0,
        val adjustments: Map<String,Long> = emptyMap())

    /** The DiagramML roundRect first adjustment is a fractional linear
     * corner handle. Translate to the DrawingML preset guide (100000 = 1).
     * Other preset index/unit mappings require separate evidence. */
    internal fun roundedAdjustment(index: String?,raw: String?): Long {
        val v=raw?.toBigDecimalOrNull() ?: fail("invalid roundRect adjustment")
        if(index!="1" || v.signum()<0 || v>java.math.BigDecimal("0.5") ||
            v.precision()>32 || v.scale() !in -16..32)
            fail("unsupported roundRect adjustment")
        return v.movePointRight(5).setScale(0,java.math.RoundingMode.HALF_UP).longValueExact()
    }

    private fun shapeAdjustments(shape: Element,kind: String): Map<String,Long> {
        allowed(shape,setOf("adjLst"))
        // Do not ignore geometry-affecting producer attributes. Zero/default
        // attributes are harmless; actual rotations, ordering and images are
        // not implemented by this reconstruction subset.
        for(i in 0 until shape.attributes.length) {
            val a=shape.attributes.item(i)
            if(a.namespaceURI=="http://www.w3.org/2000/xmlns/") continue
            if(a.namespaceURI=="http://schemas.openxmlformats.org/officeDocument/2006/relationships" &&
                a.localName=="blip" && a.nodeValue.isEmpty()) continue
            if(a.namespaceURI!=null) fail("unsupported shape attribute namespace")
            val admitted=when(a.nodeName) {
                "type","hideGeom" -> true
                "rot","zOrderOff" -> a.nodeValue.toDoubleOrNull()==0.0
                "lkTxEntry","blipPhldr" -> a.nodeValue in setOf("0","false")
                else -> false
            }
            if(!admitted) fail("unsupported SmartArt shape attribute: "+a.nodeName)
        }
        val list=one(shape,"adjLst")
        allowed(list,setOf("adj"))
        val entries=children(list)
        if(entries.isEmpty()) return emptyMap()
        if(kind!="roundRect" || entries.size!=1) fail("unsupported SmartArt preset adjustments")
        val adj=entries.single()
        empty(adj)
        if((0 until adj.attributes.length).any { i ->
                val a=adj.attributes.item(i)
                a.namespaceURI!="http://www.w3.org/2000/xmlns/" &&
                    (a.namespaceURI!=null || a.nodeName !in setOf("idx","val"))
            }) fail("unsupported adjustment attribute")
        return mapOf("adj" to roundedAdjustment(attr(adj,"idx"),attr(adj,"val")))
    }

    private fun leafItem(node: Element,point: Element?,box: Box,index: Int,composite: Boolean,
        rootMapped: Boolean=false,transition: Boolean=false): Item {
        allowed(node,setOf("alg","presOf","shape","constrLst","ruleLst"))
        empty(one(node,"ruleLst"));empty(one(node,"constrLst"))
        val alg=one(node,"alg")
        val type=attr(alg,"type")
        if(type !in setOf("sp","tx")) fail("unsupported leaf algorithm")
        empty(alg)
        val pres=one(node,"presOf")
        val axis=attr(pres,"axis")
        if(rootMapped) {
            if(axis!="ch" || attr(pres,"ptType")!="node" || attr(pres,"cnt")!="1" ||
                attr(pres,"step") !in setOf(null,"1") || attr(pres,"hideLastTrans")!=null)
                fail("unsupported root composite point mapping")
        } else if(axis !in (if(composite) setOf(null,"self") else setOf("self")) ||
            attr(pres,"ptType") !in (if(transition) setOf(null,"sibTrans","all")
                else if(attr(point,"type")=="asst") setOf(null,"asst","all") else setOf(null,"node","all")) ||
            listOf("st","cnt","step","hideLastTrans").any { attr(pres,it)!=null }) fail("unsupported presentation mapping")
        empty(pres)
        val shape=one(node,"shape") ?: fail("missing leaf shape")
        val kind=identity(shape,"type")
        if(kind !in setOf("rect","roundRect","ellipse","diamond","hexagon","triangle","chevron","rightArrow"))
            fail("unsupported shape preset")
        val hidden=attr(shape,"hideGeom") in setOf("1","true")
        if(attr(shape,"hideGeom") !in setOf(null,"0","false","1","true") ||
            hidden && (!composite || type!="tx" || kind!="rect")) fail("unsupported hidden geometry")
        if(composite && type=="tx" && axis!="self" && !rootMapped) fail("text leaf has no self mapping")
        return Item(if(axis=="self" || rootMapped) point else null,box,kind,attr(node,"styleLbl") ?: "node1",
            hidden,!composite || type=="tx",index,shapeAdjustments(shape,kind))
    }

    /** Composite layout nodes are local coordinate systems; child
     * constraints refer to the parent frame or a named sibling. */
    private fun compositeSlots(node: Element,box: Box): List<Pair<Element,Box>> {
        allowed(node,setOf("alg","presOf","shape","constrLst","ruleLst","layoutNode"))
        empty(one(node,"ruleLst"));empty(one(node,"presOf"));empty(one(node,"shape"))
        if(attr(one(node,"shape"),"type")!=null || attr(one(node,"presOf"),"axis")!=null)
            fail("visible or remapped composite container")
        val alg=one(node,"alg")
        if(attr(alg,"type")!="composite") fail("invalid composite")
        empty(alg)
        val nodes=children(node).filter { it.namespaceURI==D && it.localName=="layoutNode" }
        val names=nodes.map { identity(it,"name") }
        val equations=children(one(node,"constrLst")).map { c ->
            if(c.namespaceURI!=D || c.localName!="constr" || attr(c,"op") !in setOf(null,"none","equ","gte","lte") ||
                attr(c,"for")!="ch" || attr(c,"ptType") !in setOf(null,"all","node") ||
                attr(c,"refPtType") !in setOf(null,"all","node")) fail("unsupported composite constraint")
            empty(c)
            val target=PptxSmartArtConstraints.Key(identity(c,"forName"),identity(c,"type"))
            val ref=attr(c,"refType")
            val value=attr(c,"val")
            val factor=attr(c,"fact")?.let { it.toDoubleOrNull() ?: fail("invalid composite factor") } ?: 1.0
            val source=if(ref!=null && ref!="none") {
                if(value!=null && value.toDoubleOrNull()!=0.0) fail("mixed composite absolute/reference constraint")
                val refName=attr(c,"refForName")
                if(refName==null && attr(c,"refFor") !in setOf(null,"self") ||
                    refName!=null && attr(c,"refFor")!="ch") fail("unsupported composite reference")
                PptxSmartArtConstraints.Key(refName.orEmpty(),ref)
            } else {
                if(value==null || attr(c,"refForName")!=null ||
                    attr(c,"refFor") !in setOf(null,"self") || factor!=1.0) fail("unsupported absolute composite constraint")
                null
            }
            PptxSmartArtConstraints.Equation(target,source,factor,
                if(source==null) absoluteLength(requireNotNull(value)) else 0.0,
                attr(c,"op")?.takeUnless { it=="none" } ?: "equ")
        }
        val positions=PptxSmartArtConstraints.solve(box.w,box.h,names,equations)
        return nodes.mapIndexed { i,child ->
            val local=positions.getValue(names[i])
            child to local.copy(x=box.x+local.x,y=box.y+local.y)
        }
    }

    private fun expandComposite(node: Element,point: Element,box: Box,index: Int,depth: Int,
        output: MutableList<Item>) {
        require(depth in 1..8 && output.size<1024) { "SmartArt composite expansion budget exceeded" }
        for((child,placed) in compositeSlots(node,box)) {
            if(attr(one(child,"alg"),"type")=="composite")
                expandComposite(child,point,placed,index,depth+1,output)
            else {
                if(output.size>=1024) fail("composite shape budget exceeded")
                output.add(leafItem(child,point,placed,index,true))
            }
        }
    }

    /** Root context starts at the document point. Direct named composite
     * slots may explicitly map one ordered child (one-based st, cnt=1).
     * Unmapped decoration slots paint geometry only. No guessed mapping. */
    private fun rootCompositeItems(dm: Element,node: Element,frame: PptxShapeTransform.Rect): List<Item> {
        val points=flatPoints(dm)
        val items=mutableListOf<Item>()
        for((child,box) in compositeSlots(node,Box(0.0,0.0,frame.width,frame.height))) {
            if(items.size>=1024) fail("root composite shape budget exceeded")
            val pres=one(child,"presOf")
            val axis=attr(pres,"axis")
            if(axis==null) {
                if(attr(one(child,"alg"),"type")!="sp" ||
                    listOf("st","cnt","step","ptType","hideLastTrans").any { attr(pres,it)!=null })
                    fail("unsupported unmapped root composite slot")
                items.add(leafItem(child,null,box,0,true))
            } else {
                val raw=attr(pres,"st")
                val start=if(raw==null) 1 else raw.toIntOrNull() ?: fail("invalid root composite start")
                val point=points.getOrNull(start-1) ?: fail("root composite mapping outside child data")
                if(attr(one(child,"alg"),"type")=="composite") {
                    if(axis!="ch" || attr(pres,"ptType")!="node" || attr(pres,"cnt")!="1" ||
                        attr(pres,"step") !in setOf(null,"1") || attr(pres,"hideLastTrans")!=null)
                        fail("unsupported root composite point mapping")
                    empty(pres)
                    val mapped=child.cloneNode(true) as Element
                    mapped.removeChild(requireNotNull(one(mapped,"presOf")))
                    expandComposite(mapped,point,box,start-1,1,items)
                } else items.add(leafItem(child,point,box,start-1,true,rootMapped=true))
            }
        }
        for(point in points) {
            if(items.none { it.point===point } ||
                one(point,"t")!=null && items.count { it.point===point && it.paintText }!=1)
                fail("root composite point mapping is missing or ambiguous")
        }
        return items
    }

    private data class HierarchyPoint(val data: Element,val leaf: Element)
    /** Admit explicit finite hierChild -> hierRoot templates, including
     * unrolled generations. The data graph, not presentation-point order,
     * selects each hierarchy node. Unknown transitions/assistants fail. */
    private fun hierarchyItems(dm: Element,root: Element,frame: PptxShapeTransform.Rect): List<Item> {
        val pts=children(one(dm,"ptLst"))
        if(pts.any { it.namespaceURI!=D || it.localName!="pt" }) fail("invalid hierarchy point")
        val byId=pts.associateBy { identity(it,"modelId") }
        if(byId.size!=pts.size) fail("duplicate hierarchy point")
        val doc=pts.singleOrNull { attr(it,"type")=="doc" } ?: fail("missing hierarchy document")
        val docId=identity(doc,"modelId")
        val content=pts.filter { attr(it,"type") in setOf(null,"node","asst") }
        if(content.size !in 1..256) fail("unsupported hierarchy point count")
        val ids=content.map { identity(it,"modelId") }.toSet()
        val edges=children(one(dm,"cxnLst"))
        if(edges.any { it.namespaceURI!=D || it.localName!="cxn" }) fail("invalid hierarchy connection")
        val parents=mutableMapOf<String,String>()
        val graph=mutableMapOf<String,MutableList<Pair<Int,String>>>()
        for(edge in edges.filter { attr(it,"type") in setOf(null,"parOf") }) {
            val from=identity(edge,"srcId");val to=identity(edge,"destId")
            val order=attr(edge,"srcOrd")?.toIntOrNull() ?: fail("missing hierarchy sibling order")
            if(from!=docId && from !in ids || to !in ids || from==to || order<0 ||
                parents.put(to,from)!=null) fail("ambiguous hierarchy parent")
            graph.getOrPut(from) { mutableListOf() }.add(order to to)
        }
        if(parents.keys!=ids || graph.values.any { siblings -> siblings.map { it.first }.distinct().size!=siblings.size })
            fail("disconnected or unordered hierarchy")
        fun childrenOf(id: String)=graph[id].orEmpty().sortedBy { it.first }.map { it.second }
        fun isAssistant(id: String)=attr(byId.getValue(id),"type")=="asst"
        if(childrenOf(docId).any(::isAssistant) ||
            ids.any { isAssistant(it) && childrenOf(it).isNotEmpty() })
            fail("unsupported root assistant or assistant subtree")
        val seen=mutableSetOf<String>()
        var align: String?=null
        fun container(n: Element,type: String) {
            allowed(n,setOf("alg","presOf","shape","constrLst","ruleLst","layoutNode","forEach"))
            empty(one(n,"presOf"));empty(one(n,"shape"));empty(one(n,"ruleLst"))
            if(attr(one(n,"presOf"),"axis")!=null || attr(one(n,"shape"),"type")!=null)
                fail("visible or remapped hierarchy container")
            val alg=one(n,"alg") ?: fail("missing hierarchy algorithm")
            if(attr(alg,"type")!=type) fail("wrong hierarchy algorithm")
            allowed(alg,setOf("param"))
            val params=children(alg)
            if(params.groupBy { attr(it,"type") }.any { it.value.size>1 } ||
                params.any { attr(it,"type") !in setOf("hierAlign","chDir") }) fail("unsupported hierarchy parameter")
            val a=params.singleOrNull { attr(it,"type")=="hierAlign" }?.let { identity(it,"val") }
            if(a!=null) {
                if(a !in PptxSmartArtHierarchy.alignments || align!=null && align!=a)
                    fail("mixed or unsupported hierarchy alignment")
                align=a
            }
            val direction=params.singleOrNull { attr(it,"type")=="chDir" }?.let { identity(it,"val") }
            if(direction!=null) {
                val current=align ?: fail("hierarchy needs explicit alignment before direction")
                val expected=if(current.startsWith("b") || current.startsWith("t")) "horz" else "vert"
                if(direction!=expected) fail("unsupported hierarchy child direction")
            }
        }
        val loops=linkedMapOf<String,Element>()
        var visitedLayoutNodes=0
        fun collect(n: Element,depth: Int) {
            if(depth>64 || ++visitedLayoutNodes>4096) fail("hierarchy template budget exceeded")
            if(n.namespaceURI==D && n.localName=="forEach") attr(n,"name")?.let { name ->
                if(name.length>128 || loops.put(name,n)!=null) fail("duplicate hierarchy iterator name")
            }
            for(child in children(n)) collect(child,depth+1)
        }
        collect(root,0)
        fun iterator(holder: Element): Pair<String,Element> {
            if(children(holder).any { it.localName=="layoutNode" }) fail("unexpected direct hierarchy child")
            var loop=one(holder,"forEach") ?: fail("missing hierarchy iterator")
            val references=mutableSetOf<String>()
            while(true) {
                val ref=attr(loop,"ref") ?: break
                if(ref.length>128 || !references.add(ref) || references.size>16)
                    fail("cyclic or excessive hierarchy iterator reference")
                if(children(loop).isNotEmpty() || listOf("axis","ptType","st","cnt","step","hideLastTrans").any { attr(loop,it)!=null })
                    fail("ambiguous hierarchy iterator reference")
                loop=loops[ref] ?: fail("missing named hierarchy iterator")
            }
            allowed(loop,setOf("layoutNode"))
            val role=attr(loop,"ptType")
            if(attr(loop,"axis")!="ch" || role !in setOf("node","asst") ||
                listOf("st","cnt","step","hideLastTrans").any { attr(loop,it)!=null }) fail("unsupported hierarchy iterator")
            return requireNotNull(role) to (one(loop,"layoutNode") ?: fail("missing hierarchy root template"))
        }
        container(root,"hierChild")
        val (rootRole,top)=iterator(root)
        if(rootRole!="node") fail("unsupported root assistant iterator")
        var dw=frame.width;var dh=frame.height
        // Explicit geometry sizing and spacing on the root. A common
        // size is used across the finite unrolled hierarchy.
        var siblingGap: Double?=null;var levelGap: Double?=null
        val properties=mutableSetOf<String>()
        for(c in children(one(root,"constrLst"))) {
            val key=identity(c,"type")
            if(c.namespaceURI!=D || c.localName!="constr" || !properties.add(key) ||
                attr(c,"op") !in setOf(null,"none","equ") || attr(c,"refFor") !in setOf(null,"self") ||
                attr(c,"refForName")!=null) fail("unsupported hierarchy constraint")
            val size=dimension(c,frame,1.0)
            require(size.isFinite() && size>=0)
            when(key) {
                "w","h" -> {
                    if(attr(c,"for")!="ch" || attr(c,"forName")!=identity(top,"name") || size<=0)
                        fail("unsupported hierarchy size target")
                    if(key=="w") dw=size else dh=size
                }
                "sibSp","sp" -> {
                    if(attr(c,"for") !in setOf(null,"self") || attr(c,"forName")!=null)
                        fail("unsupported hierarchy spacing target")
                    if(key=="sibSp") siblingGap=size else levelGap=size
                }
                else -> fail("unsupported hierarchy constraint")
            }
        }
        fun build(id: String,sourceTemplate: Element,depth: Int): PptxSmartArtHierarchy.Node<HierarchyPoint> {
            if(depth>=16 || !seen.add(id)) fail("cyclic or deep hierarchy")
            val childIds=childrenOf(id)
            val regularIds=childIds.filterNot(::isAssistant)
            val assistantIds=childIds.filter(::isAssistant)
            val template=if(children(sourceTemplate).any { it.namespaceURI==D && it.localName=="choose" })
                selectRootBranches(sourceTemplate,regularIds.size,assistantIds.size) else sourceTemplate
            // A selected terminal branch may paint the data node directly,
            // rather than retain a redundant hierRoot wrapper. Do not permit
            // a direct shape branch to silently omit descendants.
            if(attr(one(template,"alg"),"type") in setOf("sp","tx")) {
                if(childIds.isNotEmpty()) fail("terminal hierarchy branch omits descendants")
                leafItem(template,byId.getValue(id),Box(0.0,0.0,1.0,1.0),0,false)
                return PptxSmartArtHierarchy.Node(HierarchyPoint(byId.getValue(id),template),emptyList())
            }
            container(template,"hierRoot");empty(one(template,"constrLst"))
            if(one(template,"forEach")!=null) fail("hierarchy root contains unsupported direct iterator")
            val nodes=children(template).filter { it.localName=="layoutNode" }
            val holders=nodes.filter { attr(one(it,"alg"),"type")=="hierChild" }
            val leaf=nodes.filter { it !in holders }.singleOrNull() ?: fail("missing or ambiguous hierarchy node shape")
            if(holders.size>2) fail("multiple hierarchy child groups")
            val templates=linkedMapOf<String,Element>()
            for(holder in holders) {
                container(holder,"hierChild");empty(one(holder,"constrLst"))
                val (role,childTemplate)=iterator(holder)
                if(templates.put(role,childTemplate)!=null) fail("duplicate hierarchy child role")
            }
            if(regularIds.isNotEmpty() && "node" !in templates ||
                assistantIds.isNotEmpty() && "asst" !in templates) fail("hierarchy template omits descendants")
            // Admit explicit assistant tiers only, not a guessed sideways or
            // hanging org chart. Both groups use the same saved alignment.
            if(templates.keys.toList()==listOf("node","asst"))
                fail("unsupported assistant group order")
            val assistants=assistantIds.map { build(it,templates.getValue("asst"),depth+1) }
            val children=regularIds.map { build(it,templates.getValue("node"),depth+1) }
            return PptxSmartArtHierarchy.Node(HierarchyPoint(byId.getValue(id),leaf),children,assistants)
        }
        val forest=childrenOf(docId).map { build(it,top,0) }
        if(seen!=ids) fail("hierarchy contains disconnected data")
        val a=align ?: fail("missing explicit hierarchy alignment")
        val gap=minOf(dw,dh)*.1
        val placed=PptxSmartArtHierarchy.place(forest,frame.width,frame.height,dw,dh,
            siblingGap ?: gap,levelGap ?: gap,a)
        val result=mutableListOf<Item>()
        for((index,p) in placed.withIndex()) {
            val value=p.value
            if(attr(one(value.leaf,"alg"),"type")=="composite")
                expandComposite(value.leaf,value.data,p.box,index,1,result)
            else result.add(leafItem(value.leaf,value.data,p.box,index,false))
        }
        for(point in content) if(one(point,"t")!=null &&
            result.count { it.point===point && it.paintText }!=1) fail("hierarchy text mapping is missing or ambiguous")
        require(result.size<=1024)
        return result
    }

    private fun flatPoints(dm: Element): List<Element> {
        val pts=children(one(dm,"ptLst"))
        if(pts.any { it.namespaceURI!=D || it.localName!="pt" }) fail("unsupported data point")
        val byId=pts.associateBy { identity(it,"modelId") }
        if(byId.size!=pts.size) fail("duplicate point identity")
        val doc=pts.singleOrNull { attr(it,"type")=="doc" } ?: fail("missing document point")
        val docId=identity(doc,"modelId")
        val content=pts.filter { attr(it,"type") in setOf(null,"node") }
        if(pts.any { attr(it,"type")=="asst" }) fail("unsupported assistant point in flat layout")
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
        return ordered.map { it.second }
    }

    /** Resolve the actual sibling-transition point of each nonterminal
     * parent/child edge. Never synthesize a missing connection or infer a
     * point by XML order. The default hideLastTrans excludes the final edge. */
    private fun siblingTransitions(dm: Element,ordered: List<Element>): List<Element> {
        val points=children(one(dm,"ptLst"))
        val byId=points.associateBy { identity(it,"modelId") }
        val docId=identity(points.single { attr(it,"type")=="doc" },"modelId")
        val edges=children(one(dm,"cxnLst")).filter {
            attr(it,"type") in setOf(null,"parOf") && attr(it,"srcId")==docId
        }.associateBy { identity(it,"destId") }
        val seen=mutableSetOf<String>()
        val connectionIds=mutableSetOf<String>()
        return ordered.dropLast(1).map { point ->
            val edge=edges[identity(point,"modelId")] ?: fail("missing transition connection")
            val connection=identity(edge,"modelId")
            val transition=identity(edge,"sibTransId")
            if(!seen.add(transition) || !connectionIds.add(connection)) fail("duplicate sibling transition")
            val target=byId[transition] ?: fail("missing sibling transition point")
            if(attr(target,"type")!="sibTrans" || attr(target,"cxnId")!=connection)
                fail("mismatched sibling transition connection")
            target
        }
    }

    /** Count direct content children without imposing a flat-data layout on a hierarchy. */
    internal fun rootChildCount(dm: Element): Int {
        val pts=children(one(dm,"ptLst"))
        if(pts.size !in 1..2048 || pts.any { it.namespaceURI!=D || it.localName!="pt" })
            fail("invalid conditional data points")
        val byId=pts.associateBy { identity(it,"modelId") }
        if(byId.size!=pts.size) fail("duplicate conditional point identity")
        val doc=pts.singleOrNull { attr(it,"type")=="doc" } ?: fail("missing document point")
        val docId=identity(doc,"modelId")
        val edges=children(one(dm,"cxnLst"))
        if(edges.size>4096 || edges.any { it.namespaceURI!=D || it.localName!="cxn" })
            fail("invalid conditional data connections")
        val direct=edges.filter { attr(it,"type") in setOf(null,"parOf") && attr(it,"srcId")==docId }
        val targets=direct.map { edge ->
            val id=identity(edge,"destId")
            val point=byId[id] ?: fail("missing conditional child")
            if(attr(point,"type") !in setOf(null,"node")) fail("unsupported conditional child type")
            id
        }
        if(targets.size!=targets.distinct().size || targets.size>256) fail("ambiguous conditional child count")
        return targets.size
    }

    /** Positive one-dimensional iterator attributes; zero count means all. */
    internal fun iteratorCount(size: Int,start: String?,count: String?,step: String?): Int {
        if(size !in 0..256) fail("invalid iterator data size")
        fun parse(raw: String?,default: Int,min: Int): Int =
            if(raw==null) default else raw.toIntOrNull()?.takeIf { it in min..256 }
                ?: fail("unsupported iterator index")
        val first=parse(start,1,1)
        val limit=parse(count,0,0)
        val stride=parse(step,1,1)
        val available=if(first>size) 0 else (size-first)/stride+1
        return if(limit==0) available else minOf(available,limit)
    }

    /** Select direct condition branches in the current data-point context.
     * This bounded subset admits only child-node count, not arbitrary rules
     * or variable/default inference. A detached clone keeps the source immutable. */
    internal fun selectRootBranches(source: Element,count: Int,assistantCount: Int=0): Element {
        if(count !in 0..256 || assistantCount !in 0..256 || count+assistantCount>256) fail("invalid conditional data count")
        val root=source.cloneNode(true) as Element
        var expanded=0
        fun matches(n: Element): Boolean {
            if(attr(n,"func")!="cnt" || attr(n,"axis")!="ch" || attr(n,"ptType") !in setOf("node","asst") ||
                attr(n,"arg") !in setOf(null,"none") ||
                attr(n,"hideLastTrans") !in setOf(null,"1","true","0","false"))
                fail("unsupported root conditional expression")
            val value=attr(n,"val")?.toIntOrNull()?.takeIf { it in 0..256 }
                ?: fail("invalid root conditional comparison")
            val candidates=if(attr(n,"ptType")=="asst") assistantCount else count
            val actual=iteratorCount(candidates,attr(n,"st"),attr(n,"cnt"),attr(n,"step"))
            return when(attr(n,"op")) {
                "equ" -> actual==value
                "neq" -> actual!=value
                "gt" -> actual>value
                "lt" -> actual<value
                "gte" -> actual>=value
                "lte" -> actual<=value
                else -> fail("unsupported root conditional operator")
            }
        }
        while(true) {
            val choice=children(root).firstOrNull { it.namespaceURI==D && it.localName=="choose" } ?: break
            if(++expanded>32) fail("root conditional expansion budget exceeded")
            allowed(choice,setOf("if","else"))
            val branches=children(choice)
            if(branches.isEmpty() || branches.size>32 || branches.first().localName!="if" ||
                branches.count { it.localName=="else" }>1 ||
                branches.dropLast(1).any { it.localName=="else" })
                fail("invalid root conditional branch order")
            val selected=branches.firstOrNull { it.localName=="else" || matches(it) }
            if(selected!=null) for(child in children(selected)) {
                if(child.namespaceURI!=D || child.localName !in setOf("alg","presOf","shape","constrLst","ruleLst","forEach","varLst","layoutNode","choose"))
                    fail("unsupported selected root conditional content")
                root.insertBefore(child.cloneNode(true),choice)
            }
            root.removeChild(choice)
            if(children(root).size>1024) fail("root conditional child budget exceeded")
        }
        return root
    }

    fun reconstruct(data: Document,layout: Document,quick: Document,colors: Document,
        frame: PptxShapeTransform.Rect): Document {
        val dm=root(data,"dataModel")
        val lo=root(layout,"layoutDef")
        val qs=root(quick,"styleDef")
        val cs=root(colors,"colorsDef")
        val original=one(lo,"layoutNode") ?: fail("missing layout node")
        val node=if(children(original).any { it.namespaceURI==D && it.localName=="choose" })
            selectRootBranches(original,rootChildCount(dm)) else original
        if(attr(one(node,"alg"),"type")=="hierChild")
            return render(hierarchyItems(dm,node,frame),qs,cs)
        if(attr(one(node,"alg"),"type")=="composite")
            return render(rootCompositeItems(dm,node,frame),qs,cs)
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
        fun param(key: String)=params.singleOrNull { attr(it,"type")==key }?.let { identity(it,"val") }
        if(algorithm=="lin") {
            if(param("horzAlign") !in setOf(null,"l","ctr","r") ||
                param("vertAlign") !in setOf(null,"t","mid","b") ||
                param("nodeHorzAlign") !in setOf(null,"l","ctr","r") ||
                param("nodeVertAlign") !in setOf(null,"t","mid","b"))
                fail("unsupported linear alignment")
            // Every admitted child slot has the same dimensions. Alignment
            // of individual slots within the occupied row/column therefore
            // has no effect; group alignment positions the occupied bounds.
        }
        if(algorithm=="cycle" && (param("rotPath") !in setOf(null,"none") || param("ctrShpMap") !in setOf(null,"none")))
            fail("unsupported rotated or centered cycle node")
        fun angleParam(key: String,default: Double): Double =
            param(key)?.let { it.toDoubleOrNull() ?: fail("invalid cycle angle") } ?: default
        val direction=params.singleOrNull { attr(it,"type")=="linDir" }?.let { attr(it,"val") }
            ?: "fromL"
        val loop=one(node,"forEach") ?: fail("missing data iterator")
        allowed(loop,setOf("layoutNode","forEach"))
        if(attr(loop,"axis")!="ch" || attr(loop,"ptType")!="node" ||
            attr(loop,"ref")!=null ||
            attr(loop,"hideLastTrans") !in setOf(null,"1","true")) fail("unsupported iterator")
        val leaf=one(loop,"layoutNode") ?: fail("missing leaf")
        val transitionLoop=one(loop,"forEach")
        val transitionLeaf=transitionLoop?.let {
            if(algorithm!="lin" || children(loop)!=listOf(leaf,it) ||
                attr(it,"axis")!="followSib" || attr(it,"ptType")!="sibTrans" || attr(it,"cnt")!="1" ||
                attr(it,"st") !in setOf(null,"1") || attr(it,"step") !in setOf(null,"1") ||
                attr(it,"ref")!=null || attr(it,"hideLastTrans") !in setOf(null,"1","true"))
                fail("unsupported sibling transition iterator")
            allowed(it,setOf("layoutNode"))
            one(it,"layoutNode") ?: fail("missing transition leaf")
        }
        val transitionName=transitionLeaf?.let { identity(it,"name") }
        val spacer=transitionLeaf!=null && attr(one(transitionLeaf,"shape"),"type")==null
        if(transitionLeaf!=null) {
            allowed(transitionLeaf,setOf("alg","presOf","shape","constrLst","ruleLst"))
            if(spacer) {
                val a=one(transitionLeaf,"alg")
                val p=one(transitionLeaf,"presOf")
                val shape=one(transitionLeaf,"shape")
                if(attr(a,"type")!="sp" || attr(p,"axis")!="self" ||
                    attr(p,"ptType") !in setOf(null,"sibTrans","all") ||
                    listOf("st","cnt","step","hideLastTrans").any { attr(p,it)!=null } ||
                    shape==null || shape.attributes.length!=0) fail("unsupported invisible transition")
                empty(a);empty(p);empty(shape)
                empty(one(transitionLeaf,"constrLst"));empty(one(transitionLeaf,"ruleLst"))
            } else leafItem(transitionLeaf,null,Box(0.0,0.0,1.0,1.0),0,false,transition=true)
        }
        val composite=attr(one(leaf,"alg"),"type")=="composite"
        val name=identity(leaf,"name")
        if(transitionName==name) fail("ambiguous transition layout name")
        // Validate a plain leaf before allocating the diagram.
        if(!composite) leafItem(leaf,null,Box(0.0,0.0,1.0,1.0),0,false)
        // Solve explicit child dimensions against the root. Missing sizes
        // use the linear algorithm's full-area natural child dimensions.
        var dw=frame.width;var dh=frame.height;var gap=0.0
        val seen=mutableSetOf<String>()
        val transitionDimensions=mutableMapOf<String,Element>()
        for(c in children(one(node,"constrLst"))) {
            if(c.namespaceURI!=D || c.localName!="constr" || attr(c,"op") !in setOf(null,"equ"))
                fail("unsupported constraint")
            val type=identity(c,"type")
            if(!seen.add(type+":"+(attr(c,"forName") ?: ""))) fail("duplicate constraint")
            if(type in setOf("w","h")) {
                if(transitionName!=null && attr(c,"forName")==transitionName) {
                    if(attr(c,"for")!="ch") fail("unsupported transition size target")
                    transitionDimensions[type]=c
                    continue
                }
                if(attr(c,"for")!="ch" || attr(c,"forName")!=name || attr(c,"refFor") !in setOf(null,"self") ||
                    attr(c,"refForName")!=null) fail("unsupported child dimension constraint")
                val size=dimension(c,frame,100.0)
                require(size.isFinite() && size>0)
                if(type=="w") dw=size else dh=size
            } else if(type=="sibSp") {
                if(attr(c,"for") !in setOf(null,"self") || attr(c,"forName")!=null || attr(c,"refFor") !in setOf(null,"self") ||
                    attr(c,"refForName")!=null) fail("unsupported sibling spacing")
                gap=dimension(c,frame,1.0)
                require(gap.isFinite() && gap>=0)
            } else fail("unsupported constraint "+type)
        }
        val ordered=flatPoints(dm)
        if(iteratorCount(ordered.size,attr(loop,"st"),attr(loop,"cnt"),attr(loop,"step"))!=ordered.size)
            fail("flat iterator omits content; multi-iterator layout unsupported")
        if(transitionLeaf!=null) {
            val transitions=siblingTransitions(dm,ordered)
            fun transitionSize(type: String): Double {
                val c=transitionDimensions[type] ?: fail("missing explicit transition "+type)
                val reference=attr(c,"refForName")
                val value=if(reference==null) {
                    if(attr(c,"refFor") !in setOf(null,"self")) fail("unsupported transition reference")
                    dimension(c,frame,100.0)
                } else {
                    if(reference!=name || attr(c,"refFor")!="ch" ||
                        attr(c,"val")?.toDoubleOrNull()?.let { it!=0.0 }==true ||
                        attr(c,"val")!=null && attr(c,"val")?.toDoubleOrNull()==null)
                        fail("unsupported named transition reference")
                    val factor=attr(c,"fact")?.let { it.toDoubleOrNull() ?: fail("invalid transition factor") } ?: 1.0
                    if(!factor.isFinite() || factor !in 0.0..100.0) fail("invalid transition factor")
                    (when(attr(c,"refType")) { "w" -> dw; "h" -> dh; else -> fail("unsupported transition reference") })*factor
                }
                if(!value.isFinite() || value<=0) fail("invalid transition size")
                return value
            }
            val tw=transitionSize("w");val th=transitionSize("h")
            val sizes=ordered.flatMapIndexed { i,_ ->
                if(i<transitions.size) listOf(dw to dh,tw to th) else listOf(dw to dh)
            }
            val boxes=linearSlots(frame.width,frame.height,sizes,direction,gap,
                param("horzAlign") ?: "ctr",param("vertAlign") ?: "mid",
                param("nodeHorzAlign") ?: "ctr",param("nodeVertAlign") ?: "mid")
            val items=mutableListOf<Item>()
            for((i,entry) in ordered.withIndex()) {
                if(composite) expandComposite(leaf,entry,boxes[2*i],i,1,items)
                else items.add(leafItem(leaf,entry,boxes[2*i],i,false))
                if(one(entry,"t")!=null && items.count { it.point===entry && it.paintText }!=1)
                    fail("composite text mapping is missing or ambiguous")
                if(i<transitions.size) {
                    val point=transitions[i]
                    if(spacer) {
                        if(one(point,"t")!=null || one(point,"spPr")!=null || one(point,"prSet")!=null)
                            fail("invisible transition contains explicit data or styling")
                    } else items.add(leafItem(transitionLeaf,point,boxes[2*i+1],i,false,transition=true))
                }
            }
            return render(items,qs,cs)
        }
        val boxes=when(algorithm) {
            "cycle" -> cycle(frame.width,frame.height,ordered.size,dw,dh,gap,
                angleParam("stAng",0.0),angleParam("spanAng",360.0))
            "snake" -> {
                val breakpoint=param("bkpt") ?: fail("missing snake breakpoint")
                val fixed=param("bkPtFixedVal")?.let { it.toIntOrNull() ?: fail("invalid fixed snake break") }
                val flow=param("flowDir") ?: fail("missing snake flow direction")
                val limit=snakeBreak(frame.width,frame.height,ordered.size,dw,dh,gap,flow,breakpoint,fixed)
                val grow=param("grDir") ?: fail("missing snake grow direction")
                val continuation=param("contDir") ?: fail("missing snake continuation direction")
                if(continuation !in setOf("sameDir","revDir")) fail("invalid snake continuation direction")
                snake(frame.width,frame.height,ordered.size,dw,dh,gap,flow,grow,continuation=="revDir",limit)
            }
            else -> linear(frame.width,frame.height,ordered.size,direction,dw,dh,gap,
                param("horzAlign") ?: "ctr",param("vertAlign") ?: "mid")
        }

        val items=mutableListOf<Item>()
        for((i,entry) in ordered.withIndex()) {
            if(composite) expandComposite(leaf,entry,boxes[i],i,1,items)
            else items.add(leafItem(leaf,entry,boxes[i],i,false))
        }
        // A composite card may have separate shape and text slots, but
        // must not silently drop or duplicate the source content.
        if(composite) for(entry in ordered) {
            if(one(entry,"t")!=null && items.count { it.point===entry && it.paintText }!=1)
                fail("composite text mapping is missing or ambiguous")
        }
        return render(items,qs,cs)
    }

    private fun render(items: List<Item>,qs: Element,cs: Element): Document {
        require(items.size in 1..1024)
        fun labelIn(n: Element,label: String): Element=children(n).filter {
            it.namespaceURI==D && it.localName=="styleLbl" && attr(it,"name")==label
        }.singleOrNull() ?: fail("missing or ambiguous style label "+label)
        val out=DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }.newDocumentBuilder().newDocument()
        fun add(parent: Node,ns: String,n: String): Element=out.createElementNS(ns,
            (if(ns==DSP) "dsp:" else "a:")+n).also { parent.appendChild(it) }
        val drawing=add(out,DSP,"drawing")
        val tree=add(drawing,DSP,"spTree")
        add(tree,DSP,"grpSpPr")
        for((i,item) in items.withIndex()) {
            val point=item.point;val box=item.box;val kind=item.kind
            val quickLabel=labelIn(qs,item.label);val colorLabel=labelIn(cs,item.label)
            val style=one(quickLabel,"style") ?: fail("missing shape style")
            if(children(quickLabel).any { it.localName !in setOf("style","scene3d","sp3d","txPr") } ||
                children(one(quickLabel,"scene3d")).isNotEmpty() || children(one(quickLabel,"sp3d")).isNotEmpty() ||
                children(one(quickLabel,"txPr")).isNotEmpty()) fail("unsupported quick style effects/text")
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
            add(p,A,"prstGeom").apply {
                setAttribute("prst",kind)
                val list=add(this,A,"avLst")
                for((name,value) in item.adjustments) add(list,A,"gd").apply {
                    setAttribute("name",name);setAttribute("fmla","val "+value)
                }
            }
            if(item.textOnly) {
                // Geometry-hidden text uses its own explicit no-paint
                // properties, not the background card's fill/line.
                add(p,A,"noFill")
                add(p,A,"ln").apply { add(this,A,"noFill") }
            } else for(c in children(sourceProps)) p.appendChild(out.importNode(c,true))
            val destStyle=add(sp,DSP,"style")
            for(c in children(style)) {
                if(c.namespaceURI!=A || c.localName !in setOf("lnRef","fillRef","effectRef","fontRef"))
                    fail("unsupported style reference")
                val copy=out.importNode(c,true) as Element
                val listName=when(c.localName) { "lnRef" -> "linClrLst";"fillRef" -> "fillClrLst";"effectRef" -> "effectClrLst";else -> "txFillClrLst" }
                val list=one(colorLabel,listName)
                val palette=children(list)
                if(palette.isNotEmpty()) {
                    // Only direct modulo cycling is admitted for multi-color
                    // lists; span interpolation and repeat distribution remain
                    // explicit boundaries.
                    val chosen=if(palette.size==1) palette.single()
                        else if(attr(list,"meth")=="cycle") palette[item.colorIndex%palette.size]
                        else fail("unsupported varying color list")
                    if(chosen.namespaceURI!=A) fail("foreign SmartArt color")
                    for(old in children(copy)) copy.removeChild(old)
                    copy.appendChild(out.importNode(chosen,true))
                }
                destStyle.appendChild(copy)
            }
            val body=if(item.paintText) one(point,"t") else null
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
