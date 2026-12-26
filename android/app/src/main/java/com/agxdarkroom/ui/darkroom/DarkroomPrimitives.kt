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
import kotlin.math.ceil
import kotlin.math.floor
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
 * Shared borderless One UI 9 mechanical horizontal tick-mark ruler directly on pure black (`canvas`),
 * matching the Viewfinder's tactile ruler interaction:
 * - Crisp `accentPrimary` (`#FFD426`) vertical needle stays FIXED in the dead center of the track
 * - Dragging left/right scrolls the tick-mark bar smoothly underneath the fixed center needle
 * - Subtle reference dot travels with the `defaultValue` tick on the ruler
 * - Haptic tick detents on step crossings + double-tap anywhere to reset to [defaultValue]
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
    minorPitch: Dp = 11.dp,
    majorEvery: Int = 5
) {
    val colors = StrataTheme.colors
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val pitchPx = with(density) { minorPitch.toPx() }
    val doubleTapMaxDistPx = with(density) { 44.dp.toPx() }

    val safeStep = step.coerceAtLeast(1e-4f)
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
            .pointerInput(pitchPx) {
                val slop = viewConfiguration.touchSlop * 0.42f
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
                        if (!isDragging) {
                            totalDx += delta.x
                            if (abs(totalDx) >= slop) {
                                isDragging = true
                                dragAcc = latestValue
                                lastSnappedTick = ((dragAcc - latestRange.start) / latestStep).roundToInt()
                                // Scrolling ticks leftward increases value (natural mechanical dial)
                                val deltaVal = -(totalDx / pitchPx) * latestStep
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
                            val deltaVal = -(delta.x / pitchPx) * latestStep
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
        val centerX = size.width * 0.5f
        val centerY = size.height * 0.58f

        val minorHalfH = 4.2.dp.toPx()
        val majorHalfH = 7.2.dp.toPx()
        val needleHalfH = 11.dp.toPx()
        val minorStroke = 1.2.dp.toPx()
        val majorStroke = 1.5.dp.toPx()
        val needleStroke = 2.6.dp.toPx()
        val disabledMul = if (enabled) 1f else 0.35f

        val currentTickF = (clampedValue - valueRange.start) / safeStep
        val maxTick = ((valueRange.endInclusive - valueRange.start) / safeStep).roundToInt().coerceAtLeast(1)
        val defaultTick = ((clampedDefault - valueRange.start) / safeStep).roundToInt()

        val halfVisibleTicks = ceil(centerX / pitchPx).toInt() + 2
        val firstTick = (floor(currentTickF).toInt() - halfVisibleTicks).coerceAtLeast(0)
        val lastTick = (ceil(currentTickF).toInt() + halfVisibleTicks).coerceAtMost(maxTick)

        for (tick in firstTick..lastTick) {
            val x = centerX + (tick - currentTickF) * pitchPx
            if (x < 0f || x > size.width) continue

            val distNorm = (abs(x - centerX) / centerX.coerceAtLeast(1f)).coerceIn(0f, 1f)
            val edgeFade = (1f - distNorm * distNorm * 0.85f).coerceIn(0.12f, 1f) * disabledMul
            val isMajor = ((tick - defaultTick) % majorEvery) == 0

            val halfH = if (isMajor) majorHalfH else minorHalfH
            val strokeW = if (isMajor) majorStroke else minorStroke
            val tickCol = if (isMajor) {
                colors.tickMajor.copy(alpha = colors.tickMajor.alpha * edgeFade)
            } else {
                colors.tickMinor.copy(alpha = colors.tickMinor.alpha * edgeFade)
            }

            drawLine(
                color = tickCol,
                start = Offset(x, centerY - halfH),
                end = Offset(x, centerY + halfH),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )

            // Reference zero/default dot travels with the default tick
            if (showDefaultDot && tick == defaultTick) {
                drawCircle(
                    color = colors.textSecondary.copy(alpha = 0.9f * edgeFade),
                    radius = 2.dp.toPx(),
                    center = Offset(x, centerY - majorHalfH - 4.5.dp.toPx())
                )
            }
        }

        // Fixed dead-center accentPrimary indicator needle
        drawLine(
            color = colors.accentPrimary.copy(alpha = 0.26f * disabledMul),
            start = Offset(centerX, centerY - needleHalfH),
            end = Offset(centerX, centerY + needleHalfH),
            strokeWidth = needleStroke * 2.2f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = colors.accentPrimary.copy(alpha = disabledMul),
            start = Offset(centerX, centerY - needleHalfH),
            end = Offset(centerX, centerY + needleHalfH),
            strokeWidth = needleStroke,
            cap = StrokeCap.Round
        )
    }
}
