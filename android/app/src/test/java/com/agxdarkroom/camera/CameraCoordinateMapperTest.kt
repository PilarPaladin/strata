package com.agxdarkroom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CameraCoordinateMapperTest {

    @Test
    fun fitCenterScaleLetterboxes4x3SensorOnTallPortraitViewport() {
        // S23+ portrait viewfinder box ~1080x1800 (aspect 0.60) showing 4:3 sensor rotated 90 deg (aspect 0.75)
        val scale = CameraCoordinateMapper.computeFitCenterScale(
            viewportWidth = 1080,
            viewportHeight = 1800,
            bufferWidth = 1920,
            bufferHeight = 1440,
            sensorOrientation = 90
        )
        assertEquals(1.0f, scale.scaleX, 1e-4f)
        assertEquals(0.8f, scale.scaleY, 1e-4f) // 0.60 / 0.75 = 0.80 -> 1080x1440 exact 3:4 frame
    }

    @Test
    fun tapOutsideLetterboxReturnsNullAndInsideMapsNormalized() {
        // 1080x1800 viewport with 1080x1440 fitted content -> top/bottom bars are 180px each
        assertNull(
            CameraCoordinateMapper.mapViewportTapToPreviewNorm(
                tapX = 540f, tapY = 50f,
                viewportWidth = 1080, viewportHeight = 1800,
                bufferWidth = 1920, bufferHeight = 1440,
                sensorOrientation = 90
            )
        )
        val topLeft = CameraCoordinateMapper.mapViewportTapToPreviewNorm(
            tapX = 0f, tapY = 180f,
            viewportWidth = 1080, viewportHeight = 1800,
            bufferWidth = 1920, bufferHeight = 1440,
            sensorOrientation = 90
        )
        assertNotNull(topLeft)
        assertEquals(0f, topLeft!!.x, 1e-4f)
        assertEquals(0f, topLeft.y, 1e-4f)

        val center = CameraCoordinateMapper.mapViewportTapToPreviewNorm(
            tapX = 540f, tapY = 900f,
            viewportWidth = 1080, viewportHeight = 1800,
            bufferWidth = 1920, bufferHeight = 1440,
            sensorOrientation = 90
        )
        assertNotNull(center)
        assertEquals(0.5f, center!!.x, 1e-4f)
        assertEquals(0.5f, center.y, 1e-4f)
    }

    @Test
    fun rear90DegOrientationMapsPortraitTapToSensorArray() {
        // Rear S23+ sensorOrientation=90: portrait top-left (0,0) -> sensor (0,1); bottom-right (1,1) -> sensor (1,0)
        val tl = CameraCoordinateMapper.mapViewToSensorNorm(0f, 0f, sensorOrientation = 90, isFrontFacing = false)
        assertEquals(0f, tl.x, 1e-4f)
        assertEquals(1f, tl.y, 1e-4f)

        val tr = CameraCoordinateMapper.mapViewToSensorNorm(1f, 0f, sensorOrientation = 90, isFrontFacing = false)
        assertEquals(0f, tr.x, 1e-4f)
        assertEquals(0f, tr.y, 1e-4f)

        val bl = CameraCoordinateMapper.mapViewToSensorNorm(0f, 1f, sensorOrientation = 90, isFrontFacing = false)
        assertEquals(1f, bl.x, 1e-4f)
        assertEquals(1f, bl.y, 1e-4f)
    }

    @Test
    fun front270DegMirrorsHorizontallyBeforeRotation() {
        // Front camera (270 deg, mirrored): portrait top-left (0,0) -> mirrored x=1, y=0 -> 270 deg (1-y, x) = (1, 1)
        val tl = CameraCoordinateMapper.mapViewToSensorNorm(0f, 0f, sensorOrientation = 270, isFrontFacing = true)
        assertEquals(1f, tl.x, 1e-4f)
        assertEquals(1f, tl.y, 1e-4f)
    }

    @Test
    fun choosePreviewSizePrefersAspectMatched4x3Under3648() {
        val sizes = listOf(4080 to 3060, 3648 to 2736, 1920 to 1440, 1440 to 1080)
        val chosen = CameraCoordinateMapper.choosePreviewSize(sizes, rawWidth = 4080, rawHeight = 3060)
        assertEquals(3648 to 2736, chosen)
    }

    @Test
    fun zoomedTapMapsIntoCentralSubregionOfSensor() {
        // 2x digital zoom: tapping the top-left of the preview maps to (0.25, 0.25) instead of (0, 0)
        val pt = CameraCoordinateMapper.mapViewportTapToPreviewNorm(
            tapX = 0f, tapY = 180f,
            viewportWidth = 1080, viewportHeight = 1800,
            bufferWidth = 1920, bufferHeight = 1440,
            sensorOrientation = 90,
            zoomFactor = 2.0f
        )
        assertNotNull(pt)
        assertEquals(0.25f, pt!!.x, 1e-4f)
        assertEquals(0.25f, pt.y, 1e-4f)
    }

    @Test
    fun centerCropScaleFillsSquareAndTallFramesCleanly() {
        // 1:1 square viewport showing 3:4 portrait preview -> fills width (1.0), crops height (4/3 = 1.3333)
        val sq = CameraCoordinateMapper.computeCenterCropScale(
            viewportWidth = 1080,
            viewportHeight = 1080,
            bufferWidth = 1920,
            bufferHeight = 1440,
            sensorOrientation = 90
        )
        assertEquals(1.0f, sq.scaleX, 1e-4f)
        assertEquals(4f / 3f, sq.scaleY, 1e-4f)

        // 9:16 tall viewport showing 3:4 portrait preview -> fills height (1.0), crops width (0.75 / 0.5625 = 4/3)
        val tall = CameraCoordinateMapper.computeCenterCropScale(
            viewportWidth = 1080,
            viewportHeight = 1920,
            bufferWidth = 1920,
            bufferHeight = 1440,
            sensorOrientation = 90
        )
        assertEquals(4f / 3f, tall.scaleX, 1e-4f)
        assertEquals(1.0f, tall.scaleY, 1e-4f)

        // Center tap always maps to (0.5, 0.5)
        val center = CameraCoordinateMapper.mapViewportTapToPreviewNormCenterCrop(
            tapX = 540f,
            tapY = 540f,
            viewportWidth = 1080,
            viewportHeight = 1080,
            bufferWidth = 1920,
            bufferHeight = 1440,
            sensorOrientation = 90
        )
        assertNotNull(center)
        assertEquals(0.5f, center!!.x, 1e-4f)
        assertEquals(0.5f, center.y, 1e-4f)
    }
}
