package com.veilframe.app.navigation

import android.view.View
import android.view.ViewOutlineProvider
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationBarView
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.databinding.*
import com.veilframe.app.ui.motion.NavigationMotionController
import com.veilframe.app.ui.insets.AdaptiveNavigationPolicy
import com.veilframe.app.workspace.SecondaryWorkspace
import com.veilframe.app.workspace.WorkspaceHost

/**
 * Controller orchestrating top-level screen navigation, view visibility toggles,
 * bottom navigation / rail state, and system back-press routing for the VeilFrame Mobile Hub.
 */
class MainNavigationController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val workspaceHost: WorkspaceHost,
    private val onSaveActiveToolState: () -> Unit,
    private val onPauseVideoPlayback: () -> Unit,
    private val onHomeScreenEntered: () -> Unit,
    private val onMarkdownBackPressed: () -> Boolean = { false },
    private val onLibraryScreenEntered: (() -> Unit)? = null
) {
    var currentScreen: ScreenState = ScreenState.HOME
        private set
    var previousScreen: ScreenState = ScreenState.HOME
        private set

    /** Authoritative originating tab/root screen for currently open workspace */
    var workspaceOriginScreen: ScreenState = ScreenState.HOME
        private set

    /** Transactional back stack preserving intermediate transitions */
    private val screenBackStack = NavigationRouteStack()

    private var isNavigatingBack = false
    private var transitionEpoch = 0L
    private var stackVersion = 0L
    private var handledExitScreen: ScreenState? = null
    private var isSyncingBottomNav = false
    var isRestoringState: Boolean = false
    private var suppressNextTransitionAnimation = false

    private val predictiveBack = PredictiveBackCoordinator(
        activity = activity,
        binding = binding,
        onInnerToolProgress = { progress, edge ->
            (activity as? MainActivity)?.handleInnerToolBackProgressed(progress, edge)
        },
        onInnerToolCancel = {
            (activity as? MainActivity)?.handleInnerToolBackCancelled()
        }
    )

    @Volatile
    private var isHandlingWorkStatePrompt = false

    private fun proceedAfterExitAction(screen: ScreenState, action: () -> Unit, onProceed: () -> Unit) {
        val previous = handledExitScreen
        handledExitScreen = screen
        try {
            action()
            onProceed()
        } finally {
            handledExitScreen = previous
        }
    }

    fun isRootScreen(screen: ScreenState): Boolean =
        screen in setOf(ScreenState.HOME, ScreenState.TOOLS, ScreenState.LIBRARY, ScreenState.TOOL)

    private fun recordNavigationTo(newScreen: ScreenState) {
        if (isNavigatingBack) {
            previousScreen = currentScreen
            currentScreen = newScreen
            screenBackStack.captureCurrent(activity, newScreen)
            updateBackCallbackState()
            return
        }
        if (currentScreen != newScreen) {
            if (isRootScreen(currentScreen)) {
                workspaceOriginScreen = currentScreen
            }
            screenBackStack.addLast(currentScreen)
            stackVersion++
            previousScreen = currentScreen
            currentScreen = newScreen
            updateBackCallbackState()
        }
        screenBackStack.captureCurrent(activity, newScreen)
    }

    internal fun setScreenForTesting(newScreen: ScreenState) {
        if (currentScreen != newScreen) {
            currentScreen = newScreen
            updateBackCallbackState()
        }
    }

    internal fun getBackStackForTesting(): List<ScreenState> = screenBackStack.toList()

    internal fun saveHistory(): NavigationHistory {
        screenBackStack.captureCurrent(activity, currentScreen)
        return screenBackStack.history(currentScreen, previousScreen, workspaceOriginScreen)
    }

    /** Restore only history: workspace activation has already reconstructed the visible destination. */
    internal fun restoreHistory(history: NavigationHistory) {
        if (history.current != currentScreen || !history.isValid()) return
        screenBackStack.install(history)
        screenBackStack.captureCurrent(activity, currentScreen)
        previousScreen = history.previous
        workspaceOriginScreen = history.origin
        stackVersion++
        updateBackCallbackState()
    }

    private fun getRootOrWorkspaceView(screen: ScreenState): View = when (screen) {
        ScreenState.HOME -> binding.scrollHome
        else -> getActiveViewForScreen(screen) ?: binding.scrollHome
    }

    fun getActiveViewForScreen(screen: ScreenState = currentScreen): View? = when (screen) {
        ScreenState.TOOL -> binding.scrollTool
        ScreenState.IMAGE_STUDIO -> binding.layoutImageStudio.root
        ScreenState.VIDEO_STUDIO -> binding.layoutVideoStudio.root
        ScreenState.IMAGE_UPSCALER -> workspaceHost.imageUpscalerRoot
        ScreenState.MARKDOWN_VIEWER -> binding.layoutMarkdownViewer.layoutMarkdownRoot
        ScreenState.QR_STUDIO -> workspaceHost.qrStudioRoot
        ScreenState.TOOLS -> binding.layoutToolsCatalogue.scrollToolsCatalogue
        ScreenState.LIBRARY -> binding.layoutLibrary.scrollLibrary
        ScreenState.DOCUMENT_SCANNER_ENTRY,
        ScreenState.DOCUMENT_SCANNER_CAMERA,
        ScreenState.DOCUMENT_SCANNER_PAGES,
        ScreenState.DOCUMENT_SCANNER_EDITOR,
        ScreenState.DOCUMENT_SCANNER_EXPORT -> workspaceHost.docScannerRoot
        ScreenState.BACKGROUND_REMOVER -> workspaceHost.backgroundRemoverRoot
        ScreenState.IMAGE_QUALITY -> binding.layoutImageQuality.layoutImageQualityRoot
        ScreenState.MOTION_LAB -> workspaceHost.motionLabRoot
        ScreenState.PROVENANCE -> workspaceHost.provenanceRoot
        ScreenState.PDF_SIGNATURE -> workspaceHost.pdfSignatureRoot
        ScreenState.PDF_UNLOCK -> workspaceHost.pdfUnlockRoot
        ScreenState.PDF_STUDIO -> workspaceHost.pdfStudioRoot
        ScreenState.PDF_WATERMARK -> workspaceHost.pdfWatermarkRoot
        ScreenState.PDF_EXTRACT_TEXT -> workspaceHost.pdfExtractTextRoot
        ScreenState.PDF_EXTRACT_PAGES -> workspaceHost.pdfExtractPagesRoot
        ScreenState.PDF_FLATTEN -> workspaceHost.pdfFlattenRoot
        ScreenState.PDF_IMPOSITION -> workspaceHost.pdfImpositionRoot
        ScreenState.PDF_QUICK_TOOL -> workspaceHost.pdfQuickToolRoot
        ScreenState.HOME -> null
    }

    /** Prepares a workspace View for stationary behind-page preview without mutating active state. */
    private fun prepareSurfaceForPreview(screen: ScreenState): View {
        val secondary = WorkspaceSurfaceRenderer.secondaryWorkspaceForScreen(screen)
        val root = if (secondary != null) {
            workspaceHost.prepareForPreview(secondary)
        } else {
            val view = getRootOrWorkspaceView(screen)
            WorkspaceSurfaceRenderer.ensureOpaqueBackground(view)
            view
        }
        when (screen) {
            ScreenState.IMAGE_STUDIO -> binding.layoutImageStudio.scrollImageStudio.visibility = View.VISIBLE
            ScreenState.VIDEO_STUDIO -> binding.layoutVideoStudio.scrollVideoStudio.visibility = View.VISIBLE
            else -> Unit
        }
        return root
    }

    private fun resolveChromeForTransition(
        sourceScreen: ScreenState,
        destinationScreen: ScreenState
    ): ChromeSurfaceBinding = WorkspaceSurfaceRenderer.resolveChromeForTransition(
        binding = binding,
        activeNavBar = activeNavBar(),
        sourceScreen = sourceScreen,
        destinationScreen = destinationScreen
    )

    private fun requiresExitConfirmationForScreen(screen: ScreenState): Boolean {
        val mainAct = activity as? MainActivity ?: return false
        if (BackActionResolver.isRootDestination(screen)) return false
        val contract = mainAct.getActiveToolWorkContract(screen) ?: return false
        return contract.isProcessing || contract.hasPickedMedia() || contract.hasUnsavedWork()
    }

    internal fun currentBackResolutionInput(): BackResolutionInput {
        val mainAct = activity as? MainActivity
        return BackResolutionInput(
            currentScreen = currentScreen,
            isSettingsOpen = binding.containerSettings.isVisible,
            isHandlingWorkStatePrompt = isHandlingWorkStatePrompt,
            isInnerToolHandlingBack = mainAct?.canHandleInnerToolBack() == true,
            innerToolPreviewView = mainAct?.getInnerToolPredictiveView(),
            isMarkdownSearchActive = mainAct?.isMarkdownSearchActive() == true,
            isMarkdownModified = mainAct?.isMarkdownModified() == true,
            isToolWorkConfirmationRequired = requiresExitConfirmationForScreen(currentScreen),
            hasBackStack = screenBackStack.isNotEmpty(),
            peekBackStack = screenBackStack.peekLast(),
            workspaceOriginScreen = workspaceOriginScreen
        )
    }

    fun isBlockingTouchForTransition(): Boolean = predictiveBack.isBlockingInteraction()

    internal fun rootTabSwipeContent(): View? {
        if (isRestoringState || isHandlingWorkStatePrompt || binding.containerSettings.isVisible ||
            isBlockingTouchForTransition()) return null
        return when (currentScreen) {
            ScreenState.HOME -> binding.scrollHome
            ScreenState.TOOLS -> binding.layoutToolsCatalogue.root
            ScreenState.LIBRARY -> binding.layoutLibrary.scrollLibrary
            else -> null
        }
    }

    internal fun navigateRootTabBySwipe(target: ScreenState) {
        if (rootTabSwipeContent() == null) return
        when (target) {
            ScreenState.HOME -> if (currentScreen != ScreenState.HOME) performBackNavigation { showHomeScreen() }
            ScreenState.TOOLS -> if (currentScreen != ScreenState.TOOLS) {
                (activity as? MainActivity)?.clearHomeFileIntake()
                performBackNavigation { showToolsScreen() }
            }
            ScreenState.LIBRARY -> if (currentScreen != ScreenState.LIBRARY) {
                (activity as? MainActivity)?.clearHomeFileIntake()
                performBackNavigation { showLibraryScreen() }
            }
            else -> Unit
        }
    }

    internal fun getTransitionState(): TransitionState = predictiveBack.currentState

    internal fun getActiveBackSession(): BackSession? = predictiveBack.activeSession

    internal fun resetRootTabGestures() {
        (binding.scrollHome as? RootTabScrollView)?.resetTabGesture()
        binding.layoutToolsCatalogue.root.resetTabGesture()
    }

    fun onDestroy() {
        resetRootTabGestures()
        predictiveBack.onDestroy()
        NavigationMotionController.cancelActiveTransition()
    }

    val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            NavigationMotionController.cancelActiveTransition()
            predictiveBack.normalizeActiveTransition(commitPendingIfCommitting = true)

            val action = BackActionResolver.resolve(currentBackResolutionInput())
            val outgoingSurface = if (action is BackAction.CloseSettings) {
                binding.containerSettings
            } else {
                getRootOrWorkspaceView(currentScreen)
            }
            predictiveBack.onBackStarted(
                backEvent = backEvent,
                action = action,
                sourceScreen = currentScreen,
                outgoingSurface = outgoingSurface,
                prepareDestinationSurface = ::prepareSurfaceForPreview,
                resolveChrome = ::resolveChromeForTransition,
                stackVersion = stackVersion,
                commitOnFinish = {
                    if (action is BackAction.CloseSettings) {
                        binding.containerSettings.translationX = binding.rootCoordinator.width.toFloat().coerceAtLeast(1f)
                        (activity as? MainActivity)?.closeSettingsOverlay()
                            ?: NavigationMotionController.closeSettings(
                                binding.containerSettings,
                                binding.scrimSettings
                            )
                        updateBackCallbackState()
                    } else {
                        suppressNextTransitionAnimation = true
                        try {
                            doActualBackNavigation()
                        } finally {
                            suppressNextTransitionAnimation = false
                        }
                    }
                }
            )
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            predictiveBack.onBackProgressed(backEvent)
        }

        override fun handleOnBackCancelled() {
            predictiveBack.onBackCancelled()
        }

        override fun handleOnBackPressed() {
            val mainAct = activity as? MainActivity
            predictiveBack.onBackPressed(
                requiresExitConfirmationNow = {
                    BackActionResolver.resolve(currentBackResolutionInput()) is BackAction.RequestExitConfirmation
                },
                onExecuteSettingsClose = {
                    if (binding.containerSettings.translationX != 0f) {
                        binding.containerSettings.translationX = binding.rootCoordinator.width.toFloat().coerceAtLeast(1f)
                    }
                    mainAct?.closeSettingsOverlay() ?: NavigationMotionController.closeSettings(
                        binding.containerSettings,
                        binding.scrimSettings
                    )
                    updateBackCallbackState()
                },
                onExecuteInnerTool = {
                    mainAct?.handleToolBackPressed(currentScreen)
                    updateBackCallbackState()
                },
                onExecuteMarkdownBack = {
                    onMarkdownBackPressed()
                    updateBackCallbackState()
                },
                onExecuteConfirmationDialog = {
                    performBackNavigation()
                },
                onFallbackStandardBack = {
                    performBackNavigation()
                }
            )
        }
    }

    fun updateBackCallbackState() {
        val isSettingsOpen = binding.containerSettings.isVisible
        val isToolHandlingBack = (activity as? MainActivity)?.canHandleInnerToolBack() == true
        val isNotHomeScreen = currentScreen != ScreenState.HOME
        val hasBackStack = screenBackStack.isNotEmpty()

        val shouldBeEnabled = isSettingsOpen || isToolHandlingBack || isNotHomeScreen || hasBackStack
        if (backCallback.isEnabled != shouldBeEnabled) {
            backCallback.isEnabled = shouldBeEnabled
        }
    }

    fun init() {
        activity.onBackPressedDispatcher.addCallback(activity, backCallback)
        updateBackCallbackState()

        binding.btnBackToHome.setOnClickListener {
            performBackNavigation { showHomeScreen() }
        }

        configureNavigationBar(binding.bottomNavigation)
        configureNavigationBar(binding.navigationRail)
        binding.rootCoordinator.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refreshAdaptiveChrome() }
        for (host in listOf(binding.scrollHome, binding.layoutToolsCatalogue.root)) {
            (host as? RootTabScrollView)?.bindTabNavigation(
                current = { currentScreen.takeIf { rootTabSwipeContent() === host } },
                navigate = ::navigateRootTabBySwipe
            )
        }
        val libraryRv = binding.layoutLibrary.scrollLibrary
        val librarySwipe = RootTabSwipeCoordinator(activity)
        var libraryOwnsSwipe = false
        libraryRv.addOnItemTouchListener(object : androidx.recyclerview.widget.RecyclerView.OnItemTouchListener {
            override fun onInterceptTouchEvent(rv: androidx.recyclerview.widget.RecyclerView, e: android.view.MotionEvent): Boolean {
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                    libraryOwnsSwipe = false
                    librarySwipe.reset()
                }
                val screen = currentScreen.takeIf { rootTabSwipeContent() === rv }
                val handled = librarySwipe.handle(e, screen, rv, ::navigateRootTabBySwipe)
                if (handled && e.actionMasked == android.view.MotionEvent.ACTION_MOVE) {
                    libraryOwnsSwipe = true
                    return true
                }
                return false
            }

            override fun onTouchEvent(rv: androidx.recyclerview.widget.RecyclerView, e: android.view.MotionEvent) {
                val screen = currentScreen.takeIf { rootTabSwipeContent() === rv }
                librarySwipe.handle(e, screen, rv, ::navigateRootTabBySwipe)
                if (e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                    libraryOwnsSwipe = false
                    librarySwipe.reset()
                }
            }

            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                if (disallowIntercept && !libraryOwnsSwipe) {
                    librarySwipe.reset()
                }
            }
        })
        libraryRv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                libraryOwnsSwipe = false
                librarySwipe.reset()
            }
        })
    }

    private fun configureNavigationBar(navBar: NavigationBarView) {
        navBar.setOnItemSelectedListener { item ->
            if (isSyncingBottomNav) return@setOnItemSelectedListener true
            when (item.itemId) {
                R.id.nav_home -> {
                    if (currentScreen != ScreenState.HOME) {
                        performBackNavigation { showHomeScreen() }
                    }
                    true
                }
                R.id.nav_tools -> {
                    (activity as? MainActivity)?.clearHomeFileIntake()
                    if (currentScreen != ScreenState.TOOLS) {
                        performBackNavigation { showToolsScreen() }
                    }
                    true
                }
                R.id.nav_library -> {
                    (activity as? MainActivity)?.clearHomeFileIntake()
                    if (currentScreen != ScreenState.LIBRARY) {
                        performBackNavigation { showLibraryScreen() }
                    }
                    true
                }
                else -> false
            }
        }

        navBar.setOnItemReselectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> binding.scrollHome.smoothScrollTo(0, 0)
                R.id.nav_tools -> binding.layoutToolsCatalogue.scrollToolsCatalogue.smoothScrollTo(0, 0)
                R.id.nav_library -> binding.layoutLibrary.scrollLibrary.smoothScrollToPosition(0)
            }
        }
    }

    fun performBackNavigation(onProceed: () -> Unit = { doActualBackNavigation() }) {
        if (isHandlingWorkStatePrompt) return
        predictiveBack.normalizeActiveTransition(commitPendingIfCommitting = false)
        val mainAct = activity as? MainActivity
        if (mainAct?.handleToolBackPressed(currentScreen) == true) {
            return
        }
        val promptScreen = currentScreen
        val contract = mainAct?.getActiveToolWorkContract(promptScreen)
        val isRootDestination = currentScreen == ScreenState.HOME ||
            currentScreen == ScreenState.TOOLS ||
            currentScreen == ScreenState.LIBRARY

        if (!isRootDestination && contract != null) {
            when {
                contract.isProcessing && contract.supportsBackgroundExecution -> {
                    showExitConfirmationDialog(
                        title = "Active Task Running",
                        message = "Processing is currently active. Would you like to let it finish in the background, or cancel and discard now?",
                        positiveText = "Work in Background",
                        onPositive = {
                            if (currentScreen == promptScreen) {
                                proceedAfterExitAction(promptScreen, contract::moveToBackground, onProceed)
                            }
                        },
                        neutralText = "Leave & Discard",
                        onNeutral = {
                            if (currentScreen == promptScreen) {
                                proceedAfterExitAction(promptScreen, contract::discardAndReleaseAllResources, onProceed)
                            }
                        }
                    )
                    return
                }
                contract.isProcessing -> {
                    showExitConfirmationDialog(
                        title = "Cancel Active Work?",
                        message = "A task is currently running. Leaving now will cancel the process immediately and discard unsaved results.",
                        positiveText = "Leave & Discard",
                        onPositive = {
                            if (currentScreen == promptScreen) {
                                proceedAfterExitAction(promptScreen, contract::discardAndReleaseAllResources, onProceed)
                            }
                        }
                    )
                    return
                }
                contract.hasPickedMedia() || contract.hasUnsavedWork() -> {
                    showExitConfirmationDialog(
                        title = "Unsaved Work",
                        message = "You have unsaved changes or media loaded in this tool. Are you sure you want to leave?",
                        positiveText = "Leave & Discard",
                        onPositive = {
                            if (currentScreen == promptScreen) {
                                proceedAfterExitAction(promptScreen, contract::discardAndReleaseAllResources, onProceed)
                            }
                        }
                    )
                    return
                }
            }
        }

        onProceed()
    }

    private fun showExitConfirmationDialog(
        title: String,
        message: String,
        positiveText: String,
        onPositive: () -> Unit,
        neutralText: String? = null,
        onNeutral: (() -> Unit)? = null
    ) {
        isHandlingWorkStatePrompt = true
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveText) { _, _ ->
                isHandlingWorkStatePrompt = false
                onPositive()
            }
            .setNegativeButton("Stay") { _, _ ->
                isHandlingWorkStatePrompt = false
            }
            .setOnCancelListener {
                isHandlingWorkStatePrompt = false
            }
        if (neutralText != null && onNeutral != null) {
            builder.setNeutralButton(neutralText) { _, _ ->
                isHandlingWorkStatePrompt = false
                onNeutral()
            }
        }
        builder.show()
    }

    /**
     * Unified back-navigation contract for all dedicated media studios and secondary workspaces.
     * Routes back to the true originating screen (Tools, Library, or Home), prompting if active
     * processing is underway.
     */
    fun navigateBackFromWorkspace() {
        performBackNavigation {
            popWorkspaceAndNavigate()
        }
    }

    private fun cleanupOutgoingWorkspace(closingScreen: ScreenState) {
        if (isRootScreen(closingScreen) || handledExitScreen == closingScreen) return
        val mainAct = activity as? MainActivity ?: return
        val closingContract = mainAct.getActiveToolWorkContract(closingScreen)
        if (closingContract != null && (!closingContract.supportsBackgroundExecution || !closingContract.isProcessing)) {
            closingContract.discardAndReleaseAllResources()
        }
    }

    private fun popWorkspaceAndNavigate() {
        val closingScreen = currentScreen
        val entry = if (screenBackStack.isNotEmpty()) {
            stackVersion++
            screenBackStack.removeLast()
        } else NavigationRouteEntry(BackActionResolver.resolveDestinationForPop(
            closingScreen, false, null, workspaceOriginScreen))
        val destination = entry.screen
        if (destination !in setOf(ScreenState.HOME, ScreenState.TOOLS, ScreenState.LIBRARY)) {
            cleanupOutgoingWorkspace(closingScreen)
        }
        isNavigatingBack = true
        try {
            previousScreen = currentScreen
            entry.restoreMode(activity)
            when (destination) {
                ScreenState.TOOLS -> showToolsScreen()
                ScreenState.LIBRARY -> showLibraryScreen()
                ScreenState.TOOL -> showToolScreen()
                ScreenState.IMAGE_UPSCALER -> showImageUpscalerScreen()
                ScreenState.IMAGE_STUDIO -> showImageStudioScreen()
                ScreenState.VIDEO_STUDIO -> showVideoStudioScreen()
                ScreenState.QR_STUDIO -> showQrStudioScreen()
                ScreenState.BACKGROUND_REMOVER -> showBackgroundRemoverScreen()
                ScreenState.DOCUMENT_SCANNER_ENTRY,
                ScreenState.DOCUMENT_SCANNER_CAMERA,
                ScreenState.DOCUMENT_SCANNER_PAGES,
                ScreenState.DOCUMENT_SCANNER_EDITOR,
                ScreenState.DOCUMENT_SCANNER_EXPORT -> showDocumentScannerScreen(destination)
                ScreenState.MOTION_LAB -> showMotionLabScreen()
                ScreenState.IMAGE_QUALITY -> showImageQualityScreen()
                ScreenState.PROVENANCE -> showProvenanceScreen()
                ScreenState.PDF_SIGNATURE -> showPdfSignatureScreen()
                ScreenState.PDF_UNLOCK -> showPdfUnlockScreen()
                ScreenState.PDF_STUDIO -> showPdfStudioScreen()
                ScreenState.PDF_WATERMARK -> showPdfWatermarkScreen()
                ScreenState.PDF_EXTRACT_TEXT -> showPdfExtractTextScreen()
                ScreenState.PDF_EXTRACT_PAGES -> showPdfExtractPagesScreen()
                ScreenState.PDF_FLATTEN -> showPdfFlattenScreen()
                ScreenState.PDF_IMPOSITION -> showPdfImpositionScreen()
                ScreenState.PDF_QUICK_TOOL -> showPdfQuickToolScreen()
                ScreenState.MARKDOWN_VIEWER -> showMarkdownViewerScreen()
                else -> showHomeScreen()
            }
        } finally {
            isNavigatingBack = false
        }
    }

    private fun doActualBackNavigation() {
        if (currentScreen == ScreenState.MARKDOWN_VIEWER) {
            if (onMarkdownBackPressed()) {
                updateBackCallbackState()
                return
            }
            popWorkspaceAndNavigate()
        } else if (currentScreen == ScreenState.TOOLS || currentScreen == ScreenState.LIBRARY) {
            showHomeScreen()
        } else if (currentScreen != ScreenState.HOME) {
            popWorkspaceAndNavigate()
        } else {
            activity.finish()
        }
        updateBackCallbackState()
    }

    private fun activeNavBar(): NavigationBarView =
        if (AdaptiveNavigationPolicy.usesRail(binding.rootCoordinator)) {
            binding.navigationRail
        } else {
            binding.bottomNavigation
        }

    private fun refreshAdaptiveChrome() {
        if (!BackActionResolver.isRootDestination(currentScreen) || (!binding.bottomNavigation.isVisible && !binding.navigationRail.isVisible)) return
        if (binding.navigationRail.isVisible != AdaptiveNavigationPolicy.usesRail(binding.rootCoordinator)) {
            predictiveBack.normalizeActiveTransition(commitPendingIfCommitting = true)
            setAdaptiveNavigationVisibility(BackActionResolver.isRootDestination(currentScreen))
        }
    }

    private fun setAdaptiveNavigationVisibility(visible: Boolean) {
        val rail = visible && AdaptiveNavigationPolicy.usesRail(binding.rootCoordinator)
        binding.navigationRail.isVisible = rail
        binding.bottomNavigation.isVisible = visible && !rail
    }

    private fun syncBottomNavSelection(itemId: Int) {
        if (binding.bottomNavigation.selectedItemId != itemId || binding.navigationRail.selectedItemId != itemId) {
            isSyncingBottomNav = true
            binding.bottomNavigation.selectedItemId = itemId
            binding.navigationRail.selectedItemId = itemId
            isSyncingBottomNav = false
        }
    }

    private fun resetAndHideToolView(view: View?) {
        if (view == null) return
        view.animate().cancel()
        view.visibility = View.GONE
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.translationZ = 0f
        view.elevation = 0f
        view.clipBounds = null
        view.clipToOutline = false
        view.outlineProvider = ViewOutlineProvider.BACKGROUND
    }

    private fun hideAllToolViewsExcept(activeView: View?, preserveView: View? = null) {
        NavigationMotionController.cancelActiveTransition()
        androidx.transition.TransitionManager.endTransitions(binding.rootCoordinator)
        if (activeView != binding.scrollTool && preserveView != binding.scrollTool) {
            resetAndHideToolView(binding.scrollTool)
        }
        if (activeView != binding.layoutImageStudio.root && preserveView != binding.layoutImageStudio.root) {
            binding.layoutImageStudio.scrollImageStudio.visibility = View.GONE
            resetAndHideToolView(binding.layoutImageStudio.root)
        }
        if (activeView != binding.layoutVideoStudio.root && preserveView != binding.layoutVideoStudio.root) {
            binding.layoutVideoStudio.scrollVideoStudio.visibility = View.GONE
            resetAndHideToolView(binding.layoutVideoStudio.root)
        }
        if (activeView != binding.layoutMarkdownViewer.layoutMarkdownRoot && preserveView != binding.layoutMarkdownViewer.layoutMarkdownRoot) {
            resetAndHideToolView(binding.layoutMarkdownViewer.layoutMarkdownRoot)
        }
        workspaceHost.hideInactive(activeView, preserveView)
        if (activeView != binding.layoutToolsCatalogue.scrollToolsCatalogue && preserveView != binding.layoutToolsCatalogue.scrollToolsCatalogue) {
            resetAndHideToolView(binding.layoutToolsCatalogue.scrollToolsCatalogue)
        }
        if (activeView != binding.layoutLibrary.scrollLibrary && preserveView != binding.layoutLibrary.scrollLibrary) {
            resetAndHideToolView(binding.layoutLibrary.scrollLibrary)
        }
        if (activeView != binding.layoutImageQuality.layoutImageQualityRoot && preserveView != binding.layoutImageQuality.layoutImageQualityRoot) {
            resetAndHideToolView(binding.layoutImageQuality.layoutImageQualityRoot)
        }
    }

    private fun navigateToRootTab(
        targetScreen: ScreenState,
        navItemId: Int,
        targetView: View,
        activeExceptTarget: View?,
        shouldAnimateExit: (closingScreen: ScreenState, outgoingToolView: View?) -> Boolean,
        beforeNavigate: () -> Unit = {},
        afterNavigate: () -> Unit = {}
    ) {
        if (!suppressNextTransitionAnimation && !isRestoringState) {
            predictiveBack.normalizeActiveTransition(commitPendingIfCommitting = true)
        }
        val epoch = ++transitionEpoch
        beforeNavigate()
        val closingScreen = currentScreen
        cleanupOutgoingWorkspace(closingScreen)
        onPauseVideoPlayback()
        if (currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        val outgoingToolView = getActiveViewForScreen(currentScreen)

        if (!isNavigatingBack) {
            screenBackStack.clear()
            stackVersion++
            workspaceOriginScreen = targetScreen
        }
        previousScreen = currentScreen
        currentScreen = targetScreen
        screenBackStack.captureCurrent(activity, targetScreen)

        val safeExitAnimation = !suppressNextTransitionAnimation &&
            outgoingToolView != null &&
            outgoingToolView !== targetView &&
            shouldAnimateExit(closingScreen, outgoingToolView) &&
            !WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(outgoingToolView) &&
            !WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(targetView)

        syncBottomNavSelection(navItemId)

        if (safeExitAnimation) {
            val nonNullOutgoing = outgoingToolView
            if (targetScreen != ScreenState.HOME) {
                binding.scrollHome.visibility = View.GONE
                hideAllToolViewsExcept(activeExceptTarget, preserveView = nonNullOutgoing)
            }
            val chrome = resolveChromeForTransition(closingScreen, targetScreen)
            NavigationMotionController.hideTool(
                homeView = targetView,
                toolView = nonNullOutgoing,
                toolbarHome = binding.toolbarHome,
                bottomNav = activeNavBar(),
                chrome = chrome
            ) {
                if (currentScreen == targetScreen && epoch == transitionEpoch) {
                    hideAllToolViewsExcept(activeExceptTarget)
                    binding.appBarLayout.visibility = View.VISIBLE
                    binding.toolbarHome.visibility = View.VISIBLE
                    binding.toolbarTool.visibility = View.GONE
                    binding.cardCleanerActionDock.visibility = View.GONE
                    binding.bottomActionDock.visibility = View.GONE
                    binding.toolbarHome.alpha = 1f
                    setAdaptiveNavigationVisibility(true)
                }
            }
        } else {
            binding.appBarLayout.visibility = View.VISIBLE
            binding.toolbarHome.visibility = View.VISIBLE
            binding.toolbarTool.visibility = View.GONE
            binding.cardCleanerActionDock.visibility = View.GONE
            binding.bottomActionDock.visibility = View.GONE
            setAdaptiveNavigationVisibility(true)
            hideAllToolViewsExcept(activeExceptTarget)
            if (targetScreen == ScreenState.HOME) {
                WorkspaceSurfaceRenderer.ensureOpaqueBackground(binding.scrollHome)
                binding.scrollHome.visibility = View.VISIBLE
                binding.scrollHome.alpha = 1.0f
                binding.scrollHome.translationX = 0f
                binding.scrollHome.clipBounds = null
            } else {
                WorkspaceSurfaceRenderer.ensureOpaqueBackground(targetView)
                binding.scrollHome.visibility = View.GONE
                targetView.visibility = View.VISIBLE
                targetView.alpha = 1.0f
                targetView.translationX = 0f
                targetView.clipBounds = null
            }
        }

        afterNavigate()
        updateBackCallbackState()
    }

    fun showHomeScreen() {
        navigateToRootTab(
            targetScreen = ScreenState.HOME,
            navItemId = R.id.nav_home,
            targetView = binding.scrollHome,
            activeExceptTarget = null,
            shouldAnimateExit = { _, outgoing ->
                outgoing != null &&
                    outgoing.isVisible &&
                    !isRestoringState &&
                    outgoing != binding.layoutToolsCatalogue.scrollToolsCatalogue &&
                    outgoing != binding.layoutLibrary.scrollLibrary
            },
            afterNavigate = onHomeScreenEntered
        )
    }

    fun showToolsScreen() {
        val toolsView = binding.layoutToolsCatalogue.scrollToolsCatalogue
        navigateToRootTab(
            targetScreen = ScreenState.TOOLS,
            navItemId = R.id.nav_tools,
            targetView = toolsView,
            activeExceptTarget = toolsView,
            beforeNavigate = {
                (activity as? MainActivity)?.clearHomeFileIntake()
            },
            shouldAnimateExit = { closing, outgoing ->
                val returningFromTool = isNavigatingBack && closing != ScreenState.HOME && closing != ScreenState.LIBRARY
                returningFromTool && outgoing != null && outgoing !== toolsView &&
                    outgoing.isVisible && !isRestoringState
            }
        )
    }

    fun showLibraryScreen() {
        val libraryView = binding.layoutLibrary.scrollLibrary
        navigateToRootTab(
            targetScreen = ScreenState.LIBRARY,
            navItemId = R.id.nav_library,
            targetView = libraryView,
            activeExceptTarget = libraryView,
            shouldAnimateExit = { closing, outgoing ->
                val returningFromTool = isNavigatingBack && closing != ScreenState.HOME && closing != ScreenState.TOOLS
                returningFromTool && outgoing != null && outgoing !== libraryView &&
                    outgoing.isVisible && !isRestoringState
            },
            afterNavigate = { onLibraryScreenEntered?.invoke() }
        )
    }

    private fun transitionToTool(
        targetView: View,
        onPrepare: () -> Unit = {}
    ) {
        val epoch = ++transitionEpoch
        val targetScreen = currentScreen
        val isStandardTool = (targetView == binding.scrollTool)
        val fromView = getRootOrWorkspaceView(previousScreen)
        val allowMotion = !suppressNextTransitionAnimation &&
            fromView !== targetView &&
            fromView.isVisible &&
            !isRestoringState &&
            !WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(fromView) &&
            !WorkspaceSurfaceRenderer.hasUnsafeCompositingSurface(targetView)

        if (!isStandardTool && !allowMotion) {
            binding.appBarLayout.visibility = View.GONE
        }

        if (allowMotion) {
            if (isNavigatingBack) {
                hideAllToolViewsExcept(targetView, preserveView = fromView)
                onPrepare()
                val chrome = resolveChromeForTransition(previousScreen, targetScreen)
                NavigationMotionController.hideTool(
                    homeView = targetView,
                    toolView = fromView,
                    toolbarHome = if (isStandardTool) binding.toolbarTool else null,
                    bottomNav = null,
                    chrome = chrome
                ) {
                    if (epoch != transitionEpoch || currentScreen != targetScreen) return@hideTool
                    hideAllToolViewsExcept(targetView)
                    if (fromView !== binding.scrollHome) {
                        binding.scrollHome.visibility = View.GONE
                    }
                    setAdaptiveNavigationVisibility(false)
                    binding.appBarLayout.visibility = if (isStandardTool) View.VISIBLE else View.GONE
                }
            } else {
                hideAllToolViewsExcept(targetView, preserveView = fromView)
                onPrepare()
                val pushToolbar = if (BackActionResolver.isRootDestination(previousScreen)) binding.appBarLayout else null
                NavigationMotionController.showTool(
                    homeView = fromView,
                    toolView = targetView,
                    toolbarHome = pushToolbar,
                    bottomNav = activeNavBar()
                ) {
                    if (epoch != transitionEpoch || currentScreen != targetScreen) return@showTool
                    hideAllToolViewsExcept(targetView)
                    if (fromView !== binding.scrollHome) {
                        binding.scrollHome.visibility = View.GONE
                    }
                    setAdaptiveNavigationVisibility(false)
                    binding.appBarLayout.visibility = if (isStandardTool) View.VISIBLE else View.GONE
                }
            }
        } else {
            binding.appBarLayout.visibility = if (isStandardTool) View.VISIBLE else View.GONE
            binding.toolbarHome.visibility = View.GONE
            setAdaptiveNavigationVisibility(false)
            binding.scrollHome.visibility = View.GONE
            WorkspaceSurfaceRenderer.ensureOpaqueBackground(targetView)
            targetView.visibility = View.VISIBLE
            targetView.alpha = 1.0f
            targetView.translationX = 0f
            targetView.clipBounds = null
            hideAllToolViewsExcept(targetView)
            onPrepare()
        }
    }

    private fun openWorkspaceScreen(
        targetScreen: ScreenState,
        beforeRecord: () -> Unit = {},
        resolveTargetView: () -> View,
        beforeTransition: () -> Unit = {},
        onPrepare: () -> Unit = {}
    ) {
        if (!suppressNextTransitionAnimation && !isRestoringState) {
            predictiveBack.normalizeActiveTransition(commitPendingIfCommitting = true)
        }
        onPauseVideoPlayback()
        if (currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        beforeRecord()
        recordNavigationTo(targetScreen)

        binding.toolbarTool.visibility = View.GONE
        binding.cardCleanerActionDock.visibility = View.GONE
        binding.bottomActionDock.visibility = View.GONE

        val targetView = resolveTargetView()
        beforeTransition()
        transitionToTool(targetView, onPrepare)
    }

    private fun openSecondaryWorkspaceScreen(
        targetScreen: ScreenState,
        workspace: SecondaryWorkspace,
        beforeRecord: () -> Unit = {},
        beforeTransition: () -> Unit = {}
    ) = openWorkspaceScreen(
        targetScreen = targetScreen,
        beforeRecord = beforeRecord,
        resolveTargetView = { workspaceHost.activate(workspace) },
        beforeTransition = beforeTransition
    )

    fun showToolScreen() = showToolScreen {}

    fun showToolScreen(prepareMode: () -> Unit) {
        if (!suppressNextTransitionAnimation && !isRestoringState) {
            predictiveBack.normalizeActiveTransition(commitPendingIfCommitting = true)
        }
        onPauseVideoPlayback()
        if (currentScreen == ScreenState.TOOL && !isNavigatingBack) onSaveActiveToolState()
        prepareMode()
        recordNavigationTo(ScreenState.TOOL)

        binding.toolbarHome.visibility = View.GONE
        binding.toolbarTool.visibility = View.VISIBLE
        binding.cardCleanerActionDock.visibility = View.VISIBLE
        binding.bottomActionDock.visibility = View.VISIBLE

        transitionToTool(binding.scrollTool)
    }

    fun showImageStudioScreen() = openWorkspaceScreen(
        targetScreen = ScreenState.IMAGE_STUDIO,
        resolveTargetView = { binding.layoutImageStudio.root },
        onPrepare = { binding.layoutImageStudio.scrollImageStudio.visibility = View.VISIBLE }
    )

    fun showVideoStudioScreen() = openWorkspaceScreen(
        targetScreen = ScreenState.VIDEO_STUDIO,
        resolveTargetView = { binding.layoutVideoStudio.root },
        onPrepare = { binding.layoutVideoStudio.scrollVideoStudio.visibility = View.VISIBLE }
    )

    fun showMarkdownViewerScreen() = openWorkspaceScreen(
        targetScreen = ScreenState.MARKDOWN_VIEWER,
        resolveTargetView = { binding.layoutMarkdownViewer.layoutMarkdownRoot }
    )

    fun showImageUpscalerScreen() = openSecondaryWorkspaceScreen(ScreenState.IMAGE_UPSCALER, SecondaryWorkspace.IMAGE_UPSCALER)

    fun showQrStudioScreen() = openSecondaryWorkspaceScreen(
        targetScreen = ScreenState.QR_STUDIO,
        workspace = SecondaryWorkspace.QR_STUDIO,
        beforeRecord = {
            if (currentScreen != ScreenState.QR_STUDIO && !isRestoringState) {
                (activity as? MainActivity)?.let { act ->
                    if (act.isQrStudioControllerInitialized) {
                        act.qrStudioController.discardAndReleaseAllResources()
                    }
                }
            }
        }
    )

    fun showDocumentScannerScreen(state: ScreenState = ScreenState.DOCUMENT_SCANNER_ENTRY) =
        openSecondaryWorkspaceScreen(state, SecondaryWorkspace.DOCUMENT_SCANNER)

    fun showBackgroundRemoverScreen() =
        openSecondaryWorkspaceScreen(ScreenState.BACKGROUND_REMOVER, SecondaryWorkspace.BACKGROUND_REMOVER)

    fun showMotionLabScreen() = openSecondaryWorkspaceScreen(
        targetScreen = ScreenState.MOTION_LAB,
        workspace = SecondaryWorkspace.MOTION_LAB,
        beforeTransition = { (activity as? MainActivity)?.syncMotionLabIfActive() }
    )

    fun showImageQualityScreen() = openWorkspaceScreen(
        targetScreen = ScreenState.IMAGE_QUALITY,
        resolveTargetView = { binding.layoutImageQuality.layoutImageQualityRoot }
    )

    fun showProvenanceScreen() = openSecondaryWorkspaceScreen(ScreenState.PROVENANCE, SecondaryWorkspace.PROVENANCE)
    fun showPdfSignatureScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_SIGNATURE, SecondaryWorkspace.PDF_SIGNATURE)
    fun showPdfUnlockScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_UNLOCK, SecondaryWorkspace.PDF_UNLOCK)
    fun showPdfStudioScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_STUDIO, SecondaryWorkspace.PDF_STUDIO)
    fun showPdfWatermarkScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_WATERMARK, SecondaryWorkspace.PDF_WATERMARK)
    fun showPdfExtractTextScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_EXTRACT_TEXT, SecondaryWorkspace.PDF_EXTRACT_TEXT)
    fun showPdfExtractPagesScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_EXTRACT_PAGES, SecondaryWorkspace.PDF_EXTRACT_PAGES)
    fun showPdfFlattenScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_FLATTEN, SecondaryWorkspace.PDF_FLATTEN)
    fun showPdfImpositionScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_IMPOSITION, SecondaryWorkspace.PDF_IMPOSITION)
    fun showPdfQuickToolScreen() = openSecondaryWorkspaceScreen(ScreenState.PDF_QUICK_TOOL, SecondaryWorkspace.PDF_QUICK_TOOL)
}
