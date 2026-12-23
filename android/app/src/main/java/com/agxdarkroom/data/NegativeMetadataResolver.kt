package com.agxdarkroom.data

import com.agxdarkroom.camera.FocalLengthMath
import com.agxdarkroom.camera.FocalLengthPreset
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.ui.darkroom.DarkroomMath
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Kotlin metadata resolver & formatter for Film Roll lightbox headers and Darkroom Frame presets.
 *
 * Guarantees that ultrawide (~13mm), main (~23-24mm), front (~26mm), and imported external DNGs
 * always display their true optical focal length and hardware capture EXIF rather than assuming 23mm.
 */
object NegativeMetadataResolver {

    /** Maximum physical focal-length delta (mm) to match legacy DB rows against a device lens. */
    private const val LENS_MATCH_TOLERANCE_MM = 0.35f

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
