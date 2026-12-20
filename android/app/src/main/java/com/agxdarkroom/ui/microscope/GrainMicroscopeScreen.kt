package com.agxdarkroom.ui.microscope

import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.agxdarkroom.R
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.MicroscopeSlabData
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiSegmentedPill
import com.agxdarkroom.ui.components.OneUiTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class MicroscopeTopMode { PHOTO, GRAIN }

/**
 * Interactive 60-120 fps 3D Grain & Dye-Cloud Microscope Screen (AgX Darkroom v3.0).
 * Samples a real 60x60 um patch from cached Pass 2 Linear ACEScg exposure using the exact
 * deterministic Pass 3B PCG32 + Erlang-4 crystal hash.
 */
@Composable
fun GrainMicroscopeScreen(
    pipelineManager: AgxPipelineManager,
    renderRequest: DarkroomRenderRequest,
    previewBitmap: Bitmap?,
    onDone: () -> Unit
) {
    val density = LocalDensity.current

    var topMode by remember { mutableStateOf(MicroscopeTopMode.GRAIN) }
    var renderMode by remember { mutableStateOf(MicroscopeRenderMode.CRYSTALS) }
    var cameraView by remember { mutableStateOf(MicroscopeCameraView.FREE_3D) }
    var layerFilter by remember { mutableStateOf(MicroscopeLayerFilter.ALL) }
    var showNegative by remember { mutableStateOf(false) }
    var showUnexposed by remember { mutableStateOf(false) }
    var showFilterMenu by remember { mutableStateOf(false) }

    var zoomMagnification by remember { mutableFloatStateOf(420f) }
    var sampleU by remember { mutableFloatStateOf(0.5f) }
    var sampleV by remember { mutableFloatStateOf(0.5f) }

    var slabData by remember { mutableStateOf<MicroscopeSlabData?>(null) }
    var scaleBar10UmPx by remember { mutableFloatStateOf(64f) }
    var liveFps by remember { mutableFloatStateOf(60f) }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    val renderer = remember {
        MicroscopeSlabRenderer(
            onScaleBarUpdated = { barPx, fps ->
                scaleBar10UmPx = barPx
                liveFps = fps
            }
        )
    }

    // Push live UI state to GL renderer
    LaunchedEffect(renderMode, layerFilter, showNegative, showUnexposed, zoomMagnification, renderRequest.stock) {
        renderer.renderMode = renderMode
        renderer.layerFilter = layerFilter
        renderer.showNegative = showNegative
        renderer.showUnexposed = showUnexposed
        renderer.zoomMagnification = zoomMagnification
        renderer.isMonochromeStock = renderRequest.stock.isMonochrome
    }

    // Live-sample Vulkan Pass 3B deterministic 60x60 um 3D slab whenever (u, v) changes
    LaunchedEffect(sampleU, sampleV, renderRequest) {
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
            slabData = sampled
            renderer.submitSlab(sampled)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            glViewRef?.onPause()
        }
    }

    val previewImage = remember(previewBitmap) { previewBitmap?.asImageBitmap() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTokens.CanvasBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // 52dp One UI Top Bar: Filter Menu | "Grain microscope" | Done
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.TopBarHeight)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OneUiIconButton(
                iconRes = R.drawable.ic_agx_manual_controls,
                contentDescription = "Microscope filters",
                active = showFilterMenu,
                onClick = { showFilterMenu = !showFilterMenu }
            )
            Text(
                text = "Grain microscope",
                style = OneUiTokens.TitleStyle,
                color = OneUiTokens.TextPrimary
            )
            OneUiPill(
                label = "Done",
                selected = true,
                onClick = onDone,
                height = 34.dp,
                horizontalPadding = 14.dp
            )
        }

        // Photo | Grain Segmented Toggle right below top bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            OneUiSegmentedPill(
                options = listOf(
                    MicroscopeTopMode.PHOTO to "Photo",
                    MicroscopeTopMode.GRAIN to "Grain"
                ),
                selected = topMode,
                onSelect = { topMode = it },
                height = 34.dp
            )
        }

        // Main Interactive 3D Viewport / Optical Photo Zoom Viewport
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(OneUiTokens.CanvasBlack)
                .clipToBounds()
                .pointerInput(topMode) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (abs(zoom - 1f) > 0.002f) {
                            zoomMagnification = (zoomMagnification * zoom).coerceIn(100f, 800f)
                        }
                        if (topMode == MicroscopeTopMode.GRAIN && (abs(pan.x) > 0.2f || abs(pan.y) > 0.2f)) {
                            if (cameraView != MicroscopeCameraView.FREE_3D) {
                                cameraView = MicroscopeCameraView.FREE_3D
                            }
                            renderer.dragOrbit(pan.x, pan.y)
                        }
                    }
                }
        ) {
            if (topMode == MicroscopeTopMode.GRAIN) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                            setRenderer(renderer)
                            setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY)
                            glViewRef = this
                        }
                    }
                )
            } else {
                // Optical Photo Mode zoomed cleanly onto the inspected (sampleU, sampleV) patch
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    if (previewImage != null) {
                        val photoZoom = (zoomMagnification / 70f).coerceIn(1.5f, 12f)
                        Image(
                            bitmap = previewImage,
                            contentDescription = "Magnified photo patch",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = photoZoom
                                    scaleY = photoZoom
                                    translationX = (0.5f - sampleU) * size.width * photoZoom
                                    translationY = (0.5f - sampleV) * size.height * photoZoom
                                }
                        )
                    } else {
                        Text(
                            text = "No preview frame loaded",
                            style = OneUiTokens.PillStyle,
                            color = OneUiTokens.TextSecondary
                        )
                    }
                    // Center 60x60 um patch indicator
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .border(1.5.dp, Color(0xFFFF4D5A), OneUiTokens.ThumbShape)
                    )
                }
            }

            // Top-Left Compact HUD Legend (Zoom, View, 3-layer Z-depth key, live crystal telemetry)
            MicroscopeHudLegend(
                zoomMagnification = zoomMagnification,
                cameraView = cameraView,
                showNegative = showNegative,
                isMonochrome = renderRequest.stock.isMonochrome,
                slab = slabData,
                fps = liveFps,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
            )

            // One UI Floating Popover Filter Menu (from top-left filter button)
            androidx.compose.animation.AnimatedVisibility(
                visible = showFilterMenu,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 12.dp, top = 8.dp)
            ) {
                MicroscopeFilterPopover(
                    renderMode = renderMode,
                    cameraView = cameraView,
                    layerFilter = layerFilter,
                    showNegative = showNegative,
                    showUnexposed = showUnexposed,
                    isMonochrome = renderRequest.stock.isMonochrome,
                    onSelectRenderMode = { renderMode = it },
                    onSelectCameraView = {
                        cameraView = it
                        renderer.selectCameraView(it)
                    },
                    onSelectLayerFilter = { layerFilter = it },
                    onToggleNegative = { showNegative = it },
                    onToggleUnexposed = { showUnexposed = it },
                    onDismiss = { showFilterMenu = false }
                )
            }

            // Bottom-Left Dynamic 10 um Physical Scale Bar
            val barWidthDp = with(density) { scaleBar10UmPx.toDp() }.coerceIn(26.dp, 160.dp)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "10 µm",
                    style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = OneUiTokens.TextPrimary
                )
                Canvas(modifier = Modifier.width(barWidthDp).height(8.dp)) {
                    val stroke = 2.dp.toPx()
                    val midY = size.height * 0.5f
                    drawLine(Color.White, Offset(0f, midY), Offset(size.width, midY), stroke)
                    drawLine(Color.White, Offset(0f, 0f), Offset(0f, size.height), stroke)
                    drawLine(Color.White, Offset(size.width, 0f), Offset(size.width, size.height), stroke)
                }
            }

            // Bottom-Center Magnification (- / +) Controls
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .clip(OneUiTokens.PillShape)
                    .background(OneUiTokens.TraySurface.copy(alpha = 0.88f))
                    .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_zoom_out,
                    contentDescription = "Zoom out",
                    onClick = { zoomMagnification = (zoomMagnification / 1.28f).coerceIn(100f, 800f) },
                    iconSize = 20.dp
                )
                Text(
                    text = "${zoomMagnification.roundToInt()}×",
                    style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = OneUiTokens.TextPrimary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_zoom_in,
                    contentDescription = "Zoom in",
                    onClick = { zoomMagnification = (zoomMagnification * 1.28f).coerceIn(100f, 800f) },
                    iconSize = 20.dp
                )
            }

            // Bottom-Right Full-Frame Crosshair Minimap (tap or drag to live-resample slab!)
            FullFrameCrosshairMinimap(
                previewImage = previewImage,
                sampleU = sampleU,
                sampleV = sampleV,
                onUpdateSampleUv = { u, v ->
                    sampleU = u.coerceIn(0.02f, 0.98f)
                    sampleV = v.coerceIn(0.02f, 0.98f)
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp, bottom = 14.dp)
            )
        }
    }
}

@Composable
private fun MicroscopeHudLegend(
    zoomMagnification: Float,
    cameraView: MicroscopeCameraView,
    showNegative: Boolean,
    isMonochrome: Boolean,
    slab: MicroscopeSlabData?,
    fps: Float,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(OneUiTokens.CardShape)
            .background(OneUiTokens.CanvasBlack.copy(alpha = 0.68f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.CardShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = "Zoom ${zoomMagnification.roundToInt()}× · ${cameraView.label} · ${fps.roundToInt()} fps",
            style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
            color = OneUiTokens.TextPrimary
        )

        if (isMonochrome) {
            LegendDotRow(
                color = Color(0xFFD4D4D8),
                label = "Silver halide · 0–11 µm"
            )
        } else {
            val blueCol = if (showNegative) OneUiTokens.YellowFilter else Color(0xFF4F8BFF)
            val greenCol = if (showNegative) OneUiTokens.MagentaFilter else Color(0xFF34D399)
            val redCol = if (showNegative) OneUiTokens.CyanFilter else Color(0xFFFF4D5A)
            LegendDotRow(blueCol, if (showNegative) "Yellow (Blue) · 8–11 µm" else "Blue · lens 8–11 µm")
            LegendDotRow(greenCol, if (showNegative) "Magenta (Green) · 4–7 µm" else "Green · mid 4–7 µm")
            LegendDotRow(redCol, if (showNegative) "Cyan (Red) · 0–3 µm" else "Red · base 0–3 µm")
        }

        if (slab != null && slab.ok) {
            val countK = slab.crystalCount / 1000f
            val expPct = if (slab.totalCrystals > 0) {
                (slab.exposedCount * 100f / slab.totalCrystals).roundToInt()
            } else {
                0
            }
            Text(
                text = "${"%.1f".format(countK)}k crystals · $expPct% dev · ${"%.1f".format(slab.gpuMs)} ms",
                style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 10.sp),
                color = OneUiTokens.TextSecondary
            )
        }
    }
}

@Composable
private fun LegendDotRow(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 10.sp),
            color = OneUiTokens.TextSecondary
        )
    }
}

@Composable
private fun MicroscopeFilterPopover(
    renderMode: MicroscopeRenderMode,
    cameraView: MicroscopeCameraView,
    layerFilter: MicroscopeLayerFilter,
    showNegative: Boolean,
    showUnexposed: Boolean,
    isMonochrome: Boolean,
    onSelectRenderMode: (MicroscopeRenderMode) -> Unit,
    onSelectCameraView: (MicroscopeCameraView) -> Unit,
    onSelectLayerFilter: (MicroscopeLayerFilter) -> Unit,
    onToggleNegative: (Boolean) -> Unit,
    onToggleUnexposed: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(276.dp)
            .clip(OneUiTokens.TrayShape)
            .background(OneUiTokens.TraySurface.copy(alpha = 0.96f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.TrayShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Emulsion Inspector",
                style = OneUiTokens.ReadoutStyle,
                color = OneUiTokens.TextPrimary
            )
            Text(
                text = "Close",
                style = OneUiTokens.BarLabelStyle.copy(fontWeight = FontWeight.SemiBold),
                color = OneUiTokens.SamsungBlue,
                modifier = Modifier
                    .clickable(onClick = onDismiss)
                    .padding(4.dp)
            )
        }

        // Render Mode: Dye clouds | Crystals
        Text("Render Mode", style = OneUiTokens.BarLabelStyle, color = OneUiTokens.TextSecondary)
        OneUiSegmentedPill(
            options = listOf(
                MicroscopeRenderMode.DYE_CLOUDS to "Dye clouds",
                MicroscopeRenderMode.CRYSTALS to "Crystals"
            ),
            selected = renderMode,
            onSelect = onSelectRenderMode,
            useBlueAccent = true,
            height = 32.dp
        )

        // Camera Views: 3D | Top | Side | Orbit
        Text("Camera View", style = OneUiTokens.BarLabelStyle, color = OneUiTokens.TextSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                MicroscopeCameraView.FREE_3D to R.drawable.ic_agx_cube_3d,
                MicroscopeCameraView.TOP to R.drawable.ic_agx_view_top,
                MicroscopeCameraView.SIDE to R.drawable.ic_agx_view_side,
                MicroscopeCameraView.ORBIT to R.drawable.ic_agx_orbit
            ).forEach { (view, icon) ->
                OneUiPill(
                    label = view.label,
                    selected = cameraView == view,
                    onClick = { onSelectCameraView(view) },
                    iconRes = icon,
                    useBlueAccent = true,
                    height = 30.dp,
                    horizontalPadding = 8.dp
                )
            }
        }

        if (!isMonochrome) {
            Text("Emulsion Layers", style = OneUiTokens.BarLabelStyle, color = OneUiTokens.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    MicroscopeLayerFilter.ALL to "All",
                    MicroscopeLayerFilter.RED to "Red",
                    MicroscopeLayerFilter.GREEN to "Green",
                    MicroscopeLayerFilter.BLUE to "Blue"
                ).forEach { (filter, label) ->
                    OneUiPill(
                        label = label,
                        selected = layerFilter == filter,
                        onClick = { onSelectLayerFilter(filter) },
                        height = 30.dp,
                        horizontalPadding = 9.dp
                    )
                }
            }
        }

        HorizontalDivider(color = OneUiTokens.Hairline)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Show negative (C/M/Y)", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
            Switch(
                checked = showNegative,
                onCheckedChange = onToggleNegative,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = OneUiTokens.SamsungBlue,
                    checkedThumbColor = OneUiTokens.TextPrimary
                )
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Unexposed crystals", style = OneUiTokens.PillStyle, color = OneUiTokens.TextPrimary)
            Switch(
                checked = showUnexposed,
                onCheckedChange = onToggleUnexposed,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = OneUiTokens.SamsungBlue,
                    checkedThumbColor = OneUiTokens.TextPrimary
                )
            )
        }
    }
}

@Composable
private fun FullFrameCrosshairMinimap(
    previewImage: androidx.compose.ui.graphics.ImageBitmap?,
    sampleU: Float,
    sampleV: Float,
    onUpdateSampleUv: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(104.dp)
            .clip(OneUiTokens.ThumbShape)
            .background(OneUiTokens.TraySurface.copy(alpha = 0.88f))
            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.ThumbShape)
            .padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Full frame",
            style = OneUiTokens.BarLabelStyle.copy(fontSize = 10.sp),
            color = OneUiTokens.TextSecondary
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(OneUiTokens.ThumbShape)
                .background(OneUiTokens.CanvasBlack)
                .pointerInput(Unit) {
                    detectTapGestures { pos ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        onUpdateSampleUv(pos.x / w, pos.y / h)
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        onUpdateSampleUv(change.position.x / w, change.position.y / h)
                    }
                }
        ) {
            if (previewImage != null) {
                Image(
                    bitmap = previewImage,
                    contentDescription = "Full frame minimap",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * sampleU.coerceIn(0f, 1f)
                val cy = size.height * sampleV.coerceIn(0f, 1f)
                val crossColor = Color(0xFFFF3B4E)
                val stroke = 1.25.dp.toPx()
                drawLine(crossColor, Offset(cx, 0f), Offset(cx, size.height), stroke)
                drawLine(crossColor, Offset(0f, cy), Offset(size.width, cy), stroke)
                drawCircle(crossColor, radius = 3.dp.toPx(), center = Offset(cx, cy))
            }
        }
    }
}
