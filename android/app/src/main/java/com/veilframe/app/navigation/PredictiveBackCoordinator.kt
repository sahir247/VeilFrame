package com.veilframe.app.navigation

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.activity.BackEventCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.veilframe.app.MainActivity
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.ui.motion.ExpressiveMotion
import com.veilframe.app.ui.motion.NavigationMotionController
import androidx.core.view.isVisible

/**
 * Stateful handler for Android predictive back gesture visuals (settings sheet,
 * inner tool overlays, and top-level workspace card reveal) decoupled from screen routing.
 */
internal class PredictiveBackCoordinator(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding
) {
    private class PredictiveBackOutlineProvider(var radius: Float = 0f) : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val w = view.width
            val h = view.height
            if (w > 0 && h > 0) {
                outline.setRoundRect(0, 0, w, h, radius.coerceAtLeast(0f))
            } else {
                outline.setEmpty()
            }
        }
    }

    private val outlineProvider = PredictiveBackOutlineProvider()
    private var isPredictiveForSettings = false
    private var isPredictiveForInnerTool = false
    private var isPredictiveForWorkspace = false
    private var activeTargetView: View? = null
    private var underlyingDestinationView: View? = null
    private var lastSwipeEdgeSign: Float = 1f

    fun onBackStarted(
        backEvent: BackEventCompat,
        currentScreen: ScreenState,
        activeView: View?,
        resolveDestinationView: () -> View
    ) {
        if (ExpressiveMotion.isReducedMotion(activity)) return

        val edgeSign = if (backEvent.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        lastSwipeEdgeSign = edgeSign

        if (binding.containerSettings.isVisible) {
            isPredictiveForSettings = true
            isPredictiveForInnerTool = false
            isPredictiveForWorkspace = false
            activeTargetView = binding.containerSettings
            underlyingDestinationView = null
            return
        }

        val mainAct = activity as? MainActivity
        if (mainAct?.canHandleInnerToolBack() == true) {
            isPredictiveForSettings = false
            isPredictiveForInnerTool = true
            isPredictiveForWorkspace = false
            activeTargetView = mainAct.getInnerToolPredictiveView()
            underlyingDestinationView = null
            return
        }

        isPredictiveForSettings = false
        isPredictiveForInnerTool = false
        if (activeView != null && activeView.isVisible) {
            isPredictiveForWorkspace = true
            activeTargetView = activeView

            val destView = resolveDestinationView()
            val w = (activeView.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels).toFloat()
            if (destView !== activeView) {
                underlyingDestinationView = destView
                destView.visibility = View.VISIBLE
                destView.scaleX = 0.94f
                destView.scaleY = 0.94f
                destView.alpha = 0.72f
                destView.elevation = 0f
                destView.translationZ = 0f
                destView.translationX = -edgeSign * (w * 0.14f)
            } else {
                underlyingDestinationView = null
            }

            val density = activeView.resources.displayMetrics.density
            activeView.elevation = 16f * density
            activeView.translationZ = 16f * density
            activeView.alpha = 1f
            outlineProvider.radius = 0f
            activeView.outlineProvider = outlineProvider
            activeView.clipToOutline = true
        } else {
            clearState()
        }
    }

    fun onBackProgressed(backEvent: BackEventCompat) {
        val progress = backEvent.progress.coerceIn(0f, 1f)
        val edge = backEvent.swipeEdge
        val edgeSign = if (edge == BackEventCompat.EDGE_LEFT) 1f else -1f
        lastSwipeEdgeSign = edgeSign

        if (isPredictiveForSettings) {
            val target = activeTargetView ?: return
            val width = target.width.toFloat().coerceAtLeast(100f)
            target.translationX = progress * width
            binding.scrimSettings.alpha = (0.6f * (1f - progress)).coerceAtLeast(0f)
            return
        }

        if (isPredictiveForInnerTool) {
            (activity as? MainActivity)?.handleInnerToolBackProgressed(progress, edge)
            return
        }

        if (isPredictiveForWorkspace) {
            val v = activeTargetView ?: return
            val density = v.resources.displayMetrics.density
            val w = v.width.toFloat().coerceAtLeast(300f)

            val scale = 1f - (progress * 0.10f)
            v.scaleX = scale
            v.scaleY = scale
            v.translationX = progress * edgeSign * (w * 0.34f)

            outlineProvider.radius = progress * 28f * density
            v.invalidateOutline()

            underlyingDestinationView?.let { dest ->
                dest.scaleX = 0.94f + (progress * 0.06f)
                dest.scaleY = 0.94f + (progress * 0.06f)
                dest.alpha = 0.72f + (progress * 0.28f)
                dest.translationX = -edgeSign * (w * 0.14f) * (1f - progress)
            }
        }
    }

    fun onBackCancelled() {
        if (isPredictiveForSettings && activeTargetView != null) {
            activeTargetView?.animate()
                ?.translationX(0f)
                ?.setDuration(180L)
                ?.setInterpolator(FastOutSlowInInterpolator())
                ?.start()
            binding.scrimSettings.animate()
                ?.alpha(0.6f)
                ?.setDuration(180L)
                ?.start()
        }

        if (isPredictiveForInnerTool) {
            (activity as? MainActivity)?.handleInnerToolBackCancelled()
        }

        if (isPredictiveForWorkspace) {
            activeTargetView?.let { v ->
                val w = v.width.toFloat().coerceAtLeast(300f)
                v.animate()
                    ?.scaleX(1f)
                    ?.scaleY(1f)
                    ?.translationX(0f)
                    ?.setDuration(200L)
                    ?.setInterpolator(FastOutSlowInInterpolator())
                    ?.withEndAction {
                        v.clipToOutline = false
                        v.elevation = 0f
                        v.translationZ = 0f
                        v.outlineProvider = ViewOutlineProvider.BACKGROUND
                    }
                    ?.start()

                underlyingDestinationView?.let { dest ->
                    dest.animate()
                        ?.alpha(0f)
                        ?.scaleX(0.94f)
                        ?.scaleY(0.94f)
                        ?.translationX(-lastSwipeEdgeSign * w * 0.14f)
                        ?.setDuration(180L)
                        ?.setInterpolator(FastOutSlowInInterpolator())
                        ?.withEndAction {
                            dest.visibility = View.GONE
                            dest.scaleX = 1f
                            dest.scaleY = 1f
                            dest.alpha = 1f
                            dest.translationX = 0f
                        }
                        ?.start()
                }
            }
        }
        clearState()
    }

    /**
     * Captures optional pop-transition coordinates before back commit and resets predictive flags.
     */
    fun consumeWorkspacePopStart(): NavigationMotionController.PopStartState? {
        val popStart = if (isPredictiveForWorkspace && activeTargetView != null) {
            val v = activeTargetView!!
            val dest = underlyingDestinationView
            NavigationMotionController.PopStartState(
                topTranslationX = v.translationX,
                topScale = v.scaleX,
                topCornerRadius = outlineProvider.radius,
                underTranslationX = dest?.translationX ?: Float.NaN,
                underScale = dest?.scaleX ?: 0.94f,
                underAlpha = dest?.alpha ?: 0.72f,
                exitDirectionSign = lastSwipeEdgeSign
            )
        } else {
            resetViews(activeTargetView, underlyingDestinationView)
            null
        }
        clearState()
        return popStart
    }

    fun resetSettingsPreviewPosition() {
        if (isPredictiveForSettings) {
            activeTargetView?.translationX = 0f
        }
        clearState()
    }

    fun clearState() {
        isPredictiveForSettings = false
        isPredictiveForInnerTool = false
        isPredictiveForWorkspace = false
        activeTargetView = null
        underlyingDestinationView = null
    }

    private fun resetViews(target: View?, dest: View?) {
        target?.let { v ->
            v.scaleX = 1f
            v.scaleY = 1f
            v.translationX = 0f
            v.translationZ = 0f
            v.elevation = 0f
            v.alpha = 1f
            v.clipToOutline = false
            v.outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        dest?.let { d ->
            if (d !== target) {
                d.visibility = View.GONE
            }
            d.scaleX = 1f
            d.scaleY = 1f
            d.alpha = 1f
            d.elevation = 0f
            d.translationZ = 0f
            d.translationX = 0f
        }
    }
}
