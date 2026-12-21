package com.veilframe.app.ocr

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar

/**
 * End-to-end physical-device validation of the native OpenCV 5.1.0 (`Dnn.ENGINE_OPENCV`)
 * + C++17 `libveilframe_ocria_axial.so` (`TNMX E`) OCRia-nano v1.5.2 session manager.
 *
 * Weights are NOT bundled in the APK pending upstream legal clearance; push the locked
 * 6-model bundle to `<filesDir>/ocria_models/` via `run-as` before running.
 */
@RunWith(AndroidJUnit4::class)
class OcrNativeOcriaDeviceTest {

    @Test
    fun runsAllSixLockedModelsWithLazyLoadEvictionAndCancellation() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.filesDir, "ocria_models")
        assumeTrue("OCRia v1.5.2 models not staged at ${dir.absolutePath}", File(dir, OcrV152BundleFiles.DET).isFile)

        OcrNativeOcriaSessionManager(dir).use { mgr ->
            val plan = mgr.applyThreadPolicy(isLowThermalOrMemory = false, moderateThermal = false)
            Log.i(TAG, "Thread plan applied: cpuThreads=${plan.cpuThreads}")
            assertTrue(plan.cpuThreads in 1..6)

            // 1. Detector (1x3x640x480)
            val detIn = Mat(intArrayOf(1, 3, 640, 480), CvType.CV_32F, Scalar(0.1))
            val detOuts = ArrayList<Mat>()
            try {
                val t0 = System.nanoTime()
                mgr.forward(OcrModelSlot.DETECTOR, mapOf("x" to detIn), listOf("prob"), detOuts)
                val dt = (System.nanoTime() - t0) / 1e6
                assertEquals(1, detOuts.size)
                assertFalse(detOuts[0].empty())
                Log.i(TAG, "det (640x480) ENGINE_OPENCV ok ms=${"%.2f".format(dt)} total=${detOuts[0].total()}")
            } finally {
                detOuts.forEach { it.release() }
                detIn.release()
            }

            // 2. Router (4x1x32x256)
            val rtrIn = Mat(intArrayOf(4, 1, 32, 256), CvType.CV_32F, Scalar(0.2))
            val rtrOuts = ArrayList<Mat>()
            try {
                mgr.forward(OcrModelSlot.ROUTER, mapOf("x" to rtrIn), listOf("group", "flip"), rtrOuts)
                assertEquals(2, rtrOuts.size)
                Log.i(TAG, "router (B=4) ENGINE_OPENCV ok groupTotal=${rtrOuts[0].total()}")
            } finally {
                rtrOuts.forEach { it.release() }
                rtrIn.release()
            }

            // 3. Recognizers (rec_latin & rec_world, 2x1x48x256)
            for (slot in listOf(OcrModelSlot.REC_LATIN, OcrModelSlot.REC_WORLD)) {
                val recIn = Mat(intArrayOf(2, 1, 48, 256), CvType.CV_32F, Scalar(0.15))
                val recOuts = ArrayList<Mat>()
                try {
                    val t0 = System.nanoTime()
                    mgr.forward(slot, mapOf("x" to recIn), listOf("ids", "conf"), recOuts)
                    val dt = (System.nanoTime() - t0) / 1e6
                    assertEquals(2, recOuts.size)
                    Log.i(TAG, "$slot (B=2,W=256) ENGINE_OPENCV ok ms=${"%.2f".format(dt)} ids=${recOuts[0].total()}")
                } finally {
                    recOuts.forEach { it.release() }
                    recIn.release()
                }
            }

            // 4. LayoutNet (tablenet_E, N=16) + C++17 TNMX E axial head (6x4)
            val n = 16
            val feats = Mat(intArrayOf(1, n, 68), CvType.CV_32F, Scalar(0.05))
            val mask = Mat(intArrayOf(1, n), CvType.CV_8U, Scalar(1.0))
            val pairf = Mat(intArrayOf(1, n, n, 2), CvType.CV_32F, Scalar(0.02))
            val image = Mat(intArrayOf(1, 1, 768, 768), CvType.CV_32F, Scalar(0.1))
            val boxes = Mat(intArrayOf(1, n, 4), CvType.CV_32F, Scalar(0.25))
            val valid = Mat(intArrayOf(1, 2), CvType.CV_32F, Scalar(1.0))
            val tnOuts = ArrayList<Mat>()
            try {
                mgr.forward(
                    OcrModelSlot.TABLENET,
                    mapOf("feats" to feats, "mask" to mask, "pairf" to pairf, "image" to image, "boxes" to boxes, "valid" to valid),
                    listOf("node", "pair", "cls", "order", "x"),
                    tnOuts,
                    layoutRequested = true,
                    availableRamMib = 2048L,
                )
                assertEquals(5, tnOuts.size)
                Log.i(TAG, "tablenet_E (N=16) ENGINE_OPENCV ok outs=${tnOuts.size}")
            } finally {
                tnOuts.forEach { it.release() }
                listOf(feats, mask, pairf, image, boxes, valid).forEach { it.release() }
            }

            val axFeats = FloatArray(6 * 4 * 263) { 0.1f }
            val axOut = mgr.forwardAxial(axFeats, rows = 6, cols = 4, layoutRequested = true, availableRamMib = 2048L)
            assertEquals(6 * 3, axOut.mergeRightLogits.size)
            assertEquals(5 * 4, axOut.mergeDownLogits.size)
            assertEquals(24, axOut.headerLogits.size)
            assertTrue(axOut.mergeRightLogits.all { it.isFinite() })
            assertTrue(axOut.mergeDownLogits.all { it.isFinite() })
            assertTrue(axOut.headerLogits.all { it.isFinite() })
            Log.i(TAG, "axial TNMX E (6x4) JNI ok finite=true")

            // 5. Eviction protects in-flight model and drops axial head first
            val evicted = mgr.evictUnderPressure(activeInFlight = setOf(OcrModelSlot.TABLENET), severe = false)
            assertEquals(listOf(OcrModelSlot.AXIAL_TNMX), evicted)
            assertTrue(OcrModelSlot.TABLENET in mgr.loadedSlots)

            // 6. Cancellation fails closed immediately
            val cancelFlag = AtomicBoolean(true)
            var cancelled = false
            try {
                mgr.forwardAxial(axFeats, rows = 6, cols = 4, cancelled = cancelFlag)
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("Expected CancellationException", cancelled)
        }
    }

    @Test
    fun productionCoordinatorSchedulesThreadsAndManagesSharedSessionLease() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "ocria_coord_contract_test").apply { mkdirs() }
        try {
            assertEquals(OcrBackendKind.ML_KIT_ACTIVE, OcrBackendCoordinator.defaultBackend())
            assertFalse(OcrBackendCoordinator.MIGRATION_GATES_PASSED)
            assertFalse(OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED)
            assertEquals(0, OcrBackendCoordinator.activeRefCountForTest())

            val balanced = OcrMemoryBudget.computeThreadPlan(
                availableProcessors = 8,
                isLowThermalOrMemory = false,
                vulkanAvailable = false,
            )
            assertEquals(4, balanced.cpuThreads)
            val burst = OcrMemoryBudget.computeThreadPlan(
                availableProcessors = 8,
                isLowThermalOrMemory = false,
                vulkanAvailable = false,
                allowBurst = true,
            )
            assertEquals(6, burst.cpuThreads)
            val severe = OcrMemoryBudget.computeThreadPlan(
                availableProcessors = 8,
                isLowThermalOrMemory = true,
                vulkanAvailable = false,
            )
            assertEquals(2, severe.cpuThreads)

            OcrBackendCoordinator.withSharedSession(dir, sequentialStageRelease = true) { outer ->
                assertEquals(1, OcrBackendCoordinator.activeRefCountForTest())
                assertTrue(outer.prefersSequentialStageRelease(availableRamMib = 1024L))
                OcrBackendCoordinator.withSharedSession(dir, sequentialStageRelease = true) { inner ->
                    assertTrue(outer === inner)
                    assertEquals(2, OcrBackendCoordinator.activeRefCountForTest())
                }
                assertEquals(1, OcrBackendCoordinator.activeRefCountForTest())
                assertTrue(outer.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND).isEmpty())
            }
            assertEquals(0, OcrBackendCoordinator.activeRefCountForTest())

            // Verify LiteParse timestep slicing via production routing policy
            val (decoded, _) = OcrConfidenceRoutingPolicy.decodeCtcSliced(
                ids = intArrayOf(1, 0, 2, 0, 3),
                confidences = floatArrayOf(0.9f, 0.1f, 0.9f, 0.1f, 0.8f),
                charset = listOf("O", "K", "մ"),
                scaledWidthPx = 16,
                stride = 4,
                routeGroup = "world",
            )
            assertEquals("OK", decoded)
            Log.i(TAG, "Coordinator contract ok: defaultThreads=${balanced.cpuThreads} refCount=0")
        } finally {
            dir.deleteRecursively()
        }
    }

    companion object {
        private const val TAG = "OcrNativeOcriaDevice"
    }
}
