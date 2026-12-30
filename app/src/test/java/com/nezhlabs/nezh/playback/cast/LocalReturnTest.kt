package com.nezhlabs.nezh.playback.cast

import androidx.media3.common.C
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** stage6r-b1-design.md §6.3: returning to local playback. */
class LocalReturnTest {
    private val now = 31_000L
    private val loaded = RemoteContact().loaded(seq = 1, startMs = 5_000)

    private val paused = snapshot(state = ReceiverState.PAUSED, positionMs = 20_000)
    private val idleWithPosition = snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.CANCELED, positionMs = 21_000)
    private val idleWithoutPosition = snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.CANCELED, positionMs = null)
    private val playing = snapshot(state = ReceiverState.PLAYING, positionMs = 20_000) // estimate at `now`: 50 000

    private enum class Last { NONE, PLAYING, PAUSED, IDLE_WITH_POSITION, IDLE_WITHOUT_POSITION }

    private fun contact(last: Last, beforeRequest: Boolean = false, stopRequested: Boolean = false): RemoteContact {
        val status = when (last) {
            Last.NONE -> null
            Last.PLAYING -> playing
            Last.PAUSED -> paused
            Last.IDLE_WITH_POSITION -> idleWithPosition
            Last.IDLE_WITHOUT_POSITION -> idleWithoutPosition
        }
        var c = loaded
        if (beforeRequest && status != null) c = c.status(status)
        if (stopRequested) c = c.stopRequested()
        if (!beforeRequest && status != null) c = c.status(status)
        return c
    }

    private data class Row(
        val departure: Departure,
        val last: Last,
        val afterRequest: Boolean,
        val playBefore: Boolean,
        val expected: LocalResume,
    )

    /**
     * The full matrix: voluntary/involuntary × confirmed/unconfirmed × reliable/unreliable position.
     * Local plays only with a confirmed stop and a reliable position, and only if it was playing.
     */
    @Test
    fun theReturnMatrix() {
        val rows = listOf(
            // Voluntary: the silent status must arrive after the stop request.
            Row(Departure.VOLUNTARY, Last.PAUSED, afterRequest = true, playBefore = true, LocalResume(20_000, play = true)),
            Row(Departure.VOLUNTARY, Last.PAUSED, afterRequest = true, playBefore = false, LocalResume(20_000, play = false)),
            Row(Departure.VOLUNTARY, Last.IDLE_WITH_POSITION, afterRequest = true, playBefore = true, LocalResume(21_000, play = true)),
            // Confirmed but no reliable position: paused at the best known position (the load's start).
            Row(Departure.VOLUNTARY, Last.IDLE_WITHOUT_POSITION, afterRequest = true, playBefore = true, LocalResume(5_000, play = false)),
            // A silent status from before the request does not confirm the stop.
            Row(Departure.VOLUNTARY, Last.PAUSED, afterRequest = false, playBefore = true, LocalResume(20_000, play = false)),
            // Still playing, or no status at all (the confirmation window elapsed): paused, best known position.
            Row(Departure.VOLUNTARY, Last.PLAYING, afterRequest = true, playBefore = true, LocalResume(50_000, play = false)),
            Row(Departure.VOLUNTARY, Last.NONE, afterRequest = true, playBefore = true, LocalResume(5_000, play = false)),
            // Involuntary: a silent status before contact was lost confirms the stop.
            Row(Departure.INVOLUNTARY, Last.PAUSED, afterRequest = false, playBefore = true, LocalResume(20_000, play = true)),
            Row(Departure.INVOLUNTARY, Last.PAUSED, afterRequest = false, playBefore = false, LocalResume(20_000, play = false)),
            Row(Departure.INVOLUNTARY, Last.IDLE_WITH_POSITION, afterRequest = false, playBefore = true, LocalResume(21_000, play = true)),
            Row(Departure.INVOLUNTARY, Last.IDLE_WITHOUT_POSITION, afterRequest = false, playBefore = true, LocalResume(5_000, play = false)),
            // An extrapolation from PLAYING is not reliable once contact is lost.
            Row(Departure.INVOLUNTARY, Last.PLAYING, afterRequest = false, playBefore = true, LocalResume(50_000, play = false)),
            // Session ended during loading: the load's start, paused.
            Row(Departure.INVOLUNTARY, Last.NONE, afterRequest = false, playBefore = true, LocalResume(5_000, play = false)),
        )
        rows.forEach { row ->
            val c = contact(row.last, beforeRequest = !row.afterRequest, stopRequested = row.departure == Departure.VOLUNTARY)
            assertEquals(row.toString(), row.expected, localResume(c, row.departure, row.playBefore, now))
        }
    }

    @Test
    fun aConfirmedStopNeedsASilentStatusForTheCurrentLoad() {
        assertTrue(contact(Last.PAUSED, stopRequested = true).confirmedStop(Departure.VOLUNTARY))
        assertFalse(contact(Last.PLAYING, stopRequested = true).confirmedStop(Departure.VOLUNTARY))
        assertFalse(contact(Last.NONE, stopRequested = true).confirmedStop(Departure.VOLUNTARY))
        assertTrue(contact(Last.IDLE_WITHOUT_POSITION).confirmedStop(Departure.INVOLUNTARY))
        assertFalse(contact(Last.PLAYING).confirmedStop(Departure.INVOLUNTARY))
    }

    @Test
    fun onlyASilentStatusCarriesAReliablePosition() {
        assertEquals(20_000L, contact(Last.PAUSED).reliablePositionMs)
        assertEquals(21_000L, contact(Last.IDLE_WITH_POSITION).reliablePositionMs)
        assertNull(contact(Last.IDLE_WITHOUT_POSITION).reliablePositionMs)
        assertNull(contact(Last.PLAYING).reliablePositionMs)
        assertNull(contact(Last.NONE).reliablePositionMs)
    }

    @Test
    fun theBestKnownPositionIsTheEstimateElseTheLoadStartElseZero() {
        assertEquals(50_000L, contact(Last.PLAYING).bestKnownPositionMs(now))
        assertEquals(5_000L, contact(Last.NONE).bestKnownPositionMs(now))
        assertEquals(5_000L, contact(Last.IDLE_WITHOUT_POSITION).bestKnownPositionMs(now))
        assertEquals(0L, RemoteContact().bestKnownPositionMs(now))
    }

    @Test
    fun aStatusForAnotherLoadIsNotRecorded() {
        val old = snapshot(seq = 0, state = ReceiverState.PAUSED)
        assertEquals(loaded, loaded.status(old))
        assertEquals(loaded, loaded.status(snapshot(seq = null, state = ReceiverState.PAUSED)))
    }

    @Test
    fun aNewLoadForgetsThePreviousLoad() {
        val afterPlaying = loaded.status(playing).stopRequested()
        assertEquals(RemoteContact(seq = 2, startMs = 0), afterPlaying.loaded(seq = 2, startMs = 0))
    }

    @Test
    fun aStatusRecordsWhetherItCameAfterTheStopRequest() {
        assertFalse(loaded.status(paused).lastAfterStopRequest)
        assertTrue(loaded.stopRequested().status(paused).lastAfterStopRequest)
    }

    @Test
    fun aTimeoutNeverConfirmsAStop() {
        // The confirmation window elapsed with the receiver last seen playing: nothing confirms, local stays paused.
        val c = contact(Last.PLAYING, stopRequested = true)
        assertFalse(localResume(c, Departure.VOLUNTARY, playWhenReadyBefore = true, nowElapsedMs = now + 60_000).play)
    }

    @Test
    fun enteringRemoteWhilePlayingOrPausedKeepsThePositionAndIntent() {
        assertEquals(LocalResume(42_000, play = true), captureOnEnter(Player.STATE_READY, 42_000, playWhenReady = true))
        assertEquals(LocalResume(42_000, play = false), captureOnEnter(Player.STATE_READY, 42_000, playWhenReady = false))
        assertEquals(LocalResume(42_000, play = true), captureOnEnter(Player.STATE_BUFFERING, 42_000, playWhenReady = true))
        assertEquals(LocalResume(42_000, play = false), captureOnEnter(Player.STATE_BUFFERING, 42_000, playWhenReady = false))
    }

    @Test
    fun enteringRemoteAfterTheQueueEndedLoadsTheLastEntryFromTheStartPaused() {
        // Media3 keeps playWhenReady true after the queue ends; that is not an intent to play again.
        assertEquals(LocalResume(0, play = false), captureOnEnter(Player.STATE_ENDED, 180_000, playWhenReady = true))
        assertEquals(LocalResume(0, play = false), captureOnEnter(Player.STATE_ENDED, 180_000, playWhenReady = false))
    }

    /** The session's first load failed (§6.3, transfer failure); the load started at the captured 42 s. */
    private val firstLoad = RemoteContact().loaded(seq = 1, startMs = 42_000)

    @Test
    fun aTransferFailureWithNoStatusAtAllComesBackPaused() {
        // No PLAYING was received, which does not prove the receiver is silent.
        assertEquals(LocalResume(42_000, play = false), transferFailureResume(firstLoad.stopRequested(), playWhenReadyBefore = true, now))
    }

    @Test
    fun aTransferFailureWhoseReceiverMayHaveStartedComesBackPaused() {
        // The receiver reported only LOADING/BUFFERING; it may have started playing and its PLAYING was lost.
        listOf(ReceiverState.LOADING, ReceiverState.BUFFERING).forEach { state ->
            val c = firstLoad.status(snapshot(state = state, positionMs = 42_000)).stopRequested()
            assertEquals("$state", LocalResume(42_000, play = false), transferFailureResume(c, playWhenReadyBefore = true, now))
        }
    }

    @Test
    fun aTransferFailureAfterPlayingComesBackPausedAtTheEstimate() {
        val c = firstLoad.status(snapshot(state = ReceiverState.PLAYING, positionMs = 42_000)).stopRequested()
        assertEquals(LocalResume(72_000, play = false), transferFailureResume(c, playWhenReadyBefore = true, now))
    }

    @Test
    fun theFailuresOwnIdleStatusDoesNotConfirmAStop() {
        // IDLE/ERROR arrived with the failure, before Nezh asked the receiver to stop.
        val failed = snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.ERROR, positionMs = 43_000)
        val c = firstLoad.status(failed).stopRequested()
        assertEquals(LocalResume(43_000, play = false), transferFailureResume(c, playWhenReadyBefore = true, now))
    }

    @Test
    fun aTransferFailureWithAConfirmedStopButNoReliablePositionComesBackPaused() {
        val c = firstLoad.stopRequested().status(snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.CANCELED, positionMs = null))
        assertEquals(LocalResume(42_000, play = false), transferFailureResume(c, playWhenReadyBefore = true, now))
    }

    @Test
    fun aTransferFailureWithAConfirmedStopAndAReliablePositionFollowsThePreviousIntent() {
        val stopped = firstLoad.stopRequested().status(snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.CANCELED, positionMs = 43_500))
        assertEquals(LocalResume(43_500, play = true), transferFailureResume(stopped, playWhenReadyBefore = true, now))
        assertEquals(LocalResume(43_500, play = false), transferFailureResume(stopped, playWhenReadyBefore = false, now))
    }

    @Test
    fun aTransferFailureIsNeverConfirmedByTimeOrDisconnection() {
        // Nothing arrives however long Nezh waits, and the session may already be gone: still paused.
        listOf(now, now + 60_000, now + 3_600_000).forEach { at ->
            assertEquals(LocalResume(42_000, play = false), transferFailureResume(firstLoad.stopRequested(), playWhenReadyBefore = true, at))
            assertEquals(LocalResume(42_000, play = false), transferFailureResume(firstLoad, playWhenReadyBefore = true, at))
        }
    }

    @Test
    fun theLoadsEntryWinsWhileItIsInTheQueue() {
        assertEquals(3, recoveredIndex(loadEntryIndex = 3, modelCurrentIndex = 5))
        assertEquals(5, recoveredIndex(loadEntryIndex = C.INDEX_UNSET, modelCurrentIndex = 5))
    }

    // --- «Dejar de enviar» (D2, owner decision A, 2026-12-19) -----------------------------------------
    // Measured on the Chromecast HD (stage7-results.md, A7): the status that confirms the stop is IDLE
    // without a position, and LOADING/BUFFERING report 0 before the receiver reaches the load's start.

    private val castLoad = RemoteContact().loaded(seq = 1, startMs = 2_127)
    private val confirmingIdle = snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.CANCELED, positionMs = null, atElapsedMs = 160_000)

    @Test
    fun stoppingWhilePausedComesBackPausedWhereTheReceiverPaused() {
        // A7b: PAUSED at 6 862, then the confirming IDLE without a position.
        val c = castLoad.status(snapshot(state = ReceiverState.PAUSED, positionMs = 6_862, atElapsedMs = 50_000))
            .stopRequested()
            .status(confirmingIdle)
        assertEquals(LocalResume(6_862, play = false), voluntaryStopResume(c, nowElapsedMs = 200_000))
    }

    @Test
    fun stoppingWhilePlayingComesBackPausedAtTheEstimateUpToTheConfirmation() {
        // A7a: PLAYING from 0 at elapsed 4 000; the receiver confirmed at 160 000; Nezh returns later still.
        val c = castLoad.status(snapshot(state = ReceiverState.PLAYING, positionMs = 0, atElapsedMs = 4_000))
            .stopRequested()
            .status(confirmingIdle)
        assertEquals(LocalResume(156_000, play = false), voluntaryStopResume(c, nowElapsedMs = 400_000))
    }

    @Test
    fun aConfirmingStatusThatCarriesAPositionWins() {
        val c = castLoad.status(snapshot(state = ReceiverState.PLAYING, positionMs = 0, atElapsedMs = 4_000))
            .stopRequested()
            .status(snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.CANCELED, positionMs = 155_500, atElapsedMs = 160_000))
        assertEquals(LocalResume(155_500, play = false), voluntaryStopResume(c, nowElapsedMs = 400_000))
    }

    @Test
    fun stoppingCastingNeverStartsLocalPlayback() {
        // Even with a reliable position and a confirmed stop, «Dejar de enviar» leaves local paused.
        val cases = listOf(
            castLoad.status(snapshot(state = ReceiverState.PAUSED, positionMs = 6_862)).stopRequested().status(confirmingIdle),
            castLoad.stopRequested().status(snapshot(state = ReceiverState.PAUSED, positionMs = 6_862, atElapsedMs = 2_000)),
            castLoad.stopRequested().status(snapshot(state = ReceiverState.IDLE, idleReason = IdleReason.CANCELED, positionMs = 7_000, atElapsedMs = 2_000)),
            castLoad.status(snapshot(state = ReceiverState.PLAYING, positionMs = 1_000)).stopRequested(),
            castLoad.stopRequested(),
        )
        cases.forEach { assertFalse(it.toString(), voluntaryStopResume(it, nowElapsedMs = now).play) }
    }

    @Test
    fun theReceiversZeroWhileLoadingIsNotAPosition() {
        // LOADING 0 and BUFFERING 0 arrive before the receiver reaches the load's start (15 553).
        val start = RemoteContact().loaded(seq = 1, startMs = 15_553)
            .status(snapshot(state = ReceiverState.LOADING, positionMs = 0))
            .status(snapshot(state = ReceiverState.BUFFERING, positionMs = 0))
        val paused = start.status(snapshot(state = ReceiverState.PAUSED, positionMs = 15_553)).stopRequested().status(confirmingIdle)
        assertEquals(LocalResume(15_553, play = false), voluntaryStopResume(paused, nowElapsedMs = now))
        // Neither PAUSED nor PLAYING ever came: the existing policy, the load's start.
        assertEquals(LocalResume(15_553, play = false), voluntaryStopResume(start.stopRequested().status(confirmingIdle), nowElapsedMs = now))
    }

    @Test
    fun anUnconfirmedStopKeepsTheExistingPolicy() {
        // The window elapsed with PLAYING last: the estimate up to now, paused, as before D2.
        val c = castLoad.status(snapshot(state = ReceiverState.PLAYING, positionMs = 20_000, atElapsedMs = 1_000)).stopRequested()
        assertEquals(LocalResume(50_000, play = false), voluntaryStopResume(c, nowElapsedMs = 31_000))
        assertEquals(LocalResume(2_127, play = false), voluntaryStopResume(castLoad.stopRequested(), nowElapsedMs = 31_000))
    }

    @Test
    fun theConfirmingStatusKeepsTheLastPositionedOne() {
        val c = castLoad.status(snapshot(state = ReceiverState.PAUSED, positionMs = 6_862)).stopRequested().status(confirmingIdle)
        assertEquals(ReceiverState.IDLE, c.last?.state)
        assertEquals(ReceiverState.PAUSED, c.positioned?.state)
        // A status for another load is still not recorded, and a new load forgets everything.
        assertEquals(c, c.status(snapshot(seq = 0, state = ReceiverState.PLAYING, positionMs = 1)))
        assertNull(c.loaded(seq = 2, startMs = 0).positioned)
    }

    @Test
    fun involuntaryEndsAreUnchangedByD2() {
        // Lost contact after PLAYING then an IDLE without position: as before, the estimate from the last status.
        val c = castLoad.status(snapshot(state = ReceiverState.PLAYING, positionMs = 20_000, atElapsedMs = 1_000)).status(confirmingIdle)
        assertEquals(LocalResume(2_127, play = false), localResume(c, Departure.INVOLUNTARY, playWhenReadyBefore = true, nowElapsedMs = now))
    }
}
