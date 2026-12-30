package com.nezhlabs.nezh.castgateway

import com.nezhlabs.nezh.playback.cast.CommandKind
import com.nezhlabs.nezh.playback.cast.CommandOutcome
import com.nezhlabs.nezh.playback.cast.EndSession
import com.nezhlabs.nezh.playback.cast.RequestStatus
import com.nezhlabs.nezh.playback.cast.Load
import com.nezhlabs.nezh.playback.cast.Pause
import com.nezhlabs.nezh.playback.cast.Play
import com.nezhlabs.nezh.playback.cast.RemoteCommand
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteEvent
import com.nezhlabs.nezh.playback.cast.RemoteSnapshot
import com.nezhlabs.nezh.playback.cast.Seek
import com.nezhlabs.nezh.playback.cast.StopMedia
import com.nezhlabs.nezh.playback.cast.RemoteVolume
import com.nezhlabs.nezh.playback.cast.SetMuted
import com.nezhlabs.nezh.playback.cast.SetVolume

/**
 * Where a receiver status came from: a new SDK update, the SDK's stored status read again on a
 * resume, or the SDK's status read when the receiver answered Nezh's status request.
 */
internal enum class StatusSource(val label: String) {
    UPDATE("sdk-update"),
    CACHED_ON_RESUME("sdk-cached-on-resume"),
    REQUESTED("sdk-requested"),
}

/**
 * The gateway's diagnostic lines (stage7-hardware-plan.md §3, S7.0), Debug only. Pure text, one line
 * per real event, for the hardware sessions' `logcat -s NezhCast`.
 *
 * - `t=`: the gateway's monotonic clock (`SystemClock.elapsedRealtime`), in ms.
 * - `sdk[...]`: values exactly as the Cast SDK gave them (its own codes, unnamed).
 * - `nezh[...]`: what Nezh derives from them (`CastTranslation`): the load's `seq` from the content
 *   id, named states, a position only when Nezh treats it as known; `n/a` when Nezh has none.
 *
 * Never written: URLs, tokens, addresses, content ids, entry ids, titles, artists, albums, device
 * or route names. Commands and events are described by kind and Nezh's numbers only.
 */
internal object GatewayLog {
    private const val NA = "n/a"

    fun status(at: Long, gen: Long?, source: StatusSource, raw: RawStatus, nezh: RemoteSnapshot, delivered: Boolean = true): String {
        val seq = nezh.seq?.toString() ?: if (raw.hasMedia) "$NA(not-nezh)" else "$NA(no-media)"
        return "status t=$at gen=${gen ?: "none"} source=${source.label} " +
            "sdk[state=${raw.playerState} idle=${raw.idleReason} pos=${raw.positionMs} dur=${raw.durationMs} rate=${raw.rate} media=${if (raw.hasMedia) "present" else "absent"}] " +
            "nezh[seq=$seq state=${nezh.state} idle=${nezh.idleReason} pos=${nezh.positionMs ?: NA} dur=${nezh.durationMs ?: NA} rate=${nezh.playbackRate}]" +
            if (delivered) "" else " delivered=no"
    }

    fun loadResult(at: Long, gen: Long, seq: Long, success: Boolean, statusCode: Int, error: RemoteError?): String =
        "load-result t=$at gen=$gen seq=$seq sdk[success=$success status=$statusCode ${mediaError(error)}]"

    /** [seqFrom]: `content` (the media's id) or `last-status` (the last status's load); null: no load known. */
    fun mediaError(at: Long, gen: Long, seq: Long?, seqFrom: String?, error: RemoteError): String =
        "media-error t=$at gen=$gen seq=${seq ?: NA}${seqFrom?.let { " seqFrom=$it" } ?: ""} sdk[${mediaError(error)}]" +
            if (seq == null) " delivered=no" else ""

    /** A command handed to the SDK for the live session (written before the SDK call). */
    fun sent(at: Long, command: RemoteCommand): String = "sent t=$at ${describe(command)}"

    fun dropped(command: RemoteCommand, liveGen: Long?): String = "dropped ${describe(command)}: live gen=${liveGen ?: "none"}"

    /** 2026-12-29: a media command's answer, as the SDK gave it ([statusCode]) and as Nezh reads it ([outcome]). */
    fun commandResult(at: Long, gen: Long, seq: Long?, kind: CommandKind, outcome: CommandOutcome, statusCode: Int): String =
        "command-result t=$at gen=$gen seq=${seq ?: NA} command=$kind sdk[status=$statusCode] nezh[outcome=$outcome]"

    /**
     * H1 (2026-12-23): one line of context per adopted session ([how]: started or resumed). Only the
     * receiver's model, firmware and outputs, the receiver application's name and id (Google's
     * Default Media Receiver), and the phone's network kind: never the device's name, id or address.
     */
    fun sessionContext(
        gen: Long?,
        how: String,
        model: String?,
        firmware: String?,
        audioOut: Boolean?,
        videoOut: Boolean?,
        appName: String?,
        appId: String?,
        network: String,
    ): String = "session-context gen=${gen ?: "none"} how=$how receiver[model=${model ?: NA} firmware=${firmware ?: NA} " +
        "audioOut=${audioOut ?: NA} videoOut=${videoOut ?: NA}] app[name=${appName ?: NA} id=${appId ?: NA}] network=$network"

    /** H1: what the Cast SDK itself says a status code means (`CastReasonCodes`), by name. */
    fun reasonName(reason: Int?): String = when (reason) {
        null -> NA
        0 -> "UNKNOWN_REASON"
        1 -> "CAST_INTERNAL_ERROR"
        2 -> "CASTING_STOPPED"
        3 -> "RECEIVER_APP_NOT_RUNNING"
        4 -> "SESSION_START_FAILED"
        5 -> "SESSION_RESUME_FAILED"
        6 -> "CAST_SOCKET_ERROR"
        7 -> "CAST_TIMEOUT"
        8 -> "NETWORK_ERROR"
        9 -> "CASTING_ROUTE_CHANGED"
        10 -> "APPLICATION_LAUNCH_ERROR"
        11 -> "CAST_CANCELLED"
        else -> "reason$reason"
    }

    /** The receiver's volume as reported (remote volume). */
    fun volume(at: Long, gen: Long, volume: RemoteVolume): String =
        "volume t=$at gen=$gen sdk[level=${"%.2f".format(java.util.Locale.US, volume.level)} muted=${volume.muted}] steps=${volume.steps} fixed=${volume.fixed}"

    fun undelivered(event: RemoteEvent): String = "no playback service for ${event::class.simpleName} gen=${event.gen}: ending the session"

    /**
     * Point 8: the receiver application went away (`Cast.Listener.onApplicationDisconnected`), as
     * the SDK tells it; not read as a network loss. [phase]: the session phase the gateway knew then.
     */
    fun receiverAppDisconnected(at: Long, gen: Long?, code: Int, phase: SessionPhase): String =
        "receiver-app-disconnected t=$at gen=${gen ?: "none"} sdk[code=$code] sessionPhase=$phase"

    /**
     * Point 8: the SDK still has a session after Nezh asked to end it ([endedGen], `EndSession` sent
     * at [sentAt]); [what] the SDK did (resumed, suspended), [nowGen] the gen it has now. Recorded only.
     */
    fun endedSessionStillAlive(at: Long, what: String, endedGen: Long, sentAt: Long, nowGen: Long?): String =
        "discrepancy t=$at sdk-$what after EndSession gen=$endedGen sent t=$sentAt (${at - sentAt} ms before); sdk gen now=${nowGen ?: "none"}"

    private fun mediaError(error: RemoteError?): String = error?.let {
        "mediaError[type=${it.type ?: NA} reason=${it.reason ?: NA} detailed=${it.detailedCode ?: NA}]"
    } ?: "mediaError=none"

    private fun describe(command: RemoteCommand): String = when (command) {
        is Load -> "Load gen=${command.gen} seq=${command.seq} startMs=${command.startMs} autoplay=${command.autoplay}"
        is Seek -> "Seek gen=${command.gen} seq=${command.seq} pos=${command.positionMs}"
        is StopMedia -> "StopMedia gen=${command.gen} seq=${command.seq}"
        is EndSession -> "EndSession gen=${command.gen} stopReceiverApp=${command.stopReceiverApp}"
        is SetVolume -> "SetVolume gen=${command.gen} level=${"%.2f".format(java.util.Locale.US, command.level)}"
        is SetMuted -> "SetMuted gen=${command.gen} muted=${command.muted}"
        is Play -> "Play gen=${command.gen}"
        is Pause -> "Pause gen=${command.gen}"
        is RequestStatus -> "RequestStatus gen=${command.gen} seq=${command.seq}"
    }
}

/** A receiver status as the SDK reported it (`MediaStatus`), before Nezh reads anything into it. */
internal data class RawStatus(
    val hasMedia: Boolean,
    val playerState: Int,
    val idleReason: Int,
    val positionMs: Long,
    val durationMs: Long,
    val rate: Double,
)
