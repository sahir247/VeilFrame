package com.veilframe.app.pdf.operations

import java.io.IOException
import kotlin.math.abs

/** Affine equality constraints in local DrawingML coordinates. Resolve
 * either axis from any two independent edge/center/size properties, then
 * propagate named sibling references until every declared equation is
 * satisfied. A bounded linear solve handles uniquely determined coupled
 * siblings; no guessed geometry for underdetermined slots. */
internal object PptxSmartArtConstraints {
    data class Key(val name: String,val property: String)
    data class Equation(val target: Key,val source: Key?,val factor: Double=1.0,val constant: Double=0.0,
        val relation: String="equ")
    data class Rule(val target: Key,val ptType: String="all",val floorVal: Double?=null,
        val factor: Double?=null,val maxVal: Double?=null)

    internal fun <T> solveWithRules(ruleCount: Int,evaluate: (DoubleArray)->T?): T? {
        require(ruleCount in 0..128)
        if(ruleCount==0) return evaluate(DoubleArray(0))
        evaluate(DoubleArray(ruleCount) { 1.0 })?.let { return it }
        var activeCount=-1
        for(m in 0 until ruleCount) {
            val probe=DoubleArray(ruleCount) { idx -> if(idx<=m) 0.0 else 1.0 }
            if(evaluate(probe)!=null) { activeCount=m; break }
        }
        if(activeCount<0) return null
        val alphas=DoubleArray(ruleCount) { idx -> if(idx<=activeCount) 0.0 else 1.0 }
        fun maximize(index: Int): T {
            val candidateMax=alphas.copyOf().also { it[index]=1.0 }
            evaluate(candidateMax)?.let { alphas[index]=1.0; return it }
            var lo=0.0; var hi=1.0
            var best=requireNotNull(evaluate(alphas))
            repeat(36) {
                val mid=(lo+hi)*0.5
                val attempt=alphas.copyOf().also { it[index]=mid }
                val res=evaluate(attempt)
                if(res!=null) { lo=mid; best=res } else hi=mid
            }
            alphas[index]=lo
            return best
        }
        var result=maximize(activeCount)
        for(j in activeCount-1 downTo 0) result=maximize(j)
        return result
    }

    fun solveAdaptive(width: Double,height: Double,names: List<String>,equations: List<Equation>,
        rules: List<Rule>,pointTypes: Map<String,String?> = names.associateWith { "node" }): Map<String,PptxSmartArtLayout.Box> {
        if(rules.isEmpty()) return solve(width,height,names,equations)
        require(width.isFinite() && height.isFinite() && width>0 && height>0 &&
            names.size in 1..64 && names.distinct().size==names.size && names.all { it.isNotBlank() } &&
            equations.size in 1..512 && rules.size<=128)
        require(equations.all { e ->
            e.target.name in names && e.target.property in properties &&
                (e.source==null || (e.source.name=="" || e.source.name in names) && e.source.property in properties) &&
                e.factor.isFinite() && abs(e.factor)<=1000 && e.constant.isFinite() &&
                e.relation in setOf("equ","gte","lte")
        })
        require(rules.all { r ->
            r.target.property in properties && (r.target.name.isEmpty() || r.target.name in names) &&
                (r.floorVal==null || r.floorVal.isFinite() && r.floorVal>=0.0) &&
                (r.factor==null || r.factor.isFinite() && r.factor in 0.0..1000.0) &&
                (r.maxVal==null || r.maxVal.isFinite() && r.maxVal>=0.0) &&
                (r.floorVal==null || r.maxVal==null || r.maxVal>=r.floorVal)
        })
        require(pointTypes.keys==names.toSet()) { "Incomplete SmartArt slot role mapping" }
        fun parentRefValue(prop: String)=when(prop) {
            "l","t" -> 0.0
            "r","w" -> width
            "b","h" -> height
            "ctrX" -> width*0.5
            "ctrY" -> height*0.5
            else -> 0.0
        }
        fun applyRules(alphas: DoubleArray): List<Equation> {
            val out=ArrayList<Equation>(equations.size+rules.size)
            for(eq in equations) {
                if(eq.relation!="equ") { out.add(eq); continue }
                var curEq=eq
                for((idx,r) in rules.withIndex()) {
                    if(r.target.property!=curEq.target.property) continue
                    if(r.target.name.isNotEmpty() && r.target.name!=curEq.target.name) continue
                    if(!PptxSmartArtLayout.matchesRulePoint(r.ptType,pointTypes[curEq.target.name])) continue
                    val alpha=alphas[idx]
                    val src=curEq.source
                    if(src==null || src.name.isEmpty()) {
                        // A parent reference is already known; resolve it
                        // before applying absolute bounds, including max-only rules.
                        val nominal=if(src==null) curEq.constant else parentRefValue(src.property)*curEq.factor+curEq.constant
                        val upper=r.maxVal?.let { minOf(nominal,it) } ?: nominal
                        val floor=minOf(upper,r.floorVal ?: (r.factor?.let { nominal*it } ?: upper))
                        val resolved=floor+alpha*(upper-floor)
                        curEq=curEq.copy(source=null,factor=1.0,constant=resolved)
                    } else {
                        if(r.factor!=null) {
                            val floorF=minOf(curEq.factor,r.factor)
                            curEq=curEq.copy(factor=floorF+alpha*(curEq.factor-floorF))
                        } else if(r.floorVal!=null) {
                            curEq=curEq.copy(factor=alpha*curEq.factor)
                        }
                        // Sibling values are unknown until the coupled solve;
                        // bounds must participate in it rather than be ignored.
                        r.floorVal?.let { out.add(Equation(curEq.target,null,0.0,it,"gte")) }
                        r.maxVal?.let { out.add(Equation(curEq.target,null,0.0,it,"lte")) }
                    }
                }
                out.add(curEq)
            }
            return out
        }
        return solveWithRules(rules.size) { alphas ->
            runCatching { solve(width,height,names,applyRules(alphas)) }.getOrNull()
        } ?: throw IOException("SmartArt adaptive rules cannot satisfy frame constraints")
    }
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
                e.factor.isFinite() && abs(e.factor)<=1000 && e.constant.isFinite() &&
                e.relation in setOf("equ","gte","lte")
        })
        // Identical lower and upper affine bounds imply equality without
        // inventing a layout preference. Distinct bounds remain validation
        // only, and every original inequality is still checked below.
        val lower=equations.filter { it.relation=="gte" }.map { it.copy(relation="equ") }.toSet()
        val upper=equations.filter { it.relation=="lte" }.map { it.copy(relation="equ") }.toSet()
        val equalities=(equations.filter { it.relation=="equ" }+lower.intersect(upper)).distinct()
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
        // Propagation cannot resolve simultaneous equations such as two
        // adjacent boxes with a declared width ratio and fixed outer edges.
        // Solve only the admitted affine equalities, with a bounded dense
        // matrix and scaled partial pivoting; no inequality/rule inference.
        fun solveCoupled() {
            val n=names.size*4
            if(equalities.size<n) throw IOException("Underdetermined SmartArt geometry")
            val index=names.withIndex().associate { it.value to it.index*4 }
            val matrix=Array(equalities.size) { DoubleArray(n+1) }
            fun add(row: DoubleArray,key: Key,factor: Double) {
                if(key.name=="") {
                    row[n]-=factor*values.getValue(key)
                    return
                }
                val axis=if(key.property in horizontal) horizontal else vertical
                val offset=index.getValue(key.name)+if(axis===horizontal) 0 else 2
                val (a,b)=axis.getValue(key.property)
                row[offset]+=factor*a
                row[offset+1]+=factor*b
            }
            for((i,e) in equalities.withIndex()) {
                val row=matrix[i]
                row[n]=e.constant
                add(row,e.target,1.0)
                e.source?.let { add(row,it,-e.factor) }
                val scale=(0 until n).maxOf { abs(row[it]) }
                if(scale>0.0) for(j in 0..n) row[j]/=scale
            }
            for(col in 0 until n) {
                var pivot=col
                for(i in col+1 until matrix.size)
                    if(abs(matrix[i][col])>abs(matrix[pivot][col])) pivot=i
                if(abs(matrix[pivot][col])<1e-10)
                    throw IOException("Underdetermined or ill-conditioned SmartArt geometry")
                val tmp=matrix[col];matrix[col]=matrix[pivot];matrix[pivot]=tmp
                val row=matrix[col]
                val divisor=row[col]
                for(j in col..n) row[j]/=divisor
                for(i in col+1 until matrix.size) {
                    val other=matrix[i]
                    val factor=other[col]
                    if(factor==0.0) continue
                    other[col]=0.0
                    for(j in col+1..n) other[j]-=factor*row[j]
                }
            }
            val result=DoubleArray(n)
            for(i in n-1 downTo 0) {
                var value=matrix[i][n]
                for(j in i+1 until n) value-=matrix[i][j]*result[j]
                if(!value.isFinite()) throw IOException("Invalid SmartArt equality solution")
                result[i]=value
            }
            for((i,name) in names.withIndex()) {
                seed(name,horizontal,result[i*4],result[i*4+1])
                seed(name,vertical,result[i*4+2],result[i*4+3])
            }
            // Re-evaluate every original equation in its own target units;
            // elimination residuals alone are not an acceptance witness.
            for(e in equalities) {
                val rhs=e.constant+(e.source?.let { values.getValue(it)*e.factor } ?: 0.0)
                if(!rhs.isFinite() || abs(values.getValue(e.target)-rhs)>epsilon(e.target))
                    throw IOException("Conflicting SmartArt equality solution")
            }
        }
        repeat(names.size*8+2) {
            changed=false
            for(e in equalities) {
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
            // Distinct affine bounds can become exactly coincident after
            // referenced sibling dimensions have been solved. Propagate only
            // a unique interval; never choose an arbitrary feasible size.
            val bounds=equations.filter { it.relation!="equ" }.groupBy { it.target }
            for((target,rules) in bounds) {
                var low: Double?=null;var high: Double?=null
                for(rule in rules) {
                    val reference=if(rule.source==null || rule.factor==0.0) 0.0
                        else values[rule.source] ?: continue
                    val rhs=rule.constant+reference*rule.factor
                    if(!rhs.isFinite()) throw IOException("Nonfinite SmartArt bound")
                    if(rule.relation=="gte") low=maxOf(low ?: rhs,rhs)
                    else high=minOf(high ?: rhs,rhs)
                }
                if(low!=null && high!=null) {
                    if(low>high+epsilon(target)) throw IOException("Conflicting SmartArt interval: "+target)
                    if(low==high) put(target,low)
                }
            }
            if(!changed) {
                if(names.any { name -> properties.any { Key(name,it) !in values } })
                    solveCoupled()
                // Validate all saved bounds against the uniquely determined solution.
                for(e in equations) {
                    val lhs=values.getValue(e.target)
                    val rhs=e.constant+(e.source?.let { values.getValue(it)*e.factor } ?: 0.0)
                    val difference=lhs-rhs
                    val tolerance=epsilon(e.target)
                    val satisfied=rhs.isFinite() && when(e.relation) {
                        "gte" -> difference>=-tolerance
                        "lte" -> difference<=tolerance
                        else -> abs(difference)<=tolerance
                    }
                    if(!satisfied) throw IOException("Unsatisfied SmartArt constraint: "+e.target)
                }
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
