package com.agxdarkroom.ui.darkroom

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.export.HeicP3Exporter
import com.agxdarkroom.export.JpegSrgbExporter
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
    val controls: DarkroomControlsState = DarkroomControlsState(),
    val metadata: NativeDngMetadata? = null,
    val loadedFileName: String = "No DNG loaded",
    val primaryBitmap: Bitmap? = null,
    val positiveMicroscopeBitmap: Bitmap? = null,
    val splitRightMcBitmap: Bitmap? = null,
    val isLoadingDng: Boolean = false,
    val isRendering: Boolean = false,
    val isExporting: Boolean = false,
    val statusBanner: String? = null,
    val bathStatus: ProgressiveBathStatus = ProgressiveBathStatus(),
    val telemetry: TelemetrySummary = TelemetrySummary(),
    val pendingShareIntent: Intent? = null
)

class DarkroomViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AgxDarkroomApp
    private val pipeline: AgxPipelineManager = app.pipelineManager
    private val powerManager = application.getSystemService(PowerManager::class.java)

    // Independent IO scope so recipe flushes in onCleared() never get dropped when viewModelScope cancels
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow(DarkroomUiState())
    val uiState: StateFlow<DarkroomUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var renderJob: Job? = null
    private var exportJob: Job? = null
    private var recipeSaveJob: Job? = null

    private val renderGeneration = AtomicLong(0L)

    @Volatile
    private var recipeDirty: Boolean = false
    @Volatile
    private var thumbsStale: Boolean = false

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
        cancelActiveRenderOnly()
        flushRecipeToRoom(regenerateThumbnails = false)
    }

    private fun cancelActiveRenderOnly() {
        renderGeneration.incrementAndGet()
        renderJob?.cancel()
        renderJob = null
        if (!_uiState.value.isExporting) {
            pipeline.cancelCurrentRender()
        }
        _uiState.update { it.copy(isRendering = false, bathStatus = ProgressiveBathStatus()) }
    }

    /**
     * Opens a Film Roll negative in Darkroom:
     * - Awaits flushing any previous negative's dirty recipe first (zero race!)
     * - Clears stale metadata immediately (zero cross-shot corruption on missing/corrupt DNG!)
     * - Opens Negative-First (XRayStage.PASS3_EMULSION_DENSITY) with fast Hybrid entry if desired,
     *   or restored recipe with Negative-first preview and 1-tap NEG/POS flip (~1-3 ms cached).
     */
    fun openNegative(entity: NegativeEntity) {
        val prevId = _uiState.value.activeNegativeId
        val prevNeedsFlush = prevId != null && (recipeDirty || thumbsStale)
        val prevRecipe = if (prevNeedsFlush) _uiState.value.controls.toNegativeRecipe() else null
        recipeSaveJob?.cancel()
        recipeDirty = false
        thumbsStale = false

        loadJob?.cancel()
        cancelActiveRenderOnly()
        val loadGen = renderGeneration.incrementAndGet()

        val initialControls = DarkroomControlsState.fromRecipe(
            recipe = entity.toRecipe(),
            initialXRayStage = XRayStage.PASS3_EMULSION_DENSITY
        )
        _uiState.update {
            it.copy(
                activeNegativeId = entity.id,
                controls = initialControls,
                metadata = null,
                primaryBitmap = null,
                positiveMicroscopeBitmap = null,
                splitRightMcBitmap = null,
                bathStatus = ProgressiveBathStatus(),
                isLoadingDng = true,
                loadedFileName = File(entity.dngPath).name,
                statusBanner = "Loading negative..."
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
                _uiState.update {
                    it.copy(
                        controls = DarkroomControlsState.fromRecipe(
                            recipe = latestRecipe,
                            initialXRayStage = XRayStage.PASS3_EMULSION_DENSITY
                        )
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
            _uiState.update {
                it.copy(
                    isLoadingDng = false,
                    metadata = meta,
                    loadedFileName = File(entity.dngPath).name,
                    statusBanner = null
                )
            }
            scheduleRender(debounceMs = 0L)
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
                    statusBanner = "Importing DNG negative..."
                )
            }
            val localFile = withContext(Dispatchers.IO) { copyUriToPersistentDng(uri) }
            if (!isActive || renderGeneration.get() != loadGen) return@launch
            if (localFile == null) {
                _uiState.update {
                    it.copy(isLoadingDng = false, statusBanner = "Failed to read DNG from picker")
                }
                return@launch
            }
            val stock = _uiState.value.controls.stock
            val insertedId = withContext(Dispatchers.IO) {
                app.vaultRepository.importExternalDng(localFile, stock)
            }
            loadDngFromPath(localFile.absolutePath, localFile.name, negativeId = insertedId)
        }
    }

    fun loadDngFromPath(
        path: String,
        displayName: String = File(path).name,
        negativeId: Long? = null
    ) {
        loadJob?.cancel()
        cancelActiveRenderOnly()
        recipeSaveJob?.cancel()
        recipeDirty = false
        thumbsStale = false
        val loadGen = renderGeneration.incrementAndGet()

        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNegativeId = negativeId,
                    controls = it.controls.copy(xrayStage = XRayStage.PASS3_EMULSION_DENSITY),
                    metadata = null,
                    isLoadingDng = true,
                    primaryBitmap = null,
                    positiveMicroscopeBitmap = null,
                    splitRightMcBitmap = null,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = "Calibrating Pass 1 (GainMap + ACEScg)..."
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
            _uiState.update {
                it.copy(
                    isLoadingDng = false,
                    metadata = meta,
                    loadedFileName = displayName,
                    statusBanner = null
                )
            }
            scheduleRender(debounceMs = 0L)
        }
    }

    fun loadSyntheticCalibrationChart() {
        flushRecipeToRoom(regenerateThumbnails = true)
        loadJob?.cancel()
        cancelActiveRenderOnly()
        recipeSaveJob?.cancel()
        recipeDirty = false
        thumbsStale = false
        val loadGen = renderGeneration.incrementAndGet()

        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNegativeId = null,
                    controls = it.controls.copy(xrayStage = XRayStage.PASS3_EMULSION_DENSITY),
                    metadata = null,
                    isLoadingDng = true,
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
            scheduleRender(debounceMs = 0L)
        }
    }

    fun updateControls(
        immediate: Boolean = false,
        persistRecipe: Boolean = true,
        transform: (DarkroomControlsState) -> DarkroomControlsState
    ) {
        _uiState.update { s ->
            s.copy(controls = transform(s.controls).withClampedValues())
        }
        if (persistRecipe) {
            scheduleRecipeAutoSave()
        }
        if (_uiState.value.metadata != null) {
            scheduleRender(debounceMs = if (immediate) 0L else 45L)
        }
    }

    fun toggleNegativePositive() {
        updateControls(immediate = true, persistRecipe = false) { prev ->
            val nextStage = if (prev.isNegativePreview) {
                XRayStage.FINAL
            } else {
                XRayStage.PASS3_EMULSION_DENSITY
            }
            prev.copy(xrayStage = nextStage)
        }
    }

    fun selectStock(stock: FilmStock) = updateControls(immediate = true) { prev ->
        if (prev.autoPairLens) {
            val paired = pipeline.getAutoPairedLensForStock(stock)
            prev.copy(
                stock = stock,
                lensProfileId = paired.id,
                opticalStopF = prev.opticalStopF.coerceAtLeast(paired.minFNumber)
            )
        } else {
            prev.copy(stock = stock)
        }
    }

    fun selectWbMode(mode: WbMode) = updateControls(immediate = true) { it.copy(wbMode = mode) }

    fun selectEmulsionMode(mode: EmulsionMode) = updateControls(immediate = true) { it.copy(emulsionMode = mode) }

    fun selectLensProfile(profile: LensProfile) = updateControls(immediate = true) { prev ->
        val minF = if (profile == LensProfile.NATIVE_OFF) 1.4f else profile.minFNumber
        prev.copy(
            autoPairLens = false,
            lensProfileId = profile.id,
            opticalStopF = prev.opticalStopF.coerceAtLeast(minF)
        )
    }

    fun enableAutoPairLens() = updateControls(immediate = true) { prev ->
        val paired = pipeline.getAutoPairedLensForStock(prev.stock)
        prev.copy(
            autoPairLens = true,
            lensProfileId = paired.id,
            opticalStopF = prev.opticalStopF.coerceAtLeast(paired.minFNumber)
        )
    }

    fun updateOpticalStop(fStop: Float) = updateControls(immediate = false) { prev ->
        prev.copy(opticalStopF = fStop)
    }

    fun selectCropFactor(cropFactor: Float) = updateControls(immediate = true) { it.copy(cropFactor = cropFactor) }

    fun selectAspectRatio(preset: AspectRatioPreset) = updateControls(immediate = true) {
        it.copy(aspectRatioMode = preset.id)
    }

    fun toggleSplitScreen(enabled: Boolean) = updateControls(immediate = true, persistRecipe = false) {
        it.copy(splitScreenEnabled = enabled)
    }

    fun updateSplitPosition(pos: Float) {
        _uiState.update { it.copy(controls = it.controls.copy(splitPosition = pos.coerceIn(0.05f, 0.95f))) }
    }

    fun updateZoomState(zoomScale: Float, panNormX: Float, panNormY: Float) {
        _uiState.update {
            it.copy(
                controls = it.controls.copy(
                    zoomScale = zoomScale.coerceIn(1.0f, 4.0f),
                    panNormX = panNormX.coerceIn(0f, 1f),
                    panNormY = panNormY.coerceIn(0f, 1f)
                )
            )
        }
    }

    fun resetZoom() {
        updateZoomState(1.0f, 0.5f, 0.5f)
    }

    fun getCurrentRenderRequest(forcePositive: Boolean = false): DarkroomRenderRequest =
        _uiState.value.controls.toRenderRequest(
            xrayOverride = if (forcePositive) XRayStage.FINAL else null,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.PROXY_2MP
        )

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

    fun flushRecipeToRoom(regenerateThumbnails: Boolean = true) {
        val negId = _uiState.value.activeNegativeId ?: return
        val shouldSave = recipeDirty || (regenerateThumbnails && thumbsStale)
        if (!shouldSave) return
        recipeSaveJob?.cancel()
        val recipe = _uiState.value.controls.toNegativeRecipe()
        recipeDirty = false
        if (regenerateThumbnails) {
            thumbsStale = false
        }
        persistScope.launch {
            app.vaultRepository.saveRecipe(negId, recipe, regenerateThumbnails = regenerateThumbnails)
        }
    }

    private fun scheduleRender(debounceMs: Long) {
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

            // v3.1: Full-Res Monte Carlo AT ALL TIMES in Darkroom (with lightweight 1600px bath preview),
            // caching full-res Pass 3C density in VRAM so NEG/POS & Export Save take ~8-16 ms!
            val isFullResMc = controls.emulsionMode == EmulsionMode.MONTE_CARLO || controls.splitScreenEnabled

            _uiState.update {
                it.copy(
                    isRendering = true,
                    bathStatus = if (isFullResMc) {
                        ProgressiveBathStatus(isActive = true, stageLabel = "Wetting Full-Res Emulsion")
                    } else {
                        ProgressiveBathStatus()
                    }
                )
            }

            withContext(Dispatchers.IO) {
                if (renderGeneration.get() != gen) return@withContext
                if (controls.splitScreenEnabled) {
                    // Left side: fast Hybrid proxy
                    val hybridReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.HYBRID,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.PROXY_2MP
                    )
                    val hybridRes = pipeline.render(hybridReq, GpuPriority.FOREGROUND_DARKROOM)
                    if (!isActive || hybridRes.cancelled || renderGeneration.get() != gen) return@withContext
                    if (hybridRes.ok && hybridRes.rgba8 != null) {
                        val leftBmp = AgxPipelineManager.rgba8ToDisplayP3Bitmap(
                            hybridRes.rgba8, hybridRes.width, hybridRes.height, meta.orientation
                        )
                        _uiState.update { st ->
                            if (renderGeneration.get() != gen) st
                            else st.copy(
                                primaryBitmap = leftBmp,
                                positiveMicroscopeBitmap = if (!controls.isNegativePreview) leftBmp else st.positiveMicroscopeBitmap
                            )
                        }
                    }

                    // Right side: Full-Res Progressive Monte Carlo with lightweight 1600px preview
                    val mcReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = DARKROOM_PREVIEW_LONG_EDGE
                    )
                    runFullFrameRender(mcReq, meta, targetSplitRight = true, gen = gen)
                } else {
                    val useFullRes = controls.emulsionMode == EmulsionMode.MONTE_CARLO
                    val req = controls.toRenderRequest(
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = if (useFullRes) RenderScale.FULL_RES else RenderScale.PROXY_2MP,
                        previewMaxLongEdge = if (useFullRes) DARKROOM_PREVIEW_LONG_EDGE else 0
                    )
                    runFullFrameRender(req, meta, targetSplitRight = false, gen = gen)
                }
            }
        }
    }

    private fun runFullFrameRender(
        request: DarkroomRenderRequest,
        meta: NativeDngMetadata,
        targetSplitRight: Boolean,
        gen: Long
    ) {
        val orientation = meta.orientation
        val isMc = request.emulsionMode == EmulsionMode.MONTE_CARLO

        val res = if (isMc) {
            val passCb = DevelopmentPassCallback { update ->
                if (renderGeneration.get() != gen) return@DevelopmentPassCallback
                val thermal = readThermalHeadroom()
                _uiState.update { st ->
                    if (renderGeneration.get() != gen) return@update st
                    val nextPrimary = if (!targetSplitRight && update.previewBitmap != null) {
                        update.previewBitmap
                    } else {
                        st.primaryBitmap
                    }
                    val nextSplit = if (targetSplitRight && update.previewBitmap != null) {
                        update.previewBitmap
                    } else {
                        st.splitRightMcBitmap
                    }
                    val nextPos = if (!targetSplitRight && request.xrayStage == XRayStage.FINAL && update.previewBitmap != null) {
                        update.previewBitmap
                    } else {
                        st.positiveMicroscopeBitmap
                    }
                    st.copy(
                        primaryBitmap = nextPrimary,
                        positiveMicroscopeBitmap = nextPos,
                        splitRightMcBitmap = nextSplit,
                        bathStatus = ProgressiveBathStatus(
                            isActive = update.progress01 < 0.999f,
                            passIndex = update.passIndex,
                            totalPasses = update.totalPasses,
                            progress01 = update.progress01,
                            stageLabel = update.stageLabel,
                            activeStratum = update.activeStratum,
                            activeLayerMask = update.activeLayerMask,
                            lastPassGpuMs = update.gpuMs,
                            cumulativeCrystals = update.cumulativeCrystals
                        ),
                        telemetry = st.telemetry.copy(
                            evaluatedCrystals = update.cumulativeCrystals,
                            thermalHeadroom = thermal
                        )
                    )
                }
            }
            pipeline.renderProgressive(
                request = request,
                priority = GpuPriority.FOREGROUND_DARKROOM,
                decodePreviewBitmap = true,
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
            val thermal = readThermalHeadroom()

            // If we are in Negative-first mode, also grab a ~2ms cached positive bitmap for Microscope Photo/Minimap!
            val posBmpForMicroscope: Bitmap? = if (!targetSplitRight && request.xrayStage == XRayStage.FINAL) {
                bmp
            } else if (!targetSplitRight && request.xrayStage == XRayStage.PASS3_EMULSION_DENSITY) {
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

            if (renderGeneration.get() != gen) return
            _uiState.update { st ->
                if (renderGeneration.get() != gen) return@update st
                st.copy(
                    primaryBitmap = if (targetSplitRight) st.primaryBitmap else bmp,
                    positiveMicroscopeBitmap = posBmpForMicroscope ?: st.positiveMicroscopeBitmap,
                    splitRightMcBitmap = if (targetSplitRight) bmp else st.splitRightMcBitmap,
                    isRendering = false,
                    bathStatus = ProgressiveBathStatus(),
                    telemetry = TelemetrySummary(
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
                        thermalHeadroom = thermal
                    )
                )
            }
        } else {
            _uiState.update { st ->
                if (renderGeneration.get() != gen) return@update st
                st.copy(
                    isRendering = false,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = "Render error: ${res.error}"
                )
            }
        }
    }

    fun exportHeicP3(bitDepthMode: HeicBitDepthMode = _uiState.value.controls.heicBitDepthMode) {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
        cancelActiveRenderOnly()
        flushRecipeToRoom(regenerateThumbnails = false)

        exportJob = viewModelScope.launch {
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
            // Exports ALWAYS output positive print (XRayStage.FINAL), hitting Pass3CacheKey in ~8-16 ms when MC was rendered!
            val req = _uiState.value.controls.toRenderRequest(
                xrayOverride = XRayStage.FINAL,
                renderScale = RenderScale.FULL_RES,
                previewMaxLongEdge = 0
            )
            val crop = _uiState.value.controls.cropFactor
            val isMc = req.emulsionMode == EmulsionMode.MONTE_CARLO
            val progressCb = if (isMc) {
                DevelopmentPassCallback { update ->
                    _uiState.update { st ->
                        st.copy(
                            bathStatus = ProgressiveBathStatus(
                                isActive = true,
                                passIndex = update.passIndex,
                                totalPasses = update.totalPasses,
                                progress01 = update.progress01,
                                stageLabel = update.stageLabel,
                                activeStratum = update.activeStratum,
                                activeLayerMask = update.activeLayerMask,
                                lastPassGpuMs = update.gpuMs,
                                cumulativeCrystals = update.cumulativeCrystals
                            )
                        )
                    }
                }
            } else {
                null
            }
            val outcome = withContext(Dispatchers.IO) {
                HeicP3Exporter.exportFullResHeicP3(
                    context = app,
                    pipeline = pipeline,
                    request = req,
                    priority = GpuPriority.FOREGROUND_DARKROOM,
                    bitDepthMode = bitDepthMode,
                    cropFactor = crop,
                    onProgress = progressCb
                )
            }
            _uiState.update {
                it.copy(
                    isExporting = false,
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

        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    statusBanner = if (shareAfter) "Preparing 8b sRGB JPEG to share..." else "Saving 8b sRGB JPEG..."
                )
            }
            val req = _uiState.value.controls.toRenderRequest(
                xrayOverride = XRayStage.FINAL,
                renderScale = RenderScale.FULL_RES,
                previewMaxLongEdge = 0
            )
            val crop = _uiState.value.controls.cropFactor
            val isMc = req.emulsionMode == EmulsionMode.MONTE_CARLO
            val progressCb = if (isMc) {
                DevelopmentPassCallback { update ->
                    _uiState.update { st ->
                        st.copy(
                            bathStatus = ProgressiveBathStatus(
                                isActive = true,
                                passIndex = update.passIndex,
                                totalPasses = update.totalPasses,
                                progress01 = update.progress01,
                                stageLabel = update.stageLabel,
                                activeStratum = update.activeStratum,
                                activeLayerMask = update.activeLayerMask,
                                lastPassGpuMs = update.gpuMs,
                                cumulativeCrystals = update.cumulativeCrystals
                            )
                        )
                    }
                }
            } else {
                null
            }
            val outcome = withContext(Dispatchers.IO) {
                if (shareAfter) {
                    JpegSrgbExporter.exportForShare(app, pipeline, req, cropFactor = crop, onProgress = progressCb)
                } else {
                    JpegSrgbExporter.exportToGallery(app, pipeline, req, cropFactor = crop, onProgress = progressCb)
                }
            }
            val shareIntent = if (shareAfter && outcome.ok && outcome.uri != null) {
                JpegSrgbExporter.buildShareIntent(outcome.uri, req.stock.displayName)
            } else {
                null
            }
            _uiState.update {
                it.copy(
                    isExporting = false,
                    bathStatus = ProgressiveBathStatus(),
                    pendingShareIntent = shareIntent,
                    statusBanner = if (outcome.ok) {
                        "sRGB JPEG ready · ${outcome.byteSize / 1024} KB"
                    } else {
                        "JPEG Export failed: ${outcome.error}"
                    }
                )
            }
        }
    }

    fun clearPendingShareIntent() {
        _uiState.update { it.copy(pendingShareIntent = null) }
    }

    private fun readThermalHeadroom(): Float = try {
        powerManager?.getThermalHeadroom(5) ?: 0f
    } catch (_: Throwable) {
        0f
    }

    /**
     * Copies SAF-picked DNGs into persistent filesDir/negatives/ (NOT evictable cacheDir!).
     */
    private fun copyUriToPersistentDng(uri: Uri): File? {
        return try {
            val dir = File(app.filesDir, "negatives").apply { mkdirs() }
            val target = File(dir, "AGX_IMPORT_${System.currentTimeMillis()}.dng")
            app.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            target
        } catch (_: Throwable) {
            null
        }
    }

    override fun onCleared() {
        flushRecipeToRoom(regenerateThumbnails = true)
        app.setForegroundDarkroomActive(false)
        super.onCleared()
    }

    companion object {
        const val DARKROOM_PREVIEW_LONG_EDGE = 1600
    }
}
