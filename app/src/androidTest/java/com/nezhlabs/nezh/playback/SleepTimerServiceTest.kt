package com.nezhlabs.nezh.playback

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.TestTreeProvider
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.TrackIdentity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The sleep timer through the real path: [PlayerConnection] → MediaController → the real
 * [PlaybackService], playing real MP3 files (about 20 s each). A second controller watches the
 * player. Durations are seconds here; the UI offers minutes through the same command.
 */
@RunWith(AndroidJUnit4::class)
class SleepTimerServiceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "s")
    private val tracks = (1..3).map { track("t$it") }

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController
    private val extraConnections = ArrayList<PlayerConnection>()

    private fun track(name: String): Track {
        val docId = "s/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "s"),
        )
    }

    @Before
    fun setUp() {
        val spec = (1..3).joinToString("\n") { "s/t$it.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        connection = connected()
        val future = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        watcher = future.get(10, TimeUnit.SECONDS)
        onMain {
            watcher.stop()
            watcher.clearMediaItems()
        }
    }

    @After
    fun tearDown() {
        onMain {
            connection.setSleepTimer(null)
            watcher.stop()
            watcher.clearMediaItems()
            watcher.release()
            connection.disconnect()
            extraConnections.forEach { it.disconnect() }
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun connected(): PlayerConnection {
        val c = onMain { PlayerConnection(context).also { it.connect() } }
        waitUntil("connected") { c.state.value.connection == ConnectionStatus.CONNECTED }
        return c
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
            SystemClock.sleep(50)
        }
    }

    private fun playAndSettle(start: Int = 0) {
        onMain { runBlocking { connection.playTracks(tracks, start) } }
        waitUntil("playing") { watcher.isPlaying && watcher.currentPosition > 500 }
    }

    private fun timer(): SleepTimer? = onMain { connection.state.value.sleepTimer }

    private fun queueIds(): List<String> = onMain { (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).mediaId } }

    private fun entryIds(): List<String?> = onMain { (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() } }

    private fun set(choice: SleepTimerChoice?) {
        onMain { connection.setSleepTimer(choice) }
    }

    @Test
    fun aTimerIsShownWithItsDeadlineAndCanBeSwitchedOff() {
        playAndSettle()
        val before = SystemClock.elapsedRealtime()
        set(SleepTimerChoice.After(60_000))
        waitUntil("timer shown") { connection.state.value.sleepTimer != null }
        val deadline = (timer() as SleepTimer.At).deadline
        assertTrue("deadline about a minute from now: ${deadline - before}", deadline - before in 60_000..65_000)

        set(null)
        waitUntil("timer gone") { connection.state.value.sleepTimer == null }
        assertTrue(onMain { watcher.isPlaying })
    }

    @Test
    fun whenItExpiresPlaybackPausesKeepingTheQueueTheSongAndThePosition() {
        playAndSettle(start = 1)
        val queue = queueIds()
        val entries = entryIds()
        set(SleepTimerChoice.After(1_500))
        waitUntil("timer shown") { connection.state.value.sleepTimer != null }
        waitUntil("paused by the timer", timeoutMs = 6_000) { !watcher.playWhenReady }
        val position = onMain { watcher.currentPosition }

        assertEquals("the same song", 1, onMain { watcher.currentMediaItemIndex })
        assertEquals(queue, queueIds())
        assertEquals("the same entries", entries, entryIds())
        assertTrue("paused where it was, not reset: $position", position > 1_500)
        waitUntil("timer cleared") { connection.state.value.sleepTimer == null }

        // Play again: plays on from there, with no timer.
        onMain { connection.playPause() }
        waitUntil("playing again") { watcher.isPlaying }
        assertTrue(onMain { watcher.currentPosition } >= position)
    }

    @Test
    fun aCancelledTimerNeverPauses() {
        playAndSettle()
        set(SleepTimerChoice.After(1_500))
        waitUntil("timer shown") { connection.state.value.sleepTimer != null }
        set(null)
        waitUntil("timer gone") { connection.state.value.sleepTimer == null }
        SystemClock.sleep(3_000)
        assertTrue("still playing", onMain { watcher.isPlaying })
    }

    @Test
    fun aReplacedTimerCountsOnlyTheNewDuration() {
        playAndSettle()
        set(SleepTimerChoice.After(1_500))
        set(SleepTimerChoice.After(60_000))
        waitUntil("the new timer shown") {
            (connection.state.value.sleepTimer as? SleepTimer.At)?.let { it.deadline - SystemClock.elapsedRealtime() > 30_000 } == true
        }
        SystemClock.sleep(3_000)
        assertTrue("the first deadline did not pause", onMain { watcher.isPlaying })
        assertTrue(timer() is SleepTimer.At)

        set(SleepTimerChoice.EndOfSong)
        waitUntil("replaced by end of song") { connection.state.value.sleepTimer == SleepTimer.EndOfSong }
    }

    @Test
    fun expiringWhilePausedOnlySwitchesItOffAndPlayingLaterIsNotAffected() {
        playAndSettle()
        onMain { connection.playPause() }
        waitUntil("paused by the user") { !watcher.playWhenReady }
        set(SleepTimerChoice.After(1_000))
        waitUntil("timer shown") { connection.state.value.sleepTimer != null }
        waitUntil("timer gone on its own", timeoutMs = 6_000) { connection.state.value.sleepTimer == null }
        assertFalse("still paused", onMain { watcher.playWhenReady })

        onMain { connection.playPause() }
        waitUntil("playing") { watcher.isPlaying }
        SystemClock.sleep(2_500)
        assertTrue("nothing pauses it later", onMain { watcher.isPlaying })
    }

    @Test
    fun endOfSongLetsTheSongFinishAndPausesBeforeTheNextOne() {
        playAndSettle(start = 0)
        val queue = queueIds()
        set(SleepTimerChoice.EndOfSong)
        waitUntil("timer shown") { connection.state.value.sleepTimer == SleepTimer.EndOfSong }
        val duration = onMain { watcher.duration }
        onMain { watcher.seekTo(duration - 2_000) }
        SystemClock.sleep(500)
        assertTrue("the song goes on until it ends", onMain { watcher.isPlaying })

        waitUntil("paused at the end", timeoutMs = 8_000) { !watcher.playWhenReady }
        SystemClock.sleep(1_000)
        assertFalse("the next song does not play", onMain { watcher.isPlaying })
        assertEquals(queue, queueIds())
        waitUntil("timer cleared") { connection.state.value.sleepTimer == null }

        // Playing again goes on with the queue, and does not stop at the end of the next song.
        onMain { connection.playPause() }
        waitUntil("playing the next song") { watcher.isPlaying && watcher.currentMediaItemIndex == 1 }
        val next = onMain { watcher.duration }
        onMain { watcher.seekTo(next - 1_500) }
        waitUntil("into the third song", timeoutMs = 8_000) { watcher.currentMediaItemIndex == 2 && watcher.isPlaying }
    }

    @Test
    fun endOfSongOnTheLastSongEndsTheQueueAndSwitchesItOff() {
        playAndSettle(start = 2)
        set(SleepTimerChoice.EndOfSong)
        waitUntil("timer shown") { connection.state.value.sleepTimer == SleepTimer.EndOfSong }
        onMain { watcher.seekTo(watcher.duration - 1_500) }
        waitUntil("stopped at the end", timeoutMs = 8_000) { !watcher.isPlaying }
        waitUntil("timer cleared") { connection.state.value.sleepTimer == null }
        assertEquals(queueIds().size, 3)
    }

    @Test
    fun everyNezhScreenSeesTheSameTimerIncludingOneThatConnectsLater() {
        playAndSettle()
        val other = connected().also { extraConnections += it }
        set(SleepTimerChoice.After(60_000))
        waitUntil("the other screen is told") { other.state.value.sleepTimer != null }
        val shown = timer()
        assertEquals(shown, onMain { other.state.value.sleepTimer })

        val later = connected().also { extraConnections += it }
        waitUntil("a new connection asks for it") { later.state.value.sleepTimer != null }
        assertEquals(shown, onMain { later.state.value.sleepTimer })

        set(null)
        waitUntil("everyone sees it off") {
            other.state.value.sleepTimer == null && later.state.value.sleepTimer == null && connection.state.value.sleepTimer == null
        }
    }

    @Test
    fun aTimerExpiringWhileNoScreenIsConnectedIsGoneWhenOneConnects() {
        playAndSettle()
        set(SleepTimerChoice.After(1_000))
        waitUntil("timer shown") { connection.state.value.sleepTimer != null }
        onMain { connection.disconnect() }
        waitUntil("paused by the timer", timeoutMs = 6_000) { !watcher.playWhenReady }
        assertEquals(Player.STATE_READY, onMain { watcher.playbackState })

        onMain { connection.connect() }
        waitUntil("connected") { connection.state.value.connection == ConnectionStatus.CONNECTED }
        SystemClock.sleep(500)
        assertNull(timer())
    }
}
