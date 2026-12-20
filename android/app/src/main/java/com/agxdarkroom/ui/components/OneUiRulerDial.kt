package com.agxdarkroom.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Authentic Samsung Gallery Photo Editor horizontal tick-mark scrub ruler dial:
 * - Total height: 56dp (20dp live tabular readout + 36dp tick-mark scrub track)
 * - Minor tick pitch: 8dp (1.5x10dp, #63636E); Major tick every 5 ticks (40dp, 1.75x18dp, #A1A1AA)
 * - Fixed center needle: 2x24dp (#387AFF when modified, #FFFFFF at default detent)
 * - Single unified awaitEachGesture handler: touchSlop-gated horizontal scrub + non-competing
 *   double-tap reset + HapticFeedbackType.TextHandleMove on tick crossings and zero detent.
 */
@Composable
fun OneUiRulerDial(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    defaultValue: Float = 0f,
    accentColor: Color = OneUiTokens.SamsungBlue,
    valueFormatter: (Float) -> String = { "%.1f".format(it) },
    helperText: String? = null
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val pitchPx = with(density) { OneUiTokens.RulerMinorPitch.toPx() }
    val doubleTapMaxDistPx = with(density) { 44.dp.toPx() }

    val safeStep = step.coerceAtLeast(1e-4f)
    val clampedValue = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val clampedDefault = defaultValue.coerceIn(valueRange.start, valueRange.endInclusive)
    val isAtDefault = abs(clampedValue - clampedDefault) < safeStep * 0.35f

    val latestValue by rememberUpdatedState(clampedValue)
    val latestRange by rememberUpdatedState(valueRange)
    val latestStep by rememberUpdatedState(safeStep)
    val latestDefault by rememberUpdatedState(clampedDefault)
    val latestOnChange by rememberUpdatedState(onValueChange)

    var lastTapTimeMs by remember { mutableLongStateOf(0L) }
    var lastTapX by remember { mutableLongStateOf(0L) }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 20dp live tabular readout header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.RulerReadoutHeight)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = OneUiTokens.BarLabelStyle,
                color = OneUiTokens.TextSecondary
            )
            Text(
                text = valueFormatter(clampedValue),
                style = OneUiTokens.ReadoutStyle,
                color = if (isAtDefault) OneUiTokens.TextPrimary else accentColor
            )
        }

        // 36dp tick-mark scrub track (single unified gesture recognizer — zero competing pointerInput blocks)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.RulerTrackHeight)
                .pointerInput(pitchPx) {
                    val slop = viewConfiguration.touchSlop * 0.55f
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
                                    // Clean tap without drag -> check for double-tap reset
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
                                    // Apply initial accumulated displacement smoothly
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
            val baseY = size.height - 4.dp.toPx()

            val minorStroke = 1.5.dp.toPx()
            val majorStroke = 1.75.dp.toPx()
            val needleStroke = 2.dp.toPx()

            val minorHeight = 10.dp.toPx()
            val majorHeight = 18.dp.toPx()
            val needleHeight = 24.dp.toPx()

            val currentTickF = (clampedValue - valueRange.start) / safeStep
            val maxTick = ((valueRange.endInclusive - valueRange.start) / safeStep).roundToInt().coerceAtLeast(1)
            val defaultTick = ((clampedDefault - valueRange.start) / safeStep).roundToInt()

            val halfVisibleTicks = ceil(centerX / pitchPx).toInt() + 2
            val firstTick = (floor(currentTickF).toInt() - halfVisibleTicks).coerceAtLeast(0)
            val lastTick = (ceil(currentTickF).toInt() + halfVisibleTicks).coerceAtMost(maxTick)

            for (tick in firstTick..lastTick) {
                val x = centerX + (tick - currentTickF) * pitchPx
                if (x < 0f || x > size.width) continue

                val edgeFade = (1f - (abs(x - centerX) / (centerX.coerceAtLeast(1f)))).coerceIn(0.15f, 1f)
                val isMajor = ((tick - defaultTick) % OneUiTokens.RulerMajorEvery) == 0
                val isDefaultTick = tick == defaultTick

                val tickH = if (isMajor) majorHeight else minorHeight
                val tickW = if (isMajor) majorStroke else minorStroke
                val tickColor = when {
                    isDefaultTick -> OneUiTokens.TextPrimary.copy(alpha = 0.9f * edgeFade)
                    isMajor -> OneUiTokens.TextSecondary.copy(alpha = edgeFade)
                    else -> OneUiTokens.TickMuted.copy(alpha = edgeFade)
                }

                drawLine(
                    color = tickColor,
                    start = Offset(x, baseY),
                    end = Offset(x, baseY - tickH),
                    strokeWidth = tickW,
                    cap = StrokeCap.Round
                )

                if (isDefaultTick) {
                    drawCircle(
                        color = OneUiTokens.TextPrimary.copy(alpha = 0.85f * edgeFade),
                        radius = 2.dp.toPx(),
                        center = Offset(x, baseY - majorHeight - 5.dp.toPx())
                    )
                }
            }

            // Fixed center needle (2x24dp)
            drawLine(
                color = if (isAtDefault) OneUiTokens.TextPrimary else accentColor,
                start = Offset(centerX, baseY + 1.dp.toPx()),
                end = Offset(centerX, baseY - needleHeight),
                strokeWidth = needleStroke,
                cap = StrokeCap.Round
            )
        }

        if (!helperText.isNullOrBlank()) {
            Text(
                text = helperText,
                style = OneUiTokens.BarLabelStyle,
                color = OneUiTokens.TextSecondary,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}
