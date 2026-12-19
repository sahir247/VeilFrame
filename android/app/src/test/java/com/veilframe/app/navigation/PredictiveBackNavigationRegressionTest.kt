package com.veilframe.app.navigation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.veilframe.app.R
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.ui.motion.ExpressiveMotion
import com.veilframe.app.workspace.SecondaryWorkspace
import com.veilframe.app.workspace.WorkspaceHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil

/**
 * Comprehensive regression suite verifying VeilFrame's redesigned horizontal edge-reveal
 * predictive back navigation across geometry, state machine lifecycle, nested routes,
 * theme/AMOLED opacity, special camera/video surfaces, reduced motion, and pixel-level output.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
class PredictiveBackNavigationRegressionTest {

    private lateinit var activity: AppCompatActivity
    private lateinit var binding: ActivityMainBinding
    private lateinit var workspaceHost: WorkspaceHost
    private lateinit var navController: MainNavigationController
    private var previousAnimatorScale: Float = 1.0f
    private val modeEvents = mutableListOf<String>()

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        previousAnimatorScale = Settings.Global.getFloat(
            app.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1.0f
        )
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)

        activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_VeilFrame)
        binding = ActivityMainBinding.inflate(LayoutInflater.from(activity))
        activity.setContentView(binding.root)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        binding.rootCoordinator.measure(widthSpec, heightSpec)
        binding.rootCoordinator.layout(0, 0, 1080, 1920)

        workspaceHost = WorkspaceHost(binding)
        navController = MainNavigationController(
            activity = activity,
            binding = binding,
            workspaceHost = workspaceHost,
            onSaveActiveToolState = { modeEvents.add("save") },
            onPauseVideoPlayback = {},
            onHomeScreenEntered = {},
            onMarkdownBackPressed = { false },
            onLibraryScreenEntered = {}
        ).apply { init() }
        navController.showHomeScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        navController.onDestroy()
        Settings.Global.putFloat(
            RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            previousAnimatorScale
        )
    }

    @Test
    fun outgoingLegacyControlsAreSavedBeforeReplacementModeConfiguration() {
        navController.showToolScreen { modeEvents.add("first") }
        modeEvents.clear()
        navController.showToolScreen { modeEvents.add("second") }
        assertEquals(listOf("save", "second"), modeEvents)
    }

    @Test
    fun savedNavigationHistoryRestoresNestedBackChain() {
        navController.showPdfStudioScreen()
        val history = NavigationHistory(ScreenState.PDF_STUDIO, ScreenState.TOOLS,
            ScreenState.TOOLS, listOf(ScreenState.TOOLS))
        navController.restoreHistory(NavigationHistory.decode(history.encode())!!)
        assertEquals(history, navController.saveHistory())
        navController.navigateBackFromWorkspace()
        assertEquals(ScreenState.TOOLS, navController.currentScreen)
        assertTrue(navController.getBackStackForTesting().isEmpty())
    }

    private fun backEvent(progress: Float, edge: Int): BackEventCompat =
        BackEventCompat(0f, 0f, progress, edge)

    @Test
    fun `left swipe at 0 percent exposes zero destination pixels and 50 percent reveals left strip only`() {
        navController.showToolsScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val pdfRoot = workspaceHost.pdfStudioRoot!!
        val toolsRoot = binding.layoutToolsCatalogue.scrollToolsCatalogue

        val toolsH = toolsRoot.height.takeIf { it > 0 } ?: 1920
        val appBarH = binding.appBarLayout.height.takeIf { it > 0 } ?: 1920

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        val zeroSession = navController.getActiveBackSession()!!
        assertEquals(TransitionState.PREVIEWING, navController.getTransitionState())
        assertEquals(0f, pdfRoot.translationX, 0.01f)
        assertEquals(1f, pdfRoot.scaleX, 0.001f)
        assertEquals(1f, pdfRoot.scaleY, 0.001f)
        assertEquals(1f, pdfRoot.alpha, 0.001f)
        assertFalse(pdfRoot.clipToOutline)
        assertEquals(Rect(0, 0, 0, toolsH), toolsRoot.clipBounds)

        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_LEFT))
        val d = zeroSession.displacement
        assertTrue("50% swipe must displace outgoing positively, got $d", d > 0f)
        assertEquals(d, pdfRoot.translationX, 0.01f)
        assertEquals(0f, pdfRoot.translationY, 0.01f)
        assertEquals(1f, pdfRoot.scaleX, 0.001f)
        assertEquals(1f, pdfRoot.scaleY, 0.001f)
        assertEquals(1f, pdfRoot.alpha, 0.001f)
        assertEquals(0f, toolsRoot.translationX, 0.01f)
        assertEquals(1f, toolsRoot.scaleX, 0.001f)
        assertEquals(1f, toolsRoot.alpha, 0.001f)
        assertEquals(Rect(0, 0, ceil(d.toDouble()).toInt(), toolsH), toolsRoot.clipBounds)
        assertTrue("Tools header chrome must appear inside reveal strip", binding.appBarLayout.isVisible)
        assertEquals(Rect(0, 0, ceil(d.toDouble()).toInt(), appBarH), binding.appBarLayout.clipBounds)
    }

    @Test
    fun `right swipe at 50 percent mirrors left edge reveal strictly along right boundary`() {
        navController.showToolsScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val pdfRoot = workspaceHost.pdfStudioRoot!!
        val toolsRoot = binding.layoutToolsCatalogue.scrollToolsCatalogue

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_RIGHT))
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_RIGHT))

        val session = navController.getActiveBackSession()!!
        val d = session.displacement
        assertTrue(d > 0f)
        assertEquals(-d, pdfRoot.translationX, 0.01f)
        assertEquals(1f, pdfRoot.scaleX, 0.001f)
        assertEquals(1f, pdfRoot.scaleY, 0.001f)
        assertEquals(1f, pdfRoot.alpha, 0.001f)

        val viewportW = binding.rootCoordinator.width.takeIf { it > 0 } ?: 1080
        val toolsH = toolsRoot.height.takeIf { it > 0 } ?: 1920
        val navH = binding.bottomNavigation.height.takeIf { it > 0 } ?: 1920
        val expectedLeft = viewportW - ceil(d.toDouble()).toInt()
        assertEquals(Rect(expectedLeft, 0, viewportW, toolsH), toolsRoot.clipBounds)
        assertEquals(Rect(expectedLeft, 0, viewportW, navH), binding.bottomNavigation.clipBounds)
    }

    @Test
    fun `gesture reversal from 80 to 30 percent contracts reveal boundary cleanly`() {
        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val toolsRoot = binding.layoutToolsCatalogue.scrollToolsCatalogue

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackProgressed(backEvent(0.8f, BackEventCompat.EDGE_LEFT))
        val highRight = toolsRoot.clipBounds!!.right

        navController.backCallback.handleOnBackProgressed(backEvent(0.3f, BackEventCompat.EDGE_LEFT))
        val lowRight = toolsRoot.clipBounds!!.right

        assertTrue("Reversal must contract reveal width ($lowRight < $highRight)", lowRight < highRight)
        assertTrue(lowRight > 0)
    }

    @Test
    fun `cancel at 90 percent restores outgoing page, hides destination, and preserves stack`() {
        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val pdfRoot = workspaceHost.pdfStudioRoot!!
        val toolsRoot = binding.layoutToolsCatalogue.scrollToolsCatalogue
        val stackBefore = navController.getBackStackForTesting()

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackProgressed(backEvent(0.9f, BackEventCompat.EDGE_LEFT))
        assertTrue(pdfRoot.translationX > 0f)
        assertTrue(toolsRoot.isVisible)

        navController.backCallback.handleOnBackCancelled()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(TransitionState.IDLE, navController.getTransitionState())
        assertEquals(ScreenState.PDF_STUDIO, navController.currentScreen)
        assertEquals(stackBefore, navController.getBackStackForTesting())
        assertEquals(0f, pdfRoot.translationX, 0.01f)
        assertEquals(0f, pdfRoot.translationZ, 0.01f)
        assertTrue(pdfRoot.isVisible)
        assertFalse(toolsRoot.isVisible)
        assertNull(toolsRoot.clipBounds)
        assertFalse(binding.appBarLayout.isVisible)
        assertFalse(binding.bottomNavigation.isVisible)
    }

    @Test
    fun `commit at low progress continues smoothly without resetting to zero`() {
        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val pdfRoot = workspaceHost.pdfStudioRoot!!
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackProgressed(backEvent(0.15f, BackEventCompat.EDGE_LEFT))
        val previewDisplacement = pdfRoot.translationX
        assertTrue(previewDisplacement > 0f)

        navController.backCallback.handleOnBackPressed()
        // Immediately upon commit start, transition state is COMMITTING and displacement did NOT jump back to 0.
        assertEquals(TransitionState.COMMITTING, navController.getTransitionState())
        assertEquals(previewDisplacement, navController.getActiveBackSession()!!.displacement, 0.01f)
        assertEquals(previewDisplacement, pdfRoot.translationX, 0.01f)

        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(TransitionState.IDLE, navController.getTransitionState())
        assertEquals(ScreenState.TOOLS, navController.currentScreen)
        assertFalse(pdfRoot.isVisible)
        assertTrue(binding.layoutToolsCatalogue.scrollToolsCatalogue.isVisible)
        assertNull(binding.layoutToolsCatalogue.scrollToolsCatalogue.clipBounds)
    }

    @Test
    fun `nested PDF back chain traverses Watermark to PdfStudio to Tools to Home cleanly`() {
        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        navController.showPdfWatermarkScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(ScreenState.PDF_WATERMARK, navController.currentScreen)

        // 1. Watermark -> PDF Studio
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        assertEquals(ScreenState.PDF_STUDIO, navController.getActiveBackSession()!!.destinationScreen)
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackPressed()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ScreenState.PDF_STUDIO, navController.currentScreen)

        // 2. PDF Studio -> Tools
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        assertEquals(ScreenState.TOOLS, navController.getActiveBackSession()!!.destinationScreen)
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackPressed()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ScreenState.TOOLS, navController.currentScreen)
        assertTrue(navController.backCallback.isEnabled)

        // 3. Tools -> Home
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        assertEquals(ScreenState.HOME, navController.getActiveBackSession()!!.destinationScreen)
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackPressed()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ScreenState.HOME, navController.currentScreen)
        assertFalse("Root HOME must relinquish back callback to Android OS", navController.backCallback.isEnabled)
    }

    @Test
    fun `rapid repeated back gestures serialize atomically without stale screen corruption`() {
        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        navController.showPdfWatermarkScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Gesture 1 starts and commits (enters COMMITTING animation)
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackProgressed(backEvent(0.4f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackPressed()
        assertEquals(TransitionState.COMMITTING, navController.getTransitionState())

        // Immediately start Gesture 2 BEFORE Gesture 1 animator finishes
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        assertEquals("Gesture 2 must finalize Gesture 1 to PDF_STUDIO", ScreenState.PDF_STUDIO, navController.currentScreen)
        assertEquals("Gesture 2 must now target TOOLS", ScreenState.TOOLS, navController.getActiveBackSession()!!.destinationScreen)
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackPressed()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(ScreenState.TOOLS, navController.currentScreen)
        assertTrue(binding.layoutToolsCatalogue.scrollToolsCatalogue.isVisible)
        assertFalse(workspaceHost.pdfStudioRoot!!.isVisible)
        assertFalse(workspaceHost.pdfWatermarkRoot!!.isVisible)
    }

    @Test
    fun `exit confirmation prompt avoids workspace preview and never freezes transformed views`() {
        navController.showToolsScreen()
        navController.showMotionLabScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val motionRoot = workspaceHost.motionLabRoot!!
        val coordinator = PredictiveBackCoordinator(activity, binding)
        coordinator.onBackStarted(
            backEvent = backEvent(0f, BackEventCompat.EDGE_LEFT),
            action = BackAction.RequestExitConfirmation(ScreenState.MOTION_LAB),
            sourceScreen = ScreenState.MOTION_LAB,
            outgoingSurface = motionRoot,
            prepareDestinationSurface = { binding.layoutToolsCatalogue.scrollToolsCatalogue },
            resolveChrome = { _, _ -> ChromeSurfaceBinding() },
            stackVersion = 1L,
            commitOnFinish = {}
        )

        assertEquals(TransitionState.AWAITING_CONFIRMATION, coordinator.currentState)
        coordinator.onBackProgressed(backEvent(0.8f, BackEventCompat.EDGE_LEFT))
        assertEquals(0f, motionRoot.translationX, 0.01f)
        assertFalse(binding.layoutToolsCatalogue.scrollToolsCatalogue.isVisible)

        var dialogTriggered = false
        coordinator.onBackPressed(
            requiresExitConfirmationNow = { true },
            onExecuteSettingsClose = {},
            onExecuteInnerTool = {},
            onExecuteMarkdownBack = {},
            onExecuteConfirmationDialog = { dialogTriggered = true },
            onFallbackStandardBack = {}
        )
        assertTrue(dialogTriggered)
        assertEquals(TransitionState.IDLE, coordinator.currentState)
        assertEquals(0f, motionRoot.translationX, 0.01f)
    }

    @Test
    fun `camera and active video surfaces fall back safely without edge-clipping preview`() {
        val scannerHost = LinearLayout(activity)
        val surfaceView = SurfaceView(activity).apply { visibility = View.VISIBLE }
        scannerHost.addView(surfaceView)
        assertTrue(
            "Visible SurfaceView must trigger ordinary-back fallback",
            WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(scannerHost)
        )

        val videoHost = FrameLayout(activity)
        val textureView = TextureView(activity).apply { visibility = View.VISIBLE }
        videoHost.addView(textureView)
        assertTrue(
            "Visible active TextureView must trigger safe fallback",
            WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(videoHost)
        )

        textureView.visibility = View.GONE
        assertFalse(
            "Hidden TextureView when no video is playing allows normal edge reveal",
            WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(videoHost)
        )

        navController.showToolsScreen()
        navController.showVideoStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        binding.layoutVideoStudio.videoTextureView.visibility = View.VISIBLE

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        val videoSession = navController.getActiveBackSession()!!
        assertFalse(
            "Active video playback surface must disable edge-reveal split preview",
            videoSession.isEdgeRevealSupported
        )
        navController.backCallback.handleOnBackProgressed(backEvent(0.6f, BackEventCompat.EDGE_LEFT))
        assertEquals(0f, binding.layoutVideoStudio.root.translationX, 0.01f)
        assertFalse(binding.layoutToolsCatalogue.scrollToolsCatalogue.isVisible)
    }

    @Test
    fun `reduced motion disables swipe slide preview and navigates immediately`() {
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertTrue(ExpressiveMotion.isReducedMotion(activity))

        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val pdfRoot = workspaceHost.pdfStudioRoot!!
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        assertFalse(navController.getActiveBackSession()!!.isEdgeRevealSupported)
        navController.backCallback.handleOnBackProgressed(backEvent(0.75f, BackEventCompat.EDGE_LEFT))
        assertEquals(0f, pdfRoot.translationX, 0.01f)

        navController.backCallback.handleOnBackPressed()
        assertEquals(ScreenState.TOOLS, navController.currentScreen)
        assertTrue(binding.layoutToolsCatalogue.scrollToolsCatalogue.isVisible)
        assertFalse(pdfRoot.isVisible)
    }

    @Test
    fun `activity destruction clears active sessions and animators cleanly`() {
        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackPressed()
        assertEquals(TransitionState.COMMITTING, navController.getTransitionState())

        navController.onDestroy()
        assertEquals(TransitionState.IDLE, navController.getTransitionState())
        assertNull(navController.getActiveBackSession())
    }

    @Test
    fun `rapid gesture interrupting CANCELLING restores first and previews second cleanly`() {
        navController.showToolsScreen()
        navController.showPdfStudioScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Start gesture 1 and cancel (enters CANCELLING animator)
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackProgressed(backEvent(0.8f, BackEventCompat.EDGE_LEFT))
        navController.backCallback.handleOnBackCancelled()
        assertEquals(TransitionState.CANCELLING, navController.getTransitionState())

        // Interrupt mid-cancel with a fresh gesture
        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_RIGHT))
        assertEquals(TransitionState.PREVIEWING, navController.getTransitionState())
        assertEquals(ScreenState.PDF_STUDIO, navController.currentScreen)
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_RIGHT))
        assertTrue(workspaceHost.pdfStudioRoot!!.translationX < 0f)
    }

    @Test
    fun `same physical root substate avoids placing view above itself`() {
        navController.showDocumentScannerScreen(ScreenState.DOCUMENT_SCANNER_ENTRY)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        navController.showDocumentScannerScreen(ScreenState.DOCUMENT_SCANNER_PAGES)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        val session = navController.getActiveBackSession()!!
        assertFalse(
            "Same physical root substate must never preview view above itself",
            session.isEdgeRevealSupported
        )
        navController.backCallback.handleOnBackProgressed(backEvent(0.6f, BackEventCompat.EDGE_LEFT))
        assertEquals(0f, workspaceHost.docScannerRoot!!.translationX, 0.01f)
    }

    @Test
    fun `settings overlay predictive back previews and cancels without altering workspace`() {
        navController.showToolsScreen()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        binding.scrimSettings.visibility = View.VISIBLE
        binding.containerSettings.visibility = View.VISIBLE
        navController.updateBackCallbackState()

        navController.backCallback.handleOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
        assertEquals(BackAction.CloseSettings, navController.getActiveBackSession()!!.action)
        navController.backCallback.handleOnBackProgressed(backEvent(0.5f, BackEventCompat.EDGE_LEFT))
        assertTrue(binding.containerSettings.translationX > 0f)
        assertEquals(1f, binding.containerSettings.scaleX, 0.001f)
        assertEquals(1f, binding.containerSettings.alpha, 0.001f)

        navController.backCallback.handleOnBackCancelled()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(binding.containerSettings.isVisible)
        assertTrue(binding.scrimSettings.isVisible)
        assertEquals(ScreenState.TOOLS, navController.currentScreen)
    }

    @Test
    @Config(qualifiers = "notnight")
    fun `Light theme enforces opaque backgrounds across all eager and secondary workspaces`() {
        val lightContext: Context = ContextThemeWrapper(activity, R.style.Theme_VeilFrame)
        val lightBinding = ActivityMainBinding.inflate(LayoutInflater.from(lightContext))
        val lightHost = WorkspaceHost(lightBinding)

        val eagerRoots = listOf(
            lightBinding.layoutHomeDashboard.scrollHome,
            lightBinding.layoutToolsCatalogue.scrollToolsCatalogue,
            lightBinding.layoutLibrary.scrollLibrary,
            lightBinding.layoutToolWorkflow.scrollTool,
            lightBinding.layoutImageStudio.root,
            lightBinding.layoutVideoStudio.root,
            lightBinding.layoutMarkdownViewer.layoutMarkdownRoot,
            lightBinding.layoutImageQuality.layoutImageQualityRoot
        )
        eagerRoots.forEach { view ->
            val bg = view.background
            assertNotNull("Light workspace ${view.id} must have opaque background", bg)
            assertTrue(bg is ColorDrawable && Color.alpha(bg.color) == 255)
        }
        SecondaryWorkspace.values().forEach { ws ->
            val root = lightHost.prepareForPreview(ws)
            val bg = root.background
            assertNotNull("Light secondary workspace $ws must have opaque background", bg)
            assertTrue(bg is ColorDrawable && Color.alpha(bg.color) == 255)
        }
    }

    @Test
    @Config(qualifiers = "night")
    fun `AMOLED theme enforces opaque solid black backgrounds across all workspaces`() {
        val amoledContext: Context = ContextThemeWrapper(activity, R.style.Theme_VeilFrame).apply {
            theme.applyStyle(R.style.ThemeOverlay_VeilFrame_Amoled, true)
        }
        val amoledBinding = ActivityMainBinding.inflate(LayoutInflater.from(amoledContext))
        val amoledHost = WorkspaceHost(amoledBinding)

        val eagerRoots = listOf(
            amoledBinding.layoutHomeDashboard.scrollHome,
            amoledBinding.layoutToolsCatalogue.scrollToolsCatalogue,
            amoledBinding.layoutLibrary.scrollLibrary,
            amoledBinding.layoutToolWorkflow.scrollTool,
            amoledBinding.layoutImageStudio.root,
            amoledBinding.layoutVideoStudio.root,
            amoledBinding.layoutMarkdownViewer.layoutMarkdownRoot,
            amoledBinding.layoutImageQuality.layoutImageQualityRoot
        )
        eagerRoots.forEach { view ->
            val bg = view.background
            assertNotNull("Workspace ${view.id} must have opaque background", bg)
            assertTrue(
                "Workspace ${view.id} in AMOLED mode must be solid black",
                bg is ColorDrawable && Color.alpha(bg.color) == 255 && bg.color == Color.BLACK
            )
        }

        SecondaryWorkspace.values().forEach { ws ->
            val root = amoledHost.prepareForPreview(ws)
            val bg = root.background
            assertNotNull("Secondary workspace $ws must have opaque background", bg)
            assertTrue(
                "Secondary workspace $ws in AMOLED mode must be solid black",
                bg is ColorDrawable && Color.alpha(bg.color) == 255 && bg.color == Color.BLACK
            )
        }
    }

    @Test
    fun `pixel-level edge reveal isolates destination strictly inside vacated strip across both edges`() {
        val width = 400
        val height = 240
        val container = FrameLayout(activity)

        // Destination: vivid GREEN background with vertical-spanning RED header/card markers
        val destination = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.GREEN)
            addView(TextView(activity).apply {
                text = "DESTINATION"
                setBackgroundColor(Color.RED)
                setTextColor(Color.RED)
                layoutParams = LinearLayout.LayoutParams(width, height / 3)
            })
            addView(View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(width, height / 3)
            })
            addView(View(activity).apply {
                setBackgroundColor(Color.RED)
                layoutParams = LinearLayout.LayoutParams(width, height / 3)
            })
        }

        // Foreground: solid BLUE canvas with centered WHITE card (both Blue channel = 255)
        // Destination uses GREEN/RED (Blue channel = 0), making any subpixel blend immediately detectable.
        val outgoing = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLUE)
            addView(View(activity).apply {
                setBackgroundColor(Color.WHITE)
                layoutParams = FrameLayout.LayoutParams(width - 80, height - 80).apply {
                    leftMargin = 40
                    topMargin = 40
                }
            })
        }

        container.addView(destination, FrameLayout.LayoutParams(width, height))
        container.addView(outgoing, FrameLayout.LayoutParams(width, height))
        container.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        container.layout(0, 0, width, height)

        val progressValues = listOf(0f, 0.25f, 0.50f, 0.75f, 0.90f)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val sampleRows = listOf(10, height / 2, height - 10)

        for (edge in listOf(BackEdge.LEFT, BackEdge.RIGHT)) {
            val session = BackSession(
                id = 1L,
                generation = 1L,
                action = BackAction.WorkspacePop(ScreenState.TOOLS),
                sourceScreen = ScreenState.PDF_STUDIO,
                destinationScreen = ScreenState.TOOLS,
                outgoingSurface = outgoing,
                destinationSurface = destination,
                chrome = ChromeSurfaceBinding(),
                edge = edge,
                viewportWidth = width.toFloat(),
                viewportHeight = height.toFloat(),
                stackVersion = 1L,
                isEdgeRevealSupported = true,
                snapshots = emptyMap(),
                state = TransitionState.PREVIEWING
            )
            WorkspaceSurfaceRenderer.prepareSessionSurfaces(session)

            for (progress in progressValues) {
                val displacement = WorkspaceSurfaceRenderer.computeDisplacement(progress, width.toFloat())
                WorkspaceSurfaceRenderer.renderDisplacement(session, displacement, container)

                bitmap.eraseColor(Color.BLACK)
                val canvas = Canvas(bitmap)
                container.draw(canvas)

                val revealedPx = kotlin.math.floor(displacement.toDouble()).toInt()
                if (revealedPx == 0) {
                    // 0% progress: ZERO destination pixels allowed anywhere
                    for (y in sampleRows) {
                        for (x in 0 until width) {
                            val px = bitmap.getPixel(x, y)
                            assertTrue(
                                "0% progress must never expose destination pixel at ($x,$y): #${Integer.toHexString(px)}",
                                Color.alpha(px) == 255 && Color.blue(px) >= 250
                            )
                        }
                    }
                } else {
                    for (y in sampleRows) {
                        if (edge == BackEdge.LEFT) {
                            for (x in 0 until (revealedPx - 1).coerceAtLeast(0)) {
                                val px = bitmap.getPixel(x, y)
                                assertTrue(
                                    "LEFT reveal [$x,$y] progress=$progress must be destination (GREEN/RED, B=0), was #${Integer.toHexString(px)}",
                                    Color.blue(px) == 0 && (px == Color.GREEN || px == Color.RED)
                                )
                            }
                            for (x in (revealedPx + 2).coerceAtMost(width) until width) {
                                val px = bitmap.getPixel(x, y)
                                assertTrue(
                                    "LEFT foreground [$x,$y] progress=$progress must remain foreground (BLUE/WHITE, B>=250), was #${Integer.toHexString(px)}",
                                    Color.alpha(px) == 255 && Color.blue(px) >= 250
                                )
                            }
                        } else {
                            val rightStart = width - revealedPx
                            for (x in 0 until (rightStart - 2).coerceAtLeast(0)) {
                                val px = bitmap.getPixel(x, y)
                                assertTrue(
                                    "RIGHT foreground [$x,$y] progress=$progress must remain foreground (BLUE/WHITE, B>=250), was #${Integer.toHexString(px)}",
                                    Color.alpha(px) == 255 && Color.blue(px) >= 250
                                )
                            }
                            for (x in (rightStart + 1).coerceAtMost(width) until width) {
                                val px = bitmap.getPixel(x, y)
                                assertTrue(
                                    "RIGHT reveal [$x,$y] progress=$progress must be destination (GREEN/RED, B=0), was #${Integer.toHexString(px)}",
                                    Color.blue(px) == 0 && (px == Color.GREEN || px == Color.RED)
                                )
                            }
                        }
                    }
                }
            }
        }
        bitmap.recycle()
    }
}
