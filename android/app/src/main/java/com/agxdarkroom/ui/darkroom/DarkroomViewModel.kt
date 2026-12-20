package com.agxdarkroom.ui.darkroom

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.camera.CameraCoordinateMapper
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.export.HeicP3Exporter
import com.agxdarkroom.export.JpegSrgbExporter
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.NativeDngMetadata
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.RoiRect
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class DarkroomUiState(
    val activeNegativeId: Long? = null,
    val controls: DarkroomControlsState = DarkroomControlsState(),
    val metadata: NativeDngMetadata? = null,
    val loadedFileName: String = "No DNG loaded",
    val primaryBitmap: Bitmap? = null,
    val splitRightMcBitmap: Bitmap? = null,
    val isRoi1To1Active: Boolean = false,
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

    private val _uiState = MutableStateFlow(DarkroomUiState())
    val uiState: StateFlow<DarkroomUiState> = _uiState.asStateFlow()

    private var renderJob: Job? = null
    private var recipeSaveJob: Job? = null
    private var recipeDirty: Boolean = false
    private var thumbsStale: Boolean = false

    fun onDarkroomVisibilityChanged(visible: Boolean) {
        app.setForegroundDarkroomActive(visible)
        if (!visible) {
            pipeline.cancelCurrentRender()
            renderJob?.cancel()
            flushRecipeToRoom(regenerateThumbnails = true)
        }
    }

    /**
     * Opens a Film Roll negative in Darkroom, restoring its persisted Room v3 NegativeRecipe.
     */
    fun openNegative(entity: NegativeEntity) {
        flushRecipeToRoom(regenerateThumbnails = true)
        renderJob?.cancel()
        pipeline.cancelCurrentRender()
        recipeDirty = false
        thumbsStale = false

        val restoredControls = DarkroomControlsState.fromRecipe(entity.toRecipe())
        _uiState.update {
            it.copy(
                activeNegativeId = entity.id,
                controls = restoredControls,
                primaryBitmap = null,
                splitRightMcBitmap = null,
                isRoi1To1Active = false,
                bathStatus = ProgressiveBathStatus(),
                isLoadingDng = true,
                loadedFileName = File(entity.dngPath).name,
                statusBanner = "Loading negative..."
            )
        }

        viewModelScope.launch {
            val latestRecipe = withContext(Dispatchers.IO) {
                app.vaultRepository.loadRecipe(entity.id)
            }
            if (latestRecipe != null) {
                _uiState.update {
                    it.copy(controls = DarkroomControlsState.fromRecipe(latestRecipe))
                }
            }
            val meta = withContext(Dispatchers.IO) { pipeline.loadDng(entity.dngPath) }
            if (!meta.ok) {
                _uiState.update {
                    it.copy(isLoadingDng = false, statusBanner = "DNG Error: ${meta.error}")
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
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDng = true, statusBanner = "Importing DNG negative...") }
            val localFile = withContext(Dispatchers.IO) { copyUriToLocalDng(uri) }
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
        renderJob?.cancel()
        pipeline.cancelCurrentRender()
        recipeDirty = false
        thumbsStale = false
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNegativeId = negativeId,
                    isLoadingDng = true,
                    primaryBitmap = null,
                    splitRightMcBitmap = null,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = "Calibrating Pass 1 (GainMap + ACEScg)..."
                )
            }
            val meta = withContext(Dispatchers.IO) { pipeline.loadDng(path) }
            if (!meta.ok) {
                _uiState.update {
                    it.copy(isLoadingDng = false, statusBanner = "DNG Error: ${meta.error}")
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
        renderJob?.cancel()
        pipeline.cancelCurrentRender()
        recipeDirty = false
        thumbsStale = false
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNegativeId = null,
                    isLoadingDng = true,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = "Generating synthetic Bayer + GainMap chart..."
                )
            }
            val meta = withContext(Dispatchers.IO) { pipeline.loadSyntheticNegative(1280, 960) }
            if (!meta.ok) {
                _uiState.update { it.copy(isLoadingDng = false, statusBanner = "Init error: ${meta.error}") }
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

    fun selectXRayStage(stage: XRayStage) = updateControls(immediate = true, persistRecipe = false) {
        it.copy(xrayStage = stage)
    }

    fun cycleXRayStage() {
        val stages = XRayStage.entries
        val current = _uiState.value.controls.xrayStage
        val next = stages[(stages.indexOf(current) + 1) % stages.size]
        selectXRayStage(next)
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

    fun cycleCropPreset() {
        val cur = _uiState.value.controls.cropFactor
        val next = when {
            cur < 1.15f -> FocalLengthPreset.MM_28.cropFactor
            cur < 1.40f -> FocalLengthPreset.MM_35.cropFactor
            cur < 1.90f -> FocalLengthPreset.MM_50.cropFactor
            else -> FocalLengthPreset.MM_23.cropFactor
        }
        selectCropFactor(next)
    }

    fun toggleSplitScreen(enabled: Boolean) = updateControls(immediate = true, persistRecipe = false) {
        it.copy(splitScreenEnabled = enabled)
    }

    fun updateSplitPosition(pos: Float) {
        _uiState.update { it.copy(controls = it.controls.copy(splitPosition = pos.coerceIn(0.05f, 0.95f))) }
    }

    fun updateZoomAndPan(zoomScale: Float, panNormX: Float, panNormY: Float) {
        val clampedZoom = zoomScale.coerceIn(1.0f, 4.0f)
        val wasRoi = _uiState.value.isRoi1To1Active
        val shouldUseRoi = clampedZoom >= 2.0f
        _uiState.update {
            it.copy(
                controls = it.controls.copy(
                    zoomScale = clampedZoom,
                    panNormX = panNormX.coerceIn(0f, 1f),
                    panNormY = panNormY.coerceIn(0f, 1f)
                ),
                isRoi1To1Active = shouldUseRoi
            )
        }
        if (_uiState.value.metadata != null && (shouldUseRoi || wasRoi)) {
            scheduleRender(debounceMs = 120L)
        }
    }

    fun resetZoom() {
        updateZoomAndPan(1.0f, 0.5f, 0.5f)
    }

    fun getCurrentRenderRequest(): DarkroomRenderRequest =
        _uiState.value.controls.toRenderRequest(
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
        viewModelScope.launch(Dispatchers.IO) {
            app.vaultRepository.saveRecipe(negId, recipe, regenerateThumbnails = regenerateThumbnails)
        }
    }

    private fun scheduleRender(debounceMs: Long) {
        renderJob?.cancel()
        pipeline.cancelCurrentRender()

        renderJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            if (!isActive) return@launch

            val state = _uiState.value
            val meta = state.metadata ?: return@launch
            val controls = state.controls

            // v3.0: cropFactor is applied natively inside film-core Pass 1.5 overscan (ZERO double-crop).
            // Only switch to ROI_TILE_1TO1 when pinch-zoomed >= 2x!
            val useZoomRoi = controls.zoomScale >= 2.0f && !controls.splitScreenEnabled
            val scale = if (useZoomRoi) RenderScale.ROI_TILE_1TO1 else RenderScale.PROXY_2MP
            val roi = if (useZoomRoi) {
                val cropped = CameraCoordinateMapper.computeCenteredCropRoi(
                    fullWidth = meta.width,
                    fullHeight = meta.height,
                    cropFactor = controls.cropFactor
                )
                DarkroomMath.computeRoiRect(
                    fullWidth = cropped.width.coerceAtLeast(16),
                    fullHeight = cropped.height.coerceAtLeast(16),
                    zoomScale = controls.zoomScale,
                    panNormX = controls.panNormX,
                    panNormY = controls.panNormY
                )
            } else {
                RoiRect()
            }

            _uiState.update {
                it.copy(
                    isRendering = true,
                    bathStatus = if (controls.emulsionMode == EmulsionMode.MONTE_CARLO || controls.splitScreenEnabled) {
                        ProgressiveBathStatus(isActive = true, stageLabel = "Wetting Emulsion")
                    } else {
                        ProgressiveBathStatus()
                    }
                )
            }

            withContext(Dispatchers.IO) {
                if (controls.splitScreenEnabled) {
                    // Left side: fast Hybrid proxy
                    val hybridReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.HYBRID,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.PROXY_2MP
                    )
                    val hybridRes = pipeline.render(hybridReq, GpuPriority.FOREGROUND_DARKROOM)
                    if (!isActive || hybridRes.cancelled) return@withContext
                    if (hybridRes.ok && hybridRes.rgba8 != null) {
                        val leftBmp = AgxPipelineManager.rgba8ToDisplayP3Bitmap(
                            hybridRes.rgba8, hybridRes.width, hybridRes.height, meta.orientation
                        )
                        _uiState.update { it.copy(primaryBitmap = leftBmp) }
                    }

                    // Right side: full-frame progressive Monte Carlo bath
                    val mcReq = controls.toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.PROXY_2MP
                    )
                    runFullFrameRender(mcReq, meta, targetSplitRight = true)
                } else {
                    val req = controls.toRenderRequest(
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = scale,
                        roi = roi
                    )
                    runFullFrameRender(req, meta, targetSplitRight = false)
                }
            }
        }
    }

    /**
     * v3.0 Full-Frame Progressive Physical Development (ZERO spatial 128x128 tile-slicing animation!).
     * Streams full-frame coupled depth + grain kinetics passes directly from Vulkan Pass 3B/3C/4.
     */
    private fun runFullFrameRender(
        request: DarkroomRenderRequest,
        meta: NativeDngMetadata,
        targetSplitRight: Boolean
    ) {
        val orientation = meta.orientation
        val isMc = request.emulsionMode == EmulsionMode.MONTE_CARLO

        val res = if (isMc) {
            val passCb = DevelopmentPassCallback { update ->
                val thermal = readThermalHeadroom()
                _uiState.update { st ->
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
                    st.copy(
                        primaryBitmap = nextPrimary,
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
                            totalUniqueCrystals = update.cumulativeCrystals,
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

        if (res.cancelled) {
            _uiState.update {
                it.copy(isRendering = false, bathStatus = ProgressiveBathStatus())
            }
            return
        }

        if (res.ok && res.rgba8 != null && res.width > 0 && res.height > 0) {
            val bmp = AgxPipelineManager.rgba8ToDisplayP3Bitmap(res.rgba8, res.width, res.height, orientation)
            val thermal = readThermalHeadroom()
            _uiState.update { st ->
                st.copy(
                    primaryBitmap = if (targetSplitRight) st.primaryBitmap else bmp,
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
                        gpuName = res.gpuName,
                        thermalHeadroom = thermal
                    )
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    isRendering = false,
                    bathStatus = ProgressiveBathStatus(),
                    statusBanner = "Render error: ${res.error}"
                )
            }
        }
    }

    fun exportHeicP3(bitDepthMode: HeicBitDepthMode = _uiState.value.controls.heicBitDepthMode) {
        if (_uiState.value.metadata == null || _uiState.value.isExporting) return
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
            val req = _uiState.value.controls.toRenderRequest()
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
        flushRecipeToRoom(regenerateThumbnails = false)
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    statusBanner = if (shareAfter) "Preparing 8b sRGB JPEG to share..." else "Saving 8b sRGB JPEG..."
                )
            }
            val req = _uiState.value.controls.toRenderRequest()
            val crop = _uiState.value.controls.cropFactor
            val outcome = withContext(Dispatchers.IO) {
                if (shareAfter) {
                    JpegSrgbExporter.exportForShare(app, pipeline, req, cropFactor = crop)
                } else {
                    JpegSrgbExporter.exportToGallery(app, pipeline, req, cropFactor = crop)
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

    private fun copyUriToLocalDng(uri: Uri): File? {
        return try {
            val dir = File(app.cacheDir, "picked_dngs").apply { mkdirs() }
            val target = File(dir, "picked_${System.currentTimeMillis()}.dng")
            app.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            target
        } catch (_: Throwable) {
            null
        }
    }

    override fun onCleared() {
        app.setForegroundDarkroomActive(false)
        super.onCleared()
    }
}
