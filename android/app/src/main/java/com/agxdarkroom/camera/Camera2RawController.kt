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
import com.agxdarkroom.data.AtomicFileWriter
import com.agxdarkroom.data.StorageGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class Manual3AConfig(
    val manualExposureEnabled: Boolean = false,
    val shutterTimeNs: Long = 16_666_666L, // 1/60s default
    val analogIso: Int = 200,
    val evCompSteps: Int = 0,              // [-20, 20] in 1/10 EV steps on S23+
    val aeLocked: Boolean = false,
    val awbLocked: Boolean = false,
    val manualFocusEnabled: Boolean = false,
    val focusDistanceDiopters: Float = 0.0f, // 0 = infinity, up to minFocusDistance
    val flashMode: FlashMode = FlashMode.OFF
)

data class RawCaptureResult(
    val dngFile: File,
    val width: Int,
    val height: Int,
    val exposureTimeSec: Float,
    val iso: Int,
    val fNumber: Float,
    val focalLengthMm: Float,
    val exifOrientation: Int = CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_90,
    val baseEquiv35mm: Float = 0f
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
/**
 * Pure Kotlin selector for Camera2 preview FPS ranges (JVM unit-testable without Android framework mocks).
 * Prefers smooth indoor 30fps ranges with upper == 30 and the highest lower bound <= 24
 * (e.g. [24, 30] or [15, 30]) instead of dropping to choppy 7fps indoors.
 */
object PreviewFpsRangeSelector {
    val FALLBACK_FPS_RANGE: Pair<Int, Int> = 7 to 30
    const val TARGET_UPPER_FPS = 30
    const val MAX_PREFERRED_LOWER_FPS = 24

    fun choosePreviewFpsRange(availableRanges: List<Pair<Int, Int>>): Pair<Int, Int> {
        val valid = availableRanges.filter { (lo, hi) -> lo > 0 && hi >= lo }
        if (valid.isEmpty()) return FALLBACK_FPS_RANGE

        val upper30 = valid.filter { (_, hi) -> hi == TARGET_UPPER_FPS }
        if (upper30.isNotEmpty()) {
            val flexibleLower = upper30.filter { (lo, _) -> lo <= MAX_PREFERRED_LOWER_FPS }
            if (flexibleLower.isNotEmpty()) {
                return flexibleLower.maxBy { (lo, _) -> lo }
            }
            return upper30.minBy { (lo, _) -> lo }
        }

        val smoothCandidates = valid.filter { (_, hi) -> hi >= MAX_PREFERRED_LOWER_FPS }
        if (smoothCandidates.isNotEmpty()) {
            return smoothCandidates.minWith(
                compareBy<Pair<Int, Int>> { (_, hi) -> kotlin.math.abs(hi - TARGET_UPPER_FPS) }
                    .thenBy { (lo, _) -> if (lo <= MAX_PREFERRED_LOWER_FPS) 0 else 1 }
                    .thenByDescending { (lo, _) -> if (lo <= MAX_PREFERRED_LOWER_FPS) lo else -lo }
            )
        }

        return FALLBACK_FPS_RANGE
    }
}

/**
 * Pure Kotlin selector for preview-only Camera2 ISP post-processing modes.
 * Disables aggressive ISP edge sharpening (EDGE_MODE_OFF) so the 33^3 live viewfinder LUT
 * does not amplify sharpening halos, and enables fast preview noise reduction
 * (NOISE_REDUCTION_MODE_FAST) without stalling concurrent 30fps RAW_SENSOR sessions.
 * Strictly for TEMPLATE_PREVIEW requests — never applied to RAW still capture requests.
 */
object PreviewIspModeSelector {
    fun chooseEdgeMode(availableEdgeModes: IntArray): Int? =
        if (availableEdgeModes.contains(CameraMetadata.EDGE_MODE_OFF)) {
            CameraMetadata.EDGE_MODE_OFF
        } else {
            null
        }

    fun chooseNoiseReductionMode(availableNrModes: IntArray): Int? =
        if (availableNrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST)) {
            CameraMetadata.NOISE_REDUCTION_MODE_FAST
        } else {
            null
        }
}

class Camera2RawController(
    private val context: Context,
    private val onRawCaptured: (RawCaptureResult) -> Unit,
    private val onError: (String) -> Unit,
    private val onPreviewGeometryChanged: (width: Int, height: Int, sensorOrientation: Int) -> Unit = { _, _, _ -> },
    private val onManualFocusClearedByTap: (() -> Unit)? = null,
    private val onLensUnsupported: ((VerifiedRawLens, String) -> Unit)? = null,
    private val onPermissionLost: (() -> Unit)? = null
) {
    private data class PendingRawImage(val image: Image, val receivedAtMs: Long)
    private data class PendingCaptureMeta(val result: TotalCaptureResult, val receivedAtMs: Long)

    // Hold applicationContext only so bgHandler callbacks can never leak an Activity (P2 #28)
    private val appContext: Context = context.applicationContext
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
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
    private var isOpeningCamera: Boolean = false
    private var pendingOpenRequest: Triple<Long, VerifiedRawLens, Surface>? = null
    private var activeCharacteristics: CameraCharacteristics? = null
    private var activeAvailableAeModes: IntArray = intArrayOf(
        CameraMetadata.CONTROL_AE_MODE_OFF,
        CameraMetadata.CONTROL_AE_MODE_ON
    )
    private var activePreviewEdgeMode: Int? = null
    private var activePreviewNoiseReductionMode: Int? = null
    private var currentConfig = Manual3AConfig()
    private var activeMeteringRegion: MeteringRectangle? = null
    private var activePreviewFpsRange: Range<Int> = Range(
        PreviewFpsRangeSelector.FALLBACK_FPS_RANGE.first,
        PreviewFpsRangeSelector.FALLBACK_FPS_RANGE.second
    )

    // Tap-to-focus state (mutated ONLY on bgHandler)
    private var tapFocusActive: Boolean = false
    private var pendingAfResetRunnable: Runnable? = null

    // First-frame watchdog for detecting HAL-stalled secondary lenses (e.g. S25 Edge 14mm UW)
    private var firstFrameReceivedForSession: Boolean = false
    private var pendingFirstFrameWatchdogRunnable: Runnable? = null

    // Camera2 Flash / Precapture state machine (mutated ONLY on bgHandler)
    private val flashStateMachine = FlashStateMachine()
    private var pendingFlashTimerRunnable: Runnable? = null

    // Synchronous shutter gate + 250ms cooldown prevents rapid-tap/dual-volume capture stacking (P1 #19)
    private val captureGate = AtomicBoolean(false)
    @Volatile
    private var lastCaptureFinishedElapsedMs: Long = 0L

    private val _isCaptureInProgress = MutableStateFlow(false)
    val isCaptureInProgress: StateFlow<Boolean> = _isCaptureInProgress.asStateFlow()

    private val _isFlashPrecaptureActive = MutableStateFlow(false)
    val isFlashPrecaptureActive: StateFlow<Boolean> = _isFlashPrecaptureActive.asStateFlow()

    // Quantized device orientation (0 / 90 / 180 / 270 deg CW from portrait) for EXIF + smooth UI icon rotation
    private val _deviceOrientationDegrees = MutableStateFlow(0)
    val deviceOrientationDegrees: StateFlow<Int> = _deviceOrientationDegrees.asStateFlow()

    private var orientationListener: OrientationEventListener? = null

    // Strict SENSOR_TIMESTAMP pairing maps for RAW_SENSOR Image <-> TotalCaptureResult
    private val pendingImages = ConcurrentHashMap<Long, PendingRawImage>()
    private val pendingResults = ConcurrentHashMap<Long, PendingCaptureMeta>()
    // Timestamps of un-flashed manual FLASH_MODE_SINGLE frames to drop & close without emitting a DNG
    private val discardedImageTimestamps = ConcurrentHashMap<Long, Long>()

    fun startOrientationListener() {
        synchronized(threadLock) {
            if (isReleased || orientationListener != null) return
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
    }

    fun stopOrientationListener() {
        synchronized(threadLock) {
            orientationListener?.disable()
            orientationListener = null
        }
    }

    @Volatile
    private var isReleased: Boolean = false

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
            if (isReleased || bgThread != null) return
            val t = HandlerThread("AgxCamera2Raw").also { it.start() }
            val h = Handler(t.looper)
            bgThread = t
            bgHandler = h
            bgExecutor = Executor { runnable -> h.post(runnable) }
        }
    }

    private fun postBg(action: () -> Unit) {
        val h = synchronized(threadLock) {
            if (isReleased) null else bgHandler
        }
        if (h != null) {
            h.post(action)
        } else if (!isReleased) {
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
        // If a prior Camera2RawController is finishing async close on its own bg thread, wait
        // strictly here on OUR background thread (never UI thread!) so openCamera never races HAL.
        pendingCloseLatch.get()?.let { latch ->
            try {
                latch.await(2_000L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        if (gen != sessionGen.get()) return
        if (isOpeningCamera) {
            // Serialize overlapping openCamera() calls on bgHandler: coalesce latest request
            pendingOpenRequest = Triple(gen, lens, surface)
            return
        }
        pendingOpenRequest = null
        closeCameraInternal(resetForLensSwitch = true)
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
        // For rear multi-camera sub-lenses (e.g. S23+ 0.6x/1x on logical camera "0"),
        // capture requests target the logical CameraDevice, so union physical & logical AE modes.
        val physAeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: IntArray(0)
        val logicalAeModes = if (lens.facing == LensFacing.BACK && lens.physicalCameraId != null) {
            try {
                cameraManager.getCameraCharacteristics(lens.logicalCameraId)
                    .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: IntArray(0)
            } catch (_: Throwable) {
                IntArray(0)
            }
        } else {
            IntArray(0)
        }
        activeAvailableAeModes = (physAeModes.asList() + logicalAeModes.asList())
            .distinct()
            .toIntArray()

        val logicalCharsForPreviewCaps = if (lens.physicalCameraId != null) {
            try {
                cameraManager.getCameraCharacteristics(lens.logicalCameraId)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        val availableEdgeModes = (
            (chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)).asList() +
                (logicalCharsForPreviewCaps?.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)).asList()
            ).distinct().toIntArray()
        val availableNrModes = (
            (chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)).asList() +
                (logicalCharsForPreviewCaps?.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)).asList()
            ).distinct().toIntArray()
        activePreviewEdgeMode = PreviewIspModeSelector.chooseEdgeMode(availableEdgeModes)
        activePreviewNoiseReductionMode = PreviewIspModeSelector.chooseNoiseReductionMode(availableNrModes)
        activeMeteringRegion = null
        tapFocusActive = false

        val physFpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower to it.upper }
            .orEmpty()
        val fpsRanges = physFpsRanges.ifEmpty {
            if (lens.physicalCameraId != null) {
                try {
                    cameraManager.getCameraCharacteristics(lens.logicalCameraId)
                        .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                        ?.map { it.lower to it.upper }
                        .orEmpty()
                } catch (_: Throwable) {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }
        val (fpsMin, fpsMax) = PreviewFpsRangeSelector.choosePreviewFpsRange(fpsRanges)
        activePreviewFpsRange = Range(fpsMin, fpsMax)

        // Select a high-res aspect-matched 4:3 preview size (1920x1440 / 1440x1080) within Camera2
        // concurrent RAW_SENSOR + PREVIEW bandwidth limits to keep ISP NR clean and avoid >2x
        // non-mipmapped samplerExternalOES minification aliasing on 1080p+ OLED viewfinders.
        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val previewSizes = streamMap?.getOutputSizes(android.graphics.SurfaceTexture::class.java)
            ?.map { it.width to it.height }
            ?: emptyList()
        val (prevW, prevH) = CameraCoordinateMapper.choosePreviewSize(
            availableSizes = previewSizes,
            rawWidth = lens.rawMaxWidth,
            rawHeight = lens.rawMaxHeight,
            targetMaxLongEdge = PREFERRED_PREVIEW_MAX_LONG_EDGE
        )
        val fallbackPreviewSize = CameraCoordinateMapper.choosePreviewSize(
            availableSizes = previewSizes,
            rawWidth = lens.rawMaxWidth,
            rawHeight = lens.rawMaxHeight,
            targetMaxLongEdge = FALLBACK_PREVIEW_MAX_LONG_EDGE
        )
        Log.i(
            TAG,
            "Selected preview ${prevW}x${prevH} (fallback=${fallbackPreviewSize.first}x${fallbackPreviewSize.second}, " +
                "RAW=${lens.rawMaxWidth}x${lens.rawMaxHeight}, fps=${fpsMin}..${fpsMax}, " +
                "edgeMode=${activePreviewEdgeMode ?: "default"}, nrMode=${activePreviewNoiseReductionMode ?: "default"}) " +
                "for ${lens.stableKey} (${lens.label})"
        )
        onPreviewGeometryChanged(prevW, prevH, lens.sensorOrientation)

        isOpeningCamera = true
        try {
            cameraManager.openCamera(
                lens.logicalCameraId,
                object : CameraDevice.StateCallback() {
                    private fun drainPendingOpenIfCurrent() {
                        val queued = pendingOpenRequest
                        pendingOpenRequest = null
                        if (queued != null && queued.first == sessionGen.get()) {
                            openLensInternal(queued.first, queued.second, queued.third)
                        }
                    }

                    override fun onOpened(camera: CameraDevice) {
                        isOpeningCamera = false
                        if (gen != sessionGen.get() || !surface.isValid) {
                            try {
                                camera.close()
                            } catch (_: Throwable) {
                            }
                            drainPendingOpenIfCurrent()
                            return
                        }
                        cameraDevice = camera
                        createCaptureSession(gen, camera, lens, surface, prevW to prevH, fallbackPreviewSize)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        isOpeningCamera = false
                        try {
                            camera.close()
                        } catch (_: Throwable) {
                        }
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                        closeCameraInternal(resetForLensSwitch = false)
                        if (gen == sessionGen.get()) {
                            onError("Camera disconnected — reopening when available")
                        } else {
                            drainPendingOpenIfCurrent()
                        }
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        isOpeningCamera = false
                        try {
                            camera.close()
                        } catch (_: Throwable) {
                        }
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                        val isTransientError =
                            error == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE ||
                                error == CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE ||
                                error == CameraDevice.StateCallback.ERROR_CAMERA_DISABLED
                        if (gen == sessionGen.get()) {
                            closeCameraInternal(resetForLensSwitch = false)
                            if (!isTransientError &&
                                !firstFrameReceivedForSession &&
                                lens.label != "1x" &&
                                onLensUnsupported != null
                            ) {
                                onLensUnsupported.invoke(lens, "Camera2 device error ($error) on ${lens.label}")
                            } else {
                                onError("Camera2 device error ($error) on lens ${lens.label}")
                            }
                        } else {
                            drainPendingOpenIfCurrent()
                        }
                    }
                },
                bgHandler
            )
        } catch (se: SecurityException) {
            isOpeningCamera = false
            closeCameraInternal(resetForLensSwitch = false)
            Log.w(TAG, "Camera permission lost while opening lens ${lens.label}: ${se.message}")
            onPermissionLost?.invoke()
        } catch (t: Throwable) {
            isOpeningCamera = false
            closeCameraInternal(resetForLensSwitch = false)
            onError("Failed to open Camera2 lens ${lens.label}: ${t.message}")
        }
    }

    private fun createCaptureSession(
        gen: Long,
        camera: CameraDevice,
        lens: VerifiedRawLens,
        surface: Surface,
        selectedPreviewSize: Pair<Int, Int>,
        fallbackPreviewSize: Pair<Int, Int>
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
            if (discardedImageTimestamps.remove(ts) != null) {
                try {
                    img.close()
                } catch (_: Throwable) {
                }
                return@setOnImageAvailableListener
            }
            val matched = pendingResults.remove(ts)
            if (matched != null) {
                writePairedDng(img, matched.result)
            } else {
                pendingImages[ts] = PendingRawImage(img, SystemClock.elapsedRealtime())
                trimStalePendingBuffers()
            }
        }, bgHandler)
        rawImageReader = reader

        fun buildSessionConfig(): SessionConfiguration {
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
            return SessionConfiguration(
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
                        armFirstFrameWatchdog(gen, lens)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (gen == sessionGen.get()) {
                            if (lens.label != "1x" && onLensUnsupported != null) {
                                closeCameraInternal(resetForLensSwitch = true)
                                onLensUnsupported.invoke(lens, "RAW session unsupported on ${lens.label}")
                            } else {
                                closeCameraInternal(resetForLensSwitch = false)
                                onError("Camera2 RAW session configuration failed for ${lens.label}")
                            }
                        }
                    }
                }
            )
        }

        var sessionConfig = buildSessionConfig()

        // API 29+ pre-check: immediately detect HAL-rejected Preview+RAW combinations without hanging.
        // If >1920p preview isn't supported concurrently with RAW, retry once with mandatory LEVEL_3 <=1920p preview.
        var supported = try {
            camera.isSessionConfigurationSupported(sessionConfig)
        } catch (_: Throwable) {
            true
        }
        if (!supported && fallbackPreviewSize != selectedPreviewSize) {
            Log.i(
                TAG,
                "Retrying ${lens.stableKey} with LEVEL_3 fallback preview ${fallbackPreviewSize.first}x${fallbackPreviewSize.second}"
            )
            onPreviewGeometryChanged(fallbackPreviewSize.first, fallbackPreviewSize.second, lens.sensorOrientation)
            sessionConfig = buildSessionConfig()
            supported = try {
                camera.isSessionConfigurationSupported(sessionConfig)
            } catch (_: Throwable) {
                true
            }
        }
        if (!supported) {
            Log.w(TAG, "isSessionConfigurationSupported=false for ${lens.stableKey} (${lens.label})")
            if (lens.label != "1x" && onLensUnsupported != null) {
                closeCameraInternal(resetForLensSwitch = true)
                onLensUnsupported.invoke(lens, "RAW session unsupported on ${lens.label}")
                return
            }
        }

        try {
            camera.createCaptureSession(sessionConfig)
        } catch (t: Throwable) {
            if (lens.label != "1x" && onLensUnsupported != null) {
                closeCameraInternal(resetForLensSwitch = true)
                onLensUnsupported.invoke(lens, "createCaptureSession failed: ${t.message}")
            } else {
                onError("createCaptureSession failed: ${t.message}")
            }
        }
    }

    fun updateManual3A(config: Manual3AConfig) {
        postBg {
            if (config.manualFocusEnabled && !currentConfig.manualFocusEnabled) {
                cancelPendingAfReset()
                tapFocusActive = false
                activeMeteringRegion = null
            }
            currentConfig = config
            // Defer repeating preview update while flash precapture/torch warmup is active (P2 #28)
            if (!flashStateMachine.isCaptureInProgress) {
                startRepeatingPreview()
            }
        }
    }

    private fun cancelPendingAfReset(handlerOverride: Handler? = null) {
        val runnable = pendingAfResetRunnable ?: return
        pendingAfResetRunnable = null
        (handlerOverride ?: synchronized(threadLock) { bgHandler })?.removeCallbacks(runnable)
    }

    fun triggerTapToFocusAndMeter(normX: Float, normY: Float) {
        postBg {
            if (flashStateMachine.isCaptureInProgress) return@postBg
            val camera = cameraDevice ?: return@postBg
            val session = captureSession ?: return@postBg
            val surface = previewSurface ?: return@postBg
            val chars = activeCharacteristics ?: return@postBg
            val lens = activeLens ?: return@postBg
            val activeArray: Rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@postBg
            val gen = sessionGen.get()

            // Clear AE Lock and Manual Focus on tap so AF/AE always engages on the tapped spot
            val clearedManualFocus = currentConfig.manualFocusEnabled
            if (currentConfig.aeLocked || currentConfig.manualFocusEnabled) {
                currentConfig = currentConfig.copy(aeLocked = false, manualFocusEnabled = false)
            }
            if (clearedManualFocus) {
                onManualFocusClearedByTap?.invoke()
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

            cancelPendingAfReset()

            try {
                if (supportsAfAuto) {
                    // 1. Cancel any earlier active tap-focus scan before starting a new AF_MODE_AUTO trigger
                    if (tapFocusActive) {
                        val cancelBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                        cancelBuilder.addTarget(surface)
                        cancelBuilder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activePreviewFpsRange)
                        applyPreviewIspTuning(cancelBuilder)
                        apply3AToRequest(cancelBuilder, currentConfig)
                        cancelBuilder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                        cancelBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                        cancelBuilder.set(
                            CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                            CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
                        )
                        session.capture(cancelBuilder.build(), null, bgHandler)
                    }

                    // 2. Hold repeating preview in AF_MODE_AUTO + AF_TRIGGER_IDLE so it never cancels the scan
                    tapFocusActive = true
                    startRepeatingPreview()

                    // 3. Fire single-shot AF_TRIGGER_START on the tapped metering region
                    val triggerBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    triggerBuilder.addTarget(surface)
                    triggerBuilder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activePreviewFpsRange)
                    applyPreviewIspTuning(triggerBuilder)
                    apply3AToRequest(triggerBuilder, currentConfig)
                    triggerBuilder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                    triggerBuilder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                    triggerBuilder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
                    triggerBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                    triggerBuilder.set(
                        CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                        CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
                    )
                    session.capture(triggerBuilder.build(), null, bgHandler)

                    // 4. Gracefully return to CONTINUOUS_PICTURE after 4.5s so focus doesn't freeze forever
                    val resetRunnable = Runnable {
                        if (gen != sessionGen.get()) return@Runnable
                        pendingAfResetRunnable = null
                        if (tapFocusActive) {
                            tapFocusActive = false
                            activeMeteringRegion = null
                            if (!flashStateMachine.isCaptureInProgress) {
                                startRepeatingPreview()
                            }
                        }
                    }
                    pendingAfResetRunnable = resetRunnable
                    synchronized(threadLock) { bgHandler }?.postDelayed(resetRunnable, TAP_FOCUS_HOLD_MS)
                } else {
                    tapFocusActive = false
                    startRepeatingPreview()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Tap-to-focus failed: ${t.message}")
            }
        }
    }

    private fun releaseCaptureGate(applyCooldown: Boolean = true) {
        if (applyCooldown) {
            lastCaptureFinishedElapsedMs = SystemClock.elapsedRealtime()
        }
        captureGate.set(false)
        syncFlashStateFlows()
    }

    private fun syncFlashStateFlows() {
        _isCaptureInProgress.value = captureGate.get() || flashStateMachine.isCaptureInProgress
        _isFlashPrecaptureActive.value = flashStateMachine.isFlashPrecaptureActive
    }

    private fun cancelPendingFlashTimers(handlerOverride: Handler? = null) {
        val runnable = pendingFlashTimerRunnable ?: return
        pendingFlashTimerRunnable = null
        (handlerOverride ?: synchronized(threadLock) { bgHandler })?.removeCallbacks(runnable)
    }

    private fun cancelPendingFirstFrameWatchdog(handlerOverride: Handler? = null) {
        val runnable = pendingFirstFrameWatchdogRunnable ?: return
        pendingFirstFrameWatchdogRunnable = null
        (handlerOverride ?: synchronized(threadLock) { bgHandler })?.removeCallbacks(runnable)
    }

    private fun armFirstFrameWatchdog(gen: Long, lens: VerifiedRawLens) {
        cancelPendingFirstFrameWatchdog()
        if (lens.label == "1x" || onLensUnsupported == null) return
        val watchdog = Runnable {
            if (gen != sessionGen.get() || firstFrameReceivedForSession) return@Runnable
            pendingFirstFrameWatchdogRunnable = null
            Log.w(TAG, "First-frame watchdog expired (${FIRST_FRAME_WATCHDOG_MS}ms) on ${lens.stableKey} (${lens.label})")
            closeCameraInternal(resetForLensSwitch = true)
            onLensUnsupported.invoke(lens, "Preview stalled on ${lens.label}")
        }
        pendingFirstFrameWatchdogRunnable = watchdog
        synchronized(threadLock) { bgHandler }?.postDelayed(watchdog, FIRST_FRAME_WATCHDOG_MS)
    }

    private fun createPreviewCaptureCallback(gen: Long): CameraCaptureSession.CaptureCallback {
        return object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureProgressed(
                session: CameraCaptureSession,
                request: CaptureRequest,
                partialResult: CaptureResult
            ) {
                if (gen != sessionGen.get()) return
                if (!firstFrameReceivedForSession) {
                    firstFrameReceivedForSession = true
                    cancelPendingFirstFrameWatchdog()
                }
                val isTrigger = request.get(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER) ==
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START
                handleAePreviewResult(gen, partialResult, isTriggerRequest = isTrigger, isCompleted = false)
            }

            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult
            ) {
                if (gen != sessionGen.get()) return
                if (!firstFrameReceivedForSession) {
                    firstFrameReceivedForSession = true
                    cancelPendingFirstFrameWatchdog()
                }
                val isTrigger = request.get(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER) ==
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START
                handleAePreviewResult(gen, result, isTriggerRequest = isTrigger, isCompleted = true)
            }
        }
    }

    private fun handleAePreviewResult(
        gen: Long,
        result: CaptureResult,
        isTriggerRequest: Boolean,
        isCompleted: Boolean
    ) {
        if (gen != sessionGen.get()) return
        val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
        val resultTrigger = result.get(CaptureResult.CONTROL_AE_PRECAPTURE_TRIGGER)
        val triggerAck = isTriggerRequest ||
            resultTrigger == CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START

        val action = flashStateMachine.onAeResult(
            aeState = aeState,
            triggerAcknowledgedInResult = triggerAck,
            frameNumber = result.frameNumber,
            isCompleted = isCompleted
        )
        syncFlashStateFlows()
        if (action is FlashAction.FireStillCapture) {
            fireRawStillCapture(gen, action)
        }
    }

    private fun applyPreviewIspTuning(builder: CaptureRequest.Builder) {
        activePreviewEdgeMode?.let { mode ->
            builder.set(CaptureRequest.EDGE_MODE, mode)
        }
        activePreviewNoiseReductionMode?.let { mode ->
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, mode)
        }
    }

    private fun startRepeatingPreview() {
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface ?: return
        if (!surface.isValid) return
        val gen = sessionGen.get()

        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activePreviewFpsRange)
            applyPreviewIspTuning(builder)
            apply3AToRequest(builder, currentConfig)
            session.setRepeatingRequest(builder.build(), createPreviewCaptureCallback(gen), bgHandler)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to update repeating preview", t)
        }
    }

    fun captureRawStill() {
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastCaptureFinishedElapsedMs < CAPTURE_COOLDOWN_MS) return
        if (!captureGate.compareAndSet(false, true)) return
        _isCaptureInProgress.value = true
        val gen = sessionGen.get()
        postBg {
            if (gen != sessionGen.get()) {
                releaseCaptureGate(applyCooldown = false)
                return@postBg
            }
            if (cameraDevice == null) {
                releaseCaptureGate(applyCooldown = false)
                onError("Camera is not ready for RAW capture")
                return@postBg
            }
            if (captureSession == null) {
                releaseCaptureGate(applyCooldown = false)
                onError("Capture session not ready")
                return@postBg
            }
            if (rawImageReader == null) {
                releaseCaptureGate(applyCooldown = false)
                return@postBg
            }

            val action = flashStateMachine.onShutterPressed(
                requestedMode = currentConfig.flashMode,
                hasFlashUnit = activeLens?.hasFlashUnit == true,
                manualExposureEnabled = currentConfig.manualExposureEnabled,
                aeLocked = currentConfig.aeLocked,
                availableAeModes = activeAvailableAeModes
            )
            syncFlashStateFlows()

            when (action) {
                FlashAction.IgnoreDuplicate, FlashAction.NoOp -> {
                    releaseCaptureGate(applyCooldown = false)
                    return@postBg
                }
                is FlashAction.FireStillCapture -> {
                    cancelPendingAfReset()
                    fireRawStillCapture(gen, action)
                }
                is FlashAction.StartAePrecapture -> {
                    cancelPendingAfReset()
                    startAePrecapture(gen, action)
                }
                is FlashAction.StartManualTorchWarmup -> {
                    cancelPendingAfReset()
                    startManualTorchWarmup(gen, action.captureGen, action.warmupMs)
                }
                is FlashAction.DiscardAndStartTorchFallback -> {
                    cancelPendingAfReset()
                    startManualTorchWarmup(gen, action.captureGen, action.warmupMs)
                }
                is FlashAction.CleanupAndRestorePreview -> {
                    executePostCaptureCleanup(action)
                    releaseCaptureGate(applyCooldown = false)
                }
            }
        }
    }

    private fun startAePrecapture(gen: Long, action: FlashAction.StartAePrecapture) {
        if (gen != sessionGen.get()) return
        val camera = cameraDevice
        val session = captureSession
        val surface = previewSurface
        if (camera == null || session == null || surface == null || !surface.isValid) {
            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
            syncFlashStateFlows()
            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                executePostCaptureCleanup(cleanup)
            }
            onError("Camera session not ready for flash precapture")
            return
        }

        try {
            // If ambient AE Lock or AWB Lock was enabled, refresh repeating preview with locks bypassed
            // so the HAL does not re-lock ambient exposure/tungsten WB before TTL pre-flash finishes.
            if (action.refreshPreviewWithoutAeLock || currentConfig.awbLocked) {
                startRepeatingPreview()
            }

            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            applyPreviewIspTuning(builder)
            apply3AToRequest(builder, currentConfig, bypassAeLockOverride = true)
            builder.set(CaptureRequest.CONTROL_AE_MODE, action.aeMode)
            builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
            builder.set(
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START
            )

            // Samsung HAL 1500 ms watchdog: guarantees shutter never hangs if AE stays in PRECAPTURE.
            cancelPendingFlashTimers()
            val watchdog = Runnable {
                if (gen != sessionGen.get()) return@Runnable
                val timeoutAction = flashStateMachine.onPrecaptureWatchdogTimeout(action.captureGen)
                syncFlashStateFlows()
                if (timeoutAction is FlashAction.FireStillCapture) {
                    Log.w(TAG, "AE precapture watchdog (${action.watchdogTimeoutMs}ms) expired; firing RAW still capture")
                    fireRawStillCapture(gen, timeoutAction)
                }
            }
            pendingFlashTimerRunnable = watchdog
            synchronized(threadLock) { bgHandler }?.postDelayed(watchdog, action.watchdogTimeoutMs)

            session.capture(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureProgressed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        partialResult: CaptureResult
                    ) {
                        handleAePreviewResult(gen, partialResult, isTriggerRequest = true, isCompleted = false)
                    }

                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        handleAePreviewResult(gen, result, isTriggerRequest = true, isCompleted = true)
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure
                    ) {
                        if (gen != sessionGen.get()) return
                        Log.w(TAG, "AE precapture trigger failed (reason=${failure.reason}); proceeding to RAW capture")
                        cancelPendingFlashTimers()
                        val fallbackAction = flashStateMachine.onPrecaptureWatchdogTimeout(action.captureGen)
                        syncFlashStateFlows()
                        if (fallbackAction is FlashAction.FireStillCapture) {
                            fireRawStillCapture(gen, fallbackAction)
                        }
                    }
                },
                bgHandler
            )
        } catch (t: Throwable) {
            cancelPendingFlashTimers()
            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
            syncFlashStateFlows()
            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                executePostCaptureCleanup(cleanup)
            }
            onError("Flash precapture failed: ${t.message}")
        }
    }

    private fun startManualTorchWarmup(gen: Long, captureGen: Long, warmupMs: Long) {
        if (gen != sessionGen.get()) return
        if (cameraDevice == null || captureSession == null || previewSurface?.isValid != true) {
            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(captureGen)
            syncFlashStateFlows()
            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                executePostCaptureCleanup(cleanup)
            }
            onError("Camera session not ready for manual flash torch fallback")
            return
        }

        // Enable FLASH_MODE_TORCH on preview under CONTROL_AE_MODE_OFF, wait 150 ms, then capture.
        startRepeatingPreview()
        cancelPendingFlashTimers()
        val torchTimer = Runnable {
            if (gen != sessionGen.get()) return@Runnable
            val nextAction = flashStateMachine.onTorchWarmupComplete(captureGen)
            syncFlashStateFlows()
            if (nextAction is FlashAction.FireStillCapture) {
                fireRawStillCapture(gen, nextAction)
            }
        }
        pendingFlashTimerRunnable = torchTimer
        synchronized(threadLock) { bgHandler }?.postDelayed(torchTimer, warmupMs)
    }

    private fun fireRawStillCapture(gen: Long, action: FlashAction.FireStillCapture) {
        if (gen != sessionGen.get()) return
        cancelPendingFlashTimers()
        syncFlashStateFlows()

        val camera = cameraDevice ?: run {
            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
            syncFlashStateFlows()
            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                executePostCaptureCleanup(cleanup)
            }
            onError("Camera is not ready for RAW capture")
            return
        }
        val session = captureSession ?: run {
            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
            syncFlashStateFlows()
            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                executePostCaptureCleanup(cleanup)
            }
            onError("Capture session not ready")
            return
        }
        val reader = rawImageReader ?: run {
            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
            syncFlashStateFlows()
            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                executePostCaptureCleanup(cleanup)
            }
            return
        }

        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            builder.addTarget(reader.surface)
            previewSurface?.takeIf { it.isValid }?.let { builder.addTarget(it) }
            apply3AToRequest(
                builder = builder,
                cfg = currentConfig,
                bypassAeLockOverride = action.bypassAeLock,
                stillFlashModeOverride = action.flashMode,
                isStillCapture = true
            )
            builder.set(CaptureRequest.CONTROL_AE_MODE, action.aeMode)
            builder.set(CaptureRequest.FLASH_MODE, action.flashMode)
            if (!currentConfig.manualExposureEnabled) {
                builder.set(
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
                )
            }
            // MANDATORY invariants: radial Lens Shading Map for OpcodeList2 GainMaps + 100 post-RAW boost
            builder.set(
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
            )
            try {
                builder.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
            } catch (_: Throwable) {
            }

            session.capture(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        if (gen != sessionGen.get()) return
                        cancelPendingFlashTimers()
                        val flashState = result.get(CaptureResult.FLASH_STATE)
                        val ts = result.get(CaptureResult.SENSOR_TIMESTAMP)

                        val postAction = flashStateMachine.onStillCaptureCompleted(action.captureGen, flashState)
                        syncFlashStateFlows()

                        if (postAction is FlashAction.DiscardAndStartTorchFallback) {
                            Log.w(
                                TAG,
                                "Manual FLASH_MODE_SINGLE did not fire (flashState=$flashState); " +
                                    "discarding dark RAW frame and falling back to ${postAction.warmupMs}ms FLASH_MODE_TORCH"
                            )
                            if (ts != null) {
                                val alreadyArrived = pendingImages.remove(ts)
                                if (alreadyArrived != null) {
                                    try {
                                        alreadyArrived.image.close()
                                    } catch (_: Throwable) {
                                    }
                                } else {
                                    discardedImageTimestamps[ts] = SystemClock.elapsedRealtime()
                                    trimStalePendingBuffers()
                                }
                            }
                            startManualTorchWarmup(gen, postAction.captureGen, postAction.warmupMs)
                            return
                        }

                        if (postAction is FlashAction.CleanupAndRestorePreview) {
                            executePostCaptureCleanup(postAction)
                        }

                        if (ts == null) return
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
                            cancelPendingFlashTimers()
                            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
                            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                                executePostCaptureCleanup(cleanup)
                            }
                            releaseCaptureGate(applyCooldown = false)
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
                        if (gen == sessionGen.get() && (rawImageReader == null || target === rawImageReader?.surface)) {
                            cancelPendingFlashTimers()
                            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
                            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                                executePostCaptureCleanup(cleanup)
                            }
                            releaseCaptureGate(applyCooldown = false)
                        }
                    }
                },
                bgHandler
            )

            // Safety watchdog: if the HAL drops all still-capture callbacks, recover shutter & torch after 6 s
            val stillWatchdog = Runnable {
                if (gen != sessionGen.get()) return@Runnable
                val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
                if (cleanup is FlashAction.CleanupAndRestorePreview) {
                    Log.w(TAG, "RAW still capture timed out after ${STILL_CAPTURE_WATCHDOG_MS}ms; resetting shutter")
                    executePostCaptureCleanup(cleanup)
                    onError("RAW capture timed out — please try again")
                }
                releaseCaptureGate(applyCooldown = false)
            }
            pendingFlashTimerRunnable = stillWatchdog
            synchronized(threadLock) { bgHandler }?.postDelayed(stillWatchdog, STILL_CAPTURE_WATCHDOG_MS)
        } catch (t: Throwable) {
            val cleanup = flashStateMachine.onStillCaptureFailedOrLost(action.captureGen)
            if (cleanup is FlashAction.CleanupAndRestorePreview) {
                executePostCaptureCleanup(cleanup)
            }
            releaseCaptureGate(applyCooldown = false)
            onError("RAW still capture failed: ${t.message}")
        }
    }

    private fun executePostCaptureCleanup(cleanup: FlashAction.CleanupAndRestorePreview) {
        cancelPendingFlashTimers()
        cancelPendingAfReset()
        val wasTapFocusActive = tapFocusActive
        if (wasTapFocusActive) {
            tapFocusActive = false
            activeMeteringRegion = null
        }
        val camera = cameraDevice
        val session = captureSession
        val surface = previewSurface
        if (cleanup.sendPrecaptureCancel && camera != null && session != null && surface != null && surface.isValid) {
            try {
                val cancelBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                cancelBuilder.addTarget(surface)
                applyPreviewIspTuning(cancelBuilder)
                apply3AToRequest(cancelBuilder, currentConfig)
                cancelBuilder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                cancelBuilder.set(
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL
                )
                session.capture(cancelBuilder.build(), null, bgHandler)
            } catch (t: Throwable) {
                Log.w(TAG, "Precapture cancel request failed: ${t.message}")
            }
        }
        if (cleanup.restorePreview || wasTapFocusActive) {
            startRepeatingPreview()
        }
    }

    private fun apply3AToRequest(
        builder: CaptureRequest.Builder,
        cfg: Manual3AConfig,
        bypassAeLockOverride: Boolean = false,
        stillFlashModeOverride: Int = CameraMetadata.FLASH_MODE_OFF,
        isStillCapture: Boolean = false
    ) {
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

        val hasFlash = lens?.hasFlashUnit == true
        val bypassAeLock = bypassAeLockOverride || flashStateMachine.shouldBypassAeLock
        val resolvedFlash = if (isStillCapture) {
            FlashRequestResolver.resolveStillCaptureRequest(
                requestedMode = cfg.flashMode,
                hasFlashUnit = hasFlash,
                manualExposureEnabled = cfg.manualExposureEnabled,
                aeLocked = cfg.aeLocked,
                availableAeModes = activeAvailableAeModes,
                stillFlashModeOverride = stillFlashModeOverride,
                bypassAeLock = bypassAeLock
            )
        } else {
            FlashRequestResolver.resolvePreviewRequest(
                requestedMode = cfg.flashMode,
                hasFlashUnit = hasFlash,
                manualExposureEnabled = cfg.manualExposureEnabled,
                aeLocked = cfg.aeLocked,
                availableAeModes = activeAvailableAeModes,
                torchActive = flashStateMachine.isTorchActive,
                bypassAeLock = bypassAeLock
            )
        }

        if (cfg.manualExposureEnabled) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.FLASH_MODE, resolvedFlash.flashMode)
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
            builder.set(CaptureRequest.CONTROL_AE_MODE, resolvedFlash.aeMode)
            builder.set(CaptureRequest.FLASH_MODE, resolvedFlash.flashMode)
            builder.set(
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
            )
            val clampedEv = cfg.evCompSteps.coerceIn(lens?.evRangeMin ?: -20, lens?.evRangeMax ?: 20)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedEv)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, resolvedFlash.aeLock)
            activeMeteringRegion?.let { region ->
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
            }
        }

        builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AWB_LOCK, if (bypassAeLock) false else cfg.awbLocked)

        val afModes = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val supportsFocusControl = (lens?.minFocusDistance ?: 0f) > 0f &&
            afModes.any { it != CameraMetadata.CONTROL_AF_MODE_OFF }
        val supportsAfAuto = (lens?.minFocusDistance ?: 0f) > 0f &&
            afModes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)
        if (!supportsFocusControl) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        } else if (cfg.manualFocusEnabled) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            val maxDiopters = lens?.minFocusDistance ?: 10f
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                cfg.focusDistanceDiopters.coerceIn(0f, maxDiopters.coerceAtLeast(0f))
            )
        } else if (tapFocusActive && supportsAfAuto) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            activeMeteringRegion?.let { region ->
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            }
        } else {
            val continuousMode = if (afModes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) {
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            } else {
                CameraMetadata.CONTROL_AF_MODE_AUTO
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, continuousMode)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            activeMeteringRegion?.let { region ->
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            }
        }
    }

    private fun writePairedDng(image: Image, result: TotalCaptureResult) {
        val chars = activeCharacteristics
        if (chars == null) {
            image.close()
            releaseCaptureGate(applyCooldown = false)
            return
        }
        var dngFile: File? = null
        try {
            if (!StorageGuard.hasDngImportSpace(appContext)) {
                onError("Storage almost full (need >= 150 MB free) — RAW capture skipped")
                return
            }
            val negativesDir = File(appContext.filesDir, "negatives").apply { mkdirs() }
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

            // Atomic write (.tmp -> fd.sync() -> rename) so crash mid-capture never leaves a partial DNG (P1 #15)
            val written = AtomicFileWriter.writeAtomically(outFile) { fos ->
                DngCreator(chars, captureResultForDng).use { creator ->
                    creator.setOrientation(exifOrientation)
                    creator.setDescription("Strata")
                    creator.writeImage(fos, image)
                }
                true
            }
            if (!written) {
                throw IllegalStateException("Atomic DNG write failed")
            }

            val expNs = captureResultForDng.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                ?: result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                ?: 0L
            val iso = captureResultForDng.get(CaptureResult.SENSOR_SENSITIVITY)
                ?: result.get(CaptureResult.SENSOR_SENSITIVITY)
                ?: 0
            val fallbackAperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                ?.firstOrNull()
                ?: 0f
            val fNum = captureResultForDng.get(CaptureResult.LENS_APERTURE)
                ?: result.get(CaptureResult.LENS_APERTURE)
                ?: fallbackAperture
            val focal = captureResultForDng.get(CaptureResult.LENS_FOCAL_LENGTH)
                ?: result.get(CaptureResult.LENS_FOCAL_LENGTH)
                ?: (activeLens?.focalLengthMm ?: 0f)
            val baseEquiv35mm = activeLens?.focalLength35mmEquiv ?: 0f

            onRawCaptured(
                RawCaptureResult(
                    dngFile = outFile,
                    width = image.width,
                    height = image.height,
                    exposureTimeSec = expNs / 1_000_000_000.0f,
                    iso = iso,
                    fNumber = fNum,
                    focalLengthMm = focal,
                    exifOrientation = exifOrientation,
                    baseEquiv35mm = baseEquiv35mm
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
            releaseCaptureGate(applyCooldown = true)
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

        val staleDiscarded = discardedImageTimestamps.entries
            .filter { nowMs - it.value > PENDING_PAIR_TIMEOUT_MS }
            .map { it.key }
        for (ts in staleDiscarded) {
            discardedImageTimestamps.remove(ts)
        }
    }

    fun closeCamera() {
        sessionGen.incrementAndGet()
        postBg {
            closeCameraInternal(resetForLensSwitch = false)
        }
    }

    private fun closeCameraInternal(
        resetForLensSwitch: Boolean = false,
        handlerOverride: Handler? = null
    ) {
        cancelPendingFlashTimers(handlerOverride)
        cancelPendingAfReset(handlerOverride)
        cancelPendingFirstFrameWatchdog(handlerOverride)
        firstFrameReceivedForSession = false
        tapFocusActive = false
        activeMeteringRegion = null
        val wasTorchActive = flashStateMachine.isTorchActive
        val wasPrecaptureActive = flashStateMachine.needsPrecaptureCancel
        val cleanup = if (resetForLensSwitch) {
            flashStateMachine.resetForLensSwitch()
        } else {
            flashStateMachine.resetForClose()
        }
        syncFlashStateFlows()

        // Best-effort extinguish torch and cancel active precapture before closing session (zero stuck LED).
        val camera = cameraDevice
        val session = captureSession
        val surface = previewSurface
        if ((wasTorchActive || wasPrecaptureActive || cleanup.sendPrecaptureCancel) &&
            camera != null && session != null && surface != null && surface.isValid
        ) {
            try {
                val offBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                offBuilder.addTarget(surface)
                apply3AToRequest(offBuilder, currentConfig)
                offBuilder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                if (!currentConfig.manualExposureEnabled) {
                    offBuilder.set(
                        CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                        if (wasPrecaptureActive) {
                            CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL
                        } else {
                            CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
                        }
                    )
                }
                session.capture(offBuilder.build(), null, handlerOverride ?: bgHandler)
            } catch (_: Throwable) {
            }
        }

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
        discardedImageTimestamps.clear()
        try {
            rawImageReader?.close()
        } catch (_: Throwable) {
        }
        rawImageReader = null
        if (!resetForLensSwitch) {
            previewSurface = null
            pendingOpenRequest = null
        }
        captureGate.set(false)
        syncFlashStateFlows()
    }

    fun release(onClosed: (() -> Unit)? = null) {
        sessionGen.incrementAndGet()
        val threadToQuit: HandlerThread?
        val handlerToClose: Handler?
        synchronized(threadLock) {
            isReleased = true
            orientationListener?.disable()
            orientationListener = null
            threadToQuit = bgThread
            handlerToClose = bgHandler
            bgThread = null
            bgHandler = null
            bgExecutor = null
        }
        if (handlerToClose != null) {
            if (Thread.currentThread() === threadToQuit) {
                try {
                    closeCameraInternal(resetForLensSwitch = false, handlerOverride = handlerToClose)
                } finally {
                    runCatching { onClosed?.invoke() }
                    threadToQuit?.quitSafely()
                }
            } else {
                // Non-blocking on Main UI thread! Posts Camera2 HAL close onto bgHandler and invokes
                // onClosed (e.g. renderer.release()) strictly AFTER session/device close completes.
                val latch = CountDownLatch(1)
                pendingCloseLatch.set(latch)
                val posted = handlerToClose.post {
                    try {
                        closeCameraInternal(resetForLensSwitch = false, handlerOverride = handlerToClose)
                    } finally {
                        runCatching { onClosed?.invoke() }
                        latch.countDown()
                        pendingCloseLatch.compareAndSet(latch, null)
                        threadToQuit?.quitSafely()
                    }
                }
                if (!posted) {
                    runCatching { onClosed?.invoke() }
                    latch.countDown()
                    pendingCloseLatch.compareAndSet(latch, null)
                    threadToQuit?.quitSafely()
                }
            }
        } else {
            try {
                closeCameraInternal()
            } finally {
                runCatching { onClosed?.invoke() }
            }
        }
    }

    companion object {
        private const val TAG = "Camera2RawController"
        private val pendingCloseLatch = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>(null)
        private const val PREFERRED_PREVIEW_MAX_LONG_EDGE = 1920
        private const val FALLBACK_PREVIEW_MAX_LONG_EDGE = 1440
        private const val MAX_RAW_READER_IMAGES = 4
        private const val MAX_PENDING_IMAGES = 2 // Strictly < MAX_RAW_READER_IMAGES to prevent starvation
        private const val MAX_PENDING_RESULTS = 6
        private const val PENDING_PAIR_TIMEOUT_MS = 5_000L
        private const val TAP_FOCUS_HOLD_MS = 4_500L
        private const val FIRST_FRAME_WATCHDOG_MS = 2_000L
        private const val STILL_CAPTURE_WATCHDOG_MS = 6_000L
        private const val CAPTURE_COOLDOWN_MS = 250L
    }
}
