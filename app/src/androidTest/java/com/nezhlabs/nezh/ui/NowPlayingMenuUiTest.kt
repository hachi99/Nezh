package com.nezhlabs.nezh.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.db.FavoriteEntity
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.playback.TechnicalInfo
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Now Playing's ⋮ menu: what it offers, what each option does, and that it touches nothing else. */
@RunWith(AndroidJUnit4::class)
class NowPlayingMenuUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val song = Track(id = "id1", documentUri = "content://t/1", title = "Song 1", relativePath = "f/1.mp3", folder = FolderKey("t", "f"), artist = "Artist")
    private val calls = mutableListOf<String>()
    private var favoriteList by mutableStateOf(emptyList<FavoriteEntity>())
    private val favoriteActions = FavoriteActions(
        onAdd = { calls += "favorite ${it.title}"; favoriteList = favoriteList + FavoriteEntity(it.id, it.title, null, null, null, 0) },
        onRemove = { calls += "unfavorite ${it.title}"; favoriteList = favoriteList.filterNot { f -> f.trackId == it.id } },
    )

    /** Every player action records itself: the menu must call none of them. */
    private val actions = PlayerActions(
        onPlayPause = { calls += "play/pause" },
        onNext = { calls += "next" },
        onPrevious = { calls += "previous" },
        onNextTrack = { calls += "next" },
        onPreviousTrack = { calls += "previous" },
        onSetSleepTimer = { calls += "timer $it" },
        onQueueItemClick = { calls += "queue $it" },
    )

    private fun show(inLibrary: Boolean = true) {
        val playback = PlaybackUiState(
            connection = ConnectionStatus.CONNECTED,
            queue = QueueSnapshot.of(listOf(QueueItem("id1", "Song 1", entryId = "e1"))),
            currentIndex = 0, currentMediaId = "id1", currentTitle = "Song 1", currentArtist = "Artist", showPlayButton = false,
        )
        val library = LibraryState(loaded = true, tracks = if (inLibrary) listOf(song) else emptyList())
        val support = NowPlayingSupport(technicalInfo = { TechnicalInfo(listOf("Codec" to "FLAC"), emptyList()) })
        compose.setContent {
            NezhTheme {
                val favorites = remember(favoriteList) { Favorites(favoriteList, favoriteActions) }
                NowPlayingScreen(
                    playback = playback,
                    library = library,
                    actions = actions,
                    support = support,
                    onClose = { calls += "close" },
                    favorites = favorites,
                    onAddToPlaylist = { tracks -> calls += "add to playlist ${tracks.map { it.title }}" },
                )
            }
        }
    }

    private fun openMenu() {
        compose.onNodeWithContentDescription(uiText(R.string.now_playing_options)).performClick()
        compose.waitForIdle()
    }

    private fun option(label: Int) = compose.onNode(hasText(uiText(label)) and hasClickAction())
    private fun menuShown() = compose.onAllNodes(hasText(uiText(R.string.action_go_to_album))).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theInfoButtonIsNowTheMenuWithItsSevenOptionsInOrder() {
        show()
        compose.onNodeWithContentDescription(uiText(R.string.action_technical_info)).assertDoesNotExist()
        openMenu()
        val labels = listOf(
            R.string.action_add_to_favorites, R.string.action_add_to_playlist, R.string.action_go_to_album, R.string.action_go_to_artist,
            R.string.sleep_timer, R.string.action_technical_info, R.string.action_edit_metadata,
        )
        val tops = labels.map { compose.onNode(hasText(uiText(it))).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("in this order", tops.sorted(), tops)
        listOf(R.string.action_add_to_favorites, R.string.action_add_to_playlist, R.string.action_go_to_artist, R.string.sleep_timer, R.string.action_technical_info)
            .forEach { option(it).assertIsEnabled() }
        // This song has no album to go to (NowPlayingGoToUiTest goes to them).
        option(R.string.action_go_to_album).assertIsNotEnabled()
        // Only «Edit metadata» is still to come.
        option(R.string.action_edit_metadata).assertIsNotEnabled()
        compose.onNode(hasText(uiText(R.string.action_edit_metadata)) and hasText(uiText(R.string.coming_soon))).assertExists()
        assertEquals(1, compose.onAllNodes(hasText(uiText(R.string.coming_soon))).fetchSemanticsNodes().size)
        assertEquals("opening it touched nothing", emptyList<String>(), calls)
    }

    @Test
    fun disabledOptionsDoNothing() {
        show()
        openMenu()
        listOf(R.string.action_go_to_album, R.string.action_edit_metadata).forEach {
            compose.onNode(hasText(uiText(it))).performClick()
        }
        compose.waitForIdle()
        assertTrue("still open", menuShown())
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun backAndSwipingDownCloseItWithoutTouchingPlayback() {
        show()
        openMenu()
        Espresso.pressBack()
        compose.waitForIdle()
        assertFalse("Back closed it", menuShown())

        openMenu()
        option(R.string.action_add_to_favorites).performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.waitUntil(5_000) { !menuShown() }
        assertEquals("nothing reached the player, Now Playing stayed open", emptyList<String>(), calls)
    }

    @Test
    fun favoritesAddsAndRemovesTheSongPlayingAndItsLabelFollows() {
        show()
        openMenu()
        option(R.string.action_add_to_favorites).performClick()
        // The option acts once the menu has slid away.
        compose.waitUntil(5_000) { calls.size == 1 }
        assertFalse("the option closed the menu", menuShown())
        openMenu()
        option(R.string.action_add_to_favorites).assertDoesNotExist()
        option(R.string.action_remove_from_favorites).performClick()
        compose.waitUntil(5_000) { calls.size == 2 }
        openMenu()
        option(R.string.action_add_to_favorites).assertExists()
        assertEquals(listOf("favorite Song 1", "unfavorite Song 1"), calls)
    }

    @Test
    fun addToPlaylistAsksForTheSongPlaying() {
        show()
        openMenu()
        option(R.string.action_add_to_playlist).performClick()
        compose.waitUntil(5_000) { calls.isNotEmpty() }
        assertEquals(listOf("add to playlist [Song 1]"), calls)
    }

    @Test
    fun aSongNotInTheLibraryCannotBeAddedAnywhere() {
        show(inLibrary = false)
        openMenu()
        option(R.string.action_add_to_favorites).assertIsNotEnabled()
        option(R.string.action_add_to_playlist).assertIsNotEnabled()
        option(R.string.sleep_timer).assertIsEnabled()
        option(R.string.action_technical_info).assertIsEnabled()
    }

    @Test
    fun technicalInformationOpensTheSamePanelAsBefore() {
        show()
        openMenu()
        option(R.string.action_technical_info).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("FLAC")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(uiText(R.string.tech_stream_header)).assertExists()
        assertFalse("only one panel at a time", menuShown())
        Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("FLAC").assertDoesNotExist()
        assertEquals(emptyList<String>(), calls)
    }
}
