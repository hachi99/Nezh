package com.nezhlabs.nezh.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.FolderStatus
import com.nezhlabs.nezh.library.LibraryFolder
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.TitleOrder
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.playback.SleepTimer
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Now Playing's «Ir al álbum» and «Ir al artista» on the real main screen: they open the pages
 * Álbumes and Artistas open, for the song playing now, and touch nothing of the playback.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingGoToUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = FolderKey("p", "Music")
    private var n = 0
    private fun track(title: String, artist: String?, album: String?, albumArtist: String? = null) = Track(
        id = "id-${n++}", documentUri = "content://p/$title", title = title, relativePath = "Music/$title.mp3", folder = folder,
        artist = artist, album = album, albumArtist = albumArtist,
    )

    private val queenHit = track("We Will Rock You", "Queen", "Greatest Hits")
    private val abbaHit = track("Dancing Queen", "ABBA", "Greatest Hits")
    private val innuendo = track("Innuendo", "Queen", "Innuendo")
    private val loose = track("Single", "Björk", null)
    private val untagged = track("Demo", null, null)
    private val library = TitleOrder.sort(listOf(queenHit, abbaHit, innuendo, loose, untagged)).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }

    private val timer = SleepTimer.EndOfSong
    private fun playing(track: Track, id: String = track.id) = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED,
        queue = QueueSnapshot.of(listOf(QueueItem(id, track.title, entryId = "e-$id"), QueueItem(abbaHit.id, abbaHit.title, entryId = "e-next"))),
        currentIndex = 0, currentMediaId = id, currentTitle = track.title, currentArtist = track.artist, showPlayButton = false,
        sleepTimer = timer,
    )

    private var playback by mutableStateOf(playing(queenHit))
    private val calls = mutableListOf<String>()

    /** Every action that reaches the player or the queue records itself: going somewhere must call none. */
    private val actions = PlayerActions(
        onPlayPause = { calls += "play/pause" }, onNext = { calls += "next" }, onPrevious = { calls += "previous" },
        onNextTrack = { calls += "next" }, onPreviousTrack = { calls += "previous" }, onToggleShuffle = { calls += "shuffle" },
        onCycleRepeat = { calls += "repeat" }, onQueueItemClick = { calls += "queue" }, onTrackClick = { calls += "track" },
        onPlayTracks = { _, _ -> calls += "play tracks" }, onShuffleTracks = { calls += "shuffle tracks" }, onShuffleAll = { calls += "shuffle all" },
        onPlayNext = { calls += "play next" }, onAddToQueue = { calls += "add to queue" }, onRemoveFromQueue = { _, _ -> calls += "remove" },
        onMoveInQueue = { _, _, _ -> calls += "move" }, onClearUpcoming = { calls += "clear" }, onSetSleepTimer = { calls += "timer" },
    )

    private fun show(layout: SectionLayout = SectionLayout.Default) {
        compose.setContent {
            NezhTheme { PlayerScreen(playback = playback, library = library, actions = actions, sections = SectionSettings(layout, lastVisited = Section.MUSIC)) }
        }
        compose.waitForIdle()
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun nowPlayingOpen() = compose.onAllNodes(hasContentDescription(uiText(R.string.now_playing_options))).fetchSemanticsNodes().isNotEmpty()
    private fun back() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private fun openMenu() {
        if (!nowPlayingOpen()) compose.onNode(hasText(uiText(R.string.action_now_playing)) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { nowPlayingOpen() }
        compose.onNode(hasContentDescription(uiText(R.string.now_playing_options))).performClick()
        compose.waitForIdle()
    }

    private fun option(label: Int) = compose.onNode(hasText(uiText(label)) and hasClickAction())

    private fun goTo(label: Int) {
        openMenu()
        option(label).performClick()
        compose.waitUntil(5_000) { !nowPlayingOpen() }
    }

    @Test
    fun goToAlbumOpensThatAlbumNotItsHomonymAndPlaysNothing() {
        show()
        goTo(R.string.action_go_to_album)
        compose.waitUntil(5_000) { shown("We Will Rock You") }
        compose.onNode(hasText(uiText(R.string.section_albums)) and isTab).assertIsSelected()
        assertFalse("ABBA's «Greatest Hits» is another album", shown("Dancing Queen"))
        assertEquals("nothing reached the player or the queue", emptyList<String>(), calls)

        // Back is the album page's: to the list of albums, as usual.
        back()
        compose.waitUntil(5_000) { shown("Innuendo") }
        assertTrue("both albums of that name are in the list", compose.onAllNodes(hasText("Greatest Hits")).fetchSemanticsNodes().size == 2)
    }

    @Test
    fun goingToTheSameAlbumAgainDoesNotStackItTwice() {
        show()
        goTo(R.string.action_go_to_album)
        compose.waitUntil(5_000) { shown("We Will Rock You") }
        goTo(R.string.action_go_to_album)
        compose.waitUntil(5_000) { shown("We Will Rock You") }
        back()
        compose.waitUntil(5_000) { shown("Innuendo") && compose.onAllNodes(hasText("Greatest Hits")).fetchSemanticsNodes().size == 2 }
    }

    @Test
    fun goToArtistOpensThePerformersPage() {
        playback = playing(innuendo)
        show()
        goTo(R.string.action_go_to_artist)
        compose.waitUntil(5_000) { shown("Greatest Hits") && shown("Innuendo") }
        compose.onNode(hasText(uiText(R.string.section_artists)) and isTab).assertIsSelected()
        assertFalse("Queen's page, not the list of artists", shown("ABBA"))
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aHiddenSectionIsReachedAsMasOpensIt() {
        show(SectionLayout.Default.withVisible(Section.ALBUMS, false))
        goTo(R.string.action_go_to_album)
        compose.waitUntil(5_000) { shown("We Will Rock You") }
        compose.onNode(hasText(uiText(R.string.section_more)) and isTab).assertIsSelected()
        assertFalse(shown("Dancing Queen"))
    }

    @Test
    fun withoutAnAlbumOrAnArtistTheOptionsAreDisabledAndFollowTheSongPlaying() {
        playback = playing(loose)
        show()
        openMenu()
        option(R.string.action_go_to_album).assertIsNotEnabled()
        option(R.string.action_go_to_artist).assertIsEnabled()

        // The song changes while the menu is open: its options follow it.
        compose.runOnIdle { playback = playing(untagged) }
        compose.waitForIdle()
        option(R.string.action_go_to_album).assertIsNotEnabled()
        option(R.string.action_go_to_artist).assertIsNotEnabled()

        compose.runOnIdle { playback = playing(queenHit) }
        compose.waitForIdle()
        option(R.string.action_go_to_album).assertIsEnabled()
        option(R.string.action_go_to_artist).assertIsEnabled()

        // Only «Edit metadata» is still to come.
        compose.onNode(hasText(uiText(R.string.action_edit_metadata)) and hasText(uiText(R.string.coming_soon))).assertExists()
        option(R.string.action_edit_metadata).assertIsNotEnabled()
        assertEquals(1, compose.onAllNodes(hasText(uiText(R.string.coming_soon))).fetchSemanticsNodes().size)
    }

    @Test
    fun aSongNotInTheLibraryHasNowhereToGo() {
        playback = playing(queenHit, id = "not-in-library")
        show()
        openMenu()
        option(R.string.action_go_to_album).assertIsNotEnabled()
        option(R.string.action_go_to_artist).assertIsNotEnabled()
    }

    @Test
    fun backToNowPlayingItIsTheSameSongQueueAndTimer() {
        show()
        goTo(R.string.action_go_to_album)
        compose.waitUntil(5_000) { shown("We Will Rock You") }
        compose.onNode(hasText(uiText(R.string.action_now_playing)) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { nowPlayingOpen() }
        assertTrue("the same song", shown("We Will Rock You"))
        assertTrue("the same queue", shown(InstrumentationRegistry.getInstrumentation().targetContext.resources.getQuantityString(R.plurals.library_track_count, 2, 2)))
        openMenu()
        compose.onNode(hasText(uiText(R.string.sleep_timer_pauses_at_end))).assertExists()
        assertEquals(emptyList<String>(), calls)
    }
}
