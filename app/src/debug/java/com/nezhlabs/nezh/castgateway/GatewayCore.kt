package com.nezhlabs.nezh.castgateway

import com.nezhlabs.nezh.playback.cast.CastLog
import com.nezhlabs.nezh.playback.cast.CastLink
import com.nezhlabs.nezh.playback.cast.CastSessionConfig
import com.nezhlabs.nezh.playback.cast.CommandKind
import com.nezhlabs.nezh.playback.cast.CommandResult
import com.nezhlabs.nezh.playback.cast.RequestStatus
import com.nezhlabs.nezh.playback.cast.EndSession
import com.nezhlabs.nezh.playback.cast.Load
import com.nezhlabs.nezh.playback.cast.LoadResult
import com.nezhlabs.nezh.playback.cast.MediaFailed
import com.nezhlabs.nezh.playback.cast.Pause
import com.nezhlabs.nezh.playback.cast.Play
import com.nezhlabs.nezh.playback.cast.RemoteCommand
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteEvent
import com.nezhlabs.nezh.playback.cast.RemoteMeta
import com.nezhlabs.nezh.playback.cast.RemoteSnapshot
import com.nezhlabs.nezh.playback.cast.Seek
import com.nezhlabs.nezh.playback.cast.SessionEnded
import com.nezhlabs.nezh.playback.cast.SessionResumed
import com.nezhlabs.nezh.playback.cast.SessionStartFailed
import com.nezhlabs.nezh.playback.cast.SessionStarted
import com.nezhlabs.nezh.playback.cast.SessionSuspended
import com.nezhlabs.nezh.playback.cast.Status
import com.nezhlabs.nezh.playback.cast.StopMedia
import java.util.Collections
import java.util.WeakHashMap
import com.nezhlabs.nezh.playback.cast.RemoteVolume
import com.nezhlabs.nezh.playback.cast.SetMuted
import com.nezhlabs.nezh.playback.cast.SetVolume
import com.nezhlabs.nezh.playback.cast.VolumeChanged

/** The Cast SDK calls the gateway makes; the real one wraps `RemoteMediaClient` and `SessionManager`. Main thread. */
internal interface CastSdk {
    /** [onResult]: success, the SDK's status code, and the receiver's `MediaError` if it sent one. */
    fun load(contentId: String, url: String, mime: String, meta: RemoteMeta, startMs: Long, autoplay: Boolean, onResult: (Boolean, Int, RemoteError?) -> Unit)

    /**
     * 2026-12-29: the media commands report the SDK's answer, [onResult] (success, the SDK's status
     * code); [NOT_SENT] when there is no media client to send it to.
     */
    fun play(onResult: (Boolean, Int) -> Unit)
    fun pause(onResult: (Boolean, Int) -> Unit)
    fun seek(positionMs: Long, onResult: (Boolean, Int) -> Unit)

    /**
     * Asks the receiver for its media status. When it answers, the status the SDK then holds is
     * reported (as a status, if it has one) before [onResult].
     */
    fun requestStatus(onResult: (Boolean, Int) -> Unit)
    fun stop()
    fun endSession(stopReceiverApp: Boolean)

    /** Remote volume: the receiver's volume (0.0–1.0) and mute. */
    fun setVolume(level: Double)
    fun setMuted(muted: Boolean)

    /**
     * 2A: ends this session only if the SDK still holds it as its current one; another session (a
     * new one) is never touched. False when it is not current (nothing ended).
     */
    fun endIfCurrent(): Boolean
}

/**
 * What the Debug Cast screen must tell the user. A value, not text: the screen turns it into
 * localized text; the codes and names it carries are technical and stay as they are.
 */
internal sealed interface GatewayProblem {
    /** No playback service took the session: it was ended. */
    data object PlayerNotRunning : GatewayProblem

    /** The SDK could not start the session ([code]: the SDK's status code). */
    data class StartFailed(val code: Int) : GatewayProblem

    /** No usable Google Play services ([cause]: the exception's class name). */
    data class Unavailable(val cause: String) : GatewayProblem

    /** The app's Cast options break what Nezh Cast needs ([options]: their names). */
    data class IncompatibleOptions(val options: List<String>) : GatewayProblem
}

/** What a start failure meant (defect C, 2026-12-22). */
internal enum class StartFailure {
    /** A start the user stopped (D7): already handled. */
    CANCELLED,

    /** A start that was pending failed: the controller leaves CONNECTING (as before). */
    START_FAILED,

    /** No start was pending and a live session existed that can no longer be used: it ended (involuntary). */
    LIVE_SESSION_ENDED,

    /** About another session while the live one is still the SDK's current, connected one, or about an abandoned one: ignored. */
    IGNORED,
}

/** The code of the `SessionStartFailed` the gateway delivers when the user stops a starting session (D7); not an SDK code. */
internal const val START_CANCELLED = -1

/** The status code of a command that could not be sent (no media client); not an SDK code. */
internal const val NOT_SENT = -1

/** Where the gateway reaches the playback service: `CastModeHub` (false: no service attached). */
internal interface RemoteHub {
    fun connect(config: CastSessionConfig): Boolean
    fun deliver(event: RemoteEvent): Boolean
    fun stopCasting(): Boolean
}

/**
 * The gateway without the SDK (stage6r-b1-design.md §2, §3.3): executes the controller's commands
 * and reports the SDK's session and media callbacks as [RemoteEvent]s. It decides nothing about
 * playback: queue, advance, errors and the return to local are the controller's. It only numbers
 * sessions (`gen`, one more on every start and resume, process-wide) and drops commands for a
 * session that is no longer live. Main thread: [post] puts the controller's commands there.
 *
 * Diagnostics (S7.0): every receiver status, load result and media error is written to [logger] as
 * one [GatewayLog] line, when the SDK delivers it; nothing is logged on a timer.
 */
internal class GatewayCore(
    private val hub: RemoteHub,
    private val configFor: (CastLink) -> CastSessionConfig,
    private val clock: () -> Long,
    private val post: (Runnable) -> Unit,
    private val logger: (String) -> Unit = ::logcat,
) : CastLink {
    private var sdk: CastSdk? = null
    private var nextGen = 0L

    /** The live session's gen; null without one. */
    var liveGen: Long? = null
        private set
    private var last: RemoteSnapshot? = null

    /** Point 8 (diagnostics only): the last `EndSession` executed, (gen, time); null after the SDK ended it. */
    private var endSent: Pair<Long, Long>? = null

    /** Something the user should know (the player was not running, a session failed). */
    var problem: GatewayProblem? = null
        private set

    /**
     * The SDK session (its identity only) the controller was told is starting, while it has neither
     * started nor failed yet (D6); null when none.
     */
    private var startPending: Any? = null

    /**
     * The SDK sessions the user stopped while they were starting (D7): never delivered to the
     * controller, ended if the SDK still starts them; their late callbacks touch nothing. Every one is
     * kept, not only the last (no SDK ordering is assumed). Weak keys: an entry goes only when nothing
     * references the session, so the SDK can no longer call back with it. `CastSession` does not
     * override `equals`/`hashCode` (SDK 22.3.1), so its keys compare by identity.
     */
    private val cancelled: MutableSet<Any> = Collections.newSetFromMap(WeakHashMap())

    /** The SDK session (its identity) behind [liveGen]; null without one. */
    private var liveAttempt: Any? = null

    /**
     * 2A: the SDK sessions Nezh asked to end (`EndSession`: the reconnection window ended, a stop,
     * the service going). The SDK may keep or resume one later; it is never adopted again, and its
     * callbacks never touch the live session. Weak identity keys, as [cancelled].
     */
    private val abandoned: MutableSet<Any> = Collections.newSetFromMap(WeakHashMap())

    // --- From the controller (NezhPlayback thread) -------------------------------------------------

    override fun send(command: RemoteCommand) {
        post { execute(command) }
    }

    fun execute(command: RemoteCommand) {
        val target = sdk
        if (command.gen != liveGen || target == null) {
            log(GatewayLog.dropped(command, liveGen))
            return
        }
        log(GatewayLog.sent(clock(), command))
        when (command) {
            is Load -> target.load(command.contentId, command.url, command.mime, command.meta, command.startMs, command.autoplay) { ok, code, error ->
                log(GatewayLog.loadResult(clock(), command.gen, command.seq, ok, code, error))
                deliver(LoadResult(command.gen, command.seq, ok, code, error))
            }
            is Play -> target.play(answer(command.gen, command.seq, CommandKind.PLAY))
            is Pause -> target.pause(answer(command.gen, command.seq, CommandKind.PAUSE))
            is Seek -> target.seek(command.positionMs, answer(command.gen, command.seq, CommandKind.SEEK))
            is RequestStatus -> target.requestStatus(answer(command.gen, command.seq, CommandKind.REQUEST_STATUS))
            is StopMedia -> target.stop()
            is SetVolume -> target.setVolume(command.level)
            is SetMuted -> target.setMuted(command.muted)
            is EndSession -> {
                endSent = command.gen to clock()
                // Unit: a caller without session identity (tests); nothing to remember.
                liveAttempt?.takeIf { it != Unit }?.let { abandoned += it }
                target.endSession(command.stopReceiverApp)
            }
        }
    }

    /**
     * 2026-12-29: a media command's answer, logged and handed to the controller as it is (accepted,
     * failed, unknown or replaced: [CastTranslation.commandOutcome]); the controller decides.
     */
    private fun answer(gen: Long, seq: Long?, kind: CommandKind): (Boolean, Int) -> Unit = { success, code ->
        val outcome = CastTranslation.commandOutcome(success, code)
        log(GatewayLog.commandResult(clock(), gen, seq, kind, outcome, code))
        deliver(CommandResult(gen, seq, kind, outcome, code))
    }

    /**
     * The user stops casting. True when the gateway must end the SDK session itself: no controller,
     * or (D7) a session still starting, which the controller leaves at once (CONNECTING -> LOCAL).
     */
    fun stopCasting(): Boolean {
        val attempt = startPending ?: return !hub.stopCasting()
        startPending = null
        cancelled += attempt
        log("stop while the session starts: start cancelled, the session is ended")
        deliver(SessionStartFailed(nextGen, START_CANCELLED))
        return true
    }

    /** Whether [attempt] is a session the user stopped while it was starting (D7). */
    fun isCancelled(attempt: Any): Boolean = attempt in cancelled

    /** 2A: a session Nezh abandoned that is not the live one: its callbacks change nothing. */
    fun isStale(attempt: Any): Boolean = attempt in abandoned && attempt !== liveAttempt

    // --- From the SDK (main thread) ----------------------------------------------------------------

    /** A route was chosen: the playback service waits for the session. */
    fun onSessionStarting(attempt: Any = Unit) {
        problem = null
        startPending = if (hub.connect(configFor(this))) attempt else null
        if (startPending == null) {
            problem = GatewayProblem.PlayerNotRunning
            log("session starting but no playback service: ending it")
            sdk?.endSession(true)
        }
    }

    fun onSessionStarted(session: CastSdk, attempt: Any = Unit) {
        if (isCancelled(attempt)) {
            log("a stopped session started anyway: ending it, not delivered")
            session.endSession(true)
            return
        }
        startPending = null
        endSent = null
        // A session that starts is the user's new choice, even if the SDK reuses an object.
        abandoned -= attempt
        liveAttempt = attempt
        sdk = session
        val gen = ++nextGen
        liveGen = gen
        last = null
        // Without a playback service, deliver() ends the session.
        deliver(SessionStarted(gen))
    }

    /**
     * A start failure. Defect C (2026-12-22, `traidor`): the SDK reported one (2252) with no start
     * pending while a session was live; clearing that session silently left the controller remote
     * with nothing reachable. Now, with no start pending: if the live session is still the SDK's
     * current, connected one ([liveStillUsable]) and the failure is about another session, it is
     * ignored; otherwise the live session is ended as an involuntary end (the controller returns to
     * local, paused, by its usual rules).
     */
    fun onSessionStartFailed(code: Int, attempt: Any = Unit, liveStillUsable: Boolean = false): StartFailure {
        if (isCancelled(attempt)) {
            log("stopped session: start failed code=$code (already back to local)")
            return StartFailure.CANCELLED
        }
        if (isStale(attempt)) {
            log("abandoned session: start failed code=$code: ignored")
            return StartFailure.IGNORED
        }
        val gen = liveGen
        if (startPending == null && gen != null) {
            if (liveStillUsable && attempt !== liveAttempt) {
                log("start failed code=$code for another session while gen=$gen is live and current: ignored")
                return StartFailure.IGNORED
            }
            log("start failed code=$code with no start pending while gen=$gen was live: the live session ended")
            val lastStatus = last
            problem = GatewayProblem.StartFailed(code)
            clear()
            deliver(SessionEnded(gen, code, lastStatus))
            return StartFailure.LIVE_SESSION_ENDED
        }
        startPending = null
        problem = GatewayProblem.StartFailed(code)
        clear()
        deliver(SessionStartFailed(nextGen, code))
        return StartFailure.START_FAILED
    }

    fun onSessionSuspended(reason: Int, attempt: Any = Unit) {
        if (isStale(attempt)) return log("abandoned session suspended (reason=$reason): ignored")
        endedStillAlive("suspended", liveGen)
        liveGen?.let { deliver(SessionSuspended(it, reason)) }
    }

    /**
     * True when the resumed session is adopted. 2A: one Nezh abandoned is not: it is ended if the SDK
     * still holds it as current (never another one), and the live session, if any, is left as it is.
     */
    fun onSessionResumed(session: CastSdk, attempt: Any = Unit): Boolean {
        if (attempt in abandoned) {
            endedStillAlive("resumed", liveGen.takeIf { liveAttempt !== attempt }, liveGen.takeIf { liveAttempt === attempt })
            val ended = session.endIfCurrent()
            log("abandoned session resumed by the SDK: not adopted; ${if (ended) "ended" else "not current, left alone"}")
            return false
        }
        val previous = liveGen
        liveAttempt = attempt
        sdk = session
        val gen = ++nextGen
        liveGen = gen
        endedStillAlive("resumed", gen, previous)
        deliver(SessionResumed(gen))
        return true
    }

    /** Point 8: the SDK acts on a session Nezh already asked to end; logged, nothing else. */
    private fun endedStillAlive(what: String, nowGen: Long?, sessionGen: Long? = nowGen) {
        val (gen, at) = endSent ?: return
        if (gen == sessionGen) log(GatewayLog.endedSessionStillAlive(clock(), what, gen, at, nowGen))
    }

    /**
     * Ended, or a resume that failed: the session is gone. [sdkReason]: the SDK's reading of [code]
     * (`CastReasonCodes`), handed on as a [SessionEndReason] (D8); null when the SDK gave none.
     */
    fun onSessionEnded(code: Int, attempt: Any = Unit, sdkReason: Int? = null) {
        if (isCancelled(attempt)) return log("stopped session ended code=$code (already back to local)")
        if (isStale(attempt)) return log("abandoned session ended code=$code: ignored (not the live session)")
        val gen = liveGen
        val lastStatus = last
        val endedBeforeStart = startPending != null
        startPending = null
        // Gone already: nothing to end if the service is gone too.
        clear()
        when {
            gen != null -> deliver(SessionEnded(gen, code, lastStatus, CastTranslation.endReason(sdkReason)))
            // D6: cancelled before it started (2154): the controller waits in CONNECTING; it is a failed start.
            endedBeforeStart -> deliver(SessionStartFailed(nextGen, code))
        }
    }

    /** A receiver status; [source] says whether it is a new SDK update or one read again on a resume. */
    fun onStatus(
        contentId: String?,
        playerState: Int,
        idleReason: Int,
        positionMs: Long,
        durationMs: Long,
        rate: Double,
        source: StatusSource = StatusSource.UPDATE,
    ) {
        val at = clock()
        val snapshot = CastTranslation.snapshot(contentId, playerState, idleReason, positionMs, durationMs, rate, at)
        val raw = RawStatus(contentId != null, playerState, idleReason, positionMs, durationMs, rate)
        val gen = liveGen
        log(GatewayLog.status(at, gen, source, raw, snapshot, delivered = gen != null))
        if (gen == null) return
        last = snapshot
        deliver(Status(gen, snapshot))
    }

    /**
     * The receiver's volume (a session's start or resume, or `Cast.Listener.onVolumeChanged`), for the
     * live session only; an abandoned session's is ignored (2A).
     */
    fun onVolume(volume: RemoteVolume, attempt: Any = Unit) {
        if (isStale(attempt)) return
        val gen = liveGen ?: return
        log(GatewayLog.volume(clock(), gen, volume))
        deliver(VolumeChanged(gen, volume))
    }

    /** A `MediaError` after the load: it belongs to the load the receiver has ([contentId]). */
    fun onMediaError(contentId: String?, error: RemoteError) {
        val gen = liveGen ?: return
        val fromContent = com.nezhlabs.nezh.playback.cast.RemoteContentId.parse(contentId)?.seq
        val seq = fromContent ?: last?.seq
        val seqFrom = when {
            fromContent != null -> "content"
            seq != null -> "last-status"
            else -> null
        }
        log(GatewayLog.mediaError(clock(), gen, seq, seqFrom, error))
        if (seq == null) return
        deliver(MediaFailed(gen, seq, error))
    }

    private fun deliver(event: RemoteEvent): Boolean {
        val delivered = hub.deliver(event)
        if (!delivered) {
            log(GatewayLog.undelivered(event))
            sdk?.endSession(true)
        }
        return delivered
    }

    private fun clear() {
        endSent = null
        liveAttempt = null
        sdk = null
        liveGen = null
        last = null
    }

    private fun log(message: String) = logger(message)
}

/** The real logger: Logcat, tag `NezhCast`. JVM tests inject their own; there `Log` is a stub. */
private fun logcat(message: String) {
    CastLog.i(message)
}
