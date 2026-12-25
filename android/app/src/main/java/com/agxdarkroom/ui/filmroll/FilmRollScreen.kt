package com.agxdarkroom.ui.filmroll

import android.content.Context
import android.hardware.camera2.CameraManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.AboutStrataSheet
import com.agxdarkroom.ui.darkroom.DarkroomMath
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class LightboxViewMode { NEGATIVE, POSITIVE }

private data class RollExportProgress(
    val active: Boolean = false,
    val label: String = "",
    val progress01: Float = 0f,
    val stageLabel: String = "",
    val crystals: Long = 0L
)

@Composable
fun FilmRollScreen(
    onBackToCamera: () -> Unit,
    onOpenInDarkroom: (NegativeEntity) -> Unit,
    onImportExternalDngUri: (Uri) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val scope = rememberCoroutineScope()

    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val allNegatives by app.vaultRepository.observeNegatives().collectAsState(initial = emptyList())

    var lightboxModeName by remember {
        mutableStateOf(
            if (app.preferences.filmRollShowPositive) LightboxViewMode.POSITIVE.name else LightboxViewMode.NEGATIVE.name
        )
    }
    val lightboxMode = LightboxViewMode.entries.firstOrNull { it.name == lightboxModeName } ?: LightboxViewMode.NEGATIVE

    LaunchedEffect(lightboxMode) {
        app.preferences.filmRollShowPositive = (lightboxMode == LightboxViewMode.POSITIVE)
    }

    // Pinch-to-zoom grid density across 3 (zoomed in) .. 6 (zoomed out) columns
    var gridColumns by rememberSaveable { mutableIntStateOf(3) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }

    val visibleNegatives = remember(allNegatives, favoritesOnly) {
        if (favoritesOnly) allNegatives.filter { it.isPinned } else allNegatives
    }
    val dateSections = remember(visibleNegatives) { groupNegativesByDate(visibleNegatives) }

    // Full-Screen One UI 9 Photo Viewer state
    var viewerAnchorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingDeleteEntity by remember { mutableStateOf<NegativeEntity?>(null) }
    var overflowExpanded by remember { mutableStateOf(false) }
    var showAutoPurgeSheet by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var exportProgress by remember { mutableStateOf(RollExportProgress()) }
    var deviceLenses by remember { mutableStateOf<List<VerifiedRawLens>>(emptyList()) }

    fun showBanner(msg: String) {
        statusBanner = msg
    }

    LaunchedEffect(statusBanner) {
        if (!statusBanner.isNullOrBlank()) {
            delay(4200)
            statusBanner = null
        }
    }

    LaunchedEffect(Unit) {
        deviceLenses = withContext(Dispatchers.Default) {
            runCatching {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                RawLensDiscovery.discoverVerifiedRawLenses(cm)
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(visibleNegatives.size) {
        if (visibleNegatives.isEmpty() && viewerAnchorId != null) {
            viewerAnchorId = null
        }
    }

    fun cancelAndReturn() {
        if (exportProgress.active) {
            app.pipelineManager.cancelCurrentRender()
            exportProgress = RollExportProgress()
        }
        onBackToCamera()
    }

    BackHandler(enabled = exportProgress.active && viewerAnchorId == null) {
        cancelAndReturn()
    }

    DisposableEffect(Unit) {
        onDispose {
            if (exportProgress.active) {
                app.pipelineManager.cancelCurrentRender()
            }
        }
    }

    val dngPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching { onImportExternalDngUri(uri) }
                .onFailure { t -> showBanner(StrataCrashReporter.formatNonFatalMessage("Import failed", t)) }
        }
    }

    val totalBytes = remember(allNegatives) { allNegatives.sumOf { it.fileSizeBytes.coerceAtLeast(0L) } }
    val visibleBytes = remember(visibleNegatives) { visibleNegatives.sumOf { it.fileSizeBytes.coerceAtLeast(0L) } }
    val visibleSizeMb = (visibleBytes / (1024.0 * 1024.0)).roundToInt()
    val favoriteCount = remember(allNegatives) { allNegatives.count { it.isPinned } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            FilmRollTopBar(
                photoCount = visibleNegatives.size,
                totalSizeMb = visibleSizeMb,
                favoritesOnly = favoritesOnly,
                lightboxMode = lightboxMode,
                overflowMenuExpanded = overflowExpanded,
                onBackClick = { cancelAndReturn() },
                onOverflowMenuExpandedChange = { overflowExpanded = it },
                onSelectLightboxMode = { mode -> lightboxModeName = mode.name },
                onToggleFavoritesOnly = { favoritesOnly = !favoritesOnly },
                onImportDngClick = { dngPicker.launch(arrayOf("*/*")) },
                onOpenAutoPurge = { showAutoPurgeSheet = true },
                onOpenAbout = { showAboutSheet = true }
            )

            // Live Full-Physics Monte Carlo / Hybrid Export Progress Card (accentPrimary, zero royal blue)
            AnimatedVisibility(visible = exportProgress.active) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .clip(shapes.sheetGroup)
                        .background(colors.surfaceSheetGroup)
                        .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val pct = (exportProgress.progress01 * 100f).roundToInt()
                        val crystalTag = if (exportProgress.crystals > 0L) {
                            " · ${DarkroomMath.formatCrystalCount(exportProgress.crystals)}"
                        } else {
                            ""
                        }
                        Text(
                            text = "${exportProgress.label} · $pct%$crystalTag",
                            style = typography.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Cancel",
                            style = typography.captionTabular,
                            color = colors.danger,
                            modifier = Modifier
                                .clickable {
                                    app.pipelineManager.cancelCurrentRender()
                                    exportProgress = RollExportProgress()
                                    showBanner("Export cancelled")
                                }
                                .padding(start = 10.dp)
                        )
                    }
                    if (exportProgress.stageLabel.isNotBlank()) {
                        Text(
                            text = exportProgress.stageLabel,
                            style = typography.caption,
                            color = colors.textSecondary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { exportProgress.progress01.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = colors.accentPrimary,
                        trackColor = colors.surfaceCapsule
                    )
                }
            }

            // Human-Readable Status / Non-Fatal Error Banner
            AnimatedVisibility(visible = !statusBanner.isNullOrBlank() && !exportProgress.active) {
                statusBanner?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                            .clip(shapes.sheetGroup)
                            .background(colors.surfaceSheetGroup)
                            .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
                            .clickable { statusBanner = null }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = msg,
                            style = typography.captionTabular,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "Dismiss",
                            style = typography.caption,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(start = 10.dp)
                        )
                    }
                }
            }

            if (visibleNegatives.isEmpty()) {
                FilmRollEmptyState(
                    favoritesFilterActive = favoritesOnly && allNegatives.isNotEmpty(),
                    onOpenCamera = { cancelAndReturn() },
                    onImportDng = { dngPicker.launch(arrayOf("*/*")) },
                    onClearFavoritesFilter = { favoritesOnly = false }
                )
            } else {
                ZoomableFilmRollGrid(
                    dateSections = dateSections,
                    gridColumns = gridColumns,
                    onGridColumnsChange = { gridColumns = it.coerceIn(3, 6) },
                    lightboxMode = lightboxMode,
                    onSelectNegative = { id -> viewerAnchorId = id }
                )
            }
        }

        // True Full-Screen One UI 9 Photo Viewer Overlay
        val anchorId = viewerAnchorId
        AnimatedVisibility(
            visible = anchorId != null && visibleNegatives.isNotEmpty(),
            enter = fadeIn(motion.mediumTween()) + scaleIn(initialScale = 0.96f, animationSpec = motion.mediumTween()),
            exit = fadeOut(motion.exitTween()) + scaleOut(targetScale = 0.96f, animationSpec = motion.exitTween())
        ) {
            if (anchorId != null && visibleNegatives.isNotEmpty()) {
                FullScreenPhotoViewer(
                    negatives = visibleNegatives,
                    initialAnchorId = anchorId,
                    initialGridMode = lightboxMode,
                    deviceLenses = deviceLenses,
                    pipelineManager = app.pipelineManager,
                    isBusy = exportProgress.active,
                    onDismiss = { viewerAnchorId = null },
                    onToggleFavorite = { target ->
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                app.vaultRepository.toggleFavorite(target.id, target.isPinned)
                            }.onFailure { t ->
                                withContext(Dispatchers.Main) {
                                    showBanner(StrataCrashReporter.formatNonFatalMessage("Could not update favorite", t))
                                }
                            }
                        }
                    },
                    onEditInDarkroom = { target ->
                        viewerAnchorId = null
                        onOpenInDarkroom(target)
                    },
                    onQuickSaveHybrid = { target ->
                        viewerAnchorId = null
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Quick Save · Hybrid",
                                progress01 = 0.5f,
                                stageLabel = "Rendering 8-bit Display P3 HEIC…"
                            )
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.quickSaveHybridToGallery(
                                    entity = target,
                                    pipeline = app.pipelineManager,
                                    bitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3
                                )
                            }
                            exportProgress = RollExportProgress()
                            showBanner(
                                if (outcome.ok) {
                                    "Saved to Gallery (8b P3 HEIC) · ${outcome.byteSize / 1024} KB"
                                } else {
                                    outcome.error.ifBlank { "Quick Save failed" }
                                }
                            )
                        }
                    },
                    onDevelopMonteCarlo = { target ->
                        viewerAnchorId = null
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Full Physics · Monte Carlo",
                                progress01 = 0.02f,
                                stageLabel = "Initializing 16B crystal simulation…"
                            )
                            val progressCb = DevelopmentPassCallback { update ->
                                exportProgress = RollExportProgress(
                                    active = true,
                                    label = "Full Physics · Monte Carlo",
                                    progress01 = update.progress01,
                                    stageLabel = update.stageLabel,
                                    crystals = update.cumulativeCrystals
                                )
                            }
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.developMonteCarloToGallery(
                                    entity = target,
                                    pipeline = app.pipelineManager,
                                    bitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3,
                                    onProgress = progressCb
                                )
                            }
                            exportProgress = RollExportProgress()
                            showBanner(
                                if (outcome.ok) {
                                    "Developed Full Physics 8b P3 HEIC · ${outcome.byteSize / 1024} KB"
                                } else {
                                    outcome.error.ifBlank { "Monte Carlo export failed" }
                                }
                            )
                        }
                    },
                    onRequestDelete = { target -> pendingDeleteEntity = target },
                    onChangeStock = { target, newStock ->
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                val nextRecipe = target.toRecipe().copy(stockId = newStock.id)
                                app.vaultRepository.saveRecipe(target.id, nextRecipe, regenerateThumbnails = true)
                            }.onFailure { t ->
                                withContext(Dispatchers.Main) {
                                    showBanner(StrataCrashReporter.formatNonFatalMessage("Stock update failed", t))
                                }
                            }
                        }
                    },
                    onChangeLens = { target, lensPrefId ->
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                val resolved = LensProfile.resolveForStock(lensPrefId, target.stockId)
                                val nextStop = if (resolved == LensProfile.NATIVE_OFF) {
                                    target.opticalStopF.coerceIn(1.4f, 8.0f)
                                } else {
                                    resolved.clampStop(target.opticalStopF)
                                }
                                val nextRecipe = target.toRecipe().copy(
                                    lensProfileId = resolved.id,
                                    opticalStopF = nextStop
                                )
                                app.vaultRepository.saveRecipe(target.id, nextRecipe, regenerateThumbnails = true)
                            }.onFailure { t ->
                                withContext(Dispatchers.Main) {
                                    showBanner(StrataCrashReporter.formatNonFatalMessage("Optics update failed", t))
                                }
                            }
                        }
                    },
                    onError = { msg -> scope.launch(Dispatchers.Main) { showBanner(msg) } }
                )
            }
        }
    }

    // Delete Confirmation One UI Bottom Sheet
    pendingDeleteEntity?.let { target ->
        DeleteNegativeSheet(
            isFavorite = target.isPinned,
            onConfirmDelete = {
                pendingDeleteEntity = null
                if (visibleNegatives.size <= 1) {
                    viewerAnchorId = null
                }
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        app.vaultRepository.deleteNegative(target)
                    }.onFailure { t ->
                        withContext(Dispatchers.Main) {
                            showBanner(StrataCrashReporter.formatNonFatalMessage("Delete failed", t))
                        }
                    }
                }
                showBanner("Negative removed from Film Roll")
            },
            onDismiss = { pendingDeleteEntity = null }
        )
    }

    // Redesigned One UI Auto-Purge Policy Sheet
    if (showAutoPurgeSheet) {
        AutoPurgeSheet(
            initial = app.preferences.purgePolicy,
            usedBytes = totalBytes,
            totalCount = allNegatives.size,
            favoriteCount = favoriteCount,
            onDismiss = { showAutoPurgeSheet = false },
            onSave = { policy ->
                app.preferences.purgePolicy = policy
                showAutoPurgeSheet = false
                val ageLabel = if (policy.autoPurgeDays == 0) "Off" else "${policy.autoPurgeDays}d"
                val capLabel = if (policy.maxStorageCapMb == 0) "Unlimited" else "${policy.maxStorageCapMb} MB"
                showBanner("Auto-Purge saved · $ageLabel · Cap $capLabel")
            },
            onRunNow = { policy ->
                app.preferences.purgePolicy = policy
                showAutoPurgeSheet = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { app.vaultRepository.runAutoPurgeNow() }
                    }
                    result.onSuccess { removed ->
                        showBanner("Purged $removed non-favorite DNG(s); Favorites & Gallery preserved")
                    }.onFailure { t ->
                        showBanner(StrataCrashReporter.formatNonFatalMessage("Auto-Purge failed", t))
                    }
                }
            }
        )
    }

    // Redesigned One UI About Strata Sheet
    if (showAboutSheet) {
        AboutStrataSheet(onDismiss = { showAboutSheet = false })
    }
}
