package com.veilframe.app.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** One immutable inspection. Commit all source properties together on the UI thread. */
internal data class MotionSourceMetadata(
    val name: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val hasAudio: Boolean,
    val bytes: Long,
    val fps: Double?,
) {
    companion object {
        /** Call on an I/O dispatcher. Content providers may need to download the clip. */
        fun read(context: Context, uri: Uri): MotionSourceMetadata {
            val file = if (uri.scheme == "file") uri.path?.let(::File) else null
            var name = file?.name ?: uri.lastPathSegment ?: "video"
            var bytes = file?.length() ?: 0L
            if (file == null) {
                try {
                    context.contentResolver.query(
                        uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val title = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (title >= 0 && !cursor.isNull(title)) name = cursor.getString(title) ?: name
                            if (size >= 0 && !cursor.isNull(size)) bytes = cursor.getLong(size)
                        }
                    }
                } catch (_: Exception) {
                    // A stream-only provider may not implement the optional columns.
                }
            }
            val retriever = MediaMetadataRetriever()
            try {
                if (file != null) retriever.setDataSource(file.absolutePath)
                else retriever.setDataSource(context, uri)
                fun meta(key: Int) = retriever.extractMetadata(key)
                val duration = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val width = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val height = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                require(duration > 0 && width > 0 && height > 0) { "Missing video dimensions or duration" }
                val angle = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val fps = meta(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
                return MotionSourceMetadata(
                    name, duration, width, height,
                    if (angle % 90 == 0) Math.floorMod(angle, 360) else 0,
                    meta(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO).equals("yes", ignoreCase = true),
                    bytes.coerceAtLeast(0L), fps?.takeIf { it.isFinite() && it > 0.0 },
                )
            } finally {
                runCatching { retriever.release() }
            }
        }
    }
}
