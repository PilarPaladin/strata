package com.agxdarkroom.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.agxdarkroom.data.AtomicFileWriter
import com.agxdarkroom.data.PendingMediaStoreTracker
import com.agxdarkroom.nativebridge.AgxNativeBridge
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DevelopmentPassCallback
import com.agxdarkroom.nativebridge.GpuPriority
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.RoiRect
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 8-bit sRGB JPEG Export Pipeline:
 * 1. Vulkan Pass 4 outputs gamut-mapped 8-bit sRGB RGB8 (EXPORT_SRGB_RGB8).
 * 2. Native libjpeg-turbo compresses to high-quality 4:4:4 JPEG with embedded
 *    canonical sRGB ICC profile (APP2) and EXIF metadata (APP1).
 * 3. Supports saving to MediaStore Pictures/Strata and one-tap FileProvider share.
 */
object JpegSrgbExporter {

    fun encodeJpegBytes(
        pipeline: AgxPipelineManager,
        request: DarkroomRenderRequest,
        quality: Int = 95,
        priority: GpuPriority = GpuPriority.FOREGROUND_DARKROOM,
        cropFactor: Float = 1.0f,
        onProgress: DevelopmentPassCallback? = null
    ): Pair<ByteArray?, String> {
        // v3.1: Pass cropFactor + aspectRatioMode into DarkroomParams with RenderScale.FULL_RES
        // and previewMaxLongEdge = 0 so Pass 1.5 uses uncropped overscan and Save hits Pass3CacheKey!
        val effectiveCrop = (if (cropFactor > 1.001f) cropFactor else request.cropFactor).coerceIn(1.0f, 4.0f)
        val exportReq = request.copy(
            outputTarget = OutputTarget.EXPORT_SRGB_RGB8,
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
        if (!renderResult.ok) {
            return null to renderResult.error.ifBlank { "Vulkan sRGB RGB8 render failed" }
        }
        val rgb8 = renderResult.rgb8
        if (rgb8 == null || renderResult.width <= 0 || renderResult.height <= 0) {
            return null to "Missing RGB8 output buffer from Vulkan Pass 4"
        }

        val meta = pipeline.activeMetadata
        val defaultMake = (Build.MANUFACTURER ?: "").ifBlank { "Android" }
        val defaultModel = (Build.MODEL ?: "").ifBlank { "StrataDevice" }
        val lensProfile = LensProfile.fromId(exportReq.lensProfileId)
        val lensProfileName = ExportExifFormatter.formatLensLabel(lensProfile, exportReq.opticalStopF)
        val imageDescription = ExportExifFormatter.formatRecipeDescription(exportReq)
        val jpegBytes = AgxNativeBridge.nativeEncodeJpegSrgb(
            rgb8Data = rgb8,
            width = renderResult.width,
            height = renderResult.height,
            quality = quality,
            orientation = meta?.orientation ?: 1,
            make = meta?.make?.ifBlank { defaultMake } ?: defaultMake,
            model = meta?.model?.ifBlank { defaultModel } ?: defaultModel,
            stockName = exportReq.stock.displayName,
            emulsionMode = if (exportReq.emulsionMode.id == 1) "Monte Carlo" else "Hybrid",
            lensProfileName = lensProfileName,
            pushPullStops = exportReq.pushPullStops,
            imageDescription = imageDescription,
            exposureTimeSec = meta?.exposureTimeSec ?: 0f,
            fNumber = meta?.fNumber ?: 0f,
            iso = meta?.iso ?: exportReq.stock.iso,
            focalLengthMm = meta?.focalLengthMm ?: 0f
        ) ?: return null to "libjpeg-turbo sRGB JPEG encoding failed"

        return jpegBytes to ""
    }

    fun exportToGallery(
        context: Context,
        pipeline: AgxPipelineManager,
        request: DarkroomRenderRequest,
        quality: Int = 95,
        cropFactor: Float = 1.0f,
        onProgress: DevelopmentPassCallback? = null
    ): ExportOutcome {
        val (jpegBytes, err) = encodeJpegBytes(
            pipeline = pipeline,
            request = request,
            quality = quality,
            cropFactor = cropFactor,
            onProgress = onProgress
        )
        if (jpegBytes == null) return ExportOutcome(ok = false, error = err)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val slug = request.stock.shortName.replace(Regex("[^A-Za-z0-9]"), "")
        val displayName = "STRATA_${stamp}_${slug}_sRGB.jpg"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Strata")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return ExportOutcome(ok = false, error = "Failed to insert MediaStore JPEG entry")

        PendingMediaStoreTracker.track(context, uri)
        return try {
            resolver.openOutputStream(uri)?.use { os ->
                os.write(jpegBytes)
                os.flush()
            } ?: throw IllegalStateException("Unable to open MediaStore JPEG OutputStream")
            val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, publish, null, null)
            PendingMediaStoreTracker.untrack(context, uri)
            ExportOutcome(ok = true, uri = uri, displayName = displayName, byteSize = jpegBytes.size)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            PendingMediaStoreTracker.untrack(context, uri)
            ExportOutcome(ok = false, error = t.message ?: "Failed writing JPEG to MediaStore")
        }
    }

    fun exportForShare(
        context: Context,
        pipeline: AgxPipelineManager,
        request: DarkroomRenderRequest,
        quality: Int = 94,
        cropFactor: Float = 1.0f,
        onProgress: DevelopmentPassCallback? = null
    ): ExportOutcome {
        val (jpegBytes, err) = encodeJpegBytes(
            pipeline = pipeline,
            request = request,
            quality = quality,
            cropFactor = cropFactor,
            onProgress = onProgress
        )
        if (jpegBytes == null) return ExportOutcome(ok = false, error = err)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val slug = request.stock.shortName.replace(Regex("[^A-Za-z0-9]"), "")
        val displayName = "STRATA_${stamp}_${slug}_sRGB.jpg"
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, displayName)
        if (!AtomicFileWriter.writeAtomically(file) { fos -> fos.write(jpegBytes); true }) {
            return ExportOutcome(ok = false, error = "Failed writing share JPEG")
        }

        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return ExportOutcome(ok = true, uri = uri, displayName = displayName, byteSize = jpegBytes.size)
    }

    fun buildShareIntent(uri: Uri, stockName: String): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Strata — $stockName")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
}
