package com.nezhlabs.nezh.ui

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D8 (P-D8-2): «the connection to the Cast device was lost» is one snackbar per involuntary end,
 * shown when the state carries it; no longer a line in the library's messages (Now Playing hid it).
 */
@RunWith(AndroidJUnit4::class)
class CastReceiverNoticeUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val notice = uiText(R.string.cast_receiver_may_play_on)

    @Test
    fun oneSnackbarPerEndNotRepeatedByOtherChanges() {
        var mayPlayOn by mutableStateOf(false)
        var unrelated by mutableIntStateOf(0)
        var shown = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NezhTheme {
                val snackbars = remember { SnackbarHostState() }
                // Counts each snackbar shown (a new data object per showSnackbar).
                val current = snackbars.currentSnackbarData
                androidx.compose.runtime.LaunchedEffect(current) { if (current != null) shown++ }
                unrelated.let { CastReceiverNotice(mayPlayOn, snackbars) }
                SnackbarHost(snackbars)
            }
        }
        // The clock is driven by hand (the snackbar would time out otherwise): frames go on advanceTimeBy.
        compose.mainClock.advanceTimeBy(500)
        compose.onAllNodesWithText(notice).assertCountEquals(0)

        mayPlayOn = true
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText(notice).assertIsDisplayed()
        // Other state changes (a new position, a recomposition) do not show it again.
        repeat(3) { unrelated++; compose.mainClock.advanceTimeBy(500) }
        assertEquals("shown once", 1, shown)

        // The user acts: the flag is cleared; the snackbar goes by itself (long duration).
        mayPlayOn = false
        compose.mainClock.advanceTimeBy(11_000)
        compose.onAllNodesWithText(notice).assertCountEquals(0)

        // A new involuntary end: shown again, once.
        mayPlayOn = true
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText(notice).assertIsDisplayed()
        assertEquals(2, shown)
    }

    @Test
    fun theLibraryMessagesNoLongerCarryIt() {
        compose.setContent {
            NezhTheme {
                PlayerScreen(
                    playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED, castReceiverMayPlayOn = true),
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(),
                )
            }
        }
        compose.onAllNodesWithText(notice).assertCountEquals(0)
    }
}
