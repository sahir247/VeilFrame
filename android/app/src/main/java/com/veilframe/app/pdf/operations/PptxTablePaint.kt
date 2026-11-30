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
    }
    data class Stop(val fraction: Float,val color: Int)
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
        if(children(n).any { it.localName !in setOf("gsLst","lin","tileRect") } ||
            attr(n,"flip") !in setOf(null,"none") || !flag(attr(n,"rotWithShape"),true))
            throw IOException("Unsupported table gradient transform or path")
        val tile=one(n,"tileRect")
        if(listOf("l","t","r","b").any { attr(tile,it)?.let { raw -> percentage(raw)!=0.0 }==true })
            throw IOException("Nontrivial table gradient tile unsupported")
        val lin=one(n,"lin") ?: throw IOException("Missing table linear gradient")
        val stops=children(one(n,"gsLst")).map { stop ->
            require(stop.localName=="gs")
            val pos=percentage(attr(stop,"pos"))
            require(pos in 0.0..1.0)
            val c=children(stop).singleOrNull() ?: throw IOException("Missing gradient stop color")
            Stop(pos.toFloat(),PptxTableStyle.colorNode(c,theme,placeholder))
        }
        require(stops.size in 2..64 && stops.zipWithNext().all { (a,b)->a.fraction<b.fraction })
        return Fill.Linear(stops,angle(attr(lin,"ang")),flag(attr(lin,"scaled"),true))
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
            is Fill.Linear -> {
                paint.color=0xff000000.toInt()
                val e=endpoints(bounds.left,bounds.top,bounds.width(),bounds.height(),fill.angle,fill.scaled)
                paint.shader=LinearGradient(e[0],e[1],e[2],e[3],fill.stops.map { it.color }.toIntArray(),
                    fill.stops.map { it.fraction }.toFloatArray(),Shader.TileMode.CLAMP)
            }
        }
        canvas.drawRect(bounds,paint)
    }
}
