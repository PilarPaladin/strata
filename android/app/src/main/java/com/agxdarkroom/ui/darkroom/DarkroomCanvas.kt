package com.agxdarkroom.ui.darkroom

import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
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

private class NormalizedRectClipShape(
    private val left: Float,
    private val top: Float,
    private val right: Float,
    private val bottom: Float
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        return Outline.Rectangle(
            Rect(
                left = size.width * left.coerceIn(0f, 1f),
                top = size.height * top.coerceIn(0f, 1f),
                right = size.width * right.coerceIn(0f, 1f),
                bottom = size.height * bottom.coerceIn(0f, 1f)
            )
        )
    }
}

private enum class CropDragTarget {
    NONE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    TOP,
    BOTTOM,
    LEFT,
    RIGHT,
    MOVE_INSIDE
}

private const val MAX_CANVAS_ZOOM = 64.0f
private const val MICROSCOPE_CUE_ZOOM = 50.0f
private const val MICROSCOPE_TRIGGER_ZOOM = 60.0f

private fun lerpFloat(start: Float, end: Float, t: Float): Float = start + (end - start) * t.coerceIn(0f, 1f)

/**
 * Dynamic One UI 9 Darkroom Canvas (`Modifier.weight(1f)`):
 * - Edge-to-edge photo preview on pure black (`canvas`) with pinch-to-zoom, pan & long-press RAW peek
 * - Full-Frame "Darkroom Tray Emergence" development animation during Full-Res MC (0%->100%)
 *   with zero raw RGB flashes + 400ms crystallization crossfade into final MC bitmap
 * - Deep-pinch auto-transition to 3D Grain Microscope past 60× centered on zoomed (u, v) region
 * - Split Compare overlay: RAW (left) vs current developed look (right) with draggable vertical divider
 * - Interactive Draggable Crop Overlay: 4 corners, 4 edges, inside-box pan, and aspect-ratio locking
 * - Super-detailed monospace Telemetry HUD at top-left (toggled via `⋮`)
 * - Minimal compact status row beneath the photo (only visible for MC Stale / Developing / Status)
 */
@Composable
fun DarkroomCanvas(
    uiState: DarkroomUiState,
    telemetryFlow: kotlinx.coroutines.flow.StateFlow<TelemetrySummary>,
    bathStatusFlow: kotlinx.coroutines.flow.StateFlow<ProgressiveBathStatus>,
    activeTab: DarkroomToolTab,
    showTelemetryHud: Boolean,
    onDismissTelemetryHud: () -> Unit,
    onRedevelopFullResMc: () -> Unit,
    onCancelMcDevelopment: () -> Unit,
    onRevertEdits: () -> Unit,
    onUpdateSplitPosition: (Float) -> Unit,
    onUpdateCropRect: (left: Float, top: Float, right: Float, bottom: Float) -> Unit,
    onPinchIntoMicroscope: (u: Float, v: Float) -> Unit,
    onRequestNeutralCompare: () -> Unit,
    onImportDngClick: () -> Unit,
    onLoadSyntheticClick: () -> Unit,
    onDismissStatusBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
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
    val bathNegImage = remember(uiState.bathNegBitmap) { uiState.bathNegBitmap?.asImageBitmap() }
    val bathHybridPosImage = remember(uiState.bathHybridPosBitmap) { uiState.bathHybridPosBitmap?.asImageBitmap() }

    // Track 400ms MC completion crystallization crossfade
    var lastCompletionTick by remember { mutableIntStateOf(uiState.mcCompletionTick) }
    var useSlowMcCrossfade by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.mcCompletionTick) {
        if (uiState.mcCompletionTick > lastCompletionTick) {
            lastCompletionTick = uiState.mcCompletionTick
            useSlowMcCrossfade = true
            delay(460L)
            useSlowMcCrossfade = false
        }
    }

    val bathStatus by bathStatusFlow.collectAsState()

    // Smooth GPU-driven progress curve for Darkroom Tray Emergence animation
    val smoothBathProgress by animateFloatAsState(
        targetValue = if (bathStatus.isActive) bathStatus.progress01.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 220, easing = LinearEasing),
        label = "darkroomBathEmergenceProgress"
    )

    // Smooth spring-animated zoom (1.0x..64x) and pan offset in px
    val scaleAnim = remember { Animatable(1f) }
    val offsetXAnim = remember { Animatable(0f) }
    val offsetYAnim = remember { Animatable(0f) }

    var crossedMicroscopeCue by remember { mutableStateOf(false) }
    var triggeredMicroscope by remember { mutableStateOf(false) }
    var isHoldingCompare by remember { mutableStateOf(false) }
    var isDraggingCropHandle by remember { mutableStateOf(false) }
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
        isDraggingCropHandle = false
    }

    // Reset zoom cleanly when entering Crop tab so crop handles align 1:1 with the photo
    LaunchedEffect(activeTab) {
        if (activeTab == DarkroomToolTab.CROP && scaleAnim.value > 1.01f) {
            launch { scaleAnim.animateTo(1f, spring(dampingRatio = 0.88f, stiffness = 420f)) }
            launch { offsetXAnim.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 420f)) }
            launch { offsetYAnim.animateTo(0f, spring(dampingRatio = 0.88f, stiffness = 420f)) }
        }
    }

    val latestHasMeta by rememberUpdatedState(uiState.metadata != null)
    val latestSplitEnabled by rememberUpdatedState(controls.splitScreenEnabled)
    val latestSplitPos by rememberUpdatedState(liveSplitPos)
    val latestOnUpdateSplit by rememberUpdatedState(onUpdateSplitPosition)
    val latestOnPinchMicroscope by rememberUpdatedState(onPinchIntoMicroscope)
    val latestOnRequestNeutral by rememberUpdatedState(onRequestNeutralCompare)
    val latestDraggingCrop by rememberUpdatedState(isDraggingCropHandle)
    val latestBathActive by rememberUpdatedState(bathStatus.isActive)
    val latestInCropTab by rememberUpdatedState(activeTab == DarkroomToolTab.CROP)
    val latestNeutralMissing by rememberUpdatedState(neutralImage == null)
    val latestCropLeft by rememberUpdatedState(controls.cropLeft)
    val latestCropTop by rememberUpdatedState(controls.cropTop)
    val latestCropRight by rememberUpdatedState(controls.cropRight)
    val latestCropBottom by rememberUpdatedState(controls.cropBottom)

    // Smoothly auto-center & refit the active crop rectangle to fill the canvas whenever exiting Crop tab,
    // and smoothly reveal the full uncropped photo again when re-entering Crop tab.
    val cropFitProgress by animateFloatAsState(
        targetValue = if (activeTab != DarkroomToolTab.CROP && controls.hasCustomCropRect) 1f else 0f,
        animationSpec = motion.springMorph(),
        label = "darkroomCropAutoRefit"
    )
    val latestCropFitProgress by rememberUpdatedState(cropFitProgress)

    val straightenRad = Math.toRadians(abs(controls.straightenDegrees).toDouble())
    val straightenAutoScale = if (abs(controls.straightenDegrees) > 0.05f) {
        (cos(straightenRad) + sin(straightenRad)).toFloat().coerceIn(1f, 1.5f)
    } else {
        1f
    }
    val totalRotationDeg = controls.rotateQuarterTurns * 90f + controls.straightenDegrees
    val isQuarterRotated = (controls.rotateQuarterTurns % 2) == 1

    val showTrayEmergence = bathStatus.isActive &&
        bathNegImage != null &&
        bathHybridPosImage != null

    val activeDisplayImage = when {
        controls.isRawPreview && neutralImage != null -> neutralImage
        else -> primaryImage
    }

    val vulkanVersionLabel = remember(context) {
        resolveVulkanVersionLabel(context.packageManager)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas)
    ) {
        // Main Photo Stage (dynamic Modifier.weight(1f) adapts to every phone aspect ratio!)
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
            val unrotW = (rawImgW * fitScale).coerceAtLeast(1f)
            val unrotH = (rawImgH * fitScale).coerceAtLeast(1f)

            val cropWFrac = (controls.cropRight - controls.cropLeft).coerceIn(0.15f, 1f)
            val cropHFrac = (controls.cropBottom - controls.cropTop).coerceIn(0.15f, 1f)
            val cropCx = (controls.cropLeft + controls.cropRight) * 0.5f
            val cropCy = (controls.cropTop + controls.cropBottom) * 0.5f
            val croppedPxW = (fittedW * cropWFrac).coerceAtLeast(1f)
            val croppedPxH = (fittedH * cropHFrac).coerceAtLeast(1f)
            val cropRefitScale = min(boxW / croppedPxW, boxH / croppedPxH).coerceAtLeast(1f)

            val refitScale = lerpFloat(1f, cropRefitScale, cropFitProgress)
            val refitTx = (0.5f - cropCx) * fittedW * refitScale * cropFitProgress
            val refitTy = (0.5f - cropCy) * fittedH * refitScale * cropFitProgress

            val displayedW = lerpFloat(fittedW, croppedPxW * cropRefitScale, cropFitProgress)
            val displayedH = lerpFloat(fittedH, croppedPxH * cropRefitScale, cropFitProgress)

            val latestDisplayedW by rememberUpdatedState(displayedW)
            val latestDisplayedH by rememberUpdatedState(displayedH)
            val latestBoxW by rememberUpdatedState(boxW)
            val latestBoxH by rememberUpdatedState(boxH)

            fun maxPanX(scale: Float): Float = ((latestDisplayedW * scale - latestBoxW) * 0.5f).coerceAtLeast(0f)
            fun maxPanY(scale: Float): Float = ((latestDisplayedH * scale - latestBoxH) * 0.5f).coerceAtLeast(0f)
            val dividerHitHalfWidthPx = with(density) { 32.dp.toPx() }
            val doubleTapSlopPx = with(density) { 48.dp.toPx() }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(dividerHitHalfWidthPx) {
                        val touchSlop = viewConfiguration.touchSlop
                        val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis
                        var lastTapTimeMs = 0L
                        var lastTapPos = Offset.Zero

                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            val downPos = firstDown.position
                            val dividerX = latestBoxW * latestSplitPos
                            var draggingDivider = latestSplitEnabled &&
                                abs(downPos.x - dividerX) <= dividerHitHalfWidthPx
                            var multiTouchSeen = false
                            var movedBeyondSlop = false
                            var lastUpPos = downPos
                            var longPressCancelled = firstDown.isConsumed ||
                                draggingDivider ||
                                !latestHasMeta ||
                                latestBathActive ||
                                latestDraggingCrop
                            var holdingActive = false

                            // Warm neutral RAW bitmap immediately on press if it was evicted (e.g. after zoom preset change)
                            if (!longPressCancelled && latestNeutralMissing) {
                                latestOnRequestNeutral()
                            }

                            val longPressJob: Job? = if (!longPressCancelled) {
                                scope.launch {
                                    delay(220L)
                                    if (!longPressCancelled &&
                                        !multiTouchSeen &&
                                        !draggingDivider &&
                                        !latestDraggingCrop &&
                                        !latestBathActive &&
                                        latestHasMeta
                                    ) {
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
                                    if (pressed.isEmpty()) {
                                        event.changes.firstOrNull()?.let { lastUpPos = it.position }
                                        break
                                    }

                                    if (latestDraggingCrop && pressed.size < 2) {
                                        if (!longPressCancelled) {
                                            longPressCancelled = true
                                            longPressJob?.cancel()
                                        }
                                        if (holdingActive) {
                                            holdingActive = false
                                            isHoldingCompare = false
                                        }
                                        continue
                                    }

                                    if (pressed.size >= 2) {
                                        multiTouchSeen = true
                                        movedBeyondSlop = true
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
                                            if (!latestSplitEnabled && !latestBathActive) {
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
                                                    val rawFocusU = (0.5f - clampedX / (latestDisplayedW * newScale)).coerceIn(0.04f, 0.96f)
                                                    val rawFocusV = (0.5f - clampedY / (latestDisplayedH * newScale)).coerceIn(0.04f, 0.96f)
                                                    val focusU = if (latestCropFitProgress > 0.5f) {
                                                        lerpFloat(latestCropLeft, latestCropRight, rawFocusU).coerceIn(0.04f, 0.96f)
                                                    } else {
                                                        rawFocusU
                                                    }
                                                    val focusV = if (latestCropFitProgress > 0.5f) {
                                                        lerpFloat(latestCropTop, latestCropBottom, rawFocusV).coerceIn(0.04f, 0.96f)
                                                    } else {
                                                        rawFocusV
                                                    }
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
                                        if (change.isConsumed) {
                                            if (!longPressCancelled) {
                                                longPressCancelled = true
                                                longPressJob?.cancel()
                                            }
                                            continue
                                        }
                                        val pan = change.positionChange()
                                        val distFromDown = (change.position - downPos).getDistance()
                                        if (distFromDown > touchSlop) {
                                            movedBeyondSlop = true
                                        }
                                        if (draggingDivider) {
                                            if (abs(pan.x) > 0.01f) {
                                                change.consume()
                                                val next = (latestSplitPos + pan.x / latestBoxW).coerceIn(0.05f, 0.95f)
                                                liveSplitPos = next
                                                latestOnUpdateSplit(next)
                                            }
                                        } else if (holdingActive) {
                                            // Keep RAW compare active cleanly until finger lifts (ignore thumb jitter)
                                            change.consume()
                                        } else {
                                            val cancelThreshold = if (scaleAnim.value > 1.01f) touchSlop else touchSlop * 2.0f
                                            if (!longPressCancelled && distFromDown > cancelThreshold) {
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

                                // Unified double-tap zoom toggle (handled inside the same gesture detector so
                                // no second pointerInput(detectTapGestures) can steal/consume down from long-press!)
                                if (!multiTouchSeen &&
                                    !draggingDivider &&
                                    !holdingActive &&
                                    !movedBeyondSlop &&
                                    !firstDown.isConsumed &&
                                    !latestDraggingCrop &&
                                    !latestInCropTab &&
                                    latestHasMeta
                                ) {
                                    val now = System.currentTimeMillis()
                                    val elapsed = now - lastTapTimeMs
                                    if (elapsed in 40L..doubleTapTimeoutMs &&
                                        (lastUpPos - lastTapPos).getDistance() <= doubleTapSlopPx
                                    ) {
                                        lastTapTimeMs = 0L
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
                                            val cx = lastUpPos.x - latestBoxW * 0.5f
                                            val cy = lastUpPos.y - latestBoxH * 0.5f
                                            val targetX = (-cx * (targetScale - 1f)).coerceIn(-maxPanX(targetScale), maxPanX(targetScale))
                                            val targetY = (-cy * (targetScale - 1f)).coerceIn(-maxPanY(targetScale), maxPanY(targetScale))
                                            scope.launch {
                                                launch { scaleAnim.animateTo(targetScale, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                                launch { offsetXAnim.animateTo(targetX, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                                launch { offsetYAnim.animateTo(targetY, spring(dampingRatio = 0.85f, stiffness = 420f)) }
                                            }
                                        }
                                    } else {
                                        lastTapTimeMs = now
                                        lastTapPos = lastUpPos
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
                    },
                contentAlignment = Alignment.Center
            ) {
                val fittedWDp = with(density) { fittedW.toDp() }
                val fittedHDp = with(density) { fittedH.toDp() }
                val unrotWDp = with(density) { unrotW.toDp() }
                val unrotHDp = with(density) { unrotH.toDp() }

                val flipSignX = if (controls.flipHorizontal) -1f else 1f

                // Level 1: User pinch-to-zoom & pan in screen space
                val userZoomPanModifier = Modifier.graphicsLayer {
                    scaleX = scaleAnim.value
                    scaleY = scaleAnim.value
                    translationX = offsetXAnim.value
                    translationY = offsetYAnim.value
                }

                // No Double-Transform Guardrail (P1 #14): when primaryBitmap was loaded straight
                // from a baked FullResMcCache entry (outside Crop tab), skip Level 2/3 Compose
                // crop/rotate/flip/straighten & vignette overlays so transforms are never doubled.
                val skipOverlayGeometry = uiState.primaryBitmapHasBakedGeometry &&
                    activeTab != DarkroomToolTab.CROP &&
                    !controls.isRawPreview &&
                    !isHoldingCompare &&
                    !controls.splitScreenEnabled

                // Level 2: Crop auto-center/refit & normalized crop clip in screen-aligned frame space
                val cropClipModifier = if (!skipOverlayGeometry && cropFitProgress > 0.01f && controls.hasCustomCropRect) {
                    Modifier.clip(
                        NormalizedRectClipShape(
                            left = controls.cropLeft,
                            top = controls.cropTop,
                            right = controls.cropRight,
                            bottom = controls.cropBottom
                        )
                    )
                } else {
                    Modifier.clipToBounds()
                }
                val cropRefitFrameModifier = if (skipOverlayGeometry) {
                    Modifier.fillMaxSize().clipToBounds()
                } else {
                    Modifier
                        .size(fittedWDp, fittedHDp)
                        .graphicsLayer {
                            scaleX = refitScale
                            scaleY = refitScale
                            translationX = refitTx
                            translationY = refitTy
                        }
                        .then(cropClipModifier)
                }

                // Level 3: Image rotation (90° turns + straighten auto-scale) & horizontal flip
                val photoGeometryModifier = if (skipOverlayGeometry) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .requiredSize(unrotWDp, unrotHDp)
                        .graphicsLayer {
                            scaleX = straightenAutoScale * flipSignX
                            scaleY = straightenAutoScale
                            rotationZ = totalRotationDeg
                        }
                }

                if (showTrayEmergence) {
                    // Full-Frame "Darkroom Tray Emergence" Development Animation (Zero RGB flashes!)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(userZoomPanModifier),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = cropRefitFrameModifier,
                            contentAlignment = Alignment.Center
                        ) {
                            DarkroomTrayEmergenceLayer(
                                negImage = bathNegImage,
                                hybridPosImage = bathHybridPosImage,
                                progress01 = smoothBathProgress,
                                transformModifier = Modifier,
                                modifier = photoGeometryModifier
                            )
                        }
                    }
                } else if (activeDisplayImage != null) {
                    if (controls.splitScreenEnabled && neutralImage != null && primaryImage != null) {
                        // Left side: RAW (clipped in full-canvas boxW space so divider aligns 1:1 at every zoom!)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(LeftHalfFractionClipShape(liveSplitPos)),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(userZoomPanModifier),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = cropRefitFrameModifier,
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        bitmap = neutralImage,
                                        contentDescription = "Original RAW",
                                        contentScale = ContentScale.Fit,
                                        modifier = photoGeometryModifier
                                    )
                                }
                            }
                        }
                        // Right side: Current developed look
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RightHalfFractionClipShape(liveSplitPos)),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(userZoomPanModifier),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = cropRefitFrameModifier,
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        bitmap = primaryImage,
                                        contentDescription = "Developed Film Look",
                                        contentScale = ContentScale.Fit,
                                        modifier = photoGeometryModifier
                                    )
                                }
                            }
                        }
                    } else {
                        // Full-canvas zoom/pan container -> auto-centered crop frame -> photo geometry
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(userZoomPanModifier),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = cropRefitFrameModifier,
                                contentAlignment = Alignment.Center
                            ) {
                                // 400ms crystallization crossfade when Full-Res MC finishes; crisp 130ms for live edits
                                Crossfade(
                                    targetState = activeDisplayImage,
                                    animationSpec = tween(durationMillis = if (useSlowMcCrossfade) 400 else 130),
                                    label = "darkroomFrameCrossfade"
                                ) { img ->
                                    Image(
                                        bitmap = img,
                                        contentDescription = "Developed Film Negative",
                                        contentScale = ContentScale.Fit,
                                        modifier = photoGeometryModifier
                                    )
                                }

                                // Richer (+50% boosted) live optical vignette overlay centered on the active crop
                                if (!skipOverlayGeometry && controls.vignetteStrength > 0.005f && !controls.isRawPreview && !isHoldingCompare) {
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        val boosted = (controls.vignetteStrength * 1.5f).coerceIn(0f, 1.5f)
                                        val outerAlpha = (0.94f * (boosted / 1.5f).pow(0.75f)).coerceIn(0f, 0.94f)
                                        val midAlpha = (0.42f * (boosted / 1.5f).pow(0.85f)).coerceIn(0f, 0.48f)
                                        val vigL = if (cropFitProgress > 0.01f) size.width * controls.cropLeft else 0f
                                        val vigT = if (cropFitProgress > 0.01f) size.height * controls.cropTop else 0f
                                        val vigW = if (cropFitProgress > 0.01f) size.width * cropWFrac else size.width
                                        val vigH = if (cropFitProgress > 0.01f) size.height * cropHFrac else size.height
                                        val radius = maxOf(vigW, vigH) * 0.65f
                                        drawRect(
                                            brush = Brush.radialGradient(
                                                colorStops = arrayOf(
                                                    0.0f to Color.Transparent,
                                                    0.34f to Color.Transparent,
                                                    0.72f to colors.canvas.copy(alpha = midAlpha),
                                                    1.0f to colors.canvas.copy(alpha = outerAlpha)
                                                ),
                                                center = Offset(vigL + vigW * 0.5f, vigT + vigH * 0.5f),
                                                radius = radius.coerceAtLeast(1f)
                                            ),
                                            topLeft = Offset(vigL, vigT),
                                            size = Size(vigW, vigH)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Split Compare draggable divider overlay (RAW left vs Developed right)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = controls.splitScreenEnabled && !isHoldingCompare && !showTrayEmergence,
                        enter = fadeIn(motion.fastTween()),
                        exit = fadeOut(motion.exitTween()),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        SplitCompareDividerOverlay(splitPosition = liveSplitPos)
                    }

                    // Full-canvas Interactive Draggable Crop Overlay (exact fitted photo bounds inside boxW x boxH,
                    // zero size clamping, 100% accurate 4-corner, 4-edge, and inside-box drag!)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = activeTab == DarkroomToolTab.CROP && !isHoldingCompare && !showTrayEmergence,
                        enter = fadeIn(motion.fastTween()),
                        exit = fadeOut(motion.exitTween()),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val lockedPixelAspect: Float? = when (controls.cropAspect) {
                            DarkroomCropAspect.FREE -> null
                            DarkroomCropAspect.ORIGINAL -> fittedW / fittedH
                            else -> {
                                val preset = controls.cropAspect.preset
                                if (preset == null) null
                                else if (fittedW >= fittedH) preset.ratioLong / preset.ratioShort
                                else preset.ratioShort / preset.ratioLong
                            }
                        }
                        val photoLeftPx = (boxW - fittedW) * 0.5f
                        val photoTopPx = (boxH - fittedH) * 0.5f
                        InteractiveCropOverlay(
                            photoLeftPx = photoLeftPx,
                            photoTopPx = photoTopPx,
                            photoWidthPx = fittedW,
                            photoHeightPx = fittedH,
                            cropLeft = controls.cropLeft,
                            cropTop = controls.cropTop,
                            cropRight = controls.cropRight,
                            cropBottom = controls.cropBottom,
                            lockedPixelAspect = lockedPixelAspect,
                            onCropRectChange = onUpdateCropRect,
                            onDraggingChange = { dragging -> isDraggingCropHandle = dragging },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Long-Press Original RAW Compare overlay (instant 80ms fade, zero gesture conflict)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isHoldingCompare && neutralImage != null && !showTrayEmergence,
                        enter = fadeIn(tween(80)),
                        exit = fadeOut(tween(80)),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (neutralImage != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(colors.canvas)
                                    .then(userZoomPanModifier),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = cropRefitFrameModifier,
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        bitmap = neutralImage,
                                        contentDescription = "Original RAW",
                                        contentScale = ContentScale.Fit,
                                        modifier = photoGeometryModifier
                                    )
                                }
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

                // Loading / Exporting compact centered capsule (non-bath)
                if (uiState.isLoadingDng || (uiState.isExporting && !bathStatus.isActive)) {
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

                // Compact Native-Typography Telemetry HUD at top-left (toggled via ⋮)
                androidx.compose.animation.AnimatedVisibility(
                    visible = showTelemetryHud,
                    enter = fadeIn(motion.fastTween()),
                    exit = fadeOut(motion.exitTween()),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                ) {
                    val liveTelemetry by telemetryFlow.collectAsState()
                    CompactDetailedTelemetryHud(
                        controls = controls,
                        metadata = uiState.metadata,
                        telemetry = liveTelemetry,
                        bathStatus = bathStatus,
                        mcNeedsRedevelop = uiState.mcNeedsRedevelop,
                        hasFullResMcCache = uiState.hasFullResMcCache,
                        vulkanVersionLabel = vulkanVersionLabel,
                        onDismiss = onDismissTelemetryHud
                    )
                }
            }
        }

        // Minimal Compact Action Strip Directly Beneath Photo:
        // - Developing: centered `Developing · {percent}%` + cancel `×`
        // - Idle: left = `Develop MC` (when MC stale) or status banner; right = `Revert` button
        val showMcStale = uiState.metadata != null &&
            controls.emulsionMode == EmulsionMode.MONTE_CARLO &&
            uiState.mcNeedsRedevelop &&
            !bathStatus.isActive &&
            !uiState.isLoadingDng &&
            !uiState.isExporting
        val showDevelopingPill = bathStatus.isActive
        val banner = uiState.statusBanner
        val showBannerPill = !banner.isNullOrBlank() &&
            !uiState.isLoadingDng &&
            !bathStatus.isActive &&
            !uiState.isExporting &&
            !showMcStale

        if (uiState.metadata != null || showDevelopingPill || showBannerPill) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                if (showDevelopingPill) {
                    // Sleek compact One UI developing pill with smooth filling accentPrimary progress bar + cancel ×
                    val pillShape = RoundedCornerShape(18.dp)
                    Column(
                        modifier = Modifier
                            .width(204.dp)
                            .clip(pillShape)
                            .background(colors.surfaceCapsule)
                            .border(0.75.dp, colors.hairlineBorder, pillShape)
                            .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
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
                                    text = "Developing · ${bathStatus.percent}%",
                                    style = typography.captionTabular.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = colors.textPrimary,
                                    maxLines = 1
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceActive)
                                    .strataPressable(pressedScale = 0.88f, onClick = onCancelMcDevelopment),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_strata_close),
                                    contentDescription = "Cancel development",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }

                        // Smoothly filling rounded progress track
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 4.dp)
                                .height(3.5.dp)
                                .clip(CircleShape)
                                .background(colors.surfaceActive)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(smoothBathProgress.coerceIn(0.02f, 1f))
                                    .height(3.5.dp)
                                    .clip(CircleShape)
                                    .background(colors.accentPrimary)
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left slot: MC Stale pill OR subtle status banner
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            when {
                                showMcStale -> {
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

                                showBannerPill -> {
                                    Box(
                                        modifier = Modifier
                                            .clip(shapes.capsule)
                                            .background(colors.surfaceCapsule)
                                            .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                                            .clickable(onClick = onDismissStatusBanner)
                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = banner,
                                            style = typography.captionTabular.copy(fontSize = 11.sp),
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        // Right slot: Revert button (reverts all edits while keeping shot film stock & lens)
                        if (uiState.metadata != null) {
                            Row(
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .height(32.dp)
                                    .clip(shapes.capsule)
                                    .background(colors.surfaceCapsule)
                                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                                    .strataPressable(pressedScale = 0.94f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onRevertEdits()
                                    }
                                    .padding(horizontal = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_strata_revert),
                                    contentDescription = "Revert edits",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Revert",
                                    style = typography.captionTabular.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = colors.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Full-Frame "Darkroom Tray Emergence" Development Animation driven directly by real Vulkan
 * chunk progress (0.0f -> 1.0f):
 * - 0%  -> 25%: Dim orange-mask NEG with soft optical blur (paper entering developer tray)
 * - 25% -> 85%: Organic full-frame density & inversion from NEG into Hybrid POS with gradual
 *               saturation ramp and shadow/midtone emergence (zero raw RGB flashes)
 * - 85% -> 100%: Fixer & crystallize, clearing remaining subtle blur into locked Hybrid POS
 */
@Composable
private fun DarkroomTrayEmergenceLayer(
    negImage: ImageBitmap,
    hybridPosImage: ImageBitmap,
    progress01: Float,
    transformModifier: Modifier,
    modifier: Modifier = Modifier
) {
    val p = progress01.coerceIn(0f, 1f)

    val blurDp: Float
    val negAlpha: Float
    val posAlpha: Float
    val posSaturation: Float
    val posContrast: Float
    val posLift: Float

    when {
        p < 0.25f -> {
            val t = (p / 0.25f).coerceIn(0f, 1f)
            val s = t * t * (3f - 2f * t)
            blurDp = lerpFloat(9.5f, 5.5f, s)
            negAlpha = lerpFloat(0.55f, 0.90f, s)
            posAlpha = 0f
            posSaturation = 0.30f
            posContrast = 0.85f
            posLift = -20f
        }
        p < 0.85f -> {
            val t = ((p - 0.25f) / 0.60f).coerceIn(0f, 1f)
            val s = t * t * (3f - 2f * t)
            blurDp = lerpFloat(5.5f, 1.6f, s)
            negAlpha = (1f - s) * 0.90f
            posAlpha = s
            posSaturation = lerpFloat(0.32f, 0.94f, s)
            posContrast = lerpFloat(0.86f, 0.99f, s)
            posLift = lerpFloat(-18f, -2f, s)
        }
        else -> {
            val t = ((p - 0.85f) / 0.15f).coerceIn(0f, 1f)
            val s = t * t * (3f - 2f * t)
            blurDp = lerpFloat(1.6f, 0f, s)
            negAlpha = 0f
            posAlpha = 1f
            posSaturation = lerpFloat(0.94f, 1.0f, s)
            posContrast = lerpFloat(0.99f, 1.0f, s)
            posLift = lerpFloat(-2f, 0f, s)
        }
    }

    val posColorFilter = remember(posSaturation, posContrast, posLift) {
        if (posSaturation >= 0.998f && posContrast >= 0.998f && abs(posLift) < 0.2f) {
            null
        } else {
            val satMat = ColorMatrix().apply { setToSaturation(posSaturation) }
            val tOff = 128f * (1f - posContrast) + posLift
            val toneMat = ColorMatrix(
                floatArrayOf(
                    posContrast, 0f, 0f, 0f, tOff,
                    0f, posContrast, 0f, 0f, tOff,
                    0f, 0f, posContrast, 0f, tOff,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            toneMat.timesAssign(satMat)
            ColorFilter.colorMatrix(toneMat)
        }
    }

    val blurMod = if (blurDp > 0.15f) Modifier.blur(blurDp.dp) else Modifier

    Box(
        modifier = modifier.then(blurMod),
        contentAlignment = Alignment.Center
    ) {
        if (negAlpha > 0.005f) {
            Image(
                bitmap = negImage,
                contentDescription = "Developing Negative",
                contentScale = ContentScale.Fit,
                alpha = negAlpha,
                modifier = Modifier
                    .fillMaxSize()
                    .then(transformModifier)
            )
        }
        if (posAlpha > 0.005f) {
            Image(
                bitmap = hybridPosImage,
                contentDescription = "Emerging Positive",
                contentScale = ContentScale.Fit,
                alpha = posAlpha,
                colorFilter = posColorFilter,
                modifier = Modifier
                    .fillMaxSize()
                    .then(transformModifier)
            )
        }
    }
}

/**
 * Full-canvas Interactive One UI 9 Crop Overlay positioned directly in canvas coordinates
 * around `[photoLeftPx..photoLeftPx+photoWidthPx, photoTopPx..photoTopPx+photoHeightPx]`:
 * - Zero Compose size clamping (even when the photo fills 100% of screen width or height!)
 * - Drag any of the 4 corner brackets or 4 mid-edge bars to resize smoothly 1:1
 * - Locks strictly to [lockedPixelAspect] when a fixed aspect ratio is selected; unconstrained when null (Free)
 * - Drag inside the crop box to reposition/pan within the photo bounds without leaving the image
 * - Consumes corner/edge touches immediately so parent gestures never steal handle drags
 */
@Composable
private fun InteractiveCropOverlay(
    photoLeftPx: Float,
    photoTopPx: Float,
    photoWidthPx: Float,
    photoHeightPx: Float,
    cropLeft: Float,
    cropTop: Float,
    cropRight: Float,
    cropBottom: Float,
    lockedPixelAspect: Float?,
    onCropRectChange: (Float, Float, Float, Float) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val density = LocalDensity.current
    val cornerHitPx = with(density) { 36.dp.toPx() }
    val edgeHitPx = with(density) { 26.dp.toPx() }

    val latestPhotoL by rememberUpdatedState(photoLeftPx)
    val latestPhotoT by rememberUpdatedState(photoTopPx)
    val latestPhotoW by rememberUpdatedState(photoWidthPx.coerceAtLeast(1f))
    val latestPhotoH by rememberUpdatedState(photoHeightPx.coerceAtLeast(1f))
    val latestL by rememberUpdatedState(cropLeft)
    val latestT by rememberUpdatedState(cropTop)
    val latestR by rememberUpdatedState(cropRight)
    val latestB by rememberUpdatedState(cropBottom)
    val latestAspect by rememberUpdatedState(lockedPixelAspect)
    val latestOnChange by rememberUpdatedState(onCropRectChange)
    val latestOnDragState by rememberUpdatedState(onDraggingChange)

    Canvas(
        modifier = modifier.pointerInput(cornerHitPx, edgeHitPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val pL = latestPhotoL
                val pT = latestPhotoT
                val w = latestPhotoW
                val h = latestPhotoH
                val minW = (w * 0.16f).coerceAtLeast(40f)
                val minH = (h * 0.16f).coerceAtLeast(40f)

                val lPx0 = latestL * w
                val tPx0 = latestT * h
                val rPx0 = latestR * w
                val bPx0 = latestB * h
                // Convert canvas coordinates into exact photo-local coordinates (0..w, 0..h)
                val px = down.position.x - pL
                val py = down.position.y - pT

                val canMoveInside = (rPx0 - lPx0) < (w - 1.5f) || (bPx0 - tPx0) < (h - 1.5f)
                val target = when {
                    hypot(px - lPx0, py - tPx0) <= cornerHitPx -> CropDragTarget.TOP_LEFT
                    hypot(px - rPx0, py - tPx0) <= cornerHitPx -> CropDragTarget.TOP_RIGHT
                    hypot(px - lPx0, py - bPx0) <= cornerHitPx -> CropDragTarget.BOTTOM_LEFT
                    hypot(px - rPx0, py - bPx0) <= cornerHitPx -> CropDragTarget.BOTTOM_RIGHT
                    abs(py - tPx0) <= edgeHitPx && px in (lPx0 - edgeHitPx)..(rPx0 + edgeHitPx) -> CropDragTarget.TOP
                    abs(py - bPx0) <= edgeHitPx && px in (lPx0 - edgeHitPx)..(rPx0 + edgeHitPx) -> CropDragTarget.BOTTOM
                    abs(px - lPx0) <= edgeHitPx && py in (tPx0 - edgeHitPx)..(bPx0 + edgeHitPx) -> CropDragTarget.LEFT
                    abs(px - rPx0) <= edgeHitPx && py in (tPx0 - edgeHitPx)..(bPx0 + edgeHitPx) -> CropDragTarget.RIGHT
                    canMoveInside && px in lPx0..rPx0 && py in tPx0..bPx0 -> CropDragTarget.MOVE_INSIDE
                    else -> CropDragTarget.NONE
                }

                if (target == CropDragTarget.NONE) return@awaitEachGesture

                // Consume down immediately for BOTH handles and inside-box pan so the parent canvas
                // never steals the gesture or fires long-press compare mid-drag!
                val pointerId = down.id
                down.consume()
                latestOnDragState(true)

                var accDx = 0f
                var accDy = 0f

                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty() || pressed.size >= 2) break
                        val change = pressed.firstOrNull { it.id == pointerId } ?: break
                        val delta = change.positionChange()
                        accDx += delta.x
                        accDy += delta.y

                        change.consume()
                        val aspect = latestAspect
                        var newL = lPx0
                        var newT = tPx0
                        var newR = rPx0
                        var newB = bPx0

                        if (target == CropDragTarget.MOVE_INSIDE) {
                            val boxW = rPx0 - lPx0
                            val boxH = bPx0 - tPx0
                            newL = (lPx0 + accDx).coerceIn(0f, w - boxW)
                            newT = (tPx0 + accDy).coerceIn(0f, h - boxH)
                            newR = newL + boxW
                            newB = newT + boxH
                        } else if (aspect == null) {
                            // Unconstrained Free crop — direct 1:1 tracking from initial rect + total drag
                            when (target) {
                                CropDragTarget.TOP_LEFT -> {
                                    newL = (lPx0 + accDx).coerceIn(0f, rPx0 - minW)
                                    newT = (tPx0 + accDy).coerceIn(0f, bPx0 - minH)
                                }
                                CropDragTarget.TOP_RIGHT -> {
                                    newR = (rPx0 + accDx).coerceIn(lPx0 + minW, w)
                                    newT = (tPx0 + accDy).coerceIn(0f, bPx0 - minH)
                                }
                                CropDragTarget.BOTTOM_LEFT -> {
                                    newL = (lPx0 + accDx).coerceIn(0f, rPx0 - minW)
                                    newB = (bPx0 + accDy).coerceIn(tPx0 + minH, h)
                                }
                                CropDragTarget.BOTTOM_RIGHT -> {
                                    newR = (rPx0 + accDx).coerceIn(lPx0 + minW, w)
                                    newB = (bPx0 + accDy).coerceIn(tPx0 + minH, h)
                                }
                                CropDragTarget.TOP -> newT = (tPx0 + accDy).coerceIn(0f, bPx0 - minH)
                                CropDragTarget.BOTTOM -> newB = (bPx0 + accDy).coerceIn(tPx0 + minH, h)
                                CropDragTarget.LEFT -> newL = (lPx0 + accDx).coerceIn(0f, rPx0 - minW)
                                CropDragTarget.RIGHT -> newR = (rPx0 + accDx).coerceIn(lPx0 + minW, w)
                                else -> Unit
                            }
                        } else {
                            // Aspect-ratio locked resize
                            val minLockedW = maxOf(minW, minH * aspect)
                            when (target) {
                                CropDragTarget.TOP_LEFT -> {
                                    val ax = rPx0
                                    val ay = bPx0
                                    val maxW = min(ax, ay * aspect)
                                    val candW = maxOf(ax - (lPx0 + accDx), (ay - (tPx0 + accDy)) * aspect)
                                    val clampedW = candW.coerceIn(minLockedW, maxW.coerceAtLeast(minLockedW))
                                    val clampedH = clampedW / aspect
                                    newL = (ax - clampedW).coerceAtLeast(0f)
                                    newT = (ay - clampedH).coerceAtLeast(0f)
                                }
                                CropDragTarget.TOP_RIGHT -> {
                                    val ax = lPx0
                                    val ay = bPx0
                                    val maxW = min(w - ax, ay * aspect)
                                    val candW = maxOf((rPx0 + accDx) - ax, (ay - (tPx0 + accDy)) * aspect)
                                    val clampedW = candW.coerceIn(minLockedW, maxW.coerceAtLeast(minLockedW))
                                    val clampedH = clampedW / aspect
                                    newR = (ax + clampedW).coerceAtMost(w)
                                    newT = (ay - clampedH).coerceAtLeast(0f)
                                }
                                CropDragTarget.BOTTOM_LEFT -> {
                                    val ax = rPx0
                                    val ay = tPx0
                                    val maxW = min(ax, (h - ay) * aspect)
                                    val candW = maxOf(ax - (lPx0 + accDx), ((bPx0 + accDy) - ay) * aspect)
                                    val clampedW = candW.coerceIn(minLockedW, maxW.coerceAtLeast(minLockedW))
                                    val clampedH = clampedW / aspect
                                    newL = (ax - clampedW).coerceAtLeast(0f)
                                    newB = (ay + clampedH).coerceAtMost(h)
                                }
                                CropDragTarget.BOTTOM_RIGHT -> {
                                    val ax = lPx0
                                    val ay = tPx0
                                    val maxW = min(w - ax, (h - ay) * aspect)
                                    val candW = maxOf((rPx0 + accDx) - ax, ((bPx0 + accDy) - ay) * aspect)
                                    val clampedW = candW.coerceIn(minLockedW, maxW.coerceAtLeast(minLockedW))
                                    val clampedH = clampedW / aspect
                                    newR = (ax + clampedW).coerceAtMost(w)
                                    newB = (ay + clampedH).coerceAtMost(h)
                                }
                                CropDragTarget.LEFT -> {
                                    val ax = rPx0
                                    val cy = (tPx0 + bPx0) * 0.5f
                                    val maxW = min(ax, h * aspect)
                                    val clampedW = (ax - (lPx0 + accDx)).coerceIn(minLockedW, maxW.coerceAtLeast(minLockedW))
                                    val clampedH = clampedW / aspect
                                    newL = (ax - clampedW).coerceAtLeast(0f)
                                    newT = (cy - clampedH * 0.5f).coerceIn(0f, (h - clampedH).coerceAtLeast(0f))
                                    newB = (newT + clampedH).coerceAtMost(h)
                                }
                                CropDragTarget.RIGHT -> {
                                    val ax = lPx0
                                    val cy = (tPx0 + bPx0) * 0.5f
                                    val maxW = min(w - ax, h * aspect)
                                    val clampedW = ((rPx0 + accDx) - ax).coerceIn(minLockedW, maxW.coerceAtLeast(minLockedW))
                                    val clampedH = clampedW / aspect
                                    newR = (ax + clampedW).coerceAtMost(w)
                                    newT = (cy - clampedH * 0.5f).coerceIn(0f, (h - clampedH).coerceAtLeast(0f))
                                    newB = (newT + clampedH).coerceAtMost(h)
                                }
                                CropDragTarget.TOP -> {
                                    val ay = bPx0
                                    val cx = (lPx0 + rPx0) * 0.5f
                                    val maxH = min(ay, w / aspect)
                                    val minLockedH = minLockedW / aspect
                                    val clampedH = (ay - (tPx0 + accDy)).coerceIn(minLockedH, maxH.coerceAtLeast(minLockedH))
                                    val clampedW = clampedH * aspect
                                    newT = (ay - clampedH).coerceAtLeast(0f)
                                    newL = (cx - clampedW * 0.5f).coerceIn(0f, (w - clampedW).coerceAtLeast(0f))
                                    newR = (newL + clampedW).coerceAtMost(w)
                                }
                                CropDragTarget.BOTTOM -> {
                                    val ay = tPx0
                                    val cx = (lPx0 + rPx0) * 0.5f
                                    val maxH = min(h - ay, w / aspect)
                                    val minLockedH = minLockedW / aspect
                                    val clampedH = ((bPx0 + accDy) - ay).coerceIn(minLockedH, maxH.coerceAtLeast(minLockedH))
                                    val clampedW = clampedH * aspect
                                    newB = (ay + clampedH).coerceAtMost(h)
                                    newL = (cx - clampedW * 0.5f).coerceIn(0f, (w - clampedW).coerceAtLeast(0f))
                                    newR = (newL + clampedW).coerceAtMost(w)
                                }
                                else -> Unit
                            }
                        }

                        latestOnChange(newL / w, newT / h, newR / w, newB / h)
                    }
                } finally {
                    latestOnDragState(false)
                }
            }
        }
    ) {
        val photoL = photoLeftPx
        val photoT = photoTopPx
        val w = photoWidthPx.coerceAtLeast(1f)
        val h = photoHeightPx.coerceAtLeast(1f)
        val photoR = photoL + w
        val photoB = photoT + h

        val l = photoL + cropLeft.coerceIn(0f, 1f) * w
        val t = photoT + cropTop.coerceIn(0f, 1f) * h
        val r = photoL + cropRight.coerceIn(0f, 1f) * w
        val b = photoT + cropBottom.coerceIn(0f, 1f) * h
        val cw = (r - l).coerceAtLeast(1f)
        val ch = (b - t).coerceAtLeast(1f)

        // Semi-transparent dark scrim strictly over cropped-out areas of the photo
        val scrimColor = colors.canvas.copy(alpha = 0.58f)
        if (t > photoT) drawRect(scrimColor, Offset(photoL, photoT), Size(w, t - photoT))
        if (b < photoB) drawRect(scrimColor, Offset(photoL, b), Size(w, photoB - b))
        if (l > photoL) drawRect(scrimColor, Offset(photoL, t), Size(l - photoL, ch))
        if (r < photoR) drawRect(scrimColor, Offset(r, t), Size(photoR - r, ch))

        val gridStroke = 0.85.dp.toPx()
        val borderStroke = 1.dp.toPx()
        val bracketStroke = 3.dp.toPx()
        val edgeBarLen = min(22.dp.toPx(), min(cw, ch) * 0.22f)
        val arm = min(22.dp.toPx(), min(cw, ch) * 0.22f)

        // Outer crop rectangle border
        drawRect(
            color = colors.textPrimary.copy(alpha = 0.78f),
            topLeft = Offset(l, t),
            size = Size(cw, ch),
            style = Stroke(width = borderStroke)
        )

        // Rule-of-thirds 3x3 grid inside crop rectangle
        for (i in 1..2) {
            val gx = l + cw * i / 3f
            val gy = t + ch * i / 3f
            drawLine(colors.gridLine, Offset(gx, t), Offset(gx, b), gridStroke)
            drawLine(colors.gridLine, Offset(l, gy), Offset(r, gy), gridStroke)
        }

        // 4 crisp white corner L-brackets
        val bracketColor = colors.textPrimary
        val pad = bracketStroke * 0.5f
        // Top-Left
        drawLine(bracketColor, Offset(l + pad, t + pad), Offset(l + arm, t + pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(l + pad, t + pad), Offset(l + pad, t + arm), bracketStroke, StrokeCap.Square)
        // Top-Right
        drawLine(bracketColor, Offset(r - arm, t + pad), Offset(r - pad, t + pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(r - pad, t + pad), Offset(r - pad, t + arm), bracketStroke, StrokeCap.Square)
        // Bottom-Left
        drawLine(bracketColor, Offset(l + pad, b - pad), Offset(l + arm, b - pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(l + pad, b - arm), Offset(l + pad, b - pad), bracketStroke, StrokeCap.Square)
        // Bottom-Right
        drawLine(bracketColor, Offset(r - arm, b - pad), Offset(r - pad, b - pad), bracketStroke, StrokeCap.Square)
        drawLine(bracketColor, Offset(r - pad, b - arm), Offset(r - pad, b - pad), bracketStroke, StrokeCap.Square)

        // 4 crisp mid-edge drag handle bars (Top, Bottom, Left, Right)
        val midX = (l + r) * 0.5f
        val midY = (t + b) * 0.5f
        val halfBar = edgeBarLen * 0.5f
        drawLine(bracketColor, Offset(midX - halfBar, t + pad), Offset(midX + halfBar, t + pad), bracketStroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(midX - halfBar, b - pad), Offset(midX + halfBar, b - pad), bracketStroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(l + pad, midY - halfBar), Offset(l + pad, midY + halfBar), bracketStroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(r - pad, midY - halfBar), Offset(r - pad, midY + halfBar), bracketStroke, StrokeCap.Round)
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

private fun resolveVulkanVersionLabel(pm: PackageManager): String {
    val ver = runCatching {
        pm.systemAvailableFeatures
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            ?.version ?: 0
    }.getOrDefault(0)
    if (ver > 0) {
        val major = (ver shr 22) and 0x3FF
        val minor = (ver shr 12) and 0x3FF
        val patch = ver and 0xFFF
        return "Vulkan $major.$minor.$patch · SPIR-V 1.3"
    }
    return "Vulkan 1.1+ · SPIR-V 1.3"
}

/**
 * Balanced, readable One UI 9 Telemetry HUD using Strata's regular SansSerif typography (`tnum`):
 * packs full Device/GPU/Vulkan info, Input DNG + EXIF, Active Crop & Work resolution, Pass 3 cache
 * & crystal stats, paired 2-column per-pass VkQuery breakdown, totals/submits, thermal & JVM heap
 * without taking over the photo stage.
 */
@Composable
private fun CompactDetailedTelemetryHud(
    controls: DarkroomControlsState,
    metadata: NativeDngMetadata?,
    telemetry: TelemetrySummary,
    bathStatus: ProgressiveBathStatus,
    mcNeedsRedevelop: Boolean,
    hasFullResMcCache: Boolean,
    vulkanVersionLabel: String,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val cardShape = RoundedCornerShape(16.dp)

    val deviceLabel = remember {
        val mfg = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        when {
            mfg.isBlank() -> model.ifBlank { "Android" }
            model.startsWith(mfg, ignoreCase = true) -> model
            else -> "${mfg.replaceFirstChar { it.uppercase() }} $model"
        }
    }
    val gpuShort = remember(telemetry.gpuName) {
        telemetry.gpuName
            .replace("Qualcomm ", "")
            .replace("(TM) ", "")
            .ifBlank { "Vulkan GPU" }
    }

    val headroomValid = !telemetry.thermalHeadroom.isNaN() && telemetry.thermalHeadroom >= 0f
    val thermalColor = when {
        telemetry.thermalStatusCode >= PowerManager.THERMAL_STATUS_SEVERE ||
            (headroomValid && telemetry.thermalHeadroom >= 0.85f) -> colors.thermalHot
        telemetry.thermalStatusCode >= PowerManager.THERMAL_STATUS_LIGHT ||
            (headroomValid && telemetry.thermalHeadroom >= 0.65f) -> colors.thermalWarn
        else -> colors.thermalOk
    }
    val headroomStr = if (headroomValid) " (${(telemetry.thermalHeadroom * 100f).roundToInt()}%)" else ""

    val evalCrystals = if (bathStatus.isActive && bathStatus.cumulativeCrystals > 0L) {
        bathStatus.cumulativeCrystals
    } else if (telemetry.evaluatedCrystals > 0L) {
        telemetry.evaluatedCrystals
    } else {
        telemetry.totalUniqueCrystals
    }

    val modeTag = if (controls.emulsionMode == EmulsionMode.MONTE_CARLO) {
        when {
            bathStatus.isActive -> "Full-Res MC (${bathStatus.percent}%)"
            mcNeedsRedevelop -> "MC Stale (Proxy)"
            hasFullResMcCache -> "Full-Res MC"
            else -> "Full-Res MC"
        }
    } else {
        "Hybrid Proxy"
    }

    Column(
        modifier = Modifier
            .width(264.dp)
            .clip(cardShape)
            .background(colors.scrimFrosted)
            .border(0.75.dp, colors.hairlineBorder, cardShape)
            .clickable(onClick = onDismiss)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.5.dp)
    ) {
        // Section 1: Device, GPU & Vulkan API
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = deviceLabel,
                style = typography.captionTabular.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = modeTag,
                style = typography.captionTabular.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                color = if (controls.emulsionMode == EmulsionMode.MONTE_CARLO) colors.accentPrimary else colors.textSecondary,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        TelemetryCompactRow(
            left = gpuShort,
            leftColor = colors.accentPrimary,
            right = vulkanVersionLabel
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = colors.sheetDivider
        )

        // Section 2: Input DNG, EXIF, Crop, Work & Cache/Crystals
        if (metadata != null) {
            val fmt = when {
                metadata.isLinearRawJxl -> "JXL"
                metadata.photometric == 32803 -> "CFA"
                else -> "DNG"
            }
            val gmTag = if (metadata.gainMapCount > 0) " · ${metadata.gainMapCount} GM" else ""
            TelemetryCompactRow(
                left = "Input DNG",
                right = "${metadata.width}×${metadata.height} · $fmt$gmTag",
                rightColor = colors.textPrimary
            )
            val exifParts = buildList {
                if (metadata.iso > 0) add("ISO ${metadata.iso}")
                val exp = DarkroomMath.formatExposureTime(metadata.exposureTimeSec)
                if (exp.isNotBlank()) add(exp)
                if (metadata.fNumber > 0f) add("f/${"%.1f".format(metadata.fNumber)}")
            }
            if (exifParts.isNotEmpty()) {
                TelemetryCompactRow(
                    left = "Capture",
                    right = exifParts.joinToString(" · ")
                )
            }
        }

        if (telemetry.cropWidth > 0 && telemetry.cropHeight > 0) {
            val cropMp = DarkroomMath.formatMegapixels(telemetry.cropWidth, telemetry.cropHeight)
            TelemetryCompactRow(
                left = "Active Crop",
                right = "${telemetry.cropWidth}×${telemetry.cropHeight} ($cropMp)",
                rightColor = colors.textPrimary
            )
        }

        if (telemetry.workWidth > 0 && telemetry.workHeight > 0) {
            val workMp = DarkroomMath.formatMegapixels(telemetry.workWidth, telemetry.workHeight)
            val scaleTag = when (telemetry.lastRenderScale) {
                RenderScale.FULL_RES -> "Full"
                RenderScale.PROXY_2MP -> "Proxy"
                RenderScale.ROI_TILE_1TO1 -> "ROI"
            }
            TelemetryCompactRow(
                left = "Render",
                right = "${telemetry.workWidth}×${telemetry.workHeight} · $workMp $scaleTag"
            )
        }

        TelemetryCompactRow(
            left = "Pass 3 Cache",
            right = if (telemetry.pass3CacheHit) "HIT (0 ms)" else "MISS",
            rightColor = if (telemetry.pass3CacheHit) colors.thermalOk else colors.textSecondary
        )

        if (evalCrystals > 0L) {
            TelemetryCompactRow(
                left = "Crystals",
                right = "${DarkroomMath.formatCrystalCount(evalCrystals)} evaluated",
                rightColor = colors.accentPrimary
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = colors.sheetDivider
        )

        // Section 3: Readable 2-Column Per-Pass GPU Breakdown (VkQuery ms)
        val hasTimed = telemetry.wallTotalMs > 0f || telemetry.gpuTotalMs > 0f
        val p1Str = if (hasTimed && telemetry.pass1Ms == 0f) "0.00 ms" else "${"%.2f".format(telemetry.pass1Ms)} ms"
        val p15Str = if (telemetry.lensBypassed) "Bypass" else "${"%.2f".format(telemetry.pass1_5Ms)} ms"
        TelemetryPairedPassRow(
            leftLabel = "P1 RAW", leftVal = p1Str,
            rightLabel = "P1.5 Lens", rightVal = p15Str
        )
        TelemetryPairedPassRow(
            leftLabel = "P2 Halat", leftVal = "${"%.2f".format(telemetry.pass2Ms)} ms",
            rightLabel = "P3 Emul", rightVal = "${"%.2f".format(telemetry.pass3Ms)} ms"
        )
        TelemetryPairedPassRow(
            leftLabel = "P4 Print", leftVal = "${"%.2f".format(telemetry.pass4Ms)} ms",
            rightLabel = "GPU Total", rightVal = "${"%.2f".format(telemetry.gpuTotalMs)} ms",
            rightValColor = colors.accentPrimary
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = colors.sheetDivider
        )

        // Section 4: Wall Time, Submits, Thermal & JVM Heap
        val submitsStr = if (telemetry.tilesCompleted > 0) {
            val avg = if (telemetry.avgSubmitMs > 0f) " (${"%.1f".format(telemetry.avgSubmitMs)}ms)" else ""
            "${telemetry.tilesCompleted} sub$avg"
        } else {
            "—"
        }
        TelemetryCompactRow(
            left = "Wall ${"%.1f".format(telemetry.wallTotalMs)} ms",
            leftColor = colors.textPrimary,
            right = submitsStr
        )
        val heapStr = if (telemetry.jvmHeapMaxMb > 0L) {
            "Heap ${telemetry.jvmHeapUsedMb}/${telemetry.jvmHeapMaxMb} MB"
        } else {
            ""
        }
        TelemetryCompactRow(
            left = "${telemetry.thermalStatusLabel}$headroomStr",
            leftColor = thermalColor,
            right = heapStr
        )
    }
}

@Composable
private fun TelemetryPairedPassRow(
    leftLabel: String,
    leftVal: String,
    rightLabel: String,
    rightVal: String,
    rightValColor: Color = StrataTheme.colors.textPrimary
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = leftLabel,
                style = typography.caption.copy(fontSize = 10.5.sp),
                color = colors.textSecondary,
                maxLines = 1
            )
            Text(
                text = leftVal,
                style = typography.captionTabular.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
                color = colors.textPrimary,
                maxLines = 1
            )
        }
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = rightLabel,
                style = typography.caption.copy(fontSize = 10.5.sp),
                color = colors.textSecondary,
                maxLines = 1
            )
            Text(
                text = rightVal,
                style = typography.captionTabular.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
                color = rightValColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TelemetryCompactRow(
    left: String,
    right: String,
    leftColor: Color = StrataTheme.colors.textSecondary,
    rightColor: Color = StrataTheme.colors.textSecondary
) {
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = left,
            style = typography.captionTabular.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = leftColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (right.isNotEmpty()) {
            Text(
                text = right,
                style = typography.captionTabular.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                color = rightColor,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}
