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
import androidx.recyclerview.widget.LinearLayoutManager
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
        binding.root.layoutManager = LinearLayoutManager(activity)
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
        Toast.makeText(activity, R.string.library_delete_export_failed, Toast.LENGTH_LONG).show()
    }

    private fun requestDeleteConsent(uri: Uri, error: SecurityException): Boolean {
        if (pendingDelete != null || uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return false
        return try {
            val retry = Build.VERSION.SDK_INT == 29 && error is RecoverableSecurityException
            val sender = when {
                Build.VERSION.SDK_INT >= 30 -> MediaStore.createDeleteRequest(activity.contentResolver, listOf(uri)).intentSender
                Build.VERSION.SDK_INT >= 29 && retry -> (error as RecoverableSecurityException).userAction.actionIntent.intentSender
                else -> return false
            }
            pendingDelete = uri
            pendingDeleteRetry = retry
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
                Toast.makeText(activity, R.string.library_index_incomplete, Toast.LENGTH_LONG).show()
            }
            warnedIncompleteIndex = result.second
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
                if (pendingDelete != null) return@setPositiveButton
                ++generation
                refreshJob?.cancel()
                scope.launch(Dispatchers.Main.immediate) {
                    var permissionError: SecurityException? = null
                    val deleted = withContext(Dispatchers.IO) {
                        try {
                            when (row) {
                                is LibraryRow.Session -> DocumentSession.deleteSession(activity, row.session.sessionId)
                                is LibraryRow.Export -> repository.delete(row.item)
                                LibraryRow.SessionHeading -> false
                            }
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
                    val uri = (row as? LibraryRow.Export)?.item?.contentUri
                    val permission = permissionError
                    if (!deleted && uri != null && permission != null && requestDeleteConsent(uri, permission)) return@launch
                    if (!deleted) Toast.makeText(activity,
                        if (row is LibraryRow.Session) R.string.library_delete_session_failed
                        else R.string.library_delete_export_failed, Toast.LENGTH_LONG).show()
                    refresh()
                }
            }.showWithTypography()
    }
}
