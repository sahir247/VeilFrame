package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class PdfAnnotationAppearanceTest {
    @Before fun setup() {
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
    }
    private fun key(name: String)=COSName.getPDFName(name)
    private fun floats(vararg values: Float)=COSArray().apply { values.forEach { add(COSFloat(it)) } }
    private fun annotation(subtype: String): PDAnnotation {
        val d=COSDictionary().apply {
            setName(key("Type"),"Annot")
            setName(key("Subtype"),subtype)
            setItem(key("C"),floats(1f,0f,0f))
            setItem(key("CA"),COSFloat(0.8f))
            when(subtype) {
                "Highlight","Underline","StrikeOut","Squiggly" ->
                    setItem(key("QuadPoints"),floats(40f,100f,120f,100f,40f,80f,120f,80f))
                "Ink" -> setItem(key("InkList"),COSArray().apply {
                    add(floats(40f,80f,60f,100f,120f,80f))
                })
                "Line" -> setItem(key("L"),floats(40f,80f,120f,100f))
                "Polygon","PolyLine" -> setItem(key("Vertices"),floats(40f,80f,60f,100f,120f,80f))
                "Square","Circle" -> setItem(key("IC"),floats(0f,0f,1f))
            }
        }
        return PDAnnotation.createAnnotation(d).apply {
            rectangle=PDRectangle(30f,60f,110f,60f)
            isPrinted=true
        }
    }

    @Test fun allSupportedMarkupTypesGenerateAndSurviveSerializedFlatten() {
        for(subtype in listOf("Highlight","Underline","StrikeOut","Squiggly","Ink","Line","Polygon","PolyLine","Square","Circle")) {
            PDDocument().use { doc ->
                val page=PDPage(); doc.addPage(page)
                val annot=annotation(subtype)
                page.annotations.add(annot)
                assertNull(subtype,annot.normalAppearanceStream)
                assertEquals(subtype,1,PdfFlattener().flattenPageAnnotations(doc,page))
                assertTrue(subtype,page.annotations.isEmpty())
                val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
                PDDocument.load(bytes).use { saved ->
                    val p=saved.getPage(0)
                    assertTrue(subtype,p.annotations.isEmpty())
                    assertTrue(subtype,p.resources.xObjectNames.any())
                    assertTrue(subtype,p.contents.use { it.readBytes().toString(Charsets.US_ASCII) }.contains(" Do"))
                }
            }
        }
    }

    @Test fun generatedHighlightUsesOneUnionFillAndExplicitMultiplyOpacity() {
        PDDocument().use { doc ->
            val a=annotation("Highlight").apply {
                // Duplicate and reversed-winding quads must not cancel or
                // accumulate opacity when they overlap.
                cosObject.setItem(key("QuadPoints"),floats(
                    40f,100f,120f,100f,40f,80f,120f,80f,
                    40f,80f,120f,80f,40f,100f,120f,100f))
            }
            val ap=PdfAnnotationAppearance.resolve(doc,a)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            val names=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertEquals(1,names.count { it=="f" })
            assertEquals(2,names.count { it=="h" })
            assertFalse(names.contains("Do"))
            val state=ap.resources.getExtGState(ap.resources.extGStateNames.single())
            assertEquals(0.8f,state.nonStrokingAlphaConstant,0.001f)
            assertSame(com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode.MULTIPLY,state.blendMode)
        }
    }

    @Test fun invisibleFlagDoesNotDiscardRecognizedMarkupButHiddenDoes() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val recognized=annotation("Square").apply { isInvisible=true }
            val hidden=annotation("Circle").apply { isHidden=true }
            page.annotations.add(recognized);page.annotations.add(hidden)
            assertEquals(2,PdfFlattener().flattenPageAnnotations(doc,page))
            assertTrue(page.annotations.isEmpty())
            assertNotNull(recognized.normalAppearanceStream)
            assertNull(hidden.normalAppearanceStream)
            assertEquals(1,page.resources.xObjectNames.count())
        }
    }

    @Test fun invalidLateAnnotationDoesNotAppendOrRemoveEarlierAnnotations() {
        PDDocument().use { doc ->
            val page=PDPage(); doc.addPage(page)
            val valid=annotation("Square")
            val invalid=annotation("Ink").apply { cosObject.setItem(key("InkList"),COSArray()) }
            page.annotations.add(valid); page.annotations.add(invalid)
            assertThrows(IOException::class.java) { PdfFlattener().flattenPageAnnotations(doc,page) }
            assertEquals(2,page.annotations.size)
            assertFalse(page.hasContents())
        }
    }
    @Test fun existingAppearanceIsPreservedAndBrokenStateIsNotRegenerated() {
        PDDocument().use { doc ->
            val original=annotation("Square")
            val generated=PdfAnnotationAppearance.resolve(doc,original)
            assertSame(generated.cosObject,PdfAnnotationAppearance.resolve(doc,original).cosObject)
            val broken=annotation("Circle").apply { cosObject.setItem(key("AP"),COSDictionary()) }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,broken) }
        }
    }
    @Test fun malformedAndUnsupportedInputsFailClosed() {
        PDDocument().use { doc ->
            val malformed=annotation("Highlight").apply { cosObject.setItem(key("QuadPoints"),floats(1f,2f,3f)) }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,malformed) }
            val collapsed=annotation("Highlight").apply { cosObject.setItem(key("QuadPoints"),floats(1f,2f,3f,2f,1f,2f,3f,2f)) }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,collapsed) }
            val unsupported=annotation("Stamp").apply { cosObject.setName(key("Name"),"CustomCompanySeal") }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,unsupported) }
        }
    }

    @Test fun plainFreeTextAndNoteAreFlattenedWithoutLosingText() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val free=annotation("FreeText").apply {
                contents="Visible note"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
            }
            val note=annotation("Text").apply { cosObject.setName(key("Name"),"Note") }
            page.annotations.add(free);page.annotations.add(note)
            assertEquals(2,PdfFlattener().flattenPageAnnotations(doc,page))
            val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            PDDocument.load(bytes).use { saved ->
                assertTrue(saved.getPage(0).annotations.isEmpty())
                assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved).contains("Visible note"))
            }
        }
    }
    @Test fun dashedFreeTextBorderPreservesPatternAndSerializedText() {
        for(legacy in listOf(false,true)) {
            PDDocument().use { doc ->
                val page=PDPage();doc.addPage(page)
                val free=annotation("FreeText").apply {
                    contents="Dashed note"
                    cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                    if(legacy) cosObject.setItem(key("Border"),floats(0f,0f,1f).apply { add(floats(4f,2f)) })
                    else cosObject.setItem(key("BS"),COSDictionary().apply {
                        setName(key("S"),"D");setItem(key("W"),COSFloat(1f));setItem(key("D"),floats(4f,2f))
                    })
                }
                val appearance=PdfAnnotationAppearance.resolve(doc,free)
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(appearance)
                parser.parse()
                val tokens=parser.tokens
                val index=tokens.indexOfFirst { it is com.tom_roush.pdfbox.contentstream.operator.Operator && it.name=="d" }
                assertTrue(index>=2)
                val dash=tokens[index-2] as COSArray
                assertEquals(2,dash.size())
                assertEquals(4f,(dash.getObject(0) as com.tom_roush.pdfbox.cos.COSNumber).floatValue(),0f)
                assertEquals(2f,(dash.getObject(1) as com.tom_roush.pdfbox.cos.COSNumber).floatValue(),0f)
                page.annotations.add(free)
                assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
                val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
                PDDocument.load(bytes).use { saved ->
                    assertTrue(saved.getPage(0).annotations.isEmpty())
                    assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved).contains("Dashed note"))
                }
            }
        }
    }

    @Test fun eastAsianLineBreaksAdmitIdeographsWithoutSplittingSurrogatePairs() {
        val text="漢字仮名"
        val breaks=PdfRichFreeText.eastAsianBreaks(text)
        assertTrue(breaks.any { it in 1 until text.length })
        assertEquals(text.length,breaks.last())
        val supplementary=String(Character.toChars(0x20000))+"漢字"
        val positions=PdfRichFreeText.eastAsianBreaks(supplementary)
        assertFalse(positions.contains(1))
        assertEquals(supplementary.length,positions.last())
        val unbroken="ABCDEF"
        assertEquals(listOf(unbroken.length),PdfRichFreeText.eastAsianBreaks(unbroken))
    }

    @Test fun embeddedHorizontalFreeTextFontRetainsUnicodeAfterFlatten() {
        val text="Résumé Ω"
        val context=RuntimeEnvironment.getApplication()
        val source=PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val font=context.assets.open("fonts/ocr/NotoSans-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            doc.documentCatalog.acroForm=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply { put(key("Custom"),font) }
            }
            page.annotations.add(annotation("FreeText").apply {
                contents=text
                cosObject.setString(key("DA"),"/Custom 12 Tf 0 g")
            })
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        val flattened=PDDocument.load(source).use { doc ->
            val page=doc.getPage(0)
            val free=page.annotations.single()
            val ap=PdfAnnotationAppearance.resolve(doc,free)
            assertTrue(ap.resources.fontNames.any { ap.resources.getFont(it) is com.tom_roush.pdfbox.pdmodel.font.PDType0Font })
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        PDDocument.load(flattened).use { saved ->
            assertTrue(saved.getPage(0).annotations.isEmpty())
            assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved).contains(text))
        }
        PDDocument.load(source).use { doc ->
            val free=doc.getPage(0).annotations.single()
            free.contents="Arabic \u0644\u0627"
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free) }
        }
    }

    @Test fun embeddedRichFreeTextRetainsFontAndStyledUnicodeAfterFlatten() {
        val context=RuntimeEnvironment.getApplication()
        val text="Résumé Ω"
        val source=PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val font=context.assets.open("fonts/ocr/NotoSans-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            doc.documentCatalog.acroForm=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply { put(key("Custom"),font) }
            }
            page.annotations.add(annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,240f,80f)
                contents=text
                cosObject.setString(key("DA"),"/Custom 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="color:#ff0000;font-size:14pt">Résumé </span><u>Ω</u></p></body>""")
            })
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        val flattened=PDDocument.load(source).use { doc ->
            val page=doc.getPage(0)
            val free=page.annotations.single()
            val ap=PdfAnnotationAppearance.resolve(doc,free)
            assertTrue(ap.resources.fontNames.all { ap.resources.getFont(it) is com.tom_roush.pdfbox.pdmodel.font.PDType0Font })
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            val ops=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertTrue(ops.contains("rg"))
            assertTrue(ops.contains("S"))
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        PDDocument.load(flattened).use { doc ->
            assertTrue(doc.getPage(0).annotations.isEmpty())
            assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc).contains(text))
        }
        PDDocument.load(source).use { doc ->
            val free=doc.getPage(0).annotations.single()
            free.cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><b>Résumé Ω</b></p></body>""")
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free) }
        }
    }

    @Test fun explicitEmbeddedFaceSwitchRetainsDistinctFontsAndText() {
        val context=RuntimeEnvironment.getApplication()
        val source=PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            fun load(name: String)=context.assets.open("fonts/ocr/"+name+".ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val regular=load("NotoSans-Regular")
            val bold=load("NotoSans-Bold")
            doc.documentCatalog.acroForm=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Regular"),regular);put(key("Bold"),bold)
                }
            }
            page.annotations.add(annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,240f,80f)
                contents="Plain Ω Bold"
                cosObject.setString(key("DA"),"/Regular 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p>Plain Ω <span style="font-family:${bold.name.substringAfter('+')}">Bold</span></p></body>""")
            })
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        val flattened=PDDocument.load(source).use { doc ->
            val page=doc.getPage(0)
            val free=page.annotations.single()
            val ap=PdfAnnotationAppearance.resolve(doc,free)
            val faces=ap.resources.fontNames.map { ap.resources.getFont(it).name.substringAfter('+') }.toSet()
            assertEquals(2,faces.size)
            assertTrue(faces.any { it.contains("Bold",ignoreCase=true) })
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        PDDocument.load(flattened).use { doc ->
            assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc).contains("Plain Ω Bold"))
        }
        PDDocument.load(source).use { doc ->
            val free=doc.getPage(0).annotations.single()
            free.cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p>Plain Ω <span style="font-family:NotoSans-Regular;font-weight:bold">Bold</span></p></body>""")
            val appearance=PdfAnnotationAppearance.resolve(doc,free)
            assertTrue(appearance.resources.fontNames.any { appearance.resources.getFont(it).name.contains("Bold",true) })
        }
        PDDocument.load(source).use { doc ->
            val free=doc.getPage(0).annotations.single()
            free.cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p>Plain Ω <b>Bold</b></p></body>""")
            val appearance=PdfAnnotationAppearance.resolve(doc,free)
            assertTrue(appearance.resources.fontNames.any { appearance.resources.getFont(it).name.contains("Bold",true) })
        }
        PDDocument.load(source).use { doc ->
            val free=doc.getPage(0).annotations.single()
            free.cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p>Plain Ω <span style="font-family:MissingFace">Bold</span></p></body>""")
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free) }
        }
    }

    @Test fun freeTextRejectsOverflowUnsupportedFontAndRichText() {
        PDDocument().use { doc ->
            fun free(text: String,da: String)=annotation("FreeText").apply {
                contents=text;cosObject.setString(key("DA"),da)
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free("W".repeat(100),"/Helv 12 Tf 0 g")) }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free("Hello","/Unknown 12 Tf 0 g")) }
            val rich=free("Hello","/Helv 12 Tf 0 g").apply { cosObject.setString(key("RC"),"<p>Hello</p>") }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,rich) }
        }
    }

    @Test fun richFreeTextPreservesExplicitStyledRunsAndRejectsConflictingContent() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val a=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,220f,80f)
                contents="Red Bold\nItalic"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="color:#ff0000">Red </span><b>Bold</b></p><p style="text-align:right"><i>Italic</i></p></body>""")
            }
            page.annotations.add(a)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            val ap=a.normalAppearanceStream!!
            val fonts=ap.resources.fontNames.map { ap.resources.getFont(it).name }.toSet()
            assertTrue(fonts.containsAll(setOf("Helvetica","Helvetica-Bold","Helvetica-Oblique")))
            val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            PDDocument.load(bytes).use { saved ->
                val extracted=com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved)
                assertTrue(extracted.contains("Red Bold"))
                assertTrue(extracted.contains("Italic"))
            }
            val conflict=annotation("FreeText").apply {
                contents="Different"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p>Original</p></body>""")
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,conflict) }
        }
    }

    @Test fun compressedRichTextStreamRetainsStyleAndTextAfterSerializedFlatten() {
        val xml="""<body xmlns="http://www.w3.org/1999/xhtml"><p><b>Café</b> <i>Note</i></p></body>"""
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val a=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,220f,80f)
                contents="Café Note"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                val stream=doc.document.createCOSStream()
                stream.createOutputStream(key("FlateDecode")).use {
                    it.write(byteArrayOf(0xfe.toByte(),0xff.toByte()))
                    it.write(xml.toByteArray(Charsets.UTF_16BE))
                }
                cosObject.setItem(key("RC"),stream)
            }
            page.annotations.add(a)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            val fonts=a.normalAppearanceStream!!.resources
            assertTrue(fonts.fontNames.map { fonts.getFont(it).name }.containsAll(listOf("Helvetica-Bold","Helvetica-Oblique")))
            val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            PDDocument.load(bytes).use { saved ->
                assertTrue(saved.getPage(0).annotations.isEmpty())
                assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved).contains("Café Note"))
            }
            val invalid=annotation("FreeText").apply {
                contents="Note"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                val stream=doc.document.createCOSStream()
                stream.createOutputStream(key("FlateDecode")).use { it.write(ByteArray(262145){65}) }
                cosObject.setItem(key("RC"),stream)
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,invalid) }
            assertNull(invalid.normalAppearanceStream)
        }
    }

    @Test fun richTextSingleFilterArrayIsEquivalentToNamedFlateFilter() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val a=annotation("FreeText").apply {
                rectangle=PDRectangle(20f,30f,240f,80f)
                contents="Array filter"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
            }
            val stream=doc.document.createCOSStream()
            stream.createOutputStream(key("FlateDecode")).use {
                it.write("""<body xmlns="http://www.w3.org/1999/xhtml"><p>Array filter</p></body>""".toByteArray(Charsets.US_ASCII))
            }
            stream.setItem(key("Filter"),COSArray().apply { add(key("FlateDecode")) })
            stream.setItem(key("DecodeParms"),COSArray().apply { add(com.tom_roush.pdfbox.cos.COSNull.NULL) })
            a.cosObject.setItem(key("RC"),stream)
            page.annotations.add(a)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc).contains("Array filter"))
        }
    }

    @Test fun additionalCalloutEndingsPreserveVectorGeometryAndText() {
        for(style in listOf("Square","Circle","Diamond","Butt","Slash","ROpenArrow","RClosedArrow")) {
            PDDocument().use { doc ->
                val page=PDPage();doc.addPage(page)
                val a=annotation("FreeText").apply {
                    rectangle=PDRectangle(30f,60f,220f,100f)
                    contents="Callout"
                    cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                    cosObject.setName(key("IT"),"FreeTextCallout")
                    cosObject.setItem(key("RD"),floats(60f,0f,0f,0f))
                    cosObject.setItem(key("CL"),floats(50f,100f,90f,100f))
                    cosObject.setName(key("LE"),style)
                }
                val appearance=PdfAnnotationAppearance.resolve(doc,a)
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(appearance)
                parser.parse()
                val ops=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
                assertTrue(style,ops.count { it=="S" || it=="B" }>=3)
                if(style=="Circle") assertTrue(ops.count { it=="c" }>=4)
                page.annotations.add(a)
                assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
                assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc).contains("Callout"))
            }
        }
    }

    @Test fun richDecorationsAndDashedCalloutPreserveVectorInk() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val free=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,220f,100f)
                contents="Under Strike"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><u>Under </u><span style="text-decoration:line-through">Strike</span></p></body>""")
                cosObject.setName(key("IT"),"FreeTextCallout")
                cosObject.setItem(key("RD"),floats(60f,0f,0f,0f))
                cosObject.setItem(key("CL"),floats(40f,100f,90f,100f))
                cosObject.setName(key("LE"),"OpenArrow")
                cosObject.setItem(key("BS"),COSDictionary().apply {
                    setName(key("S"),"D");setItem(key("W"),COSFloat(1f));setItem(key("D"),floats(4f,2f))
                })
            }
            val ap=PdfAnnotationAppearance.resolve(doc,free)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            val operators=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertTrue(operators.count { it=="d" }>=3)
            assertTrue(operators.count { it=="S" }>=5)
            page.annotations.add(free)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            PDDocument.load(bytes).use { saved ->
                assertTrue(saved.getPage(0).annotations.isEmpty())
                assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved).contains("Under Strike"))
            }
        }
    }

    @Test fun freeTextWrapsStyledWordsAndRotatesInsideSavedRectangle() {
        PDDocument().use { doc ->
            val a=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,100f,80f)
                contents="One two three four five six seven"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
            }
            val ap=PdfAnnotationAppearance.resolve(doc,a)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            assertTrue(parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>()
                .count { it.name=="Tj" }>1)
            val rotated=annotation("FreeText").apply {
                rectangle=PDRectangle(20f,30f,60f,160f)
                contents="Rotated words"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setInt(key("Rotate"),90)
            }
            val r=PdfAnnotationAppearance.resolve(doc,rotated)
            assertEquals(60f,r.bBox.width,0.001f)
            assertEquals(160f,r.bBox.height,0.001f)
            val rp=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(r)
            rp.parse()
            val cm=rp.tokens.indexOfFirst { it is com.tom_roush.pdfbox.contentstream.operator.Operator && it.name=="cm" }
            assertTrue(cm>=6)
            assertEquals(listOf(0f,1f,-1f,0f,60f,0f),rp.tokens.subList(cm-6,cm)
                .map { (it as com.tom_roush.pdfbox.cos.COSNumber).floatValue() })
        }
    }

    @Test fun richInlineCaptionWithVerticalOffsetPreservesGapAndConnector() {
        PDDocument().use { doc ->
            for(offset in listOf(-25f,25f)) {
                val line=annotation("Line").apply {
                    rectangle=PDRectangle(30f,60f,220f,60f)
                    contents="Styled caption"
                    cosObject.setItem(key("L"),floats(40f,80f,240f,100f))
                    cosObject.setBoolean(key("Cap"),true)
                    cosObject.setName(key("CP"),"Inline")
                    cosObject.setItem(key("CO"),floats(4f,offset))
                    cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><b>Styled</b> caption</p></body>""")
                }
                val appearance=PdfAnnotationAppearance.resolve(doc,line)
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(appearance)
                parser.parse()
                val names=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
                assertTrue(names.containsAll(listOf("W","Do","S","Tj")))
                assertTrue(line.cosObject.getBoolean(key("Cap"),false))
            }
        }
    }

    @Test fun richLineCaptionsPreserveSignedLeadersAndHorizontalOffset() {
        PDDocument().use { doc ->
            for(position in listOf("Top","Inline")) {
                val line=annotation("Line").apply {
                    rectangle=PDRectangle(30f,60f,220f,60f)
                    contents="Styled caption"
                    cosObject.setItem(key("L"),floats(40f,80f,240f,100f))
                    cosObject.setBoolean(key("Cap"),true)
                    cosObject.setName(key("CP"),position)
                    cosObject.setItem(key("LL"),COSFloat(-15f))
                    cosObject.setItem(key("LLO"),COSFloat(3f))
                    cosObject.setItem(key("LLE"),COSFloat(5f))
                    cosObject.setItem(key("CO"),floats(8f,if(position=="Top") 20f else 0f))
                    cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><b>Styled</b> caption</p></body>""")
                }
                val appearance=PdfAnnotationAppearance.resolve(doc,line)
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(appearance)
                parser.parse()
                val names=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
                assertTrue(names.contains("Do"))
                assertTrue(names.contains("Tj"))
                assertTrue(names.contains(if(position=="Inline") "W" else "S"))
                assertTrue(line.cosObject.getBoolean(key("Cap"),false))
                assertEquals(-15f,line.cosObject.getFloat(key("LL")),0f)
            }
        }
    }

    @Test fun richInlineCaptionClipsNativeLineWithoutOpaqueErasure() {
        PDDocument().use { doc ->
            val line=annotation("Line").apply {
                rectangle=PDRectangle(30f,60f,220f,60f)
                contents="Red bold"
                cosObject.setItem(key("L"),floats(40f,80f,240f,100f))
                cosObject.setBoolean(key("Cap"),true)
                cosObject.setName(key("CP"),"Inline")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="color:#ff0000">Red </span><b>bold</b></p></body>""")
            }
            val appearance=PdfAnnotationAppearance.resolve(doc,line)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(appearance)
            parser.parse()
            val names=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertTrue(names.contains("W"))
            assertTrue(names.contains("Do"))
            assertTrue(names.contains("Tj"))
            assertFalse(names.any { it in setOf("f","f*","B","B*") })
            assertTrue(line.cosObject.getBoolean(key("Cap"),false))
        }
    }

    @Test fun richTopCaptionRetainsLineAndAuthoredTextOperators() {
        PDDocument().use { doc ->
            val page=PDPage(); doc.addPage(page)
            val line=annotation("Line").apply {
                contents="Red bold"
                cosObject.setItem(key("L"),floats(40f,80f,240f,100f))
                cosObject.setBoolean(key("Cap"),true)
                cosObject.setName(key("CP"),"Top")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="color:#ff0000">Red </span><b>bold</b></p></body>""")
            }
            page.annotations.add(line)
            val appearance=PdfAnnotationAppearance.resolve(doc,line)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(appearance)
            parser.parse()
            val names=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertTrue(names.contains("Do"))
            assertTrue(names.contains("Tj"))
            assertTrue(line.cosObject.getBoolean(key("Cap"),false))
        }
    }

    @Test fun standardStampLabelsAndLineCaptionsSurviveFlatten() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val stamp=annotation("Stamp").apply {
                rectangle=PDRectangle(30f,160f,220f,45f)
                cosObject.setName(key("Name"),"NotForPublicRelease")
            }
            val line=annotation("Line").apply {
                rectangle=PDRectangle(30f,60f,220f,60f)
                cosObject.setItem(key("L"),floats(40f,80f,220f,80f))
                cosObject.setBoolean(key("Cap"),true)
                cosObject.setName(key("CP"),"Top")
                cosObject.setItem(key("CO"),floats(8f,20f))
                cosObject.setItem(key("LL"),COSFloat(-15f))
                cosObject.setItem(key("LLE"),COSFloat(5f))
                cosObject.setItem(key("LLO"),COSFloat(3f))
                contents="120 mm"
            }
            page.annotations.add(stamp);page.annotations.add(line)
            assertEquals(2,PdfFlattener().flattenPageAnnotations(doc,page))
            val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            PDDocument.load(bytes).use { saved ->
                assertTrue(saved.getPage(0).annotations.isEmpty())
                val text=com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved)
                assertTrue(text.contains("NOT FOR PUBLIC RELEASE"))
                assertTrue(text.contains("120 mm"))
            }
            val invalid=annotation("Line").apply {
                cosObject.setItem(key("LLE"),COSFloat(4f))
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,invalid) }
            val overflow=annotation("Line").apply {
                cosObject.setBoolean(key("Cap"),true)
                contents="W".repeat(100)
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,overflow) }
        }
    }

    @Test fun legacyRoundedSquareUsesNativeCurvesAndPreservesDashAfterFlatten() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val a=annotation("Square").apply {
                cosObject.setItem(key("Border"),floats(12f,8f,2f).apply { add(floats(4f,2f)) })
            }
            val ap=PdfAnnotationAppearance.resolve(doc,a)
            assertEquals(110f,ap.bBox.width,0f)
            assertEquals(60f,ap.bBox.height,0f)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            val ops=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertEquals(4,ops.count { it=="c" })
            assertEquals(1,ops.count { it=="B" })
            assertEquals(1,ops.count { it=="d" })
            val state=ap.resources.getExtGState(ap.resources.extGStateNames.single())
            assertEquals(0.8f,state.strokingAlphaConstant,0.001f)
            assertEquals(0.8f,state.nonStrokingAlphaConstant,0.001f)
            page.annotations.add(a)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            PDDocument.load(bytes).use { saved ->
                val p=saved.getPage(0)
                assertTrue(p.annotations.isEmpty())
                val form=p.resources.getXObject(p.resources.xObjectNames.single()) as
                    com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
                val reopened=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(form)
                reopened.parse()
                assertEquals(4,reopened.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>()
                    .count { it.name=="c" })
            }
        }
    }

    @Test fun roundedSquareRejectsAmbiguousAndOverflowingGeometry() {
        PDDocument().use { doc ->
            for(border in listOf(floats(12f,0f,2f),floats(55f,8f,2f),floats(12f,30f,2f))) {
                val a=annotation("Square").apply { cosObject.setItem(key("Border"),border) }
                assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,a) }
                assertNull(a.normalAppearanceStream)
            }
            val ambiguous=annotation("Square").apply {
                cosObject.setItem(key("Border"),floats(12f,8f,2f))
                cosObject.setItem(key("RD"),floats(1f,1f,1f,1f))
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,ambiguous) }
            val fillOnly=annotation("Square").apply {
                cosObject.setItem(key("Border"),floats(12f,8f,0f))
            }
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(PdfAnnotationAppearance.resolve(doc,fillOnly))
            parser.parse()
            val ops=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertEquals(4,ops.count { it=="c" })
            assertTrue(ops.contains("f"))
            assertFalse(ops.contains("B"))
        }
    }

    @Test fun cloudySquareCircleAndPlainCalloutGeneratePaint() {
        PDDocument().use { doc ->
            for(kind in listOf("Square","Circle")) {
                val a=annotation(kind).apply {
                    cosObject.setItem(key("BE"),COSDictionary().apply {
                        setName(key("S"),"C");setItem(key("I"),COSFloat(1f))
                    })
                }
                val appearance=PdfAnnotationAppearance.resolve(doc,a)
                assertNotNull(appearance)
                assertTrue(appearance.bBox.width>0)
            }
            val page=PDPage();doc.addPage(page)
            val a=annotation("FreeText").apply {
                rectangle=PDRectangle(10f,20f,200f,120f)
                contents="Callout text"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setName(key("IT"),"FreeTextCallout")
                cosObject.setName(key("LE"),"OpenArrow")
                cosObject.setItem(key("RD"),floats(70f,20f,10f,20f))
                cosObject.setItem(key("CL"),floats(20f,40f,60f,60f,80f,60f))
            }
            page.annotations.add(a)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
            assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc).contains("Callout text"))
            val invalid=annotation("Square").apply {
                cosObject.setItem(key("BE"),COSDictionary().apply {
                    setName(key("S"),"C");setItem(key("I"),COSFloat(3f))
                })
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,invalid) }
        }
    }

    @Test fun rotatedCalloutsKeepPageSpaceLeaderAndAsymmetricInnerRectangle() {
        val boxes=mapOf(0 to listOf(60f,20f,152f,70f),
            90 to listOf(20f,8f,70f,152f),180 to listOf(8f,10f,152f,70f),
            270 to listOf(10f,60f,70f,152f))
        for((angle,box) in boxes) {
            PDDocument().use { doc ->
                val page=PDPage();doc.addPage(page)
                val free=annotation("FreeText").apply {
                    rectangle=PDRectangle(30f,60f,220f,100f)
                    contents="Note"
                    cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                    cosObject.setName(key("IT"),"FreeTextCallout")
                    cosObject.setItem(key("RD"),floats(60f,10f,8f,20f))
                    cosObject.setItem(key("CL"),floats(50f,100f,90f,100f))
                    cosObject.setInt(key("Rotate"),angle)
                }
                val ap=PdfAnnotationAppearance.resolve(doc,free)
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
                parser.parse()
                val tokens=parser.tokens
                fun operator(name: String)=tokens.indexOfFirst {
                    it is com.tom_roush.pdfbox.contentstream.operator.Operator && it.name==name
                }
                fun operands(index: Int,count: Int)=tokens.subList(index-count,index)
                    .map { (it as com.tom_roush.pdfbox.cos.COSNumber).floatValue() }
                val move=operator("m")
                val line=operator("l")
                assertEquals(listOf(20f,40f),operands(move,2))
                assertEquals(listOf(60f,40f),operands(line,2))
                val rect=operator("re")
                assertEquals(box,operands(rect,4))
                if(angle!=0) assertTrue(line<operator("cm") && operator("cm")<rect)
                page.annotations.add(free)
                assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
                val bytes=ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
                PDDocument.load(bytes).use { saved ->
                    assertTrue(saved.getPage(0).annotations.isEmpty())
                    assertTrue(com.tom_roush.pdfbox.text.PDFTextStripper().getText(saved)
                        .filterNot { it.isWhitespace() }.contains("Note"))
                }
            }
        }
        PDDocument().use { doc ->
            val bad=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,220f,100f)
                contents="Note"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setInt(key("Rotate"),90)
                cosObject.setItem(key("RD"),floats(0f,80f,0f,30f))
            }
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,bad) }
            assertNull(bad.normalAppearanceStream)
        }
    }

    @Test fun xfaProducerMetadataDoesNotChangeRichTextOrAdmitUnknownAttributes() {
        PDDocument().use { doc ->
            val free=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,240f,80f)
                contents="Hello"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml" xmlns:xfa="http://www.xfa.org/schema/xfa-data/1.0/" xfa:APIVersion="Adobe Acrobat: 24.0" xfa:spec="2.0.2"><p><b>Hello</b></p></body>""")
            }
            val appearance=PdfAnnotationAppearance.resolve(doc,free)
            assertTrue(appearance.resources.fontNames.any { appearance.resources.getFont(it).name.contains("Bold",true) })
            free.cosObject.removeItem(key("AP"))
            free.cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml" xmlns:xfa="http://www.xfa.org/schema/xfa-data/1.0/" xfa:unknown="yes"><p>Hello</p></body>""")
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free) }
        }
    }

    @Test fun explicitRichLeadingSurvivesWrappingAndRejectsTightLineBoxes() {
        PDDocument().use { doc ->
            val free=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,240f,100f)
                contents="First\nSecond"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml" style="font-size:12pt;line-height:200%"><p>First</p><p>Second</p></body>""")
            }
            val ap=PdfAnnotationAppearance.resolve(doc,free)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            val tokens=parser.tokens
            val positions=tokens.indices.filter { i ->
                val token=tokens[i]
                token is com.tom_roush.pdfbox.contentstream.operator.Operator && token.name=="Td"
            }.map { i -> (tokens[i-1] as com.tom_roush.pdfbox.cos.COSNumber).floatValue() }
            assertEquals(2,positions.size)
            assertEquals(24f,positions[0]-positions[1],.001f)
            free.cosObject.removeItem(key("AP"))
            free.cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml" style="line-height:1pt"><p>First</p><p>Second</p></body>""")
            assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free) }
        }
    }

    @Test fun richTextStandardShorthandAndDecimalRgbPreserveSavedStyle() {
        PDDocument().use { doc ->
            val free=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,240f,100f)
                contents="Styled"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p style="font:italic bold 14pt Helvetica;color:rgb(10, 128, 255)">Styled</p></body>""")
            }
            val ap=PdfAnnotationAppearance.resolve(doc,free)
            assertTrue(ap.resources.fontNames.any { ap.resources.getFont(it).name=="Helvetica-BoldOblique" })
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            val tokens=parser.tokens
            assertTrue(tokens.indices.any { i ->
                val op=tokens[i] as? com.tom_roush.pdfbox.contentstream.operator.Operator
                op?.name=="rg" && i>=3 &&
                    kotlin.math.abs((tokens[i-3] as com.tom_roush.pdfbox.cos.COSNumber).floatValue()-10f/255)<.001f &&
                    kotlin.math.abs((tokens[i-2] as com.tom_roush.pdfbox.cos.COSNumber).floatValue()-128f/255)<.001f &&
                    kotlin.math.abs((tokens[i-1] as com.tom_roush.pdfbox.cos.COSNumber).floatValue()-1f)<.001f
            })
            for(style in listOf("color:rgb(256,0,0)","font:italic bold 14pt Helvetica;font-weight:normal",
                "font:italic bold 14pt Helvetica, serif")) {
                free.cosObject.removeItem(key("AP"))
                free.cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p style="$style">Styled</p></body>""")
                assertThrows(IOException::class.java) { PdfAnnotationAppearance.resolve(doc,free) }
            }
        }
    }

    @Test fun embeddedFamilyAliasRetainsInheritedBoldAndExplicitNormal() {
        val context=RuntimeEnvironment.getApplication()
        PDDocument().use { doc ->
            fun load(name: String)=context.assets.open("fonts/ocr/"+name+".ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val regular=load("NotoSans-Regular")
            val bold=load("NotoSans-Bold")
            val stem=regular.name.substringAfter('+').substringBeforeLast('-')
            val faces=listOf(regular,bold).associateBy { it.name.substringAfter('+').lowercase(java.util.Locale.ROOT) }
            val base=PdfRichFreeText.Style(regular,12f,listOf(0f,0f,0f),0)
            val xml="""<body xmlns="http://www.w3.org/1999/xhtml"><p><b><span style="font-family:$stem">Bold </span><span style="font-family:$stem;font-weight:normal">Normal</span></b></p></body>"""
            val runs=PdfRichFreeText.parse(xml,null,base,"Bold Normal") { faces[it] }.single().runs
            assertEquals(listOf("Bold ","Normal"),runs.map { it.text })
            assertEquals(listOf(bold.name,regular.name),runs.map { it.style.font.name })
            assertThrows(IOException::class.java) {
                PdfRichFreeText.parse(xml.replace("font-weight:normal","font-style:italic"),
                    null,base,"Bold Normal") { faces[it] }
            }
        }
    }

    @Test fun richJustificationExpandsSoftWrappedLinesButNotTheLastLine() {
        PDDocument().use { doc ->
            val free=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,60f,100f,160f)
                contents="one two three four five six seven eight nine ten"
                cosObject.setString(key("DA"),"/Helv 12 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml" style="text-align:justify"><p>one two three four five six seven eight nine ten</p></body>""")
            }
            val ap=PdfAnnotationAppearance.resolve(doc,free)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(ap)
            parser.parse()
            val ops=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertTrue(ops.contains("TJ"))
            assertEquals("Tj",ops.last { it=="Tj" || it=="TJ" })
        }
    }

    @Test fun singularSavedAppearanceMatrixRefusesBeforePageMutation() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val a=annotation("Square")
            val ap=PdfAnnotationAppearance.resolve(doc,a)
            ap.cosObject.setItem(key("Matrix"),floats(1f,1f,2f,2f,0f,0f))
            page.annotations.add(a)
            assertThrows(IOException::class.java) { PdfFlattener().flattenPageAnnotations(doc,page) }
            assertEquals(1,page.annotations.size)
            assertFalse(page.hasContents())
            ap.cosObject.setItem(key("Matrix"),floats(1f,0f,0f,1f,0f))
            assertThrows(IOException::class.java) { PdfFlattener().flattenPageAnnotations(doc,page) }
            ap.cosObject.setItem(key("Matrix"),floats(0f,1f,-1f,0f,0f,0f))
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,page))
        }
    }
    @Test fun orphanDuplicateAndMisdirectedWidgetsRefuseBeforeFlattening() {
        PDDocument().use { doc ->
            val a=PDPage();val b=PDPage();doc.addPage(a);doc.addPage(b)
            val orphan=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget().apply {
                rectangle=PDRectangle(10f,20f,80f,20f)
            }
            a.annotations.add(orphan)
            assertThrows(IOException::class.java) { PdfFlattener().flattenForms(doc) }
            assertEquals(1,a.annotations.size)
            a.annotations.clear()
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc)
            doc.documentCatalog.acroForm=form
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply { partialName="field" }
            form.fields.add(field)
            val widget=field.widgets.single()
            widget.rectangle=PDRectangle(10f,20f,80f,20f)
            widget.page=b
            a.annotations.add(widget)
            assertThrows(IOException::class.java) { PdfFlattener().flattenForms(doc) }
            widget.page=a
            b.annotations.add(widget)
            assertThrows(IOException::class.java) { PdfFlattener().flattenForms(doc) }
            assertEquals(1,form.fields.size)
            assertFalse(a.hasContents());assertFalse(b.hasContents())
        }
    }

    @Test fun singularSavedWidgetAppearanceRefusesBeforeFlattening() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc)
            doc.documentCatalog.acroForm=form
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply { partialName="field" }
            form.fields.add(field)
            val widget=field.widgets.single()
            widget.rectangle=PDRectangle(10f,20f,80f,20f)
            widget.page=page
            page.annotations.add(widget)
            val ap=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc).apply {
                bBox=PDRectangle(80f,20f)
                cosObject.setItem(key("Matrix"),floats(1f,1f,1f,1f,0f,0f))
            }
            widget.appearance=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary().apply {
                setNormalAppearance(ap)
            }
            form.setNeedAppearances(false)
            assertThrows(IOException::class.java) { PdfFlattener().flattenForms(doc) }
            assertEquals(1,form.fields.size)
            assertEquals(1,page.annotations.size)
            assertFalse(page.hasContents())
        }
    }

    @Test fun richFreeTextSwitchesBetweenEmbeddedAndBase14FontsAndAdmitsCmykOnSameLine() {
        val context=RuntimeEnvironment.getApplication()
        PDDocument().use { doc ->
            val embedded=context.assets.open("fonts/ocr/NotoSansDevanagari-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            val xml="""<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="font-family:Helvetica;font-weight:bold;color:cmyk(1,0,0,0)">INR </span><span style="color:cmyk(0,1,0,0)">हिन्दी</span><span style="font-family:Courier"> 42</span></p></body>"""
            val base=PdfRichFreeText.Style(embedded,12f,listOf(0f),0)
            val lines=PdfRichFreeText.parse(xml,null,base,"INR हिन्दी 42") { requested ->
                if(requested.contains("devanagari")) embedded else null
            }
            assertEquals(1,lines.size)
            val runs=lines.single().runs
            assertEquals(3,runs.size)
            assertEquals(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD,runs[0].style.font)
            assertEquals(listOf(1f,0f,0f,0f),runs[0].style.color)
            assertSame(embedded,runs[1].style.font)
            assertEquals(listOf(0f,1f,0f,0f),runs[1].style.color)
            assertEquals(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.COURIER,runs[2].style.font)
        }
    }

    @Test fun passwordCombRichRotatedAndBeveledTextWidgetsGenerateAndFlatten() {
        PDDocument().use { doc ->
            val page=PDPage(PDRectangle(612f,792f)); doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
                setNeedAppearances(true)
            }
            doc.documentCatalog.acroForm=form

            val pw=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="pw"; isPassword=true; defaultAppearance="/Helv 12 Tf 0 g"; value="s3cr3t!"
            }
            val pwWidget=pw.widgets.single().apply {
                rectangle=PDRectangle(40f,700f,140f,24f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply {
                    setItem(key("BC"),floats(0f,0f,0f))
                    setItem(key("BG"),floats(0.95f,0.95f,0.95f))
                })
                cosObject.setItem(key("BS"),COSDictionary().apply { setName(key("S"),"B"); setInt(key("W"),1) })
            }
            page.annotations.add(pwWidget); form.fields.add(pw)

            val comb=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="pin"; maxLen=6; isComb=true; defaultAppearance="/Helv 0 Tf 0 g"; value="AB12"
            }
            val combWidget=comb.widgets.single().apply {
                rectangle=PDRectangle(40f,660f,180f,26f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply {
                    setItem(key("BC"),floats(0f,0f,0f))
                })
            }
            page.annotations.add(combWidget); form.fields.add(comb)

            val richRot=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="note"; isMultiline=true; defaultAppearance="/Helv 11 Tf 0 g"; value="Line A\nLine B"
                cosObject.setString(key("RV"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><b>Line A</b></p><p><i>Line B</i></p></body>""")
            }
            val rotWidget=richRot.widgets.single().apply {
                rectangle=PDRectangle(40f,500f,40f,120f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply {
                    setInt(key("R"),90)
                    setItem(key("BC"),floats(0.2f,0.2f,0.2f))
                })
                cosObject.setItem(key("BS"),COSDictionary().apply { setName(key("S"),"I"); setInt(key("W"),1) })
            }
            page.annotations.add(rotWidget); form.fields.add(richRot)

            assertEquals(3,PdfFlattener().flattenForms(doc))
            assertTrue(form.fields.isEmpty())
            assertTrue(page.annotations.isEmpty())
            val extracted=com.tom_roush.pdfbox.text.PDFTextStripper().apply { sortByPosition=true }.getText(doc)
            assertFalse("Password plaintext leaked into appearance",extracted.contains("s3cr3t!"))
            assertTrue("Expected masked asterisks in extracted=$extracted",extracted.contains("*******"))
            assertTrue("Expected Line A in extracted=$extracted",extracted.contains("Line A"))
            assertTrue("Expected Line B in extracted=$extracted",extracted.contains("Line B"))
        }
    }

    @Test fun combOverflowAndPasswordMultilineRefuseCleanlyBeforeFlattening() {
        PDDocument().use { doc ->
            val page=PDPage(PDRectangle(612f,792f)); doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc)
            doc.documentCatalog.acroForm=form
            val comb=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="badComb"; maxLen=3; isComb=true; defaultAppearance="/Helv 10 Tf 0 g"
                cosObject.setString(key("V"),"ABCD")
            }
            comb.widgets.single().apply { rectangle=PDRectangle(20f,20f,90f,24f); this.page=page; page.annotations.add(this) }
            form.fields.add(comb)
            assertThrows(IOException::class.java) { PdfFlattener().flattenForms(doc) }
        }
    }

    @Test fun combUsesCommonAutoSizeAndListEmitsViewportClip() {
        PDDocument().use { doc ->
            val page=PDPage(); doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
                setNeedAppearances(true)
            }
            doc.documentCatalog.acroForm=form
            val comb=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="combAuto"; maxLen=4; isComb=true; defaultAppearance="/Helv 0 Tf 0 g"
                cosObject.setString(key("V"),"WiWi")
            }
            val cw=comb.widgets.single().apply {
                rectangle=PDRectangle(20f,20f,40f,36f); this.page=page
            }
            PdfWidgetAppearance.generate(doc,comb,cw)
            val cp=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(cw.normalAppearanceStream!!)
            cp.parse()
            val sizes=cp.tokens.mapIndexedNotNull { index, token ->
                if(token is com.tom_roush.pdfbox.contentstream.operator.Operator && token.name=="Tf")
                    (cp.tokens[index-1] as com.tom_roush.pdfbox.cos.COSNumber).floatValue() else null
            }
            assertTrue(sizes.isNotEmpty())
            assertEquals(1,sizes.distinct().size)
            val list=com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox(form).apply {
                partialName="listAuto"; defaultAppearance="/Helv 0 Tf 0 g"
                setOptions(listOf("First","Long option value","Third","Fourth"))
                cosObject.setString(key("V"),"Long option value")
                cosObject.setInt(key("TI"),1)
            }
            val lw=list.widgets.single().apply {
                rectangle=PDRectangle(20f,80f,90f,25f); this.page=page
            }
            PdfWidgetAppearance.generate(doc,list,lw)
            val lp=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(lw.normalAppearanceStream!!)
            lp.parse()
            val names=lp.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertTrue(names.contains("W"))
            assertTrue(names.contains("Tj"))
        }
    }

    @Test fun mixedWidgetsRefreshThroughOneConsistentAppearancePipeline() {
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
                setNeedAppearances(true)
            }
            doc.documentCatalog.acroForm=form
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="shared";defaultAppearance="/Helv 10 Tf 0 g"
                cosObject.setString(key("V"),"Shared text")
            }
            val ordinary=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget().apply {
                rectangle=PDRectangle(20f,20f,120f,36f);this.page=page
            }
            val automatic=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget().apply {
                rectangle=PDRectangle(20f,70f,120f,36f);this.page=page
                cosObject.setString(key("DA"),"/Helv 0 Tf 0 g")
            }
            field.widgets=listOf(ordinary,automatic)
            page.annotations.addAll(listOf(ordinary,automatic));form.fields.add(field)
            assertFalse(PdfWidgetAppearance.handles(field,ordinary))
            assertTrue(PdfWidgetAppearance.handles(field,automatic))
            assertEquals(1,PdfFlattener().flattenForms(doc))
            assertTrue(page.annotations.isEmpty())
            for(widget in listOf(ordinary,automatic)) {
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(widget.normalAppearanceStream!!)
                parser.parse()
                val ops=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
                assertTrue(ops.contains("W"))
                assertTrue(ops.contains("Tj"))
            }
        }
    }

    @Test fun automaticListFontSizeIsIndependentOfSavedTopIndex() {
        PDDocument().use { doc ->
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
            }
            doc.documentCatalog.acroForm=form
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox(form).apply {
                partialName="listScroll";defaultAppearance="/Helv 0 Tf 0 g"
                setOptions(listOf("Very long option value","Short","Last"))
                cosObject.setString(key("V"),"Short")
            }
            val widget=field.widgets.single().apply { rectangle=PDRectangle(20f,20f,100f,28f) }
            val sizes=(0..2).map { top ->
                field.cosObject.setInt(key("TI"),top)
                PdfWidgetAppearance.generate(doc,field,widget)
                val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(widget.normalAppearanceStream!!)
                parser.parse()
                val i=parser.tokens.indexOfFirst {
                    it is com.tom_roush.pdfbox.contentstream.operator.Operator && it.name=="Tf"
                }
                assertTrue(i>=2)
                (parser.tokens[i-1] as com.tom_roush.pdfbox.cos.COSNumber).floatValue()
            }
            assertEquals(1,sizes.distinct().size)
        }
    }

    @Test fun autosizeDetectionUsesPdfOperandsAndWidgetDefaultAppearancePrecedence() {
        for(da in listOf("/Helv 0 Tf 0 g","/Helv\n0.0\tTf 0 g","/Helv +0 Tf 0 g")) {
            assertTrue(da,PdfWidgetAppearance.hasAutomaticFontSize(da))
        }
        assertFalse(PdfWidgetAppearance.hasAutomaticFontSize("/Helv 10 Tf 0 g"))
        assertFalse(PdfWidgetAppearance.hasAutomaticFontSize("/Helv 10 Tf % 0 Tf\n0 g"))
        PDDocument().use { doc ->
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc)
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                defaultAppearance="/Helv 10 Tf 0 g"
            }
            val widget=field.widgets.single()
            widget.cosObject.setString(key("DA"),"/Helv 0.0 Tf 0 g")
            assertTrue(PdfWidgetAppearance.handles(field,widget))
        }
    }

    @Test fun autoSizeTextWidgetFitsLongValueButExplicitSizeDoesNotShrink() {
        PDDocument().use { doc ->
            val page=PDPage(); doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
                setNeedAppearances(true)
            }
            doc.documentCatalog.acroForm=form
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="fit"; defaultAppearance="/Helv 0 Tf 0 g"
                cosObject.setString(key("V"),"Long value 1234567890")
            }
            val widget=field.widgets.single().apply {
                rectangle=PDRectangle(20f,20f,100f,36f); this.page=page
            }
            page.annotations.add(widget); form.fields.add(field)
            PdfWidgetAppearance.generate(doc,field,widget)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(widget.normalAppearanceStream!!)
            parser.parse()
            val tokens=parser.tokens
            val tf=tokens.indexOfFirst { it is com.tom_roush.pdfbox.contentstream.operator.Operator && it.name=="Tf" }
            assertTrue(tf>=2)
            val size=(tokens[tf-1] as com.tom_roush.pdfbox.cos.COSNumber).floatValue()
            assertTrue(size in 4f..12f)
            val width=com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA
                .getStringWidth(field.valueAsString)/1000f
            // The fit is constrained by the actual value width, and should
            // no longer underfill by the previous coarse 25 percent step.
            assertTrue(size*width<=100f)
            assertTrue((size+0.5f)*width>=90f)
            field.defaultAppearance="/Helv 30 Tf 0 g"
            assertThrows(java.io.IOException::class.java) { PdfWidgetAppearance.generate(doc,field,widget) }
        }
    }

    @Test fun roundedLegacyWidgetBorderGeneratesCurvesAndDashAndFlattens() {
        PDDocument().use { doc ->
            val page=PDPage(); doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
                setNeedAppearances(true)
            }
            doc.documentCatalog.acroForm=form
            val field=com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField(form).apply {
                partialName="rounded"; defaultAppearance="/Helv 10 Tf 0 g"
                cosObject.setString(key("V"),"Sample")
            }
            val widget=field.widgets.single().apply {
                rectangle=PDRectangle(20f,20f,120f,30f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply {
                    setItem(key("BC"),floats(0f)); setItem(key("BG"),floats(1f))
                })
                cosObject.setItem(key("Border"),floats(8f,5f,2f).apply { add(floats(3f,2f)) })
            }
            page.annotations.add(widget); form.fields.add(field)
            assertTrue(PdfWidgetAppearance.handles(field,widget))
            PdfWidgetAppearance.generate(doc,field,widget)
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(widget.normalAppearanceStream!!)
            parser.parse()
            val names=parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().map { it.name }
            assertEquals(8,names.count { it=="c" })
            assertTrue(names.contains("d"))
            form.setNeedAppearances(false)
            assertEquals(1,PdfFlattener().flattenForms(doc))
        }
    }

    @Test fun missingAppearanceButtonsAndChoiceWidgetsGenerateAndFlatten() {
        PDDocument().use { doc ->
            val page=PDPage(PDRectangle(612f,792f)); doc.addPage(page)
            val form=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(key("Helv"),com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
                }
            }
            doc.documentCatalog.acroForm=form

            val check=com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox(form).apply {
                partialName="agree"
            }
            val checkWidget=check.widgets.single().apply {
                rectangle=PDRectangle(40f,700f,18f,18f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply {
                    setItem(key("BC"),floats(0f,0f,0f)); setItem(key("BG"),floats(1f,1f,1f)); setString(key("CA"),"4")
                })
            }
            check.cosObject.setName(key("V"),"Yes")
            page.annotations.add(checkWidget); form.fields.add(check)

            val radio=com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton(form).apply {
                partialName="choice"; exportValues=listOf("OptA","OptB")
            }
            val w1=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget().apply {
                rectangle=PDRectangle(40f,660f,16f,16f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply { setItem(key("BC"),floats(0f,0f,0f)) })
            }
            val w2=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget().apply {
                rectangle=PDRectangle(70f,660f,16f,16f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply { setItem(key("BC"),floats(0f,0f,0f)) })
            }
            radio.widgets=listOf(w1,w2)
            radio.cosObject.setName(key("V"),"OptB")
            page.annotations.addAll(listOf(w1,w2)); form.fields.add(radio)

            val btn=com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton(form).apply { partialName="submit" }
            val btnWidget=btn.widgets.single().apply {
                rectangle=PDRectangle(40f,610f,100f,28f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply {
                    setString(key("CA"),"Submit"); setItem(key("BC"),floats(0f,0f,0f)); setItem(key("BG"),floats(0.9f,0.9f,0.9f))
                })
            }
            page.annotations.add(btnWidget); form.fields.add(btn)

            val combo=com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox(form).apply {
                partialName="role"; defaultAppearance="/Helv 0 Tf 0 g"
                setOptions(listOf("e1","e2"),listOf("Editor","Reviewer"))
                setValue("e2")
            }
            combo.widgets.single().apply {
                rectangle=PDRectangle(40f,560f,140f,24f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply { setItem(key("BC"),floats(0f,0f,0f)) })
                page.annotations.add(this)
            }
            form.fields.add(combo)

            val list=com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox(form).apply {
                partialName="tags"; defaultAppearance="/Helv 10 Tf 0 g"; isMultiSelect=true
                setOptions(listOf("Alpha","Beta","Gamma"))
                setValue(listOf("Beta"))
            }
            list.widgets.single().apply {
                rectangle=PDRectangle(40f,480f,140f,60f); this.page=page
                cosObject.setItem(key("MK"),COSDictionary().apply { setItem(key("BC"),floats(0f,0f,0f)) })
                page.annotations.add(this)
            }
            form.fields.add(list)

            assertEquals(5,PdfFlattener().flattenForms(doc))
            assertTrue(form.fields.isEmpty())
            assertTrue(page.annotations.isEmpty())
            val extracted=com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
            assertTrue(extracted.contains("Submit"))
            assertTrue(extracted.contains("Reviewer"))
            assertTrue(extracted.contains("Beta"))
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @org.robolectric.annotation.Config(sdk = [36])
    @Test fun sameLineBase14ContextualMixedAndOverlappingCmykTransparencyGroupGenerate() {
        val context=RuntimeEnvironment.getApplication()
        PDDocument().use { doc ->
            val page=PDPage(PDRectangle(612f,792f)); doc.addPage(page)
            val hindi=context.assets.open("fonts/ocr/NotoSansDevanagari-Regular.ttf").use {
                com.tom_roush.pdfbox.pdmodel.font.PDType0Font.load(doc,it,false)
            }
            doc.documentCatalog.acroForm=com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc).apply {
                defaultResources=com.tom_roush.pdfbox.pdmodel.PDResources().apply { put(key("Dev"),hindi) }
            }
            val mixed=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,600f,360f,90f)
                contents="Total: हिन्दी 99"
                cosObject.setString(key("DA"),"/Dev 14 Tf 0 g")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><span style="font-family:Helvetica">Total: </span>हिन्दी<span style="font-family:Courier"> 99</span></p></body>""")
            }
            val cmykOverlap=annotation("FreeText").apply {
                rectangle=PDRectangle(30f,480f,320f,90f)
                contents="संयोजन"
                cosObject.setString(key("DA"),"/Dev 20 Tf 1 0 0 0 k")
                cosObject.setString(key("RC"),"""<body xmlns="http://www.w3.org/1999/xhtml"><p><u><span style="color:cmyk(1,0,0,0)">सं</span><span style="color:cmyk(0,1,0,0)">योजन</span></u></p></body>""")
            }
            page.annotations.addAll(listOf(mixed,cmykOverlap))
            val mixedAp=PdfAnnotationAppearance.resolve(doc,mixed)
            assertTrue(mixedAp.resources.fontNames.map { mixedAp.resources.getFont(it) }.any { it is com.tom_roush.pdfbox.pdmodel.font.PDType1Font })
            val overlapAp=PdfAnnotationAppearance.resolve(doc,cmykOverlap)
            val childForms=overlapAp.resources.xObjectNames.mapNotNull {
                overlapAp.resources.getXObject(it) as? com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
            }
            assertTrue("Expected isolated DeviceCMYK transparency group",childForms.any { formXObj ->
                val group=formXObj.cosObject.getDictionaryObject(key("Group")) as? COSDictionary
                group?.getNameAsString(key("S"))=="Transparency" &&
                    group.getNameAsString(key("CS"))=="DeviceCMYK" &&
                    group.getBoolean(key("I"),false)
            })
            assertEquals(2,PdfFlattener().flattenPageAnnotations(doc,page))
            val stripped=com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
            assertTrue(stripped.contains("Total:"))
            assertTrue(stripped.contains("99"))
        }
    }
}
