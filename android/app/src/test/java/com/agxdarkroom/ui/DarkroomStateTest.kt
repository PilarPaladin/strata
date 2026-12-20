package com.agxdarkroom.ui

import com.agxdarkroom.data.AutoPurgePolicy
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.data.NegativeRecipe
import com.agxdarkroom.data.PurgePolicySettings
import com.agxdarkroom.nativebridge.AspectRatioPreset
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.RenderScale
import com.agxdarkroom.nativebridge.RoiRect
import com.agxdarkroom.nativebridge.WbMode
import com.agxdarkroom.nativebridge.XRayStage
import com.agxdarkroom.ui.darkroom.DarkroomControlsState
import com.agxdarkroom.ui.darkroom.DarkroomMath
import com.agxdarkroom.ui.darkroom.TelemetrySummary
import com.agxdarkroom.ui.darkroom.TileTimingSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkroomStateTest {

    @Test
    fun `assisted WB mode zeroes enlarger filtration while pure analog mode zeroes temp tint`() {
        val base = DarkroomControlsState(
            stock = FilmStock.CINESTILL_800T,
            wbMode = WbMode.ASSISTED_STOCK_NATIVE,
            tempShiftK = 650f,
            tintShift = -0.25f,
            enlargerC = 0.4f,
            enlargerM = -0.3f,
            enlargerY = 0.2f
        )

        val assistedReq = base.toRenderRequest()
        assertEquals(650f, assistedReq.tempShiftK, 1e-4f)
        assertEquals(-0.25f, assistedReq.tintShift, 1e-4f)
        assertEquals(0f, assistedReq.enlargerC, 1e-4f)
        assertEquals(0f, assistedReq.enlargerM, 1e-4f)
        assertEquals(0f, assistedReq.enlargerY, 1e-4f)

        val analogReq = base.copy(wbMode = WbMode.PURE_ANALOG_ENLARGER).toRenderRequest()
        assertEquals(0f, analogReq.tempShiftK, 1e-4f)
        assertEquals(0f, analogReq.tintShift, 1e-4f)
        assertEquals(0.4f, analogReq.enlargerC, 1e-4f)
        assertEquals(-0.3f, analogReq.enlargerM, 1e-4f)
        assertEquals(0.2f, analogReq.enlargerY, 1e-4f)
    }

    @Test
    fun `controls clamp out-of-range slider inputs and ROI stays inside sensor bounds`() {
        val wild = DarkroomControlsState(
            exposureEv = 9.0f,
            halationStrength = -5.0f,
            grainStrength = 10.0f,
            splitPosition = 1.5f,
            zoomScale = 10.0f
        ).withClampedValues()

        assertEquals(3.0f, wild.exposureEv, 1e-4f)
        assertEquals(0.0f, wild.halationStrength, 1e-4f)
        assertEquals(2.0f, wild.grainStrength, 1e-4f)
        assertEquals(0.95f, wild.splitPosition, 1e-4f)
        assertEquals(4.0f, wild.zoomScale, 1e-4f)

        val roi = DarkroomMath.computeRoiRect(
            fullWidth = 4000,
            fullHeight = 3000,
            zoomScale = 3.0f,
            panNormX = 0.99f,
            panNormY = 0.99f
        )
        assertTrue(roi.x >= 0 && roi.y >= 0)
        assertTrue(roi.x + roi.width <= 4000)
        assertTrue(roi.y + roi.height <= 3000)
    }

    @Test
    fun `mc tile timing aggregator computes accurate average and peak`() {
        val samples = listOf(
            TileTimingSample(1, 0, 0, 128, 128, 10.0f),
            TileTimingSample(2, 128, 0, 128, 128, 20.0f),
            TileTimingSample(3, 256, 0, 128, 128, 30.0f)
        )
        val (avg, peak) = DarkroomMath.summarizeTileTimings(samples)
        assertEquals(20.0f, avg, 1e-4f)
        assertEquals(30.0f, peak, 1e-4f)
    }

    @Test
    fun `auto purge policy protects pinned negatives and enforces age and storage cap`() {
        val dayMs = 24L * 60L * 60L * 1000L
        val now = 100L * dayMs
        val negatives = listOf(
            // Old & pinned -> MUST BE PROTECTED
            NegativeEntity(id = 1, dngPath = "/n1.dng", capturedAtMs = now - 30 * dayMs, fileSizeBytes = 600L * 1024 * 1024, isPinned = true),
            // Old & unpinned -> purged by age
            NegativeEntity(id = 2, dngPath = "/n2.dng", capturedAtMs = now - 20 * dayMs, fileSizeBytes = 300L * 1024 * 1024, isPinned = false),
            // Recent & unpinned (older of remaining) -> purged to satisfy 1024 MB cap
            NegativeEntity(id = 3, dngPath = "/n3.dng", capturedAtMs = now - 5 * dayMs, fileSizeBytes = 500L * 1024 * 1024, isPinned = false),
            // Newest & unpinned -> retained (600 + 400 <= 1024 MB)
            NegativeEntity(id = 4, dngPath = "/n4.dng", capturedAtMs = now - 1 * dayMs, fileSizeBytes = 400L * 1024 * 1024, isPinned = false)
        )

        val purged = AutoPurgePolicy.selectPurgeCandidates(
            negatives = negatives,
            nowMs = now,
            settings = PurgePolicySettings(autoPurgeDays = 14, maxStorageCapMb = 1024)
        )
        val purgedIds = purged.map { it.id }.toSet()

        assertFalse(1L in purgedIds)
        assertTrue(2L in purgedIds)
        assertTrue(3L in purgedIds)
        assertFalse(4L in purgedIds)
    }

    @Test
    fun `emulsion override switches between hybrid and monte carlo cleanly`() {
        val controls = DarkroomControlsState(emulsionMode = EmulsionMode.HYBRID)
        val mcReq = controls.toRenderRequest(emulsionOverride = EmulsionMode.MONTE_CARLO)
        assertEquals(EmulsionMode.MONTE_CARLO, mcReq.emulsionMode)
    }

    @Test
    fun `working dimensions match film-core 2MP proxy rounding and orientation 6 rotates tile overlay`() {
        val (proxyW, proxyH) = DarkroomMath.computeWorkingDimensions(
            fullWidth = 4000,
            fullHeight = 3000,
            renderScale = RenderScale.PROXY_2MP,
            roi = RoiRect()
        )
        assertEquals(0, proxyW % 2)
        assertEquals(0, proxyH % 2)
        assertTrue(proxyW in 1600..1640)
        assertTrue(proxyH in 1200..1240)

        // S23+ portrait DNG (orientation=6, 90 deg CW): top-left tile (0, 0, 128, 128) in 1632x1224
        // maps to top-right in rotated 1224x1632 frame: x = 1224 - 128 = 1096, y = 0.
        val overlay = DarkroomMath.transformTileOverlayForOrientation(
            tileX = 0,
            tileY = 0,
            tileW = 128,
            tileH = 128,
            workW = 1632,
            workH = 1224,
            orientation = 6,
            completedTiles = 1,
            totalTiles = 130,
            lastTileMs = 11.5f
        )
        assertEquals(1224, overlay.frameWidth)
        assertEquals(1632, overlay.frameHeight)
        assertEquals(1096, overlay.tileX)
        assertEquals(0, overlay.tileY)
        assertEquals(128, overlay.tileW)
        assertEquals(128, overlay.tileH)
    }

    @Test
    fun `darkroom defaults to positive print and computeRenderGeometry matches film-core even rounding`() {
        val defaultControls = DarkroomControlsState()
        assertEquals(XRayStage.FINAL, defaultControls.xrayStage)
        assertFalse(defaultControls.isNegativePreview)

        val restored = DarkroomControlsState.fromRecipe(NegativeRecipe())
        assertEquals(XRayStage.FINAL, restored.xrayStage)

        val full35mm = DarkroomMath.computeRenderGeometry(
            fullWidth = 4080,
            fullHeight = 3060,
            cropFactor = 1.52f,
            aspectRatioMode = AspectRatioPreset.NATIVE_4_3.id,
            renderScale = RenderScale.FULL_RES
        )
        assertEquals(0, full35mm.cropWidth % 2)
        assertEquals(0, full35mm.cropHeight % 2)
        assertEquals(full35mm.cropWidth, full35mm.workWidth)
        assertEquals(full35mm.cropHeight, full35mm.workHeight)

        val squareProxy = DarkroomMath.computeRenderGeometry(
            fullWidth = 4080,
            fullHeight = 3060,
            cropFactor = 1.0f,
            aspectRatioMode = AspectRatioPreset.RATIO_1_1.id,
            renderScale = RenderScale.PROXY_2MP
        )
        assertEquals(squareProxy.cropWidth, squareProxy.cropHeight)
        assertEquals(squareProxy.workWidth, squareProxy.workHeight)
        assertTrue(squareProxy.workWidth.toLong() * squareProxy.workHeight.toLong() <= 2_010_000L)

        val telemetry = TelemetrySummary(
            pass1Ms = 1.5f,
            pass1_5Ms = 2.5f,
            pass2Ms = 4.0f,
            pass3Ms = 120.0f,
            pass4Ms = 2.0f,
            totalMs = 145.0f,
            tilesCompleted = 12,
            pass3CacheHit = false
        )
        assertEquals(130.0f, telemetry.gpuTotalMs, 1e-4f)
        assertEquals(145.0f, telemetry.wallTotalMs, 1e-4f)
        assertEquals(10.0f, telemetry.avgSubmitMs, 1e-4f)
        assertEquals(0.0f, telemetry.copy(pass3CacheHit = true).avgSubmitMs, 1e-4f)
    }

    @Test
    fun `lab photochemistry computes effective EI, clamps push pull and bleach bypass, and roundtrips recipe`() {
        assertEquals(1600, DarkroomMath.computeEffectiveIso(FilmStock.PORTRA_400.iso, 2.0f))
        assertEquals(25, DarkroomMath.computeEffectiveIso(FilmStock.VELVIA_50.iso, -1.0f))
        assertEquals(400, DarkroomMath.computeEffectiveIso(FilmStock.PORTRA_400.iso, 0.0f))
        assertEquals("+2.0 stops · EI 1600", DarkroomMath.formatPushPullReadout(FilmStock.PORTRA_400.iso, 2.0f))
        assertEquals("-1.0 stops · EI 25", DarkroomMath.formatPushPullReadout(FilmStock.VELVIA_50.iso, -1.0f))

        val clamped = DarkroomControlsState(
            stock = FilmStock.PORTRA_400,
            pushPullStops = 9.0f,
            bleachBypass = 2.5f
        ).withClampedValues()
        assertEquals(3.0f, clamped.pushPullStops, 1e-4f)
        assertEquals(1.0f, clamped.bleachBypass, 1e-4f)

        val lowClamped = DarkroomControlsState(
            pushPullStops = -5.0f,
            bleachBypass = -0.5f
        ).withClampedValues()
        assertEquals(-2.0f, lowClamped.pushPullStops, 1e-4f)
        assertEquals(0.0f, lowClamped.bleachBypass, 1e-4f)

        val original = DarkroomControlsState(
            stock = FilmStock.CINESTILL_800T,
            pushPullStops = 1.5f,
            bleachBypass = 0.65f
        )
        val recipe = original.toNegativeRecipe()
        assertEquals(1.5f, recipe.pushPullStops, 1e-4f)
        assertEquals(0.65f, recipe.bleachBypass, 1e-4f)

        val restored = DarkroomControlsState.fromRecipe(recipe)
        assertEquals(1.5f, restored.pushPullStops, 1e-4f)
        assertEquals(0.65f, restored.bleachBypass, 1e-4f)

        val req = restored.toRenderRequest()
        assertEquals(1.5f, req.pushPullStops, 1e-4f)
        assertEquals(0.65f, req.bleachBypass, 1e-4f)
    }
}
