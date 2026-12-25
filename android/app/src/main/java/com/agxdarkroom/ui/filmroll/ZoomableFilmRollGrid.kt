package com.agxdarkroom.ui.filmroll

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.strataSafeBottomInsetDp
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * One UI 9 Film Roll / Recycle Bin date-grouped grid supporting smooth 2-finger pinch-to-zoom
 * across the full 1-column (single hero photo per row) to 6-column density range.
 * Favorited photos display a subtle white heart icon in the bottom-left corner.
 */
@Composable
fun ZoomableFilmRollGrid(
    dateSections: List<DateRollSection>,
    gridColumns: Int,
    onGridColumnsChange: (Int) -> Unit,
    lightboxMode: LightboxViewMode,
    onSelectNegative: (Long, Offset?) -> Unit,
    onTileCenterMeasured: (Long, Offset) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val spacing = StrataTheme.spacing
    val safeBottomInset = strataSafeBottomInsetDp()
    val haptic = LocalHapticFeedback.current
    val safeColumns = gridColumns.coerceIn(1, 6)
    val latestColumns by rememberUpdatedState(safeColumns)

    val tileSpacing = when (safeColumns) {
        1 -> 10.dp
        2 -> 8.dp
        3 -> 6.dp
        4 -> 4.dp
        else -> 3.dp
    }
    val tileRadius = when (safeColumns) {
        1 -> 16.dp
        2 -> 13.dp
        3 -> 10.dp
        4 -> 8.dp
        5 -> 6.dp
        else -> 4.dp
    }
    val decodeEdgePx = when (safeColumns) {
        1 -> 1080
        2 -> 540
        3 -> 360
        4 -> 260
        5 -> 200
        else -> 160
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    var zoomAccum = 1f
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount == 0) break
                        if (pressedCount >= 2) {
                            val zoom = event.calculateZoom()
                            if (zoom != 1f) {
                                zoomAccum *= zoom
                                event.changes.forEach { it.consume() }
                                val cur = latestColumns
                                if (zoomAccum >= 1.20f && cur > 1) {
                                    onGridColumnsChange(cur - 1)
                                    zoomAccum = 1f
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                } else if (zoomAccum <= 0.83f && cur < 6) {
                                    onGridColumnsChange(cur + 1)
                                    zoomAccum = 1f
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        } else {
                            zoomAccum = 1f
                        }
                    }
                }
            }
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(safeColumns),
            contentPadding = PaddingValues(
                start = 10.dp,
                end = 10.dp,
                top = 2.dp,
                bottom = safeBottomInset + spacing.gridBottomBuffer
            ),
            horizontalArrangement = Arrangement.spacedBy(tileSpacing),
            verticalArrangement = Arrangement.spacedBy(tileSpacing),
            modifier = Modifier.fillMaxSize()
        ) {
            dateSections.forEach { section ->
                item(
                    key = "hdr_${section.dateKey}",
                    span = { GridItemSpan(maxLineSpan) }
                ) {
                    Text(
                        text = section.title,
                        style = typography.sheetTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 2.dp, end = 2.dp, top = 16.dp, bottom = 8.dp)
                    )
                }
                items(
                    items = section.items,
                    key = { it.id }
                ) { neg ->
                    FilmRollGridTile(
                        entity = neg,
                        lightboxMode = lightboxMode,
                        decodeEdgePx = decodeEdgePx,
                        cornerRadiusDp = tileRadius,
                        showHeartBadge = safeColumns <= 5,
                        heartSizeDp = if (safeColumns == 1) 18.dp else 14.dp,
                        onTap = { center -> onSelectNegative(neg.id, center) },
                        onCenterMeasured = { center -> onTileCenterMeasured(neg.id, center) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}

@Composable
private fun FilmRollGridTile(
    entity: NegativeEntity,
    lightboxMode: LightboxViewMode,
    decodeEdgePx: Int,
    cornerRadiusDp: androidx.compose.ui.unit.Dp,
    showHeartBadge: Boolean,
    heartSizeDp: androidx.compose.ui.unit.Dp,
    onTap: (Offset?) -> Unit,
    onCenterMeasured: (Offset) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val stock = FilmStock.fromId(entity.stockId)
    val thumbBmp = rememberCachedThumb(entity, lightboxMode, maxEdgePx = decodeEdgePx)
    val tileShape = RoundedCornerShape(cornerRadiusDp)
    var lastCenter: Offset? = null

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .onGloballyPositioned { coords ->
                val pos = coords.positionInRoot()
                val center = Offset(
                    x = pos.x + coords.size.width * 0.5f,
                    y = pos.y + coords.size.height * 0.5f
                )
                lastCenter = center
                onCenterMeasured(center)
            }
            .clip(tileShape)
            .background(colors.surfaceSheet)
            .clickable { onTap(lastCenter) },
        contentAlignment = Alignment.Center
    ) {
        Crossfade(
            targetState = thumbBmp,
            animationSpec = motion.mediumTween(),
            label = "gridTileCrossfade"
        ) { bmp ->
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stock.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.surfaceSheet),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stock.shortName,
                        style = typography.caption.copy(fontSize = 10.sp),
                        color = colors.textMuted,
                        maxLines = 1
                    )
                }
            }
        }

        // Subtle white heart icon in the bottom-left corner of favorited tiles
        if (entity.isPinned && showHeartBadge) {
            Icon(
                painter = painterResource(R.drawable.ic_strata_heart_filled),
                contentDescription = "Favorite",
                tint = colors.textPrimary,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(if (heartSizeDp > 15.dp) 10.dp else 6.dp)
                    .size(heartSizeDp)
            )
        }
    }
}

@Composable
fun FilmRollEmptyState(
    favoritesFilterActive: Boolean,
    isRecycleBin: Boolean = false,
    onOpenCamera: () -> Unit,
    onImportDng: () -> Unit,
    onClearFavoritesFilter: () -> Unit,
    onExitRecycleBin: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp)
            .padding(top = 28.dp, bottom = strataSafeBottomInsetDp() + StrataTheme.spacing.gridBottomBuffer),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(
                    when {
                        isRecycleBin -> R.drawable.ic_agx_delete
                        favoritesFilterActive -> R.drawable.ic_strata_heart_outline
                        else -> R.drawable.ic_agx_film_roll
                    }
                ),
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = when {
                    isRecycleBin -> "Recycle bin is empty"
                    favoritesFilterActive -> "No Favorites yet"
                    else -> "Your Film Roll is empty"
                },
                style = typography.sheetTitle.copy(fontSize = 18.sp),
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = when {
                    isRecycleBin -> "Items moved to Recycle bin stay recoverable for 30 days before permanent deletion."
                    favoritesFilterActive -> "Tap the heart on any photo to mark it as a favorite and protect it from Auto-Purge."
                    else -> "Capture 16-bit linear RAW frames in Camera or import an existing DNG negative."
                },
                style = typography.caption,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )
            Row(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    isRecycleBin -> {
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(shapes.capsule)
                                .background(colors.surfaceChipFilled)
                                .strataPressable(pressedScale = 0.94f, onClick = onExitRecycleBin)
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Back to Film Roll",
                                style = typography.chipLabelActive,
                                color = colors.onSurfaceChipFilled
                            )
                        }
                    }

                    favoritesFilterActive -> {
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(shapes.capsule)
                                .background(colors.surfaceChipFilled)
                                .strataPressable(pressedScale = 0.94f, onClick = onClearFavoritesFilter)
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Show All Photos",
                                style = typography.chipLabelActive,
                                color = colors.onSurfaceChipFilled
                            )
                        }
                    }

                    else -> {
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(shapes.capsule)
                                .background(colors.surfaceChipFilled)
                                .strataPressable(pressedScale = 0.94f, onClick = onOpenCamera)
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Open Camera",
                                style = typography.chipLabelActive,
                                color = colors.onSurfaceChipFilled
                            )
                        }
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(shapes.capsule)
                                .background(colors.surfaceCapsule)
                                .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                                .strataPressable(pressedScale = 0.94f, onClick = onImportDng)
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Import DNG",
                                style = typography.chipLabelActive,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}
