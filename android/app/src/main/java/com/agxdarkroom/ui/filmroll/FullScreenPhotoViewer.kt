package com.agxdarkroom.ui.filmroll

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import com.agxdarkroom.R
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.data.DarkroomGeometryEdit
import com.agxdarkroom.data.DarkroomGeometryTransform
import com.agxdarkroom.data.FullResMcCache
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.NativeLut3D
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.XRayStage
import com.agxdarkroom.ui.camera.FilmStripThumbRenderer
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.sameYHorizontalPillTransition
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.strataSafeBottomPadding
import com.agxdarkroom.ui.components.unifiedPillTransition
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private enum class ViewerInlineBar { NONE, FILM_STOCK, LENS_OPTICS }

/**
 * Full-Screen One UI 9 Photo Viewer on pure black (`canvas`):
 * - Floating top bar: `<` Back circle on top-left; ONE unified capsule pill on top-right
 *   (`RAW | POS | NEG | ⋮`) expanding strictly along the same Y-axis in-place to
 *   `FilmStock · Lens · Details · ×` (zero floating dropdown menu!)
 * - Unified draggable HorizontalPager: each page houses BOTH the photo AND its Push-Up
 *   Details & EXIF panel so swiping left/right slides the photo + details smoothly together!
 * - Live-scrubbing centered filmstrip + floating 4-icon Action Pill (or 2-action Restore/Delete)
 * - Dynamic inline Film Stock / Lens Optics bar morphing in-place of the action pill
 * - Clean One UI Save popup dialog (Quick Develop / Studio Develop / Original DNG)
 */
@Composable
fun FullScreenPhotoViewer(
    negatives: List<NegativeEntity>,
    initialAnchorId: Long,
    initialGridMode: LightboxViewMode,
    isRecycleBinMode: Boolean,
    deviceLenses: List<VerifiedRawLens>,
    pipelineManager: AgxPipelineManager,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onToggleFavorite: (NegativeEntity) -> Unit,
    onEditInDarkroom: (NegativeEntity) -> Unit,
    onSaveQuickToStrata: (NegativeEntity) -> Unit,
    onSaveStudioToStrata: (NegativeEntity) -> Unit,
    onQuickDevelop: (NegativeEntity) -> Unit,
    onStudioDevelop: (NegativeEntity) -> Unit,
    onExportOriginalDng: (NegativeEntity) -> Unit,
    onRequestDelete: (NegativeEntity) -> Unit,
    onRestoreFromRecycleBin: (NegativeEntity) -> Unit,
    onChangeStock: (NegativeEntity, FilmStock) -> Unit,
    onChangeLens: (NegativeEntity, Int) -> Unit,
    onActivePhotoChanged: (Long) -> Unit = {},
    onError: (String) -> Unit
) {
    if (negatives.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val context = LocalContext.current
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val initialPage = remember(initialAnchorId) {
        negatives.indexOfFirst { it.id == initialAnchorId }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(
        initialPage = initialPage.coerceIn(0, negatives.lastIndex),
        pageCount = { negatives.size }
    )
    val safePage = pagerState.currentPage.coerceIn(0, negatives.lastIndex)
    val currentEntity = negatives[safePage]

    var previewMode by remember {
        mutableStateOf(
            if (initialGridMode == LightboxViewMode.NEGATIVE) ViewerPreviewMode.NEG else ViewerPreviewMode.POS
        )
    }
    var chromeVisible by remember { mutableStateOf(true) }
    var topMenuExpanded by remember { mutableStateOf(false) }
    var inlineBar by remember { mutableStateOf(ViewerInlineBar.NONE) }
    var detailsOpen by remember { mutableStateOf(false) }
    var showSavePopup by remember { mutableStateOf(false) }

    // Active photo zoom-lock & vertical-dismiss state (raw pinch/pan Animatables live inside
    // ViewerPhotoPage so 120Hz zoom/pan causes ZERO recompositions of the viewer or HorizontalPager!)
    var isActivePageZoomed by remember { mutableStateOf(false) }
    var dragDismissY by remember { mutableFloatStateOf(0f) }

    // Miniature LUT-graded stock preview thumbnails for the inline Film Stock strip
    val bakedLuts = remember { mutableStateMapOf<FilmStock, NativeLut3D>() }
    val currentThumbForStrip = rememberCachedThumb(currentEntity, LightboxViewMode.POSITIVE, maxEdgePx = 128)
    val inlineStockThumbs by produceState<Map<FilmStock, Bitmap>>(
        initialValue = emptyMap(),
        key1 = currentEntity.id,
        key2 = inlineBar == ViewerInlineBar.FILM_STOCK,
        key3 = currentThumbForStrip
    ) {
        if (inlineBar != ViewerInlineBar.FILM_STOCK) return@produceState
        val base = currentThumbForStrip ?: return@produceState
        val luts = if (bakedLuts.size == FilmStock.entries.size) {
            bakedLuts.toMap()
        } else {
            withContext(Dispatchers.IO) {
                FilmStock.entries.associateWith { stock ->
                    bakedLuts[stock] ?: pipelineManager.bakeViewfinderLut3D(stock, 0f)
                }
            }.also { bakedLuts.putAll(it) }
        }
        value = withContext(Dispatchers.Default) {
            FilmStripThumbRenderer.buildLutGradedStockThumbs(base, luts)
        }
    }

    LaunchedEffect(safePage, currentEntity.id) {
        onActivePhotoChanged(currentEntity.id)
        isActivePageZoomed = false
        dragDismissY = 0f
        if (inlineBar != ViewerInlineBar.NONE) {
            inlineBar = ViewerInlineBar.NONE
        }
        if (topMenuExpanded) {
            topMenuExpanded = false
        }
    }

    BackHandler {
        when {
            detailsOpen -> detailsOpen = false
            topMenuExpanded -> topMenuExpanded = false
            inlineBar != ViewerInlineBar.NONE -> inlineBar = ViewerInlineBar.NONE
            else -> onDismiss()
        }
    }

    val detailsProgress by animateFloatAsState(
        targetValue = if (detailsOpen) 1f else 0f,
        animationSpec = motion.springMorph(),
        label = "detailsPushUpProgress"
    )

    val dismissProgress = (dragDismissY / 420f).coerceIn(0f, 1f)
    val bgAlpha by animateFloatAsState(
        targetValue = (1f - dismissProgress * 0.65f).coerceIn(0.35f, 1f),
        animationSpec = motion.fastTween(),
        label = "viewerBgAlpha"
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas.copy(alpha = bgAlpha))
    ) {
        val totalHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val density = LocalDensity.current
        // Photo viewport smoothly shrinks from 100% height -> top 44% when Details & EXIF pushes up
        val photoAreaHeightDp = with(density) {
            (totalHeightPx * (1f - 0.56f * detailsProgress)).coerceAtLeast(120f).toDp()
        }
        val detailsOffsetYPx = (totalHeightPx * (1f - 0.56f * detailsProgress)).roundToInt()
        val detailsHeightDp = with(density) { (totalHeightPx * 0.56f).toDp() }

        // Unified Draggable HorizontalPager: EACH page holds BOTH the pushed-up photo AND its Details/EXIF panel!
        HorizontalPager(
            state = pagerState,
            key = { index -> negatives.getOrNull(index)?.id ?: index },
            userScrollEnabled = !isActivePageZoomed && dragDismissY == 0f,
            pageSpacing = 16.dp,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val entity = negatives.getOrNull(page) ?: return@HorizontalPager
            val isCurrent = page == safePage

            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(photoAreaHeightDp)
                        .clipToBounds()
                ) {
                    ViewerPhotoPage(
                        context = context,
                        entity = entity,
                        isCurrentPage = isCurrent,
                        previewMode = previewMode,
                        detailsOpen = detailsOpen,
                        pipelineManager = pipelineManager,
                        dragDismissY = if (isCurrent) dragDismissY else 0f,
                        onZoomedStateChange = { zoomed ->
                            if (isCurrent) isActivePageZoomed = zoomed
                        },
                        onDragDismissYChange = { dy -> dragDismissY = dy },
                        onSingleTap = {
                            when {
                                detailsOpen -> detailsOpen = false
                                topMenuExpanded -> topMenuExpanded = false
                                inlineBar != ViewerInlineBar.NONE -> inlineBar = ViewerInlineBar.NONE
                                else -> chromeVisible = !chromeVisible
                            }
                        },
                        onSwipeUpDetails = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            topMenuExpanded = false
                            inlineBar = ViewerInlineBar.NONE
                            isActivePageZoomed = false
                            detailsOpen = true
                        },
                        onSwipeDown = {
                            if (detailsOpen) {
                                detailsOpen = false
                            } else {
                                onDismiss()
                            }
                        },
                        onError = onError
                    )
                }

                // Pushed-up Details & EXIF panel bound directly to THIS pager page!
                if (detailsProgress > 0.01f) {
                    PhotoDetailsPushUpPanel(
                        entity = entity,
                        deviceLenses = deviceLenses,
                        onCollapse = { detailsOpen = false },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(detailsHeightDp)
                            .offset { IntOffset(0, detailsOffsetYPx) }
                    )
                }
            }
        }

        // Floating Top Bar: Top-Left `<` Back circle · Top-Right ONE unified expanding capsule pill
        AnimatedVisibility(
            visible = chromeVisible && dragDismissY < 40f && detailsProgress < 0.08f,
            enter = fadeIn(motion.mediumTween()),
            exit = fadeOut(motion.exitTween()),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                contentAlignment = Alignment.Center
            ) {
                // Top-Left: Circular Back button
                StrataPillCircleButton(
                    iconRes = R.drawable.ic_agx_back,
                    contentDescription = "Back",
                    onClick = onDismiss,
                    size = 44.dp,
                    iconSize = 20.dp,
                    backgroundColor = colors.surfaceCapsule,
                    showBorder = true,
                    modifier = Modifier.align(Alignment.CenterStart)
                )

                // Top-Right: ONE unified pill (`RAW | POS | NEG | ⋮` <-> `FilmStock · Lens · Details · ×`)
                // Expanding/retracting strictly along the exact same Y-axis (zero diagonal drift!)
                StrataSurfacePill(
                    height = 44.dp,
                    backgroundColor = colors.surfaceCapsule,
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) {
                    AnimatedContent(
                        targetState = topMenuExpanded,
                        contentAlignment = Alignment.CenterEnd,
                        transitionSpec = { motion.sameYHorizontalPillTransition(expandFrom = Alignment.End) },
                        label = "viewerUnifiedTopRightPill"
                    ) { expanded ->
                        if (!expanded) {
                            Row(
                                modifier = Modifier
                                    .height(44.dp)
                                    .padding(end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                StrataGlidingSegmentedPill(
                                    options = listOf(
                                        ViewerPreviewMode.RAW to "RAW",
                                        ViewerPreviewMode.POS to "POS",
                                        ViewerPreviewMode.NEG to "NEG"
                                    ),
                                    selected = previewMode,
                                    onSelect = { nextMode ->
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        previewMode = nextMode
                                    },
                                    height = 44.dp,
                                    innerPadding = 4.dp,
                                    itemHorizontalPadding = 11.dp,
                                    activeFillColor = colors.surfaceChipFilled,
                                    activeTextColor = colors.onSurfaceChipFilled,
                                    inactiveTextColor = colors.textSecondary,
                                    fontSize = 11.5.sp
                                )

                                Box(
                                    modifier = Modifier
                                        .size(width = 1.dp, height = 18.dp)
                                        .background(colors.sheetDivider)
                                )

                                StrataPillCircleButton(
                                    iconRes = R.drawable.ic_agx_more_vert,
                                    contentDescription = "Photo options",
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        topMenuExpanded = true
                                    },
                                    size = 36.dp,
                                    iconSize = 18.dp
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .height(44.dp)
                                    .padding(start = 6.dp, end = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (!isRecycleBinMode) {
                                    UnifiedPillActionText(
                                        label = "FilmStock",
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            topMenuExpanded = false
                                            inlineBar = ViewerInlineBar.FILM_STOCK
                                        }
                                    )
                                    UnifiedPillActionText(
                                        label = "Lens",
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            topMenuExpanded = false
                                            inlineBar = ViewerInlineBar.LENS_OPTICS
                                        }
                                    )
                                }
                                UnifiedPillActionText(
                                    label = "Details",
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        topMenuExpanded = false
                                        inlineBar = ViewerInlineBar.NONE
                                        isActivePageZoomed = false
                                        detailsOpen = true
                                    }
                                )
                                StrataPillCircleButton(
                                    iconRes = R.drawable.ic_strata_close,
                                    contentDescription = "Close options",
                                    onClick = { topMenuExpanded = false },
                                    size = 34.dp,
                                    iconSize = 14.dp,
                                    backgroundColor = colors.surfaceActive
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating Bottom Dock: Morphs cleanly in-place between Filmstrip+ActionPill and Inline Stock / Lens Bars!
        AnimatedVisibility(
            visible = chromeVisible && dragDismissY < 40f && detailsProgress < 0.08f,
            enter = fadeIn(motion.mediumTween()),
            exit = fadeOut(motion.exitTween()),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .strataSafeBottomPadding(StrataTheme.spacing.viewerBottomBuffer)
        ) {
            AnimatedContent(
                targetState = inlineBar,
                contentAlignment = Alignment.BottomCenter,
                transitionSpec = { motion.unifiedPillTransition() },
                label = "viewerBottomDockMorph"
            ) { barMode ->
                when (barMode) {
                    ViewerInlineBar.NONE -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            CenteredFilmstripScrubber(
                                negatives = negatives,
                                activeIndex = safePage,
                                thumbMode = if (previewMode == ViewerPreviewMode.NEG) {
                                    LightboxViewMode.NEGATIVE
                                } else {
                                    LightboxViewMode.POSITIVE
                                },
                                onScrubToIndex = { targetIdx ->
                                    if (targetIdx in negatives.indices && targetIdx != pagerState.currentPage) {
                                        scope.launch { pagerState.scrollToPage(targetIdx) }
                                    }
                                },
                                onTapIndex = { targetIdx ->
                                    if (targetIdx in negatives.indices && targetIdx != safePage) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        scope.launch { pagerState.animateScrollToPage(targetIdx) }
                                    }
                                }
                            )

                            if (isRecycleBinMode) {
                                RecycleBinActionPill(
                                    isBusy = isBusy,
                                    onRestoreClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onRestoreFromRecycleBin(currentEntity)
                                    },
                                    onPermanentDeleteClick = { onRequestDelete(currentEntity) }
                                )
                            } else {
                                ViewerActionPill(
                                    isFavorite = currentEntity.isPinned,
                                    isBusy = isBusy,
                                    onToggleFavorite = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleFavorite(currentEntity)
                                    },
                                    onEditClick = { onEditInDarkroom(currentEntity) },
                                    onSaveClick = { showSavePopup = true },
                                    onDeleteClick = { onRequestDelete(currentEntity) }
                                )
                            }
                        }
                    }

                    ViewerInlineBar.FILM_STOCK -> {
                        ViewerInlineFilmStockBar(
                            activeStock = FilmStock.fromId(currentEntity.stockId),
                            stockPreviewThumbs = inlineStockThumbs,
                            fallbackThumb = currentThumbForStrip,
                            onSelectStock = { stock ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (previewMode == ViewerPreviewMode.RAW) previewMode = ViewerPreviewMode.POS
                                onChangeStock(currentEntity, stock)
                            },
                            onClose = { inlineBar = ViewerInlineBar.NONE }
                        )
                    }

                    ViewerInlineBar.LENS_OPTICS -> {
                        ViewerInlineLensOpticsBar(
                            currentStockId = currentEntity.stockId,
                            currentLensId = currentEntity.lensProfileId,
                            opticalStopF = currentEntity.opticalStopF,
                            onSelectLensPrefId = { lensPrefId ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (previewMode == ViewerPreviewMode.RAW) previewMode = ViewerPreviewMode.POS
                                onChangeLens(currentEntity, lensPrefId)
                            },
                            onClose = { inlineBar = ViewerInlineBar.NONE }
                        )
                    }
                }
            }
        }
    }

    // Shared One UI 9 Save / Export Popup Dialog
    if (showSavePopup) {
        OneUiSavePopupDialog(
            stockName = FilmStock.fromId(currentEntity.stockId).displayName,
            isBusy = isBusy,
            initialMode = SaveModalMode.EXPORT,
            onSaveQuick = {
                showSavePopup = false
                onSaveQuickToStrata(currentEntity)
            },
            onSaveStudio = {
                showSavePopup = false
                onSaveStudioToStrata(currentEntity)
            },
            onExportQuick = {
                showSavePopup = false
                onQuickDevelop(currentEntity)
            },
            onExportStudio = {
                showSavePopup = false
                onStudioDevelop(currentEntity)
            },
            onExportOriginalDng = {
                showSavePopup = false
                onExportOriginalDng(currentEntity)
            },
            onDismiss = { showSavePopup = false }
        )
    }
}

@Composable
private fun UnifiedPillActionText(
    label: String,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(CircleShape)
            .strataPressable(pressedScale = 0.92f, onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = typography.chipLabelActive.copy(fontSize = 12.sp),
            color = colors.textPrimary,
            maxLines = 1,
            softWrap = false
        )
    }
}

private data class ViewerImageState(
    val bitmap: Bitmap? = null,
    val isLoadingLive: Boolean = false
)

@Composable
private fun ViewerPhotoPage(
    context: Context,
    entity: NegativeEntity,
    isCurrentPage: Boolean,
    previewMode: ViewerPreviewMode,
    detailsOpen: Boolean,
    pipelineManager: AgxPipelineManager,
    dragDismissY: Float,
    onZoomedStateChange: (Boolean) -> Unit,
    onDragDismissYChange: (Float) -> Unit,
    onSingleTap: () -> Unit,
    onSwipeUpDetails: () -> Unit,
    onSwipeDown: () -> Unit,
    onError: (String) -> Unit
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val swipeUpThresholdPx = with(density) { 78.dp.toPx() }
    val swipeDownThresholdPx = with(density) { 96.dp.toPx() }
    val doubleTapSlopPx = with(density) { 48.dp.toPx() }

    // Local draw-phase Animatables (matching DarkroomCanvas): live pinch/pan calls snapTo() with
    // ZERO recompositions, while double-tap zoom in/out uses synchronized springs on all 3 axes!
    val scaleAnim = remember(entity.id) { Animatable(1f) }
    val offsetXAnim = remember(entity.id) { Animatable(0f) }
    val offsetYAnim = remember(entity.id) { Animatable(0f) }

    val latestDetailsOpen by rememberUpdatedState(detailsOpen)
    val latestOnZoomedStateChange by rememberUpdatedState(onZoomedStateChange)
    val latestOnDragDismissYChange by rememberUpdatedState(onDragDismissYChange)
    val latestOnSingleTap by rememberUpdatedState(onSingleTap)
    val latestOnSwipeUpDetails by rememberUpdatedState(onSwipeUpDetails)
    val latestOnSwipeDown by rememberUpdatedState(onSwipeDown)

    LaunchedEffect(isCurrentPage, detailsOpen) {
        if (!isCurrentPage || detailsOpen) {
            scaleAnim.snapTo(1f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            if (isCurrentPage) {
                latestOnZoomedStateChange(false)
            }
        }
    }

    val thumbFallback = rememberCachedThumb(
        entity = entity,
        mode = if (previewMode == ViewerPreviewMode.NEG) LightboxViewMode.NEGATIVE else LightboxViewMode.POSITIVE,
        maxEdgePx = 1024
    )

    val cacheKey = remember(entity, previewMode) { ViewerPreviewCache.cacheKey(entity, previewMode) }
    val imageState by produceState(
        initialValue = ViewerImageState(
            bitmap = ViewerPreviewCache.getMemory(cacheKey)
                ?: if (previewMode == ViewerPreviewMode.RAW) null else thumbFallback,
            isLoadingLive = ViewerPreviewCache.getMemory(cacheKey) == null && isCurrentPage
        ),
        key1 = cacheKey,
        key2 = isCurrentPage
    ) {
        ViewerPreviewCache.getMemory(cacheKey)?.let { memBmp ->
            value = ViewerImageState(bitmap = memBmp, isLoadingLive = false)
            return@produceState
        }

        val diskBmp = withContext(Dispatchers.IO) {
            ViewerPreviewCache.getOrLoadFromDisk(context, entity, previewMode)
        }
        if (diskBmp != null) {
            value = ViewerImageState(bitmap = diskBmp, isLoadingLive = false)
            return@produceState
        }

        if (!isCurrentPage) {
            value = ViewerImageState(
                bitmap = if (previewMode == ViewerPreviewMode.RAW) null else thumbFallback,
                isLoadingLive = false
            )
            return@produceState
        }

        value = ViewerImageState(
            bitmap = if (previewMode == ViewerPreviewMode.RAW) null else thumbFallback,
            isLoadingLive = true
        )

        val rendered = withContext(Dispatchers.IO) {
            renderViewerBitmapSafely(
                context = context,
                entity = entity,
                mode = previewMode,
                pipelineManager = pipelineManager,
                onError = onError
            )
        }
        if (rendered != null) {
            withContext(Dispatchers.IO) {
                ViewerPreviewCache.putMemoryAndDisk(context, entity, previewMode, rendered)
            }
            value = ViewerImageState(bitmap = rendered, isLoadingLive = false)
        } else {
            value = ViewerImageState(
                bitmap = thumbFallback,
                isLoadingLive = false
            )
        }
    }

    val displayBmp = imageState.bitmap ?: if (previewMode == ViewerPreviewMode.RAW) null else thumbFallback
    val displayImageBitmap = remember(displayBmp) { displayBmp?.asImageBitmap() }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val boxW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val boxH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val imgW = displayBmp?.width?.toFloat()?.coerceAtLeast(1f) ?: boxW
        val imgH = displayBmp?.height?.toFloat()?.coerceAtLeast(1f) ?: boxH
        val fitScale = min(boxW / imgW, boxH / imgH)
        val fittedW = (imgW * fitScale).coerceAtLeast(1f)
        val fittedH = (imgH * fitScale).coerceAtLeast(1f)

        val latestBoxW by rememberUpdatedState(boxW)
        val latestBoxH by rememberUpdatedState(boxH)
        val latestFittedW by rememberUpdatedState(fittedW)
        val latestFittedH by rememberUpdatedState(fittedH)

        fun maxPanX(scale: Float): Float = ((latestFittedW * scale - latestBoxW) * 0.5f).coerceAtLeast(0f)
        fun maxPanY(scale: Float): Float = ((latestFittedH * scale - latestBoxH) * 0.5f).coerceAtLeast(0f)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(entity.id) {
                    val touchSlop = viewConfiguration.touchSlop
                    val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis
                    var lastTapTimeMs = 0L
                    var lastTapPos = Offset.Zero
                    var pendingSingleTapJob: Job? = null

                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downPos = firstDown.position
                        var curScale = scaleAnim.value
                        var curX = offsetXAnim.value
                        var curY = offsetYAnim.value
                        var reportedZoomed = curScale > 1.02f

                        var multiTouchSeen = false
                        var movedBeyondSlop = false
                        var verticalLocked = false
                        var verticalDragAcc = 0f
                        var horizontalDragAcc = 0f
                        var lastUpPos = downPos

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                event.changes.firstOrNull()?.let { lastUpPos = it.position }
                                break
                            }

                            if (pressed.size >= 2 && !latestDetailsOpen) {
                                multiTouchSeen = true
                                movedBeyondSlop = true
                                pendingSingleTapJob?.cancel()
                                verticalLocked = false

                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = false)
                                if (zoomChange != 1f || panChange != Offset.Zero) {
                                    event.changes.forEach { it.consume() }
                                    val oldScale = curScale
                                    val newScale = (oldScale * zoomChange).coerceIn(1.0f, 6.0f)

                                    val cx = if (centroid != Offset.Unspecified) centroid.x - latestBoxW * 0.5f else 0f
                                    val cy = if (centroid != Offset.Unspecified) centroid.y - latestBoxH * 0.5f else 0f
                                    val scaleRatio = newScale / oldScale.coerceAtLeast(1e-3f)
                                    val rawX = (curX - cx) * scaleRatio + cx + panChange.x
                                    val rawY = (curY - cy) * scaleRatio + cy + panChange.y

                                    val boundX = maxPanX(newScale)
                                    val boundY = maxPanY(newScale)
                                    val clampedX = if (newScale <= 1.02f) 0f else rawX.coerceIn(-boundX, boundX)
                                    val clampedY = if (newScale <= 1.02f) 0f else rawY.coerceIn(-boundY, boundY)

                                    curScale = newScale
                                    curX = clampedX
                                    curY = clampedY
                                    val nowZoomed = newScale > 1.02f
                                    if (nowZoomed != reportedZoomed) {
                                        reportedZoomed = nowZoomed
                                        latestOnZoomedStateChange(nowZoomed)
                                    }
                                    scope.launch {
                                        scaleAnim.snapTo(newScale)
                                        offsetXAnim.snapTo(clampedX)
                                        offsetYAnim.snapTo(clampedY)
                                    }
                                    latestOnDragDismissYChange(0f)
                                }
                            } else if (!multiTouchSeen) {
                                val change = pressed[0]
                                if (change.isConsumed) {
                                    movedBeyondSlop = true
                                    continue
                                }
                                val panChange = change.positionChange()
                                val distFromDown = (change.position - downPos).getDistance()
                                if (distFromDown > touchSlop) {
                                    movedBeyondSlop = true
                                    pendingSingleTapJob?.cancel()
                                }

                                if (curScale > 1.02f && !latestDetailsOpen) {
                                    // Gate zoomed pan behind touchSlop so micro-jitter never breaks double-tap zoom-out!
                                    if (movedBeyondSlop && panChange != Offset.Zero) {
                                        change.consume()
                                        val boundX = maxPanX(curScale)
                                        val boundY = maxPanY(curScale)
                                        val clampedX = (curX + panChange.x).coerceIn(-boundX, boundX)
                                        val clampedY = (curY + panChange.y).coerceIn(-boundY, boundY)
                                        curX = clampedX
                                        curY = clampedY
                                        scope.launch {
                                            offsetXAnim.snapTo(clampedX)
                                            offsetYAnim.snapTo(clampedY)
                                        }
                                    }
                                } else {
                                    horizontalDragAcc += panChange.x
                                    verticalDragAcc += panChange.y
                                    // Never consume horizontal drags so HorizontalPager gets true 1:1 finger tracking!
                                    if (!verticalLocked && abs(verticalDragAcc) > 20f && abs(verticalDragAcc) > abs(horizontalDragAcc) * 1.35f) {
                                        verticalLocked = true
                                        movedBeyondSlop = true
                                        pendingSingleTapJob?.cancel()
                                    }
                                    if (verticalLocked) {
                                        change.consume()
                                        if (!latestDetailsOpen) {
                                            latestOnDragDismissYChange(verticalDragAcc.coerceAtLeast(0f))
                                        }
                                    }
                                }
                            }
                        }

                        // Gesture completed: resolve vertical swipe, pinch settle, double-tap, or single-tap
                        if (verticalLocked) {
                            when {
                                !latestDetailsOpen && verticalDragAcc < -swipeUpThresholdPx -> {
                                    latestOnDragDismissYChange(0f)
                                    latestOnSwipeUpDetails()
                                }
                                verticalDragAcc > swipeDownThresholdPx -> {
                                    latestOnDragDismissYChange(0f)
                                    latestOnSwipeDown()
                                }
                                else -> {
                                    latestOnDragDismissYChange(0f)
                                }
                            }
                        } else if (multiTouchSeen) {
                            if (curScale <= 1.05f) {
                                latestOnZoomedStateChange(false)
                                val settleSpring = spring<Float>(dampingRatio = 0.88f, stiffness = 460f)
                                scope.launch {
                                    launch { scaleAnim.animateTo(1f, settleSpring) }
                                    launch { offsetXAnim.animateTo(0f, settleSpring) }
                                    launch { offsetYAnim.animateTo(0f, settleSpring) }
                                }
                            }
                        } else if (!movedBeyondSlop && !firstDown.isConsumed) {
                            val now = System.currentTimeMillis()
                            val elapsed = now - lastTapTimeMs
                            if (elapsed in 30L..doubleTapTimeoutMs &&
                                (lastUpPos - lastTapPos).getDistance() <= doubleTapSlopPx
                            ) {
                                // Double-tap confirmed: cancel pending single-tap & spring zoom in OR out!
                                pendingSingleTapJob?.cancel()
                                lastTapTimeMs = 0L
                                val zoomSpring = spring<Float>(dampingRatio = 0.85f, stiffness = 420f)
                                if (latestDetailsOpen) {
                                    latestOnSwipeDown()
                                } else if (scaleAnim.value > 1.05f) {
                                    latestOnZoomedStateChange(false)
                                    scope.launch {
                                        launch { scaleAnim.animateTo(1f, zoomSpring) }
                                        launch { offsetXAnim.animateTo(0f, zoomSpring) }
                                        launch { offsetYAnim.animateTo(0f, zoomSpring) }
                                    }
                                } else {
                                    val targetScale = 2.6f
                                    val cx = lastUpPos.x - latestBoxW * 0.5f
                                    val cy = lastUpPos.y - latestBoxH * 0.5f
                                    val targetX = (-cx * (targetScale - 1f)).coerceIn(-maxPanX(targetScale), maxPanX(targetScale))
                                    val targetY = (-cy * (targetScale - 1f)).coerceIn(-maxPanY(targetScale), maxPanY(targetScale))
                                    latestOnZoomedStateChange(true)
                                    scope.launch {
                                        launch { scaleAnim.animateTo(targetScale, zoomSpring) }
                                        launch { offsetXAnim.animateTo(targetX, zoomSpring) }
                                        launch { offsetYAnim.animateTo(targetY, zoomSpring) }
                                    }
                                }
                            } else {
                                lastTapTimeMs = now
                                lastTapPos = lastUpPos
                                pendingSingleTapJob?.cancel()
                                pendingSingleTapJob = scope.launch {
                                    delay(doubleTapTimeoutMs)
                                    latestOnSingleTap()
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            var showUnavailableText by remember(cacheKey) { mutableStateOf(false) }
            LaunchedEffect(cacheKey, displayImageBitmap, imageState.isLoadingLive) {
                if (displayImageBitmap != null || imageState.isLoadingLive) {
                    showUnavailableText = false
                } else {
                    delay(1000L)
                    showUnavailableText = true
                }
            }

            Crossfade(
                targetState = displayImageBitmap,
                animationSpec = motion.mediumTween(),
                label = "viewerImageCrossfade"
            ) { imgBmp ->
                if (imgBmp != null) {
                    Image(
                        bitmap = imgBmp,
                        contentDescription = FilmStock.fromId(entity.stockId).displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val dismissScale = 1f - (dragDismissY / 1400f).coerceIn(0f, 0.16f)
                                val effScale = scaleAnim.value * dismissScale
                                scaleX = effScale
                                scaleY = effScale
                                translationX = offsetXAnim.value
                                translationY = offsetYAnim.value + dragDismissY
                            }
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (showUnavailableText) {
                            Text(
                                text = "Preview unavailable",
                                style = StrataTheme.typography.caption,
                                color = colors.textSecondary
                            )
                        } else {
                            CircularProgressIndicator(
                                color = colors.accentPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }
            }

            if (imageState.isLoadingLive && displayImageBitmap != null) {
                CircularProgressIndicator(
                    color = colors.accentPrimary,
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 64.dp, end = 22.dp)
                        .size(18.dp)
                )
            }
        }
    }
}

private fun renderViewerBitmapSafely(
    context: Context,
    entity: NegativeEntity,
    mode: ViewerPreviewMode,
    pipelineManager: AgxPipelineManager,
    onError: (String) -> Unit
): Bitmap? {
    return try {
        val file = File(entity.dngPath)
        if (!file.exists()) {
            onError("RAW file is missing on disk")
            return null
        }

        // Persistent FullResMcCache lookup (P0 #1): for Monte Carlo photos in POS/NEG, serve
        // the cached upright Display P3 bitmap directly without touching Vulkan.
        if (entity.emulsionMode == EmulsionMode.MONTE_CARLO.id &&
            (mode == ViewerPreviewMode.POS || mode == ViewerPreviewMode.NEG)
        ) {
            val fastOrient = runCatching {
                ExifInterface(entity.dngPath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val fastDate = NegativeMetadataResolver.readDngCaptureDate(
                dngPath = entity.dngPath,
                fallbackCapturedAtMs = entity.capturedAtMs,
                nativeDateTimeOriginal = ""
            )
            val mcHash = FullResMcCache.computeRecipeHash(entity, mode.name, fastDate, fastOrient)
            val cachedMc = FullResMcCache.getDisplayBitmap(
                context = context,
                photoId = entity.id,
                viewMode = mode.name,
                recipeHash = mcHash,
                maxLongEdge = 1600
            )
            if (cachedMc != null) {
                return cachedMc
            }
        }

        // Atomic load + render under pipelineManager.renderLock (P0 #12) so concurrent pager
        // scrubs or background exports can never interleave another DNG and poison disk caches.
        val fullGeom = DarkroomGeometryEdit.fromEntity(entity)
        val (meta, bmp) = pipelineManager.withLoadedNegative(entity.dngPath) { loadedMeta ->
            when (mode) {
                ViewerPreviewMode.RAW -> {
                    val neutral = pipelineManager.renderNeutralPreviewBitmap(
                        cropFactor = entity.cropFactor,
                        aspectRatioMode = entity.aspectRatioMode,
                        exifOrientation = loadedMeta.orientation,
                        priority = GpuPriority.FOREGROUND_DARKROOM
                    )
                    neutral?.let {
                        // Apply framing geometry (without artistic vignette) so RAW matches cropped framing
                        DarkroomGeometryTransform.applyToUprightBitmap(it, fullGeom.copy(vignetteStrength = 0f))
                    }
                }

                ViewerPreviewMode.POS,
                ViewerPreviewMode.NEG -> {
                    val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                        dngPath = entity.dngPath,
                        fallbackCapturedAtMs = entity.capturedAtMs,
                        nativeDateTimeOriginal = loadedMeta.dateTimeOriginal
                    )
                    val req = entity.toRecipe().toRenderRequest(
                        emulsionOverride = EmulsionMode.HYBRID,
                        xrayStage = if (mode == ViewerPreviewMode.NEG) {
                            XRayStage.PASS3_EMULSION_DENSITY
                        } else {
                            XRayStage.FINAL
                        },
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.PROXY_2MP,
                        previewMaxLongEdge = 1600,
                        captureDate = captureDate,
                        exifOrientation = loadedMeta.orientation
                    )
                    val res = pipelineManager.render(req, priority = GpuPriority.FOREGROUND_DARKROOM)
                    if (!res.ok || res.cancelled || res.rgba8 == null || res.width <= 0 || res.height <= 0) {
                        if (!res.cancelled && res.error.isNotBlank()) {
                            onError(res.error)
                        }
                        null
                    } else {
                        val upright = AgxPipelineManager.rgba8ToDisplayP3Bitmap(
                            res.rgba8,
                            res.width,
                            res.height,
                            loadedMeta.orientation
                        )
                        // Apply persisted Darkroom geometry & vignette ONCE (matches Darkroom & Gallery exports)
                        DarkroomGeometryTransform.applyToUprightBitmap(upright, fullGeom)
                    }
                }
            }
        }
        if (!meta.ok) {
            onError(meta.error.ifBlank { "Unable to decode RAW negative" })
            return null
        }
        bmp
    } catch (t: Throwable) {
        onError(StrataCrashReporter.formatNonFatalMessage("Preview failed", t))
        null
    }
}
