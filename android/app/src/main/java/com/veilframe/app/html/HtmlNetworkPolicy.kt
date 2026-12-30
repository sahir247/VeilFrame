package com.veilframe.app.html

import java.net.URI

internal data class ExternalNetworkInfo(
    val hosts: List<String> = emptyList(),
    val hostsOverflow: Boolean = false,
    val totalDetectedHosts: Int = hosts.size,
    val hasDynamicRequests: Boolean = false,
    val hasInsecureHttp: Boolean = false,
    val missingFiles: List<String> = emptyList(),
    val missingFilesOverflow: Boolean = false,
    val ambiguousBasenames: Set<String> = emptySet(),
) {
    val needed: Boolean get() = hosts.isNotEmpty() || hasDynamicRequests

    fun summary(): String {
        val hostPart = if (hostsOverflow) {
            val extra = (totalDetectedHosts - hosts.size).coerceAtLeast(1)
            hosts.joinToString(", ") + " (+$extra more detected)"
        } else {
            hosts.joinToString(", ")
        }
        return when {
            hosts.isNotEmpty() && hasDynamicRequests -> "$hostPart (+ dynamic script requests)"
            hosts.isNotEmpty() -> hostPart
            hasDynamicRequests -> "Dynamic script network requests (fetch / XHR / WebSocket)"
            else -> ""
        }
    }
}

/**
 * Linear-time static scan for external subresource or script network requirements.
 * Plain clickable hyperlinks (`<a href>`, `<area href>`) and `data:`/`blob:` URIs do not count.
 */
internal object HtmlNetworkPolicy {
    private const val MAX_HOSTS = 10

    private val NON_FETCH_LINK_RELS = setOf(
        "canonical", "alternate", "prev", "next", "first", "last",
        "license", "author", "help", "bookmark", "tag", "external", "noopener", "noreferrer",
    )
    private val URL_BEARING_TAGS = setOf(
        "link", "img", "source", "iframe", "audio", "video", "track",
        "embed", "input", "object", "meta", "image", "use", "feimage",
    )

    private val WS_SPLIT_REGEX = Regex("\\s+")
    private val ATTR_REGEX = Regex("""([a-zA-Z_:][a-zA-Z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val CSS_URL_REGEX = Regex("""(?i)\burl\s*\(\s*["']?([^"')]+)["']?\s*\)""")
    private val CSS_IMPORT_REGEX = Regex("""(?i)@import\s+(?:url\s*\(\s*)?["']([^"']+)["']""")
    private val META_REFRESH_URL_REGEX = Regex("""(?i)\burl\s*=\s*["']?([^"';\s]+)""")
    private val JS_DYNAMIC_REGEX = Regex(
        """\b(?:fetch\s*\(|new\s+XMLHttpRequest\b|XMLHttpRequest\s*\(|new\s+WebSocket\b|new\s+EventSource\b|sendBeacon\s*\()"""
    )
    private val JS_URL_LITERAL_REGEX = Regex("""["'`]((?:https?:)?//[a-zA-Z0-9.-]+(?::\d+)?(?:/[^"'`\s]*)?)["'`]""")
    private val JS_IMPORT = Regex("""\b(?:import\s*(?:\(\s*)?|from\s*)["'`]([^"'`\r\n]+)["'`]""")
    private val JS_FETCH_LITERAL = Regex("""fetch\s*\(\s*["']([^"']+)["']\s*[,)]""")

    private fun scanCss(css: String, record: (String) -> Unit) {
        fun scan(part: String) {
            for (m in CSS_IMPORT_REGEX.findAll(part)) record(m.groupValues[1])
            for (m in CSS_URL_REGEX.findAll(part)) record(m.groupValues[1])
        }
        var start = 0
        while (true) {
            val comment = css.indexOf("/*", start)
            if (comment < 0) break
            scan(css.substring(start, comment))
            val end = css.indexOf("*/", comment + 2)
            if (end < 0) return
            start = end + 2
        }
        scan(css.substring(start))
    }

    private fun scanJs(js: String, record: (String) -> Unit): Boolean {
        var dynamic = false
        for (call in JS_DYNAMIC_REGEX.findAll(js)) {
            val literal = JS_FETCH_LITERAL.matchAt(js, call.range.first)?.groupValues?.get(1)
            if (literal == null) dynamic = true else record(literal)
        }
        if (dynamic) for (m in JS_URL_LITERAL_REGEX.findAll(js)) record(m.groupValues[1])
        for (m in JS_IMPORT.findAll(js)) record(m.groupValues[1])
        return dynamic
    }

    internal fun scanLinked(resource: HtmlDocument.Resource, record: (String) -> Unit): Boolean {
        when (resource.mime) {
            "text/css" -> scanCss(resource.bytes.toString(Charsets.UTF_8), record)
            "text/javascript" -> return scanJs(resource.bytes.toString(Charsets.UTF_8), record)
        }
        return false
    }

    fun detect(document: HtmlDocument): ExternalNetworkInfo {
        val hosts = linkedSetOf<String>()
        val allHostsSeen = linkedSetOf<String>()
        var dynamic = false
        var insecureHttp = false

        val missing = linkedSetOf<String>()
        var missingOverflow = false
        val pathsByBasename = linkedMapOf<String, MutableSet<String>>()
        fun record(raw: String, owner: String) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return
            // Avoid copying large embedded data URLs just to inspect their scheme.
            val lower = trimmed.take(12).lowercase()
            if (lower.startsWith("data:") || lower.startsWith("blob:") ||
                lower.startsWith("about:") || lower.startsWith("javascript:") ||
                lower.startsWith("mailto:") || lower.startsWith("tel:") ||
                lower.startsWith("file:") || lower.startsWith("content:")
            ) return
            val normalized = when {
                lower.startsWith("https://") -> trimmed
                lower.startsWith("http://") -> {
                    insecureHttp = true
                    trimmed
                }
                lower.startsWith("//") && trimmed.length > 2 && trimmed[2] != '/' -> "https:$trimmed"
                else -> {
                    val path = HtmlLinkedFiles.path(trimmed, owner) ?: return
                    val base = path.substringAfterLast('/')
                    pathsByBasename.getOrPut(base) { linkedSetOf() }.add(path)
                    if (path !in document.resources) {
                        val isUnambiguousFlat = document.resources[base]?.flat == true &&
                            (pathsByBasename[base]?.size ?: 0) <= 1
                        if (!isUnambiguousFlat) {
                            if (missing.size < HtmlLinkedFiles.MAX_FILES) {
                                missing.add(path)
                            } else {
                                missingOverflow = true
                            }
                        }
                    }
                    return
                }
            }
            val host = extractHost(normalized) ?: return
            if (host.endsWith(".invalid")) return
            allHostsSeen.add(host)
            if (hosts.size < MAX_HOSTS) hosts.add(host)
        }

        fun recordUrl(raw: String) = record(raw, "")
        fun recordSrcset(raw: String) {
            // A data URI can itself contain commas. Treat the URL as a non-space token.
            var i = 0
            while (i < raw.length) {
                if (raw[i].isWhitespace() || raw[i] == ',') { i++; continue }
                val start = i
                while (i < raw.length && !raw[i].isWhitespace()) i++
                val token = raw.substring(start, i)
                recordUrl(token.trimEnd(','))
                if (!token.endsWith(',')) while (i < raw.length && raw[i] != ',') i++
            }
        }

        val html = document.markup
        var i = 0
        val len = html.length
        while (i < len) {
            val lt = html.indexOf('<', i)
            if (lt < 0) break
            if (html.startsWith("<!--", lt)) {
                val end = html.indexOf("-->", lt + 4)
                i = if (end < 0) len else end + 3
                continue
            }
            val gt = findTagEnd(html, lt + 1)
            if (gt < 0) break
            val header = html.substring(lt + 1, gt)
            val isClosing = header.startsWith("/")
            val tagNameEnd = header.indexOfFirst { it.isWhitespace() || it == '/' }
            val tagName = (if (tagNameEnd < 0) header else header.substring(0, tagNameEnd)).lowercase()
            i = gt + 1
            if (isClosing || tagName.isEmpty() || tagName.startsWith("!") || tagName.startsWith("?")) continue

            if (tagName == "script") {
                val attrs = if (tagNameEnd < 0) "" else header.substring(tagNameEnd)
                var hasSrc = false
                for (m in ATTR_REGEX.findAll(attrs)) {
                    if (m.groupValues[1].equals("src", ignoreCase = true)) {
                        hasSrc = true
                        recordUrl(attrValue(m))
                    }
                }
                if (!header.trimEnd().endsWith("/")) {
                    val close = html.indexOf("</script", i, ignoreCase = true)
                    val bodyEnd = if (close < 0) len else close
                    if (!hasSrc && scanJs(html.substring(i, bodyEnd), ::recordUrl)) dynamic = true
                    i = if (close < 0) len else {
                        val closeGt = html.indexOf('>', close)
                        if (closeGt < 0) len else closeGt + 1
                    }
                }
                continue
            }

            if (tagName == "style") {
                if (!header.trimEnd().endsWith("/")) {
                    val close = html.indexOf("</style", i, ignoreCase = true)
                    val bodyEnd = if (close < 0) len else close
                    scanCss(html.substring(i, bodyEnd), ::recordUrl)
                    i = if (close < 0) len else {
                        val closeGt = html.indexOf('>', close)
                        if (closeGt < 0) len else closeGt + 1
                    }
                }
                continue
            }

            if (tagNameEnd < 0) continue
            val rawAttrs = header.substring(tagNameEnd)
            val mayHaveStyle = rawAttrs.contains("style", ignoreCase = true)
            if (tagName !in URL_BEARING_TAGS && !mayHaveStyle) continue
            val attrs = parseAttrs(rawAttrs)
            attrs["style"]?.let { scanCss(it, ::recordUrl) }
            when (tagName) {
                "a", "area" -> Unit
                "link" -> {
                    val relTokens = attrs["rel"].orEmpty().lowercase().split(WS_SPLIT_REGEX).filter { it.isNotEmpty() }
                    val isNonFetch = relTokens.isNotEmpty() && relTokens.all { it in NON_FETCH_LINK_RELS }
                    if (!isNonFetch) attrs["href"]?.let(::recordUrl)
                }
                "img" -> {
                    attrs["src"]?.let(::recordUrl)
                    attrs["srcset"]?.let(::recordSrcset)
                }
                "source" -> {
                    attrs["src"]?.let(::recordUrl)
                    attrs["srcset"]?.let(::recordSrcset)
                }
                "iframe", "audio", "video", "track", "embed", "input" -> {
                    attrs["src"]?.let(::recordUrl)
                    attrs["poster"]?.let(::recordUrl)
                }
                "object" -> {
                    attrs["data"]?.let(::recordUrl)
                }
                "meta" -> {
                    if (attrs["http-equiv"]?.equals("refresh", ignoreCase = true) == true) {
                        val content = attrs["content"].orEmpty()
                        META_REFRESH_URL_REGEX.find(content)?.groupValues?.get(1)?.let(::recordUrl)
                    }
                }
                "image", "use", "feimage" -> {
                    attrs["href"]?.let(::recordUrl)
                    attrs["xlink:href"]?.let(::recordUrl)
                }
            }
        }

        for ((owner, resource) in document.resources) {
            if (scanLinked(resource) { record(it, owner) }) dynamic = true
        }

        val ambiguousBasenames = pathsByBasename
            .filterValues { it.size > 1 }
            .keys
            .toSet()
        // Re-flag any missing path whose basename became ambiguous after scanning later elements.
        for (base in ambiguousBasenames) {
            if (document.resources[base]?.flat == true) {
                for (path in pathsByBasename[base].orEmpty()) {
                    if (path !in document.resources) {
                        if (missing.size < HtmlLinkedFiles.MAX_FILES) {
                            missing.add(path)
                        } else {
                            missingOverflow = true
                        }
                    }
                }
            }
        }
        return ExternalNetworkInfo(
            hosts = hosts.toList(),
            hostsOverflow = allHostsSeen.size > hosts.size,
            totalDetectedHosts = allHostsSeen.size,
            hasDynamicRequests = dynamic,
            hasInsecureHttp = insecureHttp,
            missingFiles = missing.toList(),
            missingFilesOverflow = missingOverflow,
            ambiguousBasenames = ambiguousBasenames,
        )
    }

    private fun findTagEnd(html: String, start: Int): Int {
        var quote: Char = 0.toChar()
        var idx = start
        while (idx < html.length) {
            val ch = html[idx]
            if (quote != 0.toChar()) {
                if (ch == quote) quote = 0.toChar()
            } else when (ch) {
                '"', '\'' -> quote = ch
                '>' -> return idx
            }
            idx++
        }
        return -1
    }

    private fun attrValue(match: MatchResult): String =
        match.groupValues[2].ifEmpty { match.groupValues[3].ifEmpty { match.groupValues[4] } }

    private fun parseAttrs(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (m in ATTR_REGEX.findAll(raw)) {
            map[m.groupValues[1].lowercase()] = attrValue(m)
        }
        return map
    }

    private fun extractHost(url: String): String? = try {
        URI(url).host?.trimEnd('.')?.lowercase()?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        val afterScheme = url.substringAfter("://", "")
        afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@').substringBefore(':').trimEnd('.').lowercase()
            .takeIf { it.isNotEmpty() && !it.contains(' ') }
    }
}
