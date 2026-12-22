package com.veilframe.app.navigation

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import androidx.activity.BackEventCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.ui.motion.ExpressiveMotion
import com.veilframe.app.ui.motion.NavigationMotionController

/**
 * Coordinates the single active predictive-back / transition session across Workspace sheets,
 * Settings overlay, inner tool sub-modes, and exit-confirmation guards.
 *
 * All transforms are delegated to [WorkspaceSurfaceRenderer] using one shared horizontal
 * displacement model (`scale = 1`, `alpha = 1`, `radius = 0`, explicit destination clip strip)
 * without mutating the navigation back stack during preview.
 */
internal class PredictiveBackCoordinator(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val onInnerToolProgress: (progress: Float, edge: Int) -> Unit = { _, _ -> },
    private val onInnerToolCancel: () -> Unit = {}
) {
    private val interpolator = WorkspaceSurfaceRenderer.createDeceleratedInterpolator()

    private var activeAnimator: ValueAnimator? = null
    private var nextSessionId: Long = 0L
    private var isDestroyed: Boolean = false

    var transitionGeneration: Long = 0L
        private set

    var activeSession: BackSession? = null
        private set

    val currentState: TransitionState
        get() = activeSession?.state ?: TransitionState.IDLE

    fun isBlockingInteraction(): Boolean =
        when (currentState) {
            TransitionState.PREVIEWING,
            TransitionState.CANCELLING,
            TransitionState.COMMITTING -> true
            TransitionState.IDLE,
            TransitionState.PREPARING,
            TransitionState.AWAITING_CONFIRMATION -> false
        }

    fun onBackStarted(
        backEvent: BackEventCompat,
        action: BackAction,
        sourceScreen: ScreenState,
        outgoingSurface: View,
        prepareDestinationSurface: (ScreenState) -> View,
        resolveChrome: (source: ScreenState, destination: ScreenState) -> ChromeSurfaceBinding,
        stackVersion: Long,
        commitOnFinish: () -> Unit
    ) {
        if (isDestroyed) return

        NavigationMotionController.cancelActiveTransition()
        normalizeActiveTransition(commitPendingIfCommitting = true)

        val generation = ++transitionGeneration
        val sessionId = ++nextSessionId
        val edge = BackEdge.fromSwipeEdge(backEvent.swipeEdge)
        val viewportW = (binding.rootCoordinator.width.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.widthPixels).toFloat()
        val viewportH = (binding.rootCoordinator.height.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.heightPixels).toFloat()

        when (action) {
            is BackAction.SystemBack -> {
                activeSession = null
            }

            is BackAction.RequestExitConfirmation,
            is BackAction.NavigateMarkdownHistory -> {
                // Never expose destination or mutate/release resources while confirmation is needed.
                activeSession = BackSession(
                    id = sessionId,
                    generation = generation,
                    action = action,
                    sourceScreen = sourceScreen,
                    destinationScreen = sourceScreen,
                    outgoingSurface = outgoingSurface,
                    destinationSurface = outgoingSurface,
                    chrome = ChromeSurfaceBinding(),
                    edge = edge,
                    viewportWidth = viewportW,
                    viewportHeight = viewportH,
                    stackVersion = stackVersion,
                    isEdgeRevealSupported = false,
                    snapshots = emptyMap(),
                    commitOnFinish = commitOnFinish,
                    displacement = 0f,
                    state = if (action is BackAction.RequestExitConfirmation) {
                        TransitionState.AWAITING_CONFIRMATION
                    } else {
                        TransitionState.PREPARING
                    }
                )
            }

            is BackAction.CloseInnerTool -> {
                val tracked = listOfNotNull(outgoingSurface, action.previewView).distinct()
                activeSession = BackSession(
                    id = sessionId,
                    generation = generation,
                    action = action,
                    sourceScreen = sourceScreen,
                    destinationScreen = sourceScreen,
                    outgoingSurface = outgoingSurface,
                    destinationSurface = outgoingSurface,
                    chrome = ChromeSurfaceBinding(),
                    edge = edge,
                    viewportWidth = viewportW,
                    viewportHeight = viewportH,
                    stackVersion = stackVersion,
                    isEdgeRevealSupported = false,
                    snapshots = tracked.associateWith(ViewVisualSnapshot::capture),
                    commitOnFinish = commitOnFinish,
                    displacement = 0f,
                    state = if (action.previewView != null) {
                        TransitionState.PREVIEWING
                    } else {
                        TransitionState.PREPARING
                    }
                )
            }

            is BackAction.CloseSettings -> {
                val destinationSurface = prepareDestinationSurface(sourceScreen)
                val unsafe = destinationSurface === outgoingSurface ||
                    WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(destinationSurface)
                val edgeRevealSupported = !ExpressiveMotion.isReducedMotion(activity) && !unsafe
                val snapshots = if (edgeRevealSupported) {
                    listOf(outgoingSurface, destinationSurface, binding.scrimSettings)
                        .distinct()
                        .associateWith(ViewVisualSnapshot::capture)
                } else {
                    emptyMap()
                }
                val session = BackSession(
                    id = sessionId,
                    generation = generation,
                    action = action,
                    sourceScreen = sourceScreen,
                    destinationScreen = sourceScreen,
                    outgoingSurface = outgoingSurface,
                    destinationSurface = destinationSurface,
                    chrome = ChromeSurfaceBinding(),
                    edge = edge,
                    viewportWidth = viewportW,
                    viewportHeight = viewportH,
                    stackVersion = stackVersion,
                    isEdgeRevealSupported = edgeRevealSupported,
                    snapshots = snapshots,
                    commitOnFinish = commitOnFinish,
                    displacement = 0f,
                    state = if (edgeRevealSupported) TransitionState.PREVIEWING else TransitionState.PREPARING
                )
                activeSession = session
                if (edgeRevealSupported) {
                    binding.scrimSettings.visibility = View.GONE
                    WorkspaceSurfaceRenderer.prepareSessionSurfaces(session, binding.rootCoordinator)
                }
            }

            is BackAction.WorkspacePop -> {
                val destScreen = action.destination
                val destinationSurface = prepareDestinationSurface(destScreen)
                val sameRootSurface = destinationSurface === outgoingSurface
                val unsafeCompositing = sameRootSurface ||
                    WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(outgoingSurface) ||
                    WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(destinationSurface)
                val edgeRevealSupported = !ExpressiveMotion.isReducedMotion(activity) && !unsafeCompositing

                if (!edgeRevealSupported) {
                    activeSession = BackSession(
                        id = sessionId,
                        generation = generation,
                        action = action,
                        sourceScreen = sourceScreen,
                        destinationScreen = destScreen,
                        outgoingSurface = outgoingSurface,
                        destinationSurface = destinationSurface,
                        chrome = ChromeSurfaceBinding(),
                        edge = edge,
                        viewportWidth = viewportW,
                        viewportHeight = viewportH,
                        stackVersion = stackVersion,
                        isEdgeRevealSupported = false,
                        snapshots = emptyMap(),
                        commitOnFinish = commitOnFinish,
                        displacement = 0f,
                        state = TransitionState.PREPARING
                    )
                    return
                }

                val chrome = resolveChrome(sourceScreen, destScreen)
                val extraViews = if (sourceScreen != ScreenState.TOOL && destScreen != ScreenState.TOOL) {
                    listOf(binding.toolbarTool)
                } else {
                    emptyList()
                }
                val trackedViews = buildList {
                    add(outgoingSurface)
                    add(destinationSurface)
                    addAll(chrome.stationaryDestinationChrome)
                    addAll(chrome.slidingOutgoingChrome)
                    addAll(chrome.sharedAboveContentChrome)
                    addAll(chrome.zeroElevationDuringPreview)
                    addAll(extraViews)
                }.distinct()

                val session = BackSession(
                    id = sessionId,
                    generation = generation,
                    action = action,
                    sourceScreen = sourceScreen,
                    destinationScreen = destScreen,
                    outgoingSurface = outgoingSurface,
                    destinationSurface = destinationSurface,
                    chrome = chrome,
                    edge = edge,
                    viewportWidth = viewportW,
                    viewportHeight = viewportH,
                    stackVersion = stackVersion,
                    isEdgeRevealSupported = true,
                    snapshots = trackedViews.associateWith(ViewVisualSnapshot::capture),
                    commitOnFinish = commitOnFinish,
                    displacement = 0f,
                    state = TransitionState.PREVIEWING
                )
                activeSession = session
                if (sourceScreen != ScreenState.TOOL && destScreen != ScreenState.TOOL) {
                    binding.toolbarTool.visibility = View.GONE
                }
                WorkspaceSurfaceRenderer.prepareSessionSurfaces(session, binding.rootCoordinator)
            }
        }
    }

    fun onBackProgressed(backEvent: BackEventCompat) {
        if (isDestroyed) return
        val session = activeSession ?: return
        if (!session.isGenerationValid(transitionGeneration)) return

        if (session.action is BackAction.CloseInnerTool) {
            onInnerToolProgress(backEvent.progress.coerceIn(0f, 1f), backEvent.swipeEdge)
            return
        }

        if (session.state != TransitionState.PREVIEWING || !session.isEdgeRevealSupported) return

        val distance = WorkspaceSurfaceRenderer.computeDisplacement(
            rawProgress = backEvent.progress,
            viewportWidth = session.viewportWidth,
            interpolator = interpolator
        )
        WorkspaceSurfaceRenderer.renderDisplacement(session, distance, binding.rootCoordinator)
    }

    fun onBackCancelled() {
        val session = activeSession ?: return
        cancelActiveAnimatorOnly()

        if (session.action is BackAction.CloseInnerTool) {
            transitionGeneration++
            activeSession = null
            onInnerToolCancel()
            return
        }

        if (isDestroyed ||
            session.state != TransitionState.PREVIEWING ||
            !session.isEdgeRevealSupported ||
            session.displacement <= 0f
        ) {
            restoreSnapshotsAndClear(session)
            return
        }

        val generation = ++transitionGeneration
        val cancellingSession = session.copy(generation = generation, state = TransitionState.CANCELLING)
        activeSession = cancellingSession
        val startDisplacement = cancellingSession.displacement
        val durationMs = WorkspaceSurfaceRenderer.computeCancelDurationMs(
            currentDisplacement = startDisplacement,
            viewportWidth = cancellingSession.viewportWidth
        )

        if (durationMs <= 0L || ExpressiveMotion.isReducedMotion(activity)) {
            restoreSnapshotsAndClear(cancellingSession)
            return
        }

        var cancelledExternally = false
        val anim = ValueAnimator.ofFloat(startDisplacement, 0f).apply {
            duration = durationMs
            interpolator = this@PredictiveBackCoordinator.interpolator
            addUpdateListener { va ->
                if (!cancellingSession.isGenerationValid(transitionGeneration)) return@addUpdateListener
                val d = va.animatedValue as Float
                WorkspaceSurfaceRenderer.renderDisplacement(
                    session = cancellingSession,
                    distancePx = d,
                    containerView = binding.rootCoordinator
                )
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelledExternally = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    activeAnimator = null
                    if (!cancelledExternally && cancellingSession.isGenerationValid(transitionGeneration)) {
                        restoreSnapshotsAndClear(cancellingSession)
                    }
                }
            })
        }
        activeAnimator = anim
        anim.start()
    }

    fun onBackPressed(
        requiresExitConfirmationNow: () -> Boolean,
        onExecuteSettingsClose: () -> Unit,
        onExecuteInnerTool: () -> Unit,
        onExecuteMarkdownBack: () -> Unit,
        onExecuteConfirmationDialog: () -> Unit,
        onFallbackStandardBack: () -> Unit
    ) {
        val session = activeSession
        if (session?.action is BackAction.RequestExitConfirmation || requiresExitConfirmationNow()) {
            normalizeActiveTransition(commitPendingIfCommitting = false)
            onExecuteConfirmationDialog()
            return
        }

        if (session == null) {
            onFallbackStandardBack()
            return
        }

        when (session.action) {
            is BackAction.CloseInnerTool -> {
                cancelActiveAnimatorOnly()
                restoreSnapshotsAndClear(session)
                onExecuteInnerTool()
            }

            is BackAction.NavigateMarkdownHistory -> {
                cancelActiveAnimatorOnly()
                restoreSnapshotsAndClear(session)
                onExecuteMarkdownBack()
            }

            is BackAction.RequestExitConfirmation -> {
                normalizeActiveTransition(commitPendingIfCommitting = false)
                onExecuteConfirmationDialog()
            }

            is BackAction.SystemBack -> {
                restoreSnapshotsAndClear(session)
                onFallbackStandardBack()
            }

            is BackAction.CloseSettings -> {
                if (session.state == TransitionState.PREVIEWING &&
                    session.isEdgeRevealSupported &&
                    !ExpressiveMotion.isReducedMotion(activity)
                ) {
                    animateSessionToCommit(session, commitAction = onExecuteSettingsClose)
                } else {
                    restoreSnapshotsAndClear(session)
                    onExecuteSettingsClose()
                }
            }

            is BackAction.WorkspacePop -> {
                if (session.state == TransitionState.PREVIEWING &&
                    session.isEdgeRevealSupported &&
                    !ExpressiveMotion.isReducedMotion(activity)
                ) {
                    animateSessionToCommit(session, commitAction = session.commitOnFinish)
                } else {
                    restoreSnapshotsAndClear(session)
                    onFallbackStandardBack()
                }
            }
        }
    }

    private fun animateSessionToCommit(
        session: BackSession,
        commitAction: () -> Unit
    ) {
        cancelActiveAnimatorOnly()
        val generation = ++transitionGeneration
        val commitSession = session.copy(
            generation = generation,
            state = TransitionState.COMMITTING,
            commitOnFinish = commitAction
        )
        activeSession = commitSession

        val startDisplacement = commitSession.displacement
        val endDisplacement = commitSession.viewportWidth
        val durationMs = WorkspaceSurfaceRenderer.computeRemainingDurationMs(
            currentDisplacement = startDisplacement,
            viewportWidth = endDisplacement
        )

        if (durationMs <= 0L || ExpressiveMotion.isReducedMotion(activity)) {
            finishCommittedSession(commitSession)
            return
        }

        var cancelledExternally = false
        val anim = ValueAnimator.ofFloat(startDisplacement, endDisplacement).apply {
            duration = durationMs
            interpolator = this@PredictiveBackCoordinator.interpolator
            addUpdateListener { va ->
                if (!commitSession.isGenerationValid(transitionGeneration)) return@addUpdateListener
                val d = va.animatedValue as Float
                WorkspaceSurfaceRenderer.renderDisplacement(
                    session = commitSession,
                    distancePx = d,
                    containerView = binding.rootCoordinator
                )
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelledExternally = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    activeAnimator = null
                    if (!cancelledExternally && commitSession.isGenerationValid(transitionGeneration)) {
                        finishCommittedSession(commitSession)
                    }
                }
            })
        }
        activeAnimator = anim
        anim.start()
    }

    /**
     * Resolves any interrupted gesture or running transition animator cleanly so a subsequent
     * gesture, programmatic route switch, or dialog prompt never collides with stale transforms.
     */
    fun normalizeActiveTransition(commitPendingIfCommitting: Boolean = true) {
        cancelActiveAnimatorOnly()
        val session = activeSession ?: return
        if (commitPendingIfCommitting && session.state == TransitionState.COMMITTING) {
            finishCommittedSession(session)
        } else {
            restoreSnapshotsAndClear(session)
        }
    }

    fun clearState() {
        cancelActiveAnimatorOnly()
        val session = activeSession
        if (session != null) {
            restoreSnapshotsAndClear(session)
        } else {
            transitionGeneration++
        }
    }

    fun onDestroy() {
        isDestroyed = true
        cancelActiveAnimatorOnly()
        transitionGeneration++
        val session = activeSession
        activeSession = null
        session?.snapshots?.values?.forEach { snapshot ->
            snapshot.view.animate().cancel()
            snapshot.view.clipBounds = null
        }
    }

    private fun cancelActiveAnimatorOnly() {
        val anim = activeAnimator
        activeAnimator = null
        anim?.removeAllUpdateListeners()
        anim?.removeAllListeners()
        anim?.cancel()
    }

    private fun restoreSnapshotsAndClear(session: BackSession) {
        transitionGeneration++
        activeSession = null
        if (session.snapshots.isEmpty()) {
            WorkspaceSurfaceRenderer.clearVisualOverrides(session.outgoingSurface)
            return
        }
        session.snapshots.values.forEach { snapshot ->
            snapshot.restore()
        }
    }

    private fun finishCommittedSession(session: BackSession) {
        transitionGeneration++
        activeSession = null

        val allTouchedViews = buildList {
            add(session.outgoingSurface)
            add(session.destinationSurface)
            addAll(session.chrome.stationaryDestinationChrome)
            addAll(session.chrome.slidingOutgoingChrome)
            addAll(session.chrome.sharedAboveContentChrome)
            addAll(session.chrome.zeroElevationDuringPreview)
            if (session.action == BackAction.CloseSettings) {
                add(binding.scrimSettings)
            }
        }.distinct().toTypedArray()

        WorkspaceSurfaceRenderer.clearVisualOverrides(*allTouchedViews)
        if (session.action != BackAction.CloseSettings) {
            session.outgoingSurface.visibility = View.GONE
            session.chrome.slidingOutgoingChrome.forEach { it.visibility = View.GONE }
        } else {
            // Hide Settings immediately so the commit callback does not replay close from x=0.
            session.outgoingSurface.visibility = View.GONE
            binding.scrimSettings.visibility = View.GONE
        }

        session.commitOnFinish()
    }
}
