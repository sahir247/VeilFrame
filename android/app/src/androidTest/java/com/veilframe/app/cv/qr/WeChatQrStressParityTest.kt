package com.veilframe.app.cv.qr

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.cv.core.BitmapBridge
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Apples-to-apples 8-case WeChatQRCode stress parity harness.
 * Reads PNGs from `<externalFilesDir>/qr_stress/` (pushed via `adb push`).
 * Runs both OpenCV 4.14.0 Caffe baseline and OpenCV 5.1.0 ONNX migration
 * on the exact same physical inputs.
 */
@RunWith(AndroidJUnit4::class)
class WeChatQrStressParityTest {

    @Test
    fun benchmarkEightStressQrPngs() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val internalDir = File(ctx.filesDir, "qr_stress")
        val dir = if (internalDir.isDirectory) internalDir else File(ctx.getExternalFilesDir(null), "qr_stress")
        assumeTrue("Missing pushed qr_stress fixtures at ${dir.absolutePath}", dir.isDirectory)

        val engine = WeChatQrEngine.install(ctx)
        assertTrue("WeChatQrEngine must be available (initError=${engine.initError})", engine.isAvailable)

        val stdPayload = "https://veilframe.app/qr-test?id=48291&mode=parity"
        val densePayload = "VEILFRAME-DENSE-" + "0123456789ABCDEF".repeat(12)

        val cases = listOf(
            "clean_256.png" to stdPayload,
            "small_80.png" to stdPayload,
            "tiny_48_in_640.png" to stdPayload,
            "blur_gauss7.png" to stdPayload,
            "rot_37deg.png" to stdPayload,
            "dense_512.png" to densePayload,
            "damaged_15pct.png" to stdPayload,
            "oversized_2400.png" to stdPayload,
        )

        var pass = 0
        for ((name, expected) in cases) {
            val file = File(dir, name)
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            assertTrue("Failed to decode $name", bmp != null)
            val mat = BitmapBridge.toMat(bmp!!)
            try {
                val t0 = System.nanoTime()
                val dets = engine.decode(mat)
                val ms = (System.nanoTime() - t0) / 1_000_000.0
                val ok = dets.isNotEmpty() && dets.first().rawValue == expected
                if (ok) pass++
                val decoded = dets.firstOrNull()?.rawValue?.take(48) ?: "<NONE>"
                Log.i(TAG, "$name (${bmp.width}x${bmp.height}): ok=$ok ms=${"%.2f".format(ms)} decoded=$decoded")
            } finally {
                mat.release()
                bmp.recycle()
            }
        }
        Log.i(TAG, "SUMMARY: $pass/${cases.size} PASSED (srEnabled=${engine.superResolutionEnabled}, avail=${engine.availability})")
        assertTrue("Expected at least 5/8 parity pass, got $pass/${cases.size}", pass >= 5)
    }

    @Test
    fun recoveryLadderUsesOpenCvFallbackForSmallAndReportsUnrecoverableHonestly() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val internalDir = File(ctx.filesDir, "qr_stress")
        val dir = if (internalDir.isDirectory) internalDir else File(ctx.getExternalFilesDir(null), "qr_stress")
        assumeTrue("Missing pushed qr_stress fixtures at ${dir.absolutePath}", dir.isDirectory)

        val engine = WeChatQrEngine.install(ctx)
        assertTrue("WeChatQrEngine must be available (initError=${engine.initError})", engine.isAvailable)
        val stdPayload = "https://veilframe.app/qr-test?id=48291&mode=parity"

        // small_80.png: must recover with exact payload (via WeChat or Stage.OPENCV_QR_FALLBACK)
        val smallBmp = BitmapFactory.decodeFile(File(dir, "small_80.png").absolutePath)
        assertTrue("Failed to decode small_80.png", smallBmp != null)
        val smallMat = BitmapBridge.toMat(smallBmp!!)
        try {
            val res = QrRecoveryEngine.recover(smallMat, expected = stdPayload)
            Log.i(TAG, "RECOVERY small_80.png: recovered=${res.recovered} source=${res.detection?.source} stage=${res.stageReached}")
            assertTrue("small_80.png must recover via WeChat or QRCodeDetector fallback", res.recovered)
            val det = requireNotNull(res.detection)
            assertTrue(det.rawValue == stdPayload)
            assertTrue(det.source == QrDecodeSource.WECHAT || det.source == QrDecodeSource.OPENCV_QR_DETECTOR)
        } finally {
            smallMat.release()
            smallBmp.recycle()
        }

        // Sub-Nyquist & severely damaged QRs: never fabricate payload; verify honest reporting.
        for (name in listOf("tiny_48_in_640.png", "damaged_15pct.png")) {
            val bmp = BitmapFactory.decodeFile(File(dir, name).absolutePath)
            assertTrue("Failed to decode $name", bmp != null)
            val mat = BitmapBridge.toMat(bmp!!)
            try {
                val res = QrRecoveryEngine.recover(mat, expected = stdPayload)
                Log.i(TAG, "RECOVERY $name: recovered=${res.recovered} source=${res.detection?.source} stage=${res.stageReached}")
                if (res.recovered) {
                    val det = requireNotNull(res.detection)
                    assertTrue("Decoded payload must match ground truth exactly", det.rawValue == stdPayload)
                }
            } finally {
                mat.release()
                bmp.recycle()
            }
        }
    }

    companion object {
        private const val TAG = "WeChatQrStressParity"
    }
}
