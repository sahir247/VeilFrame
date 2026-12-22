package com.veilframe.app.ui.library

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateUtils
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.veilframe.app.R
import com.veilframe.app.document.DocumentSession
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.library.LibraryExportRow
import com.veilframe.app.ui.compose.library.LibraryFilter
import com.veilframe.app.ui.compose.library.LibraryScanRow
import com.veilframe.app.ui.compose.library.LibraryUiState
import com.veilframe.app.ui.compose.library.PendingSessionUndo
import com.veilframe.app.ui.dialogs.VfFeedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * State-driven Library coordinator powering `LibraryComposeScreen`.
 * - Single immutable snapshot (`uiState`) prevents stranded headings and resurrection bugs.
 * - Independent per-session `6000ms` undo timers decoupled from Snackbar dismissal (Audit #03).
 * - Preserves `MediaStore.createDeleteRequest` consent flow across recreation.
 */
class LibraryCoordinator(
    private val activity: ComponentActivity,
    private val feedbackAnchor: () -> View,
    private val safStorageManager: SafStorageManager,
    private val scope: CoroutineScope,
    private val onResumeSession: (sessionId: String) -> Unit,
    private val onShareFile: (file: File?, mimeType: String, contentUri: Uri?) -> Unit,
    private val onExploreTools: () -> Unit,
) {
    var uiState by mutableStateOf(LibraryUiState())
        private set

    private val repository = LibraryExportIndex(activity)
    private var activeFilter: LibraryFilter = LibraryFilter.ALL
    private var cachedScans: List<LibraryScanRow> = emptyList()
    private var cachedExports: List<LibraryExportRow> = emptyList()
    private var cachedExportItems: Map<String, LibraryItem> = emptyMap()
    private var indexIncomplete: Boolean = false
    private var isLoading: Boolean = false

    private val pendingUndos = LinkedHashMap<String, PendingSessionUndo>()
    private val pendingDeleteTimers = mutableMapOf<String, Job>()

    private var refreshJob: Job? = null
    private var generation = 0L
    private var pendingDelete: Uri? = null
    private var pendingDeleteRetry = false

    private val deleteConsent = activity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val uri = pendingDelete
        val retry = pendingDeleteRetry
        pendingDelete = null
        pendingDeleteRetry = false
        if (uri != null && result.resultCode == Activity.RESULT_OK) {
            scope.launch(Dispatchers.Main.immediate) {
                val removed = withContext(Dispatchers.IO) {
                    try {
                        if (retry) activity.contentResolver.delete(uri, null, null) > 0
                        else repository.isConfirmedAbsent(uri)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
                if (!removed && !activity.isDestroyed) showDeleteFailure()
                if (!activity.isDestroyed) refresh()
            }
        }
    }

    private fun publishState() {
        uiState = LibrarySnapshotBuilder.build(
            activeFilter = activeFilter,
            allScans = cachedScans,
            allExports = cachedExports,
            pendingUndos = pendingUndos,
            indexIncomplete = indexIncomplete,
            isLoading = isLoading,
        )
    }

    fun selectFilter(filter: LibraryFilter) {
        if (activeFilter == filter) return
        activeFilter = filter
        publishState()
    }

    fun resumeScan(sessionId: String) = onResumeSession(sessionId)

    fun exploreTools() = onExploreTools()

    fun shareExport(row: LibraryExportRow) {
        onShareFile(row.file, row.mimeType, row.contentUri)
    }

    fun requestDeleteScan(scan: LibraryScanRow) {
        val sid = scan.sessionId
        if (sid in pendingUndos) return
        pendingUndos[sid] = PendingSessionUndo(sessionId = sid, title = scan.title)
        publishState()

        val job = scope.launch(Dispatchers.Main.immediate) {
            delay(UNDO_TIMEOUT_MS)
            commitDeleteScan(sid)
        }
        pendingDeleteTimers[sid] = job
    }

    fun undoDeleteScan(sessionId: String) {
        pendingDeleteTimers.remove(sessionId)?.cancel()
        if (pendingUndos.remove(sessionId) != null) {
            publishState()
            refresh()
        }
    }

    private suspend fun commitDeleteScan(sessionId: String) {
        pendingDeleteTimers.remove(sessionId)
        if (pendingUndos.remove(sessionId) == null) return
        val deleted = withContext(Dispatchers.IO) {
            runCatching { DocumentSession.deleteSession(activity, sessionId) }.getOrDefault(false)
        }
        if (!activity.isFinishing && !activity.isDestroyed) {
            if (!deleted) {
                VfFeedback.show(
                    feedbackAnchor(),
                    activity.getString(R.string.library_delete_session_failed),
                )
            }
            refresh()
        }
    }

    fun deleteExport(row: LibraryExportRow) {
        val item = cachedExportItems[row.identity] ?: return
        if (pendingDelete != null) return
        ++generation
        refreshJob?.cancel()
        scope.launch(Dispatchers.Main.immediate) {
            var permissionError: SecurityException? = null
            val deleted = withContext(Dispatchers.IO) {
                try {
                    repository.delete(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    permissionError = e
                    false
                } catch (e: Exception) {
                    android.util.Log.w("VeilFrame.Library", "Delete failed", e)
                    false
                }
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val permission = permissionError
            val contentUri = item.contentUri
            if (!deleted && contentUri != null && permission != null && requestDeleteConsent(contentUri)) {
                return@launch
            }
            if (!deleted) showDeleteFailure()
            refresh()
        }
    }

    fun saveState(out: Bundle) {
        out.putString("library_filter_name", activeFilter.name)
        pendingDelete?.let { out.putString("library_pending_delete", it.toString()) }
        out.putBoolean("library_pending_delete_retry", pendingDeleteRetry)
    }

    fun restoreState(state: Bundle) {
        val savedName = state.getString("library_filter_name")
        activeFilter = savedName?.let { runCatching { LibraryFilter.valueOf(it) }.getOrNull() }
            ?: LibraryFilter.ALL
        pendingDelete = state.getString("library_pending_delete")?.let(Uri::parse)
            ?.takeIf { it.scheme == "content" && it.authority == MediaStore.AUTHORITY }
        pendingDeleteRetry = pendingDelete != null && state.getBoolean("library_pending_delete_retry")
        publishState()
    }

    private fun showDeleteFailure() {
        VfFeedback.show(feedbackAnchor(), activity.getString(R.string.library_delete_export_failed))
    }

    private fun requestDeleteConsent(uri: Uri): Boolean {
        if (pendingDelete != null || uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return false
        return try {
            val sender = MediaStore.createDeleteRequest(activity.contentResolver, listOf(uri)).intentSender
            pendingDelete = uri
            pendingDeleteRetry = false
            deleteConsent.launch(IntentSenderRequest.Builder(sender).build())
            true
        } catch (_: Exception) {
            pendingDelete = null
            pendingDeleteRetry = false
            false
        }
    }

    fun refresh() {
        val token = ++generation
        refreshJob?.cancel()
        isLoading = cachedScans.isEmpty() && cachedExports.isEmpty()
        publishState()

        refreshJob = scope.launch(Dispatchers.Main.immediate) {
            val loaded = withContext(Dispatchers.IO) {
                val sessions = DocumentSession.listSavedSessions(activity)
                val indexed = repository.loadWithStatus()
                val scans = sessions.map { meta ->
                    LibraryScanRow(
                        sessionId = meta.sessionId,
                        title = meta.title,
                        subtitle = activity.getString(
                            R.string.library_session_metadata,
                            activity.resources.getQuantityString(R.plurals.library_page_count, meta.pageCount, meta.pageCount),
                            DateUtils.getRelativeTimeSpanString(meta.lastModifiedAt),
                        ),
                        updatedAt = meta.lastModifiedAt,
                        thumbnailPath = meta.thumbnailPath,
                    )
                }
                val exports = indexed.items.map { item ->
                    LibraryExportRow(
                        identity = item.identity,
                        file = item.file,
                        contentUri = item.contentUri,
                        displayName = item.displayName,
                        mimeType = item.mimeType,
                        sizeBytes = item.size,
                        sizeLabel = safStorageManager.formatBytes(item.size),
                        modifiedAt = item.modifiedAt,
                        isQrExport = item.isQrExport,
                    )
                }
                Triple(scans, exports to indexed.items.associateBy { it.identity }, indexed.incomplete)
            }
            if (token != generation || activity.isFinishing || activity.isDestroyed) return@launch
            cachedScans = loaded.first
            cachedExports = loaded.second.first
            cachedExportItems = loaded.second.second
            indexIncomplete = loaded.third
            isLoading = false
            publishState()
        }
    }

    companion object {
        const val UNDO_TIMEOUT_MS = 6_000L
    }
}
