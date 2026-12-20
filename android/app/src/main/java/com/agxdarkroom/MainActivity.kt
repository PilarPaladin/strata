package com.agxdarkroom

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agxdarkroom.ui.camera.CameraViewfinderScreen
import com.agxdarkroom.ui.components.OneUiPill
import com.agxdarkroom.ui.components.OneUiTokens
import com.agxdarkroom.ui.darkroom.DarkroomScreen
import com.agxdarkroom.ui.darkroom.DarkroomViewModel
import com.agxdarkroom.ui.filmroll.FilmRollScreen
import com.agxdarkroom.ui.theme.AgxDarkroomTheme

private enum class AgxRoute {
    CAMERA,
    FILM_ROLL,
    DARKROOM,
    MICROSCOPE
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AgxDarkroomTheme {
                AgxDarkroomRoot()
            }
        }
    }
}

@Composable
private fun AgxDarkroomRoot() {
    val context = LocalContext.current
    val darkroomViewModel: DarkroomViewModel = viewModel()

    // v3.0 Camera-First Launch (no persistent bottom navigation bar)
    var currentRoute by remember { mutableStateOf(AgxRoute.CAMERA) }
    var darkroomReturnRoute by remember { mutableStateOf(AgxRoute.FILM_ROLL) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Yield background NegativeThumbnailWorker GPU whenever foreground Darkroom or Microscope is active
    LaunchedEffect(currentRoute) {
        darkroomViewModel.onDarkroomVisibilityChanged(
            currentRoute == AgxRoute.DARKROOM || currentRoute == AgxRoute.MICROSCOPE
        )
    }

    BackHandler(enabled = currentRoute != AgxRoute.CAMERA) {
        when (currentRoute) {
            AgxRoute.MICROSCOPE -> currentRoute = AgxRoute.DARKROOM
            AgxRoute.DARKROOM -> {
                darkroomViewModel.flushRecipeToRoom(regenerateThumbnails = true)
                currentRoute = darkroomReturnRoute
            }
            AgxRoute.FILM_ROLL -> currentRoute = AgxRoute.CAMERA
            AgxRoute.CAMERA -> Unit
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTokens.CanvasBlack)
    ) {
        when (currentRoute) {
            AgxRoute.CAMERA -> CameraViewfinderScreen(
                hasCameraPermission = hasCameraPermission,
                onRequestCameraPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                onOpenFilmRoll = { currentRoute = AgxRoute.FILM_ROLL }
            )

            AgxRoute.FILM_ROLL -> FilmRollScreen(
                onBackToCamera = { currentRoute = AgxRoute.CAMERA },
                onOpenInDarkroom = { entity ->
                    darkroomReturnRoute = AgxRoute.FILM_ROLL
                    darkroomViewModel.openNegative(entity)
                    currentRoute = AgxRoute.DARKROOM
                },
                onImportExternalDngUri = { uri ->
                    darkroomReturnRoute = AgxRoute.FILM_ROLL
                    darkroomViewModel.loadDngFromUri(uri)
                    currentRoute = AgxRoute.DARKROOM
                }
            )

            AgxRoute.DARKROOM -> DarkroomScreen(
                viewModel = darkroomViewModel,
                onBack = { currentRoute = darkroomReturnRoute },
                onOpenMicroscope = { currentRoute = AgxRoute.MICROSCOPE }
            )

            AgxRoute.MICROSCOPE -> MicroscopeRouteStub(
                onBack = { currentRoute = AgxRoute.DARKROOM }
            )
        }
    }
}

/**
 * Clean navigation placeholder wired for Commit 5's standalone GrainMicroscopeScreen.kt.
 */
@Composable
private fun MicroscopeRouteStub(
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTokens.CanvasBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_agx_microscope),
            contentDescription = "3D Grain Microscope",
            tint = OneUiTokens.SamsungBlue,
            modifier = Modifier.size(44.dp)
        )
        Text(
            text = "3D Grain Microscope",
            style = OneUiTokens.TitleStyle,
            color = OneUiTokens.TextPrimary,
            modifier = Modifier.padding(top = 12.dp)
        )
        Text(
            text = "60-120 fps interactive 3D emulsion slab renderer lands in Commit 5.",
            style = OneUiTokens.BarLabelStyle,
            color = OneUiTokens.TextSecondary,
            modifier = Modifier.padding(top = 6.dp, bottom = 18.dp)
        )
        OneUiPill(
            label = "Back to Darkroom",
            selected = true,
            onClick = onBack,
            useBlueAccent = true
        )
    }
}
