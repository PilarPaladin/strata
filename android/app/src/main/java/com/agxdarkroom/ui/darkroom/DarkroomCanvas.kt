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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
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
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private class HorizontalFractionClipShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val x = (size.width * fraction.coerceIn(0f, 1f))
        return Outline.Rectangle(Rect(left = x, top = 0f, right = size.width, bottom = size.height))
    }
}

private const val MAX_CANVAS_ZOOM = 52.5f
private const val MICROSCOPE_CUE_ZOOM = 42.0f
private const val MICROSCOPE_TRIGGER_ZOOM = 50.0f

@Composable
fun DarkroomCanvas(
    uiState: DarkroomUiState,
    externalZoomTarget: Float?,
    onExternalZoomConsumed: () -> Unit,
    showTelemetryCard: Boolean,
    onToggleTelemetryCard: () -> Unit,
    onToggleNegativePositive: () -> Unit,
    onRedevelopFullResMc: () -> Unit,
    onUpdateSplitPosition: (Float) -> Unit,
    onPinchIntoMicroscope: (u: Float, v: Float) -> Unit,
    onRequestNeutralCompare: () -> Unit,
    onImportDngClick: () -> Unit,
    onLoadSyntheticClick: () -> Unit,
    onDismissStatusBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val controls = uiState.controls
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val primaryImage = remember(uiState.primaryBitmap) { uiState.primaryBitmap?.asImageBitmap() }
    val neutralImage = remember(uiState.neutralCompareBitmap) { uiState.neutralCompareBitmap?.asImageBitmap() }
    val splitImage = remember(uiState.splitRightMcBitmap) { uiState.splitRightMcBitmap?.asImageBitmap() }

    // Smooth spring-animated zoom (1.0x..52.5x) and pan offset in px — ZERO stale pointerInput captures!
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

    // Reset zoom when switching to a different negative (preserves zoom across Split-Screen Compare toggles!)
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

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(OneUiTokens.CanvasBlack)
            .clipToBounds(),
        contentAlignment = Alignment.Center
    ) {
        val boxW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val boxH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        // Exact fitted image dimensions under ContentScale.Fit (used for accurate pan bounds & Microscope UV!)
        val imgW = primaryImage?.width?.toFloat()?.coerceAtLeast(1f) ?: boxW
        val imgH = primaryImage?.height?.toFloat()?.coerceAtLeast(1f) ?: boxH
        val fitScale = min(boxW / imgW, boxH / imgH)
        val fittedW = (imgW * fitScale).coerceAtLeast(1f)
        val fittedH = (imgH * fitScale).coerceAtLeast(1f)

        val latestFittedW by rememberUpdatedState(fittedW)
        val latestFittedH by rememberUpdatedState(fittedH)
        val latestBoxW by rememberUpdatedState(boxW)
        val latestBoxH by rememberUpdatedState(boxH)

        fun maxPanX(scale: Float): Float = ((latestFittedW * scale - latestBoxW) * 0.5f).coerceAtLeast(0f)
        fun maxPanY(scale: Float): Float = ((latestFittedH * scale - latestBoxH) * 0.5f).coerceAtLeast(0f)
        val dividerHitHalfWidthPx = with(density) { 32.dp.toPx() }

        // Respond to preset zoom buttons (1x / 2x / 4x) from Microscope tray smoothly, clamping pan bounds
        LaunchedEffect(externalZoomTarget) {
            val target = externalZoomTarget ?: return@LaunchedEffect
            val clamped = target.coerceIn(1f, MICROSCOPE_TRIGGER_ZOOM)
            if (clamped < MICROSCOPE_CUE_ZOOM) {
                crossedMicroscopeCue = false
                triggeredMicroscope = false
            }
            val targetX = if (clamped <= 1.05f) 0f else offsetXAnim.value.coerceIn(-maxPanX(clamped), maxPanX(clamped))
            val targetY = if (clamped <= 1.05f) 0f else offsetYAnim.value.coerceIn(-maxPanY(clamped), maxPanY(clamped))
            scope.launch {
                scaleAnim.animateTo(
                    clamped,
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)
                )
            }
            scope.launch {
                offsetXAnim.animateTo(targetX, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium))
            }
            scope.launch {
                offsetYAnim.animateTo(targetY, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium))
            }
            onExternalZoomConsumed()
        }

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
                                    // 2-finger pinch-to-zoom & pan cancels hold-to-compare and works identically in Normal & Split-Screen!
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

                                        // Haptic detent at >= 42.0x + auto-launch 3D Grain Microscope past 50.0x (non-split mode)
                                        if (!latestSplitEnabled) {
                                            if (newScale >= MICROSCOPE_CUE_ZOOM && !crossedMicroscopeCue) {
                                                crossedMicroscopeCue = true
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (newScale < MICROSCOPE_CUE_ZOOM - 2.0f) {
                                                crossedMicroscopeCue = false
                                                triggeredMicroscope = false
                                            }

                                            if (newScale >= MICROSCOPE_TRIGGER_ZOOM && !triggeredMicroscope) {
                                                triggeredMicroscope = true
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
            if (primaryImage != null) {
                val lockstepTransform = Modifier.graphicsLayer {
                    scaleX = scaleAnim.value
                    scaleY = scaleAnim.value
                    translationX = offsetXAnim.value
                    translationY = offsetYAnim.value
                }

                Crossfade(
                    targetState = primaryImage,
                    animationSpec = tween(durationMillis = 140),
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

                // Split-Screen Wipe overlay: Left = Hybrid, Right = Full-Res Monte Carlo
                // Outer Box clips at liveSplitPos in viewport space while inner Image shares lockstepTransform!
                if (controls.splitScreenEnabled && splitImage != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(HorizontalFractionClipShape(liveSplitPos))
                    ) {
                        Image(
                            bitmap = splitImage,
                            contentDescription = "Monte Carlo Reference",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(lockstepTransform)
                        )
                    }
                }

                AnimatedVisibility(
                    visible = controls.splitScreenEnabled && !isHoldingCompare,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150))
                ) {
                    SplitWipeOverlay(splitPosition = liveSplitPos)
                }

                // Hold-to-Compare neutral/unprocessed overlay (lockstep zoom/pan, instant 80ms fade, zero flicker)
                AnimatedVisibility(
                    visible = isHoldingCompare && neutralImage != null,
                    enter = fadeIn(tween(80)),
                    exit = fadeOut(tween(80)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (neutralImage != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(OneUiTokens.CanvasBlack),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = neutralImage,
                                contentDescription = "Original Unprocessed Negative",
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
                        text = "Strata",
                        style = OneUiTokens.TitleStyle,
                        color = OneUiTokens.TextPrimary
                    )
                    Text(
                        text = "Open a negative from Film Roll or import a 16-bit Bayer / Galaxy RAW DNG.",
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OneUiPill(
                            label = "Import DNG",
                            selected = true,
                            onClick = onImportDngClick,
                            useBlueAccent = true
                        )
                        OneUiPill(
                            label = "Test Chart",
                            selected = false,
                            onClick = onLoadSyntheticClick
                        )
                    }
                }
            }

            // Sleek corner NEG / POS flip pill (zero top lens/X-Ray clutter!)
            if (uiState.metadata != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 12.dp, bottom = 12.dp)
                        .clip(OneUiTokens.PillShape)
                        .background(OneUiTokens.TraySurface.copy(alpha = 0.88f))
                        .border(
                            width = 1.dp,
                            color = if (controls.isNegativePreview) OneUiTokens.FilmAmber.copy(alpha = 0.65f) else OneUiTokens.Hairline,
                            shape = OneUiTokens.PillShape
                        )
                        .clickable(onClick = onToggleNegativePositive)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_agx_negative_toggle),
                        contentDescription = "Toggle Negative / Positive",
                        tint = if (controls.isNegativePreview) OneUiTokens.FilmAmber else OneUiTokens.TextPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (controls.isNegativePreview) "NEG" else "POS",
                        style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.Bold),
                        color = if (controls.isNegativePreview) OneUiTokens.FilmAmber else OneUiTokens.TextPrimary
                    )
                }
            }

            // Minimal floating ORIGINAL badge while Hold-to-Compare is active
            AnimatedVisibility(
                visible = isHoldingCompare && primaryImage != null,
                enter = fadeIn(tween(80)),
                exit = fadeOut(tween(80)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(OneUiTokens.PillShape)
                        .background(OneUiTokens.TraySurface.copy(alpha = 0.92f))
                        .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "ORIGINAL",
                        style = OneUiTokens.TabularCaptionStyle.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp
                        ),
                        color = OneUiTokens.TextPrimary
                    )
                }
            }

            // Pinch-to-Microscope cue pill when zoomed >= MICROSCOPE_CUE_ZOOM (42.0x)
            AnimatedVisibility(
                visible = scaleAnim.value >= MICROSCOPE_CUE_ZOOM && !controls.splitScreenEnabled && !isHoldingCompare,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(120)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(OneUiTokens.PillShape)
                        .background(OneUiTokens.SamsungBlue.copy(alpha = 0.92f))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Keep pinching past 50× for 3D Grain Microscope",
                        style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = OneUiTokens.TextPrimary
                    )
                }
            }

            // Loading / exporting spinner overlay
            if (uiState.isLoadingDng || (uiState.isExporting && !uiState.bathStatus.isActive)) {
                Box(
                    modifier = Modifier
                        .clip(OneUiTokens.PillShape)
                        .background(OneUiTokens.TraySurface.copy(alpha = 0.92f))
                        .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            color = OneUiTokens.SamsungBlue,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = uiState.statusBanner ?: "Processing...",
                            style = OneUiTokens.PillStyle,
                            color = OneUiTokens.TextPrimary
                        )
                    }
                }
            }

            // Expandable Render Telemetry Card
            AnimatedVisibility(
                visible = showTelemetryCard,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            ) {
                RenderTelemetryCard(
                    controls = controls,
                    metadata = uiState.metadata,
                    telemetry = uiState.telemetry,
                    bathStatus = uiState.bathStatus,
                    mcNeedsRedevelop = uiState.mcNeedsRedevelop,
                    hasFullResMcCache = uiState.hasFullResMcCache,
                    onDismiss = onToggleTelemetryCard
                )
            }

            // Bottom-center floating pill: Full-Res Progressive Bath Pill OR "Re-develop Full-Res MC" OR status toast
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp, start = 16.dp, end = 86.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AnimatedVisibility(
                    visible = uiState.bathStatus.isActive,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    FloatingBathProgressPill(
                        bath = uiState.bathStatus,
                        onClick = onToggleTelemetryCard
                    )
                }

                AnimatedVisibility(
                    visible = uiState.mcNeedsRedevelop && !uiState.bathStatus.isActive && !uiState.isLoadingDng && !uiState.isExporting,
                    enter = fadeIn(tween(160)),
                    exit = fadeOut(tween(140))
                ) {
                    OneUiPill(
                        label = "Re-develop Full-Res MC",
                        selected = true,
                        onClick = onRedevelopFullResMc,
                        iconRes = R.drawable.ic_agx_develop_mc,
                        useBlueAccent = true,
                        height = 36.dp,
                        horizontalPadding = 14.dp
                    )
                }

                val banner = uiState.statusBanner
                AnimatedVisibility(
                    visible = !banner.isNullOrBlank() && !uiState.isLoadingDng && !uiState.bathStatus.isActive && !uiState.mcNeedsRedevelop,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    if (banner != null) {
                        Box(
                            modifier = Modifier
                                .clip(OneUiTokens.PillShape)
                                .background(OneUiTokens.TraySurface.copy(alpha = 0.9f))
                                .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                                .clickable(onClick = onDismissStatusBanner)
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = banner,
                                style = OneUiTokens.TabularCaptionStyle,
                                color = OneUiTokens.TextPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SplitWipeOverlay(splitPosition: Float) {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val x = size.width * splitPosition.coerceIn(0.05f, 0.95f)
            drawLine(
                color = Color.White.copy(alpha = 0.9f),
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 1.5.dp.toPx()
            )
            drawCircle(
                color = OneUiTokens.TraySurface,
                radius = 12.dp.toPx(),
                center = Offset(x, size.height * 0.5f)
            )
            drawCircle(
                color = Color.White,
                radius = 12.dp.toPx(),
                center = Offset(x, size.height * 0.5f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.75.dp.toPx())
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SplitLabelPill(text = "Hybrid", accentColor = OneUiTokens.TextSecondary)
            SplitLabelPill(text = "Full-Res MC", accentColor = OneUiTokens.SamsungBlue)
        }
    }
}

@Composable
private fun SplitLabelPill(text: String, accentColor: Color) {
    Row(
        modifier = Modifier
            .clip(OneUiTokens.PillShape)
            .background(OneUiTokens.CanvasBlack.copy(alpha = 0.72f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(accentColor))
        Text(text = text, style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 11.sp), color = OneUiTokens.TextPrimary)
    }
}

@Composable
private fun FloatingBathProgressPill(
    bath: ProgressiveBathStatus,
    onClick: () -> Unit
) {
    val label = if (bath.totalPasses > 0) {
        val msPart = if (bath.lastPassGpuMs > 0f) " · ${"%.0f".format(bath.lastPassGpuMs)} ms" else ""
        "MC ${bath.percent}% · ${bath.passIndex}/${bath.totalPasses}$msPart"
    } else {
        "MC Initializing…"
    }

    Column(
        modifier = Modifier
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.TraySurface.copy(alpha = 0.92f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(OneUiTokens.SamsungBlue))
            Text(
                text = label,
                style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                color = OneUiTokens.TextPrimary
            )
        }
        LinearProgressIndicator(
            progress = { bath.progress01.coerceIn(0f, 1f) },
            modifier = Modifier
                .width(190.dp)
                .height(3.dp)
                .clip(CircleShape),
            color = OneUiTokens.SamsungBlue,
            trackColor = OneUiTokens.ChipInactive
        )
    }
}

@Composable
private fun RenderTelemetryCard(
    controls: DarkroomControlsState,
    metadata: NativeDngMetadata?,
    telemetry: TelemetrySummary,
    bathStatus: ProgressiveBathStatus,
    mcNeedsRedevelop: Boolean,
    hasFullResMcCache: Boolean,
    onDismiss: () -> Unit
) {
    val headroomValid = !telemetry.thermalHeadroom.isNaN() && telemetry.thermalHeadroom >= 0f
    val thermalColor = when {
        telemetry.thermalStatusCode >= PowerManager.THERMAL_STATUS_SEVERE ||
            (headroomValid && telemetry.thermalHeadroom >= 0.85f) -> OneUiTokens.ThermalHot
        telemetry.thermalStatusCode >= PowerManager.THERMAL_STATUS_LIGHT ||
            (headroomValid && telemetry.thermalHeadroom >= 0.65f) -> OneUiTokens.ThermalWarn
        else -> OneUiTokens.ThermalOk
    }
    val headroomText = if (headroomValid) {
        "${(telemetry.thermalHeadroom * 100f).roundToInt()}%"
    } else {
        "N/A"
    }

    val evalCrystals = if (bathStatus.isActive && bathStatus.cumulativeCrystals > 0L) {
        bathStatus.cumulativeCrystals
    } else {
        telemetry.evaluatedCrystals
    }
    val showMcSection = controls.emulsionMode == EmulsionMode.MONTE_CARLO || controls.splitScreenEnabled

    Column(
        modifier = Modifier
            .width(264.dp)
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.TraySurface.copy(alpha = 0.95f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .clickable(onClick = onDismiss)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Render Telemetry",
                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                color = OneUiTokens.TextPrimary
            )
            Text(
                text = if (telemetry.pass3CacheHit) "P3 Cache HIT" else telemetry.thermalStatusLabel,
                style = OneUiTokens.TabularCaptionStyle,
                color = if (telemetry.pass3CacheHit) OneUiTokens.SamsungBlue else thermalColor
            )
        }

        if (telemetry.gpuName.isNotBlank()) {
            Text(
                text = telemetry.gpuName,
                style = OneUiTokens.BarLabelStyle,
                color = OneUiTokens.TextSecondary
            )
        }

        // Section 1: Input & Render Resolution
        if (metadata != null) {
            Spacer(Modifier.height(2.dp))
            HorizontalDivider(color = OneUiTokens.Hairline)
            val formatShort = when {
                metadata.isLinearRawJxl -> "JXL LinearRaw"
                metadata.photometric == 32803 -> "Bayer CFA"
                else -> "DNG (${metadata.photometric})"
            }
            TelemetryRow("Input DNG", "${metadata.width}×${metadata.height} · $formatShort")

            val exifParts = buildList {
                if (metadata.iso > 0) add("ISO ${metadata.iso}")
                val expStr = DarkroomMath.formatExposureTime(metadata.exposureTimeSec)
                if (expStr.isNotBlank()) add(expStr)
                if (metadata.fNumber > 0f) add("f/${"%.1f".format(metadata.fNumber)}")
                if (metadata.gainMapCount > 0) add("${metadata.gainMapCount} GM")
            }
            if (exifParts.isNotEmpty()) {
                TelemetryRow("Capture", exifParts.joinToString(" · "))
            }

            if (telemetry.cropWidth > 0 && telemetry.cropHeight > 0) {
                val cropMp = DarkroomMath.formatMegapixels(telemetry.cropWidth, telemetry.cropHeight)
                TelemetryRow("Active Crop", "${telemetry.cropWidth}×${telemetry.cropHeight} ($cropMp)")
            }

            if (telemetry.workWidth > 0 && telemetry.workHeight > 0) {
                val workMp = DarkroomMath.formatMegapixels(telemetry.workWidth, telemetry.workHeight)
                val scaleTag = when (telemetry.lastRenderScale) {
                    RenderScale.FULL_RES -> "Full-Res"
                    RenderScale.PROXY_2MP -> "Proxy"
                    RenderScale.ROI_TILE_1TO1 -> "1:1 ROI"
                }
                TelemetryRow("Render", "${telemetry.workWidth}×${telemetry.workHeight} · $workMp $scaleTag")
            }

            val labChemParts = buildList {
                if (abs(controls.pushPullStops) > 0.01f) {
                    val ei = DarkroomMath.computeEffectiveIso(controls.stock.iso, controls.pushPullStops)
                    add("%+.1f Push (EI %d)".format(controls.pushPullStops, ei))
                }
                if (!controls.stock.isMonochrome && controls.bleachBypass > 0.005f) {
                    add("Bleach ${(controls.bleachBypass * 100f).roundToInt()}%")
                }
                if (abs(controls.blackPoint) > 0.01f) {
                    add("Black %+.2f".format(controls.blackPoint))
                }
            }
            if (labChemParts.isNotEmpty()) {
                TelemetryRow("Lab Chem", labChemParts.joinToString(" · "))
            }
        }

        // Section 2: Hardware VkQueryPool GPU Timings
        Spacer(Modifier.height(2.dp))
        HorizontalDivider(color = OneUiTokens.Hairline)
        val hasTimedRender = telemetry.wallTotalMs > 0f || telemetry.gpuTotalMs > 0f
        TelemetryRow(
            "Pass 1 (RAW)",
            if (hasTimedRender && telemetry.pass1Ms == 0f) "0.00 ms (cached)" else "${"%.2f".format(telemetry.pass1Ms)} ms"
        )
        TelemetryRow(
            "Pass 1.5 (Lens)",
            if (telemetry.lensBypassed) "Bypass" else "${"%.2f".format(telemetry.pass1_5Ms)} ms"
        )
        TelemetryRow("Pass 2 (Halation)", "${"%.2f".format(telemetry.pass2Ms)} ms")
        TelemetryRow("Pass 3 (Emulsion+DIR)", "${"%.2f".format(telemetry.pass3Ms)} ms")
        TelemetryRow("Pass 4 (Print/Neg)", "${"%.2f".format(telemetry.pass4Ms)} ms")
        TelemetryRow(
            "Total GPU (VkQuery)",
            "${"%.2f".format(telemetry.gpuTotalMs)} ms",
            valueColor = OneUiTokens.TextPrimary
        )
        TelemetryRow("Wall Time", "${"%.1f".format(telemetry.wallTotalMs)} ms", valueColor = OneUiTokens.TextSecondary)
        TelemetryRow(
            "Pass 3 Cache",
            if (telemetry.pass3CacheHit) "HIT (0 ms)" else "MISS",
            valueColor = if (telemetry.pass3CacheHit) OneUiTokens.SamsungBlue else OneUiTokens.TextSecondary
        )

        // Section 3: Monte Carlo Stats (when in MC or Split Wipe)
        if (showMcSection) {
            Spacer(Modifier.height(2.dp))
            HorizontalDivider(color = OneUiTokens.Hairline)
            val mcStateText = when {
                bathStatus.isActive && bathStatus.totalPasses > 0 ->
                    "Developing ${bathStatus.passIndex}/${bathStatus.totalPasses}"
                bathStatus.isActive -> "Initializing…"
                mcNeedsRedevelop -> "Stale — Previewing Hybrid"
                hasFullResMcCache -> "Cached Full-Res"
                else -> "Idle"
            }
            val mcStateColor = when {
                bathStatus.isActive -> OneUiTokens.SamsungBlue
                mcNeedsRedevelop -> OneUiTokens.ThermalWarn
                hasFullResMcCache -> OneUiTokens.ThermalOk
                else -> OneUiTokens.TextSecondary
            }
            TelemetryRow("MC State", mcStateText, valueColor = mcStateColor)

            if (evalCrystals > 0L) {
                TelemetryRow("Evaluated Crystals", DarkroomMath.formatCrystalCount(evalCrystals))
            }
            if (telemetry.totalUniqueCrystals > 0L) {
                TelemetryRow("Full-Frame Lattice", DarkroomMath.formatCrystalCount(telemetry.totalUniqueCrystals))
            }
            if (bathStatus.isActive && bathStatus.totalPasses > 0) {
                TelemetryRow(
                    "Active Pass",
                    "${bathStatus.passIndex}/${bathStatus.totalPasses} · ${"%.0f".format(bathStatus.lastPassGpuMs)} ms"
                )
            } else if (telemetry.tilesCompleted > 0 &&
                telemetry.lastRenderEmulsion == EmulsionMode.MONTE_CARLO &&
                !telemetry.pass3CacheHit
            ) {
                TelemetryRow(
                    "GPU Submits",
                    "${telemetry.tilesCompleted} · ${"%.1f".format(telemetry.avgSubmitMs)} ms/sub"
                )
            }
        }

        // Section 4: Device Health
        Spacer(Modifier.height(2.dp))
        HorizontalDivider(color = OneUiTokens.Hairline)
        TelemetryRow(
            "Thermal (10s)",
            "${telemetry.thermalStatusLabel} ($headroomText)",
            valueColor = thermalColor
        )
        if (telemetry.jvmHeapMaxMb > 0L) {
            TelemetryRow("JVM Heap", "${telemetry.jvmHeapUsedMb} / ${telemetry.jvmHeapMaxMb} MB")
        }
    }
}

@Composable
private fun TelemetryRow(
    label: String,
    value: String,
    valueColor: Color = OneUiTokens.TextPrimary
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = OneUiTokens.BarLabelStyle, color = OneUiTokens.TextSecondary)
        Text(text = value, style = OneUiTokens.TabularCaptionStyle, color = valueColor)
    }
}
