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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import com.agxdarkroom.camera.LiveFilmStripAtlas
import com.agxdarkroom.camera.Manual3AConfig
import androidx.activity.compose.BackHandler
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.camera.ViewfinderGlRenderer
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.NativeLut3D
import com.agxdarkroom.ui.components.QuartzDateStampUi
import com.agxdarkroom.ui.components.strataSafeBottomInsetDp
import com.agxdarkroom.ui.theme.StrataTheme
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
    onPermissionLost: () -> Unit = {},
    onOpenFilmRoll: () -> Unit,
    onFilmRollThumbCenterMeasured: (centerX: Float, centerY: Float) -> Unit = { _, _ -> },
    onRegisterVolumeShutter: ((() -> Unit)?) -> Unit = {}
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography
    val spacing = StrataTheme.spacing
    val safeBottomInset = strataSafeBottomInsetDp()

    val latestNegative by app.vaultRepository.observeLatestNegative().collectAsState(initial = null)

    var lenses by remember { mutableStateOf<List<VerifiedRawLens>>(emptyList()) }
    var lensesDiscoveryDone by remember { mutableStateOf(false) }
    var selectedLens by remember { mutableStateOf<VerifiedRawLens?>(null) }
    var savedMainCropFactor by remember { mutableFloatStateOf(app.preferences.activeCropFactor) }
    var cropFactor by remember { mutableFloatStateOf(savedMainCropFactor) }
    var pendingCropForLensSwitch by remember { mutableStateOf<Float?>(null) }

    // Persisted camera preferences
    var activeStock by remember { mutableStateOf(app.preferences.activeStock) }
    var activeLensPrefId by remember { mutableIntStateOf(app.preferences.activeLensProfileId) }
    var activeOpticalStopF by remember { mutableFloatStateOf(app.preferences.activeOpticalStopF) }
    var activeAspectRatio by remember { mutableStateOf(app.preferences.activeAspectRatio) }
    var activeFlashMode by remember { mutableStateOf(app.preferences.activeFlashMode) }
    var activeDateStampMode by remember { mutableStateOf(app.preferences.dateStampMode) }
    var activeDateStampFormat by remember { mutableStateOf(app.preferences.dateStampFormat) }
    var activeTimerSeconds by remember { mutableIntStateOf(app.preferences.activeTimerSeconds) }
    var gridOverlayOn by remember { mutableStateOf(app.preferences.gridOverlayEnabled) }

    // Strictly separated Top Bar pill state & Bottom Deck state (nothing ever anchored on preview!)
    var topBarPillMode by remember { mutableStateOf(TopBarPillMode.NONE) }
    var deckMode by remember { mutableStateOf(CameraDeckMode.DEFAULT) }
    var expandedTool by remember { mutableStateOf(ExpandedPillTool.MENU) }
    var zoomSliderActive by remember { mutableStateOf(false) }
    var isViewingOriginal by remember { mutableStateOf(false) }

    // Exposure / Focus state (EV, ISO, Shutter, Focus — no AE-L / AWB-L)
    var manual3A by remember { mutableStateOf(Manual3AConfig()) }
    var shutterExp by remember { mutableFloatStateOf(-6f) } // 1/64s default

    // Shutter timer state
    var timerCountdownRemaining by remember { mutableIntStateOf(0) }
    var timerJob by remember { mutableStateOf<Job?>(null) }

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

    val bakedLuts = remember { mutableStateMapOf<FilmStock, NativeLut3D>() }
    val stockThumbnails = remember { mutableStateMapOf<FilmStock, Bitmap>() }
    val fallbackSceneBitmap = remember { FilmStripThumbRenderer.createFallbackReferenceBitmap() }
    val liveFilmStripAtlasState = remember { mutableStateOf<LiveFilmStripAtlas?>(null) }

    fun cancelTimerCountdown() {
        timerJob?.cancel()
        timerJob = null
        timerCountdownRemaining = 0
    }

    fun showToast(msg: String, durationMs: Long = 1800L) {
        toastJob?.cancel()
        toastJob = scope.launch {
            captureToast = msg
            delay(durationMs)
            captureToast = null
        }
    }

    val renderer = remember {
        ViewfinderGlRenderer(
            onSurfaceReady = { surface ->
                scope.launch(Dispatchers.Main) {
                    if (isLifecycleResumed) {
                        previewSurface = surface
                    }
                }
            },
            onFrameAvailableCallback = { glViewRef?.requestRender() },
            onLiveFilmStripAtlas = { atlas ->
                scope.launch(Dispatchers.Main) {
                    liveFilmStripAtlasState.value = atlas
                }
            }
        ).apply {
            useCenterCrop = true
        }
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
                app.appScope.launch {
                    app.vaultRepository.recordCapturedNegative(
                        capture = capture,
                        stock = capturedStock,
                        cropFactor = activeCrop,
                        lensProfileId = resolvedPatentLens.id,
                        opticalStopF = stopF,
                        aspectRatioMode = aspectId,
                        dateStampMode = stampMode.id,
                        dateStampFormat = stampFormat.id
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
                        showToast("$focalTag · ${capturedStock.shortName}$lensTag")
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
                    if (!isLifecycleResumed) return@launch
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
            },
            onPermissionLost = {
                scope.launch(Dispatchers.Main) {
                    onPermissionLost()
                }
            }
        )
    }

    // Stepped BackHandler on Camera (P1 #25): cancels timer or closes open pills/decks before exiting app
    BackHandler(
        enabled = timerCountdownRemaining > 0 ||
            topBarPillMode != TopBarPillMode.NONE ||
            deckMode != CameraDeckMode.DEFAULT ||
            zoomSliderActive
    ) {
        when {
            timerCountdownRemaining > 0 -> cancelTimerCountdown()
            topBarPillMode != TopBarPillMode.NONE -> topBarPillMode = TopBarPillMode.NONE
            deckMode == CameraDeckMode.QUICK_CONTROLS && expandedTool != ExpandedPillTool.MENU ->
                expandedTool = ExpandedPillTool.MENU
            deckMode != CameraDeckMode.DEFAULT -> {
                deckMode = CameraDeckMode.DEFAULT
                expandedTool = ExpandedPillTool.MENU
                isViewingOriginal = false
                renderer.bypassLut = false
            }
            zoomSliderActive -> zoomSliderActive = false
        }
    }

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
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "cameraUiRotation"
    )

    val showHorizonLeveler = hasCameraPermission &&
        isLifecycleResumed &&
        topBarPillMode == TopBarPillMode.NONE &&
        deckMode == CameraDeckMode.DEFAULT &&
        !zoomSliderActive &&
        timerCountdownRemaining <= 0

    var filmRollShowPositive by remember { mutableStateOf(app.preferences.filmRollShowPositive) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    isLifecycleResumed = false
                    cancelTimerCountdown()
                    isViewingOriginal = false
                    renderer.bypassLut = false
                    renderer.liveFilmStripEnabled = false
                    controller.stopOrientationListener()
                    controller.closeCamera()
                    glViewRef?.onPause()
                    previewSurface = null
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
            isLifecycleResumed = false
            cancelTimerCountdown()
            lifecycleOwner.lifecycle.removeObserver(observer)
            glViewRef?.onPause()
            previewSurface = null
            controller.release(onClosed = { renderer.release() })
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
            lensesDiscoveryDone = true
            if (selectedLens == null) {
                selectedLens = found.firstOrNull { it.label == "1x" } ?: found.firstOrNull()
            }
        } else {
            lensesDiscoveryDone = false
            controller.closeCamera()
            previewSurface = null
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
        val lut = bakedLuts[activeStock] ?: withContext(Dispatchers.IO) {
            app.pipelineManager.bakeViewfinderLut3D(activeStock, 0f)
        }.also { bakedLuts[activeStock] = it }
        renderer.updateBakedLut3D(lut)
        glViewRef?.requestRender()
    }

    LaunchedEffect(Unit) {
        val allLuts = withContext(Dispatchers.IO) {
            FilmStock.entries.associateWith { stock ->
                bakedLuts[stock] ?: app.pipelineManager.bakeViewfinderLut3D(stock, 0f)
            }
        }
        bakedLuts.putAll(allLuts)
        renderer.updateAllStockLuts(allLuts)
        val initialThumbs = withContext(Dispatchers.Default) {
            FilmStock.entries.associateWith { stock ->
                FilmStripThumbRenderer.applyLut3D(fallbackSceneBitmap, allLuts[stock])
            }
        }
        stockThumbnails.putAll(initialThumbs)
    }

    LaunchedEffect(deckMode, hasCameraPermission, isLifecycleResumed) {
        val liveStripOn = hasCameraPermission && isLifecycleResumed && deckMode == CameraDeckMode.FILM_STRIP
        renderer.liveFilmStripEnabled = liveStripOn
        if (liveStripOn) {
            glViewRef?.requestRender()
        } else if (isViewingOriginal) {
            isViewingOriginal = false
            renderer.bypassLut = false
            glViewRef?.requestRender()
        }
    }

    LaunchedEffect(isViewingOriginal) {
        renderer.bypassLut = isViewingOriginal
        glViewRef?.requestRender()
    }

    LaunchedEffect(activeLensPrefId) { app.preferences.activeLensProfileId = activeLensPrefId }
    LaunchedEffect(activeOpticalStopF) { app.preferences.activeOpticalStopF = activeOpticalStopF }
    LaunchedEffect(activeAspectRatio) { app.preferences.activeAspectRatio = activeAspectRatio }
    LaunchedEffect(activeFlashMode) { app.preferences.activeFlashMode = activeFlashMode }
    LaunchedEffect(activeDateStampMode) { app.preferences.dateStampMode = activeDateStampMode }
    LaunchedEffect(activeDateStampFormat) { app.preferences.dateStampFormat = activeDateStampFormat }
    LaunchedEffect(activeTimerSeconds) { app.preferences.activeTimerSeconds = activeTimerSeconds }
    LaunchedEffect(gridOverlayOn) { app.preferences.gridOverlayEnabled = gridOverlayOn }

    val hasFlashUnit = selectedLens?.hasFlashUnit == true
    val effectiveFlashMode = if (hasFlashUnit) activeFlashMode else FlashMode.OFF

    LaunchedEffect(manual3A, effectiveFlashMode) {
        controller.updateManual3A(
            manual3A.copy(
                aeLocked = false,
                awbLocked = false,
                flashMode = effectiveFlashMode
            )
        )
    }

    LaunchedEffect(manual3A.manualFocusEnabled) {
        renderer.focusPeakingEnabled = manual3A.manualFocusEnabled
        glViewRef?.requestRender()
    }

    val rearLenses = remember(lenses) { lenses.filter { it.facing == LensFacing.BACK } }
    val frontLens = remember(lenses) { lenses.firstOrNull { it.facing == LensFacing.FRONT } }
    val ultrawideLens = rearLenses.firstOrNull { it.label == "0.6x" }
    val mainRearLens = rearLenses.firstOrNull { it.label == "1x" }
    val canFlipCamera = frontLens != null && rearLenses.isNotEmpty()
    val baseEquiv35mm = selectedLens?.focalLength35mmEquiv ?: FocalLengthPreset.BASE_MAIN_EQUIV_MM
    val resolvedPatentLens = LensProfile.resolveForStock(activeLensPrefId, activeStock.id)

    val latestCrop by rememberUpdatedState(cropFactor)
    val latestSelectedLens by rememberUpdatedState(selectedLens)
    val latestAnyPanelOpen by rememberUpdatedState(
        topBarPillMode != TopBarPillMode.NONE || deckMode != CameraDeckMode.DEFAULT || zoomSliderActive
    )
    val latestCaptureInProgress by rememberUpdatedState(isCaptureInProgress)
    val latestTimerSeconds by rememberUpdatedState(activeTimerSeconds)
    val latestTimerRemaining by rememberUpdatedState(timerCountdownRemaining)

    fun dismissAllPanels() {
        topBarPillMode = TopBarPillMode.NONE
        deckMode = CameraDeckMode.DEFAULT
        expandedTool = ExpandedPillTool.MENU
        zoomSliderActive = false
        isViewingOriginal = false
    }

    fun executeImmediateRawCapture() {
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

    fun triggerShutterCapture() {
        if (!hasCameraPermission) {
            onRequestCameraPermission()
            return
        }
        if (latestTimerRemaining > 0) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            cancelTimerCountdown()
            return
        }
        if (latestCaptureInProgress) return

        val timerSec = latestTimerSeconds
        if (timerSec > 0) {
            cancelTimerCountdown()
            timerJob = scope.launch {
                for (sec in timerSec downTo 1) {
                    timerCountdownRemaining = sec
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    delay(1000L)
                }
                timerCountdownRemaining = 0
                timerJob = null
                executeImmediateRawCapture()
            }
        } else {
            executeImmediateRawCapture()
        }
    }

    val latestTriggerShutter by rememberUpdatedState(::triggerShutterCapture)
    val volumeShutterAllowed = hasCameraPermission && isLifecycleResumed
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

    val dateStampOn = activeDateStampMode != DateStampMode.OFF
    val todayDate = remember { NegativeMetadataResolver.calendarDateFromEpochMillis(System.currentTimeMillis()) }
    val dateImprintText = QuartzDateStampUi.formatDate(
        format = activeDateStampFormat.id,
        year = todayDate.year,
        month = todayDate.month,
        day = todayDate.day
    )

    val animatedFrameAspect by animateFloatAsState(
        targetValue = activeAspectRatio.portraitAspect,
        animationSpec = motion.springMorph(),
        label = "viewfinderAspectRatio"
    )

    // Dynamic Samsung One UI 9 Vertical Layout:
    // - Compact 40dp Top Bar anchored tightly below statusBarsPadding()
    // - Top-anchored dynamic preview directly below top bar (3:4, 2:3, 4:5, 1:1); tall 9:16 extends
    //   seamlessly behind translucent top & bottom overlays
    // - Compact 190dp bottom zone fits cleanly below full uncropped 3:4 on pure black (`colors.canvas`),
    //   with zero gray strip eating into the preview!
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .statusBarsPadding()
            .padding(bottom = safeBottomInset)
    ) {
        val totalWidth = maxWidth
        val totalHeight = maxHeight
        val topBarHeight = 40.dp
        val isTallFullBleed = activeAspectRatio == AspectRatioPreset.RATIO_16_9
        val minBottomControlHeight = 84.dp + 8.dp + 76.dp + spacing.cameraShutterBottomBuffer

        val desiredFrameHeight = totalWidth / animatedFrameAspect
        val frameTopOffset = if (isTallFullBleed) 0.dp else topBarHeight
        val maxFrameHeight = if (isTallFullBleed) totalHeight else (totalHeight - topBarHeight).coerceAtLeast(200.dp)
        val frameHeight = desiredFrameHeight.coerceAtMost(maxFrameHeight)
        val previewBottomEdge = frameTopOffset + frameHeight
        val remainingBelowPreview = (totalHeight - previewBottomEdge).coerceAtLeast(0.dp)
        val bottomAreaHeight = maxOf(remainingBelowPreview, minBottomControlHeight)
        val frameExtendsBehindBottom = isTallFullBleed || (remainingBelowPreview < minBottomControlHeight - 4.dp)

        // LAYER 1: Pure Live GLES3 Viewfinder Preview (ZERO control modals anchored on preview!)
        Box(
            modifier = Modifier
                .offset(y = frameTopOffset)
                .width(totalWidth)
                .height(frameHeight)
                .clipToBounds()
                .background(colors.canvas)
                .pointerInput(hasCameraPermission) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (!hasCameraPermission) return@detectTransformGestures
                        if (abs(zoom - 1f) > 0.002f) {
                            val nextCrop = (latestCrop * zoom).coerceIn(1.0f, 3.0f)
                            cropFactor = nextCrop
                            val curLens = latestSelectedLens
                            if (curLens?.facing == LensFacing.BACK && curLens.label == "1x") {
                                savedMainCropFactor = nextCrop
                                if (deckMode == CameraDeckMode.DEFAULT) {
                                    zoomSliderActive = true
                                }
                            }
                        }
                    }
                }
                .pointerInput(hasCameraPermission) {
                    detectTapGestures { offset ->
                        if (latestAnyPanelOpen) {
                            dismissAllPanels()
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
                        if (manual3A.manualFocusEnabled) {
                            manual3A = manual3A.copy(manualFocusEnabled = false)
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
                if (lensesDiscoveryDone && lenses.isEmpty()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = "No Camera2 RAW sensor detected",
                            style = typography.chipLabelActive,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Strata requires a device exposing Camera2 RAW_SENSOR capture. You can still import external DNGs from Film Roll.",
                            style = typography.caption,
                            color = colors.textSecondary
                        )
                    }
                } else {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            GLSurfaceView(ctx).apply {
                                setEGLContextClientVersion(3)
                                setRenderer(renderer)
                                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                                glViewRef = this
                            }
                        },
                        onRelease = { view ->
                            view.onPause()
                            if (glViewRef === view) glViewRef = null
                            previewSurface = null
                        }
                    )
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = "Camera permission required for 16-bit RAW capture",
                        style = typography.chipLabel,
                        color = colors.textSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(shapes.capsule)
                                .background(colors.surfaceChipFilled)
                                .clickable(onClick = onRequestCameraPermission)
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Allow Camera",
                                style = typography.chipLabelActive,
                                color = colors.onSurfaceChipFilled
                            )
                        }
                        if (permissionRequestCount >= 1) {
                            Box(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(shapes.capsule)
                                    .background(colors.surfaceCapsule)
                                    .clickable {
                                        val intent = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)
                                        )
                                        context.startActivity(intent)
                                    }
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "App Settings",
                                    style = typography.chipLabel,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }
            }

            ViewfinderGuidesOverlay(
                hasCameraPermission = hasCameraPermission,
                gridOverlayOn = gridOverlayOn,
                showHorizonLeveler = showHorizonLeveler,
                dateStampOn = dateStampOn,
                dateStampText = dateImprintText,
                deviceOrientationDegrees = deviceOrientation,
                iconRotation = iconRotation,
                timerCountdownRemaining = timerCountdownRemaining,
                focusReticle = focusReticle,
                shutterFlash = shutterFlash
            )

            CaptureFeedbackPill(
                message = captureToast,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            )
        }

        // LAYER 2: Compact 44dp Top Bar anchored tightly under status bar (translucent backdrop on tall 9:16)
        CameraTopBar(
            topBarPillMode = topBarPillMode,
            onCloseTopPill = { topBarPillMode = TopBarPillMode.NONE },
            hasFlashUnit = hasFlashUnit,
            activeFlashMode = activeFlashMode,
            manualExposureEnabled = manual3A.manualExposureEnabled,
            onOpenFlashPill = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                topBarPillMode = TopBarPillMode.FLASH
            },
            onSelectFlashMode = { mode ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                activeFlashMode = mode
                topBarPillMode = TopBarPillMode.NONE
            },
            activeAspectRatio = activeAspectRatio,
            onOpenAspectPill = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                topBarPillMode = TopBarPillMode.ASPECT_RATIO
            },
            onSelectAspectRatio = { ratio ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                activeAspectRatio = ratio
                topBarPillMode = TopBarPillMode.NONE
            },
            iconRotation = iconRotation,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .background(if (isTallFullBleed) colors.scrimPillLight else colors.canvas)
        )

        // LAYER 3: Dynamic Bottom Control Zone (naturally houses Deck + Shutter Row + ergonomic buffer)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(bottomAreaHeight)
                .background(
                    if (frameExtendsBehindBottom) colors.scrimPillLight else colors.canvas
                )
                .padding(bottom = spacing.cameraShutterBottomBuffer),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Bottom
        ) {
            CameraMorphingDeck(
                deckMode = deckMode,
                expandedTool = expandedTool,
                onSelectExpandedTool = { tool ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    expandedTool = tool
                },
                zoomSliderActive = zoomSliderActive,
                onZoomSliderActiveChange = { active -> zoomSliderActive = active },
                selectedLens = selectedLens,
                ultrawideLens = ultrawideLens,
                mainRearLens = mainRearLens,
                baseEquiv35mm = baseEquiv35mm,
                cropFactor = cropFactor,
                onSelectUltrawide = { uw ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    pendingCropForLensSwitch = 1.0f
                    selectedLens = uw
                },
                onSelectFocalCrop = { mainLens, targetCrop ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val clamped = targetCrop.coerceIn(1.0f, 3.0f)
                    savedMainCropFactor = clamped
                    if (mainLens != null && selectedLens?.stableKey != mainLens.stableKey) {
                        pendingCropForLensSwitch = clamped
                        selectedLens = mainLens
                    } else {
                        cropFactor = clamped
                    }
                },
                onContinuousFocalMmChange = { targetMm ->
                    val mainBase = mainRearLens?.focalLength35mmEquiv ?: FocalLengthPreset.BASE_MAIN_EQUIV_MM
                    val currentlyOnUw = ultrawideLens != null && selectedLens?.stableKey == ultrawideLens.stableKey
                    // 1.8 mm hysteresis band prevents rapid 0.6x <-> 1x openCamera() oscillation while dragging
                    val switchToUwThreshold = mainBase - 2.6f
                    val switchToMainThreshold = mainBase - 0.8f
                    val wantUltrawide = ultrawideLens != null && if (currentlyOnUw) {
                        targetMm < switchToMainThreshold
                    } else {
                        targetMm < switchToUwThreshold
                    }
                    if (wantUltrawide && ultrawideLens != null) {
                        if (!currentlyOnUw) {
                            pendingCropForLensSwitch = 1.0f
                            selectedLens = ultrawideLens
                        }
                    } else {
                        val nextCrop = (targetMm / mainBase).coerceIn(1.0f, 3.0f)
                        savedMainCropFactor = nextCrop
                        if (mainRearLens != null && selectedLens?.stableKey != mainRearLens.stableKey) {
                            pendingCropForLensSwitch = nextCrop
                            selectedLens = mainRearLens
                        } else {
                            cropFactor = nextCrop
                        }
                    }
                },
                onOpenCreativeMenu = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    topBarPillMode = TopBarPillMode.NONE
                    zoomSliderActive = false
                    expandedTool = ExpandedPillTool.MENU
                    deckMode = CameraDeckMode.CREATIVE_MENU
                },
                onOpenFilmStrip = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    topBarPillMode = TopBarPillMode.NONE
                    zoomSliderActive = false
                    expandedTool = ExpandedPillTool.MENU
                    deckMode = CameraDeckMode.FILM_STRIP
                },
                onOpenLensDeck = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    topBarPillMode = TopBarPillMode.NONE
                    zoomSliderActive = false
                    expandedTool = ExpandedPillTool.MENU
                    deckMode = CameraDeckMode.LENS
                },
                onOpenQuickControls = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    topBarPillMode = TopBarPillMode.NONE
                    zoomSliderActive = false
                    expandedTool = ExpandedPillTool.MENU
                    deckMode = CameraDeckMode.QUICK_CONTROLS
                },
                onCloseDeck = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    dismissAllPanels()
                },
                gridOverlayOn = gridOverlayOn,
                onToggleGridOverlay = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    gridOverlayOn = !gridOverlayOn
                },
                dateStampOn = dateStampOn,
                dateStampFormatId = activeDateStampFormat.id,
                onToggleDateStamp = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeDateStampMode = if (dateStampOn) DateStampMode.OFF else DateStampMode.CAPTURE_DATE
                },
                onSelectDateFormat = { fmtId ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeDateStampFormat = DateStampFormat.fromId(fmtId)
                },
                timerSeconds = activeTimerSeconds,
                onSelectTimerSeconds = { sec ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeTimerSeconds = sec
                },
                manual3A = manual3A,
                onManual3AChange = { manual3A = it },
                shutterExp = shutterExp,
                onShutterExpChange = { shutterExp = it },
                onResetExposureControls = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    manual3A = manual3A.copy(
                        evCompSteps = 0,
                        manualExposureEnabled = false,
                        manualFocusEnabled = false,
                        focusDistanceDiopters = 0.0f
                    )
                    shutterExp = -6f
                },
                activeLensPrefId = activeLensPrefId,
                resolvedLens = resolvedPatentLens,
                activeOpticalStopF = activeOpticalStopF,
                onSelectLensPrefId = { prefId ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                onSelectLensProfile = { profile ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val prevLens = resolvedPatentLens
                    activeLensPrefId = profile.id
                    activeOpticalStopF = when {
                        profile.isFixedAperture -> profile.minFNumber
                        prevLens.isFixedAperture -> profile.minFNumber.coerceAtLeast(2.0f)
                        else -> profile.clampStop(activeOpticalStopF)
                    }
                },
                onOpticalStopChange = { activeOpticalStopF = it },
                activeStock = activeStock,
                stockThumbnails = stockThumbnails,
                liveFilmStripAtlasState = liveFilmStripAtlasState,
                isViewingOriginal = isViewingOriginal,
                onViewingOriginalChanged = { held -> isViewingOriginal = held },
                onSelectStock = { nextStock ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                iconRotation = iconRotation
            )

            Spacer(modifier = Modifier.height(8.dp))

            CameraShutterRow(
                latestThumbBitmap = latestThumbBitmap,
                iconRotation = iconRotation,
                isFlashPrecaptureActive = isFlashPrecaptureActive,
                isCaptureInProgress = isCaptureInProgress,
                isTimerCountingDown = timerCountdownRemaining > 0,
                shutterTriggered = shutterPressed,
                canFlipCamera = canFlipCamera,
                onOpenFilmRoll = {
                    cancelTimerCountdown()
                    onOpenFilmRoll()
                },
                onShutterClick = { triggerShutterCapture() },
                onFlipCamera = {
                    cancelTimerCountdown()
                    zoomSliderActive = false
                    val current = selectedLens
                    selectedLens = if (current?.facing == LensFacing.FRONT) {
                        rearLenses.firstOrNull { it.label == "1x" } ?: rearLenses.firstOrNull()
                    } else {
                        frontLens
                    }
                },
                onFilmRollThumbCenterMeasured = onFilmRollThumbCenterMeasured
            )
        }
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
