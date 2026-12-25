package com.agxdarkroom.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.theme.StrataMotion
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.roundToInt

/**
 * Alignment-aware One UI 9 origin-anchored pill expansion transition:
 * - Center trigger (`pivotFractionX == 0.5f`): expands symmetrically from [TransformOrigin.Center].
 * - Left trigger (`pivotFractionX < 0.5f`): expands outward from the left origin while smoothly
 *   sliding rightward into its centered resting position (and collapses back left).
 * - Right trigger (`pivotFractionX > 0.5f`): expands outward from the right origin while smoothly
 *   sliding leftward into its centered resting position (and collapses back right).
 */
fun StrataMotion.originPillTransition(pivotFractionX: Float = 0.5f): ContentTransform {
    val clampedPivot = pivotFractionX.coerceIn(0f, 1f)
    val origin = if (kotlin.math.abs(clampedPivot - 0.5f) < 0.04f) {
        TransformOrigin.Center
    } else {
        TransformOrigin(clampedPivot, 0.5f)
    }
    val isEdgeOrigin = kotlin.math.abs(clampedPivot - 0.5f) >= 0.04f
    val enterScale = if (isEdgeOrigin) 0.78f else 0.88f
    val exitScale = if (isEdgeOrigin) 0.80f else 0.90f
    val slideOffset: (Int) -> Int = { fullWidth ->
        when {
            clampedPivot < 0.46f -> -(fullWidth / 7)
            clampedPivot > 0.54f -> (fullWidth / 7)
            else -> 0
        }
    }

    val enter = fadeIn(mediumTween()) +
        scaleIn(initialScale = enterScale, transformOrigin = origin, animationSpec = morphTween()) +
        if (isEdgeOrigin) {
            slideInHorizontally(animationSpec = morphTween(), initialOffsetX = slideOffset)
        } else {
            fadeIn(mediumTween())
        }

    val exit = fadeOut(exitTween()) +
        scaleOut(targetScale = exitScale, transformOrigin = origin, animationSpec = exitTween()) +
        if (isEdgeOrigin) {
            slideOutHorizontally(animationSpec = exitTween(), targetOffsetX = slideOffset)
        } else {
            fadeOut(exitTween())
        }

    return enter togetherWith exit
}

/**
 * Shared One UI 9 centered pill content transition (symmetric center-origin scale + fade).
 */
fun StrataMotion.unifiedPillTransition(): ContentTransform =
    originPillTransition(pivotFractionX = 0.5f)

/**
 * Canonical One UI 9 dark capsule container (`surfaceCapsule` + subtle `hairlineBorder`).
 */
@Composable
fun StrataSurfacePill(
    modifier: Modifier = Modifier,
    height: Dp = 52.dp,
    backgroundColor: Color = StrataTheme.colors.surfaceCapsule,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    Box(
        modifier = modifier
            .height(height)
            .clip(shapes.capsule)
            .background(backgroundColor)
            .border(width = 0.75.dp, color = colors.hairlineBorder, shape = shapes.capsule),
        contentAlignment = contentAlignment,
        content = content
    )
}

/**
 * Reusable circular icon button inside or beside a One UI 9 pill, with uniform press-scale
 * and landscape orientation rotation.
 */
@Composable
fun StrataPillCircleButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    iconSize: Dp = 19.dp,
    tint: Color = StrataTheme.colors.textPrimary,
    backgroundColor: Color = Color.Transparent,
    showBorder: Boolean = false,
    rotationDegrees: Float = 0f,
    enabled: Boolean = true
) {
    val colors = StrataTheme.colors
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(backgroundColor)
            .then(
                if (showBorder) {
                    Modifier.border(0.75.dp, colors.hairlineBorder, CircleShape)
                } else {
                    Modifier
                }
            )
            .strataPressable(enabled = enabled, pressedScale = 0.88f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = if (enabled) tint else colors.textMuted,
            modifier = Modifier
                .size(iconSize)
                .rotate(rotationDegrees)
        )
    }
}

/**
 * Reusable landscape-rotating pill text item (e.g., EV, ISO, S, AF, 2s, Reset) with generous
 * vertical room so rotated text stays unclipped inside 50-52dp pills.
 */
@Composable
fun StrataPillTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    muted: Boolean = false,
    rotationDegrees: Float = 0f,
    fontSize: TextUnit = 12.sp,
    height: Dp = 40.dp,
    minWidth: Dp = 38.dp,
    horizontalPadding: Dp = 8.dp
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val textColor by animateColorAsState(
        targetValue = when {
            muted -> colors.textMuted
            active -> colors.accentPrimary
            else -> colors.textPrimary
        },
        animationSpec = motion.fastTween(),
        label = "pillTextBtnColor"
    )

    Box(
        modifier = modifier
            .height(height)
            .widthIn(min = minWidth)
            .clip(CircleShape)
            .strataPressable(enabled = enabled, pressedScale = 0.88f, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = typography.captionTabular.copy(
                fontSize = fontSize,
                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold
            ),
            color = textColor,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.graphicsLayer { rotationZ = rotationDegrees }
        )
    }
}

/**
 * Reusable segmented option pill with a critically damped (zero-overshoot) gliding active pill
 * indicator. Shared across Top Flash Pill, Top Aspect Ratio Pill, Bottom Timer Pill, and more.
 */
@Composable
fun <T> StrataGlidingSegmentedPill(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    innerPadding: Dp = 4.dp,
    itemHorizontalPadding: Dp = 12.dp,
    activeFillColor: Color = StrataTheme.colors.surfaceActive,
    activeTextColor: Color = StrataTheme.colors.textPrimary,
    inactiveTextColor: Color = StrataTheme.colors.textSecondary,
    rotationDegrees: Float = 0f,
    fontSize: TextUnit = 12.sp
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val density = LocalDensity.current

    val itemBounds = remember(options) { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val targetBounds = itemBounds[selectedIndex]

    val indicatorX by animateFloatAsState(
        targetValue = targetBounds?.first ?: 0f,
        animationSpec = motion.springSnappy(),
        label = "glidingSegX"
    )
    val indicatorW by animateFloatAsState(
        targetValue = targetBounds?.second ?: 0f,
        animationSpec = motion.springSnappy(),
        label = "glidingSegW"
    )

    val itemHeight = (height - innerPadding * 2).coerceAtLeast(24.dp)

    Box(
        modifier = modifier
            .height(height)
            .padding(innerPadding),
        contentAlignment = Alignment.CenterStart
    ) {
        if (indicatorW > 1f) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(indicatorX.roundToInt(), 0) }
                    .width(with(density) { indicatorW.toDp() })
                    .height(itemHeight)
                    .clip(shapes.capsule)
                    .background(activeFillColor)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            options.forEachIndexed { index, (value, label) ->
                val isSelected = value == selected
                val fg by animateColorAsState(
                    targetValue = if (isSelected) activeTextColor else inactiveTextColor,
                    animationSpec = motion.fastTween(),
                    label = "glidingSegFg"
                )
                val fallbackBg = if (isSelected && indicatorW <= 1f) activeFillColor else Color.Transparent

                Box(
                    modifier = Modifier
                        .height(itemHeight)
                        .clip(shapes.capsule)
                        .background(fallbackBg)
                        .onGloballyPositioned { coords ->
                            itemBounds[index] = coords.positionInParent().x to coords.size.width.toFloat()
                        }
                        .strataPressable(pressedScale = 0.92f) { onSelect(value) }
                        .padding(horizontal = itemHorizontalPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = typography.captionTabular.copy(
                            fontSize = fontSize,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = fg,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.graphicsLayer { rotationZ = rotationDegrees }
                    )
                }
            }
        }
    }
}
