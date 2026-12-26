package com.agxdarkroom.ui.microscope

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.strataSafeBottomPadding
import com.agxdarkroom.ui.darkroom.OneUiTickRuler
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.roundToInt

/**
 * Borderless One UI 9 3D Grain Microscope Control Deck on pure black (`canvas`),
 * cleanly above `strataSafeBottomPadding`:
 * - Row 1: Magnification label + tabular `accentPrimary` readout (`180×`) above shared `OneUiTickRuler`
 * - Row 2: Left `Crystals | Dye Clouds` segmented pill · Right `3D | Top | Side` segmented pill
 * - Row 3: Left Emulsion Layers (`All` + Blue/Green/Red dots) · Right `CMY Neg` + `Unexposed` toggle pills
 */
@Composable
fun MicroscopeControlDeck(
    zoomMagnification: Float,
    onZoomMagnificationChange: (Float) -> Unit,
    renderMode: MicroscopeRenderMode,
    onSelectRenderMode: (MicroscopeRenderMode) -> Unit,
    cameraView: MicroscopeCameraView,
    onSelectCameraView: (MicroscopeCameraView) -> Unit,
    layerFilter: MicroscopeLayerFilter,
    onSelectLayerFilter: (MicroscopeLayerFilter) -> Unit,
    showNegative: Boolean,
    onToggleNegative: () -> Unit,
    showUnexposed: Boolean,
    onToggleUnexposed: () -> Unit,
    isMonochrome: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .strataSafeBottomPadding(StrataTheme.spacing.microscopeBottomBuffer)
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Row 1: Magnification label + tabular accentPrimary readout + bare One UI tick ruler
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Magnification",
                    style = typography.capsuleLabel.copy(fontSize = 13.sp),
                    color = colors.textSecondary
                )
                Text(
                    text = "${zoomMagnification.roundToInt()}×",
                    style = typography.captionTabular.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = colors.accentPrimary
                )
            }

            OneUiTickRuler(
                value = zoomMagnification,
                valueRange = 100f..800f,
                step = 10f,
                defaultValue = 180f,
                showDefaultDot = false,
                onValueChange = onZoomMagnificationChange,
                height = 34.dp
            )
        }

        // Row 2: Render Mode (Crystals | Dye Clouds) & Camera Angle (3D | Top | Side)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StrataSurfacePill(
                height = 38.dp,
                backgroundColor = colors.surfaceCapsule
            ) {
                StrataGlidingSegmentedPill(
                    options = listOf(
                        MicroscopeRenderMode.CRYSTALS to "Crystals",
                        MicroscopeRenderMode.DYE_CLOUDS to "Dye Clouds"
                    ),
                    selected = renderMode,
                    onSelect = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectRenderMode(it)
                    },
                    height = 38.dp,
                    innerPadding = 3.dp,
                    itemHorizontalPadding = 11.dp,
                    activeFillColor = colors.surfaceChipFilled,
                    activeTextColor = colors.onSurfaceChipFilled,
                    inactiveTextColor = colors.textSecondary,
                    fontSize = 11.5.sp
                )
            }

            val selectedAngle = when (cameraView) {
                MicroscopeCameraView.TOP -> MicroscopeCameraView.TOP
                MicroscopeCameraView.SIDE -> MicroscopeCameraView.SIDE
                else -> MicroscopeCameraView.FREE_3D
            }
            StrataSurfacePill(
                height = 38.dp,
                backgroundColor = colors.surfaceCapsule
            ) {
                StrataGlidingSegmentedPill(
                    options = listOf(
                        MicroscopeCameraView.FREE_3D to "3D",
                        MicroscopeCameraView.TOP to "Top",
                        MicroscopeCameraView.SIDE to "Side"
                    ),
                    selected = selectedAngle,
                    onSelect = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectCameraView(it)
                    },
                    height = 38.dp,
                    innerPadding = 3.dp,
                    itemHorizontalPadding = 10.dp,
                    activeFillColor = colors.surfaceChipFilled,
                    activeTextColor = colors.onSurfaceChipFilled,
                    inactiveTextColor = colors.textSecondary,
                    fontSize = 11.5.sp
                )
            }
        }

        // Row 3: Emulsion Layers (All + Blue/Green/Red dots) & Toggles (CMY Neg, Unexposed)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Emulsion Layers pill
            StrataSurfacePill(
                height = 38.dp,
                backgroundColor = colors.surfaceCapsule
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val allSelected = layerFilter == MicroscopeLayerFilter.ALL
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(shapes.capsule)
                            .background(if (allSelected) colors.surfaceChipFilled else Color.Transparent)
                            .strataPressable(pressedScale = 0.92f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectLayerFilter(MicroscopeLayerFilter.ALL)
                            }
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "All",
                            style = typography.captionTabular.copy(
                                fontSize = 11.5.sp,
                                fontWeight = if (allSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (allSelected) colors.onSurfaceChipFilled else colors.textSecondary,
                            maxLines = 1
                        )
                    }

                    if (!isMonochrome) {
                        val blueDot = if (showNegative) colors.layerYellow else colors.layerBlue
                        val greenDot = if (showNegative) colors.layerMagenta else colors.layerGreen
                        val redDot = if (showNegative) colors.layerCyan else colors.layerRed

                        LayerDotButton(
                            dotColor = blueDot,
                            selected = layerFilter == MicroscopeLayerFilter.BLUE,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectLayerFilter(
                                    if (layerFilter == MicroscopeLayerFilter.BLUE) MicroscopeLayerFilter.ALL
                                    else MicroscopeLayerFilter.BLUE
                                )
                            }
                        )
                        LayerDotButton(
                            dotColor = greenDot,
                            selected = layerFilter == MicroscopeLayerFilter.GREEN,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectLayerFilter(
                                    if (layerFilter == MicroscopeLayerFilter.GREEN) MicroscopeLayerFilter.ALL
                                    else MicroscopeLayerFilter.GREEN
                                )
                            }
                        )
                        LayerDotButton(
                            dotColor = redDot,
                            selected = layerFilter == MicroscopeLayerFilter.RED,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectLayerFilter(
                                    if (layerFilter == MicroscopeLayerFilter.RED) MicroscopeLayerFilter.ALL
                                    else MicroscopeLayerFilter.RED
                                )
                            }
                        )
                    }
                }
            }

            // Right: CMY Neg & Unexposed toggle pills
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MicroscopeTogglePill(
                    label = "CMY Neg",
                    active = showNegative,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleNegative()
                    }
                )
                MicroscopeTogglePill(
                    label = "Unexposed",
                    active = showUnexposed,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleUnexposed()
                    }
                )
            }
        }
    }
}

@Composable
private fun LayerDotButton(
    dotColor: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(if (selected) colors.surfaceActive else Color.Transparent)
            .then(
                if (selected) Modifier.border(1.25.dp, colors.surfaceChipFilled, CircleShape)
                else Modifier
            )
            .strataPressable(pressedScale = 0.88f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
    }
}

@Composable
private fun MicroscopeTogglePill(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    Box(
        modifier = Modifier
            .height(38.dp)
            .clip(shapes.capsule)
            .background(if (active) colors.surfaceChipFilled else colors.surfaceCapsule)
            .border(
                width = 0.75.dp,
                color = if (active) colors.surfaceChipFilled else colors.hairlineBorder,
                shape = shapes.capsule
            )
            .strataPressable(pressedScale = 0.93f, onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = typography.captionTabular.copy(
                fontSize = 11.5.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (active) colors.onSurfaceChipFilled else colors.textSecondary,
            maxLines = 1,
            softWrap = false
        )
    }
}
