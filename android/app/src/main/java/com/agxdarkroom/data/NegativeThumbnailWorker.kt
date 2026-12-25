package com.agxdarkroom.data

import android.content.Context
import android.graphics.Bitmap
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.agxdarkroom.AgxDarkroomApp
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.XRayStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * v3.1 Virtual Film Roll Thumbnail Worker:
 * - NEVER auto-exports to MediaStore Gallery on capture.
 * - Generates BOTH private thumbnails atomically (.tmp -> rename) with versioned filenames
 *   (`neg_<id>_<ts>.jpg` & `pos_<id>_<ts>.jpg`) in `context.filesDir/thumbnails/` so Compose
 *   cache keys always invalidate cleanly after Darkroom recipe edits.
 * - Strictly yields the Vulkan GPU whenever foreground Darkroom or Film Roll export is active
 *   and reclaims ~250+ MB background Vulkan VRAM in `finally`.
 */
class NegativeThumbnailWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as? AgxDarkroomApp ?: return@withContext Result.failure()
        val bgPipeline = app.backgroundPipelineManager
        val dao = app.database.negativeDao()

        if (isForegroundBusy(app)) {
            return@withContext Result.retry()
        }

        val negativeId = inputData.getLong(KEY_NEGATIVE_ID, -1L)
        if (negativeId <= 0L) return@withContext Result.failure()

        val entity = dao.getById(negativeId) ?: return@withContext Result.success()
        val dngFile = File(entity.dngPath)
        if (!dngFile.exists() || !dngFile.isFile) {
            // Gracefully handle externally deleted/missing DNGs without crashing
            dao.updateDevelopResult(negativeId, NegativeEntity.STATUS_FAILED, entity.exportedHeicUri, null)
            return@withContext Result.failure()
        }

        try {
            val loadMeta = bgPipeline.loadDng(dngFile.absolutePath)
            if (!loadMeta.ok) {
                dao.updateDevelopResult(negativeId, NegativeEntity.STATUS_FAILED, entity.exportedHeicUri, null)
                return@withContext Result.failure()
            }

            // Backfill missing EXIF/dimensions on imported external DNGs or legacy entries
            if (entity.width <= 0 || entity.height <= 0 || entity.focalLengthMm <= 0f ||
                entity.iso <= 0 || entity.exposureTimeSec <= 0f || entity.fNumber <= 0f
            ) {
                dao.backfillCaptureExifIfMissing(
                    id = negativeId,
                    width = loadMeta.width,
                    height = loadMeta.height,
                    exposureTimeSec = loadMeta.exposureTimeSec,
                    iso = loadMeta.iso,
                    fNumber = loadMeta.fNumber,
                    focalLengthMm = loadMeta.focalLengthMm
                )
            }

            // Re-check foreground yield immediately after CPU/VRAM DNG load
            if (isForegroundBusy(app)) {
                return@withContext Result.retry()
            }

            val recipe = entity.toRecipe()
            val captureDate = NegativeMetadataResolver.readDngCaptureDate(
                dngPath = dngFile.absolutePath,
                fallbackCapturedAtMs = entity.capturedAtMs,
                nativeDateTimeOriginal = loadMeta.dateTimeOriginal
            )
            val thumbDir = File(applicationContext.filesDir, THUMBNAILS_DIR).apply { mkdirs() }
            val versionStamp = System.currentTimeMillis()
            val oldNegPath = entity.negativeThumbPath
            val oldPosPath = entity.positiveThumbPath
            val oldLegacyPath = entity.thumbnailPath

            // 1. True Physical Negative Thumbnail (XRayStage.PASS3_EMULSION_DENSITY)
            val negReq = recipe.toRenderRequest(
                emulsionOverride = EmulsionMode.HYBRID,
                xrayStage = XRayStage.PASS3_EMULSION_DENSITY,
                outputTarget = OutputTarget.DISPLAY_RGBA8,
                renderScale = RenderScale.PROXY_2MP,
                captureDate = captureDate,
                exifOrientation = loadMeta.orientation
            )
            val negResult = bgPipeline.render(negReq, priority = GpuPriority.BACKGROUND_AUTODEVELOP)
            if (negResult.cancelled || isForegroundBusy(app)) {
                return@withContext Result.retry()
            }

            var negativeThumbPath: String? = null
            if (negResult.ok && negResult.rgba8 != null && negResult.width > 0 && negResult.height > 0) {
                val negFile = File(thumbDir, "neg_${negativeId}_${versionStamp}.jpg")
                if (writeScaledThumbnailJpegAtomic(
                        rgba8 = negResult.rgba8,
                        width = negResult.width,
                        height = negResult.height,
                        exifOrientation = loadMeta.orientation,
                        outFile = negFile
                    )
                ) {
                    negativeThumbPath = negFile.absolutePath
                }
            }

            if (isForegroundBusy(app)) {
                if (negativeThumbPath != null) {
                    dao.updateThumbnails(negativeId, negativeThumbPath, null)
                    deleteIfObsolete(oldNegPath, negativeThumbPath, oldPosPath)
                }
                return@withContext Result.retry()
            }

            // 2. Cached Positive Preview Thumbnail (XRayStage.FINAL) — hits Pass3CacheKey (~3 ms!)
            val posReq = recipe.toRenderRequest(
                emulsionOverride = EmulsionMode.HYBRID,
                xrayStage = XRayStage.FINAL,
                outputTarget = OutputTarget.DISPLAY_RGBA8,
                renderScale = RenderScale.PROXY_2MP,
                captureDate = captureDate,
                exifOrientation = loadMeta.orientation
            )
            val posResult = bgPipeline.render(posReq, priority = GpuPriority.BACKGROUND_AUTODEVELOP)
            if (posResult.cancelled || isForegroundBusy(app)) {
                if (negativeThumbPath != null) {
                    dao.updateThumbnails(negativeId, negativeThumbPath, null)
                    deleteIfObsolete(oldNegPath, negativeThumbPath, oldPosPath)
                }
                return@withContext Result.retry()
            }

            var positiveThumbPath: String? = null
            if (posResult.ok && posResult.rgba8 != null && posResult.width > 0 && posResult.height > 0) {
                val posFile = File(thumbDir, "pos_${negativeId}_${versionStamp}.jpg")
                if (writeScaledThumbnailJpegAtomic(
                        rgba8 = posResult.rgba8,
                        width = posResult.width,
                        height = posResult.height,
                        exifOrientation = loadMeta.orientation,
                        outFile = posFile
                    )
                ) {
                    positiveThumbPath = posFile.absolutePath
                }
            }

            if (negativeThumbPath != null || positiveThumbPath != null) {
                dao.updateThumbnails(
                    id = negativeId,
                    negativeThumbPath = negativeThumbPath,
                    positiveThumbPath = positiveThumbPath
                )
                deleteIfObsolete(oldNegPath, negativeThumbPath, positiveThumbPath)
                deleteIfObsolete(oldPosPath, negativeThumbPath, positiveThumbPath)
                deleteIfObsolete(oldLegacyPath, negativeThumbPath, positiveThumbPath)
                Result.success()
            } else {
                Result.retry()
            }
        } catch (ce: CancellationException) {
            bgPipeline.cancelCurrentRender()
            throw ce
        } finally {
            // Reclaim ~250+ MB background Vulkan working/negative buffers immediately when done
            bgPipeline.releaseIdleWorkingMemory()
        }
    }

    private fun isForegroundBusy(app: AgxDarkroomApp): Boolean =
        app.pipelineManager.isForegroundActive() || app.backgroundPipelineManager.isForegroundActive()

    private fun deleteIfObsolete(oldPath: String?, newNeg: String?, newPos: String?) {
        if (oldPath.isNullOrBlank()) return
        if (oldPath == newNeg || oldPath == newPos) return
        runCatching { File(oldPath).delete() }
    }

    private fun writeScaledThumbnailJpegAtomic(
        rgba8: ByteArray,
        width: Int,
        height: Int,
        exifOrientation: Int,
        outFile: File
    ): Boolean {
        val fullBmp = AgxPipelineManager.rgba8ToDisplayP3Bitmap(rgba8, width, height, exifOrientation)
        val longEdge = maxOf(fullBmp.width, fullBmp.height)
        val toSave = if (longEdge > MAX_THUMB_LONG_EDGE) {
            val scale = MAX_THUMB_LONG_EDGE.toFloat() / longEdge.toFloat()
            val dstW = (fullBmp.width * scale).roundToInt().coerceAtLeast(1)
            val dstH = (fullBmp.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(fullBmp, dstW, dstH, true).also {
                if (it != fullBmp) fullBmp.recycle()
            }
        } else {
            fullBmp
        }
        val tmpFile = File(outFile.parentFile, "${outFile.name}.tmp")
        return try {
            FileOutputStream(tmpFile).use { fos ->
                if (!toSave.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, fos)) {
                    throw IllegalStateException("Bitmap.compress returned false")
                }
                fos.flush()
            }
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
            true
        } catch (_: Throwable) {
            runCatching { tmpFile.delete() }
            runCatching { outFile.delete() }
            false
        } finally {
            toSave.recycle()
        }
    }

    companion object {
        const val KEY_NEGATIVE_ID = "negative_id"
        const val THUMBNAILS_DIR = "thumbnails"
        private const val MAX_THUMB_LONG_EDGE = 640
        private const val THUMB_JPEG_QUALITY = 85
    }
}
