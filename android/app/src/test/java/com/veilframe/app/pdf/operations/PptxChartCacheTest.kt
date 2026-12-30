package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test

class PptxChartCacheTest {
    private fun xml(kind: String): String = """<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"><c:chart><c:plotArea>$kind</c:plotArea></c:chart></c:chartSpace>"""
    @Test fun slideCachePreservesSignedValuesAndCategoryOrder() {
        val series="""<c:ser><c:tx><c:v>Revenue</c:v></c:tx><c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>Alpha</c:v></c:pt><c:pt idx="1"><c:v>Beta</c:v></c:pt></c:strLit></c:cat><c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>-3</c:v></c:pt><c:pt idx="1"><c:v>7</c:v></c:pt></c:numLit></c:val></c:ser>"""
        val chart=OpenXmlDocumentParser.readPresentationChart(xml("""<c:barChart><c:barDir val="col"/><c:grouping val="clustered"/>$series</c:barChart>""").byteInputStream(),emptyMap())
        assertEquals("column",chart.kind)
        assertEquals(listOf("Alpha","Beta"),chart.categories)
        assertEquals(listOf(-3.0,7.0),chart.series.single().values)
    }
    @Test fun missingCachesAndUnsupportedChartTypesFailClosed() {
        for(kind in listOf("<c:radarChart/>","<c:lineChart/>"))
            assertTrue(runCatching { OpenXmlDocumentParser.readPresentationChart(xml(kind).byteInputStream(),emptyMap()) }.isFailure)
    }

    @Test fun dualAxisScaleHandlesReversedAxesPercentTicksAndIndependentZero() {
        val chart=XlsxCachedChart("Dual","combo",listOf("A","B"),listOf(
            XlsxCachedChart.Series("Volume",listOf(-500.0,1000.0),chartKind="column",valueAxisId="10"),
            XlsxCachedChart.Series("Rate",listOf(0.25,0.75),chartKind="line",valueAxisId="20")),
            valueAxes=listOf(XlsxCachedChart.ValueAxis("10","l",-1000.0,1000.0),
                XlsxCachedChart.ValueAxis("20","r",0.0,1.0,true,"0.0%")))
        val scales=SharedChartValueAxes.build(chart)
        assertEquals(0.25f,scales.getValue("10").fraction(-500.0),0.001f)
        assertEquals(0.5f,scales.getValue("10").zero(),0.001f)
        assertEquals(0.75f,scales.getValue("20").fraction(0.25),0.001f)
        assertEquals("100.0%",scales.getValue("20").tick(0f))
        assertEquals("0.0%",scales.getValue("20").tick(1f))
        assertTrue(SharedChartValueAxes.supportedFormat("0.0E+00"))
        assertFalse(SharedChartValueAxes.supportedFormat("##0.0E+00"))
        assertThrows(java.io.IOException::class.java) {
            SharedChartValueAxes.build(chart.copy(series=listOf(chart.series.first())))
        }
    }

    @Test fun explicitScientificAxisFormatsKeepSavedPrecisionAndExponentSign() {
        val axis=XlsxCachedChart.ValueAxis("2","l",-12_200_000.0,12_200_000.0,numberFormat="0.00E+00")
        val chart=XlsxCachedChart("Scientific","line",listOf("A","B"),listOf(
            XlsxCachedChart.Series("Value",listOf(-12_200_000.0,12_200_000.0),valueAxisId="2")),
            valueAxes=listOf(axis))
        val scale=SharedChartValueAxes.build(chart).getValue("2")
        assertEquals("-1.22E+07",scale.tick(0f))
        assertEquals("0.00E+00",scale.tick(0.5f))
        assertEquals("1.22E+07",scale.tick(1f))
        val small=SharedChartValueAxes.Scale(axis.copy(numberFormat="0.0E+00"),1.0,0.001,0.002)
        assertEquals("1.0E-03",small.tick(0f))
        assertEquals("2.0E-03",small.tick(1f))
        assertFalse(SharedChartValueAxes.supportedFormat("0.0000000E+00"))
        assertFalse(SharedChartValueAxes.supportedFormat("0.0E-00"))
    }

    @Test fun sharedChartInkPreservesNoFillMarkerOutlineDashAndPointOverrides() {
        val series="""<c:ser xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <c:spPr><a:ln cap="rnd" w="25400"><a:solidFill><a:srgbClr val="123456"/></a:solidFill><a:custDash><a:ds d="200000" sp="100000"/></a:custDash></a:ln></c:spPr>
            <c:marker><c:symbol val="circle"/><c:size val="8"/><c:spPr><a:noFill/><a:ln w="12700"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:ln></c:spPr></c:marker>
            <c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>A</c:v></c:pt><c:pt idx="1"><c:v>B</c:v></c:pt></c:strLit></c:cat>
            <c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>2</c:v></c:pt></c:numLit></c:val></c:ser>"""
        val chart=OpenXmlDocumentParser.readPresentationChart(xml("<c:lineChart>$series</c:lineChart>").byteInputStream(),emptyMap())
        val s=chart.series.single()
        assertEquals(XlsxCachedChart.Ink(0x123456),s.stroke?.ink)
        assertEquals("rnd",s.stroke?.cap)
        assertArrayEquals(floatArrayOf(4f,2f),SharedChartInk.dashes(s.stroke,2f),0.001f)
        assertEquals(XlsxCachedChart.Ink(null),s.markerFill)
        assertEquals(XlsxCachedChart.Ink(0xff0000),s.markerStroke?.ink)
        assertNull(SharedChartInk.resolved(s.markerFill,0x123456))
        val bare=series.replace(Regex("<c:spPr>.*?</c:spPr>",RegexOption.DOT_MATCHES_ALL),"")
            .replace(Regex("<c:marker>.*?</c:marker>",RegexOption.DOT_MATCHES_ALL),"")
        val pie=bare.replace("<c:cat>","""<c:dPt><c:idx val="0"/><c:spPr><a:noFill/></c:spPr></c:dPt>
            <c:dPt><c:idx val="1"/><c:spPr><a:solidFill><a:schemeClr val="accent1"><a:shade val="50000"/></a:schemeClr></a:solidFill></c:spPr></c:dPt><c:cat>""")
        val parsed=OpenXmlDocumentParser.readPresentationChart(xml("<c:pieChart>$pie<c:firstSliceAng val=\"90\"/></c:pieChart>").byteInputStream(),mapOf("accent1" to 0x204060))
        assertEquals(90,parsed.firstSliceAngle)
        assertNull(SharedChartInk.pointFill(parsed.series.single(),0,0xffffff))
        assertEquals(0x142c44,SharedChartInk.pointFill(parsed.series.single(),1,0xffffff))
        val exploded=bare.replace("<c:cat>","""<c:explosion val="10"/><c:dPt><c:idx val="1"/><c:explosion val="30"/></c:dPt><c:cat>""")
        val doughnut=OpenXmlDocumentParser.readPresentationChart(xml("<c:doughnutChart>$exploded<c:holeSize val=\"60\"/></c:doughnutChart>").byteInputStream(),emptyMap())
        assertEquals(60,doughnut.pieHolePercent)
        assertEquals(listOf(10,30),XlsxPieChartPainter.explosions(doughnut.series.single()))
        assertEquals(100f,XlsxPieChartPainter.fittedRadius(130f,listOf(10,30)),0.001f)
        val multi=OpenXmlDocumentParser.readPresentationChart(xml("<c:doughnutChart>$bare$bare<c:holeSize val=\"40\"/></c:doughnutChart>").byteInputStream(),emptyMap())
        val rings=XlsxPieChartPainter.rings(multi,100f)
        assertEquals(2,rings.size)
        assertEquals(40f,rings[0].inner,0.001f)
        assertEquals(70f,rings[0].outer,0.001f)
        assertEquals(rings[0].outer,rings[1].inner,0.001f)
        assertEquals(100f,rings[1].outer,0.001f)
        assertEquals(listOf(1.0/3,2.0/3),rings[1].shares)
        val invalid=pie.replace("idx val=\"1\"","idx val=\"0\"")
        assertTrue(runCatching { OpenXmlDocumentParser.readPresentationChart(xml("<c:pieChart>$invalid</c:pieChart>").byteInputStream(),mapOf("accent1" to 0x204060)) }.isFailure)
    }

    @Test fun chartLinearFillKeepsStopPositionsAndCommonOpacity() {
        val source="""<c:spPr xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:gradFill><a:gsLst><a:gs pos="10000"><a:srgbClr val="FF0000"><a:alpha val="50000"/></a:srgbClr></a:gs><a:gs pos="80000"><a:schemeClr val="accent1"><a:alpha val="50000"/></a:schemeClr></a:gs></a:gsLst><a:lin ang="5400000" scaled="0"/></a:gradFill></c:spPr>"""
        fun parse(s: String)=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(s.byteInputStream()).documentElement
        val ink=SharedChartInk.fill(parse(source),mapOf("accent1" to 0x0000ff))!!
        assertEquals(128,ink.alpha)
        val g=ink.gradient!!
        assertEquals(5400000,g.angle)
        assertFalse(g.scaled)
        assertEquals(listOf(0f,.1f,.8f,1f),g.stops.map { it.position })
        assertEquals(listOf(0xff0000,0xff0000,0x0000ff,0x0000ff),g.stops.map { it.rgb })
        val mixed=source.replace("val=\"accent1\"><a:alpha val=\"50000\"","val=\"accent1\"><a:alpha val=\"100000\"")
        assertThrows(IllegalArgumentException::class.java) { SharedChartInk.fill(parse(mixed),mapOf("accent1" to 0x0000ff)) }
        val variable=SharedChartInk.fill(parse(mixed),mapOf("accent1" to 0x0000ff),allowVariableOpacity=true)!!
        assertEquals(255,variable.alpha)
        assertEquals(listOf(128,128,255,255),variable.gradient!!.stops.map { it.alpha })
        val line=mixed.replace("<a:gradFill>","<a:ln w=\"12700\"><a:gradFill>").replace("</a:gradFill>","</a:gradFill></a:ln>")
        assertThrows(IllegalArgumentException::class.java) {
            SharedChartInk.stroke(parse(line),mapOf("accent1" to 0x0000ff))
        }
        val stroke=SharedChartInk.stroke(parse(line),mapOf("accent1" to 0x0000ff),allowGradient=true)!!
        assertEquals(1f,stroke.widthPt!!,0.001f)
        assertEquals(listOf(128,128,255,255),stroke.ink!!.gradient!!.stops.map { it.alpha })
    }

    @Test fun chartPaintAdapterWorksWithBothDomModesAndDeclaredAlternatePrefix() {
        val a="http://schemas.openxmlformats.org/drawingml/2006/main"
        val source="""<root xmlns:d="$a"><d:solidFill><d:srgbClr val="FF0000"><d:alpha val="50000"/></d:srgbClr></d:solidFill></root>"""
        fun parse(s: String,aware: Boolean)=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware=aware
        }.newDocumentBuilder().parse(s.byteInputStream()).documentElement
        for(aware in listOf(true,false)) {
            assertEquals(XlsxCachedChart.Ink(0xff0000,128),SharedChartInk.fill(parse(source,aware),emptyMap()))
            assertTrue(runCatching { SharedChartInk.fill(parse(source.replace(a,"urn:foreign"),aware),emptyMap()) }.isFailure)
        }
        val legacy="""<root><a:solidFill><a:srgbClr val="123456"/></a:solidFill></root>"""
        assertEquals(XlsxCachedChart.Ink(0x123456),SharedChartInk.fill(parse(legacy,false),emptyMap()))
        val series="""<c:ser xmlns:a="$a"><c:spPr><a:gradFill><a:gsLst><a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs><a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs></a:gsLst><a:path path="circle"><a:fillToRect l="50000" t="50000" r="50000" b="50000"/></a:path></a:gradFill></c:spPr><c:cat><c:strLit><c:ptCount val="1"/><c:pt idx="0"><c:v>A</c:v></c:pt></c:strLit></c:cat><c:val><c:numLit><c:ptCount val="1"/><c:pt idx="0"><c:v>1</c:v></c:pt></c:numLit></c:val></c:ser>"""
        val chart=OpenXmlDocumentParser.readPresentationChart(xml("<c:pieChart>$series</c:pieChart>").byteInputStream(),emptyMap())
        assertTrue(chart.series.single().fill!!.gradient!!.radial)
    }

    @Test fun chartRadialGradientAndSharedSaturationPreserveSavedColor() {
        val a="http://schemas.openxmlformats.org/drawingml/2006/main"
        val xml="""<a:spPr xmlns:a="$a"><a:gradFill><a:gsLst><a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs><a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs></a:gsLst><a:path path="circle"><a:fillToRect l="50000" t="50000" r="50000" b="50000"/></a:path></a:gradFill></a:spPr>"""
        fun parse(s: String)=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(s.byteInputStream()).documentElement
        val ink=SharedChartInk.fill(parse(xml),emptyMap())!!
        assertTrue(ink.gradient!!.radial)
        assertEquals(listOf(0xff0000,0x0000ff),ink.gradient.stops.map { it.rgb })
        val gray=SharedChartInk.fill(parse("""<a:spPr xmlns:a="$a"><a:solidFill><a:srgbClr val="804020"><a:satMod val="0"/></a:srgbClr></a:solidFill></a:spPr>"""),emptyMap())
        assertEquals(0x505050,gray!!.rgb)
    }

    @Test fun chartStrokeOfficeDefaultsAndFractionalDashesMatchShapeContract() {
        fun parse(body: String,inherited: XlsxCachedChart.Stroke?=null): XlsxCachedChart.Stroke {
            val node=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
                .newDocumentBuilder().parse("""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:ln>$body</a:ln></a:spPr>""".byteInputStream()).documentElement
            return SharedChartInk.stroke(node,emptyMap(),inherited)!!
        }
        assertEquals("round",parse("").join)
        assertEquals("round",XlsxCachedChart.Stroke().join)
        assertEquals(8f,parse("<a:miter/>").miterLimit,0f)
        val base=parse("""<a:miter lim="600000"/>""")
        assertEquals(6f,parse("<a:miter/>",base).miterLimit,0f)
        assertEquals(6f,parse("",base).miterLimit,0f)
        assertEquals(3f,parse("""<a:miter lim="300000"/>""",base).miterLimit,0f)
        assertEquals("bevel",parse("<a:bevel/>",base).join)
        assertEquals(8f,parse("<a:miter/>",parse("<a:bevel/>")).miterLimit,0f)
        val dash=parse("""<a:custDash><a:ds d="1000" sp="2000"/></a:custDash>""")
        assertArrayEquals(floatArrayOf(0.005f,0.01f),SharedChartInk.dashes(dash,0.5f),0.000001f)
        assertTrue(SharedChartInk.dashes(dash,0f).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { SharedChartInk.dashes(dash,Float.NaN) }
    }

    @Test fun translucentClosedChartInkAndPartialPointOutlineInheritance() {
        val series="""<c:ser xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <c:spPr><a:solidFill><a:srgbClr val="FF0000"><a:alpha val="80000"/><a:alphaMod val="50000"/><a:alphaOff val="10000"/></a:srgbClr></a:solidFill>
            <a:ln w="25400" cap="rnd"><a:solidFill><a:srgbClr val="0000FF"><a:alpha val="25000"/></a:srgbClr></a:solidFill><a:custDash><a:ds d="200000" sp="100000"/></a:custDash><a:bevel/></a:ln></c:spPr>
            <c:dPt><c:idx val="0"/><c:spPr><a:noFill/><a:ln w="38100"/></c:spPr></c:dPt>
            <c:dPt><c:idx val="1"/><c:spPr><a:ln><a:noFill/></a:ln></c:spPr></c:dPt>
            <c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>A</c:v></c:pt><c:pt idx="1"><c:v>B</c:v></c:pt></c:strLit></c:cat>
            <c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>2</c:v></c:pt></c:numLit></c:val></c:ser>"""
        val chart=OpenXmlDocumentParser.readPresentationChart(xml("<c:barChart><c:barDir val=\"col\"/><c:grouping val=\"clustered\"/>$series</c:barChart>").byteInputStream(),emptyMap())
        val s=chart.series.single()
        assertEquals(XlsxCachedChart.Ink(0xff0000,128),s.fill)
        assertNull(SharedChartInk.pointInk(s,0,0))
        val outline=SharedChartInk.pointStroke(s,0)!!
        assertEquals(XlsxCachedChart.Ink(0x0000ff,64),outline.ink)
        assertEquals(3f,outline.widthPt!!,0f)
        assertEquals("rnd",outline.cap)
        assertEquals("bevel",outline.join)
        assertArrayEquals(floatArrayOf(6f,3f),SharedChartInk.dashes(outline,3f),0.001f)
        assertNull(SharedChartInk.outlineInk(SharedChartInk.pointStroke(s,1),0))
        assertEquals(XlsxCachedChart.Ink(0xff0000,128),SharedChartInk.pointInk(s,1,0))
        val negative=series.replace("val=\"10000\"","val=\"-40000\"")
        val invisible=OpenXmlDocumentParser.readPresentationChart(xml("<c:barChart><c:barDir val=\"col\"/><c:grouping val=\"clustered\"/>$negative</c:barChart>").byteInputStream(),emptyMap())
        assertNull(SharedChartInk.pointInk(invisible.series.single(),1,0))
    }

    @Test fun logarithmicScaleUsesMultiplicativeSpacingAndRejectsZero() {
        val series="""<c:ser><c:cat><c:strLit><c:ptCount val="3"/><c:pt idx="0"><c:v>A</c:v></c:pt><c:pt idx="1"><c:v>B</c:v></c:pt><c:pt idx="2"><c:v>C</c:v></c:pt></c:strLit></c:cat><c:val><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>10</c:v></c:pt><c:pt idx="2"><c:v>100</c:v></c:pt></c:numLit></c:val></c:ser>"""
        val source=xml("""<c:lineChart>$series<c:axId val="1"/><c:axId val="2"/></c:lineChart>
            <c:catAx><c:axId val="1"/></c:catAx><c:valAx><c:axId val="2"/><c:scaling><c:logBase val="10"/><c:min val="1"/><c:max val="100"/></c:scaling><c:axPos val="l"/><c:numFmt formatCode="0"/></c:valAx>""")
        val chart=OpenXmlDocumentParser.readPresentationChart(source.byteInputStream(),emptyMap())
        val scale=SharedChartValueAxes.build(chart).getValue("2")
        assertEquals(0f,scale.fraction(1.0),0.001f)
        assertEquals(0.5f,scale.fraction(10.0),0.001f)
        assertEquals(1f,scale.fraction(100.0),0.001f)
        assertEquals("10",scale.tick(0.5f))
        assertEquals(0f,scale.zero(),0.001f)
        assertTrue(runCatching { OpenXmlDocumentParser.readPresentationChart(source.replace("<c:v>1</c:v>","<c:v>0</c:v>").byteInputStream(),emptyMap()) }.isFailure)
        assertTrue(runCatching { OpenXmlDocumentParser.readPresentationChart(source.replace("catAx","dateAx").byteInputStream(),emptyMap()) }.isFailure)
    }

    @Test fun logarithmicMinorGridUsesSavedBaseWithoutExplicitLinearUnits() {
        val series="""<c:ser><c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>A</c:v></c:pt><c:pt idx="1"><c:v>B</c:v></c:pt></c:strLit></c:cat><c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>100</c:v></c:pt></c:numLit></c:val></c:ser>"""
        val source=xml("""<c:lineChart>$series<c:axId val="1"/><c:axId val="2"/></c:lineChart>
            <c:catAx><c:axId val="1"/></c:catAx><c:valAx><c:axId val="2"/><c:scaling><c:logBase val="10"/><c:min val="1"/><c:max val="100"/></c:scaling><c:axPos val="l"/><c:minorGridlines/><c:minorTickMark val="out"/></c:valAx>""")
        val chart=OpenXmlDocumentParser.readPresentationChart(source.byteInputStream(),emptyMap())
        val scale=SharedChartValueAxes.build(chart).getValue("2")
        assertEquals(listOf(0f,.5f,1f),scale.ticks())
        assertEquals(16,scale.minorTicks().size)
    }

    @Test fun explicitScatterAxesRespectLogarithmicBoundsAndReversal() {
        val source=xml("""<c:scatterChart><c:scatterStyle val="lineMarker"/><c:ser>
            <c:xVal><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>10</c:v></c:pt><c:pt idx="2"><c:v>100</c:v></c:pt></c:numLit></c:xVal>
            <c:yVal><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>0</c:v></c:pt><c:pt idx="1"><c:v>5</c:v></c:pt><c:pt idx="2"><c:v>10</c:v></c:pt></c:numLit></c:yVal>
            </c:ser><c:axId val="21"/><c:axId val="22"/></c:scatterChart>
            <c:valAx><c:axId val="21"/><c:scaling><c:logBase val="10"/><c:min val="1"/><c:max val="100"/></c:scaling><c:axPos val="b"/><c:crossAx val="22"/><c:numFmt formatCode="0"/></c:valAx>
            <c:valAx><c:axId val="22"/><c:scaling><c:orientation val="maxMin"/><c:min val="0"/><c:max val="10"/></c:scaling><c:axPos val="l"/><c:crossAx val="21"/></c:valAx>""")
        val chart=OpenXmlDocumentParser.readPresentationChart(source.byteInputStream(),emptyMap())
        val (x,y)=XlsxScatterGeometry.build(chart)
        assertEquals(0.5f,x.fraction(10.0),0.001f)
        assertEquals("10",x.label(0.5f))
        assertEquals(1.5f,x.fraction(1000.0),0.001f)
        assertEquals(1f,y.fraction(0.0),0.001f)
        assertEquals(0f,y.fraction(10.0),0.001f)
        assertEquals(-0.5f,y.fraction(15.0),0.001f)
        assertTrue(runCatching { OpenXmlDocumentParser.readPresentationChart(source.replace("<c:v>1</c:v>","<c:v>0</c:v>").byteInputStream(),emptyMap()) }.isFailure)
        assertTrue(runCatching { OpenXmlDocumentParser.readPresentationChart(source.replace("crossAx val=\"21\"","crossAx val=\"999\"").byteInputStream(),emptyMap()) }.isFailure)
    }

    @Test fun wholeDayCacheAdmissionUsesExactDecimalRatherThanRoundedDouble() {
        assertEquals(44197L,SharedChartDates.serial("44197.000000"))
        assertEquals(44197L,SharedChartDates.serial("4.4197E4"))
        assertEquals(0L,SharedChartDates.serial("0"))
        assertNull(SharedChartDates.serial("44197.00000000000000001"))
        assertNull(SharedChartDates.serial("2958465.0000000000001"))
        assertNull(SharedChartDates.serial("1E-1000000"))
        assertNull(SharedChartDates.serial("NaN"))
        assertNull(SharedChartDates.serial("-1"))
    }

    @Test fun dateAxisUsesElapsedDaysAndRespectsCalendarEpoch() {
        val source=xml("""<c:lineChart><c:ser>
            <c:cat><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>44197</c:v></c:pt><c:pt idx="1"><c:v>44198</c:v></c:pt><c:pt idx="2"><c:v>44207</c:v></c:pt></c:numLit></c:cat>
            <c:val><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>2</c:v></c:pt><c:pt idx="2"><c:v>3</c:v></c:pt></c:numLit></c:val>
            </c:ser><c:axId val="1"/><c:axId val="2"/></c:lineChart>
            <c:dateAx><c:axId val="1"/><c:scaling><c:min val="44197"/><c:max val="44207"/></c:scaling><c:axPos val="b"/>
            <c:numFmt formatCode="yyyy-mm-dd"/><c:crossAx val="2"/><c:baseTimeUnit val="days"/><c:majorUnit val="5"/><c:majorTimeUnit val="days"/></c:dateAx>
            <c:valAx><c:axId val="2"/><c:scaling/><c:axPos val="l"/><c:crossAx val="1"/></c:valAx>""")
        fun parse(s: String)=OpenXmlDocumentParser.readPresentationChart(s.byteInputStream(),emptyMap())
        val chart=parse(source)
        val scale=SharedChartDates.build(chart)!!
        assertEquals(listOf("2021-01-01","2021-01-02","2021-01-11"),chart.categories)
        assertEquals(0.1f,scale.fractionAt(1),0.001f)
        assertEquals(listOf(44197L,44202L,44207L),scale.ticks)
        val reversed=parse(source.replace("<c:scaling><c:min", "<c:scaling><c:orientation val=\"maxMin\"/><c:min"))
        assertEquals(0.9f,SharedChartDates.build(reversed)!!.fractionAt(1),0.001f)
        assertEquals("1904-01-01",SharedChartDates.label(0,true,"yyyy-mm-dd"))
        assertEquals("1900-03-01",SharedChartDates.label(61,false,"yyyy-mm-dd"))
        assertThrows(IllegalArgumentException::class.java) { SharedChartDates.label(60,false,"yyyy-mm-dd") }
        assertTrue(runCatching { parse(source.replace("baseTimeUnit val=\"days\"","baseTimeUnit val=\"months\"")) }.isFailure)
        assertTrue(runCatching { parse(source.replace("<c:v>44198</c:v>","<c:v>44198.5</c:v>")) }.isFailure)
    }

    @Test fun dateColumnsUseOneDaySlotsAndSavedGapOverlapAcrossMissingDates() {
        val source=xml("""<c:barChart><c:barDir val="col"/><c:grouping val="clustered"/><c:ser>
            <c:cat><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>44197</c:v></c:pt><c:pt idx="1"><c:v>44198</c:v></c:pt><c:pt idx="2"><c:v>44207</c:v></c:pt></c:numLit></c:cat>
            <c:val><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>2</c:v></c:pt><c:pt idx="2"><c:v>3</c:v></c:pt></c:numLit></c:val>
            </c:ser><c:gapWidth val="150"/><c:overlap val="0"/><c:axId val="1"/><c:axId val="2"/></c:barChart>
            <c:dateAx><c:axId val="1"/><c:scaling><c:min val="44197"/><c:max val="44207"/></c:scaling><c:axPos val="b"/>
            <c:numFmt formatCode="yyyy-mm-dd"/><c:crossAx val="2"/><c:baseTimeUnit val="days"/><c:majorUnit val="5"/></c:dateAx>
            <c:valAx><c:axId val="2"/><c:scaling/><c:axPos val="l"/><c:crossAx val="1"/><c:crossBetween val="between"/></c:valAx>""")
        fun parse(s: String)=OpenXmlDocumentParser.readPresentationChart(s.byteInputStream(),emptyMap())
        val chart=parse(source)
        val scale=SharedChartDates.build(chart)!!
        assertEquals(0.5f/11,scale.fractionAt(0),0.001f)
        assertEquals(1f/11,scale.fractionAt(1)-scale.fractionAt(0),0.001f)
        assertEquals(9f/11,scale.fractionAt(2)-scale.fractionAt(1),0.001f)
        val first=scale.columnBand(0,0,1,false)
        val second=scale.columnBand(1,0,1,false)
        assertEquals(1f/(11*2.5f),first.second-first.first,0.001f)
        assertEquals(1f/11,second.first-first.first,0.001f)
        val clusterA=scale.columnBand(1,0,2,false)
        val clusterB=scale.columnBand(1,1,2,false)
        assertEquals(clusterA.second,clusterB.first,0.001f)
        val overlapping=SharedChartDates.build(parse(source.replace("overlap val=\"0\"","overlap val=\"50\"")))!!
        assertTrue(overlapping.columnBand(1,1,2,false).first<overlapping.columnBand(1,0,2,false).second)
        val reversed=SharedChartDates.build(parse(source.replace("<c:scaling><c:min","<c:scaling><c:orientation val=\"maxMin\"/><c:min")))!!
        assertEquals(1f-scale.fractionAt(0),reversed.fractionAt(0),0.001f)
        assertTrue(runCatching { parse(source.replace("baseTimeUnit val=\"days\"","baseTimeUnit val=\"months\"")) }.isFailure)
        assertTrue(runCatching { parse(source.replace("<c:v>44198</c:v>","<c:v>44197</c:v>")) }.isFailure)
        assertTrue(runCatching { parse(source.replace("gapWidth val=\"150\"","gapWidth val=\"501\"")) }.isFailure)
    }

    @Test fun monthAndYearBaseUnitsPreserveEmptyCalendarPeriods() {
        val chart=XlsxCachedChart("Periods","column",listOf("Jan","Feb","Apr"),listOf(
            XlsxCachedChart.Series("S",listOf(1.0,2.0,3.0))),
            dateAxis=XlsxCachedChart.DateAxis(listOf(44197L,44228L,44287L),false,null,null,false,1,"mmm-yy",
                "months",XlsxCachedChart.DateColumns(true,150,0),"months"))
        val scale=SharedChartDates.build(chart)!!
        assertEquals(listOf("Jan-21","Feb-21","Mar-21","Apr-21"),scale.ticks.map(scale::label))
        assertEquals(0.125f,scale.fractionAt(0),0.001f)
        assertEquals(0.375f,scale.fractionAt(1),0.001f)
        assertEquals(0.875f,scale.fractionAt(2),0.001f)
        val first=scale.columnBand(0,0,1,false)
        assertEquals(0.1f,first.second-first.first,0.001f)
        val midMonth=chart.copy(dateAxis=chart.dateAxis!!.copy(serials=listOf(44200L,44240L,44290L)))
        val midScale=SharedChartDates.build(midMonth)!!
        assertEquals(scale.fractionAt(1),midScale.fractionAt(1),0.001f)
        assertEquals(scale.fractionAt(2),midScale.fractionAt(2),0.001f)
        val year=chart.copy(kind="line",categories=listOf("2020","2021","2023"),
            dateAxis=chart.dateAxis!!.copy(serials=listOf(43831L,44197L,44927L),format="yyyy",
                majorUnit="years",baseUnit="years",columns=null))
        val annual=SharedChartDates.build(year)!!
        assertEquals(1f/3,annual.fractionAt(1),0.001f)
        assertEquals(listOf("2020","2021","2022","2023"),annual.ticks.map(annual::label))
        assertThrows(IllegalArgumentException::class.java) {
            SharedChartDates.build(chart.copy(dateAxis=chart.dateAxis!!.copy(serials=listOf(44197L,44198L,44287L))))
        }
    }

    @Test fun monthAndYearMajorTicksFollowRealCalendarWithoutEndOfMonthDrift() {
        val chart=XlsxCachedChart("Dates","line",listOf("A","B"),listOf(
            XlsxCachedChart.Series("S",listOf(1.0,2.0))),
            dateAxis=XlsxCachedChart.DateAxis(listOf(44227L,44286L),false,null,null,false,1,"yyyy-mm-dd","months"))
        val scale=SharedChartDates.build(chart)!!
        assertEquals(listOf("2021-01-31","2021-02-28","2021-03-31"),scale.ticks.map(scale::label))
        assertEquals(28f/59f,scale.fraction(scale.ticks[1]),0.001f)
        val annual=chart.copy(dateAxis=chart.dateAxis!!.copy(serials=listOf(43890L,44621L),majorUnit="years"))
        val years=SharedChartDates.build(annual)!!
        assertEquals(listOf("2020-02-29","2021-02-28","2022-02-28"),years.ticks.map(years::label))
    }

    @Test fun categoricalBarGapAndOverlapAreParsedAndSharedByAllRenderers() {
        val series="""<c:ser><c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>A</c:v></c:pt><c:pt idx="1"><c:v>B</c:v></c:pt></c:strLit></c:cat><c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>2</c:v></c:pt></c:numLit></c:val></c:ser>"""
        fun parse(settings: String,group: String="clustered")=OpenXmlDocumentParser.readPresentationChart(
            xml("""<c:barChart><c:barDir val="bar"/><c:grouping val="$group"/>$series$series$settings</c:barChart>""").byteInputStream(),emptyMap())
        val chart=parse("""<c:gapWidth val="100"/><c:overlap val="50"/>""")
        assertEquals(XlsxCachedChart.CategoryBars(100,50),chart.categoryBars)
        val a=SharedChartCategoryBars.band(chart.categoryBars,0,2,false)
        val b=SharedChartCategoryBars.band(chart.categoryBars,1,2,false)
        assertEquals(.2f,a.first,.0001f);assertEquals(.6f,a.second,.0001f)
        assertEquals(.4f,b.first,.0001f);assertEquals(.8f,b.second,.0001f)
        val disjoint=XlsxCachedChart.CategoryBars(0,-100)
        val c=SharedChartCategoryBars.band(disjoint,0,2,false)
        val d=SharedChartCategoryBars.band(disjoint,1,2,false)
        assertEquals(0f,c.first,.0001f);assertEquals(1f/3,c.second,.0001f)
        assertEquals(2f/3,d.first,.0001f);assertEquals(1f,d.second,.0001f)
        val stack=parse("""<c:gapWidth val="150"/><c:overlap val="100"/>""","stacked")
        assertEquals(SharedChartCategoryBars.band(stack.categoryBars,0,2,true),SharedChartCategoryBars.band(stack.categoryBars,1,2,true))
        for(settings in listOf("""<c:gapWidth val="501"/>""","""<c:overlap val="-101"/>""","""<c:gapWidth val="0"/><c:gapWidth val="1"/>"""))
            assertThrows(java.io.IOException::class.java) { parse(settings) }
        assertThrows(java.io.IOException::class.java) { parse("""<c:overlap val="0"/>""","stacked") }
    }

    @Test fun singleDateLineAutoAxisExpandsWithoutInventingObservations() {
        val chart=XlsxCachedChart("Single","line",listOf("Jan"),listOf(
            XlsxCachedChart.Series("S",listOf(1.0))),
            dateAxis=XlsxCachedChart.DateAxis(listOf(44197L),false,null,null,false,1,"yyyy-mm-dd"))
        val scale=SharedChartDates.build(chart)!!
        assertEquals(0f,scale.fractionAt(0),0f)
        assertEquals(listOf(44197L,44198L),scale.ticks)
        assertThrows(IllegalArgumentException::class.java) {
            SharedChartDates.build(chart.copy(dateAxis=chart.dateAxis!!.copy(minimum=44197L,maximum=44197L)))
        }
    }
    @Test fun logarithmicAutoMinimumCanExpandBelowSavedMaximumAtExactPower() {
        val axis=XlsxCachedChart.ValueAxis("2","l",null,100.0,false,null,10.0)
        val chart=XlsxCachedChart("Single","line",listOf("A"),listOf(
            XlsxCachedChart.Series("S",listOf(100.0),valueAxisId="2")),valueAxes=listOf(axis))
        val scale=SharedChartValueAxes.build(chart).getValue("2")
        assertEquals(1f,scale.fraction(100.0),0.001f)
        assertEquals(0f,scale.fraction(10.0),0.001f)
        assertThrows(IllegalArgumentException::class.java) {
            SharedChartValueAxes.build(chart.copy(valueAxes=listOf(axis.copy(minimum=100.0))))
        }
    }

    @Test fun dateAxisExpandsOnlyAutomaticSideAndFormatsDayFirstLabels() {
        val chart=XlsxCachedChart("Single","line",listOf("Jan"),listOf(
            XlsxCachedChart.Series("S",listOf(1.0))),
            dateAxis=XlsxCachedChart.DateAxis(listOf(44197L),false,44197L,null,false,1,"dd/mm/yyyy"))
        val a=SharedChartDates.build(chart)!!
        assertEquals(listOf(44197L,44198L),a.ticks)
        assertEquals("01/01/2021",a.label(44197))
        val b=SharedChartDates.build(chart.copy(dateAxis=chart.dateAxis!!.copy(minimum=null,maximum=44197)))!!
        assertEquals(listOf(44196L,44197L),b.ticks)
        assertEquals("January 2021",SharedChartDates.label(44197,false,"mmmm yyyy"))
    }
    @Test fun scatterAndValueAxisRejectInvalidGeometryAndPreserveOverflowingPercentUnits() {
        val axis=XlsxScatterGeometry.axis(listOf(1.0,2.0))
        assertThrows(IllegalArgumentException::class.java) { axis.fraction(Double.NaN) }
        val spec=XlsxCachedChart.ValueAxis("1","l",numberFormat="0%")
        assertThrows(IllegalArgumentException::class.java) { SharedChartValueAxes.Scale(spec,0.0,0.0,1.0) }
        val scale=SharedChartValueAxes.Scale(spec,1e308,0.0,1.0)
        assertThrows(IllegalArgumentException::class.java) { scale.tick(Float.NaN) }
        assertTrue(scale.tick(1f).endsWith("%"))
        assertEquals(312,scale.tick(1f).length)
    }

    @Test fun savedMajorUnitLabelsDoNotRoundTripThroughFloatCoordinates() {
        val axis=XlsxCachedChart.ValueAxis("2","l",1_000_000_000.0,2_000_000_000.0,
            numberFormat="0",majorUnit=300_000_000.0)
        val chart=XlsxCachedChart("Ticks","line",listOf("A","B"),listOf(
            XlsxCachedChart.Series("S",listOf(1_100_000_000.0,1_800_000_000.0),valueAxisId="2")),valueAxes=listOf(axis))
        val expected=listOf("1000000000","1300000000","1600000000","1900000000")
        val scale=SharedChartValueAxes.build(chart).getValue("2")
        assertEquals(expected,scale.ticks().map(scale::tick))
        val reverse=SharedChartValueAxes.build(chart.copy(valueAxes=listOf(axis.copy(reversed=true)))).getValue("2")
        assertEquals(expected.reversed(),reverse.ticks().map(reverse::tick))
    }

    @Test fun displayUnitsPreserveLabelsAndStyledGridlinesWhileRefusingInvalidChildren() {
        val series="""<c:ser><c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>A</c:v></c:pt><c:pt idx="1"><c:v>B</c:v></c:pt></c:strLit></c:cat>
            <c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>1000</c:v></c:pt><c:pt idx="1"><c:v>3000</c:v></c:pt></c:numLit></c:val></c:ser>"""
        fun parse(units: String,extraAxisXml: String="")=OpenXmlDocumentParser.readPresentationChart(xml(
            """<c:lineChart>$series<c:axId val="1"/><c:axId val="2"/></c:lineChart>
                <c:catAx><c:axId val="1"/><c:scaling/><c:axPos val="b"/><c:crossAx val="2"/></c:catAx>
                <c:valAx><c:axId val="2"/><c:scaling><c:min val="0"/><c:max val="4000"/></c:scaling>
                <c:axPos val="l"/><c:crossAx val="1"/><c:numFmt formatCode="0.0"/><c:majorUnit val="1000"/>
                <c:dispUnits>$units</c:dispUnits>$extraAxisXml</c:valAx>""").byteInputStream(),emptyMap())
        val chart=parse("""<c:builtInUnit val="thousands"/><c:dispUnitsLbl/>""")
        val scale=SharedChartValueAxes.build(chart).getValue("2")
        assertEquals(listOf("0.0","1.0","2.0","3.0","4.0"),scale.ticks().map(scale::tick))
        assertEquals("Thousands",scale.axis.displayUnitLabel)
        assertEquals(.75f,scale.fraction(3000.0),.001f)
        val customLbl=parse("""<c:custUnit val="2000"/><c:dispUnitsLbl><c:tx><c:v>x2K USD</c:v></c:tx></c:dispUnitsLbl>""")
        val custom=SharedChartValueAxes.build(customLbl).getValue("2")
        assertEquals(listOf("0.0","0.5","1.0","1.5","2.0"),custom.ticks().map(custom::tick))
        assertEquals("x2K USD",custom.axis.displayUnitLabel)
        val deleted=parse("""<c:builtInUnit val="thousands"/><c:dispUnitsLbl><c:delete val="1"/></c:dispUnitsLbl>""")
        assertNull(deleted.valueAxes.single().displayUnitLabel)
        val styled=parse("""<c:builtInUnit val="millions"/><c:dispUnitsLbl/>""",
            """<c:majorGridlines><c:spPr><a:ln xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" w="25400"><a:solidFill><a:srgbClr val="118844"/></a:solidFill><a:prstDash val="dash"/></a:ln></c:spPr></c:majorGridlines>
                <c:minorUnit val="500"/>
                <c:minorGridlines><c:spPr><a:ln xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" w="12700"><a:solidFill><a:srgbClr val="AAAAAA"/></a:solidFill><a:prstDash val="dot"/></a:ln></c:spPr></c:minorGridlines>
                <c:majorTickMark val="cross"/><c:minorTickMark val="out"/>""")
        val sAxis=styled.valueAxes.single()
        assertEquals("Millions",sAxis.displayUnitLabel)
        assertTrue(sAxis.majorGridlines && sAxis.minorGridlines)
        assertEquals(0x118844,sAxis.majorGridStroke?.ink?.rgb)
        assertEquals(2.0f,sAxis.majorGridStroke?.widthPt ?: 0f,0.001f)
        assertTrue(sAxis.majorGridStroke!!.dashRatios.isNotEmpty())
        assertEquals(0xAAAAAA,sAxis.minorGridStroke?.ink?.rgb)
        assertEquals("cross",sAxis.majorTickMark)
        for(bad in listOf("""<c:custUnit val="0"/>""",
            """<c:builtInUnit val="thousands"/><c:dispUnitsLbl><c:tx/></c:dispUnitsLbl>""",
            """<c:builtInUnit val="thousands"/><c:dispUnitsLbl><c:extLst/></c:dispUnitsLbl>""",
            """<c:builtInUnit val="thousands"/><c:custUnit val="1000"/>"""))
            assertTrue(runCatching { parse(bad) }.isFailure)
    }

    @Test fun minorGridAndTickMarksUseExactSavedLinearSpacing() {
        val axis=XlsxCachedChart.ValueAxis("2","l",0.0,10.0,majorUnit=3.0,
            minorUnit=1.0,minorGridlines=true,minorTickMark="cross")
        val scale=SharedChartValueAxes.Scale(axis,10.0,0.0,1.0)
        assertEquals(listOf(.1f,.2f,.4f,.5f,.7f,.8f),scale.minorTicks())
        val reverse=SharedChartValueAxes.Scale(axis.copy(reversed=true),10.0,0.0,1.0)
        assertEquals(6,reverse.minorTicks().size)
        for((a,b) in reverse.minorTicks().zip(listOf(.2f,.3f,.5f,.6f,.8f,.9f)))
            assertEquals(a,b,.00001f)
        for(bad in listOf(axis.copy(minorUnit=.001),axis.copy(minorUnit=3.0),
            axis.copy(minorTickMark="bad")))
            assertThrows(IllegalArgumentException::class.java) { SharedChartValueAxes.Scale(bad,10.0,0.0,1.0) }
    }

    @Test fun automaticLinearMinorTicksSubdivideResolvedMajorIntervals() {
        val axis=XlsxCachedChart.ValueAxis("2","l",0.0,10.0,minorGridlines=true)
        val scale=SharedChartValueAxes.Scale(axis,10.0,0.0,1.0)
        assertEquals(16,scale.minorTicks().size)
        assertTrue(scale.minorTicks().none { it in scale.ticks() })
        val saved=SharedChartValueAxes.Scale(axis.copy(majorUnit=3.0),10.0,0.0,1.0)
        assertEquals(13,saved.minorTicks().size)
        assertEquals(.06f,saved.minorTicks().first(),.00001f)
        assertEquals(.96f,saved.minorTicks().last(),.00001f)
        val reversed=SharedChartValueAxes.Scale(axis.copy(majorUnit=3.0,reversed=true),10.0,0.0,1.0)
        assertEquals(.04f,reversed.minorTicks().first(),.00001f)
        assertEquals(.94f,reversed.minorTicks().last(),.00001f)
    }

    @Test fun explicitMajorUnitsPreserveNonDivisibleAndReversedTickGrids() {
        val axis=XlsxCachedChart.ValueAxis("2","l",0.0,10.0,numberFormat="0",majorUnit=3.0)
        val chart=XlsxCachedChart("Ticks","line",listOf("A","B"),listOf(
            XlsxCachedChart.Series("S",listOf(1.0,8.0),valueAxisId="2")),valueAxes=listOf(axis))
        val scale=SharedChartValueAxes.build(chart).getValue("2")
        assertEquals(listOf(0f,.3f,.6f,.9f),scale.ticks())
        assertEquals(listOf("0","3","6","9"),scale.ticks().map(scale::tick))
        val reversed=SharedChartValueAxes.build(chart.copy(valueAxes=listOf(axis.copy(reversed=true)))).getValue("2")
        assertEquals(listOf("9","6","3","0"),reversed.ticks().map(reversed::tick))
        for(bad in listOf(axis.copy(majorUnit=0.0),axis.copy(majorUnit=.1),axis.copy(minimum=null),
            axis.copy(minimum=1.0,logBase=10.0))) assertThrows(IllegalArgumentException::class.java) {
            SharedChartValueAxes.build(chart.copy(valueAxes=listOf(bad)))
        }
    }

    @Test fun chartParsesLegendPlacementAndOptionalPlotAndChartFills() {
        val a="http://schemas.openxmlformats.org/drawingml/2006/main"
        val body="""<c:barChart><c:barDir val="col"/><c:grouping val="clustered"/>
            <c:ser><c:tx><c:v>Revenue</c:v></c:tx>
                <c:cat><c:strLit><c:ptCount val="1"/><c:pt idx="0"><c:v>Q1</c:v></c:pt></c:strLit></c:cat>
                <c:val><c:numLit><c:ptCount val="1"/><c:pt idx="0"><c:v>10</c:v></c:pt></c:numLit></c:val>
            </c:ser><c:axId val="1"/><c:axId val="2"/></c:barChart>
            <c:catAx><c:axId val="1"/><c:scaling/><c:axPos val="b"/><c:crossAx val="2"/></c:catAx>
            <c:valAx><c:axId val="2"/><c:scaling/><c:axPos val="l"/><c:crossAx val="1"/></c:valAx>"""
        val transparentXml="""<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="$a">
            <c:chart><c:plotArea>$body</c:plotArea><c:legend><c:legendPos val="b"/><c:overlay val="0"/></c:legend></c:chart>
        </c:chartSpace>"""
        val parsed=OpenXmlDocumentParser.readPresentationChart(transparentXml.byteInputStream(),emptyMap())
        assertNull(parsed.chartFill)
        assertNull(parsed.plotFill)
        assertEquals("b",parsed.legend?.position)
        assertEquals(false,parsed.legend?.overlay)

        val filledXml="""<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="$a">
            <c:spPr><a:solidFill><a:srgbClr val="F8FAFC"/></a:solidFill></c:spPr>
            <c:chart><c:plotArea><c:spPr><a:solidFill><a:srgbClr val="E2E8F0"/></a:solidFill></c:spPr>$body</c:plotArea></c:chart>
        </c:chartSpace>"""
        val filled=OpenXmlDocumentParser.readPresentationChart(filledXml.byteInputStream(),emptyMap())
        assertEquals(0xF8FAFC,filled.chartFill?.rgb)
        assertEquals(0xE2E8F0,filled.plotFill?.rgb)
    }

    @Test fun presentationChartExtractsExplicitTitleTypographyAndThemeAxisInk() {
        val a="http://schemas.openxmlformats.org/drawingml/2006/main"
        val chartXml="""<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="$a">
            <c:chart>
                <c:title><c:tx><c:rich><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr sz="1400"/><a:t>Styled Units Chart</a:t></a:r></a:p></c:rich></c:tx></c:title>
                <c:plotArea><c:barChart><c:barDir val="col"/><c:grouping val="clustered"/>
                    <c:ser><c:cat><c:strLit><c:ptCount val="1"/><c:pt idx="0"><c:v>Q1</c:v></c:pt></c:strLit></c:cat>
                        <c:val><c:numLit><c:ptCount val="1"/><c:pt idx="0"><c:v>10</c:v></c:pt></c:numLit></c:val></c:ser>
                    <c:axId val="1"/><c:axId val="2"/>
                </c:barChart><c:catAx><c:axId val="1"/><c:scaling/><c:axPos val="b"/><c:crossAx val="2"/></c:catAx>
                    <c:valAx><c:axId val="2"/><c:scaling/><c:axPos val="l"/><c:crossAx val="1"/></c:valAx></c:plotArea>
            </c:chart></c:chartSpace>"""
        val chart=OpenXmlDocumentParser.readPresentationChart(
            chartXml.byteInputStream(),mapOf("tx1" to 0x0F172A,"dk1" to 0x0F172A)
        )
        assertEquals(14f,chart.titleSizePt)
        assertEquals(false,chart.titleBold)
        assertEquals(0x0F172A,chart.axisTextRgb)
    }
}
