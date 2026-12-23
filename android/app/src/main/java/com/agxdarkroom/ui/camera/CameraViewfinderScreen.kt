package com.agxdarkroom.ui.camera

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.provider.Settings
import android.view.Surface
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.R
import com.agxdarkroom.camera.Camera2RawController
import com.agxdarkroom.camera.CameraOrientationCalculator
import com.agxdarkroom.camera.FlashMode
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.camera.ViewfinderGlRenderer
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.AboutAgxSheet
import com.agxdarkroom.ui.components.OneUiIconButton
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiRulerDial
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.OneUiToolTray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

private enum class CameraControlsTab(val label: String) {
    FILM("Film"),
    LENS("Lens"),
    PRO_3A("Pro 3A")
}

private enum class ProControlDial { EV, ISO, SPEED, FOCUS }

@Composable
fun CameraViewfinderScreen(
    hasCameraPermission: Boolean,
    permissionRequestCount: Int,
    onRequestCameraPermission: () -> Unit,
    onOpenFilmRoll: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val latestNegative by app.vaultRepository.observeLatestNegative().collectAsState(initial = null)

    var lenses by remember { mutableStateOf<List<VerifiedRawLens>>(emptyList()) }
    var selectedLens by remember { mutableStateOf<VerifiedRawLens?>(null) }
    var cropFactor by remember { mutableFloatStateOf(FocalLengthPreset.DEFAULT_35MM_CROP) }
    var pendingCropForLensSwitch by remember { mutableStateOf<Float?>(null) }

    // Persisted Film, Patent Lens, Optical Stop, Aspect Ratio, and Flash Mode
    var activeStock by remember { mutableStateOf(app.preferences.activeStock) }
    var activeLensPrefId by remember { mutableIntStateOf(app.preferences.activeLensProfileId) }
    var activeOpticalStopF by remember { mutableFloatStateOf(app.preferences.activeOpticalStopF) }
    var activeAspectRatio by remember { mutableStateOf(app.preferences.activeAspectRatio) }
    var activeFlashMode by remember { mutableStateOf(app.preferences.activeFlashMode) }

    // Clean collapsible Controls/Settings drawer opened by top-right button
    var controlsDrawerOpen by remember { mutableStateOf(false) }
    var controlsTab by remember { mutableStateOf(CameraControlsTab.FILM) }
    var activeProDial by remember { mutableStateOf(ProControlDial.EV) }
    var manual3A by remember { mutableStateOf(Manual3AConfig()) }
    var focusPeakingOn by remember { mutableStateOf(false) }
    var gridOverlayOn by remember { mutableStateOf(true) }
    var shutterExp by remember { mutableFloatStateOf(-6f) } // 1/64s default
    var showAboutSheet by remember { mutableStateOf(false) }

    var captureToast by remember { mutableStateOf<String?>(null) }
    var focusReticle by remember { mutableStateOf<Offset?>(null) }
    var shutterFlash by remember { mutableStateOf(false) }
    var shutterPressed by remember { mutableStateOf(false) }
    var isLifecycleResumed by remember { mutableStateOf(true) }

    var toastJob by remember { mutableStateOf<Job?>(null) }
    var reticleJob by remember { mutableStateOf<Job?>(null) }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var previewSurface by remember { mutableStateOf<Surface?>(null) }

    fun showToast(msg: String, durationMs: Long = 2200L) {
        toastJob?.cancel()
        toastJob = scope.launch {
            captureToast = msg
            delay(durationMs)
            captureToast = null
        }
    }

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
                val resolvedPatentLens = LensProfile.resolveForStock(activeLensPrefId, capturedStock.id)
                val stopF = activeOpticalStopF.coerceIn(
                    if (resolvedPatentLens == LensProfile.NATIVE_OFF) 1.4f else resolvedPatentLens.minFNumber,
                    8.0f
                )
                val aspectId = activeAspectRatio.id
                scope.launch(Dispatchers.IO) {
                    app.vaultRepository.recordCapturedNegative(
                        capture = capture,
                        stock = capturedStock,
                        cropFactor = activeCrop,
                        lensProfileId = resolvedPatentLens.id,
                        opticalStopF = stopF,
                        aspectRatioMode = aspectId
                    )
                    withContext(Dispatchers.Main) {
                        val baseEquiv = currentLens?.focalLength35mmEquiv ?: FocalLengthPreset.BASE_MAIN_EQUIV_MM
                        val focalTag = if (currentLens?.label == "1x") {
                            FocalLengthPreset.formatEquivMm(activeCrop, baseEquiv)
                        } else {
                            currentLens?.label ?: "${"%.1f".format(activeCrop)}×"
                        }
                        val lensTag = if (resolvedPatentLens != LensProfile.NATIVE_OFF) {
                            " · ${resolvedPatentLens.shortName}"
                        } else {
                            ""
                        }
                        showToast("Film Roll · $focalTag · ${capturedStock.shortName}$lensTag")
                    }
                }
            },
            onError = { err -> showToast(err, 3000L) },
            onPreviewGeometryChanged = { w, h, orient ->
                renderer.setPreviewGeometry(w, h, orient)
                glViewRef?.requestRender()
            }
        )
    }

    // Shortest-path continuous rotation (never spins 270 deg across 180 <-> -90)
    val deviceOrientation by controller.deviceOrientationDegrees.collectAsState()
    val isCaptureInProgress by controller.isCaptureInProgress.collectAsState()
    val isFlashPrecaptureActive by controller.isFlashPrecaptureActive.collectAsState()
    var accumulatedRotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(deviceOrientation) {
        val desired = CameraOrientationCalculator.uiIconRotationDegrees(deviceOrientation)
        var delta = (desired - accumulatedRotation) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        accumulatedRotation += delta
    }
    val iconRotation by animateFloatAsState(
        targetValue = accumulatedRotation,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
        label = "cameraUiRotation"
    )
    val shutterScale by animateFloatAsState(
        targetValue = if (shutterPressed) 0.88f else 1.0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
        label = "shutterScale"
    )

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    isLifecycleResumed = false
                    glViewRef?.onPause()
                    controller.stopOrientationListener()
                    controller.closeCamera()
                }
                Lifecycle.Event.ON_RESUME -> {
                    isLifecycleResumed = true
                    glViewRef?.onResume()
                    controller.startOrientationListener()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glViewRef?.onPause()
            controller.release()
            renderer.release()
        }
    }

    val latestThumbPath = latestNegative?.positiveThumbPath
        ?: latestNegative?.negativeThumbPath
        ?: latestNegative?.thumbnailPath
    val latestThumbStamp = remember(latestThumbPath, latestNegative?.id) {
        latestThumbPath?.let { p -> runCatching { File(p).lastModified() }.getOrDefault(0L) } ?: 0L
    }
    val latestThumbBitmap by produceState<Bitmap?>(initialValue = null, latestThumbPath, latestThumbStamp) {
        value = withContext(Dispatchers.IO) {
            if (latestThumbPath.isNullOrBlank()) null
            else decodeSampledBitmap(latestThumbPath, reqMaxEdge = 160)
        }
    }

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

    LaunchedEffect(hasCameraPermission, isLifecycleResumed, selectedLens, previewSurface) {
        val lens = selectedLens
        val surf = previewSurface
        if (hasCameraPermission && isLifecycleResumed && lens != null && surf != null) {
            val overrideCrop = pendingCropForLensSwitch
            pendingCropForLensSwitch = null
            cropFactor = overrideCrop ?: lens.default35mmCropFactor
            controller.openLens(lens, surf)
        }
    }

    LaunchedEffect(cropFactor) {
        renderer.digitalZoomFactor = cropFactor
        glViewRef?.requestRender()
    }

    LaunchedEffect(activeStock) {
        app.preferences.activeStock = activeStock
        val lut = withContext(Dispatchers.IO) {
            app.pipelineManager.bakeViewfinderLut3D(activeStock, 0f)
        }
        renderer.updateBakedLut3D(lut)
        glViewRef?.requestRender()
    }
    LaunchedEffect(activeLensPrefId) { app.preferences.activeLensProfileId = activeLensPrefId }
    LaunchedEffect(activeOpticalStopF) { app.preferences.activeOpticalStopF = activeOpticalStopF }
    LaunchedEffect(activeAspectRatio) { app.preferences.activeAspectRatio = activeAspectRatio }
    LaunchedEffect(activeFlashMode) { app.preferences.activeFlashMode = activeFlashMode }

    val hasFlashUnit = selectedLens?.hasFlashUnit == true
    val effectiveFlashMode = if (hasFlashUnit) activeFlashMode else FlashMode.OFF

    LaunchedEffect(manual3A, effectiveFlashMode) {
        controller.updateManual3A(manual3A.copy(flashMode = effectiveFlashMode))
    }

    LaunchedEffect(focusPeakingOn, manual3A.manualFocusEnabled) {
        renderer.focusPeakingEnabled = focusPeakingOn && manual3A.manualFocusEnabled
        glViewRef?.requestRender()
    }

    val rearLenses = remember(lenses) { lenses.filter { it.facing == LensFacing.BACK } }
    val frontLens = remember(lenses) { lenses.firstOrNull { it.facing == LensFacing.FRONT } }
    val canFlipCamera = frontLens != null && rearLenses.isNotEmpty()
    val baseEquiv35mm = selectedLens?.focalLength35mmEquiv ?: FocalLengthPreset.BASE_MAIN_EQUIV_MM
    val resolvedPatentLens = LensProfile.resolveForStock(activeLensPrefId, activeStock.id)

    val latestCrop by rememberUpdatedState(cropFactor)
    val latestDrawerOpen by rememberUpdatedState(controlsDrawerOpen)

    val hasActiveManualOverrides = manual3A.manualExposureEnabled ||
        manual3A.manualFocusEnabled ||
        manual3A.aeLocked ||
        manual3A.awbLocked ||
        manual3A.evCompSteps != 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTokens.CanvasBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Minimal 52dp Samsung Camera Top Bar (Left: Aspect Ratio + Flash · Right: Grid, Peaking, Controls)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OneUiTokens.TopBarHeight)
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left group: Aspect Ratio pill + Flash (OFF / AUTO / ON)
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(OneUiTokens.PillShape)
                        .background(OneUiTokens.ChipInactive)
                        .border(1.dp, OneUiTokens.Hairline, OneUiTokens.PillShape)
                        .clickable {
                            val all = AspectRatioPreset.entries
                            activeAspectRatio = all[(all.indexOf(activeAspectRatio) + 1) % all.size]
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = activeAspectRatio.label,
                        style = OneUiTokens.TabularCaptionStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = OneUiTokens.TextPrimary,
                        modifier = Modifier.rotate(iconRotation)
                    )
                }

                AnimatedVisibility(
                    visible = hasFlashUnit,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(150))
                ) {
                    val flashIconRes = when (activeFlashMode) {
                        FlashMode.OFF -> R.drawable.ic_agx_flash_off
                        FlashMode.AUTO -> R.drawable.ic_agx_flash_auto
                        FlashMode.ON -> R.drawable.ic_agx_flash_on
                    }
                    val flashTint = when (activeFlashMode) {
                        FlashMode.OFF -> OneUiTokens.TextSecondary
                        FlashMode.AUTO -> if (manual3A.manualExposureEnabled) {
                            OneUiTokens.TextSecondary.copy(alpha = 0.55f)
                        } else {
                            OneUiTokens.SamsungBlue
                        }
                        FlashMode.ON -> Color(0xFFFFCA28)
                    }
                    val flashDesc = when (activeFlashMode) {
                        FlashMode.OFF -> "Flash Off"
                        FlashMode.AUTO -> if (manual3A.manualExposureEnabled) {
                            "Flash Auto (Manual Exposure: Off)"
                        } else {
                            "Flash Auto"
                        }
                        FlashMode.ON -> "Flash On"
                    }
                    OneUiIconButton(
                        iconRes = flashIconRes,
                        contentDescription = flashDesc,
                        active = activeFlashMode != FlashMode.OFF,
                        activeTint = flashTint,
                        inactiveTint = OneUiTokens.TextSecondary,
                        rotationDegrees = iconRotation,
                        onClick = {
                            activeFlashMode = activeFlashMode.next(manual3A.manualExposureEnabled)
                        }
                    )
                }
            }

            // 2. Grid · 3. Focus Peaking · 4. Controls/Settings Drawer
            Row(verticalAlignment = Alignment.CenterVertically) {
                OneUiIconButton(
                    iconRes = R.drawable.ic_agx_grid,
                    contentDescription = "Rule of thirds grid",
                    active = gridOverlayOn,
                    rotationDegrees = iconRotation,
                    onClick = { gridOverlayOn = !gridOverlayOn }
                )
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
                    contentDescription = "Camera controls and settings",
                    active = controlsDrawerOpen || hasActiveManualOverrides,
                    rotationDegrees = iconRotation,
                    onClick = { controlsDrawerOpen = !controlsDrawerOpen }
                )
            }
        }

        // Top-Anchored 3:4 Live GLES3 Viewfinder (strictly clipped 1:1 to preview bounds!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .aspectRatio(3f / 4f)
                .clipToBounds()
                .background(OneUiTokens.CanvasBlack)
                .pointerInput(hasCameraPermission) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (!hasCameraPermission) return@detectTransformGestures
                        if (abs(zoom - 1f) > 0.002f) {
                            cropFactor = (latestCrop * zoom).coerceIn(1.0f, 3.0f)
                        }
                    }
                }
                .pointerInput(hasCameraPermission) {
                    detectTapGestures { offset ->
                        if (latestDrawerOpen) {
                            controlsDrawerOpen = false
                            return@detectTapGestures
                        }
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
                        if (manual3A.aeLocked) {
                            manual3A = manual3A.copy(aeLocked = false)
                        }
                        focusReticle = offset
                        controller.triggerTapToFocusAndMeter(previewPt.x, previewPt.y)
                        reticleJob?.cancel()
                        reticleJob = scope.launch {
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
                        text = "Camera permission required for 16-bit RAW capture",
                        style = OneUiTokens.PillStyle,
                        color = OneUiTokens.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OneUiPill(
                            label = "Allow Camera",
                            selected = true,
                            onClick = onRequestCameraPermission,
                            useBlueAccent = true
                        )
                        if (permissionRequestCount >= 1) {
                            OneUiPill(
                                label = "App Settings",
                                selected = false,
                                onClick = {
                                    val intent = Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null)
                                    )
                                    context.startActivity(intent)
                                }
                            )
                        }
                    }
                }
            }

            // Live Aspect Ratio Matte Guide + Rule-of-Thirds Grid strictly bounded inside 3:4
            if (hasCameraPermission) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val targetPortraitAspect = activeAspectRatio.ratioShort / activeAspectRatio.ratioLong
                    val currentAspect = w / h
                    var cropLeft = 0f
                    var cropTop = 0f
                    var cropW = w
                    var cropH = h
                    if (activeAspectRatio != AspectRatioPreset.NATIVE_4_3) {
                        if (targetPortraitAspect < currentAspect) {
                            cropW = h * targetPortraitAspect
                            cropLeft = (w - cropW) * 0.5f
                        } else {
                            cropH = w / targetPortraitAspect
                            cropTop = (h - cropH) * 0.5f
                        }
                        val matteColor = Color.Black.copy(alpha = 0.58f)
                        if (cropLeft > 1f) {
                            drawRect(matteColor, Offset(0f, 0f), Size(cropLeft, h))
                            drawRect(matteColor, Offset(cropLeft + cropW, 0f), Size(w - (cropLeft + cropW), h))
                        }
                        if (cropTop > 1f) {
                            drawRect(matteColor, Offset(0f, 0f), Size(w, cropTop))
                            drawRect(matteColor, Offset(0f, cropTop + cropH), Size(w, h - (cropTop + cropH)))
                        }
                    }

                    if (gridOverlayOn) {
                        val lineColor = Color.White.copy(alpha = 0.22f)
                        val strokeW = 0.75.dp.toPx()
                        drawLine(lineColor, Offset(cropLeft + cropW / 3f, cropTop), Offset(cropLeft + cropW / 3f, cropTop + cropH), strokeW)
                        drawLine(lineColor, Offset(cropLeft + cropW * 2f / 3f, cropTop), Offset(cropLeft + cropW * 2f / 3f, cropTop + cropH), strokeW)
                        drawLine(lineColor, Offset(cropLeft, cropTop + cropH / 3f), Offset(cropLeft + cropW, cropTop + cropH / 3f), strokeW)
                        drawLine(lineColor, Offset(cropLeft, cropTop + cropH * 2f / 3f), Offset(cropLeft + cropW, cropTop + cropH * 2f / 3f), strokeW)
                    }
                }
            }

            // Animated spring scale-in Tap-to-Focus reticle
            val reticle = focusReticle
            androidx.compose.animation.AnimatedVisibility(
                visible = reticle != null,
                enter = fadeIn(tween(100)) + scaleIn(initialScale = 1.25f, animationSpec = spring(dampingRatio = 0.75f)),
                exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.9f),
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                if (reticle != null) {
                    val halfPx = with(LocalDensity.current) { 30.dp.toPx() }
                    Box(
                        modifier = Modifier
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
            }

            // Smooth animated shutter flash
            androidx.compose.animation.AnimatedVisibility(
                visible = shutterFlash,
                enter = fadeIn(tween(40)),
                exit = fadeOut(tween(140))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(OneUiTokens.CanvasBlack.copy(alpha = 0.72f))
                )
            }

            // Floating capture confirmation pill
            androidx.compose.animation.AnimatedVisibility(
                visible = !captureToast.isNullOrBlank(),
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(200)),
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

            // Sleek Collapsible One UI Controls/Settings Drawer (Film, Patent Lens + Stop, Pro 3A, About)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                OneUiToolTray(
                    visible = controlsDrawerOpen,
                    minHeight = 124.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Drawer Section Tabs
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CameraControlsTab.entries.forEach { tab ->
                                OneUiPill(
                                    label = tab.label,
                                    selected = controlsTab == tab,
                                    onClick = { controlsTab = tab },
                                    useBlueAccent = true,
                                    height = 30.dp,
                                    horizontalPadding = 10.dp
                                )
                            }
                        }

                        HorizontalDivider(color = OneUiTokens.Hairline)

                        AnimatedContent(
                            targetState = controlsTab,
                            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
                            label = "cameraControlsDrawerTab"
                        ) { tab ->
                            when (tab) {
                                CameraControlsTab.FILM -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            FilmStock.entries.forEach { stock ->
                                                OneUiPill(
                                                    label = stock.shortName,
                                                    selected = stock == activeStock,
                                                    onClick = { activeStock = stock },
                                                    height = 34.dp
                                                )
                                            }
                                        }
                                        Text(
                                            text = "${activeStock.displayName} · ISO ${activeStock.iso} · Live 33³ LUT",
                                            style = OneUiTokens.BarLabelStyle,
                                            color = OneUiTokens.TextSecondary
                                        )
                                    }
                                }

                                CameraControlsTab.LENS -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OneUiPill(
                                                label = "Native Off",
                                                selected = activeLensPrefId == LensProfile.NATIVE_OFF.id,
                                                onClick = { activeLensPrefId = LensProfile.NATIVE_OFF.id },
                                                height = 32.dp
                                            )
                                            OneUiPill(
                                                label = "Auto-Pair",
                                                selected = activeLensPrefId == LensProfile.AUTO_PAIR_PREF_ID,
                                                onClick = { activeLensPrefId = LensProfile.AUTO_PAIR_PREF_ID },
                                                useBlueAccent = true,
                                                height = 32.dp
                                            )
                                            listOf(
                                                LensProfile.SUMMILUX_35,
                                                LensProfile.SUPER_SPEED_35,
                                                LensProfile.NIKKOR_O_35,
                                                LensProfile.BIOGON_35
                                            ).forEach { profile ->
                                                OneUiPill(
                                                    label = profile.shortName,
                                                    selected = activeLensPrefId == profile.id,
                                                    onClick = {
                                                        activeLensPrefId = profile.id
                                                        activeOpticalStopF = activeOpticalStopF.coerceAtLeast(profile.minFNumber)
                                                    },
                                                    height = 32.dp
                                                )
                                            }
                                        }
                                        if (resolvedPatentLens != LensProfile.NATIVE_OFF) {
                                            val minF = resolvedPatentLens.minFNumber
                                            OneUiRulerDial(
                                                label = "Optical Stop (${resolvedPatentLens.shortName})",
                                                value = activeOpticalStopF.coerceIn(minF, 8.0f),
                                                valueRange = minF..8.0f,
                                                step = 0.2f,
                                                defaultValue = minF.coerceAtLeast(2.0f),
                                                onValueChange = { activeOpticalStopF = it },
                                                valueFormatter = { "f/%.1f".format(it) },
                                                helperText = "Controls spherical glow, coma, flare & vignetting — no fake bokeh"
                                            )
                                        } else {
                                            Text(
                                                text = "Native phone optics · Select a classic 35mm lens to save into shot recipe",
                                                style = OneUiTokens.BarLabelStyle,
                                                color = OneUiTokens.TextSecondary
                                            )
                                        }
                                    }
                                }

                                CameraControlsTab.PRO_3A -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            val evLabel = if (manual3A.evCompSteps == 0) "EV" else "%+.1f".format(manual3A.evCompSteps / 10f)
                                            ProParamChip(
                                                label = evLabel,
                                                active = activeProDial == ProControlDial.EV,
                                                onClick = { activeProDial = ProControlDial.EV }
                                            )
                                            ProParamChip(
                                                label = if (manual3A.manualExposureEnabled) "ISO ${manual3A.analogIso}" else "ISO",
                                                active = activeProDial == ProControlDial.ISO,
                                                onClick = {
                                                    if (activeProDial == ProControlDial.ISO && manual3A.manualExposureEnabled) {
                                                        manual3A = manual3A.copy(manualExposureEnabled = false)
                                                    } else {
                                                        activeProDial = ProControlDial.ISO
                                                    }
                                                }
                                            )
                                            val shutterDenom = (1.0 / 2.0.pow(shutterExp.toDouble())).roundToInt().coerceAtLeast(1)
                                            ProParamChip(
                                                label = if (manual3A.manualExposureEnabled) "1/$shutterDenom" else "SPEED",
                                                active = activeProDial == ProControlDial.SPEED,
                                                onClick = {
                                                    if (activeProDial == ProControlDial.SPEED && manual3A.manualExposureEnabled) {
                                                        manual3A = manual3A.copy(manualExposureEnabled = false)
                                                    } else {
                                                        activeProDial = ProControlDial.SPEED
                                                    }
                                                }
                                            )
                                            ProParamChip(
                                                label = if (manual3A.manualFocusEnabled) "MF" else "FOCUS",
                                                active = activeProDial == ProControlDial.FOCUS,
                                                onClick = {
                                                    if (activeProDial == ProControlDial.FOCUS && manual3A.manualFocusEnabled) {
                                                        manual3A = manual3A.copy(manualFocusEnabled = false)
                                                    } else {
                                                        activeProDial = ProControlDial.FOCUS
                                                    }
                                                }
                                            )
                                            ProParamChip(
                                                label = "AE-L",
                                                active = manual3A.aeLocked,
                                                onClick = { manual3A = manual3A.copy(aeLocked = !manual3A.aeLocked) }
                                            )
                                            ProParamChip(
                                                label = "AWB-L",
                                                active = manual3A.awbLocked,
                                                onClick = { manual3A = manual3A.copy(awbLocked = !manual3A.awbLocked) }
                                            )
                                        }

                                        when (activeProDial) {
                                            ProControlDial.EV -> OneUiRulerDial(
                                                label = "Exposure Compensation (EV)",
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

                                            ProControlDial.ISO -> {
                                                val isoMin = (selectedLens?.isoMin ?: 50).toFloat()
                                                val isoMax = (selectedLens?.isoMax ?: 3200).toFloat()
                                                OneUiRulerDial(
                                                    label = if (manual3A.manualExposureEnabled) "Analog ISO (Manual)" else "Analog ISO (Auto)",
                                                    value = manual3A.analogIso.toFloat().coerceIn(isoMin, isoMax),
                                                    valueRange = isoMin..isoMax,
                                                    step = 50f,
                                                    defaultValue = 200f.coerceIn(isoMin, isoMax),
                                                    onValueChange = {
                                                        manual3A = manual3A.copy(
                                                            manualExposureEnabled = true,
                                                            analogIso = it.roundToInt()
                                                        )
                                                    },
                                                    valueFormatter = { "ISO ${it.roundToInt()}" }
                                                )
                                            }

                                            ProControlDial.SPEED -> OneUiRulerDial(
                                                label = if (manual3A.manualExposureEnabled) "Shutter Speed (Manual)" else "Shutter Speed (Auto)",
                                                value = shutterExp,
                                                valueRange = -12f..-1f,
                                                step = 0.5f,
                                                defaultValue = -6f,
                                                onValueChange = { exp ->
                                                    shutterExp = exp
                                                    manual3A = manual3A.copy(
                                                        manualExposureEnabled = true,
                                                        shutterTimeNs = (2.0.pow(exp.toDouble()) * 1_000_000_000.0).toLong()
                                                    )
                                                },
                                                valueFormatter = { exp ->
                                                    val denom = (1.0 / 2.0.pow(exp.toDouble())).roundToInt().coerceAtLeast(1)
                                                    "1/${denom}s"
                                                }
                                            )

                                            ProControlDial.FOCUS -> {
                                                val maxDiopters = (selectedLens?.minFocusDistance ?: 10f).coerceAtLeast(1f)
                                                OneUiRulerDial(
                                                    label = if (manual3A.manualFocusEnabled) "Manual Focus (0 = ∞)" else "Auto Focus",
                                                    value = manual3A.focusDistanceDiopters.coerceIn(0f, maxDiopters),
                                                    valueRange = 0f..maxDiopters,
                                                    step = 0.25f,
                                                    defaultValue = 0f,
                                                    onValueChange = {
                                                        manual3A = manual3A.copy(
                                                            manualFocusEnabled = true,
                                                            focusDistanceDiopters = it
                                                        )
                                                    },
                                                    valueFormatter = { "${"%.2f".format(it)} D" }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = OneUiTokens.Hairline)

                        // Tucked-away About AgX Darkroom row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(OneUiTokens.PillShape)
                                .clickable {
                                    controlsDrawerOpen = false
                                    showAboutSheet = true
                                }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "About Strata",
                                style = OneUiTokens.PillStyle,
                                color = OneUiTokens.TextSecondary
                            )
                            Text(
                                text = "Info ›",
                                style = OneUiTokens.BarLabelStyle,
                                color = OneUiTokens.TickMuted
                            )
                        }
                    }
                }
            }
        }

        // Ultra-Clean Native Samsung Bottom OLED Deck (ONLY 2 rows: Focal Chips + Shutter Row!)
        val ultrawideLens = rearLenses.firstOrNull { it.label == "0.6x" }
        val mainRearLens = rearLenses.firstOrNull { it.label == "1x" }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(OneUiTokens.CanvasBlack)
                .padding(bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            // Row 1: 44dp circular focal-length chips (0.6× · 23mm · 28mm · 35mm · 50mm)
            if (selectedLens?.facing != LensFacing.FRONT) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (ultrawideLens != null) {
                        val isUwSelected = selectedLens?.stableKey == ultrawideLens.stableKey
                        FocalChipCircle(
                            label = "0.6×",
                            selected = isUwSelected,
                            rotationDegrees = iconRotation,
                            onClick = {
                                pendingCropForLensSwitch = 1.0f
                                selectedLens = ultrawideLens
                            }
                        )
                    }

                    val mainBaseEquiv = mainRearLens?.focalLength35mmEquiv ?: baseEquiv35mm
                    FocalLengthPreset.entries.forEach { preset ->
                        val targetCrop = preset.cropFactorFor(mainBaseEquiv)
                        val isSelected = selectedLens?.label == "1x" && abs(cropFactor - targetCrop) < 0.08f
                        FocalChipCircle(
                            label = preset.labelFor(mainBaseEquiv),
                            selected = isSelected,
                            rotationDegrees = iconRotation,
                            onClick = {
                                if (mainRearLens != null && selectedLens?.stableKey != mainRearLens.stableKey) {
                                    pendingCropForLensSwitch = targetCrop
                                    selectedLens = mainRearLens
                                } else {
                                    cropFactor = targetCrop
                                }
                            }
                        )
                    }
                }
            }

            // Row 2: [48dp Film Roll Thumb] — [76dp/62dp Shutter] — [48dp Flip]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 36.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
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

                val shutterRingColor = if (isFlashPrecaptureActive) {
                    val precapturePulseTransition = rememberInfiniteTransition(label = "flashPrecapturePulse")
                    val precapturePulse by precapturePulseTransition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 360),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "flashPrecapturePulseVal"
                    )
                    lerp(Color(0xFFFFCA28), OneUiTokens.ChipActiveFill, precapturePulse)
                } else {
                    OneUiTokens.ChipActiveFill
                }
                val shutterRingWidth = if (isFlashPrecaptureActive) 4.5.dp else 3.5.dp
                val shutterInnerAlpha = if (isCaptureInProgress) 0.72f else 1.0f

                Box(
                    modifier = Modifier
                        .size(OneUiTokens.ShutterOuterSize)
                        .clip(CircleShape)
                        .border(shutterRingWidth, shutterRingColor, CircleShape)
                        .clickable(enabled = !isCaptureInProgress) {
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
                            .background(OneUiTokens.ChipActiveFill.copy(alpha = shutterInnerAlpha))
                    )
                }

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

    if (showAboutSheet) {
        AboutAgxSheet(onDismiss = { showAboutSheet = false })
    }
}

@Composable
private fun FocalChipCircle(
    label: String,
    selected: Boolean,
    rotationDegrees: Float,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) OneUiTokens.ChipActiveFill else OneUiTokens.ChipInactive,
        animationSpec = tween(150),
        label = "focalChipBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) OneUiTokens.ChipActiveText else OneUiTokens.TextPrimary,
        animationSpec = tween(150),
        label = "focalChipFg"
    )
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(bg)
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
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                letterSpacing = (-0.2).sp
            ),
            color = fg,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.rotate(rotationDegrees)
        )
    }
}

@Composable
private fun ProParamChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (active) OneUiTokens.SamsungBlue else OneUiTokens.ChipInactive,
        animationSpec = tween(150),
        label = "proParamBg"
    )
    val fg by animateColorAsState(
        targetValue = if (active) OneUiTokens.TextPrimary else OneUiTokens.TextSecondary,
        animationSpec = tween(150),
        label = "proParamFg"
    )
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(OneUiTokens.PillShape)
            .background(bg)
            .border(
                width = if (active) 0.dp else 1.dp,
                color = if (active) Color.Transparent else OneUiTokens.Hairline,
                shape = OneUiTokens.PillShape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = OneUiTokens.TabularCaptionStyle.copy(
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1
        )
    }
}

private fun decodeSampledBitmap(path: String, reqMaxEdge: Int): Bitmap? {
    val f = File(path)
    if (!f.exists()) return null
    return runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        val maxDim = maxOf(opts.outWidth, opts.outHeight)
        var sample = 1
        while (maxDim / sample > reqMaxEdge * 2) {
            sample *= 2
        }
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}
