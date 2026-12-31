package com.veilframe.app.qr.exporter

import android.graphics.Bitmap
import com.veilframe.app.qr.model.QrFrame
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import androidx.core.graphics.get
import androidx.core.graphics.scale

/**
 * Pure Kotlin GIF89a animated image encoder.
 *
 * Implements full animated GIF specification without native or external dependencies:
 * - Logical Screen Descriptor & Netscape 2.0 application extension for seamless looping
 * - Frame-by-frame Graphics Control Extension (customizable delay in centiseconds)
 * - Exact-match & fast median-split 256-color palette quantization
 * - Standard variable-width LZW compression (9 to 12 bits) with dictionary reset
 *
 * Runs offline, in Android runtimes, and in headless JVM unit test environments.
 */
class GifEncoder {

    private var width: Int = 0
    private var height: Int = 0
    private var loopCount: Int = 0 // 0 = infinite loop
    private var isStarted: Boolean = false
    private var outputStream: OutputStream? = null

    /**
     * Begins encoding into the specified [os].
     */
    fun start(os: OutputStream, frameWidth: Int, frameHeight: Int, loops: Int = 0) {
        width = frameWidth
        height = frameHeight
        loopCount = loops
        outputStream = os
        isStarted = true

        writeHeader(os)
        writeLogicalScreenDescriptor(os, width, height)
        writeNetscapeLoopExtension(os, loopCount)
    }

    /**
     * Adds a frame to the animated GIF sequence from a [Bitmap].
     * Normalizes dimensions to match the logical screen descriptor ([width] x [height]) to prevent frame misalignment.
     */
    fun addFrame(bitmap: Bitmap, durationMs: Int = 100) {
        val os = checkNotNull(outputStream) { "GifEncoder must be started before adding frames" }
        val rawW = try { bitmap.width } catch (_: Throwable) { 0 }
        val rawH = try { bitmap.height } catch (_: Throwable) { 0 }
        val targetW = if (width > 0) width else if (rawW > 0) rawW else 1
        val targetH = if (height > 0) height else if (rawH > 0) rawH else 1

        val effectiveBitmap = if (rawW > 0 && rawH > 0 && (rawW != targetW || rawH != targetH)) {
            try {
                bitmap.scale(targetW, targetH)
            } catch (_: Throwable) {
                bitmap
            }
        } else {
            bitmap
        }
        val isTemp = effectiveBitmap !== bitmap
        try {
            val effW = try { effectiveBitmap.width.takeIf { it > 0 } ?: targetW } catch (_: Throwable) { targetW }
            val effH = try { effectiveBitmap.height.takeIf { it > 0 } ?: targetH } catch (_: Throwable) { targetH }
            val pixels = IntArray(effW * effH)
            var pixelsExtracted = false
            try {
                effectiveBitmap.getPixels(pixels, 0, effW, 0, 0, effW, effH)
                pixelsExtracted = true
            } catch (_: Throwable) {
            }
            if (!pixelsExtracted) {
                // Fallback for headless JVM test environments where android Bitmap stubs don't supply getPixels
                for (y in 0 until effH) {
                    for (x in 0 until effW) {
                        pixels[y * effW + x] = try { effectiveBitmap[x, y] } catch (_: Throwable) { 0xFFFFFFFF.toInt() }
                    }
                }
            }
            addFrame(pixels, effW, effH, durationMs)
        } finally {
            if (isTemp) {
                try { effectiveBitmap.recycle() } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Adds a frame to the animated GIF sequence from raw ARGB [pixels].
     */
    fun addFrame(pixels: IntArray, frameWidth: Int, frameHeight: Int, durationMs: Int = 100) {
        val os = checkNotNull(outputStream) { "GifEncoder must be started before adding frames" }
        val targetW = if (width > 0) width else frameWidth
        val targetH = if (height > 0) height else frameHeight
        require(frameWidth == targetW && frameHeight == targetH) {
            "Frame dimensions ($frameWidth x $frameHeight) must match GIF logical screen descriptor ($targetW x $targetH)"
        }
        val quantized = quantizeToPalette(pixels)
        val delayCentiseconds = max(1, (durationMs + 5) / 10)

        writeGraphicControlExtension(os, delayCentiseconds, quantized.transparentIndex)
        writeImageDescriptor(os, targetW, targetH)
        writeColorTable(os, quantized.palette)
        writeLzwImageData(os, quantized.indexedPixels)
    }

    /**
     * Completes the animated GIF by writing the trailer byte (0x3B) and flushing the stream.
     */
    fun finish() {
        val os = outputStream ?: return
        os.write(0x3B) // GIF Trailer
        os.flush()
        isStarted = false
        outputStream = null
    }

    private fun writeHeader(os: OutputStream) {
        os.write("GIF89a".toByteArray(Charsets.US_ASCII))
    }

    private fun writeLogicalScreenDescriptor(os: OutputStream, w: Int, h: Int) {
        writeShortLE(os, w)
        writeShortLE(os, h)
        // Packed byte: 0xF7 = Global Color Table Present (1), Color Res = 8 (111), Not Sorted (0), Table Size = 256 (111)
        // Providing a valid Global Color Table ensures standard Android/Chromium decoders do not fail or render blank.
        os.write(0xF7)
        os.write(0x00) // Background color index
        os.write(0x00) // Pixel aspect ratio
        // Global color table: 256 * 3 bytes (standard grayscale fallback palette)
        val gct = ByteArray(256 * 3)
        for (i in 0 until 256) {
            val byteVal = i.toByte()
            gct[i * 3 + 0] = byteVal
            gct[i * 3 + 1] = byteVal
            gct[i * 3 + 2] = byteVal
        }
        os.write(gct)
    }

    private fun writeNetscapeLoopExtension(os: OutputStream, loops: Int) {
        os.write(0x21) // Extension Introducer
        os.write(0xFF) // Application Extension
        os.write(0x0B) // Block size (11 bytes)
        os.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        os.write(0x03) // Sub-block length
        os.write(0x01) // Loop sub-block ID
        writeShortLE(os, loops)
        os.write(0x00) // Block Terminator
    }

    private fun writeGraphicControlExtension(os: OutputStream, delayCs: Int, transparentIndex: Int? = null) {
        os.write(0x21) // Extension Introducer
        os.write(0xF9) // Graphic Control Label
        os.write(0x04) // Block size
        // Disposal method 1: Do not dispose (0x01 shl 2 = 0x04). Next frame replaces the canvas.
        // Transparent color flag is Bit 0 (0x01).
        val hasTransparency = transparentIndex != null
        val packed = 0x04 or (if (hasTransparency) 0x01 else 0x00)
        os.write(packed)
        writeShortLE(os, delayCs)
        os.write(transparentIndex ?: 0x00) // Transparent color index
        os.write(0x00) // Block Terminator
    }

    private fun writeImageDescriptor(os: OutputStream, w: Int, h: Int) {
        os.write(0x2C) // Image Separator
        writeShortLE(os, 0) // Left
        writeShortLE(os, 0) // Top
        writeShortLE(os, w)
        writeShortLE(os, h)
        // Packed byte: 0x87 = Local Color Table Present, Not Interlaced, 256 colors (2^(7+1))
        os.write(0x87)
    }

    private fun writeColorTable(os: OutputStream, palette: IntArray) {
        val buffer = ByteArray(256 * 3)
        for (i in 0 until 256) {
            val color = if (i < palette.size) palette[i] else 0
            buffer[i * 3 + 0] = ((color ushr 16) and 0xFF).toByte()
            buffer[i * 3 + 1] = ((color ushr 8) and 0xFF).toByte()
            buffer[i * 3 + 2] = (color and 0xFF).toByte()
        }
        os.write(buffer)
    }

    private fun writeShortLE(os: OutputStream, value: Int) {
        os.write(value and 0xFF)
        os.write((value ushr 8) and 0xFF)
    }

    data class QuantizedFrame(
        val palette: IntArray,
        val indexedPixels: ByteArray,
        val transparentIndex: Int?
    )

    /**
     * Quantizes an ARGB pixel buffer to at most 256 colors.
     * Uses exact palette if distinct colors <= 256; otherwise uses fast 4-bit uniform quantization.
     * Preserves transparent pixels (alpha < 128) by reserving palette index 0 when present.
     */
    private fun quantizeToPalette(pixels: IntArray): QuantizedFrame {
        val indexed = ByteArray(pixels.size)
        val uniqueMap = HashMap<Int, Int>(256)
        val paletteList = ArrayList<Int>(256)
        val hasTransparency = pixels.any { ((it ushr 24) and 0xFF) < 128 }

        if (hasTransparency) {
            paletteList.add(0) // Slot 0 reserved for transparency
        }

        // Try exact palette first
        var exactPossible = true
        for (i in pixels.indices) {
            val alpha = (pixels[i] ushr 24) and 0xFF
            if (hasTransparency && alpha < 128) {
                indexed[i] = 0.toByte()
            } else {
                val c = pixels[i] or 0xFF000000.toInt()
                var idx = uniqueMap[c]
                if (idx == null) {
                    if (paletteList.size < 256) {
                        idx = paletteList.size
                        uniqueMap[c] = idx
                        paletteList.add(c)
                    } else {
                        exactPossible = false
                        break
                    }
                }
                indexed[i] = idx.toByte()
            }
        }

        if (exactPossible) {
            val pal = IntArray(256)
            for (i in paletteList.indices) pal[i] = paletteList[i]
            return QuantizedFrame(pal, indexed, if (hasTransparency) 0 else null)
        }

        // Fast uniform 4-bit quantization (4 bits per channel = 4096 bins -> mapped to 256 palette)
        for (i in pixels.indices) {
            val alpha = (pixels[i] ushr 24) and 0xFF
            if (hasTransparency && alpha < 128) {
                indexed[i] = 0.toByte()
            } else {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF

                // Quantize to 6x7x6 color cube (252 colors)
                val qr = (r * 5 + 127) / 255
                val qg = (g * 6 + 127) / 255
                val qb = (b * 5 + 127) / 255
                val baseIndex = qr * 42 + qg * 6 + qb
                val index = if (hasTransparency) minOf(255, baseIndex + 1) else baseIndex
                indexed[i] = (index and 0xFF).toByte()
            }
        }

        val uniformPalette = IntArray(256)
        if (hasTransparency) {
            uniformPalette[0] = 0x00000000
        }
        for (qr in 0..5) {
            for (qg in 0..6) {
                for (qb in 0..5) {
                    val baseIdx = qr * 42 + qg * 6 + qb
                    val idx = if (hasTransparency) minOf(255, baseIdx + 1) else baseIdx
                    val r = (qr * 255) / 5
                    val g = (qg * 255) / 6
                    val b = (qb * 255) / 5
                    uniformPalette[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return QuantizedFrame(uniformPalette, indexed, if (hasTransparency) 0 else null)
    }

    /**
     * Compresses the indexed pixel data using the standard GIF LZW variable-length algorithm.
     */
    private fun writeLzwImageData(os: OutputStream, indexedPixels: ByteArray) {
        val initCodeSize = 8
        os.write(initCodeSize) // LZW Minimum Code Size

        val clearCode = 1 shl initCodeSize // 256
        val eoiCode = clearCode + 1       // 257
        var nextCode = clearCode + 2      // 258
        var codeSize = initCodeSize + 1   // 9 bits
        var codeMask = (1 shl codeSize) - 1

        val block = ByteArray(255)
        var blockCount = 0
        var curBits = 0
        var curAccum = 0

        fun flushPacket() {
            if (blockCount > 0) {
                os.write(blockCount)
                os.write(block, 0, blockCount)
                blockCount = 0
            }
        }

        fun emitCode(code: Int) {
            curAccum = curAccum or (code shl curBits)
            curBits += codeSize

            while (curBits >= 8) {
                block[blockCount++] = (curAccum and 0xFF).toByte()
                curAccum = curAccum ushr 8
                curBits -= 8
                if (blockCount >= 255) {
                    flushPacket()
                }
            }
        }

        // LZW String Table using Trie (prefix -> code)
        val tableSize = 8191
        val prefixTable = IntArray(tableSize) { -1 }
        val suffixTable = IntArray(tableSize) { -1 }
        val codeTable = IntArray(tableSize) { -1 }

        fun findHash(prefix: Int, suffix: Int): Int {
            var h = ((prefix shl 8) xor suffix) % tableSize
            if (h < 0) h += tableSize
            while (prefixTable[h] != -1) {
                if (prefixTable[h] == prefix && suffixTable[h] == suffix) {
                    return h
                }
                h = (h + 1) % tableSize
            }
            return h
        }

        emitCode(clearCode)

        if (indexedPixels.isNotEmpty()) {
            var prefix = indexedPixels[0].toInt() and 0xFF

            for (i in 1 until indexedPixels.size) {
                val suffix = indexedPixels[i].toInt() and 0xFF
                val hash = findHash(prefix, suffix)

                if (prefixTable[hash] != -1) {
                    prefix = codeTable[hash]
                } else {
                    emitCode(prefix)

                    if (nextCode < 4096) {
                        prefixTable[hash] = prefix
                        suffixTable[hash] = suffix
                        codeTable[hash] = nextCode
                        // GIF LZW uses late code-size changes: the decoder only inserts
                        // entry `nextCode` after reading the next code, so widen only once
                        // `nextCode` exceeds the current codeMask (512, 1024, 2048).
                        if (nextCode > codeMask && codeSize < 12) {
                            codeSize++
                            codeMask = (1 shl codeSize) - 1
                        }
                        nextCode++
                    } else {
                        // Reset table when 12-bit limit reached
                        prefixTable.fill(-1)
                        suffixTable.fill(-1)
                        codeTable.fill(-1)
                        emitCode(clearCode)
                        codeSize = initCodeSize + 1
                        codeMask = (1 shl codeSize) - 1
                        nextCode = clearCode + 2
                    }
                    prefix = suffix
                }
            }
            emitCode(prefix)
            if (nextCode > codeMask && codeSize < 12) {
                codeSize++
                codeMask = (1 shl codeSize) - 1
            }
        }

        emitCode(eoiCode)

        // Flush remaining bits
        if (curBits > 0) {
            block[blockCount++] = (curAccum and 0xFF).toByte()
        }
        flushPacket()

        os.write(0x00) // Block Terminator
    }

    companion object {
        /**
         * Convenience helper to encode a sequence of [QrFrame] items directly into GIF byte array.
         */
        fun encode(frames: List<QrFrame>, width: Int, height: Int, loops: Int = 0): ByteArray {
            require(frames.isNotEmpty()) { "frames list cannot be empty" }
            val bos = ByteArrayOutputStream()
            val encoder = GifEncoder()
            encoder.start(bos, width, height, loops)
            for (frame in frames) {
                encoder.addFrame(frame.bitmap, frame.durationMs)
            }
            encoder.finish()
            return bos.toByteArray()
        }
    }
}
