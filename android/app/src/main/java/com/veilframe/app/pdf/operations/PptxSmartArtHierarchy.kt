package com.veilframe.app.pdf.operations

/** Equal-size, ordered hierarchy layout. Subtrees reserve disjoint cross-axis
 * intervals; each parent follows its saved child/descendant alignment.
 * A single contain-fit preserves relative sizes at every depth. */
internal object PptxSmartArtHierarchy {
    val alignments=setOf("bCtrCh","tCtrCh","lCtrCh","rCtrCh",
        "bCtrDes","tCtrDes","lCtrDes","rCtrDes","bL","bR","tL","tR","lT","lB","rT","rB")
    data class Node<T>(val value: T,val children: List<Node<T>>,val assistants: List<Node<T>> = emptyList())
    data class Placement<T>(val value: T,val box: PptxSmartArtLayout.Box,val depth: Int)
    private data class Measured<T>(val value: T,val span: Double,val center: Double,
        val children: List<Pair<Double,Measured<T>>>,
        val assistants: List<Pair<Double,Measured<T>>> = emptyList())
    fun <T> place(roots: List<Node<T>>,width: Double,height: Double,nodeWidth: Double,nodeHeight: Double,
        siblingGap: Double,levelGap: Double,alignment: String): List<Placement<T>> {
        require(roots.size in 1..256 && listOf(width,height,nodeWidth,nodeHeight,siblingGap,levelGap).all { it.isFinite() } &&
            width>0 && height>0 && nodeWidth>0 && nodeHeight>0 && siblingGap>=0 && levelGap>=0)
        require(alignment in alignments)
        val vertical=alignment.startsWith("b") || alignment.startsWith("t")
        val cross=if(vertical) nodeWidth else nodeHeight
        val advance=if(vertical) nodeHeight else nodeWidth
        var levels=0;var count=0
        val visited=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node<T>,Boolean>())
        fun measure(n: Node<T>,depth: Int): Measured<T> {
            require(depth<16 && ++count<=256 &&
                n.children.size.toLong()+n.assistants.size<=256-count) { "SmartArt hierarchy budget exceeded" }
            require(visited.add(n)) { "SmartArt hierarchy reuses a node or contains a cycle" }
            levels=maxOf(levels,depth+1)
            require(n.assistants.all { it.children.isEmpty() && it.assistants.isEmpty() }) {
                "Assistant subtree requires a different hierarchy algorithm"
            }
            val assistantLevels=if(n.assistants.isEmpty()) 0 else 1
            var cursor=0.0
            val children=n.children.map { child ->
                val m=measure(child,depth+1+assistantLevels)
                val at=cursor
                cursor+=m.span+siblingGap
                at to m
            }
            val childSpan=if(children.isEmpty()) 0.0 else cursor-siblingGap
            val assistantSpan=n.assistants.size*cross+maxOf(0,n.assistants.size-1)*siblingGap
            val center=when {
                children.isEmpty() -> maxOf(cross,assistantSpan)/2
                alignment.endsWith("CtrCh") ->
                    (children.first().second.center+children.last().first+children.last().second.center)/2
                alignment.endsWith("CtrDes") -> childSpan/2
                alignment.endsWith("L") || alignment.endsWith("T") -> cross/2
                else -> childSpan-cross/2
            }
            // A parent with an off-center child distribution may extend
            // beyond its children's span. Reserve both extents.
            val assistantStart=center-assistantSpan/2
            val start=minOf(0.0,center-cross/2,assistantStart)
            val end=maxOf(childSpan,center+cross/2,center+assistantSpan/2)
            val assistants=n.assistants.mapIndexed { i,node ->
                assistantStart+i*(cross+siblingGap)-start to measure(node,depth+1)
            }
            return Measured(n.value,end-start,center-start,children.map { (x,m)->x-start to m },assistants)
        }
        val measured=roots.map { measure(it,0) }
        val breadth=measured.sumOf { it.span }+(measured.size-1)*siblingGap
        val length=levels*advance+(levels-1)*levelGap
        val wantW=if(vertical) breadth else length
        val wantH=if(vertical) length else breadth
        require(wantW.isFinite() && wantH.isFinite() && wantW>0 && wantH>0)
        val scale=minOf(1.0,width/wantW,height/wantH)
        require(scale.isFinite() && scale>0 && nodeWidth*scale>=1 && nodeHeight*scale>=1)
        val x0=(width-wantW*scale)/2;val y0=(height-wantH*scale)/2
        val result=mutableListOf<Placement<T>>()
        fun visit(n: Measured<T>,at: Double,depth: Int) {
            val c=at+n.center-cross/2
            val step=depth*(advance+levelGap)
            val along=if(alignment.startsWith("t") || alignment.startsWith("l")) length-advance-step else step
            val x=if(vertical) c else along
            val y=if(vertical) along else c
            result.add(Placement(n.value,PptxSmartArtLayout.Box(x0+x*scale,y0+y*scale,nodeWidth*scale,nodeHeight*scale),depth))
            for((offset,child) in n.assistants) visit(child,at+offset,depth+1)
            for((offset,child) in n.children) visit(child,at+offset,depth+1+if(n.assistants.isEmpty()) 0 else 1)
        }
        var at=0.0
        for(n in measured) { visit(n,at,0);at+=n.span+siblingGap }
        return result
    }
}
