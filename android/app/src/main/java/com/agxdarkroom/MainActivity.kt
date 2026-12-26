package com.agxdarkroom

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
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
import com.agxdarkroom.ui.filmroll.FilmRollScreen
import com.agxdarkroom.ui.microscope.MicroscopeScreen
import com.agxdarkroom.ui.theme.AgxDarkroomTheme
import com.agxdarkroom.ui.theme.StrataMotion
import com.agxdarkroom.ui.theme.StrataTheme

private enum class AgxRoute {
    CAMERA,
    FILM_ROLL,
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
    val lifecycleOwner = LocalLifecycleOwner.current
    val darkroomViewModel: DarkroomViewModel = viewModel()

    // Config-change safe navigation state (rememberSaveable)
    var currentRouteName by rememberSaveable { mutableStateOf(AgxRoute.CAMERA.name) }
    var darkroomReturnRouteName by rememberSaveable { mutableStateOf(AgxRoute.FILM_ROLL.name) }
    var filmRollViewerAnchorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var microscopeInitU by rememberSaveable { mutableFloatStateOf(0.5f) }
    var microscopeInitV by rememberSaveable { mutableFloatStateOf(0.5f) }
    var permissionRequestCount by rememberSaveable { mutableIntStateOf(0) }

    val currentRoute = AgxRoute.entries.firstOrNull { it.name == currentRouteName } ?: AgxRoute.CAMERA
    val darkroomReturnRoute = AgxRoute.entries.firstOrNull { it.name == darkroomReturnRouteName } ?: AgxRoute.FILM_ROLL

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

    // Ensure hardware volume shutter is strictly disabled whenever Camera is not the active route
    LaunchedEffect(currentRoute) {
        if (currentRoute != AgxRoute.CAMERA) {
            onRegisterVolumeShutter(null)
        }
    }

    BackHandler(enabled = currentRoute != AgxRoute.CAMERA) {
        when (currentRoute) {
            AgxRoute.MICROSCOPE -> currentRouteName = AgxRoute.DARKROOM.name
            AgxRoute.DARKROOM -> {
                darkroomViewModel.flushRecipeToRoom(regenerateThumbnails = true)
                val editedId = darkroomViewModel.uiState.value.activeNegativeId
                if (editedId != null && darkroomReturnRoute == AgxRoute.FILM_ROLL) {
                    filmRollViewerAnchorId = editedId
                }
                currentRouteName = darkroomReturnRoute.name
            }
            AgxRoute.FILM_ROLL -> {
                filmRollViewerAnchorId = null
                currentRouteName = AgxRoute.CAMERA.name
            }
            AgxRoute.CAMERA -> Unit
        }
    }

    // Measured root-relative origin of the circular bottom-left Film Roll thumbnail for 300ms ease-in expansion
    var rootWidthPx by remember { mutableFloatStateOf(1f) }
    var rootHeightPx by remember { mutableFloatStateOf(1f) }
    var filmRollOriginX by remember { mutableFloatStateOf(0.14f) }
    var filmRollOriginY by remember { mutableFloatStateOf(0.88f) }

    val filmRollOrigin = TransformOrigin(
        pivotFractionX = filmRollOriginX.coerceIn(0.05f, 0.95f),
        pivotFractionY = filmRollOriginY.coerceIn(0.05f, 0.95f)
    )
    val filmRollOpenEasing = StrataMotion.OneUiEasing
    val filmRollCloseEasing = StrataMotion.OneUiExitEasing

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataTheme.colors.canvas)
            .onSizeChanged { size ->
                if (size.width > 0) rootWidthPx = size.width.toFloat()
                if (size.height > 0) rootHeightPx = size.height.toFloat()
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
                            animationSpec = tween(durationMillis = 360, easing = filmRollOpenEasing)
                        ) + fadeIn(tween(durationMillis = 260, easing = filmRollOpenEasing))) togetherWith
                            fadeOut(tween(durationMillis = 240, easing = filmRollOpenEasing))
                    }
                    initialState == AgxRoute.FILM_ROLL && targetState == AgxRoute.CAMERA -> {
                        fadeIn(tween(durationMillis = 260, easing = filmRollCloseEasing)) togetherWith
                            (scaleOut(
                                targetScale = 0.10f,
                                transformOrigin = filmRollOrigin,
                                animationSpec = tween(durationMillis = 300, easing = filmRollCloseEasing)
                            ) + fadeOut(tween(durationMillis = 260, easing = filmRollCloseEasing)))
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
                    viewerAnchorId = filmRollViewerAnchorId,
                    onViewerAnchorIdChange = { filmRollViewerAnchorId = it },
                    onBackToCamera = {
                        filmRollViewerAnchorId = null
                        currentRouteName = AgxRoute.CAMERA.name
                    },
                    onOpenInDarkroom = { entity ->
                        darkroomReturnRouteName = AgxRoute.FILM_ROLL.name
                        filmRollViewerAnchorId = entity.id
                        darkroomViewModel.openNegative(entity)
                        currentRouteName = AgxRoute.DARKROOM.name
                    },
                    onImportExternalDngUri = { uri ->
                        darkroomReturnRouteName = AgxRoute.FILM_ROLL.name
                        darkroomViewModel.loadDngFromUri(uri)
                        currentRouteName = AgxRoute.DARKROOM.name
                    }
                )

                AgxRoute.DARKROOM -> DarkroomScreen(
                    viewModel = darkroomViewModel,
                    onBack = {
                        val editedId = darkroomViewModel.uiState.value.activeNegativeId
                        if (editedId != null && darkroomReturnRoute == AgxRoute.FILM_ROLL) {
                            filmRollViewerAnchorId = editedId
                        }
                        currentRouteName = darkroomReturnRoute.name
                    },
                    onOpenMicroscope = { u, v ->
                        microscopeInitU = u
                        microscopeInitV = v
                        currentRouteName = AgxRoute.MICROSCOPE.name
                    }
                )

                AgxRoute.MICROSCOPE -> {
                    val app = context.applicationContext as AgxDarkroomApp
                    val darkroomUi by darkroomViewModel.uiState.collectAsState()
                    MicroscopeScreen(
                        pipelineManager = app.pipelineManager,
                        renderRequest = darkroomViewModel.getCurrentRenderRequest(forcePositive = true),
                        previewBitmap = darkroomUi.positiveMicroscopeBitmap ?: darkroomUi.primaryBitmap,
                        initialU = microscopeInitU,
                        initialV = microscopeInitV,
                        onBack = { currentRouteName = AgxRoute.DARKROOM.name }
                    )
                }
            }
        }
    }
}
