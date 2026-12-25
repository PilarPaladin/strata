package com.agxdarkroom.data

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.camera.RawCaptureResult
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.export.DisplayP3JpegExporter
import com.agxdarkroom.export.ExportOutcome
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.export.HeicP3Exporter
import com.agxdarkroom.export.JpegSrgbExporter
import com.agxdarkroom.ui.filmroll.ViewerPreviewCache
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.util.concurrent.TimeUnit

class NegativeVaultRepository(
    private val context: Context,
    private val dao: NegativeDao,
    val preferences: VaultPreferences
) {
    fun observeNegatives(): Flow<List<NegativeEntity>> = dao.observeAll()

    fun observeLatestNegative(): Flow<NegativeEntity?> = dao.observeLatest()

    fun observeNegativeCount(): Flow<Int> = dao.observeCount()

    fun observeTrashedNegatives(): Flow<List<NegativeEntity>> = dao.observeTrashed()

    fun observeTrashedCount(): Flow<Int> = dao.observeTrashedCount()

    suspend fun recordCapturedNegative(
        capture: RawCaptureResult,
        stock: FilmStock,
        cropFactor: Float = 1.0f,
        lensProfileId: Int = 0,
        opticalStopF: Float = 2.0f,
        aspectRatioMode: Int = AspectRatioPreset.NATIVE_4_3.id,
        dateStampMode: Int = preferences.dateStampMode.id,
        dateStampFormat: Int = preferences.dateStampFormat.id,
        dateStampCustomYear: Int = preferences.dateStampCustomYear
    ): Long {
        val resolvedLens = LensProfile.fromId(lensProfileId)
        val entity = NegativeEntity(
            dngPath = capture.dngFile.absolutePath,
            capturedAtMs = System.currentTimeMillis(),
            stockId = stock.id,
            width = capture.width,
            height = capture.height,
            exposureTimeSec = capture.exposureTimeSec,
            iso = capture.iso,
            fNumber = capture.fNumber,
            focalLengthMm = capture.focalLengthMm,
            cropFactor = cropFactor.coerceIn(1.0f, 4.0f),
            fileSizeBytes = capture.dngFile.length(),
            isPinned = false,
            autoDevelopStatus = NegativeEntity.STATUS_VIRTUAL_ROLL,
            lensProfileId = resolvedLens.id,
            opticalStopF = resolvedLens.clampStop(opticalStopF),
            aspectRatioMode = AspectRatioPreset.fromId(aspectRatioMode).id,
            baseEquivMm = capture.baseEquiv35mm.coerceAtLeast(0f),
            dateStampMode = DateStampMode.fromId(dateStampMode).id,
            dateStampFormat = DateStampFormat.fromId(dateStampFormat).id,
            dateStampCustomYear = dateStampCustomYear.coerceIn(
                DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
                DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
            )
        )
        val id = dao.insert(entity)
        enqueueThumbnailGeneration(id)
        return id
    }

    /**
     * Copies SAF-picked DNGs into persistent filesDir/negatives/ (NOT evictable cacheDir!).
     */
    fun copyUriToPersistentDng(uri: Uri): File? {
        return try {
            val dir = File(context.filesDir, "negatives").apply { mkdirs() }
            val target = File(dir, "STRATA_IMPORT_${System.currentTimeMillis()}.dng")
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            target
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun importExternalDng(
        dngFile: File,
        stock: FilmStock,
        width: Int = 0,
        height: Int = 0
    ): Long {
        val entity = NegativeEntity(
            dngPath = dngFile.absolutePath,
            capturedAtMs = System.currentTimeMillis(),
            stockId = stock.id,
            width = width,
            height = height,
            fileSizeBytes = dngFile.length(),
            isPinned = true,
            autoDevelopStatus = NegativeEntity.STATUS_VIRTUAL_ROLL
        )
        val id = dao.insert(entity)
        enqueueThumbnailGeneration(id)
        return id
    }

    fun enqueueThumbnailGeneration(negativeId: Long) {
        val request = OneTimeWorkRequestBuilder<NegativeThumbnailWorker>()
            .setInputData(workDataOf(NegativeThumbnailWorker.KEY_NEGATIVE_ID to negativeId))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "agx_thumb_$negativeId",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    suspend fun saveRecipe(
        negativeId: Long,
        recipe: NegativeRecipe,
        regenerateThumbnails: Boolean = true
    ) {
        val c = recipe.clamped()
        dao.updateRecipe(
            id = negativeId,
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
            dateStampCustomYear = c.dateStampCustomYear
        )
        if (regenerateThumbnails) {
            enqueueThumbnailGeneration(negativeId)
        }
    }

    suspend fun loadRecipe(negativeId: Long): NegativeRecipe? =
        dao.getById(negativeId)?.toRecipe()

    private inline fun <T> withForegroundExportPriority(block: () -> T): T {
        val app = context.applicationContext as? AgxDarkroomApp
        app?.acquireForegroundExportPriority()
        return try {
            block()
        } finally {
            app?.releaseForegroundExportPriority()
        }
    }

    /**
     * Direct Gallery Save #1 from Film Roll: Quick Save Hybrid 8-bit Display P3 HEIC (~150 ms).
     */
    suspend fun quickSaveHybridToGallery(
        entity: NegativeEntity,
        pipeline: AgxPipelineManager,
        bitDepthMode: HeicBitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3
    ): ExportOutcome {
        if (!File(entity.dngPath).exists()) {
            return ExportOutcome(ok = false, error = "RAW negative file is missing on disk")
        }
        val outcome = runCatching {
            withForegroundExportPriority {
                val load = pipeline.loadDng(entity.dngPath)
                if (!load.ok) {
                    return@withForegroundExportPriority ExportOutcome(
                        ok = false,
                        error = load.error.ifBlank { "Failed to load DNG negative" }
                    )
                }
                val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = entity.dngPath,
                    fallbackCapturedAtMs = entity.capturedAtMs,
                    nativeDateTimeOriginal = load.dateTimeOriginal
                )
                val req = entity.toRecipe().toRenderRequest(
                    emulsionOverride = EmulsionMode.HYBRID,
                    outputTarget = OutputTarget.EXPORT_P010_P3,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0,
                    captureDate = captureDate,
                    exifOrientation = load.orientation
                )
                HeicP3Exporter.exportFullResHeicP3(
                    context = context,
                    pipeline = pipeline,
                    request = req,
                    priority = GpuPriority.FOREGROUND_DARKROOM,
                    bitDepthMode = bitDepthMode,
                    cropFactor = entity.cropFactor
                )
            }
        }.getOrElse { t ->
            ExportOutcome(ok = false, error = StrataCrashReporter.formatNonFatalMessage("Quick Save failed", t))
        }
        if (outcome.ok && outcome.uri != null) {
            dao.updateExportedHeic(entity.id, outcome.uri.toString(), NegativeEntity.STATUS_DEVELOPED)
        }
        return outcome
    }

    /**
     * Direct Gallery Save #2 from Film Roll: Full Physics Monte Carlo 8-bit Display P3 HEIC
     * with live adaptive TDR-safe progress callback.
     */
    suspend fun developMonteCarloToGallery(
        entity: NegativeEntity,
        pipeline: AgxPipelineManager,
        bitDepthMode: HeicBitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3,
        onProgress: DevelopmentPassCallback? = null
    ): ExportOutcome {
        if (!File(entity.dngPath).exists()) {
            return ExportOutcome(ok = false, error = "RAW negative file is missing on disk")
        }
        val outcome = runCatching {
            withForegroundExportPriority {
                val load = pipeline.loadDng(entity.dngPath)
                if (!load.ok) {
                    return@withForegroundExportPriority ExportOutcome(
                        ok = false,
                        error = load.error.ifBlank { "Failed to load DNG negative" }
                    )
                }
                val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = entity.dngPath,
                    fallbackCapturedAtMs = entity.capturedAtMs,
                    nativeDateTimeOriginal = load.dateTimeOriginal
                )
                val req = entity.toRecipe().toRenderRequest(
                    emulsionOverride = EmulsionMode.MONTE_CARLO,
                    outputTarget = OutputTarget.EXPORT_P010_P3,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0,
                    captureDate = captureDate,
                    exifOrientation = load.orientation
                )
                HeicP3Exporter.exportFullResHeicP3(
                    context = context,
                    pipeline = pipeline,
                    request = req,
                    priority = GpuPriority.FOREGROUND_DARKROOM,
                    bitDepthMode = bitDepthMode,
                    cropFactor = entity.cropFactor,
                    onProgress = onProgress
                )
            }
        }.getOrElse { t ->
            ExportOutcome(ok = false, error = StrataCrashReporter.formatNonFatalMessage("Monte Carlo export failed", t))
        }
        if (outcome.ok && outcome.uri != null) {
            dao.updateExportedHeic(entity.id, outcome.uri.toString(), NegativeEntity.STATUS_DEVELOPED)
        }
        return outcome
    }

    /**
     * Direct Gallery Save #3 from Film Roll: Share 8-bit sRGB JPEG (libjpeg-turbo + sRGB ICC + EXIF).
     */
    suspend fun exportShareJpegFromRoll(
        entity: NegativeEntity,
        pipeline: AgxPipelineManager,
        quality: Int = 94,
        emulsionOverride: EmulsionMode? = EmulsionMode.HYBRID,
        onProgress: DevelopmentPassCallback? = null
    ): ExportOutcome {
        if (!File(entity.dngPath).exists()) {
            return ExportOutcome(ok = false, error = "RAW negative file is missing on disk")
        }
        return runCatching {
            withForegroundExportPriority {
                val load = pipeline.loadDng(entity.dngPath)
                if (!load.ok) {
                    return@withForegroundExportPriority ExportOutcome(
                        ok = false,
                        error = load.error.ifBlank { "Failed to load DNG negative" }
                    )
                }
                val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = entity.dngPath,
                    fallbackCapturedAtMs = entity.capturedAtMs,
                    nativeDateTimeOriginal = load.dateTimeOriginal
                )
                val req = entity.toRecipe().toRenderRequest(
                    emulsionOverride = emulsionOverride,
                    outputTarget = OutputTarget.EXPORT_SRGB_RGB8,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0,
                    captureDate = captureDate,
                    exifOrientation = load.orientation
                )
                JpegSrgbExporter.exportForShare(
                    context = context,
                    pipeline = pipeline,
                    request = req,
                    quality = quality,
                    cropFactor = entity.cropFactor,
                    onProgress = onProgress
                )
            }
        }.getOrElse { t ->
            ExportOutcome(ok = false, error = StrataCrashReporter.formatNonFatalMessage("JPEG export failed", t))
        }
    }

    /**
     * Viewer Save #1: Quick Develop — Fast hybrid grain · full-res Display P3 JPEG.
     */
    suspend fun quickDevelopDisplayP3JpegToGallery(
        entity: NegativeEntity,
        pipeline: AgxPipelineManager
    ): ExportOutcome {
        if (!File(entity.dngPath).exists()) {
            return ExportOutcome(ok = false, error = "RAW negative file is missing on disk")
        }
        val outcome = runCatching {
            withForegroundExportPriority {
                val load = pipeline.loadDng(entity.dngPath)
                if (!load.ok) {
                    return@withForegroundExportPriority ExportOutcome(
                        ok = false,
                        error = load.error.ifBlank { "Failed to load DNG negative" }
                    )
                }
                val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = entity.dngPath,
                    fallbackCapturedAtMs = entity.capturedAtMs,
                    nativeDateTimeOriginal = load.dateTimeOriginal
                )
                val req = entity.toRecipe().toRenderRequest(
                    emulsionOverride = EmulsionMode.HYBRID,
                    outputTarget = OutputTarget.DISPLAY_RGBA8,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0,
                    captureDate = captureDate,
                    exifOrientation = load.orientation
                )
                DisplayP3JpegExporter.exportDisplayP3JpegToGallery(
                    context = context,
                    pipeline = pipeline,
                    request = req,
                    priority = GpuPriority.FOREGROUND_DARKROOM,
                    cropFactor = entity.cropFactor
                )
            }
        }.getOrElse { t ->
            ExportOutcome(ok = false, error = StrataCrashReporter.formatNonFatalMessage("Quick Develop failed", t))
        }
        if (outcome.ok && outcome.uri != null) {
            dao.updateExportedHeic(entity.id, outcome.uri.toString(), NegativeEntity.STATUS_DEVELOPED)
        }
        return outcome
    }

    /**
     * Viewer Save #2: Studio Develop — Full-resolution Monte Carlo physics · Display P3 JPEG.
     */
    suspend fun studioDevelopDisplayP3JpegToGallery(
        entity: NegativeEntity,
        pipeline: AgxPipelineManager,
        onProgress: DevelopmentPassCallback? = null
    ): ExportOutcome {
        if (!File(entity.dngPath).exists()) {
            return ExportOutcome(ok = false, error = "RAW negative file is missing on disk")
        }
        val outcome = runCatching {
            withForegroundExportPriority {
                val load = pipeline.loadDng(entity.dngPath)
                if (!load.ok) {
                    return@withForegroundExportPriority ExportOutcome(
                        ok = false,
                        error = load.error.ifBlank { "Failed to load DNG negative" }
                    )
                }
                val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                    dngPath = entity.dngPath,
                    fallbackCapturedAtMs = entity.capturedAtMs,
                    nativeDateTimeOriginal = load.dateTimeOriginal
                )
                val req = entity.toRecipe().toRenderRequest(
                    emulsionOverride = EmulsionMode.MONTE_CARLO,
                    outputTarget = OutputTarget.DISPLAY_RGBA8,
                    renderScale = RenderScale.FULL_RES,
                    previewMaxLongEdge = 0,
                    captureDate = captureDate,
                    exifOrientation = load.orientation
                )
                DisplayP3JpegExporter.exportDisplayP3JpegToGallery(
                    context = context,
                    pipeline = pipeline,
                    request = req,
                    priority = GpuPriority.FOREGROUND_DARKROOM,
                    cropFactor = entity.cropFactor,
                    onProgress = onProgress
                )
            }
        }.getOrElse { t ->
            ExportOutcome(ok = false, error = StrataCrashReporter.formatNonFatalMessage("Studio Develop failed", t))
        }
        if (outcome.ok && outcome.uri != null) {
            dao.updateExportedHeic(entity.id, outcome.uri.toString(), NegativeEntity.STATUS_DEVELOPED)
        }
        return outcome
    }

    /**
     * Viewer Save #3: Original DNG — Unprocessed 16-bit RAW negative copy to Gallery/Downloads.
     */
    suspend fun exportOriginalDngToGallery(entity: NegativeEntity): ExportOutcome {
        return runCatching {
            DisplayP3JpegExporter.exportOriginalDngToGalleryOrDownloads(
                context = context,
                dngPath = entity.dngPath,
                capturedAtMs = entity.capturedAtMs
            )
        }.getOrElse { t ->
            ExportOutcome(ok = false, error = StrataCrashReporter.formatNonFatalMessage("Original DNG export failed", t))
        }
    }

    fun schedulePeriodicAutoPurge() {
        val request = PeriodicWorkRequestBuilder<AutoPurgeWorker>(12, TimeUnit.HOURS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            AUTO_PURGE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    suspend fun toggleFavorite(id: Long, currentlyFavorite: Boolean) {
        dao.setPinned(id, !currentlyFavorite)
    }

    suspend fun togglePin(id: Long, currentlyPinned: Boolean) {
        toggleFavorite(id, currentlyPinned)
    }

    /** Soft-deletes a negative into Recycle Bin (recoverable for 30 days). */
    suspend fun moveToRecycleBin(entity: NegativeEntity) {
        dao.setDeletedAt(entity.id, System.currentTimeMillis())
    }

    /** Restores a soft-deleted negative from Recycle Bin back to Film Roll. */
    suspend fun restoreFromRecycleBin(entity: NegativeEntity) {
        dao.setDeletedAt(entity.id, null)
    }

    /** Permanently deletes a negative's DNG, thumbnails, preview cache entries, and DB row. */
    suspend fun permanentlyDeleteNegative(entity: NegativeEntity) {
        runCatching { File(entity.dngPath).delete() }
        entity.thumbnailPath?.let { runCatching { File(it).delete() } }
        entity.negativeThumbPath?.let { runCatching { File(it).delete() } }
        entity.positiveThumbPath?.let { runCatching { File(it).delete() } }
        runCatching { ViewerPreviewDiskCache.pruneForPhoto(context, entity.id) }
        runCatching { ViewerPreviewCache.evictForPhoto(entity.id) }
        dao.deleteById(entity.id)
    }

    suspend fun deleteNegative(entity: NegativeEntity) {
        permanentlyDeleteNegative(entity)
    }

    suspend fun emptyRecycleBin(): Int {
        val trashed = dao.getAllTrashedSync()
        for (neg in trashed) {
            permanentlyDeleteNegative(neg)
        }
        return trashed.size
    }

    suspend fun purgeExpiredRecycleBin(nowMs: Long = System.currentTimeMillis()): Int {
        val cutoffMs = nowMs - RECYCLE_BIN_RETENTION_MS
        val expired = dao.getExpiredTrashedSync(cutoffMs)
        for (neg in expired) {
            permanentlyDeleteNegative(neg)
        }
        return expired.size
    }

    suspend fun runAutoPurgeNow(): Int {
        val nowMs = System.currentTimeMillis()
        purgeExpiredRecycleBin(nowMs)
        val all = dao.getAllSync()
        val candidates = AutoPurgePolicy.selectPurgeCandidates(
            negatives = all,
            nowMs = nowMs,
            settings = preferences.purgePolicy
        )
        for (neg in candidates) {
            permanentlyDeleteNegative(neg)
        }
        return candidates.size
    }

    companion object {
        private const val AUTO_PURGE_WORK_NAME = "agx_vault_auto_purge"
        const val RECYCLE_BIN_RETENTION_DAYS = 30
        private const val RECYCLE_BIN_RETENTION_MS = RECYCLE_BIN_RETENTION_DAYS * 24L * 60L * 60L * 1000L
    }
}
