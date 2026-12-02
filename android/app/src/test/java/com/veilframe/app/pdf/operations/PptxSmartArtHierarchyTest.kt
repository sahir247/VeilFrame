package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test

class PptxSmartArtHierarchyTest {
    private fun n(name: String,vararg children: PptxSmartArtHierarchy.Node<String>)=
        PptxSmartArtHierarchy.Node(name,children.toList())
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
}
