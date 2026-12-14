package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import org.w3c.dom.Node
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.sqrt

/** Bounded legacy oblique extrusion subset. The front face remains in
 * the existing 2D coordinate system; no perspective, bevel or lighting
 * simulation is implied by this renderer. */
internal object PptxObliqueExtrusion {
    data class Spec(val dx: Float,val dy: Float,val color: Int)
    internal fun direction(camera: String): Pair<Float,Float> {
        val d=(1.0/sqrt(2.0)).toFloat()
        return when(camera) {
            "orthographicFront","legacyObliqueFront" -> 0f to 0f
            "legacyObliqueTopLeft" -> d to d
            "legacyObliqueTop" -> 0f to 1f
            "legacyObliqueTopRight" -> -d to d
            "legacyObliqueLeft" -> 1f to 0f
            "legacyObliqueRight" -> -1f to 0f
            "legacyObliqueBottomLeft" -> d to -d
            "legacyObliqueBottom" -> 0f to -1f
            "legacyObliqueBottomRight" -> -d to -d
            else -> throw IOException("Unsupported 3D camera projection: "+camera)
        }
    }
    fun parse(scene: Node?,shape: Node?,theme: (String)->Int?,scale: Float,fill: Int?): Spec? {
        if(shape==null) return null
        fun attr(n: Node?,key: String)=PptxTableStyle.attr(n,key)
        fun one(n: Node?,key: String)=PptxTableStyle.one(n,key)
        fun coordinate(n: Node,key: String): Long {
            val raw=attr(n,key) ?: return 0
            return raw.toLongOrNull() ?: throw IOException("Invalid 3D coordinate")
        }
        val depth=coordinate(shape,"extrusionH")
        require(depth in 0..1270000L && scale.isFinite() && scale>0f)
        if(depth==0L) return null
        if(coordinate(shape,"z")!=0L || coordinate(shape,"contourW")!=0L ||
            one(shape,"bevelT")!=null || one(shape,"bevelB")!=null)
            throw IOException("Unsupported 3D bevel, contour or depth offset")
        val camera=one(scene,"camera") ?: throw IOException("Missing extrusion camera")
        val rotation=one(camera,"rot")
        if(listOf("lat","lon","rev").any { attr(rotation,it)?.toIntOrNull()?.let { v -> v!=0 }==true } ||
            attr(camera,"zoom")?.let { it !in setOf("100000","100%") }==true)
            throw IOException("Unsupported explicit extrusion camera rotation or zoom")
        val (x,y)=direction(attr(camera,"prst") ?: throw IOException("Missing 3D camera preset"))
        val wrapper=one(shape,"extrusionClr")
        val color=if(wrapper==null) fill ?: throw IOException("Missing extrusion color")
            else PptxTableStyle.colorNode(PptxTableStyle.children(wrapper).singleOrNull()
                ?: throw IOException("Invalid extrusion color"),theme)
        val pixels=(depth/12700f*scale).also { require(it.isFinite() && it in 0f..256f) }
        return Spec(x*pixels,y*pixels,color)
    }

    /** Sweep closed contour edges into one union, so translucent extrusion
     * surfaces are not darkened by repeated overlapping quads. */
    internal fun sideInk(face: Path,spec: Spec): Path {
        val result=Path()
        if(face.isEmpty || (spec.dx==0f && spec.dy==0f)) return result
        val measure=PathMeasure(face,false)
        var segments=0
        val previous=FloatArray(2);val next=FloatArray(2)
        fun union(part: Path) {
            if(result.isEmpty) result.set(part)
            else if(!result.op(part,Path.Op.UNION)) throw IOException("Cannot combine extrusion side geometry")
        }
        do {
            val length=measure.length
            require(measure.isClosed && length.isFinite() && length>0f)
            val count=ceil(length/4f).toInt().coerceAtLeast(4)
            require(count<=512 && segments+count<=1024) { "Extrusion contour budget exceeded" }
            segments+=count
            require(measure.getPosTan(0f,previous,null))
            for(i in 1..count) {
                require(measure.getPosTan(length*i/count,next,null))
                val side=Path().apply {
                    moveTo(previous[0],previous[1]);lineTo(next[0],next[1])
                    lineTo(next[0]+spec.dx,next[1]+spec.dy)
                    lineTo(previous[0]+spec.dx,previous[1]+spec.dy);close()
                }
                union(side)
                previous[0]=next[0];previous[1]=next[1]
            }
        } while(measure.nextContour())
        union(Path(face).apply { offset(spec.dx,spec.dy) })
        if(!result.op(face,Path.Op.DIFFERENCE)) throw IOException("Cannot isolate extrusion side geometry")
        return result
    }

    fun draw(canvas: Canvas,face: Path,spec: Spec) {
        val ink=sideInk(face,spec)
        if(!ink.isEmpty) canvas.drawPath(ink,Paint(Paint.ANTI_ALIAS_FLAG).apply { color=spec.color })
    }
}
