@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.components

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.app.Activity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import kotlinx.coroutines.launch

data class VfDialogOption(
    val title: String,
    val subtitle: String? = null,
    @param:DrawableRes val iconRes: Int? = null,
    val isPrimary: Boolean = false,
    val onClick: () -> Unit,
)

private fun showExpressiveDialogWindow(
    activity: Activity,
    cancelable: Boolean = true,
    content: @Composable (ComponentDialog) -> Unit,
): ComponentDialog? {
    if (activity.isDestroyed || activity.isFinishing) return null
    val dialog = ComponentDialog(activity).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCancelable(cancelable)
        setCanceledOnTouchOutside(cancelable)
    }
    val composeView = ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            VeilFrameExpressiveTheme(context = activity) {
                VfAnimatedDialogContainer {
                    content(dialog)
                }
            }
        }
    }
    attachVeilFrameDialogOwners(dialog, activity)
    dialog.setContentView(composeView)
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.58f)
    }
    dialog.show()
    return dialog
}

@Composable
private fun VfAnimatedDialogContainer(
    content: @Composable () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val scale = remember { Animatable(0.92f) }
    val alpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        launch { scale.animateTo(1f, animationSpec = motion.fastSpatialSpec()) }
        launch { alpha.animateTo(1f, animationSpec = motion.fastEffectsSpec()) }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        tonalElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
            },
    ) {
        content()
    }
}

/**
 * M3 Expressive replacement for `AlertDialog.Builder` confirmation dialogs.
 */
fun showVfConfirmDialog(
    activity: Activity,
    title: String,
    message: String,
    confirmLabel: String,
    cancelLabel: String? = "Cancel",
    neutralLabel: String? = null,
    isDestructive: Boolean = false,
    monospace: Boolean = false,
    selectable: Boolean = false,
    onNeutral: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    onConfirm: () -> Unit,
): ComponentDialog? = showExpressiveDialogWindow(activity) { dialog ->
    val colors = MaterialTheme.colorScheme
    val messageStyle = if (monospace) {
        MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    } else {
        MaterialTheme.typography.bodyMedium
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = colors.onSurface,
        )
        if (selectable) {
            SelectionContainer {
                Text(
                    text = message,
                    style = messageStyle,
                    color = colors.onSurfaceVariant,
                )
            }
        } else {
            Text(
                text = message,
                style = messageStyle,
                color = colors.onSurfaceVariant,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (neutralLabel != null) {
                TextButton(
                    onClick = { dialog.dismiss(); onNeutral?.invoke() },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(neutralLabel, maxLines = 1)
                }
            }
            if (cancelLabel != null) {
                TextButton(
                    onClick = { dialog.dismiss(); onCancel?.invoke() },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(cancelLabel, maxLines = 1)
                }
            }
            Button(
                onClick = { dialog.dismiss(); onConfirm() },
                shapes = ButtonDefaults.shapes(),
                colors = if (isDestructive) {
                    ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(confirmLabel, maxLines = 1)
            }
        }
    }
}

/**
 * M3 Expressive replacement for `AlertDialog.Builder.setItems` / `setSingleChoiceItems`
 * and multi-option export/action prompts. Uses `SegmentedListItem` rows with `48dp+` targets.
 */
fun showVfChoiceDialog(
    activity: Activity,
    title: String,
    message: String? = null,
    options: List<VfDialogOption>,
    selectedIndex: Int = -1,
    cancelLabel: String = "Cancel",
): ComponentDialog? = showExpressiveDialogWindow(activity) { dialog ->
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = colors.onSurface,
            )
            if (!message.isNullOrBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            options.forEachIndexed { index, option ->
                val isSelected = index == selectedIndex || option.isPrimary
                SegmentedListItem(
                    checked = isSelected,
                    onCheckedChange = {
                        dialog.dismiss()
                        option.onClick()
                    },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = options.size),
                    colors = ListItemDefaults.segmentedColors(
                        containerColor = colors.surfaceContainerLow,
                        selectedContainerColor = if (option.isPrimary) {
                            colors.primaryContainer
                        } else {
                            colors.secondaryContainer
                        },
                        contentColor = colors.onSurface,
                        selectedContentColor = if (option.isPrimary) {
                            colors.onPrimaryContainer
                        } else {
                            colors.onSecondaryContainer
                        },
                        supportingContentColor = colors.onSurfaceVariant,
                        selectedSupportingContentColor = if (option.isPrimary) {
                            colors.onPrimaryContainer.copy(alpha = 0.85f)
                        } else {
                            colors.onSecondaryContainer.copy(alpha = 0.85f)
                        },
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    leadingContent = option.iconRes?.let { iconRes ->
                        {
                            Icon(
                                painter = painterResource(iconRes),
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    },
                    supportingContent = option.subtitle?.let { sub ->
                        {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(
                        text = option.title,
                        style = if (isSelected) {
                            MaterialTheme.typography.titleSmallEmphasized
                        } else {
                            MaterialTheme.typography.bodyLarge
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            OutlinedButton(
                onClick = { dialog.dismiss() },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(cancelLabel)
            }
        }
    }
}
