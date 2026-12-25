package com.agxdarkroom.data

import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ViewerPreviewDiskCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `recipeHash invalidates POS immediately on stock or lens change while RAW stays stable`() {
        val base = NegativeEntity(
            id = 7L,
            dngPath = "/neg/7.dng",
            stockId = FilmStock.PORTRA_400.id,
            lensProfileId = LensProfile.NATIVE_OFF.id,
            cropFactor = 1.0f,
            aspectRatioMode = 0
        )
        val diffStock = base.copy(stockId = FilmStock.VELVIA_50.id)
        val diffLens = base.copy(lensProfileId = LensProfile.SUMMILUX_35.id)
        val diffCrop = base.copy(cropFactor = 1.52f)

        assertNotEquals(
            ViewerPreviewDiskCache.computeRecipeHash(base, "POS"),
            ViewerPreviewDiskCache.computeRecipeHash(diffStock, "POS")
        )
        assertNotEquals(
            ViewerPreviewDiskCache.computeRecipeHash(base, "POS"),
            ViewerPreviewDiskCache.computeRecipeHash(diffLens, "POS")
        )
        assertEquals(
            ViewerPreviewDiskCache.computeRecipeHash(base, "RAW"),
            ViewerPreviewDiskCache.computeRecipeHash(diffStock, "RAW")
        )
        assertEquals(
            ViewerPreviewDiskCache.computeRecipeHash(base, "RAW"),
            ViewerPreviewDiskCache.computeRecipeHash(diffLens, "RAW")
        )
        assertNotEquals(
            ViewerPreviewDiskCache.computeRecipeHash(base, "RAW"),
            ViewerPreviewDiskCache.computeRecipeHash(diffCrop, "RAW")
        )
    }

    @Test
    fun `atomic write commits cleanly trims LRU cap and prunes per photo id`() {
        val dir = tempFolder.newFolder("preview_cache")
        val payload = ByteArray(1024) { 42 }

        assertTrue(ViewerPreviewDiskCache.writeBytesAtomically(dir, 10L, "RAW", "aaaa", payload, maxBytes = 2500L))
        val f1 = ViewerPreviewDiskCache.fileFor(dir, 10L, "RAW", "aaaa")
        assertTrue(f1.isFile)
        f1.setLastModified(1_000L)

        assertTrue(ViewerPreviewDiskCache.writeBytesAtomically(dir, 10L, "POS", "bbbb", payload, maxBytes = 2500L))
        val f2 = ViewerPreviewDiskCache.fileFor(dir, 10L, "POS", "bbbb")
        assertTrue(f2.isFile)
        f2.setLastModified(2_000L)

        // Writing a 3rd 1024-byte entry exceeds 2500-byte cap -> oldest (f1) must be evicted
        assertTrue(ViewerPreviewDiskCache.writeBytesAtomically(dir, 11L, "POS", "cccc", payload, maxBytes = 2500L))
        val f3 = ViewerPreviewDiskCache.fileFor(dir, 11L, "POS", "cccc")
        assertFalse("Oldest LRU file should have been evicted", f1.exists())
        assertTrue(f2.exists())
        assertTrue(f3.exists())

        // No leftover .tmp files
        assertTrue(dir.listFiles().orEmpty().none { it.name.contains(".tmp.") })

        // Pruning photoId 10 removes f2 and leaves photoId 11 untouched
        val removed = ViewerPreviewDiskCache.pruneForPhotoInDir(dir, 10L)
        assertEquals(1, removed)
        assertFalse(f2.exists())
        assertTrue(f3.exists())
    }
}
