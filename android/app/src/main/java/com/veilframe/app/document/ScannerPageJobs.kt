package com.veilframe.app.document

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/** Main-thread registry. A replaced job cannot remove its successor. */
internal class ScannerPageJobs(private val scope: CoroutineScope) {
    private val jobs = mutableMapOf<String, Job>()
    val hasPending: Boolean get() = jobs.isNotEmpty()

    fun replace(page: String, block: suspend CoroutineScope.() -> Unit) {
        val previous = jobs.remove(page)
        lateinit var next: Job
        next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (jobs[page] === next) jobs.remove(page)
            }
        }
        jobs[page] = next
        previous?.cancel()
        if (!next.start() && jobs[page] === next) jobs.remove(page)
    }

    fun cancel(page: String) { jobs.remove(page)?.cancel() }
    fun cancelAll() {
        val retiring = jobs.values.toList()
        jobs.clear()
        retiring.forEach { it.cancel() }
    }
}

/** Retain a result even if coroutine cancellation prevents Deferred delivery. */
internal class ScannerWorkerOutput<T : Any>(private val dispose: (T) -> Unit) {
    private val value = AtomicReference<T?>(null)
    fun record(output: T) { check(value.compareAndSet(null, output)) }
    fun transfer() { value.getAndSet(null) }
    fun discard() { value.getAndSet(null)?.let(dispose) }
}
