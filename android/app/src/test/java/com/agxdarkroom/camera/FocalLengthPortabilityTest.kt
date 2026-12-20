package com.agxdarkroom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocalLengthPortabilityTest {

    @Test
    fun `computes dynamic 35mm equivalent focal length and crop factor on Galaxy S23 Plus GN3`() {
        // S23+ main GN3 (1/1.56"): f = 5.4 mm, sensor = 8.16 x 6.12 mm (diag = 10.20 mm)
        val mainEquiv = FocalLengthMath.compute35mmEquivMm(5.4f, 8.16f, 6.12f)
        assertEquals(22.9076f, mainEquiv, 0.05f)
        val crop35 = FocalLengthMath.compute35mmCropFactor(mainEquiv)
        assertEquals(1.5278f, crop35, 0.01f)

        // S23+ ultrawide (IMX564): f = 2.2 mm, sensor = 5.60 x 4.20 mm (diag = 7.00 mm)
        val uwEquiv = FocalLengthMath.compute35mmEquivMm(2.2f, 5.60f, 4.20f)
        assertEquals(13.60f, uwEquiv, 0.05f)

        // S23+ 3x telephoto: f = 6.3 mm, sensor = 3.20 x 2.40 mm (diag = 4.00 mm) -> ~68 mm
        val teleEquiv = FocalLengthMath.compute35mmEquivMm(6.3f, 3.20f, 2.40f)
        assertTrue(teleEquiv > FocalLengthMath.MAX_BACK_RAW_EQUIV_35MM)
    }

    @Test
    fun `includes S23 Ultra HP2 6_3mm main lens while excluding 3x telephoto via 35mm equiv`() {
        // Galaxy S23 Ultra / S24 Ultra 200MP HP2 (1/1.3"): f = 6.3 mm (exceeds old hardcoded 5.5mm!),
        // physical sensor ~9.80 x 7.35 mm -> f_35mm = 22.25 mm (<= 32mm -> MUST BE INCLUDED as 1x!)
        val candidates = listOf(
            RawLensCandidate(
                logicalCameraId = "0",
                physicalCameraId = "2",
                facing = LensFacing.BACK,
                focalLengthMm = 6.3f,
                hasRawCapability = true,
                rawMaxWidth = 4000,
                rawMaxHeight = 3000,
                sensorPhysicalWidthMm = 9.80f,
                sensorPhysicalHeightMm = 7.35f
            ),
            RawLensCandidate(
                logicalCameraId = "0",
                physicalCameraId = "5",
                facing = LensFacing.BACK,
                focalLengthMm = 2.2f,
                hasRawCapability = true,
                rawMaxWidth = 4000,
                rawMaxHeight = 3000,
                sensorPhysicalWidthMm = 5.60f,
                sensorPhysicalHeightMm = 4.20f
            ),
            RawLensCandidate(
                logicalCameraId = "0",
                physicalCameraId = "6",
                facing = LensFacing.BACK,
                focalLengthMm = 6.7f,
                hasRawCapability = true,
                rawMaxWidth = 4000,
                rawMaxHeight = 3000,
                sensorPhysicalWidthMm = 4.00f,
                sensorPhysicalHeightMm = 3.00f // diag = 5.0mm -> f_35mm = 58.0mm -> EXCLUDED
            )
        )

        val verified = RawLensFilter.filterRawLenses(candidates)
        assertEquals(listOf("0.6x", "1x"), verified.map { it.label })
        assertFalse(verified.any { it.physicalCameraId == "6" })

        val main = verified.first { it.label == "1x" }
        assertEquals("2", main.physicalCameraId)
        assertEquals(22.25f, main.focalLength35mmEquiv, 0.1f)
        // 35mm default crop for 22.25mm HP2 main = 35 / 22.25 = 1.573x
        assertEquals(35.0f / main.focalLength35mmEquiv, main.default35mmCropFactor, 0.005f)
    }

    @Test
    fun `handles S24 S25 and 1-inch flagship sensors cleanly with dynamic preset crop factors`() {
        // S24 / S25 main: f = 5.4 mm, 8.16 x 6.12 mm -> ~22.9 mm
        val s25Equiv = FocalLengthMath.compute35mmEquivMm(5.4f, 8.16f, 6.12f)
        assertEquals(1.0f, FocalLengthPreset.MM_23.cropFactorFor(s25Equiv), 1e-4f)
        assertEquals(28f / s25Equiv, FocalLengthPreset.MM_28.cropFactorFor(s25Equiv), 1e-4f)
        assertEquals(35f / s25Equiv, FocalLengthPreset.MM_35.cropFactorFor(s25Equiv), 1e-4f)
        assertEquals(50f / s25Equiv, FocalLengthPreset.MM_50.cropFactorFor(s25Equiv), 1e-4f)

        // 1-inch sensor phone (e.g. 23mm equiv with f = 8.7mm on 13.1 x 9.8mm sensor)
        val oneInch = RawLensCandidate(
            logicalCameraId = "0",
            physicalCameraId = "2",
            facing = LensFacing.BACK,
            focalLengthMm = 8.7f,
            hasRawCapability = true,
            rawMaxWidth = 4096,
            rawMaxHeight = 3072,
            sensorPhysicalWidthMm = 13.1f,
            sensorPhysicalHeightMm = 9.8f
        )
        val verified = RawLensFilter.filterRawLenses(listOf(oneInch))
        assertEquals(1, verified.size)
        assertEquals("1x", verified.first().label)
        assertTrue(verified.first().focalLength35mmEquiv in 22.0f..24.0f)
    }
}
