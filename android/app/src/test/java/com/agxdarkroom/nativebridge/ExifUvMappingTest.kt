package com.agxdarkroom.nativebridge

import org.junit.Assert.assertEquals
import org.junit.Test

class ExifUvMappingTest {

    @Test
    fun `mapDisplayUvToSensorUv handles all EXIF orientations 1 2 3 4 6 8 accurately`() {
        // Orientation 1 (0 deg): identity
        assertUv(0.2f, 0.7f, AgxPipelineManager.mapDisplayUvToSensorUv(0.2f, 0.7f, 1))

        // Orientation 2 (Flip H): (u, v) -> (1 - u, v)
        assertUv(0.8f, 0.7f, AgxPipelineManager.mapDisplayUvToSensorUv(0.2f, 0.7f, 2))

        // Orientation 3 (180 deg): (u, v) -> (1 - u, 1 - v)
        assertUv(0.8f, 0.3f, AgxPipelineManager.mapDisplayUvToSensorUv(0.2f, 0.7f, 3))

        // Orientation 4 (Flip V): (u, v) -> (u, 1 - v)
        assertUv(0.2f, 0.3f, AgxPipelineManager.mapDisplayUvToSensorUv(0.2f, 0.7f, 4))

        // Orientation 6 (90 deg CW display / standard S23+ portrait):
        // Display top-left (0, 0) comes from sensor bottom-left (0, 1)
        assertUv(0.0f, 1.0f, AgxPipelineManager.mapDisplayUvToSensorUv(0.0f, 0.0f, 6))
        // Display top-right (1, 0) comes from sensor top-left (0, 0)
        assertUv(0.0f, 0.0f, AgxPipelineManager.mapDisplayUvToSensorUv(1.0f, 0.0f, 6))
        // Interior point (0.2, 0.7) -> (0.7, 0.8)
        assertUv(0.7f, 0.8f, AgxPipelineManager.mapDisplayUvToSensorUv(0.2f, 0.7f, 6))

        // Orientation 8 (270 deg CW display / front portrait or upside-down portrait):
        // Display top-left (0, 0) comes from sensor top-right (1, 0)
        assertUv(1.0f, 0.0f, AgxPipelineManager.mapDisplayUvToSensorUv(0.0f, 0.0f, 8))
        // Display bottom-left (0, 1) comes from sensor top-left (0, 0)
        assertUv(0.0f, 0.0f, AgxPipelineManager.mapDisplayUvToSensorUv(0.0f, 1.0f, 8))
        // Interior point (0.2, 0.7) -> (0.3, 0.2)
        assertUv(0.3f, 0.2f, AgxPipelineManager.mapDisplayUvToSensorUv(0.2f, 0.7f, 8))
    }

    @Test
    fun `display-to-sensor and sensor-to-display UV transforms roundtrip cleanly across all orientations`() {
        val orientations = listOf(1, 2, 3, 4, 6, 8)
        val samples = listOf(0.0f to 0.0f, 1.0f to 0.0f, 0.0f to 1.0f, 0.23f to 0.79f, 0.5f to 0.5f)
        for (orient in orientations) {
            for ((u, v) in samples) {
                val (su, sv) = AgxPipelineManager.mapDisplayUvToSensorUv(u, v, orient)
                val (du, dv) = AgxPipelineManager.mapSensorUvToDisplayUv(su, sv, orient)
                assertEquals("u roundtrip failed for orient=$orient", u, du, 1e-5f)
                assertEquals("v roundtrip failed for orient=$orient", v, dv, 1e-5f)
            }
        }
    }

    @Test
    fun `transformCrystalsSensorToDisplay rotates XY microns and preserves Z depth and metadata`() {
        // Sensor-native crystal at (x=12um, y=48um, z=9.5um) in a 60x60 um patch -> nx=0.2, ny=0.8
        val sensorPacked = floatArrayOf(
            12.0f, 48.0f, 9.5f, 0.35f, 2.0f, 1.0f, 0.75f, 1.0f
        )

        // Orientation 6 (90 CW): display (1 - ny, nx) = (0.2, 0.2) -> (12.0, 12.0) um
        val rot6 = AgxPipelineManager.transformCrystalsSensorToDisplay(sensorPacked, 60f, 60f, 6)
        assertEquals(12.0f, rot6[MicroscopeSlabData.OFFSET_X_UM], 1e-4f)
        assertEquals(12.0f, rot6[MicroscopeSlabData.OFFSET_Y_UM], 1e-4f)
        assertEquals(9.5f, rot6[MicroscopeSlabData.OFFSET_Z_UM], 1e-4f)
        assertEquals(0.35f, rot6[MicroscopeSlabData.OFFSET_RADIUS_UM], 1e-4f)
        assertEquals(2.0f, rot6[MicroscopeSlabData.OFFSET_LAYER_INDEX], 1e-4f)
        assertEquals(1.0f, rot6[MicroscopeSlabData.OFFSET_EXPOSED_FLAG], 1e-4f)
        assertEquals(0.75f, rot6[MicroscopeSlabData.OFFSET_DYE_OPACITY], 1e-4f)
        assertEquals(1.0f, rot6[MicroscopeSlabData.OFFSET_STRATUM_INDEX], 1e-4f)

        // Orientation 3 (180): display (1 - nx, 1 - ny) = (0.8, 0.2) -> (48.0, 12.0) um
        val rot3 = AgxPipelineManager.transformCrystalsSensorToDisplay(sensorPacked, 60f, 60f, 3)
        assertEquals(48.0f, rot3[MicroscopeSlabData.OFFSET_X_UM], 1e-4f)
        assertEquals(12.0f, rot3[MicroscopeSlabData.OFFSET_Y_UM], 1e-4f)

        // Orientation 8 (270 CW): display (ny, 1 - nx) = (0.8, 0.8) -> (48.0, 48.0) um
        val rot8 = AgxPipelineManager.transformCrystalsSensorToDisplay(sensorPacked, 60f, 60f, 8)
        assertEquals(48.0f, rot8[MicroscopeSlabData.OFFSET_X_UM], 1e-4f)
        assertEquals(48.0f, rot8[MicroscopeSlabData.OFFSET_Y_UM], 1e-4f)
    }

    @Test
    fun `lens profile resolveForStock handles Auto-Pair preference id cleanly`() {
        assertEquals(
            LensProfile.SUMMILUX_35,
            LensProfile.resolveForStock(LensProfile.AUTO_PAIR_PREF_ID, FilmStock.PORTRA_400.id)
        )
        assertEquals(
            LensProfile.SUPER_SPEED_35,
            LensProfile.resolveForStock(LensProfile.AUTO_PAIR_PREF_ID, FilmStock.CINESTILL_800T.id)
        )
        assertEquals(
            LensProfile.NATIVE_OFF,
            LensProfile.resolveForStock(LensProfile.NATIVE_OFF.id, FilmStock.PORTRA_400.id)
        )
        assertEquals(
            LensProfile.BIOGON_35,
            LensProfile.resolveForStock(LensProfile.BIOGON_35.id, FilmStock.PORTRA_400.id)
        )
    }

    private fun assertUv(expectedU: Float, expectedV: Float, actual: Pair<Float, Float>) {
        assertEquals(expectedU, actual.first, 1e-5f)
        assertEquals(expectedV, actual.second, 1e-5f)
    }
}
