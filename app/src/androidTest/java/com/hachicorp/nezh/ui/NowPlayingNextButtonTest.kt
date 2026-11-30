package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Now Playing's "next" button follows [PlaybackUiState.canSkipToNext]: disabled (and inert) when there is nowhere to go. */
@RunWith(AndroidJUnit4::class)
class NowPlayingNextButtonTest {

    @get:Rule
    val compose = createComposeRule()

    private val next = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.action_next)
    private var nextTaps = 0
    private var playback by mutableStateOf(
        PlaybackUiState(connection = ConnectionStatus.CONNECTED, currentIndex = 0, currentMediaId = "m", currentTitle = "Título"),
    )

    private fun show() {
        compose.setContent {
            NezhTheme {
                NowPlayingScreen(
                    playback = playback,
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(onNext = { nextTaps++ }),
                    support = NowPlayingSupport(currentDocument = { Uri.parse("content://t/doc") }, loadLyrics = { null }),
                    onClose = {},
                )
            }
        }
    }

    @Test
    fun withNowhereToGoNextIsDisabledAndInert() {
        playback = playback.copy(canSkipToNext = false)
        show()
        compose.onNodeWithContentDescription(next).assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertEquals(0, nextTaps)
    }

    @Test
    fun nextFollowsTheAvailabilityAsItChanges() {
        playback = playback.copy(canSkipToNext = true)
        show()
        compose.onNodeWithContentDescription(next).assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(1, nextTaps)
        playback = playback.copy(canSkipToNext = false)
        compose.onNodeWithContentDescription(next).assertIsNotEnabled()
        playback = playback.copy(canSkipToNext = true)
        compose.onNodeWithContentDescription(next).assertIsEnabled()
    }

    @Test
    fun withoutATrackNextIsDisabledEvenIfTheStateSaysOtherwise() {
        playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED, canSkipToNext = true)
        show()
        compose.onNodeWithContentDescription(next).assertIsNotEnabled()
    }
}
