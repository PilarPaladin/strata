package com.agxdarkroom.ui.filmroll

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.XRayStage
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/**
 * Full-Screen One UI 9 Photo Viewer on pure black (`canvas`), replacing the old bottom-sheet modal:
 * - Floating top bar: `<` Back circle, `RAW | POS | NEG` segmented pill, single `⋮` overflow button
 * - Edge-to-edge swipeable photo canvas: single-tap chrome toggle, double-tap & pinch zoom,
 *   swipe-up Details & EXIF, swipe-down dismiss to grid
 * - Bottom area: Centered Full-Bleed Filmstrip Scrubber + floating 4-icon Action Pill
 *   (Heart, Edit, Save, Delete)
 */
@Composable
fun FullScreenPhotoViewer(
    negatives: List<NegativeEntity>,
    initialAnchorId: Long,
    initialGridMode: LightboxViewMode,
    deviceLenses: List<VerifiedRawLens>,
    pipelineManager: AgxPipelineManager,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onToggleFavorite: (NegativeEntity) -> Unit,
    onEditInDarkroom: (NegativeEntity) -> Unit,
    onQuickSaveHybrid: (NegativeEntity) -> Unit,
    onDevelopMonteCarlo: (NegativeEntity) -> Unit,
    onRequestDelete: (NegativeEntity) -> Unit,
    onChangeStock: (NegativeEntity, FilmStock) -> Unit,
    onChangeLens: (NegativeEntity, Int) -> Unit,
    onError: (String) -> Unit
) {
    if (negatives.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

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
    var overflowExpanded by remember { mutableStateOf(false) }
    var activeRecipeSheet by remember { mutableStateOf<QuickRecipeKind?>(null) }
    var showDetailsSheet by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }

    // Active photo zoom / vertical-dismiss state
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var dragDismissY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(safePage) {
        zoomScale = 1f
        panOffset = Offset.Zero
        dragDismissY = 0f
    }

    BackHandler(onBack = onDismiss)

    val dismissProgress = (dragDismissY / 420f).coerceIn(0f, 1f)
    val bgAlpha by animateFloatAsState(
        targetValue = (1f - dismissProgress * 0.65f).coerceIn(0.35f, 1f),
        animationSpec = motion.fastTween(),
        label = "viewerBgAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas.copy(alpha = bgAlpha))
    ) {
        // Edge-to-Edge Horizontal Photo Pager
        HorizontalPager(
            state = pagerState,
            key = { index -> negatives.getOrNull(index)?.id ?: index },
            userScrollEnabled = zoomScale <= 1.02f && dragDismissY == 0f,
            pageSpacing = 16.dp,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val entity = negatives.getOrNull(page) ?: return@HorizontalPager
            val isCurrent = page == safePage

            ViewerPhotoPage(
                entity = entity,
                isCurrentPage = isCurrent,
                previewMode = previewMode,
                pipelineManager = pipelineManager,
                zoomScale = if (isCurrent) zoomScale else 1f,
                panOffset = if (isCurrent) panOffset else Offset.Zero,
                dragDismissY = if (isCurrent) dragDismissY else 0f,
                onZoomAndPanChange = { nextZoom, nextPan ->
                    zoomScale = nextZoom
                    panOffset = nextPan
                },
                onDragDismissYChange = { dy -> dragDismissY = dy },
                onSingleTap = { chromeVisible = !chromeVisible },
                onSwipeUpDetails = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showDetailsSheet = true
                },
                onSwipeDownDismiss = onDismiss,
                onError = onError
            )
        }

        // Floating Top Controls (Left: < Back · Center: RAW|POS|NEG · Right: single ⋮)
        AnimatedVisibility(
            visible = chromeVisible && dragDismissY < 40f,
            enter = fadeIn(motion.mediumTween()),
            exit = fadeOut(motion.exitTween()),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                // Left: Floating circular Back button
                StrataPillCircleButton(
                    iconRes = R.drawable.ic_agx_back,
                    contentDescription = "Back to Film Roll",
                    onClick = onDismiss,
                    size = 44.dp,
                    iconSize = 20.dp,
                    backgroundColor = colors.surfaceCapsule,
                    showBorder = true,
                    modifier = Modifier.align(Alignment.CenterStart)
                )

                // Center: Compact floating RAW | POS | NEG segmented pill
                StrataSurfacePill(
                    height = 42.dp,
                    backgroundColor = colors.surfaceCapsule,
                    modifier = Modifier.align(Alignment.Center)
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
                        height = 42.dp,
                        innerPadding = 4.dp,
                        itemHorizontalPadding = 13.dp,
                        activeFillColor = colors.surfaceChipFilled,
                        activeTextColor = colors.onSurfaceChipFilled,
                        inactiveTextColor = colors.textSecondary,
                        fontSize = 12.sp
                    )
                }

                // Right: Single floating circular 3-dot overflow button
                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                    StrataPillCircleButton(
                        iconRes = R.drawable.ic_agx_more_vert,
                        contentDescription = "Photo options",
                        onClick = { overflowExpanded = true },
                        size = 44.dp,
                        iconSize = 20.dp,
                        backgroundColor = colors.surfaceCapsule,
                        showBorder = true
                    )

                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        containerColor = colors.surfaceSheetGroup,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .widthIn(min = 204.dp)
                            .border(0.75.dp, colors.hairlineBorder, RoundedCornerShape(20.dp))
                    ) {
                        ViewerMenuRow(
                            title = "Film Stock…",
                            subtitle = FilmStock.fromId(currentEntity.stockId).shortName,
                            onClick = {
                                overflowExpanded = false
                                activeRecipeSheet = QuickRecipeKind.FILM_STOCK
                            }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            thickness = 0.75.dp,
                            color = colors.sheetDivider
                        )
                        ViewerMenuRow(
                            title = "Lens Optics…",
                            subtitle = LensProfile.fromId(currentEntity.lensProfileId).let {
                                if (it == LensProfile.NATIVE_OFF) "Native Off" else it.shortName
                            },
                            onClick = {
                                overflowExpanded = false
                                activeRecipeSheet = QuickRecipeKind.LENS_OPTICS
                            }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            thickness = 0.75.dp,
                            color = colors.sheetDivider
                        )
                        ViewerMenuRow(
                            title = "Details & EXIF",
                            subtitle = null,
                            onClick = {
                                overflowExpanded = false
                                showDetailsSheet = true
                            }
                        )
                    }
                }
            }
        }

        // Floating Bottom Area: Centered Full-Bleed Filmstrip Scrubber + Floating 4-Icon Action Pill
        AnimatedVisibility(
            visible = chromeVisible && dragDismissY < 40f,
            enter = fadeIn(motion.mediumTween()),
            exit = fadeOut(motion.exitTween()),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp)
        ) {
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
                    onSelectIndex = { targetIdx ->
                        if (targetIdx in negatives.indices && targetIdx != safePage) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scope.launch { pagerState.animateScrollToPage(targetIdx) }
                        }
                    }
                )

                ViewerActionPill(
                    isFavorite = currentEntity.isPinned,
                    isBusy = isBusy,
                    onToggleFavorite = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleFavorite(currentEntity)
                    },
                    onEditClick = { onEditInDarkroom(currentEntity) },
                    onSaveClick = { showExportSheet = true },
                    onDeleteClick = { onRequestDelete(currentEntity) }
                )
            }
        }
    }

    // Quick Recipe Switching Sheet (Film Stock / Lens Optics)
    activeRecipeSheet?.let { kind ->
        QuickRecipeSheet(
            kind = kind,
            currentStock = FilmStock.fromId(currentEntity.stockId),
            currentLensId = currentEntity.lensProfileId,
            onSelectStock = { stock ->
                activeRecipeSheet = null
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (previewMode == ViewerPreviewMode.RAW) previewMode = ViewerPreviewMode.POS
                onChangeStock(currentEntity, stock)
            },
            onSelectLensId = { lensPrefId ->
                activeRecipeSheet = null
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (previewMode == ViewerPreviewMode.RAW) previewMode = ViewerPreviewMode.POS
                onChangeLens(currentEntity, lensPrefId)
            },
            onDismiss = { activeRecipeSheet = null }
        )
    }

    if (showExportSheet) {
        ExportSheet(
            stockName = FilmStock.fromId(currentEntity.stockId).displayName,
            isBusy = isBusy,
            onQuickSaveHybrid = {
                showExportSheet = false
                onQuickSaveHybrid(currentEntity)
            },
            onDevelopMonteCarlo = {
                showExportSheet = false
                onDevelopMonteCarlo(currentEntity)
            },
            onDismiss = { showExportSheet = false }
        )
    }

    if (showDetailsSheet) {
        PhotoDetailsSheet(
            entity = currentEntity,
            deviceLenses = deviceLenses,
            onDismiss = { showDetailsSheet = false }
        )
    }
}

@Composable
private fun ViewerMenuRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            style = typography.listValue,
            color = colors.textPrimary
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = typography.caption,
                color = colors.textSecondary
            )
        }
    }
}

private data class ViewerImageState(
    val bitmap: Bitmap? = null,
    val isLoadingLive: Boolean = false
)

@Composable
private fun ViewerPhotoPage(
    entity: NegativeEntity,
    isCurrentPage: Boolean,
    previewMode: ViewerPreviewMode,
    pipelineManager: AgxPipelineManager,
    zoomScale: Float,
    panOffset: Offset,
    dragDismissY: Float,
    onZoomAndPanChange: (Float, Offset) -> Unit,
    onDragDismissYChange: (Float) -> Unit,
    onSingleTap: () -> Unit,
    onSwipeUpDetails: () -> Unit,
    onSwipeDownDismiss: () -> Unit,
    onError: (String) -> Unit
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val density = LocalDensity.current
    val swipeUpThresholdPx = with(density) { 82.dp.toPx() }
    val swipeDownThresholdPx = with(density) { 108.dp.toPx() }

    val latestZoom by rememberUpdatedState(zoomScale)
    val latestPan by rememberUpdatedState(panOffset)

    // Instant cached thumbnail fallback for POS/NEG while high-res Vulkan preview renders
    val thumbFallback = rememberCachedThumb(
        entity = entity,
        mode = if (previewMode == ViewerPreviewMode.NEG) LightboxViewMode.NEGATIVE else LightboxViewMode.POSITIVE,
        maxEdgePx = 1024
    )

    val cacheKey = remember(entity, previewMode) { ViewerPreviewCache.cacheKey(entity, previewMode) }
    val imageState by produceState(
        initialValue = ViewerImageState(
            bitmap = ViewerPreviewCache.get(cacheKey)
                ?: if (previewMode == ViewerPreviewMode.RAW) null else thumbFallback,
            isLoadingLive = ViewerPreviewCache.get(cacheKey) == null && isCurrentPage
        ),
        key1 = cacheKey,
        key2 = isCurrentPage
    ) {
        val cached = ViewerPreviewCache.get(cacheKey)
        if (cached != null) {
            value = ViewerImageState(bitmap = cached, isLoadingLive = false)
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
                entity = entity,
                mode = previewMode,
                pipelineManager = pipelineManager,
                onError = onError
            )
        }
        if (rendered != null) {
            ViewerPreviewCache.put(cacheKey, rendered)
            value = ViewerImageState(bitmap = rendered, isLoadingLive = false)
        } else {
            value = ViewerImageState(
                bitmap = if (previewMode == ViewerPreviewMode.RAW) thumbFallback else thumbFallback,
                isLoadingLive = false
            )
        }
    }

    val animatedScale by animateFloatAsState(
        targetValue = zoomScale * (1f - (dragDismissY / 1400f).coerceIn(0f, 0.16f)),
        animationSpec = motion.springSnappy(),
        label = "viewerPhotoScale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(entity.id) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = {
                        if (latestZoom > 1.05f) {
                            onZoomAndPanChange(1f, Offset.Zero)
                        } else {
                            onZoomAndPanChange(2.5f, Offset.Zero)
                        }
                    }
                )
            }
            .pointerInput(entity.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var verticalDragAcc = 0f
                    var horizontalDragAcc = 0f
                    var verticalLocked = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            if (verticalLocked) {
                                when {
                                    verticalDragAcc < -swipeUpThresholdPx -> {
                                        onDragDismissYChange(0f)
                                        onSwipeUpDetails()
                                    }
                                    verticalDragAcc > swipeDownThresholdPx -> {
                                        onSwipeDownDismiss()
                                    }
                                    else -> {
                                        onDragDismissYChange(0f)
                                    }
                                }
                            }
                            break
                        }

                        if (pressed.size >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextZoom = (latestZoom * zoomChange).coerceIn(1f, 5f)
                            val nextPan = if (nextZoom > 1.02f) {
                                val maxX = (size.width * (nextZoom - 1f)) * 0.5f
                                val maxY = (size.height * (nextZoom - 1f)) * 0.5f
                                Offset(
                                    x = (latestPan.x + panChange.x).coerceIn(-maxX, maxX),
                                    y = (latestPan.y + panChange.y).coerceIn(-maxY, maxY)
                                )
                            } else {
                                Offset.Zero
                            }
                            onZoomAndPanChange(nextZoom, nextPan)
                            onDragDismissYChange(0f)
                            event.changes.forEach { it.consume() }
                        } else if (latestZoom > 1.02f) {
                            val panChange = event.calculatePan()
                            if (panChange != Offset.Zero) {
                                val maxX = (size.width * (latestZoom - 1f)) * 0.5f
                                val maxY = (size.height * (latestZoom - 1f)) * 0.5f
                                val nextPan = Offset(
                                    x = (latestPan.x + panChange.x).coerceIn(-maxX, maxX),
                                    y = (latestPan.y + panChange.y).coerceIn(-maxY, maxY)
                                )
                                onZoomAndPanChange(latestZoom, nextPan)
                                event.changes.forEach { it.consume() }
                            }
                        } else {
                            val panChange = event.calculatePan()
                            horizontalDragAcc += panChange.x
                            verticalDragAcc += panChange.y
                            if (!verticalLocked && abs(verticalDragAcc) > 22f && abs(verticalDragAcc) > abs(horizontalDragAcc) * 1.35f) {
                                verticalLocked = true
                            }
                            if (verticalLocked) {
                                event.changes.forEach { it.consume() }
                                onDragDismissYChange(verticalDragAcc.coerceAtLeast(0f))
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val displayBmp = imageState.bitmap ?: if (previewMode == ViewerPreviewMode.RAW) null else thumbFallback

        Crossfade(
            targetState = displayBmp,
            animationSpec = motion.mediumTween(),
            label = "viewerImageCrossfade"
        ) { bmp ->
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = FilmStock.fromId(entity.stockId).displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = animatedScale
                            scaleY = animatedScale
                            translationX = panOffset.x
                            translationY = panOffset.y + dragDismissY
                        }
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (imageState.isLoadingLive) {
                        CircularProgressIndicator(
                            color = colors.accentPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(28.dp)
                        )
                    } else {
                        Text(
                            text = "Preview unavailable",
                            style = StrataTheme.typography.caption,
                            color = colors.textSecondary
                        )
                    }
                }
            }
        }

        if (imageState.isLoadingLive && displayBmp != null) {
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

/**
 * Safely renders RAW (unprocessed Pass 1), POS (developed recipe), or NEG (inverted density)
 * using Vulkan with full OOM / corrupt-DNG non-fatal safeguards.
 */
private fun renderViewerBitmapSafely(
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
        val meta = if (pipelineManager.loadedDngPath == entity.dngPath && pipelineManager.activeMetadata != null) {
            pipelineManager.activeMetadata!!
        } else {
            pipelineManager.loadDng(entity.dngPath)
        }
        if (!meta.ok) {
            onError(meta.error.ifBlank { "Unable to decode RAW negative" })
            return null
        }

        when (mode) {
            ViewerPreviewMode.RAW -> {
                pipelineManager.renderNeutralPreviewBitmap(
                    cropFactor = entity.cropFactor,
                    aspectRatioMode = entity.aspectRatioMode,
                    exifOrientation = meta.orientation,
                    priority = GpuPriority.FOREGROUND_DARKROOM
                )
            }

            ViewerPreviewMode.POS,
            ViewerPreviewMode.NEG -> {
                val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = entity.dngPath,
                    fallbackCapturedAtMs = entity.capturedAtMs,
                    nativeDateTimeOriginal = meta.dateTimeOriginal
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
                    exifOrientation = meta.orientation
                )
                val res = pipelineManager.render(req, priority = GpuPriority.FOREGROUND_DARKROOM)
                if (!res.ok || res.cancelled || res.rgba8 == null || res.width <= 0 || res.height <= 0) {
                    if (!res.cancelled && res.error.isNotBlank()) {
                        onError(res.error)
                    }
                    return null
                }
                AgxPipelineManager.rgba8ToDisplayP3Bitmap(res.rgba8, res.width, res.height, meta.orientation)
            }
        }
    } catch (t: Throwable) {
        onError(StrataCrashReporter.formatNonFatalMessage("Preview failed", t))
        null
    }
}
