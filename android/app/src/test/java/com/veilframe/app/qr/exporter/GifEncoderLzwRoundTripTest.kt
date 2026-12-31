package com.veilframe.app.qr.exporter

import android.graphics.Bitmap
import com.veilframe.app.R
import com.veilframe.app.qr.QrGenerator
import com.veilframe.app.qr.decoder.ZxingQrDecoder
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrGeometry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Regression tests for GIF89a late-change LZW encoding and the Animated Export SVG label.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class GifEncoderLzwRoundTripTest {

    private data class DecodedFrame(
        val width: Int,
        val height: Int,
        val pixels: IntArray,
        val finalCodeSize: Int,
        val eoiCodeSize: Int,
        val sawReset: Boolean,
        val maxNextCode: Int,
    )

    private fun readShortLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    /** Strict GIF89a late-change LZW decoder matching FFmpeg / giflib / ImageDecoder semantics. */
    private fun decodeGifStrict(bytes: ByteArray): List<DecodedFrame> {
        var pos = 0
        assertEquals("GIF89a", String(bytes, pos, 6, Charsets.US_ASCII))
        pos += 6
        val screenW = readShortLE(bytes, pos)
        val screenH = readShortLE(bytes, pos + 2)
        val lsdPacked = bytes[pos + 4].toInt() and 0xFF
        pos += 7
        val globalColorTable = if ((lsdPacked and 0x80) != 0) {
            val gctSize = 1 shl ((lsdPacked and 0x07) + 1)
            IntArray(gctSize) { i ->
                val r = bytes[pos + i * 3].toInt() and 0xFF
                val g = bytes[pos + i * 3 + 1].toInt() and 0xFF
                val b = bytes[pos + i * 3 + 2].toInt() and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }.also { pos += gctSize * 3 }
        } else {
            IntArray(0)
        }

        val frames = mutableListOf<DecodedFrame>()
        while (pos < bytes.size) {
            when (val intro = bytes[pos++].toInt() and 0xFF) {
                0x3B -> return frames
                0x21 -> {
                    pos++ // extension label
                    while (true) {
                        val blockSize = bytes[pos++].toInt() and 0xFF
                        if (blockSize == 0) break
                        pos += blockSize
                    }
                }
                0x2C -> {
                    pos += 4 // left, top
                    val w = readShortLE(bytes, pos)
                    val h = readShortLE(bytes, pos + 2)
                    val packed = bytes[pos + 4].toInt() and 0xFF
                    pos += 5
                    assertEquals("Frame width must match LSD", screenW, w)
                    assertEquals("Frame height must match LSD", screenH, h)
                    val palette = if ((packed and 0x80) != 0) {
                        val lctSize = 1 shl ((packed and 0x07) + 1)
                        IntArray(lctSize) { i ->
                            val r = bytes[pos + i * 3].toInt() and 0xFF
                            val g = bytes[pos + i * 3 + 1].toInt() and 0xFF
                            val b = bytes[pos + i * 3 + 2].toInt() and 0xFF
                            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }.also { pos += lctSize * 3 }
                    } else {
                        globalColorTable
                    }
                    val minCodeSize = bytes[pos++].toInt() and 0xFF
                    val lzwBytes = ByteArrayOutputStream()
                    while (true) {
                        val blockSize = bytes[pos++].toInt() and 0xFF
                        if (blockSize == 0) break
                        lzwBytes.write(bytes, pos, blockSize)
                        pos += blockSize
                    }
                    frames.add(decodeLzwFrame(w, h, palette, minCodeSize, lzwBytes.toByteArray()))
                }
                else -> throw AssertionError("Unexpected GIF block introducer: 0x${intro.toString(16)} at $pos")
            }
        }
        throw AssertionError("Missing GIF trailer byte 0x3B")
    }

    private fun decodeLzwFrame(
        width: Int,
        height: Int,
        palette: IntArray,
        minCodeSize: Int,
        data: ByteArray,
    ): DecodedFrame {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var codeMask = (1 shl codeSize) - 1
        var nextCode = clearCode + 2
        val table = arrayOfNulls<ByteArray>(4096)
        for (i in 0 until clearCode) {
            table[i] = byteArrayOf(i.toByte())
        }

        var bytePos = 0
        var bitBuf = 0
        var bitCount = 0
        fun readCode(): Int {
            while (bitCount < codeSize) {
                if (bytePos >= data.size) {
                    throw AssertionError("Truncated LZW stream (need $codeSize bits, have $bitCount)")
                }
                bitBuf = bitBuf or ((data[bytePos++].toInt() and 0xFF) shl bitCount)
                bitCount += 8
            }
            val code = bitBuf and codeMask
            bitBuf = bitBuf ushr codeSize
            bitCount -= codeSize
            return code
        }

        val indices = ByteArray(width * height)
        var outPos = 0
        var prev: ByteArray? = null
        var sawReset = false
        var maxNextCode = nextCode
        var eoiCodeSize = -1

        while (true) {
            val code = readCode()
            if (code == clearCode) {
                if (prev != null) sawReset = true
                for (i in clearCode + 2 until 4096) table[i] = null
                codeSize = minCodeSize + 1
                codeMask = (1 shl codeSize) - 1
                nextCode = clearCode + 2
                prev = null
                continue
            }
            if (code == eoiCode) {
                eoiCodeSize = codeSize
                break
            }
            val entry = when {
                code < nextCode && table[code] != null -> table[code]!!
                code == nextCode && prev != null -> ByteArray(prev.size + 1).also {
                    prev.copyInto(it)
                    it[prev.size] = prev[0]
                }
                else -> throw AssertionError(
                    "Invalid GIF LZW code $code (nextCode=$nextCode, codeSize=$codeSize, outPos=$outPos/${indices.size})"
                )
            }
            assertTrue("Decoded pixel overflow ($outPos + ${entry.size} > ${indices.size})", outPos + entry.size <= indices.size)
            entry.copyInto(indices, outPos)
            outPos += entry.size

            if (prev != null && nextCode < 4096) {
                table[nextCode] = ByteArray(prev.size + 1).also {
                    prev.copyInto(it)
                    it[prev.size] = entry[0]
                }
                nextCode++
                if (nextCode > maxNextCode) maxNextCode = nextCode
                if (nextCode > codeMask && codeSize < 12) {
                    codeSize++
                    codeMask = (1 shl codeSize) - 1
                }
            }
            prev = entry
        }

        assertEquals("Decoded pixel count mismatch", indices.size, outPos)
        val pixels = IntArray(indices.size) { i -> palette[indices[i].toInt() and 0xFF] }
        return DecodedFrame(width, height, pixels, codeSize, eoiCodeSize, sawReset, maxNextCode)
    }

    @Test
    fun roundTripsMultiFrameHighEntropyCrossingAllLzwBoundariesAndReset() {
        val w = 128
        val h = 128
        val rng = Random(42)
        // Use <= 256 exact grayscale values so palette quantization is lossless while LZW exceeds 4096 entries.
        val frame1 = IntArray(w * h) {
            val g = rng.nextInt(256)
            (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        val frame2 = frame1.reversedArray()

        val bos = ByteArrayOutputStream()
        val encoder = GifEncoder()
        encoder.start(bos, w, h, loops = 0)
        encoder.addFrame(frame1, w, h, durationMs = 66)
        encoder.addFrame(frame2, w, h, durationMs = 66)
        encoder.finish()

        val decoded = decodeGifStrict(bos.toByteArray())
        assertEquals(2, decoded.size)
        assertTrue("Frame 1 must cross 4096 dictionary reset", decoded[0].sawReset)
        assertTrue("Frame 2 must cross 4096 dictionary reset", decoded[1].sawReset)
        assertArrayEquals("Frame 1 pixels must round-trip bit-exactly", frame1, decoded[0].pixels)
        assertArrayEquals("Frame 2 pixels must round-trip bit-exactly", frame2, decoded[1].pixels)
    }

    @Test
    fun roundTripsQrCodeWithAntiAliasedNoiseAndRemainsDecodable() = runBlocking {
        val payload = "https://veilframe.app/gif-lzw-roundtrip-check"
        val design = QrDesign()
        val matrix = QrGenerator.generateMatrix(payload, design)
        val size = 512
        val geometry = QrGeometry.fromDesign(matrix.size, size, size, design)
        val renderResult = QrGenerator.generateBitmapResult(matrix, design, geometry)
        assertTrue("Expected BitmapRenderResult.Success, got $renderResult", renderResult is QrGenerator.BitmapRenderResult.Success)
        val rendered = (renderResult as QrGenerator.BitmapRenderResult.Success).bitmap
        try {
            val pixels = IntArray(size * size)
            rendered.getPixels(pixels, 0, size, 0, 0, size, size)
            // Add subtle grayscale speckle inside a quiet band / anti-aliasing pattern so LZW passes code 511.
            val rng = Random(7)
            for (y in 0 until size step 2) {
                for (x in 0 until size step 2) {
                    val idx = y * size + x
                    val r = (pixels[idx] ushr 16) and 0xFF
                    if (r > 200) {
                        val g = 240 + rng.nextInt(16)
                        pixels[idx] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
                    }
                }
            }

            val bos = ByteArrayOutputStream()
            val encoder = GifEncoder()
            encoder.start(bos, size, size, loops = 0)
            encoder.addFrame(pixels, size, size, durationMs = 66)
            encoder.finish()

            val decoded = decodeGifStrict(bos.toByteArray()).single()
            assertTrue("Test frame must cross LZW code 511 boundary", decoded.maxNextCode > 512)
            assertArrayEquals("Decoded QR pixels must match input exactly", pixels, decoded.pixels)

            val decodedBitmap = Bitmap.createBitmap(decoded.pixels, size, size, Bitmap.Config.ARGB_8888)
            try {
                val res = ZxingQrDecoder().decode(decodedBitmap)
                assertTrue("ZXing must decode GIF round-tripped QR: ${res.error}", res.success)
                assertEquals(payload, res.text)
            } finally {
                decodedBitmap.recycle()
            }
        } finally {
            rendered.recycle()
        }
    }

    @Test
    fun roundTripsExact512EofBoundary() {
        for (len in 252..272) {
            val pixels = IntArray(len) { i ->
                val g = i and 0xFF
                (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            }
            val bos = ByteArrayOutputStream()
            val encoder = GifEncoder()
            encoder.start(bos, len, 1, loops = 0)
            encoder.addFrame(pixels, len, 1, durationMs = 100)
            encoder.finish()

            val decoded = decodeGifStrict(bos.toByteArray()).single()
            assertEquals("EOI codeSize must match decoder state at len=$len", decoded.finalCodeSize, decoded.eoiCodeSize)
            assertArrayEquals("Pixels must match at EOF boundary len=$len", pixels, decoded.pixels)
        }
    }

    @Test
    fun animatedSvgExportLabelIsConciseSvg() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals("SVG", context.getString(R.string.vf_qr_anim_svg))
    }

    @Test
    fun reusableBuffersStayIsolatedAcrossMixedTransparencyAndQuantizationModes() {
        val w = 32
        val h = 32
        val count = w * h

        // Frame 0: >256 colors with transparent corner (uniform 6x7x6 palette + transparent index 0).
        val f0 = IntArray(count) { i ->
            if (i < 4) 0x00000000
            else (0xFF shl 24) or (((i * 7) and 0xFF) shl 16) or (((i * 13) and 0xFF) shl 8) or ((i * 29) and 0xFF)
        }
        // Frame 1: <=256 exact colors, fully opaque (must not inherit transparency or stale indices from f0).
        val f1 = IntArray(count) { i ->
            val g = (i * 3) and 0xFF
            (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        // Frame 2: >256 colors, fully opaque.
        val f2 = IntArray(count) { i ->
            (0xFF shl 24) or (((i * 11) and 0xFF) shl 16) or (((i * 5) and 0xFF) shl 8) or ((i * 17) and 0xFF)
        }
        // Frame 3: <=256 exact colors with transparent pixels again.
        val f3 = IntArray(count) { i ->
            if (i % 16 == 0) 0x00112233
            else {
                val g = (i * 5) and 0xFF
                (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            }
        }

        val bos = ByteArrayOutputStream()
        val encoder = GifEncoder()
        encoder.start(bos, w, h, loops = 0)
        encoder.addFrame(f0, w, h, durationMs = 50)
        encoder.addFrame(f1, w, h, durationMs = 50)
        encoder.addFrame(f2, w, h, durationMs = 50)
        encoder.addFrame(f3, w, h, durationMs = 50)
        encoder.finish()

        val bytes = bos.toByteArray()
        val gceFlags = mutableListOf<Pair<Boolean, Int>>()
        var pos = 6 + 7 + 256 * 3
        while (pos < bytes.size) {
            when (bytes[pos++].toInt() and 0xFF) {
                0x3B -> break
                0x21 -> {
                    val label = bytes[pos++].toInt() and 0xFF
                    if (label == 0xF9) {
                        val size = bytes[pos++].toInt() and 0xFF
                        val packed = bytes[pos].toInt() and 0xFF
                        val transIdx = bytes[pos + 3].toInt() and 0xFF
                        gceFlags.add(((packed and 0x01) != 0) to transIdx)
                        pos += size + 1 // block + terminator
                    } else {
                        while (true) {
                            val blockSize = bytes[pos++].toInt() and 0xFF
                            if (blockSize == 0) break
                            pos += blockSize
                        }
                    }
                }
                0x2C -> {
                    pos += 9
                    val packed = bytes[pos - 1].toInt() and 0xFF
                    if ((packed and 0x80) != 0) pos += (1 shl ((packed and 0x07) + 1)) * 3
                    pos++ // minCodeSize
                    while (true) {
                        val blockSize = bytes[pos++].toInt() and 0xFF
                        if (blockSize == 0) break
                        pos += blockSize
                    }
                }
            }
        }
        assertEquals(listOf(true to 0, false to 0, false to 0, true to 0), gceFlags)

        val decoded = decodeGifStrict(bytes)
        assertEquals(4, decoded.size)
        assertArrayEquals("Exact opaque frame f1 must round-trip losslessly after transparent >256-color frame", f1, decoded[1].pixels)
        for (i in 0 until count) {
            if (i % 16 != 0) {
                assertEquals("Opaque pixel $i in f3 must round-trip losslessly", f3[i], decoded[3].pixels[i])
            }
        }
    }
}
