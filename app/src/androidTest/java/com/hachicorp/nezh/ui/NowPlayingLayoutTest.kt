package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Now Playing layout: the cover edge to edge (square, shrinking only when height is short), right-aligned title/artist/album, lyrics as before. */
@RunWith(AndroidJUnit4::class)
class NowPlayingLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    private val playback = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED, currentIndex = 0, currentMediaId = "m", currentTitle = "Título", currentArtist = "Artista", currentAlbum = "Álbum",
    )

    private fun show(width: Dp, height: Dp, lyrics: String? = null) {
        compose.setContent {
            NezhTheme {
                // requiredSize: the test sizes must not depend on the device screen (1000 dp is taller than most).
                Box(Modifier.requiredSize(width, height)) {
                    NowPlayingScreen(
                        playback = playback,
                        library = LibraryState(loaded = true),
                        actions = PlayerActions(),
                        support = NowPlayingSupport(currentDocument = { Uri.parse("content://t/doc") }, loadLyrics = { lyrics }),
                        onClose = {},
                    )
                }
            }
        }
    }

    private fun near(a: Dp, b: Dp) = abs(a.value - b.value) <= 1f

    @Test
    fun withRoomTheCoverSpansTheWholeWidthAsASquare() {
        show(360.dp, 1000.dp)
        val cover = compose.onNodeWithContentDescription(uiText(R.string.lyrics_show)).getUnclippedBoundsInRoot()
        assertTrue("edge to edge: left ${cover.left}", near(cover.left, 0.dp))
        assertTrue("edge to edge: right ${cover.right}", near(cover.right, 360.dp))
        assertTrue("square: ${cover.right - cover.left} x ${cover.bottom - cover.top}", near(cover.right - cover.left, cover.bottom - cover.top))
    }

    @Test
    fun withoutRoomTheCoverShrinksStaysSquareAndInsideTheScreen() {
        show(360.dp, 560.dp)
        val cover = compose.onNodeWithContentDescription(uiText(R.string.lyrics_show)).getUnclippedBoundsInRoot()
        val side = cover.right - cover.left
        assertTrue("shrinks below the width: $side", side < 360.dp)
        assertTrue("square", near(side, cover.bottom - cover.top))
        assertTrue("centered", near(cover.left, 360.dp - cover.right))
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        assertTrue("inside the screen", cover.left >= root.left && cover.right <= root.right && cover.top >= root.top && cover.bottom <= root.bottom)
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(text, substring = true)).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun titleArtistAndAlbumAreRightAligned() {
        show(360.dp, 1000.dp)
        for (text in listOf("Título", "Artista", "Álbum")) {
            val layout = layoutOf(text)
            val width = layout.size.width.toFloat()
            assertTrue("$text ends at the right edge", abs(layout.getLineRight(0) - width) <= 2f)
            assertTrue("$text does not start at the left edge", layout.getLineLeft(0) > 2f)
        }
    }

    @Test
    fun lyricsKeepTheirDefaultStartAlignment() {
        show(360.dp, 1000.dp, lyrics = "Hola\nUna línea más larga")
        compose.onNodeWithContentDescription(uiText(R.string.lyrics_show)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Hola", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val layout = layoutOf("Hola")
        assertEquals("line breaks kept", 2, layout.lineCount)
        assertTrue("short line starts at the left edge", layout.getLineLeft(0) <= 2f)
        assertTrue("long line starts at the left edge", layout.getLineLeft(1) <= 2f)
    }
}
