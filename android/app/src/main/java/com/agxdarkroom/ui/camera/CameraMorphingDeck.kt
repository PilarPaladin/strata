package com.agxdarkroom.ui.camera

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.LiveFilmStripAtlas
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.QuartzDateStampUi
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataPillTextButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.components.StrataTactileRuler
import com.agxdarkroom.ui.components.originPillTransition
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.unifiedPillTransition
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Unified 96dp Bottom Deck directly above the shutter row (completely off the preview!).
 * Uses ONE consistent One UI 9 animation grammar (`motion.unifiedPillTransition()` + critically
 * damped zero-overshoot `motion.springMorph()` container expansions):
 * 1. DEFAULT / QUICK_CONTROLS:
 *    - Spacious 50dp focal capsule (expands smoothly to 52dp precision zoom slider when sliding across!)
 *    - Right-anchored 46dp 4-dot button physically unrolling leftward into the 52dp expanded pill
 *      (Settings, Date, Timer, EV, ISO, Shutter, Focus, Reset, ×), with in-pill sub-editors at exact 52dp height.
 * 2. LENS:
 *    - 52dp lens selector pill + subtle 1-line description & tappable f-stop (replaces pill in-place with f-stop ruler).
 * 3. FILM_STRIP:
 *    - Active stock name + hold-to-compare "View original" pill cleanly inside the bottom deck above the 56x56dp thumbnails.
 */
@Composable
fun CameraMorphingDeck(
    deckMode: CameraDeckMode,
    expandedTool: ExpandedPillTool,
    onSelectExpandedTool: (ExpandedPillTool) -> Unit,
    zoomSliderActive: Boolean,
    onZoomSliderActiveChange: (Boolean) -> Unit,
    selectedLens: VerifiedRawLens?,
    ultrawideLens: VerifiedRawLens?,
    mainRearLens: VerifiedRawLens?,
    baseEquiv35mm: Float,
    cropFactor: Float,
    onSelectUltrawide: (VerifiedRawLens) -> Unit,
    onSelectFocalCrop: (VerifiedRawLens?, Float) -> Unit,
    onContinuousFocalMmChange: (Float) -> Unit,
    onOpenCreativeMenu: () -> Unit,
    onOpenFilmStrip: () -> Unit,
    onOpenLensDeck: () -> Unit,
    onOpenQuickControls: () -> Unit,
    onCloseDeck: () -> Unit,
    gridOverlayOn: Boolean,
    onToggleGridOverlay: () -> Unit,
    dateStampOn: Boolean,
    dateStampFormatId: Int,
    onToggleDateStamp: () -> Unit,
    onSelectDateFormat: (Int) -> Unit,
    timerSeconds: Int,
    onSelectTimerSeconds: (Int) -> Unit,
    manual3A: Manual3AConfig,
    onManual3AChange: (Manual3AConfig) -> Unit,
    shutterExp: Float,
    onShutterExpChange: (Float) -> Unit,
    onResetExposureControls: () -> Unit,
    activeLensPrefId: Int,
    resolvedLens: LensProfile,
    activeOpticalStopF: Float,
    onSelectLensPrefId: (Int) -> Unit,
    onSelectLensProfile: (LensProfile) -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    activeStock: FilmStock,
    stockThumbnails: Map<FilmStock, Bitmap>,
    liveFilmStripAtlas: LiveFilmStripAtlas?,
    isViewingOriginal: Boolean,
    onViewingOriginalChanged: (Boolean) -> Unit,
    onSelectStock: (FilmStock) -> Unit,
    iconRotation: Float,
    modifier: Modifier = Modifier
) {
    val motion = StrataTheme.motion

    // Group DEFAULT + CREATIVE_MENU + QUICK_CONTROLS into a single persistent container so BOTH
    // the left Film/Optics button and the right 4-dot button physically expand out of their origins!
    val deckSlotKey = when (deckMode) {
        CameraDeckMode.DEFAULT,
        CameraDeckMode.CREATIVE_MENU,
        CameraDeckMode.QUICK_CONTROLS -> 0
        CameraDeckMode.LENS -> 1
        CameraDeckMode.FILM_STRIP -> 2
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(96.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedContent(
            targetState = deckSlotKey,
            transitionSpec = { motion.originPillTransition(pivotFractionX = 0.5f) },
            label = "bottomDeckUnifiedSlot"
        ) { slot ->
            when (slot) {
                0 -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ExpandingControlsAndFocalRow(
                        creativeMenuOpen = deckMode == CameraDeckMode.CREATIVE_MENU,
                        quickControlsOpen = deckMode == CameraDeckMode.QUICK_CONTROLS,
                        expandedTool = expandedTool,
                        onSelectExpandedTool = onSelectExpandedTool,
                        zoomSliderActive = zoomSliderActive,
                        onZoomSliderActiveChange = onZoomSliderActiveChange,
                        selectedLens = selectedLens,
                        ultrawideLens = ultrawideLens,
                        mainRearLens = mainRearLens,
                        baseEquiv35mm = baseEquiv35mm,
                        cropFactor = cropFactor,
                        onSelectUltrawide = onSelectUltrawide,
                        onSelectFocalCrop = onSelectFocalCrop,
                        onContinuousFocalMmChange = onContinuousFocalMmChange,
                        vintageLensActive = resolvedLens != LensProfile.NATIVE_OFF,
                        onOpenCreativeMenu = onOpenCreativeMenu,
                        onOpenFilmStrip = onOpenFilmStrip,
                        onOpenLensDeck = onOpenLensDeck,
                        onOpenQuickControls = onOpenQuickControls,
                        onCloseDeck = onCloseDeck,
                        gridOverlayOn = gridOverlayOn,
                        onToggleGridOverlay = onToggleGridOverlay,
                        dateStampOn = dateStampOn,
                        dateStampFormatId = dateStampFormatId,
                        onToggleDateStamp = onToggleDateStamp,
                        onSelectDateFormat = onSelectDateFormat,
                        timerSeconds = timerSeconds,
                        onSelectTimerSeconds = onSelectTimerSeconds,
                        manual3A = manual3A,
                        onManual3AChange = onManual3AChange,
                        shutterExp = shutterExp,
                        onShutterExpChange = onShutterExpChange,
                        onResetExposureControls = onResetExposureControls,
                        iconRotation = iconRotation
                    )
                }

                1 -> BottomLensDeck(
                    activeLensPrefId = activeLensPrefId,
                    resolvedLens = resolvedLens,
                    activeOpticalStopF = activeOpticalStopF,
                    onSelectLensPrefId = onSelectLensPrefId,
                    onSelectLensProfile = onSelectLensProfile,
                    onOpticalStopChange = onOpticalStopChange,
                    onClose = onCloseDeck,
                    iconRotation = iconRotation
                )

                else -> BottomFilmStripDeck(
                    activeStock = activeStock,
                    stockThumbnails = stockThumbnails,
                    liveFilmStripAtlas = liveFilmStripAtlas,
                    isViewingOriginal = isViewingOriginal,
                    onViewingOriginalChanged = onViewingOriginalChanged,
                    onSelectStock = onSelectStock,
                    onClose = onCloseDeck,
                    iconRotation = iconRotation
                )
            }
        }
    }
}

private data class FocalEntry(
    val key: String,
    val numberLabel: String,
    val active: Boolean,
    val onClick: () -> Unit
)

@Composable
private fun ExpandingControlsAndFocalRow(
    creativeMenuOpen: Boolean,
    quickControlsOpen: Boolean,
    expandedTool: ExpandedPillTool,
    onSelectExpandedTool: (ExpandedPillTool) -> Unit,
    zoomSliderActive: Boolean,
    onZoomSliderActiveChange: (Boolean) -> Unit,
    selectedLens: VerifiedRawLens?,
    ultrawideLens: VerifiedRawLens?,
    mainRearLens: VerifiedRawLens?,
    baseEquiv35mm: Float,
    cropFactor: Float,
    onSelectUltrawide: (VerifiedRawLens) -> Unit,
    onSelectFocalCrop: (VerifiedRawLens?, Float) -> Unit,
    onContinuousFocalMmChange: (Float) -> Unit,
    vintageLensActive: Boolean,
    onOpenCreativeMenu: () -> Unit,
    onOpenFilmStrip: () -> Unit,
    onOpenLensDeck: () -> Unit,
    onOpenQuickControls: () -> Unit,
    onCloseDeck: () -> Unit,
    gridOverlayOn: Boolean,
    onToggleGridOverlay: () -> Unit,
    dateStampOn: Boolean,
    dateStampFormatId: Int,
    onToggleDateStamp: () -> Unit,
    onSelectDateFormat: (Int) -> Unit,
    timerSeconds: Int,
    onSelectTimerSeconds: (Int) -> Unit,
    manual3A: Manual3AConfig,
    onManual3AChange: (Manual3AConfig) -> Unit,
    shutterExp: Float,
    onShutterExpChange: (Float) -> Unit,
    onResetExposureControls: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var zoomInteractionTick by remember { mutableIntStateOf(0) }
    var isActivelyDraggingZoom by remember { mutableStateOf(false) }
    LaunchedEffect(zoomSliderActive, zoomInteractionTick, isActivelyDraggingZoom) {
        if (zoomSliderActive && !isActivelyDraggingZoom) {
            delay(1800)
            onZoomSliderActiveChange(false)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        val fullRowWidth = maxWidth
        val sideBtnDiameter = 42.dp

        // --- LAYER A: Spacious 50dp Focal Capsule <-> 52dp Precision Zoom Slider ---
        val focalVisible = !quickControlsOpen && !creativeMenuOpen && selectedLens?.facing != LensFacing.FRONT
        val focalAlpha by animateFloatAsState(
            targetValue = if (focalVisible) 1f else 0f,
            animationSpec = if (focalVisible) motion.mediumTween() else motion.exitTween(),
            label = "focalPillAlpha"
        )
        val focalScale by animateFloatAsState(
            targetValue = if (focalVisible) 1f else 0.90f,
            animationSpec = motion.springMorph(),
            label = "focalPillScale"
        )

        if (selectedLens?.facing != LensFacing.FRONT && focalAlpha > 0.01f) {
            val mainBaseEquiv = mainRearLens?.focalLength35mmEquiv ?: baseEquiv35mm
            val uwEquiv = ultrawideLens?.focalLength35mmEquiv?.takeIf { it > 0f }
            val minFocalMm = uwEquiv ?: mainBaseEquiv
            val maxFocalMm = (mainBaseEquiv * 3.0f).coerceAtLeast(50f)
            val currentFocalMm = if (ultrawideLens != null && selectedLens?.stableKey == ultrawideLens.stableKey) {
                uwEquiv ?: 14f
            } else {
                (mainBaseEquiv * cropFactor).coerceIn(mainBaseEquiv, maxFocalMm)
            }

            val latestCurrentFocalMm by rememberUpdatedState(currentFocalMm)
            val latestMinMm by rememberUpdatedState(minFocalMm)
            val latestMaxMm by rememberUpdatedState(maxFocalMm)
            val latestOnZoomChange by rememberUpdatedState(onContinuousFocalMmChange)
            val latestZoomSliderActive by rememberUpdatedState(zoomSliderActive)
            val pxPerMm = with(density) { 8.5.dp.toPx() }

            val pillHeight by animateDpAsState(
                targetValue = if (zoomSliderActive) 52.dp else 48.dp,
                animationSpec = motion.springMorph(),
                label = "focalPillHeight"
            )

            Box(
                modifier = Modifier
                    .graphicsLayer {
                        alpha = focalAlpha
                        scaleX = focalScale
                        scaleY = focalScale
                    }
                    .then(
                        if (zoomSliderActive) {
                            Modifier.width(fullRowWidth)
                        } else {
                            Modifier
                        }
                    )
                    .height(pillHeight.coerceAtLeast(44.dp))
                    .animateContentSize(animationSpec = motion.springMorph())
                    .clip(shapes.capsule)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                    .pointerInput(focalVisible, pxPerMm) {
                        if (!focalVisible) return@pointerInput
                        val slop = viewConfiguration.touchSlop * 0.55f
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val pointerId = down.id
                            var totalDx = 0f
                            var isDragging = false
                            var dragFocalMm = latestCurrentFocalMm
                            var lastHapticMm = dragFocalMm.roundToInt()

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    if (isDragging) {
                                        isActivelyDraggingZoom = false
                                        zoomInteractionTick++
                                    }
                                    break
                                }
                                val delta = change.positionChange()
                                if (!isDragging) {
                                    totalDx += delta.x
                                    if (abs(totalDx) >= slop) {
                                        isDragging = true
                                        isActivelyDraggingZoom = true
                                        if (!latestZoomSliderActive) {
                                            onZoomSliderActiveChange(true)
                                        }
                                        dragFocalMm = latestCurrentFocalMm
                                        lastHapticMm = dragFocalMm.roundToInt()
                                        val mmDelta = -(totalDx / pxPerMm)
                                        dragFocalMm = (dragFocalMm + mmDelta).coerceIn(latestMinMm, latestMaxMm)
                                        latestOnZoomChange(dragFocalMm)
                                        change.consume()
                                    }
                                } else if (abs(delta.x) > 0.01f) {
                                    change.consume()
                                    val mmDelta = -(delta.x / pxPerMm)
                                    dragFocalMm = (dragFocalMm + mmDelta).coerceIn(latestMinMm, latestMaxMm)
                                    val rounded = dragFocalMm.roundToInt()
                                    if (rounded != lastHapticMm && (rounded % 2 == 0 || rounded in setOf(14, 23, 28, 35, 50))) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        lastHapticMm = rounded
                                    }
                                    latestOnZoomChange(dragFocalMm)
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (zoomSliderActive) {
                    PrecisionZoomSliderContent(
                        currentFocalMm = currentFocalMm,
                        minFocalMm = minFocalMm,
                        maxFocalMm = maxFocalMm,
                        majorStopsMm = buildList {
                            if (uwEquiv != null) add(uwEquiv.roundToInt())
                            add(mainBaseEquiv.roundToInt())
                            add(28)
                            add(35)
                            add(50)
                        },
                        iconRotation = iconRotation
                    )
                } else {
                    CompactFocalPresetsContent(
                        selectedLens = selectedLens,
                        ultrawideLens = ultrawideLens,
                        mainRearLens = mainRearLens,
                        mainBaseEquiv = mainBaseEquiv,
                        cropFactor = cropFactor,
                        onSelectUltrawide = onSelectUltrawide,
                        onSelectFocalCrop = onSelectFocalCrop,
                        iconRotation = iconRotation
                    )
                }
            }
        }

        // --- LAYER B (LEFT): ORIGIN-ANCHORED FILM / OPTICS CAPSULE ---
        // Expands rightward out of the left 42dp button while smoothly sliding into dead-center!
        val leftButtonHidden = (zoomSliderActive || quickControlsOpen) && !creativeMenuOpen
        val leftButtonAlpha by animateFloatAsState(
            targetValue = if (leftButtonHidden) 0f else 1f,
            animationSpec = if (leftButtonHidden) motion.exitTween() else motion.fastTween(),
            label = "leftCreativeAlpha"
        )
        val leftButtonScale by animateFloatAsState(
            targetValue = if (leftButtonHidden) 0.78f else 1f,
            animationSpec = motion.springSnappy(),
            label = "leftCreativeScale"
        )

        val creativeTargetWidth = 176.dp.coerceAtMost(fullRowWidth)
        val creativeCenteredX = ((fullRowWidth - creativeTargetWidth) * 0.5f).coerceAtLeast(0.dp)
        val creativeWidth by animateDpAsState(
            targetValue = if (creativeMenuOpen) creativeTargetWidth else sideBtnDiameter,
            animationSpec = motion.springMorph(),
            label = "creativeExpandWidth"
        )
        val creativeHeight by animateDpAsState(
            targetValue = if (creativeMenuOpen) 52.dp else sideBtnDiameter,
            animationSpec = motion.springMorph(),
            label = "creativeExpandHeight"
        )
        val creativeOffsetX by animateDpAsState(
            targetValue = if (creativeMenuOpen) creativeCenteredX else 0.dp,
            animationSpec = motion.springMorph(),
            label = "creativeSlideCenterX"
        )
        val creativeInteriorAlpha by animateFloatAsState(
            targetValue = if (creativeMenuOpen) 1f else 0f,
            animationSpec = if (creativeMenuOpen) motion.mediumTween() else motion.exitTween(),
            label = "creativeInteriorAlpha"
        )

        if (leftButtonAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = creativeOffsetX.coerceAtLeast(0.dp))
                    .graphicsLayer {
                        alpha = leftButtonAlpha
                        scaleX = leftButtonScale
                        scaleY = leftButtonScale
                    }
                    .width(creativeWidth.coerceAtLeast(sideBtnDiameter))
                    .height(creativeHeight.coerceAtLeast(sideBtnDiameter))
                    .clip(shapes.capsule)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule),
                contentAlignment = Alignment.Center
            ) {
                if (creativeMenuOpen || creativeInteriorAlpha > 0.05f) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp)
                            .graphicsLayer { alpha = creativeInteriorAlpha },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StrataPillCircleButton(
                            iconRes = R.drawable.ic_strata_film_circles,
                            contentDescription = "Film Stock",
                            onClick = onOpenFilmStrip,
                            size = 42.dp,
                            iconSize = 22.dp,
                            tint = colors.accentPrimary,
                            rotationDegrees = iconRotation
                        )

                        StrataPillCircleButton(
                            iconRes = if (vintageLensActive) R.drawable.ic_strata_lens else R.drawable.ic_strata_lens_off,
                            contentDescription = "Lens Optics",
                            onClick = onOpenLensDeck,
                            size = 42.dp,
                            iconSize = 22.dp,
                            tint = if (vintageLensActive) colors.accentPrimary else colors.textPrimary,
                            rotationDegrees = iconRotation
                        )

                        StrataPillCircleButton(
                            iconRes = R.drawable.ic_strata_close,
                            contentDescription = "Close Film & Optics",
                            onClick = onCloseDeck,
                            size = 38.dp,
                            iconSize = 16.dp,
                            backgroundColor = colors.surfaceActive,
                            rotationDegrees = iconRotation
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .strataPressable(pressedScale = 0.88f, onClick = onOpenCreativeMenu),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_strata_film_circles),
                            contentDescription = "Film Stock & Lens Optics",
                            tint = colors.accentPrimary,
                            modifier = Modifier
                                .size(21.dp)
                                .rotate(iconRotation)
                        )
                    }
                }
            }
        }

        // --- LAYER C (RIGHT): ORIGIN-ANCHORED QUICK CONTROLS CAPSULE ---
        // Expands leftward out of the right 42dp 4-dot button into the centered full-width 52dp pill!
        val rightButtonHidden = (zoomSliderActive || creativeMenuOpen) && !quickControlsOpen
        val rightButtonAlpha by animateFloatAsState(
            targetValue = if (rightButtonHidden) 0f else 1f,
            animationSpec = if (rightButtonHidden) motion.exitTween() else motion.fastTween(),
            label = "fourDotHideAlpha"
        )
        val rightButtonScale by animateFloatAsState(
            targetValue = if (rightButtonHidden) 0.78f else 1f,
            animationSpec = motion.springSnappy(),
            label = "fourDotHideScale"
        )

        val capsuleWidth by animateDpAsState(
            targetValue = if (quickControlsOpen) fullRowWidth else sideBtnDiameter,
            animationSpec = motion.springMorph(),
            label = "quickControlsExpandWidth"
        )
        val capsuleHeight by animateDpAsState(
            targetValue = if (quickControlsOpen) 52.dp else sideBtnDiameter,
            animationSpec = motion.springMorph(),
            label = "quickControlsExpandHeight"
        )
        val interiorAlpha by animateFloatAsState(
            targetValue = if (quickControlsOpen) 1f else 0f,
            animationSpec = if (quickControlsOpen) motion.mediumTween() else motion.exitTween(),
            label = "quickControlsInteriorAlpha"
        )
        val toggleButtonRotation by animateFloatAsState(
            targetValue = if (quickControlsOpen) 90f else 0f,
            animationSpec = motion.springMorph(),
            label = "fourDotToCloseRotation"
        )

        if (rightButtonAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .graphicsLayer {
                        alpha = rightButtonAlpha
                        scaleX = rightButtonScale
                        scaleY = rightButtonScale
                    }
                    .width(capsuleWidth.coerceAtLeast(sideBtnDiameter))
                    .height(capsuleHeight.coerceAtLeast(sideBtnDiameter))
                    .clip(shapes.capsule)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule),
                contentAlignment = Alignment.CenterEnd
            ) {
                if (quickControlsOpen || interiorAlpha > 0.02f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 8.dp, end = 48.dp)
                            .graphicsLayer { alpha = interiorAlpha },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        ExpandedCapsuleInterior(
                            expandedTool = expandedTool,
                            onSelectExpandedTool = onSelectExpandedTool,
                            gridOverlayOn = gridOverlayOn,
                            onToggleGridOverlay = onToggleGridOverlay,
                            dateStampOn = dateStampOn,
                            dateStampFormatId = dateStampFormatId,
                            onToggleDateStamp = onToggleDateStamp,
                            onSelectDateFormat = onSelectDateFormat,
                            timerSeconds = timerSeconds,
                            onSelectTimerSeconds = onSelectTimerSeconds,
                            selectedLens = selectedLens,
                            manual3A = manual3A,
                            onManual3AChange = onManual3AChange,
                            shutterExp = shutterExp,
                            onShutterExpChange = onShutterExpChange,
                            onResetExposureControls = onResetExposureControls,
                            iconRotation = iconRotation
                        )
                    }
                }

                // Right-end morphing 4-dot <-> × Close button (all Dp coerced >= 0.dp for crash safety!)
                val endBtnSize by animateDpAsState(
                    targetValue = if (quickControlsOpen) 38.dp else sideBtnDiameter,
                    animationSpec = motion.springMorph(),
                    label = "endBtnSize"
                )
                val endBtnEndPad by animateDpAsState(
                    targetValue = if (quickControlsOpen) 7.dp else 0.dp,
                    animationSpec = motion.springMorph(),
                    label = "endBtnPad"
                )
                val endBtnBg by animateColorAsState(
                    targetValue = if (quickControlsOpen) colors.surfaceActive else colors.canvas.copy(alpha = 0f),
                    animationSpec = motion.fastTween(),
                    label = "endBtnBg"
                )

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = endBtnEndPad.coerceAtLeast(0.dp))
                        .size(endBtnSize.coerceAtLeast(32.dp))
                        .clip(CircleShape)
                        .background(endBtnBg)
                        .strataPressable(pressedScale = 0.88f) {
                            if (quickControlsOpen) onCloseDeck() else onOpenQuickControls()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = quickControlsOpen,
                        transitionSpec = { motion.unifiedPillTransition() },
                        label = "fourDotCloseMorph"
                    ) { isOpen ->
                        Icon(
                            painter = painterResource(
                                if (isOpen) R.drawable.ic_strata_close else R.drawable.ic_strata_four_dots
                            ),
                            contentDescription = if (isOpen) "Close Controls" else "Expand Controls",
                            tint = colors.textPrimary,
                            modifier = Modifier
                                .size(if (isOpen) 16.dp else 20.dp)
                                .rotate(iconRotation + toggleButtonRotation)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactFocalPresetsContent(
    selectedLens: VerifiedRawLens?,
    ultrawideLens: VerifiedRawLens?,
    mainRearLens: VerifiedRawLens?,
    mainBaseEquiv: Float,
    cropFactor: Float,
    onSelectUltrawide: (VerifiedRawLens) -> Unit,
    onSelectFocalCrop: (VerifiedRawLens?, Float) -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val density = LocalDensity.current

    val isMainActive = selectedLens?.facing != LensFacing.FRONT && selectedLens?.label == "1x"
    val matchedPreset = if (isMainActive) {
        FocalLengthPreset.entries.firstOrNull { preset ->
            abs(cropFactor - preset.cropFactorFor(mainBaseEquiv)) < 0.08f
        }
    } else {
        null
    }

    val entries = buildList {
        if (ultrawideLens != null) {
            val isUwSelected = selectedLens?.stableKey == ultrawideLens.stableKey
            val uwMm = ultrawideLens.focalLength35mmEquiv.roundToInt().takeIf { it > 0 } ?: 14
            add(
                FocalEntry(
                    key = "uw",
                    numberLabel = "$uwMm",
                    active = isUwSelected,
                    onClick = { onSelectUltrawide(ultrawideLens) }
                )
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
            add(
                FocalEntry(
                    key = preset.name,
                    numberLabel = "$mmInt",
                    active = isSelected,
                    onClick = { onSelectFocalCrop(mainRearLens, targetCrop) }
                )
            )
        }
        if (isMainActive && matchedPreset == null) {
            val customMm = (mainBaseEquiv * cropFactor).roundToInt()
            add(
                FocalEntry(
                    key = "custom",
                    numberLabel = "$customMm",
                    active = true,
                    onClick = {}
                )
            )
        }
    }

    val itemBounds = remember { mutableStateMapOf<String, Pair<Float, Float>>() }
    val activeEntry = entries.firstOrNull { it.active }
    val targetBounds = activeEntry?.let { itemBounds[it.key] }

    val indicatorX by animateFloatAsState(
        targetValue = targetBounds?.first ?: 0f,
        animationSpec = motion.springSnappy(),
        label = "focalIndicatorX"
    )
    val indicatorW by animateFloatAsState(
        targetValue = targetBounds?.second ?: 0f,
        animationSpec = motion.springSnappy(),
        label = "focalIndicatorW"
    )

    Box(
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (indicatorW > 1f && activeEntry != null) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(indicatorX.roundToInt(), 0) }
                    .width(with(density) { indicatorW.toDp() })
                    .height(42.dp)
                    .clip(shapes.capsule)
                    .background(colors.surfaceActive)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            entries.forEach { entry ->
                val fallbackBg = if (entry.active && indicatorW <= 1f) {
                    colors.surfaceActive
                } else {
                    colors.canvas.copy(alpha = 0f)
                }
                val fg by animateColorAsState(
                    targetValue = if (entry.active) colors.textPrimary else colors.textSecondary,
                    animationSpec = motion.fastTween(),
                    label = "focalItemFg"
                )
                Box(
                    modifier = Modifier
                        .height(42.dp)
                        .widthIn(min = if (entry.active) 46.dp else 36.dp)
                        .clip(shapes.capsule)
                        .background(fallbackBg)
                        .onGloballyPositioned { coords ->
                            itemBounds[entry.key] = coords.positionInParent().x to coords.size.width.toFloat()
                        }
                        .strataPressable(pressedScale = 0.92f, onClick = entry.onClick)
                        .padding(horizontal = if (entry.active) 10.dp else 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (entry.active) "${entry.numberLabel}mm" else entry.numberLabel,
                        style = (if (entry.active) StrataTheme.typography.capsuleLabelActive else StrataTheme.typography.capsuleLabel)
                            .copy(fontSize = 12.sp),
                        color = fg,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.graphicsLayer { rotationZ = iconRotation }
                    )
                }
            }
        }
    }
}

@Composable
private fun PrecisionZoomSliderContent(
    currentFocalMm: Float,
    minFocalMm: Float,
    maxFocalMm: Float,
    majorStopsMm: List<Int>,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val density = LocalDensity.current
    val pitchPx = with(density) { 8.5.dp.toPx() }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .widthIn(min = 48.dp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${currentFocalMm.roundToInt()}mm",
                style = typography.capsuleLabelActive.copy(fontSize = 12.sp),
                color = colors.accentPrimary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.graphicsLayer { rotationZ = iconRotation }
            )
        }

        Canvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            val centerX = size.width * 0.5f
            val centerY = size.height * 0.5f
            val minorHalfH = 4.5.dp.toPx()
            val majorHalfH = 8.dp.toPx()
            val thumbHalfH = 11.dp.toPx()

            val minTick = floor(minFocalMm).toInt()
            val maxTick = ceil(maxFocalMm).toInt()
            val halfVisible = ceil(centerX / pitchPx).toInt() + 2
            val firstTick = (floor(currentFocalMm).toInt() - halfVisible).coerceAtLeast(minTick)
            val lastTick = (ceil(currentFocalMm).toInt() + halfVisible).coerceAtMost(maxTick)

            for (mm in firstTick..lastTick) {
                val x = centerX + (mm - currentFocalMm) * pitchPx
                if (x < 0f || x > size.width) continue
                val distNorm = (abs(x - centerX) / centerX.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val edgeFade = (1f - distNorm * distNorm * 0.85f).coerceIn(0.12f, 1f)
                val isMajor = mm in majorStopsMm || mm % 10 == 0
                val halfH = if (isMajor) majorHalfH else minorHalfH
                val strokeW = if (isMajor) 1.6.dp.toPx() else 1.15.dp.toPx()
                val tickColor = if (isMajor) {
                    colors.tickMajor.copy(alpha = colors.tickMajor.alpha * edgeFade)
                } else {
                    colors.tickMinor.copy(alpha = colors.tickMinor.alpha * edgeFade)
                }
                drawLine(
                    color = tickColor,
                    start = Offset(x, centerY - halfH),
                    end = Offset(x, centerY + halfH),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
            }

            drawLine(
                color = colors.accentPrimary,
                start = Offset(centerX, centerY - thumbHalfH),
                end = Offset(centerX, centerY + thumbHalfH),
                strokeWidth = 2.4.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun ExpandedCapsuleInterior(
    expandedTool: ExpandedPillTool,
    onSelectExpandedTool: (ExpandedPillTool) -> Unit,
    gridOverlayOn: Boolean,
    onToggleGridOverlay: () -> Unit,
    dateStampOn: Boolean,
    dateStampFormatId: Int,
    onToggleDateStamp: () -> Unit,
    onSelectDateFormat: (Int) -> Unit,
    timerSeconds: Int,
    onSelectTimerSeconds: (Int) -> Unit,
    selectedLens: VerifiedRawLens?,
    manual3A: Manual3AConfig,
    onManual3AChange: (Manual3AConfig) -> Unit,
    shutterExp: Float,
    onShutterExpChange: (Float) -> Unit,
    onResetExposureControls: () -> Unit,
    iconRotation: Float
) {
    val motion = StrataTheme.motion

    AnimatedContent(
        targetState = expandedTool,
        transitionSpec = { motion.unifiedPillTransition() },
        label = "expandedPillInPlaceTool"
    ) { tool ->
        when (tool) {
            ExpandedPillTool.MENU -> ExpandedToolMenuRow(
                gridOverlayOn = gridOverlayOn,
                onToggleGridOverlay = onToggleGridOverlay,
                dateStampOn = dateStampOn,
                timerSeconds = timerSeconds,
                manual3A = manual3A,
                shutterExp = shutterExp,
                onSelectTool = onSelectExpandedTool,
                onResetExposureControls = onResetExposureControls,
                iconRotation = iconRotation
            )

            ExpandedPillTool.DATE -> InPillDateControls(
                dateStampOn = dateStampOn,
                dateStampFormatId = dateStampFormatId,
                onToggleDateStamp = onToggleDateStamp,
                onSelectDateFormat = onSelectDateFormat,
                onBack = { onSelectExpandedTool(ExpandedPillTool.MENU) },
                iconRotation = iconRotation
            )

            ExpandedPillTool.TIMER -> InPillTimerControls(
                timerSeconds = timerSeconds,
                onSelectTimerSeconds = onSelectTimerSeconds,
                onBack = { onSelectExpandedTool(ExpandedPillTool.MENU) },
                iconRotation = iconRotation
            )

            ExpandedPillTool.EV,
            ExpandedPillTool.ISO,
            ExpandedPillTool.SHUTTER,
            ExpandedPillTool.FOCUS -> InPillSliderControls(
                tool = tool,
                selectedLens = selectedLens,
                manual3A = manual3A,
                onManual3AChange = onManual3AChange,
                shutterExp = shutterExp,
                onShutterExpChange = onShutterExpChange,
                onBack = { onSelectExpandedTool(ExpandedPillTool.MENU) },
                iconRotation = iconRotation
            )
        }
    }
}

@Composable
private fun ExpandedToolMenuRow(
    gridOverlayOn: Boolean,
    onToggleGridOverlay: () -> Unit,
    dateStampOn: Boolean,
    timerSeconds: Int,
    manual3A: Manual3AConfig,
    shutterExp: Float,
    onSelectTool: (ExpandedPillTool) -> Unit,
    onResetExposureControls: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val hasExposureOverride = manual3A.evCompSteps != 0 ||
        manual3A.manualExposureEnabled ||
        manual3A.manualFocusEnabled
    val shutterDenom = (1.0 / 2.0.pow(shutterExp.toDouble())).roundToInt().coerceAtLeast(1)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        StrataPillCircleButton(
            iconRes = R.drawable.ic_strata_grid_hash,
            contentDescription = if (gridOverlayOn) "Hide Grid Lines" else "Show Grid Lines",
            onClick = onToggleGridOverlay,
            size = 40.dp,
            iconSize = 20.dp,
            tint = if (gridOverlayOn) colors.accentPrimary else colors.textPrimary,
            rotationDegrees = iconRotation
        )

        StrataPillCircleButton(
            iconRes = R.drawable.ic_strata_calendar,
            contentDescription = "Quartz Date",
            onClick = { onSelectTool(ExpandedPillTool.DATE) },
            size = 40.dp,
            iconSize = 20.dp,
            tint = if (dateStampOn) colors.accentDate else colors.textPrimary,
            rotationDegrees = iconRotation
        )

        if (timerSeconds > 0) {
            StrataPillTextButton(
                label = "${timerSeconds}s",
                active = true,
                rotationDegrees = iconRotation,
                onClick = { onSelectTool(ExpandedPillTool.TIMER) }
            )
        } else {
            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_timer,
                contentDescription = "Timer",
                onClick = { onSelectTool(ExpandedPillTool.TIMER) },
                size = 40.dp,
                iconSize = 20.dp,
                rotationDegrees = iconRotation
            )
        }

        StrataPillTextButton(
            label = if (manual3A.evCompSteps != 0) "%+.1f".format(manual3A.evCompSteps / 10f) else "EV",
            active = manual3A.evCompSteps != 0,
            rotationDegrees = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.EV) }
        )

        StrataPillTextButton(
            label = if (manual3A.manualExposureEnabled) "${manual3A.analogIso}" else "ISO",
            active = manual3A.manualExposureEnabled,
            rotationDegrees = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.ISO) }
        )

        StrataPillTextButton(
            label = if (manual3A.manualExposureEnabled) "1/$shutterDenom" else "S",
            active = manual3A.manualExposureEnabled,
            rotationDegrees = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.SHUTTER) }
        )

        StrataPillTextButton(
            label = if (manual3A.manualFocusEnabled) "MF" else "AF",
            active = manual3A.manualFocusEnabled,
            rotationDegrees = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.FOCUS) }
        )

        StrataPillTextButton(
            label = "Reset",
            active = false,
            enabled = hasExposureOverride,
            muted = !hasExposureOverride,
            rotationDegrees = iconRotation,
            onClick = onResetExposureControls
        )
    }
}

@Composable
private fun InPillDateControls(
    dateStampOn: Boolean,
    dateStampFormatId: Int,
    onToggleDateStamp: () -> Unit,
    onSelectDateFormat: (Int) -> Unit,
    onBack: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    Row(
        modifier = Modifier
            .fillMaxSize()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        StrataPillCircleButton(
            iconRes = R.drawable.ic_agx_back,
            contentDescription = "Back",
            onClick = onBack,
            size = 36.dp,
            iconSize = 16.dp,
            backgroundColor = colors.surfaceActive,
            rotationDegrees = iconRotation
        )

        val toggleBg by animateColorAsState(
            targetValue = if (dateStampOn) colors.accentDate else colors.surfaceActive,
            animationSpec = motion.fastTween(),
            label = "inPillDateBg"
        )
        val toggleFg by animateColorAsState(
            targetValue = if (dateStampOn) colors.onSurfaceChipFilled else colors.textPrimary,
            animationSpec = motion.fastTween(),
            label = "inPillDateFg"
        )
        Box(
            modifier = Modifier
                .height(34.dp)
                .clip(shapes.capsule)
                .background(toggleBg)
                .strataPressable(pressedScale = 0.92f, onClick = onToggleDateStamp)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (dateStampOn) "On" else "Off",
                style = typography.captionTabular.copy(fontSize = 12.sp),
                color = toggleFg,
                maxLines = 1
            )
        }

        QuartzDateStampUi.FORMAT_OPTIONS.forEach { (fmtId, fmtLabel) ->
            val selected = dateStampFormatId == fmtId
            val fmtBg by animateColorAsState(
                targetValue = if (selected) colors.surfaceActive else colors.canvas.copy(alpha = 0f),
                animationSpec = motion.fastTween(),
                label = "inPillDateFmtBg"
            )
            val fmtFg by animateColorAsState(
                targetValue = if (selected) colors.textPrimary else colors.textSecondary,
                animationSpec = motion.fastTween(),
                label = "inPillDateFmtFg"
            )
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(shapes.capsule)
                    .background(fmtBg)
                    .strataPressable(pressedScale = 0.92f) { onSelectDateFormat(fmtId) }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = fmtLabel,
                    style = typography.captionTabular.copy(
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = fmtFg,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun InPillTimerControls(
    timerSeconds: Int,
    onSelectTimerSeconds: (Int) -> Unit,
    onBack: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val options = listOf(0 to "Off", 2 to "2s", 5 to "5s", 10 to "10s")

    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        StrataPillCircleButton(
            iconRes = R.drawable.ic_agx_back,
            contentDescription = "Back",
            onClick = onBack,
            size = 36.dp,
            iconSize = 16.dp,
            backgroundColor = colors.surfaceActive,
            rotationDegrees = iconRotation
        )

        StrataGlidingSegmentedPill(
            options = options,
            selected = timerSeconds,
            onSelect = onSelectTimerSeconds,
            height = 44.dp,
            innerPadding = 3.dp,
            itemHorizontalPadding = 13.dp,
            activeFillColor = colors.surfaceActive,
            activeTextColor = if (timerSeconds > 0) colors.accentPrimary else colors.textPrimary,
            inactiveTextColor = colors.textSecondary,
            rotationDegrees = iconRotation,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun InPillSliderControls(
    tool: ExpandedPillTool,
    selectedLens: VerifiedRawLens?,
    manual3A: Manual3AConfig,
    onManual3AChange: (Manual3AConfig) -> Unit,
    shutterExp: Float,
    onShutterExpChange: (Float) -> Unit,
    onBack: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shutterDenom = (1.0 / 2.0.pow(shutterExp.toDouble())).roundToInt().coerceAtLeast(1)

    val readoutLabel = when (tool) {
        ExpandedPillTool.EV -> "%+.1f".format(manual3A.evCompSteps / 10f)
        ExpandedPillTool.ISO -> if (manual3A.manualExposureEnabled) "${manual3A.analogIso}" else "Auto"
        ExpandedPillTool.SHUTTER -> if (manual3A.manualExposureEnabled) "1/$shutterDenom" else "Auto"
        ExpandedPillTool.FOCUS -> if (manual3A.manualFocusEnabled) "${"%.1f".format(manual3A.focusDistanceDiopters)}D" else "AF"
        else -> ""
    }

    val isModified = when (tool) {
        ExpandedPillTool.EV -> manual3A.evCompSteps != 0
        ExpandedPillTool.ISO, ExpandedPillTool.SHUTTER -> manual3A.manualExposureEnabled
        ExpandedPillTool.FOCUS -> manual3A.manualFocusEnabled
        else -> false
    }

    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StrataPillCircleButton(
            iconRes = R.drawable.ic_agx_back,
            contentDescription = "Back",
            onClick = onBack,
            size = 36.dp,
            iconSize = 16.dp,
            backgroundColor = colors.surfaceActive,
            rotationDegrees = iconRotation
        )

        StrataPillTextButton(
            label = readoutLabel,
            active = isModified,
            rotationDegrees = iconRotation,
            minWidth = 48.dp,
            horizontalPadding = 4.dp,
            onClick = {
                when (tool) {
                    ExpandedPillTool.EV -> onManual3AChange(manual3A.copy(evCompSteps = 0))
                    ExpandedPillTool.ISO, ExpandedPillTool.SHUTTER ->
                        onManual3AChange(manual3A.copy(manualExposureEnabled = false))
                    ExpandedPillTool.FOCUS ->
                        onManual3AChange(manual3A.copy(manualFocusEnabled = false))
                    else -> Unit
                }
            }
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            when (tool) {
                ExpandedPillTool.EV -> StrataTactileRuler(
                    value = manual3A.evCompSteps / 10.0f,
                    valueRange = -2.0f..2.0f,
                    step = 0.1f,
                    defaultValue = 0.0f,
                    onValueChange = { ev ->
                        onManual3AChange(
                            manual3A.copy(
                                manualExposureEnabled = false,
                                evCompSteps = (ev * 10f).roundToInt().coerceIn(-20, 20)
                            )
                        )
                    },
                    height = 34.dp
                )

                ExpandedPillTool.ISO -> {
                    val isoMin = (selectedLens?.isoMin ?: 50).toFloat()
                    val isoMax = (selectedLens?.isoMax ?: 3200).toFloat()
                    StrataTactileRuler(
                        value = manual3A.analogIso.toFloat().coerceIn(isoMin, isoMax),
                        valueRange = isoMin..isoMax,
                        step = 50f,
                        defaultValue = 200f.coerceIn(isoMin, isoMax),
                        onValueChange = { iso ->
                            onManual3AChange(
                                manual3A.copy(
                                    manualExposureEnabled = true,
                                    analogIso = iso.roundToInt()
                                )
                            )
                        },
                        height = 34.dp
                    )
                }

                ExpandedPillTool.SHUTTER -> StrataTactileRuler(
                    value = shutterExp,
                    valueRange = -12f..-1f,
                    step = 0.5f,
                    defaultValue = -6f,
                    onValueChange = { exp ->
                        onShutterExpChange(exp)
                        onManual3AChange(
                            manual3A.copy(
                                manualExposureEnabled = true,
                                shutterTimeNs = (2.0.pow(exp.toDouble()) * 1_000_000_000.0).toLong()
                            )
                        )
                    },
                    height = 34.dp
                )

                ExpandedPillTool.FOCUS -> {
                    val maxDiopters = (selectedLens?.minFocusDistance ?: 10f).coerceAtLeast(1f)
                    StrataTactileRuler(
                        value = manual3A.focusDistanceDiopters.coerceIn(0f, maxDiopters),
                        valueRange = 0f..maxDiopters,
                        step = 0.25f,
                        defaultValue = 0f,
                        onValueChange = { diopters ->
                            onManual3AChange(
                                manual3A.copy(
                                    manualFocusEnabled = true,
                                    focusDistanceDiopters = diopters
                                )
                            )
                        },
                        height = 34.dp
                    )
                }

                else -> Unit
            }
        }
    }
}

/**
 * Lens selector living cleanly inside the Bottom Deck (NOT anchored to the preview!).
 * Supports tapping the f-stop readout on variable-aperture lenses to replace the 52dp pill
 * interior in-place with the aperture stop ruler.
 */
@Composable
private fun BottomLensDeck(
    activeLensPrefId: Int,
    resolvedLens: LensProfile,
    activeOpticalStopF: Float,
    onSelectLensPrefId: (Int) -> Unit,
    onSelectLensProfile: (LensProfile) -> Unit,
    onOpticalStopChange: (Float) -> Unit,
    onClose: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    var editingAperture by remember(resolvedLens) { mutableStateOf(false) }
    val canAdjustStop = resolvedLens != LensProfile.NATIVE_OFF && !resolvedLens.isFixedAperture

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.Center,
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
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.CenterStart
                ) {
                    AnimatedContent(
                        targetState = editingAperture && canAdjustStop,
                        transitionSpec = { motion.unifiedPillTransition() },
                        label = "bottomLensPillInterior"
                    ) { showRuler ->
                        if (showRuler) {
                            val minF = resolvedLens.minFNumber
                            val maxF = resolvedLens.maxFNumber.coerceAtLeast(minF + 0.2f)
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StrataPillCircleButton(
                                    iconRes = R.drawable.ic_agx_back,
                                    contentDescription = "Back to lenses",
                                    onClick = { editingAperture = false },
                                    size = 36.dp,
                                    iconSize = 16.dp,
                                    backgroundColor = colors.surfaceActive,
                                    rotationDegrees = iconRotation
                                )
                                StrataPillTextButton(
                                    label = "f/%.1f".format(activeOpticalStopF),
                                    active = true,
                                    rotationDegrees = iconRotation,
                                    onClick = { editingAperture = false }
                                )
                                StrataTactileRuler(
                                    value = activeOpticalStopF.coerceIn(minF, maxF),
                                    valueRange = minF..maxF,
                                    step = 0.2f,
                                    defaultValue = minF.coerceAtLeast(2.0f).coerceAtMost(maxF),
                                    onValueChange = onOpticalStopChange,
                                    height = 34.dp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                LensChipItem(
                                    label = "Native Off",
                                    selected = activeLensPrefId == LensProfile.NATIVE_OFF.id,
                                    onClick = { onSelectLensPrefId(LensProfile.NATIVE_OFF.id) }
                                )
                                LensChipItem(
                                    label = "Auto-Pair",
                                    selected = activeLensPrefId == LensProfile.AUTO_PAIR_PREF_ID,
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
                                        LensChipItem(
                                            label = chipLabel,
                                            selected = activeLensPrefId == profile.id,
                                            onClick = { onSelectLensProfile(profile) }
                                        )
                                    }
                            }
                        }
                    }
                }

                StrataPillCircleButton(
                    iconRes = R.drawable.ic_strata_close,
                    contentDescription = "Close Lens selector",
                    onClick = onClose,
                    size = 38.dp,
                    iconSize = 16.dp,
                    backgroundColor = colors.surfaceActive,
                    rotationDegrees = iconRotation
                )
            }
        }

        // Single clean caption line right underneath inside the bottom deck (off the preview)
        val description = when {
            activeLensPrefId == LensProfile.AUTO_PAIR_PREF_ID -> "Auto-Pair · ${resolvedLens.displayName}"
            resolvedLens == LensProfile.NATIVE_OFF -> "Native smartphone optics"
            else -> resolvedLens.displayName
        }
        val apertureText = when {
            resolvedLens == LensProfile.NATIVE_OFF -> ""
            resolvedLens.isFixedAperture -> "f/${resolvedLens.minFNumber.roundToInt()}"
            else -> "f/%.1f".format(activeOpticalStopF)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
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
                    modifier = Modifier
                        .clip(shapes.capsule)
                        .then(
                            if (canAdjustStop) {
                                Modifier.strataPressable(pressedScale = 0.90f) {
                                    editingAperture = !editingAperture
                                }
                            } else {
                                Modifier
                            }
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun LensChipItem(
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
        label = "bottomLensChipBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) colors.onSurfaceChipFilled else colors.textPrimary,
        animationSpec = motion.fastTween(),
        label = "bottomLensChipFg"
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

/**
 * Film Stock Strip living cleanly inside the Bottom Deck (NOT anchored to the preview!):
 * - Row 1 (30dp): Close `×` on left, active stock name dead-center, hold-to-compare "View original" on right.
 * - Row 2 (60dp): Full-bleed horizontal scrollable row of 56x56dp LIVE GPU-graded camera feed thumbnails.
 */
@Composable
private fun BottomFilmStripDeck(
    activeStock: FilmStock,
    stockThumbnails: Map<FilmStock, Bitmap>,
    liveFilmStripAtlas: LiveFilmStripAtlas?,
    isViewingOriginal: Boolean,
    onViewingOriginalChanged: (Boolean) -> Unit,
    onSelectStock: (FilmStock) -> Unit,
    onClose: () -> Unit,
    iconRotation: Float
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val stocks = FilmStock.entries
    val listState = rememberLazyListState()

    val atlasImageBitmap = remember(liveFilmStripAtlas?.frameSeq) {
        liveFilmStripAtlas?.bitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    LaunchedEffect(activeStock) {
        val idx = stocks.indexOf(activeStock).coerceAtLeast(0)
        listState.animateScrollToItem(index = (idx - 1).coerceAtLeast(0))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Close × (left), active stock name (center), View original (right) — strictly inside bottom deck!
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .padding(horizontal = 16.dp)
        ) {
            StrataPillCircleButton(
                iconRes = R.drawable.ic_strata_close,
                contentDescription = "Close Film Strip",
                onClick = onClose,
                size = 28.dp,
                iconSize = 13.dp,
                backgroundColor = colors.surfaceCapsule,
                showBorder = true,
                rotationDegrees = iconRotation,
                modifier = Modifier.align(Alignment.CenterStart)
            )

            AnimatedContent(
                targetState = if (isViewingOriginal) "Original" else activeStock.shortName,
                transitionSpec = { motion.unifiedPillTransition() },
                modifier = Modifier.align(Alignment.Center),
                label = "bottomFilmStockName"
            ) { label ->
                Text(
                    text = label,
                    style = typography.chipLabelActive,
                    color = colors.textPrimary,
                    maxLines = 1
                )
            }

            val compareBg by animateColorAsState(
                targetValue = if (isViewingOriginal) colors.surfaceChipFilled else colors.surfaceCapsule,
                animationSpec = motion.fastTween(),
                label = "bottomViewOriginalBg"
            )
            val compareFg by animateColorAsState(
                targetValue = if (isViewingOriginal) colors.onSurfaceChipFilled else colors.textPrimary,
                animationSpec = motion.fastTween(),
                label = "bottomViewOriginalFg"
            )
            val compareScale by animateFloatAsState(
                targetValue = if (isViewingOriginal) 0.94f else 1f,
                animationSpec = motion.springTactile(),
                label = "bottomViewOriginalScale"
            )
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .height(28.dp)
                    .graphicsLayer {
                        scaleX = compareScale
                        scaleY = compareScale
                    }
                    .clip(shapes.capsule)
                    .background(compareBg)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            onViewingOriginalChanged(true)
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                onViewingOriginalChanged(false)
                            }
                        }
                    }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "View original",
                    style = typography.captionTabular,
                    color = compareFg,
                    maxLines = 1
                )
            }
        }

        // Full-bleed 56x56dp LIVE moving LUT-graded film thumbnails
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(stocks, key = { _, stock -> stock.id }) { _, stock ->
                val selected = stock == activeStock
                val scale by animateFloatAsState(
                    targetValue = if (selected) 1.05f else 1.0f,
                    animationSpec = motion.springTactile(),
                    label = "filmThumbScale"
                )
                val borderColor by animateColorAsState(
                    targetValue = if (selected) colors.surfaceChipFilled else colors.hairlineBorder,
                    animationSpec = motion.fastTween(),
                    label = "filmThumbBorder"
                )
                val sliceIdx = liveFilmStripAtlas?.sliceIndexForStockId(stock.id) ?: -1
                val fallbackBmp = stockThumbnails[stock]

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
                    if (atlasImageBitmap != null && liveFilmStripAtlas != null && sliceIdx >= 0) {
                        val tile = liveFilmStripAtlas.tileSize
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawImage(
                                image = atlasImageBitmap,
                                srcOffset = IntOffset(0, sliceIdx * tile),
                                srcSize = IntSize(tile, tile),
                                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                            )
                        }
                    } else if (fallbackBmp != null) {
                        Image(
                            bitmap = fallbackBmp.asImageBitmap(),
                            contentDescription = stock.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}
