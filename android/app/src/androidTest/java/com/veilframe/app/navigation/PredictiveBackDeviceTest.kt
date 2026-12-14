package com.veilframe.app.navigation

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.activity.BackEventCompat
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.ui.motion.ExpressiveMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Physical-device hardware RenderNode + Window [PixelCopy] validation for VeilFrame's
 * horizontal edge-reveal predictive back navigation.
 */
@RunWith(AndroidJUnit4::class)
class PredictiveBackDeviceTest {

    private fun captureWindowBitmap(activity: Activity, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var copyResult = PixelCopy.ERROR_UNKNOWN
        PixelCopy.request(
            activity.window,
            bitmap,
            { result ->
                copyResult = result
                latch.countDown()
            },
            Handler(Looper.getMainLooper())
        )
        assertTrue("PixelCopy timed out", latch.await(5, TimeUnit.SECONDS))
        assertEquals("PixelCopy failed with code $copyResult", PixelCopy.SUCCESS, copyResult)
        return bitmap
    }

    private fun waitFrames(activity: Activity, frames: Int = 3) {
        val latch = CountDownLatch(frames)
        val mainHandler = Handler(Looper.getMainLooper())
        fun step(remaining: Int) {
            if (remaining <= 0) {
                while (latch.count > 0) latch.countDown()
                return
            }
            activity.window.decorView.post {
                latch.countDown()
                mainHandler.post { step(remaining - 1) }
            }
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            step(frames)
        }
        assertTrue("Timed out waiting for rendered frames", latch.await(5, TimeUnit.SECONDS))
    }

    private fun saveDebugScreenshot(activity: Activity, name: String, bitmap: Bitmap) {
        runCatching {
            val dir = activity.getExternalFilesDir(null)?.also { it.mkdirs() } ?: activity.cacheDir
            val out = File(dir, name)
            FileOutputStream(out).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        }
    }

    @Test
    fun libraryHeaderInflatesWithLayoutManagerOnActivityStartup() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val library = activity.navigationController.getActiveViewForScreen(ScreenState.LIBRARY)
                    as androidx.recyclerview.widget.RecyclerView
                assertTrue(library.layoutManager is androidx.recyclerview.widget.LinearLayoutManager)
                val adapter = library.adapter as androidx.recyclerview.widget.ConcatAdapter
                assertEquals(1, adapter.adapters.first().itemCount)
                val holder = adapter.createViewHolder(library, adapter.getItemViewType(0))
                assertTrue(holder.itemView.layoutParams is androidx.recyclerview.widget.RecyclerView.LayoutParams)
                activity.navigationController.showLibraryScreen()
                assertTrue(library.isVisible)
            }
        }
    }

    @Test
    fun hardwareWindowPixelCopyVerifiesEdgeOnlyRevealZeroBleedAndContinuity() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var viewportW = 0
            var viewportH = 0

            scenario.onActivity { activity ->
                activity.navigationController.showToolsScreen()
            }
            waitFrames(scenario.let {
                lateinit var act: MainActivity
                it.onActivity { a -> act = a }
                act
            }, frames = 4)
            lateinit var mainAct: MainActivity
            scenario.onActivity { activity -> mainAct = activity }

            val toolsW = mainAct.window.decorView.width
            val toolsH = mainAct.window.decorView.height
            val toolsBaseline = captureWindowBitmap(mainAct, toolsW, toolsH)
            saveDebugScreenshot(mainAct, "pb_device_tools_baseline.png", toolsBaseline)

            scenario.onActivity { activity ->
                activity.openPdfStudio()
            }
            // Wait for 240ms forward push animation to complete fully before capturing baseline.
            Thread.sleep(400)
            waitFrames(mainAct, frames = 4)

            scenario.onActivity { activity ->
                val pdfView = activity.navigationController.getActiveViewForScreen(ScreenState.PDF_STUDIO)!!
                assertEquals(0f, pdfView.translationX, 0.01f)
                viewportW = pdfView.width.takeIf { it > 0 } ?: activity.window.decorView.width
                viewportH = activity.window.decorView.height
            }

            // Skip system bar insets rows at very top/bottom when checking app workspace content
            val testRows = listOf(viewportH / 3, viewportH / 2, (viewportH * 2) / 3)
            val reducedMotion = ExpressiveMotion.isReducedMotion(mainAct)

            // 1. Capture untouched PDF Studio foreground frame baseline
            val pdfBaseline = captureWindowBitmap(mainAct, viewportW, viewportH)
            saveDebugScreenshot(mainAct, "pb_device_pdf_baseline.png", pdfBaseline)

            fun buildManualRenderSession(edge: BackEdge): Pair<BackSession, Map<View, ViewVisualSnapshot>> {
                val nav = mainAct.navigationController
                val pdfView = nav.getActiveViewForScreen(ScreenState.PDF_STUDIO)!!
                val toolsView = nav.getActiveViewForScreen(ScreenState.TOOLS)!!
                val appBar = mainAct.findViewById<View>(R.id.appBarLayout)
                val toolbarHome = mainAct.findViewById<View>(R.id.toolbarHome)
                val navBar = if (mainAct.resources.configuration.smallestScreenWidthDp >= 600) {
                    mainAct.findViewById<View>(R.id.navigationRail)
                } else {
                    mainAct.findViewById<View>(R.id.bottomNavigation)
                }
                val chrome = ChromeSurfaceBinding(
                    stationaryDestinationChrome = listOfNotNull(navBar, toolbarHome, appBar)
                )
                val tracked = listOfNotNull(pdfView, toolsView, appBar, toolbarHome, navBar).distinct()
                val snapshots = tracked.associateWith(ViewVisualSnapshot::capture)
                val session = BackSession(
                    id = 99L,
                    generation = 99L,
                    action = BackAction.WorkspacePop(ScreenState.TOOLS),
                    sourceScreen = ScreenState.PDF_STUDIO,
                    destinationScreen = ScreenState.TOOLS,
                    outgoingSurface = pdfView,
                    destinationSurface = toolsView,
                    chrome = chrome,
                    edge = edge,
                    viewportWidth = viewportW.toFloat(),
                    viewportHeight = viewportH.toFloat(),
                    stackVersion = 1L,
                    isEdgeRevealSupported = true,
                    snapshots = snapshots,
                    state = TransitionState.PREVIEWING
                )
                WorkspaceSurfaceRenderer.prepareSessionSurfaces(session)
                return session to snapshots
            }

            // 2. Drive LEFT edge 50% predictive back on hardware RenderNode
            var leftDisplacement = 0f
            var manualSnapshots: Map<View, ViewVisualSnapshot>? = null
            scenario.onActivity { activity ->
                val nav = activity.navigationController
                nav.backCallback.handleOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
                val startedSession = nav.getActiveBackSession()!!
                if (reducedMotion) {
                    assertFalse(
                        "Reduced motion (CI disable-animations) must disable progressive slide preview",
                        startedSession.isEdgeRevealSupported
                    )
                    nav.backCallback.handleOnBackCancelled()
                    val (manualSession, snaps) = buildManualRenderSession(BackEdge.LEFT)
                    manualSnapshots = snaps
                    leftDisplacement = WorkspaceSurfaceRenderer.computeDisplacement(0.50f, viewportW.toFloat())
                    WorkspaceSurfaceRenderer.renderDisplacement(manualSession, leftDisplacement, pdfBaseline.let { mainAct.findViewById(R.id.rootCoordinator) })
                } else {
                    nav.backCallback.handleOnBackProgressed(BackEventCompat(0f, 0f, 0.50f, BackEventCompat.EDGE_LEFT))
                    leftDisplacement = startedSession.displacement
                    assertTrue("Expected positive displacement on hardware", leftDisplacement > 20f)
                    assertEquals(1f, startedSession.outgoingSurface.scaleX, 0.001f)
                    assertEquals(1f, startedSession.outgoingSurface.scaleY, 0.001f)
                    assertEquals(1f, startedSession.outgoingSurface.alpha, 0.001f)
                    assertEquals(0f, startedSession.destinationSurface.translationX, 0.01f)
                    assertEquals(1f, startedSession.destinationSurface.alpha, 0.001f)
                }
            }
            waitFrames(mainAct, frames = 4)

            val leftMidBitmap = captureWindowBitmap(mainAct, viewportW, viewportH)
            saveDebugScreenshot(mainAct, "pb_device_left_50.png", leftMidBitmap)

            // Verify BOTH sides of the seam at LEFT 50%:
            // - Vacated left strip [16 .. shiftPx - 16] matches stationary Tools Catalogue baseline (including top toolbar + bottom nav)
            // - Foreground [shiftPx + 16 .. W - 16] matches PDF Studio baseline shifted horizontally by shiftPx
            val shiftPx = kotlin.math.round(leftDisplacement).toInt()
            var checkedRevealed = 0
            var matchingRevealed = 0
            var checkedForeground = 0
            var matchingForeground = 0
            for (y in testRows) {
                for (x in 16 until (shiftPx - 16) step 4) {
                    val actualPx = leftMidBitmap.getPixel(x, y)
                    val expectedPx = toolsBaseline.getPixel(x, y)
                    checkedRevealed++
                    val maxCh = maxOf(
                        abs(((actualPx ushr 16) and 0xFF) - ((expectedPx ushr 16) and 0xFF)),
                        abs(((actualPx ushr 8) and 0xFF) - ((expectedPx ushr 8) and 0xFF)),
                        abs((actualPx and 0xFF) - (expectedPx and 0xFF))
                    )
                    if (maxCh <= 8) matchingRevealed++
                }
                for (x in (shiftPx + 16) until (viewportW - 16) step 4) {
                    val srcX = (x - shiftPx).coerceIn(0, viewportW - 1)
                    val actualPx = leftMidBitmap.getPixel(x, y)
                    val expectedPx = pdfBaseline.getPixel(srcX, y)
                    checkedForeground++
                    val maxCh = maxOf(
                        abs(((actualPx ushr 16) and 0xFF) - ((expectedPx ushr 16) and 0xFF)),
                        abs(((actualPx ushr 8) and 0xFF) - ((expectedPx ushr 8) and 0xFF)),
                        abs((actualPx and 0xFF) - (expectedPx and 0xFF))
                    )
                    if (maxCh <= 12) matchingForeground++
                }
            }
            assertTrue("Must verify revealed strip pixels", checkedRevealed > 50)
            assertTrue("Must check foreground pixels", checkedForeground > 500)
            val revealedMatchRatio = matchingRevealed.toDouble() / checkedRevealed
            val foregroundMatchRatio = matchingForeground.toDouble() / checkedForeground
            assertTrue(
                "Hardware GPU revealed Tools strip match ratio must exceed 95% (got $revealedMatchRatio)",
                revealedMatchRatio >= 0.95
            )
            assertTrue(
                "Hardware GPU foreground match ratio must exceed 98% (got $foregroundMatchRatio)",
                foregroundMatchRatio >= 0.98
            )

            // 3. Cancel gesture and verify exact return to PDF Studio baseline
            scenario.onActivity { activity ->
                if (reducedMotion) {
                    manualSnapshots?.values?.forEach { it.restore() }
                    manualSnapshots = null
                } else {
                    activity.navigationController.backCallback.handleOnBackCancelled()
                }
            }
            if (!reducedMotion) Thread.sleep(320)
            waitFrames(mainAct, frames = 4)

            scenario.onActivity { activity ->
                val nav = activity.navigationController
                assertEquals(TransitionState.IDLE, nav.getTransitionState())
                assertEquals(ScreenState.PDF_STUDIO, nav.currentScreen)
                val pdfView = nav.getActiveViewForScreen(ScreenState.PDF_STUDIO)!!
                assertEquals(0f, pdfView.translationX, 0.01f)
                assertTrue(pdfView.isVisible)
                assertFalse(nav.getActiveViewForScreen(ScreenState.TOOLS)!!.isVisible)
                assertNull(nav.getActiveViewForScreen(ScreenState.TOOLS)!!.clipBounds)
            }

            // 4. Drive RIGHT edge 50% predictive back, capture screenshot, then commit to TOOLS
            var rightDisplacement = 0f
            scenario.onActivity { activity ->
                val nav = activity.navigationController
                if (reducedMotion) {
                    val (manualSession, snaps) = buildManualRenderSession(BackEdge.RIGHT)
                    manualSnapshots = snaps
                    rightDisplacement = WorkspaceSurfaceRenderer.computeDisplacement(0.50f, viewportW.toFloat())
                    WorkspaceSurfaceRenderer.renderDisplacement(manualSession, rightDisplacement, mainAct.findViewById(R.id.rootCoordinator))
                    val toolsView = nav.getActiveViewForScreen(ScreenState.TOOLS)!!
                    assertEquals(-rightDisplacement, manualSession.outgoingSurface.translationX, 0.01f)
                    val expectedClipLeft = viewportW - ceil(rightDisplacement.toDouble()).toInt()
                    assertEquals(expectedClipLeft, toolsView.clipBounds!!.left)
                } else {
                    nav.backCallback.handleOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_RIGHT))
                    nav.backCallback.handleOnBackProgressed(BackEventCompat(0f, 0f, 0.50f, BackEventCompat.EDGE_RIGHT))
                    val session = nav.getActiveBackSession()!!
                    rightDisplacement = session.displacement
                    val toolsView = nav.getActiveViewForScreen(ScreenState.TOOLS)!!
                    assertEquals(-rightDisplacement, session.outgoingSurface.translationX, 0.01f)
                    val expectedClipLeft = viewportW - ceil(rightDisplacement.toDouble()).toInt()
                    assertEquals(expectedClipLeft, toolsView.clipBounds!!.left)
                }
            }
            waitFrames(mainAct, frames = 4)
            val rightMidBitmap = captureWindowBitmap(mainAct, viewportW, viewportH)
            saveDebugScreenshot(mainAct, "pb_device_right_50.png", rightMidBitmap)

            // Verify right-swipe foreground shift in [12 .. W - shiftR - 12]
            val shiftRPx = kotlin.math.round(rightDisplacement).toInt()
            var checkedRight = 0
            var matchingRight = 0
            for (y in testRows) {
                for (x in 16 until (viewportW - shiftRPx - 16) step 4) {
                    val srcX = (x + shiftRPx).coerceIn(0, viewportW - 1)
                    val actualPx = rightMidBitmap.getPixel(x, y)
                    val expectedPx = pdfBaseline.getPixel(srcX, y)
                    checkedRight++
                    val maxCh = maxOf(
                        abs(((actualPx ushr 16) and 0xFF) - ((expectedPx ushr 16) and 0xFF)),
                        abs(((actualPx ushr 8) and 0xFF) - ((expectedPx ushr 8) and 0xFF)),
                        abs((actualPx and 0xFF) - (expectedPx and 0xFF))
                    )
                    if (maxCh <= 12) matchingRight++
                }
            }
            val rightMatchRatio = matchingRight.toDouble() / checkedRight.coerceAtLeast(1)
            assertTrue(
                "Hardware GPU right-swipe foreground match ratio must exceed 98% (got $rightMatchRatio)",
                rightMatchRatio >= 0.98
            )

            toolsBaseline.recycle()

            // Commit from right-swipe preview and verify clean transition to TOOLS -> HOME
            scenario.onActivity { activity ->
                if (reducedMotion) {
                    manualSnapshots?.values?.forEach { it.restore() }
                    manualSnapshots = null
                    activity.navigationController.backCallback.handleOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_RIGHT))
                }
                activity.navigationController.backCallback.handleOnBackPressed()
            }
            if (!reducedMotion) Thread.sleep(360)
            waitFrames(mainAct, frames = 4)

            scenario.onActivity { activity ->
                val nav = activity.navigationController
                assertEquals(TransitionState.IDLE, nav.getTransitionState())
                assertEquals(ScreenState.TOOLS, nav.currentScreen)
                assertTrue(nav.backCallback.isEnabled)
            }

            // Now commit TOOLS -> HOME
            scenario.onActivity { activity ->
                val nav = activity.navigationController
                nav.backCallback.handleOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
                nav.backCallback.handleOnBackProgressed(BackEventCompat(0f, 0f, 0.50f, BackEventCompat.EDGE_LEFT))
                nav.backCallback.handleOnBackPressed()
            }
            Thread.sleep(360)
            waitFrames(mainAct, frames = 4)

            scenario.onActivity { activity ->
                val nav = activity.navigationController
                assertEquals(ScreenState.HOME, nav.currentScreen)
                assertFalse("HOME must release OnBackPressedCallback", nav.backCallback.isEnabled)
            }

            pdfBaseline.recycle()
            leftMidBitmap.recycle()
            rightMidBitmap.recycle()
        }
    }
}
