package com.veilframe.app.media

import android.graphics.RectF
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImagePiiRegionScannerTest {
    @Test fun everySourcePixelCoveredOnNonSquarePhoto() {
        val tiles = ImagePiiRegionScanner.planTiles(4032, 3024)
        assertTrue(tiles.size in 2..ImagePiiRegionScanner.MAX_TILES)
        val xs = listOf(0, 1, 159, 1279, 1280, 2016, 4031)
        val ys = listOf(0, 1279, 1280, 3023)
        for (x in xs) for (y in ys) {
            assertTrue("Pixel $x,$y not covered", tiles.any {
                x >= it.left && x < it.right && y >= it.top && y < it.bottom
            })
        }
        assertTrue(tiles.all { it.right <= 4032 && it.bottom <= 3024 })
    }

    @Test fun overlapPreservesSmallFaceStraddlingTileBoundary() {
        val tiles = ImagePiiRegionScanner.planTiles(2400, 1280)
        assertEquals(2, tiles.size)
        assertTrue(tiles[0].right > tiles[1].left)
        val detected = PiiDetection(RectF(20f, 30f, 42f, 54f), PiiClass.FACE, 0.9f)
        val shifted = ImagePiiRegionScanner.toSource(detected, tiles[1], 2400, 1280)
        assertEquals(tiles[1].left + 20f, shifted.rect.left, 0.01f)
        assertEquals(tiles[1].left + 42f, shifted.rect.right, 0.01f)
    }

    @Test fun mergedOverlapPreservesBothRedactionExtentsAndDoesNotMutateInputs() {
        val first=PiiDetection(RectF(100f,100f,200f,200f),PiiClass.FACE,0.9f)
        val second=PiiDetection(RectF(120f,100f,220f,200f),PiiClass.FACE,0.8f)
        val merged=ImagePiiRegionScanner.mergeRegionDetections(listOf(first,second)).single()
        assertEquals(RectF(100f,100f,220f,200f),merged.rect)
        assertEquals(RectF(100f,100f,200f,200f),first.rect)
        val different=second.copy(piiClass=PiiClass.TEXT_PII)
        assertEquals(2,ImagePiiRegionScanner.mergeRegionDetections(listOf(first,different)).size)
    }

    @Test fun invalidOrOutsideRegionBoxesCannotBecomeCleanDetections() {
        val tile=ImagePiiRegionScanner.Tile(100,200,200,300)
        fun map(box: RectF)=ImagePiiRegionScanner.toSource(
            PiiDetection(box,PiiClass.FACE,0.9f),tile,400,400)
        assertEquals(RectF(100f,200f,200f,300f),map(RectF(-5f,-8f,105f,120f)).rect)
        for(box in listOf(RectF(110f,10f,130f,30f),RectF(Float.NaN,0f,10f,20f),
            RectF(0f,0f,Float.POSITIVE_INFINITY,20f))) {
            assertThrows(IllegalArgumentException::class.java) { map(box) }
        }
    }

    @Test fun refusesUnboundedCoverageOrInvalidLocalBoxes() {
        assertThrows(IllegalArgumentException::class.java) {
            ImagePiiRegionScanner.planTiles(100_000, 100_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImagePiiRegionScanner.planTiles(0, 1280)
        }
        val tile = ImagePiiRegionScanner.Tile(0, 0, 20, 20)
        assertThrows(IllegalArgumentException::class.java) {
            ImagePiiRegionScanner.toSource(
                PiiDetection(RectF(3f, 0f, 3f, 9f), PiiClass.TEXT_PII, 1f), tile, 20, 20
            )
        }
    }

    @Test fun large48MpGridIsCappedAndCandidateRegionsTakePriority() {
        val tiles = ImagePiiRegionScanner.planUnboundedGridTiles(8000, 6000)
        assertTrue("Expected >35 tiles for 48MP, got ${tiles.size}", tiles.size > 35)
        // Candidate near bottom-right corner must select the bottom-right intersecting tile(s) first
        val cornerCandidate = PiiDetection(RectF(7700f, 5700f, 7900f, 5900f), PiiClass.FACE, 0.72f)
        val selected = ImagePiiRegionScanner.selectPriorityTiles(
            tiles,
            listOf(cornerCandidate),
            ImagePiiRegionScanner.MAX_SCAN_TILES
        )
        assertEquals(ImagePiiRegionScanner.MAX_SCAN_TILES, selected.size)
        assertTrue(
            "Priority budget must include candidate-intersecting tile",
            selected.any { RectF.intersects(RectF(it.rect), cornerCandidate.rect) }
        )
    }

    @Test fun unboundedLargeGridDoesNotCrashStage2PlannerAndEngineHealthToleratesSingleTileFailure() {
        val massive = ImagePiiRegionScanner.planUnboundedGridTiles(25_000, 25_000)
        assertTrue(massive.size > ImagePiiRegionScanner.MAX_TILES)
        val capped = ImagePiiRegionScanner.selectPriorityTiles(massive, emptyList())
        assertEquals(ImagePiiRegionScanner.MAX_SCAN_TILES, capped.size)

        val (ok, fatal) = ImagePiiRegionScanner.aggregateEngineHealth(
            successCounts = mapOf("NCNN_FACE" to 3, "OCR_TEXT" to 1),
            globalFailures = mapOf("OCR_TEXT" to "Empty tile error", "BARCODE_MLKIT" to "Init crash")
        )
        assertTrue("OCR_TEXT succeeded globally so transient tile error must not poison fatal failures", !fatal.containsKey("OCR_TEXT"))
        assertTrue("BARCODE_MLKIT had zero successes so it must remain fatal", fatal.containsKey("BARCODE_MLKIT"))
        assertEquals(setOf("NCNN_FACE", "OCR_TEXT"), ok)
    }

    @Test fun fiveFragmentDetectionsOnTwoFacesCollapseToTwoMergedBoxes() {
        // Face 1: main detection plus two clipped/nested tile fragments (IoU < 0.45, IoMin > 0.65)
        val face1Full = PiiDetection(RectF(100f, 100f, 300f, 340f), PiiClass.FACE, 0.92f)
        val face1Nested = PiiDetection(RectF(130f, 130f, 250f, 270f), PiiClass.FACE, 0.71f)
        val face1Clipped = PiiDetection(RectF(95f, 110f, 210f, 310f), PiiClass.FACE, 0.64f)
        // Face 2: main detection plus one smaller inner fragment
        val face2Full = PiiDetection(RectF(600f, 120f, 800f, 360f), PiiClass.FACE, 0.89f)
        val face2Nested = PiiDetection(RectF(620f, 150f, 740f, 290f), PiiClass.FACE, 0.60f)

        val merged = ImagePiiRegionScanner.mergeRegionDetections(
            listOf(face1Full, face1Nested, face1Clipped, face2Full, face2Nested),
        )
        assertEquals(2, merged.size)
        val leftFace = merged.minByOrNull { it.rect.left }!!
        val rightFace = merged.maxByOrNull { it.rect.left }!!
        assertEquals(RectF(95f, 100f, 300f, 340f), leftFace.rect)
        assertEquals(RectF(600f, 120f, 800f, 360f), rightFace.rect)

        val nms = com.veilframe.app.privacy.PiiNcnnEngine.applyNMS(
            listOf(face1Full, face1Nested, face1Clipped, face2Full, face2Nested),
        )
        assertEquals(2, nms.size)
    }
}
