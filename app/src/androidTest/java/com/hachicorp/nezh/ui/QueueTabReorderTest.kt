package com.hachicorp.nezh.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.playback.QueueItem
import com.hachicorp.nezh.playback.QueueSnapshot
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queue list on its own: reordering is offered (handle, gesture, TalkBack actions) only while no
 * shuffle change is on its way, and a move is reported in positions of the list shown.
 */
@RunWith(AndroidJUnit4::class)
class QueueTabReorderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val queue = QueueSnapshot.of("ABCDE".map { QueueItem(id = "m$it", title = "Pista $it", artworkUri = null, entryId = "e$it") })
    private val moves = ArrayList<Pair<Int, Int>>()
    private var shuffleChanging by mutableStateOf(false)

    private fun show() {
        compose.setContent {
            NezhTheme {
                QueueTab(
                    queue = queue,
                    currentIndex = 0,
                    trackInfo = { null },
                    actions = QueueActions(onMove = { _, from, to -> moves += from to to }),
                    shuffleChanging = shuffleChanging,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun row(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(hasScrollToIndexAction()))
    private fun handles() = compose.onAllNodesWithContentDescription(context.getString(R.string.action_reorder)).fetchSemanticsNodes().size
    private fun actionLabels(title: String) =
        row(title).fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.map { it.label }

    /**
     * A finger's long press on the row titled [title], moved by [rows] rows; [beforeRelease] runs right
     * before lifting it. The MotionEvents go to the window as a finger's do, without waiting for Compose
     * to be idle in between: while an item is held the list asks for every frame (edge scrolling).
     */
    private fun drag(title: String, rows: Float, beforeRelease: () -> Unit = {}) {
        val start = row(title).fetchSemanticsNode().boundsInWindow.center
        val rowPx = with(compose.density) { TrackRowHeight.toPx() }
        val decor = compose.activity.window.decorView
        val downTime = SystemClock.uptimeMillis()
        fun event(action: Int, y: Float) {
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, start.x, y, 0)
            decor.dispatchTouchEvent(e)
            e.recycle()
        }
        instrumentation.runOnMainSync { event(MotionEvent.ACTION_DOWN, start.y) }
        compose.mainClock.advanceTimeBy(ViewConfiguration.getLongPressTimeout() + 200L)
        for (i in 1..10) {
            instrumentation.runOnMainSync { event(MotionEvent.ACTION_MOVE, start.y + rows * rowPx * i / 10) }
            compose.mainClock.advanceTimeBy(16)
        }
        instrumentation.runOnMainSync { beforeRelease() }
        compose.mainClock.advanceTimeBy(16)
        instrumentation.runOnMainSync { event(MotionEvent.ACTION_UP, start.y + rows * rowPx) }
        compose.waitForIdle()
    }

    @Test
    fun whileAShuffleChangeIsOnItsWayThereIsNoHandleNoActionAndNoDrag() {
        shuffleChanging = true
        show()
        assertEquals(0, handles())
        assertEquals(emptyList<String>(), actionLabels("Pista C"))
        drag("Pista D", rows = -2f)
        assertEquals("nothing sent", emptyList<Pair<Int, Int>>(), moves)

        // The change arrived: reordering is offered again.
        shuffleChanging = false
        compose.waitForIdle()
        assertEquals("one handle per upcoming song", 4, handles())
        drag("Pista D", rows = -2f)
        assertEquals(listOf(3 to 1), moves)
    }

    @Test
    fun aDragInProgressIsDroppedWhenAShuffleChangeStarts() {
        show()
        drag("Pista E", rows = -3f) { shuffleChanging = true }
        assertEquals("nothing sent", emptyList<Pair<Int, Int>>(), moves)
        assertEquals(0, handles())
    }

    @Test
    fun talkBackMovesArePositionsInTheList() {
        show()
        val up = context.getString(R.string.action_move_up)
        val down = context.getString(R.string.action_move_down)
        assertEquals(emptyList<String>(), actionLabels("Pista A"))
        assertEquals(listOf(down), actionLabels("Pista B"))
        assertEquals(listOf(up, down), actionLabels("Pista C"))
        assertEquals(listOf(up), actionLabels("Pista E"))
        val moveCUp = row("Pista C").fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == up }
        val moveBDown = row("Pista B").fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == down }
        compose.runOnIdle {
            moveCUp.action()
            moveBDown.action()
        }
        assertEquals(listOf(2 to 1, 1 to 2), moves)
    }
}
