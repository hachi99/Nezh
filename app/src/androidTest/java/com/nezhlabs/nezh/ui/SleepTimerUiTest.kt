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
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.playback.SleepTimer
import com.nezhlabs.nezh.playback.SleepTimerChoice
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The queue's sleep timer button and its dialog: nothing changes until «Accept». */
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
                QueueTab(
                    queue = queue,
                    currentIndex = 0,
                    trackInfo = { null },
                    actions = QueueActions(onSetSleepTimer = { sent += it }),
                    sleepTimer = timer,
                )
            }
        }
    }

    private fun minutes(n: Int) = resources.getQuantityString(R.plurals.sleep_timer_minutes, n, n)

    private fun open() {
        compose.onNodeWithContentDescription(uiText(R.string.sleep_timer)).performClick()
        compose.waitForIdle()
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
        show(SleepTimer.At(SystemClock.elapsedRealtime() + 12 * 60_000L + 30_500))
        compose.onNodeWithContentDescription(uiText(R.string.sleep_timer))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, uiText(R.string.sleep_timer_on)))
        open()
        compose.onNodeWithText(uiText(R.string.sleep_timer_pauses_in, "12:3"), substring = true, useUnmergedTree = true).assertExists()

        compose.onNodeWithText(minutes(15)).performClick()
        accept().performClick()
        open()
        compose.onNodeWithText(uiText(R.string.sleep_timer_turn_off)).performClick()
        accept().performClick()
        assertEquals(listOf(SleepTimerChoice.After(15 * 60_000L), null), sent)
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
