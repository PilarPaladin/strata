package com.agxdarkroom.data

import android.content.Context
import android.os.Build
import com.agxdarkroom.camera.FlashMode
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile

data class PurgePolicySettings(
    val autoPurgeDays: Int = 14,       // 0 = disabled, 7, 14, or 30
    val maxStorageCapMb: Int = 2048    // 0 = unlimited, otherwise MB cap for unpinned DNGs
)

/**
 * Pure testable selection logic for Auto-Purge of unpinned DNG negatives.
 * Gallery HEIC/JPEG exports are NEVER touched; only private Film Roll DNGs are eligible.
 */
object AutoPurgePolicy {
    fun selectPurgeCandidates(
        negatives: List<NegativeEntity>,
        nowMs: Long,
        settings: PurgePolicySettings
    ): List<NegativeEntity> {
        val toPurge = linkedSetOf<Long>()
        val unpinnedOldestFirst = negatives
            .filter { !it.isPinned }
            .sortedBy { it.capturedAtMs }

        if (settings.autoPurgeDays > 0) {
            val cutoffMs = nowMs - settings.autoPurgeDays.toLong() * 24L * 60L * 60L * 1000L
            for (neg in unpinnedOldestFirst) {
                if (neg.capturedAtMs < cutoffMs) {
                    toPurge.add(neg.id)
                }
            }
        }

        if (settings.maxStorageCapMb > 0) {
            val capBytes = settings.maxStorageCapMb.toLong() * 1024L * 1024L
            var remainingBytes = negatives
                .filter { it.id !in toPurge }
                .sumOf { it.fileSizeBytes.coerceAtLeast(0L) }

            for (neg in unpinnedOldestFirst) {
                if (remainingBytes <= capBytes) break
                if (neg.id !in toPurge) {
                    toPurge.add(neg.id)
                    remainingBytes -= neg.fileSizeBytes.coerceAtLeast(0L)
                }
            }
        }

        return negatives.filter { it.id in toPurge }
    }
}

class VaultPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("agx_darkroom_prefs", Context.MODE_PRIVATE)

    var activeStock: FilmStock
        get() = FilmStock.fromId(prefs.getInt(KEY_ACTIVE_STOCK, FilmStock.PORTRA_400.id))
        set(value) = prefs.edit().putInt(KEY_ACTIVE_STOCK, value.id).apply()

    /**
     * Persisted viewfinder lens choice:
     * -1 = Auto-Pair ([LensProfile.AUTO_PAIR_PREF_ID]), 0 = Native Off, 1..5 = Optical LensProfile ID.
     */
    var activeLensProfileId: Int
        get() = prefs.getInt(KEY_ACTIVE_LENS_PROFILE, LensProfile.NATIVE_OFF.id)
        set(value) {
            val clamped = if (value == LensProfile.AUTO_PAIR_PREF_ID) {
                LensProfile.AUTO_PAIR_PREF_ID
            } else {
                LensProfile.fromId(value).id
            }
            prefs.edit().putInt(KEY_ACTIVE_LENS_PROFILE, clamped).apply()
        }

    var activeOpticalStopF: Float
        get() = prefs.getFloat(KEY_ACTIVE_OPTICAL_STOP, 2.0f).coerceIn(1.4f, LensProfile.MAX_OPTICAL_STOP_F)
        set(value) = prefs.edit()
            .putFloat(KEY_ACTIVE_OPTICAL_STOP, value.coerceIn(1.4f, LensProfile.MAX_OPTICAL_STOP_F))
            .apply()

    var activeAspectRatio: AspectRatioPreset
        get() = AspectRatioPreset.fromId(prefs.getInt(KEY_ACTIVE_ASPECT_RATIO, AspectRatioPreset.NATIVE_4_3.id))
        set(value) = prefs.edit().putInt(KEY_ACTIVE_ASPECT_RATIO, value.id).apply()

    /**
     * Persisted rear 1x main-camera viewfinder framing crop factor.
     * Fresh default is 1.0f (native 23mm/24mm uncropped full sensor), dynamically remembering
     * the last focal preset (23/28/35/50mm) or pinch-zoom crop selected by the user.
     */
    var activeCropFactor: Float
        get() = clampViewfinderCropFactor(prefs.getFloat(KEY_ACTIVE_CROP_FACTOR, DEFAULT_VIEWFINDER_CROP_FACTOR))
        set(value) = prefs.edit().putFloat(KEY_ACTIVE_CROP_FACTOR, clampViewfinderCropFactor(value)).apply()

    var activeFlashMode: FlashMode
        get() = FlashMode.fromPrefKey(prefs.getString(KEY_ACTIVE_FLASH_MODE, FlashMode.OFF.prefKey))
        set(value) = prefs.edit().putString(KEY_ACTIVE_FLASH_MODE, value.prefKey).apply()

    var activeTimerSeconds: Int
        get() = when (val raw = prefs.getInt(KEY_ACTIVE_TIMER_SECONDS, 0)) {
            2, 5, 10 -> raw
            else -> 0
        }
        set(value) {
            val safe = when (value) {
                2, 5, 10 -> value
                else -> 0
            }
            prefs.edit().putInt(KEY_ACTIVE_TIMER_SECONDS, safe).apply()
        }

    var gridOverlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_GRID_OVERLAY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_GRID_OVERLAY_ENABLED, value).apply()

    /**
     * Camera body-level Quartz Date Back settings (strictly Off / On using real capture date).
     * Legacy RETRO_CUSTOM_YEAR (2) preferences seamlessly normalize to CAPTURE_DATE (On).
     */
    var dateStampMode: DateStampMode
        get() = when (DateStampMode.fromId(prefs.getInt(KEY_DATE_STAMP_MODE, DateStampMode.OFF.id))) {
            DateStampMode.OFF -> DateStampMode.OFF
            DateStampMode.CAPTURE_DATE,
            DateStampMode.RETRO_CUSTOM_YEAR -> DateStampMode.CAPTURE_DATE
        }
        set(value) {
            val normalized = if (value == DateStampMode.OFF) {
                DateStampMode.OFF
            } else {
                DateStampMode.CAPTURE_DATE
            }
            prefs.edit().putInt(KEY_DATE_STAMP_MODE, normalized.id).apply()
        }

    var dateStampFormat: DateStampFormat
        get() = DateStampFormat.fromId(prefs.getInt(KEY_DATE_STAMP_FORMAT, DateStampFormat.YY_MM_DD.id))
        set(value) = prefs.edit().putInt(KEY_DATE_STAMP_FORMAT, value.id).apply()

    var dateStampCustomYear: Int
        get() = prefs.getInt(KEY_DATE_STAMP_CUSTOM_YEAR, DarkroomRenderRequest.DEFAULT_DATE_STAMP_YEAR)
            .coerceIn(DarkroomRenderRequest.MIN_DATE_STAMP_YEAR, DarkroomRenderRequest.MAX_DATE_STAMP_YEAR)
        set(value) = prefs.edit().putInt(
            KEY_DATE_STAMP_CUSTOM_YEAR,
            value.coerceIn(DarkroomRenderRequest.MIN_DATE_STAMP_YEAR, DarkroomRenderRequest.MAX_DATE_STAMP_YEAR)
        ).apply()

    var filmRollShowPositive: Boolean
        get() = prefs.getBoolean(KEY_FILM_ROLL_SHOW_POSITIVE, false)
        set(value) = prefs.edit().putBoolean(KEY_FILM_ROLL_SHOW_POSITIVE, value).apply()

    /**
     * Set of VerifiedRawLens.stableKey values that failed RAW session configuration or
     * stalled with 0 preview frames on this OS build. Automatically resets if Build.FINGERPRINT
     * changes after a system update.
     */
    val unsupportedLensKeys: Set<String>
        get() {
            val savedFp = prefs.getString(KEY_UNSUPPORTED_LENSES_FINGERPRINT, null)
            if (savedFp != Build.FINGERPRINT) return emptySet()
            return prefs.getStringSet(KEY_UNSUPPORTED_LENS_KEYS, emptySet())?.toSet() ?: emptySet()
        }

    fun markLensUnsupported(stableKey: String) {
        val updated = unsupportedLensKeys + stableKey
        prefs.edit()
            .putString(KEY_UNSUPPORTED_LENSES_FINGERPRINT, Build.FINGERPRINT)
            .putStringSet(KEY_UNSUPPORTED_LENS_KEYS, updated)
            .apply()
    }

    var purgePolicy: PurgePolicySettings
        get() = PurgePolicySettings(
            autoPurgeDays = prefs.getInt(KEY_PURGE_DAYS, 14),
            maxStorageCapMb = prefs.getInt(KEY_PURGE_CAP_MB, 2048)
        )
        set(value) = prefs.edit()
            .putInt(KEY_PURGE_DAYS, value.autoPurgeDays)
            .putInt(KEY_PURGE_CAP_MB, value.maxStorageCapMb)
            .apply()

    companion object {
        const val DEFAULT_VIEWFINDER_CROP_FACTOR = 1.0f
        const val MIN_VIEWFINDER_CROP_FACTOR = 1.0f
        const val MAX_VIEWFINDER_CROP_FACTOR = 3.0f

        fun clampViewfinderCropFactor(value: Float): Float =
            if (value.isFinite()) {
                value.coerceIn(MIN_VIEWFINDER_CROP_FACTOR, MAX_VIEWFINDER_CROP_FACTOR)
            } else {
                DEFAULT_VIEWFINDER_CROP_FACTOR
            }

        private const val KEY_ACTIVE_STOCK = "active_stock_id"
        private const val KEY_ACTIVE_LENS_PROFILE = "active_lens_profile_id"
        private const val KEY_ACTIVE_OPTICAL_STOP = "active_optical_stop_f"
        private const val KEY_ACTIVE_ASPECT_RATIO = "active_aspect_ratio_mode"
        private const val KEY_ACTIVE_CROP_FACTOR = "active_crop_factor"
        private const val KEY_ACTIVE_FLASH_MODE = "active_flash_mode"
        private const val KEY_ACTIVE_TIMER_SECONDS = "active_timer_seconds"
        private const val KEY_GRID_OVERLAY_ENABLED = "grid_overlay_enabled"
        private const val KEY_DATE_STAMP_MODE = "date_stamp_mode"
        private const val KEY_DATE_STAMP_FORMAT = "date_stamp_format"
        private const val KEY_DATE_STAMP_CUSTOM_YEAR = "date_stamp_custom_year"
        private const val KEY_FILM_ROLL_SHOW_POSITIVE = "film_roll_show_positive"
        // Bumped to v2 to automatically restore any working 0.6x/Front lenses previously
        // blacklisted by transient Camera2 errors in earlier builds.
        private const val KEY_UNSUPPORTED_LENS_KEYS = "unsupported_raw_lens_keys_v2"
        private const val KEY_UNSUPPORTED_LENSES_FINGERPRINT = "unsupported_raw_lenses_fingerprint_v2"
        private const val KEY_PURGE_DAYS = "auto_purge_days"
        private const val KEY_PURGE_CAP_MB = "auto_purge_cap_mb"
    }
}
