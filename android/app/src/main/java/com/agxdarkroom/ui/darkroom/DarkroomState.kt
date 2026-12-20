package com.agxdarkroom.ui.darkroom

import com.agxdarkroom.data.NegativeRecipe
import com.agxdarkroom.export.HeicBitDepthMode
import com.agxdarkroom.nativebridge.AgxNativeBridge
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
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

data class TileTimingSample(
    val tileIndex: Int,
    val tileX: Int,
    val tileY: Int,
    val tileW: Int,
    val tileH: Int,
    val gpuDurationMs: Float
)

data class ActiveTileOverlay(
    val tileX: Int,
    val tileY: Int,
    val tileW: Int,
    val tileH: Int,
    val frameWidth: Int,
    val frameHeight: Int,
    val completedTiles: Int,
    val totalTiles: Int,
    val lastTileMs: Float
)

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

    val avgPassGpuMs: Float
        get() = if (passIndex > 0 && cumulativeGpuMs > 0f) cumulativeGpuMs / passIndex else lastPassGpuMs

    val stratumLabel: String
        get() = when (activeStratum) {
            0 -> "Fast Strata"
            1 -> "Medium Strata"
            2 -> "Slow Strata"
            3 -> "Spatial DIR"
            else -> stageLabel.ifBlank { "Developing" }
        }

    val activeLayersSummary: String
        get() {
            if (activeLayerMask == 0) return "Tri-Pack"
            val parts = mutableListOf<String>()
            if ((activeLayerMask and 0x4) != 0) parts.add("Y")
            if ((activeLayerMask and 0x2) != 0) parts.add("M")
            if ((activeLayerMask and 0x1) != 0) parts.add("C")
            return if (parts.isEmpty()) "Tri-Pack" else parts.joinToString("/")
        }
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
    val avgTileMs: Float = 0f,
    val maxTileMs: Float = 0f,
    val totalUniqueCrystals: Long = 0L,
    val evaluatedCrystals: Long = 0L,
    val pass3CacheHit: Boolean = false,
    val gpuName: String = "",
    val cropWidth: Int = 0,
    val cropHeight: Int = 0,
    val workWidth: Int = 0,
    val workHeight: Int = 0,
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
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
 * Exact v3.1 4-item bottom nav bar order:
 * Physics -> Stocks & Optics -> Color & Light -> Microscope
 */
enum class DarkroomToolTab(val label: String) {
    PHYSICS("Physics"),
    STOCKS_OPTICS("Stocks & Optics"),
    COLOR_LIGHT("Color & Light"),
    MICROSCOPE("Microscope")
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
    val zoomScale: Float = 1.0f,
    val panNormX: Float = 0.5f,
    val panNormY: Float = 0.5f,
    val cropFactor: Float = 1.0f,
    val mcSeed: Int = 1337,
    val heicBitDepthMode: HeicBitDepthMode = HeicBitDepthMode.GALLERY_ZOOM_8BIT_P3,
    val lensProfileId: Int = LensProfile.NATIVE_OFF.id,
    val autoPairLens: Boolean = false,
    val opticalStopF: Float = 2.0f,
    val aspectRatioMode: Int = AspectRatioPreset.NATIVE_4_3.id,
    val pushPullStops: Float = 0.0f,
    val bleachBypass: Float = 0.0f
) {
    val isNegativePreview: Boolean
        get() = xrayStage == XRayStage.PASS3_EMULSION_DENSITY

    val aspectRatioPreset: AspectRatioPreset
        get() = AspectRatioPreset.fromId(aspectRatioMode)

    val resolvedLensProfile: LensProfile
        get() = if (autoPairLens) {
            AgxNativeBridge.getAutoPairedLensForStock(stock.id)
        } else {
            LensProfile.fromId(lensProfileId)
        }

    fun withClampedValues(): DarkroomControlsState {
        val lens = resolvedLensProfile
        val minStop = if (lens == LensProfile.NATIVE_OFF) 1.4f else lens.minFNumber
        return copy(
            exposureEv = exposureEv.coerceIn(-3.0f, 3.0f),
            halationStrength = halationStrength.coerceIn(0.0f, 2.0f),
            grainStrength = grainStrength.coerceIn(0.0f, 2.0f),
            tempShiftK = tempShiftK.coerceIn(-2500.0f, 2500.0f),
            tintShift = tintShift.coerceIn(-1.0f, 1.0f),
            enlargerC = enlargerC.coerceIn(-1.0f, 1.0f),
            enlargerM = enlargerM.coerceIn(-1.0f, 1.0f),
            enlargerY = enlargerY.coerceIn(-1.0f, 1.0f),
            splitPosition = splitPosition.coerceIn(0.05f, 0.95f),
            zoomScale = zoomScale.coerceIn(1.0f, 4.0f),
            panNormX = panNormX.coerceIn(0.0f, 1.0f),
            panNormY = panNormY.coerceIn(0.0f, 1.0f),
            cropFactor = cropFactor.coerceIn(1.0f, 4.0f),
            lensProfileId = LensProfile.fromId(lensProfileId).id,
            opticalStopF = opticalStopF.coerceIn(minStop, 8.0f),
            aspectRatioMode = AspectRatioPreset.fromId(aspectRatioMode).id,
            pushPullStops = pushPullStops.coerceIn(-2.0f, 3.0f),
            bleachBypass = bleachBypass.coerceIn(0.0f, 1.0f)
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
            bleachBypass = c.bleachBypass
        ).clamped()
    }

    fun toRenderRequest(
        emulsionOverride: EmulsionMode? = null,
        xrayOverride: XRayStage? = null,
        outputTarget: OutputTarget = OutputTarget.DISPLAY_RGBA8,
        renderScale: RenderScale = RenderScale.PROXY_2MP,
        roi: RoiRect = RoiRect(),
        previewMaxLongEdge: Int = 0
    ): DarkroomRenderRequest {
        val c = withClampedValues()
        val effectiveLens = c.resolvedLensProfile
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
            bleachBypass = c.bleachBypass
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
                bleachBypass = c.bleachBypass
            ).withClampedValues()
        }
    }
}

object DarkroomMath {
    fun formatCrystalCount(count: Long): String = when {
        count >= 1_000_000_000L -> "%.2fB".format(count / 1_000_000_000.0)
        count >= 1_000_000L -> "%.1fM".format(count / 1_000_000.0)
        count >= 1_000L -> "%.0fK".format(count / 1_000.0)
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
            AspectRatioPreset.RATIO_3_2.id, AspectRatioPreset.RATIO_16_9.id -> {
                val targetRatio = if (aspectRatioMode == AspectRatioPreset.RATIO_3_2.id) 3.0 / 2.0 else 16.0 / 9.0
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

    fun computeWorkingDimensions(
        fullWidth: Int,
        fullHeight: Int,
        renderScale: RenderScale,
        roi: RoiRect
    ): Pair<Int, Int> {
        if (fullWidth <= 0 || fullHeight <= 0) return 0 to 0
        return when (renderScale) {
            RenderScale.PROXY_2MP -> {
                val targetPixels = 2_000_000.0
                val curPixels = fullWidth.toDouble() * fullHeight.toDouble()
                if (curPixels > targetPixels) {
                    val scale = kotlin.math.sqrt(targetPixels / curPixels)
                    val w = maxOf(2, kotlin.math.round(fullWidth * scale).toInt() and 1.inv())
                    val h = maxOf(2, kotlin.math.round(fullHeight * scale).toInt() and 1.inv())
                    w to h
                } else {
                    fullWidth to fullHeight
                }
            }
            RenderScale.ROI_TILE_1TO1 -> {
                val rw = (if (roi.width > 0) roi.width else minOf(1024, fullWidth)).coerceIn(16, fullWidth)
                val rh = (if (roi.height > 0) roi.height else minOf(1024, fullHeight)).coerceIn(16, fullHeight)
                rw to rh
            }
            RenderScale.FULL_RES -> fullWidth to fullHeight
        }
    }

    fun transformTileOverlayForOrientation(
        tileX: Int,
        tileY: Int,
        tileW: Int,
        tileH: Int,
        workW: Int,
        workH: Int,
        orientation: Int,
        completedTiles: Int,
        totalTiles: Int,
        lastTileMs: Float
    ): ActiveTileOverlay {
        val ox: Int
        val oy: Int
        val ow: Int
        val oh: Int
        val fw: Int
        val fh: Int
        when (orientation) {
            6 -> {
                ox = workH - (tileY + tileH)
                oy = tileX
                ow = tileH
                oh = tileW
                fw = workH
                fh = workW
            }
            8 -> {
                ox = tileY
                oy = workW - (tileX + tileW)
                ow = tileH
                oh = tileW
                fw = workH
                fh = workW
            }
            3 -> {
                ox = workW - (tileX + tileW)
                oy = workH - (tileY + tileH)
                ow = tileW
                oh = tileH
                fw = workW
                fh = workH
            }
            2 -> {
                ox = workW - (tileX + tileW)
                oy = tileY
                ow = tileW
                oh = tileH
                fw = workW
                fh = workH
            }
            4 -> {
                ox = tileX
                oy = workH - (tileY + tileH)
                ow = tileW
                oh = tileH
                fw = workW
                fh = workH
            }
            else -> {
                ox = tileX
                oy = tileY
                ow = tileW
                oh = tileH
                fw = workW
                fh = workH
            }
        }
        return ActiveTileOverlay(
            tileX = ox.coerceAtLeast(0),
            tileY = oy.coerceAtLeast(0),
            tileW = ow.coerceAtLeast(1),
            tileH = oh.coerceAtLeast(1),
            frameWidth = fw.coerceAtLeast(1),
            frameHeight = fh.coerceAtLeast(1),
            completedTiles = completedTiles,
            totalTiles = totalTiles,
            lastTileMs = lastTileMs
        )
    }

    fun computeRoiRect(
        fullWidth: Int,
        fullHeight: Int,
        zoomScale: Float,
        panNormX: Float,
        panNormY: Float,
        maxTileEdge: Int = 1024
    ): RoiRect {
        if (fullWidth <= 0 || fullHeight <= 0) return RoiRect()
        val z = zoomScale.coerceAtLeast(1.0f)
        val roiW = (fullWidth / z).toInt().coerceIn(256, minOf(fullWidth, maxTileEdge))
        val roiH = (fullHeight / z).toInt().coerceIn(256, minOf(fullHeight, maxTileEdge))
        val cx = (panNormX.coerceIn(0f, 1f) * fullWidth).toInt()
        val cy = (panNormY.coerceIn(0f, 1f) * fullHeight).toInt()
        val x = (cx - roiW / 2).coerceIn(0, (fullWidth - roiW).coerceAtLeast(0))
        val y = (cy - roiH / 2).coerceIn(0, (fullHeight - roiH).coerceAtLeast(0))
        return RoiRect(x = x, y = y, width = roiW, height = roiH)
    }

    fun summarizeTileTimings(samples: List<TileTimingSample>): Pair<Float, Float> {
        if (samples.isEmpty()) return 0f to 0f
        var sum = 0f
        var maxV = 0f
        for (s in samples) {
            sum += s.gpuDurationMs
            if (s.gpuDurationMs > maxV) maxV = s.gpuDurationMs
        }
        return (sum / samples.size) to maxV
    }
}
