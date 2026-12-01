package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.hachicorp.nezh.playback.requestShuffle
import com.hachicorp.nezh.playback.toMediaItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * The real app and player: opening Now Playing, watching its seek bar follow Media3's progress,
 * and closing it again neither seeks, pauses, nor changes the track.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingOpenCloseTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "oc")
    private val tracks = listOf("Pista 1", "Pista 2").map { track(it) }

    private lateinit var watcher: MediaController
    private val discontinuities = Collections.synchronizedList(ArrayList<Int>())
    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            discontinuities += reason
        }
    }

    private fun track(name: String): Track {
        val docId = "oc/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "oc"),
        )
    }

    private fun text(id: Int) = context.getString(id)

    @Before
    fun setUp() {
        // 20 s files: long enough to open and close Now Playing within the first track.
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
        onMain {
            watcher.repeatMode = Player.REPEAT_MODE_OFF
            watcher.setMediaItems(tracks.map { it.toMediaItem() }, 0, 0)
            watcher.prepare()
            watcher.play()
        }
        compose.waitUntil(15_000) { onMain { watcher.isPlaying && watcher.currentPosition > 0 } }
        onMain { watcher.addListener(listener) }
    }

    @After
    fun tearDown() {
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

    private fun progress(): Float =
        compose.onNodeWithContentDescription(text(R.string.seek_description)).fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current

    @Test
    fun openingAndClosingNowPlayingLeavesPlaybackAloneWhileTheBarFollowsIt() {
        val index = onMain { watcher.currentMediaItemIndex }
        val before = onMain { watcher.currentPosition }
        val start = SystemClock.elapsedRealtime()

        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.action_now_playing)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.action_now_playing)).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(text(R.string.seek_description)).fetchSemanticsNodes().isNotEmpty()
        }
        // The bar follows Media3's progress: it moves forward while the track plays.
        compose.waitUntil(5_000) { progress() > 0f }
        val first = progress()
        compose.waitUntil(5_000) { progress() > first }

        compose.onNodeWithContentDescription(text(R.string.action_back_to_library)).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(text(R.string.seek_description)).fetchSemanticsNodes().isEmpty()
        }

        val elapsed = SystemClock.elapsedRealtime() - start
        val (playing, now, sameIndex) = onMain { Triple(watcher.isPlaying, watcher.currentPosition, watcher.currentMediaItemIndex) }
        assertTrue("still playing", playing)
        assertEquals("same track", index, sameIndex)
        assertTrue("no seek or interruption: no position discontinuity, got $discontinuities", discontinuities.isEmpty())
        // The position moved on as time did (no jump, no pause): within 1.5 s of the elapsed time.
        assertTrue("advanced ${now - before} ms in $elapsed ms", now - before in (elapsed - 1_500)..(elapsed + 1_500))
    }
}
