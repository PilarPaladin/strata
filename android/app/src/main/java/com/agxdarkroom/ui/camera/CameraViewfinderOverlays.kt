package com.agxdarkroom.ui.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.components.StrataFrostedSurface
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Live smoothed gravity roll angle in degrees for the center horizon leveler.
 * Automatically pauses sensor registration when [enabled] is false.
 */
@Composable
fun rememberHorizonRollDegrees(enabled: Boolean): State<Float> {
    val context = LocalContext.current
    val rollState = remember { mutableFloatStateOf(0f) }

    DisposableEffect(context, enabled) {
        if (!enabled) {
            onDispose {}
        } else {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (sm == null || sensor == null) {
                onDispose {}
            } else {
                var smoothed = 0f
                var initialized = false
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        val ax = event.values[0]
                        val ay = event.values[1]
                        val az = event.values[2]
                        val planarMag = sqrt(ax * ax + ay * ay)
                        if (planarMag < 2.2f && abs(az) > 8.5f) return

                        val rawDeg = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
                        val nearestCardinal = (rawDeg / 90f).roundToInt() * 90f
                        val tiltFromHorizon = (rawDeg - nearestCardinal).coerceIn(-45f, 45f)

                        smoothed = if (!initialized) {
                            initialized = true
                            tiltFromHorizon
                        } else {
                            smoothed + (tiltFromHorizon - smoothed) * 0.18f
                        }
                        rollState.floatValue = smoothed
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
                onDispose { sm.unregisterListener(listener) }
            }
        }
    }

    return rollState
}

/**
 * Pure photography guides bounded to the viewfinder preview frame:
 * - Rule-of-thirds grid
 * - On-preview optical Quartz Date LED imprint at true upright bottom-right corner
 * - Center horizon leveler
 * - Live Timer countdown digit
 * - Tap-to-focus ring & shutter flash pulse
 * Zero UI control modals or floating toolbars are ever anchored on the preview.
 */
@Composable
fun ViewfinderGuidesOverlay(
    hasCameraPermission: Boolean,
    gridOverlayOn: Boolean,
    showHorizonLeveler: Boolean,
    dateStampOn: Boolean,
    dateStampText: String,
    deviceOrientationDegrees: Int,
    iconRotation: Float,
    timerCountdownRemaining: Int,
    focusReticle: Offset?,
    shutterFlash: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val haptic = LocalHapticFeedback.current
    // Scoped locally inside ViewfinderGuidesOverlay so 16-60Hz gravity events never recompose CameraViewfinderScreen (P1 #24)
    val horizonTiltDegrees by rememberHorizonRollDegrees(enabled = showHorizonLeveler)

    val isLevel = abs(horizonTiltDegrees) <= 1.6f
    var wasLevel by remember { mutableStateOf(false) }
    LaunchedEffect(isLevel, showHorizonLeveler) {
        if (showHorizonLeveler && isLevel && !wasLevel) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        wasLevel = isLevel
    }

    val animatedTilt by animateFloatAsState(
        targetValue = if (isLevel) 0f else horizonTiltDegrees,
        animationSpec = motion.springSnappy(),
        label = "horizonSmoothTilt"
    )

    Box(modifier = modifier.fillMaxSize()) {
        // Rule-of-thirds grid lines
        AnimatedVisibility(
            visible = hasCameraPermission && gridOverlayOn,
            enter = fadeIn(motion.mediumTween()),
            exit = fadeOut(motion.exitTween())
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeW = 0.75.dp.toPx()
                val w = size.width
                val h = size.height
                drawLine(colors.gridLine, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeW)
                drawLine(colors.gridLine, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), strokeW)
                drawLine(colors.gridLine, Offset(0f, h / 3f), Offset(w, h / 3f), strokeW)
                drawLine(colors.gridLine, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), strokeW)
            }
        }

        // Physical Quartz Date LED imprint at true upright bottom-right corner across all 4 rotations
        val normOrient = ((deviceOrientationDegrees % 360) + 360) % 360
        val dateAlignment = when (normOrient) {
            90 -> Alignment.TopEnd
            180 -> Alignment.TopStart
            270 -> Alignment.BottomStart
            else -> Alignment.BottomEnd
        }
        val dateRotDeg = when (normOrient) {
            90 -> -90f
            180 -> 180f
            270 -> 90f
            else -> 0f
        }
        val swapDateBounds = normOrient == 90 || normOrient == 270

        AnimatedVisibility(
            visible = hasCameraPermission && dateStampOn,
            enter = fadeIn(motion.mediumTween()),
            exit = fadeOut(motion.exitTween()),
            modifier = Modifier
                .align(dateAlignment)
                .padding(18.dp)
        ) {
            Text(
                text = dateStampText,
                style = StrataTheme.typography.topBarDate.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    letterSpacing = 1.2.sp,
                    shadow = Shadow(
                        color = colors.accentDate.copy(alpha = 0.80f),
                        offset = Offset.Zero,
                        blurRadius = 10f
                    )
                ),
                color = colors.accentDate,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        if (swapDateBounds) {
                            layout(placeable.height, placeable.width) {
                                placeable.placeWithLayer(
                                    x = (placeable.height - placeable.width) / 2,
                                    y = (placeable.width - placeable.height) / 2
                                ) {
                                    rotationZ = dateRotDeg
                                }
                            }
                        } else {
                            layout(placeable.width, placeable.height) {
                                placeable.placeWithLayer(0, 0) {
                                    rotationZ = dateRotDeg
                                }
                            }
                        }
                    }
            )
        }

        // Center circular horizon leveler
        AnimatedVisibility(
            visible = hasCameraPermission && showHorizonLeveler && timerCountdownRemaining <= 0,
            enter = fadeIn(motion.mediumTween()) + scaleIn(initialScale = 0.94f, animationSpec = motion.mediumTween()),
            exit = fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.94f, animationSpec = motion.exitTween()),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val tickColor by animateColorAsState(
                targetValue = if (isLevel) colors.accentPrimary else colors.levelerCrosshair,
                animationSpec = motion.fastTween(),
                label = "horizonTickColor"
            )

            Canvas(modifier = Modifier.size(96.dp)) {
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val ringRadius = 33.dp.toPx()
                val crossHalf = 6.dp.toPx()
                val tickInner = ringRadius - 6.dp.toPx()
                val tickOuter = ringRadius + 10.dp.toPx()

                drawCircle(
                    color = colors.levelerRing,
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )

                drawLine(
                    color = colors.levelerCrosshair,
                    start = Offset(center.x - crossHalf, center.y),
                    end = Offset(center.x + crossHalf, center.y),
                    strokeWidth = 1.25.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = colors.levelerCrosshair,
                    start = Offset(center.x, center.y - crossHalf),
                    end = Offset(center.x, center.y + crossHalf),
                    strokeWidth = 1.25.dp.toPx(),
                    cap = StrokeCap.Round
                )

                rotate(degrees = -animatedTilt, pivot = center) {
                    drawLine(
                        color = tickColor,
                        start = Offset(center.x - tickOuter, center.y),
                        end = Offset(center.x - tickInner, center.y),
                        strokeWidth = 1.6.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = tickColor,
                        start = Offset(center.x + tickInner, center.y),
                        end = Offset(center.x + tickOuter, center.y),
                        strokeWidth = 1.6.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }

        // Live Shutter Timer Countdown numeral centered on the preview
        AnimatedVisibility(
            visible = timerCountdownRemaining > 0,
            enter = fadeIn(motion.fastTween()),
            exit = fadeOut(motion.exitTween()),
            modifier = Modifier.align(Alignment.Center)
        ) {
            AnimatedContent(
                targetState = timerCountdownRemaining,
                transitionSpec = {
                    (fadeIn(motion.fastTween()) + scaleIn(initialScale = 1.32f, animationSpec = motion.springTactile())) togetherWith
                        (fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.84f, animationSpec = motion.exitTween()))
                },
                label = "timerCountdownDigit"
            ) { sec ->
                if (sec > 0) {
                    Text(
                        text = sec.toString(),
                        style = StrataTheme.typography.sheetTitle.copy(
                            fontSize = 84.sp,
                            fontWeight = FontWeight.Light,
                            fontFeatureSettings = "tnum",
                            shadow = Shadow(
                                color = colors.canvas.copy(alpha = 0.65f),
                                offset = Offset(0f, 4f),
                                blurRadius = 18f
                            )
                        ),
                        color = colors.textPrimary,
                        modifier = Modifier.graphicsLayer { rotationZ = iconRotation }
                    )
                }
            }
        }

        // Tap-to-focus accentPrimary ring
        AnimatedVisibility(
            visible = focusReticle != null,
            enter = fadeIn(motion.fadeTween()) +
                scaleIn(initialScale = 1.28f, animationSpec = motion.springTactile()),
            exit = fadeOut(motion.exitTween()) +
                scaleOut(targetScale = 0.92f, animationSpec = motion.exitTween()),
            modifier = Modifier.align(Alignment.TopStart)
        ) {
            if (focusReticle != null) {
                val halfPx = with(LocalDensity.current) { 30.dp.toPx() }
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                (focusReticle.x - halfPx).roundToInt(),
                                (focusReticle.y - halfPx).roundToInt()
                            )
                        }
                        .size(60.dp)
                        .border(1.75.dp, colors.accentPrimary, CircleShape)
                )
            }
        }

        // Clean shutter dim pulse
        AnimatedVisibility(
            visible = shutterFlash,
            enter = fadeIn(motion.fadeTween()),
            exit = fadeOut(motion.fadeTween())
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.scrimShutterFlash)
            )
        }
    }
}

/**
 * Brief transient capture confirmation toast.
 */
@Composable
fun CaptureFeedbackPill(
    message: String?,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(motion.fastTween()) + scaleIn(initialScale = 0.95f, animationSpec = motion.fastTween()),
        exit = fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.95f, animationSpec = motion.exitTween()),
        modifier = modifier
    ) {
        message?.let { text ->
            StrataFrostedSurface(
                shape = shapes.capsule,
                backgroundColor = colors.scrimFrosted
            ) {
                Text(
                    text = text,
                    style = typography.captionTabular,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
    }
}
