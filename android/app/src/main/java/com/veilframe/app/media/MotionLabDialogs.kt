package com.veilframe.app.media

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.appcompat.app.AlertDialog
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.ui.compose.motion.MotionLongVideoWarningContent
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import com.veilframe.app.ui.dialogs.showWithTypography

/**
 * Dialog builders for Motion Lab's long-video (>30s) notice and cancel confirmation.
 */
internal object MotionLabDialogs {

    const val PREFS_NAME = "veilframe_motion_lab"
    const val KEY_SKIP_LONG_VIDEO_WARNING = "skip_long_video_warning"

    fun shouldSkipLongVideoWarning(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SKIP_LONG_VIDEO_WARNING, false)

    internal fun setSkipLongVideoWarning(context: Context, skip: Boolean) {
        if (skip) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SKIP_LONG_VIDEO_WARNING, true)
                .apply()
        }
    }

    fun showLongVideoWarningDialog(activity: Activity, durationS: Long): Dialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val message = activity.getString(R.string.ui_motion_long_video_message, durationS)
        val dialog = ComponentDialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(false)
        }
        val composeView = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    MotionLongVideoWarningContent(
                        message = message,
                        onConfirm = { doNotShowAgain ->
                            setSkipLongVideoWarning(activity, doNotShowAgain)
                            dialog.dismiss()
                        },
                    )
                }
            }
        }
        attachVeilFrameDialogOwners(dialog, activity)
        dialog.setContentView(composeView)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
        }
        dialog.show()
        return dialog
    }

    fun showCancelConfirmationDialog(
        activity: Activity,
        onConfirmCancel: () -> Unit,
    ): AlertDialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        return MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ui_motion_cancel_confirm_title)
            .setMessage(R.string.ui_motion_cancel_confirm_message)
            .setPositiveButton(R.string.ui_motion_stop_processing) { _, _ ->
                onConfirmCancel()
            }
            .setNegativeButton(R.string.ui_motion_keep_running, null)
            .showWithTypography()
    }
}
