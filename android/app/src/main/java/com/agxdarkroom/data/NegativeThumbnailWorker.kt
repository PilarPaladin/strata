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
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * v3.0 Virtual Film Roll Thumbnail Worker (replaces v2 AutoDevelopWorker):
 * - NEVER auto-exports to MediaStore Gallery on capture.
 * - Generates BOTH private thumbnails in `context.filesDir/thumbnails/`:
 *   1) True Physical Negative Thumbnail via `XRayStage.PASS3_EMULSION_DENSITY`
 *      (inverted orange-masked C-41 for Portra 400 / CineStill 800T / Gold 200,
 *       silver B&W negative for Tri-X 400, positive E-6 transparency for Velvia 50)
 *   2) Cached Positive Preview Thumbnail via `XRayStage.FINAL`
 * - Strictly yields the Vulkan GPU whenever foreground Darkroom is active.
 */
class NegativeThumbnailWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? AgxDarkroomApp ?: return Result.failure()
        val bgPipeline = app.backgroundPipelineManager
        val dao = app.database.negativeDao()

        if (isForegroundBusy(app)) {
            return Result.retry()
        }

        val negativeId = inputData.getLong(KEY_NEGATIVE_ID, -1L)
        if (negativeId <= 0L) return Result.failure()

        val entity = dao.getById(negativeId) ?: return Result.success()
        val dngFile = File(entity.dngPath)
        if (!dngFile.exists()) return Result.failure()

        val loadMeta = bgPipeline.loadDng(dngFile.absolutePath)
        if (!loadMeta.ok) {
            dao.updateDevelopResult(negativeId, NegativeEntity.STATUS_FAILED, entity.exportedHeicUri, null)
            return Result.failure()
        }

        val recipe = entity.toRecipe()
        val thumbDir = File(applicationContext.filesDir, THUMBNAILS_DIR).apply { mkdirs() }

        // 1. True Physical Negative Thumbnail (XRayStage.PASS3_EMULSION_DENSITY)
        val negReq = recipe.toRenderRequest(
            emulsionOverride = EmulsionMode.HYBRID,
            xrayStage = XRayStage.PASS3_EMULSION_DENSITY,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.PROXY_2MP
        )
        val negResult = bgPipeline.render(negReq, priority = GpuPriority.BACKGROUND_AUTODEVELOP)
        if (negResult.cancelled || isForegroundBusy(app)) {
            return Result.retry()
        }

        var negativeThumbPath: String? = null
        if (negResult.ok && negResult.rgba8 != null && negResult.width > 0 && negResult.height > 0) {
            val negFile = File(thumbDir, "neg_${negativeId}.jpg")
            writeScaledThumbnailJpeg(
                rgba8 = negResult.rgba8,
                width = negResult.width,
                height = negResult.height,
                exifOrientation = loadMeta.orientation,
                outFile = negFile
            )
            negativeThumbPath = negFile.absolutePath
        }

        if (isForegroundBusy(app)) {
            // Persist negative thumb progress if already rendered before yielding
            if (negativeThumbPath != null) {
                dao.updateThumbnails(negativeId, negativeThumbPath, null)
            }
            return Result.retry()
        }

        // 2. Cached Positive Preview Thumbnail (XRayStage.FINAL)
        val posReq = recipe.toRenderRequest(
            emulsionOverride = EmulsionMode.HYBRID,
            xrayStage = XRayStage.FINAL,
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.PROXY_2MP
        )
        val posResult = bgPipeline.render(posReq, priority = GpuPriority.BACKGROUND_AUTODEVELOP)
        if (posResult.cancelled || isForegroundBusy(app)) {
            if (negativeThumbPath != null) {
                dao.updateThumbnails(negativeId, negativeThumbPath, null)
            }
            return Result.retry()
        }

        var positiveThumbPath: String? = null
        if (posResult.ok && posResult.rgba8 != null && posResult.width > 0 && posResult.height > 0) {
            val posFile = File(thumbDir, "pos_${negativeId}.jpg")
            writeScaledThumbnailJpeg(
                rgba8 = posResult.rgba8,
                width = posResult.width,
                height = posResult.height,
                exifOrientation = loadMeta.orientation,
                outFile = posFile
            )
            positiveThumbPath = posFile.absolutePath
        }

        return if (negativeThumbPath != null || positiveThumbPath != null) {
            dao.updateThumbnails(
                id = negativeId,
                negativeThumbPath = negativeThumbPath,
                positiveThumbPath = positiveThumbPath
            )
            Result.success()
        } else {
            Result.retry()
        }
    }

    private fun isForegroundBusy(app: AgxDarkroomApp): Boolean =
        app.pipelineManager.isForegroundActive() || app.backgroundPipelineManager.isForegroundActive()

    private fun writeScaledThumbnailJpeg(
        rgba8: ByteArray,
        width: Int,
        height: Int,
        exifOrientation: Int,
        outFile: File
    ) {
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
        try {
            FileOutputStream(outFile).use { fos ->
                toSave.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, fos)
            }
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
