package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import org.w3c.dom.Node
import java.io.IOException
import kotlin.math.*

/** Convex, opaque single-contour 3D mesh renderer. Camera calibration and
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
    data class Bevel(val width: Double,val height: Double,val rounded: Boolean=false,
        val preset: String=if(rounded) "circle" else "angle")
    data class Light(val rig: String,val direction: V)
    data class Spec(val camera: Camera,val depth: Double,val front: Int,val side: Int,
        val top: Bevel?,val bottom: Bevel?,val material: String,val light: Light)
    data class Face(val vertices: List<Point>,val depth: Double,val color: Int,val front: Boolean=false)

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
        require(scale.isFinite() && scale>0f && (fill ushr 24)>0)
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
            if(kind !in setOf("angle","circle","artDeco","coolSlant","cross","riblet",
                "convex","divot","hardEdge","relaxedInset","slope","softRound"))
                throw IOException("Unsupported projected bevel preset")
            return Bevel(w,h,kind=="circle",kind)
        }
        val top=bevel("bevelT");val bottom=bevel("bevelB")
         val side=one(shape,"extrusionClr")?.let {
            PptxTableStyle.colorNode(PptxTableStyle.children(it).singleOrNull()
                ?: throw IOException("Invalid extrusion color"),theme,placeholder)
        } ?: fill
        val material=attr(shape,"prstMaterial") ?: "warmMatte"
        if(material !in setOf("warmMatte","matte","plastic","metal","legacyMatte","legacyPlastic",
            "legacyMetal","legacyWireframe","powder","dkEdge","softEdge","flat","softmetal","clear","translucentPowder"))
            throw IOException("Unsupported projected material")
        val rig=one(scene,"lightRig")
        val kind=attr(rig,"rig") ?: if(rig==null) "threePt" else throw IOException("Missing light rig")
        if(kind !in setOf("threePt","twoPt","balanced","soft","harsh","flat","flood","contrasting",
            "morning","sunrise","sunset","chilly","freezing","glow","brightRoom") &&
            !kind.matches(Regex("legacy(Flat|Normal|Harsh)[1-4]")))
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
        // Legacy light configurations use four azimuth variants.
        val adjusted=if(kind.startsWith("legacy")) {
            val turn=(kind.last().digitToInt()-1)*90.0
            Camera(0.0,0.0,turn,null).rotate(direction)
        } else direction
        val spec=Spec(Camera(lat,lon,roll,distance,zoom),depth,fill,side,top,bottom,material,Light(kind,adjusted))
        if(name=="orthographicFront" && lat==0.0 && lon==0.0 && roll==0.0 &&
            zoom==1.0 && top==null && bottom==null && !transparent(spec) && material!="legacyWireframe") return null
        if(transparent(spec) && top==null && bottom==null && depth<=0) return null
        return spec
    }

    // These coefficients are an independent bounded lighting model,
    // not recovered Office shader constants. Preserve authored opacity;
    // clear and powder presets use an explicitly approximate transmission.
    private fun transparent(spec: Spec)= (spec.front ushr 24)!=255 ||
        (spec.side ushr 24)!=255 || spec.material in setOf("clear","translucentPowder")

    internal fun lit(color: Int,normal: V,view: V,spec: Spec): Int {
        val opacity=when(spec.material) {
            "clear" -> .28
            "translucentPowder" -> .64
            else -> 1.0
        }
        val alpha=((color ushr 24)*opacity).roundToInt().coerceIn(0,255)
        if(spec.light.rig=="flat" || spec.material=="flat") return (color and 0xffffff) or (alpha shl 24)
        val key=spec.light.direction
        val diffuse=normal.dot(key).coerceAtLeast(0.0)
        val secondary=normal.dot(V(-key.x,-key.y,key.z).unit()).coerceAtLeast(0.0)
        val rim=(1.0-normal.dot(view).coerceIn(0.0,1.0)).pow(2)
        val rig=spec.light.rig
        val (ambient,main,fill)=when {
            rig=="harsh" || rig.startsWith("legacyHarsh") -> Triple(.12,.88,0.0)
            rig=="soft" -> Triple(.48,.34,.18)
            rig=="balanced" -> Triple(.37,.40,.23)
            rig=="twoPt" -> Triple(.22,.58,.20)
            rig.startsWith("legacyFlat") -> Triple(.72,.28,0.0)
            rig.startsWith("legacyNormal") -> Triple(.28,.72,0.0)
            rig=="flood" -> Triple(.62,.30,.18)
            rig=="contrasting" -> Triple(.07,.90,.03)
            rig=="morning" -> Triple(.39,.52,.15)
            rig=="sunrise" -> Triple(.24,.68,.10)
            rig=="sunset" -> Triple(.17,.63,.12)
            rig=="chilly" -> Triple(.34,.55,.16)
            rig=="freezing" -> Triple(.45,.45,.20)
            rig=="glow" -> Triple(.48,.42,.16)
            rig=="brightRoom" -> Triple(.62,.43,.20)
            else -> Triple(.27,.56,.17)
        }
        val tint=when(rig) {
            "morning" -> doubleArrayOf(1.05,1.0,.90)
            "sunrise" -> doubleArrayOf(1.15,.86,.66)
            "sunset" -> doubleArrayOf(1.15,.72,.48)
            "chilly" -> doubleArrayOf(.82,.94,1.10)
            "freezing" -> doubleArrayOf(.68,.88,1.16)
            else -> doubleArrayOf(1.0,1.0,1.0)
        }
        val gain=ambient+main*diffuse+fill*secondary
        val (amount,power)=when(spec.material) {
            "plastic","legacyPlastic" -> .28 to 20.0
            "metal","legacyMetal" -> .42 to 12.0
            "softmetal" -> .30 to 6.0
            "matte","legacyMatte" -> .025 to 8.0
            "powder","translucentPowder" -> .035 to 3.0
            "clear" -> .60 to 48.0
            "softEdge" -> .10 to 6.0
            "dkEdge" -> .13 to 12.0
            else -> .045 to 10.0
        }
        val halfway=key+view
        val specular=if(halfway.dot(halfway)<1e-12 || diffuse<=0) 0.0
            else amount*normal.dot(halfway.unit()).coerceAtLeast(0.0).pow(power)
        val edge=when(spec.material) {
            "dkEdge" -> 1-.65*rim
            "softEdge" -> 1-.25*rim
            else -> 1.0
        }
        fun channel(shift: Int,index: Int): Int {
            val base=((color ushr shift) and 255)/255.0
            val linear=if(base<=.04045) base/12.92 else ((base+.055)/1.055).pow(2.4)
            val highlight=if(spec.material in setOf("metal","legacyMetal","softmetal")) linear else 1.0
            val value=((linear*gain*tint[index]+highlight*specular)*edge).coerceIn(0.0,1.0)
            val srgb=if(value<=.0031308) value*12.92 else 1.055*value.pow(1.0/2.4)-.055
            return (255*srgb).roundToInt().coerceIn(0,255)
        }
        return (alpha shl 24) or (channel(16,0) shl 16) or (channel(8,1) shl 8) or channel(0,2)
    }

    private fun cross(a: Point,b: Point,c: Point)=(b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x)
    private fun length(a: Point,b: Point)=hypot(b.x-a.x,b.y-a.y)

    /** Do not replace a concave or self-intersecting contour by its hull.
     * Validate winding, every edge half-plane, and the original ordering. */
    internal fun convexPolygon(input: List<Point>): List<Point> {
        require(input.size in 3..129 && input.all {
            it.x.isFinite() && it.y.isFinite() && abs(it.x)<=8192 && abs(it.y)<=8192
        })
        val points=mutableListOf<Point>()
        for(p in input) if(points.isEmpty() || length(points.last(),p)>1e-6) points.add(p)
        if(points.size>1 && length(points.first(),points.last())<=1e-6) points.removeAt(points.lastIndex)
        require(points.size in 3..128)
        // Remove only vertices lying on the segment between their neighbors.
        // Reversals are not collinear simplifications.
        var changed=true
        while(changed && points.size>3) {
            changed=false
            for(i in points.indices) {
                val a=points[(i+points.size-1)%points.size];val b=points[i];val c=points[(i+1)%points.size]
                if(abs(cross(a,b,c))<=1e-6*length(a,c) &&
                    (b.x-a.x)*(b.x-c.x)+(b.y-a.y)*(b.y-c.y)<=0.0) {
                    points.removeAt(i);changed=true;break
                }
            }
        }
        val area=points.indices.sumOf { i ->
            val a=points[i];val b=points[(i+1)%points.size];a.x*b.y-a.y*b.x
        }
        require(abs(area)>1e-6)
        val polygon=if(area>0) points.toList() else points.asReversed().toList()
        for(i in polygon.indices) {
            val a=polygon[i];val b=polygon[(i+1)%polygon.size];val c=polygon[(i+2)%polygon.size]
            val edge=length(a,b)
            require(edge>1e-6 && cross(a,b,c)>1e-7*edge) { "Nonconvex or degenerate 3D contour" }
            require(polygon.all { cross(a,b,it)>=-1e-6*edge }) { "Nonconvex or self-intersecting 3D contour" }
            require(polygon.indices.none { j -> j!=i && length(a,polygon[j])<=1e-6 }) { "Repeated 3D vertex" }
        }
        return polygon
    }

    /** Offset every supporting edge inward by the authored bevel width.
     * Refuse collapsed or reversed rings instead of clamping vertices. */
    internal fun insetPolygon(polygon: List<Point>,inset: Double): List<Point> {
        require(inset.isFinite() && inset>=0.0 && inset<=256.0)
        if(inset==0.0) return polygon
        fun normal(a: Point,b: Point): Point {
            val len=length(a,b)
            return Point((a.y-b.y)/len,(b.x-a.x)/len)
        }
        val normals=polygon.indices.map { normal(polygon[it],polygon[(it+1)%polygon.size]) }
        val ring=polygon.indices.map { i ->
            val a=normals[(i+polygon.size-1)%polygon.size];val b=normals[i]
            val denominator=1+a.x*b.x+a.y*b.y
            require(denominator>1e-8)
            val p=polygon[i]
            Point(p.x+(a.x+b.x)*inset/denominator,p.y+(a.y+b.y)*inset/denominator)
        }
        // Preserve one-to-one vertex correspondence across every mesh ring.
        val checked=convexPolygon(ring)
        require(checked==ring) { "Collapsed bevel ring" }
        for(i in polygon.indices) {
            val p=polygon[i];val n=normals[i]
            require(ring.all { (it.x-p.x)*n.x+(it.y-p.y)*n.y>=inset-1e-5 }) { "Bevel exceeds shape inradius" }
        }
        return ring
    }

    private fun pathPoints(path: Path,bounds: RectF): List<Point> {
        val measure=PathMeasure(path,false)
        require(measure.isClosed && measure.length.isFinite() && measure.length in .1f..32768f &&
            !measure.nextContour()) { "3D shape requires one closed contour" }
        val tolerance=(maxOf(bounds.width(),bounds.height())/512f).coerceIn(.15f,1f)
        val approximation=path.approximate(tolerance)
        require(approximation.size in 9..387 && approximation.size%3==0 &&
            approximation.all { it.isFinite() })
        val points=(approximation.indices step 3).map { i ->
            Point((approximation[i+1]-bounds.centerX()).toDouble(),(approximation[i+2]-bounds.centerY()).toDouble())
        }
        return points
    }

    internal fun pathPolygon(path: Path,bounds: RectF): List<Point> = convexPolygon(pathPoints(path,bounds))

    internal fun faces(spec: Spec,width: Double,height: Double): List<Face> {
        require(width.isFinite() && height.isFinite() && width in .1..8192.0 && height in .1..8192.0)
        val x=width/2;val y=height/2
        return polygonFaces(spec,listOf(Point(-x,-y),Point(x,-y),Point(x,y),Point(-x,y)))
    }

    /** Office-published normalized bevel curves (MS-OI29500
     * 2.1.1316). Sample their control polygons, normalize the height
     * independently, and reverse from front cap to outer extrusion wall.
     * Nonmonotone profiles use a separate depth-tested mesh path. */
    internal fun bevelProfile(b: Bevel): List<Point> {
        require(b.width.isFinite() && b.height.isFinite() && b.width in 0.0..256.0 &&
            b.height in 0.0..256.0 && b.width>0 && b.height>0)
        val p=mutableListOf(Point(0.0,0.0))
        fun line(x: Double,y: Double) { p.add(Point(x,y)) }
        fun cubic(x1: Double,y1: Double,x2: Double,y2: Double,x3: Double,y3: Double) {
            val start=p.last()
            // Subdivide each published segment uniformly, retaining all
            // authored line endpoints and both curve endpoints.
            for(i in 1..6) {
                val t=i/6.0;val u=1-t
                val a=u*u*u;val c=3*u*u*t;val d=3*u*t*t;val e=t*t*t
                p.add(Point(a*start.x+c*x1+d*x2+e*x3,a*start.y+c*y1+d*y2+e*y3))
            }
        }
        fun quadratic(x1: Double,y1: Double,x2: Double,y2: Double) {
            val start=p.last()
            for(i in 1..6) {
                val t=i/6.0;val u=1-t
                p.add(Point(u*u*start.x+2*u*t*x1+t*t*x2,u*u*start.y+2*u*t*y1+t*t*y2))
            }
        }
        when(b.preset) {
            "angle" -> line(1.0,1.0)
            "circle" -> cubic(0.0,.55627,.44373,1.0,1.0,1.0)
            "artDeco" -> {
                cubic(0.0,.184095,.149238,.333333,.333333,.333333)
                cubic(.333333,.701523,.631810,1.0,1.0,1.0)
            }
            "coolSlant" -> {
                cubic(0.0,.138122,0.0,.2,.271356,.775535)
                cubic(.377654,1.0,.519455,1.0,.583589,1.0)
            }
            "cross" -> {
                cubic(0.0,.05563,.04437,.1,.1,.1)
                line(.4,.1)
                cubic(.45563,.1,.5,.14437,.5,.2)
                line(.5,.9)
                cubic(.5,.95563,.54437,1.0,.6,1.0)
            }
            "riblet" -> {
                cubic(0.0,.238519,.132047,.500741,.357567,.731852)
                cubic(.513167,.891311,.563798,.912593,.735905,.912593)
                line(.873887,.912593)
                cubic(.956973,.912593,.878338,1.0,1.0,1.0)
            }
            "convex" -> {
                cubic(0.0,.070820,.0297458,.1,.101416,.1)
                cubic(.501416,.1,.9,.7,.901416,.899999)
                cubic(.9,.971670,.933430,1.0,1.0,1.0)
            }
            "divot" -> {
                cubic(0.0,.236604,.119276,.607024,.263046,.760235)
                cubic(.361098,.864726,.457934,.909567,.537806,.925082)
                cubic(.559245,.929246,.567625,.897930,.542066,.845567)
                cubic(.484073,.726757,.477103,.393693,.551651,.393693)
                line(.899894,.393693)
                cubic(.991480,.393693,.958466,.746659,.907348,.779629)
                line(.879394,.797658)
                cubic(.845545,.819489,.848775,.954172,.874334,.971627)
                quadratic(.915883,1.0,1.0,1.0)
            }
            "hardEdge" -> {
                quadratic(0.0,.092437,.042353,.305322)
                line(.170124,.947558)
                cubic(.177203,.983142,.2,1.0,.268235,.998599)
                line(.614118,.998599)
                cubic(.647059,.998599,.656471,.987395,.663529,.969188)
                cubic(.687006,.908633,.802353,.822129,1.0,.822129)
            }
            "relaxedInset" -> {
                cubic(0.0,.367,.124605,.820,.507899,1.0)
                cubic(.724115,.737,.790455,.640,1.0,.640)
            }
            "slope" -> {
                quadratic(0.0,.125,.025,.25)
                line(.125,.75)
                cubic(.175,1.0,.25,1.0,.375,1.0)
                line(.5,1.0)
                cubic(.625,1.0,.7,1.0,.75,.75)
                line(.875,.125)
                cubic(.9,.01,.98,.01,1.0,.01)
            }
            "softRound" -> {
                cubic(0.0,.47750,.0968736,1.0,.156301,1.0)
                cubic(.264179,1.0,.376919,.33333,1.0,.33333)
            }
            else -> throw IllegalArgumentException("Unsupported bevel curve")
        }
        val extent=p.last().x
        require(extent>0 && p.size<=64 && p.all { it.x.isFinite() && it.y.isFinite() &&
            it.x in -1e-9..1.000000001 && it.y in -1e-9..1.000000001 })
        // Nonmonotone profiles are not clamped or reordered. The depth
        // renderer handles their overhangs and self-occlusion.
        return p.asReversed().map { Point(it.y.coerceIn(0.0,1.0)*b.width,(1-it.x/extent)*b.height) }
    }

    private data class RingMesh(val rings: List<List<V>>,val colors: List<Int>)
    private fun needsDepthBevel(spec: Spec): Boolean = listOfNotNull(spec.top,spec.bottom).any {
        bevelProfile(it).zipWithNext().any { (a,b) -> b.x>a.x+1e-8 || b.y<a.y-1e-8 }
    }

    /** Every ring is constructed before drawing. For an overhanging
     * profile the ring order follows the published curve, not z sorting. */
    private fun ringMesh(spec: Spec,polygon: List<Point>): RingMesh {
        require(spec.depth in 0.0..256.0)
        val rings=mutableListOf<List<V>>()
        val colors=mutableListOf<Int>()
        fun add(inset: Double,z: Double,color: Int) {
            require(z.isFinite() && abs(z)<=768.0)
            val next=insetPolygon(polygon,inset).map { V(it.x,it.y,z) }
            if(rings.lastOrNull()!=next) {
                if(rings.isNotEmpty()) colors.add(color)
                rings.add(next)
            }
        }
        val top=spec.top;val bottom=spec.bottom
        if(top==null) add(0.0,0.0,spec.front)
        else for(p in bevelProfile(top)) add(p.x,-p.y,spec.front)
        val start=(top?.height ?: 0.0)+spec.depth
        add(0.0,-start,spec.side)
        if(bottom!=null) for(p in bevelProfile(bottom).asReversed().drop(1))
            add(p.x,-start-bottom.height+p.y,spec.side)
        require(rings.size in 1..128 && (rings.size-1)*polygon.size<=4096)
        return RingMesh(rings,colors)
    }

    /** Build and validate the complete convex mesh before drawing. */
    internal fun polygonFaces(spec: Spec,outline: List<Point>): List<Face> {
        require(!needsDepthBevel(spec)) { "Overhanging bevel requires depth rendering" }
        val polygon=convexPolygon(outline)
        val mesh=ringMesh(spec,polygon)
        val rings=mesh.rings;val colors=mesh.colors
        val transformed=rings.map { ring -> ring.map(spec.camera::rotate) }
        // Validate all vertices, including hidden ones, before output.
        transformed.flatten().forEach { spec.camera.project(it) }
        val result=mutableListOf<Face>()
        fun face(points: List<V>,color: Int,front: Boolean=false) {
            val n=(points[1]-points[0]).cross(points[2]-points[0])
            if(n.dot(n)<1e-14) return
            val normal=n.unit()
            val center=points.reduce { a,b -> a+b }*(1.0/points.size)
            val view=spec.camera.distance?.let { (V(0.0,0.0,it)-center).unit() } ?: V(0.0,0.0,1.0)
            if(normal.dot(view)<=1e-8) return
            result.add(Face(points.map(spec.camera::project),center.z,lit(color,normal,view,spec),front))
        }
        face(transformed.first(),spec.front,true)
        for(r in 0 until transformed.lastIndex) {
            val a=transformed[r];val b=transformed[r+1]
            for(i in polygon.indices) {
                val j=(i+1)%polygon.size
                face(listOf(a[i],b[i],b[j],a[j]),colors[r])
            }
        }
        if(transformed.size>1) face(transformed.last().asReversed(),spec.side)
        else if(result.isEmpty()) face(transformed.first().asReversed(),spec.front)
        require(result.isNotEmpty() && result.size<=4098)
        return result.sortedBy { it.depth }
    }

    /** Ear clipping of a simple contour. Validate nonadjacent segments
     * before triangulation; neither a convex hull nor a fan is equivalent
     * for a concave outline. The returned indices reference normalized
     * winding, never a newly invented hull. */
    internal data class Triangulation(val points: List<Point>,val triangles: List<List<Int>>)

    internal fun triangulate(input: List<Point>): Triangulation {
        require(input.size in 3..129 && input.all {
            it.x.isFinite() && it.y.isFinite() && abs(it.x)<=8192 && abs(it.y)<=8192
        })
        val p=mutableListOf<Point>()
        for(v in input) if(p.isEmpty() || length(p.last(),v)>1e-6) p.add(v)
        if(p.size>1 && length(p.first(),p.last())<=1e-6) p.removeAt(p.lastIndex)
        require(p.size in 3..128)
        var changed=true
        while(changed && p.size>3) {
            changed=false
            for(j in p.indices) {
                val a=p[(j+p.size-1)%p.size];val b=p[j];val c=p[(j+1)%p.size]
                if(abs(cross(a,b,c))<=1e-6*length(a,c) &&
                    (b.x-a.x)*(b.x-c.x)+(b.y-a.y)*(b.y-c.y)<=0.0) {
                    p.removeAt(j);changed=true;break
                }
            }
        }
        fun area(poly: List<Point>)=poly.indices.sumOf { j ->
            val a=poly[j];val b=poly[(j+1)%poly.size];a.x*b.y-a.y*b.x
        }
        val signed=area(p)
        require(abs(signed)>1e-6)
        val polygon=if(signed>0) p.toList() else p.asReversed().toList()
        fun intersects(a: Point,b: Point,c: Point,d: Point): Boolean {
            if(maxOf(a.x,b.x)<minOf(c.x,d.x)-1e-7 || maxOf(c.x,d.x)<minOf(a.x,b.x)-1e-7 ||
                maxOf(a.y,b.y)<minOf(c.y,d.y)-1e-7 || maxOf(c.y,d.y)<minOf(a.y,b.y)-1e-7) return false
            val ab=length(a,b);val cd=length(c,d)
            fun sign(v: Double,len: Double)=when {
                v>1e-7*len -> 1
                v< -1e-7*len -> -1
                else -> 0
            }
            return sign(cross(a,b,c),ab)*sign(cross(a,b,d),ab)<=0 &&
                sign(cross(c,d,a),cd)*sign(cross(c,d,b),cd)<=0
        }
        for(j in polygon.indices) {
            val a=polygon[j];val b=polygon[(j+1)%polygon.size]
            require(length(a,b)>1e-6)
            for(k in j+1 until polygon.size) {
                require(length(a,polygon[k])>1e-6)
                if(k==j+1 || j==0 && k==polygon.lastIndex) continue
                require(!intersects(a,b,polygon[k],polygon[(k+1)%polygon.size])) {
                    "Self-intersecting 3D contour"
                }
            }
            val c=polygon[(j+2)%polygon.size]
            require(abs(cross(a,b,c))>1e-7*length(a,b)) { "Degenerate contour turn" }
        }
        val live=polygon.indices.toMutableList()
        val triangles=mutableListOf<List<Int>>()
        while(live.size>3) {
            var ear=-1
            for(j in live.indices) {
                val ai=live[(j+live.size-1)%live.size];val bi=live[j];val ci=live[(j+1)%live.size]
                val a=polygon[ai];val b=polygon[bi];val c=polygon[ci]
                if(cross(a,b,c)<=1e-8) continue
                if(live.any { k -> k!=ai && k!=bi && k!=ci &&
                    cross(a,b,polygon[k])>=-1e-8 && cross(b,c,polygon[k])>=-1e-8 &&
                    cross(c,a,polygon[k])>=-1e-8 }) continue
                triangles.add(listOf(ai,bi,ci));ear=j;break
            }
            require(ear>=0) { "Cannot triangulate 3D contour" }
            live.removeAt(ear)
        }
        require(cross(polygon[live[0]],polygon[live[1]],polygon[live[2]])>1e-8)
        triangles.add(live.toList())
        val sum=triangles.sumOf { t -> cross(polygon[t[0]],polygon[t[1]],polygon[t[2]]) }
        require(abs(sum-abs(signed))<=maxOf(1e-6,abs(signed)*1e-8)) { "3D triangulation area mismatch" }
        return Triangulation(polygon,triangles)
    }

    internal data class ContourSet(val outer: Triangulation,val holes: List<List<Point>>)
    private fun signedArea(points: List<Point>)=points.indices.sumOf { i ->
        val a=points[i];val b=points[(i+1)%points.size];a.x*b.y-a.y*b.x
    }
    private fun contains(points: List<Point>,x: Double,y: Double): Boolean {
        var inside=false
        for(i in points.indices) {
            val a=points[i];val b=points[(i+1)%points.size]
            if((a.y>y)!=(b.y>y) && x<(b.x-a.x)*(y-a.y)/(b.y-a.y)+a.x) inside=!inside
        }
        return inside
    }

    /** Admit exactly one exterior and nonintersecting first-level holes.
     * Winding fill must have opposing hole orientation; even-odd fill
     * does not depend on orientation. Do not reinterpret disjoint islands. */
    internal fun contourSet(input: List<List<Point>>,evenOdd: Boolean): ContourSet {
        require(input.size in 1..8 && input.sumOf { it.size }<=256)
        val areas=input.map(::signedArea)
        val checked=input.map(::triangulate)
        val exterior=areas.indices.maxByOrNull { abs(areas[it]) }!!
        val outer=checked[exterior]
        fun touches(a: Point,b: Point,c: Point,d: Point): Boolean {
            if(maxOf(a.x,b.x)<minOf(c.x,d.x)-1e-7 || maxOf(c.x,d.x)<minOf(a.x,b.x)-1e-7 ||
                maxOf(a.y,b.y)<minOf(c.y,d.y)-1e-7 || maxOf(c.y,d.y)<minOf(a.y,b.y)-1e-7) return false
            fun sign(v: Double)=when { v>1e-7 -> 1;v< -1e-7 -> -1;else -> 0 }
            return sign(cross(a,b,c))*sign(cross(a,b,d))<=0 &&
                sign(cross(c,d,a))*sign(cross(c,d,b))<=0
        }
        fun separate(a: List<Point>,b: List<Point>) {
            for(i in a.indices) for(j in b.indices)
                require(!touches(a[i],a[(i+1)%a.size],b[j],b[(j+1)%b.size])) { "Touching 3D contours" }
        }
        val holes=mutableListOf<List<Point>>()
        for(i in checked.indices) if(i!=exterior) {
            val p=checked[i].points
            require(evenOdd || (areas[i]>0)!=(areas[exterior]>0)) { "Unsupported same-winding interior contour" }
            separate(outer.points,p)
            require(p.all { contains(outer.points,it.x,it.y) }) { "Disjoint 3D contour" }
            for(other in holes) {
                separate(other,p)
                require(!contains(other,p[0].x,p[0].y) && !contains(p,other[0].x,other[0].y)) {
                    "Nested 3D holes are unsupported"
                }
            }
            holes.add(p.asReversed())
        }
        return ContourSet(outer,holes)
    }

    /** Classify nonintersecting contours by actual fill transitions.
     * Redundant winding boundaries do not create artificial walls. */
    internal fun contourRegions(input: List<List<Point>>,evenOdd: Boolean): List<ContourSet> {
        require(input.size in 1..8 && input.sumOf { it.size }<=256)
        val areas=input.map(::signedArea)
        val checked=input.map(::triangulate)
        val points=checked.map { it.points }
        fun touches(a: Point,b: Point,c: Point,d: Point): Boolean {
            if(maxOf(a.x,b.x)<minOf(c.x,d.x)-1e-7 || maxOf(c.x,d.x)<minOf(a.x,b.x)-1e-7 ||
                maxOf(a.y,b.y)<minOf(c.y,d.y)-1e-7 || maxOf(c.y,d.y)<minOf(a.y,b.y)-1e-7) return false
            fun sign(v: Double)=when { v>1e-7 -> 1;v< -1e-7 -> -1;else -> 0 }
            return sign(cross(a,b,c))*sign(cross(a,b,d))<=0 &&
                sign(cross(c,d,a))*sign(cross(c,d,b))<=0
        }
        for(i in points.indices) for(j in i+1 until points.size) {
            val p=points[i];val q=points[j]
            for(k in p.indices) for(l in q.indices)
                require(!touches(p[k],p[(k+1)%p.size],q[l],q[(l+1)%q.size])) { "Intersecting 3D contours" }
        }
        val parent=IntArray(points.size) { i ->
            points.indices.filter { j -> j!=i && abs(areas[j])>abs(areas[i]) &&
                contains(points[j],points[i][0].x,points[i][0].y) }
                .minByOrNull { abs(areas[it]) } ?: -1
        }
        val enters=BooleanArray(points.size);val exits=BooleanArray(points.size)
        for(i in points.indices) {
            var winding=0;var depth=0;var p=parent[i]
            while(p>=0) {
                require(++depth<=8)
                winding+=if(areas[p]>0) 1 else -1
                p=parent[p]
            }
            val outside=if(evenOdd) depth%2!=0 else winding!=0
            val inside=if(evenOdd) !outside else winding+(if(areas[i]>0) 1 else -1)!=0
            enters[i]=!outside && inside;exits[i]=outside && !inside
        }
        val holes=points.indices.associateWith { mutableListOf<List<Point>>() }
        for(i in points.indices) if(exits[i]) {
            var p=parent[i]
            while(p>=0 && !enters[p]) p=parent[p]
            require(p>=0)
            requireNotNull(holes[p]).add(points[i].asReversed())
        }
        return points.indices.filter { enters[it] }.map { ContourSet(checked[it],requireNotNull(holes[it]).toList()) }
            .also { require(it.isNotEmpty()) }
    }

    private fun pathRegions(path: Path,bounds: RectF): List<ContourSet> {
        require(path.fillType==Path.FillType.WINDING || path.fillType==Path.FillType.EVEN_ODD)
        val measure=PathMeasure(path,false)
        val contours=mutableListOf<List<Point>>()
        var length=0f
        do {
            val n=measure.length
            require(measure.isClosed && n.isFinite() && n>=.1f && contours.size<8)
            length+=n
            require(length<=32768f)
            val part=Path()
            require(measure.getSegment(0f,n,part,true))
            part.close()
            contours.add(pathPoints(part,bounds))
            require(contours.sumOf { it.size }<=256)
        } while(measure.nextContour())
        return contourRegions(contours,path.fillType==Path.FillType.EVEN_ODD)
    }

    private data class DepthVertex(val x: Double,val y: Double,val depth: Double)
    private data class DepthTriangle(val a: DepthVertex,val b: DepthVertex,val c: DepthVertex,val color: Int,
        val holes: List<List<Point>> = emptyList())

    /** A nonconvex extrusion needs per-sample visibility, not centroid
     * painter sorting. This admitted path is opaque, unbeveled, one exterior
     * with optional first-level holes, bounded in storage and raster work. */
    /** A fixed-topology miter offset. Both exterior and void boundaries
     * are oriented with solid material on the left of each edge. Refuse
     * edge collapses, direction reversals and excessive miter excursions;
     * topology-changing straight-skeleton events are not approximated. */
    internal fun offsetContour(points: List<Point>,inset: Double): List<Point> {
        require(inset.isFinite() && inset in 0.0..256.0 && points.size>=3)
        if(inset==0.0) return points
        val normals=points.indices.map { i ->
            val a=points[i];val b=points[(i+1)%points.size];val len=length(a,b)
            require(len>1e-6)
            Point((a.y-b.y)/len,(b.x-a.x)/len)
        }
        val ring=points.indices.map { i ->
            val a=normals[(i+points.size-1)%points.size];val b=normals[i]
            val denominator=1+a.x*b.x+a.y*b.y
            require(denominator>1e-8)
            val p=points[i]
            val q=Point(p.x+(a.x+b.x)*inset/denominator,p.y+(a.y+b.y)*inset/denominator)
            require(length(p,q)<=8*inset+1e-6)
            q
        }
        val checked=triangulate(ring).points
        require(checked.size==ring.size && (signedArea(ring)>0)==(signedArea(points)>0))
        for(i in ring.indices) {
            val j=(i+1)%ring.size
            val a=points[i];val b=points[j];val c=ring[i];val d=ring[j]
            require((b.x-a.x)*(d.x-c.x)+(b.y-a.y)*(d.y-c.y)>1e-8) { "Collapsed bevel edge" }
        }
        return ring
    }

    private data class Section(val inset: Double,val z: Double,val color: Int)
    private fun sections(spec: Spec): List<Section> {
        val sections=mutableListOf<Section>()
        fun add(inset: Double,z: Double,color: Int) {
            require(inset.isFinite() && z.isFinite() && abs(z)<=768.0)
            val next=Section(inset,z,color)
            if(sections.lastOrNull()?.let { it.inset==inset && it.z==z }!=true) sections.add(next)
        }
        if(spec.top==null) add(0.0,0.0,spec.front)
        else for(p in bevelProfile(spec.top)) add(p.x,-p.y,spec.front)
        val start=(spec.top?.height ?: 0.0)+spec.depth
        add(0.0,-start,spec.side)
        if(spec.bottom!=null) for(p in bevelProfile(spec.bottom).asReversed().drop(1))
            add(p.x,-start-spec.bottom.height+p.y,spec.side)
        require(sections.size in 2..128)
        return sections
    }

    /** Depth-tested extrusion of simple concave regions and their holes.
     * Bevels are admitted only while every sampled offset retains the
     * original boundary topology and vertex correspondence. */
    private fun drawConcave(canvas: Canvas,bounds: RectF,spec: Spec,outline: Path): Boolean {
        if(spec.depth !in 0.0..256.0) return false
        val translucent=transparent(spec)
        val triangles=try {
            val regions=pathRegions(outline,bounds)
            val boundaries=regions.flatMap { listOf(it.outer.points)+it.holes }
            val sections=sections(spec)
            require(boundaries.sumOf { it.size }*(sections.size-1)<=4096)
            // Validate each distinct section across ALL regions, before
            // emitting triangles. Opposing contours must never intersect.
            val cache=mutableMapOf<Double,List<List<Point>>>()
            fun offsets(inset: Double): List<List<Point>> = cache.getOrPut(inset) {
                val shifted=boundaries.map { offsetContour(it,inset) }
                val classified=contourRegions(shifted,false)
                require(classified.size==regions.size &&
                    classified.sumOf { it.holes.size }==regions.sumOf { it.holes.size })
                shifted
            }
            for(section in sections) offsets(section.inset)
            // Check midpoints too; this remains a conservative sampled
            // topology test, not an exact continuous offset solver.
            for((a,b) in sections.zipWithNext()) offsets((a.inset+b.inset)/2)
            fun project(v: V): DepthVertex {
                val p=spec.camera.project(v)
                val depth=spec.camera.distance?.let { 1.0/(it-v.z) } ?: v.z
                require(depth.isFinite())
                return DepthVertex(p.x+bounds.centerX(),p.y+bounds.centerY(),depth)
            }
            fun ring(points: List<Point>,z: Double)=points.map { spec.camera.rotate(V(it.x,it.y,z)) }
            val out=mutableListOf<DepthTriangle>()
            fun emit(points: List<V>,indices: List<List<Int>>,color: Int,normal: V,holes: List<List<Point>> = emptyList()) {
                val center=points.reduce { a,b -> a+b }*(1.0/points.size)
                val view=spec.camera.distance?.let { (V(0.0,0.0,it)-center).unit() } ?: V(0.0,0.0,1.0)
                if(!translucent && normal.dot(view)<=1e-8) return
                val projected=points.map(::project)
                val ink=lit(color,normal,view,spec)
                for(t in indices) out.add(DepthTriangle(projected[t[0]],projected[t[1]],projected[t[2]],ink,holes))
                require(out.size<=8192)
            }
            val cap=spec.camera.rotate(V(0.0,0.0,1.0))
            fun emitCaps(section: Section,front: Boolean) {
                val classified=contourRegions(offsets(section.inset),false)
                for(region in classified) {
                    val t=region.outer
                    val f=ring(t.points,section.z)
                    val holes=region.holes.map { h -> ring(h,section.z).map { p ->
                        val v=project(p);Point(v.x,v.y)
                    } }
                    emit(f,t.triangles,if(front) spec.front else spec.side,if(front) cap else cap*(-1.0),holes)
                }
            }
            // Validate hidden ring vertices, including the near plane.
            for(section in sections) for(boundary in offsets(section.inset))
                ring(boundary,section.z).forEach { project(it) }
            emitCaps(sections.first(),true)
            for(i in 0 until sections.lastIndex) {
                val a=sections[i];val b=sections[i+1]
                val f=offsets(a.inset);val g=offsets(b.inset)
                for(j in f.indices) {
                    val r=ring(f[j],a.z);val t=ring(g[j],b.z)
                    for(k in r.indices) {
                        val l=(k+1)%r.size
                        val face=listOf(r[k],t[k],t[l],r[l])
                        val raw=(face[1]-face[0]).cross(face[2]-face[0])
                        if(raw.dot(raw)<1e-14) continue
                        emit(face,listOf(listOf(0,1,2),listOf(0,2,3)),b.color,raw.unit())
                    }
                }
            }
            emitCaps(sections.last(),false)
            require(out.isNotEmpty())
            out
        } catch(_: IllegalArgumentException) { return false }
        return drawDepthTriangles(canvas,triangles,translucent)
    }

    /** Depth-tested ring surfaces for nonmonotone profiles on convex
     * outlines. Each strip is wound from the front to the back cap. */
    private fun drawProfileDepth(canvas: Canvas,bounds: RectF,spec: Spec,outline: Path?): Boolean {
        val translucent=transparent(spec)
        if(translucent && spec.top==null && spec.bottom==null && spec.depth<=0) return false
        val triangles=try {
            val polygon=if(outline==null) {
                val x=bounds.width()/2.0;val y=bounds.height()/2.0
                convexPolygon(listOf(Point(-x,-y),Point(x,-y),Point(x,y),Point(-x,y)))
            } else pathPolygon(outline,bounds)
            val mesh=ringMesh(spec,polygon)
            val rings=mesh.rings.map { r -> r.map(spec.camera::rotate) }
            fun project(v: V): DepthVertex {
                val p=spec.camera.project(v)
                return DepthVertex(p.x+bounds.centerX(),p.y+bounds.centerY(),
                    spec.camera.distance?.let { 1.0/(it-v.z) } ?: v.z)
            }
            rings.flatten().forEach { project(it) }
            val out=mutableListOf<DepthTriangle>()
            fun emit(points: List<V>,color: Int) {
                val raw=(points[1]-points[0]).cross(points[2]-points[0])
                if(raw.dot(raw)<1e-14) return
                val n=raw.unit()
                val center=points.reduce { a,b -> a+b }*(1.0/points.size)
                val view=spec.camera.distance?.let { (V(0.0,0.0,it)-center).unit() } ?: V(0.0,0.0,1.0)
                if(!translucent && n.dot(view)<=1e-8) return
                val p=points.map(::project);val ink=lit(color,n,view,spec)
                for(i in 1 until p.lastIndex) out.add(DepthTriangle(p[0],p[i],p[i+1],ink))
            }
            emit(rings.first(),spec.front)
            for(r in 0 until rings.lastIndex) {
                val a=rings[r];val b=rings[r+1]
                for(j in polygon.indices) {
                    val k=(j+1)%polygon.size
                    emit(listOf(a[j],b[j],b[k],a[k]),mesh.colors[r])
                }
            }
            if(rings.size>1) emit(rings.last().asReversed(),spec.side)
            require(out.isNotEmpty() && out.size<=8192)
            out
        } catch(_: IllegalArgumentException) { return false }
        return drawDepthTriangles(canvas,triangles,translucent)
    }

    internal fun sourceOver(front: Int,back: Int): Int {
        val af=(front ushr 24)/255.0;val ab=(back ushr 24)/255.0
        val alpha=af+ab*(1-af)
        if(alpha<=0) return 0
        fun c(shift: Int)=((((front ushr shift) and 255)*af+
            ((back ushr shift) and 255)*ab*(1-af))/alpha).roundToInt().coerceIn(0,255)
        return ((alpha*255).roundToInt() shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }

    /** Bounded per-pixel sorted fragment buffer. Deduplicate triangles
     * sharing a geometric surface; refuse overflow rather than silently
     * discarding intermediate translucent layers. */
    internal class FragmentBuffer(private val pixelCount: Int,private val capacity: Int) {
        init { require(pixelCount>0 && capacity in 2..8 && pixelCount.toLong()*capacity<=4_194_304L) }
        private val colors=IntArray(pixelCount*capacity)
        private val depths=DoubleArray(pixelCount*capacity)
        private val counts=ByteArray(pixelCount)
        fun insert(pixel: Int,depth: Double,color: Int): Boolean {
            require(pixel in 0 until pixelCount && depth.isFinite())
            if(color ushr 24==0) return true
            val base=pixel*capacity;val n=counts[pixel].toInt()
            var at=0
            while(at<n) {
                val old=depths[base+at]
                if(abs(old-depth)<=1e-10*maxOf(1.0,abs(old),abs(depth))) return true
                if(depth>old) break
                at++
            }
            if(n==capacity) return false
            for(i in n downTo at+1) {
                depths[base+i]=depths[base+i-1]
                colors[base+i]=colors[base+i-1]
            }
            depths[base+at]=depth;colors[base+at]=color;counts[pixel]=(n+1).toByte()
            return true
        }
        fun color(pixel: Int): Int {
            require(pixel in 0 until pixelCount)
            val base=pixel*capacity
            var out=0
            for(i in counts[pixel].toInt()-1 downTo 0) out=sourceOver(colors[base+i],out)
            return out
        }
    }

    private fun drawDepthTriangles(canvas: Canvas,triangles: List<DepthTriangle>,translucent: Boolean=false): Boolean {
        val vertices=triangles.flatMap { listOf(it.a,it.b,it.c) }
        @Suppress("DEPRECATION")
        val sampling=try { PptxTablePaint.shadowSamplingScale(canvas.matrix).toDouble().coerceIn(2.0,4.0) }
            catch(_: IllegalArgumentException) { return false }
        val left=floor(vertices.minOf { it.x }*sampling)/sampling-1/sampling
        val top=floor(vertices.minOf { it.y }*sampling)/sampling-1/sampling
        val w=ceil((vertices.maxOf { it.x }-left)*sampling+1).toInt()
        val h=ceil((vertices.maxOf { it.y }-top)*sampling+1).toInt()
        if(w !in 1..4096 || h !in 1..4096 || w.toLong()*h>2_097_152L) return false
        fun screen(v: DepthVertex)=DepthVertex((v.x-left)*sampling,(v.y-top)*sampling,v.depth)
        data class Raster(val a: DepthVertex,val b: DepthVertex,val c: DepthVertex,val ink: Int,
            val x0: Int,val y0: Int,val x1: Int,val y1: Int,val holes: List<List<Point>>)
        val raster=triangles.map { t ->
            val a=screen(t.a);val b=screen(t.b);val c=screen(t.c)
            Raster(a,b,c,t.color,
                floor(minOf(a.x,b.x,c.x)).toInt().coerceIn(0,w-1),
                floor(minOf(a.y,b.y,c.y)).toInt().coerceIn(0,h-1),
                ceil(maxOf(a.x,b.x,c.x)).toInt().coerceIn(0,w-1),
                ceil(maxOf(a.y,b.y,c.y)).toInt().coerceIn(0,h-1),t.holes)
        }
        if(raster.sumOf { (it.x1-it.x0+1).toLong()*(it.y1-it.y0+1)*maxOf(1,it.holes.sumOf { ring -> ring.size }) }>33_554_432L) return false
        val pixels=IntArray(w*h)
        val depths=if(translucent) null else DoubleArray(w*h) { Double.NEGATIVE_INFINITY }
        val fragments=if(translucent) {
            val capacity=minOf(8,4_194_304/(w*h))
            if(capacity<2) return false
            FragmentBuffer(w*h,capacity)
        } else null
        fun edge(a: DepthVertex,b: DepthVertex,x: Double,y: Double)=(b.x-a.x)*(y-a.y)-(b.y-a.y)*(x-a.x)
        for(t in raster) {
            val area=edge(t.a,t.b,t.c.x,t.c.y)
            if(abs(area)<1e-10) continue
            for(y in t.y0..t.y1) for(x in t.x0..t.x1) {
                val sx=x+.5;val sy=y+.5
                val a=edge(t.b,t.c,sx,sy)/area
                val b=edge(t.c,t.a,sx,sy)/area
                val c=1-a-b
                if(a< -1e-9 || b< -1e-9 || c< -1e-9) continue
                if(t.holes.any { contains(it,left+sx/sampling,top+sy/sampling) }) continue
                // Reciprocal camera-space distance is affine in projected
                // screen space; use it instead of linearly interpolating z.
                val depth=a*t.a.depth+b*t.b.depth+c*t.c.depth
                val index=y*w+x
                if(fragments!=null) {
                    if(!fragments.insert(index,depth,t.ink)) return false
                } else if(depths!=null && depth>depths[index]) {
                    depths[index]=depth;pixels[index]=t.ink
                }
            }
        }
        if(fragments!=null) for(i in pixels.indices) pixels[i]=fragments.color(i)
        if(pixels.none { it!=0 }) return false
        val bitmap=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
        try {
            canvas.drawBitmap(bitmap,null,RectF(left.toFloat(),top.toFloat(),
                (left+w/sampling).toFloat(),(top+h/sampling).toFloat()),
                Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap=true })
        } finally { bitmap.recycle() }
        return true
    }

    /** Exact planar homography for z=0 in the admitted camera model.
     * Validate the whole authored bounding box (not just mesh vertices)
     * before allowing gradients, outline or glyph drawing on that plane. */
    internal fun frontMatrix(bounds: RectF,camera: Camera): Matrix {
        require(bounds.width()>0 && bounds.height()>0)
        val corners=floatArrayOf(bounds.left,bounds.top,bounds.right,bounds.top,
            bounds.right,bounds.bottom,bounds.left,bounds.bottom)
        val projected=FloatArray(8)
        for(i in 0..3) {
            val p=camera.project(camera.rotate(V((corners[i*2]-bounds.centerX()).toDouble(),
                (corners[i*2+1]-bounds.centerY()).toDouble(),0.0)))
            projected[i*2]=(p.x+bounds.centerX()).toFloat()
            projected[i*2+1]=(p.y+bounds.centerY()).toFloat()
        }
        val matrix=Matrix()
        require(matrix.setPolyToPoly(corners,0,projected,0,4) && matrix.invert(Matrix()))
        val check=corners.copyOf()
        matrix.mapPoints(check)
        require(check.indices.all { abs(check[it]-projected[it])<.05f }) { "Unstable 3D planar projection" }
        return matrix
    }

    /** Legacy wireframe is an edge model, not a solid material. Project
     * cap boundaries and longitudinal mesh edges without filling faces or
     * exposing the arbitrary triangulation diagonals of the raster path.
     * The line width is a conservative local-space approximation. */
    private fun drawWireframe(canvas: Canvas,bounds: RectF,spec: Spec,outline: Path?): Boolean {
        val paths=try {
            val regions=if(outline==null) {
                val x=bounds.width()/2.0;val y=bounds.height()/2.0
                listOf(ContourSet(triangulate(listOf(Point(-x,-y),Point(x,-y),Point(x,y),Point(-x,y))),emptyList()))
            } else pathRegions(outline,bounds)
            val boundaries=regions.flatMap { listOf(it.outer.points)+it.holes }
            val slices=if(spec.depth==0.0 && spec.top==null && spec.bottom==null)
                listOf(Section(0.0,0.0,spec.front)) else sections(spec)
            require(boundaries.sumOf { it.size }*slices.size<=4096)
            val cache=mutableMapOf<Double,List<List<Point>>>()
            fun offsets(inset: Double)=cache.getOrPut(inset) {
                boundaries.map { offsetContour(it,inset) }.also { shifted ->
                    val checked=contourRegions(shifted,false)
                    require(checked.size==regions.size &&
                        checked.sumOf { it.holes.size }==regions.sumOf { it.holes.size })
                }
            }
            for((a,b) in slices.zipWithNext()) offsets((a.inset+b.inset)/2)
            val projected=slices.map { section -> offsets(section.inset).map { ring ->
                ring.map { p ->
                    val q=spec.camera.project(spec.camera.rotate(V(p.x,p.y,section.z)))
                    Point(q.x+bounds.centerX(),q.y+bounds.centerY())
                }
            } }
            val front=Path()
            val rest=Path()
            fun loop(path: Path,ring: List<Point>) {
                ring.forEachIndexed { i,p ->
                    if(i==0) path.moveTo(p.x.toFloat(),p.y.toFloat())
                    else path.lineTo(p.x.toFloat(),p.y.toFloat())
                }
                path.close()
            }
            for(i in projected.indices) for(j in boundaries.indices) {
                val ring=projected[i][j]
                loop(if(i==0) front else rest,ring)
                if(i>0) for(k in ring.indices) {
                    val a=projected[i-1][j][k];val b=ring[k]
                    if(a==b) continue
                    rest.moveTo(a.x.toFloat(),a.y.toFloat());rest.lineTo(b.x.toFloat(),b.y.toFloat())
                }
            }
            front to rest
        } catch(_: IllegalArgumentException) { return false }
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style=Paint.Style.STROKE
            strokeWidth=(minOf(bounds.width(),bounds.height())/100f).coerceIn(.75f,2f)
            strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
        }
        paint.color=spec.side
        canvas.drawPath(paths.second,paint)
        paint.color=spec.front
        canvas.drawPath(paths.first,paint)
        return true
    }

    fun draw(canvas: Canvas,bounds: RectF,spec: Spec,outline: Path?=null,
        drawFront: ((Canvas)->Unit)?=null): Boolean {
        if(spec.material=="legacyWireframe") return drawFront==null && drawWireframe(canvas,bounds,spec,outline)
        val depthBevel=try { needsDepthBevel(spec) } catch(_: IllegalArgumentException) { return false }
        if(depthBevel || transparent(spec)) {
            if(drawFront!=null) return false
            if(drawProfileDepth(canvas,bounds,spec,outline)) return true
            return outline!=null && drawConcave(canvas,bounds,spec,outline)
        }
        val faces=try {
            if(outline==null) faces(spec,bounds.width().toDouble(),bounds.height().toDouble())
            else polygonFaces(spec,pathPolygon(outline,bounds))
        }
            catch(_: IllegalArgumentException) {
                return if(outline!=null && drawFront==null) drawConcave(canvas,bounds,spec,outline) else false
            }
        val frontTransform=if(drawFront!=null && faces.any { it.front }) {
            if(spec.top!=null) return false
            try { frontMatrix(bounds,spec.camera) } catch(_: IllegalArgumentException) { return false }
        } else null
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
            if(faces[i].front && frontTransform!=null && drawFront!=null) {
                val save=canvas.save()
                try { canvas.concat(frontTransform);drawFront(canvas) }
                finally { canvas.restoreToCount(save) }
            }
        }
        return true
    }
}
