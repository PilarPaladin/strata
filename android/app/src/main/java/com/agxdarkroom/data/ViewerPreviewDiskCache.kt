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
        val normalizedMode = viewMode.uppercase()
        val payload = if (normalizedMode == "RAW") {
            "RAW|${entity.cropFactor}|${entity.aspectRatioMode}"
        } else {
            buildString {
                append(normalizedMode).append('|')
                append(entity.stockId).append('|')
                append(entity.wbMode).append('|')
                append(entity.exposureEv).append('|')
                append(entity.halationStrength).append('|')
                append(entity.grainStrength).append('|')
                append(entity.tempShiftK).append('|')
                append(entity.tintShift).append('|')
                append(entity.enlargerC).append('|')
                append(entity.enlargerM).append('|')
                append(entity.enlargerY).append('|')
                append(entity.cropFactor).append('|')
                append(entity.emulsionMode).append('|')
                append(entity.lensProfileId).append('|')
                append(entity.opticalStopF).append('|')
                append(entity.aspectRatioMode).append('|')
                append(entity.pushPullStops).append('|')
                append(entity.bleachBypass).append('|')
                append(entity.blackPoint).append('|')
                append(entity.dateStampMode).append('|')
                append(entity.dateStampFormat).append('|')
                append(entity.dateStampCustomYear)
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
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                runCatching { file.setLastModified(System.currentTimeMillis()) }
            } else {
                // Corrupt file — clean it up so next call re-renders cleanly
                runCatching { file.delete() }
            }
            bmp
        } catch (_: Throwable) {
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
        val dir = cacheDir(context)
        val target = fileFor(dir, photoId, viewMode, recipeHash)
        return writeAtomically(dir, target, maxBytes) { fos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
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
        val tmp = File(dir, "${target.name}.tmp.${System.nanoTime()}")
        var committed = false
        try {
            FileOutputStream(tmp).use { fos ->
                val ok = writer(fos)
                fos.flush()
                runCatching { fos.fd.sync() }
                if (!ok) return false
            }
            if (target.exists()) {
                target.delete()
            }
            committed = tmp.renameTo(target)
            if (committed) {
                runCatching { target.setLastModified(System.currentTimeMillis()) }
                trimLruLocked(dir, maxBytes)
            }
            committed
        } catch (_: Throwable) {
            false
        } finally {
            if (!committed && tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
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
