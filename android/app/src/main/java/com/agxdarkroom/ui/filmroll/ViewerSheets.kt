package com.agxdarkroom.ui.filmroll

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.QuartzDateStampUi
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.darkroom.DarkroomMath
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.abs
import kotlin.math.roundToInt

enum class QuickRecipeKind { FILM_STOCK, LENS_OPTICS }

/**
 * One UI 9 bottom sheet for quickly switching Film Stock or Lens Optics right from the Full-Screen Viewer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickRecipeSheet(
    kind: QuickRecipeKind,
    currentStock: FilmStock,
    currentLensId: Int,
    onSelectStock: (FilmStock) -> Unit,
    onSelectLensId: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = if (kind == QuickRecipeKind.FILM_STOCK) "Film Stock" else "Lens Optics",
                style = typography.sheetTitle,
                color = colors.textPrimary
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                if (kind == QuickRecipeKind.FILM_STOCK) {
                    val stocks = listOf(
                        FilmStock.SUPERIA_400,
                        FilmStock.PORTRA_400,
                        FilmStock.CINESTILL_800T,
                        FilmStock.GOLD_200,
                        FilmStock.TRIX_400,
                        FilmStock.VELVIA_50
                    )
                    stocks.forEachIndexed { idx, stock ->
                        val process = when {
                            stock.isMonochrome -> "B&W"
                            stock.isSlide -> "E-6 Slide"
                            else -> "C-41"
                        }
                        QuickRecipeRow(
                            title = stock.displayName,
                            subtitle = "$process · ISO ${stock.iso} · ${stock.nativeKelvin}K",
                            selected = stock == currentStock,
                            onClick = { onSelectStock(stock) }
                        )
                        if (idx < stocks.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                thickness = 0.75.dp,
                                color = colors.sheetDivider
                            )
                        }
                    }
                } else {
                    val autoPaired = LensProfile.autoPairedFallback(currentStock.id)
                    val lensOptions: List<Triple<Int, String, String>> = listOf(
                        Triple(LensProfile.NATIVE_OFF.id, "Native Off", "Smartphone optics · No glass simulation"),
                        Triple(LensProfile.AUTO_PAIR_PREF_ID, "Auto-Pair", "Pairs ${autoPaired.shortName} with ${currentStock.shortName}"),
                        Triple(LensProfile.SUMMILUX_35.id, "Summilux 35", "Leica Summilux-M 35mm f/1.4 Pre-ASPH"),
                        Triple(LensProfile.SUPER_SPEED_35.id, "Super Speed 35", "Zeiss Distagon 35mm T1.3"),
                        Triple(LensProfile.NIKKOR_O_35.id, "Nikkor-O 35", "Nikkor-O Auto 35mm f/2 (1965)"),
                        Triple(LensProfile.BIOGON_35.id, "Biogon 35", "Zeiss Biogon 35mm f/2.8"),
                        Triple(LensProfile.DISPOSABLE_30.id, "30mm f/10 Plastic", "Fixed f/10 single-element PMMA meniscus")
                    )
                    lensOptions.forEachIndexed { idx, (id, title, subtitle) ->
                        val isSelected = if (id == LensProfile.AUTO_PAIR_PREF_ID) {
                            currentLensId == autoPaired.id
                        } else {
                            currentLensId == id
                        }
                        QuickRecipeRow(
                            title = title,
                            subtitle = subtitle,
                            selected = isSelected,
                            onClick = { onSelectLensId(id) }
                        )
                        if (idx < lensOptions.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                thickness = 0.75.dp,
                                color = colors.sheetDivider
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickRecipeRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = typography.listValue,
                color = if (selected) colors.accentPrimary else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = typography.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected) {
            Icon(
                painter = painterResource(R.drawable.ic_strata_check),
                contentDescription = "Selected",
                tint = colors.accentPrimary,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .size(20.dp)
            )
        }
    }
}

/**
 * One UI 9 Save to Gallery bottom sheet (Quick Save · Hybrid vs Full Physics Develop · Monte Carlo).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(
    stockName: String,
    isBusy: Boolean,
    onQuickSaveHybrid: () -> Unit,
    onDevelopMonteCarlo: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "Save to Gallery",
                    style = typography.sheetTitle,
                    color = colors.textPrimary
                )
                Text(
                    text = "$stockName · 8-bit Display P3 HEIC (Gallery 1:1 zoom)",
                    style = typography.caption,
                    color = colors.textSecondary
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                ExportOptionRow(
                    iconRes = R.drawable.ic_agx_quick_save,
                    title = "Quick Save · Hybrid",
                    subtitle = "Fast analytical H&D emulsion · ~150 ms",
                    accentTint = colors.textPrimary,
                    enabled = !isBusy,
                    onClick = onQuickSaveHybrid
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.75.dp,
                    color = colors.sheetDivider
                )
                ExportOptionRow(
                    iconRes = R.drawable.ic_agx_develop_mc,
                    title = "Full Physics Develop · Monte Carlo",
                    subtitle = "16B physical silver halide crystal simulation",
                    accentTint = colors.accentPrimary,
                    enabled = !isBusy,
                    onClick = onDevelopMonteCarlo
                )
            }
        }
    }
}

@Composable
private fun ExportOptionRow(
    iconRes: Int,
    title: String,
    subtitle: String,
    accentTint: androidx.compose.ui.graphics.Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = title,
            tint = if (enabled) accentTint else colors.textMuted,
            modifier = Modifier.size(22.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = typography.listValue,
                color = if (enabled) colors.textPrimary else colors.textMuted
            )
            Text(
                text = subtitle,
                style = typography.caption,
                color = colors.textSecondary
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_strata_chevron_right),
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(16.dp)
        )
    }
}

/**
 * One UI 9 Photo Details & EXIF sheet (triggered from Viewer overflow menu OR swiping up on photo).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoDetailsSheet(
    entity: NegativeEntity,
    deviceLenses: List<VerifiedRawLens>,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val stock = FilmStock.fromId(entity.stockId)
    val lens = LensProfile.fromId(entity.lensProfileId)
    val aspect = AspectRatioPreset.fromId(entity.aspectRatioMode)
    val dateTimeStr = remember(entity.capturedAtMs) { formatDetailDateTime(entity.capturedAtMs) }
    val focalLabel = remember(entity, deviceLenses) {
        NegativeMetadataResolver.formatEffectiveFocalLabel(entity, deviceLenses) ?: "—"
    }
    val fileSizeMb = "%.1f MB".format(entity.fileSizeBytes / (1024f * 1024f))
    val dateStampValue = remember(entity.capturedAtMs, entity.dateStampMode, entity.dateStampFormat, entity.dateStampCustomYear) {
        if (entity.dateStampMode == DateStampMode.OFF.id) {
            "Off"
        } else {
            val cal = NegativeMetadataResolver.calendarDateFromEpochMillis(entity.capturedAtMs)
            val yr = if (entity.dateStampMode == DateStampMode.RETRO_CUSTOM_YEAR.id) {
                entity.dateStampCustomYear
            } else {
                cal.year
            }
            QuartzDateStampUi.formatDate(entity.dateStampFormat, yr, cal.month, cal.day)
        }
    }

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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "Details & EXIF",
                    style = typography.sheetTitle,
                    color = colors.textPrimary
                )
                if (dateTimeStr.isNotBlank()) {
                    Text(
                        text = dateTimeStr,
                        style = typography.caption,
                        color = colors.textSecondary
                    )
                }
            }

            // Film Recipe Group
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                DetailRow("Film Stock", stock.displayName)
                DetailDivider()
                val lensVal = if (lens == LensProfile.NATIVE_OFF) {
                    "Native Off"
                } else if (lens.isFixedAperture) {
                    "${lens.shortName} · f/${lens.minFNumber.roundToInt()}"
                } else {
                    "${lens.shortName} · f/${"%.1f".format(entity.opticalStopF)}"
                }
                DetailRow("Lens Optics", lensVal)
                DetailDivider()
                DetailRow("Aspect Ratio", aspect.portraitLabel)
                DetailDivider()
                DetailRow("Quartz Date", dateStampValue)
                if (abs(entity.exposureEv) > 0.04f || abs(entity.pushPullStops) > 0.04f) {
                    DetailDivider()
                    val expSummary = buildList {
                        if (abs(entity.exposureEv) > 0.04f) add("%+.1f EV".format(entity.exposureEv))
                        if (abs(entity.pushPullStops) > 0.04f) add("Push/Pull %+.1f".format(entity.pushPullStops))
                    }.joinToString(" · ")
                    DetailRow("Development", expSummary)
                }
            }

            // Hardware EXIF & Storage Group
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shapes.sheetGroup)
                    .background(colors.surfaceSheetGroup)
                    .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
            ) {
                DetailRow("Focal Length", focalLabel)
                if (entity.fNumber > 0f || entity.exposureTimeSec > 0f || entity.iso > 0) {
                    DetailDivider()
                    val expParts = buildList {
                        if (entity.fNumber > 0f) add("f/%.1f".format(entity.fNumber))
                        if (entity.exposureTimeSec > 0f) {
                            DarkroomMath.formatExposureTime(entity.exposureTimeSec).takeIf { it.isNotBlank() }?.let(::add)
                        }
                        if (entity.iso > 0) add("ISO ${entity.iso}")
                    }.joinToString(" · ")
                    DetailRow("Exposure", expParts)
                }
                if (entity.width > 0 && entity.height > 0) {
                    DetailDivider()
                    DetailRow("Resolution", "${entity.width} × ${entity.height}")
                }
                DetailDivider()
                DetailRow("RAW Negative", "16-bit DNG · $fileSizeMb")
                DetailDivider()
                DetailRow(
                    "Auto-Purge",
                    if (entity.isPinned) "Protected (Favorite)" else "Eligible under policy"
                )
            }
        }
    }
}

@Composable
private fun DetailDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.75.dp,
        color = StrataTheme.colors.sheetDivider
    )
}

@Composable
private fun DetailRow(key: String, value: String) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = key, style = typography.listKey, color = colors.textSecondary)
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

/**
 * Clean One UI 9 Delete Negative confirmation bottom sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteNegativeSheet(
    isFavorite: Boolean,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (isFavorite) "Delete Favorited Negative?" else "Delete RAW Negative?",
                    style = typography.sheetTitle,
                    color = colors.textPrimary
                )
                Text(
                    text = "Removes the private 16-bit DNG from Film Roll. Photos already saved to Gallery remain untouched.",
                    style = typography.listKey,
                    color = colors.textSecondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(shapes.capsule)
                        .background(colors.surfaceSheetGroup)
                        .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                        .strataPressable(pressedScale = 0.96f, onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Cancel",
                        style = typography.chipLabelActive,
                        color = colors.textPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(shapes.capsule)
                        .background(colors.danger)
                        .strataPressable(pressedScale = 0.96f, onClick = onConfirmDelete),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Delete",
                        style = typography.chipLabelActive,
                        color = colors.textPrimary
                    )
                }
            }
        }
    }
}
