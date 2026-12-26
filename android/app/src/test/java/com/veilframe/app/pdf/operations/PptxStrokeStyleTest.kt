package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class PptxStrokeStyleTest {
    private fun line(attrs: String,body: String)=DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
        .newDocumentBuilder().parse("""<a:ln xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" $attrs>$body</a:ln>""".byteInputStream()).documentElement

    @Test fun explicitWidthCapJoinAndCustomDashes() {
        val spec=PptxStrokeStyle.parse(line("""w="25400" cap="rnd" """,
            """<a:bevel/><a:custDash><a:ds d="200000" sp="50%"/></a:custDash>"""),2f,1f)
        assertEquals(4f,spec.width,0.001f)
        assertEquals("rnd",spec.cap)
        assertEquals("bevel",spec.join)
        assertEquals(listOf(8f,2f),spec.dash)
    }

    @Test fun presetSolidAndDashedUseActualWidth() {
        val dashed=PptxStrokeStyle.parse(line("""w="12700" ""","""<a:prstDash val="dash"/>"""),2f,1f)
        assertEquals(listOf(6f,8f),dashed.dash)
        assertTrue(PptxStrokeStyle.parse(line("","""<a:prstDash val="solid"/>"""),2f,1f).dash.isEmpty())
    }

    @Test fun dotPatternCompensatesSquareAndRoundCapExtension() {
        // PowerPoint 16.0 renders prstDash="dot" with ~1w square dots and ~3w gaps (4w pitch).
        val sqDot=PptxStrokeStyle.parse(line("""w="38100" cap="sq" ""","""<a:prstDash val="dot"/>"""),2f,1f,straightConnector=true)
        assertEquals(listOf(0.3f,23.7f),sqDot.dash.map { Math.round(it*10f)/10f })
        val flatDot=PptxStrokeStyle.parse(line("""w="38100" cap="flat" ""","""<a:prstDash val="dot"/>"""),2f,1f,straightConnector=true)
        assertEquals(listOf(6f,18f),flatDot.dash)
    }

    @Test fun officeJoinDefaultsAndSameKindInheritanceArePreserved() {
        val empty=line("","")
        val implicit=PptxStrokeStyle.parse(empty,1f,1f)
        assertEquals("round",implicit.join)
        assertEquals("round",PptxStrokeStyle.Spec(1f).join)
        val miter=line("","""<a:miter/>""")
        val explicit=PptxStrokeStyle.parse(miter,1f,1f)
        assertEquals("miter",explicit.join)
        assertEquals(8f,explicit.miter,0f)
        val base=line("","""<a:miter lim="600000"/>""")
        assertEquals(6f,PptxStrokeStyle.parse(miter,1f,1f,inherited=base).miter,0f)
        assertEquals(6f,PptxStrokeStyle.parse(empty,1f,1f,inherited=base).miter,0f)
        assertEquals(3f,PptxStrokeStyle.parse(line("","""<a:miter lim="300%"/>"""),1f,1f,inherited=base).miter,0f)
        assertEquals(8f,PptxStrokeStyle.parse(miter,1f,1f,inherited=line("","""<a:bevel/>""")).miter,0f)
        assertEquals("bevel",PptxStrokeStyle.parse(line("","""<a:bevel/>"""),1f,1f,inherited=base).join)
        assertTrue(runCatching { PptxStrokeStyle.parse(line("","""<a:miter lim="50000"/>"""),1f,1f) }.isFailure)
    }

    @Test fun thinDashesUseActualWidthRatherThanOnePixelFloor() {
        val custom=line("""w="6350" ""","""<a:custDash><a:ds d="200000" sp="100000"/></a:custDash>""")
        val spec=PptxStrokeStyle.parse(custom,1f,1f)
        assertEquals(0.5f,spec.width,0f)
        assertEquals(listOf(1f,0.5f),spec.dash)
        val preset=PptxStrokeStyle.parse(line("""w="6350" ""","""<a:prstDash val="dash"/>"""),1f,1f)
        assertEquals(listOf(1.5f,2f),preset.dash)
        val zero=PptxStrokeStyle.parse(line("""w="0" ""","""<a:prstDash val="dash"/>"""),1f,1f)
        assertTrue(zero.dash.isEmpty())
    }

    @Test fun centeredClosedCompoundCapsAreAdmittedAndContinuousSeamsHaveNoCaps() {
        val spec=PptxStrokeStyle.parse(line("""w="152400" cmpd="dbl" cap="rnd" """,
            """<a:prstDash val="dash"/>"""),1f,1f,closedOutline=true)
        assertEquals("rnd",spec.cap)
        assertEquals("dbl",spec.compound)
        assertEquals(listOf(PptxClosedOutline.Cap(20f,false,20f),PptxClosedOutline.Cap(40f,true,10f)),
            PptxClosedOutline.dashCaps(50f,listOf(20f,20f)))
        assertEquals(listOf(PptxClosedOutline.Cap(0f,true,20f),PptxClosedOutline.Cap(20f,false,20f)),
            PptxClosedOutline.dashCaps(40f,listOf(20f,20f)))
        assertTrue(PptxClosedOutline.dashCaps(10f,listOf(20f,20f)).isEmpty())
        val asym=PptxStrokeStyle.parse(line("""cmpd="thickThin" cap="rnd" algn="in" """,
            """<a:prstDash val="dash"/>"""),1f,1f,closedOutline=true)
        assertEquals("thickThin",asym.compound)
        assertEquals("in",asym.alignment)
    }

    @Test fun connectorUsesSharedNamedColorAndTransforms() {
        val root=DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }.newDocumentBuilder().parse(
            """<p:cxnSp xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:spPr><a:prstGeom prst="line"/><a:ln w="12700"><a:solidFill><a:prstClr val="red"><a:hueOff val="7200000"/><a:alpha val="50000"/></a:prstClr></a:solidFill></a:ln></p:spPr></p:cxnSp>""".byteInputStream()).documentElement
        val result=PptxConnectorRenderer.resolve(root,1f,1f,{null},{null})!!
        assertEquals(0x8000ff00.toInt(),result.color)
        assertEquals(1f,result.spec.width,0.001f)
    }

    @Test fun refusesInvalidOrUnsupportedOutlines() {
        for(n in listOf(line("""w="-1" """,""),line("""cmpd="dbl" """,""),
            line("","""<a:custDash><a:ds d="0" sp="100000"/></a:custDash>"""),
            line("","""<a:headEnd type="triangle"/>""")))
            assertTrue(runCatching { PptxStrokeStyle.parse(n,1f,1f) }.isFailure)
    }
    @Test fun multiLevelInheritanceResolvesWidthDashCapAndMiterIndependently() {
        val local=line("","""<a:miter/>""")
        val layout=line("""cap="rnd" ""","")
        val master=line("""w="25400" ""","""<a:miter lim="600000"/>""")
        val theme=line("","""<a:prstDash val="dash"/>""")
        val result=PptxStrokeStyle.parse(local,1f,1f,inherited=layout,additionalInherited=listOf(master,theme))
        assertEquals(2f,result.width,0f)
        assertEquals("rnd",result.cap)
        assertEquals(6f,result.miter,0f)
        assertEquals(listOf(6f,8f),result.dash)
        val blocked=PptxStrokeStyle.parse(local,1f,1f,inherited=line("","""<a:bevel/>"""),
            additionalInherited=listOf(master,theme))
        assertEquals(8f,blocked.miter,0f)
    }
    @Test fun inheritedGradientUsesWholeStopListAndCompatibleShadeAttributes() {
        fun gradient(body: String)=DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse("""<a:gradFill xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">$body</a:gradFill>""".byteInputStream()).documentElement
        val local=gradient("""<a:lin ang="5400000"/>""")
        val theme=gradient("""<a:gsLst><a:gs pos="0"><a:schemeClr val="phClr"/></a:gs><a:gs pos="100000"><a:srgbClr val="FFFFFF"/></a:gs></a:gsLst><a:lin ang="0" scaled="0"/>""")
        val resolved=PptxTablePaint.parseGradientChain(listOf(PptxTableStyle.Fill(local),
            PptxTableStyle.Fill(theme,0xff123456.toInt()))) { null } as PptxTablePaint.Fill.Linear
        assertEquals(5400000,resolved.angle)
        assertFalse(resolved.scaled)
        assertEquals(0xff123456.toInt(),resolved.stops.first().color)
        val malformed=gradient("""<a:gsLst/><a:lin/>""")
        assertThrows(IllegalArgumentException::class.java) {
            PptxTablePaint.parseGradientChain(listOf(PptxTableStyle.Fill(malformed),PptxTableStyle.Fill(theme))) { null }
        }
    }
    @Test fun gradientEndpointRadiusFollowsOfficeArrowheadSizeRules() {
        assertEquals(2f,PptxConnectorRenderer.gradientEndpointRadius(4f,PptxStrokeStyle.End()),0f)
        assertEquals(10f,PptxConnectorRenderer.gradientEndpointRadius(4f,PptxStrokeStyle.End("diamond","lg","sm")),0f)
        assertEquals(10f,PptxConnectorRenderer.gradientEndpointRadius(4f,PptxStrokeStyle.End("oval","sm","lg")),0f)
        val expected=(2*1.8*kotlin.math.hypot(1.5,3.0)).toFloat()
        assertEquals(expected,PptxConnectorRenderer.gradientEndpointRadius(4f,PptxStrokeStyle.End("triangle")),0.0001f)
        assertTrue(PptxConnectorRenderer.gradientEndpointRadius(4f,PptxStrokeStyle.End("arrow"))>expected)
    }
}
