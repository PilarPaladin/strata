package com.agxdarkroom.ui.camera

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.camera.FlashMode
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.QuartzDateBadge
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun CameraTopBar(
    activeAspectRatio: AspectRatioPreset,
    onCycleAspectRatio: () -> Unit,
    hasFlashUnit: Boolean,
    activeFlashMode: FlashMode,
    manualExposureEnabled: Boolean,
    onCycleFlashMode: () -> Unit,
    dateStampActive: Boolean,
    dateStampBadgeLabel: String,
    onDateBadgeClick: () -> Unit,
    gridOverlayOn: Boolean,
    onToggleGrid: () -> Unit,
    focusPeakingActive: Boolean,
    onToggleFocusPeaking: () -> Unit,
    controlsActive: Boolean,
    onToggleControlsDrawer: () -> Unit,
    iconRotation: Float
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(OneUiTokens.TopBarHeight)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left group: Aspect Ratio pill + Flash (OFF / AUTO / ON) + Physical Quartz Data-Back Badge
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(OneUiTokens.PillShape)
                    .background(OneUiTokens.ChipInactive)
                    .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                    .clickable(onClick = onCycleAspectRatio)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = activeAspectRatio.label,
                    style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = OneUiTokens.TextPrimary,
                    modifier = Modifier.rotate(iconRotation)
                )
            }

            AnimatedVisibility(
                visible = hasFlashUnit,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150))
            ) {
                val flashIconRes = when (activeFlashMode) {
                    FlashMode.OFF -> R.drawable.ic_agx_flash_off
                    FlashMode.AUTO -> R.drawable.ic_agx_flash_auto
                    FlashMode.ON -> R.drawable.ic_agx_flash_on
                }
                val flashTint = when (activeFlashMode) {
                    FlashMode.OFF -> OneUiTokens.TextSecondary
                    FlashMode.AUTO -> if (manualExposureEnabled) {
                        OneUiTokens.TextSecondary.copy(alpha = 0.55f)
                    } else {
                        OneUiTokens.SamsungBlue
                    }
                    FlashMode.ON -> Color(0xFFFFCA28)
                }
                val flashDesc = when (activeFlashMode) {
                    FlashMode.OFF -> "Flash Off"
                    FlashMode.AUTO -> if (manualExposureEnabled) {
                        "Flash Auto (Manual Exposure: Off)"
                    } else {
                        "Flash Auto"
                    }
                    FlashMode.ON -> "Flash On"
                }
                OneUiIconButton(
                    iconRes = flashIconRes,
                    contentDescription = flashDesc,
                    active = activeFlashMode != FlashMode.OFF,
                    activeTint = flashTint,
                    inactiveTint = OneUiTokens.TextSecondary,
                    rotationDegrees = iconRotation,
                    onClick = onCycleFlashMode
                )
            }

            QuartzDateBadge(
                active = dateStampActive,
                label = dateStampBadgeLabel,
                rotationDegrees = iconRotation,
                onClick = onDateBadgeClick
            )
        }

        // 2. Grid · 3. Focus Peaking · 4. Controls/Settings Drawer
        Row(verticalAlignment = Alignment.CenterVertically) {
            OneUiIconButton(
                iconRes = R.drawable.ic_agx_grid,
                contentDescription = "Rule of thirds grid",
                active = gridOverlayOn,
                rotationDegrees = iconRotation,
                onClick = onToggleGrid
            )
            OneUiIconButton(
                iconRes = R.drawable.ic_agx_focus_peaking,
                contentDescription = "Focus peaking",
                active = focusPeakingActive,
                rotationDegrees = iconRotation,
                onClick = onToggleFocusPeaking
            )
            OneUiIconButton(
                iconRes = R.drawable.ic_agx_manual_controls,
                contentDescription = "Camera controls and settings",
                active = controlsActive,
                rotationDegrees = iconRotation,
                onClick = onToggleControlsDrawer
            )
        }
    }
}

@Composable
internal fun BoxScope.CameraViewfinderOverlays(
    hasCameraPermission: Boolean,
    activeAspectRatio: AspectRatioPreset,
    gridOverlayOn: Boolean,
    focusReticle: Offset?,
    shutterFlash: Boolean,
    captureToast: String?
) {
    // Live Aspect Ratio Matte Guide + Rule-of-Thirds Grid strictly bounded inside 3:4
    if (hasCameraPermission) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val targetPortraitAspect = activeAspectRatio.ratioShort / activeAspectRatio.ratioLong
            val currentAspect = w / h
            var cropLeft = 0f
            var cropTop = 0f
            var cropW = w
            var cropH = h
            if (activeAspectRatio != AspectRatioPreset.NATIVE_4_3) {
                if (targetPortraitAspect < currentAspect) {
                    cropW = h * targetPortraitAspect
                    cropLeft = (w - cropW) * 0.5f
                } else {
                    cropH = w / targetPortraitAspect
                    cropTop = (h - cropH) * 0.5f
                }
                val matteColor = Color.Black.copy(alpha = 0.58f)
                if (cropLeft > 1f) {
                    drawRect(matteColor, Offset(0f, 0f), Size(cropLeft, h))
                    drawRect(matteColor, Offset(cropLeft + cropW, 0f), Size(w - (cropLeft + cropW), h))
                }
                if (cropTop > 1f) {
                    drawRect(matteColor, Offset(0f, 0f), Size(w, cropTop))
                    drawRect(matteColor, Offset(0f, cropTop + cropH), Size(w, h - (cropTop + cropH)))
                }
            }

            if (gridOverlayOn) {
                val lineColor = Color.White.copy(alpha = 0.22f)
                val strokeW = 0.75.dp.toPx()
                drawLine(lineColor, Offset(cropLeft + cropW / 3f, cropTop), Offset(cropLeft + cropW / 3f, cropTop + cropH), strokeW)
                drawLine(lineColor, Offset(cropLeft + cropW * 2f / 3f, cropTop), Offset(cropLeft + cropW * 2f / 3f, cropTop + cropH), strokeW)
                drawLine(lineColor, Offset(cropLeft, cropTop + cropH / 3f), Offset(cropLeft + cropW, cropTop + cropH / 3f), strokeW)
                drawLine(lineColor, Offset(cropLeft, cropTop + cropH * 2f / 3f), Offset(cropLeft + cropW, cropTop + cropH * 2f / 3f), strokeW)
            }
        }
    }

    // Animated spring scale-in Tap-to-Focus reticle
    AnimatedVisibility(
        visible = focusReticle != null,
        enter = fadeIn(tween(100)) + scaleIn(initialScale = 1.25f, animationSpec = spring(dampingRatio = 0.75f)),
        exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.9f),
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
                    .border(1.75.dp, OneUiTokens.FilmAmber, CircleShape)
            )
        }
    }

    // Smooth animated shutter flash
    AnimatedVisibility(
        visible = shutterFlash,
        enter = fadeIn(tween(40)),
        exit = fadeOut(tween(140))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(OneUiTokens.CanvasBlack.copy(alpha = 0.72f))
        )
    }

    // Floating capture confirmation pill
    AnimatedVisibility(
        visible = !captureToast.isNullOrBlank(),
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(200)),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 10.dp)
    ) {
        captureToast?.let { msg ->
            Box(
                modifier = Modifier
                    .clip(OneUiTokens.PillShape)
                    .background(OneUiTokens.TraySurface.copy(alpha = 0.9f))
                    .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = msg,
                    style = OneUiTokens.TabularCaptionStyle,
                    color = OneUiTokens.TextPrimary
                )
            }
        }
    }
}

@Composable
internal fun CameraBottomDeck(
    modifier: Modifier,
    selectedLens: VerifiedRawLens?,
    ultrawideLens: VerifiedRawLens?,
    mainRearLens: VerifiedRawLens?,
    baseEquiv35mm: Float,
    cropFactor: Float,
    iconRotation: Float,
    latestThumbBitmap: Bitmap?,
    isFlashPrecaptureActive: Boolean,
    isCaptureInProgress: Boolean,
    shutterScale: Float,
    canFlipCamera: Boolean,
    onSelectUltrawide: (VerifiedRawLens) -> Unit,
    onSelectFocalCrop: (VerifiedRawLens?, Float) -> Unit,
    onOpenFilmRoll: () -> Unit,
    onShutterClick: () -> Unit,
    onFlipCamera: () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(OneUiTokens.CanvasBlack)
            .padding(bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        // Row 1: 44dp circular focal-length chips (dynamic UW mm · 23mm · 28mm · 35mm · 50mm)
        if (selectedLens?.facing != LensFacing.FRONT) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (ultrawideLens != null) {
                    val isUwSelected = selectedLens?.stableKey == ultrawideLens.stableKey
                    val uwFocal = kotlin.math.round(ultrawideLens.focalLength35mmEquiv).toInt().takeIf { it > 0 } ?: 13
                    FocalChipCircle(
                        label = "${uwFocal}mm",
                        selected = isUwSelected,
                        rotationDegrees = iconRotation,
                        onClick = { onSelectUltrawide(ultrawideLens) }
                    )
                }

                val mainBaseEquiv = mainRearLens?.focalLength35mmEquiv ?: baseEquiv35mm
                FocalLengthPreset.entries.forEach { preset ->
                    val targetCrop = preset.cropFactorFor(mainBaseEquiv)
                    val isSelected = selectedLens?.label == "1x" && abs(cropFactor - targetCrop) < 0.08f
                    FocalChipCircle(
                        label = preset.labelFor(mainBaseEquiv),
                        selected = isSelected,
                        rotationDegrees = iconRotation,
                        onClick = { onSelectFocalCrop(mainRearLens, targetCrop) }
                    )
                }
            }
        }

        // Row 2: [48dp Film Roll Thumb] — [76dp/62dp Shutter] — [48dp Flip]
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 36.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(OneUiTokens.CameraSideActionSize)
                    .clip(CircleShape)
                    .background(OneUiTokens.ChipInactive)
                    .border(1.5.dp, OneUiTokens.Hairline, CircleShape)
                    .clickable(onClick = onOpenFilmRoll),
                contentAlignment = Alignment.Center
            ) {
                if (latestThumbBitmap != null) {
                    Image(
                        bitmap = latestThumbBitmap.asImageBitmap(),
                        contentDescription = "Open Film Roll",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .rotate(iconRotation)
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_agx_film_roll),
                        contentDescription = "Open Film Roll",
                        tint = OneUiTokens.TextPrimary,
                        modifier = Modifier
                            .size(22.dp)
                            .rotate(iconRotation)
                    )
                }
            }

            val shutterRingColor = if (isFlashPrecaptureActive) {
                val precapturePulseTransition = rememberInfiniteTransition(label = "flashPrecapturePulse")
                val precapturePulse by precapturePulseTransition.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 360),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "flashPrecapturePulseVal"
                )
                lerp(Color(0xFFFFCA28), OneUiTokens.ChipActiveFill, precapturePulse)
            } else {
                OneUiTokens.ChipActiveFill
            }
            val shutterRingWidth = if (isFlashPrecaptureActive) 4.5.dp else 3.5.dp
            val shutterInnerAlpha = if (isCaptureInProgress) 0.72f else 1.0f

            Box(
                modifier = Modifier
                    .size(OneUiTokens.ShutterOuterSize)
                    .clip(CircleShape)
                    .border(shutterRingWidth, shutterRingColor, CircleShape)
                    .clickable(enabled = !isCaptureInProgress, onClick = onShutterClick),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(OneUiTokens.ShutterInnerSize)
                        .scale(shutterScale)
                        .clip(CircleShape)
                        .background(OneUiTokens.ChipActiveFill.copy(alpha = shutterInnerAlpha))
                )
            }

            Box(
                modifier = Modifier
                    .size(OneUiTokens.CameraSideActionSize)
                    .clip(CircleShape)
                    .background(OneUiTokens.ChipInactive)
                    .border(1.dp, OneUiTokens.Hairline, CircleShape)
                    .clickable(enabled = canFlipCamera, onClick = onFlipCamera),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_flip_camera),
                    contentDescription = "Flip Camera",
                    tint = if (canFlipCamera) OneUiTokens.TextPrimary else OneUiTokens.TickMuted,
                    modifier = Modifier
                        .size(22.dp)
                        .rotate(iconRotation)
                )
            }
        }
    }
}

@Composable
private fun FocalChipCircle(
    label: String,
    selected: Boolean,
    rotationDegrees: Float,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) OneUiTokens.ChipActiveFill else OneUiTokens.ChipInactive,
        animationSpec = tween(150),
        label = "focalChipBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) OneUiTokens.ChipActiveText else OneUiTokens.TextPrimary,
        animationSpec = tween(150),
        label = "focalChipFg"
    )
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(bg)
            .border(
                width = if (selected) 0.dp else 1.dp,
                color = if (selected) Color.Transparent else OneUiTokens.Hairline,
                shape = CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = OneUiTokens.TabularCaptionStyle.copy(
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                letterSpacing = (-0.2).sp
            ),
            color = fg,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.rotate(rotationDegrees)
        )
    }
}
