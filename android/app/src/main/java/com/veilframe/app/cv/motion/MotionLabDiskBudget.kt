package com.veilframe.app.cv.motion

import java.io.File
import java.io.InputStream
import com.veilframe.app.storage.VideoSourceStaging
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Bounded cache-workspace guard. The legacy JPEG bridge can consume large
 * temporary storage (source copy, input JPEGs, synthesized JPEGs, MP4).
 * Refuse low storage explicitly instead of completing a partial gallery file
 * or exhausting space while an encoder owns the output.
 *
 * This reserve is a failure guard, not an estimate that the entire job fits;
 * source-frame and duration caps remain independent.
 */
object MotionLabDiskBudget {
    const val RESERVED_FREE_BYTES: Long = VideoSourceStaging.RESERVED_FREE_BYTES

    fun requireHeadroom(workDirectory: File, upcomingBytes: Long = 0) =
        VideoSourceStaging.requireHeadroom(workDirectory, upcomingBytes)

    fun hasHeadroom(usableBytes: Long, upcomingBytes: Long = 0): Boolean =
        VideoSourceStaging.hasHeadroom(usableBytes, upcomingBytes)

    suspend fun stageInput(input: InputStream, output: File, directory: File): Long =
        VideoSourceStaging.stageInput(input, output, directory)

    /** A sampled safety guard, not a hard disk reservation. */
    internal suspend fun <T> monitor(
        check: () -> Unit, intervalMs: Long = 250, block: suspend () -> T
    ): T = coroutineScope {
        require(intervalMs > 0)
        check()
        val watcher = launch {
            while (isActive) {
                delay(intervalMs)
                check()
            }
        }
        try {
            block().also { check() }
        } finally {
            watcher.cancel()
        }
    }
}
