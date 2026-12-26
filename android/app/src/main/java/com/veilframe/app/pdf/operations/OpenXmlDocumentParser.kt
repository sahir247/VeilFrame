package com.veilframe.app.pdf.operations

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipEntry
import org.xml.sax.InputSource
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * High-performance, offline OpenXML (.docx and .xlsx) parser.
 * Operates purely on standard Java ZIP streams and standard DOM XML parsing,
 * bypassing Apache POI/AWT for the supported fallback document subset.
 * Explicit XML admission bounds are not a guarantee of heap usage or full Office fidelity.
 */
object OpenXmlDocumentParser {

    // -------------------------------------------------------------------------
    // DOCX Models & Parsing
    // -------------------------------------------------------------------------

    data class DocxRun(
        val text: String,
        val isBold: Boolean = false,
        val isItalic: Boolean = false,
        val fontSizePt: Float = 11f,
        val colorHex: String? = null,
        val isUnderline: Boolean = false,
    )

    data class DocxParagraph(
        val runs: List<DocxRun>,
        val isHeading: Boolean = false,
        val headingLevel: Int = 0, // 1: Title/H1, 2: H2, 3: H3
        val alignment: String = "left", // left, center, right, both
        val spaceBeforePt: Float = 4f,
        val spaceAfterPt: Float = 6f,
        val isBullet: Boolean = false,
        val leftIndentPt: Float = 0f,
        val hangingIndentPt: Float = 0f,
        val listLevel: Int = 0,
    ) {
        val fullText: String
            get() = runs.joinToString("") { it.text }
    }

    data class DocxTableCell(
        val text: String,
        val gridSpan: Int = 1,
        val vMerge: String? = null,
        val widthDxa: Int? = null,
        val fillHex: String? = null,
        val textColorHex: String? = null,
        val isBold: Boolean = false,
    )

    data class DocxTable(
        val rows: List<List<String>>,
        val gridColWidthsDxa: List<Int> = emptyList(),
        val cellGrid: List<List<DocxTableCell>> = emptyList(),
        val borderColorHex: String? = null,
        val borderWidthPt: Float? = null,
    )

    sealed class DocxNode {
        data class ParagraphNode(val paragraph: DocxParagraph) : DocxNode()
        data class TableNode(val table: DocxTable) : DocxNode()
    }

    data class DocxDocument(
        val nodes: List<DocxNode>,
        val pageWidthPt: Float? = null,
        val pageHeightPt: Float? = null,
        val marginLeftPt: Float? = null,
        val marginRightPt: Float? = null,
        val marginTopPt: Float? = null,
        val marginBottomPt: Float? = null,
        val defaultTableCellSpaceAfterPt: Float = 0f,
        val defaultLineSpacingMult: Float = 1.25f,
    ) {
        val paragraphs: List<DocxParagraph>
            get() = nodes.filterIsInstance<DocxNode.ParagraphNode>().map { it.paragraph }

        val tables: List<DocxTable>
            get() = nodes.filterIsInstance<DocxNode.TableNode>().map { it.table }
    }

    private const val MAX_XML_PART_BYTES = 16L * 1024 * 1024
    private const val MAX_XML_WORKBOOK_BYTES = 64L * 1024 * 1024

    /**
     * Measure actual inflated bytes, not just ZIP metadata. The fallback uses DOM,
     * so its memory admission must happen before constructing the node tree.
     * OpenXML XML parts use Unicode encodings; decode explicitly so the DTD guard
     * cannot be bypassed by a different encoding or unsupported Android XML feature.
     */
    internal class XmlReadBudget(private val totalLimit: Long = MAX_XML_WORKBOOK_BYTES,
                                 private val partLimit: Long = MAX_XML_PART_BYTES) {
        private var consumed = 0L
        fun read(stream: InputStream, reportedSize: Long = -1): String {
            val allowed = minOf(totalLimit - consumed, partLimit)
            if (allowed <= 0 || reportedSize > allowed) throw IOException("OpenXML XML admission limit exceeded")
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                if (count == 0) throw IOException("OpenXML XML stream made no progress")
                if (out.size().toLong() + count > allowed) throw IOException("OpenXML XML admission limit exceeded")
                out.write(buffer, 0, count)
            }
            val bytes = out.toByteArray()
            consumed += bytes.size
            fun b(i: Int) = bytes.getOrNull(i)?.toInt()?.and(255) ?: -1
            val (charset, offset) = when {
                b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF -> Charsets.UTF_8 to 3
                b(0) == 0xFE && b(1) == 0xFF -> Charsets.UTF_16BE to 2
                b(0) == 0xFF && b(1) == 0xFE -> Charsets.UTF_16LE to 2
                b(0) == 0 && b(1) == 0x3C -> Charsets.UTF_16BE to 0
                b(0) == 0x3C && b(1) == 0 -> Charsets.UTF_16LE to 0
                else -> Charsets.UTF_8 to 0
            }
            val xml = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
            // DTDs are unnecessary in OpenXML; refuse instead of expanding entities.
            if (xml.contains("<!DOCTYPE") || xml.indexOf('\u0000') >= 0) {
                throw IOException("OpenXML DTD or invalid XML character is not supported")
            }
            return xml
        }
        fun read(zip: ZipFile, entry: ZipEntry): String =
            zip.getInputStream(entry).use { read(it, entry.size) }
    }

    private fun parseXml(xml: String): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            for ((feature, value) in listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false
            )) {
                try { setFeature(feature, value) } catch (_: javax.xml.parsers.ParserConfigurationException) {}
            }
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw org.xml.sax.SAXException("External OpenXML entities are forbidden") }
        return builder.parse(InputSource(StringReader(xml)))
    }

    private fun Node.localName(): String = nodeName.substringAfterLast(':')

    private fun Node.childElements(name: String): List<Element> = buildList {
        var child = firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE && child.localName() == name) add(child as Element)
            child = child.nextSibling
        }
    }

    private fun Element.localAttribute(name: String): String {
        val matches = (0 until attributes.length).map { attributes.item(it) }
            .filter { it.localName() == name && !it.nodeName.startsWith("xmlns") }
        require(matches.size <= 1) { "Ambiguous OpenXML attribute: $name" }
        return matches.singleOrNull()?.nodeValue.orEmpty()
    }

    // Only direct display text and rich-text runs are visible cell text.
    // Phonetic guides (rPh) and extension metadata must not enter cell values.
    private fun spreadsheetRichText(element: Element): String = buildString {
        var child = element.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                when (child.localName()) {
                    "t" -> append(child.textContent.orEmpty())
                    "r" -> child.childElements("t").forEach { append(it.textContent.orEmpty()) }
                }
            }
            child = child.nextSibling
        }
    }

    private fun parseXlsxColorValue(
        element: Element?,
        theme: Map<String, Int>,
        indexedPalette: List<Int>?,
    ): Int? {
        if (element == null) return null
        val sources = listOf("rgb", "theme", "indexed").filter { element.hasAttribute(it) }
        require(sources.size <= 1) { "Ambiguous cell color source" }
        val tint = if (element.hasAttribute("tint")) {
            val parsed = element.getAttribute("tint").toDoubleOrNull()
            require(parsed != null && parsed.isFinite() && parsed in -1.0..1.0) { "Invalid cell tint" }
            parsed
        } else 0.0
        val base = when (sources.singleOrNull()) {
            "rgb" -> XlsxColors.parseArgb(element.getAttribute("rgb"))
            "theme" -> {
                val index = element.getAttribute("theme").toIntOrNull()
                require(index != null && index in XlsxColors.themeSlots.indices) { "Invalid theme color index" }
                theme[XlsxColors.themeSlots[index]]
            }
            "indexed" -> {
                val index = element.getAttribute("indexed").toIntOrNull()
                    ?: throw IOException("Invalid indexed color")
                XlsxColors.indexed(index, indexedPalette)
            }
            else -> null
        }
        return base?.let { XlsxColors.tint(it, tint) }
    }

    private fun parseSpreadsheetRunFlag(element: Element?): Boolean? = when (element?.getAttribute("val")) {
        null -> null
        "0", "false" -> false
        "", "1", "true" -> true
        else -> null
    }

    /** Returns `(plainText, optionalRichRuns)` — `richRuns` is non-null only when inline `<rPr>` styling exists. */
    private fun spreadsheetRichTextWithRuns(
        element: Element,
        theme: Map<String, Int>,
        indexedPalette: List<Int>?,
    ): Pair<String, List<XlsxRichRun>?> {
        val sb = StringBuilder()
        val runs = mutableListOf<XlsxRichRun>()
        var hasStyledRun = false
        var child = element.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                when (child.localName()) {
                    "t" -> {
                        val txt = child.textContent.orEmpty()
                        sb.append(txt)
                        if (txt.isNotEmpty()) runs.add(XlsxRichRun(txt))
                    }
                    "r" -> {
                        val rPr = child.childElements("rPr").singleOrNull()
                        val txt = buildString { child.childElements("t").forEach { append(it.textContent.orEmpty()) } }
                        sb.append(txt)
                        if (txt.isNotEmpty()) {
                            if (rPr != null) {
                                hasStyledRun = true
                                val uVal = rPr.childElements("u").singleOrNull()?.let { u ->
                                    val attr = u.getAttribute("val")
                                    attr.isEmpty() || !attr.equals("none", ignoreCase = true)
                                } ?: false
                                val strikeVal = parseSpreadsheetRunFlag(rPr.childElements("strike").singleOrNull()) == true
                                val sizePt = rPr.childElements("sz").singleOrNull()?.getAttribute("val")?.toFloatOrNull()
                                    ?.takeIf { it.isFinite() && it in 1f..144f }
                                val face = (rPr.childElements("rFont").singleOrNull() ?: rPr.childElements("name").singleOrNull())
                                    ?.getAttribute("val")?.takeIf { it.isNotBlank() && it.length <= 128 }
                                val color = runCatching {
                                    parseXlsxColorValue(rPr.childElements("color").singleOrNull(), theme, indexedPalette)
                                }.getOrNull()
                                runs.add(
                                    XlsxRichRun(
                                        text = txt,
                                        bold = parseSpreadsheetRunFlag(rPr.childElements("b").singleOrNull()),
                                        italic = parseSpreadsheetRunFlag(rPr.childElements("i").singleOrNull()),
                                        fontSizePt = sizePt,
                                        textRgb = color,
                                        fontFace = face,
                                        underline = uVal,
                                        strike = strikeVal,
                                    ),
                                )
                            } else {
                                runs.add(XlsxRichRun(txt))
                            }
                        }
                    }
                }
            }
            child = child.nextSibling
        }
        return sb.toString() to (if (hasStyledRun && runs.isNotEmpty()) runs else null)
    }

    private data class DocxPageGeometry(
        val widthPt: Float? = null,
        val heightPt: Float? = null,
        val marginLeftPt: Float? = null,
        val marginRightPt: Float? = null,
        val marginTopPt: Float? = null,
        val marginBottomPt: Float? = null,
    )

    private fun parseDocxHex(raw: String): String? {
        val v = raw.trim().uppercase(Locale.ROOT)
        return if (v.matches(Regex("[0-9A-F]{6}"))) v else null
    }

    private data class DocxHeadingStyle(
        val colorHex: String? = null,
        val fontSizePt: Float? = null,
        val isBold: Boolean? = null,
        val spaceBeforePt: Float? = null,
        val spaceAfterPt: Float? = null,
    )

    private data class DocxStyleSheet(
        val headings: Map<Int, DocxHeadingStyle> = emptyMap(),
        val defaultFontSizePt: Float? = null,
        val defaultSpaceAfterPt: Float? = null,
        val defaultLineSpacingMult: Float? = null,
    )

    private fun parseDocxStyles(stylesXml: String): DocxStyleSheet {
        val explicit = mutableMapOf<Int, DocxHeadingStyle>()
        val aliases = mutableMapOf<Int, DocxHeadingStyle>()
        var defaultFontSizePt: Float? = null
        var defaultSpaceAfterPt: Float? = null
        var defaultLineSpacingMult: Float? = null
        runCatching {
            val doc = parseXml(stylesXml)
            val docDefaults = doc.documentElement.childElements("docDefaults").firstOrNull()
            defaultFontSizePt = docDefaults
                ?.childElements("rPrDefault")?.firstOrNull()
                ?.childElements("rPr")?.firstOrNull()
                ?.childElements("sz")?.firstOrNull()
                ?.localAttribute("val")?.toFloatOrNull()
                ?.let { (it / 2f).coerceIn(8f, 72f) }
            val defaultSpacing = docDefaults
                ?.childElements("pPrDefault")?.firstOrNull()
                ?.childElements("pPr")?.firstOrNull()
                ?.childElements("spacing")?.firstOrNull()
            defaultSpaceAfterPt = defaultSpacing
                ?.localAttribute("after")?.toFloatOrNull()
                ?.let { (it / 20f).coerceIn(0f, 40f) }
            val lineRule = defaultSpacing?.localAttribute("lineRule").orEmpty()
            if (lineRule.isEmpty() || lineRule.equals("auto", ignoreCase = true)) {
                defaultLineSpacingMult = defaultSpacing
                    ?.localAttribute("line")?.toFloatOrNull()
                    ?.let { (it / 240f).coerceIn(1.0f, 2.0f) }
            }

            for (style in doc.documentElement.childElements("style")) {
                val sid = style.localAttribute("styleId").lowercase(Locale.ROOT)
                val targetLevel = when (sid) {
                    "heading1", "heading 1" -> 1 to true
                    "heading2", "heading 2" -> 2 to true
                    "heading3", "heading 3" -> 3 to true
                    "title" -> 1 to false
                    "subtitle" -> 2 to false
                    else -> continue
                }
                val rPr = style.childElements("rPr").firstOrNull()
                val pPr = style.childElements("pPr").firstOrNull()
                val spacing = pPr?.childElements("spacing")?.firstOrNull()
                val boldElem = rPr?.childElements("b")?.firstOrNull()
                val bold = if (boldElem != null) {
                    val v = boldElem.localAttribute("val")
                    v.isEmpty() || v == "1" || v.equals("true", ignoreCase = true)
                } else {
                    // Word 16.0 Heading1/2/3 styles omit <w:b/> and render regular weight.
                    false
                }
                val parsed = DocxHeadingStyle(
                    colorHex = rPr?.childElements("color")?.firstOrNull()?.localAttribute("val")?.let(::parseDocxHex),
                    fontSizePt = rPr?.childElements("sz")?.firstOrNull()?.localAttribute("val")?.toFloatOrNull()
                        ?.let { (it / 2f).coerceIn(8f, 72f) },
                    isBold = bold,
                    spaceBeforePt = spacing?.localAttribute("before")?.toFloatOrNull()?.let { (it / 20f).coerceIn(0f, 40f) },
                    spaceAfterPt = spacing?.localAttribute("after")?.toFloatOrNull()?.let { (it / 20f).coerceIn(0f, 40f) },
                )
                if (targetLevel.second) {
                    explicit[targetLevel.first] = parsed
                } else {
                    aliases[targetLevel.first] = parsed
                }
            }
        }
        // Only fall back to Title/Subtitle when explicit Heading1/2 definitions are absent,
        // so Word's built-in Subtitle (#595959) never clobbers Heading2 (#2F5496).
        for ((level, style) in aliases) {
            explicit.putIfAbsent(level, style)
        }
        return DocxStyleSheet(
            headings = explicit,
            defaultFontSizePt = defaultFontSizePt,
            defaultSpaceAfterPt = defaultSpaceAfterPt,
            defaultLineSpacingMult = defaultLineSpacingMult,
        )
    }

    fun parseDocx(file: File): DocxDocument {
        val nodes = mutableListOf<DocxNode>()
        var geom = DocxPageGeometry()
        var styles = DocxStyleSheet()
        ZipFile(file).use { zip ->
            val budget = XmlReadBudget()
            styles = zip.getEntry("word/styles.xml")?.let {
                parseDocxStyles(budget.read(zip, it))
            } ?: DocxStyleSheet()
            val entry = zip.getEntry("word/document.xml") ?: throw java.io.IOException("Word document XML missing")
            geom = parseDocxStream(budget.read(zip, entry), nodes, styles)
        }
        return DocxDocument(
            nodes = nodes,
            pageWidthPt = geom.widthPt,
            pageHeightPt = geom.heightPt,
            marginLeftPt = geom.marginLeftPt,
            marginRightPt = geom.marginRightPt,
            marginTopPt = geom.marginTopPt,
            marginBottomPt = geom.marginBottomPt,
            defaultTableCellSpaceAfterPt = styles.defaultSpaceAfterPt ?: 0f,
            defaultLineSpacingMult = styles.defaultLineSpacingMult ?: 1.25f,
        )
    }

    private fun parseDocxStream(
        xml: String,
        outNodes: MutableList<DocxNode>,
        styles: DocxStyleSheet = DocxStyleSheet(),
    ): DocxPageGeometry {
        val doc = parseXml(xml)
        require(doc.documentElement.localName() == "document") { "Invalid Word document XML root" }
        val body = doc.documentElement.childElements("body").singleOrNull()
            ?: throw IOException("Word document body missing or ambiguous")
        var geom = DocxPageGeometry()

        var child = body.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                when (child.localName()) {
                    "p" -> {
                        val p = parseParagraph(child as Element, styles)
                        if (p != null && (p.runs.isNotEmpty() || p.spaceBeforePt > 0)) {
                            outNodes.add(DocxNode.ParagraphNode(p))
                        }
                    }
                    "tbl" -> {
                        val t = parseTable(child as Element, styles)
                        if (t != null && t.rows.isNotEmpty()) {
                            outNodes.add(DocxNode.TableNode(t))
                        }
                    }
                    "sectPr" -> {
                        val sectElem = child as Element
                        val pgSz = sectElem.childElements("pgSz").firstOrNull()
                        val wPt = pgSz?.localAttribute("w")?.toFloatOrNull()?.div(20f)?.takeIf { it in 72f..2000f }
                        val hPt = pgSz?.localAttribute("h")?.toFloatOrNull()?.div(20f)?.takeIf { it in 72f..2000f }
                        val pgMar = sectElem.childElements("pgMar").firstOrNull()
                        fun mar(name: String) = pgMar?.localAttribute(name)?.toFloatOrNull()?.div(20f)?.takeIf { it in 0f..288f }
                        geom = DocxPageGeometry(
                            widthPt = wPt,
                            heightPt = hPt,
                            marginLeftPt = mar("left"),
                            marginRightPt = mar("right"),
                            marginTopPt = mar("top"),
                            marginBottomPt = mar("bottom"),
                        )
                    }
                }
            }
            child = child.nextSibling
        }
        return geom
    }

    private fun parseParagraph(pElem: Element, styles: DocxStyleSheet = DocxStyleSheet()): DocxParagraph? {
        var isHeading = false
        var headingLevel = 0
        var alignment = "left"
        var spaceBeforePt = 0f
        var spaceAfterPt = styles.defaultSpaceAfterPt ?: 6f
        var isBullet = false
        var leftIndentPt = 0f
        var hangingIndentPt = 0f
        var listLevel = 0
        val runs = mutableListOf<DocxRun>()

        // Word hyperlinks, inserted text and content controls contain visible runs
        // in nested containers. Ignore deleted text and metadata rather than
        // dropping all nested runs or importing hidden revision text.
        fun appendVisibleRuns(element: Element, depth: Int) {
            require(depth <= 64) { "Word inline nesting limit exceeded" }
            when (element.localName()) {
                "r" -> parseRun(element, isHeading, headingLevel, styles)?.let {
                    if (it.text.isNotEmpty()) runs.add(it)
                }
                "hyperlink", "smartTag", "ins", "moveTo", "fldSimple", "customXml", "sdtContent", "sdt" -> {
                    var nested = element.firstChild
                    while (nested != null) {
                        if (nested.nodeType == Node.ELEMENT_NODE) appendVisibleRuns(nested as Element, depth + 1)
                        nested = nested.nextSibling
                    }
                }
            }
        }

        var child = pElem.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val elem = child as Element
                when (elem.localName()) {
                    "pPr" -> {
                        var pPrChild = elem.firstChild
                        while (pPrChild != null) {
                            if (pPrChild.nodeType == Node.ELEMENT_NODE) {
                                val pPrElem = pPrChild as Element
                                when (pPrElem.localName()) {
                                    "pStyle" -> {
                                        val styleVal = (pPrElem.localAttribute("val")).lowercase()
                                        if (styleVal.contains("heading 1") || styleVal.contains("heading1") || styleVal.contains("title")) {
                                            isHeading = true
                                            headingLevel = 1
                                            val st = styles.headings[1]
                                            spaceBeforePt = st?.spaceBeforePt ?: 16f
                                            spaceAfterPt = st?.spaceAfterPt ?: 8f
                                        } else if (styleVal.contains("heading 2") || styleVal.contains("heading2") || styleVal.contains("subtitle")) {
                                            isHeading = true
                                            headingLevel = 2
                                            val st = styles.headings[2]
                                            spaceBeforePt = st?.spaceBeforePt ?: 12f
                                            spaceAfterPt = st?.spaceAfterPt ?: 6f
                                        } else if (styleVal.contains("heading 3") || styleVal.contains("heading3")) {
                                            isHeading = true
                                            headingLevel = 3
                                            val st = styles.headings[3]
                                            spaceBeforePt = st?.spaceBeforePt ?: 8f
                                            spaceAfterPt = st?.spaceAfterPt ?: 4f
                                        }
                                    }
                                    "jc" -> {
                                        val jcVal = (pPrElem.localAttribute("val")).lowercase()
                                        if (jcVal in listOf("center", "right", "both")) {
                                            alignment = jcVal
                                        }
                                    }
                                    "spacing" -> {
                                        val before = pPrElem.localAttribute("before")
                                        val after = pPrElem.localAttribute("after")
                                        before.toFloatOrNull()?.let { spaceBeforePt = (it / 20f).coerceIn(0f, 40f) }
                                        after.toFloatOrNull()?.let { spaceAfterPt = (it / 20f).coerceIn(0f, 40f) }
                                    }
                                    "ind" -> {
                                        val leftAttr = pPrElem.localAttribute("left").ifEmpty { pPrElem.localAttribute("start") }
                                        leftAttr.toFloatOrNull()?.let { leftIndentPt = (it / 20f).coerceIn(0f, 216f) }
                                        pPrElem.localAttribute("hanging").toFloatOrNull()?.let { hangingIndentPt = (it / 20f).coerceIn(0f, 72f) }
                                    }
                                    "numPr" -> {
                                        isBullet = true
                                        pPrElem.childElements("ilvl").firstOrNull()
                                            ?.localAttribute("val")?.toIntOrNull()
                                            ?.let { listLevel = it.coerceIn(0, 8) }
                                    }
                                }
                            }
                            pPrChild = pPrChild.nextSibling
                        }
                    }
                    else -> appendVisibleRuns(elem, 0)
                }
            }
            child = child.nextSibling
        }

        if (runs.isEmpty()) return null
        return DocxParagraph(
            runs = runs,
            isHeading = isHeading,
            headingLevel = headingLevel,
            alignment = alignment,
            spaceBeforePt = spaceBeforePt,
            spaceAfterPt = spaceAfterPt,
            isBullet = isBullet,
            leftIndentPt = leftIndentPt,
            hangingIndentPt = hangingIndentPt,
            listLevel = listLevel,
        )
    }

    private fun parseRun(
        rElem: Element,
        parentHeading: Boolean,
        headingLevel: Int,
        styles: DocxStyleSheet = DocxStyleSheet(),
    ): DocxRun? {
        val headingStyle = if (parentHeading) styles.headings[headingLevel] else null
        var isBold = if (parentHeading) headingStyle?.isBold ?: true else false
        var isItalic = false
        var isUnderline = false
        var colorHex: String? = headingStyle?.colorHex
        var fontSizePt = headingStyle?.fontSizePt ?: styles.defaultFontSizePt ?: when (headingLevel) {
            1 -> 18f
            2 -> 15f
            3 -> 13f
            else -> 11f
        }
        val sb = StringBuilder()

        var child = rElem.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val elem = child as Element
                when (elem.localName()) {
                    "rPr" -> {
                        var rPrChild = elem.firstChild
                        while (rPrChild != null) {
                            if (rPrChild.nodeType == Node.ELEMENT_NODE) {
                                val rPrElem = rPrChild as Element
                                when (rPrElem.localName()) {
                                    "b" -> {
                                        val v = rPrElem.localAttribute("val")
                                        isBold = v.isEmpty() || v == "1" || v.equals("true", ignoreCase = true)
                                    }
                                    "i" -> {
                                        val v = rPrElem.localAttribute("val")
                                        isItalic = v.isEmpty() || v == "1" || v.equals("true", ignoreCase = true)
                                    }
                                    "u" -> {
                                        val v = rPrElem.localAttribute("val")
                                        isUnderline = v.isEmpty() || !v.equals("none", ignoreCase = true)
                                    }
                                    "color" -> {
                                        parseDocxHex(rPrElem.localAttribute("val"))?.let { colorHex = it }
                                    }
                                    "sz" -> {
                                        val v = rPrElem.localAttribute("val")
                                        v.toFloatOrNull()?.let {
                                            fontSizePt = (it / 2f).coerceIn(8f, 72f)
                                        }
                                    }
                                }
                            }
                            rPrChild = rPrChild.nextSibling
                        }
                    }
                    "t" -> {
                        sb.append(elem.textContent ?: "")
                    }
                    "br", "cr" -> sb.append("\n")
                    "tab" -> sb.append("\t")
                    "noBreakHyphen" -> sb.append('\u2011')
                    "softHyphen" -> sb.append('\u00AD')
                }
            }
            child = child.nextSibling
        }

        return DocxRun(
            text = sb.toString(),
            isBold = isBold,
            isItalic = isItalic,
            fontSizePt = fontSizePt,
            colorHex = colorHex,
            isUnderline = isUnderline,
        )
    }

    private fun parseTable(tblElem: Element, styles: DocxStyleSheet = DocxStyleSheet()): DocxTable? {
        val rows = mutableListOf<List<String>>()
        val cellGrid = mutableListOf<List<DocxTableCell>>()
        val gridColWidthsDxa = mutableListOf<Int>()
        var borderColorHex: String? = null
        var borderWidthPt: Float? = null
        var child = tblElem.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                when (child.localName()) {
                    "tblPr" -> {
                        val tblBorders = (child as Element).childElements("tblBorders").firstOrNull()
                        if (tblBorders != null) {
                            for (sideName in listOf("top", "left", "bottom", "right", "insideH", "insideV")) {
                                val side = tblBorders.childElements(sideName).firstOrNull() ?: continue
                                val styleVal = side.localAttribute("val").lowercase(Locale.ROOT)
                                if (styleVal.isNotEmpty() && styleVal != "none" && styleVal != "nil") {
                                    val rawColor = side.localAttribute("color").trim()
                                    if (borderColorHex == null) {
                                        borderColorHex = if (rawColor.equals("auto", ignoreCase = true) || rawColor.isEmpty()) {
                                            "000000"
                                        } else {
                                            parseDocxHex(rawColor)
                                        }
                                    }
                                    if (borderWidthPt == null) {
                                        side.localAttribute("sz").toFloatOrNull()?.let { sz ->
                                            if (sz > 0f) borderWidthPt = (sz / 8f).coerceIn(0.25f, 6f)
                                        }
                                    }
                                    if (borderColorHex != null && borderWidthPt != null) break
                                }
                            }
                        }
                    }
                    "tblGrid" -> {
                        var gChild = child.firstChild
                        while (gChild != null) {
                            if (gChild.nodeType == Node.ELEMENT_NODE && gChild.localName() == "gridCol") {
                                val w = (gChild as Element).localAttribute("w").toIntOrNull()
                                if (w != null && w > 0) gridColWidthsDxa.add(w)
                            }
                            gChild = gChild.nextSibling
                        }
                    }
                    "tr" -> {
                        val rowCells = mutableListOf<String>()
                        val rowMeta = mutableListOf<DocxTableCell>()
                        var trChild = child.firstChild
                        while (trChild != null) {
                            if (trChild.nodeType == Node.ELEMENT_NODE && trChild.localName() == "tc") {
                                var gridSpan = 1
                                var vMerge: String? = null
                                var widthDxa: Int? = null
                                var fillHex: String? = null
                                var cellBold = false
                                var cellColorHex: String? = null
                                val tcText = StringBuilder()
                                var tcChild = trChild.firstChild
                                while (tcChild != null) {
                                    if (tcChild.nodeType == Node.ELEMENT_NODE) {
                                        when (tcChild.localName()) {
                                            "tcPr" -> {
                                                var prChild = tcChild.firstChild
                                                while (prChild != null) {
                                                    if (prChild.nodeType == Node.ELEMENT_NODE) {
                                                        val prElem = prChild as Element
                                                        when (prElem.localName()) {
                                                            "gridSpan" -> {
                                                                prElem.localAttribute("val").toIntOrNull()
                                                                    ?.takeIf { it >= 1 }
                                                                    ?.let { gridSpan = it }
                                                            }
                                                            "vMerge" -> {
                                                                val v = prElem.localAttribute("val").lowercase()
                                                                vMerge = if (v == "restart") "restart" else "continue"
                                                            }
                                                            "tcW" -> {
                                                                val type = prElem.localAttribute("type")
                                                                if (type.isEmpty() || type.equals("dxa", ignoreCase = true)) {
                                                                    prElem.localAttribute("w").toIntOrNull()
                                                                        ?.takeIf { it > 0 }
                                                                        ?.let { widthDxa = it }
                                                                }
                                                            }
                                                            "shd" -> {
                                                                parseDocxHex(prElem.localAttribute("fill"))
                                                                    ?.takeIf { it != "FFFFFF" }
                                                                    ?.let { fillHex = it }
                                                            }
                                                        }
                                                    }
                                                    prChild = prChild.nextSibling
                                                }
                                            }
                                            "p" -> {
                                                val p = parseParagraph(tcChild as Element, styles)
                                                if (p != null) {
                                                    if (tcText.isNotEmpty()) tcText.append("\n")
                                                    tcText.append(p.fullText)
                                                    if (p.runs.any { it.isBold }) cellBold = true
                                                    if (cellColorHex == null) {
                                                        cellColorHex = p.runs.firstNotNullOfOrNull { it.colorHex }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    tcChild = tcChild.nextSibling
                                }
                                val text = tcText.toString()
                                rowCells.add(text)
                                rowMeta.add(
                                    DocxTableCell(
                                        text = text,
                                        gridSpan = gridSpan,
                                        vMerge = vMerge,
                                        widthDxa = widthDxa,
                                        fillHex = fillHex,
                                        textColorHex = cellColorHex,
                                        isBold = cellBold,
                                    )
                                )
                            }
                            trChild = trChild.nextSibling
                        }
                        if (rowCells.isNotEmpty()) {
                            rows.add(rowCells)
                            cellGrid.add(rowMeta)
                        }
                    }
                }
            }
            child = child.nextSibling
        }
        return if (rows.isEmpty()) null else DocxTable(rows, gridColWidthsDxa, cellGrid, borderColorHex, borderWidthPt)
    }

    // -------------------------------------------------------------------------
    // XLSX Models & Parsing
    // -------------------------------------------------------------------------

    data class CellRangeAddress(
        val firstRow: Int,
        val lastRow: Int,
        val firstCol: Int,
        val lastCol: Int
    ) {
        fun contains(row: Int, col: Int): Boolean {
            return row in firstRow..lastRow && col in firstCol..lastCol
        }
    }

    data class XlsxRow(
        val rowIndex: Int,
        val cells: List<String>
    )

    data class XlsxSheetData(
        val name: String,
        val rows: List<List<String>>,
        val sparseRows: List<XlsxRow> = rows.mapIndexed { idx, cells -> XlsxRow(idx + 1, cells) },
        val mergedRegions: List<CellRangeAddress> = emptyList(),
        val frozenColumns: Int = 0,
        val frozenRows: Int = 0,
        val cachedFormulaCount: Int = 0,
        val uncachedFormulaCount: Int = 0,
        val dimensions: XlsxDimensions = XlsxDimensions(),
        val styles: XlsxCellStyles = XlsxCellStyles(),
        val unsupportedConditionalRules: Int = 0,
        val charts: List<XlsxCachedChart> = emptyList(),
        val unsupportedDrawings: Int = 0,
        val printSettings: XlsxSavedPrintSettings = XlsxSavedPrintSettings(),
        val visible: Boolean = true,
        val images: List<XlsxEmbeddedImage> = emptyList(),
        val richCells: Map<Long, List<XlsxRichRun>> = emptyMap(),
    )

    const val MAX_SUPPORTED_ROW_GAP = 500

    data class XlsxWorkbookData(
        val sheets: List<XlsxSheetData>
    )

    private data class SheetPart(val name: String, val path: String, val visible: Boolean)
    private data class WorkbookRelationship(val type: String, val path: String)

    private fun relatedPartPath(source: String, target: String): String {
        val uri = java.net.URI(target)
        require(!uri.isAbsolute && uri.rawAuthority == null && uri.rawQuery == null &&
            uri.rawFragment == null && !target.contains('\\')) { "Invalid workbook relationship target" }
        val resolved = java.net.URI("/" + source).resolve(uri).normalize().path
        require(resolved.startsWith("/") && !resolved.startsWith("//") &&
            resolved.split('/').none { it == ".." || it == "." }) { "Invalid workbook part path" }
        return resolved.removePrefix("/")
    }

    private fun partRelationships(zip: ZipFile, budget: XmlReadBudget, source: String): Map<String, WorkbookRelationship>? {
        val relPath = source.substringBeforeLast('/', "") + "/_rels/" + source.substringAfterLast('/') + ".rels"
        val entry = zip.getEntry(relPath.removePrefix("/")) ?: return null
        val doc = parseXml(budget.read(zip, entry))
        require(doc.documentElement.localName() == "Relationships") { "Invalid workbook relationships root" }
        val relationships = doc.getElementsByTagName("*")
        val result = linkedMapOf<String, WorkbookRelationship>()
        for (i in 0 until relationships.length) {
            val node = relationships.item(i) as? Element ?: continue
            if (node.localName() != "Relationship") continue
            val id = node.getAttribute("Id")
            val type = node.getAttribute("Type")
            // External links are irrelevant to local worksheet rendering. If a sheet
            // references one, the absent relationship will cause a visible failure.
            if (node.getAttribute("TargetMode").equals("External", ignoreCase = true)) continue
            require(id.isNotBlank() && type.isNotBlank()) { "Malformed workbook relationship" }
            require(result.put(id, WorkbookRelationship(type, relatedPartPath(source, node.getAttribute("Target")))) == null) {
                "Duplicate workbook relationship ID"
            }
        }
        return result
    }

    private fun orderedSheetParts(zip: ZipFile, relationships: Map<String, WorkbookRelationship>?, doc: org.w3c.dom.Document): List<SheetPart> {
        require(doc.documentElement.localName() == "workbook") { "Invalid workbook XML root" }
        val nodes = doc.getElementsByTagName("*")
        val parts = mutableListOf<SheetPart>()
        val usedPaths = mutableSetOf<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.localName() != "sheet") continue
            val title = element.getAttribute("name")
            require(title.isNotBlank()) { "Workbook contains an unnamed sheet" }
            val visible = when (element.getAttribute("state")) {
                "", "visible" -> true
                "hidden", "veryHidden" -> false
                else -> throw IOException("Invalid workbook sheet visibility: $title")
            }
            val path = if (relationships != null) {
                // Namespace prefix is not fixed; the relationship attribute is identified
                // by local name. sheetId is not the relationship ID.
                val attrs = element.attributes
                val id = (0 until attrs.length).map { attrs.item(it) }
                    .firstOrNull { it.nodeName.substringAfterLast(':') == "id" }?.nodeValue
                val relationship = relationships[id] ?: throw java.io.IOException("Missing relationship for worksheet $title")
                require(relationship.type.endsWith("/worksheet")) {
                    "Unsupported non-worksheet sheet: $title"
                }
                relationship.path
            } else {
                // Compatibility only for minimally packaged workbooks used by older
                // exports/tests. Do not infer a missing, reordered or extra worksheet.
                require(element.getAttribute("sheetId").toIntOrNull() == parts.size + 1) {
                    "Workbook relationships are missing; worksheet order is ambiguous"
                }
                "xl/worksheets/sheet${parts.size + 1}.xml"
            }
            require(usedPaths.add(path)) { "Multiple workbook sheets reference $path" }
            require(zip.getEntry(path) != null) { "Missing worksheet part: $title ($path)" }
            parts.add(SheetPart(title, path, visible))
        }
        require(parts.isNotEmpty()) { "Workbook has no worksheets" }
        if (relationships == null) {
            val actual = zip.entries().asSequence().filter {
                !it.isDirectory && it.name.matches(Regex("xl/worksheets/sheet[0-9]+\\.xml"))
            }.map { it.name }.toSet()
            require(actual == usedPaths) { "Workbook relationships are missing; worksheet set is ambiguous" }
        }
        return parts
    }

    /** A malformed later sheet must fail the entire workbook, never return a prefix. */
    fun parseXlsx(file: File): XlsxWorkbookData {
        val sheets = mutableListOf<XlsxSheetData>()
        var totalGridCells = 0L
        var totalTextChars = 0L
        ZipFile(file).use { zip ->
            val budget = XmlReadBudget()
            val relationships = partRelationships(zip, budget, "xl/workbook.xml")
            val workbookEntry = zip.getEntry("xl/workbook.xml") ?: throw IOException("Workbook XML missing")
            val workbook = parseXml(budget.read(zip, workbookEntry))
            val parts = orderedSheetParts(zip, relationships, workbook)
            val properties = workbook.documentElement.childElements("workbookPr")
            require(properties.size <= 1) { "Ambiguous workbook date system" }
            val date1904 = when (properties.singleOrNull()?.getAttribute("date1904").orEmpty()) {
                "", "0", "false" -> false
                "1", "true" -> true
                else -> throw IOException("Invalid workbook date system")
            }
            val styleParts = relationships?.values?.filter { it.type.endsWith("/styles") }.orEmpty()
            require(styleParts.size <= 1) { "Ambiguous workbook styles relationship" }
            val styleEntry = styleParts.singleOrNull()?.let {
                zip.getEntry(it.path) ?: throw IOException("Missing workbook styles part")
            } ?: zip.getEntry("xl/styles.xml")
            val themeParts = relationships?.values?.filter { it.type.endsWith("/theme") }.orEmpty()
            require(themeParts.size <= 1) { "Ambiguous workbook theme relationship" }
            val themeEntry = themeParts.singleOrNull()?.let {
                zip.getEntry(it.path) ?: throw IOException("Missing workbook theme part")
            } ?: zip.getEntry("xl/theme/theme1.xml")
            val theme = themeEntry?.let { parseXlsxTheme(budget.read(zip, it)) }.orEmpty()
            val styleTable = if (styleEntry == null) ParsedXlsxStyles(
                XlsxValueFormatter(date1904, listOf(0), emptyMap()), listOf(XlsxCellStyle()), theme = theme)
                else parseXlsxStyles(budget.read(zip, styleEntry), date1904, theme)
            val sharedStrings = mutableListOf<String>()
            val sharedStringRuns = mutableListOf<List<XlsxRichRun>?>()
            val sharedParts = relationships?.values?.filter { it.type.endsWith("/sharedStrings") }.orEmpty()
            require(sharedParts.size <= 1) { "Ambiguous workbook shared strings relationship" }
            val sharedPart = sharedParts.singleOrNull()?.path
            val sstEntry = if (sharedPart != null) zip.getEntry(sharedPart)
                ?: throw java.io.IOException("Missing shared strings part")
                else zip.getEntry("xl/sharedStrings.xml")
            if (sstEntry != null) {
                parseSharedStrings(budget.read(zip, sstEntry), sharedStrings, sharedStringRuns, styleTable.theme, styleTable.indexed)
            }
            val definedNames = workbook.documentElement.childElements("definedNames").flatMap { it.childElements("definedName") }
            var totalImages = 0
            for ((sheetIndex, part) in parts.withIndex()) {
                val sheetRows = mutableListOf<List<String>>()
                val sheetSparseRows = mutableListOf<XlsxRow>()
                val sheetMergedRegions = mutableListOf<CellRangeAddress>()
                val sheetRichCells = mutableMapOf<Long, List<XlsxRichRun>>()
                val metadata = parseWorksheet(
                    budget.read(zip, requireNotNull(zip.getEntry(part.path))),
                    sharedStrings, styleTable, sheetRows, sheetSparseRows, sheetMergedRegions,
                    sharedStringRuns = sharedStringRuns, outRichCells = sheetRichCells,
                )
                val geometry = SpreadsheetGeometry.inspect(sheetRows, sheetMergedRegions)
                totalGridCells += geometry.cells
                totalTextChars += geometry.textChars
                require(totalGridCells <= SpreadsheetGeometry.MAX_WORKBOOK_CELLS &&
                    totalTextChars <= SpreadsheetGeometry.MAX_WORKBOOK_TEXT_CHARS) {
                    "Workbook exceeds aggregate worksheet layout budget"
                }
                val drawings = readWorksheetDrawings(zip, budget, part.path, metadata.drawingIds, theme)
                require(sheets.sumOf { it.charts.size } + drawings.charts.size <= 64) { "Workbook chart count exceeds budget" }
                totalImages += drawings.images.size
                require(totalImages <= MAX_XLSX_IMAGE_PLACEMENTS_WORKBOOK) { "Workbook embedded image count exceeds budget" }
                val localNames = definedNames.filter { it.getAttribute("localSheetId").toIntOrNull() == sheetIndex }
                val printAreas = localNames.filter { it.getAttribute("name") == "_xlnm.Print_Area" }
                val printTitles = localNames.filter { it.getAttribute("name") == "_xlnm.Print_Titles" }
                sheets.add(XlsxSheetData(
                    name = part.name, rows = sheetRows, sparseRows = sheetSparseRows,
                    visible = part.visible,
                    mergedRegions = sheetMergedRegions, frozenColumns = metadata.frozenCols, frozenRows = metadata.frozenRows,
                    cachedFormulaCount = metadata.cachedFormulaCount,
                    uncachedFormulaCount = metadata.uncachedFormulaCount,
                    dimensions = metadata.dimensions,
                    styles = metadata.styles, unsupportedConditionalRules = metadata.unsupportedConditionalRules,
                    charts = drawings.charts, unsupportedDrawings = drawings.unsupported,
                    printSettings = metadata.printSettings.copy(area = printAreas.singleOrNull()?.textContent,
                        titles = printTitles.singleOrNull()?.textContent, ambiguousTitles = printTitles.size > 1,
                        ambiguousArea = printAreas.size > 1),
                    images = drawings.images,
                    richCells = sheetRichCells,
                ))
            }
        }
        return XlsxWorkbookData(sheets)
    }

    private fun relationshipId(element: Element): String {
        val attrs = element.attributes
        val ids = (0 until attrs.length).map { attrs.item(it) }
            .filter { it.nodeName.substringAfterLast(':') == "id" }.map { it.nodeValue }
        require(ids.size == 1 && ids.single().isNotBlank()) { "Missing or ambiguous drawing relationship ID" }
        return ids.single()
    }

    private fun descendants(element: Element, name: String): List<Element> {
        val nodes = element.getElementsByTagName("*")
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }.filter { it.localName() == name }
    }

    private data class DrawingContents(
        val charts: List<XlsxCachedChart>,
        val images: List<XlsxEmbeddedImage>,
        val unsupported: Int,
    )

    private fun readWorksheetDrawings(
        zip: ZipFile,
        budget: XmlReadBudget,
        sheet: String,
        drawingIds: List<String>,
        theme: Map<String, Int>,
    ): DrawingContents {
        if (drawingIds.isEmpty()) return DrawingContents(emptyList(), emptyList(), 0)
        require(drawingIds.size <= 16 && drawingIds.distinct().size == drawingIds.size) { "Ambiguous worksheet drawings" }
        val sheetRels = partRelationships(zip, budget, sheet).orEmpty()
        val charts = mutableListOf<XlsxCachedChart>()
        val images = mutableListOf<XlsxEmbeddedImage>()
        var unsupported = 0
        for (id in drawingIds) {
            val rel = sheetRels[id] ?: throw IOException("Missing worksheet drawing relationship")
            require(rel.type.endsWith("/drawing")) { "Invalid worksheet drawing relationship type" }
            val entry = zip.getEntry(rel.path) ?: throw IOException("Missing worksheet drawing part")
            val drawing = parseXml(budget.read(zip, entry)).documentElement
            require(drawing.localName() == "wsDr") { "Invalid spreadsheet drawing root" }
            val drawingRels = partRelationships(zip, budget, rel.path).orEmpty()
            val refs = descendants(drawing, "chart")
            var handledPics = 0
            var child = drawing.firstChild
            while (child != null) {
                if (child.nodeType == Node.ELEMENT_NODE) {
                    val anchorEl = child as Element
                    val kind = when (anchorEl.localName()) {
                        "twoCellAnchor" -> XlsxImageAnchorKind.TWO_CELL
                        "oneCellAnchor" -> XlsxImageAnchorKind.ONE_CELL
                        "absoluteAnchor" -> XlsxImageAnchorKind.ABSOLUTE
                        else -> null
                    }
                    if (kind != null) {
                        val picEl = anchorEl.childElements("pic").singleOrNull()
                        if (picEl != null) {
                            val parsed = parseEmbeddedImage(anchorEl, picEl, kind, drawingRels, zip)
                            if (parsed != null) {
                                require(images.size < MAX_XLSX_IMAGES_PER_SHEET) { "Worksheet image count exceeds budget" }
                                images.add(parsed)
                                handledPics++
                            }
                        }
                    }
                }
                child = child.nextSibling
            }
            val totalPics = descendants(drawing, "pic").size
            unsupported += (totalPics - handledPics).coerceAtLeast(0) +
                descendants(drawing, "sp").size +
                descendants(drawing, "cxnSp").size +
                descendants(drawing, "grpSp").size +
                (descendants(drawing, "graphicFrame").size.coerceAtLeast(refs.size) - refs.size)
            require(refs.size + charts.size <= 32) { "Worksheet chart count exceeds budget" }
            for (ref in refs) {
                val chartRel = drawingRels[relationshipId(ref)] ?: throw IOException("Missing drawing chart relationship")
                require(chartRel.type.endsWith("/chart")) { "Invalid drawing chart relationship type" }
                val chartEntry = zip.getEntry(chartRel.path) ?: throw IOException("Missing chart part")
                val chart = parseCachedChart(parseXml(budget.read(zip, chartEntry)).documentElement, theme)
                if (chart == null) unsupported++ else {
                    val anchor = chartSourceAnchor(ref)
                    charts.add(chart.copy(sourceAnchor = anchor.description,
                        printAreaAnchorTrusted = anchor.printAreaTrusted,
                        printsWithSheet = anchor.printsWithSheet,
                        drawingOffsets = anchor.offsets))
                }
            }
        }
        return DrawingContents(charts, images, unsupported)
    }

    private fun parseEmbeddedImage(
        anchorEl: Element,
        picEl: Element,
        kind: XlsxImageAnchorKind,
        drawingRels: Map<String, WorkbookRelationship>,
        zip: ZipFile,
    ): XlsxEmbeddedImage? {
        val blipFill = picEl.childElements("blipFill").singleOrNull() ?: return null
        val blip = blipFill.childElements("blip").singleOrNull() ?: return null
        val embedId = (0 until blip.attributes.length).map { blip.attributes.item(it) }
            .firstOrNull { it.nodeName.substringAfterLast(':') == "embed" }?.nodeValue?.takeIf { it.isNotBlank() }
            ?: return null
        val rel = drawingRels[embedId] ?: return null
        if (!rel.type.endsWith("/image")) return null
        if (zip.getEntry(rel.path) == null) return null

        val client = anchorEl.childElements("clientData").singleOrNull()
        val printsWithSheet = when (client?.getAttribute("fPrintsWithSheet").orEmpty()) {
            "", "1", "true" -> true
            "0", "false" -> false
            else -> true
        }

        fun marker(name: String): Triple<Int, Long, Pair<Int, Long>>? {
            val el = anchorEl.childElements(name).singleOrNull() ?: return null
            val col = el.childElements("col").singleOrNull()?.textContent?.trim()?.toIntOrNull() ?: return null
            val row = el.childElements("row").singleOrNull()?.textContent?.trim()?.toIntOrNull() ?: return null
            if (row !in 0 until MAX_XLSX_ROWS || col !in 0 until MAX_XLSX_COLUMNS) return null
            val colOff = el.childElements("colOff").singleOrNull()?.textContent?.trim()?.toLongOrNull() ?: 0L
            val rowOff = el.childElements("rowOff").singleOrNull()?.textContent?.trim()?.toLongOrNull() ?: 0L
            if (colOff !in 0L..50_000_000L || rowOff !in 0L..50_000_000L) return null
            return Triple(col, colOff, row to rowOff)
        }

        val anchor = when (kind) {
            XlsxImageAnchorKind.TWO_CELL -> {
                val from = marker("from") ?: return null
                val to = marker("to") ?: return null
                XlsxImageAnchor(
                    kind = kind,
                    fromCol = from.first,
                    fromColOffEmu = from.second,
                    fromRow = from.third.first,
                    fromRowOffEmu = from.third.second,
                    toCol = to.first,
                    toColOffEmu = to.second,
                    toRow = to.third.first,
                    toRowOffEmu = to.third.second,
                )
            }
            XlsxImageAnchorKind.ONE_CELL -> {
                val from = marker("from") ?: return null
                val ext = anchorEl.childElements("ext").singleOrNull() ?: return null
                val cx = ext.getAttribute("cx").toLongOrNull()?.takeIf { it > 0L && it <= 100_000_000L } ?: return null
                val cy = ext.getAttribute("cy").toLongOrNull()?.takeIf { it > 0L && it <= 100_000_000L } ?: return null
                XlsxImageAnchor(
                    kind = kind,
                    fromCol = from.first,
                    fromColOffEmu = from.second,
                    fromRow = from.third.first,
                    fromRowOffEmu = from.third.second,
                    extCxEmu = cx,
                    extCyEmu = cy,
                )
            }
            XlsxImageAnchorKind.ABSOLUTE -> {
                val pos = anchorEl.childElements("pos").singleOrNull() ?: return null
                val ext = anchorEl.childElements("ext").singleOrNull() ?: return null
                val px = pos.getAttribute("x").toLongOrNull()?.takeIf { it in 0L..100_000_000L } ?: return null
                val py = pos.getAttribute("y").toLongOrNull()?.takeIf { it in 0L..100_000_000L } ?: return null
                val cx = ext.getAttribute("cx").toLongOrNull()?.takeIf { it > 0L && it <= 100_000_000L } ?: return null
                val cy = ext.getAttribute("cy").toLongOrNull()?.takeIf { it > 0L && it <= 100_000_000L } ?: return null
                XlsxImageAnchor(kind = kind, posXEmu = px, posYEmu = py, extCxEmu = cx, extCyEmu = cy)
            }
        }

        val srcRect = blipFill.childElements("srcRect").singleOrNull()
        val crop = srcRect?.let {
            fun frac(attr: String): Float =
                ((it.getAttribute(attr).toLongOrNull() ?: 0L) / 100_000f).coerceIn(0f, 0.95f)
            XlsxImageCrop(frac("l"), frac("t"), frac("r"), frac("b")).takeUnless { c -> c.isEmpty }
        }
        val xfrm = picEl.childElements("spPr").singleOrNull()?.childElements("xfrm")?.singleOrNull()
        val rotDeg = xfrm?.getAttribute("rot")?.toLongOrNull()?.let { it / 60_000f } ?: 0f
        val flipH = xfrm?.getAttribute("flipH") in setOf("1", "true")
        val flipV = xfrm?.getAttribute("flipV") in setOf("1", "true")
        val descr = picEl.childElements("nvPicPr").singleOrNull()?.childElements("cNvPr")?.singleOrNull()
            ?.getAttribute("descr")?.takeIf { it.isNotBlank() }

        return XlsxEmbeddedImage(
            mediaPath = rel.path,
            anchor = anchor,
            printsWithSheet = printsWithSheet,
            rotationDeg = rotDeg,
            flipH = flipH,
            flipV = flipV,
            crop = crop,
            description = descr,
        )
    }

    private data class ChartAnchor(val description: String?, val printAreaTrusted: Boolean,
        val printsWithSheet: Boolean = true, val offsets: XlsxCachedChart.DrawingOffsets? = null)

    private fun chartSourceAnchor(ref: Element): ChartAnchor {
        var node: Node? = ref.parentNode
        while (node is Element) {
            val anchor = node
            if (anchor.localName() in setOf("twoCellAnchor", "oneCellAnchor")) {
                val client = anchor.childElements("clientData")
                require(client.size <= 1) { "Ambiguous chart print contract" }
                val prints = when (client.singleOrNull()?.getAttribute("fPrintsWithSheet").orEmpty()) {
                    "", "1", "true" -> true
                    "0", "false" -> false
                    else -> throw IllegalArgumentException("Invalid chart fPrintsWithSheet flag")
                }
                data class Point(val label: String, val colOff: Long?, val rowOff: Long?)
                fun cell(name: String): Point? {
                    val marker = anchor.childElements(name).singleOrNull() ?: return null
                    val row = marker.childElements("row").singleOrNull()?.textContent?.toIntOrNull() ?: return null
                    val col = marker.childElements("col").singleOrNull()?.textContent?.toIntOrNull() ?: return null
                    require(row in 0 until 1_048_576 && col in 0 until 16_384) { "Invalid chart cell anchor" }
                    fun offset(key: String): Long? {
                        val parts = marker.childElements(key)
                        if (parts.size != 1) return null
                        val value = parts.single().textContent.trim().toLongOrNull() ?: return null
                        // Reject extremely large, negative or malformed offsets
                        // until the actual sheet cell's dimensions are known.
                        return value.takeIf { it in 0L..20_000_000L }
                    }
                    return Point(SpreadsheetLayoutEngine.colIndexToRef(col) + (row+1),
                        offset("colOff"), offset("rowOff"))
                }
                val first = cell("from") ?: return ChartAnchor(null,false,prints)
                val last = cell("to")
                val description = if (last == null) first.label else "${first.label}:${last.label}"
                val zero = first.colOff == 0L && first.rowOff == 0L &&
                    last?.colOff == 0L && last.rowOff == 0L
                val offsets = if (anchor.localName() == "twoCellAnchor" && last != null &&
                    first.colOff != null && first.rowOff != null &&
                    last.colOff != null && last.rowOff != null)
                    XlsxCachedChart.DrawingOffsets(first.colOff,first.rowOff,last.colOff,last.rowOff)
                    else null
                return ChartAnchor(description,offsets != null && zero,prints,offsets)
            }
            node = node.parentNode
        }
        return ChartAnchor(null, false)
    }

    /** The cached chart grammar is shared by PresentationML and SpreadsheetML.
     * Never open the chart's embedded workbook or external data connection.
     */
    internal fun readPresentationChart(input: InputStream,theme: Map<String,Int>): XlsxCachedChart {
        val xml=XmlReadBudget(totalLimit=2L*1024*1024,partLimit=2L*1024*1024).read(input)
        val root=parseXml(xml).documentElement
        return parseCachedChart(root,theme,presentation=true)
            ?: throw IOException("Unsupported or incomplete PowerPoint chart cache")
    }

    private fun parseCachedChart(root: Element, theme: Map<String, Int>,
        presentation: Boolean=false): XlsxCachedChart? {
        require(root.localName() == "chartSpace") { "Invalid spreadsheet chart root" }
        val chart = root.childElements("chart").singleOrNull() ?: return null
        val plot = chart.childElements("plotArea").singleOrNull() ?: return null
        val chartFill = runCatching {
            SharedChartInk.fill(root.childElements("spPr").singleOrNull(), theme, allowVariableOpacity = true)
        }.getOrNull()
        val plotFill = runCatching {
            SharedChartInk.fill(plot.childElements("spPr").singleOrNull(), theme, allowVariableOpacity = true)
        }.getOrNull()
        val legendNodes = chart.childElements("legend")
        if (legendNodes.size > 1) return null
        val chartLegend = legendNodes.singleOrNull()?.let { leg ->
            val deleted = leg.childElements("delete").singleOrNull()?.getAttribute("val") in setOf("", "1", "true")
            if (deleted) XlsxCachedChart.Legend("none", false)
            else {
                val pos = leg.childElements("legendPos").singleOrNull()?.getAttribute("val")
                    ?.takeIf { it in setOf("b", "t", "l", "r", "tr") } ?: "r"
                val ov = leg.childElements("overlay").singleOrNull()?.getAttribute("val") in setOf("", "1", "true")
                XlsxCachedChart.Legend(pos, ov)
            }
        }
        val chartTypes = (0 until plot.childNodes.length).mapNotNull { plot.childNodes.item(it) as? Element }
            .filter { it.localName().endsWith("Chart") }
        val combo = chartTypes.size == 2 &&
            chartTypes.map { it.localName() }.toSet() == setOf("barChart", "lineChart")
        if (combo) {
            val bar = chartTypes.first { it.localName() == "barChart" }
            val line = chartTypes.first { it.localName() == "lineChart" }
            if (bar.childElements("barDir").singleOrNull()?.getAttribute("val") != "col" ||
                bar.childElements("grouping").singleOrNull()?.getAttribute("val") != "clustered" ||
                line.childElements("grouping").singleOrNull()?.getAttribute("val") !in setOf(null, "standard") ||
                bar.childElements("ser").isEmpty() || line.childElements("ser").isEmpty()) return null
            fun axes(type: Element) = type.childElements("axId").map { it.getAttribute("val") }
            val barAxes = axes(bar); val lineAxes = axes(line)
            if (listOf(barAxes,lineAxes).any { ids -> ids.size!=2 || ids.any { it.isBlank() } || ids.distinct().size!=2 }) return null
        } else if (chartTypes.size != 1) return null
        val type = chartTypes.firstOrNull() ?: return null
        val grouping = type.childElements("grouping").singleOrNull()?.getAttribute("val")
        val kind = if (combo) "combo" else when (type.localName()) {
            "barChart" -> {
                if (grouping !in setOf("clustered", "stacked", "percentStacked")) return null
                when (type.childElements("barDir").singleOrNull()?.getAttribute("val")) {
                    "col" -> "column"
                    "bar" -> "bar"
                    else -> return null
                }
            }
            "pieChart","doughnutChart" -> "pie"
            "scatterChart" -> {
                val style = type.childElements("scatterStyle").singleOrNull()?.getAttribute("val").orEmpty().ifEmpty { "marker" }
                if (style !in setOf("marker", "line", "lineMarker")) return null
                "scatter"
            }
            "lineChart" -> {
                if (type.childElements("grouping").singleOrNull()?.getAttribute("val") !in setOf(null, "standard")) return null
                "line"
            }
            else -> return null
        }
        val blankNodes = chart.childElements("dispBlanksAs")
        if (blankNodes.size > 1) return null
        val blankDisplay = when (blankNodes.singleOrNull()?.getAttribute("val")) {
            null, "gap" -> XlsxCachedChart.BlankDisplay.GAP
            "zero" -> XlsxCachedChart.BlankDisplay.ZERO
            "span" -> XlsxCachedChart.BlankDisplay.SPAN
            else -> return null
        }
        // Scatter requires explicit numeric x coordinates; do not invent an x
        // value or bridge missing pairs using categorical-line rules.
        if (kind == "scatter" && blankDisplay != XlsxCachedChart.BlankDisplay.GAP) return null
        if (blankDisplay == XlsxCachedChart.BlankDisplay.SPAN && kind !in setOf("line", "combo")) return null
        fun text(element: Element?): String? {
            if (element == null) return null
            val str = descendants(element, "t").joinToString(" ") { it.textContent }
                .ifBlank { descendants(element, "v").firstOrNull()?.textContent.orEmpty() }
            require(str.length <= 1024) { "Chart label exceeds budget" }
            return str.takeIf { it.isNotBlank() }
        }
        val titleNode = chart.childElements("title").singleOrNull()
        val titleRunPr = titleNode?.let {
            descendants(it, "rPr").firstOrNull() ?: descendants(it, "defRPr").firstOrNull()
        }
        val titleSizePt = titleRunPr?.getAttribute("sz")?.toIntOrNull()?.takeIf { it in 100..20000 }?.div(100f)
        val titleBold = titleRunPr?.let { rPr ->
            when (rPr.getAttribute("b")) {
                "1", "true" -> true
                "0", "false" -> false
                "" -> if (titleSizePt != null) false else null
                else -> null
            }
        }
        val axisTextRgb = if (presentation) (theme["tx1"] ?: theme["dk1"]) else null
        fun seriesRgb(ser: Element): Int? {
            val sp = ser.childElements("spPr").singleOrNull() ?: return null
            val solid = sp.childElements("solidFill").singleOrNull()
                ?: sp.childElements("ln").singleOrNull()?.childElements("solidFill")?.singleOrNull()
                ?: return null
            val srgb = solid.childElements("srgbClr")
            val scheme = solid.childElements("schemeClr")
            if (srgb.size + scheme.size != 1) return null
            val pigment = (srgb + scheme).single()
            // Luminosity/alpha transforms need complete DrawingML color math.
            // Do not claim the untransformed theme color is the saved result.
            if ((0 until pigment.childNodes.length).any {
                    pigment.childNodes.item(it).nodeType == Node.ELEMENT_NODE
                }) return null
            return if (srgb.isNotEmpty()) {
                srgb.single().getAttribute("val").takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }
                    ?.toInt(16)
            } else theme[scheme.single().getAttribute("val")]
        }
        fun seriesStrokeWidth(ser: Element): Float? {
            val line = ser.childElements("spPr").singleOrNull()?.childElements("ln")?.singleOrNull()
                ?: return null
            val raw = line.getAttribute("w")
            if (raw.isEmpty()) return null
            val emu = raw.toLongOrNull() ?: return null
            // DrawingML line widths are EMUs (1 pt = 12700 EMUs).
            val points = emu / 12_700f
            return points.takeIf { it.isFinite() && it in 0.25f..8f }
        }

        fun seriesMarker(ser: Element): Pair<String?, Float?>? {
            val nodes = ser.childElements("marker")
            if (nodes.isEmpty()) return null to null
            if (nodes.size != 1) return null
            val marker = nodes.single()
            if (marker.childElements("extLst").isNotEmpty()) return null
            val symbol = marker.childElements("symbol").singleOrNull()?.getAttribute("val") ?: return null
            if (symbol !in XlsxChartMarker.supportedSymbols) return null
            val rawSize = marker.childElements("size")
            if (rawSize.size > 1) return null
            val size = rawSize.singleOrNull()?.getAttribute("val")?.toIntOrNull()
            if (rawSize.isNotEmpty() && (size == null || size !in 2..72)) return null
            return symbol to size?.toFloat()
        }
        fun styled(base: XlsxCachedChart.Series,ser: Element,kind: String): XlsxCachedChart.Series? {
            try {
                val props=ser.childElements("spPr").singleOrNull()
                val marker=ser.childElements("marker").singleOrNull()?.childElements("spPr")?.singleOrNull()
                val pointFills=linkedMapOf<Int,XlsxCachedChart.Ink>()
                val pointStrokes=linkedMapOf<Int,XlsxCachedChart.Stroke>()
                val pointExplosions=linkedMapOf<Int,Int>()
                fun explosion(n: Element): Int? {
                    val values=n.childElements("explosion")
                    if(values.size>1 || (kind!="pie" && values.isNotEmpty())) return null
                    if(values.isEmpty()) return 0
                    return values.single().getAttribute("val").toIntOrNull()?.takeIf { it in 0..400 }
                }
                val seriesExplosion=explosion(ser) ?: return null
                val seen=mutableSetOf<Int>()
                val stroke=SharedChartInk.stroke(props,theme,allowGradient=presentation)
                for(point in ser.childElements("dPt")) {
                    val index=point.childElements("idx").singleOrNull()?.getAttribute("val")?.toIntOrNull() ?: return null
                    if(index !in base.values.indices || !seen.add(index) || kind !in setOf("pie","bar","column")) return null
                    val styleNodes=point.childElements("spPr")
                    if(styleNodes.size>1) return null
                    val style=styleNodes.singleOrNull()
                    val pointExplosion=explosion(point) ?: return null
                    if(point.childElements("explosion").isNotEmpty()) pointExplosions[index]=pointExplosion
                    val pointFill=SharedChartInk.fill(style,theme,allowVariableOpacity=true)
                    val pointStroke=SharedChartInk.stroke(style,theme,stroke,allowGradient=presentation)
                    if(pointFill==null && pointStroke==null && index !in pointExplosions) return null
                    pointFill?.let { pointFills[index]=it }
                    pointStroke?.let { pointStrokes[index]=it }
                }
                val fill=SharedChartInk.fill(props,theme,allowVariableOpacity=true)
                val markerFill=SharedChartInk.fill(marker,theme,allowVariableOpacity=true)
                val markerStroke=SharedChartInk.stroke(marker,theme,allowGradient=presentation)
                return base.copy(fill=fill,stroke=stroke,markerFill=markerFill,markerStroke=markerStroke,
                    pointFills=pointFills,pointStrokes=pointStrokes,
                    explosion=seriesExplosion,pointExplosions=pointExplosions)
            } catch (_: IOException) { return null }
              catch (_: IllegalArgumentException) { return null }
        }
        fun chartDisablesMarkers(element: Element): Boolean? {
            val nodes = element.childElements("marker")
            if (nodes.isEmpty()) return false
            if (nodes.size != 1) return null
            return when (nodes.single().getAttribute("val")) {
                "", "1", "true" -> false
                "0", "false" -> true
                else -> null
            }
        }

        fun cache(parent: Element?, numeric: Boolean): List<String?>? {
            if (parent == null) return null
            val names = if (numeric) setOf("numCache", "numLit") else setOf("strCache", "strLit", "numCache", "numLit")
            val nodes = parent.getElementsByTagName("*")
            val caches = (0 until nodes.length)
                .mapNotNull { nodes.item(it) as? Element }
                .filter { it.localName() in names }
            val cache = caches.singleOrNull() ?: return null
            val count = cache.childElements("ptCount").singleOrNull()?.getAttribute("val")?.toIntOrNull() ?: return null
            require(count in 1..240) { "Chart point count exceeds supported budget" }
            val points = MutableList<String?>(count) { null }
            val seen = mutableSetOf<Int>()
            for (point in cache.childElements("pt")) {
                val index = point.getAttribute("idx").toIntOrNull()
                require(index != null && index in points.indices && seen.add(index)) { "Invalid chart cache point index" }
                val value = point.childElements("v").singleOrNull()?.textContent ?: return null
                require(value.length <= 1024) { "Chart point value exceeds budget" }
                points[index] = value
            }
            return points
        }
        val seriesTypes = if (combo) chartTypes else listOf(type)
        // Secondary categorical value axes must resolve by identity, not by
        // chart order or the magnitude of their data. Legacy caches with
        // one common axis pair and no declarations retain the old behavior.
        val valueAxes=mutableListOf<XlsxCachedChart.ValueAxis>()
        val axisByType=mutableMapOf<Element,String>()
        val dateNodes=plot.childElements("dateAx")
        if(dateNodes.size>1 || dateNodes.isNotEmpty() && kind !in setOf("line","column")) return null
        val dateNode=dateNodes.singleOrNull()
        var dateSerials: List<Long>?=null
        fun ids(t: Element)=t.childElements("axId").map { it.getAttribute("val") }
        fun axisId(e: Element)=e.childElements("axId").singleOrNull()?.getAttribute("val")
        fun parseValueAxis(v: Element,positions: Set<String> = setOf("l","r")): XlsxCachedChart.ValueAxis? {
            val id=axisId(v)?.takeIf { it.matches(Regex("[0-9]{1,10}")) } ?: return null
            val pos=v.childElements("axPos").singleOrNull()?.getAttribute("val") ?: return null
            if(pos !in positions) return null
            val scaling=v.childElements("scaling").singleOrNull() ?: return null
            val logNodes=scaling.childElements("logBase")
            val minNodes=scaling.childElements("min")
            val maxNodes=scaling.childElements("max")
            if(listOf(logNodes,minNodes,maxNodes).any { it.size>1 }) return null
            val log=logNodes.singleOrNull()?.getAttribute("val")?.toDoubleOrNull()
            val min=minNodes.singleOrNull()?.getAttribute("val")?.toDoubleOrNull()
            val max=maxNodes.singleOrNull()?.getAttribute("val")?.toDoubleOrNull()
            if(logNodes.isNotEmpty() && (log==null || !log.isFinite() || log !in 2.0..1000.0) ||
                minNodes.isNotEmpty() && (min==null || !min.isFinite()) ||
                maxNodes.isNotEmpty() && (max==null || !max.isFinite()) ||
                min!=null && max!=null && min>=max || log!=null && listOfNotNull(min,max).any { it<=0.0 }) return null
            val orientation=scaling.childElements("orientation").singleOrNull()?.getAttribute("val") ?: "minMax"
            if(orientation !in setOf("minMax","maxMin")) return null
            val format=v.childElements("numFmt").singleOrNull()?.getAttribute("formatCode")?.takeIf { it.isNotBlank() }
            if(!SharedChartValueAxes.supportedFormat(format)) return null
            val majorNodes=v.childElements("majorUnit")
            if(majorNodes.size>1) return null
            val major=majorNodes.singleOrNull()?.getAttribute("val")?.toDoubleOrNull()
            if(majorNodes.isNotEmpty() && (major==null || !major.isFinite() || major<=0.0 ||
                min==null || max==null || log!=null)) return null
            val unitNodes=v.childElements("dispUnits")
            if(unitNodes.size>1) return null
            var displayLabel: String?=null
            val display=unitNodes.singleOrNull()?.let { units ->
                if(units.childElements("extLst").isNotEmpty()) return null
                val built=units.childElements("builtInUnit")
                val custom=units.childElements("custUnit")
                val lblNodes=units.childElements("dispUnitsLbl")
                if(built.size+custom.size!=1 || lblNodes.size>1) return null
                for(i in 0 until units.childNodes.length) {
                    val child=units.childNodes.item(i) as? Element ?: continue
                    if(child.localName() !in setOf("builtInUnit","custUnit","dispUnitsLbl")) return null
                }
                val (value,defaultLabel)=if(built.isNotEmpty()) when(built.single().getAttribute("val")) {
                    "hundreds" -> 1e2 to "Hundreds"
                    "thousands" -> 1e3 to "Thousands"
                    "tenThousands" -> 1e4 to "Ten Thousands"
                    "hundredThousands" -> 1e5 to "Hundred Thousands"
                    "millions" -> 1e6 to "Millions"
                    "tenMillions" -> 1e7 to "Ten Millions"
                    "hundredMillions" -> 1e8 to "Hundred Millions"
                    "billions" -> 1e9 to "Billions"
                    "trillions" -> 1e12 to "Trillions"
                    else -> return null
                } else {
                    val rawCust=custom.single().getAttribute("val")
                    val cv=rawCust.toDoubleOrNull() ?: return null
                    cv to ("x " + rawCust)
                }
                if(!value.isFinite() || value<=0.0 || log!=null) return null
                lblNodes.singleOrNull()?.let { lbl ->
                    for(i in 0 until lbl.childNodes.length) {
                        val child=lbl.childNodes.item(i) as? Element ?: continue
                        if(child.localName() !in setOf("layout","tx","spPr","txPr","delete")) return null
                    }
                    val delNodes=lbl.childElements("delete")
                    val txNodes=lbl.childElements("tx")
                    if(delNodes.size>1 || txNodes.size>1) return null
                    val hidden=delNodes.singleOrNull()?.let { d ->
                        when(d.getAttribute("val")) {
                            "","1","true" -> true
                            "0","false" -> false
                            else -> return null
                        }
                    } ?: false
                    if(!hidden) {
                        val parsedLbl=if(txNodes.isEmpty()) defaultLabel else text(txNodes.single()) ?: return null
                        if(parsedLbl.length>128 || parsedLbl.any { it.isISOControl() }) return null
                        displayLabel=parsedLbl
                    }
                }
                value
            }
            fun parseGrid(tagName: String,defaultVisible: Boolean): Pair<Boolean,XlsxCachedChart.Stroke?>? {
                val nodes=v.childElements(tagName)
                if(nodes.size>1) return null
                if(nodes.isEmpty()) return defaultVisible to null
                val g=nodes.single()
                var spPr: Element?=null
                for(i in 0 until g.childNodes.length) {
                    val child=g.childNodes.item(i) as? Element ?: continue
                    if(child.localName()!="spPr" || spPr!=null) return null
                    spPr=child
                }
                if(spPr==null) return true to null
                val directFill=runCatching { SharedChartInk.fill(spPr,theme,allowVariableOpacity=true) }.getOrNull()
                if(directFill!=null && directFill.rgb==null) return false to null
                val stroke=try {
                    SharedChartInk.stroke(spPr,theme,allowGradient=presentation)
                } catch(_: Exception) { return null }
                if(stroke!=null && stroke.ink?.rgb==null && stroke.ink!=null) return false to null
                return true to stroke
            }
            val majorGrid=parseGrid("majorGridlines",true) ?: return null
            val minorGrid=parseGrid("minorGridlines",false) ?: return null
            val minorNodes=v.childElements("minorUnit")
            val marks=v.childElements("minorTickMark")
            val majorMarks=v.childElements("majorTickMark")
            if(listOf(minorNodes,marks,majorMarks).any { it.size>1 }) return null
            val minor=minorNodes.singleOrNull()?.getAttribute("val")?.toDoubleOrNull()
            val mark=marks.singleOrNull()?.getAttribute("val") ?: "none"
            val majorMark=majorMarks.singleOrNull()?.getAttribute("val") ?: "none"
            if(mark !in setOf("none","in","out","cross") || majorMark !in setOf("none","in","out","cross")) return null
            val axisSpNodes=v.childElements("spPr")
            if(axisSpNodes.size>1) return null
            val axisStroke=axisSpNodes.singleOrNull()?.let { sp ->
                try { SharedChartInk.stroke(sp,theme,allowGradient=presentation) } catch(_: Exception) { return null }
            }
            if(minorNodes.isNotEmpty() && (minor==null || !minor.isFinite() || minor<=0.0)) return null
            if(log!=null) {
                if(minor!=null || ((minorGrid.first || mark!="none") &&
                        (log !in 2.0..10.0 || log!=kotlin.math.floor(log)))) return null
            } else if(minor!=null && (major==null || min==null || max==null)) return null
            return XlsxCachedChart.ValueAxis(id,pos,min,max,orientation=="maxMin",format,log,major,display,
                minor,minorGrid.first,mark,displayLabel,majorGrid.first,majorGrid.second,minorGrid.second,
                majorMark,axisStroke)
        }
        if(combo) {
            val different=ids(seriesTypes[0]).toSet()!=ids(seriesTypes[1]).toSet()
            if(different) {
                val cat=plot.childElements("catAx")
                val value=plot.childElements("valAx")
                if(value.size!=2 || cat.size !in 1..2) return null
                fun id(e: Element)=e.childElements("axId").singleOrNull()?.getAttribute("val")
                val all=cat+value
                if(all.any { id(it)?.matches(Regex("[0-9]{1,10}"))!=true } || all.map(::id).distinct().size!=all.size) return null
                val byId=all.associateBy(::id)
                for(t in seriesTypes) {
                    val pair=ids(t).map { byId[it] ?: return null }
                    val c=pair.singleOrNull { it.localName()=="catAx" } ?: return null
                    val v=pair.singleOrNull { it.localName()=="valAx" } ?: return null
                    if(v.childElements("crossAx").singleOrNull()?.getAttribute("val")!=id(c)) return null
                    // A shared category axis may cross either value axis; a
                    // distinct one must cross its own value axis.
                    val cross=c.childElements("crossAx").singleOrNull()?.getAttribute("val")
                    if(cross !in value.map(::id) || (cat.size==2 && cross!=id(v))) return null
                    val cScale=c.childElements("scaling").singleOrNull()
                    if(cScale?.childElements("orientation")?.singleOrNull()?.getAttribute("val") !in setOf(null,"minMax")) return null
                    if(c.childElements("axPos").singleOrNull()?.getAttribute("val") !in setOf("b","t")) return null
                    axisByType[t]=requireNotNull(id(v))
                }
                if(axisByType.values.distinct().size!=2) return null
                for(v in value) valueAxes.add(parseValueAxis(v) ?: return null)
                if(valueAxes.map { it.position }.toSet()!=setOf("l","r")) return null
            }
        }
        if(valueAxes.isEmpty() && kind!="scatter") {
            val explicit=plot.childElements("valAx").filter { v ->
                val scaling=v.childElements("scaling").singleOrNull()
                listOf("logBase","min","max").any { scaling?.childElements(it)?.isNotEmpty()==true } ||
                    scaling?.childElements("orientation")?.singleOrNull()?.getAttribute("val")=="maxMin" ||
                    v.childElements("majorUnit").isNotEmpty() || v.childElements("dispUnits").isNotEmpty() ||
                    v.childElements("minorUnit").isNotEmpty() || v.childElements("minorGridlines").isNotEmpty() ||
                    v.childElements("majorGridlines").isNotEmpty() || v.childElements("spPr").isNotEmpty() ||
                    v.childElements("majorTickMark").any { it.getAttribute("val")!="none" } ||
                    v.childElements("minorTickMark").any { it.getAttribute("val")!="none" }
            }
            if(explicit.isNotEmpty()) {
                if(kind !in setOf("line","column","combo") || grouping in setOf("stacked","percentStacked") ||
                    explicit.size!=1 || plot.childElements("valAx").size!=1) return null
                val axis=parseValueAxis(explicit.single()) ?: return null
                if(axis.position!="l" || seriesTypes.any { axis.id !in ids(it) }) return null
                valueAxes.add(axis)
                seriesTypes.forEach { axisByType[it]=axis.id }
            }
        }
        val series = seriesTypes.flatMap { it.childElements("ser") }
        val seriesAxisIds=seriesTypes.flatMap { t -> t.childElements("ser").map { axisByType[t] } }
        val seriesKinds = seriesTypes.flatMap { t ->
            t.childElements("ser").map { if (t.localName() == "lineChart") "line" else "column" }
        }
        if (series.isEmpty() || series.size > 6 || (type.localName()=="pieChart" && series.size != 1)) return null
        if (kind == "scatter") {
            val style = type.childElements("scatterStyle").singleOrNull()?.getAttribute("val").orEmpty().ifEmpty { "marker" }
            val parsedScatter = mutableListOf<XlsxCachedChart.Series>()
            var longest = 0
            for ((index, ser) in series.withIndex()) {
                val xs = cache(ser.childElements("xVal").singleOrNull(), true) ?: return null
                val ys = cache(ser.childElements("yVal").singleOrNull(), true) ?: return null
                if (xs.size != ys.size) return null
                fun numeric(cached: List<String?>): List<Double?>? {
                    val values = mutableListOf<Double?>()
                    for (value in cached) {
                        val number = value?.toDoubleOrNull()
                        if (value != null && (number == null || !number.isFinite())) return null
                        values.add(number)
                    }
                    return values
                }
                val xValues = numeric(xs) ?: return null
                val yValues = numeric(ys) ?: return null
                val marker = seriesMarker(ser) ?: return null
                longest = maxOf(longest, xValues.size)
                parsedScatter.add(styled(XlsxCachedChart.Series(
                    text(ser.childElements("tx").singleOrNull()) ?: "Series " + (index + 1),
                    yValues, xValues, rgb = seriesRgb(ser), strokeWidthPt = seriesStrokeWidth(ser),
                    markerSymbol = marker.first, markerSizePt = marker.second),ser,"scatter") ?: return null)
            }
            // An all-empty cache is an unsupported drawing, not a chart that
            // can be assigned invented axes and subsequently abort the PDF.
            if (parsedScatter.none { series -> series.xValues.zip(series.values).any { (x,y) -> x != null && y != null } }) return null
            val declared=plot.childElements("valAx")
            val scatterAxes=if(declared.isEmpty()) null else {
                if(declared.size!=2 || ids(type).size!=2 || ids(type).toSet()!=declared.mapNotNull(::axisId).toSet()) return null
                val x=declared.singleOrNull { it.childElements("axPos").singleOrNull()?.getAttribute("val")=="b" } ?: return null
                val y=declared.singleOrNull { it.childElements("axPos").singleOrNull()?.getAttribute("val")=="l" } ?: return null
                if(x.childElements("crossAx").singleOrNull()?.getAttribute("val")!=axisId(y) ||
                    y.childElements("crossAx").singleOrNull()?.getAttribute("val")!=axisId(x)) return null
                XlsxCachedChart.ScatterAxes(parseValueAxis(x,setOf("b")) ?: return null,parseValueAxis(y) ?: return null)
            }
            val result=XlsxCachedChart(text(titleNode) ?: "Chart",
                "scatter", List(longest) { (it + 1).toString() }, parsedScatter, scatterStyle = style,
                blankDisplay = blankDisplay,scatterAxes=scatterAxes,chartFill=chartFill,plotFill=plotFill,legend=chartLegend,
                titleSizePt=titleSizePt,titleBold=titleBold,axisTextRgb=axisTextRgb)
            try { XlsxScatterGeometry.build(result) } catch (_: IllegalArgumentException) { return null }
            return result
        }
        var labels: List<String?>? = null
        val parsed = mutableListOf<XlsxCachedChart.Series>()
        val lineChart = if (combo) seriesTypes.first { it.localName() == "lineChart" }
            else if (kind == "line") type else null
        val lineMarkersDisabled = lineChart?.let { chartDisablesMarkers(it) ?: return null } ?: false
        for ((index, ser) in series.withIndex()) {
            val raw = cache(ser.childElements("val").singleOrNull(), true) ?: return null
            val values = raw.map { value ->
                if (value == null) null else value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            }
            if (kind == "pie" && (values.size > 12 || values.any { it != null && it < 0.0 } ||
                values.none { it != null && it > 0.0 })) return null
            val cat = ser.childElements("cat").singleOrNull()
            val categories = if(dateNode!=null) {
                val numbers=cache(cat,true)?.map { SharedChartDates.serial(it) ?: return null } ?: return null
                if(dateSerials!=null && dateSerials!=numbers) return null
                dateSerials=numbers
                numbers.map { it.toString() }
            } else if (cat == null) List(values.size) { (it + 1).toString() }
                else cache(cat, false) ?: return null
            if (categories.size != values.size || (labels != null && labels != categories)) return null
            labels = categories
            val marker = if (kind == "line" || (combo && seriesKinds[index] == "line"))
                seriesMarker(ser) ?: return null else null to null
            val markerSymbol = if (lineMarkersDisabled && marker.first == null) "none" else marker.first
            parsed.add(styled(XlsxCachedChart.Series(text(ser.childElements("tx").singleOrNull()) ?: "Series " + (index + 1),
                values, chartKind = if (combo) seriesKinds[index] else null, rgb = seriesRgb(ser),
                strokeWidthPt = seriesStrokeWidth(ser), markerSymbol = markerSymbol,
                markerSizePt = marker.second,valueAxisId=seriesAxisIds[index]),ser,
                if(combo) seriesKinds[index] else kind) ?: return null)
        }
        val holes=type.childElements("holeSize")
        if(holes.size>1) return null
        val hole=if(type.localName()=="doughnutChart") {
            val v=holes.singleOrNull()?.getAttribute("val")?.toIntOrNull() ?: if(holes.isEmpty()) 50 else return null
            if(v !in 10..90) return null
            v
        } else {
            if(holes.isNotEmpty()) return null
            0
        }
        val angles=type.childElements("firstSliceAng")
        if(angles.size>1) return null
        val angle=angles.singleOrNull()?.getAttribute("val")?.toIntOrNull() ?: if(angles.isEmpty()) 0 else return null
        if(angle !in 0..360 || (angle!=0 && kind!="pie")) return null
        val dateAxis=if(dateNode==null) null else {
            val id=axisId(dateNode) ?: return null
            val value=plot.childElements("valAx").singleOrNull() ?: return null
            val vid=axisId(value) ?: return null
            if(id==vid || ids(type).size!=2 || ids(type).toSet()!=setOf(id,vid) ||
                dateNode.childElements("axPos").singleOrNull()?.getAttribute("val")!="b" ||
                dateNode.childElements("crossAx").singleOrNull()?.getAttribute("val")!=vid ||
                value.childElements("crossAx").singleOrNull()?.getAttribute("val")!=id ||
                plot.childElements("catAx").isNotEmpty()) return null
            fun attr(n: Element,name: String)=n.childElements(name).singleOrNull()?.getAttribute("val")
            if(listOf("baseTimeUnit","majorTimeUnit","minorTimeUnit").any { dateNode.childElements(it).size>1 } ||
                attr(dateNode,"baseTimeUnit") !in setOf(null,"days","months","years") ||
                attr(dateNode,"minorTimeUnit") !in setOf(null,"days","months","years") ||
                dateNode.childElements("minorUnit").isNotEmpty()) return null
            val baseUnit=attr(dateNode,"baseTimeUnit") ?: "days"
            val majorUnit=attr(dateNode,"majorTimeUnit") ?: baseUnit
            if(majorUnit !in setOf("days","months","years")) return null
            val scaling=dateNode.childElements("scaling").singleOrNull() ?: return null
            if(scaling.childElements("logBase").isNotEmpty() ||
                listOf("min","max","orientation").any { scaling.childElements(it).size>1 }) return null
            val orientation=attr(scaling,"orientation") ?: "minMax"
            if(orientation !in setOf("minMax","maxMin")) return null
            val min=attr(scaling,"min")?.let { SharedChartDates.serial(it) ?: return null }
            val max=attr(scaling,"max")?.let { SharedChartDates.serial(it) ?: return null }
            if(dateNode.childElements("majorUnit").size>1) return null
            val major=attr(dateNode,"majorUnit")?.let { SharedChartDates.serial(it)?.takeIf { v -> v>0 } ?: return null }
            val fmt=dateNode.childElements("numFmt").singleOrNull()?.getAttribute("formatCode") ?: return null
            if(!SharedChartDates.supportedFormat(fmt)) return null
            val epochs=root.childElements("date1904")
            if(epochs.size>1) return null
            val epoch=when(epochs.singleOrNull()?.getAttribute("val")) {
                null,"0","false" -> false
                "","1","true" -> true
                else -> return null
            }
            val columns=if(kind=="column") {
                // Auto base units may aggregate observations. Require a saved
                // base unit and explicit on/between category positioning.
                if(attr(dateNode,"baseTimeUnit")==null ||
                    value.childElements("crossBetween").size!=1 ||
                    value.childElements("axPos").singleOrNull()?.getAttribute("val")!="l") return null
                val between=when(attr(value,"crossBetween")) {
                    "between" -> true
                    "midCat" -> false
                    else -> return null
                }
                fun percent(name: String,default: Int,range: IntRange): Int? {
                    val nodes=type.childElements(name)
                    if(nodes.size>1) return null
                    if(nodes.isEmpty()) return default
                    val raw=nodes.single().getAttribute("val")
                    if(raw.isEmpty()) return default
                    return raw.removeSuffix("%").toIntOrNull()?.takeIf { it in range }
                }
                val gap=percent("gapWidth",150,0..500) ?: return null
                val overlap=percent("overlap",0,-100..100) ?: return null
                if(grouping in setOf("stacked","percentStacked") && overlap!=100) return null
                if(type.childElements("serLines").isNotEmpty()) return null
                XlsxCachedChart.DateColumns(between,gap,overlap)
            } else null
            XlsxCachedChart.DateAxis(dateSerials ?: return null,epoch,min,max,orientation=="maxMin",major,fmt,majorUnit,columns,baseUnit)
        }
        val categoryBars=if(dateAxis==null && kind in setOf("bar","column","combo")) {
            val barType=seriesTypes.singleOrNull { it.localName()=="barChart" } ?: return null
            if(barType.childElements("serLines").isNotEmpty()) return null
            fun percent(name: String,default: Int,range: IntRange): Int? {
                val nodes=barType.childElements(name)
                if(nodes.size>1) return null
                if(nodes.isEmpty()) return default
                val raw=nodes.single().getAttribute("val")
                if(raw.isEmpty()) return default
                return raw.removeSuffix("%").toIntOrNull()?.takeIf { it in range }
            }
            val stacked=kind!="combo" && grouping in setOf("stacked","percentStacked")
            val gap=percent("gapWidth",150,0..500) ?: return null
            val overlap=percent("overlap",if(stacked) 100 else 0,-100..100) ?: return null
            if(stacked && overlap!=100) return null
            XlsxCachedChart.CategoryBars(gap,overlap)
        } else null
        val dateLabels=if(dateAxis==null) labels.orEmpty() else try {
            dateAxis.serials.map { SharedChartDates.label(it,dateAxis.date1904,dateAxis.format) }
        } catch (_: IllegalArgumentException) { return null }
        val result=XlsxCachedChart(text(titleNode) ?: "Chart", kind, dateLabels, parsed,
            grouping ?: "clustered", blankDisplay = blankDisplay,valueAxes=valueAxes,firstSliceAngle=angle,dateAxis=dateAxis,pieHolePercent=hole,categoryBars=categoryBars,
            chartFill=chartFill,plotFill=plotFill,legend=chartLegend,
            titleSizePt=titleSizePt,titleBold=titleBold,axisTextRgb=axisTextRgb)
        try { SharedChartDates.build(result) } catch (_: IllegalArgumentException) { return null }
        if(valueAxes.isNotEmpty()) {
            try { SharedChartValueAxes.build(result) }
            catch (_: IllegalArgumentException) { return null }
            catch (_: IOException) { return null }
        }
        return result
    }

    private data class ParsedXlsxStyles(
        val formatter: XlsxValueFormatter, val visuals: List<XlsxCellStyle>,
        val differential: List<XlsxConditionalFormatting.Delta?> = emptyList(),
        val theme: Map<String, Int> = emptyMap(),
        val indexed: List<Int>? = null,
        val rawHorizontal: List<String> = visuals.map { it.horizontal },
    )

    private fun parseXlsxTheme(xml: String): Map<String, Int> {
        val root = parseXml(xml).documentElement
        require(root.localName() == "theme") { "Invalid workbook theme root" }
        val elements = root.childElements("themeElements").singleOrNull()
            ?: throw IOException("Missing or ambiguous workbook theme elements")
        val scheme = elements.childElements("clrScheme").singleOrNull()
            ?: throw IOException("Missing or ambiguous workbook color scheme")
        val result = mutableMapOf<String, Int>()
        for (slot in XlsxColors.themeSlots) {
            val entries = scheme.childElements(slot)
            require(entries.size <= 1) { "Duplicate theme color slot" }
            val element = entries.singleOrNull() ?: continue
            val srgb = element.childElements("srgbClr")
            val system = element.childElements("sysClr")
            require(srgb.size + system.size <= 1) { "Ambiguous theme color" }
            val value = srgb.singleOrNull()?.getAttribute("val")
                ?: system.singleOrNull()?.getAttribute("lastClr")?.takeIf { it.isNotEmpty() }
                ?: continue
            result[slot] = XlsxColors.parseRgb(value)
        }
        return result
    }

    private fun parseXlsxStyles(xml: String, date1904: Boolean, theme: Map<String, Int>): ParsedXlsxStyles {
        val root = parseXml(xml).documentElement
        require(root.localName() == "styleSheet") { "Invalid workbook styles root" }
        fun collection(name: String, item: String): List<Element> {
            val groups = root.childElements(name)
            require(groups.size <= 1) { "Ambiguous style collection" }
            val entries = groups.singleOrNull()?.childElements(item).orEmpty()
            require(entries.size <= 8192) { "Workbook style count exceeds admission limit" }
            return entries
        }
        fun id(value: String): Int {
            val result = value.toIntOrNull()
            require(result != null && result in 0..65535) { "Invalid number format ID" }
            return result
        }
        val custom = mutableMapOf<Int, String>()
        for (entry in collection("numFmts", "numFmt")) {
            val key = id(entry.getAttribute("numFmtId"))
            val code = entry.getAttribute("formatCode")
            require(code.isNotEmpty() && code.length <= 256 && custom.put(key, code) == null) {
                "Invalid or duplicate number format"
            }
        }
        val palettes = root.childElements("colors").flatMap { it.childElements("indexedColors") }
        require(palettes.size <= 1) { "Ambiguous indexed color palette" }
        val indexed = palettes.singleOrNull()?.childElements("rgbColor")?.let { entries ->
            require(entries.size in 1..256) { "Invalid indexed color palette length" }
            entries.map { XlsxColors.parseArgb(it.getAttribute("rgb")) }
        }
        fun rgb(element: Element?): Int? {
            if (element == null) return null
            val sources = listOf("rgb", "theme", "indexed").filter { element.hasAttribute(it) }
            require(sources.size <= 1) { "Ambiguous cell color source" }
            val tint = if (element.hasAttribute("tint")) {
                val parsed = element.getAttribute("tint").toDoubleOrNull()
                require(parsed != null && parsed.isFinite() && parsed in -1.0..1.0) { "Invalid cell tint" }
                parsed
            } else 0.0
            val base = when (sources.singleOrNull()) {
                "rgb" -> XlsxColors.parseArgb(element.getAttribute("rgb"))
                "theme" -> {
                    val index = element.getAttribute("theme").toIntOrNull()
                    require(index != null && index in XlsxColors.themeSlots.indices) { "Invalid theme color index" }
                    theme[XlsxColors.themeSlots[index]]
                }
                "indexed" -> {
                    val index = element.getAttribute("indexed").toIntOrNull()
                        ?: throw IOException("Invalid indexed color")
                    XlsxColors.indexed(index, indexed)
                }
                else -> null // Automatic/system-dependent or absent color.
            }
            return base?.let { XlsxColors.tint(it, tint) }
        }
        fun one(parent: Element, name: String): Element? {
            val children = parent.childElements(name)
            require(children.size <= 1) { "Ambiguous cell style property: $name" }
            return children.singleOrNull()
        }
        fun flag(element: Element?): Boolean = when (element?.getAttribute("val")) {
            null, "0", "false" -> false
            "", "1", "true" -> true
            else -> throw IOException("Invalid cell font Boolean")
        }
        val fonts = collection("fonts", "font").map {
            XlsxCellStyle(bold = flag(one(it, "b")), italic = flag(one(it, "i")),
                textRgb = rgb(one(it, "color")), fontSizePt = one(it, "sz")?.getAttribute("val")?.let { raw ->
                    raw.toFloatOrNull()?.takeIf { size -> size.isFinite() && size in 1f..144f }
                        ?: throw IOException("Invalid or unsupported worksheet font size")
                }, fontFace = one(it, "name")?.getAttribute("val")?.takeIf { raw ->
                    raw.isNotBlank() && raw.length <= 128
                })
        }.ifEmpty { listOf(XlsxCellStyle()) }
        val fills = collection("fills", "fill").map {
            val pattern = one(it, "patternFill")
            if (pattern?.getAttribute("patternType") == "solid") rgb(one(pattern, "fgColor")) else null
        }.ifEmpty { listOf(null) }
        val borders = collection("borders", "border").map { border ->
            fun side(name: String): XlsxBorderLine? {
                val element = one(border, name) ?: return null
                val kind = element.getAttribute("style")
                if (kind.isEmpty() || kind == "none") return null
                require(kind in XlsxBorderLine.supported) { "Unsupported orthogonal border style" }
                return XlsxBorderLine(kind, rgb(one(element, "color")) ?: 0)
            }
            XlsxCellBorders(side("left"), side("right"), side("top"), side("bottom"))
        }.ifEmpty { listOf(XlsxCellBorders()) }
        data class Xf(val number: Int = 0, val font: Int = 0, val fill: Int = 0,
                      val align: String = "general", val border: Int = 0, val vertical: String = "top",
                      val rotation: Int = 0, val wrapText: Boolean = false)
        fun resolve(xf: Element, base: Xf): Xf {
            fun selected(attribute: String, apply: String, inherited: Int): Int =
                when (xf.getAttribute(apply)) {
                    "0", "false" -> inherited
                    "", "1", "true" -> xf.getAttribute(attribute).takeIf { it.isNotEmpty() }?.let(::id) ?: inherited
                    else -> throw IOException("Invalid style application flag")
                }
            val alignment = when (xf.getAttribute("applyAlignment")) {
                "0", "false" -> null
                "", "1", "true" -> one(xf, "alignment")
                else -> throw IOException("Invalid alignment application flag")
            }
            val align = alignment?.getAttribute("horizontal")?.takeIf { it.isNotEmpty() } ?: base.align
            val vertical = alignment?.getAttribute("vertical")?.takeIf { it.isNotEmpty() } ?: base.vertical
            val rotation = alignment?.getAttribute("textRotation")?.takeIf { it.isNotEmpty() }?.let {
                val value = it.toIntOrNull()
                require(value != null && (value in 0..180 || value == 255)) { "Invalid worksheet text rotation" }
                value
            } ?: base.rotation
            val wrapped = when (alignment?.getAttribute("wrapText")) {
                null, "" -> base.wrapText
                "1", "true" -> true
                "0", "false" -> false
                else -> throw IOException("Invalid saved worksheet wrapText flag")
            }
            val result = Xf(selected("numFmtId", "applyNumberFormat", base.number),
                selected("fontId", "applyFont", base.font),
                selected("fillId", "applyFill", base.fill), align,
                selected("borderId", "applyBorder", base.border), vertical, rotation, wrapped)
            require(result.font in fonts.indices && result.fill in fills.indices && result.border in borders.indices) {
                "Invalid cell font/fill/border reference"
            }
            return result
        }
        val parents = collection("cellStyleXfs", "xf").map { resolve(it, Xf()) }
        val cells = collection("cellXfs", "xf").map { xf ->
            val parent = xf.getAttribute("xfId").takeIf { it.isNotEmpty() }?.let {
                parents.getOrNull(id(it)) ?: throw IOException("Invalid parent cell style")
            } ?: Xf()
            resolve(xf, parent)
        }.ifEmpty { listOf(Xf()) }
        val visuals = cells.map {
            fonts[it.font].copy(fillRgb = fills[it.fill], borders = borders[it.border], horizontal = when (it.align) {
                "center", "right", "left" -> it.align
                else -> "left"
            }, vertical = when (it.vertical) {
                "top", "center", "bottom" -> it.vertical
                else -> "top"
            }, textRotation = it.rotation, wrapText = it.wrapText)
        }
        val differential = collection("dxfs", "dxf").map { dxf ->
            val font = one(dxf, "font")
            val pattern = one(dxf, "fill")?.let { one(it, "patternFill") }
            val allowed = dxf.childElements("font").size + dxf.childElements("fill").size
            val invalid = (0 until dxf.childNodes.length).map { dxf.childNodes.item(it) }
                .count { it.nodeType == Node.ELEMENT_NODE } != allowed ||
                (font != null && (0 until font.childNodes.length).map { font.childNodes.item(it) }
                    .any { it.nodeType == Node.ELEMENT_NODE && it.localName() !in setOf("b", "i", "color") }) ||
                (one(dxf, "fill") != null && pattern == null) ||
                (pattern != null && pattern.getAttribute("patternType") !in setOf("", "solid"))
            if (invalid) null else XlsxConditionalFormatting.Delta(
                bold = font?.let { one(it, "b") }?.let(::flag),
                italic = font?.let { one(it, "i") }?.let(::flag),
                textRgb = font?.let { rgb(one(it, "color")) },
                fillRgb = pattern?.let { rgb(one(it, "fgColor")) ?: rgb(one(it, "bgColor")) }
            )
        }
        return ParsedXlsxStyles(
            XlsxValueFormatter(date1904, cells.map { it.number }, custom),
            visuals,
            differential,
            theme,
            indexed,
            rawHorizontal = cells.map { it.align },
        )
    }

    private fun parseSharedStrings(
        xml: String,
        outStrings: MutableList<String>,
        outRichRuns: MutableList<List<XlsxRichRun>?>? = null,
        theme: Map<String, Int> = emptyMap(),
        indexedPalette: List<Int>? = null,
    ) {
        val doc = parseXml(xml)
        require(doc.documentElement.localName() == "sst") { "Unsupported shared strings XML root" }
        for (item in doc.documentElement.childElements("si")) {
            if (outRichRuns != null) {
                val (txt, runs) = spreadsheetRichTextWithRuns(item, theme, indexedPalette)
                outStrings.add(txt)
                outRichRuns.add(runs)
            } else {
                outStrings.add(spreadsheetRichText(item))
            }
        }
    }

    private const val MAX_XLSX_COLUMNS = 16_384
    private const val MAX_XLSX_ROWS = 1_048_576
    // Limits expanded dense placeholder cells, not the width or paper size of an
    // otherwise admitted workbook. Reject instead of truncating.
    private const val MAX_EXPANDED_CELLS_PER_SHEET = 2_000_000L

    fun colRefToIndex(ref: String): Int {
        var col = 0
        var hasLetters = false
        for (ch in ref) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
                if (col > MAX_XLSX_COLUMNS) return -1
                hasLetters = true
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
                if (col > MAX_XLSX_COLUMNS) return -1
                hasLetters = true
            } else {
                break
            }
        }
        return if (hasLetters && col in 1..MAX_XLSX_COLUMNS) col - 1 else -1
    }

    internal fun parseMergeRange(ref: String): CellRangeAddress {
        val parts = ref.split(':')
        require(parts.size == 2) { "Invalid merged range: $ref" }
        fun coordinate(value: String): Pair<Int, Int> {
            require(value.matches(Regex("[A-Za-z]{1,3}[1-9][0-9]{0,6}"))) { "Invalid merged cell reference" }
            val col = colRefToIndex(value)
            val row = value.dropWhile { it.isLetter() }.toIntOrNull()
            require(col in 0 until MAX_XLSX_COLUMNS && row != null && row in 1..MAX_XLSX_ROWS) {
                "Merged range exceeds worksheet bounds"
            }
            return (row - 1) to col
        }
        val (firstRow, firstCol) = coordinate(parts[0])
        val (lastRow, lastCol) = coordinate(parts[1])
        require(firstRow <= lastRow && firstCol <= lastCol &&
            (firstRow != lastRow || firstCol != lastCol)) { "Invalid or reversed merged range" }
        return CellRangeAddress(firstRow, lastRow, firstCol, lastCol)
    }

    private data class WorksheetMetadata(
        val frozenCols: Int, val frozenRows: Int, val cachedFormulaCount: Int, val uncachedFormulaCount: Int,
        val dimensions: XlsxDimensions,
        val styles: XlsxCellStyles, val unsupportedConditionalRules: Int, val drawingIds: List<String>,
        val printSettings: XlsxSavedPrintSettings
    )

    private fun parsePrintSettings(root: Element): XlsxSavedPrintSettings {
        fun attrs(element: Element?): Map<String, String> {
            if (element == null) return emptyMap()
            return (0 until element.attributes.length).associate {
                val node = element.attributes.item(it)
                node.nodeName.substringAfterLast(':') to node.nodeValue
            }
        }
        fun one(name: String) = root.childElements(name).singleOrNull()
        val setup = attrs(one("pageSetup"))
        val props = attrs(one("sheetPr")?.childElements("pageSetUpPr")?.singleOrNull())
        val options = attrs(one("printOptions"))
        val headings = when (options["headings"]) {
            null, "", "0", "false" -> false
            "1", "true" -> true
            else -> throw IOException("Invalid saved print-heading flag")
        }
        var partialBreaks = false
        fun breaks(name: String, fullExtent: Int): List<String> {
            val result = mutableListOf<String>()
            for (brk in one(name)?.childElements("brk").orEmpty().filter { it.getAttribute("man") in setOf("1", "true") }) {
                val min = brk.getAttribute("min").ifEmpty { "0" }.toIntOrNull()
                val max = brk.getAttribute("max").ifEmpty { fullExtent.toString() }.toIntOrNull()
                if (min == 0 && max == fullExtent) result.add(brk.getAttribute("id"))
                else partialBreaks = true // do not promote a partial break to a whole-sheet break
            }
            return result
        }
        val rowBreaks = breaks("rowBreaks", 16383)
        val colBreaks = breaks("colBreaks", 1048575)
        val headerFooter = XlsxPrintHeaderFooter.parse(one("headerFooter")?.let { element ->
            fun part(name: String): String {
                val nodes = element.childElements(name)
                require(nodes.size <= 1) { "Duplicate worksheet $name" }
                return nodes.singleOrNull()?.textContent.orEmpty()
            }
            val raw = mutableMapOf<String,String>()
            for (name in listOf("oddHeader","oddFooter","evenHeader","evenFooter","firstHeader","firstFooter"))
                raw[name] = part(name)
            raw["differentOddEven"] = element.getAttribute("differentOddEven")
            raw["differentFirst"] = element.getAttribute("differentFirst")
            raw["scaleWithDoc"] = element.getAttribute("scaleWithDoc")
            raw["alignWithMargins"] = element.getAttribute("alignWithMargins")
            raw
        })
        fun hiddenFlag(element: Element): Boolean? = when (element.getAttribute("hidden")) {
            "" -> null
            "1", "true" -> true
            "0", "false" -> false
            else -> throw IOException("Invalid hidden geometry flag")
        }
        val hiddenColumns = mutableSetOf<Int>()
        for (column in root.childElements("cols").flatMap { it.childElements("col") }) {
            if (hiddenFlag(column) != true) continue
            val first = column.getAttribute("min").toIntOrNull()
            val last = column.getAttribute("max").toIntOrNull()
            require(first != null && last != null && first in 1..MAX_XLSX_COLUMNS && last in first..MAX_XLSX_COLUMNS) {
                "Invalid hidden column range"
            }
            for (c in first-1 until last) hiddenColumns.add(c)
        }
        val rowVisibility = mutableMapOf<Int,Boolean>()
        var auto = 1
        for (row in one("sheetData")?.childElements("row").orEmpty()) {
            val index = row.getAttribute("r").ifEmpty { auto.toString() }.toIntOrNull()
            require(index != null && index in 1..MAX_XLSX_ROWS) { "Invalid hidden row reference" }
            auto = maxOf(auto,index+1)
            hiddenFlag(row)?.let { flag ->
                val prior = rowVisibility.put(index-1, flag)
                require(prior == null || prior == flag) { "Conflicting hidden row declarations" }
            }
        }
        val hiddenRows = rowVisibility.filterValues { it }.keys.toSet()
        val visibleRows = rowVisibility.filterValues { !it }.keys.toSet()
        val zeroHeight = when (one("sheetFormatPr")?.getAttribute("zeroHeight").orEmpty()) {
            "", "0", "false" -> false
            "1", "true" -> true
            else -> throw IOException("Invalid default hidden-row flag")
        }
        return XlsxSavedPrintSettings(setup = setup, margins = attrs(one("pageMargins")),
            fitToPage = props["fitToPage"] in setOf("1", "true"), gridLines = options["gridLines"] in setOf("1", "true"),
            centerHorizontal = options["horizontalCentered"] in setOf("1", "true"),
            centerVertical = options["verticalCentered"] in setOf("1", "true"),
            printHeadings = headings,
            rowBreaks = rowBreaks, colBreaks = colBreaks, hiddenRows = hiddenRows, hiddenColumns = hiddenColumns,
            defaultRowsHidden = zeroHeight, visibleRows = visibleRows,
            headerFooter = headerFooter,
            unsupportedFeatures = partialBreaks ||
                setup["blackAndWhite"] in setOf("1", "true") || setup["draft"] in setOf("1", "true"))
    }

    private fun parseConditionalFormatting(root: Element, styles: ParsedXlsxStyles):
        List<XlsxConditionalFormatting.Rule> {
        val differential = styles.differential
        val result = mutableListOf<XlsxConditionalFormatting.Rule>()
        val priorities = mutableSetOf<Int>()
        var rangeCount = 0
        var ruleCount = 0
        val linkedBaseBars = mutableMapOf<String, Pair<List<CellRangeAddress>,Int>>()
        val extendedGroups = root.childElements("extLst").flatMap { it.childElements("ext") }
            .flatMap { it.childElements("conditionalFormattings") }
            .flatMap { it.childElements("conditionalFormatting") }
        val groups = root.childElements("conditionalFormatting").map { it to false } +
            extendedGroups.map { it to true }
        for ((group, extended) in groups) {
            // Office 2010 extension rules store their ranges in xm:sqref rather
            // than the SpreadsheetML sqref attribute.
            val sqref = if (extended) group.childElements("sqref").singleOrNull()?.textContent
                ?: throw IOException("Missing x14 conditional formatting range")
                else group.getAttribute("sqref")
            val ranges = sqref.trim().split(Regex("\\s+")).map { ref ->
                val clean = ref.replace("$", "")
                val endpoints = clean.split(':')
                val single = if (endpoints.size == 2 && endpoints[0].equals(endpoints[1], ignoreCase = true))
                    endpoints[0] else clean
                if (':' in single) parseMergeRange(single) else {
                    require(single.matches(Regex("[A-Za-z]{1,3}[1-9][0-9]{0,6}"))) { "Invalid conditional range" }
                    val c = colRefToIndex(single)
                    val r = single.dropWhile { it.isLetter() }.toInt()
                    require(c in 0 until MAX_XLSX_COLUMNS && r in 1..MAX_XLSX_ROWS) { "Conditional range out of bounds" }
                    CellRangeAddress(r - 1, r - 1, c, c)
                }
            }
            rangeCount += ranges.size
            require(rangeCount <= 2048) { "Too many conditional formatting ranges" }
            for (rule in group.childElements("cfRule")) {
                require(++ruleCount <= 256) { "Too many conditional formatting rules" }
                val type = rule.getAttribute("type")
                val rawPriority = rule.getAttribute("priority")
                val priority = rawPriority.toIntOrNull()
                val extension = rule.childElements("extLst")
                if (!extended && type == "dataBar" && extension.isNotEmpty()) {
                    val ids = extension.flatMap { it.childElements("ext") }
                        .flatMap { it.childElements("id") }.map { it.textContent.trim().lowercase(java.util.Locale.ROOT) }
                    for (id in ids) {
                        require(id.isNotBlank() && id.length <= 128 && linkedBaseBars.put(id, ranges to result.size) == null) {
                            "Invalid or duplicate data-bar extension identity"
                        }
                    }
                }
                if (extended && rawPriority.isEmpty()) {
                    // A priority-less x14 dataBar supplements a base rule. We
                    // do not implement advanced x14 bar appearance yet; the base
                    // is already marked unsupported. An unlinked extension is
                    // conservatively admitted as an unknown high-priority rule.
                    val id = rule.getAttribute("id").trim().lowercase(java.util.Locale.ROOT)
                    val link = linkedBaseBars.remove(id)
                    if (type == "dataBar" && link != null && link.first == ranges) {
                        val baseRule = result[link.second]
                        val baseElement = root.childElements("conditionalFormatting")
                            .flatMap { it.childElements("cfRule") }
                            .singleOrNull { it.getAttribute("priority").toIntOrNull() == baseRule.priority }
                        val bar = parseExtendedSolidBar(rule,baseElement,root,styles)
                        if (bar != null) result[link.second] = baseRule.copy(delta=XlsxConditionalFormatting.Delta(),bar=bar)
                        continue
                    }
                    result.add(XlsxConditionalFormatting.Rule(Int.MIN_VALUE, true, ranges,
                        "", emptyList(), null))
                    continue
                }
                require(priority != null && priority > 0 && priorities.add(priority)) { "Invalid conditional priority" }
                val stop = when (rule.getAttribute("stopIfTrue")) {
                    "", "0", "false" -> false
                    "1", "true" -> true
                    else -> throw IOException("Invalid conditional stop flag")
                }
                val op = rule.getAttribute("operator")
                val operands = rule.childElements("formula").map { XlsxConditionalFormatting.number(it.textContent.trim()) }
                val id = rule.getAttribute("dxfId").toIntOrNull()
                if (rule.hasAttribute("dxfId")) require(id != null && id in differential.indices) { "Invalid differential style ID" }
                val literal = rule.getAttribute("text")
                val baseSemantics = !extended && extension.isEmpty()
                val numeric = baseSemantics && type == "cellIs" &&
                    op in XlsxConditionalFormatting.operators && operands.size == (if (op in setOf("between", "notBetween")) 2 else 1) &&
                    operands.all { it != null }
                // Only literal text rules: wildcards and arbitrary formula-based rules
                // are deliberately disclosed as unsupported rather than guessed.
                val text = baseSemantics && type in XlsxConditionalFormatting.textOperators && literal.length in 1..1024 &&
                    literal.none { it in "*?~" } && (op.isEmpty() || op == type)
                // Support only explicitly representable x14 icon/scale rules;
                // custom icons, unsupported data-bar options, general formulas and
                // extension styles remain disclosed unknown rules.
                val supportedVisual = extension.isEmpty() && (!extended ||
                    (rule.childElements("dxf").isEmpty() && !rule.hasAttribute("dxfId")))
                val scale = if (supportedVisual && type == "colorScale") parseConditionalColorScale(rule, extended,styles) else null
                val bar = if (baseSemantics && type == "dataBar") parseConditionalDataBar(rule,styles)
                    else if (extended && supportedVisual && type == "dataBar") parseExtendedSolidBar(rule,null,root,styles)
                    else null
                val icons = if (supportedVisual && type == "iconSet") parseConditionalIconSet(rule, extended) else null
                val expression = if (baseSemantics && type == "expression" && rule.childElements("formula").size == 1)
                    XlsxConditionalFormatting.expression(rule.childElements("formula").single().textContent, ranges) else null
                fun flag(name: String,default: Boolean): Boolean? = when(rule.getAttribute(name)) {
                    "" -> default
                    "0","false" -> false
                    "1","true" -> true
                    else -> null
                }
                val rank=if(baseSemantics && type=="top10" && operands.isEmpty()) {
                    val percent=flag("percent",false)
                    val bottom=flag("bottom",false)
                    val count=rule.getAttribute("rank").toIntOrNull()
                    if(percent==null || bottom==null || count==null || count !in 1..(if(percent) 100 else 1000)) null
                    else XlsxConditionalFormatting.Rank(count,percent,bottom)
                } else null
                val average=if(baseSemantics && type=="aboveAverage" && operands.isEmpty()) {
                    val above=flag("aboveAverage",true)
                    val equal=flag("equalAverage",false)
                    val deviations=rule.getAttribute("stdDev").ifEmpty { "0" }.toIntOrNull()
                    if(above==null || equal==null || deviations==null || deviations !in 0..3 ||
                        equal && deviations!=0) null
                    else XlsxConditionalFormatting.Average(above,equal,deviations)
                } else null
                val delta = if (scale != null || bar != null || icons != null) XlsxConditionalFormatting.Delta() else if (numeric || text || expression != null || rank!=null || average!=null) {
                    if (id == null) XlsxConditionalFormatting.Delta() else differential[id]
                } else null
                result.add(XlsxConditionalFormatting.Rule(priority, stop, ranges, if (text) type else op,
                    operands.filterNotNull(), delta, if (text) literal else null, scale, bar, icons, expression,rank,average))
                require(result.size <= 256) { "Too many conditional formatting rules" }
            }
        }
        return result.sortedBy { it.priority }
    }

    private fun conditionalThresholdValue(element: Element, extended: Boolean): String? {
        if (!extended) return element.getAttribute("val")
        // x14:cfvo contains xm:f. Accept only a literal number; callers'
        // BigDecimal parser refuses formulas and external references.
        if (element.hasAttribute("val") || element.childElements("extLst").isNotEmpty()) return null
        val expressions = element.childElements("f")
        if (expressions.size != 1) return null
        return expressions.single().textContent.trim()
    }

    private fun conditionalColor(node: Element?,styles: ParsedXlsxStyles,opaque: Boolean = false): Int? {
        node ?: return null
        if (node.getAttribute("auto") !in setOf("","0","false")) return null
        val sources = listOf("rgb","theme","indexed").filter { node.hasAttribute(it) }
        if (sources.size != 1) return null
        val base = when (sources.single()) {
            "rgb" -> {
                val raw = node.getAttribute("rgb")
                if (!raw.matches(Regex("[0-9A-Fa-f]{8}")) ||
                    (opaque && !raw.startsWith("FF",ignoreCase = true))) return null
                XlsxColors.parseArgb(raw)
            }
            "theme" -> {
                val slot = node.getAttribute("theme").toIntOrNull() ?: return null
                styles.theme[XlsxColors.themeSlots.getOrNull(slot) ?: return null] ?: return null
            }
            else -> {
                val index = node.getAttribute("indexed").toIntOrNull()?.takeIf { it in 0..255 } ?: return null
                XlsxColors.indexed(index,styles.indexed) ?: return null
            }
        }
        val tint = if (node.hasAttribute("tint")) node.getAttribute("tint").toDoubleOrNull()
            ?.takeIf { it.isFinite() && it in -1.0..1.0 } ?: return null else 0.0
        return XlsxColors.tint(base,tint)
    }

    private fun parseConditionalColorScale(rule: Element, extended: Boolean, styles: ParsedXlsxStyles): XlsxConditionalFormatting.ColorScale? {
        val scale = rule.childElements("colorScale").singleOrNull() ?: return null
        val thresholds = scale.childElements("cfvo")
        val colors = scale.childElements("color")
        if (thresholds.size !in 2..3 || colors.size != thresholds.size) return null
        val stops = thresholds.zip(colors).map { (threshold, color) ->
            val type = threshold.getAttribute("type")
            if (type !in setOf("min", "max", "num", "percent", "percentile")) return null
            if (extended && threshold.childElements("extLst").isNotEmpty()) return null
            val value = if (type in setOf("num", "percent", "percentile"))
                XlsxConditionalFormatting.number(conditionalThresholdValue(threshold, extended) ?: return null) ?: return null
                else null
            if (type in setOf("percent", "percentile") && (value == null ||
                value < java.math.BigDecimal.ZERO || value > java.math.BigDecimal("100"))) return null
            val rgb = conditionalColor(color,styles) ?: return null
            XlsxConditionalFormatting.ScaleStop(type, value, rgb)
        }
        if (stops.drop(1).any { it.type == "min" } || stops.dropLast(1).any { it.type == "max" }) return null
        return XlsxConditionalFormatting.ColorScale(stops)
    }

    private fun conditionalStops(elements: List<Element>, extended: Boolean = false): List<XlsxConditionalFormatting.ScaleStop>? {
        return elements.map { element ->
            val type = element.getAttribute("type")
            if (type !in setOf("min","max","num","percent","percentile")) return null
            if (extended && element.childElements("extLst").isNotEmpty()) return null
            val number = if (type in setOf("num","percent","percentile"))
                XlsxConditionalFormatting.number(conditionalThresholdValue(element, extended) ?: return null) ?: return null
                else null
            if (type in setOf("percent","percentile") && (number == null ||
                number < java.math.BigDecimal.ZERO || number > java.math.BigDecimal("100"))) return null
            val inclusive = when (element.getAttribute("gte")) {
                "", "1", "true" -> true
                "0", "false" -> false
                else -> return null
            }
            XlsxConditionalFormatting.ScaleStop(type,number,0,inclusive)
        }
    }

    private fun parseConditionalDataBar(rule: Element,styles: ParsedXlsxStyles): XlsxConditionalFormatting.DataBar? {
        val bar = rule.childElements("dataBar").singleOrNull() ?: return null
        if (rule.childElements("extLst").isNotEmpty()) return null // x14 custom rendering cannot be inferred.
        val stops = conditionalStops(bar.childElements("cfvo")) ?: return null
        if (stops.size != 2) return null
        val rgb = conditionalColor(bar.childElements("color").singleOrNull(),styles) ?: return null
        fun flag(key: String, default: Boolean): Boolean? = when (bar.getAttribute(key)) {
            "" -> default
            "0","false" -> false
            "1","true" -> true
            else -> null
        }
        val show = flag("showValue",true) ?: return null
        val minimum = bar.getAttribute("minLength").ifEmpty { "10" }.toIntOrNull() ?: return null
        val maximum = bar.getAttribute("maxLength").ifEmpty { "90" }.toIntOrNull() ?: return null
        if (minimum !in 0..100 || maximum !in minimum..100) return null
        return XlsxConditionalFormatting.DataBar(stops[0],stops[1],show,minimum,maximum,rgb)
    }

    private fun parseExtendedSolidBar(rule: Element, baseRule: Element?, root: Element,styles: ParsedXlsxStyles): XlsxConditionalFormatting.DataBar? {
        val bar = rule.childElements("dataBar").singleOrNull() ?: return null
        if (rule.childElements("extLst").isNotEmpty() || bar.childElements("extLst").isNotEmpty()) return null
        fun flag(key: String, default: Boolean): Boolean? = when(bar.getAttribute(key)) {
            "" -> default
            "0","false" -> false
            "1","true" -> true
            else -> null
        }
        val gradient = flag("gradient",true) ?: return null
        val axisPosition = bar.getAttribute("axisPosition").ifEmpty { "automatic" }
        if (axisPosition !in setOf("automatic","middle","none")) return null
        val noAxis = axisPosition == "none"
        val midpoint = axisPosition == "middle"
        val minimum = bar.getAttribute("minLength").ifEmpty { "10" }.toIntOrNull() ?: return null
        val maximum = bar.getAttribute("maxLength").ifEmpty { "90" }.toIntOrNull() ?: return null
        if (minimum !in 0..100 || maximum !in minimum..100) return null
        fun color(node: Element?): Int? = conditionalColor(node,styles,opaque = true)
        fun color(name: String) = color(bar.childElements(name).singleOrNull())
        val baseBar = baseRule?.childElements("dataBar")?.singleOrNull()
        val positive = if (baseRule == null) color("fillColor") else {
            if (bar.childElements("fillColor").isNotEmpty()) return null
            color(baseBar?.childElements("color")?.singleOrNull())
        } ?: return null
        val sameNegative = flag("negativeBarColorSameAsPositive",false) ?: return null
        val negative = if (sameNegative) positive else color("negativeFillColor") ?: return null
        val border = flag("border",false) ?: return null
        val positiveBorder = if (border) color("borderColor") ?: return null else null
        val sameBorder = flag("negativeBarBorderColorSameAsPositive",true) ?: return null
        val negativeBorder = if (!border || sameBorder) positiveBorder else color("negativeBorderColor") ?: return null
        val axis = if (noAxis) {
            if (bar.childElements("axisColor").isNotEmpty()) return null
            0 // No axis is emitted; this placeholder is never rendered.
        } else color("axisColor") ?: return null
        val rtl = when(bar.getAttribute("direction").ifEmpty { "context" }) {
            "leftToRight" -> false
            "rightToLeft" -> true
            "context" -> root.childElements("sheetViews").flatMap { it.childElements("sheetView") }
                .any { it.getAttribute("rightToLeft") in setOf("1","true") }
            else -> return null
        }
        val thresholds = bar.childElements("cfvo")
        if (thresholds.size != 2) return null
        val stops = thresholds.mapIndexed { index, node ->
            when(node.getAttribute("type")) {
                "autoMin" -> if (index == 0) XlsxConditionalFormatting.ScaleStop("min",null,0) else return null
                "autoMax" -> if (index == 1) XlsxConditionalFormatting.ScaleStop("max",null,0) else return null
                else -> conditionalStops(listOf(node),true)?.singleOrNull() ?: return null
            }
        }
        // Linked x14 cfvo replaces base thresholds; base showValue is inherited
        // when extension omits it. All unsupported forms remain disclosed.
        val baseShow = baseBar?.getAttribute("showValue").orEmpty()
        if (baseShow !in setOf("","0","1","false","true")) return null
        val show = flag("showValue",baseShow !in setOf("0","false")) ?: return null
        return XlsxConditionalFormatting.DataBar(stops[0],stops[1],show,minimum,maximum,positive,
            XlsxConditionalFormatting.SolidBarAppearance(negative,positiveBorder,negativeBorder,axis,rtl,gradient,midpoint,noAxis))
    }

    private fun parseConditionalIconSet(rule: Element, extended: Boolean = false): XlsxConditionalFormatting.IconSet? {
        val icons = rule.childElements("iconSet").singleOrNull() ?: return null
        if(icons.childElements("extLst").isNotEmpty()) return null
        fun flag(key: String,default: Boolean): Boolean? = when(icons.getAttribute(key)) {
            "" -> default
            "0","false" -> false
            "1","true" -> true
            else -> null
        }
        val custom=flag("custom",false) ?: return null
        if(custom && !extended) return null
        val elements=icons.childElements("cfIcon")
        val thresholds=icons.childElements("cfvo")
        if(thresholds.size !in 3..5) return null
        val kind=icons.getAttribute("iconSet").ifEmpty { "3TrafficLights1" }
        val choices=if(custom) {
            if(elements.size!=thresholds.size) return null
            elements.map { icon ->
                val selected=icon.getAttribute("iconSet")
                val count=XlsxConditionalFormatting.iconCount(selected) ?: return null
                val id=icon.getAttribute("iconId").toIntOrNull()?.takeIf { it in 0 until count } ?: return null
                if(icon.hasChildNodes() && icon.textContent.isNotBlank()) return null
                XlsxConditionalFormatting.IconChoice(selected,id)
            }
        } else {
            if(elements.isNotEmpty() || XlsxConditionalFormatting.iconCount(kind)!=thresholds.size) return null
            null
        }
        // x14 ignores the first threshold and percent attribute.
        val stops=if(extended) listOf(XlsxConditionalFormatting.ScaleStop("min",null,0))+
            (conditionalStops(thresholds.drop(1),true) ?: return null)
        else conditionalStops(thresholds,false) ?: return null
        val reverse=flag("reverse",false) ?: return null
        val show=flag("showValue",true) ?: return null
        val percent=flag("percent",true) ?: return null
        if(!extended && !percent) return null
        return XlsxConditionalFormatting.IconSet(stops,reverse,show,kind,choices,extended)
    }

    private fun optionalDimension(element: Element, name: String, maximum: Float): Float? {
        if (!element.hasAttribute(name)) return null
        val value = element.getAttribute(name).toFloatOrNull()
        require(value != null && value.isFinite() && value in 0f..maximum) {
            "Invalid worksheet dimension: $name"
        }
        return value
    }

    private fun parseWorksheet(
        xml: String,
        sharedStrings: List<String>,
        styleTable: ParsedXlsxStyles,
        outRows: MutableList<List<String>>,
        outSparseRows: MutableList<XlsxRow>? = null,
        outMergedRegions: MutableList<CellRangeAddress>? = null,
        sharedStringRuns: List<List<XlsxRichRun>?>? = null,
        outRichCells: MutableMap<Long, List<XlsxRichRun>>? = null,
    ): WorksheetMetadata {
        val doc = parseXml(xml)
        require(doc.documentElement.localName() == "worksheet") { "Invalid worksheet XML root" }
        val root = doc.documentElement
        val sheetData = root.childElements("sheetData").singleOrNull()
            ?: throw IOException("Worksheet data missing or ambiguous")

        val sheetFormats = root.childElements("sheetFormatPr")
        require(sheetFormats.size <= 1) { "Ambiguous worksheet default dimensions" }
        val defaultWidth = sheetFormats.singleOrNull()?.let { optionalDimension(it, "defaultColWidth", 255f) }
        val defaultHeight = sheetFormats.singleOrNull()?.let { optionalDimension(it, "defaultRowHeight", 409.5f) }
        val columnWidths = mutableMapOf<Int, Float>()
        val declaredColumns = java.util.BitSet(MAX_XLSX_COLUMNS)
        for (col in root.childElements("cols").flatMap { it.childElements("col") }) {
            val first = col.getAttribute("min").toIntOrNull()
            val last = col.getAttribute("max").toIntOrNull()
            require(first != null && last != null && first in 1..MAX_XLSX_COLUMNS && last in first..MAX_XLSX_COLUMNS) {
                "Invalid worksheet column range"
            }
            val already = declaredColumns.nextSetBit(first - 1)
            require(already < 0 || already >= last) { "Overlapping worksheet column declarations" }
            declaredColumns.set(first - 1, last)
            optionalDimension(col, "width", 255f)?.let { width ->
                for (index in first - 1 until last) columnWidths[index] = width
            }
        }
        val rowHeights = mutableMapOf<Int, Float>()
        val styledRows = mutableMapOf<Int, IntArray>()
        val conditional = parseConditionalFormatting(root, styleTable)
        val visuals = styleTable.visuals.toMutableList()
        val derivedStyles = mutableMapOf<XlsxCellStyle, Int>()
        var conditionalChecks = 0L
        val conditionalCost = conditional.sumOf { it.ranges.size.toLong()*(it.expression?.cost ?: 1) }
        val scaleRules = conditional.filter { it.scale != null || it.bar != null || it.icons != null || it.rank!=null || it.average!=null }
        fun needsPercentiles(rule: XlsxConditionalFormatting.Rule): Boolean =
            rule.rank!=null || rule.average!=null ||
                rule.scale?.stops?.any { it.type == "percentile" } == true ||
                rule.bar?.let { it.low.type == "percentile" || it.high.type == "percentile" } == true ||
                rule.icons?.stops?.any { it.type == "percentile" } == true
        val percentileRules = scaleRules.filter(::needsPercentiles)
        val percentileBuckets = mutableMapOf<Int, MutableList<java.math.BigDecimal>>()
        var percentileSamples = 0
        val scaleExtents = mutableMapOf<Int, XlsxConditionalFormatting.NumericExtent>()
        val referenceRules=conditional.filter { it.expression?.needsLookup==true }
        val numericValues=mutableMapOf<Long,java.math.BigDecimal>()
        fun coordinate(r: Int,c: Int)=r.toLong()*16384+c
        fun lookup(r: Int,c: Int)=numericValues[coordinate(r,c)]
        data class DeferredNumeric(val row: Int, val col: Int, val style: Int, val raw: java.math.BigDecimal?, val text: String?, val baseStyle: XlsxCellStyle)
        val deferredNumeric = mutableListOf<DeferredNumeric>()
        fun internStyle(baseIndex: Int, applied: XlsxCellStyle): Int {
            if (applied == styleTable.visuals[baseIndex]) return baseIndex
            return derivedStyles.getOrPut(applied) {
                require(visuals.size < 16384) { "Conditional style count exceeds budget" }
                visuals.add(applied)
                visuals.lastIndex
            }
        }
        // Prefer the first saved worksheet view, not the device's display setting.
        val firstView = root.childElements("sheetViews").flatMap { it.childElements("sheetView") }.firstOrNull()
        val showGridLines = when (firstView?.getAttribute("showGridLines").orEmpty()) {
            "", "1", "true" -> true
            "0", "false" -> false
            else -> throw IOException("Invalid worksheet gridline flag")
        }

        var frozenCols = 0
        var frozenRows = 0
        var cachedFormulaCount = 0
        var uncachedFormulaCount = 0
        fun metadata() = WorksheetMetadata(frozenCols, frozenRows, cachedFormulaCount, uncachedFormulaCount,
            XlsxDimensions(defaultWidth, defaultHeight, columnWidths, rowHeights),
            XlsxCellStyles(visuals, styledRows, showGridLines), conditional.count { it.delta == null },
            root.childElements("drawing").map { relationshipId(it) }, parsePrintSettings(root))
        val panes = root.childElements("sheetViews").flatMap { it.childElements("sheetView") }
            .flatMap { it.childElements("pane") }
        for (pElem in panes) {
            val state = pElem.getAttribute("state")
            if (state.isEmpty() || state.equals("frozen", ignoreCase = true) || state.equals("frozenSplit", ignoreCase = true)) {
                val xSplit = pElem.getAttribute("xSplit").toFloatOrNull()?.toInt() ?: 0
                val ySplit = pElem.getAttribute("ySplit").toFloatOrNull()?.toInt() ?: 0
                if (xSplit > 0) frozenCols = maxOf(frozenCols, xSplit)
                if (ySplit > 0) frozenRows = maxOf(frozenRows, ySplit)
            }
        }

        // Parse merged cell ranges if present
        if (outMergedRegions != null) {
            val mergeNodes = root.childElements("mergeCells").flatMap { it.childElements("mergeCell") }
            for (mElem in mergeNodes) {
                val ref = mElem.getAttribute("ref")
                outMergedRegions.add(parseMergeRange(ref))
                require(outMergedRegions.size <= SpreadsheetGeometry.MAX_MERGES) {
                    "Worksheet exceeds merged-range count limit"
                }
            }
        }

        val rowList = sheetData.childElements("row")
        val rowMap = java.util.TreeMap<Int, MutableList<String>>()
        var autoRowIndex = 1
        var expandedCells = 0L
        var expandedTextChars = 0L
        val occupied = mutableMapOf<Int, MutableSet<Int>>()

        for (rowElem in rowList) {
            val explicitRowAttr = rowElem.getAttribute("r")
            val explicitRowNumber = explicitRowAttr.toIntOrNull()
            val targetRow = if (explicitRowAttr.isEmpty()) autoRowIndex
                else explicitRowNumber ?: throw java.io.IOException("Invalid worksheet row reference")
            require(targetRow in 1..MAX_XLSX_ROWS) { "Worksheet row exceeds XLSX bounds" }
            autoRowIndex = maxOf(autoRowIndex, targetRow + 1)

            // Some producers split a row across disjoint row elements. Preserve
            // their cells while rejecting conflicting geometry or cell identities.
            optionalDimension(rowElem, "ht", 409.5f)?.let { height ->
                val prior = rowHeights[targetRow - 1]
                require(prior == null || prior == height) { "Conflicting worksheet row heights" }
                rowHeights[targetRow - 1] = height
            }
            val existingCells = rowMap.getOrPut(targetRow) { mutableListOf() }
            val explicitVisuals = mutableListOf<Pair<Int, Int>>()

            var child = rowElem.firstChild
            while (child != null) {
                if (child.nodeType == Node.ELEMENT_NODE && child.localName() == "c") {
                    val cElem = child as Element
                    val cellType = cElem.getAttribute("t")
                    val cellRef = cElem.getAttribute("r")
                    var cellVal = ""
                    val values = cElem.childElements("v")
                    val inline = cElem.childElements("is")
                    val formulas = cElem.childElements("f")
                    require(formulas.size <= 1) { "Ambiguous cached formula" }
                    val styleAttribute = cElem.getAttribute("s")
                    val style = if (styleAttribute.isEmpty()) 0 else styleAttribute.toIntOrNull()
                        ?: throw IOException("Invalid cell style index")
                    require(values.size <= 1 && inline.size <= 1 && (values.isEmpty() || inline.isEmpty())) {
                        "Ambiguous cell value at $cellRef"
                    }
                    var inlineRichRuns: List<XlsxRichRun>? = null
                    if (values.isNotEmpty()) {
                        val stored = values.single().textContent.orEmpty()
                        cellVal = if (cellType == "str") stored else stored.trim()
                        if (formulas.isNotEmpty()) {
                            if (cellVal.isEmpty() && cellType != "str") {
                                // SpreadsheetML without a recalculated value renders blank rather than aborting import.
                                uncachedFormulaCount++
                            } else {
                                cachedFormulaCount++
                            }
                        }
                    } else {
                        if (formulas.isNotEmpty()) {
                            // Workbooks saved by generators/LibreOffice often omit cached <v>; keep sheet & leave blank.
                            uncachedFormulaCount++
                            cellVal = ""
                        } else {
                            val inlineEl = inline.singleOrNull()
                            if (inlineEl != null) {
                                if (outRichCells != null) {
                                    val (txt, runs) = spreadsheetRichTextWithRuns(inlineEl, styleTable.theme, styleTable.indexed)
                                    cellVal = txt
                                    inlineRichRuns = runs
                                } else {
                                    cellVal = spreadsheetRichText(inlineEl)
                                }
                            } else {
                                cellVal = ""
                            }
                        }
                    }

                    if (cellType == "s") {
                        val idx = cellVal.toIntOrNull()
                        if (idx == null || idx !in sharedStrings.indices)
                            throw java.io.IOException("Invalid shared string reference at $cellRef")
                        cellVal = sharedStrings[idx]
                        inlineRichRuns = sharedStringRuns?.getOrNull(idx)
                    }
                    val rawCellText = cellVal
                    val rawNumeric = if (conditional.isNotEmpty() && (cellType.isEmpty() || cellType == "n"))
                        XlsxConditionalFormatting.number(rawCellText) else null
                    val rawText = if (conditional.isNotEmpty() && cellType in setOf("s", "str", "inlineStr"))
                        rawCellText else null
                    cellVal = styleTable.formatter.format(cellVal, cellType, style)
                    // ECMA-376 Excel "general" (or omitted) alignment: numbers align right,
                    // booleans/errors align center, and text/blanks stay left.
                    // Resolved after formatter.format so invalid style indices fail with IllegalArgumentException.
                    val rawAlign = styleTable.rawHorizontal.getOrElse(style) { "left" }
                    val resolvedBase = if (rawAlign == "general") {
                        when {
                            (cellType.isEmpty() || cellType == "n") &&
                                rawCellText.isNotEmpty() &&
                                (rawNumeric ?: XlsxConditionalFormatting.number(rawCellText)) != null ->
                                styleTable.visuals[style].copy(horizontal = "right")
                            cellType == "b" || cellType == "e" ->
                                styleTable.visuals[style].copy(horizontal = "center")
                            else -> styleTable.visuals[style]
                        }
                    } else {
                        styleTable.visuals[style]
                    }
                    expandedTextChars += cellVal.length
                    require(expandedTextChars <= SpreadsheetGeometry.MAX_TEXT_CHARS) {
                        "Worksheet expanded text exceeds layout budget"
                    }

                    val targetCol = if (cellRef.isEmpty()) existingCells.size else {
                        require(cellRef.matches(Regex("[A-Za-z]{1,3}[1-9][0-9]{0,6}"))) { "Invalid cell reference: $cellRef" }
                        require(cellRef.dropWhile { it.isLetter() }.toIntOrNull() == targetRow) {
                            "Cell $cellRef is assigned to the wrong row"
                        }
                        colRefToIndex(cellRef)
                    }
                    require(targetCol in 0 until MAX_XLSX_COLUMNS) { "Cell column exceeds XLSX bounds" }
                    require(occupied.getOrPut(targetRow) { mutableSetOf() }.add(targetCol)) {
                        "Duplicate cell reference at row $targetRow, column ${targetCol + 1}"
                    }
                    val growth = (targetCol + 1 - existingCells.size).coerceAtLeast(0)
                    expandedCells += growth
                    require(expandedCells <= MAX_EXPANDED_CELLS_PER_SHEET) {
                        "Worksheet exceeds expanded cell memory limit"
                    }
                    while (existingCells.size <= targetCol) existingCells.add("")
                    existingCells[targetCol] = cellVal
                    if (outRichCells != null && inlineRichRuns != null &&
                        cellType in setOf("inlineStr", "s") &&
                        inlineRichRuns.sumOf { it.text.length } == cellVal.length
                    ) {
                        outRichCells[(targetRow - 1).toLong() shl 32 or (targetCol.toLong() and 0xffffffffL)] = inlineRichRuns
                    }
                    var visualIndex = internStyle(style, resolvedBase)
                    val r = targetRow - 1
                    if(referenceRules.isNotEmpty() && rawNumeric!=null) {
                        require(numericValues.size<200_000) { "Conditional reference cache exceeds budget" }
                        numericValues[coordinate(r,targetCol)]=rawNumeric
                    }
                    val needsReference=referenceRules.any { rule -> rule.ranges.any { it.contains(r,targetCol) } }
                    if (rawNumeric != null || rawText != null || needsReference) {
                        conditionalChecks += conditionalCost
                        require(conditionalChecks <= 8_000_000L) { "Conditional formatting evaluation exceeds budget" }
                        if (needsReference || rawNumeric != null && scaleRules.any { rule -> rule.ranges.any { it.contains(r, targetCol) } }) {
                            // A scale needs the complete raw range, including later rows.
                            conditionalChecks += conditionalCost
                            require(conditionalChecks <= 8_000_000L && deferredNumeric.size < 200_000) {
                                "Conditional visual evaluation exceeds budget"
                            }
                            deferredNumeric.add(DeferredNumeric(r, targetCol, style, rawNumeric, rawText, resolvedBase))
                            if(rawNumeric!=null) for (rule in scaleRules) if (rule.ranges.any { it.contains(r, targetCol) }) {
                                scaleExtents[rule.priority] = scaleExtents[rule.priority]?.include(rawNumeric)
                                    ?: XlsxConditionalFormatting.NumericExtent(rawNumeric, rawNumeric)
                                if (rule in percentileRules) {
                                    require(++percentileSamples <= 200_000) {
                                        "Conditional percentile sample budget exceeded"
                                    }
                                    percentileBuckets.getOrPut(rule.priority) { mutableListOf() }.add(rawNumeric)
                                }
                            }
                        } else {
                            val applied = XlsxConditionalFormatting.apply(resolvedBase, r, targetCol, rawNumeric, conditional, rawText)
                            visualIndex = internStyle(style, applied)
                        }
                    }
                    if (visualIndex != 0 && visuals[visualIndex] != visuals[0]) {
                        explicitVisuals.add(targetCol to visualIndex)
                    }
                }
                child = child.nextSibling
            }
            if (explicitVisuals.isNotEmpty()) {
                val prior = styledRows[targetRow - 1]
                val needed = explicitVisuals.maxOf { it.first } + 1
                val codes = if (prior != null && prior.size >= needed) prior else {
                    val capacity = maxOf(needed, (prior?.size ?: 0) * 2).coerceAtMost(MAX_XLSX_COLUMNS)
                    prior?.copyOf(capacity) ?: IntArray(capacity)
                }
                for ((col, style) in explicitVisuals) codes[col] = style
                styledRows[targetRow - 1] = codes
            }
        }

        for (rule in percentileRules) {
            val samples = percentileBuckets[rule.priority].orEmpty()
            scaleExtents[rule.priority]?.let { extent ->
                scaleExtents[rule.priority] = extent.withPercentiles(samples)
            }
        }
        for (cell in deferredNumeric) {
            val applied = XlsxConditionalFormatting.apply(cell.baseStyle, cell.row, cell.col, cell.raw, conditional,
                textValue=cell.text,scaleExtents = scaleExtents,lookup=::lookup)
            val code = internStyle(cell.style, applied)
            if (code == 0 && cell.row !in styledRows) continue
            val prior = styledRows[cell.row]
            val codes = if (prior != null && prior.size > cell.col) prior else
                prior?.copyOf(maxOf(cell.col + 1, prior.size * 2).coerceAtMost(MAX_XLSX_COLUMNS)) ?: IntArray(cell.col + 1)
            codes[cell.col] = code
            styledRows[cell.row] = codes
        }

        if (rowMap.isEmpty()) return metadata()

        var prevRow = 0
        for ((rowIdx, cells) in rowMap) {
            val gap = rowIdx - prevRow - 1
            if (gap > MAX_SUPPORTED_ROW_GAP) {
                throw IllegalArgumentException(
                    "Worksheet contains an unsupported row gap of $gap empty rows between row $prevRow and row $rowIdx (max continuous gap: $MAX_SUPPORTED_ROW_GAP). Large sparse spreadsheets cannot be rendered without data misplacement or excessive empty pages."
                )
            }
            if (gap in 1..MAX_SUPPORTED_ROW_GAP) {
                for (g in 0 until gap) {
                    outRows.add(emptyList())
                }
            }
            outRows.add(cells)
            outSparseRows?.add(XlsxRow(rowIndex = rowIdx, cells = cells))
            prevRow = rowIdx
        }

        // SpreadsheetML does not serialize most blank cells. Self-contained
        // row/column expressions still style blanks inside the admitted visible
        // rectangle. Never expand a whole-column sqref beyond the saved grid.
        val expressionRules = conditional.filter { it.expression != null }
        if (expressionRules.isNotEmpty()) {
            val visibleRows = outRows.size
            val visibleColumns = outRows.maxOfOrNull { it.size } ?: 0
            require(visibleRows.toLong() * visibleColumns <= SpreadsheetGeometry.MAX_GRID_CELLS) {
                "Conditional blank-cell styling exceeds visible grid budget"
            }
            for (rule in expressionRules) for (range in rule.ranges) {
                val firstRow = range.firstRow.coerceAtLeast(0)
                val lastRow = minOf(range.lastRow,visibleRows-1)
                val firstCol = range.firstCol.coerceAtLeast(0)
                val lastCol = minOf(range.lastCol,visibleColumns-1)
                if (firstRow > lastRow || firstCol > lastCol) continue
                // Count *every* candidate check before evaluating. Counting only
                // matches allowed 256 rules x 2M blanks to traverse unboundedly.
                val visited = (lastRow - firstRow + 1).toLong() * (lastCol - firstCol + 1)
                val costPerCell = conditionalCost.coerceAtLeast(1L)
                require(visited <= (8_000_000L - conditionalChecks).coerceAtLeast(0L) / costPerCell) {
                    "Conditional formatting blank-cell evaluation exceeds budget"
                }
                conditionalChecks += visited * costPerCell
                for (r in firstRow..lastRow) for (c in firstCol..lastCol) {
                    if (occupied[r+1]?.contains(c) == true) continue
                    if (rule.expression?.matches(r,c,null,::lookup) != true) continue
                    val applied = XlsxConditionalFormatting.apply(styleTable.visuals[0],
                        r,c,null,conditional,scaleExtents=scaleExtents,lookup=::lookup)
                    val code = internStyle(0,applied)
                    if (code == 0) continue
                    val prior = styledRows[r]
                    val entries = if (prior != null && prior.size > c) prior else
                        prior?.copyOf(maxOf(c+1,prior.size*2).coerceAtMost(MAX_XLSX_COLUMNS)) ?: IntArray(c+1)
                    entries[c] = code
                    styledRows[r] = entries
                }
            }
        }

        // Trim trailing completely empty rows from the end of the worksheet
        while (outRows.isNotEmpty() && outRows.last().all { it.isBlank() } &&
            outRows.lastIndex !in styledRows && outRows.lastIndex !in rowHeights) {
            outRows.removeAt(outRows.size - 1)
        }
        return metadata()
    }
}
