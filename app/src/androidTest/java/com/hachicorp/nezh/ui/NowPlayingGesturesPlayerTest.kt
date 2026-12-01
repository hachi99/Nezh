package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.MainActivity
import com.hachicorp.nezh.NezhApplication
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import com.hachicorp.nezh.playback.PlaybackService
import com.hachicorp.nezh.playback.entryId
import com.hachicorp.nezh.playback.requestShuffle
import com.hachicorp.nezh.playback.toMediaItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Now Playing's gestures with the real app and player: cover swipes go through the player's own
 * order (shuffle included) and never edit the queue; holding the cover's halves rewinds /
 * fast-forwards within the current track without touching play/pause, and stops when the track
 * changes.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingGesturesPlayerTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "gs")
    private val tracks = (1..4).map { track("Pista $it") }

    private lateinit var watcher: MediaController
    private val errors = Collections.synchronizedList(ArrayList<PlaybackException>())
    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            errors += error
        }
    }

    private fun track(name: String): Track {
        val docId = "gs/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "gs"),
        )
    }

    private fun text(id: Int) = context.getString(id)

    @Before
    fun setUp() {
        // 20 s files.
        val size = instrumentation.context.assets.open("formats/mp3_cbr_untagged.mp3").use { it.readBytes().size }
        val spec = tracks.joinToString("\n") { "${it.relativePath}|$size|1|formats/mp3_cbr_untagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        // As QueueDragUiTest: the app prunes the queue to its library once; the test queue comes after.
        val library = (context.applicationContext as NezhApplication).library
        compose.waitUntil(15_000) { library.state.value.loaded }
        compose.waitForIdle()
        SystemClock.sleep(1_000)
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS).resultCode)
        onMain { watcher.addListener(listener) }
    }

    @After
    fun tearDown() {
        onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS)
        onMain {
            watcher.removeListener(listener)
            watcher.stop()
            watcher.clearMediaItems()
            watcher.release()
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** Plays the test queue from [start] and opens Now Playing. */
    private fun playAndOpen(start: Int) {
        onMain {
            watcher.repeatMode = Player.REPEAT_MODE_OFF
            watcher.setMediaItems(tracks.map { it.toMediaItem() }, start, 0)
            watcher.prepare()
            watcher.play()
        }
        compose.waitUntil(15_000) { onMain { watcher.isPlaying && entryIds().all { it != null } } }
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.action_now_playing)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.action_now_playing)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(text(R.string.lyrics_show)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun entryIds(): List<String?> = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() }

    private fun cover() = compose.onNodeWithContentDescription(text(R.string.lyrics_show))

    /** Touches the cover's right (fast-forward) or left (rewind) third and keeps it down. */
    private fun pressHalf(forward: Boolean) = cover().performTouchInput { down(Offset(width * if (forward) 0.75f else 0.25f, centerY)) }

    private fun lift() = cover().performTouchInput { up() }

    /** Waits until Now Playing knows the duration (the seek bar is enabled from then on). */
    private fun awaitDuration() = compose.waitUntil(10_000) {
        compose.onAllNodesWithContentDescription(text(R.string.seek_description)).fetchSemanticsNodes()
            .any { node -> !node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) }
    }

    @Test
    fun withShuffleCoverSwipesFollowThePlayersOwnOrder() {
        playAndOpen(start = 0)
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(true) }.get(10, TimeUnit.SECONDS).resultCode)
        compose.waitUntil(10_000) { onMain { watcher.shuffleModeEnabled } }
        compose.waitForIdle()
        val queueBefore = onMain { entryIds() }
        val first = onMain { watcher.currentMediaItemIndex }
        val expectedNext = onMain { watcher.currentTimeline.getNextWindowIndex(first, Player.REPEAT_MODE_OFF, true) }
        assertTrue("the shuffle order has a next track", expectedNext != C.INDEX_UNSET)

        cover().performTouchInput { swipeLeft() }
        compose.waitUntil(10_000) { onMain { watcher.currentMediaItemIndex } == expectedNext }
        compose.waitForIdle()
        cover().performTouchInput { swipeRight() }
        compose.waitUntil(10_000) { onMain { watcher.currentMediaItemIndex } == first }

        assertEquals("the queue itself is untouched", queueBefore, onMain { entryIds() })
        assertTrue(errors.isEmpty())
    }

    @Test
    fun quickSwipesPastTheEndStopAtTheLastTrackWithoutEditingTheQueue() {
        playAndOpen(start = 2)
        val queueBefore = onMain { entryIds() }
        repeat(5) {
            cover().performTouchInput { swipeLeft(durationMillis = 120) }
            SystemClock.sleep(150)
        }
        compose.waitUntil(10_000) { onMain { watcher.currentMediaItemIndex } == 3 }
        SystemClock.sleep(1_000)
        compose.waitForIdle()
        assertEquals(3, onMain { watcher.currentMediaItemIndex })
        assertEquals(queueBefore, onMain { entryIds() })
        assertTrue(onMain { watcher.isPlaying })
        assertTrue(errors.isEmpty())
        // And back from there: a swipe right is the previous track, not a restart.
        cover().performTouchInput { swipeRight() }
        compose.waitUntil(10_000) { onMain { watcher.currentMediaItemIndex } == 2 }
    }

    @Test
    fun holdingFastForwardWhilePausedMovesForwardAndStaysPaused() {
        playAndOpen(start = 0)
        onMain { watcher.pause() }
        compose.waitUntil(5_000) { onMain { !watcher.isPlaying } }
        awaitDuration()
        val before = onMain { watcher.currentPosition }
        pressHalf(forward = true)
        compose.waitUntil(10_000) { onMain { watcher.currentPosition } > before + 4_000 }
        lift()
        compose.waitForIdle()
        val (playWhenReady, playing, after) = onMain { Triple(watcher.playWhenReady, watcher.isPlaying, watcher.currentPosition) }
        assertFalse("still paused", playWhenReady)
        assertFalse(playing)
        // Released: nothing moves any more.
        SystemClock.sleep(1_000)
        compose.waitForIdle()
        assertEquals(after, onMain { watcher.currentPosition })
        assertFalse(onMain { watcher.playWhenReady })
        assertTrue(errors.isEmpty())
    }

    @Test
    fun holdingRewindWhilePlayingMovesBackAndPlaybackGoesOn() {
        playAndOpen(start = 0)
        onMain { watcher.seekTo(15_000) }
        compose.waitUntil(5_000) { onMain { watcher.currentPosition in 15_000..17_000 && watcher.isPlaying } }
        awaitDuration()
        pressHalf(forward = false)
        compose.waitUntil(10_000) { onMain { watcher.currentPosition } < 8_000 }
        lift()
        compose.waitForIdle()
        val released = onMain { watcher.currentPosition }
        assertTrue(onMain { watcher.playWhenReady })
        // It plays on, normally, from where the scan stopped.
        SystemClock.sleep(1_500)
        compose.waitForIdle()
        val later = onMain { watcher.currentPosition }
        assertTrue("plays on: $released -> $later", later - released in 800..2_800)
        assertTrue(onMain { watcher.isPlaying })
        assertTrue(errors.isEmpty())
    }

    @Test
    fun aTrackChangeWhileHoldingFastForwardLeavesTheNewTrackAlone() {
        playAndOpen(start = 0)
        awaitDuration()
        pressHalf(forward = true)
        compose.waitUntil(10_000) { onMain { watcher.currentPosition } > 3_000 }
        // Another controller moves to the next track while the button is still held.
        onMain { watcher.seekToNextMediaItem() }
        compose.waitUntil(10_000) { onMain { watcher.currentMediaItemIndex } == 1 }
        SystemClock.sleep(1_500)
        compose.waitForIdle()
        // Fast-forward would have moved it 4 s or more; normal playback about 1.5 s.
        val position = onMain { watcher.currentPosition }
        assertTrue("the new track plays normally: $position ms", position < 3_000)
        lift()
        assertEquals(1, onMain { watcher.currentMediaItemIndex })
        assertNull(errors.firstOrNull())
    }
}
