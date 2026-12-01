package com.hachicorp.nezh.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackSection
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The "Aleatorio" row: first row of the song list, an action (not a song), and the index still lands on its letters. */
@RunWith(AndroidJUnit4::class)
class LibraryShuffleRowTest {

    @get:Rule
    val compose = createComposeRule()

    /** 30 tracks: A1-A10, C1-C10, M1-M10, already in display order with their sections. */
    private val library = run {
        val tracks = listOf("A", "C", "M").flatMap { letter ->
            (1..10).map { n -> Track(id = "id-$letter$n", documentUri = "content://t/$letter$n", title = "$letter$n", relativePath = "f/$letter$n.mp3", folder = FolderKey("t", "f")) }
        }
        LibraryState(loaded = true, tracks = tracks, sections = listOf(TrackSection("A", 0, 10), TrackSection("C", 10, 10), TrackSection("M", 20, 10)))
    }

    private var shuffles = 0
    private val clickedTracks = mutableListOf<Int>()
    private val listState = LazyListState()

    private fun show() {
        compose.setContent {
            NezhTheme {
                LibrarySongList(
                    library = library,
                    currentMediaId = null,
                    onTrackClick = { clickedTracks += it },
                    onShuffleAll = { shuffles++ },
                    onPlayNext = {},
                    onAddToQueue = {},
                    listState = listState,
                )
            }
        }
    }

    @Test
    fun theShuffleRowIsTheFirstRowAndStartsShuffleAll() {
        show()
        val row = compose.onNodeWithText(uiText(R.string.library_shuffle_all))
        row.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val rowBounds = row.getUnclippedBoundsInRoot()
        val firstHeader = compose.onAllNodesWithText("A").onFirst().getUnclippedBoundsInRoot()
        val firstSong = compose.onNodeWithText("A1").getUnclippedBoundsInRoot()
        assertTrue("Aleatorio above the first letter", rowBounds.bottom <= firstHeader.top)
        assertTrue("Aleatorio above the first song", rowBounds.bottom <= firstSong.top)
        assertEquals("the row is as tall as a song row", SongRowHeight, rowBounds.bottom - rowBounds.top)

        row.performClick()
        compose.waitForIdle()
        assertEquals(1, shuffles)
        assertEquals("not a song: no track was played", emptyList<Int>(), clickedTracks)
    }

    @Test
    fun theAlphabetIndexStillJumpsToTheLetterHeader() {
        show()
        // C is not near the end, so its header can become the first visible row.
        compose.onNodeWithContentDescription(uiText(R.string.index_jump_to, "C")).performClick()
        compose.waitForIdle()
        // Shuffle row + header A + 10 tracks -> header C at 12.
        assertEquals(12, listState.firstVisibleItemIndex)
        compose.onNodeWithText("C1").assertIsDisplayed()
    }
}
