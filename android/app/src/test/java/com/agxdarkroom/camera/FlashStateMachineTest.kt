package com.agxdarkroom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashStateMachineTest {

    private val allAeModes = intArrayOf(
        Camera2FlashConstants.CONTROL_AE_MODE_OFF,
        Camera2FlashConstants.CONTROL_AE_MODE_ON,
        Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH,
        Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH
    )

    private val basicAeModesOnly = intArrayOf(
        Camera2FlashConstants.CONTROL_AE_MODE_OFF,
        Camera2FlashConstants.CONTROL_AE_MODE_ON
    )

    @Test
    fun `FlashMode next cycles OFF AUTO ON OFF in Auto AE and toggles OFF ON in Manual AE`() {
        assertEquals(FlashMode.AUTO, FlashMode.OFF.next(manualExposureEnabled = false))
        assertEquals(FlashMode.ON, FlashMode.AUTO.next(manualExposureEnabled = false))
        assertEquals(FlashMode.OFF, FlashMode.ON.next(manualExposureEnabled = false))

        assertEquals(FlashMode.ON, FlashMode.OFF.next(manualExposureEnabled = true))
        assertEquals(FlashMode.ON, FlashMode.AUTO.next(manualExposureEnabled = true))
        assertEquals(FlashMode.OFF, FlashMode.ON.next(manualExposureEnabled = true))

        assertEquals(FlashMode.OFF, FlashMode.fromPrefKey(null))
        assertEquals(FlashMode.OFF, FlashMode.fromPrefKey("unknown"))
        assertEquals(FlashMode.OFF, FlashMode.fromPrefKey("off"))
        assertEquals(FlashMode.AUTO, FlashMode.fromPrefKey("auto"))
        assertEquals(FlashMode.ON, FlashMode.fromPrefKey("on"))
    }

    @Test
    fun `hasFlashUnit inherits logical rear LED for BACK sub-cameras and enforces physical-only for FRONT`() {
        // S23+ logical rear camera "0" has flash; physical ultrawide "5" may report false -> inherits true
        assertTrue(FlashRequestResolver.resolveHasFlashUnit(LensFacing.BACK, physicalHasFlash = false, logicalHasFlash = true))
        assertTrue(FlashRequestResolver.resolveHasFlashUnit(LensFacing.BACK, physicalHasFlash = true, logicalHasFlash = false))
        assertFalse(FlashRequestResolver.resolveHasFlashUnit(LensFacing.BACK, physicalHasFlash = false, logicalHasFlash = false))

        // Front camera strictly requires physicalHasFlash
        assertFalse(FlashRequestResolver.resolveHasFlashUnit(LensFacing.FRONT, physicalHasFlash = false, logicalHasFlash = true))
        assertTrue(FlashRequestResolver.resolveHasFlashUnit(LensFacing.FRONT, physicalHasFlash = true, logicalHasFlash = false))

        // RawLensFilter preserves hasFlashUnit cleanly
        val candidates = listOf(
            RawLensCandidate(
                logicalCameraId = "0",
                physicalCameraId = "5",
                facing = LensFacing.BACK,
                focalLengthMm = 2.2f,
                hasRawCapability = true,
                rawMaxWidth = 4000,
                rawMaxHeight = 3000,
                hasFlashUnit = true
            ),
            RawLensCandidate(
                logicalCameraId = "1",
                physicalCameraId = null,
                facing = LensFacing.FRONT,
                focalLengthMm = 3.2f,
                hasRawCapability = true,
                rawMaxWidth = 4000,
                rawMaxHeight = 3000,
                hasFlashUnit = false
            )
        )
        val verified = RawLensFilter.filterRawLenses(candidates)
        assertTrue(verified.first { it.label == "0.6x" }.hasFlashUnit)
        assertFalse(verified.first { it.label == "Front" }.hasFlashUnit)
    }

    @Test
    fun `hasFlashUnit false forces FlashMode OFF and CONTROL_AE_MODE_ON on preview and capture`() {
        val previewAuto = FlashRequestResolver.resolvePreviewRequest(
            requestedMode = FlashMode.ON,
            hasFlashUnit = false,
            manualExposureEnabled = false,
            aeLocked = true,
            availableAeModes = allAeModes
        )
        assertEquals(FlashMode.OFF, previewAuto.effectiveFlashMode)
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON, previewAuto.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_OFF, previewAuto.flashMode)
        assertTrue(previewAuto.aeLock)

        val sm = FlashStateMachine()
        val action = sm.onShutterPressed(
            requestedMode = FlashMode.ON,
            hasFlashUnit = false,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = allAeModes
        )
        assertTrue(action is FlashAction.FireStillCapture)
        val fire = action as FlashAction.FireStillCapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON, fire.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_OFF, fire.flashMode)
        assertFalse(sm.isFlashPrecaptureActive)
        assertTrue(sm.isCaptureInProgress)
    }

    @Test
    fun `preview AE mode selection checks CONTROL_AE_AVAILABLE_MODES and falls back cleanly to AE_MODE_ON`() {
        val autoSupported = FlashRequestResolver.resolvePreviewRequest(
            requestedMode = FlashMode.AUTO,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = allAeModes
        )
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH, autoSupported.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_OFF, autoSupported.flashMode)

        val onSupported = FlashRequestResolver.resolvePreviewRequest(
            requestedMode = FlashMode.ON,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = allAeModes
        )
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH, onSupported.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_OFF, onSupported.flashMode)

        // Unsupported flash AE modes fall back cleanly to CONTROL_AE_MODE_ON
        val autoFallback = FlashRequestResolver.resolvePreviewRequest(
            requestedMode = FlashMode.AUTO,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = basicAeModesOnly
        )
        assertEquals(FlashMode.OFF, autoFallback.effectiveFlashMode)
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON, autoFallback.aeMode)

        val onFallback = FlashRequestResolver.resolvePreviewRequest(
            requestedMode = FlashMode.ON,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = basicAeModesOnly
        )
        assertEquals(FlashMode.OFF, onFallback.effectiveFlashMode)
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON, onFallback.aeMode)
    }

    @Test
    fun `AUTO mode fast-path skips precapture when lastAeState is already CONVERGED`() {
        val sm = FlashStateMachine()
        assertEquals(
            FlashAction.NoOp,
            sm.onAeResult(Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED, frameNumber = 1L)
        )
        assertEquals(Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED, sm.lastAeState)

        val action = sm.onShutterPressed(
            requestedMode = FlashMode.AUTO,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = allAeModes
        )
        assertTrue(action is FlashAction.FireStillCapture)
        val fire = action as FlashAction.FireStillCapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH, fire.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_OFF, fire.flashMode)
        assertFalse(fire.bypassAeLock)
        assertTrue(sm.isCaptureInProgress)
        assertFalse(sm.isFlashPrecaptureActive)

        // Duplicate shutter tap while capture is in flight must be ignored
        assertEquals(
            FlashAction.IgnoreDuplicate,
            sm.onShutterPressed(FlashMode.AUTO, true, false, false, allAeModes)
        )

        val cleanup = sm.onStillCaptureCompleted(fire.captureGen, Camera2FlashConstants.FLASH_STATE_READY)
        assertTrue(cleanup is FlashAction.CleanupAndRestorePreview)
        assertFalse((cleanup as FlashAction.CleanupAndRestorePreview).sendPrecaptureCancel)
        assertFalse(sm.isCaptureInProgress)
    }

    @Test
    fun `Auto-AE precapture transitions INACTIVE to PRECAPTURE to FLASH_REQUIRED and bypasses ambient AE lock`() {
        val sm = FlashStateMachine()
        sm.onAeResult(Camera2FlashConstants.CONTROL_AE_STATE_INACTIVE, frameNumber = 1L)

        val start = sm.onShutterPressed(
            requestedMode = FlashMode.AUTO,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = true,
            availableAeModes = allAeModes
        )
        assertTrue(start is FlashAction.StartAePrecapture)
        val precap = start as FlashAction.StartAePrecapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH, precap.aeMode)
        assertEquals(Camera2FlashConstants.PRECAPTURE_WATCHDOG_MS, precap.watchdogTimeoutMs)
        assertTrue(precap.refreshPreviewWithoutAeLock)
        assertTrue(sm.isCaptureInProgress)
        assertTrue(sm.isFlashPrecaptureActive)
        assertTrue(sm.shouldBypassAeLock)

        // Stale pre-trigger frame reporting FLASH_REQUIRED must NOT fire capture prematurely
        assertEquals(
            FlashAction.NoOp,
            sm.onAeResult(
                aeState = Camera2FlashConstants.CONTROL_AE_STATE_FLASH_REQUIRED,
                triggerAcknowledgedInResult = false,
                frameNumber = 2L
            )
        )
        assertEquals(FlashCapturePhase.WAITING_AE_PRECAPTURE, sm.phase)

        // Enter PRECAPTURE
        assertEquals(
            FlashAction.NoOp,
            sm.onAeResult(
                aeState = Camera2FlashConstants.CONTROL_AE_STATE_PRECAPTURE,
                triggerAcknowledgedInResult = true,
                frameNumber = 3L
            )
        )
        assertEquals(FlashCapturePhase.WAITING_AE_PRECAPTURE, sm.phase)

        // Transition PRECAPTURE -> FLASH_REQUIRED triggers still capture immediately
        val fireAction = sm.onAeResult(
            aeState = Camera2FlashConstants.CONTROL_AE_STATE_FLASH_REQUIRED,
            triggerAcknowledgedInResult = false,
            frameNumber = 4L
        )
        assertTrue(fireAction is FlashAction.FireStillCapture)
        val fire = fireAction as FlashAction.FireStillCapture
        assertEquals(precap.captureGen, fire.captureGen)
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_AUTO_FLASH, fire.aeMode)
        assertTrue(fire.bypassAeLock)
        assertTrue(sm.isCaptureInProgress)
        assertFalse(sm.isFlashPrecaptureActive)

        // Post-capture cleanup sends PRECAPTURE_TRIGGER_CANCEL and restores preview
        val cleanup = sm.onStillCaptureCompleted(fire.captureGen, Camera2FlashConstants.FLASH_STATE_FIRED)
        assertTrue(cleanup is FlashAction.CleanupAndRestorePreview)
        val clean = cleanup as FlashAction.CleanupAndRestorePreview
        assertTrue(clean.sendPrecaptureCancel)
        assertTrue(clean.restorePreview)
        assertFalse(sm.isCaptureInProgress)
        assertFalse(sm.shouldBypassAeLock)
    }

    @Test
    fun `Flash ON runs precapture even when scene is CONVERGED and handles single-frame convergence safely`() {
        val sm = FlashStateMachine()
        sm.onAeResult(Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED, frameNumber = 1L)

        val start = sm.onShutterPressed(
            requestedMode = FlashMode.ON,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = allAeModes
        )
        assertTrue(start is FlashAction.StartAePrecapture)
        val precap = start as FlashAction.StartAePrecapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH, precap.aeMode)

        // Single-frame HAL acknowledges trigger directly in CONVERGED without reporting PRECAPTURE:
        // partial + completed on same frameNumber 10 counts once, then frame 11 completes convergence
        assertEquals(
            FlashAction.NoOp,
            sm.onAeResult(
                aeState = Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED,
                triggerAcknowledgedInResult = true,
                frameNumber = 10L,
                isCompleted = false
            )
        )
        assertEquals(
            FlashAction.NoOp,
            sm.onAeResult(
                aeState = Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED,
                triggerAcknowledgedInResult = true,
                frameNumber = 10L,
                isCompleted = true
            )
        )
        val fireAction = sm.onAeResult(
            aeState = Camera2FlashConstants.CONTROL_AE_STATE_CONVERGED,
            triggerAcknowledgedInResult = false,
            frameNumber = 11L,
            isCompleted = true
        )
        assertTrue(fireAction is FlashAction.FireStillCapture)
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH, (fireAction as FlashAction.FireStillCapture).aeMode)
    }

    @Test
    fun `Samsung HAL 1500ms precapture watchdog fires capture so shutter never hangs and ignores stale tokens`() {
        val sm = FlashStateMachine()
        val start = sm.onShutterPressed(
            requestedMode = FlashMode.ON,
            hasFlashUnit = true,
            manualExposureEnabled = false,
            aeLocked = false,
            availableAeModes = allAeModes
        ) as FlashAction.StartAePrecapture

        // Stuck in PRECAPTURE
        sm.onAeResult(Camera2FlashConstants.CONTROL_AE_STATE_PRECAPTURE, triggerAcknowledgedInResult = true, frameNumber = 5L)
        assertEquals(FlashCapturePhase.WAITING_AE_PRECAPTURE, sm.phase)

        // Wrong captureGen watchdog must be ignored
        assertEquals(FlashAction.NoOp, sm.onPrecaptureWatchdogTimeout(start.captureGen - 1L))
        assertEquals(FlashCapturePhase.WAITING_AE_PRECAPTURE, sm.phase)

        // Matching watchdog fires still capture cleanly
        val timeoutFire = sm.onPrecaptureWatchdogTimeout(start.captureGen)
        assertTrue(timeoutFire is FlashAction.FireStillCapture)
        val fire = timeoutFire as FlashAction.FireStillCapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_ON_ALWAYS_FLASH, fire.aeMode)
        assertTrue(fire.bypassAeLock)
        assertFalse(sm.isFlashPrecaptureActive)
        assertTrue(sm.isCaptureInProgress)

        // Completion cleans up precapture cancel flag
        val cleanup = sm.onStillCaptureCompleted(fire.captureGen, Camera2FlashConstants.FLASH_STATE_FIRED)
        assertTrue((cleanup as FlashAction.CleanupAndRestorePreview).sendPrecaptureCancel)
        assertFalse(sm.isCaptureInProgress)
    }

    @Test
    fun `Manual exposure treats AUTO as OFF and falls back from FLASH_MODE_SINGLE to 150ms TORCH when unfired`() {
        val sm = FlashStateMachine()

        // Manual + AUTO -> treated as OFF (no flash)
        val manualAuto = sm.onShutterPressed(
            requestedMode = FlashMode.AUTO,
            hasFlashUnit = true,
            manualExposureEnabled = true,
            aeLocked = false,
            availableAeModes = allAeModes
        ) as FlashAction.FireStillCapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_OFF, manualAuto.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_OFF, manualAuto.flashMode)
        assertFalse(manualAuto.isManualSingleAttempt)
        sm.onStillCaptureCompleted(manualAuto.captureGen, Camera2FlashConstants.FLASH_STATE_READY)

        // Manual + ON (1st shot): tries FLASH_MODE_SINGLE first
        val firstShot = sm.onShutterPressed(
            requestedMode = FlashMode.ON,
            hasFlashUnit = true,
            manualExposureEnabled = true,
            aeLocked = false,
            availableAeModes = allAeModes
        ) as FlashAction.FireStillCapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_OFF, firstShot.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_SINGLE, firstShot.flashMode)
        assertTrue(firstShot.isManualSingleAttempt)
        assertFalse(sm.manualSingleFlashRejected)

        // HAL reports FLASH_STATE_READY (not FIRED) -> discard dark frame and trigger 150ms TORCH fallback
        val fallback = sm.onStillCaptureCompleted(firstShot.captureGen, Camera2FlashConstants.FLASH_STATE_READY)
        assertTrue(fallback is FlashAction.DiscardAndStartTorchFallback)
        val torchWarmup = fallback as FlashAction.DiscardAndStartTorchFallback
        assertEquals(Camera2FlashConstants.MANUAL_TORCH_WARMUP_MS, torchWarmup.warmupMs)
        assertTrue(sm.manualSingleFlashRejected)
        assertTrue(sm.isTorchActive)
        assertTrue(sm.isCaptureInProgress)
        assertTrue(sm.isFlashPrecaptureActive)

        // Preview during torch warmup carries FLASH_MODE_TORCH under CONTROL_AE_MODE_OFF
        val torchPreview = FlashRequestResolver.resolvePreviewRequest(
            requestedMode = FlashMode.ON,
            hasFlashUnit = true,
            manualExposureEnabled = true,
            aeLocked = false,
            availableAeModes = allAeModes,
            torchActive = sm.isTorchActive
        )
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_OFF, torchPreview.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_TORCH, torchPreview.flashMode)

        // After 150ms warmup -> fires still capture with FLASH_MODE_TORCH
        val torchCapture = sm.onTorchWarmupComplete(torchWarmup.captureGen) as FlashAction.FireStillCapture
        assertEquals(Camera2FlashConstants.CONTROL_AE_MODE_OFF, torchCapture.aeMode)
        assertEquals(Camera2FlashConstants.FLASH_MODE_TORCH, torchCapture.flashMode)
        assertTrue(sm.isTorchActive)
        assertFalse(sm.isFlashPrecaptureActive)

        // Capture completes -> immediately disables torch and restores preview
        val cleanup = sm.onStillCaptureCompleted(torchCapture.captureGen, Camera2FlashConstants.FLASH_STATE_FIRED)
        assertTrue((cleanup as FlashAction.CleanupAndRestorePreview).restorePreview)
        assertFalse(sm.isTorchActive)
        assertFalse(sm.isCaptureInProgress)
        assertTrue(sm.manualSingleFlashRejected)

        // 2nd Manual + ON shot on same lens goes directly to 150ms TORCH warmup without wasting a single-flash frame
        val secondShot = sm.onShutterPressed(
            requestedMode = FlashMode.ON,
            hasFlashUnit = true,
            manualExposureEnabled = true,
            aeLocked = false,
            availableAeModes = allAeModes
        )
        assertTrue(secondShot is FlashAction.StartManualTorchWarmup)
        assertTrue(sm.isTorchActive)
    }

    @Test
    fun `failure buffer-loss lens-switch and close reset all flash and torch state cleanly`() {
        val sm = FlashStateMachine()

        // Drive into manual torch fallback so manualSingleFlashRejected=true and isTorchActive=true
        val first = sm.onShutterPressed(FlashMode.ON, true, true, false, allAeModes) as FlashAction.FireStillCapture
        val fallback = sm.onStillCaptureCompleted(first.captureGen, Camera2FlashConstants.FLASH_STATE_READY)
            as FlashAction.DiscardAndStartTorchFallback
        val torchShot = sm.onTorchWarmupComplete(fallback.captureGen) as FlashAction.FireStillCapture
        assertTrue(sm.isTorchActive)

        // Simulate capture failure -> torch immediately off, state IDLE
        val failCleanup = sm.onStillCaptureFailedOrLost(torchShot.captureGen) as FlashAction.CleanupAndRestorePreview
        assertTrue(failCleanup.restorePreview)
        assertFalse(sm.isTorchActive)
        assertFalse(sm.isCaptureInProgress)
        assertTrue(sm.manualSingleFlashRejected)

        // Lens switch resets manualSingleFlashRejected AND lastAeState AND cancels active precapture
        val secondWarmup = sm.onShutterPressed(FlashMode.ON, true, true, false, allAeModes)
            as FlashAction.StartManualTorchWarmup
        val lensReset = sm.resetForLensSwitch()
        assertTrue(lensReset.restorePreview)
        assertFalse(sm.manualSingleFlashRejected)
        assertFalse(sm.isTorchActive)
        assertFalse(sm.isCaptureInProgress)
        assertNull(sm.lastAeState)
        // Old torch timer token is now stale and ignored
        assertEquals(FlashAction.NoOp, sm.onTorchWarmupComplete(secondWarmup.captureGen))

        // Close during active AE precapture resets cleanly and invalidates watchdog
        val precap = sm.onShutterPressed(FlashMode.ON, true, false, true, allAeModes)
            as FlashAction.StartAePrecapture
        val closeReset = sm.resetForClose()
        assertTrue(closeReset.sendPrecaptureCancel)
        assertFalse(sm.isCaptureInProgress)
        assertFalse(sm.isFlashPrecaptureActive)
        assertFalse(sm.shouldBypassAeLock)
        assertEquals(FlashAction.NoOp, sm.onPrecaptureWatchdogTimeout(precap.captureGen))
    }
}
