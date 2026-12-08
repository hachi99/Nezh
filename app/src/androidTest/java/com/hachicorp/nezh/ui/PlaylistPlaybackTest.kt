package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.NezhApplication
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.db.PlaylistEntryEntity
import com.hachicorp.nezh.library.playlist.PlayableQueue
import com.hachicorp.nezh.library.playlist.PlaylistResult
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.imports.LibraryFileIndex
import com.hachicorp.nezh.library.playlist.imports.ParseResult
import com.hachicorp.nezh.library.playlist.imports.importPreviewOf
import com.hachicorp.nezh.library.playlist.imports.parsePlaylistFile
import com.hachicorp.nezh.library.playlist.testCoverFiles
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackService
import com.hachicorp.nezh.playback.PlaybackServiceControl
import com.hachicorp.nezh.playback.PlayerConnection
import com.hachicorp.nezh.playback.entryId
import com.hachicorp.nezh.playback.playPlaylist
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A playlist played through the real path (PlayerConnection → PlaybackService), as MainActivity plays
 * it: its available songs in their saved order from the entry chosen, duplicates as separate queue
 * entries, unavailable ones skipped; shuffle, repeat, Play Next and the saved session keep their own
 * rules, and editing the playlist never changes the queue.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistPlaybackTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "pl")
    private val folder = FolderKey(TestTreeProvider.AUTHORITY, "pl")
    private val titles = listOf("Alpha", "Bravo", "Charlie")

    private fun track(title: String): Track {
        val docId = "pl/$title.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = title, relativePath = docId, folder = folder, fileTitle = title,
        )
    }

    private val library = titles.map(::track).associateBy { it.id }
    private val a = track("Alpha")
    private val b = track("Bravo")
    private val c = track("Charlie")
    /** Not in the library: unavailable. */
    private val gone = track("Gone")

    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    @Before
    fun setUp() {
        val spec = titles.joinToString("\n") { "pl/$it.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        db = NezhDatabase.open(context, name = null)
        store = PlaylistStore(db, testCoverFiles())
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        waitUntil(10_000) { connection.state.value.connection == ConnectionStatus.CONNECTED }
    }

    @After
    fun tearDown() {
        onMain {
            if (connection.state.value.shuffleEnabled) connection.toggleShuffle()
            watcher.repeatMode = Player.REPEAT_MODE_OFF
            watcher.stop()
            watcher.clearMediaItems()
            watcher.release()
            connection.disconnect()
        }
        db.close()
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "condition not met in $timeoutMs ms" }
            Thread.sleep(20)
        }
    }

    private fun playlist(vararg tracks: Track): List<PlaylistEntryEntity> = runBlocking {
        val id = (store.createWithTracks("Mix", tracks.toList()) as PlaylistResult.Created).id
        store.entries(id)
    }

    /** Plays as MainActivity does (on the main thread) and waits for the queue of [count] to play. */
    private fun play(entries: List<PlaylistEntryEntity>, start: PlaylistEntryEntity? = null, shuffle: Boolean = false, count: Int): PlayableQueue {
        var queue: PlayableQueue? = null
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                queue = connection.playPlaylist(entries, library, start?.entryId, shuffle)
                done.countDown()
            }
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        if (count > 0) waitUntil(15_000) { onMain { watcher.isPlaying && watcher.mediaItemCount == count } }
        return queue!!
    }

    private fun titleOf(mediaId: String) = library.getValue(mediaId).title
    private fun queueTitles(): List<String> = onMain { (0 until watcher.mediaItemCount).map { titleOf(watcher.getMediaItemAt(it).mediaId) } }
    private fun queueEntryIds(): List<String?> = onMain { (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() } }
    private fun currentTitle(): String? = onMain { watcher.currentMediaItem?.mediaId?.let(::titleOf) }

    @Test
    fun itPlaysTheAvailableSongsInTheSavedOrderFromTheEntryChosen() {
        val entries = playlist(gone, a, gone, b, a, c)
        val queue = play(entries, start = entries[3], count = 4)
        assertEquals(listOf("Alpha", "Bravo", "Alpha", "Charlie"), queueTitles())
        assertEquals("Bravo", currentTitle())
        assertEquals(1, onMain { watcher.currentMediaItemIndex })
        assertEquals("unavailable ones are counted", 2, queue.skipped)
    }

    @Test
    fun duplicatesAreSeparateQueueEntries() {
        val entries = playlist(a, a)
        play(entries, start = entries[1], count = 2)
        val ids = queueEntryIds()
        assertEquals(2, ids.filterNotNull().toSet().size)
        assertEquals("the second appearance plays", 1, onMain { watcher.currentMediaItemIndex })
    }

    @Test
    fun shuffleAllPlaysEveryAvailableSongAndKeepsTheSavedOrder() {
        val entries = playlist(a, gone, b, c, a)
        play(entries, shuffle = true, count = 4)
        assertEquals(listOf("Alpha", "Alpha", "Bravo", "Charlie"), queueTitles().sorted())
        assertTrue(onMain { watcher.shuffleModeEnabled })
        assertEquals("the saved order is untouched", entries, runBlocking { store.entries(entries[0].playlistId) })
    }

    @Test
    fun withShuffleAlreadyOnTheChosenSongPlaysFirst() {
        onMain { connection.toggleShuffle() }
        waitUntil(5_000) { onMain { watcher.shuffleModeEnabled } }
        val entries = playlist(a, b, c)
        play(entries, start = entries[2], count = 3)
        assertEquals("Charlie", currentTitle())
        onMain {
            assertTrue("shuffle stays on", watcher.shuffleModeEnabled)
            assertEquals("first in the play order", C.INDEX_UNSET, watcher.previousMediaItemIndex)
        }
    }

    @Test
    fun repeatAllWrapsToTheFirstSongAndPlayNextGoesRightAfterTheCurrent() {
        val entries = playlist(a, b, c)
        play(entries, start = entries[2], count = 3)
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        waitUntil(5_000) { onMain { watcher.repeatMode == Player.REPEAT_MODE_ALL } }
        assertEquals("wraps to the first", 0, onMain { watcher.nextMediaItemIndex })
        assertTrue(onMain { connection.playNext(a) })
        waitUntil(5_000) { queueTitles().size == 4 }
        assertEquals("Charlie", currentTitle())
        assertEquals("Alpha", onMain { titleOf(watcher.getMediaItemAt(watcher.nextMediaItemIndex).mediaId) })
    }

    @Test
    fun nothingAvailablePlaysNothingAndLeavesTheQueue() {
        val other = playlist(a, b)
        play(other, count = 2)
        val before = queueEntryIds()
        val queue = play(playlist(gone, gone), count = 0)
        assertEquals(0, queue.tracks.size)
        assertEquals(2, queue.skipped)
        assertEquals("the queue is untouched", before, queueEntryIds())
    }

    @Test
    fun editingThePlaylistDoesNotChangeTheQueue() {
        val entries = playlist(a, b, c)
        play(entries, count = 3)
        val before = queueEntryIds()
        runBlocking {
            store.removeEntries(entries[0].playlistId, listOf(entries[1].entryId))
            store.moveEntry(entries[2].entryId, afterEntryId = null)
            store.addTracks(entries[0].playlistId, listOf(a))
            store.delete(entries[0].playlistId)
        }
        assertEquals(before, queueEntryIds())
        assertEquals(listOf("Alpha", "Bravo", "Charlie"), queueTitles())
    }

    /**
     * An imported playlist (the real path: file → parser → resolver → createImported) holds only the
     * songs found, in the file's order with its repeats, and plays like any other: nothing is skipped.
     */
    @Test
    fun anImportedPlaylistHoldsAndPlaysOnlyTheSongsFound() {
        val m3u = "#EXTM3U\nC:\\Music\\Alpha.mp3\n/sdcard/Gone.mp3\nAlpha.mp3\nhttp://radio/stream\nBravo.mp3\n".toByteArray()
        val parsed = (parsePlaylistFile("Mix.m3u", m3u) as ParseResult.Parsed).playlist
        val index = LibraryFileIndex.of(listOf(folder to "pl"), library.values.toList())
        val preview = importPreviewOf("Mix.m3u", parsed, index)
        assertEquals(listOf(5, 3, 2), listOf(preview.total, preview.available, preview.unavailable.size))
        val id = (runBlocking { store.createImported(preview.proposedName, preview.entries) } as PlaylistResult.Created).id
        val entries = runBlocking { store.entries(id) }
        assertEquals(listOf("Alpha.mp3", "Alpha.mp3", "Bravo.mp3"), entries.map { it.sourceFileName })
        assertEquals(listOf(a.id, a.id, b.id), entries.map { it.trackId })

        val queue = play(entries, start = entries[1], count = 3)
        assertEquals(listOf("Alpha", "Alpha", "Bravo"), queueTitles())
        assertEquals("the second Alpha plays", 1, onMain { watcher.currentMediaItemIndex })
        assertEquals("nothing to skip", 0, queue.skipped)

        // Edited like any playlist.
        runBlocking { store.moveEntry(entries[2].entryId, afterEntryId = null) }
        assertEquals(listOf(entries[2], entries[0], entries[1]).map { it.entryId }, runBlocking { store.entries(id) }.map { it.entryId })
    }

    /** As if the process died after playing a playlist: the session comes back paused, same entries. */
    @Test
    fun aPlaylistQueueIsRestoredAfterTheProcessDies() {
        val entries = playlist(a, b, a)
        play(entries, start = entries[1], count = 3)
        val before = queueEntryIds()
        val current = onMain { watcher.currentMediaItem?.entryId() }
        val session = (context.applicationContext as NezhApplication).playbackSession
        waitUntil(10_000) {
            session.awaitWrites()
            val latch = CountDownLatch(1)
            var saved: List<String>? = null
            session.load { saved = it?.plan?.entries?.map { e -> e.entryId }; latch.countDown() }
            latch.await(5, TimeUnit.SECONDS)
            saved == before
        }
        onMain {
            watcher.release()
            connection.disconnect()
        }
        assertTrue("the service stops", PlaybackServiceControl.stop(context))
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        waitUntil(15_000) { onMain { watcher.mediaItemCount == 3 } }
        onMain {
            assertEquals("same entries", before, (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() })
            assertEquals("same current entry", current, watcher.currentMediaItem?.entryId())
            assertTrue("restored paused", !watcher.playWhenReady)
        }
        assertNotEquals(null, current)
    }
}
