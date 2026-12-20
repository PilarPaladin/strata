package com.agxdarkroom.ui.darkroom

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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiTokens
import kotlinx.coroutines.launch
import kotlin.math.min

private class HorizontalFractionClipShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val x = (size.width * fraction.coerceIn(0f, 1f))
        return Outline.Rectangle(Rect(left = x, top = 0f, right = size.width, bottom = size.height))
    }
}

private const val MICROSCOPE_CUE_ZOOM = 6.0f
private const val MICROSCOPE_TRIGGER_ZOOM = 7.5f

@Composable
fun DarkroomCanvas(
    uiState: DarkroomUiState,
    externalZoomTarget: Float?,
    onExternalZoomConsumed: () -> Unit,
    showTelemetryCard: Boolean,
    onToggleTelemetryCard: () -> Unit,
    onToggleNegativePositive: () -> Unit,
    onUpdateSplitPosition: (Float) -> Unit,
    onPinchIntoMicroscope: (u: Float, v: Float) -> Unit,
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
    val splitImage = remember(uiState.splitRightMcBitmap) { uiState.splitRightMcBitmap?.asImageBitmap() }

    // Smooth spring-animated zoom (1.0x..8.0x) and pan offset in px — ZERO stale pointerInput captures!
    val scaleAnim = remember { Animatable(1f) }
    val offsetXAnim = remember { Animatable(0f) }
    val offsetYAnim = remember { Animatable(0f) }

    var crossedMicroscopeCue by remember { mutableStateOf(false) }
    var triggeredMicroscope by remember { mutableStateOf(false) }
    var liveSplitPos by remember { mutableFloatStateOf(controls.splitPosition) }

    LaunchedEffect(controls.splitPosition) {
        liveSplitPos = controls.splitPosition
    }

    // Reset zoom when switching to a different negative or entering split-screen wipe
    LaunchedEffect(uiState.activeNegativeId, controls.splitScreenEnabled) {
        scaleAnim.snapTo(1f)
        offsetXAnim.snapTo(0f)
        offsetYAnim.snapTo(0f)
        crossedMicroscopeCue = false
        triggeredMicroscope = false
    }

    // Respond to preset zoom buttons (1x / 2x / 4x) from Microscope tray smoothly
    LaunchedEffect(externalZoomTarget) {
        val target = externalZoomTarget ?: return@LaunchedEffect
        val clamped = target.coerceIn(1f, 6f)
        scope.launch {
            scaleAnim.animateTo(
                clamped,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)
            )
        }
        if (clamped <= 1.05f) {
            scope.launch {
                offsetXAnim.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium))
            }
            scope.launch {
                offsetYAnim.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium))
            }
        }
        onExternalZoomConsumed()
    }

    val latestHasMeta by rememberUpdatedState(uiState.metadata != null)
    val latestSplitEnabled by rememberUpdatedState(controls.splitScreenEnabled)
    val latestSplitPos by rememberUpdatedState(liveSplitPos)
    val latestOnUpdateSplit by rememberUpdatedState(onUpdateSplitPosition)
    val latestOnPinchMicroscope by rememberUpdatedState(onPinchIntoMicroscope)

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

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(controls.splitScreenEnabled) {
                    if (controls.splitScreenEnabled) {
                        detectHorizontalDragGestures { change, dragAmount ->
                            change.consume()
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val next = (latestSplitPos + dragAmount / w).coerceIn(0.05f, 0.95f)
                            liveSplitPos = next
                            latestOnUpdateSplit(next)
                        }
                    } else {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            if (!latestHasMeta) return@detectTransformGestures
                            val oldScale = scaleAnim.value
                            val newScale = (oldScale * zoom).coerceIn(1.0f, 8.2f)

                            // Anchor zoom around pinch centroid so focal point stays under fingers!
                            val cx = centroid.x - latestBoxW * 0.5f
                            val cy = centroid.y - latestBoxH * 0.5f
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

                            // Haptic detent at 6.0x + smooth auto-transition into 3D Microscope at >= 7.5x!
                            if (newScale >= MICROSCOPE_CUE_ZOOM && !crossedMicroscopeCue) {
                                crossedMicroscopeCue = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } else if (newScale < MICROSCOPE_CUE_ZOOM - 0.4f) {
                                crossedMicroscopeCue = false
                                triggeredMicroscope = false
                            }

                            if (newScale >= MICROSCOPE_TRIGGER_ZOOM && !triggeredMicroscope) {
                                triggeredMicroscope = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                // Convert screen center under current pan/zoom back into normalized image (u, v)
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
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { tapOffset ->
                            if (!latestHasMeta || latestSplitEnabled) return@detectTapGestures
                            val curScale = scaleAnim.value
                            if (curScale > 1.15f) {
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
                val transformMod = if (!controls.splitScreenEnabled) {
                    Modifier.graphicsLayer {
                        scaleX = scaleAnim.value
                        scaleY = scaleAnim.value
                        translationX = offsetXAnim.value
                        translationY = offsetYAnim.value
                    }
                } else {
                    Modifier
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
                            .then(transformMod)
                    )
                }

                // Split-Screen Wipe overlay: Left = Hybrid, Right = Full-Res Monte Carlo
                if (controls.splitScreenEnabled && splitImage != null) {
                    Image(
                        bitmap = splitImage,
                        contentDescription = "Monte Carlo Reference",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(HorizontalFractionClipShape(liveSplitPos))
                    )
                }

                AnimatedVisibility(
                    visible = controls.splitScreenEnabled,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150))
                ) {
                    SplitWipeOverlay(splitPosition = liveSplitPos)
                }
            } else if (!uiState.isLoadingDng) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = "AgX Darkroom",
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

            // Pinch-to-Microscope cue pill when zoomed >= 6.0x
            AnimatedVisibility(
                visible = scaleAnim.value >= MICROSCOPE_CUE_ZOOM && !controls.splitScreenEnabled,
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
                        text = "Keep pinching for 3D Grain Microscope",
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

            // Expandable Live Bath Telemetry Card
            AnimatedVisibility(
                visible = showTelemetryCard,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            ) {
                LiveBathTelemetryCard(
                    telemetry = uiState.telemetry,
                    bathStatus = uiState.bathStatus,
                    onDismiss = onToggleTelemetryCard
                )
            }

            // Bottom-center floating pill: Full-Res Progressive Bath Pill OR status toast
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

                val banner = uiState.statusBanner
                AnimatedVisibility(
                    visible = !banner.isNullOrBlank() && !uiState.isLoadingDng && !uiState.bathStatus.isActive,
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
    val crystalTag = if (bath.cumulativeCrystals > 0L) {
        " · ${DarkroomMath.formatCrystalCount(bath.cumulativeCrystals)}"
    } else {
        ""
    }
    val stageText = bath.stageLabel.ifBlank { bath.stratumLabel }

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
                text = "Bath ${bath.percent}% · $stageText$crystalTag",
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
private fun LiveBathTelemetryCard(
    telemetry: TelemetrySummary,
    bathStatus: ProgressiveBathStatus,
    onDismiss: () -> Unit
) {
    val thermalColor = when {
        telemetry.thermalHeadroom >= 0.85f -> OneUiTokens.ThermalHot
        telemetry.thermalHeadroom >= 0.65f -> OneUiTokens.ThermalWarn
        else -> OneUiTokens.ThermalOk
    }
    val thermalLabel = when {
        telemetry.thermalHeadroom >= 0.85f -> "Throttling"
        telemetry.thermalHeadroom >= 0.65f -> "Warm"
        else -> "Nominal"
    }
    val evalCrystals = if (bathStatus.cumulativeCrystals > 0L) {
        bathStatus.cumulativeCrystals
    } else {
        telemetry.evaluatedCrystals
    }

    Column(
        modifier = Modifier
            .width(238.dp)
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.TraySurface.copy(alpha = 0.94f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .clickable(onClick = onDismiss)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Live Bath Telemetry",
                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                color = OneUiTokens.TextPrimary
            )
            Text(
                text = if (telemetry.pass3CacheHit) "Cache Hit" else thermalLabel,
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

        Spacer(Modifier.height(2.dp))
        TelemetryRow("Pass 1 / 1.5", "${"%.1f".format(telemetry.pass1Ms)} / ${"%.1f".format(telemetry.pass1_5Ms)} ms")
        TelemetryRow("Pass 2 / 3 / 4", "${"%.1f".format(telemetry.pass2Ms)} / ${"%.1f".format(telemetry.pass3Ms)} / ${"%.1f".format(telemetry.pass4Ms)} ms")
        TelemetryRow("Total GPU", "${"%.1f".format(telemetry.totalMs)} ms")

        if (evalCrystals > 0L) {
            TelemetryRow("Evaluated", DarkroomMath.formatCrystalCount(evalCrystals))
        }
        if (telemetry.totalUniqueCrystals > 0L) {
            TelemetryRow("35mm Lattice", DarkroomMath.formatCrystalCount(telemetry.totalUniqueCrystals))
        }
        if (bathStatus.isActive) {
            TelemetryRow("Stratum / Layers", "${bathStatus.stratumLabel} (${bathStatus.activeLayersSummary})")
            TelemetryRow("Pass", "${bathStatus.passIndex}/${bathStatus.totalPasses} · ${"%.0f".format(bathStatus.lastPassGpuMs)} ms")
        }
        TelemetryRow(
            "Thermal",
            "${(telemetry.thermalHeadroom * 100f).toInt()}%",
            valueColor = thermalColor
        )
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
