package com.agxdarkroom.ui.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.QuartzDateStampUi
import com.agxdarkroom.ui.components.StrataFrostedSurface
import com.agxdarkroom.ui.components.StrataTactileRuler
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.pow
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
 * Rule-of-thirds grid, center horizon leveler, tap-to-focus ring, and shutter flash overlay
 * bounded directly to the active viewfinder preview frame.
 */
@Composable
fun ViewfinderGuidesOverlay(
    hasCameraPermission: Boolean,
    gridOverlayOn: Boolean,
    showHorizonLeveler: Boolean,
    horizonTiltDegrees: Float,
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
        // Rule-of-thirds grid lines (smooth fade on toggle)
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

        // Center circular horizon leveler (automatically hidden whenever any sub-bar/popover/film overlay is open)
        AnimatedVisibility(
            visible = hasCameraPermission && showHorizonLeveler,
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

        // Animated tap-to-focus accentPrimary ring with snappy One UI lock-in pop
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
 * with a flagship One UI spring-gliding white active pill indicator and top-pivot scale entrance.
 */
@Composable
fun AspectRatioPopover(
    visible: Boolean,
    activeAspectRatio: AspectRatioPreset,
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
                                style = if (selected) typography.chipLabelActive else typography.chipLabel,
                                color = textColor,
                                maxLines = 1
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
 * - Centered lightweight frosted pill showing active film stock name (smooth width + label crossfade)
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
            // Centered stock label pill with silky morphing width and vertical label transition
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

            // Right-aligned hold-to-compare "View original" pill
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
 * Single coordinated host for all bottom-anchored floating frosted sub-bars (Lens, Date, Exposure).
 * Uses One UI 9 bottom-pivot scale + glide transitions so switching directly from Date to Exposure
 * (or Lens to Date) morphs cleanly in-place with zero overlapping dark scrims.
 */
@Composable
fun CameraSubBarHost(
    activeSubBar: CameraSubBar,
    activeLensPrefId: Int,
    resolvedLens: LensProfile,
    activeOpticalStopF: Float,
    onSelectLensPrefId: (Int) -> Unit,
    onSelectLensProfile: (LensProfile) -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    dateStampOn: Boolean,
    dateStampFormatId: Int,
    onToggleDateStamp: () -> Unit,
    onSelectDateFormat: (Int) -> Unit,
    activeExposureTab: ExposureControlTab,
    onSelectExposureTab: (ExposureControlTab) -> Unit,
    selectedLens: VerifiedRawLens?,
    manual3A: Manual3AConfig,
    onManual3AChange: (Manual3AConfig) -> Unit,
    shutterExp: Float,
    onShutterExpChange: (Float) -> Unit,
    focusPeakingOn: Boolean,
    onToggleFocusPeaking: () -> Unit,
    onResetExposure: () -> Unit,
    modifier: Modifier = Modifier
) {
    val motion = StrataTheme.motion

    AnimatedContent(
        targetState = activeSubBar,
        transitionSpec = {
            if (targetState == CameraSubBar.NONE) {
                fadeIn(motion.fadeTween()) togetherWith
                    (fadeOut(motion.exitTween()) +
                        scaleOut(
                            targetScale = 0.94f,
                            transformOrigin = TransformOrigin(0.5f, 1f),
                            animationSpec = motion.exitTween()
                        ) +
                        slideOutVertically(motion.exitTween()) { it / 4 })
            } else if (initialState == CameraSubBar.NONE) {
                (fadeIn(motion.mediumTween()) +
                    scaleIn(
                        initialScale = 0.92f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec = motion.mediumTween()
                    ) +
                    slideInVertically(motion.mediumTween()) { it / 3 }) togetherWith
                    fadeOut(motion.fadeTween())
            } else {
                // Direct switch between two sub-bars (e.g. Date <-> Exposure): crisp in-place morph
                (fadeIn(motion.mediumTween()) +
                    scaleIn(
                        initialScale = 0.96f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec = motion.mediumTween()
                    )) togetherWith
                    (fadeOut(motion.exitTween()) +
                        scaleOut(
                            targetScale = 0.96f,
                            transformOrigin = TransformOrigin(0.5f, 1f),
                            animationSpec = motion.exitTween()
                        ))
            }.using(SizeTransform(clip = false))
        },
        modifier = modifier,
        label = "cameraSubBarHost"
    ) { bar ->
        when (bar) {
            CameraSubBar.NONE -> Unit
            CameraSubBar.LENS -> LensSubBarContent(
                activeLensPrefId = activeLensPrefId,
                resolvedLens = resolvedLens,
                activeOpticalStopF = activeOpticalStopF,
                onSelectLensPrefId = onSelectLensPrefId,
                onSelectLensProfile = onSelectLensProfile,
                onOpticalStopChange = onOpticalStopChange
            )
            CameraSubBar.DATE -> DateSubBarContent(
                dateStampOn = dateStampOn,
                dateStampFormatId = dateStampFormatId,
                onToggleDateStamp = onToggleDateStamp,
                onSelectFormat = onSelectDateFormat
            )
            CameraSubBar.EXPOSURE -> ExposureControlsSubBarContent(
                activeTab = activeExposureTab,
                onSelectTab = onSelectExposureTab,
                selectedLens = selectedLens,
                manual3A = manual3A,
                onManual3AChange = onManual3AChange,
                shutterExp = shutterExp,
                onShutterExpChange = onShutterExpChange,
                focusPeakingOn = focusPeakingOn,
                onToggleFocusPeaking = onToggleFocusPeaking,
                onResetAll = onResetExposure
            )
        }
    }
}

@Composable
private fun LensSubBarContent(
    activeLensPrefId: Int,
    resolvedLens: LensProfile,
    activeOpticalStopF: Float,
    onSelectLensPrefId: (Int) -> Unit,
    onSelectLensProfile: (LensProfile) -> Unit,
    onOpticalStopChange: (Float) -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    var stopRulerExpanded by remember(resolvedLens) { mutableStateOf(false) }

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

@Composable
private fun DateSubBarContent(
    dateStampOn: Boolean,
    dateStampFormatId: Int,
    onToggleDateStamp: () -> Unit,
    onSelectFormat: (Int) -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    StrataFrostedSurface(
        shape = shapes.dateBar,
        backgroundColor = colors.scrimFrosted,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val toggleBg by animateColorAsState(
                targetValue = if (dateStampOn) colors.accentDate else colors.scrimOverlayChip,
                animationSpec = motion.fastTween(),
                label = "dateToggleBg"
            )
            val toggleFg by animateColorAsState(
                targetValue = if (dateStampOn) colors.onSurfaceChipFilled else colors.textPrimary,
                animationSpec = motion.fastTween(),
                label = "dateToggleFg"
            )
            Box(
                modifier = Modifier
                    .height(30.dp)
                    .clip(shapes.capsule)
                    .background(toggleBg)
                    .strataPressable(pressedScale = 0.93f, onClick = onToggleDateStamp)
                    .padding(horizontal = 13.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (dateStampOn) "Date: On" else "Date: Off",
                    style = typography.chipLabelActive,
                    color = toggleFg,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier.padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                QuartzDateStampUi.FORMAT_OPTIONS.forEach { (fmtId, fmtLabel) ->
                    val selected = dateStampFormatId == fmtId
                    val fmtBg by animateColorAsState(
                        targetValue = if (selected) colors.scrimOverlayChip else colors.canvas.copy(alpha = 0f),
                        animationSpec = motion.fastTween(),
                        label = "dateFmtBg"
                    )
                    val fmtFg by animateColorAsState(
                        targetValue = if (selected) colors.textPrimary else colors.textSecondary,
                        animationSpec = motion.fastTween(),
                        label = "dateFmtFg"
                    )
                    Box(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(shapes.capsule)
                            .background(fmtBg)
                            .strataPressable(pressedScale = 0.93f) { onSelectFormat(fmtId) }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = fmtLabel,
                            style = typography.captionTabular.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = fmtFg,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExposureControlsSubBarContent(
    activeTab: ExposureControlTab,
    onSelectTab: (ExposureControlTab) -> Unit,
    selectedLens: VerifiedRawLens?,
    manual3A: Manual3AConfig,
    onManual3AChange: (Manual3AConfig) -> Unit,
    shutterExp: Float,
    onShutterExpChange: (Float) -> Unit,
    focusPeakingOn: Boolean,
    onToggleFocusPeaking: () -> Unit,
    onResetAll: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography

    val hasAnyOverride = manual3A.manualExposureEnabled ||
        manual3A.manualFocusEnabled ||
        manual3A.aeLocked ||
        manual3A.awbLocked ||
        manual3A.evCompSteps != 0

    StrataFrostedSurface(
        shape = shapes.subBar,
        backgroundColor = colors.scrimFrosted,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val evValue = manual3A.evCompSteps / 10f
                    ExposureTabItem(
                        label = "EV %+.1f".format(evValue),
                        selected = activeTab == ExposureControlTab.EV,
                        modified = manual3A.evCompSteps != 0,
                        onClick = { onSelectTab(ExposureControlTab.EV) }
                    )

                    ExposureTabItem(
                        label = if (manual3A.manualExposureEnabled) "ISO ${manual3A.analogIso}" else "ISO Auto",
                        selected = activeTab == ExposureControlTab.ISO,
                        modified = manual3A.manualExposureEnabled,
                        onClick = {
                            if (activeTab == ExposureControlTab.ISO && manual3A.manualExposureEnabled) {
                                onManual3AChange(manual3A.copy(manualExposureEnabled = false))
                            } else {
                                onSelectTab(ExposureControlTab.ISO)
                            }
                        }
                    )

                    val shutterDenom = (1.0 / 2.0.pow(shutterExp.toDouble())).roundToInt().coerceAtLeast(1)
                    ExposureTabItem(
                        label = if (manual3A.manualExposureEnabled) "1/${shutterDenom}s" else "Shutter Auto",
                        selected = activeTab == ExposureControlTab.SHUTTER,
                        modified = manual3A.manualExposureEnabled,
                        onClick = {
                            if (activeTab == ExposureControlTab.SHUTTER && manual3A.manualExposureEnabled) {
                                onManual3AChange(manual3A.copy(manualExposureEnabled = false))
                            } else {
                                onSelectTab(ExposureControlTab.SHUTTER)
                            }
                        }
                    )

                    ExposureTabItem(
                        label = if (manual3A.manualFocusEnabled) "MF ${"%.1f".format(manual3A.focusDistanceDiopters)}D" else "Focus AF",
                        selected = activeTab == ExposureControlTab.FOCUS,
                        modified = manual3A.manualFocusEnabled,
                        onClick = {
                            if (activeTab == ExposureControlTab.FOCUS && manual3A.manualFocusEnabled) {
                                onManual3AChange(manual3A.copy(manualFocusEnabled = false))
                            } else {
                                onSelectTab(ExposureControlTab.FOCUS)
                            }
                        }
                    )

                    ExposureTabItem(
                        label = "AE-L",
                        selected = manual3A.aeLocked,
                        modified = manual3A.aeLocked,
                        onClick = { onManual3AChange(manual3A.copy(aeLocked = !manual3A.aeLocked)) }
                    )

                    ExposureTabItem(
                        label = "AWB-L",
                        selected = manual3A.awbLocked,
                        modified = manual3A.awbLocked,
                        onClick = { onManual3AChange(manual3A.copy(awbLocked = !manual3A.awbLocked)) }
                    )

                    if (manual3A.manualFocusEnabled) {
                        ExposureTabItem(
                            label = "Peak",
                            selected = focusPeakingOn,
                            modified = focusPeakingOn,
                            onClick = onToggleFocusPeaking
                        )
                    }
                }

                Text(
                    text = "Reset",
                    style = typography.captionTabular,
                    color = if (hasAnyOverride) colors.textPrimary else colors.textSecondary,
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .clip(shapes.capsule)
                        .strataPressable(enabled = hasAnyOverride, pressedScale = 0.90f, onClick = onResetAll)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }

            when (activeTab) {
                ExposureControlTab.EV -> StrataTactileRuler(
                    value = manual3A.evCompSteps / 10.0f,
                    valueRange = -2.0f..2.0f,
                    step = 0.1f,
                    defaultValue = 0.0f,
                    onValueChange = { ev ->
                        onManual3AChange(
                            manual3A.copy(
                                manualExposureEnabled = false,
                                evCompSteps = (ev * 10f).roundToInt().coerceIn(-20, 20)
                            )
                        )
                    }
                )

                ExposureControlTab.ISO -> {
                    val isoMin = (selectedLens?.isoMin ?: 50).toFloat()
                    val isoMax = (selectedLens?.isoMax ?: 3200).toFloat()
                    StrataTactileRuler(
                        value = manual3A.analogIso.toFloat().coerceIn(isoMin, isoMax),
                        valueRange = isoMin..isoMax,
                        step = 50f,
                        defaultValue = 200f.coerceIn(isoMin, isoMax),
                        onValueChange = { iso ->
                            onManual3AChange(
                                manual3A.copy(
                                    manualExposureEnabled = true,
                                    analogIso = iso.roundToInt()
                                )
                            )
                        }
                    )
                }

                ExposureControlTab.SHUTTER -> StrataTactileRuler(
                    value = shutterExp,
                    valueRange = -12f..-1f,
                    step = 0.5f,
                    defaultValue = -6f,
                    onValueChange = { exp ->
                        onShutterExpChange(exp)
                        onManual3AChange(
                            manual3A.copy(
                                manualExposureEnabled = true,
                                shutterTimeNs = (2.0.pow(exp.toDouble()) * 1_000_000_000.0).toLong()
                            )
                        )
                    }
                )

                ExposureControlTab.FOCUS -> {
                    val maxDiopters = (selectedLens?.minFocusDistance ?: 10f).coerceAtLeast(1f)
                    StrataTactileRuler(
                        value = manual3A.focusDistanceDiopters.coerceIn(0f, maxDiopters),
                        valueRange = 0f..maxDiopters,
                        step = 0.25f,
                        defaultValue = 0f,
                        onValueChange = { diopters ->
                            onManual3AChange(
                                manual3A.copy(
                                    manualFocusEnabled = true,
                                    focusDistanceDiopters = diopters
                                )
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExposureTabItem(
    label: String,
    selected: Boolean,
    modified: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val textColor by animateColorAsState(
        targetValue = when {
            selected -> colors.accentPrimary
            modified -> colors.textPrimary
            else -> colors.textSecondary
        },
        animationSpec = motion.fastTween(),
        label = "exposureTabText"
    )

    Text(
        text = label,
        style = typography.captionTabular.copy(
            fontWeight = if (selected || modified) FontWeight.SemiBold else FontWeight.Medium
        ),
        color = textColor,
        maxLines = 1,
        modifier = Modifier
            .strataPressable(pressedScale = 0.92f, onClick = onClick)
            .padding(vertical = 4.dp)
    )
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
