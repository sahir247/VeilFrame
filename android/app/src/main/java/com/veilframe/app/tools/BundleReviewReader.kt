package com.veilframe.app.tools

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Local, bounded review of the exact UTF-8 artifact, including all later pages.
 * Offsets are UTF-8 byte positions at complete code point boundaries.
 */
internal object BundleReviewReader {
    data class Page(val text: String, val nextOffset: Long?)
    class Snapshot internal constructor(val length: Long, digest: ByteArray) {
        private val expected=digest.copyOf()
        internal fun matches(actual: ByteArray)=MessageDigest.isEqual(expected,actual)
    }

    /** Check the exact private artifact immediately before handing it off.
     * This is not a guarantee against concurrent writers after verification. */
    fun verify(file: File,snapshot: Snapshot,checkpoint: ()->Unit={}) {
        checkpoint()
        if(!file.isFile || file.length()!=snapshot.length ||
            !snapshot.matches(digestExact(file,snapshot.length,checkpoint)))
            throw IOException("Reviewed bundle changed; review it again")
        checkpoint()
    }

    /** An owned private copy, never rewritten by a new bundle job or workspace reset. */
    fun freeze(source: File, destination: File, checkpoint: () -> Unit = {}): Snapshot {
        val initialLength = source.length()
        val initialModified = source.lastModified()
        require(source.isFile && initialLength in 1L..(32L * 1024 * 1024)) { "Invalid review source" }
        val directory = requireNotNull(destination.parentFile)
        check(directory.mkdir()) { "Cannot create private review directory" }
        try {
            var written = 0L
            val copiedDigest = MessageDigest.getInstance("SHA-256")
            source.inputStream().use { input ->
                destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkpoint()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) throw IOException("Review source made no progress")
                        written += n
                        if (written > initialLength) throw IOException("Bundle changed while snapshotting")
                        copiedDigest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                }
            }
            checkpoint()
            if (written != initialLength || source.length() != initialLength ||
                source.lastModified() != initialModified) throw IOException("Bundle changed while snapshotting")
            // Metadata alone cannot detect same-size rewrites with unchanged mtime.
            // Re-read the source and staged copy within the original byte budget.
            val expected = copiedDigest.digest()
            if (!MessageDigest.isEqual(expected, digestExact(source, initialLength, checkpoint)) ||
                !MessageDigest.isEqual(expected, digestExact(destination, initialLength, checkpoint)) ||
                source.length() != initialLength || source.lastModified() != initialModified) {
                throw IOException("Bundle changed while snapshotting")
            }
            checkpoint()
            return Snapshot(initialLength,expected)
        } catch (failure: Throwable) {
            directory.deleteRecursively()
            throw failure
        }
    }

    private fun digestExact(file: File, expected: Long, checkpoint: () -> Unit): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkpoint()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0 || n.toLong() > expected - count) {
                    throw IOException("Bundle changed while verifying snapshot")
                }
                count += n
                digest.update(buffer, 0, n)
            }
        }
        if (count != expected) throw IOException("Bundle changed while verifying snapshot")
        return digest.digest()
    }

    /** Direct, bounded seek: each page reads at most pageSize + 3 bytes. */
    fun read(file: File, offset: Long, pageSize: Int = 12_000): Page {
        require(offset >= 0 && pageSize in 2..48_000)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        java.io.RandomAccessFile(file, "r").use { reader ->
            val size = reader.length()
            if (offset > size) throw IOException("Bundle review offset is outside the file")
            reader.seek(offset)
            val count = minOf((pageSize + 3).toLong(), size - offset).toInt()
            val bytes = ByteArray(count)
            reader.readFully(bytes)
            var length = minOf(pageSize, count)
            // Complete the code point if the nominal boundary falls inside it.
            while (length < count && (bytes[length].toInt() and 0xC0) == 0x80) length++
            val text = decoder.decode(java.nio.ByteBuffer.wrap(bytes, 0, length)).toString()
            val next = offset + length
            return Page(text, if (next == size) null else next)
        }
    }
}
