package com.hachicorp.nezh.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackSection
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A song's options menu: exactly "play next" and "add to queue" (tapping the song already plays it). */
@RunWith(AndroidJUnit4::class)
class LibrarySongMenuTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tracks = listOf("A1", "A2", "A3").map { Track(id = "id-$it", documentUri = "content://t/$it", title = it, relativePath = "f/$it.mp3", folder = FolderKey("t", "f")) }
    private val library = LibraryState(loaded = true, tracks = tracks, sections = listOf(TrackSection("A", 0, 3)))

    private val playedNext = mutableListOf<String>()
    private val added = mutableListOf<String>()
    private val tapped = mutableListOf<Int>()

    private fun show() {
        compose.setContent {
            NezhTheme {
                LibrarySongList(
                    library = library,
                    currentMediaId = null,
                    onTrackClick = { tapped += it },
                    onShuffleAll = {},
                    onPlayNext = { playedNext += it.title },
                    onAddToQueue = { added += it.title },
                    listState = LazyListState(),
                )
            }
        }
    }

    private fun openMenu(title: String) {
        compose.onNodeWithContentDescription(context.getString(R.string.action_track_options, title)).performClick()
        compose.waitForIdle()
    }

    @Test
    fun theMenuHasExactlyPlayNextAddToQueueAndAddToPlaylist() {
        show()
        openMenu("A2")
        compose.onAllNodes(hasAnyAncestor(isPopup()) and hasClickAction()).assertCountEquals(3)
        compose.onNodeWithText(context.getString(R.string.action_play_next)).assertExists()
        compose.onNodeWithText(context.getString(R.string.action_add_to_queue)).assertExists()
        compose.onNodeWithText(context.getString(R.string.action_add_to_playlist)).assertExists()
        compose.onAllNodesWithText(context.getString(R.string.action_play)).assertCountEquals(0)
    }

    @Test
    fun eachActionActsOnItsSongAndClosesTheMenu() {
        show()
        openMenu("A2")
        compose.onNodeWithText(context.getString(R.string.action_play_next)).performClick()
        compose.waitForIdle()
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        openMenu("A3")
        compose.onNodeWithText(context.getString(R.string.action_add_to_queue)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("A2"), playedNext)
        assertEquals(listOf("A3"), added)
        assertEquals("the songs were not played", emptyList<Int>(), tapped)
    }
}
