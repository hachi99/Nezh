package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.playback.QueueItem
import com.hachicorp.nezh.playback.QueueSnapshot
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * While the player is (re)connecting, the last known state stays shown (the mini player, Now
 * Playing) and nothing can be sent to the player; the real state takes over once connected.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackReconnectionUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** What a new connection shows before connecting: the last state another one saw. */
    private val provisional = PlaybackUiState(
        connection = ConnectionStatus.CONNECTING,
        queue = QueueSnapshot.of(listOf(QueueItem("q1", "Primera de la cola"), QueueItem("q2", "Segunda de la cola"))),
        currentIndex = 0, currentMediaId = "q1", currentTitle = "Tema en curso", currentArtist = "Artista",
        showPlayButton = false, canSkipToNext = true, canSkipToPreviousTrack = true,
    )
    private var playback by mutableStateOf(provisional)
    private val calls = mutableListOf<String>()
    private val actions = PlayerActions(
        onPlayPause = { calls += "playPause" },
        onNext = { calls += "next" },
        onPrevious = { calls += "previous" },
        onNextTrack = { calls += "nextTrack" },
        onToggleShuffle = { calls += "shuffle" },
        onCycleRepeat = { calls += "repeat" },
    )

    private fun show() {
        compose.setContent {
            NezhTheme {
                PlayerScreen(
                    playback = playback,
                    library = LibraryState(loaded = true),
                    actions = actions,
                    nowPlayingSupport = NowPlayingSupport(currentDocument = { Uri.parse("content://t/doc") }),
                )
            }
        }
        compose.waitForIdle()
    }

    private fun control(description: Int) = compose.onNodeWithContentDescription(uiText(description))
    private val transport = listOf(R.string.action_previous, R.string.action_pause, R.string.action_next)

    @Test
    fun reconnectingTheMiniPlayerShowsTheLastSongAndItsControlsWait() {
        show()
        compose.onNodeWithText("Tema en curso").assertIsDisplayed()
        transport.forEach { control(it).assertIsDisplayed().assertIsNotEnabled() }

        playback = provisional.copy(connection = ConnectionStatus.CONNECTED)
        compose.waitForIdle()
        transport.forEach { control(it).assertIsEnabled() }
        control(R.string.action_pause).performClick()
        assertEquals(listOf("playPause"), calls)
    }

    @Test
    fun reconnectingNowPlayingShowsTheLastSongAndSendsNothing() {
        show()
        compose.onNodeWithText(uiText(R.string.action_now_playing)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Tema en curso").assertIsDisplayed()
        (transport + listOf(R.string.action_shuffle, R.string.action_repeat)).forEach { control(it).assertIsNotEnabled() }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions) and androidx.compose.ui.test.hasContentDescription(uiText(R.string.lyrics_show)))
            .performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals("nothing reached the player", emptyList<String>(), calls)

        // The real state takes over: the controls work.
        playback = provisional.copy(connection = ConnectionStatus.CONNECTED, currentTitle = "Tema real")
        compose.waitForIdle()
        compose.onNodeWithText("Tema real").assertIsDisplayed()
        control(R.string.action_pause).assertIsEnabled().performClick()
        assertEquals(listOf("playPause"), calls)
    }

    /** A service that cannot be reached is not "reconnecting": no mini player, as before. */
    @Test
    fun anUnavailableServiceShowsNoMiniPlayer() {
        playback = provisional.copy(connection = ConnectionStatus.UNAVAILABLE)
        show()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(uiText(R.string.action_pause))).fetchSemanticsNodes().size)
        compose.onNodeWithText(uiText(R.string.service_unavailable)).assertIsDisplayed()
    }
}
