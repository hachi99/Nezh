package com.hachicorp.nezh.playback

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.playback.PlayerConnection.Companion.showsConfirmedQueue
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * "Aleatorio" (shuffle all) through the real path: PlayerConnection → MediaController →
 * PlaybackService → ExoPlayer with NezhShuffleOrder. The library spans three folders and several
 * albums; the action must queue all of it, turn shuffle on and start playing, whatever was
 * playing (or paused) before.
 */
@RunWith(AndroidJUnit4::class)
class ShuffleAllTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "lib")

    /** Library: folders a, b, c with two albums each, 12 tracks. */
    private val library: List<Track> = listOf("a", "b", "c").flatMap { folder ->
        (1..4).map { n -> track(folder, album = "$folder-${if (n <= 2) 1 else 2}", name = "$folder$n") }
    }

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    private fun track(folder: String, album: String, name: String): Track {
        val docId = "lib/$folder/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name, relativePath = docId, folder = FolderKey(TestTreeProvider.AUTHORITY, "lib/$folder"),
            album = album,
        )
    }

    @Before
    fun setUp() {
        val spec = library.joinToString("\n") { "${it.relativePath}|321481|1|formats/mp3_cbr_tagged.mp3" }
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
        resetShuffle()
        waitUntil("connected") { connection.state.value.connection == ConnectionStatus.CONNECTED }
    }

    @After
    fun tearDown() {
        if (::watcher.isInitialized) resetShuffle()
        onMain {
            if (::watcher.isInitialized) {
                watcher.stop()
                watcher.clearMediaItems()
                watcher.release()
            }
            if (::connection.isInitialized) connection.disconnect()
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    /** Shuffle off, through the queue command channel (the only way); waits for the result. */
    private fun resetShuffle() {
        val result = onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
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

    private fun shuffleAll(tracks: List<Track>) {
        onMain { MainScope().launch { connection.shuffleAll(tracks) } }
    }

    private fun queueIds(): List<String> = onMain { (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).mediaId } }

    /** Plays a small, unrelated queue first, so the action has something to replace. */
    private fun playOther(paused: Boolean) {
        onMain { MainScope().launch { connection.playTracks(library.subList(0, 2), 0) } }
        waitUntil("the other queue plays") { watcher.isPlaying && watcher.mediaItemCount == 2 }
        if (paused) {
            onMain { connection.playPause() }
            waitUntil("paused") { !watcher.isPlaying }
        }
    }

    /** The whole library is queued, shuffle is on, playback started on the first track of the shuffle order. */
    private fun assertShufflingTheWholeLibrary() {
        waitUntil("the whole library plays shuffled") {
            watcher.isPlaying && watcher.mediaItemCount == library.size && watcher.shuffleModeEnabled
        }
        assertEquals("every library track queued once, from every folder", library.map { it.id }.sorted(), queueIds().sorted())
        val timeline = onMain { watcher.currentTimeline }
        assertEquals(
            "the first track played is the first of the shuffle order (no track left behind it)",
            timeline.getFirstWindowIndex(/* shuffleModeEnabled= */ true), onMain { watcher.currentMediaItemIndex },
        )
        waitUntil("the UI state shows shuffle on") { connection.state.value.shuffleEnabled }
    }

    @Test
    fun shuffleIsTurnedOnOnlyOnceTheServiceConfirmedTheNewQueue() {
        playOther(paused = false)
        // Number of the first player update (as another controller receives them) that shows each.
        var updates = 0
        var queueUpdate = 0
        var shuffleUpdate = 0
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                updates++
                if (queueUpdate == 0 && player.mediaItemCount == library.size && player.showsConfirmedQueue()) queueUpdate = updates
                if (shuffleUpdate == 0 && player.shuffleModeEnabled) shuffleUpdate = updates
            }
        }
        onMain { watcher.addListener(listener) }
        shuffleAll(library)
        assertShufflingTheWholeLibrary()
        onMain { watcher.removeListener(listener) }
        assertTrue("the new queue ($queueUpdate) before shuffle ($shuffleUpdate)", queueUpdate in 1 until shuffleUpdate)
    }

    @Test
    fun shuffleAllReplacesWhatIsPlayingWithTheWholeLibraryShuffled() {
        playOther(paused = false)
        shuffleAll(library)
        assertShufflingTheWholeLibrary()
    }

    @Test
    fun shuffleAllStartsPlaybackWhenPaused() {
        playOther(paused = true)
        shuffleAll(library)
        assertShufflingTheWholeLibrary()
    }

    /** Next walks the shuffle order: different tracks, from different folders and albums. */
    @Test
    fun nextAfterShuffleAllPlaysOtherLibraryTracksInShuffleOrder() {
        shuffleAll(library)
        assertShufflingTheWholeLibrary()
        val timeline = onMain { watcher.currentTimeline }
        val played = mutableListOf(onMain { watcher.currentMediaItemIndex })
        repeat(5) {
            val before = played.last()
            onMain { connection.next() }
            waitUntil("next from $before") { watcher.currentMediaItemIndex != before && watcher.isPlaying }
            val now = onMain { watcher.currentMediaItemIndex }
            assertEquals("next follows the shuffle order", timeline.getNextWindowIndex(before, Player.REPEAT_MODE_OFF, true), now)
            played += now
        }
        assertEquals("no track repeats", played.size, played.toSet().size)
        val folders = played.map { library[it].folder }.toSet()
        val albums = played.map { library[it].album }.toSet()
        assertTrue("six shuffled tracks of 3 folders x 2 albums come from more than one folder/album", folders.size > 1 && albums.size > 1)
    }

    @Test
    fun aLibraryOfOneTrackPlaysIt() {
        shuffleAll(library.subList(5, 6))
        waitUntil("the only track plays") { watcher.isPlaying && watcher.mediaItemCount == 1 && watcher.shuffleModeEnabled }
        assertEquals(listOf(library[5].id), queueIds())
    }

    @Test
    fun anEmptyLibraryChangesNothing() {
        playOther(paused = true)
        shuffleAll(emptyList())
        SystemClock.sleep(1_000)
        assertEquals(library.subList(0, 2).map { it.id }, queueIds())
        assertEquals(false, onMain { watcher.isPlaying || watcher.shuffleModeEnabled })
    }
}
