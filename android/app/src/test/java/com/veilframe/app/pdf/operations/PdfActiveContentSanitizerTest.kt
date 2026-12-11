package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PdfActiveContentSanitizerTest {
    private fun n(value: String) = COSName.getPDFName(value)

    @Test fun cumulativeSharedReferencesConsumeTraversalBudget() {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            val shared = n("Repeated")
            val outer = COSArray().apply {
                repeat(16) { add(COSArray().apply { repeat(16) { add(shared) } }) }
            }
            doc.documentCatalog.cosObject.setItem(n("SharedReferenceFixture"), outer)
            PdfActiveContentSanitizer.verify(doc, true, true, maxVisitedNodes = 1024)
            assertThrows(IOException::class.java) {
                PdfActiveContentSanitizer.verify(doc, true, true, maxVisitedNodes = 128)
            }
        }
    }

    @Test fun cancellationInterruptsActiveContentTraversal() {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            val items = COSArray().apply { repeat(40) { add(COSDictionary().apply { setInt(n("Audit"),it) }) } }
            doc.documentCatalog.cosObject.setItem(n("Fixture"),items)
            var calls=0
            assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                PdfActiveContentSanitizer.remove(doc,true,true) {
                    if (++calls>=8) throw kotlinx.coroutines.CancellationException("requested")
                }
            }
        }
    }

    @Test fun prunesEmptyNameTreeBranchesAndRepairsAllAncestorLimits() {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            fun leaf(key: String, script: Boolean) = COSDictionary().apply {
                val text = com.tom_roush.pdfbox.cos.COSString(key)
                setItem(n("Names"), COSArray().apply {
                    add(text)
                    add(COSDictionary().apply {
                        if (script) { setItem(n("S"), n("JavaScript")); setString(n("JS"), "fixture") }
                        else setString(n("Value"), "keep")
                    })
                })
                setItem(n("Limits"), COSArray().apply { add(text); add(text) })
            }
            val branch = COSDictionary().apply {
                setItem(n("Kids"), COSArray().apply { add(leaf("a",true)); add(leaf("b",false)) })
                setItem(n("Limits"), COSArray().apply {
                    add(com.tom_roush.pdfbox.cos.COSString("a")); add(com.tom_roush.pdfbox.cos.COSString("b"))
                })
            }
            val root = COSDictionary().apply { setItem(n("Kids"), COSArray().apply { add(branch); add(leaf("c",false)) }) }
            doc.documentCatalog.cosObject.setItem(n("Names"), COSDictionary().apply { setItem(n("Custom"),root) })
            PdfActiveContentSanitizer.remove(doc,true,false)
            val limits = branch.getDictionaryObject(n("Limits")) as COSArray
            assertEquals("b",(limits.getObject(0) as com.tom_roush.pdfbox.cos.COSString).string)
            assertEquals(1,(branch.getDictionaryObject(n("Kids")) as COSArray).size())
            PdfActiveContentSanitizer.verify(doc,true,false)
        }
    }

    @Test fun noRequestedRemovalDoesNotTraverseAndOpaqueMultimediaFailsClosed() {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            val media = COSDictionary().apply { setItem(n("Subtype"),n("RichMedia")) }
            doc.documentCatalog.cosObject.setItem(n("MediaFixture"),media)
            PdfActiveContentSanitizer.remove(doc,false,false,maxVisitedNodes=1)
            assertThrows(IOException::class.java) { PdfActiveContentSanitizer.remove(doc,true,false) }
        }
    }

    @Test fun relatedFileSpecificationIsNotLeftReachable() {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.documentCatalog.cosObject.setItem(n("RelatedFixture"),COSDictionary().apply {
                setItem(n("Type"),n("Filespec"))
                setItem(n("RF"),COSDictionary())
            })
            PdfActiveContentSanitizer.remove(doc,false,true)
            assertNull(doc.documentCatalog.cosObject.getItem(n("RelatedFixture")))
        }
    }
    @Test fun loadedRewriteRemovesScriptSentinelAndPreservesNameTreePairs() {
        val marker = "VeilFramePrivateScriptPayload_37601"
        val source = PDDocument().use { document ->
            document.addPage(PDPage())
            val names = COSDictionary().apply {
                setItem(n("Names"), COSArray().apply {
                    add(com.tom_roush.pdfbox.cos.COSString("a-script"))
                    add(COSDictionary().apply { setItem(n("S"), n("JavaScript")); setString(n("JS"), marker) })
                    add(com.tom_roush.pdfbox.cos.COSString("b-keep"))
                    add(COSDictionary().apply { setString(n("Value"), "retained") })
                })
            }
            document.documentCatalog.cosObject.setItem(n("Names"), COSDictionary().apply { setItem(n("Custom"), names) })
            ByteArrayOutputStream().use { document.save(it); it.toByteArray() }
        }
        assertTrue(String(source, Charsets.ISO_8859_1).contains(marker))
        val saved = PDDocument.load(source).use { document ->
            PdfActiveContentSanitizer.remove(document, javascript = true, attachments = false)
            ByteArrayOutputStream().use { document.save(it); it.toByteArray() }
        }
        assertFalse(String(saved, Charsets.ISO_8859_1).contains(marker))
        PDDocument.load(saved).use { document ->
            PdfActiveContentSanitizer.verify(document, javascript = true, attachments = false)
            val root = document.documentCatalog.cosObject.getDictionaryObject(n("Names")) as COSDictionary
            val leaf = root.getDictionaryObject(n("Custom")) as COSDictionary
            val pairs = leaf.getDictionaryObject(n("Names")) as COSArray
            assertEquals(2, pairs.size())
            assertEquals("b-keep", (pairs.getObject(0) as com.tom_roush.pdfbox.cos.COSString).string)
        }
    }

    @Test fun removesNestedActionsAndFileAttachmentsWithoutLosingNavigation() {
        val bytes = PDDocument().use { document ->
            val page = PDPage(); document.addPage(page)
            val action = COSDictionary().apply {
                setItem(n("S"), n("JavaScript")); setString(n("JS"), "app.alert('test')")
            }
            val next = COSDictionary().apply {
                setItem(n("S"), n("GoTo")); setItem(n("Next"), action)
            }
            document.documentCatalog.cosObject.setItem(n("OpenAction"), next)
            page.cosObject.setItem(n("AA"), COSDictionary().apply { setItem(n("O"), action) })
            page.cosObject.setItem(n("Annots"), COSArray().apply {
                add(COSDictionary().apply { setItem(n("Subtype"), n("FileAttachment")) })
                add(COSDictionary().apply { setItem(n("Subtype"), n("Text")) })
            })
            PdfActiveContentSanitizer.remove(document, javascript = true, attachments = true)
            ByteArrayOutputStream().use { document.save(it); it.toByteArray() }
        }
        PDDocument.load(bytes).use { document ->
            val open = document.documentCatalog.cosObject.getDictionaryObject(n("OpenAction")) as COSDictionary
            assertEquals(n("GoTo"), open.getDictionaryObject(n("S")))
            assertNull(open.getItem(n("Next")))
            val page = document.getPage(0)
            val aa = page.cosObject.getDictionaryObject(n("AA")) as COSDictionary
            assertNull(aa.getItem(n("O")))
            val annotations = page.cosObject.getDictionaryObject(n("Annots")) as COSArray
            assertEquals(1, annotations.size())
        }
    }

    @Test
    fun maliciouslyLargeReachableCosGraphFailsClosedAtExplicitBudget() {
        PDDocument().use { document ->
            document.addPage(PDPage())
            val entries = COSArray()
            repeat(40) { index ->
                entries.add(COSDictionary().apply {
                    setString(n("Evidence"), "entry-$index")
                })
            }
            document.documentCatalog.cosObject.setItem(n("AdversarialEntries"), entries)
            try {
                PdfActiveContentSanitizer.verify(document, javascript = true, attachments = false, maxVisitedNodes = 12)
                fail("A bounded sanitizer must reject unsupported object graphs")
            } catch (e: IOException) {
                assertTrue(e.message?.contains("safety budget") == true)
            }
        }
    }

    @Test
    fun selfReferentialCosDictionaryDoesNotLoopForever() {
        PDDocument().use { document ->
            document.addPage(PDPage())
            val cyclic = COSDictionary()
            cyclic.setItem(n("Self"), cyclic)
            document.documentCatalog.cosObject.setItem(n("CyclicRef"), cyclic)
            PdfActiveContentSanitizer.verify(document, javascript = true, attachments = false)
        }
    }

    @Test fun repairsUnchangedNameTreeLimitsAndRejectsStaleSerializedWitness() {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            fun text(s: String)=com.tom_roush.pdfbox.cos.COSString(s)
            val leaf=COSDictionary().apply {
                setItem(n("Names"),COSArray().apply { add(text("a"));add(text("public"));add(text("z"));add(text("retained")) })
                setItem(n("Limits"),COSArray().apply { add(text("wrong"));add(text("wrong")) })
            }
            val tree=COSDictionary().apply { setItem(n("Kids"),COSArray().apply { add(leaf) }) }
            doc.documentCatalog.cosObject.setItem(n("Names"),COSDictionary().apply { setItem(n("Custom"),tree) })
            assertThrows(IOException::class.java) { PdfActiveContentSanitizer.verify(doc,true,false) }
            PdfActiveContentSanitizer.remove(doc,true,false)
            val limits=leaf.getDictionaryObject(n("Limits")) as COSArray
            assertEquals("a",(limits.getObject(0) as com.tom_roush.pdfbox.cos.COSString).string)
            assertEquals("z",(limits.getObject(1) as com.tom_roush.pdfbox.cos.COSString).string)
            PDDocument.load(ByteArrayOutputStream().also { doc.save(it) }.toByteArray()).use {
                PdfActiveContentSanitizer.verify(it,true,false)
            }
            leaf.removeItem(n("Limits"))
            assertThrows(IOException::class.java) { PdfActiveContentSanitizer.verify(doc,true,false) }
            PdfActiveContentSanitizer.remove(doc,true,false)
            assertNotNull(leaf.getDictionaryObject(n("Limits")))
        }
    }
}
