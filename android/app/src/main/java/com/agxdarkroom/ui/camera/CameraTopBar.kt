package com.agxdarkroom.ui.camera

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import com.agxdarkroom.R
import com.agxdarkroom.camera.FlashMode
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Minimal One UI 9 Camera Top Status Bar:
 * - Left: completely empty by default; slides in a clean borderless Quartz Date indicator
 *   (• '26 12 26 in accentDate) when Quartz Date is ON; tapping opens the Date sub-bar.
 * - Right: 4 evenly spaced controls (Flash, Aspect Ratio, Optics/Lens, Film Emulsion 3-circles).
 */
@Composable
fun CameraTopBar(
    dateStampOn: Boolean,
    dateStampText: String,
    onDateIndicatorClick: () -> Unit,
    hasFlashUnit: Boolean,
    activeFlashMode: FlashMode,
    manualExposureEnabled: Boolean,
    onCycleFlashMode: () -> Unit,
    activeAspectRatio: AspectRatioPreset,
    aspectPopoverOpen: Boolean,
    onToggleAspectPopover: () -> Unit,
    vintageLensActive: Boolean,
    lensSubBarOpen: Boolean,
    onToggleLensSubBar: () -> Unit,
    filmStripOpen: Boolean,
    onToggleFilmStrip: () -> Unit,
    iconRotation: Float,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left: Empty unless Quartz Date is ON (clean borderless dot + date, smooth horizontal slide-in)
        Box(contentAlignment = Alignment.CenterStart) {
            androidx.compose.animation.AnimatedVisibility(
                visible = dateStampOn,
                enter = fadeIn(motion.mediumTween()) + slideInHorizontally(motion.mediumTween()) { -it / 3 },
                exit = fadeOut(motion.exitTween()) + slideOutHorizontally(motion.exitTween()) { -it / 4 }
            ) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .strataPressable(pressedScale = 0.92f, onClick = onDateIndicatorClick)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(colors.accentDate)
                    )
                    AnimatedContent(
                        targetState = dateStampText,
                        transitionSpec = {
                            fadeIn(motion.fastTween()) togetherWith fadeOut(motion.exitTween())
                        },
                        label = "topBarDateFormatText"
                    ) { formatted ->
                        Text(
                            text = formatted,
                            style = typography.topBarDate,
                            color = colors.accentDate,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Right: 4 evenly spaced One UI 9 status controls
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Flash Toggle (Off / Auto / On)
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
                TopBarIconTarget(onClick = onCycleFlashMode) {
                    AnimatedContent(
                        targetState = activeFlashMode,
                        transitionSpec = {
                            (fadeIn(motion.fastTween()) + scaleIn(initialScale = 0.78f, animationSpec = motion.fastTween())) togetherWith
                                (fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.78f, animationSpec = motion.exitTween()))
                        },
                        label = "topBarFlashIcon"
                    ) { mode ->
                        val flashIconRes = when (mode) {
                            FlashMode.OFF -> R.drawable.ic_agx_flash_off
                            FlashMode.AUTO -> R.drawable.ic_agx_flash_auto
                            FlashMode.ON -> R.drawable.ic_agx_flash_on
                        }
                        Icon(
                            painter = painterResource(flashIconRes),
                            contentDescription = when (mode) {
                                FlashMode.OFF -> "Flash Off"
                                FlashMode.AUTO -> "Flash Auto"
                                FlashMode.ON -> "Flash On"
                            },
                            tint = flashTint,
                            modifier = Modifier
                                .size(22.dp)
                                .rotate(iconRotation)
                        )
                    }
                }
            }

            // 2. Aspect Ratio Label (3:4 default, smooth vertical micro-slide on change)
            val aspectTextColor by animateColorAsState(
                targetValue = if (aspectPopoverOpen) colors.accentPrimary else colors.textPrimary,
                animationSpec = motion.fastTween(),
                label = "topBarAspectTint"
            )
            TopBarIconTarget(onClick = onToggleAspectPopover) {
                AnimatedContent(
                    targetState = activeAspectRatio.portraitLabel,
                    transitionSpec = {
                        (fadeIn(motion.fastTween()) + slideInVertically(motion.fastTween()) { it / 3 }) togetherWith
                            (fadeOut(motion.exitTween()) + slideOutVertically(motion.exitTween()) { -it / 3 })
                    },
                    label = "topBarAspectLabel"
                ) { ratioLabel ->
                    Text(
                        text = ratioLabel,
                        style = typography.topBarRatio,
                        color = aspectTextColor,
                        maxLines = 1,
                        modifier = Modifier.rotate(iconRotation)
                    )
                }
            }

            // 3. Optics / Lens Icon (accentPrimary when vintage/plastic active; slashed when Native Off)
            val lensTint by animateColorAsState(
                targetValue = if (vintageLensActive || lensSubBarOpen) colors.accentPrimary else colors.textPrimary,
                animationSpec = motion.fastTween(),
                label = "topBarLensTint"
            )
            TopBarIconTarget(onClick = onToggleLensSubBar) {
                AnimatedContent(
                    targetState = vintageLensActive,
                    transitionSpec = {
                        (fadeIn(motion.fastTween()) + scaleIn(initialScale = 0.80f, animationSpec = motion.fastTween())) togetherWith
                            (fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.80f, animationSpec = motion.exitTween()))
                    },
                    label = "topBarLensIcon"
                ) { active ->
                    Icon(
                        painter = painterResource(
                            if (active) R.drawable.ic_strata_lens else R.drawable.ic_strata_lens_off
                        ),
                        contentDescription = if (active) "Optical Lens Active" else "Native Optics",
                        tint = lensTint,
                        modifier = Modifier
                            .size(22.dp)
                            .rotate(iconRotation)
                    )
                }
            }

            // 4. Film Emulsion 3-Overlapping-Circles Icon (accentPrimary)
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
