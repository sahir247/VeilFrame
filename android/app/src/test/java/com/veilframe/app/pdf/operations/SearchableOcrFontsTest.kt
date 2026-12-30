package com.veilframe.app.pdf.operations

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchableOcrFontsTest {
    @Test fun staticCollectionFaceSurvivesSubsetAndUnicodeReadback() {
        val context: Context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        // Build a one-face TTC from a bundled static OFL TTF. Table offsets
        // are relative to the start of the collection rather than the sfnt.
        val standalone = context.assets.open("fonts/ocr/NotoSansDevanagari-Regular.ttf").use { it.readBytes() }
        val face = ByteBuffer.wrap(standalone)
        val tables = face.getShort(4).toInt() and 0xffff
        repeat(tables) { index ->
            val field = 12 + index*16 + 8
            face.putInt(field, face.getInt(field)+16)
        }
        val file = File.createTempFile("ocr_test_",".ttc",context.cacheDir)
        try {
            val header = ByteBuffer.allocate(16).putInt(0x74746366).putInt(0x00010000).putInt(1).putInt(16).array()
            file.outputStream().use { it.write(header); it.write(standalone) }
            val word = "हिन्दी"
            val bytes = ByteArrayOutputStream()
            PDDocument().use { doc ->
                SearchableOcrCollectionFonts(doc,listOf(file)).use { fonts ->
                    val page = PDPage()
                    doc.addPage(page)
                    val selected = requireNotNull(fonts.select(word))
                    assertSame(selected.first, requireNotNull(fonts.select(word)).first)
                    PDPageContentStream(doc,page).use { stream ->
                        stream.beginText()
                        stream.setFont(selected.first,12f)
                        stream.showText(word)
                        stream.endText()
                    }
                    doc.save(bytes)
                }
            }
            PDDocument.load(bytes.toByteArray()).use { saved ->
                assertArrayEquals(digestOcrWords(sequenceOf(word)),digestSerializedOcrLayer(saved.getPage(0)))
            }
        } finally {
            file.delete()
        }
    }

    @Test fun bundledFontsRoundTripExactUnicodeThroughSavedPdf() {
        val context: Context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val words = listOf("English","हिन्दी","বাংলা","Ελληνικά","Русский")
        val bytes = ByteArrayOutputStream()
        PDDocument().use { document ->
            SearchableOcrFonts(context,document).use { fonts ->
                val page = PDPage()
                document.addPage(page)
                PDPageContentStream(document,page).use { stream ->
                    stream.beginText()
                    for (word in words) {
                        val (font,width) = fonts.select(word)
                        assertTrue(width > 0)
                        stream.setFont(font,12f)
                        stream.showText(word)
                    }
                    stream.endText()
                }
                document.save(bytes)
            }
        }
        PDDocument.load(bytes.toByteArray()).use { saved ->
            assertArrayEquals(digestOcrWords(words.asSequence()),digestSerializedOcrLayer(saved.getPage(0)))
        }
    }

    @Test fun mixedScriptWordUsesCompleteFontRunsAndExactSavedWordDigest() {
        val context: Context=RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val word="हिन्दीবাংলা"
        val next="English"
        val bytes=ByteArrayOutputStream()
        PDDocument().use { document ->
            SearchableOcrFonts(context,document) {
                throw AssertionError("Bundled mixed-script coverage must not enumerate installed fonts")
            }.use { fonts ->
                val runs=fonts.selectRuns(word)
                assertEquals(word,runs.joinToString("") { it.text })
                assertTrue(runs.size>=2)
                val page=PDPage()
                document.addPage(page)
                PDPageContentStream(document,page).use { stream ->
                    writeOcrWord(stream,runs,OcrPageGeometry.Placement(20f,50f,1f,0f,100f,20f))
                    writeOcrWord(stream,fonts.selectRuns(next),OcrPageGeometry.Placement(130f,50f,1f,0f,60f,20f))
                }
                document.save(bytes)
            }
        }
        PDDocument.load(bytes.toByteArray()).use { saved ->
            assertArrayEquals(digestOcrWords(sequenceOf(word,next)),digestVerifiedInvisibleOcrLayer(saved.getPage(0)))
            assertFalse(digestOcrWords(sequenceOf("हिन्दी","বাংলা",next)).contentEquals(digestSerializedOcrLayer(saved.getPage(0))))
        }
    }
    @Test fun incompleteMarkedWordCannotPassSerializedVerification() {
        val context: Context=RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            val page=PDPage()
            doc.addPage(page)
            PDPageContentStream(doc,page).use { stream ->
                stream.beginMarkedContent(com.tom_roush.pdfbox.cos.COSName.getPDFName("VFWord"))
                stream.beginText()
                stream.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,12f)
                stream.showText("one")
                stream.endText()
                stream.endMarkedContent()
            }
            assertThrows(java.io.IOException::class.java) { digestSerializedOcrLayer(page) }
        }
    }

    @Test fun visibleTextOrMissingMatrixCannotSatisfyProductionInvisibleLayerVerifier() {
        val context: Context=RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        for(visible in listOf(true,false)) PDDocument().use { doc ->
            val page=PDPage()
            doc.addPage(page)
            PDPageContentStream(doc,page).use { stream ->
                stream.beginText()
                stream.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,12f)
                if(visible) stream.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(1f,0f,0f,1f,10f,20f))
                else stream.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.NEITHER)
                stream.showText("word")
                stream.endText()
            }
            assertArrayEquals(digestOcrWords(sequenceOf("word")),digestSerializedOcrLayer(page))
            assertThrows(java.io.IOException::class.java) { digestVerifiedInvisibleOcrLayer(page) }
        }
    }

    @Test fun groupedWordCannotCombineSeparateTextMatricesIntoOneWitness() {
        val context: Context=RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            PDPageContentStream(doc,page).use { stream ->
                stream.beginMarkedContent(com.tom_roush.pdfbox.cos.COSName.getPDFName("VFWord"))
                repeat(2) { i ->
                    stream.beginText()
                    stream.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,12f)
                    stream.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.NEITHER)
                    stream.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(1f,0f,0f,1f,10f,20f+i*30f))
                    stream.showText("word")
                    stream.endText()
                }
                stream.endMarkedContent()
            }
            assertArrayEquals(digestOcrWords(sequenceOf("wordword")),digestSerializedOcrLayer(page))
            assertThrows(java.io.IOException::class.java) { digestVerifiedInvisibleOcrLayer(page) }
        }
    }
    @Test fun paintingOperatorsAndOversizeWordsCannotPassInvisibleLayerVerification() {
        val context: Context=RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        for(oversize in listOf(false,true)) PDDocument().use { doc ->
            val page=PDPage();doc.addPage(page)
            PDPageContentStream(doc,page).use { stream ->
                if(!oversize) { stream.addRect(1f,1f,5f,5f);stream.fill() }
                stream.beginText()
                stream.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,12f)
                stream.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.NEITHER)
                stream.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(1f,0f,0f,1f,10f,20f))
                stream.showText(if(oversize) "x".repeat(16385) else "word")
                stream.endText()
            }
            assertThrows(java.io.IOException::class.java) { digestVerifiedInvisibleOcrLayer(page) }
        }
    }

    @Test fun duplicateCollectionFaceOffsetsAreRejectedBeforeFontboxParsing() {
        val context: Context=RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val file=File.createTempFile("ocr_duplicate_",".ttc",context.cacheDir)
        try {
            file.writeBytes(ByteBuffer.allocate(40).putInt(0x74746366).putInt(0x00010000)
                .putInt(2).putInt(20).putInt(20).array())
            PDDocument().use { doc ->
                SearchableOcrCollectionFonts(doc,listOf(file)).use { fonts ->
                    assertNull(fonts.select("हिन्दी"))
                }
            }
        } finally { file.delete() }
    }
}
