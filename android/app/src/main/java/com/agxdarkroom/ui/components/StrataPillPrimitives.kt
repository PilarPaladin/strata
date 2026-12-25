package com.agxdarkroom.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.ContentTransform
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.theme.StrataMotion
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Resolves the safe bottom system clearance across Samsung One UI gesture navigation,
 * hidden gesture hint, and 3-button navigation — taking the maximum of `navigationBars`,
 * `mandatorySystemGestures`, and [StrataTheme.spacing.minNavBarFloor].
 */
@Composable
fun strataSafeBottomInsetDp(): Dp {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val gestureBottom = WindowInsets.mandatorySystemGestures.asPaddingValues().calculateBottomPadding()
    return maxOf(navBottom, gestureBottom, StrataTheme.spacing.minNavBarFloor)
}

/**
 * Shared edge-to-edge bottom clearance modifier applying the guaranteed system gesture/nav bar
 * inset PLUS explicit visual breathing room ([extraBottom]).
 */
fun Modifier.strataSafeBottomPadding(extraBottom: Dp): Modifier = composed {
    val safeBottom = strataSafeBottomInsetDp()
    this.padding(bottom = safeBottom + extraBottom)
}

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
 * Reusable landscape-rotating pill text item (e.g., EV, ISO, S, AF, 2s, Reset) with crisp
 * immediate active state rendering (zero independent fade/slide animation on mount).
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
    val typography = StrataTheme.typography

    val textColor = when {
        muted -> colors.textMuted
        active -> colors.accentPrimary
        else -> colors.textPrimary
    }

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
 * Clean, cohesive One UI 9 segmented option pill with direct static active highlight rendering:
 * renders the active selection fill immediately in place with ZERO independent entrance slide
 * or fade animations, so parent pill expansions move as one single cohesive unit.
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
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val itemHeight = (height - innerPadding * 2).coerceAtLeast(24.dp)

    Row(
        modifier = modifier
            .height(height)
            .padding(innerPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                modifier = Modifier
                    .height(itemHeight)
                    .clip(shapes.capsule)
                    .background(if (isSelected) activeFillColor else Color.Transparent)
                    .strataPressable(pressedScale = 0.94f) { onSelect(value) }
                    .padding(horizontal = itemHorizontalPadding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = typography.captionTabular.copy(
                        fontSize = fontSize,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = if (isSelected) activeTextColor else inactiveTextColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer { rotationZ = rotationDegrees }
                )
            }
        }
    }
}
