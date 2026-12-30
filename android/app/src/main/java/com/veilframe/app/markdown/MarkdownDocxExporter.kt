package com.veilframe.app.markdown

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Clean offline OpenXML DOCX exporter for Markdown documents.
 * Produces valid, standard Microsoft Word (.docx) files without third-party dependencies,
 * faithfully translating Markdown structure and inline styling to Word OpenXML elements.
 */
object MarkdownDocxExporter {

    data class InlineRun(
        val text: String,
        val isBold: Boolean = false,
        val isItalic: Boolean = false,
        val isStrike: Boolean = false,
        val isCode: Boolean = false,
        val isLink: Boolean = false,
        val linkUrl: String? = null,
        val isMath: Boolean = false
    )

    private enum class TokenType {
        CODE, IMAGE, LINK, MATH, BOLD_ITALIC, BOLD, STRIKE, ITALIC
    }

    private val codeRegex = Regex("""`([^`\n]+)`""")
    private val imageRegex = Regex("""!\[([^\[\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)""")
    private val linkRegex = Regex("""\[([^\[\]]+)\]\(([^)\s]+)(?:\s+"[^"]*")?\)""")
    private val mathRegex = Regex("""(?<!\$)\$(?!\$)(.+?)(?<!\$)\$(?!\$)""")
    private val boldItalicRegex = Regex("""(?:\*\*\*|___)(.+?)(?:\*\*\*|___)""")
    private val boldRegex = Regex("""(?:\*\*|__)(.+?)(?:\*\*|__)""")
    private val strikeRegex = Regex("""~~(.+?)~~""")
    private val italicAsteriskRegex = Regex("""\*([^*\n]+?)\*""")
    private val italicUnderscoreRegex = Regex("""(?<=\s|^|[({\[])_([^_\n]+?)_(?=\s|$|[.,!?;:)}\]])""")

    private val tokens = listOf(
        TokenType.CODE to codeRegex, TokenType.IMAGE to imageRegex, TokenType.LINK to linkRegex,
        TokenType.MATH to mathRegex, TokenType.BOLD_ITALIC to boldItalicRegex,
        TokenType.BOLD to boldRegex, TokenType.STRIKE to strikeRegex,
        TokenType.ITALIC to italicAsteriskRegex, TokenType.ITALIC to italicUnderscoreRegex,
    )
    private val closingHashes = Regex("""\s+#+$""")
    private val illegalXml = Regex("""[\x00-\x08\x0B\x0C\x0E-\x1F\uFFFE\uFFFF]""")

    fun exportToDocx(markdownText: String, outputFile: File, title: String = "Document", checkpoint: () -> Unit = {}) {
        outputFile.parentFile?.mkdirs()
        val linkMap = mutableMapOf<String, String>()
        val getLinkId: (String) -> String = { url ->
            linkMap.getOrPut(url) { "rId${linkMap.size + 1}" }
        }

        ZipOutputStream(FileOutputStream(outputFile).buffered()).use { zos ->
            // 1. [Content_Types].xml
            writeEntry(zos, "[Content_Types].xml", buildContentTypesXml())

            // 2. _rels/.rels
            writeEntry(zos, "_rels/.rels", buildRelsXml())

            // Stream paragraphs directly to ZIP. Hyperlink IDs are assigned as we write.
            zos.putNextEntry(ZipEntry("word/document.xml"))
            val writer = zos.bufferedWriter()
            writeDocumentXml(markdownText, writer, getLinkId, checkpoint)
            writer.flush()
            zos.closeEntry()

            if (linkMap.isNotEmpty()) {
                val relsList = linkMap.map { (url, id) -> id to url }
                writeEntry(zos, "word/_rels/document.xml.rels", buildDocumentRelsXml(relsList))
            }
        }
    }

    private fun writeEntry(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun buildContentTypesXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

    private fun buildRelsXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

    private fun buildDocumentRelsXml(hyperlinks: List<Pair<String, String>>): String {
        val rels = hyperlinks.joinToString("\n") { (id, url) ->
            """  <Relationship Id="$id" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="${escapeXml(url)}" TargetMode="External"/>"""
        }
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$rels
</Relationships>"""
    }

    fun parseInline(
        input: String,
        isBold: Boolean = false,
        isItalic: Boolean = false,
        isStrike: Boolean = false,
        isCode: Boolean = false,
        isLink: Boolean = false,
        linkUrl: String? = null
    ): List<InlineRun> {
        val runs = ArrayList<InlineRun>()
        appendInline(input, InlineRun("", isBold, isItalic, isStrike, isCode, isLink, linkUrl), runs, 0)
        return runs
    }

    private fun appendInline(input: String, style: InlineRun, runs: MutableList<InlineRun>, depth: Int) {
        if (input.isEmpty()) return
        if (style.isCode || depth >= 32) {
            runs.add(style.copy(text = input))
            return
        }
        // Siblings share a cursor. Only nested markup consumes stack, and a
        // failed search is never retried on every remaining suffix.
        val next = tokens.map { it.second.find(input) }.toMutableList()
        var cursor = 0
        while (cursor < input.length) {
            var chosen = -1
            var best: MatchResult? = null
            for (index in tokens.indices) {
                val previous = next[index] ?: continue
                if (previous.range.first < cursor) next[index] = tokens[index].second.find(input, cursor)
                val candidate = next[index] ?: continue
                if (best == null || candidate.range.first < best.range.first ||
                    (candidate.range.first == best.range.first && candidate.range.last > best.range.last)) {
                    best = candidate
                    chosen = index
                }
            }
            val match = best ?: break
            if (cursor < match.range.first) runs.add(style.copy(text = input.substring(cursor, match.range.first)))
            val inner = match.groupValues[1]
            val nested = when (tokens[chosen].first) {
                TokenType.CODE -> style.copy(isCode = true)
                TokenType.IMAGE -> {
                    runs.add(InlineRun("[${inner.trim().ifEmpty { "Image" }}]", isItalic = true))
                    null
                }
                TokenType.LINK -> style.copy(isLink = true, linkUrl = match.groupValues[2])
                TokenType.MATH -> {
                    runs.add(InlineRun(inner, isItalic = true, isMath = true))
                    null
                }
                TokenType.BOLD_ITALIC -> style.copy(isBold = true, isItalic = true)
                TokenType.BOLD -> style.copy(isBold = true)
                TokenType.STRIKE -> style.copy(isStrike = true)
                TokenType.ITALIC -> style.copy(isItalic = true)
            }
            if (nested != null) appendInline(inner, nested, runs, depth + 1)
            cursor = match.range.last + 1
        }
        if (cursor < input.length) runs.add(style.copy(text = input.substring(cursor)))
    }

    private fun writeDocumentXml(
        markdown: String, bodyContent: java.io.Writer, getLinkId: (String) -> String, checkpoint: () -> Unit
    ) {
        bodyContent.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <w:body>""")
        val lines = markdown.lines()
        var i = 0
        var inCodeBlock = false
        var codeBlockLang = ""
        val codeBuffer = mutableListOf<String>()

        while (i < lines.size) {
            checkpoint()
            val rawLine = lines[i]
            val line = rawLine.trimEnd()
            val trimmedLine = line.trim()

            // 1. Fenced Code Block
            if (trimmedLine.startsWith("```")) {
                if (inCodeBlock) {
                    if (codeBlockLang == "mermaid") {
                        bodyContent.append(buildMermaidBlockXml(codeBuffer))
                    } else {
                        bodyContent.append(buildCodeBlockXml(codeBuffer))
                    }
                    codeBuffer.clear()
                    inCodeBlock = false
                    codeBlockLang = ""
                } else {
                    inCodeBlock = true
                    codeBlockLang = trimmedLine.removePrefix("```").trim().lowercase()
                }
                i++
                continue
            }

            if (inCodeBlock) {
                codeBuffer.add(rawLine)
                i++
                continue
            }

            // 2. Display LaTeX Math ($$ ... $$)
            if (trimmedLine.startsWith("$$")) {
                val first = trimmedLine.removePrefix("$$")
                if (first.endsWith("$$")) {
                    bodyContent.append(buildDisplayMathXml(first.removeSuffix("$$")))
                    i++
                    continue
                }
                val end = (i + 1 until lines.size).firstOrNull { lines[it].trimEnd().endsWith("$$") }
                if (end != null) {
                    val formula = buildString {
                        appendLine(first)
                        for (row in i + 1 until end) appendLine(lines[row])
                        append(lines[end].trimEnd().removeSuffix("$$"))
                    }
                    bodyContent.append(buildDisplayMathXml(formula))
                    i = end + 1
                    continue
                }
                // An unmatched delimiter is literal text, not the start of a formula through EOF.
            }

            // 3. Blank line
            if (trimmedLine.isBlank()) {
                i++
                continue
            }

            // 3. Table detection
            if (trimmedLine.contains("|") && i + 1 < lines.size && isTableDelimiter(lines[i + 1])) {
                val headerLine = trimmedLine
                val delimiterLine = lines[i + 1].trim()
                val headers = splitTableRow(headerLine)
                val alignments = splitTableRow(delimiterLine).map { parseAlignment(it) }
                val dataRows = mutableListOf<List<String>>()

                i += 2
                while (i < lines.size) {
                    val rowLine = lines[i].trim()
                    if (rowLine.isBlank() || !rowLine.contains("|")) break
                    dataRows.add(splitTableRow(rowLine))
                    i++
                }

                writeTableXml(bodyContent, headers, alignments, dataRows, getLinkId, checkpoint)
                continue
            }

            // 4. Headings
            when {
                trimmedLine.startsWith("# ") -> {
                    val text = trimmedLine.removePrefix("# ").replace(closingHashes, "").trim()
                    val runs = parseInline(text, isBold = true)
                    bodyContent.append(buildParagraphXml(runs, fontSizeHalfPts = 40, baseBold = true, spaceBefore = 280, spaceAfter = 120, getLinkId = getLinkId))
                    i++
                }
                trimmedLine.startsWith("## ") -> {
                    val text = trimmedLine.removePrefix("## ").replace(closingHashes, "").trim()
                    val runs = parseInline(text, isBold = true)
                    bodyContent.append(buildParagraphXml(runs, fontSizeHalfPts = 32, baseBold = true, spaceBefore = 220, spaceAfter = 100, getLinkId = getLinkId))
                    i++
                }
                trimmedLine.startsWith("### ") -> {
                    val text = trimmedLine.removePrefix("### ").replace(closingHashes, "").trim()
                    val runs = parseInline(text, isBold = true)
                    bodyContent.append(buildParagraphXml(runs, fontSizeHalfPts = 26, baseBold = true, spaceBefore = 180, spaceAfter = 80, getLinkId = getLinkId))
                    i++
                }
                trimmedLine.startsWith("#### ") -> {
                    val text = trimmedLine.removePrefix("#### ").replace(closingHashes, "").trim()
                    val runs = parseInline(text, isBold = true)
                    bodyContent.append(buildParagraphXml(runs, fontSizeHalfPts = 24, baseBold = true, spaceBefore = 140, spaceAfter = 60, getLinkId = getLinkId))
                    i++
                }
                trimmedLine.startsWith("##### ") -> {
                    val text = trimmedLine.removePrefix("##### ").replace(closingHashes, "").trim()
                    val runs = parseInline(text, isBold = true)
                    bodyContent.append(buildParagraphXml(runs, fontSizeHalfPts = 22, baseBold = true, spaceBefore = 100, spaceAfter = 40, getLinkId = getLinkId))
                    i++
                }
                trimmedLine.startsWith("###### ") -> {
                    val text = trimmedLine.removePrefix("###### ").replace(closingHashes, "").trim()
                    val runs = parseInline(text, isBold = true)
                    bodyContent.append(buildParagraphXml(runs, fontSizeHalfPts = 20, baseBold = true, spaceBefore = 80, spaceAfter = 40, colorHex = "57606A", getLinkId = getLinkId))
                    i++
                }

                // 5. Horizontal rule: ---, ***, ___
                trimmedLine.matches(Regex("""^(?:-{3,}|\*{3,}|_{3,})$""")) -> {
                    bodyContent.append("""
    <w:p>
      <w:pPr>
        <w:pBdr>
          <w:bottom w:val="single" w:sz="6" w:space="4" w:color="D0D7DE"/>
        </w:pBdr>
        <w:spacing w:before="160" w:after="160"/>
      </w:pPr>
    </w:p>""")
                    i++
                }

                // 6. Blockquote or Callout/Alert: >
                trimmedLine.startsWith(">") -> {
                    val rawQuote = trimmedLine.removePrefix(">").trim()
                    val alertMatch = Regex("""^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\]\s*(.*)$""", RegexOption.IGNORE_CASE).find(rawQuote)
                    if (alertMatch != null) {
                        val alertType = alertMatch.groupValues[1].uppercase()
                        val alertBody = alertMatch.groupValues[2]
                        val (borderCol, fillCol, labelCol) = when (alertType) {
                            "TIP" -> Triple("1A7F37", "F0FDF4", "15803D")
                            "IMPORTANT" -> Triple("8250DF", "FAF5FF", "7E22CE")
                            "WARNING" -> Triple("9A6700", "FFFBEB", "B45309")
                            "CAUTION" -> Triple("CF222E", "FEF2F2", "B91C1C")
                            else -> Triple("0969DA", "F0F9FF", "0369A1")
                        }
                        val runs = listOf(InlineRun("[$alertType] ", isBold = true)) + parseInline(alertBody)
                        bodyContent.append(buildParagraphXml(
                            runs = runs,
                            fontSizeHalfPts = 21,
                            spaceBefore = 80,
                            spaceAfter = 80,
                            colorHex = labelCol,
                            borderLeftHex = borderCol,
                            shdFillHex = fillCol,
                            indentLeftDxa = 360,
                            getLinkId = getLinkId
                        ))
                    } else {
                        val runs = parseInline(rawQuote, isItalic = true)
                        bodyContent.append(buildParagraphXml(
                            runs = runs,
                            fontSizeHalfPts = 22,
                            baseItalic = true,
                            spaceBefore = 60,
                            spaceAfter = 80,
                            colorHex = "57606A",
                            borderLeftHex = "007ACC",
                            shdFillHex = "F8FAFC",
                            indentLeftDxa = 360,
                            getLinkId = getLinkId
                        ))
                    }
                    i++
                }

                // 7. Task list item: - [ ] or - [x]
                trimmedLine.matches(Regex("""^[-*+]\s+\[([ xX])\]\s*(.*)$""")) -> {
                    val match = Regex("""^[-*+]\s+\[([ xX])\]\s*(.*)$""").find(trimmedLine)!!
                    val isChecked = match.groupValues[1].equals("x", ignoreCase = true)
                    val box = if (isChecked) "☑ " else "☐ "
                    val taskText = match.groupValues[2]
                    val leadingSpaces = line.takeWhile { it == ' ' }.length
                    val indentDxa = 480 + (leadingSpaces / 2) * 240
                    val runs = mutableListOf(InlineRun(box, isBold = true))
                    runs.addAll(parseInline(taskText))
                    bodyContent.append(buildParagraphXml(
                        runs = runs,
                        fontSizeHalfPts = 22,
                        spaceBefore = 40,
                        spaceAfter = 80,
                        indentLeftDxa = indentDxa,
                        hangingDxa = 240,
                        getLinkId = getLinkId
                    ))
                    i++
                }

                // 8. Numbered list: 1. Item
                trimmedLine.matches(Regex("""^(\d+)\.\s+(.*)$""")) -> {
                    val match = Regex("""^(\d+)\.\s+(.*)$""").find(trimmedLine)!!
                    val num = match.groupValues[1]
                    val itemText = match.groupValues[2]
                    val leadingSpaces = line.takeWhile { it == ' ' }.length
                    val indentDxa = 480 + (leadingSpaces / 2) * 240
                    val runs = mutableListOf(InlineRun("$num. ", isBold = true))
                    runs.addAll(parseInline(itemText))
                    bodyContent.append(buildParagraphXml(
                        runs = runs,
                        fontSizeHalfPts = 22,
                        spaceBefore = 40,
                        spaceAfter = 80,
                        indentLeftDxa = indentDxa,
                        hangingDxa = 240,
                        getLinkId = getLinkId
                    ))
                    i++
                }

                // 9. Bullet list: - Item or * Item or + Item
                trimmedLine.startsWith("- ") || trimmedLine.startsWith("* ") || trimmedLine.startsWith("+ ") -> {
                    val bulletText = trimmedLine.substring(2).trim()
                    val leadingSpaces = line.takeWhile { it == ' ' }.length
                    val indentDxa = 480 + (leadingSpaces / 2) * 240
                    val runs = mutableListOf(InlineRun("• "))
                    runs.addAll(parseInline(bulletText))
                    bodyContent.append(buildParagraphXml(
                        runs = runs,
                        fontSizeHalfPts = 22,
                        spaceBefore = 40,
                        spaceAfter = 80,
                        indentLeftDxa = indentDxa,
                        hangingDxa = 240,
                        getLinkId = getLinkId
                    ))
                    i++
                }

                // 10. Standard paragraph
                else -> {
                    val cleanLine = stripHtmlTags(trimmedLine)
                    if (cleanLine.isNotBlank()) {
                        val runs = parseInline(cleanLine)
                        bodyContent.append(buildParagraphXml(
                            runs = runs,
                            fontSizeHalfPts = 22,
                            spaceBefore = 0,
                            spaceAfter = 120,
                            getLinkId = getLinkId
                        ))
                    }
                    i++
                }
            }
        }

        if (inCodeBlock && codeBuffer.isNotEmpty()) {
            bodyContent.append(buildCodeBlockXml(codeBuffer))
            codeBuffer.clear()
        }

        bodyContent.append("""
    <w:sectPr>
      <w:pgSz w:w="11906" w:h="16838"/>
      <w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="720" w:footer="720" w:gutter="0"/>
    </w:sectPr>
  </w:body>
</w:document>""")
    }

    private fun buildParagraphXml(
        runs: List<InlineRun>,
        fontSizeHalfPts: Int = 22,
        baseBold: Boolean = false,
        baseItalic: Boolean = false,
        spaceBefore: Int = 0,
        spaceAfter: Int = 120,
        colorHex: String? = null,
        borderBottomHex: String? = null,
        borderLeftHex: String? = null,
        shdFillHex: String? = null,
        indentLeftDxa: Int = 0,
        hangingDxa: Int = 0,
        align: String = "left",
        getLinkId: ((String) -> String)? = null
    ): String {
        val pPr = StringBuilder()
        pPr.append("<w:pPr>")
        if (align != "left") {
            pPr.append("<w:jc w:val=\"$align\"/>")
        }
        pPr.append("<w:spacing w:before=\"$spaceBefore\" w:after=\"$spaceAfter\" w:line=\"276\" w:lineRule=\"auto\"/>")

        if (borderBottomHex != null || borderLeftHex != null) {
            pPr.append("<w:pBdr>")
            if (borderLeftHex != null) {
                pPr.append("<w:left w:val=\"single\" w:sz=\"24\" w:space=\"12\" w:color=\"$borderLeftHex\"/>")
            }
            if (borderBottomHex != null) {
                pPr.append("<w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"4\" w:color=\"$borderBottomHex\"/>")
            }
            pPr.append("</w:pBdr>")
        }
        if (shdFillHex != null) {
            pPr.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"$shdFillHex\"/>")
        }

        if (indentLeftDxa > 0) {
            if (hangingDxa > 0) {
                pPr.append("<w:ind w:left=\"$indentLeftDxa\" w:hanging=\"$hangingDxa\"/>")
            } else {
                pPr.append("<w:ind w:left=\"$indentLeftDxa\"/>")
            }
        }
        pPr.append("</w:pPr>")

        val runsXml = StringBuilder()
        for (run in runs) {
            if (run.text.isEmpty()) continue

            val runPr = StringBuilder()
            val isB = run.isBold || baseBold
            val isI = run.isItalic || baseItalic

            if (isB) runPr.append("<w:b/>")
            if (isI) runPr.append("<w:i/>")
            if (run.isStrike) runPr.append("<w:strike/>")

            if (run.isMath) {
                runPr.append("<w:rFonts w:ascii=\"Cambria Math\" w:hAnsi=\"Cambria Math\"/>")
                runPr.append("<w:i/>")
                runPr.append("<w:sz w:val=\"21\"/>")
                runPr.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F1F5F9\"/>")
                runPr.append("<w:color w:val=\"1E293B\"/>")
            } else if (run.isCode) {
                runPr.append("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\"/>")
                runPr.append("<w:sz w:val=\"20\"/>")
                runPr.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"EFF1F3\"/>")
                runPr.append("<w:color w:val=\"CF222E\"/>")
            } else {
                runPr.append("<w:sz w:val=\"$fontSizeHalfPts\"/>")
                if (run.isLink) {
                    runPr.append("<w:color w:val=\"0969DA\"/><w:u w:val=\"single\"/>")
                } else if (colorHex != null) {
                    runPr.append("<w:color w:val=\"$colorHex\"/>")
                }
            }

            val rContent = if (runPr.isNotEmpty()) {
                "<w:r><w:rPr>$runPr</w:rPr><w:t xml:space=\"preserve\">${escapeXml(run.text)}</w:t></w:r>"
            } else {
                "<w:r><w:t xml:space=\"preserve\">${escapeXml(run.text)}</w:t></w:r>"
            }

            if (run.isLink && !run.linkUrl.isNullOrBlank() && getLinkId != null) {
                val linkId = getLinkId(run.linkUrl)
                runsXml.append("<w:hyperlink r:id=\"$linkId\" w:history=\"1\">$rContent</w:hyperlink>")
            } else {
                runsXml.append(rContent)
            }
        }

        return """
    <w:p>
      $pPr
      $runsXml
    </w:p>"""
    }


    private fun buildDisplayMathXml(mathFormula: String): String {
        val escaped = escapeXml(mathFormula.trim())
        return """
    <w:p>
      <w:pPr>
        <w:jc w:val="center"/>
        <w:spacing w:before="160" w:after="160" w:line="260" w:lineRule="auto"/>
        <w:pBdr>
          <w:top w:val="single" w:sz="4" w:space="8" w:color="CBD5E1"/>
          <w:bottom w:val="single" w:sz="4" w:space="8" w:color="CBD5E1"/>
        </w:pBdr>
        <w:shd w:val="clear" w:color="auto" w:fill="F8FAFC"/>
        <w:ind w:left="400" w:right="400"/>
      </w:pPr>
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Cambria Math" w:hAnsi="Cambria Math"/>
          <w:i/>
          <w:sz w:val="23"/>
          <w:color w:val="0F172A"/>
        </w:rPr>
        <w:t xml:space="preserve">$escaped</w:t>
      </w:r>
    </w:p>"""
    }

    private fun buildMermaidBlockXml(diagramLines: List<String>): String {
        val sb = StringBuilder()
        sb.append("""
    <w:p>
      <w:pPr>
        <w:spacing w:before="140" w:after="40"/>
        <w:pBdr>
          <w:left w:val="single" w:sz="24" w:space="12" w:color="7C3AED"/>
        </w:pBdr>
        <w:shd w:val="clear" w:color="auto" w:fill="F5F3FF"/>
        <w:ind w:left="240" w:right="240"/>
      </w:pPr>
      <w:r>
        <w:rPr>
          <w:b/>
          <w:sz w:val="18"/>
          <w:color w:val="6D28D9"/>
        </w:rPr>
        <w:t xml:space="preserve">[Mermaid Diagram Architecture]</w:t>
      </w:r>
    </w:p>
    <w:p>
      <w:pPr>
        <w:spacing w:before="40" w:after="140" w:line="240" w:lineRule="auto"/>
        <w:pBdr>
          <w:left w:val="single" w:sz="24" w:space="12" w:color="7C3AED"/>
        </w:pBdr>
        <w:shd w:val="clear" w:color="auto" w:fill="F5F3FF"/>
        <w:ind w:left="240" w:right="240"/>
      </w:pPr>""")
        for ((index, codeLine) in diagramLines.withIndex()) {
            val escaped = escapeXml(codeLine)
            sb.append("""
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/>
          <w:sz w:val="18"/>
          <w:color w:val="4C1D95"/>
        </w:rPr>
        <w:t xml:space="preserve">$escaped</w:t>
      </w:r>""")
            if (index < diagramLines.size - 1) {
                sb.append("<w:r><w:br/></w:r>")
            }
        }
        sb.append("\n    </w:p>")
        return sb.toString()
    }

    private fun buildCodeBlockXml(codeLines: List<String>): String {
        val sb = StringBuilder()
        sb.append("""
    <w:p>
      <w:pPr>
        <w:spacing w:before="120" w:after="120" w:line="240" w:lineRule="auto"/>
        <w:pBdr>
          <w:left w:val="single" w:sz="18" w:space="12" w:color="007ACC"/>
        </w:pBdr>
        <w:shd w:val="clear" w:color="auto" w:fill="F6F8FA"/>
        <w:ind w:left="240" w:right="240"/>
      </w:pPr>""")

        for ((index, rawLine) in codeLines.withIndex()) {
            val escaped = escapeXml(rawLine)
            sb.append("""
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/>
          <w:sz w:val="19"/>
          <w:color w:val="24292F"/>
        </w:rPr>
        <w:t xml:space="preserve">$escaped</w:t>
      </w:r>""")
            if (index < codeLines.size - 1) {
                sb.append("<w:r><w:br/></w:r>")
            }
        }
        sb.append("\n    </w:p>")
        return sb.toString()
    }

    private fun isTableDelimiter(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.contains("-") || !trimmed.contains("|")) return false
        val cells = splitTableRow(trimmed)
        if (cells.isEmpty()) return false
        return cells.all { it.matches(Regex("""^:?-+:?$""")) }
    }

    private fun splitTableRow(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|")) s = s.substring(0, s.length - 1)
        return s.split("|").map { it.trim() }
    }

    private fun parseAlignment(cell: String): String {
        val trimmed = cell.trim()
        val startsWithColon = trimmed.startsWith(":")
        val endsWithColon = trimmed.endsWith(":")
        return when {
            startsWithColon && endsWithColon -> "center"
            endsWithColon -> "right"
            else -> "left"
        }
    }

    private fun writeTableXml(
        sb: java.io.Writer,
        headers: List<String>,
        alignments: List<String>,
        rows: List<List<String>>,
        getLinkId: (String) -> String,
        checkpoint: () -> Unit,
    ) {
        val maxRowCols = rows.maxOfOrNull { it.size } ?: 0
        val numCols = maxOf(headers.size, maxRowCols).coerceAtLeast(1)
        sb.append("""
    <w:tbl>
      <w:tblPr>
        <w:tblStyle w:val="TableGrid"/>
        <w:tblW w:w="0" w:type="auto"/>
        <w:tblBorders>
          <w:top w:val="single" w:sz="6" w:space="0" w:color="D0D7DE"/>
          <w:left w:val="single" w:sz="6" w:space="0" w:color="D0D7DE"/>
          <w:bottom w:val="single" w:sz="6" w:space="0" w:color="D0D7DE"/>
          <w:right w:val="single" w:sz="6" w:space="0" w:color="D0D7DE"/>
          <w:insideH w:val="single" w:sz="4" w:space="0" w:color="E1E4E8"/>
          <w:insideV w:val="single" w:sz="4" w:space="0" w:color="E1E4E8"/>
        </w:tblBorders>
        <w:tblCellMar>
          <w:top w:w="120" w:type="dxa"/>
          <w:bottom w:w="120" w:type="dxa"/>
          <w:left w:w="160" w:type="dxa"/>
          <w:right w:w="160" w:type="dxa"/>
        </w:tblCellMar>
      </w:tblPr>""")

        // Header row
        sb.append("""
      <w:tr>
        <w:trPr><w:tblHeader/></w:trPr>""")
        for (c in 0 until numCols) {
            val text = headers.getOrElse(c) { "" }
            val align = alignments.getOrElse(c) { "left" }
            val runs = parseInline(text)
            val pXml = buildParagraphXml(
                runs = runs,
                fontSizeHalfPts = 20,
                baseBold = true,
                spaceBefore = 60,
                spaceAfter = 60,
                align = align,
                getLinkId = getLinkId
            )
            sb.append("""
        <w:tc>
          <w:tcPr>
            <w:shd w:val="clear" w:color="auto" w:fill="F6F8FA"/>
          </w:tcPr>
          $pXml
        </w:tc>""")
        }
        sb.append("\n      </w:tr>")

        // Data rows
        for (row in rows) {
            checkpoint()
            sb.append("\n      <w:tr>")
            for (c in 0 until numCols) {
                val text = row.getOrElse(c) { "" }
                val align = alignments.getOrElse(c) { "left" }
                val runs = parseInline(text)
                val pXml = buildParagraphXml(
                    runs = runs,
                    fontSizeHalfPts = 20,
                    spaceBefore = 40,
                    spaceAfter = 40,
                    align = align,
                    getLinkId = getLinkId
                )
                sb.append("""
        <w:tc>
          $pXml
        </w:tc>""")
            }
            sb.append("\n      </w:tr>")
        }

        sb.append("\n    </w:tbl>")
        sb.append("""
    <w:p>
      <w:pPr><w:spacing w:before="0" w:after="80"/></w:pPr>
    </w:p>""")
    }

    // Keep inline code, comparisons and generic types intact. Only remove
    // recognized HTML formatting tags outside Markdown code spans.
    private val htmlFormatting = Regex(
        """`[^`\n]+`|</?(?:p|div|span|strong|em|b|i|u|s|br|sup|sub|small|mark|code|pre)(?:\s+[^<>]*)?/?>|&nbsp;""",
        RegexOption.IGNORE_CASE
    )

    private fun stripHtmlTags(input: String): String = htmlFormatting.replace(input) {
        when {
            it.value.startsWith("`") -> it.value
            it.value.startsWith("&") -> " "
            else -> ""
        }
    }

    private fun escapeXml(input: String): String {
        return illegalXml.replace(input, "\uFFFD").replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
