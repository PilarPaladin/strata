package com.agxdarkroom.ui.filmroll

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeRecipe
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.LensProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RollExportProgress(
    val active: Boolean = false,
    val label: String = "",
    val progress01: Float = 0f,
    val stageLabel: String = "",
    val crystals: Long = 0L
)

sealed interface PendingConfirmAction {
    data class MoveToRecycleBin(val entity: NegativeEntity) : PendingConfirmAction
    data class PermanentDelete(val entity: NegativeEntity) : PendingConfirmAction
    data object EmptyRecycleBin : PendingConfirmAction
}

data class FilmRollUiState(
    val lightboxMode: LightboxViewMode = LightboxViewMode.NEGATIVE,
    val gridColumns: Int = 3,
    val favoritesOnly: Boolean = false,
    val inRecycleBin: Boolean = false,
    val activeViewerPhotoId: Long? = null,
    val hasLoadedInitialList: Boolean = false,
    val viewerOriginX: Float = 0.5f,
    val viewerOriginY: Float = 0.5f,
    val deviceLenses: List<VerifiedRawLens> = emptyList(),
    val exportProgress: RollExportProgress = RollExportProgress(),
    val statusBanner: String? = null,
    val pendingConfirm: PendingConfirmAction? = null
) {
    val viewerTransformOrigin: TransformOrigin
        get() = TransformOrigin(
            pivotFractionX = viewerOriginX.coerceIn(0.05f, 0.95f),
            pivotFractionY = viewerOriginY.coerceIn(0.05f, 0.95f)
        )
}

/**
 * Activity-scoped ViewModel shared across [FilmRollScreen] (grid) and standalone [FullScreenPhotoViewer]
 * route so Room negative lists, viewer anchor ID, and tile transition origins survive route swaps
 * (`FILM_ROLL <-> PHOTO_VIEWER <-> DARKROOM`) and background process death (`SavedStateHandle`).
 */
class FilmRollViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {
    private val app = application as AgxDarkroomApp

    private val _uiState = MutableStateFlow(
        FilmRollUiState(
            lightboxMode = if (app.preferences.filmRollShowPositive) {
                LightboxViewMode.POSITIVE
            } else {
                LightboxViewMode.NEGATIVE
            },
            gridColumns = (savedStateHandle.get<Int>(KEY_GRID_COLUMNS) ?: 3).coerceIn(1, 6),
            favoritesOnly = savedStateHandle.get<Boolean>(KEY_FAVORITES_ONLY) ?: false,
            inRecycleBin = savedStateHandle.get<Boolean>(KEY_IN_RECYCLE_BIN) ?: false,
            activeViewerPhotoId = savedStateHandle.get<Long>(KEY_ACTIVE_VIEWER_PHOTO_ID)?.takeIf { it > 0L }
        )
    )
    val uiState: StateFlow<FilmRollUiState> = _uiState.asStateFlow()

    val activeNegatives: StateFlow<List<NegativeEntity>> = app.vaultRepository
        .observeNegatives()
        .onEach {
            if (!_uiState.value.hasLoadedInitialList) {
                _uiState.update { it.copy(hasLoadedInitialList = true) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val trashedNegatives: StateFlow<List<NegativeEntity>> = app.vaultRepository
        .observeTrashedNegatives()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val visibleNegatives: StateFlow<List<NegativeEntity>> = combine(
        activeNegatives,
        trashedNegatives,
        _uiState
    ) { active, trashed, state ->
        when {
            state.inRecycleBin -> trashed
            state.favoritesOnly -> active.filter { it.isPinned }
            else -> active
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val tileCentersPx = HashMap<Long, Offset>()
    private var screenWidthPx: Float = 1f
    private var screenHeightPx: Float = 1f
    private var bannerClearJob: Job? = null
    private var exportJob: Job? = null
    private var purgeJob: Job? = null
    private val busyItemIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    var awaitPendingDarkroomFlush: (suspend () -> Unit)? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.vaultRepository.purgeExpiredRecycleBin() }
        }
        viewModelScope.launch(Dispatchers.Default) {
            val lenses = runCatching {
                val cm = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                RawLensDiscovery.discoverVerifiedRawLenses(cm)
            }.getOrDefault(emptyList())
            _uiState.update { it.copy(deviceLenses = lenses) }
        }
    }

    fun updateScreenSize(widthPx: Float, heightPx: Float) {
        if (widthPx > 1f) screenWidthPx = widthPx
        if (heightPx > 1f) screenHeightPx = heightPx
    }

    fun recordTileCenter(id: Long, center: Offset) {
        tileCentersPx[id] = center
    }

    fun openPhotoInViewer(id: Long, tappedCenter: Offset? = null) {
        val center = tappedCenter ?: tileCentersPx[id]
        val ox = if (center != null && screenWidthPx > 1f) (center.x / screenWidthPx).coerceIn(0.05f, 0.95f) else 0.5f
        val oy = if (center != null && screenHeightPx > 1f) (center.y / screenHeightPx).coerceIn(0.05f, 0.95f) else 0.5f
        savedStateHandle[KEY_ACTIVE_VIEWER_PHOTO_ID] = id
        _uiState.update {
            it.copy(
                activeViewerPhotoId = id,
                viewerOriginX = ox,
                viewerOriginY = oy
            )
        }
    }

    fun updateActiveViewerPhoto(id: Long) {
        val center = tileCentersPx[id]
        savedStateHandle[KEY_ACTIVE_VIEWER_PHOTO_ID] = id
        _uiState.update { st ->
            val ox = if (center != null && screenWidthPx > 1f) (center.x / screenWidthPx).coerceIn(0.05f, 0.95f) else st.viewerOriginX
            val oy = if (center != null && screenHeightPx > 1f) (center.y / screenHeightPx).coerceIn(0.05f, 0.95f) else st.viewerOriginY
            st.copy(
                activeViewerPhotoId = id,
                viewerOriginX = ox,
                viewerOriginY = oy
            )
        }
    }

    /**
     * Immediately seeds [ViewerPreviewCache] with Darkroom's freshly rendered positive bitmap
     * for the edited recipe so returning to `PHOTO_VIEWER` shows the updated edits on frame 1!
     */
    fun seedEditedPreview(negativeId: Long, recipe: NegativeRecipe, positiveBitmap: Bitmap?) {
        if (positiveBitmap == null || positiveBitmap.isRecycled) return
        val existing = activeNegatives.value.firstOrNull { it.id == negativeId }
            ?: trashedNegatives.value.firstOrNull { it.id == negativeId }
            ?: return
        val c = recipe.clamped()
        val updated = existing.copy(
            stockId = c.stockId,
            wbMode = c.wbMode,
            exposureEv = c.exposureEv,
            halationStrength = c.halationStrength,
            grainStrength = c.grainStrength,
            tempShiftK = c.tempShiftK,
            tintShift = c.tintShift,
            enlargerC = c.enlargerC,
            enlargerM = c.enlargerM,
            enlargerY = c.enlargerY,
            cropFactor = c.cropFactor,
            emulsionMode = c.emulsionMode,
            lensProfileId = c.lensProfileId,
            opticalStopF = c.opticalStopF,
            aspectRatioMode = c.aspectRatioMode,
            pushPullStops = c.pushPullStops,
            bleachBypass = c.bleachBypass,
            blackPoint = c.blackPoint,
            dateStampMode = c.dateStampMode,
            dateStampFormat = c.dateStampFormat,
            dateStampCustomYear = c.dateStampCustomYear,
            rotateQuarterTurns = c.rotateQuarterTurns,
            flipHorizontal = c.flipHorizontal,
            straightenDegrees = c.straightenDegrees,
            cropLeft = c.cropLeft,
            cropTop = c.cropTop,
            cropRight = c.cropRight,
            cropBottom = c.cropBottom,
            vignetteStrength = c.vignetteStrength
        )
        // Seed L1 memory cache synchronously so Viewer displays edited frame on frame 1 (P1 #17)
        ViewerPreviewCache.putMemoryOnly(updated, ViewerPreviewMode.POS, positiveBitmap)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                ViewerPreviewCache.putMemoryAndDisk(app, updated, ViewerPreviewMode.POS, positiveBitmap)
            }
        }
    }

    fun selectLightboxMode(mode: LightboxViewMode) {
        app.preferences.filmRollShowPositive = (mode == LightboxViewMode.POSITIVE)
        _uiState.update { it.copy(lightboxMode = mode) }
    }

    fun setGridColumns(columns: Int) {
        val clamped = columns.coerceIn(1, 6)
        savedStateHandle[KEY_GRID_COLUMNS] = clamped
        _uiState.update { it.copy(gridColumns = clamped) }
    }

    fun toggleFavoritesOnly() {
        val next = !_uiState.value.favoritesOnly
        savedStateHandle[KEY_FAVORITES_ONLY] = next
        _uiState.update { it.copy(favoritesOnly = next) }
    }

    fun clearFavoritesFilter() {
        savedStateHandle[KEY_FAVORITES_ONLY] = false
        _uiState.update { it.copy(favoritesOnly = false) }
    }

    fun setInRecycleBin(inBin: Boolean) {
        savedStateHandle[KEY_IN_RECYCLE_BIN] = inBin
        _uiState.update { it.copy(inRecycleBin = inBin) }
    }

    fun showBanner(msg: String) {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            _uiState.update { it.copy(statusBanner = msg) }
            bannerClearJob?.cancel()
            bannerClearJob = viewModelScope.launch {
                delay(4200L)
                _uiState.update { it.copy(statusBanner = null) }
            }
        }
    }

    fun dismissBanner() {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            bannerClearJob?.cancel()
            _uiState.update { it.copy(statusBanner = null) }
        }
    }

    fun runAutoPurgeNow(policy: com.agxdarkroom.data.PurgePolicySettings) {
        app.preferences.purgePolicy = policy
        if (purgeJob?.isActive == true) return
        purgeJob = viewModelScope.launch {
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

    fun requestDelete(entity: NegativeEntity) {
        val action = if (_uiState.value.inRecycleBin) {
            PendingConfirmAction.PermanentDelete(entity)
        } else {
            PendingConfirmAction.MoveToRecycleBin(entity)
        }
        _uiState.update { it.copy(pendingConfirm = action) }
    }

    fun requestEmptyRecycleBin() {
        if (trashedNegatives.value.isNotEmpty()) {
            _uiState.update { it.copy(pendingConfirm = PendingConfirmAction.EmptyRecycleBin) }
        }
    }

    fun dismissPendingConfirm() {
        _uiState.update { it.copy(pendingConfirm = null) }
    }

    fun confirmPendingAction(onViewerShouldExit: () -> Unit) {
        val confirm = _uiState.value.pendingConfirm ?: return
        _uiState.update { it.copy(pendingConfirm = null) }
        when (confirm) {
            is PendingConfirmAction.MoveToRecycleBin -> {
                val id = confirm.entity.id
                if (!busyItemIds.add(id)) return
                if (visibleNegatives.value.size <= 1) onViewerShouldExit()
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        runCatching {
                            app.vaultRepository.moveToRecycleBin(confirm.entity)
                        }.onFailure { t ->
                            showBanner(StrataCrashReporter.formatNonFatalMessage("Move to Recycle bin failed", t))
                        }
                    } finally {
                        busyItemIds.remove(id)
                    }
                }
                showBanner("Moved to Recycle bin")
            }

            is PendingConfirmAction.PermanentDelete -> {
                val id = confirm.entity.id
                if (!busyItemIds.add(id)) return
                if (visibleNegatives.value.size <= 1) onViewerShouldExit()
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        runCatching {
                            app.vaultRepository.permanentlyDeleteNegative(confirm.entity)
                        }.onFailure { t ->
                            showBanner(StrataCrashReporter.formatNonFatalMessage("Permanent delete failed", t))
                        }
                    } finally {
                        busyItemIds.remove(id)
                    }
                }
                showBanner("Permanently deleted")
            }

            is PendingConfirmAction.EmptyRecycleBin -> {
                if (purgeJob?.isActive == true) return
                onViewerShouldExit()
                purgeJob = viewModelScope.launch {
                    val removed = withContext(Dispatchers.IO) {
                        runCatching { app.vaultRepository.emptyRecycleBin() }.getOrDefault(0)
                    }
                    showBanner("Emptied $removed item(s) from Recycle bin")
                }
            }
        }
    }

    fun toggleFavorite(entity: NegativeEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.vaultRepository.toggleFavorite(entity.id, entity.isPinned)
            }.onFailure { t ->
                showBanner(StrataCrashReporter.formatNonFatalMessage("Could not update favorite", t))
            }
        }
    }

    fun restoreFromRecycleBin(entity: NegativeEntity, onViewerShouldExit: () -> Unit) {
        val id = entity.id
        if (!busyItemIds.add(id)) return
        if (visibleNegatives.value.size <= 1) onViewerShouldExit()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                runCatching {
                    app.vaultRepository.restoreFromRecycleBin(entity)
                }.onFailure { t ->
                    showBanner(StrataCrashReporter.formatNonFatalMessage("Restore failed", t))
                }
            } finally {
                busyItemIds.remove(id)
            }
        }
        showBanner("Restored to Film Roll")
    }

    fun changeStock(entity: NegativeEntity, newStockId: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val nextRecipe = entity.toRecipe().copy(stockId = newStockId)
                app.vaultRepository.saveRecipe(entity.id, nextRecipe, regenerateThumbnails = true)
            }.onFailure { t ->
                withContext(Dispatchers.Main) {
                    showBanner(StrataCrashReporter.formatNonFatalMessage("Stock update failed", t))
                }
            }
        }
    }

    fun changeLens(entity: NegativeEntity, lensPrefId: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val resolved = LensProfile.resolveForStock(lensPrefId, entity.stockId)
                val nextStop = if (resolved == LensProfile.NATIVE_OFF) {
                    entity.opticalStopF.coerceIn(1.4f, 8.0f)
                } else {
                    resolved.clampStop(entity.opticalStopF)
                }
                val nextRecipe = entity.toRecipe().copy(
                    lensProfileId = resolved.id,
                    opticalStopF = nextStop
                )
                app.vaultRepository.saveRecipe(entity.id, nextRecipe, regenerateThumbnails = true)
            }.onFailure { t ->
                withContext(Dispatchers.Main) {
                    showBanner(StrataCrashReporter.formatNonFatalMessage("Optics update failed", t))
                }
            }
        }
    }

    fun saveQuickToStrata(entity: NegativeEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val nextRecipe = entity.toRecipe().copy(emulsionMode = EmulsionMode.HYBRID.id)
                app.vaultRepository.saveRecipe(entity.id, nextRecipe, regenerateThumbnails = true)
            }.onSuccess {
                withContext(Dispatchers.Main) { showBanner("Saved to Strata · Hybrid Engine") }
            }.onFailure { t ->
                withContext(Dispatchers.Main) {
                    showBanner(StrataCrashReporter.formatNonFatalMessage("Save failed", t))
                }
            }
        }
    }

    fun saveStudioToStrata(entity: NegativeEntity) {
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    exportProgress = RollExportProgress(
                        active = true,
                        label = "Saving Studio Develop",
                        progress01 = 0.02f,
                        stageLabel = "Checking Full-Res MC cache…"
                    )
                )
            }
            try {
                awaitPendingDarkroomFlush?.invoke()
                val latestEntity = withContext(Dispatchers.IO) {
                    app.database.negativeDao().getById(entity.id) ?: entity
                }
                val progressCb = DevelopmentPassCallback { update ->
                    _uiState.update {
                        it.copy(
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Saving Studio Develop",
                                progress01 = update.progress01,
                                stageLabel = update.stageLabel,
                                crystals = update.cumulativeCrystals
                            )
                        )
                    }
                }
                val outcome = withContext(Dispatchers.IO) {
                    app.vaultRepository.saveStudioDevelopToStrata(
                        entity = latestEntity,
                        pipeline = app.pipelineManager,
                        onProgress = progressCb
                    )
                }
                showBanner(
                    if (outcome.ok) {
                        "Saved to Strata · Full MC Engine"
                    } else {
                        outcome.error.ifBlank { "Studio Develop failed" }
                    }
                )
            } finally {
                _uiState.update { it.copy(exportProgress = RollExportProgress()) }
            }
        }
    }

    fun quickDevelop(entity: NegativeEntity) {
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    exportProgress = RollExportProgress(
                        active = true,
                        label = "Quick Develop",
                        progress01 = 0.45f,
                        stageLabel = "Rendering Display P3 JPEG…"
                    )
                )
            }
            try {
                awaitPendingDarkroomFlush?.invoke()
                val latestEntity = withContext(Dispatchers.IO) {
                    app.database.negativeDao().getById(entity.id) ?: entity
                }
                val outcome = withContext(Dispatchers.IO) {
                    app.vaultRepository.quickDevelopDisplayP3JpegToGallery(
                        entity = latestEntity,
                        pipeline = app.pipelineManager
                    )
                }
                showBanner(
                    if (outcome.ok) {
                        "Saved Quick Develop (Display P3 JPEG) · ${outcome.byteSize / 1024} KB"
                    } else {
                        outcome.error.ifBlank { "Quick Develop failed" }
                    }
                )
            } finally {
                _uiState.update { it.copy(exportProgress = RollExportProgress()) }
            }
        }
    }

    fun studioDevelop(entity: NegativeEntity) {
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    exportProgress = RollExportProgress(
                        active = true,
                        label = "Studio Develop · Monte Carlo",
                        progress01 = 0.02f,
                        stageLabel = "Checking Full-Res MC cache…"
                    )
                )
            }
            try {
                awaitPendingDarkroomFlush?.invoke()
                val latestEntity = withContext(Dispatchers.IO) {
                    app.database.negativeDao().getById(entity.id) ?: entity
                }
                val progressCb = DevelopmentPassCallback { update ->
                    _uiState.update {
                        it.copy(
                            exportProgress = RollExportProgress(
                                active = true,
                                label = "Studio Develop · Monte Carlo",
                                progress01 = update.progress01,
                                stageLabel = update.stageLabel,
                                crystals = update.cumulativeCrystals
                            )
                        )
                    }
                }
                val outcome = withContext(Dispatchers.IO) {
                    app.vaultRepository.studioDevelopDisplayP3JpegToGallery(
                        entity = latestEntity,
                        pipeline = app.pipelineManager,
                        onProgress = progressCb
                    )
                }
                showBanner(
                    if (outcome.ok) {
                        "Saved Studio Develop (Display P3 JPEG) · ${outcome.byteSize / 1024} KB"
                    } else {
                        outcome.error.ifBlank { "Studio Develop failed" }
                    }
                )
            } finally {
                _uiState.update { it.copy(exportProgress = RollExportProgress()) }
            }
        }
    }

    fun exportOriginalDng(entity: NegativeEntity) {
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    exportProgress = RollExportProgress(
                        active = true,
                        label = "Original DNG",
                        progress01 = 0.55f,
                        stageLabel = "Copying 16-bit RAW negative to Gallery…"
                    )
                )
            }
            try {
                val outcome = withContext(Dispatchers.IO) {
                    app.vaultRepository.exportOriginalDngToGallery(entity)
                }
                showBanner(
                    if (outcome.ok) {
                        String.format(
                            java.util.Locale.US,
                            "Saved Original DNG · %.1f MB",
                            outcome.byteSize / (1024f * 1024f)
                        )
                    } else {
                        outcome.error.ifBlank { "Original DNG export failed" }
                    }
                )
            } finally {
                _uiState.update { it.copy(exportProgress = RollExportProgress()) }
            }
        }
    }

    fun cancelActiveExport() {
        if (exportJob?.isActive == true || _uiState.value.exportProgress.active) {
            app.pipelineManager.cancelCurrentRender()
            exportJob?.cancel()
            showBanner("Export cancelled")
        }
    }

    companion object {
        private const val KEY_GRID_COLUMNS = "filmroll_grid_columns"
        private const val KEY_FAVORITES_ONLY = "filmroll_favorites_only"
        private const val KEY_IN_RECYCLE_BIN = "filmroll_in_recycle_bin"
        private const val KEY_ACTIVE_VIEWER_PHOTO_ID = "filmroll_active_viewer_photo_id"
    }
}
