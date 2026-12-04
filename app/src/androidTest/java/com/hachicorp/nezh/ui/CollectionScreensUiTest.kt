package com.hachicorp.nezh.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.hachicorp.nezh.playback.QueueItem
import com.hachicorp.nezh.playback.QueueSnapshot
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Artistas, Álbumes and Géneros: lists, pages, Back, the album's context, and what a tap plays. */
@RunWith(AndroidJUnit4::class)
class CollectionScreensUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = FolderKey("p", "Music")
    private var n = 0
    private fun track(title: String, artist: String?, album: String?, year: Int? = null, genre: String? = null, albumArtist: String? = null) = Track(
        id = "id-${n++}", documentUri = "content://p/$title", title = title, relativePath = "Music/$title.mp3", folder = folder,
        fileTitle = title, artist = artist, album = album, year = year, genre = genre, albumArtist = albumArtist,
    )

    private val library = TitleOrder.sort(
        listOf(
            track("Bohemian Rhapsody", "Queen", "A Night at the Opera", 1975, "Rock"),
            track("Love of My Life", "Queen", "A Night at the Opera", 1975, "Rock"),
            track("Innuendo", "Queen", "Innuendo", 1991, "Rock"),
            track("We Will Rock You", "Queen", "Greatest Hits", 1981, "Rock"),
            track("Dancing Queen", "ABBA", "Greatest Hits", 1976, "Pop"),
            track("Under Pressure", "Queen", "Now 50", genre = "Pop", albumArtist = "Various Artists"),
            track("Hips Don't Lie", "Shakira", "Now 50", genre = "Pop", albumArtist = "Various Artists"),
            track("Demo", null, null),
        )
    ).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }

    private val played = mutableListOf<Pair<List<String>, Int>>()
    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun show(playback: PlaybackUiState = PlaybackUiState(connection = ConnectionStatus.CONNECTED)) {
        compose.setContent {
            NezhTheme {
                PlayerScreen(
                    playback = playback,
                    library = library,
                    actions = PlayerActions(onPlayTracks = { tracks, index -> played += tracks.map { it.title } to index }),
                    sections = SectionSettings(SectionLayout.Default.withVisible(Section.GENRES, true)),
                )
            }
        }
    }

    private fun tab(section: Int) = compose.onNode(hasText(uiText(section)) and isTab).performClick()
    private fun tap(text: String) = compose.onNodeWithText(text).performClick()
    private fun back() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun top(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().minOf { it.boundsInRoot.top }
    private fun waitFor(text: String) = compose.waitUntil(5_000) { shown(text) }

    @Test
    fun artistsAreNamesAlphabeticallyWithTheUnknownArtistLast() {
        show()
        tab(R.string.section_artists)
        waitFor("Queen")
        val names = listOf("ABBA", "Queen", "Shakira", uiText(R.string.unknown_artist))
        assertEquals(names.map(::top).sorted(), names.map(::top))
        assertTrue("an album artist alone is not an artist", !shown("Various Artists"))
    }

    @Test
    fun artistThenAlbumThenItsSongsAndBackStepByStep() {
        show()
        tab(R.string.section_artists)
        waitFor("Queen")
        tap("Queen")
        waitFor("Innuendo")
        // Only albums, oldest first, the one without a year last.
        val albums = listOf("A Night at the Opera", "Greatest Hits", "Innuendo", "Now 50")
        assertEquals(albums.map(::top).sorted(), albums.map(::top))
        assertTrue("no list of the artist's songs", !shown("Bohemian Rhapsody"))
        tap("Now 50")
        waitFor("Under Pressure")
        assertTrue("only this artist's songs of the compilation", !shown("Hips Don't Lie"))
        back()
        waitFor("A Night at the Opera")
        back()
        waitFor("Shakira")
        assertEquals("navigating plays nothing", emptyList<Pair<List<String>, Int>>(), played)
    }

    @Test
    fun anAlbumFromTheListHasAllItsSongsGroupedByArtist() {
        show()
        tab(R.string.section_albums)
        waitFor("Now 50")
        tap("Now 50")
        waitFor("Hips Don't Lie")
        assertTrue(shown("Under Pressure"))
        // Two artists: a header each, alphabetically.
        assertTrue(top("Queen") < top("Under Pressure"))
        assertTrue(top("Under Pressure") < top("Shakira"))
        assertTrue(top("Shakira") < top("Hips Don't Lie"))
        tap("Hips Don't Lie")
        assertEquals("the album, in the order shown, from the song", listOf(listOf("Under Pressure", "Hips Don't Lie") to 1), played)
    }

    @Test
    fun anAlbumOpenedFromAnArtistPlaysOnlyThatArtistsSongs() {
        show()
        tab(R.string.section_artists)
        waitFor("Queen")
        tap("Queen")
        waitFor("Now 50")
        tap("Now 50")
        waitFor("Under Pressure")
        tap("Under Pressure")
        assertEquals(listOf(listOf("Under Pressure") to 0), played)
    }

    @Test
    fun anAlbumsSongsAreAlphabeticalAndPlayFromTheOneTapped() {
        show()
        tab(R.string.section_albums)
        waitFor("A Night at the Opera")
        tap("A Night at the Opera")
        waitFor("Love of My Life")
        // The album's artist is in its identity block; a group header would be a second «Queen».
        assertEquals("one artist: no header", 1, compose.onAllNodes(hasText("Queen")).fetchSemanticsNodes().size)
        tap("Love of My Life")
        assertEquals(listOf(listOf("Bohemian Rhapsody", "Love of My Life") to 1), played)
    }

    @Test
    fun homonymousAlbumsAreTwoRowsAndSongsWithoutAlbumAreAnUnknownAlbum() {
        show()
        tab(R.string.section_albums)
        waitFor("Now 50")
        assertEquals(2, compose.onAllNodes(hasText("Greatest Hits")).fetchSemanticsNodes().size)
        assertTrue(shown(uiText(R.string.unknown_album)))
        tap(uiText(R.string.unknown_album))
        waitFor("Demo")
    }

    @Test
    fun genreThenArtistThenAlbumThenSongsAndBackToTheGenres() {
        show()
        tab(R.string.section_genres)
        waitFor("Pop")
        assertTrue(top("Pop") < top("Rock"))
        assertTrue(top("Rock") < top(uiText(R.string.unknown_genre)))
        tap("Pop")
        waitFor("Shakira")
        val artists = listOf("ABBA", "Queen", "Shakira")
        assertEquals(artists.map(::top).sorted(), artists.map(::top))
        tap("Queen")
        // The same artist page: the whole discography, not only its Pop albums.
        waitFor("Innuendo")
        tap("A Night at the Opera")
        waitFor("Bohemian Rhapsody")
        back()
        waitFor("Innuendo")
        back()
        waitFor("ABBA")
        back()
        waitFor("Rock")
        assertTrue(!shown("Shakira"))
    }

    @Test
    fun theOpenPageIsKeptWhileAnotherSectionIsShown() {
        show()
        tab(R.string.section_artists)
        waitFor("Queen")
        tap("Queen")
        waitFor("Innuendo")
        tab(R.string.section_music)
        waitFor("Bohemian Rhapsody")
        tab(R.string.section_artists)
        waitFor("Innuendo")
        compose.onNodeWithContentDescription(uiText(R.string.action_back)).assertIsDisplayed()
    }

    /** With Now Playing over a page, Back closes Now Playing; the page stays. */
    @Test
    fun backClosesNowPlayingBeforeAnyPage() {
        show(
            PlaybackUiState(
                connection = ConnectionStatus.CONNECTED,
                queue = QueueSnapshot.of(listOf(QueueItem("q", "Tema en curso"))),
                currentIndex = 0, currentMediaId = "q", currentTitle = "Tema en curso", showPlayButton = false,
            )
        )
        tab(R.string.section_artists)
        waitFor("Queen")
        tap("Queen")
        waitFor("Innuendo")
        tap(uiText(R.string.action_now_playing))
        compose.waitForIdle()
        back()
        compose.waitForIdle()
        waitFor("Innuendo")
        assertTrue("still on the artist's page", shown("Now 50"))
    }
}
