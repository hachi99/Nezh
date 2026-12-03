package com.hachicorp.nezh.library.playlist

/**
 * Positions of an ordered set (the playlists, or the entries of one playlist): spaced Longs, so a
 * move writes one row. Every stored position is within [MIN_POS]..[MAX_POS] (PlaylistStore, the only
 * writer, checks each one it computes), which keeps every calculation here free of overflow:
 * - two positions differ by at most 2^62 < Long.MAX_VALUE;
 * - room is checked by division or against MIN_POS + STEP / MAX_POS - STEP, never by adding first;
 * - the temporary positions of a compaction (Long.MIN_VALUE + i, i < Int.MAX_VALUE) are all below
 *   MIN_POS, so they never meet a stored position.
 * When there is no room, the set is compacted ([compacted]) and the operation computed again: after a
 * compaction there is always room, at the start, between neighbours and at the end.
 */
internal object PlaylistPositions {
    const val STEP = 1024L
    const val MIN_POS = -(1L shl 61)
    const val MAX_POS = 1L shl 61

    fun inBounds(position: Long): Boolean = position in MIN_POS..MAX_POS

    /** Positions for [count] rows added after [max] (null: an empty set), in order; null when there is no room. */
    fun appended(max: Long?, count: Int): List<Long>? {
        require(count >= 1)
        if (max == null) return List(count) { it * STEP }
        if (count > (MAX_POS - max) / STEP) return null
        return List(count) { max + STEP * (it + 1) }
    }

    /**
     * A position after [prev] and before [next]; no [prev]: at the start, no [next]: at the end, neither:
     * alone. Null when there is no room there.
     */
    fun between(prev: Long?, next: Long?): Long? {
        if (prev == null) return when {
            next == null -> 0
            next >= MIN_POS + STEP -> next - STEP
            else -> null
        }
        if (next == null) return if (prev <= MAX_POS - STEP) prev + STEP else null
        return if (next - prev >= 2) prev + (next - prev) / 2 else null
    }

    /** The positions of [count] rows after a compaction: 0, STEP, 2·STEP... */
    fun compacted(count: Int): List<Long> = List(count) { it * STEP }

    /** The first phase of a compaction: distinct, and below every valid position. */
    fun temporary(index: Int): Long = Long.MIN_VALUE + index
}
