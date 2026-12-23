package com.agxdarkroom.ui.filmroll

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiTokens

@Composable
internal fun FilmRollEmptyState(
    onOpenCamera: () -> Unit,
    onImportDng: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_agx_film_roll),
                contentDescription = null,
                tint = OneUiTokens.TickMuted,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = "Your Film Roll is empty",
                style = OneUiTokens.ReadoutStyle,
                color = OneUiTokens.TextPrimary
            )
            Text(
                text = "Capture 16-bit linear RAW frames in Camera or import a DNG negative.",
                style = OneUiTokens.BarLabelStyle,
                color = OneUiTokens.TextSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OneUiPill(
                    label = "Open Camera",
                    selected = true,
                    onClick = onOpenCamera,
                    useBlueAccent = true
                )
                OneUiPill(
                    label = "Import DNG",
                    selected = false,
                    onClick = onImportDng
                )
            }
        }
    }
}

@Composable
internal fun FilmRollDateGrid(
    dateSections: List<DateRollSection>,
    gridColumns: Int,
    onGridColumnsChange: (Int) -> Unit,
    lightboxMode: LightboxViewMode,
    onSelectNegative: (Long) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val latestGridColumns by rememberUpdatedState(gridColumns)

    // Samsung Gallery-Style Date-Grouped Grid with 2-Finger Pinch-to-Zoom Density (2..5 columns)!
    Box(
        modifier = Modifier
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
                                val cur = latestGridColumns
                                if (zoomAccum >= 1.24f && cur > 2) {
                                    onGridColumnsChange(cur - 1)
                                    zoomAccum = 1f
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                } else if (zoomAccum <= 0.80f && cur < 5) {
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
        val thumbDecodeEdge = when (gridColumns) {
            2 -> 480
            3 -> 360
            4 -> 260
            else -> 200
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridColumns),
            contentPadding = PaddingValues(start = 3.dp, end = 3.dp, top = 4.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            dateSections.forEach { section ->
                item(
                    key = "hdr_${section.dateKey}",
                    span = { GridItemSpan(maxLineSpan) }
                ) {
                    Text(
                        text = section.title,
                        style = OneUiTokens.ReadoutStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                        color = OneUiTokens.TextPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 6.dp)
                    )
                }
                items(
                    items = section.items,
                    key = { it.id }
                ) { neg ->
                    GalleryNegativeTile(
                        entity = neg,
                        lightboxMode = lightboxMode,
                        decodeEdgePx = thumbDecodeEdge,
                        onTap = { onSelectNegative(neg.id) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryNegativeTile(
    entity: NegativeEntity,
    lightboxMode: LightboxViewMode,
    decodeEdgePx: Int,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stock = FilmStock.fromId(entity.stockId)
    val thumbBmp = rememberCachedThumb(entity, lightboxMode, maxEdgePx = decodeEdgePx)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(OneUiTokens.TraySurface)
            .clickable(onClick = onTap),
        contentAlignment = Alignment.Center
    ) {
        Crossfade(
            targetState = thumbBmp,
            animationSpec = tween(durationMillis = 220),
            label = "galleryTileCrossfade"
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
                        .background(OneUiTokens.TraySurface),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stock.shortName,
                        style = OneUiTokens.BarLabelStyle.copy(fontSize = 10.sp),
                        color = OneUiTokens.TickMuted
                    )
                }
            }
        }

        if (entity.isPinned) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(OneUiTokens.CanvasBlack.copy(alpha = 0.62f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_pin),
                    contentDescription = "Pinned",
                    tint = OneUiTokens.SamsungBlue,
                    modifier = Modifier.size(11.dp)
                )
            }
        }

        if (entity.autoDevelopStatus == NegativeEntity.STATUS_DEVELOPED) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(OneUiTokens.SamsungBlue)
            )
        }
    }
}
