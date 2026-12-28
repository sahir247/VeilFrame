package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapShader
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import org.w3c.dom.Node
import java.io.IOException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Saved linear gradient fills and simple rectangular backdrop shadows.
 * Unsupported path/tile/effect combinations are never silently replaced. */
internal object PptxTablePaint {
    sealed class Fill {
        abstract val opaque: Boolean
        /** A single opacity can be applied to the shadow mask without
         * inventing a spatially varying alpha distribution. */
        val uniformAlpha: Int? get()=when(this) {
            is Solid -> color ushr 24
            is Pattern -> (foreground ushr 24).takeIf { it==(background ushr 24) }
            is Linear -> stops.map { it.color ushr 24 }.distinct().singleOrNull()
            is PathGradient -> stops.map { it.color ushr 24 }.distinct().singleOrNull()
        }
        data class Pattern(val preset: String,val foreground: Int,val background: Int,val scale: Float): Fill() {
            override val opaque get()=(foreground ushr 24)==255 && (background ushr 24)==255
        }
        data class Solid(val color: Int): Fill() {
            override val opaque get()=(color ushr 24)==255
        }
        data class Linear(val stops: List<Stop>,val angle: Int,val scaled: Boolean,val tile: Tile=Tile(),val rotates: Boolean=true): Fill() {
            override val opaque get()=stops.all { (it.color ushr 24)==255 }
        }
        data class PathGradient(val stops: List<Stop>,val kind: String,val focus: Focus,val tile: Tile=Tile(),val rotates: Boolean=true): Fill() {
            override val opaque get()=stops.all { (it.color ushr 24)==255 }
        }
    }
    data class Stop(val fraction: Float,val color: Int)
    data class Focus(val left: Float,val top: Float,val right: Float,val bottom: Float)
    data class Tile(val left: Float=0f,val top: Float=0f,val right: Float=0f,val bottom: Float=0f) {
        val isDefault get()=left==0f && top==0f && right==0f && bottom==0f
        val width get()=1f-left-right
        val height get()=1f-top-bottom
    }
    data class PixelStage(val kind: String,val value: Int=0,val second: Int=0,val useAlpha: Boolean=false)
    data class ReflectionFade(val start: Float,val end: Float,val startAlpha: Float,val endAlpha: Float,val angle: Int)
    data class RgbaBlur(val radius: Float,val grow: Boolean,val softEdge: Boolean=false)
    data class Shadow(val radius: Float,val dx: Float,val dy: Float,val color: Int,
        val sx: Float=1f,val sy: Float=1f,val kx: Float=0f,val ky: Float=0f,
        val alignment: String="b",val rotates: Boolean=true,val inner: Boolean=false,
        val priorBlurRadii: List<Float> = emptyList(),
        val inputs: List<Shadow> = emptyList(),val blendMode: String?=null,
        val pixelStage: PixelStage?=null,val sourceFill: Boolean=false,val innerStage: Boolean=false,
        val rgbaBlur: RgbaBlur?=null,val reflection: ReflectionFade?=null,val sourceKind: String="fill")
    private fun one(n: Node?,name: String)=PptxTableStyle.one(n,name)
    private fun attr(n: Node?,name: String)=PptxTableStyle.attr(n,name)
    private fun children(n: Node?)=n?.let(PptxTableStyle::children).orEmpty()
    private fun flag(raw: String?,default: Boolean): Boolean=when(raw) {
        null -> default
        "1","true" -> true
        "0","false" -> false
        else -> throw IOException("Invalid table paint flag")
    }
    private fun percentage(raw: String?): Double {
        val result=raw?.let { if(it.endsWith("%")) it.dropLast(1).toDoubleOrNull()?.div(100)
            else it.toLongOrNull()?.toDouble()?.div(100000) }
        require(result!=null && result.isFinite())
        return result
    }
    private fun angle(raw: String?): Int {
        val result=raw?.toIntOrNull() ?: if(raw==null) 0 else throw IOException("Invalid gradient angle")
        require(result in 0..21600000)
        return result
    }
    fun parse(n: Node,theme: (String)->Int?,placeholder: Int?=null,scale: Float=1f): Fill? =
        parseFillChain(listOf(PptxTableStyle.Fill(n,placeholder)),theme,scale)

    internal fun parseFillChain(layers: List<PptxTableStyle.Fill>,theme: (String)->Int?,scale: Float): Fill? {
        val first=layers.firstOrNull() ?: return null
        val same=layers.takeWhile { it.node.localName==first.node.localName }
        return when(first.node.localName) {
            "noFill" -> null
            "gradFill" -> parseGradientChain(same,theme)
            "pattFill" -> patternChain(same,theme,scale)
            "solidFill" -> {
                val source=same.firstOrNull { children(it.node).isNotEmpty() }
                    ?: throw IOException("Missing solid fill color")
                PptxTableStyle.solid(source.node,theme,source.placeholder)?.let { Fill.Solid(it) }
            }
            else -> throw IOException("Unsupported DrawingML fill: "+first.node.localName)
        }
    }

    /** Preserve both authored colors and a repeating two-color mask.
     * Reference GDI+ samples cover the schema presets; Office export scale and phase remain unverified. */
    internal fun patternChain(layers: List<PptxTableStyle.Fill>,theme: (String)->Int?,scale: Float): Fill.Pattern {
        require(layers.isNotEmpty() && layers.size<=16 && layers.all { it.node.localName=="pattFill" } &&
            scale.isFinite() && scale in 0.01f..128f)
        val preset=layers.firstNotNullOfOrNull { attr(it.node,"prst") } ?: "pct5"
        // Validate before a shader is ever allocated.
        patternMask(preset)
        fun color(name: String,default: Int): Int {
            val source=layers.firstOrNull { one(it.node,name)!=null } ?: return default
            val child=children(one(source.node,name)).singleOrNull() ?: throw IOException("Invalid pattern color")
            return PptxTableStyle.colorNode(child,theme,source.placeholder)
        }
        return Fill.Pattern(preset,color("fgClr",0xff000000.toInt()),color("bgClr",0xffffffff.toInt()),scale)
    }

    internal fun patternMask(preset: String): BooleanArray =
        DrawingMlHatchSamples.coverage(preset).let { values -> BooleanArray(values.size) { values[it]>=128 } }

    internal fun patternPixel(foreground: Int,background: Int,coverage: Int): Int {
        require(coverage in 0..255)
        val fa=(foreground ushr 24)*coverage
        val ba=(background ushr 24)*(255-coverage)
        val sum=fa+ba
        if(sum==0) return 0
        fun channel(shift: Int)=(((foreground ushr shift and 255)*fa+
            (background ushr shift and 255)*ba+sum/2)/sum).coerceIn(0,255)
        return (((sum+127)/255) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun withPattern(bounds: RectF,fill: Fill.Pattern,shade: String,block: (Shader?)->Unit) {
        val mask=DrawingMlHatchSamples.coverage(fill.preset)
        val fg=PptxCustomGeometry.shadeColor(fill.foreground,shade)
        val bg=PptxCustomGeometry.shadeColor(fill.background,shade)
        val bitmap=Bitmap.createBitmap(IntArray(mask.size) { patternPixel(fg,bg,mask[it]) },8,8,Bitmap.Config.ARGB_8888)
        try {
            val shader=BitmapShader(bitmap,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT)
            shader.setLocalMatrix(Matrix().apply {
                setScale(fill.scale,fill.scale)
                postTranslate(bounds.left,bounds.top)
            })
            block(shader)
        } finally { bitmap.recycle() }
    }

    /** Merge omitted gradient properties, never mix stop lists or shade types.
     * The stop list's own style-reference color supplies phClr. */
    internal fun parseGradientChain(layers: List<PptxTableStyle.Fill>,theme: (String)->Int?): Fill {
        require(layers.isNotEmpty() && layers.size<=16 && layers.all { it.node.localName=="gradFill" })
        val nodes=layers.map { it.node }
        require(nodes.all { node -> children(node).all { it.localName in setOf("gsLst","lin","path","tileRect") } })
        fun inheritedAttr(key: String)=nodes.firstNotNullOfOrNull { attr(it,key) }
        require(inheritedAttr("flip") in setOf(null,"none","x","y","xy")) { "Invalid gradient flip mode" }
        // MS-OI29500 2.1.1297: Office ignores the authored flip and mirrors both axes.
        val rotates=flag(inheritedAttr("rotWithShape"),true)
        val tileNode=nodes.firstNotNullOfOrNull { one(it,"tileRect") }
        fun tileInset(key: String): Float {
            val value=attr(tileNode,key)?.let(::percentage) ?: 0.0
            require(value in -4.0..1.0) { "Gradient tile inset exceeds budget" }
            return value.toFloat()
        }
        val tile=Tile(tileInset("l"),tileInset("t"),tileInset("r"),tileInset("b"))
        require(tile.width in 0.015625f..9f && tile.height in 0.015625f..9f) { "Invalid or excessively small gradient tile" }
        val shades=nodes.mapNotNull { node ->
            val lin=one(node,"lin");val path=one(node,"path")
            require(lin==null || path==null) { "Ambiguous gradient geometry" }
            lin ?: path
        }
        val first=shades.firstOrNull() ?: throw IOException("Missing gradient geometry")
        val same=shades.takeWhile { it.localName==first.localName }
        fun shadeAttr(key: String)=same.firstNotNullOfOrNull { attr(it,key) }
        val stopLayer=layers.firstOrNull { one(it.node,"gsLst")!=null }
            ?: throw IOException("Missing gradient stop list")
        val stops=children(one(stopLayer.node,"gsLst")).map { stop ->
            require(stop.localName=="gs")
            val pos=percentage(attr(stop,"pos"))
            require(pos in 0.0..1.0)
            val color=children(stop).singleOrNull() ?: throw IOException("Missing gradient stop color")
            Stop(pos.toFloat(),PptxTableStyle.colorNode(color,theme,stopLayer.placeholder))
        }
        require(stops.size in 2..64 && stops.zipWithNext().all { (a,b)->a.fraction<b.fraction })
        if(first.localName=="lin") return Fill.Linear(stops,angle(shadeAttr("ang")),flag(shadeAttr("scaled"),true),tile,rotates)
        val kind=shadeAttr("path") ?: throw IOException("Missing path gradient type")
        require(kind in setOf("rect","shape","circle")) { "Unsupported path gradient" }
        val focus=same.firstNotNullOfOrNull { one(it,"fillToRect") }
        if(same.any { children(it).any { child -> child.localName!="fillToRect" } })
            throw IOException("Unknown path gradient property")
        fun inset(key: String): Float {
            val v=attr(focus,key)?.let(::percentage) ?: 0.0
            require(v in 0.0..1.0) { "Unsupported path gradient outset" }
            return v.toFloat()
        }
        val box=Focus(inset("l"),inset("t"),1f-inset("r"),1f-inset("b"))
        require(box.left<=box.right && box.top<=box.bottom) { "Inverted gradient focus rectangle" }
         return Fill.PathGradient(stops,kind,box,tile,rotates)
    }

    // The projection of the rectangle onto the gradient direction defines
    // the end stops; scaled vectors obey the DrawingML width/height rule.
    internal fun endpoints(x: Float,y: Float,w: Float,h: Float,angle: Int,scaled: Boolean): FloatArray {
        require(w.isFinite() && h.isFinite() && w>0f && h>0f)
        val radians=angle/60000.0*Math.PI/180
        val vx=cos(radians)*(if(scaled) w else 1f)
        val vy=sin(radians)*(if(scaled) h else 1f)
        val length=kotlin.math.hypot(vx,vy)
        val dx=vx/length;val dy=vy/length
        val span=(abs(dx)*w+abs(dy)*h)/2
        val cx=x+w/2;val cy=y+h/2
        return floatArrayOf((cx-dx*span).toFloat(),(cy-dy*span).toFloat(),
            (cx+dx*span).toFloat(),(cy+dy*span).toFloat())
    }

    // Analytical normalized truncated-Gaussian bell CDF over [0, 1] with sigma = 0.25:
    // S(t) = 0.5 * (1 + erf(sqrt(8) * (t - 0.5)) / erf(sqrt(8) * 0.5)).
    // Computed cleanly via Abramowitz & Stegun 7.1.26 erf approximation (< 1.5e-7 error).
    private val SIGMA_BELL_INV_SQRT2_SIGMA = sqrt(8.0)
    private val SIGMA_BELL_HALF_DENOM = analyticalErf(SIGMA_BELL_INV_SQRT2_SIGMA * 0.5)

    private fun analyticalErf(x: Double): Double {
        val sign = if (x < 0.0) -1.0 else 1.0
        val ax = abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t
        return sign * (1.0 - poly * exp(-ax * ax))
    }

    private fun gdipSigmaBell(t: Double): Double {
        val u = t.coerceIn(0.0, 1.0) - 0.5
        return (0.5 * (1.0 + analyticalErf(SIGMA_BELL_INV_SQRT2_SIGMA * u) / SIGMA_BELL_HALF_DENOM))
            .coerceIn(0.0, 1.0)
    }

    /** MS PowerPoint renders 2-stop DrawingML gradients through GDI+ SigmaBell(1.0) + Gamma(2.2),
     * while 3+ stop gradients remain piecewise-linear in sRGB. */
    internal fun effectiveRenderStops(stops: List<Stop>, samples: Int = 64): List<Stop> {
        if (stops.size != 2 || stops[0].fraction != 0f || stops[1].fraction != 1f) return stops
        val c0 = stops[0].color
        val c1 = stops[1].color
        val a0 = (c0 ushr 24) / 255.0
        val a1 = (c1 ushr 24) / 255.0
        val r0 = Math.pow(((c0 ushr 16) and 255) / 255.0, 2.2)
        val g0 = Math.pow(((c0 ushr 8) and 255) / 255.0, 2.2)
        val b0 = Math.pow((c0 and 255) / 255.0, 2.2)
        val r1 = Math.pow(((c1 ushr 16) and 255) / 255.0, 2.2)
        val g1 = Math.pow(((c1 ushr 8) and 255) / 255.0, 2.2)
        val b1 = Math.pow((c1 and 255) / 255.0, 2.2)
        return (0..samples).map { i ->
            val t = i.toDouble() / samples
            val w = gdipSigmaBell(t)
            val a = kotlin.math.round((a0 * (1.0 - t) + a1 * t) * 255.0).toInt().coerceIn(0, 255)
            val r = kotlin.math.round(Math.pow((r0 * (1.0 - w) + r1 * w).coerceIn(0.0, 1.0), 1.0 / 2.2) * 255.0).toInt().coerceIn(0, 255)
            val g = kotlin.math.round(Math.pow((g0 * (1.0 - w) + g1 * w).coerceIn(0.0, 1.0), 1.0 / 2.2) * 255.0).toInt().coerceIn(0, 255)
            val b = kotlin.math.round(Math.pow((b0 * (1.0 - w) + b1 * w).coerceIn(0.0, 1.0), 1.0 / 2.2) * 255.0).toInt().coerceIn(0, 255)
            Stop(t.toFloat(), (a shl 24) or (r shl 16) or (g shl 8) or b)
        }
    }

    fun linearShader(bounds: RectF,fill: Fill.Linear,shade: String="norm"): Shader {
        val e=endpoints(bounds.left,bounds.top,bounds.width(),bounds.height(),fill.angle,fill.scaled)
        val renderStops=effectiveRenderStops(fill.stops)
        return LinearGradient(e[0],e[1],e[2],e[3],
            renderStops.map { PptxCustomGeometry.shadeColor(it.color,shade) }.toIntArray(),
            renderStops.map { it.fraction }.toFloatArray(),Shader.TileMode.CLAMP)
    }

    private sealed interface EffectPlan {
        data class Leaf(val node: Node): EffectPlan
        data class Container(val sequential: Boolean,val parts: List<EffectPlan>): EffectPlan
        data class Blend(val mode: String,val content: EffectPlan): EffectPlan
    }

    /** Resolve references before execution. Preserve branch structure and
     * refuse cyclic or oversized expansions. */
    private fun effectPlan(container: Node): EffectPlan {
        val named=linkedMapOf<String,Node>()
        val active=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node,Boolean>())
        var indexed=0
        fun index(node: Node,depth: Int) {
            require(depth<=8 && ++indexed<=64) { "DrawingML effect graph budget exceeded" }
            attr(node,"name")?.let { name ->
                require(name.isNotBlank() && name.length<=128 && name !in setOf("fill","line","fillLine","children") &&
                    named.put(name,node)==null) { "Invalid or duplicate effect container name" }
            }
            for(part in children(node)) when(part.localName) {
                "cont","effectDag" -> index(part,depth+1)
                "blend" -> {
                    val child=children(part).singleOrNull()
                        ?: throw IOException("Invalid blend container")
                    require(child.localName=="cont")
                    index(child,depth+1)
                }
            }
        }
        index(container,0)
        var visited=0
        fun visit(node: Node,depth: Int): EffectPlan {
            require(depth<=16 && ++visited<=64) { "DrawingML effect graph budget exceeded" }
            if(!active.add(node)) throw IOException("Cyclic DrawingML effect graph")
            try {
                return when(node.localName) {
                    "effectLst","cont","effectDag" -> {
                        val type=attr(node,"type") ?: "sib"
                        if(type !in setOf("sib","tree")) throw IOException("Invalid DrawingML effect container type")
                        EffectPlan.Container(type=="tree",children(node).map { visit(it,depth+1) })
                    }
                    "effect" -> {
                        require(children(node).isEmpty())
                        val ref=attr(node,"ref") ?: throw IOException("Missing effect reference")
                        if(ref in setOf("fill","line","fillLine")) EffectPlan.Leaf(node)
                        else {
                            val target=named[ref] ?: throw IOException("Unsupported or unresolved effect reference: "+ref)
                            visit(target,depth+1)
                        }
                    }
                    "blend" -> {
                        val mode=attr(node,"blend") ?: throw IOException("Missing effect blend mode")
                        require(mode in setOf("over","mult","screen","darken","lighten"))
                        val child=children(node).singleOrNull() ?: throw IOException("Missing blend content")
                        require(child.localName=="cont")
                        EffectPlan.Blend(mode,visit(child,depth+1))
                    }
                    "outerShdw","innerShdw","glow","alphaModFix","alphaCeiling","alphaFloor",
                    "alphaBiLevel","clrRepl","blur","softEdge","grayscl","biLevel","duotone","lum","reflection","clrChange" -> EffectPlan.Leaf(node)
                    else -> throw IOException("Unsupported effect graph node: "+node.localName)
                }
            } finally { active.remove(node) }
        }
        return visit(container,0)
    }

    internal fun independentEffects(container: Node): List<Node> {
        fun flatten(plan: EffectPlan): List<Node> = when(plan) {
            is EffectPlan.Leaf -> {
                if(plan.node.localName !in setOf("outerShdw","innerShdw","glow"))
                    throw IOException("Dependent effect tree is unsupported by independent renderer")
                listOf(plan.node)
            }
            is EffectPlan.Blend -> throw IOException("Blend requires composite effect renderer")
            is EffectPlan.Container -> {
                if(plan.sequential && plan.parts.size>1) throw IOException("Dependent effect tree is unsupported by independent renderer")
                plan.parts.flatMap(::flatten).also { require(it.size<=8) }
            }
        }
        return flatten(effectPlan(container))
    }

    fun shadow(background: Node?,lookup: (Int)->Node?,theme: (String)->Int?,scale: Float): Shadow? {
        val effects=shadows(background,lookup,theme,scale)
        if(effects.size>1) throw IOException("Multiple effects require list rendering")
        return effects.singleOrNull()
    }

    fun shadows(background: Node?,lookup: (Int)->Node?,theme: (String)->Int?,scale: Float,
        allowFaceReplacement: Boolean=false,allowStrokeSource: Boolean=false): List<Shadow> {
        val ref=one(background,"effectRef")
        val list=one(background,"effectLst")
        val dag=one(background,"effectDag")
        require(list==null || dag==null) { "Ambiguous DrawingML effect container" }
        val local=list ?: dag
        require(ref==null || local==null)
        val index=ref?.let { attr(it,"idx")?.toIntOrNull() ?: throw IOException("Invalid table effect index") }
        require(index==null || index in 0..9999)
        val selected=if(index!=null && index!=0) lookup(index) ?: throw IOException("Missing table effect style") else null
        val container=local ?: one(selected,"effectLst") ?: one(selected,"effectDag") ?: return emptyList()
        val ph=ref?.let { children(it).singleOrNull() }?.let { PptxTableStyle.colorNode(it,theme) }
        fun parseEffect(sh: Node): Shadow =
            if(sh.localName=="glow") {
                val emu=attr(sh,"rad")?.let { it.toLongOrNull() ?: throw IOException("Invalid glow radius") } ?: 0L
                require(emu in 0..1270000)
                val radius=(emu/12700f*scale).also { require(it.isFinite() && it in 0f..128f) }
                val color=PptxTableStyle.colorNode(children(sh).singleOrNull()
                    ?: throw IOException("Missing glow color"),theme,ph)
                Shadow(radius,0f,0f,color)
            } else if(sh.localName=="innerShdw") {
                parseOuterShadow(sh,theme,ph,scale).copy(inner=true)
            } else if(sh.localName=="outerShdw") parseOuterShadow(sh,theme,ph,scale)
            else throw IOException("Unsupported standalone effect: "+sh.localName)

        fun source(kind: String="fill"): Shadow {
            require(kind=="fill" || (allowStrokeSource && kind in setOf("line","fillLine"))) { "Unavailable effect source: "+kind }
            return Shadow(0f,0f,0f,0xff000000.toInt(),sourceFill=true,sourceKind=kind)
        }
        fun implicitSource()=source(if(allowStrokeSource) "fillLine" else "fill")
        fun localOuter(sh: Shadow)=!sh.inner
        fun translates(sh: Shadow)=localOuter(sh) && !sh.sourceFill && !sh.innerStage && sh.pixelStage==null &&
            sh.blendMode==null && sh.rgbaBlur==null && sh.reflection==null && sh.rotates && sh.sx==1f && sh.sy==1f && sh.kx==0f && sh.ky==0f
        fun pixel(parts: List<Shadow>,stage: PixelStage): Shadow {
            require(parts.size in 1..8 && parts.all { localOuter(it) })
            return Shadow(0f,0f,0f,0xff000000.toInt(),inputs=parts,pixelStage=stage)
        }
        fun attenuate(sh: Shadow,amount: Double): Shadow {
            if(sh.sourceFill || sh.innerStage || sh.pixelStage!=null || sh.blendMode!=null || sh.rgbaBlur!=null || sh.reflection!=null)
                return pixel(listOf(sh),PixelStage("alphaModFix",kotlin.math.round(amount*100000).toInt()))
            val alpha=kotlin.math.round((sh.color ushr 24)*amount).toInt().coerceIn(0,255)
            return sh.copy(color=(sh.color and 0x00ffffff) or (alpha shl 24))
        }
        fun combine(previous: Shadow,next: Shadow): Shadow {
            if(!localOuter(previous) || !localOuter(next))
                throw IOException("Unsupported dependent shadow coordinate space")
            if(previous.inputs.isNotEmpty() || !translates(previous) || !translates(next))
                return next.copy(inputs=listOf(previous))
            val dx=previous.dx+next.dx;val dy=previous.dy+next.dy
            require(dx.isFinite() && dy.isFinite() && abs(dx)<=256f && abs(dy)<=256f)
            val prior=previous.priorBlurRadii+listOfNotNull(previous.radius.takeIf { it>0f })
            require(prior.size<=7 && prior.sum()+next.radius<=256f)
            return attenuate(next,(previous.color ushr 24)/255.0).copy(dx=dx,dy=dy,priorBlurRadii=prior)
        }
        fun execute(plan: EffectPlan,input: List<Shadow>?): List<Shadow> = when(plan) {
            is EffectPlan.Leaf -> {
                val node=plan.node
                if(node.localName=="effect") {
                    require(children(node).isEmpty())
                    listOf(source(attr(node,"ref") ?: throw IOException("Missing effect source")))
                } else if(node.localName=="reflection") {
                    val source=input ?: listOf(implicitSource())
                    require(source.isNotEmpty() && source.all { localOuter(it) })
                    listOf(parseReflection(node,scale).copy(inputs=source))
                } else if(node.localName=="blur" || node.localName=="softEdge") {
                    require(children(node).isEmpty())
                    val soft=node.localName=="softEdge"
                    // effectLst is an implicit source pipeline. Only opt-in renderers
                    // can replace the fill, and only a terminal replacement is admitted.
                    val source=input ?: if(allowFaceReplacement && container.localName=="effectLst")
                        listOf(implicitSource())
                        else throw IOException("Raster effect requires preceding rendered effect output")
                    require(source.isNotEmpty() && source.all { localOuter(it) })
                    val raw=attr(node,"rad")
                    val emu=if(raw!=null) raw.toLongOrNull() ?: throw IOException("Invalid raster effect radius")
                        else if(soft) throw IOException("Missing soft-edge radius") else 0L
                    require(emu in 0..1270000)
                    val radius=(emu/12700f*scale).also { require(it.isFinite() && it in 0f..128f) }
                    require(!soft || attr(node,"grow")==null)
                    listOf(Shadow(0f,0f,0f,0xff000000.toInt(),inputs=source,
                        rgbaBlur=RgbaBlur(radius,if(soft) false else flag(attr(node,"grow"),true),soft)))
                } else if(node.localName in setOf("duotone","lum","clrChange")) {
                    if(input.isNullOrEmpty()) throw IOException("Color effect requires preceding output")
                    val stage=if(node.localName=="clrChange") {
                        val from=one(node,"clrFrom") ?: throw IOException("Missing source color")
                        val to=one(node,"clrTo") ?: throw IOException("Missing target color")
                        require(children(node).size==2)
                        PixelStage("clrChange",PptxTableStyle.colorNode(children(from).single(),theme,ph),
                            PptxTableStyle.colorNode(children(to).single(),theme,ph),flag(attr(node,"useA"),true))
                    } else if(node.localName=="duotone") {
                        val colors=children(node)
                        require(colors.size==2)
                        val dark=PptxTableStyle.colorNode(colors[0],theme,ph)
                        val light=PptxTableStyle.colorNode(colors[1],theme,ph)
                        PixelStage("duotone",dark,light)
                    } else {
                        require(children(node).isEmpty())
                        fun fixed(key: String): Int {
                            val fraction=attr(node,key)?.let(::percentage) ?: 0.0
                            require(fraction in -1.0..1.0)
                            return kotlin.math.round(fraction*100000).toInt()
                        }
                        PixelStage("lum",fixed("bright"),fixed("contrast"))
                    }
                    listOf(pixel(input,stage))
                } else if(node.localName in setOf("alphaCeiling","alphaFloor","alphaBiLevel","clrRepl","grayscl","biLevel")) {
                    if(input.isNullOrEmpty()) throw IOException("Pixel effect requires preceding output")
                    val value=when(node.localName) {
                        "alphaBiLevel" -> {
                            require(children(node).isEmpty())
                            val threshold=percentage(attr(node,"thresh"))
                            require(threshold>0.0 && threshold<=1.0)
                            kotlin.math.round(threshold*100000).toInt()
                        }
                        "biLevel" -> {
                            require(children(node).isEmpty())
                            val threshold=percentage(attr(node,"thresh"))
                            require(threshold in 0.0..1.0)
                            kotlin.math.round(threshold*100000).toInt()
                        }
                        "clrRepl" -> PptxTableStyle.colorNode(children(node).singleOrNull()
                            ?: throw IOException("Missing replacement color"),theme,ph)
                        else -> { require(children(node).isEmpty());0 }
                    }
                    listOf(pixel(input,PixelStage(node.localName,value)))
                } else if(node.localName=="alphaModFix") {
                    require(children(node).isEmpty())
                    val amount=attr(node,"amt")?.let(::percentage) ?: 1.0
                    if(amount !in 0.0..1.0 || input.isNullOrEmpty() || input.any { !localOuter(it) })
                        throw IOException("Unsupported dependent alpha multiplier or source")
                    listOf(if(input.size==1) attenuate(input.single(),amount)
                        else pixel(input,PixelStage("alphaModFix",kotlin.math.round(amount*100000).toInt())))
                } else {
                    val next=parseEffect(node)
                    if(input==null) {
                        if(allowStrokeSource && !next.inner) listOf(next.copy(inputs=listOf(implicitSource()))) else listOf(next)
                    } else {
                        if(input.isEmpty() || input.any { !localOuter(it) })
                            throw IOException("Unsupported dependent effect source")
                        if(node.localName=="innerShdw") {
                            require(next.rotates && next.sx==1f && next.sy==1f && next.kx==0f && next.ky==0f)
                            listOf(next.copy(inner=false,innerStage=true,inputs=input))
                        } else {
                            if(node.localName !in setOf("outerShdw","glow") || !localOuter(next))
                                throw IOException("Unsupported dependent effect stage")
                            // Glow consumes the preceding rendered alpha and returns only its halo.
                            // Keep it as an explicit stage rather than collapsing the previous mask.
                            listOf(if(node.localName=="outerShdw" && input.size==1) combine(input.single(),next)
                                else next.copy(inputs=input))
                        }
                    }
                }
            }
            is EffectPlan.Blend -> {
                val parts=execute(plan.content,input)
                if(parts.size !in 2..8 || parts.any { !localOuter(it) })
                    throw IOException("Unsupported effect blend inputs")
                listOf(Shadow(0f,0f,0f,0xff000000.toInt(),inputs=parts,blendMode=plan.mode))
            }
            is EffectPlan.Container -> if(plan.sequential) {
                var current=input
                for(part in plan.parts) {
                    current=execute(part,current)
                    if(current.isEmpty()) throw IOException("Empty dependent effect stage")
                }
                current ?: emptyList()
            } else plan.parts.flatMap { execute(it,input) }.also { require(it.size<=8) }
        }
        val rawResult=execute(effectPlan(container),null)
        // effectLst permits a unique blur and soft edge as well as inner/outer
        // effects. Assemble a single fill replacement with the inward effects
        // before raster feathering; independent halos remain behind it.
        val result=if(container.localName=="effectLst" && rawResult.any(::replacesFace)) {
            val replacement=rawResult.filter(::replacesFace)
            require(replacement.all { it.rgbaBlur!=null } &&
                replacement.map { it.rgbaBlur!!.softEdge }.distinct().size==replacement.size)
            var face=implicitSource()
            for(inner in rawResult.filter { it.inner }) {
                require(inner.rotates && inner.sx==1f && inner.sy==1f && inner.kx==0f && inner.ky==0f)
                face=inner.copy(inner=false,innerStage=true,inputs=listOf(face))
            }
            for(effect in replacement.sortedBy { it.rgbaBlur!!.softEdge })
                face=effect.copy(inputs=listOf(face))
            rawResult.filter { !it.inner && !replacesFace(it) }+face
        } else rawResult
        val replacements=result.count(::replacesFace)
        if(replacements>0 && (!allowFaceReplacement || replacements!=1 ||
                result.lastOrNull()?.let(::replacesFace)!=true || result.any { it.inner }))
            throw IOException("Unsupported final source-inclusive effect ordering")
        var count=0
        fun check(sh: Shadow,depth: Int) {
            require(depth<=4 && ++count<=16) { "Dependent mask graph budget exceeded" }
            for(input in sh.inputs) check(input,depth+1)
        }
        result.forEach { check(it,0) }
        return result
    }

    /** A terminal graph containing actual source paint must replace,
     * not overlay, the original fill. A shadow consuming that paint is
     * not a replacement because its output is only the tinted mask. */
    private fun retainsPaint(sh: Shadow)=sh.blendMode!=null || sh.pixelStage!=null || sh.innerStage || sh.rgbaBlur!=null
    internal fun replacesFace(sh: Shadow): Boolean=sh.sourceFill || (retainsPaint(sh) && sh.inputs.any(::replacesFace))
    internal fun replacesFill(sh: Shadow): Boolean=(sh.sourceFill && sh.sourceKind!="line") ||
        (retainsPaint(sh) && sh.inputs.any(::replacesFill))
    internal fun replacesLine(sh: Shadow): Boolean=(sh.sourceFill && sh.sourceKind!="fill") ||
        (retainsPaint(sh) && sh.inputs.any(::replacesLine))
    internal fun needsStroke(sh: Shadow): Boolean=(sh.sourceFill && sh.sourceKind!="fill") || sh.inputs.any(::needsStroke)

    /** Parse a pixel-only blip operation through the same effect parser.
     * The caller applies it only within the decoded image domain, not padding. */
    internal fun picturePixelStage(node: Node,theme: (String)->Int?,placeholder: Int?=null): PixelStage {
        if(node.localName=="alphaInv") {
            val color=children(node).singleOrNull()
            require(children(node).size<=1)
            return PixelStage("alphaInv",color?.let { PptxTableStyle.colorNode(it,theme,placeholder) } ?: 0,
                useAlpha=color!=null)
        }
        if(node.localName=="alphaRepl") {
            require(children(node).isEmpty())
            val v=percentage(attr(node,"a"))
            require(v in 0.0..1.0)
            return PixelStage("alphaRepl",kotlin.math.round(v*100000).toInt())
        }
        // Namespace-preserving detached document, no serialization or external XML input.
        val doc=javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val ns=node.namespaceURI ?: throw IOException("Missing picture effect namespace")
        val root=doc.createElementNS(ns,"a:spPr");doc.appendChild(root)
        val dag=doc.createElementNS(ns,"a:effectDag");dag.setAttribute("type","tree");root.appendChild(dag)
        val fill=doc.createElementNS(ns,"a:effect");fill.setAttribute("ref","fill");dag.appendChild(fill)
        dag.appendChild(doc.importNode(node,true))
        val result=shadows(root,{null},theme,1f,true).single()
        return result.pixelStage ?: throw IOException("Unsupported picture pixel effect: "+node.localName)
    }

    private fun parseReflection(node: Node,scale: Float): Shadow {
        require(children(node).isEmpty())
        fun fraction(key: String,default: Float): Float=(attr(node,key)?.let(::percentage)?.toFloat() ?: default)
            .also { require(it.isFinite() && it in 0f..1f) }
        fun ratio(key: String): Float=(attr(node,key)?.let(::percentage)?.toFloat() ?: 1f)
            .also { require(it.isFinite() && abs(it) in 0.01f..8f) }
        fun skew(key: String): Float {
            val deg=(attr(node,key)?.toIntOrNull() ?: if(attr(node,key)==null) 0 else throw IOException("Invalid reflection skew"))/60000.0
            require(deg in -75.0..75.0)
            return kotlin.math.tan(deg*Math.PI/180).toFloat()
        }
        fun size(key: String): Float {
            val n=attr(node,key)?.let { it.toLongOrNull() ?: throw IOException("Invalid reflection size") } ?: 0L
            require(n in 0..1270000)
            return (n/12700f*scale).also { require(it.isFinite() && it in 0f..128f) }
        }
        val start=fraction("stPos",0f);val end=fraction("endPos",1f)
        require(start<=end)
        val align=attr(node,"algn") ?: "b"
        require(align in setOf("tl","t","tr","l","ctr","r","bl","b","br"))
        val dir=angle(attr(node,"dir"))/60000.0*Math.PI/180
        val dist=size("dist")
        val fade=ReflectionFade(start,end,fraction("stA",1f),fraction("endA",0f),
            attr(node,"fadeDir")?.let { angle(it) } ?: 5400000)
        return Shadow(size("blurRad"),(cos(dir)*dist).toFloat(),(sin(dir)*dist).toFloat(),0xff000000.toInt(),
            ratio("sx"),ratio("sy"),skew("kx"),skew("ky"),align,flag(attr(node,"rotWithShape"),true),reflection=fade)
    }

    internal fun reflectionOpacity(fade: ReflectionFade,t: Float): Float {
        if(t<=fade.start) return fade.startAlpha
        if(t>=fade.end) return fade.endAlpha
        return fade.startAlpha+(fade.endAlpha-fade.startAlpha)*(t-fade.start)/(fade.end-fade.start)
    }

    private fun parseOuterShadow(sh: Node,theme: (String)->Int?,ph: Int?,scale: Float): Shadow {
        fun scaling(key: String): Float=(attr(sh,key)?.let(::percentage) ?: 1.0).toFloat().also {
            require(it.isFinite() && abs(it) in 0.01f..8f)
        }
        fun skew(key: String): Float {
            val raw=attr(sh,key) ?: "0"
            val deg=(raw.toIntOrNull() ?: throw IOException("Invalid shadow skew"))/60000.0
            require(deg in -75.0..75.0)
            return kotlin.math.tan(deg*Math.PI/180).toFloat()
        }
        val alignment=attr(sh,"algn") ?: "b"
        require(alignment in setOf("tl","t","tr","l","ctr","r","bl","b","br"))
        fun size(key: String): Float {
            val raw=attr(sh,key) ?: "0"
            val emu=raw.toLongOrNull() ?: throw IOException("Invalid shadow size")
            require(emu in 0..1270000)
            return (emu/12700f*scale).also { require(it.isFinite() && it in 0f..128f) }
        }
         val color=PptxTableStyle.colorNode(children(sh).singleOrNull()
            ?: throw IOException("Missing shadow color"),theme,ph)
        val dir=angle(attr(sh,"dir"))/60000.0*Math.PI/180
        val distance=size("dist")
        return Shadow(size("blurRad"),(cos(dir)*distance).toFloat(),(sin(dir)*distance).toFloat(),color,
            scaling("sx"),scaling("sy"),skew("kx"),skew("ky"),alignment,flag(attr(sh,"rotWithShape"),true))
    }

    /** Rectangular path distance from the focus rectangle, normalized to
     * the individual outer edges. A rectangular table's shape gradient
     * uses the same perimeter. */
    internal fun pathFraction(x: Float,y: Float,f: Focus): Float {
        fun side(v: Float,a: Float,b: Float): Float=when {
            v<a -> if(a==0f) 0f else (a-v)/a
            v>b -> if(b==1f) 0f else (v-b)/(1f-b)
            else -> 0f
        }
        return maxOf(side(x,f.left,f.right),side(y,f.top,f.bottom)).coerceIn(0f,1f)
    }
    internal fun colorAt(stops: List<Stop>,fraction: Float): Int {
        if(fraction<=stops.first().fraction) return stops.first().color
        if(fraction>=stops.last().fraction) return stops.last().color
        val right=stops.indexOfFirst { it.fraction>=fraction }
        val a=stops[right-1];val b=stops[right]
        val p=(fraction-a.fraction)/(b.fraction-a.fraction)
        fun channel(shift: Int): Int {
            val low=(a.color ushr shift) and 255
            val high=(b.color ushr shift) and 255
            return kotlin.math.round(low+(high-low)*p).toInt().coerceIn(0,255)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
    /** Circle path gradient: zero-area point focus preserves inscribed/directional radial
     * extents, while non-degenerate fillToRect uses MS PowerPoint's smooth two-point
     * conical blend to the circumscribing bounds circle. */
    internal fun circleFraction(x: Float,y: Float,f: Focus,aspect: Float=1f): Float {
        if(f.left==f.right && f.top==f.bottom) {
            fun side(v: Float,a: Float,b: Float): Float=when {
                v<a -> if(a<=0f) 0f else (a-v)/a
                v>b -> if(b>=1f) 0f else (v-b)/(1f-b)
                else -> 0f
            }
            return kotlin.math.hypot(side(x,f.left,f.right),side(y,f.top,f.bottom)).coerceIn(0f,1f)
        }
        val safeAspect=if(aspect.isFinite() && aspect>0f) aspect else 1f
        val l=f.left; val r=1f-f.right; val t=f.top; val b=1f-f.bottom
        val fx=if(l+r>1e-5f) (l/(l+r)).coerceIn(0f,1f) else 0.5f
        val fy=if(t+b>1e-5f) (t/(t+b)).coerceIn(0f,1f) else 0.5f
        val px=x*safeAspect; val py=y
        val fu=fx*safeAspect; val fv=fy
        val dx=fu-px; val dy=fv-py
        val d2=dx*dx+dy*dy
        if(d2<=1e-12f) return 0f
        val cu=0.5f*safeAspect; val cv=0.5f
        val r1=0.5f*kotlin.math.hypot(safeAspect,1f)
        val vx=cu-fu; val vy=cv-fv
        val a=r1*r1-(vx*vx+vy*vy)
        val proj=dx*vx+dy*vy
        if(kotlin.math.abs(a)<=1e-6f) {
            return if(proj<0f) (-d2/(2f*proj)).coerceIn(0f,1f) else 1f
        }
        val disc=maxOf(0f,proj*proj+a*d2)
        return ((proj+kotlin.math.sqrt(disc))/a).coerceIn(0f,1f)
    }

    private fun contourSegments(contour: Path): FloatArray {
        val m=PathMeasure(contour,false)
        val pts=mutableListOf<Float>()
        val pos=FloatArray(2)
        do {
            val len=m.length
            if(!len.isFinite() || len<=0f) continue
            val steps=kotlin.math.ceil(len/4f).toInt().coerceIn(8,128)
            for(i in 0 until steps) {
                val d0=len*i/steps;val d1=len*(i+1)/steps
                if(!m.getPosTan(d0,pos,null)) continue
                val x0=pos[0];val y0=pos[1]
                if(!m.getPosTan(d1,pos,null)) continue
                pts.add(x0);pts.add(y0);pts.add(pos[0]);pts.add(pos[1])
                if(pts.size>=512*4) break
            }
            if(pts.size>=512*4) break
        } while(m.nextContour())
        return pts.toFloatArray()
    }

    private fun pointToSegmentDistSq(px: Float,py: Float,x1: Float,y1: Float,x2: Float,y2: Float): Float {
        val dx=x2-x1;val dy=y2-y1
        val denom=dx*dx+dy*dy
        val t=if(denom<=1e-12f) 0f else (((px-x1)*dx+(py-y1)*dy)/denom).coerceIn(0f,1f)
        val ex=x1+t*dx-px;val ey=y1+t*dy-py
        return ex*ex+ey*ey
    }

    private fun contourFraction(px: Float,py: Float,bounds: RectF,focus: Focus,segs: FloatArray): Float {
        val fl=bounds.left+focus.left*bounds.width()
        val fr=bounds.left+focus.right*bounds.width()
        val ft=bounds.top+focus.top*bounds.height()
        val fb=bounds.top+focus.bottom*bounds.height()
        val dFocus=kotlin.math.hypot(px-px.coerceIn(fl,fr),py-py.coerceIn(ft,fb))
        if(dFocus<=1e-5f) return 0f
        require(segs.isNotEmpty())
        var minSq=Float.POSITIVE_INFINITY
        var i=0
        while(i+3<segs.size) {
            minSq=minOf(minSq,pointToSegmentDistSq(px,py,segs[i],segs[i+1],segs[i+2],segs[i+3]))
            i+=4
        }
        return (dFocus/(dFocus+kotlin.math.sqrt(minSq))).coerceIn(0f,1f)
    }

    /** One mirrored tile, bounded independently of the painted shape area.
     * The local shader matrix preserves fractional origin and dimensions. */
    private fun withTiledShader(bounds: RectF,fill: Fill,tile: Tile,shade: String,contour: Path?,block: (Shader?)->Unit) {
        val tw=bounds.width()*tile.width;val th=bounds.height()*tile.height
        require(tw.isFinite() && th.isFinite() && tw>0f && th>0f)
        val shape=(fill as? Fill.PathGradient)?.kind=="shape"
        val maxDim=if(shape) 256 else 1024
        val w=kotlin.math.ceil(tw.toDouble()).toInt().coerceIn(16,maxDim)
        val h=kotlin.math.ceil(th.toDouble()).toInt().coerceIn(16,maxDim)
        val segments=if(shape) {
            val source=contour ?: Path().apply { addRect(bounds,Path.Direction.CW) }
            val mapped=Path(source)
            val tx=Matrix().apply {
                setRectToRect(bounds,RectF(0f,0f,tw,th),Matrix.ScaleToFit.FILL)
            }
            mapped.transform(tx)
            contourSegments(mapped).also { require(it.isNotEmpty()) { "Empty tiled gradient contour" } }
        } else floatArrayOf()
        val stops=when(fill) {
            is Fill.Linear -> fill.stops
            is Fill.PathGradient -> fill.stops
            else -> throw IOException("Unexpected tiled paint")
        }
        val renderStops=effectiveRenderStops(stops).map { Stop(it.fraction,PptxCustomGeometry.shadeColor(it.color,shade)) }
        val lut=IntArray(4097) { colorAt(renderStops,it/4096f) }
        val e=(fill as? Fill.Linear)?.let { endpoints(0f,0f,tw,th,it.angle,it.scaled) }
        val pixels=IntArray(w*h)
        val localBounds=RectF(0f,0f,tw,th)
        for(y in 0 until h) for(x in 0 until w) {
            val nx=(x+0.5f)/w;val ny=(y+0.5f)/h
            val t=if(e!=null) {
                val dx=e[2]-e[0];val dy=e[3]-e[1]
                ((nx*tw-e[0])*dx+(ny*th-e[1])*dy)/(dx*dx+dy*dy)
            } else {
                val pg=fill as Fill.PathGradient
                if(pg.kind=="circle") circleFraction(nx,ny,pg.focus,tw/th)
                else if(shape) contourFraction(nx*tw,ny*th,localBounds,pg.focus,segments)
                else pathFraction(nx,ny,pg.focus)
            }
            pixels[y*w+x]=lut[kotlin.math.round(t.coerceIn(0f,1f)*4096).toInt()]
        }
        val bitmap=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
        try {
            val shader=BitmapShader(bitmap,Shader.TileMode.MIRROR,Shader.TileMode.MIRROR)
            shader.setLocalMatrix(Matrix().apply {
                setScale(tw/w,th/h)
                postTranslate(bounds.left+bounds.width()*tile.left,bounds.top+bounds.height()*tile.top)
            })
            block(shader)
        } finally { bitmap.recycle() }
    }

    internal fun withShader(bounds: RectF,fill: Fill?,shade: String="norm",contour: Path?=null,
        canvas: Canvas?=null,block: (Shader?)->Unit) {
        val fixed=when(fill) {
            is Fill.Linear -> !fill.rotates
            is Fill.PathGradient -> !fill.rotates
            else -> false
        }
        if(!fixed) { withLocalShader(bounds,fill,shade,contour,block);return }
        val target=canvas ?: throw IOException("Non-rotating gradient requires canvas coordinates")
        @Suppress("DEPRECATION")
        val transform=target.matrix
        val inverse=Matrix()
        if(!transform.invert(inverse)) throw IOException("Singular non-rotating gradient transform")
        val pageBounds=RectF(bounds)
        transform.mapRect(pageBounds)
        val pageContour=contour?.let { Path(it).also { p -> p.transform(transform) } }
        withLocalShader(pageBounds,fill,shade,pageContour) { shader ->
            if(shader!=null) {
                val local=Matrix()
                shader.getLocalMatrix(local)
                local.postConcat(inverse)
                shader.setLocalMatrix(local)
            }
            block(shader)
        }
    }

    private fun withLocalShader(bounds: RectF,fill: Fill?,shade: String,contour: Path?,block: (Shader?)->Unit) {
        if(fill==null || fill is Fill.Solid) { block(null); return }
        if(fill is Fill.Pattern) { withPattern(bounds,fill,shade,block);return }
        if(!bounds.width().isFinite() || !bounds.height().isFinite() || bounds.width()<=0f || bounds.height()<=0f) {
            block(null); return
        }
        val tile=when(fill) {
            is Fill.Linear -> fill.tile
            is Fill.PathGradient -> fill.tile
            else -> Tile()
        }
        if(!tile.isDefault) { withTiledShader(bounds,fill,tile,shade,contour,block);return }
        if(fill is Fill.Linear) { block(linearShader(bounds,fill,shade)); return }
        val pg=fill as Fill.PathGradient
        val baseStops=if(shade=="norm") pg.stops else pg.stops.map { Stop(it.fraction,PptxCustomGeometry.shadeColor(it.color,shade)) }
        val stops=effectiveRenderStops(baseStops)
        if(pg.kind=="circle") {
            if(pg.focus.left==pg.focus.right && pg.focus.top==pg.focus.bottom) {
                val fx=pg.focus.left; val fy=pg.focus.top
                val rx=maxOf(fx,1f-fx,1e-4f); val ry=maxOf(fy,1f-fy,1e-4f)
                val shader=RadialGradient(0f,0f,1f,stops.map { it.color }.toIntArray(),
                    stops.map { it.fraction }.toFloatArray(),Shader.TileMode.CLAMP)
                shader.setLocalMatrix(Matrix().apply {
                    setScale(bounds.width()*rx,bounds.height()*ry)
                    postTranslate(bounds.left+fx*bounds.width(),bounds.top+fy*bounds.height())
                })
                block(shader); return
            }
            val l=pg.focus.left; val r=1f-pg.focus.right
            val t=pg.focus.top; val b=1f-pg.focus.bottom
            val fx=if(l+r>1e-5f) (l/(l+r)).coerceIn(0f,1f) else 0.5f
            val fy=if(t+b>1e-5f) (t/(t+b)).coerceIn(0f,1f) else 0.5f
            if(kotlin.math.abs(fx-0.5f)<1e-4f && kotlin.math.abs(fy-0.5f)<1e-4f) {
                val radius=maxOf(0.5f*kotlin.math.hypot(bounds.width(),bounds.height()),1e-3f)
                val shader=RadialGradient(0f,0f,1f,stops.map { it.color }.toIntArray(),
                    stops.map { it.fraction }.toFloatArray(),Shader.TileMode.CLAMP)
                shader.setLocalMatrix(Matrix().apply {
                    setScale(radius,radius)
                    postTranslate(bounds.centerX(),bounds.centerY())
                })
                block(shader); return
            }
        }
        val maxDim=if(pg.kind=="shape" && contour!=null) 256 else 1024
        val w=kotlin.math.ceil(bounds.width().toDouble()).toInt().coerceIn(2,maxDim)
        val h=kotlin.math.ceil(bounds.height().toDouble()).toInt().coerceIn(2,maxDim)
        val lut=IntArray(4097) { colorAt(stops,it/4096f) }
        val pixels=IntArray(w*h)
        if(pg.kind=="shape" && contour!=null) {
            val segs=contourSegments(contour)
            val fl=bounds.left+pg.focus.left*bounds.width()
            val fr=bounds.left+pg.focus.right*bounds.width()
            val ft=bounds.top+pg.focus.top*bounds.height()
            val fb=bounds.top+pg.focus.bottom*bounds.height()
            for(y in 0 until h) for(x in 0 until w) {
                val px=bounds.left+(x+0.5f)/w*bounds.width()
                val py=bounds.top+(y+0.5f)/h*bounds.height()
                val fx=px.coerceIn(fl,fr);val fy=py.coerceIn(ft,fb)
                val dFocus=kotlin.math.hypot(px-fx,py-fy)
                val f=if(dFocus<=1e-5f || segs.isEmpty()) 0f else {
                    var minSq=Float.POSITIVE_INFINITY
                    var i=0
                    while(i+3<segs.size) {
                        val dSq=pointToSegmentDistSq(px,py,segs[i],segs[i+1],segs[i+2],segs[i+3])
                        if(dSq<minSq) minSq=dSq
                        i+=4
                    }
                    val dEdge=kotlin.math.sqrt(minSq)
                    (dFocus/(dFocus+dEdge)).coerceIn(0f,1f)
                }
                pixels[y*w+x]=lut[kotlin.math.round(f*4096).toInt().coerceIn(0,4096)]
            }
        } else {
            for(y in 0 until h) for(x in 0 until w) {
                val nx=(x+0.5f)/w;val ny=(y+0.5f)/h
                val f=if(pg.kind=="circle") circleFraction(nx,ny,pg.focus,bounds.width()/bounds.height()) else pathFraction(nx,ny,pg.focus)
                pixels[y*w+x]=lut[kotlin.math.round(f*4096).toInt().coerceIn(0,4096)]
            }
        }
        val bitmap=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
        try {
            val shader=BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
            shader.setLocalMatrix(Matrix().apply {
                setScale(bounds.width()/w,bounds.height()/h)
                postTranslate(bounds.left,bounds.top)
            })
            block(shader)
        } finally { bitmap.recycle() }
    }

    internal fun shadowAffine(bounds: RectF,shadow: Shadow): Matrix {
        val x=when(shadow.alignment) {
            "tl","l","bl" -> bounds.left
            "tr","r","br" -> bounds.right
            else -> bounds.centerX()
        }
        val y=when(shadow.alignment) {
            "tl","t","tr" -> bounds.top
            "bl","b","br" -> bounds.bottom
            else -> bounds.centerY()
        }
        // Scale, then skew, about the authored anchor, then translate.
        val a=shadow.sx;val b=shadow.kx*shadow.sy
        val d=shadow.ky*shadow.sx;val e=shadow.sy
        require(abs(a*e-b*d)>1e-6f) { "Singular shadow transform" }
        return Matrix().apply {
            setValues(floatArrayOf(a,b,x+shadow.dx-a*x-b*y,d,e,y+shadow.dy-d*x-e*y,0f,0f,1f))
        }
    }

    /** Largest singular value of the affine Canvas transform. Sampling
     * at device-aware resolution preserves fine alpha holes under scaled
     * groups without allocating an unbounded raster for adversarial input. */
    internal fun shadowSamplingScale(matrix: Matrix): Float {
        val values=FloatArray(9)
        matrix.getValues(values)
        require(values.all { it.isFinite() } && values[6]==0f && values[7]==0f && values[8]==1f)
        val a=values[0].toDouble();val b=values[1].toDouble()
        val d=values[3].toDouble();val e=values[4].toDouble()
        val trace=a*a+b*b+d*d+e*e
        val det=a*e-b*d
        val eigen=(trace+sqrt(maxOf(0.0,trace*trace-4*det*det)))/2
        return sqrt(eigen).toFloat().coerceIn(1f,4f)
    }

    /** Use the actual fill alpha, including gradients and patterned alpha.
     * The source is sampled before shadow transformation and never painted
     * onto the destination. The uniform-alpha vector fast path allocates no bitmap. */
    internal fun drawShadow(canvas: Canvas,silhouette: Path,shadow: Shadow,fill: Fill,bounds: RectF,
        strokeBounds: RectF?=null,strokePainter: ((Canvas)->Unit)?=null) {
        require(!shadow.inner && shadow.radius.isFinite() && shadow.radius in 0f..128f &&
            shadow.dx.isFinite() && shadow.dy.isFinite())
        if(shadow.inputs.isNotEmpty() || shadow.sourceFill) {
            drawCompositeShadow(canvas,silhouette,shadow,fill,bounds,strokeBounds,strokePainter)
            return
        }
        require(shadow.priorBlurRadii.size<=7 &&
            shadow.priorBlurRadii.all { it.isFinite() && it>0f && it<=128f } &&
            shadow.priorBlurRadii.sum()+shadow.radius<=256f)
        if(silhouette.isEmpty || (shadow.color ushr 24)==0) return
        @Suppress("DEPRECATION")
        val original=canvas.matrix
        val sourceBounds=RectF(bounds)
        if(!shadow.rotates) original.mapRect(sourceBounds)
        val affine=shadowAffine(sourceBounds,shadow)
        val transform=if(shadow.rotates) affine else Matrix().apply { setConcat(affine,original) }
        val shifted=Path(silhouette).also { it.transform(transform) }
        val alpha=fill.uniformAlpha
        if(alpha!=null && shadow.priorBlurRadii.isEmpty()) {
            val combined=((shadow.color ushr 24)*alpha+127)/255
            if(combined==0) return
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color=(shadow.color and 0x00ffffff) or (combined shl 24)
                if(shadow.radius>0f) maskFilter=android.graphics.BlurMaskFilter(shadow.radius,android.graphics.BlurMaskFilter.Blur.NORMAL)
            }
            val save=canvas.save()
            try {
                if(!shadow.rotates) canvas.setMatrix(Matrix())
                canvas.drawPath(shifted,paint)
            } finally { canvas.restoreToCount(save) }
            return
        }
        val extent=RectF().also { shifted.computeBounds(it,true) }
        require(listOf(extent.left,extent.top,extent.right,extent.bottom).all { it.isFinite() })
        val sampling=if(shadow.rotates) shadowSamplingScale(original) else 1f
        val left=kotlin.math.floor(extent.left*sampling)/sampling-2f/sampling
        val top=kotlin.math.floor(extent.top*sampling)/sampling-2f/sampling
        val w=kotlin.math.ceil((extent.right-left)*sampling+2f).toInt()
        val h=kotlin.math.ceil((extent.bottom-top)*sampling+2f).toInt()
        val radii=(shadow.priorBlurRadii+shadow.radius).filter { it>0f }
        val padding=radii.sumOf { kotlin.math.ceil(it*sampling*3f+4f).toLong() }*2
        require(w in 1..8192 && h in 1..8192 &&
            w.toLong()+padding<=8192 && h.toLong()+padding<=8192 &&
            (w.toLong()+padding)*(h.toLong()+padding)<=16_777_216L) { "Shadow mask exceeds pixel budget" }
        // Bound the total number of filtered pixels as well as peak storage.
        require((w.toLong()+padding)*(h.toLong()+padding)*maxOf(1,radii.size)<=33_554_432L) {
            "Dependent shadow work exceeds pixel budget"
        }
        val source=createBitmap(w,h)
        var mask: Bitmap?=null
        try {
            val maskCanvas=Canvas(source)
            maskCanvas.scale(sampling,sampling)
            maskCanvas.translate(-left,-top)
            maskCanvas.concat(transform)
            if(alpha!=null) {
                maskCanvas.drawPath(silhouette,Paint(Paint.ANTI_ALIAS_FLAG).apply { color=alpha shl 24 })
            } else withShader(bounds,fill,contour=silhouette,canvas=canvas) { shader ->
                maskCanvas.drawPath(silhouette,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color=0xff000000.toInt()
                    this.shader=shader ?: throw IOException("Missing variable-alpha shadow shader")
                })
            }
            var offsetX=0L;var offsetY=0L
            // extractAlpha returns a separately owned bitmap. Release each
            // intermediate immediately; preserve the accumulated origin.
            for(radius in radii.ifEmpty { listOf(0f) }) {
                val input=mask ?: source
                val offset=IntArray(2)
                val next=input.extractAlpha(Paint().apply {
                    if(radius>0f) maskFilter=android.graphics.BlurMaskFilter(radius*sampling,android.graphics.BlurMaskFilter.Blur.NORMAL)
                },offset)
                mask=next
                if(input!==source && input!==next) input.recycle()
                offsetX+=offset[0];offsetY+=offset[1]
                require(next.width in 1..8192 && next.height in 1..8192 &&
                    next.width.toLong()*next.height<=16_777_216L &&
                    abs(offsetX)<=8192 && abs(offsetY)<=8192) { "Filtered shadow mask exceeds pixel budget" }
            }
            val output=requireNotNull(mask)
            val save=canvas.save()
            try {
                if(!shadow.rotates) canvas.setMatrix(Matrix())
                val dest=RectF(left+offsetX.toFloat()/sampling,top+offsetY.toFloat()/sampling,
                    left+(offsetX+output.width).toFloat()/sampling,top+(offsetY+output.height).toFloat()/sampling)
                canvas.drawBitmap(output,null,dest,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color=shadow.color
                    isFilterBitmap=true
                })
            } finally { canvas.restoreToCount(save) }
        } finally {
            mask?.takeUnless { it===source }?.recycle()
            source.recycle()
        }
    }

    /** Composite sibling outputs before a later shadow consumes their
     * union alpha. All stages in this bounded path use local translations.
     * Reject expensive expanded graphs before allocating any intermediate. */
    /** Separable blend with source-over alpha. RGB values are straight
     * encoded channels; only the overlap is blended. Nonoverlap retains
     * its source/backdrop ink. See W3C Compositing and Blending §10. */
    internal fun blendPixel(back: Int,front: Int,mode: String): Int {
        val ab=(back ushr 24)/255.0;val asrc=(front ushr 24)/255.0
        val ao=asrc+ab*(1-asrc)
        if(ao==0.0) return 0
        fun channel(shift: Int): Int {
            val cb=((back ushr shift) and 255)/255.0
            val cs=((front ushr shift) and 255)/255.0
            val mixed=when(mode) {
                "over" -> cs
                "mult" -> cb*cs
                "screen" -> cb+cs-cb*cs
                "darken" -> minOf(cb,cs)
                "lighten" -> maxOf(cb,cs)
                else -> throw IllegalArgumentException("Unknown effect blend")
            }
            val premul=asrc*(1-ab)*cs+asrc*ab*mixed+(1-asrc)*ab*cb
            return kotlin.math.round(premul/ao*255).toInt().coerceIn(0,255)
        }
        return (kotlin.math.round(ao*255).toInt() shl 24) or (channel(16) shl 16) or
            (channel(8) shl 8) or channel(0)
    }

    internal fun applyPixelStage(color: Int,stage: PixelStage,finitePicture: Boolean=false): Int {
        val a=color ushr 24
        if(a==0 && !finitePicture) return 0
        val changed=stage.kind=="clrChange" && if(stage.useAlpha) color==stage.value else
            (color and 0xffffff)==(stage.value and 0xffffff)
        val alpha=when(stage.kind) {
            "alphaCeiling" -> if(a==0) 0 else 255
            "alphaFloor" -> if(a==255) 255 else 0
            "alphaBiLevel" -> if(a.toLong()*100000>=stage.value.toLong()*255) 255 else 0
            "alphaModFix" -> ((a.toLong()*stage.value+50000)/100000).toInt().coerceIn(0,255)
            "alphaRepl" -> ((stage.value.toLong()*255+50000)/100000).toInt().coerceIn(0,255)
            "alphaInv" -> 255-a
            "clrChange" -> if(changed && stage.useAlpha) stage.second ushr 24 else a
            "duotone" -> {
                val luma=2126L*((color ushr 16) and 255)+7152L*((color ushr 8) and 255)+722L*(color and 255)
                val d=2_550_000L
                val opacity=((stage.value ushr 24)*(d-luma)+(stage.second ushr 24)*luma+d/2)/d
                ((a*opacity+127)/255).toInt()
            }
            "clrRepl","grayscl","biLevel","lum" -> a
            else -> throw IllegalArgumentException("Unsupported pixel stage")
        }
        if(alpha==0) return 0
        val rgb=when(stage.kind) {
            "clrRepl" -> stage.value
            "alphaInv" -> if(stage.useAlpha) stage.value else color
            "clrChange" -> if(changed) stage.second else color
            "duotone" -> {
                val luma=2126L*((color ushr 16) and 255)+7152L*((color ushr 8) and 255)+722L*(color and 255)
                val denominator=2_550_000L
                fun channel(shift: Int): Int {
                    val lo=(stage.value ushr shift) and 255
                    val hi=(stage.second ushr shift) and 255
                    return ((lo*(denominator-luma)+hi*luma+denominator/2)/denominator).toInt()
                }
                (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
            "lum" -> {
                require(stage.value in -100000..100000 && stage.second in -100000..100000)
                val bright=stage.value/100000.0
                val contrast=stage.second/100000.0
                // Linear brightness towards black/white and centered contrast
                // scaling. Positive contrast doubles at +100%; negative
                // contrast collapses to neutral at -100%. Office calibration
                // of the combined transfer is intentionally not claimed.
                fun channel(shift: Int): Int {
                    val input=((color ushr shift) and 255)/255.0
                    val shifted=if(bright>=0) input+(1-input)*bright else input*(1+bright)
                    val adjusted=(shifted-0.5)*(1+contrast)+0.5
                    return kotlin.math.round(adjusted.coerceIn(0.0,1.0)*255).toInt()
                }
                (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
            "grayscl","biLevel" -> {
                // Rec.709 encoded luma approximation; keep source opacity unchanged.
                val red=(color ushr 16) and 255
                val green=(color ushr 8) and 255
                val blue=color and 255
                val weighted=2126L*red+7152L*green+722L*blue
                val gray=if(stage.kind=="biLevel") {
                    require(stage.value in 0..100000)
                    if(weighted*10>=stage.value.toLong()*255) 255 else 0
                } else ((weighted+5000)/10000).toInt()
                (gray shl 16) or (gray shl 8) or gray
            }
            else -> color
        }
        return (alpha shl 24) or (rgb and 0xffffff)
    }

    /** Express page-fixed transformations in the source's local space.
     * A page-isotropic blur can be expressed locally only under a
     * similarity transform. Other affines use a separate page raster. */
    internal fun compositeStageMatrix(anchor: RectF,shadow: Shadow,page: Matrix): Matrix {
        if(shadow.rotates) return shadowAffine(anchor,shadow)
        val inverse=Matrix()
        require(page.invert(inverse))
        val pageBounds=RectF(anchor)
        page.mapRect(pageBounds)
        val affine=shadowAffine(pageBounds,shadow)
        return Matrix().apply { setConcat(inverse,Matrix().apply { setConcat(affine,page) }) }
    }
    internal fun compositeStageRadius(radius: Float,rotates: Boolean,page: Matrix): Float {
        if(rotates || radius==0f) return radius
        val v=FloatArray(9);page.getValues(v)
        require(v.all { it.isFinite() } && v[6]==0f && v[7]==0f && v[8]==1f)
        val a=v[0].toDouble();val b=v[1].toDouble();val c=v[3].toDouble();val d=v[4].toDouble()
        val xx=a*a+c*c;val yy=b*b+d*d
        require(xx>1e-8 && abs(xx-yy)<=maxOf(xx,yy)*1e-5 &&
            abs(a*b+c*d)<=maxOf(xx,yy)*1e-5) { "Page-fixed blur requires similarity transform" }
        return (radius/sqrt(xx)).toFloat().also { require(it.isFinite() && it<=256f) }
    }

    /** Conservative axis bounds after a circular page-space kernel. */
    internal fun pageBlurPadding(page: Matrix,padding: Float): Pair<Float,Float> {
        require(padding.isFinite() && padding>=0f)
        val inverse=Matrix()
        require(page.invert(inverse))
        val v=FloatArray(9);inverse.getValues(v)
        require(v.all { it.isFinite() } && v[6]==0f && v[7]==0f && v[8]==1f)
        // Bound the square enclosing the page-space filter support,
        // including the sampled bitmap's rounding margin.
        val x=padding*(abs(v[0])+abs(v[1]))
        val y=padding*(abs(v[3])+abs(v[4]))
        require(x.isFinite() && y.isFinite() && x<=8192f && y<=8192f)
        return x to y
    }

    /** Bound expanded extractAlpha allocations before entering the native filter.
     * The full shared raster is passed into each filter, not just the effect's ink bounds. */
    internal fun compositeMaskWork(width: Int,height: Int,radii: List<Float>,sampling: Float): Long {
        require(width in 1..8192 && height in 1..8192 && sampling.isFinite() && sampling in 1f..4f)
        require(radii.size<=8 && radii.all { it.isFinite() && it in 0f..256f })
        var w=width.toLong();var h=height.toLong();var work=0L
        for(radius in radii.ifEmpty { listOf(0f) }) {
            val pad=if(radius==0f) 0L else 2*kotlin.math.ceil(radius*sampling*3f+4f).toLong()
            w+=pad;h+=pad
            require(w<=8192 && h<=8192 && w*h<=16_777_216L) { "Expanded composite mask exceeds pixel budget" }
            work+=w*h
            require(work<=33_554_432L) { "Expanded composite mask exceeds work budget" }
        }
        return work
    }

    /** Three bounded separable box passes approximate a Gaussian in premultiplied
     * RGBA. Transparent samples are zero, never clamped to the edge. */
    internal fun blurRgba(bitmap: Bitmap,radius: Int) {
        if(radius==0) return
        val w=bitmap.width;val h=bitmap.height
        require(radius in 1..256 && w.toLong()*h<=2_097_152L)
        val a=IntArray(w*h);val b=IntArray(a.size)
        bitmap.getPixels(a,0,w,0,0,w,h)
        for(i in a.indices) {
            val c=a[i];val alpha=c ushr 24
            fun pm(shift: Int)=(((c ushr shift) and 255)*alpha+127)/255
            a[i]=(alpha shl 24) or (pm(16) shl 16) or (pm(8) shl 8) or pm(0)
        }
        val denominator=radius*2+1
        fun pass(source: IntArray,dest: IntArray,horizontal: Boolean) {
            val length=if(horizontal) w else h
            val lines=if(horizontal) h else w
            val stride=if(horizontal) 1 else w
            for(line in 0 until lines) {
                val base=if(horizontal) line*w else line
                var sa=0;var sr=0;var sg=0;var sb=0
                fun add(pos: Int,sign: Int) {
                    if(pos !in 0 until length) return
                    val c=source[base+pos*stride]
                    sa+=sign*(c ushr 24);sr+=sign*((c ushr 16) and 255)
                    sg+=sign*((c ushr 8) and 255);sb+=sign*(c and 255)
                }
                for(pos in 0..minOf(radius,length-1)) add(pos,1)
                fun avg(v: Int)=(v+denominator/2)/denominator
                for(pos in 0 until length) {
                    dest[base+pos*stride]=(avg(sa) shl 24) or (avg(sr) shl 16) or (avg(sg) shl 8) or avg(sb)
                    add(pos-radius,-1);add(pos+radius+1,1)
                }
            }
        }
        repeat(3) { pass(a,b,true);pass(b,a,false) }
        for(i in a.indices) {
            val c=a[i];val alpha=c ushr 24
            fun straight(shift: Int)=((((c ushr shift) and 255)*255+alpha/2)/alpha).coerceIn(0,255)
            a[i]=if(alpha==0) 0 else (alpha shl 24) or (straight(16) shl 16) or (straight(8) shl 8) or straight(0)
        }
        bitmap.setPixels(a,0,w,0,0,w,h)
    }

    /** Inward feather of the rendered coverage. Preserve each RGB sample and
     * its original interior opacity, including gradients. A bounded two-pass
     * chamfer transform approximates distance to transparent coverage. */
    internal fun softenCoverage(bitmap: Bitmap,radius: Float) {
        require(radius.isFinite() && radius in 0f..512f)
        if(radius==0f) return
        val w=bitmap.width;val h=bitmap.height
        require(w.toLong()*h<=2_097_152L)
        val cap=kotlin.math.ceil(radius*3f+3f).toInt()
        val distance=IntArray(w*h)
        val stripRows=minOf(64,h)
        val strip=IntArray(w*stripRows)
        var y0=0
        while(y0<h) {
            val rows=minOf(stripRows,h-y0)
            bitmap.getPixels(strip,0,w,0,y0,w,rows)
            for(r in 0 until rows) {
                val base=(y0+r)*w
                val srcBase=r*w
                for(x in 0 until w) distance[base+x]=if((strip[srcBase+x] ushr 24)==0) 0 else cap
            }
            y0+=rows
        }
        // Treat the exterior of the raster as transparent; never feather outwards.
        for(y in 0 until h) for(x in 0 until w) {
            val i=y*w+x
            if(distance[i]==0) continue
            var d=distance[i]
            d=minOf(d,if(x>0) distance[i-1]+3 else 3)
            d=minOf(d,if(y>0) distance[i-w]+3 else 3)
            if(y>0 && x>0) d=minOf(d,distance[i-w-1]+4)
            if(y>0 && x+1<w) d=minOf(d,distance[i-w+1]+4)
            distance[i]=d
        }
        for(y in h-1 downTo 0) for(x in w-1 downTo 0) {
            val i=y*w+x
            if(distance[i]==0) continue
            var d=distance[i]
            d=minOf(d,if(x+1<w) distance[i+1]+3 else 3)
            d=minOf(d,if(y+1<h) distance[i+w]+3 else 3)
            if(y+1<h && x>0) d=minOf(d,distance[i+w-1]+4)
            if(y+1<h && x+1<w) d=minOf(d,distance[i+w+1]+4)
            distance[i]=d
        }
        y0=0
        while(y0<h) {
            val rows=minOf(stripRows,h-y0)
            bitmap.getPixels(strip,0,w,0,y0,w,rows)
            for(r in 0 until rows) {
                val base=(y0+r)*w
                val srcBase=r*w
                for(x in 0 until w) {
                    val color=strip[srcBase+x]
                    val t=((distance[base+x]/3f-0.5f)/radius).coerceIn(0f,1f)
                    val factor=t*t*(3f-2f*t)
                    val alpha=kotlin.math.round((color ushr 24)*factor).toInt()
                    strip[srcBase+x]=if(alpha==0) 0 else (alpha shl 24) or (color and 0xffffff)
                }
            }
            bitmap.setPixels(strip,0,w,0,y0,w,rows)
            y0+=rows
        }
    }

    private fun drawCompositeShadow(canvas: Canvas,silhouette: Path,shadow: Shadow,fill: Fill,bounds: RectF,
        strokeBounds: RectF?,strokePainter: ((Canvas)->Unit)?) {
        @Suppress("DEPRECATION")
        val page=canvas.matrix
        var nodes=0
        var kernelWork=0
        val transforms=java.util.IdentityHashMap<Shadow,Matrix>()
        val kernels=java.util.IdentityHashMap<Shadow,List<Float>>()
        val localFilterPasses=mutableListOf<List<Float>>()
        val rgbaClip=java.util.IdentityHashMap<Shadow,RectF>()
        val reflectionBounds=java.util.IdentityHashMap<Shadow,RectF>()
        val reflectionRadius=java.util.IdentityHashMap<Shadow,Float>()
        var rgbaPasses=0
        val pageKernels=java.util.IdentityHashMap<Shadow,List<Float>>()
        val pageExtents=java.util.IdentityHashMap<Shadow,RectF>()
        var pageWork=0L
        val frame=RectF().also { silhouette.computeBounds(it,true) }
        fun extent(sh: Shadow,depth: Int): RectF {
            require(depth<=4 && ++nodes<=16 && !sh.inner &&
                sh.dx.isFinite() && sh.dy.isFinite() && abs(sh.dx)<=256f && abs(sh.dy)<=256f)
            val radii=sh.priorBlurRadii+sh.radius
            require(radii.size<=8 && radii.all { it.isFinite() && it in 0f..128f } && radii.sum()<=256f)
            val box=if(sh.inputs.isEmpty()) {
                val fillBounds=RectF().also { silhouette.computeBounds(it,true) }
                if(sh.sourceFill && sh.sourceKind!="fill") {
                    val lineBounds=requireNotNull(strokeBounds) { "Missing stroke effect bounds" }
                    if(sh.sourceKind=="line") RectF(lineBounds) else fillBounds.apply { union(lineBounds) }
                } else fillBounds
            } else extent(sh.inputs.first(),depth+1).also { union ->
                    for(input in sh.inputs.drop(1)) union.union(extent(input,depth+1))
                }
            // A dependent effect sees the preceding composite's bounds.
            // Leaf effects retain their authored shape anchor.
            val anchor=if(sh.inputs.isEmpty()) bounds else RectF(box)
            if(sh.reflection!=null) {
                require(sh.inputs.isNotEmpty() && sh.priorBlurRadii.isEmpty() && sh.blendMode==null && sh.pixelStage==null)
                val transform=compositeStageMatrix(anchor,sh,page)
                transforms[sh]=transform
                transform.mapRect(box)
                reflectionBounds[sh]=RectF(box)
                val radius=try { compositeStageRadius(sh.radius,sh.rotates,page) }
                    catch(_: IllegalArgumentException) {
                        // Conservative local approximation for nonuniform page-fixed blur.
                        sh.radius/shadowSamplingScale(page)
                    }
                reflectionRadius[sh]=radius
                rgbaPasses+=if(radius>0f) 8 else 2
                val padding=kotlin.math.ceil(radius*1.5f+3f)
                box.inset(-padding,-padding)
            } else if(sh.rgbaBlur!=null) {
                require(sh.inputs.size in 1..8 && radii.all { it==0f } &&
                    sh.dx==0f && sh.dy==0f && sh.sx==1f && sh.sy==1f && sh.kx==0f && sh.ky==0f &&
                    sh.blendMode==null && sh.pixelStage==null && !sh.innerStage && !sh.sourceFill)
                val blur=sh.rgbaBlur
                require(blur.radius.isFinite() && blur.radius in 0f..128f)
                if(blur.radius>0f) {
                    rgbaPasses+=if(blur.softEdge) 4 else 6
                    if(!blur.grow) rgbaClip[sh]=RectF(box)
                    else {
                        val padding=kotlin.math.ceil(blur.radius*1.5f+3f)
                        box.inset(-padding,-padding)
                    }
                }
            } else if(sh.innerStage) {
                require(sh.inputs.isNotEmpty() && sh.rotates && sh.sx==1f && sh.sy==1f &&
                    sh.kx==0f && sh.ky==0f && sh.priorBlurRadii.isEmpty() &&
                    sh.blendMode==null && sh.pixelStage==null && !sh.sourceFill)
                if((sh.color ushr 24)!=0) {
                    val pad=kotlin.math.ceil(sh.radius*3f+maxOf(abs(sh.dx),abs(sh.dy))+4f)
                    frame.union(RectF(box).apply { inset(-pad,-pad) })
                    localFilterPasses.add(listOf(sh.radius))
                    kernelWork+=2
                }
            } else if(sh.sourceFill || sh.pixelStage!=null) {
                require(sh.blendMode==null && radii.all { it==0f } && sh.dx==0f && sh.dy==0f &&
                    sh.sx==1f && sh.sy==1f && sh.kx==0f && sh.ky==0f)
                require(if(sh.sourceFill) sh.inputs.isEmpty() && sh.pixelStage==null else sh.inputs.size in 1..8)
            } else if(sh.blendMode==null) {
                val transform=compositeStageMatrix(anchor,sh,page)
                val localRadii=try {
                    radii.map { compositeStageRadius(it,sh.rotates,page) }.filter { it>0f }
                } catch(e: IllegalArgumentException) {
                    if(sh.rotates || radii.none { it>0f }) throw e
                    null
                }
                transforms[sh]=transform
                transform.mapRect(box)
                if(localRadii!=null && localRadii.sum()<=256f) {
                    kernels[sh]=localRadii
                    localFilterPasses.add(localRadii)
                    kernelWork+=maxOf(1,localRadii.size)
                    val padding=localRadii.sumOf { kotlin.math.ceil(it*3f+4f).toDouble() }.toFloat()
                    box.inset(-padding,-padding)
                } else {
                    require(!sh.rotates)
                    val fixed=radii.filter { it>0f }
                    val padding=fixed.sumOf { kotlin.math.ceil(it*3f+4f).toDouble() }.toFloat()
                    val extent=RectF(box)
                    page.mapRect(extent)
                    extent.set(kotlin.math.floor(extent.left)-2f,kotlin.math.floor(extent.top)-2f,
                        kotlin.math.ceil(extent.right)+2f,kotlin.math.ceil(extent.bottom)+2f)
                    val pw=extent.width().toLong();val ph=extent.height().toLong()
                    val paddedW=pw+2*padding.toLong();val paddedH=ph+2*padding.toLong()
                    require(pw in 1L..4096L && ph in 1L..4096L && paddedW<=8192 && paddedH<=8192 &&
                        paddedW*paddedH<=16_777_216L)
                    pageWork+=paddedW*paddedH*(fixed.size+1)
                    require(pageWork<=33_554_432L) { "Page-fixed shadow mask exceeds work budget" }
                    pageKernels[sh]=fixed;pageExtents[sh]=extent
                    val (px,py)=pageBlurPadding(page,padding+4f)
                    box.inset(-px,-py)
                    kernelWork++
                }
            } else require(sh.inputs.size in 2..8 && sh.blendMode in setOf("over","mult","screen","darken","lighten") &&
                sh.radius==0f && sh.priorBlurRadii.isEmpty() && sh.dx==0f && sh.dy==0f &&
                sh.sx==1f && sh.sy==1f && sh.kx==0f && sh.ky==0f)
            require(listOf(box.left,box.top,box.right,box.bottom).all { it.isFinite() })
            frame.union(box)
            return box
        }
        extent(shadow,0)
        val all=frame
        if((silhouette.isEmpty && !needsStroke(shadow)) || ((shadow.color ushr 24)==0 && !shadow.innerStage)) return
        @Suppress("DEPRECATION")
        val sampling=shadowSamplingScale(canvas.matrix)
        val pad=4f/sampling
        all.inset(-pad,-pad)
        val left=kotlin.math.floor(all.left*sampling)/sampling
        val top=kotlin.math.floor(all.top*sampling)/sampling
        val w=kotlin.math.ceil((all.right-left)*sampling).toInt()
        val h=kotlin.math.ceil((all.bottom-top)*sampling).toInt()
        val work=kernelWork+nodes
        require(w in 1..4096 && h in 1..4096 &&
            w.toLong()*h*work<=16_777_216L) { "Composite shadow graph exceeds pixel budget" }
        if(rgbaPasses>0) require(w.toLong()*h<=2_097_152L && w.toLong()*h*rgbaPasses<=16_777_216L) {
            "RGBA blur graph exceeds work budget"
        }
        var totalFilterWork=pageWork+w.toLong()*h*rgbaPasses
        require(totalFilterWork<=33_554_432L)
        for(radii in localFilterPasses) {
            totalFilterWork+=compositeMaskWork(w,h,radii,sampling)
            require(totalFilterWork<=33_554_432L) { "Composite graph filter work exceeds pixel budget" }
        }
        // Filter page-fixed masks in actual page coordinates under
        // nonuniform scale or skew. The inverse canvas affine maps the
        // result back into the common local composite without changing
        // the authored page-space filter radius.
        fun drawPageMask(target: Canvas,source: Bitmap,sh: Shadow) {
            val extent=requireNotNull(pageExtents[sh])
            val raster=createBitmap(extent.width().toInt(),extent.height().toInt())
            var mask: Bitmap?=null
            try {
                Canvas(raster).apply {
                    translate(-extent.left,-extent.top)
                    concat(page)
                    drawBitmap(source,null,RectF(left,top,left+w/sampling,top+h/sampling),
                        Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap=true })
                }
                var ox=0L;var oy=0L
                for(radius in requireNotNull(pageKernels[sh])) {
                    val previous=mask ?: raster
                    val offset=IntArray(2)
                    val next=previous.extractAlpha(Paint().apply {
                        maskFilter=android.graphics.BlurMaskFilter(radius,android.graphics.BlurMaskFilter.Blur.NORMAL)
                    },offset)
                    mask=next
                    if(previous!==raster && previous!==next) previous.recycle()
                    ox+=offset[0];oy+=offset[1]
                    require(next.width in 1..8192 && next.height in 1..8192 &&
                        next.width.toLong()*next.height<=16_777_216L && abs(ox)<=8192 && abs(oy)<=8192)
                }
                val output=requireNotNull(mask)
                val inverse=Matrix();require(page.invert(inverse))
                val save=target.save()
                try {
                    target.concat(inverse)
                    target.drawBitmap(output,null,RectF(extent.left+ox.toFloat(),extent.top+oy.toFloat(),
                        extent.left+ox.toFloat()+output.width,extent.top+oy.toFloat()+output.height),
                        Paint(Paint.ANTI_ALIAS_FLAG).apply { color=sh.color;isFilterBitmap=true })
                } finally { target.restoreToCount(save) }
            } finally {
                mask?.takeUnless { it===raster }?.recycle()
                raster.recycle()
            }
        }
        // Each subtree returns an owned ARGB layer.
        fun layer(sh: Shadow): Bitmap {
            val bitmap=createBitmap(w,h)
            try {
                val target=Canvas(bitmap)
                target.scale(sampling,sampling);target.translate(-left,-top)
                if(sh.sourceFill) {
                    if(sh.sourceKind!="line") {
                        if(fill is Fill.Solid) target.drawPath(silhouette,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color=fill.color
                        }) else withShader(bounds,fill,contour=silhouette,canvas=canvas) { shader ->
                            target.drawPath(silhouette,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color=0xff000000.toInt();this.shader=requireNotNull(shader)
                            })
                        }
                    }
                    if(sh.sourceKind!="fill") requireNotNull(strokePainter)(target)
                } else if(sh.reflection!=null) {
                    val source=createBitmap(w,h)
                    try {
                        val merged=Canvas(source)
                        for(input in sh.inputs) {
                            val part=layer(input)
                            try { merged.drawBitmap(part,0f,0f,null) } finally { part.recycle() }
                        }
                        target.concat(requireNotNull(transforms[sh]))
                        target.drawBitmap(source,null,RectF(left,top,left+w/sampling,top+h/sampling),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    } finally { source.recycle() }
                    val fade=sh.reflection
                    val extent=requireNotNull(reflectionBounds[sh])
                    if(!sh.rotates) page.mapRect(extent)
                    val radians=fade.angle/60000.0*Math.PI/180
                    val dx=cos(radians).toFloat();val dy=sin(radians).toFloat()
                    val projections=floatArrayOf(extent.left*dx+extent.top*dy,extent.right*dx+extent.top*dy,
                        extent.left*dx+extent.bottom*dy,extent.right*dx+extent.bottom*dy)
                    val low=projections.min();val span=(projections.max()-low).coerceAtLeast(0.0001f)
                    val point=FloatArray(2)
                    val stripRows=minOf(64,h)
                    val strip=IntArray(w*stripRows)
                    var y0=0
                    while(y0<h) {
                        val rows=minOf(stripRows,h-y0)
                        bitmap.getPixels(strip,0,w,0,y0,w,rows)
                        for(r in 0 until rows) {
                            val y=y0+r
                            val srcBase=r*w
                            for(x in 0 until w) if((strip[srcBase+x] ushr 24)!=0) {
                                point[0]=left+(x+0.5f)/sampling;point[1]=top+(y+0.5f)/sampling
                                if(!sh.rotates) page.mapPoints(point)
                                val t=((point[0]*dx+point[1]*dy-low)/span).coerceIn(0f,1f)
                                val a=kotlin.math.round((strip[srcBase+x] ushr 24)*reflectionOpacity(fade,t)).toInt()
                                strip[srcBase+x]=if(a==0) 0 else (a shl 24) or (strip[srcBase+x] and 0xffffff)
                            }
                        }
                        bitmap.setPixels(strip,0,w,0,y0,w,rows)
                        y0+=rows
                    }
                    val radius=requireNotNull(reflectionRadius[sh])
                    if(radius>0f) blurRgba(bitmap,kotlin.math.ceil(radius*sampling/2f).toInt().coerceAtMost(256))
                } else if(sh.rgbaBlur!=null) {
                    val merged=Canvas(bitmap)
                    for(input in sh.inputs) {
                        val part=layer(input)
                        try { merged.drawBitmap(part,0f,0f,null) } finally { part.recycle() }
                    }
                    val blur=sh.rgbaBlur
                    if(blur.radius>0f) {
                        if(blur.softEdge) softenCoverage(bitmap,blur.radius*sampling)
                        else blurRgba(bitmap,kotlin.math.ceil(blur.radius*sampling/2f).toInt())
                        rgbaClip[sh]?.let { clip ->
                            val maskPaint=Paint().apply {
                                xfermode=android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
                            }
                            val x0=kotlin.math.floor((clip.left-left)*sampling).coerceIn(0f,w.toFloat())
                            val x1=kotlin.math.ceil((clip.right-left)*sampling).coerceIn(0f,w.toFloat())
                            val y0=kotlin.math.floor((clip.top-top)*sampling).coerceIn(0f,h.toFloat())
                            val y1=kotlin.math.ceil((clip.bottom-top)*sampling).coerceIn(0f,h.toFloat())
                            merged.drawRect(0f,0f,w.toFloat(),y0,maskPaint)
                            merged.drawRect(0f,y1,w.toFloat(),h.toFloat(),maskPaint)
                            merged.drawRect(0f,y0,x0,y1,maskPaint)
                            merged.drawRect(x1,y0,w.toFloat(),y1,maskPaint)
                        }
                    }
                } else if(sh.innerStage) {
                    val merged=Canvas(bitmap)
                    for(input in sh.inputs) {
                        val part=layer(input)
                        try { merged.drawBitmap(part,0f,0f,null) } finally { part.recycle() }
                    }
                    if((sh.color ushr 24)==0) return bitmap
                    // White outside the shifted source, inverse alpha
                    // inside it. SRC_ATOP retains the preceding layer's
                    // coverage, including its own holes and transparency.
                    val inverse=createBitmap(w,h)
                    try {
                        inverse.eraseColor(0xffffffff.toInt())
                        Canvas(inverse).drawBitmap(bitmap,sh.dx*sampling,sh.dy*sampling,
                            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                isFilterBitmap=true
                                xfermode=android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
                            })
                        val offset=IntArray(2)
                        val mask=inverse.extractAlpha(Paint().apply {
                            if(sh.radius>0f) maskFilter=android.graphics.BlurMaskFilter(sh.radius*sampling,android.graphics.BlurMaskFilter.Blur.NORMAL)
                        },offset)
                        try {
                            require(mask.width in 1..8192 && mask.height in 1..8192 &&
                                mask.width.toLong()*mask.height<=16_777_216L)
                            merged.drawBitmap(mask,offset[0].toFloat(),offset[1].toFloat(),Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color=sh.color;isFilterBitmap=true
                                xfermode=android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP)
                            })
                        } finally { mask.recycle() }
                    } finally { inverse.recycle() }
                } else if(sh.pixelStage!=null) {
                    val merged=Canvas(bitmap)
                    for(input in sh.inputs) {
                        val part=layer(input)
                        try { merged.drawBitmap(part,0f,0f,null) } finally { part.recycle() }
                    }
                    val stripRows=minOf(64,h)
                    val strip=IntArray(w*stripRows)
                    var y0=0
                    while(y0<h) {
                        val rows=minOf(stripRows,h-y0)
                        bitmap.getPixels(strip,0,w,0,y0,w,rows)
                        for(i in 0 until w*rows) strip[i]=applyPixelStage(strip[i],sh.pixelStage)
                        bitmap.setPixels(strip,0,w,0,y0,w,rows)
                        y0+=rows
                    }
                } else if(sh.blendMode!=null) {
                    val stripRows=minOf(64,h)
                    val backStrip=IntArray(w*stripRows);val frontStrip=IntArray(w*stripRows)
                    for(input in sh.inputs) {
                        val part=layer(input)
                        try {
                            var y0=0
                            while(y0<h) {
                                val rows=minOf(stripRows,h-y0)
                                bitmap.getPixels(backStrip,0,w,0,y0,w,rows)
                                part.getPixels(frontStrip,0,w,0,y0,w,rows)
                                for(i in 0 until w*rows) backStrip[i]=blendPixel(backStrip[i],frontStrip[i],sh.blendMode)
                                bitmap.setPixels(backStrip,0,w,0,y0,w,rows)
                                y0+=rows
                            }
                        } finally { part.recycle() }
                    }
                    val opacity=sh.color ushr 24
                    if(opacity!=255) {
                        var y0=0
                        while(y0<h) {
                            val rows=minOf(stripRows,h-y0)
                            bitmap.getPixels(backStrip,0,w,0,y0,w,rows)
                            for(i in 0 until w*rows) {
                                val a=((backStrip[i] ushr 24)*opacity+127)/255
                                backStrip[i]=(backStrip[i] and 0xffffff) or (a shl 24)
                            }
                            bitmap.setPixels(backStrip,0,w,0,y0,w,rows)
                            y0+=rows
                        }
                    }
                } else {
                    val source=createBitmap(w,h)
                    try {
                        val merged=Canvas(source)
                        if(sh.inputs.isEmpty()) {
                            merged.scale(sampling,sampling);merged.translate(-left,-top)
                            val alpha=fill.uniformAlpha
                            if(alpha!=null) merged.drawPath(silhouette,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color=alpha shl 24
                            }) else withShader(bounds,fill,contour=silhouette,canvas=canvas) { shader ->
                                merged.drawPath(silhouette,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color=0xff000000.toInt();this.shader=requireNotNull(shader)
                                })
                            }
                        } else for(input in sh.inputs) {
                            val part=layer(input)
                            try { merged.drawBitmap(part,0f,0f,null) } finally { part.recycle() }
                        }
                        // Transform the merged alpha before applying the
                        // terminal blur, in the same order as a leaf shadow.
                        val transformed=createBitmap(w,h)
                        try {
                            val tc=Canvas(transformed)
                            tc.scale(sampling,sampling);tc.translate(-left,-top)
                            tc.concat(requireNotNull(transforms[sh]))
                            tc.drawBitmap(source,null,RectF(left,top,left+w/sampling,top+h/sampling),
                                Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap=true })
                            if(pageKernels.containsKey(sh)) drawPageMask(target,transformed,sh)
                            else {
                            var mask: Bitmap?=null
                            var ox=0L;var oy=0L
                            try {
                                for(radius in requireNotNull(kernels[sh]).ifEmpty { listOf(0f) }) {
                                    val previous=mask ?: transformed
                                    val offset=IntArray(2)
                                    val next=previous.extractAlpha(Paint().apply {
                                        if(radius>0f) maskFilter=android.graphics.BlurMaskFilter(radius*sampling,android.graphics.BlurMaskFilter.Blur.NORMAL)
                                    },offset)
                                    mask=next
                                    if(previous!==transformed && previous!==next) previous.recycle()
                                    ox+=offset[0];oy+=offset[1]
                                    require(next.width in 1..8192 && next.height in 1..8192 &&
                                        next.width.toLong()*next.height<=16_777_216L &&
                                        abs(ox)<=8192 && abs(oy)<=8192)
                                }
                                val output=requireNotNull(mask)
                                val dest=RectF(left+ox.toFloat()/sampling,top+oy.toFloat()/sampling,
                                    left+(ox+output.width).toFloat()/sampling,top+(oy+output.height).toFloat()/sampling)
                                target.drawBitmap(output,null,dest,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color=sh.color;isFilterBitmap=true
                                })
                            } finally { mask?.takeUnless { it===transformed }?.recycle() }
                            }
                        } finally { transformed.recycle() }
                    } finally { source.recycle() }
                }
                return bitmap
            } catch(t: Throwable) { bitmap.recycle();throw t }
        }
        val output=layer(shadow)
        try {
            canvas.drawBitmap(output,null,RectF(left,top,left+w/sampling,top+h/sampling),
                Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap=true })
        } finally { output.recycle() }
    }

    /** Render the inverse of the displaced shape, blur it, and composite
     * with SRC_ATOP on the isolated face. Destination alpha (including
     * variable-alpha gradients and patterns) remains unchanged. */
    private fun drawInnerShadow(canvas: Canvas,silhouette: Path,shadow: Shadow) {
        require(shadow.inner && shadow.radius.isFinite() && shadow.radius in 0f..128f &&
            shadow.dx.isFinite() && shadow.dy.isFinite() && shadow.sx==1f && shadow.sy==1f &&
            shadow.kx==0f && shadow.ky==0f && shadow.rotates)
        if(silhouette.isEmpty || (shadow.color ushr 24)==0) return
        val extent=RectF().also { silhouette.computeBounds(it,true) }
        val padding=kotlin.math.ceil(shadow.radius*3f+maxOf(abs(shadow.dx),abs(shadow.dy))+4f)
        val left=kotlin.math.floor(extent.left)-padding
        val top=kotlin.math.floor(extent.top)-padding
        val w=(kotlin.math.ceil(extent.right)-left+padding).toInt()
        val h=(kotlin.math.ceil(extent.bottom)-top+padding).toInt()
        require(listOf(left,top,extent.right,extent.bottom).all { it.isFinite() } &&
            w in 1..8192 && h in 1..8192 &&
            (w.toLong()+1024)*(h.toLong()+1024)<=16_777_216L) { "Inner shadow mask exceeds pixel budget" }
        val source=createBitmap(w,h)
        try {
            source.eraseColor(0xffffffff.toInt())
            val maskCanvas=Canvas(source)
            maskCanvas.translate(-left+shadow.dx,-top+shadow.dy)
            maskCanvas.drawPath(silhouette,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode=android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
            })
            val offset=IntArray(2)
            val mask=source.extractAlpha(Paint().apply {
                if(shadow.radius>0f) maskFilter=android.graphics.BlurMaskFilter(shadow.radius,android.graphics.BlurMaskFilter.Blur.NORMAL)
            },offset)
            try {
                canvas.drawBitmap(mask,left+offset[0],top+offset[1],Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color=shadow.color
                    isFilterBitmap=true
                    xfermode=android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP)
                })
            } finally { mask.recycle() }
        } finally { source.recycle() }
    }

    internal fun drawFaceWithInnerEffects(canvas: Canvas,silhouette: Path,effects: List<Shadow>,drawFace: ()->Unit) {
        val inner=effects.filter { it.inner && (it.color ushr 24)!=0 }
        if(inner.isEmpty() || silhouette.isEmpty) { drawFace();return }
        val extent=RectF().also { silhouette.computeBounds(it,true) }.apply { inset(-2f,-2f) }
        @Suppress("DEPRECATION")
        val device=RectF(extent).also { canvas.matrix.mapRect(it) }
        require(device.width().isFinite() && device.height().isFinite() &&
            device.width() in 0f..8192f && device.height() in 0f..8192f &&
            device.width().toDouble()*device.height()<=16_777_216) { "Inner effect layer exceeds pixel budget" }
        val save=canvas.saveLayer(extent,null)
        try {
            drawFace()
            for(shadow in inner) drawInnerShadow(canvas,silhouette,shadow)
        } finally { canvas.restoreToCount(save) }
    }

    fun draw(canvas: Canvas,bounds: RectF,fill: Fill,shadow: Shadow?=null) {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val silhouette=Path().apply { addRect(bounds,Path.Direction.CW) }
        if(shadow!=null && !shadow.inner) drawShadow(canvas,silhouette,shadow,fill,bounds)
        if(shadow?.let(::replacesFace)==true) return
        drawFaceWithInnerEffects(canvas,silhouette,listOfNotNull(shadow)) {
            if(fill is Fill.Solid) {
                paint.color=fill.color
                canvas.drawRect(bounds,paint)
            } else {
                paint.color=0xff000000.toInt()
                withShader(bounds,fill,canvas=canvas) { shader ->
                    paint.shader=shader
                    canvas.drawRect(bounds,paint)
                }
            }
        }
    }
}
