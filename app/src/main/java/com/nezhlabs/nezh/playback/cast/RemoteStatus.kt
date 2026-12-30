package com.nezhlabs.nezh.playback.cast

/**
 * The receiver's player state, as Nezh models it. The gateway maps the Cast SDK's
 * `MediaStatus.PLAYER_STATE_*` to it, so the core never depends on the SDK.
 */
internal enum class ReceiverState { IDLE, LOADING, BUFFERING, PLAYING, PAUSED, UNKNOWN }

/** Why the receiver is idle (`MediaStatus.IDLE_REASON_*`); [NONE] when it is not idle or gave no reason. */
internal enum class IdleReason { NONE, FINISHED, CANCELED, INTERRUPTED, ERROR }

/**
 * One status from the receiver (stage6r-b1-design.md §3.2), already parsed.
 *
 * @property seq the load it describes, from the `contentId`; null if the media is not Nezh's.
 * @property positionMs the stream position when received; null when the receiver reported none.
 * @property atElapsedMs `SystemClock.elapsedRealtime()` when it was received.
 */
internal data class RemoteSnapshot(
    val seq: Long?,
    val state: ReceiverState,
    val idleReason: IdleReason,
    val positionMs: Long?,
    val atElapsedMs: Long,
    val playbackRate: Double,
    val durationMs: Long?,
) {
    /** By the receiver's own report, it is not producing sound: paused or idle. */
    val isSilent: Boolean get() = state == ReceiverState.PAUSED || state == ReceiverState.IDLE
}

/**
 * The receiver's position at [nowElapsedMs], estimated from [snapshot] (§4.1): it advances at the
 * playback rate only while playing, never backwards, and stays within the duration when known
 * (controllers clamp to the duration, S1 finding R3). Null when the snapshot has no position.
 */
internal fun estimatePositionMs(snapshot: RemoteSnapshot, nowElapsedMs: Long): Long? {
    val reported = snapshot.positionMs ?: return null
    val advanced = if (snapshot.state == ReceiverState.PLAYING) {
        reported + ((nowElapsedMs - snapshot.atElapsedMs).coerceAtLeast(0) * snapshot.playbackRate).toLong()
    } else {
        reported
    }
    val duration = snapshot.durationMs?.takeIf { it > 0 }
    return if (duration != null) advanced.coerceIn(0, duration) else advanced.coerceAtLeast(0)
}

/**
 * Where a remote seek to [requestedMs] goes (2026-12-29): never before 0, and never past the
 * receiver's duration when it is known ([durationMs]); a seek to the duration ends the track there,
 * as a local seek past the end does. Without a known duration only the 0 bound applies.
 */
internal fun remoteSeekTarget(requestedMs: Long, durationMs: Long?): Long {
    val target = requestedMs.coerceAtLeast(0)
    val duration = durationMs?.takeIf { it > 0 } ?: return target
    return target.coerceAtMost(duration)
}

/**
 * Whether, by [snapshot]'s own report (PLAYING at a position, at a rate), the load has played to its
 * end by [nowElapsedMs] with no status saying so: its FINISHED may have been lost (2026-12-27
 * incident). Unclamped, unlike [estimatePositionMs]; false without a position or a duration.
 */
internal fun playedPastItsEnd(snapshot: RemoteSnapshot, nowElapsedMs: Long): Boolean {
    if (snapshot.state != ReceiverState.PLAYING) return false
    val reported = snapshot.positionMs ?: return false
    val duration = snapshot.durationMs?.takeIf { it > 0 } ?: return false
    val elapsed = (nowElapsedMs - snapshot.atElapsedMs).coerceAtLeast(0)
    return reported + (elapsed * snapshot.playbackRate).toLong() >= duration
}
