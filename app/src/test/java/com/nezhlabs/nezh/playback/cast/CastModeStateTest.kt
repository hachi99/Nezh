package com.nezhlabs.nezh.playback.cast

import com.nezhlabs.nezh.playback.cast.CastInput.CastAbandoned
import com.nezhlabs.nezh.playback.cast.CastInput.CastRequested
import com.nezhlabs.nezh.playback.cast.CastInput.ConfirmationWindowElapsed
import com.nezhlabs.nezh.playback.cast.CastInput.ErrorKept
import com.nezhlabs.nezh.playback.cast.CastInput.Failed
import com.nezhlabs.nezh.playback.cast.CastInput.LoadStarted
import com.nezhlabs.nezh.playback.cast.CastInput.LoadSucceeded
import com.nezhlabs.nezh.playback.cast.CastInput.Paused
import com.nezhlabs.nezh.playback.cast.CastInput.Playing
import com.nezhlabs.nezh.playback.cast.CastInput.QueueEmptied
import com.nezhlabs.nezh.playback.cast.CastInput.QueueEnded
import com.nezhlabs.nezh.playback.cast.CastInput.ReconnectWindowElapsed
import com.nezhlabs.nezh.playback.cast.CastInput.Resumed
import com.nezhlabs.nezh.playback.cast.CastInput.ReturnedLocal
import com.nezhlabs.nezh.playback.cast.CastInput.RouteSelected
import com.nezhlabs.nezh.playback.cast.CastInput.SessionEnded
import com.nezhlabs.nezh.playback.cast.CastInput.SessionStartFailed
import com.nezhlabs.nezh.playback.cast.CastInput.SessionStarted
import com.nezhlabs.nezh.playback.cast.CastInput.SleepStop
import com.nezhlabs.nezh.playback.cast.CastInput.StopCasting
import com.nezhlabs.nezh.playback.cast.CastInput.StopConfirmed
import com.nezhlabs.nezh.playback.cast.CastInput.StoppedOutside
import com.nezhlabs.nezh.playback.cast.CastInput.Suspended
import com.nezhlabs.nezh.playback.cast.CastInput.TakenOver
import com.nezhlabs.nezh.playback.cast.CastInput.TrackFinished
import com.nezhlabs.nezh.playback.cast.CastInput.TransferFailed
import com.nezhlabs.nezh.playback.cast.CastModeState.CAST_REQUESTED
import com.nezhlabs.nezh.playback.cast.CastModeState.CONNECTED
import com.nezhlabs.nezh.playback.cast.CastModeState.CONNECTING
import com.nezhlabs.nezh.playback.cast.CastModeState.LOAD_FAILED
import com.nezhlabs.nezh.playback.cast.CastModeState.LOCAL
import com.nezhlabs.nezh.playback.cast.CastModeState.REMOTE_ENDED
import com.nezhlabs.nezh.playback.cast.CastModeState.REMOTE_IDLE
import com.nezhlabs.nezh.playback.cast.CastModeState.REMOTE_LOADING
import com.nezhlabs.nezh.playback.cast.CastModeState.REMOTE_PAUSED
import com.nezhlabs.nezh.playback.cast.CastModeState.REMOTE_PLAYING
import com.nezhlabs.nezh.playback.cast.CastModeState.REMOTE_STOPPED
import com.nezhlabs.nezh.playback.cast.CastModeState.RETURNING_LOCAL
import com.nezhlabs.nezh.playback.cast.CastModeState.STOPPING_REMOTE
import com.nezhlabs.nezh.playback.cast.CastModeState.SUSPENDED
import com.nezhlabs.nezh.playback.cast.CastModeState.TRACK_ENDED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** stage6r-b1-design.md §6.1. */
class CastModeStateTest {

    private val allInputs: List<CastInput> = listOf(
        CastRequested, CastAbandoned, RouteSelected, SessionStartFailed, SessionStarted, LoadStarted, QueueEmptied,
        LoadSucceeded(true), LoadSucceeded(false), Failed, ErrorKept, TransferFailed, Playing, Paused, TrackFinished,
        QueueEnded, SleepStop, TakenOver, StoppedOutside, Suspended, ReconnectWindowElapsed, SessionEnded,
        StopCasting, StopConfirmed, ConfirmationWindowElapsed, ReturnedLocal,
    ) + ReceiverState.entries.map { Resumed(it) }

    /** States with a live, unsuspended session that is not being stopped. */
    private val sessionStates = listOf(
        CONNECTED, REMOTE_IDLE, REMOTE_LOADING, REMOTE_PLAYING, REMOTE_PAUSED, LOAD_FAILED, REMOTE_STOPPED, TRACK_ENDED, REMOTE_ENDED,
    )

    private fun assertEdge(from: CastModeState, input: CastInput, to: CastModeState) =
        assertEquals("$from + $input", to, from.next(input))

    /** Every edge drawn in the §6.1 diagram. */
    @Test
    fun theDiagramsEdges() {
        assertEdge(LOCAL, CastRequested, CAST_REQUESTED)
        assertEdge(CAST_REQUESTED, CastAbandoned, LOCAL)
        assertEdge(CAST_REQUESTED, RouteSelected, CONNECTING)
        assertEdge(CONNECTING, SessionStartFailed, LOCAL)
        assertEdge(CONNECTING, SessionStarted, CONNECTED)
        assertEdge(CONNECTED, LoadStarted, REMOTE_LOADING)
        assertEdge(CONNECTED, QueueEmptied, REMOTE_IDLE)
        assertEdge(REMOTE_IDLE, LoadStarted, REMOTE_LOADING)
        assertEdge(REMOTE_LOADING, LoadSucceeded(playing = true), REMOTE_PLAYING)
        assertEdge(REMOTE_LOADING, LoadSucceeded(playing = false), REMOTE_PAUSED)
        assertEdge(REMOTE_LOADING, Failed, LOAD_FAILED)
        assertEdge(LOAD_FAILED, LoadStarted, REMOTE_LOADING)
        assertEdge(LOAD_FAILED, ErrorKept, REMOTE_STOPPED)
        assertEdge(LOAD_FAILED, TransferFailed, STOPPING_REMOTE)
        assertEdge(REMOTE_PLAYING, Paused, REMOTE_PAUSED)
        assertEdge(REMOTE_PAUSED, Playing, REMOTE_PLAYING)
        assertEdge(REMOTE_PLAYING, TrackFinished, TRACK_ENDED)
        assertEdge(TRACK_ENDED, LoadStarted, REMOTE_LOADING)
        assertEdge(TRACK_ENDED, QueueEnded, REMOTE_ENDED)
        assertEdge(TRACK_ENDED, SleepStop, REMOTE_PAUSED)
        assertEdge(REMOTE_PLAYING, Suspended, SUSPENDED)
        assertEdge(REMOTE_PAUSED, Suspended, SUSPENDED)
        assertEdge(SUSPENDED, Resumed(ReceiverState.PLAYING), REMOTE_PLAYING)
        assertEdge(SUSPENDED, Resumed(ReceiverState.PAUSED), REMOTE_PAUSED)
        assertEdge(SUSPENDED, SessionEnded, RETURNING_LOCAL)
        assertEdge(SUSPENDED, ReconnectWindowElapsed, RETURNING_LOCAL)
        assertEdge(REMOTE_PLAYING, StopCasting, STOPPING_REMOTE)
        assertEdge(REMOTE_PAUSED, StopCasting, STOPPING_REMOTE)
        assertEdge(REMOTE_STOPPED, StopCasting, STOPPING_REMOTE)
        assertEdge(REMOTE_ENDED, StopCasting, STOPPING_REMOTE)
        assertEdge(STOPPING_REMOTE, StopConfirmed, RETURNING_LOCAL)
        assertEdge(STOPPING_REMOTE, ConfirmationWindowElapsed, RETURNING_LOCAL)
        assertEdge(REMOTE_PLAYING, SessionEnded, RETURNING_LOCAL)
        assertEdge(RETURNING_LOCAL, ReturnedLocal, LOCAL)
    }

    /** Edges the diagram leaves implicit but §§3.5, 4.1, 5.4, 5.5 and 8 require. */
    @Test
    fun edgesTheTextRequires() {
        // Next, previous, a chosen entry or a reload: a new load from any state with media or an entry.
        listOf(REMOTE_LOADING, REMOTE_PLAYING, REMOTE_PAUSED, REMOTE_STOPPED, REMOTE_ENDED).forEach { assertEdge(it, LoadStarted, REMOTE_LOADING) }
        // §5.4: the queue emptied while casting.
        sessionStates.forEach { assertEdge(it, QueueEmptied, REMOTE_IDLE) }
        // §8: a media error while playing or paused.
        assertEdge(REMOTE_PLAYING, Failed, LOAD_FAILED)
        assertEdge(REMOTE_PAUSED, Failed, LOAD_FAILED)
        // §3.5: play and pause while loading are logical intent only.
        assertEdge(REMOTE_LOADING, Playing, REMOTE_LOADING)
        assertEdge(REMOTE_LOADING, Paused, REMOTE_LOADING)
        // Repeated statuses change nothing.
        assertEdge(REMOTE_PLAYING, Playing, REMOTE_PLAYING)
        assertEdge(REMOTE_PAUSED, Paused, REMOTE_PAUSED)
        // §5.5: another sender took over; stopped from outside.
        assertEdge(REMOTE_PLAYING, TakenOver, REMOTE_PAUSED)
        assertEdge(REMOTE_PAUSED, TakenOver, REMOTE_PAUSED)
        assertEdge(REMOTE_PLAYING, StoppedOutside, REMOTE_IDLE)
        assertEdge(REMOTE_PAUSED, StoppedOutside, REMOTE_IDLE)
        assertEdge(REMOTE_LOADING, StoppedOutside, REMOTE_IDLE)
        // §3.5: the session can be suspended or end at any moment, loading included.
        sessionStates.forEach {
            assertEdge(it, Suspended, SUSPENDED)
            assertEdge(it, SessionEnded, RETURNING_LOCAL)
        }
        assertEdge(STOPPING_REMOTE, SessionEnded, RETURNING_LOCAL)
        assertEdge(CONNECTING, SessionEnded, LOCAL)
        // The user can stop casting in any remote state.
        (sessionStates + SUSPENDED).forEach { assertEdge(it, StopCasting, STOPPING_REMOTE) }
        // A resumed session whose receiver is not playing or paused: logical idle, play reloads.
        listOf(ReceiverState.IDLE, ReceiverState.LOADING, ReceiverState.UNKNOWN).forEach { assertEdge(SUSPENDED, Resumed(it), REMOTE_IDLE) }
        assertEdge(SUSPENDED, Resumed(ReceiverState.BUFFERING), REMOTE_PLAYING)
    }

    @Test
    fun localPlaybackOnlyReactsToACastRequest() {
        allInputs.filter { it != CastRequested }.forEach { assertNull("$it", LOCAL.next(it)) }
    }

    @Test
    fun aFailedConnectionLeavesLocalUntouched() {
        // Local is stopped only at SessionStarted, so every way out of connecting before it goes straight back to LOCAL.
        assertEquals(LOCAL, CONNECTING.next(SessionStartFailed))
        assertEquals(LOCAL, CONNECTING.next(SessionEnded))
        assertEquals(listOf(SessionStartFailed, SessionStarted, SessionEnded), allInputs.filter { CONNECTING.next(it) != null })
    }

    @Test
    fun whileReturningOnlyTheReturnIsAccepted() {
        assertEquals(listOf(ReturnedLocal), allInputs.filter { RETURNING_LOCAL.next(it) != null })
    }

    @Test
    fun whileStoppingOnlyTheEndOfTheStopIsAccepted() {
        assertEquals(
            listOf(SessionEnded, StopConfirmed, ConfirmationWindowElapsed),
            allInputs.filter { STOPPING_REMOTE.next(it) != null },
        )
    }

    @Test
    fun whileSuspendedOnlyTheSessionsFateAndStopAreAccepted() {
        assertEquals(
            listOf(ReconnectWindowElapsed, SessionEnded, StopCasting) + ReceiverState.entries.map { Resumed(it) },
            allInputs.filter { SUSPENDED.next(it) != null },
        )
    }

    @Test
    fun aStatusCanNeverSkipTheLoad() {
        // Only a successful load leaves REMOTE_LOADING for playing or paused.
        listOf(TrackFinished, TakenOver, QueueEnded, SleepStop, ErrorKept, TransferFailed).forEach { assertNull("$it", REMOTE_LOADING.next(it)) }
    }
}
