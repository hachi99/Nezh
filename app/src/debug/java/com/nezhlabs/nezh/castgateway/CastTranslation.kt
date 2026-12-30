package com.nezhlabs.nezh.castgateway

import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.common.api.CommonStatusCodes
import com.nezhlabs.nezh.playback.cast.CommandOutcome
import com.nezhlabs.nezh.playback.cast.IdleReason
import com.nezhlabs.nezh.playback.cast.SessionEndReason
import com.nezhlabs.nezh.playback.cast.ReceiverState
import com.nezhlabs.nezh.playback.cast.RemoteContentId
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteSnapshot

/**
 * The Cast SDK's values in Nezh's terms (stage6r-b1-design.md §3.2): the gateway parses once,
 * here, where the data enters; the controller never sees the SDK. Debug builds only.
 */
internal object CastTranslation {

    fun receiverState(playerState: Int): ReceiverState = when (playerState) {
        MediaStatus.PLAYER_STATE_IDLE -> ReceiverState.IDLE
        MediaStatus.PLAYER_STATE_LOADING -> ReceiverState.LOADING
        MediaStatus.PLAYER_STATE_BUFFERING -> ReceiverState.BUFFERING
        MediaStatus.PLAYER_STATE_PLAYING -> ReceiverState.PLAYING
        MediaStatus.PLAYER_STATE_PAUSED -> ReceiverState.PAUSED
        else -> ReceiverState.UNKNOWN
    }

    fun idleReason(reason: Int): IdleReason = when (reason) {
        MediaStatus.IDLE_REASON_FINISHED -> IdleReason.FINISHED
        MediaStatus.IDLE_REASON_CANCELED -> IdleReason.CANCELED
        MediaStatus.IDLE_REASON_INTERRUPTED -> IdleReason.INTERRUPTED
        MediaStatus.IDLE_REASON_ERROR -> IdleReason.ERROR
        else -> IdleReason.NONE
    }

    /**
     * One status as Nezh models it. [contentId] names the load (`nezh:<entry>:<seq>`); anything
     * else is media that is not Nezh's (seq null). The SDK always reports a position; an IDLE status
     * reports one only when it is positive, because what a real receiver puts there after a stop is
     * not known yet (S7): a 0 must not become a "reliable" position (§6.3).
     */
    fun snapshot(
        contentId: String?,
        playerState: Int,
        idleReason: Int,
        streamPositionMs: Long,
        streamDurationMs: Long,
        playbackRate: Double,
        atElapsedMs: Long,
    ): RemoteSnapshot {
        val state = receiverState(playerState)
        val position = when {
            state == ReceiverState.IDLE -> streamPositionMs.takeIf { it > 0 }
            else -> streamPositionMs.coerceAtLeast(0)
        }
        return RemoteSnapshot(
            seq = RemoteContentId.parse(contentId)?.seq,
            state = state,
            idleReason = if (state == ReceiverState.IDLE) idleReason(idleReason) else IdleReason.NONE,
            positionMs = position,
            atElapsedMs = atElapsedMs,
            playbackRate = playbackRate.takeIf { it > 0 } ?: 1.0,
            durationMs = streamDurationMs.takeIf { it > 0 },
        )
    }

    fun error(type: String?, reason: String?, detailedCode: Int?): RemoteError = RemoteError(type, reason, detailedCode)

    /**
     * 2026-12-29: a media command's answer. A timeout, an interruption, a cancellation or a network
     * error says nothing about whether the receiver carried it out (indeterminate); `REPLACED`: a
     * newer command of the kind took its place; [NOT_SENT] and any other failure: failed.
     */
    fun commandOutcome(success: Boolean, statusCode: Int): CommandOutcome = when {
        success -> CommandOutcome.ACCEPTED
        statusCode == CastStatusCodes.REPLACED -> CommandOutcome.SUPERSEDED
        statusCode == CastStatusCodes.TIMEOUT || statusCode == CastStatusCodes.INTERRUPTED ||
            statusCode == CastStatusCodes.CANCELED || statusCode == CommonStatusCodes.CANCELED ||
            statusCode == CastStatusCodes.NETWORK_ERROR -> CommandOutcome.INDETERMINATE
        else -> CommandOutcome.FAILED
    }

    /**
     * D8 (2026-12-29): the SDK's reading of a session's end (`CastReasonCodes`, the values
     * [GatewayLog.reasonName] names). Only `RECEIVER_APP_NOT_RUNNING` and `CASTING_STOPPED` say the
     * receiver stopped; null (no reading) and every other reason keep D8's notice as before.
     */
    fun endReason(sdkReason: Int?): SessionEndReason = when (sdkReason) {
        null -> SessionEndReason.UNKNOWN
        2 -> SessionEndReason.CASTING_STOPPED
        3 -> SessionEndReason.RECEIVER_APP_NOT_RUNNING
        6, 7, 8 -> SessionEndReason.CONNECTION_LOST // CAST_SOCKET_ERROR, CAST_TIMEOUT, NETWORK_ERROR
        else -> SessionEndReason.OTHER
    }
}
