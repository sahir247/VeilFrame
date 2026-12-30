package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import java.io.IOException

class PptxTableStyleTest {
    private val a="http://schemas.openxmlformats.org/drawingml/2006/main"
    private val p="http://schemas.openxmlformats.org/presentationml/2006/main"
    private fun xml(source: String)=DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
        .newDocumentBuilder().parse(InputSource(StringReader(source))).documentElement

    @Test fun cornerAndBandRegionsApplyInDocumentedOrder() {
        val f=PptxTableStyle.Flags(true,true,true,true,true,true)
        assertEquals(listOf("wholeTbl","firstCol","firstRow","nwCell"),PptxTableStyle.regions(0,0,5,5,f))
        assertEquals(listOf("wholeTbl","band1H","band2V"),PptxTableStyle.regions(1,2,5,5,f))
        assertEquals(listOf("wholeTbl","band2H","band1V"),PptxTableStyle.regions(2,1,5,5,f))
        assertEquals(listOf("wholeTbl","lastCol","lastRow","seCell"),PptxTableStyle.regions(4,4,5,5,f))
        assertTrue(PptxTableStyle.priority("nwCell")>PptxTableStyle.priority("firstRow"))
    }

    @Test fun explicitStyleIdAndDefaultResolveButUnknownIdentityFails() {
        val id="{12345678-1234-1234-1234-123456789ABC}"
        val list=xml("""<a:tblStyleLst xmlns:a="$a" def="$id"><a:tblStyle styleId="$id"><a:wholeTbl/></a:tblStyle></a:tblStyleLst>""")
        val pr=xml("""<a:tblPr xmlns:a="$a"><a:tableStyleId>$id</a:tableStyleId></a:tblPr>""")
        assertEquals(id,PptxTableStyle.attr(PptxTableStyle.select(pr,list),"styleId"))
        assertEquals(id,PptxTableStyle.attr(PptxTableStyle.select(null,list),"styleId"))
        assertThrows(IOException::class.java) { PptxTableStyle.select(pr,null) }
        assertNull(PptxTableStyle.select(null,null))
    }

    @Test fun conditionalTextCascadesAndExplicitFalseAndColorWin() {
        val style=xml("""<a:tblStyle xmlns:a="$a"><a:wholeTbl><a:tcTxStyle b="on"><a:schemeClr val="tx1"/></a:tcTxStyle></a:wholeTbl>
            <a:firstRow><a:tcTxStyle i="on"/></a:firstRow><a:nwCell><a:tcTxStyle b="off"/></a:nwCell></a:tblStyle>""")
        val layers=PptxTableStyle.layers(style,0,0,3,3,PptxTableStyle.Flags(firstRow=true,firstCol=true))
        val base=PptxTableStyle.textStyle(layers) { 0xff123456.toInt() }
        assertEquals(PptxTableStyle.TextStyle(0xff123456.toInt(),false,true),base)
        val run=xml("""<a:r xmlns:a="$a"><a:rPr b="1" i="0"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:rPr></a:r>""")
        val resolved=PptxTableStyle.runStyle(base,null,run) { null }
        assertEquals(PptxTableStyle.TextStyle(0xffff0000.toInt(),true,false),resolved)
    }

    @Test fun themeFillReferencePreservesPlaceholderAlphaAndNoStyleIsExplicit() {
        val cell=xml("""<a:tcStyle xmlns:a="$a"><a:fillRef idx="1"><a:srgbClr val="204060"/></a:fillRef></a:tcStyle>""")
        val base=xml("""<a:solidFill xmlns:a="$a"><a:schemeClr val="phClr"><a:alpha val="50000"/></a:schemeClr></a:solidFill>""")
        val fill=requireNotNull(PptxTableStyle.inheritedFill(cell,{ if(it==1) base else null },{ null }))
        assertEquals(0x80204060.toInt(),PptxTableStyle.solid(fill.node,{ null },fill.placeholder))
        val none=xml("""<a:tcStyle xmlns:a="$a"><a:fillRef idx="0"><a:srgbClr val="FFFFFF"/></a:fillRef></a:tcStyle>""")
        val noFill=requireNotNull(PptxTableStyle.inheritedFill(none,{ null },{ null }))
        assertNull(PptxTableStyle.solid(noFill.node,{ null }))
    }

    @Test fun interiorAndPerimeterBordersAreDistinct() {
        val f=PptxTableStyle.Flags()
        assertEquals("insideH",PptxTableStyle.borderRole("wholeTbl","lnB",0,0,4,4,f))
        assertEquals("bottom",PptxTableStyle.borderRole("wholeTbl","lnB",3,0,4,4,f))
        assertEquals("insideV",PptxTableStyle.borderRole("wholeTbl","lnR",0,1,4,4,f))
        assertEquals("right",PptxTableStyle.borderRole("wholeTbl","lnR",0,3,4,4,f))
        assertEquals("bottom",PptxTableStyle.borderRole("band1H","lnB",1,2,4,4,f))
    }

    @Test fun actualColorMapOverridesMasterAndPreservesSystemColor() {
        val theme=xml("""<a:theme xmlns:a="$a"><a:themeElements><a:clrScheme><a:dk1><a:sysClr val="windowText" lastClr="112233"/></a:dk1>
            <a:lt1><a:srgbClr val="FFFFFF"/></a:lt1><a:accent1><a:srgbClr val="AA0000"/></a:accent1></a:clrScheme></a:themeElements></a:theme>""")
        val master=xml("""<p:sldMaster xmlns:p="$p"><p:clrMap tx1="dk1"/></p:sldMaster>""")
        val slide=xml("""<p:sld xmlns:p="$p" xmlns:a="$a"><p:clrMapOvr><a:overrideClrMapping tx1="accent1"/></p:clrMapOvr></p:sld>""")
        assertEquals(0xff112233.toInt(),PptxTableStyle.themeColors(theme,null,null,master)["tx1"])
        assertEquals(0xffaa0000.toInt(),PptxTableStyle.themeColors(theme,slide,null,master)["tx1"])
    }

    @Test fun rtlReadingOrderMapsMergesAndPhysicalCornerBorders() {
        val f=PptxTableStyle.flags(xml("""<a:tblPr xmlns:a="$a" rtl="on" firstRow="1" firstCol="1" lastCol="1"/>"""))
        assertTrue(f.rtl)
        assertEquals(2,PptxTableRenderer.physicalColumn(0,2,4,true))
        assertEquals(0,PptxTableRenderer.physicalColumn(3,1,4,true))
        assertEquals(0,PptxTableRenderer.physicalColumn(0,2,4,false))
        assertEquals(listOf("wholeTbl","firstCol","firstRow","neCell"),PptxTableStyle.regions(0,0,3,4,f))
        assertEquals(listOf("wholeTbl","lastCol","firstRow","nwCell"),PptxTableStyle.regions(0,3,3,4,f))
        assertEquals("right",PptxTableStyle.borderRole("firstCol","lnR",0,3,3,4,f))
        assertEquals("left",PptxTableStyle.borderRole("lastCol","lnL",0,0,3,4,f))
    }

    @Test fun rectangularPathGradientUsesSavedFocusAndStops() {
        val gradient=xml("""<a:gradFill xmlns:a="$a"><a:gsLst><a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs><a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs></a:gsLst><a:path path="rect"><a:fillToRect l="25000" t="25000" r="25000" b="0"/></a:path></a:gradFill>""")
        val fill=PptxTablePaint.parse(gradient,{null}) as PptxTablePaint.Fill.PathGradient
        assertEquals(PptxTablePaint.Focus(.25f,.25f,.75f,1f),fill.focus)
        assertEquals(0f,PptxTablePaint.pathFraction(.5f,.8f,fill.focus),0.001f)
        assertEquals(.5f,PptxTablePaint.pathFraction(.125f,.5f,fill.focus),0.001f)
        assertEquals(1f,PptxTablePaint.pathFraction(.5f,0f,fill.focus),0.001f)
        assertEquals(0xff800080.toInt(),PptxTablePaint.colorAt(fill.stops,.5f))
    }

    @Test fun standardNamedColorsAndOfficeAliasesAreDeterministic() {
        fun color(name: String)=PptxTableStyle.colorNode(xml("""<a:prstClr xmlns:a="$a" val="$name"/>"""),{ null })
        assertEquals(0xff008000.toInt(),color("green"))
        assertEquals(0xff00ff00.toInt(),color("lime"))
        assertEquals(0xfffafad2.toInt(),color("ltGoldenrodYellow"))
        assertEquals(0xff00008b.toInt(),color("dkBlue"))
        assertEquals(color("dkBlue"),color("darkBlue"))
        assertEquals(color("ltSlateGray"),color("lightSlateGrey"))
        assertEquals(0xff40e0d0.toInt(),color("turquoise"))
        assertThrows(IOException::class.java) { color("notAColor") }
        assertThrows(IOException::class.java) {
            PptxTableStyle.colorNode(xml("""<a:srgbClr xmlns:a="$a" xmlns:x="urn:foreign" val="FF0000"><x:alpha val="0"/></a:srgbClr>"""),{null})
        }
    }

    @Test fun hslAndChannelTransformsPreserveSavedColorSemantics() {
        fun color(body: String)=PptxTableStyle.colorNode(xml(body),{ null })
        assertEquals(0xff00ff00.toInt(),color("""<a:hslClr xmlns:a="$a" hue="7200000" sat="100000" lum="50000"/>"""))
        assertEquals(0xff0000ff.toInt(),color("""<a:srgbClr xmlns:a="$a" val="FF0000"><a:hueOff val="14400000"/></a:srgbClr>"""))
        assertEquals(0xff8040ff.toInt(),color("""<a:srgbClr xmlns:a="$a" val="FF0000"><a:redMod val="50000"/><a:greenOff val="25000"/><a:blue val="100000"/></a:srgbClr>"""))
        assertEquals(0x8000ff00.toInt(),color("""<a:hslClr xmlns:a="$a" hue="7200000" sat="100%" lum="50%"><a:alpha val="50000"/></a:hslClr>"""))
        assertThrows(IllegalArgumentException::class.java) {
            color("""<a:hslClr xmlns:a="$a" hue="0" sat="200000" lum="50000"/>""")
        }
    }

    @Test fun tintAndShadeOperateInLinearRgbMatchingPowerPoint16() {
        fun color(body: String)=PptxTableStyle.colorNode(xml(body),{ null })
        // Verified against Microsoft PowerPoint 16.0 (build 20326) raster output for Office accent1 #4472C4.
        assertEquals(0xffe9ebf5.toInt(),color("""<a:srgbClr xmlns:a="$a" val="4472C4"><a:tint val="20000"/></a:srgbClr>"""))
        assertEquals(0xffcfd5ea.toInt(),color("""<a:srgbClr xmlns:a="$a" val="4472C4"><a:tint val="40000"/></a:srgbClr>"""))
        assertEquals(0xff172c51.toInt(),color("""<a:srgbClr xmlns:a="$a" val="4472C4"><a:shade val="15000"/></a:srgbClr>"""))
        assertEquals(0xffffffff.toInt(),color("""<a:srgbClr xmlns:a="$a" val="4472C4"><a:tint val="0"/></a:srgbClr>"""))
        assertEquals(0xff000000.toInt(),color("""<a:srgbClr xmlns:a="$a" val="4472C4"><a:shade val="0"/></a:srgbClr>"""))
        assertEquals(0xff4472c4.toInt(),color("""<a:srgbClr xmlns:a="$a" val="4472C4"><a:tint val="100000"/></a:srgbClr>"""))
        assertEquals(0xff4472c4.toInt(),color("""<a:srgbClr xmlns:a="$a" val="4472C4"><a:shade val="100000"/></a:srgbClr>"""))
    }

    @Test fun linearGradientPreservesStopsThemeSaturationAndScaledDirection() {
        val gradient=xml("""<a:gradFill xmlns:a="$a"><a:gsLst><a:gs pos="0"><a:schemeClr val="phClr"><a:satMod val="0"/></a:schemeClr></a:gs><a:gs pos="100000"><a:srgbClr val="0000FF"><a:alpha val="50000"/></a:srgbClr></a:gs></a:gsLst><a:lin ang="2700000" scaled="1"/><a:tileRect/></a:gradFill>""")
        val fill=PptxTablePaint.parse(gradient,{ null },0xff804020.toInt()) as PptxTablePaint.Fill.Linear
        assertEquals(0xff505050.toInt(),fill.stops.first().color)
        assertEquals(0x800000ff.toInt(),fill.stops.last().color)
        assertFalse(fill.opaque)
        assertArrayEquals(floatArrayOf(0f,0f,200f,100f),
            PptxTablePaint.endpoints(0f,0f,200f,100f,2700000,true),0.001f)
        assertArrayEquals(floatArrayOf(25f,-25f,175f,125f),
            PptxTablePaint.endpoints(0f,0f,200f,100f,2700000,false),0.001f)
        val bg=xml("""<a:tblBg xmlns:a="$a"><a:effectRef idx="1"><a:srgbClr val="000000"/></a:effectRef></a:tblBg>""")
        val effect=xml("""<a:effectStyle xmlns:a="$a"><a:effectLst><a:outerShdw blurRad="25400" dist="38100" dir="5400000"><a:schemeClr val="phClr"><a:alpha val="50000"/></a:schemeClr></a:outerShdw></a:effectLst></a:effectStyle>""")
        val shadow=PptxTablePaint.shadow(bg,{effect},{null},2f)!!
        assertEquals(4f,shadow.radius,0.001f)
        assertEquals(6f,shadow.dy,0.001f)
        assertEquals(0x80000000.toInt(),shadow.color)
    }

    @Test fun builtinGalleryResolvesOnlyMissingDefinitionsAndHasUniqueIds() {
        val id="{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}"
        assertEquals(74,PptxBuiltInTableStyles.count())
        val pr=xml("""<a:tblPr xmlns:a="$a"><a:tableStyleId>$id</a:tableStyleId></a:tblPr>""")
        val builtin=PptxTableStyle.select(pr,null)!!
        assertEquals("Medium Style 2 - Accent 1",PptxTableStyle.attr(builtin,"styleName"))
        val layers=PptxTableStyle.layers(builtin,0,0,2,2,PptxTableStyle.Flags(firstRow=true))
        val theme: (String)->Int? = { key -> when(key) {
            "dk1","tx1" -> 0xff000000.toInt()
            "lt1","bg1" -> 0xffffffff.toInt()
            "accent1" -> 0xff204060.toInt()
            else -> null
        } }
        val header=layers.asReversed().firstNotNullOf { PptxTableStyle.inheritedFill(it.cell,{null},theme) }
        assertEquals(0xff204060.toInt(),PptxTableStyle.solid(header.node,theme,header.placeholder))
        val local=xml("""<a:tblStyleLst xmlns:a="$a"><a:tblStyle styleId="$id" styleName="Custom"/></a:tblStyleLst>""")
        assertEquals("Custom",PptxTableStyle.attr(PptxTableStyle.select(pr,local),"styleName"))
    }

    @Test fun twoStopEffectiveRenderStopsApplyGdiPlusSigmaAndGammaWhileLeavingLinearLookupUnchanged() {
        val twoStop=listOf(PptxTablePaint.Stop(0f,0xff000000.toInt()),PptxTablePaint.Stop(1f,0xffffffff.toInt()))
        assertEquals(0xff808080.toInt(),PptxTablePaint.colorAt(twoStop,0.5f))
        val rendered=PptxTablePaint.effectiveRenderStops(twoStop)
        assertTrue(rendered.size>=65)
        val mid=rendered[rendered.size/2]
        val redMid=(mid.color ushr 16) and 255
        assertEquals(186,redMid)
        val t20=PptxTablePaint.colorAt(rendered,0.2f)
        assertTrue(((t20 ushr 16) and 255) in 85..91)

        val threeStop=listOf(
            PptxTablePaint.Stop(0f,0xff000000.toInt()),
            PptxTablePaint.Stop(0.5f,0xff808080.toInt()),
            PptxTablePaint.Stop(1f,0xffffffff.toInt())
        )
        assertEquals(threeStop,PptxTablePaint.effectiveRenderStops(threeStop))
    }
    @Test fun mirroredGradientTileRetainsSignedInsetsAndRejectsDegenerateTile() {
        val stops="""<a:gsLst><a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs><a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs></a:gsLst>"""
        val fill=PptxTablePaint.parse(xml("""<a:gradFill xmlns:a="$a" flip="x">$stops<a:lin ang="0"/><a:tileRect l="50000" t="-25000"/></a:gradFill>"""),{null}) as PptxTablePaint.Fill.Linear
        assertEquals(0.5f,fill.tile.width,0f)
        assertEquals(1.25f,fill.tile.height,0f)
        assertEquals(-0.25f,fill.tile.top,0f)
        assertFalse(fill.tile.isDefault)
        assertThrows(IllegalArgumentException::class.java) {
            PptxTablePaint.parse(xml("""<a:gradFill xmlns:a="$a">$stops<a:lin/><a:tileRect l="100000"/></a:gradFill>"""),{null})
        }
    }
    @Test fun fixedGradientAndContourTilePreserveTransformAndSignedBounds() {
        val stops="""<a:gsLst><a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs><a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs></a:gsLst>"""
        val fill=PptxTablePaint.parse(xml("""<a:gradFill xmlns:a="$a" rotWithShape="0">$stops<a:path path="shape"/><a:tileRect l="25000" r="25000"/></a:gradFill>"""),{null}) as PptxTablePaint.Fill.PathGradient
        assertFalse(fill.rotates)
        assertEquals(0.5f,fill.tile.width,0f)
        assertEquals("shape",fill.kind)
    }

    @Test fun patternKeepsBothAuthoredColorsAndDeterministicCoverage() {
        val local=xml("""<a:pattFill xmlns:a="$a" prst="pct25"><a:fgClr><a:srgbClr val="112233"/></a:fgClr></a:pattFill>""")
        val theme=xml("""<a:pattFill xmlns:a="$a" prst="pct50"><a:bgClr><a:schemeClr val="phClr"/></a:bgClr></a:pattFill>""")
        val pattern=PptxTablePaint.patternChain(listOf(PptxTableStyle.Fill(local),PptxTableStyle.Fill(theme,0xffabcdef.toInt())),{null},1f)
        assertEquals(0xff112233.toInt(),pattern.foreground)
        assertEquals(0xffabcdef.toInt(),pattern.background)
        assertEquals(16,PptxTablePaint.patternMask(pattern.preset).count { it })
        assertEquals(32,PptxTablePaint.patternMask("smCheck").count { it })
        assertTrue(PptxTablePaint.patternMask("horz").toList()!=PptxTablePaint.patternMask("vert").toList())
    }
    @Test fun allSchemaPatternPresetsProduceBoundedNonemptyMasks() {
        val names=listOf("pct5","pct10","pct20","pct25","pct30","pct40","pct50","pct60","pct70","pct75","pct80","pct90",
            "horz","vert","ltHorz","ltVert","dkHorz","dkVert","narHorz","narVert","dashHorz","dashVert","cross",
            "dnDiag","upDiag","ltDnDiag","ltUpDiag","dkDnDiag","dkUpDiag","wdDnDiag","wdUpDiag","dashDnDiag","dashUpDiag",
            "diagCross","smCheck","lgCheck","smGrid","lgGrid","dotGrid","smConfetti","lgConfetti","horzBrick","diagBrick",
            "solidDmnd","openDmnd","dotDmnd","plaid","sphere","weave","divot","shingle","wave","trellis","zigZag")
        assertEquals(54,names.size)
        for(name in names) {
            val mask=PptxTablePaint.patternMask(name)
            assertEquals(name,64,mask.size)
            assertTrue(name,mask.any { it } && mask.any { !it })
            assertTrue(name,mask.contentEquals(PptxTablePaint.patternMask(name)))
        }
        assertFalse(PptxTablePaint.patternMask("horz").contentEquals(PptxTablePaint.patternMask("ltHorz")))
        assertFalse(PptxTablePaint.patternMask("dnDiag").contentEquals(PptxTablePaint.patternMask("ltDnDiag")))
    }

    @Test fun tableFillChainPreservesPartialPatternAndExplicitNoFill() {
        val local=xml("""<a:pattFill xmlns:a="$a" prst="weave"><a:fgClr><a:srgbClr val="223344"/></a:fgClr></a:pattFill>""")
        val inherited=xml("""<a:pattFill xmlns:a="$a"><a:bgClr><a:schemeClr val="phClr"/></a:bgClr></a:pattFill>""")
        val layers=listOf(PptxTableStyle.Fill(local),PptxTableStyle.Fill(inherited,0xff123456.toInt()))
        val fill=PptxTablePaint.parseFillChain(layers,{null},2f) as PptxTablePaint.Fill.Pattern
        assertEquals("weave",fill.preset)
        assertEquals(0xff123456.toInt(),fill.background)
        assertEquals(2f,fill.scale,0f)
        val none=PptxTableStyle.Fill(xml("""<a:noFill xmlns:a="$a"/>"""))
        assertNull(PptxTablePaint.parseFillChain(listOf(none)+layers,{null},2f))
    }

    @Test fun shadowAlphaIsAdmittedOnlyWhenTheFillHasUniformOpacity() {
        val flat=PptxTablePaint.Fill.Solid(0x80123456.toInt())
        assertEquals(128,flat.uniformAlpha)
        val stops=listOf(PptxTablePaint.Stop(0f,0x80123456.toInt()),PptxTablePaint.Stop(1f,0x80654321.toInt()))
        assertEquals(128,PptxTablePaint.Fill.Linear(stops,0,true).uniformAlpha)
        val varying=stops.dropLast(1)+PptxTablePaint.Stop(1f,0xff654321.toInt())
        assertNull(PptxTablePaint.Fill.Linear(varying,0,true).uniformAlpha)
        assertNull(PptxTablePaint.Fill.Pattern("pct50",0x80123456.toInt(),0xff654321.toInt(),1f).uniformAlpha)
    }
    @Test fun referenceHatchCoveragePreservesAntialiasedSamplesAndAlpha() {
        assertEquals(54,DrawingMlHatchSamples.names.size)
        assertEquals(setOf(0,64,234),DrawingMlHatchSamples.coverage("dnDiag").toSet())
        assertArrayEquals(DrawingMlHatchSamples.coverage("cross"),DrawingMlHatchSamples.coverage("lgGrid"))
        assertEquals(listOf(2,4,8,16,24,30,32,40,48,56,60,62),
            listOf(5,10,20,25,30,40,50,60,70,75,80,90).map { n ->
                DrawingMlHatchSamples.coverage("pct"+n).count { it==255 }
            })
        assertEquals(0xffbfbfbf.toInt(),PptxTablePaint.patternPixel(0xff000000.toInt(),-1,64))
        assertEquals(0xff151515.toInt(),PptxTablePaint.patternPixel(0xff000000.toInt(),-1,234))
        assertEquals(0x40ff0000,PptxTablePaint.patternPixel(0xffff0000.toInt(),0,64))
    }

    @Test fun siblingEffectGraphPreservesOrderAndRejectsDependentChains() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="sib">
            <a:cont type="sib"><a:outerShdw sx="-50000" sy="150000" kx="600000" algn="tr" rotWithShape="0">
            <a:srgbClr val="000000"/></a:outerShdw></a:cont>
            <a:glow rad="25400"><a:srgbClr val="112233"/></a:glow>
            </a:effectDag></a:spPr>""")
        val effects=PptxTablePaint.shadows(root,{null},{null},2f)
        assertEquals(2,effects.size)
        assertEquals(-.5f,effects[0].sx,0f)
        assertEquals(1.5f,effects[0].sy,0f)
        assertEquals(kotlin.math.tan(Math.PI/18).toFloat(),effects[0].kx,0.0001f)
        assertEquals("tr",effects[0].alignment)
        assertFalse(effects[0].rotates)
        assertEquals(4f,effects[1].radius,0f)
        val tree=xml("""<a:effectDag xmlns:a="$a" type="tree"><a:outerShdw/><a:glow/></a:effectDag>""")
        assertThrows(IOException::class.java) { PptxTablePaint.independentEffects(tree) }
    }

    @Test fun namedSiblingEffectsResolveForwardReferencesAndRejectCycles() {
        val dag=xml("""<a:effectDag xmlns:a="$a" type="sib">
            <a:effect ref="named"/><a:cont name="named" type="sib"><a:innerShdw dist="12700" dir="0">
            <a:srgbClr val="112233"/></a:innerShdw></a:cont></a:effectDag>""")
        val nodes=PptxTablePaint.independentEffects(dag)
        assertEquals(listOf("innerShdw","innerShdw"),nodes.map { it.localName })
        val cyclic=xml("""<a:effectDag xmlns:a="$a"><a:cont name="cycle"><a:effect ref="cycle"/></a:cont></a:effectDag>""")
        assertThrows(IOException::class.java) { PptxTablePaint.independentEffects(cyclic) }
        val missing=xml("""<a:effectDag xmlns:a="$a"><a:effect ref="notFound"/></a:effectDag>""")
        assertThrows(IOException::class.java) { PptxTablePaint.independentEffects(missing) }
        val wrapped=xml("""<a:spPr xmlns:a="$a"><a:effectLst><a:innerShdw dist="12700" dir="0">
            <a:srgbClr val="112233"/></a:innerShdw></a:effectLst></a:spPr>""")
        val effect=PptxTablePaint.shadows(wrapped,{null},{null},2f).single()
        assertTrue(effect.inner)
        assertEquals(2f,effect.dx,0f)
    }

    @Test fun dependentShadowTreeUsesTerminalInkAndComposesOpacityAndOffset() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
            <a:outerShdw dist="25400" dir="0"><a:srgbClr val="FF0000"><a:alpha val="50000"/></a:srgbClr></a:outerShdw>
            <a:alphaModFix amt="50000"/>
            <a:outerShdw dist="38100" dir="5400000" blurRad="12700"><a:srgbClr val="123456"/></a:outerShdw>
            </a:effectDag></a:spPr>""")
        val effect=PptxTablePaint.shadows(root,{null},{null},2f).single()
        assertEquals(4f,effect.dx,0.001f)
        assertEquals(6f,effect.dy,0.001f)
        assertEquals(2f,effect.radius,0f)
        assertEquals(0x40123456,effect.color)
    }

    @Test fun dependentAlphaTreeKeepsOneTransformedShadowAndRejectsUnsupportedStages() {
        fun read(body: String)=PptxTablePaint.shadows(
            xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">$body</a:effectDag></a:spPr>"""),
            {null},{null},1f)
        val shadow="""<a:outerShdw blurRad="12700" sx="150000"><a:srgbClr val="112233"/></a:outerShdw>"""
        val effect=read(shadow+"""<a:alphaModFix amt="25%"/>""").single()
        assertEquals(0x40112233,effect.color)
        assertEquals(1.5f,effect.sx,0f)
        assertEquals(1f,effect.radius,0f)
        assertEquals(1,read(shadow+shadow).single().inputs.size)
        assertThrows(IOException::class.java) { read(shadow+"""<a:alphaModFix amt="200000"/>""") }
        assertThrows(IOException::class.java) { read("""<a:alphaModFix amt="50000"/>"""+shadow) }
        assertEquals(2,read("""<a:cont type="sib">$shadow$shadow</a:cont>"""+shadow).single().inputs.size)
    }

    @Test fun siblingOutputsFeedASeparateTerminalShadow() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
            <a:cont type="sib">
              <a:outerShdw dist="25400" dir="0"><a:srgbClr val="FF0000"/></a:outerShdw>
              <a:outerShdw dist="38100" dir="10800000"><a:srgbClr val="0000FF"/></a:outerShdw>
            </a:cont>
            <a:outerShdw dist="12700" dir="5400000" blurRad="12700"><a:srgbClr val="123456"/></a:outerShdw>
            </a:effectDag></a:spPr>""")
        val effect=PptxTablePaint.shadows(root,{null},{null},1f).single()
        assertEquals(2,effect.inputs.size)
        assertEquals(2f,effect.inputs[0].dx,.001f)
        assertEquals(-3f,effect.inputs[1].dx,.001f)
        assertEquals(1f,effect.dy,.001f)
        assertEquals(0xff123456.toInt(),effect.color)
    }

    @Test fun dependentShadowChainPreservesEveryBlurStage() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
            <a:outerShdw blurRad="25400" dist="12700" dir="0"><a:srgbClr val="FF0000"/></a:outerShdw>
            <a:outerShdw blurRad="38100" dist="12700" dir="0"><a:srgbClr val="0000FF"/></a:outerShdw>
            <a:outerShdw blurRad="12700" dist="12700" dir="0"><a:srgbClr val="00FF00"/></a:outerShdw>
            </a:effectDag></a:spPr>""")
        val effect=PptxTablePaint.shadows(root,{null},{null},1f).single()
        assertEquals(listOf(2f,3f),effect.priorBlurRadii)
        assertEquals(1f,effect.radius,0f)
        assertEquals(3f,effect.dx,.001f)
        assertEquals(0xff00ff00.toInt(),effect.color)
    }

    @Test fun convexMeshesValidateOriginalOrderAndInwardBevelGeometry() {
        val p=PptxProjectedShape3d
        val triangle=listOf(PptxProjectedShape3d.Point(0.0,-40.0),PptxProjectedShape3d.Point(50.0,40.0),PptxProjectedShape3d.Point(-50.0,40.0))
        val inset=p.insetPolygon(p.convexPolygon(triangle),5.0)
        assertEquals(3,inset.size)
        assertEquals(35.0,inset[1].y,1e-8)
        assertTrue(inset[0].y>triangle[0].y)
        assertEquals(p.convexPolygon(triangle).toSet(),p.convexPolygon(triangle.asReversed()).toSet())
        assertThrows(IllegalArgumentException::class.java) { p.insetPolygon(triangle,40.0) }
        val concave=listOf(PptxProjectedShape3d.Point(0.0,0.0),PptxProjectedShape3d.Point(40.0,0.0),PptxProjectedShape3d.Point(10.0,10.0),
            PptxProjectedShape3d.Point(40.0,40.0),PptxProjectedShape3d.Point(0.0,40.0))
        assertThrows(IllegalArgumentException::class.java) { p.convexPolygon(concave) }
        val bow=listOf(PptxProjectedShape3d.Point(0.0,0.0),PptxProjectedShape3d.Point(40.0,40.0),PptxProjectedShape3d.Point(0.0,40.0),PptxProjectedShape3d.Point(40.0,0.0))
        assertThrows(IllegalArgumentException::class.java) { p.convexPolygon(bow) }
        val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(-35.0,45.0,0.0,null),12.0,0xff123456.toInt(),0xff123456.toInt(),
            PptxProjectedShape3d.Bevel(5.0,4.0),null,"matte",PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
        assertTrue(p.polygonFaces(spec,triangle).any { it.vertices.size==3 })
    }

    @Test fun projectedCamerasProduceDistinctVisibleFacesAndPerspectiveForeshortening() {
        fun read(camera: String,extra: String=""): PptxProjectedShape3d.Spec {
            val scene=xml("""<a:scene3d xmlns:a="$a"><a:camera prst="$camera" $extra/><a:lightRig rig="flat" dir="t"/></a:scene3d>""")
            val shape=xml("""<a:sp3d xmlns:a="$a" extrusionH="254000"/>""")
            return PptxProjectedShape3d.parse(scene,shape,{null},1f,0xff336699.toInt())!!
        }
        val iso=read("isometricLeftUp")
        val isoFaces=PptxProjectedShape3d.faces(iso,100.0,80.0)
        assertEquals(3,isoFaces.size)
        assertTrue(isoFaces.all { it.color==0xff336699.toInt() })
        val perspective=read("perspectiveLeft","fov=\"3600000\" zoom=\"125000\"")
        val faces=PptxProjectedShape3d.faces(perspective,100.0,80.0)
        assertEquals(2,faces.size)
        assertEquals(1.25,perspective.camera.zoom,1e-9)
        val near=perspective.camera.project(PptxProjectedShape3d.V(10.0,0.0,10.0))
        val far=perspective.camera.project(PptxProjectedShape3d.V(10.0,0.0,-10.0))
        assertTrue(near.x>far.x)
    }

    @Test fun projectedBevelsAndMaterialLightingUseMeshNormals() {
        val scene=xml("""<a:scene3d xmlns:a="$a"><a:camera prst="orthographicFront"/><a:lightRig rig="threePt" dir="tl"/></a:scene3d>""")
        val shape=xml("""<a:sp3d xmlns:a="$a" extrusionH="127000" prstMaterial="plastic">
            <a:bevelT w="63500" h="63500" prst="angle"/>
            <a:bevelB w="63500" h="63500" prst="circle"/>
            </a:sp3d>""")
        val spec=PptxProjectedShape3d.parse(scene,shape,{null},1f,0xff7799bb.toInt())!!
        assertEquals(5.0,spec.top!!.width,0.0)
        assertTrue(spec.bottom!!.rounded)
        val faces=PptxProjectedShape3d.faces(spec,100.0,80.0)
        assertEquals(5,faces.size)
        assertTrue(faces.map { it.color }.distinct().size>1)
        assertThrows(IllegalArgumentException::class.java) { PptxProjectedShape3d.faces(spec,9.0,80.0) }
        val divot=xml("""<a:sp3d xmlns:a="$a"><a:bevelT prst="divot"/></a:sp3d>""")
        val divotSpec=PptxProjectedShape3d.parse(scene,divot,{null},1f,0xff7799bb.toInt())!!
        assertEquals("divot",divotSpec.top!!.preset)
        val profile=PptxProjectedShape3d.bevelProfile(divotSpec.top!!)
        assertTrue(profile.zipWithNext().any { (first,second) -> second.x>first.x || second.y<first.y })
        val unsupported=xml("""<a:sp3d xmlns:a="$a"><a:bevelT prst="notARealPreset"/></a:sp3d>""")
        assertThrows(IOException::class.java) {
            PptxProjectedShape3d.parse(scene,unsupported,{null},1f,0xff7799bb.toInt())
        }
    }

    @Test fun extrusionResolvesThemePlaceholderAndRejectsMalformedRotation() {
        val scene=xml("""<a:scene3d xmlns:a="$a"><a:camera prst="legacyObliqueLeft"/></a:scene3d>""")
        val shape=xml("""<a:sp3d xmlns:a="$a" extrusionH="127000"><a:extrusionClr>
            <a:schemeClr val="phClr"/></a:extrusionClr></a:sp3d>""")
        assertEquals(0xffabcdef.toInt(),PptxObliqueExtrusion.parse(scene,shape,{null},1f,null,0xffabcdef.toInt())!!.color)
        val malformed=xml("""<a:scene3d xmlns:a="$a"><a:camera prst="legacyObliqueLeft"><a:rot lat="bad"/></a:camera></a:scene3d>""")
        assertThrows(IOException::class.java) { PptxObliqueExtrusion.parse(malformed,shape,{null},1f,null,0xffabcdef.toInt()) }
    }

    @Test fun obliqueExtrusionParsesSavedDepthAndColor() {
        val scene=xml("""<a:scene3d xmlns:a="$a"><a:camera prst="legacyObliqueLeft"/></a:scene3d>""")
        val shape=xml("""<a:sp3d xmlns:a="$a" extrusionH="127000"><a:extrusionClr>
            <a:srgbClr val="123456"/></a:extrusionClr></a:sp3d>""")
        val spec=PptxObliqueExtrusion.parse(scene,shape,{null},2f,null)!!
        assertEquals(20f,spec.dx,0f)
        assertEquals(0f,spec.dy,0f)
        assertEquals(0xff123456.toInt(),spec.color)
    }
    @Test fun triangulationPreservesConcaveAreaAndRejectsSelfIntersections() {
        val p=PptxProjectedShape3d
        val outline=listOf(
            PptxProjectedShape3d.Point(0.0,0.0),PptxProjectedShape3d.Point(40.0,0.0),
            PptxProjectedShape3d.Point(40.0,15.0),PptxProjectedShape3d.Point(15.0,15.0),
            PptxProjectedShape3d.Point(15.0,40.0),PptxProjectedShape3d.Point(0.0,40.0))
        for(input in listOf(outline,outline.asReversed())) {
            val mesh=p.triangulate(input)
            assertEquals(4,mesh.triangles.size)
            val area=mesh.triangles.sumOf { tri ->
                val a=mesh.points[tri[0]];val b=mesh.points[tri[1]];val c=mesh.points[tri[2]]
                ((b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x))/2
            }
            assertEquals(975.0,area,1e-8)
        }
        val bow=listOf(outline[0],outline[4],outline[1],outline[5])
        assertThrows(IllegalArgumentException::class.java) { p.triangulate(bow) }
    }
    @Test fun contourSetRejectsDisjointTouchingAndNestedHoles() {
        fun rect(x: Double,y: Double,w: Double,h: Double)=listOf(
            PptxProjectedShape3d.Point(x,y),PptxProjectedShape3d.Point(x+w,y),
            PptxProjectedShape3d.Point(x+w,y+h),PptxProjectedShape3d.Point(x,y+h))
        val outer=rect(0.0,0.0,100.0,100.0)
        val hole=rect(20.0,20.0,30.0,30.0).asReversed()
        assertEquals(1,PptxProjectedShape3d.contourSet(listOf(outer,hole),false).holes.size)
        for(bad in listOf(rect(100.0,20.0,5.0,5.0),rect(110.0,20.0,5.0,5.0),
            rect(25.0,25.0,5.0,5.0))) {
            assertThrows(IllegalArgumentException::class.java) {
                PptxProjectedShape3d.contourSet(listOf(outer,hole,bad),true)
            }
        }
    }
    @Test fun publishedBevelCurvesNormalizeHeightAndKeepAuthoredCorners() {
        val p=PptxProjectedShape3d
        for(name in listOf("angle","circle","artDeco","coolSlant","cross","riblet")) {
            val profile=p.bevelProfile(PptxProjectedShape3d.Bevel(10.0,20.0,name=="circle",name))
            assertEquals(10.0,profile.first().x,1e-7)
            assertEquals(0.0,profile.first().y,1e-7)
            assertEquals(0.0,profile.last().x,1e-7)
            assertEquals(20.0,profile.last().y,1e-7)
            assertTrue(profile.zipWithNext().all { (a,b) -> b.x<=a.x+1e-7 && b.y>=a.y-1e-7 })
        }
        val cross=p.bevelProfile(PptxProjectedShape3d.Bevel(10.0,20.0,preset="cross"))
        assertTrue(cross.any { kotlin.math.abs(it.x-1.0)<1e-7 && kotlin.math.abs(it.y-20.0/3)<1e-7 })
        val art=p.bevelProfile(PptxProjectedShape3d.Bevel(10.0,20.0,preset="artDeco"))
        assertTrue(art.any { kotlin.math.abs(it.x-3.33333)<1e-6 })
    }
    @Test fun remainingBevelProfilesPreserveAuthoredEndWidthAndOverhangs() {
        val p=PptxProjectedShape3d
        val ends=mapOf("convex" to 1.0,"divot" to 1.0,"hardEdge" to .822129,
            "relaxedInset" to .640,"slope" to .010,"softRound" to .33333)
        for((name,end) in ends) {
            val profile=p.bevelProfile(PptxProjectedShape3d.Bevel(10.0,20.0,preset=name))
            assertEquals(10*end,profile.first().x,1e-7)
            assertEquals(0.0,profile.first().y,1e-7)
            assertEquals(0.0,profile.last().x,1e-7)
            assertEquals(20.0,profile.last().y,1e-7)
        }
        val divot=p.bevelProfile(PptxProjectedShape3d.Bevel(10.0,20.0,preset="divot"))
        assertTrue(divot.zipWithNext().any { (a,b) -> b.x>a.x || b.y<a.y })
    }
    @Test fun dependentShadowRetainsAffineStageRatherThanFlatteningOffsets() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
            <a:outerShdw dist="12700" dir="0"><a:srgbClr val="FF0000"/></a:outerShdw>
            <a:outerShdw sx="150000" sy="50000" kx="600000" algn="ctr">
                <a:srgbClr val="0000FF"/>
            </a:outerShdw></a:effectDag></a:spPr>""")
        val shadow=PptxTablePaint.shadows(root,{null},{null},1f).single()
        assertEquals(1,shadow.inputs.size)
        assertEquals(1.5f,shadow.sx,1e-6f)
        assertEquals(.5f,shadow.sy,1e-6f)
        assertEquals(1f,shadow.inputs.single().dx,1e-6f)
    }
    @Test fun projectedMaterialLightingPreservesAlphaAndSupportsColoredRigs() {
        val p=PptxProjectedShape3d
        val normal=PptxProjectedShape3d.V(0.0,0.0,1.0)
        val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),
            10.0,0x80909090.toInt(),0x80909090.toInt(),null,null,"matte",
            PptxProjectedShape3d.Light("sunrise",normal))
        val warm=p.lit(spec.front,normal,normal,spec)
        val cold=p.lit(spec.front,normal,normal,spec.copy(light=spec.light.copy(rig="freezing")))
        assertEquals(128,warm ushr 24)
        assertTrue((warm ushr 16 and 255)>(warm and 255))
        assertTrue((cold and 255)>(cold ushr 16 and 255))
        assertEquals(36,p.lit(spec.front,normal,normal,spec.copy(material="clear")) ushr 24)
        assertEquals(192,p.sourceOver(0x80ff0000.toInt(),0x800000ff.toInt()) ushr 24)
    }
    @Test fun contourForestTracksWindingTransitionsAndNestedIslands() {
        fun rect(x: Double,y: Double,w: Double,h: Double)=listOf(
            PptxProjectedShape3d.Point(x,y),PptxProjectedShape3d.Point(x+w,y),
            PptxProjectedShape3d.Point(x+w,y+h),PptxProjectedShape3d.Point(x,y+h))
        val a=rect(0.0,0.0,100.0,100.0)
        val b=rect(10.0,10.0,80.0,80.0)
        val c=rect(30.0,30.0,40.0,40.0)
        val d=rect(110.0,0.0,20.0,20.0)
        val p=PptxProjectedShape3d
        val even=p.contourRegions(listOf(a,b,c,d),true)
        assertEquals(3,even.size)
        assertEquals(1,even.sumOf { it.holes.size })
        val redundant=p.contourRegions(listOf(a,b,c.asReversed()),false)
        assertEquals(1,redundant.size)
        assertEquals(0,redundant.single().holes.size)
        val winding=p.contourRegions(listOf(a,b.asReversed(),c),false)
        assertEquals(2,winding.size)
        assertEquals(1,winding.sumOf { it.holes.size })
        assertThrows(IllegalArgumentException::class.java) {
            p.contourRegions(listOf(a,rect(90.0,90.0,20.0,20.0)),true)
        }
    }
    @Test fun topologyPreservingBevelOffsetsConcaveEdgesAndExpandsVoid() {
        val p=PptxProjectedShape3d
        val outline=listOf(PptxProjectedShape3d.Point(0.0,0.0),PptxProjectedShape3d.Point(40.0,0.0),
            PptxProjectedShape3d.Point(40.0,15.0),PptxProjectedShape3d.Point(15.0,15.0),
            PptxProjectedShape3d.Point(15.0,40.0),PptxProjectedShape3d.Point(0.0,40.0))
        val inset=p.offsetContour(outline,2.0)
        assertEquals(PptxProjectedShape3d.Point(13.0,13.0),inset[3])
        assertThrows(IllegalArgumentException::class.java) { p.offsetContour(outline,10.0) }
        val hole=listOf(PptxProjectedShape3d.Point(10.0,10.0),PptxProjectedShape3d.Point(10.0,20.0),
            PptxProjectedShape3d.Point(20.0,20.0),PptxProjectedShape3d.Point(20.0,10.0))
        assertEquals(PptxProjectedShape3d.Point(8.0,8.0),p.offsetContour(hole,2.0).first())
    }
    @Test fun transparentFragmentBufferSortsDeduplicatesAndRejectsOverflow() {
        val b=PptxProjectedShape3d.FragmentBuffer(1,3)
        assertTrue(b.insert(0,2.0,0x8000ff00.toInt()))
        assertTrue(b.insert(0,1.0,0x800000ff.toInt()))
        assertTrue(b.insert(0,3.0,0x80ff0000.toInt()))
        assertTrue(b.insert(0,2.0,0x8000ff00.toInt()))
        val p=PptxProjectedShape3d
        assertEquals(p.sourceOver(0x80ff0000.toInt(),p.sourceOver(0x8000ff00.toInt(),0x800000ff.toInt())),b.color(0))
        assertFalse(b.insert(0,1.5,0x80000000.toInt()))
        assertEquals(224,b.color(0) ushr 24)
    }
    @Test fun explicitBlendRetainsModesAndComposesWithLaterShadow() {
        val modes=listOf("over","mult","screen","darken","lighten")
        for(mode in modes) {
            val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
                <a:blend blend="$mode"><a:cont type="sib">
                  <a:outerShdw><a:srgbClr val="FF0000"/></a:outerShdw>
                  <a:outerShdw><a:srgbClr val="0000FF"/></a:outerShdw>
                </a:cont></a:blend>
                <a:outerShdw dist="12700"><a:srgbClr val="00FF00"/></a:outerShdw>
                </a:effectDag></a:spPr>""")
            val terminal=PptxTablePaint.shadows(root,{null},{null},1f).single()
            assertEquals(mode,terminal.inputs.single().blendMode)
            assertEquals(2,terminal.inputs.single().inputs.size)
        }
        val red=0xffff0000.toInt();val blue=0xff0000ff.toInt()
        assertEquals(blue,PptxTablePaint.blendPixel(red,blue,"over"))
        assertEquals(0xff000000.toInt(),PptxTablePaint.blendPixel(red,blue,"mult"))
        assertEquals(0xffff00ff.toInt(),PptxTablePaint.blendPixel(red,blue,"screen"))
        assertEquals(0xff000000.toInt(),PptxTablePaint.blendPixel(red,blue,"darken"))
        assertEquals(0xffff00ff.toInt(),PptxTablePaint.blendPixel(red,blue,"lighten"))
        assertEquals(blue,PptxTablePaint.blendPixel(0,blue,"mult"))
        assertEquals(red,PptxTablePaint.blendPixel(red,0,"mult"))
        assertEquals(192,PptxTablePaint.blendPixel(0x80ff0000.toInt(),0x800000ff.toInt(),"mult") ushr 24)
    }
    @Test fun dependentPageFixedShadowKeepsExplicitCoordinateSpace() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
          <a:outerShdw dist="12700"><a:srgbClr val="FF0000"/></a:outerShdw>
          <a:outerShdw rotWithShape="0" dist="25400"><a:srgbClr val="0000FF"/></a:outerShdw>
          </a:effectDag></a:spPr>""")
        val effect=PptxTablePaint.shadows(root,{null},{null},1f).single()
        assertFalse(effect.rotates)
        assertTrue(effect.inputs.single().rotates)
    }
    @Test fun pixelStagesRetainOrderedAlphaAndColorOperations() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
            <a:effect ref="fill"/><a:alphaBiLevel thresh="50000"/>
            <a:clrRepl><a:srgbClr val="ABCDEF"/></a:clrRepl>
            <a:outerShdw dist="12700"><a:srgbClr val="FF0000"/></a:outerShdw>
            </a:effectDag></a:spPr>""")
        val final=PptxTablePaint.shadows(root,{null},{null},1f).single()
        val replace=final.inputs.single()
        assertEquals("clrRepl",replace.pixelStage?.kind)
        assertEquals("alphaBiLevel",replace.inputs.single().pixelStage?.kind)
        assertTrue(replace.inputs.single().inputs.single().sourceFill)
        val p=PptxTablePaint
        assertEquals(0xff123456.toInt(),p.applyPixelStage(0x01123456, PptxTablePaint.PixelStage("alphaCeiling")))
        assertEquals(0,p.applyPixelStage(0xfe123456.toInt(), PptxTablePaint.PixelStage("alphaFloor")))
        assertEquals(0,p.applyPixelStage(0x7f123456, PptxTablePaint.PixelStage("alphaBiLevel",50000)))
        assertEquals(0xff123456.toInt(),p.applyPixelStage(0x80123456.toInt(),PptxTablePaint.PixelStage("alphaBiLevel",50000)))
        assertEquals(0x80abcdef.toInt(),p.applyPixelStage(0x80123456.toInt(),PptxTablePaint.PixelStage("clrRepl",0xffabcdef.toInt())))
        assertEquals(0,p.applyPixelStage(0,PptxTablePaint.PixelStage("alphaCeiling")))
    }
    @Test fun legacyWireframeMaterialIsNotDiscardedByFrontCameraShortcut() {
        val scene=xml("""<a:scene3d xmlns:a="$a"><a:camera prst="orthographicFront"/>
            <a:lightRig rig="flat" dir="t"/></a:scene3d>""")
        val shape=xml("""<a:sp3d xmlns:a="$a" prstMaterial="legacyWireframe" extrusionH="127000"/>""")
        val spec=PptxProjectedShape3d.parse(scene,shape,{null},1f,0xff123456.toInt())
        assertEquals("legacyWireframe",spec?.material)
        assertEquals(10.0,requireNotNull(spec).depth,1e-8)
    }
    @Test fun explicitTerminalSourceReplacementRequiresCallerOptIn() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
            <a:effect ref="fill"/><a:alphaModFix amt="50000"/>
            </a:effectDag></a:spPr>""")
        assertThrows(IOException::class.java) { PptxTablePaint.shadows(root,{null},{null},1f) }
        val result=PptxTablePaint.shadows(root,{null},{null},1f,allowFaceReplacement=true).single()
        assertTrue(PptxTablePaint.replacesFace(result))
        assertEquals("alphaModFix",result.pixelStage?.kind)
    }
    @Test fun dependentInnerShadowRetainsSourceAndAlphaOperationOrder() {
        val root=xml("""<a:spPr xmlns:a="$a"><a:effectDag type="tree">
            <a:effect ref="fill"/>
            <a:innerShdw dist="25400"><a:srgbClr val="FF0000"/></a:innerShdw>
            <a:alphaModFix amt="50000"/>
            </a:effectDag></a:spPr>""")
        val result=PptxTablePaint.shadows(root,{null},{null},1f,allowFaceReplacement=true).single()
        val inner=result.inputs.single()
        assertTrue(inner.innerStage)
        assertFalse(inner.inner)
        assertTrue(inner.inputs.single().sourceFill)
        assertTrue(PptxTablePaint.replacesFace(result))
        assertEquals("alphaModFix",result.pixelStage?.kind)
    }
}
