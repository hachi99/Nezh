package com.hachicorp.nezh.library.playlist

import com.hachicorp.nezh.library.playlist.PlaylistPositions.MAX_POS
import com.hachicorp.nezh.library.playlist.PlaylistPositions.MIN_POS
import com.hachicorp.nezh.library.playlist.PlaylistPositions.STEP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spaced Long positions: room between neighbours, at the start and at the end, within bounds. */
class PlaylistPositionsTest {

    @Test
    fun theBoundsLeaveRoomForEveryCalculation() {
        assertEquals(-(1L shl 61), MIN_POS)
        assertEquals(1L shl 61, MAX_POS)
        assertEquals(1024L, STEP)
        // next - prev never overflows: at most 2^62.
        assertEquals(1L shl 62, MAX_POS - MIN_POS)
        // The temporary positions of a compaction are all below MIN_POS (and distinct).
        assertTrue(PlaylistPositions.temporary(Int.MAX_VALUE) < MIN_POS)
        assertEquals(Long.MIN_VALUE, PlaylistPositions.temporary(0))
    }

    @Test
    fun appendingToAnEmptySetStartsAtZero() {
        assertEquals(listOf(0L, 1024L, 2048L), PlaylistPositions.appended(max = null, count = 3))
    }

    @Test
    fun appendingGoesAfterTheLastInOrder() {
        assertEquals(listOf(4096L, 5120L), PlaylistPositions.appended(max = 3072, count = 2))
        assertEquals(listOf(-1024L + 1024), PlaylistPositions.appended(max = -1024, count = 1))
    }

    @Test
    fun appendingWithoutRoomBeforeMaxPosAsksForACompaction() {
        assertEquals(listOf(MAX_POS), PlaylistPositions.appended(max = MAX_POS - STEP, count = 1))
        assertNull(PlaylistPositions.appended(max = MAX_POS - STEP, count = 2))
        assertNull(PlaylistPositions.appended(max = MAX_POS, count = 1))
        // The room is checked by division, never by multiplying: exactly up to MAX_POS.
        assertEquals(MAX_POS, PlaylistPositions.appended(max = MAX_POS - 10 * STEP, count = 10)!!.last())
        assertNull(PlaylistPositions.appended(max = MAX_POS - 10 * STEP, count = 11))
        assertEquals(listOf(MIN_POS + STEP), PlaylistPositions.appended(max = MIN_POS, count = 1))
    }

    @Test
    fun betweenTwoNeighboursIsTheMidpoint() {
        assertEquals(512L, PlaylistPositions.between(0, 1024))
        assertEquals(1L, PlaylistPositions.between(0, 2))
        assertEquals(-1L, PlaylistPositions.between(-2, 0))
    }

    @Test
    fun theMidpointOfTheWidestGapDoesNotOverflow() {
        assertEquals(0L, PlaylistPositions.between(MIN_POS, MAX_POS))
        assertEquals(MAX_POS - 1, PlaylistPositions.between(MAX_POS - 2, MAX_POS))
    }

    @Test
    fun noRoomBetweenAdjacentPositions() {
        assertNull(PlaylistPositions.between(0, 1))
        assertNull(PlaylistPositions.between(5, 5))
    }

    @Test
    fun toTheStartIsOneStepBeforeTheFirstUnlessBelowMinPos() {
        assertEquals(-1024L, PlaylistPositions.between(null, 0))
        assertEquals(MIN_POS, PlaylistPositions.between(null, MIN_POS + STEP))
        assertNull(PlaylistPositions.between(null, MIN_POS + STEP - 1))
        assertNull(PlaylistPositions.between(null, MIN_POS))
    }

    @Test
    fun toTheEndIsOneStepAfterTheLastUnlessAboveMaxPos() {
        assertEquals(4096L, PlaylistPositions.between(3072, null))
        assertEquals(MAX_POS, PlaylistPositions.between(MAX_POS - STEP, null))
        assertNull(PlaylistPositions.between(MAX_POS - STEP + 1, null))
    }

    @Test
    fun aloneItGoesToZero() {
        assertEquals(0L, PlaylistPositions.between(null, null))
    }

    @Test
    fun compactedPositionsAreSpacedFromZero() {
        assertEquals(listOf(0L, 1024L, 2048L), PlaylistPositions.compacted(3))
        assertEquals(emptyList<Long>(), PlaylistPositions.compacted(0))
    }

    @Test
    fun afterACompactionThereIsAlwaysRoom() {
        val n = 100_000
        val compacted = PlaylistPositions.compacted(n)
        assertEquals(-1024L, PlaylistPositions.between(null, compacted.first()))
        assertEquals(512L, PlaylistPositions.between(compacted[0], compacted[1]))
        assertEquals(compacted.last() + STEP, PlaylistPositions.between(compacted.last(), null))
        assertEquals(compacted.last() + STEP, PlaylistPositions.appended(compacted.last(), 1)!!.single())
    }

    @Test
    fun positionsOutsideTheBoundsAreRecognised() {
        assertTrue(PlaylistPositions.inBounds(MIN_POS))
        assertTrue(PlaylistPositions.inBounds(MAX_POS))
        assertTrue(!PlaylistPositions.inBounds(MAX_POS + 1))
        assertTrue(!PlaylistPositions.inBounds(Long.MIN_VALUE))
    }
}
