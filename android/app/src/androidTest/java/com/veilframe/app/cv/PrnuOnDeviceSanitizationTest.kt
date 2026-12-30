package com.veilframe.app.cv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.prnu.PrnuSanitizerEngine
import com.veilframe.app.cv.prnu.ncnn.VeilNetNanoNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.Utils
import org.opencv.core.Mat
import java.io.File
import java.io.FileOutputStream
import java.util.Random

@RunWith(AndroidJUnit4::class)
class PrnuOnDeviceSanitizationTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun checkedPurify(
        context: Context,
        src: Bitmap,
        useGpu: Boolean,
        coreSize: Int = VeilNetNanoNative.DEFAULT_CORE_SIZE,
        halo: Int = VeilNetNanoNative.DEFAULT_HALO,
    ): Bitmap {
        val result = VeilNetNanoNative.purifyResult(context, src, useGpu, coreSize, halo)
        if (!result.isSuccess) result.bitmap.recycle()
        assertTrue("VeilNet inference failed: ${result.errorMessage}", result.isSuccess)
        return result.bitmap
    }

    private fun requestedGpuBackend() =
        if (VeilNetNanoNative.nativeIsVulkanEnabled()) "Vulkan" else "CPU_fallback"

    @After
    fun releaseModel() = VeilNetNanoNative.release()

    @Before
    fun setup() {
        CvRuntime.initialize()
    }

    @Test
    fun testVeilNetNativeLoadAndPurifyOnDevice() {
        val loaded = VeilNetNanoNative.ensureInitialized(context, useGpu = false)
        assertTrue("VeilNet-Nano model must load successfully from APK assets", loaded)
        assertTrue("nativeIsLoaded must report true", VeilNetNanoNative.nativeIsLoaded())

        // Create a 512x512 test bitmap with realistic color gradients and noise
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        for (i in 0 until 512 step 8) {
            paint.color = Color.rgb((i / 2) % 256, (255 - i / 2) % 256, 128)
            canvas.drawRect(0f, i.toFloat(), 512f, (i + 8).toFloat(), paint)
        }

        val tPurify0 = System.nanoTime()
        val purified = checkedPurify(
            context = context,
            src = bmp,
            useGpu = false,
            coreSize = VeilNetNanoNative.DEFAULT_CORE_SIZE,
            halo = VeilNetNanoNative.DEFAULT_HALO
        )
        val purify512Ms = (System.nanoTime() - tPurify0) / 1_000_000.0
        android.util.Log.i("PrnuTest", "VeilNet 512x512 CPU inference latency: %.1f ms".format(purify512Ms))

        assertNotNull("Purified bitmap must not be null", purified)
        assertEquals(bmp.width, purified.width)
        assertEquals(bmp.height, purified.height)

        // Tile-seam regression: 503x517 split at coreSize=480 must match single-tile coreSize=517 exactly.
        val oddBmp = Bitmap.createBitmap(517, 503, Bitmap.Config.ARGB_8888)
        val rng = Random(7L)
        val oddPx = IntArray(517 * 503) {
            Color.rgb(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256))
        }
        oddBmp.setPixels(oddPx, 0, 517, 0, 0, 517, 503)
        // Real CPH2767 ARM64 NCNN FP16 sweep: halo=25 gave maxDelta=5 (gt1=14), halo=26 gave 3 (gt1=17),
        // halo=28 gave 1 (gt1=0), halo=32 gave 1 (gt1=0, diffPx=67/260051).
        val tiled = checkedPurify(
            context = context,
            src = oddBmp,
            useGpu = false,
            coreSize = 480, // Must split both axes even if the production default is larger.
            halo = VeilNetNanoNative.DEFAULT_HALO
        )
        val single = checkedPurify(
            context = context,
            src = oddBmp,
            useGpu = false,
            coreSize = 517,
            halo = VeilNetNanoNative.DEFAULT_HALO
        )
        val sPx = IntArray(517 * 503)
        val tPx = IntArray(517 * 503)
        tiled.getPixels(tPx, 0, 517, 0, 0, 517, 503)
        single.getPixels(sPx, 0, 517, 0, 0, 517, 503)
        var maxDelta = 0
        var mx = -1
        var my = -1
        var diffCount = 0
        var gt1Count = 0
        for (i in tPx.indices) {
            val d = maxOf(
                kotlin.math.abs(Color.red(tPx[i]) - Color.red(sPx[i])),
                kotlin.math.abs(Color.green(tPx[i]) - Color.green(sPx[i])),
                kotlin.math.abs(Color.blue(tPx[i]) - Color.blue(sPx[i]))
            )
            if (d > 0) diffCount++
            if (d > 1) gt1Count++
            if (d > maxDelta) {
                maxDelta = d
                mx = i % 517
                my = i / 517
            }
        }
        android.util.Log.i(
            "PrnuTest",
            "Tile-seam 517x503 halo=${VeilNetNanoNative.DEFAULT_HALO}: maxDelta=$maxDelta at ($mx,$my), diffPx=$diffCount/${tPx.size}, gt1Px=$gt1Count"
        )
        tiled.recycle()
        single.recycle()
        bmp.recycle()
        purified.recycle()
        oddBmp.recycle()
        assertTrue("Tiled halo=${VeilNetNanoNative.DEFAULT_HALO} maxDelta must be <= 1 (FP16 rounding), got $maxDelta", maxDelta <= 1)
        assertEquals("Tiled halo=${VeilNetNanoNative.DEFAULT_HALO} must have zero pixels with delta > 1", 0, gt1Count)

        VeilNetNanoNative.release()
    }

    @Test
    fun testPrnuSanitizerPipelineOnDevice() {
        val testDir = File(context.cacheDir, "prnu_device_test").apply { mkdirs() }
        val inputFile = File(testDir, "test_input.jpg")
        val outputFile = File(testDir, "test_output.jpg")

        // Create a synthetic camera capture with fine noise
        val bmp = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
        val rng = Random(42)
        val pixels = IntArray(1024 * 1024)
        for (y in 0 until 1024) {
            for (x in 0 until 1024) {
                val base = (y * 255 / 1024)
                val noise = rng.nextInt(15) - 7
                val c = (base + noise).coerceIn(0, 255)
                pixels[y * 1024 + x] = Color.rgb(c, c, c)
            }
        }
        bmp.setPixels(pixels, 0, 1024, 0, 0, 1024, 1024)
        FileOutputStream(inputFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 95, fos)
        }

        val milestones = mutableListOf<String>()
        val tPipe0 = System.nanoTime()
        val result = PrnuSanitizerEngine.sanitizeImageFileDetailed(
            context = context,
            inputFile = inputFile,
            outputFile = outputFile,
            mode = PrnuSanitizerEngine.DefenseMode.STEALTH_HYBRID,
            onMilestone = { milestones.add(it) }
        )
        val pipe1024Ms = (System.nanoTime() - tPipe0) / 1_000_000.0
        android.util.Log.i("PrnuTest", "Full STEALTH_HYBRID 1024x1024 latency: %.1f ms".format(pipe1024Ms))

        assertTrue("Sanitization on physical device must succeed", result.isSuccess)
        assertTrue("Output file must exist and have non-zero length", outputFile.exists() && outputFile.length() > 0)
        assertTrue("Must complete Stage 1 VeilNet", result.neuralStageExecuted)
        assertTrue("Must complete Stage 2 Coarse Remap", milestones.any { it.contains("Stage 2") })
        assertTrue("Must complete Stage 3 Clean IJG", milestones.any { it.contains("Stage 3") })

        // The current metric is a single-image residual diagnostic, not an independent
        // camera PRNU reference. It must never claim that sensor fingerprint removal is verified.
        val origMat = Mat()
        val sanMat = Mat()
        val origBmp = android.graphics.BitmapFactory.decodeFile(inputFile.absolutePath)
        val sanBmp = android.graphics.BitmapFactory.decodeFile(outputFile.absolutePath)
        Utils.bitmapToMat(origBmp, origMat)
        Utils.bitmapToMat(sanBmp, sanMat)

        val audit = PrnuSanitizerEngine.auditSanitization(origMat, sanMat, maxDimension = 512)
        android.util.Log.i(
            "PrnuTest",
            "Residual diagnostic only — baseline sPCE: ${audit.baselineSpce}, post sPCE: ${audit.postSpce}, max strip: ${audit.post6StripMaxSpce}, heuristic passed: ${audit.residualHeuristicPassed}"
        )
        assertTrue("Residual diagnostic values must remain finite", audit.baselineSpce.isFinite())
        assertTrue("Post residual diagnostic must remain finite", audit.postSpce.isFinite())
        assertFalse("Single-image residual correlation cannot certify camera PRNU removal", audit.verifiedSecure)
        assertFalse("No independent camera fingerprint reference was supplied", audit.isConclusive)

        origMat.release()
        sanMat.release()
        bmp.recycle()
        origBmp.recycle()
        sanBmp.recycle()
        testDir.deleteRecursively()
    }

    @Test
    fun testPrnuSanitizerOnRealCameraPhoto() {
        val photoCandidates = listOf(
            File("/data/local/tmp/test_portrait.jpg"),
            File("/data/local/tmp/veilframe_validation/real_inputs_20/06_720p_real_portrait.jpg"),
            File("/data/local/tmp/veilframe_validation/real_inputs_20/10_1080p_real_human.jpg"),
            File("/sdcard/Download/wallpaperflare.com_wallpaper.jpg")
        )
        val realPhoto = photoCandidates.firstOrNull { it.exists() && it.length() > 0L }
        if (realPhoto == null) {
            android.util.Log.w("PrnuTest", "No real camera photo found on device; skipping real photo PRNU test")
            return
        }

        val testDir = File(context.cacheDir, "prnu_real_photo_test").apply { mkdirs() }
        val outputFile = File(testDir, "sanitized_real_photo.jpg")
        try {
            val milestones = mutableListOf<String>()
            val result = PrnuSanitizerEngine.sanitizeImageFileDetailed(
                context = context,
                inputFile = realPhoto,
                outputFile = outputFile,
                mode = PrnuSanitizerEngine.DefenseMode.STEALTH_HYBRID,
                onMilestone = { milestones.add(it) }
            )

            assertTrue("Sanitization on physical real photo must succeed", result.isSuccess)
            assertTrue("Sanitized output must exist and be non-empty", outputFile.exists() && outputFile.length() > 0L)
            assertTrue("Must complete Stage 1 VeilNet", result.neuralStageExecuted)
            assertTrue("Must complete Stage 2 Coarse Remap", milestones.any { it.contains("Stage 2") })
            assertTrue("Must complete Stage 3 Clean IJG", milestones.any { it.contains("Stage 3") })

            val origMat = Mat()
            val sanMat = Mat()
            val origBmp = android.graphics.BitmapFactory.decodeFile(realPhoto.absolutePath)
            val sanBmp = android.graphics.BitmapFactory.decodeFile(outputFile.absolutePath)
            Utils.bitmapToMat(origBmp, origMat)
            Utils.bitmapToMat(sanBmp, sanMat)

            val audit = PrnuSanitizerEngine.auditSanitization(origMat, sanMat, maxDimension = 512)
            android.util.Log.i(
                "PrnuTest",
                "Real photo PRNU audit (${realPhoto.name}) — baseline sPCE: ${audit.baselineSpce}, post sPCE: ${audit.postSpce}, max strip: ${audit.post6StripMaxSpce}"
            )
            assertTrue("Baseline sPCE must be finite", audit.baselineSpce.isFinite())
            assertTrue("Post sPCE must be finite", audit.postSpce.isFinite())
            assertFalse("Single-image residual correlation cannot certify camera PRNU removal", audit.verifiedSecure)
            assertFalse("No independent camera fingerprint reference was supplied", audit.isConclusive)

            origMat.release()
            sanMat.release()
            origBmp.recycle()
            sanBmp.recycle()
        } finally {
            testDir.deleteRecursively()
        }
    }

    @Test
    fun testVulkanParityAnd12MpLatencyOnDevice() {
        val rng = Random(123L)
        // 1. 512x512 CPU vs Vulkan parity & latency
        val bmp512 = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        bmp512.setPixels(IntArray(512 * 512) { Color.rgb(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256)) }, 0, 512, 0, 0, 512, 512)

        VeilNetNanoNative.release()
        assertTrue("CPU init must succeed", VeilNetNanoNative.ensureInitialized(context, useGpu = false))
        val cpuWarm = checkedPurify(context, bmp512, useGpu = false) // warmup
        cpuWarm.recycle()
        val tCpu512 = System.nanoTime()
        val cpuOut = checkedPurify(context, bmp512, useGpu = false)
        val cpu512Ms = (System.nanoTime() - tCpu512) / 1_000_000.0

        VeilNetNanoNative.release()
        assertTrue("Vulkan init (or fallback) must succeed", VeilNetNanoNative.ensureInitialized(context, useGpu = true))
        val gpuWarm = checkedPurify(context, bmp512, useGpu = true) // warmup (includes shader compile)
        gpuWarm.recycle()
        val tGpu512 = System.nanoTime()
        val gpuOut = checkedPurify(context, bmp512, useGpu = true)
        val gpu512Ms = (System.nanoTime() - tGpu512) / 1_000_000.0

        val cPx = IntArray(512 * 512)
        val gPx = IntArray(512 * 512)
        cpuOut.getPixels(cPx, 0, 512, 0, 0, 512, 512)
        gpuOut.getPixels(gPx, 0, 512, 0, 0, 512, 512)
        var maxD = 0
        var gt1 = 0
        var sumD = 0L
        for (i in cPx.indices) {
            val dr = kotlin.math.abs(Color.red(cPx[i]) - Color.red(gPx[i]))
            val dg = kotlin.math.abs(Color.green(cPx[i]) - Color.green(gPx[i]))
            val db = kotlin.math.abs(Color.blue(cPx[i]) - Color.blue(gPx[i]))
            val d = maxOf(dr, dg, db)
            sumD += dr + dg + db
            if (d > maxD) maxD = d
            if (d > 1) gt1++
        }
        val meanD = sumD.toDouble() / (cPx.size * 3.0)
        android.util.Log.i(
            "PrnuBench",
            "512x512 halo=${VeilNetNanoNative.DEFAULT_HALO}: CPU=%.1f ms, ${requestedGpuBackend()}=%.1f ms, maxDelta=%d, meanDelta=%.4f, gt1Px=%d"
                .format(cpu512Ms, gpu512Ms, maxD, meanD, gt1)
        )
        cpuOut.recycle()
        gpuOut.recycle()
        bmp512.recycle()

        // 2. Native 12 MP (3072x4096) Stage-1 Vulkan + CPU latency + full STEALTH_HYBRID CPU
        val w12 = 3072
        val h12 = 4096
        val bmp12 = Bitmap.createBitmap(w12, h12, Bitmap.Config.ARGB_8888)
        val row = IntArray(w12)
        for (y in 0 until h12) {
            val base = (y * 255) / h12
            for (x in 0 until w12) {
                val c = (base + ((x * 7 + y * 13) % 15) - 7).coerceIn(0, 255)
                row[x] = Color.rgb(c, c, c)
            }
            bmp12.setPixels(row, 0, w12, 0, y, w12, 1)
        }

        val tGpu12 = System.nanoTime()
        val gpu12 = VeilNetNanoNative.purifyResult(context, bmp12, useGpu = true)
        val gpu12Ms = (System.nanoTime() - tGpu12) / 1_000_000.0
        assertTrue("12 MP inference after requesting Vulkan must succeed", gpu12.isSuccess)
        val gpuBackend = requestedGpuBackend()
        gpu12.bitmap.recycle()

        VeilNetNanoNative.release()
        assertTrue("CPU re-init must succeed", VeilNetNanoNative.ensureInitialized(context, useGpu = false))
        val tCpu12 = System.nanoTime()
        val cpu12 = VeilNetNanoNative.purifyResult(context, bmp12, useGpu = false)
        val cpu12Ms = (System.nanoTime() - tCpu12) / 1_000_000.0
        assertTrue("12 MP CPU purify must succeed", cpu12.isSuccess)
        cpu12.bitmap.recycle()

        // Full 3-stage pipeline end-to-end on real JPEG 12 MP input
        val dir = File(context.cacheDir, "prnu_12mp_bench").apply { mkdirs() }
        val in12 = File(dir, "in_12mp.jpg")
        val out12 = File(dir, "out_12mp.jpg")
        try {
            FileOutputStream(in12).use { bmp12.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bmp12.recycle()
            val tFull12 = System.nanoTime()
            val res12 = PrnuSanitizerEngine.sanitizeImageFileDetailed(
                context = context,
                inputFile = in12,
                outputFile = out12,
                mode = PrnuSanitizerEngine.DefenseMode.STEALTH_HYBRID
            )
            val full12Ms = (System.nanoTime() - tFull12) / 1_000_000.0
            assertTrue("12 MP full STEALTH_HYBRID must succeed: ${res12.errorMessage}", res12.isSuccess)
            assertTrue("12 MP neural pass must execute", res12.neuralStageExecuted)
            android.util.Log.i(
                "PrnuBench",
                "12MP (3072x4096): Stage1_${gpuBackend}=%.1f ms, Stage1_CPU=%.1f ms, Full_STEALTH_${requestedGpuBackend()}=%.1f ms, outBytes=%d, neural=%s"
                    .format(gpu12Ms, cpu12Ms, full12Ms, out12.length(), res12.neuralStageExecuted)
            )
        } finally {
            dir.deleteRecursively()
            VeilNetNanoNative.release()
        }
    }

    @Test
    fun testVulkan512ParityAnd12MpCoreSweep() {
        val rng = Random(123L)
        val bmp512 = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        bmp512.setPixels(IntArray(512 * 512) { Color.rgb(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256)) }, 0, 512, 0, 0, 512, 512)

        VeilNetNanoNative.release()
        assertTrue(VeilNetNanoNative.ensureInitialized(context, useGpu = false))
        checkedPurify(context, bmp512, useGpu = false).recycle()
        val tC = System.nanoTime()
        val cpuOut = checkedPurify(context, bmp512, useGpu = false)
        val cpuMs = (System.nanoTime() - tC) / 1_000_000.0

        VeilNetNanoNative.release()
        assertTrue(VeilNetNanoNative.ensureInitialized(context, useGpu = true))
        checkedPurify(context, bmp512, useGpu = true).recycle()
        val tG = System.nanoTime()
        val gpuOut = checkedPurify(context, bmp512, useGpu = true)
        val gpuMs = (System.nanoTime() - tG) / 1_000_000.0

        val cPx = IntArray(512 * 512)
        val gPx = IntArray(512 * 512)
        cpuOut.getPixels(cPx, 0, 512, 0, 0, 512, 512)
        gpuOut.getPixels(gPx, 0, 512, 0, 0, 512, 512)
        var maxD = 0; var diffPx = 0; var gt1 = 0; var sumD = 0L
        for (i in cPx.indices) {
            val dr = kotlin.math.abs(Color.red(cPx[i]) - Color.red(gPx[i]))
            val dg = kotlin.math.abs(Color.green(cPx[i]) - Color.green(gPx[i]))
            val db = kotlin.math.abs(Color.blue(cPx[i]) - Color.blue(gPx[i]))
            val d = maxOf(dr, dg, db)
            sumD += dr + dg + db
            if (d > 0) diffPx++
            if (d > 1) gt1++
            if (d > maxD) maxD = d
        }
        val parityLine = "512x512 halo=${VeilNetNanoNative.DEFAULT_HALO}: CPU=%.1fms ${requestedGpuBackend()}=%.1fms maxDelta=%d meanDelta=%.4f diffPx=%d/%d gt1Px=%d"
            .format(cpuMs, gpuMs, maxD, sumD.toDouble() / (cPx.size * 3.0), diffPx, cPx.size, gt1)
        cpuOut.recycle(); gpuOut.recycle(); bmp512.recycle()

        // Vulkan tile-seam check on 517x503 halo=32
        val odd = Bitmap.createBitmap(517, 503, Bitmap.Config.ARGB_8888)
        odd.setPixels(IntArray(517 * 503) { Color.rgb(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256)) }, 0, 517, 0, 0, 517, 503)
        val vt = checkedPurify(context, odd, useGpu = true, coreSize = 480, halo = VeilNetNanoNative.DEFAULT_HALO)
        val tiledBackend = requestedGpuBackend()
        val vs = checkedPurify(context, odd, useGpu = true, coreSize = 517, halo = VeilNetNanoNative.DEFAULT_HALO)
        val singleBackend = requestedGpuBackend()
        val vtPx = IntArray(517 * 503); val vsPx = IntArray(517 * 503)
        vt.getPixels(vtPx, 0, 517, 0, 0, 517, 503); vs.getPixels(vsPx, 0, 517, 0, 0, 517, 503)
        var vMax = 0; var vGt1 = 0; var vDiff = 0
        for (i in vtPx.indices) {
            val d = maxOf(
                kotlin.math.abs(Color.red(vtPx[i]) - Color.red(vsPx[i])),
                kotlin.math.abs(Color.green(vtPx[i]) - Color.green(vsPx[i])),
                kotlin.math.abs(Color.blue(vtPx[i]) - Color.blue(vsPx[i]))
            )
            if (d > 0) vDiff++
            if (d > 1) vGt1++
            if (d > vMax) vMax = d
        }
        val seamLine = "$tiledBackend/$singleBackend requested cores 480/517 on 517x503 halo=${VeilNetNanoNative.DEFAULT_HALO}: maxDelta=$vMax diffPx=$vDiff/${vtPx.size} gt1Px=$vGt1"
        vt.recycle(); vs.recycle(); odd.recycle()

        // Real-photo Vulkan vs CPU parity (test_portrait.jpg if present)
        val realPath = File("/data/local/tmp/test_portrait.jpg")
        var realParityLine = "real_photo=missing"
        if (realPath.exists()) {
            val realBmp = android.graphics.BitmapFactory.decodeFile(realPath.absolutePath)
            val rc = Bitmap.createScaledBitmap(realBmp, 1024, 1024, true)
            if (realBmp !== rc) realBmp.recycle()
            VeilNetNanoNative.release()
            assertTrue(VeilNetNanoNative.ensureInitialized(context, useGpu = false))
            val rCpu = checkedPurify(context, rc, useGpu = false, coreSize = 1024, halo = VeilNetNanoNative.DEFAULT_HALO)
            VeilNetNanoNative.release()
            assertTrue(VeilNetNanoNative.ensureInitialized(context, useGpu = true))
            val rGpu = checkedPurify(context, rc, useGpu = true, coreSize = 1024, halo = VeilNetNanoNative.DEFAULT_HALO)
            val pC = IntArray(1024 * 1024); val pG = IntArray(1024 * 1024)
            rCpu.getPixels(pC, 0, 1024, 0, 0, 1024, 1024); rGpu.getPixels(pG, 0, 1024, 0, 0, 1024, 1024)
            var rm = 0; var rgt1 = 0; var rsum = 0L
            for (i in pC.indices) {
                val dr = kotlin.math.abs(Color.red(pC[i]) - Color.red(pG[i]))
                val dg = kotlin.math.abs(Color.green(pC[i]) - Color.green(pG[i]))
                val db = kotlin.math.abs(Color.blue(pC[i]) - Color.blue(pG[i]))
                val d = maxOf(dr, dg, db)
                rsum += dr + dg + db
                if (d > rm) rm = d
                if (d > 1) rgt1++
            }
            realParityLine = "real1024 CPU vs ${requestedGpuBackend()} maxDelta=%d meanDelta=%.4f gt1Px=%d/%d".format(rm, rsum.toDouble() / (pC.size * 3.0), rgt1, pC.size)
            rCpu.recycle(); rGpu.recycle(); rc.recycle()
        }

        // Log requests separately from the effective core selected by the native backend.
        val w12 = 3072; val h12 = 4096
        val bmp12 = Bitmap.createBitmap(w12, h12, Bitmap.Config.ARGB_8888)
        val row = IntArray(w12)
        for (y in 0 until h12) {
            val base = (y * 255) / h12
            for (x in 0 until w12) { val c = (base + ((x * 7 + y * 13) % 15) - 7).coerceIn(0, 255); row[x] = Color.rgb(c, c, c) }
            bmp12.setPixels(row, 0, w12, 0, y, w12, 1)
        }
        val sweep = StringBuilder()
        VeilNetNanoNative.release()
        assertTrue(VeilNetNanoNative.ensureInitialized(context, useGpu = true))
        for (cs in listOf(480, 960, 1024)) {
            val t0 = System.nanoTime()
            val r = VeilNetNanoNative.purifyResult(context, bmp12, useGpu = true, coreSize = cs, halo = VeilNetNanoNative.DEFAULT_HALO)
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue("Requested core $cs failed: ${r.errorMessage}", r.isSuccess)
            sweep.append("${requestedGpuBackend()}_requested_core$cs=%.1fms ".format(ms))
            r.bitmap.recycle()
        }
        VeilNetNanoNative.release()
        assertTrue(VeilNetNanoNative.ensureInitialized(context, useGpu = false))
        val tc1 = System.nanoTime()
        val rc1 = VeilNetNanoNative.purifyResult(context, bmp12, useGpu = false, coreSize = 1024, halo = VeilNetNanoNative.DEFAULT_HALO)
        val c1024Ms = (System.nanoTime() - tc1) / 1_000_000.0
        assertTrue("CPU request for core 1024 failed: ${rc1.errorMessage}", rc1.isSuccess)
        sweep.append("cpu_requested_core1024=%.1fms".format(c1024Ms))
        rc1.bitmap.recycle()
        bmp12.recycle()
        VeilNetNanoNative.release()

        // Write straight to instrumentation bundle so logcat ring buffer cannot drop results!
        val out = android.os.Bundle().apply {
            putString("parity", parityLine)
            putString("real_parity", realParityLine)
            putString("vulkan_seam", seamLine)
            putString("vulkan_12mp_sweep", sweep.toString().trim())
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, out)
        android.util.Log.i("PrnuParity", parityLine)
        android.util.Log.i("PrnuParity", seamLine)
        android.util.Log.i("PrnuParity", "12MP backend sweep: ${sweep.toString().trim()}")
    }
}
