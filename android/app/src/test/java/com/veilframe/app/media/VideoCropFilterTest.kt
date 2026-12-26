package com.veilframe.app.media

import com.veilframe.app.ui.compose.videostudio.CropDragHandle
import com.veilframe.app.ui.compose.videostudio.applyNormalizedCropDrag
import com.veilframe.app.ui.compose.videostudio.centeredCropSpecForAspect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCropFilterTest {

    @Test
    fun buildCustomCropFilterHandlesIdentityAndNormalizedCrop() {
        assertNull(buildCustomCropFilter(null))
        assertNull(buildCustomCropFilter(CropSpec.FULL))

        val filter = buildCustomCropFilter(CropSpec(left = 0.1f, top = 0.2f, right = 0.9f, bottom = 0.8f))
        assertNotNull(filter)
        assertTrue("Expected even-width trunc crop, got $filter", filter!!.contains("trunc(iw*0.8000/2)*2"))
        assertTrue("Expected even-height trunc crop, got $filter", filter.contains("trunc(ih*0.6000/2)*2"))
        assertTrue("Expected x offset, got $filter", filter.contains("trunc(iw*0.1000/2)*2"))
        assertTrue("Expected y offset, got $filter", filter.contains("trunc(ih*0.2000/2)*2"))
    }

    @Test
    fun centeredCropSpecMatchesTargetDisplayAspect() {
        // 1920x1080 landscape cropped to 1:1 square
        val square = centeredCropSpecForAspect(1920, 1080, 1f)
        val outRatioSq = (1920f * square.widthFraction) / (1080f * square.heightFraction)
        assertEquals(1f, outRatioSq, 0.01f)
        assertEquals(0f, square.top, 0.001f)
        assertEquals(1f, square.bottom, 0.001f)

        // 1080x1920 portrait cropped to 16:9 landscape
        val land = centeredCropSpecForAspect(1080, 1920, 16f / 9f)
        val outRatioLand = (1080f * land.widthFraction) / (1920f * land.heightFraction)
        assertEquals(16f / 9f, outRatioLand, 0.02f)
        assertEquals(0f, land.left, 0.001f)
        assertEquals(1f, land.right, 0.001f)
    }

    @Test
    fun dragCropHandlesFreeResizePanAndLockedRatio() {
        val free = applyNormalizedCropDrag(
            current = CropSpec.FULL,
            handle = CropDragHandle.TOP_LEFT,
            dnx = 0.15f,
            dny = 0.10f,
            frameRatio = 16f / 9f,
            lockedDisplayRatio = null,
        )
        assertEquals(0.15f, free.left, 0.001f)
        assertEquals(0.10f, free.top, 0.001f)
        assertEquals(1f, free.right, 0.001f)
        assertEquals(1f, free.bottom, 0.001f)

        val panned = applyNormalizedCropDrag(
            current = CropSpec(0.1f, 0.1f, 0.6f, 0.6f),
            handle = CropDragHandle.MOVE,
            dnx = 0.8f,
            dny = -0.5f,
            frameRatio = 16f / 9f,
            lockedDisplayRatio = null,
        )
        assertEquals(0.5f, panned.left, 0.001f)
        assertEquals(1f, panned.right, 0.001f)
        assertEquals(0f, panned.top, 0.001f)
        assertEquals(0.5f, panned.bottom, 0.001f)

        val frameRatio = 16f / 9f
        val start11 = centeredCropSpecForAspect(1920, 1080, 1f)
        val draggedLocked = applyNormalizedCropDrag(
            current = start11,
            handle = CropDragHandle.BOTTOM_RIGHT,
            dnx = -0.15f,
            dny = -0.05f,
            frameRatio = frameRatio,
            lockedDisplayRatio = 1f,
        )
        val lockedRatio = (1920f * draggedLocked.widthFraction) / (1080f * draggedLocked.heightFraction)
        assertEquals(1f, lockedRatio, 0.02f)
    }

    @Test
    fun videoEditStateTracksCopiesAndResetsCustomCropSpec() {
        val state = VideoEditState(durationMs = 5000L, trimEndMs = 5000L)
        assertFalse(state.hasEdits())
        assertFalse(state.hasVideoTransforms())

        val crop = CropSpec(0.1f, 0.05f, 0.8f, 0.9f)
        state.customCropSpec = crop
        assertTrue(state.hasEdits())
        assertTrue(state.hasVideoTransforms())

        val copy = VideoEditState()
        copy.copyFrom(state)
        assertEquals(crop, copy.customCropSpec)

        state.reset(5000L)
        assertNull(state.customCropSpec)
        assertFalse(state.hasEdits())
    }
}
