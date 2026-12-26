package com.agxdarkroom.ui.microscope

import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.agxdarkroom.R
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.MicroscopeSlabData
import com.agxdarkroom.ui.components.StrataGlidingSegmentedPill
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private enum class MicroscopeTopMode { PHOTO, GRAIN }

private const val MICROSCOPE_MIN_ZOOM = 100f
private const val MICROSCOPE_MAX_ZOOM = 800f
private const val MICROSCOPE_DEFAULT_ZOOM = 180f
private const val MICROSCOPE_PINCH_EXIT_THRESHOLD = 72f

data class OpticalScaleBarSpec(
    val microns: Int,
    val widthDp: Float
)

/**
 * Selects a clean physical micron scale target (1, 2, 5, 10, 20, 50, 100 µm) whose exact
 * on-screen width (`microns * pxPerMicron / density`) fits cleanly inside `[48dp, 110dp]`
 * without ever distorting the physical pixel-to-micron ratio.
 */
fun chooseOpticalScaleBar(
    pxPerMicron: Float,
    screenDensity: Float
): OpticalScaleBarSpec {
    val safeDensity = screenDensity.coerceAtLeast(0.5f)
    val dpPerMicron = (pxPerMicron / safeDensity).coerceAtLeast(0.05f)
    val candidates = listOf(1, 2, 5, 10, 20, 50, 100)
    val inRange = candidates.filter { um ->
        val w = um * dpPerMicron
        w in 48f..110f
    }
    val chosenUm = (if (inRange.isNotEmpty()) inRange else candidates)
        .minBy { um -> abs(um * dpPerMicron - 74f) }
    return OpticalScaleBarSpec(
        microns = chosenUm,
        widthDp = chosenUm * dpPerMicron
    )
}

/**
 * Legacy name preserved for MainActivity compatibility; delegates directly to [MicroscopeScreen].
 */
@Composable
fun GrainMicroscopeScreen(
    pipelineManager: AgxPipelineManager,
    renderRequest: DarkroomRenderRequest,
    previewBitmap: Bitmap?,
    initialU: Float = 0.5f,
    initialV: Float = 0.5f,
    onDone: () -> Unit
) {
    MicroscopeScreen(
        pipelineManager = pipelineManager,
        renderRequest = renderRequest,
        previewBitmap = previewBitmap,
        initialU = initialU,
        initialV = initialV,
        onBack = onDone
    )
}

/**
 * One UI 9 3D Grain Microscope Screen:
 * - Top Bar: `<` Back | `Photo | 3D Grain` segmented pill (static active highlight) | `ⓘ` legend toggle
 * - Unobstructed Interactive Stage (`Modifier.weight(1f)`):
 *   - Full-bleed 3D emulsion slab (drag to orbit, pinch to zoom; pinching out past threshold smoothly exits back to Darkroom)
 *   - Collapsible top-left micron depth legend (flips RGB <-> CMY dots automatically)
 *   - Bottom-left dynamic optical `10 µm` scale bar
 *   - Bottom-right interactive Full-Frame mini-map with `accentPrimary` draggable crosshair (in 3D Grain mode)
 * - Borderless pure-black [MicroscopeControlDeck] cleanly above gesture navigation bar
 */
@Composable
fun MicroscopeScreen(
    pipelineManager: AgxPipelineManager,
    renderRequest: DarkroomRenderRequest,
    previewBitmap: Bitmap?,
    hasLoadedNegative: Boolean = true,
    initialU: Float = 0.5f,
    initialV: Float = 0.5f,
    onBack: () -> Unit
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var topModeName by rememberSaveable { mutableStateOf(MicroscopeTopMode.GRAIN.name) }
    val topMode = MicroscopeTopMode.entries.firstOrNull { it.name == topModeName } ?: MicroscopeTopMode.GRAIN

    var renderMode by remember { mutableStateOf(MicroscopeRenderMode.CRYSTALS) }
    var cameraView by remember { mutableStateOf(MicroscopeCameraView.FREE_3D) }
    var layerFilter by remember { mutableStateOf(MicroscopeLayerFilter.ALL) }
    var showNegative by rememberSaveable { mutableStateOf(false) }
    var showUnexposed by rememberSaveable { mutableStateOf(false) }
    var showLegend by rememberSaveable { mutableStateOf(true) }

    var zoomMagnification by rememberSaveable { mutableFloatStateOf(MICROSCOPE_DEFAULT_ZOOM) }
    var virtualPinchZoom by remember { mutableFloatStateOf(MICROSCOPE_DEFAULT_ZOOM) }
    var exitTriggered by remember { mutableStateOf(false) }

    var sampleU by rememberSaveable { mutableFloatStateOf(initialU.coerceIn(0.02f, 0.98f)) }
    var sampleV by rememberSaveable { mutableFloatStateOf(initialV.coerceIn(0.02f, 0.98f)) }

    var slabData by remember { mutableStateOf<MicroscopeSlabData?>(null) }
    var sampleError by remember { mutableStateOf<String?>(null) }
    var pxPerMicron by remember { mutableFloatStateOf(6.4f) }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val renderer = remember {
        MicroscopeSlabRenderer(
            onScaleBarUpdated = { pxPerUm, _ ->
                // Post off-Main GLThread updates safely onto Main thread (P1 #24)
                mainHandler.post { pxPerMicron = pxPerUm }
            }
        )
    }
    DisposableEffect(renderer, glViewRef) {
        renderer.requestRenderCallback = { glViewRef?.requestRender() }
        onDispose { renderer.requestRenderCallback = null }
    }

    val latestTopMode by rememberUpdatedState(topMode)
    val latestOnBack by rememberUpdatedState(onBack)

    // Keep virtual pinch tracker aligned when ruler adjusts magnification
    LaunchedEffect(zoomMagnification) {
        if (zoomMagnification > MICROSCOPE_MIN_ZOOM + 1f) {
            virtualPinchZoom = zoomMagnification
        }
    }

    // Pause GL thread cleanly when app backgrounds OR while viewing Photo overlay
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> glViewRef?.onPause()
                Lifecycle.Event.ON_RESUME -> {
                    if (latestTopMode == MicroscopeTopMode.GRAIN) glViewRef?.onResume()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glViewRef?.onPause()
        }
    }

    LaunchedEffect(topMode, glViewRef) {
        if (topMode == MicroscopeTopMode.GRAIN) {
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                glViewRef?.onResume()
            }
        } else {
            glViewRef?.onPause()
        }
    }

    // Push live UI state to GL renderer & request a dirty render frame
    LaunchedEffect(renderMode, layerFilter, showNegative, showUnexposed, zoomMagnification, renderRequest.stock, cameraView) {
        renderer.renderMode = renderMode
        renderer.layerFilter = layerFilter
        renderer.showNegative = showNegative
        renderer.showUnexposed = showUnexposed
        renderer.zoomMagnification = zoomMagnification
        renderer.isMonochromeStock = renderRequest.stock.isMonochrome
        glViewRef?.requestRender()
    }

    // Live-sample Vulkan Pass 3B deterministic 60×60 µm 3D slab (EXIF-aligned inside AgxPipelineManager).
    // Gate on hasLoadedNegative so process-death restoration waits for DNG reload before sampling (P0 #3).
    LaunchedEffect(hasLoadedNegative, sampleU, sampleV, renderRequest) {
        if (!hasLoadedNegative) return@LaunchedEffect
        if (slabData != null) {
            delay(35L)
        }
        val sampled = withContext(Dispatchers.IO) {
            pipelineManager.sampleMicroscopeSlab(
                u = sampleU,
                v = sampleV,
                request = renderRequest,
                patchWidthUm = 60.0f,
                patchHeightUm = 60.0f
            )
        }
        if (sampled.ok) {
            sampleError = null
            slabData = sampled
            renderer.submitSlab(sampled)
            glViewRef?.requestRender()
        } else {
            sampleError = sampled.error.ifBlank { "Unable to sample emulsion slab" }
        }
    }

    val previewImage = remember(previewBitmap) { previewBitmap?.asImageBitmap() }
    val animatedPhotoZoom by animateFloatAsState(
        targetValue = (zoomMagnification / 70f).coerceIn(1.5f, 12f),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium),
        label = "microscopePhotoZoom"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .statusBarsPadding()
    ) {
        // Minimal One UI 9 Top Bar: `<` Back | `Photo | 3D Grain` | `ⓘ` legend toggle
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 12.dp)
        ) {
            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_back,
                contentDescription = "Back to Darkroom",
                onClick = onBack,
                size = 42.dp,
                iconSize = 21.dp,
                modifier = Modifier.align(Alignment.CenterStart)
            )

            StrataSurfacePill(
                height = 38.dp,
                backgroundColor = colors.surfaceCapsule,
                modifier = Modifier.align(Alignment.Center)
            ) {
                StrataGlidingSegmentedPill(
                    options = listOf(
                        MicroscopeTopMode.PHOTO to "Photo",
                        MicroscopeTopMode.GRAIN to "3D Grain"
                    ),
                    selected = topMode,
                    onSelect = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        topModeName = it.name
                    },
                    height = 38.dp,
                    innerPadding = 3.dp,
                    itemHorizontalPadding = 14.dp,
                    activeFillColor = colors.surfaceChipFilled,
                    activeTextColor = colors.onSurfaceChipFilled,
                    inactiveTextColor = colors.textSecondary,
                    fontSize = 12.sp
                )
            }

            StrataPillCircleButton(
                iconRes = R.drawable.ic_strata_info_circle,
                contentDescription = "Toggle micron depth legend",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showLegend = !showLegend
                },
                size = 42.dp,
                iconSize = 21.dp,
                tint = if (showLegend) colors.accentPrimary else colors.textSecondary,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }

        // Unobstructed Interactive Stage (Modifier.weight(1f))
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(colors.canvas)
                .clipToBounds()
        ) {
            val boxW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val boxH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val imgW = previewImage?.width?.toFloat()?.coerceAtLeast(1f) ?: boxW
            val imgH = previewImage?.height?.toFloat()?.coerceAtLeast(1f) ?: boxH
            val fitScale = min(boxW / imgW, boxH / imgH)
            val fittedW = (imgW * fitScale).coerceAtLeast(1f)
            val fittedH = (imgH * fitScale).coerceAtLeast(1f)

            val latestVirtualZoom by rememberUpdatedState(virtualPinchZoom)
            val latestU by rememberUpdatedState(sampleU)
            val latestV by rememberUpdatedState(sampleV)
            val latestFittedW by rememberUpdatedState(fittedW)
            val latestFittedH by rememberUpdatedState(fittedH)
            val latestPhotoZoom by rememberUpdatedState(animatedPhotoZoom)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(topMode) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            if (abs(zoom - 1f) > 0.002f) {
                                val rawNext = (latestVirtualZoom * zoom).coerceIn(50f, MICROSCOPE_MAX_ZOOM)
                                virtualPinchZoom = rawNext
                                zoomMagnification = rawNext.coerceIn(MICROSCOPE_MIN_ZOOM, MICROSCOPE_MAX_ZOOM)

                                // Smooth pinch-out continuity back to Darkroom below threshold
                                if (zoom < 1f && rawNext < MICROSCOPE_PINCH_EXIT_THRESHOLD && !exitTriggered) {
                                    exitTriggered = true
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    latestOnBack()
                                }
                            }
                            if (topMode == MicroscopeTopMode.GRAIN) {
                                if (abs(pan.x) > 0.2f || abs(pan.y) > 0.2f) {
                                    if (cameraView != MicroscopeCameraView.FREE_3D) {
                                        cameraView = MicroscopeCameraView.FREE_3D
                                    }
                                    renderer.dragOrbit(pan.x, pan.y)
                                    glViewRef?.requestRender()
                                }
                            } else {
                                // Direct pan in Photo mode moves (sampleU, sampleV) smoothly under the yellow loupe
                                if (abs(pan.x) > 0.2f || abs(pan.y) > 0.2f) {
                                    val du = -pan.x / (latestFittedW * latestPhotoZoom)
                                    val dv = -pan.y / (latestFittedH * latestPhotoZoom)
                                    sampleU = (latestU + du).coerceIn(0.02f, 0.98f)
                                    sampleV = (latestV + dv).coerceIn(0.02f, 0.98f)
                                }
                            }
                        }
                    }
            ) {
                // Keep GLSurfaceView alive underneath with RENDERMODE_WHEN_DIRTY (0 FPS when idle, smooth 60-120 FPS in Spin/drag — P1 #24)
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                            setRenderer(renderer)
                            setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY)
                            glViewRef = this
                        }
                    }
                )

                // Photo Sample View overlay with accentPrimary yellow sample loupe
                androidx.compose.animation.AnimatedVisibility(
                    visible = topMode == MicroscopeTopMode.PHOTO,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(180)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.canvas),
                        contentAlignment = Alignment.Center
                    ) {
                        if (previewImage != null) {
                            Image(
                                bitmap = previewImage,
                                contentDescription = "Magnified photo patch",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        scaleX = animatedPhotoZoom
                                        scaleY = animatedPhotoZoom
                                        translationX = (0.5f - sampleU) * fittedW * animatedPhotoZoom
                                        translationY = (0.5f - sampleV) * fittedH * animatedPhotoZoom
                                    }
                            )
                        } else {
                            Text(
                                text = "No preview frame loaded",
                                style = typography.capsuleLabel,
                                color = colors.textSecondary
                            )
                        }

                        // Yellow accentPrimary sample loupe reticle
                        Box(
                            modifier = Modifier
                                .size(60.dp)
                                .border(1.75.dp, colors.accentPrimary, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(colors.accentPrimary)
                            )
                        }
                    }
                }

                // Error pill if sampleMicroscopeSlab fails
                val err = sampleError
                if (err != null) {
                    val errShape = RoundedCornerShape(16.dp)
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(errShape)
                            .background(colors.surfaceSheetGroup.copy(alpha = 0.94f))
                            .border(1.dp, colors.danger.copy(alpha = 0.65f), errShape)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = err,
                            style = typography.capsuleLabel,
                            color = colors.textPrimary
                        )
                    }
                }

                // Collapsible Top-Left Compact Micron Depth Legend
                androidx.compose.animation.AnimatedVisibility(
                    visible = showLegend,
                    enter = fadeIn(motion.fastTween()),
                    exit = fadeOut(motion.exitTween()),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 14.dp, top = 8.dp)
                ) {
                    MicroscopeMicronLegend(
                        stockName = renderRequest.stock.shortName,
                        showNegative = showNegative,
                        isMonochrome = renderRequest.stock.isMonochrome,
                        slab = slabData
                    )
                }

                // Bottom-Left Physically Exact Optical Scale Bar (visible ONLY in 3D Grain mode!)
                androidx.compose.animation.AnimatedVisibility(
                    visible = topMode == MicroscopeTopMode.GRAIN,
                    enter = fadeIn(motion.fastTween()),
                    exit = fadeOut(motion.exitTween()),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 18.dp, bottom = 14.dp)
                ) {
                    val scaleSpec = remember(pxPerMicron, density.density) {
                        chooseOpticalScaleBar(pxPerMicron, density.density)
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${scaleSpec.microns} µm",
                            style = typography.captionTabular.copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = colors.textSecondary
                        )
                        Canvas(modifier = Modifier.width(scaleSpec.widthDp.dp).height(8.dp)) {
                            val stroke = 1.6.dp.toPx()
                            val midY = size.height * 0.5f
                            drawLine(colors.textPrimary, Offset(0f, midY), Offset(size.width, midY), stroke)
                            drawLine(colors.textPrimary, Offset(0f, 0f), Offset(0f, size.height), stroke)
                            drawLine(colors.textPrimary, Offset(size.width, 0f), Offset(size.width, size.height), stroke)
                        }
                    }
                }

                // Bottom-Right Interactive Full-Frame Mini-Map (visible in 3D Grain view)
                androidx.compose.animation.AnimatedVisibility(
                    visible = topMode == MicroscopeTopMode.GRAIN,
                    enter = fadeIn(motion.fastTween()),
                    exit = fadeOut(motion.exitTween()),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 12.dp)
                ) {
                    MicroscopeFullFrameMinimap(
                        previewImage = previewImage,
                        sampleU = sampleU,
                        sampleV = sampleV,
                        onUpdateSampleUv = { u, v ->
                            sampleU = u.coerceIn(0.02f, 0.98f)
                            sampleV = v.coerceIn(0.02f, 0.98f)
                        }
                    )
                }
            }
        }

        // Borderless One UI 9 Microscope Control Deck
        MicroscopeControlDeck(
            zoomMagnification = zoomMagnification,
            onZoomMagnificationChange = { next ->
                zoomMagnification = next.coerceIn(MICROSCOPE_MIN_ZOOM, MICROSCOPE_MAX_ZOOM)
                virtualPinchZoom = zoomMagnification
            },
            renderMode = renderMode,
            onSelectRenderMode = { renderMode = it },
            cameraView = cameraView,
            onSelectCameraView = {
                cameraView = it
                renderer.selectCameraView(it)
            },
            layerFilter = layerFilter,
            onSelectLayerFilter = { layerFilter = it },
            showNegative = showNegative,
            onToggleNegative = { showNegative = !showNegative },
            showUnexposed = showUnexposed,
            onToggleUnexposed = { showUnexposed = !showUnexposed },
            isMonochrome = renderRequest.stock.isMonochrome
        )
    }
}

/**
 * Compact frosted top-left micron depth legend matching One UI 9:
 * - Row 1: Stock name (white bold) · crystal count/dev readout (`accentPrimary`)
 * - Row 2: 3 depth dots (`8–11µm`, `4–7µm`, `0–3µm`) flipping RGB <-> CMY automatically
 */
@Composable
private fun MicroscopeMicronLegend(
    stockName: String,
    showNegative: Boolean,
    isMonochrome: Boolean,
    slab: MicroscopeSlabData?,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    val cardShape = RoundedCornerShape(16.dp)

    val crystalSummary = if (slab != null && slab.ok) {
        val countK = slab.crystalCount / 1000f
        val expPct = if (slab.totalCrystals > 0) {
            (slab.exposedCount * 100f / slab.totalCrystals).roundToInt()
        } else {
            0
        }
        "${"%.1f".format(countK)}k crystals · $expPct% dev"
    } else {
        "Sampling…"
    }

    Column(
        modifier = modifier
            .clip(cardShape)
            .background(colors.scrimFrosted)
            .border(0.75.dp, colors.hairlineBorder, cardShape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stockName,
                style = typography.captionTabular.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = colors.textPrimary,
                maxLines = 1
            )
            Text(
                text = "·",
                style = typography.caption,
                color = colors.textMuted
            )
            Text(
                text = crystalSummary,
                style = typography.captionTabular.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = colors.accentPrimary,
                maxLines = 1
            )
        }

        if (isMonochrome) {
            LegendDotChip(color = colors.layerSilver, label = "0–11µm Silver")
        } else {
            val topDot = if (showNegative) colors.layerYellow else colors.layerBlue
            val midDot = if (showNegative) colors.layerMagenta else colors.layerGreen
            val botDot = if (showNegative) colors.layerCyan else colors.layerRed
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LegendDotChip(color = topDot, label = "8–11µm")
                LegendDotChip(color = midDot, label = "4–7µm")
                LegendDotChip(color = botDot, label = "0–3µm")
            }
        }
    }
}

@Composable
private fun LegendDotChip(color: Color, label: String) {
    val colors = StrataTheme.colors
    val typography = StrataTheme.typography
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = typography.captionTabular.copy(
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium
            ),
            color = colors.textSecondary,
            maxLines = 1
        )
    }
}

/**
 * Interactive aspect-matched Full-Frame Mini-Map with `accentPrimary` draggable crosshair reticle.
 */
@Composable
private fun MicroscopeFullFrameMinimap(
    previewImage: ImageBitmap?,
    sampleU: Float,
    sampleV: Float,
    onUpdateSampleUv: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val cardShape = RoundedCornerShape(12.dp)

    val aspect = remember(previewImage) {
        if (previewImage != null && previewImage.width > 0 && previewImage.height > 0) {
            (previewImage.width.toFloat() / previewImage.height.toFloat()).coerceIn(0.55f, 1.85f)
        } else {
            4f / 3f
        }
    }
    val boxWidthDp = if (aspect >= 1f) 96.dp else (96f * aspect).coerceAtLeast(62f).dp
    val latestOnUpdate by rememberUpdatedState(onUpdateSampleUv)

    Box(
        modifier = modifier
            .width(boxWidthDp)
            .aspectRatio(aspect)
            .clip(cardShape)
            .background(colors.surfaceCapsule)
            .border(1.dp, colors.hairlineBorder, cardShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val pointerId = down.id
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    latestOnUpdate(down.position.x / w, down.position.y / h)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break
                        change.consume()
                        val curW = size.width.toFloat().coerceAtLeast(1f)
                        val curH = size.height.toFloat().coerceAtLeast(1f)
                        latestOnUpdate(change.position.x / curW, change.position.y / curH)
                    }
                }
            }
    ) {
        if (previewImage != null) {
            Image(
                bitmap = previewImage,
                contentDescription = "Full frame mini-map",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * sampleU.coerceIn(0f, 1f)
            val cy = size.height * sampleV.coerceIn(0f, 1f)
            val crossColor = colors.accentPrimary
            val stroke = 1.25.dp.toPx()
            drawLine(crossColor.copy(alpha = 0.85f), Offset(cx, 0f), Offset(cx, size.height), stroke)
            drawLine(crossColor.copy(alpha = 0.85f), Offset(0f, cy), Offset(size.width, cy), stroke)
            drawCircle(crossColor, radius = 3.2.dp.toPx(), center = Offset(cx, cy))
        }
    }
}
