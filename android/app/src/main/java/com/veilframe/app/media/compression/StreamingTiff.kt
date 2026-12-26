package com.veilframe.app.media.compression

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Pure-Kotlin Baseline TIFF 6.0 (Little-Endian, Adobe Deflate Compression = 8)
 * row-stripped streaming encoder and verifier with bounded strip memory (~1 MiB raw strip).
 */
internal object StreamingTiff {
    private const val TIFF_MAGIC = 42
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5

    private const val TAG_IMAGE_WIDTH = 256
    private const val TAG_IMAGE_LENGTH = 257
    private const val TAG_BITS_PER_SAMPLE = 258
    private const val TAG_COMPRESSION = 259
    private const val TAG_PHOTOMETRIC = 262
    private const val TAG_STRIP_OFFSETS = 273
    private const val TAG_SAMPLES_PER_PIXEL = 277
    private const val TAG_ROWS_PER_STRIP = 278
    private const val TAG_STRIP_BYTE_COUNTS = 279
    private const val TAG_X_RESOLUTION = 282
    private const val TAG_Y_RESOLUTION = 283
    private const val TAG_PLANAR_CONFIG = 284
    private const val TAG_RESOLUTION_UNIT = 296
    private const val TAG_EXTRA_SAMPLES = 338

    private const val COMPRESSION_ADOBE_DEFLATE = 8
    private const val PHOTOMETRIC_RGB = 2
    private const val PLANAR_CHUNKY = 1
    private const val RESOLUTION_INCH = 2
    private const val EXTRA_UNASSOCIATED_ALPHA = 2
    private const val MAX_RAW_STRIP_BYTES = 1024 * 1024

    fun write(
        outFile: File,
        width: Int,
        height: Int,
        includeAlpha: Boolean = false,
        dpi: Int = 72,
        checkpoint: () -> Unit = {},
        readRow: (y: Int, rowPixels: IntArray) -> Unit
    ) {
        require(width in 1..65535 && height in 1..65535) {
            "TIFF dimensions out of bounds: ${width}x${height}"
        }
        outFile.parentFile?.mkdirs()
        checkpoint()

        val samplesPerPixel = if (includeAlpha) 4 else 3
        val rowBytes = Math.multiplyExact(width, samplesPerPixel)
        val rowsPerStrip = (MAX_RAW_STRIP_BYTES / rowBytes).coerceIn(1, 64).coerceAtMost(height)
        val stripCount = (height + rowsPerStrip - 1) / rowsPerStrip
        val stripOffsets = LongArray(stripCount)
        val stripByteCounts = LongArray(stripCount)

        val rowPixels = IntArray(width)
        val maxRawStripSize = Math.multiplyExact(rowsPerStrip, rowBytes)
        val rawStrip = ByteArray(maxRawStripSize)
        val deflateChunk = ByteArray(32 * 1024)
        val compressedBuf = ByteArrayOutputStream(minOf(256 * 1024, maxRawStripSize))
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)

        var offset = 8L
        try {
            BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
                // 8-byte Little-Endian TIFF header ("II", 42, placeholder first-IFD offset)
                out.write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 0, 0, 0, 0))

                for (s in 0 until stripCount) {
                    checkpoint()
                    val startRow = s * rowsPerStrip
                    val stripRows = minOf(rowsPerStrip, height - startRow)
                    var rawPos = 0
                    for (dy in 0 until stripRows) {
                        if ((dy and 15) == 0) checkpoint()
                        readRow(startRow + dy, rowPixels)
                        if (includeAlpha) {
                            for (x in 0 until width) {
                                val pixel = rowPixels[x]
                                val a = (pixel ushr 24) and 0xFF
                                if (a == 0) {
                                    rawStrip[rawPos++] = 0
                                    rawStrip[rawPos++] = 0
                                    rawStrip[rawPos++] = 0
                                    rawStrip[rawPos++] = 0
                                } else {
                                    rawStrip[rawPos++] = ((pixel ushr 16) and 0xFF).toByte()
                                    rawStrip[rawPos++] = ((pixel ushr 8) and 0xFF).toByte()
                                    rawStrip[rawPos++] = (pixel and 0xFF).toByte()
                                    rawStrip[rawPos++] = a.toByte()
                                }
                            }
                        } else {
                            for (x in 0 until width) {
                                val pixel = rowPixels[x]
                                rawStrip[rawPos++] = ((pixel ushr 16) and 0xFF).toByte()
                                rawStrip[rawPos++] = ((pixel ushr 8) and 0xFF).toByte()
                                rawStrip[rawPos++] = (pixel and 0xFF).toByte()
                            }
                        }
                    }

                    deflater.reset()
                    deflater.setInput(rawStrip, 0, rawPos)
                    deflater.finish()
                    compressedBuf.reset()
                    while (!deflater.finished()) {
                        val written = deflater.deflate(deflateChunk)
                        if (written > 0) {
                            compressedBuf.write(deflateChunk, 0, written)
                        } else {
                            check(!deflater.needsInput()) { "Deflater stalled while compressing TIFF strip $s" }
                        }
                    }

                    val encodedStrip = compressedBuf.toByteArray()
                    check(encodedStrip.isNotEmpty()) { "Empty Deflate TIFF strip $s" }
                    stripOffsets[s] = offset
                    stripByteCounts[s] = encodedStrip.size.toLong()
                    out.write(encodedStrip)
                    offset += encodedStrip.size.toLong()
                    if ((offset and 1L) != 0L) {
                        out.write(0)
                        offset++
                    }
                    check(offset <= 0xFFFF_FFFEL) { "TIFF image exceeds 32-bit container offset limit" }
                }

                checkpoint()
                val ifdOffset = offset
                val tagCount = if (includeAlpha) 14 else 13
                val ifdSize = 2 + tagCount * 12 + 4
                var dataCursor = ifdOffset + ifdSize
                val bitsPerSampleOffset = dataCursor
                dataCursor += samplesPerPixel * 2L
                val stripOffsetsTableOffset = if (stripCount == 1) 0L else {
                    val pos = dataCursor
                    dataCursor += stripCount * 4L
                    pos
                }
                val stripCountsTableOffset = if (stripCount == 1) 0L else {
                    val pos = dataCursor
                    dataCursor += stripCount * 4L
                    pos
                }
                val xResOffset = dataCursor
                dataCursor += 8L
                val yResOffset = dataCursor
                dataCursor += 8L
                check(dataCursor <= 0xFFFF_FFFFL) { "TIFF container exceeds 4 GiB limit" }

                val totalMetaSize = (dataCursor - ifdOffset).toInt()
                val metaBuf = ByteBuffer.allocate(totalMetaSize).order(ByteOrder.LITTLE_ENDIAN)

                metaBuf.putShort(tagCount.toShort())
                putIfdEntry(metaBuf, TAG_IMAGE_WIDTH, TYPE_LONG, 1, width)
                putIfdEntry(metaBuf, TAG_IMAGE_LENGTH, TYPE_LONG, 1, height)
                putIfdEntry(metaBuf, TAG_BITS_PER_SAMPLE, TYPE_SHORT, samplesPerPixel, bitsPerSampleOffset.toInt())
                putIfdEntry(metaBuf, TAG_COMPRESSION, TYPE_SHORT, 1, COMPRESSION_ADOBE_DEFLATE)
                putIfdEntry(metaBuf, TAG_PHOTOMETRIC, TYPE_SHORT, 1, PHOTOMETRIC_RGB)
                putIfdEntry(
                    metaBuf,
                    TAG_STRIP_OFFSETS,
                    TYPE_LONG,
                    stripCount,
                    if (stripCount == 1) stripOffsets[0].toInt() else stripOffsetsTableOffset.toInt()
                )
                putIfdEntry(metaBuf, TAG_SAMPLES_PER_PIXEL, TYPE_SHORT, 1, samplesPerPixel)
                putIfdEntry(metaBuf, TAG_ROWS_PER_STRIP, TYPE_LONG, 1, rowsPerStrip)
                putIfdEntry(
                    metaBuf,
                    TAG_STRIP_BYTE_COUNTS,
                    TYPE_LONG,
                    stripCount,
                    if (stripCount == 1) stripByteCounts[0].toInt() else stripCountsTableOffset.toInt()
                )
                putIfdEntry(metaBuf, TAG_X_RESOLUTION, TYPE_RATIONAL, 1, xResOffset.toInt())
                putIfdEntry(metaBuf, TAG_Y_RESOLUTION, TYPE_RATIONAL, 1, yResOffset.toInt())
                putIfdEntry(metaBuf, TAG_PLANAR_CONFIG, TYPE_SHORT, 1, PLANAR_CHUNKY)
                putIfdEntry(metaBuf, TAG_RESOLUTION_UNIT, TYPE_SHORT, 1, RESOLUTION_INCH)
                if (includeAlpha) {
                    putIfdEntry(metaBuf, TAG_EXTRA_SAMPLES, TYPE_SHORT, 1, EXTRA_UNASSOCIATED_ALPHA)
                }
                metaBuf.putInt(0) // next IFD = 0

                repeat(samplesPerPixel) { metaBuf.putShort(8) }
                if (stripCount > 1) {
                    for (off in stripOffsets) metaBuf.putInt(off.toInt())
                    for (cnt in stripByteCounts) metaBuf.putInt(cnt.toInt())
                }
                val safeDpi = dpi.coerceIn(
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MIN_IMAGE_DPI,
                    com.veilframe.app.media.metadata.ImageDpiMetadata.MAX_IMAGE_DPI,
                )
                // XResolution & YResolution: dpi / 1
                metaBuf.putInt(safeDpi); metaBuf.putInt(1)
                metaBuf.putInt(safeDpi); metaBuf.putInt(1)

                out.write(metaBuf.array())
                out.flush()
            }

            // Patch bytes 4..7 with actual first-IFD offset.
            RandomAccessFile(outFile, "rw").use { raf ->
                raf.seek(4L)
                val patch = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(offset.toInt())
                    .array()
                raf.write(patch)
            }
        } finally {
            deflater.end()
        }
    }

    fun verify(
        file: File,
        expectedWidth: Int,
        expectedHeight: Int,
        expectedAlpha: Boolean,
        checkpoint: () -> Unit = {}
    ) {
        checkpoint()
        val fileLen = file.length()
        require(file.isFile && fileLen >= 16L) { "TIFF file missing or too small: ${file.name}" }
        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(8)
            raf.readFully(hdr)
            check(hdr[0] == 'I'.code.toByte() && hdr[1] == 'I'.code.toByte()) { "Not a Little-Endian TIFF" }
            val hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            hb.position(2)
            check((hb.short.toInt() and 0xFFFF) == TIFF_MAGIC) { "Invalid TIFF version magic" }
            val ifdOffset = hb.int.toLong() and 0xFFFF_FFFFL
            check(ifdOffset in 8L..(fileLen - 6L)) { "Out-of-bounds TIFF IFD offset $ifdOffset" }

            raf.seek(ifdOffset)
            val countBuf = ByteArray(2)
            raf.readFully(countBuf)
            val tagCount = ByteBuffer.wrap(countBuf).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            check(tagCount >= 10 && ifdOffset + 2L + tagCount * 12L <= fileLen) { "Corrupt TIFF IFD count $tagCount" }

            val ifdBytes = ByteArray(tagCount * 12)
            raf.readFully(ifdBytes)
            val ib = ByteBuffer.wrap(ifdBytes).order(ByteOrder.LITTLE_ENDIAN)

            var prevTag = -1
            var w = -1
            var h = -1
            var comp = -1
            var photo = -1
            var samples = -1
            var rps = -1
            var planar = -1
            var stripCount = 0
            var offsetsField = 0L
            var countsField = 0L
            var bitsPerSampleField = 0L
            var xResField = -1L
            var yResField = -1L

            repeat(tagCount) {
                val tag = ib.short.toInt() and 0xFFFF
                val type = ib.short.toInt() and 0xFFFF
                val count = ib.int
                val valueOrOffset = ib.int.toLong() and 0xFFFF_FFFFL
                check(tag > prevTag) { "TIFF IFD tags out of ascending order at $tag" }
                prevTag = tag

                fun inlineInt(): Int = if (type == TYPE_SHORT) (valueOrOffset.toInt() and 0xFFFF) else valueOrOffset.toInt()
                when (tag) {
                    TAG_IMAGE_WIDTH -> w = inlineInt()
                    TAG_IMAGE_LENGTH -> h = inlineInt()
                    TAG_BITS_PER_SAMPLE -> bitsPerSampleField = valueOrOffset
                    TAG_COMPRESSION -> comp = inlineInt()
                    TAG_PHOTOMETRIC -> photo = inlineInt()
                    TAG_SAMPLES_PER_PIXEL -> samples = inlineInt()
                    TAG_ROWS_PER_STRIP -> rps = inlineInt()
                    TAG_X_RESOLUTION -> xResField = valueOrOffset
                    TAG_Y_RESOLUTION -> yResField = valueOrOffset
                    TAG_PLANAR_CONFIG -> planar = inlineInt()
                    TAG_STRIP_OFFSETS -> { stripCount = count; offsetsField = valueOrOffset }
                    TAG_STRIP_BYTE_COUNTS -> {
                        check(count == stripCount) { "StripByteCounts count mismatch" }
                        countsField = valueOrOffset
                    }
                }
            }

            val expectedSamples = if (expectedAlpha) 4 else 3
            check(w == expectedWidth && h == expectedHeight) { "TIFF size ${w}x${h} != ${expectedWidth}x${expectedHeight}" }
            check(comp == COMPRESSION_ADOBE_DEFLATE) { "Unexpected TIFF compression $comp" }
            check(photo == PHOTOMETRIC_RGB) { "Unexpected TIFF photometric $photo" }
            check(samples == expectedSamples) { "Unexpected TIFF samples $samples != $expectedSamples" }
            check(planar == PLANAR_CHUNKY) { "Unexpected TIFF planar config $planar" }
            check(bitsPerSampleField in 8L..(fileLen - samples * 2L)) { "Out-of-bounds TIFF BitsPerSample" }
            if (xResField >= 0L) check(xResField in 8L..(fileLen - 8L)) { "Out-of-bounds TIFF XResolution" }
            if (yResField >= 0L) check(yResField in 8L..(fileLen - 8L)) { "Out-of-bounds TIFF YResolution" }
            check(rps > 0 && stripCount == (expectedHeight + rps - 1) / rps) {
                "Invalid TIFF RowsPerStrip=$rps / stripCount=$stripCount"
            }

            fun readLongTable(posOrInline: Long): LongArray {
                if (stripCount == 1) return longArrayOf(posOrInline)
                check(posOrInline in 8L..(fileLen - stripCount * 4L)) { "Out-of-bounds TIFF strip table" }
                raf.seek(posOrInline)
                val raw = ByteArray(stripCount * 4)
                raf.readFully(raw)
                val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                return LongArray(stripCount) { bb.int.toLong() and 0xFFFF_FFFFL }
            }

            val offsets = readLongTable(offsetsField)
            val byteCounts = readLongTable(countsField)
            for (i in 0 until stripCount) {
                check(byteCounts[i] > 0L && offsets[i] >= 8L && offsets[i] + byteCounts[i] <= fileLen) {
                    "Out-of-bounds TIFF strip $i: off=${offsets[i]}, len=${byteCounts[i]}"
                }
            }

            // Inflate first and last strip cleanly to prove valid Deflate streams without decoding full frame.
            val indicesToCheck = if (stripCount == 1) intArrayOf(0) else intArrayOf(0, stripCount - 1)
            for (idx in indicesToCheck) {
                checkpoint()
                val compressed = ByteArray(byteCounts[idx].toInt())
                raf.seek(offsets[idx])
                raf.readFully(compressed)
                val stripRows = minOf(rps, expectedHeight - idx * rps)
                val expectedRawBytes = stripRows * expectedWidth * expectedSamples
                val inflater = Inflater()
                try {
                    inflater.setInput(compressed)
                    val out = ByteArray(minOf(expectedRawBytes, 64 * 1024))
                    var totalInflated = 0
                    while (!inflater.finished()) {
                        val n = try {
                            inflater.inflate(out)
                        } catch (bad: java.util.zip.DataFormatException) {
                            throw IllegalStateException("Corrupt Deflate TIFF strip $idx: ${bad.message}", bad)
                        }
                        if (n == 0) {
                            check(!inflater.needsInput() && !inflater.needsDictionary()) {
                                "Truncated Deflate TIFF strip $idx"
                            }
                            break
                        }
                        totalInflated += n
                        check(totalInflated <= expectedRawBytes) { "TIFF strip $idx overflow" }
                    }
                    check(totalInflated == expectedRawBytes) {
                        "TIFF strip $idx decoded $totalInflated bytes != expected $expectedRawBytes"
                    }
                } finally {
                    inflater.end()
                }
            }
        }
    }

    private fun putIfdEntry(buf: ByteBuffer, tag: Int, type: Int, count: Int, valueOrOffset: Int) {
        buf.putShort(tag.toShort())
        buf.putShort(type.toShort())
        buf.putInt(count)
        buf.putInt(valueOrOffset)
    }
}
