package com.agxdarkroom.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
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
 * Pure same-Y-axis horizontal pill expansion/retraction transition (ZERO vertical/diagonal drift):
 * - Expands/retracts purely along X from [expandFrom] (`Start`, `CenterHorizontally`, or `End`)
 *   combined with crisp One UI opacity so every pill stays locked on its exact Y-axis.
 */
fun StrataMotion.sameYHorizontalPillTransition(
    expandFrom: Alignment.Horizontal = Alignment.CenterHorizontally
): ContentTransform =
    (fadeIn(mediumTween()) + expandHorizontally(expandFrom = expandFrom, animationSpec = morphTween())) togetherWith
        (fadeOut(exitTween()) + shrinkHorizontally(shrinkTowards = expandFrom, animationSpec = exitTween()))

/**
 * Alignment-aware same-Y-axis pill transition convenience helper:
 * maps `pivotFractionX` (<0.46 Start, >0.54 End, else CenterHorizontally) strictly along X with zero Y drift.
 */
fun StrataMotion.originPillTransition(pivotFractionX: Float = 0.5f): ContentTransform {
    val expandFrom = when {
        pivotFractionX < 0.46f -> Alignment.Start
        pivotFractionX > 0.54f -> Alignment.End
        else -> Alignment.CenterHorizontally
    }
    return sameYHorizontalPillTransition(expandFrom = expandFrom)
}

/**
 * Shared One UI 9 in-place fade transition (zero horizontal/vertical drift).
 */
fun StrataMotion.unifiedPillTransition(): ContentTransform =
    fadeIn(mediumTween()) togetherWith fadeOut(exitTween())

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
