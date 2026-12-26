package com.agxdarkroom.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.agxdarkroom.export.DisplayP3JpegExporter
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.NativeDngMetadata
import com.agxdarkroom.nativebridge.WbMode
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Persistent app-private cache (`filesDir/mc_cache/`) for completed Full-Resolution Monte Carlo
 * renders so heavy 30–70 s full-physics outputs survive Darkroom exit and app restarts with
 * zero-wait repeat Studio Develop exports and instant Darkroom/Viewer re-entry.
 *
 * Design invariants:
 * - Stored in `filesDir/mc_cache/` (never `cacheDir`), so Android does not unexpectedly evict
 *   completed Full-Res MC renders.
 * - Full-resolution Display P3 JPEG (quality 96) with embedded Display P3 ICC profile and complete
 *   Strata EXIF (including `TAG_ORIENTATION` so uncropped portrait 50 MP outputs never allocate a
 *   duplicate rotated full-res bitmap in JVM heap).
 * - `getDisplayBitmap()` explicitly reads EXIF Orientation and rotates/flips the downsampled
 *   display bitmap (`<= 1600 px`) because `BitmapFactory.decodeFile()` ignores EXIF Orientation.
 * - Deterministic SHA-256 recipe keying (`MCv1`, integer-quantized, `-0.0f -> 0.0f`, `Locale.US`).
 * - Atomic write (`.tmp.<nanos>` -> flush -> `fd.sync()` -> EXIF -> rename), immediate superseded
 *   hash pruning for the same `(photoId, viewMode)`, bounded 500 MB LRU cap (never touching `.dng`
 *   negatives), and `runCatching` corrupt-file auto-deletion.
 */
object FullResMcCache {
    private const val TAG = "FullResMcCache"
    const val CACHE_SUBDIR = "mc_cache"
    const val DEFAULT_MAX_BYTES = 500L * 1024L * 1024L
    private const val JPEG_QUALITY = 96

    private val ioLock = Any()

    fun cacheDir(context: Context): File =
        File(context.filesDir, CACHE_SUBDIR).apply { if (!exists()) mkdirs() }

    /**
     * Computes a deterministic 16-hex-char SHA-256 hash over every output-affecting render parameter.
     *
     * Uses integer quantization (`round((if (f == 0f) 0f else f) * 10000)`) so `-0.0f`, float
     * formatting, and device locales can never drift between runs.
     *
     * Pass [unpersistedGeometrySignature] when non-default unpersisted Darkroom crop/rotate/flip/
     * straighten/vignette edits are active so restarting the app (which reloads persisted defaults)
     * can never hit a mismatched cached render.
     */
    fun computeRecipeHash(
        request: DarkroomRenderRequest,
        viewMode: String,
        geometry: DarkroomGeometryEdit = DarkroomGeometryEdit.IDENTITY
    ): String {
        val mode = viewMode.uppercase(Locale.US)
        val effectiveStop = if (request.lensProfileId == LensProfile.NATIVE_OFF.id) {
            0.0f
        } else {
            request.opticalStopF
        }
        val assisted = request.wbMode == WbMode.ASSISTED_STOCK_NATIVE
        val dateStampMode = DateStampMode.fromId(request.dateStampMode)
        val payload = buildString(224) {
            // MCv2: includes all 8 Room v10 persisted Darkroom geometry & vignette fields
            append("MCv2|")
            append(mode).append('|')
            append(request.stock.id).append('|')
            append(request.lensProfileId).append('|')
            append(canon(effectiveStop, 10000)).append('|')
            append(canon(request.cropFactor, 10000)).append('|')
            append(request.aspectRatioMode).append('|')
            append(request.wbMode.id).append('|')
            append(canon(request.exposureEv, 10000)).append('|')
            append(canon(request.blackPoint, 10000)).append('|')
            if (assisted) {
                append(canon(request.tempShiftK, 1000)).append('|')
                append(canon(request.tintShift, 10000)).append("|0|0|0|")
            } else {
                append("0|0|")
                append(canon(request.enlargerC, 10000)).append('|')
                append(canon(request.enlargerM, 10000)).append('|')
                append(canon(request.enlargerY, 10000)).append('|')
            }
            append(canon(request.halationStrength, 10000)).append('|')
            append(canon(request.grainStrength, 10000)).append('|')
            append(canon(request.pushPullStops, 10000)).append('|')
            append(canon(request.bleachBypass, 10000)).append('|')
            append(request.mcSeed).append('|')
            if (dateStampMode == DateStampMode.OFF) {
                append("0")
            } else {
                append(dateStampMode.id).append(',')
                append(request.dateStampFormat).append(',')
                append(request.dateStampYear).append(',')
                append(request.dateStampMonth).append(',')
                append(request.dateStampDay).append(',')
                append(AgxPipelineManager.normalizeRotationDeg(request.dateStampRotationDeg))
            }
            append('|')
            append(geometry.normTurns).append(',')
            append(if (geometry.flipHorizontal) 1 else 0).append(',')
            append(canon(geometry.cleanStraighten, 100)).append(',')
            append(canon(geometry.cropLeft, 10000)).append(',')
            append(canon(geometry.cropTop, 10000)).append(',')
            append(canon(geometry.cropRight, 10000)).append(',')
            append(canon(geometry.cropBottom, 10000)).append(',')
            append(canon(geometry.cleanVignette, 10000))
        }
        return sha256Hex16(payload)
    }

    /**
     * Convenience overload computing the exact same hash from a persisted [NegativeEntity] +
     * resolved capture date & EXIF orientation (used by Photo Viewer & Repository exports).
     */
    fun computeRecipeHash(
        entity: NegativeEntity,
        viewMode: String,
        captureDate: NegativeMetadataResolver.CalendarDate,
        exifOrientation: Int,
        mcSeed: Int = 42
    ): String {
        val req = entity.toRecipe().toRenderRequest(
            emulsionOverride = EmulsionMode.MONTE_CARLO,
            captureDate = captureDate,
            exifOrientation = exifOrientation
        ).copy(mcSeed = mcSeed)
        return computeRecipeHash(req, viewMode, DarkroomGeometryEdit.fromEntity(entity))
    }

    fun fileNameFor(photoId: Long, viewMode: String, recipeHash: String): String =
        "mc_${photoId}_${viewMode.lowercase(Locale.US)}_${recipeHash}.jpg"

    fun fileFor(dir: File, photoId: Long, viewMode: String, recipeHash: String): File =
        File(dir, fileNameFor(photoId, viewMode, recipeHash))

    /**
     * Returns the validated full-resolution Display P3 JPEG file on HIT, or `null` on MISS.
     * Any 0-byte or unreadable/corrupt file is automatically deleted so callers recover cleanly.
     */
    fun getFile(
        context: Context,
        photoId: Long,
        viewMode: String,
        recipeHash: String
    ): File? = getFileInDir(cacheDir(context), photoId, viewMode, recipeHash)

    internal fun getFileInDir(
        dir: File,
        photoId: Long,
        viewMode: String,
        recipeHash: String
    ): File? {
        val file = fileFor(dir, photoId, viewMode, recipeHash)
        if (!file.isFile) return null
        if (file.length() <= 0L) {
            runCatching { file.delete() }
            return null
        }
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                Log.w(TAG, "Deleting corrupt MC cache file (invalid bounds): ${file.name}")
                runCatching { file.delete() }
                null
            } else {
                runCatching { file.setLastModified(System.currentTimeMillis()) }
                file
            }
        }.getOrElse { t ->
            Log.w(TAG, "Deleting unreadable MC cache file ${file.name}: ${t.message}")
            runCatching { file.delete() }
            null
        }
    }

    /**
     * Decodes a downsampled Display P3 display bitmap (`<= [maxLongEdge]`) from a cached Full-Res
     * MC JPEG, explicitly reading and applying EXIF Orientation so portrait photos are always
     * upright in Darkroom and Photo Viewer.
     */
    fun getDisplayBitmap(
        context: Context,
        photoId: Long,
        viewMode: String,
        recipeHash: String,
        maxLongEdge: Int = 1600
    ): Bitmap? {
        val file = getFile(context, photoId, viewMode, recipeHash) ?: return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) {
                runCatching { file.delete() }
                return null
            }

            val safeTarget = maxLongEdge.coerceAtLeast(256)
            var sampleSize = 1
            val longEdge = max(srcW, srcH)
            while ((longEdge / (sampleSize * 2)) >= safeTarget) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            if (decoded == null) {
                Log.w(TAG, "Deleting corrupt MC cache file (decode null): ${file.name}")
                runCatching { file.delete() }
                return null
            }

            // BitmapFactory ignores EXIF Orientation; apply it to the small display bitmap so
            // portrait shots render upright while full-res cached JPEGs stay zero-copy on export.
            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            applyExifOrientation(decoded, orientation)
        }.getOrElse { t ->
            Log.w(TAG, "Deleting corrupt MC cache file on decode error (${file.name}): ${t.message}")
            runCatching { file.delete() }
            null
        }
    }

    /**
     * Atomically encodes full-res RGBA8 Vulkan output as a Display P3 JPEG with complete EXIF
     * (preserving [exifOrientation] in EXIF rather than allocating a second full-res rotated
     * bitmap in JVM heap), saves to `filesDir/mc_cache/`, immediately prunes superseded hashes
     * for `(photoId, viewMode)`, and enforces the 500 MB LRU cap.
     *
     * Returns the committed cached [File] on success, or `null` if low on storage or write fails.
     */
    fun putFromRgba8(
        context: Context,
        photoId: Long,
        viewMode: String,
        recipeHash: String,
        rgba8: ByteArray,
        width: Int,
        height: Int,
        exifOrientation: Int,
        meta: NativeDngMetadata?,
        request: DarkroomRenderRequest,
        geometry: DarkroomGeometryEdit = DarkroomGeometryEdit.IDENTITY,
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): File? {
        if (photoId <= 0L || width <= 0 || height <= 0) return null
        if (!StorageGuard.hasMcCacheSpace(context)) {
            Log.w(TAG, "Skipping MC cache write for photo=$photoId: <100 MB free space")
            return null
        }

        val (outBmp, finalOrientation) = runCatching {
            DarkroomGeometryTransform.rgba8ToExportDisplayP3Bitmap(
                rgba8 = rgba8,
                width = width,
                height = height,
                exifOrientation = exifOrientation,
                geom = geometry
            )
        }.getOrNull() ?: return null

        val dir = cacheDir(context)
        val target = fileFor(dir, photoId, viewMode, recipeHash)

        return try {
            val committed = synchronized(ioLock) {
                val ok = AtomicFileWriter.writeWithPostProcessAtomically(target) { tmp ->
                    val encoded = FileOutputStream(tmp).use { fos ->
                        val c = outBmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                        fos.flush()
                        runCatching { fos.fd.sync() }
                        c
                    }
                    if (!encoded) return@writeWithPostProcessAtomically false
                    DisplayP3JpegExporter.stampDisplayP3JpegExif(
                        file = tmp,
                        request = request,
                        meta = meta,
                        orientation = finalOrientation
                    )
                    true
                }
                if (ok) {
                    runCatching { target.setLastModified(System.currentTimeMillis()) }
                    pruneSupersededLocked(dir, photoId, viewMode, keepFileName = target.name)
                    trimLruLocked(dir, maxBytes)
                }
                ok
            }
            if (committed) target else null
        } finally {
            runCatching { if (!outBmp.isRecycled) outBmp.recycle() }
        }
    }

    /**
     * Pure-JVM testable atomic writer with superseded pruning and bounded LRU trim.
     */
    internal fun writeBytesAtomicallyForTest(
        dir: File,
        photoId: Long,
        viewMode: String,
        recipeHash: String,
        bytes: ByteArray,
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): File? = synchronized(ioLock) {
        if (!dir.exists()) dir.mkdirs()
        val target = fileFor(dir, photoId, viewMode, recipeHash)
        val ok = AtomicFileWriter.writeAtomically(target) { fos ->
            fos.write(bytes)
            true
        }
        if (ok) {
            runCatching { target.setLastModified(System.currentTimeMillis()) }
            pruneSupersededLocked(dir, photoId, viewMode, keepFileName = target.name)
            trimLruLocked(dir, maxBytes)
            target
        } else {
            null
        }
    }

    /**
     * Deletes every cached Full-Res MC file associated with [photoId] across all view modes.
     * Called whenever a negative is permanently deleted from Recycle Bin or Auto-Purge.
     */
    fun pruneForPhoto(context: Context, photoId: Long): Int =
        pruneForPhotoInDir(cacheDir(context), photoId)

    internal fun pruneForPhotoInDir(dir: File, photoId: Long): Int = synchronized(ioLock) {
        if (!dir.isDirectory) return 0
        val prefix = "mc_${photoId}_"
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(prefix)) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        }
        deleted
    }

    internal fun pruneSupersededLocked(
        dir: File,
        photoId: Long,
        viewMode: String,
        keepFileName: String
    ): Int {
        if (!dir.isDirectory) return 0
        val prefix = "mc_${photoId}_${viewMode.lowercase(Locale.US)}_"
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile &&
                file.name.startsWith(prefix) &&
                file.name != keepFileName &&
                !file.name.contains(".tmp.")
            ) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        }
        return deleted
    }

    internal fun trimLruLocked(dir: File, maxBytes: Long = DEFAULT_MAX_BYTES) {
        if (!dir.isDirectory || maxBytes <= 0L) return
        AtomicFileWriter.sweepStaleTempFiles(dir)
        val files = dir.listFiles()?.filter { it.isFile && !it.name.contains(".tmp.") } ?: return
        var totalBytes = 0L
        for (file in files) {
            totalBytes += file.length().coerceAtLeast(0L)
        }
        if (totalBytes <= maxBytes) return

        val sorted = files.sortedBy { it.lastModified() }
        for (file in sorted) {
            if (totalBytes <= maxBytes) break
            val len = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                totalBytes = (totalBytes - len).coerceAtLeast(0L)
            }
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (transformed !== bitmap) {
            bitmap.recycle()
        }
        return transformed
    }

    private fun canon(value: Float, scale: Int): Long {
        val clean = if (value == 0f || value.isNaN() || value.isInfinite()) 0f else value
        return (clean.toDouble() * scale.toDouble()).roundToLong()
    }

    private fun sha256Hex16(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(16)
        for (i in 0 until 8) {
            val b = digest[i].toInt() and 0xFF
            hex.append(HEX_CHARS[b ushr 4])
            hex.append(HEX_CHARS[b and 0x0F])
        }
        return hex.toString()
    }

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )
}
