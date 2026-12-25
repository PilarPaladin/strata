package com.agxdarkroom.ui.filmroll

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.data.PurgePolicySettings
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.strataSafeBottomInsetDp
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.roundToInt

/**
 * Redesigned One UI 9 Auto-Purge Policy modal bottom sheet:
 * - Live Private Roll Storage meter with accentPrimary progress bar & protected Favorites count
 * - White-active segmented pills for Retention Age (Off, 7d, 14d, 30d) & Storage Cap (1 GB, 2 GB, 4 GB, None)
 * - Clean Purge Now + white Save pill buttons
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoPurgeSheet(
    initial: PurgePolicySettings,
    usedBytes: Long,
    totalCount: Int,
    favoriteCount: Int,
    onDismiss: () -> Unit,
    onSave: (PurgePolicySettings) -> Unit,
    onRunNow: (PurgePolicySettings) -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val spacing = StrataTheme.spacing
    val hostSafeBottom = strataSafeBottomInsetDp()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var days by remember { mutableIntStateOf(initial.autoPurgeDays) }
    var capMb by remember { mutableIntStateOf(initial.maxStorageCapMb) }

    val usedMb = (usedBytes / (1024.0 * 1024.0)).roundToInt().coerceAtLeast(0)
    val fillFraction by animateFloatAsState(
        targetValue = if (capMb > 0) (usedMb.toFloat() / capMb.toFloat()).coerceIn(0f, 1f) else 0.15f,
        animationSpec = motion.springMorph(),
        label = "storageMeterProgress"
    )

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
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp, bottom = hostSafeBottom + spacing.sheetBottomBuffer),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "Auto-Purge Policy",
                    style = typography.sheetTitle,
                    color = colors.textPrimary
                )
                Text(
                    text = "Cleans up old private DNGs while protecting Favorites and Gallery exports.",
                    style = typography.caption,
                    color = colors.textSecondary
                )
            }

            // Live Private Roll Storage Meter
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Private Roll Storage",
                        style = typography.listValue,
                        color = colors.textPrimary
                    )
                    val capLabel = when {
                        capMb <= 0 -> "Unlimited"
                        capMb >= 1024 -> "${capMb / 1024} GB"
                        else -> "$capMb MB"
                    }
                    Text(
                        text = "$usedMb MB / $capLabel",
                        style = typography.captionTabular,
                        color = colors.textPrimary
                    )
                }

                // Clean white storage meter progress bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceCapsule)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (usedMb > 0) fillFraction.coerceAtLeast(0.03f) else 0f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(colors.textPrimary)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$totalCount total RAW negatives",
                        style = typography.caption,
                        color = colors.textSecondary
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_strata_heart_filled),
                            contentDescription = null,
                            tint = if (favoriteCount > 0) colors.favoriteHeart else colors.textMuted,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "$favoriteCount Favorites protected",
                            style = typography.caption,
                            color = colors.textSecondary
                        )
                    }
                }
            }

            // Retention Age segmented selector (white active pill)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Retention Age",
                    style = typography.listValue,
                    color = colors.textPrimary
                )
                StrataSurfacePill(
                    modifier = Modifier.fillMaxWidth(),
                    height = 44.dp,
                    backgroundColor = colors.surfaceSheetGroup
                ) {
                    StrataGlidingSegmentedPill(
                        options = listOf(0 to "Off", 7 to "7d", 14 to "14d", 30 to "30d"),
                        selected = days,
                        onSelect = { days = it },
                        height = 44.dp,
                        innerPadding = 4.dp,
                        itemHorizontalPadding = 18.dp,
                        activeFillColor = colors.surfaceChipFilled,
                        activeTextColor = colors.onSurfaceChipFilled,
                        inactiveTextColor = colors.textSecondary,
                        fontSize = 13.sp
                    )
                }
            }

            // Storage Cap segmented selector (white active pill)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Storage Cap",
                    style = typography.listValue,
                    color = colors.textPrimary
                )
                StrataSurfacePill(
                    modifier = Modifier.fillMaxWidth(),
                    height = 44.dp,
                    backgroundColor = colors.surfaceSheetGroup
                ) {
                    StrataGlidingSegmentedPill(
                        options = listOf(1024 to "1 GB", 2048 to "2 GB", 4096 to "4 GB", 0 to "None"),
                        selected = capMb,
                        onSelect = { capMb = it },
                        height = 44.dp,
                        innerPadding = 4.dp,
                        itemHorizontalPadding = 16.dp,
                        activeFillColor = colors.surfaceChipFilled,
                        activeTextColor = colors.onSurfaceChipFilled,
                        inactiveTextColor = colors.textSecondary,
                        fontSize = 13.sp
                    )
                }
            }

            // Bottom Action Row: Purge Now + Save
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(shapes.capsule)
                        .background(colors.surfaceSheetGroup)
                        .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                        .strataPressable(pressedScale = 0.96f) {
                            onRunNow(PurgePolicySettings(days, capMb))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Purge Now",
                        style = typography.chipLabelActive,
                        color = colors.textPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(shapes.capsule)
                        .background(colors.surfaceChipFilled)
                        .strataPressable(pressedScale = 0.96f) {
                            onSave(PurgePolicySettings(days, capMb))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Save",
                        style = typography.chipLabelActive,
                        color = colors.onSurfaceChipFilled
                    )
                }
            }
        }
    }
}
