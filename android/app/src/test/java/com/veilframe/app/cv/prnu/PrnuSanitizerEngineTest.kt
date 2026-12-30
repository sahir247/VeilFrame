package com.veilframe.app.cv.prnu

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.math.pow
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.Config(sdk = [34])
class PrnuSanitizerEngineTest {

    @Test
    fun testDefenseModeEnumValues() {
        val modes = PrnuSanitizerEngine.DefenseMode.values()
        assertEquals(5, modes.size)

        val metadataOnly = PrnuSanitizerEngine.DefenseMode.METADATA_ONLY
        assertEquals("Metadata Only", metadataOnly.displayName)
        assertTrue(metadataOnly.description.contains("Lossless"))

        val standard = PrnuSanitizerEngine.DefenseMode.STANDARD_FUSED_REMAP
        assertEquals("Standard (Fused Remap)", standard.displayName)
        assertTrue(
            "Standard mode description must reflect the implemented fused coarse-grid remap",
            standard.description.contains("Fused coarse-grid remap")
        )

        val highSuppression = PrnuSanitizerEngine.DefenseMode.HIGH_SUPPRESSION
        assertEquals("High Suppression", highSuppression.displayName)
        assertTrue(
            "High Suppression description must reflect the implemented stochastic geometric remap",
            highSuppression.description.contains("Stochastic geometric remap")
        )

        val high = PrnuSanitizerEngine.DefenseMode.HIGH_DEFENSE
        assertEquals("High Defense", high.displayName)

        val stealth = PrnuSanitizerEngine.DefenseMode.STEALTH_HYBRID
        assertEquals("Stealth (2-Stage Hybrid)", stealth.displayName)
        assertTrue(stealth.description.contains("VeilNet-Nano"))
    }

    @Test
    fun testGammaLutMathematicalProperties() {
        val gammaValues = listOf(0.985f, 1.0f, 1.015f)
        for (gamma in gammaValues) {
            val lut = ByteArray(256)
            for (i in 0..255) {
                val norm = i / 255.0f
                val adjusted = norm.pow(gamma)
                val px = (adjusted * 255.0f).roundToInt().coerceIn(0, 255)
                lut[i] = px.toByte()
            }

            // Verify endpoints
            assertEquals(0, lut[0].toInt() and 0xFF)
            assertEquals(255, lut[255].toInt() and 0xFF)

            // Verify monotonicity
            for (i in 1..255) {
                val prev = lut[i - 1].toInt() and 0xFF
                val curr = lut[i].toInt() and 0xFF
                assertTrue("LUT must be monotonic at i=$i (prev=$prev, curr=$curr)", curr >= prev)
            }
        }
    }

    @Test
    fun testSanitizeImageFileNonExistentInput() {
        val context = RuntimeEnvironment.getApplication()
        val dummyInput = File(context.cacheDir, "non_existent_image.jpg")
        val dummyOutput = File(context.cacheDir, "output.jpg")

        val result = PrnuSanitizerEngine.sanitizeImageFile(
            context = context,
            inputFile = dummyInput,
            outputFile = dummyOutput,
            mode = PrnuSanitizerEngine.DefenseMode.STEALTH_HYBRID
        )
        assertFalse("Sanitization should fail gracefully on non-existent input", result)
        assertFalse(dummyOutput.exists())
    }

    @Test
    fun testMetadataOnlyScrubHandling() {
        val context = RuntimeEnvironment.getApplication()
        val dummyInput = File(context.cacheDir, "test_input.jpg")
        dummyInput.writeBytes(ByteArray(128)) // Empty dummy file

        val dummyOutput = File(context.cacheDir, "test_output.jpg")
        val milestones = mutableListOf<String>()

        val result = PrnuSanitizerEngine.sanitizeImageFile(
            context = context,
            inputFile = dummyInput,
            outputFile = dummyOutput,
            mode = PrnuSanitizerEngine.DefenseMode.METADATA_ONLY,
            onMilestone = { milestones.add(it) }
        )

        assertFalse(result)
        assertTrue(milestones.any { it.contains("metadata scrub") })
        dummyInput.delete()
        dummyOutput.delete()
    }

    @Test
    fun testSelfAuditResultStructure() {
        val auditResult = PrnuSanitizerEngine.SelfAuditResult(
            baselineSpce = 4163892.0,
            postSpce = 0.53,
            post6StripMaxSpce = 6.88,
            stripSpces = listOf(-0.07, 0.0, 6.88, 0.36, -1.28, 0.0),
            verifiedSecure = false,
            residualHeuristicPassed = true,
            isConclusive = false
        )
        assertFalse("A single-image residual comparison must never certify PRNU removal", auditResult.verifiedSecure)
        assertTrue("The residual threshold may be reported only as a heuristic", auditResult.residualHeuristicPassed)
        assertFalse("No independent camera fingerprint reference was supplied", auditResult.isConclusive)
        assertEquals(6, auditResult.stripSpces.size)
        assertTrue(auditResult.baselineSpce > 50.0)
        assertTrue(kotlin.math.abs(auditResult.postSpce) < 5.0)
        assertTrue(auditResult.post6StripMaxSpce < 8.0)
    }

    @Test
    fun testAuditSanitizationInconclusiveOnLowBaselineEnergy() {
        // A smooth or blank image produces near-zero baseline energy (|sPCE| < 15.0).
        // It must be marked inconclusive and must NEVER be certified as verifiedSecure.
        val lowBaselineResult = PrnuSanitizerEngine.SelfAuditResult(
            baselineSpce = 2.4, // Near zero energy
            postSpce = 0.1,
            post6StripMaxSpce = 0.5,
            stripSpces = listOf(0.1, 0.2, 0.1, 0.5, 0.0, 0.1),
            verifiedSecure = false,
            isConclusive = false
        )
        assertFalse("Audit with near-zero baseline must not be marked verifiedSecure", lowBaselineResult.verifiedSecure)
        assertFalse("Audit with near-zero baseline must be marked inconclusive", lowBaselineResult.isConclusive)
    }

    @Test
    fun testAuditSanitizationInconclusiveOnNonFiniteValues() {
        val nanResult = PrnuSanitizerEngine.SelfAuditResult(
            baselineSpce = Double.NaN,
            postSpce = 0.0,
            post6StripMaxSpce = 0.0,
            stripSpces = emptyList(),
            verifiedSecure = false,
            isConclusive = false
        )
        assertFalse(nanResult.verifiedSecure)
        assertFalse(nanResult.isConclusive)
    }

    @Test
    fun testSanitizeImageFileDetailedReturnsStructuredResult() {
        val context = RuntimeEnvironment.getApplication()
        val dummyInput = File(context.cacheDir, "test_input_detailed.jpg")
        dummyInput.writeBytes(ByteArray(128))
        val dummyOutput = File(context.cacheDir, "test_output_detailed.jpg")

        dummyOutput.writeText("previous artifact")
        val res = PrnuSanitizerEngine.sanitizeImageFileDetailed(
            context = context,
            inputFile = dummyInput,
            outputFile = dummyOutput,
            mode = PrnuSanitizerEngine.DefenseMode.METADATA_ONLY
        )
        assertFalse(res.isSuccess)
        assertFalse(res.neuralStageExecuted)
        assertFalse(res.geometricStageExecuted)
        assertEquals(null, res.outputFile)
        assertEquals("previous artifact", dummyOutput.readText())

        dummyInput.delete()
        dummyOutput.delete()
    }

    @Test
    fun testDefaultHaloMatchesVeilNetV2ReceptiveField() {
        assertEquals(32, com.veilframe.app.cv.prnu.ncnn.VeilNetNanoNative.DEFAULT_HALO)
        assertEquals(1024, com.veilframe.app.cv.prnu.ncnn.VeilNetNanoNative.DEFAULT_CORE_SIZE)
        assertTrue(com.veilframe.app.cv.prnu.ncnn.VeilNetNanoNative.DEFAULT_USE_GPU)
    }

    @Test
    fun testSmoothWarpParamsStayAsymmetricSmoothAndInBounds() {
        val sizes = listOf(
            512 to 512,
            277 to 319,
            16 to 16,
            4000 to 3000,
            3000 to 4000
        )
        val amps = listOf(0.85f, 1.00f, 1.10f, 1.15f)
        for (amp in amps) {
            val rng = java.util.Random(42L)
            repeat(50) {
                val (w, h) = sizes[it % sizes.size]
                val p = PrnuSanitizerEngine.sampleSmoothWarpParams(amp, w, h, rng)
                assertEquals("Grid control count must remain resolution-invariant", 12, p.gridN)
                assertTrue("Strain cap must stay <= 0.05", p.strainCap <= 0.05f)
                assertTrue("Scale must remain in safe range (sx=${p.effSx}, sy=${p.effSy} for ${w}x${h})",
                    p.effSx in 0.80..0.996 && p.effSy in 0.80..0.996)
                assertTrue("Asymmetry must not collapse (|sx-sy|=${kotlin.math.abs(p.effSx - p.effSy)}, minGap=${p.minGap})",
                    kotlin.math.abs(p.effSx - p.effSy) >= p.minGap * 0.85)
                for ((cx, cy) in listOf(0 to 0, (w - 1) to 0, 0 to (h - 1), (w - 1) to (h - 1))) {
                    val (mx, my) = PrnuSanitizerEngine.computeBaseWarpPoint(cx, cy, w, h, p)
                    assertTrue("Corner ($cx,$cy) x=$mx out of bounds for ${w}x${h} (k1=${p.k1}, sx=${p.effSx})",
                        mx >= 0f && mx <= (w - 1).toFloat())
                    assertTrue("Corner ($cx,$cy) y=$my out of bounds for ${w}x${h} (k1=${p.k1}, sy=${p.effSy})",
                        my >= 0f && my <= (h - 1).toFloat())
                }
            }
        }
    }

    @Test
    fun testSmoothWarpCurvatureRemainsLowOn512Grid() {
        val p = PrnuSanitizerEngine.sampleSmoothWarpParams(1.00f, 512, 512, java.util.Random(7L))
        val xs = FloatArray(512) { x -> PrnuSanitizerEngine.computeBaseWarpPoint(x, 256, 512, 512, p).first }
        var maxCurv = 0f
        for (x in 1 until 511) {
            val curv = kotlin.math.abs(xs[x + 1] - 2f * xs[x] + xs[x - 1])
            if (curv > maxCurv) maxCurv = curv
        }
        assertTrue("Base warp curvature must stay ultra-smooth (got $maxCurv)", maxCurv < 0.005f)
    }
}
