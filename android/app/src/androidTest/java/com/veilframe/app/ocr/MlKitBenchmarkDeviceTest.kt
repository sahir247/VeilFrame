package com.veilframe.app.ocr

import android.content.Context
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Stage 6 physical-device benchmark executing bundled Google ML Kit Text Recognition
 * on real `val_v2` document images pushed to `/data/local/tmp/ocria_mlkit_bench` (or app files dir).
 *
 * Measures real on-device latency, line boxes, decoded text, peak PSS (`Debug.MemoryInfo`),
 * and battery charge-counter delta (`BatteryManager`), writing `mlkit_bench_results.json`.
 * Does NOT remove or alter ML Kit production usage.
 */
@RunWith(AndroidJUnit4::class)
class MlKitBenchmarkDeviceTest {
    @Test
    fun benchmarkMlKitOnPushedValV2Corpus() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val benchDir = File(ctx.getExternalFilesDir(null), "ocria_mlkit_bench")
        val manifestFile = File(benchDir, "bench_manifest.json")
        if (!manifestFile.isFile) {
            // Do not fail CI when optional external benchmark images are not pushed
            return
        }

        val manifest = JSONArray(manifestFile.readText(Charsets.UTF_8))
        val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val devanagari = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        val chinese = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        val japanese = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())

        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val chargeBefore = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val memInfo = Debug.MemoryInfo()
        val results = JSONArray()
        var peakPssKib = 0L

        try {
            for (i in 0 until manifest.length()) {
                val entry = manifest.getJSONObject(i)
                val docId = entry.getString("doc_id")
                val lang = entry.getString("lang")
                val imgFile = File(benchDir, entry.getString("image_rel"))
                if (!imgFile.isFile) continue
                val bmp = BitmapFactory.decodeFile(imgFile.absolutePath) ?: continue
                val client = when (lang.lowercase()) {
                    "hi" -> devanagari
                    "zh" -> chinese
                    "ja" -> japanese
                    "ko" -> korean
                    // All other scripts (incl. bn, as, gu, pa, or, ta, te, kn, ml, th, ar, he) lack dedicated ML Kit model
                    else -> latin
                }
                val usedClient = when (lang.lowercase()) {
                    "hi" -> "mlkit_devanagari"
                    "zh" -> "mlkit_chinese"
                    "ja" -> "mlkit_japanese"
                    "ko" -> "mlkit_korean"
                    else -> "mlkit_latin_fallback"
                }

                val t0 = SystemClock.elapsedRealtime()
                val visionText = Tasks.await(client.process(InputImage.fromBitmap(bmp, 0)))
                val elapsedMs = SystemClock.elapsedRealtime() - t0
                bmp.recycle()

                Debug.getMemoryInfo(memInfo)
                val pssKib = memInfo.totalPss.toLong()
                if (pssKib > peakPssKib) peakPssKib = pssKib

                val boxes = JSONArray()
                val linesText = StringBuilder()
                for (block in visionText.textBlocks) {
                    for (line in block.lines) {
                        if (linesText.isNotEmpty()) linesText.append('\n')
                        linesText.append(line.text)
                        val r = line.boundingBox
                        if (r != null) {
                            boxes.put(JSONArray(listOf(r.left, r.top, r.right, r.bottom)))
                        }
                    }
                }
                results.put(
                    JSONObject()
                        .put("doc_id", docId)
                        .put("lang", lang)
                        .put("engine_name", usedClient)
                        .put("text", linesText.toString())
                        .put("boxes", boxes)
                        .put("latency_ms", elapsedMs)
                        .put("pss_kib", pssKib)
                        .put("unsupported_script_warning", lang.lowercase() !in MlKitComparisonPolicy.MLKIT_DEDICATED_SCRIPTS)
                )
            }
        } finally {
            latin.close()
            devanagari.close()
            chinese.close()
            japanese.close()
            korean.close()
        }

        val chargeAfter = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val outObj = JSONObject()
            .put("device_model", android.os.Build.MODEL)
            .put("sdk_int", android.os.Build.VERSION.SDK_INT)
            .put("docs_evaluated", results.length())
            .put("peak_pss_kib", peakPssKib)
            .put("charge_counter_before_uah", chargeBefore)
            .put("charge_counter_after_uah", chargeAfter)
            .put("charge_delta_uah", chargeBefore - chargeAfter)
            .put("results", results)
        val outFile = File(benchDir, "mlkit_bench_results.json")
        outFile.writeText(outObj.toString(2), Charsets.UTF_8)
        assertTrue("Expected at least 1 ML Kit benchmark result", results.length() > 0)
    }
}
