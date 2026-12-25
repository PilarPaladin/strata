package com.agxdarkroom.ui.camera

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.R
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.components.QuartzDateStampUi
import com.agxdarkroom.ui.components.StrataTactileRuler
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Fixed-height (64dp) One UI 9 Dynamic Morphing Deck directly above the shutter row:
 * 1. DEFAULT:
 *    - Centered focal capsule (14 · [23mm] · 28 · 35 · 50) with spring-gliding active pill and
 *      landscape-rotating text. Sliding across the pill smoothly expands it in-place into a
 *      continuous precision zoom tick-slider!
 *    - Right-anchored 40dp 4-dot circular button that PHYSICALLY expands leftward into the full
 *      46dp Quick Controls capsule (no jarring pop-in!).
 * 2. QUICK_CONTROLS:
 *    - Same 46dp pill unrolled from the right button, showing:
 *      Settings, Date, Timer, EV, ISO, Shutter, Focus, Reset (resets only EV/ISO/Shutter/Focus), and ×.
 *    - Tapping Date, Timer, EV, ISO, Shutter, or Focus replaces the pill's interior IN-PLACE at the
 *      exact same 46dp height (zero modals on the preview!).
 * 3. FILM_STRIP:
 *    - Full-bleed horizontal scrollable row of 56x56dp rounded-square LUT-graded film thumbnails.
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
    onOpenQuickControls: () -> Unit,
    onCloseQuickControls: () -> Unit,
    onOpenSettings: () -> Unit,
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
    activeStock: FilmStock,
    stockThumbnails: Map<FilmStock, Bitmap>,
    onSelectStock: (FilmStock) -> Unit,
    iconRotation: Float,
    modifier: Modifier = Modifier
) {
    val motion = StrataTheme.motion
    val isFilmStrip = deckMode == CameraDeckMode.FILM_STRIP

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = isFilmStrip,
            transitionSpec = {
                if (targetState) {
                    (fadeIn(motion.morphTween()) +
                        slideInVertically(motion.morphTween()) { it / 3 } +
                        scaleIn(initialScale = 0.96f, animationSpec = motion.morphTween())) togetherWith
                        (fadeOut(motion.exitTween()) +
                            slideOutVertically(motion.exitTween()) { it / 4 })
                } else {
                    (fadeIn(motion.morphTween()) +
                        slideInVertically(motion.morphTween()) { -it / 4 } +
                        scaleIn(initialScale = 0.96f, animationSpec = motion.morphTween())) togetherWith
                        (fadeOut(motion.exitTween()) +
                            slideOutVertically(motion.exitTween()) { it / 3 })
                }
            },
            label = "deckFilmStripVsControls"
        ) { showingStrip ->
            if (showingStrip) {
                FullBleedFilmStrip(
                    activeStock = activeStock,
                    stockThumbnails = stockThumbnails,
                    onSelectStock = onSelectStock
                )
            } else {
                ExpandingControlsAndFocalRow(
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
                    onOpenQuickControls = onOpenQuickControls,
                    onCloseQuickControls = onCloseQuickControls,
                    onOpenSettings = onOpenSettings,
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
    onOpenQuickControls: () -> Unit,
    onCloseQuickControls: () -> Unit,
    onOpenSettings: () -> Unit,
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

    // Auto-collapse precision zoom slider 1.8s after user finishes sliding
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
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        val fullRowWidth = maxWidth

        // --- LAYER A: Focal Capsule <-> Precision Zoom Slider ---
        val focalVisible = !quickControlsOpen && selectedLens?.facing != LensFacing.FRONT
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
        val focalShiftPx by animateFloatAsState(
            targetValue = if (focalVisible) 0f else with(density) { -22.dp.toPx() },
            animationSpec = motion.springMorph(),
            label = "focalPillShift"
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
                targetValue = if (zoomSliderActive) 46.dp else 42.dp,
                animationSpec = motion.springMorph(),
                label = "focalPillHeight"
            )

            Box(
                modifier = Modifier
                    .graphicsLayer {
                        alpha = focalAlpha
                        scaleX = focalScale
                        scaleY = focalScale
                        translationX = focalShiftPx
                    }
                    .then(
                        if (zoomSliderActive) {
                            Modifier.width(fullRowWidth)
                        } else {
                            Modifier
                        }
                    )
                    .height(pillHeight)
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
                                        // Dragging left zooms IN (Samsung ruler convention), dragging right zooms OUT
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

        // --- LAYER B: TRUE EXPANDING CAPSULE ANCHORED RIGHT AT THE 4-DOT BUTTON ---
        // Physically unrolls leftward from 40dp circle -> fullRowWidth x 46dp expanded capsule!
        val rightButtonHidden = zoomSliderActive && !quickControlsOpen
        val rightButtonAlpha by animateFloatAsState(
            targetValue = if (rightButtonHidden) 0f else 1f,
            animationSpec = if (rightButtonHidden) motion.exitTween() else motion.fastTween(),
            label = "fourDotHideAlpha"
        )
        val rightButtonScale by animateFloatAsState(
            targetValue = if (rightButtonHidden) 0.72f else 1f,
            animationSpec = motion.springSnappy(),
            label = "fourDotHideScale"
        )

        val capsuleWidth by animateDpAsState(
            targetValue = if (quickControlsOpen) fullRowWidth else 40.dp,
            animationSpec = motion.springMorph(),
            label = "quickControlsExpandWidth"
        )
        val capsuleHeight by animateDpAsState(
            targetValue = if (quickControlsOpen) 46.dp else 40.dp,
            animationSpec = motion.springMorph(),
            label = "quickControlsExpandHeight"
        )
        val interiorAlpha by animateFloatAsState(
            targetValue = if (quickControlsOpen) 1f else 0f,
            animationSpec = if (quickControlsOpen) motion.morphTween() else motion.exitTween(),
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
                    .width(capsuleWidth)
                    .height(capsuleHeight)
                    .clip(shapes.capsule)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule),
                contentAlignment = Alignment.CenterEnd
            ) {
                // Interior controls unveiled smoothly inside the expanding 46dp capsule
                if (quickControlsOpen || interiorAlpha > 0.02f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 6.dp, end = 44.dp)
                            .graphicsLayer { alpha = interiorAlpha },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        ExpandedCapsuleInterior(
                            expandedTool = expandedTool,
                            onSelectExpandedTool = onSelectExpandedTool,
                            onOpenSettings = onOpenSettings,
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

                // Anchor end button: smoothly morphs in-place between 4-dot (40dp) and × Close (34dp surfaceActive)
                val endBtnSize by animateDpAsState(
                    targetValue = if (quickControlsOpen) 34.dp else 40.dp,
                    animationSpec = motion.springMorph(),
                    label = "endBtnSize"
                )
                val endBtnEndPad by animateDpAsState(
                    targetValue = if (quickControlsOpen) 6.dp else 0.dp,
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
                        .padding(end = endBtnEndPad)
                        .size(endBtnSize)
                        .clip(CircleShape)
                        .background(endBtnBg)
                        .strataPressable(pressedScale = 0.86f) {
                            if (quickControlsOpen) onCloseQuickControls() else onOpenQuickControls()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = quickControlsOpen,
                        transitionSpec = {
                            (fadeIn(motion.fastTween()) + scaleIn(initialScale = 0.72f, animationSpec = motion.fastTween())) togetherWith
                                (fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.72f, animationSpec = motion.exitTween()))
                        },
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
                    .height(34.dp)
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
                        .height(34.dp)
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
                        modifier = Modifier.graphicsLayer {
                            rotationZ = iconRotation
                        }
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
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "${currentFocalMm.roundToInt()}mm",
            style = typography.capsuleLabelActive.copy(fontSize = 12.sp),
            color = colors.accentPrimary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .widthIn(min = 42.dp)
                .graphicsLayer { rotationZ = iconRotation }
        )

        Canvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            val centerX = size.width * 0.5f
            val centerY = size.height * 0.5f
            val minorHalfH = 4.dp.toPx()
            val majorHalfH = 7.5.dp.toPx()
            val thumbHalfH = 10.dp.toPx()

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

            // Center accentPrimary thumb needle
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

/**
 * Interior of the 46dp expanded pill:
 * - MENU: Settings, Date, Timer, EV, ISO, Shutter, Focus, Reset (resets ONLY EV/ISO/Shutter/Focus)
 * - DATE / TIMER / EV / ISO / SHUTTER / FOCUS: replaces MENU in-place at the EXACT same 46dp height!
 */
@Composable
private fun ExpandedCapsuleInterior(
    expandedTool: ExpandedPillTool,
    onSelectExpandedTool: (ExpandedPillTool) -> Unit,
    onOpenSettings: () -> Unit,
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
        transitionSpec = {
            if (targetState == ExpandedPillTool.MENU) {
                (fadeIn(motion.mediumTween()) + slideInHorizontally(motion.mediumTween()) { -it / 4 }) togetherWith
                    (fadeOut(motion.exitTween()) + slideOutHorizontally(motion.exitTween()) { it / 4 })
            } else {
                (fadeIn(motion.mediumTween()) + slideInHorizontally(motion.mediumTween()) { it / 4 }) togetherWith
                    (fadeOut(motion.exitTween()) + slideOutHorizontally(motion.exitTween()) { -it / 4 })
            }
        },
        label = "expandedPillInPlaceTool"
    ) { tool ->
        when (tool) {
            ExpandedPillTool.MENU -> ExpandedToolMenuRow(
                onOpenSettings = onOpenSettings,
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
    onOpenSettings: () -> Unit,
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
        // 1. Settings
        PillMenuIconItem(
            iconRes = R.drawable.ic_strata_settings,
            contentDescription = "Settings",
            tint = colors.textPrimary,
            rotation = iconRotation,
            onClick = onOpenSettings
        )

        // 2. Date
        PillMenuIconItem(
            iconRes = R.drawable.ic_strata_calendar,
            contentDescription = "Quartz Date",
            tint = if (dateStampOn) colors.accentDate else colors.textPrimary,
            rotation = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.DATE) }
        )

        // 3. Timer
        if (timerSeconds > 0) {
            PillMenuTextItem(
                label = "${timerSeconds}s",
                active = true,
                rotation = iconRotation,
                onClick = { onSelectTool(ExpandedPillTool.TIMER) }
            )
        } else {
            PillMenuIconItem(
                iconRes = R.drawable.ic_agx_timer,
                contentDescription = "Timer",
                tint = colors.textPrimary,
                rotation = iconRotation,
                onClick = { onSelectTool(ExpandedPillTool.TIMER) }
            )
        }

        // 4. EV
        PillMenuTextItem(
            label = if (manual3A.evCompSteps != 0) "%+.1f".format(manual3A.evCompSteps / 10f) else "EV",
            active = manual3A.evCompSteps != 0,
            rotation = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.EV) }
        )

        // 5. ISO
        PillMenuTextItem(
            label = if (manual3A.manualExposureEnabled) "${manual3A.analogIso}" else "ISO",
            active = manual3A.manualExposureEnabled,
            rotation = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.ISO) }
        )

        // 6. Shutter
        PillMenuTextItem(
            label = if (manual3A.manualExposureEnabled) "1/$shutterDenom" else "S",
            active = manual3A.manualExposureEnabled,
            rotation = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.SHUTTER) }
        )

        // 7. Focus
        PillMenuTextItem(
            label = if (manual3A.manualFocusEnabled) "MF" else "AF",
            active = manual3A.manualFocusEnabled,
            rotation = iconRotation,
            onClick = { onSelectTool(ExpandedPillTool.FOCUS) }
        )

        // 8. Reset (ONLY resets EV, ISO, Shutter, Focus)
        PillMenuTextItem(
            label = "Reset",
            active = false,
            enabled = hasExposureOverride,
            muted = !hasExposureOverride,
            rotation = iconRotation,
            onClick = onResetExposureControls
        )
    }
}

@Composable
private fun PillMenuIconItem(
    iconRes: Int,
    contentDescription: String,
    tint: Color,
    rotation: Float,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .strataPressable(pressedScale = 0.86f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier
                .size(19.dp)
                .rotate(rotation)
        )
    }
}

@Composable
private fun PillMenuTextItem(
    label: String,
    active: Boolean,
    rotation: Float,
    enabled: Boolean = true,
    muted: Boolean = false,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val textColor by animateColorAsState(
        targetValue = when {
            muted -> colors.textMuted
            active -> colors.accentPrimary
            else -> colors.textPrimary
        },
        animationSpec = motion.fastTween(),
        label = "pillMenuTextColor"
    )

    Box(
        modifier = Modifier
            .height(36.dp)
            .widthIn(min = 34.dp)
            .clip(CircleShape)
            .strataPressable(enabled = enabled, pressedScale = 0.88f, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = typography.captionTabular.copy(
                fontSize = 11.5.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold
            ),
            color = textColor,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.graphicsLayer { rotationZ = rotation }
        )
    }
}

@Composable
private fun InPillBackButton(
    iconRotation: Float,
    onClick: () -> Unit
) {
    val colors = StrataTheme.colors
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(colors.surfaceActive)
            .strataPressable(pressedScale = 0.86f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_agx_back),
            contentDescription = "Back to controls",
            tint = colors.textPrimary,
            modifier = Modifier
                .size(16.dp)
                .rotate(iconRotation)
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
        InPillBackButton(iconRotation = iconRotation, onClick = onBack)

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
                .height(30.dp)
                .clip(shapes.capsule)
                .background(toggleBg)
                .strataPressable(pressedScale = 0.92f, onClick = onToggleDateStamp)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (dateStampOn) "On" else "Off",
                style = typography.captionTabular.copy(fontSize = 11.5.sp),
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
                    .height(30.dp)
                    .clip(shapes.capsule)
                    .background(fmtBg)
                    .strataPressable(pressedScale = 0.92f) { onSelectDateFormat(fmtId) }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = fmtLabel,
                    style = typography.captionTabular.copy(
                        fontSize = 11.sp,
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
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val options = listOf(0 to "Off", 2 to "2s", 5 to "5s", 10 to "10s")

    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        InPillBackButton(iconRotation = iconRotation, onClick = onBack)

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            options.forEach { (sec, label) ->
                val selected = timerSeconds == sec
                val bg by animateColorAsState(
                    targetValue = if (selected) colors.surfaceActive else colors.canvas.copy(alpha = 0f),
                    animationSpec = motion.fastTween(),
                    label = "timerChipBg"
                )
                val fg by animateColorAsState(
                    targetValue = when {
                        selected && sec > 0 -> colors.accentPrimary
                        selected -> colors.textPrimary
                        else -> colors.textSecondary
                    },
                    animationSpec = motion.fastTween(),
                    label = "timerChipFg"
                )
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(shapes.capsule)
                        .background(bg)
                        .strataPressable(pressedScale = 0.90f) { onSelectTimerSeconds(sec) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = typography.captionTabular.copy(
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = fg,
                        maxLines = 1,
                        modifier = Modifier.graphicsLayer { rotationZ = iconRotation }
                    )
                }
            }
        }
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
    val typography = StrataTheme.typography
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
        InPillBackButton(iconRotation = iconRotation, onClick = onBack)

        // Compact value chip — tap to toggle back to Auto / 0 for this single parameter
        Box(
            modifier = Modifier
                .height(32.dp)
                .widthIn(min = 46.dp)
                .clip(CircleShape)
                .strataPressable(pressedScale = 0.90f) {
                    when (tool) {
                        ExpandedPillTool.EV -> onManual3AChange(manual3A.copy(evCompSteps = 0))
                        ExpandedPillTool.ISO, ExpandedPillTool.SHUTTER ->
                            onManual3AChange(manual3A.copy(manualExposureEnabled = false))
                        ExpandedPillTool.FOCUS ->
                            onManual3AChange(manual3A.copy(manualFocusEnabled = false))
                        else -> Unit
                    }
                }
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = readoutLabel,
                style = typography.captionTabular.copy(fontSize = 11.5.sp),
                color = if (isModified) colors.accentPrimary else colors.textPrimary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.graphicsLayer { rotationZ = iconRotation }
            )
        }

        // Tactile tick ruler filling the remaining width INSIDE the exact same 46dp capsule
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
                    height = 30.dp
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
                        height = 30.dp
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
                    height = 30.dp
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
                        height = 30.dp
                    )
                }

                else -> Unit
            }
        }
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
                animationSpec = motion.springTactile(),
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
                }
            }
        }
    }
}
