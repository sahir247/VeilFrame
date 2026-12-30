package com.veilframe.app.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.veilframe.app.ui.compose.library.PendingSessionUndo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One deadline for the whole visible batch. Never retain an Activity or its views. */
internal class ScanRemovalModel : ViewModel() {
    data class State(
        val pending: Map<String, PendingSessionUndo> = emptyMap(),
        val committing: Set<String> = emptySet(),
        val completed: Long = 0,
        val failures: Long = 0,
    )

    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()
    private var timer: Job? = null

    fun stage(row: PendingSessionUndo, delete: suspend (String) -> Boolean) {
        val before = current.value
        if (row.sessionId in before.pending || row.sessionId in before.committing) return
        timer?.cancel()
        val batch = before.pending + (row.sessionId to row)
        current.value = before.copy(pending = batch)
        timer = viewModelScope.launch {
            delay(LibraryCoordinator.UNDO_TIMEOUT_MS)
            // Detach the expired batch before suspending. Later Undo only controls new requests.
            timer = null
            val ids = batch.keys
            current.value = current.value.copy(
                pending = emptyMap(),
                committing = current.value.committing + ids,
            )
            var failed = false
            for (id in ids) {
                try {
                    if (!delete(id)) failed = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                }
            }
            val latest = current.value
            current.value = latest.copy(
                committing = latest.committing - ids,
                completed = latest.completed + 1,
                failures = latest.failures + if (failed) 1L else 0L,
            )
        }
    }

    fun undoAll() {
        timer?.cancel()
        timer = null
        current.value = current.value.copy(pending = emptyMap())
    }
}
