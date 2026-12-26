package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

private val WORD_TAG=COSName.getPDFName("VFWord")

/** One word, one invisible text matrix; successive fonts advance along
 * the same baseline. Mark multi-font words for exact saved-layer decoding. */
internal fun writeOcrWord(stream: PDPageContentStream,runs: List<SearchableOcrFonts.Run>,
    placement: OcrPageGeometry.Placement,fontSize: Float=placement.height*.8f) {
    if(runs.isEmpty() || runs.size>256 || runs.any { it.text.isEmpty() || !it.width.isFinite() || it.width<=0 })
        throw IOException("Invalid OCR font runs")
    val width=runs.sumOf { it.width.toDouble() }
    val stretch=(placement.width/(width*fontSize)).toFloat()
    if(!fontSize.isFinite() || fontSize<=0 || !stretch.isFinite() || stretch<=0 ||
        !placement.x.isFinite() || !placement.y.isFinite() ||
        !placement.ux.isFinite() || !placement.uy.isFinite() ||
        kotlin.math.abs(placement.ux*placement.ux+placement.uy*placement.uy-1f)>.001f)
        throw IOException("Invalid OCR word geometry")
    if(runs.size>1) stream.beginMarkedContent(WORD_TAG)
    stream.beginText()
    stream.setRenderingMode(RenderingMode.NEITHER)
    stream.setTextMatrix(Matrix(placement.ux*stretch,placement.uy*stretch,
        -placement.uy,placement.ux,placement.x,placement.y))
    for(run in runs) {
        stream.setFont(run.font,fontSize)
        stream.showText(run.text)
    }
    stream.endText()
    if(runs.size>1) stream.endMarkedContent()
}

/** Length-prefix the individual words to preserve exact Unicode, order and boundaries. */
internal fun digestOcrWords(words: Sequence<String>): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    for (word in words) {
        val bytes = word.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest()
}

/**
 * Verify the last, app-generated content stream without depending on reading-order
 * heuristics or text already on the page. Read the saved font's actual ToUnicode
 * mapping for each text code. A pre-existing visible text layer cannot satisfy this
 * check in place of the newly appended one.
 */
@Suppress("DEPRECATION")
internal fun digestSerializedOcrLayer(page: PDPage, checkpoint: () -> Unit = {}): ByteArray =
    digestOcrLayer(page,false,checkpoint)

/** Production additionally checks the emitted word is invisible and has
 * an explicit finite, nondegenerate text matrix, not merely valid Unicode. */
internal fun digestVerifiedInvisibleOcrLayer(page: PDPage,checkpoint: ()->Unit = {}): ByteArray =
    digestOcrLayer(page,true,checkpoint)

private fun digestOcrLayer(page: PDPage,strict: Boolean,checkpoint: ()->Unit): ByteArray {
    val streams = page.contentStreams
    if (!streams.hasNext()) throw IOException("Missing OCR content stream")
    var last = streams.next()
    while (streams.hasNext()) {
        checkpoint()
        last = streams.next()
    }
    val bytes = last.createInputStream().use { input ->
        val output = ByteArrayOutputStream()
        val block = ByteArray(8192)
        while (true) {
            checkpoint()
            val count = input.read(block)
            if (count < 0) break
            if (count == 0) throw IOException("OCR layer stream made no read progress")
            if (output.size().toLong() + count > 16L * 1024 * 1024) {
                throw IOException("OCR page text layer exceeds verification budget")
            }
            output.write(block, 0, count)
        }
        output.toByteArray()
    }
    val parser = PDFStreamParser(bytes)
    val operands = mutableListOf<Any>()
    var font: PDFont? = null
    var group: StringBuilder? = null
    var groupRuns=0
    var groupObjects=0
    var inText=false
    var invisible=false
    var matrix=false
    var shown=false
    fun numbers(count: Int): List<Double> {
        if(operands.size!=count) throw IOException("Invalid OCR geometry operands")
        return operands.map {
            (it as? COSNumber)?.doubleValue()?.takeIf(Double::isFinite)
                ?: throw IOException("Invalid OCR numeric operand")
        }
    }
    return digestOcrWords(sequence {
        while (true) {
            checkpoint()
            val token = parser.parseNextToken() ?: break
            if (token is Operator) {
                when (token.name) {
                    "BT" -> if(strict) {
                        if(inText || operands.isNotEmpty() || group!=null && ++groupObjects!=1)
                            throw IOException("Nested or repeated OCR text object")
                        inText=true;invisible=false;matrix=false;shown=false;font=null
                    }
                    "ET" -> if(strict) {
                        if(!inText || !shown || operands.isNotEmpty()) throw IOException("Incomplete OCR text object")
                        inText=false
                    }
                    "Tr" -> if(strict) {
                        if(!inText || numbers(1).single()!=3.0) throw IOException("OCR text is not invisible")
                        invisible=true
                    }
                    "Tm" -> if(strict) {
                        val n=numbers(6)
                        val det=n[0]*n[3]-n[1]*n[2]
                        if(!inText || !det.isFinite() || det==0.0) throw IOException("Invalid OCR text matrix")
                        matrix=true
                    }
                    "BMC" -> {
                        if(group!=null || strict && inText || operands.singleOrNull()!=WORD_TAG)
                            throw IOException("Unexpected OCR marked content")
                        group=StringBuilder()
                        groupRuns=0
                        groupObjects=0
                    }
                    "EMC" -> {
                        val word=group ?: throw IOException("Unmatched OCR word end")
                        if(operands.isNotEmpty() || strict && (inText || groupObjects!=1) || groupRuns<2 || word.isEmpty())
                            throw IOException("Invalid grouped OCR word")
                        yield(word.toString())
                        group=null
                    }
                    "BDC" -> throw IOException("Unexpected OCR marked content properties")
                    "Tf" -> {
                        if(strict && (!inText || operands.size!=2 ||
                            (operands[1] as? COSNumber)?.doubleValue()?.let { it.isFinite() && it>0 }!=true))
                            throw IOException("Invalid OCR font state")
                        val name = operands.firstOrNull() as? COSName ?: throw IOException("Invalid OCR font operator")
                        font = page.resources?.getFont(name) ?: throw IOException("Missing saved OCR font")
                    }
                    "Tj" -> {
                        if(strict && (!inText || !invisible || !matrix || shown && group==null))
                            throw IOException("OCR text lacks invisible word geometry")
                        shown=true
                        val activeFont = font ?: throw IOException("OCR text has no font")
                        val encoded = operands.singleOrNull() as? COSString ?: throw IOException("Invalid OCR text operator")
                        val input = ByteArrayInputStream(encoded.bytes)
                        val decoded = StringBuilder()
                        while (input.available() > 0) {
                            checkpoint()
                            val before = input.available()
                            val code = activeFont.readCode(input)
                            if (input.available() >= before || code < 0) throw IOException("Invalid saved OCR character code")
                            decoded.append(activeFont.toUnicode(code) ?: throw IOException("Missing Unicode mapping in OCR font"))
                            if(decoded.length>16384) throw IOException("OCR word exceeds verification budget")
                        }
                        if(strict && decoded.isEmpty()) throw IOException("Empty OCR text word")
                        val current=group
                        if(current==null) yield(decoded.toString())
                        else {
                            if(++groupRuns>256 || decoded.isEmpty() || decoded.length>16384-current.length)
                                throw IOException("Grouped OCR word exceeds verification budget")
                            current.append(decoded)
                        }
                    }
                    "TJ", "'", "\"" -> throw IOException("Unexpected OCR text operator")
                    "q","Q" -> if(strict && (inText || group!=null || operands.isNotEmpty()))
                        throw IOException("Unexpected OCR graphics-state operation")
                    "gs" -> if(strict && (inText || group!=null || operands.singleOrNull() !is COSName))
                        throw IOException("Invalid OCR graphics-state operation")
                    else -> if(strict) throw IOException("Unexpected OCR layer operator: "+token.name)
                }
                operands.clear()
            } else {
                if (operands.size >= 16) throw IOException("Invalid OCR content operands")
                operands.add(token)
            }
        }
        if (operands.isNotEmpty() || group!=null || strict && inText) throw IOException("Truncated OCR content stream")
    })
}
