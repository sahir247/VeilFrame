package com.veilframe.app.pdf.operations

import java.io.IOException
import kotlin.math.hypot

/** Bounded local-coordinate callout endpoints. All control extents are
 * checked by the appearance writer before any ink is emitted. */
internal object PdfCalloutEnding {
    val supported=setOf("None","OpenArrow","ClosedArrow","ROpenArrow","RClosedArrow",
        "Square","Circle","Diamond","Butt","Slash")
    data class Geometry(val shaftStart: Pair<Float,Float>,val extent: List<Pair<Float,Float>>,
        val closed: Boolean=false,val circle: Float?=null)
    fun geometry(style: String,tip: Pair<Float,Float>,back: Pair<Float,Float>,width: Float): Geometry {
        if(style !in supported || !width.isFinite() || width<=0f)
            throw IOException("Invalid callout ending")
        if(style=="None") return Geometry(tip,emptyList())
        val dx=back.first-tip.first;val dy=back.second-tip.second
        val length=hypot(dx,dy)
        val size=width*6f
        if(!length.isFinite() || length<size) throw IOException("Callout endpoint exceeds segment length")
        val ux=dx/length;val uy=dy/length
        fun p(along: Float,across: Float)=(tip.first+ux*along-uy*across) to (tip.second+uy*along+ux*across)
        val half=size/2f
        return when(style) {
            "OpenArrow","ClosedArrow","ROpenArrow","RClosedArrow" -> {
                val reverse=style.startsWith("R")
                val closed=style.endsWith("ClosedArrow")
                val along=if(reverse) -size else size
                Geometry(if(closed && !reverse) p(size,0f) else tip,
                    listOf(p(along,half),tip,p(along,-half)),closed)
            }
            "Square" -> Geometry(p(half,0f),listOf(p(half,half),p(-half,half),p(-half,-half),p(half,-half)),true)
            "Diamond" -> Geometry(p(half,0f),listOf(p(half,0f),p(0f,half),p(-half,0f),p(0f,-half)),true)
            "Circle" -> Geometry(p(half,0f),listOf(
                (tip.first-half) to (tip.second-half),(tip.first+half) to (tip.second+half)),true,half)
            "Butt" -> Geometry(tip,listOf(p(0f,half),p(0f,-half)))
            "Slash" -> Geometry(tip,listOf(p(half*0.5f,half*0.8660254f),p(-half*0.5f,-half*0.8660254f)))
            else -> throw IOException("Unsupported callout ending")
        }
    }
}
