package com.veilframe.app.workspace

import android.view.View
import androidx.annotation.MainThread
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.databinding.LayoutBackgroundRemoverBinding
import com.veilframe.app.databinding.LayoutDocumentScannerBinding
import com.veilframe.app.databinding.LayoutImageUpscalerBinding
import com.veilframe.app.databinding.LayoutMotionLabBinding
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.databinding.LayoutProvenanceBinding
import com.veilframe.app.databinding.LayoutQrStudioBinding
import com.veilframe.app.ui.insets.WorkspaceInsets

/**
 * Secondary offline workspaces that are lazily inflated on demand via [android.view.ViewStub]s.
 */
enum class SecondaryWorkspace {
    IMAGE_UPSCALER,
    DOCUMENT_SCANNER,
    BACKGROUND_REMOVER,
    MOTION_LAB,
    PROVENANCE,
    PDF_SIGNATURE,
    PDF_UNLOCK,
    PDF_STUDIO,
    PDF_WATERMARK,
    PDF_EXTRACT_TEXT,
    PDF_EXTRACT_PAGES,
    PDF_FLATTEN,
    PDF_IMPOSITION,
    PDF_QUICK_TOOL,
    QR_STUDIO
}

/**
 * Host managing lazy ViewStub inflation, window inset propagation, and lifecycle
 * coordination for secondary offline workspaces.
 */
class WorkspaceHost(
    private val binding: ActivityMainBinding,
    var onImageUpscalerInflated: ((LayoutImageUpscalerBinding) -> Unit)? = null,
    var onDocScannerInflated: ((LayoutDocumentScannerBinding) -> Unit)? = null,
    var onBackgroundRemoverInflated: ((LayoutBackgroundRemoverBinding) -> Unit)? = null,
    var onMotionLabInflated: ((LayoutMotionLabBinding) -> Unit)? = null,
    var onProvenanceInflated: ((LayoutProvenanceBinding) -> Unit)? = null,
    var onPdfSignatureInflated: ((ComposeView) -> Unit)? = null,
    var onPdfUnlockInflated: ((ComposeView) -> Unit)? = null,
    var onPdfStudioInflated: ((ComposeView) -> Unit)? = null,
    var onPdfWatermarkInflated: ((ComposeView) -> Unit)? = null,
    var onPdfExtractTextInflated: ((ComposeView) -> Unit)? = null,
    var onPdfExtractPagesInflated: ((ComposeView) -> Unit)? = null,
    var onPdfFlattenInflated: ((ComposeView) -> Unit)? = null,
    var onPdfImpositionInflated: ((ComposeView) -> Unit)? = null,
    var onPdfQuickToolInflated: ((ComposeView) -> Unit)? = null,
    var onQrStudioInflated: ((LayoutQrStudioBinding) -> Unit)? = null
) {
    data class InsetCache(
        val statusBarTop: Int = 0,
        val navBarBottom: Int = 0,
        val imeBottom: Int = 0,
        val navBarLeft: Int = 0,
        val navBarRight: Int = 0
    )

    private var cachedInsets = InsetCache()

    var activeWorkspace: SecondaryWorkspace? = null
        private set

    var imageUpscalerBinding: LayoutImageUpscalerBinding? = null
        private set
    var docScannerBinding: LayoutDocumentScannerBinding? = null
        private set
    var backgroundRemoverBinding: LayoutBackgroundRemoverBinding? = null
        private set
    var motionLabBinding: LayoutMotionLabBinding? = null
        private set
    var provenanceBinding: LayoutProvenanceBinding? = null
        private set
    var pdfSignatureView: ComposeView? = null
        private set
    var pdfUnlockView: ComposeView? = null
        private set
    var pdfStudioView: ComposeView? = null
        private set
    var pdfWatermarkView: ComposeView? = null
        private set
    var pdfExtractTextView: ComposeView? = null
        private set
    var pdfExtractPagesView: ComposeView? = null
        private set
    var pdfFlattenView: ComposeView? = null
        private set
    var pdfImpositionView: ComposeView? = null
        private set
    var pdfQuickToolView: ComposeView? = null
        private set
    var qrStudioBinding: LayoutQrStudioBinding? = null
        private set

    val imageUpscalerRoot: View? get() = imageUpscalerBinding?.root
    val docScannerRoot: View? get() = docScannerBinding?.root
    val backgroundRemoverRoot: View? get() = backgroundRemoverBinding?.root
    val motionLabRoot: View? get() = motionLabBinding?.root
    val provenanceRoot: View? get() = provenanceBinding?.root
    val pdfSignatureRoot: View? get() = pdfSignatureView
    val pdfUnlockRoot: View? get() = pdfUnlockView
    val pdfStudioRoot: View? get() = pdfStudioView
    val pdfWatermarkRoot: View? get() = pdfWatermarkView
    val pdfExtractTextRoot: View? get() = pdfExtractTextView
    val pdfExtractPagesRoot: View? get() = pdfExtractPagesView
    val pdfFlattenRoot: View? get() = pdfFlattenView
    val pdfImpositionRoot: View? get() = pdfImpositionView
    val pdfQuickToolRoot: View? get() = pdfQuickToolView
    val qrStudioRoot: View? get() = qrStudioBinding?.root

    val isImageUpscalerInflated: Boolean get() = imageUpscalerBinding != null
    val isDocScannerInflated: Boolean get() = docScannerBinding != null
    val isBackgroundRemoverInflated: Boolean get() = backgroundRemoverBinding != null
    val isMotionLabInflated: Boolean get() = motionLabBinding != null
    val isProvenanceInflated: Boolean get() = provenanceBinding != null
    val isPdfSignatureInflated: Boolean get() = pdfSignatureView != null
    val isPdfUnlockInflated: Boolean get() = pdfUnlockView != null
    val isPdfStudioInflated: Boolean get() = pdfStudioView != null
    val isQrStudioInflated: Boolean get() = qrStudioBinding != null
    val isPdfWatermarkInflated: Boolean get() = pdfWatermarkView != null
    val isPdfExtractTextInflated: Boolean get() = pdfExtractTextView != null
    val isPdfExtractPagesInflated: Boolean get() = pdfExtractPagesView != null
    val isPdfFlattenInflated: Boolean get() = pdfFlattenView != null
    val isPdfImpositionInflated: Boolean get() = pdfImpositionView != null
    val isPdfQuickToolInflated: Boolean get() = pdfQuickToolView != null

    fun isInflated(workspace: SecondaryWorkspace): Boolean = when (workspace) {
        SecondaryWorkspace.IMAGE_UPSCALER -> isImageUpscalerInflated
        SecondaryWorkspace.DOCUMENT_SCANNER -> isDocScannerInflated
        SecondaryWorkspace.BACKGROUND_REMOVER -> isBackgroundRemoverInflated
        SecondaryWorkspace.MOTION_LAB -> isMotionLabInflated
        SecondaryWorkspace.PROVENANCE -> isProvenanceInflated
        SecondaryWorkspace.PDF_SIGNATURE -> isPdfSignatureInflated
        SecondaryWorkspace.PDF_UNLOCK -> isPdfUnlockInflated
        SecondaryWorkspace.PDF_STUDIO -> isPdfStudioInflated
        SecondaryWorkspace.PDF_WATERMARK -> isPdfWatermarkInflated
        SecondaryWorkspace.PDF_EXTRACT_TEXT -> isPdfExtractTextInflated
        SecondaryWorkspace.PDF_EXTRACT_PAGES -> isPdfExtractPagesInflated
        SecondaryWorkspace.PDF_FLATTEN -> isPdfFlattenInflated
        SecondaryWorkspace.PDF_IMPOSITION -> isPdfImpositionInflated
        SecondaryWorkspace.PDF_QUICK_TOOL -> isPdfQuickToolInflated
        SecondaryWorkspace.QR_STUDIO -> isQrStudioInflated
    }

    fun getRoot(workspace: SecondaryWorkspace): View? = when (workspace) {
        SecondaryWorkspace.IMAGE_UPSCALER -> imageUpscalerRoot
        SecondaryWorkspace.DOCUMENT_SCANNER -> docScannerRoot
        SecondaryWorkspace.BACKGROUND_REMOVER -> backgroundRemoverRoot
        SecondaryWorkspace.MOTION_LAB -> motionLabRoot
        SecondaryWorkspace.PROVENANCE -> provenanceRoot
        SecondaryWorkspace.PDF_SIGNATURE -> pdfSignatureRoot
        SecondaryWorkspace.PDF_UNLOCK -> pdfUnlockRoot
        SecondaryWorkspace.PDF_STUDIO -> pdfStudioRoot
        SecondaryWorkspace.PDF_WATERMARK -> pdfWatermarkRoot
        SecondaryWorkspace.PDF_EXTRACT_TEXT -> pdfExtractTextRoot
        SecondaryWorkspace.PDF_EXTRACT_PAGES -> pdfExtractPagesRoot
        SecondaryWorkspace.PDF_FLATTEN -> pdfFlattenRoot
        SecondaryWorkspace.PDF_IMPOSITION -> pdfImpositionRoot
        SecondaryWorkspace.PDF_QUICK_TOOL -> pdfQuickToolRoot
        SecondaryWorkspace.QR_STUDIO -> qrStudioRoot
    }

    @MainThread
    fun getOrInflateImageUpscaler(): LayoutImageUpscalerBinding {
        if (imageUpscalerBinding == null) {
            val stub = binding.stubImageUpscaler
            val view = if (stub.parent != null) {
                stub.inflate()
            } else {
                binding.root.findViewById<View>(com.veilframe.app.R.id.layoutImageUpscalerRoot)
            }
            if (view != null) {
                view.visibility = View.GONE
                val b = LayoutImageUpscalerBinding.bind(view)
                imageUpscalerBinding = b
                applyInsetsToDefault(b.root)
                onImageUpscalerInflated?.invoke(b)
                com.veilframe.app.settings.ThemeSettingsManager.applyTypography(b.root)
            }
        }
        return imageUpscalerBinding!!
    }

    @MainThread
    fun getOrInflateDocScanner(): LayoutDocumentScannerBinding {
        if (docScannerBinding == null) {
            val stub = binding.stubDocumentScanner
            val view = if (stub.parent != null) {
                stub.inflate()
            } else {
                binding.root.findViewById<View>(com.veilframe.app.R.id.layoutDocumentScannerRoot)
            }
            if (view != null) {
                view.visibility = View.GONE
                val b = LayoutDocumentScannerBinding.bind(view)
                docScannerBinding = b
                applyInsetsToDefault(b.root)
                onDocScannerInflated?.invoke(b)
                com.veilframe.app.settings.ThemeSettingsManager.applyTypography(b.root)
            }
        }
        return docScannerBinding!!
    }

    @MainThread
    fun getOrInflateBackgroundRemover(): LayoutBackgroundRemoverBinding {
        if (backgroundRemoverBinding == null) {
            val stub = binding.stubBackgroundRemover
            val view = if (stub.parent != null) {
                stub.inflate()
            } else {
                binding.root.findViewById<View>(com.veilframe.app.R.id.layoutBackgroundRemoverRoot)
            }
            if (view != null) {
                view.visibility = View.GONE
                val b = LayoutBackgroundRemoverBinding.bind(view)
                backgroundRemoverBinding = b
                applyInsetsToDefault(b.root)
                onBackgroundRemoverInflated?.invoke(b)
                com.veilframe.app.settings.ThemeSettingsManager.applyTypography(b.root)
            }
        }
        return backgroundRemoverBinding!!
    }

    @MainThread
    fun getOrInflateMotionLab(): LayoutMotionLabBinding {
        if (motionLabBinding == null) {
            val stub = binding.stubMotionLab
            val view = if (stub.parent != null) {
                stub.inflate()
            } else {
                binding.root.findViewById<View>(com.veilframe.app.R.id.layoutMotionLabRoot)
            }
            if (view != null) {
                view.visibility = View.GONE
                val b = LayoutMotionLabBinding.bind(view)
                motionLabBinding = b
                applyInsetsToDefault(b.root)
                onMotionLabInflated?.invoke(b)
                com.veilframe.app.settings.ThemeSettingsManager.applyTypography(b.root)
            }
        }
        return motionLabBinding!!
    }

    @MainThread
    fun getOrInflateProvenance(): LayoutProvenanceBinding {
        if (provenanceBinding == null) {
            val stub = binding.stubProvenance
            val view = if (stub.parent != null) {
                stub.inflate()
            } else {
                binding.root.findViewById<View>(com.veilframe.app.R.id.layoutProvenanceRoot)
            }
            if (view != null) {
                view.visibility = View.GONE
                val b = LayoutProvenanceBinding.bind(view)
                provenanceBinding = b
                applyInsetsToDefault(b.root)
                onProvenanceInflated?.invoke(b)
                com.veilframe.app.settings.ThemeSettingsManager.applyTypography(b.root)
            }
        }
        return provenanceBinding!!
    }

    @MainThread
    fun getOrInflatePdfSignature(): ComposeView {
        if (pdfSignatureView == null) {
            val view = binding.composePdfSignature
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfSignatureView = view
            applyInsetsToDefault(view)
            onPdfSignatureInflated?.invoke(view)
        }
        return pdfSignatureView!!
    }

    @MainThread
    fun getOrInflatePdfUnlock(): ComposeView {
        if (pdfUnlockView == null) {
            val view = binding.composePdfUnlock
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfUnlockView = view
            applyInsetsToDefault(view)
            onPdfUnlockInflated?.invoke(view)
        }
        return pdfUnlockView!!
    }

    @MainThread
    fun getOrInflatePdfStudio(): ComposeView {
        if (pdfStudioView == null) {
            val view = binding.composePdfStudio
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfStudioView = view
            applyInsetsToDefault(view)
            onPdfStudioInflated?.invoke(view)
        }
        return pdfStudioView!!
    }

    @MainThread
    fun getOrInflatePdfWatermark(): ComposeView {
        if (pdfWatermarkView == null) {
            val view = binding.composePdfWatermark
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfWatermarkView = view
            applyInsetsToDefault(view)
            onPdfWatermarkInflated?.invoke(view)
        }
        return pdfWatermarkView!!
    }

    @MainThread
    fun getOrInflatePdfExtractText(): ComposeView {
        if (pdfExtractTextView == null) {
            val view = binding.composePdfExtractText
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfExtractTextView = view
            applyInsetsToDefault(view)
            onPdfExtractTextInflated?.invoke(view)
        }
        return pdfExtractTextView!!
    }

    @MainThread
    fun getOrInflatePdfExtractPages(): ComposeView {
        if (pdfExtractPagesView == null) {
            val view = binding.composePdfExtractPages
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfExtractPagesView = view
            applyInsetsToDefault(view)
            onPdfExtractPagesInflated?.invoke(view)
        }
        return pdfExtractPagesView!!
    }

    @MainThread
    fun getOrInflatePdfFlatten(): ComposeView {
        if (pdfFlattenView == null) {
            val view = binding.composePdfFlatten
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfFlattenView = view
            applyInsetsToDefault(view)
            onPdfFlattenInflated?.invoke(view)
        }
        return pdfFlattenView!!
    }

    @MainThread
    fun getOrInflatePdfImposition(): ComposeView {
        if (pdfImpositionView == null) {
            val view = binding.composePdfImposition
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfImpositionView = view
            applyInsetsToDefault(view)
            onPdfImpositionInflated?.invoke(view)
        }
        return pdfImpositionView!!
    }

    @MainThread
    fun getOrInflatePdfQuickTool(): ComposeView {
        if (pdfQuickToolView == null) {
            val view = binding.composePdfQuickTool
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.visibility = View.GONE
            pdfQuickToolView = view
            applyInsetsToDefault(view)
            onPdfQuickToolInflated?.invoke(view)
        }
        return pdfQuickToolView!!
    }

    @MainThread
    fun getOrInflateQrStudio(): LayoutQrStudioBinding {
        if (qrStudioBinding == null) {
            val stub = binding.stubQrStudio
            val view = if (stub.parent != null) {
                stub.inflate()
            } else {
                binding.root.findViewById<View>(com.veilframe.app.R.id.layoutQrStudioRoot)
            }
            if (view != null) {
                view.visibility = View.GONE
                val b = LayoutQrStudioBinding.bind(view)
                qrStudioBinding = b
                applyInsetsToDefault(b.root)
                onQrStudioInflated?.invoke(b)
                com.veilframe.app.settings.ThemeSettingsManager.applyTypography(b.root)
            }
        }
        return qrStudioBinding!!
    }

    fun getOrInflate(workspace: SecondaryWorkspace): View = when (workspace) {
        SecondaryWorkspace.IMAGE_UPSCALER -> getOrInflateImageUpscaler().root
        SecondaryWorkspace.DOCUMENT_SCANNER -> getOrInflateDocScanner().root
        SecondaryWorkspace.BACKGROUND_REMOVER -> getOrInflateBackgroundRemover().root
        SecondaryWorkspace.MOTION_LAB -> getOrInflateMotionLab().root
        SecondaryWorkspace.PROVENANCE -> getOrInflateProvenance().root
        SecondaryWorkspace.PDF_SIGNATURE -> getOrInflatePdfSignature()
        SecondaryWorkspace.PDF_UNLOCK -> getOrInflatePdfUnlock()
        SecondaryWorkspace.PDF_STUDIO -> getOrInflatePdfStudio()
        SecondaryWorkspace.PDF_WATERMARK -> getOrInflatePdfWatermark()
        SecondaryWorkspace.PDF_EXTRACT_TEXT -> getOrInflatePdfExtractText()
        SecondaryWorkspace.PDF_EXTRACT_PAGES -> getOrInflatePdfExtractPages()
        SecondaryWorkspace.PDF_FLATTEN -> getOrInflatePdfFlatten()
        SecondaryWorkspace.PDF_IMPOSITION -> getOrInflatePdfImposition()
        SecondaryWorkspace.PDF_QUICK_TOOL -> getOrInflatePdfQuickTool()
        SecondaryWorkspace.QR_STUDIO -> getOrInflateQrStudio().root
    }

    @MainThread
    fun prepareForPreview(workspace: SecondaryWorkspace): View {
        val root = getOrInflate(workspace)
        com.veilframe.app.navigation.WorkspaceSurfaceRenderer.ensureOpaqueBackground(root)
        return root
    }

    @MainThread
    fun activate(workspace: SecondaryWorkspace): View {
        val root = getOrInflate(workspace)
        com.veilframe.app.navigation.WorkspaceSurfaceRenderer.ensureOpaqueBackground(root)
        activeWorkspace = workspace
        return root
    }

    fun asSurface(workspace: SecondaryWorkspace): com.veilframe.app.navigation.WorkspaceSurface =
        object : com.veilframe.app.navigation.WorkspaceSurface {
            override val rootView: View get() = getOrInflate(workspace)
            override fun prepareForPreview() {
                prepareForPreview(workspace)
            }
            override fun activate() {
                activate(workspace)
            }
            override fun deactivate() {
                deactivate(workspace)
            }
            override fun restoreVisualState() {
                getRoot(workspace)?.let {
                    com.veilframe.app.navigation.WorkspaceSurfaceRenderer.clearVisualOverrides(it)
                }
            }
        }

    @MainThread
    fun deactivate(workspace: SecondaryWorkspace) {
        getRoot(workspace)?.let {
            it.animate().cancel()
            it.visibility = View.GONE
            it.alpha = 1f
            it.scaleX = 1f
            it.scaleY = 1f
            it.translationX = 0f
            it.translationY = 0f
            it.translationZ = 0f
            it.elevation = 0f
            it.clipBounds = null
            it.clipToOutline = false
            it.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        if (activeWorkspace == workspace) {
            activeWorkspace = null
        }
    }

    /** The outgoing animation view may remain visible, but it is not the active workspace. */
    @MainThread
    fun hideInactive(activeView: View?, preserveView: View? = null) {
        val active = SecondaryWorkspace.values().firstOrNull { activeView != null && getRoot(it) === activeView }
        for (workspace in SecondaryWorkspace.values()) {
            val root = getRoot(workspace) ?: continue
            if (root !== activeView && root !== preserveView) deactivate(workspace)
        }
        activeWorkspace = active
    }

    @MainThread
    fun pause() {
        // Pauses active state if any
    }

    fun updateInsets(
        statusBarTop: Int,
        navBarBottom: Int,
        imeBottom: Int,
        navBarLeft: Int,
        navBarRight: Int
    ) {
        cachedInsets = InsetCache(
            statusBarTop = statusBarTop,
            navBarBottom = navBarBottom,
            imeBottom = imeBottom,
            navBarLeft = navBarLeft,
            navBarRight = navBarRight
        )
        // Apply to any already inflated secondary workspaces
        imageUpscalerBinding?.root?.let { applyInsetsToDefault(it) }
        docScannerBinding?.root?.let { applyInsetsToDefault(it) }
        backgroundRemoverBinding?.root?.let { applyInsetsToDefault(it) }
        motionLabBinding?.root?.let { applyInsetsToDefault(it) }
        provenanceBinding?.root?.let { applyInsetsToDefault(it) }
        pdfSignatureView?.let { applyInsetsToDefault(it) }
        pdfUnlockView?.let { applyInsetsToDefault(it) }
        pdfStudioView?.let { applyInsetsToDefault(it) }
        pdfWatermarkView?.let { applyInsetsToDefault(it) }
        pdfExtractTextView?.let { applyInsetsToDefault(it) }
        pdfExtractPagesView?.let { applyInsetsToDefault(it) }
        pdfFlattenView?.let { applyInsetsToDefault(it) }
        pdfImpositionView?.let { applyInsetsToDefault(it) }
        pdfQuickToolView?.let { applyInsetsToDefault(it) }
        qrStudioBinding?.root?.let { applyInsetsToDefault(it) }
    }

    private fun applyInsetsToScrolledAppbar(view: View) {
        WorkspaceInsets.apply(
            root = view,
            statusBarTop = cachedInsets.statusBarTop,
            navBarBottom = cachedInsets.navBarBottom,
            imeBottom = cachedInsets.imeBottom,
            navBarLeft = cachedInsets.navBarLeft,
            navBarRight = cachedInsets.navBarRight,
            contract = WorkspaceInsets.SCROLLED_APPBAR.copy(padLeft = true, padRight = true)
        )
    }

    private fun applyInsetsToDefault(view: View) {
        com.veilframe.app.ui.haptics.SliderHapticsHelper.attachRecursively(view)
        WorkspaceInsets.apply(
            root = view,
            statusBarTop = cachedInsets.statusBarTop,
            navBarBottom = cachedInsets.navBarBottom,
            imeBottom = cachedInsets.imeBottom,
            navBarLeft = cachedInsets.navBarLeft,
            navBarRight = cachedInsets.navBarRight,
            contract = WorkspaceInsets.DEFAULT.copy(padLeft = true, padRight = true)
        )
    }

    fun onDestroy() {
        hideInactive(null)
        activeWorkspace = null
        imageUpscalerBinding = null
        docScannerBinding = null
        backgroundRemoverBinding = null
        motionLabBinding = null
        provenanceBinding = null
        pdfSignatureView = null
        pdfUnlockView = null
        pdfStudioView = null
        pdfWatermarkView = null
        pdfExtractTextView = null
        pdfExtractPagesView = null
        pdfFlattenView = null
        pdfImpositionView = null
        pdfQuickToolView = null
        qrStudioBinding = null
    }
}
