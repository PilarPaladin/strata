package com.agxdarkroom.data

import com.agxdarkroom.camera.LensFacing
import com.agxdarkroom.camera.VerifiedRawLens
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class NegativeMetadataResolverTest {

    private val s23PlusLenses = listOf(
        VerifiedRawLens(
            logicalCameraId = "0",
            physicalCameraId = "2",
            label = "0.6x",
            facing = LensFacing.BACK,
            focalLengthMm = 2.2f,
            rawMaxWidth = 4000,
            rawMaxHeight = 3000,
            minFocusDistance = 0f,
            isoMin = 50,
            isoMax = 3200,
            maxAnalogIso = 3200,
            exposureNsMin = 100_000L,
            exposureNsMax = 1_000_000_000L,
            evRangeMin = -20,
            evRangeMax = 20,
            evStepNumerator = 1,
            evStepDenominator = 10,
            sensorOrientation = 90,
            focalLength35mmEquiv = 13.0f
        ),
        VerifiedRawLens(
            logicalCameraId = "0",
            physicalCameraId = "0",
            label = "1x",
            facing = LensFacing.BACK,
            focalLengthMm = 5.4f,
            rawMaxWidth = 4080,
            rawMaxHeight = 3060,
            minFocusDistance = 10f,
            isoMin = 50,
            isoMax = 3200,
            maxAnalogIso = 3200,
            exposureNsMin = 100_000L,
            exposureNsMax = 1_000_000_000L,
            evRangeMin = -20,
            evRangeMax = 20,
            evStepNumerator = 1,
            evStepDenominator = 10,
            sensorOrientation = 90,
            focalLength35mmEquiv = 23.0f
        ),
        VerifiedRawLens(
            logicalCameraId = "1",
            physicalCameraId = null,
            label = "Front",
            facing = LensFacing.FRONT,
            focalLengthMm = 3.23f,
            rawMaxWidth = 4000,
            rawMaxHeight = 3000,
            minFocusDistance = 0f,
            isoMin = 50,
            isoMax = 3200,
            maxAnalogIso = 3200,
            exposureNsMin = 100_000L,
            exposureNsMax = 1_000_000_000L,
            evRangeMin = -20,
            evRangeMax = 20,
            evStepNumerator = 1,
            evStepDenominator = 10,
            sensorOrientation = 270,
            focalLength35mmEquiv = 26.0f
        )
    )

    @Test
    fun `ultrawide v6 capture with persisted baseEquivMm reports 13mm and scales with cropFactor`() {
        val uw = NegativeEntity(
            dngPath = "/uw.dng",
            focalLengthMm = 2.2f,
            baseEquivMm = 13.0f,
            cropFactor = 1.0f,
            fNumber = 2.2f,
            exposureTimeSec = 1f / 120f,
            iso = 100,
            width = 4000,
            height = 3000
        )
        assertEquals("13mm", NegativeMetadataResolver.formatEffectiveFocalLabel(uw, emptyList()))

        val uwCropped = uw.copy(cropFactor = 20f / 13f)
        assertEquals("20mm", NegativeMetadataResolver.formatEffectiveFocalLabel(uwCropped, emptyList()))

        val exifLine = NegativeMetadataResolver.buildLightboxExifLine(uw)
        assertEquals("f/2.2 · 1/120s · ISO 100 · 4000×3000", exifLine)
    }

    @Test
    fun `legacy v5 ultrawide and front captures resolve true 13mm and 26mm from physical focal length`() {
        val legacyUw = NegativeEntity(
            dngPath = "/legacy_uw.dng",
            focalLengthMm = 2.2f,
            baseEquivMm = 0f, // Pre-v6 row
            cropFactor = 1.0f
        )
        assertEquals(13.0f, NegativeMetadataResolver.resolveBaseEquivMm(legacyUw, s23PlusLenses), 0.01f)
        assertEquals("13mm", NegativeMetadataResolver.formatEffectiveFocalLabel(legacyUw, s23PlusLenses))

        val legacyFront = NegativeEntity(
            dngPath = "/legacy_front.dng",
            focalLengthMm = 3.23f,
            baseEquivMm = 0f,
            cropFactor = 1.0f
        )
        assertEquals(26.0f, NegativeMetadataResolver.resolveBaseEquivMm(legacyFront, s23PlusLenses), 0.01f)
        assertEquals("26mm", NegativeMetadataResolver.formatEffectiveFocalLabel(legacyFront, s23PlusLenses))

        val legacyMain35 = NegativeEntity(
            dngPath = "/legacy_main.dng",
            focalLengthMm = 5.4f,
            baseEquivMm = 0f,
            cropFactor = 35f / 23f
        )
        assertEquals("35mm", NegativeMetadataResolver.formatEffectiveFocalLabel(legacyMain35, s23PlusLenses))
    }

    @Test
    fun `unknown external DNG never fabricates 23mm`() {
        val fullFrameExternal = NegativeEntity(
            dngPath = "/leica.dng",
            focalLengthMm = 35.0f,
            baseEquivMm = 0f,
            cropFactor = 1.0f
        )
        assertEquals("35mm", NegativeMetadataResolver.formatEffectiveFocalLabel(fullFrameExternal, s23PlusLenses))

        val unknownPhoneExternal = NegativeEntity(
            dngPath = "/other_phone.dng",
            focalLengthMm = 1.54f,
            baseEquivMm = 0f,
            cropFactor = 1.0f
        )
        val label = NegativeMetadataResolver.formatEffectiveFocalLabel(unknownPhoneExternal, s23PlusLenses)
        assertEquals("1.5mm", label)
        assertFalse(label == "23mm")

        val zeroMetaExternal = NegativeEntity(
            dngPath = "/stripped.dng",
            focalLengthMm = 0f,
            baseEquivMm = 0f,
            cropFactor = 1.0f
        )
        assertNull(NegativeMetadataResolver.formatEffectiveFocalLabel(zeroMetaExternal, s23PlusLenses))
    }

    @Test
    fun `lightbox primary meta line includes accurate aspect ratio lens EV push-pull and bleach`() {
        val entity = NegativeEntity(
            dngPath = "/uw_pushed.dng",
            stockId = FilmStock.PORTRA_400.id,
            focalLengthMm = 2.2f,
            baseEquivMm = 13.0f,
            cropFactor = 1.0f,
            aspectRatioMode = AspectRatioPreset.RATIO_3_2.id,
            lensProfileId = LensProfile.SUMMILUX_35.id,
            exposureEv = 0.5f,
            pushPullStops = 1.0f,
            bleachBypass = 0.5f
        )
        val line = NegativeMetadataResolver.buildLightboxPrimaryMetaLine(
            entity = entity,
            deviceLenses = s23PlusLenses,
            dateTimeStr = "Dec 23, 2026 · 23:40"
        )
        assertEquals("Dec 23, 2026 · 23:40 · 13mm · 3:2 · Summilux 35 · +0.5 EV · Push +1 · Bleach 50%", line)

        // Monochrome stocks never report Bleach Bypass
        val trixLine = NegativeMetadataResolver.buildLightboxPrimaryMetaLine(
            entity = entity.copy(stockId = FilmStock.TRIX_400.id, pushPullStops = -1.5f),
            deviceLenses = s23PlusLenses,
            dateTimeStr = "Dec 23, 2026 · 23:40"
        )
        assertTrue(trixLine.contains("Pull -1.5"))
        assertFalse(trixLine.contains("Bleach"))
    }

    @Test
    fun `frame crop presets adapt cleanly to ultrawide 13mm and main 23mm`() {
        val uwPresets = NegativeMetadataResolver.frameCropPresetsFor(13.0f)
        assertEquals(listOf("13mm", "16mm", "20mm", "28mm"), uwPresets.map { it.first })
        assertEquals(1.0f, uwPresets[0].second, 1e-4f)
        assertEquals(20f / 13f, uwPresets[2].second, 1e-4f)

        val mainPresets = NegativeMetadataResolver.frameCropPresetsFor(23.0f)
        assertEquals(listOf("23mm", "28mm", "35mm", "50mm"), mainPresets.map { it.first })
        assertEquals(1.0f, mainPresets[0].second, 1e-4f)

        val ultraMainPresets = NegativeMetadataResolver.frameCropPresetsFor(24.0f)
        assertEquals(listOf("24mm", "28mm", "35mm", "50mm"), ultraMainPresets.map { it.first })
    }

    @Test
    fun `parses EXIF DateTimeOriginal cleanly and rejects malformed or zeroed dates`() {
        assertEquals(
            NegativeMetadataResolver.CalendarDate(2026, 12, 25),
            NegativeMetadataResolver.parseExifDateTimeOriginal("2026:12:25 18:45:09")
        )
        assertEquals(
            NegativeMetadataResolver.CalendarDate(1998, 7, 4),
            NegativeMetadataResolver.parseExifDateTimeOriginal("1998-07-04 09:10:11")
        )
        assertEquals(
            NegativeMetadataResolver.CalendarDate(2024, 2, 29),
            NegativeMetadataResolver.parseExifDateTimeOriginal("2024:02:29")
        )
        // Non-leap Feb 29, zeroed EXIF, out-of-range month/day, blank/null
        assertNull(NegativeMetadataResolver.parseExifDateTimeOriginal("2025:02:29 12:00:00"))
        assertNull(NegativeMetadataResolver.parseExifDateTimeOriginal("0000:00:00 00:00:00"))
        assertNull(NegativeMetadataResolver.parseExifDateTimeOriginal("2026:13:01 10:00:00"))
        assertNull(NegativeMetadataResolver.parseExifDateTimeOriginal("not-a-date"))
        assertNull(NegativeMetadataResolver.parseExifDateTimeOriginal(""))
        assertNull(NegativeMetadataResolver.parseExifDateTimeOriginal(null))
    }

    @Test
    fun `resolves quartz date stamp modes formats custom year fallback and EXIF rotation`() {
        val captureDate = NegativeMetadataResolver.CalendarDate(2026, 12, 25)

        val captureMode = NegativeMetadataResolver.resolveDateStampFields(
            mode = DateStampMode.CAPTURE_DATE.id,
            format = DateStampFormat.YY_MM_DD.id,
            customYear = 1998,
            captureDate = captureDate,
            exifOrientation = 6
        )
        assertEquals(DateStampMode.CAPTURE_DATE.id, captureMode.mode)
        assertEquals(2026, captureMode.year)
        assertEquals(12, captureMode.month)
        assertEquals(25, captureMode.day)
        assertEquals(90, captureMode.rotationDeg)
        assertEquals(
            "'26 12 25",
            NegativeMetadataResolver.formatDateStampPreviewText(
                captureMode.format, captureMode.year, captureMode.month, captureMode.day
            )
        )

        val retroMode = NegativeMetadataResolver.resolveDateStampFields(
            mode = DateStampMode.RETRO_CUSTOM_YEAR.id,
            format = DateStampFormat.DD_MM_YY.id,
            customYear = 1998,
            captureDate = captureDate,
            exifOrientation = 8
        )
        assertEquals(DateStampMode.RETRO_CUSTOM_YEAR.id, retroMode.mode)
        assertEquals(1998, retroMode.year)
        assertEquals(12, retroMode.month)
        assertEquals(25, retroMode.day)
        assertEquals(270, retroMode.rotationDeg)
        assertEquals(
            "25 12 '98",
            NegativeMetadataResolver.formatDateStampPreviewText(
                retroMode.format, retroMode.year, retroMode.month, retroMode.day
            )
        )
        assertEquals(
            "12 25 '98",
            NegativeMetadataResolver.formatDateStampPreviewText(
                DateStampFormat.MM_DD_YY.id, 1998, 12, 25
            )
        )

        // Missing file falls back to nativeDateTimeOriginal first, then capturedAtMs
        val fromNative = NegativeMetadataResolver.readDngCaptureDate(
            dngPath = "/nonexistent/sample.dng",
            fallbackCapturedAtMs = 1_700_000_000_000L,
            nativeDateTimeOriginal = "2004:08:15 21:00:00"
        )
        assertEquals(NegativeMetadataResolver.CalendarDate(2004, 8, 15), fromNative)

        // Epoch fallback (2023-11-14 UTC)
        val utcDate = NegativeMetadataResolver.calendarDateFromEpochMillis(
            epochMs = 1_700_000_000_000L,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals(NegativeMetadataResolver.CalendarDate(2023, 11, 14), utcDate)

        // Orientation mapping check
        assertEquals(0, AgxPipelineManager.exifOrientationToRotationDeg(1))
        assertEquals(90, AgxPipelineManager.exifOrientationToRotationDeg(6))
        assertEquals(180, AgxPipelineManager.exifOrientationToRotationDeg(3))
        assertEquals(270, AgxPipelineManager.exifOrientationToRotationDeg(8))
    }
}
