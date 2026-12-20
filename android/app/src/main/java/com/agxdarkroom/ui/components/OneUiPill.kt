package com.agxdarkroom.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Samsung One UI pill chip (CircleShape, #242428 inactive -> #FFFFFF or #387AFF active).
 */
@Composable
fun OneUiPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int? = null,
    useBlueAccent: Boolean = false,
    enabled: Boolean = true,
    height: Dp = 34.dp,
    horizontalPadding: Dp = 12.dp
) {
    val activeBg = if (useBlueAccent) OneUiTokens.SamsungBlue else OneUiTokens.ChipActiveFill
    val activeFg = if (useBlueAccent) OneUiTokens.TextPrimary else OneUiTokens.ChipActiveText

    val bg by animateColorAsState(
        targetValue = if (selected) activeBg else OneUiTokens.ChipInactive,
        animationSpec = tween(160),
        label = "oneUiPillBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) activeFg else OneUiTokens.TextPrimary,
        animationSpec = tween(160),
        label = "oneUiPillFg"
    )

    Row(
        modifier = modifier
            .height(height)
            .clip(OneUiTokens.PillShape)
            .background(bg)
            .border(
                width = if (selected) 0.dp else 1.dp,
                color = if (selected) Color.Transparent else OneUiTokens.Hairline,
                shape = OneUiTokens.PillShape
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = label,
            style = OneUiTokens.PillStyle.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Compact One UI segmented pill toggle inside a #242428 capsule track with a smooth spring-sliding
 * active capsule indicator.
 */
@Composable
fun <T> OneUiSegmentedPill(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    useBlueAccent: Boolean = false,
    height: Dp = 34.dp
) {
    val density = LocalDensity.current
    val activeBg = if (useBlueAccent) OneUiTokens.SamsungBlue else OneUiTokens.ChipActiveFill
    val activeFg = if (useBlueAccent) OneUiTokens.TextPrimary else OneUiTokens.ChipActiveText

    val itemBounds = remember(options) { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val targetBounds = itemBounds[selectedIndex]

    val indicatorX by animateFloatAsState(
        targetValue = targetBounds?.first ?: 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "segIndicatorX"
    )
    val indicatorW by animateFloatAsState(
        targetValue = targetBounds?.second ?: 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "segIndicatorW"
    )

    Box(
        modifier = modifier
            .height(height)
            .clip(OneUiTokens.PillShape)
            .background(OneUiTokens.ChipInactive)
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (indicatorW > 1f) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(indicatorX.roundToInt(), 0) }
                    .width(with(density) { indicatorW.toDp() })
                    .height(height - 6.dp)
                    .clip(OneUiTokens.PillShape)
                    .background(activeBg)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            options.forEachIndexed { index, (value, label) ->
                val isSelected = value == selected
                val fg by animateColorAsState(
                    targetValue = if (isSelected) activeFg else OneUiTokens.TextSecondary,
                    animationSpec = tween(160),
                    label = "segFg"
                )
                val fallbackBg = if (isSelected && indicatorW <= 1f) activeBg else Color.Transparent
                Box(
                    modifier = Modifier
                        .height(height - 6.dp)
                        .clip(OneUiTokens.PillShape)
                        .background(fallbackBg)
                        .onGloballyPositioned { coords ->
                            itemBounds[index] = coords.positionInParent().x to coords.size.width.toFloat()
                        }
                        .clickable { onSelect(value) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = OneUiTokens.PillStyle.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = fg,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Touch-friendly (48dp min) One UI icon button with optional smooth orientation counter-rotation.
 */
@Composable
fun OneUiIconButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    activeTint: Color = OneUiTokens.SamsungBlue,
    inactiveTint: Color = OneUiTokens.TextPrimary,
    containerColor: Color = Color.Transparent,
    rotationDegrees: Float = 0f,
    iconSize: Dp = OneUiTokens.IconSize,
    enabled: Boolean = true
) {
    val tint by animateColorAsState(
        targetValue = if (active) activeTint else inactiveTint,
        animationSpec = tween(150),
        label = "iconTint"
    )
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = OneUiTokens.TouchTargetMin, minHeight = OneUiTokens.TouchTargetMin)
            .clip(OneUiTokens.PillShape)
            .background(containerColor)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = if (enabled) tint else OneUiTokens.TickMuted,
            modifier = Modifier
                .size(iconSize)
                .rotate(rotationDegrees)
        )
    }
}
