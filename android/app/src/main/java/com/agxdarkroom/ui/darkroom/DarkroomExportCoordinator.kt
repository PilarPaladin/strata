package com.agxdarkroom.ui.darkroom

import android.content.Intent
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.data.FullResMcCache
import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.export.DisplayP3JpegExporter
import com.agxdarkroom.export.ExportOutcome
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.export.HeicP3Exporter
import com.agxdarkroom.export.JpegSrgbExporter
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.XRayStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

internal data class DarkroomExportResult(
    val outcome: ExportOutcome,
    val isMonteCarlo: Boolean,
    val shareIntent: Intent? = null,
    val cacheHit: Boolean = false
)

internal class DarkroomExportCoordinator(
    private val app: AgxDarkroomApp,
    private val pipeline: AgxPipelineManager
) {
    suspend fun exportHeicP3(
        controls: DarkroomControlsState,
        bitDepthMode: HeicBitDepthMode,
        captureDate: NegativeMetadataResolver.CalendarDate?,
        exifOrientation: Int,
        onBathProgress: (ProgressiveBathStatus) -> Unit
    ): DarkroomExportResult {
        // Exports ALWAYS output positive print (XRayStage.FINAL), hitting Pass3CacheKey in ~8-16 ms when MC was rendered!
        // DarkroomRenderRequest carries stock, lens profile/stop, push/pull, and resolved date stamp for EXIF tagging.
        val req = controls.toRenderRequest(
            xrayOverride = XRayStage.FINAL,
            renderScale = RenderScale.FULL_RES,
            previewMaxLongEdge = 0,
            captureDate = captureDate,
            exifOrientation = exifOrientation
        )
        val crop = controls.cropFactor
        val isMc = req.emulsionMode == EmulsionMode.MONTE_CARLO
        val progressCb = buildProgressCallback(isMc, onBathProgress)
        val outcome = withContext(Dispatchers.IO) {
            app.acquireForegroundExportPriority()
            try {
                HeicP3Exporter.exportFullResHeicP3(
                    context = app,
                    pipeline = pipeline,
                    request = req,
                    priority = GpuPriority.FOREGROUND_DARKROOM,
                    bitDepthMode = bitDepthMode,
                    cropFactor = crop,
                    onProgress = progressCb
                )
            } finally {
                app.releaseForegroundExportPriority()
            }
        }
        return DarkroomExportResult(outcome = outcome, isMonteCarlo = isMc)
    }

    suspend fun exportJpegSrgb(
        controls: DarkroomControlsState,
        shareAfter: Boolean,
        captureDate: NegativeMetadataResolver.CalendarDate?,
        exifOrientation: Int,
        onBathProgress: (ProgressiveBathStatus) -> Unit
    ): DarkroomExportResult {
        val req = controls.toRenderRequest(
            xrayOverride = XRayStage.FINAL,
            renderScale = RenderScale.FULL_RES,
            previewMaxLongEdge = 0,
            captureDate = captureDate,
            exifOrientation = exifOrientation
        )
        val crop = controls.cropFactor
        val isMc = req.emulsionMode == EmulsionMode.MONTE_CARLO
        val progressCb = buildProgressCallback(isMc, onBathProgress)
        val outcome = withContext(Dispatchers.IO) {
            app.acquireForegroundExportPriority()
            try {
                if (shareAfter) {
                    JpegSrgbExporter.exportForShare(app, pipeline, req, cropFactor = crop, onProgress = progressCb)
                } else {
                    JpegSrgbExporter.exportToGallery(app, pipeline, req, cropFactor = crop, onProgress = progressCb)
                }
            } finally {
                app.releaseForegroundExportPriority()
            }
        }
        val shareIntent = if (shareAfter && outcome.ok && outcome.uri != null) {
            JpegSrgbExporter.buildShareIntent(outcome.uri, req.stock.displayName)
        } else {
            null
        }
        return DarkroomExportResult(outcome = outcome, isMonteCarlo = isMc, shareIntent = shareIntent)
    }

    suspend fun exportDisplayP3Jpeg(
        controls: DarkroomControlsState,
        emulsionOverride: EmulsionMode,
        captureDate: NegativeMetadataResolver.CalendarDate?,
        exifOrientation: Int,
        onBathProgress: (ProgressiveBathStatus) -> Unit,
        photoId: Long? = null,
        pendingMcPersistJob: Job? = null
    ): DarkroomExportResult {
        val req = controls.toRenderRequest(
            emulsionOverride = emulsionOverride,
            xrayOverride = XRayStage.FINAL,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.FULL_RES,
            previewMaxLongEdge = 0,
            captureDate = captureDate,
            exifOrientation = exifOrientation
        )
        val crop = controls.cropFactor
        val isMc = emulsionOverride == EmulsionMode.MONTE_CARLO
        val geometry = controls.toGeometryEdit()
        val mcHash = if (isMc && photoId != null && photoId > 0L) {
            FullResMcCache.computeRecipeHash(req, "POS", geometry)
        } else {
            null
        }

        if (isMc && photoId != null && photoId > 0L && mcHash != null) {
            if (pendingMcPersistJob?.isActive == true) {
                runCatching { pendingMcPersistJob.join() }
            }
            val hitFile = withContext(Dispatchers.IO) {
                FullResMcCache.getFile(app, photoId, "POS", mcHash)
            }
            if (hitFile != null) {
                val outcome = withContext(Dispatchers.IO) {
                    DisplayP3JpegExporter.publishCachedJpegToMediaStore(
                        context = app,
                        cachedFile = hitFile,
                        stock = req.stock,
                        emulsionMode = EmulsionMode.MONTE_CARLO
                    )
                }
                return DarkroomExportResult(outcome = outcome, isMonteCarlo = true, cacheHit = true)
            }
        }

        val progressCb = buildProgressCallback(isMc, onBathProgress)
        val outcome = withContext(Dispatchers.IO) {
            app.acquireForegroundExportPriority()
            try {
                DisplayP3JpegExporter.exportDisplayP3JpegToGallery(
                    context = app,
                    pipeline = pipeline,
                    request = req,
                    priority = GpuPriority.FOREGROUND_DARKROOM,
                    cropFactor = crop,
                    onProgress = progressCb,
                    mcCachePhotoId = if (isMc) photoId else null,
                    mcCacheViewMode = "POS",
                    mcCacheRecipeHash = mcHash,
                    geometry = geometry
                )
            } finally {
                app.releaseForegroundExportPriority()
            }
        }
        return DarkroomExportResult(outcome = outcome, isMonteCarlo = isMc, cacheHit = false)
    }

    suspend fun exportOriginalDng(
        dngPath: String,
        capturedAtMs: Long
    ): ExportOutcome = withContext(Dispatchers.IO) {
        DisplayP3JpegExporter.exportOriginalDngToGalleryOrDownloads(
            context = app,
            dngPath = dngPath,
            capturedAtMs = capturedAtMs
        )
    }

    private fun buildProgressCallback(
        isMc: Boolean,
        onBathProgress: (ProgressiveBathStatus) -> Unit
    ): DevelopmentPassCallback? {
        if (!isMc) return null
        return DevelopmentPassCallback { update ->
            onBathProgress(
                ProgressiveBathStatus(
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
}
