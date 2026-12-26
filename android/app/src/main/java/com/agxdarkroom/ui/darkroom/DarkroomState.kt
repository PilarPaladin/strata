package com.agxdarkroom.ui.darkroom

import com.agxdarkroom.data.NegativeMetadataResolver
import com.agxdarkroom.data.NegativeRecipe
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.RoiRect
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

data class ProgressiveBathStatus(
    val isActive: Boolean = false,
    val passIndex: Int = 0,
    val totalPasses: Int = 0,
    val progress01: Float = 0f,
    val stageLabel: String = "",
    val activeStratum: Int = 0,
    val activeLayerMask: Int = 0,
    val lastPassGpuMs: Float = 0f,
    val cumulativeGpuMs: Float = 0f,
    val cumulativeCrystals: Long = 0L
) {
    val percent: Int
        get() = (progress01.coerceIn(0f, 1f) * 100f).roundToInt()
}

data class RenderGeometry(
    val cropWidth: Int,
    val cropHeight: Int,
    val workWidth: Int,
    val workHeight: Int
)

data class TelemetrySummary(
    val pass1Ms: Float = 0f,
    val pass1_5Ms: Float = 0f,
    val pass2Ms: Float = 0f,
    val pass3Ms: Float = 0f,
    val pass4Ms: Float = 0f,
    val totalMs: Float = 0f,
    val tilesCompleted: Int = 0,
    val totalUniqueCrystals: Long = 0L,
    val evaluatedCrystals: Long = 0L,
    val pass3CacheHit: Boolean = false,
    val gpuName: String = "",
    val cropWidth: Int = 0,
    val cropHeight: Int = 0,
    val workWidth: Int = 0,
    val workHeight: Int = 0,
    val lastRenderScale: RenderScale = RenderScale.PROXY_2MP,
    val lastRenderEmulsion: EmulsionMode = EmulsionMode.HYBRID,
    val lensBypassed: Boolean = true,
    val thermalStatusCode: Int = 0,
    val thermalStatusLabel: String = "Nominal",
    val thermalHeadroom: Float = Float.NaN,
    val jvmHeapUsedMb: Long = 0L,
    val jvmHeapMaxMb: Long = 0L
) {
    /** Exact sum of hardware VkQueryPool GPU pass timestamps (excludes CPU sync & staging readback). */
    val gpuTotalMs: Float
        get() = pass1Ms + pass1_5Ms + pass2Ms + pass3Ms + pass4Ms

    /** Wall-clock render duration measured around renderInternal() including readback. */
    val wallTotalMs: Float
        get() = totalMs

    /** Average GPU ms per Vulkan submit in Pass 3 when not served from Pass3CacheKey. */
    val avgSubmitMs: Float
        get() = if (tilesCompleted > 0 && !pass3CacheHit) pass3Ms / tilesCompleted else 0f
}

/**
 * One UI 9 5-tab icon-only Darkroom bottom navigation bar order:
 * Crop -> Stocks & Optics -> Color & Light (default) -> Physics -> Microscope
 */
enum class DarkroomToolTab(val label: String) {
    CROP("Crop"),
    STOCKS_OPTICS("Stocks & Optics"),
    COLOR_LIGHT("Color & Light"),
    PHYSICS("Physics"),
    MICROSCOPE("Microscope")
}

/**
 * Floating preview inspection cycle in Darkroom (POS / NEG / RAW).
 */
enum class DarkroomPreviewMode(val label: String) {
    POS("POS"),
    NEG("NEG"),
    RAW("RAW");

    fun next(): DarkroomPreviewMode = when (this) {
        POS -> NEG
        NEG -> RAW
        RAW -> POS
    }
}

/**
 * Aspect ratio choices in the One UI 9 Crop & Straighten panel.
 */
enum class DarkroomCropAspect(
    val label: String,
    val preset: AspectRatioPreset?
) {
    ORIGINAL("Original", AspectRatioPreset.NATIVE_4_3),
    FREE("Free", null),
    RATIO_3_4("3:4", AspectRatioPreset.NATIVE_4_3),
    RATIO_2_3("2:3", AspectRatioPreset.RATIO_3_2),
    RATIO_4_5("4:5", AspectRatioPreset.RATIO_4_5),
    RATIO_1_1("1:1", AspectRatioPreset.RATIO_1_1),
    RATIO_9_16("9:16", AspectRatioPreset.RATIO_16_9);

    companion object {
        fun fromPreset(preset: AspectRatioPreset): DarkroomCropAspect = when (preset) {
            AspectRatioPreset.NATIVE_4_3 -> ORIGINAL
            AspectRatioPreset.RATIO_3_2 -> RATIO_2_3
            AspectRatioPreset.RATIO_4_5 -> RATIO_4_5
            AspectRatioPreset.RATIO_1_1 -> RATIO_1_1
            AspectRatioPreset.RATIO_16_9 -> RATIO_9_16
        }
    }
}

data class DarkroomControlsState(
    val stock: FilmStock = FilmStock.PORTRA_400,
    val wbMode: WbMode = WbMode.ASSISTED_STOCK_NATIVE,
    val emulsionMode: EmulsionMode = EmulsionMode.HYBRID,
    val xrayStage: XRayStage = XRayStage.FINAL,
    val exposureEv: Float = 0.0f,
    val halationStrength: Float = 1.0f,
    val grainStrength: Float = 1.0f,
    val tempShiftK: Float = 0.0f,
    val tintShift: Float = 0.0f,
    val enlargerC: Float = 0.0f,
    val enlargerM: Float = 0.0f,
    val enlargerY: Float = 0.0f,
    val splitScreenEnabled: Boolean = false,
    val splitPosition: Float = 0.5f,
    val cropFactor: Float = 1.0f,
    val mcSeed: Int = 1337,
    val heicBitDepthMode: HeicBitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3,
    val lensProfileId: Int = LensProfile.NATIVE_OFF.id,
    val autoPairLens: Boolean = false,
    val opticalStopF: Float = 2.0f,
    val aspectRatioMode: Int = AspectRatioPreset.NATIVE_4_3.id,
    val pushPullStops: Float = 0.0f,
    val bleachBypass: Float = 0.0f,
    val blackPoint: Float = 0.0f,
    val dateStampMode: Int = DateStampMode.OFF.id,
    val dateStampFormat: Int = DateStampFormat.YY_MM_DD.id,
    val dateStampCustomYear: Int = DarkroomRenderRequest.DEFAULT_DATE_STAMP_YEAR,
    // One UI 9 Darkroom preview & geometry controls (UI-level, non-destructive)
    val previewMode: DarkroomPreviewMode = DarkroomPreviewMode.POS,
    val rotateQuarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    val straightenDegrees: Float = 0.0f,
    val cropAspect: DarkroomCropAspect = DarkroomCropAspect.ORIGINAL,
    val cropLeft: Float = 0.0f,
    val cropTop: Float = 0.0f,
    val cropRight: Float = 1.0f,
    val cropBottom: Float = 1.0f,
    val vignetteStrength: Float = 0.0f
) {
    val isNegativePreview: Boolean
        get() = xrayStage == XRayStage.PASS3_EMULSION_DENSITY || previewMode == DarkroomPreviewMode.NEG

    val isRawPreview: Boolean
        get() = previewMode == DarkroomPreviewMode.RAW

    val hasCustomCropRect: Boolean
        get() = cropLeft > 0.002f || cropTop > 0.002f || cropRight < 0.998f || cropBottom < 0.998f

    /**
     * Extracts the 8 Room v10 persisted post-render Darkroom geometry & vignette transforms
     * for `FullResMcCache` MCv2 keying and Display P3 exports (P1 #14).
     */
    fun toGeometryEdit(): com.agxdarkroom.data.DarkroomGeometryEdit {
        val c = withClampedValues()
        return com.agxdarkroom.data.DarkroomGeometryEdit(
            rotateQuarterTurns = c.rotateQuarterTurns,
            flipHorizontal = c.flipHorizontal,
            straightenDegrees = c.straightenDegrees,
            cropLeft = c.cropLeft,
            cropTop = c.cropTop,
            cropRight = c.cropRight,
            cropBottom = c.cropBottom,
            vignetteStrength = c.vignetteStrength
        )
    }

    val aspectRatioPreset: AspectRatioPreset
        get() = AspectRatioPreset.fromId(aspectRatioMode)

    val resolvedLensProfile: LensProfile
        get() = if (autoPairLens) {
            LensProfile.autoPairedFallback(stock.id)
        } else {
            LensProfile.fromId(lensProfileId)
        }

    fun withClampedValues(): DarkroomControlsState {
        val lens = resolvedLensProfile
        val clampedStop = if (lens == LensProfile.NATIVE_OFF) {
            opticalStopF.coerceIn(1.4f, 8.0f)
        } else {
            lens.clampStop(opticalStopF)
        }
        return copy(
            exposureEv = exposureEv.coerceIn(-3.0f, 3.0f),
            halationStrength = halationStrength.coerceIn(0.0f, 2.0f),
            grainStrength = grainStrength.coerceIn(0.0f, 2.0f),
            tempShiftK = tempShiftK.coerceIn(-2000.0f, 2000.0f),
            tintShift = tintShift.coerceIn(-1.0f, 1.0f),
            enlargerC = enlargerC.coerceIn(-1.0f, 1.0f),
            enlargerM = enlargerM.coerceIn(-1.0f, 1.0f),
            enlargerY = enlargerY.coerceIn(-1.0f, 1.0f),
            splitPosition = splitPosition.coerceIn(0.05f, 0.95f),
            cropFactor = cropFactor.coerceIn(1.0f, 4.0f),
            lensProfileId = LensProfile.fromId(lensProfileId).id,
            opticalStopF = clampedStop,
            aspectRatioMode = AspectRatioPreset.fromId(aspectRatioMode).id,
            pushPullStops = pushPullStops.coerceIn(-2.0f, 3.0f),
            bleachBypass = bleachBypass.coerceIn(0.0f, 1.0f),
            blackPoint = blackPoint.coerceIn(-0.5f, 1.0f),
            dateStampMode = DateStampMode.fromId(dateStampMode).id,
            dateStampFormat = DateStampFormat.fromId(dateStampFormat).id,
            dateStampCustomYear = dateStampCustomYear.coerceIn(
                DarkroomRenderRequest.MIN_DATE_STAMP_YEAR,
                DarkroomRenderRequest.MAX_DATE_STAMP_YEAR
            ),
            rotateQuarterTurns = ((rotateQuarterTurns % 4) + 4) % 4,
            straightenDegrees = straightenDegrees.coerceIn(-45.0f, 45.0f),
            cropLeft = cropLeft.coerceIn(0.0f, 0.85f),
            cropTop = cropTop.coerceIn(0.0f, 0.85f),
            cropRight = cropRight.coerceIn((cropLeft.coerceIn(0.0f, 0.85f) + 0.15f).coerceAtMost(1.0f), 1.0f),
            cropBottom = cropBottom.coerceIn((cropTop.coerceIn(0.0f, 0.85f) + 0.15f).coerceAtMost(1.0f), 1.0f),
            vignetteStrength = vignetteStrength.coerceIn(0.0f, 1.0f)
        )
    }

    fun toNegativeRecipe(): NegativeRecipe {
        val c = withClampedValues()
        return NegativeRecipe(
            stockId = c.stock.id,
            wbMode = c.wbMode.id,
            exposureEv = c.exposureEv,
            halationStrength = c.halationStrength,
            grainStrength = c.grainStrength,
            tempShiftK = c.tempShiftK.coerceIn(-2000.0f, 2000.0f),
            tintShift = c.tintShift,
            enlargerC = c.enlargerC,
            enlargerM = c.enlargerM,
            enlargerY = c.enlargerY,
            cropFactor = c.cropFactor,
            emulsionMode = c.emulsionMode.id,
            lensProfileId = c.resolvedLensProfile.id,
            opticalStopF = c.opticalStopF,
            aspectRatioMode = c.aspectRatioMode,
            pushPullStops = c.pushPullStops,
            bleachBypass = c.bleachBypass,
            blackPoint = c.blackPoint,
            dateStampMode = c.dateStampMode,
            dateStampFormat = c.dateStampFormat,
            dateStampCustomYear = c.dateStampCustomYear,
            rotateQuarterTurns = c.rotateQuarterTurns,
            flipHorizontal = c.flipHorizontal,
            straightenDegrees = c.straightenDegrees,
            cropLeft = c.cropLeft,
            cropTop = c.cropTop,
            cropRight = c.cropRight,
            cropBottom = c.cropBottom,
            vignetteStrength = c.vignetteStrength
        ).clamped()
    }

    fun toRenderRequest(
        emulsionOverride: EmulsionMode? = null,
        xrayOverride: XRayStage? = null,
        outputTarget: OutputTarget = OutputTarget.DISPLAY_RGBA8,
        renderScale: RenderScale = RenderScale.PROXY_2MP,
        roi: RoiRect = RoiRect(),
        previewMaxLongEdge: Int = 0,
        captureDate: NegativeMetadataResolver.CalendarDate? = null,
        exifOrientation: Int = 1
    ): DarkroomRenderRequest {
        val c = withClampedValues()
        val effectiveLens = c.resolvedLensProfile
        val effectiveCaptureDate = captureDate
            ?: NegativeMetadataResolver.calendarDateFromEpochMillis(System.currentTimeMillis())
        val resolvedDate = NegativeMetadataResolver.resolveDateStampFields(
            mode = c.dateStampMode,
            format = c.dateStampFormat,
            customYear = c.dateStampCustomYear,
            captureDate = effectiveCaptureDate,
            exifOrientation = exifOrientation
        )
        return DarkroomRenderRequest(
            stock = c.stock,
            wbMode = c.wbMode,
            emulsionMode = emulsionOverride ?: c.emulsionMode,
            xrayStage = xrayOverride ?: c.xrayStage,
            outputTarget = outputTarget,
            renderScale = renderScale,
            roi = roi,
            exposureEv = c.exposureEv,
            halationStrength = c.halationStrength,
            grainStrength = c.grainStrength,
            tempShiftK = if (c.wbMode == WbMode.ASSISTED_STOCK_NATIVE) c.tempShiftK else 0.0f,
            tintShift = if (c.wbMode == WbMode.ASSISTED_STOCK_NATIVE) c.tintShift else 0.0f,
            enlargerC = if (c.wbMode == WbMode.PURE_ANALOG_ENLARGER) c.enlargerC else 0.0f,
            enlargerM = if (c.wbMode == WbMode.PURE_ANALOG_ENLARGER) c.enlargerM else 0.0f,
            enlargerY = if (c.wbMode == WbMode.PURE_ANALOG_ENLARGER) c.enlargerY else 0.0f,
            mcSeed = c.mcSeed,
            lensProfileId = effectiveLens.id,
            opticalStopF = c.opticalStopF,
            cropFactor = c.cropFactor,
            aspectRatioMode = c.aspectRatioMode,
            previewMaxLongEdge = previewMaxLongEdge,
            pushPullStops = c.pushPullStops,
            bleachBypass = c.bleachBypass,
            blackPoint = c.blackPoint,
            dateStampMode = resolvedDate.mode,
            dateStampFormat = resolvedDate.format,
            dateStampYear = resolvedDate.year,
            dateStampMonth = resolvedDate.month,
            dateStampDay = resolvedDate.day,
            dateStampRotationDeg = resolvedDate.rotationDeg
        )
    }

    companion object {
        fun fromRecipe(
            recipe: NegativeRecipe,
            initialXRayStage: XRayStage = XRayStage.FINAL
        ): DarkroomControlsState {
            val c = recipe.clamped()
            return DarkroomControlsState(
                stock = FilmStock.fromId(c.stockId),
                wbMode = WbMode.fromId(c.wbMode),
                emulsionMode = EmulsionMode.fromId(c.emulsionMode),
                xrayStage = initialXRayStage,
                exposureEv = c.exposureEv,
                halationStrength = c.halationStrength,
                grainStrength = c.grainStrength,
                tempShiftK = c.tempShiftK,
                tintShift = c.tintShift,
                enlargerC = c.enlargerC,
                enlargerM = c.enlargerM,
                enlargerY = c.enlargerY,
                cropFactor = c.cropFactor,
                lensProfileId = c.lensProfileId,
                autoPairLens = false,
                opticalStopF = c.opticalStopF,
                aspectRatioMode = c.aspectRatioMode,
                pushPullStops = c.pushPullStops,
                bleachBypass = c.bleachBypass,
                blackPoint = c.blackPoint,
                dateStampMode = c.dateStampMode,
                dateStampFormat = c.dateStampFormat,
                dateStampCustomYear = c.dateStampCustomYear,
                rotateQuarterTurns = c.rotateQuarterTurns,
                flipHorizontal = c.flipHorizontal,
                straightenDegrees = c.straightenDegrees,
                cropLeft = c.cropLeft,
                cropTop = c.cropTop,
                cropRight = c.cropRight,
                cropBottom = c.cropBottom,
                vignetteStrength = c.vignetteStrength,
                previewMode = if (initialXRayStage == XRayStage.PASS3_EMULSION_DENSITY) {
                    DarkroomPreviewMode.NEG
                } else {
                    DarkroomPreviewMode.POS
                },
                cropAspect = if (c.aspectRatioMode == AspectRatioPreset.NATIVE_4_3.id &&
                    (c.cropLeft > 0.002f || c.cropTop > 0.002f || c.cropRight < 0.998f || c.cropBottom < 0.998f)
                ) {
                    DarkroomCropAspect.FREE
                } else {
                    DarkroomCropAspect.fromPreset(AspectRatioPreset.fromId(c.aspectRatioMode))
                }
            ).withClampedValues()
        }
    }
}

object DarkroomMath {
    fun formatCrystalCount(count: Long): String = when {
        count >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.2fB", count / 1_000_000_000.0)
        count >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM", count / 1_000_000.0)
        count >= 1_000L -> String.format(java.util.Locale.US, "%.0fK", count / 1_000.0)
        else -> count.toString()
    }

    /**
     * Effective Exposure Index (EI) from stock box ISO and chemical Push/Pull stops:
     * EI = round(baseIso * 2^pushPullStops)
     * e.g. Portra 400 @ +2.0 -> EI 1600; Velvia 50 @ -1.0 -> EI 25.
     */
    fun computeEffectiveIso(baseIso: Int, pushPullStops: Float): Int {
        val clampedStops = pushPullStops.coerceIn(-2.0f, 3.0f).toDouble()
        return (baseIso.coerceAtLeast(1).toDouble() * 2.0.pow(clampedStops))
            .roundToInt()
            .coerceAtLeast(1)
    }

    fun formatPushPullReadout(baseIso: Int, pushPullStops: Float): String {
        val clamped = pushPullStops.coerceIn(-2.0f, 3.0f)
        val ei = computeEffectiveIso(baseIso, clamped)
        val quarterTicks = (abs(clamped) * 4f).roundToInt()
        val stopText = when {
            abs(clamped) < 0.01f -> "0.0 stops"
            quarterTicks % 2 == 0 -> "%+.1f stops".format(clamped)
            else -> "%+.2f stops".format(clamped)
        }
        return "$stopText · EI $ei"
    }

    fun formatMegapixels(width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return "0.00 MP"
        val mp = (width.toDouble() * height.toDouble()) / 1_000_000.0
        return "%.2f MP".format(mp)
    }

    fun formatExposureTime(exposureTimeSec: Float): String {
        if (exposureTimeSec <= 0f) return ""
        return if (exposureTimeSec >= 0.5f) {
            "%.1fs".format(exposureTimeSec)
        } else {
            val denom = kotlin.math.round(1.0 / exposureTimeSec.toDouble()).toInt().coerceAtLeast(1)
            "1/${denom}s"
        }
    }

    /**
     * Computes the largest centered normalized crop rectangle `(left, top, right, bottom)`
     * matching [aspect] inside an uncropped photo whose displayed width/height ratio is [photoAspect].
     * Keeping the Vulkan frame uncropped (`NATIVE_4_3`) and applying the aspect box in normalized
     * coordinates lets the user immediately drag the crop window across the full frame.
     */
    fun computeCenteredAspectCropRect(
        aspect: DarkroomCropAspect,
        photoAspect: Float
    ): FloatArray {
        val safePhotoAspect = photoAspect.coerceIn(0.25f, 4.0f)
        val preset = aspect.preset
        if (aspect == DarkroomCropAspect.ORIGINAL || aspect == DarkroomCropAspect.FREE || preset == null) {
            return floatArrayOf(0f, 0f, 1f, 1f)
        }
        val targetAspect = if (aspect == DarkroomCropAspect.RATIO_1_1) {
            1.0f
        } else if (safePhotoAspect >= 1.0f) {
            preset.ratioLong / preset.ratioShort
        } else {
            preset.ratioShort / preset.ratioLong
        }
        if (abs(targetAspect - safePhotoAspect) < 0.005f) {
            return floatArrayOf(0f, 0f, 1f, 1f)
        }
        return if (targetAspect < safePhotoAspect) {
            val wFrac = (targetAspect / safePhotoAspect).coerceIn(0.15f, 1.0f)
            val left = (1.0f - wFrac) * 0.5f
            floatArrayOf(left, 0f, 1.0f - left, 1.0f)
        } else {
            val hFrac = (safePhotoAspect / targetAspect).coerceIn(0.15f, 1.0f)
            val top = (1.0f - hFrac) * 0.5f
            floatArrayOf(0f, top, 1.0f, 1.0f - top)
        }
    }

    /**
     * Exact Kotlin mirror of film-core/pipeline/film_pipeline.cpp::computeGeometry()
     * so telemetry reports true active crop & working render dimensions.
     */
    fun computeRenderGeometry(
        fullWidth: Int,
        fullHeight: Int,
        cropFactor: Float,
        aspectRatioMode: Int,
        renderScale: RenderScale,
        roi: RoiRect = RoiRect()
    ): RenderGeometry {
        if (fullWidth <= 0 || fullHeight <= 0) {
            return RenderGeometry(0, 0, 0, 0)
        }
        val maxEvenW = maxOf(16, fullWidth and 1.inv())
        val maxEvenH = maxOf(16, fullHeight and 1.inv())

        val clampedCrop = cropFactor.coerceIn(1.0f, 4.0f)
        var rawCropW = fullWidth.toDouble() / clampedCrop
        var rawCropH = fullHeight.toDouble() / clampedCrop

        val landscape = fullWidth >= fullHeight
        when (aspectRatioMode) {
            AspectRatioPreset.RATIO_3_2.id,
            AspectRatioPreset.RATIO_16_9.id,
            AspectRatioPreset.RATIO_4_5.id -> {
                val targetRatio = when (aspectRatioMode) {
                    AspectRatioPreset.RATIO_3_2.id -> 3.0 / 2.0
                    AspectRatioPreset.RATIO_16_9.id -> 16.0 / 9.0
                    else -> 5.0 / 4.0
                }
                if (landscape) {
                    val curRatio = rawCropW / maxOf(rawCropH, 1.0)
                    if (curRatio > targetRatio) rawCropW = rawCropH * targetRatio else rawCropH = rawCropW / targetRatio
                } else {
                    val curRatio = rawCropH / maxOf(rawCropW, 1.0)
                    if (curRatio > targetRatio) rawCropH = rawCropW * targetRatio else rawCropW = rawCropH / targetRatio
                }
            }
            AspectRatioPreset.RATIO_1_1.id -> {
                val side = minOf(rawCropW, rawCropH)
                rawCropW = side
                rawCropH = side
            }
        }

        val cropW = (kotlin.math.round(rawCropW).toInt() and 1.inv()).coerceIn(16, maxEvenW)
        val cropH = (kotlin.math.round(rawCropH).toInt() and 1.inv()).coerceIn(16, maxEvenH)

        var workW = cropW
        var workH = cropH
        when (renderScale) {
            RenderScale.PROXY_2MP -> {
                val targetPixels = 2_000_000.0
                val curPixels = cropW.toDouble() * cropH.toDouble()
                if (curPixels > targetPixels) {
                    val scale = kotlin.math.sqrt(targetPixels / curPixels)
                    workW = (kotlin.math.round(cropW * scale).toInt() and 1.inv()).coerceIn(16, cropW)
                    workH = (kotlin.math.round(cropH * scale).toInt() and 1.inv()).coerceIn(16, cropH)
                }
            }
            RenderScale.ROI_TILE_1TO1 -> {
                val rw = if (roi.width > 0) roi.width else minOf(1024, cropW)
                val rh = if (roi.height > 0) roi.height else minOf(1024, cropH)
                workW = (rw and 1.inv()).coerceIn(16, cropW)
                workH = (rh and 1.inv()).coerceIn(16, cropH)
            }
            RenderScale.FULL_RES -> Unit
        }
        return RenderGeometry(cropW, cropH, workW, workH)
    }
}
