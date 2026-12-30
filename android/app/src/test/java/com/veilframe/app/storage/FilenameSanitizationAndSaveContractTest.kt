package com.veilframe.app.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.pdf.PdfSuiteCoordinator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FilenameSanitizationAndSaveContractTest {

    @Test
    fun `sanitizeLeafFilename blocks path traversal and control chars`() {
        assertEquals("evil.pdf", SafStorageManager.sanitizeLeafFilename("../../etc/evil.pdf"))
        assertEquals("secret.md", SafStorageManager.sanitizeLeafFilename("/data/local/tmp/secret.md"))
        assertEquals("test_txt", SafStorageManager.sanitizeLeafFilename("C:\\temp\\test..txt"))
        assertEquals("evil.pdf", SafStorageManager.sanitizeLeafFilename("C:\\temp\\..\\evil.pdf"))
        assertEquals("document", SafStorageManager.sanitizeLeafFilename("..", "document"))
        assertEquals("document", SafStorageManager.sanitizeLeafFilename(".", "document"))
        assertEquals("document", SafStorageManager.sanitizeLeafFilename("   \u0000\n", "document"))
        assertEquals("fallback.pdf", SafStorageManager.sanitizeLeafFilename(null, "fallback.pdf"))
    }

    @Test
    fun `safeStagingChild stays confined inside parent cache dir`() {
        val cacheDir = kotlin.io.path.createTempDirectory("vf-cache").toFile()
        try {
            val safeName = SafStorageManager.sanitizeLeafFilename("../../../escape.docx", "doc.docx")
            val target = SafStorageManager.safeStagingChild(cacheDir, safeName)
            assertEquals(cacheDir.canonicalFile, target.canonicalFile.parentFile)
            assertEquals("escape.docx", target.name)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `writeBytesToDestination throws IOException when openOutputStream returns null`() {
        Robolectric.buildContentProvider(NullStreamProvider::class.java).create("com.veilframe.test.nullstream")
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val nullUri = Uri.parse("content://com.veilframe.test.nullstream/fail")

        val ex = assertThrows(IOException::class.java) {
            PdfSuiteCoordinator.writeBytesToDestination(resolver, nullUri, "hello".toByteArray())
        }
        assertTrue(ex.message?.contains("Unable to open destination document") == true)
    }

    @Test
    fun `writeBytesToDestination writes exact payload bytes on valid stream`() {
        val outFile = File.createTempFile("vf-save-dest-", ".pdf")
        try {
            val resolver = RuntimeEnvironment.getApplication().contentResolver
            val payload = "%PDF-1.4\n%%EOF".toByteArray()
            PdfSuiteCoordinator.writeBytesToDestination(resolver, Uri.fromFile(outFile), payload)
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun `all QuickMode enum values round-trip for state restoration`() {
        for (mode in PdfQuickToolController.QuickMode.values()) {
            assertEquals(mode, PdfQuickToolController.QuickMode.valueOf(mode.name))
        }
    }

    class NullStreamProvider : ContentProvider() {
        override fun onCreate(): Boolean = true
        override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = null
    }
}
