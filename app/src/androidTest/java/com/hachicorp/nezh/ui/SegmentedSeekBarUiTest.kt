package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Now Playing's segmented seek bar, with a stand-in player: what it shows for a position (segments
 * in the theme's accent and neutral colors), how it follows the position, and how taps, drags and
 * the accessibility action seek. Explicit test color schemes stand for the device's theme.
 */
@RunWith(AndroidJUnit4::class)
class SegmentedSeekBarUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val seek = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.seek_description)

    // Read by the screen on the main thread, set by the test thread.
    @Volatile private var position = 0L
    @Volatile private var durationMs = DURATION
    private val seeks = java.util.Collections.synchronizedList(ArrayList<Long>())

    private var scheme by mutableStateOf(GREEN)

    private val playback = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED, currentIndex = 0, currentMediaId = "m", currentTitle = "Título", showPlayButton = false,
    )

    private fun show() {
        compose.setContent {
            MaterialTheme(colorScheme = scheme) {
                NowPlayingScreen(
                    playback = playback,
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(),
                    support = NowPlayingSupport(
                        positionMs = { position },
                        durationMs = { durationMs },
                        seekTo = { seeks += it; position = it },
                        currentDocument = { Uri.parse("content://t/doc") },
                        loadLyrics = { null },
                    ),
                    onClose = {},
                )
            }
        }
    }

    private fun bar() = compose.onNodeWithContentDescription(seek)

    private fun progress(): Float = bar().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun waitForProgress(expected: Float) =
        compose.waitUntil(5_000) { abs(progress() - expected) < 1e-3f }

    /** The number of segments the bar has at its current width. */
    private fun segments(): Int {
        val width = bar().fetchSemanticsNode().size.width.toFloat()
        return with(compose.density) { segmentCount(width, SeekBarSegments.width.toPx(), SeekBarSegments.gap.toPx()) }
    }

    /** (played, pending) segments as drawn in [played] and [pending] colors. */
    private fun drawnSegments(played: Color = scheme.primary, pending: Color = scheme.outlineVariant) =
        SeekBarPixels.segmentRuns(bar().captureToImage(), played, pending)

    private fun assertNear(expected: Long, actual: Long) =
        assertTrue("expected about $expected, got $actual", abs(expected - actual) <= DURATION / 100)

    @Test
    fun theSegmentsShowThePlayersPosition() {
        position = DURATION / 4
        show()
        waitForProgress(0.25f)
        val n = segments()
        assertTrue("enough segments to read the progress: $n", n >= 30)
        compose.waitForIdle()
        assertEquals(playedSegments(position.toFloat() / DURATION, n) to n - playedSegments(position.toFloat() / DURATION, n), drawnSegments())
    }

    @Test
    fun theTouchAreaIsComfortableAndSpansTheWidth() {
        show()
        val node = bar().fetchSemanticsNode()
        with(compose.density) { assertTrue("touch height ${node.size.height.toDp()}", node.size.height.toDp() >= 48.dp) }
        // The bar adapts to the available width: the screen minus Now Playing's 24 dp side margins.
        val screen = compose.onRoot().fetchSemanticsNode().size.width
        val expected = screen - with(compose.density) { 48.dp.roundToPx() }
        assertTrue("bar ${node.size.width} px, expected about $expected px", abs(node.size.width - expected) <= 2)
    }

    @Test
    fun theBarFollowsThePositionWhilePlaying() {
        position = 0L
        show()
        waitForProgress(0f)
        assertEquals(0 to segments(), drawnSegments())
        position = DURATION / 2
        waitForProgress(0.5f)
        compose.waitForIdle()
        val n = segments()
        assertEquals(playedSegments(0.5f, n) to n - playedSegments(0.5f, n), drawnSegments())
        position = DURATION
        waitForProgress(1f)
        compose.waitForIdle()
        assertEquals(n to 0, drawnSegments())
    }

    @Test
    fun aTapSeeksOnceToTheTouchedPlace() {
        position = 0L
        show()
        waitForProgress(0f)
        bar().performTouchInput { click(Offset(width * 0.25f, centerY)) }
        compose.waitForIdle()
        assertEquals(1, seeks.size)
        assertNear(DURATION / 4, seeks[0])
        waitForProgress(seeks[0].toFloat() / DURATION)
    }

    @Test
    fun aDragShowsTheTimeUnderTheFingerAndSeeksOnceWhenReleased() {
        position = 0L
        show()
        waitForProgress(0f)
        bar().performTouchInput {
            down(Offset(width * 0.1f, centerY))
            moveTo(Offset(width * 0.35f, centerY))
            moveTo(Offset(width * 0.6f, centerY))
        }
        compose.waitForIdle()
        // 60 % of 4:01 is 2:24.6; the elapsed time follows the finger, the bar too, and nothing is sought yet.
        compose.onNodeWithText("2:24").assertExists()
        assertEquals(0.6f, progress(), 0.01f)
        assertTrue(seeks.isEmpty())
        bar().performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, seeks.size)
        assertNear(DURATION * 6 / 10, seeks[0])
    }

    @Test
    fun aDragThatIsCancelledSeeksNothingAndShowsThePlayersPositionAgain() {
        position = 30_000L
        show()
        waitForProgress(30_000f / DURATION)
        bar().performTouchInput {
            down(Offset(width * 0.1f, centerY))
            moveTo(Offset(width * 0.8f, centerY))
            cancel()
        }
        compose.waitForIdle()
        assertTrue(seeks.isEmpty())
        waitForProgress(30_000f / DURATION)
        compose.onNodeWithText("0:30").assertExists()
    }

    @Test
    fun withoutADurationTheBarIsDisabledAndInert() {
        durationMs = 0L
        show()
        bar().assertIsNotEnabled()
        bar().performTouchInput { click(Offset(width * 0.5f, centerY)) }
        compose.waitForIdle()
        assertTrue(seeks.isEmpty())
        assertEquals(0 to segments(), drawnSegments())
    }

    @Test
    fun theAccessibilityActionSeeks() {
        position = 0L
        show()
        waitForProgress(0f)
        bar().performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        compose.waitForIdle()
        assertEquals(1, seeks.size)
        assertNear(DURATION / 2, seeks[0])
    }

    @Test
    fun playedSegmentsTakeTheThemesAccentAndFollowItWhenItChanges() {
        position = DURATION / 2
        show()
        waitForProgress(0.5f)
        compose.waitForIdle()
        val n = segments()
        val half = playedSegments(0.5f, n)
        assertEquals(half to n - half, drawnSegments(GREEN.primary, GREEN.outlineVariant))
        scheme = BLUE
        compose.waitForIdle()
        assertEquals(half to n - half, drawnSegments(BLUE.primary, BLUE.outlineVariant))
        assertEquals(0 to 0, drawnSegments(GREEN.primary, GREEN.outlineVariant))
    }

    private companion object {
        /** 4:01, so 60 % is 2:24.6 and not on a second boundary. */
        const val DURATION = 241_000L

        val GREEN = lightColorScheme(
            primary = Color(0xFF1B8A3A), outlineVariant = Color(0xFF9A9A9A), background = Color.White, surface = Color.White,
        )
        val BLUE = lightColorScheme(
            primary = Color(0xFF1E5BD8), outlineVariant = Color(0xFFB0B0B0), background = Color.White, surface = Color.White,
        )
    }
}
