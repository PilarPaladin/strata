package com.agxdarkroom.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Compact One UI 9 tactile horizontal tick-mark ruler with an accentPrimary center needle thumb,
 * haptic tick crossings, and double-tap reset to [defaultValue].
 * Zero hardcoded colors — fully backed by [StrataTheme.colors].
 */
@Composable
fun StrataTactileRuler(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    defaultValue: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 32.dp,
    minorPitch: Dp = 10.dp,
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

    var lastTapTimeMs by remember { mutableLongStateOf(0L) }
    var lastTapX by remember { mutableLongStateOf(0L) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .pointerInput(pitchPx) {
                val slop = viewConfiguration.touchSlop * 0.45f
                val doubleTapTimeout = viewConfiguration.doubleTapTimeoutMillis
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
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
                                val stepDelta = -(totalDx / pitchPx) * latestStep
                                dragAcc = (dragAcc + stepDelta).coerceIn(latestRange.start, latestRange.endInclusive)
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
                            val deltaValue = -(delta.x / pitchPx) * latestStep
                            dragAcc = (dragAcc + deltaValue).coerceIn(latestRange.start, latestRange.endInclusive)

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
        val centerY = size.height * 0.5f

        val minorHalfH = 4.5.dp.toPx()
        val majorHalfH = 7.5.dp.toPx()
        val thumbHalfH = 10.dp.toPx()

        val minorStroke = 1.25.dp.toPx()
        val majorStroke = 1.5.dp.toPx()
        val thumbStroke = 2.4.dp.toPx()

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
            val edgeFade = (1f - distNorm * distNorm * 0.85f).coerceIn(0.12f, 1f)
            val isMajor = ((tick - defaultTick) % majorEvery) == 0

            val halfH = if (isMajor) majorHalfH else minorHalfH
            val strokeW = if (isMajor) majorStroke else minorStroke
            val tickColor = if (isMajor) {
                colors.tickMajor.copy(alpha = colors.tickMajor.alpha * edgeFade)
            } else {
                colors.tickMinor.copy(alpha = colors.tickMinor.alpha * edgeFade)
            }

            drawLine(
                color = tickColor,
                start = Offset(x, centerY - halfH),
                end = Offset(x, centerY + halfH),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }

        // Fixed center accentPrimary indicator thumb
        drawLine(
            color = colors.accentPrimary,
            start = Offset(centerX, centerY - thumbHalfH),
            end = Offset(centerX, centerY + thumbHalfH),
            strokeWidth = thumbStroke,
            cap = StrokeCap.Round
        )
    }
}
