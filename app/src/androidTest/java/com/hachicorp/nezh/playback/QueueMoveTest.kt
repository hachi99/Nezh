package com.hachicorp.nezh.playback

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Manual moves (MOVE_ENTRY) through the real path: PlayerConnection or a MediaController →
 * PlaybackService → ExoPlayer with NezhShuffleOrder, on real MP3s served by the SAF-style provider.
 * Entries are named by entry id; "the queue order" is the player's queue, "the play order" the
 * order it plays in (with shuffle, the shuffle order).
 */
@RunWith(AndroidJUnit4::class)
class QueueMoveTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "m")
    private val library = (1..LARGE_QUEUE).map { track("t$it") }
    private val tracks = library.take(6)

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    private fun track(name: String): Track {
        val docId = "m/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "m"),
        )
    }

    @Before
    fun setUp() {
        // ~20 s tagged MP3 per entry (in-memory provider, nothing written to storage).
        val spec = (1..LARGE_QUEUE).joinToString("\n") { "m/t$it.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        val future = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        watcher = future.get(10, TimeUnit.SECONDS)
        onMain {
            watcher.stop()
            watcher.clearMediaItems()
            watcher.repeatMode = Player.REPEAT_MODE_OFF
        }
        setShuffle(false)
        waitUntil("connected") { connection.state.value.connection == ConnectionStatus.CONNECTED }
    }

    @After
    fun tearDown() {
        setShuffle(false)
        onMain {
            watcher.stop()
            watcher.clearMediaItems()
            watcher.release()
            connection.disconnect()
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitUntil(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!onMain(condition)) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Timed out: $message")
            SystemClock.sleep(30)
        }
    }

    private fun setShuffle(on: Boolean) {
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(on) }.get(10, TimeUnit.SECONDS).resultCode)
        waitUntil("shuffle $on") { watcher.shuffleModeEnabled == on }
    }

    /**
     * Plays [list] from [start] and returns the entry ids, once confirmed everywhere. [replacing]: the
     * entries of the queue it replaces, so an identical-looking old queue is not taken for the new one.
     */
    private fun play(list: List<Track>, start: Int, replacing: List<String> = emptyList()): List<String> {
        onMain { MainScope().launch { connection.playTracks(list, start) } }
        waitUntil("playing") {
            watcher.isPlaying && watcher.currentMediaItemIndex == start && watcher.mediaItemCount == list.size &&
                queueOrder().all { it != null && it !in replacing } && uiOrder() == queueOrder()
        }
        return onMain { queueOrder().map { it!! } }
    }

    // All on the main thread.
    /** Entry ids in the player's queue order (as another controller sees it). */
    private fun queueOrder(): List<String?> = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() }

    /** Entry ids in the order the player plays them. */
    private fun playOrder(): List<String?> {
        val timeline = watcher.currentTimeline
        val out = ArrayList<String?>()
        var i = timeline.getFirstWindowIndex(watcher.shuffleModeEnabled)
        while (i != C.INDEX_UNSET) {
            out += timeline.getWindow(i, Timeline.Window()).mediaItem.entryId()
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, watcher.shuffleModeEnabled)
        }
        return out
    }

    /** Entry ids in the order the UI shows them (the optimistic view included). */
    private fun uiOrder(): List<String?> = connection.state.value.queue.let { q ->
        if (q.shuffled) q.playOrder.map { q.entryIdAt(it) } else (0 until q.size).map { q[it].entryId }
    }

    private fun currentEntry(): String? = watcher.currentMediaItem?.entryId()

    /** Sends MOVE_ENTRY from the watcher and waits for the result. */
    private fun move(entryId: String, afterEntryId: String?, expectShuffle: Boolean = false): SessionResult =
        onMain { watcher.requestMove(entryId, afterEntryId, expectShuffle) }.get(10, TimeUnit.SECONDS)

    private fun assertMoved(result: SessionResult, changed: Boolean = true) {
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
        assertEquals("changed", changed, result.extras.getBoolean(PlaybackService.EXTRA_CHANGED))
    }

    private fun assertRefused(result: SessionResult) = assertEquals(SessionError.ERROR_INVALID_STATE, result.resultCode)

    /** Moves [entry] in [order] to right after [after] (null: after [current]). */
    private fun List<String>.movedAfter(entry: String, after: String?, current: String): List<String> {
        val rest = filter { it != entry }.toMutableList()
        rest.add(rest.indexOf(after ?: current) + 1, entry)
        return rest
    }

    // --- Without shuffle: the queue order --------------------------------------------------------

    @Test
    fun withoutShuffleEntriesMoveUpDownToTheStartAndToTheEndOfTheUpcomingOnes() {
        val e = play(tracks, 0)
        val position = onMain { watcher.currentPosition }
        var expected = e
        fun check(entry: String, after: String?) {
            assertMoved(move(entry, after))
            expected = expected.movedAfter(entry, after, e[0])
            waitUntil("queue order $expected") { queueOrder() == expected }
        }
        check(e[4], null) // to the start of the upcoming entries
        check(e[1], e[5]) // to the end
        check(e[2], e[3]) // down by one
        check(e[5], e[4]) // up
        onMain {
            assertEquals("the current entry did not change", e[0], currentEntry())
            assertTrue("still playing, position advancing", watcher.isPlaying && watcher.currentPosition > position)
        }
        assertEquals("the UI shows the player's order", expected, onMain { uiOrder() })
        onMain { connection.next() }
        waitUntil("the next entry is the one moved to the start") { currentEntry() == expected[1] }
    }

    @Test
    fun aMoveToWhereTheEntryAlreadyIsSucceedsWithoutAChange() {
        val e = play(tracks, 0)
        assertMoved(move(e[2], e[1]), changed = false)
        assertMoved(move(e[1], null), changed = false)
        assertEquals(e, onMain { queueOrder() })
    }

    // --- With shuffle: the play order only ---------------------------------------------------------

    @Test
    fun withShuffleAMoveChangesThePlayOrderAndNotTheQueueOrder() {
        val e = play(tracks, 0)
        setShuffle(true)
        val before = onMain { playOrder().map { it!! } }
        assertEquals("shuffle starts at the current entry", e[0], before.first())
        // The required example: play order A D B E C X, moving X right after A gives A X D B E C.
        val x = before.last()
        assertMoved(move(x, null, expectShuffle = true))
        val expected = listOf(before[0], x) + before.subList(1, before.size - 1)
        waitUntil("play order $expected") { playOrder() == expected }
        assertEquals("the queue order is unchanged", e, onMain { queueOrder() })
        waitUntil("the UI shows the new play order") { uiOrder() == expected }
        onMain { connection.next() }
        waitUntil("the moved entry plays next") { currentEntry() == x }
        // Shuffle off: the queue order plays again, as it was (D1).
        setShuffle(false)
        assertEquals(e, onMain { queueOrder() })
        assertEquals(e, onMain { playOrder() })
    }

    @Test
    fun withShuffleAMoveAfterAnotherEntryKeepsTheRestInOrder() {
        play(tracks, 0)
        setShuffle(true)
        val before = onMain { playOrder().map { it!! } }
        assertMoved(move(before[1], before[4], expectShuffle = true))
        val expected = before.movedAfter(before[1], before[4], before[0])
        waitUntil("play order $expected") { playOrder() == expected }
        assertMoved(move(before[5], before[2], expectShuffle = true))
        val expected2 = expected.movedAfter(before[5], before[2], before[0])
        waitUntil("play order $expected2") { playOrder() == expected2 }
    }

    // --- Refusals -----------------------------------------------------------------------------------

    @Test
    fun movesThatWouldTouchTheCurrentEntryOrTheHistoryAreRefused() {
        val e = play(tracks, 2) // history: e0 e1; current: e2
        assertRefused(move(e[2], e[4])) // the current entry
        assertRefused(move(e[0], e[4])) // a history entry
        assertRefused(move(e[4], e[1])) // to the history
        assertRefused(move(e[4], e[4])) // after itself
        assertRefused(move("no-such-entry", null))
        assertRefused(move(e[4], "no-such-entry"))
        assertEquals("nothing changed", e, onMain { queueOrder() })
    }

    @Test
    fun aMoveMadeForAnotherShuffleModeIsRefused() {
        val e = play(tracks, 0)
        assertRefused(move(e[4], null, expectShuffle = true))
        setShuffle(true)
        val order = onMain { playOrder() }
        assertRefused(move(e[4], null, expectShuffle = false))
        assertEquals(order, onMain { playOrder() })
        assertEquals(e, onMain { queueOrder() })
    }

    @Test
    fun aMoveWithoutItsArgumentsIsRejectedAsBadValue() {
        play(tracks, 0)
        val code = onMain { watcher.sendCustomCommand(PlaybackService.MOVE_ENTRY_COMMAND, Bundle.EMPTY) }.get(10, TimeUnit.SECONDS).resultCode
        assertEquals(SessionError.ERROR_BAD_VALUE, code)
    }

    @Test
    fun anEntryThatBecameCurrentCanNoLongerBeMoved() {
        val e = play(tracks, 0)
        onMain { connection.next() }
        waitUntil("e1 current") { currentEntry() == e[1] }
        assertRefused(move(e[1], e[4]))
        assertRefused(move(e[3], e[0])) // e0 is history now
        assertMoved(move(e[3], e[1])) // the current entry as destination: first upcoming
    }

    @Test
    fun movesForAReplacedQueueAreRefusedAndLeaveTheNewQueueAlone() {
        val old = play(tracks, 0)
        val new = play(tracks, 0, replacing = old) // same tracks, new entries
        assertRefused(move(old[4], null))
        // Asked through the UI right after a replacement: the command waits for the new queue
        // (outbox), then is refused, and the user is told.
        val refusedBefore = connection.state.value.refusedEdit
        onMain {
            // As the app launches it (lifecycleScope: Main.immediate): the replacement has started.
            CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(tracks, 0) }
            assertTrue(connection.moveEntry(new[4], null))
        }
        waitUntil("refused") { connection.state.value.refusedEdit != refusedBefore }
        val newest = onMain { queueOrder() }
        assertTrue("the newest queue is untouched", newest.none { it in new })
        waitUntil("the UI shows the player's queue") { uiOrder() == queueOrder() }
    }

    // --- Duplicates ---------------------------------------------------------------------------------

    @Test
    fun withDuplicatesOnlyTheNamedEntryMoves() {
        val t1 = tracks[0]
        val e = play(listOf(t1, tracks[1], t1, tracks[2], t1), 0) // t1 three times
        assertMoved(move(e[4], null)) // the third t1
        val expected = listOf(e[0], e[4], e[1], e[2], e[3])
        waitUntil("queue order $expected") { queueOrder() == expected }
        onMain {
            assertEquals(listOf(t1.id, t1.id, tracks[1].id, t1.id, tracks[2].id), (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).mediaId })
        }
    }

    // --- Ordering with other commands ---------------------------------------------------------------

    @Test
    fun consecutiveMovesSentAtOnceAllApplyInOrder() {
        val e = play(tracks, 0)
        val results = onMain { listOf(watcher.requestMove(e[5], null, false), watcher.requestMove(e[4], e[5], false), watcher.requestMove(e[1], e[3], false)) }
        results.forEach { assertMoved(it.get(10, TimeUnit.SECONDS)) }
        val expected = e.movedAfter(e[5], null, e[0]).movedAfter(e[4], e[5], e[0]).movedAfter(e[1], e[3], e[0])
        waitUntil("queue order $expected") { queueOrder() == expected }
    }

    @Test
    fun movesAreOrderedWithShuffleChanges() {
        val e = play(tracks, 0)
        // Shuffle on, then a move made for shuffle, sent at once: the move sees shuffle on.
        val (shuffled, moved) = onMain { watcher.requestShuffle(true) to watcher.requestMove(e[3], null, true) }
        assertEquals(SessionResult.RESULT_SUCCESS, shuffled.get(10, TimeUnit.SECONDS).resultCode)
        // Changed or not: the new random order may already have e3 right after the current entry.
        assertEquals(SessionResult.RESULT_SUCCESS, moved.get(10, TimeUnit.SECONDS).resultCode)
        waitUntil("e3 plays right after the current entry") { watcher.shuffleModeEnabled && playOrder().getOrNull(1) == e[3] }
        assertEquals("the queue order is unchanged", e, onMain { queueOrder() })
        // Shuffle off, then a move still made for shuffle: refused.
        val (off, stale) = onMain { watcher.requestShuffle(false) to watcher.requestMove(e[5], null, true) }
        assertEquals(SessionResult.RESULT_SUCCESS, off.get(10, TimeUnit.SECONDS).resultCode)
        assertRefused(stale.get(10, TimeUnit.SECONDS))
        waitUntil("shuffle off") { !watcher.shuffleModeEnabled }
        assertEquals(e, onMain { queueOrder() })
    }

    // --- The standard move commands (ForwardingPlayer) ----------------------------------------------

    @Test
    fun standardMovesAreRefusedAndOtherStandardCommandsStillWork() {
        val e = play(tracks, 0)
        onMain {
            watcher.moveMediaItem(4, 1)
            watcher.moveMediaItems(2, 4, 4)
        }
        // A round trip: the commands above were handled; the player ignored them.
        onMain { watcher.sendCustomCommand(PlaybackService.GET_ERROR_COMMAND, Bundle.EMPTY) }.get(10, TimeUnit.SECONDS)
        waitUntil("every controller shows the unmoved queue") { queueOrder() == e && uiOrder() == e }
        // Removing, adding, replacing and repeat still pass through the session.
        onMain { watcher.removeMediaItem(5) }
        waitUntil("removed") { watcher.mediaItemCount == 5 && connection.state.value.queue.size == 5 }
        onMain { watcher.addMediaItem(tracks[5].toMediaItem()) }
        waitUntil("added") { watcher.mediaItemCount == 6 && queueOrder().all { it != null } }
        onMain { watcher.replaceMediaItem(3, tracks[0].toMediaItem()) }
        waitUntil("replaced") { watcher.getMediaItemAt(3).mediaId == tracks[0].id }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        waitUntil("repeat all") { connection.state.value.repeatMode == Player.REPEAT_MODE_ALL }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_OFF }
        onMain { connection.next() }
        waitUntil("next") { currentEntry() == queueOrder()[1] }
    }

    // --- The optimistic view (PlayerConnection) -----------------------------------------------------

    @Test
    fun aMoveIsShownAtOnceAndStaysOnceConfirmed() {
        val e = play(tracks, 0)
        val expected = e.movedAfter(e[4], null, e[0])
        onMain {
            assertTrue(connection.moveInQueue(connection.state.value.queue, 4, 1))
            assertEquals("shown at once", expected, uiOrder())
            assertEquals("the player has not moved yet", e, queueOrder())
        }
        waitUntil("the player has it") { queueOrder() == expected }
        waitUntil("the UI shows the player's own queue again") { uiOrder() == expected && isPlayersOwn() }
        assertEquals(0L, connection.state.value.refusedEdit)
    }

    @Test
    fun withShuffleAMoveIsShownAtOnceInThePlayOrder() {
        play(tracks, 0)
        setShuffle(true)
        waitUntil("UI shows shuffle") { connection.state.value.queue.shuffled }
        val before = onMain { playOrder().map { it!! } }
        val expected = before.movedAfter(before[5], null, before[0])
        onMain {
            assertTrue(connection.moveEntry(before[5], null))
            assertEquals("shown at once", expected, uiOrder())
        }
        waitUntil("the player has it") { playOrder() == expected }
        waitUntil("the UI shows the player's own order again") { uiOrder() == expected && isPlayersOwn() }
    }

    // To make the service refuse a move the UI already shows, another controller turns shuffle on
    // just before it is sent: the UI made the move for the order without shuffle (expectShuffle),
    // so the service refuses it. Both are custom commands, run in the order sent. (A standard
    // command from another controller, such as removing an entry, is not ordered with them.)

    @Test
    fun aRefusedMoveIsUndoneAndTheUserIsToldOnce() {
        val e = play(tracks, 0)
        val refusedBefore = connection.state.value.refusedEdit
        onMain {
            watcher.requestShuffle(true)
            assertTrue(connection.moveEntry(e[5], e[3]))
            assertEquals("shown at once", e.movedAfter(e[5], e[3], e[0]), uiOrder())
        }
        waitUntil("refused") { connection.state.value.refusedEdit != refusedBefore }
        assertEquals("the queue order is unchanged", e, onMain { queueOrder() })
        waitUntil("the UI shows the player's order, without the move") { uiOrder() == playOrder() && isPlayersOwn() }
    }

    @Test
    fun whenTheFirstOfTwoMovesIsRefusedTheSecondIsKept() {
        val e = play(tracks, 0)
        val refusedBefore = connection.state.value.refusedEdit
        onMain {
            watcher.requestShuffle(true)
            assertTrue(connection.moveEntry(e[5], e[3])) // refused: made without shuffle
            watcher.requestShuffle(false)
            assertTrue(connection.moveEntry(e[4], null)) // applied
            assertEquals("both shown at once", e.movedAfter(e[5], e[3], e[0]).movedAfter(e[4], null, e[0]), uiOrder())
        }
        val expected = e.movedAfter(e[4], null, e[0])
        waitUntil("only the second move applied") { queueOrder() == expected && !watcher.shuffleModeEnabled }
        waitUntil("refused") { connection.state.value.refusedEdit != refusedBefore }
        waitUntil("the UI shows the player's queue") { uiOrder() == expected && isPlayersOwn() }
    }

    // --- Moves by position in the list shown (the queue screen's path: moveInQueue) -----------------

    /** This list with the element at [from] moved to [to], as a drop on the list leaves it. */
    private fun <T> List<T>.dropped(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }

    private fun shuffleShown() {
        setShuffle(true)
        waitUntil("the UI shows the play order") { connection.state.value.queue.shuffled && uiOrder() == playOrder() && isPlayersOwn() }
    }

    /** Moves by position through the UI path; the UI shows the result at once and the player plays it. */
    private fun moveShown(from: Int, to: Int) {
        val expected = onMain { uiOrder() }.dropped(from, to)
        onMain {
            assertTrue("$from → $to", connection.moveInQueue(connection.state.value.queue, from, to))
            assertEquals("shown at once: $from → $to", expected, uiOrder())
        }
        waitUntil("plays in the order shown: $from → $to") { playOrder() == expected && uiOrder() == expected && isPlayersOwn() }
    }

    @Test
    fun movesByPositionLandExactlyWhereDroppedInBothModes() {
        val e = play(tracks, 0)
        // To the first upcoming place, down, up, down by one, up by one, to the last place.
        val drops = listOf(5 to 1, 1 to 4, 4 to 2, 2 to 3, 3 to 2, 1 to 5)
        drops.forEach { (from, to) -> moveShown(from, to) }
        shuffleShown()
        val base = onMain { queueOrder() }
        drops.forEach { (from, to) -> moveShown(from, to) }
        assertEquals("with shuffle the queue order is unchanged", base, onMain { queueOrder() })
        assertEquals("the current entry", e[0], onMain { currentEntry() })
        assertEquals(0L, connection.state.value.refusedEdit)
    }

    @Test
    fun withShuffleAndHistoryPositionsAreThoseOfTheListShown() {
        play(tracks, 0)
        shuffleShown()
        onMain { connection.next() }
        // The current entry is now second in the list, wherever it is in the queue.
        waitUntil("the second entry plays") { currentEntry() == playOrder()[1] && uiOrder() == playOrder() }
        onMain {
            val q = connection.state.value.queue
            assertFalse("the current entry", connection.moveInQueue(q, 1, 3))
            assertFalse("a history entry", connection.moveInQueue(q, 0, 3))
            assertFalse("onto the current entry", connection.moveInQueue(q, 4, 1))
            assertFalse("into the history", connection.moveInQueue(q, 4, 0))
            assertFalse("past the end", connection.moveInQueue(q, 4, 6))
            assertFalse("where it is", connection.moveInQueue(q, 4, 4))
        }
        moveShown(5, 2) // to the first upcoming place
        moveShown(2, 4)
        moveShown(5, 3)
    }

    @Test
    fun withShuffleABurstOfMovesByPositionAllApplyInOrder() {
        play(tracks, 0)
        shuffleShown()
        val drops = listOf(5 to 1, 2 to 4, 3 to 1, 1 to 5)
        val expected = drops.fold(onMain { uiOrder() }) { order, (from, to) -> order.dropped(from, to) }
        onMain {
            // Each on the list as it shows the previous ones, without waiting for the player.
            drops.forEach { (from, to) -> assertTrue(connection.moveInQueue(connection.state.value.queue, from, to)) }
            assertEquals("all shown at once", expected, uiOrder())
        }
        waitUntil("the player has them all") { playOrder() == expected && uiOrder() == expected && isPlayersOwn() }
        assertEquals(0L, connection.state.value.refusedEdit)
    }

    @Test
    fun withShuffleAndDuplicatesOnlyTheEntryAtThatPositionMoves() {
        val t1 = tracks[0]
        val e = play(listOf(t1, tracks[1], t1, tracks[2], t1, t1), 0) // t1 four times
        shuffleShown()
        val mediaIdOf = onMain { (0 until watcher.mediaItemCount).associate { watcher.getMediaItemAt(it).entryId() to watcher.getMediaItemAt(it).mediaId } }
        val shown = onMain { uiOrder() }
        val from = (2 until shown.size).last { mediaIdOf[shown[it]] == t1.id }
        moveShown(from, 1)
        assertEquals("the queue order is unchanged", e, onMain { queueOrder() })
        assertEquals("every entry keeps its own id", 6, onMain { playOrder() }.toSet().size)
    }

    @Test
    fun turningShuffleOffBringsBackTheQueueOrderWithoutRemovedEntries() {
        val e = play(library.take(20), 0)
        shuffleShown()
        // While shuffling: a move, a removal and two songs played.
        moveShown(19, 10)
        val removed = onMain { playOrder()[5]!! }
        onMain {
            val q = connection.state.value.queue
            assertTrue(connection.removeFromQueue(q, q.playOrder[5]))
        }
        waitUntil("removed") { watcher.mediaItemCount == 19 && removed !in queueOrder() && uiOrder() == playOrder() }
        val firstPlayed = onMain { playOrder().take(3).map { it!! } }
        onMain { connection.next() }
        waitUntil("second") { currentEntry() == firstPlayed[1] }
        onMain { connection.next() }
        waitUntil("third") { currentEntry() == firstPlayed[2] }
        val current = firstPlayed[2]
        val shuffledOrder = onMain { playOrder().map { it!! } }

        setShuffle(false)
        val base = e - removed
        assertEquals("the queue order, without the removed entry", base, onMain { queueOrder() })
        assertEquals("it plays in the queue order", base, onMain { playOrder() })
        assertEquals("the current entry keeps playing", current, onMain { currentEntry() })
        // From the current entry on, in the queue order: songs played while shuffling may come again.
        val upcoming = base.drop(base.indexOf(current) + 1)
        firstPlayed.take(2).filter { base.indexOf(it) > base.indexOf(current) }.forEach { assertTrue(it in upcoming) }
        waitUntil("the UI shows the queue order") { uiOrder() == base && !connection.state.value.queue.shuffled }

        setShuffle(true)
        val again = onMain { playOrder().map { it!! } }
        assertEquals("a new order starts at the current entry", current, again.first())
        assertEquals("the queue order is unchanged", base, onMain { queueOrder() })
        // The upcoming entries are not in the old shuffled (and manually moved) order: a new order.
        val rest = again.drop(1)
        assertNotEquals(shuffledOrder.filter { it in rest }, rest)
    }

    @Test
    fun withShuffleARefusedMoveIsUndoneAndALaterOneIsKept() {
        play(tracks, 0)
        shuffleShown()
        val refusedBefore = connection.state.value.refusedEdit
        val before = onMain { uiOrder().map { it!! } }
        onMain {
            // Another controller turns shuffle off and on again around the first move: it was made for
            // the order it replaced, so the service refuses it. The second arrives after it is on again.
            watcher.requestShuffle(false)
            assertTrue(connection.moveInQueue(connection.state.value.queue, 5, 1))
            watcher.requestShuffle(true)
            assertTrue(connection.moveEntry(before[4], before[1]))
        }
        waitUntil("refused") { connection.state.value.refusedEdit != refusedBefore }
        waitUntil("the later move is in the new order") {
            val order = playOrder()
            watcher.shuffleModeEnabled && order.indexOf(before[4]) == order.indexOf(before[1]) + 1
        }
        waitUntil("the UI shows the player's order, nothing more and nothing less") {
            connection.state.value.queue.shuffled && uiOrder() == playOrder() && isPlayersOwn()
        }
        assertEquals(6, onMain { uiOrder() }.toSet().size)
    }

    /** True when the UI shows the player's own queue: no move pending in the view. */
    private fun isPlayersOwn(): Boolean = connection.state.value.queue.let { q -> (0 until q.size).all { q.queueIndex(it) == it } } &&
        (!connection.state.value.queue.shuffled || connection.state.value.queue.playOrder.map { connection.state.value.queue.entryIdAt(it) } == playOrder())

    // --- Large queue --------------------------------------------------------------------------------

    @Test
    fun movesInAQueueOfThousandsOfEntries() {
        val e = play(library, 1500)
        for (shuffle in listOf(false, true)) {
            if (shuffle) setShuffle(true)
            val order = onMain { if (shuffle) playOrder().map { it!! } else queueOrder().map { it!! } }
            val current = onMain { currentEntry()!! }
            val last = order.last()
            val sendMs = onMain {
                val start = SystemClock.elapsedRealtime()
                assertTrue(connection.moveEntry(last, null))
                SystemClock.elapsedRealtime() - start
            }
            android.util.Log.i("NezhPerf", "largeQueueMove items=${e.size} shuffle=$shuffle uiMainMs=$sendMs")
            val expected = order.movedAfter(last, null, current)
            waitUntil("moved in a queue of ${e.size}") { (if (shuffle) playOrder() else queueOrder()) == expected }
            waitUntil("the UI shows it") { uiOrder() == expected && isPlayersOwn() }
            assertNotEquals(order, expected)
        }
        assertFalse(onMain { queueOrder() }.any { it == null })
    }

    private companion object {
        const val LARGE_QUEUE = 3000
    }
}
