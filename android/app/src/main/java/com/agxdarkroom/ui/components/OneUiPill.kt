package com.agxdarkroom.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
        animationSpec = tween(140),
        label = "oneUiPillBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) activeFg else OneUiTokens.TextPrimary,
        animationSpec = tween(140),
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
 * Compact One UI segmented pill toggle inside a #242428 capsule track.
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
    val activeBg = if (useBlueAccent) OneUiTokens.SamsungBlue else OneUiTokens.ChipActiveFill
    val activeFg = if (useBlueAccent) OneUiTokens.TextPrimary else OneUiTokens.ChipActiveText

    Row(
        modifier = modifier
            .height(height)
            .clip(OneUiTokens.PillShape)
            .background(OneUiTokens.ChipInactive)
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val bg by animateColorAsState(
                targetValue = if (isSelected) activeBg else Color.Transparent,
                animationSpec = tween(140),
                label = "segBg"
            )
            val fg by animateColorAsState(
                targetValue = if (isSelected) activeFg else OneUiTokens.TextSecondary,
                animationSpec = tween(140),
                label = "segFg"
            )
            Box(
                modifier = Modifier
                    .height(height - 6.dp)
                    .clip(OneUiTokens.PillShape)
                    .background(bg)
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
        animationSpec = tween(140),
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
