package com.hachicorp.nezh.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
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
import com.hachicorp.nezh.library.db.PlaylistEntryEntity
import com.hachicorp.nezh.library.playlist.PlaylistResult
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.testCoverFiles
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Playlists section and «Agregar a playlist» on a real store (in-memory Room): creating, renaming,
 * deleting, adding, removing, reordering, unavailable entries, and what playing asks for.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistScreensUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore

    @Before
    fun open() {
        db = NezhDatabase.open(instrumentation.targetContext, name = null)
        store = PlaylistStore(db, testCoverFiles())
    }

    /** The screen goes first: its Room flows must not query a closed database. */
    @After
    fun close() {
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        db.close()
    }

    private val folder = FolderKey("p", "Music")
    private fun track(title: String, artist: String, album: String) =
        Track(id = "id-$title", documentUri = "content://p/$title", title = title, relativePath = "Music/$title.mp3", folder = folder, artist = artist, album = album)

    private val library = TitleOrder.sort(
        listOf(track("Alpha", "Queen", "Innuendo"), track("Bravo", "ABBA", "Arrival"), track("Charlie", "Björk", "Debut")),
    ).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }
    private val alpha get() = library.tracks.first { it.title == "Alpha" }
    private val bravo get() = library.tracks.first { it.title == "Bravo" }

    private val notices = mutableListOf<String>()
    /** Moves of entries are refused (as a failed or stale one is): nothing changes in Room. */
    private var rejectMoves = false
    private val played = mutableListOf<Pair<String, String?>>()
    private val shuffled = mutableListOf<String>()
    private val queued = mutableListOf<String>()
    /** What the song lists asked to play (Música, Buscar, albums). */
    private val tapped = mutableListOf<String>()

    /** As MainActivity wires them: every edit goes to the store; notices and plays are recorded. */
    private fun actions(): PlaylistActions {
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        fun edit(op: suspend () -> PlaylistResult, onDone: (PlaylistResult) -> Unit = {}) = scope.launch { onDone(op()) }
        return PlaylistActions(
            observePlaylists = store::observePlaylists,
            observeEntries = store::observeEntries,
            onCreate = { name, onCreated -> edit({ store.create(name) }) { if (it is PlaylistResult.Created) onCreated(it.id) } },
            onCreateWithTracks = { name, tracks -> edit({ store.createWithTracks(name, tracks) }) { notices += "added ${(it as PlaylistResult.Created).added} to $name" } },
            onRename = { id, name -> edit({ store.rename(id, name) }) },
            onSetDescription = { id, description -> edit({ store.setDescription(id, description) }) },
            onDelete = { id -> edit({ store.delete(id) }) },
            onMovePlaylist = { id, after, onRejected -> edit({ store.movePlaylist(id, after) }) { if (it !is PlaylistResult.Done) onRejected() } },
            onAddTracks = { id, name, tracks -> edit({ store.addTracks(id, tracks) }) { notices += "added ${(it as PlaylistResult.Done).count} to $name" } },
            onRemoveEntries = { id, entryIds -> edit({ store.removeEntries(id, entryIds) }) },
            onMoveEntry = { id, after, onRejected ->
                if (rejectMoves) onRejected() else edit({ store.moveEntry(id, after) }) { if (it !is PlaylistResult.Done) onRejected() }
            },
            onPlay = { id, start -> played += id to start },
            onShuffle = { id -> shuffled += id },
            onUnavailable = { notices += "unavailable" },
        )
    }

    private fun show() {
        val actions = PlayerActions(
            playlists = actions(),
            onPlayNext = { queued += "next ${it.title}" },
            onAddToQueue = { queued += "add ${it.title}" },
            onTrackClick = { tapped += library.tracks[it].title },
            onPlayTracks = { tracks, _ -> tapped += tracks.joinToString { it.title } },
            onShuffleTracks = { tracks -> tapped += "shuffle ${tracks.size}" },
            onShuffleAll = { tapped += "shuffle all" },
        )
        compose.setContent {
            NezhTheme {
                PlayerScreen(
                    playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED),
                    library = library,
                    actions = actions,
                    sections = SectionSettings(SectionLayout.Default),
                )
            }
        }
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(section: Int) = compose.onNode(hasText(uiText(section)) and isTab).performClick()
    private fun tap(text: String) = compose.onNodeWithText(text).performClick()
    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitUntil(5_000) { shown(text) }
    private fun waitUntilGone(text: String) = compose.waitUntil(5_000) { !shown(text) }
    private fun top(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().minOf { it.boundsInRoot.top }
    private fun back() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun options(name: String) = compose.onNode(hasContentDescription(uiText(R.string.playlist_options, name))).performClick()
    private fun songOptions(title: String) = compose.onNode(hasContentDescription(uiText(R.string.action_track_options, title))).performClick()
    private fun type(text: String) = compose.onNode(hasSetTextAction()).performTextInput(text)
    private fun playlistId(name: String): String = db.playlistDao().playlistPositions().first { db.playlistDao().playlist(it.id)!!.name == name }.id
    private fun entryTitles(name: String) = db.playlistDao().entries(playlistId(name)).map { it.titleSnapshot }
    private fun seed(name: String, vararg tracks: Track) = runBlocking {
        val id = (store.create(name) as PlaylistResult.Created).id
        if (tracks.isNotEmpty()) store.addTracks(id, tracks.toList())
        id
    }

    // --- The list -------------------------------------------------------------------------------------

    @Test
    fun creatingAskOnlyForANameAndOpensTheEmptyPlaylist() {
        show()
        tab(R.string.section_playlists)
        waitFor(uiText(R.string.playlists_empty))
        tap(uiText(R.string.playlists_new))
        compose.onNodeWithText(uiText(R.string.playlist_create)).assertIsNotEnabled()
        type("   ")
        compose.onNodeWithText(uiText(R.string.playlist_create)).assertIsNotEnabled()
        type("Road trip")
        tap(uiText(R.string.playlist_create))
        waitFor(uiText(R.string.playlist_empty))
        assertTrue("its page, with its name", shown("Road trip"))
        back()
        waitFor(uiText(R.string.playlists_new))
        assertTrue(shown("Road trip"))
        assertEquals(listOf("Road trip"), db.playlistDao().playlistPositions().map { db.playlistDao().playlist(it.id)!!.name })
    }

    @Test
    fun renamingKeepsThePlaceAndDuplicateNamesAreAllowed() {
        seed("First")
        seed("Second")
        show()
        tab(R.string.section_playlists)
        waitFor("Second")
        options("First")
        tap(uiText(R.string.action_rename))
        compose.onNode(hasSetTextAction()).performTextReplacement("First again")
        tap(uiText(R.string.action_save))
        waitFor("First again")
        assertTrue("still first", top("First again") < top("Second"))
        options("Second")
        tap(uiText(R.string.action_rename))
        compose.onNode(hasSetTextAction()).performTextReplacement("First again")
        tap(uiText(R.string.action_save))
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("First again")).fetchSemanticsNodes().size == 2 }
    }

    // --- A playlist's identity: its name and description, edited from its page ------------------------------

    private val addDescription get() = uiText(R.string.playlist_add_description)
    private val editDescription get() = uiText(R.string.playlist_edit_description)
    private fun description(name: String) = db.playlistDao().playlist(playlistId(name))!!.description
    private fun describe(id: String, text: String) = runBlocking { store.setDescription(id, text) }
    private fun field() = compose.onNode(hasSetTextAction())

    private fun openPlaylist(name: String) {
        show()
        tab(R.string.section_playlists)
        waitFor(name)
        tap(name)
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(uiText(R.string.action_back))).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun clickLabel(label: String) = SemanticsMatcher("click label «$label»") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }

    @Test
    fun tappingTheTitleRenamesThePlaylistInItsPageAndInTheList() {
        seed("Road")
        openPlaylist("Road")
        tap("Road")
        waitFor(uiText(R.string.playlist_rename_title))
        field().performTextReplacement("Night drive")
        tap(uiText(R.string.action_save))
        waitFor("Night drive")
        assertEquals("Night drive", db.playlistDao().playlist(playlistId("Night drive"))!!.name)
        back()
        waitFor(uiText(R.string.playlists_new))
        assertTrue(shown("Night drive"))
        assertTrue(!shown("Road"))
    }

    @Test
    fun withoutADescriptionTheHintOpensTheDialogAndTheTextIsSavedTrimmed() {
        seed("Mix")
        openPlaylist("Mix")
        waitFor(addDescription)
        tap(addDescription)
        waitFor(editDescription)
        type("  Para el camino\nde noche \n ")
        tap(uiText(R.string.action_save))
        waitFor("Para el camino\nde noche")
        assertEquals("Para el camino\nde noche", description("Mix"))
        assertTrue("the hint is gone", !shown(addDescription))
    }

    @Test
    fun tappingTheDescriptionEditsItAndABlankOneRemovesIt() {
        describe(seed("Mix"), "Antes")
        openPlaylist("Mix")
        waitFor("Antes")
        tap("Antes")
        waitFor(editDescription)
        field().assert(hasText("Antes"))
        field().performTextReplacement("  \n ")
        tap(uiText(R.string.action_save))
        waitFor(addDescription)
        assertEquals(null, description("Mix"))
    }

    @Test
    fun cancellingChangesNeitherTheNameNorTheDescription() {
        describe(seed("Mix"), "Antes")
        openPlaylist("Mix")
        waitFor("Antes")
        tap("Antes")
        field().performTextReplacement("Otra")
        tap(uiText(R.string.action_cancel))
        waitUntilGone(editDescription)
        tap("Mix")
        field().performTextReplacement("Otro nombre")
        tap(uiText(R.string.action_cancel))
        waitUntilGone(uiText(R.string.playlist_rename_title))
        compose.waitForIdle()
        assertTrue(shown("Antes") && shown("Mix"))
        assertEquals("Antes", description("Mix"))
        assertEquals("Mix", db.playlistDao().playlist(playlistId("Mix"))!!.name)
    }

    @Test
    fun aDescriptionStopsAtThreeHundredCharacters() {
        seed("Mix")
        openPlaylist("Mix")
        waitFor(addDescription)
        tap(addDescription)
        type("a".repeat(350))
        field().assert(hasText("a".repeat(300)))
        assertTrue("the limit is shown", shown(uiText(R.string.playlist_description_counter, 300, 300)))
        tap(uiText(R.string.action_save))
        waitUntilGone(editDescription)
        compose.waitUntil(5_000) { description("Mix") != null }
        assertEquals(300, description("Mix")!!.length)
    }

    @Test
    fun theNameAndDescriptionSayWhatATapDoes() {
        seed("Mix")
        describe(seed("Other"), "Desc")
        openPlaylist("Mix")
        waitFor(addDescription)
        compose.onNode(hasText("Mix") and clickLabel(uiText(R.string.action_rename))).assertExists()
        compose.onNode(hasText(addDescription) and clickLabel(editDescription)).assertExists()
        back()
        waitFor("Other")
        tap("Other")
        waitFor("Desc")
        compose.onNode(hasText("Desc") and clickLabel(editDescription)).assertExists()
    }

    private fun dp(px: Float) = with(compose.density) { px.toDp().value }
    /** The area that edits [text] (the node with that click label). */
    private fun tapArea(text: String, label: String) = compose.onNode(hasText(text) and clickLabel(label)).fetchSemanticsNode().boundsInRoot
    /** Where [text] itself is drawn. */
    private fun textBounds(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /**
     * A one-line name over a one-line description (or the hint): the tightest case. Each tap area is
     * at least 48 dp tall where it is the one hit (the name's lies over the top of the description's),
     * and the texts are where they were: the description 4 dp under the name.
     */
    private fun assertTapAreas(name: String, description: String) {
        val title = tapArea(name, uiText(R.string.action_rename))
        val secondary = tapArea(description, editDescription)
        assertTrue("name: ${dp(title.height)}", dp(title.height) >= 48f)
        val secondaryHit = secondary.bottom - maxOf(secondary.top, title.bottom)
        assertTrue("description: ${dp(secondaryHit)}", dp(secondaryHit) >= 48f)
        assertEquals("the texts do not move", 4f, dp(textBounds(description).top - textBounds(name).bottom), 0.5f)
    }

    @Test
    fun theNameAndDescriptionAreAtLeast48DpTallToTapWithoutMoving() {
        seed("Mix")
        describe(seed("Other"), "Desc")
        openPlaylist("Mix")
        waitFor(addDescription)
        assertTapAreas("Mix", addDescription)
        back()
        waitFor("Other")
        tap("Other")
        waitFor("Desc")
        assertTapAreas("Other", "Desc")
        // A tap at the very top of the header (its padding, above the name) renames.
        compose.onNode(hasText("Other") and clickLabel(uiText(R.string.action_rename))).performTouchInput { click(Offset(centerX, 1f)) }
        waitFor(uiText(R.string.playlist_rename_title))
    }

    @Test
    fun inSelectionModeTheNameAndDescriptionAreNotEditable() {
        describe(seed("Mix", alpha), "Desc")
        openPlaylist("Mix")
        waitFor("Alpha")
        select()
        waitFor(selectedCount(0))
        compose.onNodeWithText("Mix").assertHasNoClickAction()
        compose.onNodeWithText("Desc").assertHasNoClickAction()
        back()
        waitUntilGone(selectedCount(0))
        compose.onNodeWithText("Mix").assertHasClickAction()
        compose.onNodeWithText("Desc").assertHasClickAction()
    }

    @Test
    fun inSelectionModeThereIsNoHintToAddADescription() {
        seed("Mix", alpha)
        openPlaylist("Mix")
        waitFor(addDescription)
        select()
        waitFor(selectedCount(0))
        assertTrue(!shown(addDescription))
    }

    @Test
    fun deletingAsksFirstAndKeepsTheSongs() {
        seed("Keep", alpha)
        seed("Gone", alpha)
        show()
        tab(R.string.section_playlists)
        waitFor("Gone")
        options("Gone")
        tap(uiText(R.string.action_delete))
        waitFor(uiText(R.string.playlist_delete_message))
        tap(uiText(R.string.action_cancel))
        assertTrue(shown("Gone"))
        options("Gone")
        tap(uiText(R.string.action_delete))
        waitFor(uiText(R.string.playlist_delete_message))
        tap(uiText(R.string.action_delete)) // the dialog's button: the menu is closed
        waitUntilGone("Gone")
        assertEquals(listOf("Alpha"), entryTitles("Keep"))
    }

    @Test
    fun thePlaylistMenuPlaysAndShufflesThePlaylist() {
        val id = seed("Mix", alpha)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        options("Mix")
        tap(uiText(R.string.action_play))
        options("Mix")
        tap(uiText(R.string.collection_shuffle_all))
        assertEquals(listOf(id to null), played)
        assertEquals(listOf(id), shuffled)
    }

    @Test
    fun playlistsReorderWithMoveUpAndDown() {
        seed("One")
        seed("Two")
        seed("Three")
        show()
        tab(R.string.section_playlists)
        waitFor("Three")
        moveAction("Three", R.string.action_move_up)
        compose.waitUntil(5_000) { top("Three") < top("Two") }
        assertEquals(listOf("One", "Three", "Two"), db.playlistDao().playlistPositions().map { db.playlistDao().playlist(it.id)!!.name })
    }

    // --- A playlist's page --------------------------------------------------------------------------

    @Test
    fun aPlaylistShowsItsEntriesInOrderWithDuplicatesAndTappingPlaysFromThatEntry() {
        val id = seed("Mix", bravo, alpha, bravo)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Alpha")
        assertEquals("both appearances", 2, compose.onAllNodes(hasText("Bravo") and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size)
        assertTrue(top("Alpha") < compose.onAllNodes(hasText("Bravo")).fetchSemanticsNodes().maxOf { it.boundsInRoot.top })
        val entries = db.playlistDao().entries(id)
        tap("Alpha")
        assertEquals(listOf(id to entries[1].entryId), played)
        tap(uiText(R.string.collection_shuffle_all))
        assertEquals(listOf(id), shuffled)
    }

    @Test
    fun anUnavailableEntryIsShownFromItsSnapshotAndOnlyGivesANotice() {
        val gone = track("Gone song", "Nobody", "Lost")
        seed("Mix", gone, alpha)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Gone song")
        assertTrue(shown(uiText(R.string.track_unavailable) + " · Nobody · Lost"))
        tap("Gone song")
        songOptions("Gone song")
        tap(uiText(R.string.action_play_next))
        songOptions("Gone song")
        tap(uiText(R.string.action_add_to_queue))
        assertEquals(listOf("unavailable", "unavailable", "unavailable"), notices)
        assertEquals("nothing played or queued", emptyList<Any>(), played + queued)
        songOptions("Alpha")
        tap(uiText(R.string.action_play_next))
        assertEquals(listOf("next Alpha"), queued)
    }

    /** An entry with no track at all (an imported song that was not in the library), twice. */
    @Test
    fun anEntryWithoutATrackIsShownFromItsSnapshotAndOnlyGivesANotice() {
        val id = seed("Mix", alpha)
        val after = db.playlistDao().maxEntryPosition(id)!!
        db.playlistDao().insertEntries(
            listOf(
                PlaylistEntryEntity("lost-1", id, after + 1024, null, "Lost song", "Nobody", "Lost", null, 1, sourceFileName = "Lost song.mp3"),
                PlaylistEntryEntity("lost-2", id, after + 2048, null, "Lost song", "Nobody", "Lost", null, 2, sourceFileName = "Lost song.mp3"),
            )
        )
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Lost song")
        assertEquals("both appearances are shown", 2, compose.onAllNodes(hasText("Lost song") and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size)
        assertTrue(shown(uiText(R.string.track_unavailable) + " · Nobody · Lost"))
        compose.onAllNodes(hasText("Lost song") and hasAnyAncestor(hasScrollToIndexAction()))[0].performClick()
        compose.onAllNodes(hasContentDescription(uiText(R.string.action_track_options, "Lost song")))[1].performClick()
        tap(uiText(R.string.action_play_next))
        compose.onAllNodes(hasContentDescription(uiText(R.string.action_track_options, "Lost song")))[0].performClick()
        tap(uiText(R.string.action_add_to_queue))
        assertEquals(listOf("unavailable", "unavailable", "unavailable"), notices)
        assertEquals("nothing played or queued", emptyList<Any>(), played + queued)

        // Selected alone, it cannot be added to another playlist: only a notice.
        select()
        compose.onAllNodes(hasText("Lost song") and hasAnyAncestor(hasScrollToIndexAction()))[1].performClick()
        waitFor(selectedCount(1))
        tap(uiText(R.string.action_add_to_playlist))
        assertEquals(listOf("unavailable", "unavailable", "unavailable", "unavailable"), notices)
        assertEquals("the playlist is unchanged", listOf("Alpha", "Lost song", "Lost song"), entryTitles("Mix"))
    }

    @Test
    fun removingAnEntryRemovesOnlyThatAppearance() {
        seed("Mix", alpha, bravo, alpha)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Bravo")
        songOptions("Bravo")
        tap(uiText(R.string.action_remove_from_playlist))
        waitUntilGone("Bravo")
        assertEquals(listOf("Alpha", "Alpha"), entryTitles("Mix"))
    }

    @Test
    fun entriesReorderByDragAndByMoveUpAndDown() {
        seed("Mix", alpha, bravo)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Bravo")
        moveAction("Alpha", R.string.action_move_down)
        compose.waitUntil(5_000) { entryTitles("Mix") == listOf("Bravo", "Alpha") }
        compose.waitUntil(5_000) { top("Bravo") < top("Alpha") }
        drag("Alpha", rows = -1f)
        compose.waitUntil(5_000) { entryTitles("Mix") == listOf("Alpha", "Bravo") }
        assertTrue("a drag plays nothing", played.isEmpty())
    }

    /** A move the store refuses changes nothing saved: the list goes back to the saved order. */
    @Test
    fun aRejectedMoveGoesBackToTheSavedOrder() {
        rejectMoves = true
        seed("Mix", alpha, bravo)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Bravo")
        moveAction("Alpha", R.string.action_move_down)
        compose.waitForIdle()
        assertTrue("the saved order is shown again", top("Alpha") < top("Bravo"))
        assertEquals(listOf("Alpha", "Bravo"), entryTitles("Mix"))
    }

    // --- «Agregar a playlist» -------------------------------------------------------------------------

    @Test
    fun aSongIsAddedFromMusicToAPlaylistWithOneNotice() {
        seed("Mix", alpha)
        show()
        tab(R.string.section_music)
        waitFor("Bravo")
        songOptions("Alpha")
        tap(uiText(R.string.action_add_to_playlist))
        waitFor("Mix")
        tap("Mix")
        // The store commits before its caller gets the result: wait for both.
        compose.waitUntil(5_000) { entryTitles("Mix") == listOf("Alpha", "Alpha") && notices.isNotEmpty() }
        assertEquals("a duplicate is a new appearance; one notice", listOf("added 1 to Mix"), notices)
    }

    @Test
    fun aNewPlaylistFromTheAddDialogGetsTheSongAndTheScreenStays() {
        show()
        tab(R.string.section_music)
        waitFor("Bravo")
        songOptions("Bravo")
        tap(uiText(R.string.action_add_to_playlist))
        tap(uiText(R.string.playlists_new))
        type("Fresh")
        tap(uiText(R.string.playlist_create))
        compose.waitUntil(5_000) { notices.isNotEmpty() }
        assertEquals(listOf("Bravo"), entryTitles("Fresh"))
        assertTrue("still in Música", shown("Charlie"))
        assertTrue(!shown(uiText(R.string.playlist_empty)))
    }

    // --- Selection -----------------------------------------------------------------------------------

    private fun selectedCount(n: Int) = instrumentation.targetContext.resources.getQuantityString(R.plurals.selection_count, n, n)
    private fun select() = tap(uiText(R.string.action_select))

    @Test
    fun songsSelectedInMusicAreAddedInTheListsOrderNotTheTapOrder() {
        seed("Mix")
        show()
        tab(R.string.section_music)
        waitFor("Charlie")
        select()
        tap("Charlie")
        tap("Alpha")
        waitFor(selectedCount(2))
        assertEquals("tapping selects, nothing plays", emptyList<String>(), tapped)
        tap(uiText(R.string.action_add_to_playlist))
        waitFor("Mix")
        tap("Mix")
        compose.waitUntil(5_000) { entryTitles("Mix") == listOf("Alpha", "Charlie") && notices.isNotEmpty() }
        assertEquals("one notice for the batch", listOf("added 2 to Mix"), notices)
        assertTrue("the mode ends", !shown(selectedCount(2)))
    }

    @Test
    fun backLeavesTheSelectionModeFirst() {
        seed("Mix", alpha)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Alpha")
        select()
        waitFor(selectedCount(0))
        back()
        waitFor(uiText(R.string.action_select))
        assertTrue("still on the playlist's page", shown("Alpha"))
        back()
        waitFor(uiText(R.string.playlists_new))
    }

    @Test
    fun changingTheSearchClearsTheSelection() {
        show()
        tab(R.string.section_search)
        compose.onNode(hasSetTextAction()).performTextInput("a")
        waitFor("Alpha")
        select()
        tap("Alpha")
        waitFor(selectedCount(1))
        compose.onNode(hasSetTextAction()).performTextReplacement("al")
        waitFor(selectedCount(0))
    }

    @Test
    fun songsOfAnAlbumCanBeSelected() {
        seed("Mix")
        show()
        tab(R.string.section_albums)
        waitFor("Innuendo")
        tap("Innuendo")
        waitFor("Alpha")
        select()
        tap("Alpha")
        tap(uiText(R.string.collection_shuffle_all))
        tap(uiText(R.string.action_add_to_playlist))
        waitFor("Mix")
        tap("Mix")
        compose.waitUntil(5_000) { entryTitles("Mix") == listOf("Alpha") }
        assertEquals("«Todo aleatorio» does nothing while selecting", emptyList<String>(), tapped)
    }

    /** Each appearance is selected on its own: removing the second Alpha keeps the first. */
    @Test
    fun aPlaylistsSelectionIsOfEntriesNotSongs() {
        val id = seed("Mix", alpha, bravo, alpha)
        val entries = db.playlistDao().entries(id)
        show()
        tab(R.string.section_playlists)
        waitFor("Mix")
        tap("Mix")
        waitFor("Bravo")
        select()
        val alphas = compose.onAllNodes(hasText("Alpha") and hasAnyAncestor(hasScrollToIndexAction()))
        alphas[1].performClick()
        waitFor(selectedCount(1))
        drag("Bravo", rows = 1f)
        assertEquals("no drag while selecting", entries.map { it.entryId }, db.playlistDao().entries(id).map { it.entryId })
        tap(uiText(R.string.action_delete))
        compose.waitUntil(5_000) { db.playlistDao().entries(id).size == 2 }
        assertEquals(listOf(entries[0].entryId, entries[1].entryId), db.playlistDao().entries(id).map { it.entryId })
        assertTrue("nothing played", played.isEmpty())
    }

    // --- Helpers --------------------------------------------------------------------------------------

    private fun row(title: String) = compose.onNode(hasText(title) and hasAnyAncestor(hasScrollToIndexAction()))

    private fun moveAction(title: String, label: Int) {
        val node = compose.onAllNodes(hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().first { n ->
            n.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.isNotEmpty() &&
                compose.onAllNodes(hasText(title)).fetchSemanticsNodes().any { t -> t.boundsInRoot.top >= n.boundsInRoot.top && t.boundsInRoot.bottom <= n.boundsInRoot.bottom }
        }
        val action = node.config[SemanticsActions.CustomActions].first { it.label == uiText(label) }
        instrumentation.runOnMainSync { action.action() }
        compose.waitForIdle()
    }

    /** A finger's long press on [title]'s row, moved by [rows] rows (as QueueTabReorderTest). */
    private fun drag(title: String, rows: Float) {
        val start = row(title).fetchSemanticsNode().boundsInWindow.center
        val rowPx = with(compose.density) { SongRowHeight.toPx() }
        val decor = compose.activity.window.decorView
        val downTime = SystemClock.uptimeMillis()
        fun event(action: Int, y: Float) {
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, start.x, y, 0)
            decor.dispatchTouchEvent(e)
            e.recycle()
        }
        instrumentation.runOnMainSync { event(MotionEvent.ACTION_DOWN, start.y) }
        compose.mainClock.advanceTimeBy(ViewConfiguration.getLongPressTimeout() + 200L)
        for (i in 1..10) {
            instrumentation.runOnMainSync { event(MotionEvent.ACTION_MOVE, start.y + rows * rowPx * i / 10) }
            compose.mainClock.advanceTimeBy(16)
        }
        instrumentation.runOnMainSync { event(MotionEvent.ACTION_UP, start.y + rows * rowPx) }
        compose.waitForIdle()
    }
}
