package com.nezhlabs.nezh.playback.cast

/**
 * Messages between the cast mode controller (NezhPlayback thread) and the receiver's side (the Cast
 * gateway on the main thread, or a test double), stage6r-b1-design.md §3.2. Every message carries
 * the session's `gen`; load messages also carry the load's `seq` (§3.3).
 */
internal sealed interface RemoteCommand {
    val gen: Long
}

/**
 * What the receiver shows for a load, all of the load's own entry (point 4): its title, the index's
 * tags ([RemoteTags]) and [imageUrl], the cached cover served next to the audio (null: none).
 */
internal data class RemoteMeta(
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumArtist: String? = null,
    val imageUrl: String? = null,
)

internal data class Load(
    override val gen: Long,
    val seq: Long,
    val contentId: String,
    val url: String,
    val mime: String,
    val meta: RemoteMeta,
    val startMs: Long,
    val autoplay: Boolean,
) : RemoteCommand

/** [seq]: the load current when it was sent (its [CommandResult] is judged against it); null: none. */
internal data class Play(override val gen: Long, val seq: Long? = null) : RemoteCommand
internal data class Pause(override val gen: Long, val seq: Long? = null) : RemoteCommand
internal data class Seek(override val gen: Long, val seq: Long, val positionMs: Long) : RemoteCommand

/**
 * The receiver's current status, asked for once after a user's command whose answer says the
 * remote state may be stale (2026-12-27 incident). The status comes back as a [Status], when the
 * receiver has one, before its [CommandResult].
 */
internal data class RequestStatus(override val gen: Long, val seq: Long) : RemoteCommand
internal data class StopMedia(override val gen: Long, val seq: Long) : RemoteCommand
internal data class EndSession(override val gen: Long, val stopReceiverApp: Boolean) : RemoteCommand

/** Remote volume (owner-approved 2026-12-22): the receiver's volume, [level] 0.0–1.0 as the SDK takes it. */
internal data class SetVolume(override val gen: Long, val level: Double) : RemoteCommand

internal data class SetMuted(override val gen: Long, val muted: Boolean) : RemoteCommand

internal sealed interface RemoteEvent {
    val gen: Long
}

internal data class SessionStarted(override val gen: Long) : RemoteEvent
internal data class SessionStartFailed(override val gen: Long, val code: Int) : RemoteEvent
internal data class SessionSuspended(override val gen: Long, val reason: Int) : RemoteEvent
internal data class SessionResumed(override val gen: Long) : RemoteEvent

/**
 * The session ended; [last] is the last status the gateway had, if any; [reason]: what the SDK says
 * the end means (`CastReasonCodes`), when it says.
 */
internal data class SessionEnded(
    override val gen: Long,
    val code: Int,
    val last: RemoteSnapshot?,
    val reason: SessionEndReason = SessionEndReason.UNKNOWN,
) : RemoteEvent

/**
 * The SDK's reading of a session's end, as far as D8 needs it: whether the receiver may still be
 * playing Nezh's media that Nezh can no longer reach.
 */
internal enum class SessionEndReason(val receiverMayPlayOn: Boolean) {
    /** The receiver application is not running (`RECEIVER_APP_NOT_RUNNING`): nothing of Nezh's plays there. */
    RECEIVER_APP_NOT_RUNNING(false),

    /** Casting was stopped (`CASTING_STOPPED`), from the receiver or another sender: it stopped playing. */
    CASTING_STOPPED(false),

    /** The phone lost the receiver (socket error, timeout, network error): it may play its buffer on. */
    CONNECTION_LOST(true),

    /** Another reason the SDK gave; nothing says the receiver stopped. */
    OTHER(true),

    /** The SDK gave no reason. */
    UNKNOWN(true),
}

/** A command whose answer the controller is told ([CommandResult]). */
internal enum class CommandKind { PLAY, PAUSE, SEEK, REQUEST_STATUS }

/** What the SDK answered to a command. Never a confirmation of playback: only statuses say what plays. */
internal enum class CommandOutcome {
    /** The receiver accepted it. */
    ACCEPTED,

    /** The receiver refused it, or it could not be sent. */
    FAILED,

    /** No answer known (timeout, interrupted, cancelled): it may or may not have been carried out. */
    INDETERMINATE,

    /** A newer command of the same kind replaced it before its answer (`REPLACED`): that one's answer counts. */
    SUPERSEDED,
}

/** The SDK's answer to [command], sent for load [seq] (null: none); [statusCode] as the SDK gave it. */
internal data class CommandResult(
    override val gen: Long,
    val seq: Long?,
    val command: CommandKind,
    val outcome: CommandOutcome,
    val statusCode: Int,
) : RemoteEvent

/** The receiver's answer to [Load]; [error] when it sent a `MediaError`. */
internal data class LoadResult(override val gen: Long, val seq: Long, val ok: Boolean, val statusCode: Int, val error: RemoteError?) : RemoteEvent

internal data class Status(override val gen: Long, val snapshot: RemoteSnapshot) : RemoteEvent

/**
 * A `MediaError` while a load was playing or paused (`onMediaError`), after its [LoadResult].
 * Not in §3.2, which only had errors inside [LoadResult]; a receiver also reports them later.
 */
internal data class MediaFailed(override val gen: Long, val seq: Long, val error: RemoteError) : RemoteEvent

internal data class RemoteError(val type: String?, val reason: String?, val detailedCode: Int?)

/**
 * The receiver's volume as its side reports it: [level] 0.0–1.0 (the Cast SDK's scale), [muted],
 * [steps] the receiver's own number of volume steps (its route's maximum), [fixed]: it cannot be
 * changed from the sender.
 */
internal data class RemoteVolume(val level: Double, val muted: Boolean, val steps: Int, val fixed: Boolean) {
    /** Whether Nezh offers volume control for this receiver. */
    val adjustable: Boolean get() = !fixed && steps > 0
}

/** The receiver's volume, when a session starts or resumes and whenever it changes (from any controller). */
internal data class VolumeChanged(override val gen: Long, val volume: RemoteVolume) : RemoteEvent

/** The controller's only view of the receiver side; called on the NezhPlayback thread. */
internal interface CastLink {
    fun send(command: RemoteCommand)
}

/**
 * Everything a remote session needs from whoever starts it (the gateway in S6, tests in S5).
 *
 * The three waits have no approved value (stage6r-b1-design.md §12, P1 and P2; §3.5): they are given
 * by the caller, and S5 has no production caller.
 * @property reconnectWindowMs how long a suspended session may take to resume before local comes back.
 * @property stopConfirmationWindowMs how long a voluntary stop waits for the receiver to confirm it.
 * @property seekSettleMs how long a seek in flight is waited for before the next target is sent.
 * @property clock `SystemClock.elapsedRealtime`, or a test clock; the same clock stamps the statuses.
 * @property stallWindowMs D4 (owner decision 2026-12-21: 30 s): how long the current load may stay in
 *   `BUFFERING` while playing is wanted before it is loaded again once (a second stall fails it).
 */
internal class CastSessionConfig(
    val link: CastLink,
    val delivery: DeliveryPort,
    val reconnectWindowMs: Long,
    val stopConfirmationWindowMs: Long,
    val seekSettleMs: Long,
    val clock: () -> Long,
    val stallWindowMs: Long = 30_000L,
)
