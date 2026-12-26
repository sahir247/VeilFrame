package com.veilframe.app.media

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** All registry access and delivery use the service's main-thread scope.
 * Only the transfer runs on IO. A cancelled worker may still finish its last
 * blocking read, but cannot deliver progress or retire a retry of the same ID.
 */
internal class ModelDownloadJobs(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val jobs = mutableMapOf<String, Job>()

    fun start(
        id: String,
        transfer: suspend (post: (() -> Unit) -> Unit) -> Unit,
        finished: (Exception?) -> Unit,
    ) {
        check(id !in jobs)
        lateinit var owner: Job
        owner = scope.launch(start = CoroutineStart.LAZY) {
            val failure = try {
                withContext(io) {
                    transfer { event ->
                        scope.launch { if (jobs[id] === owner) event() }
                    }
                }
                null
            } catch (e: Exception) {
                e
            }
            if (jobs[id] === owner) {
                jobs.remove(id)
                finished(failure)
            }
        }
        jobs[id] = owner
        owner.start()
    }

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
    }

    fun cancelAll() {
        val retiring = jobs.values.toList()
        jobs.clear()
        retiring.forEach { it.cancel() }
    }
}
