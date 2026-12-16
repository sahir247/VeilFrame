package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.w3c.dom.Node
import java.io.IOException
import kotlin.math.*

/** Convex, opaque rectangular 3D mesh renderer. Camera calibration and
 * illumination are approximations, not a Microsoft Office rendering oracle.
 * Legacy oblique shapes retain their separate vector sweep path. */
internal object PptxProjectedShape3d {
    data class V(val x: Double,val y: Double,val z: Double) {
        operator fun plus(b: V)=V(x+b.x,y+b.y,z+b.z)
        operator fun minus(b: V)=V(x-b.x,y-b.y,z-b.z)
        operator fun times(k: Double)=V(x*k,y*k,z*k)
        fun dot(b: V)=x*b.x+y*b.y+z*b.z
        fun cross(b: V)=V(y*b.z-z*b.y,z*b.x-x*b.z,x*b.y-y*b.x)
        fun unit(): V {
            val length=sqrt(dot(this))
            require(length.isFinite() && length>1e-12)
            return this*(1.0/length)
        }
    }
    data class Camera(val latitude: Double,val longitude: Double,val roll: Double,
        val distance: Double?,val zoom: Double=1.0) {
        fun rotate(v: V): V {
            // DrawingML uses y-down screen axes and the order longitude,
            // latitude, then revolution. z is positive toward the viewer.
            val a=Math.toRadians(longitude);val b=Math.toRadians(latitude);val c=Math.toRadians(roll)
            val x=v.x*cos(a)-v.z*sin(a)
            val z=v.x*sin(a)+v.z*cos(a)
            val y=v.y*cos(b)+z*sin(b)
            val zz=z*cos(b)-v.y*sin(b)
            return V(x*cos(c)+y*sin(c),y*cos(c)-x*sin(c),zz)
        }
        fun project(v: V): Point {
            val d=distance
            val factor=if(d==null) zoom else {
                val gap=d-v.z
                require(gap.isFinite() && gap>=d*0.05) { "3D near plane exceeded" }
                zoom*d/gap
            }
            val x=v.x*factor;val y=v.y*factor
            require(x.isFinite() && y.isFinite() && abs(x)<=32768 && abs(y)<=32768)
            return Point(x,y)
        }
    }
    data class Point(val x: Double,val y: Double)
    data class Bevel(val width: Double,val height: Double,val rounded: Boolean=false)
    data class Light(val rig: String,val direction: V)
    data class Spec(val camera: Camera,val depth: Double,val front: Int,val side: Int,
        val top: Bevel?,val bottom: Bevel?,val material: String,val light: Light)
    data class Face(val vertices: List<Point>,val depth: Double,val color: Int)

    // Preset angles in degrees, as measured in the Office UI and reported
    // in the public tdf#70039 camera calibration. The projection model here
    // is independent. The last value is a reference distance in 1/100 mm.
    private data class Preset(val lat: Double,val lon: Double,val rev: Double=0.0,val distance: Double?=null)
    private fun preset(name: String): Preset?=when(name) {
        "orthographicFront" -> Preset(0.0,0.0)
        "isometricLeftUp" -> Preset(-35.0,45.0)
        "isometricLeftDown" -> Preset(35.0,45.0)
        "isometricRightUp" -> Preset(35.0,-45.0)
        "isometricRightDown" -> Preset(-35.0,-45.0)
        "isometricTopUp" -> Preset(-35.4,-45.3,60.2)
        "isometricTopDown" -> Preset(-35.4,45.3,299.8)
        "isometricBottomUp" -> Preset(35.4,45.3,60.2)
        "isometricBottomDown" -> Preset(35.4,-45.3,299.8)
        "isometricOffAxis1Left" -> Preset(18.0,64.0)
        "isometricOffAxis1Right" -> Preset(18.0,-26.0)
        "isometricOffAxis1Top" -> Preset(-58.7,-53.5,57.6)
        "isometricOffAxis2Left" -> Preset(18.0,26.0)
        "isometricOffAxis2Right" -> Preset(18.0,-64.0)
        "isometricOffAxis2Top" -> Preset(-58.7,53.5,302.4)
        "isometricOffAxis3Left" -> Preset(-18.0,64.0)
        "isometricOffAxis3Right" -> Preset(-18.0,-26.0)
        "isometricOffAxis3Bottom" -> Preset(58.7,-53.5,302.4)
        "isometricOffAxis4Left" -> Preset(-18.0,26.0)
        "isometricOffAxis4Right" -> Preset(-18.0,-64.0)
        "isometricOffAxis4Bottom" -> Preset(58.7,53.5,57.6)
        "perspectiveFront" -> Preset(0.0,0.0,distance=38451.0)
        "perspectiveLeft" -> Preset(0.0,20.0,distance=38451.0)
        "perspectiveRight" -> Preset(0.0,-20.0,distance=38451.0)
        "perspectiveAbove" -> Preset(-20.0,0.0,distance=38451.0)
        "perspectiveBelow" -> Preset(20.0,0.0,distance=38451.0)
        "perspectiveAboveLeftFacing" -> Preset(39.3,14.3,-18.9,38451.0)
        "perspectiveAboveRightFacing" -> Preset(39.3,-14.3,18.9,38451.0)
        "perspectiveContrastingLeftFacing" -> Preset(10.4,43.9,-3.6,38451.0)
        "perspectiveContrastingRightFacing" -> Preset(10.4,-43.9,3.6,38451.0)
        "perspectiveHeroicLeftFacing" -> Preset(-11.0,14.3,2.6,38451.0)
        "perspectiveHeroicRightFacing" -> Preset(-11.0,-14.3,-2.6,38451.0)
        "perspectiveHeroicExtremeLeftFacing" -> Preset(8.1,34.5,-2.9,18981.0)
        "perspectiveHeroicExtremeRightFacing" -> Preset(8.1,-34.5,2.9,18981.0)
        "perspectiveRelaxed" -> Preset(-50.4,0.0,distance=38451.0)
        "perspectiveRelaxedModerately" -> Preset(-35.2,0.0,distance=38451.0)
        else -> null
    }
    private fun attr(n: Node?,k: String)=PptxTableStyle.attr(n,k)
    private fun one(n: Node?,k: String)=PptxTableStyle.one(n,k)
    private fun degrees(raw: String): Double {
        val units=raw.toLongOrNull() ?: throw IOException("Invalid 3D angle")
        require(units in -21600000L..21600000L)
        return units/60000.0
    }
    private fun rotation(node: Node?): Triple<Double,Double,Double>? {
        val r=one(node,"rot") ?: return null
        fun read(k: String)=degrees(attr(r,k) ?: throw IOException("Missing 3D rotation component"))
        return Triple(read("lat"),read("lon"),read("rev"))
    }
    private fun coordinate(node: Node?,key: String,scale: Float,default: Long=0): Double {
        val emu=attr(node,key)?.let { it.toLongOrNull() ?: throw IOException("Invalid 3D coordinate") } ?: default
        require(emu in 0L..1270000L)
        val px=emu/12700.0*scale
        require(px.isFinite() && px in 0.0..256.0)
        return px
    }
    fun parse(scene: Node?,shape: Node?,theme: (String)->Int?,scale: Float,fill: Int,placeholder: Int?=null): Spec? {
        require(scale.isFinite() && scale>0f && (fill ushr 24)==255)
        val c=one(scene,"camera") ?: return null
        val name=attr(c,"prst") ?: throw IOException("Missing 3D camera preset")
        val p=preset(name) ?: return null
        require(one(scene,"backdrop")==null && coordinate(shape,"z",scale)==0.0 &&
            coordinate(shape,"contourW",scale)==0.0 && one(shape,"contourClr")==null)
        val rot=rotation(c)
        val lat=rot?.first ?: p.lat;val lon=rot?.second ?: p.lon;val roll=rot?.third ?: p.rev
        val zoom=attr(c,"zoom")?.let {
            if(it.endsWith("%")) it.dropLast(1).toDoubleOrNull()?.div(100.0)
            else it.toLongOrNull()?.div(100000.0)
        } ?: if(attr(c,"zoom")==null) 1.0 else throw IOException("Invalid camera zoom")
        require(zoom.isFinite() && zoom in .25..4.0)
        val fov=attr(c,"fov")?.let(::degrees)
        if(fov!=null) require(p.distance!=null && fov in 5.0..120.0)
        // A fixed reference image plane is used for the FOV override; it
        // is not a calibrated reproduction of the Office slide viewport.
        val distance=(if(fov==null) p.distance else 25000.0*tan(Math.toRadians(32.5))/tan(Math.toRadians(fov/2)))
            ?.let { it/100.0*72.0/25.4*scale }
        val depth=coordinate(shape,"extrusionH",scale)
        fun bevel(key: String): Bevel? {
            val n=one(shape,key) ?: return null
            val w=coordinate(n,"w",scale,76200L);val h=coordinate(n,"h",scale,76200L)
            if(w==0.0 && h==0.0) return null
            require(w>0 && h>0)
            val kind=attr(n,"prst") ?: "circle"
            if(kind !in setOf("angle","circle")) throw IOException("Unsupported projected bevel preset")
            return Bevel(w,h,kind=="circle")
        }
        val top=bevel("bevelT");val bottom=bevel("bevelB")
        if(name=="orthographicFront" && lat==0.0 && lon==0.0 && roll==0.0 &&
            zoom==1.0 && top==null && bottom==null) return null
        val side=one(shape,"extrusionClr")?.let {
            PptxTableStyle.colorNode(PptxTableStyle.children(it).singleOrNull()
                ?: throw IOException("Invalid extrusion color"),theme,placeholder)
        } ?: fill
        require((side ushr 24)==255)
        val material=attr(shape,"prstMaterial") ?: "warmMatte"
        if(material !in setOf("warmMatte","matte","plastic","metal"))
            throw IOException("Unsupported projected material")
        val rig=one(scene,"lightRig")
        val kind=attr(rig,"rig") ?: if(rig==null) "threePt" else throw IOException("Missing light rig")
        if(kind !in setOf("threePt","twoPt","balanced","soft","harsh","flat"))
            throw IOException("Unsupported projected light rig")
        val dir=attr(rig,"dir") ?: if(rig==null) "t" else throw IOException("Missing light direction")
        val angle=when(dir) {
            "t" -> 0.0;"tr" -> 45.0;"r" -> 90.0;"br" -> 135.0
            "b" -> 180.0;"bl" -> 225.0;"l" -> 270.0;"tl" -> 315.0
            else -> throw IOException("Invalid light direction")
        }
        val lr=rotation(rig)
        val direction=if(lr==null) {
            val rad=Math.toRadians(angle)
            V(sin(rad),-cos(rad),1.2).unit()
        } else Camera(lr.first,lr.second,lr.third,null).rotate(V(0.0,-1.0,1.2)).unit()
        return Spec(Camera(lat,lon,roll,distance,zoom),depth,fill,side,top,bottom,material,Light(kind,direction))
    }

    private fun lit(color: Int,normal: V,view: V,spec: Spec): Int {
        if(spec.light.rig=="flat") return color
        val key=spec.light.direction
        val diffuse=normal.dot(key).coerceAtLeast(0.0)
        val secondary=normal.dot(V(-key.x,-key.y,key.z).unit()).coerceAtLeast(0.0)
        val (ambient,main,fill)=when(spec.light.rig) {
            "harsh" -> Triple(.12,.88,0.0)
            "soft" -> Triple(.48,.34,.18)
            "balanced" -> Triple(.37,.40,.23)
            "twoPt" -> Triple(.22,.58,.20)
            else -> Triple(.27,.56,.17)
        }
        val gain=ambient+main*diffuse+fill*secondary
        val (amount,power)=when(spec.material) {
            "plastic" -> .28 to 20.0
            "metal" -> .42 to 12.0
            "matte" -> .025 to 8.0
            else -> .045 to 10.0
        }
        val halfway=key+view
        val specular=if(halfway.dot(halfway)<1e-12) 0.0
            else amount*normal.dot(halfway.unit()).coerceAtLeast(0.0).pow(power)
        fun channel(shift: Int): Int {
            val base=((color ushr shift) and 255)/255.0
            val linear=if(base<=.04045) base/12.92 else ((base+.055)/1.055).pow(2.4)
            val highlight=if(spec.material=="metal") linear else 1.0
            val value=(linear*gain+highlight*specular).coerceIn(0.0,1.0)
            val srgb=if(value<=.0031308) value*12.92 else 1.055*value.pow(1.0/2.4)-.055
            return (255*srgb).roundToInt().coerceIn(0,255)
        }
        return 0xff000000.toInt() or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /** Generate complete convex faces before drawing anything. Ring count,
     * extent, near plane, opacity and inset are bounded independently. */
    internal fun faces(spec: Spec,width: Double,height: Double): List<Face> {
        require(width.isFinite() && height.isFinite() && width in .1..8192.0 && height in .1..8192.0)
        require(spec.depth in 0.0..256.0)
        val rings=mutableListOf<List<V>>()
        val colors=mutableListOf<Int>()
        fun ring(inset: Double,z: Double): List<V> {
            val x=width/2-inset;val y=height/2-inset
            require(x>0.01 && y>0.01 && z.isFinite())
            return listOf(V(-x,-y,z),V(x,-y,z),V(x,y,z),V(-x,y,z))
        }
        fun add(inset: Double,z: Double,color: Int) {
            val next=ring(inset,z)
            if(rings.lastOrNull()!=next) {
                if(rings.isNotEmpty()) colors.add(color)
                rings.add(next)
            }
        }
        fun count(b: Bevel)=if(b.rounded) 6 else 1
        fun profile(b: Bevel,i: Int): Pair<Double,Double> {
            val t=i.toDouble()/count(b)
            return if(b.rounded) b.width*(1-sin(t*Math.PI/2)) to b.height*(1-cos(t*Math.PI/2))
                else b.width*(1-t) to b.height*t
        }
        val top=spec.top;val bottom=spec.bottom
        if(top==null) add(0.0,0.0,spec.front)
        else for(i in 0..count(top)) {
            val (inset,z)=profile(top,i)
            add(inset,-z,spec.front)
        }
        val start=(top?.height ?: 0.0)+spec.depth
        add(0.0,-start,spec.side)
        if(bottom!=null) for(i in count(bottom)-1 downTo 0) {
            val (inset,z)=profile(bottom,i)
            add(inset,-start-bottom.height+z,spec.side)
        }
        require(rings.size in 1..14)
        val transformed=rings.map { ring -> ring.map(spec.camera::rotate) }
        // Validate all vertices, including hidden ones, before output.
        transformed.flatten().forEach { spec.camera.project(it) }
        val result=mutableListOf<Face>()
        fun face(points: List<V>,color: Int) {
            val n=(points[1]-points[0]).cross(points[2]-points[0])
            if(n.dot(n)<1e-14) return
            val normal=n.unit()
            val center=points.reduce { a,b -> a+b }*(1.0/points.size)
            val view=spec.camera.distance?.let { (V(0.0,0.0,it)-center).unit() } ?: V(0.0,0.0,1.0)
            if(normal.dot(view)<=1e-8) return
            result.add(Face(points.map(spec.camera::project),center.z,lit(color,normal,view,spec)))
        }
        face(transformed.first(),spec.front)
        for(r in 0 until transformed.lastIndex) {
            val a=transformed[r];val b=transformed[r+1]
            for(i in 0..3) {
                val j=(i+1)%4
                face(listOf(a[i],b[i],b[j],a[j]),colors[r])
            }
        }
        if(transformed.size>1) face(transformed.last().asReversed(),spec.side)
        else if(result.isEmpty()) face(transformed.first().asReversed(),spec.front)
        require(result.isNotEmpty() && result.size<=54)
        return result.sortedBy { it.depth }
    }

    fun draw(canvas: Canvas,bounds: RectF,spec: Spec): Boolean {
        val faces=try { faces(spec,bounds.width().toDouble(),bounds.height().toDouble()) }
            catch(_: IllegalArgumentException) { return false }
        val paths=faces.map { face ->
            Path().apply {
                face.vertices.forEachIndexed { i,p ->
                    val x=(p.x+bounds.centerX()).toFloat();val y=(p.y+bounds.centerY()).toFloat()
                    if(i==0) moveTo(x,y) else lineTo(x,y)
                }
                close()
            }
        }
        // A union undercoat prevents transparent antialias seams between
        // neighboring opaque faces. No layer is drawn if geometry fails.
        val silhouette=Path(paths.first())
        for(path in paths.drop(1)) if(!silhouette.op(path,Path.Op.UNION)) return false
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color=spec.side
        canvas.drawPath(silhouette,paint)
        for(i in paths.indices) {
            paint.color=faces[i].color
            canvas.drawPath(paths[i],paint)
        }
        return true
    }
}
