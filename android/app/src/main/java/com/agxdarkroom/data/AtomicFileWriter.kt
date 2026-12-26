package com.agxdarkroom.data

import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Shared atomic file persistence helper (`.tmp.<nanos>` -> flush -> fd.sync() -> atomic rename)
 * so interrupted writes or crashes never leave partial/corrupt files at the final path.
 */
object AtomicFileWriter {
    private const val TAG = "AtomicFileWriter"

    /**
     * Atomically writes [target] by streaming into a sibling `.tmp.<nanos>` file, syncing the
     * file descriptor to storage, and renaming over [target] without pre-deleting [target].
     */
    fun writeAtomically(
        target: File,
        writer: (FileOutputStream) -> Boolean
    ): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) return false
        val tmp = File(parent, "${target.name}.tmp.${System.nanoTime()}")
        var committed = false
        return try {
            FileOutputStream(tmp).use { fos ->
                val ok = writer(fos)
                fos.flush()
                runCatching { fos.fd.sync() }
                if (!ok) return false
            }
            committed = renameAtomic(tmp, target)
            committed
        } catch (t: Throwable) {
            Log.w(TAG, "Atomic write failed for ${target.name}: ${t.message}")
            false
        } finally {
            if (!committed && tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
    }

    /**
     * Atomically writes [target] when a post-processing step (e.g. `ExifInterface.saveAttributes()`)
     * must mutate the temporary file before it is renamed into place.
     */
    fun writeWithPostProcessAtomically(
        target: File,
        writeAndPostProcess: (File) -> Boolean
    ): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) return false
        val tmp = File(parent, "${target.name}.tmp.${System.nanoTime()}")
        var committed = false
        return try {
            val ok = writeAndPostProcess(tmp)
            if (!ok || !tmp.isFile || tmp.length() <= 0L) return false
            committed = renameAtomic(tmp, target)
            committed
        } catch (t: Throwable) {
            Log.w(TAG, "Atomic post-processed write failed for ${target.name}: ${t.message}")
            false
        } finally {
            if (!committed && tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
    }

    /**
     * POSIX `renameTo` atomically replaces [target] on Android filesystems without leaving a gap
     * where [target] does not exist. Falls back to delete+rename only if a non-POSIX FS rejects it.
     */
    fun renameAtomic(tmp: File, target: File): Boolean {
        if (tmp.renameTo(target)) return true
        // Rare fallback on non-POSIX filesystems
        if (target.exists()) {
            runCatching { target.delete() }
        }
        return tmp.renameTo(target)
    }

    /**
     * Sweeps stale `*.tmp.*` files older than [minAgeMs] from [dir].
     */
    fun sweepStaleTempFiles(dir: File, minAgeMs: Long = 60_000L): Int {
        if (!dir.isDirectory) return 0
        val now = System.currentTimeMillis()
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.contains(".tmp.") && (now - file.lastModified() > minAgeMs)) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        }
        return deleted
    }
}
