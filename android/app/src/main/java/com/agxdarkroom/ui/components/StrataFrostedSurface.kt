package com.agxdarkroom.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Reusable One UI 9 frosted dark glass container for floating viewfinder sub-bars,
 * aspect ratio popovers, and stock/compare pills.
 */
@Composable
fun StrataFrostedSurface(
    modifier: Modifier = Modifier,
    shape: Shape = StrataTheme.shapes.subBar,
    backgroundColor: Color = StrataTheme.colors.scrimFrosted,
    borderColor: Color = StrataTheme.colors.hairlineBorder,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundColor)
            .border(width = 0.75.dp, color = borderColor, shape = shape),
        contentAlignment = contentAlignment,
        content = content
    )
}

/**
 * Flagship One UI tactile press-scale modifier: scales smoothly down to [pressedScale] on touch
 * and rebounds crisply on release via [StrataMotion.springTactile] with zero layout reflow.
 */
fun Modifier.strataPressable(
    enabled: Boolean = true,
    pressedScale: Float = 0.92f,
    onClick: () -> Unit
): Modifier = composed {
    val motion = StrataTheme.motion
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = motion.springTactile(),
        label = "strataPressScale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick
        )
}
