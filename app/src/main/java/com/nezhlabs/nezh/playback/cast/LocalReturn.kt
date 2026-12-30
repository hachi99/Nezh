package com.nezhlabs.nezh.playback.cast

import androidx.media3.common.C
import androidx.media3.common.Player

/**
 * What Nezh knows about the receiver for the current load, for the return-to-local rules
 * (stage6r-b1-design.md §6.3). Immutable: the controller keeps one and replaces it.
 *
 * @property seq the current load; null before the first load of the session.
 * @property startMs the position the current load started at; null before the first load.
 * @property last the last status for [seq] (statuses for other loads never get here).
 * @property stopRequested Nezh asked the receiver to stop the current load.
 * @property lastAfterStopRequest [last] arrived after that request.
 * @property positioned the last PLAYING or PAUSED status for [seq] (D2, stage7-d1-d2-fix-design.md):
 *   the receiver's IDLE that confirms a stop carries no position, and LOADING/BUFFERING report 0
 *   before the receiver reaches the load's start (both measured), so only these two keep a position.
 */
internal data class RemoteContact(
    val seq: Long? = null,
    val startMs: Long? = null,
    val last: RemoteSnapshot? = null,
    val stopRequested: Boolean = false,
    val lastAfterStopRequest: Boolean = false,
    val positioned: RemoteSnapshot? = null,
) {
    /** A new load replaces everything known about the previous one. */
    fun loaded(seq: Long, startMs: Long): RemoteContact = RemoteContact(seq = seq, startMs = startMs)

    fun stopRequested(): RemoteContact = copy(stopRequested = true)

    /** Records [snapshot]; one for another load than [seq] changes nothing. */
    fun status(snapshot: RemoteSnapshot): RemoteContact =
        if (seq == null || snapshot.seq != seq) {
            this
        } else {
            copy(
                last = snapshot,
                lastAfterStopRequest = stopRequested,
                positioned = snapshot.takeIf { it.hasPlaybackPosition } ?: positioned,
            )
        }
}

/** PLAYING and PAUSED statuses carry the receiver's real position; the others may not (§6.3, D2). */
private val RemoteSnapshot.hasPlaybackPosition: Boolean
    get() = positionMs != null && (state == ReceiverState.PLAYING || state == ReceiverState.PAUSED)

/** How remote mode ends: the user stopped casting, or contact with the receiver was lost. */
internal enum class Departure { VOLUNTARY, INVOLUNTARY }

/** Where local playback comes back, and whether it plays. */
internal data class LocalResume(val positionMs: Long, val play: Boolean)

/**
 * Confirmed remote stop (§6.3): the last status for the current load says the receiver is silent.
 * When the user stopped casting, that status must have arrived after Nezh asked for the stop. A
 * timeout never confirms a stop, which is why no timeout is an input here.
 */
internal fun RemoteContact.confirmedStop(departure: Departure): Boolean =
    last?.isSilent == true && (departure == Departure.INVOLUNTARY || lastAfterStopRequest)

/** The position carried by a silent status for the current load; an extrapolation is never reliable. */
internal val RemoteContact.reliablePositionMs: Long? get() = last?.takeIf { it.isSilent }?.positionMs

/** The estimate from the last status, else the load's start, else 0. */
internal fun RemoteContact.bestKnownPositionMs(nowElapsedMs: Long): Long =
    last?.let { estimatePositionMs(it, nowElapsedMs) } ?: startMs ?: 0

/**
 * Where local playback resumes when remote mode ends (§6.3). It plays only after a confirmed stop
 * with a reliable position and only if [playWhenReadyBefore] (the logical intent before the stop
 * request or the loss of contact); otherwise it comes back paused at the best known position, so a
 * receiver that keeps playing its buffer is never doubled.
 */
internal fun localResume(
    contact: RemoteContact,
    departure: Departure,
    playWhenReadyBefore: Boolean,
    nowElapsedMs: Long,
): LocalResume {
    val reliable = contact.reliablePositionMs
    return if (contact.confirmedStop(departure) && reliable != null) {
        LocalResume(reliable, play = playWhenReadyBefore)
    } else {
        LocalResume(contact.bestKnownPositionMs(nowElapsedMs), play = false)
    }
}

/**
 * Where local playback resumes after «Dejar de enviar» (D2, owner decision A, 2026-12-19): always
 * paused, never playing. The position is, in order:
 * - the confirming status's own position, when it has one (a reliable position);
 * - the last PAUSED position: the receiver has been silent there since;
 * - the last PLAYING position extrapolated up to the confirming status, when the stop was confirmed;
 * - otherwise the existing safe policy ([RemoteContact.bestKnownPositionMs]).
 * Involuntary ends and transfer failures keep their own rules ([localResume], [transferFailureResume]).
 */
internal fun voluntaryStopResume(contact: RemoteContact, nowElapsedMs: Long): LocalResume {
    val confirming = contact.last?.takeIf { contact.confirmedStop(Departure.VOLUNTARY) }
    val positioned = contact.positioned
    val position = confirming?.positionMs
        ?: positioned?.takeIf { it.state == ReceiverState.PAUSED }?.let { estimatePositionMs(it, it.atElapsedMs) }
        ?: confirming?.let { stop -> positioned?.let { estimatePositionMs(it, stop.atElapsedMs) } }
        ?: contact.bestKnownPositionMs(nowElapsedMs)
    return LocalResume(position, play = false)
}

/**
 * What entering remote mode captures from the local player (§6.2 step 1): its position and its play
 * intent. When the queue had ended, the last entry is loaded from the start, paused: Media3 keeps
 * `playWhenReady` true after the end, which is not an intent to play again.
 */
internal fun captureOnEnter(playbackState: Int, positionMs: Long, playWhenReady: Boolean): LocalResume =
    if (playbackState == Player.STATE_ENDED) LocalResume(0, play = false) else LocalResume(positionMs, playWhenReady)

/**
 * Transfer failure (§6.3): the session's first load failed for a reason that is not the file's, and
 * Nezh asked the receiver to stop. The receiver may have started playing even if its PLAYING never
 * reached the phone, so the missing PLAYING proves nothing: the voluntary rules apply, and local plays
 * only after a confirmed stop with a reliable position. Otherwise it comes back paused.
 */
internal fun transferFailureResume(contact: RemoteContact, playWhenReadyBefore: Boolean, nowElapsedMs: Long): LocalResume =
    localResume(contact, Departure.VOLUNTARY, playWhenReadyBefore, nowElapsedMs)

/**
 * The entry local playback resumes at (§6.3): the current load's entry when it is still in the queue
 * ([loadEntryIndex], `C.INDEX_UNSET` when it is not), else the model's current entry.
 */
internal fun recoveredIndex(loadEntryIndex: Int, modelCurrentIndex: Int): Int =
    if (loadEntryIndex != C.INDEX_UNSET) loadEntryIndex else modelCurrentIndex
