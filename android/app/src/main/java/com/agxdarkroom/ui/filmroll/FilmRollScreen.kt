package com.agxdarkroom.ui.filmroll

import android.content.Context
import android.hardware.camera2.CameraManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.components.AboutStrataSheet
import com.agxdarkroom.ui.darkroom.DarkroomMath
import com.agxdarkroom.ui.theme.StrataMotion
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

private sealed interface PendingConfirmAction {
    data class MoveToRecycleBin(val entity: NegativeEntity) : PendingConfirmAction
    data class PermanentDelete(val entity: NegativeEntity) : PendingConfirmAction
    data object EmptyRecycleBin : PendingConfirmAction
}

@Composable
fun FilmRollScreen(
    viewerAnchorId: Long? = null,
    onViewerAnchorIdChange: (Long?) -> Unit = {},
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

    val activeNegativesState by app.vaultRepository.observeNegatives().collectAsState(initial = null)
    val trashedNegativesState by app.vaultRepository.observeTrashedNegatives().collectAsState(initial = null)
    val hasLoadedNegatives = activeNegativesState != null
    val activeNegatives = activeNegativesState.orEmpty()
    val trashedNegatives = trashedNegativesState.orEmpty()

    var lightboxModeName by remember {
        mutableStateOf(
            if (app.preferences.filmRollShowPositive) LightboxViewMode.POSITIVE.name else LightboxViewMode.NEGATIVE.name
        )
    }
    val lightboxMode = LightboxViewMode.entries.firstOrNull { it.name == lightboxModeName } ?: LightboxViewMode.NEGATIVE

    LaunchedEffect(lightboxMode) {
        app.preferences.filmRollShowPositive = (lightboxMode == LightboxViewMode.POSITIVE)
    }

    // Pinch-to-zoom grid density across full 1 (hero) .. 6 (overview) columns per row
    var gridColumns by rememberSaveable { mutableIntStateOf(3) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var inRecycleBin by rememberSaveable { mutableStateOf(false) }

    val visibleNegatives = remember(activeNegatives, trashedNegatives, favoritesOnly, inRecycleBin) {
        when {
            inRecycleBin -> trashedNegatives
            favoritesOnly -> activeNegatives.filter { it.isPinned }
            else -> activeNegatives
        }
    }
    val dateSections = remember(visibleNegatives) { groupNegativesByDate(visibleNegatives) }

    // Full-Screen One UI 9 Photo Viewer state (hoisted to root so Darkroom Back returns directly to this photo!)
    var screenWidthPx by remember { mutableFloatStateOf(1f) }
    var screenHeightPx by remember { mutableFloatStateOf(1f) }
    val tileCentersPx = remember { HashMap<Long, Offset>() }
    var viewerOrigin by remember { mutableStateOf(TransformOrigin.Center) }

    fun toNormalizedOrigin(center: Offset?): TransformOrigin {
        if (center == null || screenWidthPx <= 1f || screenHeightPx <= 1f) return TransformOrigin.Center
        return TransformOrigin(
            pivotFractionX = (center.x / screenWidthPx).coerceIn(0.05f, 0.95f),
            pivotFractionY = (center.y / screenHeightPx).coerceIn(0.05f, 0.95f)
        )
    }

    var pendingConfirm by remember { mutableStateOf<PendingConfirmAction?>(null) }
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
        withContext(Dispatchers.IO) {
            runCatching { app.vaultRepository.purgeExpiredRecycleBin() }
        }
        deviceLenses = withContext(Dispatchers.Default) {
            runCatching {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                RawLensDiscovery.discoverVerifiedRawLenses(cm)
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(hasLoadedNegatives, visibleNegatives.size) {
        if (hasLoadedNegatives && visibleNegatives.isEmpty() && viewerAnchorId != null) {
            onViewerAnchorIdChange(null)
        }
    }

    fun handleBackAction() {
        if (inRecycleBin) {
            inRecycleBin = false
            return
        }
        if (exportProgress.active) {
            app.pipelineManager.cancelCurrentRender()
            exportProgress = RollExportProgress()
        }
        onBackToCamera()
    }

    BackHandler(enabled = (inRecycleBin || exportProgress.active) && viewerAnchorId == null) {
        handleBackAction()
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

    val totalActiveBytes = remember(activeNegatives) { activeNegatives.sumOf { it.fileSizeBytes.coerceAtLeast(0L) } }
    val visibleBytes = remember(visibleNegatives) { visibleNegatives.sumOf { it.fileSizeBytes.coerceAtLeast(0L) } }
    val visibleSizeMb = (visibleBytes / (1024.0 * 1024.0)).roundToInt()
    val favoriteCount = remember(activeNegatives) { activeNegatives.count { it.isPinned } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .onSizeChanged { size ->
                if (size.width > 0) screenWidthPx = size.width.toFloat()
                if (size.height > 0) screenHeightPx = size.height.toFloat()
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            FilmRollTopBar(
                photoCount = visibleNegatives.size,
                totalSizeMb = visibleSizeMb,
                favoritesOnly = favoritesOnly,
                inRecycleBin = inRecycleBin,
                trashedCount = trashedNegatives.size,
                lightboxMode = lightboxMode,
                overflowMenuExpanded = overflowExpanded,
                onBackClick = { handleBackAction() },
                onOverflowMenuExpandedChange = { overflowExpanded = it },
                onSelectLightboxMode = { mode -> lightboxModeName = mode.name },
                onToggleFavoritesOnly = { favoritesOnly = !favoritesOnly },
                onOpenRecycleBin = {
                    onViewerAnchorIdChange(null)
                    inRecycleBin = true
                },
                onEmptyRecycleBin = {
                    if (trashedNegatives.isNotEmpty()) {
                        pendingConfirm = PendingConfirmAction.EmptyRecycleBin
                    }
                },
                onImportDngClick = { dngPicker.launch(arrayOf("*/*")) },
                onOpenAutoPurge = { showAutoPurgeSheet = true },
                onOpenAbout = { showAboutSheet = true }
            )

            // Live Export Progress Card (accentPrimary, zero royal blue)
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

            if (!hasLoadedNegatives && viewerAnchorId != null) {
                // Keep clean pure-black canvas while Room emits the list so returning from Darkroom
                // lands directly in FullScreenPhotoViewer without flashing the grid or empty state.
                Box(modifier = Modifier.fillMaxSize().background(colors.canvas))
            } else if (visibleNegatives.isEmpty()) {
                FilmRollEmptyState(
                    favoritesFilterActive = !inRecycleBin && favoritesOnly && activeNegatives.isNotEmpty(),
                    isRecycleBin = inRecycleBin,
                    onOpenCamera = { handleBackAction() },
                    onImportDng = { dngPicker.launch(arrayOf("*/*")) },
                    onClearFavoritesFilter = { favoritesOnly = false },
                    onExitRecycleBin = { inRecycleBin = false }
                )
            } else {
                ZoomableFilmRollGrid(
                    dateSections = dateSections,
                    gridColumns = gridColumns,
                    onGridColumnsChange = { gridColumns = it.coerceIn(1, 6) },
                    lightboxMode = lightboxMode,
                    onSelectNegative = { id, center ->
                        viewerOrigin = toNormalizedOrigin(center ?: tileCentersPx[id])
                        onViewerAnchorIdChange(id)
                    },
                    onTileCenterMeasured = { id, center ->
                        tileCentersPx[id] = center
                    }
                )
            }
        }

        // True Full-Screen One UI 9 Photo Viewer Overlay (expanding out of & collapsing back into tapped grid tile!)
        val anchorId = viewerAnchorId
        AnimatedVisibility(
            visible = anchorId != null && visibleNegatives.isNotEmpty(),
            enter = fadeIn(tween(durationMillis = 220, easing = StrataMotion.OneUiEasing)) +
                scaleIn(
                    initialScale = 0.18f,
                    transformOrigin = viewerOrigin,
                    animationSpec = tween(durationMillis = 320, easing = StrataMotion.OneUiEasing)
                ),
            exit = fadeOut(tween(durationMillis = 220, easing = StrataMotion.OneUiExitEasing)) +
                scaleOut(
                    targetScale = 0.18f,
                    transformOrigin = viewerOrigin,
                    animationSpec = tween(durationMillis = 260, easing = StrataMotion.OneUiExitEasing)
                )
        ) {
            if (anchorId != null && visibleNegatives.isNotEmpty()) {
                FullScreenPhotoViewer(
                    negatives = visibleNegatives,
                    initialAnchorId = anchorId,
                    initialGridMode = lightboxMode,
                    isRecycleBinMode = inRecycleBin,
                    deviceLenses = deviceLenses,
                    pipelineManager = app.pipelineManager,
                    isBusy = exportProgress.active,
                    onDismiss = { onViewerAnchorIdChange(null) },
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
                        // Keep viewerAnchorId anchored to target.id so Darkroom Back returns straight to this photo!
                        onViewerAnchorIdChange(target.id)
                        onOpenInDarkroom(target)
                    },
                    onQuickDevelop = { target ->
                        onViewerAnchorIdChange(null)
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Quick Develop",
                                progress01 = 0.45f,
                                stageLabel = "Rendering Display P3 JPEG…"
                            )
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.quickDevelopDisplayP3JpegToGallery(
                                    entity = target,
                                    pipeline = app.pipelineManager
                                )
                            }
                            exportProgress = RollExportProgress()
                            showBanner(
                                if (outcome.ok) {
                                    "Saved Quick Develop (Display P3 JPEG) · ${outcome.byteSize / 1024} KB"
                                } else {
                                    outcome.error.ifBlank { "Quick Develop failed" }
                                }
                            )
                        }
                    },
                    onStudioDevelop = { target ->
                        onViewerAnchorIdChange(null)
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Studio Develop · Monte Carlo",
                                progress01 = 0.02f,
                                stageLabel = "Initializing 16B crystal simulation…"
                            )
                            val progressCb = DevelopmentPassCallback { update ->
                                exportProgress = RollExportProgress(
                                    active = true,
                                    label = "Studio Develop · Monte Carlo",
                                    progress01 = update.progress01,
                                    stageLabel = update.stageLabel,
                                    crystals = update.cumulativeCrystals
                                )
                            }
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.studioDevelopDisplayP3JpegToGallery(
                                    entity = target,
                                    pipeline = app.pipelineManager,
                                    onProgress = progressCb
                                )
                            }
                            exportProgress = RollExportProgress()
                            showBanner(
                                if (outcome.ok) {
                                    "Saved Studio Develop (Display P3 JPEG) · ${outcome.byteSize / 1024} KB"
                                } else {
                                    outcome.error.ifBlank { "Studio Develop failed" }
                                }
                            )
                        }
                    },
                    onExportOriginalDng = { target ->
                        onViewerAnchorIdChange(null)
                        scope.launch {
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Original DNG",
                                progress01 = 0.55f,
                                stageLabel = "Copying 16-bit RAW negative to Gallery…"
                            )
                            val outcome = withContext(Dispatchers.IO) {
                                app.vaultRepository.exportOriginalDngToGallery(target)
                            }
                            exportProgress = RollExportProgress()
                            showBanner(
                                if (outcome.ok) {
                                    "Saved Original DNG · ${"%.1f".format(outcome.byteSize / (1024f * 1024f))} MB"
                                } else {
                                    outcome.error.ifBlank { "Original DNG export failed" }
                                }
                            )
                        }
                    },
                    onRequestDelete = { target ->
                        pendingConfirm = if (inRecycleBin) {
                            PendingConfirmAction.PermanentDelete(target)
                        } else {
                            PendingConfirmAction.MoveToRecycleBin(target)
                        }
                    },
                    onRestoreFromRecycleBin = { target ->
                        if (visibleNegatives.size <= 1) {
                            onViewerAnchorIdChange(null)
                        }
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                app.vaultRepository.restoreFromRecycleBin(target)
                            }.onFailure { t ->
                                withContext(Dispatchers.Main) {
                                    showBanner(StrataCrashReporter.formatNonFatalMessage("Restore failed", t))
                                }
                            }
                        }
                        showBanner("Restored to Film Roll")
                    },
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
                    onActivePhotoChanged = { activeId ->
                        onViewerAnchorIdChange(activeId)
                        tileCentersPx[activeId]?.let { center ->
                            viewerOrigin = toNormalizedOrigin(center)
                        }
                    },
                    onError = { msg -> scope.launch(Dispatchers.Main) { showBanner(msg) } }
                )
            }
        }
    }

    // Native One UI 9 Bottom-Anchored Confirmation Popups (matching recycle.jpg)
    when (val confirm = pendingConfirm) {
        is PendingConfirmAction.MoveToRecycleBin -> {
            OneUiConfirmPopupDialog(
                message = "Move this item to Recycle bin?",
                supportingText = "You can restore it from Recycle bin for 30 days.",
                confirmLabel = "Move to Recycle bin",
                isDestructive = false,
                onConfirm = {
                    val target = confirm.entity
                    pendingConfirm = null
                    if (visibleNegatives.size <= 1) {
                        onViewerAnchorIdChange(null)
                    }
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            app.vaultRepository.moveToRecycleBin(target)
                        }.onFailure { t ->
                            withContext(Dispatchers.Main) {
                                showBanner(StrataCrashReporter.formatNonFatalMessage("Move to Recycle bin failed", t))
                            }
                        }
                    }
                    showBanner("Moved to Recycle bin")
                },
                onDismiss = { pendingConfirm = null }
            )
        }

        is PendingConfirmAction.PermanentDelete -> {
            OneUiConfirmPopupDialog(
                message = "Permanently delete this item?",
                supportingText = "Removes the 16-bit DNG and cached previews permanently. Photos saved to Gallery remain untouched.",
                confirmLabel = "Delete",
                isDestructive = true,
                onConfirm = {
                    val target = confirm.entity
                    pendingConfirm = null
                    if (visibleNegatives.size <= 1) {
                        onViewerAnchorIdChange(null)
                    }
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            app.vaultRepository.permanentlyDeleteNegative(target)
                        }.onFailure { t ->
                            withContext(Dispatchers.Main) {
                                showBanner(StrataCrashReporter.formatNonFatalMessage("Permanent delete failed", t))
                            }
                        }
                    }
                    showBanner("Permanently deleted")
                },
                onDismiss = { pendingConfirm = null }
            )
        }

        is PendingConfirmAction.EmptyRecycleBin -> {
            OneUiConfirmPopupDialog(
                message = "Empty Recycle bin?",
                supportingText = "Permanently deletes ${trashedNegatives.size} item(s) and clears their cached previews.",
                confirmLabel = "Empty",
                isDestructive = true,
                onConfirm = {
                    pendingConfirm = null
                    onViewerAnchorIdChange(null)
                    scope.launch {
                        val removed = withContext(Dispatchers.IO) {
                            runCatching { app.vaultRepository.emptyRecycleBin() }.getOrDefault(0)
                        }
                        showBanner("Emptied $removed item(s) from Recycle bin")
                    }
                },
                onDismiss = { pendingConfirm = null }
            )
        }

        null -> Unit
    }

    // Redesigned One UI Auto-Purge Policy Sheet
    if (showAutoPurgeSheet) {
        AutoPurgeSheet(
            initial = app.preferences.purgePolicy,
            usedBytes = totalActiveBytes,
            totalCount = activeNegatives.size,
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
