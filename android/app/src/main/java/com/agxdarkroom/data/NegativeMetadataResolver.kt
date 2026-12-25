package com.agxdarkroom.data

import androidx.exifinterface.media.ExifInterface
import com.agxdarkroom.camera.FocalLengthMath
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.darkroom.DarkroomMath
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Kotlin metadata resolver & formatter for Film Roll lightbox headers, Darkroom Frame presets,
 * and Quartz Date Back capture-date resolution.
 *
 * Guarantees that ultrawide (~13mm), main (~23-24mm), front (~26mm), and imported external DNGs
 * always display their true optical focal length and hardware capture EXIF rather than assuming 23mm.
 */
object NegativeMetadataResolver {

    data class CalendarDate(
        val year: Int,
        val month: Int,
        val day: Int
    )

    data class ResolvedDateStamp(
        val mode: Int,
        val format: Int,
        val year: Int,
        val month: Int,
        val day: Int,
        val rotationDeg: Int
    )

    /** Maximum physical focal-length delta (mm) to match legacy DB rows against a device lens. */
    private const val LENS_MATCH_TOLERANCE_MM = 0.35f

    private val EXIF_DATE_REGEX = Regex("""^\s*(\d{4})[:\-/](\d{1,2})[:\-/](\d{1,2})(?:[T\s].*)?$""")

    /**
     * Parses EXIF `DateTimeOriginal` (e.g. `"2026:12:25 14:32:10"` or `"1998-07-04"`) into
     * a validated [CalendarDate], returning null if absent, blank, zeroed (`0000:00:00`), or malformed.
     */
    fun parseExifDateTimeOriginal(raw: String?): CalendarDate? {
        if (raw.isNullOrBlank()) return null
        val match = EXIF_DATE_REGEX.matchEntire(raw.trim()) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        if (year !in 1900..2199 || month !in 1..12) return null
        val maxDay = maxDaysInMonth(year, month)
        if (day !in 1..maxDay) return null
        return CalendarDate(year = year, month = month, day = day)
    }

    /**
     * Converts an epoch timestamp in milliseconds to a local (or supplied [timeZone]) [CalendarDate].
     */
    fun calendarDateFromEpochMillis(
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): CalendarDate {
        val safeMs = if (epochMs > 0L) epochMs else System.currentTimeMillis()
        val cal = Calendar.getInstance(timeZone, Locale.US)
        cal.timeInMillis = safeMs
        return CalendarDate(
            year = cal.get(Calendar.YEAR).coerceIn(
                DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
                DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
            ),
            month = (cal.get(Calendar.MONTH) + 1).coerceIn(1, 12),
            day = cal.get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)
        )
    }

    /**
     * Resolves the real capture date of a DNG negative without mutating the file:
     * 1. Parses [nativeDateTimeOriginal] if supplied from native DNG metadata.
     * 2. Reads EXIF `DateTimeOriginal` (falling back to `DateTimeDigitized` / `DateTime`) from [dngPath].
     * 3. Falls back to [fallbackCapturedAtMs] if the DNG has no valid EXIF date tag.
     */
    fun readDngCaptureDate(
        dngPath: String,
        fallbackCapturedAtMs: Long,
        nativeDateTimeOriginal: String? = null
    ): CalendarDate {
        parseExifDateTimeOriginal(nativeDateTimeOriginal)?.let { return it }
        if (dngPath.isNotBlank() && !dngPath.startsWith("synthetic://")) {
            val file = File(dngPath)
            if (file.isFile && file.canRead()) {
                val parsedFromExif = runCatching {
                    val exif = ExifInterface(file)
                    parseExifDateTimeOriginal(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                        ?: parseExifDateTimeOriginal(exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED))
                        ?: parseExifDateTimeOriginal(exif.getAttribute(ExifInterface.TAG_DATETIME))
                }.getOrNull()
                if (parsedFromExif != null) return parsedFromExif
            }
        }
        return calendarDateFromEpochMillis(fallbackCapturedAtMs)
    }

    /**
     * Resolves the 6 Quartz Date Stamp fields passed into Vulkan Pass `date_stamp.comp`:
     * - [DateStampMode.OFF]: mode=0, preserves capture month/day and clamped customYear
     * - [DateStampMode.CAPTURE_DATE]: uses real EXIF/capture (year, month, day)
     * - [DateStampMode.RETRO_CUSTOM_YEAR]: uses customizable year with real capture (month, day)
     */
    fun resolveDateStampFields(
        mode: Int,
        format: Int,
        customYear: Int,
        captureDate: CalendarDate,
        exifOrientation: Int
    ): ResolvedDateStamp {
        val safeMode = DateStampMode.fromId(mode)
        val safeFormat = DateStampFormat.fromId(format)
        val safeCustomYear = customYear.coerceIn(
            DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
            DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
        )
        val safeMonth = captureDate.month.coerceIn(1, 12)
        val safeDay = captureDate.day.coerceIn(1, maxDaysInMonth(captureDate.year, safeMonth))
        val effectiveYear = when (safeMode) {
            DateStampMode.CAPTURE_DATE -> captureDate.year.coerceIn(
                DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
                DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
            )
            DateStampMode.RETRO_CUSTOM_YEAR,
            DateStampMode.OFF -> safeCustomYear
        }
        return ResolvedDateStamp(
            mode = safeMode.id,
            format = safeFormat.id,
            year = effectiveYear,
            month = safeMonth,
            day = safeDay,
            rotationDeg = AgxPipelineManager.exifOrientationToRotationDeg(exifOrientation)
        )
    }

    /**
     * Formats the 7-segment Quartz Date Stamp text preview matching `date_stamp.comp`,
     * e.g. `"'98 12 25"`, `"12 25 '98"`, or `"25 12 '98"`.
     */
    fun formatDateStampPreviewText(format: Int, year: Int, month: Int, day: Int): String {
        val yy = ((year % 100) + 100) % 100
        val mm = month.coerceIn(1, 12)
        val dd = day.coerceIn(1, 31)
        return when (DateStampFormat.fromId(format)) {
            DateStampFormat.YY_MM_DD -> String.format(Locale.US, "'%02d %02d %02d", yy, mm, dd)
            DateStampFormat.MM_DD_YY -> String.format(Locale.US, "%02d %02d '%02d", mm, dd, yy)
            DateStampFormat.DD_MM_YY -> String.format(Locale.US, "%02d %02d '%02d", dd, mm, yy)
        }
    }

    private fun maxDaysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if ((year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)) 29 else 28
        else -> 31
    }

    /**
     * Resolves the 35mm-equivalent uncropped base focal length of [entity]:
     * 1. Uses persisted [NegativeEntity.baseEquivMm] (Room v6+) directly when present.
     * 2. For legacy Room v1-v5 captures where [NegativeEntity.baseEquivMm] is 0, matches
     *    [NegativeEntity.focalLengthMm] against the device's discovered [VerifiedRawLens] list.
     * 3. Returns 0f if unknown (e.g., imported external DNG from another camera).
     */
    fun resolveBaseEquivMm(
        entity: NegativeEntity,
        deviceLenses: List<VerifiedRawLens>
    ): Float {
        if (entity.baseEquivMm > 0f) return entity.baseEquivMm
        val physMm = entity.focalLengthMm
        if (physMm <= 0f || deviceLenses.isEmpty()) return 0f

        var bestLens: VerifiedRawLens? = null
        var bestDiff = Float.MAX_VALUE
        for (lens in deviceLenses) {
            if (lens.focalLengthMm <= 0f || lens.focalLength35mmEquiv <= 0f) continue
            val diff = abs(lens.focalLengthMm - physMm)
            if (diff <= LENS_MATCH_TOLERANCE_MM && diff < bestDiff) {
                bestDiff = diff
                bestLens = lens
            }
        }
        return bestLens?.focalLength35mmEquiv ?: 0f
    }

    /**
     * Formats the effective focal length label (accounting for non-destructive [NegativeEntity.cropFactor]).
     * Never fabricates "23mm" for ultrawide, front, or unknown external DNGs.
     */
    fun formatEffectiveFocalLabel(
        entity: NegativeEntity,
        deviceLenses: List<VerifiedRawLens>
    ): String? {
        val crop = entity.cropFactor.coerceAtLeast(1.0f)
        val baseEquiv = resolveBaseEquivMm(entity, deviceLenses)
        if (baseEquiv > 0f) {
            return FocalLengthPreset.formatEquivMm(crop, baseEquiv)
        }
        val physMm = entity.focalLengthMm
        if (physMm >= 10.0f) {
            // Interchangeable / full-frame / APS-C physical focal length
            return "${(physMm * crop).roundToInt()}mm"
        }
        if (physMm > 0f) {
            val baseStr = "${"%.1f".format(physMm)}mm"
            return if (crop > 1.02f) "$baseStr (${"%.1f".format(crop)}×)" else baseStr
        }
        return if (crop > 1.02f) "${"%.1f".format(crop)}×" else null
    }

    /**
     * Primary Film Roll Lightbox metadata line:
     * Date/Time · Accurate Focal Length · Aspect (if non-4:3) · Patent Lens · EV / Push-Pull / Bleach
     */
    fun buildLightboxPrimaryMetaLine(
        entity: NegativeEntity,
        deviceLenses: List<VerifiedRawLens>,
        dateTimeStr: String
    ): String {
        val stock = FilmStock.fromId(entity.stockId)
        val lens = LensProfile.fromId(entity.lensProfileId)
        val aspect = AspectRatioPreset.fromId(entity.aspectRatioMode)

        val parts = mutableListOf<String>()
        if (dateTimeStr.isNotBlank()) parts += dateTimeStr
        formatEffectiveFocalLabel(entity, deviceLenses)?.let { parts += it }
        if (aspect != AspectRatioPreset.NATIVE_4_3) {
            parts += aspect.label
        }
        if (lens != LensProfile.NATIVE_OFF) {
            parts += lens.shortName
        }
        if (abs(entity.exposureEv) > 0.04f) {
            parts += "%+.1f EV".format(entity.exposureEv)
        }
        if (abs(entity.pushPullStops) > 0.04f) {
            val prefix = if (entity.pushPullStops > 0f) "Push" else "Pull"
            val quarterTicks = (abs(entity.pushPullStops) * 4f).roundToInt()
            val stopStr = if (quarterTicks % 4 == 0) {
                "%+d".format(entity.pushPullStops.roundToInt())
            } else if (quarterTicks % 2 == 0) {
                "%+.1f".format(entity.pushPullStops)
            } else {
                "%+.2f".format(entity.pushPullStops)
            }
            parts += "$prefix $stopStr"
        }
        if (!stock.isMonochrome && entity.bleachBypass > 0.01f) {
            parts += "Bleach ${(entity.bleachBypass * 100f).roundToInt()}%"
        }
        if (abs(entity.blackPoint) > 0.01f) {
            parts += "Black %+.2f".format(entity.blackPoint)
        }
        return parts.joinToString(" · ")
    }

    /**
     * Secondary Film Roll Lightbox hardware capture EXIF line:
     * e.g. "f/2.2 · 1/120s · ISO 100 · 4000×3000" (omits any unavailable field).
     */
    fun buildLightboxExifLine(entity: NegativeEntity): String {
        val parts = mutableListOf<String>()
        if (entity.fNumber > 0f) {
            parts += "f/%.1f".format(entity.fNumber)
        }
        if (entity.exposureTimeSec > 0f) {
            val shutter = DarkroomMath.formatExposureTime(entity.exposureTimeSec)
            if (shutter.isNotBlank()) parts += shutter
        }
        if (entity.iso > 0) {
            parts += "ISO ${entity.iso}"
        }
        if (entity.width > 0 && entity.height > 0) {
            parts += "${entity.width}×${entity.height}"
        }
        return parts.joinToString(" · ")
    }

    /**
     * Computes accurate Frame crop preset pills (label -> cropFactor) for Darkroom's Frame sub-tab
     * given the negative's resolved uncropped 35mm-equivalent focal length.
     */
    fun frameCropPresetsFor(baseEquivMm: Float): List<Pair<String, Float>> {
        if (baseEquivMm > 0f && baseEquivMm < FocalLengthMath.ULTRAWIDE_EQUIV_35MM_THRESHOLD) {
            val nativeMm = baseEquivMm.roundToInt().coerceAtLeast(10)
            val targets = listOf(16, 20, 28).filter { it > nativeMm + 1 }
            return buildList {
                add("${nativeMm}mm" to 1.0f)
                for (t in targets) {
                    add("${t}mm" to FocalLengthMath.cropFactorForTargetMm(t.toFloat(), baseEquivMm))
                }
            }
        }
        val resolvedBase = if (baseEquivMm > 0f) baseEquivMm else FocalLengthPreset.BASE_MAIN_EQUIV_MM
        val nativeMm = resolvedBase.roundToInt()
        return buildList {
            add("${nativeMm}mm" to 1.0f)
            for (preset in FocalLengthPreset.entries) {
                if (preset == FocalLengthPreset.MM_23) continue
                if (preset.equivMm > nativeMm + 1) {
                    add(preset.label to preset.cropFactorFor(resolvedBase))
                }
            }
        }
    }
}
