package com.agxdarkroom.data

import android.content.Context
import android.os.StatFs
import java.io.File

/**
 * Lightweight free-space preflight guard before heavy DNG imports or Full-Res Monte Carlo
 * cache writes so low-storage devices fail gracefully instead of throwing mid-write ENOSPC.
 */
object StorageGuard {
    const val MIN_DNG_IMPORT_FREE_BYTES = 150L * 1024L * 1024L
    const val MIN_MC_CACHE_FREE_BYTES = 100L * 1024L * 1024L

    fun availableBytes(dir: File): Long {
        val existing = findExistingParent(dir) ?: return Long.MAX_VALUE
        return runCatching {
            StatFs(existing.absolutePath).availableBytes
        }.getOrDefault(Long.MAX_VALUE)
    }

    fun hasEnoughSpace(dir: File, requiredBytes: Long): Boolean =
        availableBytes(dir) >= requiredBytes

    fun hasDngImportSpace(context: Context, extraRequiredBytes: Long = 0L): Boolean =
        hasEnoughSpace(context.filesDir, MIN_DNG_IMPORT_FREE_BYTES + extraRequiredBytes.coerceAtLeast(0L))

    fun hasMcCacheSpace(context: Context): Boolean =
        hasEnoughSpace(context.filesDir, MIN_MC_CACHE_FREE_BYTES)

    private fun findExistingParent(dir: File): File? {
        var cur: File? = dir
        while (cur != null && !cur.exists()) {
            cur = cur.parentFile
        }
        return cur
    }
}
