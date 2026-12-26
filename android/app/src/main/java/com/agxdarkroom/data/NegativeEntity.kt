package com.agxdarkroom.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.OutputTarget
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage

/**
 * Full per-negative Darkroom edit recipe persisted in Room DB v8.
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
    val blackPoint: Float = 0.0f,
    val dateStampMode: Int = DateStampMode.OFF.id,
    val dateStampFormat: Int = DateStampFormat.YY_MM_DD.id,
    val dateStampCustomYear: Int = DarkroomRenderRequest.DEFAULT_DATE_STAMP_YEAR,
    // v0.2.0 (Room v10) Persisted Darkroom geometry & artistic vignette
    val rotateQuarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    val straightenDegrees: Float = 0.0f,
    val cropLeft: Float = 0.0f,
    val cropTop: Float = 0.0f,
    val cropRight: Float = 1.0f,
    val cropBottom: Float = 1.0f,
    val vignetteStrength: Float = 0.0f
) {
    fun clamped(): NegativeRecipe {
        val resolvedLens = LensProfile.fromId(lensProfileId)
        val safeCropL = cropLeft.coerceIn(0.0f, 0.85f)
        val safeCropT = cropTop.coerceIn(0.0f, 0.85f)
        val safeCropR = cropRight.coerceIn((safeCropL + 0.15f).coerceAtMost(1.0f), 1.0f)
        val safeCropB = cropBottom.coerceIn((safeCropT + 0.15f).coerceAtMost(1.0f), 1.0f)
        return copy(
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
            lensProfileId = resolvedLens.id,
            opticalStopF = resolvedLens.clampStop(opticalStopF),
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
            flipHorizontal = flipHorizontal,
            straightenDegrees = straightenDegrees.coerceIn(-45.0f, 45.0f),
            cropLeft = safeCropL,
            cropTop = safeCropT,
            cropRight = safeCropR,
            cropBottom = safeCropB,
            vignetteStrength = vignetteStrength.coerceIn(0.0f, 1.0f)
        )
    }

    fun toRenderRequest(
        emulsionOverride: EmulsionMode? = null,
        xrayStage: XRayStage = XRayStage.FINAL,
        outputTarget: OutputTarget = OutputTarget.DISPLAY_RGBA8,
        renderScale: RenderScale = RenderScale.PROXY_2MP,
        previewMaxLongEdge: Int = 0,
        captureDate: NegativeMetadataResolver.CalendarDate? = null,
        exifOrientation: Int = 1
    ): DarkroomRenderRequest {
        val c = clamped()
        val wb = WbMode.fromId(c.wbMode)
        val em = emulsionOverride ?: EmulsionMode.fromId(c.emulsionMode)
        val assisted = wb == WbMode.ASSISTED_STOCK_NATIVE
        val resolvedDate = if (captureDate != null) {
            NegativeMetadataResolver.resolveDateStampFields(
                mode = c.dateStampMode,
                format = c.dateStampFormat,
                customYear = c.dateStampCustomYear,
                captureDate = captureDate,
                exifOrientation = exifOrientation
            )
        } else {
            NegativeMetadataResolver.ResolvedDateStamp(
                mode = c.dateStampMode,
                format = c.dateStampFormat,
                year = c.dateStampCustomYear,
                month = 1,
                day = 1,
                rotationDeg = AgxPipelineManager.exifOrientationToRotationDeg(exifOrientation)
            )
        }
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
            blackPoint = c.blackPoint,
            dateStampMode = resolvedDate.mode,
            dateStampFormat = resolvedDate.format,
            dateStampYear = resolvedDate.year,
            dateStampMonth = resolvedDate.month,
            dateStampDay = resolvedDate.day,
            dateStampRotationDeg = resolvedDate.rotationDeg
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
    val blackPoint: Float = 0.0f,
    // v0.1.2 (Room v8) Physical Quartz Date Stamp recipe (0=Off, 1=Capture Date, 2=Retro Custom Year)
    val dateStampMode: Int = 0,
    val dateStampFormat: Int = 0,
    val dateStampCustomYear: Int = 1998,
    // v0.2.0 (Room v9) Soft-delete timestamp for Recycle Bin (null = active in Film Roll)
    val deletedAtMs: Long? = null,
    // v0.2.0 (Room v10) Persisted Darkroom geometry & artistic vignette
    val rotateQuarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    val straightenDegrees: Float = 0.0f,
    val cropLeft: Float = 0.0f,
    val cropTop: Float = 0.0f,
    val cropRight: Float = 1.0f,
    val cropBottom: Float = 1.0f,
    val vignetteStrength: Float = 0.0f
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
        blackPoint = blackPoint,
        dateStampMode = dateStampMode,
        dateStampFormat = dateStampFormat,
        dateStampCustomYear = dateStampCustomYear,
        rotateQuarterTurns = rotateQuarterTurns,
        flipHorizontal = flipHorizontal,
        straightenDegrees = straightenDegrees,
        cropLeft = cropLeft,
        cropTop = cropTop,
        cropRight = cropRight,
        cropBottom = cropBottom,
        vignetteStrength = vignetteStrength
    )

    companion object {
        const val STATUS_DEVELOPED = "DEVELOPED"
        const val STATUS_VIRTUAL_ROLL = "VIRTUAL_ROLL"
        const val STATUS_FAILED = "FAILED"
    }
}
