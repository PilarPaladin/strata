package com.agxdarkroom.data

import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.DateStampFormat
import com.agxdarkroom.nativebridge.DateStampMode
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import com.agxdarkroom.nativebridge.MicroscopeSlabData
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkroomDatabaseV3Test {

    @Test
    fun `negative entity v5 defaults match virtual film roll native optics aspect and lab chemistry invariants`() {
        val entity = NegativeEntity(dngPath = "/data/user/0/com.pilarpaladin.strata/files/negatives/STRATA_20261221_072000.dng")

        assertEquals(NegativeEntity.STATUS_VIRTUAL_ROLL, entity.autoDevelopStatus)
        assertEquals(FilmStock.PORTRA_400.id, entity.stockId)
        assertEquals(WbMode.ASSISTED_STOCK_NATIVE.id, entity.wbMode)
        assertEquals(0.0f, entity.exposureEv, 1e-5f)
        assertEquals(1.0f, entity.halationStrength, 1e-5f)
        assertEquals(1.0f, entity.grainStrength, 1e-5f)
        assertEquals(0.0f, entity.tempShiftK, 1e-5f)
        assertEquals(0.0f, entity.tintShift, 1e-5f)
        assertEquals(0.0f, entity.enlargerC, 1e-5f)
        assertEquals(0.0f, entity.enlargerM, 1e-5f)
        assertEquals(0.0f, entity.enlargerY, 1e-5f)
        assertEquals(1.0f, entity.cropFactor, 1e-5f)
        assertEquals(EmulsionMode.HYBRID.id, entity.emulsionMode)
        assertEquals(LensProfile.NATIVE_OFF.id, entity.lensProfileId)
        assertEquals(2.0f, entity.opticalStopF, 1e-5f)
        assertEquals(AspectRatioPreset.NATIVE_4_3.id, entity.aspectRatioMode)
        assertEquals(0.0f, entity.pushPullStops, 1e-5f)
        assertEquals(0.0f, entity.bleachBypass, 1e-5f)
        assertEquals(0.0f, entity.blackPoint, 1e-5f)
        assertEquals(0.0f, entity.baseEquivMm, 1e-5f)
        assertEquals(DateStampMode.OFF.id, entity.dateStampMode)
        assertEquals(DateStampFormat.YY_MM_DD.id, entity.dateStampFormat)
        assertEquals(DarkroomRenderRequest.DEFAULT_DATE_STAMP_YEAR, entity.dateStampCustomYear)
        assertEquals(0, entity.rotateQuarterTurns)
        assertFalse(entity.flipHorizontal)
        assertEquals(0.0f, entity.straightenDegrees, 1e-5f)
        assertEquals(0.0f, entity.cropLeft, 1e-5f)
        assertEquals(0.0f, entity.cropTop, 1e-5f)
        assertEquals(1.0f, entity.cropRight, 1e-5f)
        assertEquals(1.0f, entity.cropBottom, 1e-5f)
        assertEquals(0.0f, entity.vignetteStrength, 1e-5f)
        assertNull(entity.negativeThumbPath)
        assertNull(entity.positiveThumbPath)
    }

    @Test
    fun `negative recipe round trips lens stop crop aspect ratio lab chemistry and enforces WB enlarger separation`() {
        val entity = NegativeEntity(
            id = 42L,
            dngPath = "/neg.dng",
            stockId = FilmStock.CINESTILL_800T.id,
            wbMode = WbMode.PURE_ANALOG_ENLARGER.id,
            exposureEv = 1.25f,
            halationStrength = 1.6f,
            grainStrength = 1.15f,
            tempShiftK = 900f,
            tintShift = 0.2f,
            enlargerC = -0.35f,
            enlargerM = 0.25f,
            enlargerY = 0.50f,
            cropFactor = 1.52f,
            emulsionMode = EmulsionMode.MONTE_CARLO.id,
            lensProfileId = LensProfile.SUPER_SPEED_35.id,
            opticalStopF = 1.4f,
            aspectRatioMode = AspectRatioPreset.RATIO_3_2.id,
            pushPullStops = 2.0f,
            bleachBypass = 0.65f,
            blackPoint = 0.35f
        )

        val recipe = entity.toRecipe()
        val req = recipe.toRenderRequest(
            xrayStage = XRayStage.PASS1_5_LENS_OPTICS,
            previewMaxLongEdge = 1600
        )

        assertEquals(FilmStock.CINESTILL_800T, req.stock)
        assertEquals(WbMode.PURE_ANALOG_ENLARGER, req.wbMode)
        assertEquals(EmulsionMode.MONTE_CARLO, req.emulsionMode)
        assertEquals(XRayStage.PASS1_5_LENS_OPTICS, req.xrayStage)
        assertEquals(1.25f, req.exposureEv, 1e-5f)
        assertEquals(1.6f, req.halationStrength, 1e-5f)
        assertEquals(1.15f, req.grainStrength, 1e-5f)
        // Pure Analog mode zeroes temp/tint and preserves CMY enlarger filtration
        assertEquals(0.0f, req.tempShiftK, 1e-5f)
        assertEquals(0.0f, req.tintShift, 1e-5f)
        assertEquals(-0.35f, req.enlargerC, 1e-5f)
        assertEquals(0.25f, req.enlargerM, 1e-5f)
        assertEquals(0.50f, req.enlargerY, 1e-5f)
        assertEquals(LensProfile.SUPER_SPEED_35.id, req.lensProfileId)
        assertEquals(1.4f, req.opticalStopF, 1e-5f)
        assertEquals(1.52f, req.cropFactor, 1e-5f)
        assertEquals(AspectRatioPreset.RATIO_3_2.id, req.aspectRatioMode)
        assertEquals(1600, req.previewMaxLongEdge)
        assertEquals(2.0f, req.pushPullStops, 1e-5f)
        assertEquals(0.65f, req.bleachBypass, 1e-5f)
        assertEquals(0.35f, req.blackPoint, 1e-5f)

        // Clamping sanity for extreme values (high and low bounds including Lab Photochemistry)
        val clampedHigh = NegativeRecipe(
            exposureEv = 9.0f,
            opticalStopF = 0.5f,
            cropFactor = 12.0f,
            lensProfileId = 99,
            aspectRatioMode = 99,
            pushPullStops = 6.5f,
            bleachBypass = 2.5f,
            blackPoint = 4.0f
        ).clamped()
        assertEquals(3.0f, clampedHigh.exposureEv, 1e-5f)
        assertEquals(1.4f, clampedHigh.opticalStopF, 1e-5f)
        assertEquals(4.0f, clampedHigh.cropFactor, 1e-5f)
        assertEquals(LensProfile.NATIVE_OFF.id, clampedHigh.lensProfileId)
        assertEquals(AspectRatioPreset.NATIVE_4_3.id, clampedHigh.aspectRatioMode)
        assertEquals(3.0f, clampedHigh.pushPullStops, 1e-5f)
        assertEquals(1.0f, clampedHigh.bleachBypass, 1e-5f)
        assertEquals(1.0f, clampedHigh.blackPoint, 1e-5f)

        val clampedLow = NegativeRecipe(
            pushPullStops = -5.0f,
            bleachBypass = -0.4f,
            blackPoint = -2.0f
        ).clamped()
        assertEquals(-2.0f, clampedLow.pushPullStops, 1e-5f)
        assertEquals(0.0f, clampedLow.bleachBypass, 1e-5f)
        assertEquals(-0.5f, clampedLow.blackPoint, 1e-5f)
        val clampedReq = clampedLow.toRenderRequest()
        assertEquals(-2.0f, clampedReq.pushPullStops, 1e-5f)
        assertEquals(0.0f, clampedReq.bleachBypass, 1e-5f)
        assertEquals(-0.5f, clampedReq.blackPoint, 1e-5f)
    }

    @Test
    fun `migrations 2 to 10 cover all v3 through v10 columns cleanly and contiguously`() {
        assertEquals(10, DarkroomDatabase.SCHEMA_VERSION)
        val joined23 = DarkroomDatabase.MIGRATION_2_3_STATEMENTS.joinToString("\n")

        val expectedColumns23 = listOf(
            "wbMode INTEGER NOT NULL DEFAULT 0",
            "exposureEv REAL NOT NULL DEFAULT 0.0",
            "halationStrength REAL NOT NULL DEFAULT 1.0",
            "grainStrength REAL NOT NULL DEFAULT 1.0",
            "tempShiftK REAL NOT NULL DEFAULT 0.0",
            "tintShift REAL NOT NULL DEFAULT 0.0",
            "enlargerC REAL NOT NULL DEFAULT 0.0",
            "enlargerM REAL NOT NULL DEFAULT 0.0",
            "enlargerY REAL NOT NULL DEFAULT 0.0",
            "emulsionMode INTEGER NOT NULL DEFAULT 0",
            "lensProfileId INTEGER NOT NULL DEFAULT 0",
            "opticalStopF REAL NOT NULL DEFAULT 2.0",
            "negativeThumbPath TEXT",
            "positiveThumbPath TEXT"
        )
        for (colDef in expectedColumns23) {
            assertTrue("Missing v2->v3 migration DDL for $colDef", joined23.contains("ADD COLUMN $colDef"))
        }
        assertTrue(joined23.contains("SET positiveThumbPath = thumbnailPath"))

        val joined34 = DarkroomDatabase.MIGRATION_3_4_STATEMENTS.joinToString("\n")
        assertTrue(
            "Missing v3->v4 migration DDL for aspectRatioMode",
            joined34.contains("ALTER TABLE negatives ADD COLUMN aspectRatioMode INTEGER NOT NULL DEFAULT 0")
        )

        val joined45 = DarkroomDatabase.MIGRATION_4_5_STATEMENTS.joinToString("\n")
        assertTrue(
            "Missing v4->v5 migration DDL for pushPullStops",
            joined45.contains("ALTER TABLE negatives ADD COLUMN pushPullStops REAL NOT NULL DEFAULT 0.0")
        )
        assertTrue(
            "Missing v4->v5 migration DDL for bleachBypass",
            joined45.contains("ALTER TABLE negatives ADD COLUMN bleachBypass REAL NOT NULL DEFAULT 0.0")
        )
        assertEquals(4, DarkroomDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, DarkroomDatabase.MIGRATION_4_5.endVersion)

        val joined56 = DarkroomDatabase.MIGRATION_5_6_STATEMENTS.joinToString("\n")
        assertTrue(
            "Missing v5->v6 migration DDL for baseEquivMm",
            joined56.contains("ALTER TABLE negatives ADD COLUMN baseEquivMm REAL NOT NULL DEFAULT 0.0")
        )
        assertEquals(5, DarkroomDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, DarkroomDatabase.MIGRATION_5_6.endVersion)

        val joined67 = DarkroomDatabase.MIGRATION_6_7_STATEMENTS.joinToString("\n")
        assertTrue(
            "Missing v6->v7 migration DDL for blackPoint",
            joined67.contains("ALTER TABLE negatives ADD COLUMN blackPoint REAL NOT NULL DEFAULT 0.0")
        )
        assertEquals(6, DarkroomDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, DarkroomDatabase.MIGRATION_6_7.endVersion)

        val joined78 = DarkroomDatabase.MIGRATION_7_8_STATEMENTS.joinToString("\n")
        assertTrue(
            "Missing v7->v8 migration DDL for dateStampMode",
            joined78.contains("ALTER TABLE negatives ADD COLUMN dateStampMode INTEGER NOT NULL DEFAULT 0")
        )
        assertTrue(
            "Missing v7->v8 migration DDL for dateStampFormat",
            joined78.contains("ALTER TABLE negatives ADD COLUMN dateStampFormat INTEGER NOT NULL DEFAULT 0")
        )
        assertTrue(
            "Missing v7->v8 migration DDL for dateStampCustomYear",
            joined78.contains("ALTER TABLE negatives ADD COLUMN dateStampCustomYear INTEGER NOT NULL DEFAULT 1998")
        )
        assertEquals(7, DarkroomDatabase.MIGRATION_7_8.startVersion)
        assertEquals(8, DarkroomDatabase.MIGRATION_7_8.endVersion)

        val joined89 = DarkroomDatabase.MIGRATION_8_9_STATEMENTS.joinToString("\n")
        assertTrue(
            "Missing v8->v9 migration DDL for deletedAtMs",
            joined89.contains("ALTER TABLE negatives ADD COLUMN deletedAtMs INTEGER DEFAULT NULL")
        )
        assertEquals(8, DarkroomDatabase.MIGRATION_8_9.startVersion)
        assertEquals(9, DarkroomDatabase.MIGRATION_8_9.endVersion)

        val joined910 = DarkroomDatabase.MIGRATION_9_10_STATEMENTS.joinToString("\n")
        val expectedCols910 = listOf(
            "rotateQuarterTurns INTEGER NOT NULL DEFAULT 0",
            "flipHorizontal INTEGER NOT NULL DEFAULT 0",
            "straightenDegrees REAL NOT NULL DEFAULT 0.0",
            "cropLeft REAL NOT NULL DEFAULT 0.0",
            "cropTop REAL NOT NULL DEFAULT 0.0",
            "cropRight REAL NOT NULL DEFAULT 1.0",
            "cropBottom REAL NOT NULL DEFAULT 1.0",
            "vignetteStrength REAL NOT NULL DEFAULT 0.0"
        )
        for (colDef in expectedCols910) {
            assertTrue("Missing v9->v10 migration DDL for $colDef", joined910.contains("ADD COLUMN $colDef"))
        }
        assertEquals(9, DarkroomDatabase.MIGRATION_9_10.startVersion)
        assertEquals(10, DarkroomDatabase.MIGRATION_9_10.endVersion)

        // Verify ALL_MIGRATIONS forms an unbroken additive chain from v2 -> SCHEMA_VERSION (v10)
        val chain = DarkroomDatabase.ALL_MIGRATIONS
        assertEquals(DarkroomDatabase.SCHEMA_VERSION - 2, chain.size)
        for (i in chain.indices) {
            assertEquals(2 + i, chain[i].startVersion)
            assertEquals(3 + i, chain[i].endVersion)
        }
    }

    @Test
    fun `superia 400 disposable 30 fixed f10 date stamp recipe and unknown id resilience`() {
        // Append-only IDs: existing 0..4 unchanged, new 5 appended
        assertEquals(0, FilmStock.PORTRA_400.id)
        assertEquals(5, FilmStock.SUPERIA_400.id)
        assertEquals("Superia X-TRA 400", FilmStock.SUPERIA_400.displayName)
        assertEquals(5, LensProfile.DISPOSABLE_30.id)
        assertEquals("30mm f/10 Plastic Disposable", LensProfile.DISPOSABLE_30.displayName)
        assertEquals("30mm f/10", LensProfile.DISPOSABLE_30.shortName)
        assertTrue(LensProfile.DISPOSABLE_30.isFixedAperture)
        assertEquals(10.0f, LensProfile.DISPOSABLE_30.minFNumber, 1e-5f)
        assertEquals(10.0f, LensProfile.DISPOSABLE_30.clampStop(2.0f), 1e-5f)
        assertEquals(10.0f, LensProfile.DISPOSABLE_30.clampStop(16.0f), 1e-5f)
        assertFalse(LensProfile.SUMMILUX_35.isFixedAperture)
        assertEquals(2.0f, LensProfile.SUMMILUX_35.clampStop(2.0f), 1e-5f)

        // Disposable30 + Superia + Retro Date Stamp round-trip
        val entity = NegativeEntity(
            dngPath = "/superia.dng",
            stockId = FilmStock.SUPERIA_400.id,
            lensProfileId = LensProfile.DISPOSABLE_30.id,
            opticalStopF = 2.0f,
            dateStampMode = DateStampMode.RETRO_CUSTOM_YEAR.id,
            dateStampFormat = DateStampFormat.MM_DD_YY.id,
            dateStampCustomYear = 1998
        )
        val req = entity.toRecipe().toRenderRequest(
            captureDate = NegativeMetadataResolver.CalendarDate(2026, 12, 25),
            exifOrientation = 6
        )
        assertEquals(FilmStock.SUPERIA_400, req.stock)
        assertEquals(LensProfile.DISPOSABLE_30.id, req.lensProfileId)
        assertEquals(10.0f, req.opticalStopF, 1e-5f)
        assertEquals(DateStampMode.RETRO_CUSTOM_YEAR.id, req.dateStampMode)
        assertEquals(DateStampFormat.MM_DD_YY.id, req.dateStampFormat)
        assertEquals(1998, req.dateStampYear)
        assertEquals(12, req.dateStampMonth)
        assertEquals(25, req.dateStampDay)
        assertEquals(90, req.dateStampRotationDeg)

        // Forward/backward unknown-ID resilience (never throws)
        val futureRecipe = NegativeRecipe(
            stockId = 999,
            lensProfileId = 999,
            opticalStopF = 32.0f,
            dateStampMode = 99,
            dateStampFormat = -3,
            dateStampCustomYear = 1800
        ).clamped()
        assertEquals(FilmStock.PORTRA_400.id, futureRecipe.stockId)
        assertEquals(LensProfile.NATIVE_OFF.id, futureRecipe.lensProfileId)
        assertEquals(8.0f, futureRecipe.opticalStopF, 1e-5f)
        assertEquals(DateStampMode.OFF.id, futureRecipe.dateStampMode)
        assertEquals(DateStampFormat.YY_MM_DD.id, futureRecipe.dateStampFormat)
        assertEquals(DarkroomRenderRequest.MIN_DATE_STAMP_YEAR, futureRecipe.dateStampCustomYear)
    }

    @Test
    fun `viewfinder crop preference defaults to 1_0x native 23mm and clamps safely`() {
        assertEquals(1.0f, VaultPreferences.DEFAULT_VIEWFINDER_CROP_FACTOR, 1e-5f)
        assertEquals(1.0f, VaultPreferences.clampViewfinderCropFactor(1.0f), 1e-5f)
        assertEquals(1.52f, VaultPreferences.clampViewfinderCropFactor(1.52f), 1e-5f)
        assertEquals(3.0f, VaultPreferences.clampViewfinderCropFactor(3.0f), 1e-5f)
        assertEquals(1.0f, VaultPreferences.clampViewfinderCropFactor(0.5f), 1e-5f)
        assertEquals(3.0f, VaultPreferences.clampViewfinderCropFactor(9.0f), 1e-5f)
        assertEquals(1.0f, VaultPreferences.clampViewfinderCropFactor(Float.NaN), 1e-5f)
        assertEquals(1.0f, VaultPreferences.clampViewfinderCropFactor(Float.POSITIVE_INFINITY), 1e-5f)
    }

    @Test
    fun `lens auto pairing aspect presets and microscope slab packing match film-core contracts`() {
        assertEquals(LensProfile.SUMMILUX_35, LensProfile.autoPairedFallback(FilmStock.PORTRA_400.id))
        assertEquals(LensProfile.SUPER_SPEED_35, LensProfile.autoPairedFallback(FilmStock.CINESTILL_800T.id))
        assertEquals(LensProfile.NIKKOR_O_35, LensProfile.autoPairedFallback(FilmStock.TRIX_400.id))
        assertEquals(LensProfile.BIOGON_35, LensProfile.autoPairedFallback(FilmStock.VELVIA_50.id))
        assertEquals(LensProfile.NIKKOR_O_35, LensProfile.autoPairedFallback(FilmStock.GOLD_200.id))
        assertEquals(LensProfile.DISPOSABLE_30, LensProfile.autoPairedFallback(FilmStock.SUPERIA_400.id))
        assertEquals(LensProfile.NATIVE_OFF, LensProfile.autoPairedFallback(99))

        assertEquals(AspectRatioPreset.NATIVE_4_3, AspectRatioPreset.fromId(0))
        assertEquals(AspectRatioPreset.RATIO_3_2, AspectRatioPreset.fromId(1))
        assertEquals(AspectRatioPreset.RATIO_16_9, AspectRatioPreset.fromId(2))
        assertEquals(AspectRatioPreset.RATIO_1_1, AspectRatioPreset.fromId(3))
        assertEquals(AspectRatioPreset.RATIO_4_5, AspectRatioPreset.fromId(4))
        assertEquals(
            listOf("3:4", "2:3", "9:16", "4:5", "1:1"),
            AspectRatioPreset.CAMERA_DISPLAY_ORDER.map { it.portraitLabel }
        )
        assertEquals(AspectRatioPreset.NATIVE_4_3, AspectRatioPreset.fromId(-5))

        val packed = floatArrayOf(
            // Crystal 0: Red layer (z=1.5um), exposed, Fast stratum
            12.5f, 30.0f, 1.5f, 0.42f, 0f, 1f, 0.85f, 0f,
            // Crystal 1: Blue layer (z=9.2um), unexposed, Slow stratum
            45.0f, 18.0f, 9.2f, 0.18f, 2f, 0f, 0.0f, 2f
        )
        val slab = MicroscopeSlabData(
            ok = true,
            error = "",
            totalCrystals = 2,
            exposedCount = 1,
            physicalTotalCrystals = 24_000L,
            patchWidthUm = 60.0f,
            patchHeightUm = 60.0f,
            centerU = 0.5f,
            centerV = 0.5f,
            meanDensityC = 0.6f,
            meanDensityM = 0.5f,
            meanDensityY = 0.4f,
            gpuMs = 1.8f,
            crystalsPacked = packed
        )
        assertEquals(8, MicroscopeSlabData.STRIDE_FLOATS)
        assertEquals(32, MicroscopeSlabData.STRIDE_BYTES)
        assertEquals(2, slab.crystalCount)
        val buf = slab.toDirectFloatBuffer()
        assertEquals(16, buf.remaining())
        assertEquals(12.5f, buf.get(0), 1e-5f)
        assertEquals(9.2f, buf.get(MicroscopeSlabData.STRIDE_FLOATS + MicroscopeSlabData.OFFSET_Z_UM), 1e-5f)
    }
}
