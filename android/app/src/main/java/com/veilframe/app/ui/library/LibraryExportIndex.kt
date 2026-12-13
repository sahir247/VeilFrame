package com.veilframe.app.ui.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.veilframe.app.R
import com.veilframe.app.storage.SafStorageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.Locale

internal data class LibraryItem(
    val file: File?,
    val contentUri: Uri?,
    val displayName: String,
    val mimeType: String,
    val size: Long,
    val modifiedAt: Long
) {
    init { require((file == null) != (contentUri == null)) }
    val identity: String get() = contentUri?.toString() ?: "file:" + requireNotNull(file).absolutePath

    fun matchesFilter(filter: Int): Boolean = when (filter) {
        R.id.chipLibraryImages -> mimeType.startsWith("image/")
        R.id.chipLibraryVideos -> mimeType.startsWith("video/")
        R.id.chipLibraryDocs -> mimeType.startsWith("text/") ||
            mimeType == "application/pdf" || mimeType == "application/json" ||
            mimeType.startsWith("application/vnd.openxmlformats-officedocument.") ||
            displayName.endsWith(".aibundle", ignoreCase = true)
        // Legacy QR exports have no explicit producer tag; retain the existing heuristic.
        R.id.chipLibraryQr -> displayName.lowercase(Locale.ROOT).contains("qr") || mimeType == "image/svg+xml"
        else -> true
    }
}

/** Provider-backed rows never require a filesystem DATA path. */
internal class LibraryExportIndex(private val context: Context) {
    suspend fun load(): List<LibraryItem> {
        val items = ArrayList<LibraryItem>()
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
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        for (volume in MediaStore.getExternalVolumeNames(context)) {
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
                            name, mime, size, cursor.getLong(4).coerceIn(0, Long.MAX_VALUE / 1000) * 1000)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("VeilFrame.Library", "MediaStore volume unavailable: $volume", e)
            }
        }
        return items.distinctBy { it.identity }.sortedByDescending { it.modifiedAt }
    }

    fun delete(item: LibraryItem): Boolean = if (item.contentUri != null) {
        context.contentResolver.delete(item.contentUri, null, null) > 0
    } else {
        val file = requireNotNull(item.file)
        file.delete() && !file.exists()
    }
}
