package com.agxdarkroom.ui.filmroll

import androidx.annotation.DrawableRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.data.PurgePolicySettings
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.QuartzDateStampUi

@Composable
internal fun SwipeableFilmLightboxSheet(
    negatives: List<NegativeEntity>,
    pagerState: PagerState,
    currentEntity: NegativeEntity,
    deviceLenses: List<VerifiedRawLens>,
    lightboxMode: LightboxViewMode,
    isBusy: Boolean,
    onToggleLightboxMode: () -> Unit,
    onEditInDarkroom: (NegativeEntity) -> Unit,
    onQuickSaveHybrid: (NegativeEntity) -> Unit,
    onDevelopMonteCarlo: (NegativeEntity) -> Unit,
    onShareJpeg: (NegativeEntity) -> Unit,
    onTogglePin: (NegativeEntity) -> Unit,
    onRequestDelete: (NegativeEntity) -> Unit
) {
    val stock = FilmStock.fromId(currentEntity.stockId)
    val dateTimeStr = remember(currentEntity.capturedAtMs) { formatDetailDateTime(currentEntity.capturedAtMs) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = OneUiTokens.SidePadding)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header with Stock, Exact Capture Date/Time, Metadata, Page Counter, and NEG/POS Flip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stock.displayName,
                        style = OneUiTokens.TitleStyle,
                        color = OneUiTokens.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val displayPage = pagerState.currentPage.coerceIn(0, (negatives.size - 1).coerceAtLeast(0))
                    Text(
                        text = "${displayPage + 1}/${negatives.size}",
                        style = OneUiTokens.TabularCaptionStyle,
                        color = OneUiTokens.TextSecondary
                    )
                    if (currentEntity.dateStampMode != DateStampMode.OFF.id) {
                        val badgeDate = remember(currentEntity.capturedAtMs, currentEntity.dateStampMode, currentEntity.dateStampFormat, currentEntity.dateStampCustomYear) {
                            val cal = NegativeMetadataResolver.calendarDateFromEpochMillis(currentEntity.capturedAtMs)
                            val yr = if (currentEntity.dateStampMode == DateStampMode.RETRO_CUSTOM_YEAR.id) {
                                currentEntity.dateStampCustomYear
                            } else {
                                cal.year
                            }
                            QuartzDateStampUi.formatPreview(
                                mode = currentEntity.dateStampMode,
                                format = currentEntity.dateStampFormat,
                                year = yr,
                                month = cal.month,
                                day = cal.day
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(OneUiTokens.PillShape)
                                .background(OneUiTokens.DateStampAmberRed.copy(alpha = 0.16f))
                                .border(1.dp, OneUiTokens.DateStampAmberRed.copy(alpha = 0.65f), OneUiTokens.PillShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = badgeDate,
                                style = OneUiTokens.TabularCaptionStyle.copy(
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = OneUiTokens.DateStampAmberRed,
                                maxLines = 1
                            )
                        }
                    }
                }
                val metaLine = remember(currentEntity, deviceLenses, dateTimeStr) {
                    NegativeMetadataResolver.buildLightboxPrimaryMetaLine(
                        entity = currentEntity,
                        deviceLenses = deviceLenses,
                        dateTimeStr = dateTimeStr
                    )
                }
                val exifLine = remember(currentEntity) {
                    NegativeMetadataResolver.buildLightboxExifLine(currentEntity)
                }
                if (metaLine.isNotBlank()) {
                    Text(
                        text = metaLine,
                        style = OneUiTokens.TabularCaptionStyle,
                        color = OneUiTokens.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (exifLine.isNotBlank()) {
                    Text(
                        text = exifLine,
                        style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 11.sp),
                        color = OneUiTokens.TickMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            OneUiPill(
                label = if (lightboxMode == LightboxViewMode.NEGATIVE) "NEG" else "POS",
                selected = true,
                onClick = onToggleLightboxMode,
                iconRes = R.drawable.ic_agx_negative_toggle,
                height = 34.dp
            )
        }

        // Smooth HorizontalPager allowing left/right swipe across the entire Film Roll!
        HorizontalPager(
            state = pagerState,
            key = { index -> negatives.getOrNull(index)?.id ?: index },
            pageSpacing = 12.dp,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
        ) { page ->
            val pageEntity = negatives.getOrNull(page)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(OneUiTokens.CardShape)
                    .background(OneUiTokens.CanvasBlack),
                contentAlignment = Alignment.Center
            ) {
                if (pageEntity != null) {
                    val bmp = rememberCachedThumb(pageEntity, lightboxMode, maxEdgePx = 720)
                    Crossfade(
                        targetState = bmp,
                        animationSpec = tween(200),
                        label = "pagerPreviewCrossfade"
                    ) { img ->
                        if (img != null) {
                            Image(
                                bitmap = img.asImageBitmap(),
                                contentDescription = FilmStock.fromId(pageEntity.stockId).displayName,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Developing preview…",
                                    style = OneUiTokens.BarLabelStyle,
                                    color = OneUiTokens.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // Primary CTA: Open current swiped frame straight into Darkroom
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(OneUiTokens.PillShape)
                .background(OneUiTokens.ChipActiveFill)
                .clickable { onEditInDarkroom(currentEntity) },
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_edit),
                    contentDescription = null,
                    tint = OneUiTokens.ChipActiveText,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Edit in Strata",
                    style = OneUiTokens.ReadoutStyle,
                    color = OneUiTokens.ChipActiveText
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LightboxActionTile(
                iconRes = R.drawable.ic_agx_quick_save,
                title = "Quick Save",
                subtitle = "Hybrid · 8b P3",
                enabled = !isBusy,
                onClick = { onQuickSaveHybrid(currentEntity) },
                modifier = Modifier.weight(1f)
            )
            LightboxActionTile(
                iconRes = R.drawable.ic_agx_develop_mc,
                title = "Full Physics",
                subtitle = "Monte Carlo · 8b P3",
                accent = OneUiTokens.SamsungBlue,
                enabled = !isBusy,
                onClick = { onDevelopMonteCarlo(currentEntity) },
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OneUiPill(
                label = "Share JPEG",
                selected = false,
                onClick = { onShareJpeg(currentEntity) },
                iconRes = R.drawable.ic_agx_share,
                enabled = !isBusy,
                height = 40.dp,
                modifier = Modifier.weight(1f)
            )
            OneUiPill(
                label = if (currentEntity.isPinned) "Pinned" else "Pin",
                selected = currentEntity.isPinned,
                onClick = { onTogglePin(currentEntity) },
                iconRes = R.drawable.ic_agx_pin,
                useBlueAccent = true,
                height = 40.dp
            )
            OneUiPill(
                label = "Delete",
                selected = false,
                onClick = { onRequestDelete(currentEntity) },
                iconRes = R.drawable.ic_agx_delete,
                height = 40.dp
            )
        }
    }
}

@Composable
private fun LightboxActionTile(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = OneUiTokens.TextPrimary,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.ChipInactive)
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = title,
            tint = if (enabled) accent else OneUiTokens.TickMuted,
            modifier = Modifier.size(20.dp)
        )
        Column {
            Text(
                text = title,
                style = OneUiTokens.PillStyle.copy(fontWeight = FontWeight.SemiBold),
                color = if (enabled) OneUiTokens.TextPrimary else OneUiTokens.TickMuted,
                maxLines = 1
            )
            Text(
                text = subtitle,
                style = OneUiTokens.BarLabelStyle.copy(fontSize = 10.sp),
                color = OneUiTokens.TextSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun FilmRollPurgeDialog(
    initial: PurgePolicySettings,
    onDismiss: () -> Unit,
    onSave: (PurgePolicySettings) -> Unit,
    onRunNow: (PurgePolicySettings) -> Unit
) {
    var days by remember { mutableStateOf(initial.autoPurgeDays) }
    var capMb by remember { mutableStateOf(initial.maxStorageCapMb) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OneUiTokens.TraySurface,
        shape = OneUiTokens.TrayShape,
        title = {
            Text("Film Roll Auto-Purge", style = OneUiTokens.TitleStyle, color = OneUiTokens.TextPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Purges old unpinned private DNG negatives while preserving pinned rolls and all Gallery exports.",
                    style = OneUiTokens.BarLabelStyle.copy(fontSize = 12.sp),
                    color = OneUiTokens.TextSecondary
                )
                Text("Retention Age", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Off", 7 to "7d", 14 to "14d", 30 to "30d").forEach { (d, label) ->
                        OneUiPill(
                            label = label,
                            selected = days == d,
                            onClick = { days = d },
                            useBlueAccent = true,
                            height = 32.dp,
                            horizontalPadding = 10.dp
                        )
                    }
                }
                Text("Private Storage Cap", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1024 to "1 GB", 2048 to "2 GB", 4096 to "4 GB", 0 to "None").forEach { (mb, label) ->
                        OneUiPill(
                            label = label,
                            selected = capMb == mb,
                            onClick = { capMb = mb },
                            useBlueAccent = true,
                            height = 32.dp,
                            horizontalPadding = 10.dp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { onRunNow(PurgePolicySettings(days, capMb)) }) {
                    Text("Purge Now", color = OneUiTokens.TextSecondary)
                }
                TextButton(onClick = { onSave(PurgePolicySettings(days, capMb)) }) {
                    Text("Save", color = OneUiTokens.SamsungBlue, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = OneUiTokens.TextSecondary)
            }
        }
    )
}
