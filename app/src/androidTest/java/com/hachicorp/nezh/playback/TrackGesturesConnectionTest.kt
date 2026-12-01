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
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * PlayerConnection's calls for Now Playing's gestures, through the real session and player:
 * track-by-track navigation (no restart of the current track) and seeks bound to one queue entry.
 */
@RunWith(AndroidJUnit4::class)
class TrackGesturesConnectionTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "tg")
    private val tracks = (1..3).map { track("t$it") }

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    private fun track(name: String): Track {
        val docId = "tg/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "tg"),
        )
    }

    @Before
    fun setUp() {
        // 20 s files.
        val spec = tracks.joinToString("\n") { "${it.relativePath}|321481|1|formats/mp3_cbr_tagged.mp3" }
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
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS).resultCode)
        waitUntil("connected") { connection.state.value.connection == ConnectionStatus.CONNECTED }
        onMain { MainScope().launch { connection.playTracks(tracks, 0) } }
        waitUntil("playing") {
            watcher.isPlaying && watcher.mediaItemCount == tracks.size && connection.currentEntryId() != null
        }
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

    @Test
    fun aSeekBoundToTheCurrentEntryHappensAndOneForAnotherEntryDoesNot() {
        val first = onMain { connection.currentEntryId()!! }
        assertTrue(onMain { connection.seekWithinEntry(first, 12_000) })
        waitUntil("at 12 s") { watcher.currentPosition in 12_000..14_000 }
        onMain { watcher.seekToNextMediaItem() }
        waitUntil("next entry") { watcher.currentMediaItemIndex == 1 && connection.currentEntryId() != first }
        val before = onMain { watcher.currentPosition }
        // The old entry's seek is refused and the new track is not moved.
        assertFalse(onMain { connection.seekWithinEntry(first, 15_000) })
        SystemClock.sleep(300)
        val after = onMain { watcher.currentPosition }
        assertTrue("not sought: $before -> $after", after - before in 0..1_500)
        assertTrue(onMain { watcher.playWhenReady })
    }

    @Test
    fun aSeekBoundToAnEntryKeepsAPausedTrackPaused() {
        onMain { watcher.pause() }
        waitUntil("paused") { !watcher.isPlaying }
        val entry = onMain { connection.currentEntryId()!! }
        assertTrue(onMain { connection.seekWithinEntry(entry, 9_000) })
        waitUntil("at 9 s") { abs(watcher.currentPosition - 9_000) < 200 }
        SystemClock.sleep(500)
        assertFalse(onMain { watcher.playWhenReady })
        assertFalse(onMain { watcher.isPlaying })
    }

    @Test
    fun trackNavigationMovesByTracksAndStopsAtTheEnds() {
        // Well into the first track: "previous track" at the first entry does nothing (no restart).
        onMain { watcher.seekTo(8_000) }
        waitUntil("at 8 s") { watcher.currentPosition >= 8_000 }
        onMain { connection.previousTrack() }
        SystemClock.sleep(300)
        assertEquals(0, onMain { watcher.currentMediaItemIndex })
        assertTrue("not restarted", onMain { watcher.currentPosition } >= 8_000)

        onMain { connection.nextTrack() }
        waitUntil("second") { watcher.currentMediaItemIndex == 1 }
        // Well into the second track, "previous track" goes back a track instead of restarting it.
        onMain { watcher.seekTo(8_000) }
        waitUntil("at 8 s") { watcher.currentPosition >= 8_000 }
        onMain { connection.previousTrack() }
        waitUntil("first again") { watcher.currentMediaItemIndex == 0 }

        onMain { connection.nextTrack(); connection.nextTrack(); connection.nextTrack(); connection.nextTrack() }
        waitUntil("last") { watcher.currentMediaItemIndex == 2 }
        SystemClock.sleep(300)
        assertEquals("stops at the last track", 2, onMain { watcher.currentMediaItemIndex })
        assertEquals(3, onMain { watcher.mediaItemCount })
    }
}
