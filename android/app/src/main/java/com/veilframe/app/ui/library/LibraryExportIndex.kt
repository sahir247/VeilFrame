package com.veilframe.app.ui.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.library.LibraryFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

internal data class LibraryItem(
    val file: File?,
    val contentUri: Uri?,
    val displayName: String,
    val mimeType: String,
    val size: Long,
    val modifiedAt: Long,
    val isQrExport: Boolean = isLegacyQrExportName(displayName)
) {
    init { require((file == null) != (contentUri == null)) }
    val identity: String get() = contentUri?.toString() ?: "file:" + requireNotNull(file).absolutePath

    fun matchesFilter(filter: LibraryFilter): Boolean = when (filter) {
        LibraryFilter.ALL -> true
        LibraryFilter.SCANS -> false
        LibraryFilter.IMAGES -> mimeType.startsWith("image/")
        LibraryFilter.VIDEOS -> mimeType.startsWith("video/")
        LibraryFilter.DOCUMENTS -> mimeType.startsWith("text/") ||
            mimeType == "application/pdf" || mimeType == "application/json" ||
            mimeType.startsWith("application/vnd.openxmlformats-officedocument.") ||
            displayName.endsWith(".aibundle", ignoreCase = true)
        LibraryFilter.QR -> isQrExport
    }
}

/** Match the exporter-owned historical name, not arbitrary SVG or "qr" substrings. */
internal fun isLegacyQrExportName(name: String): Boolean =
    Regex("""^VeilFrame_QR_[0-9]{8}_[0-9]{6}(?: \(\d+\))?\.(png|jpg|jpeg|svg|gif|mp4|webm|pdf)$""", RegexOption.IGNORE_CASE).matches(name)

internal data class LibraryIndexResult(val items: List<LibraryItem>, val incomplete: Boolean)

/** Provider-backed rows never require a filesystem DATA path. */
internal class LibraryExportIndex(private val context: Context) {
    suspend fun load(): List<LibraryItem> = loadWithStatus().items

    suspend fun loadWithStatus(): LibraryIndexResult {
        val items = ArrayList<LibraryItem>()
        var incomplete = false
        val dirs = listOf(
            File(context.filesDir, "exports"),
            File(context.cacheDir, "exports"),
            File(context.cacheDir, "studio_exports"),
            File(context.cacheDir, "scanned_docs"),
            File(context.filesDir, "cv/exports")
        )
        for (dir in dirs) {
            currentCoroutineContext().ensureActive()
            for (file in dir.listFiles().orEmpty()) {
                currentCoroutineContext().ensureActive()
                if (file.isFile && file.length() > 0) items += LibraryItem(
                    file, null, file.name, SafStorageManager.getExportMimeType(file),
                    file.length(), file.lastModified()
                )
            }
        }

        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.RELATIVE_PATH
        )
        val volumes = try { MediaStore.getExternalVolumeNames(context) }
        catch (_: Exception) { incomplete = true; emptySet() }
        for (volume in volumes) {
            currentCoroutineContext().ensureActive()
            val collection = MediaStore.Files.getContentUri(volume)
            try {
                context.contentResolver.query(
                    collection, columns,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0",
                    arrayOf("%/VeilFrame/%", context.packageName), null
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val name = cursor.getString(1) ?: continue
                        val size = cursor.getLong(3)
                        if (size <= 0) continue
                        val reportedMime = cursor.getString(2)
                        val mime = reportedMime?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
                            ?: SafStorageManager.getExportMimeTypeForName(name)
                        items += LibraryItem(null, ContentUris.withAppendedId(collection, cursor.getLong(0)),
                            name, mime, size, cursor.getLong(4).coerceIn(0, Long.MAX_VALUE / 1000) * 1000,
                            cursor.getString(5)?.trimEnd('/')?.endsWith("/VeilFrame/QR") == true || isLegacyQrExportName(name))
                    }
                } ?: run { incomplete = true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                incomplete = true
                android.util.Log.w("VeilFrame.Library", "MediaStore volume unavailable: $volume", e)
            }
        }
        return LibraryIndexResult(items.distinctBy { it.identity }.sortedByDescending { it.modifiedAt }, incomplete)
    }

    fun isConfirmedAbsent(uri: Uri): Boolean = context.contentResolver.query(
        uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null
    )?.use { !it.moveToFirst() } == true

    fun delete(item: LibraryItem): Boolean = if (item.contentUri != null) {
        context.contentResolver.delete(item.contentUri, null, null) > 0
    } else {
        val file = requireNotNull(item.file)
        file.delete() && !file.exists()
    }
}
