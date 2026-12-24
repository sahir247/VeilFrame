package com.veilframe.app.media.whatsapp

import java.io.File
import java.io.RandomAccessFile

/**
 * Lightweight ISO-BMFF / MP4 box inspection result used to verify WhatsApp raw-upload
 * container invariants without loading `mdat` media payloads into memory.
 */
data class Mp4BoxReport(
    val validStructure: Boolean,
    val hasElst: Boolean,
    val hasCtts: Boolean,
    val hasMoof: Boolean,
    val hasFastStart: Boolean,
    val elstCount: Int = 0,
    val cttsCount: Int = 0,
    val moovOffset: Long = -1L,
    val mdatOffset: Long = -1L,
)

/**
 * Streaming pure-Kotlin MP4 box inspector that reads only 8–16 byte box headers
 * and skips `mdat` payloads via [RandomAccessFile.seek].
 */
object Mp4BoxInspector {

    private const val MAX_DEPTH = 8
    private const val MAX_BOXES = 10_000
    private val CONTAINER_TYPES = setOf("moov", "trak", "edts", "mdia", "minf", "stbl")

    fun inspect(file: File): Mp4BoxReport {
        if (!file.isFile || file.length() < 8L) {
            return Mp4BoxReport(
                validStructure = false,
                hasElst = false,
                hasCtts = false,
                hasMoof = false,
                hasFastStart = false,
            )
        }
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val state = WalkState()
                val ok = walk(raf, 0L, raf.length(), 0, state)
                val hasFastStart = state.moovOffset >= 0L &&
                    (state.mdatOffset < 0L || state.moovOffset < state.mdatOffset)
                Mp4BoxReport(
                    validStructure = ok && state.moovOffset >= 0L,
                    hasElst = state.elstCount > 0,
                    hasCtts = state.cttsCount > 0,
                    hasMoof = state.hasMoof,
                    hasFastStart = hasFastStart,
                    elstCount = state.elstCount,
                    cttsCount = state.cttsCount,
                    moovOffset = state.moovOffset,
                    mdatOffset = state.mdatOffset,
                )
            }
        } catch (_: Throwable) {
            Mp4BoxReport(
                validStructure = false,
                hasElst = false,
                hasCtts = false,
                hasMoof = false,
                hasFastStart = false,
            )
        }
    }

    private class WalkState {
        var elstCount = 0
        var cttsCount = 0
        var hasMoof = false
        var moovOffset = -1L
        var mdatOffset = -1L
        var boxesSeen = 0
    }

    private fun walk(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        depth: Int,
        state: WalkState,
    ): Boolean {
        if (depth > MAX_DEPTH || start < 0L || end < start) return false
        val header = ByteArray(8)
        var pos = start
        while (pos + 8L <= end) {
            if (++state.boxesSeen > MAX_BOXES) return false
            raf.seek(pos)
            raf.readFully(header)
            val size32 = ((header[0].toLong() and 0xFFL) shl 24) or
                ((header[1].toLong() and 0xFFL) shl 16) or
                ((header[2].toLong() and 0xFFL) shl 8) or
                (header[3].toLong() and 0xFFL)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)

            var headerLen = 8L
            val boxSize = when (size32) {
                0L -> end - pos
                1L -> {
                    if (pos + 16L > end) return false
                    headerLen = 16L
                    raf.readLong()
                }
                else -> size32
            }
            if (boxSize < headerLen || boxSize > end - pos) return false
            val boxEnd = pos + boxSize

            when (type) {
                "moov" -> if (depth == 0 && state.moovOffset < 0L) state.moovOffset = pos
                "mdat" -> if (depth == 0 && state.mdatOffset < 0L) state.mdatOffset = pos
                "moof", "mvex" -> state.hasMoof = true
                "elst" -> state.elstCount++
                "ctts" -> state.cttsCount++
            }

            if (type in CONTAINER_TYPES) {
                if (!walk(raf, pos + headerLen, boxEnd, depth + 1, state)) return false
            }
            pos = boxEnd
        }
        return pos == end
    }
}
