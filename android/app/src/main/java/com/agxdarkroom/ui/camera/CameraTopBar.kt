package com.agxdarkroom.ui.camera

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.camera.FlashMode
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.unifiedPillTransition
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Unified One UI 9 Camera Top Bar (56dp pure-black bar strictly ABOVE the preview):
 * - Default (`TopBarPillMode.NONE`): empty left side + right-aligned 4 controls (Flash, Ratio, Lens, Film).
 * - `TopBarPillMode.FLASH`: morphs cleanly in-place inside the top bar into the Flash pill (Off, Auto, Always On).
 * - `TopBarPillMode.ASPECT_RATIO`: morphs cleanly in-place inside the top bar into the Aspect Ratio pill (3:4, 2:3, 9:16, 4:5, 1:1).
 * Nothing is ever anchored on top of the preview canvas.
 */
@Composable
fun CameraTopBar(
    topBarPillMode: TopBarPillMode,
    onCloseTopPill: () -> Unit,
    hasFlashUnit: Boolean,
    activeFlashMode: FlashMode,
    manualExposureEnabled: Boolean,
    onOpenFlashPill: () -> Unit,
    onSelectFlashMode: (FlashMode) -> Unit,
    activeAspectRatio: AspectRatioPreset,
    onOpenAspectPill: () -> Unit,
    onSelectAspectRatio: (AspectRatioPreset) -> Unit,
    vintageLensActive: Boolean,
    lensDeckOpen: Boolean,
    onToggleLensDeck: () -> Unit,
    filmStripOpen: Boolean,
    onToggleFilmStrip: () -> Unit,
    iconRotation: Float,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = topBarPillMode,
            transitionSpec = { motion.unifiedPillTransition() },
            label = "cameraTopBarMode"
        ) { mode ->
            when (mode) {
                TopBarPillMode.NONE -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // 1. Flash Toggle (opens Top Flash Pill)
                            if (hasFlashUnit) {
                                val flashTargetTint = when (activeFlashMode) {
                                    FlashMode.OFF -> colors.textPrimary
                                    FlashMode.AUTO -> if (manualExposureEnabled) {
                                        colors.textSecondary.copy(alpha = 0.55f)
                                    } else {
                                        colors.accentPrimary
                                    }
                                    FlashMode.ON -> colors.accentPrimary
                                }
                                val flashTint by animateColorAsState(
                                    targetValue = flashTargetTint,
                                    animationSpec = motion.fastTween(),
                                    label = "topBarFlashTint"
                                )
                                val flashIconRes = when (activeFlashMode) {
                                    FlashMode.OFF -> R.drawable.ic_agx_flash_off
                                    FlashMode.AUTO -> R.drawable.ic_agx_flash_auto
                                    FlashMode.ON -> R.drawable.ic_agx_flash_on
                                }
                                TopBarIconTarget(onClick = onOpenFlashPill) {
                                    Icon(
                                        painter = painterResource(flashIconRes),
                                        contentDescription = "Flash",
                                        tint = flashTint,
                                        modifier = Modifier
                                            .size(22.dp)
                                            .rotate(iconRotation)
                                    )
                                }
                            }

                            // 2. Aspect Ratio Label (opens Top Ratio Pill)
                            TopBarIconTarget(onClick = onOpenAspectPill) {
                                Text(
                                    text = activeAspectRatio.portraitLabel,
                                    style = typography.topBarRatio,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    modifier = Modifier.rotate(iconRotation)
                                )
                            }

                            // 3. Optics / Lens Icon (opens Lens in Bottom Deck)
                            val lensTint by animateColorAsState(
                                targetValue = if (vintageLensActive || lensDeckOpen) colors.accentPrimary else colors.textPrimary,
                                animationSpec = motion.fastTween(),
                                label = "topBarLensTint"
                            )
                            TopBarIconTarget(onClick = onToggleLensDeck) {
                                Icon(
                                    painter = painterResource(
                                        if (vintageLensActive) R.drawable.ic_strata_lens else R.drawable.ic_strata_lens_off
                                    ),
                                    contentDescription = if (vintageLensActive) "Optical Lens Active" else "Native Optics",
                                    tint = lensTint,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .rotate(iconRotation)
                                )
                            }

                            // 4. Film Emulsion 3-Circles Icon (opens Film Strip in Bottom Deck)
                            val filmTint by animateColorAsState(
                                targetValue = if (filmStripOpen) colors.accentPrimary else colors.accentPrimary,
                                animationSpec = motion.fastTween(),
                                label = "topBarFilmTint"
                            )
                            TopBarIconTarget(onClick = onToggleFilmStrip) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_strata_film_circles),
                                    contentDescription = "Film Stocks",
                                    tint = filmTint,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .rotate(iconRotation)
                                )
                            }
                        }
                    }
                }

                TopBarPillMode.FLASH -> {
                    val flashOptions = listOf(
                        FlashMode.OFF to "Off",
                        FlashMode.AUTO to "Auto",
                        FlashMode.ON to "Always On"
                    )
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        StrataSurfacePill(height = 46.dp) {
                            Row(
                                modifier = Modifier.padding(end = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                StrataGlidingSegmentedPill(
                                    options = flashOptions,
                                    selected = activeFlashMode,
                                    onSelect = onSelectFlashMode,
                                    height = 46.dp,
                                    innerPadding = 4.dp,
                                    itemHorizontalPadding = 14.dp,
                                    activeFillColor = colors.surfaceChipFilled,
                                    activeTextColor = colors.onSurfaceChipFilled,
                                    inactiveTextColor = colors.textPrimary,
                                    fontSize = 12.5.sp
                                )
                                StrataPillCircleButton(
                                    iconRes = R.drawable.ic_strata_close,
                                    contentDescription = "Close Flash selector",
                                    onClick = onCloseTopPill,
                                    size = 34.dp,
                                    iconSize = 15.dp,
                                    backgroundColor = colors.surfaceActive,
                                    rotationDegrees = iconRotation
                                )
                            }
                        }
                    }
                }

                TopBarPillMode.ASPECT_RATIO -> {
                    val ratioOptions = AspectRatioPreset.CAMERA_DISPLAY_ORDER.map { it to it.portraitLabel }
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        StrataSurfacePill(height = 46.dp) {
                            Row(
                                modifier = Modifier.padding(end = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                StrataGlidingSegmentedPill(
                                    options = ratioOptions,
                                    selected = activeAspectRatio,
                                    onSelect = onSelectAspectRatio,
                                    height = 46.dp,
                                    innerPadding = 4.dp,
                                    itemHorizontalPadding = 11.dp,
                                    activeFillColor = colors.surfaceChipFilled,
                                    activeTextColor = colors.onSurfaceChipFilled,
                                    inactiveTextColor = colors.textPrimary,
                                    rotationDegrees = iconRotation,
                                    fontSize = 12.sp
                                )
                                StrataPillCircleButton(
                                    iconRes = R.drawable.ic_strata_close,
                                    contentDescription = "Close Aspect Ratio selector",
                                    onClick = onCloseTopPill,
                                    size = 34.dp,
                                    iconSize = 15.dp,
                                    backgroundColor = colors.surfaceActive,
                                    rotationDegrees = iconRotation
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBarIconTarget(
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 38.dp, minHeight = 40.dp)
            .clip(CircleShape)
            .strataPressable(pressedScale = 0.88f, onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}
