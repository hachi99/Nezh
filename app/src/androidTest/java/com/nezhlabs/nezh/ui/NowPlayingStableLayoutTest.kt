package com.nezhlabs.nezh.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A song without an artist or album tag keeps the same layout as a fully tagged one: Now Playing's
 * controls and the mini player's title stay where they are when the song changes.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingStableLayoutTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun playing(title: String, artist: String?, album: String?) = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED,
        queue = QueueSnapshot.of(listOf(QueueItem("m-$title", title, entryId = "e-$title"))),
        currentIndex = 0, currentMediaId = "m-$title", currentTitle = title, currentArtist = artist, currentAlbum = album,
        showPlayButton = false,
    )

    private val tagged = playing("Completa", "Artista", "Álbum")
    private var playback by mutableStateOf(tagged)

    private fun show() {
        compose.setContent { NezhTheme { PlayerScreen(playback = playback, library = LibraryState(loaded = true), actions = PlayerActions()) } }
        compose.waitForIdle()
    }

    private fun top(title: String): Dp = compose.onAllNodesWithText(title)[0].getUnclippedBoundsInRoot().top
    private fun pauseTop(): Dp = compose.onNode(hasContentDescription(uiText(R.string.action_pause)) and hasClickAction()).getUnclippedBoundsInRoot().top

    private val longTitle = "Una canción con un título tan largo que necesita dos líneas completas en la pantalla de reproducción"

    /** Every combination: one- or two-line title, with or without artist, with or without album. */
    private val combinations = listOf("Corta", longTitle).flatMap { title ->
        listOf("Artista", null).flatMap { artist -> listOf("Álbum", null).map { album -> playing(title, artist, album) } }
    }

    @Test
    fun theMiniPlayersTitleDoesNotMoveWithoutArtistOrAlbum() {
        show()
        val before = top("Completa")
        for (other in combinations) {
            compose.runOnIdle { playback = other }
            compose.waitForIdle()
            assertEquals("${other.currentTitle} / ${other.currentArtist} / ${other.currentAlbum}", before, top(other.currentTitle!!))
        }
    }

    @Test
    fun nowPlayingsControlsDoNotMoveWithAnyCombinationOfLongTitleAndMissingTags() {
        show()
        compose.onNode(hasText(uiText(R.string.action_now_playing)) and hasClickAction()).performClick()
        compose.waitForIdle()
        val before = pauseTop()
        for (other in combinations + tagged) {
            compose.runOnIdle { playback = other }
            compose.waitForIdle()
            assertEquals("${other.currentTitle} / ${other.currentArtist} / ${other.currentAlbum}", before, pauseTop())
        }
        // The long title really takes two lines here (else this test would prove nothing for it).
        compose.runOnIdle { playback = playing(longTitle, "Artista", "Álbum") }
        compose.waitForIdle()
        val long = compose.onAllNodesWithText(longTitle, useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.size.height }
        compose.runOnIdle { playback = playing("Corta", "Artista", "Álbum") }
        compose.waitForIdle()
        val short = compose.onAllNodesWithText("Corta", useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.size.height }
        assertTrue("two lines: $long vs $short", long > short * 1.5f)
    }
}
