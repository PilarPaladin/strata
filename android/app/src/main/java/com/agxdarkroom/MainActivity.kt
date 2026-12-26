package com.agxdarkroom

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agxdarkroom.ui.camera.CameraViewfinderScreen
import com.agxdarkroom.ui.darkroom.DarkroomScreen
import com.agxdarkroom.ui.darkroom.DarkroomViewModel
import com.agxdarkroom.ui.filmroll.FilmRollConfirmDialogs
import com.agxdarkroom.ui.filmroll.FilmRollScreen
import com.agxdarkroom.ui.filmroll.FilmRollViewModel
import com.agxdarkroom.ui.filmroll.FullScreenPhotoViewer
import com.agxdarkroom.ui.microscope.MicroscopeScreen
import com.agxdarkroom.ui.theme.AgxDarkroomTheme
import com.agxdarkroom.ui.theme.StrataMotion
import com.agxdarkroom.ui.theme.StrataTheme

private enum class AgxRoute {
    CAMERA,
    FILM_ROLL,
    PHOTO_VIEWER,
    DARKROOM,
    MICROSCOPE
}

class MainActivity : ComponentActivity() {
    @Volatile
    private var volumeShutterHandler: (() -> Unit)? = null
    private val consumedVolumeKeys = mutableSetOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AgxDarkroomTheme {
                AgxDarkroomRoot(
                    onRegisterVolumeShutter = { handler -> volumeShutterHandler = handler }
                )
            }
        }
    }

    override fun onPause() {
        consumedVolumeKeys.clear()
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val handler = volumeShutterHandler
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (handler != null) {
                        consumedVolumeKeys.add(keyCode)
                        if (event.repeatCount == 0) {
                            handler()
                        }
                        return true
                    }
                }
                KeyEvent.ACTION_UP -> {
                    if (consumedVolumeKeys.remove(keyCode) || handler != null) {
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

@Composable
private fun AgxDarkroomRoot(
    onRegisterVolumeShutter: ((() -> Unit)?) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val lifecycleOwner = LocalLifecycleOwner.current
    val darkroomViewModel: DarkroomViewModel = viewModel()
    val filmRollViewModel: FilmRollViewModel = viewModel()

    // Config-change safe true standalone route stack
    var currentRouteName by rememberSaveable { mutableStateOf(AgxRoute.CAMERA.name) }
    var darkroomReturnRouteName by rememberSaveable { mutableStateOf(AgxRoute.PHOTO_VIEWER.name) }
    var microscopeInitU by rememberSaveable { mutableFloatStateOf(0.5f) }
    var microscopeInitV by rememberSaveable { mutableFloatStateOf(0.5f) }
    var permissionRequestCount by rememberSaveable { mutableIntStateOf(0) }

    val currentRoute = AgxRoute.entries.firstOrNull { it.name == currentRouteName } ?: AgxRoute.CAMERA
    val darkroomReturnRoute = AgxRoute.entries.firstOrNull { it.name == darkroomReturnRouteName } ?: AgxRoute.PHOTO_VIEWER

    val filmRollUi by filmRollViewModel.uiState.collectAsState()
    val visibleNegatives by filmRollViewModel.visibleNegatives.collectAsState()
    val darkroomUi by darkroomViewModel.uiState.collectAsState()

    // Keep screen awake strictly while Full-Res MC develop or Studio Develop export is actively running (P0 #2)
    val keepScreenOn = darkroomUi.bathStatus.isActive ||
        darkroomUi.isExporting ||
        filmRollUi.exportProgress.active
    DisposableEffect(context, keepScreenOn) {
        val window = (context as? Activity)?.window
        if (keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    var isActivityStarted by rememberSaveable { mutableStateOf(true) }
    var hasCameraPermission by rememberSaveable {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) permissionRequestCount += 1
    }

    // Re-check permission on return from App Settings + track Activity ON_START/ON_STOP for GPU yielding
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isActivityStarted = true
                    hasCameraPermission = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                }
                Lifecycle.Event.ON_STOP -> {
                    isActivityStarted = false
                    app.releaseForegroundIdleVramIfNotExporting()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Yield background NegativeThumbnailWorker GPU ONLY while foreground Darkroom/Microscope is started!
    LaunchedEffect(currentRoute, isActivityStarted) {
        val fgActive = isActivityStarted && (currentRoute == AgxRoute.DARKROOM || currentRoute == AgxRoute.MICROSCOPE)
        darkroomViewModel.onDarkroomVisibilityChanged(fgActive)
    }

    // Ensure hardware volume shutter is strictly disabled whenever Camera is not the active route,
    // and reclaim idle Darkroom bitmaps + Vulkan working VRAM upon returning to Camera (P0 #9).
    LaunchedEffect(currentRoute) {
        if (currentRoute != AgxRoute.CAMERA) {
            onRegisterVolumeShutter(null)
        } else {
            darkroomViewModel.releaseTransientMemoryOnLeave()
        }
    }

    fun exitDarkroomToReturnRoute() {
        val state = darkroomViewModel.uiState.value
        val editedId = state.activeNegativeId
        darkroomViewModel.flushRecipeToRoom(regenerateThumbnails = true)
        if (editedId != null) {
            filmRollViewModel.seedEditedPreview(
                negativeId = editedId,
                recipe = state.controls.toNegativeRecipe(),
                positiveBitmap = state.positiveMicroscopeBitmap ?: state.primaryBitmap
            )
            filmRollViewModel.updateActiveViewerPhoto(editedId)
            currentRouteName = AgxRoute.PHOTO_VIEWER.name
        } else {
            currentRouteName = darkroomReturnRoute.name
        }
    }

    BackHandler(enabled = currentRoute != AgxRoute.CAMERA) {
        when (currentRoute) {
            AgxRoute.MICROSCOPE -> currentRouteName = AgxRoute.DARKROOM.name
            AgxRoute.DARKROOM -> exitDarkroomToReturnRoute()
            AgxRoute.PHOTO_VIEWER -> currentRouteName = AgxRoute.FILM_ROLL.name
            AgxRoute.FILM_ROLL -> currentRouteName = AgxRoute.CAMERA.name
            AgxRoute.CAMERA -> Unit
        }
    }

    // Measured root-relative origin of the circular bottom-left Film Roll thumbnail for 360ms expansion
    var rootWidthPx by remember { mutableFloatStateOf(1f) }
    var rootHeightPx by remember { mutableFloatStateOf(1f) }
    var filmRollOriginX by remember { mutableFloatStateOf(0.14f) }
    var filmRollOriginY by remember { mutableFloatStateOf(0.88f) }

    val filmRollOrigin = TransformOrigin(
        pivotFractionX = filmRollOriginX.coerceIn(0.05f, 0.95f),
        pivotFractionY = filmRollOriginY.coerceIn(0.05f, 0.95f)
    )
    val viewerOrigin = filmRollUi.viewerTransformOrigin
    val oneUiOpenEasing = StrataMotion.OneUiEasing
    val oneUiCloseEasing = StrataMotion.OneUiExitEasing

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataTheme.colors.canvas)
            .onSizeChanged { size ->
                if (size.width > 0) rootWidthPx = size.width.toFloat()
                if (size.height > 0) rootHeightPx = size.height.toFloat()
                filmRollViewModel.updateScreenSize(size.width.toFloat(), size.height.toFloat())
            }
    ) {
        AnimatedContent(
            targetState = currentRoute,
            transitionSpec = {
                when {
                    initialState == AgxRoute.CAMERA && targetState == AgxRoute.FILM_ROLL -> {
                        (scaleIn(
                            initialScale = 0.10f,
                            transformOrigin = filmRollOrigin,
                            animationSpec = tween(durationMillis = 360, easing = oneUiOpenEasing)
                        ) + fadeIn(tween(durationMillis = 260, easing = oneUiOpenEasing))) togetherWith
                            fadeOut(tween(durationMillis = 240, easing = oneUiOpenEasing))
                    }
                    initialState == AgxRoute.FILM_ROLL && targetState == AgxRoute.CAMERA -> {
                        fadeIn(tween(durationMillis = 260, easing = oneUiCloseEasing)) togetherWith
                            (scaleOut(
                                targetScale = 0.10f,
                                transformOrigin = filmRollOrigin,
                                animationSpec = tween(durationMillis = 300, easing = oneUiCloseEasing)
                            ) + fadeOut(tween(durationMillis = 260, easing = oneUiCloseEasing)))
                    }
                    // Grid tile -> Standalone Full-Screen Photo Viewer (tile-origin zoom-open)
                    initialState == AgxRoute.FILM_ROLL && targetState == AgxRoute.PHOTO_VIEWER -> {
                        (scaleIn(
                            initialScale = 0.18f,
                            transformOrigin = viewerOrigin,
                            animationSpec = tween(durationMillis = 300, easing = oneUiOpenEasing)
                        ) + fadeIn(tween(durationMillis = 220, easing = oneUiOpenEasing))) togetherWith
                            fadeOut(tween(durationMillis = 180, easing = oneUiOpenEasing))
                    }
                    // Standalone Full-Screen Photo Viewer -> Grid tile (tile-origin collapse)
                    initialState == AgxRoute.PHOTO_VIEWER && targetState == AgxRoute.FILM_ROLL -> {
                        fadeIn(tween(durationMillis = 200, easing = oneUiCloseEasing)) togetherWith
                            (scaleOut(
                                targetScale = 0.18f,
                                transformOrigin = viewerOrigin,
                                animationSpec = tween(durationMillis = 260, easing = oneUiCloseEasing)
                            ) + fadeOut(tween(durationMillis = 210, easing = oneUiCloseEasing)))
                    }
                    // Direct PHOTO_VIEWER <-> DARKROOM clean crossfade (ZERO tile-open replay!)
                    (initialState == AgxRoute.PHOTO_VIEWER && targetState == AgxRoute.DARKROOM) ||
                        (initialState == AgxRoute.DARKROOM && targetState == AgxRoute.PHOTO_VIEWER) -> {
                        fadeIn(tween(durationMillis = 190, easing = oneUiOpenEasing)) togetherWith
                            fadeOut(tween(durationMillis = 150, easing = oneUiCloseEasing))
                    }
                    targetState == AgxRoute.MICROSCOPE -> {
                        (fadeIn(tween(220)) + scaleIn(initialScale = 0.92f, animationSpec = tween(220))) togetherWith
                            fadeOut(tween(160))
                    }
                    initialState == AgxRoute.MICROSCOPE -> {
                        fadeIn(tween(200)) togetherWith
                            (fadeOut(tween(180)) + scaleOut(targetScale = 0.92f, animationSpec = tween(180)))
                    }
                    else -> {
                        fadeIn(tween(200)) togetherWith fadeOut(tween(150))
                    }
                }
            },
            label = "agxRouteTransition"
        ) { route ->
            when (route) {
                AgxRoute.CAMERA -> CameraViewfinderScreen(
                    hasCameraPermission = hasCameraPermission,
                    permissionRequestCount = permissionRequestCount,
                    onRequestCameraPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    onOpenFilmRoll = { currentRouteName = AgxRoute.FILM_ROLL.name },
                    onFilmRollThumbCenterMeasured = { cx, cy ->
                        if (rootWidthPx > 1f && rootHeightPx > 1f) {
                            filmRollOriginX = (cx / rootWidthPx).coerceIn(0.05f, 0.95f)
                            filmRollOriginY = (cy / rootHeightPx).coerceIn(0.05f, 0.95f)
                        }
                    },
                    onRegisterVolumeShutter = onRegisterVolumeShutter
                )

                AgxRoute.FILM_ROLL -> FilmRollScreen(
                    viewModel = filmRollViewModel,
                    onBackToCamera = { currentRouteName = AgxRoute.CAMERA.name },
                    onOpenPhotoViewer = { _ -> currentRouteName = AgxRoute.PHOTO_VIEWER.name },
                    onImportExternalDngUri = { uri ->
                        darkroomReturnRouteName = AgxRoute.FILM_ROLL.name
                        darkroomViewModel.loadDngFromUri(uri)
                        currentRouteName = AgxRoute.DARKROOM.name
                    }
                )

                AgxRoute.PHOTO_VIEWER -> {
                    if (!filmRollUi.hasLoadedInitialList) {
                        // Process-death safe wait (P0 #3): allow Room Flow to emit before deciding list is empty
                        Box(modifier = Modifier.fillMaxSize().background(StrataTheme.colors.canvas))
                    } else {
                        val anchorId = filmRollUi.activeViewerPhotoId
                            ?: visibleNegatives.firstOrNull()?.id
                        if (anchorId == null || visibleNegatives.isEmpty()) {
                            LaunchedEffect(Unit) { currentRouteName = AgxRoute.FILM_ROLL.name }
                        } else {
                            FullScreenPhotoViewer(
                                negatives = visibleNegatives,
                                initialAnchorId = anchorId,
                                initialGridMode = filmRollUi.lightboxMode,
                                isRecycleBinMode = filmRollUi.inRecycleBin,
                                deviceLenses = filmRollUi.deviceLenses,
                                pipelineManager = app.pipelineManager,
                                isBusy = filmRollUi.exportProgress.active,
                                onDismiss = { currentRouteName = AgxRoute.FILM_ROLL.name },
                                onToggleFavorite = { filmRollViewModel.toggleFavorite(it) },
                                onEditInDarkroom = { target ->
                                    darkroomReturnRouteName = AgxRoute.PHOTO_VIEWER.name
                                    filmRollViewModel.updateActiveViewerPhoto(target.id)
                                    darkroomViewModel.openNegative(target)
                                    currentRouteName = AgxRoute.DARKROOM.name
                                },
                                onSaveQuickToStrata = { target ->
                                    filmRollViewModel.saveQuickToStrata(target)
                                },
                                onSaveStudioToStrata = { target ->
                                    filmRollViewModel.saveStudioToStrata(target)
                                },
                                onQuickDevelop = { target ->
                                    currentRouteName = AgxRoute.FILM_ROLL.name
                                    filmRollViewModel.quickDevelop(target)
                                },
                                onStudioDevelop = { target ->
                                    currentRouteName = AgxRoute.FILM_ROLL.name
                                    filmRollViewModel.studioDevelop(target)
                                },
                                onExportOriginalDng = { target ->
                                    currentRouteName = AgxRoute.FILM_ROLL.name
                                    filmRollViewModel.exportOriginalDng(target)
                                },
                                onRequestDelete = { filmRollViewModel.requestDelete(it) },
                                onRestoreFromRecycleBin = { target ->
                                    filmRollViewModel.restoreFromRecycleBin(target) {
                                        currentRouteName = AgxRoute.FILM_ROLL.name
                                    }
                                },
                                onChangeStock = { target, stock -> filmRollViewModel.changeStock(target, stock.id) },
                                onChangeLens = { target, lensPrefId -> filmRollViewModel.changeLens(target, lensPrefId) },
                                onActivePhotoChanged = { activeId -> filmRollViewModel.updateActiveViewerPhoto(activeId) },
                                onError = { msg -> filmRollViewModel.showBanner(msg) }
                            )
                        }
                    }
                }

                AgxRoute.DARKROOM -> DarkroomScreen(
                    viewModel = darkroomViewModel,
                    onBack = { exitDarkroomToReturnRoute() },
                    onOpenMicroscope = { u, v ->
                        microscopeInitU = u
                        microscopeInitV = v
                        currentRouteName = AgxRoute.MICROSCOPE.name
                    }
                )

                AgxRoute.MICROSCOPE -> {
                    LaunchedEffect(darkroomUi.isLoadingDng, darkroomUi.metadata, darkroomUi.activeNegativeId, darkroomUi.activeDngPath) {
                        if (!darkroomUi.isLoadingDng &&
                            darkroomUi.metadata == null &&
                            darkroomUi.activeNegativeId == null &&
                            darkroomUi.activeDngPath == null
                        ) {
                            currentRouteName = AgxRoute.DARKROOM.name
                        }
                    }
                    MicroscopeScreen(
                        pipelineManager = app.pipelineManager,
                        renderRequest = darkroomViewModel.getCurrentRenderRequest(forcePositive = true),
                        previewBitmap = darkroomUi.positiveMicroscopeBitmap ?: darkroomUi.primaryBitmap,
                        hasLoadedNegative = darkroomUi.metadata != null,
                        initialU = microscopeInitU,
                        initialV = microscopeInitV,
                        onBack = { currentRouteName = AgxRoute.DARKROOM.name }
                    )
                }
            }
        }
    }

    // Shared One UI 9 Delete / Recycle Bin confirmation dialogs across FILM_ROLL & PHOTO_VIEWER
    FilmRollConfirmDialogs(
        viewModel = filmRollViewModel,
        onViewerShouldExit = {
            if (currentRoute == AgxRoute.PHOTO_VIEWER) {
                currentRouteName = AgxRoute.FILM_ROLL.name
            }
        }
    )
}
