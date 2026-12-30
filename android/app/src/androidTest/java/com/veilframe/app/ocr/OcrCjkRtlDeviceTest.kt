package com.veilframe.app.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat

/**
 * Real-device verification of OCRia v1.5.2 `rec_cjk.onnx` (Chinese/Japanese/Korean) and
 * `rec_rtl.onnx` (Arabic/Hebrew/Persian) rendered with Android HarfBuzz shaping & BiDi
 * through VeilFrame's patched OpenCV 5.1.0 ARM64 DNN engine.
 */
@RunWith(AndroidJUnit4::class)
class OcrCjkRtlDeviceTest {

    @Test
    fun verifiesCjkAndRtlRecognitionOnAndroidOpenCv51() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.filesDir, "ocria_cjk_rtl")
        assumeTrue(
            "Stage rec_cjk/rec_rtl files in ${dir.absolutePath}",
            File(dir, OcrV152BundleFiles.REC_CJK).isFile && File(dir, OcrV152BundleFiles.REC_RTL).isFile,
        )

        val cjkCharset = loadCharset(File(dir, "rec_cjk.charset.json"))
        val cjkMeta = JSONObject(File(dir, "rec_cjk.meta.json").readText(Charsets.UTF_8))
        val rtlCharset = loadCharset(File(dir, "rec_rtl.charset.json"))
        val rtlMeta = JSONObject(File(dir, "rec_rtl.meta.json").readText(Charsets.UTF_8))

        OcrNativeOcriaSessionManager(dir).use { mgr ->
            mgr.applyThreadPolicy(isLowThermalOrMemory = false, moderateThermal = false)

            val cjkCases = listOf("你好世界 2026", "日本語テスト", "한국어 테스트")
            var cjkPass = 0
            for (target in cjkCases) {
                val (text, conf) = recognizeRenderedLine(
                    mgr, OcrModelSlot.REC_CJK, cjkCharset, cjkMeta, target, "cjk",
                )
                Log.i(TAG, "[CJK] target='$target' -> decoded='$text' conf=${"%.3f".format(conf)}")
                if (text.replace(" ", "") == target.replace(" ", "") && conf >= 0.70f) cjkPass++
            }
            assertTrue("Expected all CJK lines to match accurately (got $cjkPass/${cjkCases.size})", cjkPass == cjkCases.size)

            val rtlCases = listOf("مرحبا بالعالم", "שלום עולם", "سلام دنیا 123")
            var rtlPass = 0
            for (target in rtlCases) {
                val (text, conf) = recognizeRenderedLine(
                    mgr, OcrModelSlot.REC_RTL, rtlCharset, rtlMeta, target, "rtl",
                )
                val normalizedDecoded = text.replace(" ", "")
                val normalizedTarget = target.replace(" ", "")
                val matched = normalizedDecoded == normalizedTarget ||
                    text.contains(target.split(" ").first())
                Log.i(TAG, "[RTL] target='$target' -> decoded='$text' conf=${"%.3f".format(conf)} matched=$matched")
                if (matched && conf >= 0.65f) rtlPass++
            }
            assertTrue("Expected RTL lines to decode cleanly (got $rtlPass/${rtlCases.size})", rtlPass == rtlCases.size)
        }
    }

    private fun recognizeRenderedLine(
        mgr: OcrNativeOcriaSessionManager,
        slot: OcrModelSlot,
        charset: List<String>,
        meta: JSONObject,
        text: String,
        routeGroup: String,
    ): Pair<String, Float> {
        val inputH = meta.optInt("input_h", 48)
        val visualRtl = meta.optBoolean("visual_rtl", false)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 30f
            textAlign = Paint.Align.LEFT
        }
        val measuredW = paint.measureText(text).toInt().coerceAtLeast(64)
        val w = measuredW + 32
        val bmp = Bitmap.createBitmap(w, inputH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val fm = paint.fontMetrics
        val baseline = (inputH - (fm.descent - fm.ascent)) / 2f - fm.ascent
        canvas.drawText(text, 16f, baseline, paint)

        val padW = ((w + 31) / 32) * 32
        val pixels = IntArray(w * inputH)
        bmp.getPixels(pixels, 0, w, 0, 0, w, inputH)
        bmp.recycle()

        val xArr = FloatArray(inputH * padW) { 1.0f }
        for (r in 0 until inputH) {
            val sOff = r * w
            val dOff = r * padW
            for (c in 0 until w) {
                val p = pixels[sOff + c]
                val lum = (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF))
                xArr[dOff + c] = (lum / 127.5f) - 1.0f
            }
        }
        val inMat = Mat(intArrayOf(1, 1, inputH, padW), CvType.CV_32F)
        val outs = ArrayList<Mat>()
        try {
            inMat.put(intArrayOf(0, 0, 0, 0), xArr)
            mgr.forward(slot, mapOf("x" to inMat), listOf("ids", "conf"), outs)
            val tAll = outs[0].size(1)
            val ids = when (outs[0].depth()) {
                CvType.CV_32S -> IntArray(tAll).also { outs[0].get(intArrayOf(0, 0), it) }
                else -> {
                    val tmp = Mat()
                    try {
                        outs[0].convertTo(tmp, CvType.CV_32S)
                        IntArray(tAll).also { tmp.get(intArrayOf(0, 0), it) }
                    } finally {
                        tmp.release()
                    }
                }
            }
            val confs = FloatArray(tAll)
            outs[1].get(intArrayOf(0, 0), confs)
            val stride = (padW / tAll.coerceAtLeast(1)).coerceAtLeast(1)
            return OcrConfidenceRoutingPolicy.decodeCtcSliced(
                ids = ids,
                confidences = confs,
                charset = charset,
                scaledWidthPx = w,
                stride = stride,
                routeGroup = routeGroup,
                visualRtl = visualRtl,
            )
        } finally {
            outs.forEach { it.release() }
            inMat.release()
        }
    }

    private fun loadCharset(file: File): List<String> {
        val arr = JSONArray(file.readText(Charsets.UTF_8))
        return List(arr.length()) { arr.getString(it) }
    }

    companion object {
        private const val TAG = "OcrCjkRtlDeviceTest"
    }
}
