package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test

class PptxSmartArtHierarchyTest {
    private fun n(name: String,vararg children: PptxSmartArtHierarchy.Node<String>)=
        PptxSmartArtHierarchy.Node(name,children.toList())
    @Test fun allStandardHierarchyAlignmentsKeepDescendantsInDisjointSubtrees() {
        val tree=n("A",n("B",n("D"),n("E"),n("F")),n("C",n("G")))
        for(mode in PptxSmartArtHierarchy.alignments) {
            val placed=PptxSmartArtHierarchy.place(listOf(tree),1000.0,800.0,100.0,80.0,20.0,30.0,mode)
            assertEquals(7,placed.size)
            val vertical=mode.startsWith("b") || mode.startsWith("t")
            fun low(box: PptxSmartArtLayout.Box)=if(vertical) box.x else box.y
            fun high(box: PptxSmartArtLayout.Box)=low(box)+if(vertical) box.w else box.h
            val root=placed.first().box
            val descendants=placed.drop(1)
            val left=descendants.minOf { low(it.box) }
            val right=descendants.maxOf { high(it.box) }
            when {
                mode.endsWith("CtrDes") -> assertEquals((left+right)/2,(low(root)+high(root))/2,.001)
                mode.endsWith("L") || mode.endsWith("T") -> assertEquals(left,low(root),.001)
                mode.endsWith("R") || mode.endsWith("B") -> assertEquals(right,high(root),.001)
            }
            for(level in placed.groupBy { it.depth }.values) {
                val boxes=level.map { it.box }.sortedBy(::low)
                assertTrue(boxes.zipWithNext().all { (a,b)->high(a)<=low(b)+.001 })
            }
            assertTrue(placed.all { it.box.x>=-.001 && it.box.y>=-.001 &&
                it.box.x+it.box.w<=1000.001 && it.box.y+it.box.h<=800.001 })
        }
    }

    @Test fun unequalSubtreeBreadthsStayDisjointWithCommonNodeSize() {
        val tree=n("A",n("B",n("D"),n("E"),n("F")),n("C",n("G")))
        val p=PptxSmartArtHierarchy.place(listOf(tree),1000.0,600.0,200.0,100.0,20.0,30.0,"bCtrCh")
        val boxes=p.associate { it.value to it.box }
        val a=boxes.getValue("A");val b=boxes.getValue("B");val c=boxes.getValue("C")
        assertEquals((b.x+c.x)/2,a.x,.001)
        assertTrue(b.y>a.y && c.x>b.x)
        assertTrue(boxes.getValue("F").x+boxes.getValue("F").w<boxes.getValue("G").x)
        assertTrue(p.all { it.box.w==a.w && it.box.h==a.h })
        assertTrue(p.all { it.box.x>=0 && it.box.y>=0 && it.box.x+it.box.w<=1000.0001 && it.box.y+it.box.h<=600.0001 })
        for(orientation in listOf("tCtrCh","lCtrCh","rCtrCh")) {
            val boxes=PptxSmartArtHierarchy.place(listOf(tree),1000.0,600.0,200.0,100.0,20.0,30.0,orientation)
                .associate { it.value to it.box }
            val parent=boxes.getValue("A");val child=boxes.getValue("B")
            when(orientation) {
                "tCtrCh" -> assertTrue(child.y<parent.y)
                "lCtrCh" -> assertTrue(child.x<parent.x)
                "rCtrCh" -> assertTrue(child.x>parent.x)
            }
        }
    }

    @Test fun explicitAssistantTierReservesSeparateLevelAndSubtreeBreadth() {
        val tree=PptxSmartArtHierarchy.Node("A",listOf(n("B"),n("C")),
            listOf(n("X"),n("Y"),n("Z")))
        for(mode in PptxSmartArtHierarchy.alignments) {
            val placed=PptxSmartArtHierarchy.place(listOf(tree,n("D")),1600.0,900.0,100.0,80.0,20.0,30.0,mode)
            assertEquals(listOf("A","X","Y","Z","B","C","D"),placed.map { it.value })
            assertEquals(listOf(0,1,1,1,2,2,0),placed.map { it.depth })
            val vertical=mode.startsWith("b") || mode.startsWith("t")
            for(level in placed.groupBy { it.depth }.values) {
                val boxes=level.map { it.box }.sortedBy { if(vertical) it.x else it.y }
                assertTrue(boxes.zipWithNext().all { (a,b)->if(vertical) a.x+a.w<=b.x+.001 else a.y+a.h<=b.y+.001 })
            }
            assertTrue(placed.all { it.box.x>=-.001 && it.box.y>=-.001 &&
                it.box.x+it.box.w<=1600.001 && it.box.y+it.box.h<=900.001 })
        }
    }

    @Test fun rejectsRepeatedNodeIdentityAndUnboundedHierarchyBeforePlacement() {
        val child=n("child")
        assertThrows(IllegalArgumentException::class.java) {
            PptxSmartArtHierarchy.place(listOf(n("root",child,child)),1000.0,800.0,100.0,80.0,20.0,30.0,"bCtrCh")
        }
        val large=PptxSmartArtHierarchy.Node("root",List(256) { n("child"+it) })
        assertThrows(IllegalArgumentException::class.java) {
            PptxSmartArtHierarchy.place(listOf(large),1000.0,800.0,100.0,80.0,20.0,30.0,"bCtrCh")
        }
    }
    @Test fun heterogeneousHierarchyPreservesBoundsRatiosAndDisjointInkAcrossAlignments() {
        val random=kotlin.random.Random(42)
        for(alignment in PptxSmartArtHierarchy.alignments) repeat(30) {
            fun node(id: String,kids: List<PptxSmartArtHierarchy.Node<String>> = emptyList(),
                assistants: List<PptxSmartArtHierarchy.Node<String>> = emptyList()) =
                PptxSmartArtHierarchy.Node(id,kids,assistants)
            val roots=listOf(node("a",listOf(node("b",listOf(node("d"),node("e"))),node("c")),
                listOf(node("f"),node("g"))),node("h",listOf(node("i"))))
            val sizes=('a'..'i').associate { it.toString() to
                (random.nextDouble(40.0,150.0) to random.nextDouble(30.0,120.0)) }
            val out=PptxSmartArtHierarchy.place(roots,1000.0,1000.0,100.0,60.0,10.0,20.0,alignment) {
                sizes.getValue(it)
            }
            assertEquals(9,out.size)
            val eps=1e-6
            for(p in out) {
                val b=p.box
                assertTrue(b.x>=-eps && b.y>=-eps && b.x+b.w<=1000+eps && b.y+b.h<=1000+eps)
                val (w,h)=sizes.getValue(p.value)
                assertEquals(w/h,b.w/b.h,eps)
            }
            for(i in out.indices) for(j in i+1 until out.size) {
                val a=out[i].box;val b=out[j].box
                assertTrue(a.x+a.w<=b.x+eps || b.x+b.w<=a.x+eps ||
                    a.y+a.h<=b.y+eps || b.y+b.h<=a.y+eps)
            }
        }
    }
}
