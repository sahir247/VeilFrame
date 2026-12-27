package com.veilframe.app.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Called on Main. Restored originals live on disk and must retain their full crop coordinates. */
internal class ScannerCropLoader(
    private val scope: CoroutineScope,
    private val onLoading: (Boolean) -> Unit,
    private val decode: (String) -> Bitmap? = { BitmapFactory.decodeFile(it) },
) {
    // A cancelled BitmapFactory decode can keep running until the native call returns.
    private val io = Dispatchers.IO.limitedParallelism(1)
    private var pending: Job? = null
    private var owner: String? = null

    fun cancelUnless(pageId: String?) {
        if (owner != pageId) cancel()
    }

    fun cancel() {
        val job = pending ?: return
        pending = null
        owner = null
        job.cancel()
        onLoading(false)
    }

    fun request(
        pageId: String,
        path: String,
        cached: Bitmap?,
        current: () -> Boolean,
        deliver: (Bitmap?) -> Unit,
    ) {
        cancel()
        if (!current()) return
        if (cached != null && !cached.isRecycled) {
            deliver(cached)
            return
        }

        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            var owned: Bitmap? = null
            try {
                val image = try {
                    withContext(io) {
                        decode(path).also { owned = it }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: OutOfMemoryError) {
                    null
                } catch (_: Exception) {
                    null
                }
                if (pending === job && current()) {
                    // The dialog or the CV worker now borrows the image. Do not
                    // keep a full-resolution bitmap on every restored page.
                    owned = null
                    deliver(image)
                }
            } finally {
                owned?.recycle()
                if (pending === job) {
                    pending = null
                    owner = null
                    onLoading(false)
                }
            }
        }
        pending = job
        owner = pageId
        onLoading(true)
        if (!job.start() && pending === job) cancel()
    }
}
