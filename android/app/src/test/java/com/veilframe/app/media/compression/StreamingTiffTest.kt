package com.veilframe.app.media.compression

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

class StreamingTiffTest {

    @Test
    fun writeAndVerifySingleStripRgbTiff() {
        val out = File.createTempFile("vf_tiff_single_", ".tiff")
        try {
            val w = 32
            val h = 16
            StreamingTiff.write(out, w, h, includeAlpha = false) { y, row ->
                for (x in 0 until w) {
                    row[x] = Color.rgb((x * 7) and 0xFF, (y * 15) and 0xFF, 0xA5)
                }
            }
            assertTrue(ImageContainerContract.matches(out, ImageFormatEncoder.Format.TIFF))
            StreamingTiff.verify(out, w, h, expectedAlpha = false)

            val pixels = decodeTiffRgbaForTest(out, w, h, expectAlpha = false)
            assertEquals(Color.rgb(0, 0, 0xA5), pixels[0])
            assertEquals(Color.rgb((19 * 7) and 0xFF, (11 * 15) and 0xFF, 0xA5), pixels[11 * w + 19])
        } finally {
            out.delete()
        }
    }

    @Test
    fun writeAndVerifyMultiStripRgbaTiff() {
        val out = File.createTempFile("vf_tiff_multi_", ".tiff")
        try {
            // Width 9000 with 4 bytes/pixel -> 36000 bytes/row -> ~29 rows per 1 MiB strip -> 3 strips
            val w = 9000
            val h = 75
            StreamingTiff.write(out, w, h, includeAlpha = true) { y, row ->
                for (x in 0 until w) {
                    val alpha = if ((x + y) % 5 == 0) 0 else 180
                    row[x] = Color.argb(alpha, (x and 0xFF), (y * 3 and 0xFF), 0x42)
                }
            }
            assertTrue(ImageContainerContract.matches(out, ImageFormatEncoder.Format.TIFF))
            StreamingTiff.verify(out, w, h, expectedAlpha = true)

            val pixels = decodeTiffRgbaForTest(out, w, h, expectAlpha = true)
            // Pixel (0, 0) had alpha 0 -> straight alpha zeroed RGBA
            assertEquals(0, pixels[0])
            // Pixel (1, 0) had alpha 180
            assertEquals(Color.argb(180, 1, 0, 0x42), pixels[1])
            // Last row pixel (8999, 74)
            assertEquals(Color.argb(180, 8999 and 0xFF, (74 * 3) and 0xFF, 0x42), pixels[(h - 1) * w + 8999])
        } finally {
            out.delete()
        }
    }

    @Test(expected = IllegalStateException::class)
    fun verifyRejectsTruncatedStripPayload() {
        val out = File.createTempFile("vf_tiff_corrupt_", ".tiff")
        try {
            StreamingTiff.write(out, 64, 32, includeAlpha = false) { y, row ->
                for (x in row.indices) {
                    row[x] = Color.rgb((x * 13 + y * 7) and 0xFF, (y * 19 + x) and 0xFF, (x xor y) and 0xFF)
                }
            }
            RandomAccessFile(out, "rw").use { raf ->
                // Truncate inside the trailing IFD/resolution tables (or corrupt strip payload directly)
                raf.setLength(maxOf(24L, out.length() - 8L))
            }
            StreamingTiff.verify(out, 64, 32, expectedAlpha = false)
        } finally {
            out.delete()
        }
    }

    @Test(expected = IllegalStateException::class)
    fun verifyRejectsCorruptStripDeflateBytes() {
        val out = File.createTempFile("vf_tiff_badstrip_", ".tiff")
        try {
            StreamingTiff.write(out, 64, 32, includeAlpha = false) { y, row ->
                for (x in row.indices) {
                    row[x] = Color.rgb((x * 13 + y * 7) and 0xFF, (y * 19 + x) and 0xFF, (x xor y) and 0xFF)
                }
            }
            RandomAccessFile(out, "rw").use { raf ->
                raf.seek(12L)
                raf.write(byteArrayOf(0xFF.toByte(), 0x00, 0xFF.toByte(), 0x55, 0xAA.toByte(), 0xFF.toByte()))
            }
            StreamingTiff.verify(out, 64, 32, expectedAlpha = false)
        } finally {
            out.delete()
        }
    }

    private fun decodeTiffRgbaForTest(file: File, expectedW: Int, expectedH: Int, expectAlpha: Boolean): IntArray {
        val spp = if (expectAlpha) 4 else 3
        val result = IntArray(expectedW * expectedH)
        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(8)
            raf.readFully(hdr)
            val ifdOff = ByteBuffer.wrap(hdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
            raf.seek(ifdOff)
            val cntBuf = ByteArray(2)
            raf.readFully(cntBuf)
            val entries = ByteBuffer.wrap(cntBuf).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val ifdBytes = ByteArray(entries * 12)
            raf.readFully(ifdBytes)
            val ib = ByteBuffer.wrap(ifdBytes).order(ByteOrder.LITTLE_ENDIAN)

            var rps = expectedH
            var stripCount = 1
            var offVal = 0L
            var cntVal = 0L
            repeat(entries) {
                val tag = ib.short.toInt() and 0xFFFF
                ib.short
                val count = ib.int
                val v = ib.int.toLong() and 0xFFFF_FFFFL
                when (tag) {
                    273 -> { stripCount = count; offVal = v }
                    278 -> rps = v.toInt()
                    279 -> cntVal = v
                }
            }
            val offsets = if (stripCount == 1) longArrayOf(offVal) else {
                raf.seek(offVal)
                val b = ByteArray(stripCount * 4); raf.readFully(b)
                val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                LongArray(stripCount) { bb.int.toLong() and 0xFFFF_FFFFL }
            }
            val byteCounts = if (stripCount == 1) longArrayOf(cntVal) else {
                raf.seek(cntVal)
                val b = ByteArray(stripCount * 4); raf.readFully(b)
                val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                LongArray(stripCount) { bb.int.toLong() and 0xFFFF_FFFFL }
            }

            var outRow = 0
            for (s in 0 until stripCount) {
                val stripRows = minOf(rps, expectedH - outRow)
                val comp = ByteArray(byteCounts[s].toInt())
                raf.seek(offsets[s])
                raf.readFully(comp)
                val raw = ByteArray(stripRows * expectedW * spp)
                val inflater = Inflater()
                try {
                    inflater.setInput(comp)
                    var pos = 0
                    while (!inflater.finished()) {
                        val n = inflater.inflate(raw, pos, raw.size - pos)
                        pos += n
                        if (n == 0) break
                    }
                    assertEquals(raw.size, pos)
                } finally {
                    inflater.end()
                }
                var at = 0
                for (dy in 0 until stripRows) {
                    val rowOff = (outRow + dy) * expectedW
                    for (x in 0 until expectedW) {
                        val r = raw[at++].toInt() and 0xFF
                        val g = raw[at++].toInt() and 0xFF
                        val b = raw[at++].toInt() and 0xFF
                        val a = if (expectAlpha) (raw[at++].toInt() and 0xFF) else 0xFF
                        result[rowOff + x] = Color.argb(a, r, g, b)
                    }
                }
                outRow += stripRows
            }
        }
        return result
    }
}
