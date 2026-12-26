package com.veilframe.app.cv.document

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

class DocumentDeepDeblurEngineTest {
    @Test
    fun normalizationRoundTripsColorOsConstants() {
        assertEquals(0.576f, DocumentDeepDeblurEngine.INPUT_MEAN, 1e-6f)
        assertEquals(0.322f, DocumentDeepDeblurEngine.INPUT_STD, 1e-6f)
        assertEquals(2, DocumentDeepDeblurEngine.OUTPUT_TENSOR_INDEX)
        assertEquals(127, DocumentDeepDeblurEngine.TILE_SIZE)

        for (v in 0..255 step 5) {
            val norm = DocumentDeepDeblurEngine.normalizeInput(v.toFloat())
            val back = DocumentDeepDeblurEngine.denormalizeOutput(norm)
            assertEquals("Mismatch at pixel $v", v.toFloat(), back, 1e-3f)
        }
    }

    @Test
    fun tileGridCoversSmallExactAndLargeDimensions() {
        assertArrayEquals(intArrayOf(0), DocumentDeepDeblurEngine.buildTileStarts(64))
        assertArrayEquals(intArrayOf(0), DocumentDeepDeblurEngine.buildTileStarts(127))
        assertArrayEquals(intArrayOf(0, 1), DocumentDeepDeblurEngine.buildTileStarts(128))
        val wide = DocumentDeepDeblurEngine.buildTileStarts(400)
        assertEquals(0, wide.first())
        assertEquals(400 - 127, wide.last())
        for (i in 1 until wide.size) {
            assertTrue("Tile stride must cover seamlessly", wide[i] - wide[i - 1] <= DocumentDeepDeblurEngine.TILE_STRIDE)
        }
    }

    @Test
    fun hannWindowIsPositiveAndSymmetric() {
        val w = DocumentDeepDeblurEngine.buildWindow1D(127)
        assertEquals(127, w.size)
        for (i in w.indices) {
            assertTrue(w[i] > 0f && w[i] <= 1f)
            assertEquals(w[i], w[w.size - 1 - i], 1e-5f)
        }
    }

    @Test
    fun tiledIdentityPassHasZeroSeamArtifacts() {
        val width = 300
        val height = 260
        val src = FloatArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            ((x * 17 + y * 31) % 256).toFloat()
        }
        val out = DocumentDeepDeblurEngine.deblurLumaTiled(
            luma = src,
            width = width,
            height = height,
            runTile = { tile -> tile.copyOf() },
        )
        var maxErr = 0f
        for (i in src.indices) {
            maxErr = maxOf(maxErr, abs(out[i] - src[i]))
        }
        assertTrue("Expected identity round-trip maxErr < 0.05, got $maxErr", maxErr < 0.05f)
    }

    @Test
    fun residualDeltaPreservesSharpnessAndClamps() {
        val fullW = 20
        val fullH = 20
        val workW = 10
        val workH = 10
        val full = FloatArray(fullW * fullH) { 250f }
        val origWork = FloatArray(workW * workH) { 200f }
        val deblurWork = FloatArray(workW * workH) { 220f } // +20 delta
        val merged = DocumentDeepDeblurEngine.applyResidualDelta(full, fullW, fullH, origWork, deblurWork, workW, workH)
        assertTrue(merged.all { it == 255f })
    }

    @Test
    fun bundledModelMatchesVerifiedByteSizeAndSha256() {
        val candidates = listOf(
            File("src/main/assets/${DocumentDeepDeblurEngine.MODEL_ASSET_PATH}"),
            File("app/src/main/assets/${DocumentDeepDeblurEngine.MODEL_ASSET_PATH}"),
        )
        val asset = candidates.firstOrNull { it.isFile }
        assertTrue("Expected bundled asset at one of $candidates", asset != null)
        val bytes = asset!!.readBytes()
        assertEquals(DocumentDeepDeblurEngine.EXPECTED_MODEL_BYTES, bytes.size.toLong())
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(DocumentDeepDeblurEngine.EXPECTED_MODEL_SHA256, sha)
    }
}
