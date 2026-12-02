package com.hachicorp.nezh.playback

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.NezhApplication
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The playback session with the real service: what one service saved, a new service (as after the
 * process died, or the phone restarted, and Nezh was opened again) restores, always paused.
 * The service is stopped and created again in this process; the session comes back from the
 * database only. Each test starts without a saved session (PlaybackSessionIsolation).
 */
@RunWith(AndroidJUnit4::class)
class PlaybackSessionRestoreTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = (context.applicationContext as NezhApplication).playbackSession
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "r")
    private val names = listOf("A", "B", "C", "D", "X", "Y", "Z", "M")
    private val byName = names.associateWith(::track)
    private fun t(name: String) = byName.getValue(name)

    private lateinit var watcher: MediaController

    private fun track(name: String): Track {
        val docId = "r/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "r"),
        )
    }

    /** The files the provider serves (~20 s MP3 each). */
    private fun serve(files: List<String>) {
        val spec = files.joinToString("\n") { "r/$it.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
    }

    @Before
    fun setUp() {
        serve(names.filter { it != "M" })
        connect()
    }

    @After
    fun tearDown() {
        onMain {
            watcher.stop()
            watcher.clearMediaItems()
            watcher.release()
        }
        PlaybackServiceControl.stop(context)
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun connect() {
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
    }

    /**
     * As if the process died after the last save: the saves asked for are written, the service goes
     * away without any chance to save more, and a new one starts when a controller connects.
     */
    private fun restartService() {
        store.awaitWrites()
        onMain { watcher.release() }
        assertTrue("the service stops", PlaybackServiceControl.stop(context))
        connect()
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

    /** Everything that identifies the session, as the player has it. Main thread. */
    private data class View(
        val entryIds: List<String?>,
        val tracks: List<String>,
        val playOrder: List<String?>,
        val current: String?,
        val shuffle: Boolean,
        val repeat: Int,
    )

    private fun view(): View {
        val timeline = watcher.currentTimeline
        val shuffle = watcher.shuffleModeEnabled
        val window = Timeline.Window()
        val order = ArrayList<String?>()
        var i = timeline.getFirstWindowIndex(shuffle)
        while (i != C.INDEX_UNSET) {
            order += timeline.getWindow(i, window).mediaItem.entryId()
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
        }
        return View(
            entryIds = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() },
            tracks = (0 until watcher.mediaItemCount).map { id -> names.first { t(it).id == watcher.getMediaItemAt(id).mediaId } },
            playOrder = order,
            current = watcher.currentMediaItem?.entryId(),
            shuffle = shuffle,
            repeat = watcher.repeatMode,
        )
    }

    private fun playQueue(queue: List<String>, start: Int) {
        onMain {
            watcher.setMediaItems(queue.map { t(it).toMediaItem() }, start, 0)
            watcher.prepare()
            watcher.play()
        }
        waitUntil("playing") { watcher.isPlaying && watcher.mediaItemCount == queue.size && view().entryIds.all { it != null } }
    }

    private fun ok(result: () -> com.google.common.util.concurrent.ListenableFuture<SessionResult>) =
        assertEquals(SessionResult.RESULT_SUCCESS, onMain(result).get(10, TimeUnit.SECONDS).resultCode)

    private fun saved(): PlaybackSessionStore.Restored? {
        store.awaitWrites()
        val result = AtomicReference<PlaybackSessionStore.Restored?>()
        val done = CountDownLatch(1)
        store.load { result.set(it); done.countDown() }
        check(done.await(10, TimeUnit.SECONDS))
        return result.get()
    }

    /** Restored, paused, and staying paused. */
    private fun assertPaused() {
        assertFalse("restored paused", onMain { watcher.playWhenReady })
        val position = onMain { watcher.currentPosition }
        SystemClock.sleep(1_500)
        onMain {
            assertFalse("no audio started", watcher.isPlaying)
            assertFalse(watcher.playWhenReady)
            assertEquals("the position does not move", position, watcher.currentPosition)
        }
    }

    // --- Restoring a session -------------------------------------------------------------------

    @Test
    fun theWholeSessionComesBackPausedWithItsIdentitiesAndExactShuffleOrder() {
        // The same track three times: three entries, each with its own id.
        playQueue(listOf("A", "B", "A", "C", "D", "A"), start = 2)
        ok { watcher.requestShuffle(true) }
        waitUntil("shuffle on") { watcher.shuffleModeEnabled }
        // A manual move in the shuffle order: the last entry to play goes right after the current one.
        val last = onMain { view().playOrder.last()!! }
        ok { watcher.requestMove(last, afterEntryId = null, expectShuffle = true) }
        // A "play next" block of two.
        ok { watcher.requestInsert(t("X").toMediaItem(), playNext = true) }
        ok { watcher.requestInsert(t("Y").toMediaItem(), playNext = true) }
        waitUntil("X and Y in") { watcher.mediaItemCount == 8 }
        onMain {
            watcher.repeatMode = Player.REPEAT_MODE_ALL
            watcher.seekTo(7_000)
            watcher.pause() // as the user leaves Nezh
        }
        waitUntil("paused at 7 s") { !watcher.isPlaying && watcher.currentPosition in 7_000..7_500 }
        val before = onMain { view() }
        val positionBefore = onMain { watcher.currentPosition }
        assertEquals("X Y play right after the current entry", listOf("X", "Y"), onMain {
            val i = before.playOrder.indexOf(before.current)
            before.playOrder.subList(i + 1, i + 3).map { id -> before.tracks[before.entryIds.indexOf(id)] }
        })

        restartService()
        waitUntil("restored", timeoutMs = 10_000) { watcher.mediaItemCount == 8 }

        val after = onMain { view() }
        assertEquals("entries, ids, tracks, exact order, current, shuffle, repeat", before, after)
        assertTrue("position kept: $positionBefore", onMain { watcher.currentPosition } in positionBefore - 300..positionBefore + 300)
        assertPaused()

        // The block came back too: another "play next" goes after Y, not right after the current entry.
        ok { watcher.requestInsert(t("Z").toMediaItem(), playNext = true) }
        waitUntil("Z in") { watcher.mediaItemCount == 9 }
        onMain {
            val now = view()
            val i = now.playOrder.indexOf(now.current)
            assertEquals(listOf("X", "Y", "Z"), now.playOrder.subList(i + 1, i + 4).map { id -> now.tracks[now.entryIds.indexOf(id)] })
        }
    }

    /** No save on the way out: the position saved while it played is what comes back. */
    @Test
    fun aSessionThatWasPlayingComesBackPausedNearWhereItWas() {
        playQueue(listOf("A", "B"), start = 0)
        waitUntil("11.5 s played", timeoutMs = 20_000) { watcher.currentPosition > 11_500 }
        restartService() // while it plays
        waitUntil("restored", timeoutMs = 10_000) { watcher.mediaItemCount == 2 }
        val position = onMain { watcher.currentPosition }
        assertTrue("the position saved while playing (every 10 s): $position", position in 9_000..12_500)
        assertEquals(0, onMain { watcher.currentMediaItemIndex })
        assertPaused()
    }

    @Test
    fun aFinishedQueueComesBackAtTheStartOfItsLastEntry() {
        playQueue(listOf("A", "B"), start = 1)
        onMain { watcher.seekTo(19_000) }
        waitUntil("ended", timeoutMs = 10_000) { watcher.playbackState == Player.STATE_ENDED }
        restartService()
        waitUntil("restored", timeoutMs = 10_000) { watcher.mediaItemCount == 2 }
        assertEquals(1, onMain { watcher.currentMediaItemIndex })
        assertTrue("from its start", onMain { watcher.currentPosition } < 500)
        assertPaused()
    }

    // --- Empty and missing sessions ------------------------------------------------------------

    @Test
    fun anEmptiedQueueComesBackEmptyNeverAsTheOlderQueue() {
        playQueue(listOf("A", "B", "C"), start = 0)
        onMain { watcher.clearMediaItems() } // the user empties the queue
        waitUntil("empty") { watcher.mediaItemCount == 0 }
        // The controller shows the change at once; the service saves it as soon as it applies it.
        val deadline = SystemClock.elapsedRealtime() + 2_000
        var emptied = saved()
        while (emptied?.plan?.entries?.isNotEmpty() == true && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(20)
            emptied = saved()
        }
        assertNotNull("an empty session is saved, not none", emptied)
        assertEquals(emptyList<SavedEntry>(), emptied!!.plan.entries)

        restartService()
        SystemClock.sleep(2_000)
        assertEquals(0, onMain { watcher.mediaItemCount })
        assertEquals(emptyList<SavedEntry>(), saved()!!.plan.entries)
    }

    @Test
    fun withoutASavedSessionTheServiceStartsEmptyAndSavesNothing() {
        restartService()
        SystemClock.sleep(2_000)
        assertEquals(0, onMain { watcher.mediaItemCount })
        assertNull("still never saved", saved())
    }

    // --- The user's own choice wins ------------------------------------------------------------

    /** A saved session of A B C (ids saved-0…2), then a new service whose read of it waits until [release]. */
    private fun savedSessionReadLate(): java.util.concurrent.CountDownLatch {
        store.save(
            SessionWrite.Full(
                SavedSession(
                    entries = listOf("A", "B", "C").mapIndexed { i, n -> SavedEntry("saved-$i", t(n).id, t(n).documentUri) },
                    currentEntryId = "saved-1", positionMs = 3_000, wasPlaying = true, shuffleEnabled = false, shuffleOrder = null,
                    repeatMode = Player.REPEAT_MODE_OFF, playNextBlock = emptyList(),
                )
            )
        )
        store.awaitWrites()
        onMain { watcher.release() }
        assertTrue(PlaybackServiceControl.stop(context))
        // The new service's read of the saved session waits: the user is faster this time, for sure.
        val release = store.holdForTest()
        connect()
        return release
    }

    @Test
    fun aQueueChosenBeforeTheRestoreWinsOverTheSavedSession() {
        val release = savedSessionReadLate()
        onMain {
            watcher.setMediaItems(listOf(t("D").toMediaItem(), t("Z").toMediaItem()))
            watcher.prepare()
        }
        waitUntil("the user's queue") { view().tracks == listOf("D", "Z") && view().entryIds.all { it != null } }
        release.countDown() // now the saved session is read: too late
        SystemClock.sleep(2_000)
        val now = onMain { view() }
        assertEquals("still the user's queue", listOf("D", "Z"), now.tracks)
        assertTrue("no saved entry came back", now.entryIds.none { it!!.startsWith("saved-") })
        assertEquals("and it is the session saved now", listOf("D", "Z").map { t(it).id }, saved()!!.plan.entries.map { it.trackId })
    }

    /** An empty player is not enough to restore: here the user emptied it, and it stays empty. */
    @Test
    fun aQueueTheUserSetAndEmptiedBeforeTheRestoreStaysEmpty() {
        val release = savedSessionReadLate()
        onMain { watcher.setMediaItems(listOf(t("D").toMediaItem())) }
        waitUntil("the user's queue") { watcher.mediaItemCount == 1 && view().entryIds.all { it != null } }
        onMain { watcher.clearMediaItems() }
        SystemClock.sleep(500) // the service has emptied it too
        release.countDown()
        SystemClock.sleep(2_000)
        assertEquals("not the saved A B C", 0, onMain { watcher.mediaItemCount })
        assertEquals("the empty queue is the session now", emptyList<SavedEntry>(), saved()!!.plan.entries)
    }

    @Test
    fun aQueueChosenRightAwayEndsAsTheUsersQueueWhicheverComesFirst() {
        // No hold: the restore and the user's queue race for real. The user's queue is what remains.
        store.save(
            SessionWrite.Full(
                SavedSession(
                    entries = listOf("A", "B").mapIndexed { i, n -> SavedEntry("saved-$i", t(n).id, t(n).documentUri) },
                    currentEntryId = "saved-0", positionMs = 0, wasPlaying = false, shuffleEnabled = false, shuffleOrder = null,
                    repeatMode = Player.REPEAT_MODE_OFF, playNextBlock = emptyList(),
                )
            )
        )
        store.awaitWrites()
        onMain { watcher.release() }
        assertTrue(PlaybackServiceControl.stop(context))
        connect()
        onMain {
            watcher.setMediaItems(listOf(t("D").toMediaItem(), t("Z").toMediaItem()))
            watcher.prepare()
        }
        waitUntil("the user's queue") { view().tracks == listOf("D", "Z") && view().entryIds.all { it != null } }
        SystemClock.sleep(2_000)
        assertEquals(listOf("D", "Z"), onMain { view().tracks })
        assertEquals(listOf("D", "Z").map { t(it).id }, saved()!!.plan.entries.map { it.trackId })
    }

    // --- Tracks not available ------------------------------------------------------------------

    /**
     * A track that cannot be read right now (its file is not there: a card not mounted yet, a folder
     * without permission) keeps its entry, its place and its id, also in the saved session; once the
     * file is there again it plays, without the user doing anything to the queue.
     */
    @Test
    fun anEntryThatCannotBeReadNowIsKeptAndPlaysWhenItCanAgain() {
        val entries = listOf("A", "M", "B").mapIndexed { i, n -> SavedEntry("kept-$i", t(n).id, t(n).documentUri) }
        store.save(
            SessionWrite.Full(
                SavedSession(entries, currentEntryId = "kept-1", positionMs = 0, wasPlaying = false, shuffleEnabled = false,
                    shuffleOrder = null, repeatMode = Player.REPEAT_MODE_OFF, playNextBlock = emptyList())
            )
        )
        restartService() // M is not served
        waitUntil("restored", timeoutMs = 10_000) { watcher.mediaItemCount == 3 }
        onMain {
            assertEquals(listOf("kept-0", "kept-1", "kept-2"), view().entryIds)
            assertEquals("kept-1", watcher.currentMediaItem?.entryId())
        }
        SystemClock.sleep(1_500) // the failed preparation is reported, nothing is removed
        assertEquals(listOf("kept-0", "kept-1", "kept-2"), onMain { view().entryIds })
        assertEquals("the saved session keeps it too", listOf("kept-0", "kept-1", "kept-2"), saved()!!.plan.entries.map { it.entryId })

        serve(names) // the file is back
        onMain {
            watcher.prepare()
            watcher.play()
        }
        waitUntil("M plays", timeoutMs = 10_000) { watcher.isPlaying && watcher.currentMediaItem?.entryId() == "kept-1" && watcher.currentPosition > 300 }
    }
}
