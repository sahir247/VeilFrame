package com.veilframe.app.cv.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.cv.core.BitmapBridge
import com.veilframe.app.cv.core.CvRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class DocumentFiltersDeviceTest {

    private fun makeShadowedDocBitmap(w: Int = 640, h: Int = 480): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // Diagonal light-to-shadow paper background
        val bg = Paint().apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                Color.rgb(225, 223, 218), Color.rgb(142, 140, 136),
                Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
        // Colored banner & stamp (must retain chroma in CLEAN_SCAN / ENHANCED!)
        c.drawRect(36f, 36f, w - 36f, 98f, Paint().apply { color = Color.rgb(185, 52, 72) })
        c.drawText("VeilFrame Scan Test", 58f, 78f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f
            isFakeBoldText = true
        })
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(28, 28, 32)
            textSize = 24f
        }
        for (i in 0 until 7) {
            c.drawText("Line ${i + 1}: Shadowed paper normalization 12345", 42f, 150f + i * 44f, textPaint)
        }
        return bmp
    }

    private fun makeDarkScreenBitmap(w: Int = 640, h: Int = 480): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(18, 20, 24))
        // Bright neutral IDE/preview panel covering ~32% of the dark screen
        c.drawRect(220f, 60f, 440f, 420f, Paint().apply { color = Color.rgb(198, 202, 206) })
        c.drawText("DARK IDE SCREEN", 40f, 120f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(220, 224, 230)
            textSize = 22f
        })
        return bmp
    }

    private fun maxChannelDelta(a: Bitmap, b: Bitmap): Int {
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        var maxD = 0
        for (i in pa.indices) {
            maxD = maxOf(
                maxD,
                abs(((pa[i] ushr 16) and 0xFF) - ((pb[i] ushr 16) and 0xFF)),
                abs(((pa[i] ushr 8) and 0xFF) - ((pb[i] ushr 8) and 0xFF)),
                abs((pa[i] and 0xFF) - (pb[i] and 0xFF)),
            )
        }
        return maxD
    }

    @Test
    fun allModesWorkPreservingDarkScreensAndBannerChroma() {
        assertTrue("Native OpenCV must be available", CvRuntime.isNativeAvailable)
        val doc = makeShadowedDocBitmap()
        val dark = makeDarkScreenBitmap()
        try {
            val modes = listOf(
                DocumentScanner.DocumentMode.ORIGINAL,
                DocumentScanner.DocumentMode.ENHANCED,
                DocumentScanner.DocumentMode.CLEAN_SCAN,
                DocumentScanner.DocumentMode.SHARP_TEXT,
                DocumentScanner.DocumentMode.INK_SAVING,
                DocumentScanner.DocumentMode.GRAYSCALE,
                DocumentScanner.DocumentMode.BLACK_AND_WHITE,
                DocumentScanner.DocumentMode.RECEIPT,
                DocumentScanner.DocumentMode.ID_DOCUMENT,
                DocumentScanner.DocumentMode.WHITEBOARD,
            )
            for (mode in modes) {
                val srcMat = BitmapBridge.toMat(doc)
                val outMat = DocumentScanner.process(srcMat, mode)
                srcMat.release()
                val outBmp = BitmapBridge.toBitmap(outMat)
                outMat.release()
                try {
                    assertEquals(doc.width, outBmp.width)
                    assertEquals(doc.height, outBmp.height)
                    if (mode == DocumentScanner.DocumentMode.ORIGINAL) {
                        assertEquals(0, maxChannelDelta(doc, outBmp))
                    }
                    if (mode == DocumentScanner.DocumentMode.CLEAN_SCAN) {
                        // Colored banner pixel (right side away from text) must stay distinctly red (R - G > 70).
                        val bannerPx = outBmp.getPixel(580, 65)
                        val redGap = ((bannerPx ushr 16) and 0xFF) - ((bannerPx ushr 8) and 0xFF)
                        assertTrue("CLEAN_SCAN must preserve red banner chroma, got R-G=$redGap", redGap > 70)
                        // Bottom-right shadowed paper pixel must brighten cleanly (>= 225)
                        val brPx = outBmp.getPixel(doc.width - 20, doc.height - 20)
                        val brLuma = (((brPx ushr 16) and 0xFF) + ((brPx ushr 8) and 0xFF) + (brPx and 0xFF)) / 3
                        assertTrue("CLEAN_SCAN must flatten shadowed paper to bright white, got $brLuma", brLuma >= 225)
                    }
                } finally {
                    outBmp.recycle()
                }
            }

            // Dark screen must NOT be blown out by ENHANCED, CLEAN_SCAN, RECEIPT, or WHITEBOARD!
            for (mode in listOf(
                DocumentScanner.DocumentMode.ENHANCED,
                DocumentScanner.DocumentMode.CLEAN_SCAN,
                DocumentScanner.DocumentMode.RECEIPT,
                DocumentScanner.DocumentMode.WHITEBOARD,
            )) {
                val srcMat = BitmapBridge.toMat(dark)
                val outMat = DocumentScanner.process(srcMat, mode)
                srcMat.release()
                val outBmp = BitmapBridge.toBitmap(outMat)
                outMat.release()
                try {
                    assertEquals("Dark screen must remain untouched under $mode", 0, maxChannelDelta(dark, outBmp))
                } finally {
                    outBmp.recycle()
                }
            }
        } finally {
            doc.recycle()
            dark.recycle()
        }
    }

    @Test
    fun renderOptionalRealSampleFilterOutputs() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.getExternalFilesDir(null), "vf_filter_bench")
        val inputs = listOf("img01_wood", "img02_mag", "img03_lowc", "img01_crop", "laptop_scr")
            .mapNotNull { name -> File(dir, "$name.jpg").takeIf { it.isFile }?.let { name to it } }
        assumeTrue("Optional filter bench fixtures not pushed", inputs.isNotEmpty())

        val outDir = File(dir, "out").apply { mkdirs() }
        val modes = listOf(
            "orig" to DocumentScanner.DocumentMode.ORIGINAL,
            "enhanced" to DocumentScanner.DocumentMode.ENHANCED,
            "crisp" to DocumentScanner.DocumentMode.CLEAN_SCAN,
            "sharp" to DocumentScanner.DocumentMode.SHARP_TEXT,
            "ink" to DocumentScanner.DocumentMode.INK_SAVING,
            "gray" to DocumentScanner.DocumentMode.GRAYSCALE,
            "bw" to DocumentScanner.DocumentMode.BLACK_AND_WHITE,
            "receipt" to DocumentScanner.DocumentMode.RECEIPT,
            "iddoc" to DocumentScanner.DocumentMode.ID_DOCUMENT,
            "whiteboard" to DocumentScanner.DocumentMode.WHITEBOARD,
        )
        for ((name, file) in inputs) {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)!!
            try {
                for ((tag, mode) in modes) {
                    val t0 = SystemClock.elapsedRealtime()
                    val srcMat = BitmapBridge.toMat(bmp)
                    val outMat = DocumentScanner.process(srcMat, mode)
                    srcMat.release()
                    val outBmp = BitmapBridge.toBitmap(outMat)
                    outMat.release()
                    val ms = SystemClock.elapsedRealtime() - t0
                    FileOutputStream(File(outDir, "${name}_${tag}.png")).use { fos ->
                        outBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                    outBmp.recycle()
                    Log.i("DocFilterDeviceTest", "$name $tag ${bmp.width}x${bmp.height} -> ${ms}ms")
                }
            } finally {
                bmp.recycle()
            }
        }
    }

    @Test
    fun renderCropLoupeSnapshotOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.getExternalFilesDir(null), "vf_filter_bench").apply { mkdirs() }
        val doc = makeShadowedDocBitmap(720, 960)
        val outBmp = Bitmap.createBitmap(720, 960, Bitmap.Config.ARGB_8888)
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val view = com.veilframe.app.ui.views.InteractiveDocumentCropView(ctx)
                view.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(960, android.view.View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 720, 960)
                view.setSource(
                    doc,
                    listOf(
                        android.graphics.PointF(100f, 120f),
                        android.graphics.PointF(620f, 110f),
                        android.graphics.PointF(630f, 840f),
                        android.graphics.PointF(90f, 830f),
                    ),
                )
                // Simulate touching bottom-right corner so the 3x zoom loupe renders directly above it
                val down = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 630f, 840f, 0)
                view.dispatchTouchEvent(down)
                down.recycle()
                view.draw(Canvas(outBmp))
            }
            FileOutputStream(File(dir, "crop_loupe_preview.png")).use { fos ->
                outBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        } finally {
            outBmp.recycle()
            doc.recycle()
        }
    }
}
