package com.nezhlabs.nezh.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.TrackSection
import com.nezhlabs.nezh.library.db.FavoriteEntity
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Favorites in the song menus (the label follows the favorites at once) and their page at the top
 * of Playlists: title order, unavailable songs dimmed, playing and shuffling.
 */
@RunWith(AndroidJUnit4::class)
class FavoritesUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
    private val tracks = listOf("Alfa", "Bravo", "Charlie").map {
        Track(id = "id-$it", documentUri = "content://t/$it", title = it, relativePath = "f/$it.mp3", folder = FolderKey("t", "f"))
    }
    private val library = LibraryState(loaded = true, tracks = tracks, sections = listOf(TrackSection("A", 0, 1), TrackSection("B", 1, 1), TrackSection("C", 2, 1)))

    private var favorites by mutableStateOf(emptyList<FavoriteEntity>())
    private val calls = mutableListOf<String>()

    private val actions = FavoriteActions(
        onAdd = { track ->
            calls += "add ${track.title}"
            favorites = favorites + FavoriteEntity(track.id, track.title, null, null, null, 0)
        },
        onRemove = { track ->
            calls += "remove ${track.title}"
            favorites = favorites.filterNot { it.trackId == track.id }
        },
        onPlay = { rows, start -> calls += "play ${rows.map { it.track.title }} from $start" },
        onShuffle = { rows -> calls += "shuffle ${rows.filter { it.available }.map { it.track.title }}" },
    )

    private fun favorite(title: String, id: String = "id-$title") = FavoriteEntity(id, title, "Artista", null, null, 0)

    private fun provided(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            NezhTheme {
                val shown = remember(favorites) { Favorites(favorites, actions) }
                CompositionLocalProvider(LocalFavorites provides shown) { content() }
            }
        }
    }

    private fun showMusic() = provided {
        LibrarySongList(
            library = library,
            currentMediaId = null,
            onTrackClick = {},
            onShuffleAll = {},
            onPlayNext = {},
            onAddToQueue = {},
            listState = LazyListState(),
        )
    }

    private fun showPlaylists() = provided {
        PlaylistsSection(
            library = library,
            currentMediaId = null,
            backEnabled = true,
            actions = PlaylistActions(onUnavailable = { calls += "unavailable" }),
            onPlayNext = { calls += "next ${it.title}" },
            onAddToQueue = {},
            onAddToPlaylist = {},
        )
    }

    private fun openMenu(title: String) {
        compose.onNodeWithContentDescription(uiText(R.string.action_track_options, title)).performClick()
        compose.waitForIdle()
    }

    private fun count(n: Int) = resources.getQuantityString(R.plurals.library_track_count, n, n)

    @Test
    fun theSongMenuAddsAndRemovesAndItsLabelFollowsAtOnce() {
        showMusic()
        openMenu("Bravo")
        compose.onNodeWithText(uiText(R.string.action_remove_from_favorites)).assertDoesNotExist()
        compose.onNodeWithText(uiText(R.string.action_add_to_favorites)).performClick()
        compose.waitForIdle()

        openMenu("Bravo")
        compose.onNodeWithText(uiText(R.string.action_add_to_favorites)).assertDoesNotExist()
        compose.onNodeWithText(uiText(R.string.action_remove_from_favorites)).performClick()
        compose.waitForIdle()

        openMenu("Bravo")
        compose.onNodeWithText(uiText(R.string.action_add_to_favorites)).assertExists()
        assertEquals(listOf("add Bravo", "remove Bravo"), calls)
    }

    @Test
    fun favoritesIsTheFirstRowOfPlaylistsAndOpensInTitleOrderWithUnavailableSongsDimmed() {
        favorites = listOf(favorite("Charlie"), favorite("Perdida", id = "gone"), favorite("Alfa"))
        showPlaylists()
        compose.onNode(hasText(uiText(R.string.favorites)) and hasText(count(3))).assertExists()
        compose.onNodeWithText(uiText(R.string.playlists_new)).assertExists()
        compose.onNodeWithText(uiText(R.string.favorites)).performClick()
        compose.waitForIdle()

        val titles = listOf("Alfa", "Charlie", "Perdida")
        val tops = titles.map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("title order", tops.sorted(), tops)
        compose.onNode(hasText("Perdida", substring = true) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, uiText(R.string.track_unavailable)))
            .assertExists()

        compose.onNodeWithText("Charlie").performClick()
        compose.onNodeWithText("Perdida").performClick()
        compose.onNodeWithText(uiText(R.string.collection_shuffle_all)).performClick()
        assertEquals(
            listOf("play [Alfa, Charlie, Perdida] from id-Charlie", "unavailable", "shuffle [Alfa, Charlie]"),
            calls,
        )
    }

    @Test
    fun anUnavailableFavoriteCanOnlyBeRemovedAndItsQueueActionsOnlyNotify() {
        favorites = listOf(favorite("Perdida", id = "gone"))
        showPlaylists()
        compose.onNodeWithText(uiText(R.string.favorites)).performClick()
        compose.waitForIdle()
        openMenu("Perdida")
        compose.onNodeWithText(uiText(R.string.action_play_next)).performClick()
        openMenu("Perdida")
        compose.onNodeWithText(uiText(R.string.action_remove_from_favorites)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(uiText(R.string.favorites_empty)).assertExists()
        compose.onNode(hasText(count(0))).assertExists()
        assertEquals(listOf("unavailable", "remove Perdida"), calls)
    }

    @Test
    fun aFavoriteAddedElsewhereAppearsOnTheOpenPageAndBackReturnsToTheList() {
        showPlaylists()
        compose.onNodeWithText(uiText(R.string.favorites)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(uiText(R.string.favorites_empty)).assertExists()
        favorites = listOf(favorite("Bravo"))
        compose.waitForIdle()
        compose.onNodeWithText("Bravo").assertExists()
        compose.onAllNodesWithText(uiText(R.string.favorites_empty)).fetchSemanticsNodes().let { assertEquals(0, it.size) }

        compose.onNodeWithContentDescription(uiText(R.string.action_back)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(uiText(R.string.playlists_new)).assertExists()
        compose.onNode(hasText(uiText(R.string.favorites)) and hasText(count(1))).assertExists()
    }
}
