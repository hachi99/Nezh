package com.hachicorp.nezh.playback

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * "Play next", "add to queue" and the edits by entry id (remove, clear upcoming, play an entry)
 * through the real path: PlayerConnection or a MediaController → PlaybackService → ExoPlayer with
 * NezhShuffleOrder, on real MP3s served by the SAF-style provider. Tracks are named A, B, C...
 */
@RunWith(AndroidJUnit4::class)
class QueueInsertTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "i")
    private val library = (1..LARGE_QUEUE).map { track(if (it <= 26) ('A' + it - 1).toString() else "t$it") }
    private val byName = library.take(26).associateBy { it.title }
    private fun t(name: Char) = byName.getValue(name.toString())
    private val abcde = "ABCDE".map(::t)

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    private fun track(name: String): Track {
        val docId = "i/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "i"),
        )
    }

    @Before
    fun setUp() {
        val spec = library.joinToString("\n") { "i/${it.title}.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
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
            watcher.repeatMode = Player.REPEAT_MODE_OFF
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

    /** Plays [list] from [start], once confirmed everywhere; [replacing]: the entries it replaces. */
    private fun play(list: List<Track>, start: Int = 0, replacing: List<String> = emptyList()): List<String> {
        onMain { CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(list, start) } }
        waitUntil("playing") {
            watcher.isPlaying && watcher.currentMediaItemIndex == start && watcher.mediaItemCount == list.size &&
                entries().all { it != null && it !in replacing } && uiNames() == names()
        }
        return onMain { entries().map { it!! } }
    }

    // On the main thread.
    private fun entries(): List<String?> = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() }
    private fun nameOf(mediaId: String) = library.first { it.id == mediaId }.title
    /** Track names in the queue order. */
    private fun names(): String = (0 until watcher.mediaItemCount).joinToString("") { nameOf(watcher.getMediaItemAt(it).mediaId) }
    /** Track names in the order the player plays them. */
    private fun played(): String {
        val timeline = watcher.currentTimeline
        val shuffle = watcher.shuffleModeEnabled
        val out = StringBuilder()
        var i = timeline.getFirstWindowIndex(shuffle)
        while (i != C.INDEX_UNSET) {
            out.append(nameOf(timeline.getWindow(i, Timeline.Window()).mediaItem.mediaId))
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
        }
        return out.toString()
    }
    private fun uiNames(): String = connection.state.value.queue.let { q -> (0 until q.size).joinToString("") { nameOf(q[it].id) } }
    private fun current(): String? = watcher.currentMediaItem?.mediaId?.let(::nameOf)

    private fun ListenableFuture<SessionResult>.code() = get(10, TimeUnit.SECONDS).resultCode
    private fun next(name: Char) = onMain { watcher.requestInsert(t(name).toMediaItem(), playNext = true) }
    private fun add(name: Char) = onMain { watcher.requestInsert(t(name).toMediaItem(), playNext = false) }

    // --- Play next -----------------------------------------------------------------------------------

    @Test
    fun aBurstOfPlayNextKeepsTheOrderItWasMadeIn() {
        play(abcde)
        val results = onMain { "XYZ".map { watcher.requestInsert(t(it).toMediaItem(), playNext = true) } }
        results.forEach { assertEquals(SessionResult.RESULT_SUCCESS, it.code()) }
        waitUntil("queue AXYZBCDE") { names() == "AXYZBCDE" }
        // Through the UI, three choices at once: no wait for the UI between them.
        onMain { "FGH".forEach { assertTrue(connection.playNext(t(it))) } }
        waitUntil("queue AXYZFGHBCDE") { names() == "AXYZFGHBCDE" }
        waitUntil("the UI shows it") { uiNames() == "AXYZFGHBCDE" }
        assertEquals("A", onMain { current() })
    }

    @Test
    fun withShuffleItPlaysNextAndTheQueueOrderKeepsItsEntriesInOrder() {
        play(abcde)
        setShuffle(true)
        val playedBefore = onMain { played() }
        assertEquals(SessionResult.RESULT_SUCCESS, next('X').code())
        assertEquals(SessionResult.RESULT_SUCCESS, next('Y').code())
        waitUntil("X and Y in") { watcher.mediaItemCount == 7 }
        onMain {
            assertEquals("play order: X Y right after A, the rest as before", "AXY" + playedBefore.drop(1), played())
            assertEquals("queue order: after A too, the rest as before", "AXYBCDE", names())
        }
        onMain { watcher.seekToNext() } // another controller, as Bluetooth does
        waitUntil("X plays next") { current() == "X" }
    }

    @Test
    fun theAnchorStaysWhilePlaybackAdvancesAndUntilItPlays() {
        play(abcde)
        next('X').code(); next('Y').code()
        waitUntil("AXYBCDE") { names() == "AXYBCDE" }
        onMain { connection.next() }
        waitUntil("X current") { current() == "X" }
        next('Z').code() // after Y, the anchor, still to come
        waitUntil("AXYZBCDE") { names() == "AXYZBCDE" }
        onMain { connection.next() }
        waitUntil("Y current") { current() == "Y" }
        onMain { connection.next() }
        waitUntil("Z current") { current() == "Z" }
        next('W').code() // the anchor (Z) is current: right after it
        waitUntil("AXYZWBCDE") { names() == "AXYZWBCDE" }
    }

    @Test
    fun aMovedRemovedOrReplacedAnchorNoLongerApplies() {
        val e = play(abcde)
        next('X').code()
        waitUntil("AXBCDE") { names() == "AXBCDE" }
        val x = onMain { entries()[1]!! }
        // Moved: the next one goes right after the current entry, not after X.
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestMove(x, e[3], false) }.code())
        next('Y').code()
        waitUntil("AYBCDXE") { names() == "AYBCDXE" }
        // Removed.
        val y = onMain { entries()[1]!! }
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestRemove(listOf(y)) }.code())
        next('Z').code()
        waitUntil("AZBCDXE") { names() == "AZBCDXE" }
        // Replaced: a new queue, the anchor's entry is gone.
        val old = onMain { entries().map { it!! } }
        play(abcde, replacing = old)
        next('W').code()
        waitUntil("AWBCDE") { names() == "AWBCDE" }
    }

    @Test
    fun aShuffleChangeDropsTheAnchor() {
        play(abcde)
        // Shuffle is changed between two requests, all sent at once.
        val codes = onMain {
            listOf(
                watcher.requestInsert(t('X').toMediaItem(), true),
                watcher.requestShuffle(true),
                watcher.requestShuffle(false),
                watcher.requestInsert(t('Y').toMediaItem(), true),
            )
        }.map { it.code() }
        assertEquals(List(4) { SessionResult.RESULT_SUCCESS }, codes)
        waitUntil("Y right after A, not after X") { names() == "AYXBCDE" && !watcher.shuffleModeEnabled }
    }

    @Test
    fun explicitDuplicatesAreSeparateEntries() {
        play(abcde)
        next('B').code(); next('B').code(); add('B').code()
        waitUntil("ABBBCDEB") { names() == "ABBBCDEB" }
        assertEquals("every entry has its own id", 8, onMain { entries().toSet().size })
    }

    @Test
    fun withAnEmptyOrFinishedQueueTheSongStartsPlaying() {
        assertEquals(SessionResult.RESULT_SUCCESS, next('X').code())
        waitUntil("X plays") { watcher.isPlaying && current() == "X" && names() == "X" }
        onMain { watcher.seekTo(watcher.duration - 300) }
        waitUntil("ended") { watcher.playbackState == Player.STATE_ENDED }
        assertEquals(SessionResult.RESULT_SUCCESS, next('Y').code())
        waitUntil("Y plays") { watcher.isPlaying && current() == "Y" && names() == "XY" }
    }

    // --- The "play next" block ------------------------------------------------------------------------

    /** Entry id of the first entry named [name] in the queue. Not on the main thread. */
    private fun idOf(name: Char): String = onMain { entries()[names().indexOf(name)]!! }
    private fun assertOk(result: ListenableFuture<SessionResult>) = assertEquals(SessionResult.RESULT_SUCCESS, result.code())

    @Test
    fun movingAnotherSongToTheFirstPlaceKeepsTheBlock() {
        play("ABCD".map(::t))
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("AXYBCD") { names() == "AXYBCD" }
        val d = idOf('D')
        assertOk(onMain { watcher.requestMove(d, null, false) })
        waitUntil("ADXYBC") { names() == "ADXYBC" }
        assertOk(next('Z'))
        waitUntil("ADXYZBC: after the block") { names() == "ADXYZBC" && uiNames() == names() }
    }

    @Test
    fun aMovedMemberLeavesTheBlockEvenIfItLandsNextToTheOthers() {
        play(abcde)
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("AXYBCDE") { names() == "AXYBCDE" }
        val x = idOf('X')
        val y = idOf('Y')
        assertOk(onMain { watcher.requestMove(x, y, false) })
        waitUntil("AYXBCDE") { names() == "AYXBCDE" }
        assertOk(next('Z'))
        waitUntil("AYZXBCDE: after Y, the only member left") { names() == "AYZXBCDE" }
    }

    @Test
    fun withShuffleTheBlockFollowsThePlayOrderAndAMovedMemberLeavesIt() {
        play(abcde)
        setShuffle(true)
        val rest = onMain { played() }.drop(1)
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("AXY then the rest") { played() == "AXY$rest" }
        val x = idOf('X')
        val last = idOf(rest.last())
        assertOk(onMain { watcher.requestMove(x, last, true) })
        waitUntil("X last") { played() == "AY${rest}X" }
        assertOk(next('Z'))
        waitUntil("Z after Y") { played() == "AYZ${rest}X" && names() == "AXYZBCDE" }
    }

    @Test
    fun removedMembersLeaveTheBlock() {
        play(abcde)
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("AXYBCDE") { names() == "AXYBCDE" }
        val x = idOf('X')
        assertOk(onMain { watcher.requestRemove(listOf(x)) })
        assertOk(next('Z'))
        waitUntil("AYZBCDE") { names() == "AYZBCDE" }
        val yz = listOf(idOf('Y'), idOf('Z'))
        assertOk(onMain { watcher.requestRemove(yz) })
        assertOk(next('W'))
        waitUntil("AWBCDE: right after the current song") { names() == "AWBCDE" }
    }

    @Test
    fun membersPlaybackJumpedPastDoNotComeBackWhenGoingBack() {
        play(abcde)
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("AXYBCDE") { names() == "AXYBCDE" }
        val c = idOf('C')
        val a = idOf('A')
        assertOk(onMain { watcher.requestPlayEntry(c) })
        waitUntil("C current") { current() == "C" }
        assertOk(onMain { watcher.requestPlayEntry(a) })
        waitUntil("A current") { current() == "A" }
        assertOk(next('Z'))
        waitUntil("AZXYBCDE: X and Y are no longer chosen to play next") { names() == "AZXYBCDE" }
    }

    @Test
    fun repeatOneKeepsTheBlock() {
        play(abcde)
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("AXYBCDE") { names() == "AXYBCDE" }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ONE }
        waitUntil("repeat one") { connection.state.value.repeatMode == Player.REPEAT_MODE_ONE }
        val repeated = CountDownLatch(1)
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) repeated.countDown()
            }
        }
        onMain {
            watcher.addListener(listener)
            watcher.seekTo(watcher.duration - 300)
        }
        assertTrue("A repeats", repeated.await(10, TimeUnit.SECONDS))
        onMain { watcher.removeListener(listener) }
        assertEquals("A", onMain { current() })
        assertOk(next('Z'))
        waitUntil("AXYZBCDE") { names() == "AXYZBCDE" }
    }

    @Test
    fun repeatAllStartingOverDoesNotBringPlayedMembersBack() {
        play("AB".map(::t))
        assertOk(next('X'))
        waitUntil("AXB") { names() == "AXB" }
        onMain { connection.next() }
        waitUntil("X current") { current() == "X" }
        onMain { connection.next() }
        waitUntil("B current") { current() == "B" && watcher.isPlaying }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        waitUntil("repeat all") { connection.state.value.repeatMode == Player.REPEAT_MODE_ALL }
        onMain { watcher.seekTo(watcher.duration - 300) }
        waitUntil("around to A") { current() == "A" }
        assertOk(next('Z'))
        waitUntil("AZXB: X played, it is not chosen to play next any more") { names() == "AZXB" }
    }

    @Test
    fun clearingTheUpcomingSongsEmptiesTheBlock() {
        play(abcde)
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("AXYBCDE") { names() == "AXYBCDE" }
        val a = idOf('A')
        assertOk(onMain { watcher.requestClearUpcoming(expectCurrent = a) })
        waitUntil("A") { names() == "A" }
        assertOk(add('B')); assertOk(add('C'))
        assertOk(next('Z'))
        waitUntil("AZBC") { names() == "AZBC" }
    }

    @Test
    fun aBurstOfPlayNextMovesAdditionsAndRemovalsFollowsEveryRule() {
        val e = play(abcde)
        val codes = onMain {
            listOf(
                watcher.requestInsert(t('X').toMediaItem(), true), // AXBCDE, block [X]
                watcher.requestInsert(t('Q').toMediaItem(), false), // AXBCDEQ
                watcher.requestMove(e[3], null, false), // D first: ADXBCEQ
                watcher.requestInsert(t('Y').toMediaItem(), true), // after X: ADXYBCEQ
                watcher.requestRemove(listOf(e[1])), // B: ADXYCEQ
            )
        }.map { it.code() }
        assertEquals(List(5) { SessionResult.RESULT_SUCCESS }, codes)
        waitUntil("ADXYCEQ") { names() == "ADXYCEQ" && uiNames() == names() }
        assertEquals("A", onMain { current() })
    }

    // --- Emptying the queue with shuffle on and songs chosen to play next ----------------------------

    /** A shuffled queue A..E with X and Y chosen to play next; returns every entry id. */
    private fun shuffledWithBlock(): List<String> {
        play(abcde)
        setShuffle(true)
        assertOk(next('X')); assertOk(next('Y'))
        waitUntil("X and Y next") { played().startsWith("AXY") && watcher.mediaItemCount == 7 }
        return onMain { entries().map { it!! } }
    }

    /**
     * After the queue was emptied: the service is alive, the block is gone (a song added plays, and
     * "play next" goes right after the current song) and "add to queue" still appends.
     */
    private fun assertAFreshQueueWorks() {
        assertOk(add('Q'))
        waitUntil("Q plays") { watcher.isPlaying && current() == "Q" && names() == "Q" }
        assertOk(add('R'))
        waitUntil("R last") { names() == "QR" }
        assertOk(next('Z'))
        waitUntil("Z right after the current song, before the added one") { played() == "QZR" }
        assertOk(add('S'))
        waitUntil("S last, not after Z") { played() == "QZRS" && uiNames() == names() }
    }

    @Test
    fun withShuffleAndABlockRemovingEveryEntryEmptiesTheQueueWithoutACrash() {
        val all = shuffledWithBlock()
        // As library pruning does when the folder of the whole queue is gone.
        assertOk(onMain { watcher.requestRemove(all, keepCurrent = false) })
        waitUntil("empty") { watcher.mediaItemCount == 0 && connection.state.value.queue.isEmpty() }
        assertTrue("shuffle stays on", onMain { watcher.shuffleModeEnabled })
        assertAFreshQueueWorks()
    }

    @Test
    fun withShuffleAndABlockClearingTheQueueDoesNotCrash() {
        shuffledWithBlock()
        onMain { watcher.clearMediaItems() }
        waitUntil("empty") { watcher.mediaItemCount == 0 && connection.state.value.queue.isEmpty() }
        assertAFreshQueueWorks()
    }

    @Test
    fun withShuffleAndABlockRemovingTheCurrentSongKeepsTheRulesForWhatIsLeft() {
        val all = shuffledWithBlock()
        val a = all[0]
        assertOk(onMain { watcher.requestRemove(listOf(a), keepCurrent = false) })
        waitUntil("A removed") { watcher.mediaItemCount == 6 && current() != null && current() != "A" }
        // Whatever plays now, "play next" follows the members still to come, else the current song.
        val before = onMain { played() }
        val now = onMain { current()!! }
        val currentAt = before.indexOf(now)
        val lastMember = "XY".map { before.indexOf(it) }.filter { it > currentAt }.maxOrNull() ?: currentAt
        val expected = before.substring(0, lastMember + 1) + "Z" + before.substring(lastMember + 1)
        assertOk(next('Z'))
        waitUntil("Z in its place: $expected") { played() == expected }
        assertOk(add('Q'))
        waitUntil("Q last") { played() == "${expected}Q" }
    }

    // --- Add to queue --------------------------------------------------------------------------------

    @Test
    fun addToQueueAppendsInOrderAndLeavesTheAnchorAlone() {
        play(abcde)
        onMain { "XY".forEach { assertTrue(connection.addToQueue(t(it))) } }
        waitUntil("ABCDEXY") { names() == "ABCDEXY" }
        // Mixed: play next, add, play next → the two "next" together, the added one last.
        val codes = onMain { listOf(watcher.requestInsert(t('P').toMediaItem(), true), watcher.requestInsert(t('Q').toMediaItem(), false), watcher.requestInsert(t('R').toMediaItem(), true)) }
        codes.forEach { assertEquals(SessionResult.RESULT_SUCCESS, it.code()) }
        waitUntil("APRBCDEXYQ") { names() == "APRBCDEXYQ" }
    }

    @Test
    fun withShuffleAddedSongsPlayLastInTheOrderTheyWereAdded() {
        play(abcde)
        setShuffle(true)
        val playedBefore = onMain { played() }
        // Three at once, a duplicate among them.
        val codes = onMain { "XYB".map { watcher.requestInsert(t(it).toMediaItem(), playNext = false) } }
        codes.forEach { assertEquals(SessionResult.RESULT_SUCCESS, it.code()) }
        waitUntil("added") { watcher.mediaItemCount == 8 }
        onMain {
            assertEquals("the queue order: the others as before, the added ones at the end", "ABCDEXYB", names())
            assertEquals("the play order: the others as before, the added ones last, in order", playedBefore + "XYB", played())
            assertEquals("every entry has its own id", 8, entries().toSet().size)
        }
        // "Play next" still goes right after the current entry, not at the end.
        next('Z').code()
        waitUntil("Z next") { played() == "AZ" + playedBefore.drop(1) + "XYB" }
    }

    @Test
    fun nextIsAvailableOnlyWhenThePlayerHasSomewhereToGo() {
        fun canSkip() = connection.state.value.canSkipToNext
        waitUntil("empty queue: no next") { watcher.mediaItemCount == 0 && !canSkip() }
        play("ABC".map(::t), start = 2)
        waitUntil("last entry, repeat off: no next") { !canSkip() }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        waitUntil("repeat all wraps around: next") { canSkip() }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ONE }
        waitUntil("repeat one does not count as a next entry") { !canSkip() }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_OFF }
        add('D').code()
        // The command availability and the queue may reach the UI in separate updates: wait for both.
        waitUntil("an entry added after it: next") { canSkip() && connection.state.value.queue.size == 4 }
        onMain { assertTrue(connection.removeFromQueue(connection.state.value.queue, 3)) }
        waitUntil("that entry removed: no next") { watcher.mediaItemCount == 3 && !canSkip() }
        onMain { connection.playAt(0) }
        waitUntil("the first entry: next") { current() == "A" && canSkip() }
        // With shuffle the order starts at the current entry: the others still follow.
        setShuffle(true)
        waitUntil("shuffle: next") { canSkip() }
        onMain { connection.next() }
        waitUntil("second in the shuffle order") { played().indexOf(current()!!) == 1 }
        onMain { connection.next() }
        waitUntil("last in the shuffle order: no next") { played().indexOf(current()!!) == 2 && !canSkip() }
        onMain { connection.clearUpcoming(connection.state.value.queue) }
        assertFalse(canSkip())
    }

    // --- Edits by entry id ---------------------------------------------------------------------------

    @Test
    fun removeByIdRemovesThatEntryAndRefusesTheCurrentOrAMissingOne() {
        play(listOf(t('A'), t('B'), t('C'), t('B'), t('D')))
        val e = onMain { entries().map { it!! } }
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestRemove(listOf(e[3])) }.code()) // the second B
        waitUntil("ABCD") { names() == "ABCD" }
        assertEquals("the first B stays", e[1], onMain { entries()[1] })
        assertEquals(SessionError.ERROR_INVALID_STATE, onMain { watcher.requestRemove(listOf(e[0])) }.code()) // current
        assertEquals(SessionError.ERROR_INVALID_STATE, onMain { watcher.requestRemove(listOf(e[3])) }.code()) // gone
        assertEquals("ABCD", onMain { names() })
    }

    @Test
    fun clearUpcomingKeepsTheCurrentEntryAndTheHistoryWithAndWithoutShuffle() {
        play(abcde, start = 1) // A history, B current
        val currentEntry = onMain { entries()[1]!! }
        assertEquals(SessionError.ERROR_INVALID_STATE, onMain { watcher.requestClearUpcoming(expectCurrent = "another") }.code())
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestClearUpcoming(currentEntry) }.code())
        waitUntil("AB") { names() == "AB" }
        assertEquals("B", onMain { current() })
        // With shuffle: everything after the current entry in the shuffle order.
        play(abcde, replacing = onMain { entries().map { it!! } })
        setShuffle(true)
        onMain { connection.next(); connection.next() }
        waitUntil("two played") { played().indexOf(current()!!) == 2 }
        val keep = onMain { played().take(3) }
        assertTrue(onMain { connection.clearUpcoming(connection.state.value.queue) })
        waitUntil("only the history and the current entry left") { played() == keep }
        // The anchor was dropped: play next goes right after the current entry.
        next('X').code()
        waitUntil("X after the current entry") { played() == keep + "X" }
    }

    @Test
    fun playEntryPlaysThatEntryEvenWithDuplicates() {
        play(listOf(t('A'), t('B'), t('C'), t('B')))
        val e = onMain { entries().map { it!! } }
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestPlayEntry(e[3]) }.code())
        waitUntil("the second B plays") { watcher.currentMediaItemIndex == 3 && watcher.isPlaying }
        assertEquals(SessionError.ERROR_INVALID_STATE, onMain { watcher.requestPlayEntry("no-such-entry") }.code())
        // Through the UI: a tap on row 1 plays that entry.
        onMain { connection.playAt(1) }
        waitUntil("the first B plays") { watcher.currentMediaItemIndex == 1 }
    }

    @Test
    fun editsForAReplacedQueueAreRefusedAndTheNewQueueIsLeftAlone() {
        val old = play(abcde)
        val new = play(abcde, replacing = old)
        assertEquals(SessionError.ERROR_INVALID_STATE, onMain { watcher.requestRemove(listOf(old[3])) }.code())
        assertEquals(SessionError.ERROR_INVALID_STATE, onMain { watcher.requestPlayEntry(old[3]) }.code())
        assertEquals(SessionError.ERROR_INVALID_STATE, onMain { watcher.requestClearUpcoming(old[0]) }.code())
        assertEquals(new, onMain { entries() })
        assertEquals("A", onMain { current() })
    }

    @Test
    fun aRefusedRemovalIsReportedOnceAndLeavesNoGhost() {
        play(abcde)
        val refusedBefore = connection.state.value.refusedEdit
        onMain {
            // Another controller removes C just before the UI does (both custom commands, in order).
            watcher.requestRemove(listOf(entries()[2]!!))
            assertTrue(connection.removeFromQueue(connection.state.value.queue, 2))
        }
        waitUntil("refused") { connection.state.value.refusedEdit != refusedBefore }
        waitUntil("the UI shows the player's queue") { names() == "ABDE" && uiNames() == "ABDE" }
    }

    @Test
    fun repeatAndNavigationStayAsTheyWere() {
        play(abcde)
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        waitUntil("repeat all") { connection.state.value.repeatMode == Player.REPEAT_MODE_ALL }
        next('X').code(); add('Y').code()
        onMain { watcher.removeMediaItem(2) } // B, through the standard command
        waitUntil("AXCDEY") { names() == "AXCDEY" }
        assertEquals(Player.REPEAT_MODE_ALL, onMain { watcher.repeatMode })
        onMain { watcher.seekToDefaultPosition(5) }
        waitUntil("Y current") { current() == "Y" }
        onMain { watcher.seekToNext() }
        waitUntil("repeat all wraps to A") { current() == "A" }
    }

    // --- Large queue --------------------------------------------------------------------------------

    @Test
    fun insertsInAQueueOfThousandsOfEntries() {
        play(library, 1500)
        for (shuffle in listOf(false, true)) {
            if (shuffle) setShuffle(true)
            for (playNext in listOf(true, false)) {
                val before = onMain { watcher.mediaItemCount }
                // How many queue updates another controller receives for one insertion.
                var updates = 0
                val counter = object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) updates++
                    }
                }
                onMain { watcher.addListener(counter) }
                val start = SystemClock.elapsedRealtime()
                onMain { assertTrue(if (playNext) connection.playNext(t('Z')) else connection.addToQueue(t('Z'))) }
                waitUntil("inserted") { connection.state.value.queue.size == before + 1 }
                val untilUi = SystemClock.elapsedRealtime() - start
                waitUntil("the other controller has it") { watcher.mediaItemCount == before + 1 }
                SystemClock.sleep(500) // a later, separate update would arrive within this
                onMain { watcher.removeListener(counter) }
                Log.i("NezhPerf", "largeQueueInsert items=${before + 1} shuffle=$shuffle playNext=$playNext untilUiMs=$untilUi timelineUpdates=$updates")
            }
        }
        assertNotEquals(0, onMain { watcher.mediaItemCount })
        assertFalse(onMain { entries() }.any { it == null })
    }

    private companion object {
        const val LARGE_QUEUE = 3000
    }
}
