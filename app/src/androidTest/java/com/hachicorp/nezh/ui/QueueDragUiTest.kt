package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The queue screen of the real app (MainActivity → Now playing → Queue sheet), with real touch
 * gestures: each drag is a long press, moves and a release, dispatched to the activity's window as
 * a finger's MotionEvents are. A second controller (as in the playback tests) sets up the queue and
 * reads the player's queue; it is also the "other controller" that makes a move outdated.
 *
 * Screenshots are saved to the app's external files dir (stage3-ui/) on the device.
 */
@RunWith(AndroidJUnit4::class)
class QueueDragUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "ui")
    private val names = listOf("Pista A", "Pista B", "Pista C", "Pista D", "Pista E", "Pista F")
    private val tracks = names.map { track(it) }

    private lateinit var watcher: MediaController

    private fun track(name: String): Track {
        val docId = "ui/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "ui"),
        )
    }

    private fun text(id: Int) = context.getString(id)

    @Before
    fun setUp() {
        // Untagged files: each row shows its own file-name title.
        val size = instrumentation.context.assets.open("formats/mp3_cbr_untagged.mp3").use { it.readBytes().size }
        val spec = names.joinToString("\n") { "ui/$it.mp3|$size|1|formats/mp3_cbr_untagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        // The app prunes the queue to its library once the library is known and it is connected;
        // the test queue (not in the library) is set after that.
        val library = (context.applicationContext as NezhApplication).library
        compose.waitUntil(15_000) { library.state.value.loaded }
        compose.waitForIdle()
        SystemClock.sleep(1_000) // let the app connect and prune once, before the test queue exists
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS).resultCode)
        onMain {
            watcher.setMediaItems(tracks.map { it.toMediaItem() }, 0, 0)
            watcher.prepare()
            watcher.play()
        }
        compose.waitUntil(15_000) { onMain { watcher.mediaItemCount == names.size && queueOrder().all { it != null } } }
        // Open Now playing and expand the queue sheet.
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.action_now_playing)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.action_now_playing)).performClick()
        openQueueSheet()
    }

    @After
    fun tearDown() {
        onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS)
        onMain {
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

    private fun openQueueSheet() {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text(R.string.queue_sheet_title)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.queue_sheet_title)).performTouchInput { swipeUp(startY = centerY, endY = 0f) }
        compose.waitUntil(10_000) { names.all { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
        compose.waitForIdle()
    }

    /** The player's queue, as entry ids and as titles (main thread). */
    private fun queueOrder(): List<String?> = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() }
    private fun queueTitles(): List<String> = onMain {
        (0 until watcher.mediaItemCount).map { i -> names[tracks.indexOfFirst { it.id == watcher.getMediaItemAt(i).mediaId }] }
    }

    /** Titles in the order the player plays them (with shuffle, the shuffle order). */
    private fun playTitles(): List<String> = onMain {
        val timeline = watcher.currentTimeline
        val shuffle = watcher.shuffleModeEnabled
        val out = ArrayList<String>()
        var i = timeline.getFirstWindowIndex(shuffle)
        while (i != C.INDEX_UNSET) {
            val mediaId = timeline.getWindow(i, Timeline.Window()).mediaItem.mediaId
            out += names[tracks.indexOfFirst { it.id == mediaId }]
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
        }
        out
    }

    /** Titles in the order the queue screen shows them, top to bottom, among [present]. */
    private fun shownTitles(present: List<String> = names): List<String> = present.sortedBy { bounds(it).top }

    /** This list with the element at [from] moved to [to], as a drop on the list leaves it. */
    private fun <T> List<T>.dropped(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }

    /** Another controller turns shuffle [on] or off; waits until the screen shows the order that plays. */
    private fun shuffle(on: Boolean, present: List<String> = names) {
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(on) }.get(10, TimeUnit.SECONDS).resultCode)
        compose.waitUntil(10_000) { onMain { watcher.shuffleModeEnabled } == on && shownTitles(present) == playTitles() }
    }

    private fun row(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(hasScrollToIndexAction()))

    /** Labels of the accessibility actions of the row titled [title]. */
    private fun actionLabels(title: String): List<String> =
        row(title).fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.map { it.label }

    /** Runs the accessibility action [label] (TalkBack's "Subir"/"Bajar") of the row titled [title]. */
    private fun accessibilityAction(title: String, label: Int) {
        val action = row(title).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == text(label) }
        onMain { action.action() }
        compose.waitForIdle()
    }

    /** The queue row titled [title] (the current song's title is also shown above the queue sheet). */
    private fun bounds(title: String): Rect =
        compose.onNode(hasText(title) and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNode().boundsInWindow

    private fun snackbars(): Int = compose.onAllNodesWithText(text(R.string.queue_changed_try_again)).fetchSemanticsNodes().size

    private fun screenshot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "stage3-ui").apply { mkdirs() }
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "screenshot ${dir.absolutePath}/$name.png")
    }

    /**
     * A finger's drag on the row titled [title]: press, hold past the long-press timeout, move by
     * [rows] rows (negative: up) in small steps, release. The MotionEvents go to the activity's
     * window as a finger's do; Compose's clock (which times the long press under test) is advanced
     * along with them. [beforeRelease] runs on the main thread right before the release, in the
     * same message.
     */
    private fun drag(title: String, rows: Float, beforeRelease: () -> Unit = {}) {
        val start = bounds(title)
        val x = start.center.x
        val y0 = start.center.y
        val rowPx = with(compose.density) { TrackRowHeight.toPx() }
        val decor = compose.activity.window.decorView
        val downTime = SystemClock.uptimeMillis()
        fun event(action: Int, y: Float) {
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            decor.dispatchTouchEvent(e)
            e.recycle()
        }
        onMain { event(MotionEvent.ACTION_DOWN, y0) }
        compose.mainClock.advanceTimeBy(ViewConfiguration.getLongPressTimeout() + 200L)
        val steps = 20
        for (i in 1..steps) {
            onMain { event(MotionEvent.ACTION_MOVE, y0 + rows * rowPx * i / steps) }
            compose.mainClock.advanceTimeBy(16)
        }
        onMain {
            beforeRelease()
            event(MotionEvent.ACTION_UP, y0 + rows * rowPx)
        }
        compose.waitForIdle()
    }

    @Test
    fun withoutShuffleDraggingMovesASongAndTheChangeStays() {
        assertEquals(names, shownTitles())
        screenshot("1-queue-before")

        // E dragged up three rows: it lands right after the current song (A).
        drag("Pista E", rows = -3f)
        val expected = listOf("Pista A", "Pista E", "Pista B", "Pista C", "Pista D", "Pista F")
        compose.waitUntil(10_000) { queueTitles() == expected }
        compose.waitUntil(10_000) { shownTitles() == expected }
        screenshot("2-after-drag-up")

        // B dragged down two rows: after D.
        drag("Pista B", rows = 2f)
        val expected2 = listOf("Pista A", "Pista E", "Pista C", "Pista D", "Pista B", "Pista F")
        compose.waitUntil(10_000) { queueTitles() == expected2 }
        compose.waitUntil(10_000) { shownTitles() == expected2 }

        // The current song cannot be dragged.
        drag("Pista A", rows = 2f)
        assertEquals(expected2, queueTitles())
        assertEquals(expected2, shownTitles())
        assertEquals("A is still playing", tracks[0].id, onMain { watcher.currentMediaItem?.mediaId })

        // A drag that ends where it started sends nothing and shows no message.
        drag("Pista C", rows = 0f)
        assertEquals(expected2, queueTitles())
        assertEquals(0, snackbars())

        // Close Now playing and open it again: the screen is built again from the player's state.
        onMain { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text(R.string.action_now_playing)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.action_now_playing)).performClick()
        openQueueSheet()
        assertEquals("the order stays", expected2, shownTitles())
        assertEquals(0, snackbars())
        screenshot("3-after-reopen")
    }

    @Test
    fun aRefusedMoveShowsOneMessageAndTheQueueShowsThePlayersOrder() {
        val before = queueTitles()
        // Another controller turns shuffle on right before the release: the move was made for the
        // order without shuffle, so the service refuses it (both are custom commands, run in order).
        drag("Pista F", rows = -2f) { watcher.requestShuffle(true) }
        compose.waitUntil(10_000) { snackbars() > 0 }
        screenshot("4-refused-snackbar")
        assertEquals("one message", 1, snackbars())
        assertEquals("the queue order is unchanged", before, queueTitles())
        // The message goes away by itself (a short snackbar: 4 s), and is not shown again. Its
        // timeout runs on Compose's clock, which the test advances.
        var most = 0
        var elapsed = 0L
        while (elapsed < 12_000 && snackbars() > 0) {
            most = maxOf(most, snackbars())
            compose.mainClock.advanceTimeBy(100)
            elapsed += 100
        }
        assertEquals("never two at once", 1, most)
        assertEquals("gone", 0, snackbars())
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("not shown again", 0, snackbars())
        screenshot("5-after-snackbar")

        // Shuffle off again: dragging works as before.
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS).resultCode)
        compose.waitUntil(10_000) { shownTitles() == before }
        drag("Pista D", rows = -2f)
        val expected = listOf("Pista A", "Pista D", "Pista B", "Pista C", "Pista E", "Pista F")
        compose.waitUntil(10_000) { queueTitles() == expected && shownTitles() == expected }
        assertEquals(0, snackbars())
    }

    @Test
    fun aMessageOnScreenDoesNotBlockDragging() {
        drag("Pista F", rows = -2f) { watcher.requestShuffle(true) }
        compose.waitUntil(10_000) { snackbars() > 0 }
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS).resultCode)
        compose.waitUntil(10_000) { shownTitles() == names }
        assertTrue("the message is still on screen", snackbars() == 1)
        drag("Pista E", rows = -3f)
        val expected = listOf("Pista A", "Pista E", "Pista B", "Pista C", "Pista D", "Pista F")
        compose.waitUntil(10_000) { queueTitles() == expected && shownTitles() == expected }
        screenshot("6-drag-with-message")
    }

    @Test
    fun withShuffleDraggingChangesWhatPlaysNextAndNotTheQueueOrder() {
        shuffle(true)
        val before = shownTitles()
        assertEquals("the current song first", "Pista A", before.first())
        assertEquals("no note about turning shuffle off", 0, compose.onAllNodes(hasText("desactiva el aleatorio", substring = true)).fetchSemanticsNodes().size)
        screenshot("7-shuffle-before")

        // The last song dragged up four rows: first among the upcoming ones.
        drag(before[5], rows = -4f)
        val expected = before.dropped(5, 1)
        compose.waitUntil(10_000) { playTitles() == expected && shownTitles() == expected }
        assertEquals("the queue order is unchanged", names, queueTitles())
        screenshot("8-shuffle-after-drag-up")

        // The first upcoming song dragged down two rows.
        drag(expected[1], rows = 2f)
        val expected2 = expected.dropped(1, 3)
        compose.waitUntil(10_000) { playTitles() == expected2 && shownTitles() == expected2 }

        // The current song cannot be dragged.
        drag("Pista A", rows = 2f)
        assertEquals(expected2, playTitles())
        assertEquals(expected2, shownTitles())
        assertEquals("A is still playing", tracks[0].id, onMain { watcher.currentMediaItem?.mediaId })
        assertEquals(names, queueTitles())
        assertEquals(0, snackbars())

        // What plays next is what the screen shows.
        onMain { watcher.seekToNext() }
        compose.waitUntil(10_000) { onMain { watcher.currentMediaItem?.mediaId } == tracks[names.indexOf(expected2[1])].id }

        // Shuffle off: the queue order, without the moves made while shuffling.
        shuffle(false)
        assertEquals(names, shownTitles())
        screenshot("9-shuffle-off-again")
    }

    @Test
    fun moveUpAndDownForTalkBackFollowTheListShownInBothModes() {
        assertEquals("the current song cannot be moved", emptyList<String>(), actionLabels("Pista A"))
        assertEquals("the first upcoming song only goes down", listOf(text(R.string.action_move_down)), actionLabels("Pista B"))
        assertEquals("the last one only goes up", listOf(text(R.string.action_move_up)), actionLabels("Pista F"))
        accessibilityAction("Pista C", R.string.action_move_up)
        val expected = names.dropped(2, 1)
        compose.waitUntil(10_000) { queueTitles() == expected && shownTitles() == expected }

        shuffle(true)
        val before = shownTitles()
        accessibilityAction(before[2], R.string.action_move_down)
        val expected2 = before.dropped(2, 3)
        compose.waitUntil(10_000) { playTitles() == expected2 && shownTitles() == expected2 }
        accessibilityAction(expected2[5], R.string.action_move_up)
        val expected3 = expected2.dropped(5, 4)
        compose.waitUntil(10_000) { playTitles() == expected3 && shownTitles() == expected3 }
        assertEquals("the queue order is unchanged", expected, queueTitles())
        assertEquals(emptyList<String>(), actionLabels("Pista A"))
    }

    @Test
    fun removingWorksInBothModesAndTheCurrentSongIsProtected() {
        fun removeLabel(title: String) = context.getString(R.string.action_remove_from_queue, title)
        fun removeButtons(title: String) = compose.onAllNodesWithContentDescription(removeLabel(title)).fetchSemanticsNodes().size
        assertEquals("the current song has no remove button", 0, removeButtons("Pista A"))
        compose.onNodeWithContentDescription(removeLabel("Pista C")).performClick()
        val left = names - "Pista C"
        compose.waitUntil(10_000) { queueTitles() == left && shownTitles(left) == left }

        shuffle(true, present = left)
        assertEquals(0, removeButtons("Pista A"))
        val before = shownTitles(left)
        compose.onNodeWithContentDescription(removeLabel(before[3])).performClick()
        val left2 = left - before[3]
        compose.waitUntil(10_000) { queueTitles() == left2 && playTitles() == before - before[3] && shownTitles(left2) == playTitles() }
        assertEquals("A is still playing", tracks[0].id, onMain { watcher.currentMediaItem?.mediaId })

        shuffle(false, present = left2)
        assertEquals("removed songs do not come back", left2, shownTitles(left2))
        assertEquals(0, snackbars())
    }

    private companion object {
        const val TAG = "QueueDragUiTest"
    }
}
