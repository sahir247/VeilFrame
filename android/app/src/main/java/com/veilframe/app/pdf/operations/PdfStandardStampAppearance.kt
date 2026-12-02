package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import java.io.IOException

/** Standard semantic rubber stamps without an author-provided AP. Viewer-
 * specific artwork is not encoded in the PDF; use a legible vector label,
 * never invent a custom stamp, signature, date or approval identity. */
internal object PdfStandardStampAppearance {
    private val names=mapOf(
        "Approved" to "APPROVED","Experimental" to "EXPERIMENTAL","NotApproved" to "NOT APPROVED",
        "AsIs" to "AS IS","Expired" to "EXPIRED","NotForPublicRelease" to "NOT FOR PUBLIC RELEASE",
        "ForPublicRelease" to "FOR PUBLIC RELEASE","Draft" to "DRAFT","ForComment" to "FOR COMMENT",
        "TopSecret" to "TOP SECRET","Departmental" to "DEPARTMENTAL","Confidential" to "CONFIDENTIAL",
        "Final" to "FINAL","Sold" to "SOLD")
    private fun label(annotation: PDAnnotation): String {
        val key=COSName.getPDFName("Name")
        val name=if(annotation.cosObject.containsKey(key))
            (annotation.cosObject.getDictionaryObject(key) as? COSName)?.name
            else "Draft"
        return names[name] ?: throw IOException("Unsupported custom stamp without appearance")
    }
    private fun size(annotation: PDAnnotation,text: String): Float {
        val rect=annotation.rectangle
        val font=PDType1Font.HELVETICA_BOLD
        val width=font.getStringWidth(text)/1000f
        return minOf(72f,rect.height*0.58f,rect.width*0.86f/width).also {
            if(!it.isFinite() || it<5f) throw IOException("Stamp rectangle too small for a legible label")
        }
    }
    fun validate(annotation: PDAnnotation) {
        size(annotation,label(annotation))
        if(annotation.cosObject.containsKey(COSName.getPDFName("Rotate")))
            throw IOException("Unsupported rotated stamp without appearance")
    }
    fun generate(document: PDDocument,annotation: PDAnnotation) {
        val text=label(annotation)
        val rect=annotation.rectangle
        val font=PDType1Font.HELVETICA_BOLD
        val size=size(annotation,text)
        val appearance=PDAppearanceStream(document).apply {
            resources=PDResources()
            bBox=PDRectangle(rect.width,rect.height)
        }
        PDAppearanceContentStream(appearance,true).use { cs ->
            val opacity=annotation.cosObject.getFloat(COSName.getPDFName("CA"),1f)
            if(opacity<1f) cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply {
                setStrokingAlphaConstant(opacity);setNonStrokingAlphaConstant(opacity)
            })
            val color=annotation.color
            if(color!=null && color.components.isNotEmpty()) {
                cs.setStrokingColor(color);cs.setNonStrokingColor(color)
            } else {
                cs.setStrokingColor(0f);cs.setNonStrokingColor(0f)
            }
            val border=(size*0.08f).coerceIn(0.5f,3f)
            cs.setLineWidth(border)
            cs.addRect(border,border,rect.width-2*border,rect.height-2*border);cs.stroke()
            val textWidth=font.getStringWidth(text)*size/1000f
            val baseline=(rect.height-(font.fontDescriptor.ascent+font.fontDescriptor.descent)*size/1000f)/2
            cs.beginText();cs.setFont(font,size)
            cs.newLineAtOffset((rect.width-textWidth)/2,baseline)
            cs.showText(text);cs.endText()
        }
        annotation.appearance=PDAppearanceDictionary().apply { setNormalAppearance(appearance) }
    }
}
