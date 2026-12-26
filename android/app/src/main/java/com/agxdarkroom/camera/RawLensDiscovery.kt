package com.agxdarkroom.camera

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.util.Log
import android.util.Range
import android.util.Size
import java.util.concurrent.Executor
import kotlin.math.sqrt

enum class LensFacing {
    BACK,
    FRONT
}

/**
 * Capability-driven 35mm-equivalent focal length math for cross-device portability
 * (Galaxy S23 / S23+ / S23 Ultra HP2 / S24 / S25 / S26 / Snapdragon 8 Gen 2+ devices).
 *
 * Formula: f_35mm = f * 43.27 / sqrt(sensorW^2 + sensorH^2)
 * where 43.27 mm = sqrt(36^2 + 24^2) is the 35mm full-frame sensor diagonal.
 */
object FocalLengthMath {
    const val FULL_FRAME_35MM_DIAGONAL_MM = 43.27f
    const val MAX_BACK_RAW_EQUIV_35MM = 32.0f
    const val ULTRAWIDE_EQUIV_35MM_THRESHOLD = 19.0f

    fun compute35mmEquivMm(
        focalLengthMm: Float,
        sensorWidthMm: Float,
        sensorHeightMm: Float
    ): Float {
        if (focalLengthMm <= 0f || sensorWidthMm <= 0f || sensorHeightMm <= 0f) return 0f
        val diagMm = sqrt(sensorWidthMm * sensorWidthMm + sensorHeightMm * sensorHeightMm)
        if (diagMm <= 1e-4f) return 0f
        return focalLengthMm * FULL_FRAME_35MM_DIAGONAL_MM / diagMm
    }

    fun compute35mmCropFactor(baseEquiv35mm: Float): Float {
        if (baseEquiv35mm <= 0f) return 35.0f / 23.0f
        return (35.0f / baseEquiv35mm).coerceIn(1.0f, 4.0f)
    }

    fun cropFactorForTargetMm(targetEquivMm: Float, baseEquiv35mm: Float): Float {
        if (baseEquiv35mm <= 0f) return 1.0f
        return (targetEquivMm / baseEquiv35mm).coerceIn(1.0f, 4.0f)
    }
}

data class RawLensCandidate(
    val logicalCameraId: String,
    val physicalCameraId: String?,
    val facing: LensFacing,
    val focalLengthMm: Float,
    val hasRawCapability: Boolean,
    val rawMaxWidth: Int,
    val rawMaxHeight: Int,
    val minFocusDistance: Float = 0f,
    val isoMin: Int = 50,
    val isoMax: Int = 3200,
    val maxAnalogIso: Int = 3200,
    val exposureNsMin: Long = 100_000L,
    val exposureNsMax: Long = 1_000_000_000L,
    val evRangeMin: Int = -20,
    val evRangeMax: Int = 20,
    val evStepNumerator: Int = 1,
    val evStepDenominator: Int = 10,
    val sensorOrientation: Int = 90,
    val sensorPhysicalWidthMm: Float = 0f,
    val sensorPhysicalHeightMm: Float = 0f,
    val hasFlashUnit: Boolean = false,
    val hasPreviewSizes: Boolean = true,
    val sessionConfigSupported: Boolean = true
)

data class VerifiedRawLens(
    val logicalCameraId: String,
    val physicalCameraId: String?,
    val label: String,
    val facing: LensFacing,
    val focalLengthMm: Float,
    val rawMaxWidth: Int,
    val rawMaxHeight: Int,
    val minFocusDistance: Float,
    val isoMin: Int,
    val isoMax: Int,
    val maxAnalogIso: Int,
    val exposureNsMin: Long,
    val exposureNsMax: Long,
    val evRangeMin: Int,
    val evRangeMax: Int,
    val evStepNumerator: Int,
    val evStepDenominator: Int,
    val sensorOrientation: Int,
    val sensorPhysicalWidthMm: Float = 0f,
    val sensorPhysicalHeightMm: Float = 0f,
    val focalLength35mmEquiv: Float = 23.0f,
    val hasFlashUnit: Boolean = false
) {
    val stableKey: String
        get() = "${logicalCameraId}:${physicalCameraId ?: "logical"}"

    val default35mmCropFactor: Float
        get() = if (label == "1x") {
            FocalLengthMath.compute35mmCropFactor(focalLength35mmEquiv)
        } else {
            1.0f
        }
}

/**
 * Pure Kotlin strict RAW-only lens filtering logic (independently unit-testable).
 * Enforces Strata v3.0 capability-driven invariants:
 * - Only lenses reporting REQUEST_AVAILABLE_CAPABILITIES_RAW AND non-empty RAW_SENSOR sizes.
 * - Computes dynamic 35mm-equivalent focal length from SENSOR_INFO_PHYSICAL_SIZE + focalLengthMm
 *   and excludes rear telephoto lenses where f_35mm > 32mm (handles S23+, S23 Ultra HP2 f=6.3mm
 *   1x main, S24/S25/S26, and 1-inch sensors cleanly without model hardcoding).
 */
object RawLensFilter {
    const val MAX_BACK_RAW_EQUIV_35MM = FocalLengthMath.MAX_BACK_RAW_EQUIV_35MM
    const val ULTRAWIDE_EQUIV_35MM_THRESHOLD = FocalLengthMath.ULTRAWIDE_EQUIV_35MM_THRESHOLD

    // Fallback thresholds used ONLY when a HAL or legacy test omits SENSOR_INFO_PHYSICAL_SIZE
    private const val FALLBACK_MAX_BACK_RAW_FOCAL_MM = 5.5f
    private const val FALLBACK_ULTRAWIDE_FOCAL_MM = 3.2f

    fun filterRawLenses(candidates: List<RawLensCandidate>): List<VerifiedRawLens> {
        val rawCapable = candidates.mapNotNull { c ->
            if (!c.hasRawCapability) return@mapNotNull null
            if (c.rawMaxWidth <= 0 || c.rawMaxHeight <= 0) return@mapNotNull null
            if (!c.hasPreviewSizes || !c.sessionConfigSupported) return@mapNotNull null
            val equiv35mm = FocalLengthMath.compute35mmEquivMm(
                focalLengthMm = c.focalLengthMm,
                sensorWidthMm = c.sensorPhysicalWidthMm,
                sensorHeightMm = c.sensorPhysicalHeightMm
            )
            c to equiv35mm
        }

        val eligibleMutable = rawCapable.filter { (c, equiv35mm) ->
            if (c.facing == LensFacing.BACK) {
                if (equiv35mm > 0f) {
                    equiv35mm <= MAX_BACK_RAW_EQUIV_35MM
                } else {
                    c.focalLengthMm <= FALLBACK_MAX_BACK_RAW_FOCAL_MM
                }
            } else {
                true
            }
        }.toMutableList()

        // Multi-vendor fallback (P1 #21): if rear RAW candidates exist (e.g., 35mm main sensor or
        // HAL omitting physical size on 1-inch/108MP sensors) but all exceeded the focal ceiling,
        // retain the widest rear RAW lens (preferring logical "0") so the device isn't left camera-less.
        if (eligibleMutable.none { it.first.facing == LensFacing.BACK }) {
            val rearFallback = rawCapable
                .filter { it.first.facing == LensFacing.BACK }
                .minWithOrNull(
                    compareBy<Pair<RawLensCandidate, Float>>(
                        { if (it.first.logicalCameraId == "0") 0 else 1 },
                        { if (it.second > 0f) it.second else it.first.focalLengthMm }
                    )
                )
            if (rearFallback != null) {
                eligibleMutable.add(rearFallback)
            }
        }
        val eligible = eligibleMutable.toList()

        val labeled = eligible.map { (c, computedEquiv) ->
            val label = when {
                c.facing == LensFacing.FRONT -> "Front"
                computedEquiv > 0f && computedEquiv < ULTRAWIDE_EQUIV_35MM_THRESHOLD -> "0.6x"
                computedEquiv <= 0f && c.focalLengthMm < FALLBACK_ULTRAWIDE_FOCAL_MM -> "0.6x"
                else -> "1x"
            }
            val resolvedEquiv35mm = if (computedEquiv > 0f) {
                computedEquiv
            } else {
                when (label) {
                    "0.6x" -> 13.0f
                    "Front" -> 26.0f
                    else -> 23.0f
                }
            }
            VerifiedRawLens(
                logicalCameraId = c.logicalCameraId,
                physicalCameraId = c.physicalCameraId,
                label = label,
                facing = c.facing,
                focalLengthMm = c.focalLengthMm,
                rawMaxWidth = c.rawMaxWidth,
                rawMaxHeight = c.rawMaxHeight,
                minFocusDistance = c.minFocusDistance,
                isoMin = c.isoMin,
                isoMax = c.isoMax,
                maxAnalogIso = c.maxAnalogIso.coerceIn(c.isoMin, c.isoMax),
                exposureNsMin = c.exposureNsMin,
                exposureNsMax = c.exposureNsMax,
                evRangeMin = c.evRangeMin,
                evRangeMax = c.evRangeMax,
                evStepNumerator = c.evStepNumerator,
                evStepDenominator = c.evStepDenominator,
                sensorOrientation = c.sensorOrientation,
                sensorPhysicalWidthMm = c.sensorPhysicalWidthMm,
                sensorPhysicalHeightMm = c.sensorPhysicalHeightMm,
                focalLength35mmEquiv = resolvedEquiv35mm,
                hasFlashUnit = c.hasFlashUnit
            )
        }

        // Deduplicate by (facing, label), preferring explicit physical camera binding when available
        val bySlot = linkedMapOf<Pair<LensFacing, String>, VerifiedRawLens>()
        for (lens in labeled) {
            val key = lens.facing to lens.label
            val existing = bySlot[key]
            if (existing == null) {
                bySlot[key] = lens
            } else if (existing.physicalCameraId == null && lens.physicalCameraId != null) {
                bySlot[key] = lens
            } else if (lens.rawMaxWidth.toLong() * lens.rawMaxHeight >
                existing.rawMaxWidth.toLong() * existing.rawMaxHeight
            ) {
                bySlot[key] = lens
            }
        }

        // Order predictably: 0.6x, 1x, Front
        val order = mapOf("0.6x" to 0, "1x" to 1, "Front" to 2)
        return bySlot.values.sortedBy { order[it.label] ?: 99 }
    }
}

object RawLensDiscovery {

    fun discoverVerifiedRawLenses(cameraManager: CameraManager): List<VerifiedRawLens> {
        val candidates = mutableListOf<RawLensCandidate>()
        val cameraIds = try {
            cameraManager.cameraIdList
        } catch (_: Throwable) {
            emptyArray()
        }

        for (logicalId in cameraIds) {
            val logicalChars = try {
                cameraManager.getCameraCharacteristics(logicalId)
            } catch (_: Throwable) {
                continue
            }

            val logicalHasFlash = logicalChars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

            val physicalIds = try {
                logicalChars.physicalCameraIds
            } catch (_: Throwable) {
                emptySet()
            }
            if (physicalIds.isNotEmpty()) {
                for (physId in physicalIds) {
                    val physChars = try {
                        cameraManager.getCameraCharacteristics(physId)
                    } catch (_: Throwable) {
                        // Gracefully skip HAL-locked physical lenses
                        continue
                    }
                    try {
                        extractCandidate(cameraManager, logicalId, physId, physChars, logicalHasFlash)?.let(candidates::add)
                    } catch (_: Throwable) {
                        // Gracefully skip malformed or restricted HAL metadata
                    }
                }
            }
            // Also evaluate logical camera itself as candidate (in case physical IDs omit RAW tag)
            try {
                extractCandidate(cameraManager, logicalId, null, logicalChars, logicalHasFlash)?.let(candidates::add)
            } catch (_: Throwable) {
                // Gracefully skip
            }
        }

        val verified = RawLensFilter.filterRawLenses(candidates)
        Log.i(
            TAG,
            "Verified RAW lenses: ${verified.joinToString { "${it.label}(${it.stableKey}, ${"%.0f".format(it.focalLength35mmEquiv)}mm, ${it.rawMaxWidth}x${it.rawMaxHeight})" }}"
        )
        return verified
    }

    private fun extractCandidate(
        cameraManager: CameraManager,
        logicalId: String,
        physicalId: String?,
        chars: CameraCharacteristics,
        logicalHasFlash: Boolean
    ): RawLensCandidate? {
        val lensFacingInt = chars.get(CameraCharacteristics.LENS_FACING) ?: return null
        val facing = when (lensFacingInt) {
            CameraMetadata.LENS_FACING_BACK -> LensFacing.BACK
            CameraMetadata.LENS_FACING_FRONT -> LensFacing.FRONT
            else -> return null
        }

        val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val hasRaw = capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW)

        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val rawSizes: Array<Size> = streamMap?.getOutputSizes(ImageFormat.RAW_SENSOR) ?: emptyArray()
        val largestRaw = rawSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
        val previewSizes: Array<Size> = streamMap?.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
        val hasPreviewSizes = previewSizes.isNotEmpty()

        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val focalMm = focalLengths?.firstOrNull() ?: 0f

        val physicalSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val physW = physicalSize?.width ?: 0f
        val physH = physicalSize?.height ?: 0f

        val isoRange: Range<Int>? = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val maxAnalogIso = chars.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY)
            ?: (isoRange?.upper ?: 3200)
        val expRange: Range<Long>? = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val aeRange: Range<Int>? = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val physicalHasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val hasFlashUnit = FlashRequestResolver.resolveHasFlashUnit(
            facing = facing,
            physicalHasFlash = physicalHasFlash,
            logicalHasFlash = logicalHasFlash
        )

        val rawW = largestRaw?.width ?: 0
        val rawH = largestRaw?.height ?: 0
        val sessionConfigSupported = if (hasRaw && rawW > 0 && rawH > 0 && hasPreviewSizes) {
            probeRawSessionSupportApi35(
                cameraManager = cameraManager,
                logicalId = logicalId,
                physicalId = physicalId,
                previewSizes = previewSizes.map { it.width to it.height },
                rawWidth = rawW,
                rawHeight = rawH
            )
        } else {
            false
        }

        return RawLensCandidate(
            logicalCameraId = logicalId,
            physicalCameraId = physicalId,
            facing = facing,
            focalLengthMm = focalMm,
            hasRawCapability = hasRaw,
            rawMaxWidth = rawW,
            rawMaxHeight = rawH,
            minFocusDistance = minFocus,
            isoMin = isoRange?.lower ?: 50,
            isoMax = isoRange?.upper ?: 3200,
            maxAnalogIso = maxAnalogIso,
            exposureNsMin = expRange?.lower ?: 100_000L,
            exposureNsMax = expRange?.upper ?: 1_000_000_000L,
            evRangeMin = aeRange?.lower ?: -20,
            evRangeMax = aeRange?.upper ?: 20,
            evStepNumerator = aeStep?.numerator ?: 1,
            evStepDenominator = aeStep?.denominator ?: 10,
            sensorOrientation = orientation,
            sensorPhysicalWidthMm = physW,
            sensorPhysicalHeightMm = physH,
            hasFlashUnit = hasFlashUnit,
            hasPreviewSizes = hasPreviewSizes,
            sessionConfigSupported = sessionConfigSupported
        )
    }

    /**
     * Android 15+ (API 35) zero-open session configuration verification:
     * Queries CameraDeviceSetup.isSessionConfigurationSupported() for the exact
     * (SurfaceTexture preview + RAW_SENSOR) combination (with physicalCameraId when bound).
     * Filters out HAL-advertised sub-cameras (e.g. S25 Edge 14mm ultrawide) whose static
     * metadata claims RAW capability but whose HAL rejects concurrent Preview+RAW sessions.
     */
    private fun probeRawSessionSupportApi35(
        cameraManager: CameraManager,
        logicalId: String,
        physicalId: String?,
        previewSizes: List<Pair<Int, Int>>,
        rawWidth: Int,
        rawHeight: Int
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return true
        return try {
            if (!cameraManager.isCameraDeviceSetupSupported(logicalId)) {
                return true
            }
            val setup = cameraManager.getCameraDeviceSetup(logicalId)
            val preferredPreview = CameraCoordinateMapper.choosePreviewSize(
                availableSizes = previewSizes,
                rawWidth = rawWidth,
                rawHeight = rawHeight,
                targetMaxLongEdge = 1920
            )
            val fallbackPreview = CameraCoordinateMapper.choosePreviewSize(
                availableSizes = previewSizes,
                rawWidth = rawWidth,
                rawHeight = rawHeight,
                targetMaxLongEdge = 1440
            )
            // 1280 lower tier strictly as fallback when 1920/1440 aren't supported (P1 #21)
            val lowTierPreview = CameraCoordinateMapper.choosePreviewSize(
                availableSizes = previewSizes,
                rawWidth = rawWidth,
                rawHeight = rawHeight,
                targetMaxLongEdge = 1280
            )
            val sizesToProbe = listOf(preferredPreview, fallbackPreview, lowTierPreview).distinct()
            val noOpCallback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {}
                override fun onConfigureFailed(session: CameraCaptureSession) {}
            }
            val directExecutor = Executor { it.run() }

            val reader = ImageReader.newInstance(rawWidth, rawHeight, ImageFormat.RAW_SENSOR, 1)
            try {
                for ((pw, ph) in sizesToProbe) {
                    val prevCfg = OutputConfiguration(Size(pw, ph), SurfaceTexture::class.java)
                    val rawCfg = OutputConfiguration(reader.surface)
                    if (physicalId != null) {
                        prevCfg.setPhysicalCameraId(physicalId)
                        rawCfg.setPhysicalCameraId(physicalId)
                    }
                    val sessionCfg = SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        listOf(prevCfg, rawCfg),
                        directExecutor,
                        noOpCallback
                    )
                    if (setup.isSessionConfigurationSupported(sessionCfg)) {
                        Log.i(TAG, "CameraDeviceSetup verified RAW session for $logicalId:${physicalId ?: "logical"} (${pw}x${ph} + RAW ${rawWidth}x${rawHeight})")
                        return true
                    }
                }
                Log.w(TAG, "CameraDeviceSetup REJECTED RAW session for $logicalId:${physicalId ?: "logical"} (RAW ${rawWidth}x${rawHeight})")
                false
            } finally {
                try {
                    reader.close()
                } catch (_: Throwable) {
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "CameraDeviceSetup probe skipped for $logicalId:${physicalId ?: "logical"}: ${t.message}")
            true
        }
    }

    private const val TAG = "RawLensDiscovery"
}
