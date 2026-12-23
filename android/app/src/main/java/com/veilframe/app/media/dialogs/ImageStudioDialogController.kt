package com.veilframe.app.media.dialogs

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.toColorInt
import com.veilframe.app.media.ImageBlurScope
import com.veilframe.app.media.ImageBlurType
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.blur.ImageBlurEngine
import com.veilframe.app.ui.compose.imagestudio.BlurBrushCanvasDialogContent
import com.veilframe.app.ui.compose.imagestudio.ImageBlurDialogContent
import com.veilframe.app.ui.compose.imagestudio.ImageColorFilterDialogContent
import com.veilframe.app.ui.compose.imagestudio.ImageCropDialogContent
import com.veilframe.app.ui.compose.imagestudio.ImageExifDialogContent
import com.veilframe.app.ui.compose.imagestudio.ImageResizeDialogContent
import com.veilframe.app.ui.compose.imagestudio.ImageRotateDialogContent
import com.veilframe.app.ui.compose.imagestudio.ImageWatermarkDialogContent
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Isolated M3 Expressive Compose dialog controller for Image Studio editing tools.
 * Uses [ComponentDialog] + [attachVeilFrameDialogOwners] and [CoalescingImagePreviewRenderer]
 * so all draft rendering executes off the main thread without leaking bitmaps.
 */
class ImageStudioDialogController(
    private val activity: AppCompatActivity,
    private val scope: CoroutineScope,
    private val editState: ImageEditState,
    private val getPreviewSourceBitmap: () -> Bitmap?,
    private val getOriginalDimensions: () -> Pair<Int, Int>,
    private val renderLivePreview: (ImageEditState) -> Bitmap?,
    private val onEditsChanged: () -> Unit,
) {
    private fun createComposeDialog(
        fullscreen: Boolean = false,
        content: @Composable (ComponentDialog) -> Unit,
    ): ComponentDialog {
        val dlg = if (fullscreen) {
            ComponentDialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        } else {
            ComponentDialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        }
        val composeView = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    content(dlg)
                }
            }
        }
        attachVeilFrameDialogOwners(dlg, activity)
        dlg.setContentView(composeView)
        dlg.window?.apply {
            if (fullscreen) {
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            } else {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.6f)
            }
        }
        return dlg
    }

    private fun buildPreviewRenderer(
        widthOverride: Int? = null,
        heightOverride: Int? = null,
        onRendered: (Bitmap?) -> Unit,
    ): CoalescingImagePreviewRenderer? {
        val source = getPreviewSourceBitmap()?.takeUnless { it.isRecycled } ?: return null
        val (fullW, fullH) = getOriginalDimensions()
        val w = widthOverride ?: fullW.takeIf { it > 0 } ?: source.width
        val h = heightOverride ?: fullH.takeIf { it > 0 } ?: source.height
        return CoalescingImagePreviewRenderer(
            ownerScope = scope,
            input = source,
            originalWidth = w,
            originalHeight = h,
            onRendered = onRendered,
        )
    }

    fun showCropDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        val baseBmp = getPreviewSourceBitmap()?.takeUnless { it.isRecycled }
        val initialRect = if (editState.isCropped()) {
            RectF(editState.cropLeft, editState.cropTop, editState.cropRight, editState.cropBottom)
        } else null
        createComposeDialog { dlg ->
            ImageCropDialogContent(
                sourceBitmap = baseBmp,
                initialAspect = editState.cropAspect,
                initialRect = initialRect,
                onApply = { normRect, aspect ->
                    editState.cropLeft = normRect.left
                    editState.cropTop = normRect.top
                    editState.cropRight = normRect.right
                    editState.cropBottom = normRect.bottom
                    editState.cropAspect = aspect
                    onEditsChanged()
                    dlg.dismiss()
                },
                onClose = { dlg.dismiss() },
            )
        }.show()
    }

    fun showResizeDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        val dims = getOriginalDimensions()
        val source = getPreviewSourceBitmap()?.takeUnless { it.isRecycled }
        val fullW = dims.first.takeIf { it > 0 } ?: (source?.width ?: 1920)
        val fullH = dims.second.takeIf { it > 0 } ?: (source?.height ?: 1080)
        val origW = if (editState.isCropped()) {
            ((editState.cropRight - editState.cropLeft) * fullW).toInt().coerceAtLeast(16)
        } else fullW
        val origH = if (editState.isCropped()) {
            ((editState.cropBottom - editState.cropTop) * fullH).toInt().coerceAtLeast(16)
        } else fullH
        val initialW = if (editState.resizeWidth > 0) editState.resizeWidth else origW
        val initialH = if (editState.resizeHeight > 0) editState.resizeHeight else origH

        var previewBitmap by mutableStateOf<Bitmap?>(source)
        val renderer = buildPreviewRenderer(widthOverride = origW, heightOverride = origH) { bmp ->
            previewBitmap = bmp?.takeUnless { it.isRecycled }
        }
        val dlg = createComposeDialog { d ->
            ImageResizeDialogContent(
                previewBitmap = previewBitmap,
                origW = origW,
                origH = origH,
                initialScale = editState.resizeScale,
                initialW = initialW,
                initialH = initialH,
                initialKeepAspect = editState.keepAspect,
                onDraftChanged = { scale, w, h ->
                    renderer?.request(
                        editState.copy(
                            resizeScale = scale,
                            resizeWidth = w,
                            resizeHeight = h,
                            keepAspect = editState.keepAspect,
                        ),
                    )
                },
                onApply = { scale, w, h, keepAspect ->
                    editState.resizeScale = scale
                    editState.resizeWidth = w
                    editState.resizeHeight = h
                    editState.keepAspect = keepAspect
                    onEditsChanged()
                    d.dismiss()
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener {
            previewBitmap = null
            renderer?.close()
        }
        dlg.show()
    }

    fun showRotateDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        var previewBitmap by mutableStateOf<Bitmap?>(getPreviewSourceBitmap()?.takeUnless { it.isRecycled })
        val renderer = buildPreviewRenderer { bmp ->
            previewBitmap = bmp?.takeUnless { it.isRecycled }
        }
        val dlg = createComposeDialog { d ->
            ImageRotateDialogContent(
                previewBitmap = previewBitmap,
                initialAngle = editState.rotationAngle,
                initialFlipH = editState.flipH,
                initialFlipV = editState.flipV,
                onDraftChanged = { angle, flipH, flipV ->
                    renderer?.request(
                        editState.copy(rotationAngle = angle, flipH = flipH, flipV = flipV),
                    )
                },
                onApply = { angle, flipH, flipV ->
                    editState.rotationAngle = angle
                    editState.flipH = flipH
                    editState.flipV = flipV
                    onEditsChanged()
                    d.dismiss()
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener {
            previewBitmap = null
            renderer?.close()
        }
        dlg.show()
    }

    fun showTextWatermarkDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        val initialHex = normalizeColorHex(editState.watermarkColor)
        var previewBitmap by mutableStateOf<Bitmap?>(getPreviewSourceBitmap()?.takeUnless { it.isRecycled })
        val renderer = buildPreviewRenderer { bmp ->
            previewBitmap = bmp?.takeUnless { it.isRecycled }
        }
        val dlg = createComposeDialog { d ->
            ImageWatermarkDialogContent(
                previewBitmap = previewBitmap,
                initialText = editState.watermarkText,
                initialSize = editState.watermarkSize,
                initialPosition = editState.watermarkPosition,
                initialColor = initialHex,
                initialOpacity = editState.watermarkOpacity,
                initialFont = editState.watermarkFont,
                onDraftChanged = { text, size, pos, color, opacity, font ->
                    val safeColor = parseSafeColorHex(color) ?: initialHex
                    renderer?.request(
                        editState.copy(
                            watermarkText = text,
                            watermarkSize = size,
                            watermarkPosition = pos,
                            watermarkColor = safeColor,
                            watermarkOpacity = opacity,
                            watermarkFont = font,
                        ),
                    )
                },
                onApply = { text, size, pos, color, opacity, font ->
                    editState.watermarkText = text
                    editState.watermarkSize = size
                    editState.watermarkPosition = pos
                    editState.watermarkColor = parseSafeColorHex(color) ?: initialHex
                    editState.watermarkOpacity = opacity
                    editState.watermarkFont = font
                    onEditsChanged()
                    d.dismiss()
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener {
            previewBitmap = null
            renderer?.close()
        }
        dlg.show()
    }

    fun showColorFilterDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        var previewBitmap by mutableStateOf<Bitmap?>(getPreviewSourceBitmap()?.takeUnless { it.isRecycled })
        val renderer = buildPreviewRenderer { bmp ->
            previewBitmap = bmp?.takeUnless { it.isRecycled }
        }
        val dlg = createComposeDialog { d ->
            ImageColorFilterDialogContent(
                previewBitmap = previewBitmap,
                initialFilter = editState.filter,
                initialBgType = editState.bgType,
                onDraftChanged = { filter, bgType ->
                    renderer?.request(editState.copy(filter = filter, bgType = bgType))
                },
                onApply = { filter, bgType ->
                    editState.filter = filter
                    editState.bgType = bgType
                    onEditsChanged()
                    d.dismiss()
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener {
            previewBitmap = null
            renderer?.close()
        }
        dlg.show()
    }

    fun showExifDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        createComposeDialog { d ->
            ImageExifDialogContent(
                initialStripExif = editState.stripExif,
                initialMake = editState.exifMake,
                initialModel = editState.exifModel,
                initialSoftware = editState.exifSoftware,
                initialDateTime = editState.exifDateTime,
                initialGps = editState.exifGps,
                onApply = { stripExif, make, model, software, dateTime, gps ->
                    editState.stripExif = stripExif
                    editState.exifMake = make
                    editState.exifModel = model
                    editState.exifSoftware = software
                    editState.exifDateTime = dateTime
                    editState.exifGps = gps
                    onEditsChanged()
                    d.dismiss()
                },
                onClose = { d.dismiss() },
            )
        }.show()
    }

    fun showBlurDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        val initialScope = editState.blurScope.takeIf { it != ImageBlurScope.NONE } ?: ImageBlurScope.BACKGROUND
        var draftMask: Bitmap? by mutableStateOf(editState.blurBrushMask?.takeUnless { it.isRecycled }
            ?.let { Bitmap.createBitmap(it) })
        var draftSubjectCutout: Bitmap? =
            editState.blurBgSubjectCutout?.takeUnless { it.isRecycled }?.let { Bitmap.createBitmap(it) }
        var isExtractingSubject = false
        var lastBlurScope = initialScope
        var lastBlurType = editState.blurType
        var lastBlurRadius = editState.blurRadius

        var previewBitmap by mutableStateOf<Bitmap?>(getPreviewSourceBitmap()?.takeUnless { it.isRecycled })
        val renderer = buildPreviewRenderer { bmp ->
            previewBitmap = bmp?.takeUnless { it.isRecycled }
        }

        fun requestPreview(s: ImageBlurScope, t: ImageBlurType, r: Int) {
            lastBlurScope = s
            lastBlurType = t
            lastBlurRadius = r
            if (s == ImageBlurScope.BACKGROUND && draftSubjectCutout == null && !isExtractingSubject) {
                val baseBmp = renderLivePreview(editState.deepCopy().apply { blurScope = ImageBlurScope.NONE })
                if (baseBmp != null) {
                    isExtractingSubject = true
                    scope.launch(Dispatchers.Default) {
                        val cutout = ImageBlurEngine.extractSubjectMask(activity, baseBmp)
                        baseBmp.recycle()
                        withContext(Dispatchers.Main) {
                            isExtractingSubject = false
                            draftSubjectCutout = cutout
                            renderer?.request(
                                editState.copy(
                                    blurScope = lastBlurScope,
                                    blurType = lastBlurType,
                                    blurRadius = lastBlurRadius,
                                    blurBrushMask = draftMask,
                                    blurBgSubjectCutout = draftSubjectCutout,
                                ),
                            )
                        }
                    }
                }
            }
            renderer?.request(
                editState.copy(
                    blurScope = s,
                    blurType = t,
                    blurRadius = r,
                    blurBrushMask = draftMask,
                    blurBgSubjectCutout = draftSubjectCutout,
                ),
            )
        }

        val dlg = createComposeDialog { d ->
            ImageBlurDialogContent(
                previewBitmap = previewBitmap,
                initialScope = initialScope,
                initialType = editState.blurType,
                initialRadius = editState.blurRadius,
                hasBrushMask = draftMask != null,
                onDraftChanged = { s, t, r -> requestPreview(s, t, r) },
                onOpenBrushCanvas = { s, t, r ->
                    val draftForCanvas = editState.deepCopy().apply {
                        blurScope = s
                        blurType = t
                        blurRadius = r
                        blurBgSubjectCutout = draftSubjectCutout
                    }
                    val canvasBase = renderLivePreview(draftForCanvas)
                        ?: getPreviewSourceBitmap()?.takeUnless { it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)
                    if (canvasBase != null) {
                        showBlurBrushCanvasDialog(canvasBase, t, r, draftMask) { newMask ->
                            draftMask = newMask
                            requestPreview(s, t, r)
                        }
                    } else {
                        Toast.makeText(activity, "Preview bitmap unavailable for canvas", Toast.LENGTH_SHORT).show()
                    }
                },
                onApply = { s, t, r ->
                    editState.blurScope = s
                    editState.blurType = t
                    editState.blurRadius = r
                    editState.blurBrushMask = draftMask
                    editState.blurBgSubjectCutout = draftSubjectCutout
                    onEditsChanged()
                    d.dismiss()
                },
                onReset = {
                    editState.blurScope = ImageBlurScope.NONE
                    editState.blurBrushMask = null
                    editState.blurBgSubjectCutout = null
                    onEditsChanged()
                    d.dismiss()
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener {
            previewBitmap = null
            renderer?.close()
        }
        dlg.show()
    }

    fun showBlurBrushCanvasDialog(
        sourceBitmap: Bitmap,
        blurType: ImageBlurType,
        radius: Int,
        initialMask: Bitmap?,
        onDone: (Bitmap?) -> Unit,
    ) {
        scope.launch(Dispatchers.Default) {
            val blurred = ImageBlurEngine.applyBlur(sourceBitmap, blurType, radius)
            withContext(Dispatchers.Main) {
                if (activity.isDestroyed || activity.isFinishing || sourceBitmap.isRecycled) {
                    blurred.recycle()
                    return@withContext
                }
                val dlg = createComposeDialog(fullscreen = true) { d ->
                    BlurBrushCanvasDialogContent(
                        sourceBitmap = sourceBitmap,
                        blurredBitmap = blurred,
                        initialMask = initialMask,
                        onApply = { mask ->
                            onDone(mask)
                            d.dismiss()
                        },
                        onClose = { d.dismiss() },
                    )
                }
                dlg.setOnDismissListener {
                    blurred.recycle()
                    if (sourceBitmap !== getPreviewSourceBitmap()) {
                        sourceBitmap.recycle()
                    }
                }
                dlg.show()
            }
        }
    }

    private fun normalizeColorHex(colorStr: String): String = when (colorStr.trim().lowercase()) {
        "white" -> "#FFFFFF"
        "black" -> "#000000"
        "red" -> "#EF4444"
        "yellow" -> "#EAB308"
        "blue" -> "#3B82F6"
        "green" -> "#10B981"
        "cyan" -> "#06B6D4"
        "magenta" -> "#D946EF"
        "orange" -> "#F97316"
        "gold" -> "#F59E0B"
        "emerald" -> "#059669"
        "teal" -> "#14B8A6"
        "violet" -> "#8B5CF6"
        "pink" -> "#EC4899"
        "coral" -> "#F43F5E"
        "slate" -> "#64748B"
        else -> parseSafeColorHex(colorStr) ?: "#FFFFFF"
    }

    private fun parseSafeColorHex(raw: String): String? {
        val trimmed = raw.trim()
        val candidate = when {
            trimmed.length == 7 || trimmed.length == 9 -> trimmed
            trimmed.length == 6 && !trimmed.startsWith("#") -> "#$trimmed"
            else -> return null
        }
        return runCatching {
            candidate.toColorInt()
            candidate
        }.getOrNull()
    }
}
