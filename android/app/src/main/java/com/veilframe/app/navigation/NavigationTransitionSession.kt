package com.veilframe.app.navigation

import android.graphics.Rect
import android.view.View
import androidx.activity.BackEventCompat

/**
 * Discrete lifecycle states for a single active predictive-back or stack navigation transition.
 */
enum class TransitionState {
    IDLE,
    PREPARING,
    PREVIEWING,
    CANCELLING,
    AWAITING_CONFIRMATION,
    COMMITTING
}

/**
 * Horizontal swipe edge mapping Android's back-event edge to page translation direction.
 */
enum class BackEdge(val direction: Float) {
    /** Swiping inward from the left edge slides the outgoing surface to the right (+d). */
    LEFT(1f),

    /** Swiping inward from the right edge slides the outgoing surface to the left (-d). */
    RIGHT(-1f);

    companion object {
        fun fromSwipeEdge(swipeEdge: Int): BackEdge =
            if (swipeEdge == BackEventCompat.EDGE_RIGHT) RIGHT else LEFT
    }
}

/**
 * Contract for workspace surfaces that separate stationary behind-page preview preparation
 * from logical activation and full cleanup.
 */
interface WorkspaceSurface {
    val rootView: View
    fun prepareForPreview()
    fun activate()
    fun deactivate()
    fun restoreVisualState()
}

/**
 * Immutable snapshot of a View's visual state prior to starting a transition, used to
 * restore exact visibility, transform, elevation, and clip bounds on cancellation or recovery.
 */
data class ViewVisualSnapshot(
    val view: View,
    val visibility: Int,
    val translationX: Float,
    val translationY: Float,
    val translationZ: Float,
    val elevation: Float,
    val scaleX: Float,
    val scaleY: Float,
    val alpha: Float,
    val clipBounds: Rect?
) {
    companion object {
        fun capture(view: View): ViewVisualSnapshot = ViewVisualSnapshot(
            view = view,
            visibility = view.visibility,
            translationX = view.translationX,
            translationY = view.translationY,
            translationZ = view.translationZ,
            elevation = view.elevation,
            scaleX = view.scaleX,
            scaleY = view.scaleY,
            alpha = view.alpha,
            clipBounds = view.clipBounds?.let(::Rect)
        )
    }

    fun restore(targetVisibility: Int = visibility) {
        view.animate().cancel()
        view.visibility = targetVisibility
        view.translationX = translationX
        view.translationY = translationY
        view.translationZ = translationZ
        view.elevation = elevation
        view.scaleX = scaleX
        view.scaleY = scaleY
        view.alpha = alpha
        view.clipBounds = clipBounds?.let(::Rect)
    }
}

/**
 * Groups shell chrome views participating in the current page transition so toolbars and
 * navigation bars either move cleanly with the outgoing page or clip cleanly within the
 * stationary destination reveal boundary.
 */
data class ChromeSurfaceBinding(
    val stationaryDestinationChrome: List<View> = emptyList(),
    val slidingOutgoingChrome: List<View> = emptyList(),
    val sharedAboveContentChrome: List<View> = emptyList(),
    val zeroElevationDuringPreview: List<View> = emptyList()
)

/**
 * Single authoritative session object owning all temporary transforms, clip bounds, Z-order
 * changes, and lifecycle transitions for one navigation gesture or transition animation.
 */
data class BackSession(
    val id: Long,
    val generation: Long,
    val action: BackAction,
    val sourceScreen: ScreenState,
    val destinationScreen: ScreenState,
    val outgoingSurface: View,
    val destinationSurface: View,
    val chrome: ChromeSurfaceBinding,
    val edge: BackEdge,
    val viewportWidth: Float,
    val viewportHeight: Float,
    val stackVersion: Long,
    val isEdgeRevealSupported: Boolean,
    val snapshots: Map<View, ViewVisualSnapshot>,
    val commitOnFinish: () -> Unit = {},
    var displacement: Float = 0f,
    var state: TransitionState = TransitionState.PREPARING
) {
    // Owned by this session only; copy() creates fresh scratch storage for commit/cancel.
    internal val revealScratch = Rect()
    internal val localClipScratch = Rect()
    internal val currentClipScratch = Rect()

    fun isGenerationValid(currentGeneration: Long): Boolean = generation == currentGeneration
}
