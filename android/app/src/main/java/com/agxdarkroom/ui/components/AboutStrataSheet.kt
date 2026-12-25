package com.agxdarkroom.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.BuildConfig
import com.agxdarkroom.R
import com.agxdarkroom.ui.theme.StrataTheme

private const val STRATA_GITHUB_URL = "https://github.com/PilarPaladin/strata"
private const val STRATA_PRIVACY_URL = "https://github.com/PilarPaladin/strata/blob/main/PRIVACY.md"
private const val STRATA_LICENSE_URL = "https://github.com/PilarPaladin/strata/blob/main/LICENSE"

/**
 * Redesigned One UI 9 About Strata sheet:
 * - Centered 3-layer Strata emblem, Strata + version, concise one-line description
 * - Compact surfaceSheetGroup engine specs table (Capture, Emulsion, Optics, Inspection)
 * - Clean tappable link rows for Source Code, Privacy, and License (zero blue links)
 * - Solid white Done pill
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutStrataSheet(
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val spacing = StrataTheme.spacing
    val hostSafeBottom = strataSafeBottomInsetDp()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val uriHandler = LocalUriHandler.current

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
                .padding(top = 8.dp, bottom = hostSafeBottom + spacing.sheetBottomBuffer),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Centered 3-layer Strata emblem + Title + Version + 1-line description
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.surfaceSheetGroup)
                        .border(0.75.dp, colors.hairlineBorder, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_strata_emblem),
                        contentDescription = "Strata emblem",
                        modifier = Modifier.size(34.dp)
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                    text = "Strata",
                    style = typography.sheetTitle,
                    color = colors.textPrimary
                )
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME}",
                    style = typography.sheetSubtitle,
                    color = colors.textSecondary
                )
                Text(
                    text = "Physically simulated 35mm analog film camera & darkroom.",
                    style = typography.caption,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp, start = 12.dp, end = 12.dp)
                )
            }

            // Compact Engine Specs Table
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                AboutSpecRow(key = "Capture", value = "16-bit Camera2 Linear RAW")
                SheetGroupDivider()
                AboutSpecRow(key = "Emulsion", value = "16B Direct Monte Carlo & Hybrid")
                SheetGroupDivider()
                AboutSpecRow(key = "Optics", value = "CIE 1931 Ray-Traced 35mm Glass")
                SheetGroupDivider()
                AboutSpecRow(key = "Inspection", value = "3D Micron Grain Microscope")
            }

            // Clean Tappable Links Group (no garish blue)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                AboutActionRow(
                    key = "Source Code",
                    value = "GitHub",
                    onClick = { runCatching { uriHandler.openUri(STRATA_GITHUB_URL) } }
                )
                SheetGroupDivider()
                AboutActionRow(
                    key = "Privacy",
                    value = "100% On-Device",
                    onClick = { runCatching { uriHandler.openUri(STRATA_PRIVACY_URL) } }
                )
                SheetGroupDivider()
                AboutActionRow(
                    key = "License",
                    value = "GPL-3.0",
                    onClick = { runCatching { uriHandler.openUri(STRATA_LICENSE_URL) } }
                )
            }

            // Crisp White Done Pill
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(shapes.capsule)
                    .background(colors.surfaceChipFilled)
                    .strataPressable(pressedScale = 0.96f, onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Done",
                    style = typography.chipLabelActive,
                    color = colors.onSurfaceChipFilled
                )
            }
        }
    }
}

@Composable
private fun SheetGroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.75.dp,
        color = StrataTheme.colors.sheetDivider
    )
}

@Composable
private fun AboutSpecRow(
    key: String,
    value: String
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = key,
            style = typography.listKey,
            color = colors.textSecondary
        )
        Text(
            text = value,
            style = typography.listValue,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}

@Composable
private fun AboutActionRow(
    key: String,
    value: String,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = key,
            style = typography.listValue,
            color = colors.textPrimary
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = value,
                style = typography.listKey,
                color = colors.textSecondary,
                maxLines = 1
            )
            Icon(
                painter = painterResource(R.drawable.ic_strata_chevron_right),
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
