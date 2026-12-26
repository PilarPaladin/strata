package com.agxdarkroom.nativebridge

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Matrix
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.withLock
import kotlin.concurrent.write

class AgxPipelineManager {
    private val renderLock = ReentrantLock()
    private val handleLock = ReentrantReadWriteLock()
    private val foregroundActive = AtomicBoolean(false)

    @Volatile
    private var pipelineHandle: Long = 0L

    @Volatile
    var loadedDngPath: String? = null
        private set

    @Volatile
    var activeMetadata: NativeDngMetadata? = null
        private set

    fun ensureInitialized(): Boolean = renderLock.withLock {
        handleLock.write {
            if (pipelineHandle != 0L) return true
            if (!AgxNativeBridge.isLibraryLoaded) return false
            pipelineHandle = AgxNativeBridge.nativeCreatePipeline()
            if (pipelineHandle != 0L) {
                AgxNativeBridge.nativeSetForegroundActive(pipelineHandle, foregroundActive.get())
            }
            pipelineHandle != 0L
        }
    }

    fun getGpuName(): String = renderLock.withLock {
        if (!ensureInitialized()) return "Vulkan Unavailable"
        handleLock.read {
            if (pipelineHandle == 0L) return "Vulkan Unavailable"
            AgxNativeBridge.nativeGetGpuName(pipelineHandle)
        }
    }

    fun getAutoPairedLensForStock(stock: FilmStock): LensProfile =
        AgxNativeBridge.getAutoPairedLensForStock(stock.id)

    fun setForegroundActive(active: Boolean) {
        foregroundActive.set(active)
        handleLock.read {
            val handle = pipelineHandle
            if (handle != 0L) {
                AgxNativeBridge.nativeSetForegroundActive(handle, active)
            }
        }
    }

    fun isForegroundActive(): Boolean = foregroundActive.get()

    fun cancelCurrentRender() {
        handleLock.read {
            val handle = pipelineHandle
            if (handle != 0L) {
                AgxNativeBridge.nativeCancelCurrentRender(handle)
            }
        }
    }

    /**
     * Releases idle VRAM working images, lazy MC accumulator, glare mips, and cached negative buffers
     * while keeping the Vulkan device/pipelines initialized for instant next use (~250+ MB VRAM reclaimed).
     */
    fun releaseIdleWorkingMemory() = renderLock.withLock {
        handleLock.read {
            val handle = pipelineHandle
            if (handle != 0L) {
                AgxNativeBridge.nativeReleaseIdleWorkingMemory(handle)
            }
        }
        loadedDngPath = null
        activeMetadata = null
    }

    fun loadDng(filePath: String): NativeDngMetadata = renderLock.withLock {
        if (!ensureInitialized()) {
            return NativeDngMetadata(
                ok = false, error = "Vulkan pipeline failed to initialize",
                width = 0, height = 0, orientation = 1, photometric = 0,
                compression = 0, samplesPerPixel = 0, gainMapCount = 0,
                make = "", model = "", exposureTimeSec = 0f, iso = 0, fNumber = 0f, focalLengthMm = 0f
            )
        }
        val meta = handleLock.read {
            if (pipelineHandle == 0L) {
                NativeDngMetadata(
                    ok = false, error = "Pipeline shut down",
                    width = 0, height = 0, orientation = 1, photometric = 0,
                    compression = 0, samplesPerPixel = 0, gainMapCount = 0,
                    make = "", model = "", exposureTimeSec = 0f, iso = 0, fNumber = 0f, focalLengthMm = 0f
                )
            } else {
                AgxNativeBridge.nativeLoadDngFile(pipelineHandle, filePath)
            }
        }
        if (meta.ok) {
            loadedDngPath = filePath
            activeMetadata = meta
        }
        meta
    }

    /**
     * Atomically ensures [filePath] is the active negative on this Vulkan pipeline and runs [block]
     * while holding [renderLock] continuously, preventing concurrent Viewer scrubs or exports from
     * interleaving another `loadDng()` and poisoning caches or exports (P0 #12).
     */
    fun <T> withLoadedNegative(
        filePath: String,
        block: (NativeDngMetadata) -> T
    ): Pair<NativeDngMetadata, T?> = renderLock.withLock {
        val currentMeta = activeMetadata
        val meta = if (loadedDngPath == filePath && currentMeta?.ok == true) {
            currentMeta
        } else {
            loadDng(filePath)
        }
        if (!meta.ok) {
            meta to null
        } else {
            meta to block(meta)
        }
    }

    /**
     * Updates cached [loadedDngPath] after an atomic `.tmp -> final.dng` rename of a validated
     * import without reloading the already-resident Vulkan negative.
     */
    fun updateLoadedDngPathIfMatching(oldPath: String, newPath: String) = renderLock.withLock {
        if (loadedDngPath == oldPath) {
            loadedDngPath = newPath
        }
    }

    fun loadSyntheticNegative(width: Int = 1280, height: Int = 960): NativeDngMetadata = renderLock.withLock {
        if (!ensureInitialized()) {
            return NativeDngMetadata(
                ok = false, error = "Vulkan pipeline failed to initialize",
                width = 0, height = 0, orientation = 1, photometric = 0,
                compression = 0, samplesPerPixel = 0, gainMapCount = 0,
                make = "", model = "", exposureTimeSec = 0f, iso = 0, fNumber = 0f, focalLengthMm = 0f
            )
        }
        val meta = handleLock.read {
            if (pipelineHandle == 0L) {
                NativeDngMetadata(
                    ok = false, error = "Pipeline shut down",
                    width = 0, height = 0, orientation = 1, photometric = 0,
                    compression = 0, samplesPerPixel = 0, gainMapCount = 0,
                    make = "", model = "", exposureTimeSec = 0f, iso = 0, fNumber = 0f, focalLengthMm = 0f
                )
            } else {
                AgxNativeBridge.nativeLoadSyntheticNegative(pipelineHandle, width, height)
            }
        }
        if (meta.ok) {
            loadedDngPath = "synthetic://${width}x${height}"
            activeMetadata = meta
        }
        meta
    }

    fun render(
        request: DarkroomRenderRequest,
        priority: GpuPriority = GpuPriority.FOREGROUND_DARKROOM,
        tileCallback: NativeTileCallback? = null
    ): NativeRenderResult = renderLock.withLock {
        if (!ensureInitialized()) {
            return emptyRenderError("Vulkan pipeline not initialized", request.outputTarget.id)
        }
        handleLock.read {
            val handle = pipelineHandle
            if (handle == 0L) return emptyRenderError("Pipeline shut down", request.outputTarget.id)
            AgxNativeBridge.nativeRender(
                handle = handle,
                stockId = request.stock.id,
                wbMode = request.wbMode.id,
                emulsionMode = request.emulsionMode.id,
                xrayStage = request.xrayStage.id,
                outputTarget = request.outputTarget.id,
                renderScale = request.renderScale.id,
                roiX = request.roi.x,
                roiY = request.roi.y,
                roiW = request.roi.width,
                roiH = request.roi.height,
                exposureEv = request.exposureEv,
                halationStrength = request.halationStrength,
                grainStrength = request.grainStrength,
                tempShiftK = request.tempShiftK,
                tintShift = request.tintShift,
                enlargerC = request.enlargerC,
                enlargerM = request.enlargerM,
                enlargerY = request.enlargerY,
                mcSeed = request.mcSeed,
                lensProfileId = request.lensProfileId,
                opticalStopF = request.opticalStopF,
                cropFactor = request.cropFactor,
                aspectRatioMode = request.aspectRatioMode,
                previewMaxLongEdge = request.previewMaxLongEdge,
                pushPullStops = request.pushPullStops.coerceIn(-2.0f, 3.0f),
                bleachBypass = request.bleachBypass.coerceIn(0.0f, 1.0f),
                blackPoint = request.blackPoint.coerceIn(-0.5f, 1.0f),
                dateStampMode = DateStampMode.fromId(request.dateStampMode).id,
                dateStampFormat = DateStampFormat.fromId(request.dateStampFormat).id,
                dateStampYear = request.dateStampYear.coerceIn(
                    DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
                    DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
                ),
                dateStampMonth = request.dateStampMonth.coerceIn(1, 12),
                dateStampDay = request.dateStampDay.coerceIn(1, 31),
                dateStampRotationDeg = normalizeRotationDeg(request.dateStampRotationDeg),
                gpuPriority = priority.id,
                tileCallback = tileCallback
            )
        }
    }

    /**
     * Renders a fast neutral/unprocessed Display P3 preview bitmap of the active negative
     * using Pass 1 Linear ACEScg -> neutral Reinhard tone-map (XRayStage.PASS1_LINEAR_RAW)
     * with Native (Off) optics, 0 EV, 5500K Assisted WB, and Date Stamp Off.
     * Cache once per negative (and refresh on crop/aspect change) for instant 0 ms Hold-to-Compare.
     */
    fun renderNeutralPreviewBitmap(
        cropFactor: Float = 1.0f,
        aspectRatioMode: Int = AspectRatioPreset.NATIVE_4_3.id,
        exifOrientation: Int? = null,
        priority: GpuPriority = GpuPriority.FOREGROUND_DARKROOM
    ): Bitmap? {
        val neutralReq = DarkroomRenderRequest(
            stock = FilmStock.PORTRA_400,
            wbMode = WbMode.ASSISTED_STOCK_NATIVE,
            emulsionMode = EmulsionMode.HYBRID,
            xrayStage = XRayStage.PASS1_LINEAR_RAW,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.PROXY_2MP,
            exposureEv = 0.0f,
            halationStrength = 0.0f,
            grainStrength = 0.0f,
            tempShiftK = 0.0f,
            tintShift = 0.0f,
            lensProfileId = LensProfile.NATIVE_OFF.id,
            opticalStopF = 2.0f,
            cropFactor = cropFactor.coerceIn(1.0f, 4.0f),
            aspectRatioMode = AspectRatioPreset.fromId(aspectRatioMode).id,
            previewMaxLongEdge = 0,
            pushPullStops = 0.0f,
            bleachBypass = 0.0f,
            blackPoint = 0.0f,
            dateStampMode = DateStampMode.OFF.id
        )
        val res = render(neutralReq, priority = priority)
        if (!res.ok || res.cancelled || res.rgba8 == null || res.width <= 0 || res.height <= 0) {
            return null
        }
        val orient = exifOrientation ?: activeMetadata?.orientation ?: 1
        return rgba8ToDisplayP3Bitmap(res.rgba8, res.width, res.height, orient)
    }

    /**
     * v3.1 Full-frame coupled depth + kinetics progressive bath entry point:
     * Supports FULL_RES Pass 3B execution + VRAM caching while streaming lightweight
     * previewMaxLongEdge (e.g. 1600 px) Display P3 bath frames via passCallback.
     */
    fun renderProgressive(
        request: DarkroomRenderRequest,
        priority: GpuPriority = GpuPriority.FOREGROUND_DARKROOM,
        decodePreviewBitmap: Boolean = true,
        exifOrientation: Int? = null,
        passCallback: DevelopmentPassCallback? = null
    ): NativeRenderResult = renderLock.withLock {
        if (!ensureInitialized()) {
            return emptyRenderError("Vulkan pipeline not initialized", request.outputTarget.id)
        }
        val orient = exifOrientation ?: activeMetadata?.orientation ?: 1
        val nativeCb = passCallback?.let { cb ->
            NativeDevelopmentPassCallback { passIndex, totalPasses, progress01, stageLabel,
                                            activeStratum, activeLayerMask, gpuMs, cumulativeCrystals,
                                            width, height, frameRgba8 ->
                val bmp = if (decodePreviewBitmap && frameRgba8 != null && width > 0 && height > 0) {
                    rgba8ToDisplayP3Bitmap(frameRgba8, width, height, orient)
                } else {
                    null
                }
                cb.onPassCompleted(
                    DevelopmentPassUpdate(
                        passIndex = passIndex,
                        totalPasses = totalPasses,
                        progress01 = progress01,
                        stageLabel = stageLabel,
                        activeStratum = activeStratum,
                        activeLayerMask = activeLayerMask,
                        gpuMs = gpuMs,
                        cumulativeCrystals = cumulativeCrystals,
                        width = width,
                        height = height,
                        frameRgba8 = frameRgba8,
                        previewBitmap = bmp
                    )
                )
            }
        }
        handleLock.read {
            val handle = pipelineHandle
            if (handle == 0L) return emptyRenderError("Pipeline shut down", request.outputTarget.id)
            AgxNativeBridge.nativeRenderProgressive(
                handle = handle,
                stockId = request.stock.id,
                wbMode = request.wbMode.id,
                emulsionMode = request.emulsionMode.id,
                xrayStage = request.xrayStage.id,
                outputTarget = request.outputTarget.id,
                renderScale = request.renderScale.id,
                roiX = request.roi.x,
                roiY = request.roi.y,
                roiW = request.roi.width,
                roiH = request.roi.height,
                exposureEv = request.exposureEv,
                halationStrength = request.halationStrength,
                grainStrength = request.grainStrength,
                tempShiftK = request.tempShiftK,
                tintShift = request.tintShift,
                enlargerC = request.enlargerC,
                enlargerM = request.enlargerM,
                enlargerY = request.enlargerY,
                mcSeed = request.mcSeed,
                lensProfileId = request.lensProfileId,
                opticalStopF = request.opticalStopF,
                cropFactor = request.cropFactor,
                aspectRatioMode = request.aspectRatioMode,
                previewMaxLongEdge = request.previewMaxLongEdge,
                pushPullStops = request.pushPullStops.coerceIn(-2.0f, 3.0f),
                bleachBypass = request.bleachBypass.coerceIn(0.0f, 1.0f),
                blackPoint = request.blackPoint.coerceIn(-0.5f, 1.0f),
                dateStampMode = DateStampMode.fromId(request.dateStampMode).id,
                dateStampFormat = DateStampFormat.fromId(request.dateStampFormat).id,
                dateStampYear = request.dateStampYear.coerceIn(
                    DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
                    DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
                ),
                dateStampMonth = request.dateStampMonth.coerceIn(1, 12),
                dateStampDay = request.dateStampDay.coerceIn(1, 31),
                dateStampRotationDeg = normalizeRotationDeg(request.dateStampRotationDeg),
                gpuPriority = priority.id,
                passCallback = nativeCb
            )
        }
    }

    /**
     * v3.1 EXIF-aware Interactive 3D Grain Microscope sampler:
     * Inverse-rotates display-space (u, v) into sensor-native coordinates using [exifOrientation]
     * (defaulting to activeMetadata?.orientation ?: 1) before sampling Pass 3B crystals, and rotates
     * emitted crystal (xUm, yUm) back into upright display orientation so Top/3D/Photo/Minimap match 1:1.
     */
    fun sampleMicroscopeSlab(
        u: Float,
        v: Float,
        request: DarkroomRenderRequest,
        patchWidthUm: Float = 60.0f,
        patchHeightUm: Float = 60.0f,
        exifOrientation: Int? = null
    ): MicroscopeSlabData = renderLock.withLock {
        val dispU = u.coerceIn(0f, 1f)
        val dispV = v.coerceIn(0f, 1f)
        if (!ensureInitialized()) {
            return MicroscopeSlabData(
                ok = false,
                error = "Vulkan pipeline not initialized",
                totalCrystals = 0,
                exposedCount = 0,
                physicalTotalCrystals = 0L,
                patchWidthUm = patchWidthUm,
                patchHeightUm = patchHeightUm,
                centerU = dispU,
                centerV = dispV,
                meanDensityC = 0f,
                meanDensityM = 0f,
                meanDensityY = 0f,
                gpuMs = 0f,
                crystalsPacked = FloatArray(0)
            )
        }
        val orient = exifOrientation ?: activeMetadata?.orientation ?: 1
        val (sensorU, sensorV) = mapDisplayUvToSensorUv(dispU, dispV, orient)
        val quarterTurn = orient == 6 || orient == 8
        val sensorPatchW = if (quarterTurn) patchHeightUm else patchWidthUm
        val sensorPatchH = if (quarterTurn) patchWidthUm else patchHeightUm

        val rawSlab = handleLock.read {
            val handle = pipelineHandle
            if (handle == 0L) {
                return MicroscopeSlabData(
                    ok = false, error = "Pipeline shut down",
                    totalCrystals = 0, exposedCount = 0, physicalTotalCrystals = 0L,
                    patchWidthUm = patchWidthUm, patchHeightUm = patchHeightUm,
                    centerU = dispU, centerV = dispV,
                    meanDensityC = 0f, meanDensityM = 0f, meanDensityY = 0f,
                    gpuMs = 0f, crystalsPacked = FloatArray(0)
                )
            }
            AgxNativeBridge.nativeSampleMicroscopeSlab(
                handle = handle,
                centerU = sensorU,
                centerV = sensorV,
                patchWidthUm = sensorPatchW,
                patchHeightUm = sensorPatchH,
                stockId = request.stock.id,
                wbMode = request.wbMode.id,
                emulsionMode = request.emulsionMode.id,
                xrayStage = request.xrayStage.id,
                outputTarget = request.outputTarget.id,
                renderScale = request.renderScale.id,
                roiX = request.roi.x,
                roiY = request.roi.y,
                roiW = request.roi.width,
                roiH = request.roi.height,
                exposureEv = request.exposureEv,
                halationStrength = request.halationStrength,
                grainStrength = request.grainStrength,
                tempShiftK = request.tempShiftK,
                tintShift = request.tintShift,
                enlargerC = request.enlargerC,
                enlargerM = request.enlargerM,
                enlargerY = request.enlargerY,
                mcSeed = request.mcSeed,
                lensProfileId = request.lensProfileId,
                opticalStopF = request.opticalStopF,
                cropFactor = request.cropFactor,
                aspectRatioMode = request.aspectRatioMode,
                pushPullStops = request.pushPullStops.coerceIn(-2.0f, 3.0f),
                bleachBypass = request.bleachBypass.coerceIn(0.0f, 1.0f),
                blackPoint = request.blackPoint.coerceIn(-0.5f, 1.0f),
                dateStampMode = DateStampMode.fromId(request.dateStampMode).id,
                dateStampFormat = DateStampFormat.fromId(request.dateStampFormat).id,
                dateStampYear = request.dateStampYear.coerceIn(
                    DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
                    DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
                ),
                dateStampMonth = request.dateStampMonth.coerceIn(1, 12),
                dateStampDay = request.dateStampDay.coerceIn(1, 31),
                dateStampRotationDeg = normalizeRotationDeg(request.dateStampRotationDeg)
            )
        }
        if (!rawSlab.ok) {
            return rawSlab.copy(centerU = dispU, centerV = dispV)
        }
        val orientedCrystals = transformCrystalsSensorToDisplay(
            crystalsPacked = rawSlab.crystalsPacked,
            sensorPatchWidthUm = rawSlab.patchWidthUm,
            sensorPatchHeightUm = rawSlab.patchHeightUm,
            exifOrientation = orient
        )
        rawSlab.copy(
            patchWidthUm = if (quarterTurn) rawSlab.patchHeightUm else rawSlab.patchWidthUm,
            patchHeightUm = if (quarterTurn) rawSlab.patchWidthUm else rawSlab.patchHeightUm,
            centerU = dispU,
            centerV = dispV,
            crystalsPacked = orientedCrystals
        )
    }

    fun bakeViewfinderLut3D(stock: FilmStock, exposureEv: Float = 0f): NativeLut3D = renderLock.withLock {
        if (!ensureInitialized()) {
            return NativeLut3D(size = 33, rgba8 = null, gpuDurationMs = 0f)
        }
        handleLock.read {
            val handle = pipelineHandle
            if (handle == 0L) return NativeLut3D(size = 33, rgba8 = null, gpuDurationMs = 0f)
            AgxNativeBridge.nativeBakeViewfinderLut3D(handle, stock.id, exposureEv)
        }
    }

    fun shutdown() = renderLock.withLock {
        handleLock.write {
            if (pipelineHandle != 0L) {
                AgxNativeBridge.nativeDestroyPipeline(pipelineHandle)
                pipelineHandle = 0L
            }
        }
        loadedDngPath = null
        activeMetadata = null
    }

    private fun emptyRenderError(error: String, target: Int): NativeRenderResult =
        NativeRenderResult(
            ok = false,
            error = error,
            width = 0,
            height = 0,
            target = target,
            rgba8 = null,
            rgb8 = null,
            p010Y = null,
            p010UV = null,
            pass1Ms = 0f,
            pass1_5Ms = 0f,
            pass2Ms = 0f,
            pass3Ms = 0f,
            pass4Ms = 0f,
            totalMs = 0f,
            tilesCompleted = 0,
            totalUniqueCrystals = 0L,
            evaluatedCrystals = 0L,
            pass3CacheHit = false,
            cancelled = false,
            gpuName = ""
        )

    companion object {
        /**
         * Maps EXIF Orientation tag (1..8) into clockwise upright display rotation degrees (0, 90, 180, 270)
         * matching [applyExifOrientation] and C++ `DarkroomParams::dateStampRotationDeg`.
         */
        fun exifOrientationToRotationDeg(exifOrientation: Int): Int = when (exifOrientation) {
            6 -> 90
            3 -> 180
            8 -> 270
            else -> 0
        }

        fun normalizeRotationDeg(rotationDeg: Int): Int = when (((rotationDeg % 360) + 360) % 360) {
            90 -> 90
            180 -> 180
            270 -> 270
            else -> 0
        }

        /**
         * Inverse-maps normalized display-space (uDisp, vDisp) on an EXIF-rotated Bitmap back into
         * unrotated sensor-native (uSensor, vSensor) coordinates matching film-core's uPass2Out / ROI space.
         *
         * Exact inverse of [applyExifOrientation]:
         * - 1 (Normal):         (u, v) -> (u, v)
         * - 2 (Flip H):         (u, v) -> (1 - u, v)
         * - 3 (Rotate 180):     (u, v) -> (1 - u, 1 - v)
         * - 4 (Flip V):         (u, v) -> (u, 1 - v)
         * - 6 (Rotate 90 CW):   (u, v) -> (v, 1 - u)
         * - 8 (Rotate 270 CW):  (u, v) -> (1 - v, u)
         */
        fun mapDisplayUvToSensorUv(
            uDisp: Float,
            vDisp: Float,
            exifOrientation: Int
        ): Pair<Float, Float> {
            val u = uDisp.coerceIn(0f, 1f)
            val v = vDisp.coerceIn(0f, 1f)
            return when (exifOrientation) {
                2 -> (1f - u) to v
                3 -> (1f - u) to (1f - v)
                4 -> u to (1f - v)
                6 -> v to (1f - u)
                8 -> (1f - v) to u
                else -> u to v
            }
        }

        /**
         * Forward-maps unrotated sensor-native (uSensor, vSensor) into EXIF-rotated display coordinates.
         * Exact inverse of [mapDisplayUvToSensorUv].
         */
        fun mapSensorUvToDisplayUv(
            uSensor: Float,
            vSensor: Float,
            exifOrientation: Int
        ): Pair<Float, Float> {
            val u = uSensor.coerceIn(0f, 1f)
            val v = vSensor.coerceIn(0f, 1f)
            return when (exifOrientation) {
                2 -> (1f - u) to v
                3 -> (1f - u) to (1f - v)
                4 -> u to (1f - v)
                6 -> (1f - v) to u
                8 -> v to (1f - u)
                else -> u to v
            }
        }

        /**
         * Transforms packed 8-float microscope crystals (xUm, yUm) from sensor-native orientation
         * into upright display orientation so 3D Microscope Top/Side/3D views align 1:1 with the photo.
         */
        fun transformCrystalsSensorToDisplay(
            crystalsPacked: FloatArray,
            sensorPatchWidthUm: Float,
            sensorPatchHeightUm: Float,
            exifOrientation: Int
        ): FloatArray {
            if (exifOrientation == 1 || crystalsPacked.isEmpty() ||
                sensorPatchWidthUm <= 0f || sensorPatchHeightUm <= 0f
            ) {
                return crystalsPacked
            }
            val stride = MicroscopeSlabData.STRIDE_FLOATS
            val count = crystalsPacked.size / stride
            val quarterTurn = exifOrientation == 6 || exifOrientation == 8
            val dispW = if (quarterTurn) sensorPatchHeightUm else sensorPatchWidthUm
            val dispH = if (quarterTurn) sensorPatchWidthUm else sensorPatchHeightUm
            val out = crystalsPacked.copyOf()
            for (i in 0 until count) {
                val base = i * stride
                val nx = (crystalsPacked[base + MicroscopeSlabData.OFFSET_X_UM] / sensorPatchWidthUm)
                    .coerceIn(0f, 1f)
                val ny = (crystalsPacked[base + MicroscopeSlabData.OFFSET_Y_UM] / sensorPatchHeightUm)
                    .coerceIn(0f, 1f)
                val (dx, dy) = mapSensorUvToDisplayUv(nx, ny, exifOrientation)
                out[base + MicroscopeSlabData.OFFSET_X_UM] = dx * dispW
                out[base + MicroscopeSlabData.OFFSET_Y_UM] = dy * dispH
            }
            return out
        }

        fun rgba8ToDisplayP3Bitmap(
            rgba8: ByteArray,
            width: Int,
            height: Int,
            exifOrientation: Int = 1
        ): Bitmap {
            val expectedBytes = width.toLong() * height.toLong() * 4L
            require(width > 0 && height > 0 && rgba8.size.toLong() >= expectedBytes) {
                "Invalid RGBA8 buffer: ${rgba8.size} bytes for ${width}x${height} (need $expectedBytes)"
            }
            val displayP3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
            val rawBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, displayP3)
            rawBmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgba8, 0, expectedBytes.toInt()))
            return applyExifOrientation(rawBmp, exifOrientation)
        }

        fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                3 -> matrix.postRotate(180f)
                6 -> matrix.postRotate(90f)
                8 -> matrix.postRotate(270f)
                2 -> matrix.postScale(-1f, 1f)
                4 -> matrix.postScale(1f, -1f)
                else -> return bitmap
            }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated != bitmap) {
                bitmap.recycle()
            }
            return rotated
        }
    }
}
