package com.agxdarkroom.ui.darkroom

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Centered single-line active parameter readout directly above controls:
 * parameter name in crisp white + tabular value in `accentPrimary`.
 */
@Composable
fun OneUiParameterReadout(
    label: String,
    valueText: String,
    modifier: Modifier = Modifier,
    valueColor: Color = StrataTheme.colors.accentPrimary
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = typography.chipLabelActive.copy(fontSize = 13.5.sp),
            color = colors.textPrimary,
            maxLines = 1
        )
        if (valueText.isNotEmpty()) {
            Text(
                text = valueText,
                style = typography.captionTabular.copy(
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = valueColor,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

/**
 * Canonical One UI 9 circular 52dp parameter dial:
 * - Inactive: `surfaceCapsule` + subtle `hairlineBorder` + white icon/label
 * - Active: solid `surfaceChipFilled` (white) + black icon/label
 * - Modified & inactive: tiny `accentPrimary` indicator dot near bottom edge
 * - Optional custom active fill/border/tint (e.g., `accentDate` for Quartz Date Stamp)
 */
@Composable
fun OneUiCircularDial(
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int? = null,
    textLabel: String? = null,
    modified: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 52.dp,
    iconSize: Dp = 22.dp,
    activeFillColor: Color = StrataTheme.colors.surfaceChipFilled,
    activeContentColor: Color = StrataTheme.colors.onSurfaceChipFilled,
    activeBorderColor: Color? = null,
    inactiveContentColor: Color = StrataTheme.colors.textPrimary
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography

    val bgColor = when {
        !enabled -> colors.surfaceCapsule.copy(alpha = 0.45f)
        active -> activeFillColor
        else -> colors.surfaceCapsule
    }
    val fgColor = when {
        !enabled -> colors.textMuted
        active -> activeContentColor
        else -> inactiveContentColor
    }
    val borderColor = when {
        active && activeBorderColor != null -> activeBorderColor
        active -> Color.Transparent
        else -> colors.hairlineBorder
    }
    val borderWidth = if (active && activeBorderColor != null) 1.25.dp else 0.75.dp

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bgColor)
            .then(
                if (borderColor != Color.Transparent) {
                    Modifier.border(borderWidth, borderColor, CircleShape)
                } else {
                    Modifier
                }
            )
            .strataPressable(enabled = enabled, pressedScale = 0.90f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = fgColor,
                modifier = Modifier.size(iconSize)
            )
        } else if (textLabel != null) {
            Text(
                text = textLabel,
                style = typography.chipLabelActive.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = fgColor,
                maxLines = 1
            )
        }

        if (modified && !active && enabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 5.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(colors.accentPrimary)
            )
        }
    }
}

/**
 * Left-anchored One UI 9 rounded-square (`16.dp` radius) mode toggle button
 * mirroring Samsung's Auto button (used for Pure Analog <-> Assist Digital and Hybrid <-> Full MC).
 */
@Composable
fun OneUiModeSquareButton(
    primaryLabel: String,
    secondaryLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 52.dp,
    height: Dp = 52.dp,
    highlightAccent: Boolean = false
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val shape = RoundedCornerShape(16.dp)
    val borderColor = if (highlightAccent) {
        colors.accentPrimary.copy(alpha = 0.55f)
    } else {
        colors.hairlineBorder
    }

    Column(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(shape)
            .background(colors.surfaceCapsule)
            .border(if (highlightAccent) 1.dp else 0.75.dp, borderColor, shape)
            .strataPressable(pressedScale = 0.92f, onClick = onClick)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = primaryLabel,
            style = typography.captionTabular.copy(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            ),
            color = if (highlightAccent) colors.accentPrimary else colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = secondaryLabel,
            style = typography.caption.copy(
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium
            ),
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Shared borderless One UI 9 horizontal tick-mark ruler directly on pure black (`canvas`):
 * - Bare major/minor tick marks fading gently toward the edges
 * - Subtle reference dot above the default/zero tick
 * - Crisp `accentPrimary` (`#FFD426`) vertical needle at the active value
 * - Smooth horizontal drag with haptic tick detents + double-tap reset to [defaultValue]
 */
@Composable
fun OneUiTickRuler(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    defaultValue: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showDefaultDot: Boolean = true,
    height: Dp = 36.dp,
    tickCount: Int = 31,
    majorEvery: Int = 5
) {
    val colors = StrataTheme.colors
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val doubleTapMaxDistPx = with(density) { 44.dp.toPx() }
    val horizontalPadPx = with(density) { 20.dp.toPx() }

    val safeStep = step.coerceAtLeast(1e-4f)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(safeStep)
    val clampedValue = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val clampedDefault = defaultValue.coerceIn(valueRange.start, valueRange.endInclusive)

    val latestValue by rememberUpdatedState(clampedValue)
    val latestRange by rememberUpdatedState(valueRange)
    val latestStep by rememberUpdatedState(safeStep)
    val latestDefault by rememberUpdatedState(clampedDefault)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestEnabled by rememberUpdatedState(enabled)

    var lastTapTimeMs by remember { mutableLongStateOf(0L) }
    var lastTapX by remember { mutableLongStateOf(0L) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .pointerInput(horizontalPadPx) {
                val slop = viewConfiguration.touchSlop * 0.4f
                val doubleTapTimeout = viewConfiguration.doubleTapTimeoutMillis
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestEnabled) return@awaitEachGesture
                    val pointerId = down.id
                    var totalDx = 0f
                    var isDragging = false
                    var dragAcc = latestValue
                    var lastSnappedTick = ((dragAcc - latestRange.start) / latestStep).roundToInt()

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            if (!isDragging) {
                                val nowMs = System.currentTimeMillis()
                                val tapX = change.position.x.toLong()
                                if (nowMs - lastTapTimeMs <= doubleTapTimeout &&
                                    abs(tapX - lastTapX) <= doubleTapMaxDistPx
                                ) {
                                    lastTapTimeMs = 0L
                                    if (abs(latestValue - latestDefault) > latestStep * 0.1f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestOnChange(latestDefault)
                                    }
                                } else {
                                    lastTapTimeMs = nowMs
                                    lastTapX = tapX
                                }
                            }
                            break
                        }

                        val delta = change.positionChange()
                        val trackW = (size.width - horizontalPadPx * 2f).coerceAtLeast(1f)
                        val curSpan = (latestRange.endInclusive - latestRange.start).coerceAtLeast(latestStep)

                        if (!isDragging) {
                            totalDx += delta.x
                            if (abs(totalDx) >= slop) {
                                isDragging = true
                                dragAcc = latestValue
                                lastSnappedTick = ((dragAcc - latestRange.start) / latestStep).roundToInt()
                                val deltaVal = (totalDx / trackW) * curSpan
                                dragAcc = (dragAcc + deltaVal).coerceIn(latestRange.start, latestRange.endInclusive)
                                val nextTick = ((dragAcc - latestRange.start) / latestStep).roundToInt()
                                val snapped = (latestRange.start + nextTick * latestStep)
                                    .coerceIn(latestRange.start, latestRange.endInclusive)
                                if (nextTick != lastSnappedTick) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    lastSnappedTick = nextTick
                                }
                                latestOnChange(snapped)
                                change.consume()
                            }
                        } else if (abs(delta.x) > 0.01f) {
                            change.consume()
                            val defaultTick = ((latestDefault - latestRange.start) / latestStep).roundToInt()
                            val deltaVal = (delta.x / trackW) * curSpan
                            dragAcc = (dragAcc + deltaVal).coerceIn(latestRange.start, latestRange.endInclusive)

                            val nextTick = ((dragAcc - latestRange.start) / latestStep).roundToInt()
                            val snapped = (latestRange.start + nextTick * latestStep)
                                .coerceIn(latestRange.start, latestRange.endInclusive)

                            if (nextTick != lastSnappedTick) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (nextTick == defaultTick) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastSnappedTick = nextTick
                                latestOnChange(snapped)
                            }
                        }
                    }
                }
            }
    ) {
        val leftX = horizontalPadPx
        val rightX = (size.width - horizontalPadPx).coerceAtLeast(leftX + 1f)
        val trackW = rightX - leftX
        val centerY = size.height * 0.56f

        val minorHalfH = 4.dp.toPx()
        val majorHalfH = 7.dp.toPx()
        val needleHalfH = 11.dp.toPx()
        val minorStroke = 1.15.dp.toPx()
        val majorStroke = 1.4.dp.toPx()
        val needleStroke = 2.6.dp.toPx()

        val safeTicks = tickCount.coerceAtLeast(11)
        val centerIdx = safeTicks / 2
        val disabledMul = if (enabled) 1f else 0.35f

        for (i in 0 until safeTicks) {
            val frac = i.toFloat() / (safeTicks - 1).toFloat()
            val x = leftX + frac * trackW
            val isMajor = ((i - centerIdx) % majorEvery) == 0
            val edgeDist = abs(frac - 0.5f) * 2f
            val fade = (1f - edgeDist * edgeDist * 0.45f).coerceIn(0.35f, 1f) * disabledMul

            val halfH = if (isMajor) majorHalfH else minorHalfH
            val strokeW = if (isMajor) majorStroke else minorStroke
            val tickCol = if (isMajor) {
                colors.tickMajor.copy(alpha = colors.tickMajor.alpha * fade)
            } else {
                colors.tickMinor.copy(alpha = colors.tickMinor.alpha * fade)
            }

            drawLine(
                color = tickCol,
                start = Offset(x, centerY - halfH),
                end = Offset(x, centerY + halfH),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }

        // Reference zero/default dot above default tick position
        if (showDefaultDot) {
            val defFrac = ((clampedDefault - valueRange.start) / span).coerceIn(0f, 1f)
            val defX = leftX + defFrac * trackW
            drawCircle(
                color = colors.textSecondary.copy(alpha = 0.85f * disabledMul),
                radius = 2.dp.toPx(),
                center = Offset(defX, centerY - majorHalfH - 4.5.dp.toPx())
            )
        }

        // Active accentPrimary needle
        val valFrac = ((clampedValue - valueRange.start) / span).coerceIn(0f, 1f)
        val needleX = leftX + valFrac * trackW
        drawLine(
            color = colors.accentPrimary.copy(alpha = 0.28f * disabledMul),
            start = Offset(needleX, centerY - needleHalfH),
            end = Offset(needleX, centerY + needleHalfH),
            strokeWidth = needleStroke * 2.2f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = colors.accentPrimary.copy(alpha = disabledMul),
            start = Offset(needleX, centerY - needleHalfH),
            end = Offset(needleX, centerY + needleHalfH),
            strokeWidth = needleStroke,
            cap = StrokeCap.Round
        )
    }
}
