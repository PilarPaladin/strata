package com.agxdarkroom.ui.filmroll

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.unifiedPillTransition
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.roundToInt

/**
 * Floating 4-Icon One UI 9 Photo Viewer Action Pill (surfaceCapsule, icon-only, no Share, no AI star):
 * 1. Heart — toggles Favorite (red fill when active; protects DNG from Auto-Purge)
 * 2. Edit (Pencil) — opens Darkroom
 * 3. Save (Download) — opens One UI Save popup dialog
 * 4. Delete (Trash) — opens Recycle bin confirmation popup
 */
@Composable
fun ViewerActionPill(
    isFavorite: Boolean,
    isBusy: Boolean,
    onToggleFavorite: () -> Unit,
    onEditClick: () -> Unit,
    onSaveClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion

    val heartTint by animateColorAsState(
        targetValue = if (isFavorite) colors.favoriteHeart else colors.textPrimary,
        animationSpec = motion.fastTween(),
        label = "viewerFavoriteHeartTint"
    )

    StrataSurfacePill(
        modifier = modifier,
        height = 54.dp,
        backgroundColor = colors.surfaceCapsule
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            StrataPillCircleButton(
                iconRes = if (isFavorite) R.drawable.ic_strata_heart_filled else R.drawable.ic_strata_heart_outline,
                contentDescription = if (isFavorite) "Remove from Favorites" else "Add to Favorites",
                tint = heartTint,
                size = 44.dp,
                iconSize = 22.dp,
                onClick = onToggleFavorite
            )

            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_edit,
                contentDescription = "Edit in Darkroom",
                tint = colors.textPrimary,
                size = 44.dp,
                iconSize = 21.dp,
                enabled = !isBusy,
                onClick = onEditClick
            )

            StrataPillCircleButton(
                iconRes = R.drawable.ic_strata_download,
                contentDescription = "Save to Gallery",
                tint = colors.textPrimary,
                size = 44.dp,
                iconSize = 22.dp,
                enabled = !isBusy,
                onClick = onSaveClick
            )

            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_delete,
                contentDescription = "Move to Recycle bin",
                tint = colors.textPrimary,
                size = 44.dp,
                iconSize = 21.dp,
                enabled = !isBusy,
                onClick = onDeleteClick
            )
        }
    }
}

/**
 * Floating 2-Action Pill for Recycle Bin Full-Screen Viewer:
 * - Restore (returns photo to Film Roll)
 * - Delete (permanently deletes DNG + preview cache after confirmation)
 */
@Composable
fun RecycleBinActionPill(
    isBusy: Boolean,
    onRestoreClick: () -> Unit,
    onPermanentDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography

    StrataSurfacePill(
        modifier = modifier,
        height = 54.dp,
        backgroundColor = colors.surfaceCapsule
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .height(42.dp)
                    .clip(shapes.capsule)
                    .strataPressable(enabled = !isBusy, pressedScale = 0.93f, onClick = onRestoreClick)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_strata_restore),
                    contentDescription = "Restore",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(19.dp)
                )
                Text(
                    text = "Restore",
                    style = typography.chipLabelActive,
                    color = colors.textPrimary
                )
            }

            Box(
                modifier = Modifier
                    .size(width = 1.dp, height = 22.dp)
                    .background(colors.sheetDivider)
            )

            Row(
                modifier = Modifier
                    .height(42.dp)
                    .clip(shapes.capsule)
                    .strataPressable(enabled = !isBusy, pressedScale = 0.93f, onClick = onPermanentDeleteClick)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_delete),
                    contentDescription = "Delete permanently",
                    tint = colors.danger,
                    modifier = Modifier.size(19.dp)
                )
                Text(
                    text = "Delete",
                    style = typography.chipLabelActive,
                    color = colors.danger
                )
            }
        }
    }
}

/**
 * Compact Viewfinder-style inline Film Stock Thumbnail Strip morphing cleanly in place of
 * the Viewer Action Pill (no tall modal sheet!).
 */
@Composable
fun ViewerInlineFilmStockBar(
    activeStock: FilmStock,
    stockPreviewThumbs: Map<FilmStock, Bitmap>,
    fallbackThumb: Bitmap?,
    onSelectStock: (FilmStock) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val stocks = FilmStock.entries
    val listState = rememberLazyListState()

    LaunchedEffect(activeStock) {
        val idx = stocks.indexOf(activeStock).coerceAtLeast(0)
        listState.animateScrollToItem((idx - 1).coerceAtLeast(0))
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .padding(horizontal = 16.dp)
        ) {
            AnimatedContent(
                targetState = activeStock.displayName,
                transitionSpec = { motion.unifiedPillTransition() },
                modifier = Modifier.align(Alignment.Center),
                label = "viewerInlineStockLabel"
            ) { label ->
                Text(
                    text = label,
                    style = typography.chipLabelActive,
                    color = colors.textPrimary,
                    maxLines = 1
                )
            }

            StrataPillCircleButton(
                iconRes = R.drawable.ic_strata_close,
                contentDescription = "Close Film Stock strip",
                onClick = onClose,
                size = 32.dp,
                iconSize = 14.dp,
                backgroundColor = colors.surfaceCapsule,
                showBorder = true,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }

        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(stocks, key = { _, s -> s.id }) { _, stock ->
                val selected = stock == activeStock
                val scale by animateFloatAsState(
                    targetValue = if (selected) 1.06f else 1.0f,
                    animationSpec = motion.springTactile(),
                    label = "viewerStockThumbScale"
                )
                val borderColor by animateColorAsState(
                    targetValue = if (selected) colors.surfaceChipFilled else colors.hairlineBorder,
                    animationSpec = motion.fastTween(),
                    label = "viewerStockThumbBorder"
                )
                val bmp = stockPreviewThumbs[stock] ?: fallbackThumb

                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .clip(shapes.stockThumb)
                        .background(colors.surfaceCapsule)
                        .border(
                            width = if (selected) 2.dp else 0.75.dp,
                            color = borderColor,
                            shape = shapes.stockThumb
                        )
                        .strataPressable(pressedScale = 0.93f) { onSelectStock(stock) },
                    contentAlignment = Alignment.Center
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stock.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            text = stock.shortName,
                            style = typography.caption,
                            color = colors.textSecondary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compact Viewfinder-style inline Lens Optics chip bar morphing cleanly in place of
 * the Viewer Action Pill (no tall modal sheet!).
 */
@Composable
fun ViewerInlineLensOpticsBar(
    currentStockId: Int,
    currentLensId: Int,
    opticalStopF: Float,
    onSelectLensPrefId: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val currentLens = LensProfile.fromId(currentLensId)
    val autoPaired = LensProfile.autoPairedFallback(currentStockId)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StrataSurfacePill(
            modifier = Modifier.fillMaxWidth(),
            height = 52.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 8.dp, end = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    InlineLensChip(
                        label = "Native Off",
                        selected = currentLensId == LensProfile.NATIVE_OFF.id,
                        onClick = { onSelectLensPrefId(LensProfile.NATIVE_OFF.id) }
                    )
                    InlineLensChip(
                        label = "Auto-Pair",
                        selected = false,
                        onClick = { onSelectLensPrefId(LensProfile.AUTO_PAIR_PREF_ID) }
                    )
                    LensProfile.entries
                        .filter { it != LensProfile.NATIVE_OFF }
                        .forEach { profile ->
                            val chipLabel = if (profile == LensProfile.DISPOSABLE_30) {
                                "30mm Plastic"
                            } else {
                                profile.shortName
                            }
                            InlineLensChip(
                                label = chipLabel,
                                selected = currentLensId == profile.id,
                                onClick = { onSelectLensPrefId(profile.id) }
                            )
                        }
                }

                StrataPillCircleButton(
                    iconRes = R.drawable.ic_strata_close,
                    contentDescription = "Close Lens Optics bar",
                    onClick = onClose,
                    size = 38.dp,
                    iconSize = 16.dp,
                    backgroundColor = colors.surfaceActive
                )
            }
        }

        val description = if (currentLens == LensProfile.NATIVE_OFF) {
            "Native smartphone optics · Auto-Pair uses ${autoPaired.shortName}"
        } else {
            currentLens.displayName
        }
        val apertureText = when {
            currentLens == LensProfile.NATIVE_OFF -> ""
            currentLens.isFixedAperture -> "f/${currentLens.minFNumber.roundToInt()}"
            else -> "f/%.1f".format(opticalStopF)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = description,
                style = typography.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (apertureText.isNotEmpty()) {
                Text(
                    text = apertureText,
                    style = typography.captionTabular,
                    color = colors.accentPrimary,
                    modifier = Modifier.padding(start = 10.dp)
                )
            }
        }
    }
}

@Composable
private fun InlineLensChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val bg by animateColorAsState(
        targetValue = if (selected) colors.surfaceChipFilled else colors.surfaceActive,
        animationSpec = motion.fastTween(),
        label = "viewerInlineLensBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) colors.onSurfaceChipFilled else colors.textPrimary,
        animationSpec = motion.fastTween(),
        label = "viewerInlineLensFg"
    )

    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(shapes.capsule)
            .background(bg)
            .strataPressable(pressedScale = 0.93f, onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = if (selected) typography.chipLabelActive else typography.chipLabel,
            color = fg,
            maxLines = 1
        )
    }
}
