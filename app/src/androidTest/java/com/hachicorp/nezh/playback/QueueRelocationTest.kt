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
import com.hachicorp.nezh.library.QueueFilter
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Nested folders Music and Music/Rock: the queue plays every track through Music. When the user
 * removes Music, the tracks still in the library through Music/Rock move to that file, each entry
 * keeping its id, its place in the queue and in the shuffle order, and its place in the "play
 * next" block; the current one keeps playing where it was. Tracks only in Music leave the queue.
 * Through the real path: PlayerConnection's pruning → PlaybackService → ExoPlayer.
 */
@RunWith(AndroidJUnit4::class)
class QueueRelocationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = (context.applicationContext as NezhApplication).playbackSession
    private val musicTree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "Music")
    private val rockTree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "Music/Rock")
    private val music = FolderKey(TestTreeProvider.AUTHORITY, "Music")
    private val rock = FolderKey(TestTreeProvider.AUTHORITY, "Music/Rock")

    /** [docId] as the library plays it through [tree] / [folder]. */
    private fun track(docId: String, tree: Uri, folder: FolderKey) = Track(
        id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
        documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
        title = docId.substringAfterLast('/'),
        relativePath = docId,
        folder = folder,
    )

    private val rockFiles = listOf("Music/Rock/r1.mp3", "Music/Rock/r2.mp3", "Music/Rock/r3.mp3", "Music/Rock/r4.mp3", "Music/Rock/r5.mp3")
    private val musicOnly = listOf("Music/m1.mp3", "Music/m2.mp3")
    private fun viaMusic(docId: String) = track(docId, musicTree, music)
    private fun viaRock(docId: String) = track(docId, rockTree, rock)

    /** The library after the user removed Music: only Music/Rock, its tracks played through it. */
    private val rockLocations = rockFiles.map(::viaRock).associate { it.id to it.documentUri }
    private val afterRemovingMusic = QueueFilter(libraryFolders = setOf(rock), relocations = rockLocations)

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    @Before
    fun setUp() {
        val spec = (rockFiles + musicOnly).joinToString("\n") { "$it|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
    }

    @After
    fun tearDown() {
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

    private fun ok(result: () -> com.google.common.util.concurrent.ListenableFuture<SessionResult>) =
        assertEquals(SessionResult.RESULT_SUCCESS, onMain(result).get(10, TimeUnit.SECONDS).resultCode)

    // Main thread.
    private fun entryIds(): List<String?> = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() }
    private fun uris(): List<String> = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).requestMetadata.mediaUri.toString() }
    private fun playOrder(): List<String?> {
        val timeline = watcher.currentTimeline
        val shuffle = watcher.shuffleModeEnabled
        val window = Timeline.Window()
        val order = ArrayList<String?>()
        var i = timeline.getFirstWindowIndex(shuffle)
        while (i != C.INDEX_UNSET) {
            order += timeline.getWindow(i, window).mediaItem.entryId()
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
        }
        return order
    }
    private fun docIdOf(entryId: String?): String {
        val index = entryIds().indexOf(entryId)
        return DocumentsContract.getDocumentId(watcher.getMediaItemAt(index).requestMetadata.mediaUri!!)
    }

    private fun saved(): PlaybackSessionStore.Restored? {
        store.awaitWrites()
        val result = AtomicReference<PlaybackSessionStore.Restored?>()
        val done = CountDownLatch(1)
        store.load { result.set(it); done.countDown() }
        check(done.await(10, TimeUnit.SECONDS))
        return result.get()
    }

    @Test
    fun removingMusicMovesItsRockEntriesToMusicRockAndRemovesTheOthers() {
        // r1 twice (two entries), Music-only tracks in between; all played through Music.
        val queue = listOf("Music/Rock/r1.mp3", "Music/m1.mp3", "Music/Rock/r2.mp3", "Music/Rock/r1.mp3", "Music/m2.mp3", "Music/Rock/r3.mp3")
        onMain { CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(queue.map(::viaMusic), 0) } }
        waitUntil("playing") { watcher.isPlaying && watcher.mediaItemCount == 6 && entryIds().all { it != null } }
        ok { watcher.requestShuffle(true) }
        waitUntil("shuffle on") { watcher.shuffleModeEnabled }
        // A manual move in the shuffle order, then a "play next" block of two (r4, r5).
        val last = onMain { playOrder().last()!! }
        ok { watcher.requestMove(last, afterEntryId = null, expectShuffle = true) }
        ok { watcher.requestInsert(viaMusic("Music/Rock/r4.mp3").toMediaItem(), playNext = true) }
        ok { watcher.requestInsert(viaMusic("Music/Rock/r5.mp3").toMediaItem(), playNext = true) }
        waitUntil("8 entries") { watcher.mediaItemCount == 8 && entryIds().all { it != null } }
        // The worst case for the current entry: repeat one (Media3 cannot move on to a "next" entry).
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ONE }
        waitUntil("5 s into the current entry") { watcher.currentPosition > 5_000 }

        val before = onMain { Triple(entryIds(), playOrder(), watcher.currentMediaItem?.entryId()) }
        val musicOnlyIds = onMain { before.first.filter { docIdOf(it) in musicOnly } }
        assertEquals(2, musicOnlyIds.size)
        val positionBefore = onMain { watcher.currentPosition }

        onMain { connection.removeItemsNotAllowed(afterRemovingMusic) }
        waitUntil("relocated and pruned") {
            watcher.mediaItemCount == 6 && uris().all { DocumentsContract.getTreeDocumentId(Uri.parse(it)) == "Music/Rock" }
        }

        onMain {
            assertEquals("same entries, same queue order", before.first - musicOnlyIds.toSet(), entryIds())
            assertEquals("same play order", before.second - musicOnlyIds.toSet(), playOrder())
            assertEquals("the current entry is still current", before.third, watcher.currentMediaItem?.entryId())
            assertTrue("each entry plays the same file through Music/Rock", entryIds().all { docIdOf(it) in rockFiles })
            assertEquals("the duplicate stays two entries", 2, entryIds().count { docIdOf(it) == "Music/Rock/r1.mp3" })
        }
        waitUntil("still playing, from where it was") { watcher.isPlaying && watcher.currentPosition >= positionBefore }

        // The "play next" block is intact: one more lands right after r5, the block's last member.
        onMain { watcher.repeatMode = Player.REPEAT_MODE_OFF }
        ok { watcher.requestInsert(viaRock("Music/Rock/r3.mp3").toMediaItem(), playNext = true) }
        waitUntil("7 entries") { watcher.mediaItemCount == 7 }
        onMain {
            val order = playOrder()
            val current = order.indexOf(watcher.currentMediaItem?.entryId())
            assertEquals(listOf("Music/Rock/r4.mp3", "Music/Rock/r5.mp3", "Music/Rock/r3.mp3"), order.subList(current + 1, current + 4).map(::docIdOf))
        }

        // The saved session has the new files.
        val savedEntries = saved()!!.plan.entries
        assertEquals(onMain { entryIds() }, savedEntries.map { it.entryId })
        assertEquals(onMain { uris() }, savedEntries.map { it.documentUri })
        assertTrue(savedEntries.all { DocumentsContract.getTreeDocumentId(Uri.parse(it.documentUri)) == "Music/Rock" })
    }

    @Test
    fun aPausedCurrentEntryMovesAndStaysPausedWhereItWas() {
        val queue = listOf("Music/Rock/r1.mp3", "Music/Rock/r2.mp3")
        onMain { CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(queue.map(::viaMusic), 1) } }
        waitUntil("playing") { watcher.isPlaying && watcher.mediaItemCount == 2 && entryIds().all { it != null } }
        onMain {
            watcher.seekTo(8_000)
            watcher.pause()
        }
        waitUntil("paused at 8 s") { !watcher.isPlaying && watcher.currentPosition in 8_000..8_500 }
        val before = onMain { Pair(entryIds(), watcher.currentPosition) }

        onMain { connection.removeItemsNotAllowed(afterRemovingMusic) }
        waitUntil("relocated") { uris().all { DocumentsContract.getTreeDocumentId(Uri.parse(it)) == "Music/Rock" } }
        SystemClock.sleep(1_000)
        onMain {
            assertEquals(before.first, entryIds())
            assertEquals(1, watcher.currentMediaItemIndex)
            assertTrue("still paused", !watcher.playWhenReady && !watcher.isPlaying)
            assertTrue("same position: ${watcher.currentPosition}", watcher.currentPosition in before.second - 100..before.second + 100)
        }
    }

    // --- Through the store, before the folder goes (MainActivity → PlaybackSessionStore) ------

    private fun stopService() {
        onMain {
            watcher.release()
            connection.disconnect() // no controller left: the service can stop
        }
        assertTrue(PlaybackServiceControl.stop(context))
    }

    private fun reconnect() {
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
    }

    private fun savedSession(entries: List<Pair<String, String>>) = SavedSession(
        entries = entries.mapIndexed { i, (id, docId) -> SavedEntry(id, viaMusic(docId).id, viaMusic(docId).documentUri) },
        currentEntryId = entries.first().first, positionMs = 2_000, wasPlaying = true, shuffleEnabled = false,
        shuffleOrder = null, repeatMode = Player.REPEAT_MODE_OFF, playNextBlock = emptyList(),
    )
    private val savedQueue = listOf("q1" to "Music/Rock/r1.mp3", "q2" to "Music/m1.mp3", "q3" to "Music/Rock/r1.mp3")
    private val treesAfterMoving = listOf("Music/Rock", "Music", "Music/Rock") // m1 has nowhere to go: pruning's job

    @Test
    fun theLiveQueueMovesThroughTheStoreWithEveryInvariantBeforeTheRemovalGoesOn() {
        val queue = listOf("Music/Rock/r1.mp3", "Music/m1.mp3", "Music/Rock/r2.mp3", "Music/Rock/r1.mp3", "Music/Rock/r3.mp3")
        onMain { CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(queue.map(::viaMusic), 0) } }
        waitUntil("playing") { watcher.isPlaying && watcher.mediaItemCount == 5 && entryIds().all { it != null } }
        ok { watcher.requestShuffle(true) }
        waitUntil("shuffle on") { watcher.shuffleModeEnabled }
        ok { watcher.requestInsert(viaMusic("Music/Rock/r4.mp3").toMediaItem(), playNext = true) }
        waitUntil("6 entries") { watcher.mediaItemCount == 6 && entryIds().all { it != null } }
        waitUntil("3 s in") { watcher.currentPosition > 3_000 }
        val before = onMain { Triple(entryIds(), playOrder(), watcher.currentMediaItem?.entryId()) }
        val positionBefore = onMain { watcher.currentPosition }

        // What the removal waits for before it deletes and releases anything.
        assertTrue(store.relocate(music, rockLocations).await(2_500, 10_000))

        // Already moved, in the service and in Room, when the wait ends (no waiting here).
        val service = onMain { (0 until watcher.mediaItemCount).map { DocumentsContract.getTreeDocumentId(watcher.getMediaItemAt(it).requestMetadata.mediaUri) } }
        val stored = (context.applicationContext as NezhApplication).database.playbackSessionDao().entries()
        assertEquals("m1 stays for now (pruning removes it)", 1, service.count { it == "Music" })
        assertEquals(5, service.count { it == "Music/Rock" })
        assertEquals(stored.map { DocumentsContract.getTreeDocumentId(Uri.parse(it.documentUri)) }, onMain { uris().map { DocumentsContract.getTreeDocumentId(Uri.parse(it)) } })
        onMain {
            assertEquals("ids and queue order", before.first, entryIds())
            assertEquals("exact play order", before.second, playOrder())
            assertEquals("current entry", before.third, watcher.currentMediaItem?.entryId())
        }
        waitUntil("still playing from where it was") { watcher.isPlaying && watcher.currentPosition >= positionBefore }
        // The block is intact: one more "play next" lands after r4.
        ok { watcher.requestInsert(viaRock("Music/Rock/r5.mp3").toMediaItem(), playNext = true) }
        waitUntil("7 entries") { watcher.mediaItemCount == 7 }
        onMain {
            val order = playOrder()
            val current = order.indexOf(watcher.currentMediaItem?.entryId())
            assertEquals(listOf("Music/Rock/r4.mp3", "Music/Rock/r5.mp3"), order.subList(current + 1, current + 3).map(::docIdOf))
        }
    }

    @Test
    fun withNoServiceRunningTheSavedSessionMovesAndIsRestoredMoved() {
        stopService()
        store.save(SessionWrite.Full(savedSession(savedQueue)))
        assertTrue(store.relocate(music, rockLocations).await(2_500, 10_000))
        assertEquals(treesAfterMoving, saved()!!.plan.entries.map { DocumentsContract.getTreeDocumentId(Uri.parse(it.documentUri)) })

        reconnect()
        waitUntil("restored") { watcher.mediaItemCount == 3 }
        onMain {
            assertEquals(listOf("q1", "q2", "q3"), entryIds())
            assertEquals(treesAfterMoving, uris().map { DocumentsContract.getTreeDocumentId(Uri.parse(it)) })
        }
    }

    /** The service starts while the queue moves: it read the session before, and restores it moved anyway. */
    @Test
    fun aServiceRestoringWhileTheQueueMovesEndsWithTheMovedFiles() {
        stopService()
        store.save(SessionWrite.Full(savedSession(savedQueue)))
        store.awaitWrites()
        val hold = store.holdForTest()
        reconnect() // the new service's read of the session waits behind the hold
        val relocation = store.relocate(music, rockLocations) // queued after that read
        hold.countDown()
        assertTrue(relocation.await(2_500, 10_000))
        waitUntil("restored and moved") {
            watcher.mediaItemCount == 3 && uris().map { DocumentsContract.getTreeDocumentId(Uri.parse(it)) } == treesAfterMoving
        }
        onMain { assertEquals(listOf("q1", "q2", "q3"), entryIds()) }
        assertEquals(treesAfterMoving, saved()!!.plan.entries.map { DocumentsContract.getTreeDocumentId(Uri.parse(it.documentUri)) })
    }
}
