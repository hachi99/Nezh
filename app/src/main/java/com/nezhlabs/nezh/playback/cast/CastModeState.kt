package com.nezhlabs.nezh.playback.cast

/** The cast mode states (stage6r-b1-design.md §6.1). */
internal enum class CastModeState {
    LOCAL,
    CAST_REQUESTED,
    CONNECTING,
    CONNECTED,
    REMOTE_IDLE,
    REMOTE_LOADING,
    REMOTE_PLAYING,
    REMOTE_PAUSED,
    LOAD_FAILED,
    REMOTE_STOPPED,
    TRACK_ENDED,
    REMOTE_ENDED,
    SUSPENDED,
    STOPPING_REMOTE,
    RETURNING_LOCAL,
}

/** What can move the state machine. Every remote input is already filtered by `gen` and `seq`. */
internal sealed interface CastInput {
    /** The user asked to cast (the gateway creates `CastContext`). */
    data object CastRequested : CastInput

    /** The chooser was closed, or Cast is unavailable. */
    data object CastAbandoned : CastInput

    data object RouteSelected : CastInput
    data object SessionStartFailed : CastInput
    data object SessionStarted : CastInput

    /** A load was sent: the current entry, play from idle, a new queue, next, previous or a skip. */
    data object LoadStarted : CastInput

    /** The queue is empty. */
    data object QueueEmptied : CastInput

    /** The load succeeded; the receiver is brought to the logical intent [playing]. */
    data class LoadSucceeded(val playing: Boolean) : CastInput

    /** A delivery or receiver failure for the current load. */
    data object Failed : CastInput

    /** After a failure that does not skip: the error stays on the entry. */
    data object ErrorKept : CastInput

    /** After a failure that is a transfer failure (§6.3): casting ends. */
    data object TransferFailed : CastInput

    /** Playing, by the user's command or the receiver's status. */
    data object Playing : CastInput

    /** Paused, by the user's command or the receiver's status. */
    data object Paused : CastInput

    /** IDLE/FINISHED for the current load. */
    data object TrackFinished : CastInput

    /** After a finished track with no next entry. */
    data object QueueEnded : CastInput

    /** After a finished track, the sleep timer's end of song. */
    data object SleepStop : CastInput

    /** IDLE/INTERRUPTED for the current load: another sender took over. */
    data object TakenOver : CastInput

    /** IDLE/CANCELED for the current load: stopped from outside. */
    data object StoppedOutside : CastInput

    data object Suspended : CastInput

    /** The session resumed; [receiver] is the state of its next status. */
    data class Resumed(val receiver: ReceiverState) : CastInput

    data object ReconnectWindowElapsed : CastInput
    data object SessionEnded : CastInput

    /** The user stops casting. */
    data object StopCasting : CastInput

    data object StopConfirmed : CastInput
    data object ConfirmationWindowElapsed : CastInput

    /** The model is prepared at the recovered entry and the local session player is back. */
    data object ReturnedLocal : CastInput
}

/** The next state after [input], or null when [input] is not accepted in this state (ignored and logged). */
internal fun CastModeState.next(input: CastInput): CastModeState? = when (input) {
    CastInput.CastRequested -> CastModeState.CAST_REQUESTED.takeIf { this == CastModeState.LOCAL }
    CastInput.CastAbandoned -> CastModeState.LOCAL.takeIf { this == CastModeState.CAST_REQUESTED }
    CastInput.RouteSelected -> CastModeState.CONNECTING.takeIf { this == CastModeState.CAST_REQUESTED }
    CastInput.SessionStartFailed -> CastModeState.LOCAL.takeIf { this == CastModeState.CONNECTING }
    CastInput.SessionStarted -> CastModeState.CONNECTED.takeIf { this == CastModeState.CONNECTING }
    CastInput.LoadStarted -> CastModeState.REMOTE_LOADING.takeIf { this in SESSION }
    CastInput.QueueEmptied -> CastModeState.REMOTE_IDLE.takeIf { this in SESSION }
    is CastInput.LoadSucceeded -> playingOrPaused(input.playing).takeIf { this == CastModeState.REMOTE_LOADING }
    CastInput.Failed -> CastModeState.LOAD_FAILED.takeIf { this in WITH_MEDIA }
    CastInput.ErrorKept -> CastModeState.REMOTE_STOPPED.takeIf { this == CastModeState.LOAD_FAILED }
    CastInput.TransferFailed -> CastModeState.STOPPING_REMOTE.takeIf { this == CastModeState.LOAD_FAILED }
    CastInput.Playing -> playIntent(playing = true)
    CastInput.Paused -> playIntent(playing = false)
    CastInput.TrackFinished -> CastModeState.TRACK_ENDED.takeIf { this == CastModeState.REMOTE_PLAYING }
    CastInput.QueueEnded -> CastModeState.REMOTE_ENDED.takeIf { this == CastModeState.TRACK_ENDED }
    CastInput.SleepStop -> CastModeState.REMOTE_PAUSED.takeIf { this == CastModeState.TRACK_ENDED }
    CastInput.TakenOver -> CastModeState.REMOTE_PAUSED.takeIf { this in PLAYED }
    CastInput.StoppedOutside -> CastModeState.REMOTE_IDLE.takeIf { this in WITH_MEDIA }
    CastInput.Suspended -> CastModeState.SUSPENDED.takeIf { this in SESSION }
    is CastInput.Resumed -> afterResume(input.receiver).takeIf { this == CastModeState.SUSPENDED }
    CastInput.ReconnectWindowElapsed -> CastModeState.RETURNING_LOCAL.takeIf { this == CastModeState.SUSPENDED }
    CastInput.SessionEnded -> sessionEnded()
    CastInput.StopCasting -> CastModeState.STOPPING_REMOTE.takeIf { this in SESSION || this == CastModeState.SUSPENDED }
    CastInput.StopConfirmed, CastInput.ConfirmationWindowElapsed ->
        CastModeState.RETURNING_LOCAL.takeIf { this == CastModeState.STOPPING_REMOTE }
    CastInput.ReturnedLocal -> CastModeState.LOCAL.takeIf { this == CastModeState.RETURNING_LOCAL }
}

/** A live, unsuspended session that is not being stopped. */
private val SESSION = setOf(
    CastModeState.CONNECTED, CastModeState.REMOTE_IDLE, CastModeState.REMOTE_LOADING, CastModeState.REMOTE_PLAYING,
    CastModeState.REMOTE_PAUSED, CastModeState.LOAD_FAILED, CastModeState.REMOTE_STOPPED, CastModeState.TRACK_ENDED,
    CastModeState.REMOTE_ENDED,
)

/** The receiver has, or is loading, Nezh's media. */
private val WITH_MEDIA = setOf(CastModeState.REMOTE_LOADING, CastModeState.REMOTE_PLAYING, CastModeState.REMOTE_PAUSED)

/** The receiver has Nezh's media loaded. */
private val PLAYED = setOf(CastModeState.REMOTE_PLAYING, CastModeState.REMOTE_PAUSED)

private fun playingOrPaused(playing: Boolean) = if (playing) CastModeState.REMOTE_PLAYING else CastModeState.REMOTE_PAUSED

/** Play and pause while loading are logical intent only (§3.5); the load result decides. */
private fun CastModeState.playIntent(playing: Boolean): CastModeState? = when (this) {
    CastModeState.REMOTE_LOADING -> this
    in PLAYED -> playingOrPaused(playing)
    else -> null
}

private fun afterResume(receiver: ReceiverState): CastModeState = when (receiver) {
    ReceiverState.PLAYING, ReceiverState.BUFFERING -> CastModeState.REMOTE_PLAYING
    ReceiverState.PAUSED -> CastModeState.REMOTE_PAUSED
    ReceiverState.IDLE, ReceiverState.LOADING, ReceiverState.UNKNOWN -> CastModeState.REMOTE_IDLE
}

/** Before the session started, local was never touched; after, the §6.3 rules decide the return. */
private fun CastModeState.sessionEnded(): CastModeState? = when (this) {
    CastModeState.CONNECTING -> CastModeState.LOCAL
    in SESSION, CastModeState.SUSPENDED, CastModeState.STOPPING_REMOTE -> CastModeState.RETURNING_LOCAL
    else -> null
}
