package com.veilframe.app.document

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/** Main-thread registry. A replaced job cannot remove its successor. */
internal class ScannerPageJobs(
    private val scope: CoroutineScope,
    private val onUnblurChanged: (String, Boolean) -> Unit = { _, _ -> },
) {
    private val unblurring = mutableSetOf<String>()
    fun isUnblurring(page: String): Boolean = page in unblurring
    val hasPendingUnblur: Boolean get() = unblurring.isNotEmpty()

    private fun markUnblur(page: String, running: Boolean) {
        val changed = if (running) unblurring.add(page) else unblurring.remove(page)
        if (changed) onUnblurChanged(page, running)
    }

    private val jobs = mutableMapOf<String, Job>()
    val hasPending: Boolean get() = jobs.isNotEmpty()
    fun isPending(page: String): Boolean = page in jobs

    fun replace(page: String, unblur: Boolean = false, block: suspend CoroutineScope.() -> Unit) {
        val previous = jobs.remove(page)
        lateinit var next: Job
        next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (jobs[page] === next) {
                    jobs.remove(page)
                    markUnblur(page, false)
                }
            }
        }
        jobs[page] = next
        markUnblur(page, unblur)
        previous?.cancel()
        if (!next.start() && jobs[page] === next) cancel(page)
    }

    fun cancel(page: String) {
        jobs.remove(page)?.cancel()
        markUnblur(page, false)
    }
    fun cancelAll() {
        val retiring = jobs.values.toList()
        jobs.clear()
        unblurring.toList().forEach { markUnblur(it, false) }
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
