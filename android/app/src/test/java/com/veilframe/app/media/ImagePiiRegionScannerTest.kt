package com.veilframe.app.media

import android.graphics.RectF
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiDetection
import org.junit.Assert.assertEquals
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
}
