package com.veilframe.app.pdf.operations

import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
class TextExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun initPdfBox() {
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
    }

    private fun writeMultiPagePdf(lines: List<String>): File {
        val file = tempFolder.newFile("sample.pdf")
        PDDocument().use { doc ->
            for (line in lines) {
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText(line)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun extractsAllPagesAndRangesWithPageBreaks() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val file = writeMultiPagePdf(listOf("Alpha one", "Beta two", "Gamma three"))
        val extractor = TextExtractor()

        val all = extractor.extractText(ctx, Uri.fromFile(file)).getOrThrow()
        assertEquals(3, all.pageCount)
        assertEquals(3, all.pageTexts.size)
        assertEquals("Alpha one", all.pageTexts[0])
        assertEquals("Beta two", all.pageTexts[1])
        assertEquals("Gamma three", all.pageTexts[2])
        assertTrue(all.text.contains("--- Page Break ---"))

        val range = extractor.extractText(
            ctx,
            Uri.fromFile(file),
            TextExtractionOptions(startPage = 2, endPage = 2, addPageBreaks = false),
        ).getOrThrow()
        assertEquals(listOf("Beta two"), range.pageTexts)
        assertEquals(2, range.wordCount)
    }

    @Test
    fun rejectsOutOfBoundsPageRangesAndEmptyText() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val file = writeMultiPagePdf(listOf("Only page"))
        val extractor = TextExtractor()

        assertTrue(
            extractor.extractText(ctx, Uri.fromFile(file), TextExtractionOptions(startPage = 0, endPage = 1)).isFailure,
        )
        assertTrue(
            extractor.extractText(ctx, Uri.fromFile(file), TextExtractionOptions(startPage = 5, endPage = 6)).isFailure,
        )
        assertTrue(
            extractor.extractText(ctx, Uri.fromFile(file), TextExtractionOptions(startPage = 2, endPage = 1)).isFailure,
        )

        val out = ByteArrayOutputStream()
        assertTrue(extractor.saveTextToFile("hello utf-8", out).isSuccess)
        assertEquals("hello utf-8", out.toString(Charsets.UTF_8.name()))
    }
}
