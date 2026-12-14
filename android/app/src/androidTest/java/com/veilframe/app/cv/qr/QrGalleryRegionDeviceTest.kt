package com.veilframe.app.cv.qr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.veilframe.app.qr.scanner.QrGalleryRecovery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class QrGalleryRegionDeviceTest {
    @Test fun smallOffCenterPayloadSurvivesLargePhotoAdmission() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val payload = "VeilFrame-region-roundtrip"
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 111, 111)
        val photo = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888)
        val code = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        val file = File.createTempFile("qr_region_fixture_", ".png", context.cacheDir)
        try {
            photo.eraseColor(Color.WHITE)
            val pixels = IntArray(matrix.width * matrix.height) { i ->
                if (matrix[i % matrix.width, i / matrix.width]) Color.BLACK else Color.WHITE
            }
            code.setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
            Canvas(photo).drawBitmap(code, 2780f, 1780f, null)
            file.outputStream().use { assertTrue(photo.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            assertEquals(payload, QrGalleryRecovery.decode(context, Uri.fromFile(file)))
            // Exercise the no-scratch-copy path against the same off-center code.
            assertEquals(payload, QrGalleryRecovery.decodeSeekable(context, Uri.fromFile(file)))
        } finally {
            code.recycle()
            photo.recycle()
            file.delete()
        }
    }
    @Test fun directRecoveryRejectsOversizedAndMalformedFiles() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("qr_direct_limit_", ".png", context.cacheDir)
        try {
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            assertNull(QrGalleryRecovery.decodeSeekable(context, Uri.fromFile(file)))
            java.io.RandomAccessFile(file, "rw").use { it.setLength(512L * 1024 * 1024 + 1) }
            assertNull(QrGalleryRecovery.decodeSeekable(context, Uri.fromFile(file)))
        } finally { file.delete() }
    }
}
