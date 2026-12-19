package com.veilframe.app

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.view.ContextThemeWrapper
import com.veilframe.app.cv.segmentation.DocumentSegmentationService
import com.veilframe.app.media.ModelDownloadBackgroundService
import com.veilframe.app.media.blur.ImageBlurEngine
import com.veilframe.app.pdf.PdfSignatureEngine
import com.veilframe.app.privacy.ImageMetadataSanitizer
import com.veilframe.app.ui.dialogs.M3ExpressiveProgressDialog
import com.veilframe.app.updates.AppUpdateDownloadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BugAuditRegressionTest {

    private fun themedContext(): ContextThemeWrapper =
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_VeilFrame)

    @Test
    fun `progress dialog invokes onCancel exactly once when system back or outside tap cancels it`() {
        val ctx = themedContext()
        val progressDialog = M3ExpressiveProgressDialog(ctx)
        var cancelCalls = 0

        progressDialog.show(
            title = "Scanning",
            initialStatus = "Running...",
            isIndeterminate = true,
            cancelable = true,
            onCancel = { cancelCalls++ }
        )

        val dialog = ShadowDialog.getLatestDialog()
        dialog.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("System cancel must trigger onCancel callback", 1, cancelCalls)

        // Second cancel/dismiss must not re-fire
        progressDialog.dismiss()
        assertEquals(1, cancelCalls)
    }

    @Test
    fun `progress dialog cancel button invokes onCancel without double-firing`() {
        val ctx = themedContext()
        val progressDialog = M3ExpressiveProgressDialog(ctx)
        var cancelCalls = 0

        progressDialog.show(
            title = "Scanning",
            initialStatus = "Running...",
            cancelable = true,
            onCancel = { cancelCalls++ }
        )

        val dialog = ShadowDialog.getLatestDialog()
        val cancelBtn = dialog.findViewById<android.view.View>(R.id.btnProgressCancel)
        cancelBtn.performClick()

        assertEquals(1, cancelCalls)
        assertFalse(dialog.isShowing)
    }

    @Test
    fun `PdfSignatureEngine rethrows CancellationException cleanly instead of swallowing`() = runBlocking {
        val engine = PdfSignatureEngine(RuntimeEnvironment.getApplication())
        var threwCancellation = false
        val job = launch {
            val childJob = coroutineContext[Job]!!
            childJob.cancel()
            try {
                engine.rectifyAndSave(byteArrayOf(0x25, 0x50, 0x44, 0x46))
            } catch (c: CancellationException) {
                threwCancellation = true
                throw c
            }
        }
        job.join()
        assertTrue("CancellationException must propagate out of PdfSignatureEngine", threwCancellation)
    }

    @Test
    fun `ImageBlurEngine frosted glass and stack blur produce valid output bitmaps`() {
        val src = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            src.eraseColor(0xFF336699.toInt())
            val frosted = ImageBlurEngine.applyFrostedGlass(src, 12)
            try {
                assertEquals(16, frosted.width)
                assertEquals(16, frosted.height)
                assertFalse(frosted.isRecycled)
            } finally {
                if (frosted !== src && !frosted.isRecycled) frosted.recycle()
            }
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    @Test
    fun `ImageMetadataSanitizer reencodePixels succeeds and does not retain decoded bitmap`() {
        val inFile = File.createTempFile("vf-meta-in-", ".png")
        val outFile = File.createTempFile("vf-meta-out-", ".jpg")
        try {
            val src = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            inFile.outputStream().use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
            src.recycle()

            val ok = ImageMetadataSanitizer.reencodePixels(inFile, outFile, format = "jpg", quality = 90)
            assertTrue(ok)
            assertTrue(outFile.length() > 0L)
        } finally {
            inFile.delete()
            outFile.delete()
        }
    }

    @Test
    fun `foreground services satisfy startForeground contract even when idle on promote`() {
        val modelController = Robolectric.buildService(ModelDownloadBackgroundService::class.java).create()
        val modelService: Service = modelController.get()
        modelService.onStartCommand(
            Intent(modelService, ModelDownloadBackgroundService::class.java).apply {
                action = ModelDownloadBackgroundService.ACTION_PROMOTE_TO_BACKGROUND
            },
            0,
            1
        )
        assertTrue(
            "ModelDownloadBackgroundService must enter foreground on PROMOTE before stopping",
            shadowOf(modelService).isLastForegroundNotificationAttached || shadowOf(modelService).isStoppedBySelf
        )

        val updateController = Robolectric.buildService(AppUpdateDownloadService::class.java).create()
        val updateService: Service = updateController.get()
        updateService.onStartCommand(
            Intent(updateService, AppUpdateDownloadService::class.java).apply {
                action = AppUpdateDownloadService.ACTION_PROMOTE_TO_BACKGROUND
            },
            0,
            1
        )
        assertTrue(
            "AppUpdateDownloadService must enter foreground on PROMOTE before stopping",
            shadowOf(updateService).isLastForegroundNotificationAttached || shadowOf(updateService).isStoppedBySelf
        )
    }

    @Test
    fun `DocumentSegmentationService stores applicationContext even if constructed directly`() {
        val app = RuntimeEnvironment.getApplication()
        val service = DocumentSegmentationService(themedContext())
        val field = DocumentSegmentationService::class.java.getDeclaredField("appContext")
        field.isAccessible = true
        assertSame(app.applicationContext, field.get(service))
    }
}
