package com.agxdarkroom.ui.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraManager
import android.opengl.GLSurfaceView
import android.view.Surface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.R
import com.agxdarkroom.camera.Camera2RawController
import com.agxdarkroom.camera.CameraOrientationCalculator
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.camera.ViewfinderGlRenderer
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiRulerDial
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.OneUiToolTray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

private enum class CameraDrawerMode { NONE, EXPOSURE, MANUAL_3A }

@Composable
fun CameraViewfinderScreen(
    hasCameraPermission: Boolean,
    onRequestCameraPermission: () -> Unit,
    onOpenFilmRoll: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    val latestNegative by app.vaultRepository.observeLatestNegative().collectAsState(initial = null)

    var lenses by remember { mutableStateOf<List<VerifiedRawLens>>(emptyList()) }
    var selectedLens by remember { mutableStateOf<VerifiedRawLens?>(null) }
    var cropFactor by remember { mutableFloatStateOf(FocalLengthPreset.DEFAULT_35MM_CROP) }
    var activeStock by remember { mutableStateOf(app.preferences.activeStock) }
    var activeDrawer by remember { mutableStateOf(CameraDrawerMode.NONE) }
    var manual3A by remember { mutableStateOf(Manual3AConfig()) }
    var focusPeakingOn by remember { mutableStateOf(false) }
    var gridOverlayOn by remember { mutableStateOf(true) }
    var shutterExp by remember { mutableFloatStateOf(-6f) } // 1/64s default

    var captureToast by remember { mutableStateOf<String?>(null) }
    var focusReticle by remember { mutableStateOf<Offset?>(null) }
    var shutterFlash by remember { mutableStateOf(false) }
    var shutterPressed by remember { mutableStateOf(false) }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var previewSurface by remember { mutableStateOf<Surface?>(null) }

    val renderer = remember {
        ViewfinderGlRenderer(
            onSurfaceReady = { surface -> previewSurface = surface },
            onFrameAvailableCallback = { glViewRef?.requestRender() }
        )
    }

    val controller = remember {
        Camera2RawController(
            context = context,
            onRawCaptured = { capture ->
                val activeCrop = cropFactor
                val currentLens = selectedLens
                val capturedStock = activeStock
                scope.launch(Dispatchers.IO) {
                    app.vaultRepository.recordCapturedNegative(
                        capture = capture,
                        stock = capturedStock,
                        cropFactor = activeCrop
                    )
                    withContext(Dispatchers.Main) {
                        val baseEquiv = currentLens?.focalLength35mmEquiv ?: FocalLengthPreset.BASE_MAIN_EQUIV_MM
                        val focalTag = if (currentLens?.label == "1x") {
                            FocalLengthPreset.formatEquivMm(activeCrop, baseEquiv)
                        } else {
                            currentLens?.label ?: "${"%.1f".format(activeCrop)}×"
                        }
                        captureToast = "Film Roll · $focalTag · ${capturedStock.shortName}"
                        delay(2200)
                        captureToast = null
                    }
                }
            },
            onError = { err ->
                scope.launch {
                    captureToast = err
                    delay(3000)
                    captureToast = null
                }
            },
            onPreviewGeometryChanged = { w, h, orient ->
                renderer.setPreviewGeometry(w, h, orient)
                glViewRef?.requestRender()
            }
        )
    }

    // Smooth orientation counter-rotation without tearing down Camera2 or GLSurfaceView
    val deviceOrientation by controller.deviceOrientationDegrees.collectAsState()
    val targetRotation = CameraOrientationCalculator.uiIconRotationDegrees(deviceOrientation)
    val iconRotation by animateFloatAsState(
        targetValue = targetRotation,
        animationSpec = tween(durationMillis = 220),
        label = "cameraUiRotation"
    )
    val shutterScale by animateFloatAsState(
        targetValue = if (shutterPressed) 0.88f else 1.0f,
        animationSpec = tween(durationMillis = 90),
        label = "shutterScale"
    )

    // Decode latest Film Roll thumbnail off the UI thread for the 48dp circular Film Roll button
    val latestThumbPath = latestNegative?.positiveThumbPath
        ?: latestNegative?.negativeThumbPath
        ?: latestNegative?.thumbnailPath
    val latestThumbBitmap by produceState<Bitmap?>(initialValue = null, latestThumbPath) {
        value = withContext(Dispatchers.IO) {
            if (latestThumbPath.isNullOrBlank()) null
            else {
                val f = File(latestThumbPath)
                if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
            }
        }
    }

    // Discover strict RAW-only lenses dynamically
    LaunchedEffect(hasCameraPermission) {
        if (hasCameraPermission) {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val found = RawLensDiscovery.discoverVerifiedRawLenses(cm)
            lenses = found
            if (selectedLens == null) {
                selectedLens = found.firstOrNull { it.label == "1x" } ?: found.firstOrNull()
            }
        }
    }

    // Open Camera2 when permission + lens + GL SurfaceTexture are ready
    LaunchedEffect(hasCameraPermission, selectedLens, previewSurface) {
        val lens = selectedLens
        val surf = previewSurface
        if (hasCameraPermission && lens != null && surf != null) {
            cropFactor = lens.default35mmCropFactor
            controller.openLens(lens, surf)
        }
    }

    LaunchedEffect(cropFactor) {
        renderer.digitalZoomFactor = cropFactor
        glViewRef?.requestRender()
    }

    // Auto-bake 33x33x33 3D LUT directly from Vulkan Pass 3A+4 (~1 ms on stock switch)
    LaunchedEffect(activeStock) {
        app.preferences.activeStock = activeStock
        val lut = withContext(Dispatchers.IO) {
            app.pipelineManager.bakeViewfinderLut3D(activeStock, 0f)
        }
        renderer.updateBakedLut3D(lut)
        glViewRef?.requestRender()
    }

    LaunchedEffect(manual3A) {
        controller.updateManual3A(manual3A)
    }

    LaunchedEffect(focusPeakingOn, manual3A.manualFocusEnabled) {
        renderer.focusPeakingEnabled = focusPeakingOn && manual3A.manualFocusEnabled
        glViewRef?.requestRender()
    }

    DisposableEffect(Unit) {
        onDispose {
            controller.release()
            renderer.release()
        }
    }

    val rearLenses = remember(lenses) { lenses.filter { it.facing == LensFacing.BACK } }
    val frontLens = remember(lenses) { lenses.firstOrNull { it.facing == LensFacing.FRONT } }
    val canFlipCamera = frontLens != null && rearLenses.isNotEmpty()
    val baseEquiv35mm = selectedLens?.focalLength35mmEquiv ?: FocalLengthPreset.BASE_MAIN_EQUIV_MM

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTokens.CanvasBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Minimal 52dp Samsung One UI Camera Top Bar (zero Auto-Develop toggles)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.TopBarHeight)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_grid,
                    contentDescription = "Rule of thirds grid",
                    active = gridOverlayOn,
                    rotationDegrees = iconRotation,
                    onClick = { gridOverlayOn = !gridOverlayOn }
                )
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_exposure,
                    contentDescription = "Exposure compensation",
                    active = activeDrawer == CameraDrawerMode.EXPOSURE || manual3A.evCompSteps != 0,
                    rotationDegrees = iconRotation,
                    onClick = {
                        activeDrawer = if (activeDrawer == CameraDrawerMode.EXPOSURE) {
                            CameraDrawerMode.NONE
                        } else {
                            CameraDrawerMode.EXPOSURE
                        }
                    }
                )
            }

            // Live focal + stock badge (rotates cleanly on landscape hold)
            Box(
                modifier = Modifier
                    .clip(OneUiTokens.PillShape)
                    .background(OneUiTokens.TraySurface)
                    .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                val focalDisplay = if (selectedLens?.label == "1x") {
                    FocalLengthPreset.formatEquivMm(cropFactor, baseEquiv35mm)
                } else {
                    selectedLens?.label ?: "RAW"
                }
                Text(
                    text = "${activeStock.shortName} · $focalDisplay",
                    style = OneUiTokens.TabularCaptionStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = OneUiTokens.TextPrimary
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_focus_peaking,
                    contentDescription = "Focus peaking",
                    active = focusPeakingOn && manual3A.manualFocusEnabled,
                    rotationDegrees = iconRotation,
                    onClick = {
                        if (!manual3A.manualFocusEnabled) {
                            manual3A = manual3A.copy(manualFocusEnabled = true)
                            focusPeakingOn = true
                        } else {
                            focusPeakingOn = !focusPeakingOn
                        }
                    }
                )
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_manual_controls,
                    contentDescription = "Manual 3A controls",
                    active = activeDrawer == CameraDrawerMode.MANUAL_3A ||
                        manual3A.manualExposureEnabled || manual3A.manualFocusEnabled,
                    rotationDegrees = iconRotation,
                    onClick = {
                        activeDrawer = if (activeDrawer == CameraDrawerMode.MANUAL_3A) {
                            CameraDrawerMode.NONE
                        } else {
                            CameraDrawerMode.MANUAL_3A
                        }
                    }
                )
            }
        }

        // Live 30fps OpenGL ES 3.0 Viewfinder Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .aspectRatio(3f / 4f)
                .clipToBounds()
                .background(OneUiTokens.CanvasBlack)
                .pointerInput(hasCameraPermission) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (!hasCameraPermission) return@detectTransformGestures
                        if (abs(zoom - 1f) > 0.002f) {
                            cropFactor = (cropFactor * zoom).coerceIn(1.0f, 3.0f)
                        }
                    }
                }
                .pointerInput(hasCameraPermission) {
                    detectTapGestures { offset ->
                        if (!hasCameraPermission) {
                            onRequestCameraPermission()
                            return@detectTapGestures
                        }
                        val previewPt = renderer.mapTapToPreviewNorm(
                            tapX = offset.x,
                            tapY = offset.y,
                            viewW = size.width,
                            viewH = size.height
                        ) ?: return@detectTapGestures
                        focusReticle = offset
                        controller.triggerTapToFocusAndMeter(previewPt.x, previewPt.y)
                        scope.launch {
                            delay(1200)
                            focusReticle = null
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (hasCameraPermission) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            setRenderer(renderer)
                            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                            glViewRef = this
                        }
                    }
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = "Camera permission required for RAW capture",
                        style = OneUiTokens.PillStyle,
                        color = OneUiTokens.TextSecondary
                    )
                    OneUiPill(
                        label = "Allow Camera",
                        selected = true,
                        onClick = onRequestCameraPermission,
                        useBlueAccent = true
                    )
                }
            }

            // Subtle Samsung Camera 3x3 Rule-of-Thirds Grid Overlay
            if (hasCameraPermission && gridOverlayOn) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val lineColor = Color.White.copy(alpha = 0.20f)
                    val strokeW = 0.75.dp.toPx()
                    drawLine(lineColor, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), strokeW)
                    drawLine(lineColor, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), strokeW)
                    drawLine(lineColor, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), strokeW)
                    drawLine(lineColor, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), strokeW)
                }
            }

            // Tap-to-focus / meter One UI circular reticle
            val reticle = focusReticle
            if (reticle != null) {
                val halfPx = with(LocalDensity.current) { 30.dp.toPx() }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset {
                            IntOffset(
                                (reticle.x - halfPx).roundToInt(),
                                (reticle.y - halfPx).roundToInt()
                            )
                        }
                        .size(60.dp)
                        .border(1.75.dp, OneUiTokens.FilmAmber, CircleShape)
                )
            }

            // Brief tactile shutter flash
            if (shutterFlash) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(OneUiTokens.CanvasBlack.copy(alpha = 0.72f))
                )
            }

            // Floating capture confirmation pill
            androidx.compose.animation.AnimatedVisibility(
                visible = !captureToast.isNullOrBlank(),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
            ) {
                captureToast?.let { msg ->
                    Box(
                        modifier = Modifier
                            .clip(OneUiTokens.PillShape)
                            .background(OneUiTokens.TraySurface.copy(alpha = 0.9f))
                            .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = msg,
                            style = OneUiTokens.TabularCaptionStyle,
                            color = OneUiTokens.TextPrimary
                        )
                    }
                }
            }

            // Exposure / Manual 3A trays overlay the bottom of the 3:4 preview (ONE open at a time)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
            // Collapsible One UI Exposure / Manual 3A Tray (only ONE open at a time)
            OneUiToolTray(
                visible = activeDrawer == CameraDrawerMode.EXPOSURE,
                minHeight = 90.dp
            ) {
                OneUiRulerDial(
                    label = "Exposure Compensation",
                    value = manual3A.evCompSteps / 10.0f,
                    valueRange = -2.0f..2.0f,
                    step = 0.1f,
                    defaultValue = 0.0f,
                    onValueChange = { ev ->
                        manual3A = manual3A.copy(
                            manualExposureEnabled = false,
                            evCompSteps = (ev * 10f).roundToInt().coerceIn(-20, 20)
                        )
                    },
                    valueFormatter = { "%+.1f EV".format(it) }
                )
            }

            OneUiToolTray(
                visible = activeDrawer == CameraDrawerMode.MANUAL_3A,
                minHeight = 128.dp
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OneUiPill(
                                label = "AE Lock",
                                selected = manual3A.aeLocked,
                                onClick = { manual3A = manual3A.copy(aeLocked = !manual3A.aeLocked) },
                                useBlueAccent = true,
                                height = 30.dp
                            )
                            OneUiPill(
                                label = "AWB Lock",
                                selected = manual3A.awbLocked,
                                onClick = { manual3A = manual3A.copy(awbLocked = !manual3A.awbLocked) },
                                useBlueAccent = true,
                                height = 30.dp
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Manual", style = OneUiTokens.BarLabelStyle, color = OneUiTokens.TextSecondary)
                            Switch(
                                checked = manual3A.manualExposureEnabled,
                                onCheckedChange = { manual3A = manual3A.copy(manualExposureEnabled = it) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = OneUiTokens.SamsungBlue,
                                    checkedThumbColor = OneUiTokens.TextPrimary
                                )
                            )
                        }
                    }

                    if (manual3A.manualExposureEnabled) {
                        OneUiRulerDial(
                            label = "Shutter Speed",
                            value = shutterExp,
                            valueRange = -12f..-1f,
                            step = 0.5f,
                            defaultValue = -6f,
                            onValueChange = { exp ->
                                shutterExp = exp
                                manual3A = manual3A.copy(
                                    shutterTimeNs = (2.0.pow(exp.toDouble()) * 1_000_000_000.0).toLong()
                                )
                            },
                            valueFormatter = { exp ->
                                val denom = (1.0 / 2.0.pow(exp.toDouble())).roundToInt().coerceAtLeast(1)
                                "1/${denom}s"
                            }
                        )
                        val isoMin = (selectedLens?.isoMin ?: 50).toFloat()
                        val isoMax = (selectedLens?.isoMax ?: 3200).toFloat()
                        OneUiRulerDial(
                            label = "Analog ISO",
                            value = manual3A.analogIso.toFloat().coerceIn(isoMin, isoMax),
                            valueRange = isoMin..isoMax,
                            step = 50f,
                            defaultValue = 200f.coerceIn(isoMin, isoMax),
                            onValueChange = { manual3A = manual3A.copy(analogIso = it.roundToInt()) },
                            valueFormatter = { "ISO ${it.roundToInt()}" }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Manual Focus + Sobel Peaking",
                            style = OneUiTokens.PillStyle,
                            color = OneUiTokens.TextPrimary
                        )
                        Switch(
                            checked = manual3A.manualFocusEnabled,
                            onCheckedChange = { enabled ->
                                manual3A = manual3A.copy(manualFocusEnabled = enabled)
                                if (enabled) focusPeakingOn = true
                            },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = OneUiTokens.SamsungBlue,
                                checkedThumbColor = OneUiTokens.TextPrimary
                            )
                        )
                    }
                    if (manual3A.manualFocusEnabled) {
                        val maxDiopters = (selectedLens?.minFocusDistance ?: 10f).coerceAtLeast(1f)
                        OneUiRulerDial(
                            label = "Focus Distance (0 = ∞)",
                            value = manual3A.focusDistanceDiopters.coerceIn(0f, maxDiopters),
                            valueRange = 0f..maxDiopters,
                            step = 0.25f,
                            defaultValue = 0f,
                            onValueChange = { manual3A = manual3A.copy(focusDistanceDiopters = it) },
                            valueFormatter = { "${"%.2f".format(it)} D" }
                        )
                    }
                }
            }
            }
        }

        // 40dp circular One UI focal chips (0.6x · 23 · 28 · 35 · 50) below the 3:4 preview
        val ultrawideLens = rearLenses.firstOrNull { it.label == "0.6x" }
        val mainRearLens = rearLenses.firstOrNull { it.label == "1x" }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            if (selectedLens?.facing != LensFacing.FRONT) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (ultrawideLens != null) {
                        val isUwSelected = selectedLens?.stableKey == ultrawideLens.stableKey
                        FocalPillItem(
                            label = "0.6×",
                            selected = isUwSelected,
                            rotationDegrees = iconRotation,
                            onClick = { selectedLens = ultrawideLens }
                        )
                    }

                    val mainBaseEquiv = mainRearLens?.focalLength35mmEquiv ?: baseEquiv35mm
                    FocalLengthPreset.entries.forEach { preset ->
                        val targetCrop = preset.cropFactorFor(mainBaseEquiv)
                        val isSelected = selectedLens?.label == "1x" && abs(cropFactor - targetCrop) < 0.08f
                        FocalPillItem(
                            label = preset.labelFor(mainBaseEquiv).removeSuffix("mm"),
                            selected = isSelected,
                            rotationDegrees = iconRotation,
                            onClick = {
                                if (mainRearLens != null && selectedLens?.stableKey != mainRearLens.stableKey) {
                                    selectedLens = mainRearLens
                                }
                                cropFactor = targetCrop
                            }
                        )
                    }
                }
            }
        }

        // Bottom Samsung One UI Camera Deck: Film Stock Strip + Native Shutter Row
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(OneUiTokens.CanvasBlack)
                .padding(top = 8.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Compact Film Stock Strip (auto-bakes 33^3 LUT in ~1 ms)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = OneUiTokens.SidePadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilmStock.entries.forEach { stock ->
                    OneUiPill(
                        label = stock.shortName,
                        selected = stock == activeStock,
                        onClick = { activeStock = stock },
                        height = 32.dp
                    )
                }
            }

            // Native Samsung Camera Shutter Bar: [48dp Film Roll Thumb] — [76dp/62dp Shutter] — [48dp Flip]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: 48dp circular Film Roll thumbnail
                Box(
                    modifier = Modifier
                        .size(OneUiTokens.CameraSideActionSize)
                        .clip(CircleShape)
                        .background(OneUiTokens.ChipInactive)
                        .border(1.5.dp, OneUiTokens.Hairline, CircleShape)
                        .clickable(onClick = onOpenFilmRoll),
                    contentAlignment = Alignment.Center
                ) {
                    val thumb = latestThumbBitmap
                    if (thumb != null) {
                        Image(
                            bitmap = thumb.asImageBitmap(),
                            contentDescription = "Open Film Roll",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .rotate(iconRotation)
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_agx_film_roll),
                            contentDescription = "Open Film Roll",
                            tint = OneUiTokens.TextPrimary,
                            modifier = Modifier
                                .size(22.dp)
                                .rotate(iconRotation)
                        )
                    }
                }

                // Center: Tactile 76dp outer ring / 62dp inner white shutter button
                Box(
                    modifier = Modifier
                        .size(OneUiTokens.ShutterOuterSize)
                        .clip(CircleShape)
                        .border(3.5.dp, OneUiTokens.ChipActiveFill, CircleShape)
                        .clickable {
                            if (!hasCameraPermission) {
                                onRequestCameraPermission()
                            } else {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                shutterPressed = true
                                shutterFlash = true
                                controller.captureRawStill()
                                scope.launch {
                                    delay(110)
                                    shutterPressed = false
                                    shutterFlash = false
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(OneUiTokens.ShutterInnerSize)
                            .scale(shutterScale)
                            .clip(CircleShape)
                            .background(OneUiTokens.ChipActiveFill)
                    )
                }

                // Right: 48dp Camera Flip button (rear <-> front verified RAW lens)
                Box(
                    modifier = Modifier
                        .size(OneUiTokens.CameraSideActionSize)
                        .clip(CircleShape)
                        .background(OneUiTokens.ChipInactive)
                        .border(1.dp, OneUiTokens.Hairline, CircleShape)
                        .clickable(enabled = canFlipCamera) {
                            val current = selectedLens
                            selectedLens = if (current?.facing == LensFacing.FRONT) {
                                rearLenses.firstOrNull { it.label == "1x" } ?: rearLenses.firstOrNull()
                            } else {
                                frontLens
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_agx_flip_camera),
                        contentDescription = "Flip Camera",
                        tint = if (canFlipCamera) OneUiTokens.TextPrimary else OneUiTokens.TickMuted,
                        modifier = Modifier
                            .size(22.dp)
                            .rotate(iconRotation)
                    )
                }
            }
        }
    }
}

@Composable
private fun FocalPillItem(
    label: String,
    selected: Boolean,
    rotationDegrees: Float,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (selected) OneUiTokens.ChipActiveFill else OneUiTokens.ChipInactive)
            .border(
                width = if (selected) 0.dp else 1.dp,
                color = if (selected) Color.Transparent else OneUiTokens.Hairline,
                shape = CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = OneUiTokens.TabularCaptionStyle.copy(
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (selected) OneUiTokens.ChipActiveText else OneUiTokens.TextPrimary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.rotate(rotationDegrees)
        )
    }
}
