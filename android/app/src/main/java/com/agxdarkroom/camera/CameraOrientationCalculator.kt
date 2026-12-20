package com.agxdarkroom.camera

import kotlin.math.abs

/**
 * Deterministic pure-Kotlin orientation & EXIF calculator for Direct Camera2 captures.
 *
 * Follows Android Camera2 SENSOR_ORIENTATION specification:
 * - OrientationEventListener reports clockwise device rotation from natural portrait (0, 90, 180, 270):
 *     0°   = Portrait upright
 *     90°  = Reverse landscape (top of phone points right)
 *     180° = Upside-down portrait
 *     270° = Normal landscape (top of phone points left, shutter on right)
 * - Rear camera (BACK):  captureRotation = (sensorOrientation + deviceRotation + 360) % 360
 * - Front camera (FRONT): captureRotation = (sensorOrientation - deviceRotation + 360) % 360
 *   (front camera faces opposite direction, reversing device rotation sign)
 */
object CameraOrientationCalculator {
    const val ORIENTATION_UNKNOWN = -1
    const val DEFAULT_HYSTERESIS_DEG = 10

    // Exact android.media.ExifInterface.ORIENTATION_* values (pure ints for JVM unit tests)
    const val EXIF_ORIENTATION_NORMAL = 1
    const val EXIF_ORIENTATION_ROTATE_180 = 3
    const val EXIF_ORIENTATION_ROTATE_90 = 6
    const val EXIF_ORIENTATION_ROTATE_270 = 8

    fun normalizeRightAngle(degrees: Int): Int {
        val norm = ((degrees % 360) + 360) % 360
        return (((norm + 45) / 90) * 90) % 360
    }

    /**
     * Quantizes raw OrientationEventListener degrees [0..359] into {0, 90, 180, 270}
     * with hysteresis deadband so slight hand tilt near 45° does not flicker orientation.
     */
    fun quantizeWithHysteresis(
        rawDegrees: Int,
        currentQuantized: Int,
        hysteresisDeg: Int = DEFAULT_HYSTERESIS_DEG
    ): Int {
        val cur = normalizeRightAngle(currentQuantized)
        if (rawDegrees == ORIENTATION_UNKNOWN || rawDegrees < 0) return cur
        val deg = ((rawDegrees % 360) + 360) % 360
        var dist = abs(deg - cur)
        if (dist > 180) dist = 360 - dist
        if (dist < 45 + hysteresisDeg.coerceIn(0, 30)) {
            return cur
        }
        return normalizeRightAngle(deg)
    }

    /**
     * Computes exact clockwise rotation (0, 90, 180, 270) required to display the raw sensor buffer upright.
     */
    fun computeCaptureRotationDegrees(
        sensorOrientation: Int,
        deviceOrientationDegrees: Int,
        facing: LensFacing
    ): Int {
        val sensor = normalizeRightAngle(sensorOrientation)
        val device = normalizeRightAngle(deviceOrientationDegrees)
        return when (facing) {
            LensFacing.BACK -> (sensor + device + 360) % 360
            LensFacing.FRONT -> (sensor - device + 360) % 360
        }
    }

    fun rotationDegreesToExifOrientation(rotationDegrees: Int): Int =
        when (normalizeRightAngle(rotationDegrees)) {
            90 -> EXIF_ORIENTATION_ROTATE_90
            180 -> EXIF_ORIENTATION_ROTATE_180
            270 -> EXIF_ORIENTATION_ROTATE_270
            else -> EXIF_ORIENTATION_NORMAL
        }

    fun computeExifOrientation(
        sensorOrientation: Int,
        deviceOrientationDegrees: Int,
        facing: LensFacing
    ): Int = rotationDegreesToExifOrientation(
        computeCaptureRotationDegrees(sensorOrientation, deviceOrientationDegrees, facing)
    )

    /**
     * Smooth UI icon counter-rotation in degrees so Camera icons stay upright in place
     * without recreating the Camera2/GLSurfaceView session.
     * - device 0°   -> 0°
     * - device 90°  (rotated CW)  -> -90° (CCW)
     * - device 180° (upside down) -> 180°
     * - device 270° (rotated CCW) -> +90° (CW)
     */
    fun uiIconRotationDegrees(deviceOrientationDegrees: Int): Float =
        when (normalizeRightAngle(deviceOrientationDegrees)) {
            90 -> -90f
            180 -> 180f
            270 -> 90f
            else -> 0f
        }
}
