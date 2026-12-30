package com.nezhlabs.nezh.playback

import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.TestTreeProvider
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.TrackIdentity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A new connection (an Activity recreated) shows the player's last state, as another connection
 * saw it, until its own controller connects; nothing is sent to the player before that, and the
 * real state replaces the provisional one. With the real PlaybackService.
 */
@RunWith(AndroidJUnit4::class)
class ProvisionalPlaybackStateTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "lyr")
    private val asset = instrumentation.context.assets.open("lyrics/manifest.tsv")
        .bufferedReader(Charsets.UTF_8).readLines().first { it.isNotBlank() }.split('\t').first()
    private val track = "lyr/$asset".let { docId ->
        Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = asset,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "lyr"),
        )
    }
    private val connections = mutableListOf<PlayerConnection>()

    @Before
    fun setUp() {
        val size = instrumentation.context.assets.open("lyrics/$asset").use { it.readBytes().size }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "lyr/$asset|$size|1|lyrics/$asset", null)
    }

    @After
    fun tearDown() {
        onMain {
            connections.forEach { c ->
                if (c.state.value.connection == ConnectionStatus.CONNECTED && !c.state.value.showPlayButton) c.playPause()
                c.disconnect()
            }
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun connection(last: LastPlaybackState) = onMain { PlayerConnection(context, last).also { connections += it } }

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

    @Test
    fun aNewConnectionShowsTheLastStateAndSendsNothingUntilItConnects() {
        val last = LastPlaybackState()
        val first = connection(last)
        onMain { first.connect() }
        waitUntil("connected") { first.state.value.connection == ConnectionStatus.CONNECTED }
        onMain { MainScope().launch { first.playTracks(listOf(track), 0) } }
        waitUntil("playing") { first.state.value.currentMediaId == track.id && !first.state.value.showPlayButton }
        val seen = onMain { first.state.value }
        onMain { first.disconnect() } // the Activity goes away; the service keeps playing

        val second = connection(last)
        val provisional = onMain { second.state.value }
        assertEquals("not connected yet", ConnectionStatus.CONNECTING, provisional.connection)
        assertEquals("the song shown", seen.currentMediaId, provisional.currentMediaId)
        assertEquals(seen.currentTitle, provisional.currentTitle)
        assertEquals(seen.queue.size, provisional.queue.size)
        assertFalse("still shown as playing", provisional.showPlayButton)

        // Nothing reaches the player before the connection: no pause, no queue edit.
        onMain {
            second.playPause()
            second.next()
            assertFalse(second.addToQueue(track))
            assertFalse(second.playNext(track))
            assertFalse(second.removeFromQueue(provisional.queue, 0))
            assertFalse(second.clearUpcoming(provisional.queue))
        }
        onMain { second.connect() }
        waitUntil("connected again") { second.state.value.connection == ConnectionStatus.CONNECTED }
        val real = onMain { second.state.value }
        assertFalse("the pause before connecting was not sent: still playing", real.showPlayButton)
        assertEquals("the queue was not touched", 1, real.queue.size)
        assertEquals(track.id, real.currentMediaId)
    }

    @Test
    fun theRealStateReplacesTheProvisionalOne() {
        val last = LastPlaybackState().apply {
            value = PlaybackUiState(
                connection = ConnectionStatus.CONNECTED,
                queue = QueueSnapshot.of(listOf(QueueItem("ghost", "Fantasma"))),
                currentIndex = 0, currentMediaId = "ghost", currentTitle = "Fantasma",
                refusedEdit = 7, skippedCount = 2, castReceiverMayPlayOn = true,
            )
        }
        val c = connection(last)
        val provisional = onMain { c.state.value }
        assertEquals(ConnectionStatus.CONNECTING, provisional.connection)
        assertEquals("Fantasma", provisional.currentTitle)
        assertEquals("a refused edit is not told twice", 0L, provisional.refusedEdit)
        assertEquals("past skips are not carried over", 0, provisional.skippedCount)
        assertFalse("a past cast notice is not carried over (D8)", provisional.castReceiverMayPlayOn)

        onMain { c.connect() }
        waitUntil("connected") { c.state.value.connection == ConnectionStatus.CONNECTED }
        val real = onMain { c.state.value }
        // Whatever the service has (it may still hold another test's queue), nothing provisional is left.
        assertTrue("no provisional entry", (0 until real.queue.size).none { real.queue[it].id == "ghost" })
        assertTrue("not the provisional song", real.currentMediaId != "ghost" && real.currentTitle != "Fantasma")
        assertTrue("the next connection will start from the real state", onMain { last.value } == real)
    }
}
