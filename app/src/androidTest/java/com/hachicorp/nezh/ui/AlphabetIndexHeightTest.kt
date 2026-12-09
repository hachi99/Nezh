package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackSection
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The alphabet index where height is short: shown only where its letters are legible (by the
 * height available, not the orientation), and where it is not, gone entirely; the list keeps its
 * width, its scrolling and its position.
 */
@RunWith(AndroidJUnit4::class)
class AlphabetIndexHeightTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folderKey = FolderKey("t", "f")
    private val tracks = listOf("Alba", "Canción", "Mar").flatMap { word ->
        (1..10).map { n -> "$word %02d".format(n) }
    }.mapIndexed { i, title -> Track(id = "id-$i", documentUri = "content://t/$i", title = title, relativePath = "f/$i.mp3", folder = folderKey) }
    private val library = LibraryState(
        loaded = true,
        folders = listOf(LibraryFolder(folderKey, Uri.parse("content://t/tree/f"), "Mi música", FolderStatus.READY, tracks.size)),
        tracks = tracks,
        sections = listOf(TrackSection("A", 0, 10), TrackSection("C", 10, 10), TrackSection("M", 20, 10)),
    )
    private val clicked = mutableListOf<Int>()
    private val listState = LazyListState()
    private var size by mutableStateOf(DpSize(400.dp, 600.dp))

    private fun showSongs(start: DpSize) {
        size = start
        compose.setContent {
            NezhTheme {
                Box(Modifier.requiredSize(size).testTag("area")) {
                    LibrarySongList(
                        library = library,
                        currentMediaId = null,
                        onTrackClick = { clicked += it },
                        onShuffleAll = {},
                        onPlayNext = {},
                        onAddToQueue = {},
                        listState = listState,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun letter(label: String) = compose.onNodeWithContentDescription(uiText(R.string.index_jump_to, label))
    private fun indexShown() = compose.onAllNodes(hasContentDescription(uiText(R.string.index_jump_to, "A"))).fetchSemanticsNodes().isNotEmpty()

    /** Portrait: room for legible letters; a letter still jumps to its group. */
    @Test
    fun aTallListShowsTheIndexAndALetterJumpsToItsGroup() {
        showSongs(DpSize(400.dp, 600.dp))
        letter("C").assertIsDisplayed().performClick()
        compose.waitForIdle()
        // Shuffle row, [A] + 10: C's header is item 12.
        assertEquals(12, listState.firstVisibleItemIndex)
    }

    /**
     * Landscape-shaped, short: no index, and its edge belongs to the rows. A tap where the index
     * was plays that row's song; the list still scrolls to its end.
     */
    @Test
    fun aShortListHasNoIndexAndItsRowsReachTheEdge() {
        showSongs(DpSize(700.dp, 220.dp))
        assertTrue("no index", !indexShown())
        val area = compose.onNodeWithTag("area").getUnclippedBoundsInRoot()
        val row = compose.onNodeWithText("Alba 01").getUnclippedBoundsInRoot()
        assertTrue("the row spans the list: ${row.right} / ${area.right}", row.right >= area.right - 1.dp)
        // Where the index's letters were: the row's own right edge.
        compose.onNodeWithTag("area").performTouchInput {
            click(Offset(width - 6.dp.toPx(), ((row.top + row.bottom) / 2 - area.top).toPx()))
        }
        assertEquals(listOf(0), clicked)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(33) // the last song
        compose.onNodeWithText("Mar 10").assertIsDisplayed()
    }

    /** The decision is the height, not the shape: wide and tall enough shows it; narrow and short does not. */
    @Test
    fun theHeightDecidesNotTheOrientation() {
        showSongs(DpSize(700.dp, 420.dp))
        assertTrue("landscape-shaped, tall enough", indexShown())
        size = DpSize(300.dp, 320.dp)
        compose.waitForIdle()
        assertTrue("portrait-shaped, too short", !indexShown())
    }

    /** Gaining height brings it back, losing it takes it away; the list stays where it was. */
    @Test
    fun theIndexComesAndGoesWithTheHeightAndTheListKeepsItsPlace() {
        showSongs(DpSize(400.dp, 220.dp))
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        compose.waitForIdle()
        val position = listState.firstVisibleItemIndex
        size = DpSize(400.dp, 600.dp)
        compose.waitForIdle()
        assertTrue("back with room", indexShown())
        assertEquals(position, listState.firstVisibleItemIndex)
        letter("A").performClick()
        compose.waitForIdle()
        assertEquals(1, listState.firstVisibleItemIndex)
        size = DpSize(400.dp, 220.dp)
        compose.waitForIdle()
        assertTrue("gone again", !indexShown())
        assertEquals(1, listState.firstVisibleItemIndex)
    }

    // --- The collections: Artistas, Géneros (names) and Álbumes ---------------------------------

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun showSections(start: DpSize) {
        size = start
        compose.setContent {
            NezhTheme {
                Box(Modifier.requiredSize(size)) {
                    PlayerScreen(
                        playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED),
                        library = library,
                        actions = PlayerActions(),
                        sections = SectionSettings(SectionLayout.Default.withVisible(Section.GENRES, true)),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun theCollectionsShowTheIndexOnlyWithRoomForIt() {
        showSections(DpSize(400.dp, 650.dp))
        for (section in listOf(R.string.section_artists, R.string.section_albums, R.string.section_genres)) {
            size = DpSize(400.dp, 650.dp)
            compose.onNode(hasText(uiText(section)) and isTab).performClick()
            compose.waitUntil(5_000) { indexShown() }
            size = DpSize(400.dp, 380.dp)
            compose.waitForIdle()
            assertTrue("${uiText(section)}: no index when short", !indexShown())
        }
    }
}
