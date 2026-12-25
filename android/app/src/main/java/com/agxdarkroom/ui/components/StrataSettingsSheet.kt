package com.agxdarkroom.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.BuildConfig
import com.agxdarkroom.ui.theme.StrataTheme

private const val STRATA_GITHUB_URL = "https://github.com/PilarPaladin/strata"
private const val STRATA_PRIVACY_URL = "https://github.com/PilarPaladin/strata/blob/main/PRIVACY.md"
private const val STRATA_LICENSE_URL = "https://github.com/PilarPaladin/strata/blob/main/LICENSE"

/**
 * Native One UI 9 modal bottom sheet for Strata Settings & About.
 * Uses a clean grouped list inside [StrataTheme.colors.surfaceSheetGroup].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StrataSettingsSheet(
    gridOverlayOn: Boolean,
    onToggleGridOverlay: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val uriHandler = LocalUriHandler.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceSheet,
        shape = shapes.sheetTop,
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
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header: Strata + version on left, crisp white Done pill on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                }

                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(shapes.capsule)
                        .background(colors.surfaceChipFilled)
                        .strataPressable(pressedScale = 0.92f, onClick = onDismiss)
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

            // Camera preference group (Rule-of-thirds grid lines)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleGridOverlay(!gridOverlayOn) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Grid lines",
                        style = typography.listValue,
                        color = colors.textPrimary
                    )
                    Switch(
                        checked = gridOverlayOn,
                        onCheckedChange = onToggleGridOverlay,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onSurfaceChipFilled,
                            checkedTrackColor = colors.accentPrimary,
                            uncheckedThumbColor = colors.textSecondary,
                            uncheckedTrackColor = colors.surfaceCapsule,
                            uncheckedBorderColor = colors.hairlineBorder
                        )
                    )
                }
            }

            // Single One UI grouped About key-value list
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                SettingsGroupRow(
                    key = "Pipeline",
                    value = "Vulkan 1.1+ Compute · ACEScg"
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.75.dp,
                    color = colors.sheetDivider
                )
                SettingsGroupRow(
                    key = "Emulsion",
                    value = "16B Direct Monte Carlo & Hybrid"
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.75.dp,
                    color = colors.sheetDivider
                )
                SettingsGroupRow(
                    key = "Privacy",
                    value = "100% on-device · Offline ↗",
                    onClick = { runCatching { uriHandler.openUri(STRATA_PRIVACY_URL) } }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.75.dp,
                    color = colors.sheetDivider
                )
                SettingsGroupRow(
                    key = "Source Code",
                    value = "github.com/PilarPaladin/strata ↗",
                    onClick = { runCatching { uriHandler.openUri(STRATA_GITHUB_URL) } }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.75.dp,
                    color = colors.sheetDivider
                )
                SettingsGroupRow(
                    key = "License",
                    value = "GPL-3.0 ↗",
                    onClick = { runCatching { uriHandler.openUri(STRATA_LICENSE_URL) } }
                )
            }

            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}

@Composable
private fun SettingsGroupRow(
    key: String,
    value: String,
    onClick: (() -> Unit)? = null
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val rowModifier = if (onClick != null) {
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    }

    Row(
        modifier = rowModifier,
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
