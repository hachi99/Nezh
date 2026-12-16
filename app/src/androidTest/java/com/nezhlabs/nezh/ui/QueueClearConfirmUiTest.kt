package com.nezhlabs.nezh.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queue's «Limpiar»: it asks first; Cancel sends nothing, Confirm sends one clear of the
 * snapshot shown. Removing one song never asks. (What a clear does to the queue: QueueOperationsTest,
 * QueueInsertTest.)
 */
@RunWith(AndroidJUnit4::class)
class QueueClearConfirmUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val queue = QueueSnapshot.of("ABCD".map { QueueItem(id = "m$it", title = "Pista $it", artworkUri = null, entryId = "e$it") })
    private val calls = mutableListOf<String>()
    private val cleared = mutableListOf<QueueSnapshot>()

    private fun show() {
        compose.setContent {
            NezhTheme {
                QueueTab(
                    queue = queue,
                    currentIndex = 1,
                    trackInfo = { null },
                    actions = QueueActions(
                        onPlay = { calls += "play $it" },
                        onRemove = { _, index -> calls += "remove $index" },
                        onMove = { _, _, _ -> calls += "move" },
                        onClearUpcoming = { cleared += it },
                    ),
                )
            }
        }
        compose.waitForIdle()
    }

    private fun clearButton() = compose.onNode(hasText(uiText(R.string.action_clear_upcoming)) and hasClickAction() and hasAnyAncestor(hasScrollToIndexAction()))
    private fun dialogButton(label: Int) = compose.onNode(hasText(uiText(label)) and hasClickAction() and hasAnyAncestor(isDialog()))
    private fun dialogShown() = compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun clearAsksFirstAndCancelLeavesTheQueueAsItWas() {
        show()
        clearButton().performClick()
        compose.onNode(hasText(uiText(R.string.clear_upcoming_title))).assertExists()
        compose.onNode(hasText(uiText(R.string.clear_upcoming_message))).assertExists()
        assertEquals("nothing is cleared before confirming", emptyList<QueueSnapshot>(), cleared)

        dialogButton(R.string.action_cancel).performClick()
        compose.waitForIdle()
        assertTrue("the dialog closed", !dialogShown())
        assertEquals(emptyList<QueueSnapshot>(), cleared)
        assertEquals(emptyList<String>(), calls)
        "ABCD".forEach { compose.onNode(hasText("Pista $it")).assertExists() }
    }

    @Test
    fun confirmClearsTheUpcomingSongsOfTheQueueShownOnce() {
        show()
        clearButton().performClick()
        dialogButton(R.string.action_clear_upcoming).performClick()
        compose.waitForIdle()
        assertTrue(!dialogShown())
        assertEquals(1, cleared.size)
        assertSame("the snapshot the user saw", queue, cleared.single())
        assertEquals("no other queue action", emptyList<String>(), calls)
    }

    @Test
    fun backClosesTheDialogWithoutClearing() {
        show()
        clearButton().performClick()
        assertTrue(dialogShown())
        Espresso.pressBack() // to the dialog's own window, as the system Back
        compose.waitForIdle()
        assertTrue(!dialogShown())
        assertEquals(emptyList<QueueSnapshot>(), cleared)
    }

    @Test
    fun removingOneSongDoesNotAsk() {
        show()
        // «Pista C», the first upcoming song.
        compose.onNode(hasContentDescription(context.getString(R.string.action_remove_from_queue, "Pista C")) and hasClickAction()).performClick()
        compose.waitForIdle()
        assertTrue(!dialogShown())
        assertEquals(listOf("remove 2"), calls)
        assertEquals(emptyList<QueueSnapshot>(), cleared)
    }
}
