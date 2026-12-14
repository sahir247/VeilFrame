package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/** Bounded PDF rich-text XHTML subset. Reject unsupported styling or content
 * rather than flattening to /Contents and losing the saved appearance. */
internal object PdfRichFreeText {
    private const val XHTML="http://www.w3.org/1999/xhtml"
    private const val XFA="http://www.xfa.org/schema/xfa-data/1.0/"
    data class Style(val font: PDFont,val size: Float,val color: List<Float>,val align: Int,
        val underline: Boolean=false,val strike: Boolean=false,
        val lineHeight: Leading?=null)
    data class Leading(val value: Float,val relative: Boolean) {
        fun points(size: Float)=if(relative) value*size else value
    }
    data class Run(val text: String,val style: Style)
    data class Line(val runs: List<Run>,val align: Int,val paragraphStyle: Style?=null,
        val softWrapped: Boolean=false)
    private fun fail(message: String): Nothing=throw IOException(message)
    private val families=listOf(
        listOf(PDType1Font.HELVETICA,PDType1Font.HELVETICA_BOLD,PDType1Font.HELVETICA_OBLIQUE,PDType1Font.HELVETICA_BOLD_OBLIQUE),
        listOf(PDType1Font.TIMES_ROMAN,PDType1Font.TIMES_BOLD,PDType1Font.TIMES_ITALIC,PDType1Font.TIMES_BOLD_ITALIC),
        listOf(PDType1Font.COURIER,PDType1Font.COURIER_BOLD,PDType1Font.COURIER_OBLIQUE,PDType1Font.COURIER_BOLD_OBLIQUE))
    // Only explicit, conventional PostScript variants of the same embedded family
    // are admitted. Never substitute a system font or manufacture bold/italic ink.
    private data class Face(val stem: String,val bold: Boolean,val italic: Boolean)
    private fun face(font: PDType0Font): Face? {
        val name=font.name.substringAfter('+').lowercase(java.util.Locale.ROOT)
        val stem=name.substringBeforeLast('-', "")
        if(stem.isBlank()) return null
        return when(name.substringAfterLast('-')) {
            "regular","roman" -> Face(stem,false,false)
            "bold" -> Face(stem,true,false)
            "italic","oblique" -> Face(stem,false,true)
            "bolditalic","boldoblique" -> Face(stem,true,true)
            else -> null
        }
    }
    private fun variant(font: PDType0Font,bold: Boolean,italic: Boolean,
        resolve: (String)->PDType0Font?): PDType0Font {
        val current=face(font) ?: fail("Unknown embedded FreeText face variant")
        if(current.bold==bold && current.italic==italic) return font
        val suffixes=when {
            bold && italic -> listOf("bolditalic","boldoblique")
            bold -> listOf("bold")
            italic -> listOf("italic","oblique")
            else -> listOf("regular","roman")
        }
        val matches=suffixes.mapNotNull { resolve(current.stem+"-"+it) }
            .filter { face(it)==Face(current.stem,bold,italic) }.distinctBy { it.cosObject }
        return matches.singleOrNull() ?: fail("Missing or ambiguous embedded FreeText face variant")
    }
    private fun style(base: Style,css: String,tag: String,resolveEmbedded: (String)->PDType0Font?): Style {
        if(css.length>4096) fail("Rich FreeText style exceeds budget")
        var embedded=base.font as? PDType0Font
        val baseFont=base.font as? PDType1Font
        var family=if(baseFont==null) -1 else families.indexOfFirst { baseFont in it }
        if(embedded==null && family<0) fail("Unsupported rich FreeText font")
        val baseVariant=if(family>=0) families[family].indexOf(baseFont) else 0
        var bold=embedded?.let(::face)?.bold ?: (baseVariant and 1!=0)
        var italic=embedded?.let(::face)?.italic ?: (baseVariant and 2!=0)
        var explicitWeight=tag in setOf("b","strong")
        var explicitStyle=tag in setOf("i","em")
        var familyCandidates: List<PDType0Font>?=null
        if(explicitWeight) bold=true
        if(explicitStyle) italic=true
        var size=base.size
        var color=base.color
        var align=base.align
        var leading=base.lineHeight
        // Decorations from an enclosing inline box propagate to its text.
        var underline=base.underline || tag=="u"
        var strike=base.strike || tag in setOf("s","strike","del")
        val seen=mutableSetOf<String>()
        // PDF rich text defines a four-component CSS2 font shorthand. Expand
        // only that bounded grammar; never silently discard a family fallback
        // or unsupported size/style. Mixed shorthand/longhand is ambiguous
        // under the deliberately duplicate-free admitted CSS subset.
        val declarations=css.split(';').filter { it.isNotBlank() }
        val expanded=declarations.flatMap { declaration ->
            val key=declaration.substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            if(key!="font") listOf(declaration) else {
                val raw=declaration.substringAfter(':',"").trim()
                val match=Regex("""(?i)(normal|italic|oblique)\s+(normal|bold|400|700)\s+([0-9]+(?:\.[0-9]+)?pt)\s+(.+)""").matchEntire(raw)
                    ?: fail("Unsupported rich FreeText font shorthand")
                val (style,weight,size,family)=match.destructured
                if(family.any { it in setOf(',', '/', ':') } || family.isBlank())
                    fail("Unsupported rich FreeText font family list")
                listOf("font-style:"+style,"font-weight:"+weight,"font-size:"+size,"font-family:"+family)
            }
        }
        // Family selection precedes weight/style regardless of CSS declaration order.
        for(declaration in expanded
            .sortedBy { when(it.substringBefore(':').trim().lowercase(java.util.Locale.ROOT)) {
                "font-family" -> 0
                "font-size" -> 1
                else -> 2
            } }) {
            val parts=declaration.split(':',limit=2)
            if(parts.size!=2) fail("Malformed rich FreeText CSS")
            val key=parts[0].trim().lowercase(java.util.Locale.ROOT)
            val value=parts[1].trim().lowercase(java.util.Locale.ROOT)
            if(!seen.add(key)) fail("Duplicate rich FreeText CSS property")
            when(key) {
                "font-family" -> {
                    val requested=value.trim('\'', '"')
                    val selected=resolveEmbedded(requested)
                    if(selected!=null) {
                        embedded=selected
                        if(!explicitWeight) bold=face(selected)?.bold ?: false
                        if(!explicitStyle) italic=face(selected)?.italic ?: false
                    } else {
                        // A conventional family stem is not a PostScript
                        // face name. Preserve inherited weight and style.
                        val stem=requested.replace(" ","")
                        val candidates=listOf("regular","roman","bold","italic","oblique","bolditalic","boldoblique")
                            .mapNotNull { resolveEmbedded(stem+"-"+it) }
                            .filter { face(it)?.stem==stem }.distinctBy { it.cosObject }
                        if(candidates.isNotEmpty()) {
                            familyCandidates=candidates
                            embedded=candidates.first()
                        } else {
                            val baseFamily=when(requested) {
                                "helvetica","sans-serif" -> 0
                                "times","times-roman","serif" -> 1
                                "courier","monospace" -> 2
                                else -> -1
                            }
                            if(baseFamily>=0) {
                                embedded=null
                                familyCandidates=null
                                family=baseFamily
                            } else if(embedded!=null) {
                                val saved=requireNotNull(embedded).name.substringAfter('+').lowercase(java.util.Locale.ROOT)
                                if(requested!=saved) fail("Embedded rich FreeText font substitution unsupported")
                            } else fail("Unsupported rich FreeText font family")
                        }
                    }
                }
                "font-size" -> {
                    if(!value.endsWith("pt")) fail("Rich FreeText size must use points")
                    size=value.dropLast(2).toFloatOrNull()?.takeIf { it.isFinite() && it in 1f..144f }
                        ?: fail("Invalid rich FreeText size")
                }
                "line-height" -> {
                    if(tag !in setOf("","body","p")) fail("Inline FreeText line-height unsupported")
                    leading=when {
                        value=="normal" -> null
                        value.endsWith("pt") -> Leading(value.dropLast(2).toFloatOrNull()
                            ?.takeIf { it.isFinite() && it in 1f..720f } ?: fail("Invalid FreeText leading"),false)
                        value.endsWith("%") -> Leading((value.dropLast(1).toFloatOrNull()
                            ?.takeIf { it.isFinite() && it in 1f..500f } ?: fail("Invalid FreeText leading"))*size/100f,false)
                        else -> Leading(value.toFloatOrNull()?.takeIf { it.isFinite() && it in .1f..5f }
                            ?: fail("Invalid FreeText leading"),true)
                    }
                }
                "font-weight" -> {
                    explicitWeight=true
                    bold=when(value) { "bold","700" -> true;"normal","400" -> false;else -> fail("Unsupported weight") }
                }
                "font-style" -> {
                    explicitStyle=true
                    italic=when(value) { "italic","oblique" -> true;"normal" -> false;else -> fail("Unsupported style") }
                }
                "color" -> {
                    val cmykMatch=Regex("""(?:device-)?cmyk\(\s*([0-9]*\.?[0-9]+)\s*,\s*([0-9]*\.?[0-9]+)\s*,\s*([0-9]*\.?[0-9]+)\s*,\s*([0-9]*\.?[0-9]+)\s*\)""")
                        .matchEntire(value)
                    color=if(value.matches(Regex("#[0-9a-f]{6}")))
                        (0..2).map { value.substring(1+2*it,3+2*it).toInt(16)/255f }
                    else if(cmykMatch!=null) {
                        cmykMatch.groupValues.drop(1).map {
                            val component=it.toFloatOrNull()?.takeIf { v -> v.isFinite() && v in 0f..1f }
                                ?: fail("Invalid FreeText CMYK color component")
                            component
                        }
                    } else {
                        val rgb=Regex("""rgb\(\s*([0-9]{1,3})\s*,\s*([0-9]{1,3})\s*,\s*([0-9]{1,3})\s*\)""")
                            .matchEntire(value) ?: fail("Unsupported rich FreeText color")
                        rgb.groupValues.drop(1).map {
                            val component=it.toInt()
                            if(component !in 0..255) fail("Invalid FreeText color component")
                            component/255f
                        }
                    }
                }
                "text-decoration" -> {
                    val decorations=value.split(Regex("\\s+"))
                    if(decorations.distinct().size!=decorations.size ||
                        decorations.any { it !in setOf("none","underline","line-through") } ||
                        "none" in decorations && decorations.size!=1) fail("Unsupported rich FreeText decoration")
                    underline=underline || "underline" in decorations
                    strike=strike || "line-through" in decorations
                }
                "text-align" -> align=when(value) { "left" -> 0;"center" -> 1;"right" -> 2;"justify" -> 3;else -> fail("Unsupported alignment") }
                else -> fail("Unsupported rich FreeText CSS property: "+key)
            }
        }
        val selected=familyCandidates?.let { candidates ->
            candidates.filter { face(it)?.let { f->f.bold==bold && f.italic==italic }==true }.singleOrNull()
                ?: fail("Missing or ambiguous embedded FreeText family face")
        } ?: embedded?.let { if(explicitWeight || explicitStyle) variant(it,bold,italic,resolveEmbedded) else it }
            ?: families[family][(if(bold) 1 else 0)+(if(italic) 2 else 0)]
        return Style(selected,size,color,align,underline,strike,leading)
    }
    internal fun width(run: Run): Float=try {
        val font=run.style.font
        val encoded=font.encode(run.text)
        if(font is PDType0Font) {
            val input=ByteArrayInputStream(encoded)
            val decoded=StringBuilder()
            while(input.available()>0) {
                val before=input.available()
                val code=font.readCode(input)
                if(input.available()>=before || !font.hasGlyph(code)) fail("Missing embedded FreeText glyph")
                decoded.append(font.toUnicode(code) ?: fail("Missing FreeText Unicode mapping"))
            }
            if(decoded.toString()!=run.text) fail("Embedded FreeText glyph mapping changed")
        }
        (font.getStringWidth(run.text)*run.style.size/1000f).also {
            if(!it.isFinite() || it<0f || run.text.isNotEmpty() && it==0f) fail("Invalid FreeText glyph width")
        }
    } catch(e: IllegalArgumentException) { throw IOException("Unsupported FreeText glyph",e) }

    /** Use the platform Unicode line breaker for East Asian text, where
     * word separators are not necessarily spaces. Keep UTF-16 codepoint
     * boundaries intact; do not manufacture emergency breaks. */
    internal fun eastAsianBreaks(text: String): List<Int> {
        val iterator=java.text.BreakIterator.getLineInstance(java.util.Locale.JAPANESE)
        iterator.setText(text)
        return buildList {
            var end=iterator.next()
            while(end!=java.text.BreakIterator.DONE) {
                if(end>0 && (end==text.length || !Character.isLowSurrogate(text[end]))) add(end)
                end=iterator.next()
            }
        }
    }

    /** Expand single ordinary inter-word spaces on soft-wrapped lines only. */
    internal fun justificationExtra(line: Line,naturalWidth: Float,available: Float): Float {
        if(line.align!=3 || !line.softWrapped) return 0f
        val text=line.runs.joinToString("") { it.text }
        if(text.startsWith(' ') || text.endsWith(' ') || "  " in text ||
            text.any { it.isWhitespace() && it!=' ' })
            fail("Unsupported justified FreeText whitespace")
        val spaces=text.count { it==' ' }
        if(spaces==0) return 0f
        val extra=(available-naturalWidth).coerceAtLeast(0f)/spaces
        if(!extra.isFinite() || extra>144f) fail("FreeText justification exceeds spacing budget")
        return extra
    }

    /** Greedy wrapping across styled run boundaries. Keep indivisible
     * words intact, retain all non-break characters and never shrink glyphs. */
    fun wrap(lines: List<Line>,maxWidth: Float): List<Line> {
        if(!maxWidth.isFinite() || maxWidth<=0f) fail("Invalid FreeText layout width")
        val result=mutableListOf<Line>()
        for(line in lines) {
            val text=line.runs.joinToString("") { it.text }
            if(text.isEmpty()) { result.add(line);continue }
            // Collect ranges from source runs without merging adjacent styles.
            var start=0
            val ranges=line.runs.map { r ->
                val from=start;start+=r.text.length;Triple(from,start,r)
            }
            fun slice(from: Int,to: Int): List<Run> = ranges.mapNotNull { (lo,hi,r) ->
                val left=maxOf(lo,from);val right=minOf(hi,to)
                if(left>=right) null else Run(r.text.substring(left-lo,right-lo),r.style)
            }
            // showText uses additive glyph widths, without shaping. Iterate
            // Unicode code points rather than splitting surrogate pairs.
            val prefix=DoubleArray(text.length+1)
            for((lo,hi,r) in ranges) {
                var i=lo
                while(i<hi) {
                    val end=i+Character.charCount(text.codePointAt(i))
                    if(end>hi) fail("FreeText run splits a Unicode character")
                    for(j in i+1 until end) prefix[j]=prefix[i]
                    prefix[end]=prefix[i]+width(Run(text.substring(i,end),r.style))
                    i=end
                }
            }
            // For East Asian text admit Unicode line-break opportunities
            // without requiring ASCII spaces; preserve all source characters.
            // The plain embedded-font path already rejects complex shaping.
            if(text.codePoints().anyMatch { cp ->
                    Character.UnicodeScript.of(cp) in setOf(Character.UnicodeScript.HAN,
                        Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA,Character.UnicodeScript.HANGUL)
                }) {
                if(line.align==3) fail("East Asian justification requires script-aware spacing")
                val breaks=eastAsianBreaks(text)
                var from=0
                var next=0
                while(from<text.length) {
                    if(result.size>=512) fail("FreeText wrapped line budget exceeded")
                    var fit=from
                    while(next<breaks.size && prefix[breaks[next]]-prefix[from]<=maxWidth) {
                        fit=breaks[next++]
                    }
                    if(fit<=from) throw PdfTextFitException("FreeText word exceeds visible box")
                    result.add(Line(slice(from,fit),line.align,line.paragraphStyle))
                    from=fit
                }
                continue
            }
            // Keep all spaces except an ordinary space used as a soft line
            // break. Nonbreaking spaces remain part of the word.
            var from=0
            while(from<text.length) {
                if(result.size>=512) fail("FreeText wrapped line budget exceeded")
                var fit=from
                var end=from
                while(end<text.length) {
                    val next=text.indexOf(' ',end).let { if(it<0) text.length else it }
                    val candidate=if(next==end) end+1 else next
                    if(prefix[candidate]-prefix[from]>maxWidth) break
                    fit=candidate
                    end=if(candidate<text.length && text[candidate]==' ') candidate+1 else candidate
                }
                if(fit==from) throw PdfTextFitException("FreeText word exceeds visible box")
                result.add(Line(slice(from,fit),line.align,line.paragraphStyle,softWrapped=fit<text.length))
                from=if(fit<text.length && text[fit]==' ') fit+1 else fit
            }
        }
        if(result.size>512) fail("FreeText line budget exceeded")
        return result
    }

    fun parse(xml: String,defaultCss: String?,base: Style,contents: String,
        resolveEmbedded: (String)->PDType0Font?={ null }): List<Line> {
        if(xml.length !in 1..65536 || xml.contains("<!DOCTYPE",ignoreCase=true) || xml.contains("<!ENTITY",ignoreCase=true))
            fail("Invalid rich FreeText XML")
        val root=try {
            val factory=DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware=true
                isValidating=false
                for((key,value) in listOf("http://apache.org/xml/features/disallow-doctype-decl" to true,
                    "http://xml.org/sax/features/external-general-entities" to false,
                    "http://xml.org/sax/features/external-parameter-entities" to false)) {
                    try { setFeature(key,value) } catch (_: javax.xml.parsers.ParserConfigurationException) {}
                }
            }
            factory.newDocumentBuilder().apply {
                setEntityResolver { _,_ -> throw org.xml.sax.SAXException("External entities forbidden") }
            }.parse(InputSource(StringReader(xml))).documentElement
        } catch(e: Exception) { throw IOException("Invalid rich FreeText XML",e) }
        var nodes=0
        fun children(n: Node)=buildList<Node> {
            var child=n.firstChild
            while(child!=null) {
                if(++nodes>4096) fail("Rich FreeText node budget exceeded")
                add(child);child=child.nextSibling
            }
        }
        fun styled(e: Element,s: Style): Style {
            if(e.namespaceURI!=XHTML) fail("Unsupported rich FreeText namespace")
            for(i in 0 until e.attributes.length) {
                val a=e.attributes.item(i)
                if(a.namespaceURI=="http://www.w3.org/2000/xmlns/") continue
                // XFA root producer metadata is descriptive, not an instruction
                // to execute XFA forms or relax the admitted CSS/markup subset.
                if(e===root && a.namespaceURI==XFA) {
                    when(a.localName) {
                        "spec" -> if(!a.nodeValue.matches(Regex("[23](\\.[0-9]{1,4}){1,3}")))
                            fail("Unsupported rich text spec version")
                        "APIVersion" -> if(a.nodeValue.length !in 1..128 ||
                            a.nodeValue.any { it.isISOControl() }) fail("Invalid rich text producer version")
                        else -> fail("Unsupported rich FreeText producer attribute")
                    }
                    continue
                }
                if(a.namespaceURI!=null || a.nodeName!="style") fail("Unsupported rich FreeText attribute")
            }
            return style(s,e.getAttribute("style"),e.localName,resolveEmbedded)
        }
        if(root.localName!="body") fail("Rich FreeText requires XHTML body")
        val rootStyle=styled(root,style(base,defaultCss.orEmpty(),"",resolveEmbedded))
        val lines=mutableListOf<Line>()
        for(child in children(root)) {
            if(child.nodeType==Node.TEXT_NODE && child.nodeValue.isBlank()) continue
            val p=child as? Element ?: fail("Unsupported rich FreeText body content")
            if(p.localName!="p") fail("Unsupported rich FreeText block")
            val ps=styled(p,rootStyle)
            var runs=mutableListOf<Run>()
            fun finish() {
                if(lines.size>=512) fail("Rich FreeText line budget exceeded")
                lines.add(Line(runs.toList(),ps.align,ps));runs=mutableListOf()
            }
            fun visit(n: Node,s: Style,depth: Int) {
                if(depth>24) fail("Rich FreeText nesting budget exceeded")
                if(n.nodeType==Node.TEXT_NODE || n.nodeType==Node.CDATA_SECTION_NODE) {
                    val text=n.nodeValue
                    if(text.any { it.isISOControl() }) fail("Unsupported rich FreeText control character")
                    if(text.isNotEmpty()) runs.add(Run(text,s))
                    return
                }
                val e=n as? Element ?: fail("Unsupported rich FreeText node")
                if(e.localName !in setOf("span","b","strong","i","em","u","s","strike","del","br")) fail("Unsupported rich FreeText inline tag")
                val next=styled(e,s)
                if(next.align!=ps.align) fail("Inline rich FreeText alignment unsupported")
                if(e.localName=="br") {
                    if(e.hasChildNodes() || next!=s) fail("Unsupported styled line break")
                    finish()
                } else for(c in children(e)) visit(c,next,depth+1)
            }
            for(n in children(p)) visit(n,ps,0)
            finish()
        }
        if(lines.isEmpty() || lines.joinToString("\n") { l -> l.runs.joinToString("") { it.text } }!=contents)
            fail("Rich FreeText content disagrees with plain Contents")
        return lines
    }
}
