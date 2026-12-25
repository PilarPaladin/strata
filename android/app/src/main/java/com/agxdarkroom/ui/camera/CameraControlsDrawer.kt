package com.agxdarkroom.ui.camera

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiRulerDial
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.OneUiToolTray
import com.agxdarkroom.ui.components.QuartzDateStampControls
import com.agxdarkroom.ui.components.QuartzDateStampUi
import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class CameraControlsTab(val label: String) {
    FILM("Film"),
    LENS("Lens"),
    DATE("Date"),
    PRO_3A("Pro 3A")
}

internal enum class ProControlDial { EV, ISO, SPEED, FOCUS }

@Composable
internal fun BoxScope.CameraControlsDrawer(
    visible: Boolean,
    controlsTab: CameraControlsTab,
    onSelectControlsTab: (CameraControlsTab) -> Unit,
    activeStock: FilmStock,
    onSelectStock: (FilmStock) -> Unit,
    activeLensPrefId: Int,
    resolvedPatentLens: LensProfile,
    activeOpticalStopF: Float,
    onSelectLensPrefId: (Int) -> Unit,
    onSelectPatentProfile: (LensProfile) -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    dateStampMode: Int,
    dateStampFormat: Int,
    dateStampCustomYear: Int,
    todayDate: NegativeMetadataResolver.CalendarDate,
    onDateStampModeChange: (Int) -> Unit,
    onDateStampFormatChange: (Int) -> Unit,
    onDateStampCustomYearChange: (Int) -> Unit,
    selectedLens: VerifiedRawLens?,
    manual3A: Manual3AConfig,
    onManual3AChange: (Manual3AConfig) -> Unit,
    activeProDial: ProControlDial,
    onSelectProDial: (ProControlDial) -> Unit,
    shutterExp: Float,
    onShutterExpChange: (Float) -> Unit,
    onOpenAbout: () -> Unit
) {
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
        OneUiToolTray(
            visible = visible,
            minHeight = 124.dp
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Drawer Section Tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CameraControlsTab.entries.forEach { tab ->
                        val tabLabel = if (tab == CameraControlsTab.DATE && dateStampMode != DateStampMode.OFF.id) {
                            val badge = QuartzDateStampUi.formatCompactBadge(dateStampMode, dateStampCustomYear)
                            if (badge == "DATE") "Date · ON" else "Date · $badge"
                        } else {
                            tab.label
                        }
                        OneUiPill(
                            label = tabLabel,
                            selected = controlsTab == tab,
                            onClick = { onSelectControlsTab(tab) },
                            useBlueAccent = true,
                            height = 30.dp,
                            horizontalPadding = 10.dp
                        )
                    }
                }

                HorizontalDivider(color = OneUiTokens.Hairline)

                AnimatedContent(
                    targetState = controlsTab,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
                    label = "cameraControlsDrawerTab"
                ) { tab ->
                    when (tab) {
                        CameraControlsTab.FILM -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FilmStock.entries.forEach { stock ->
                                        OneUiPill(
                                            label = stock.shortName,
                                            selected = stock == activeStock,
                                            onClick = { onSelectStock(stock) },
                                            height = 34.dp
                                        )
                                    }
                                }
                                val processTag = when {
                                    activeStock.isMonochrome -> "B&W"
                                    activeStock.isSlide -> "E-6"
                                    else -> "C-41"
                                }
                                Text(
                                    text = "${activeStock.displayName} · $processTag · ${activeStock.nativeKelvin}K · Live 33³ LUT",
                                    style = OneUiTokens.BarLabelStyle,
                                    color = if (activeStock == FilmStock.SUPERIA_400) OneUiTokens.SuperiaGreen else OneUiTokens.TextSecondary
                                )
                            }
                        }

                        CameraControlsTab.LENS -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OneUiPill(
                                        label = "Native Off",
                                        selected = activeLensPrefId == LensProfile.NATIVE_OFF.id,
                                        onClick = { onSelectLensPrefId(LensProfile.NATIVE_OFF.id) },
                                        height = 32.dp
                                    )
                                    OneUiPill(
                                        label = "Auto-Pair",
                                        selected = activeLensPrefId == LensProfile.AUTO_PAIR_PREF_ID,
                                        onClick = { onSelectLensPrefId(LensProfile.AUTO_PAIR_PREF_ID) },
                                        useBlueAccent = true,
                                        height = 32.dp
                                    )
                                    LensProfile.entries
                                        .filter { it != LensProfile.NATIVE_OFF }
                                        .forEach { profile ->
                                            OneUiPill(
                                                label = profile.shortName,
                                                selected = activeLensPrefId == profile.id,
                                                onClick = { onSelectPatentProfile(profile) },
                                                height = 32.dp
                                            )
                                        }
                                }
                                if (resolvedPatentLens != LensProfile.NATIVE_OFF) {
                                    if (resolvedPatentLens.isFixedAperture) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(OneUiTokens.CardShape)
                                                .background(OneUiTokens.ChipInactive)
                                                .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
                                                .padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = "Fixed f/${resolvedPatentLens.minFNumber.roundToInt()} · ${resolvedPatentLens.displayName}",
                                                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                                                color = OneUiTokens.TextPrimary
                                            )
                                            Text(
                                                text = "Single-element plastic meniscus — fixed aperture saved to recipe",
                                                style = OneUiTokens.BarLabelStyle,
                                                color = OneUiTokens.TextSecondary
                                            )
                                        }
                                    } else {
                                        val minF = resolvedPatentLens.minFNumber
                                        val maxF = resolvedPatentLens.maxFNumber.coerceAtLeast(minF + 0.2f)
                                        OneUiRulerDial(
                                            label = "Optical Stop (${resolvedPatentLens.shortName})",
                                            value = activeOpticalStopF.coerceIn(minF, maxF),
                                            valueRange = minF..maxF,
                                            step = 0.2f,
                                            defaultValue = minF.coerceAtLeast(2.0f).coerceAtMost(maxF),
                                            onValueChange = onOpticalStopChange,
                                            valueFormatter = { "f/%.1f".format(it) },
                                            helperText = "Controls spherical glow, coma, flare & vignetting — no fake bokeh"
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "Native phone optics · Select a classic 35mm or disposable lens to save into shot recipe",
                                        style = OneUiTokens.BarLabelStyle,
                                        color = OneUiTokens.TextSecondary
                                    )
                                }
                            }
                        }

                        CameraControlsTab.DATE -> {
                            QuartzDateStampControls(
                                mode = dateStampMode,
                                format = dateStampFormat,
                                customYear = dateStampCustomYear,
                                resolvedYear = todayDate.year,
                                resolvedMonth = todayDate.month,
                                resolvedDay = todayDate.day,
                                onModeChange = onDateStampModeChange,
                                onFormatChange = onDateStampFormatChange,
                                onCustomYearChange = onDateStampCustomYearChange,
                                helperNote = "Camera data-back imprint across all stocks · editable non-destructively in Darkroom"
                            )
                        }

                        CameraControlsTab.PRO_3A -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val evLabel = if (manual3A.evCompSteps == 0) "EV" else "%+.1f".format(manual3A.evCompSteps / 10f)
                                    ProParamChip(
                                        label = evLabel,
                                        active = activeProDial == ProControlDial.EV,
                                        onClick = { onSelectProDial(ProControlDial.EV) }
                                    )
                                    ProParamChip(
                                        label = if (manual3A.manualExposureEnabled) "ISO ${manual3A.analogIso}" else "ISO",
                                        active = activeProDial == ProControlDial.ISO,
                                        onClick = {
                                            if (activeProDial == ProControlDial.ISO && manual3A.manualExposureEnabled) {
                                                onManual3AChange(manual3A.copy(manualExposureEnabled = false))
                                            } else {
                                                onSelectProDial(ProControlDial.ISO)
                                            }
                                        }
                                    )
                                    val shutterDenom = (1.0 / 2.0.pow(shutterExp.toDouble())).roundToInt().coerceAtLeast(1)
                                    ProParamChip(
                                        label = if (manual3A.manualExposureEnabled) "1/$shutterDenom" else "SPEED",
                                        active = activeProDial == ProControlDial.SPEED,
                                        onClick = {
                                            if (activeProDial == ProControlDial.SPEED && manual3A.manualExposureEnabled) {
                                                onManual3AChange(manual3A.copy(manualExposureEnabled = false))
                                            } else {
                                                onSelectProDial(ProControlDial.SPEED)
                                            }
                                        }
                                    )
                                    ProParamChip(
                                        label = if (manual3A.manualFocusEnabled) "MF" else "FOCUS",
                                        active = activeProDial == ProControlDial.FOCUS,
                                        onClick = {
                                            if (activeProDial == ProControlDial.FOCUS && manual3A.manualFocusEnabled) {
                                                onManual3AChange(manual3A.copy(manualFocusEnabled = false))
                                            } else {
                                                onSelectProDial(ProControlDial.FOCUS)
                                            }
                                        }
                                    )
                                    ProParamChip(
                                        label = "AE-L",
                                        active = manual3A.aeLocked,
                                        onClick = { onManual3AChange(manual3A.copy(aeLocked = !manual3A.aeLocked)) }
                                    )
                                    ProParamChip(
                                        label = "AWB-L",
                                        active = manual3A.awbLocked,
                                        onClick = { onManual3AChange(manual3A.copy(awbLocked = !manual3A.awbLocked)) }
                                    )
                                }

                                when (activeProDial) {
                                    ProControlDial.EV -> OneUiRulerDial(
                                        label = "Exposure Compensation (EV)",
                                        value = manual3A.evCompSteps / 10.0f,
                                        valueRange = -2.0f..2.0f,
                                        step = 0.1f,
                                        defaultValue = 0.0f,
                                        onValueChange = { ev ->
                                            onManual3AChange(
                                                manual3A.copy(
                                                    manualExposureEnabled = false,
                                                    evCompSteps = (ev * 10f).roundToInt().coerceIn(-20, 20)
                                                )
                                            )
                                        },
                                        valueFormatter = { "%+.1f EV".format(it) }
                                    )

                                    ProControlDial.ISO -> {
                                        val isoMin = (selectedLens?.isoMin ?: 50).toFloat()
                                        val isoMax = (selectedLens?.isoMax ?: 3200).toFloat()
                                        OneUiRulerDial(
                                            label = if (manual3A.manualExposureEnabled) "Analog ISO (Manual)" else "Analog ISO (Auto)",
                                            value = manual3A.analogIso.toFloat().coerceIn(isoMin, isoMax),
                                            valueRange = isoMin..isoMax,
                                            step = 50f,
                                            defaultValue = 200f.coerceIn(isoMin, isoMax),
                                            onValueChange = {
                                                onManual3AChange(
                                                    manual3A.copy(
                                                        manualExposureEnabled = true,
                                                        analogIso = it.roundToInt()
                                                    )
                                                )
                                            },
                                            valueFormatter = { "ISO ${it.roundToInt()}" }
                                        )
                                    }

                                    ProControlDial.SPEED -> OneUiRulerDial(
                                        label = if (manual3A.manualExposureEnabled) "Shutter Speed (Manual)" else "Shutter Speed (Auto)",
                                        value = shutterExp,
                                        valueRange = -12f..-1f,
                                        step = 0.5f,
                                        defaultValue = -6f,
                                        onValueChange = { exp ->
                                            onShutterExpChange(exp)
                                            onManual3AChange(
                                                manual3A.copy(
                                                    manualExposureEnabled = true,
                                                    shutterTimeNs = (2.0.pow(exp.toDouble()) * 1_000_000_000.0).toLong()
                                                )
                                            )
                                        },
                                        valueFormatter = { exp ->
                                            val denom = (1.0 / 2.0.pow(exp.toDouble())).roundToInt().coerceAtLeast(1)
                                            "1/${denom}s"
                                        }
                                    )

                                    ProControlDial.FOCUS -> {
                                        val maxDiopters = (selectedLens?.minFocusDistance ?: 10f).coerceAtLeast(1f)
                                        OneUiRulerDial(
                                            label = if (manual3A.manualFocusEnabled) "Manual Focus (0 = ∞)" else "Auto Focus",
                                            value = manual3A.focusDistanceDiopters.coerceIn(0f, maxDiopters),
                                            valueRange = 0f..maxDiopters,
                                            step = 0.25f,
                                            defaultValue = 0f,
                                            onValueChange = {
                                                onManual3AChange(
                                                    manual3A.copy(
                                                        manualFocusEnabled = true,
                                                        focusDistanceDiopters = it
                                                    )
                                                )
                                            },
                                            valueFormatter = { "${"%.2f".format(it)} D" }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = OneUiTokens.Hairline)

                // Tucked-away About Strata row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(OneUiTokens.PillShape)
                        .clickable(onClick = onOpenAbout)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "About Strata",
                        style = OneUiTokens.PillStyle,
                        color = OneUiTokens.TextSecondary
                    )
                    Text(
                        text = "Info ›",
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.TickMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun ProParamChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (active) OneUiTokens.SamsungBlue else OneUiTokens.ChipInactive,
        animationSpec = tween(150),
        label = "proParamBg"
    )
    val fg by animateColorAsState(
        targetValue = if (active) OneUiTokens.TextPrimary else OneUiTokens.TextSecondary,
        animationSpec = tween(150),
        label = "proParamFg"
    )
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(OneUiTokens.PillShape)
            .background(bg)
            .border(
                width = if (active) 0.dp else 1.dp,
                color = if (active) Color.Transparent else OneUiTokens.Hairline,
                shape = OneUiTokens.PillShape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = OneUiTokens.TabularCaptionStyle.copy(
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1
        )
    }
}
