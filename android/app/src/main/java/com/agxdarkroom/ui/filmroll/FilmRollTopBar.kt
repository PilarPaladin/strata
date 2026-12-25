package com.agxdarkroom.ui.filmroll

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Centered minimal One UI 9 Film Roll / Recycle Bin Top Bar:
 * - Left: `<` back button (returns to Camera, or returns from Recycle Bin to Film Roll)
 * - Center: "Film Roll" or "Recycle Bin" title + compact subtitle (`{count} · {sizeMB} MB` or `Favorites · {count} · {sizeMB} MB`)
 * - Right: Single `⋮` 3-dot overflow menu button
 */
@Composable
fun FilmRollTopBar(
    photoCount: Int,
    totalSizeMb: Int,
    favoritesOnly: Boolean,
    inRecycleBin: Boolean,
    trashedCount: Int,
    lightboxMode: LightboxViewMode,
    overflowMenuExpanded: Boolean,
    onBackClick: () -> Unit,
    onOverflowMenuExpandedChange: (Boolean) -> Unit,
    onSelectLightboxMode: (LightboxViewMode) -> Unit,
    onToggleFavoritesOnly: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    onEmptyRecycleBin: () -> Unit,
    onImportDngClick: () -> Unit,
    onOpenAutoPurge: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .padding(horizontal = 12.dp)
    ) {
        // Left: Back
        StrataPillCircleButton(
            iconRes = R.drawable.ic_agx_back,
            contentDescription = if (inRecycleBin) "Back to Film Roll" else "Back to Camera",
            onClick = onBackClick,
            size = 42.dp,
            iconSize = 22.dp,
            modifier = Modifier.align(Alignment.CenterStart)
        )

        // Center: Title + compact count/size subtitle
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = if (inRecycleBin) "Recycle Bin" else "Film Roll",
                style = typography.sheetTitle.copy(fontSize = 18.sp),
                color = colors.textPrimary,
                maxLines = 1
            )
            val subtitleText = when {
                inRecycleBin -> "$photoCount · $totalSizeMb MB · 30d retention"
                favoritesOnly -> "Favorites · $photoCount · $totalSizeMb MB"
                else -> "$photoCount · $totalSizeMb MB"
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!inRecycleBin && favoritesOnly) {
                    Icon(
                        painter = painterResource(R.drawable.ic_strata_heart_filled),
                        contentDescription = null,
                        tint = colors.favoriteHeart,
                        modifier = Modifier.size(10.dp)
                    )
                }
                Text(
                    text = subtitleText,
                    style = typography.captionTabular.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = if (!inRecycleBin && favoritesOnly) colors.textPrimary else colors.textSecondary,
                    maxLines = 1
                )
            }
        }

        // Right: Single 3-dot overflow menu button
        Box(modifier = Modifier.align(Alignment.CenterEnd)) {
            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_more_vert,
                contentDescription = if (inRecycleBin) "Recycle Bin menu" else "Film Roll menu",
                onClick = { onOverflowMenuExpandedChange(true) },
                size = 42.dp,
                iconSize = 22.dp
            )

            FilmRollOverflowMenu(
                expanded = overflowMenuExpanded,
                onDismiss = { onOverflowMenuExpandedChange(false) },
                inRecycleBin = inRecycleBin,
                trashedCount = trashedCount,
                lightboxMode = lightboxMode,
                onSelectLightboxMode = onSelectLightboxMode,
                favoritesOnly = favoritesOnly,
                onToggleFavoritesOnly = {
                    onOverflowMenuExpandedChange(false)
                    onToggleFavoritesOnly()
                },
                onOpenRecycleBin = {
                    onOverflowMenuExpandedChange(false)
                    onOpenRecycleBin()
                },
                onEmptyRecycleBin = {
                    onOverflowMenuExpandedChange(false)
                    onEmptyRecycleBin()
                },
                onImportDng = {
                    onOverflowMenuExpandedChange(false)
                    onImportDngClick()
                },
                onOpenAutoPurge = {
                    onOverflowMenuExpandedChange(false)
                    onOpenAutoPurge()
                },
                onOpenAbout = {
                    onOverflowMenuExpandedChange(false)
                    onOpenAbout()
                }
            )
        }
    }
}

/**
 * Clean One UI 9 3-dot Overflow Menu:
 * - Regular Film Roll: NEG | POS toggle, Favorites Only, Import DNG…, Recycle Bin, Auto-Purge Policy, About Strata
 * - Recycle Bin: NEG | POS toggle, Empty Recycle bin
 */
@Composable
fun FilmRollOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    inRecycleBin: Boolean,
    trashedCount: Int,
    lightboxMode: LightboxViewMode,
    onSelectLightboxMode: (LightboxViewMode) -> Unit,
    favoritesOnly: Boolean,
    onToggleFavoritesOnly: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    onEmptyRecycleBin: () -> Unit,
    onImportDng: () -> Unit,
    onOpenAutoPurge: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceSheetGroup,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .widthIn(min = 232.dp)
            .border(0.75.dp, colors.hairlineBorder, RoundedCornerShape(20.dp))
    ) {
        // Inline View Mode: NEG | POS segmented toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "View",
                style = typography.listKey,
                color = colors.textSecondary
            )
            StrataSurfacePill(
                height = 34.dp,
                backgroundColor = colors.surfaceCapsule
            ) {
                StrataGlidingSegmentedPill(
                    options = listOf(
                        LightboxViewMode.NEGATIVE to "NEG",
                        LightboxViewMode.POSITIVE to "POS"
                    ),
                    selected = lightboxMode,
                    onSelect = onSelectLightboxMode,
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

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 14.dp),
            thickness = 0.75.dp,
            color = colors.sheetDivider
        )

        if (inRecycleBin) {
            OverflowTextRow(
                label = "Empty Recycle bin",
                color = if (trashedCount > 0) colors.danger else colors.textMuted,
                enabled = trashedCount > 0,
                onClick = onEmptyRecycleBin
            )
        } else {
            // Favorites Only filter toggle row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleFavoritesOnly)
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        painter = painterResource(
                            if (favoritesOnly) R.drawable.ic_strata_heart_filled else R.drawable.ic_strata_heart_outline
                        ),
                        contentDescription = null,
                        tint = if (favoritesOnly) colors.favoriteHeart else colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Favorites Only",
                        style = typography.listValue,
                        color = if (favoritesOnly) colors.accentPrimary else colors.textPrimary
                    )
                }
                if (favoritesOnly) {
                    Icon(
                        painter = painterResource(R.drawable.ic_strata_check),
                        contentDescription = "Active",
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            // Recycle Bin directly underneath Favorites Only with matching trash icon
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenRecycleBin)
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_agx_delete),
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Recycle Bin",
                        style = typography.listValue,
                        color = colors.textPrimary
                    )
                }
                if (trashedCount > 0) {
                    Text(
                        text = trashedCount.toString(),
                        style = typography.captionTabular,
                        color = colors.textSecondary
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.75.dp,
                color = colors.sheetDivider
            )

            OverflowTextRow(label = "Import DNG…", onClick = onImportDng)
            OverflowTextRow(label = "Auto-Purge Policy", onClick = onOpenAutoPurge)
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.75.dp,
                color = colors.sheetDivider
            )
            OverflowTextRow(
                label = "About Strata",
                color = colors.textSecondary,
                onClick = onOpenAbout
            )
        }
    }
}

@Composable
private fun OverflowTextRow(
    label: String,
    color: androidx.compose.ui.graphics.Color = StrataTheme.colors.textPrimary,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp)
    ) {
        Text(
            text = label,
            style = StrataTheme.typography.listValue,
            color = color
        )
    }
}
