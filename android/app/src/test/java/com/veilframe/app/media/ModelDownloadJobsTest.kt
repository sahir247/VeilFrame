package com.veilframe.app.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelDownloadJobsTest {
    @Test fun cancelledWorkerCannotReportProgressOrFinishItsRetry() = runTest {
        val jobs = ModelDownloadJobs(this, StandardTestDispatcher(testScheduler))
        val unblockOld = CompletableDeferred<Unit>()
        val unblockRetry = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        jobs.start("portrait", { post ->
            withContext(NonCancellable) {
                unblockOld.await()
                post { events.add("stale progress") }
                error("late failure")
            }
        }) { events.add("stale finish") }
        runCurrent()
        jobs.cancel("portrait")
        jobs.start("portrait", { post ->
            post { events.add("retry progress") }
            unblockRetry.await()
        }) { failure ->
            assertNull(failure)
            events.add("retry success")
        }
        runCurrent()
        unblockOld.complete(Unit)
        runCurrent()
        assertEquals(listOf("retry progress"), events)
        unblockRetry.complete(Unit)
        runCurrent()
        assertEquals(listOf("retry progress", "retry success"), events)
    }

    @Test fun failureReleasesIdAndDoesNotCancelOtherModels() = runTest {
        val jobs = ModelDownloadJobs(this, StandardTestDispatcher(testScheduler))
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        jobs.start("other", { gate.await() }) { events.add("other") }
        jobs.start("portrait", { error("offline") }) { events.add(it?.message ?: "unexpected success") }
        runCurrent()
        jobs.start("portrait", {}) { events.add("ready") }
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("offline", "ready", "other"), events)
    }
}
