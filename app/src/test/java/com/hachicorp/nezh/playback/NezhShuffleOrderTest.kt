package com.hachicorp.nezh.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class NezhShuffleOrderTest {

    private var current = C.INDEX_UNSET

    private fun order(start: Int, length: Int, seed: Int = 1) = NezhShuffleOrder.startingAt(start, length, { current }, Random(seed))

    private fun NezhShuffleOrder.traverse(): List<Int> {
        val out = ArrayList<Int>()
        var i = firstIndex
        while (i != C.INDEX_UNSET) { out += i; i = getNextIndex(i) }
        return out
    }

    private fun assertPermutation(order: List<Int>, length: Int) {
        assertEquals("every entry once", (0 until length).toList(), order.sorted())
    }

    @Test
    fun startsWithTheGivenTrackAndCoversEveryEntryOnce() {
        for (seed in 1..20) {
            val o = order(start = 5, length = 12, seed = seed)
            val t = o.traverse()
            assertEquals(5, t.first())
            assertPermutation(t, 12)
            assertEquals(t, o.playOrder())
            // previous walks back exactly
            assertEquals(t.reversed(), generateSequence(o.lastIndex) { o.getPreviousIndex(it).takeIf { p -> p != C.INDEX_UNSET } }.toList())
        }
    }

    @Test
    fun aNewQueueStartsAtTheTappedTrack() {
        val o = order(start = 0, length = 3).cloneAndSet(10, 7) as NezhShuffleOrder
        assertEquals(7, o.traverse().first())
        assertPermutation(o.traverse(), 10)
        val empty = order(0, 0)
        assertEquals(C.INDEX_UNSET, empty.firstIndex)
        assertEquals(C.INDEX_UNSET, empty.lastIndex)
    }

    @Test
    fun addedTracksAlwaysComeAfterTheCurrentTrack() {
        for (seed in 1..50) {
            val o = order(start = 4, length = 8, seed = seed)
            val played = o.traverse()
            current = played[5] // five tracks already played, the sixth is playing
            val after = o.cloneAndInsert(8, 3) as NezhShuffleOrder // three tracks appended to the queue
            val t = after.traverse()
            assertPermutation(t, 11)
            val p = t.indexOf(current)
            assertEquals("already played part unchanged", played.take(6), t.take(6))
            for (added in 8..10) assertTrue("added track $added after the current one", t.indexOf(added) > p)
        }
    }

    @Test
    fun insertingInTheMiddleShiftsIndicesAndKeepsTheCurrentTrackInPlace() {
        val o = order(start = 2, length = 5, seed = 3)
        val before = o.traverse()
        current = before[1]
        val after = (o.cloneAndInsert(1, 2) as NezhShuffleOrder).traverse()
        assertPermutation(after, 7)
        val shifted = before.map { if (it >= 1) it + 2 else it }
        val currentAfter = if (current >= 1) current + 2 else current
        assertEquals(shifted.take(2), after.take(2))
        assertTrue(after.indexOf(1) > after.indexOf(currentAfter) && after.indexOf(2) > after.indexOf(currentAfter))
    }

    @Test
    fun withNothingPlayingAddedTracksCanGoAnywhere() {
        current = C.INDEX_UNSET
        val o = order(C.INDEX_UNSET, 0).cloneAndInsert(0, 6) as NezhShuffleOrder
        assertPermutation(o.traverse(), 6)
    }

    @Test
    fun removingKeepsTheRelativeOrderOfTheRest() {
        val o = order(start = 0, length = 8, seed = 9)
        val before = o.traverse()
        val after = (o.cloneAndRemove(3, 5) as NezhShuffleOrder).traverse()
        val expected = before.filter { it !in 3..4 }.map { if (it >= 5) it - 2 else it }
        assertEquals(expected, after)
        assertEquals(emptyList<Int>(), (o.cloneAndClear() as NezhShuffleOrder).traverse())
    }

    @Test
    fun movingTracksInTheQueueKeepsEachTracksPlaceInTheOrder() {
        val o = order(start = 1, length = 6, seed = 4)
        val before = o.traverse()
        // Queue [0,1,2,3,4,5] -> move [4,5) to 1 -> [0,4,1,2,3,5]
        val after = (o.cloneAndMove(4, 5, 1) as NezhShuffleOrder).traverse()
        val newIndexOf = mapOf(0 to 0, 4 to 1, 1 to 2, 2 to 3, 3 to 4, 5 to 5)
        assertEquals(before.map { newIndexOf.getValue(it) }, after)
    }

    @Test
    fun duplicatesAreSeparateEntries() {
        // A queue [a, b, a, c]: four entries, all played.
        val t = order(start = 2, length = 4).traverse()
        assertPermutation(t, 4)
        assertEquals(2, t.first())
    }

    // Queue (base) order: A B C D E X = indices 0..5.
    private val a = 0; private val b = 1; private val c = 2; private val d = 3; private val e = 4; private val x = 5

    @Test
    fun movingAnEntryInThePlayOrderPutsItRightAfterItsDestinationAndKeepsTheRestInOrder() {
        // Play order A D B E C X, A playing: moving X right after A gives A X D B E C.
        val o = NezhShuffleOrder.ofPlayOrder(intArrayOf(a, d, b, e, c, x), { current })
        val moved = o.withMoved(from = o.positionOf(x), to = o.positionOf(a) + 1)
        assertEquals(listOf(a, x, d, b, e, c), moved.traverse())
        assertEquals("the order it was made from is unchanged", listOf(a, d, b, e, c, x), o.traverse())
        // Media3 navigates the new order both ways.
        assertEquals(listOf(c, e, b, d, x, a), generateSequence(moved.lastIndex) { moved.getPreviousIndex(it).takeIf { p -> p != C.INDEX_UNSET } }.toList())
    }

    @Test
    fun aPlayNextInsertionGoesRightAfterTheGivenPositionAndOnlyOnce() {
        current = a
        // Play order A D B E C; "play next" after A: the next inserted entry (queue index 1) goes there.
        val o = NezhShuffleOrder.ofPlayOrder(intArrayOf(a, d, b, e, c), { current })
        o.placeNextInsertionAfter(0)
        assertEquals("the order itself is unchanged", listOf(a, d, b, e, c), o.traverse())
        val inserted = o.cloneAndInsert(1, 1) as NezhShuffleOrder
        // Queue A X B C D E (X at 1, the others shifted): play order A X D B E C.
        assertEquals(listOf(0, 1, 4, 2, 5, 3), inserted.traverse())
        // Used once: the next insertion is random again, anywhere after the current entry.
        val again = (inserted.cloneAndInsert(6, 1) as NezhShuffleOrder).traverse()
        assertEquals(listOf(0, 1, 4, 2, 5, 3), again.filter { it != 6 })
    }

    @Test
    fun entriesAddedLastPlayLastInTheOrderTheyWereAdded() {
        current = a
        var o = NezhShuffleOrder.ofPlayOrder(intArrayOf(a, d, b, e, c), { current })
        // "Add to queue" three times: at the end of the queue (index 5, 6, 7) and of the play order.
        for (newIndex in 5..7) {
            o.placeNextInsertionAfter(o.length - 1)
            o = o.cloneAndInsert(newIndex, 1) as NezhShuffleOrder
        }
        assertEquals("the others keep their order; the added ones last, in order", listOf(a, d, b, e, c, 5, 6, 7), o.traverse())
    }

    @Test
    fun aPlacementNotUsedCanBeCleared() {
        current = a
        val o = NezhShuffleOrder.ofPlayOrder(intArrayOf(a, d, b, e, c), { current }, Random(3))
        o.placeNextInsertionAfter(4)
        o.clearNextInsertion()
        // Random again: never before the current entry, and the others keep their order.
        val t = (o.cloneAndInsert(5, 1) as NezhShuffleOrder).traverse()
        assertEquals(a, t.first())
        assertEquals(listOf(a, d, b, e, c), t.filter { it != 5 })
    }

    @Test
    fun aMovedOrderKeepsWorkingAsTheQueueChanges() {
        current = a
        val moved = NezhShuffleOrder.ofPlayOrder(intArrayOf(a, d, b, e, c, x), { current }).let { it.withMoved(it.positionOf(x), 1) }
        // Removing D (queue index 3) keeps the manual order of the rest; indices after it shift down.
        assertEquals(listOf(0, 4, 1, 3, 2), (moved.cloneAndRemove(3, 4) as NezhShuffleOrder).traverse())
        // An added entry goes somewhere after the current one; the manual order of the rest stays.
        val added = (moved.cloneAndInsert(6, 1) as NezhShuffleOrder).traverse()
        assertEquals(a, added.first())
        assertEquals(listOf(a, x, d, b, e, c), added.filter { it != 6 })
    }
}
