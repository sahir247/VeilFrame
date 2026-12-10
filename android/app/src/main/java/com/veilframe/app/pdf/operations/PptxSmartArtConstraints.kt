package com.veilframe.app.pdf.operations

import java.io.IOException
import kotlin.math.abs

/** Affine equality constraints in local DrawingML coordinates. Resolve
 * either axis from any two independent edge/center/size properties, then
 * propagate named sibling references until every declared equation is
 * satisfied. No guessed geometry for cycles or underdetermined slots. */
internal object PptxSmartArtConstraints {
    data class Key(val name: String,val property: String)
    data class Equation(val target: Key,val source: Key?,val factor: Double=1.0,val constant: Double=0.0)
    private val horizontal=mapOf("l" to (1.0 to 0.0),"r" to (1.0 to 1.0),
        "ctrX" to (1.0 to .5),"w" to (0.0 to 1.0))
    private val vertical=mapOf("t" to (1.0 to 0.0),"b" to (1.0 to 1.0),
        "ctrY" to (1.0 to .5),"h" to (0.0 to 1.0))
    val properties=horizontal.keys+vertical.keys

    fun solve(width: Double,height: Double,names: List<String>,equations: List<Equation>): Map<String,PptxSmartArtLayout.Box> {
        require(width.isFinite() && height.isFinite() && width>0 && height>0 &&
            names.size in 1..64 && names.distinct().size==names.size && names.all { it.isNotBlank() } &&
            equations.size in 1..512)
        require(equations.all { e ->
            e.target.name in names && e.target.property in properties &&
                (e.source==null || (e.source.name=="" || e.source.name in names) && e.source.property in properties) &&
                e.factor.isFinite() && abs(e.factor)<=1000 && e.constant.isFinite()
        })
        val values=linkedMapOf<Key,Double>()
        var changed=false
        // A wide parent must not mask contradictory vertical constraints
        // (or vice versa). Keep numerical tolerance axis-local.
        val epsilonX=width*1e-8+1e-6
        val epsilonY=height*1e-8+1e-6
        fun epsilon(k: Key)=if(k.property in horizontal) epsilonX else epsilonY
        fun put(k: Key,v: Double) {
            if(!v.isFinite() || abs(v)>maxOf(width,height)*1000) throw IOException("SmartArt constraint outside budget")
            val old=values[k]
            if(old==null) { values[k]=v;changed=true }
            else if(abs(old-v)>epsilon(k)) throw IOException("Conflicting SmartArt constraint: "+k)
        }
        fun seed(name: String,axis: Map<String,Pair<Double,Double>>,start: Double,size: Double) {
            for((p,ab) in axis) put(Key(name,p),ab.first*start+ab.second*size)
        }
        seed("",horizontal,0.0,width);seed("",vertical,0.0,height)
        fun derive(name: String,axis: Map<String,Pair<Double,Double>>) {
            val known=axis.entries.filter { Key(name,it.key) in values }
            for(i in known.indices) for(j in i+1 until known.size) {
                val a=known[i];val b=known[j]
                val (ax,aw)=a.value;val (bx,bw)=b.value
                val det=ax*bw-bx*aw
                if(abs(det)<1e-10) continue
                val av=values.getValue(Key(name,a.key));val bv=values.getValue(Key(name,b.key))
                val start=(av*bw-bv*aw)/det
                val size=(ax*bv-bx*av)/det
                seed(name,axis,start,size)
                return
            }
        }
        repeat(names.size*8+2) {
            changed=false
            for(e in equations) {
                val source=e.source
                if(source==null || e.factor==0.0) put(e.target,e.constant)
                else {
                    val known=values[source]
                    if(known!=null) put(e.target,known*e.factor+e.constant)
                    else values[e.target]?.let { target ->
                        // Equality is symmetric; use a known target to
                        // recover its referenced value without guessing.
                        put(source,(target-e.constant)/e.factor)
                    }
                }
            }
            for(name in names) { derive(name,horizontal);derive(name,vertical) }
            if(!changed) {
                if(equations.any { it.target !in values || it.source!=null && it.factor!=0.0 && it.source !in values })
                    throw IOException("Unresolved SmartArt constraint dependency")
                return names.associateWith { n ->
                    fun get(p: String)=values[Key(n,p)] ?: throw IOException("Underdetermined SmartArt slot: "+n)
                    val x=get("l");val y=get("t");val w=get("w");val h=get("h")
                    if(w<1 || h<1 || x< -epsilonX || y< -epsilonY || x+w>width+epsilonX || y+h>height+epsilonY)
                        throw IOException("SmartArt composite slot outside its frame")
                    PptxSmartArtLayout.Box(x.coerceAtLeast(0.0),y.coerceAtLeast(0.0),w,h)
                }
            }
        }
        throw IOException("SmartArt constraint iteration budget exceeded")
    }
}
