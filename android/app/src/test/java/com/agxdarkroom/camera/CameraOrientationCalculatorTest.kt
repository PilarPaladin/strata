package com.agxdarkroom.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraOrientationCalculatorTest {

    @Test
    fun `rear camera sensorOrientation 90 produces upright EXIF across 0 90 180 270`() {
        // Portrait upright (0 deg): rear sensor top is left edge -> rotate 90 deg CW
        assertEquals(
            90,
            CameraOrientationCalculator.computeCaptureRotationDegrees(90, 0, LensFacing.BACK)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_90,
            CameraOrientationCalculator.computeExifOrientation(90, 0, LensFacing.BACK)
        )

        // Reverse landscape (90 deg CW): sensor top points down -> rotate 180 deg
        assertEquals(
            180,
            CameraOrientationCalculator.computeCaptureRotationDegrees(90, 90, LensFacing.BACK)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_180,
            CameraOrientationCalculator.computeExifOrientation(90, 90, LensFacing.BACK)
        )

        // Upside-down portrait (180 deg): sensor top is right edge -> rotate 270 deg CW
        assertEquals(
            270,
            CameraOrientationCalculator.computeCaptureRotationDegrees(90, 180, LensFacing.BACK)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_270,
            CameraOrientationCalculator.computeExifOrientation(90, 180, LensFacing.BACK)
        )

        // Normal landscape (270 deg CW / 90 deg CCW): sensor top points up -> 0 deg (NORMAL)
        assertEquals(
            0,
            CameraOrientationCalculator.computeCaptureRotationDegrees(90, 270, LensFacing.BACK)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_NORMAL,
            CameraOrientationCalculator.computeExifOrientation(90, 270, LensFacing.BACK)
        )
    }

    @Test
    fun `front mirrored camera sensorOrientation 270 reverses device angle across 0 90 180 270`() {
        // Portrait upright (0 deg): (270 - 0 + 360) % 360 = 270 -> ROTATE_270
        assertEquals(
            270,
            CameraOrientationCalculator.computeCaptureRotationDegrees(270, 0, LensFacing.FRONT)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_270,
            CameraOrientationCalculator.computeExifOrientation(270, 0, LensFacing.FRONT)
        )

        // Reverse landscape (90 deg CW): (270 - 90 + 360) % 360 = 180 -> ROTATE_180
        assertEquals(
            180,
            CameraOrientationCalculator.computeCaptureRotationDegrees(270, 90, LensFacing.FRONT)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_180,
            CameraOrientationCalculator.computeExifOrientation(270, 90, LensFacing.FRONT)
        )

        // Upside-down portrait (180 deg): (270 - 180 + 360) % 360 = 90 -> ROTATE_90
        assertEquals(
            90,
            CameraOrientationCalculator.computeCaptureRotationDegrees(270, 180, LensFacing.FRONT)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_ROTATE_90,
            CameraOrientationCalculator.computeExifOrientation(270, 180, LensFacing.FRONT)
        )

        // Normal landscape (270 deg CW / 90 deg CCW): (270 - 270 + 360) % 360 = 0 -> NORMAL
        assertEquals(
            0,
            CameraOrientationCalculator.computeCaptureRotationDegrees(270, 270, LensFacing.FRONT)
        )
        assertEquals(
            CameraOrientationCalculator.EXIF_ORIENTATION_NORMAL,
            CameraOrientationCalculator.computeExifOrientation(270, 270, LensFacing.FRONT)
        )
    }

    @Test
    fun `hysteresis prevents flicker near 45 deg and preserves state on unknown orientation`() {
        // Currently at 0 deg: 50 deg is within 45 + 10 hysteresis deadband -> stays 0
        assertEquals(0, CameraOrientationCalculator.quantizeWithHysteresis(50, currentQuantized = 0))
        // 310 deg is 50 deg away across 0/360 wrap -> stays 0
        assertEquals(0, CameraOrientationCalculator.quantizeWithHysteresis(310, currentQuantized = 0))
        // 56 deg exceeds 45 + 10 threshold -> transitions cleanly to 90
        assertEquals(90, CameraOrientationCalculator.quantizeWithHysteresis(56, currentQuantized = 0))
        // 300 deg is 60 deg away -> transitions cleanly to 270
        assertEquals(270, CameraOrientationCalculator.quantizeWithHysteresis(300, currentQuantized = 0))
        // Flat phone ORIENTATION_UNKNOWN (-1) keeps last known orientation
        assertEquals(270, CameraOrientationCalculator.quantizeWithHysteresis(-1, currentQuantized = 270))
    }

    @Test
    fun `ui icon rotation counter-rotates smoothly for all four orientations`() {
        assertEquals(0f, CameraOrientationCalculator.uiIconRotationDegrees(0), 1e-4f)
        assertEquals(-90f, CameraOrientationCalculator.uiIconRotationDegrees(90), 1e-4f)
        assertEquals(180f, CameraOrientationCalculator.uiIconRotationDegrees(180), 1e-4f)
        assertEquals(90f, CameraOrientationCalculator.uiIconRotationDegrees(270), 1e-4f)
    }
}
