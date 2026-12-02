package com.hachicorp.nezh.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class PlaybackSessionTest {

    private fun entry(id: String, track: String = "track-$id") = SavedEntry(id, track, "content://p/tree/f/document/$track")

    /** The same track queued three times: three entries, each with its own id. */
    private val a1 = entry("e1", "A")
    private val b = entry("e2", "B")
    private val a2 = entry("e3", "A")
    private val c = entry("e4", "C")
    private val a3 = entry("e5", "A")
    private val queue = listOf(a1, b, a2, c, a3)

    private fun session(
        entries: List<SavedEntry> = queue,
        current: String? = "e3",
        position: Long = 61_000,
        shuffle: Boolean = false,
        order: List<Int>? = null,
        repeat: Int = Player.REPEAT_MODE_OFF,
        block: List<String> = emptyList(),
    ) = SavedSession(entries, current, position, wasPlaying = true, shuffle, order, repeat, block)

    // --- What is restored ----------------------------------------------------------------------

    @Test
    fun everyEntryIsRestoredInItsPlaceWithItsOwnIdDuplicatesIncluded() {
        val plan = restorePlan(session())
        assertEquals(queue, plan.entries)
        assertEquals(listOf("e1", "e2", "e3", "e4", "e5"), plan.entries.map { it.entryId })
        assertEquals(listOf("A", "B", "A", "C", "A"), plan.entries.map { it.trackId })
        assertEquals("the second A, not the first", 2, plan.currentIndex)
        assertEquals(61_000, plan.positionMs)
    }

    @Test
    fun theExactShuffleOrderIsKept() {
        val order = listOf(2, 4, 0, 3, 1)
        val plan = restorePlan(session(shuffle = true, order = order))
        assertEquals(true, plan.shuffleEnabled)
        assertEquals(order, plan.shuffleOrder)
    }

    @Test
    fun anOrderThatIsNotAnOrderOfTheseEntriesIsNotUsed() {
        assertNull("too short", restorePlan(session(shuffle = true, order = listOf(2, 4, 0, 3))).shuffleOrder)
        assertNull("repeated index", restorePlan(session(shuffle = true, order = listOf(2, 2, 0, 3, 1))).shuffleOrder)
        assertNull("out of range", restorePlan(session(shuffle = true, order = listOf(2, 5, 0, 3, 1))).shuffleOrder)
        assertNull("shuffle off", restorePlan(session(shuffle = false, order = listOf(2, 4, 0, 3, 1))).shuffleOrder)
    }

    @Test
    fun anUnknownCurrentEntryBecomesTheFirstInTheOrderThatPlaysFromItsStart() {
        val plain = restorePlan(session(current = "gone"))
        assertEquals(0, plain.currentIndex)
        assertEquals(0, plain.positionMs)
        val shuffled = restorePlan(session(current = null, shuffle = true, order = listOf(3, 1, 0, 2, 4)))
        assertEquals(3, shuffled.currentIndex)
        assertEquals(0, shuffled.positionMs)
    }

    @Test
    fun thePlayNextBlockKeepsItsOrderAndOnlyEntriesInTheQueue() {
        val plan = restorePlan(session(block = listOf("e4", "gone", "e2", "e4")))
        assertEquals(listOf("e4", "e2"), plan.playNextBlock)
    }

    @Test
    fun repeatIsKeptAndAnUnknownValueIsOff() {
        assertEquals(Player.REPEAT_MODE_ALL, restorePlan(session(repeat = Player.REPEAT_MODE_ALL)).repeatMode)
        assertEquals(Player.REPEAT_MODE_ONE, restorePlan(session(repeat = Player.REPEAT_MODE_ONE)).repeatMode)
        assertEquals(Player.REPEAT_MODE_OFF, restorePlan(session(repeat = 7)).repeatMode)
    }

    @Test
    fun anEmptySessionIsRestoredEmptyWithItsModes() {
        val plan = restorePlan(session(entries = emptyList(), current = null, shuffle = true, repeat = Player.REPEAT_MODE_ALL, block = listOf("e1")))
        assertEquals(emptyList<SavedEntry>(), plan.entries)
        assertEquals(-1, plan.currentIndex)
        assertEquals(true, plan.shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, plan.repeatMode)
        assertEquals(emptyList<String>(), plan.playNextBlock)
    }

    // --- Position ------------------------------------------------------------------------------

    @Test
    fun aFinishedEntryIsSavedAtItsStart() {
        assertEquals(0, savedPosition(positionMs = 180_000, durationMs = 180_000, ended = false))
        assertEquals(0, savedPosition(positionMs = 179_000, durationMs = 180_000, ended = true))
        assertEquals(179_000, savedPosition(positionMs = 179_000, durationMs = 180_000, ended = false))
        assertEquals("duration unknown", 50_000, savedPosition(positionMs = 50_000, durationMs = C.TIME_UNSET, ended = false))
        assertEquals(0, savedPosition(positionMs = -5, durationMs = 1_000, ended = false))
    }

    // --- Stored form ---------------------------------------------------------------------------

    @Test
    fun theStoredRowsReadBackAsTheSameSession() {
        val saved = session(shuffle = true, order = listOf(2, 4, 0, 3, 1), repeat = Player.REPEAT_MODE_ONE, block = listOf("e4", "e2"))
        val (row, entries) = saved.toRows(savedAt = 123)
        assertEquals(listOf(0, 1, 2, 3, 4), entries.map { it.queueIndex })
        assertEquals("each entry knows its place in the order", listOf(2, 4, 0, 3, 1), entries.map { it.shufflePosition })
        assertEquals(saved, savedSessionOf(row, entries))
        assertEquals("rows in any order", saved, savedSessionOf(row, entries.reversed()))
    }

    @Test
    fun withShuffleOffNoOrderIsStored() {
        val (row, entries) = session().toRows(savedAt = 1)
        assertEquals(List(5) { null }, entries.map { it.shufflePosition })
        assertEquals(session(), savedSessionOf(row, entries))
    }

    @Test
    fun anEmptySessionIsStoredAsARowWithoutEntries() {
        val empty = session(entries = emptyList(), current = null, position = 0)
        val (row, entries) = empty.toRows(savedAt = 1)
        assertEquals(emptyList<Any>(), entries)
        assertNull(row.currentEntryId)
        assertEquals(empty, savedSessionOf(row, entries))
    }

    @Test
    fun aDamagedStoredOrderIsDropped() {
        val (row, entries) = session(shuffle = true, order = listOf(2, 4, 0, 3, 1)).toRows(savedAt = 1)
        val gap = entries.map { if (it.entryId == "e4") it.copy(shufflePosition = 9) else it }
        assertNull(savedSessionOf(row, gap).shuffleOrder)
        val missing = entries.map { if (it.entryId == "e4") it.copy(shufflePosition = null) else it }
        assertNull(savedSessionOf(row, missing).shuffleOrder)
    }

    // --- Writes --------------------------------------------------------------------------------

    @Test
    fun theLatestWriteWinsAndAPendingQueueChangeIsNeverLost() {
        val full = SessionWrite.Full(session())
        val position = SessionWrite.Position("e4", 5_000, wasPlaying = false)
        assertEquals(position, null.then(position))
        assertEquals("position, then a newer position", SessionWrite.Position("e1", 1, true), position.then(SessionWrite.Position("e1", 1, true)))
        val newer = SessionWrite.Full(session(entries = emptyList(), current = null))
        assertEquals("a newer whole session replaces anything waiting", newer, full.then(newer))
        assertEquals(newer, position.then(newer))
        assertEquals(
            "a position after a waiting session updates that session",
            SessionWrite.Full(session(current = "e4", position = 5_000).copy(wasPlaying = false)),
            full.then(position),
        )
    }

    // --- NezhShuffleOrder round trip -----------------------------------------------------------

    @Test
    fun aSavedShuffleOrderIsRestoredExactly() {
        val original = NezhShuffleOrder.startingAt(3, 40, { 3 }, Random(7))
        val saved = original.playOrderArray()
        val restored = NezhShuffleOrder.ofPlayOrder(saved, { 3 })
        assertEquals(saved.toList(), restored.playOrderArray().toList())
        assertEquals(original.firstIndex, restored.firstIndex)
        (0 until 40).forEach { assertEquals("next of $it", original.getNextIndex(it), restored.getNextIndex(it)) }
    }

    // --- Relocation before a folder is removed -------------------------------------------------

    @Test
    fun aRelocationNotStartedInTimeIsCancelledAndNeverRuns() {
        val relocation = SessionRelocation()
        assertEquals(false, relocation.await(startTimeoutMs = 50, runTimeoutMs = 1_000))
        assertEquals("the writer must not run it any more", false, relocation.start())
    }

    @Test
    fun aRelocationThatStartedIsWaitedForAndItsResultCounts() {
        val relocation = SessionRelocation()
        assertEquals(true, relocation.start())
        val finisher = Thread {
            Thread.sleep(300) // past the start timeout: it is running, so it is waited for
            relocation.finish(ok = true)
        }.apply { start() }
        assertEquals(true, relocation.await(startTimeoutMs = 50, runTimeoutMs = 5_000))
        finisher.join()
    }

    @Test
    fun aFailedOrTooSlowRelocationIsNotASuccess() {
        val failed = SessionRelocation().apply { start(); finish(ok = false) }
        assertEquals(false, failed.await(startTimeoutMs = 1_000, runTimeoutMs = 1_000))
        val slow = SessionRelocation().apply { start() }
        assertEquals("still running when the wait ends", false, slow.await(startTimeoutMs = 50, runTimeoutMs = 50))
        val done = SessionRelocation().apply { start(); finish(ok = true) }
        assertEquals(true, done.await(startTimeoutMs = 1_000, runTimeoutMs = 1_000))
    }
}
