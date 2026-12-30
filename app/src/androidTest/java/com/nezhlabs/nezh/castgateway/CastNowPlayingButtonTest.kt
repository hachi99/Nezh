package com.nezhlabs.nezh.castgateway

import android.app.Instrumentation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.uiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Now Playing's Cast button and sheet (UI steps 2–4, Debug): states, size, accessibility, what a tap
 * does, and that showing them creates nothing of Cast. The chooser screen itself: NezhCastChooserTest.
 */
@RunWith(AndroidJUnit4::class)
class CastNowPlayingButtonTest {

    @get:Rule
    val compose = createComposeRule()

    private val name = uiText(R.string.nezhcast_button)
    private val stopText = uiText(R.string.nezhcast_stop)

    private fun gatewayState(phase: SessionPhase, availability: CastGatewayState.Availability = CastGatewayState.Availability.READY, problem: GatewayProblem? = null) =
        CastGatewayState(availability = availability, session = SessionView(phase), receiverModel = "Chromecast HD", problem = problem)

    private fun hasState(text: Int) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, uiText(text))

    @Test
    fun eachStateIsDescribedAndTheButtonIs48dpAndTappable() {
        var state by mutableStateOf(CastButtonState.INACTIVE)
        compose.setContent { NezhTheme { CastButton(state, onClick = {}) } }
        val expected = mapOf(
            CastButtonState.INACTIVE to R.string.nezhcast_button_inactive,
            CastButtonState.CONNECTING to R.string.nezhcast_button_connecting,
            CastButtonState.CONNECTED to R.string.nezhcast_button_connected,
            CastButtonState.RECONNECTING to R.string.nezhcast_button_reconnecting,
            CastButtonState.STOPPING to R.string.nezhcast_button_stopping,
            CastButtonState.UNAVAILABLE to R.string.nezhcast_button_unavailable,
        )
        assertEquals("every state covered", CastButtonState.entries.toSet(), expected.keys)
        expected.forEach { (s, text) ->
            state = s
            compose.onNodeWithContentDescription(name)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .assert(hasState(text))
                .assert(hasClickAction())
        }
    }

    @Test
    fun showingTheButtonCreatesNoGatewayAndRequestsNoCast() {
        val before = CastGateway.existing()
        val requestedBefore = before?.contextRequested
        compose.setContent { NezhTheme { CastNowPlayingButton(PlaybackUiState()) } }
        compose.onNodeWithContentDescription(name).assertIsDisplayed()
        compose.waitForIdle()
        assertSame("no gateway made", before, CastGateway.existing())
        assertEquals("Cast not requested by the button", requestedBefore, CastGateway.existing()?.contextRequested)
        if (before == null) compose.onNodeWithContentDescription(name).assert(hasState(R.string.nezhcast_button_inactive))
    }

    /** A tap with no session asks for the chooser screen once (a second tap does not repeat it); nothing of Cast is made here. */
    @Test
    fun aTapWithoutASessionOpensTheChooserScreenOnce() {
        val before = CastGateway.existing()
        assumeTrue("no session in this process", castButtonState(before?.states?.value) == CastButtonState.INACTIVE)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Blocks the start: this test sees the request only; the chooser screen has its own tests.
        val monitor = instrumentation.addMonitor(NezhCastChooserActivity::class.java.name, Instrumentation.ActivityResult(0, null), true)
        try {
            compose.setContent { NezhTheme { CastNowPlayingButton(PlaybackUiState()) } }
            compose.onNodeWithContentDescription(name).performClick()
            compose.onNodeWithContentDescription(name).performClick()
            compose.waitForIdle()
            assertEquals("chooser asked for once", 1, monitor.hits)
            assertSame("the button made no gateway", before, CastGateway.existing())
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun aTapWithASessionOpensTheSheetNotTheChooser() {
        var chooser = 0
        compose.setContent { NezhTheme { CastControl(gatewayState(SessionPhase.STARTING), showPlayButton = true, openChooser = { chooser++ }, stop = {}) } }
        compose.onNodeWithContentDescription(name).performClick()
        compose.onNodeWithText(uiText(R.string.nezhcast_button_connecting)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.nezhcast_sheet_receiver, "Chromecast HD")).assertIsDisplayed()
        compose.onNodeWithText(stopText).assertIsEnabled()
        assertEquals(0, chooser)
    }

    /**
     * Connected: the sheet follows the remote player; «Stop casting» acts once; the sheet shows
     * stopping, then closes by itself when the session ends; a new session's sheet can stop again.
     */
    @Test
    fun theSheetFollowsTheSessionStopsItOnceAndLeavesNothingBehind() {
        var state by mutableStateOf(gatewayState(SessionPhase.STARTED))
        var paused by mutableStateOf(false)
        var stops = 0
        compose.setContent { NezhTheme { CastControl(state, showPlayButton = paused, openChooser = {}, stop = { stops++ }) } }
        compose.onNodeWithContentDescription(name).assert(hasState(R.string.nezhcast_button_connected)).performClick()
        compose.onNodeWithText(uiText(R.string.nezhcast_sheet_playing)).assertIsDisplayed()
        paused = true
        compose.onNodeWithText(uiText(R.string.nezhcast_sheet_paused)).assertIsDisplayed()

        compose.onNodeWithText(stopText).performClick()
        compose.onNodeWithText(stopText).assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertEquals("stop asked once", 1, stops)
        compose.onNodeWithText(uiText(R.string.nezhcast_button_stopping)).assertIsDisplayed()

        state = gatewayState(SessionPhase.ENDING)
        compose.onNodeWithText(stopText).assertIsNotEnabled()
        state = gatewayState(SessionPhase.ENDED)
        compose.waitForIdle()
        compose.onAllNodesWithText(stopText).assertCountEquals(0)
        compose.onNodeWithContentDescription(name).assert(hasState(R.string.nezhcast_button_inactive))

        // A new session: the earlier stop does not carry over.
        state = gatewayState(SessionPhase.STARTED)
        compose.onAllNodesWithText(stopText).assertCountEquals(0)
        compose.onNodeWithContentDescription(name).performClick()
        compose.onNodeWithText(stopText).assertIsEnabled()
        assertEquals(1, stops)
    }

    @Test
    fun aFailedStartWhileConnectingClosesTheSheet() {
        var state by mutableStateOf(gatewayState(SessionPhase.STARTING))
        compose.setContent { NezhTheme { CastControl(state, showPlayButton = true, openChooser = {}, stop = {}) } }
        compose.onNodeWithContentDescription(name).performClick()
        compose.onNodeWithText(stopText).assertIsDisplayed()
        state = gatewayState(SessionPhase.START_FAILED)
        compose.waitForIdle()
        compose.onAllNodesWithText(stopText).assertCountEquals(0)
        compose.onNodeWithContentDescription(name).assert(hasState(R.string.nezhcast_button_inactive))
    }

    @Test
    fun castUnavailableExplainsWhyAndOffersNoStop() {
        var chooser = 0
        val state = gatewayState(SessionPhase.NONE, CastGatewayState.Availability.UNAVAILABLE, GatewayProblem.Unavailable("ApiException"))
        compose.setContent { NezhTheme { CastControl(state, showPlayButton = true, openChooser = { chooser++ }, stop = {}) } }
        compose.onNodeWithContentDescription(name).assert(hasState(R.string.nezhcast_button_unavailable)).performClick()
        compose.onNodeWithText(uiText(R.string.nezhcast_problem_unavailable, "ApiException")).assertIsDisplayed()
        compose.onAllNodesWithText(stopText).assertCountEquals(0)
        compose.onNodeWithText(uiText(R.string.nezhcast_close)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(uiText(R.string.nezhcast_close)).assertCountEquals(0)
        assertEquals(0, chooser)
    }
}
