package com.hachicorp.nezh.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentedSeekBarTest {

    @Test
    fun asManySegmentsAsFitWithTheirGaps() {
        // n segments need n * 4 + (n - 1) * 2 px.
        assertEquals(10, segmentCount(widthPx = 58f, segmentPx = 4f, gapPx = 2f))
        assertEquals(10, segmentCount(widthPx = 63.9f, segmentPx = 4f, gapPx = 2f))
        assertEquals(11, segmentCount(widthPx = 64f, segmentPx = 4f, gapPx = 2f))
    }

    @Test
    fun aBarTooNarrowStillHasOneSegment() {
        assertEquals(1, segmentCount(widthPx = 3f, segmentPx = 4f, gapPx = 2f))
        assertEquals(1, segmentCount(widthPx = 0f, segmentPx = 4f, gapPx = 2f))
    }

    @Test
    fun nothingIsPlayedAtTheStartAndEverythingAtTheEnd() {
        assertEquals(0, playedSegments(0f, 40))
        assertEquals(40, playedSegments(1f, 40))
    }

    @Test
    fun theSegmentHoldingThePositionIsLit() {
        assertEquals(1, playedSegments(0.001f, 40)) // inside the first segment
        assertEquals(10, playedSegments(0.25f, 40)) // exactly at the end of the 10th
        assertEquals(11, playedSegments(0.26f, 40)) // inside the 11th
        assertEquals(7, playedSegments(7f / 52, 52)) // a boundary, despite float rounding (7f / 52 * 52 = 7.0000005)
    }

    @Test
    fun positionsOutsideTheTrackAreClamped() {
        assertEquals(0, playedSegments(-0.5f, 40))
        assertEquals(40, playedSegments(1.5f, 40))
    }

    @Test
    fun aTouchMapsToItsPlaceAlongTheWholeWidth() {
        assertEquals(0f, fractionAt(0f, 400f), 0f)
        assertEquals(0.25f, fractionAt(100f, 400f), 1e-6f)
        assertEquals(1f, fractionAt(400f, 400f), 0f)
    }

    @Test
    fun aTouchOutsideTheBarIsClampedToItsEnds() {
        assertEquals(0f, fractionAt(-30f, 400f), 0f)
        assertEquals(1f, fractionAt(450f, 400f), 0f)
        assertEquals(0f, fractionAt(10f, 0f), 0f) // not laid out yet
    }
}
