package com.agxdarkroom.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.BuildConfig

private const val STRATA_GITHUB_URL = "https://github.com/PilarPaladin/strata"
private const val STRATA_PRIVACY_URL = "https://github.com/PilarPaladin/strata/blob/main/PRIVACY.md"
private const val STRATA_LICENSE_URL = "https://github.com/PilarPaladin/strata/blob/main/LICENSE"

/**
 * Technical deep-dive sheet explaining Strata's Vulkan 1.3 Compute optical & photochemical engine.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EngineInfoSheet(
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = OneUiTokens.TraySurface,
        shape = OneUiTokens.TopSheetShape
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Engine Architecture", style = OneUiTokens.TitleStyle, color = OneUiTokens.TextPrimary)
                    Text(
                        "Vulkan 1.1+ Compute · Linear ACEScg (AP1)",
                        style = OneUiTokens.BarLabelStyle,
                        color = OneUiTokens.SamsungBlue
                    )
                }
                OneUiPill(label = "Done", selected = true, onClick = onDismiss, height = 32.dp)
            }

            HorizontalDivider(color = OneUiTokens.Hairline)

            InfoSectionCard(
                title = "Pass 1 · Dual-Format Linear RAW Calibration",
                body = "Ingests both 1-channel Bayer CFA DNGs (with pre-demosaic Big-Endian OpcodeList2 GainMaps + Malvar-He-Cutler demosaicing) and 16-bit Samsung DNG 1.7 JPEG-XL LinearRaw frames. Transforms camera-native linear values via dual-illuminant ColorMatrix / ForwardMatrix and BaselineExposure into wide-gamut Linear ACEScg (AP1) RGBA16F buffers."
            )

            InfoSectionCard(
                title = "Pass 1.5 · 9-Wavelength CIE 1931 Patent Lens Raytracing",
                body = "Optional pre-film light transport built from published optical patent element prescriptions (Summilux-M 35 f/1.4, Distagon Super Speed 35 T1.3, Nikkor-O 35 f/2, Biogon 35 f/2.8) plus a fixed-aperture 30mm f/10 single-element plastic disposable meniscus profile. Offline 3D Snell's-law raytracing integrates 9 spectral wavelengths (400–680 nm) against CIE 1931 LMS curves, driving Brown-Conrady distortion, spectral LCA, outer-corner coma, vignetted spherical-aberration glow, and two-bounce iris ghosts — overscanned directly from uncropped 24mm sensor data into 35mm framing."
            )

            InfoSectionCard(
                title = "Physical Quartz Data-Back & Pass 2 Red-Base Halation",
                body = "Optional body-level Quartz Date Stamp projects 7-segment amber-red LED light directly into Linear ACEScg before halation and grain, so the date naturally halates, picks up silver-halide grain, and renders glowing silver-white on Tri-X 400. Pass 2 simulates bright long-wavelength photons penetrating through the tri-pack emulsion, reflecting off the film base, and scattering back into the red-sensitive layer — producing authentic cine-film halation around specular highlights (most vivid on remjet-removed CineStill 800T)."
            )

            InfoSectionCard(
                title = "Pass 3A · Hybrid Engine (~30 ms Live Preview & Daily Mode)",
                body = "Analytical 3-layer Hurter & Driffield (H&D) characteristic curves numerically calibrated via film-cli against Strata's Direct Monte Carlo physics across all six stocks (Portra 400, CineStill 800T, Tri-X 400, Velvia 50, Gold 200, and Fujifilm Superia X-TRA 400). Pairs calibrated dye-density tone and color response with correlated multi-octave procedural film grain, Pass 1.5 lens optics, Pass 2 halation, and Pass 3C Spatial DIR acutance — enabling instant ~30 ms live slider scrubbing on a 2 MP proxy and fast full-res daily prints."
            )

            InfoSectionCard(
                title = "Pass 3B · Full-Res Direct Monte Carlo (16B Physical 35mm Reference)",
                body = "Literal 3-stratum (Fast / Med / Slow) overlapping dye-cloud simulation anchored to a resolution-independent 16B full-frame 35mm Portra 400 baseline dynamically scaled across Galaxy S23–S26 RAW sensors (10 MP, 12 MP, 12.5 MP) with stock-relative density ratios (coarser CineStill 800T ~10.5B, Gold 200 ~15.7B, Portra 400 ~16B, finer Velvia 50 ~20.9B, monochrome Tri-X 400 ~9.1B). Evaluates stateless PCG32 crystals with Box-Muller log-normal r² tabular / r³ cubic capture cross-sections, Beer-Lambert depth attenuation, exact Erlang-4 4-photon arrival thresholds, spontaneous chemical fog (p_fog), Nutting additive optical density, Pass 3C Spatial DIR Mackie-line acutance, adaptive 65–85 ms/sub VkQueryPool GPU chunking, and Pass3CacheKey VRAM caching for instant ~3 ms NEG/POS flips, Bleach Bypass, CMY enlarger, and Gallery exports."
            )

            InfoSectionCard(
                title = "Lab Photochemistry · Push/Pull & Bleach Bypass",
                body = "Push/Pull (-2 to +3 stops) models physical developer bath time in Pass 3: fast/medium speed strata gain +0.72 stops while slow shadow strata gain +0.35 stops, raising contrast gamma, spontaneous chemical fog (p_fog), oxidized-developer dye-cloud grain radius, and Pass 3C DIR acutance. Bleach Bypass (0–100% on color C-41/E-6 stocks) runs purely in Pass 4 on cached Pass 3 optical density, retaining opaque neutral metallic silver density (D_Ag) for steely desaturation and deep blacks while hitting Pass3CacheKey for instant ~3 ms live scrubbing."
            )

            InfoSectionCard(
                title = "Pass 4 · 512×512 Tiled Display P3 HEIF & sRGB JPEG",
                body = "Soft gamut-maps Linear ACEScg into Display P3 P010 (10-bit YUV 4:2:0) and muxes 512×512 intra-coded HEVC tiles into an ISO/IEC 23008-12 HEIF 'grid' with canonical Display P3 ICC + nclx metadata. Default 8-bit Bayer-dithered Main Profile ensures full 1:1 Samsung Gallery pinch-to-zoom, alongside 10-bit Main10 Archival HEIC and libjpeg-turbo sRGB JPEG."
            )

            InfoSectionCard(
                title = "Adaptive GPU Chunking & Cross-GPU Vulkan 1.3 Portability",
                body = "Pass 3B starts with a conservative warmup submit and uses hardware VkQueryPool timestamps to hold each GPU submission within a 65–85 ms budget — scaling up when submits run under 55 ms on faster Adreno 750/830/840 or Exynos Xclipse GPUs, and throttling down immediately above 100 ms under thermal load to prevent VK_ERROR_DEVICE_LOST. All compute shaders use dynamic DNG metadata ingestion, strict synchronization barriers, and subgroup-size-independent math for full compatibility across both Qualcomm Snapdragon Adreno and international Samsung Exynos AMD RDNA Xclipse GPUs."
            )
        }
    }
}

/**
 * Consumer-friendly About sheet with plain-English features, version, license, and GitHub link.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutAgxSheet(
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val uriHandler = LocalUriHandler.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = OneUiTokens.TraySurface,
        shape = OneUiTokens.TopSheetShape
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Strata", style = OneUiTokens.TitleStyle, color = OneUiTokens.TextPrimary)
                    Text(
                        "Version ${BuildConfig.VERSION_NAME} · Open Source (GPL-3.0)",
                        style = OneUiTokens.TabularCaptionStyle,
                        color = OneUiTokens.TextSecondary
                    )
                }
                OneUiPill(label = "Done", selected = true, onClick = onDismiss, height = 32.dp)
            }

            Text(
                text = "A real physics-based analog film camera and darkroom that runs 100% privately on your phone's GPU — no cloud uploads, no fake filter presets, and no AI bokeh.",
                style = OneUiTokens.BarLabelStyle.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = OneUiTokens.TextPrimary
            )

            InfoSectionCard(
                title = "True 16-Bit RAW Capture & Virtual Film Roll",
                body = "Every shutter press captures an unprocessed 16-bit linear RAW negative straight into your private Film Roll, letting you inspect inverted film negatives on a lightbox before choosing what to print to your Gallery."
            )

            InfoSectionCard(
                title = "Real Film Chemistry & Classic 35mm Optics",
                body = "Develop shots through six classic film emulsions (Portra 400, CineStill 800T, Tri-X 400, Velvia 50, Gold 200, and Fujifilm Superia X-TRA 400), optional vintage 35mm patent glass or 30mm f/10 plastic disposable optics, and a body-level optical Quartz Date Stamp."
            )

            InfoSectionCard(
                title = "Interactive 3D Grain Microscope",
                body = "Pinch deep into any photo or open the 3D Microscope to inspect the actual silver-halide crystals and overlapping dye clouds stacked inside the 11-micron emulsion."
            )

            AboutLinkRow(
                title = "Source Code on GitHub",
                subtitle = STRATA_GITHUB_URL,
                onClick = { runCatching { uriHandler.openUri(STRATA_GITHUB_URL) } }
            )

            AboutLinkRow(
                title = "Privacy Policy",
                subtitle = "100% on-device · Zero internet permission",
                onClick = { runCatching { uriHandler.openUri(STRATA_PRIVACY_URL) } }
            )

            AboutLinkRow(
                title = "License (GPL-3.0)",
                subtitle = "GNU General Public License v3.0",
                onClick = { runCatching { uriHandler.openUri(STRATA_LICENSE_URL) } }
            )

            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun AboutLinkRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.ChipInactive)
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                color = OneUiTokens.TextPrimary
            )
            Text(
                text = subtitle,
                style = OneUiTokens.BarLabelStyle.copy(fontSize = 12.sp),
                color = OneUiTokens.SamsungBlue
            )
        }
        Text(
            text = "↗",
            style = OneUiTokens.PillStyle.copy(fontSize = 15.sp),
            color = OneUiTokens.TextSecondary
        )
    }
}

@Composable
private fun InfoSectionCard(
    title: String,
    body: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.ChipInactive)
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = title,
            style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
            color = OneUiTokens.TextPrimary
        )
        Text(
            text = body,
            style = OneUiTokens.BarLabelStyle.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = OneUiTokens.TextSecondary
        )
    }
}
