package com.agxdarkroom.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage

/**
 * Full per-negative Darkroom edit recipe persisted in Room DB v5.
 */
data class NegativeRecipe(
    val stockId: Int = FilmStock.PORTRA_400.id,
    val wbMode: Int = WbMode.ASSISTED_STOCK_NATIVE.id,
    val exposureEv: Float = 0.0f,
    val halationStrength: Float = 1.0f,
    val grainStrength: Float = 1.0f,
    val tempShiftK: Float = 0.0f,
    val tintShift: Float = 0.0f,
    val enlargerC: Float = 0.0f,
    val enlargerM: Float = 0.0f,
    val enlargerY: Float = 0.0f,
    val cropFactor: Float = 1.0f,
    val emulsionMode: Int = EmulsionMode.HYBRID.id,
    val lensProfileId: Int = LensProfile.NATIVE_OFF.id,
    val opticalStopF: Float = 2.0f,
    val aspectRatioMode: Int = AspectRatioPreset.NATIVE_4_3.id,
    val pushPullStops: Float = 0.0f,
    val bleachBypass: Float = 0.0f,
    val blackPoint: Float = 0.0f
) {
    fun clamped(): NegativeRecipe = copy(
        stockId = FilmStock.fromId(stockId).id,
        wbMode = WbMode.fromId(wbMode).id,
        exposureEv = exposureEv.coerceIn(-3.0f, 3.0f),
        halationStrength = halationStrength.coerceIn(0.0f, 2.0f),
        grainStrength = grainStrength.coerceIn(0.0f, 2.0f),
        tempShiftK = tempShiftK.coerceIn(-2000.0f, 2000.0f),
        tintShift = tintShift.coerceIn(-1.0f, 1.0f),
        enlargerC = enlargerC.coerceIn(-1.0f, 1.0f),
        enlargerM = enlargerM.coerceIn(-1.0f, 1.0f),
        enlargerY = enlargerY.coerceIn(-1.0f, 1.0f),
        cropFactor = cropFactor.coerceIn(1.0f, 4.0f),
        emulsionMode = EmulsionMode.fromId(emulsionMode).id,
        lensProfileId = LensProfile.fromId(lensProfileId).id,
        opticalStopF = opticalStopF.coerceIn(1.4f, 8.0f),
        aspectRatioMode = AspectRatioPreset.fromId(aspectRatioMode).id,
        pushPullStops = pushPullStops.coerceIn(-2.0f, 3.0f),
        bleachBypass = bleachBypass.coerceIn(0.0f, 1.0f),
        blackPoint = blackPoint.coerceIn(-0.5f, 1.0f)
    )

    fun toRenderRequest(
        emulsionOverride: EmulsionMode? = null,
        xrayStage: XRayStage = XRayStage.FINAL,
        outputTarget: OutputTarget = OutputTarget.DISPLAY_RGBA8,
        renderScale: RenderScale = RenderScale.PROXY_2MP,
        previewMaxLongEdge: Int = 0
    ): DarkroomRenderRequest {
        val c = clamped()
        val wb = WbMode.fromId(c.wbMode)
        val em = emulsionOverride ?: EmulsionMode.fromId(c.emulsionMode)
        val assisted = wb == WbMode.ASSISTED_STOCK_NATIVE
        return DarkroomRenderRequest(
            stock = FilmStock.fromId(c.stockId),
            wbMode = wb,
            emulsionMode = em,
            xrayStage = xrayStage,
            outputTarget = outputTarget,
            renderScale = renderScale,
            exposureEv = c.exposureEv,
            halationStrength = c.halationStrength,
            grainStrength = c.grainStrength,
            tempShiftK = if (assisted) c.tempShiftK else 0.0f,
            tintShift = if (assisted) c.tintShift else 0.0f,
            enlargerC = if (assisted) 0.0f else c.enlargerC,
            enlargerM = if (assisted) 0.0f else c.enlargerM,
            enlargerY = if (assisted) 0.0f else c.enlargerY,
            lensProfileId = c.lensProfileId,
            opticalStopF = c.opticalStopF,
            cropFactor = c.cropFactor,
            aspectRatioMode = c.aspectRatioMode,
            previewMaxLongEdge = previewMaxLongEdge.coerceAtLeast(0),
            pushPullStops = c.pushPullStops,
            bleachBypass = c.bleachBypass,
            blackPoint = c.blackPoint
        )
    }
}

@Entity(tableName = "negatives")
data class NegativeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dngPath: String,
    val thumbnailPath: String? = null,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val stockId: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val exposureTimeSec: Float = 0f,
    val iso: Int = 0,
    val fNumber: Float = 0f,
    val focalLengthMm: Float = 0f,
    val cropFactor: Float = 1.0f,
    val fileSizeBytes: Long = 0L,
    val isPinned: Boolean = false,
    val exportedHeicUri: String? = null,
    val autoDevelopStatus: String = STATUS_VIRTUAL_ROLL,
    // v3.0 Full per-negative edit recipe & dual lightbox thumbnails
    val wbMode: Int = 0,
    val exposureEv: Float = 0.0f,
    val halationStrength: Float = 1.0f,
    val grainStrength: Float = 1.0f,
    val tempShiftK: Float = 0.0f,
    val tintShift: Float = 0.0f,
    val enlargerC: Float = 0.0f,
    val enlargerM: Float = 0.0f,
    val enlargerY: Float = 0.0f,
    val emulsionMode: Int = 0,
    val lensProfileId: Int = 0,
    val opticalStopF: Float = 2.0f,
    val negativeThumbPath: String? = null,
    val positiveThumbPath: String? = null,
    // v3.1 (Room v4) Non-destructive aspect ratio mode (0=4:3, 1=3:2, 2=16:9, 3=1:1)
    val aspectRatioMode: Int = 0,
    // v3.2 (Room v5) Lab Photochemistry: Push/Pull (-2..+3 stops) & Bleach Bypass (0..1)
    val pushPullStops: Float = 0.0f,
    val bleachBypass: Float = 0.0f,
    // v3.3 (Room v6) Uncropped 35mm-equivalent base focal length of the capturing lens (0f = legacy/unknown)
    val baseEquivMm: Float = 0.0f,
    // v0.1.1 (Room v7) Pass 4 Print Black Point [-0.5..+1.0] (0.0 = D_min + fog anchored true black)
    val blackPoint: Float = 0.0f
) {
    fun toRecipe(): NegativeRecipe = NegativeRecipe(
        stockId = stockId,
        wbMode = wbMode,
        exposureEv = exposureEv,
        halationStrength = halationStrength,
        grainStrength = grainStrength,
        tempShiftK = tempShiftK,
        tintShift = tintShift,
        enlargerC = enlargerC,
        enlargerM = enlargerM,
        enlargerY = enlargerY,
        cropFactor = cropFactor,
        emulsionMode = emulsionMode,
        lensProfileId = lensProfileId,
        opticalStopF = opticalStopF,
        aspectRatioMode = aspectRatioMode,
        pushPullStops = pushPullStops,
        bleachBypass = bleachBypass,
        blackPoint = blackPoint
    )

    companion object {
        const val STATUS_DEVELOPED = "DEVELOPED"
        const val STATUS_VIRTUAL_ROLL = "VIRTUAL_ROLL"
        const val STATUS_FAILED = "FAILED"
    }
}
