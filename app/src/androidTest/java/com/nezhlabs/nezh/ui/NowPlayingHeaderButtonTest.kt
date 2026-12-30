package com.nezhlabs.nezh.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Now Playing's optional header button (UI step 1): placed before the options; absent when not given (Release). */
@RunWith(AndroidJUnit4::class)
class NowPlayingHeaderButtonTest {

    @get:Rule
    val compose = createComposeRule()

    private val playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED, currentIndex = 0, currentMediaId = "m", currentTitle = "Título")

    private fun show(slot: (@androidx.compose.runtime.Composable (PlaybackUiState) -> Unit)?) {
        compose.setContent {
            NezhTheme {
                NowPlayingScreen(
                    playback = playback,
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(),
                    support = NowPlayingSupport(currentDocument = { Uri.parse("content://t/doc") }, loadLyrics = { null }),
                    onClose = {},
                    castButton = slot,
                )
            }
        }
    }

    @Test
    fun theGivenButtonSitsJustBeforeTheOptions() {
        show { _ -> Box(Modifier.size(48.dp).testTag(SLOT)) }
        compose.onNodeWithTag(SLOT).assertIsDisplayed()
        val slot = compose.onNodeWithTag(SLOT).getUnclippedBoundsInRoot()
        val options = compose.onNodeWithContentDescription(uiText(R.string.now_playing_options)).getUnclippedBoundsInRoot()
        assertTrue("left of the options: $slot / $options", slot.right <= options.left)
        assertTrue("in the header row", slot.top < options.bottom && options.top < slot.bottom)
    }

    @Test
    fun withoutAButtonTheHeaderIsAsBefore() {
        show(null)
        compose.onAllNodesWithTag(SLOT).assertCountEquals(0)
        compose.onNodeWithContentDescription(uiText(R.string.now_playing_options)).assertIsDisplayed()
    }

    /** Finding 6 (2026-12-21): the Cast button does not push the title off the centre. */
    @Test
    fun theTitleStaysCentredWithOrWithoutTheButton() {
        var withButton by androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            NezhTheme {
                NowPlayingScreen(
                    playback = playback,
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(),
                    support = NowPlayingSupport(currentDocument = { Uri.parse("content://t/doc") }, loadLyrics = { null }),
                    onClose = {},
                    castButton = if (withButton) { _ -> Box(Modifier.size(48.dp).testTag(SLOT)) } else null,
                )
            }
        }
        val title = uiText(R.string.now_playing_title)
        val rootWidth = compose.onRoot().getUnclippedBoundsInRoot().width
        listOf(true, false).forEach { button ->
            withButton = button
            compose.waitForIdle()
            val bounds = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
            val centre = (bounds.left + bounds.right) / 2
            assertEquals("title centred (button=$button)", (rootWidth / 2).value, centre.value, 1f)
        }
    }

    private companion object {
        const val SLOT = "castSlot"
    }
}
