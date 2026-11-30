package com.hachicorp.nezh.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueMovesTest {

    // --- planMove + moved: every legal and illegal move in orders of up to 7 entries ---------------

    @Test
    fun everyMoveInSmallOrdersKeepsTheCurrentEntryTheHistoryAndTheRelativeOrderOfTheRest() {
        for (size in 1..7) {
            val order = IntArray(size) { 10 + it } // queue indices, any values
            for (current in 0 until size) for (from in 0 until size) for (after in 0 until size) {
                val plan = planMove(size, current, from, after)
                val legal = from > current && after >= current && from != after
                if (!legal) {
                    assertEquals("size=$size current=$current from=$from after=$after", MovePlan.Refused, plan)
                    continue
                }
                val result = when (plan) {
                    MovePlan.Unchanged -> order
                    is MovePlan.Move -> order.moved(plan.from, plan.to)
                    MovePlan.Refused -> throw AssertionError("legal move refused: $size $current $from $after")
                }
                val moved = order[from]
                val target = order[after]
                val context = "size=$size current=$current from=$from after=$after"
                assertEquals("still a permutation: $context", order.sorted(), result.sorted())
                for (p in 0..current) assertEquals("current and history unchanged: $context", order[p], result[p])
                assertEquals("right after its destination: $context", result.indexOf(target) + 1, result.indexOf(moved))
                assertEquals("the others keep their relative order: $context", order.filter { it != moved }, result.filter { it != moved })
                if (plan == MovePlan.Unchanged) assertArrayEquals("unchanged means the same order: $context", order, result)
                if (plan is MovePlan.Move) assertFalse("a move changes the order: $context", order.contentEquals(result))
            }
        }
    }

    @Test
    fun movesToTheStartAndEndOfTheUpcomingEntriesAndBackAndForth() {
        val order = intArrayOf(0, 1, 2, 3, 4, 5) // current at 1: history 0, upcoming 2..5
        assertArrayEquals("to the start (after the current)", intArrayOf(0, 1, 5, 2, 3, 4), apply(order, current = 1, from = 5, after = 1))
        assertArrayEquals("to the end (after the last)", intArrayOf(0, 1, 3, 4, 5, 2), apply(order, current = 1, from = 2, after = 5))
        assertArrayEquals("forward", intArrayOf(0, 1, 3, 2, 4, 5), apply(order, current = 1, from = 2, after = 3))
        assertArrayEquals("backward", intArrayOf(0, 1, 2, 4, 3, 5), apply(order, current = 1, from = 4, after = 2))
    }

    @Test
    fun aMoveToWhereTheEntryAlreadyIsChangesNothing() {
        assertEquals(MovePlan.Unchanged, planMove(size = 5, current = 0, from = 3, after = 2))
        assertEquals(MovePlan.Unchanged, planMove(size = 5, current = 0, from = 1, after = 0))
    }

    @Test
    fun theCurrentEntryTheHistoryAndMovesBeforeTheCurrentEntryAreRefused() {
        assertEquals("the current entry", MovePlan.Refused, planMove(size = 5, current = 2, from = 2, after = 4))
        assertEquals("a history entry", MovePlan.Refused, planMove(size = 5, current = 2, from = 0, after = 4))
        assertEquals("before the current entry", MovePlan.Refused, planMove(size = 5, current = 2, from = 4, after = 1))
        assertEquals("after itself", MovePlan.Refused, planMove(size = 5, current = 2, from = 3, after = 3))
        assertEquals("empty queue", MovePlan.Refused, planMove(size = 0, current = -1, from = 0, after = 0))
    }

    private fun apply(order: IntArray, current: Int, from: Int, after: Int): IntArray =
        when (val plan = planMove(order.size, current, from, after)) {
            is MovePlan.Move -> order.moved(plan.from, plan.to)
            else -> throw AssertionError("not a move: $plan")
        }

    // --- dropAfter: a drop on the list, as the entry it follows -------------------------------------

    @Test
    fun everyDropBecomesTheMoveThatEndsAtTheDropPosition() {
        for (size in 1..7) for (current in 0 until size) for (from in 0 until size) for (to in 0 until size) {
            val after = dropAfter(size, current, from, to)
            val context = "size=$size current=$current from=$from to=$to"
            val legal = from > current && to > current && from != to
            if (!legal) {
                assertEquals("not a drop among the upcoming entries: $context", null, after)
                continue
            }
            // The service plans with the position it follows: it must end exactly where it was dropped.
            assertEquals(context, MovePlan.Move(from, to), planMove(size, current, from, after!!))
        }
    }

    @Test
    fun aDropFollowsTheRowThatWillPrecedeIt() {
        // [cur, a, b, c, d]: positions 0..4, the current entry at 0.
        assertEquals("a down to 3: [cur b c a d], after c", 3, dropAfter(5, current = 0, from = 1, to = 3))
        assertEquals("a down one: [cur b a c d], after b", 2, dropAfter(5, current = 0, from = 1, to = 2))
        assertEquals("d up one: [cur a b d c], after b", 2, dropAfter(5, current = 0, from = 4, to = 3))
        assertEquals("c to the first upcoming place: after the current entry", 0, dropAfter(5, current = 0, from = 3, to = 1))
        assertEquals("a to the last place: after d", 4, dropAfter(5, current = 0, from = 1, to = 4))
        assertEquals("with history: current at 2", 2, dropAfter(6, current = 2, from = 5, to = 3))
    }

    // --- PendingMoves: the optimistic view -----------------------------------------------------------

    /** Queue index i is entry "e$i". */
    private val ids: (Int) -> String? = { "e$it" }
    private val base = intArrayOf(0, 1, 2, 3, 4) // current: queue index 0

    private fun PendingMoves.shown(order: IntArray = base, shuffled: Boolean = false) = applyTo(order, current = 0, shuffled, ids)

    @Test
    fun aPendingMoveIsShownAtOnce() {
        val moves = PendingMoves()
        moves.add(opSeq = 1, entryId = "e4", afterEntryId = null, shuffled = false)
        assertArrayEquals(intArrayOf(0, 4, 1, 2, 3), moves.shown())
    }

    @Test
    fun anAcceptedMoveIsKeptUntilThePlayerUpdateThatContainsIt() {
        val moves = PendingMoves()
        moves.add(1, "e4", null, false)
        assertFalse("nothing accepted yet", moves.playerUpdated())
        assertArrayEquals("an update before the result does not drop it", intArrayOf(0, 4, 1, 2, 3), moves.shown())
        moves.accepted(1, changed = true)
        assertArrayEquals(intArrayOf(0, 4, 1, 2, 3), moves.shown())
        assertTrue(moves.playerUpdated())
        assertTrue(moves.isEmpty)
        // The player's own order now contains it; applying it again would change nothing anyway.
    }

    @Test
    fun aRefusedMoveIsUndoneAndReportedOnce() {
        val moves = PendingMoves()
        moves.add(1, "e4", null, false)
        assertTrue(moves.refused(1))
        assertFalse("reported once", moves.refused(1))
        assertArrayEquals(base, moves.shown())
    }

    @Test
    fun anAcceptedMoveThatChangedNothingIsDroppedAtOnce() {
        val moves = PendingMoves()
        moves.add(1, "e1", null, false)
        moves.accepted(1, changed = false)
        assertTrue(moves.isEmpty)
    }

    @Test
    fun whenTheFirstOfTwoMovesIsRefusedTheSecondStays() {
        val moves = PendingMoves()
        moves.add(1, "e4", null, false) // → 0 4 1 2 3
        moves.add(2, "e1", "e3", false) // → 0 4 2 3 1
        assertArrayEquals(intArrayOf(0, 4, 2, 3, 1), moves.shown())
        moves.refused(1)
        assertArrayEquals("only the refused move is undone", intArrayOf(0, 2, 3, 1, 4), moves.shown())
    }

    @Test
    fun resultsInAnyOrderOnlyAffectTheirOwnMove() {
        val moves = PendingMoves()
        moves.add(1, "e4", null, false)
        moves.add(2, "e1", "e3", false)
        moves.accepted(2, changed = true)
        moves.playerUpdated() // drops 2 only: 1 has no result yet
        assertArrayEquals("move 1 still shown", intArrayOf(0, 4, 1, 2, 3), moves.shown())
        assertFalse(moves.isEmpty)
    }

    @Test
    fun movesThatNoLongerApplyAreSkippedAndLaterOnesStillApply() {
        val moves = PendingMoves()
        moves.add(1, "gone", null, false)
        moves.add(2, "e3", "e9", false) // destination gone
        moves.add(3, "e2", null, false)
        assertArrayEquals(intArrayOf(0, 2, 1, 3, 4), moves.shown())
    }

    @Test
    fun aMoveIsShownOnlyOnTheKindOfOrderItWasMadeFor() {
        val moves = PendingMoves()
        moves.add(1, "e4", null, shuffled = true)
        assertArrayEquals("not on the queue order", base, moves.shown(shuffled = false))
        val playOrder = intArrayOf(0, 3, 1, 4, 2)
        assertArrayEquals("on the shuffle order", intArrayOf(0, 4, 3, 1, 2), moves.shown(playOrder, shuffled = true))
    }

    @Test
    fun clearingDropsEverything() {
        val moves = PendingMoves()
        moves.add(1, "e4", null, false)
        moves.clear()
        assertTrue(moves.isEmpty)
        assertArrayEquals(base, moves.shown())
    }
}
