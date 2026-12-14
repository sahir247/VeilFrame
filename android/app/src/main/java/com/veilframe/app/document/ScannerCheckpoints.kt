package com.veilframe.app.document

import android.content.Context
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * One running write and one newest pending snapshot per document.
 * Coalesced callers observe the actual newer write, never a premature success.
 * This scope belongs to the process, not an Activity.
 */
internal class ScannerCheckpointWriter<T>(
    private val scope: CoroutineScope,
    private val write: suspend (T) -> Boolean
) {
    private data class Request<T>(val input: T, val completion: CompletableDeferred<Boolean>)
    private val lock = Any()
    private val pending = mutableMapOf<String, Request<T>>()
    private val running = mutableSetOf<String>()
    private val latest = mutableMapOf<String, Deferred<Boolean>>()

    fun submit(id: String, input: T): Deferred<Boolean> = synchronized(lock) {
        val completion = pending[id]?.completion ?: CompletableDeferred()
        pending[id] = Request(input, completion)
        latest[id] = completion
        if (running.add(id)) scope.launch { drain(id) }
        completion
    }

    suspend fun awaitLatest(id: String): Boolean? {
        var observed = synchronized(lock) { latest[id] } ?: return null
        while (true) {
            val saved = observed.await()
            val newer = synchronized(lock) { latest[id] }
            if (newer == null || newer === observed) return saved
            observed = newer
        }
    }

    private suspend fun drain(id: String) {
        while (true) {
            val request = synchronized(lock) {
                pending.remove(id) ?: run {
                    running.remove(id)
                    latest.remove(id)
                    return
                }
            }
            val saved = try { write(request.input) }
            catch (_: Exception) { false }
            catch (_: OutOfMemoryError) { false }
            request.completion.complete(saved)
        }
    }
}

internal object ScannerCheckpoints {
    private data class Input(val context: Context, val session: DocumentSession, val snapshot: DocumentSession.SaveSnapshot)
    private val writer = ScannerCheckpointWriter<Input>(CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
        it.session.saveToDisk(it.context, it.snapshot)
    }

    fun submit(context: Context, session: DocumentSession, snapshot: DocumentSession.SaveSnapshot): Deferred<Boolean> =
        writer.submit(snapshot.sessionId, Input(context.applicationContext, session, snapshot))

    suspend fun awaitLatest(id: String): Boolean? = writer.awaitLatest(id)
}

/** Only configuration recreation retains this copy; no bitmap or document text enters a Bundle. */
internal class ScannerRecreationStore : ViewModel() {
    private var snapshot: DocumentSession? = null
    fun replace(value: DocumentSession?) { snapshot = value }
    fun peek(id: String): DocumentSession? = snapshot?.takeIf { it.id == id }
    fun retainOnly(id: String) { if (snapshot?.id != id) snapshot = null }
    fun clearIf(id: String) { if (snapshot?.id == id) snapshot = null }
    override fun onCleared() { snapshot = null; super.onCleared() }
}
