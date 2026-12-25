package com.agxdarkroom.ui.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.StrataFrostedSurface
import com.agxdarkroom.ui.components.StrataTactileRuler
import com.agxdarkroom.ui.components.strataPressable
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
 * Rule-of-thirds grid, center horizon leveler, on-preview optical Quartz Date imprint,
 * live Timer countdown, tap-to-focus ring, and shutter flash bounded to the viewfinder frame.
 */
@Composable
fun ViewfinderGuidesOverlay(
    hasCameraPermission: Boolean,
    gridOverlayOn: Boolean,
    showHorizonLeveler: Boolean,
    horizonTiltDegrees: Float,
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

        // Physical Quartz Date preview rendered directly at the true bottom-right imprint corner of the frame
        // (mirrors date_stamp.comp's ~5% inset across all 4 device orientations, zero corny badge box!)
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

        // Center circular horizon leveler (automatically hidden whenever overlays or countdown active)
        AnimatedVisibility(
            visible = hasCameraPermission && showHorizonLeveler && timerCountdownRemaining <= 0,
            enter = fadeIn(motion.mediumTween()) + scaleIn(initialScale = 0.90f, animationSpec = motion.mediumTween()),
            exit = fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.92f, animationSpec = motion.exitTween()),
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

        // Live Shutter Timer Countdown numeral centered on the preview (upright in landscape)
        AnimatedVisibility(
            visible = timerCountdownRemaining > 0,
            enter = fadeIn(motion.fastTween()),
            exit = fadeOut(motion.exitTween()),
            modifier = Modifier.align(Alignment.Center)
        ) {
            AnimatedContent(
                targetState = timerCountdownRemaining,
                transitionSpec = {
                    (fadeIn(motion.fastTween()) + scaleIn(initialScale = 1.38f, animationSpec = motion.springTactile())) togetherWith
                        (fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.80f, animationSpec = motion.exitTween()))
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

        // Animated tap-to-focus accentPrimary ring
        AnimatedVisibility(
            visible = focusReticle != null,
            enter = fadeIn(motion.fadeTween()) +
                scaleIn(initialScale = 1.32f, animationSpec = motion.springTactile()),
            exit = fadeOut(motion.exitTween()) +
                scaleOut(targetScale = 0.90f, animationSpec = motion.exitTween()),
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
 * Floating frosted Aspect Ratio popover at top-center of the viewfinder (3:4, 2:3, 9:16, 4:5, 1:1)
 * with a flagship One UI spring-gliding white active pill indicator and landscape-aware text.
 */
@Composable
fun AspectRatioPopover(
    visible: Boolean,
    activeAspectRatio: AspectRatioPreset,
    iconRotation: Float,
    onSelectAspectRatio: (AspectRatioPreset) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val density = LocalDensity.current

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.mediumTween()) +
            scaleIn(
                initialScale = 0.86f,
                transformOrigin = TransformOrigin(0.5f, 0f),
                animationSpec = motion.mediumTween()
            ) +
            slideInVertically(motion.mediumTween()) { -it / 4 },
        exit = fadeOut(motion.exitTween()) +
            scaleOut(
                targetScale = 0.90f,
                transformOrigin = TransformOrigin(0.5f, 0f),
                animationSpec = motion.exitTween()
            ) +
            slideOutVertically(motion.exitTween()) { -it / 5 },
        modifier = modifier
    ) {
        val options = AspectRatioPreset.CAMERA_DISPLAY_ORDER
        val itemBounds = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
        val selectedIndex = options.indexOf(activeAspectRatio).coerceAtLeast(0)
        val targetBounds = itemBounds[selectedIndex]

        val indicatorX by animateFloatAsState(
            targetValue = targetBounds?.first ?: 0f,
            animationSpec = motion.springSnappy(),
            label = "aspectIndicatorX"
        )
        val indicatorW by animateFloatAsState(
            targetValue = targetBounds?.second ?: 0f,
            animationSpec = motion.springSnappy(),
            label = "aspectIndicatorW"
        )

        StrataFrostedSurface(
            shape = shapes.aspectPopover,
            backgroundColor = colors.scrimFrosted,
            modifier = Modifier.pointerInput(Unit) { detectTapGestures { } }
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 5.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (indicatorW > 1f) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(indicatorX.roundToInt(), 0) }
                            .width(with(density) { indicatorW.toDp() })
                            .height(30.dp)
                            .clip(shapes.capsule)
                            .background(colors.surfaceChipFilled)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    options.forEachIndexed { index, preset ->
                        val selected = preset == activeAspectRatio
                        val textColor by animateColorAsState(
                            targetValue = if (selected) colors.onSurfaceChipFilled else colors.textPrimary,
                            animationSpec = motion.fastTween(),
                            label = "aspectChipText"
                        )
                        val fallbackBg = if (selected && indicatorW <= 1f) {
                            colors.surfaceChipFilled
                        } else {
                            colors.canvas.copy(alpha = 0f)
                        }
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(shapes.capsule)
                                .background(fallbackBg)
                                .onGloballyPositioned { coords ->
                                    itemBounds[index] = coords.positionInParent().x to coords.size.width.toFloat()
                                }
                                .strataPressable(pressedScale = 0.92f) { onSelectAspectRatio(preset) }
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset.portraitLabel,
                                style = (if (selected) typography.chipLabelActive else typography.chipLabel).copy(fontSize = 12.sp),
                                color = textColor,
                                maxLines = 1,
                                modifier = Modifier.graphicsLayer { rotationZ = iconRotation }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Floating Film Strip header anchored to bottom of viewfinder:
 * - Centered lightweight frosted pill showing active film stock name
 * - Right-aligned hold-to-compare "View original" pill bypassing live LUT while pressed
 */
@Composable
fun FilmStripHeaderOverlay(
    visible: Boolean,
    activeStock: FilmStock,
    isViewingOriginal: Boolean,
    onViewingOriginalChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.mediumTween()) +
            scaleIn(
                initialScale = 0.92f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = motion.mediumTween()
            ) +
            slideInVertically(motion.mediumTween()) { it / 3 },
        exit = fadeOut(motion.exitTween()) +
            scaleOut(
                targetScale = 0.94f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = motion.exitTween()
            ) +
            slideOutVertically(motion.exitTween()) { it / 4 },
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            StrataFrostedSurface(
                shape = shapes.capsule,
                backgroundColor = colors.scrimPillLight,
                modifier = Modifier
                    .align(Alignment.Center)
                    .animateContentSize(animationSpec = motion.springSnappy())
            ) {
                AnimatedContent(
                    targetState = if (isViewingOriginal) "Original" else activeStock.shortName,
                    transitionSpec = {
                        (fadeIn(motion.fastTween()) + slideInVertically(motion.fastTween()) { it / 3 }) togetherWith
                            (fadeOut(motion.exitTween()) + slideOutVertically(motion.exitTween()) { -it / 3 })
                    },
                    label = "filmStripStockLabel"
                ) { labelText ->
                    Text(
                        text = labelText,
                        style = typography.chipLabelActive,
                        color = colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }

            val compareBg by animateColorAsState(
                targetValue = if (isViewingOriginal) colors.surfaceChipFilled else colors.scrimPillLight,
                animationSpec = motion.fastTween(),
                label = "viewOriginalBg"
            )
            val compareFg by animateColorAsState(
                targetValue = if (isViewingOriginal) colors.onSurfaceChipFilled else colors.textPrimary,
                animationSpec = motion.fastTween(),
                label = "viewOriginalFg"
            )
            val compareScale by animateFloatAsState(
                targetValue = if (isViewingOriginal) 0.95f else 1f,
                animationSpec = motion.springTactile(),
                label = "viewOriginalScale"
            )
            StrataFrostedSurface(
                shape = shapes.capsule,
                backgroundColor = compareBg,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .graphicsLayer {
                        scaleX = compareScale
                        scaleY = compareScale
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            onViewingOriginalChanged(true)
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                onViewingOriginalChanged(false)
                            }
                        }
                    }
            ) {
                Text(
                    text = "View original",
                    style = typography.chipLabel,
                    color = compareFg,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

/**
 * Floating Lens Sub-Bar toggled from the top-bar Optics/Lens icon.
 */
@Composable
fun LensSubBarOverlay(
    visible: Boolean,
    activeLensPrefId: Int,
    resolvedLens: LensProfile,
    activeOpticalStopF: Float,
    onSelectLensPrefId: (Int) -> Unit,
    onSelectLensProfile: (LensProfile) -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    var stopRulerExpanded by remember(resolvedLens) { mutableStateOf(false) }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.mediumTween()) +
            scaleIn(
                initialScale = 0.92f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = motion.mediumTween()
            ) +
            slideInVertically(motion.mediumTween()) { it / 3 },
        exit = fadeOut(motion.exitTween()) +
            scaleOut(
                targetScale = 0.94f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = motion.exitTween()
            ) +
            slideOutVertically(motion.exitTween()) { it / 4 },
        modifier = modifier
    ) {
        StrataFrostedSurface(
            shape = shapes.subBar,
            backgroundColor = colors.scrimFrosted,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .animateContentSize(animationSpec = motion.springSnappy())
                .pointerInput(Unit) { detectTapGestures { } }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FrostedLensChip(
                        label = "Native Off",
                        selected = activeLensPrefId == LensProfile.NATIVE_OFF.id,
                        onClick = { onSelectLensPrefId(LensProfile.NATIVE_OFF.id) }
                    )
                    FrostedLensChip(
                        label = "Auto-Pair",
                        selected = activeLensPrefId == LensProfile.AUTO_PAIR_PREF_ID,
                        onClick = { onSelectLensPrefId(LensProfile.AUTO_PAIR_PREF_ID) }
                    )
                    LensProfile.entries
                        .filter { it != LensProfile.NATIVE_OFF }
                        .forEach { profile ->
                            val chipLabel = if (profile == LensProfile.DISPOSABLE_30) {
                                "30mm Plastic"
                            } else {
                                profile.shortName
                            }
                            FrostedLensChip(
                                label = chipLabel,
                                selected = activeLensPrefId == profile.id,
                                onClick = { onSelectLensProfile(profile) }
                            )
                        }
                }

                val description = when {
                    activeLensPrefId == LensProfile.AUTO_PAIR_PREF_ID -> "Auto-Pair · ${resolvedLens.displayName}"
                    resolvedLens == LensProfile.NATIVE_OFF -> "Native phone optics · No glass simulation"
                    else -> resolvedLens.displayName
                }
                val apertureText = when {
                    resolvedLens == LensProfile.NATIVE_OFF -> ""
                    resolvedLens.isFixedAperture -> "f/${resolvedLens.minFNumber.roundToInt()}"
                    else -> "f/%.1f".format(activeOpticalStopF)
                }
                val canAdjustStop = resolvedLens != LensProfile.NATIVE_OFF && !resolvedLens.isFixedAperture

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = description,
                        style = typography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (apertureText.isNotEmpty()) {
                        Text(
                            text = apertureText,
                            style = typography.captionTabular,
                            color = colors.accentPrimary,
                            modifier = Modifier
                                .clip(shapes.capsule)
                                .then(
                                    if (canAdjustStop) {
                                        Modifier.strataPressable(pressedScale = 0.90f) {
                                            stopRulerExpanded = !stopRulerExpanded
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                AnimatedVisibility(
                    visible = canAdjustStop && stopRulerExpanded,
                    enter = fadeIn(motion.fastTween()) + expandVertically(motion.mediumTween()),
                    exit = fadeOut(motion.exitTween()) + shrinkVertically(motion.exitTween())
                ) {
                    val minF = resolvedLens.minFNumber
                    val maxF = resolvedLens.maxFNumber.coerceAtLeast(minF + 0.2f)
                    StrataTactileRuler(
                        value = activeOpticalStopF.coerceIn(minF, maxF),
                        valueRange = minF..maxF,
                        step = 0.2f,
                        defaultValue = minF.coerceAtLeast(2.0f).coerceAtMost(maxF),
                        onValueChange = onOpticalStopChange,
                        height = 28.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun FrostedLensChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val bg by animateColorAsState(
        targetValue = if (selected) colors.surfaceChipFilled else colors.scrimOverlayChip,
        animationSpec = motion.fastTween(),
        label = "lensChipBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) colors.onSurfaceChipFilled else colors.textPrimary,
        animationSpec = motion.fastTween(),
        label = "lensChipFg"
    )

    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(shapes.capsule)
            .background(bg)
            .strataPressable(pressedScale = 0.93f, onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = if (selected) typography.chipLabelActive else typography.chipLabel,
            color = fg,
            maxLines = 1
        )
    }
}

/**
 * Minimal floating capture confirmation toast anchored neatly at top-center when Aspect Popover is closed.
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
        enter = fadeIn(motion.fastTween()) +
            scaleIn(initialScale = 0.92f, transformOrigin = TransformOrigin(0.5f, 0f), animationSpec = motion.fastTween()),
        exit = fadeOut(motion.exitTween()) +
            scaleOut(targetScale = 0.94f, transformOrigin = TransformOrigin(0.5f, 0f), animationSpec = motion.exitTween()),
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
