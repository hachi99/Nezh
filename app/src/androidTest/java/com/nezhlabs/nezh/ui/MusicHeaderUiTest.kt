package com.nezhlabs.nezh.ui

import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.geometry.Offset
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.FolderStatus
import com.nezhlabs.nezh.library.LibraryFolder
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.TitleOrder
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Música's header: the song count and «· Seleccionar» on one compact metadata row (no bar of its
 * own), and the selection mode it starts.
 */
@RunWith(AndroidJUnit4::class)
class MusicHeaderUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
    private val folder = FolderKey("t", "f")
    private val library = run {
        val tracks = (1..12).map { Track(id = "id$it", documentUri = "content://t/$it", title = "Song $it", relativePath = "f/$it.mp3", folder = folder) }
        val (sorted, sections) = TitleOrder.sort(tracks)
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, Uri.EMPTY, "f", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }
    private val added = mutableListOf<List<String>>()

    private fun show() {
        compose.setContent {
            NezhTheme {
                LibraryTab(
                    library = library,
                    currentMediaId = null,
                    onTrackClick = {},
                    onShuffleAll = {},
                    onPlayNext = {},
                    onAddToQueue = {},
                    onAddFolder = {},
                    onAddToPlaylist = { tracks -> added += tracks.map { it.title } },
                )
            }
        }
    }

    private fun count(n: Int) = resources.getQuantityString(R.plurals.library_track_count, n, n)
    private fun selected(n: Int) = resources.getQuantityString(R.plurals.selection_count, n, n)
    private fun select() = compose.onNodeWithText(uiText(R.string.action_select))

    @Test
    fun theCountTheDotAndSelectReadAsOneLineAtTheLeft() {
        show()
        val count = compose.onNodeWithText(count(12)).fetchSemanticsNode().boundsInRoot
        val action = select().fetchSemanticsNode().boundsInRoot
        val shuffle = compose.onNodeWithText(uiText(R.string.library_shuffle_all)).fetchSemanticsNode().boundsInRoot
        val density = compose.density.density

        assertTrue("same row", count.center.y in action.top..action.bottom)
        assertTrue("Select after the count", action.left > count.right)
        // "900 canciones · Seleccionar", together at the left: only the dot and a little space between.
        assertTrue("Select right after the count: ${(action.left - count.right) / density} dp", (action.left - count.right) / density <= 28f)
        // The old header (count and a button with its own padding) took 64 dp before the first row.
        assertTrue("the list starts right below: ${shuffle.top / density} dp", shuffle.top / density <= 40.5f)
    }

    /** The whole main screen, as the app shows it: title bar with «Now playing», Música, mini player, section bar. */
    private fun showMainScreen() {
        val playback = PlaybackUiState(
            connection = ConnectionStatus.CONNECTED,
            queue = QueueSnapshot.of(listOf(QueueItem("id1", "Song 1", entryId = "e1"))),
            currentIndex = 0, currentMediaId = "id1", currentTitle = "Song 1", showPlayButton = false,
        )
        compose.setContent { NezhTheme { PlayerScreen(playback = playback, library = library, actions = com.nezhlabs.nezh.ui.PlayerActions()) } }
        compose.waitForIdle()
    }

    private fun bounds(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
    private fun dp(px: Float) = px / compose.density.density

    @Test
    fun inTheMainScreenTheRowSitsRightUnderTheTitleAndAboveTheList() {
        showMainScreen()
        val title = compose.onNode(isHeading() and hasText(uiText(R.string.section_music))).fetchSemanticsNode().boundsInRoot
        val count = bounds(count(12))
        val action = bounds(uiText(R.string.action_select))
        val nowPlaying = bounds(uiText(R.string.action_now_playing))
        val shuffle = bounds(uiText(R.string.library_shuffle_all))
        assertTrue("below the title", count.top > title.bottom)
        assertTrue("right under it: ${dp(count.top - title.bottom)} dp", dp(count.top - title.bottom) <= 24f)
        assertTrue("one compact row: ${dp(action.height)} dp", dp(action.height) <= 40.5f)
        assertTrue("the list follows at once", dp(shuffle.top - action.bottom) in -0.5f..0.5f)
        assertTrue("Select under «Now playing», not on it", action.top >= nowPlaying.bottom)
    }

    @Test
    fun selectTakesTapsAWholeFingerAboveItsTextWithoutReachingNowPlaying() {
        showMainScreen()
        // 3 dp above its row (48 dp of touch area for a 40 dp row): still Select.
        compose.onNodeWithText(uiText(R.string.action_select)).performTouchInput { click(Offset(center.x, -3.dp.toPx())) }
        compose.onNodeWithText(selected(0)).assertExists()
        compose.onNodeWithText(uiText(R.string.queue_sheet_title)).assertDoesNotExist()

        // «Now playing», at the bottom of its own touch area: opens Now Playing, never Select.
        compose.onNodeWithContentDescription(uiText(R.string.action_cancel)).performClick()
        compose.onNodeWithText(uiText(R.string.action_now_playing)).performTouchInput { click(Offset(center.x, height - 1f)) }
        compose.waitForIdle()
        compose.onNodeWithText(selected(0)).assertDoesNotExist()
        compose.onNodeWithText(uiText(R.string.queue_sheet_title)).assertExists()
    }

    @Test
    fun selectingSelectsNothingByItselfAndTheMiniPlayerStaysWhereItWas() {
        showMainScreen()
        val pause = compose.onNodeWithContentDescription(uiText(R.string.action_pause))
        val before = pause.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText(uiText(R.string.action_select)).performClick()
        compose.onNodeWithText(selected(0)).assertExists()
        compose.onNodeWithText(uiText(R.string.action_add_to_playlist)).assertExists()
        assertEquals("nothing selected", 0, compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.On)).fetchSemanticsNodes().size)
        assertEquals("the mini player did not move", before, pause.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription(uiText(R.string.action_cancel)).performClick()
        compose.onNodeWithText(count(12)).assertExists()
        assertEquals(before, pause.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun selectIsAButtonAndTheDotIsOnlyVisual() {
        show()
        select().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals("the separator is not read out", 0, compose.onAllNodesWithText("·").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText("·", substring = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun selectStartsTheSelectionModeWhichShowsItsCountAndEndsWithCancel() {
        show()
        select().performClick()
        compose.onNodeWithText(selected(0)).assertExists()
        select().assertDoesNotExist()
        compose.onNodeWithText("Song 3").performClick()
        compose.onNodeWithText("Song 1").performClick()
        compose.onNodeWithText(selected(2)).assertExists()
        compose.onNodeWithText(uiText(R.string.action_add_to_playlist)).performClick()
        assertEquals(listOf(listOf("Song 1", "Song 3")), added)

        // Adding ended the mode: the header is back.
        compose.onNodeWithText(count(12)).assertExists()
        select().performClick()
        compose.onNodeWithContentDescription(uiText(R.string.action_cancel)).performClick()
        compose.onNodeWithText(count(12)).assertExists()
        select().assertExists()
    }
}
