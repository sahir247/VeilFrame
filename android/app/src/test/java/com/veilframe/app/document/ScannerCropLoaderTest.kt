package com.veilframe.app.document

import android.graphics.Bitmap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = android.app.Application::class)
class ScannerCropLoaderTest {
    private fun bitmap() = Bitmap.createBitmap(517, 503, Bitmap.Config.ARGB_8888)

    @Test fun cachedOriginalOpensImmediatelyWithoutDecodingOrRecycling() = runBlocking {
        val original = bitmap()
        val loader = ScannerCropLoader(this, { error("Unexpected progress") }) { error("Unexpected decode") }
        var shown: Bitmap? = null
        loader.request("A", "a", original, { true }) { shown = it }
        loader.cancel()
        assertSame(original, shown)
        assertFalse(original.isRecycled)
        original.recycle()
    }

    @Test fun fullResolutionDecodeLeavesCallerThreadAndReturnsToIt() = runBlocking {
        val caller = Thread.currentThread()
        val progress = mutableListOf<Boolean>()
        val loader = ScannerCropLoader(this, { progress.add(it) }) {
            assertNotSame(caller, Thread.currentThread())
            bitmap()
        }
        var shown: Bitmap? = null
        loader.request("A", "a", null, { true }) {
            assertSame(caller, Thread.currentThread())
            shown = it
        }
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(true, false), progress)
        val result = requireNotNull(shown)
        assertEquals(517 to 503, result.width to result.height)
        result.recycle()
    }

    @Test fun switchingPagesWhileDecodeRunsDisposesOnlyTheStaleImage() = runBlocking {
        val stale = bitmap()
        val next = bitmap()
        val started = CompletableDeferred<Unit>()
        val unblock = CountDownLatch(1)
        val progress = mutableListOf<Boolean>()
        val loader = ScannerCropLoader(this, { progress.add(it) }) {
            started.complete(Unit)
            check(unblock.await(5, TimeUnit.SECONDS))
            stale
        }
        loader.request("A", "a", null, { true }) { error("Stale editor opened") }
        started.await()
        loader.cancelUnless("B")
        loader.request("B", "b", next, { true }) { assertSame(next, it) }
        unblock.countDown()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(true, false), progress)
        assertTrue(stale.isRecycled)
        assertFalse(next.isRecycled)
        next.recycle()
    }

    @Test fun changesAndAllocationFailureCannotLeaveLoadingOrShowAStaleEditor() = runBlocking {
        val stale = bitmap()
        val progress = mutableListOf<Boolean>()
        val loader = ScannerCropLoader(this, { progress.add(it) }) {
            if (it == "bad") throw OutOfMemoryError("test")
            stale
        }
        var current = true
        loader.request("A", "a", null, { current }) { error("Outdated edit") }
        current = false
        coroutineContext.job.children.toList().joinAll()
        assertTrue(stale.isRecycled)
        var failed = false
        loader.request("A", "bad", null, { true }) { failed = it == null }
        coroutineContext.job.children.toList().joinAll()
        assertTrue(failed)
        assertEquals(listOf(true, false, true, false), progress)
    }
}
