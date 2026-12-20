package com.agxdarkroom.ui.darkroom

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.XRayStage
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiTokens

private class HorizontalFractionClipShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val x = (size.width * fraction.coerceIn(0f, 1f))
        return Outline.Rectangle(Rect(left = x, top = 0f, right = size.width, bottom = size.height))
    }
}

@Composable
fun DarkroomCanvas(
    uiState: DarkroomUiState,
    showTelemetryCard: Boolean,
    onToggleTelemetryCard: () -> Unit,
    onUpdateZoomPan: (Float, Float, Float) -> Unit,
    onResetZoom: () -> Unit,
    onUpdateSplitPosition: (Float) -> Unit,
    onImportDngClick: () -> Unit,
    onLoadSyntheticClick: () -> Unit,
    onDismissStatusBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val controls = uiState.controls
    val primaryImage = remember(uiState.primaryBitmap) { uiState.primaryBitmap?.asImageBitmap() }
    val splitImage = remember(uiState.splitRightMcBitmap) { uiState.splitRightMcBitmap?.asImageBitmap() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(OneUiTokens.CanvasBlack)
            .clipToBounds()
            .pointerInput(controls.splitScreenEnabled) {
                if (controls.splitScreenEnabled) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        onUpdateSplitPosition(controls.splitPosition + dragAmount / w)
                    }
                } else {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (uiState.metadata == null) return@detectTransformGestures
                        val nextZoom = (controls.zoomScale * zoom).coerceIn(1.0f, 4.0f)
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val nextPanX = if (nextZoom > 1.02f) {
                            (controls.panNormX - pan.x / (w * nextZoom)).coerceIn(0f, 1f)
                        } else {
                            0.5f
                        }
                        val nextPanY = if (nextZoom > 1.02f) {
                            (controls.panNormY - pan.y / (h * nextZoom)).coerceIn(0f, 1f)
                        } else {
                            0.5f
                        }
                        onUpdateZoomPan(nextZoom, nextPanX, nextPanY)
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        if (controls.zoomScale > 1.05f) {
                            onResetZoom()
                        } else if (uiState.metadata != null && !controls.splitScreenEnabled) {
                            onUpdateZoomPan(2.5f, 0.5f, 0.5f)
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        if (primaryImage != null) {
            val scaleModifier = if (!uiState.isRoi1To1Active && controls.zoomScale > 1.01f && !controls.splitScreenEnabled) {
                Modifier.graphicsLayer(
                    scaleX = controls.zoomScale,
                    scaleY = controls.zoomScale
                )
            } else {
                Modifier
            }

            Image(
                bitmap = primaryImage,
                contentDescription = "Developed Film Negative",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .then(scaleModifier)
            )

            // Split-Screen Wipe overlay: Left = Hybrid, Right = Full-Frame Monte Carlo
            if (controls.splitScreenEnabled && splitImage != null) {
                Image(
                    bitmap = splitImage,
                    contentDescription = "Monte Carlo Reference",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(HorizontalFractionClipShape(controls.splitPosition))
                )
            }

            if (controls.splitScreenEnabled) {
                SplitWipeOverlay(splitPosition = controls.splitPosition)
            }
        } else if (!uiState.isLoadingDng) {
            // Clean One UI empty state when opened directly without a DNG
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

        // Subtle top-left state indicators (X-Ray stage, 1:1 ROI, Active Optical Lens)
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (controls.xrayStage != XRayStage.FINAL) {
                CanvasBadge(
                    text = controls.xrayStage.label,
                    accentColor = OneUiTokens.SamsungBlue
                )
            }
            if (uiState.isRoi1To1Active) {
                CanvasBadge(
                    text = "1:1 ROI · ${"%.1f".format(controls.zoomScale)}×",
                    accentColor = OneUiTokens.FilmAmber
                )
            }
            val activeLens = controls.resolvedLensProfile
            if (activeLens != LensProfile.NATIVE_OFF) {
                CanvasBadge(
                    text = "${activeLens.shortName} · f/${"%.1f".format(controls.opticalStopF)}",
                    accentColor = OneUiTokens.TextSecondary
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

        // Expandable Live Bath Telemetry Card (top-right / floating over canvas when expanded)
        AnimatedVisibility(
            visible = showTelemetryCard,
            enter = fadeIn(),
            exit = fadeOut(),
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

        // Bottom-center floating pill: either active Full-Frame Progressive Bath Pill OR status toast
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp, start = 16.dp, end = 16.dp),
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
            CanvasBadge(text = "Hybrid", accentColor = OneUiTokens.TextSecondary)
            CanvasBadge(text = "Monte Carlo", accentColor = OneUiTokens.SamsungBlue)
        }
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
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(OneUiTokens.SamsungBlue)
            )
            Text(
                text = "Bath ${bath.percent}% · $stageText$crystalTag",
                style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                color = OneUiTokens.TextPrimary
            )
        }
        LinearProgressIndicator(
            progress = { bath.progress01.coerceIn(0f, 1f) },
            modifier = Modifier
                .width(210.dp)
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
    val crystals = if (bathStatus.cumulativeCrystals > 0L) {
        bathStatus.cumulativeCrystals
    } else {
        telemetry.totalUniqueCrystals
    }

    Column(
        modifier = Modifier
            .width(226.dp)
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
                text = thermalLabel,
                style = OneUiTokens.TabularCaptionStyle,
                color = thermalColor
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

        if (crystals > 0L) {
            TelemetryRow("Crystals", DarkroomMath.formatCrystalCount(crystals))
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

@Composable
private fun CanvasBadge(
    text: String,
    accentColor: Color
) {
    Row(
        modifier = Modifier
            .clip(OneUiTokens.PillShape)
            .background(OneUiTokens.CanvasBlack.copy(alpha = 0.72f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accentColor)
        )
        Text(
            text = text,
            style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 11.sp),
            color = OneUiTokens.TextPrimary
        )
    }
}
