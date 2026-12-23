package com.agxdarkroom.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewFpsRangeSelectorTest {

    @Test
    fun testChoosesHighestBoundedRangeWithUpperBound30AndLowerBoundUpTo24() {
        val ranges = listOf(
            7 to 30,
            15 to 30,
            24 to 30,
            30 to 30,
            15 to 60
        )
        val selected = PreviewFpsRangeSelector.choosePreviewFpsRange(ranges)
        assertEquals(24 to 30, selected)
    }

    @Test
    fun testFallsBackGracefullyWhen24to30IsAbsent() {
        val ranges = listOf(
            7 to 30,
            15 to 30,
            30 to 30,
            15 to 60
        )
        val selected = PreviewFpsRangeSelector.choosePreviewFpsRange(ranges)
        assertEquals(15 to 30, selected)
    }

    @Test
    fun testFallsBackToSmoothRangeIfNo30fpsUpperBoundAvailable() {
        val ranges = listOf(
            7 to 15,
            24 to 24,
            30 to 60,
            24 to 60
        )
        val selected = PreviewFpsRangeSelector.choosePreviewFpsRange(ranges)
        assertEquals(24 to 24, selected)
    }

    @Test
    fun testReturnsFallbackWhenNoValidRanges() {
        val ranges = emptyList<Pair<Int, Int>>()
        val selected = PreviewFpsRangeSelector.choosePreviewFpsRange(ranges)
        assertEquals(7 to 30, selected)
    }
}
