package com.veilframe.app.navigation

import android.animation.TimeInterpolator
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.workspace.SecondaryWorkspace
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Shared geometric renderer for predictive back preview, cancellation, commit, and standard
 * push/pop stack transitions.
 *
 * Contract:
 * - Outgoing surface behaves as a full-height solid sheet (scale = 1, alpha = 1, radius = 0)
 *   translating purely horizontally along `edge.direction * displacement`.
 * - Destination surface stays stationary (translation = 0, scale = 1, alpha = 1) and is
 *   explicitly clipped to the exact strip vacated by the outgoing sheet.
 */
object WorkspaceSurfaceRenderer {

    const val MAX_PREVIEW_REVEAL = 0.28f
    const val COMMIT_DURATION_MS = 240L
    const val CANCEL_DURATION_MS = 200L
    const val OUTGOING_EDGE_ELEVATION_DP = 6f
    const val SHARED_CHROME_ELEVATION_DP = 8f

    fun createDeceleratedInterpolator(): TimeInterpolator = PathInterpolator(0f, 0f, 0f, 1f)

    /**
     * Converts raw gesture progress in `[0, 1]` to eased horizontal displacement in pixels.
     */
    fun computeDisplacement(
        rawProgress: Float,
        viewportWidth: Float,
        maxRevealFraction: Float = MAX_PREVIEW_REVEAL,
        interpolator: TimeInterpolator = createDeceleratedInterpolator()
    ): Float {
        if (!viewportWidth.isFinite() || viewportWidth <= 0f || !rawProgress.isFinite()) return 0f
        val clamped = rawProgress.coerceIn(0f, 1f)
        val eased = interpolator.getInterpolation(clamped).coerceIn(0f, 1f)
        return (viewportWidth * maxRevealFraction * eased).coerceIn(0f, viewportWidth)
    }

    /**
     * Computes remaining commit duration proportionally so releasing late finishes briskly
     * without resetting or stalling.
     */
    fun computeRemainingDurationMs(
        currentDisplacement: Float,
        viewportWidth: Float,
        totalDurationMs: Long = COMMIT_DURATION_MS
    ): Long {
        if (viewportWidth <= 0f || totalDurationMs <= 0L) return 0L
        val fractionRemaining = (1f - (currentDisplacement / viewportWidth)).coerceIn(0f, 1f)
        return (totalDurationMs * fractionRemaining).roundToLong().coerceIn(0L, totalDurationMs)
    }

    /**
     * Computes remaining cancel duration proportionally to return smoothly from [currentDisplacement] to 0.
     */
    fun computeCancelDurationMs(
        currentDisplacement: Float,
        viewportWidth: Float,
        totalDurationMs: Long = CANCEL_DURATION_MS
    ): Long {
        if (viewportWidth <= 0f || totalDurationMs <= 0L) return 0L
        val maxRevealPx = (viewportWidth * MAX_PREVIEW_REVEAL).coerceAtLeast(1f)
        val fractionDisplaced = (currentDisplacement / maxRevealPx).coerceIn(0.25f, 1f)
        return (totalDurationMs * fractionDisplaced).roundToLong().coerceIn(0L, totalDurationMs)
    }

    /**
     * Computes the exact destination reveal rectangle in shared navigation-container coordinates.
     *
     * At `displacementPx == 0`, the reveal width is zero.
     * For [BackEdge.LEFT], the destination is clipped strictly to the vacated left strip `[0, ceil(d)]`.
     * For [BackEdge.RIGHT], the destination is clipped strictly to the vacated right strip `[floor(W - d), W]`.
     */
    fun computeDestinationRevealRect(
        edge: BackEdge,
        displacementPx: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        out: Rect = Rect()
    ): Rect {
        if (viewportWidth <= 0 || viewportHeight <= 0) {
            out.setEmpty()
            return out
        }
        val clamped = if (displacementPx.isFinite()) displacementPx.coerceIn(0f, viewportWidth.toFloat()) else 0f
        val widthPx = ceil(clamped.toDouble()).toInt().coerceIn(0, viewportWidth)
        when (edge) {
            BackEdge.LEFT -> out.set(0, 0, widthPx, viewportHeight)
            BackEdge.RIGHT -> out.set(
                (viewportWidth - widthPx).coerceIn(0, viewportWidth),
                0,
                viewportWidth,
                viewportHeight
            )
        }
        return out
    }

    /**
     * Projects a container-coordinate [containerRevealRect] into [targetView]'s local coordinates
     * so views with top/left offsets (such as scrolled bodies under AppBar or NavigationRail) clip
     * against the same screen-space seam.
     */
    fun toLocalClipRect(
        containerView: View?,
        targetView: View,
        containerRevealRect: Rect,
        fallbackWidth: Int,
        fallbackHeight: Int,
        out: Rect = Rect()
    ): Rect {
        val targetW = if (targetView.width > 0) targetView.width else fallbackWidth
        val targetH = if (targetView.height > 0) targetView.height else fallbackHeight
        if (targetW <= 0 || targetH <= 0) {
            out.setEmpty()
            return out
        }

        var offsetX = 0
        if (containerView != null) {
            var current: View? = targetView
            var reachedContainer = false
            while (current != null && current !== containerView) {
                val parent = current.parent as? View
                offsetX += current.left - (parent?.scrollX ?: 0)
                if (parent === containerView) {
                    reachedContainer = true
                    break
                }
                current = parent
            }
            if (!reachedContainer && targetView !== containerView) {
                offsetX = targetView.left
            }
        } else {
            offsetX = targetView.left
        }

        val localLeft = (containerRevealRect.left - offsetX).coerceIn(0, targetW)
        val localRight = (containerRevealRect.right - offsetX).coerceIn(localLeft, targetW)
        out.set(localLeft, 0, localRight, targetH)
        return out
    }

    /**
     * Ensures a surface root owns an opaque theme canvas background (`?android:attr/colorBackground`)
     * when none or a non-opaque drawable is present.
     */
    fun ensureOpaqueBackground(view: View) {
        val existingBg = view.background
        val isOpaqueColor = existingBg is ColorDrawable && Color.alpha(existingBg.color) == 255
        if (existingBg == null || (existingBg is ColorDrawable && !isOpaqueColor)) {
            view.setBackgroundColor(resolveOpaqueBackgroundColor(view.context))
        }
    }

    fun resolveOpaqueBackgroundColor(context: Context): Int {
        val resolved = try {
            val attrs = context.theme.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground))
            try {
                attrs.getColor(
                    0,
                    MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorSurfaceContainerLowest,
                        Color.BLACK
                    )
                )
            } finally {
                attrs.recycle()
            }
        } catch (_: Throwable) {
            Color.BLACK
        }
        return Color.argb(255, Color.red(resolved), Color.green(resolved), Color.blue(resolved))
    }

    /**
     * Detects visible hardware-backed camera/video surfaces whose independent compositor layers
     * may bypass View-level `clipBounds`.
     */
    fun hasUnsafeCompositingSurface(root: View?): Boolean {
        if (root == null || !root.isVisible) return false
        if (isSpecialCompositingLeaf(root)) return true
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (hasUnsafeCompositingSurface(root.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun isSpecialCompositingLeaf(view: View): Boolean {
        if (!view.isVisible) return false
        if (view is SurfaceView || view is TextureView) return true
        val className = view.javaClass.name
        return className == "androidx.camera.view.PreviewView" ||
            className.endsWith(".PreviewView")
    }

    /**
     * Prepares outgoing, destination, and chrome views before any progress frame is rendered.
     */
    fun prepareSessionSurfaces(session: BackSession, containerView: View? = session.outgoingSurface.parent as? View) {
        val density = session.outgoingSurface.resources.displayMetrics.density
        val outgoingZ = if (session.action == BackAction.CloseSettings) {
            session.outgoingSurface.elevation.coerceAtLeast(21f * density)
        } else {
            OUTGOING_EDGE_ELEVATION_DP * density
        }
        val sharedChromeZ = SHARED_CHROME_ELEVATION_DP * density

        ensureOpaqueBackground(session.outgoingSurface)
        ensureOpaqueBackground(session.destinationSurface)

        session.destinationSurface.animate().cancel()
        session.destinationSurface.visibility = View.VISIBLE
        session.destinationSurface.alpha = 1f
        session.destinationSurface.scaleX = 1f
        session.destinationSurface.scaleY = 1f
        session.destinationSurface.translationX = 0f
        session.destinationSurface.translationY = 0f
        if (session.action != BackAction.CloseSettings) {
            session.destinationSurface.translationZ = 0f
        }

        session.chrome.zeroElevationDuringPreview.forEach { view ->
            view.elevation = 0f
            view.translationZ = 0f
        }

        session.chrome.stationaryDestinationChrome.forEach { view ->
            view.animate().cancel()
            view.visibility = View.VISIBLE
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationX = 0f
            view.translationY = 0f
            if (session.action != BackAction.CloseSettings) {
                view.translationZ = 0f
            }
        }

        session.chrome.sharedAboveContentChrome.forEach { view ->
            view.animate().cancel()
            view.visibility = View.VISIBLE
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationX = 0f
            view.translationY = 0f
            view.clipBounds = null
            view.translationZ = sharedChromeZ
        }

        session.outgoingSurface.animate().cancel()
        session.outgoingSurface.visibility = View.VISIBLE
        session.outgoingSurface.alpha = 1f
        session.outgoingSurface.scaleX = 1f
        session.outgoingSurface.scaleY = 1f
        session.outgoingSurface.translationY = 0f
        session.outgoingSurface.clipToOutline = false
        session.outgoingSurface.outlineProvider = ViewOutlineProvider.BACKGROUND
        if (session.action != BackAction.CloseSettings) {
            session.outgoingSurface.translationZ = outgoingZ
        }

        session.chrome.slidingOutgoingChrome.forEach { view ->
            view.animate().cancel()
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
            view.translationZ = outgoingZ
        }

        renderDisplacement(session, session.displacement, containerView)
    }

    /**
     * Single shared displacement renderer used across gesture preview, cancellation, commit,
     * and interrupted transition normalization.
     */
    fun renderDisplacement(
        session: BackSession,
        distancePx: Float,
        containerView: View? = session.outgoingSurface.parent as? View
    ) {
        val viewportW = session.viewportWidth.takeIf { it.isFinite() }?.coerceAtLeast(1f) ?: 1f
        val viewportH = session.viewportHeight.takeIf { it.isFinite() }?.coerceAtLeast(1f) ?: 1f
        val clamped = if (distancePx.isFinite()) distancePx.coerceIn(0f, viewportW) else 0f
        session.displacement = clamped

        val translation = session.edge.direction * clamped
        session.outgoingSurface.translationX = translation
        session.outgoingSurface.translationY = 0f
        session.outgoingSurface.scaleX = 1f
        session.outgoingSurface.scaleY = 1f
        session.outgoingSurface.alpha = 1f
        session.outgoingSurface.clipToOutline = false
        session.outgoingSurface.outlineProvider = ViewOutlineProvider.BACKGROUND

        session.chrome.slidingOutgoingChrome.forEach { view ->
            view.translationX = translation
            view.translationY = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            view.alpha = 1f
        }

        val wInt = viewportW.roundToInt().coerceAtLeast(1)
        val hInt = viewportH.roundToInt().coerceAtLeast(1)
        val containerReveal = computeDestinationRevealRect(session.edge, clamped, wInt, hInt, session.revealScratch)

        session.destinationSurface.translationX = 0f
        session.destinationSurface.translationY = 0f
        session.destinationSurface.scaleX = 1f
        session.destinationSurface.scaleY = 1f
        session.destinationSurface.alpha = 1f
        applySessionClip(session, containerView, session.destinationSurface, containerReveal, wInt, hInt)

        session.chrome.stationaryDestinationChrome.forEach { chromeView ->
            chromeView.translationX = 0f
            chromeView.translationY = 0f
            chromeView.scaleX = 1f
            chromeView.scaleY = 1f
            chromeView.alpha = 1f
            applySessionClip(session, containerView, chromeView, containerReveal, wInt, hInt)
        }
    }

    private fun applySessionClip(
        session: BackSession, container: View?, target: View, reveal: Rect, width: Int, height: Int
    ) {
        // Re-read parent geometry, so an in-flight layout never uses stale coordinates.
        val next = toLocalClipRect(container, target, reveal, width, height, session.localClipScratch)
        if (!target.getClipBounds(session.currentClipScratch) || session.currentClipScratch != next) {
            // Android's setClipBounds copies the supplied coordinates.
            target.clipBounds = next
        }
    }

    /**
     * Renders a forward push animation where the incoming opaque [incomingView] slides cleanly
     * into place from `width -> 0` while [outgoingView] stays stationary and clipped to the
     * shrinking left region `[0, translationX]`.
     */
    fun renderForwardPushStep(
        incomingView: View,
        outgoingView: View,
        outgoingChrome: List<View>,
        incomingOffsetPx: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        containerView: View? = incomingView.parent as? View
    ) {
        val clamped = incomingOffsetPx.coerceIn(0f, viewportWidth.toFloat())
        incomingView.translationX = clamped
        incomingView.translationY = 0f
        incomingView.scaleX = 1f
        incomingView.scaleY = 1f
        incomingView.alpha = 1f
        incomingView.clipToOutline = false

        val revealWidth = ceil(clamped.toDouble()).toInt().coerceIn(0, viewportWidth)
        val revealRect = Rect(0, 0, revealWidth, viewportHeight)

        outgoingView.translationX = 0f
        outgoingView.translationY = 0f
        outgoingView.scaleX = 1f
        outgoingView.scaleY = 1f
        outgoingView.alpha = 1f
        outgoingView.clipBounds = toLocalClipRect(
            containerView = containerView,
            targetView = outgoingView,
            containerRevealRect = revealRect,
            fallbackWidth = viewportWidth,
            fallbackHeight = viewportHeight
        )

        outgoingChrome.forEach { chromeView ->
            chromeView.translationX = 0f
            chromeView.translationY = 0f
            chromeView.scaleX = 1f
            chromeView.scaleY = 1f
            chromeView.alpha = 1f
            chromeView.clipBounds = toLocalClipRect(
                containerView = containerView,
                targetView = chromeView,
                containerRevealRect = revealRect,
                fallbackWidth = viewportWidth,
                fallbackHeight = viewportHeight
            )
        }
    }

    /**
     * Resolves secondary workspace enum mappings cleanly without inflating or mutating state.
     */
    fun secondaryWorkspaceForScreen(screen: ScreenState): SecondaryWorkspace? = when (screen) {
        ScreenState.IMAGE_UPSCALER -> SecondaryWorkspace.IMAGE_UPSCALER
        ScreenState.DOCUMENT_SCANNER_ENTRY,
        ScreenState.DOCUMENT_SCANNER_CAMERA,
        ScreenState.DOCUMENT_SCANNER_PAGES,
        ScreenState.DOCUMENT_SCANNER_EDITOR,
        ScreenState.DOCUMENT_SCANNER_EXPORT -> SecondaryWorkspace.DOCUMENT_SCANNER
        ScreenState.BACKGROUND_REMOVER -> SecondaryWorkspace.BACKGROUND_REMOVER
        ScreenState.MOTION_LAB -> SecondaryWorkspace.MOTION_LAB
        ScreenState.PROVENANCE -> SecondaryWorkspace.PROVENANCE
        ScreenState.PDF_SIGNATURE -> SecondaryWorkspace.PDF_SIGNATURE
        ScreenState.PDF_UNLOCK -> SecondaryWorkspace.PDF_UNLOCK
        ScreenState.PDF_STUDIO -> SecondaryWorkspace.PDF_STUDIO
        ScreenState.PDF_WATERMARK -> SecondaryWorkspace.PDF_WATERMARK
        ScreenState.PDF_EXTRACT_TEXT -> SecondaryWorkspace.PDF_EXTRACT_TEXT
        ScreenState.PDF_EXTRACT_PAGES -> SecondaryWorkspace.PDF_EXTRACT_PAGES
        ScreenState.PDF_FLATTEN -> SecondaryWorkspace.PDF_FLATTEN
        ScreenState.PDF_IMPOSITION -> SecondaryWorkspace.PDF_IMPOSITION
        ScreenState.PDF_QUICK_TOOL -> SecondaryWorkspace.PDF_QUICK_TOOL
        ScreenState.QR_STUDIO -> SecondaryWorkspace.QR_STUDIO
        else -> null
    }

    /**
     * Read-only chrome resolution identifying which shell bars stay clipped to the destination
     * reveal strip, which slide out with the outgoing page, and which span shared root tabs.
     */
    fun resolveChromeForTransition(
        binding: ActivityMainBinding,
        activeNavBar: View,
        sourceScreen: ScreenState,
        destinationScreen: ScreenState
    ): ChromeSurfaceBinding {
        val destIsRoot = BackActionResolver.isRootDestination(destinationScreen)
        val srcIsRoot = BackActionResolver.isRootDestination(sourceScreen)

        if (srcIsRoot && destIsRoot) {
            return ChromeSurfaceBinding(
                sharedAboveContentChrome = listOf(binding.appBarLayout, binding.toolbarHome, activeNavBar)
            )
        }

        val stationaryChrome = mutableListOf<View>()
        val slidingChrome = mutableListOf<View>()
        val zeroElevation = mutableListOf<View>()

        val isXmlTool = !binding.layoutMediaCleanerCompose.isVisible
        if (destIsRoot) {
            stationaryChrome.add(activeNavBar)
            stationaryChrome.add(binding.toolbarHome)
            if (sourceScreen == ScreenState.TOOL && isXmlTool) {
                slidingChrome.add(binding.toolbarTool)
                if (binding.cardCleanerActionDock.isVisible) {
                    slidingChrome.add(binding.cardCleanerActionDock)
                }
            } else {
                stationaryChrome.add(binding.appBarLayout)
            }
        } else if (destinationScreen == ScreenState.TOOL && isXmlTool) {
            stationaryChrome.add(binding.appBarLayout)
            stationaryChrome.add(binding.toolbarTool)
            if (binding.cardCleanerActionDock.isVisible) {
                stationaryChrome.add(binding.cardCleanerActionDock)
                zeroElevation.add(binding.cardCleanerActionDock)
            }
        }

        return ChromeSurfaceBinding(
            stationaryDestinationChrome = stationaryChrome,
            slidingOutgoingChrome = slidingChrome,
            zeroElevationDuringPreview = zeroElevation
        )
    }

    /**
     * Resets all temporary transform/clip/elevation state on a list of views cleanly.
     */
    fun clearVisualOverrides(vararg views: View?) {
        views.filterNotNull().forEach { view ->
            view.animate().cancel()
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationX = 0f
            view.translationY = 0f
            view.translationZ = 0f
            view.clipBounds = null
            view.clipToOutline = false
            view.outlineProvider = ViewOutlineProvider.BACKGROUND
        }
    }
}
