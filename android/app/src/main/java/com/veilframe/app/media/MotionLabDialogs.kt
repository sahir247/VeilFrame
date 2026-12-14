package com.veilframe.app.media

import android.app.Activity
import android.content.Context
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.ui.dialogs.showWithTypography
import com.veilframe.app.R

/**
 * Dialog builders for Motion Lab's long-video (>30s) notice and cancel confirmation.
 */
internal object MotionLabDialogs {

    const val PREFS_NAME = "veilframe_motion_lab"
    const val KEY_SKIP_LONG_VIDEO_WARNING = "skip_long_video_warning"

    fun shouldSkipLongVideoWarning(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SKIP_LONG_VIDEO_WARNING, false)

    fun showLongVideoWarningDialog(activity: Activity, durationS: Long): AlertDialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_motion_long_video_warning, null)
        val cbDoNotShow = dialogView.findViewById<MaterialCheckBox>(R.id.cbDoNotShowAgain)
        val tvMessage = dialogView.findViewById<TextView>(R.id.tvWarningMessage)
        tvMessage.text = activity.getString(R.string.ui_motion_long_video_message, durationS)

        return MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ui_motion_long_video_warning_title)
            .setView(dialogView)
            .setCancelable(false)
            .setPositiveButton(R.string.ui_ok) { _, _ ->
                if (cbDoNotShow.isChecked) {
                    activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(KEY_SKIP_LONG_VIDEO_WARNING, true)
                        .apply()
                }
            }
            .showWithTypography()
    }

    fun showCancelConfirmationDialog(
        activity: Activity,
        onConfirmCancel: () -> Unit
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
