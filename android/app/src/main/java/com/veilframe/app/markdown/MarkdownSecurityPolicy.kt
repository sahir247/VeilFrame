package com.veilframe.app.markdown

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.core.net.toUri

/**
 * Defensive security policy enforcing least-privilege for the Markdown WebView:
 * - Disables file and content scheme access (assets are served via secure virtual origin)
 * - Intercepts all external web navigation and launches in Android browser
 * - Sanitizes dangerous HTML constructs from untrusted user documents
 */
object MarkdownSecurityPolicy {

    private val DANGEROUS_CONTAINER_PATTERN = Regex(
        "(?is)<(script|iframe|object|embed|form|style|svg|math|template|textarea|title|noscript|base|meta|link|applet|frame|frameset|video|audio|source)[^>]*>.*?</\\1>|<(script|iframe|object|embed|form|input|base|meta|link|svg|math|style|template|source|animate|set)[^>]*/?>",
        RegexOption.DOT_MATCHES_ALL
    )

    private val NUMERIC_ENTITY_PATTERN = Regex("&#(x?[0-9a-fA-F]+);?")
    private val CONTROL_AND_SPACE_PATTERN = Regex("[\\u0000-\\u0020\\u007f]+")
    private val DANGEROUS_ATTR_PATTERN = Regex("(?is)(?:\\s|^)(?:on[a-z0-9_-]+|style|srcdoc|formaction|xlink:href)\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)")
    private val ATTR_URI_PATTERN = Regex("(?is)(href|src|action|poster)\\s*=\\s*([\"'])(.*?)\\2")
    private val MARKDOWN_LINK_URI_PATTERN = Regex("\\]\\(\\s*([^()\\r\\n]+(?:\\([^()\\r\\n]*\\)[^()\\r\\n]*)*)\\s*\\)")
    private val HTML_ENTITY_DECODE_NAMED = mapOf(
        "colon" to ':',
        "newline" to '\n',
        "tab" to '\t',
        "amp" to '&',
        "lt" to '<',
        "gt" to '>',
        "quot" to '"',
        "apos" to '\'',
    )

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebSettings(settings: WebSettings) {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = false

        // Enforce strict local filesystem isolation
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = false

        // Zoom capabilities
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false

        // Cache & layout
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true

        // Privacy offline-by-default: block remote network loads and images until user gives explicit consent
        settings.blockNetworkImage = true
        settings.blockNetworkLoads = true
    }

    fun setNetworkAccessEnabled(settings: WebSettings, enabled: Boolean) {
        settings.blockNetworkImage = !enabled
        settings.blockNetworkLoads = !enabled
    }

    fun hasRemoteImageResources(markdown: String): Boolean {
        val pattern = Regex("""(?i)(<img[^>]+src=["']https?://|!\[.*?\]\(https?://)""")
        return pattern.containsMatchIn(markdown)
    }

    fun handleExternalLink(context: Context, url: String): Boolean {
        try {
            val uri = url.toUri()
            val scheme = uri.scheme?.lowercase()
            if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return true
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Could not open link: ${e.message}", Toast.LENGTH_SHORT).show()
        }
        return false
    }

    private val CODE_BLOCK_PATTERN = Regex("""(```[\s\S]*?```|~~~[\s\S]*?~~~|`[^`\r\n]+`)""", RegexOption.MULTILINE)
    private val PLACEHOLDER_PATTERN = Regex("""%%VF_CODE_BLOCK_HOLD_(\d+)%%""")

    internal fun decodeHtmlEntities(input: String): String {
        var current = input
        for (pass in 0 until 3) {
            var changed = false
            val afterNum = NUMERIC_ENTITY_PATTERN.replace(current) { m ->
                val raw = m.groupValues[1]
                val cp = if (raw.startsWith("x", ignoreCase = true)) {
                    raw.substring(1).toIntOrNull(16)
                } else {
                    raw.toIntOrNull(10)
                }
                if (cp != null && cp in 1..0x10FFFF && !Character.isISOControl(cp)) {
                    changed = true
                    String(Character.toChars(cp))
                } else if (cp != null) {
                    changed = true
                    " "
                } else {
                    m.value
                }
            }
            var afterNamed = afterNum
            for ((name, ch) in HTML_ENTITY_DECODE_NAMED) {
                val token = "&$name;"
                if (afterNamed.contains(token, ignoreCase = true)) {
                    afterNamed = afterNamed.replace(token, ch.toString(), ignoreCase = true)
                    changed = true
                }
            }
            current = afterNamed
            if (!changed) break
        }
        return current
    }

    internal fun isSafeMarkdownUrl(rawUrl: String): Boolean {
        val decoded = decodeHtmlEntities(rawUrl)
        val normalized = CONTROL_AND_SPACE_PATTERN.replace(decoded, "").trim()
        if (normalized.isEmpty()) return false
        val lower = normalized.lowercase()
        if (lower.startsWith("#")) return true
        if (lower.startsWith("data:")) {
            return Regex("^data:image/(png|jpe?g|gif|webp|bmp|avif);base64,[a-z0-9+/=]+$", RegexOption.IGNORE_CASE)
                .matches(normalized)
        }
        val colonIdx = lower.indexOf(':')
        if (colonIdx < 0) {
            // Relative path: block local SVG active document links or scheme-relative loads
            return !lower.startsWith("//") && !lower.substringBefore('?').substringBefore('#').endsWith(".svg")
        }
        val scheme = lower.substring(0, colonIdx)
        return scheme == "http" || scheme == "https" || scheme == "mailto"
    }

    fun sanitizeMarkdown(markdown: String): String {
        if (markdown.isEmpty()) return ""

        // Protect fenced code blocks (```...``` or ~~~...~~~) and inline code (`...`)
        val codeBlocks = mutableListOf<String>()
        val placeholderPrefix = "%%VF_CODE_BLOCK_HOLD_"
        val protectedMarkdown = CODE_BLOCK_PATTERN.replace(markdown) { match ->
            val idx = codeBlocks.size
            codeBlocks.add(match.value)
            "$placeholderPrefix${idx}%%"
        }

        // Decode HTML character references in unquoted markup before applying structural filters
        // while leaving non-executable prose clean.
        var cleaned = protectedMarkdown
        if (cleaned.contains('&')) {
            // Neutralize entity-encoded angle brackets or unsafe URI schemes deterministically
            cleaned = cleaned.replace("&#60;", "&lt;").replace("&#x3c;", "&lt;", ignoreCase = true)
        }
        // Strip dangerous executable or vector HTML containers (including SVG/MathML/Style/Script)
        cleaned = DANGEROUS_CONTAINER_PATTERN.replace(cleaned, "")
        // Strip inline event handlers, inline style attributes, srcdoc, formaction, xlink:href
        // (decode entities first on any attribute fragments)
        cleaned = DANGEROUS_ATTR_PATTERN.replace(decodeHtmlEntitiesPreserveTextTags(cleaned), "")
        cleaned = ATTR_URI_PATTERN.replace(cleaned) { match ->
            val attrName = match.groupValues[1]
            val quote = match.groupValues[2]
            val url = match.groupValues[3]
            if (isSafeMarkdownUrl(url)) match.value else "$attrName=$quote#$quote"
        }
        cleaned = MARKDOWN_LINK_URI_PATTERN.replace(cleaned) { match ->
            val candidate = match.groupValues[1].trim()
            val decoded = decodeHtmlEntities(candidate)
            val norm = CONTROL_AND_SPACE_PATTERN.replace(decoded, "").lowercase()
            if (norm.contains("javascript:") || norm.contains("vbscript:") || (norm.startsWith("data:") && !isSafeMarkdownUrl(candidate))) {
                "](#)"
            } else {
                match.value
            }
        }
        // Neutralize Markdown reference link definitions ([id]: javascript:...) and autolinks (<javascript:...>)
        cleaned = Regex("(?im)^(\\s*\\[[^\\]]+\\]:\\s*)(\\S+)").replace(cleaned) { match ->
            val prefix = match.groupValues[1]
            val url = match.groupValues[2]
            if (isSafeMarkdownUrl(url)) match.value else "$prefix#"
        }
        cleaned = Regex("<([^<>\\r\\n\\s]*:[^<>\\r\\n]*)>").replace(cleaned) { match ->
            val candidate = match.groupValues[1]
            if (isSafeMarkdownUrl(candidate)) match.value else ""
        }

        // Restore code blocks in a single O(N) pass
        return PLACEHOLDER_PATTERN.replace(cleaned) { match ->
            val idx = match.groupValues[1].toIntOrNull()
            if (idx != null && idx in codeBlocks.indices) {
                codeBlocks[idx]
            } else {
                match.value
            }
        }
    }

    private fun decodeHtmlEntitiesPreserveTextTags(input: String): String {
        // Decode entities inside HTML tag attribute sections <...> so obfuscated onerror / javascript: are stripped.
        return Regex("<[^>]{1,2048}>").replace(input) { tagMatch ->
            decodeHtmlEntities(tagMatch.value)
        }
    }
}
