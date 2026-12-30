package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
class PdfChartOpacityTest {
    private fun key(name: String)=COSName.getPDFName(name)
    @Test fun variableOpacitySerializesIndependentGrayMaskAndColorShading() {
        for(radial in listOf(false,true)) {
            val bytes=PDDocument().use { doc ->
                val page=PDPage()
                doc.addPage(page)
                val ink=XlsxCachedChart.Ink(0xff0000,255,XlsxCachedChart.LinearGradient(
                    listOf(XlsxCachedChart.GradientStop(0f,0xff0000,0),
                        XlsxCachedChart.GradientStop(.5f,0x00ff00,128),
                        XlsxCachedChart.GradientStop(1f,0x0000ff,255)),0,false,radial))
                PDPageContentStream(doc,page).use { stream ->
                    PdfChartPaint(stream,doc).rect(40f,50f,160f,70f,ink,null,0)
                    stream.addRect(220f,50f,20f,20f);stream.fill()
                }
                ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            }
            PDDocument.load(bytes).use { doc ->
                val page=doc.getPage(0)
                val resources=page.resources
                assertTrue(resources.shadingNames.iterator().hasNext())
                val states=resources.extGStateNames.map { resources.getExtGState(it).cosObject }
                val mask=states.mapNotNull { it.getDictionaryObject(key("SMask")) as? COSDictionary }.single()
                assertEquals("Luminosity",mask.getNameAsString(key("S")))
                val group=mask.getDictionaryObject(key("G")) as COSStream
                val attributes=group.getDictionaryObject(key("Group")) as COSDictionary
                assertEquals("Transparency",attributes.getNameAsString(key("S")))
                assertEquals("DeviceGray",attributes.getNameAsString(key("CS")))
                val shading=(group.getDictionaryObject(key("Resources")) as COSDictionary)
                    .getDictionaryObject(key("Shading")) as COSDictionary
                val gray=shading.getDictionaryObject(shading.keySet().single()) as COSDictionary
                assertEquals("DeviceGray",gray.getNameAsString(key("ColorSpace")))
                assertEquals(if(radial) 3 else 2,gray.getInt(key("ShadingType")))
            }
        }
    }
}
