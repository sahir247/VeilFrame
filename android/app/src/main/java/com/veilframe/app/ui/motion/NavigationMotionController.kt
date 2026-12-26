package com.veilframe.app.ui.motion

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.transition.Fade
import androidx.transition.Slide
import androidx.transition.Transition
import androidx.transition.TransitionListenerAdapter
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import com.veilframe.app.navigation.BackAction
import com.veilframe.app.navigation.BackEdge
import com.veilframe.app.navigation.BackSession
import com.veilframe.app.navigation.ChromeSurfaceBinding
import com.veilframe.app.navigation.ScreenState
import com.veilframe.app.navigation.TransitionState
import com.veilframe.app.navigation.ViewVisualSnapshot
import com.veilframe.app.navigation.WorkspaceSurfaceRenderer
import kotlin.math.abs

/**
 * Orchestrates stacked-page push/pop transitions and Settings overlay motion using the same
 * solid-sheet horizontal displacement model (`scale = 1, alpha = 1, radius = 0`) as
 * [com.veilframe.app.navigation.PredictiveBackCoordinator].
 */
object NavigationMotionController {

    private const val SETTINGS_DURATION_MS = 280L
    private const val STACK_DURATION_MS = WorkspaceSurfaceRenderer.COMMIT_DURATION_MS

    private val PUSH_INTERP = WorkspaceSurfaceRenderer.createDeceleratedInterpolator()
    private val POP_INTERP = WorkspaceSurfaceRenderer.createDeceleratedInterpolator()

    private var activeStackAnimator: ValueAnimator? = null
    private var transitionGeneration: Long = 0L

    /**
     * Cancels any active non-gesture push/pop animator immediately without firing its stale
     * completion callback so a new gesture or navigation can take ownership cleanly.
     */
    fun cancelActiveTransition() {
        transitionGeneration++
        val anim = activeStackAnimator
        activeStackAnimator = null
        anim?.removeAllUpdateListeners()
        anim?.removeAllListeners()
        anim?.cancel()
    }

    private fun resetViewTransform(view: View) {
        view.animate().cancel()
        view.translationX = 0f
        view.translationY = 0f
        view.translationZ = 0f
        view.elevation = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.alpha = 1f
        view.clipBounds = null
        view.clipToOutline = false
        view.outlineProvider = ViewOutlineProvider.BACKGROUND
    }

    /**
     * Pushes [toolView] on top of [homeView] (any outgoing screen) as a solid full-height
     * opaque sheet sliding cleanly from right to left while keeping [homeView] stationary and
     * clipped to the uncovered strip `[0, incoming.translationX]`.
     */
    fun showTool(
        homeView: View,
        toolView: View,
        toolbarHome: View? = null,
        bottomNav: View? = null,
        onComplete: (() -> Unit)? = null
    ) {
        val context = toolView.context
        val parent = (homeView.parent as? ViewGroup) ?: (toolView.parent as? ViewGroup)

        cancelActiveTransition()
        val generation = transitionGeneration

        if (parent == null || ExpressiveMotion.isReducedMotion(context) || homeView === toolView) {
            homeView.isVisible = false
            resetViewTransform(homeView)
            toolbarHome?.isVisible = false
            toolbarHome?.let(::resetViewTransform)
            bottomNav?.isVisible = false
            bottomNav?.let(::resetViewTransform)
            resetViewTransform(toolView)
            toolView.isVisible = true
            WorkspaceSurfaceRenderer.ensureOpaqueBackground(toolView)
            onComplete?.invoke()
            return
        }

        TransitionManager.endTransitions(parent)
        resetViewTransform(homeView)
        resetViewTransform(toolView)
        WorkspaceSurfaceRenderer.ensureOpaqueBackground(homeView)
        WorkspaceSurfaceRenderer.ensureOpaqueBackground(toolView)

        val outgoingChrome = buildList {
            if (toolbarHome != null && toolbarHome.isVisible) {
                toolbarHome.animate().cancel()
                add(toolbarHome)
            }
            if (bottomNav != null && bottomNav.isVisible) {
                bottomNav.animate().cancel()
                add(bottomNav)
            }
        }

        val width = (parent.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels)
        val height = (parent.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels)
        val density = context.resources.displayMetrics.density

        homeView.isVisible = true
        toolView.isVisible = true
        toolView.translationZ = WorkspaceSurfaceRenderer.OUTGOING_EDGE_ELEVATION_DP * density

        WorkspaceSurfaceRenderer.renderForwardPushStep(
            incomingView = toolView,
            outgoingView = homeView,
            outgoingChrome = outgoingChrome,
            incomingOffsetPx = width.toFloat(),
            viewportWidth = width,
            viewportHeight = height,
            containerView = parent
        )

        var finished = false
        var cancelledExternally = false
        fun finishPush() {
            if (finished) return
            finished = true
            activeStackAnimator = null
            if (cancelledExternally || generation != transitionGeneration) {
                return
            }
            toolbarHome?.animate()?.cancel()
            toolbarHome?.isVisible = false
            toolbarHome?.let(::resetViewTransform)
            bottomNav?.animate()?.cancel()
            bottomNav?.isVisible = false
            bottomNav?.let(::resetViewTransform)
            homeView.isVisible = false
            resetViewTransform(homeView)
            resetViewTransform(toolView)
            toolView.isVisible = true
            onComplete?.invoke()
        }

        val anim = ValueAnimator.ofFloat(width.toFloat(), 0f).apply {
            duration = STACK_DURATION_MS
            interpolator = PUSH_INTERP
            addUpdateListener { va ->
                if (generation != transitionGeneration) return@addUpdateListener
                val offset = va.animatedValue as Float
                WorkspaceSurfaceRenderer.renderForwardPushStep(
                    incomingView = toolView,
                    outgoingView = homeView,
                    outgoingChrome = outgoingChrome,
                    incomingOffsetPx = offset,
                    viewportWidth = width,
                    viewportHeight = height,
                    containerView = parent
                )
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelledExternally = true
                }

                override fun onAnimationEnd(animation: Animator) = finishPush()
            })
        }
        activeStackAnimator = anim
        anim.start()
    }

    /**
     * Pops [toolView] off top of [homeView] using the exact same [WorkspaceSurfaceRenderer]
     * horizontal edge-reveal contract as predictive back.
     */
    fun hideTool(
        homeView: View,
        toolView: View,
        toolbarHome: View? = null,
        bottomNav: View? = null,
        chrome: ChromeSurfaceBinding? = null,
        edge: BackEdge = BackEdge.LEFT,
        onComplete: (() -> Unit)? = null
    ) {
        val context = homeView.context
        val parent = (homeView.parent as? ViewGroup) ?: (toolView.parent as? ViewGroup)

        cancelActiveTransition()
        val generation = transitionGeneration

        if (parent == null || ExpressiveMotion.isReducedMotion(context) || homeView === toolView) {
            toolView.isVisible = false
            resetViewTransform(toolView)
            resetViewTransform(homeView)
            homeView.isVisible = true
            toolbarHome?.let {
                resetViewTransform(it)
                it.isVisible = true
            }
            bottomNav?.let {
                resetViewTransform(it)
                it.isVisible = true
            }
            chrome?.stationaryDestinationChrome?.forEach { resetViewTransform(it) }
            chrome?.slidingOutgoingChrome?.forEach { resetViewTransform(it) }
            chrome?.sharedAboveContentChrome?.forEach { resetViewTransform(it) }
            onComplete?.invoke()
            return
        }

        TransitionManager.endTransitions(parent)

        val resolvedChrome = chrome ?: ChromeSurfaceBinding(
            stationaryDestinationChrome = listOfNotNull(toolbarHome, bottomNav)
        )
        val width = (parent.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels).toFloat()
        val height = (parent.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels).toFloat()

        val touchedViews = buildList {
            add(toolView)
            add(homeView)
            addAll(resolvedChrome.stationaryDestinationChrome)
            addAll(resolvedChrome.slidingOutgoingChrome)
            addAll(resolvedChrome.sharedAboveContentChrome)
            addAll(resolvedChrome.zeroElevationDuringPreview)
        }.distinct()

        val session = BackSession(
            id = generation,
            generation = generation,
            action = BackAction.WorkspacePop(ScreenState.HOME),
            sourceScreen = ScreenState.TOOL,
            destinationScreen = ScreenState.HOME,
            outgoingSurface = toolView,
            destinationSurface = homeView,
            chrome = resolvedChrome,
            edge = edge,
            viewportWidth = width,
            viewportHeight = height,
            stackVersion = generation,
            isEdgeRevealSupported = true,
            snapshots = touchedViews.associateWith(ViewVisualSnapshot::capture),
            displacement = 0f,
            state = TransitionState.COMMITTING
        )

        WorkspaceSurfaceRenderer.prepareSessionSurfaces(session)

        var finished = false
        var cancelledExternally = false
        fun finishPop() {
            if (finished) return
            finished = true
            activeStackAnimator = null
            if (cancelledExternally || generation != transitionGeneration) {
                return
            }
            toolView.isVisible = false
            resetViewTransform(toolView)
            resetViewTransform(homeView)
            homeView.isVisible = true
            resolvedChrome.slidingOutgoingChrome.forEach {
                it.isVisible = false
                resetViewTransform(it)
            }
            resolvedChrome.stationaryDestinationChrome.forEach {
                resetViewTransform(it)
                it.isVisible = true
            }
            resolvedChrome.sharedAboveContentChrome.forEach {
                resetViewTransform(it)
                it.isVisible = true
            }
            resolvedChrome.zeroElevationDuringPreview.forEach {
                resetViewTransform(it)
            }
            toolbarHome?.let {
                resetViewTransform(it)
                it.isVisible = true
            }
            bottomNav?.let {
                resetViewTransform(it)
                it.isVisible = true
            }
            onComplete?.invoke()
        }

        val anim = ValueAnimator.ofFloat(0f, width).apply {
            duration = STACK_DURATION_MS
            interpolator = POP_INTERP
            addUpdateListener { va ->
                if (generation != transitionGeneration) return@addUpdateListener
                val distance = va.animatedValue as Float
                WorkspaceSurfaceRenderer.renderDisplacement(session, distance, parent)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelledExternally = true
                }

                override fun onAnimationEnd(animation: Animator) = finishPop()
            })
        }
        activeStackAnimator = anim
        anim.start()
    }

    /**
     * Slides in the Settings overlay with fast ease-out spatial motion (`260ms`) and `0f -> 1f` scrim (#43, #46, #47, #49).
     */
    fun openSettings(
        settingsContainer: View,
        scrimView: View? = null,
        onComplete: (() -> Unit)? = null
    ) {
        val context = settingsContainer.context
        val isRtl = settingsContainer.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val offscreenSign = if (isRtl) -1f else 1f
        settingsContainer.animate().cancel()
        scrimView?.animate()?.cancel()

        if (ExpressiveMotion.isReducedMotion(context)) {
            scrimView?.isVisible = true
            scrimView?.alpha = 1f
            scrimView?.clipBounds = null
            settingsContainer.isVisible = true
            settingsContainer.translationX = 0f
            settingsContainer.scaleX = 1f
            settingsContainer.scaleY = 1f
            settingsContainer.alpha = 1f
            onComplete?.invoke()
            return
        }

        scrimView?.isVisible = true
        scrimView?.clipBounds = null
        scrimView?.alpha = 0f
        settingsContainer.isVisible = true
        settingsContainer.scaleX = 1f
        settingsContainer.scaleY = 1f
        settingsContainer.alpha = 1f

        val start = {
            val w = settingsContainer.width.coerceAtLeast(1).toFloat()
            settingsContainer.translationX = offscreenSign * w
            settingsContainer.animate()
                .translationX(0f)
                .setDuration(260L)
                .setInterpolator(MotionSpec.EMPHASIZED_DECELERATE)
                .setListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: Animator) {
                        if (!cancelled) onComplete?.invoke()
                    }
                })
                .start()
            scrimView?.animate()
                ?.alpha(1f)
                ?.setDuration(200L)
                ?.setInterpolator(MotionSpec.STANDARD_DECELERATE)
                ?.start()
        }
        if (settingsContainer.width > 0) start() else settingsContainer.post { start() }
    }

    /**
     * Slides out the Settings overlay faster than open (`130ms` ease-in, #45, #47),
     * continuing smoothly from the current `translationX` (#27, #49).
     */
    fun closeSettings(
        settingsContainer: View,
        scrimView: View? = null,
        onComplete: (() -> Unit)? = null
    ) {
        val context = settingsContainer.context
        val isRtl = settingsContainer.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val offscreenSign = if (isRtl) -1f else 1f
        settingsContainer.animate().cancel()
        scrimView?.animate()?.cancel()

        if (ExpressiveMotion.isReducedMotion(context) || settingsContainer.width <= 0) {
            settingsContainer.isVisible = false
            scrimView?.isVisible = false
            scrimView?.clipBounds = null
            scrimView?.alpha = 1f
            settingsContainer.translationX = 0f
            settingsContainer.scaleX = 1f
            settingsContainer.scaleY = 1f
            settingsContainer.alpha = 1f
            onComplete?.invoke()
            return
        }

        val w = settingsContainer.width.toFloat()
        val remainingFrac = (1f - (abs(settingsContainer.translationX) / w)).coerceIn(0.25f, 1f)
        val durationMs = (130L * remainingFrac).toLong().coerceAtLeast(80L)
        settingsContainer.animate()
            .translationX(offscreenSign * w)
            .setDuration(durationMs)
            .setInterpolator(MotionSpec.EMPHASIZED_ACCELERATE)
            .setListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    settingsContainer.isVisible = false
                    settingsContainer.translationX = 0f
                    settingsContainer.scaleX = 1f
                    settingsContainer.scaleY = 1f
                    settingsContainer.alpha = 1f
                    scrimView?.isVisible = false
                    scrimView?.clipBounds = null
                    scrimView?.alpha = 1f
                    onComplete?.invoke()
                }
            })
            .start()
        scrimView?.animate()
            ?.alpha(0f)
            ?.setDuration(durationMs)
            ?.setInterpolator(MotionSpec.EMPHASIZED_ACCELERATE)
            ?.start()
    }

    /**
     * Attaches directional swipe-to-dismiss gesture handling (RTL-aware, #38) with
     * 25% distance / 0.4 dp-per-ms fling thresholds (#27) and live scrim fade (#43).
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun attachSwipeToDismiss(
        settingsContainer: View,
        scrimView: View? = null,
        onDismiss: () -> Unit
    ) {
        val context = settingsContainer.context
        val viewConfig = ViewConfiguration.get(context)
        val touchSlop = viewConfig.scaledTouchSlop
        val density = context.resources.displayMetrics.density
        val flingThresholdPxPerSec = 400f * density
        var initialX = 0f
        var initialY = 0f
        var isDragging = false
        var velocityTracker: VelocityTracker? = null

        settingsContainer.setOnTouchListener { v, event ->
            val isRtl = v.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val dirSign = if (isRtl) -1f else 1f
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = event.rawX
                    initialY = event.rawY
                    isDragging = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()
                    velocityTracker?.addMovement(event)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = (event.rawX - initialX) * dirSign
                    val dy = event.rawY - initialY

                    if (!isDragging && dx > touchSlop && dx > abs(dy) * 1.5f) {
                        isDragging = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }

                    if (isDragging) {
                        val transMag = dx.coerceAtLeast(0f)
                        v.translationX = transMag * dirSign
                        val width = v.width.coerceAtLeast(1).toFloat()
                        val progress = (transMag / width).coerceIn(0f, 1f)
                        scrimView?.alpha = (1f - progress).coerceIn(0f, 1f)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        velocityTracker?.addMovement(event)
                        velocityTracker?.computeCurrentVelocity(1000)
                        val directionalVel = (velocityTracker?.xVelocity ?: 0f) * dirSign
                        val transMag = abs(v.translationX)
                        val width = v.width.coerceAtLeast(1).toFloat()

                        val shouldDismiss = transMag > (width * 0.25f) || directionalVel > flingThresholdPxPerSec
                        if (shouldDismiss) {
                            closeSettings(settingsContainer, scrimView, onDismiss)
                        } else {
                            v.animate()
                                .translationX(0f)
                                .setDuration(180L)
                                .setInterpolator(MotionSpec.EMPHASIZED_DECELERATE)
                                .start()
                            scrimView?.animate()
                                ?.alpha(1f)
                                ?.setDuration(180L)
                                ?.start()
                        }
                        isDragging = false
                        velocityTracker?.recycle()
                        velocityTracker = null
                        true
                    } else {
                        velocityTracker?.recycle()
                        velocityTracker = null
                        false
                    }
                }
                else -> false
            }
        }
    }
}
