package com.veilframe.app.ui.library

import com.veilframe.app.ui.compose.library.LibraryExportRow
import com.veilframe.app.ui.compose.library.LibraryFilter
import com.veilframe.app.ui.compose.library.LibraryScanRow
import com.veilframe.app.ui.compose.library.PendingSessionUndo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibraryUndoAndFilterTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun groupedUndoExtendsTheDeadlineAndCannotCancelAnExpiredBatch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val model = ScanRemovalModel()
            val deleted = mutableListOf<String>()
            val release = CompletableDeferred<Unit>()
            val delete: suspend (String) -> Boolean = { id ->
                deleted.add(id)
                release.await()
                true
            }
            val first = PendingSessionUndo("A", "One")
            val second = PendingSessionUndo("B", "Two")
            model.stage(first, delete)
            advanceTimeBy(5_000)
            model.stage(second, delete)
            advanceTimeBy(2_000)
            assertEquals(setOf("A", "B"), model.state.value.pending.keys)
            model.undoAll()
            advanceTimeBy(7_000)
            assertTrue(deleted.isEmpty())
            assertTrue(model.state.value.pending.isEmpty())

            model.stage(first, delete)
            advanceTimeBy(6_001)
            assertEquals(setOf("A"), model.state.value.committing)
            model.stage(second, delete)
            model.undoAll()
            release.complete(Unit)
            runCurrent()
            assertEquals(listOf("A"), deleted)
            assertTrue(model.state.value.committing.isEmpty())
            assertTrue(model.state.value.pending.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    private val scanA = LibraryScanRow("sA", "Receipt A", "2 pages", 100L)
    private val scanB = LibraryScanRow("sB", "Invoice B", "5 pages", 200L)
    private val pdfExport = LibraryExportRow(
        identity = "file:/tmp/report.pdf",
        file = File("/tmp/report.pdf"),
        contentUri = null,
        displayName = "report.pdf",
        mimeType = "application/pdf",
        sizeBytes = 1024L,
        sizeLabel = "1 KB",
        modifiedAt = 300L,
        isQrExport = false,
    )
    private val imgExport = pdfExport.copy(
        identity = "file:/tmp/photo.png",
        file = File("/tmp/photo.png"),
        displayName = "photo.png",
        mimeType = "image/png",
    )
    private val qrExport = imgExport.copy(
        identity = "file:/tmp/qr.png",
        file = File("/tmp/qr.png"),
        displayName = "VeilFrame_QR_20261222_120000.png",
        isQrExport = true,
    )

    @Test
    fun `double delete A then B hides both across filter switches and undo restores only A`() {
        val pending = linkedMapOf(
            "sA" to PendingSessionUndo("sA", scanA.title),
            "sB" to PendingSessionUndo("sB", scanB.title),
        )
        val afterDeleteBothAll = LibrarySnapshotBuilder.build(
            activeFilter = LibraryFilter.ALL,
            allScans = listOf(scanA, scanB),
            allExports = listOf(pdfExport),
            pendingUndos = pending,
            indexIncomplete = false,
        )
        assertTrue(afterDeleteBothAll.scans.isEmpty())
        assertFalse(afterDeleteBothAll.hasAnyScansUnfiltered)
        assertEquals(2, afterDeleteBothAll.pendingUndos.size)

        // Switching to Scans filter must not resurrect pending deletes or strand headings.
        val scansOnly = LibrarySnapshotBuilder.build(
            activeFilter = LibraryFilter.SCANS,
            allScans = listOf(scanA, scanB),
            allExports = listOf(pdfExport),
            pendingUndos = pending,
            indexIncomplete = false,
        )
        assertTrue(scansOnly.scans.isEmpty())
        assertTrue(scansOnly.exports.isEmpty())
        assertTrue(scansOnly.hasAnyExportsUnfiltered)

        // Undo A restores A while B remains hidden.
        pending.remove("sA")
        val afterUndoA = LibrarySnapshotBuilder.build(
            activeFilter = LibraryFilter.ALL,
            allScans = listOf(scanA, scanB),
            allExports = listOf(pdfExport),
            pendingUndos = pending,
            indexIncomplete = false,
        )
        assertEquals(listOf("sA"), afterUndoA.scans.map { it.sessionId })
        assertTrue(afterUndoA.hasAnyScansUnfiltered)
        assertEquals(listOf("sB"), afterUndoA.pendingUndos.map { it.sessionId })
    }

    @Test
    fun `documents scans and qr filters partition rows accurately`() {
        val allExports = listOf(pdfExport, imgExport, qrExport)
        val docs = LibrarySnapshotBuilder.build(LibraryFilter.DOCUMENTS, listOf(scanA), allExports, emptyMap(), false)
        assertTrue(docs.scans.isEmpty())
        assertEquals(listOf("report.pdf"), docs.exports.map { it.displayName })

        val scans = LibrarySnapshotBuilder.build(LibraryFilter.SCANS, listOf(scanA), allExports, emptyMap(), false)
        assertEquals(listOf("sA"), scans.scans.map { it.sessionId })
        assertTrue(scans.exports.isEmpty())

        val qr = LibrarySnapshotBuilder.build(LibraryFilter.QR, listOf(scanA), allExports, emptyMap(), false)
        assertEquals(listOf(qrExport.displayName), qr.exports.map { it.displayName })
    }

    @Test
    fun `empty filtered view preserves hasAnyExportsUnfiltered so UI shows Show all instead of Explore tools`() {
        val videos = LibrarySnapshotBuilder.build(LibraryFilter.VIDEOS, listOf(scanA), listOf(pdfExport), emptyMap(), false)
        assertTrue(videos.scans.isEmpty())
        assertTrue(videos.exports.isEmpty())
        assertTrue(videos.hasAnyExportsUnfiltered)
        assertTrue(videos.hasAnyScansUnfiltered)
    }
}
