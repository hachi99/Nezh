package com.hachicorp.nezh.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.playlist.PlaylistResult
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.testCoverFiles
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An Activity recreated for real (as a rotation does; the state comes back from its Bundle): the
 * song selection and the dialogs that take text come back as they were, with what was typed.
 */
@RunWith(AndroidJUnit4::class)
class RecreationStateUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private lateinit var trip: String

    private val folder = FolderKey("p", "Music")
    private fun track(title: String) = Track(id = "id-$title", documentUri = "content://p/$title", title = title, relativePath = "Music/$title.mp3", folder = folder)
    private val songs = listOf(track("Alpha"), track("Bravo"), track("Charlie"))
    private fun libraryOf(tracks: List<Track>) = TitleOrder.sort(tracks).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }

    @Before
    fun open() {
        db = NezhDatabase.open(instrumentation.targetContext, name = null)
        store = PlaylistStore(db, testCoverFiles())
        trip = runBlocking { (store.createWithTracks("Viaje", listOf(songs[0])) as PlaylistResult.Created).id }
    }

    @After
    fun close() {
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        db.close()
    }

    private fun actions(): PlaylistActions {
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        return PlaylistActions(
            observePlaylists = store::observePlaylists,
            observeEntries = store::observeEntries,
            onCreate = { name, onCreated -> scope.launch { (store.create(name) as? PlaylistResult.Created)?.let { onCreated(it.id) } } },
            onCreateWithTracks = { name, tracks -> scope.launch { store.createWithTracks(name, tracks) } },
            onRename = { id, name -> scope.launch { store.rename(id, name) } },
            onSetDescription = { id, description -> scope.launch { store.setDescription(id, description) } },
            onAddTracks = { id, _, tracks -> scope.launch { store.addTracks(id, tracks) } },
        )
    }

    /** The screen as MainActivity shows it, set (again) on the current Activity. */
    private fun show(library: LibraryState = libraryOf(songs)) {
        val actions = PlayerActions(playlists = actions())
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                NezhTheme {
                    PlayerScreen(playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED), library = library, actions = actions)
                }
            }
        }
        compose.waitForIdle()
    }

    /** A real recreation (a rotation): a new Activity, the state restored from its Bundle. */
    private fun recreate(library: LibraryState = libraryOf(songs)) {
        compose.activityRule.scenario.recreate()
        show(library)
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(label: Int) = compose.onNode(hasText(uiText(label)) and isTab).performClick()
    private fun tap(text: String) = compose.onNodeWithText(text).performClick()
    private fun selected(n: Int) = instrumentation.targetContext.resources.getQuantityString(R.plurals.selection_count, n, n)
    private fun row(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
    private fun field() = compose.onNode(hasSetTextAction())
    private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    private fun entries(playlistId: String) = runBlocking { store.observeEntries(playlistId).first() }
    private fun playlists() = runBlocking { store.observePlaylists().first() }

    // --- C3: the song selection ---------------------------------------------------------------

    @Test
    fun theSelectionInMusicSurvivesARecreation() {
        show()
        tap(uiText(R.string.action_select))
        tap("Alpha")
        tap("Charlie")
        recreate()
        compose.onNodeWithText(selected(2)).assertIsDisplayed()
        row("Alpha").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        row("Bravo").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        row("Charlie").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    /** A song that left the library meanwhile is no longer counted nor added. */
    @Test
    fun aRestoredSelectionForgetsSongsThatLeftTheList() {
        show()
        tap(uiText(R.string.action_select))
        tap("Alpha")
        tap("Charlie")
        recreate(libraryOf(songs.take(2)))
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(selected(1))).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun searchKeepsItsQueryAndItsSelection() {
        show()
        tab(R.string.section_search)
        field().performTextInput("bravo")
        waitFor("Bravo")
        tap(uiText(R.string.action_select))
        tap("Bravo")
        recreate()
        field().assert(hasText("bravo"))
        waitFor(selected(1))
        row("Bravo").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    // --- C4: dialogs that take text -----------------------------------------------------------

    /** «Agregar a playlist» with the songs chosen for it: they are added after the recreation. */
    @Test
    fun addToPlaylistKeepsItsSongs() {
        show()
        tap(uiText(R.string.action_select))
        tap("Bravo")
        tap("Charlie")
        tap(uiText(R.string.action_add_to_playlist))
        waitFor("Viaje")
        recreate()
        waitFor("Viaje")
        compose.onNode(hasText("Viaje") and androidx.compose.ui.test.hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { entries(trip).size == 3 }
        assertEquals(listOf("id-Alpha", "id-Bravo", "id-Charlie"), entries(trip).map { it.trackId })
    }

    @Test
    fun aNewPlaylistKeepsItsName() {
        show()
        tab(R.string.section_playlists)
        tap(uiText(R.string.playlists_new))
        field().performTextInput("Mi lista")
        recreate()
        field().assert(hasText("Mi lista"))
        tap(uiText(R.string.playlist_create))
        compose.waitUntil(5_000) { playlists().any { it.name == "Mi lista" } }
    }

    @Test
    fun renamingKeepsWhatWasTyped() {
        show()
        tab(R.string.section_playlists)
        waitFor("Viaje")
        compose.onNodeWithContentDescription(uiText(R.string.playlist_options, "Viaje")).performClick()
        tap(uiText(R.string.action_rename))
        field().performTextReplacement("Viaje largo")
        recreate()
        field().assert(hasText("Viaje largo"))
        tap(uiText(R.string.action_save))
        compose.waitUntil(5_000) { playlists().single().name == "Viaje largo" }
    }

    @Test
    fun aDescriptionKeepsWhatWasTyped() {
        show()
        tab(R.string.section_playlists)
        waitFor("Viaje")
        tap("Viaje")
        waitFor(uiText(R.string.playlist_add_description))
        tap(uiText(R.string.playlist_add_description))
        field().performTextInput("Para el camino")
        recreate()
        field().assert(hasText("Para el camino"))
        tap(uiText(R.string.action_save))
        compose.waitUntil(5_000) { playlists().single().description == "Para el camino" }
    }

    // --- C5: the Playlists list's position ------------------------------------------------------

    private fun createPlaylists(n: Int) = runBlocking { (1..n).forEach { store.create("Lista %02d".format(it)) } }
    private fun playlistList() = compose.onNode(hasScrollToNodeAction())
    private fun topOf(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    /**
     * Scrolled far down, then a real recreation: once Room delivers the playlists again, the same
     * playlist is at the same place, and stays there when everything has settled.
     */
    @Test
    fun thePlaylistsListKeepsItsPositionAfterARecreation() {
        createPlaylists(30)
        show()
        tab(R.string.section_playlists)
        waitFor("Lista 01")
        playlistList().performScrollToNode(hasText("Lista 25"))
        val top = topOf("Lista 25")

        recreate()
        waitFor("Lista 25") // Room's list arrived and the position was applied to it
        assertEquals("the same playlist at the same place", top, topOf("Lista 25"))
        compose.waitForIdle()
        assertEquals("and it stays there", top, topOf("Lista 25"))
        compose.onNodeWithText("Viaje").assertDoesNotExist() // not back at the start

        // Scrolling still works from there.
        playlistList().performScrollToNode(hasText("Viaje"))
        compose.onNodeWithText("Viaje").assertIsDisplayed()
    }

    /** A first opening starts at the top, «Nueva playlist» first; an empty store says it has none. */
    @Test
    fun aFirstOpeningStartsAtTheTopAndAnEmptyListSaysSo() {
        createPlaylists(30)
        show()
        tab(R.string.section_playlists)
        waitFor("Viaje")
        compose.onNodeWithText(uiText(R.string.playlists_new)).assertIsDisplayed()
        assertEquals(true, topOf(uiText(R.string.playlists_new)) < topOf("Viaje"))
        runBlocking { playlists().forEach { store.delete(it.id) } }
        waitFor(uiText(R.string.playlists_empty))
        recreate()
        waitFor(uiText(R.string.playlists_empty))
        compose.onNodeWithText(uiText(R.string.playlists_new)).assertIsDisplayed()
    }
}
