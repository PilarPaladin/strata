package com.agxdarkroom.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Atomic, bounded-LRU disk cache for Full-Screen Photo Viewer RAW / POS / NEG previews.
 *
 * - Stored in app-private `context.cacheDir/preview_cache/`
 * - Every file is keyed by `(photoId, viewMode, recipeHash)` so changing Film Stock, Lens Optics,
 *   Date Stamp, or any Darkroom parameter immediately maps to a new cache key with zero stale hits.
 * - Writes atomically (`*.tmp` -> flush -> sync -> rename) so interrupted writes never leave
 *   corrupt partial images.
 * - Enforces a bounded 200 MB LRU disk cap using file last-modified timestamps.
 * - Supports instant pruning of all cached files for a permanently deleted photo ID.
 */
object ViewerPreviewDiskCache {
    const val CACHE_SUBDIR = "preview_cache"
    const val DEFAULT_MAX_BYTES = 200L * 1024L * 1024L
    private const val JPEG_QUALITY = 92

    private val ioLock = Any()

    fun cacheDir(context: Context): File =
        File(context.cacheDir, CACHE_SUBDIR).apply { if (!exists()) mkdirs() }

    /**
     * Computes a deterministic 16-hex-character SHA-256 recipe hash for `(entity, viewMode)`.
     * - `RAW` only depends on framing (`cropFactor`, `aspectRatioMode`) because Pass 1 Linear RAW
     *   bypasses stock, lens optics, and date stamp.
     * - `POS` / `NEG` hash the full recipe so any stock/lens/darkroom edit invalidates immediately.
     */
    fun computeRecipeHash(entity: NegativeEntity, viewMode: String): String {
        val normalizedMode = viewMode.uppercase(java.util.Locale.US)
        fun cf(v: Float): Float = if (v == 0f || v.isNaN() || v.isInfinite()) 0f else v
        val geomSuffix = "${entity.rotateQuarterTurns}|${if (entity.flipHorizontal) 1 else 0}|" +
            "${cf(entity.straightenDegrees)}|${cf(entity.cropLeft)}|${cf(entity.cropTop)}|" +
            "${cf(entity.cropRight)}|${cf(entity.cropBottom)}"
        val payload = if (normalizedMode == "RAW") {
            "RAW|${cf(entity.cropFactor)}|${entity.aspectRatioMode}|$geomSuffix"
        } else {
            buildString {
                append(normalizedMode).append('|')
                append(entity.stockId).append('|')
                append(entity.wbMode).append('|')
                append(cf(entity.exposureEv)).append('|')
                append(cf(entity.halationStrength)).append('|')
                append(cf(entity.grainStrength)).append('|')
                append(cf(entity.tempShiftK)).append('|')
                append(cf(entity.tintShift)).append('|')
                append(cf(entity.enlargerC)).append('|')
                append(cf(entity.enlargerM)).append('|')
                append(cf(entity.enlargerY)).append('|')
                append(cf(entity.cropFactor)).append('|')
                append(entity.emulsionMode).append('|')
                append(entity.lensProfileId).append('|')
                append(cf(entity.opticalStopF)).append('|')
                append(entity.aspectRatioMode).append('|')
                append(cf(entity.pushPullStops)).append('|')
                append(cf(entity.bleachBypass)).append('|')
                append(cf(entity.blackPoint)).append('|')
                append(entity.dateStampMode).append('|')
                append(entity.dateStampFormat).append('|')
                append(entity.dateStampCustomYear).append('|')
                append(geomSuffix).append('|')
                append(cf(entity.vignetteStrength))
            }
        }
        return sha256Hex16(payload)
    }

    fun fileNameFor(photoId: Long, viewMode: String, recipeHash: String): String =
        "p_${photoId}_${viewMode.lowercase()}_${recipeHash}.jpg"

    fun fileFor(dir: File, photoId: Long, viewMode: String, recipeHash: String): File =
        File(dir, fileNameFor(photoId, viewMode, recipeHash))

    fun get(context: Context, photoId: Long, viewMode: String, recipeHash: String): Bitmap? {
        val file = fileFor(cacheDir(context), photoId, viewMode, recipeHash)
        if (!file.isFile) return null
        if (file.length() <= 0L) {
            runCatching { file.delete() }
            return null
        }
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                runCatching { file.setLastModified(System.currentTimeMillis()) }
            } else {
                android.util.Log.w("ViewerPreviewDiskCache", "Deleting corrupt preview cache file: ${file.name}")
                runCatching { file.delete() }
            }
            bmp
        } catch (t: Throwable) {
            android.util.Log.w("ViewerPreviewDiskCache", "Preview cache decode failed for ${file.name}: ${t.message}")
            runCatching { file.delete() }
            null
        }
    }

    fun put(
        context: Context,
        photoId: Long,
        viewMode: String,
        recipeHash: String,
        bitmap: Bitmap,
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): Boolean {
        if (bitmap.isRecycled) return false
        if (!StorageGuard.hasMcCacheSpace(context)) return false
        val dir = cacheDir(context)
        val target = fileFor(dir, photoId, viewMode, recipeHash)
        val ok = writeAtomically(dir, target, maxBytes) { fos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
        }
        if (ok) {
            pruneSupersededForMode(dir, photoId, viewMode, keepFileName = target.name)
        }
        return ok
    }

    private fun pruneSupersededForMode(
        dir: File,
        photoId: Long,
        viewMode: String,
        keepFileName: String
    ) {
        synchronized(ioLock) {
            if (!dir.isDirectory) return
            val prefix = "p_${photoId}_${viewMode.lowercase(java.util.Locale.US)}_"
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith(prefix) && file.name != keepFileName && !file.name.contains(".tmp.")) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    /**
     * Pure-JVM testable atomic writer (write to `.tmp` -> flush -> sync -> rename) with bounded LRU trim.
     */
    internal fun writeBytesAtomically(
        dir: File,
        photoId: Long,
        viewMode: String,
        recipeHash: String,
        bytes: ByteArray,
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): Boolean {
        if (!dir.exists()) dir.mkdirs()
        val target = fileFor(dir, photoId, viewMode, recipeHash)
        return writeAtomically(dir, target, maxBytes) { fos ->
            fos.write(bytes)
            true
        }
    }

    private fun writeAtomically(
        dir: File,
        target: File,
        maxBytes: Long,
        writer: (FileOutputStream) -> Boolean
    ): Boolean = synchronized(ioLock) {
        if (!dir.exists()) dir.mkdirs()
        val committed = AtomicFileWriter.writeAtomically(target, writer)
        if (committed) {
            runCatching { target.setLastModified(System.currentTimeMillis()) }
            trimLruLocked(dir, maxBytes)
        }
        committed
    }

    /**
     * Deletes every cached RAW / POS / NEG preview file associated with [photoId].
     * Called whenever a negative is permanently deleted from Recycle Bin or Auto-Purge.
     */
    fun pruneForPhoto(context: Context, photoId: Long): Int =
        pruneForPhotoInDir(cacheDir(context), photoId)

    internal fun pruneForPhotoInDir(dir: File, photoId: Long): Int = synchronized(ioLock) {
        if (!dir.isDirectory) return 0
        val prefix = "p_${photoId}_"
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

    /**
     * Removes any stale `.tmp.*` files and trims oldest-touched entries until directory size <= [maxBytes].
     */
    internal fun trimLruLocked(dir: File, maxBytes: Long = DEFAULT_MAX_BYTES) {
        if (!dir.isDirectory || maxBytes <= 0L) return
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        val active = mutableListOf<File>()
        var totalBytes = 0L
        val now = System.currentTimeMillis()
        for (file in files) {
            if (file.name.contains(".tmp.")) {
                if (now - file.lastModified() > 60_000L) {
                    runCatching { file.delete() }
                }
                continue
            }
            active.add(file)
            totalBytes += file.length().coerceAtLeast(0L)
        }
        if (totalBytes <= maxBytes) return

        // Evict least-recently-used (oldest lastModified) first
        active.sortBy { it.lastModified() }
        for (file in active) {
            if (totalBytes <= maxBytes) break
            val len = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                totalBytes = (totalBytes - len).coerceAtLeast(0L)
            }
        }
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
