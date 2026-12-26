package com.agxdarkroom.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Technical deep-dive sheet explaining Strata's Vulkan 1.1+ Compute optical & photochemical engine.
 * Styled strictly with One UI 9 [StrataTheme] tokens (zero royal blue).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EngineInfoSheet(
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val spacing = StrataTheme.spacing
    val hostSafeBottom = strataSafeBottomInsetDp()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceSheet,
        shape = shapes.sheetTop,
        contentWindowInsets = { WindowInsets(0) },
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(colors.textMuted)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp, bottom = hostSafeBottom + spacing.sheetBottomBuffer),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Engine Architecture",
                        style = typography.sheetTitle,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Vulkan 1.1+ Compute · Linear ACEScg (AP1)",
                        style = typography.caption,
                        color = colors.accentPrimary
                    )
                }
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(shapes.capsule)
                        .background(colors.surfaceChipFilled)
                        .strataPressable(pressedScale = 0.94f, onClick = onDismiss)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Done",
                        style = typography.chipLabelActive,
                        color = colors.onSurfaceChipFilled
                    )
                }
            }

            HorizontalDivider(thickness = 0.75.dp, color = colors.sheetDivider)

            InfoSectionCard(
                title = "Pass 1 · Dual-Format Linear RAW Calibration",
                body = "Ingests both 1-channel Bayer CFA DNGs (with pre-demosaic Big-Endian OpcodeList2 GainMaps + Malvar-He-Cutler demosaicing) and 16-bit Samsung DNG 1.7 JPEG-XL LinearRaw frames. Transforms camera-native linear values via dual-illuminant ColorMatrix / ForwardMatrix and BaselineExposure into wide-gamut Linear ACEScg (AP1) RGBA16F buffers."
            )

            InfoSectionCard(
                title = "Pass 1.5 · 9-Wavelength CIE 1931 Patent Lens Raytracing",
                body = "Optional pre-film light transport built from published optical patent element prescriptions (Summilux-M 35 f/1.4, Distagon Super Speed 35 T1.3, Nikkor-O 35 f/2, Biogon 35 f/2.8) plus a fixed-aperture 30mm f/10 single-element plastic disposable meniscus profile. Offline 3D Snell's-law raytracing integrates 9 spectral wavelengths (400–680 nm) against CIE 1931 LMS curves, driving Brown-Conrady distortion, spectral LCA, outer-corner coma, vignetted spherical-aberration glow, and two-bounce iris ghosts."
            )

            InfoSectionCard(
                title = "Physical Quartz Data-Back & Pass 2 Red-Base Halation",
                body = "Optional body-level Quartz Date Stamp projects 7-segment amber-red LED light directly into Linear ACEScg before halation and grain, so the date naturally halates, picks up silver-halide grain, and renders glowing silver-white on Tri-X 400. Pass 2 simulates bright long-wavelength photons penetrating through the tri-pack emulsion, reflecting off the film base, and scattering back into the red-sensitive layer."
            )

            InfoSectionCard(
                title = "Pass 3A · Hybrid Engine (~30 ms Live Preview & Daily Mode)",
                body = "Analytical 3-layer Hurter & Driffield (H&D) characteristic curves numerically calibrated via film-cli against Strata's Direct Monte Carlo physics across all six stocks (Portra 400, CineStill 800T, Tri-X 400, Velvia 50, Gold 200, and Fujifilm Superia X-TRA 400). Pairs calibrated dye-density response with correlated multi-octave procedural film grain, Pass 1.5 lens optics, Pass 2 halation, and Pass 3C Spatial DIR acutance."
            )

            InfoSectionCard(
                title = "Pass 3B · Full-Res Direct Monte Carlo (16B Physical 35mm Reference)",
                body = "Literal 3-stratum (Fast / Med / Slow) overlapping dye-cloud simulation anchored to a resolution-independent 16B full-frame 35mm Portra 400 baseline dynamically scaled across sensor resolutions with stock-relative density ratios. Evaluates stateless PCG32 crystals with Box-Muller log-normal capture cross-sections, Beer-Lambert depth attenuation, exact Erlang-4 4-photon arrival thresholds, spontaneous chemical fog, Nutting additive optical density, Pass 3C Spatial DIR acutance, and adaptive 65–85 ms/sub VkQueryPool GPU chunking."
            )

            InfoSectionCard(
                title = "Lab Photochemistry · Push/Pull & Bleach Bypass",
                body = "Push/Pull (-2 to +3 stops) models physical developer bath time in Pass 3: fast/medium speed strata gain +0.72 stops while slow shadow strata gain +0.35 stops, raising contrast gamma, spontaneous chemical fog, oxidized-developer dye-cloud grain radius, and Pass 3C DIR acutance. Bleach Bypass (0–100% on color C-41/E-6 stocks) runs purely in Pass 4 on cached Pass 3 optical density, retaining opaque neutral metallic silver density."
            )

            InfoSectionCard(
                title = "Pass 4 · Display P3 & sRGB Output Transform",
                body = "Soft gamut-maps Linear ACEScg into Display P3 / sRGB with D_min + fog anchored print tone curves, Black Point shadow toe control, and full Strata recipe EXIF tagging."
            )
        }
    }
}

/**
 * Legacy entry point preserved for callers; delegates directly to the One UI 9 [AboutStrataSheet].
 */
@Composable
fun AboutAgxSheet(
    onDismiss: () -> Unit
) {
    AboutStrataSheet(onDismiss = onDismiss)
}

@Composable
private fun InfoSectionCard(
    title: String,
    body: String
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.sheetGroup)
            .background(colors.surfaceSheetGroup)
            .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = title,
            style = typography.listValue,
            color = colors.textPrimary
        )
        Text(
            text = body,
            style = typography.caption.copy(lineHeight = 17.sp),
            color = colors.textSecondary
        )
    }
}
