package com.veilframe.app.html

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.IllegalCharsetNameException
import java.nio.charset.StandardCharsets
import java.nio.charset.UnsupportedCharsetException

/** Immutable snapshot shared by the live viewer, the PDF preview and the saved PDF. */
class HtmlDocument(
    val markup: String,
    val name: String = "document.html",
    val resources: Map<String, Resource> = emptyMap(),
) {
    class Resource(val mime: String, val bytes: ByteArray)
    val stem: String get() = name.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _.-]"), "_")
        .trim(' ', '.').take(100).ifBlank { "document" }

    companion object {
        const val MAX_DOCUMENT = 24 * 1024 * 1024
        private const val MAX_TOTAL = 40 * 1024 * 1024
        private val extensions = setOf("html", "htm", "xhtml")
        private val types = mapOf(
            "css" to "text/css", "js" to "text/javascript", "mjs" to "text/javascript",
            "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp",
            "svg" to "image/svg+xml", "gif" to "image/gif", "avif" to "image/avif", "ico" to "image/x-icon",
            "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
            "json" to "application/json",
        )
        val pickerTypes get() = (listOf("text/html", "application/xhtml+xml", "text/plain",
            "application/octet-stream", "application/javascript") + types.values).distinct().toTypedArray()

        suspend fun read(context: Context, uris: List<Uri>): HtmlDocument = withContext(Dispatchers.IO) {
            require(uris.size in 1..65) { "Choose one HTML file and up to 64 related files." }
            val resolver = context.contentResolver
            val entries = uris.distinct().map { uri ->
                require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "Choose a local document." }
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document.html"
                uri to name
            }
            val main = entries.singleOrNull() ?: entries.singleOrNull { it.second.substringAfterLast('.').lowercase() in extensions }
            requireNotNull(main) { "Select exactly one HTML document with its related assets." }
            val resources = mutableMapOf<String, Resource>()
            var remaining = MAX_TOTAL
            var text = ""
            for ((uri, name) in entries) {
                ensureActive()
                val isPage = uri == main.first
                val limit = minOf(remaining, if (isPage) MAX_DOCUMENT else 12 * 1024 * 1024)
                val bytes = resolver.openInputStream(uri)?.use { readBounded(it, limit) }
                    ?: throw IOException("Could not open $name")
                remaining -= bytes.size
                if (isPage) {
                    text = decode(bytes)
                } else {
                    val mime = requireNotNull(types[name.substringAfterLast('.').lowercase()]) { "Unsupported asset: $name" }
                    require(name !in resources && '/' !in name && '\\' !in name) { "Duplicate or invalid asset name: $name" }
                    resources[name] = Resource(mime, bytes)
                }
            }
            HtmlDocument(text, main.second, resources)
        }

        internal suspend fun readBounded(input: InputStream, limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw IOException("Document provider stopped returning data.")
                require(n <= limit - out.size()) { "File too large. Use up to 24 MB of HTML, 12 MB per asset and 40 MB total." }
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }

        private val declaration = Regex("""(?i)<(?:meta\s[^>]*?charset|\?xml\s[^>]*?encoding)\s*=\s*["']?([a-z0-9._-]+)""")

        internal fun decode(bytes: ByteArray): String {
            val head = String(bytes, 0, minOf(bytes.size, 4096), StandardCharsets.ISO_8859_1)
            val charset = when {
                head.startsWith("\u00FE\u00FF") || head.startsWith("\u0000<") -> Charsets.UTF_16BE
                head.startsWith("\u00FF\u00FE") || head.startsWith("<\u0000") -> Charsets.UTF_16LE
                head.startsWith("\u00EF\u00BB\u00BF") -> Charsets.UTF_8
                else -> declaration.find(head)?.groupValues?.get(1)?.let { label ->
                    when (label.lowercase()) {
                        "iso-8859-1", "ascii", "us-ascii" -> Charset.forName("windows-1252")
                        // Per HTML5 encoding sniffing: a UTF-16 meta declaration read from ASCII bytes
                        // without any BOM or NUL byte indicates the document was saved as UTF-8.
                        "utf-16", "utf-16le", "utf-16be" -> {
                            if ('\u0000' !in head) Charsets.UTF_8 else resolveCharset(label)
                        }
                        else -> resolveCharset(label)
                    }
                }
            }
            val text = try {
                (charset ?: Charsets.UTF_8).newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) {
                require(charset == null) { "The file does not match its declared encoding." }
                String(bytes, Charset.forName("windows-1252"))
            }.removePrefix("\uFEFF")
            require(text.isNotBlank() && '\u0000' !in text && !text.startsWith("%PDF-")) { "Select a non-empty HTML document." }
            return text
        }

        private fun resolveCharset(label: String): Charset = try {
            Charset.forName(label)
        } catch (e: IllegalCharsetNameException) {
            throw IllegalArgumentException("Unsupported character encoding: $label", e)
        } catch (e: UnsupportedCharsetException) {
            throw IllegalArgumentException("Unsupported character encoding: $label", e)
        }
    }
}
