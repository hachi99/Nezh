package com.nezhlabs.nezh.playback.cast

import com.nezhlabs.nezh.playback.PlaybackErrorKind
import com.nezhlabs.nezh.playback.PlaybackErrorStage
import com.nezhlabs.nezh.playback.maxConsecutiveSkips

/** The last HTTP outcome for a load's token (stage6r-b1-design.md §7.1). */
internal enum class HttpOutcome {
    /** The receiver never asked for the media. */
    NO_REQUEST,
    SERVED,
    FORBIDDEN,
    NOT_FOUND,
    SERVER_ERROR,
    CLIENT_GONE,
}

/** A failure signal, already parsed from the delivery or the receiver. */
internal sealed interface RemoteFailureSignal {
    /** The delivery could not prepare the load. */
    enum class Delivery : RemoteFailureSignal { FILE_GONE, PERMISSION_REVOKED, SERVER_UNAVAILABLE }

    /** The receiver's `MediaError` ([detailedCode] null when it gave none) and the token's outcome. */
    data class Media(val detailedCode: Int?, val outcome: HttpOutcome) : RemoteFailureSignal

    /**
     * A load that failed without a `MediaError` (e.g. status code 2100). [support]: the format verdict
     * of the file that load served (null when unknown).
     */
    data class LoadFailed(val statusCode: Int, val support: ReceiverSupport? = null) : RemoteFailureSignal

    /**
     * D5 (stage7-incident-investigation.md §1.7): the receiver accepted the load, then went
     * `IDLE/ERROR` without a `MediaError`. [support]: the format verdict of the file that load served;
     * [outcome]: the token's last HTTP outcome.
     */
    data class ReceiverGaveUp(val support: ReceiverSupport?, val outcome: HttpOutcome) : RemoteFailureSignal

    /**
     * D4 (owner decision 2026-12-21): the receiver accepted the load, stayed in `BUFFERING` for the
     * stall window, and so did the one reload. Nothing blames the file: OTHER, never a skip.
     */
    data object ReceiverStalled : RemoteFailureSignal
}

/** `CastStatusCodes.FAILED`: a load result without a more precise reason. */
internal const val CAST_STATUS_FAILED = 2100

/**
 * A classified remote failure. [transferFailure]: the session's first load failed for a reason that
 * is not the file's, so casting itself does not work (§6.3).
 */
internal data class RemoteFailure(val kind: PlaybackErrorKind, val stage: PlaybackErrorStage, val transferFailure: Boolean)

/** Cast `MediaError.DetailedErrorCode` values the rules name (§8). */
internal object CastMediaErrors {
    const val MEDIA_DECODE = 102
    const val MEDIA_NETWORK = 103
    const val MEDIA_SRC_NOT_SUPPORTED = 104
    const val LOAD_FAILED = 905
}

/**
 * Classifies a remote failure (§8), with the same kinds as local errors: FILE skips, PERMISSION stops
 * and reports, OTHER stops (and, on the session's first load, ends casting as a transfer failure).
 */
internal fun classifyRemoteFailure(signal: RemoteFailureSignal, firstLoadOfSession: Boolean): RemoteFailure {
    val (kind, stage) = kindAndStage(signal)
    // A receiver that gave up (D5) or stalled (D4) had accepted the load: casting itself worked.
    val accepted = signal is RemoteFailureSignal.ReceiverGaveUp || signal is RemoteFailureSignal.ReceiverStalled
    return RemoteFailure(kind, stage, transferFailure = kind == PlaybackErrorKind.OTHER && firstLoadOfSession && !accepted)
}

private val READ_FILE_FAILURE = PlaybackErrorKind.FILE to PlaybackErrorStage.READ_FILE
private val PERMISSION_FAILURE = PlaybackErrorKind.PERMISSION to PlaybackErrorStage.READ_FILE
private val OTHER_FAILURE = PlaybackErrorKind.OTHER to PlaybackErrorStage.OTHER
private val DECODER_FAILURE = PlaybackErrorKind.FILE to PlaybackErrorStage.DECODER

/** A format Google's list does not cover (or whose limits the file exceeds); null: unknown. */
private fun isUndocumented(support: ReceiverSupport?): Boolean =
    support == ReceiverSupport.NOT_DOCUMENTED || support == ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS

/**
 * The §8 table. Codes it does not name (e.g. 100 or 999), HTTP 500 and a receiver that left
 * mid-transfer are OTHER: nothing proves the file is at fault.
 */
private fun kindAndStage(signal: RemoteFailureSignal): Pair<PlaybackErrorKind, PlaybackErrorStage> = when (signal) {
    RemoteFailureSignal.Delivery.FILE_GONE -> READ_FILE_FAILURE
    RemoteFailureSignal.Delivery.PERMISSION_REVOKED -> PERMISSION_FAILURE
    RemoteFailureSignal.Delivery.SERVER_UNAVAILABLE -> OTHER_FAILURE
    // D5: without a MediaError, only the format verdict can blame the file (a receiver that
    // refuses a format Google does not list, as ALAC on both receivers tested).
    is RemoteFailureSignal.LoadFailed ->
        if (signal.statusCode == CAST_STATUS_FAILED && isUndocumented(signal.support)) DECODER_FAILURE else OTHER_FAILURE
    is RemoteFailureSignal.ReceiverGaveUp -> if (isUndocumented(signal.support)) DECODER_FAILURE else OTHER_FAILURE
    RemoteFailureSignal.ReceiverStalled -> OTHER_FAILURE
    is RemoteFailureSignal.Media -> when (signal.detailedCode) {
        CastMediaErrors.MEDIA_DECODE, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED -> DECODER_FAILURE
        CastMediaErrors.MEDIA_NETWORK, CastMediaErrors.LOAD_FAILED -> when (signal.outcome) {
            HttpOutcome.NOT_FOUND -> READ_FILE_FAILURE
            HttpOutcome.FORBIDDEN -> PERMISSION_FAILURE
            else -> OTHER_FAILURE
        }
        else -> OTHER_FAILURE
    }
}

/**
 * Whether a failure skips to the next entry: exactly the conditions of local playback's
 * `ErrorRecovery.onFailure` (a FILE error, playback wanted, the skip limit not reached, a next entry).
 * A copy for remote mode, not wired yet; S4 makes both modes use it.
 */
internal fun canSkipAfterFailure(
    kind: PlaybackErrorKind,
    playWhenReady: Boolean,
    consecutiveSkips: Int,
    queueSize: Int,
    hasNext: Boolean,
): Boolean = kind == PlaybackErrorKind.FILE &&
    playWhenReady &&
    consecutiveSkips < maxConsecutiveSkips(queueSize) &&
    hasNext
