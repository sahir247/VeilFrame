package com.veilframe.app.media

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.veilframe.app.storage.SafStorageManager
import java.io.File

/**
 * Shared multi-file Android share helper for Image Studio & Video Studio.
 * Uses `ACTION_SEND_MULTIPLE` with `FileProvider` URIs and `ClipData`.
 */
internal object BatchMediaShareHelper {
    fun commonMimeType(files: List<File>, fallback: String): String {
        val mimes = files.map { SafStorageManager.getExportMimeType(it) }.distinct()
        if (mimes.size == 1) return mimes.single()
        val prefixes = mimes.map { it.substringBefore('/') }.distinct()
        return if (prefixes.size == 1 && prefixes.single() in setOf("image", "video")) {
            "${prefixes.single()}/*"
        } else {
            fallback
        }
    }

    fun shareMultiple(
        activity: AppCompatActivity,
        files: List<File>,
        fallbackMime: String,
        chooserTitle: String,
    ) {
        val existing = files.filter { it.isFile && it.length() > 0L }
        if (existing.isEmpty()) {
            Toast.makeText(activity, "No output files available to share", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uris = ArrayList<Uri>(existing.size)
            for (file in existing) {
                uris.add(FileProvider.getUriForFile(activity, "${activity.packageName}.provider", file))
            }
            val mime = commonMimeType(existing, fallbackMime)
            val clip = ClipData.newUri(activity.contentResolver, existing.first().name, uris.first()).apply {
                for (i in 1 until uris.size) {
                    addItem(ClipData.Item(uris[i]))
                }
            }
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mime
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, chooserTitle).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            Toast.makeText(activity, "Could not share files: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
