package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import org.w3c.dom.Node
import java.io.IOException
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.abs

/** Saved linear gradient fills and simple rectangular backdrop shadows.
 * Unsupported path/tile/effect combinations are never silently replaced. */
internal object PptxTablePaint {
    sealed class Fill {
        abstract val opaque: Boolean
        data class Solid(val color: Int): Fill() {
            override val opaque get()=(color ushr 24)==255
        }
        data class Linear(val stops: List<Stop>,val angle: Int,val scaled: Boolean): Fill() {
            override val opaque get()=stops.all { (it.color ushr 24)==255 }
        }
        data class PathGradient(val stops: List<Stop>,val kind: String,val focus: Focus): Fill() {
            override val opaque get()=stops.all { (it.color ushr 24)==255 }
        }
    }
    data class Stop(val fraction: Float,val color: Int)
    data class Focus(val left: Float,val top: Float,val right: Float,val bottom: Float)
    data class Shadow(val radius: Float,val dx: Float,val dy: Float,val color: Int)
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
    fun parse(n: Node,theme: (String)->Int?,placeholder: Int?=null): Fill? {
        if(n.localName!="gradFill") return PptxTableStyle.solid(n,theme,placeholder)?.let { Fill.Solid(it) }
        if(children(n).any { it.localName !in setOf("gsLst","lin","path","tileRect") } ||
            attr(n,"flip") !in setOf(null,"none") || !flag(attr(n,"rotWithShape"),true))
            throw IOException("Unsupported table gradient transform or path")
        val tile=one(n,"tileRect")
        if(listOf("l","t","r","b").any { attr(tile,it)?.let { raw -> percentage(raw)!=0.0 }==true })
            throw IOException("Nontrivial table gradient tile unsupported")
        val lin=one(n,"lin")
        val path=one(n,"path")
        require((lin==null)!=(path==null)) { "Missing or ambiguous table gradient geometry" }
        val stops=children(one(n,"gsLst")).map { stop ->
            require(stop.localName=="gs")
            val pos=percentage(attr(stop,"pos"))
            require(pos in 0.0..1.0)
            val c=children(stop).singleOrNull() ?: throw IOException("Missing gradient stop color")
            Stop(pos.toFloat(),PptxTableStyle.colorNode(c,theme,placeholder))
        }
        require(stops.size in 2..64 && stops.zipWithNext().all { (a,b)->a.fraction<b.fraction })
        if(lin!=null) return Fill.Linear(stops,angle(attr(lin,"ang")),flag(attr(lin,"scaled"),true))
        val kind=attr(path,"path") ?: throw IOException("Missing path gradient type")
        require(kind in setOf("rect","shape","circle")) { "Unsupported path gradient" }
        val focus=one(path,"fillToRect")
        if(children(path).any { it.localName!="fillToRect" }) throw IOException("Unknown path gradient property")
        fun inset(key: String): Float {
            val v=attr(focus,key)?.let(::percentage) ?: 0.0
            require(v in 0.0..1.0) { "Unsupported path gradient outset" }
            return v.toFloat()
        }
        val box=Focus(inset("l"),inset("t"),1f-inset("r"),1f-inset("b"))
        require(box.left<=box.right && box.top<=box.bottom) { "Inverted gradient focus rectangle" }
        if(kind=="circle" && box!=Focus(.5f,.5f,.5f,.5f))
            throw IOException("Off-center or extended circular gradient unsupported")
        return Fill.PathGradient(stops,kind,box)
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

    fun linearShader(bounds: RectF,fill: Fill.Linear,shade: String="norm"): Shader {
        val e=endpoints(bounds.left,bounds.top,bounds.width(),bounds.height(),fill.angle,fill.scaled)
        return LinearGradient(e[0],e[1],e[2],e[3],
            fill.stops.map { PptxCustomGeometry.shadeColor(it.color,shade) }.toIntArray(),
            fill.stops.map { it.fraction }.toFloatArray(),Shader.TileMode.CLAMP)
    }

    fun shadow(background: Node?,lookup: (Int)->Node?,theme: (String)->Int?,scale: Float): Shadow? {
        val ref=one(background,"effectRef")
        val local=one(background,"effectLst")
        require(ref==null || local==null)
        if(one(background,"effectDag")!=null) throw IOException("Unsupported table effect DAG")
        val index=ref?.let { attr(it,"idx")?.toIntOrNull() ?: throw IOException("Invalid table effect index") }
        require(index==null || index in 0..9999)
        val selected=if(index!=null && index!=0) lookup(index) ?: throw IOException("Missing table effect style") else null
        if(selected!=null && children(selected).any { it.localName!="effectLst" })
            throw IOException("Unsupported table 3D effects")
        val effects=children(local ?: one(selected,"effectLst"))
        if(effects.isEmpty()) return null
        val sh=effects.singleOrNull()?.takeIf { it.localName=="outerShdw" }
            ?: throw IOException("Unsupported table background effect")
        if(listOf("sx","sy").any { attr(sh,it)?.let { v -> percentage(v)!=1.0 }==true } ||
            listOf("kx","ky").any { attr(sh,it)?.let { v -> v.toIntOrNull()!=0 }==true })
            throw IOException("Unsupported scaled/skewed table shadow")
        // Translation-only rectangular shadow. The rotation behavior follows
        // the local canvas; non-rotating shadows need a separate slide transform.
        if(!flag(attr(sh,"rotWithShape"),true) && attr(sh,"dir") !in setOf(null,"5400000"))
            throw IOException("Unsupported non-rotating oblique table shadow")
        fun size(key: String): Float {
            val raw=attr(sh,key) ?: "0"
            val emu=raw.toLongOrNull() ?: throw IOException("Invalid shadow size")
            require(emu in 0..1270000)
            return (emu/12700f*scale).also { require(it.isFinite() && it in 0f..128f) }
        }
        val ph=ref?.let { children(it).singleOrNull() }?.let { PptxTableStyle.colorNode(it,theme) }
        val color=PptxTableStyle.colorNode(children(sh).singleOrNull()
            ?: throw IOException("Missing shadow color"),theme,ph)
        val dir=angle(attr(sh,"dir"))/60000.0*Math.PI/180
        val distance=size("dist")
        return Shadow(size("blurRad"),(cos(dir)*distance).toFloat(),(sin(dir)*distance).toFloat(),color)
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
    private fun drawPathGradient(canvas: Canvas,bounds: RectF,fill: Fill.PathGradient) {
        if(fill.kind=="circle") {
            // Native elliptical radial shader in normalized local coordinates.
            val shader=android.graphics.RadialGradient(0f,0f,1f,fill.stops.map { it.color }.toIntArray(),
                fill.stops.map { it.fraction }.toFloatArray(),Shader.TileMode.CLAMP)
            shader.setLocalMatrix(android.graphics.Matrix().apply {
                setScale(bounds.width()/2,bounds.height()/2)
                postTranslate(bounds.centerX(),bounds.centerY())
            })
            canvas.drawRect(bounds,Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader=shader })
            return
        }
        // Rasterize the rectangular distance field once, rather than
        // compositing four overlapping translucent trapezoids. Bound memory
        // and resample on the output canvas for large table regions.
        val w=kotlin.math.ceil(bounds.width().toDouble()).toInt().coerceIn(2,1024)
        val h=kotlin.math.ceil(bounds.height().toDouble()).toInt().coerceIn(2,1024)
        val lut=IntArray(4097) { colorAt(fill.stops,it/4096f) }
        val pixels=IntArray(w*h)
        for(y in 0 until h) for(x in 0 until w) {
            val f=pathFraction((x+.5f)/w,(y+.5f)/h,fill.focus)
            pixels[y*w+x]=lut[kotlin.math.round(f*4096).toInt().coerceIn(0,4096)]
        }
        val bitmap=android.graphics.Bitmap.createBitmap(pixels,w,h,android.graphics.Bitmap.Config.ARGB_8888)
        try {
            canvas.drawBitmap(bitmap,null,bounds,Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } finally { bitmap.recycle() }
    }

    fun draw(canvas: Canvas,bounds: RectF,fill: Fill,shadow: Shadow?=null) {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        if(shadow!=null) {
            // Only an opaque backdrop may cover the shadow source. A
            // translucent source would incorrectly reveal that extra paint.
            require(fill.opaque)
            if(shadow.radius==0f) {
                paint.color=shadow.color
                canvas.drawRect(RectF(bounds).apply { offset(shadow.dx,shadow.dy) },paint)
            } else {
                paint.color=0xff000000.toInt()
                paint.setShadowLayer(shadow.radius,shadow.dx,shadow.dy,shadow.color)
                canvas.drawRect(bounds,paint)
                paint.clearShadowLayer()
            }
        }
        when(fill) {
            is Fill.Solid -> paint.color=fill.color
            is Fill.PathGradient -> { drawPathGradient(canvas,bounds,fill);return }
            is Fill.Linear -> {
                paint.color=0xff000000.toInt()
                paint.shader=linearShader(bounds,fill)
            }
        }
        canvas.drawRect(bounds,paint)
    }
}
