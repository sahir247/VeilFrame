@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.components

import android.graphics.Matrix
import android.graphics.Path as AndroidPath
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.veilframe.app.R

/**
 * Scales a [Morph] interpolated at [progress] (`0f..1f`) from normalized unit bounds
 * onto the Compose layout size.
 */
class VfMorphShape(
    private val morph: Morph,
    private val progress: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val path = morph.toPath(progress = progress.coerceIn(0f, 1f), path = AndroidPath())
        val matrix = Matrix().apply { setScale(size.width, size.height) }
        path.transform(matrix)
        return Outline.Generic(path.asComposePath())
    }
}

/**
 * Expressive icon badge whose silhouette smoothly morphs between [inactivePolygon] and
 * [activePolygon] using `MaterialTheme.motionScheme` springs (spatial for shape/rotation,
 * effects for color so tint never overshoots).
 */
@Composable
fun VfMorphingIconBadge(
    @DrawableRes iconRes: Int,
    active: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 24.dp,
    inactivePolygon: RoundedPolygon = MaterialShapes.Circle,
    activePolygon: RoundedPolygon = MaterialShapes.Cookie9Sided,
    activeContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    activeContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    inactiveContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    inactiveContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    rotateOnActive: Float = 0f,
    contentDescription: String? = null,
) {
    val motion = MaterialTheme.motionScheme
    val morph = remember(inactivePolygon, activePolygon) { Morph(inactivePolygon, activePolygon) }
    val progress by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = motion.defaultSpatialSpec(),
        label = "vf_badge_morph",
    )
    val rotation by animateFloatAsState(
        targetValue = if (active) rotateOnActive else 0f,
        animationSpec = motion.defaultSpatialSpec(),
        label = "vf_badge_rotate",
    )
    val container by animateColorAsState(
        targetValue = if (active) activeContainerColor else inactiveContainerColor,
        animationSpec = motion.defaultEffectsSpec(),
        label = "vf_badge_bg",
    )
    val content by animateColorAsState(
        targetValue = if (active) activeContentColor else inactiveContentColor,
        animationSpec = motion.defaultEffectsSpec(),
        label = "vf_badge_fg",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .graphicsLayer { rotationZ = rotation }
            .background(container, VfMorphShape(morph, progress)),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = content,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer { rotationZ = -rotation },
        )
    }
}

/** Tactile spring press scale driven by [MaterialTheme.motionScheme.fastSpatialSpec]. */
fun Modifier.vfPressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.95f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "vf_press_scale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Calm, animated expandable section for dense tool parameters (e.g. Fine tuning, Watermark).
 * Uses spatial springs for height/chevron and effects springs for alpha fade.
 */
@Composable
fun VfCollapsibleSection(
    title: String,
    summary: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = motion.fastSpatialSpec(),
        label = "vf_section_chevron",
    )
    val headerBg by animateColorAsState(
        targetValue = if (expanded) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = motion.defaultEffectsSpec(),
        label = "vf_section_bg",
    )

    Surface(
        color = headerBg,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable(onClick = onToggle)
                    .semantics {
                        role = Role.Button
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (!summary.isNullOrBlank()) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Icon(
                    painter = painterResource(R.drawable.ic_expand_more),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.defaultEffectsSpec()),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Unified M3 Expressive vertical reveal using `MaterialTheme.motionScheme`:
 * spatial spring for height changes and effects spring for alpha fades so no
 * expandable panel snaps or uses default cubic easing.
 */
@Composable
fun VfExpressiveReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        content = content,
    )
}
