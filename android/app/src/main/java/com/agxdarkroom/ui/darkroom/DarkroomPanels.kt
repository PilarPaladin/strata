package com.agxdarkroom.ui.darkroom

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.unifiedPillTransition
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class StocksOpticsSubMode(val label: String) {
    FILM("Film"),
    LENS("Lens"),
    OPTICS("Optics")
}

private enum class OpticsDialParam { HALATION, GRAIN, VIGNETTE }

private enum class ColorLightDialParam { EV, BLACK_POINT, TEMP, TINT, CYAN, MAGENTA, YELLOW }

private enum class PhysicsDialParam { PUSH_PULL, BLEACH }

/**
 * Panel 1 — Crop & Straighten:
 * - Centered `Straighten  0°` readout
 * - Compact focal-length zoom capsule (`23mm | 28mm | 35mm | 50mm` dynamically resolved from base lens)
 * - Row: Rotate 90° circle, Flip Horizontal circle (`accentPrimary` when flipped),
 *   vertical hairline divider, horizontally scrollable aspect-ratio chips
 * - Shared borderless `OneUiTickRuler` (-45° .. +45°)
 */
@Composable
fun CropPanel(
    controls: DarkroomControlsState,
    baseEquivMm: Float,
    onSelectCropFactor: (Float) -> Unit,
    onRotate90: () -> Unit,
    onToggleFlipHorizontal: () -> Unit,
    onSelectCropAspect: (DarkroomCropAspect) -> Unit,
    onStraightenChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val haptic = LocalHapticFeedback.current

    val framePresets = remember(baseEquivMm) {
        NegativeMetadataResolver.frameCropPresetsFor(baseEquivMm)
    }
    val selectedPresetIndex = remember(framePresets, controls.cropFactor) {
        val exact = framePresets.indexOfFirst { (_, crop) -> abs(controls.cropFactor - crop) < 0.08f }
        if (exact >= 0) exact else 0
    }

    val angleRounded = controls.straightenDegrees.roundToInt()
    val angleText = when {
        abs(controls.straightenDegrees) < 0.25f -> "0°"
        abs(controls.straightenDegrees - angleRounded) < 0.05f -> "%+d°".format(angleRounded)
        else -> "%+.1f°".format(controls.straightenDegrees)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OneUiParameterReadout(
            label = "Straighten",
            valueText = angleText
        )

        // Compact focal-length zoom capsule (23mm · 28mm · 35mm · 50mm)
        if (framePresets.isNotEmpty()) {
            StrataSurfacePill(
                height = 34.dp,
                backgroundColor = colors.surfaceCapsule
            ) {
                StrataGlidingSegmentedPill(
                    options = framePresets.mapIndexed { idx, (label, _) -> idx to label },
                    selected = selectedPresetIndex,
                    onSelect = { idx ->
                        framePresets.getOrNull(idx)?.let { (_, crop) ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectCropFactor(crop)
                        }
                    },
                    height = 34.dp,
                    innerPadding = 3.dp,
                    itemHorizontalPadding = 12.dp,
                    activeFillColor = colors.surfaceChipFilled,
                    activeTextColor = colors.onSurfaceChipFilled,
                    inactiveTextColor = colors.textSecondary,
                    fontSize = 11.5.sp
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OneUiCircularDial(
                contentDescription = "Rotate 90 degrees",
                active = false,
                iconRes = R.drawable.ic_strata_rotate_90,
                modified = controls.rotateQuarterTurns != 0,
                size = 46.dp,
                iconSize = 20.dp,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onRotate90()
                }
            )

            OneUiCircularDial(
                contentDescription = "Flip Horizontal",
                active = controls.flipHorizontal,
                iconRes = R.drawable.ic_strata_flip_horizontal,
                size = 46.dp,
                iconSize = 20.dp,
                activeFillColor = colors.accentPrimary.copy(alpha = 0.18f),
                activeContentColor = colors.accentPrimary,
                activeBorderColor = colors.accentPrimary.copy(alpha = 0.7f),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleFlipHorizontal()
                }
            )

            // Subtle vertical hairline divider
            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .size(width = 1.dp, height = 22.dp)
                    .background(colors.sheetDivider)
            )

            DarkroomCropAspect.entries.forEach { aspect ->
                val selected = controls.cropAspect == aspect
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(shapes.capsule)
                        .background(if (selected) colors.surfaceChipFilled else colors.surfaceCapsule)
                        .border(
                            width = 0.75.dp,
                            color = if (selected) colors.surfaceChipFilled else colors.hairlineBorder,
                            shape = shapes.capsule
                        )
                        .strataPressable(pressedScale = 0.93f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectCropAspect(aspect)
                        }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = aspect.label,
                        style = if (selected) typography.chipLabelActive else typography.chipLabel,
                        color = if (selected) colors.onSurfaceChipFilled else colors.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        OneUiTickRuler(
            value = controls.straightenDegrees,
            valueRange = -45.0f..45.0f,
            step = 0.5f,
            defaultValue = 0.0f,
            onValueChange = onStraightenChange
        )
    }
}

/**
 * Panel 2 — Stocks & Optics:
 * - Centered active parameter readout
 * - Clean minimal underlined text sub-tabs: `Film · Lens · Optics`
 * - `Film`: 56dp × 56dp rounded-square LUT-graded film thumbnail strip (white border on active)
 * - `Lens`: Viewfinder-style Lens Optics chip strip + single-line description & tappable `accentPrimary` stop caption
 * - `Optics`: Centered row of 52dp circular dials for Halation, Grain, Vignette + circular Quartz Date Stamp toggle
 */
@Composable
fun StocksOpticsPanel(
    controls: DarkroomControlsState,
    stockPreviewThumbs: Map<FilmStock, Bitmap>,
    fallbackThumb: Bitmap?,
    onSelectStock: (FilmStock) -> Unit,
    onSelectLens: (LensProfile) -> Unit,
    onEnableAutoPair: () -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    onHalationChange: (Float) -> Unit,
    onGrainChange: (Float) -> Unit,
    onVignetteChange: (Float) -> Unit,
    onToggleDateStamp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val haptic = LocalHapticFeedback.current

    var subModeName by rememberSaveable { mutableStateOf(StocksOpticsSubMode.FILM.name) }
    val subMode = StocksOpticsSubMode.entries.firstOrNull { it.name == subModeName } ?: StocksOpticsSubMode.FILM

    var activeOpticParam by rememberSaveable { mutableStateOf(OpticsDialParam.HALATION) }
    var editingAperture by remember(controls.resolvedLensProfile) { mutableStateOf(false) }

    val activeLens = controls.resolvedLensProfile
    val canAdjustStop = activeLens != LensProfile.NATIVE_OFF && !activeLens.isFixedAperture
    val dateStampOn = controls.dateStampMode != DateStampMode.OFF.id

    // Centered top readout matching active sub-mode
    val (readoutLabel, readoutValue) = when (subMode) {
        StocksOpticsSubMode.FILM -> {
            val processTag = when {
                controls.stock.isMonochrome -> "B&W"
                controls.stock.isSlide -> "E-6"
                else -> "C-41"
            }
            controls.stock.shortName to "$processTag · ${controls.stock.nativeKelvin}K"
        }
        StocksOpticsSubMode.LENS -> {
            val stopLabel = when {
                activeLens == LensProfile.NATIVE_OFF -> "Bypass"
                activeLens.isFixedAperture -> "f/${activeLens.minFNumber.roundToInt()}"
                else -> "f/%.1f".format(controls.opticalStopF)
            }
            val lensTitle = if (controls.autoPairLens) {
                "Auto · ${activeLens.shortName}"
            } else {
                activeLens.shortName
            }
            lensTitle to stopLabel
        }
        StocksOpticsSubMode.OPTICS -> when (activeOpticParam) {
            OpticsDialParam.HALATION -> "Halation" to "${(controls.halationStrength * 100f).roundToInt()}%"
            OpticsDialParam.GRAIN -> "Grain" to "${(controls.grainStrength * 100f).roundToInt()}%"
            OpticsDialParam.VIGNETTE -> "Vignette" to "${(controls.vignetteStrength * 100f).roundToInt()}%"
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OneUiParameterReadout(
            label = readoutLabel,
            valueText = readoutValue
        )

        // Minimal underlined text sub-tabs: Film · Lens · Optics
        Row(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StocksOpticsSubMode.entries.forEach { tab ->
                val selected = subMode == tab
                Column(
                    modifier = Modifier
                        .strataPressable(pressedScale = 0.94f) {
                            subModeName = tab.name
                            if (tab != StocksOpticsSubMode.LENS) editingAperture = false
                        }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = tab.label,
                        style = if (selected) typography.chipLabelActive else typography.chipLabel,
                        color = if (selected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1
                    )
                    Box(
                        modifier = Modifier
                            .width(26.dp)
                            .height(2.dp)
                            .clip(CircleShape)
                            .background(if (selected) colors.textPrimary else colors.canvas)
                    )
                }
            }
        }

        AnimatedContent(
            targetState = subMode,
            transitionSpec = { motion.unifiedPillTransition() },
            label = "stocksOpticsSubModeContent"
        ) { mode ->
            when (mode) {
                StocksOpticsSubMode.FILM -> {
                    val stocks = FilmStock.entries
                    val listState = rememberLazyListState()
                    LaunchedEffect(controls.stock) {
                        val idx = stocks.indexOf(controls.stock).coerceAtLeast(0)
                        listState.animateScrollToItem((idx - 1).coerceAtLeast(0))
                    }
                    LazyRow(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        itemsIndexed(stocks, key = { _, s -> s.id }) { _, stock ->
                            val selected = stock == controls.stock
                            val scale by animateFloatAsState(
                                targetValue = if (selected) 1.05f else 1.0f,
                                animationSpec = motion.springTactile(),
                                label = "darkroomStockScale"
                            )
                            val borderColor by animateColorAsState(
                                targetValue = if (selected) colors.surfaceChipFilled else colors.hairlineBorder,
                                animationSpec = motion.fastTween(),
                                label = "darkroomStockBorder"
                            )
                            val bmp = stockPreviewThumbs[stock] ?: fallbackThumb

                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .clip(shapes.stockThumb)
                                    .background(colors.surfaceCapsule)
                                    .border(
                                        width = if (selected) 2.dp else 0.75.dp,
                                        color = borderColor,
                                        shape = shapes.stockThumb
                                    )
                                    .strataPressable(pressedScale = 0.93f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelectStock(stock)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = stock.displayName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = stock.shortName,
                                        style = typography.caption.copy(fontSize = 10.sp),
                                        color = colors.textSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                StocksOpticsSubMode.LENS -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            DarkroomLensChip(
                                label = "Native Off",
                                selected = !controls.autoPairLens && controls.lensProfileId == LensProfile.NATIVE_OFF.id,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectLens(LensProfile.NATIVE_OFF)
                                }
                            )
                            DarkroomLensChip(
                                label = "Auto-Pair",
                                selected = controls.autoPairLens,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onEnableAutoPair()
                                }
                            )
                            LensProfile.entries
                                .filter { it != LensProfile.NATIVE_OFF }
                                .forEach { profile ->
                                    val chipLabel = if (profile == LensProfile.DISPOSABLE_30) {
                                        "30mm Plastic"
                                    } else {
                                        profile.shortName
                                    }
                                    val selected = !controls.autoPairLens && controls.lensProfileId == profile.id
                                    DarkroomLensChip(
                                        label = chipLabel,
                                        selected = selected,
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onSelectLens(profile)
                                        }
                                    )
                                }
                        }

                        // Single-line lens description + tappable accentPrimary stop caption
                        val autoPaired = LensProfile.autoPairedFallback(controls.stock.id)
                        val description = when {
                            controls.autoPairLens -> "Auto-Pair · ${activeLens.displayName}"
                            activeLens == LensProfile.NATIVE_OFF ->
                                "Native smartphone optics · Auto-Pair uses ${autoPaired.shortName}"
                            else -> activeLens.displayName
                        }
                        val stopCaption = when {
                            activeLens == LensProfile.NATIVE_OFF -> ""
                            activeLens.isFixedAperture -> "f/${activeLens.minFNumber.roundToInt()}"
                            else -> "f/%.1f".format(controls.opticalStopF)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = description,
                                style = typography.caption,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (stopCaption.isNotEmpty()) {
                                Text(
                                    text = stopCaption,
                                    style = typography.captionTabular,
                                    color = colors.accentPrimary,
                                    modifier = Modifier
                                        .padding(start = 10.dp)
                                        .clip(shapes.capsule)
                                        .then(
                                            if (canAdjustStop) {
                                                Modifier.strataPressable(pressedScale = 0.90f) {
                                                    editingAperture = !editingAperture
                                                }
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }

                        // Optional inline f-stop ruler when user taps the accentPrimary stop caption
                        if (editingAperture && canAdjustStop) {
                            val minF = activeLens.minFNumber
                            val maxF = activeLens.maxFNumber.coerceAtLeast(minF + 0.2f)
                            OneUiTickRuler(
                                value = controls.opticalStopF.coerceIn(minF, maxF),
                                valueRange = minF..maxF,
                                step = 0.2f,
                                defaultValue = minF.coerceAtLeast(2.0f).coerceAtMost(maxF),
                                onValueChange = onOpticalStopChange
                            )
                        }
                    }
                }

                StocksOpticsSubMode.OPTICS -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OneUiCircularDial(
                                contentDescription = "Halation",
                                active = activeOpticParam == OpticsDialParam.HALATION,
                                iconRes = R.drawable.ic_strata_halation,
                                modified = abs(controls.halationStrength - 1.0f) > 0.01f,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    activeOpticParam = OpticsDialParam.HALATION
                                }
                            )
                            OneUiCircularDial(
                                contentDescription = "Grain",
                                active = activeOpticParam == OpticsDialParam.GRAIN,
                                iconRes = R.drawable.ic_strata_grain,
                                modified = abs(controls.grainStrength - 1.0f) > 0.01f,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    activeOpticParam = OpticsDialParam.GRAIN
                                }
                            )
                            OneUiCircularDial(
                                contentDescription = "Vignette",
                                active = activeOpticParam == OpticsDialParam.VIGNETTE,
                                iconRes = R.drawable.ic_strata_vignette,
                                modified = controls.vignetteStrength > 0.005f,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    activeOpticParam = OpticsDialParam.VIGNETTE
                                }
                            )
                            OneUiCircularDial(
                                contentDescription = "Quartz Date Stamp",
                                active = dateStampOn,
                                iconRes = R.drawable.ic_strata_calendar,
                                activeFillColor = colors.accentDate.copy(alpha = 0.20f),
                                activeContentColor = colors.accentDate,
                                activeBorderColor = colors.accentDate.copy(alpha = 0.85f),
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleDateStamp()
                                }
                            )
                        }

                        when (activeOpticParam) {
                            OpticsDialParam.HALATION -> OneUiTickRuler(
                                value = controls.halationStrength,
                                valueRange = 0.0f..2.0f,
                                step = 0.05f,
                                defaultValue = 1.0f,
                                onValueChange = onHalationChange
                            )
                            OpticsDialParam.GRAIN -> OneUiTickRuler(
                                value = controls.grainStrength,
                                valueRange = 0.0f..2.0f,
                                step = 0.05f,
                                defaultValue = 1.0f,
                                onValueChange = onGrainChange
                            )
                            OpticsDialParam.VIGNETTE -> OneUiTickRuler(
                                value = controls.vignetteStrength,
                                valueRange = 0.0f..1.0f,
                                step = 0.05f,
                                defaultValue = 0.0f,
                                onValueChange = onVignetteChange
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DarkroomLensChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(shapes.capsule)
            .background(if (selected) colors.surfaceChipFilled else colors.surfaceCapsule)
            .border(
                width = 0.75.dp,
                color = if (selected) colors.surfaceChipFilled else colors.hairlineBorder,
                shape = shapes.capsule
            )
            .strataPressable(pressedScale = 0.93f, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = if (selected) typography.chipLabelActive else typography.chipLabel,
            color = if (selected) colors.onSurfaceChipFilled else colors.textPrimary,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Panel 3 — Color & Light (Default Active Tab):
 * - Left-anchored 52dp × 52dp rounded-square mode toggle switching Pure Analog <-> Assist Digital
 * - Horizontally scrollable 52dp circular dials:
 *   - Pure Analog: EV, Black, C, M, Y
 *   - Assist Digital: EV, Black, Temp, Tint
 * - Shared borderless `OneUiTickRuler` below
 */
@Composable
fun ColorLightPanel(
    controls: DarkroomControlsState,
    onToggleWbMode: () -> Unit,
    onExposureChange: (Float) -> Unit,
    onBlackPointChange: (Float) -> Unit,
    onTempChange: (Float) -> Unit,
    onTintChange: (Float) -> Unit,
    onEnlargerCChange: (Float) -> Unit,
    onEnlargerMChange: (Float) -> Unit,
    onEnlargerYChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isPureAnalog = controls.wbMode == WbMode.PURE_ANALOG_ENLARGER

    var activeParam by rememberSaveable { mutableStateOf(ColorLightDialParam.EV) }

    // Keep activeParam valid when toggling between Pure Analog and Assist Digital
    LaunchedEffect(isPureAnalog) {
        if (isPureAnalog && (activeParam == ColorLightDialParam.TEMP || activeParam == ColorLightDialParam.TINT)) {
            activeParam = ColorLightDialParam.EV
        } else if (!isPureAnalog && (activeParam == ColorLightDialParam.CYAN ||
                activeParam == ColorLightDialParam.MAGENTA ||
                activeParam == ColorLightDialParam.YELLOW)
        ) {
            activeParam = ColorLightDialParam.EV
        }
    }

    val (readoutLabel, readoutValue) = when (activeParam) {
        ColorLightDialParam.EV -> "Exposure" to "%+.1f EV".format(controls.exposureEv)
        ColorLightDialParam.BLACK_POINT -> "Black Point" to "%+.2f".format(controls.blackPoint)
        ColorLightDialParam.TEMP -> "Temperature" to "%+d K".format(controls.tempShiftK.roundToInt())
        ColorLightDialParam.TINT -> "Tint" to "%+.2f".format(controls.tintShift)
        ColorLightDialParam.CYAN -> "Cyan Enlarger" to "%+.2f C".format(controls.enlargerC)
        ColorLightDialParam.MAGENTA -> "Magenta Enlarger" to "%+.2f M".format(controls.enlargerM)
        ColorLightDialParam.YELLOW -> "Yellow Enlarger" to "%+.2f Y".format(controls.enlargerY)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OneUiParameterReadout(
            label = readoutLabel,
            valueText = readoutValue
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OneUiModeSquareButton(
                primaryLabel = if (isPureAnalog) "Pure" else "Assist",
                secondaryLabel = if (isPureAnalog) "Analog" else "Digital",
                width = 52.dp,
                height = 52.dp,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleWbMode()
                }
            )

            OneUiCircularDial(
                contentDescription = "Exposure EV",
                active = activeParam == ColorLightDialParam.EV,
                iconRes = R.drawable.ic_strata_sun,
                modified = abs(controls.exposureEv) > 0.04f,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeParam = ColorLightDialParam.EV
                }
            )

            OneUiCircularDial(
                contentDescription = "Black Point",
                active = activeParam == ColorLightDialParam.BLACK_POINT,
                iconRes = R.drawable.ic_strata_black_point,
                modified = abs(controls.blackPoint) > 0.01f,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeParam = ColorLightDialParam.BLACK_POINT
                }
            )

            if (isPureAnalog) {
                OneUiCircularDial(
                    contentDescription = "Cyan Enlarger",
                    active = activeParam == ColorLightDialParam.CYAN,
                    textLabel = "C",
                    modified = abs(controls.enlargerC) > 0.01f,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeParam = ColorLightDialParam.CYAN
                    }
                )
                OneUiCircularDial(
                    contentDescription = "Magenta Enlarger",
                    active = activeParam == ColorLightDialParam.MAGENTA,
                    textLabel = "M",
                    modified = abs(controls.enlargerM) > 0.01f,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeParam = ColorLightDialParam.MAGENTA
                    }
                )
                OneUiCircularDial(
                    contentDescription = "Yellow Enlarger",
                    active = activeParam == ColorLightDialParam.YELLOW,
                    textLabel = "Y",
                    modified = abs(controls.enlargerY) > 0.01f,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeParam = ColorLightDialParam.YELLOW
                    }
                )
            } else {
                OneUiCircularDial(
                    contentDescription = "Temperature",
                    active = activeParam == ColorLightDialParam.TEMP,
                    iconRes = R.drawable.ic_strata_temp,
                    modified = abs(controls.tempShiftK) > 10f,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeParam = ColorLightDialParam.TEMP
                    }
                )
                OneUiCircularDial(
                    contentDescription = "Tint",
                    active = activeParam == ColorLightDialParam.TINT,
                    iconRes = R.drawable.ic_strata_tint,
                    modified = abs(controls.tintShift) > 0.01f,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeParam = ColorLightDialParam.TINT
                    }
                )
            }
        }

        when (activeParam) {
            ColorLightDialParam.EV -> OneUiTickRuler(
                value = controls.exposureEv,
                valueRange = -3.0f..3.0f,
                step = 0.1f,
                defaultValue = 0.0f,
                onValueChange = onExposureChange
            )
            ColorLightDialParam.BLACK_POINT -> OneUiTickRuler(
                value = controls.blackPoint,
                valueRange = -0.5f..1.0f,
                step = 0.05f,
                defaultValue = 0.0f,
                onValueChange = onBlackPointChange
            )
            ColorLightDialParam.TEMP -> OneUiTickRuler(
                value = controls.tempShiftK,
                valueRange = -2000f..2000f,
                step = 50f,
                defaultValue = 0f,
                onValueChange = onTempChange
            )
            ColorLightDialParam.TINT -> OneUiTickRuler(
                value = controls.tintShift,
                valueRange = -1.0f..1.0f,
                step = 0.05f,
                defaultValue = 0f,
                onValueChange = onTintChange
            )
            ColorLightDialParam.CYAN -> OneUiTickRuler(
                value = controls.enlargerC,
                valueRange = -1.0f..1.0f,
                step = 0.05f,
                defaultValue = 0f,
                onValueChange = onEnlargerCChange
            )
            ColorLightDialParam.MAGENTA -> OneUiTickRuler(
                value = controls.enlargerM,
                valueRange = -1.0f..1.0f,
                step = 0.05f,
                defaultValue = 0f,
                onValueChange = onEnlargerMChange
            )
            ColorLightDialParam.YELLOW -> OneUiTickRuler(
                value = controls.enlargerY,
                valueRange = -1.0f..1.0f,
                step = 0.05f,
                defaultValue = 0f,
                onValueChange = onEnlargerYChange
            )
        }
    }
}

/**
 * Panel 4 — Physics & Chemistry:
 * - Left-anchored 56dp × 52dp rounded-square engine toggle: Hybrid (Instant) <-> Full MC (Physics)
 *   (`accentPrimary` label when Full MC is selected)
 * - Circular 52dp dials for Push / Pull Dev and Bleach Bypass only
 * - Shared borderless `OneUiTickRuler` below
 */
@Composable
fun PhysicsPanel(
    controls: DarkroomControlsState,
    onToggleEmulsionMode: () -> Unit,
    onPushPullChange: (Float) -> Unit,
    onBleachBypassChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isFullMc = controls.emulsionMode == EmulsionMode.MONTE_CARLO
    val isMono = controls.stock.isMonochrome

    var activeParam by rememberSaveable { mutableStateOf(PhysicsDialParam.PUSH_PULL) }

    LaunchedEffect(isMono) {
        if (isMono && activeParam == PhysicsDialParam.BLEACH) {
            activeParam = PhysicsDialParam.PUSH_PULL
        }
    }

    val (readoutLabel, readoutValue) = when (activeParam) {
        PhysicsDialParam.PUSH_PULL -> {
            val stopStr = if (abs(controls.pushPullStops) < 0.01f) {
                "+0.0 stops"
            } else {
                DarkroomMath.formatPushPullReadout(controls.stock.iso, controls.pushPullStops)
            }
            "Push / Pull Dev" to stopStr
        }
        PhysicsDialParam.BLEACH -> {
            val valStr = if (isMono) {
                "N/A (B&W)"
            } else {
                "${(controls.bleachBypass * 100f).roundToInt()}%"
            }
            "Bleach Bypass" to valStr
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OneUiParameterReadout(
            label = readoutLabel,
            valueText = readoutValue
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OneUiModeSquareButton(
                primaryLabel = if (isFullMc) "Full MC" else "Hybrid",
                secondaryLabel = if (isFullMc) "Physics" else "Instant",
                width = 56.dp,
                height = 52.dp,
                highlightAccent = isFullMc,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleEmulsionMode()
                }
            )

            OneUiCircularDial(
                contentDescription = "Push / Pull Dev",
                active = activeParam == PhysicsDialParam.PUSH_PULL,
                iconRes = R.drawable.ic_strata_push_pull,
                modified = abs(controls.pushPullStops) > 0.01f,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeParam = PhysicsDialParam.PUSH_PULL
                }
            )

            OneUiCircularDial(
                contentDescription = "Bleach Bypass",
                active = activeParam == PhysicsDialParam.BLEACH && !isMono,
                iconRes = R.drawable.ic_agx_develop_mc,
                modified = !isMono && controls.bleachBypass > 0.005f,
                enabled = !isMono,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeParam = PhysicsDialParam.BLEACH
                }
            )
        }

        when (activeParam) {
            PhysicsDialParam.PUSH_PULL -> OneUiTickRuler(
                value = controls.pushPullStops,
                valueRange = -2.0f..3.0f,
                step = 0.25f,
                defaultValue = 0.0f,
                onValueChange = onPushPullChange
            )
            PhysicsDialParam.BLEACH -> OneUiTickRuler(
                value = controls.bleachBypass,
                valueRange = 0.0f..1.0f,
                step = 0.05f,
                defaultValue = 0.0f,
                enabled = !isMono,
                onValueChange = onBleachBypassChange
            )
        }
    }
}
