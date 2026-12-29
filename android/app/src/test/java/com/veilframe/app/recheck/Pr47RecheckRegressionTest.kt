package com.veilframe.app.recheck

import android.graphics.Bitmap
import android.graphics.RectF
import com.veilframe.app.media.ImagePiiRegionScanner
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.qr.AnimatedQrGenerator
import com.veilframe.app.qr.model.ImageSource
import com.veilframe.app.qr.model.ImageSourceStyle
import com.veilframe.app.qr.model.LogoStyle
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrFrame
import com.veilframe.app.updates.AppUpdateManager
import com.veilframe.app.updates.AppUpdateManager.Companion.VerifiedUpdateIdentity
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pr47RecheckRegressionTest {

    private fun allocateBitmapReflectively(): Bitmap {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val method = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return method.invoke(unsafe, Bitmap::class.java) as Bitmap
    }

    @Test
    fun updater_refusesCrossTagReleaseAssetMismatch() {
        val identity = VerifiedUpdateIdentity(
            versionCode = 232L,
            versionName = "2.3.2",
            tagName = "v2.3.2",
            apkName = "VeilFrame-android-arm64-v8a.apk",
            expectedSha256 = "a".repeat(64),
            changelog = "notes",
        )
        val assets = JSONArray().put(
            JSONObject()
                .put("name", "VeilFrame-android-arm64-v8a.apk")
                .put("browser_download_url", "https://example.invalid/v2.3.1/apk")
                .put("size", 1024L)
                .put("digest", "sha256:" + "a".repeat(64)),
        )
        val mismatched = AppUpdateManager.resolveReleaseAssetSelection(
            identity = identity,
            releaseTagName = "v2.3.1",
            releaseBodyChangelog = "",
            assets = assets,
        )
        assertEquals("", mismatched.downloadUrl)

        val matched = AppUpdateManager.resolveReleaseAssetSelection(
            identity = identity,
            releaseTagName = "v2.3.2",
            releaseBodyChangelog = "",
            assets = assets,
        )
        assertEquals("https://example.invalid/v2.3.1/apk", matched.downloadUrl)
    }

    @Test
    fun mergeRegionDetections_handlesOverBudgetWithoutCrashing() {
        val oversized = (0 until (ImagePiiRegionScanner.MAX_DETECTIONS + 250)).map { i ->
            val x = (i % 100) * 10f
            val y = (i / 100) * 10f
            PiiDetection(
                piiClass = PiiClass.FACE,
                label = "f$i",
                score = 0.5f + (i % 50) * 0.005f,
                rect = RectF(x, y, x + 8f, y + 8f),
            )
        }
        val merged = ImagePiiRegionScanner.mergeRegionDetections(oversized)
        assertTrue(merged.isNotEmpty())
        assertTrue(merged.size <= ImagePiiRegionScanner.MAX_DETECTIONS)
    }

    @Test
    fun qrVfrScript_andApngCommand_preserveExactTimestampsAndFrameCount() {
        val script = AnimatedQrGenerator.buildExactPtsFilterScript(listOf(31, 69, 128))
        assertEquals("settb=1/1000,setpts='if(eq(N,0),0,if(eq(N,1),31,if(eq(N,2),100,228)))'", script)

        val tmp = kotlin.io.path.createTempDirectory("vf_qr_cmd_").toFile()
        try {
            val bmp = allocateBitmapReflectively()
            val frames = listOf(QrFrame(bmp, 31), QrFrame(bmp, 69), QrFrame(bmp, 128))
            val cmd = AnimatedQrGenerator.buildApngFfmpegCommand(frames, tmp, File(tmp, "out.png"))
            assertTrue(cmd.contains("-framerate 1000"))
            assertTrue(cmd.contains("-filter_script:v"))
            assertFalse(cmd.contains("-f concat"))

            val cfr = listOf(QrFrame(bmp, 60), QrFrame(bmp, 60))
            val cfrCmd = AnimatedQrGenerator.buildApngFfmpegCommand(cfr, tmp, File(tmp, "cfr.png"))
            assertTrue(cfrCmd.contains("-framerate 1000/60"))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun animationCycleCheck_rejectsIncompleteDualTrackLcm() {
        val bmp = allocateBitmapReflectively()
        val oversized = QrDesign(
            imageSource = ImageSourceStyle(
                source = ImageSource.Animated(List(21) { bmp }, List(21) { 100 }),
            ),
            logo = LogoStyle(
                source = ImageSource.Animated(List(23) { bmp }, List(23) { 100 }),
            ),
        )
        assertFalse(AnimatedQrGenerator.isAnimationCycleFullyCovered(oversized))

        val aligned = oversized.copy(
            imageSource = ImageSourceStyle(
                source = ImageSource.Animated(List(4) { bmp }, List(4) { 100 }),
            ),
            logo = LogoStyle(
                source = ImageSource.Animated(List(2) { bmp }, List(2) { 100 }),
            ),
        )
        assertTrue(AnimatedQrGenerator.isAnimationCycleFullyCovered(aligned))
    }
}
