package com.veilframe.app.ui.library

import android.app.Activity
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutLibraryBinding
import com.veilframe.app.databinding.LayoutLibraryHeaderBinding
import com.veilframe.app.document.DocumentSession
import com.veilframe.app.storage.SafStorageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Owns lifecycle-bound refresh and user actions; item rendering and indexing are separate. */
class LibraryCoordinator(
    private val activity: Activity,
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

    fun init() {
        binding.root.layoutManager = LinearLayoutManager(activity)
        binding.root.adapter = ConcatAdapter(LibraryHeaderAdapter(header.root), rows)
        header.btnLibraryExploreTools.setOnClickListener { onExploreTools() }
        header.chipGroupLibraryFilter.setOnCheckedStateChangeListener { _, _ -> refresh() }
    }

    fun refresh() {
        val token = ++generation
        refreshJob?.cancel()
        val filter = header.chipGroupLibraryFilter.checkedChipId
        refreshJob = scope.launch(Dispatchers.Main.immediate) {
            val result = withContext(Dispatchers.IO) {
                val sessions = DocumentSession.listSavedSessions(activity)
                val exports = repository.load().filter { it.matchesFilter(filter) }
                buildList<LibraryRow> {
                    if (sessions.isNotEmpty()) add(LibraryRow.SessionHeading)
                    sessions.forEach { add(LibraryRow.Session(it)) }
                    exports.forEach { add(LibraryRow.Export(it)) }
                }
            }
            if (token != generation || activity.isFinishing || activity.isDestroyed) return@launch
            header.containerLibraryEmpty.visibility = if (result.isEmpty()) View.VISIBLE else View.GONE
            rows.submitList(result)
        }
    }

    private fun confirmDelete(row: LibraryRow) {
        val title: Int
        val message: Int
        val name: String
        when (row) {
            is LibraryRow.Session -> {
                title = R.string.library_delete_session_title
                message = R.string.library_delete_session_message
                name = row.session.title
            }
            is LibraryRow.Export -> {
                title = R.string.library_delete_export_title
                message = R.string.library_delete_export_message
                name = row.item.displayName
            }
            LibraryRow.SessionHeading -> return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(activity.getString(message, name))
            .setNegativeButton(R.string.ui_cancel, null)
            .setPositiveButton(R.string.ui_delete) { _, _ ->
                ++generation
                refreshJob?.cancel()
                scope.launch(Dispatchers.Main.immediate) {
                    val deleted = withContext(Dispatchers.IO) {
                        try {
                            when (row) {
                                is LibraryRow.Session -> DocumentSession.deleteSession(activity, row.session.sessionId)
                                is LibraryRow.Export -> repository.delete(row.item)
                                LibraryRow.SessionHeading -> false
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.w("VeilFrame.Library", "Delete failed", e)
                            false
                        }
                    }
                    if (activity.isFinishing || activity.isDestroyed) return@launch
                    if (!deleted) Toast.makeText(activity,
                        if (row is LibraryRow.Session) R.string.library_delete_session_failed
                        else R.string.library_delete_export_failed, Toast.LENGTH_LONG).show()
                    refresh()
                }
            }.show()
    }
}
