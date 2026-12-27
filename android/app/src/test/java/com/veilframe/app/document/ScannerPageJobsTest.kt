package com.veilframe.app.document

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ScannerPageJobsTest {
    @Test fun replacementKeepsSuccessorRegisteredWhenOldJobFinishes() = runTest {
        val jobs = ScannerPageJobs(this)
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        jobs.replace("page") { first.await() }
        runCurrent()
        jobs.replace("page") { second.await() }
        runCurrent()
        assertTrue(jobs.hasPending)
        second.complete(Unit)
        runCurrent()
        assertFalse(jobs.hasPending)
    }

    @Test fun unblurProgressEndsOnTheRightPageEvenAfterSwitchOrReplacement() = runTest {
        val changes = mutableListOf<Pair<String, Boolean>>()
        val jobs = ScannerPageJobs(this) { page, running -> changes += page to running }
        val finish = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        jobs.replace("one", unblur = true) { finish.await() }
        jobs.replace("two", unblur = true) { never.await() }
        runCurrent()
        jobs.replace("two") { never.await() }
        runCurrent()
        assertFalse(jobs.isUnblurring("two"))
        assertTrue(jobs.isUnblurring("one"))
        finish.complete(Unit)
        runCurrent()
        assertTrue(jobs.hasPending)
        assertFalse(jobs.hasPendingUnblur)
        assertEquals(listOf("one" to true, "two" to true, "two" to false, "one" to false), changes)
        jobs.cancelAll()
    }

    @Test fun cancellingOnePageDoesNotRetireOthers() = runTest {
        val jobs = ScannerPageJobs(this)
        val never = CompletableDeferred<Unit>()
        jobs.replace("one") { never.await() }
        jobs.replace("two") { never.await() }
        runCurrent()
        jobs.cancel("one")
        runCurrent()
        assertTrue(jobs.hasPending)
        jobs.cancelAll()
        runCurrent()
        assertFalse(jobs.hasPending)
    }

    @Test fun orphanOutputIsDisposedExactlyOnceAndTransferredOutputIsNot() {
        val disposed = mutableListOf<String>()
        val output = ScannerWorkerOutput<String> { disposed.add(it) }
        output.record("orphan")
        output.discard()
        output.discard()
        output.record("adopted")
        output.transfer()
        output.discard()
        assertEquals(listOf("orphan"), disposed)
    }
}
