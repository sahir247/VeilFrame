@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.scanner

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.core.graphics.drawable.toDrawable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import com.veilframe.app.ui.views.InteractiveDocumentCropView

private val CORNER_SHORT_LABELS = listOf("TL", "TR", "BR", "BL")
private val CORNER_FULL_NAMES = listOf("Top left corner", "Top right corner", "Bottom right corner", "Bottom left corner")
private const val NUDGE_STEP = 0.02f

internal class DocumentCropEditorHandle(
    val dialog: Dialog,
    val cropView: () -> InteractiveDocumentCropView?,
    private val setDetecting: (Boolean) -> Unit,
) {
    fun updateDetecting(detecting: Boolean) = setDetecting(detecting)
}

/**
 * Shows the FairScan-style M3 Expressive crop editor dialog wrapping [InteractiveDocumentCropView]
 * in `AndroidView` with accessible non-gesture corner selector + directional nudge buttons (`#15`).
 */
internal fun showDocumentCropEditorComposeDialog(
    context: Context,
    sourceBitmap: Bitmap,
    initialCorners: List<PointF>?,
    initialRotationDegrees: Int = 0,
    onAutoDetect: (InteractiveDocumentCropView) -> Unit,
    onApply: (List<PointF>, Int) -> Boolean,
    onDismiss: () -> Unit,
): DocumentCropEditorHandle {
    val dialog = ComponentDialog(context).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setOnDismissListener { onDismiss() }
    }
    var viewRef: InteractiveDocumentCropView? = null
    val detectingState = mutableStateOf(false)
    val initialCopy = initialCorners?.map { PointF(it.x, it.y) }
    val normalizedInitRot = ((initialRotationDegrees % 360) + 360) % 360

    val composeView = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            VeilFrameExpressiveTheme(context = context) {
                DocumentCropEditorScreen(
                    sourceBitmap = sourceBitmap,
                    initialCorners = initialCopy,
                    initialRotationDegrees = normalizedInitRot,
                    isDetecting = detectingState.value,
                    onViewReady = { v -> viewRef = v },
                    onAutoDetect = { viewRef?.let(onAutoDetect) },
                    onRevert = {
                        viewRef?.let { v ->
                            v.setDisplayRotation(normalizedInitRot)
                            if (initialCopy != null && initialCopy.size == 4) {
                                v.setCorners(initialCopy.map { PointF(it.x, it.y) })
                            } else {
                                v.setSource(sourceBitmap, null)
                            }
                        }
                    },
                    onFullImage = { viewRef?.resetToFullImage() },
                    onCancel = { dialog.dismiss() },
                    onApply = { rotationDegrees ->
                        val corners = viewRef?.getCornersInSource().orEmpty()
                        if (onApply(corners, rotationDegrees)) {
                            dialog.dismiss()
                        }
                    },
                )
            }
        }
    }

    attachVeilFrameDialogOwners(dialog, context)
    dialog.setContentView(composeView)
    dialog.window?.apply {
        setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.6f)
    }
    dialog.show()

    return DocumentCropEditorHandle(
        dialog = dialog,
        cropView = { viewRef },
        setDetecting = { detectingState.value = it },
    )
}

@Composable
private fun DocumentCropEditorScreen(
    sourceBitmap: Bitmap,
    initialCorners: List<PointF>?,
    initialRotationDegrees: Int,
    isDetecting: Boolean,
    onViewReady: (InteractiveDocumentCropView) -> Unit,
    onAutoDetect: () -> Unit,
    onRevert: () -> Unit,
    onFullImage: () -> Unit,
    onCancel: () -> Unit,
    onApply: (Int) -> Unit,
) {
    var selectedCorner by remember { mutableIntStateOf(0) }
    var rotationDegrees by remember { mutableIntStateOf(initialRotationDegrees) }
    var lastAnnouncement by remember { mutableStateOf("") }
    var cropViewRef by remember { mutableStateOf<InteractiveDocumentCropView?>(null) }

    fun rotateBy(delta: Int) {
        val next = ((rotationDegrees + delta) % 360 + 360) % 360
        rotationDegrees = next
        cropViewRef?.setDisplayRotation(next)
        lastAnnouncement = "Rotated to $next°"
    }

    fun nudge(dx: Float, dy: Float, directionLabel: String) {
        if (cropViewRef?.nudgeCorner(selectedCorner, dx, dy) == true) {
            lastAnnouncement = "${CORNER_FULL_NAMES[selectedCorner]} moved $directionLabel"
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: title + Auto bounds + Revert + Full
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.vf_ds_crop_title),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onAutoDetect,
                    enabled = !isDetecting,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (isDetecting) R.string.vf_ds_detecting else R.string.vf_ds_auto_bounds), maxLines = 1)
                }
                TextButton(
                    onClick = {
                        rotationDegrees = initialRotationDegrees
                        onRevert()
                    },
                    enabled = !isDetecting,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_ds_revert), maxLines = 1)
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
            ) {
                val motion = MaterialTheme.motionScheme
                val hintText = lastAnnouncement.ifBlank { stringResource(R.string.vf_ds_crop_hint) }
                AnimatedContent(
                    targetState = hintText,
                    transitionSpec = {
                        fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                    },
                    label = "crop_hint",
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) { displayed ->
                    Text(
                        text = displayed,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                TextButton(
                    onClick = onFullImage,
                    enabled = !isDetecting,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_ds_full_image), maxLines = 1)
                }
            }

            // Interactive FairScan-style Crop Canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.scrim),
            ) {
                AndroidView(
                    factory = { ctx ->
                        InteractiveDocumentCropView(ctx).apply {
                            setSource(sourceBitmap, initialCorners)
                            setDisplayRotation(rotationDegrees)
                            setSelectedCorner(selectedCorner)
                            onCornerTouched = { idx -> selectedCorner = idx }
                            cropViewRef = this
                            onViewReady(this)
                        }
                    },
                    update = { view ->
                        view.setDisplayRotation(rotationDegrees)
                        view.setSelectedCorner(selectedCorner)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Non-gesture accessible corner selector + directional nudge controls (#15)
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CORNER_SHORT_LABELS.forEachIndexed { idx, label ->
                        val shape = when (idx) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            CORNER_SHORT_LABELS.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }
                        ToggleButton(
                            checked = selectedCorner == idx,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    selectedCorner = idx
                                    cropViewRef?.setSelectedCorner(idx)
                                    lastAnnouncement = "Selected ${CORNER_FULL_NAMES[idx]}"
                                }
                            },
                            shapes = shape,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = CORNER_FULL_NAMES[idx] },
                        ) {
                            Text(label, maxLines = 1)
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FilledTonalIconButton(
                        onClick = { rotateBy(-90) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_rotate),
                            contentDescription = stringResource(R.string.vf_ds_rotate_left_cd),
                            modifier = Modifier.graphicsLayer { scaleX = -1f },
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { rotateBy(90) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_rotate), contentDescription = stringResource(R.string.vf_ds_rotate_cd))
                    }
                    FilledTonalIconButton(
                        onClick = { nudge(-NUDGE_STEP, 0f, "left") },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_ds_nudge_left_cd))
                    }
                    FilledTonalIconButton(
                        onClick = { nudge(0f, -NUDGE_STEP, "up") },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_expand_less), contentDescription = stringResource(R.string.vf_ds_nudge_up_cd))
                    }
                    FilledTonalIconButton(
                        onClick = { nudge(0f, NUDGE_STEP, "down") },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_expand_more), contentDescription = stringResource(R.string.vf_ds_nudge_down_cd))
                    }
                    FilledTonalIconButton(
                        onClick = { nudge(NUDGE_STEP, 0f, "right") },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = stringResource(R.string.vf_ds_nudge_right_cd))
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // Pinned Bottom Actions
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_cancel), maxLines = 1)
                }
                Button(
                    onClick = { onApply(rotationDegrees) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .weight(1.3f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_done), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.vf_ds_apply_crop), maxLines = 1)
                }
            }
        }
    }
}
