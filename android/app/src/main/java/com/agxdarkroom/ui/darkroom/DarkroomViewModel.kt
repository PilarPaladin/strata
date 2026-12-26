package com.agxdarkroom.ui.darkroom

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.camera.RawLensDiscovery
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.data.FullResMcCache
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.NativeDngMetadata
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class DarkroomUiState(
    val activeNegativeId: Long? = null,
    val activeDngPath: String? = null,
    val capturedAtMs: Long = 0L,
    val baseEquivMm: Float = 0f,
    val captureDate: NegativeMetadataResolver.CalendarDate =
        NegativeMetadataResolver.calendarDateFromEpochMillis(System.currentTimeMillis()),
    val controls: DarkroomControlsState = DarkroomControlsState(),
    val metadata: NativeDngMetadata? = null,
    val loadedFileName: String = "No DNG loaded",
    val primaryBitmap: Bitmap? = null,
    val primaryBitmapHasBakedGeometry: Boolean = false,
    val neutralCompareBitmap: Bitmap? = null,
    val positiveMicroscopeBitmap: Bitmap? = null,
    val splitRightMcBitmap: Bitmap? = null,
    val bathNegBitmap: Bitmap? = null,
    val bathHybridPosBitmap: Bitmap? = null,
    val mcCompletionTick: Int = 0,
    val isLoadingDng: Boolean = false,
    val isRendering: Boolean = false,
    val isExporting: Boolean = false,
    val mcNeedsRedevelop: Boolean = false,
    val hasFullResMcCache: Boolean = false,
    val statusBanner: String? = null,
    val bathStatus: ProgressiveBathStatus = ProgressiveBathStatus(),
    val telemetry: TelemetrySummary = TelemetrySummary(),
    val pendingShareIntent: Intent? = null
)

class DarkroomViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {
    private val app = application as AgxDarkroomApp
    private val pipeline: AgxPipelineManager = app.pipelineManager
    private val telemetryReader = DarkroomTelemetryReader(application.getSystemService(PowerManager::class.java))
    private val exportCoordinator = DarkroomExportCoordinator(app, pipeline)
    @Volatile
    private var cachedDeviceLenses: List<VerifiedRawLens>? = null

    private fun getDeviceLensesSync(): List<VerifiedRawLens> {
        cachedDeviceLenses?.let { return it }
        val discovered = runCatching {
            val cm = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            RawLensDiscovery.discoverVerifiedRawLenses(cm)
        }.getOrDefault(emptyList())
        cachedDeviceLenses = discovered
        return discovered
    }

    // Independent IO scope so recipe flushes & async MC cache writes never get dropped on VM exit
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow(DarkroomUiState())
    val uiState: StateFlow<DarkroomUiState> = _uiState.asStateFlow()

    // Dedicated high-frequency StateFlows collected locally by Telemetry HUD & Developing pill (P1 #24)
    private val _telemetryState = MutableStateFlow(TelemetrySummary())
    val telemetryState: StateFlow<TelemetrySummary> = _telemetryState.asStateFlow()

    private val _bathStatusState = MutableStateFlow(ProgressiveBathStatus())
    val bathStatusState: StateFlow<ProgressiveBathStatus> = _bathStatusState.asStateFlow()

    private var loadJob: Job? = null
    private var renderJob: Job? = null
    private var exportJob: Job? = null
    private var recipeSaveJob: Job? = null
    private var neutralFetchJob: Job? = null
    @Volatile
    private var pendingFlushJob: Job? = null
    @Volatile
    private var mcPersistJob: Job? = null

    private data class NeutralCacheKey(
        val dngKey: String,
        val cropFactor: Float,
        val aspectRatioMode: Int
    )

    @Volatile
    private var neutralCacheKey: NeutralCacheKey? = null
    @Volatile
    private var activeDngCacheId: String = ""
    @Volatile
    private var shotStockId: Int = FilmStock.PORTRA_400.id
    @Volatile
    private var shotLensProfileId: Int = LensProfile.NATIVE_OFF.id
    @Volatile
    private var shotCropFactor: Float = 1.0f

    private val renderGeneration = AtomicLong(0L)
    private val exportGeneration = AtomicLong(0L)

    @Volatile
    private var recipeDirty: Boolean = false
    @Volatile
    private var thumbsStale: Boolean = false

    init {
        // Process-death restoration (P0 #3): automatically reload the last open negative from Room/disk
        val savedId = savedStateHandle.get<Long>(KEY_ACTIVE_NEGATIVE_ID)
        val savedPath = savedStateHandle.get<String>(KEY_ACTIVE_DNG_PATH)
        if (savedId != null && savedId > 0L) {
            viewModelScope.launch {
                val restoredEntity = withContext(Dispatchers.IO) {
                    runCatching { app.database.negativeDao().getById(savedId) }.getOrNull()
                }
                if (restoredEntity != null && File(restoredEntity.dngPath).isFile) {
                    if (_uiState.value.activeNegativeId == null && _uiState.value.metadata == null) {
                        openNegative(restoredEntity)
                    }
                } else if (!savedPath.isNullOrBlank() && File(savedPath).isFile) {
                    if (_uiState.value.activeDngPath == null && _uiState.value.metadata == null) {
                        loadDngFromPath(savedPath)
                    }
                }
            }
        } else if (!savedPath.isNullOrBlank() && File(savedPath).isFile) {
            loadDngFromPath(savedPath)
        }
    }

    /**
     * Releases transient preview bitmaps and idle Vulkan working VRAM when leaving Darkroom+Viewer
     * back to the Camera Viewfinder (P0 #9), while never interrupting an active export or MC write.
     */
    fun releaseTransientMemoryOnLeave() {
        if (_uiState.value.isExporting) return
        neutralFetchJob?.cancel()
        neutralCacheKey = null
        _uiState.update {
            it.copy(
                primaryBitmap = null,
                neutralCompareBitmap = null,
                positiveMicroscopeBitmap = null,
                splitRightMcBitmap = null,
                bathNegBitmap = null,
                bathHybridPosBitmap = null
            )
        }
        persistScope.launch {
            runCatching { mcPersistJob?.takeIf { it.isActive }?.join() }
            app.releaseForegroundIdleVramIfNotExporting()
        }
    }

    fun onDarkroomVisibilityChanged(visible: Boolean) {
        app.setForegroundDarkroomActive(visible)
        if (!visible) {
            cancelActiveRenderOnly()
            flushRecipeToRoom(regenerateThumbnails = true)
        }
    }

    /**
     * Cancels any in-flight Darkroom render cleanly before entering 3D Microscope
     * so sampleMicroscopeSlab() never blocks behind a 20-60s MC bath.
     */
    fun prepareForMicroscope() {
        if (_uiState.value.isExporting) return
        cancelActiveRenderOnly()
        flushRecipeToRoom(regenerateThumbnails = false)
    }

    private fun updateBathStatus(status: ProgressiveBathStatus) {
        _bathStatusState.value = status
        if (_uiState.value.bathStatus.isActive != status.isActive) {
            _uiState.update { it.copy(bathStatus = status) }
        }
    }

    /**
     * Awaits any in-flight Room recipe flush launched during Darkroom exit so FullScreenPhotoViewer
     * and exports never observe a stale pre-edit NegativeEntity or recipe hash (P1 #17).
     */
    suspend fun awaitPendingRecipeFlush() {
        val job = pendingFlushJob
        if (job?.isActive == true) {
            runCatching { job.join() }
        }
    }

    /**
     * When a photo reopened directly from baked FullResMcCache with non-identity geometry enters
     * the interactive Crop tab, render the un-baked sensor frame so the user can freely uncrop
     * or re-straighten without double-transforming (P1 #14).
     */
    fun clearBakedGeometryForInteractiveCrop() {
        if (!_uiState.value.primaryBitmapHasBakedGeometry) return
        _uiState.update { it.copy(primaryBitmapHasBakedGeometry = false) }
        if (_uiState.value.metadata != null) {
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
        }
    }

    private fun cancelActiveRenderOnly() {
        renderGeneration.incrementAndGet()
        renderJob?.cancel()
        renderJob = null
        if (!_uiState.value.isExporting) {
            pipeline.cancelCurrentRender()
        }
        _bathStatusState.value = ProgressiveBathStatus()
        _uiState.update {
            it.copy(
                isRendering = false,
                bathStatus = ProgressiveBathStatus(),
                bathNegBitmap = null,
                bathHybridPosBitmap = null
            )
        }
    }

    fun cancelFullResMcDevelopment() {
        val wasMc = _uiState.value.controls.emulsionMode == EmulsionMode.MONTE_CARLO
        if (_uiState.value.isExporting) {
            exportGeneration.incrementAndGet()
            exportJob?.cancel()
            exportJob = null
            pipeline.cancelCurrentRender()
            _bathStatusState.value = ProgressiveBathStatus()
            _uiState.update {
                it.copy(
                    isExporting = false,
                    bathStatus = ProgressiveBathStatus(),
                    bathNegBitmap = null,
                    bathHybridPosBitmap = null,
                    statusBanner = "Development cancelled"
                )
            }
            return
        }
        cancelActiveRenderOnly()
        _uiState.update {
            it.copy(
                mcNeedsRedevelop = wasMc && !it.hasFullResMcCache,
                statusBanner = null
            )
        }
    }

    /**
     * Renders fast PROXY_2MP Orange-Mask NEG + Hybrid POS bitmaps so the Full-Frame
     * "Darkroom Tray Emergence" animation has both endpoints ready before Pass 3B starts.
     */
    private fun prepareTrayEmergenceBitmaps(
        controls: DarkroomControlsState,
        captureDate: NegativeMetadataResolver.CalendarDate,
        orientation: Int
    ): Pair<Bitmap?, Bitmap?> {
        val hybridPosReq = controls.toRenderRequest(
            emulsionOverride = EmulsionMode.HYBRID,
            xrayOverride = XRayStage.FINAL,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.PROXY_2MP,
            captureDate = captureDate,
            exifOrientation = orientation
        )
        val hybridPosRes = pipeline.render(hybridPosReq, GpuPriority.FOREGROUND_DARKROOM)
        val hybridPosBmp = if (hybridPosRes.ok && hybridPosRes.rgba8 != null && hybridPosRes.width > 0 && hybridPosRes.height > 0) {
            AgxPipelineManager.rgba8ToDisplayP3Bitmap(
                hybridPosRes.rgba8, hybridPosRes.width, hybridPosRes.height, orientation
            )
        } else {
            _uiState.value.primaryBitmap
        }

        val hybridNegReq = controls.toRenderRequest(
            emulsionOverride = EmulsionMode.HYBRID,
            xrayOverride = XRayStage.PASS3_EMULSION_DENSITY,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.PROXY_2MP,
            captureDate = captureDate,
            exifOrientation = orientation
        )
        val hybridNegRes = pipeline.render(hybridNegReq, GpuPriority.FOREGROUND_DARKROOM)
        val hybridNegBmp = if (hybridNegRes.ok && hybridNegRes.rgba8 != null && hybridNegRes.width > 0 && hybridNegRes.height > 0) {
            AgxPipelineManager.rgba8ToDisplayP3Bitmap(
                hybridNegRes.rgba8, hybridNegRes.width, hybridNegRes.height, orientation
            )
        } else {
            hybridPosBmp
        }
        return hybridNegBmp to hybridPosBmp
    }

    /**
     * Opens a Film Roll negative in Darkroom:
     * - Awaits flushing any previous negative's dirty recipe first (zero race!)
     * - Clears stale metadata immediately (zero cross-shot corruption on missing/corrupt DNG!)
     * - Opens Positive-first (XRayStage.FINAL) with instant Hybrid proxy preview and 1-tap NEG/POS flip.
     */
    fun openNegative(entity: NegativeEntity) {
        val prevId = _uiState.value.activeNegativeId
        val prevNeedsFlush = prevId != null && (recipeDirty || thumbsStale)
        val prevRecipe = if (prevNeedsFlush) _uiState.value.controls.toNegativeRecipe() else null
        recipeSaveJob?.cancel()
        recipeDirty = false
        thumbsStale = false

        loadJob?.cancel()
        neutralFetchJob?.cancel()
        neutralCacheKey = null
        activeDngCacheId = entity.dngPath
        savedStateHandle[KEY_ACTIVE_NEGATIVE_ID] = entity.id
        savedStateHandle[KEY_ACTIVE_DNG_PATH] = entity.dngPath
        cancelActiveRenderOnly()
        val loadGen = renderGeneration.incrementAndGet()

        val initialControls = DarkroomControlsState.fromRecipe(
            recipe = entity.toRecipe(),
            initialXRayStage = XRayStage.FINAL
        )
        shotStockId = initialControls.stock.id
        shotLensProfileId = initialControls.lensProfileId
        shotCropFactor = initialControls.cropFactor
        _uiState.update {
            it.copy(
                activeNegativeId = entity.id,
                activeDngPath = entity.dngPath,
                capturedAtMs = entity.capturedAtMs,
                baseEquivMm = entity.baseEquivMm,
                captureDate = NegativeMetadataResolver.calendarDateFromEpochMillis(entity.capturedAtMs),
                controls = initialControls,
                metadata = null,
                primaryBitmap = null,
                neutralCompareBitmap = null,
                positiveMicroscopeBitmap = null,
                splitRightMcBitmap = null,
                mcNeedsRedevelop = initialControls.emulsionMode == EmulsionMode.MONTE_CARLO,
                hasFullResMcCache = false,
                bathStatus = ProgressiveBathStatus(),
                isLoadingDng = true,
                loadedFileName = File(entity.dngPath).name,
                statusBanner = "Loading DNG..."
            )
        }

        loadJob = viewModelScope.launch {
            if (prevId != null && prevRecipe != null) {
                withContext(Dispatchers.IO) {
                    app.vaultRepository.saveRecipe(prevId, prevRecipe, regenerateThumbnails = true)
                }
            }
            val latestRecipe = withContext(Dispatchers.IO) {
                app.vaultRepository.loadRecipe(entity.id)
            }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            if (latestRecipe != null) {
                val restored = DarkroomControlsState.fromRecipe(
                    recipe = latestRecipe,
                    initialXRayStage = XRayStage.FINAL
                )
                shotStockId = restored.stock.id
                shotLensProfileId = restored.lensProfileId
                shotCropFactor = restored.cropFactor
                _uiState.update {
                    it.copy(
                        controls = restored,
                        mcNeedsRedevelop = restored.emulsionMode == EmulsionMode.MONTE_CARLO,
                        hasFullResMcCache = false
                    )
                }
            }
            val meta = withContext(Dispatchers.IO) { pipeline.loadDng(entity.dngPath) }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            if (!meta.ok) {
                _uiState.update {
                    it.copy(
                        isLoadingDng = false,
                        metadata = null,
                        statusBanner = "DNG Error: ${meta.error}"
                    )
                }
                return@launch
            }
            val resolvedBaseEquiv = withContext(Dispatchers.Default) {
                val effectiveEntity = if (entity.focalLengthMm <= 0f && meta.focalLengthMm > 0f) {
                    entity.copy(focalLengthMm = meta.focalLengthMm)
                } else {
                    entity
                }
                NegativeMetadataResolver.resolveBaseEquivMm(effectiveEntity, getDeviceLensesSync())
            }
            val resolvedCaptureDate = withContext(Dispatchers.IO) {
                NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = entity.dngPath,
                    fallbackCapturedAtMs = entity.capturedAtMs,
                    nativeDateTimeOriginal = meta.dateTimeOriginal
                )
            }
            if (!isActive || renderGeneration.get() != loadGen) return@launch

            // Persistent FullResMcCache check (P0 #1): if this negative was previously developed
            // in Full-Res Monte Carlo with an identical recipe, load the upright Display P3 bitmap
            // directly from filesDir/mc_cache/ with mcNeedsRedevelop = false (zero prompt/wait).
            val activeControls = _uiState.value.controls
            val cachedMcBitmap = if (activeControls.emulsionMode == EmulsionMode.MONTE_CARLO) {
                val viewMode = if (activeControls.isNegativePreview) "NEG" else "POS"
                val mcReq = activeControls.toRenderRequest(
                    emulsionOverride = EmulsionMode.MONTE_CARLO,
                    xrayOverride = if (viewMode == "NEG") XRayStage.PASS3_EMULSION_DENSITY else XRayStage.FINAL,
                    outputTarget = OutputTarget.DISPLAY_RGBA8,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0,
                    captureDate = resolvedCaptureDate,
                    exifOrientation = meta.orientation
                )
                val mcHash = FullResMcCache.computeRecipeHash(
                    mcReq,
                    viewMode,
                    activeControls.toGeometryEdit()
                )
                withContext(Dispatchers.IO) {
                    runCatching { mcPersistJob?.takeIf { it.isActive }?.join() }
                    FullResMcCache.getDisplayBitmap(
                        context = app,
                        photoId = entity.id,
                        viewMode = viewMode,
                        recipeHash = mcHash,
                        maxLongEdge = DARKROOM_PREVIEW_LONG_EDGE
                    )
                }
            } else {
                null
            }
            if (!isActive || renderGeneration.get() != loadGen) return@launch

            if (cachedMcBitmap != null) {
                val isPos = !activeControls.isNegativePreview
                val hasBakedGeom = activeControls.toGeometryEdit().hasAnyTransform
                _uiState.update {
                    it.copy(
                        isLoadingDng = false,
                        metadata = meta,
                        baseEquivMm = resolvedBaseEquiv,
                        captureDate = resolvedCaptureDate,
                        loadedFileName = File(entity.dngPath).name,
                        primaryBitmap = cachedMcBitmap,
                        primaryBitmapHasBakedGeometry = hasBakedGeom,
                        positiveMicroscopeBitmap = if (isPos) cachedMcBitmap else null,
                        hasFullResMcCache = true,
                        mcNeedsRedevelop = false,
                        statusBanner = null
                    )
                }
                ensureNeutralCompareBitmap()
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingDng = false,
                        metadata = meta,
                        baseEquivMm = resolvedBaseEquiv,
                        captureDate = resolvedCaptureDate,
                        loadedFileName = File(entity.dngPath).name,
                        statusBanner = null
                    )
                }
                scheduleRender(debounceMs = 0L, trigger = RenderTrigger.INITIAL_LOAD)
            }
        }
    }

    fun loadDngFromUri(uri: Uri) {
        flushRecipeToRoom(regenerateThumbnails = true)
        loadJob?.cancel()
        cancelActiveRenderOnly()
        val loadGen = renderGeneration.incrementAndGet()

        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    metadata = null,
                    primaryBitmap = null,
                    positiveMicroscopeBitmap = null,
                    isLoadingDng = true,
                    statusBanner = "Validating & importing DNG…"
                )
            }
            // Validate TIFF magic + native pipeline.loadDng() BEFORE renaming or inserting into Room (P0 #8)
            val validated = withContext(Dispatchers.IO) {
                app.vaultRepository.copyAndValidateImportDng(uri, pipeline)
            }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            val localFile = validated.file
            val meta = validated.metadata
            if (!validated.ok || localFile == null || meta == null) {
                _uiState.update {
                    it.copy(
                        isLoadingDng = false,
                        metadata = null,
                        statusBanner = validated.error ?: "Invalid or unsupported DNG file"
                    )
                }
                return@launch
            }
            val stock = _uiState.value.controls.stock
            val insertedId = withContext(Dispatchers.IO) {
                app.vaultRepository.importExternalDng(
                    dngFile = localFile,
                    stock = stock,
                    width = meta.width,
                    height = meta.height
                )
            }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            loadDngFromPath(localFile.absolutePath, localFile.name, negativeId = insertedId)
        }
    }

    fun loadDngFromPath(
        path: String,
        displayName: String = File(path).name,
        negativeId: Long? = null
    ) {
        loadJob?.cancel()
        neutralFetchJob?.cancel()
        neutralCacheKey = null
        activeDngCacheId = path
        if (negativeId != null && negativeId > 0L) {
            savedStateHandle[KEY_ACTIVE_NEGATIVE_ID] = negativeId
        } else {
            savedStateHandle.remove<Long>(KEY_ACTIVE_NEGATIVE_ID)
        }
        savedStateHandle[KEY_ACTIVE_DNG_PATH] = path
        cancelActiveRenderOnly()
        recipeSaveJob?.cancel()
        recipeDirty = false
        thumbsStale = false
        val loadGen = renderGeneration.incrementAndGet()

        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNegativeId = negativeId,
                    activeDngPath = path,
                    capturedAtMs = System.currentTimeMillis(),
                    baseEquivMm = 0f,
                    controls = it.controls.copy(
                        xrayStage = XRayStage.FINAL,
                        previewMode = DarkroomPreviewMode.POS
                    ),
                    metadata = null,
                    isLoadingDng = true,
                    primaryBitmap = null,
                    neutralCompareBitmap = null,
                    positiveMicroscopeBitmap = null,
                    splitRightMcBitmap = null,
                    mcNeedsRedevelop = it.controls.emulsionMode == EmulsionMode.MONTE_CARLO,
                    hasFullResMcCache = false,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = "Loading DNG..."
                )
            }
            val meta = withContext(Dispatchers.IO) { pipeline.loadDng(path) }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            if (!meta.ok) {
                _uiState.update {
                    it.copy(isLoadingDng = false, metadata = null, statusBanner = "DNG Error: ${meta.error}")
                }
                return@launch
            }
            if (negativeId != null) {
                withContext(Dispatchers.IO) {
                    app.database.negativeDao().backfillCaptureExifIfMissing(
                        id = negativeId,
                        width = meta.width,
                        height = meta.height,
                        exposureTimeSec = meta.exposureTimeSec,
                        iso = meta.iso,
                        fNumber = meta.fNumber,
                        focalLengthMm = meta.focalLengthMm
                    )
                }
            }
            val resolvedBaseEquiv = withContext(Dispatchers.Default) {
                NegativeMetadataResolver.resolveBaseEquivMm(
                    NegativeEntity(dngPath = path, focalLengthMm = meta.focalLengthMm),
                    getDeviceLensesSync()
                )
            }
            val resolvedCaptureDate = withContext(Dispatchers.IO) {
                NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = path,
                    fallbackCapturedAtMs = System.currentTimeMillis(),
                    nativeDateTimeOriginal = meta.dateTimeOriginal
                )
            }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            _uiState.update {
                it.copy(
                    isLoadingDng = false,
                    metadata = meta,
                    baseEquivMm = resolvedBaseEquiv,
                    captureDate = resolvedCaptureDate,
                    loadedFileName = displayName,
                    statusBanner = null
                )
            }
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.INITIAL_LOAD)
        }
    }

    fun loadSyntheticCalibrationChart() {
        flushRecipeToRoom(regenerateThumbnails = true)
        loadJob?.cancel()
        neutralFetchJob?.cancel()
        neutralCacheKey = null
        activeDngCacheId = "synthetic://1280x960"
        cancelActiveRenderOnly()
        recipeSaveJob?.cancel()
        recipeDirty = false
        thumbsStale = false
        val loadGen = renderGeneration.incrementAndGet()

        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNegativeId = null,
                    activeDngPath = null,
                    capturedAtMs = System.currentTimeMillis(),
                    captureDate = NegativeMetadataResolver.calendarDateFromEpochMillis(System.currentTimeMillis()),
                    controls = it.controls.copy(
                        xrayStage = XRayStage.FINAL,
                        previewMode = DarkroomPreviewMode.POS
                    ),
                    metadata = null,
                    neutralCompareBitmap = null,
                    isLoadingDng = true,
                    mcNeedsRedevelop = it.controls.emulsionMode == EmulsionMode.MONTE_CARLO,
                    hasFullResMcCache = false,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = "Generating synthetic Bayer + GainMap chart..."
                )
            }
            val meta = withContext(Dispatchers.IO) { pipeline.loadSyntheticNegative(1280, 960) }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            if (!meta.ok) {
                _uiState.update { it.copy(isLoadingDng = false, metadata = null, statusBanner = "Init error: ${meta.error}") }
                return@launch
            }
            _uiState.update {
                it.copy(
                    isLoadingDng = false,
                    metadata = meta,
                    loadedFileName = "Synthetic Bayer Chart",
                    statusBanner = null
                )
            }
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.INITIAL_LOAD)
        }
    }

    private enum class RenderTrigger {
        PASS4_ONLY,
        PRE_EMULSION_EDIT,
        EXPLICIT_MC_DEVELOP,
        INITIAL_LOAD
    }

    fun updateControls(
        immediate: Boolean = false,
        persistRecipe: Boolean = true,
        pass4Only: Boolean = false,
        transform: (DarkroomControlsState) -> DarkroomControlsState
    ) {
        _uiState.update { s ->
            val next = transform(s.controls).withClampedValues()
            val markDirtyMc = !pass4Only && next.emulsionMode == EmulsionMode.MONTE_CARLO
            s.copy(
                controls = next,
                mcNeedsRedevelop = if (markDirtyMc) true else s.mcNeedsRedevelop,
                hasFullResMcCache = if (markDirtyMc) false else s.hasFullResMcCache
            )
        }
        if (persistRecipe) {
            scheduleRecipeAutoSave()
        }
        if (_uiState.value.metadata != null) {
            scheduleRender(
                debounceMs = if (immediate) 0L else 45L,
                trigger = if (pass4Only) RenderTrigger.PASS4_ONLY else RenderTrigger.PRE_EMULSION_EDIT
            )
        }
    }

    fun updateEnlargerFiltration(transform: (DarkroomControlsState) -> DarkroomControlsState) =
        updateControls(immediate = false, persistRecipe = true, pass4Only = true, transform = transform)

    /**
     * Chemical developer bath Push/Pull (-2..+3 stops): alters Pass 3 crystal development,
     * fog, and dye-cloud radius -> pre-emulsion edit (previews instantly via Hybrid proxy in MC mode
     * with "Re-develop Full-Res MC" pill instead of burning full-res MC on every drag).
     */
    fun updatePushPullStops(stops: Float) =
        updateControls(immediate = false, persistRecipe = true, pass4Only = false) { prev ->
            prev.copy(pushPullStops = stops)
        }

    /**
     * Physical Skip Bleach / Bleach Bypass (0..1): operates purely in Pass 4 on cached Pass 3 density ->
     * Pass 4-only edit hitting Pass3CacheKey (~3 ms live scrubbing in Full-Res MC with zero MC re-run!).
     */
    fun updateBleachBypass(fraction: Float) =
        updateControls(immediate = false, persistRecipe = true, pass4Only = true) { prev ->
            prev.copy(bleachBypass = fraction)
        }

    /**
     * Pass 4 Print Black Point [-0.5..+1.0]: adjusts shadow toe roll-off around the D_min + fog anchor ->
     * Pass 4-only edit hitting Pass3CacheKey (~3 ms live scrubbing in Full-Res MC with zero MC re-run!).
     */
    fun updateBlackPoint(blackPoint: Float) =
        updateControls(immediate = false, persistRecipe = true, pass4Only = true) { prev ->
            prev.copy(blackPoint = blackPoint)
        }

    fun toggleNegativePositive() {
        val next = if (_uiState.value.controls.isNegativePreview) {
            DarkroomPreviewMode.POS
        } else {
            DarkroomPreviewMode.NEG
        }
        selectPreviewMode(next)
    }

    fun cyclePreviewMode() {
        val next = _uiState.value.controls.previewMode.next()
        selectPreviewMode(next)
    }

    fun selectPreviewMode(mode: DarkroomPreviewMode) {
        when (mode) {
            DarkroomPreviewMode.RAW -> {
                _uiState.update { s ->
                    s.copy(controls = s.controls.copy(previewMode = DarkroomPreviewMode.RAW))
                }
                ensureNeutralCompareBitmap()
            }
            DarkroomPreviewMode.POS -> {
                val needsRender = _uiState.value.controls.xrayStage != XRayStage.FINAL
                _uiState.update { s ->
                    s.copy(
                        controls = s.controls.copy(
                            previewMode = DarkroomPreviewMode.POS,
                            xrayStage = XRayStage.FINAL
                        )
                    )
                }
                if (needsRender && _uiState.value.metadata != null) {
                    scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PASS4_ONLY)
                }
            }
            DarkroomPreviewMode.NEG -> {
                val needsRender = _uiState.value.controls.xrayStage != XRayStage.PASS3_EMULSION_DENSITY
                _uiState.update { s ->
                    s.copy(
                        controls = s.controls.copy(
                            previewMode = DarkroomPreviewMode.NEG,
                            xrayStage = XRayStage.PASS3_EMULSION_DENSITY
                        )
                    )
                }
                if (needsRender && _uiState.value.metadata != null) {
                    scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PASS4_ONLY)
                }
            }
        }
    }

    fun rotate90Clockwise() {
        val wasBaked = _uiState.value.primaryBitmapHasBakedGeometry
        _uiState.update { s ->
            val c = s.controls
            val nextTurns = (c.rotateQuarterTurns + 1) % 4
            // Rotate normalized crop rectangle 90° clockwise: (u, v) -> (1 - v, u)
            val nextL = (1f - c.cropBottom).coerceIn(0f, 0.85f)
            val nextT = c.cropLeft.coerceIn(0f, 0.85f)
            val nextR = (1f - c.cropTop).coerceIn((nextL + 0.15f).coerceAtMost(1f), 1f)
            val nextB = c.cropRight.coerceIn((nextT + 0.15f).coerceAtMost(1f), 1f)
            s.copy(
                primaryBitmapHasBakedGeometry = false,
                controls = c.copy(
                    rotateQuarterTurns = nextTurns,
                    cropLeft = nextL,
                    cropTop = nextT,
                    cropRight = nextR,
                    cropBottom = nextB
                )
            )
        }
        scheduleRecipeAutoSave()
        if (wasBaked && _uiState.value.metadata != null) {
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
        }
    }

    fun toggleFlipHorizontal() {
        val wasBaked = _uiState.value.primaryBitmapHasBakedGeometry
        _uiState.update { s ->
            val c = s.controls
            val nextL = (1f - c.cropRight).coerceIn(0f, 0.85f)
            val nextR = (1f - c.cropLeft).coerceIn((nextL + 0.15f).coerceAtMost(1f), 1f)
            s.copy(
                primaryBitmapHasBakedGeometry = false,
                controls = c.copy(
                    flipHorizontal = !c.flipHorizontal,
                    cropLeft = nextL,
                    cropRight = nextR
                )
            )
        }
        scheduleRecipeAutoSave()
        if (wasBaked && _uiState.value.metadata != null) {
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
        }
    }

    fun updateStraightenDegrees(degrees: Float) {
        val wasBaked = _uiState.value.primaryBitmapHasBakedGeometry
        _uiState.update { s ->
            s.copy(
                primaryBitmapHasBakedGeometry = false,
                controls = s.controls.copy(straightenDegrees = degrees.coerceIn(-45.0f, 45.0f))
            )
        }
        scheduleRecipeAutoSave()
        if (wasBaked && _uiState.value.metadata != null) {
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
        }
    }

    private fun computeUncroppedOrientedAspect(): Float {
        val st = _uiState.value
        val meta = st.metadata
        val isQuarterRotated = (st.controls.rotateQuarterTurns % 2) == 1
        if (meta != null && meta.width > 0 && meta.height > 0) {
            val exifSwaps = meta.orientation in 5..8
            val baseW = if (exifSwaps) meta.height.toFloat() else meta.width.toFloat()
            val baseH = if (exifSwaps) meta.width.toFloat() else meta.height.toFloat()
            val effW = if (isQuarterRotated) baseH else baseW
            val effH = if (isQuarterRotated) baseW else baseH
            return (effW / effH.coerceAtLeast(1f)).coerceIn(0.25f, 4.0f)
        }
        val bmp = st.primaryBitmap
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            val effW = if (isQuarterRotated) bmp.height.toFloat() else bmp.width.toFloat()
            val effH = if (isQuarterRotated) bmp.width.toFloat() else bmp.height.toFloat()
            return (effW / effH.coerceAtLeast(1f)).coerceIn(0.25f, 4.0f)
        }
        return 0.75f
    }

    fun selectCropAspect(aspect: DarkroomCropAspect) {
        // Keep Vulkan rendering the full uncropped NATIVE_4_3 frame so selecting 1:1 / 9:16 / 2:3 / 4:5
        // places a centered interactive crop box over the full photo, allowing instant inside-box panning
        // and smooth auto-center refit when exiting the Crop tab.
        val photoAspect = computeUncroppedOrientedAspect()
        val rect = DarkroomMath.computeCenteredAspectCropRect(aspect, photoAspect)
        val needsFullFrameRestore = _uiState.value.controls.aspectRatioMode != AspectRatioPreset.NATIVE_4_3.id
        if (needsFullFrameRestore) {
            neutralCacheKey = null
            _uiState.update {
                it.copy(
                    neutralCompareBitmap = null,
                    controls = it.controls.copy(
                        cropAspect = aspect,
                        aspectRatioMode = AspectRatioPreset.NATIVE_4_3.id,
                        cropLeft = rect[0],
                        cropTop = rect[1],
                        cropRight = rect[2],
                        cropBottom = rect[3]
                    )
                )
            }
            updateControls(immediate = true) {
                it.copy(
                    aspectRatioMode = AspectRatioPreset.NATIVE_4_3.id,
                    cropAspect = aspect,
                    cropLeft = rect[0],
                    cropTop = rect[1],
                    cropRight = rect[2],
                    cropBottom = rect[3]
                )
            }
        } else {
            val wasBaked = _uiState.value.primaryBitmapHasBakedGeometry
            _uiState.update { s ->
                s.copy(
                    primaryBitmapHasBakedGeometry = false,
                    controls = s.controls.copy(
                        cropAspect = aspect,
                        cropLeft = rect[0],
                        cropTop = rect[1],
                        cropRight = rect[2],
                        cropBottom = rect[3]
                    )
                )
            }
            scheduleRecipeAutoSave()
            if (wasBaked && _uiState.value.metadata != null) {
                scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
            }
        }
    }

    /**
     * Reverts all Darkroom edits back to clean shot defaults while preserving the film stock
     * and lens profile captured with the shot.
     */
    fun revertEditsToCaptureDefaults() {
        if (_uiState.value.isExporting) return
        val keepStock = FilmStock.fromId(shotStockId)
        val keepLens = LensProfile.fromId(shotLensProfileId)
        val defaultStop = when {
            keepLens == LensProfile.NATIVE_OFF -> 2.0f
            keepLens.isFixedAperture -> keepLens.minFNumber
            else -> keepLens.clampStop(2.0f)
        }
        val aspectChanged = _uiState.value.controls.aspectRatioMode != AspectRatioPreset.NATIVE_4_3.id
        if (aspectChanged) {
            neutralCacheKey = null
        }
        cancelActiveRenderOnly()
        _uiState.update { st ->
            st.copy(
                neutralCompareBitmap = if (aspectChanged) null else st.neutralCompareBitmap,
                controls = DarkroomControlsState(
                    stock = keepStock,
                    lensProfileId = keepLens.id,
                    autoPairLens = false,
                    opticalStopF = defaultStop,
                    wbMode = WbMode.ASSISTED_STOCK_NATIVE,
                    emulsionMode = EmulsionMode.HYBRID,
                    xrayStage = XRayStage.FINAL,
                    previewMode = DarkroomPreviewMode.POS,
                    aspectRatioMode = AspectRatioPreset.NATIVE_4_3.id,
                    cropAspect = DarkroomCropAspect.ORIGINAL,
                    cropFactor = shotCropFactor
                ).withClampedValues(),
                mcNeedsRedevelop = false,
                hasFullResMcCache = false,
                statusBanner = "Reverted edits"
            )
        }
        scheduleRecipeAutoSave()
        if (_uiState.value.metadata != null) {
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.INITIAL_LOAD)
        }
    }

    fun updateCropRect(left: Float, top: Float, right: Float, bottom: Float) {
        val wasBaked = _uiState.value.primaryBitmapHasBakedGeometry
        _uiState.update { s ->
            val l = left.coerceIn(0f, 0.85f)
            val t = top.coerceIn(0f, 0.85f)
            val r = right.coerceIn((l + 0.15f).coerceAtMost(1f), 1f)
            val b = bottom.coerceIn((t + 0.15f).coerceAtMost(1f), 1f)
            s.copy(
                primaryBitmapHasBakedGeometry = false,
                controls = s.controls.copy(
                    cropLeft = l,
                    cropTop = t,
                    cropRight = r,
                    cropBottom = b
                )
            )
        }
        scheduleRecipeAutoSave()
        if (wasBaked && _uiState.value.metadata != null) {
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
        }
    }

    fun updateVignetteStrength(strength: Float) {
        val wasBaked = _uiState.value.primaryBitmapHasBakedGeometry
        _uiState.update { s ->
            s.copy(
                primaryBitmapHasBakedGeometry = false,
                controls = s.controls.copy(vignetteStrength = strength.coerceIn(0.0f, 1.0f))
            )
        }
        scheduleRecipeAutoSave()
        if (wasBaked && _uiState.value.metadata != null) {
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
        }
    }

    fun toggleQuartzDateStamp() {
        val curOn = _uiState.value.controls.dateStampMode != com.agxdarkroom.nativebridge.DateStampMode.OFF.id
        val nextMode = if (curOn) {
            com.agxdarkroom.nativebridge.DateStampMode.OFF.id
        } else {
            com.agxdarkroom.nativebridge.DateStampMode.CAPTURE_DATE.id
        }
        selectDateStampMode(nextMode)
    }

    fun selectStock(stock: FilmStock) = updateControls(immediate = true) { prev ->
        if (prev.autoPairLens) {
            val prevLens = prev.resolvedLensProfile
            val paired = pipeline.getAutoPairedLensForStock(stock)
            val nextStop = when {
                paired.isFixedAperture -> paired.minFNumber
                prevLens.isFixedAperture -> paired.minFNumber.coerceAtLeast(2.0f)
                else -> paired.clampStop(prev.opticalStopF)
            }
            prev.copy(
                stock = stock,
                lensProfileId = paired.id,
                opticalStopF = nextStop
            )
        } else {
            prev.copy(stock = stock)
        }
    }

    fun selectWbMode(mode: WbMode) = updateControls(immediate = true) { it.copy(wbMode = mode) }

    fun selectEmulsionMode(mode: EmulsionMode) {
        val current = _uiState.value
        if (current.controls.emulsionMode == mode) {
            if (mode == EmulsionMode.HYBRID || (current.hasFullResMcCache && !current.mcNeedsRedevelop)) {
                return
            }
        }
        _uiState.update { s ->
            val next = s.controls.copy(emulsionMode = mode).withClampedValues()
            s.copy(
                controls = next,
                mcNeedsRedevelop = false,
                hasFullResMcCache = if (mode == EmulsionMode.HYBRID) false else s.hasFullResMcCache
            )
        }
        scheduleRecipeAutoSave()
        if (_uiState.value.metadata != null) {
            val trigger = if (mode == EmulsionMode.MONTE_CARLO) {
                RenderTrigger.EXPLICIT_MC_DEVELOP
            } else {
                RenderTrigger.PRE_EMULSION_EDIT
            }
            scheduleRender(debounceMs = 0L, trigger = trigger)
        }
    }

    fun redevelopFullResMc() {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        _uiState.update { s ->
            s.copy(
                controls = s.controls.copy(emulsionMode = EmulsionMode.MONTE_CARLO),
                mcNeedsRedevelop = false
            )
        }
        scheduleRecipeAutoSave()
        scheduleRender(debounceMs = 0L, trigger = RenderTrigger.EXPLICIT_MC_DEVELOP)
    }

    fun refreshDeviceHealthTelemetry() {
        // Run PowerManager Binder IPC off Main and emit ONLY on dedicated telemetryState (P1 #24)
        viewModelScope.launch(Dispatchers.Default) {
            val health = telemetryReader.readSnapshot()
            _telemetryState.update { t ->
                t.copy(
                    thermalStatusCode = health.thermalStatusCode,
                    thermalStatusLabel = health.thermalStatusLabel,
                    thermalHeadroom = health.thermalHeadroom,
                    jvmHeapUsedMb = health.jvmHeapUsedMb,
                    jvmHeapMaxMb = health.jvmHeapMaxMb
                )
            }
        }
    }

    fun selectLensProfile(profile: LensProfile) = updateControls(immediate = true) { prev ->
        val prevLens = prev.resolvedLensProfile
        val nextStop = when {
            profile == LensProfile.NATIVE_OFF -> prev.opticalStopF.coerceIn(1.4f, 8.0f)
            profile.isFixedAperture -> profile.minFNumber
            prevLens.isFixedAperture -> profile.minFNumber.coerceAtLeast(2.0f)
            else -> profile.clampStop(prev.opticalStopF)
        }
        prev.copy(
            autoPairLens = false,
            lensProfileId = profile.id,
            opticalStopF = nextStop
        )
    }

    fun enableAutoPairLens() = updateControls(immediate = true) { prev ->
        val prevLens = prev.resolvedLensProfile
        val paired = pipeline.getAutoPairedLensForStock(prev.stock)
        val nextStop = when {
            paired == LensProfile.NATIVE_OFF -> prev.opticalStopF.coerceIn(1.4f, 8.0f)
            paired.isFixedAperture -> paired.minFNumber
            prevLens.isFixedAperture -> paired.minFNumber.coerceAtLeast(2.0f)
            else -> paired.clampStop(prev.opticalStopF)
        }
        prev.copy(
            autoPairLens = true,
            lensProfileId = paired.id,
            opticalStopF = nextStop
        )
    }

    fun updateOpticalStop(fStop: Float) = updateControls(immediate = false) { prev ->
        if (prev.resolvedLensProfile.isFixedAperture) prev else prev.copy(opticalStopF = fStop)
    }

    fun selectCropFactor(cropFactor: Float) {
        neutralCacheKey = null
        _uiState.update { it.copy(neutralCompareBitmap = null) }
        updateControls(immediate = true) { it.copy(cropFactor = cropFactor) }
    }

    fun selectAspectRatio(preset: AspectRatioPreset) {
        neutralCacheKey = null
        _uiState.update { it.copy(neutralCompareBitmap = null) }
        updateControls(immediate = true) { it.copy(aspectRatioMode = preset.id) }
    }

    fun selectDateStampMode(mode: Int) = updateControls(immediate = true, persistRecipe = true, pass4Only = false) { prev ->
        prev.copy(dateStampMode = mode)
    }

    fun selectDateStampFormat(format: Int) = updateControls(immediate = true, persistRecipe = true, pass4Only = false) { prev ->
        prev.copy(dateStampFormat = format)
    }

    fun updateDateStampCustomYear(year: Int) = updateControls(immediate = false, persistRecipe = true, pass4Only = false) { prev ->
        prev.copy(dateStampCustomYear = year)
    }

    /**
     * Ensures the neutral/unprocessed Hold-to-Compare preview bitmap is cached for the active
     * negative + crop/aspect. Safe to invoke on long-press: no-op if already cached or GPU busy.
     */
    fun ensureNeutralCompareBitmap() {
        val st = _uiState.value
        val meta = st.metadata ?: return
        if (st.isLoadingDng || st.isExporting) return
        val key = NeutralCacheKey(activeDngCacheId, st.controls.cropFactor, st.controls.aspectRatioMode)
        if (neutralCacheKey == key && st.neutralCompareBitmap != null) return
        if (neutralFetchJob?.isActive == true) return
        val gen = renderGeneration.get()
        neutralFetchJob = viewModelScope.launch(Dispatchers.IO) {
            val neutral = pipeline.renderNeutralPreviewBitmap(
                cropFactor = key.cropFactor,
                aspectRatioMode = key.aspectRatioMode,
                exifOrientation = meta.orientation,
                priority = GpuPriority.FOREGROUND_DARKROOM
            )
            if (neutral != null && renderGeneration.get() == gen) {
                neutralCacheKey = key
                // Running PROXY_2MP neutral evicts VRAM Pass3CacheKey; clear hasFullResMcCache so
                // a subsequent Pass-4 edit never triggers a surprise blocking MC re-render (P1 #23).
                _uiState.update { cur ->
                    if (renderGeneration.get() == gen) {
                        cur.copy(
                            neutralCompareBitmap = neutral,
                            hasFullResMcCache = false
                        )
                    } else {
                        cur
                    }
                }
            }
        }
    }

    fun toggleSplitScreen(enabled: Boolean) {
        _uiState.update { s ->
            val nextControls = s.controls.copy(
                splitScreenEnabled = enabled,
                // Exit RAW-only mode when turning Split Compare on so right side shows the developed look
                previewMode = if (enabled && s.controls.previewMode == DarkroomPreviewMode.RAW) {
                    if (s.controls.xrayStage == XRayStage.PASS3_EMULSION_DENSITY) {
                        DarkroomPreviewMode.NEG
                    } else {
                        DarkroomPreviewMode.POS
                    }
                } else {
                    s.controls.previewMode
                }
            )
            s.copy(controls = nextControls)
        }
        if (enabled && _uiState.value.metadata != null) {
            ensureNeutralCompareBitmap()
        }
    }

    fun updateSplitPosition(pos: Float) {
        _uiState.update { it.copy(controls = it.controls.copy(splitPosition = pos.coerceIn(0.05f, 0.95f))) }
    }

    fun getCurrentRenderRequest(forcePositive: Boolean = false): DarkroomRenderRequest {
        val st = _uiState.value
        return st.controls.toRenderRequest(
            xrayOverride = if (forcePositive) XRayStage.FINAL else null,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.PROXY_2MP,
            captureDate = st.captureDate,
            exifOrientation = st.metadata?.orientation ?: 1
        )
    }

    fun dismissStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    private fun scheduleRecipeAutoSave() {
        val negId = _uiState.value.activeNegativeId ?: return
        recipeDirty = true
        thumbsStale = true
        recipeSaveJob?.cancel()
        recipeSaveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(350L)
            if (!isActive) return@launch
            val recipe = _uiState.value.controls.toNegativeRecipe()
            app.vaultRepository.saveRecipe(negId, recipe, regenerateThumbnails = false)
            recipeDirty = false
        }
    }

    fun flushRecipeToRoom(regenerateThumbnails: Boolean = true, force: Boolean = false) {
        val negId = _uiState.value.activeNegativeId ?: return
        val shouldSave = force || recipeDirty || (regenerateThumbnails && thumbsStale)
        if (!shouldSave) return
        recipeSaveJob?.cancel()
        val recipe = _uiState.value.controls.toNegativeRecipe()
        recipeDirty = false
        if (regenerateThumbnails) {
            thumbsStale = false
        }
        pendingFlushJob = persistScope.launch {
            app.vaultRepository.saveRecipe(negId, recipe, regenerateThumbnails = regenerateThumbnails)
        }
    }

    /**
     * Saves the current Darkroom edits inside Strata's own Film Roll gallery using the Hybrid Engine
     * (no phone Gallery/MediaStore download).
     */
    fun saveQuickToStrataGallery() {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        cancelActiveRenderOnly()
        _uiState.update { s ->
            s.copy(
                controls = s.controls.copy(emulsionMode = EmulsionMode.HYBRID).withClampedValues(),
                mcNeedsRedevelop = false,
                hasFullResMcCache = false,
                statusBanner = "Saved to Strata · Hybrid Engine"
            )
        }
        flushRecipeToRoom(regenerateThumbnails = true, force = true)
        scheduleRender(debounceMs = 0L, trigger = RenderTrigger.PRE_EMULSION_EDIT)
    }

    /**
     * Develops and saves the current Darkroom edits inside Strata's own Film Roll gallery using the
     * Full Monte Carlo Physics Engine (plays Tray Emergence animation, no phone Gallery download).
     */
    fun saveStudioToStrataGallery() {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        _uiState.update { s ->
            s.copy(
                controls = s.controls.copy(emulsionMode = EmulsionMode.MONTE_CARLO).withClampedValues(),
                mcNeedsRedevelop = false,
                statusBanner = null
            )
        }
        flushRecipeToRoom(regenerateThumbnails = true, force = true)
        scheduleRender(
            debounceMs = 0L,
            trigger = RenderTrigger.EXPLICIT_MC_DEVELOP,
            completionBanner = "Saved to Strata · Full MC Engine"
        )
    }

    private fun scheduleRender(
        debounceMs: Long,
        trigger: RenderTrigger = RenderTrigger.PRE_EMULSION_EDIT,
        completionBanner: String? = null
    ) {
        if (_uiState.value.isExporting) return
        val gen = renderGeneration.incrementAndGet()
        renderJob?.cancel()
        pipeline.cancelCurrentRender()

        renderJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            if (!isActive || renderGeneration.get() != gen) return@launch

            val state = _uiState.value
            val meta = state.metadata ?: return@launch
            val controls = state.controls

            // Zero wasted GPU reprocessing in MC mode:
            // - PASS4_ONLY (NEG/POS flip, CMY enlarger) hits Pass3CacheKey (~2-5 ms!) when Full-Res MC is cached.
            // - PRE_EMULSION_EDIT / INITIAL_LOAD previews instantly (~30 ms) via PROXY_2MP Hybrid and shows
            //   the floating "Re-develop Full-Res MC" pill without auto-restarting a heavy bath!
            // - EXPLICIT_MC_DEVELOP (switching to MC, tapping "Re-develop Full-Res MC", or Split Wipe)
            //   runs Full-Res Progressive MC with lightweight 1600px preview streaming.
            val runPass4CachedMc = trigger == RenderTrigger.PASS4_ONLY &&
                controls.emulsionMode == EmulsionMode.MONTE_CARLO &&
                state.hasFullResMcCache &&
                !state.mcNeedsRedevelop

            val runFullResProgressiveMc = trigger == RenderTrigger.EXPLICIT_MC_DEVELOP &&
                controls.emulsionMode == EmulsionMode.MONTE_CARLO

            _uiState.update {
                it.copy(
                    isRendering = true,
                    bathStatus = if (runFullResProgressiveMc) {
                        ProgressiveBathStatus(isActive = true, stageLabel = "Initializing Full-Res MC")
                    } else {
                        ProgressiveBathStatus()
                    }
                )
            }

            withContext(Dispatchers.IO) {
                if (renderGeneration.get() != gen) return@withContext
                val captureDate = state.captureDate
                val orientation = meta.orientation
                if (runPass4CachedMc) {
                    // Instant ~2-5 ms Pass 4-only update straight from VRAM Pass3CacheKey!
                    val cachedMcReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = DARKROOM_PREVIEW_LONG_EDGE,
                        captureDate = captureDate,
                        exifOrientation = orientation
                    )
                    runFullFrameRender(
                        request = cachedMcReq,
                        meta = meta,
                        targetSplitRight = false,
                        useProgressiveMc = false,
                        gen = gen
                    )
                } else if (runFullResProgressiveMc) {
                    // Always pre-warm neutralCompareBitmap BEFORE Full-Res MC starts so Hold-to-Compare
                    // RAW never evicts Pass3CacheKey after a 60s MC bath (P1 #23).
                    val desiredNeutralKey = NeutralCacheKey(activeDngCacheId, controls.cropFactor, controls.aspectRatioMode)
                    if (neutralCacheKey != desiredNeutralKey || _uiState.value.neutralCompareBitmap == null) {
                        val neutral = pipeline.renderNeutralPreviewBitmap(
                            cropFactor = controls.cropFactor,
                            aspectRatioMode = controls.aspectRatioMode,
                            exifOrientation = orientation,
                            priority = GpuPriority.FOREGROUND_DARKROOM
                        )
                        if (neutral != null && renderGeneration.get() == gen) {
                            neutralCacheKey = desiredNeutralKey
                            _uiState.update { st ->
                                if (renderGeneration.get() == gen) st.copy(neutralCompareBitmap = neutral) else st
                            }
                        }
                    }
                    if (!isActive || renderGeneration.get() != gen) return@withContext

                    // Prepare BOTH Orange-Mask NEG and Hybrid POS proxies BEFORE launching Full-Res MC
                    val (hybridNegBmp, hybridPosBmp) = prepareTrayEmergenceBitmaps(controls, captureDate, orientation)
                    if (!isActive || renderGeneration.get() != gen) return@withContext

                    _uiState.update { st ->
                        if (renderGeneration.get() != gen) st
                        else st.copy(
                            bathHybridPosBitmap = hybridPosBmp,
                            bathNegBitmap = hybridNegBmp,
                            positiveMicroscopeBitmap = hybridPosBmp ?: st.positiveMicroscopeBitmap
                        )
                    }

                    val mcReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = DARKROOM_PREVIEW_LONG_EDGE,
                        captureDate = captureDate,
                        exifOrientation = orientation
                    )
                    runFullFrameRender(
                        request = mcReq,
                        meta = meta,
                        targetSplitRight = false,
                        useProgressiveMc = true,
                        gen = gen,
                        completionBanner = completionBanner
                    )
                } else {
                    // Pre-warm Original RAW bitmap BEFORE the initial Hybrid render (never after!)
                    // so Pass 3 VRAM cache stays 100% warm for subsequent Pass-4-only edits (Black Point, Bleach, CMY, POS/NEG)!
                    val desiredNeutralKey = NeutralCacheKey(activeDngCacheId, controls.cropFactor, controls.aspectRatioMode)
                    if (trigger == RenderTrigger.INITIAL_LOAD && neutralCacheKey != desiredNeutralKey) {
                        val neutral = pipeline.renderNeutralPreviewBitmap(
                            cropFactor = controls.cropFactor,
                            aspectRatioMode = controls.aspectRatioMode,
                            exifOrientation = orientation,
                            priority = GpuPriority.FOREGROUND_DARKROOM
                        )
                        if (neutral != null && renderGeneration.get() == gen) {
                            neutralCacheKey = desiredNeutralKey
                            _uiState.update { st ->
                                if (renderGeneration.get() == gen) st.copy(neutralCompareBitmap = neutral) else st
                            }
                        }
                    }

                    // Instant ~30 ms Hybrid proxy preview (both in Hybrid mode & while scrubbing in MC mode!)
                    val hybridReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.HYBRID,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.PROXY_2MP,
                        captureDate = captureDate,
                        exifOrientation = orientation
                    )
                    runFullFrameRender(
                        request = hybridReq,
                        meta = meta,
                        targetSplitRight = false,
                        useProgressiveMc = false,
                        gen = gen
                    )
                }
            }
        }
    }

    private fun runFullFrameRender(
        request: DarkroomRenderRequest,
        meta: NativeDngMetadata,
        targetSplitRight: Boolean,
        useProgressiveMc: Boolean,
        gen: Long,
        completionBanner: String? = null
    ) {
        val orientation = meta.orientation
        val geom = DarkroomMath.computeRenderGeometry(
            fullWidth = meta.width,
            fullHeight = meta.height,
            cropFactor = request.cropFactor,
            aspectRatioMode = request.aspectRatioMode,
            renderScale = request.renderScale,
            roi = request.roi
        )
        var cumulativePassGpuMs = 0f

        val res = if (useProgressiveMc) {
            val passCb = DevelopmentPassCallback { update ->
                if (renderGeneration.get() != gen) return@DevelopmentPassCallback
                cumulativePassGpuMs += update.gpuMs.coerceAtLeast(0f)
                val health = telemetryReader.readSnapshot()
                // Never push partial raw RGB buffers onto the screen; emit progress on dedicated StateFlows (P1 #24)
                val nextBath = ProgressiveBathStatus(
                    isActive = true,
                    passIndex = update.passIndex,
                    totalPasses = update.totalPasses,
                    progress01 = update.progress01,
                    stageLabel = update.stageLabel,
                    activeStratum = update.activeStratum,
                    activeLayerMask = update.activeLayerMask,
                    lastPassGpuMs = update.gpuMs,
                    cumulativeGpuMs = cumulativePassGpuMs,
                    cumulativeCrystals = update.cumulativeCrystals
                )
                updateBathStatus(nextBath)
                _telemetryState.update { t ->
                    t.copy(
                        cropWidth = geom.cropWidth,
                        cropHeight = geom.cropHeight,
                        workWidth = geom.workWidth,
                        workHeight = geom.workHeight,
                        lastRenderScale = request.renderScale,
                        lastRenderEmulsion = request.emulsionMode,
                        lensBypassed = request.lensProfileId == LensProfile.NATIVE_OFF.id,
                        evaluatedCrystals = update.cumulativeCrystals,
                        thermalStatusCode = health.thermalStatusCode,
                        thermalStatusLabel = health.thermalStatusLabel,
                        thermalHeadroom = health.thermalHeadroom,
                        jvmHeapUsedMb = health.jvmHeapUsedMb,
                        jvmHeapMaxMb = health.jvmHeapMaxMb
                    )
                }
            }
            pipeline.renderProgressive(
                request = request,
                priority = GpuPriority.FOREGROUND_DARKROOM,
                decodePreviewBitmap = false,
                exifOrientation = orientation,
                passCallback = passCb
            )
        } else {
            pipeline.render(request, GpuPriority.FOREGROUND_DARKROOM)
        }

        if (renderGeneration.get() != gen || res.cancelled) {
            if (renderGeneration.get() == gen) {
                _uiState.update { it.copy(isRendering = false, bathStatus = ProgressiveBathStatus()) }
            }
            return
        }

        if (res.ok && res.rgba8 != null && res.width > 0 && res.height > 0) {
            val bmp = AgxPipelineManager.rgba8ToDisplayP3Bitmap(res.rgba8, res.width, res.height, orientation)
            val health = telemetryReader.readSnapshot()

            // Only fetch a separate positive bitmap for Microscope if we don't already have one cached!
            val posBmpForMicroscope: Bitmap? = if (!targetSplitRight && request.xrayStage == XRayStage.FINAL) {
                bmp
            } else if (!targetSplitRight &&
                request.xrayStage == XRayStage.PASS3_EMULSION_DENSITY &&
                _uiState.value.positiveMicroscopeBitmap == null
            ) {
                val posReq = request.copy(
                    xrayStage = XRayStage.FINAL,
                    previewMaxLongEdge = if (request.renderScale == RenderScale.FULL_RES) DARKROOM_PREVIEW_LONG_EDGE else 0
                )
                val posRes = pipeline.render(posReq, GpuPriority.FOREGROUND_DARKROOM)
                if (posRes.ok && posRes.rgba8 != null && posRes.width > 0 && posRes.height > 0) {
                    AgxPipelineManager.rgba8ToDisplayP3Bitmap(posRes.rgba8, posRes.width, posRes.height, orientation)
                } else {
                    null
                }
            } else {
                null
            }

            val completedFullResMc = request.emulsionMode == EmulsionMode.MONTE_CARLO &&
                request.renderScale == RenderScale.FULL_RES
            if (renderGeneration.get() != gen) return
            val negIdForMcCache = _uiState.value.activeNegativeId
            val geomForMcCache = _uiState.value.controls.toGeometryEdit()
            val metaForMcCache = _uiState.value.metadata
            val viewModeForMcCache = if (request.xrayStage == XRayStage.PASS3_EMULSION_DENSITY) "NEG" else "POS"
            val completedTelemetry = TelemetrySummary(
                pass1Ms = res.pass1Ms,
                pass1_5Ms = res.pass1_5Ms,
                pass2Ms = res.pass2Ms,
                pass3Ms = res.pass3Ms,
                pass4Ms = res.pass4Ms,
                totalMs = res.totalMs,
                tilesCompleted = res.tilesCompleted,
                totalUniqueCrystals = res.totalUniqueCrystals,
                evaluatedCrystals = res.evaluatedCrystals,
                pass3CacheHit = res.pass3CacheHit,
                gpuName = res.gpuName,
                cropWidth = geom.cropWidth,
                cropHeight = geom.cropHeight,
                workWidth = geom.workWidth,
                workHeight = geom.workHeight,
                lastRenderScale = request.renderScale,
                lastRenderEmulsion = request.emulsionMode,
                lensBypassed = request.lensProfileId == LensProfile.NATIVE_OFF.id,
                thermalStatusCode = health.thermalStatusCode,
                thermalStatusLabel = health.thermalStatusLabel,
                thermalHeadroom = health.thermalHeadroom,
                jvmHeapUsedMb = health.jvmHeapUsedMb,
                jvmHeapMaxMb = health.jvmHeapMaxMb
            )
            _telemetryState.value = completedTelemetry
            _bathStatusState.value = ProgressiveBathStatus()
            _uiState.update { st ->
                if (renderGeneration.get() != gen) return@update st
                st.copy(
                    primaryBitmap = if (targetSplitRight) st.primaryBitmap else bmp,
                    primaryBitmapHasBakedGeometry = if (targetSplitRight) st.primaryBitmapHasBakedGeometry else false,
                    positiveMicroscopeBitmap = posBmpForMicroscope ?: st.positiveMicroscopeBitmap,
                    splitRightMcBitmap = if (targetSplitRight) bmp else st.splitRightMcBitmap,
                    bathNegBitmap = if (completedFullResMc) null else st.bathNegBitmap,
                    bathHybridPosBitmap = if (completedFullResMc) null else st.bathHybridPosBitmap,
                    mcCompletionTick = if (completedFullResMc) st.mcCompletionTick + 1 else st.mcCompletionTick,
                    isRendering = false,
                    hasFullResMcCache = if (completedFullResMc) true else st.hasFullResMcCache,
                    mcNeedsRedevelop = if (completedFullResMc) false else st.mcNeedsRedevelop,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = completionBanner ?: st.statusBanner,
                    telemetry = completedTelemetry
                )
            }

            // Neutral Hold-to-Compare bitmap is pre-warmed BEFORE the initial Hybrid/MC render so we
            // NEVER evict Pass3CacheKey immediately after a Hybrid/MC render!

            // Non-blocking persistent FullResMcCache write (P0 #1 + P1 #14 MCv2): UI already received
            // primaryBitmap and started the 400 ms crossfade above; persist full-resolution Display P3
            // JPEG + EXIF + geometry/vignette asynchronously on Dispatchers.IO via a joinable Job.
            if (!targetSplitRight && completedFullResMc && negIdForMcCache != null && negIdForMcCache > 0L) {
                val fullReq = request.copy(
                    outputTarget = OutputTarget.DISPLAY_RGBA8,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0
                )
                val mcHash = FullResMcCache.computeRecipeHash(fullReq, viewModeForMcCache, geomForMcCache)
                val cachedResRgba = if (request.previewMaxLongEdge == 0) res.rgba8 else null
                val cachedResW = res.width
                val cachedResH = res.height
                val activeDngSnapshot = activeDngCacheId
                mcPersistJob = persistScope.launch {
                    runCatching {
                        if (FullResMcCache.getFile(app, negIdForMcCache, viewModeForMcCache, mcHash) != null) {
                            return@runCatching
                        }
                        val (rgbaBytes, outW, outH) = if (cachedResRgba != null && cachedResW > 0 && cachedResH > 0) {
                            Triple(cachedResRgba, cachedResW, cachedResH)
                        } else {
                            if (renderGeneration.get() != gen) return@runCatching
                            val fullReadback = pipeline.withLoadedNegative(activeDngSnapshot) {
                                if (renderGeneration.get() != gen) null
                                else pipeline.render(fullReq, GpuPriority.FOREGROUND_DARKROOM)
                            }.second ?: return@runCatching
                            if (!fullReadback.ok || fullReadback.cancelled || fullReadback.rgba8 == null ||
                                fullReadback.width <= 0 || fullReadback.height <= 0
                            ) {
                                return@runCatching
                            }
                            Triple(fullReadback.rgba8, fullReadback.width, fullReadback.height)
                        }
                        FullResMcCache.putFromRgba8(
                            context = app,
                            photoId = negIdForMcCache,
                            viewMode = viewModeForMcCache,
                            recipeHash = mcHash,
                            rgba8 = rgbaBytes,
                            width = outW,
                            height = outH,
                            exifOrientation = orientation,
                            meta = metaForMcCache,
                            request = fullReq,
                            geometry = geomForMcCache
                        )
                    }
                }
            }
        } else {
            _uiState.update { st ->
                if (renderGeneration.get() != gen) return@update st
                st.copy(
                    isRendering = false,
                    bathStatus = ProgressiveBathStatus(),
                    bathNegBitmap = null,
                    bathHybridPosBitmap = null,
                    statusBanner = "Render error: ${res.error}"
                )
            }
        }
    }

    fun exportHeicP3(bitDepthMode: HeicBitDepthMode = _uiState.value.controls.heicBitDepthMode) {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        cancelActiveRenderOnly()
        flushRecipeToRoom(regenerateThumbnails = false)

        viewModelScope.launch {
            val label = if (bitDepthMode == HeicBitDepthMode.ARCHIVAL_10BIT_P3) {
                "10b P3 HEIC (Archival)"
            } else {
                "8b P3 HEIC (Gallery Zoom)"
            }
            _uiState.update {
                it.copy(
                    controls = it.controls.copy(heicBitDepthMode = bitDepthMode),
                    isExporting = true,
                    statusBanner = "Exporting $label..."
                )
            }
            val curState = _uiState.value
            val result = exportCoordinator.exportHeicP3(
                controls = curState.controls,
                bitDepthMode = bitDepthMode,
                captureDate = curState.captureDate,
                exifOrientation = curState.metadata?.orientation ?: 1,
                onBathProgress = { bath -> _uiState.update { st -> st.copy(bathStatus = bath) } }
            )
            val outcome = result.outcome
            _uiState.update {
                it.copy(
                    isExporting = false,
                    hasFullResMcCache = if (outcome.ok && result.isMonteCarlo) true else it.hasFullResMcCache,
                    mcNeedsRedevelop = if (outcome.ok && result.isMonteCarlo) false else it.mcNeedsRedevelop,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = if (outcome.ok) {
                        "Saved $label · ${outcome.byteSize / 1024} KB"
                    } else {
                        "HEIC Export failed: ${outcome.error}"
                    }
                )
            }
        }
    }

    fun exportJpegSrgb(shareAfter: Boolean) {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        cancelActiveRenderOnly()
        flushRecipeToRoom(regenerateThumbnails = false)

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    statusBanner = if (shareAfter) "Preparing 8b sRGB JPEG to share..." else "Saving 8b sRGB JPEG..."
                )
            }
            val curState = _uiState.value
            val result = exportCoordinator.exportJpegSrgb(
                controls = curState.controls,
                shareAfter = shareAfter,
                captureDate = curState.captureDate,
                exifOrientation = curState.metadata?.orientation ?: 1,
                onBathProgress = { bath -> _uiState.update { st -> st.copy(bathStatus = bath) } }
            )
            val outcome = result.outcome
            _uiState.update {
                it.copy(
                    isExporting = false,
                    hasFullResMcCache = if (outcome.ok && result.isMonteCarlo) true else it.hasFullResMcCache,
                    mcNeedsRedevelop = if (outcome.ok && result.isMonteCarlo) false else it.mcNeedsRedevelop,
                    bathStatus = ProgressiveBathStatus(),
                    pendingShareIntent = result.shareIntent,
                    statusBanner = if (outcome.ok) {
                        "sRGB JPEG ready · ${outcome.byteSize / 1024} KB"
                    } else {
                        "JPEG Export failed: ${outcome.error}"
                    }
                )
            }
        }
    }

    fun quickDevelopDisplayP3Jpeg() {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        cancelActiveRenderOnly()
        flushRecipeToRoom(regenerateThumbnails = false)
        val myExportGen = exportGeneration.incrementAndGet()

        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    statusBanner = "Saving Quick Develop (Display P3 JPEG)…"
                )
            }
            try {
                val curState = _uiState.value
                val result = exportCoordinator.exportDisplayP3Jpeg(
                    controls = curState.controls,
                    emulsionOverride = EmulsionMode.HYBRID,
                    captureDate = curState.captureDate,
                    exifOrientation = curState.metadata?.orientation ?: 1,
                    onBathProgress = {}
                )
                if (exportGeneration.get() != myExportGen) return@launch
                val outcome = result.outcome
                _uiState.update {
                    it.copy(
                        statusBanner = if (outcome.ok) {
                            "Saved Quick Develop · ${outcome.byteSize / 1024} KB"
                        } else {
                            outcome.error.ifBlank { "Quick Develop failed" }
                        }
                    )
                }
            } finally {
                if (exportGeneration.get() == myExportGen) {
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            bathStatus = ProgressiveBathStatus()
                        )
                    }
                }
            }
        }
    }

    fun studioDevelopDisplayP3Jpeg() {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        cancelActiveRenderOnly()
        flushRecipeToRoom(regenerateThumbnails = false)
        val myExportGen = exportGeneration.incrementAndGet()

        exportJob = viewModelScope.launch {
            val curState = _uiState.value
            val orientation = curState.metadata?.orientation ?: 1
            val negId = curState.activeNegativeId
            _uiState.update {
                it.copy(
                    isExporting = true,
                    statusBanner = null
                )
            }
            try {
                // If an async FullResMcCache write just finished or is completing, join it so we
                // get a zero-wait HIT without running Tray Emergence or re-invoking Vulkan!
                val pendingPersist = mcPersistJob
                if (pendingPersist?.isActive == true) {
                    runCatching { pendingPersist.join() }
                }
                if (!isActive || exportGeneration.get() != myExportGen) return@launch

                val mcReq = curState.controls.toRenderRequest(
                    emulsionOverride = EmulsionMode.MONTE_CARLO,
                    xrayOverride = XRayStage.FINAL,
                    outputTarget = OutputTarget.DISPLAY_RGBA8,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0,
                    captureDate = curState.captureDate,
                    exifOrientation = orientation
                )
                val mcHash = if (negId != null && negId > 0L) {
                    FullResMcCache.computeRecipeHash(
                        mcReq,
                        "POS",
                        curState.controls.toGeometryEdit()
                    )
                } else {
                    null
                }
                val isCacheHit = if (negId != null && mcHash != null) {
                    withContext(Dispatchers.IO) {
                        FullResMcCache.getFile(app, negId, "POS", mcHash) != null
                    }
                } else {
                    false
                }

                if (!isCacheHit) {
                    _uiState.update {
                        it.copy(
                            bathStatus = ProgressiveBathStatus(
                                isActive = true,
                                progress01 = 0.01f,
                                stageLabel = "Initializing Studio MC"
                            )
                        )
                    }
                    // Prepare Orange-Mask NEG & Hybrid POS bitmaps so Studio Develop plays the
                    // Full-Frame "Darkroom Tray Emergence" development animation on MISS.
                    val (negBmp, posBmp) = withContext(Dispatchers.IO) {
                        prepareTrayEmergenceBitmaps(curState.controls, curState.captureDate, orientation)
                    }
                    if (!isActive || exportGeneration.get() != myExportGen) return@launch
                    _uiState.update {
                        it.copy(
                            bathNegBitmap = negBmp,
                            bathHybridPosBitmap = posBmp
                        )
                    }
                } else {
                    _uiState.update { it.copy(statusBanner = "Exporting cached Studio Develop…") }
                }

                if (!isActive || exportGeneration.get() != myExportGen) return@launch

                val result = exportCoordinator.exportDisplayP3Jpeg(
                    controls = curState.controls,
                    emulsionOverride = EmulsionMode.MONTE_CARLO,
                    captureDate = curState.captureDate,
                    exifOrientation = orientation,
                    onBathProgress = { bath ->
                        if (exportGeneration.get() == myExportGen) {
                            updateBathStatus(bath)
                        }
                    },
                    photoId = negId,
                    pendingMcPersistJob = pendingPersist
                )
                if (!isActive || exportGeneration.get() != myExportGen) return@launch
                val outcome = result.outcome
                _uiState.update {
                    it.copy(
                        hasFullResMcCache = if (outcome.ok) true else it.hasFullResMcCache,
                        mcNeedsRedevelop = if (outcome.ok) false else it.mcNeedsRedevelop,
                        mcCompletionTick = if (outcome.ok && !result.cacheHit) it.mcCompletionTick + 1 else it.mcCompletionTick,
                        statusBanner = if (outcome.ok) {
                            if (result.cacheHit) {
                                "Saved Studio Develop (Instant) · ${outcome.byteSize / 1024} KB"
                            } else {
                                "Saved Studio Develop · ${outcome.byteSize / 1024} KB"
                            }
                        } else {
                            outcome.error.ifBlank { "Studio Develop failed" }
                        }
                    )
                }
            } finally {
                if (exportGeneration.get() == myExportGen) {
                    _bathStatusState.value = ProgressiveBathStatus()
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            bathStatus = ProgressiveBathStatus(),
                            bathNegBitmap = null,
                            bathHybridPosBitmap = null
                        )
                    }
                }
            }
        }
    }

    fun exportOriginalDng() {
        val curState = _uiState.value
        val dngPath = curState.activeDngPath
        if (dngPath.isNullOrBlank() || curState.isExporting) {
            _uiState.update { it.copy(statusBanner = "No source DNG file available for this frame") }
            return
        }
        val myExportGen = exportGeneration.incrementAndGet()
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    statusBanner = "Copying Original 16-bit DNG…"
                )
            }
            try {
                val outcome = exportCoordinator.exportOriginalDng(
                    dngPath = dngPath,
                    capturedAtMs = curState.capturedAtMs
                )
                if (exportGeneration.get() != myExportGen) return@launch
                _uiState.update {
                    it.copy(
                        statusBanner = if (outcome.ok) {
                            "Saved Original DNG · ${"%.1f".format(outcome.byteSize / (1024f * 1024f))} MB"
                        } else {
                            outcome.error.ifBlank { "Original DNG export failed" }
                        }
                    )
                }
            } finally {
                if (exportGeneration.get() == myExportGen) {
                    _uiState.update { it.copy(isExporting = false) }
                }
            }
        }
    }

    fun clearPendingShareIntent() {
        _uiState.update { it.copy(pendingShareIntent = null) }
    }

    override fun onCleared() {
        pipeline.cancelCurrentRender()
        flushRecipeToRoom(regenerateThumbnails = true)
        app.setForegroundDarkroomActive(false)
        super.onCleared()
    }

    companion object {
        const val DARKROOM_PREVIEW_LONG_EDGE = 1600
        private const val KEY_ACTIVE_NEGATIVE_ID = "darkroom_active_negative_id"
        private const val KEY_ACTIVE_DNG_PATH = "darkroom_active_dng_path"
    }
}
