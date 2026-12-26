package com.agxdarkroom.nativebridge

import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

enum class FilmStock(
    val id: Int,
    val displayName: String,
    val shortName: String,
    val nativeKelvin: Int,
    val iso: Int,
    val isMonochrome: Boolean = false,
    val isSlide: Boolean = false
) {
    PORTRA_400(0, "Kodak Portra 400", "Portra 400", 5500, 400),
    CINESTILL_800T(1, "CineStill 800T", "800T", 3200, 800),
    TRIX_400(2, "Kodak Tri-X 400", "Tri-X 400", 5500, 400, isMonochrome = true),
    VELVIA_50(3, "Fujichrome Velvia 50", "Velvia 50", 5500, 50, isSlide = true),
    GOLD_200(4, "Kodak Gold 200", "Gold 200", 5500, 200),
    SUPERIA_400(5, "Superia X-TRA 400", "Superia 400", 5500, 400);

    companion object {
        fun fromId(id: Int): FilmStock = entries.firstOrNull { it.id == id } ?: PORTRA_400
    }
}

/**
 * Matches agx::DarkroomParams::aspectRatioMode in film-core/include/agx/stock_types.h (0..4).
 * Append-only ordinals: 0=3:4 (Native 4:3), 1=2:3 (3:2), 2=9:16 (16:9), 3=1:1, 4=4:5 (5:4).
 */
enum class AspectRatioPreset(
    val id: Int,
    val label: String,
    val ratioLong: Float,
    val ratioShort: Float,
    val portraitLabel: String
) {
    NATIVE_4_3(0, "4:3", 4f, 3f, "3:4"),
    RATIO_3_2(1, "3:2", 3f, 2f, "2:3"),
    RATIO_16_9(2, "16:9", 16f, 9f, "9:16"),
    RATIO_1_1(3, "1:1", 1f, 1f, "1:1"),
    RATIO_4_5(4, "4:5", 5f, 4f, "4:5");

    val portraitAspect: Float
        get() = ratioShort / ratioLong

    companion object {
        /** Display order for the One UI 9 camera viewfinder aspect ratio popover. */
        val CAMERA_DISPLAY_ORDER: List<AspectRatioPreset> = listOf(
            NATIVE_4_3,
            RATIO_3_2,
            RATIO_16_9,
            RATIO_4_5,
            RATIO_1_1
        )

        fun fromId(id: Int): AspectRatioPreset = entries.firstOrNull { it.id == id } ?: NATIVE_4_3
    }
}

/**
 * Matches agx::optics::LensProfileId in film-core/optics/lens_profiles.h (0..5).
 */
enum class LensProfile(
    val id: Int,
    val displayName: String,
    val shortName: String,
    val patentNumber: String,
    val minFNumber: Float,
    val irisBlades: Int,
    val maxFNumber: Float = 8.0f,
    val isFixedAperture: Boolean = false
) {
    NATIVE_OFF(0, "Native (Off)", "Off", "", 1.4f, 0),
    SUMMILUX_35(1, "Leica Summilux-M 35mm f/1.4", "Summilux 35", "US 2,975,673", 1.4f, 10),
    SUPER_SPEED_35(2, "Zeiss Distagon 35mm T1.3", "Super Speed 35", "US 4,025,169", 1.4f, 3),
    NIKKOR_O_35(3, "Nikkor-O Auto 35mm f/2", "Nikkor-O 35", "US 3,507,558", 2.0f, 7),
    BIOGON_35(4, "Zeiss Biogon 35mm f/2.8", "Biogon 35", "JP 1955-004837 B", 2.8f, 10),
    DISPOSABLE_30(5, "30mm f/10 Plastic Disposable", "30mm f/10", "Plastic Meniscus", 10.0f, 0, maxFNumber = 10.0f, isFixedAperture = true);

    fun clampStop(stopF: Float): Float =
        if (isFixedAperture) minFNumber else stopF.coerceIn(minFNumber, maxOf(maxFNumber, minFNumber))

    companion object {
        const val AUTO_PAIR_PREF_ID = -1
        const val MAX_OPTICAL_STOP_F = 10.0f

        fun fromId(id: Int): LensProfile = entries.firstOrNull { it.id == id } ?: NATIVE_OFF

        /**
         * Resolves a stored lens preference ID (-1 = Auto-Pair, 0 = Native Off, 1..5 = specific optical lens).
         */
        fun resolveForStock(prefLensId: Int, stockId: Int): LensProfile =
            if (prefLensId == AUTO_PAIR_PREF_ID) {
                AgxNativeBridge.getAutoPairedLensForStock(stockId)
            } else {
                fromId(prefLensId)
            }

        /**
         * Pure-Kotlin fallback matching agx::optics::getAutoPairedLensForStock in lens_profiles.cpp
         * when native JNI library is not loaded (e.g. JVM unit tests).
         */
        fun autoPairedFallback(stockId: Int): LensProfile = when (stockId) {
            FilmStock.PORTRA_400.id -> SUMMILUX_35
            FilmStock.CINESTILL_800T.id -> SUPER_SPEED_35
            FilmStock.TRIX_400.id -> NIKKOR_O_35
            FilmStock.VELVIA_50.id -> BIOGON_35
            FilmStock.GOLD_200.id -> NIKKOR_O_35
            FilmStock.SUPERIA_400.id -> DISPOSABLE_30
            else -> NATIVE_OFF
        }
    }
}

/**
 * Matches agx::DateStampMode in film-core/include/agx/stock_types.h (0..2).
 */
enum class DateStampMode(val id: Int, val label: String) {
    OFF(0, "Off"),
    CAPTURE_DATE(1, "Capture Date"),
    RETRO_CUSTOM_YEAR(2, "Retro Year");

    companion object {
        fun fromId(id: Int): DateStampMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * Matches agx::DateStampFormat in film-core/include/agx/stock_types.h (0..2).
 */
enum class DateStampFormat(val id: Int, val label: String, val example: String) {
    YY_MM_DD(0, "'YY MM DD", "'98 12 25"),
    MM_DD_YY(1, "MM DD 'YY", "12 25 '98"),
    DD_MM_YY(2, "DD MM 'YY", "25 12 '98");

    companion object {
        fun fromId(id: Int): DateStampFormat = entries.firstOrNull { it.id == id } ?: YY_MM_DD
    }
}

enum class WbMode(val id: Int) {
    ASSISTED_STOCK_NATIVE(0),
    PURE_ANALOG_ENLARGER(1);

    companion object {
        fun fromId(id: Int): WbMode = entries.firstOrNull { it.id == id } ?: ASSISTED_STOCK_NATIVE
    }
}

enum class EmulsionMode(val id: Int) {
    HYBRID(0),
    MONTE_CARLO(1);

    companion object {
        fun fromId(id: Int): EmulsionMode = entries.firstOrNull { it.id == id } ?: HYBRID
    }
}

enum class XRayStage(val id: Int, val label: String) {
    FINAL(0, "Final Print"),
    PASS1_LINEAR_RAW(1, "Pass 1: Linear RAW"),
    PASS2_HALATION_MAP(2, "Pass 2: Halation"),
    PASS3_EMULSION_DENSITY(3, "Pass 3: Density"),
    PASS1_5_LENS_OPTICS(4, "Pass 1.5: Lens Optics");

    companion object {
        fun fromId(id: Int): XRayStage = entries.firstOrNull { it.id == id } ?: FINAL
    }
}

enum class OutputTarget(val id: Int) {
    DISPLAY_RGBA8(0),
    EXPORT_P010_P3(1),
    EXPORT_SRGB_RGB8(2)
}

enum class RenderScale(val id: Int) {
    PROXY_2MP(0),
    FULL_RES(1),
    ROI_TILE_1TO1(2)
}

enum class GpuPriority(val id: Int) {
    FOREGROUND_DARKROOM(0),
    BACKGROUND_AUTODEVELOP(1)
}

data class RoiRect(
    val x: Int = 0,
    val y: Int = 0,
    val width: Int = 0,
    val height: Int = 0
)

data class DarkroomRenderRequest(
    val stock: FilmStock = FilmStock.PORTRA_400,
    val wbMode: WbMode = WbMode.ASSISTED_STOCK_NATIVE,
    val emulsionMode: EmulsionMode = EmulsionMode.HYBRID,
    val xrayStage: XRayStage = XRayStage.FINAL,
    val outputTarget: OutputTarget = OutputTarget.DISPLAY_RGBA8,
    val renderScale: RenderScale = RenderScale.PROXY_2MP,
    val roi: RoiRect = RoiRect(),
    val exposureEv: Float = 0.0f,
    val halationStrength: Float = 1.0f,
    val grainStrength: Float = 1.0f,
    val tempShiftK: Float = 0.0f,
    val tintShift: Float = 0.0f,
    val enlargerC: Float = 0.0f,
    val enlargerM: Float = 0.0f,
    val enlargerY: Float = 0.0f,
    val mcSeed: Int = 1337,
    val lensProfileId: Int = LensProfile.NATIVE_OFF.id,
    val opticalStopF: Float = 2.0f,
    val cropFactor: Float = 1.0f,
    val aspectRatioMode: Int = AspectRatioPreset.NATIVE_4_3.id,
    val previewMaxLongEdge: Int = 0,
    val pushPullStops: Float = 0.0f,
    val bleachBypass: Float = 0.0f,
    val blackPoint: Float = 0.0f,
    val dateStampMode: Int = DateStampMode.OFF.id,
    val dateStampFormat: Int = DateStampFormat.YY_MM_DD.id,
    val dateStampYear: Int = DEFAULT_DATE_STAMP_YEAR,
    val dateStampMonth: Int = 1,
    val dateStampDay: Int = 1,
    val dateStampRotationDeg: Int = 0
) {
    companion object {
        const val DEFAULT_DATE_STAMP_YEAR = 1998
        const val MIN_DATE_STAMP_YEAR = 1970
        const val MAX_DATE_STAMP_YEAR = 2099
    }
}

data class NativeDngMetadata(
    val ok: Boolean,
    val error: String,
    val width: Int,
    val height: Int,
    val orientation: Int,
    val photometric: Int,
    val compression: Int,
    val samplesPerPixel: Int,
    val gainMapCount: Int,
    val make: String,
    val model: String,
    val exposureTimeSec: Float,
    val iso: Int,
    val fNumber: Float,
    val focalLengthMm: Float,
    val dateTimeOriginal: String = ""
) {
    val isLinearRawJxl: Boolean
        get() = photometric == 34892 && compression == 52546

    val formatLabel: String
        get() = when {
            isLinearRawJxl -> "DNG 1.7 LinearRaw (JXL 16-bit)"
            photometric == 32803 -> "Bayer CFA RAW (16-bit)"
            else -> "DNG (Photometric $photometric)"
        }
}

data class NativeRenderResult(
    val ok: Boolean,
    val error: String,
    val width: Int,
    val height: Int,
    val target: Int,
    val rgba8: ByteArray?,
    val rgb8: ByteArray?,
    val p010Y: ByteArray?,
    val p010UV: ByteArray?,
    val pass1Ms: Float,
    val pass1_5Ms: Float = 0f,
    val pass2Ms: Float,
    val pass3Ms: Float,
    val pass4Ms: Float,
    val totalMs: Float,
    val tilesCompleted: Int,
    val totalUniqueCrystals: Long = 0L,
    val evaluatedCrystals: Long = 0L,
    val pass3CacheHit: Boolean = false,
    val cancelled: Boolean,
    val gpuName: String
)

data class NativeLut3D(
    val size: Int,
    val rgba8: ByteArray?,
    val gpuDurationMs: Float
)

/**
 * Packed 3D emulsion crystal slab sampled via Vulkan Pass 3B microscope_sample.comp.
 * Each crystal occupies [STRIDE_FLOATS] = 8 floats (32 bytes = two vec4 VBO attributes for GLES3):
 *  [0] xUm        (0 .. patchWidthUm)
 *  [1] yUm        (0 .. patchHeightUm)
 *  [2] zUm        (Red 0..3 um, Green 4..7 um, Blue 8..11 um)
 *  [3] radiusUm   (physical silver halide radius in microns)
 *  [4] layerIndex (0=Red/C, 1=Green/M, 2=Blue/Y)
 *  [5] exposedFlag(0=unexposed, 1=exposed, 2=chemical fog)
 *  [6] dyeOpacity (developed dye-cloud opacity [0..1])
 *  [7] stratumIndex (0=Fast, 1=Medium, 2=Slow)
 */
data class MicroscopeSlabData(
    val ok: Boolean,
    val error: String,
    val totalCrystals: Int,
    val exposedCount: Int,
    val physicalTotalCrystals: Long,
    val patchWidthUm: Float,
    val patchHeightUm: Float,
    val centerU: Float,
    val centerV: Float,
    val meanDensityC: Float,
    val meanDensityM: Float,
    val meanDensityY: Float,
    val gpuMs: Float,
    val crystalsPacked: FloatArray
) {
    val crystalCount: Int
        get() = crystalsPacked.size / STRIDE_FLOATS

    fun toDirectFloatBuffer(): FloatBuffer {
        val buf = ByteBuffer.allocateDirect(crystalsPacked.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buf.put(crystalsPacked)
        buf.position(0)
        return buf
    }

    companion object {
        const val STRIDE_FLOATS = 8
        const val STRIDE_BYTES = STRIDE_FLOATS * Float.SIZE_BYTES
        const val OFFSET_X_UM = 0
        const val OFFSET_Y_UM = 1
        const val OFFSET_Z_UM = 2
        const val OFFSET_RADIUS_UM = 3
        const val OFFSET_LAYER_INDEX = 4
        const val OFFSET_EXPOSED_FLAG = 5
        const val OFFSET_DYE_OPACITY = 6
        const val OFFSET_STRATUM_INDEX = 7
    }
}

fun interface NativeTileCallback {
    fun onTileCompleted(
        tileX: Int,
        tileY: Int,
        tileW: Int,
        tileH: Int,
        completedTiles: Int,
        totalTiles: Int,
        gpuDurationMs: Float,
        tileRgba8: ByteArray?
    )
}

/**
 * Low-level JNI callback invoked directly by FilmPipeline::renderProgressive.
 */
fun interface NativeDevelopmentPassCallback {
    fun onDevelopmentPass(
        passIndex: Int,
        totalPasses: Int,
        progress01: Float,
        stageLabel: String,
        activeStratum: Int,
        activeLayerMask: Int,
        gpuMs: Float,
        cumulativeCrystals: Long,
        width: Int,
        height: Int,
        frameRgba8: ByteArray?
    )
}

/**
 * High-level full-frame progressive bath update delivered to Darkroom UI and Film Roll MC exports.
 */
data class DevelopmentPassUpdate(
    val passIndex: Int,
    val totalPasses: Int,
    val progress01: Float,
    val stageLabel: String,
    val activeStratum: Int,
    val activeLayerMask: Int,
    val gpuMs: Float,
    val cumulativeCrystals: Long,
    val width: Int,
    val height: Int,
    val frameRgba8: ByteArray? = null,
    val previewBitmap: Bitmap? = null
)

fun interface DevelopmentPassCallback {
    fun onPassCompleted(update: DevelopmentPassUpdate)
}

object AgxNativeBridge {
    @Volatile
    var isLibraryLoaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("agx_darkroom_jni")
            isLibraryLoaded = true
        } catch (t: UnsatisfiedLinkError) {
            runCatching { android.util.Log.e("AgxNativeBridge", "Failed to load native library agx_darkroom_jni", t) }
            isLibraryLoaded = false
        }
    }

    external fun nativeCreatePipeline(): Long
    external fun nativeDestroyPipeline(handle: Long)
    external fun nativeGetGpuName(handle: Long): String
    external fun nativeGetAutoPairedLensForStock(stockId: Int): Int

    external fun nativeLoadDngFile(handle: Long, filePath: String): NativeDngMetadata
    external fun nativeLoadSyntheticNegative(handle: Long, width: Int, height: Int): NativeDngMetadata

    external fun nativeRender(
        handle: Long,
        stockId: Int,
        wbMode: Int,
        emulsionMode: Int,
        xrayStage: Int,
        outputTarget: Int,
        renderScale: Int,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        exposureEv: Float,
        halationStrength: Float,
        grainStrength: Float,
        tempShiftK: Float,
        tintShift: Float,
        enlargerC: Float,
        enlargerM: Float,
        enlargerY: Float,
        mcSeed: Int,
        lensProfileId: Int,
        opticalStopF: Float,
        cropFactor: Float,
        aspectRatioMode: Int,
        previewMaxLongEdge: Int,
        pushPullStops: Float,
        bleachBypass: Float,
        blackPoint: Float,
        dateStampMode: Int,
        dateStampFormat: Int,
        dateStampYear: Int,
        dateStampMonth: Int,
        dateStampDay: Int,
        dateStampRotationDeg: Int,
        gpuPriority: Int,
        tileCallback: NativeTileCallback?
    ): NativeRenderResult

    external fun nativeRenderProgressive(
        handle: Long,
        stockId: Int,
        wbMode: Int,
        emulsionMode: Int,
        xrayStage: Int,
        outputTarget: Int,
        renderScale: Int,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        exposureEv: Float,
        halationStrength: Float,
        grainStrength: Float,
        tempShiftK: Float,
        tintShift: Float,
        enlargerC: Float,
        enlargerM: Float,
        enlargerY: Float,
        mcSeed: Int,
        lensProfileId: Int,
        opticalStopF: Float,
        cropFactor: Float,
        aspectRatioMode: Int,
        previewMaxLongEdge: Int,
        pushPullStops: Float,
        bleachBypass: Float,
        blackPoint: Float,
        dateStampMode: Int,
        dateStampFormat: Int,
        dateStampYear: Int,
        dateStampMonth: Int,
        dateStampDay: Int,
        dateStampRotationDeg: Int,
        gpuPriority: Int,
        passCallback: NativeDevelopmentPassCallback?
    ): NativeRenderResult

    external fun nativeSampleMicroscopeSlab(
        handle: Long,
        centerU: Float,
        centerV: Float,
        patchWidthUm: Float,
        patchHeightUm: Float,
        stockId: Int,
        wbMode: Int,
        emulsionMode: Int,
        xrayStage: Int,
        outputTarget: Int,
        renderScale: Int,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        exposureEv: Float,
        halationStrength: Float,
        grainStrength: Float,
        tempShiftK: Float,
        tintShift: Float,
        enlargerC: Float,
        enlargerM: Float,
        enlargerY: Float,
        mcSeed: Int,
        lensProfileId: Int,
        opticalStopF: Float,
        cropFactor: Float,
        aspectRatioMode: Int,
        pushPullStops: Float,
        bleachBypass: Float,
        blackPoint: Float,
        dateStampMode: Int,
        dateStampFormat: Int,
        dateStampYear: Int,
        dateStampMonth: Int,
        dateStampDay: Int,
        dateStampRotationDeg: Int
    ): MicroscopeSlabData

    external fun nativeCancelCurrentRender(handle: Long)
    external fun nativeSetForegroundActive(handle: Long, active: Boolean)
    external fun nativeReleaseIdleWorkingMemory(handle: Long)
    external fun nativeBakeViewfinderLut3D(handle: Long, stockId: Int, exposureEv: Float): NativeLut3D

    external fun nativeMuxTiledHeicP3(
        csdAnnexB: ByteArray?,
        tileIdrsAnnexB: Array<ByteArray>,
        tileWidth: Int,
        tileHeight: Int,
        gridCols: Int,
        gridRows: Int,
        outputWidth: Int,
        outputHeight: Int,
        bitDepth: Int,
        orientation: Int,
        make: String,
        model: String,
        stockName: String,
        emulsionMode: String,
        lensProfileName: String,
        pushPullStops: Float,
        imageDescription: String,
        exposureTimeSec: Float,
        fNumber: Float,
        iso: Int,
        focalLengthMm: Float
    ): ByteArray?

    external fun nativeEncodeJpegSrgb(
        rgb8Data: ByteArray,
        width: Int,
        height: Int,
        quality: Int,
        orientation: Int,
        make: String,
        model: String,
        stockName: String,
        emulsionMode: String,
        lensProfileName: String,
        pushPullStops: Float,
        imageDescription: String,
        exposureTimeSec: Float,
        fNumber: Float,
        iso: Int,
        focalLengthMm: Float
    ): ByteArray?

    fun getAutoPairedLensForStock(stockId: Int): LensProfile {
        return if (isLibraryLoaded) {
            LensProfile.fromId(nativeGetAutoPairedLensForStock(stockId))
        } else {
            LensProfile.autoPairedFallback(stockId)
        }
    }
}
