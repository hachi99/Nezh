package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackService
import com.hachicorp.nezh.playback.PlayerConnection
import com.hachicorp.nezh.playback.requestShuffle
import com.hachicorp.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The bottom bar's "next" button follows the real player, through the same state as Now Playing
 * (PlaybackUiState.canSkipToNext): a real PlayerConnection and PlaybackService behind it.
 */
@RunWith(AndroidJUnit4::class)
class MiniPlayerNextButtonTest {

    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "mini")
    private val tracks = listOf("A", "B", "C", "D").map { track(it) }
    private val nextLabel = context.getString(R.string.action_next)

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    private fun track(name: String): Track {
        val docId = "mini/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "mini"),
        )
    }

    @Before
    fun setUp() {
        val spec = tracks.joinToString("\n") { "mini/${it.title}.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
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
        onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS)
        waitUntil { connection.state.value.connection == ConnectionStatus.CONNECTED }
        compose.setContent {
            NezhTheme {
                val playback by connection.state.collectAsState()
                MiniPlayerBar(playback, PlayerActions(onNext = connection::next), onOpen = {})
            }
        }
    }

    @After
    fun tearDown() {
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

    /** Waits on real time (the player is real), checking [condition] on the main thread. */
    private fun waitUntil(timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!onMain(condition)) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Timed out")
            SystemClock.sleep(30)
        }
        compose.waitForIdle()
    }

    private fun next() = compose.onNodeWithContentDescription(nextLabel)
    /** The current track; call on the main thread (e.g. inside [waitUntil]). */
    private fun current(): String? = watcher.currentMediaItem?.mediaId

    private fun play(start: Int, count: Int = 3) {
        onMain { CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(tracks.take(count), start) } }
        waitUntil { watcher.isPlaying && watcher.currentMediaItemIndex == start && connection.state.value.queue.size == count }
    }

    @Test
    fun withAnEmptyQueueNextIsDisabled() {
        compose.waitForIdle()
        next().assertIsNotEnabled()
    }

    @Test
    fun onTheLastSongWithoutRepeatNextIsDisabledAndInert() {
        play(start = 2)
        waitUntil { !connection.state.value.canSkipToNext }
        next().assertIsNotEnabled().performClick()
        SystemClock.sleep(300)
        assertEquals("still the last song", tracks[2].id, onMain { current() })
    }

    @Test
    fun withRepeatAllTheLastSongCanGoNext() {
        play(start = 2)
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        waitUntil { connection.state.value.canSkipToNext }
        next().assertIsEnabled().performClick()
        waitUntil { watcher.currentMediaItemIndex == 0 }
    }

    @Test
    fun nextFollowsSongsAddedAndRemoved() {
        play(start = 2)
        waitUntil { !connection.state.value.canSkipToNext }
        next().assertIsNotEnabled()
        onMain { assertTrue(connection.addToQueue(tracks[3])) }
        waitUntil { connection.state.value.canSkipToNext && connection.state.value.queue.size == 4 }
        next().assertIsEnabled()
        onMain { assertTrue(connection.removeFromQueue(connection.state.value.queue, 3)) }
        waitUntil { !connection.state.value.canSkipToNext && watcher.mediaItemCount == 3 }
        next().assertIsNotEnabled()
        // Not on the last song any more: next goes on.
        onMain { connection.playAt(0) }
        waitUntil { current() == tracks[0].id && connection.state.value.canSkipToNext }
        next().assertIsEnabled().performClick()
        waitUntil { current() == tracks[1].id }
    }
}
