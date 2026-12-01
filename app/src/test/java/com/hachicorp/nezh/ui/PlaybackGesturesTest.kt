package com.hachicorp.nezh.ui

import com.hachicorp.nezh.ui.TrackScan.DOUBLING_MS
import com.hachicorp.nezh.ui.TrackScan.END_MARGIN_MS
import com.hachicorp.nezh.ui.TrackScan.INITIAL_SPEED
import com.hachicorp.nezh.ui.TrackScan.MAX_SPEED
import com.hachicorp.nezh.ui.TrackScan.UPDATE_INTERVAL_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackGesturesTest {

    // --- Swipes on the cover --------------------------------------------------------------------

    private fun swipe(dx: Float, dy: Float = 0f, velocityX: Float = dx * 5) =
        swipeDirection(dx, dy, velocityX, minDistancePx = 100f, minVelocityPx = 300f)

    @Test
    fun aSwipeToTheLeftIsTheNextTrackAndToTheRightThePreviousOne() {
        assertEquals(TrackSwipe.NEXT, swipe(-150f))
        assertEquals(TrackSwipe.PREVIOUS, swipe(150f))
    }

    @Test
    fun aShortMovementIsNotASwipe() {
        assertNull(swipe(-99f, velocityX = -2_000f))
        assertNull(swipe(99f, velocityX = 2_000f))
        assertEquals(TrackSwipe.NEXT, swipe(-100f, velocityX = -300f)) // both thresholds are inclusive
        assertEquals(TrackSwipe.PREVIOUS, swipe(100f, velocityX = 300f))
    }

    @Test
    fun aSlowMovementIsNotASwipe() {
        assertNull(swipe(-400f, velocityX = -299f))
        assertNull(swipe(400f, velocityX = 299f))
        assertEquals(TrackSwipe.NEXT, swipe(-400f, velocityX = -300f))
        assertEquals(TrackSwipe.PREVIOUS, swipe(400f, velocityX = 300f))
    }

    @Test
    fun aMovementThatEndsGoingBackIsNotASwipe() {
        assertNull(swipe(-400f, velocityX = 800f))
        assertNull(swipe(400f, velocityX = -800f))
        assertEquals(TrackSwipe.NEXT, swipe(-400f, velocityX = -800f))
        assertEquals(TrackSwipe.PREVIOUS, swipe(400f, velocityX = 800f))
    }

    @Test
    fun aMostlyVerticalOrDiagonalMovementIsNotASwipe() {
        assertNull(swipe(-150f, dy = 300f))
        assertNull(swipe(-150f, dy = -76f)) // more than half the horizontal distance
        assertEquals(TrackSwipe.NEXT, swipe(-150f, dy = -75f))
        assertEquals(TrackSwipe.PREVIOUS, swipe(150f, dy = 75f))
    }

    // --- Zones of the cover ---------------------------------------------------------------------

    @Test
    fun theCoverIsSplitIntoThreeEqualZones() {
        assertEquals(CoverZone.REWIND, coverZone(0f, 300f))
        assertEquals(CoverZone.REWIND, coverZone(99.9f, 300f))
        assertEquals(CoverZone.LYRICS, coverZone(100f, 300f))
        assertEquals(CoverZone.LYRICS, coverZone(150f, 300f))
        assertEquals(CoverZone.LYRICS, coverZone(199.9f, 300f))
        assertEquals(CoverZone.FAST_FORWARD, coverZone(200f, 300f))
        assertEquals(CoverZone.FAST_FORWARD, coverZone(299f, 300f))
    }

    @Test
    fun aTouchOutsideTheCoverBelongsToTheNearestEdgeZone() {
        assertEquals(CoverZone.REWIND, coverZone(-5f, 300f))
        assertEquals(CoverZone.FAST_FORWARD, coverZone(305f, 300f))
    }

    // --- Press-and-hold scanning ----------------------------------------------------------------

    @Test
    fun scanningStartsSlowAndDoublesEverySecondUpToTheMaximum() {
        assertEquals(INITIAL_SPEED, scanSpeed(0), 1e-4f)
        assertEquals(INITIAL_SPEED * 2, scanSpeed(DOUBLING_MS), 1e-3f)
        assertEquals(INITIAL_SPEED * 4, scanSpeed(2 * DOUBLING_MS), 1e-3f)
        assertEquals(MAX_SPEED, scanSpeed(3 * DOUBLING_MS), 1e-3f)
        assertEquals(MAX_SPEED, scanSpeed(60_000), 0f)
        assertTrue(scanSpeed(500) > scanSpeed(400))
    }

    @Test
    fun eachUpdateMovesBySpeedTimesTheInterval() {
        val duration = 600_000L
        assertEquals(60_000 + (INITIAL_SPEED * UPDATE_INTERVAL_MS).toLong(), scanTarget(60_000, forward = true, heldMs = 0, durationMs = duration))
        assertEquals(60_000 - (INITIAL_SPEED * UPDATE_INTERVAL_MS).toLong(), scanTarget(60_000, forward = false, heldMs = 0, durationMs = duration))
        assertEquals(60_000 + (MAX_SPEED * UPDATE_INTERVAL_MS).toLong(), scanTarget(60_000, forward = true, heldMs = 10_000, durationMs = duration))
    }

    @Test
    fun rewindingStopsAtTheStart() {
        assertEquals(0L, scanTarget(300, forward = false, heldMs = 0, durationMs = 200_000))
        assertEquals(0L, scanTarget(0, forward = false, heldMs = 5_000, durationMs = 200_000))
    }

    @Test
    fun fastForwardStopsShortOfTheEndSoTheTrackDoesNotChange() {
        val duration = 200_000L
        assertEquals(duration - END_MARGIN_MS, scanTarget(duration - 1_200, forward = true, heldMs = 5_000, durationMs = duration))
        assertEquals(duration - END_MARGIN_MS, scanTarget(duration - END_MARGIN_MS, forward = true, heldMs = 5_000, durationMs = duration))
        // Already past that point (the track played on): no move back, and never past the end.
        assertEquals(duration - 400, scanTarget(duration - 400, forward = true, heldMs = 5_000, durationMs = duration))
        assertEquals(duration, scanTarget(duration + 50, forward = true, heldMs = 0, durationMs = duration))
    }

    @Test
    fun aTrackShorterThanTheMarginDoesNotMoveForward() {
        assertEquals(300L, scanTarget(300, forward = true, heldMs = 0, durationMs = 800))
        assertEquals(0L, scanTarget(300, forward = false, heldMs = 0, durationMs = 800)) // it still rewinds
    }
}
