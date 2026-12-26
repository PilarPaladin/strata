package com.agxdarkroom.ui.darkroom

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Minimal One UI 9 Darkroom Top Bar (directly beneath `statusBarsPadding()`):
 * - Left: `<` Back button + Split Compare (`<|>`) toggle button (`accentPrimary` when active)
 * - Center: Compact `RAW | POS | NEG` segmented pill (static active highlight, shared component)
 * - Right: `Save` text button + `⋮` 3-dot overflow menu (`Telemetry HUD`, `Import DNG…`, `About Strata`)
 */
@Composable
fun DarkroomTopBar(
    previewMode: DarkroomPreviewMode,
    hasLoadedNegative: Boolean,
    splitCompareActive: Boolean,
    saveEnabled: Boolean,
    telemetryHudActive: Boolean,
    overflowMenuExpanded: Boolean,
    onBackClick: () -> Unit,
    onToggleSplitCompare: () -> Unit,
    onSelectPreviewMode: (DarkroomPreviewMode) -> Unit,
    onSaveClick: () -> Unit,
    onOverflowExpandedChange: (Boolean) -> Unit,
    onToggleTelemetryHud: () -> Unit,
    onImportDng: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val haptic = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 8.dp)
    ) {
        // Left: Back + Split Compare
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_back,
                contentDescription = "Back",
                onClick = onBackClick,
                size = 38.dp,
                iconSize = 20.dp
            )
            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_split,
                contentDescription = "Split Compare",
                onClick = onToggleSplitCompare,
                size = 38.dp,
                iconSize = 20.dp,
                tint = if (splitCompareActive) colors.accentPrimary else colors.textPrimary
            )
        }

        // Center: Compact RAW | POS | NEG segmented pill (matching Film Roll Viewer)
        if (hasLoadedNegative) {
            StrataSurfacePill(
                height = 34.dp,
                backgroundColor = colors.surfaceCapsule,
                modifier = Modifier.align(Alignment.Center)
            ) {
                StrataGlidingSegmentedPill(
                    options = listOf(
                        DarkroomPreviewMode.RAW to "RAW",
                        DarkroomPreviewMode.POS to "POS",
                        DarkroomPreviewMode.NEG to "NEG"
                    ),
                    selected = previewMode,
                    onSelect = { next ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectPreviewMode(next)
                    },
                    height = 34.dp,
                    innerPadding = 3.dp,
                    itemHorizontalPadding = 10.dp,
                    activeFillColor = colors.surfaceChipFilled,
                    activeTextColor = colors.onSurfaceChipFilled,
                    inactiveTextColor = colors.textSecondary,
                    fontSize = 11.sp
                )
            }
        }

        // Right: Save text button + 3-dot overflow menu
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            Box(
                modifier = Modifier
                    .height(38.dp)
                    .clip(CircleShape)
                    .strataPressable(
                        enabled = saveEnabled,
                        pressedScale = 0.92f,
                        onClick = onSaveClick
                    )
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Save",
                    style = typography.listValue.copy(
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = if (saveEnabled) colors.textPrimary else colors.textMuted,
                    maxLines = 1
                )
            }

            Box {
                StrataPillCircleButton(
                    iconRes = R.drawable.ic_agx_more_vert,
                    contentDescription = "More options",
                    onClick = { onOverflowExpandedChange(true) },
                    size = 38.dp,
                    iconSize = 20.dp
                )

                DarkroomOverflowMenu(
                    expanded = overflowMenuExpanded,
                    telemetryHudActive = telemetryHudActive,
                    onDismiss = { onOverflowExpandedChange(false) },
                    onToggleTelemetryHud = {
                        onOverflowExpandedChange(false)
                        onToggleTelemetryHud()
                    },
                    onImportDng = {
                        onOverflowExpandedChange(false)
                        onImportDng()
                    },
                    onOpenAbout = {
                        onOverflowExpandedChange(false)
                        onOpenAbout()
                    }
                )
            }
        }
    }
}

@Composable
private fun DarkroomOverflowMenu(
    expanded: Boolean,
    telemetryHudActive: Boolean,
    onDismiss: () -> Unit,
    onToggleTelemetryHud: () -> Unit,
    onImportDng: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val menuShape = RoundedCornerShape(20.dp)

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceSheetGroup,
        shape = menuShape,
        modifier = Modifier
            .widthIn(min = 212.dp)
            .border(0.75.dp, colors.hairlineBorder, menuShape)
    ) {
        // Telemetry HUD with active accentPrimary dot
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleTelemetryHud)
                .padding(horizontal = 16.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Telemetry HUD",
                style = typography.listValue,
                color = if (telemetryHudActive) colors.accentPrimary else colors.textPrimary
            )
            if (telemetryHudActive) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colors.accentPrimary)
                )
            }
        }

        DarkroomMenuRow(label = "Import DNG…", onClick = onImportDng)

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 14.dp),
            thickness = 0.75.dp,
            color = colors.sheetDivider
        )

        DarkroomMenuRow(
            label = "About Strata",
            color = colors.textSecondary,
            onClick = onOpenAbout
        )
    }
}

@Composable
private fun DarkroomMenuRow(
    label: String,
    color: androidx.compose.ui.graphics.Color = StrataTheme.colors.textPrimary,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp)
    ) {
        Text(
            text = label,
            style = StrataTheme.typography.listValue,
            color = color
        )
    }
}
