package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
class PdfVerifiedExportTest {
    @Test
    fun rejectedVerificationNeverOpensDestination() = runBlocking {
        PDDocument().use { document ->
            document.addPage(PDPage())
            var opened = false
            try {
                exportVerifiedPdf(RuntimeEnvironment.getApplication(), document, 1, verify = {
                    throw IOException("rejected")
                }) { opened = true; ByteArrayOutputStream() }
                fail("Expected verification failure")
            } catch (e: IOException) {
                assertEquals("rejected", e.message)
            }
            assertFalse(opened)
        }
    }

    @Test fun stagedCopyRejectsShortOrGrowingSourceAndSinkFailure() = runBlocking<Unit> {
        for(expected in listOf(2L,4L)) {
            val output=ByteArrayOutputStream()
            try {
                copyVerifiedPdfBytes(java.io.ByteArrayInputStream(byteArrayOf(1,2,3)),output,expected)
                fail("Length mismatch accepted")
            } catch(_: IOException) {}
        }
        val output=ByteArrayOutputStream()
        copyVerifiedPdfBytes(java.io.ByteArrayInputStream(byteArrayOf(1,2,3)),output,3)
        assertArrayEquals(byteArrayOf(1,2,3),output.toByteArray())
        val sink=object: java.io.OutputStream() {
            override fun write(b: Int) { throw IOException("sink refused") }
        }
        try {
            copyVerifiedPdfBytes(java.io.ByteArrayInputStream(byteArrayOf(1,2,3)),sink,3)
            fail("Sink failure accepted")
        } catch(e: IOException) { assertEquals("sink refused",e.message) }
    }

    @Test fun sameLengthMutationCannotPassDigestVerifiedCopy() = runBlocking<Unit> {
        val bytes=byteArrayOf(1,2,3)
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val output=ByteArrayOutputStream()
        copyVerifiedPdfBytes(java.io.ByteArrayInputStream(bytes),output,3,digest)
        assertArrayEquals(bytes,output.toByteArray())
        try {
            copyVerifiedPdfBytes(java.io.ByteArrayInputStream(byteArrayOf(1,2,4)),ByteArrayOutputStream(),3,digest)
            fail("Same-size change accepted")
        } catch(e: IOException) { assertEquals("Verified PDF content changed during copy",e.message) }
    }

    @Test fun changedStagedContentBeforeDestinationOpenIsRejected() = runBlocking<Unit> {
        val context=RuntimeEnvironment.getApplication()
        val prior=context.cacheDir.listFiles().orEmpty().toSet()
        PDDocument().use { document ->
            document.addPage(PDPage())
            var opened=false
            try {
                exportVerifiedPdf(context,document,1,verify={
                    val staged=context.cacheDir.listFiles().orEmpty().single {
                        it !in prior && it.name.startsWith("vf_verified_") && it.name.endsWith(".pdf")
                    }
                    java.io.RandomAccessFile(staged,"rw").use { file ->
                        val first=file.readByte()
                        file.seek(0)
                        file.writeByte(first.toInt() xor 1)
                    }
                }) { opened=true;ByteArrayOutputStream() }
                fail("Changed staging accepted")
            } catch(e: IOException) { assertEquals("Verified PDF changed before transfer",e.message) }
            assertFalse(opened)
        }
    }

    @Test fun verifiedExportPropagatesDestinationCloseFailure() = runBlocking<Unit> {
        PDDocument().use { document ->
            document.addPage(PDPage())
            val output=object: ByteArrayOutputStream() {
                override fun close() { throw IOException("destination close failed") }
            }
            try {
                exportVerifiedPdf(RuntimeEnvironment.getApplication(),document,1) { output }
                fail("Close failure accepted")
            } catch(e: IOException) { assertEquals("destination close failed",e.message) }
        }
    }

    @Test fun rewriteGuardRejectsEmptyRightsEnabledAndEncryptedDocuments() {
        PDDocument().use { doc ->
            assertThrows(IOException::class.java) { requirePdfRewriteAllowed(doc) }
            doc.addPage(PDPage())
            requirePdfRewriteAllowed(doc)
            doc.documentCatalog.cosObject.setItem(COSName.getPDFName("Perms"),com.tom_roush.pdfbox.cos.COSDictionary())
            assertThrows(IOException::class.java) { requirePdfRewriteAllowed(doc) }
        }
        val encrypted=PDDocument().use { doc ->
            doc.addPage(PDPage())
            val permission=com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()
            doc.protect(com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner","user",permission))
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        PDDocument.load(encrypted,"owner").use { doc ->
            assertTrue(doc.isEncrypted)
            assertThrows(IOException::class.java) { requirePdfRewriteAllowed(doc) }
        }
    }

    @Test
    fun rotatedCropPlacementMapsImageCorners() {
        val crop = PDRectangle(10f, 20f, 100f, 200f)
        val expected = listOf(10f to 20f, 110f to 20f, 110f to 220f, 10f to 220f)
        for ((index, rotation) in listOf(0, 90, 180, 270).withIndex()) {
            val matrix = rasterPlacement(crop, rotation)
            val p = matrix.transformPoint(0f, 0f)
            assertEquals(expected[index].first, p.x, 0.001f)
            assertEquals(expected[index].second, p.y, 0.001f)
            val opposite = matrix.transformPoint(1f, 1f)
            assertEquals(expected[(index + 2) % 4].first, opposite.x, 0.001f)
            assertEquals(expected[(index + 2) % 4].second, opposite.y, 0.001f)
        }
    }

    @Test
    fun embeddedLatinUnicodeSurvivesSerialization() {
        val context = RuntimeEnvironment.getApplication()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
        val input = "café naïve Ångström €"
        val bytes = PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            val (font, _) = SearchableOcrFonts(context, document).select(input)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(font, 12f)
                stream.newLineAtOffset(30f, 100f)
                stream.showText(input)
                stream.endText()
            }
            ByteArrayOutputStream().use { output -> document.save(output); output.toByteArray() }
        }
        PDDocument.load(bytes).use {
            assertEquals(input, PDFTextStripper().getText(it).trim())
            assertArrayEquals(digestOcrWords(sequenceOf(input)), digestSerializedOcrLayer(it.getPage(0)))
            assertFalse(digestOcrWords(sequenceOf("cafe naive Angstrom €")).contentEquals(digestSerializedOcrLayer(it.getPage(0))))
        }
    }

    @Test
    fun metadataMarkerAbsentFromFullRewrite() {
        val source = PDDocument().use { document ->
            document.addPage(PDPage())
            document.documentInformation.author = "VeilFrameUniquePrivateAuthor_4719"
            ByteArrayOutputStream().use { document.save(it); it.toByteArray() }
        }
        assertTrue(String(source, Charsets.ISO_8859_1).contains("VeilFrameUniquePrivateAuthor_4719"))
        val saved = PDDocument.load(source).use { document ->
            stripPdfMetadata(document)
            ByteArrayOutputStream().use { document.save(it); it.toByteArray() }
        }
        assertFalse(String(saved, Charsets.ISO_8859_1).contains("VeilFrameUniquePrivateAuthor_4719"))
        PDDocument.load(saved).use(::verifyStrippedPdfMetadata)
    }

    @Test fun invalidPageCountAndDigestFailBeforeDestinationWrites() = runBlocking<Unit> {
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            var opened=false
            for(expected in listOf(0,2)) {
                try {
                    exportVerifiedPdf(RuntimeEnvironment.getApplication(),doc,expected) {
                        opened=true;ByteArrayOutputStream()
                    }
                    fail("Invalid expected count accepted")
                } catch(_: IOException) {}
            }
            assertFalse(opened)
        }
        val sink=ByteArrayOutputStream()
        try {
            copyVerifiedPdfBytes(byteArrayOf(1,2).inputStream(),sink,2,byteArrayOf(1))
            fail("Invalid digest accepted")
        } catch(_: IllegalArgumentException) {}
        assertEquals(0,sink.size())
    }
}
