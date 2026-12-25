package com.agxdarkroom.ui.filmroll

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.agxdarkroom.data.NegativeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ViewerPreviewMode(val label: String) {
    RAW("RAW"),
    POS("POS"),
    NEG("NEG")
}

data class DateRollSection(
    val dateKey: String,
    val title: String,
    val items: List<NegativeEntity>
)

private val MONTH_DAY_FMT = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
private val MONTH_DAY_YEAR_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())
private val DETAIL_DATE_TIME_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm", Locale.getDefault())

private fun formatSectionDateTitle(date: LocalDate, today: LocalDate): String = when {
    date == today -> "Today"
    date == today.minusDays(1) -> "Yesterday"
    date.year == today.year -> date.format(MONTH_DAY_FMT)
    else -> date.format(MONTH_DAY_YEAR_FMT)
}

internal fun formatDetailDateTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return runCatching {
        Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(DETAIL_DATE_TIME_FMT)
    }.getOrDefault("")
}

internal fun groupNegativesByDate(negatives: List<NegativeEntity>): List<DateRollSection> {
    if (negatives.isEmpty()) return emptyList()
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val grouped = linkedMapOf<LocalDate, MutableList<NegativeEntity>>()
    for (neg in negatives) {
        val date = Instant.ofEpochMilli(neg.capturedAtMs).atZone(zone).toLocalDate()
        grouped.getOrPut(date) { mutableListOf() }.add(neg)
    }
    return grouped.entries.map { (date, list) ->
        DateRollSection(
            dateKey = date.toString(),
            title = formatSectionDateTitle(date, today),
            items = list
        )
    }
}

/**
 * Bounded 16 MB in-memory LRU cache for Film Roll grid/filmstrip thumbnails with OOM/corruption guards.
 */
internal object FilmRollThumbCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun getOrDecode(path: String, maxEdgePx: Int): Bitmap? {
        val key = "$path@$maxEdgePx"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        val file = File(path)
        if (!file.exists()) return null
        val decoded = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxDim <= 0) return null
            var sample = 1
            while (maxDim / sample > maxEdgePx * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        } ?: return null
        cache.put(key, decoded)
        return decoded
    }
}

/**
 * Bounded 32 MB LRU cache for Full-Screen Photo Viewer Vulkan-rendered RAW / POS / NEG previews.
 */
internal object ViewerPreviewCache {
    private val cache = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun cacheKey(entity: NegativeEntity, mode: ViewerPreviewMode): String = when (mode) {
        ViewerPreviewMode.RAW -> "raw:${entity.id}:${entity.cropFactor}:${entity.aspectRatioMode}"
        ViewerPreviewMode.POS -> "pos:${entity.id}:${recipeFingerprint(entity)}"
        ViewerPreviewMode.NEG -> "neg:${entity.id}:${recipeFingerprint(entity)}"
    }

    fun recipeFingerprint(entity: NegativeEntity): String =
        "${entity.stockId}_${entity.lensProfileId}_${entity.opticalStopF}_${entity.cropFactor}_${entity.aspectRatioMode}_${entity.exposureEv}_${entity.pushPullStops}_${entity.bleachBypass}_${entity.blackPoint}_${entity.dateStampMode}_${entity.dateStampFormat}"

    fun get(key: String): Bitmap? = cache.get(key)?.takeIf { !it.isRecycled }

    fun put(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(key, bitmap)
        }
    }
}

@Composable
internal fun rememberCachedThumb(
    entity: NegativeEntity,
    mode: LightboxViewMode,
    maxEdgePx: Int
): Bitmap? {
    val primaryPath = when (mode) {
        LightboxViewMode.NEGATIVE -> entity.negativeThumbPath
        LightboxViewMode.POSITIVE -> entity.positiveThumbPath ?: entity.thumbnailPath
    }
    val fallbackPath = when (mode) {
        LightboxViewMode.NEGATIVE -> entity.positiveThumbPath ?: entity.thumbnailPath
        LightboxViewMode.POSITIVE -> entity.negativeThumbPath
    }
    val bmp by produceState<Bitmap?>(initialValue = null, primaryPath, fallbackPath, maxEdgePx) {
        value = withContext(Dispatchers.IO) {
            val resolved = when {
                !primaryPath.isNullOrBlank() && File(primaryPath).exists() -> primaryPath
                !fallbackPath.isNullOrBlank() && File(fallbackPath).exists() -> fallbackPath
                else -> null
            }
            resolved?.let { FilmRollThumbCache.getOrDecode(it, maxEdgePx) }
        }
    }
    return bmp
}
