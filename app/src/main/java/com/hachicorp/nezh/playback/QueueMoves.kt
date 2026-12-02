package com.hachicorp.nezh.playback

/*
 * Manual moves in the queue, as pure functions over an order: queue indices in the order they play
 * (the queue order, or the shuffle order). Positions are places in that order, not queue indices.
 * The service uses them for the move itself and PlayerConnection for the optimistic view, so both
 * follow exactly the same rules.
 */

/** What a move becomes. */
internal sealed interface MovePlan {
    /** Not allowed: it would touch the current entry or the history. */
    data object Refused : MovePlan

    /** Allowed, but the entry already is there. */
    data object Unchanged : MovePlan

    /** The entry at position [from] ends at position [to]. */
    data class Move(val from: Int, val to: Int) : MovePlan
}

/**
 * Moving the entry at position [from] to right after the one at position [after], in an order of
 * [size] entries where the current entry is at position [current]. Only upcoming entries (after the
 * current one) move, and only among the upcoming places: the current entry and the history never
 * change. [after] == [current] means first among the upcoming entries.
 */
internal fun planMove(size: Int, current: Int, from: Int, after: Int): MovePlan {
    if (current !in 0 until size || from !in 0 until size || after !in 0 until size) return MovePlan.Refused
    if (from <= current || after < current || from == after) return MovePlan.Refused
    // Taking the entry out first shifts the places after it down by one.
    val to = if (after < from) after + 1 else after
    return if (to == from) MovePlan.Unchanged else MovePlan.Move(from, to)
}

/**
 * A drop on the list as a move: the entry at position [from] is dropped at position [to] of an
 * order of [size] entries (the current entry at position [current]). Returns the position, in the
 * order before the move, of the entry it will follow ([current]: first among the upcoming entries),
 * so that [planMove] with it ends the entry exactly at [to]; null if it is not a drop of an upcoming
 * entry among the upcoming places.
 */
internal fun dropAfter(size: Int, current: Int, from: Int, to: Int): Int? {
    if (current !in 0 until size || from !in current + 1 until size || to !in current + 1 until size || from == to) return null
    // Without the entry the others close up: moving down, it ends after the one now at [to];
    // moving up, after the one before [to].
    return if (to > from) to else to - 1
}

/** A copy of this order with the element at position [from] moved to position [to]. */
internal fun IntArray.moved(from: Int, to: Int): IntArray {
    val result = copyOf()
    if (from < to) System.arraycopy(this, from + 1, result, from, to - from)
    else System.arraycopy(this, to, result, to + 1, from - to)
    result[to] = this[from]
    return result
}

/**
 * A copy of this order with a new entry: queue index [newIndex] is inserted in the queue (existing
 * indices from [newIndex] up shift by one) and placed in this order right after position [after].
 * Every existing entry keeps its relative order.
 */
internal fun IntArray.inserted(newIndex: Int, after: Int): IntArray {
    require(after in indices) { "insert after position $after of $size" }
    val result = IntArray(size + 1)
    var p = 0
    for (i in indices) {
        result[p++] = if (this[i] >= newIndex) this[i] + 1 else this[i]
        if (i == after) result[p++] = newIndex
    }
    return result
}

/**
 * Where "play next" inserts: after the block of entries it inserted that are still to come, so
 * consecutive requests play in the order they were made; with no such entry, right after the current
 * one. The block is a list of entry ids, in the order they were inserted.
 * - An entry leaves the block for good when it is moved by hand (wherever it lands) or removed, and
 *   when it stops being upcoming: it plays, or playback jumps past it. Going back later does not
 *   bring it back.
 * - Moving other entries, even between members, does not change who is in the block.
 * - The block is emptied when shuffle changes, the upcoming entries are cleared or the queue is
 *   replaced (ids are never reused, so entries of an old queue could never match anyway).
 * Positions are places in an order: queue indices in the order that plays, the current entry at
 * position `current`; `entryIdAt` gives a queue index's entry id.
 * Service, player thread only.
 */
internal class PlayNextAnchor {

    private val block = ArrayList<String>()

    /** The entry ids in the block, in the order they were inserted. */
    val members: List<String> get() = block.toList()

    /**
     * The position in [order] after which "play next" inserts: the last place, in the order that
     * plays, of an upcoming member; [current] when there is none. Members no longer upcoming leave.
     */
    fun insertAfter(order: IntArray, current: Int, entryIdAt: (Int) -> String?): Int =
        upcomingMembers(order, current, entryIdAt).values.maxOrNull() ?: current

    /** "Play next" inserted [entryId]: it joins the end of the block. */
    fun inserted(entryId: String) {
        block += entryId
    }

    /** [entryId] was moved by hand or removed: it is no longer chosen to play next. */
    fun entryChanged(entryId: String) {
        block.remove(entryId)
    }

    /** Another entry became current: members it reached or passed leave the block. */
    fun currentChanged(order: IntArray, current: Int, entryIdAt: (Int) -> String?) {
        upcomingMembers(order, current, entryIdAt)
    }

    /** Shuffle changed, the upcoming entries were cleared or the queue was replaced. */
    fun clear() {
        block.clear()
    }

    /** The block of a restored session: [entryIds], in their order (see PlaybackSessionStore). */
    fun restore(entryIds: List<String>) {
        block.clear()
        block += entryIds
    }

    /** Positions of the members still upcoming in [order]; the others leave the block. */
    private fun upcomingMembers(order: IntArray, current: Int, entryIdAt: (Int) -> String?): Map<String, Int> {
        if (block.isEmpty()) return emptyMap()
        val wanted = block.toHashSet()
        val found = HashMap<String, Int>()
        for (position in current + 1 until order.size) {
            val id = entryIdAt(order[position])
            if (id != null && id in wanted) found[id] = position
        }
        block.retainAll(found.keys)
        return found
    }
}

/**
 * Moves sent to the service whose outcome the player does not show yet. The optimistic view applies
 * them, in the order they were asked for, on top of the last queue the player showed.
 * - Accepted with a change: kept until the next player update, which already contains it (a
 *   result arrives before the update with the state it changed; verified with Media3 1.11.1).
 * - Accepted without a change, or refused: dropped at once.
 * Applying a move to an order that already contains it changes nothing, so a move kept longer than
 * needed never shows a wrong order. A move that no longer applies (an entry is gone, or no longer
 * upcoming) is skipped; later moves still apply.
 * Main thread only.
 */
internal class PendingMoves {

    private class Pending(val opSeq: Long, val entryId: String, val afterEntryId: String?, val shuffled: Boolean) {
        var accepted = false
    }

    private val pending = ArrayList<Pending>()

    val isEmpty: Boolean get() = pending.isEmpty()

    /** [entryId] to right after [afterEntryId] (null: after the current entry), in the shuffle order if [shuffled]. */
    fun add(opSeq: Long, entryId: String, afterEntryId: String?, shuffled: Boolean) {
        pending += Pending(opSeq, entryId, afterEntryId, shuffled)
    }

    /** The service applied [opSeq]; [changed] is false when the entry already was there. */
    fun accepted(opSeq: Long, changed: Boolean) {
        val move = pending.firstOrNull { it.opSeq == opSeq } ?: return
        if (changed) move.accepted = true else pending.remove(move)
    }

    /** The service refused [opSeq]. True if it was pending, so a refusal is reported once. */
    fun refused(opSeq: Long): Boolean = pending.removeAll { it.opSeq == opSeq }

    /** The player's queue changed: it contains every move accepted before. True if any was dropped. */
    fun playerUpdated(): Boolean = pending.removeAll { it.accepted }

    fun clear() = pending.clear()

    /**
     * [order] (queue indices in the order shown, the current entry at position [current]) with the
     * pending moves made for this kind of order ([shuffled]) applied. [entryIdAt] gives the entry id
     * of a queue index.
     */
    fun applyTo(order: IntArray, current: Int, shuffled: Boolean, entryIdAt: (Int) -> String?): IntArray {
        var result = order
        for (move in pending) {
            if (move.shuffled != shuffled) continue
            val from = result.positionOf(move.entryId, entryIdAt) ?: continue
            val after = move.afterEntryId?.let { result.positionOf(it, entryIdAt) ?: continue } ?: current
            val plan = planMove(result.size, current, from, after)
            if (plan is MovePlan.Move) result = result.moved(plan.from, plan.to)
        }
        return result
    }

    private fun IntArray.positionOf(entryId: String, entryIdAt: (Int) -> String?): Int? =
        indexOfFirst { entryIdAt(it) == entryId }.takeIf { it >= 0 }
}
