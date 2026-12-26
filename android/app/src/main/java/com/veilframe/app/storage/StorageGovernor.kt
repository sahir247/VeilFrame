package com.veilframe.app.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * One private directory per active job or export slot. Register its unique
 * name before any files can appear. After release (or process death), old
 * files become ordinary disposable cache again.
 */
internal class ActiveCacheDirectory : java.io.Closeable {
    companion object {
        private val live = ConcurrentHashMap.newKeySet<String>()
        fun isActive(directory: File): Boolean = live.contains(directory.name)
    }

    private val name = "vf_work_${UUID.randomUUID()}".also { live.add(it) }

    fun open(cache: File): File {
        check(live.contains(name)) { "Cache workspace released" }
        val dir = File(cache, name)
        check(dir.isDirectory || dir.mkdir()) { "Cannot create working directory" }
        return dir
    }

    override fun close() {
        live.remove(name)
    }
}

/**
 * Storage governor for VeilFrame.
 * Monitors and enforces storage quotas across cache and export directories
 * using FIFO pruning while strictly protecting AI and CV models.
 */
object StorageGovernor {
    private const val PREFS_NAME = "veilframe_storage_prefs"
    const val KEY_MAX_STORAGE_GB = "max_storage_gb"

    const val LIMIT_1_GB = 1L
    const val LIMIT_2_GB = 2L
    const val LIMIT_4_GB = 4L
    const val LIMIT_8_GB = 8L
    const val LIMIT_UNLIMITED = -1L

    const val DEFAULT_LIMIT_GB = LIMIT_2_GB

    fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getMaxStorageGb(context: Context): Long {
        return getPrefs(context).getLong(KEY_MAX_STORAGE_GB, DEFAULT_LIMIT_GB)
    }

    fun setMaxStorageGb(context: Context, limitGb: Long) {
        getPrefs(context).edit { putLong(KEY_MAX_STORAGE_GB, limitGb) }
    }

    /**
     * Calculates the total size in bytes of cache and export directories, excluding protected model files.
     */
    fun calculateManagedStorageBytes(context: Context): Long {
        return getManagedFiles(context).sumOf { it.length() }
    }

    /**
     * Enforces FIFO pruning on exports and cache if max storage limit is reached.
     * Excludes models directories.
     */
    suspend fun enforceStorageLimit(context: Context): Long = withContext(Dispatchers.IO) {
        val limitGb = getMaxStorageGb(context)
        if (limitGb == LIMIT_UNLIMITED || limitGb <= 0) return@withContext 0L

        val maxBytes = limitGb * 1024L * 1024L * 1024L
        val managedFiles = getManagedFiles(context).sortedBy { it.lastModified() } // FIFO (oldest first)
        var currentTotal = managedFiles.sumOf { it.length() }
        var bytesFreed = 0L

        if (currentTotal > maxBytes) {
            val targetBytes = (maxBytes * 0.90).toLong() // prune down to 90% headroom
            for (file in managedFiles) {
                if (currentTotal <= targetBytes) break
                val size = file.length()
                if (file.delete()) {
                    currentTotal -= size
                    bytesFreed += size
                }
            }
        }
        bytesFreed
    }

    fun clearCache(context: Context): Long {
        var bytesFreed = 0L
        for (file in getManagedFiles(context)) {
            val size = file.length()
            if (file.delete()) {
                bytesFreed += size
            }
        }
        return bytesFreed
    }

    /**
     * Calculates the total disposable cache size in bytes.
     */
    fun getAppCacheSizeBytes(context: Context): Long {
        return getManagedFiles(context).sumOf { it.length() }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var b = bytes.toDouble()
        var unitIndex = 0
        while (b >= 1024 && unitIndex < units.size - 1) {
            b /= 1024
            unitIndex++
        }
        return String.format(java.util.Locale.US, "%.1f %s", b, units[unitIndex])
    }

    @androidx.annotation.VisibleForTesting
    internal fun getManagedFiles(context: Context): List<File> {
        // Only disposable cache directories are subject to automated quota pruning.
        // User-facing export folders (files/exports, files/cv/exports) are protected from auto-deletion.
        val dirs = listOfNotNull(
            context.cacheDir,
            context.externalCacheDir
        )

        val result = mutableListOf<File>()
        for (dir in dirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            dir.walkTopDown().onEnter { !ActiveCacheDirectory.isActive(it) }.filter { file ->
                file.isFile && !isProtectedModelFile(file) && !isProtectedExportFile(file)
            }.forEach {
                result.add(it)
            }
        }
        return result
    }

    internal fun isProtectedExportFile(file: File): Boolean {
        val path = file.absolutePath.replace('\\', '/')
        return path.contains("/exports/") ||
            path.contains("/studio_exports/") ||
            path.contains("/scanned_docs/") ||
            path.contains("/studio_output/") ||
            path.contains("/upscale_streaming/") ||
            path.contains("/motionlab_") ||
            path.contains("/update_staging") ||
            file.name.startsWith("motion_clip_") ||
            file.name.startsWith("vf_verified_") ||
            file.name.startsWith("vf_hw_prnu_") ||
            file.name.startsWith("saf_import_") ||
            file.name.startsWith("update_staging_") ||
            file.extension.equals("apk", ignoreCase = true)
    }

    internal fun isProtectedModelFile(file: File): Boolean {
        val path = file.absolutePath.replace('\\', '/')
        if (path.contains("/models/") || path.contains("/cv_models/")) return true
        val ext = file.extension.lowercase()
        if (ext in listOf("onnx", "tflite", "bin", "param", "builtin")) return true
        return false
    }
}
