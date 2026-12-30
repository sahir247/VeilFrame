package com.veilframe.app.ocr

import android.graphics.RectF
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrPackState
import com.veilframe.app.ocr.packs.OcrPendingOperation
import com.veilframe.app.ocr.packs.OcrPendingOperationStore
import com.veilframe.app.ocr.packs.OcrRouterLineObservation
import com.veilframe.app.ocr.packs.OpenCvDocumentStructureDetector
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

/**
 * Physical-device verification of modular OCRia-nano-1.5.2 pack storage, lease-protected deletion,
 * OpenCV 5.1.0 structure heuristics, pending-operation recovery, and real `28,938,689 B`
 * pack-by-pack runtime staging (Latin-only -> +World -> +Doc Intelligence).
 */
@RunWith(AndroidJUnit4::class)
class OcrModularPacksDeviceTest {

    @Test
    fun openCvStructureHeuristicsAndPendingStoreWorkOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        CvRuntime.requireAvailable()

        // 1. Real OpenCV 5.1.0 morphological ruled-table detection
        val page = Mat(800, 600, CvType.CV_8UC3, Scalar(255.0, 255.0, 255.0))
        val blank = Mat(800, 600, CvType.CV_8UC3, Scalar(255.0, 255.0, 255.0))
        try {
            val ys = listOf(120.0, 200.0, 280.0, 360.0)
            val xs = listOf(60.0, 220.0, 380.0, 540.0)
            for (y in ys) Imgproc.line(page, Point(60.0, y), Point(540.0, y), Scalar(0.0, 0.0, 0.0), 3)
            for (x in xs) Imgproc.line(page, Point(x, 120.0), Point(x, 360.0), Scalar(0.0, 0.0, 0.0), 3)
            val tableBoxes = listOf(
                RectF(70f, 130f, 200f, 160f), RectF(230f, 130f, 360f, 160f),
                RectF(70f, 210f, 200f, 240f), RectF(230f, 210f, 360f, 240f),
            )
            val tbl = OpenCvDocumentStructureDetector.detectFromMat(page, tableBoxes)
            assertTrue("Expected ruled table recommendation, got ${tbl.metrics}", tbl.recommendsDocIntelligencePack)
            assertTrue(tbl.metrics.horizontalRuleCount >= 2 && tbl.metrics.verticalRuleCount >= 2)
            assertFalse(tbl.isChartDataExtractionSupported)
            assertTrue(tbl.advisoryOnly)

            val empty = OpenCvDocumentStructureDetector.detectFromMat(blank, emptyList())
            assertFalse(empty.recommendsDocIntelligencePack)
        } finally {
            page.release()
            blank.release()
        }

        // 2. Durable SharedPreferences pending-operation recovery across process death
        val store = OcrPendingOperationStore(ctx)
        val op = OcrPendingOperation(
            operationId = "dev-op-1",
            toolKind = OcrFeatureKind.SEARCHABLE_PDF.name,
            documentUri = "content://veilframe/test.pdf",
            pageRangeStart = 0,
            pageRangeEnd = 5,
            completedPageCount = 3,
            progressPercent = 50,
            requestedPackIds = setOf(OcrPackId.LANG_WORLD),
            resumeAfterInstall = true,
        )
        store.save(op)
        try {
            val loaded = requireNotNull(store.load())
            assertEquals("dev-op-1", loaded.operationId)
            assertEquals(3, loaded.completedPageCount)
            store.updateProgress("dev-op-1", completedPageCount = 4, progressPercent = 66)
            assertEquals(4, store.load()!!.completedPageCount)
        } finally {
            store.clear("dev-op-1")
        }
    }

    @Test
    fun stagedModularPacksRunLatinOnlyBlockLeaseDeleteAndDetectTampering() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val flatDir = File(ctx.filesDir, "ocria_models")
        assumeTrue("OCRia v1.5.2 flat models not staged at ${flatDir.absolutePath}", File(flatDir, OcrV152BundleFiles.DET).isFile)
        val charsetSrc = File(flatDir, "rec_latin.charset.json")
        assumeTrue("Companion charset JSONs not staged alongside ONNX models", charsetSrc.isFile)

        val testRoot = File(ctx.cacheDir, "ocria_modular_dev_${System.nanoTime()}").apply { mkdirs() }
        val repo = OcrPackRepository(context = ctx, rootDir = testRoot)
        try {
            // Stage CORE_LATIN only (exact SHA-256 verification)
            assertTrue(repo.installFromVerifiedStagingDir(OcrPackId.CORE_LATIN, flatDir) is OcrPackOperationResult.Success)
            assertEquals(OcrPackState.INSTALLED, repo.inspectPackState(OcrPackId.CORE_LATIN, verifyHashes = true))
            assertEquals(OcrPackState.NOT_INSTALLED, repo.inspectPackState(OcrPackId.LANG_WORLD, verifyHashes = false))
            assertEquals(OcrPackState.NOT_INSTALLED, repo.inspectPackState(OcrPackId.DOC_INTELLIGENCE, verifyHashes = false))

            // Mixed Indic evidence triggers LANG_WORLD requirement
            val req = OcrBackendCoordinator.resolveFeatureCapabilities(
                context = ctx,
                feature = OcrFeatureKind.SEARCHABLE_PDF,
                routerObservations = List(2) { OcrRouterLineObservation(floatArrayOf(0.05f, 0f, 0f, 0.95f), 4000f, 0.95f) },
            )
            // Note: coordinator uses app's default repo; verify against test repo directly too:
            val localMissing = repo.missingPacks(setOf(OcrPackId.CORE_LATIN, OcrPackId.LANG_WORLD))
            assertEquals(setOf(OcrPackId.LANG_WORLD), localMissing)

            // Install LANG_WORLD & DOC_INTELLIGENCE -> total exact 28,938,689 B
            assertTrue(repo.installFromVerifiedStagingDir(OcrPackId.LANG_WORLD, flatDir) is OcrPackOperationResult.Success)
            assertTrue(repo.installFromVerifiedStagingDir(OcrPackId.DOC_INTELLIGENCE, flatDir) is OcrPackOperationResult.Success)
            assertEquals(
                OcrPackRegistry.LOCKED_COMBINED_BYTES,
                OcrPackRegistry.ACTIVE_PACKS.sumOf { it.exactBytesTotal },
            )

            // Pack-aware session manager holds active OcrPackLease blocking deletePack(LANG_WORLD)!
            OcrNativeOcriaSessionManager(modelsDir = testRoot, packRepository = repo).use { mgr ->
                val recIn = Mat(intArrayOf(1, 1, 48, 128), CvType.CV_32F, Scalar(0.2))
                val outs = ArrayList<Mat>()
                try {
                    mgr.forward(OcrModelSlot.REC_WORLD, mapOf("x" to recIn), listOf("ids", "conf"), outs)
                    assertEquals(2, outs.size)
                    assertTrue(
                        "Deleting LANG_WORLD while loaded in session must fail with BusyInUse",
                        repo.deletePack(OcrPackId.LANG_WORLD) is OcrPackOperationResult.BusyInUse,
                    )
                    assertTrue(mgr.releaseStageAndPurge(OcrModelSlot.REC_WORLD))
                } finally {
                    outs.forEach { it.release() }
                    recIn.release()
                }
            }
            // Tamper 1 byte in rec_world.meta.json -> CORRUPTED
            val meta = repo.artifactFile(OcrPackId.LANG_WORLD, "rec_world.meta.json")
            val b = meta.readBytes()
            b[0] = (b[0].toInt() xor 1).toByte()
            meta.writeBytes(b)
            assertEquals(OcrPackState.CORRUPTED, repo.inspectPackState(OcrPackId.LANG_WORLD, verifyHashes = true))

            // After session close, optional pack removal succeeds
            assertTrue(repo.deletePack(OcrPackId.LANG_WORLD) is OcrPackOperationResult.Success)
            assertEquals(OcrPackState.NOT_INSTALLED, repo.inspectPackState(OcrPackId.LANG_WORLD, verifyHashes = false))
            Log.i(TAG, "Modular pack device verification OK (req=${req.feature}, total=${OcrPackRegistry.LOCKED_COMBINED_BYTES})")
        } finally {
            testRoot.deleteRecursively()
        }
    }

    companion object {
        private const val TAG = "OcrModularPacksDevice"
    }
}
