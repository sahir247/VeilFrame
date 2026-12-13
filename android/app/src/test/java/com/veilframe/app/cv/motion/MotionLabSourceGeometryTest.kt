package com.veilframe.app.cv.motion

import org.junit.Assert.*
import org.junit.Test

class MotionLabSourceGeometryTest {
    @Test fun rotationAnd1920CapApplyBeforeOpeningPipesForBothRifeAndOpticalFlow() {
        val rifePlan = MotionLabSourceGeometry(3840, 2160, 90).plan(true)
        assertEquals(MotionLabRawFramePipe.Geometry(1080, 1920), rifePlan.geometry)
        assertTrue(rifePlan.wasScaled)
        assertEquals(2160, rifePlan.orientedWidth)
        assertEquals(3840, rifePlan.orientedHeight)
        assertEquals("transpose=clock,scale=1080:1920:flags=lanczos", rifePlan.decodeFilter)
        assertEquals("pad=1080:1920,setsar=1/1:max=65535", rifePlan.encodeFilter)

        // Optical flow now shares the exact same 1920 long-edge cap as RIFE
        val flowPlan = MotionLabSourceGeometry(3840, 2160, 90).plan(false)
        assertEquals(MotionLabRawFramePipe.Geometry(1080, 1920), flowPlan.geometry)
        assertTrue(flowPlan.wasScaled)
        assertEquals("transpose=clock,scale=1080:1920:flags=lanczos", flowPlan.decodeFilter)

        // 2000px clip scales to 1920 rather than power-of-two 1000
        val nearHd = MotionLabSourceGeometry(2000, 1125, 0).plan(true)
        assertEquals(MotionLabRawFramePipe.Geometry(1920, 1080), nearHd.geometry)
        assertTrue(nearHd.wasScaled)
    }

    @Test fun oddGeometryAndAnamorphicRatioAreExplicit() {
        val plan = MotionLabSourceGeometry(641, 481, 0, 4, 3).plan(false)
        assertEquals(MotionLabRawFramePipe.Geometry(641, 481), plan.geometry)
        assertFalse(plan.wasScaled)
        assertTrue(plan.encodeFilter.startsWith("pad=642:482,setsar="))

        assertEquals(1 to 1, MotionLabSourceGeometry.normalizeSar(0, 0))
        assertEquals(1 to 1, MotionLabSourceGeometry.normalizeSar(0, 1))
        assertEquals(4 to 3, MotionLabSourceGeometry.normalizeSar(4, 3))
    }
}
