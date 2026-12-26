package com.veilframe.app.qr.ui

import android.content.Context
import android.graphics.Color
import androidx.core.graphics.drawable.toDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.ui.compose.qr.QrColorPickerContent
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme

/**
 * Pure Compose Material 3 Expressive color picker dialog wrapper preserving existing callers
 * (`QrStudioController` and `PdfQuickToolController`) without `dialog_qr_color_picker.xml`.
 */
class QrColorPickerDialog(
    private val context: Context,
    private val initialColor: Int,
    private val contrastAgainstColor: Int,
    private val isForeground: Boolean,
    private val titleOverride: String? = null,
    private val subtitleOverride: String? = null,
    private val onColorSelected: (Int) -> Unit,
) {
    fun show(): ComponentDialog {
        val dialog = ComponentDialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = context) {
                    QrColorPickerContent(
                        initialColor = initialColor,
                        contrastAgainstColor = contrastAgainstColor,
                        isForeground = isForeground,
                        titleOverride = titleOverride,
                        subtitleOverride = subtitleOverride,
                        onDismiss = { dialog.dismiss() },
                        onApply = { color ->
                            onColorSelected(color)
                            dialog.dismiss()
                        },
                    )
                }
            }
        }
        dialog.setContentView(
            composeView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        dialog.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        dialog.show()
        return dialog
    }
}
