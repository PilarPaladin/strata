package com.agxdarkroom.data

import android.content.Context
import android.net.Uri
import android.util.Log

/**
 * SharedPreferences ledger of in-flight MediaStore `IS_PENDING = 1` URIs so if the app crashes
 * or is killed between `resolver.insert()` and `IS_PENDING = 0` finalization, the next startup
 * sweeps and deletes any stranded ghost entries from Gallery / Downloads (P1 #15).
 */
object PendingMediaStoreTracker {
    private const val TAG = "PendingMediaStore"
    private const val PREFS_NAME = "strata_pending_mediastore"
    private const val KEY_PENDING_URIS = "pending_uris"

    private val lock = Any()

    fun track(context: Context, uri: Uri) = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cur = prefs.getStringSet(KEY_PENDING_URIS, emptySet())?.toMutableSet() ?: mutableSetOf()
        cur.add(uri.toString())
        prefs.edit().putStringSet(KEY_PENDING_URIS, cur).apply()
    }

    fun untrack(context: Context, uri: Uri) = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cur = prefs.getStringSet(KEY_PENDING_URIS, emptySet())?.toMutableSet() ?: return
        if (cur.remove(uri.toString())) {
            prefs.edit().putStringSet(KEY_PENDING_URIS, cur).apply()
        }
    }

    fun sweepStrandedPendingUris(context: Context): Int {
        val urisToSweep: Set<String> = synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getStringSet(KEY_PENDING_URIS, emptySet())?.toSet().orEmpty()
            if (existing.isNotEmpty()) {
                prefs.edit().remove(KEY_PENDING_URIS).apply()
            }
            existing
        }
        if (urisToSweep.isEmpty()) return 0
        val resolver = context.applicationContext.contentResolver
        var deleted = 0
        for (raw in urisToSweep) {
            runCatching {
                val count = resolver.delete(Uri.parse(raw), null, null)
                if (count > 0) deleted++
            }.onFailure { t ->
                Log.w(TAG, "Failed cleaning stranded IS_PENDING URI $raw: ${t.message}")
            }
        }
        return deleted
    }
}
