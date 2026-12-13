package com.veilframe.app.cv.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionLabTimingContractTest {
    private fun pts(count: Int, periodUs: Long): List<Long> =
        (0 until count).map { it * periodUs }

    @Test fun twentyFpsToSixtyUsesThreeWayInterpolation() {
        val plan = MotionLabTimingContract.plan(pts(40, 50_000), 2_000, true, 2)
        assertEquals(3, plan.multiplier)
        assertEquals(60.0, plan.outputFps, 0.01)
        assertEquals(120, plan.expectedOutputFrames)
    }

    @Test fun fifteenFpsToSixtyUsesFourWayInterpolation() {
        val plan = MotionLabTimingContract.plan(pts(30, 66_667), 2_000, true, 2)
        assertEquals(4, plan.multiplier)
        assertEquals(120, plan.expectedOutputFrames)
    }

    @Test fun explicitTwoTimesUsesPresentationTimebase() {
        val plan = MotionLabTimingContract.plan(pts(90, 33_367), 3_003, false, 2)
        assertEquals(180, plan.expectedOutputFrames)
        assertEquals(59.94, plan.outputFps, 0.1)
    }

    @Test fun acceptsLongClipsBeyondSixtySecondsAndEnforcesMaxCeiling() {
        val sixtyOneSec = MotionLabTimingContract.plan(pts(1831, 33_333), 61_033, false, 2)
        assertEquals(1831, sixtyOneSec.sourceFrames)
        assertEquals(3662, sixtyOneSec.expectedOutputFrames)

        val twoMinSource = (0 until 3600).map { it * 33_000L + (it % 2) * 1000L }
        val twoMinVfr = MotionLabTimingContract.plan(twoMinSource, 118_800L, false, 2)
        assertEquals(7200, twoMinVfr.expectedOutputFrames)
        assertEquals(118_800_000L, twoMinVfr.preservedDurationUs)
        MotionLabVfrMux.verify(
            twoMinVfr.preservedPresentationUs.map { it + 10L },
            118_800_000L,
            twoMinVfr
        )
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabVfrMux.arguments(twoMinVfr)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabVfrMux.verify(
                twoMinVfr.preservedPresentationUs.map { it + 50L },
                118_800_000L,
                twoMinVfr
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTimingContract.plan(pts(40, 50_000), MotionLabTimingContract.MAX_DURATION_MS + 1, false, 2)
        }
    }

    @Test fun variableFrameRateUsesRealIntervalFractions() {
        val plan = MotionLabTimingContract.plan(listOf(0,33_333,66_667,166_667),200,false,2)
        org.junit.Assert.assertTrue(plan.variableCadence)
        assertEquals(8,plan.expectedOutputFrames)
        assertEquals(40.0,plan.outputFps,0.001)
        assertEquals(2,plan.pairFractions[0].size)
        assertEquals(0.5,plan.pairFractions[0][1],0.001)
        assertEquals(2,plan.pairFractions[2].size)
        assertEquals(2,plan.tailFrames)
        assertEquals(listOf(0L,16_666L,33_333L,50_000L,66_667L,116_667L,166_667L,183_333L),
            plan.preservedPresentationUs)
        assertEquals(200_000L,plan.preservedDurationUs)
        assertEquals(plan.expectedOutputFrames,plan.pairFractions.sumOf { it.size }+plan.tailFrames)
    }

    @Test fun sourceStartOffsetDoesNotChangeInterpolation() {
        val pts = listOf(0L,40_000L,100_000L,130_000L)
        val a = MotionLabTimingContract.plan(pts,160,true,2)
        val b = MotionLabTimingContract.plan(pts.map { it+700_000 },160,true,2)
        assertEquals(a,b)
        assertEquals(10,a.expectedOutputFrames)
    }

    @Test fun rejectsExcessiveGapsAndInconsistentVideoDuration() {
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTimingContract.plan(listOf(0,1_100_000),1200,true,2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTimingContract.plan(pts(30,33_333),1000,true,2,500_000)
        }
    }

    @Test fun rejectsDuplicateOrInconsistentPresentationTimes() {
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTimingContract.plan(listOf(0, 0, 33_333), 100, false, 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTimingContract.plan(pts(30, 33_333), 20_000, false, 2)
        }
    }

    @Test fun twentyFourFpsToSixtyUsesTimestampGridNotIntegerMultiplier() {
        val plan = MotionLabTimingContract.plan(pts(48,41_667),2000,true,2)
        assertEquals(60.0,plan.outputFps,0.0)
        assertEquals(120,plan.expectedOutputFrames)
        assertEquals(0.4,plan.pairFractions[0][1],0.001)
        assertEquals(0.8,plan.pairFractions[0][2],0.001)
    }

    @Test fun quantizedCfrAtOneHundredTwentyFpsOutputBoundary() {
        val thirty = MotionLabTimingContract.plan(pts(60,33_333),2000,false,4)
        assertEquals(120.0,thirty.outputFps,0.0)
        assertEquals(240,thirty.expectedOutputFrames)
        val sixty = MotionLabTimingContract.plan(pts(120,16_666),2000,false,2)
        assertEquals(120.0,sixty.outputFps,0.0)
        assertEquals(240,sixty.expectedOutputFrames)
        val vfrNominalThirty = MotionLabTimingContract.plan(
            listOf(0L, 33_200L, 66_400L, 99_600L) + (4 until 30).map { it * 33_250L },
            998,
            false,
            4
        )
        assertEquals(120, vfrNominalThirty.expectedOutputFrames)
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTimingContract.plan(pts(62,32_258),2000,false,4)
        }
    }

    @Test fun acceptsQuantizationAtMinimumSourceCadence() {
        val plan = MotionLabTimingContract.plan(pts(20,100_001),2000,false,2)
        assertEquals(10.0,plan.sourceFps,0.0)
        assertEquals(20.0,plan.outputFps,0.0)
    }

    @Test fun dynamicCfrTargetSupports120FpsForSixtyFpsInputs() {
        val sixtyTo120 = MotionLabTimingContract.plan(pts(120, 16_666), 2_000, true, 2, targetOutputFps = 120.0)
        assertEquals(120.0, sixtyTo120.outputFps, 0.01)
        assertEquals(240, sixtyTo120.expectedOutputFrames)
    }

    @Test fun sourceFrameBudgetAcceptsBeyondEighteenHundredFrames() {
        val overOldCap = MotionLabTimingContract.plan(pts(1805, 33_333), 60_167, false, 2)
        assertEquals(3610, overOldCap.expectedOutputFrames)
    }

    @Test fun variableFourTimesKeepsEverySourceTimestampAndExactTail() {
        val source = listOf(0L,31_111L,81_234L,120_001L)
        val plan = MotionLabTimingContract.plan(source,160,false,4,160_001L)
        assertEquals(source,plan.preservedPresentationUs.filterIndexed { i,_ -> i%4==0 })
        assertEquals(16,plan.expectedOutputFrames)
        assertEquals(160_001L,plan.preservedDurationUs)
        assertEquals(4,plan.tailFrames)
        assertEquals(0.25,plan.pairFractions[1][1],0.001)
        MotionLabVfrMux.verify(plan.preservedPresentationUs,160_001L,plan)
        assertThrows(IllegalStateException::class.java) {
            MotionLabVfrMux.verify(plan.preservedPresentationUs.mapIndexed { i,v -> if(i==3) v+1000 else v },160_001L,plan)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabVfrMux.verify(plan.preservedPresentationUs,160_003L,plan)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabVfrMux.verify(plan.preservedPresentationUs.reversed(),160_001L,plan)
        }
    }

    @Test fun exactDurationDetectsIrregularFinalFrameEvenWithConstantPriorIntervals() {
        val source=listOf(0L,40_000L,80_000L,120_000L)
        val held=MotionLabTimingContract.plan(source,200,false,2,200_000L)
        org.junit.Assert.assertTrue(held.variableCadence)
        assertEquals(listOf(0L,20_000L,40_000L,60_000L,80_000L,100_000L,120_000L,160_000L),
            held.preservedPresentationUs)
        assertEquals(200_000L,held.preservedDurationUs)
        val shortened=MotionLabTimingContract.plan(source,140,false,2,140_000L)
        assertEquals(listOf(0L,20_000L,40_000L,60_000L,80_000L,100_000L,120_000L,130_000L),
            shortened.preservedPresentationUs)
        val quantized=MotionLabTimingContract.plan(source,160,false,2,160_001L)
        org.junit.Assert.assertFalse(quantized.variableCadence)
        val containerOnly=MotionLabTimingContract.plan(source,160,false,2)
        org.junit.Assert.assertFalse(containerOnly.variableCadence)
    }

    @Test fun subMicrosecondSubdivisionIsRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTimingContract.plan(listOf(0L,1L,70_000L),150,false,2)
        }
    }

    @Test fun largeTimelineUsesBoundedBalancedExpression() {
        val source = (0 until 1800).map { it*33_000L + (it%2)*1000L }
        val plan = MotionLabTimingContract.plan(source,60_000,false,4)
        val args = MotionLabVfrMux.arguments(plan)
        assertEquals(7200,plan.expectedOutputFrames)
        assertEquals(7200,plan.preservedPresentationUs.size)
        org.junit.Assert.assertTrue(args.maxOf { it.length } < 128_000)
        assertEquals(60.0,MotionLabVfrMux.durationSeconds(plan),0.0)
    }

    @Test fun nearCfrMultiplierRetainsEveryOriginalBoundaryAndExactDuration() {
        val source=listOf(700_000L,733_367L,766_733L,800_100L)
        val plan=MotionLabTimingContract.plan(source,134,false,4,133_467L)
        org.junit.Assert.assertFalse(plan.variableCadence)
        assertEquals(16,plan.expectedOutputFrames)
        assertEquals(source.map { it-source.first() },plan.preservedPresentationUs.filterIndexed { i,_->i%4==0 })
        assertEquals(133_467L,plan.preservedDurationUs)
        assertEquals(4,plan.tailFrames)
        val args=MotionLabVfrMux.audioRemuxArguments("video","source","output",source.first(),plan).toList()
        assertEquals("-0.700000",args[args.indexOf("-itsoffset")+1])
        assertEquals("0.133467",args[args.indexOf("-t")+1])
        org.junit.Assert.assertTrue("-copyts" in args)
        org.junit.Assert.assertFalse("-start_at_zero" in args)
    }

    @Test fun cfrMuxVerificationChecksOriginAndTerminalTrackDuration() {
        val plan=MotionLabTimingContract.plan(List(24) { it*1_000_000L/24 },1000,true,2,1_000_000L)
        val pts=List(60) { it*1_000_000L/60 }
        MotionLabVfrMux.verify(pts,1_000_000,plan)
        assertThrows(IllegalStateException::class.java) { MotionLabVfrMux.verify(pts.map { it+20_000 },1_000_000,plan) }
        assertThrows(IllegalStateException::class.java) { MotionLabVfrMux.verify(pts,980_000,plan) }
        assertThrows(IllegalStateException::class.java) { MotionLabVfrMux.verify(pts,null,plan) }
    }

    @Test fun muxRejectsTamperedSubdivisionAndExtremeOutputClocks() {
        val plan=MotionLabTimingContract.plan(listOf(0L,40_000L,80_000L),120,false,2,120_000)
        val points=plan.preservedPresentationUs
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabVfrMux.arguments(plan.copy(preservedPresentationUs=points.mapIndexed { i,p ->
                if(i==1) p+5 else p
            }))
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabVfrMux.verify(points.mapIndexed { i,p -> if(i==0) Long.MIN_VALUE else p },120_000,plan)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabVfrMux.verify(points,Long.MIN_VALUE,plan)
        }
        MotionLabVfrMux.verify(points,120_000,plan)
    }

    @Test fun multiHourStreamingPlanAvoidsEagerBoxedFractionMatrixAllocation() {
        // 360,000 source frames (~2 hours @ 50 fps -> 720,000 output frames) must plan cleanly
        // using lazy views without materializing 360k outer lists + 720k boxed Doubes/Longs.
        val sourceCount = 360_000
        val periodUs = 20_000L
        val ptsList = List(sourceCount) { it * periodUs }
        val durationMs = (sourceCount * periodUs) / 1000L

        val vfrPlan = MotionLabTimingContract.plan(ptsList, durationMs, target60Fps = false, requestedMultiplier = 2)
        assertEquals(720_000, vfrPlan.expectedOutputFrames)
        assertEquals(sourceCount - 1, vfrPlan.pairFractions.size)
        assertEquals(720_000, vfrPlan.preservedPresentationUs.size)
        assertEquals(0L, vfrPlan.preservedPresentationUs[0])
        assertEquals(10_000L, vfrPlan.preservedPresentationUs[1])
        assertEquals(0.5, vfrPlan.pairFractions[123_456][1], 0.001)

        var streamedSamples = 0
        vfrPlan.forEachPairFraction(100) { streamedSamples++ }
        assertEquals(2, streamedSamples)
        assertFalse(vfrPlan.requiresArbitraryTimestep())

        val cfrPlan = MotionLabTimingContract.plan(
            presentationUs = List(sourceCount) { it * 41_667L },
            durationMs = (sourceCount * 41_667L) / 1000L,
            target60Fps = true,
            requestedMultiplier = 2
        )
        assertEquals(sourceCount - 1, cfrPlan.pairFractions.size)
        assertTrue(cfrPlan.requiresArbitraryTimestep())
    }
}
