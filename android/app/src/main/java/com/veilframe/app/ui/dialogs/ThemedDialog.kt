package com.veilframe.app.ui.dialogs

import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.settings.ThemeSettingsManager

/** Apply the chosen font after dialog decor exists. Explicit editor fonts may opt out via tag. */
internal fun MaterialAlertDialogBuilder.showWithTypography(): AlertDialog = show().also { dialog ->
    dialog.window?.decorView?.let(ThemeSettingsManager::applyTypography)
}
