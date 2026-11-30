package com.hachicorp.nezh.playback

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.MoreExecutors
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * The queue command channel (custom session commands, see PlayerConnection.send) through the real
 * path: MediaController → PlaybackService → ExoPlayer.
 *
 * Two tests pin Media3 behaviour that the channel relies on. Media3 does not document it as a
 * guarantee: it was verified with Media3 1.11.1 and must be checked again when Media3 is updated.
 * - Custom commands from one controller run in the order they were sent.
 * - A command's result reaches the controller before the player update with the state it changed.
 */
@RunWith(AndroidJUnit4::class)
class QueueCommandChannelTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "c")
    private val tracks = (1..4).map { track("t$it") }

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    private fun track(name: String): Track {
        val docId = "c/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "c"),
        )
    }

    @Before
    fun setUp() {
        val spec = tracks.indices.joinToString("\n") { "c/t${it + 1}.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        val future = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        watcher = future.get(10, TimeUnit.SECONDS)
        onMain {
            watcher.stop()
            watcher.clearMediaItems()
        }
        assertEquals(SessionResult.RESULT_SUCCESS, setShuffle(false))
        waitUntil("connected") { connection.state.value.connection == ConnectionStatus.CONNECTED }
        onMain { MainScope().launch { connection.playTracks(tracks, 1) } }
        waitUntil("playing") { watcher.isPlaying && watcher.mediaItemCount == tracks.size }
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

    /** Sends SET_SHUFFLE from the watcher and returns the result code. */
    private fun setShuffle(enabled: Boolean): Int =
        onMain { watcher.requestShuffle(enabled) }.get(10, TimeUnit.SECONDS).resultCode

    @Test
    fun setShuffleTurnsShuffleOnAndOffInThePlayer() {
        assertEquals(SessionResult.RESULT_SUCCESS, setShuffle(true))
        waitUntil("shuffle on") { watcher.shuffleModeEnabled }
        // The player's NezhShuffleOrder was rebuilt from the current track: it plays first.
        assertEquals(onMain { watcher.currentMediaItemIndex }, onMain { watcher.currentTimeline.getFirstWindowIndex(true) })
        assertEquals(SessionResult.RESULT_SUCCESS, setShuffle(false))
        waitUntil("shuffle off") { !watcher.shuffleModeEnabled }
    }

    @Test
    fun setShuffleRunsOnThePlayerThread() {
        // The service refuses (ERROR_UNKNOWN) a queue command that is not on the player thread, so
        // success means it ran there.
        assertEquals(SessionResult.RESULT_SUCCESS, setShuffle(true))
    }

    @Test
    fun setShuffleWithoutItsValueIsRejectedAndChangesNothing() {
        val code = onMain { watcher.sendCustomCommand(PlaybackService.SET_SHUFFLE_COMMAND, Bundle.EMPTY) }
            .get(10, TimeUnit.SECONDS).resultCode
        assertEquals(SessionError.ERROR_BAD_VALUE, code)
        assertFalse(onMain { watcher.shuffleModeEnabled })
    }

    /** Verified with Media3 1.11.1 (see the class comment). */
    @Test
    fun customCommandsRunInTheOrderTheyWereSent() {
        for (last in listOf(true, false)) {
            // 21 alternating requests, sent at once; the last one asks for [last].
            val values = (0..20).map { (it % 2 == 0) == last }
            val completed = Collections.synchronizedList(ArrayList<Int>())
            val results = onMain {
                values.mapIndexed { i, value ->
                    watcher.requestShuffle(value).also { it.addListener({ completed += i }, MoreExecutors.directExecutor()) }
                }
            }
            results.forEach { assertEquals(SessionResult.RESULT_SUCCESS, it.get(10, TimeUnit.SECONDS).resultCode) }
            // Guava wakes get() before it runs the listeners: wait until every result has been recorded.
            waitUntil("every result recorded") { completed.size == values.size }
            assertEquals("results in the order sent", values.indices.toList(), completed.toList())
            // Every command has run: the player ends with the value of the last one sent.
            waitUntil("shuffle $last, as asked last") { watcher.shuffleModeEnabled == last }
        }
    }

    /** Verified with Media3 1.11.1 (see the class comment). */
    @Test
    fun theResultOfACommandArrivesBeforeThePlayerStateItChanged() {
        val seen = Collections.synchronizedList(ArrayList<String>())
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) seen += "state"
            }
        }
        onMain {
            watcher.addListener(listener)
            // Direct executor: recorded when the result arrives, not when a later main-thread task runs.
            watcher.requestShuffle(true).addListener({ seen += "result" }, MoreExecutors.directExecutor())
        }
        waitUntil("result and state received") { seen.size >= 2 }
        onMain { watcher.removeListener(listener) }
        assertEquals(listOf("result", "state"), seen.toList())
    }
}
