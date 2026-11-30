package com.hachicorp.nezh.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Play next": the anchor and the insertion in the queue order and in the shuffle order. */
class QueueInsertsTest {

    // Queue (base) order A B C D E = indices 0..4; letters are entry ids.
    private val letters = listOf("A", "B", "C", "D", "E")

    /**
     * Simulates the service's queue: entry ids in queue order, the play order (queue indices; with
     * [shuffled] the shuffle order, else the queue order) and the current entry's queue index.
     */
    private class Queue(var entries: MutableList<String>, var playOrder: IntArray, var current: Int = 0, val shuffled: Boolean = false) {
        val anchor = PlayNextAnchor()
        fun entryIdAt(index: Int) = entries[index]
        fun currentPos() = playOrder.indexOf(current)
        private fun positionOf(id: String) = playOrder.indexOfFirst { entries[it] == id }

        /** PLAY_NEXT. */
        fun playNext(id: String) {
            val after = anchor.insertAfter(playOrder, currentPos(), ::entryIdAt)
            val newIndex = playOrder[after] + 1 // right after that entry in the queue
            playOrder = playOrder.inserted(newIndex, after)
            entries.add(newIndex, id)
            if (current >= newIndex) current++
            anchor.inserted(id)
        }

        /** ADD_TO_QUEUE: last in the queue and in the play order. */
        fun add(id: String) {
            entries.add(id)
            playOrder += entries.size - 1
        }

        /** MOVE_ENTRY: [id] to right after [afterId] (null: after the current entry), in the play order. */
        fun move(id: String, afterId: String?) {
            val plan = planMove(playOrder.size, currentPos(), positionOf(id), afterId?.let(::positionOf) ?: currentPos())
            check(plan is MovePlan.Move) { "not a move: $plan" }
            if (shuffled) {
                playOrder = playOrder.moved(plan.from, plan.to)
            } else {
                // Upcoming entries only: the current queue index does not change.
                entries.add(plan.to, entries.removeAt(plan.from))
            }
            anchor.entryChanged(id)
        }

        /** REMOVE_ENTRY. */
        fun remove(id: String) {
            val index = entries.indexOf(id)
            entries.removeAt(index)
            playOrder = playOrder.filter { it != index }.map { if (it > index) it - 1 else it }.toIntArray()
            if (current > index) current--
            anchor.entryChanged(id)
        }

        /** Another entry becomes current (playback advances, a jump, "previous", repeat). */
        fun playAt(id: String) {
            current = entries.indexOf(id)
            anchor.currentChanged(playOrder, currentPos(), ::entryIdAt)
        }

        fun queueOrder() = entries.toList()
        fun played() = playOrder.map { entries[it] }
    }

    private fun normal() = Queue(letters.toMutableList(), intArrayOf(0, 1, 2, 3, 4))
    private fun shuffled() = Queue(letters.toMutableList(), intArrayOf(0, 3, 1, 4, 2)) // A D B E C

    @Test
    fun withoutShuffleConsecutiveRequestsKeepTheirOrder() {
        val q = normal()
        q.playNext("X")
        q.playNext("Y")
        assertEquals(listOf("A", "X", "Y", "B", "C", "D", "E"), q.queueOrder())
        assertEquals(q.queueOrder(), q.played())
    }

    @Test
    fun withShuffleItGoesRightAfterTheCurrentEntryInBothOrders() {
        val q = shuffled()
        q.playNext("X")
        assertEquals("queue order: after A, the rest as it was", listOf("A", "X", "B", "C", "D", "E"), q.queueOrder())
        assertEquals("play order: after A, the rest as it was", listOf("A", "X", "D", "B", "E", "C"), q.played())
        q.playNext("Y")
        assertEquals(listOf("A", "X", "Y", "B", "C", "D", "E"), q.queueOrder())
        assertEquals(listOf("A", "X", "Y", "D", "B", "E", "C"), q.played())
    }

    @Test
    fun anAnchorThatIsNotTheCurrentEntryStillLeadsTheBlock() {
        val q = normal()
        q.playNext("X")
        q.playNext("Y")
        q.current = 1 // X plays now; Y (the anchor) is still upcoming
        q.playNext("Z")
        assertEquals(listOf("A", "X", "Y", "Z", "B", "C", "D", "E"), q.queueOrder())
    }

    @Test
    fun aConsumedAnchorNoLongerApplies() {
        val q = normal()
        q.playNext("X")
        q.current = 1 // X, the anchor, is current
        q.playNext("Y")
        assertEquals("right after the current entry", listOf("A", "X", "Y", "B", "C", "D", "E"), q.queueOrder())
        q.current = 4 // C plays: X and Y are history
        q.playNext("Z")
        assertEquals(listOf("A", "X", "Y", "B", "C", "Z", "D", "E"), q.queueOrder())
    }

    @Test
    fun aMovedOrRemovedAnchorIsDropped() {
        val q = normal()
        q.playNext("X")
        q.anchor.entryChanged("X")
        assertEquals(emptyList<String>(), q.anchor.members)
        q.playNext("Y")
        assertEquals("after the current entry, not after X", listOf("A", "Y", "X", "B", "C", "D", "E"), q.queueOrder())
        q.anchor.entryChanged("not-in-the-block")
        assertEquals("other entries do not affect it", listOf("Y"), q.anchor.members)
    }

    @Test
    fun aReplacedQueueHasNoAnchor() {
        val q = normal()
        q.playNext("X")
        // A new queue: new entries (ids are never reused).
        q.entries = mutableListOf("P", "Q", "R")
        q.playOrder = intArrayOf(0, 1, 2)
        q.current = 0
        q.playNext("Y")
        assertEquals(listOf("P", "Y", "Q", "R"), q.queueOrder())
    }

    @Test
    fun aShuffleChangeDropsTheAnchor() {
        val q = normal()
        q.playNext("X")
        q.anchor.clear()
        q.playNext("Y")
        assertEquals(listOf("A", "Y", "X", "B", "C", "D", "E"), q.queueOrder())
    }

    @Test
    fun duplicatesAreSeparateEntries() {
        val q = normal()
        q.playNext("B")
        q.playNext("B")
        assertEquals(listOf("A", "B", "B", "B", "C", "D", "E"), q.queueOrder())
    }

    // --- The "play next" block: the entries chosen to play next that are still to come --------------

    /** A current, then X and Y chosen to play next: A X Y B C D E, block [X, Y]. */
    private fun withBlock(q: Queue = normal()): Queue = q.apply {
        playNext("X")
        playNext("Y")
    }

    @Test
    fun consecutiveRequestsFormABlockInTheOrderTheyWereMade() {
        val q = withBlock()
        q.playNext("Z")
        assertEquals(listOf("A", "X", "Y", "Z", "B", "C", "D", "E"), q.played())
        assertEquals(listOf("X", "Y", "Z"), q.anchor.members)
    }

    @Test
    fun movingAnEntryOutsideTheBlockKeepsTheBlock() {
        val q = withBlock()
        q.move("D", afterId = null) // D to the first upcoming place
        assertEquals(listOf("A", "D", "X", "Y", "B", "C", "E"), q.played())
        assertEquals(listOf("X", "Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "D", "X", "Y", "Z", "B", "C", "E"), q.played())
    }

    @Test
    fun movingTheLastMemberTakesItOutOfTheBlock() {
        val q = withBlock()
        q.move("Y", afterId = "C")
        assertEquals(listOf("X"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "X", "Z", "B", "C", "Y", "D", "E"), q.played())
    }

    @Test
    fun movingTheFirstMemberTakesItOutOfTheBlock() {
        val q = withBlock()
        q.move("X", afterId = "D")
        assertEquals(listOf("Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "Y", "Z", "B", "C", "D", "X", "E"), q.played())
    }

    @Test
    fun aMovedMemberLeavesTheBlockEvenIfItLandsNextToTheOthers() {
        val q = withBlock()
        q.move("X", afterId = "Y")
        assertEquals(listOf("A", "Y", "X", "B", "C", "D", "E"), q.played())
        assertEquals(listOf("Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals("after Y, the only member left", listOf("A", "Y", "Z", "X", "B", "C", "D", "E"), q.played())
    }

    @Test
    fun aMoveToTheFirstPlaceIsNotAPlayNextPriority() {
        val q = withBlock()
        q.move("Y", afterId = null)
        assertEquals(listOf("A", "Y", "X", "B", "C", "D", "E"), q.played())
        assertEquals(listOf("X"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "Y", "X", "Z", "B", "C", "D", "E"), q.played())
    }

    @Test
    fun membersNeedNotBeNextToEachOther() {
        val q = withBlock()
        q.move("D", afterId = "X") // A X D Y B C E
        assertEquals(listOf("X", "Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "X", "D", "Y", "Z", "B", "C", "E"), q.played())
    }

    @Test
    fun anEntryMovedRightAfterTheLastMemberComesAfterTheNextRequest() {
        val q = withBlock()
        q.move("D", afterId = "Y") // A X Y D B C E
        q.playNext("Z")
        assertEquals(listOf("A", "X", "Y", "Z", "D", "B", "C", "E"), q.played())
    }

    @Test
    fun removingMembers() {
        val q = withBlock()
        q.remove("X")
        assertEquals(listOf("Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "Y", "Z", "B", "C", "D", "E"), q.played())
        q.remove("Y")
        q.remove("Z")
        assertEquals(emptyList<String>(), q.anchor.members)
        q.playNext("W")
        assertEquals("right after the current entry", listOf("A", "W", "B", "C", "D", "E"), q.played())
    }

    @Test
    fun removingAnEntryOutsideTheBlockKeepsTheBlock() {
        val q = withBlock()
        q.remove("B")
        q.remove("E")
        assertEquals(listOf("X", "Y"), q.anchor.members)
    }

    @Test
    fun addToQueueDoesNotTouchTheBlock() {
        val q = withBlock()
        q.add("Q")
        assertEquals(listOf("X", "Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "X", "Y", "Z", "B", "C", "D", "E", "Q"), q.played())
    }

    @Test
    fun playbackReachingAMemberTakesItOutOfTheBlock() {
        val q = withBlock()
        q.playAt("X")
        assertEquals(listOf("Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "X", "Y", "Z", "B", "C", "D", "E"), q.played())
        q.playAt("Y")
        q.playAt("Z")
        assertEquals(emptyList<String>(), q.anchor.members)
        q.playNext("W")
        assertEquals("right after the current entry", listOf("A", "X", "Y", "Z", "W", "B", "C", "D", "E"), q.played())
    }

    @Test
    fun membersSkippedByAJumpDoNotComeBackWhenPlaybackGoesBack() {
        val q = withBlock()
        q.playAt("C") // forward, past X and Y
        assertEquals(emptyList<String>(), q.anchor.members)
        q.playAt("A") // back: X and Y are upcoming again, but no longer chosen to play next
        q.playNext("Z")
        assertEquals(listOf("A", "Z", "X", "Y", "B", "C", "D", "E"), q.played())
    }

    @Test
    fun goingBackKeepsMembersStillToCome() {
        val q = withBlock()
        q.playAt("B") // X and Y were skipped
        q.playNext("Z")
        q.playAt("A") // "previous", or a tap on the history: Z is still to come
        assertEquals(listOf("Z"), q.anchor.members)
    }

    @Test
    fun repeatingTheCurrentEntryChangesNothing() {
        val q = withBlock()
        q.playAt("A") // repeat one: the same entry again
        assertEquals(listOf("X", "Y"), q.anchor.members)
    }

    @Test
    fun repeatAllStartingOverDoesNotBringPlayedMembersBack() {
        val q = withBlock()
        for (id in listOf("X", "Y", "B", "C", "D", "E", "A")) q.playAt(id) // to the end and around to the start
        assertEquals(emptyList<String>(), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "Z", "X", "Y", "B", "C", "D", "E"), q.played())
    }

    @Test
    fun clearingEmptiesTheBlock() {
        val q = withBlock()
        q.anchor.clear() // shuffle change, clear upcoming, queue replaced
        assertEquals(emptyList<String>(), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "Z", "X", "Y", "B", "C", "D", "E"), q.played())
    }

    @Test
    fun withShuffleTheBlockFollowsThePlayOrder() {
        val q = withBlock(Queue(letters.toMutableList(), intArrayOf(0, 3, 1, 4, 2), shuffled = true)) // A D B E C
        assertEquals(listOf("A", "X", "Y", "D", "B", "E", "C"), q.played())
        q.move("E", afterId = null)
        assertEquals("the queue order does not change", listOf("A", "X", "Y", "B", "C", "D", "E"), q.queueOrder())
        q.move("X", afterId = "B")
        assertEquals(listOf("A", "E", "Y", "D", "B", "X", "C"), q.played())
        assertEquals(listOf("Y"), q.anchor.members)
        q.playNext("Z")
        assertEquals(listOf("A", "E", "Y", "Z", "D", "B", "X", "C"), q.played())
        q.add("Q")
        assertEquals(listOf("A", "E", "Y", "Z", "D", "B", "X", "C", "Q"), q.played())
        assertEquals(listOf("Y", "Z"), q.anchor.members)
    }

    @Test
    fun aBurstOfEditsKeepsEveryRule() {
        val q = withBlock()
        q.move("Y", afterId = null) // A Y X B C D E: [X]
        q.add("Q")
        q.playNext("Z") // after X
        q.remove("C")
        q.move("D", afterId = "X") // A Y X D Z B E Q
        q.playNext("W") // after Z, the last member
        assertEquals(listOf("A", "Y", "X", "D", "Z", "W", "B", "E", "Q"), q.played())
        assertEquals(listOf("X", "Z", "W"), q.anchor.members)
        q.playAt("Y")
        q.playAt("X")
        assertEquals(listOf("Z", "W"), q.anchor.members)
    }

    @Test
    fun insertingKeepsEveryExistingEntryInItsRelativeOrderForEveryPlace() {
        for (size in 1..7) {
            val order = IntArray(size) { (it * 3) % size }.let { if (it.toSet().size == size) it else IntArray(size) { i -> i } }
            for (newIndex in 0..size) for (after in 0 until size) {
                val result = order.inserted(newIndex, after)
                val context = "size=$size newIndex=$newIndex after=$after"
                assertEquals("a permutation of the new queue: $context", (0..size).toList(), result.sorted())
                assertEquals("right after its place: $context", newIndex, result[after + 1])
                assertEquals("the rest in order: $context", order.map { if (it >= newIndex) it + 1 else it }, result.filter { it != newIndex })
            }
        }
    }

    @Test
    fun insertedRefusesAPlaceOutsideTheOrder() {
        try {
            intArrayOf(0, 1).inserted(1, -1)
            throw AssertionError("expected a refusal")
        } catch (expected: IllegalArgumentException) {
        }
        assertArrayEquals(intArrayOf(0, 2, 1), intArrayOf(0, 1).inserted(2, 0).let { intArrayOf(it[0], it[1], it[2]) })
    }
}
