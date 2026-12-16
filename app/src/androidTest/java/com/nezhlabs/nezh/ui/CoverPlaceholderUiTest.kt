package com.nezhlabs.nezh.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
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
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * The placeholder chosen in Más › Tema, where covers are missing: the song rows and Now Playing
 * show it, a real cover is untouched, and a new choice shows at once. Read back from the screen
 * (captureToImage: API 26+; the vectors themselves are checked on every API in MusicPlaceholderTest).
 */
@RunWith(AndroidJUnit4::class)
class CoverPlaceholderUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val accent = AccentHex.of(0x3A7D45)
    private val outline = 0xFF23272E.toInt() // the illustrations' outline ink, never recoloured
    private val coverColor = 0xFFFF00FF.toInt()
    private val folder = FolderKey("p", "Music")

    private lateinit var library: LibraryState
    private var placeholder by mutableStateOf(CoverPlaceholder.NOTE)

    @Before
    fun setUp() {
        assumeTrue("captureToImage needs API 26", Build.VERSION.SDK_INT >= 26)
        // A real cover: a magenta square in a file, as the artwork cache keeps them.
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "cover-placeholder-test.png")
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(coverColor) }.let { b -> file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val withCover = Track(id = "a", documentUri = "content://p/a", title = "Alpha con carátula", relativePath = "Music/a.mp3", folder = folder, artworkUri = android.net.Uri.fromFile(file).toString())
        val without = Track(id = "b", documentUri = "content://p/b", title = "Beta sin carátula", relativePath = "Music/b.mp3", folder = folder)
        library = TitleOrder.sort(listOf(withCover, without)).let { (sorted, sections) ->
            LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
        }
    }

    private fun show(playing: Track? = null) {
        val playback = if (playing == null) PlaybackUiState() else PlaybackUiState(
            connection = ConnectionStatus.CONNECTED,
            queue = QueueSnapshot.of(listOf(QueueItem(playing.id, playing.title, entryId = "e", artworkUri = playing.artworkUri))),
            currentIndex = 0, currentMediaId = playing.id, currentTitle = playing.title, showPlayButton = false,
        )
        compose.setContent {
            NezhTheme(ThemeSettings(appearance = Appearance.LIGHT, accentMode = AccentMode.CUSTOM, custom = accent)) {
                CompositionLocalProvider(LocalCoverPlaceholder provides placeholder) {
                    PlayerScreen(playback = playback, library = library, actions = PlayerActions(), sections = SectionSettings(SectionLayout.Default, lastVisited = Section.MUSIC))
                }
            }
        }
        compose.waitForIdle()
    }

    private fun row(title: String) = compose.onNode(hasText(title) and hasClickAction())

    private data class Pixels(val accent: Int, val outline: Int, val cover: Int)

    private fun pixels(node: SemanticsNodeInteraction): Pixels {
        val image = node.captureToImage().asAndroidBitmap()
        var a = 0; var o = 0; var c = 0
        for (x in 0 until image.width) for (y in 0 until image.height) {
            val p = image.getPixel(x, y)
            if (near(p, 0xFF000000.toInt() or accent.rgb)) a++
            if (near(p, outline)) o++
            if (near(p, coverColor)) c++
        }
        return Pixels(a, o, c)
    }

    private fun near(p: Int, q: Int) = (0..3).all { abs((p shr (it * 8) and 0xFF) - (q shr (it * 8) and 0xFF)) <= 2 }

    @Test
    fun aSongRowWithoutCoverShowsTheChosenIllustrationAndARealCoverIsUntouched() {
        placeholder = CoverPlaceholder.VINYL_RECORD
        show()
        compose.waitUntil(5_000) { pixels(row("Alpha con carátula")).cover > 100 }
        val without = pixels(row("Beta sin carátula"))
        assertTrue("the vinyl's label in the accent: $without", without.accent > 20)
        assertTrue("its outlines kept (not a tint): $without", without.outline > 20)
        val with = pixels(row("Alpha con carátula"))
        assertEquals("a real cover: no placeholder over it", 0, with.accent)
    }

    @Test
    fun theNoteIsTheDefaultAndANewChoiceShowsAtOnce() {
        show()
        val note = pixels(row("Beta sin carátula"))
        assertEquals("the note: no accent, no illustration outline", 0, note.accent)
        assertEquals(0, note.outline)

        compose.runOnIdle { placeholder = CoverPlaceholder.USB_1000_HITS }
        compose.waitForIdle()
        val usb = pixels(row("Beta sin carátula"))
        assertTrue("the USB in the accent: $usb", usb.accent > 20 && usb.outline > 20)
    }

    @Test
    fun nowPlayingWithoutCoverShowsTheChosenIllustration() {
        placeholder = CoverPlaceholder.MINIDISC
        val song = library.tracks.single { it.artworkUri == null }
        show(playing = song)
        compose.onNode(hasText(uiText(R.string.action_now_playing)) and hasClickAction()).performClick()
        val cover = compose.onNode(hasContentDescription(uiText(R.string.lyrics_show)))
        compose.waitUntil(5_000) { pixels(cover).accent > 100 }
        assertTrue(pixels(cover).outline > 100)

        compose.runOnIdle { placeholder = CoverPlaceholder.NOTE }
        compose.waitForIdle()
        assertEquals("back to the note", 0, pixels(cover).accent)
    }

    /**
     * With the lyrics open, a song without a cover keeps its placeholder under them, darkened as a
     * cover is (the lyrics' 66 % black over it), not hidden (which left a black square).
     */
    @Test
    fun underTheLyricsThePlaceholderIsDarkenedLikeACover() {
        placeholder = CoverPlaceholder.MINIDISC
        show(playing = library.tracks.single { it.artworkUri == null })
        compose.onNode(hasText(uiText(R.string.action_now_playing)) and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(uiText(R.string.lyrics_show))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasContentDescription(uiText(R.string.lyrics_show))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(uiText(R.string.lyrics_hide))).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        // The accent behind 66 % black: each channel at 34 %.
        val darkened = 0xFF000000.toInt() or (listOf(16, 8, 0).fold(0) { acc, shift -> acc or (((accent.rgb shr shift and 0xFF) * 0.34f).toInt() shl shift) })
        // The whole screen: «Hide lyrics» names both the cover and the lyrics' close button.
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        var n = 0
        for (x in 0 until image.width) for (y in 0 until image.height) if ((0..2).all { abs((image.getPixel(x, y) shr (it * 8) and 0xFF) - (darkened shr (it * 8) and 0xFF)) <= 3 }) n++
        assertTrue("the darkened illustration shows under the lyrics: $n px", n > 100)
    }
}
