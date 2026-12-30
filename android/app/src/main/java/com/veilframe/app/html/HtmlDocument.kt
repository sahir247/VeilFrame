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
    internal val sourceUri: Uri? = null,
    internal val omittedFiles: Set<String> = emptySet(),
    internal val skipAllMissing: Boolean = false,
) {
    class Resource(val mime: String, val bytes: ByteArray, internal val flat: Boolean = true)

    internal fun withResources(files: Map<String, Resource>) =
        HtmlDocument(markup, name, files, sourceUri).also { it.ensureNetworkInfo() }
    // Only an explicit Skip may exempt missing paths. Never exempt a damaged attachment.
    internal fun withoutMissingFiles(): HtmlDocument {
        val info = requireNotNull(cachedNetworkInfo)
        if (info.missingFiles.isEmpty() && !info.missingFilesOverflow) return this
        return HtmlDocument(
            markup = markup,
            name = name,
            resources = resources,
            sourceUri = sourceUri,
            omittedFiles = info.missingFiles.toSet(),
            skipAllMissing = true,
        ).also {
            it.cachedNetworkInfo = info
        }
    }

    internal val ambiguousBasenames: Set<String>
        get() = cachedNetworkInfo?.ambiguousBasenames ?: emptySet()

    val stem: String get() = name.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _.-]"), "_")
        .trim(' ', '.').take(100).ifBlank { "document" }
    internal val markupBytes: ByteArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        markup.toByteArray(Charsets.UTF_8)
    }
    @Volatile
    internal var cachedNetworkInfo: ExternalNetworkInfo? = null
        private set

    internal fun ensureNetworkInfo(): ExternalNetworkInfo {
        cachedNetworkInfo?.let { return it }
        return HtmlNetworkPolicy.detect(this).also { cachedNetworkInfo = it }
    }

    companion object {
        const val MAX_DOCUMENT = 24 * 1024 * 1024
        private val extensions = setOf("html", "htm", "xhtml")
        private val types = mapOf(
            "css" to "text/css", "js" to "text/javascript", "mjs" to "text/javascript",
            "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp",
            "svg" to "image/svg+xml", "gif" to "image/gif", "avif" to "image/avif", "ico" to "image/x-icon",
            "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
            "json" to "application/json",
        )
        internal fun assetMime(name: String): String? = types[name.substringAfterLast('.', "").lowercase()]
        val pickerTypes get() = arrayOf("text/html", "application/xhtml+xml")
        internal val assetTypes get() = (types.values + "application/javascript").distinct().toTypedArray()

        // Some providers ignore EXTRA_MIME_TYPES or label every document as text/html.
        // An explicit non-HTML extension always loses, even when it is the only selection.
        internal fun acceptsPage(name: String, mime: String?): Boolean {
            val file = name.substringAfterLast('/').trim()
            if (file.isEmpty()) return false
            if ('.' in file) return file.substringAfterLast('.').lowercase() in extensions
            return mime?.substringBefore(';')?.trim()?.lowercase() in pickerTypes
        }

        suspend fun read(context: Context, uris: List<Uri>): HtmlDocument {
            require(uris.size == 1) { "Choose one HTML, HTM or XHTML file." }
            return load(context, uris, null)
        }

        internal suspend fun attachAssets(context: Context, page: HtmlDocument, uris: List<Uri>): HtmlDocument {
            require(uris.size in 1..HtmlLinkedFiles.MAX_FILES) { "Choose up to 64 linked files." }
            return load(context, uris, page)
        }

        private suspend fun load(context: Context, uris: List<Uri>, page: HtmlDocument?): HtmlDocument =
            withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                val entries = uris.distinct().map { uri ->
                    require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "Choose a local document." }
                    var name: String? = null
                    var declaredSize = -1L
                    resolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )?.use {
                        if (it.moveToFirst()) {
                            name = it.getString(0)
                            if (!it.isNull(1)) declaredSize = it.getLong(1)
                        }
                    }
                    val resolvedName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document"
                    if (page == null) {
                        val mime = if ('.' in resolvedName) null else resolver.getType(uri)
                        require(acceptsPage(resolvedName, mime)) { "Choose an HTML, HTM or XHTML file." }
                    } else {
                        require(resolvedName.substringAfterLast('.').lowercase() in types) {
                            "Choose linked images, fonts, stylesheets or scripts."
                        }
                    }
                    Triple(uri, resolvedName, declaredSize)
                }
                val resources = page?.resources.orEmpty().toMutableMap()
                val selected = mutableSetOf<String>()
                var remaining = HtmlLinkedFiles.MAX_BYTES - (page?.markupBytes?.size ?: 0) -
                    resources.values.sumOf { it.bytes.size }
                var text = page?.markup.orEmpty()
                for ((uri, name, declaredSize) in entries) {
                    ensureActive()
                    val isPage = page == null
                    if (!isPage) {
                        require(selected.add(name) && '/' !in name && '\\' !in name) { "Duplicate or invalid file name." }
                        remaining += resources.remove(name)?.bytes?.size ?: 0
                        require(resources.size < HtmlLinkedFiles.MAX_FILES) { "Choose up to 64 linked files." }
                    }
                    val limit = minOf(remaining, if (isPage) MAX_DOCUMENT else HtmlLinkedFiles.MAX_FILE_BYTES)
                    require(limit > 0) { "The page and its linked files exceed 40 MB." }
                    val hint = declaredSize.takeIf { it in 1L..limit.toLong() }?.toInt() ?: 0
                    val bytes = resolver.openInputStream(uri)?.use { readBounded(it, limit, hint) }
                        ?: throw IOException("Could not open $name")
                    remaining -= bytes.size
                    if (isPage) {
                        text = decode(bytes)
                    } else {
                        val mime = requireNotNull(types[name.substringAfterLast('.').lowercase()]) { "Unsupported asset: $name" }
                        resources[name] = Resource(mime, bytes)
                    }
                }
                HtmlDocument(text, page?.name ?: entries.single().second, resources, if (page == null) uris.single() else page.sourceUri).also {
                    withContext(Dispatchers.Default) { it.ensureNetworkInfo() }
                }
            }

        internal suspend fun readBounded(input: InputStream, limit: Int, sizeHint: Int = 0): ByteArray {
            val initialCap = if (sizeHint in 1..limit) sizeHint else minOf(limit, 8 * 1024)
            val out = ByteArrayOutputStream(initialCap)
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
