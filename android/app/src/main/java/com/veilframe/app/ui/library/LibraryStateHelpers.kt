package com.veilframe.app.ui.library

import com.veilframe.app.ui.compose.library.LibraryExportRow
import com.veilframe.app.ui.compose.library.LibraryFilter
import com.veilframe.app.ui.compose.library.LibraryScanRow
import com.veilframe.app.ui.compose.library.LibraryUiState
import com.veilframe.app.ui.compose.library.PendingSessionUndo

/**
 * Pure snapshot projection and pending-undo tracker backing [LibraryCoordinator].
 * Ensures double-delete A→B, filter switches, and Undo never resurrect pending deletes or leave
 * stranded section headings (Audit #03).
 */
internal object LibrarySnapshotBuilder {

    fun build(
        activeFilter: LibraryFilter,
        allScans: List<LibraryScanRow>,
        allExports: List<LibraryExportRow>,
        pendingUndos: Map<String, PendingSessionUndo>,
        indexIncomplete: Boolean,
        isLoading: Boolean = false,
    ): LibraryUiState {
        val visibleScans = if (activeFilter == LibraryFilter.ALL || activeFilter == LibraryFilter.SCANS) {
            allScans.filterNot { it.sessionId in pendingUndos }
        } else {
            emptyList()
        }
        val visibleExports = if (activeFilter == LibraryFilter.SCANS) {
            emptyList()
        } else {
            allExports.filter { matchesExportFilter(it, activeFilter) }
        }
        val nonPendingScanCount = allScans.count { it.sessionId !in pendingUndos }
        return LibraryUiState(
            activeFilter = activeFilter,
            scans = visibleScans,
            exports = visibleExports,
            hasAnyExportsUnfiltered = allExports.isNotEmpty(),
            hasAnyScansUnfiltered = nonPendingScanCount > 0,
            indexIncomplete = indexIncomplete,
            pendingUndos = pendingUndos.values.toList(),
            isLoading = isLoading,
        )
    }

    fun matchesExportFilter(item: LibraryExportRow, filter: LibraryFilter): Boolean = when (filter) {
        LibraryFilter.ALL -> true
        LibraryFilter.SCANS -> false
        LibraryFilter.IMAGES -> item.mimeType.startsWith("image/")
        LibraryFilter.VIDEOS -> item.mimeType.startsWith("video/")
        LibraryFilter.DOCUMENTS -> item.mimeType.startsWith("text/") ||
            item.mimeType == "application/pdf" ||
            item.mimeType == "application/json" ||
            item.mimeType.startsWith("application/vnd.openxmlformats-officedocument.") ||
            item.displayName.endsWith(".aibundle", ignoreCase = true)
        LibraryFilter.QR -> item.isQrExport
    }
}
