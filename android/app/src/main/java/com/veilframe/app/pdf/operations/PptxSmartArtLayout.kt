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
        val scaleX = if (horizontal) minOf(1.0, width / needW) else minOf(1.0, width / needW)
        val scaleY = if (horizontal) minOf(1.0, height / needH) else minOf(1.0, height / needH)
        val w = desiredW * scaleX; val h = desiredH * scaleY; val gap = spacing * (if (horizontal) scaleX else scaleY)
        val freeW = maxOf(0.0, width - needW * scaleX)
        val freeH = maxOf(0.0, height - needH * scaleY)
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

    private data class RuleSpec(
        val type: String,
        val scope: String,
        val forName: String,
        val ptType: String,
        val floorVal: Double?,
        val factor: Double?,
        val maxVal: Double?
    )

    private data class Item(val point: Element?,val box: Box,val kind: String,val label: String,
        val textOnly: Boolean=false,val paintText: Boolean=true,val colorIndex: Int=0,
        val adjustments: Map<String,Long> = emptyMap(),
        val nominalFontPt: Double?=null,val minFontPt: Double?=null,
        val maxFontPt: Double?=null,val fontFactor: Double?=null)

    private fun parseRules(ruleLst: Element?,allowedTypes: Set<String>,validChildNames: Set<String>?,
        allowSelf: Boolean): List<RuleSpec> {
        if(ruleLst==null) return emptyList()
        return children(ruleLst).map { c ->
            if(c.namespaceURI!=D || c.localName!="rule") fail("unsupported rule element")
            empty(c)
            for(i in 0 until c.attributes.length) {
                val a=c.attributes.item(i)
                if(a.namespaceURI=="http://www.w3.org/2000/xmlns/") continue
                if(a.namespaceURI!=null || a.nodeName !in setOf("type","for","forName","ptType","val","fact","max"))
                    fail("unsupported rule attribute: "+a.nodeName)
            }
            val type=identity(c,"type")
            if(type !in allowedTypes) fail("unsupported rule type: "+type)
            val scope=attr(c,"for") ?: "self"
            if(scope !in setOf("self","ch","des")) fail("unsupported rule scope: "+scope)
            val forName=attr(c,"forName") ?: ""
            val ptType=attr(c,"ptType") ?: "all"
            if(ptType !in setOf("all","node","nonAsst","asst","parTrans","sibTrans","doc"))
                fail("unsupported rule point type: "+ptType)
            if(scope=="ch" && validChildNames!=null && forName.isNotEmpty() && forName !in validChildNames)
                fail("unknown rule target child: "+forName)
            if(scope=="self" && !allowSelf && type !in setOf("primFontSz","secFontSz"))
                fail("unsupported self rule in container: "+type)
            val isFont=type in setOf("primFontSz","secFontSz")
            fun optNum(key: String,maxAbs: Double,scale: Double): Double? {
                val raw=attr(c,key) ?: return null
                if(raw.equals("NaN",ignoreCase=true)) return null
                val d=raw.toDoubleOrNull() ?: fail("invalid rule number for "+key)
                if(!d.isFinite() || d<0.0 || d>maxAbs || (isFont && key!="fact" && d<1.0))
                    fail("rule number out of range for "+key)
                return d*scale
            }
            val floorVal=optNum("val",if(isFont) 400.0 else 100_000.0,if(isFont) 1.0 else 36_000.0)
            val maxVal=optNum("max",if(isFont) 400.0 else 100_000.0,if(isFont) 1.0 else 36_000.0)
            val factor=optNum("fact",1000.0,1.0)
            if(floorVal!=null && maxVal!=null && maxVal<floorVal) fail("conflicting rule max < val")
            if(floorVal==null && factor==null && maxVal==null) fail("empty adaptive rule without bounds")
            RuleSpec(type,scope,forName,ptType,floorVal,factor,maxVal)
        }
    }

    internal fun matchesRulePoint(selector: String, pointType: String?): Boolean = when(selector) {
        "all" -> true
        "node" -> pointType=="node"
        "nonAsst" -> pointType=="node" || pointType=="doc"
        "asst","parTrans","sibTrans","doc" -> pointType==selector
        else -> false
    }

    private fun relaxScalar(base: Double,rules: List<Pair<Int,RuleSpec>>,alphas: DoubleArray,minFloor: Double): Double {
        var cur=base
        for((idx,rule) in rules) {
            val upper=rule.maxVal?.let { minOf(cur,it) } ?: cur
            // A maximum-only rule caps the nominal value; it does not
            // authorize arbitrary shrinking during the priority search.
            val floor=maxOf(minFloor,rule.floorVal ?: (rule.factor?.let { cur*it } ?: upper))
            cur=if(floor<=upper) floor+alphas[idx]*(upper-floor) else minOf(upper,cur)
        }
        return cur
    }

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

    private data class FontSpec(val nominalPt: Double?=null,val minPt: Double?=null,
        val maxPt: Double?=null,val factor: Double?=null) {
        fun mergeChild(child: FontSpec)=FontSpec(child.nominalPt ?: nominalPt,child.minPt ?: minPt,
            child.maxPt ?: maxPt,child.factor ?: factor)
        fun applyRules(rules: List<RuleSpec>): FontSpec {
            var result=this
            for(r in rules) if(r.type=="primFontSz") {
                result=result.mergeChild(FontSpec(minPt=r.floorVal,maxPt=r.maxVal,factor=r.factor))
            }
            return result
        }
    }

    /** Bounds for the shrink-only font-fit subset. The maximum limits the
     * candidate nominal size; factor supplies a relative relaxation floor. */
    internal fun fontScaleLimits(nominal: Double,minPt: Double?,maxPt: Double?,factor: Double?): Pair<Double,Double> {
        require(nominal.isFinite() && nominal>0.0)
        val upper=minOf(1.0,(maxPt ?: nominal)/nominal).coerceIn(0.0025,1.0)
        val lower=when {
            minPt!=null -> minPt/nominal
            factor!=null -> factor
            else -> upper
        }.coerceIn(0.0025,upper)
        return lower to upper
    }

    private fun leafItem(node: Element,point: Element?,box: Box,index: Int,composite: Boolean,
        rootMapped: Boolean=false,transition: Boolean=false,inheritedFont: FontSpec=FontSpec()): Item {
        allowed(node,setOf("alg","presOf","shape","constrLst","ruleLst"))
        var leafNomPt: Double?=null
        for(c in children(one(node,"constrLst"))) {
            if(c.namespaceURI!=D || c.localName!="constr" || attr(c,"type")!="primFontSz" ||
                attr(c,"op") !in setOf(null,"none","equ")) fail("unsupported leaf constraint")
            empty(c)
            val pt=attr(c,"val")?.toDoubleOrNull() ?: fail("invalid leaf font size")
            if(!pt.isFinite() || pt !in 1.0..400.0) fail("leaf font size out of range")
            leafNomPt=pt
        }
        val leafFontRules=parseRules(one(node,"ruleLst"),setOf("primFontSz","secFontSz"),null,allowSelf=true)
        val leafAxis=attr(one(node,"presOf"),"axis")
        val leafRole=if(transition) "sibTrans" else if(rootMapped || leafAxis=="self")
            point?.let { attr(it,"type") ?: "node" } else null
        val mergedFont=inheritedFont.mergeChild(FontSpec(leafNomPt)).applyRules(leafFontRules.filter {
            it.scope=="self" && (it.forName.isEmpty() || it.forName==attr(node,"name")) &&
                matchesRulePoint(it.ptType,leafRole)
        })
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
            hidden,!composite || type=="tx",index,shapeAdjustments(shape,kind),mergedFont.nominalPt,mergedFont.minPt,mergedFont.maxPt,mergedFont.factor)
    }

    private data class CompositeSlot(val node: Element,val box: Box,val font: FontSpec,
        val descendants: List<RuleSpec>)

    /** Composite layout nodes are local coordinate systems; child
     * constraints refer to the parent frame or a named sibling. */
    private fun compositeSlots(node: Element,box: Box,inheritedFont: FontSpec=FontSpec(),
        contextRole: String?="doc",ancestorRules: List<RuleSpec> = emptyList()): List<CompositeSlot> {
        allowed(node,setOf("alg","presOf","shape","constrLst","ruleLst","layoutNode"))
        empty(one(node,"presOf"));empty(one(node,"shape"))
        if(attr(one(node,"shape"),"type")!=null || attr(one(node,"presOf"),"axis")!=null)
            fail("visible or remapped composite container")
        val alg=one(node,"alg")
        if(attr(alg,"type")!="composite") fail("invalid composite")
        empty(alg)
        val nodes=children(node).filter { it.namespaceURI==D && it.localName=="layoutNode" }
        val names=nodes.map { identity(it,"name") }
        val roles=nodes.associate { child ->
            val pres=one(child,"presOf")
            val role=when(attr(pres,"axis")) {
                "ch" -> attr(pres,"ptType").takeIf { it in setOf("node","asst","sibTrans","parTrans","doc") }
                "self" -> contextRole
                else -> if(attr(one(child,"alg"),"type")=="composite") contextRole else null
            }
            identity(child,"name") to role
        }
        val nominalFonts=mutableMapOf<String,Double>()
        var selfNominalFont: Double?=null
        val equations=buildList {
            for(c in children(one(node,"constrLst"))) {
                if(c.namespaceURI!=D || c.localName!="constr" || attr(c,"op") !in setOf(null,"none","equ","gte","lte") ||
                    attr(c,"ptType") !in setOf(null,"all","node") ||
                    attr(c,"refPtType") !in setOf(null,"all","node")) fail("unsupported composite constraint")
                empty(c)
                val type=identity(c,"type")
                if(type=="primFontSz") {
                    val scope=attr(c,"for") ?: "ch"
                    val pt=attr(c,"val")?.toDoubleOrNull() ?: fail("invalid composite font size")
                    if(!pt.isFinite() || pt !in 1.0..400.0 || scope !in setOf("ch","self","des"))
                        fail("unsupported composite font constraint")
                    val fn=attr(c,"forName")
                    if(fn!=null) nominalFonts[fn]=pt else selfNominalFont=pt
                    continue
                }
                if(attr(c,"for")!="ch") fail("unsupported composite constraint")
                val target=PptxSmartArtConstraints.Key(identity(c,"forName"),type)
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
                add(PptxSmartArtConstraints.Equation(target,source,factor,
                    if(source==null) absoluteLength(requireNotNull(value)) else 0.0,
                    attr(c,"op")?.takeUnless { it=="none" } ?: "equ"))
            }
        }
        val localRules=parseRules(one(node,"ruleLst"),
            PptxSmartArtConstraints.properties+setOf("primFontSz","secFontSz"),names.toSet(),allowSelf=false)
        val allRules=ancestorRules+localRules
        require(allRules.size<=128) { "Inherited SmartArt rule budget exceeded" }
        val descendants=allRules.filter { it.scope=="des" }
        val applicable=allRules.filter {
            it.scope!="self" && (it.forName.isEmpty() || it.forName in names)
        }
        val spatialRules=applicable.filter { it.type in PptxSmartArtConstraints.properties }.map {
            PptxSmartArtConstraints.Rule(PptxSmartArtConstraints.Key(it.forName,it.type),
                it.ptType,it.floorVal,it.factor,it.maxVal)
        }
        val positions=PptxSmartArtConstraints.solveAdaptive(box.w,box.h,names,equations,spatialRules,roles)
        val baseFont=inheritedFont.mergeChild(FontSpec(selfNominalFont)).applyRules(allRules.filter {
            it.scope=="self" && (it.forName.isEmpty() || it.forName==attr(node,"name")) &&
                matchesRulePoint(it.ptType,contextRole)
        })
        return nodes.mapIndexed { i,child ->
            val nm=names[i]
            val local=positions.getValue(nm)
            val childFont=baseFont.mergeChild(FontSpec(nominalFonts[nm])).applyRules(applicable.filter {
                (it.forName.isEmpty() || it.forName==nm) && matchesRulePoint(it.ptType,roles[nm])
            })
            CompositeSlot(child,local.copy(x=box.x+local.x,y=box.y+local.y),childFont,descendants)
        }
    }

    private fun expandComposite(node: Element,point: Element,box: Box,index: Int,depth: Int,
        output: MutableList<Item>,inheritedFont: FontSpec=FontSpec(),ancestorRules: List<RuleSpec> = emptyList()) {
        require(depth in 1..8 && output.size<1024) { "SmartArt composite expansion budget exceeded" }
        for((child,placed,slotFont,descendants) in compositeSlots(node,box,inheritedFont,attr(point,"type") ?: "node",ancestorRules)) {
            if(attr(one(child,"alg"),"type")=="composite")
                expandComposite(child,point,placed,index,depth+1,output,slotFont,descendants)
            else {
                if(output.size>=1024) fail("composite shape budget exceeded")
                output.add(leafItem(child,point,placed,index,true,inheritedFont=slotFont))
            }
        }
    }

    /** Root context starts at the document point. Direct named composite
     * slots may explicitly map one ordered child (one-based st, cnt=1).
     * Unmapped decoration slots paint geometry only. No guessed mapping. */
    private fun rootCompositeItems(dm: Element,node: Element,frame: PptxShapeTransform.Rect): List<Item> {
        val points=flatPoints(dm)
        val items=mutableListOf<Item>()
        for((child,box,slotFont,descendants) in compositeSlots(node,Box(0.0,0.0,frame.width,frame.height))) {
            if(items.size>=1024) fail("root composite shape budget exceeded")
            val pres=one(child,"presOf")
            val axis=attr(pres,"axis")
            if(axis==null) {
                if(attr(one(child,"alg"),"type")!="sp" ||
                    listOf("st","cnt","step","ptType","hideLastTrans").any { attr(pres,it)!=null })
                    fail("unsupported unmapped root composite slot")
                items.add(leafItem(child,null,box,0,true,inheritedFont=slotFont))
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
                    expandComposite(mapped,point,box,start-1,1,items,slotFont,descendants)
                } else items.add(leafItem(child,point,box,start-1,true,rootMapped=true,inheritedFont=slotFont))
            }
        }
        for(point in points) {
            if(items.none { it.point===point } ||
                one(point,"t")!=null && items.count { it.point===point && it.paintText }!=1)
                fail("root composite point mapping is missing or ambiguous")
        }
        return items
    }

    private data class HierarchyPoint(val data: Element,val leaf: Element,
        val rules: List<RuleSpec>,val descendants: List<RuleSpec>)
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
        fun container(n: Element,type: String,allowRules: Boolean=false) {
            allowed(n,setOf("alg","presOf","shape","constrLst","ruleLst","layoutNode","forEach"))
            empty(one(n,"presOf"));empty(one(n,"shape"))
            if(!allowRules) empty(one(n,"ruleLst"))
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
        container(root,"hierChild",allowRules=true)
        val (rootRole,top)=iterator(root)
        if(rootRole!="node") fail("unsupported root assistant iterator")
        var dw=frame.width;var dh=frame.height
        // Explicit geometry sizing and spacing on the root. A common
        // size is used across the finite unrolled hierarchy.
        var siblingGap: Double?=null;var levelGap: Double?=null
        var hierNominalFontPt: Double?=null
        val properties=mutableSetOf<String>()
        for(c in children(one(root,"constrLst"))) {
            val key=identity(c,"type")
            if(c.namespaceURI!=D || c.localName!="constr" || !properties.add(key) ||
                attr(c,"op") !in setOf(null,"none","equ") || attr(c,"refFor") !in setOf(null,"self") ||
                attr(c,"refForName")!=null) fail("unsupported hierarchy constraint")
            if(key=="primFontSz") {
                empty(c)
                val pt=attr(c,"val")?.toDoubleOrNull() ?: fail("invalid hierarchy font size")
                if(!pt.isFinite() || pt !in 1.0..400.0) fail("hierarchy font size out of range")
                hierNominalFontPt=pt
                continue
            }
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
        val hierRules=parseRules(one(root,"ruleLst"),
            setOf("w","h","sibSp","sp","primFontSz","secFontSz"),setOf(identity(top,"name")),allowSelf=true)
        val hierarchyRuleTypes=setOf("w","h","primFontSz","secFontSz")
        val rootDesc=hierRules.filter { it.scope=="des" && it.type in hierarchyRuleTypes+
            PptxSmartArtConstraints.properties }
        val rootChildren=hierRules.filter { it.scope=="ch" }
        fun localRules(n: Element)=parseRules(one(n,"ruleLst"),hierarchyRuleTypes,null,allowSelf=true)
        fun matches(r: RuleSpec,role: String,vararg names: String?)=matchesRulePoint(r.ptType,role) &&
            (r.forName.isEmpty() || names.any { it==r.forName })
        fun bounded(rules: List<RuleSpec>): List<RuleSpec> = rules.also {
            require(it.size<=128) { "Hierarchy inherited rule budget exceeded" }
        }
        val hierFont=FontSpec(hierNominalFontPt).applyRules(hierRules.filter {
            it.scope=="self" && (it.forName.isEmpty() || it.forName==attr(root,"name")) && matchesRulePoint(it.ptType,"doc")
        })
        fun build(id: String,sourceTemplate: Element,depth: Int,ancestor: List<RuleSpec>,
            direct: List<RuleSpec>): PptxSmartArtHierarchy.Node<HierarchyPoint> {
            if(depth>=16 || !seen.add(id)) fail("cyclic or deep hierarchy")
            val childIds=childrenOf(id)
            val regularIds=childIds.filterNot(::isAssistant)
            val assistantIds=childIds.filter(::isAssistant)
            val template=if(children(sourceTemplate).any { it.namespaceURI==D && it.localName=="choose" })
                selectRootBranches(sourceTemplate,regularIds.size,assistantIds.size) else sourceTemplate
            // A selected terminal branch may paint the data node directly,
            // rather than retain a redundant hierRoot wrapper. Do not permit
            // a direct shape branch to silently omit descendants.
            val dataPoint=byId.getValue(id)
            val role=attr(dataPoint,"type") ?: "node"
            val templateName=attr(template,"name")
            val inheritedForTemplate=(ancestor+direct).filter { matches(it,role,templateName) }
            if(attr(one(template,"alg"),"type") in setOf("sp","tx")) {
                if(childIds.isNotEmpty()) fail("terminal hierarchy branch omits descendants")
                leafItem(template,dataPoint,Box(0.0,0.0,1.0,1.0),0,false)
                return PptxSmartArtHierarchy.Node(HierarchyPoint(dataPoint,template,bounded(inheritedForTemplate),
                    bounded(ancestor)),emptyList())
            }
            container(template,"hierRoot",allowRules=true);empty(one(template,"constrLst"))
            val own=localRules(template)
            val descend=bounded(ancestor+own.filter { it.scope=="des" })
            if(one(template,"forEach")!=null) fail("hierarchy root contains unsupported direct iterator")
            val nodes=children(template).filter { it.localName=="layoutNode" }
            val holders=nodes.filter { attr(one(it,"alg"),"type")=="hierChild" }
            val leaf=nodes.filter { it !in holders }.singleOrNull() ?: fail("missing or ambiguous hierarchy node shape")
            if(holders.size>2) fail("multiple hierarchy child groups")
            val templates=linkedMapOf<String,Element>()
            val holderRules=linkedMapOf<String,List<RuleSpec>>()
            for(holder in holders) {
                container(holder,"hierChild",allowRules=true);empty(one(holder,"constrLst"))
                val (childRole,childTemplate)=iterator(holder)
                if(templates.put(childRole,childTemplate)!=null) fail("duplicate hierarchy child role")
                val rules=localRules(holder)
                if(rules.any { it.scope=="self" && it.type in setOf("w","h") })
                    fail("hierarchy group self dimensions require a separate group solver")
                holderRules[childRole]=rules
            }
            if(regularIds.isNotEmpty() && "node" !in templates ||
                assistantIds.isNotEmpty() && "asst" !in templates) fail("hierarchy template omits descendants")
            // Admit explicit assistant tiers only, not a guessed sideways or
            // hanging org chart. Both groups use the same saved alignment.
            if(templates.keys.toList()==listOf("node","asst"))
                fail("unsupported assistant group order")
            fun child(id: String,childRole: String): PptxSmartArtHierarchy.Node<HierarchyPoint> {
                val holder=holderRules.getValue(childRole)
                val childDesc=bounded(descend+holder.filter { it.scope=="des" })
                val childDirect=holder.filter { it.scope=="ch" }
                return build(id,templates.getValue(childRole),depth+1,childDesc,childDirect)
            }
            val assistants=assistantIds.map { child(it,"asst") }
            val children=regularIds.map { child(it,"node") }
            val leafName=attr(leaf,"name")
            val pointRules=bounded((inheritedForTemplate+
                ancestor.filter { matches(it,role,leafName) }+
                own.filter {
                    when(it.scope) {
                        "self" -> matches(it,role,templateName)
                        "ch","des" -> matches(it,role,leafName)
                        else -> false
                    }
                }).distinct())
            return PptxSmartArtHierarchy.Node(HierarchyPoint(dataPoint,leaf,pointRules,descend),children,assistants)
        }
        val forest=childrenOf(docId).map { build(it,top,0,rootDesc,rootChildren) }
        if(seen!=ids) fail("hierarchy contains disconnected data")
        val a=align ?: fail("missing explicit hierarchy alignment")
        val defaultGap=minOf(dw,dh)*.1
        val baseSib=siblingGap ?: defaultGap
        val baseLvl=levelGap ?: defaultGap
        val allPointRules=mutableListOf<RuleSpec>()
        fun collectRules(n: PptxSmartArtHierarchy.Node<HierarchyPoint>) {
            allPointRules.addAll(n.value.rules)
            (n.children+n.assistants).forEach(::collectRules)
        }
        forest.forEach(::collectRules)
        val hierSpatialRules=(hierRules.filter {
            it.scope=="self" && it.type in setOf("sibSp","sp") ||
                it.type in setOf("w","h") && it in allPointRules
        }+allPointRules.filter { it.type in setOf("w","h") }).distinct().mapIndexed { idx,r -> idx to r }
        require(hierSpatialRules.size<=128) { "Hierarchy spatial rule budget exceeded" }
        fun dimensions(p: HierarchyPoint,alphas: DoubleArray): Pair<Double,Double> {
            val applicable=hierSpatialRules.filter { it.second in p.rules }
            return relaxScalar(dw,applicable.filter { it.second.type=="w" },alphas,1.0) to
                relaxScalar(dh,applicable.filter { it.second.type=="h" },alphas,1.0)
        }
        fun placeHierarchy(alphas: DoubleArray): List<PptxSmartArtHierarchy.Placement<HierarchyPoint>> {
            val spacing=hierSpatialRules.filter { it.second.scope=="self" && matchesRulePoint(it.second.ptType,"doc") }
            val sib=relaxScalar(baseSib,spacing.filter { it.second.type=="sibSp" },alphas,0.0)
            val lvl=relaxScalar(baseLvl,spacing.filter { it.second.type=="sp" },alphas,0.0)
            return PptxSmartArtHierarchy.place(forest,frame.width,frame.height,dw,dh,sib,lvl,a) { p ->
                dimensions(p,alphas)
            }
        }
        val placed=if(hierSpatialRules.isEmpty()) {
            PptxSmartArtHierarchy.place(forest,frame.width,frame.height,dw,dh,baseSib,baseLvl,a)
        } else {
            PptxSmartArtConstraints.solveWithRules(hierSpatialRules.size) { alphas ->
                runCatching {
                    val boxes=placeHierarchy(alphas)
                    if(boxes.all { p ->
                        val (w,h)=dimensions(p.value,alphas)
                        p.box.w>=w*(1.0-1e-6) && p.box.h>=h*(1.0-1e-6)
                    }) boxes else null
                }.getOrNull()
            } ?: placeHierarchy(DoubleArray(hierSpatialRules.size))
        }
        val result=mutableListOf<Item>()
        for((index,p) in placed.withIndex()) {
            val value=p.value
            val pointFont=hierFont.applyRules(value.rules)
            if(attr(one(value.leaf,"alg"),"type")=="composite")
                expandComposite(value.leaf,value.data,p.box,index,1,result,pointFont,value.descendants.filter {
                    it.scope=="des" && it.type in PptxSmartArtConstraints.properties+setOf("primFontSz","secFontSz")
                })
            else result.add(leafItem(value.leaf,value.data,p.box,index,false,inheritedFont=pointFont))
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
        frame: PptxShapeTransform.Rect,theme: (String)->Int? = { null }): Document {
        val dm=root(data,"dataModel")
        val lo=root(layout,"layoutDef")
        val qs=root(quick,"styleDef")
        val cs=root(colors,"colorsDef")
        val original=one(lo,"layoutNode") ?: fail("missing layout node")
        val node=if(children(original).any { it.namespaceURI==D && it.localName=="choose" })
            selectRootBranches(original,rootChildCount(dm)) else original
        if(attr(one(node,"alg"),"type")=="hierChild")
            return render(hierarchyItems(dm,node,frame),qs,cs,theme)
        if(attr(one(node,"alg"),"type")=="composite")
            return render(rootCompositeItems(dm,node,frame),qs,cs,theme)
        allowed(node,setOf("alg","presOf","shape","constrLst","ruleLst","forEach","varLst"))
        empty(one(node,"presOf"));empty(one(node,"shape"));empty(one(node,"varLst"))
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
        var rootNominalFontPt: Double?=null
        val seen=mutableSetOf<String>()
        val transitionDimensions=mutableMapOf<String,Element>()
        for(c in children(one(node,"constrLst"))) {
            if(c.namespaceURI!=D || c.localName!="constr" || attr(c,"op") !in setOf(null,"equ"))
                fail("unsupported constraint")
            val type=identity(c,"type")
            if(!seen.add(type+":"+(attr(c,"forName") ?: ""))) fail("duplicate constraint")
            if(type=="primFontSz") {
                empty(c)
                val pt=attr(c,"val")?.toDoubleOrNull() ?: fail("invalid root font size")
                if(!pt.isFinite() || pt !in 1.0..400.0) fail("root font size out of range")
                rootNominalFontPt=pt
            } else if(type in setOf("w","h")) {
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
        val validChildren=setOf(name)+listOfNotNull(transitionName)
        val rootRules=parseRules(one(node,"ruleLst"),
            setOf("w","h","sibSp","sp","primFontSz","secFontSz"),validChildren,allowSelf=true)
        val rootFont=FontSpec(rootNominalFontPt).applyRules(rootRules.filter {
            it.scope=="self" && (it.forName.isEmpty() || it.forName==attr(node,"name")) && matchesRulePoint(it.ptType,"doc")
        })
        fun pointFont(target: String,role: String): FontSpec = rootFont.applyRules(rootRules.filter {
            it.scope in setOf("ch","des") &&
                (it.forName.isEmpty() || it.forName==target) && matchesRulePoint(it.ptType,role)
        })
        val descendantRules=rootRules.filter { it.scope=="des" &&
            it.type in PptxSmartArtConstraints.properties+setOf("primFontSz","secFontSz") }
        val rootSpatial=rootRules.filter { it.type in setOf("w","h","sibSp") }.mapIndexed { idx,r -> idx to r }
        val ordered=flatPoints(dm)
        if(iteratorCount(ordered.size,attr(loop,"st"),attr(loop,"cnt"),attr(loop,"step"))!=ordered.size)
            fail("flat iterator omits content; multi-iterator layout unsupported")
        fun applyRootSpatial(baseTw: Double,baseTh: Double,alphas: DoubleArray): DoubleArray {
            fun targets(r: RuleSpec,target: String,pointType: String): Boolean =
                (r.forName.isEmpty() || r.forName==target) && matchesRulePoint(r.ptType,pointType)
            val wNodeRules=rootSpatial.filter { it.second.type=="w" && targets(it.second,name,"node") }
            val hNodeRules=rootSpatial.filter { it.second.type=="h" && targets(it.second,name,"node") }
            val gapRules=rootSpatial.filter { it.second.type=="sibSp" && targets(it.second,name,"node") }
            val cw=relaxScalar(dw,wNodeRules,alphas,1.0)
            val ch=relaxScalar(dh,hNodeRules,alphas,1.0)
            val cgap=relaxScalar(gap,gapRules,alphas,0.0)
            val ctw=if(transitionName!=null) {
                val twRules=rootSpatial.filter { it.second.type=="w" && targets(it.second,transitionName,"sibTrans") }
                relaxScalar(baseTw,twRules,alphas,1.0)
            } else baseTw
            val cth=if(transitionName!=null) {
                val thRules=rootSpatial.filter { it.second.type=="h" && targets(it.second,transitionName,"sibTrans") }
                relaxScalar(baseTh,thRules,alphas,1.0)
            } else baseTh
            return doubleArrayOf(cw,ch,cgap,ctw,cth)
        }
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
            val solvedP=if(rootSpatial.isEmpty()) doubleArrayOf(dw,dh,gap,tw,th) else {
                val nCount=ordered.size; val tCount=transitions.size
                val horiz=direction in setOf("fromL","fromR")
                PptxSmartArtConstraints.solveWithRules(rootSpatial.size) { alphas ->
                    val p=applyRootSpatial(tw,th,alphas)
                    val total=nCount+tCount
                    val needW=if(horiz) nCount*p[0]+tCount*p[3]+maxOf(0,total-1)*p[2] else maxOf(p[0],p[3])
                    val needH=if(horiz) maxOf(p[1],p[4]) else nCount*p[1]+tCount*p[4]+maxOf(0,total-1)*p[2]
                    if(needW<=frame.width+1e-6 && needH<=frame.height+1e-6) p else null
                } ?: applyRootSpatial(tw,th,DoubleArray(rootSpatial.size))
            }
            val sizes=ordered.flatMapIndexed { i,_ ->
                if(i<transitions.size) listOf(solvedP[0] to solvedP[1],solvedP[3] to solvedP[4]) else listOf(solvedP[0] to solvedP[1])
            }
            val boxes=linearSlots(frame.width,frame.height,sizes,direction,solvedP[2],
                param("horzAlign") ?: "ctr",param("vertAlign") ?: "mid",
                param("nodeHorzAlign") ?: "ctr",param("nodeVertAlign") ?: "mid")
            val items=mutableListOf<Item>()
            for((i,entry) in ordered.withIndex()) {
                if(composite) expandComposite(leaf,entry,boxes[2*i],i,1,items,pointFont(name,"node"),descendantRules)
                else items.add(leafItem(leaf,entry,boxes[2*i],i,false,inheritedFont=pointFont(name,"node")))
                if(one(entry,"t")!=null && items.count { it.point===entry && it.paintText }!=1)
                    fail("composite text mapping is missing or ambiguous")
                if(i<transitions.size) {
                    val point=transitions[i]
                    if(spacer) {
                        if(one(point,"t")!=null || one(point,"spPr")!=null || one(point,"prSet")!=null)
                            fail("invisible transition contains explicit data or styling")
                    } else items.add(leafItem(transitionLeaf,point,boxes[2*i+1],i,false,transition=true,inheritedFont=pointFont(requireNotNull(transitionName),"sibTrans")))
                }
            }
            return render(items,qs,cs)
        }
        val boxes=when(algorithm) {
            "cycle" -> {
                val stAng=angleParam("stAng",0.0); val spAng=angleParam("spanAng",360.0)
                val solvedP=if(rootSpatial.isEmpty()) doubleArrayOf(dw,dh,gap,0.0,0.0) else {
                    PptxSmartArtConstraints.solveWithRules(rootSpatial.size) { alphas ->
                        val p=applyRootSpatial(0.0,0.0,alphas)
                        val count=ordered.size
                        val fits=if(count==1) p[0]<=frame.width+1e-6 && p[1]<=frame.height+1e-6 else {
                            val full=kotlin.math.abs(spAng)==360.0
                            val step=spAng/(if(full) count else count-1)
                            val pts=List(count) { i -> Math.toRadians(stAng+i*step) }.map { kotlin.math.sin(it) to -kotlin.math.cos(it) }
                            var chord=Double.POSITIVE_INFINITY
                            for(i in pts.indices) for(j in i+1 until pts.size)
                                chord=minOf(chord,kotlin.math.hypot(pts[i].first-pts[j].first,pts[i].second-pts[j].second))
                            if(chord<=1e-6) false else {
                                val r=(kotlin.math.hypot(p[0],p[1])+p[2])/chord
                                val spanW=pts.maxOf { it.first*r }-pts.minOf { it.first*r }+p[0]
                                val spanH=pts.maxOf { it.second*r }-pts.minOf { it.second*r }+p[1]
                                spanW<=frame.width+1e-6 && spanH<=frame.height+1e-6
                            }
                        }
                        if(fits) p else null
                    } ?: applyRootSpatial(0.0,0.0,DoubleArray(rootSpatial.size))
                }
                cycle(frame.width,frame.height,ordered.size,solvedP[0],solvedP[1],solvedP[2],stAng,spAng)
            }
            "snake" -> {
                val breakpoint=param("bkpt") ?: fail("missing snake breakpoint")
                val fixed=param("bkPtFixedVal")?.let { it.toIntOrNull() ?: fail("invalid fixed snake break") }
                val flow=param("flowDir") ?: fail("missing snake flow direction")
                val grow=param("grDir") ?: fail("missing snake grow direction")
                val continuation=param("contDir") ?: fail("missing snake continuation direction")
                if(continuation !in setOf("sameDir","revDir")) fail("invalid snake continuation direction")
                val solvedP=if(rootSpatial.isEmpty()) doubleArrayOf(dw,dh,gap,0.0,0.0) else {
                    PptxSmartArtConstraints.solveWithRules(rootSpatial.size) { alphas ->
                        val p=applyRootSpatial(0.0,0.0,alphas)
                        val lim=snakeBreak(frame.width,frame.height,ordered.size,p[0],p[1],p[2],flow,breakpoint,fixed)
                        val slots=minOf(ordered.size,lim)
                        val tracks=(ordered.size+slots-1)/slots
                        val rows=if(flow=="row") tracks else slots
                        val cols=if(flow=="row") slots else tracks
                        val needW=cols*p[0]+(cols-1)*p[2]
                        val needH=rows*p[1]+(rows-1)*p[2]
                        if(needW<=frame.width+1e-6 && needH<=frame.height+1e-6) p else null
                    } ?: applyRootSpatial(0.0,0.0,DoubleArray(rootSpatial.size))
                }
                val limit=snakeBreak(frame.width,frame.height,ordered.size,solvedP[0],solvedP[1],solvedP[2],flow,breakpoint,fixed)
                snake(frame.width,frame.height,ordered.size,solvedP[0],solvedP[1],solvedP[2],flow,grow,continuation=="revDir",limit)
            }
            else -> {
                val horiz=direction in setOf("fromL","fromR")
                val solvedP=if(rootSpatial.isEmpty()) doubleArrayOf(dw,dh,gap,0.0,0.0) else {
                    PptxSmartArtConstraints.solveWithRules(rootSpatial.size) { alphas ->
                        val p=applyRootSpatial(0.0,0.0,alphas)
                        val count=ordered.size
                        val needW=if(horiz) count*p[0]+(count-1)*p[2] else p[0]
                        val needH=if(horiz) p[1] else count*p[1]+(count-1)*p[2]
                        if(needW<=frame.width+1e-6 && needH<=frame.height+1e-6) p else null
                    } ?: applyRootSpatial(0.0,0.0,DoubleArray(rootSpatial.size))
                }
                linear(frame.width,frame.height,ordered.size,direction,solvedP[0],solvedP[1],solvedP[2],
                    param("horzAlign") ?: "ctr",param("vertAlign") ?: "mid")
            }
        }

        val items=mutableListOf<Item>()
        for((i,entry) in ordered.withIndex()) {
            if(composite) expandComposite(leaf,entry,boxes[i],i,1,items,pointFont(name,"node"),descendantRules)
            else items.add(leafItem(leaf,entry,boxes[i],i,false,inheritedFont=pointFont(name,"node")))
        }
        // A composite card may have separate shape and text slots, but
        // must not silently drop or duplicate the source content.
        if(composite) for(entry in ordered) {
            if(one(entry,"t")!=null && items.count { it.point===entry && it.paintText }!=1)
                fail("composite text mapping is missing or ambiguous")
        }
        return render(items,qs,cs,theme)
    }

    private fun applyFontFit(out: Document,tx: Element,box: Box,nominalPt: Double?,minPt: Double?,
        maxPt: Double?,factor: Double?) {
        val baseDefault=nominalPt ?: 14.0
        val bodyPr=one(tx,"bodyPr",A)
        fun inset(key: String,defaultPt: Double)=attr(bodyPr,key)?.toDoubleOrNull()?.div(12_700.0)?.coerceAtLeast(0.0) ?: defaultPt
        val boxWpt=(box.w/12_700.0).coerceAtLeast(1.0)
        val boxHpt=(box.h/12_700.0).coerceAtLeast(1.0)
        val hMargin=(inset("lIns",7.2)+inset("rIns",7.2)).coerceAtMost(boxWpt*0.7)
        val vMargin=(inset("tIns",3.6)+inset("bIns",3.6)).coerceAtMost(boxHpt*0.7)
        val availW=(boxWpt-hMargin).coerceAtLeast(1.0)
        val availH=(boxHpt-vMargin).coerceAtLeast(1.0)
        val paragraphs=children(tx).filter { it.namespaceURI==A && it.localName=="p" }
        if(paragraphs.isEmpty()) return
        val metrics=paragraphs.map { p ->
            var maxPt=baseDefault
            val segments=mutableListOf(0)
            var foundExplicit=false
            val pPr=one(p,"pPr",A)
            val defSz=attr(one(pPr,"defRPr",A),"sz")?.toDoubleOrNull()?.div(100.0)
            val pDefault=defSz ?: baseDefault
            for(c in children(p)) {
                if(c.namespaceURI!=A) continue
                when(c.localName) {
                    "br" -> segments.add(0)
                    "r","fld" -> {
                        val sz=attr(one(c,"rPr",A),"sz")?.toDoubleOrNull()?.div(100.0) ?: pDefault
                        if(!foundExplicit) { maxPt=sz; foundExplicit=true } else maxPt=maxOf(maxPt,sz)
                        val txt=children(c).filter { it.namespaceURI==A && it.localName=="t" }.sumOf { it.textContent?.length ?: 0 }
                        segments[segments.lastIndex]=segments.last()+txt
                    }
                }
            }
            maxPt to segments
        }
        val maxRunPt=metrics.maxOf { it.first }
        fun fitsAt(scale: Double): Boolean {
            var totalH=0.0
            for((pt,segs) in metrics) {
                val eff=pt*scale
                val cpl=maxOf(1,kotlin.math.floor(availW/maxOf(1.0,eff*0.58)).toInt())
                for(len in segs) {
                    val lines=if(len<=0) 1 else maxOf(1,(len+cpl-1)/cpl)
                    totalH+=lines*eff*1.25
                }
            }
            return totalH<=availH+1e-6
        }
        val (minScale,maxScale)=fontScaleLimits(maxRunPt,minPt,maxPt,factor)
        val scale=if(fitsAt(maxScale) || minScale==maxScale) maxScale else {
            if(!fitsAt(minScale)) minScale else {
                var lo=minScale; var hi=maxScale
                repeat(24) {
                    val mid=(lo+hi)*0.5
                    if(fitsAt(mid)) lo=mid else hi=mid
                }
                lo
            }
        }
        if(nominalPt==null && scale>=0.999) return
        for(p in paragraphs) {
            val pPr=one(p,"pPr",A)
            val defRPr=one(pPr,"defRPr",A)
            if(defRPr!=null) {
                val base=attr(defRPr,"sz")?.toDoubleOrNull()?.div(100.0) ?: baseDefault
                defRPr.setAttribute("sz",((base*scale)*100.0).roundToLong().coerceAtLeast(100).toString())
            }
            val pDefault=attr(defRPr,"sz")?.toDoubleOrNull()?.div(100.0)?.div(scale) ?: baseDefault
            for(c in children(p)) {
                if(c.namespaceURI!=A) continue
                if(c.localName=="r" || c.localName=="fld") {
                    val existing=one(c,"rPr",A)
                    val rPr=existing ?: out.createElementNS(A,"a:rPr").also { created ->
                        c.insertBefore(created,c.firstChild)
                    }
                    val base=attr(existing,"sz")?.toDoubleOrNull()?.div(100.0) ?: pDefault
                    rPr.setAttribute("sz",((base*scale)*100.0).roundToLong().coerceAtLeast(100).toString())
                } else if(c.localName=="endParaRPr") {
                    val base=attr(c,"sz")?.toDoubleOrNull()?.div(100.0) ?: pDefault
                    c.setAttribute("sz",((base*scale)*100.0).roundToLong().coerceAtLeast(100).toString())
                }
            }
        }
    }

    private fun interpolateCycleColor(out: Document,palette: List<Element>,colorIndex: Int,
        totalCount: Int,theme: (String)->Int?): Element {
        if(palette.size==1 || totalCount<=1) return out.importNode(palette.first(),true) as Element
        // PowerPoint meth="cycle" reflects 2*i/N into [0,1] (triangle wave)
        // and interpolates unwrapped OOXML HSL across palette segments.
        val step=2.0*colorIndex/totalCount
        val u=(if(step>1.0) 2.0-step else step).coerceIn(0.0,1.0)
        val pos=u*(palette.size-1)
        val idx=pos.toInt().coerceIn(0,palette.size-2)
        val frac=(pos-idx).coerceIn(0.0,1.0)
        if(frac<=1e-6) return out.importNode(palette[idx],true) as Element
        if(frac>=1.0-1e-6) return out.importNode(palette[idx+1],true) as Element
        val c0=runCatching { PptxTableStyle.colorNode(palette[idx],theme) }.getOrNull()
        val c1=runCatching { PptxTableStyle.colorNode(palette[idx+1],theme) }.getOrNull()
        if(c0==null || c1==null) return out.importNode(palette[colorIndex%palette.size],true) as Element
        fun toHsl(argb: Int): Triple<Double,Double,Double> {
            val r=((argb ushr 16) and 255)/255.0
            val g=((argb ushr 8) and 255)/255.0
            val b=(argb and 255)/255.0
            val mx=maxOf(r,g,b); val mn=minOf(r,g,b)
            val d=mx-mn; val l=(mx+mn)/2.0
            val s=if(d==0.0) 0.0 else d/(1.0-kotlin.math.abs(2.0*l-1.0))
            val h=if(d==0.0) 0.0 else when(mx) {
                r -> ((g-b)/d+6.0)%6.0
                g -> (b-r)/d+2.0
                else -> (r-g)/d+4.0
            }*60.0
            return Triple(h,s,l)
        }
        val (h0,s0,l0)=toHsl(c0)
        val (h1,s1,l1)=toHsl(c1)
        val rgb=DrawingMlColorMath.fromHsl(h0+frac*(h1-h0),(s0+frac*(s1-s0)).coerceIn(0.0,1.0),
            (l0+frac*(l1-l0)).coerceIn(0.0,1.0))
        val rr=(rgb[0]*255.0).roundToLong().toInt().coerceIn(0,255)
        val gg=(rgb[1]*255.0).roundToLong().toInt().coerceIn(0,255)
        val bb=(rgb[2]*255.0).roundToLong().toInt().coerceIn(0,255)
        val hex=String.format(java.util.Locale.ROOT,"%02X%02X%02X",rr,gg,bb)
        val node=out.createElementNS(A,"a:srgbClr").apply { setAttribute("val",hex) }
        val a0=(c0 ushr 24) and 255
        val a1=(c1 ushr 24) and 255
        val aOut=kotlin.math.round(a0+frac*(a1-a0)).toInt().coerceIn(0,255)
        if(aOut<255) {
            node.appendChild(out.createElementNS(A,"a:alpha").apply {
                setAttribute("val",kotlin.math.round(aOut/255.0*100000.0).toInt().toString())
            })
        }
        return node
    }

    private fun render(items: List<Item>,qs: Element,cs: Element,theme: (String)->Int? = { null }): Document {
        require(items.size in 1..1024)
        val cycleCountByLabel=items.groupBy { it.label }.mapValues { (_,group) ->
            (group.maxOfOrNull { it.colorIndex } ?: 0)+1
        }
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
                    val chosen=if(palette.size==1) out.importNode(palette.single(),true)
                        else if(attr(list,"meth")=="cycle") interpolateCycleColor(
                            out,palette,item.colorIndex,cycleCountByLabel[item.label] ?: 1,theme)
                        else fail("unsupported varying color list")
                    if(chosen.namespaceURI!=A) fail("foreign SmartArt color")
                    for(old in children(copy)) copy.removeChild(old)
                    copy.appendChild(chosen)
                }
                destStyle.appendChild(copy)
            }
            val body=if(item.paintText) one(point,"t") else null
            if(body!=null) {
                val tx=add(sp,DSP,"txBody")
                val srcBodyPr=one(body,"bodyPr",A)
                if(srcBodyPr==null) {
                    add(tx,A,"bodyPr").apply { setAttribute("anchor","ctr") }
                }
                for(c in children(body)) {
                    if(c.namespaceURI!=A || c.localName !in setOf("bodyPr","lstStyle","p")) fail("unsupported point text")
                    val imported=out.importNode(c,true) as Element
                    if(c.localName=="bodyPr" && attr(imported,"anchor")==null) {
                        imported.setAttribute("anchor","ctr")
                    } else if(c.localName=="p") {
                        val pPr=one(imported,"pPr",A) ?: out.createElementNS(A,"a:pPr").also {
                            imported.insertBefore(it,imported.firstChild)
                        }
                        if(attr(pPr,"algn")==null) pPr.setAttribute("algn","ctr")
                    }
                    tx.appendChild(imported)
                }
                if(item.nominalFontPt!=null || item.minFontPt!=null || item.maxFontPt!=null || item.fontFactor!=null) {
                    applyFontFit(out,tx,box,item.nominalFontPt,item.minFontPt,item.maxFontPt,item.fontFactor)
                }
            }
        }
        return out
    }
}
