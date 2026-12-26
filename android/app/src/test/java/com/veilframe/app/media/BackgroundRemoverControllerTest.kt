package com.veilframe.app.media

import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.platform.ComposeView
import com.veilframe.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * Unit tests verifying:
 * 1. Dual model & Hybrid mode selection in BackgroundRemoverController (Compose state).
 * 2. Dynamic badge updates for bundled and downloadable neural models.
 * 3. RembgMode enum coverage.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackgroundRemoverControllerTest {

    private lateinit var activity: AppCompatActivity
    private lateinit var controller: BackgroundRemoverController
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        app.setTheme(R.style.Theme_VeilFrame)
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_VeilFrame)

        controller = BackgroundRemoverController(
            activity = activity,
            composeView = ComposeView(activity),
            scope = scope,
            onPickImageRequest = {},
            onExportPngRequest = { _, _ -> false },
            onNavigateBack = {},
        )
        controller.init()
    }

    @Test
    fun `test initial mode is HYBRID with appropriate badges`() {
        assertEquals(BackgroundRemoverController.RembgMode.HYBRID, controller.currentMode)
        assertEquals(BackgroundRemoverController.RembgMode.HYBRID, controller.uiState.mode)
        assertEquals("Hybrid (Auto)", controller.uiState.activeModelName)
        assertEquals("U²-Net-P only", controller.uiState.activeModelBadge)
    }

    @Test
    fun `test selecting U2Net mode updates state and badge`() {
        controller.selectMode(BackgroundRemoverController.RembgMode.U2NETP)

        assertEquals(BackgroundRemoverController.RembgMode.U2NETP, controller.currentMode)
        assertEquals(BackgroundRemoverController.RembgMode.U2NETP, controller.uiState.mode)
        assertEquals("U²-Net-P (Bundled)", controller.uiState.activeModelName)
        assertEquals("Ready (Bundled)", controller.uiState.activeModelBadge)
    }

    @Test
    fun `test selecting MODNet mode updates state and badge`() {
        controller.selectMode(BackgroundRemoverController.RembgMode.MODNET)

        assertEquals(BackgroundRemoverController.RembgMode.MODNET, controller.currentMode)
        assertEquals(BackgroundRemoverController.RembgMode.MODNET, controller.uiState.mode)
        assertEquals("MODNet (HD Portrait)", controller.uiState.activeModelName)
    }

    @Test
    fun `test switching back to Hybrid mode from MODNet`() {
        controller.selectMode(BackgroundRemoverController.RembgMode.MODNET)
        assertEquals(BackgroundRemoverController.RembgMode.MODNET, controller.currentMode)

        controller.selectMode(BackgroundRemoverController.RembgMode.HYBRID)
        assertEquals(BackgroundRemoverController.RembgMode.HYBRID, controller.currentMode)
        assertEquals("Hybrid (Auto)", controller.uiState.activeModelName)
        assertEquals("U²-Net-P only", controller.uiState.activeModelBadge)
    }

    @Test
    fun `test RembgMode enum covers all required modes`() {
        val modes = BackgroundRemoverController.RembgMode.values()
        assertEquals(4, modes.size)
        assertNotNull(BackgroundRemoverController.RembgMode.valueOf("HYBRID"))
        assertNotNull(BackgroundRemoverController.RembgMode.valueOf("U2NETP"))
        assertNotNull(BackgroundRemoverController.RembgMode.valueOf("MODNET"))
        assertNotNull(BackgroundRemoverController.RembgMode.valueOf("LIFT_AND_SHIFT"))
    }
}
