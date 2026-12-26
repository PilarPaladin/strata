package com.agxdarkroom.data

import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.EmulsionMode
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FullResMcCacheTest {

    @Test
    fun recipeHashIsDeterministicAndCanonicalizesNegativeZero() {
        val base = DarkroomRenderRequest(
            stock = FilmStock.PORTRA_400,
            emulsionMode = EmulsionMode.MONTE_CARLO,
            exposureEv = 0.0f,
            tempShiftK = 0.0f,
            tintShift = 0.0f,
            blackPoint = 0.0f,
            pushPullStops = 0.0f,
            bleachBypass = 0.0f,
            lensProfileId = LensProfile.NATIVE_OFF.id,
            opticalStopF = 2.0f
        )
        val negZero = base.copy(
            exposureEv = -0.0f,
            tempShiftK = -0.0f,
            tintShift = -0.0f,
            blackPoint = -0.0f,
            pushPullStops = -0.0f,
            bleachBypass = -0.0f,
            opticalStopF = 5.6f // Ignored when NATIVE_OFF
        )
        val h1 = FullResMcCache.computeRecipeHash(base, "POS")
        val h2 = FullResMcCache.computeRecipeHash(negZero, "pos")
        assertEquals(16, h1.length)
        assertEquals(h1, h2)

        // Changing stock, viewMode, or persisted geometry/vignette changes MCv2 hash
        val diffStock = FullResMcCache.computeRecipeHash(base.copy(stock = FilmStock.TRIX_400), "POS")
        val diffMode = FullResMcCache.computeRecipeHash(base, "NEG")
        val diffGeom = FullResMcCache.computeRecipeHash(
            base,
            "POS",
            geometry = DarkroomGeometryEdit(rotateQuarterTurns = 1, vignetteStrength = 0.4f)
        )
        assertNotEquals(h1, diffStock)
        assertNotEquals(h1, diffMode)
        assertNotEquals(h1, diffGeom)
    }

    @Test
    fun supersededHashPrunedImmediatelyAndLruBounded() {
        val dir = Files.createTempDirectory("mc_cache_test").toFile()
        try {
            val f1 = FullResMcCache.writeBytesAtomicallyForTest(
                dir = dir,
                photoId = 42L,
                viewMode = "POS",
                recipeHash = "aaaaaaaaaaaaaaaa",
                bytes = ByteArray(1024) { 1 },
                maxBytes = 2500L
            )
            assertNotNull(f1)
            assertTrue(f1!!.exists())

            // Writing a new hash for the same (photoId=42, POS) immediately prunes old hash
            val f2 = FullResMcCache.writeBytesAtomicallyForTest(
                dir = dir,
                photoId = 42L,
                viewMode = "POS",
                recipeHash = "bbbbbbbbbbbbbbbb",
                bytes = ByteArray(1024) { 2 },
                maxBytes = 2500L
            )
            assertNotNull(f2)
            assertFalse("Superseded hash must be pruned immediately", f1.exists())
            assertTrue(f2!!.exists())

            // Make f2 older than subsequent entries, then exceed 2500B cap to verify LRU eviction
            f2.setLastModified(System.currentTimeMillis() - 10_000L)
            val f3 = FullResMcCache.writeBytesAtomicallyForTest(
                dir = dir,
                photoId = 43L,
                viewMode = "POS",
                recipeHash = "cccccccccccccccc",
                bytes = ByteArray(1200) { 3 },
                maxBytes = 2500L
            )
            f3!!.setLastModified(System.currentTimeMillis() - 5_000L)
            val f4 = FullResMcCache.writeBytesAtomicallyForTest(
                dir = dir,
                photoId = 44L,
                viewMode = "POS",
                recipeHash = "dddddddddddddddd",
                bytes = ByteArray(1200) { 4 },
                maxBytes = 2500L
            )
            assertNotNull(f4)
            assertFalse("Oldest LRU entry (photo 42) should be evicted when over cap", f2.exists())
            assertTrue(f3.exists())
            assertTrue(f4!!.exists())

            // pruneForPhoto removes all entries for photo 43
            val pruned = FullResMcCache.pruneForPhotoInDir(dir, 43L)
            assertEquals(1, pruned)
            assertFalse(f3.exists())
            assertTrue(f4.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
