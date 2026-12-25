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
import com.agxdarkroom.ui.components.sameYHorizontalPillTransition
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Compact One UI 9 Camera Top Bar (44dp height, anchored tightly beneath statusBarsPadding()):
 * - Default (`TopBarPillMode.NONE`): clean empty left side + right-aligned Flash & Aspect Ratio.
 * - `TopBarPillMode.FLASH` / `TopBarPillMode.ASPECT_RATIO`: expands strictly along the EXACT same
 *   Y-axis (40dp pill centered inside 44dp bar, pure horizontal expansion + opacity, zero diagonal drift).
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
    iconRotation: Float,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = topBarPillMode,
            contentAlignment = Alignment.Center,
            transitionSpec = { motion.sameYHorizontalPillTransition(expandFrom = Alignment.End) },
            label = "cameraTopBarMode"
        ) { mode ->
            when (mode) {
                TopBarPillMode.NONE -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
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
                                            .size(21.dp)
                                            .rotate(iconRotation)
                                    )
                                }
                            }

                            TopBarIconTarget(onClick = onOpenAspectPill) {
                                Text(
                                    text = activeAspectRatio.portraitLabel,
                                    style = typography.topBarRatio,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    modifier = Modifier.rotate(iconRotation)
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        StrataSurfacePill(height = 40.dp) {
                            Row(
                                modifier = Modifier.padding(end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                StrataGlidingSegmentedPill(
                                    options = flashOptions,
                                    selected = activeFlashMode,
                                    onSelect = onSelectFlashMode,
                                    height = 40.dp,
                                    innerPadding = 3.dp,
                                    itemHorizontalPadding = 13.dp,
                                    activeFillColor = colors.surfaceChipFilled,
                                    activeTextColor = colors.onSurfaceChipFilled,
                                    inactiveTextColor = colors.textPrimary,
                                    fontSize = 12.sp
                                )
                                StrataPillCircleButton(
                                    iconRes = R.drawable.ic_strata_close,
                                    contentDescription = "Close Flash selector",
                                    onClick = onCloseTopPill,
                                    size = 32.dp,
                                    iconSize = 14.dp,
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        StrataSurfacePill(height = 40.dp) {
                            Row(
                                modifier = Modifier.padding(end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                StrataGlidingSegmentedPill(
                                    options = ratioOptions,
                                    selected = activeAspectRatio,
                                    onSelect = onSelectAspectRatio,
                                    height = 40.dp,
                                    innerPadding = 3.dp,
                                    itemHorizontalPadding = 10.dp,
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
                                    size = 32.dp,
                                    iconSize = 14.dp,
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
            .defaultMinSize(minWidth = 36.dp, minHeight = 38.dp)
            .clip(CircleShape)
            .strataPressable(pressedScale = 0.88f, onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}
