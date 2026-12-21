package com.veilframe.app.ui.library

import android.app.Activity
import android.app.RecoverableSecurityException
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.recyclerview.widget.ConcatAdapter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutLibraryBinding
import com.veilframe.app.databinding.LayoutLibraryHeaderBinding
import com.veilframe.app.document.DocumentSession
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.dialogs.showWithTypography
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Owns lifecycle-bound refresh and user actions; item rendering and indexing are separate. */
class LibraryCoordinator(
    private val activity: ComponentActivity,
    private val binding: LayoutLibraryBinding,
    private val safStorageManager: SafStorageManager,
    private val scope: CoroutineScope,
    private val onResumeSession: (sessionId: String) -> Unit,
    private val onShareFile: (file: File?, mimeType: String, contentUri: Uri?) -> Unit,
    private val onExploreTools: () -> Unit
) {
    private val header = LayoutLibraryHeaderBinding.inflate(LayoutInflater.from(activity), binding.root, false)
    private val repository = LibraryExportIndex(activity)
    private val rows = LibraryRowsAdapter(
        formatBytes = safStorageManager::formatBytes,
        onOpen = { row ->
            when (row) {
                is LibraryRow.Session -> onResumeSession(row.session.sessionId)
                is LibraryRow.Export -> onShareFile(row.item.file, row.item.mimeType, row.item.contentUri)
                LibraryRow.SessionHeading -> Unit
            }
        },
        onDelete = ::confirmDelete
    )
    private var refreshJob: Job? = null
    private var generation = 0L
    private var pendingDelete: Uri? = null
    private var pendingDeleteRetry = false
    private var warnedIncompleteIndex = false
    private val deleteConsent = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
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
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { false }
                }
                if (!removed && !activity.isDestroyed) showDeleteFailure()
                if (!activity.isDestroyed) refresh()
            }
        }
    }

    fun init() {
        binding.root.adapter = ConcatAdapter(LibraryHeaderAdapter(header.root), rows)
        header.btnLibraryExploreTools.setOnClickListener { onExploreTools() }
        header.chipGroupLibraryFilter.setOnCheckedStateChangeListener { _, _ -> refresh() }
    }

    fun saveState(out: Bundle) {
        out.putInt("library_filter", header.chipGroupLibraryFilter.checkedChipId)
        pendingDelete?.let { out.putString("library_pending_delete", it.toString()) }
        out.putBoolean("library_pending_delete_retry", pendingDeleteRetry)
    }

    fun restoreState(state: Bundle) {
        val filter = state.getInt("library_filter", R.id.chipLibraryAll)
        if (filter in setOf(R.id.chipLibraryAll, R.id.chipLibraryImages, R.id.chipLibraryVideos,
                R.id.chipLibraryDocs, R.id.chipLibraryQr)) header.chipGroupLibraryFilter.check(filter)
        pendingDelete = state.getString("library_pending_delete")?.let(Uri::parse)
            ?.takeIf { it.scheme == "content" && it.authority == MediaStore.AUTHORITY }
        pendingDeleteRetry = pendingDelete != null && state.getBoolean("library_pending_delete_retry")
    }

    private fun showDeleteFailure() {
        com.veilframe.app.ui.dialogs.VfFeedback.show(
            header.root,
            activity.getString(R.string.library_delete_export_failed),
        )
    }

    private fun requestDeleteConsent(uri: Uri, error: SecurityException): Boolean {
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
        val filter = header.chipGroupLibraryFilter.checkedChipId
        refreshJob = scope.launch(Dispatchers.Main.immediate) {
            val result = withContext(Dispatchers.IO) {
                val sessions = DocumentSession.listSavedSessions(activity)
                val indexed = repository.loadWithStatus()
                val exports = indexed.items.filter { it.matchesFilter(filter) }
                val resultRows = buildList<LibraryRow> {
                    if (sessions.isNotEmpty()) add(LibraryRow.SessionHeading)
                    sessions.forEach { add(LibraryRow.Session(it)) }
                    exports.forEach { add(LibraryRow.Export(it)) }
                }
                resultRows to indexed.incomplete
            }
            if (token != generation || activity.isFinishing || activity.isDestroyed) return@launch
            header.containerLibraryEmpty.visibility = if (result.first.isEmpty()) View.VISIBLE else View.GONE
            rows.submitList(result.first)
            if (result.second && !warnedIncompleteIndex) {
                com.veilframe.app.ui.dialogs.VfFeedback.show(
                    header.root,
                    activity.getString(R.string.library_index_incomplete),
                )
            }
            warnedIncompleteIndex = result.second
        }
    }

    private val pendingUndoSessionIds = mutableSetOf<String>()

    private fun confirmDelete(row: LibraryRow) {
        when (row) {
            is LibraryRow.Session -> {
                // Reversible local session removal: remove immediately and defer disk delete until Snackbar timeout (#19).
                val sid = row.session.sessionId
                pendingUndoSessionIds.add(sid)
                val currentList = rows.currentList.filterNot { it is LibraryRow.Session && it.session.sessionId == sid }
                rows.submitList(currentList)
                header.containerLibraryEmpty.visibility = if (currentList.isEmpty()) View.VISIBLE else View.GONE
                com.veilframe.app.ui.dialogs.VfFeedback.show(
                    anchor = header.root,
                    message = "Removed \"${row.session.title.take(28)}\"",
                    durationMs = 6000,
                    actionLabel = "Undo",
                    onAction = {
                        if (pendingUndoSessionIds.remove(sid)) {
                            refresh()
                        }
                    },
                    onDismissed = { event ->
                        if (event != com.google.android.material.snackbar.Snackbar.Callback.DISMISS_EVENT_ACTION &&
                            pendingUndoSessionIds.remove(sid)
                        ) {
                            scope.launch(Dispatchers.IO) {
                                val deleted = runCatching { DocumentSession.deleteSession(activity, sid) }
                                    .getOrDefault(false)
                                withContext(Dispatchers.Main) {
                                    if (!activity.isFinishing && !activity.isDestroyed) {
                                        if (!deleted) {
                                            com.veilframe.app.ui.dialogs.VfFeedback.show(
                                                header.root,
                                                activity.getString(R.string.library_delete_session_failed),
                                            )
                                        }
                                        refresh()
                                    }
                                }
                            }
                        }
                    },
                )
            }
            is LibraryRow.Export -> {
                val name = row.item.displayName
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.library_delete_export_title)
                    .setMessage(activity.getString(R.string.library_delete_export_message, name))
                    .setNegativeButton(R.string.ui_cancel, null)
                    .setPositiveButton("Delete \"${name.take(20)}\"") { _, _ ->
                        if (pendingDelete != null) return@setPositiveButton
                        ++generation
                        refreshJob?.cancel()
                        scope.launch(Dispatchers.Main.immediate) {
                            var permissionError: SecurityException? = null
                            val deleted = withContext(Dispatchers.IO) {
                                try {
                                    repository.delete(row.item)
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
                            val contentUri = row.item.contentUri
                            if (!deleted && contentUri != null && permission != null && requestDeleteConsent(contentUri, permission)) return@launch
                            if (!deleted) com.veilframe.app.ui.dialogs.VfFeedback.show(
                                header.root,
                                activity.getString(R.string.library_delete_export_failed),
                            )
                            refresh()
                        }
                    }.showWithTypography()
            }
            LibraryRow.SessionHeading -> return
        }
    }
}
