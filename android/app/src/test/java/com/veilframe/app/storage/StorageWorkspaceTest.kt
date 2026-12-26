package com.veilframe.app.storage

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
class StorageWorkspaceTest {
    @Test fun clearCachePreservesPendingPickerAndUnsavedResultsUntilRelease() {
        val context = RuntimeEnvironment.getApplication()
        val cache = context.cacheDir
        val unrelated = File.createTempFile("discard", ".tmp", cache)
        val result = ActiveCacheDirectory().use { tool ->
            val report = File(tool.open(cache), "report.csv").apply { writeText("row") }
            ActiveCacheDirectory().use { picker ->
                val stage = File.createTempFile("vf_picker_", ".stage", picker.open(cache))
                val snapshot = ExportFileSnapshot.prepareBytes("sample".toByteArray(), stage) {}
                try {
                    StorageGovernor.clearCache(context)
                    assertFalse(unrelated.exists())
                    assertEquals("row", report.readText())
                    val output = ByteArrayOutputStream()
                    snapshot.publish({ output }, { output.toByteArray().inputStream() }) {}
                    assertEquals("sample", output.toString("UTF-8"))
                } finally {
                    snapshot.release()
                }
            }
            report
        }
        StorageGovernor.clearCache(context)
        assertFalse(result.exists())
    }

    @Test fun quotaReclaimsExpiredWorkWithoutDeletingLiveBatchInput() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = StorageGovernor.getPrefs(context)
        StorageGovernor.setMaxStorageGb(context, StorageGovernor.LIMIT_1_GB)
        try {
            ActiveCacheDirectory().use { active ->
                val dir = File(active.open(context.cacheDir), "batch/inputs").apply { mkdirs() }
                val input = File(dir, "first.jpg").apply { writeText("original"); setLastModified(1L) }
                val expired = ActiveCacheDirectory().use { retired ->
                    File(retired.open(context.cacheDir), "old.zip").also { file ->
                        RandomAccessFile(file, "rw").use { it.setLength(1_100_000_000L) }
                    }
                }
                StorageGovernor.enforceStorageLimit(context)
                assertFalse(expired.exists())
                assertEquals("original", input.readText())
            }
        } finally {
            prefs.edit().clear().commit()
        }
    }
}
