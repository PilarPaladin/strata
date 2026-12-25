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
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.camera.Camera2RawController
import com.agxdarkroom.camera.CameraOrientationCalculator
import com.agxdarkroom.camera.FlashMode
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.Manual3AConfig
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.camera.ViewfinderGlRenderer
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.AboutAgxSheet
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.components.QuartzDateStampUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

@Composable
fun CameraViewfinderScreen(
    hasCameraPermission: Boolean,
    permissionRequestCount: Int,
    onRequestCameraPermission: () -> Unit,
    onOpenFilmRoll: () -> Unit,
    onRegisterVolumeShutter: ((() -> Unit)?) -> Unit = {}
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val latestNegative by app.vaultRepository.observeLatestNegative().collectAsState(initial = null)

    var lenses by remember { mutableStateOf<List<VerifiedRawLens>>(emptyList()) }
    var selectedLens by remember { mutableStateOf<VerifiedRawLens?>(null) }
    var savedMainCropFactor by remember { mutableFloatStateOf(app.preferences.activeCropFactor) }
    var cropFactor by remember { mutableFloatStateOf(savedMainCropFactor) }
    var pendingCropForLensSwitch by remember { mutableStateOf<Float?>(null) }

    // Persisted Film, Patent Lens, Optical Stop, Aspect Ratio, Flash Mode, and Body Quartz Data-Back
    var activeStock by remember { mutableStateOf(app.preferences.activeStock) }
    var activeLensPrefId by remember { mutableIntStateOf(app.preferences.activeLensProfileId) }
    var activeOpticalStopF by remember { mutableFloatStateOf(app.preferences.activeOpticalStopF) }
    var activeAspectRatio by remember { mutableStateOf(app.preferences.activeAspectRatio) }
    var activeFlashMode by remember { mutableStateOf(app.preferences.activeFlashMode) }
    var activeDateStampMode by remember { mutableStateOf(app.preferences.dateStampMode) }
    var activeDateStampFormat by remember { mutableStateOf(app.preferences.dateStampFormat) }
    var activeDateStampCustomYear by remember { mutableIntStateOf(app.preferences.dateStampCustomYear) }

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
    var isLifecycleResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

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
                val stopF = if (resolvedPatentLens == LensProfile.NATIVE_OFF) {
                    activeOpticalStopF.coerceIn(1.4f, 8.0f)
                } else {
                    resolvedPatentLens.clampStop(activeOpticalStopF)
                }
                val aspectId = activeAspectRatio.id
                val stampMode = activeDateStampMode
                val stampFormat = activeDateStampFormat
                val stampCustomYear = activeDateStampCustomYear
                app.appScope.launch {
                    app.vaultRepository.recordCapturedNegative(
                        capture = capture,
                        stock = capturedStock,
                        cropFactor = activeCrop,
                        lensProfileId = resolvedPatentLens.id,
                        opticalStopF = stopF,
                        aspectRatioMode = aspectId,
                        dateStampMode = stampMode.id,
                        dateStampFormat = stampFormat.id,
                        dateStampCustomYear = stampCustomYear
                    )
                    scope.launch(Dispatchers.Main) {
                        val baseEquiv = currentLens?.focalLength35mmEquiv ?: 0f
                        val focalTag = if (baseEquiv > 0f) {
                            FocalLengthPreset.formatEquivMm(activeCrop, baseEquiv)
                        } else {
                            currentLens?.label ?: "${"%.1f".format(activeCrop)}×"
                        }
                        val lensTag = if (resolvedPatentLens != LensProfile.NATIVE_OFF) {
                            " · ${resolvedPatentLens.shortName}"
                        } else {
                            ""
                        }
                        val dateTag = if (stampMode != DateStampMode.OFF) {
                            " · ${QuartzDateStampUi.formatCompactBadge(stampMode.id, stampCustomYear)}"
                        } else {
                            ""
                        }
                        showToast("Film Roll · $focalTag · ${capturedStock.shortName}$lensTag$dateTag")
                    }
                }
            },
            onError = { err -> scope.launch(Dispatchers.Main) { showToast(err, 3000L) } },
            onPreviewGeometryChanged = { w, h, orient ->
                renderer.setPreviewGeometry(w, h, orient)
                glViewRef?.requestRender()
            },
            onManualFocusClearedByTap = {
                scope.launch(Dispatchers.Main) {
                    if (manual3A.manualFocusEnabled) {
                        manual3A = manual3A.copy(manualFocusEnabled = false)
                    }
                }
            },
            onLensUnsupported = { failedLens, _ ->
                scope.launch(Dispatchers.Main) {
                    app.preferences.markLensUnsupported(failedLens.stableKey)
                    val remaining = lenses.filterNot { it.stableKey == failedLens.stableKey }
                    if (remaining.isNotEmpty()) {
                        lenses = remaining
                    }
                    val fallback = remaining.firstOrNull { it.label == "1x" } ?: remaining.firstOrNull()
                    if (fallback != null && selectedLens?.stableKey == failedLens.stableKey) {
                        pendingCropForLensSwitch = if (fallback.facing == LensFacing.BACK && fallback.label == "1x") {
                            savedMainCropFactor
                        } else {
                            1.0f
                        }
                        selectedLens = fallback
                    }
                    val focalMm = kotlin.math.round(failedLens.focalLength35mmEquiv).toInt()
                    val name = if (focalMm > 0) "${focalMm}mm" else failedLens.label
                    showToast("$name RAW isn't supported on this device", 3200L)
                }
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

    var filmRollShowPositive by remember { mutableStateOf(app.preferences.filmRollShowPositive) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    isLifecycleResumed = false
                    previewSurface = null
                    glViewRef?.onPause()
                    controller.stopOrientationListener()
                    controller.closeCamera()
                }
                Lifecycle.Event.ON_RESUME -> {
                    isLifecycleResumed = true
                    filmRollShowPositive = app.preferences.filmRollShowPositive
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

    val latestThumbPath = if (filmRollShowPositive) {
        latestNegative?.positiveThumbPath ?: latestNegative?.negativeThumbPath ?: latestNegative?.thumbnailPath
    } else {
        latestNegative?.negativeThumbPath ?: latestNegative?.positiveThumbPath ?: latestNegative?.thumbnailPath
    }
    
    val latestThumbBitmap by produceState<Bitmap?>(initialValue = null, latestThumbPath, latestNegative?.id) {
        value = withContext(Dispatchers.IO) {
            if (latestThumbPath.isNullOrBlank()) null
            else decodeSampledBitmap(latestThumbPath, reqMaxEdge = 160)
        }
    }

    LaunchedEffect(hasCameraPermission) {
        if (hasCameraPermission) {
            val found = withContext(Dispatchers.Default) {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val discovered = RawLensDiscovery.discoverVerifiedRawLenses(cm)
                val blocked = app.preferences.unsupportedLensKeys
                val filtered = discovered.filterNot { it.label != "1x" && it.stableKey in blocked }
                filtered.ifEmpty { discovered }
            }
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
            cropFactor = overrideCrop ?: if (lens.facing == LensFacing.BACK && lens.label == "1x") {
                savedMainCropFactor
            } else {
                1.0f
            }
            controller.openLens(lens, surf)
        }
    }

    LaunchedEffect(cropFactor) {
        renderer.digitalZoomFactor = cropFactor
        glViewRef?.requestRender()
    }

    LaunchedEffect(savedMainCropFactor) {
        app.preferences.activeCropFactor = savedMainCropFactor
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
    LaunchedEffect(activeDateStampMode) { app.preferences.dateStampMode = activeDateStampMode }
    LaunchedEffect(activeDateStampFormat) { app.preferences.dateStampFormat = activeDateStampFormat }
    LaunchedEffect(activeDateStampCustomYear) { app.preferences.dateStampCustomYear = activeDateStampCustomYear }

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
    val latestSelectedLens by rememberUpdatedState(selectedLens)
    val latestDrawerOpen by rememberUpdatedState(controlsDrawerOpen)
    val latestCaptureInProgress by rememberUpdatedState(isCaptureInProgress)

    fun triggerShutterCapture() {
        if (!hasCameraPermission) {
            onRequestCameraPermission()
            return
        }
        if (latestCaptureInProgress) return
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

    val latestTriggerShutter by rememberUpdatedState(::triggerShutterCapture)
    val volumeShutterAllowed = hasCameraPermission && isLifecycleResumed && !showAboutSheet
    DisposableEffect(volumeShutterAllowed) {
        if (volumeShutterAllowed) {
            onRegisterVolumeShutter { latestTriggerShutter() }
        } else {
            onRegisterVolumeShutter(null)
        }
        onDispose {
            onRegisterVolumeShutter(null)
        }
    }

    LaunchedEffect(resolvedPatentLens, activeOpticalStopF) {
        val wideOpenVignette = when (resolvedPatentLens) {
            LensProfile.NATIVE_OFF -> 0.0f
            LensProfile.SUMMILUX_35 -> 0.42f
            LensProfile.SUPER_SPEED_35 -> 0.38f
            LensProfile.BIOGON_35 -> 0.36f
            LensProfile.NIKKOR_O_35 -> 0.30f
            LensProfile.DISPOSABLE_30 -> 0.54f
        }
        val strength = when {
            wideOpenVignette <= 0.0f -> 0.0f
            resolvedPatentLens.isFixedAperture -> wideOpenVignette
            else -> {
                val stopSpan = (resolvedPatentLens.maxFNumber - resolvedPatentLens.minFNumber).coerceAtLeast(0.5f)
                val stopProgress = ((activeOpticalStopF - resolvedPatentLens.minFNumber) / stopSpan).coerceIn(0f, 1f)
                val stoppedFloor = 0.10f
                wideOpenVignette + (stoppedFloor - wideOpenVignette) * stopProgress
            }
        }
        renderer.lensVignetteStrength = strength.coerceIn(0.0f, 0.65f)
        glViewRef?.requestRender()
    }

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
        // Minimal 52dp Samsung Camera Top Bar (Left: Aspect Ratio + Flash + Quartz Date · Right: Grid, Peaking, Controls)
        val dateStampActive = activeDateStampMode != DateStampMode.OFF
        val todayDate = remember { NegativeMetadataResolver.calendarDateFromEpochMillis(System.currentTimeMillis()) }

        CameraTopBar(
            activeAspectRatio = activeAspectRatio,
            onCycleAspectRatio = {
                val all = AspectRatioPreset.entries
                activeAspectRatio = all[(all.indexOf(activeAspectRatio) + 1) % all.size]
            },
            hasFlashUnit = hasFlashUnit,
            activeFlashMode = activeFlashMode,
            manualExposureEnabled = manual3A.manualExposureEnabled,
            onCycleFlashMode = { activeFlashMode = activeFlashMode.next(manual3A.manualExposureEnabled) },
            dateStampActive = dateStampActive,
            dateStampBadgeLabel = QuartzDateStampUi.formatCompactBadge(activeDateStampMode.id, activeDateStampCustomYear),
            onDateBadgeClick = {
                if (controlsDrawerOpen && controlsTab == CameraControlsTab.DATE) {
                    controlsDrawerOpen = false
                } else {
                    controlsTab = CameraControlsTab.DATE
                    controlsDrawerOpen = true
                }
            },
            gridOverlayOn = gridOverlayOn,
            onToggleGrid = { gridOverlayOn = !gridOverlayOn },
            focusPeakingActive = focusPeakingOn && manual3A.manualFocusEnabled,
            onToggleFocusPeaking = {
                if (!manual3A.manualFocusEnabled) {
                    manual3A = manual3A.copy(manualFocusEnabled = true)
                    focusPeakingOn = true
                } else {
                    focusPeakingOn = !focusPeakingOn
                }
            },
            controlsActive = controlsDrawerOpen || hasActiveManualOverrides,
            onToggleControlsDrawer = { controlsDrawerOpen = !controlsDrawerOpen },
            iconRotation = iconRotation
        )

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
                            val nextCrop = (latestCrop * zoom).coerceIn(1.0f, 3.0f)
                            cropFactor = nextCrop
                            val curLens = latestSelectedLens
                            if (curLens?.facing == LensFacing.BACK && curLens.label == "1x") {
                                savedMainCropFactor = nextCrop
                            }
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
                        if (manual3A.aeLocked || manual3A.manualFocusEnabled) {
                            manual3A = manual3A.copy(aeLocked = false, manualFocusEnabled = false)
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

            CameraViewfinderOverlays(
                hasCameraPermission = hasCameraPermission,
                activeAspectRatio = activeAspectRatio,
                gridOverlayOn = gridOverlayOn,
                focusReticle = focusReticle,
                shutterFlash = shutterFlash,
                captureToast = captureToast
            )

            // Sleek Collapsible One UI Controls/Settings Drawer (Film, Patent Lens + Stop, Quartz Date Back, Pro 3A, About)
            CameraControlsDrawer(
                visible = controlsDrawerOpen,
                controlsTab = controlsTab,
                onSelectControlsTab = { controlsTab = it },
                activeStock = activeStock,
                onSelectStock = { nextStock ->
                    val prevLens = resolvedPatentLens
                    activeStock = nextStock
                    if (activeLensPrefId == LensProfile.AUTO_PAIR_PREF_ID) {
                        val nextPaired = LensProfile.resolveForStock(LensProfile.AUTO_PAIR_PREF_ID, nextStock.id)
                        activeOpticalStopF = when {
                            nextPaired.isFixedAperture -> nextPaired.minFNumber
                            prevLens.isFixedAperture -> nextPaired.minFNumber.coerceAtLeast(2.0f)
                            else -> nextPaired.clampStop(activeOpticalStopF)
                        }
                    }
                },
                activeLensPrefId = activeLensPrefId,
                resolvedPatentLens = resolvedPatentLens,
                activeOpticalStopF = activeOpticalStopF,
                onSelectLensPrefId = { prefId ->
                    val prevLens = resolvedPatentLens
                    activeLensPrefId = prefId
                    val nextLens = LensProfile.resolveForStock(prefId, activeStock.id)
                    activeOpticalStopF = when {
                        nextLens == LensProfile.NATIVE_OFF -> activeOpticalStopF.coerceIn(1.4f, 8.0f)
                        nextLens.isFixedAperture -> nextLens.minFNumber
                        prevLens.isFixedAperture -> nextLens.minFNumber.coerceAtLeast(2.0f)
                        else -> nextLens.clampStop(activeOpticalStopF)
                    }
                },
                onSelectPatentProfile = { profile ->
                    val prevLens = resolvedPatentLens
                    activeLensPrefId = profile.id
                    activeOpticalStopF = when {
                        profile.isFixedAperture -> profile.minFNumber
                        prevLens.isFixedAperture -> profile.minFNumber.coerceAtLeast(2.0f)
                        else -> profile.clampStop(activeOpticalStopF)
                    }
                },
                onOpticalStopChange = { activeOpticalStopF = it },
                dateStampMode = activeDateStampMode.id,
                dateStampFormat = activeDateStampFormat.id,
                dateStampCustomYear = activeDateStampCustomYear,
                todayDate = todayDate,
                onDateStampModeChange = { activeDateStampMode = DateStampMode.fromId(it) },
                onDateStampFormatChange = { activeDateStampFormat = DateStampFormat.fromId(it) },
                onDateStampCustomYearChange = { activeDateStampCustomYear = it },
                selectedLens = selectedLens,
                manual3A = manual3A,
                onManual3AChange = { manual3A = it },
                activeProDial = activeProDial,
                onSelectProDial = { activeProDial = it },
                shutterExp = shutterExp,
                onShutterExpChange = { shutterExp = it },
                onOpenAbout = {
                    controlsDrawerOpen = false
                    showAboutSheet = true
                }
            )
        }

        // Ultra-Clean Native Samsung Bottom OLED Deck (ONLY 2 rows: Focal Chips + Shutter Row!)
        val ultrawideLens = rearLenses.firstOrNull { it.label == "0.6x" }
        val mainRearLens = rearLenses.firstOrNull { it.label == "1x" }

        CameraBottomDeck(
            modifier = Modifier.weight(1f),
            selectedLens = selectedLens,
            ultrawideLens = ultrawideLens,
            mainRearLens = mainRearLens,
            baseEquiv35mm = baseEquiv35mm,
            cropFactor = cropFactor,
            iconRotation = iconRotation,
            latestThumbBitmap = latestThumbBitmap,
            isFlashPrecaptureActive = isFlashPrecaptureActive,
            isCaptureInProgress = isCaptureInProgress,
            shutterScale = shutterScale,
            canFlipCamera = canFlipCamera,
            onSelectUltrawide = { uw ->
                pendingCropForLensSwitch = 1.0f
                selectedLens = uw
            },
            onSelectFocalCrop = { mainLens, targetCrop ->
                val clamped = targetCrop.coerceIn(1.0f, 3.0f)
                savedMainCropFactor = clamped
                if (mainLens != null && selectedLens?.stableKey != mainLens.stableKey) {
                    pendingCropForLensSwitch = clamped
                    selectedLens = mainLens
                } else {
                    cropFactor = clamped
                }
            },
            onOpenFilmRoll = onOpenFilmRoll,
            onShutterClick = { triggerShutterCapture() },
            onFlipCamera = {
                val current = selectedLens
                selectedLens = if (current?.facing == LensFacing.FRONT) {
                    rearLenses.firstOrNull { it.label == "1x" } ?: rearLenses.firstOrNull()
                } else {
                    frontLens
                }
            }
        )
    }

    if (showAboutSheet) {
        AboutAgxSheet(onDismiss = { showAboutSheet = false })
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
