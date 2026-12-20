package com.agxdarkroom.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.OrientationEventListener
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

data class Manual3AConfig(
    val manualExposureEnabled: Boolean = false,
    val shutterTimeNs: Long = 16_666_666L, // 1/60s default
    val analogIso: Int = 200,
    val evCompSteps: Int = 0,              // [-20, 20] in 1/10 EV steps on S23+
    val aeLocked: Boolean = false,
    val awbLocked: Boolean = false,
    val manualFocusEnabled: Boolean = false,
    val focusDistanceDiopters: Float = 0.0f // 0 = infinity, up to minFocusDistance
)

data class RawCaptureResult(
    val dngFile: File,
    val width: Int,
    val height: Int,
    val exposureTimeSec: Float,
    val iso: Int,
    val fNumber: Float,
    val focalLengthMm: Float,
    val exifOrientation: Int = CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_90
)

/**
 * Direct Camera2 API RAW-Only Capture Controller (NO CameraX).
 * Guarantees:
 * - All Camera2 lifecycle ops serialized on bgHandler with monotonic sessionGen (race-free lens switching & backgrounding).
 * - Physical camera ID binding via OutputConfiguration.setPhysicalCameraId() + 1.0x zoom lock.
 * - Mandatory STATISTICS_LENS_SHADING_MAP_MODE_ON on all RAW captures so DngCreator embeds OpcodeList2 GainMaps.
 * - Strict SENSOR_TIMESTAMP pairing of RAW_SENSOR Image + TotalCaptureResult (maxImages=4, eviction >2 or >5s,
 *   onCaptureFailed/onCaptureBufferLost cleanup) so ImageReader never starves.
 * - Automatic portrait & landscape EXIF orientation via OrientationEventListener (with hysteresis).
 */
class Camera2RawController(
    private val context: Context,
    private val onRawCaptured: (RawCaptureResult) -> Unit,
    private val onError: (String) -> Unit,
    private val onPreviewGeometryChanged: (width: Int, height: Int, sensorOrientation: Int) -> Unit = { _, _, _ -> }
) {
    private data class PendingRawImage(val image: Image, val receivedAtMs: Long)
    private data class PendingCaptureMeta(val result: TotalCaptureResult, val receivedAtMs: Long)

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val threadLock = Any()
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var bgExecutor: Executor? = null

    // Monotonic session token incremented on every openLens / closeCamera / release
    private val sessionGen = AtomicLong(0L)

    // Camera2 state mutated ONLY on bgHandler
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var rawImageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var activeLens: VerifiedRawLens? = null
    private var activeCharacteristics: CameraCharacteristics? = null
    private var currentConfig = Manual3AConfig()
    private var activeMeteringRegion: MeteringRectangle? = null

    // Quantized device orientation (0 / 90 / 180 / 270 deg CW from portrait) for EXIF + smooth UI icon rotation
    private val _deviceOrientationDegrees = MutableStateFlow(0)
    val deviceOrientationDegrees: StateFlow<Int> = _deviceOrientationDegrees.asStateFlow()

    private var orientationListener: OrientationEventListener? = null

    // Strict SENSOR_TIMESTAMP pairing maps for RAW_SENSOR Image <-> TotalCaptureResult
    private val pendingImages = ConcurrentHashMap<Long, PendingRawImage>()
    private val pendingResults = ConcurrentHashMap<Long, PendingCaptureMeta>()

    fun startOrientationListener() {
        if (orientationListener != null) return
        val listener = object : OrientationEventListener(context.applicationContext) {
            override fun onOrientationChanged(orientation: Int) {
                updateRawDeviceOrientation(orientation)
            }
        }
        if (listener.canDetectOrientation()) {
            listener.enable()
            orientationListener = listener
        }
    }

    fun stopOrientationListener() {
        orientationListener?.disable()
        orientationListener = null
    }

    fun updateRawDeviceOrientation(rawDegrees: Int) {
        val next = CameraOrientationCalculator.quantizeWithHysteresis(
            rawDegrees = rawDegrees,
            currentQuantized = _deviceOrientationDegrees.value
        )
        if (next != _deviceOrientationDegrees.value) {
            _deviceOrientationDegrees.value = next
        }
    }

    fun startThread() {
        synchronized(threadLock) {
            if (bgThread != null) return
            val t = HandlerThread("AgxCamera2Raw").also { it.start() }
            val h = Handler(t.looper)
            bgThread = t
            bgHandler = h
            bgExecutor = Executor { runnable -> h.post(runnable) }
        }
    }

    private fun postBg(action: () -> Unit) {
        val h = synchronized(threadLock) { bgHandler }
        if (h != null) {
            h.post(action)
        } else {
            action()
        }
    }

    @SuppressLint("MissingPermission")
    fun openLens(lens: VerifiedRawLens, surface: Surface) {
        startThread()
        startOrientationListener()
        val gen = sessionGen.incrementAndGet()
        postBg {
            openLensInternal(gen, lens, surface)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openLensInternal(gen: Long, lens: VerifiedRawLens, surface: Surface) {
        if (gen != sessionGen.get()) return
        closeCameraInternal()
        if (!surface.isValid) {
            onError("Preview surface is no longer valid for lens ${lens.label}")
            return
        }
        activeLens = lens
        previewSurface = surface

        val charId = lens.physicalCameraId ?: lens.logicalCameraId
        val chars = try {
            cameraManager.getCameraCharacteristics(charId)
        } catch (_: Throwable) {
            try {
                cameraManager.getCameraCharacteristics(lens.logicalCameraId)
            } catch (t: Throwable) {
                onError("Unable to read camera characteristics for ${lens.label}: ${t.message}")
                return
            }
        }
        activeCharacteristics = chars
        activeMeteringRegion = null

        // Select an aspect-matched 4:3 preview size supported by this exact sensor
        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val previewSizes = streamMap?.getOutputSizes(android.graphics.SurfaceTexture::class.java)
            ?.map { it.width to it.height }
            ?: emptyList()
        val (prevW, prevH) = CameraCoordinateMapper.choosePreviewSize(
            availableSizes = previewSizes,
            rawWidth = lens.rawMaxWidth,
            rawHeight = lens.rawMaxHeight
        )
        onPreviewGeometryChanged(prevW, prevH, lens.sensorOrientation)

        try {
            cameraManager.openCamera(
                lens.logicalCameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (gen != sessionGen.get() || !surface.isValid) {
                            try {
                                camera.close()
                            } catch (_: Throwable) {
                            }
                            return
                        }
                        cameraDevice = camera
                        createCaptureSession(gen, camera, lens, surface)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        try {
                            camera.close()
                        } catch (_: Throwable) {
                        }
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        try {
                            camera.close()
                        } catch (_: Throwable) {
                        }
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                        if (gen == sessionGen.get()) {
                            onError("Camera2 device error ($error) on lens ${lens.label}")
                        }
                    }
                },
                bgHandler
            )
        } catch (t: Throwable) {
            onError("Failed to open Camera2 lens ${lens.label}: ${t.message}")
        }
    }

    private fun createCaptureSession(
        gen: Long,
        camera: CameraDevice,
        lens: VerifiedRawLens,
        surface: Surface
    ) {
        if (gen != sessionGen.get() || !surface.isValid) return
        val rawW = lens.rawMaxWidth.coerceAtLeast(640)
        val rawH = lens.rawMaxHeight.coerceAtLeast(480)
        val reader = ImageReader.newInstance(rawW, rawH, ImageFormat.RAW_SENSOR, MAX_RAW_READER_IMAGES)
        reader.setOnImageAvailableListener({ r ->
            val img = try {
                r.acquireNextImage()
            } catch (t: Throwable) {
                Log.w(TAG, "acquireNextImage failed: ${t.message}")
                null
            } ?: return@setOnImageAvailableListener

            if (gen != sessionGen.get()) {
                img.close()
                return@setOnImageAvailableListener
            }

            val ts = img.timestamp
            val matched = pendingResults.remove(ts)
            if (matched != null) {
                writePairedDng(img, matched.result)
            } else {
                pendingImages[ts] = PendingRawImage(img, SystemClock.elapsedRealtime())
                trimStalePendingBuffers()
            }
        }, bgHandler)
        rawImageReader = reader

        val previewConfig = OutputConfiguration(surface)
        val rawConfig = OutputConfiguration(reader.surface)
        // Bind explicit physical camera ID so multi-camera HAL never silently switches lenses
        if (lens.physicalCameraId != null) {
            try {
                previewConfig.setPhysicalCameraId(lens.physicalCameraId)
                rawConfig.setPhysicalCameraId(lens.physicalCameraId)
            } catch (t: Throwable) {
                Log.w(TAG, "setPhysicalCameraId fallback to logical zoom=1.0x: ${t.message}")
            }
        }

        val sessionConfig = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(previewConfig, rawConfig),
            bgExecutor ?: Executor { it.run() },
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (gen != sessionGen.get()) {
                        try {
                            session.close()
                        } catch (_: Throwable) {
                        }
                        return
                    }
                    captureSession = session
                    startRepeatingPreview()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (gen == sessionGen.get()) {
                        onError("Camera2 RAW session configuration failed for ${lens.label}")
                    }
                }
            }
        )

        try {
            camera.createCaptureSession(sessionConfig)
        } catch (t: Throwable) {
            onError("createCaptureSession failed: ${t.message}")
        }
    }

    fun updateManual3A(config: Manual3AConfig) {
        postBg {
            if (config.manualFocusEnabled && !currentConfig.manualFocusEnabled) {
                activeMeteringRegion = null
            }
            currentConfig = config
            startRepeatingPreview()
        }
    }

    fun triggerTapToFocusAndMeter(normX: Float, normY: Float) {
        postBg {
            val camera = cameraDevice ?: return@postBg
            val session = captureSession ?: return@postBg
            val surface = previewSurface ?: return@postBg
            val chars = activeCharacteristics ?: return@postBg
            val lens = activeLens ?: return@postBg
            val activeArray: Rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@postBg

            // Unlock AE on tap-to-meter (matching Samsung Camera) so new AE region takes effect immediately
            if (currentConfig.aeLocked) {
                currentConfig = currentConfig.copy(aeLocked = false)
            }

            val sensorNorm = CameraCoordinateMapper.mapViewToSensorNorm(
                normX = normX,
                normY = normY,
                sensorOrientation = lens.sensorOrientation,
                isFrontFacing = lens.facing == LensFacing.FRONT
            )
            val cx = (sensorNorm.x * activeArray.width()).toInt()
            val cy = (sensorNorm.y * activeArray.height()).toInt()
            val halfW = (activeArray.width() * 0.08f).toInt().coerceAtLeast(64)
            val halfH = (activeArray.height() * 0.08f).toInt().coerceAtLeast(64)
            val rect = Rect(
                (cx - halfW).coerceAtLeast(0),
                (cy - halfH).coerceAtLeast(0),
                (cx + halfW).coerceAtMost(activeArray.width()),
                (cy + halfH).coerceAtMost(activeArray.height())
            )
            val region = MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1)
            activeMeteringRegion = region

            val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
            val supportsAfAuto = lens.minFocusDistance > 0f &&
                afModes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)

            try {
                // Update repeating preview so AE/AF regions persist instead of snapping back to center
                startRepeatingPreview()

                val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                builder.addTarget(surface)
                apply3AToRequest(builder, currentConfig.copy(manualFocusEnabled = false, aeLocked = false))
                if (supportsAfAuto) {
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                }
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
                session.capture(builder.build(), null, bgHandler)
            } catch (t: Throwable) {
                Log.w(TAG, "Tap-to-focus failed: ${t.message}")
            }
        }
    }

    private fun startRepeatingPreview() {
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface ?: return
        if (!surface.isValid) return

        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(7, 30))
            apply3AToRequest(builder, currentConfig)
            session.setRepeatingRequest(builder.build(), null, bgHandler)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to update repeating preview", t)
        }
    }

    fun captureRawStill() {
        val gen = sessionGen.get()
        postBg {
            if (gen != sessionGen.get()) return@postBg
            val camera = cameraDevice ?: run {
                onError("Camera is not ready for RAW capture")
                return@postBg
            }
            val session = captureSession ?: run {
                onError("Capture session not ready")
                return@postBg
            }
            val reader = rawImageReader ?: return@postBg

            try {
                val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                builder.addTarget(reader.surface)
                previewSurface?.takeIf { it.isValid }?.let { builder.addTarget(it) }
                apply3AToRequest(builder, currentConfig)
                // MANDATORY invariant: request full radial Lens Shading Map so DngCreator writes OpcodeList2 GainMaps
                builder.set(
                    CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                    CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
                )

                session.capture(
                    builder.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            if (gen != sessionGen.get()) return
                            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                            val matched = pendingImages.remove(ts)
                            if (matched != null) {
                                writePairedDng(matched.image, result)
                            } else {
                                pendingResults[ts] = PendingCaptureMeta(result, SystemClock.elapsedRealtime())
                                trimStalePendingBuffers()
                            }
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure
                        ) {
                            Log.w(TAG, "RAW capture failed (reason=${failure.reason})")
                            trimStalePendingBuffers()
                            if (gen == sessionGen.get()) {
                                onError("RAW capture failed (reason ${failure.reason})")
                            }
                        }

                        override fun onCaptureBufferLost(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            target: Surface,
                            frameNumber: Long
                        ) {
                            Log.w(TAG, "RAW capture buffer lost (frame=$frameNumber)")
                            trimStalePendingBuffers()
                        }
                    },
                    bgHandler
                )
            } catch (t: Throwable) {
                onError("RAW still capture failed: ${t.message}")
            }
        }
    }

    private fun apply3AToRequest(builder: CaptureRequest.Builder, cfg: Manual3AConfig) {
        // Only force logical zoom=1.0x when no explicit physical camera ID is bound
        // (avoids conflicting with setPhysicalCameraId on 0.6x ultrawide).
        if (activeLens?.physicalCameraId == null) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f)
        }
        builder.set(
            CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
            CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
        )

        val lens = activeLens
        val chars = activeCharacteristics
        // Ensure zero hidden post-RAW digital boost and fresh per-shot dynamic black level
        try {
            builder.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
        } catch (_: Throwable) {
        }
        builder.set(CaptureRequest.BLACK_LEVEL_LOCK, false)

        if (cfg.manualExposureEnabled) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            // Cap manual sensitivity to true analog gain ceiling (SENSOR_MAX_ANALOG_SENSITIVITY)
            val analogCeiling = (lens?.maxAnalogIso ?: lens?.isoMax ?: 3200).coerceAtLeast(lens?.isoMin ?: 50)
            val clampedIso = cfg.analogIso.coerceIn(lens?.isoMin ?: 50, analogCeiling)
            val clampedExp = cfg.shutterTimeNs.coerceIn(
                lens?.exposureNsMin ?: 100_000L,
                lens?.exposureNsMax ?: 1_000_000_000L
            )
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, clampedIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExp)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            val clampedEv = cfg.evCompSteps.coerceIn(lens?.evRangeMin ?: -20, lens?.evRangeMax ?: 20)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedEv)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, cfg.aeLocked)
            activeMeteringRegion?.let { region ->
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
            }
        }

        builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AWB_LOCK, cfg.awbLocked)

        val afModes = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val supportsFocusControl = (lens?.minFocusDistance ?: 0f) > 0f &&
            afModes.any { it != CameraMetadata.CONTROL_AF_MODE_OFF }
        if (!supportsFocusControl) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        } else if (cfg.manualFocusEnabled) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            val maxDiopters = lens?.minFocusDistance ?: 10f
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                cfg.focusDistanceDiopters.coerceIn(0f, maxDiopters.coerceAtLeast(0f))
            )
        } else {
            val continuousMode = if (afModes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) {
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            } else {
                CameraMetadata.CONTROL_AF_MODE_AUTO
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, continuousMode)
            activeMeteringRegion?.let { region ->
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            }
        }
    }

    private fun writePairedDng(image: Image, result: TotalCaptureResult) {
        val chars = activeCharacteristics
        if (chars == null) {
            image.close()
            return
        }
        var dngFile: File? = null
        try {
            val negativesDir = File(context.filesDir, "negatives").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val outFile = File(negativesDir, "STRATA_${stamp}.dng")
            dngFile = outFile

            val physId = activeLens?.physicalCameraId
            val captureResultForDng: TotalCaptureResult = if (physId != null) {
                result.physicalCameraTotalResults[physId] ?: result
            } else {
                result
            }

            val sensorOrient = activeLens?.sensorOrientation
                ?: (chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
            val facing = activeLens?.facing ?: LensFacing.BACK
            val exifOrientation = CameraOrientationCalculator.computeExifOrientation(
                sensorOrientation = sensorOrient,
                deviceOrientationDegrees = _deviceOrientationDegrees.value,
                facing = facing
            )

            DngCreator(chars, captureResultForDng).use { creator ->
                creator.setOrientation(exifOrientation)
                creator.setDescription("Strata")
                FileOutputStream(outFile).use { fos ->
                    creator.writeImage(fos, image)
                }
            }

            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
            val fNum = result.get(CaptureResult.LENS_APERTURE) ?: 1.8f
            val focal = result.get(CaptureResult.LENS_FOCAL_LENGTH) ?: (activeLens?.focalLengthMm ?: 0f)

            onRawCaptured(
                RawCaptureResult(
                    dngFile = outFile,
                    width = image.width,
                    height = image.height,
                    exposureTimeSec = expNs / 1_000_000_000.0f,
                    iso = iso,
                    fNumber = fNum,
                    focalLengthMm = focal,
                    exifOrientation = exifOrientation
                )
            )
        } catch (t: Throwable) {
            // Delete partial/corrupt DNG so no broken negative is left on disk
            dngFile?.let { runCatching { if (it.exists()) it.delete() } }
            onError("DngCreator failed: ${t.message}")
        } finally {
            try {
                image.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun trimStalePendingBuffers() {
        val nowMs = SystemClock.elapsedRealtime()
        val staleImages = pendingImages.entries
            .filter { nowMs - it.value.receivedAtMs > PENDING_PAIR_TIMEOUT_MS }
            .map { it.key }
        for (ts in staleImages) {
            pendingImages.remove(ts)?.let {
                try {
                    it.image.close()
                } catch (_: Throwable) {
                }
            }
        }
        while (pendingImages.size > MAX_PENDING_IMAGES) {
            val oldestKey = pendingImages.keys.minOrNull() ?: break
            pendingImages.remove(oldestKey)?.let {
                try {
                    it.image.close()
                } catch (_: Throwable) {
                }
            }
        }

        val staleResults = pendingResults.entries
            .filter { nowMs - it.value.receivedAtMs > PENDING_PAIR_TIMEOUT_MS }
            .map { it.key }
        for (ts in staleResults) {
            pendingResults.remove(ts)
        }
        while (pendingResults.size > MAX_PENDING_RESULTS) {
            val oldestKey = pendingResults.keys.minOrNull() ?: break
            pendingResults.remove(oldestKey)
        }
    }

    fun closeCamera() {
        sessionGen.incrementAndGet()
        postBg {
            closeCameraInternal()
        }
    }

    private fun closeCameraInternal() {
        try {
            captureSession?.close()
        } catch (_: Throwable) {
        }
        captureSession = null
        try {
            cameraDevice?.close()
        } catch (_: Throwable) {
        }
        cameraDevice = null
        pendingImages.values.forEach {
            try {
                it.image.close()
            } catch (_: Throwable) {
            }
        }
        pendingImages.clear()
        pendingResults.clear()
        try {
            rawImageReader?.close()
        } catch (_: Throwable) {
        }
        rawImageReader = null
    }

    fun release() {
        sessionGen.incrementAndGet()
        stopOrientationListener()
        val threadToQuit: HandlerThread?
        val handlerToClose: Handler?
        synchronized(threadLock) {
            threadToQuit = bgThread
            handlerToClose = bgHandler
            bgThread = null
            bgHandler = null
            bgExecutor = null
        }
        if (handlerToClose != null) {
            handlerToClose.post { closeCameraInternal() }
            threadToQuit?.quitSafely()
        } else {
            closeCameraInternal()
        }
    }

    companion object {
        private const val TAG = "Camera2RawController"
        private const val MAX_RAW_READER_IMAGES = 4
        private const val MAX_PENDING_IMAGES = 2 // Strictly < MAX_RAW_READER_IMAGES to prevent starvation
        private const val MAX_PENDING_RESULTS = 6
        private const val PENDING_PAIR_TIMEOUT_MS = 5_000L
    }
}
