package com.veilframe.app.qr.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.decoder.DecodeResult
import com.veilframe.app.qr.model.BackgroundStyle
import com.veilframe.app.qr.model.ErrorCorrectionChoice
import com.veilframe.app.qr.model.FinderStyle
import com.veilframe.app.qr.model.GradientType
import com.veilframe.app.qr.model.ModuleFill
import com.veilframe.app.qr.validation.ContrastReport
import com.veilframe.app.qr.validation.FinderIntegrityReport
import com.veilframe.app.qr.validation.LogoOcclusionReport
import com.veilframe.app.qr.validation.QuietZoneReport
import com.veilframe.app.qr.validation.RepairReason
import com.veilframe.app.qr.validation.ScanabilityReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class QrAuditRegressionTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun leavingAsciiImageClearsSelectedSourceAndGatesBackgroundAndBackdrop() {
        val vm = QrStudioViewModel(RuntimeEnvironment.getApplication())
        val asciiSrc = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val bgPhoto = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try {
            vm.updateStyle(QrStyle.IMAGE_RESAMPLE, ascii = true, image = true)
            vm.updateSourceImage(asciiSrc)
            vm.updateBackgroundImage(bgPhoto)
            assertSame(asciiSrc, vm.state.value.sourceImage)

            val asciiDesign = vm.buildDesignFromState(vm.state.value, isPreview = false)
            assertNull("ASCII style must not leak background image", asciiDesign.backgroundImage)
            assertNull("ASCII style must not leak backdrop image", asciiDesign.backdropStyle.image)
            assertNull("ASCII style must not leak resample backdrop", asciiDesign.resampleStyle.backdropBitmap)

            vm.updateStyle(QrStyle.BASIC)
            assertNull("Leaving ASCII Image must clear sourceImage", vm.state.value.sourceImage)
            assertTrue(vm.state.value.animatedFrames.isEmpty())
            assertNull(vm.animatedSourceUri)

            val basicDesign = vm.buildDesignFromState(vm.state.value, isPreview = false)
            assertNull("BASIC must not reuse backgroundImage as backdropStyle.image", basicDesign.backdropStyle.image)
            assertNull("BASIC must not receive imageSource.source", basicDesign.imageSource.source)
        } finally {
            vm.terminateSession()
        }
    }

    @Test
    fun gradientTypeNoneProducesSolidModuleFillEvenWhenColorsAreSet() {
        val vm = QrStudioViewModel(RuntimeEnvironment.getApplication())
        try {
            vm.updateGradient(Color.BLUE, Color.RED, GradientType.LINEAR)
            assertEquals(ModuleFill.LINEAR_GRADIENT, vm.buildDesignFromState(vm.state.value).moduleStyle.fill)

            vm.updateGradient(Color.BLUE, Color.RED, GradientType.NONE)
            assertEquals(ModuleFill.SOLID, vm.buildDesignFromState(vm.state.value).moduleStyle.fill)
        } finally {
            vm.terminateSession()
        }
    }

    @Test
    fun imagePresetsSyncDataScale() {
        val vm = QrStudioViewModel(RuntimeEnvironment.getApplication())
        try {
            vm.updateStyle(QrStyle.IMAGE)
            vm.applyImageReferencePreset()
            assertEquals(0.35f, vm.state.value.dataScale, 0.0001f)
            vm.applyImageStandardEfDefaults()
            assertEquals(1.0f, vm.state.value.dataScale, 0.0001f)
        } finally {
            vm.terminateSession()
        }
    }

    @Test
    fun autoRepairAndUndoSyncAllMutatedDesignFields() {
        val vm = QrStudioViewModel(RuntimeEnvironment.getApplication())
        try {
            vm.updateContent("https://example.com")
            vm.updateStyle(QrStyle.BASIC)
            vm.updateErrorCorrection(ErrorCorrectionChoice.L)
            vm.updateQuietZone(0)
            vm.updateForeground(0xFFCCCCCC.toInt())
            vm.updateBackground(0xFFFFFFFF.toInt())
            vm.updateFinderStyle(FinderStyle.CIRCLE)

            val originalDesign = vm.buildDesignFromState(vm.state.value, isPreview = false)
            val report = ScanabilityReport(
                isScanReady = false,
                quietZone = QuietZoneReport(hasFourModuleMargin = false, quietZoneModules = 0),
                contrast = ContrastReport(
                    meanDarkLuminance = 0.6f,
                    p90DarkLuminance = 0.65f,
                    meanLightLuminance = 1.0f,
                    p10LightLuminance = 0.95f,
                    separation = 0.35f,
                    isContrastAdequate = false,
                ),
                finders = FinderIntegrityReport(findersIntact = false, separatorsClear = false),
                logo = LogoOcclusionReport(
                    hasProtectedOverlap = false,
                    affectedDataModules = 0,
                    affectedDataFraction = 0f,
                    isWithinErrorCorrectionCapacity = true,
                ),
                decodeResult = DecodeResult(success = false, error = "low contrast"),
                errorCorrection = ErrorCorrectionLevel.L,
                warnings = listOf("Low contrast", "Missing quiet zone"),
                repairSuggestions = listOf(
                    RepairReason.INCREASE_CONTRAST,
                    RepairReason.RESTORE_QUIET_ZONE,
                    RepairReason.RESTORE_FINDER_GEOMETRY,
                ),
            )
            val field = QrStudioViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val flow = field.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<QrStudioViewModel.UiState>
            flow.value = flow.value.copy(design = originalDesign, scanabilityReport = report)

            val beforeFg = vm.state.value.foreground
            vm.autoRepair()

            val repairedState = vm.state.value
            assertNotEquals("Foreground must update in UiState", beforeFg, repairedState.foreground)
            assertTrue("Quiet zone must be repaired in UiState", (repairedState.quietZoneChoice ?: 0) >= 2)
            assertNotEquals("Finder style must be repaired in UiState", FinderStyle.CIRCLE, repairedState.finderStyle)

            vm.undoAutoRepair()
            val undoneState = vm.state.value
            assertEquals(beforeFg, undoneState.foreground)
            assertEquals(0, undoneState.quietZoneChoice)
            assertEquals(FinderStyle.CIRCLE, undoneState.finderStyle)
            assertEquals(ErrorCorrectionChoice.L, undoneState.ecChoice)
            assertTrue(originalDesign.background is BackgroundStyle.Solid)
        } finally {
            vm.terminateSession()
        }
    }
}
