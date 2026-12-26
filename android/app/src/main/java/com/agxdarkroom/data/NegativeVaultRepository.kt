package com.agxdarkroom.data

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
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
import com.agxdarkroom.ui.filmroll.FilmRollThumbCache
import com.agxdarkroom.ui.filmroll.ViewerPreviewCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val purgeMutex = Mutex()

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

    data class ValidatedDngImport(
        val ok: Boolean,
        val file: File? = null,
        val metadata: com.agxdarkroom.nativebridge.NativeDngMetadata? = null,
        val error: String? = null
    )

    /**
     * Copies a SAF-picked file to a temporary `.tmp` path (after free-space preflight), verifies
     * TIFF/DNG magic bytes and full native `pipeline.loadDng()` decoding BEFORE atomically
     * renaming into `filesDir/negatives/`. Deletes `.tmp` in `finally` on any failure so invalid
     * or renamed non-DNG files never create broken DB rows or orphan files (P0 #8).
     */
    fun copyAndValidateImportDng(
        uri: Uri,
        pipeline: AgxPipelineManager
    ): ValidatedDngImport {
        if (!StorageGuard.hasDngImportSpace(context)) {
            return ValidatedDngImport(
                ok = false,
                error = "Not enough free storage (need at least 150 MB) to import DNG"
            )
        }
        val dir = File(context.filesDir, "negatives").apply { mkdirs() }
        val finalTarget = File(dir, "STRATA_IMPORT_${System.currentTimeMillis()}.dng")
        val tmpFile = File(dir, "${finalTarget.name}.tmp.${System.nanoTime()}")
        var committed = false
        return try {
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                java.io.FileOutputStream(tmpFile).use { fos ->
                    input.copyTo(fos)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                true
            } ?: false
            if (!copied || !tmpFile.isFile || tmpFile.length() < 8L) {
                return ValidatedDngImport(ok = false, error = "Could not read selected file")
            }
            if (!hasTiffMagicHeader(tmpFile)) {
                return ValidatedDngImport(
                    ok = false,
                    error = "Selected file is not a valid DNG / TIFF RAW negative"
                )
            }
            val meta = pipeline.loadDng(tmpFile.absolutePath)
            if (!meta.ok) {
                return ValidatedDngImport(
                    ok = false,
                    error = meta.error.ifBlank { "Unsupported or corrupt DNG negative" }
                )
            }
            committed = AtomicFileWriter.renameAtomic(tmpFile, finalTarget)
            if (!committed) {
                return ValidatedDngImport(ok = false, error = "Failed to save imported DNG to vault")
            }
            pipeline.updateLoadedDngPathIfMatching(tmpFile.absolutePath, finalTarget.absolutePath)
            ValidatedDngImport(ok = true, file = finalTarget, metadata = meta)
        } catch (t: Throwable) {
            ValidatedDngImport(
                ok = false,
                error = StrataCrashReporter.formatNonFatalMessage("Failed to import DNG", t)
            )
        } finally {
            if (!committed && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun hasTiffMagicHeader(file: File): Boolean = runCatching {
        val header = ByteArray(4)
        java.io.FileInputStream(file).use { fis ->
            if (fis.read(header) < 4) return@runCatching false
        }
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        val isLittleTiff = b0 == 0x49 && b1 == 0x49 && (b2 == 0x2A || b2 == 0x2B) && b3 == 0x00
        val isBigTiff = b0 == 0x4D && b1 == 0x4D && b2 == 0x00 && (b3 == 0x2A || b3 == 0x2B)
        isLittleTiff || isBigTiff
    }.getOrDefault(false)

    /**
     * Copies SAF-picked DNGs into persistent filesDir/negatives/ (NOT evictable cacheDir!).
     */
    fun copyUriToPersistentDng(uri: Uri): File? {
        if (!StorageGuard.hasDngImportSpace(context)) return null
        val dir = File(context.filesDir, "negatives").apply { mkdirs() }
        val target = File(dir, "STRATA_IMPORT_${System.currentTimeMillis()}.dng")
        val ok = AtomicFileWriter.writeAtomically(target) { fos ->
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.copyTo(fos)
                true
            } ?: false
        }
        return if (ok) target else null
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
                val (load, result) = pipeline.withLoadedNegative(entity.dngPath) { loadedMeta ->
                    val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                        dngPath = entity.dngPath,
                        fallbackCapturedAtMs = entity.capturedAtMs,
                        nativeDateTimeOriginal = loadedMeta.dateTimeOriginal
                    )
                    val req = entity.toRecipe().toRenderRequest(
                        emulsionOverride = EmulsionMode.HYBRID,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = 0,
                        captureDate = captureDate,
                        exifOrientation = loadedMeta.orientation
                    )
                    DisplayP3JpegExporter.exportDisplayP3JpegToGallery(
                        context = context,
                        pipeline = pipeline,
                        request = req,
                        priority = GpuPriority.FOREGROUND_DARKROOM,
                        cropFactor = entity.cropFactor,
                        geometry = DarkroomGeometryEdit.fromEntity(entity)
                    )
                }
                result ?: ExportOutcome(
                    ok = false,
                    error = load.error.ifBlank { "Failed to load DNG negative" }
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
     * Lightweight EXIF read (orientation + capture date) without touching Vulkan, enabling
     * instant zero-Vulkan `FullResMcCache` HIT lookups from Photo Viewer & Repository exports.
     */
    fun readFastExifDateAndOrientation(entity: NegativeEntity): Pair<NegativeMetadataResolver.CalendarDate, Int> {
        val orientation = runCatching {
            ExifInterface(entity.dngPath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val captureDate = NegativeMetadataResolver.readDngCaptureDate(
            dngPath = entity.dngPath,
            fallbackCapturedAtMs = entity.capturedAtMs,
            nativeDateTimeOriginal = ""
        )
        return captureDate to orientation
    }

    /**
     * Viewer Save #2: Studio Develop — Full-resolution Monte Carlo physics · Display P3 JPEG.
     * Checks persistent `FullResMcCache` first; on HIT skips Vulkan completely and streams the
     * cached Display P3 JPEG directly into MediaStore (<50 ms). On MISS runs Full-Res MC,
     * saves atomically to `FullResMcCache`, then publishes to MediaStore.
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
            // Fast zero-Vulkan cache check using DNG EXIF date + orientation
            val (fastDate, fastOrient) = readFastExifDateAndOrientation(entity)
            val fastHash = FullResMcCache.computeRecipeHash(entity, "POS", fastDate, fastOrient)
            val fastHit = FullResMcCache.getFile(context, entity.id, "POS", fastHash)
            if (fastHit != null) {
                return@runCatching DisplayP3JpegExporter.publishCachedJpegToMediaStore(
                    context = context,
                    cachedFile = fastHit,
                    stock = FilmStock.fromId(entity.stockId),
                    emulsionMode = EmulsionMode.MONTE_CARLO
                )
            }

            withForegroundExportPriority {
                val (load, result) = pipeline.withLoadedNegative(entity.dngPath) { loadedMeta ->
                    val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                        dngPath = entity.dngPath,
                        fallbackCapturedAtMs = entity.capturedAtMs,
                        nativeDateTimeOriginal = loadedMeta.dateTimeOriginal
                    )
                    val req = entity.toRecipe().toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = 0,
                        captureDate = captureDate,
                        exifOrientation = loadedMeta.orientation
                    )
                    val geom = DarkroomGeometryEdit.fromEntity(entity)
                    val exactHash = FullResMcCache.computeRecipeHash(req, "POS", geom)
                    val exactHit = FullResMcCache.getFile(context, entity.id, "POS", exactHash)
                    if (exactHit != null) {
                        DisplayP3JpegExporter.publishCachedJpegToMediaStore(
                            context = context,
                            cachedFile = exactHit,
                            stock = req.stock,
                            emulsionMode = EmulsionMode.MONTE_CARLO
                        )
                    } else {
                        DisplayP3JpegExporter.exportDisplayP3JpegToGallery(
                            context = context,
                            pipeline = pipeline,
                            request = req,
                            priority = GpuPriority.FOREGROUND_DARKROOM,
                            cropFactor = entity.cropFactor,
                            onProgress = onProgress,
                            mcCachePhotoId = entity.id,
                            mcCacheViewMode = "POS",
                            mcCacheRecipeHash = exactHash,
                            geometry = geom
                        )
                    }
                }
                result ?: ExportOutcome(
                    ok = false,
                    error = load.error.ifBlank { "Failed to load DNG negative" }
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
     * Viewer "Save -> Studio Develop" (inside Strata): ensures a completed Full-Res Monte Carlo
     * render exists in `FullResMcCache` (checking HIT first, running Full-Res MC on MISS),
     * persists `emulsionMode = MONTE_CARLO` in Room, and seeds the Viewer preview cache.
     */
    suspend fun saveStudioDevelopToStrata(
        entity: NegativeEntity,
        pipeline: AgxPipelineManager,
        onProgress: DevelopmentPassCallback? = null
    ): ExportOutcome {
        if (!File(entity.dngPath).exists()) {
            return ExportOutcome(ok = false, error = "RAW negative file is missing on disk")
        }
        val mcRecipe = entity.toRecipe().copy(emulsionMode = EmulsionMode.MONTE_CARLO.id)
        val mcEntity = entity.copy(emulsionMode = EmulsionMode.MONTE_CARLO.id)
        return runCatching {
            val (fastDate, fastOrient) = readFastExifDateAndOrientation(mcEntity)
            val fastHash = FullResMcCache.computeRecipeHash(mcEntity, "POS", fastDate, fastOrient)
            val fastHit = FullResMcCache.getFile(context, entity.id, "POS", fastHash)
            if (fastHit != null) {
                saveRecipe(entity.id, mcRecipe, regenerateThumbnails = true)
                FullResMcCache.getDisplayBitmap(context, entity.id, "POS", fastHash, maxLongEdge = 1600)?.let { bmp ->
                    ViewerPreviewCache.putMemoryAndDisk(context, mcEntity, com.agxdarkroom.ui.filmroll.ViewerPreviewMode.POS, bmp)
                }
                return@runCatching ExportOutcome(ok = true, displayName = "Cached Studio Develop")
            }

            withForegroundExportPriority {
                val (load, outcome) = pipeline.withLoadedNegative(entity.dngPath) { loadedMeta ->
                    val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                        dngPath = entity.dngPath,
                        fallbackCapturedAtMs = entity.capturedAtMs,
                        nativeDateTimeOriginal = loadedMeta.dateTimeOriginal
                    )
                    val req = mcRecipe.toRenderRequest(
                        emulsionOverride = EmulsionMode.MONTE_CARLO,
                        outputTarget = OutputTarget.DISPLAY_RGBA8,
                        renderScale = RenderScale.FULL_RES,
                        previewMaxLongEdge = 0,
                        captureDate = captureDate,
                        exifOrientation = loadedMeta.orientation
                    )
                    val geom = DarkroomGeometryEdit.fromRecipe(mcRecipe)
                    val exactHash = FullResMcCache.computeRecipeHash(req, "POS", geom)
                    val cachedFile = FullResMcCache.getFile(context, entity.id, "POS", exactHash) ?: run {
                        val renderResult = if (onProgress != null) {
                            pipeline.renderProgressive(
                                request = req,
                                priority = GpuPriority.FOREGROUND_DARKROOM,
                                decodePreviewBitmap = false,
                                passCallback = onProgress
                            )
                        } else {
                            pipeline.render(req, GpuPriority.FOREGROUND_DARKROOM)
                        }
                        if (renderResult.cancelled) {
                            return@withLoadedNegative ExportOutcome(ok = false, error = "Studio Develop cancelled")
                        }
                        val rgba8 = renderResult.rgba8
                        if (!renderResult.ok || rgba8 == null || renderResult.width <= 0 || renderResult.height <= 0) {
                            return@withLoadedNegative ExportOutcome(
                                ok = false,
                                error = renderResult.error.ifBlank { "Studio Develop render failed" }
                            )
                        }
                        FullResMcCache.putFromRgba8(
                            context = context,
                            photoId = entity.id,
                            viewMode = "POS",
                            recipeHash = exactHash,
                            rgba8 = rgba8,
                            width = renderResult.width,
                            height = renderResult.height,
                            exifOrientation = loadedMeta.orientation,
                            meta = loadedMeta,
                            request = req,
                            geometry = geom
                        )
                    }
                    if (cachedFile != null) {
                        FullResMcCache.getDisplayBitmap(context, entity.id, "POS", exactHash, maxLongEdge = 1600)?.let { bmp ->
                            ViewerPreviewCache.putMemoryAndDisk(
                                context,
                                mcEntity,
                                com.agxdarkroom.ui.filmroll.ViewerPreviewMode.POS,
                                bmp
                            )
                        }
                    }
                    ExportOutcome(ok = true, displayName = "Studio Develop")
                }
                val finalOutcome = outcome ?: ExportOutcome(
                    ok = false,
                    error = load.error.ifBlank { "Failed to load DNG negative" }
                )
                if (finalOutcome.ok) {
                    saveRecipe(entity.id, mcRecipe, regenerateThumbnails = true)
                }
                finalOutcome
            }
        }.getOrElse { t ->
            ExportOutcome(ok = false, error = StrataCrashReporter.formatNonFatalMessage("Studio Develop failed", t))
        }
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

    /** Permanently deletes a negative's DNG, thumbnails, preview & MC cache entries, in-flight worker, and DB row. */
    suspend fun permanentlyDeleteNegative(entity: NegativeEntity) {
        // Cancel any in-flight thumbnail worker so it cannot write fresh orphans after delete (P1 #15)
        runCatching { WorkManager.getInstance(context).cancelUniqueWork("agx_thumb_${entity.id}") }
        runCatching { File(entity.dngPath).delete() }
        entity.thumbnailPath?.let { runCatching { File(it).delete() } }
        entity.negativeThumbPath?.let { runCatching { File(it).delete() } }
        entity.positiveThumbPath?.let { runCatching { File(it).delete() } }
        val thumbDir = File(context.filesDir, NegativeThumbnailWorker.THUMBNAILS_DIR)
        if (thumbDir.isDirectory) {
            val negPrefix = "neg_${entity.id}_"
            val posPrefix = "pos_${entity.id}_"
            thumbDir.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.startsWith(negPrefix) || f.name.startsWith(posPrefix))) {
                    runCatching { f.delete() }
                }
            }
        }
        runCatching { FilmRollThumbCache.evictForPhoto(entity.id) }
        runCatching { ViewerPreviewDiskCache.pruneForPhoto(context, entity.id) }
        runCatching { ViewerPreviewCache.evictForPhoto(entity.id) }
        runCatching { FullResMcCache.pruneForPhoto(context, entity.id) }
        dao.deleteById(entity.id)
    }

    suspend fun deleteNegative(entity: NegativeEntity) {
        permanentlyDeleteNegative(entity)
    }

    suspend fun emptyRecycleBin(): Int = purgeMutex.withLock {
        val trashed = dao.getAllTrashedSync()
        for (neg in trashed) {
            permanentlyDeleteNegative(neg)
        }
        trashed.size
    }

    suspend fun purgeExpiredRecycleBin(nowMs: Long = System.currentTimeMillis()): Int {
        val cutoffMs = nowMs - RECYCLE_BIN_RETENTION_MS
        val expired = dao.getExpiredTrashedSync(cutoffMs)
        for (neg in expired) {
            permanentlyDeleteNegative(neg)
        }
        return expired.size
    }

    suspend fun runAutoPurgeNow(): Int = purgeMutex.withLock {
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
        candidates.size
    }

    /**
     * Background startup storage janitor (P1 #15):
     * - Sweeps stale `*.tmp.*` files (>60 s old) across negatives, thumbnails, mc_cache, preview_cache, exports.
     * - Sweeps orphan thumbnail / preview_cache / mc_cache files (>60 s old) whose photo ID is no
     *   longer present in Room (active + Recycle Bin). Never touches original `.dng` files unless `.tmp.`.
     */
    suspend fun runStartupStorageJanitor() {
        val nowMs = System.currentTimeMillis()
        val minAgeMs = 60_000L
        val negDir = File(context.filesDir, "negatives")
        val thumbDir = File(context.filesDir, NegativeThumbnailWorker.THUMBNAILS_DIR)
        val mcDir = File(context.filesDir, FullResMcCache.CACHE_SUBDIR)
        val previewDir = File(context.cacheDir, ViewerPreviewDiskCache.CACHE_SUBDIR)
        val exportsDir = File(context.cacheDir, "exports")

        listOf(negDir, thumbDir, mcDir, previewDir, exportsDir).forEach { dir ->
            AtomicFileWriter.sweepStaleTempFiles(dir, minAgeMs)
        }
        if (exportsDir.isDirectory) {
            exportsDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith("strata_p3_") && (nowMs - f.lastModified() > minAgeMs)) {
                    runCatching { f.delete() }
                }
            }
        }

        val validIds = runCatching {
            (dao.getAllSync().map { it.id } + dao.getAllTrashedSync().map { it.id }).toSet()
        }.getOrNull() ?: return

        fun sweepOrphansByPrefix(dir: File, prefixes: List<String>) {
            if (!dir.isDirectory) return
            dir.listFiles()?.forEach { file ->
                if (!file.isFile || file.name.contains(".tmp.")) return@forEach
                if (nowMs - file.lastModified() <= minAgeMs) return@forEach
                val matchedPrefix = prefixes.firstOrNull { file.name.startsWith(it) } ?: return@forEach
                val rest = file.name.removePrefix(matchedPrefix)
                val idToken = rest.substringBefore('_').toLongOrNull() ?: return@forEach
                if (idToken !in validIds) {
                    runCatching { file.delete() }
                }
            }
        }

        sweepOrphansByPrefix(thumbDir, listOf("neg_", "pos_"))
        sweepOrphansByPrefix(previewDir, listOf("p_"))
        sweepOrphansByPrefix(mcDir, listOf("mc_"))
    }

    companion object {
        private const val AUTO_PURGE_WORK_NAME = "agx_vault_auto_purge"
        const val RECYCLE_BIN_RETENTION_DAYS = 30
        private const val RECYCLE_BIN_RETENTION_MS = RECYCLE_BIN_RETENTION_DAYS * 24L * 60L * 60L * 1000L
    }
}
