package com.agxdarkroom.ui.camera

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.theme.StrataTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Fixed-height (~58-64dp) Dynamic Morphing Deck directly above the shutter row.
 * Smoothly morphs between 3 cohesive One UI 9 states:
 * 1. DEFAULT: Centered focal length capsule (14 · [23mm] · 28 · 35 · 50) + right-aligned 4-dot Quick Controls button
 * 2. QUICK_CONTROLS: Centered capsule (Settings, Quartz Date, Exposure +/-, Grid #, Close ×)
 * 3. FILM_STRIP: Full-bleed horizontal scrollable row of 56x56dp rounded-square film thumbnails
 */
@Composable
fun CameraMorphingDeck(
    deckMode: CameraDeckMode,
    selectedLens: VerifiedRawLens?,
    ultrawideLens: VerifiedRawLens?,
    mainRearLens: VerifiedRawLens?,
    baseEquiv35mm: Float,
    cropFactor: Float,
    onSelectUltrawide: (VerifiedRawLens) -> Unit,
    onSelectFocalCrop: (VerifiedRawLens?, Float) -> Unit,
    onOpenQuickControls: () -> Unit,
    onCloseQuickControls: () -> Unit,
    onOpenSettings: () -> Unit,
    dateStampOn: Boolean,
    dateSubBarOpen: Boolean,
    onToggleDateSubBar: () -> Unit,
    exposureActiveOrOpen: Boolean,
    onToggleExposureSubBar: () -> Unit,
    gridOverlayOn: Boolean,
    onToggleGrid: () -> Unit,
    activeStock: FilmStock,
    stockThumbnails: Map<FilmStock, Bitmap>,
    onSelectStock: (FilmStock) -> Unit,
    iconRotation: Float,
    modifier: Modifier = Modifier
) {
    val motion = StrataTheme.motion

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = deckMode,
            transitionSpec = {
                (fadeIn(motion.morphTween()) + scaleIn(initialScale = 0.94f, animationSpec = motion.morphTween())) togetherWith
                    (fadeOut(motion.fadeTween()) + scaleOut(targetScale = 0.96f, animationSpec = motion.fadeTween()))
            },
            label = "cameraMorphingDeck"
        ) { mode ->
            when (mode) {
                CameraDeckMode.DEFAULT -> DefaultFocalDeckRow(
                    selectedLens = selectedLens,
                    ultrawideLens = ultrawideLens,
                    mainRearLens = mainRearLens,
                    baseEquiv35mm = baseEquiv35mm,
                    cropFactor = cropFactor,
                    onSelectUltrawide = onSelectUltrawide,
                    onSelectFocalCrop = onSelectFocalCrop,
                    onOpenQuickControls = onOpenQuickControls,
                    iconRotation = iconRotation
                )

                CameraDeckMode.QUICK_CONTROLS -> QuickControlsCapsule(
                    onOpenSettings = onOpenSettings,
                    dateStampOn = dateStampOn,
                    dateSubBarOpen = dateSubBarOpen,
                    onToggleDateSubBar = onToggleDateSubBar,
                    exposureActiveOrOpen = exposureActiveOrOpen,
                    onToggleExposureSubBar = onToggleExposureSubBar,
                    gridOverlayOn = gridOverlayOn,
                    onToggleGrid = onToggleGrid,
                    onClose = onCloseQuickControls,
                    iconRotation = iconRotation
                )

                CameraDeckMode.FILM_STRIP -> FullBleedFilmStrip(
                    activeStock = activeStock,
                    stockThumbnails = stockThumbnails,
                    onSelectStock = onSelectStock
                )
            }
        }
    }
}

@Composable
private fun DefaultFocalDeckRow(
    selectedLens: VerifiedRawLens?,
    ultrawideLens: VerifiedRawLens?,
    mainRearLens: VerifiedRawLens?,
    baseEquiv35mm: Float,
    cropFactor: Float,
    onSelectUltrawide: (VerifiedRawLens) -> Unit,
    onSelectFocalCrop: (VerifiedRawLens?, Float) -> Unit,
    onOpenQuickControls: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        // Centered focal-length capsule (hidden on front camera)
        if (selectedLens?.facing != LensFacing.FRONT) {
            val mainBaseEquiv = mainRearLens?.focalLength35mmEquiv ?: baseEquiv35mm
            val isMainActive = selectedLens?.facing != LensFacing.FRONT && selectedLens?.label == "1x"

            // Determine which focal entry is active (if user pinched between presets, highlight nearest or show exact)
            val matchedPreset = if (isMainActive) {
                FocalLengthPreset.entries.firstOrNull { preset ->
                    abs(cropFactor - preset.cropFactorFor(mainBaseEquiv)) < 0.08f
                }
            } else {
                null
            }

            Row(
                modifier = Modifier
                    .height(42.dp)
                    .clip(shapes.capsule)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (ultrawideLens != null) {
                    val isUwSelected = selectedLens?.stableKey == ultrawideLens.stableKey
                    val uwMm = ultrawideLens.focalLength35mmEquiv.roundToInt().takeIf { it > 0 } ?: 14
                    FocalCapsuleItem(
                        numberLabel = "$uwMm",
                        active = isUwSelected,
                        onClick = { onSelectUltrawide(ultrawideLens) }
                    )
                }

                FocalLengthPreset.entries.forEach { preset ->
                    val targetCrop = preset.cropFactorFor(mainBaseEquiv)
                    val isSelected = isMainActive && matchedPreset == preset
                    val mmInt = if (preset == FocalLengthPreset.MM_23 && mainBaseEquiv > 0f) {
                        mainBaseEquiv.roundToInt()
                    } else {
                        preset.equivMm
                    }
                    FocalCapsuleItem(
                        numberLabel = "$mmInt",
                        active = isSelected,
                        onClick = { onSelectFocalCrop(mainRearLens, targetCrop) }
                    )
                }

                // If user pinch-zoomed to a custom intermediate focal length (e.g. 31mm), show active readout cleanly
                if (isMainActive && matchedPreset == null) {
                    val customMm = (mainBaseEquiv * cropFactor).roundToInt()
                    FocalCapsuleItem(
                        numberLabel = "$customMm",
                        active = true,
                        onClick = {}
                    )
                }
            }
        }

        // Right-aligned 40dp circular 4-dot Quick Controls button
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(40.dp)
                .clip(CircleShape)
                .background(colors.surfaceCapsule)
                .border(0.75.dp, colors.hairlineBorder, CircleShape)
                .clickable(onClick = onOpenQuickControls),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_strata_four_dots),
                contentDescription = "Quick Controls",
                tint = colors.textPrimary,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(iconRotation)
            )
        }
    }
}

@Composable
private fun FocalCapsuleItem(
    numberLabel: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val bg by animateColorAsState(
        targetValue = if (active) colors.surfaceActive else colors.canvas.copy(alpha = 0f),
        animationSpec = motion.fastTween(),
        label = "focalItemBg"
    )
    val fg by animateColorAsState(
        targetValue = if (active) colors.textPrimary else colors.textSecondary,
        animationSpec = motion.fastTween(),
        label = "focalItemFg"
    )

    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(shapes.capsule)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = if (active) 11.dp else 9.dp),
        contentAlignment = Alignment.Center
    ) {
        // Rule: ONLY the active focal length displays the "mm" suffix inside the surfaceActive pill
        Text(
            text = if (active) "${numberLabel}mm" else numberLabel,
            style = if (active) typography.capsuleLabelActive else typography.capsuleLabel,
            color = fg,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun QuickControlsCapsule(
    onOpenSettings: () -> Unit,
    dateStampOn: Boolean,
    dateSubBarOpen: Boolean,
    onToggleDateSubBar: () -> Unit,
    exposureActiveOrOpen: Boolean,
    onToggleExposureSubBar: () -> Unit,
    gridOverlayOn: Boolean,
    onToggleGrid: () -> Unit,
    onClose: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion

    val dateTint by animateColorAsState(
        targetValue = when {
            dateStampOn -> colors.accentDate
            dateSubBarOpen -> colors.accentPrimary
            else -> colors.textPrimary
        },
        animationSpec = motion.fastTween(),
        label = "qcDateTint"
    )
    val exposureTint by animateColorAsState(
        targetValue = if (exposureActiveOrOpen) colors.accentPrimary else colors.textPrimary,
        animationSpec = motion.fastTween(),
        label = "qcExposureTint"
    )
    val gridTint by animateColorAsState(
        targetValue = if (gridOverlayOn) colors.accentPrimary else colors.textPrimary,
        animationSpec = motion.fastTween(),
        label = "qcGridTint"
    )

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .height(46.dp)
                .clip(shapes.capsule)
                .background(colors.surfaceCapsule)
                .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                .padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Settings (Gear)
            QuickControlIcon(
                iconRes = R.drawable.ic_strata_settings,
                contentDescription = "Settings and About",
                tint = colors.textPrimary,
                rotation = iconRotation,
                onClick = onOpenSettings
            )

            // 2. Quartz Date (Calendar)
            QuickControlIcon(
                iconRes = R.drawable.ic_strata_calendar,
                contentDescription = "Quartz Date Stamp",
                tint = dateTint,
                rotation = iconRotation,
                onClick = onToggleDateSubBar
            )

            // 3. Exposure / Controls (+/- circle)
            QuickControlIcon(
                iconRes = R.drawable.ic_strata_exposure_pm,
                contentDescription = "Exposure and Camera Controls",
                tint = exposureTint,
                rotation = iconRotation,
                onClick = onToggleExposureSubBar
            )

            // 4. Grid (#)
            QuickControlIcon(
                iconRes = R.drawable.ic_strata_grid_hash,
                contentDescription = "Rule of Thirds Grid",
                tint = gridTint,
                rotation = iconRotation,
                onClick = onToggleGrid
            )

            // 5. Close (×) circular button on the right end
            Box(
                modifier = Modifier
                    .padding(start = 2.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceActive)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_strata_close),
                    contentDescription = "Close Quick Controls",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun QuickControlIcon(
    iconRes: Int,
    contentDescription: String,
    tint: androidx.compose.ui.graphics.Color,
    rotation: Float,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier
                .size(20.dp)
                .rotate(rotation)
        )
    }
}

@Composable
private fun FullBleedFilmStrip(
    activeStock: FilmStock,
    stockThumbnails: Map<FilmStock, Bitmap>,
    onSelectStock: (FilmStock) -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val stocks = FilmStock.entries
    val listState = rememberLazyListState()

    LaunchedEffect(activeStock) {
        val idx = stocks.indexOf(activeStock).coerceAtLeast(0)
        listState.animateScrollToItem(index = (idx - 1).coerceAtLeast(0))
    }

    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        itemsIndexed(stocks, key = { _, stock -> stock.id }) { _, stock ->
            val selected = stock == activeStock
            val scale by animateFloatAsState(
                targetValue = if (selected) 1.05f else 1.0f,
                animationSpec = motion.fastTween(),
                label = "filmThumbScale"
            )
            val borderColor by animateColorAsState(
                targetValue = if (selected) colors.surfaceChipFilled else colors.hairlineBorder,
                animationSpec = motion.fastTween(),
                label = "filmThumbBorder"
            )
            val bmp = stockThumbnails[stock]

            Box(
                modifier = Modifier
                    .size(56.dp)
                    .scale(scale)
                    .clip(shapes.stockThumb)
                    .background(colors.surfaceCapsule)
                    .border(
                        width = if (selected) 2.dp else 0.75.dp,
                        color = borderColor,
                        shape = shapes.stockThumb
                    )
                    .clickable { onSelectStock(stock) },
                contentAlignment = Alignment.Center
            ) {
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stock.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}
