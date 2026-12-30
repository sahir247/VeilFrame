package com.veilframe.app.pdf.operations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfImageRasterBudgetTest {
    @Test fun validatesGeometryBeforeRasterAllocation() {
        PdfImageRasterBudget.requireFits(595f, 842f, 150)
        // 600 DPI A4 (595x842 pt -> 4959x7017 = 34.8 MP) and Letter (5100x6600 = 33.7 MP) fit within 40 MP cap.
        assertEquals(4959 to 7017, PdfImageRasterBudget.resolveDimensions(595f, 842f, 600))
        assertEquals(5100 to 6600, PdfImageRasterBudget.resolveDimensions(612f, 792f, 600))
        // Tabloid 11x17 (792x1224 pt) at 300 DPI (3300x5100 = 16.8 MP) fits within 40 MP cap.
        assertEquals(3300 to 5100, PdfImageRasterBudget.resolveDimensions(792f, 1224f, 300))
        // Oversized (>40 MP or >8192 px edge) still fails closed.
        assertThrows(IllegalArgumentException::class.java) { PdfImageRasterBudget.requireFits(612f, 1008f, 600) } // Legal 600 DPI = 8400px / 42.8 MP
        assertThrows(IllegalArgumentException::class.java) { PdfImageRasterBudget.requireFits(Float.NaN, 842f, 150) }
        assertThrows(IllegalArgumentException::class.java) { PdfImageRasterBudget.requireFits(20_000f, 10f, 150) }
        assertThrows(IllegalArgumentException::class.java) { PdfImageRasterBudget.requireFits(595f, 842f, 0) }
    }

    @Test fun validatesEverySelectedPageBoxNotOnlyPageOne() {
        // Page 1 is Letter (fits at 600 DPI), Page 2 is 18x24 Poster (fails at 600 DPI).
        val mixedBoxes = listOf(612f to 792f, 1296f to 1728f)
        val allFail = PdfImageRasterBudget.validateAllSelectedPages(mixedBoxes, selectedPages = null, dpi = 600)
        assertTrue(allFail.isFailure)
        assertTrue("Expected offending page 2 in message, got ${allFail.exceptionOrNull()?.message}",
            allFail.exceptionOrNull()?.message?.contains("Page 2") == true)

        // Selecting only page 1 succeeds with Letter dimensions.
        assertEquals(5100 to 6600, PdfImageRasterBudget.validateAllSelectedPages(mixedBoxes, listOf(1), dpi = 600).getOrThrow())
        // Selecting both pages at 150 DPI returns the largest (page 2).
        assertEquals(2700 to 3600, PdfImageRasterBudget.validateAllSelectedPages(mixedBoxes, null, dpi = 150).getOrThrow())
    }

    @Test fun enforcesNativeMemoryHeadroomBeforeLargeRaster() {
        val letter600Bytes = 5100L * 6600L * 4L
        assertThrows(IllegalStateException::class.java) {
            PdfImageRasterBudget.requireMemoryHeadroom(5100, 6600, letter600Bytes) // too tight
        }
        PdfImageRasterBudget.requireMemoryHeadroom(
            5100,
            6600,
            letter600Bytes * 2L + PdfImageRasterBudget.MIN_MEMORY_RESERVE_BYTES,
        )
    }

    @Test fun largePaperIsAdmittedOnlyForBoundedEncoders() {
        for (format in listOf(ImageFormat.JPEG, ImageFormat.PNG)) {
            fun dims(w: Float, h: Float) =
                PdfImageRasterBudget.resolveDimensions(w, h, 600, fileFormat = format)
            assertEquals(7017 to 9925, dims(842f, 1191f))
            assertEquals(6600 to 10200, dims(792f, 1224f))
            assertEquals(10200 to 6600, dims(1224f, 792f))
            assertEquals(5100 to 8400, dims(612f, 1008f))
            assertThrows(IllegalArgumentException::class.java) { dims(1296f, 1728f) }
            assertThrows(IllegalArgumentException::class.java) { dims(1100f, 1100f) }
            val mixed = listOf(612f to 792f, 792f to 1224f, 1296f to 1728f)
            assertEquals(6600 to 10200,
                PdfImageRasterBudget.validateAllSelectedPages(mixed, listOf(1, 2), 600, fileFormat = format).getOrThrow())
            val problem = PdfImageRasterBudget.validateAllSelectedPages(mixed, null, 600, fileFormat = format)
            assertTrue(problem.exceptionOrNull()?.message?.contains("Page 3") == true)
        }
        val problem = assertThrows(IllegalArgumentException::class.java) {
            PdfImageRasterBudget.resolveDimensions(792f, 1224f, 600, fileFormat = ImageFormat.WEBP)
        }
        assertTrue(problem.message?.contains("PNG or JPEG") == true)
        assertThrows(IllegalArgumentException::class.java) {
            PdfImageRasterBudget.resolveDimensions(792f, 1224f, 600)
        }
    }

    @Test fun memoryCheckUsesOneStripAndRejectsRiskyWebPOnLowRam() {
        val mib = 1024L * 1024
        for (format in listOf(ImageFormat.JPEG, ImageFormat.PNG)) {
            val rows = PdfImageRasterBudget.rasterRows(7017, 9925, format)
            assertTrue(rows > 8 && rows * 7017L * 4 <= 8 * mib)
            PdfImageRasterBudget.requireMemoryHeadroom(7017, 9925, 80 * mib, format, lowRam = true)
            assertThrows(IllegalStateException::class.java) {
                PdfImageRasterBudget.requireMemoryHeadroom(7017, 9925, 64 * mib, format)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            PdfImageRasterBudget.requireMemoryHeadroom(5100, 6600, 512 * mib, ImageFormat.WEBP, lowRam = true)
        }
        PdfImageRasterBudget.requireMemoryHeadroom(5100, 6600, 512 * mib, ImageFormat.WEBP)
        PdfImageRasterBudget.requireMemoryHeadroom(1275, 1650, 96 * mib, ImageFormat.WEBP, lowRam = true)
    }
}
