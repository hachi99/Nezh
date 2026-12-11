package com.nezhlabs.nezh.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.playback.SleepTimer
import com.nezhlabs.nezh.playback.SleepTimerChoice
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The sleep timer from Now Playing's ⋮ menu, and its dialog: nothing changes until «Accept». The
 * queue no longer has a button of its own.
 */
@RunWith(AndroidJUnit4::class)
class SleepTimerUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
    private val queue = QueueSnapshot.of((1..3).map { QueueItem("id$it", "Song $it", entryId = "e$it") })
    private val sent = mutableListOf<SleepTimerChoice?>()
    private var timer by mutableStateOf<SleepTimer?>(null)

    private fun show(initial: SleepTimer? = null) {
        timer = initial
        compose.setContent {
            NezhTheme {
                NowPlayingScreen(
                    playback = PlaybackUiState(
                        connection = ConnectionStatus.CONNECTED,
                        queue = queue,
                        currentIndex = 0,
                        currentMediaId = "id1",
                        currentTitle = "Song 1",
                        sleepTimer = timer,
                    ),
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(onSetSleepTimer = { sent += it }),
                    support = NowPlayingSupport(),
                    onClose = {},
                )
            }
        }
    }

    private fun minutes(n: Int) = resources.getQuantityString(R.plurals.sleep_timer_minutes, n, n)

    private fun menu() {
        compose.onNodeWithContentDescription(uiText(R.string.now_playing_options)).performClick()
        compose.waitForIdle()
    }

    private fun timerOption() = compose.onNode(hasText(uiText(R.string.sleep_timer)) and hasClickAction())

    /** The dialog opens once the menu has slid away. */
    private fun waitForDialog() = compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() }

    private fun open() {
        menu()
        timerOption().performClick()
        waitForDialog()
    }

    private fun accept() = compose.onNodeWithText(uiText(R.string.action_accept))

    @Test
    fun theDialogOffersTheFiveOptionsWithNothingChosenAndCancelChangesNothing() {
        show()
        open()
        compose.onNode(isDialog()).assertIsDisplayed()
        listOf(15, 30, 45, 60).forEach { compose.onNodeWithText(minutes(it)).assertIsDisplayed() }
        compose.onNodeWithText(uiText(R.string.sleep_timer_end_of_song)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.sleep_timer_turn_off)).assertDoesNotExist()
        accept().assertIsNotEnabled()

        compose.onNodeWithText(minutes(30)).performClick()
        compose.onNodeWithText(uiText(R.string.action_cancel)).performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals("nothing sent", emptyList<SleepTimerChoice?>(), sent)
    }

    @Test
    fun acceptSendsTheChosenOption() {
        show()
        open()
        compose.onNodeWithText(minutes(45)).performClick()
        accept().assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).assertDoesNotExist()

        open()
        compose.onNodeWithText(uiText(R.string.sleep_timer_end_of_song)).performClick()
        accept().performClick()
        assertEquals(listOf(SleepTimerChoice.After(45 * 60_000L), SleepTimerChoice.EndOfSong), sent)
    }

    @Test
    fun anActiveTimerShowsTheTimeLeftAndCanBeReplacedOrTurnedOff() {
        show(SleepTimer.At(SystemClock.elapsedRealtime() + 12 * 60_000L + 58_500))
        menu()
        // The menu says it is on, and what it will do, before the dialog is opened.
        timerOption().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, uiText(R.string.sleep_timer_on)))
        compose.onNodeWithText(uiText(R.string.sleep_timer_pauses_in, "12:5"), substring = true).assertExists()
        timerOption().performClick()
        waitForDialog()
        compose.onNodeWithText(uiText(R.string.sleep_timer_pauses_in, "12:5"), substring = true, useUnmergedTree = true).assertExists()

        compose.onNodeWithText(minutes(15)).performClick()
        accept().performClick()
        open()
        compose.onNodeWithText(uiText(R.string.sleep_timer_turn_off)).performClick()
        accept().performClick()
        assertEquals(listOf(SleepTimerChoice.After(15 * 60_000L), null), sent)
    }

    @Test
    fun theQueueHasNoTimerButtonAnyMore() {
        show()
        compose.onNodeWithText(uiText(R.string.queue_now_playing)).assertExists()
        compose.onNodeWithContentDescription(uiText(R.string.sleep_timer)).assertDoesNotExist()
        compose.onNode(hasText(uiText(R.string.sleep_timer))).assertDoesNotExist()
    }

    @Test
    fun anEndOfSongTimerSaysSo() {
        show(SleepTimer.EndOfSong)
        open()
        compose.onNodeWithText(uiText(R.string.sleep_timer_pauses_at_end)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.action_cancel)).performClick()
        assertEquals(emptyList<SleepTimerChoice?>(), sent)
    }

    @Test
    fun aTimerEndingWhileTheDialogIsOpenTakesTheTurnOffOptionAway() {
        show(SleepTimer.EndOfSong)
        open()
        compose.onNodeWithText(uiText(R.string.sleep_timer_turn_off)).performClick()
        accept().assertIsEnabled()
        timer = null
        compose.waitForIdle()
        compose.onNodeWithText(uiText(R.string.sleep_timer_turn_off)).assertDoesNotExist()
        accept().assertIsNotEnabled()
    }
}
