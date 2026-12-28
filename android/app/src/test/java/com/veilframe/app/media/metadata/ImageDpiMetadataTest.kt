package com.veilframe.app.media.metadata

import com.veilframe.app.document.DocumentExportEngine
import com.veilframe.app.media.compression.StreamingTiff
import com.veilframe.app.pdf.operations.PdfImageOutputSize
import com.veilframe.app.pdf.operations.PdfImageRasterBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class ImageDpiMetadataTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseCustomDpiValidatesBounds() {
        assertEquals(72, ImageDpiMetadata.parseCustomDpi("72"))
        assertEquals(300, ImageDpiMetadata.parseCustomDpi(" 300 "))
        assertEquals(600, ImageDpiMetadata.parseCustomDpi("600"))
        assertNull(ImageDpiMetadata.parseCustomDpi("35"))
        assertNull(ImageDpiMetadata.parseCustomDpi("601"))
        assertNull(ImageDpiMetadata.parseCustomDpi("abc"))
        assertEquals(1200, ImageDpiMetadata.parseCustomDpi("1200", 36, 1200))
    }

    @Test
    fun pixelsPerMeterMatchesStandardConversions() {
        assertEquals(2835, ImageDpiMetadata.pixelsPerMeter(72))
        assertEquals(5906, ImageDpiMetadata.pixelsPerMeter(150))
        assertEquals(11811, ImageDpiMetadata.pixelsPerMeter(300))
    }

    @Test
    fun patchesExistingAndMissingJpegJfifDpi() {
        // Existing JFIF APP0 header with 72 DPI
        val existing = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
            0x01, 0x02, 0x01, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val patchedExisting = ImageDpiMetadata.patchJpegJfifBytes(existing, 300)
        assertEquals(1, patchedExisting[13].toInt() and 0xFF)
        assertEquals(300, ((patchedExisting[14].toInt() and 0xFF) shl 8) or (patchedExisting[15].toInt() and 0xFF))
        assertEquals(300, ((patchedExisting[16].toInt() and 0xFF) shl 8) or (patchedExisting[17].toInt() and 0xFF))

        // Bare SOI + EOI without APP0: must insert valid 18-byte JFIF APP0 marker
        val bare = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDB.toByte(), 0x00, 0x04, 0x00, 0x00)
        val patchedBare = ImageDpiMetadata.patchJpegJfifBytes(bare, 240)
        assertEquals(bare.size + 18, patchedBare.size)
        assertEquals(0xE0, patchedBare[3].toInt() and 0xFF)
        assertEquals(1, patchedBare[13].toInt() and 0xFF)
        assertEquals(240, ((patchedBare[14].toInt() and 0xFF) shl 8) or (patchedBare[15].toInt() and 0xFF))
    }

    @Test
    fun insertsAndReplacesPngPhysChunkWithValidCrc() {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        fun addChunk(type: String, payload: ByteArray) {
            val t = type.toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply { update(t); update(payload) }.value.toInt()
            out.write(ByteBuffer.allocate(4).putInt(payload.size).array())
            out.write(t)
            out.write(payload)
            out.write(ByteBuffer.allocate(4).putInt(crc).array())
        }
        addChunk("IHDR", ByteArray(13))
        addChunk("IDAT", byteArrayOf(1, 2, 3))
        addChunk("IEND", ByteArray(0))

        val patched = ImageDpiMetadata.patchPngPhysBytes(out.toByteArray(), 300)
        val replaced = ImageDpiMetadata.patchPngPhysBytes(patched, 600)

        fun readPhysPpm(bytes: ByteArray): Pair<Int, Int>? {
            var pos = 8
            var count = 0
            var result: Pair<Int, Int>? = null
            while (pos + 12 <= bytes.size) {
                val len = ByteBuffer.wrap(bytes, pos, 4).int
                val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
                val payload = bytes.copyOfRange(pos + 8, pos + 8 + len)
                val storedCrc = ByteBuffer.wrap(bytes, pos + 8 + len, 4).int
                val actualCrc = CRC32().apply {
                    update(bytes, pos + 4, 4)
                    update(payload)
                }.value.toInt()
                assertEquals("CRC mismatch on chunk $type", actualCrc, storedCrc)
                if (type == "pHYs") {
                    count++
                    val buf = ByteBuffer.wrap(payload)
                    result = buf.int to buf.int
                    assertEquals(1, buf.get().toInt())
                }
                pos += 12 + len
            }
            assertEquals("Expected exactly one pHYs chunk", 1, count)
            return result
        }

        val p300 = readPhysPpm(patched)
        assertNotNull(p300)
        assertEquals(11811, p300!!.first)
        assertEquals(11811, p300.second)

        val p600 = readPhysPpm(replaced)
        assertEquals(23622, p600!!.first)
        assertEquals(23622, p600.second)
    }

    @Test
    fun patchesBmpResolutionHeaderAndStreamingTiffDpi() {
        val bmp = ByteArray(54)
        bmp[0] = 'B'.code.toByte()
        bmp[1] = 'M'.code.toByte()
        val patchedBmp = ImageDpiMetadata.patchBmpBytes(bmp, 300)
        val buf = ByteBuffer.wrap(patchedBmp, 38, 8).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(11811, buf.int)
        assertEquals(11811, buf.int)

        val tiffFile = File(tempFolder.root, "dpi_test.tiff")
        StreamingTiff.write(tiffFile, width = 4, height = 4, includeAlpha = false, dpi = 300) { _, row ->
            row.fill(0xFF112233.toInt())
        }
        val tiffBytes = tiffFile.readBytes()
        val le = ByteBuffer.wrap(tiffBytes).order(ByteOrder.LITTLE_ENDIAN)
        val ifdOffset = le.getInt(4)
        val entryCount = le.getShort(ifdOffset).toInt() and 0xFFFF
        var xRes: Pair<Int, Int>? = null
        var yRes: Pair<Int, Int>? = null
        for (i in 0 until entryCount) {
            val base = ifdOffset + 2 + i * 12
            val tag = le.getShort(base).toInt() and 0xFFFF
            val valOff = le.getInt(base + 8)
            if (tag == 282) xRes = le.getInt(valOff) to le.getInt(valOff + 4)
            if (tag == 283) yRes = le.getInt(valOff) to le.getInt(valOff + 4)
        }
        assertEquals(300 to 1, xRes)
        assertEquals(300 to 1, yRes)
    }

    @Test
    fun pdfRasterAndImageToPdfDpiMathRespectOptionsAndBudget() {
        // US Letter 612 x 792 pt
        assertEquals(1275 to 1650, PdfImageRasterBudget.resolveDimensions(612f, 792f, 150, PdfImageOutputSize.Original))
        assertEquals(638 to 825, PdfImageRasterBudget.resolveDimensions(612f, 792f, 150, PdfImageOutputSize.ScalePercent(50)))
        assertEquals(1236 to 1600, PdfImageRasterBudget.resolveDimensions(612f, 792f, 150, PdfImageOutputSize.MaxEdgePx(1600)))
        assertEquals(773 to 1000, PdfImageRasterBudget.resolveDimensions(612f, 792f, 150, PdfImageOutputSize.CustomPx(1000, 1000, keepAspect = true)))
        assertEquals(1000 to 1000, PdfImageRasterBudget.resolveDimensions(612f, 792f, 150, PdfImageOutputSize.CustomPx(1000, 1000, keepAspect = false)))

        // Letter 600 DPI (5100x6600 = 33.66 MP) now fits within the 40 MP raster budget.
        assertEquals(5100 to 6600, PdfImageRasterBudget.resolveDimensions(612f, 792f, 600, PdfImageOutputSize.Original))
        // Legal 600 DPI (5100x8400) still exceeds the 8192 px / 40 MP raster budget.
        var threwBudget = false
        try {
            PdfImageRasterBudget.resolveDimensions(612f, 1008f, 600, PdfImageOutputSize.Original)
        } catch (_: IllegalArgumentException) {
            threwBudget = true
        }
        assertTrue("Expected 600 DPI Legal (42.8 MP / 8400 px) to exceed 40 MP raster budget", threwBudget)

        // Image to PDF FIT_IMAGE sizing
        assertEquals(720f to 480f, PdfImageRasterBudget.resolveImageToPdfPagePoints(3000, 2000, 300))
        assertEquals(1440f to 960f, PdfImageRasterBudget.resolveImageToPdfPagePoints(3000, 2000, 150))

        // DocumentExportEngine ORIGINAL_IMAGE DPI scaling
        val noDpi = DocumentExportEngine.resolvePageDimensions(
            2400, 1800,
            DocumentExportEngine.ExportOptions(paperSize = DocumentExportEngine.PaperSize.ORIGINAL_IMAGE, dpi = null),
        )
        assertEquals(2400 to 1800, noDpi)
        val dpi300 = DocumentExportEngine.resolvePageDimensions(
            2400, 1800,
            DocumentExportEngine.ExportOptions(paperSize = DocumentExportEngine.PaperSize.ORIGINAL_IMAGE, dpi = 300),
        )
        assertEquals(576 to 432, dpi300)
    }

    @Test
    fun streamingFileDpiPatchInsertsJfifAndReplacesPngPhys() {
        val jpegFile = File(tempFolder.root, "stream_bare.jpg")
        val bare = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDB.toByte(), 0x00, 0x04, 0x00, 0x00) +
            ByteArray(128 * 1024) { 0x55 }
        jpegFile.writeBytes(bare)
        assertTrue(ImageDpiMetadata.patchJpegJfifDpi(jpegFile, 240))
        val patchedJpeg = jpegFile.readBytes()
        assertEquals(bare.size + 18, patchedJpeg.size)
        assertEquals(0xE0, patchedJpeg[3].toInt() and 0xFF)
        assertEquals(240, ((patchedJpeg[14].toInt() and 0xFF) shl 8) or (patchedJpeg[15].toInt() and 0xFF))

        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        fun addChunk(type: String, payload: ByteArray) {
            val t = type.toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply { update(t); update(payload) }.value.toInt()
            out.write(ByteBuffer.allocate(4).putInt(payload.size).array())
            out.write(t)
            out.write(payload)
            out.write(ByteBuffer.allocate(4).putInt(crc).array())
        }
        addChunk("IHDR", ByteArray(13))
        addChunk("IDAT", ByteArray(128 * 1024) { 7 })
        addChunk("IEND", ByteArray(0))
        val pngFile = File(tempFolder.root, "stream.png")
        pngFile.writeBytes(out.toByteArray())
        assertTrue(ImageDpiMetadata.patchPngPhysDpi(pngFile, 300))
        assertTrue(ImageDpiMetadata.patchPngPhysDpi(pngFile, 600))
        val bytes = pngFile.readBytes()
        var pos = 8
        var physCount = 0
        var ppmX = 0
        while (pos + 12 <= bytes.size) {
            val len = ByteBuffer.wrap(bytes, pos, 4).int
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            if (type == "pHYs") {
                physCount++
                ppmX = ByteBuffer.wrap(bytes, pos + 8, 4).int
            }
            pos += 12 + len
        }
        assertEquals(1, physCount)
        assertEquals(ImageDpiMetadata.pixelsPerMeter(600), ppmX)
    }
}
