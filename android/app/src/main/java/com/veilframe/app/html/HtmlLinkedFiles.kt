package com.veilframe.app.html

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.net.URLDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Reads only referenced files under a folder explicitly chosen for this page. */
internal object HtmlLinkedFiles {
    const val MAX_FILES = 64
    const val MAX_FILE_BYTES = 12 * 1024 * 1024
    const val MAX_BYTES = 40 * 1024 * 1024
    private const val MAX_DEPTH = 16

    // Resolve relative to the referring stylesheet or module, never to a filesystem path.
    fun path(raw: String, owner: String = ""): String? {
        if (raw.length > 4096) return null
        val url = raw.trim().substringBefore('#').substringBefore('?')
        if (url.isEmpty() || url.startsWith("//") || ':' in url || '\\' in url) return null
        val parts = mutableListOf<String>()
        if (!url.startsWith('/') && '/' in owner) parts.addAll(owner.substringBeforeLast('/').split('/'))
        for (segment in url.split('/')) {
            val name = try {
                URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8").replace("&amp;", "&")
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (name.length > 255 || name.any { it.isISOControl() || it in "/\\:" }) return null
            when (name) {
                "", "." -> continue
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                else -> parts.add(name)
            }
            if (parts.size > MAX_DEPTH) return null
        }
        return parts.joinToString("/").takeIf { HtmlDocument.assetMime(it) != null }
    }

    suspend fun fromFolder(context: Context, page: HtmlDocument, tree: Uri): HtmlDocument =
        withContext(Dispatchers.IO) {
            require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree)) { "Choose the folder containing the page." }
            val folder = Folder(context, tree)
            collect(page) { path, limit ->
                val uri = folder.find(path) ?: return@collect null
                context.contentResolver.openInputStream(uri)?.use { HtmlDocument.readBounded(it, limit) }
            }
        }

    /** Breadth-first, deduplicated, including cycles and dependencies found inside CSS and JS. */
    internal suspend fun collect(
        page: HtmlDocument,
        read: suspend (path: String, limit: Int) -> ByteArray?,
    ): HtmlDocument {
        val resources = page.resources.toMutableMap()
        var remaining = MAX_BYTES - page.markupBytes.size - resources.values.sumOf { it.bytes.size }
        val pending = ArrayDeque<String>()
        val seen = mutableSetOf<String>()
        fun enqueue(path: String) {
            if (seen.size < MAX_FILES && !resources.containsKey(path) && seen.add(path)) pending.addLast(path)
        }
        page.ensureNetworkInfo().missingFiles.forEach(::enqueue)
        while (pending.isNotEmpty() && resources.size < MAX_FILES) {
            currentCoroutineContext().ensureActive()
            val name = pending.removeFirst()
            val limit = minOf(MAX_FILE_BYTES, remaining)
            require(limit > 0) { "The page and its linked files exceed 40 MB." }
            val bytes = read(name, limit) ?: continue
            require(bytes.size <= limit) { "Linked file too large." }
            remaining -= bytes.size
            val resource = HtmlDocument.Resource(requireNotNull(HtmlDocument.assetMime(name)), bytes, flat = false)
            resources[name] = resource
            HtmlNetworkPolicy.scanLinked(resource) { raw ->
                if (seen.size < MAX_FILES) path(raw, name)?.let(::enqueue)
            }
        }
        return page.withResources(resources)
    }

    /** Query each required directory once, without walking unrelated subdirectories. */
    private class Folder(private val context: Context, private val tree: Uri) {
        private data class Entry(val id: String, val directory: Boolean)
        private val listings = mutableMapOf<String, Map<String, Entry?>>()
        private var remainingEntries = 16_384
        private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)

        suspend fun find(path: String): Uri? {
            var id = DocumentsContract.getTreeDocumentId(tree)
            val parts = path.split('/')
            for ((index, part) in parts.withIndex()) {
                currentCoroutineContext().ensureActive()
                val listing = listings[id] ?: list(id).also { listings[id] = it }
                val entry = listing[part] ?: return null
                if (entry.directory != (index < parts.lastIndex)) return null
                id = entry.id
            }
            return DocumentsContract.buildDocumentUriUsingTree(tree, id)
        }

        private suspend fun list(parent: String): Map<String, Entry?> {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val result = mutableMapOf<String, Entry?>()
            context.contentResolver.query(children, columns, null, null, null)?.use { rows ->
                while (rows.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    require(remainingEntries-- > 0) { "This folder is too large. Choose the files manually." }
                    val name = rows.getString(1) ?: continue
                    val id = rows.getString(0) ?: continue
                    // Duplicate display names are ambiguous. Never guess which file to read.
                    result[name] = if (name in result) null else Entry(id, rows.getString(2) == Document.MIME_TYPE_DIR)
                }
            }
            return result
        }
    }
}
