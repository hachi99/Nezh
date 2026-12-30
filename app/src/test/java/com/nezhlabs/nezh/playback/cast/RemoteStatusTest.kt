package com.nezhlabs.nezh.playback.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A receiver status for tests: load 1, playing at 10 s, received at elapsed 1000 ms. */
internal fun snapshot(
    state: ReceiverState = ReceiverState.PLAYING,
    positionMs: Long? = 10_000,
    seq: Long? = 1,
    idleReason: IdleReason = IdleReason.NONE,
    atElapsedMs: Long = 1_000,
    playbackRate: Double = 1.0,
    durationMs: Long? = null,
) = RemoteSnapshot(seq, state, idleReason, positionMs, atElapsedMs, playbackRate, durationMs)

class RemoteStatusTest {

    @Test
    fun onlyPausedAndIdleAreSilent() {
        val silent = ReceiverState.entries.filter { snapshot(state = it).isSilent }
        assertEquals(listOf(ReceiverState.IDLE, ReceiverState.PAUSED), silent)
    }

    @Test
    fun whilePlayingThePositionAdvancesAtThePlaybackRate() {
        assertEquals(13_000L, estimatePositionMs(snapshot(), nowElapsedMs = 4_000))
        assertEquals(11_500L, estimatePositionMs(snapshot(playbackRate = 0.5), nowElapsedMs = 4_000))
    }

    @Test
    fun whenNotPlayingThePositionStays() {
        listOf(ReceiverState.PAUSED, ReceiverState.BUFFERING, ReceiverState.LOADING, ReceiverState.IDLE, ReceiverState.UNKNOWN)
            .forEach { assertEquals(it.name, 10_000L, estimatePositionMs(snapshot(state = it), nowElapsedMs = 60_000)) }
    }

    @Test
    fun thePositionNeverGoesBackwards() {
        assertEquals(10_000L, estimatePositionMs(snapshot(), nowElapsedMs = 500))
        assertEquals(0L, estimatePositionMs(snapshot(positionMs = -20), nowElapsedMs = 1_000))
    }

    @Test
    fun thePositionStaysWithinTheDuration() {
        // R3: controllers clamp the position to the duration, so the estimate never passes it.
        assertEquals(12_000L, estimatePositionMs(snapshot(durationMs = 12_000), nowElapsedMs = 9_000))
        assertEquals(12_000L, estimatePositionMs(snapshot(state = ReceiverState.PAUSED, positionMs = 15_000, durationMs = 12_000), 1_000))
    }

    @Test
    fun withoutAPositionThereIsNoEstimate() {
        assertNull(estimatePositionMs(snapshot(state = ReceiverState.IDLE, positionMs = null), nowElapsedMs = 4_000))
        assertTrue(snapshot(state = ReceiverState.IDLE, positionMs = null).isSilent)
        assertFalse(snapshot(state = ReceiverState.PLAYING, positionMs = null).isSilent)
    }

    // --- 2026-12-29: seek targets and a load that played past its end -----------------------------

    @Test
    fun aSeekTargetStaysWithinZeroAndTheKnownDuration() {
        val duration = 201_038L
        // The 2026-12-27 incident: a notification bar asked for 250 720 ms of a 201 038 ms load.
        assertEquals(duration, remoteSeekTarget(250_720, duration))
        assertEquals(duration, remoteSeekTarget(duration, duration))
        assertEquals(duration - 1, remoteSeekTarget(duration - 1, duration))
        assertEquals(0L, remoteSeekTarget(0, duration))
        assertEquals(0L, remoteSeekTarget(-1, duration))
        assertEquals(0L, remoteSeekTarget(Long.MIN_VALUE, duration))
        assertEquals(duration, remoteSeekTarget(Long.MAX_VALUE, duration))
    }

    @Test
    fun withoutAKnownDurationOnlyTheZeroBoundApplies() {
        assertEquals(250_720L, remoteSeekTarget(250_720, null))
        assertEquals(250_720L, remoteSeekTarget(250_720, 0))
        assertEquals(250_720L, remoteSeekTarget(250_720, -1))
        assertEquals(0L, remoteSeekTarget(-5, null))
    }

    @Test
    fun aPlayingLoadPassesItsEndByItsOwnLastReport() {
        // PLAYING at 10 s of 20 s, received at 1 000 ms: its end is due at 11 000 ms.
        val playing = snapshot(durationMs = 20_000)
        assertFalse(playedPastItsEnd(playing, nowElapsedMs = 10_999))
        assertTrue(playedPastItsEnd(playing, nowElapsedMs = 11_000))
        assertTrue(playedPastItsEnd(playing, nowElapsedMs = 600_000))
        // At half speed the end is due later.
        assertFalse(playedPastItsEnd(snapshot(durationMs = 20_000, playbackRate = 0.5), nowElapsedMs = 11_000))
        assertTrue(playedPastItsEnd(snapshot(durationMs = 20_000, playbackRate = 0.5), nowElapsedMs = 21_000))
    }

    @Test
    fun onlyAPlayingLoadWithAPositionAndADurationCanPassItsEnd() {
        listOf(ReceiverState.PAUSED, ReceiverState.BUFFERING, ReceiverState.LOADING, ReceiverState.IDLE, ReceiverState.UNKNOWN)
            .forEach { assertFalse(it.name, playedPastItsEnd(snapshot(state = it, durationMs = 20_000), nowElapsedMs = 600_000)) }
        assertFalse("no duration", playedPastItsEnd(snapshot(durationMs = null), nowElapsedMs = 600_000))
        assertFalse("no position", playedPastItsEnd(snapshot(positionMs = null, durationMs = 20_000), nowElapsedMs = 600_000))
        // A clock that went back (a status from the future) never makes it pass.
        assertFalse(playedPastItsEnd(snapshot(durationMs = 20_000), nowElapsedMs = 0))
    }

    @Test
    fun onlyTheEndsThatSayTheReceiverStoppedSilenceD8() {
        val quiet = SessionEndReason.entries.filter { !it.receiverMayPlayOn }
        assertEquals(listOf(SessionEndReason.RECEIVER_APP_NOT_RUNNING, SessionEndReason.CASTING_STOPPED), quiet)
    }
}
