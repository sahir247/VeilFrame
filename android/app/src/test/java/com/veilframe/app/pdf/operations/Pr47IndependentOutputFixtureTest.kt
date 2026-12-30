package com.veilframe.app.pdf.operations

import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.veilframe.app.tools.AiBundleEngine
import com.veilframe.app.tools.BundleTokenizer
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Only synthetic fixtures, never user/device files. Exercise production
 * transformation and bundle builder, then pass serialized outputs to
 * independent desktop parsers in CI. Not a physical-device acceptance test. */
@RunWith(RobolectricTestRunner::class)
class Pr47IndependentOutputFixtureTest {
    private fun key(s: String)=COSName.getPDFName(s)
    private fun withOutput(block: (File)->Unit) {
        val context=RuntimeEnvironment.getApplication()
        val dir=kotlin.io.path.createTempDirectory("pr47-output").toFile()
        try {
            block(dir)
            System.getenv("VEILFRAME_AUDIT_OUTPUT_DIR")?.let { path ->
                val target=File(path)
                check(target.isDirectory || target.mkdirs())
                dir.listFiles()!!.filter { it.isFile }.forEach { it.copyTo(File(target,it.name),overwrite=true) }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun serializedPdfTransformationProducesIndependentWitnesses()=withOutput { dir ->
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
        val source=File(dir,"source.pdf")
        val output=File(dir,"sanitized.pdf")
        PDDocument().use { doc ->
            val page=PDPage(PDRectangle(300f,400f));doc.addPage(page)
            doc.documentInformation.author="VF_SYNTHETIC_METADATA_47"
            doc.documentCatalog.metadata=PDMetadata(doc).apply {
                cosObject.createOutputStream().use { it.write("VF_SYNTHETIC_XMP_47".toByteArray(Charsets.US_ASCII)) }
            }
            val script=COSDictionary().apply {
                setItem(key("S"),key("JavaScript"));setString(key("JS"),"VF_SYNTHETIC_SCRIPT_47")
            }
            val payload=doc.document.createCOSStream().apply {
                setItem(key("Type"),key("EmbeddedFile"))
                createOutputStream().use { it.write("VF_SYNTHETIC_ATTACHMENT_47".toByteArray(Charsets.US_ASCII)) }
            }
            val attachment=COSDictionary().apply {
                setItem(key("Type"),key("Filespec"));setString(key("F"),"fixture.txt")
                setItem(key("EF"),COSDictionary().apply { setItem(key("F"),payload) })
            }
            val names=COSDictionary().apply {
                setItem(key("Custom"),COSDictionary().apply {
                    setItem(key("Names"),COSArray().apply {
                        add(COSString("a-script"));add(script)
                        add(COSString("z-public"));add(COSString("retained"))
                    })
                })
                setItem(key("EmbeddedFiles"),COSDictionary().apply {
                    setItem(key("Names"),COSArray().apply { add(COSString("fixture.txt"));add(attachment) })
                })
            }
            doc.documentCatalog.cosObject.setItem(key("Names"),names)
            val annotation=PDAnnotation.createAnnotation(COSDictionary().apply {
                setName(key("Type"),"Annot");setName(key("Subtype"),"FreeText")
                setString(key("DA"),"/Helv 12 Tf 0 g")
            }).apply {
                rectangle=PDRectangle(20f,60f,240f,80f)
                contents="Public annotation"
                isPrinted=true
            }
            page.annotations.add(annotation)
            doc.save(source)
        }
        PDDocument.load(source).use { doc ->
            val fresh=stripPdfMetadata(doc)
            PdfActiveContentSanitizer.remove(doc,true,true)
            assertEquals(1,PdfFlattener().flattenPageAnnotations(doc,doc.getPage(0)))
            doc.save(output)
            PDDocument.load(output).use { saved ->
                verifyStrippedPdfMetadata(saved,fresh)
                PdfActiveContentSanitizer.verify(saved,true,true)
                assertTrue(saved.getPage(0).annotations.isEmpty())
            }
        }
    }

    @Test fun actualBundleBuilderProducesBothNamedEncodingWitnesses()=withOutput { dir ->
        val context=RuntimeEnvironment.getApplication()
        val input=File.createTempFile("vf-synthetic",".md",context.cacheDir)
        try {
            input.writeText("Public fixture: お誕生日おめでとう বাংলা 😀\nVAULT_TOKEN=VF_SYNTHETIC_TOKEN_47\n")
            for(encoding in listOf(BundleTokenizer.NAME,BundleTokenizer.CL100K)) {
                val output=File(dir,"bundle-$encoding.json")
                val result=runBlocking {
                    AiBundleEngine.buildSingleFileBundle(context,Uri.fromFile(input),"sample.md",output,
                        AiBundleEngine.BundleConfig(tokenBudget=4096,outputFormat="json",tokenEncoding=encoding))
                }
                assertEquals(1,result.includedFiles)
                assertEquals(encoding,result.tokenEncoding)
                assertTrue(result.totalTokens in 1..4096)
                assertFalse(output.readText().contains("VF_SYNTHETIC_TOKEN_47"))
                File(dir,"bundle-$encoding.tokens").writeText(result.totalTokens.toString())
            }
        } finally { input.delete() }
    }
}
