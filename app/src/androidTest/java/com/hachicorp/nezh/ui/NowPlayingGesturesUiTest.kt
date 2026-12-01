package com.hachicorp.nezh.ui

import android.net.Uri
import android.view.ViewConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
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
import java.util.Collections

/**
 * The cover as the deck's control surface, with a stand-in player: a tap in the center third
 * (lyrics), a swipe from anywhere (right: next track, left: previous) and a hold on the left or
 * right third (rewind / fast-forward) are told apart, and one touch never does two of them. Time is the test's own clock, so every scan update is checked
 * against the configured curve.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingGesturesUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)
    private val longPress = ViewConfiguration.getLongPressTimeout().toLong()

    private var nextTracks = 0
    private var previousTracks = 0
    private var playPauses = 0
    private var playback by mutableStateOf(
        PlaybackUiState(
            connection = ConnectionStatus.CONNECTED, currentIndex = 1, currentMediaId = "m1", currentTitle = "Título",
            canSkipToNext = true, canSkipToPreviousTrack = true, showPlayButton = false,
        ),
    )
    private var visible by mutableStateOf(true)

    // The stand-in player: read on the main thread, set by the test.
    @Volatile private var position = 60_000L
    @Volatile private var entry = "e1"
    private val duration = DURATION
    private val seeks = Collections.synchronizedList(ArrayList<Long>())
    private val barSeeks = Collections.synchronizedList(ArrayList<Long>())

    private fun show() {
        compose.setContent {
            MaterialTheme(colorScheme = SCHEME) {
                if (visible) {
                    NowPlayingScreen(
                        playback = playback,
                        library = LibraryState(loaded = true),
                        actions = PlayerActions(
                            // As the player does: the next / previous entry becomes the current one.
                            onNextTrack = { nextTracks++; moveTrack(+1) },
                            onPreviousTrack = { previousTracks++; moveTrack(-1) },
                            onPlayPause = { playPauses++ },
                        ),
                        support = NowPlayingSupport(
                            positionMs = { position },
                            durationMs = { duration },
                            seekTo = { barSeeks += it; position = it },
                            currentEntryId = { entry },
                            seekWithinEntry = { id, ms ->
                                if (id != entry) false else {
                                    seeks += ms
                                    position = ms
                                    true
                                }
                            },
                            currentDocument = { Uri.parse("content://t/doc") },
                            // Each track has its own lyrics, read when they are shown.
                            loadLyrics = { "Letra de ${playback.currentMediaId}" },
                        ),
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun moveTrack(by: Int) {
        val index = playback.currentIndex + by
        playback = playback.copy(currentIndex = index, currentMediaId = "m$index")
        entry = "e$index"
    }

    private fun lyricsOf(mediaId: String) = compose.onAllNodesWithText("Letra de $mediaId").fetchSemanticsNodes().isNotEmpty()

    /** A quick horizontal swipe of 100 dp starting at [xFraction] of the cover's width. */
    private fun swipeFrom(xFraction: Float, toRight: Boolean) = coverAnyState().performTouchInput {
        val start = Offset(width * xFraction, centerY)
        swipe(start, start + Offset(if (toRight) 100.dp.toPx() else -100.dp.toPx(), 0f), 120)
    }

    private fun cover() = compose.onNodeWithContentDescription(text(R.string.lyrics_show))

    /** The cover whether the lyrics are shown or not (the lyrics' close button has no custom actions). */
    private fun coverAnyState() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
    private fun lyricsShown() = compose.onAllNodesWithContentDescription(text(R.string.lyrics_hide)).fetchSemanticsNodes().isNotEmpty()
    private val scanning = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.scan_active))

    // --- Swipes ---------------------------------------------------------------------------------

    @Test
    fun aSwipeRightPlaysTheNextTrackAndIsNeitherATapNorASeek() {
        show()
        cover().performTouchInput { swipeRight() }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(1 to 0, nextTracks to previousTracks)
        assertTrue("a swipe must not open the lyrics", !lyricsShown())
        assertTrue("a swipe must not seek", seeks.isEmpty())
    }

    @Test
    fun aSwipeLeftPlaysThePreviousTrack() {
        show()
        cover().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(0 to 1, nextTracks to previousTracks)
        assertTrue(!lyricsShown())
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun swipesWorkFromEachOfTheThreeZones() {
        show()
        // 0.3: left third, 0.5: center third, 0.7: right third.
        for ((i, x) in listOf(0.3f, 0.5f, 0.7f).withIndex()) {
            swipeFrom(x, toRight = true)
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertEquals("right from $x", (i + 1) to i, nextTracks to previousTracks)
            swipeFrom(x, toRight = false)
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertEquals("left from $x", (i + 1) to (i + 1), nextTracks to previousTracks)
        }
        assertTrue("no swipe opened the lyrics", !lyricsShown())
        assertTrue("no swipe sought", seeks.isEmpty())
    }

    @Test
    fun verticalAndDiagonalMovementsDoNotChangeTheTrack() {
        show()
        // 150 dp up and down, with a little horizontal drift, inside the cover.
        cover().performTouchInput { swipe(center + Offset(0f, 75.dp.toPx()), center + Offset(-20.dp.toPx(), -75.dp.toPx()), 150) }
        cover().performTouchInput { swipe(center + Offset(0f, -75.dp.toPx()), center + Offset(20.dp.toPx(), 75.dp.toPx()), 150) }
        // 100 dp across, 80 dp down: more vertical than half the horizontal distance.
        cover().performTouchInput { swipe(center, center + Offset(-100.dp.toPx(), 80.dp.toPx()), 150) }
        compose.waitForIdle()
        assertEquals(0 to 0, nextTracks to previousTracks)
        assertTrue(!lyricsShown())
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun shortOrSlowMovementsDoNotChangeTheTrack() {
        show()
        cover().performTouchInput { swipe(center, center - Offset(40.dp.toPx(), 0f), 100) } // short
        cover().performTouchInput { swipeRight(durationMillis = 4_000) } // the whole width, slowly
        compose.waitForIdle()
        assertEquals(0 to 0, nextTracks to previousTracks)
        assertTrue("a slow drag that outlasts the long-press time is still not a hold", seeks.isEmpty())
        cover().performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(1 to 0, nextTracks to previousTracks)
    }

    @Test
    fun withNowhereToGoASwipeDoesNothing() {
        playback = playback.copy(canSkipToNext = false, canSkipToPreviousTrack = false)
        show()
        cover().performTouchInput { swipeLeft() }
        cover().performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(0 to 0, nextTracks to previousTracks)
    }

    @Test
    fun eachOfSeveralQuickSwipesAsksOnce() {
        show()
        repeat(3) { cover().performTouchInput { swipeRight(durationMillis = 120) } }
        compose.waitForIdle()
        assertEquals(3 to 0, nextTracks to previousTracks)
    }

    @Test
    fun swipingOutsideTheCoverDoesNotChangeTheTrack() {
        show()
        compose.onNodeWithContentDescription(text(R.string.seek_description)).performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(0 to 0, nextTracks to previousTracks)
    }

    // --- Taps -----------------------------------------------------------------------------------

    @Test
    fun aTapInTheCenterThirdOpensAndClosesTheLyricsAndDoesNothingElse() {
        show()
        cover().performTouchInput { click(Offset(width * 0.5f, centerY)) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertTrue(lyricsShown())
        assertTrue(lyricsOf("m1"))
        coverAnyState().performTouchInput { click(Offset(width * 0.4f, centerY)) }
        compose.waitForIdle()
        assertTrue(!lyricsShown())
        assertEquals(0 to 0, nextTracks to previousTracks)
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun aTapInTheLeftOrRightThirdDoesNothing() {
        show()
        cover().performTouchInput { click(Offset(width * 0.15f, centerY)) }
        cover().performTouchInput { click(Offset(width * 0.85f, centerY)) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertTrue(!lyricsShown())
        assertEquals(0 to 0, nextTracks to previousTracks)
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun aLongPressInTheCenterThirdDoesNothing() {
        position = 100_000L
        show()
        hold(xFraction = 0.5f, ms = 2_000)
        release()
        advance(1_000)
        assertTrue("no seek", seeks.isEmpty())
        assertTrue("no lyrics", !lyricsShown())
        assertEquals(0 to 0, nextTracks to previousTracks)
        cover().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }

    @Test
    fun theLyricsKeepWorkingAcrossSeveralSwipesAndBelongToTheTrackShown() {
        show()
        for (i in 1..3) {
            // Open the lyrics of the track shown, then swipe to the next one with them open.
            coverAnyState().performTouchInput { click() }
            compose.waitForIdle()
            assertTrue("lyrics of m$i", lyricsShown() && lyricsOf("m$i"))
            swipeFrom(0.5f, toRight = true)
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            assertEquals(i to 0, nextTracks to previousTracks)
            // The new track starts with its lyrics closed; none of the previous track's are left.
            assertTrue("m${i + 1} starts without lyrics", !lyricsShown())
            assertTrue(!lyricsOf("m$i"))
        }
        coverAnyState().performTouchInput { click() }
        compose.waitForIdle()
        assertTrue(lyricsOf("m4"))
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun aTapStillTogglesTheLyricsAfterTheTrackChanges() {
        show()
        for (i in 2..4) {
            // Any track change: the screen shows another entry.
            playback = playback.copy(currentIndex = i, currentMediaId = "m$i")
            compose.waitForIdle()
            assertTrue("a new track starts without lyrics", !lyricsShown())
            coverAnyState().performTouchInput { click() }
            compose.waitForIdle()
            assertTrue("the tap opens the lyrics of track $i", lyricsShown())
            coverAnyState().performTouchInput { click() }
            compose.waitForIdle()
            assertTrue("and a second tap closes them (track $i)", !lyricsShown())
        }
    }

    // --- Holds: rewind on the left third, fast-forward on the right ----------------------------

    /** The seeks a hold makes from [from], one per update, following the configured curve. */
    private fun expectedScan(from: Long, forward: Boolean, updates: Int): List<Long> {
        var at = from
        return (0 until updates).map { i -> scanTarget(at, forward, i * TrackScan.UPDATE_INTERVAL_MS, duration).also { at = it } }
    }

    /** Touches the cover at [xFraction] of its width and keeps it down for the long-press time plus [ms]. */
    private fun hold(xFraction: Float, ms: Long) {
        compose.mainClock.autoAdvance = false
        cover().performTouchInput { down(Offset(width * xFraction, centerY)) }
        advance(longPress + ms)
    }

    private fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun release() {
        cover().performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    /** The seeks so far follow [expected], about one per update for [ms]. */
    private fun assertScan(expected: List<Long>, ms: Long) {
        val made = seeks.toList()
        val updates = (ms / TrackScan.UPDATE_INTERVAL_MS).toInt()
        assertTrue("about $updates updates, got ${made.size}", made.size in (updates - 2)..updates)
        assertEquals(expected.take(made.size), made)
    }

    @Test
    fun holdingTheRightThirdFastForwardsFasterAndFasterUpToTheMaximum() {
        position = 10_000L
        show()
        hold(xFraction = 0.75f, ms = 4_000)
        assertScan(expectedScan(10_000, forward = true, updates = 20), 4_000)
        val steps = (listOf(10_000L) + seeks).zipWithNext { a, b -> b - a }
        assertEquals((TrackScan.INITIAL_SPEED * TrackScan.UPDATE_INTERVAL_MS).toLong(), steps.first())
        assertTrue("the steps only grow: $steps", steps.zipWithNext().all { (a, b) -> b >= a })
        assertEquals("bounded by the maximum speed", (TrackScan.MAX_SPEED * TrackScan.UPDATE_INTERVAL_MS).toLong(), steps.last())
        release()
    }

    @Test
    fun holdingTheLeftThirdRewindsFasterAndFaster() {
        position = 150_000L
        show()
        hold(xFraction = 0.25f, ms = 2_000)
        assertScan(expectedScan(150_000, forward = false, updates = 10), 2_000)
        val steps = (listOf(150_000L) + seeks).zipWithNext { a, b -> a - b }
        assertTrue("backward, growing: $steps", steps.all { it > 0 } && steps.last() > steps.first())
        release()
    }

    @Test
    fun theZoneIsTheOneTheTouchStartedOn() {
        position = 100_000L
        show()
        hold(xFraction = 0.3f, ms = 600)
        // Sliding to the right third once the hold has started does not change its direction.
        cover().performTouchInput { moveTo(Offset(width * 0.9f, centerY)) }
        advance(1_000)
        assertTrue("still rewinding: $seeks", seeks.zipWithNext().all { (a, b) -> b < a } && seeks.last() < 100_000L)
        release()
    }

    @Test
    fun aHoldNeverBecomesASwipeOrATap() {
        position = 100_000L
        show()
        hold(xFraction = 0.75f, ms = 600)
        val made = seeks.size
        assertTrue(made > 0)
        // A fast sideways movement after the hold started, then lifting the finger.
        cover().performTouchInput { moveBy(Offset(-250.dp.toPx(), 0f)) }
        advance(16)
        release()
        assertEquals(0 to 0, nextTracks to previousTracks)
        assertTrue("a hold must not open the lyrics", !lyricsShown())
    }

    @Test
    fun aSmallMovementWithinTheTouchSlopStillBecomesAHold() {
        position = 100_000L
        show()
        compose.mainClock.autoAdvance = false
        cover().performTouchInput {
            down(Offset(width * 0.75f, centerY))
            moveBy(Offset(2f, 1f))
        }
        advance(longPress + 600)
        assertTrue("fast-forwarding", seeks.isNotEmpty() && seeks.last() > 100_000L)
        release()
    }

    @Test
    fun scanningStopsAtTheStartAndShortOfTheEnd() {
        position = 3_000L
        show()
        hold(xFraction = 0.25f, ms = 2_000)
        assertEquals(0L, seeks.last())
        assertTrue(seeks.all { it >= 0 })
        release()
        seeks.clear()
        position = duration - 5_000
        hold(xFraction = 0.75f, ms = 3_000)
        assertEquals(duration - TrackScan.END_MARGIN_MS, seeks.last())
        assertTrue(seeks.all { it <= duration - TrackScan.END_MARGIN_MS })
        release()
    }

    @Test
    fun releasingStopsAtOnceAndAShortPressDoesNotSeek() {
        position = 30_000L
        show()
        hold(xFraction = 0.75f, ms = 1_000)
        release()
        val made = seeks.size
        advance(2_000)
        assertEquals("no seek after release", made, seeks.size)
        // Pressed for less than the long-press time: a tap (lyrics), no seek, no other control.
        cover().performTouchInput { down(Offset(width * 0.75f, centerY)) }
        advance(longPress / 2)
        cover().performTouchInput { up() }
        advance(1_000)
        assertEquals(made, seeks.size)
        assertEquals(0, playPauses)
        assertEquals(0 to 0, nextTracks to previousTracks)
    }

    @Test
    fun theDirectionIsShownOverTheCoverOnlyWhileHolding() {
        position = 30_000L
        show()
        assertEquals(0, SeekBarPixels.count(cover().captureToImage(), SCHEME.primary))
        hold(xFraction = 0.75f, ms = 400)
        cover().assert(scanning)
        assertTrue("the direction icon in the accent", SeekBarPixels.count(cover().captureToImage(), SCHEME.primary) > 50)
        release()
        cover().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        assertEquals(0, SeekBarPixels.count(cover().captureToImage(), SCHEME.primary))
    }

    @Test
    fun aTrackChangeShownByTheScreenEndsTheScan() {
        position = 30_000L
        show()
        hold(xFraction = 0.75f, ms = 600)
        val made = seeks.size
        assertTrue(made > 0)
        // Another entry plays (e.g. the track ended, or another controller skipped).
        entry = "e2"
        playback = playback.copy(currentIndex = 2, currentMediaId = "m2")
        advance(2_000)
        assertEquals(made, seeks.size)
        release()
    }

    @Test
    fun aTrackChangeTheScreenHasNotShownYetGetsNoSeek() {
        position = 30_000L
        show()
        hold(xFraction = 0.75f, ms = 600)
        val made = seeks.size
        entry = "e2" // the player is on another entry; the published state is not updated yet
        advance(2_000)
        assertEquals(made, seeks.size)
        release()
    }

    @Test
    fun aCancelledTouchEndsTheScan() {
        position = 30_000L
        show()
        hold(xFraction = 0.75f, ms = 600)
        cover().performTouchInput { cancel() }
        advance(16)
        val made = seeks.size
        advance(2_000)
        assertEquals(made, seeks.size)
        cover().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }

    @Test
    fun leavingTheScreenEndsTheScan() {
        position = 30_000L
        show()
        hold(xFraction = 0.75f, ms = 600)
        visible = false
        advance(100)
        val made = seeks.size
        advance(2_000)
        assertEquals(made, seeks.size)
    }

    @Test
    fun accessibilityServicesGetOneStepBackOrForward() {
        position = 30_000L
        show()
        val actions = cover().fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { actions.first { it.label == text(R.string.action_fast_forward) }.action() }
        assertEquals(listOf(30_000L + TrackScan.ACCESSIBILITY_STEP_MS), seeks.toList())
        compose.runOnIdle { actions.first { it.label == text(R.string.action_rewind) }.action() }
        assertEquals(30_000L, seeks.last())
    }

    @Test
    fun theSeparateRewindAndFastForwardButtonsAreGone() {
        show()
        assertTrue(compose.onAllNodesWithContentDescription(text(R.string.action_rewind)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithContentDescription(text(R.string.action_fast_forward)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theSeekBarStillSeeksAfterAScan() {
        position = 30_000L
        show()
        hold(xFraction = 0.75f, ms = 600)
        release()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription(text(R.string.seek_description)).performTouchInput { click(Offset(width * 0.5f, centerY)) }
        compose.waitForIdle()
        assertEquals(1, barSeeks.size)
        assertTrue(kotlin.math.abs(barSeeks[0] - duration / 2) <= duration / 100)
    }

    private companion object {
        const val DURATION = 240_000L
        val SCHEME = lightColorScheme(
            primary = Color(0xFF7B2FBE), onPrimary = Color.White,
            background = Color.White, onBackground = Color(0xFF202020),
            surface = Color.White, onSurface = Color(0xFF202020), onSurfaceVariant = Color(0xFF505050),
        )
    }
}
