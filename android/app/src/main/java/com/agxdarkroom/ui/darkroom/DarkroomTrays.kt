package com.agxdarkroom.ui.darkroom

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiRulerDial
import com.agxdarkroom.ui.components.OneUiSegmentedPill
import com.agxdarkroom.ui.components.OneUiTokens
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class ColorParamTab { TEMP, TINT, CYAN, MAGENTA, YELLOW }
private enum class OpticsSubTab(val label: String) {
    LENS("Lens"),
    STOP("Optical Stop"),
    HALATION("Halation"),
    GRAIN("Grain"),
    FRAME("Frame")
}

@Composable
fun StocksTrayContent(
    selectedStock: FilmStock,
    onSelectStock: (FilmStock) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = selectedStock.displayName,
                style = OneUiTokens.ReadoutStyle,
                color = OneUiTokens.TextPrimary
            )
            Text(
                text = "ISO ${selectedStock.iso} · ${selectedStock.nativeKelvin}K",
                style = OneUiTokens.TabularCaptionStyle,
                color = OneUiTokens.TextSecondary
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilmStock.entries.forEach { stock ->
                val isSelected = stock == selectedStock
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
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stock.shortName,
                        style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isSelected) OneUiTokens.ChipActiveText else OneUiTokens.TextPrimary
                    )
                    Text(
                        text = "$processTag · ${stock.iso}",
                        style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 10.sp),
                        color = if (isSelected) OneUiTokens.ChipActiveText.copy(alpha = 0.72f) else accentColor
                    )
                }
            }
        }
    }
}

@Composable
fun LightTrayContent(
    exposureEv: Float,
    onExposureChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.Center
    ) {
        OneUiRulerDial(
            label = "Push / Pull Exposure",
            value = exposureEv,
            valueRange = -3.0f..3.0f,
            step = 0.1f,
            defaultValue = 0.0f,
            onValueChange = onExposureChange,
            valueFormatter = { "%+.1f EV".format(it) },
            helperText = "Double-tap ruler to reset to 0.0 EV"
        )
    }
}

@Composable
fun ColorTrayContent(
    controls: DarkroomControlsState,
    onSelectWbMode: (WbMode) -> Unit,
    onTempChange: (Float) -> Unit,
    onTintChange: (Float) -> Unit,
    onEnlargerCChange: (Float) -> Unit,
    onEnlargerMChange: (Float) -> Unit,
    onEnlargerYChange: (Float) -> Unit
) {
    var activeParam by remember(controls.wbMode) {
        mutableStateOf(
            if (controls.wbMode == WbMode.ASSISTED_STOCK_NATIVE) ColorParamTab.TEMP else ColorParamTab.CYAN
        )
    }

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
                    WbMode.ASSISTED_STOCK_NATIVE to "Assisted",
                    WbMode.PURE_ANALOG_ENLARGER to "Pure Analog"
                ),
                selected = controls.wbMode,
                onSelect = onSelectWbMode,
                height = 32.dp
            )

            if (controls.wbMode == WbMode.ASSISTED_STOCK_NATIVE) {
                OneUiPill(
                    label = "Temp",
                    selected = activeParam == ColorParamTab.TEMP,
                    onClick = { activeParam = ColorParamTab.TEMP },
                    useBlueAccent = true,
                    height = 32.dp
                )
                OneUiPill(
                    label = "Tint",
                    selected = activeParam == ColorParamTab.TINT,
                    onClick = { activeParam = ColorParamTab.TINT },
                    useBlueAccent = true,
                    height = 32.dp
                )
            } else {
                OneUiPill(
                    label = "C",
                    selected = activeParam == ColorParamTab.CYAN,
                    onClick = { activeParam = ColorParamTab.CYAN },
                    useBlueAccent = true,
                    height = 32.dp
                )
                OneUiPill(
                    label = "M",
                    selected = activeParam == ColorParamTab.MAGENTA,
                    onClick = { activeParam = ColorParamTab.MAGENTA },
                    useBlueAccent = true,
                    height = 32.dp
                )
                OneUiPill(
                    label = "Y",
                    selected = activeParam == ColorParamTab.YELLOW,
                    onClick = { activeParam = ColorParamTab.YELLOW },
                    useBlueAccent = true,
                    height = 32.dp
                )
            }
        }

        when (activeParam) {
            ColorParamTab.TEMP -> OneUiRulerDial(
                label = "Temperature Shift",
                value = controls.tempShiftK,
                valueRange = -2000f..2000f,
                step = 50f,
                defaultValue = 0f,
                onValueChange = onTempChange,
                valueFormatter = { "%+d K".format(it.roundToInt()) }
            )
            ColorParamTab.TINT -> OneUiRulerDial(
                label = "Green / Magenta Tint",
                value = controls.tintShift,
                valueRange = -1.0f..1.0f,
                step = 0.05f,
                defaultValue = 0f,
                onValueChange = onTintChange,
                valueFormatter = { "%+.2f".format(it) }
            )
            ColorParamTab.CYAN -> OneUiRulerDial(
                label = "Enlarger Cyan Filtration",
                value = controls.enlargerC,
                valueRange = -1.0f..1.0f,
                step = 0.05f,
                defaultValue = 0f,
                accentColor = OneUiTokens.CyanFilter,
                onValueChange = onEnlargerCChange,
                valueFormatter = { "%+.2f C".format(it) }
            )
            ColorParamTab.MAGENTA -> OneUiRulerDial(
                label = "Enlarger Magenta Filtration",
                value = controls.enlargerM,
                valueRange = -1.0f..1.0f,
                step = 0.05f,
                defaultValue = 0f,
                accentColor = OneUiTokens.MagentaFilter,
                onValueChange = onEnlargerMChange,
                valueFormatter = { "%+.2f M".format(it) }
            )
            ColorParamTab.YELLOW -> OneUiRulerDial(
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

@Composable
fun OpticsTrayContent(
    controls: DarkroomControlsState,
    onSelectLens: (LensProfile) -> Unit,
    onEnableAutoPair: () -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    onHalationChange: (Float) -> Unit,
    onGrainChange: (Float) -> Unit,
    onSelectCropFactor: (Float) -> Unit
) {
    var subTab by remember { mutableStateOf(OpticsSubTab.LENS) }
    val activeLens = controls.resolvedLensProfile

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Sub-parameter strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OpticsSubTab.entries.forEach { tab ->
                val icon = when (tab) {
                    OpticsSubTab.LENS -> R.drawable.ic_agx_optics_lens
                    OpticsSubTab.STOP -> R.drawable.ic_agx_aperture_stop
                    else -> null
                }
                OneUiPill(
                    label = tab.label,
                    selected = subTab == tab,
                    onClick = { subTab = tab },
                    iconRes = icon,
                    useBlueAccent = true,
                    height = 30.dp,
                    horizontalPadding = 10.dp
                )
            }
        }

        when (subTab) {
            OpticsSubTab.LENS -> {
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
                        listOf(
                            LensProfile.SUMMILUX_35,
                            LensProfile.SUPER_SPEED_35,
                            LensProfile.NIKKOR_O_35,
                            LensProfile.BIOGON_35
                        ).forEach { profile ->
                            val isSelected = !controls.autoPairLens && controls.lensProfileId == profile.id
                            OneUiPill(
                                label = profile.shortName,
                                selected = isSelected,
                                onClick = { onSelectLens(profile) },
                                height = 34.dp
                            )
                        }
                    }
                    val subtitle = if (activeLens == LensProfile.NATIVE_OFF) {
                        "Pass 1.5 Optical Transport bypassed (native phone optics)"
                    } else {
                        "${activeLens.displayName} · ${activeLens.patentNumber} · ${activeLens.irisBlades}-blade iris"
                    }
                    Text(
                        text = subtitle,
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TextSecondary
                    )
                }
            }

            OpticsSubTab.STOP -> {
                val minF = if (activeLens == LensProfile.NATIVE_OFF) 1.4f else activeLens.minFNumber
                OneUiRulerDial(
                    label = "Optical Stop (${activeLens.shortName})",
                    value = controls.opticalStopF.coerceIn(minF, 8.0f),
                    valueRange = minF..8.0f,
                    step = 0.2f,
                    defaultValue = minF.coerceAtLeast(2.0f),
                    onValueChange = onOpticalStopChange,
                    valueFormatter = { "f/%.1f".format(it) },
                    helperText = "Controls spherical glow, coma, flare & vignetting — no fake bokeh"
                )
            }

            OpticsSubTab.HALATION -> {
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

            OpticsSubTab.GRAIN -> {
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

            OpticsSubTab.FRAME -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FocalLengthPreset.entries.forEach { preset ->
                            val isSelected = abs(controls.cropFactor - preset.cropFactor) < 0.08f
                            OneUiPill(
                                label = preset.label,
                                selected = isSelected,
                                onClick = { onSelectCropFactor(preset.cropFactor) },
                                height = 34.dp
                            )
                        }
                    }
                    Text(
                        text = "Non-destructive linear RAW crop · Overscanned inside Pass 1.5 optics",
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
fun PhysicsTrayContent(
    controls: DarkroomControlsState,
    showTelemetryCard: Boolean,
    hasLoadedNegative: Boolean,
    onSelectEmulsionMode: (EmulsionMode) -> Unit,
    onSelectXRayStage: (XRayStage) -> Unit,
    onToggleTelemetryCard: () -> Unit,
    onOpenMicroscope: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                    EmulsionMode.MONTE_CARLO to "Monte Carlo"
                ),
                selected = controls.emulsionMode,
                onSelect = onSelectEmulsionMode,
                useBlueAccent = true,
                height = 34.dp
            )

            OneUiPill(
                label = "3D Microscope",
                selected = false,
                onClick = onOpenMicroscope,
                iconRes = R.drawable.ic_agx_microscope,
                enabled = hasLoadedNegative,
                height = 34.dp
            )

            OneUiPill(
                label = "Telemetry",
                selected = showTelemetryCard,
                onClick = onToggleTelemetryCard,
                height = 34.dp
            )
        }

        // X-Ray inspection stage pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val xrayOptions = listOf(
                XRayStage.FINAL to "Final",
                XRayStage.PASS1_LINEAR_RAW to "Linear RAW",
                XRayStage.PASS1_5_LENS_OPTICS to "Lens Optics",
                XRayStage.PASS2_HALATION_MAP to "Halation",
                XRayStage.PASS3_EMULSION_DENSITY to "Negative"
            )
            xrayOptions.forEach { (stage, label) ->
                OneUiPill(
                    label = label,
                    selected = controls.xrayStage == stage,
                    onClick = { onSelectXRayStage(stage) },
                    height = 30.dp,
                    horizontalPadding = 10.dp
                )
            }
        }
    }
}
