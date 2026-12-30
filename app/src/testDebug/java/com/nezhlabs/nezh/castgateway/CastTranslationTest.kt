package com.nezhlabs.nezh.castgateway

import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.common.api.CommonStatusCodes
import com.nezhlabs.nezh.playback.cast.CommandOutcome
import com.nezhlabs.nezh.playback.cast.IdleReason
import com.nezhlabs.nezh.playback.cast.SessionEndReason
import com.nezhlabs.nezh.playback.cast.ReceiverState
import com.nezhlabs.nezh.playback.cast.RemoteContentId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastTranslationTest {
    private val id = RemoteContentId("3f1c2a9e-7b4d-4e21-9a0f-2c6d8e1b5a77", 7).value

    // --- 2026-12-29: command answers and session ends ---------------------------------------------

    @Test
    fun aCommandsAnswerIsAcceptedFailedIndeterminateOrSuperseded() {
        assertEquals(CommandOutcome.ACCEPTED, CastTranslation.commandOutcome(true, CastStatusCodes.SUCCESS))
        assertEquals(CommandOutcome.SUPERSEDED, CastTranslation.commandOutcome(false, CastStatusCodes.REPLACED))
        for (code in listOf(CastStatusCodes.TIMEOUT, CastStatusCodes.INTERRUPTED, CastStatusCodes.CANCELED, CommonStatusCodes.CANCELED, CastStatusCodes.NETWORK_ERROR)) {
            assertEquals("status $code", CommandOutcome.INDETERMINATE, CastTranslation.commandOutcome(false, code))
        }
        for (code in listOf(NOT_SENT, CastStatusCodes.INVALID_REQUEST, CastStatusCodes.FAILED, CastStatusCodes.INTERNAL_ERROR, CastStatusCodes.NOT_ALLOWED, 2055)) {
            assertEquals("status $code", CommandOutcome.FAILED, CastTranslation.commandOutcome(false, code))
        }
    }

    @Test
    fun theSdksReadingOfAnEndSaysWhetherTheReceiverMayPlayOn() {
        // The values GatewayLog.reasonName names (CastReasonCodes).
        assertEquals(SessionEndReason.UNKNOWN, CastTranslation.endReason(null))
        assertEquals(SessionEndReason.CASTING_STOPPED, CastTranslation.endReason(2))
        assertEquals(SessionEndReason.RECEIVER_APP_NOT_RUNNING, CastTranslation.endReason(3))
        for (reason in listOf(6, 7, 8)) assertEquals("reason $reason", SessionEndReason.CONNECTION_LOST, CastTranslation.endReason(reason))
        for (reason in listOf(0, 1, 4, 5, 9, 10, 11, 99)) assertEquals("reason $reason", SessionEndReason.OTHER, CastTranslation.endReason(reason))
        assertEquals("RECEIVER_APP_NOT_RUNNING", GatewayLog.reasonName(3))
        assertEquals("CASTING_STOPPED", GatewayLog.reasonName(2))
    }

    @Test
    fun everyPlayerStateHasItsNezhState() {
        assertEquals(
            listOf(ReceiverState.IDLE, ReceiverState.LOADING, ReceiverState.BUFFERING, ReceiverState.PLAYING, ReceiverState.PAUSED, ReceiverState.UNKNOWN, ReceiverState.UNKNOWN),
            listOf(
                MediaStatus.PLAYER_STATE_IDLE, MediaStatus.PLAYER_STATE_LOADING, MediaStatus.PLAYER_STATE_BUFFERING,
                MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.PLAYER_STATE_UNKNOWN, 99,
            ).map(CastTranslation::receiverState),
        )
    }

    @Test
    fun everyIdleReasonHasItsNezhReason() {
        assertEquals(
            listOf(IdleReason.NONE, IdleReason.FINISHED, IdleReason.CANCELED, IdleReason.INTERRUPTED, IdleReason.ERROR, IdleReason.NONE),
            listOf(
                MediaStatus.IDLE_REASON_NONE, MediaStatus.IDLE_REASON_FINISHED, MediaStatus.IDLE_REASON_CANCELED,
                MediaStatus.IDLE_REASON_INTERRUPTED, MediaStatus.IDLE_REASON_ERROR, 42,
            ).map(CastTranslation::idleReason),
        )
    }

    @Test
    fun aStatusNamesItsLoadFromTheContentId() {
        val s = CastTranslation.snapshot(id, MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.IDLE_REASON_NONE, 12_000, 200_000, 1.0, 5_000)
        assertEquals(7L, s.seq)
        assertEquals(ReceiverState.PLAYING, s.state)
        assertEquals(12_000L, s.positionMs)
        assertEquals(200_000L, s.durationMs)
        assertEquals(5_000L, s.atElapsedMs)
    }

    @Test
    fun mediaThatIsNotNezhsHasNoLoad() {
        assertNull(CastTranslation.snapshot("http://other/x.mp3", MediaStatus.PLAYER_STATE_PLAYING, 0, 0, 0, 1.0, 0).seq)
        assertNull(CastTranslation.snapshot(null, MediaStatus.PLAYER_STATE_IDLE, 0, 0, 0, 1.0, 0).seq)
    }

    @Test
    fun anIdleStatusCarriesAPositionOnlyWhenPositive() {
        // A 0 after a stop must not become a "reliable" position (§6.3); what receivers send is S7's to measure.
        assertNull(CastTranslation.snapshot(id, MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_CANCELED, 0, 200_000, 1.0, 0).positionMs)
        assertEquals(31_000L, CastTranslation.snapshot(id, MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_CANCELED, 31_000, 200_000, 1.0, 0).positionMs)
        assertEquals(0L, CastTranslation.snapshot(id, MediaStatus.PLAYER_STATE_PAUSED, 0, 0, 200_000, 1.0, 0).positionMs)
    }

    @Test
    fun theIdleReasonOnlyMeansSomethingWhenIdle() {
        assertEquals(IdleReason.NONE, CastTranslation.snapshot(id, MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.IDLE_REASON_FINISHED, 1, 2, 1.0, 0).idleReason)
        assertEquals(IdleReason.FINISHED, CastTranslation.snapshot(id, MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED, 1, 2, 1.0, 0).idleReason)
    }

    @Test
    fun unknownDurationAndRateAreNotReported() {
        val s = CastTranslation.snapshot(id, MediaStatus.PLAYER_STATE_PLAYING, 0, 1_000, -1, 0.0, 0)
        assertNull(s.durationMs)
        assertEquals(1.0, s.playbackRate, 0.0)
    }
}
