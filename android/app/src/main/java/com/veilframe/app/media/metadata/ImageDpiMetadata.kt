package com.veilframe.app.media.metadata

import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.roundToInt

/**
 * Shared DPI validation, math, and container-level physical resolution metadata writer.
 * Writes density headers directly (JPEG JFIF APP0, PNG pHYs, BMP biXPelsPerMeter/biYPelsPerMeter,
 * TIFF XResolution/YResolution) without adding personal EXIF tags, so DPI stays intact even when
 * privacy stripping (`stripExif = true`) is enabled.
 */
object ImageDpiMetadata {
    private const val TAG = "VeilFrame.ImageDpi"

    const val MIN_PDF_DPI = 36
    const val MAX_PDF_DPI = 600
    const val MIN_IMAGE_DPI = 36
    const val MAX_IMAGE_DPI = 1200
    const val DEFAULT_PDF_DPI = 150
    val DPI_PRESETS: List<Int> = listOf(72, 150, 300, 600)

    private val PNG_SIGNATURE = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)
    private val JFIF_SIG = byteArrayOf('J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0)
    private const val MAX_IN_MEMORY_PATCH_BYTES = 64L * 1024L * 1024L

    fun supportsDpiMetadata(formatName: String): Boolean = when (formatName.trim().lowercase(java.util.Locale.US)) {
        "jpg", "jpeg", "png", "bmp", "tiff", "tif", "webp" -> true
        else -> false
    }

    fun parseCustomDpi(
        raw: String,
        minDpi: Int = MIN_PDF_DPI,
        maxDpi: Int = MAX_PDF_DPI,
    ): Int? {
        val value = raw.trim().toIntOrNull() ?: return null
        return value.takeIf { it in minDpi..maxDpi }
    }

    fun pixelsPerMeter(dpi: Int): Int {
        require(dpi in MIN_IMAGE_DPI..MAX_IMAGE_DPI) { "DPI must be between $MIN_IMAGE_DPI and $MAX_IMAGE_DPI" }
        return (dpi / 0.0254).roundToInt().coerceAtLeast(1)
    }

    /** Patches DPI metadata directly inside an encoded image file on disk. */
    fun applyDpiToFile(file: File, formatName: String, dpi: Int): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        require(dpi in MIN_IMAGE_DPI..MAX_IMAGE_DPI) { "DPI must be between $MIN_IMAGE_DPI and $MAX_IMAGE_DPI" }
        return when (formatName.trim().lowercase(java.util.Locale.US)) {
            "jpg", "jpeg" -> patchJpegJfifDpi(file, dpi)
            "png" -> patchPngPhysDpi(file, dpi)
            "bmp" -> patchBmpDpi(file, dpi)
            "tiff", "tif" -> true // Written natively by StreamingTiff
            "webp" -> applyExifDpi(file, dpi)
            else -> false
        }
    }

    /** Returns a copy of encoded [bytes] with DPI metadata embedded (for ZIP entries). */
    fun applyDpiToBytes(bytes: ByteArray, formatName: String, dpi: Int): ByteArray {
        require(dpi in MIN_IMAGE_DPI..MAX_IMAGE_DPI) { "DPI must be between $MIN_IMAGE_DPI and $MAX_IMAGE_DPI" }
        return when (formatName.trim().lowercase(java.util.Locale.US)) {
            "jpg", "jpeg" -> patchJpegJfifBytes(bytes, dpi)
            "png" -> patchPngPhysBytes(bytes, dpi)
            "bmp" -> patchBmpBytes(bytes, dpi)
            else -> bytes
        }
    }

    fun applyExifDpi(file: File, dpi: Int): Boolean = try {
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_X_RESOLUTION, "$dpi/1")
        exif.setAttribute(ExifInterface.TAG_Y_RESOLUTION, "$dpi/1")
        exif.setAttribute(ExifInterface.TAG_RESOLUTION_UNIT, "2")
        exif.saveAttributes()
        true
    } catch (e: Exception) {
        Log.w(TAG, "Failed writing EXIF DPI to ${file.name}: ${e.message}")
        false
    }

    internal fun patchJpegJfifDpi(file: File, dpi: Int): Boolean {
        return try {
            // Fast path: patch existing JFIF APP0 header in place without reading full file.
            RandomAccessFile(file, "rw").use { raf ->
                if (raf.length() < 20L) return false
                val hdr = ByteArray(20)
                raf.readFully(hdr)
                if (matchesJfifHeader(hdr)) {
                    raf.seek(13L)
                    raf.write(1) // density_units = dots per inch
                    raf.write((dpi ushr 8) and 0xFF)
                    raf.write(dpi and 0xFF)
                    raf.write((dpi ushr 8) and 0xFF)
                    raf.write(dpi and 0xFF)
                    return true
                }
            }
            if (file.length() > MAX_IN_MEMORY_PATCH_BYTES) {
                return applyExifDpi(file, dpi)
            }
            val original = file.readBytes()
            val patched = patchJpegJfifBytes(original, dpi)
            if (patched === original) return false
            val tmp = File(file.parentFile, "${file.name}.dpi.tmp")
            try {
                tmp.writeBytes(patched)
                check(tmp.renameTo(file) || tmp.copyTo(file, overwrite = true).let { true })
            } finally {
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed patching JPEG JFIF DPI: ${e.message}")
            false
        }
    }

    internal fun patchJpegJfifBytes(bytes: ByteArray, dpi: Int): ByteArray {
        if (bytes.size < 4 || (bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) {
            return bytes
        }
        if (bytes.size >= 20 && matchesJfifHeader(bytes)) {
            val out = bytes.copyOf()
            out[13] = 1
            out[14] = ((dpi ushr 8) and 0xFF).toByte()
            out[15] = (dpi and 0xFF).toByte()
            out[16] = ((dpi ushr 8) and 0xFF).toByte()
            out[17] = (dpi and 0xFF).toByte()
            return out
        }
        // Insert a standard 18-byte JFIF APP0 segment immediately after SOI (FF D8).
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
            0x01, 0x02,
            0x01, // dots per inch
            ((dpi ushr 8) and 0xFF).toByte(), (dpi and 0xFF).toByte(),
            ((dpi ushr 8) and 0xFF).toByte(), (dpi and 0xFF).toByte(),
            0x00, 0x00,
        )
        val out = ByteArray(bytes.size + app0.size)
        out[0] = bytes[0]
        out[1] = bytes[1]
        app0.copyInto(out, 2)
        bytes.copyInto(out, 2 + app0.size, 2)
        return out
    }

    private fun matchesJfifHeader(data: ByteArray): Boolean {
        if ((data[0].toInt() and 0xFF) != 0xFF || (data[1].toInt() and 0xFF) != 0xD8) return false
        if ((data[2].toInt() and 0xFF) != 0xFF || (data[3].toInt() and 0xFF) != 0xE0) return false
        val segLen = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        if (segLen < 16) return false
        for (i in JFIF_SIG.indices) {
            if (data[6 + i] != JFIF_SIG[i]) return false
        }
        return true
    }

    internal fun patchPngPhysDpi(file: File, dpi: Int): Boolean {
        return try {
            if (file.length() > MAX_IN_MEMORY_PATCH_BYTES) return false
            val original = file.readBytes()
            val patched = patchPngPhysBytes(original, dpi)
            if (patched === original) return false
            val tmp = File(file.parentFile, "${file.name}.dpi.tmp")
            try {
                tmp.writeBytes(patched)
                check(tmp.renameTo(file) || tmp.copyTo(file, overwrite = true).let { true })
            } finally {
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed patching PNG pHYs DPI: ${e.message}")
            false
        }
    }

    internal fun patchPngPhysBytes(bytes: ByteArray, dpi: Int): ByteArray {
        if (bytes.size < 33) return bytes
        for (i in PNG_SIGNATURE.indices) {
            if (bytes[i] != PNG_SIGNATURE[i]) return bytes
        }
        val ppm = pixelsPerMeter(dpi)
        val physChunk = buildPngPhysChunk(ppm)
        val out = ByteArrayOutputStream(bytes.size + physChunk.size)
        out.write(bytes, 0, 8)
        var offset = 8
        var physWritten = false
        while (offset + 12 <= bytes.size) {
            val len = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.BIG_ENDIAN).int
            if (len < 0 || offset + 12L + len > bytes.size) return bytes
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            val totalChunkLen = 12 + len
            if (type == "pHYs") {
                if (!physWritten) {
                    out.write(physChunk)
                    physWritten = true
                }
            } else {
                if (type == "IDAT" && !physWritten) {
                    out.write(physChunk)
                    physWritten = true
                }
                out.write(bytes, offset, totalChunkLen)
            }
            offset += totalChunkLen
        }
        if (!physWritten) return bytes
        if (offset < bytes.size) {
            out.write(bytes, offset, bytes.size - offset)
        }
        return out.toByteArray()
    }

    internal fun buildPngPhysChunk(pixelsPerMeter: Int): ByteArray {
        val type = byteArrayOf('p'.code.toByte(), 'H'.code.toByte(), 'Y'.code.toByte(), 's'.code.toByte())
        val payload = ByteBuffer.allocate(9).order(ByteOrder.BIG_ENDIAN)
            .putInt(pixelsPerMeter)
            .putInt(pixelsPerMeter)
            .put(1) // unit specifier: meter
            .array()
        val crc = CRC32().apply {
            update(type)
            update(payload)
        }.value.toInt()
        return ByteBuffer.allocate(4 + 4 + 9 + 4).order(ByteOrder.BIG_ENDIAN)
            .putInt(9)
            .put(type)
            .put(payload)
            .putInt(crc)
            .array()
    }

    internal fun patchBmpDpi(file: File, dpi: Int): Boolean {
        return try {
            val ppm = pixelsPerMeter(dpi)
            RandomAccessFile(file, "rw").use { raf ->
                if (raf.length() < 54L) return false
                val magic = ByteArray(2)
                raf.readFully(magic)
                if (magic[0] != 'B'.code.toByte() || magic[1] != 'M'.code.toByte()) return false
                val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(ppm)
                    .putInt(ppm)
                    .array()
                raf.seek(38L)
                raf.write(buf)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed patching BMP DPI: ${e.message}")
            false
        }
    }

    internal fun patchBmpBytes(bytes: ByteArray, dpi: Int): ByteArray {
        if (bytes.size < 54 || bytes[0] != 'B'.code.toByte() || bytes[1] != 'M'.code.toByte()) return bytes
        val out = bytes.copyOf()
        val ppm = pixelsPerMeter(dpi)
        ByteBuffer.wrap(out, 38, 8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(ppm)
            .putInt(ppm)
        return out
    }
}
