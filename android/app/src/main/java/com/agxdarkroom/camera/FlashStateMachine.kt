package com.agxdarkroom.camera

/**
 * Pure Kotlin mirror of Android Camera2 [android.hardware.camera2.CameraMetadata] integer constants
 * so [FlashRequestResolver] and [FlashStateMachine] are 100% unit-testable on the JVM without
 * Robolectric or mocked Android framework classes.
 */
object Camera2FlashConstants {
    // CaptureRequest.CONTROL_AE_MODE
    const val CONTROL_AE_MODE_OFF = 0
    const val CONTROL_AE_MODE_ON = 1
    const val CONTROL_AE_MODE_ON_AUTO_FLASH = 2
    const val CONTROL_AE_MODE_ON_ALWAYS_FLASH = 3

    // CaptureRequest.FLASH_MODE
    const val FLASH_MODE_OFF = 0
    const val FLASH_MODE_SINGLE = 1
    const val FLASH_MODE_TORCH = 2

    // CaptureResult.CONTROL_AE_STATE
    const val CONTROL_AE_STATE_INACTIVE = 0
    const val CONTROL_AE_STATE_SEARCHING = 1
    const val CONTROL_AE_STATE_CONVERGED = 2
    const val CONTROL_AE_STATE_LOCKED = 3
    const val CONTROL_AE_STATE_FLASH_REQUIRED = 4
    const val CONTROL_AE_STATE_PRECAPTURE = 5

    // CaptureResult.FLASH_STATE
    const val FLASH_STATE_UNAVAILABLE = 0
    const val FLASH_STATE_CHARGING = 1
    const val FLASH_STATE_READY = 2
    const val FLASH_STATE_FIRED = 3
    const val FLASH_STATE_PARTIAL = 4

    // CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER
    const val CONTROL_AE_PRECAPTURE_TRIGGER_IDLE = 0
    const val CONTROL_AE_PRECAPTURE_TRIGGER_START = 1
    const val CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL = 2

    // Samsung / Qualcomm Camera2 HAL timing guards
    const val PRECAPTURE_WATCHDOG_MS = 1_500L
    const val MANUAL_TORCH_WARMUP_MS = 150L
    const val SINGLE_FRAME_CONVERGE_FRAMES = 2
}

data class ResolvedFlashRequest(
    val effectiveFlashMode: FlashMode,
    val aeMode: Int,
    val flashMode: Int,
    val aeLock: Boolean
)

/**
 * Pure stateless resolver for Camera2 AE + Flash request parameters and lens flash availability.
 */
object FlashRequestResolver {

    private val ALL_FLASH_AE_MODES = intArrayOf(
        Camera2FlashConstants.CONTROL_AE_MODE_OFF,
        Camera2FlashConstants.CONTROL_AE_MODE_ON,
        Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH,
        Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH
    )

    /**
     * Resolves whether a lens has access to a hardware flash LED.
     * - For [LensFacing.BACK], rear sub-cameras (e.g. 0.6x ultrawide & 1x main on Samsung logical
     *   multi-camera "0") inherit the logical camera's rear LED.
     * - For [LensFacing.FRONT], strictly requires physical flash availability (forces OFF on front cameras).
     */
    fun resolveHasFlashUnit(
        facing: LensFacing,
        physicalHasFlash: Boolean,
        logicalHasFlash: Boolean
    ): Boolean = when (facing) {
        LensFacing.BACK -> physicalHasFlash || logicalHasFlash
        LensFacing.FRONT -> physicalHasFlash
    }

    /**
     * Computes the effective [FlashMode] after applying hardware flash presence, manual exposure
     * semantics (AUTO -> OFF under manual exposure), and [CONTROL_AE_AVAILABLE_MODES] capability checks.
     */
    fun resolveEffectiveFlashMode(
        requestedMode: FlashMode,
        hasFlashUnit: Boolean,
        manualExposureEnabled: Boolean,
        availableAeModes: IntArray = ALL_FLASH_AE_MODES
    ): FlashMode {
        if (!hasFlashUnit) return FlashMode.OFF
        if (manualExposureEnabled) {
            return if (requestedMode == FlashMode.ON) FlashMode.ON else FlashMode.OFF
        }
        return when (requestedMode) {
            FlashMode.OFF -> FlashMode.OFF
            FlashMode.AUTO -> if (availableAeModes.contains(Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH)) {
                FlashMode.AUTO
            } else {
                FlashMode.OFF
            }
            FlashMode.ON -> if (availableAeModes.contains(Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH)) {
                FlashMode.ON
            } else {
                FlashMode.OFF
            }
        }
    }

    /**
     * Resolves Camera2 repeating preview AE and Flash parameters.
     * In Auto AE, [FLASH_MODE_OFF] is always enforced on preview while AE mode carries flash policy.
     * In Manual AE, [FLASH_MODE_TORCH] is enabled only while torch warmup/capture is active.
     */
    fun resolvePreviewRequest(
        requestedMode: FlashMode,
        hasFlashUnit: Boolean,
        manualExposureEnabled: Boolean,
        aeLocked: Boolean,
        availableAeModes: IntArray = ALL_FLASH_AE_MODES,
        torchActive: Boolean = false,
        bypassAeLock: Boolean = false
    ): ResolvedFlashRequest {
        val effective = resolveEffectiveFlashMode(
            requestedMode = requestedMode,
            hasFlashUnit = hasFlashUnit,
            manualExposureEnabled = manualExposureEnabled,
            availableAeModes = availableAeModes
        )
        if (manualExposureEnabled) {
            return ResolvedFlashRequest(
                effectiveFlashMode = effective,
                aeMode = Camera2FlashConstants.CONTROL_AE_MODE_OFF,
                flashMode = if (torchActive && hasFlashUnit) {
                    Camera2FlashConstants.FLASH_MODE_TORCH
                } else {
                    Camera2FlashConstants.FLASH_MODE_OFF
                },
                aeLock = false
            )
        }
        val aeMode = when (effective) {
            FlashMode.OFF -> Camera2FlashConstants.CONTROL_AE_MODE_ON
            FlashMode.AUTO -> Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH
            FlashMode.ON -> Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH
        }
        return ResolvedFlashRequest(
            effectiveFlashMode = effective,
            aeMode = aeMode,
            flashMode = Camera2FlashConstants.FLASH_MODE_OFF,
            aeLock = if (bypassAeLock) false else aeLocked
        )
    }

    /**
     * Resolves Camera2 [TEMPLATE_STILL_CAPTURE] AE and Flash parameters.
     */
    fun resolveStillCaptureRequest(
        requestedMode: FlashMode,
        hasFlashUnit: Boolean,
        manualExposureEnabled: Boolean,
        aeLocked: Boolean,
        availableAeModes: IntArray = ALL_FLASH_AE_MODES,
        stillFlashModeOverride: Int = Camera2FlashConstants.FLASH_MODE_OFF,
        bypassAeLock: Boolean = false
    ): ResolvedFlashRequest {
        val base = resolvePreviewRequest(
            requestedMode = requestedMode,
            hasFlashUnit = hasFlashUnit,
            manualExposureEnabled = manualExposureEnabled,
            aeLocked = aeLocked,
            availableAeModes = availableAeModes,
            torchActive = false,
            bypassAeLock = bypassAeLock
        )
        val flashMode = if (manualExposureEnabled && hasFlashUnit) {
            stillFlashModeOverride
        } else {
            Camera2FlashConstants.FLASH_MODE_OFF
        }
        return base.copy(flashMode = flashMode)
    }
}

enum class FlashCapturePhase {
    IDLE,
    WAITING_AE_PRECAPTURE,
    WAITING_TORCH_WARMUP,
    CAPTURING_STILL,
    CAPTURING_MANUAL_SINGLE,
    CAPTURING_MANUAL_TORCH_FALLBACK
}

sealed class FlashAction {
    data object IgnoreDuplicate : FlashAction()
    data object NoOp : FlashAction()

    data class StartAePrecapture(
        val captureGen: Long,
        val aeMode: Int,
        val watchdogTimeoutMs: Long = Camera2FlashConstants.PRECAPTURE_WATCHDOG_MS,
        val refreshPreviewWithoutAeLock: Boolean
    ) : FlashAction()

    data class StartManualTorchWarmup(
        val captureGen: Long,
        val warmupMs: Long = Camera2FlashConstants.MANUAL_TORCH_WARMUP_MS
    ) : FlashAction()

    data class FireStillCapture(
        val captureGen: Long,
        val aeMode: Int,
        val flashMode: Int,
        val bypassAeLock: Boolean,
        val isManualSingleAttempt: Boolean = false
    ) : FlashAction()

    data class DiscardAndStartTorchFallback(
        val captureGen: Long,
        val warmupMs: Long = Camera2FlashConstants.MANUAL_TORCH_WARMUP_MS
    ) : FlashAction()

    data class CleanupAndRestorePreview(
        val sendPrecaptureCancel: Boolean,
        val restorePreview: Boolean
    ) : FlashAction()
}

/**
 * Pure single-threaded Camera2 RAW Flash capture state machine (mutated exclusively on Camera2's
 * bgHandler in production, or directly on the test thread in unit tests).
 *
 * Guarantees:
 * - Duplicate shutter taps are ignored while any capture/precapture/torch cycle is active.
 * - Auto-AE `AUTO` skips pre-flash fast-path when `lastAeState == CONVERGED`.
 * - Auto-AE `ON` and non-converged `AUTO` bypass ambient `CONTROL_AE_LOCK` during TTL precapture +
 *   still capture, wait for `PRECAPTURE -> CONVERGED/FLASH_REQUIRED/LOCKED` (with safe single-frame
 *   convergence handling), and enforce a 1500 ms Samsung HAL watchdog so the shutter never hangs.
 * - Manual-AE `ON` attempts `FLASH_MODE_SINGLE` first; if `CaptureResult.FLASH_STATE != FIRED`,
 *   records `manualSingleFlashRejected = true`, discards the dark frame, and runs a 150 ms
 *   `FLASH_MODE_TORCH` fallback capture (used directly on subsequent manual flash shots on that lens).
 * - Post-capture, failure, buffer-loss, lens-switch, and close resets guarantee zero stuck torch
 *   and clean `CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL` / preview restoration.
 */
class FlashStateMachine {

    var phase: FlashCapturePhase = FlashCapturePhase.IDLE
        private set

    var captureGen: Long = 0L
        private set

    var lastAeState: Int? = null
        private set

    var manualSingleFlashRejected: Boolean = false
        private set

    var isTorchActive: Boolean = false
        private set

    var shouldBypassAeLock: Boolean = false
        private set

    var needsPrecaptureCancel: Boolean = false
        private set

    val isCaptureInProgress: Boolean
        get() = phase != FlashCapturePhase.IDLE

    val isFlashPrecaptureActive: Boolean
        get() = phase == FlashCapturePhase.WAITING_AE_PRECAPTURE ||
            phase == FlashCapturePhase.WAITING_TORCH_WARMUP

    private var pendingAeMode: Int = Camera2FlashConstants.CONTROL_AE_MODE_ON
    private var sawPrecaptureState: Boolean = false
    private var triggerAcknowledged: Boolean = false
    private var postAckConvergedFrames: Int = 0
    private var lastCountedFrameNumber: Long = -1L

    fun onShutterPressed(
        requestedMode: FlashMode,
        hasFlashUnit: Boolean,
        manualExposureEnabled: Boolean,
        aeLocked: Boolean,
        availableAeModes: IntArray
    ): FlashAction {
        if (phase != FlashCapturePhase.IDLE) {
            return FlashAction.IgnoreDuplicate
        }

        val effective = FlashRequestResolver.resolveEffectiveFlashMode(
            requestedMode = requestedMode,
            hasFlashUnit = hasFlashUnit,
            manualExposureEnabled = manualExposureEnabled,
            availableAeModes = availableAeModes
        )
        val gen = ++captureGen

        if (manualExposureEnabled) {
            if (effective != FlashMode.ON) {
                phase = FlashCapturePhase.CAPTURING_STILL
                needsPrecaptureCancel = false
                shouldBypassAeLock = false
                isTorchActive = false
                return FlashAction.FireStillCapture(
                    captureGen = gen,
                    aeMode = Camera2FlashConstants.CONTROL_AE_MODE_OFF,
                    flashMode = Camera2FlashConstants.FLASH_MODE_OFF,
                    bypassAeLock = false
                )
            }
            return if (!manualSingleFlashRejected) {
                phase = FlashCapturePhase.CAPTURING_MANUAL_SINGLE
                needsPrecaptureCancel = false
                shouldBypassAeLock = false
                isTorchActive = false
                FlashAction.FireStillCapture(
                    captureGen = gen,
                    aeMode = Camera2FlashConstants.CONTROL_AE_MODE_OFF,
                    flashMode = Camera2FlashConstants.FLASH_MODE_SINGLE,
                    bypassAeLock = false,
                    isManualSingleAttempt = true
                )
            } else {
                phase = FlashCapturePhase.WAITING_TORCH_WARMUP
                needsPrecaptureCancel = false
                shouldBypassAeLock = false
                isTorchActive = true
                FlashAction.StartManualTorchWarmup(
                    captureGen = gen,
                    warmupMs = Camera2FlashConstants.MANUAL_TORCH_WARMUP_MS
                )
            }
        }

        val resolvedAeMode = when (effective) {
            FlashMode.OFF -> Camera2FlashConstants.CONTROL_AE_MODE_ON
            FlashMode.AUTO -> Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH
            FlashMode.ON -> Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH
        }

        if (effective == FlashMode.OFF) {
            phase = FlashCapturePhase.CAPTURING_STILL
            needsPrecaptureCancel = false
            shouldBypassAeLock = false
            isTorchActive = false
            return FlashAction.FireStillCapture(
                captureGen = gen,
                aeMode = resolvedAeMode,
                flashMode = Camera2FlashConstants.FLASH_MODE_OFF,
                bypassAeLock = false
            )
        }

        // AUTO mode fast-path: if scene is already CONVERGED, skip pre-flash and capture immediately.
        if (effective == FlashMode.AUTO && lastAeState == Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED) {
            phase = FlashCapturePhase.CAPTURING_STILL
            needsPrecaptureCancel = false
            shouldBypassAeLock = false
            isTorchActive = false
            return FlashAction.FireStillCapture(
                captureGen = gen,
                aeMode = resolvedAeMode,
                flashMode = Camera2FlashConstants.FLASH_MODE_OFF,
                bypassAeLock = false
            )
        }

        // ON mode or AUTO mode when FLASH_REQUIRED / SEARCHING / INACTIVE / LOCKED / null:
        // run TTL AE precapture sequence with temporary AE Lock bypass and 1500 ms HAL watchdog.
        phase = FlashCapturePhase.WAITING_AE_PRECAPTURE
        pendingAeMode = resolvedAeMode
        needsPrecaptureCancel = true
        shouldBypassAeLock = true
        isTorchActive = false
        sawPrecaptureState = false
        triggerAcknowledged = false
        postAckConvergedFrames = 0
        lastCountedFrameNumber = -1L

        return FlashAction.StartAePrecapture(
            captureGen = gen,
            aeMode = resolvedAeMode,
            watchdogTimeoutMs = Camera2FlashConstants.PRECAPTURE_WATCHDOG_MS,
            refreshPreviewWithoutAeLock = aeLocked
        )
    }

    /**
     * Driven by repeating preview & precapture trigger [CaptureCallback] results on bgHandler.
     */
    fun onAeResult(
        aeState: Int?,
        triggerAcknowledgedInResult: Boolean = false,
        frameNumber: Long = -1L,
        isCompleted: Boolean = true
    ): FlashAction {
        lastAeState = aeState
        if (phase != FlashCapturePhase.WAITING_AE_PRECAPTURE) {
            return FlashAction.NoOp
        }

        if (triggerAcknowledgedInResult) {
            triggerAcknowledged = true
        }

        if (aeState == Camera2FlashConstants.CONTROL_AE_STATE_PRECAPTURE) {
            sawPrecaptureState = true
            triggerAcknowledged = true
            postAckConvergedFrames = 0
            return FlashAction.NoOp
        }

        val isReadyState = aeState == Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED ||
            aeState == Camera2FlashConstants.CONTROL_AE_STATE_FLASH_REQUIRED ||
            aeState == Camera2FlashConstants.CONTROL_AE_STATE_LOCKED

        if (sawPrecaptureState && isReadyState) {
            return transitionPrecaptureToStillCapture()
        }

        // Single-frame convergence safety: if HAL acknowledged our precapture trigger and stayed
        // directly in a ready state without emitting PRECAPTURE, converge cleanly after a brief grace window.
        if (!sawPrecaptureState && triggerAcknowledged && isReadyState) {
            if (isCompleted && (frameNumber < 0L || frameNumber != lastCountedFrameNumber)) {
                if (frameNumber >= 0L) {
                    lastCountedFrameNumber = frameNumber
                }
                postAckConvergedFrames++
                if (postAckConvergedFrames >= Camera2FlashConstants.SINGLE_FRAME_CONVERGE_FRAMES) {
                    return transitionPrecaptureToStillCapture()
                }
            }
            return FlashAction.NoOp
        }

        // Legacy HAL that never populates CONTROL_AE_STATE: do not stall until watchdog once acknowledged.
        if (aeState == null && triggerAcknowledged && isCompleted) {
            return transitionPrecaptureToStillCapture()
        }

        return FlashAction.NoOp
    }

    /**
     * Fired when the 1500 ms Samsung HAL precapture watchdog expires (or precapture trigger fails).
     */
    fun onPrecaptureWatchdogTimeout(gen: Long): FlashAction {
        if (phase != FlashCapturePhase.WAITING_AE_PRECAPTURE || gen != captureGen) {
            return FlashAction.NoOp
        }
        return transitionPrecaptureToStillCapture()
    }

    /**
     * Fired when the 150 ms manual torch warmup timer completes.
     */
    fun onTorchWarmupComplete(gen: Long): FlashAction {
        if (phase != FlashCapturePhase.WAITING_TORCH_WARMUP || gen != captureGen) {
            return FlashAction.NoOp
        }
        phase = FlashCapturePhase.CAPTURING_MANUAL_TORCH_FALLBACK
        isTorchActive = true
        return FlashAction.FireStillCapture(
            captureGen = captureGen,
            aeMode = Camera2FlashConstants.CONTROL_AE_MODE_OFF,
            flashMode = Camera2FlashConstants.FLASH_MODE_TORCH,
            bypassAeLock = false
        )
    }

    /**
     * Called from [TEMPLATE_STILL_CAPTURE]'s `onCaptureCompleted`.
     * For manual `FLASH_MODE_SINGLE`, inspects [CaptureResult.FLASH_STATE] and triggers the
     * 150 ms `FLASH_MODE_TORCH` fallback if the HAL did not fire the flash.
     */
    fun onStillCaptureCompleted(gen: Long, flashState: Int?): FlashAction {
        if (gen != captureGen || phase == FlashCapturePhase.IDLE) {
            return FlashAction.NoOp
        }
        if (phase == FlashCapturePhase.CAPTURING_MANUAL_SINGLE &&
            flashState != Camera2FlashConstants.FLASH_STATE_FIRED
        ) {
            manualSingleFlashRejected = true
            val nextGen = ++captureGen
            phase = FlashCapturePhase.WAITING_TORCH_WARMUP
            needsPrecaptureCancel = false
            shouldBypassAeLock = false
            isTorchActive = true
            return FlashAction.DiscardAndStartTorchFallback(
                captureGen = nextGen,
                warmupMs = Camera2FlashConstants.MANUAL_TORCH_WARMUP_MS
            )
        }
        return completeAndResetToIdle()
    }

    /**
     * Called on `onCaptureFailed`, RAW `onCaptureBufferLost`, or synchronous `session.capture` exception.
     */
    fun onStillCaptureFailedOrLost(gen: Long): FlashAction {
        if (gen != captureGen || phase == FlashCapturePhase.IDLE) {
            return FlashAction.NoOp
        }
        return completeAndResetToIdle()
    }

    /**
     * Full reset on lens switch (`openLens`): clears active capture, torch, precapture state,
     * `lastAeState`, and per-lens `manualSingleFlashRejected`.
     */
    fun resetForLensSwitch(): FlashAction.CleanupAndRestorePreview {
        manualSingleFlashRejected = false
        lastAeState = null
        captureGen++
        return completeAndResetToIdle()
    }

    /**
     * Reset on camera close / release: invalidates pending timers and clears active capture/torch state.
     */
    fun resetForClose(): FlashAction.CleanupAndRestorePreview {
        lastAeState = null
        captureGen++
        return completeAndResetToIdle()
    }

    private fun transitionPrecaptureToStillCapture(): FlashAction.FireStillCapture {
        phase = FlashCapturePhase.CAPTURING_STILL
        sawPrecaptureState = false
        triggerAcknowledged = false
        postAckConvergedFrames = 0
        lastCountedFrameNumber = -1L
        return FlashAction.FireStillCapture(
            captureGen = captureGen,
            aeMode = pendingAeMode,
            flashMode = Camera2FlashConstants.FLASH_MODE_OFF,
            bypassAeLock = true
        )
    }

    private fun completeAndResetToIdle(): FlashAction.CleanupAndRestorePreview {
        val sendCancel = needsPrecaptureCancel
        val restorePreview = sendCancel || isTorchActive || shouldBypassAeLock || phase != FlashCapturePhase.IDLE
        phase = FlashCapturePhase.IDLE
        needsPrecaptureCancel = false
        shouldBypassAeLock = false
        isTorchActive = false
        sawPrecaptureState = false
        triggerAcknowledged = false
        postAckConvergedFrames = 0
        lastCountedFrameNumber = -1L
        return FlashAction.CleanupAndRestorePreview(
            sendPrecaptureCancel = sendCancel,
            restorePreview = restorePreview
        )
    }
}
