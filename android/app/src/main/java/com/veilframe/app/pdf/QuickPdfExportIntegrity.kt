package com.veilframe.app.pdf

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object QuickPdfExportIntegrity {
    /** SAF display names are untrusted; never allow paths or control characters in ZIP entries. */
    fun safeStem(input: String): String =
        input.map { c -> if (c.isLetterOrDigit() || c in " ._-") c else '_' }
            .joinToString("").take(100).trim(' ', '.').ifBlank { "document" }

    class Sequence(private val expected: Int) {
        init { require(expected in 1..10_000) }
        private var count = 0
        fun accept(index: Int) {
            check(count < expected && index == count + 1) { "Unexpected archive part $index" }
            count++
        }
        fun requireComplete(reported: Int) {
            check(count == expected && reported == expected) { "Incomplete export: $count of $expected parts" }
        }
    }
}

/** Copy only one encoded page at a time. Never publish an empty or truncated entry. */
internal suspend fun ZipOutputStream.appendPageImage(name: String, file: File) {
    val context = currentCoroutineContext()
    context.ensureActive()
    val expected = file.length()
    check(expected > 0) { "Empty page image" }
    putNextEntry(ZipEntry(name))
    var copied = 0L
    val buffer = ByteArray(64 * 1024)
    file.inputStream().use { input ->
        while (true) {
            context.ensureActive()
            val size = input.read(buffer)
            if (size < 0) break
            check(size > 0) { "Page image read stalled" }
            write(buffer, 0, size)
            copied += size
        }
    }
    check(copied == expected) { "Incomplete page image" }
    closeEntry()
}
