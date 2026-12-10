package com.veilframe.app.storage

import java.io.File
import java.io.InputStream
import java.io.IOException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Pure storage admission; shared by Video Studio and Motion Lab without loading native CV. */
object VideoSourceStaging {
    const val RESERVED_FREE_BYTES: Long = 256L * 1024L * 1024L

    fun requireHeadroom(workDirectory: File, upcomingBytes: Long = 0) {
        require(workDirectory.isDirectory) { "Video cache directory is unavailable" }
        val usable = workDirectory.usableSpace
        check(hasHeadroom(usable, upcomingBytes)) {
            "Video staging needs at least 256 MiB free working storage; " +
                "available: ${usable / (1024L * 1024L)} MiB. Free space or shorten the video."
        }
    }

    fun hasHeadroom(usableBytes: Long, upcomingBytes: Long = 0): Boolean =
        upcomingBytes >= 0 && usableBytes >= RESERVED_FREE_BYTES &&
            upcomingBytes <= usableBytes - RESERVED_FREE_BYTES

    /** Copy directly into an owned file, maintaining reserve before each write. */
    suspend fun stageInput(input: InputStream, output: File, directory: File): Long {
        val buffer = ByteArray(1024 * 1024)
        var copied = 0L
        output.outputStream().use { sink ->
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw IOException("Video source made no read progress")
                requireHeadroom(directory, n.toLong())
                sink.write(buffer, 0, n)
                copied = Math.addExact(copied, n.toLong())
            }
        }
        // A provider may cancel the job during its last blocking read or
        // during stream close. Never publish a successful staged result then.
        coroutineContext.ensureActive()
        check(copied > 0 && output.length() == copied) { "Empty or incomplete video source" }
        return copied
    }

}
