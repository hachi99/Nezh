package com.hachicorp.nezh.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** Buscar: typing, clearing, no results, the count, the song rows and menus, and the language. */
@RunWith(AndroidJUnit4::class)
class SearchScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = FolderKey("p", "Music")

    private fun track(title: String, artist: String? = null, album: String? = null) = Track(
        id = "id-$title", documentUri = "content://p/$title", title = title, relativePath = "Music/$title.mp3", folder = folder,
        fileTitle = title, artist = artist, album = album,
    )

    /** The library in its order: the search must give positions in this list. */
    private val tracks = listOf(
        track("Abbey Road Medley", "The Beatles", "Abbey Road"),
        track("Bésame Mucho", "Consuelo Velázquez"),
        track("Canción del Mariachi", "Antonio Banderas", "Desperado"),
        track("Come Together", "The Beatles", "Abbey Road"),
        track("Zafiro", "Banda X"),
    )
    private val library = LibraryState(
        loaded = true,
        folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, tracks.size)),
        tracks = tracks,
    )

    /** Each queue asked for: its titles and the index to start at. */
    private val played = mutableListOf<Pair<List<String>, Int>>()
    private val playedNext = mutableListOf<Track>()
    private val added = mutableListOf<Track>()
    private val checkboxChanges = mutableListOf<Boolean>()

    private fun showSearch(playMatches: Boolean = true) {
        compose.setContent {
            var checked by remember { mutableStateOf(playMatches) }
            NezhTheme {
                SearchScreen(
                    library = library,
                    currentMediaId = null,
                    playMatches = checked,
                    onPlayMatchesChange = { checked = it; checkboxChanges += it },
                    onPlayTracks = { tracks, index -> played += tracks.map { it.title } to index },
                    onPlayNext = { playedNext += it },
                    onAddToQueue = { added += it },
                )
            }
        }
    }

    private fun checkbox() =
        compose.onNode(hasText(uiText(R.string.search_play_matches)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
    private fun topOf(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    private fun field() = compose.onNode(hasSetTextAction())
    private fun songs(n: Int) = context.resources.getQuantityString(R.plurals.library_track_count, n, n)
    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    // --- Room for the results ----------------------------------------------------------------------

    /** 30 matches for "grupo": "Canción 01" … "Canción 30". */
    private val many = (1..30).map { track("Canción %02d".format(it), "Grupo") }

    private fun showSearchIn(width: Dp, height: Dp) {
        compose.setContent {
            NezhTheme {
                Box(Modifier.requiredSize(width, height).testTag("area")) {
                    SearchScreen(
                        library = library.copy(tracks = many),
                        currentMediaId = null,
                        playMatches = true,
                        onPlayMatchesChange = {},
                        onPlayTracks = { _, _ -> },
                        onPlayNext = {},
                        onAddToQueue = {},
                    )
                }
            }
        }
        field().performTextInput("grupo")
        waitForText(songs(30))
    }

    private fun results() = compose.onNode(hasScrollToNodeAction())
    private fun bounds(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    /** The songs whose whole row is inside the area. */
    private fun wholeSongsShown(): Int {
        val area = compose.onNodeWithTag("area").fetchSemanticsNode().boundsInRoot
        return many.count { song ->
            val row = compose.onAllNodesWithText(song.title).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            row != null && row.top >= area.top && row.bottom <= area.bottom
        }
    }

    /**
     * A short area (Buscar on a phone in landscape): the field and the checkbox scroll with the
     * results, so whole songs fit, the last one can be reached, and the field comes back.
     */
    @Test
    fun aShortAreaScrollsTheFieldAwayToLeaveRoomForTheResults() {
        showSearchIn(400.dp, 190.dp)
        results().performScrollToNode(hasText("Canción 30"))
        assertTrue("whole songs shown: ${wholeSongsShown()}", wholeSongsShown() >= 2)
        results().performScrollToNode(hasSetTextAction())
        field().assertIsDisplayed()
        checkbox().assertIsDisplayed()
    }

    /** Selecting in a short area: the selection bar and its action stay shown while the results scroll. */
    @Test
    fun aShortAreaKeepsTheSelectionBarShown() {
        showSearchIn(400.dp, 190.dp)
        results().performScrollToNode(hasText(uiText(R.string.action_select)))
        compose.onNodeWithText(uiText(R.string.action_select)).performClick()
        results().performScrollToNode(hasText("Canción 30"))
        compose.onNodeWithText("Canción 30").performClick()
        compose.onNodeWithText(uiText(R.string.action_add_to_playlist)).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription(uiText(R.string.action_cancel)).assertIsDisplayed()
    }

    /** A tall area (portrait): as before, the field and the checkbox stay in place while the results scroll. */
    @Test
    fun aTallAreaKeepsTheFieldAndTheCheckboxInPlace() {
        showSearchIn(400.dp, 700.dp)
        val fieldTop = field().fetchSemanticsNode().boundsInRoot.top
        val checkboxTop = topOf(uiText(R.string.search_play_matches))
        results().performScrollToNode(hasText("Canción 30"))
        compose.onNodeWithText("Canción 30").assertIsDisplayed()
        field().assertIsDisplayed()
        assertEquals(fieldTop, field().fetchSemanticsNode().boundsInRoot.top)
        assertEquals(checkboxTop, topOf(uiText(R.string.search_play_matches)))
        assertTrue("the count stays above the results", bounds(songs(30)).bottom <= bounds("Canción 30").top)
    }

    @Test
    fun theFieldIsNotFocusedOnEntryAndThePromptIsShown() {
        showSearch()
        field().assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, false))
        compose.onNodeWithText(uiText(R.string.search_prompt)).assertIsDisplayed()
    }

    @Test
    fun typingShowsTheMatchingSongsWithADiscreetCount() {
        showSearch()
        field().performTextInput("beatles")
        waitForText(songs(2))
        compose.onNodeWithText("Abbey Road Medley").assertIsDisplayed()
        compose.onNodeWithText("Come Together").assertIsDisplayed()
        compose.onNodeWithText("Zafiro").assertDoesNotExist()
        field().performTextReplacement("BESAME")
        waitForText(songs(1))
        compose.onNodeWithText("Bésame Mucho").assertIsDisplayed()
    }

    @Test
    fun clearingGoesBackToThePrompt() {
        showSearch()
        field().performTextInput("abbey")
        waitForText(songs(2))
        compose.onNodeWithContentDescription(uiText(R.string.search_clear)).performClick()
        waitForText(uiText(R.string.search_prompt))
        compose.onNodeWithText("Abbey Road Medley").assertDoesNotExist()
        field().assert(hasText(""))
    }

    @Test
    fun aQueryWithoutMatchesSaysSo() {
        showSearch()
        field().performTextInput("xyz ")
        waitForText(uiText(R.string.search_no_results, "xyz"))
    }

    /**
     * The library as MusicLibrary gives it when a scan starts and no track has changed: the folder
     * is scanning, and the same tracks come in a new list (MusicLibrary builds one per update).
     */
    private fun equalLibrary(): LibraryState = library.copy(
        folders = library.folders.map { it.copy(status = FolderStatus.SCANNING) },
        tracks = ArrayList(tracks),
    ).also {
        assertEquals(library.tracks, it.tracks)
        assertTrue(library.tracks !== it.tracks)
    }

    /** Buscar over a library the test can replace while the screen is shown. */
    private fun showSearchOverChangingLibrary(): (LibraryState) -> Unit {
        var current by mutableStateOf(library)
        compose.setContent {
            NezhTheme {
                SearchScreen(
                    library = current,
                    currentMediaId = null,
                    playMatches = true,
                    onPlayMatchesChange = {},
                    onPlayTracks = { tracks, index -> played += tracks.map { it.title } to index },
                    onPlayNext = {},
                    onAddToQueue = {},
                )
            }
        }
        return { current = it }
    }

    @Test
    fun anEqualLibraryUpdateBeforeTypingStillShowsResults() {
        val setLibrary = showSearchOverChangingLibrary()
        compose.waitForIdle()
        compose.runOnIdle { setLibrary(equalLibrary()) }
        field().performTextInput("beatles")
        waitForText(songs(2))
        compose.onNodeWithText("Abbey Road Medley").assertIsDisplayed()
        compose.onNodeWithText("Come Together").assertIsDisplayed()
    }

    @Test
    fun resultsStayShownWhenAnEqualLibraryArrives() {
        val setLibrary = showSearchOverChangingLibrary()
        field().performTextInput("beatles")
        waitForText(songs(2))
        compose.runOnIdle { setLibrary(equalLibrary()) }
        compose.onNodeWithText(songs(2)).assertIsDisplayed()
        compose.onNodeWithText("Abbey Road Medley").assertIsDisplayed()
        compose.onNodeWithText("Come Together").assertIsDisplayed()
        // They are still the results that play.
        compose.onNodeWithText("Come Together").performClick()
        compose.runOnIdle { assertEquals(listOf(listOf("Abbey Road Medley", "Come Together") to 1), played) }
    }

    @Test
    fun theCheckboxIsBetweenTheFieldAndTheResultsAndOnWhenTheSettingIsOn() {
        showSearch()
        checkbox().assertIsOn()
        assertTrue("under the field", topOf(uiText(R.string.search_play_matches)) > field().fetchSemanticsNode().boundsInRoot.top)
        field().performTextInput("beatles")
        waitForText(songs(2))
        assertTrue("above the results", topOf(uiText(R.string.search_play_matches)) < topOf("Abbey Road Medley"))
    }

    @Test
    fun checkedATapPlaysEveryMatchInTheOrderShownFromThatSong() {
        showSearch()
        field().performTextInput("a")
        waitForText(songs(5))
        compose.onNodeWithText("Bésame Mucho").performClick()
        val shown = listOf("Canción del Mariachi", "Zafiro", "Bésame Mucho", "Abbey Road Medley", "Come Together")
        assertEquals("every match, by artist, from the song tapped", listOf(shown to 2), played)
    }

    @Test
    fun checkedOnlyTheMatchesArePlayed() {
        showSearch()
        field().performTextInput("beatles")
        waitForText(songs(2))
        compose.onNodeWithText("Come Together").performClick()
        assertEquals(listOf(listOf("Abbey Road Medley", "Come Together") to 1), played)
    }

    @Test
    fun uncheckedATapPlaysOnlyThatSong() {
        showSearch()
        checkbox().performClick()
        checkbox().assertIsOff()
        assertEquals("the change is reported, to be stored", listOf(false), checkboxChanges)
        field().performTextInput("beatles")
        waitForText(songs(2))
        compose.onNodeWithText("Come Together").performClick()
        assertEquals(listOf(listOf("Come Together") to 0), played)
    }

    @Test
    fun anUncheckedSettingShowsTheCheckboxOff() {
        showSearch(playMatches = false)
        checkbox().assertIsOff()
        checkbox().performClick()
        checkbox().assertIsOn()
        assertEquals(listOf(true), checkboxChanges)
    }

    /** Artists alphabetically, songs alphabetically within each; the count is of songs, not artists. */
    @Test
    fun resultsAreGroupedByArtistAlphabetically() {
        showSearch()
        field().performTextInput("a")
        waitForText(songs(5))
        val order = listOf(
            "Antonio Banderas", "Canción del Mariachi",
            "Banda X", "Zafiro",
            "Consuelo Velázquez", "Bésame Mucho",
            "The Beatles", "Abbey Road Medley", "Come Together",
        )
        // Artist names are also in each row's subtitle: the header is the topmost node with the name.
        val tops = order.map { text ->
            compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().minOf { it.boundsInRoot.top }
        }
        assertEquals("shown in this order", tops.sorted(), tops)
    }

    @Test
    fun songsWithoutArtistAreGroupedLastUnderUnknownArtist() {
        val withUnknown = library.copy(tracks = tracks + track("Aurora sin nombre"))
        compose.setContent {
            NezhTheme {
                SearchScreen(
                    library = withUnknown, currentMediaId = null, playMatches = true, onPlayMatchesChange = {},
                    onPlayTracks = { t, i -> played += t.map { it.title } to i }, onPlayNext = {}, onAddToQueue = {},
                )
            }
        }
        // "ro": Zafiro (Banda X), Abbey Road Medley and Come Together (The Beatles, album Abbey Road),
        // and Aurora sin nombre (no artist).
        field().performTextInput("ro")
        waitForText(uiText(R.string.unknown_artist))
        assertTrue(topOf(uiText(R.string.unknown_artist)) > topOf("Come Together"))
        compose.onNodeWithText("Aurora sin nombre").performClick()
        assertEquals("last in the queue too", listOf(listOf("Zafiro", "Abbey Road Medley", "Come Together", "Aurora sin nombre") to 3), played)
    }

    @Test
    fun theSongMenuWorksFromTheResults() {
        showSearch()
        field().performTextInput("mariachi")
        waitForText(songs(1))
        compose.onNodeWithContentDescription(uiText(R.string.action_track_options, "Canción del Mariachi")).performClick()
        compose.onNodeWithText(uiText(R.string.action_play_next)).performClick()
        assertEquals(listOf(tracks[2]), playedNext)
        compose.onNodeWithContentDescription(uiText(R.string.action_track_options, "Canción del Mariachi")).performClick()
        compose.onNodeWithText(uiText(R.string.action_add_to_queue)).performClick()
        assertEquals(listOf(tracks[2]), added)
        assertEquals("the menu does not play", emptyList<Pair<List<String>, Int>>(), played)
    }

    @Test
    fun theQueryIsKeptWhileAnotherSectionIsShown() {
        compose.setContent {
            NezhTheme {
                PlayerScreen(playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED), library = library, actions = PlayerActions())
            }
        }
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(hasText(uiText(R.string.section_search)) and isTab).performClick()
        field().performTextInput("zafiro")
        waitForText(songs(1))
        compose.onNode(hasText(uiText(R.string.section_music)) and isTab).performClick()
        compose.onNode(hasText(uiText(R.string.section_search)) and isTab).performClick()
        field().assert(hasText("zafiro"))
        waitForText(songs(1))
        compose.onNodeWithText("Zafiro").assertIsDisplayed()
    }

    /** The checkbox's value lives outside the screen (as in MainActivity, from SearchSettingsStore): sections come and go. */
    @Test
    fun theCheckboxIsKeptWhileAnotherSectionIsShown() {
        compose.setContent {
            var playMatches by remember { mutableStateOf(true) }
            NezhTheme {
                PlayerScreen(
                    playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED),
                    library = library,
                    actions = PlayerActions(onPlayMatchesChange = { playMatches = it; checkboxChanges += it }),
                    searchPlaysMatches = playMatches,
                )
            }
        }
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(hasText(uiText(R.string.section_search)) and isTab).performClick()
        checkbox().assertIsOn()
        checkbox().performClick()
        compose.onNode(hasText(uiText(R.string.section_music)) and isTab).performClick()
        checkbox().assertDoesNotExist()
        compose.onNode(hasText(uiText(R.string.section_search)) and isTab).performClick()
        checkbox().assertIsOff()
        assertEquals(listOf(false), checkboxChanges)
    }

    private fun contextFor(languageTag: String): Context {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(languageTag))
        return context.createConfigurationContext(configuration)
    }

    private fun showSearchIn(languageTag: String) {
        compose.setContent {
            val localized = contextFor(languageTag)
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides localized.resources.configuration) {
                NezhTheme {
                    SearchScreen(
                        library = library, currentMediaId = null, playMatches = true, onPlayMatchesChange = {},
                        onPlayTracks = { _, _ -> }, onPlayNext = {}, onAddToQueue = {},
                    )
                }
            }
        }
    }

    @Test
    fun inSpanish() {
        showSearchIn("es-MX")
        compose.onNodeWithText("Busca en tu biblioteca por título, artista, álbum o nombre de archivo.").assertIsDisplayed()
        compose.onNodeWithText("Canciones, artistas, álbumes o archivos").assertExists()
        field().performTextInput("beatles")
        waitForText("2 canciones")
        field().performTextReplacement("nada")
        waitForText("Sin resultados para «nada».")
        compose.onNodeWithContentDescription("Borrar búsqueda").assertExists()
        compose.onNodeWithText("Reproducir coincidencias").assertExists()
    }

    @Test
    fun inEnglish() {
        showSearchIn("en-US")
        compose.onNodeWithText("Search your library by title, artist, album or file name.").assertIsDisplayed()
        compose.onNodeWithText("Songs, artists, albums or files").assertExists()
        field().performTextInput("abbey")
        waitForText("2 songs")
        field().performTextReplacement("nothing")
        waitForText("No results for “nothing”.")
        compose.onNodeWithContentDescription("Clear search").assertExists()
        compose.onNodeWithText("Play matches").assertExists()
    }
}
