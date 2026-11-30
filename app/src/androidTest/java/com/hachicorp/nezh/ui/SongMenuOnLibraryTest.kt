package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.MainActivity
import com.hachicorp.nezh.NezhApplication
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.playback.PlaybackService
import com.hachicorp.nezh.playback.entryId
import com.hachicorp.nezh.playback.requestRemove
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * "Play next" and "add to queue" from a song's menu in the real app, on the device's own library
 * (skipped where the library is empty, e.g. a fresh emulator). Checks the confirmation messages and
 * what the player does, and leaves the queue as it found it: the entries it added are removed, and
 * playback is stopped again if nothing was queued before.
 *
 * Screenshots are saved to the app's external files dir (stage4-ui/) on the device.
 */
@RunWith(AndroidJUnit4::class)
class SongMenuOnLibraryTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var watcher: MediaController
    private var before: List<String> = emptyList()
    private var wasPlaying = false

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun entries(): List<String> = onMain { (0 until watcher.mediaItemCount).mapNotNull { watcher.getMediaItemAt(it).entryId() } }

    /** Entry ids in the order the player plays them. */
    private fun playOrder(): List<String> = onMain {
        val timeline = watcher.currentTimeline
        val out = ArrayList<String>()
        var i = timeline.getFirstWindowIndex(watcher.shuffleModeEnabled)
        while (i != C.INDEX_UNSET) {
            timeline.getWindow(i, Timeline.Window()).mediaItem.entryId()?.let(out::add)
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, watcher.shuffleModeEnabled)
        }
        out
    }

    private fun count(message: String) = compose.onAllNodesWithText(message).fetchSemanticsNodes().size

    private fun screenshot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "stage4-ui").apply { mkdirs() }
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "screenshot ${dir.absolutePath}/$name.png")
    }

    private fun openMenuAndChoose(track: Track, action: Int) {
        val options = text(R.string.action_track_options, titleOrUntitled(track.title, text(R.string.untitled_track)))
        compose.onNodeWithContentDescription(options).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(action)).performClick()
        compose.waitForIdle()
    }

    @After
    fun restoreTheQueue() {
        if (!::watcher.isInitialized) return
        val added = entries().filter { it !in before }
        if (before.isEmpty()) {
            onMain {
                watcher.stop()
                watcher.clearMediaItems()
            }
        } else {
            if (added.isNotEmpty()) onMain { watcher.requestRemove(added) }.get(10, TimeUnit.SECONDS)
            if (!wasPlaying) onMain { watcher.pause() }
        }
        Log.i(TAG, "restored: removed ${added.size} added entries; queue had ${before.size}")
        onMain { watcher.release() }
    }

    @Test
    fun playNextAndAddToQueueFromASongsMenu() {
        val library = (context.applicationContext as NezhApplication).library
        compose.waitUntil(30_000) { library.state.value.loaded && !library.state.value.isScanning }
        val tracks = library.state.value.tracks
        assumeTrue("needs songs in the library", tracks.isNotEmpty())
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        before = entries()
        wasPlaying = onMain { watcher.isPlaying }
        val track = tracks.first()
        val title = titleOrUntitled(track.title, text(R.string.untitled_track))
        Log.i(TAG, "library=${tracks.size} queue=${before.size} playing=$wasPlaying song=$title")

        // Play next.
        openMenuAndChoose(track, R.string.action_play_next)
        val nextMessage = text(R.string.play_next_confirmation, title)
        compose.waitUntil(10_000) { count(nextMessage) > 0 }
        screenshot("1-play-next")
        assertEquals("one message", 1, count(nextMessage))
        compose.waitUntil(10_000) { entries().size == before.size + 1 }
        val next = entries().first { it !in before }
        if (before.isEmpty()) {
            compose.waitUntil(10_000) { onMain { watcher.currentMediaItem?.entryId() == next && watcher.isPlaying } }
        } else {
            val order = playOrder()
            assertEquals("right after the current entry", order.indexOf(onMain { watcher.currentMediaItem?.entryId() }) + 1, order.indexOf(next))
        }
        val nextIndex = entries().indexOf(next)
        assertEquals(track.id, onMain { watcher.getMediaItemAt(nextIndex).mediaId })

        // Add to queue: its message replaces the first one.
        openMenuAndChoose(track, R.string.action_add_to_queue)
        val addMessage = text(R.string.added_to_queue, title)
        compose.waitUntil(10_000) { count(addMessage) > 0 }
        screenshot("2-add-to-queue")
        assertEquals("one message", 1, count(addMessage))
        assertEquals("the first message is gone", 0, count(nextMessage))
        compose.waitUntil(10_000) { entries().size == before.size + 2 }
        val added = entries().first { it !in before && it != next }
        assertEquals("at the end of the queue", entries().size - 1, entries().indexOf(added))

        // The message goes away by itself (a short snackbar; Compose's clock is advanced).
        var elapsed = 0L
        while (elapsed < 10_000 && count(addMessage) > 0) {
            compose.mainClock.advanceTimeBy(100)
            elapsed += 100
        }
        assertEquals(0, count(addMessage))
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("no message comes back", 0, count(addMessage) + count(nextMessage))
        screenshot("3-after")
    }

    private companion object {
        const val TAG = "SongMenuOnLibraryTest"
    }
}
