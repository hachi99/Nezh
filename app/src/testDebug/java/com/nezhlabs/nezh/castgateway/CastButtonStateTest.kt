package com.nezhlabs.nezh.castgateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Now Playing's Cast button and sheet states from the gateway's state (UI steps 2–4). */
class CastButtonStateTest {

    private fun state(phase: SessionPhase, availability: CastGatewayState.Availability = CastGatewayState.Availability.READY) =
        CastGatewayState(availability = availability, session = SessionView(phase))

    @Test
    fun withoutAGatewayNothingOfCastExistsSoTheButtonIsInactive() {
        assertEquals(CastButtonState.INACTIVE, castButtonState(null))
    }

    @Test
    fun everySessionPhaseHasItsButtonState() {
        val expected = mapOf(
            SessionPhase.NONE to CastButtonState.INACTIVE,
            SessionPhase.STARTING to CastButtonState.CONNECTING,
            SessionPhase.STARTED to CastButtonState.CONNECTED,
            SessionPhase.START_FAILED to CastButtonState.INACTIVE,
            SessionPhase.ENDING to CastButtonState.STOPPING,
            SessionPhase.ENDED to CastButtonState.INACTIVE,
            SessionPhase.RESUMING to CastButtonState.RECONNECTING,
            SessionPhase.RESUMED to CastButtonState.CONNECTED,
            SessionPhase.RESUME_FAILED to CastButtonState.INACTIVE,
            SessionPhase.SUSPENDED to CastButtonState.RECONNECTING,
        )
        assertEquals("every phase covered", SessionPhase.entries.toSet(), expected.keys)
        expected.forEach { (phase, button) -> assertEquals(phase.name, button, castButtonState(state(phase))) }
    }

    @Test
    fun castNotAvailableWinsOverTheSession() {
        assertEquals(CastButtonState.UNAVAILABLE, castButtonState(state(SessionPhase.NONE, CastGatewayState.Availability.UNAVAILABLE)))
        assertEquals(CastButtonState.UNAVAILABLE, castButtonState(state(SessionPhase.STARTED, CastGatewayState.Availability.UNAVAILABLE)))
    }

    @Test
    fun castNotRequestedOrStartingIsInactive() {
        assertEquals(CastButtonState.INACTIVE, castButtonState(state(SessionPhase.NONE, CastGatewayState.Availability.NOT_REQUESTED)))
        assertEquals(CastButtonState.INACTIVE, castButtonState(state(SessionPhase.NONE, CastGatewayState.Availability.STARTING)))
    }

    @Test
    fun onlyAButtonWithoutASessionOpensTheChooser() {
        CastButtonState.entries.forEach { s ->
            val expected = if (s == CastButtonState.INACTIVE) CastTap.OPEN_CHOOSER else CastTap.OPEN_SHEET
            assertEquals(s.name, expected, castTap(s))
        }
    }

    @Test
    fun theSheetShowsTheRemotePlayerWhileConnected() {
        assertEquals(CastSheetStatus.PLAYING, castSheetStatus(CastButtonState.CONNECTED, showPlayButton = false, stopRequested = false))
        assertEquals(CastSheetStatus.PAUSED, castSheetStatus(CastButtonState.CONNECTED, showPlayButton = true, stopRequested = false))
        assertEquals(CastSheetStatus.CONNECTING, castSheetStatus(CastButtonState.CONNECTING, showPlayButton = true, stopRequested = false))
        assertEquals(CastSheetStatus.RECONNECTING, castSheetStatus(CastButtonState.RECONNECTING, showPlayButton = false, stopRequested = false))
        assertEquals(CastSheetStatus.UNAVAILABLE, castSheetStatus(CastButtonState.UNAVAILABLE, showPlayButton = true, stopRequested = false))
    }

    @Test
    fun aRequestedStopShowsStoppingUntilTheSessionEnds() {
        listOf(CastButtonState.CONNECTING, CastButtonState.CONNECTED, CastButtonState.RECONNECTING).forEach { s ->
            assertEquals(s.name, CastSheetStatus.STOPPING, castSheetStatus(s, showPlayButton = false, stopRequested = true))
        }
        assertEquals(CastSheetStatus.STOPPING, castSheetStatus(CastButtonState.STOPPING, showPlayButton = false, stopRequested = false))
        // Ended or failed: nothing to show, so an open sheet closes.
        assertNull(castSheetStatus(CastButtonState.INACTIVE, showPlayButton = false, stopRequested = true))
    }
}
