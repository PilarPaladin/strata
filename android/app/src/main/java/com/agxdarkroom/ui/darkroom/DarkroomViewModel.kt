package com.agxdarkroom.ui.darkroom

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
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
    val mcNeedsRedevelop: Boolean = false,
    val hasFullResMcCache: Boolean = false,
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
    @Volatile
    private var lastThermalHeadroomPollMs: Long = 0L
    @Volatile
    private var cachedThermalHeadroom: Float = Float.NaN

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
        cancelActiveRenderOnly()
        val loadGen = renderGeneration.incrementAndGet()

        val initialControls = DarkroomControlsState.fromRecipe(
            recipe = entity.toRecipe(),
            initialXRayStage = XRayStage.FINAL
        )
        _uiState.update {
            it.copy(
                activeNegativeId = entity.id,
                controls = initialControls,
                metadata = null,
                primaryBitmap = null,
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
            _uiState.update {
                it.copy(
                    isLoadingDng = false,
                    metadata = meta,
                    loadedFileName = File(entity.dngPath).name,
                    statusBanner = null
                )
            }
            scheduleRender(debounceMs = 0L, trigger = RenderTrigger.INITIAL_LOAD)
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
                    controls = it.controls.copy(xrayStage = XRayStage.FINAL),
                    metadata = null,
                    isLoadingDng = true,
                    primaryBitmap = null,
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
            _uiState.update {
                it.copy(
                    isLoadingDng = false,
                    metadata = meta,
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
        cancelActiveRenderOnly()
        recipeSaveJob?.cancel()
        recipeDirty = false
        thumbsStale = false
        val loadGen = renderGeneration.incrementAndGet()

        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNegativeId = null,
                    controls = it.controls.copy(xrayStage = XRayStage.FINAL),
                    metadata = null,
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
            val markDirtyMc = !pass4Only &&
                (next.emulsionMode == EmulsionMode.MONTE_CARLO || next.splitScreenEnabled)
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

    fun toggleNegativePositive() {
        updateControls(immediate = true, persistRecipe = false, pass4Only = true) { prev ->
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
            val nextControls = if (s.controls.splitScreenEnabled) {
                s.controls
            } else {
                s.controls.copy(emulsionMode = EmulsionMode.MONTE_CARLO)
            }
            s.copy(
                controls = nextControls,
                mcNeedsRedevelop = false
            )
        }
        scheduleRecipeAutoSave()
        scheduleRender(debounceMs = 0L, trigger = RenderTrigger.EXPLICIT_MC_DEVELOP)
    }

    fun refreshDeviceHealthTelemetry() {
        val (statusCode, statusLabel) = readThermalStatus()
        val headroom = readThermalHeadroom10s()
        val (heapUsed, heapMax) = readJvmHeapMb()
        _uiState.update { st ->
            st.copy(
                telemetry = st.telemetry.copy(
                    thermalStatusCode = statusCode,
                    thermalStatusLabel = statusLabel,
                    thermalHeadroom = headroom,
                    jvmHeapUsedMb = heapUsed,
                    jvmHeapMaxMb = heapMax
                )
            )
        }
    }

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

    fun toggleSplitScreen(enabled: Boolean) {
        _uiState.update { s ->
            s.copy(controls = s.controls.copy(splitScreenEnabled = enabled))
        }
        if (_uiState.value.metadata != null) {
            scheduleRender(
                debounceMs = 0L,
                trigger = if (enabled) RenderTrigger.EXPLICIT_MC_DEVELOP else RenderTrigger.PASS4_ONLY
            )
        }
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

    private fun scheduleRender(
        debounceMs: Long,
        trigger: RenderTrigger = RenderTrigger.PRE_EMULSION_EDIT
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
                !state.mcNeedsRedevelop &&
                !controls.splitScreenEnabled

            val runFullResProgressiveMc = trigger == RenderTrigger.EXPLICIT_MC_DEVELOP &&
                (controls.emulsionMode == EmulsionMode.MONTE_CARLO || controls.splitScreenEnabled)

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
                if (controls.splitScreenEnabled) {
                    val hybridReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.HYBRID,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.PROXY_2MP
                    )
                    if (trigger == RenderTrigger.PRE_EMULSION_EDIT || trigger == RenderTrigger.INITIAL_LOAD) {
                        // Never auto-restart Full-Res MC while scrubbing sliders in Split-Screen mode!
                        runFullFrameRender(
                            request = hybridReq,
                            meta = meta,
                            targetSplitRight = false,
                            useProgressiveMc = false,
                            gen = gen
                        )
                    } else {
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

                        val mcReq = controls.toRenderRequest(
                            emulsionOverride = EmulsionMode.MONTE_CARLO,
                            outputTarget = OutputTarget.DISPLAY_RGBA8,
                            renderScale = RenderScale.FULL_RES,
                            previewMaxLongEdge = DARKROOM_PREVIEW_LONG_EDGE
                        )
                        val needProgressive = trigger == RenderTrigger.EXPLICIT_MC_DEVELOP &&
                            (!state.hasFullResMcCache || state.mcNeedsRedevelop)
                        runFullFrameRender(
                            request = mcReq,
                            meta = meta,
                            targetSplitRight = true,
                            useProgressiveMc = needProgressive,
                            gen = gen
                        )
                    }
                } else if (runPass4CachedMc) {
                    // Instant ~2-5 ms Pass 4-only update straight from VRAM Pass3CacheKey!
                    val cachedMcReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = DARKROOM_PREVIEW_LONG_EDGE
                    )
                    runFullFrameRender(
                        request = cachedMcReq,
                        meta = meta,
                        targetSplitRight = false,
                        useProgressiveMc = false,
                        gen = gen
                    )
                } else if (runFullResProgressiveMc) {
                    val mcReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = DARKROOM_PREVIEW_LONG_EDGE
                    )
                    runFullFrameRender(
                        request = mcReq,
                        meta = meta,
                        targetSplitRight = false,
                        useProgressiveMc = true,
                        gen = gen
                    )
                } else {
                    // Instant ~30 ms Hybrid proxy preview (both in Hybrid mode & while scrubbing in MC mode!)
                    val hybridReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.HYBRID,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.PROXY_2MP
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
        gen: Long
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
                val (thermalCode, thermalLabel) = readThermalStatus()
                val thermalHeadroom = readThermalHeadroom10s()
                val (heapUsed, heapMax) = readJvmHeapMb()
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
                            cumulativeGpuMs = cumulativePassGpuMs,
                            cumulativeCrystals = update.cumulativeCrystals
                        ),
                        telemetry = st.telemetry.copy(
                            cropWidth = geom.cropWidth,
                            cropHeight = geom.cropHeight,
                            workWidth = geom.workWidth,
                            workHeight = geom.workHeight,
                            lastRenderScale = request.renderScale,
                            lastRenderEmulsion = request.emulsionMode,
                            lensBypassed = request.lensProfileId == LensProfile.NATIVE_OFF.id,
                            evaluatedCrystals = update.cumulativeCrystals,
                            thermalStatusCode = thermalCode,
                            thermalStatusLabel = thermalLabel,
                            thermalHeadroom = thermalHeadroom,
                            jvmHeapUsedMb = heapUsed,
                            jvmHeapMaxMb = heapMax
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
            val (thermalCode, thermalLabel) = readThermalStatus()
            val thermalHeadroom = readThermalHeadroom10s()
            val (heapUsed, heapMax) = readJvmHeapMb()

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
            _uiState.update { st ->
                if (renderGeneration.get() != gen) return@update st
                st.copy(
                    primaryBitmap = if (targetSplitRight) st.primaryBitmap else bmp,
                    positiveMicroscopeBitmap = posBmpForMicroscope ?: st.positiveMicroscopeBitmap,
                    splitRightMcBitmap = if (targetSplitRight) bmp else st.splitRightMcBitmap,
                    isRendering = false,
                    hasFullResMcCache = if (completedFullResMc) true else st.hasFullResMcCache,
                    mcNeedsRedevelop = if (completedFullResMc) false else st.mcNeedsRedevelop,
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
                        cropWidth = geom.cropWidth,
                        cropHeight = geom.cropHeight,
                        workWidth = geom.workWidth,
                        workHeight = geom.workHeight,
                        outputWidth = res.width,
                        outputHeight = res.height,
                        lastRenderScale = request.renderScale,
                        lastRenderEmulsion = request.emulsionMode,
                        lensBypassed = request.lensProfileId == LensProfile.NATIVE_OFF.id,
                        thermalStatusCode = thermalCode,
                        thermalStatusLabel = thermalLabel,
                        thermalHeadroom = thermalHeadroom,
                        jvmHeapUsedMb = heapUsed,
                        jvmHeapMaxMb = heapMax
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
                    hasFullResMcCache = if (outcome.ok && isMc) true else it.hasFullResMcCache,
                    mcNeedsRedevelop = if (outcome.ok && isMc) false else it.mcNeedsRedevelop,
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
                    hasFullResMcCache = if (outcome.ok && isMc) true else it.hasFullResMcCache,
                    mcNeedsRedevelop = if (outcome.ok && isMc) false else it.mcNeedsRedevelop,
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

    private fun readThermalStatus(): Pair<Int, String> {
        val status = try {
            powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        } catch (_: Throwable) {
            PowerManager.THERMAL_STATUS_NONE
        }
        val label = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
            else -> "Status $status"
        }
        return status to label
    }

    private fun readThermalHeadroom10s(): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Float.NaN
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastThermalHeadroomPollMs < 1100L && !cachedThermalHeadroom.isNaN()) {
            return cachedThermalHeadroom
        }
        return try {
            val h = powerManager?.getThermalHeadroom(10) ?: Float.NaN
            lastThermalHeadroomPollMs = nowMs
            if (!h.isNaN() && h >= 0f) {
                cachedThermalHeadroom = h
                h
            } else {
                cachedThermalHeadroom
            }
        } catch (_: Throwable) {
            cachedThermalHeadroom
        }
    }

    private fun readJvmHeapMb(): Pair<Long, Long> {
        val rt = Runtime.getRuntime()
        val usedMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
        val maxMb = (rt.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
        return usedMb to maxMb
    }

    /**
     * Copies SAF-picked DNGs into persistent filesDir/negatives/ (NOT evictable cacheDir!).
     */
    private fun copyUriToPersistentDng(uri: Uri): File? {
        return try {
            val dir = File(app.filesDir, "negatives").apply { mkdirs() }
            val target = File(dir, "STRATA_IMPORT_${System.currentTimeMillis()}.dng")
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
