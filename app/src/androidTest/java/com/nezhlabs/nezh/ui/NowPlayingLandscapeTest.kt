package com.nezhlabs.nezh.ui

import android.app.UiAutomation
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.playback.TechnicalInfo
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Now Playing with the device actually turned to landscape: the cover on the left (square, as tall
 * as the screen allows), title, position and transport on the right; the cover keeps its gestures
 * and lyrics, the queue still opens from its strip, and a short window scrolls to its controls.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingLandscapeTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private var nextTracks = 0
    private var playPauses = 0
    private val playback = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED,
        queue = QueueSnapshot.of(listOf(QueueItem("1", "Primera de la cola"), QueueItem("2", "Segunda de la cola"))),
        currentIndex = 0, currentMediaId = "1", currentTitle = "Título", currentArtist = "Artista", currentAlbum = "Álbum",
        canSkipToNext = true, canSkipToPreviousTrack = true, showPlayButton = false,
    )
    /** As many rows as the technical information has for a typical file. */
    private val info = TechnicalInfo(
        stream = listOf("Codec" to "FLAC", "Codec ID" to "audio/flac", "Container" to "FLAC stream", "Sample rate" to "44.1 kHz", "Bit depth" to "16 bits", "Channels" to "2 (stereo)", "Duration" to "4:05"),
        file = listOf("File format" to "FLAC file", "Size" to "28.4 MB", "File" to "Music/Artist/Album/01 Song.flac"),
    )
    private val lyrics = "Hola\nUna línea de la canción tan larga que no cabe en el ancho de la portada y se parte en varias"

    @Before
    fun turnToLandscape() {
        automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
    }

    @After
    fun turnBack() {
        automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    @androidx.compose.runtime.Composable
    private fun Screen(size: DpSize?) {
        NezhTheme {
            Box(if (size == null) Modifier.fillMaxSize() else Modifier.requiredSize(size)) {
                NowPlayingScreen(
                    playback = playback,
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(onNextTrack = { nextTracks++ }, onPlayPause = { playPauses++ }),
                    support = NowPlayingSupport(currentDocument = { Uri.parse("content://t/doc") }, loadLyrics = { lyrics }, technicalInfo = { info }),
                    onClose = {},
                )
            }
        }
    }

    private fun show(size: DpSize? = null) {
        compose.setContent { Screen(size) }
        compose.waitForIdle()
    }

    private fun near(a: Dp, b: Dp) = abs(a.value - b.value) <= 1f
    private fun cover() = compose.onNodeWithContentDescription(uiText(R.string.lyrics_show))
    // The cover, lyrics shown or not: its description plus custom actions (rewind / fast-forward).
    // The lyrics' close button shares the description; the queue rows have custom actions too.
    private fun coverAnyState() = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions) and
            (hasContentDescription(uiText(R.string.lyrics_show)) or hasContentDescription(uiText(R.string.lyrics_hide))),
    )
    private fun bounds(description: Int): DpRect = compose.onNodeWithContentDescription(uiText(description)).getUnclippedBoundsInRoot()

    /** What sits beside the cover: the header's buttons, the position and the whole transport. */
    private val controls = listOf(
        R.string.action_back_to_library, R.string.now_playing_options, R.string.seek_description,
        R.string.action_shuffle, R.string.action_previous, R.string.action_pause, R.string.action_next, R.string.action_repeat,
    )

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(text, substring = true)).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun theCoverGoesLeftSquareAndAsTallAsItCanAndEverythingElseToItsRight() {
        show()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val cover = cover().getUnclippedBoundsInRoot()
        val side = cover.right - cover.left
        assertTrue("square: $side x ${cover.bottom - cover.top}", near(side, cover.bottom - cover.top))
        assertTrue("on the left: ${cover.left}", near(cover.left, root.left))
        assertTrue("as tall as the screen above the queue strip: $side", near(side, root.bottom - root.top - 56.dp))
        assertTrue("at most half the width", side <= (root.right - root.left) / 2 + 1.dp)
        for (id in controls) {
            compose.onNodeWithContentDescription(uiText(id)).assertIsDisplayed()
            val b = bounds(id)
            assertTrue("${uiText(id)} right of the cover", b.left >= cover.right - 1.dp)
            assertTrue("${uiText(id)} inside the screen", b.right <= root.right + 1.dp && b.bottom <= root.bottom + 1.dp && b.top >= root.top - 1.dp)
        }
        for (text in listOf("Título", "Artista", "Álbum")) {
            compose.onNodeWithText(text).assertIsDisplayed()
            assertTrue("$text right of the cover", compose.onNodeWithText(text).getUnclippedBoundsInRoot().left >= cover.right - 1.dp)
        }
        compose.onNodeWithText(uiText(R.string.queue_sheet_title)).assertIsDisplayed()
    }

    @Test
    fun theControlsAndTheCoverGesturesStillWork() {
        show()
        compose.onNodeWithContentDescription(uiText(R.string.action_pause)).performClick()
        assertEquals(1, playPauses)

        // The center third: the lyrics, centered line by line; again: hidden.
        cover().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Hola", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val layout = layoutOf("Hola")
        val width = layout.size.width.toFloat()
        assertTrue("the long line wraps", layout.lineCount >= 3)
        for (line in 0 until layout.lineCount) {
            assertTrue("line $line centered", abs(layout.getLineLeft(line) - (width - layout.getLineRight(line))) <= 2f)
        }
        coverAnyState().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Hola", substring = true)).fetchSemanticsNodes().isEmpty() }

        // A swipe to the left: the next track.
        cover().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(1, nextTracks)
    }

    /** The queue opens from its strip; the sheet keeps Material's maximum width, centered. */
    @Test
    fun theQueueOpensFromItsStrip() {
        show()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val strip = compose.onNodeWithText(uiText(R.string.queue_sheet_title))
        strip.performTouchInput { swipe(center, Offset(center.x, center.y - 600f), durationMillis = 300) }
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Segunda de la cola").assertIsDisplayed() }.isSuccess
        }
        val handle = strip.getUnclippedBoundsInRoot()
        assertTrue("up to 640 dp wide: ${handle.right - handle.left}", handle.right - handle.left <= 640.dp)
        assertTrue("centered", near(handle.left - root.left, root.right - handle.right))
    }

    /** A window too short for everything beside the cover: the right side scrolls, nothing is cut. */
    @Test
    fun aShortWindowScrollsToItsControls() {
        show(DpSize(640.dp, 300.dp))
        val cover = cover().getUnclippedBoundsInRoot()
        assertTrue("square and as tall as the area above the strip", near(cover.right - cover.left, 244.dp) && near(cover.bottom - cover.top, 244.dp))
        for (id in controls.reversed() + controls) {
            compose.onNodeWithContentDescription(uiText(id)).performScrollTo().assertIsDisplayed()
            assertTrue("${uiText(id)} right of the cover", bounds(id).left >= cover.right - 1.dp)
        }
    }

    /** A rotation brings Now Playing back in the other arrangement: the lyrics stay open. */
    @Test
    fun theLyricsStayOpenWhenTheArrangementChanges() {
        var wide = false
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen(if (wide) DpSize(780.dp, 340.dp) else DpSize(360.dp, 800.dp)) }
        val narrowCover = cover().getUnclippedBoundsInRoot()
        assertTrue("above the details, edge to edge", near(narrowCover.right - narrowCover.left, 360.dp))
        // The portrait area is taller than this window: opened as accessibility services do.
        cover().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Hola", substring = true)).fetchSemanticsNodes().isNotEmpty() }

        wide = true
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Hola", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val wideCover = coverAnyState().getUnclippedBoundsInRoot()
        assertTrue("beside the details now: ${wideCover.right - wideCover.left}", near(wideCover.right - wideCover.left, 284.dp))
    }

    /** A phone in landscape: every row of the technical information can be brought on screen. */
    @Test
    fun theTechnicalInformationCanBeReadWholeInLandscape() {
        show()
        compose.onNodeWithContentDescription(uiText(R.string.now_playing_options)).performClick()
        compose.onNodeWithText(uiText(R.string.action_technical_info)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("44.1 kHz")).fetchSemanticsNodes().isNotEmpty() }
        // As a user does: the sheet opens half way; a swipe up opens it whole.
        compose.onNodeWithText(uiText(R.string.action_technical_info)).performTouchInput { swipe(center, Offset(center.x, center.y - 800f), durationMillis = 300) }
        compose.waitForIdle()
        val last = info.file.last().second
        val lastShownBeforeScrolling = runCatching { compose.onNodeWithText(last).assertIsDisplayed() }.isSuccess
        for ((_, value) in info.stream + info.file) {
            try {
                compose.onNodeWithText(value).performScrollTo().assertIsDisplayed()
            } catch (e: AssertionError) {
                throw AssertionError("$value cannot be reached (last row shown before scrolling: $lastShownBeforeScrolling)", e)
            }
        }
    }
}
