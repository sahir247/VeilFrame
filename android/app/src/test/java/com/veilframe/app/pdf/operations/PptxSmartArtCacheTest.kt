package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

class PptxSmartArtCacheTest {
    private val p="http://schemas.openxmlformats.org/presentationml/2006/main"
    private val a="http://schemas.openxmlformats.org/drawingml/2006/main"
    private val dgm="http://schemas.openxmlformats.org/drawingml/2006/diagram"
    private val dsp="http://schemas.microsoft.com/office/drawing/2008/diagram"
    private val r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private fun xml(source: String)=DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
        .newDocumentBuilder().parse(InputSource(StringReader(source)))
    @Test fun usesRelationshipIdentitiesRatherThanDrawingFilenameConvention() {
        val frame=xml("""<p:graphicFrame xmlns:p="$p" xmlns:a="$a" xmlns:dgm="$dgm" xmlns:r="$r"><a:graphic>
            <a:graphicData uri="$dgm"><dgm:relIds r:dm="rId9" r:lo="rId10" r:qs="rId11" r:cs="rId12"/></a:graphicData></a:graphic></p:graphicFrame>""")
        assertTrue(PptxSmartArtCache.isDiagram(frame))
        assertEquals("rId9",PptxSmartArtCache.dataRelationship(frame))
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a" xmlns:dsp="$dsp"><dgm:extLst>
            <a:ext uri="$dsp"><dsp:dataModelExt relId="rId42"/></a:ext></dgm:extLst></dgm:dataModel>""")
        assertEquals("rId42",PptxSmartArtCache.drawingRelationship(data))
        assertTrue(runCatching { PptxSmartArtCache.drawingRelationship(xml("""<dgm:dataModel xmlns:dgm="$dgm"/>""")) }.isFailure)
    }
    @Test fun uncachedLinearLayoutUsesModelOrderShapeAndExplicitStyle() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/><dgm:pt modelId="b"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Second</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="a"><dgm:t><a:bodyPr/><a:p><a:r><a:t>First</a:t></a:r></a:p></dgm:t></dgm:pt></dgm:ptLst>
            <dgm:cxnLst><dgm:cxn srcId="root" destId="b" srcOrd="1"/><dgm:cxn srcId="root" destId="a" srcOrd="0"/></dgm:cxnLst></dgm:dataModel>""")
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root"><dgm:alg type="lin"><dgm:param type="linDir" val="fromR"/><dgm:param type="horzAlign" val="r"/><dgm:param type="vertAlign" val="b"/></dgm:alg><dgm:shape/><dgm:constrLst><dgm:constr type="w" for="ch" forName="node" refType="w" fact=".4"/><dgm:constr type="h" for="ch" forName="node" refType="h" fact=".8"/></dgm:constrLst><dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="node" styleLbl="node1"><dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="roundRect" rot="0" zOrderOff="0"><dgm:adjLst><dgm:adj idx="1" val="0.1"/></dgm:adjLst></dgm:shape></dgm:layoutNode></dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst><a:schemeClr val="accent2"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(100.0,200.0,1000.0,500.0)
        val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        assertEquals(2,result.shapeCount)
        val shapes=result.document.getElementsByTagNameNS(p,"sp")
        val first=PptxShapeTransform.shape(shapes.item(0))!!
        val second=PptxShapeTransform.shape(shapes.item(1))!!
        assertTrue(first.bounds.x>second.bounds.x)
        assertEquals(400.0,first.bounds.width,0.001)
        val guides=(shapes.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(a,"gd")
        assertEquals(1,guides.length)
        assertEquals("adj",guides.item(0).attributes.getNamedItem("name").nodeValue)
        assertEquals("val 10000",guides.item(0).attributes.getNamedItem("fmla").nodeValue)
        assertNotNull(PptxCustomGeometry.parse(shapes.item(0),includePresets=true))
        assertEquals(600.0,first.bounds.x,0.001)
        assertEquals(100.0,first.bounds.y,0.001)
        assertEquals("First",(shapes.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent)
        assertEquals("accent2",(shapes.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(a,"schemeClr").item(0).attributes.getNamedItem("val").nodeValue)
        assertEquals(100.0 to 200.0,result.mapping.point(0.0,0.0))
        val parsed=org.openxmlformats.schemas.presentationml.x2006.main.SldDocument.Factory.parse(result.document)
        assertEquals(2,parsed.sld.cSld.spTree.sizeOfSpArray())
    }

    @Test fun linearGroupAlignmentUsesRemainingCanvasSpaceWithoutReordering() {
        val left=PptxSmartArtLayout.linear(1000.0,500.0,2,"fromL",200.0,100.0,20.0,"l","t")
        val right=PptxSmartArtLayout.linear(1000.0,500.0,2,"fromR",200.0,100.0,20.0,"r","b")
        assertEquals(PptxSmartArtLayout.Box(0.0,0.0,200.0,100.0),left[0])
        assertEquals(PptxSmartArtLayout.Box(220.0,0.0,200.0,100.0),left[1])
        assertEquals(PptxSmartArtLayout.Box(800.0,400.0,200.0,100.0),right[0])
        assertEquals(PptxSmartArtLayout.Box(580.0,400.0,200.0,100.0),right[1])
        val vertical=PptxSmartArtLayout.linear(1000.0,500.0,2,"fromB",200.0,100.0,20.0,"r","t")
        assertEquals(PptxSmartArtLayout.Box(800.0,120.0,200.0,100.0),vertical[0])
        assertEquals(PptxSmartArtLayout.Box(800.0,0.0,200.0,100.0),vertical[1])
    }

    @Test fun explicitHierarchyTemplatesFollowActualParentChildGraph() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/>
            <dgm:pt modelId="c"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Second</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="a"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Manager</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="b"><dgm:t><a:bodyPr/><a:p><a:r><a:t>First</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="root" destId="a" srcOrd="0"/>
            <dgm:cxn srcId="a" destId="c" srcOrd="1"/><dgm:cxn srcId="a" destId="b" srcOrd="0"/>
            </dgm:cxnLst></dgm:dataModel>""")
        val leaf="""<dgm:layoutNode name="shape" styleLbl="node1"><dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode>"""
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root"><dgm:alg type="hierChild"><dgm:param type="hierAlign" val="bCtrCh"/><dgm:param type="chDir" val="horz"/></dgm:alg>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="manager"><dgm:alg type="hierRoot"/>$leaf
            <dgm:layoutNode name="children"><dgm:alg type="hierChild"/><dgm:forEach axis="ch" ptType="node">
            <dgm:layoutNode name="report"><dgm:alg type="hierRoot"/>$leaf</dgm:layoutNode>
            </dgm:forEach></dgm:layoutNode></dgm:layoutNode></dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst><a:schemeClr val="accent2"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,10000.0,5000.0)
        val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        assertEquals(3,result.shapeCount)
        val shapes=result.document.getElementsByTagNameNS(p,"sp")
        fun label(i: Int)=(shapes.item(i) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent
        assertEquals(listOf("Manager","First","Second"),(0..2).map(::label))
        val boxes=(0..2).map { PptxShapeTransform.shape(shapes.item(it))!!.bounds }
        assertTrue(boxes[0].y<boxes[1].y)
        assertEquals(boxes[1].y,boxes[2].y,0.001)
        assertTrue(boxes[1].x<boxes[2].x)
        assertEquals(boxes[0].width,boxes[2].width,0.001)
        assertEquals(3,org.openxmlformats.schemas.presentationml.x2006.main.SldDocument.Factory.parse(result.document).sld.cSld.spTree.sizeOfSpArray())
        val recursive=layout.cloneNode(true) as org.w3c.dom.Document
        val loops=recursive.getElementsByTagNameNS(dgm,"forEach")
        val outer=loops.item(0) as org.w3c.dom.Element
        outer.setAttribute("name","recursiveChildren")
        val inner=loops.item(1) as org.w3c.dom.Element
        inner.removeAttribute("axis");inner.removeAttribute("ptType")
        while(inner.firstChild!=null) inner.removeChild(inner.firstChild)
        inner.setAttribute("ref","recursiveChildren")
        val recursiveResult=PptxSmartArtLayout.reconstruct(data,recursive,quick,colors,frame)
        val texts=recursiveResult.getElementsByTagNameNS(a,"t")
        assertEquals(listOf("Manager","First","Second"),(0 until texts.length).map { texts.item(it).textContent })
        // Exercise actual rendering, not just branch-selection in isolation.
        val manager=outer.getElementsByTagNameNS(dgm,"layoutNode").item(0) as org.w3c.dom.Element
        val children=buildList<org.w3c.dom.Node> {
            var child=manager.firstChild
            while(child!=null) { add(child);child=child.nextSibling }
        }
        val choose=recursive.createElementNS(dgm,"dgm:choose")
        val terminal=recursive.createElementNS(dgm,"dgm:if").apply {
            setAttribute("func","cnt");setAttribute("axis","ch");setAttribute("ptType","node")
            setAttribute("op","equ");setAttribute("val","0")
        }
        val direct=xml("""<dgm:layoutNode xmlns:dgm="$dgm"><dgm:alg type="sp"/><dgm:presOf axis="self"/><dgm:shape type="ellipse"/></dgm:layoutNode>""").documentElement
        while(direct.firstChild!=null) terminal.appendChild(recursive.importNode(direct.firstChild,true)).also {
            direct.removeChild(direct.firstChild)
        }
        val nonterminal=recursive.createElementNS(dgm,"dgm:else")
        for(child in children) nonterminal.appendChild(child)
        choose.appendChild(terminal);choose.appendChild(nonterminal);manager.appendChild(choose)
        val conditional=PptxSmartArtLayout.reconstruct(data,recursive,quick,colors,frame)
        val geometry=conditional.getElementsByTagNameNS(a,"prstGeom")
        assertEquals(listOf("rect","ellipse","ellipse"),(0 until geometry.length).map {
            (geometry.item(it) as org.w3c.dom.Element).getAttribute("prst")
        })
        inner.setAttribute("ref","missing")
        assertThrows(java.io.IOException::class.java) {
            PptxSmartArtLayout.reconstruct(data,recursive,quick,colors,frame)
        }
        // A disconnected/cyclic connection must not produce partial cards.
        val connections=data.getElementsByTagNameNS(dgm,"cxn")
        (connections.item(0) as org.w3c.dom.Element).setAttribute("srcId","b")
        assertTrue(runCatching { PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame) }.isFailure)
    }

    @Test fun repeatedCompositeCardsPreserveNestedSlotsTextAndColorCycle() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/><dgm:pt modelId="a"><dgm:t><a:bodyPr/><a:p><a:r><a:t>One</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="b"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Two</a:t></a:r></a:p></dgm:t></dgm:pt></dgm:ptLst>
            <dgm:cxnLst><dgm:cxn srcId="root" destId="a" srcOrd="0"/><dgm:cxn srcId="root" destId="b" srcOrd="1"/></dgm:cxnLst></dgm:dataModel>""")
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root"><dgm:alg type="lin"/><dgm:shape/>
            <dgm:constrLst><dgm:constr type="w" for="ch" forName="card" refType="w" fact=".4"/><dgm:constr type="h" for="ch" forName="card" refType="h" fact=".8"/></dgm:constrLst>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="card"><dgm:alg type="composite"/><dgm:shape/><dgm:constrLst>
            <dgm:constr type="w" for="ch" forName="back" refType="w"/><dgm:constr type="h" for="ch" forName="back" refType="h"/>
            <dgm:constr type="l" for="ch" forName="back" val="0"/><dgm:constr type="t" for="ch" forName="back" val="0"/>
            <dgm:constr type="w" for="ch" forName="title" refFor="ch" refForName="back" refType="w" fact=".8"/>
            <dgm:constr type="h" for="ch" forName="title" refType="h" fact=".5"/>
            <dgm:constr type="ctrX" for="ch" forName="title" refType="ctrX"/><dgm:constr type="ctrY" for="ch" forName="title" refType="ctrY"/>
            </dgm:constrLst><dgm:layoutNode name="back" styleLbl="node1"><dgm:alg type="sp"/><dgm:presOf axis="self"/><dgm:shape type="roundRect"/></dgm:layoutNode>
            <dgm:layoutNode name="title" styleLbl="node1"><dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="rect" hideGeom="true"/></dgm:layoutNode>
            </dgm:layoutNode></dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst meth="cycle"><a:schemeClr val="accent2"/><a:schemeClr val="accent3"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,1000.0,500.0)
        val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        assertEquals(4,result.shapeCount)
        val shapes=result.document.getElementsByTagNameNS(p,"sp")
        val back=PptxShapeTransform.shape(shapes.item(0))!!.bounds
        val title=PptxShapeTransform.shape(shapes.item(1))!!.bounds
        assertEquals(400.0,back.width,0.001)
        assertEquals(320.0,title.width,0.001)
        assertEquals(back.x+40,title.x,0.001)
        assertEquals(0,(shapes.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").length)
        assertEquals("One",(shapes.item(1) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent)
        assertEquals("Two",(shapes.item(3) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent)
        assertEquals("accent3",(shapes.item(2) as org.w3c.dom.Element).getElementsByTagNameNS(a,"schemeClr").item(0).attributes.getNamedItem("val").nodeValue)
        assertEquals(2,(shapes.item(1) as org.w3c.dom.Element).getElementsByTagNameNS(a,"noFill").length)
        assertEquals(4,org.openxmlformats.schemas.presentationml.x2006.main.SldDocument.Factory.parse(result.document).sld.cSld.spTree.sizeOfSpArray())
    }

    @Test fun rootCompositeExplicitNamedSlotsMapOrderedChildrenWithoutGuessing() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/>
            <dgm:pt modelId="b"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Two</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="a"><dgm:t><a:bodyPr/><a:p><a:r><a:t>One</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="root" destId="b" srcOrd="1"/><dgm:cxn srcId="root" destId="a" srcOrd="0"/></dgm:cxnLst></dgm:dataModel>""")
        fun slot(name: String,start: Int)= """<dgm:layoutNode name="$name"><dgm:alg type="tx"/><dgm:presOf axis="ch" ptType="node" st="$start" cnt="1"/><dgm:shape type="rect"/></dgm:layoutNode>"""
        fun constraints(name: String,factor: String)="""<dgm:constr type="w" for="ch" forName="$name" refType="w" fact=".4"/>
            <dgm:constr type="h" for="ch" forName="$name" refType="h"/>
            <dgm:constr type="l" for="ch" forName="$name" refType="w" fact="$factor"/>
            <dgm:constr type="t" for="ch" forName="$name" val="0"/>"""
        fun layout(second: Int)=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root"><dgm:alg type="composite"/><dgm:shape/>
            <dgm:constrLst>${constraints("left","0")}${constraints("right",".6")}</dgm:constrLst>
            ${slot("left",2)}${slot("right",second)}</dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst meth="cycle"><a:schemeClr val="accent2"/><a:schemeClr val="accent3"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,1000.0,500.0)
        val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout(1),quick,colors,frame),frame)
        assertEquals(2,result.shapeCount)
        val shapes=result.document.getElementsByTagNameNS(p,"sp")
        assertEquals("Two",(shapes.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent)
        assertEquals("One",(shapes.item(1) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent)
        assertEquals(600.0,PptxShapeTransform.shape(shapes.item(1))!!.bounds.x,0.001)
        val nested=layout(1)
        val slots=nested.getElementsByTagNameNS(dgm,"layoutNode")
        val left=slots.item(1) as org.w3c.dom.Element
        val replacement=xml("""<dgm:layoutNode xmlns:dgm="$dgm" name="left">
            <dgm:alg type="composite"/><dgm:presOf axis="ch" ptType="node" st="2" cnt="1"/><dgm:shape/>
            <dgm:constrLst><dgm:constr type="w" for="ch" forName="text" refType="w"/>
            <dgm:constr type="h" for="ch" forName="text" refType="h"/>
            <dgm:constr type="l" for="ch" forName="text" val="0"/>
            <dgm:constr type="t" for="ch" forName="text" val="0"/></dgm:constrLst>
            <dgm:layoutNode name="text"><dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode>
        </dgm:layoutNode>""").documentElement
        left.parentNode.replaceChild(nested.importNode(replacement,true),left)
        val nestedResult=PptxSmartArtLayout.reconstruct(data,nested,quick,colors,frame)
        assertEquals("Two",nestedResult.getElementsByTagNameNS(a,"t").item(0).textContent)
        val root=nested.getElementsByTagNameNS(dgm,"layoutNode").item(0)
        val rules=xml("""<dgm:ruleLst xmlns:dgm="$dgm">
            <dgm:rule type="w" for="des" forName="text" ptType="node" max=".005"/>
            </dgm:ruleLst>""").documentElement
        root.appendChild(nested.importNode(rules,true))
        val ruled=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,nested,quick,colors,frame),frame)
        val ruledShapes=ruled.document.getElementsByTagNameNS(p,"sp")
        assertEquals(180.0,PptxShapeTransform.shape(ruledShapes.item(0))!!.bounds.width,0.001)
        assertEquals(400.0,PptxShapeTransform.shape(ruledShapes.item(1))!!.bounds.width,0.001)
        assertThrows(java.io.IOException::class.java) {
            PptxSmartArtLayout.reconstruct(data,layout(2),quick,colors,frame)
        }
        assertThrows(java.io.IOException::class.java) {
            PptxSmartArtLayout.reconstruct(data,layout(3),quick,colors,frame)
        }
    }

    @Test fun rootConditionalBranchesUseFirstMatchingCountAndDoNotMutateSource() {
        val source=xml("""<dgm:layoutNode xmlns:dgm="$dgm">
            <dgm:choose>
                <dgm:if func="cnt" axis="ch" ptType="node" op="gte" val="3">
                    <dgm:alg type="snake"/>
                </dgm:if>
                <dgm:if func="cnt" axis="ch" ptType="node" op="equ" val="2">
                    <dgm:choose><dgm:if func="cnt" axis="ch" ptType="node" op="eqUnsupported" val="2"><dgm:alg type="lin"/></dgm:if></dgm:choose>
                </dgm:if>
                <dgm:else><dgm:alg type="cycle"/></dgm:else>
            </dgm:choose></dgm:layoutNode>""").documentElement
        fun algorithm(count: Int): String {
            val selected=PptxSmartArtLayout.selectRootBranches(source,count)
            return (selected.getElementsByTagNameNS(dgm,"alg").item(0) as org.w3c.dom.Element).getAttribute("type")
        }
        assertEquals("snake",algorithm(3))
        assertEquals("cycle",algorithm(1))
        assertThrows(java.io.IOException::class.java) { algorithm(2) }
        assertEquals(2,source.getElementsByTagNameNS(dgm,"choose").length)
    }

    @Test fun physicalLinearConstraintsUseMillimetresRatherThanRawEmus() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm"><dgm:ptLst><dgm:pt modelId="root" type="doc"/><dgm:pt modelId="a"/><dgm:pt modelId="b"/></dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="root" destId="a" srcOrd="0"/><dgm:cxn srcId="root" destId="b" srcOrd="1"/></dgm:cxnLst></dgm:dataModel>""")
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root"><dgm:alg type="lin"/><dgm:shape/><dgm:constrLst><dgm:constr type="w" for="ch" forName="node" val="10"/><dgm:constr type="h" for="ch" forName="node" val="5"/><dgm:constr type="sibSp" val="2"/></dgm:constrLst><dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="node" styleLbl="node1"><dgm:alg type="sp"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode></dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst><a:schemeClr val="accent2"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,1_000_000.0,500_000.0)
        val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        val shapes=result.document.getElementsByTagNameNS(p,"sp")
        val first=PptxShapeTransform.shape(shapes.item(0))!!.bounds
        val second=PptxShapeTransform.shape(shapes.item(1))!!.bounds
        assertEquals(360_000.0,first.width,0.001)
        assertEquals(180_000.0,first.height,0.001)
        assertEquals(72_000.0,second.x-first.x-first.width,0.001)
    }

    @Test fun balancedAndEndCanvasSnakeUseSavedNaturalSizesAndDirection() {
        fun breaks(flow: String,mode: String,fixed: Int?=null)=
            PptxSmartArtLayout.snakeBreak(340.0,220.0,7,100.0,100.0,20.0,flow,mode,fixed)
        assertEquals(3,breaks("row","bal"))
        assertEquals(3,breaks("col","bal"))
        assertEquals(3,breaks("row","endCnv"))
        assertEquals(2,breaks("col","endCnv"))
        assertEquals(4,breaks("row","fixed",4))
        assertThrows(IllegalArgumentException::class.java) { breaks("row","bal",4) }
        assertThrows(IllegalArgumentException::class.java) { breaks("row","fixed") }
        val boxes=PptxSmartArtLayout.snake(340.0,220.0,7,100.0,100.0,20.0,"row","tL",true,breaks("row","endCnv"))
        assertEquals(7,boxes.distinct().size)
        assertTrue(boxes[0].x<boxes[1].x && boxes[1].x<boxes[2].x)
        assertEquals(boxes[2].x,boxes[3].x,0.001)
        assertTrue(boxes.all { it.x>=-0.001 && it.y>=-0.001 && it.x+it.w<=340.001 && it.y+it.h<=220.001 })
    }

    @Test fun fixedSnakePreservesPartialTrackAndAllCornerDirections() {
        fun layout(flow: String,grow: String,reverse: Boolean)=
            PptxSmartArtLayout.snake(1000.0,1000.0,5,100.0,100.0,20.0,flow,grow,reverse,3)
        val row=layout("row","tL",true)
        assertTrue(row[0].x<row[1].x && row[1].x<row[2].x)
        assertTrue(row[3].y>row[2].y)
        assertEquals(row[2].x,row[3].x,0.001)
        assertEquals(row[1].x,row[4].x,0.001)
        val same=layout("row","tL",false)
        assertEquals(same[0].x,same[3].x,0.001)
        val col=layout("col","bR",true)
        assertTrue(col[0].y>col[1].y && col[1].y>col[2].y)
        assertTrue(col[3].x<col[2].x)
        assertEquals(col[2].y,col[3].y,0.001)
        for(flow in listOf("row","col")) for(grow in listOf("tL","tR","bL","bR")) {
            val boxes=layout(flow,grow,true)
            assertEquals(5,boxes.distinct().size)
            assertTrue(boxes.all { it.x>=0 && it.y>=0 && it.x+it.w<=1000 && it.y+it.h<=1000 })
        }
    }

    @Test fun cycleUsesClockwiseAnglesAndNoDuplicateFullCircleEndpoint() {
        val boxes=PptxSmartArtLayout.cycle(1000.0,1000.0,4,100.0,100.0,20.0,0.0,360.0)
        val centers=boxes.map { (it.x+it.w/2) to (it.y+it.h/2) }
        assertEquals(500.0,centers[0].first,0.001)
        assertTrue(centers[0].second<500.0)
        assertTrue(centers[1].first>500.0)
        assertTrue(centers[2].second>500.0)
        assertTrue(centers[3].first<500.0)
        assertEquals(4,centers.distinct().size)
        val partial=PptxSmartArtLayout.cycle(1000.0,1000.0,3,100.0,100.0,20.0,0.0,180.0)
        assertTrue(partial[1].x>partial[0].x)
        assertEquals(partial[0].x,partial[2].x,0.001)
    }

    @Test fun nestedGroupAndSeparateTextTransformStayInSavedOrder() {
        fun xfrm()="""<a:xfrm><a:off x="0" y="0"/><a:ext cx="1000" cy="1000"/></a:xfrm>"""
        fun shape(name: String,text: Boolean=false)="""<dsp:sp modelId="$name"><dsp:nvSpPr><dsp:cNvPr id="1" name="$name"/><dsp:cNvSpPr/></dsp:nvSpPr>
            <dsp:spPr>${xfrm()}<a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></dsp:spPr>
            ${if(text) """<dsp:txBody><a:bodyPr/><a:p><a:r><a:t>Saved label</a:t></a:r></a:p></dsp:txBody>
            <dsp:txXfrm><a:off x="10" y="20"/><a:ext cx="900" cy="800"/></dsp:txXfrm>""" else ""}</dsp:sp>"""
        val source=xml("""<dsp:drawing xmlns:dsp="$dsp" xmlns:a="$a"><dsp:spTree><dsp:grpSpPr/>
            ${shape("first",true)}<dsp:grpSp><dsp:grpSpPr><a:xfrm><a:off x="100" y="200"/><a:ext cx="1000" cy="1000"/>
            <a:chOff x="0" y="0"/><a:chExt cx="1000" cy="1000"/></a:xfrm></dsp:grpSpPr>${shape("nested")}</dsp:grpSp>
            ${shape("last")}</dsp:spTree></dsp:drawing>""")
        val normalized=PptxSmartArtCache.normalize(source,PptxShapeTransform.Rect(300.0,400.0,3000.0,2000.0))
        assertEquals(5,normalized.shapeCount)
        assertEquals(300.0 to 400.0,normalized.mapping.point(0.0,0.0))
        val names=normalized.document.getElementsByTagNameNS(p,"cNvPr")
        assertEquals(listOf("SmartArt cache","first","first text","SmartArt group","nested","last"),
            (0 until names.length).map { (names.item(it) as org.w3c.dom.Element).getAttribute("name") })
        val shapes=normalized.document.getElementsByTagNameNS(p,"sp")
        assertEquals(4,shapes.length)
        val overlay=shapes.item(1)
        val transform=requireNotNull(PptxShapeTransform.shape(overlay))
        assertEquals(10.0,transform.bounds.x,0.0)
        assertEquals(20.0,transform.bounds.y,0.0)
        assertEquals("Saved label",(overlay as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent)
        val parsed=org.openxmlformats.schemas.presentationml.x2006.main.SldDocument.Factory.parse(normalized.document)
        assertEquals(3,parsed.sld.cSld.spTree.sizeOfSpArray())
        assertEquals(1,parsed.sld.cSld.spTree.sizeOfGrpSpArray())
    }

    @Test fun directHierarchyCountDoesNotRejectGrandchildrenAndLeafConditionCanBeZero() {
        val model=xml("""<dgm:dataModel xmlns:dgm="$dgm"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/><dgm:pt modelId="a"/><dgm:pt modelId="b"/>
            </dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="root" destId="a" srcOrd="0"/>
            <dgm:cxn srcId="a" destId="b" srcOrd="0"/></dgm:cxnLst></dgm:dataModel>""")
        assertEquals(1,PptxSmartArtLayout.rootChildCount(model.documentElement))
        val conditional=xml("""<dgm:layoutNode xmlns:dgm="$dgm"><dgm:choose>
            <dgm:if func="cnt" axis="ch" ptType="node" op="equ" val="0"><dgm:alg type="sp"/></dgm:if>
            <dgm:else><dgm:alg type="hierRoot"/></dgm:else>
            </dgm:choose></dgm:layoutNode>""").documentElement
        val leaf=PptxSmartArtLayout.selectRootBranches(conditional,0)
        assertEquals("sp",(leaf.getElementsByTagNameNS(dgm,"alg").item(0) as org.w3c.dom.Element).getAttribute("type"))
        val nonLeaf=PptxSmartArtLayout.selectRootBranches(conditional,1)
        assertEquals("hierRoot",(nonLeaf.getElementsByTagNameNS(dgm,"alg").item(0) as org.w3c.dom.Element).getAttribute("type"))
        assertEquals(1,conditional.getElementsByTagNameNS(dgm,"choose").length)
    }

    @Test fun linkedSiblingTransitionsUseModelIdentityAndExplicitSlots() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/><dgm:pt modelId="b"/><dgm:pt modelId="a"/>
            <dgm:pt modelId="transition" type="sibTrans" cxnId="edge-a"/>
            </dgm:ptLst><dgm:cxnLst>
            <dgm:cxn modelId="edge-b" srcId="root" destId="b" srcOrd="1"/>
            <dgm:cxn modelId="edge-a" srcId="root" destId="a" srcOrd="0" sibTransId="transition"/>
            </dgm:cxnLst></dgm:dataModel>""")
        fun layout(shape: String,direction: String="fromL")=xml("""<dgm:layoutDef xmlns:dgm="$dgm">
            <dgm:layoutNode name="root"><dgm:alg type="lin"><dgm:param type="linDir" val="$direction"/></dgm:alg>
            <dgm:constrLst><dgm:constr type="w" for="ch" forName="card" refType="w" fact=".4"/>
            <dgm:constr type="h" for="ch" forName="card" refType="h" fact=".8"/>
            <dgm:constr type="w" for="ch" forName="link" refFor="ch" refForName="card" refType="w" fact=".25"/>
            <dgm:constr type="h" for="ch" forName="link" refFor="ch" refForName="card" refType="h" fact=".25"/></dgm:constrLst>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="card"><dgm:alg type="sp"/>
            <dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode>
            <dgm:forEach axis="followSib" ptType="sibTrans" cnt="1"><dgm:layoutNode name="link">
            <dgm:alg type="sp"/><dgm:presOf axis="self"/>$shape</dgm:layoutNode></dgm:forEach>
            </dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst><a:schemeClr val="accent2"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,1000.0,500.0)
        fun boxes(shape: String,direction: String="fromL"): List<PptxShapeTransform.Rect> {
            val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout(shape,direction),quick,colors,frame),frame)
            val shapes=result.document.getElementsByTagNameNS(p,"sp")
            return (0 until shapes.length).map { PptxShapeTransform.shape(shapes.item(it))!!.bounds }
        }
        val visible=boxes("""<dgm:shape type="chevron"/>""")
        assertEquals(3,visible.size)
        assertEquals(100.0,visible[1].width,0.001)
        assertEquals(100.0,visible[1].height,0.001)
        assertEquals(450.0,visible[1].x,0.001)
        assertEquals(200.0,visible[1].y,0.001)
        val spaces=boxes("<dgm:shape/>")
        assertEquals(2,spaces.size)
        assertEquals(100.0,spaces[1].x-spaces[0].x-spaces[0].width,0.001)
        val reverse=boxes("""<dgm:shape type="rect"/>""","fromR")
        assertTrue(reverse[0].x>reverse[1].x && reverse[1].x>reverse[2].x)
        (data.getElementsByTagNameNS(dgm,"pt").item(3) as org.w3c.dom.Element).setAttribute("cxnId","wrong")
        assertThrows(java.io.IOException::class.java) { boxes("<dgm:shape/>") }
    }

    @Test fun explicitAssistantIteratorPreservesIdentityAndDistinctTier() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="doc" type="doc"/><dgm:pt modelId="manager"/>
            <dgm:pt modelId="report"/><dgm:pt modelId="assistant" type="asst">
            <dgm:t><a:bodyPr/><a:p><a:r><a:t>Assistant</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="doc" destId="manager" srcOrd="0"/>
            <dgm:cxn srcId="manager" destId="report" srcOrd="0"/>
            <dgm:cxn srcId="manager" destId="assistant" srcOrd="1"/></dgm:cxnLst></dgm:dataModel>""")
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root">
            <dgm:alg type="hierChild"><dgm:param type="hierAlign" val="bCtrCh"/></dgm:alg>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="manager"><dgm:alg type="hierRoot"/>
            <dgm:layoutNode name="shape"><dgm:alg type="sp"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode>
            <dgm:layoutNode name="assistants"><dgm:alg type="hierChild"/><dgm:forEach axis="ch" ptType="asst">
            <dgm:layoutNode name="assistant"><dgm:alg type="tx"/><dgm:presOf axis="self" ptType="asst"/><dgm:shape type="ellipse"/></dgm:layoutNode>
            </dgm:forEach></dgm:layoutNode>
            <dgm:layoutNode name="reports"><dgm:alg type="hierChild"/><dgm:forEach axis="ch" ptType="node">
            <dgm:layoutNode name="report"><dgm:alg type="sp"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode>
            </dgm:forEach></dgm:layoutNode>
            </dgm:layoutNode></dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst><a:schemeClr val="accent2"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,1000.0,600.0)
        val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        val shapes=result.document.getElementsByTagNameNS(p,"sp")
        assertEquals(3,shapes.length)
        val boxes=(0..2).map { PptxShapeTransform.shape(shapes.item(it))!!.bounds }
        assertTrue(boxes[0].y<boxes[1].y && boxes[1].y<boxes[2].y)
        assertEquals("Assistant",(shapes.item(1) as org.w3c.dom.Element).getElementsByTagNameNS(a,"t").item(0).textContent)
        val manager=layout.getElementsByTagNameNS(dgm,"layoutNode").item(1) as org.w3c.dom.Element
        val assistantHolder=layout.getElementsByTagNameNS(dgm,"layoutNode").item(3)
        manager.removeChild(assistantHolder)
        assertThrows(java.io.IOException::class.java) { PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame) }
    }

    @Test fun conditionalIteratorUsesOneBasedStartStrideAndLimit() {
        assertEquals(5,PptxSmartArtLayout.iteratorCount(5,null,null,null))
        assertEquals(2,PptxSmartArtLayout.iteratorCount(5,"2",null,"2"))
        assertEquals(1,PptxSmartArtLayout.iteratorCount(5,"2","1","2"))
        assertEquals(0,PptxSmartArtLayout.iteratorCount(5,"6",null,null))
        assertEquals(3,PptxSmartArtLayout.iteratorCount(5,"1","0","2"))
        assertThrows(java.io.IOException::class.java) { PptxSmartArtLayout.iteratorCount(5,null,null,"0") }
        val node=xml("""<dgm:layoutNode xmlns:dgm="$dgm"><dgm:choose>
            <dgm:if func="cnt" axis="ch" ptType="node" st="2" step="2" cnt="1" op="equ" val="1">
                <dgm:alg type="lin"/>
            </dgm:if><dgm:else><dgm:alg type="cycle"/></dgm:else></dgm:choose></dgm:layoutNode>""").documentElement
        fun selected(count: Int)=(PptxSmartArtLayout.selectRootBranches(node,count)
            .getElementsByTagNameNS(dgm,"alg").item(0) as org.w3c.dom.Element).getAttribute("type")
        assertEquals("lin",selected(5))
        assertEquals("cycle",selected(1))
    }

    @Test fun smartArtRoundedAdjustmentUsesBoundedFractionalGuide() {
        assertEquals(0L,PptxSmartArtLayout.roundedAdjustment("1","0"))
        assertEquals(10000L,PptxSmartArtLayout.roundedAdjustment("1","0.1"))
        assertEquals(50000L,PptxSmartArtLayout.roundedAdjustment("1","0.5"))
        for(pair in listOf("0" to "0.1","2" to "0.1","1" to "-0.01",
            "1" to "0.50001","1" to "NaN","1" to "1e-100000")) {
            assertThrows(java.io.IOException::class.java) {
                PptxSmartArtLayout.roundedAdjustment(pair.first,pair.second)
            }
        }
    }

    @Test fun adaptiveLinearCompositeHierarchyRulesAdjustPrioritySpacingWidthAndFontSize() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/>
            <dgm:pt modelId="a"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Long Adaptive Headline Text Inside Narrow Box</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="b"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Two</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="c"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Three</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst>
            <dgm:cxn srcId="root" destId="a" srcOrd="0"/>
            <dgm:cxn srcId="root" destId="b" srcOrd="1"/>
            <dgm:cxn srcId="root" destId="c" srcOrd="2"/>
            </dgm:cxnLst></dgm:dataModel>""")
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root">
            <dgm:alg type="lin"/><dgm:shape/>
            <dgm:constrLst>
                <dgm:constr type="w" for="ch" forName="node" val="10"/>
                <dgm:constr type="h" for="ch" forName="node" val="8"/>
                <dgm:constr type="sibSp" val="4"/>
                <dgm:constr type="primFontSz" for="ch" forName="node" val="20"/>
            </dgm:constrLst>
            <dgm:ruleLst>
                <dgm:rule type="sibSp" fact="NaN" max="NaN" val="1"/>
                <dgm:rule type="w" for="ch" forName="node" val="4"/>
                <dgm:rule type="primFontSz" for="ch" forName="node" val="6"/>
            </dgm:ruleLst>
            <dgm:forEach axis="ch" ptType="node">
                <dgm:layoutNode name="node" styleLbl="node1">
                    <dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="rect"/>
                </dgm:layoutNode>
            </dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node1"><dgm:fillClrLst><a:schemeClr val="accent2"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,28.0*36_000.0,10.0*36_000.0)
        val result=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        val shapes=result.document.getElementsByTagNameNS(p,"sp")
        assertEquals(3,shapes.length)
        val boxes=(0 until 3).map { PptxShapeTransform.shape(shapes.item(it))!!.bounds }
        assertEquals(8.0*36_000.0,boxes[0].height,1.0)
        assertEquals(36_000.0,boxes[1].x-boxes[0].x-boxes[0].width,1.0)
        assertEquals((26.0/3.0)*36_000.0,boxes[0].width,10.0)
        val firstRPr=(shapes.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(a,"rPr").item(0) as org.w3c.dom.Element
        val sz=firstRPr.getAttribute("sz").toInt()
        assertTrue("Expected adapted font sz in [600..1999], got $sz",sz in 600..1999)
        assertEquals(3,org.openxmlformats.schemas.presentationml.x2006.main.SldDocument.Factory.parse(result.document).sld.cSld.spTree.sizeOfSpArray())

        val badRuleLayout=layout.cloneNode(true) as org.w3c.dom.Document
        val firstRule=badRuleLayout.getElementsByTagNameNS(dgm,"rule").item(0) as org.w3c.dom.Element
        firstRule.setAttribute("max","0.5")
        assertThrows(java.io.IOException::class.java) {
            PptxSmartArtLayout.reconstruct(data,badRuleLayout,quick,colors,frame)
        }

        val compData=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="root" type="doc"/>
            <dgm:pt modelId="x"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Card</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="root" destId="x" srcOrd="0"/></dgm:cxnLst></dgm:dataModel>""")
        val compLayout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root">
            <dgm:alg type="composite"/><dgm:shape/>
            <dgm:constrLst>
                <dgm:constr type="l" for="ch" forName="icon" val="0"/>
                <dgm:constr type="t" for="ch" forName="icon" val="0"/>
                <dgm:constr type="w" for="ch" forName="icon" val="6"/>
                <dgm:constr type="h" for="ch" forName="icon" refType="h"/>
                <dgm:constr type="l" for="ch" forName="label" refFor="ch" refForName="icon" refType="r"/>
                <dgm:constr type="t" for="ch" forName="label" val="0"/>
                <dgm:constr type="w" for="ch" forName="label" val="8"/>
                <dgm:constr type="h" for="ch" forName="label" refType="h"/>
            </dgm:constrLst>
            <dgm:ruleLst>
                <dgm:rule type="w" for="ch" forName="icon" val="2"/>
                <dgm:rule type="w" for="ch" forName="label" val="4"/>
            </dgm:ruleLst>
            <dgm:layoutNode name="icon" styleLbl="node1"><dgm:alg type="sp"/><dgm:shape type="ellipse"/></dgm:layoutNode>
            <dgm:layoutNode name="label" styleLbl="node1"><dgm:alg type="tx"/><dgm:presOf axis="ch" ptType="node" st="1" cnt="1"/><dgm:shape type="rect"/></dgm:layoutNode>
            </dgm:layoutNode></dgm:layoutDef>""")
        val compFrame=PptxShapeTransform.Rect(0.0,0.0,10.0*36_000.0,5.0*36_000.0)
        val compRes=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(compData,compLayout,quick,colors,compFrame),compFrame)
        val compShapes=compRes.document.getElementsByTagNameNS(p,"sp")
        assertEquals(2.0*36_000.0,PptxShapeTransform.shape(compShapes.item(0))!!.bounds.width,10.0)
        assertEquals(8.0*36_000.0,PptxShapeTransform.shape(compShapes.item(1))!!.bounds.width,10.0)

        val hierData=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="doc" type="doc"/><dgm:pt modelId="m"/><dgm:pt modelId="c1"/><dgm:pt modelId="c2"/>
            </dgm:ptLst><dgm:cxnLst><dgm:cxn srcId="doc" destId="m" srcOrd="0"/><dgm:cxn srcId="m" destId="c1" srcOrd="0"/><dgm:cxn srcId="m" destId="c2" srcOrd="1"/></dgm:cxnLst></dgm:dataModel>""")
        val hierLayout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root">
            <dgm:alg type="hierChild"><dgm:param type="hierAlign" val="bCtrCh"/></dgm:alg>
            <dgm:constrLst>
                <dgm:constr type="w" for="ch" forName="node" val="8"/>
                <dgm:constr type="h" for="ch" forName="node" val="4"/>
                <dgm:constr type="sibSp" val="4"/>
                <dgm:constr type="sp" val="2"/>
            </dgm:constrLst>
            <dgm:ruleLst>
                <dgm:rule type="sibSp" val="1"/>
                <dgm:rule type="w" for="ch" forName="node" val="4"/>
            </dgm:ruleLst>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="node"><dgm:alg type="hierRoot"/>
                <dgm:layoutNode name="leaf" styleLbl="node1"><dgm:alg type="sp"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode>
                <dgm:layoutNode name="kids"><dgm:alg type="hierChild"/><dgm:forEach axis="ch" ptType="node">
                    <dgm:layoutNode name="kid"><dgm:alg type="sp"/><dgm:presOf axis="self"/><dgm:shape type="rect"/></dgm:layoutNode>
                </dgm:forEach></dgm:layoutNode>
            </dgm:layoutNode></dgm:forEach></dgm:layoutNode></dgm:layoutDef>""")
        val hierFrame=PptxShapeTransform.Rect(0.0,0.0,17.0*36_000.0,12.0*36_000.0)
        val hierRes=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(hierData,hierLayout,quick,colors,hierFrame),hierFrame)
        val hierShapes=hierRes.document.getElementsByTagNameNS(p,"sp")
        assertEquals(3,hierShapes.length)
        assertEquals(8.0*36_000.0,PptxShapeTransform.shape(hierShapes.item(0))!!.bounds.width,10.0)
        assertEquals(4.0*36_000.0,PptxShapeTransform.shape(hierShapes.item(0))!!.bounds.height,10.0)

        // A rule on an intervening hierarchy template must reach its
        // named descendants, not the ancestor or unrelated nodes.
        val nested=hierLayout.cloneNode(true) as org.w3c.dom.Document
        val nodes=nested.getElementsByTagNameNS(dgm,"layoutNode")
        val owner=(0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
            .single { it.getAttribute("name")=="node" }
        val list=nested.createElementNS(dgm,"dgm:ruleLst")
        list.appendChild(nested.createElementNS(dgm,"dgm:rule").apply {
            setAttribute("type","w");setAttribute("for","des");setAttribute("forName","kid")
            setAttribute("ptType","node");setAttribute("max","3")
        })
        owner.appendChild(list)
        val nestedRes=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(hierData,nested,quick,colors,hierFrame),hierFrame)
        val nestedShapes=nestedRes.document.getElementsByTagNameNS(p,"sp")
        assertEquals(3,nestedShapes.length)
        assertEquals(8.0*36_000.0,PptxShapeTransform.shape(nestedShapes.item(0))!!.bounds.width,10.0)
        for(i in 1..2) assertEquals(3.0*36_000.0,PptxShapeTransform.shape(nestedShapes.item(i))!!.bounds.width,10.0)
    }

    @Test fun linearSmartArtCentersOmittedTextAlignmentAndPreservesFitAxisHeight() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="doc" type="doc"/>
            <dgm:pt modelId="n1"><dgm:t><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Ingest</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="n2"><dgm:t><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Sanitize</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="n3"><dgm:t><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Verify</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst>
            <dgm:cxn srcId="doc" destId="n1" srcOrd="0"/><dgm:cxn srcId="doc" destId="n2" srcOrd="1"/><dgm:cxn srcId="doc" destId="n3" srcOrd="2"/>
            </dgm:cxnLst></dgm:dataModel>""")
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root">
            <dgm:alg type="lin"><dgm:param type="linDir" val="fromL"/></dgm:alg>
            <dgm:constrLst><dgm:constr type="w" for="ch" forName="node" val="110"/><dgm:constr type="h" for="ch" forName="node" val="80"/><dgm:constr type="sibSp" val="12"/></dgm:constrLst>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="node" styleLbl="node0"><dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="roundRect"/></dgm:layoutNode></dgm:forEach>
            </dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node0"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node0"><dgm:fillClrLst><a:schemeClr val="accent1"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,127.0*36_000.0,127.0*36_000.0)
        val res=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        val shapes=res.document.getElementsByTagNameNS(p,"sp")
        assertEquals(3,shapes.length)
        val box0=PptxShapeTransform.shape(shapes.item(0))!!.bounds
        assertEquals(80.0*36_000.0,box0.height,10.0)
        val firstShape=shapes.item(0) as org.w3c.dom.Element
        val bodyPr=firstShape.getElementsByTagNameNS(a,"bodyPr").item(0) as org.w3c.dom.Element
        val pPr=firstShape.getElementsByTagNameNS(a,"pPr").item(0) as org.w3c.dom.Element
        assertEquals("ctr",bodyPr.getAttribute("anchor"))
        assertEquals("ctr",pPr.getAttribute("algn"))
    }

    @Test fun cycleInterpolationMatchesPowerPointTriangleWaveHslOnThreeNodes() {
        val data=xml("""<dgm:dataModel xmlns:dgm="$dgm" xmlns:a="$a"><dgm:ptLst>
            <dgm:pt modelId="doc" type="doc"/>
            <dgm:pt modelId="n1"><dgm:t><a:bodyPr/><a:p><a:r><a:t>One</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="n2"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Two</a:t></a:r></a:p></dgm:t></dgm:pt>
            <dgm:pt modelId="n3"><dgm:t><a:bodyPr/><a:p><a:r><a:t>Three</a:t></a:r></a:p></dgm:t></dgm:pt>
            </dgm:ptLst><dgm:cxnLst>
            <dgm:cxn srcId="doc" destId="n1" srcOrd="0"/><dgm:cxn srcId="doc" destId="n2" srcOrd="1"/><dgm:cxn srcId="doc" destId="n3" srcOrd="2"/>
            </dgm:cxnLst></dgm:dataModel>""")
        val layout=xml("""<dgm:layoutDef xmlns:dgm="$dgm"><dgm:layoutNode name="root">
            <dgm:alg type="lin"/><dgm:constrLst><dgm:constr type="w" for="ch" forName="node" val="10"/><dgm:constr type="h" for="ch" forName="node" val="10"/></dgm:constrLst>
            <dgm:forEach axis="ch" ptType="node"><dgm:layoutNode name="node" styleLbl="node0"><dgm:alg type="tx"/><dgm:presOf axis="self"/><dgm:shape type="roundRect"/></dgm:layoutNode></dgm:forEach>
            </dgm:layoutNode></dgm:layoutDef>""")
        val quick=xml("""<dgm:styleDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node0"><dgm:style><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef></dgm:style></dgm:styleLbl></dgm:styleDef>""")
        val colors=xml("""<dgm:colorsDef xmlns:dgm="$dgm" xmlns:a="$a"><dgm:styleLbl name="node0"><dgm:fillClrLst meth="cycle"><a:srgbClr val="2563EB"/><a:srgbClr val="EA580C"/><a:srgbClr val="16A34A"/></dgm:fillClrLst></dgm:styleLbl></dgm:colorsDef>""")
        val frame=PptxShapeTransform.Rect(0.0,0.0,100.0*36_000.0,40.0*36_000.0)
        val res=PptxSmartArtCache.normalize(PptxSmartArtLayout.reconstruct(data,layout,quick,colors,frame),frame)
        val shapes=res.document.getElementsByTagNameNS(p,"sp")
        fun fillHex(idx: Int): String=(shapes.item(idx) as org.w3c.dom.Element).getElementsByTagNameNS(a,"srgbClr").item(0).attributes.getNamedItem("val").nodeValue
        assertEquals("2563EB",fillHex(0))
        assertEquals("CED110",fillHex(1))
        assertEquals("CED110",fillHex(2))
    }

    @Test fun primaryFontBoundsPreserveShrinkOnlyRuleSemantics() {
        val (floor,cap)=PptxSmartArtLayout.fontScaleLimits(20.0,8.0,16.0,null)
        assertEquals(.4,floor,1e-9)
        assertEquals(.8,cap,1e-9)
        val factor=PptxSmartArtLayout.fontScaleLimits(20.0,null,null,.65)
        assertEquals(.65,factor.first,1e-9)
        assertEquals(1.0,factor.second,1e-9)
        val maxOnly=PptxSmartArtLayout.fontScaleLimits(20.0,null,14.0,null)
        assertEquals(.7,maxOnly.first,1e-9)
        assertEquals(.7,maxOnly.second,1e-9)
    }
}
