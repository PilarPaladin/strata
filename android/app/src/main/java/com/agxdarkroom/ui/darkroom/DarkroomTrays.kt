package com.agxdarkroom.ui.darkroom

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiRulerDial
import com.agxdarkroom.ui.components.OneUiSegmentedPill
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.QuartzDateStampControls
import com.agxdarkroom.ui.components.QuartzDateStampUi
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class PhysicsSubTab(val label: String) {
    ENGINE("Engine"),
    PUSH_PULL("Push/Pull"),
    BLEACH("Bleach")
}

private enum class StocksOpticsSubTab(val label: String) {
    STOCK("Film"),
    LENS("Lens"),
    STOP("Optical Stop"),
    HALATION("Halation"),
    GRAIN("Grain"),
    FRAME("Frame"),
    DATE("Date")
}

private enum class ColorLightParam { EV, BLACK_POINT, TEMP, TINT, CYAN, MAGENTA, YELLOW }

/**
 * 1. Physics Tray: Engine (Hybrid vs Full-Res MC + Telemetry + Engine Info),
 *    Push/Pull developer bath kinetics, and Pass 4 Bleach Bypass (skip-bleach silver retention).
 */
@Composable
fun PhysicsTrayContent(
    controls: DarkroomControlsState,
    telemetry: TelemetrySummary,
    bathStatus: ProgressiveBathStatus,
    mcNeedsRedevelop: Boolean,
    hasFullResMcCache: Boolean,
    showTelemetryCard: Boolean,
    onSelectEmulsionMode: (EmulsionMode) -> Unit,
    onPushPullChange: (Float) -> Unit,
    onBleachBypassChange: (Float) -> Unit,
    onToggleTelemetryCard: () -> Unit,
    onOpenEngineInfo: () -> Unit
) {
    var subTab by remember { mutableStateOf(PhysicsSubTab.ENGINE) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Sub-tab pills: Engine · Push/Pull · Bleach
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PhysicsSubTab.entries.forEach { tab ->
                val pillLabel = when (tab) {
                    PhysicsSubTab.ENGINE -> tab.label
                    PhysicsSubTab.PUSH_PULL -> if (abs(controls.pushPullStops) > 0.01f) {
                        val s = if ((abs(controls.pushPullStops) * 4f).roundToInt() % 2 == 0) {
                            "%+.1f".format(controls.pushPullStops)
                        } else {
                            "%+.2f".format(controls.pushPullStops)
                        }
                        "Push/Pull $s"
                    } else {
                        tab.label
                    }
                    PhysicsSubTab.BLEACH -> if (!controls.stock.isMonochrome && controls.bleachBypass > 0.005f) {
                        "Bleach ${(controls.bleachBypass * 100f).roundToInt()}%"
                    } else {
                        tab.label
                    }
                }
                OneUiPill(
                    label = pillLabel,
                    selected = subTab == tab,
                    onClick = { subTab = tab },
                    useBlueAccent = true,
                    height = 30.dp,
                    horizontalPadding = 10.dp
                )
            }
        }

        AnimatedContent(
            targetState = subTab,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
            label = "physicsSubTab"
        ) { tab ->
            when (tab) {
                PhysicsSubTab.ENGINE -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OneUiSegmentedPill(
                                options = listOf(
                                    EmulsionMode.HYBRID to "Hybrid",
                                    EmulsionMode.MONTE_CARLO to "Full-Res MC"
                                ),
                                selected = controls.emulsionMode,
                                onSelect = onSelectEmulsionMode,
                                useBlueAccent = true,
                                height = 34.dp
                            )

                            OneUiPill(
                                label = "Telemetry",
                                selected = showTelemetryCard,
                                onClick = onToggleTelemetryCard,
                                height = 34.dp
                            )

                            OneUiPill(
                                label = "Engine Info",
                                selected = false,
                                onClick = onOpenEngineInfo,
                                iconRes = R.drawable.ic_agx_physics,
                                height = 34.dp
                            )
                        }

                        val summary = if (controls.emulsionMode == EmulsionMode.MONTE_CARLO) {
                            when {
                                bathStatus.isActive && bathStatus.totalPasses > 0 ->
                                    "Developing Full-Res MC · ${bathStatus.percent}% (${bathStatus.passIndex}/${bathStatus.totalPasses})"
                                bathStatus.isActive ->
                                    "Initializing Full-Res MC…"
                                mcNeedsRedevelop -> {
                                    val gpuTag = if (telemetry.gpuTotalMs > 0f) " (${"%.1f".format(telemetry.gpuTotalMs)} ms GPU)" else ""
                                    "MC stale · Previewing Hybrid Proxy$gpuTag · Tap Re-develop"
                                }
                                hasFullResMcCache -> {
                                    val cTag = if (telemetry.evaluatedCrystals > 0L) {
                                        "${DarkroomMath.formatCrystalCount(telemetry.evaluatedCrystals)} crystals · "
                                    } else {
                                        ""
                                    }
                                    "Full-Res MC cached · ${cTag}Pass 4 ${"%.1f".format(telemetry.pass4Ms)} ms"
                                }
                                else -> "Full-Res Monte Carlo · 16B-baseline 3-stratum crystal simulation"
                            }
                        } else {
                            if (telemetry.gpuTotalMs > 0f && telemetry.workWidth > 0) {
                                "Hybrid Proxy · ${"%.1f".format(telemetry.gpuTotalMs)} ms GPU (${telemetry.workWidth}×${telemetry.workHeight})"
                            } else {
                                "Hybrid Proxy (2 MP) · Switch to Full-Res MC for direct crystal simulation"
                            }
                        }
                        Text(
                            text = summary,
                            style = OneUiTokens.TabularCaptionStyle,
                            color = OneUiTokens.TextSecondary
                        )
                    }
                }

                PhysicsSubTab.PUSH_PULL -> {
                    OneUiRulerDial(
                        label = "${controls.stock.shortName} · Push / Pull",
                        value = controls.pushPullStops,
                        valueRange = -2.0f..3.0f,
                        step = 0.25f,
                        defaultValue = 0.0f,
                        onValueChange = onPushPullChange,
                        valueFormatter = { stops ->
                            DarkroomMath.formatPushPullReadout(controls.stock.iso, stops)
                        },
                        helperText = "Developer bath time: raises contrast, fog & dye-cloud grain"
                    )
                }

                PhysicsSubTab.BLEACH -> {
                    if (controls.stock.isMonochrome) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(OneUiTokens.CardShape)
                                .background(OneUiTokens.ChipInactive)
                                .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Bleach Bypass N/A (${controls.stock.shortName})",
                                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = OneUiTokens.TextSecondary
                            )
                            Text(
                                text = "B&W film retains metallic silver natively (no bleach bath)",
                                style = OneUiTokens.BarLabelStyle,
                                color = OneUiTokens.TickMuted
                            )
                        }
                    } else {
                        OneUiRulerDial(
                            label = "Bleach Bypass",
                            value = controls.bleachBypass,
                            valueRange = 0.0f..1.0f,
                            step = 0.05f,
                            defaultValue = 0.0f,
                            onValueChange = onBleachBypassChange,
                            valueFormatter = { frac -> "Skip Bleach · ${(frac * 100f).roundToInt()}%" },
                            helperText = "Retained metallic silver density in Pass 4 (instant scrub)"
                        )
                    }
                }
            }
        }
    }
}

/**
 * 2. Combined Stocks & Optics Tray: Film Stock, Patent Lens, Optical Stop, Halation, Grain, Frame & Quartz Date Back.
 */
@Composable
fun StocksOpticsTrayContent(
    controls: DarkroomControlsState,
    baseEquivMm: Float = 0f,
    captureDate: NegativeMetadataResolver.CalendarDate,
    onSelectStock: (FilmStock) -> Unit,
    onSelectLens: (LensProfile) -> Unit,
    onEnableAutoPair: () -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    onHalationChange: (Float) -> Unit,
    onGrainChange: (Float) -> Unit,
    onSelectCropFactor: (Float) -> Unit,
    onSelectAspectRatio: (AspectRatioPreset) -> Unit,
    onSelectDateStampMode: (Int) -> Unit,
    onSelectDateStampFormat: (Int) -> Unit,
    onDateStampCustomYearChange: (Int) -> Unit
) {
    var subTab by remember { mutableStateOf(StocksOpticsSubTab.STOCK) }
    val activeLens = controls.resolvedLensProfile

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StocksOpticsSubTab.entries.forEach { tab ->
                val icon = when (tab) {
                    StocksOpticsSubTab.STOCK -> R.drawable.ic_agx_stocks
                    StocksOpticsSubTab.LENS -> R.drawable.ic_agx_optics_lens
                    StocksOpticsSubTab.STOP -> R.drawable.ic_agx_aperture_stop
                    else -> null
                }
                val tabLabel = when (tab) {
                    StocksOpticsSubTab.STOP -> if (activeLens.isFixedAperture) "Fixed f/10" else tab.label
                    StocksOpticsSubTab.DATE -> if (controls.dateStampMode != DateStampMode.OFF.id) {
                        val tag = QuartzDateStampUi.formatCompactBadge(controls.dateStampMode, controls.dateStampCustomYear)
                        if (tag == "DATE") "Date · ON" else "Date · $tag"
                    } else {
                        tab.label
                    }
                    else -> tab.label
                }
                OneUiPill(
                    label = tabLabel,
                    selected = subTab == tab,
                    onClick = { subTab = tab },
                    iconRes = icon,
                    useBlueAccent = true,
                    height = 30.dp,
                    horizontalPadding = 10.dp
                )
            }
        }

        AnimatedContent(
            targetState = subTab,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
            label = "stocksOpticsSubTab"
        ) { tab ->
            when (tab) {
                StocksOpticsSubTab.STOCK -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilmStock.entries.forEach { stock ->
                            val isSelected = stock == controls.stock
                            val processTag = when {
                                stock.isMonochrome -> "B&W"
                                stock.isSlide -> "E-6"
                                else -> "C-41"
                            }
                            val accentColor = when (stock) {
                                FilmStock.PORTRA_400 -> Color(0xFFE0B489)
                                FilmStock.CINESTILL_800T -> Color(0xFFFF6B5B)
                                FilmStock.TRIX_400 -> Color(0xFFD4D4D8)
                                FilmStock.VELVIA_50 -> Color(0xFF4ADE80)
                                FilmStock.GOLD_200 -> Color(0xFFFACC15)
                                FilmStock.SUPERIA_400 -> OneUiTokens.SuperiaGreen
                            }
                            Column(
                                modifier = Modifier
                                    .widthIn(min = 84.dp)
                                    .clip(OneUiTokens.CardShape)
                                    .background(if (isSelected) OneUiTokens.ChipActiveFill else OneUiTokens.ChipInactive)
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) OneUiTokens.ChipActiveFill else OneUiTokens.Hairline,
                                        shape = OneUiTokens.CardShape
                                    )
                                    .clickable { onSelectStock(stock) }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stock.shortName,
                                    style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isSelected) OneUiTokens.ChipActiveText else OneUiTokens.TextPrimary
                                )
                                Text(
                                    text = "$processTag · ${stock.nativeKelvin}K",
                                    style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 10.sp),
                                    color = if (isSelected) OneUiTokens.ChipActiveText.copy(alpha = 0.72f) else accentColor
                                )
                            }
                        }
                    }
                }

                StocksOpticsSubTab.LENS -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OneUiPill(
                                label = "Native Off",
                                selected = !controls.autoPairLens && controls.lensProfileId == LensProfile.NATIVE_OFF.id,
                                onClick = { onSelectLens(LensProfile.NATIVE_OFF) },
                                height = 34.dp
                            )
                            OneUiPill(
                                label = "Auto-Pair",
                                selected = controls.autoPairLens,
                                onClick = onEnableAutoPair,
                                useBlueAccent = true,
                                height = 34.dp
                            )
                            LensProfile.entries
                                .filter { it != LensProfile.NATIVE_OFF }
                                .forEach { profile ->
                                    val isSelected = !controls.autoPairLens && controls.lensProfileId == profile.id
                                    OneUiPill(
                                        label = profile.shortName,
                                        selected = isSelected,
                                        onClick = { onSelectLens(profile) },
                                        height = 34.dp
                                    )
                                }
                        }
                        val subtitle = when {
                            activeLens == LensProfile.NATIVE_OFF ->
                                "Pass 1.5 Optical Transport bypassed (native phone optics)"
                            activeLens.isFixedAperture ->
                                "${activeLens.displayName} · Fixed f/${activeLens.minFNumber.roundToInt()} · ${activeLens.patentNumber}"
                            else ->
                                "${activeLens.displayName} · ${activeLens.patentNumber} · ${activeLens.irisBlades}-blade iris"
                        }
                        Text(
                            text = subtitle,
                            style = OneUiTokens.BarLabelStyle,
                            color = OneUiTokens.TextSecondary
                        )
                    }
                }

                StocksOpticsSubTab.STOP -> {
                    if (activeLens.isFixedAperture) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(OneUiTokens.CardShape)
                                .background(OneUiTokens.ChipInactive)
                                .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Fixed f/${activeLens.minFNumber.roundToInt()} · ${activeLens.displayName}",
                                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = OneUiTokens.TextPrimary
                            )
                            Text(
                                text = "Single-element plastic disposable meniscus — aperture is fixed at f/10",
                                style = OneUiTokens.BarLabelStyle,
                                color = OneUiTokens.TextSecondary
                            )
                        }
                    } else {
                        val minF = if (activeLens == LensProfile.NATIVE_OFF) 1.4f else activeLens.minFNumber
                        val maxF = if (activeLens == LensProfile.NATIVE_OFF) 8.0f else activeLens.maxFNumber.coerceAtLeast(minF + 0.2f)
                        OneUiRulerDial(
                            label = "Optical Stop (${activeLens.shortName})",
                            value = controls.opticalStopF.coerceIn(minF, maxF),
                            valueRange = minF..maxF,
                            step = 0.2f,
                            defaultValue = minF.coerceAtLeast(2.0f).coerceAtMost(maxF),
                            onValueChange = onOpticalStopChange,
                            valueFormatter = { "f/%.1f".format(it) },
                            helperText = "Controls spherical glow, coma, flare & vignetting — no fake bokeh"
                        )
                    }
                }

                StocksOpticsSubTab.HALATION -> {
                    OneUiRulerDial(
                        label = "Red-Base Halation",
                        value = controls.halationStrength,
                        valueRange = 0.0f..2.0f,
                        step = 0.05f,
                        defaultValue = 1.0f,
                        onValueChange = onHalationChange,
                        valueFormatter = { "${(it * 100f).roundToInt()}%" }
                    )
                }

                StocksOpticsSubTab.GRAIN -> {
                    OneUiRulerDial(
                        label = "Silver-Halide Grain",
                        value = controls.grainStrength,
                        valueRange = 0.0f..2.0f,
                        step = 0.05f,
                        defaultValue = 1.0f,
                        onValueChange = onGrainChange,
                        valueFormatter = { "${(it * 100f).roundToInt()}%" }
                    )
                }

                StocksOpticsSubTab.FRAME -> {
                    val framePresets = remember(baseEquivMm) {
                        NegativeMetadataResolver.frameCropPresetsFor(baseEquivMm)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            framePresets.forEach { (label, presetCrop) ->
                                val isSelected = abs(controls.cropFactor - presetCrop) < 0.08f
                                OneUiPill(
                                    label = label,
                                    selected = isSelected,
                                    onClick = { onSelectCropFactor(presetCrop) },
                                    height = 32.dp
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Aspect", style = OneUiTokens.BarLabelStyle, color = OneUiTokens.TextSecondary)
                            AspectRatioPreset.entries.forEach { ratio ->
                                OneUiPill(
                                    label = ratio.label,
                                    selected = controls.aspectRatioPreset == ratio,
                                    onClick = { onSelectAspectRatio(ratio) },
                                    useBlueAccent = true,
                                    height = 30.dp,
                                    horizontalPadding = 10.dp
                                )
                            }
                        }
                    }
                }

                StocksOpticsSubTab.DATE -> {
                    QuartzDateStampControls(
                        mode = controls.dateStampMode,
                        format = controls.dateStampFormat,
                        customYear = controls.dateStampCustomYear,
                        resolvedYear = captureDate.year,
                        resolvedMonth = captureDate.month,
                        resolvedDay = captureDate.day,
                        onModeChange = onSelectDateStampMode,
                        onFormatChange = onSelectDateStampFormat,
                        onCustomYearChange = onDateStampCustomYearChange,
                        helperNote = "Optical LED imprint before halation & grain — works on all stocks"
                    )
                }
            }
        }
    }
}

/**
 * 3. Combined Color & Light Tray: Exposure EV + Assisted (Temp/Tint) or Pure Analog (C/M/Y Enlarger).
 */
@Composable
fun ColorLightTrayContent(
    controls: DarkroomControlsState,
    onSelectWbMode: (WbMode) -> Unit,
    onExposureChange: (Float) -> Unit,
    onBlackPointChange: (Float) -> Unit,
    onTempChange: (Float) -> Unit,
    onTintChange: (Float) -> Unit,
    onEnlargerCChange: (Float) -> Unit,
    onEnlargerMChange: (Float) -> Unit,
    onEnlargerYChange: (Float) -> Unit
) {
    var activeParam by remember(controls.wbMode) {
        mutableStateOf(ColorLightParam.EV)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OneUiSegmentedPill(
                options = listOf(
                    WbMode.ASSISTED_STOCK_NATIVE to "Assisted",
                    WbMode.PURE_ANALOG_ENLARGER to "Pure Analog"
                ),
                selected = controls.wbMode,
                onSelect = onSelectWbMode,
                height = 32.dp
            )

            OneUiPill(
                label = "EV",
                selected = activeParam == ColorLightParam.EV,
                onClick = { activeParam = ColorLightParam.EV },
                useBlueAccent = true,
                height = 32.dp
            )

            OneUiPill(
                label = if (abs(controls.blackPoint) > 0.01f) {
                    "Black %+.2f".format(controls.blackPoint)
                } else {
                    "Black"
                },
                selected = activeParam == ColorLightParam.BLACK_POINT,
                onClick = { activeParam = ColorLightParam.BLACK_POINT },
                useBlueAccent = true,
                height = 32.dp
            )

            if (controls.wbMode == WbMode.ASSISTED_STOCK_NATIVE) {
                OneUiPill(
                    label = "Temp",
                    selected = activeParam == ColorLightParam.TEMP,
                    onClick = { activeParam = ColorLightParam.TEMP },
                    useBlueAccent = true,
                    height = 32.dp
                )
                OneUiPill(
                    label = "Tint",
                    selected = activeParam == ColorLightParam.TINT,
                    onClick = { activeParam = ColorLightParam.TINT },
                    useBlueAccent = true,
                    height = 32.dp
                )
            } else {
                OneUiPill(
                    label = "C",
                    selected = activeParam == ColorLightParam.CYAN,
                    onClick = { activeParam = ColorLightParam.CYAN },
                    useBlueAccent = true,
                    height = 32.dp
                )
                OneUiPill(
                    label = "M",
                    selected = activeParam == ColorLightParam.MAGENTA,
                    onClick = { activeParam = ColorLightParam.MAGENTA },
                    useBlueAccent = true,
                    height = 32.dp
                )
                OneUiPill(
                    label = "Y",
                    selected = activeParam == ColorLightParam.YELLOW,
                    onClick = { activeParam = ColorLightParam.YELLOW },
                    useBlueAccent = true,
                    height = 32.dp
                )
            }
        }

        AnimatedContent(
            targetState = activeParam,
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
            label = "colorLightParam"
        ) { param ->
            when (param) {
                ColorLightParam.EV -> OneUiRulerDial(
                    label = "Push / Pull Exposure",
                    value = controls.exposureEv,
                    valueRange = -3.0f..3.0f,
                    step = 0.1f,
                    defaultValue = 0.0f,
                    onValueChange = onExposureChange,
                    valueFormatter = { "%+.1f EV".format(it) }
                )
                ColorLightParam.BLACK_POINT -> OneUiRulerDial(
                    label = "Print Black Point",
                    value = controls.blackPoint,
                    valueRange = -0.5f..1.0f,
                    step = 0.05f,
                    defaultValue = 0.0f,
                    onValueChange = onBlackPointChange,
                    valueFormatter = { bp ->
                        when {
                            abs(bp) < 0.01f -> "0.00 · True Black"
                            bp > 0f -> "%+.2f · Deep Toe".format(bp)
                            else -> "%+.2f · Matte Lift".format(bp)
                        }
                    },
                    helperText = "Anchors D_min + fog shadow floor in Pass 4 (instant scrub)"
                )
                ColorLightParam.TEMP -> OneUiRulerDial(
                    label = "Temperature Shift",
                    value = controls.tempShiftK,
                    valueRange = -2000f..2000f,
                    step = 50f,
                    defaultValue = 0f,
                    onValueChange = onTempChange,
                    valueFormatter = { "%+d K".format(it.roundToInt()) }
                )
                ColorLightParam.TINT -> OneUiRulerDial(
                    label = "Green / Magenta Tint",
                    value = controls.tintShift,
                    valueRange = -1.0f..1.0f,
                    step = 0.05f,
                    defaultValue = 0f,
                    onValueChange = onTintChange,
                    valueFormatter = { "%+.2f".format(it) }
                )
                ColorLightParam.CYAN -> OneUiRulerDial(
                    label = "Enlarger Cyan Filtration",
                    value = controls.enlargerC,
                    valueRange = -1.0f..1.0f,
                    step = 0.05f,
                    defaultValue = 0f,
                    accentColor = OneUiTokens.CyanFilter,
                    onValueChange = onEnlargerCChange,
                    valueFormatter = { "%+.2f C".format(it) }
                )
                ColorLightParam.MAGENTA -> OneUiRulerDial(
                    label = "Enlarger Magenta Filtration",
                    value = controls.enlargerM,
                    valueRange = -1.0f..1.0f,
                    step = 0.05f,
                    defaultValue = 0f,
                    accentColor = OneUiTokens.MagentaFilter,
                    onValueChange = onEnlargerMChange,
                    valueFormatter = { "%+.2f M".format(it) }
                )
                ColorLightParam.YELLOW -> OneUiRulerDial(
                    label = "Enlarger Yellow Filtration",
                    value = controls.enlargerY,
                    valueRange = -1.0f..1.0f,
                    step = 0.05f,
                    defaultValue = 0f,
                    accentColor = OneUiTokens.YellowFilter,
                    onValueChange = onEnlargerYChange,
                    valueFormatter = { "%+.2f Y".format(it) }
                )
            }
        }
    }
}

/**
 * 4. Dedicated Zoom / Microscope Tray: quick 1x / 2x / 4x presets + launch 3D Grain Microscope.
 */
@Composable
fun MicroscopeTrayContent(
    hasLoadedNegative: Boolean,
    onSelectZoomPreset: (Float) -> Unit,
    onOpenMicroscope: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(1f to "1×", 2f to "2×", 4f to "4×").forEach { (zoom, label) ->
                OneUiPill(
                    label = label,
                    selected = false,
                    onClick = { onSelectZoomPreset(zoom) },
                    enabled = hasLoadedNegative,
                    height = 36.dp
                )
            }
            OneUiPill(
                label = "3D Microscope",
                selected = true,
                onClick = onOpenMicroscope,
                iconRes = R.drawable.ic_agx_microscope,
                useBlueAccent = true,
                enabled = hasLoadedNegative,
                height = 36.dp,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = "Pinch past 50× on the canvas to dive directly into the 11 µm 3D emulsion slab",
            style = OneUiTokens.BarLabelStyle,
            color = OneUiTokens.TextSecondary
        )
    }
}
