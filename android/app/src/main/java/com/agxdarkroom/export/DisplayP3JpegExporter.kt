package com.agxdarkroom.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.RoiRect
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-resolution Display P3 JPEG & Original 16-bit DNG export helpers for the One UI 9
 * Photo Viewer Save popup dialog:
 * - Quick Develop: Fast analytical Hybrid grain -> full-res Display P3 JPEG (with P3 ICC + EXIF)
 * - Studio Develop: Full-resolution Monte Carlo physics -> Display P3 JPEG (with P3 ICC + EXIF)
 * - Original DNG: Unprocessed 16-bit RAW negative copy to Gallery/Downloads
 */
object DisplayP3JpegExporter {
    private const val JPEG_QUALITY = 95

    fun exportDisplayP3JpegToGallery(
        context: Context,
        pipeline: AgxPipelineManager,
        request: DarkroomRenderRequest,
        priority: GpuPriority = GpuPriority.FOREGROUND_DARKROOM,
        cropFactor: Float = 1.0f,
        onProgress: DevelopmentPassCallback? = null
    ): ExportOutcome {
        val effectiveCrop = (if (cropFactor > 1.001f) cropFactor else request.cropFactor).coerceIn(1.0f, 4.0f)
        val exportReq = request.copy(
            outputTarget = OutputTarget.DISPLAY_RGBA8,
            renderScale = RenderScale.FULL_RES,
            roi = RoiRect(),
            cropFactor = effectiveCrop,
            aspectRatioMode = request.aspectRatioMode,
            previewMaxLongEdge = 0
        )

        val renderResult = if (onProgress != null) {
            pipeline.renderProgressive(
                request = exportReq,
                priority = priority,
                decodePreviewBitmap = false,
                passCallback = onProgress
            )
        } else {
            pipeline.render(exportReq, priority)
        }

        if (renderResult.cancelled) {
            return ExportOutcome(ok = false, error = "Export cancelled")
        }
        if (!renderResult.ok) {
            return ExportOutcome(ok = false, error = renderResult.error.ifBlank { "Vulkan Display P3 render failed" })
        }
        val rgba8 = renderResult.rgba8
        if (rgba8 == null || renderResult.width <= 0 || renderResult.height <= 0) {
            return ExportOutcome(ok = false, error = "Missing RGBA8 output buffer from Vulkan Pass 4")
        }

        val meta = pipeline.activeMetadata
        val uprightBitmap = AgxPipelineManager.rgba8ToDisplayP3Bitmap(
            rgba8 = rgba8,
            width = renderResult.width,
            height = renderResult.height,
            exifOrientation = meta?.orientation ?: 1
        )

        val tmpDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val tmpFile = File(tmpDir, "strata_p3_${System.nanoTime()}.jpg")
        return try {
            FileOutputStream(tmpFile).use { fos ->
                val ok = uprightBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                fos.flush()
                if (!ok) {
                    return ExportOutcome(ok = false, error = "Failed to encode Display P3 JPEG")
                }
            }
            uprightBitmap.recycle()

            // Attach full Strata EXIF recipe + camera metadata (preserving embedded Display P3 ICC)
            runCatching {
                val exif = ExifInterface(tmpFile.absolutePath)
                val defaultMake = (Build.MANUFACTURER ?: "").ifBlank { "Android" }
                val defaultModel = (Build.MODEL ?: "").ifBlank { "StrataDevice" }
                val make = meta?.make?.ifBlank { defaultMake } ?: defaultMake
                val model = meta?.model?.ifBlank { defaultModel } ?: defaultModel
                val lensProfile = LensProfile.fromId(exportReq.lensProfileId)
                val lensLabel = ExportExifFormatter.formatLensLabel(lensProfile, exportReq.opticalStopF)
                val emModeLabel = if (exportReq.emulsionMode == EmulsionMode.MONTE_CARLO) "Monte Carlo" else "Hybrid"
                val desc = ExportExifFormatter.formatRecipeDescription(exportReq)
                val comment = "Strata | Stock: ${exportReq.stock.displayName} | Mode: $emModeLabel | Lens: $lensLabel"

                exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                exif.setAttribute(ExifInterface.TAG_MAKE, make)
                exif.setAttribute(ExifInterface.TAG_MODEL, model)
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Strata")
                exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, desc)
                exif.setAttribute(ExifInterface.TAG_USER_COMMENT, comment)
                if (!meta?.dateTimeOriginal.isNullOrBlank()) {
                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, meta!!.dateTimeOriginal)
                }
                if ((meta?.exposureTimeSec ?: 0f) > 0f) {
                    exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, meta!!.exposureTimeSec.toString())
                }
                if ((meta?.fNumber ?: 0f) > 0f) {
                    exif.setAttribute(ExifInterface.TAG_F_NUMBER, meta!!.fNumber.toString())
                }
                if ((meta?.iso ?: 0) > 0) {
                    exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, meta!!.iso.toString())
                }
                if ((meta?.focalLengthMm ?: 0f) > 0f) {
                    val num = (meta!!.focalLengthMm * 100f).toInt().coerceAtLeast(1)
                    exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "$num/100")
                }
                exif.saveAttributes()
            }

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val slug = exportReq.stock.shortName.replace(Regex("[^A-Za-z0-9]"), "")
            val modeSlug = if (exportReq.emulsionMode == EmulsionMode.MONTE_CARLO) "Studio" else "Quick"
            val displayName = "STRATA_${stamp}_${slug}_${modeSlug}_P3.jpg"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Strata")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return ExportOutcome(ok = false, error = "Failed to insert MediaStore JPEG entry")

            val byteLen = tmpFile.length().toInt().coerceAtLeast(0)
            try {
                resolver.openOutputStream(uri)?.use { os ->
                    FileInputStream(tmpFile).use { fis -> fis.copyTo(os) }
                    os.flush()
                } ?: throw IllegalStateException("Unable to open MediaStore JPEG OutputStream")
                val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, publish, null, null)
                ExportOutcome(ok = true, uri = uri, displayName = displayName, byteSize = byteLen)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                ExportOutcome(ok = false, error = t.message ?: "Failed writing Display P3 JPEG to Gallery")
            }
        } finally {
            runCatching { if (!uprightBitmap.isRecycled) uprightBitmap.recycle() }
            runCatching { tmpFile.delete() }
        }
    }

    /**
     * Copies the untouched 16-bit RAW `.dng` negative into public Gallery (`Pictures/Strata`),
     * falling back cleanly to `Downloads/Strata` if the MediaStore image table rejects DNG MIME.
     */
    fun exportOriginalDngToGalleryOrDownloads(
        context: Context,
        dngPath: String,
        capturedAtMs: Long
    ): ExportOutcome {
        val srcFile = File(dngPath)
        if (!srcFile.isFile || srcFile.length() <= 0L) {
            return ExportOutcome(ok = false, error = "Original RAW DNG file is missing on disk")
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(
            Date(if (capturedAtMs > 0L) capturedAtMs else System.currentTimeMillis())
        )
        val displayName = "STRATA_${stamp}_RAW.dng"
        val resolver = context.contentResolver

        val primaryValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Strata")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val primaryUri = runCatching {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, primaryValues)
        }.getOrNull()

        val targetUri = primaryUri ?: run {
            val downloadValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Strata")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, downloadValues)
        } ?: return ExportOutcome(ok = false, error = "Failed to create MediaStore DNG entry")

        val byteSize = srcFile.length().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return try {
            resolver.openOutputStream(targetUri)?.use { os ->
                FileInputStream(srcFile).use { fis -> fis.copyTo(os) }
                os.flush()
            } ?: throw IllegalStateException("Unable to open MediaStore DNG OutputStream")
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(targetUri, publish, null, null)
            ExportOutcome(ok = true, uri = targetUri, displayName = displayName, byteSize = byteSize)
        } catch (t: Throwable) {
            resolver.delete(targetUri, null, null)
            ExportOutcome(ok = false, error = t.message ?: "Failed copying Original DNG")
        }
    }
}
