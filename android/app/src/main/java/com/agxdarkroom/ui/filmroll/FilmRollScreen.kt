package com.agxdarkroom.ui.filmroll

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.ui.components.AboutStrataSheet
import com.agxdarkroom.ui.darkroom.DarkroomMath
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class LightboxViewMode { NEGATIVE, POSITIVE }

/**
 * Film Roll & Recycle Bin Grid Screen.
 * Full-Screen Photo Viewer is now a true standalone route (`AgxRoute.PHOTO_VIEWER`) backed by
 * shared [FilmRollViewModel], so navigating `PHOTO_VIEWER <-> DARKROOM` never remounts this grid
 * or replays the tile-opening animation.
 */
@Composable
fun FilmRollScreen(
    viewModel: FilmRollViewModel,
    onBackToCamera: () -> Unit,
    onOpenPhotoViewer: (photoId: Long) -> Unit,
    onImportExternalDngUri: (Uri) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as AgxDarkroomApp
    val scope = rememberCoroutineScope()

    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val typography = StrataTheme.typography

    val activeNegatives by viewModel.activeNegatives.collectAsState()
    val trashedNegatives by viewModel.trashedNegatives.collectAsState()
    val visibleNegatives by viewModel.visibleNegatives.collectAsState()
    val uiState by viewModel.uiState.collectAsState()

    val dateSections = remember(visibleNegatives) { groupNegativesByDate(visibleNegatives) }

    var overflowExpanded by remember { mutableStateOf(false) }
    var showAutoPurgeSheet by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }

    fun handleBackAction() {
        if (uiState.inRecycleBin) {
            viewModel.setInRecycleBin(false)
            return
        }
        if (uiState.exportProgress.active) {
            viewModel.cancelActiveExport()
        }
        onBackToCamera()
    }

    BackHandler(enabled = uiState.inRecycleBin || uiState.exportProgress.active) {
        handleBackAction()
    }

    val dngPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching { onImportExternalDngUri(uri) }
                .onFailure { t -> viewModel.showBanner(StrataCrashReporter.formatNonFatalMessage("Import failed", t)) }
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
                viewModel.updateScreenSize(size.width.toFloat(), size.height.toFloat())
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
                favoritesOnly = uiState.favoritesOnly,
                inRecycleBin = uiState.inRecycleBin,
                trashedCount = trashedNegatives.size,
                lightboxMode = uiState.lightboxMode,
                overflowMenuExpanded = overflowExpanded,
                onBackClick = { handleBackAction() },
                onOverflowMenuExpandedChange = { overflowExpanded = it },
                onSelectLightboxMode = { mode -> viewModel.selectLightboxMode(mode) },
                onToggleFavoritesOnly = { viewModel.toggleFavoritesOnly() },
                onOpenRecycleBin = { viewModel.setInRecycleBin(true) },
                onEmptyRecycleBin = { viewModel.requestEmptyRecycleBin() },
                onImportDngClick = { dngPicker.launch(arrayOf("*/*")) },
                onOpenAutoPurge = { showAutoPurgeSheet = true },
                onOpenAbout = { showAboutSheet = true }
            )

            // Live Export Progress Card (accentPrimary, zero royal blue)
            val exportProgress = uiState.exportProgress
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
                                .clickable { viewModel.cancelActiveExport() }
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
            val statusBanner = uiState.statusBanner
            AnimatedVisibility(visible = !statusBanner.isNullOrBlank() && !exportProgress.active) {
                statusBanner?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                            .clip(shapes.sheetGroup)
                            .background(colors.surfaceSheetGroup)
                            .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
                            .clickable { viewModel.dismissBanner() }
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
                    favoritesFilterActive = !uiState.inRecycleBin && uiState.favoritesOnly && activeNegatives.isNotEmpty(),
                    isRecycleBin = uiState.inRecycleBin,
                    onOpenCamera = { handleBackAction() },
                    onImportDng = { dngPicker.launch(arrayOf("*/*")) },
                    onClearFavoritesFilter = { viewModel.clearFavoritesFilter() },
                    onExitRecycleBin = { viewModel.setInRecycleBin(false) }
                )
            } else {
                ZoomableFilmRollGrid(
                    dateSections = dateSections,
                    gridColumns = uiState.gridColumns,
                    onGridColumnsChange = { viewModel.setGridColumns(it) },
                    lightboxMode = uiState.lightboxMode,
                    onSelectNegative = { id, center ->
                        viewModel.openPhotoInViewer(id, center)
                        onOpenPhotoViewer(id)
                    },
                    onTileCenterMeasured = { id, center ->
                        viewModel.recordTileCenter(id, center)
                    }
                )
            }
        }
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
                viewModel.showBanner("Auto-Purge saved · $ageLabel · Cap $capLabel")
            },
            onRunNow = { policy ->
                app.preferences.purgePolicy = policy
                showAutoPurgeSheet = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { app.vaultRepository.runAutoPurgeNow() }
                    }
                    result.onSuccess { removed ->
                        viewModel.showBanner("Purged $removed non-favorite DNG(s); Favorites & Gallery preserved")
                    }.onFailure { t ->
                        viewModel.showBanner(StrataCrashReporter.formatNonFatalMessage("Auto-Purge failed", t))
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

/**
 * Shared One UI 9 bottom-anchored confirmation popups hosted at the root so both
 * `FILM_ROLL` and standalone `PHOTO_VIEWER` share identical dialogs cleanly.
 */
@Composable
fun FilmRollConfirmDialogs(
    viewModel: FilmRollViewModel,
    onViewerShouldExit: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val trashedNegatives by viewModel.trashedNegatives.collectAsState()

    when (uiState.pendingConfirm) {
        is PendingConfirmAction.MoveToRecycleBin -> {
            OneUiConfirmPopupDialog(
                message = "Move this item to Recycle bin?",
                supportingText = "You can restore it from Recycle bin for 30 days.",
                confirmLabel = "Move to Recycle bin",
                isDestructive = false,
                onConfirm = { viewModel.confirmPendingAction(onViewerShouldExit) },
                onDismiss = { viewModel.dismissPendingConfirm() }
            )
        }

        is PendingConfirmAction.PermanentDelete -> {
            OneUiConfirmPopupDialog(
                message = "Permanently delete this item?",
                supportingText = "Removes the 16-bit DNG and cached previews permanently. Photos saved to Gallery remain untouched.",
                confirmLabel = "Delete",
                isDestructive = true,
                onConfirm = { viewModel.confirmPendingAction(onViewerShouldExit) },
                onDismiss = { viewModel.dismissPendingConfirm() }
            )
        }

        is PendingConfirmAction.EmptyRecycleBin -> {
            OneUiConfirmPopupDialog(
                message = "Empty Recycle bin?",
                supportingText = "Permanently deletes ${trashedNegatives.size} item(s) and clears their cached previews.",
                confirmLabel = "Empty",
                isDestructive = true,
                onConfirm = { viewModel.confirmPendingAction(onViewerShouldExit) },
                onDismiss = { viewModel.dismissPendingConfirm() }
            )
        }

        null -> Unit
    }
}
