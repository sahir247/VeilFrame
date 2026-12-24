@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.media

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.motion.ReframeTarget
import com.veilframe.app.cv.motion.VideoReframeEngine
import com.veilframe.app.ui.compose.components.findVfActivity
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow

/**
 * Source-aware M3 Expressive Compose target aspect chooser for Smart AI Auto-Reframe.
 *
 * Inspects source dimensions ([sourceWidth]x[sourceHeight]), disables redundant ratios that already
 * match the source aspect within 2.5%, previews exact cropped output resolution, and recommends
 * meaningful targets.
 */
object VideoReframeDialog {

    fun show(
        context: Context,
        sourceWidth: Int,
        sourceHeight: Int,
        currentAspectLabel: String,
        hasActiveReframe: Boolean,
        onSelectTarget: (ReframeTarget) -> Unit,
        onClearReframe: () -> Unit,
    ) {
        val safeW = sourceWidth.coerceAtLeast(2)
        val safeH = sourceHeight.coerceAtLeast(2)
        val options = VideoReframeEngine.availableTargetsForSource(safeW, safeH)
        val selectable = options.filterNot { it.isAlreadySourceAspect }
        if (selectable.isEmpty()) {
            Toast.makeText(context, "Source geometry has no alternate reframe ratios", Toast.LENGTH_SHORT).show()
            return
        }
        val activity = context.findVfActivity() ?: return
        val sourceMatchesRatio = options.firstOrNull { it.isAlreadySourceAspect }?.target?.ratioLabel
        val trackingMode = if (CvRuntime.isNativeAvailable) "AI subject tracking active" else "Static geometry fallback"
        val sourceSummary = buildString {
            append("Source: ${safeW}×${safeH}")
            if (sourceMatchesRatio != null) append(" ($sourceMatchesRatio)")
            append(" • $trackingMode computes a smooth panning crop across frames.")
        }
        val initialTarget = selectable.firstOrNull { currentAspectLabel.contains(it.target.ratioLabel) }?.target
            ?: options.firstOrNull { it.isRecommended }?.target
            ?: selectable.first().target

        showVfExpressiveDialogWindow(activity = activity, horizontalPadding = 16.dp) { dialog ->
            val colors = MaterialTheme.colorScheme
            var chosenTarget by remember { mutableStateOf(initialTarget) }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Smart AI Auto-Reframe Target",
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    color = colors.onSurface,
                )
                Text(
                    text = sourceSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    options.forEachIndexed { index, opt ->
                        val enabled = !opt.isAlreadySourceAspect
                        val isSelected = enabled && opt.target == chosenTarget
                        val headline = if (opt.isAlreadySourceAspect) {
                            "${opt.target.displayTitle} (${safeW}×${safeH})"
                        } else {
                            "${opt.target.displayTitle} (${opt.outputWidth}×${opt.outputHeight})" +
                                if (opt.isRecommended) " · Recommended" else ""
                        }
                        val subtext = if (opt.isAlreadySourceAspect) {
                            "Already source aspect (skipped)"
                        } else {
                            opt.target.subtitle
                        }
                        SegmentedListItem(
                            checked = isSelected,
                            onCheckedChange = { if (enabled) chosenTarget = opt.target },
                            enabled = enabled,
                            shapes = ListItemDefaults.segmentedShapes(index = index, count = options.size),
                            colors = ListItemDefaults.segmentedColors(
                                containerColor = colors.surfaceContainerLow,
                                selectedContainerColor = colors.secondaryContainer,
                                contentColor = colors.onSurface,
                                selectedContentColor = colors.onSecondaryContainer,
                            ),
                            leadingContent = {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    enabled = enabled,
                                )
                            },
                            supportingContent = {
                                Text(subtext, style = MaterialTheme.typography.bodySmall)
                            },
                            modifier = Modifier.heightIn(min = 52.dp),
                        ) {
                            Text(
                                text = headline,
                                style = if (isSelected) {
                                    MaterialTheme.typography.titleSmallEmphasized
                                } else {
                                    MaterialTheme.typography.bodyMedium
                                },
                            )
                        }
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasActiveReframe) {
                        TextButton(
                            onClick = {
                                dialog.dismiss()
                                onClearReframe()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Reset Original")
                        }
                    }
                    TextButton(
                        onClick = { dialog.dismiss() },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            dialog.dismiss()
                            onSelectTarget(chosenTarget)
                        },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Reframe Video")
                    }
                }
            }
        }
    }
}
