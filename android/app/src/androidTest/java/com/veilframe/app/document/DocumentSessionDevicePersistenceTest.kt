package com.veilframe.app.document

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.Point

/**
 * Real Android POSIX filesystem verification for [DocumentSession] atomic manifest replacement.
 * Mirrors the core crash-recovery, integrity, duplicate-page isolation, and concurrent checkpoint
 * cases from JVM `DocumentSessionPersistenceTest` (which hits a host NTFS `AtomicFile.renameTo()`
 * failure on Windows developers' machines).
 */
@RunWith(AndroidJUnit4::class)
class DocumentSessionDevicePersistenceTest {

    private fun appContext() = InstrumentationRegistry.getInstrumentation().targetContext

    // Android PdfDocument requires a real native PDF writer.
    @Test
    fun separatePdfOfCurrentPageRemainsAZip() = kotlinx.coroutines.runBlocking {
        val bitmap = Bitmap.createBitmap(120, 96, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        try {
            val result = DocumentExportEngine.exportSinglePage(
                appContext(), ScannedPage(processedBitmapCache = bitmap), 2, "only",
                DocumentExportEngine.ExportOptions(format = DocumentExportEngine.OutputFormat.SEPARATE_PDFS)
            )
            try {
                assertEquals("application/zip", result.mimeType)
                java.util.zip.ZipFile(result.file).use { zip ->
                    val entry = java.util.Collections.list(zip.entries()).single()
                    assertEquals("Page_3.pdf", entry.name)
                    val pdf = zip.getInputStream(entry).use { it.readBytes() }
                    assertTrue(pdf.decodeToString(0, 5) == "%PDF-")
                }
                assertFalse(bitmap.isRecycled)
            } finally {
                result.file.delete()
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun duplicateSharesImmutableOriginalAndPersistsTwiceAtomically() {
        val context = appContext()
        val session = DocumentSession()
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        try {
            val src = ScannedPage(
                originalBitmapCache = bmp,
                renderedVersion = -1L,
                corners = listOf(Point(0.0, 0.0), Point(7.0, 0.0), Point(7.0, 7.0), Point(0.0, 7.0)),
            )
            session.addPage(src)
            assertTrue("Initial saveToDisk failed", session.saveToDisk(context))

            val copy = requireNotNull(session.duplicatePage(0, context))
            assertNotEquals(src.id, copy.id)
            assertSame(bmp, copy.originalBitmapCache)
            assertEquals(File(src.originalImagePath).canonicalPath, File(copy.originalImagePath).canonicalPath)
            assertNull(copy.processedImagePath)
            copy.corners!![0].x = 2.0
            assertEquals(0.0, src.corners!![0].x, 0.0)

            session.removePage(0)
            assertTrue("Second atomic saveToDisk failed", session.saveToDisk(context))

            val restored = requireNotNull(DocumentSession.loadFromDisk(context, session.id))
            assertEquals(copy.id, restored.pages.single().id)
            assertEquals(File(copy.originalImagePath).canonicalPath, File(restored.pages.single().originalImagePath).canonicalPath)
        } finally {
            DocumentSession.deleteSession(context, session.id)
            bmp.recycle()
        }
    }

    @Test
    fun manifestIntegrityRejectsTamperedOriginalAndMissingDigest() {
        val context = appContext()
        val session = DocumentSession()
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.LTGRAY)
        try {
            session.addPage(ScannedPage(originalBitmapCache = bmp, renderedVersion = -1L))
            assertTrue(session.saveToDisk(context))

            val dir = DocumentSession.getSessionDirectory(context, session.id)
            val manifestFile = File(dir, "manifest.json")
            val validJson = manifestFile.readText()
            val original = File(session.pages.single().originalImagePath)
            val originalBytes = original.readBytes()

            // Tamper with original image bytes -> load & save must fail closed
            val tampered = originalBytes.copyOf()
            tampered[tampered.lastIndex] = (tampered.last().toInt() xor 1).toByte()
            original.writeBytes(tampered)
            assertNull(DocumentSession.loadFromDisk(context, session.id))
            assertFalse(session.saveToDisk(context))

            // Restore original, strip SHA-256 digest -> must still fail closed
            original.writeBytes(originalBytes)
            val parsed = JSONObject(validJson)
            parsed.getJSONArray("pages").getJSONObject(0).remove("originalSha256")
            manifestFile.writeText(parsed.toString())
            assertNull(DocumentSession.loadFromDisk(context, session.id))
            assertFalse(session.saveToDisk(context))
        } finally {
            DocumentSession.deleteSession(context, session.id)
            bmp.recycle()
        }
    }

    @Test
    fun crashRecoveryPreservesLastCommittedManifestAndConcurrentOlderSnapshotCannotClobber() {
        val context = appContext()
        val session = DocumentSession()
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        try {
            session.addPage(ScannedPage(originalBitmapCache = bmp, renderedVersion = -1L))
            session.title = "v1"
            val olderSnapshot = session.captureSaveSnapshot()
            session.title = "v2"
            assertTrue(session.saveToDisk(context))

            // Simulate concurrent older checkpoint race
            val pool = Executors.newFixedThreadPool(2)
            val start = CountDownLatch(1)
            val done = CountDownLatch(2)
            val ok1 = AtomicBoolean(false)
            val ok2 = AtomicBoolean(false)
            pool.execute {
                try {
                    start.await()
                    ok1.set(session.saveToDisk(context, olderSnapshot))
                } finally {
                    done.countDown()
                }
            }
            pool.execute {
                try {
                    start.await()
                    ok2.set(session.saveToDisk(context))
                } finally {
                    done.countDown()
                }
            }
            start.countDown()
            done.await()
            pool.shutdown()

            assertTrue(ok1.get())
            assertTrue(ok2.get())
            assertEquals("v2", DocumentSession.loadFromDisk(context, session.id)?.title)

            // Failed save (missing source page) must preserve committed manifest intact
            val manifestFile = File(DocumentSession.getSessionDirectory(context, session.id), "manifest.json")
            val before = manifestFile.readText()
            session.addPage(ScannedPage(renderedVersion = -1L))
            assertFalse(session.saveToDisk(context))
            assertEquals(before, manifestFile.readText())
            assertEquals(1, DocumentSession.loadFromDisk(context, session.id)?.pageCount)
        } finally {
            DocumentSession.deleteSession(context, session.id)
            bmp.recycle()
        }
    }
}
