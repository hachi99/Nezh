package com.hachicorp.nezh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The identity block of an album's page: its data, read only, scrolling with the songs under a bar that stays. */
@RunWith(AndroidJUnit4::class)
class DetailHeaderUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = FolderKey("p", "Music")
    private fun track(title: String, album: String, year: Int? = null) = Track(
        id = "id-$title", documentUri = "content://p/$title", title = title, relativePath = "Music/$title.mp3", folder = folder,
        artist = "Queen", album = album, year = year,
    )

    /** "Long" has enough songs to scroll the header away. */
    private val library = TitleOrder.sort(
        List(30) { track("Song %02d".format(it), "Long", 1980) } + track("Alone", "Short"),
    ).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }

    private val played = mutableListOf<String>()
    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun showAlbum(name: String) {
        compose.setContent {
            NezhTheme {
                PlayerScreen(
                    playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED),
                    library = library,
                    actions = PlayerActions(
                        onPlayTracks = { tracks, i -> played += tracks[i].title },
                        onShuffleTracks = { played += "shuffle ${it.size}" },
                    ),
                    sections = SectionSettings(SectionLayout.Default),
                )
            }
        }
        compose.onNode(hasText(uiText(R.string.section_albums)) and isTab).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(name)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(name).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(uiText(R.string.collection_shuffle_all))).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun songs(n: Int) = compose.activity.resources.getQuantityString(R.plurals.library_track_count, n, n)
    private fun back() = compose.onNode(hasContentDescription(uiText(R.string.action_back)))

    @Test
    fun anAlbumShowsItsTitleArtistAndDataReadOnly() {
        showAlbum("Long")
        compose.onNodeWithText("Long").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("Queen").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("1980 · ${songs(30)}").assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.action_select)).assertIsDisplayed()
        assertEquals("nothing played by opening it", emptyList<String>(), played)
    }

    /** The header shows the album's cover; its songs' rows have none, so their text starts at the edge. */
    @Test
    fun anAlbumsSongsHaveNoCover() {
        showAlbum("Long")
        val title = compose.onNodeWithText("Song 00", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(16f, with(compose.density) { title.left.toDp().value }, 0.5f)
    }

    @Test
    fun anAlbumWithoutYearShowsOnlyItsSongCount() {
        showAlbum("Short")
        compose.onNodeWithText(songs(1)).assertIsDisplayed()
    }

    @Test
    fun theHeaderScrollsWithTheSongsAndTheBarStays() {
        showAlbum("Long")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(31)
        compose.waitForIdle()
        assertTrue("the header scrolled away", compose.onAllNodes(hasText("1980 · ${songs(30)}")).fetchSemanticsNodes().isEmpty())
        back().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.action_select)).assertIsDisplayed()
        // Still the same page: Shuffle and songs keep working.
        compose.onNodeWithText("Song 29").performClick()
        assertEquals(listOf("Song 29"), played)
    }

    /** Twice the font size on a narrow screen: the cover keeps its minimum and the text stays beside it. */
    @Test
    fun largeFontsOnANarrowScreenKeepTheLayout() {
        compose.setContent {
            NezhTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(280.dp)) {
                        DetailHeader("A very long album title that cannot fit", secondary = "An artist with a long name", metadata = "1975 · 12 songs") { side ->
                            Box(Modifier.size(side).testTag("cover"))
                        }
                    }
                }
            }
        }
        val cover = compose.onNodeWithTag("cover").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("A very long album title that cannot fit").fetchSemanticsNode().boundsInRoot
        assertEquals(112f, with(compose.density) { cover.width.toDp().value }, 0.5f)
        assertTrue("the text is beside the cover, not over it", title.left >= cover.right)
        assertTrue("the text stays inside the screen", title.right <= with(compose.density) { 280.dp.toPx() } + 0.5f)
    }

    @Test
    fun aWideScreenCapsTheCover() {
        compose.setContent {
            NezhTheme {
                // requiredWidth: wider than the emulator's screen, as a tablet or landscape would be.
                Box(Modifier.requiredWidth(900.dp)) {
                    DetailHeader("Title", secondary = null, metadata = null) { side -> Box(Modifier.size(side).testTag("cover")) }
                }
            }
        }
        val cover = compose.onNodeWithTag("cover").fetchSemanticsNode().boundsInRoot
        assertEquals(160f, with(compose.density) { cover.width.toDp().value }, 0.5f)
    }
}
