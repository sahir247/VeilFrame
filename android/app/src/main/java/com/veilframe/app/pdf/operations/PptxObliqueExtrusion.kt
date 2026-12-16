package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import org.w3c.dom.Node
import java.io.IOException
import kotlin.math.sqrt

/** Bounded legacy oblique extrusion subset. The front face remains in
 * the existing 2D coordinate system; no perspective, bevel or lighting
 * simulation is implied by this renderer. */
internal object PptxObliqueExtrusion {
    data class Spec(val dx: Float,val dy: Float,val color: Int,
        val contourWidth: Float=0f,val contourColor: Int=color)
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
    fun parse(scene: Node?,shape: Node?,theme: (String)->Int?,scale: Float,fill: Int?,placeholder: Int?=null): Spec? {
        if(shape==null) return null
        fun attr(n: Node?,key: String)=PptxTableStyle.attr(n,key)
        fun one(n: Node?,key: String)=PptxTableStyle.one(n,key)
        fun coordinate(n: Node,key: String): Long {
            val raw=attr(n,key) ?: return 0
            return raw.toLongOrNull() ?: throw IOException("Invalid 3D coordinate")
        }
        val depth=coordinate(shape,"extrusionH")
        val contour=coordinate(shape,"contourW")
        require(depth in 0..1270000L && contour in 0..1270000L && scale.isFinite() && scale>0f)
        // Explicit zero bevels carry no surface; absent dimensions use
        // schema defaults, so an empty bevel element is not treated as zero.
        fun nonzeroBevel(name: String): Boolean=one(shape,name)?.let {
            attr(it,"w")?.toLongOrNull()!=0L || attr(it,"h")?.toLongOrNull()!=0L
        } ?: false
        if(coordinate(shape,"z")!=0L || nonzeroBevel("bevelT") || nonzeroBevel("bevelB"))
            throw IOException("Unsupported 3D bevel or depth offset")
        if(depth==0L && contour==0L) return null
        val camera=one(scene,"camera") ?: throw IOException("Missing extrusion camera")
        val rotation=one(camera,"rot")
        if(listOf("lat","lon","rev").any { attr(rotation,it)?.let { raw -> raw.toIntOrNull()!=0 }==true } ||
            attr(camera,"zoom")?.let { it !in setOf("100000","100%") }==true)
            throw IOException("Unsupported explicit extrusion camera rotation or zoom")
        val (x,y)=direction(attr(camera,"prst") ?: throw IOException("Missing 3D camera preset"))
        fun resolvedColor(name: String,default: Int?): Int {
            val wrapper=one(shape,name)
            return if(wrapper==null) default ?: throw IOException("Missing 3D "+name)
            else PptxTableStyle.colorNode(PptxTableStyle.children(wrapper).singleOrNull()
                ?: throw IOException("Invalid 3D "+name),theme,placeholder)
        }
        val color=if(depth>0) resolvedColor("extrusionClr",fill) else fill ?: 0
        val contourColor=if(contour>0) resolvedColor("contourClr",fill) else color
        val pixels=(depth/12700f*scale).also { require(it.isFinite() && it in 0f..256f) }
        val contourWidth=(contour/12700f*scale).also { require(it.isFinite() && it in 0f..128f) }
        return Spec(x*pixels,y*pixels,color,contourWidth,contourColor)
    }

    /** Sweep closed contour edges into one union, so translucent extrusion
     * surfaces are not darkened by repeated overlapping quads. */
    internal fun sideInk(face: Path,spec: Spec): Path {
        val result=Path()
        if(face.isEmpty || (spec.dx==0f && spec.dy==0f)) return result
        val measure=PathMeasure(face,false)
        var contours=0
        var totalLength=0f
        do {
            val length=measure.length
            require(measure.isClosed && length.isFinite() && length>0f && ++contours<=128)
            totalLength+=length
            require(totalLength<=32768f) { "Extrusion contour length budget exceeded" }
        } while(measure.nextContour())
        // Path.approximate preserves line vertices and adaptively subdivides
        // curves. Fixed arc-length samples cut across polygon corners.
        val points=face.approximate(0.25f)
        require(points.size in 6..6144 && points.size%3==0 && points.all { it.isFinite() }) {
            "Extrusion approximation budget exceeded"
        }
        fun union(part: Path) {
            if(result.isEmpty) result.set(part)
            else if(!result.op(part,Path.Op.UNION)) throw IOException("Cannot combine extrusion side geometry")
        }
        var segments=0
        for(i in 3 until points.size step 3) {
            val x=points[i-2];val y=points[i-1]
            val nx=points[i+1];val ny=points[i+2]
            // Equal fractions with different coordinates represent a move,
            // not a drawable connector between disjoint contours.
            if(points[i]==points[i-3] || (x==nx && y==ny)) continue
            require(++segments<=2048)
            union(Path().apply {
                moveTo(x,y);lineTo(nx,ny);lineTo(nx+spec.dx,ny+spec.dy)
                lineTo(x+spec.dx,y+spec.dy);close()
            })
        }
        union(Path(face).apply { offset(spec.dx,spec.dy) })
        if(!result.op(face,Path.Op.DIFFERENCE)) throw IOException("Cannot isolate extrusion side geometry")
        return result
    }

    /** Flat front-face contour for the admitted legacy oblique subset.
     * The inward band is clipped to the original face; full material and
     * side-surface contour lighting is not modeled. */
    fun drawContour(canvas: Canvas,face: Path,spec: Spec) {
        if(spec.contourWidth<=0f || face.isEmpty) return
        require(spec.contourWidth.isFinite() && spec.contourWidth<=128f)
        val save=canvas.save()
        try {
            canvas.clipPath(face)
            canvas.drawPath(face,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color=spec.contourColor
                style=Paint.Style.STROKE
                strokeWidth=spec.contourWidth*2f
                strokeJoin=Paint.Join.ROUND
            })
        } finally { canvas.restoreToCount(save) }
    }

    fun draw(canvas: Canvas,face: Path,spec: Spec) {
        val ink=sideInk(face,spec)
        if(!ink.isEmpty) canvas.drawPath(ink,Paint(Paint.ANTI_ALIAS_FLAG).apply { color=spec.color })
    }
}
