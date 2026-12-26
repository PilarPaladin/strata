package com.agxdarkroom.ui.darkroom

import android.os.PowerManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.NativeDngMetadata
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private class RightHalfFractionClipShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val x = (size.width * fraction.coerceIn(0f, 1f))
        return Outline.Rectangle(Rect(left = x, top = 0f, right = size.width, bottom = size.height))
    }
}

private class LeftHalfFractionClipShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val x = (size.width * fraction.coerceIn(0f, 1f))
        return Outline.Rectangle(Rect(left = 0f, top = 0f, right = x, bottom = size.height))
    }
}

private const val MAX_CANVAS_ZOOM = 64.0f
private const val MICROSCOPE_CUE_ZOOM = 50.0f
private const val MICROSCOPE_TRIGGER_ZOOM = 60.0f

/**
 * Dynamic One UI 9 Darkroom Canvas (`Modifier.weight(1f)`):
 * - Edge-to-edge photo preview on pure black (`canvas`) with pinch-to-zoom, pan & hold-to-compare
 * - Deep-pinch auto-transition to 3D Grain Microscope past 60× centered on zoomed (u, v) region
 * - Split Compare overlay: RAW (left) vs current developed look (right) with draggable vertical divider
 * - Crop overlay: clean white One UI corner brackets + rule-of-thirds grid when Crop tab is active
 * - Optional compact frosted Telemetry HUD at top-left when toggled via `⋮`
 * - Floating action row directly beneath the photo: left MC Stale pill (`Develop MC`, only when stale)
 *   + right `POS / NEG / RAW` inspection cycle pill
 */
@Composable
fun DarkroomCanvas(
    uiState: DarkroomUiState,
    activeTab: DarkroomToolTab,
    showTelemetryHud: Boolean,
    onDismissTelemetryHud: () -> Unit,
    onCyclePreviewMode: () -> Unit,
    onRedevelopFullResMc: () -> Unit,
    onUpdateSplitPosition: (Float) -> Unit,
    onPinchIntoMicroscope: (u: Float, v: Float) -> Unit,
    onRequestNeutralCompare: () -> Unit,
    onImportDngClick: () -> Unit,
    onLoadSyntheticClick: () -> Unit,
    onDismissStatusBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val controls = uiState.controls
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val primaryImage = remember(uiState.primaryBitmap) { uiState.primaryBitmap?.asImageBitmap() }
    val neutralImage = remember(uiState.neutralCompareBitmap) { uiState.neutralCompareBitmap?.asImageBitmap() }

    // Smooth spring-animated zoom (1.0x..64x) and pan offset in px
    val scaleAnim = remember { Animatable(1f) }
    val offsetXAnim = remember { Animatable(0f) }
    val offsetYAnim = remember { Animatable(0f) }

    var crossedMicroscopeCue by remember { mutableStateOf(false) }
    var triggeredMicroscope by remember { mutableStateOf(false) }
    var isHoldingCompare by remember { mutableStateOf(false) }
    var liveSplitPos by remember { mutableFloatStateOf(controls.splitPosition) }

    LaunchedEffect(controls.splitPosition) {
        liveSplitPos = controls.splitPosition
    }

    // Reset zoom/pan cleanly when switching negatives
    LaunchedEffect(uiState.activeNegativeId) {
        scaleAnim.snapTo(1f)
        offsetXAnim.snapTo(0f)
        offsetYAnim.snapTo(0f)
        crossedMicroscopeCue = false
        triggeredMicroscope = false
        isHoldingCompare = false
    }

    val latestHasMeta by rememberUpdatedState(uiState.metadata != null)
    val latestSplitEnabled by rememberUpdatedState(controls.splitScreenEnabled)
    val latestSplitPos by rememberUpdatedState(liveSplitPos)
    val latestOnUpdateSplit by rememberUpdatedState(onUpdateSplitPosition)
    val latestOnPinchMicroscope by rememberUpdatedState(onPinchIntoMicroscope)
    val latestOnRequestNeutral by rememberUpdatedState(onRequestNeutralCompare)

    val straightenRad = Math.toRadians(abs(controls.straightenDegrees).toDouble())
    val straightenAutoScale = if (abs(controls.straightenDegrees) > 0.05f) {
        (cos(straightenRad) + sin(straightenRad)).toFloat().coerceIn(1f, 1.5f)
    } else {
        1f
    }
    val totalRotationDeg = controls.rotateQuarterTurns * 90f + controls.straightenDegrees
    val isQuarterRotated = (controls.rotateQuarterTurns % 2) == 1

    val activeDisplayImage = when {
        controls.isRawPreview && neutralImage != null -> neutralImage
        else -> primaryImage
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas)
    ) {
        // Main Photo Stage (takes all remaining vertical space cleanly on any aspect ratio!)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            val boxW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val boxH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

            val rawImgW = activeDisplayImage?.width?.toFloat()?.coerceAtLeast(1f) ?: boxW
            val rawImgH = activeDisplayImage?.height?.toFloat()?.coerceAtLeast(1f) ?: boxH
            val effImgW = if (isQuarterRotated) rawImgH else rawImgW
            val effImgH = if (isQuarterRotated) rawImgW else rawImgH
            val fitScale = min(boxW / effImgW, boxH / effImgH)
            val fittedW = (effImgW * fitScale).coerceAtLeast(1f)
            val fittedH = (effImgH * fitScale).coerceAtLeast(1f)

            val latestFittedW by rememberUpdatedState(fittedW)
            val latestFittedH by rememberUpdatedState(fittedH)
            val latestBoxW by rememberUpdatedState(boxW)
            val latestBoxH by rememberUpdatedState(boxH)

            fun maxPanX(scale: Float): Float = ((latestFittedW * scale - latestBoxW) * 0.5f).coerceAtLeast(0f)
            fun maxPanY(scale: Float): Float = ((latestFittedH * scale - latestBoxH) * 0.5f).coerceAtLeast(0f)
            val dividerHitHalfWidthPx = with(density) { 32.dp.toPx() }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(dividerHitHalfWidthPx) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            val downPos = firstDown.position
                            val dividerX = latestBoxW * latestSplitPos
                            var draggingDivider = latestSplitEnabled &&
                                abs(downPos.x - dividerX) <= dividerHitHalfWidthPx
                            var multiTouchSeen = false
                            var longPressCancelled = draggingDivider || !latestHasMeta
                            var holdingActive = false

                            val longPressJob: Job? = if (!longPressCancelled) {
                                scope.launch {
                                    delay(300L)
                                    if (!longPressCancelled && !multiTouchSeen && !draggingDivider && latestHasMeta) {
                                        holdingActive = true
                                        isHoldingCompare = true
                                        latestOnRequestNeutral()
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                }
                            } else {
                                null
                            }

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break

                                    if (pressed.size >= 2) {
                                        multiTouchSeen = true
                                        draggingDivider = false
                                        if (!longPressCancelled) {
                                            longPressCancelled = true
                                            longPressJob?.cancel()
                                        }
                                        if (holdingActive) {
                                            holdingActive = false
                                            isHoldingCompare = false
                                        }
                                        if (!latestHasMeta) continue

                                        val zoom = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        if (zoom != 1f || pan != Offset.Zero) {
                                            event.changes.forEach { it.consume() }
                                            val oldScale = scaleAnim.value
                                            val newScale = (oldScale * zoom).coerceIn(1.0f, MAX_CANVAS_ZOOM)

                                            val cx = if (centroid != Offset.Unspecified) centroid.x - latestBoxW * 0.5f else 0f
                                            val cy = if (centroid != Offset.Unspecified) centroid.y - latestBoxH * 0.5f else 0f
                                            val scaleRatio = newScale / oldScale.coerceAtLeast(1e-3f)
                                            val rawX = (offsetXAnim.value - cx) * scaleRatio + cx + pan.x
                                            val rawY = (offsetYAnim.value - cy) * scaleRatio + cy + pan.y

                                            val boundX = maxPanX(newScale)
                                            val boundY = maxPanY(newScale)
                                            val clampedX = if (newScale <= 1.02f) 0f else rawX.coerceIn(-boundX, boundX)
                                            val clampedY = if (newScale <= 1.02f) 0f else rawY.coerceIn(-boundY, boundY)

                                            scope.launch {
                                                scaleAnim.snapTo(newScale)
                                                offsetXAnim.snapTo(clampedX)
                                                offsetYAnim.snapTo(clampedY)
                                            }

                                            // Deep-pinch haptic detent at 50× + smooth auto-transition into 3D Microscope past 60×
                                            if (!latestSplitEnabled) {
                                                if (newScale >= MICROSCOPE_CUE_ZOOM && !crossedMicroscopeCue) {
                                                    crossedMicroscopeCue = true
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                } else if (newScale < MICROSCOPE_CUE_ZOOM - 2.0f) {
                                                    crossedMicroscopeCue = false
                                                    triggeredMicroscope = false
                                                }

                                                if (newScale > MICROSCOPE_TRIGGER_ZOOM && !triggeredMicroscope) {
                                                    triggeredMicroscope = true
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    val focusU = (0.5f - clampedX / (latestFittedW * newScale)).coerceIn(0.04f, 0.96f)
                                                    val focusV = (0.5f - clampedY / (latestFittedH * newScale)).coerceIn(0.04f, 0.96f)
                                                    scope.launch {
                                                        scaleAnim.snapTo(1f)
                                                        offsetXAnim.snapTo(0f)
                                                        offsetYAnim.snapTo(0f)
                                                    }
                                                    latestOnPinchMicroscope(focusU, focusV)
                                                }
                                            }
                                        }
                                    } else if (!multiTouchSeen) {
                                        val change = pressed[0]
                                        val pan = change.positionChange()
                                        val distFromDown = (change.position - downPos).getDistance()
                                        if (draggingDivider) {
                                            if (abs(pan.x) > 0.01f) {
                                                change.consume()
                                                val next = (latestSplitPos + pan.x / latestBoxW).coerceIn(0.05f, 0.95f)
                                                liveSplitPos = next
                                                latestOnUpdateSplit(next)
                                            }
                                        } else if (holdingActive) {
                                            if (distFromDown > touchSlop * 2.0f) {
                                                holdingActive = false
                                                isHoldingCompare = false
                                                if (latestHasMeta && scaleAnim.value > 1.01f && pan != Offset.Zero) {
                                                    change.consume()
                                                    val curScale = scaleAnim.value
                                                    val clampedX = (offsetXAnim.value + pan.x).coerceIn(-maxPanX(curScale), maxPanX(curScale))
                                                    val clampedY = (offsetYAnim.value + pan.y).coerceIn(-maxPanY(curScale), maxPanY(curScale))
                                                    scope.launch {
                                                        offsetXAnim.snapTo(clampedX)
                                                        offsetYAnim.snapTo(clampedY)
                                                    }
                                                }
                                            } else {
                                                change.consume()
                                            }
                                        } else {
                                            if (!longPressCancelled && distFromDown > touchSlop) {
                                                longPressCancelled = true
                                                longPressJob?.cancel()
                                            }
                                            if (latestHasMeta && scaleAnim.value > 1.01f && pan != Offset.Zero) {
                                                change.consume()
                                                val curScale = scaleAnim.value
                                                val clampedX = (offsetXAnim.value + pan.x).coerceIn(-maxPanX(curScale), maxPanX(curScale))
                                                val clampedY = (offsetYAnim.value + pan.y).coerceIn(-maxPanY(curScale), maxPanY(curScale))
                                                scope.launch {
                                                    offsetXAnim.snapTo(clampedX)
                                                    offsetYAnim.snapTo(clampedY)
                                                }
                                            }
                                        }
                                    }
                                }
                            } finally {
                                longPressCancelled = true
                                longPressJob?.cancel()
                                if (holdingActive) {
                                    holdingActive = false
                                    isHoldingCompare = false
                                }
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = { tapOffset ->
                                if (!latestHasMeta) return@detectTapGestures
                                val curScale = scaleAnim.value
                                if (curScale > 1.15f) {
                                    crossedMicroscopeCue = false
                                    triggeredMicroscope = false
                                    scope.launch {
                                        launch { scaleAnim.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                        launch { offsetXAnim.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                        launch { offsetYAnim.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                    }
                                } else {
                                    val targetScale = 2.6f
                                    val cx = tapOffset.x - latestBoxW * 0.5f
                                    val cy = tapOffset.y - latestBoxH * 0.5f
                                    val targetX = (-cx * (targetScale - 1f)).coerceIn(-maxPanX(targetScale), maxPanX(targetScale))
                                    val targetY = (-cy * (targetScale - 1f)).coerceIn(-maxPanY(targetScale), maxPanY(targetScale))
                                    scope.launch {
                                        launch { scaleAnim.animateTo(targetScale, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                        launch { offsetXAnim.animateTo(targetX, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                        launch { offsetYAnim.animateTo(targetY, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                    }
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                if (activeDisplayImage != null) {
                    val flipSignX = if (controls.flipHorizontal) -1f else 1f
                    val combinedScale = scaleAnim.value * straightenAutoScale
                    val lockstepTransform = Modifier.graphicsLayer {
                        scaleX = combinedScale * flipSignX
                        scaleY = combinedScale
                        rotationZ = totalRotationDeg
                        translationX = offsetXAnim.value
                        translationY = offsetYAnim.value
                    }

                    if (controls.splitScreenEnabled && neutralImage != null && primaryImage != null) {
                        // Left side: RAW (Pass 1 Linear RAW neutral)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(LeftHalfFractionClipShape(liveSplitPos))
                        ) {
                            Image(
                                bitmap = neutralImage,
                                contentDescription = "Original RAW",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(lockstepTransform)
                            )
                        }
                        // Right side: Current developed look
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RightHalfFractionClipShape(liveSplitPos))
                        ) {
                            Image(
                                bitmap = primaryImage,
                                contentDescription = "Developed Film Look",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(lockstepTransform)
                            )
                        }
                    } else {
                        Crossfade(
                            targetState = activeDisplayImage,
                            animationSpec = tween(durationMillis = 130),
                            label = "darkroomFrameCrossfade"
                        ) { img ->
                            Image(
                                bitmap = img,
                                contentDescription = "Developed Film Negative",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(lockstepTransform)
                            )
                        }
                    }

                    // Live optical vignette preview overlay (only when Vignette dial > 0)
                    if (controls.vignetteStrength > 0.005f && !controls.isRawPreview && !isHoldingCompare) {
                        val fittedWDp = with(density) { fittedW.toDp() }
                        val fittedHDp = with(density) { fittedH.toDp() }
                        Canvas(
                            modifier = Modifier
                                .size(fittedWDp, fittedHDp)
                                .graphicsLayer {
                                    scaleX = scaleAnim.value
                                    scaleY = scaleAnim.value
                                    translationX = offsetXAnim.value
                                    translationY = offsetYAnim.value
                                }
                        ) {
                            val r = maxOf(size.width, size.height) * 0.72f
                            val strength = controls.vignetteStrength.coerceIn(0f, 1f)
                            drawRect(
                                brush = Brush.radialGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.48f to Color.Transparent,
                                        1.0f to colors.canvas.copy(alpha = 0.78f * strength)
                                    ),
                                    center = Offset(size.width * 0.5f, size.height * 0.5f),
                                    radius = r.coerceAtLeast(1f)
                                )
                            )
                        }
                    }

                    // Split Compare draggable divider overlay (RAW left vs Developed right)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = controls.splitScreenEnabled && !isHoldingCompare,
                        enter = fadeIn(motion.fastTween()),
                        exit = fadeOut(motion.exitTween())
                    ) {
                        SplitCompareDividerOverlay(splitPosition = liveSplitPos)
                    }

                    // Crop & Straighten overlay (clean One UI white corner brackets + rule-of-thirds grid)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = activeTab == DarkroomToolTab.CROP && !isHoldingCompare,
                        enter = fadeIn(motion.fastTween()),
                        exit = fadeOut(motion.exitTween())
                    ) {
                        val cropW = with(density) { fittedW.toDp() }
                        val cropH = with(density) { fittedH.toDp() }
                        OneUiCropBracketOverlay(
                            modifier = Modifier.size(cropW, cropH)
                        )
                    }

                    // Hold-to-Compare neutral RAW overlay
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isHoldingCompare && neutralImage != null,
                        enter = fadeIn(tween(80)),
                        exit = fadeOut(tween(80)),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (neutralImage != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(colors.canvas),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = neutralImage,
                                    contentDescription = "Original RAW",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(lockstepTransform)
                                )
                            }
                        }
                    }
                } else if (!uiState.isLoadingDng) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = "Strata Darkroom",
                            style = typography.sheetTitle,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Open a negative from Film Roll or import a 16-bit DNG.",
                            style = typography.caption,
                            color = colors.textSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .height(38.dp)
                                    .clip(shapes.capsule)
                                    .background(colors.surfaceChipFilled)
                                    .strataPressable(pressedScale = 0.94f, onClick = onImportDngClick)
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Import DNG",
                                    style = typography.chipLabelActive,
                                    color = colors.onSurfaceChipFilled
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .height(38.dp)
                                    .clip(shapes.capsule)
                                    .background(colors.surfaceCapsule)
                                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                                    .strataPressable(pressedScale = 0.94f, onClick = onLoadSyntheticClick)
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Test Chart",
                                    style = typography.chipLabel,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }

                // Loading / Exporting compact centered capsule
                if (uiState.isLoadingDng || (uiState.isExporting && !uiState.bathStatus.isActive)) {
                    Box(
                        modifier = Modifier
                            .clip(shapes.capsule)
                            .background(colors.surfaceSheetGroup.copy(alpha = 0.94f))
                            .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                color = colors.accentPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = uiState.statusBanner ?: "Processing…",
                                style = typography.capsuleLabel,
                                color = colors.textPrimary
                            )
                        }
                    }
                }

                // Optional Compact Frosted Telemetry HUD at top-left of canvas (toggled via ⋮)
                androidx.compose.animation.AnimatedVisibility(
                    visible = showTelemetryHud,
                    enter = fadeIn(motion.fastTween()),
                    exit = fadeOut(motion.exitTween()),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                ) {
                    CompactTelemetryHud(
                        controls = controls,
                        metadata = uiState.metadata,
                        telemetry = uiState.telemetry,
                        bathStatus = uiState.bathStatus,
                        mcNeedsRedevelop = uiState.mcNeedsRedevelop,
                        hasFullResMcCache = uiState.hasFullResMcCache,
                        onDismiss = onDismissTelemetryHud
                    )
                }

                // Progressive Full-Res MC Bath Progress Pill (bottom-center of photo stage, only while running)
                androidx.compose.animation.AnimatedVisibility(
                    visible = uiState.bathStatus.isActive,
                    enter = fadeIn(motion.fastTween()),
                    exit = fadeOut(motion.exitTween()),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                ) {
                    DarkroomBathProgressPill(bath = uiState.bathStatus)
                }

                // Subtle bottom-center export confirmation / error pill (never a top toast!)
                val banner = uiState.statusBanner
                androidx.compose.animation.AnimatedVisibility(
                    visible = !banner.isNullOrBlank() && !uiState.isLoadingDng && !uiState.bathStatus.isActive && !uiState.isExporting,
                    enter = fadeIn(motion.fastTween()),
                    exit = fadeOut(motion.exitTween()),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp, start = 16.dp, end = 16.dp)
                ) {
                    if (banner != null) {
                        Box(
                            modifier = Modifier
                                .clip(shapes.capsule)
                                .background(colors.surfaceSheetGroup.copy(alpha = 0.92f))
                                .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                                .clickable(onClick = onDismissStatusBanner)
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = banner,
                                style = typography.captionTabular,
                                color = colors.textPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Floating Action Row Directly Beneath the Photo:
        // Left = Compact MC Stale Pill ("Develop MC", ONLY visible when MC active & stale)
        // Right = Compact POS / NEG / RAW inspection cycle pill
        if (uiState.metadata != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: MC Stale Pill
                val showMcStale = controls.emulsionMode == EmulsionMode.MONTE_CARLO &&
                    uiState.mcNeedsRedevelop &&
                    !uiState.bathStatus.isActive &&
                    !uiState.isLoadingDng &&
                    !uiState.isExporting

                Box(contentAlignment = Alignment.CenterStart) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showMcStale,
                        enter = fadeIn(motion.fastTween()),
                        exit = fadeOut(motion.exitTween())
                    ) {
                        Row(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(shapes.capsule)
                                .background(colors.surfaceCapsule)
                                .border(1.dp, colors.accentPrimary.copy(alpha = 0.55f), shapes.capsule)
                                .strataPressable(pressedScale = 0.94f, onClick = onRedevelopFullResMc)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_agx_develop_mc),
                                contentDescription = "Develop Full-Res Monte Carlo",
                                tint = colors.accentPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Develop MC",
                                style = typography.captionTabular.copy(
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = colors.textPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Right: Compact POS / NEG / RAW cycle pill
                val dotColor = when (controls.previewMode) {
                    DarkroomPreviewMode.POS -> colors.accentPrimary
                    DarkroomPreviewMode.NEG -> colors.accentDate
                    DarkroomPreviewMode.RAW -> colors.textSecondary
                }
                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(shapes.capsule)
                        .background(colors.surfaceCapsule)
                        .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                        .strataPressable(pressedScale = 0.93f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCyclePreviewMode()
                        }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = controls.previewMode.label,
                        style = typography.captionTabular.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = colors.textPrimary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun SplitCompareDividerOverlay(splitPosition: Float) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val x = size.width * splitPosition.coerceIn(0.05f, 0.95f)
            drawLine(
                color = colors.textPrimary.copy(alpha = 0.92f),
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 1.5.dp.toPx()
            )
            drawCircle(
                color = colors.surfaceCapsule,
                radius = 13.dp.toPx(),
                center = Offset(x, size.height * 0.5f)
            )
            drawCircle(
                color = colors.textPrimary,
                radius = 13.dp.toPx(),
                center = Offset(x, size.height * 0.5f),
                style = Stroke(width = 1.6.dp.toPx())
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.scrimFrosted)
                    .border(0.75.dp, colors.hairlineBorder, CircleShape)
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "RAW",
                    style = typography.captionTabular.copy(fontSize = 10.5.sp),
                    color = colors.textSecondary
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.scrimFrosted)
                    .border(0.75.dp, colors.hairlineBorder, CircleShape)
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "LOOK",
                    style = typography.captionTabular.copy(fontSize = 10.5.sp),
                    color = colors.accentPrimary
                )
            }
        }
    }
}

/**
 * Clean One UI 9 Crop Overlay: subtle rule-of-thirds grid + thin outer border + crisp white L-brackets.
 */
@Composable
private fun OneUiCropBracketOverlay(modifier: Modifier = Modifier) {
    val colors = StrataTheme.colors
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val gridStroke = 0.85.dp.toPx()
        val borderStroke = 1.dp.toPx()
        val bracketStroke = 3.dp.toPx()
        val arm = min(22.dp.toPx(), min(w, h) * 0.18f)

        // Subtle outer border
        drawRect(
            color = colors.textPrimary.copy(alpha = 0.7f),
            topLeft = Offset.Zero,
            size = size,
            style = Stroke(width = borderStroke)
        )

        // Rule-of-thirds grid
        for (i in 1..2) {
            val x = w * i / 3f
            val y = h * i / 3f
            drawLine(colors.gridLine, Offset(x, 0f), Offset(x, h), gridStroke)
            drawLine(colors.gridLine, Offset(0f, y), Offset(w, y), gridStroke)
        }

        // 4 crisp white corner L-brackets
        val bracketColor = colors.textPrimary
        val pad = bracketStroke * 0.5f
        // Top-left
        drawLine(bracketColor, Offset(pad, pad), Offset(arm, pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(pad, pad), Offset(pad, arm), bracketStroke, StrokeCap.Square)
        // Top-right
        drawLine(bracketColor, Offset(w - arm, pad), Offset(w - pad, pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(w - pad, pad), Offset(w - pad, arm), bracketStroke, StrokeCap.Square)
        // Bottom-left
        drawLine(bracketColor, Offset(pad, h - pad), Offset(arm, h - pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(pad, h - arm), Offset(pad, h - pad), bracketStroke, StrokeCap.Square)
        // Bottom-right
        drawLine(bracketColor, Offset(w - arm, h - pad), Offset(w - pad, h - pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(w - pad, h - arm), Offset(w - pad, h - pad), bracketStroke, StrokeCap.Square)
    }
}

@Composable
private fun DarkroomBathProgressPill(bath: ProgressiveBathStatus) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val cardShape = RoundedCornerShape(16.dp)
    val label = if (bath.totalPasses > 0) {
        val msPart = if (bath.lastPassGpuMs > 0f) " · ${"%.0f".format(bath.lastPassGpuMs)} ms" else ""
        "MC ${bath.percent}% · ${bath.passIndex}/${bath.totalPasses}$msPart"
    } else {
        "MC Initializing…"
    }

    Column(
        modifier = Modifier
            .clip(cardShape)
            .background(colors.scrimFrosted)
            .border(0.75.dp, colors.hairlineBorder, cardShape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(colors.accentPrimary)
            )
            Text(
                text = label,
                style = typography.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary
            )
        }
        LinearProgressIndicator(
            progress = { bath.progress01.coerceIn(0f, 1f) },
            modifier = Modifier
                .width(184.dp)
                .height(3.dp)
                .clip(CircleShape),
            color = colors.accentPrimary,
            trackColor = colors.surfaceCapsule
        )
    }
}

/**
 * Compact frosted Telemetry HUD at top-left of the canvas (enabled via `⋮`).
 * Zero royal blue — strictly uses `StrataTheme.colors`.
 */
@Composable
private fun CompactTelemetryHud(
    controls: DarkroomControlsState,
    metadata: NativeDngMetadata?,
    telemetry: TelemetrySummary,
    bathStatus: ProgressiveBathStatus,
    mcNeedsRedevelop: Boolean,
    hasFullResMcCache: Boolean,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val cardShape = RoundedCornerShape(16.dp)

    val headroomValid = !telemetry.thermalHeadroom.isNaN() && telemetry.thermalHeadroom >= 0f
    val thermalColor = when {
        telemetry.thermalStatusCode >= PowerManager.THERMAL_STATUS_SEVERE ||
            (headroomValid && telemetry.thermalHeadroom >= 0.85f) -> colors.thermalHot
        telemetry.thermalStatusCode >= PowerManager.THERMAL_STATUS_LIGHT ||
            (headroomValid && telemetry.thermalHeadroom >= 0.65f) -> colors.thermalWarn
        else -> colors.thermalOk
    }

    val evalCrystals = if (bathStatus.isActive && bathStatus.cumulativeCrystals > 0L) {
        bathStatus.cumulativeCrystals
    } else {
        telemetry.evaluatedCrystals
    }

    Column(
        modifier = Modifier
            .width(232.dp)
            .clip(cardShape)
            .background(colors.scrimFrosted)
            .border(0.75.dp, colors.hairlineBorder, cardShape)
            .clickable(onClick = onDismiss)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = telemetry.gpuName.ifBlank { "Vulkan Compute" },
                style = typography.captionTabular.copy(fontSize = 11.sp),
                color = colors.textPrimary,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (telemetry.pass3CacheHit) "P3 HIT" else telemetry.thermalStatusLabel,
                style = typography.captionTabular.copy(fontSize = 10.5.sp),
                color = if (telemetry.pass3CacheHit) colors.accentPrimary else thermalColor,
                modifier = Modifier.padding(start = 6.dp)
            )
        }

        HorizontalDivider(thickness = 0.75.dp, color = colors.sheetDivider)

        if (metadata != null) {
            val fmt = if (metadata.isLinearRawJxl) "JXL" else "CFA"
            TelemetryHudRow("RAW", "${metadata.width}×${metadata.height} · $fmt")
        }
        if (telemetry.workWidth > 0 && telemetry.workHeight > 0) {
            val scaleTag = when (telemetry.lastRenderScale) {
                RenderScale.FULL_RES -> "Full"
                RenderScale.PROXY_2MP -> "Proxy"
                RenderScale.ROI_TILE_1TO1 -> "ROI"
            }
            TelemetryHudRow("Render", "${telemetry.workWidth}×${telemetry.workHeight} · $scaleTag")
        }

        TelemetryHudRow(
            "GPU Total",
            "${"%.1f".format(telemetry.gpuTotalMs)} ms (${"%.0f".format(telemetry.wallTotalMs)} ms wall)",
            valueColor = colors.accentPrimary
        )
        TelemetryHudRow(
            "Passes",
            "P2 ${"%.1f".format(telemetry.pass2Ms)} · P3 ${"%.1f".format(telemetry.pass3Ms)} · P4 ${"%.1f".format(telemetry.pass4Ms)} ms"
        )

        if (controls.emulsionMode == EmulsionMode.MONTE_CARLO) {
            Spacer(Modifier.height(1.dp))
            val mcTag = when {
                bathStatus.isActive -> "Bath ${bathStatus.percent}%"
                mcNeedsRedevelop -> "Stale"
                hasFullResMcCache -> "Cached"
                else -> "Idle"
            }
            val crystalTag = if (evalCrystals > 0L) " · ${DarkroomMath.formatCrystalCount(evalCrystals)}" else ""
            TelemetryHudRow(
                "Monte Carlo",
                "$mcTag$crystalTag",
                valueColor = if (mcNeedsRedevelop) colors.thermalWarn else colors.textPrimary
            )
        }
    }
}

@Composable
private fun TelemetryHudRow(
    label: String,
    value: String,
    valueColor: Color = StrataTheme.colors.textPrimary
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = typography.caption.copy(fontSize = 10.5.sp),
            color = colors.textSecondary,
            maxLines = 1
        )
        Text(
            text = value,
            style = typography.captionTabular.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
            color = valueColor,
            maxLines = 1
        )
    }
}
