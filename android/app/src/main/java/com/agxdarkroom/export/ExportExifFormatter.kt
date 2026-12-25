package com.agxdarkroom.export

import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Formats Strata's export recipe string written into BOTH EXIF `ImageDescription` (IFD0 0x010E)
 * and `UserComment` (ExifIFD 0x9286, ASCII\0\0\0 prefix) for HEIC (8b & 10b P3) and JPEG (sRGB).
 */
object ExportExifFormatter {

    fun formatLensLabel(lensProfile: LensProfile, opticalStopF: Float): String {
        if (lensProfile == LensProfile.NATIVE_OFF) {
            return lensProfile.displayName
        }
        if (lensProfile.isFixedAperture) {
            return lensProfile.displayName
        }
        val clampedStop = lensProfile.clampStop(opticalStopF)
        val stopStr = formatFNumber(clampedStop)
        return "${lensProfile.displayName} @ f/$stopStr"
    }

    fun formatPushPullEv(pushPullStops: Float): String {
        val clamped = pushPullStops.coerceIn(-2.0f, 3.0f)
        if (abs(clamped) < 0.005f) return "0.0 EV"
        val quarterTicks = (abs(clamped) * 4f).roundToInt()
        val isQuarterStep = abs(abs(clamped) * 4f - quarterTicks) < 0.02f && (quarterTicks % 2 != 0)
        return if (isQuarterStep) {
            String.format(Locale.US, "%+.2f EV", clamped)
        } else {
            String.format(Locale.US, "%+.1f EV", clamped)
        }
    }

    fun formatRecipeDescription(
        stock: FilmStock,
        lensProfile: LensProfile,
        opticalStopF: Float,
        pushPullStops: Float
    ): String {
        val lensLabel = formatLensLabel(lensProfile, opticalStopF)
        val pushPullLabel = formatPushPullEv(pushPullStops)
        return "Strata | Stock: ${stock.displayName} | Lens: $lensLabel | Push/Pull: $pushPullLabel"
    }

    fun formatRecipeDescription(request: DarkroomRenderRequest): String {
        val lens = LensProfile.fromId(request.lensProfileId)
        return formatRecipeDescription(
            stock = request.stock,
            lensProfile = lens,
            opticalStopF = request.opticalStopF,
            pushPullStops = request.pushPullStops
        )
    }

    private fun formatFNumber(fStop: Float): String {
        val roundedInt = fStop.roundToInt()
        return if (abs(fStop - roundedInt) < 0.05f && roundedInt >= 10) {
            roundedInt.toString()
        } else {
            String.format(Locale.US, "%.1f", fStop)
        }
    }
}
