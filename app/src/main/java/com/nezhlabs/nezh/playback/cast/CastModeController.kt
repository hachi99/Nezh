package com.nezhlabs.nezh.playback.cast

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.util.UnstableApi
import androidx.annotation.OptIn
import com.nezhlabs.nezh.playback.PlaybackErrorReport
import com.nezhlabs.nezh.playback.PositionSource
import com.nezhlabs.nezh.playback.Transport
import com.nezhlabs.nezh.playback.displayTitle
import com.nezhlabs.nezh.playback.entryId
import com.nezhlabs.nezh.playback.indexOfEntry
import com.nezhlabs.nezh.playback.savedPosition

/** What the cast mode controller needs from the playback service (stage6r-b1-design.md §5.7). NezhPlayback thread. */
internal interface CastHost {
    /** The local player: in remote mode it stays idle and is only the queue model. */
    val model: ExoPlayer

    /** Remote mode: [player] in the session and the remote seams; null: the local ones back. */
    fun useSeams(player: RemoteSessionPlayer?, transport: Transport?, positionSource: PositionSource?)

    /** The "play next" block's explicit trigger (§5.3). */
    fun currentEntryChanged()

    fun saveAll()

    /** The remote playing state or position changed: save it, and run or stop the save timer. */
    fun remoteStateChanged()

    /** The sleep timer stops at the end of this song. */
    val sleepAtEndOfSong: Boolean

    /** The song the sleep timer waited for ended. */
    fun endOfSongReached()

    /** The logical play intent changed (the sleep timer's late-deadline rule). */
    fun playWhenReadyChanged(playWhenReady: Boolean)

    /** Point 4: the index's tags for track [mediaId]; null while the library is not loaded or without the track. */
    fun remoteTags(mediaId: String): RemoteTags?

    /** A remote failure, decided as local errors are; true if it skipped to the next entry. */
    fun remoteFailure(report: PlaybackErrorReport): Boolean

    /** The receiver played the current load: the run of failures is over. */
    fun remotePlaying()

    /** A new load or the return to local: a remote failure no longer stops playback. */
    fun clearRemoteFailure()

    /**
     * Remote mode started ([active]) or ended (D1, stage7-d1-d2-fix-design.md): while it lasts the
     * service stays in the foreground, paused or not. Called only by the controller, on each change.
     */
    fun remoteModeChanged(active: Boolean)

    /**
     * D8 (P-D8-2): the session ended without Nezh asking while the receiver was playing, so it may
     * play its buffer on for a while; Nezh can no longer reach it. Once per such end, after local is back.
     */
    fun receiverMayPlayOn()
}

/**
 * Remote mode (stage6r-b1-design.md §§3–8): the state machine (S3 `CastModeState`) driven by the
 * receiver's events and the session's transport, with the S3 rules. Nezh keeps the queue in the
 * idle local player ([CastHost.model]); the receiver gets one entry at a time. Everything runs on
 * the NezhPlayback thread ([handler]); its only delayed tasks are the two windows and the seek
 * settle, each armed only while it is waited for. No polling.
 */
internal class CastModeController(private val host: CastHost, private val handler: Handler) : RemotePlayback {

    var state = CastModeState.LOCAL
        private set

    /** From the session's start until local playback is back. */
    val isRemote: Boolean
        get() = state != CastModeState.LOCAL && state != CastModeState.CAST_REQUESTED && state != CastModeState.CONNECTING

    private val model: ExoPlayer get() = host.model

    /** The local player (the queue model in remote mode), for checks: read on this thread only. */
    val localPlayer: Player get() = host.model
    private var config: CastSessionConfig? = null
    private var closed = false

    private var activeGen: Long? = null
    private var highestGen = -1L
    private var resumedAwaitingStatus = false
    private var nextSeq = 0L
    private var currentSeq: Long? = null
    /** The entry the current (or last) load is about; null when the receiver has none of Nezh's. */
    private var loadEntryId: String? = null
    private var loadStartMs = 0L
    /** The format verdict of the current load's file (D5); null until its delivery is ready. */
    private var loadSupport: ReceiverSupport? = null
    private var autoplay = false
    /** The session's first load has not succeeded yet (a failure then is a transfer failure, §6.3). */
    private var firstLoad = true

    /** The logical play intent: what the user wants, whatever the receiver reports. */
    private var logicalPlayWhenReady = false
    /** A Play or Pause sent and not yet seen in a status: an older contrary status is ignored. */
    private var awaitingPlaying: Boolean? = null
    /** The last status of the current load, for display (a seek moves its position at once). */
    private var shownStatus: RemoteSnapshot? = null
    /** The current load finished and stayed there (sleep timer's end of song, or the queue's end). */
    private var finishedAtEnd = false
    private var remoteError: PlaybackException? = null

    private var contact = RemoteContact()
    private var playWhenReadyBeforeStop = false
    private var stoppingAfterTransferFailure = false
    private var seekGate = SeekGate.IDLE

    private var remotePlayer: RemoteSessionPlayer? = null
    private val transport = RemoteTransport()
    private val positionSource = RemotePositionSource()

    private val reconnectWindow = Runnable { onReconnectWindowElapsed() }
    private val confirmationWindow = Runnable { onConfirmationWindowElapsed() }
    private val seekSettle = Runnable { applySeek(seekGate.settled()) }
    private val reconcile = Runnable { reconcileCurrentEntry() }
    private val stallWindow = Runnable { onStallWindowElapsed() }

    /** D4: the load whose BUFFERING armed [stallWindow] (null: not armed), and its frozen position. */
    private var stallSeq: Long? = null
    private var stallPositionMs = 0L

    /** D4: the load the stall recovery started; its own stall fails it (one reload per stall, no loop). */
    private var stallReloadSeq: Long? = null

    /** Defect A: the current load's `Load` was sent to the receiver (false until its delivery result is sent). */
    private var loadSent = false

    /** 2C: the current load has reported PLAYING or PAUSED (its position is the receiver's own from then on). */
    private var loadPositioned = false

    /** Remote volume: the receiver's own, as last reported for this session (its one source of truth); null: not known. */
    private var receiverVolume: RemoteVolume? = null

    /** Finding 2B (2026-12-21): the position shown while suspended, frozen where the suspension began. */
    private var suspendedAtMs = 0L

    /**
     * 2026-12-29 (the 2026-12-27 incident): a status request sent after a user's command, until the
     * receiver's status of the current load or the request's own answer comes. At most one at a time.
     */
    private var pendingCheck: PendingCheck? = null

    /** The last seek target sent for the current load: a failed seek's recovery loads from it. */
    private var lastSeekMs: Long? = null

    /** [after]: the user's command that led to the request; [seekTargetMs]: its target, for a seek. */
    private data class PendingCheck(val seq: Long, val after: CommandKind, val seekTargetMs: Long?)

    /** Registered on the model only in remote mode. */
    private val modelWatch = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // The one trigger of the "play next" block in remote mode (§5.3): the model moved.
            host.currentEntryChanged()
            scheduleReconcile()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = scheduleReconcile()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = guardModel()
        override fun onPlaybackStateChanged(playbackState: Int) = guardModel()
    }

    // --- Entry points ---------------------------------------------------------------------------

    /** A route was chosen (S6: the gateway; S5: tests): waits for the session to start. */
    fun connect(config: CastSessionConfig): Boolean {
        if (closed || state != CastModeState.LOCAL) return false
        this.config = config
        move(CastInput.CastRequested)
        move(CastInput.RouteSelected)
        log("connecting")
        return true
    }

    /** The user stops casting (§6.3, voluntary). */
    fun stopCasting() {
        if (!move(CastInput.StopCasting)) return
        beginStop(afterTransferFailure = false)
    }

    fun onEvent(event: RemoteEvent) {
        if (closed) return
        when (event) {
            is SessionStarted -> onSessionStarted(event.gen)
            is SessionStartFailed -> if (state == CastModeState.CONNECTING && move(CastInput.SessionStartFailed)) {
                log("session start failed code=${event.code}; local untouched")
                config = null
            }
            is SessionResumed -> when {
                state == CastModeState.SUSPENDED -> if (adopt(event.gen)) {
                    if (loadNeverSent()) resumeWithUnsentLoad() else resumedAwaitingStatus = true
                }
                // Point 8 (diagnostics only): the SDK has a live session Nezh does not hold.
                else -> log("discrepancy: the SDK resumed session gen=${event.gen}; not adopted in $state")
            }
            else -> if (matchSession(activeGen, event.gen) != EventMatch.CURRENT) drop(event) else onSessionEvent(event)
        }
    }

    /** The service is going away: the receiver is asked to stop; local playback is never started (§7.2). */
    fun stop() {
        if (closed) return
        closed = true
        cancelTasks()
        val gen = activeGen
        if (isRemote && gen != null) {
            currentSeq?.let { send(StopMedia(gen, it)) }
            send(EndSession(gen, stopReceiverApp = true))
        }
        config?.delivery?.stopAll()
        if (isRemote) model.removeListener(modelWatch)
    }

    // --- Session ----------------------------------------------------------------------------------

    private fun adopt(gen: Long): Boolean {
        if (!adoptsSession(highestGen, gen)) {
            log("dropped start/resume of an older session gen=$gen")
            return false
        }
        highestGen = gen
        activeGen = gen
        return true
    }

    private fun onSessionStarted(gen: Long) {
        if (state != CastModeState.CONNECTING) return log("discrepancy: the SDK started session gen=$gen; not adopted in $state")
        if (!adopt(gen)) return
        move(CastInput.SessionStarted)
        enterRemote()
    }

    private fun onSessionEvent(event: RemoteEvent) {
        when (event) {
            is SessionSuspended -> {
                // Finding 2B: the receiver may be gone; the shown position stops where it was.
                val frozen = currentPosition()
                if (move(CastInput.Suspended)) onSuspended(frozen, event)
            }
            is SessionEnded -> {
                event.last?.takeIf { matchLoad(activeGen, currentSeq, event.gen, it.seq) == EventMatch.CURRENT }?.let { contact = contact.status(startPositionKept(it)) }
                onSessionEnded(event.code, event.reason)
            }
            is CommandResult -> onCommandResult(event)
            is LoadResult -> if (isCurrentLoad(event.gen, event.seq)) onLoadResult(event) else drop(event)
            is MediaFailed -> if (isCurrentLoad(event.gen, event.seq)) fail(mediaSignal(event.error, event.seq)) else drop(event)
            is Status -> if (isCurrentLoad(event.gen, event.snapshot.seq)) onStatus(event.snapshot) else drop(event)
            is VolumeChanged -> {
                receiverVolume = event.volume
                refresh()
            }
            else -> drop(event)
        }
    }

    private fun onSuspended(frozenMs: Long, event: SessionSuspended) {
        suspendedAtMs = frozenMs
        pendingCheck = null
        clearStall()
        log("suspended reason=${event.reason} at $frozenMs ms")
        handler.postDelayed(reconnectWindow, requireConfig().reconnectWindowMs)
        refresh()
    }

    private fun isCurrentLoad(gen: Long, seq: Long?) = matchLoad(activeGen, currentSeq, gen, seq) == EventMatch.CURRENT

    /** §6.2: local stops before anything is sent to the receiver: a gap, never an overlap. */
    private fun enterRemote() {
        val captured = captureOnEnter(model.playbackState, model.currentPosition, model.playWhenReady)
        logicalPlayWhenReady = captured.play
        firstLoad = true
        contact = RemoteContact()
        loadEntryId = null
        receiverVolume = null
        loadStartMs = captured.positionMs
        // The remote seams first: the saves the local stop causes already read the remote side.
        val player = RemoteSessionPlayer(model, this).also { remotePlayer = it }
        host.useSeams(player, transport, positionSource)
        model.playWhenReady = false
        model.stop()
        // After the stop: from here on the model must stay idle (its own stop is not a violation).
        model.addListener(modelWatch)
        log("remote mode: local stopped at ${captured.positionMs} ms, intent play=${captured.play}")
        if (model.mediaItemCount == 0) {
            move(CastInput.QueueEmptied)
            refresh()
        } else {
            startLoad(captured.positionMs)
        }
    }

    private fun onSessionEnded(code: Int, reason: SessionEndReason) {
        when (state) {
            CastModeState.CONNECTING -> if (move(CastInput.SessionEnded)) config = null
            CastModeState.STOPPING_REMOTE -> if (move(CastInput.SessionEnded)) returnLocal(Departure.VOLUNTARY)
            else -> {
                // D8: only an end while the receiver was playing (not paused, loading or suspended),
                // and not when the SDK says the receiver stopped (2026-12-29: 2055 with
                // RECEIVER_APP_NOT_RUNNING came after the receiver had been idle for 5 minutes).
                val receiverWasPlaying = state == CastModeState.REMOTE_PLAYING
                if (move(CastInput.SessionEnded)) {
                    log("session ended code=$code reason=$reason (involuntary)")
                    returnLocal(Departure.INVOLUNTARY)
                    when {
                        !receiverWasPlaying -> Unit
                        reason.receiverMayPlayOn -> host.receiverMayPlayOn()
                        else -> log("D8: not told: the SDK says $reason")
                    }
                }
            }
        }
    }

    private fun onReconnectWindowElapsed() {
        if (!move(CastInput.ReconnectWindowElapsed)) return
        log("reconnection window elapsed")
        activeGen?.let { send(EndSession(it, stopReceiverApp = true)) }
        returnLocal(Departure.INVOLUNTARY)
    }

    // --- Loads ------------------------------------------------------------------------------------

    /** Loads the model's current entry from [startMs] (§3.3: a new `seq`; the load is recorded before `Load`). */
    private fun startLoad(startMs: Long) {
        val cfg = config ?: return
        val gen = activeGen ?: return
        val entry = model.currentMediaItem ?: return
        if (!move(CastInput.LoadStarted)) return
        clearStall()
        val before = currentPosition()
        val seq = nextSeq++
        currentSeq = seq
        loadEntryId = entry.entryId()
        loadStartMs = startMs
        loadSupport = null
        contact = contact.loaded(seq, startMs)
        loadPositioned = false
        loadSent = false
        shownStatus = null
        finishedAtEnd = false
        awaitingPlaying = null
        remoteError = null
        handler.removeCallbacks(seekSettle)
        seekGate = SeekGate.IDLE
        pendingCheck = null
        lastSeekMs = null
        host.clearRemoteFailure()
        log("load seq=$seq index=${model.currentMediaItemIndex} startMs=$startMs")
        cfg.delivery.prepare(gen, seq, entry) { result -> handler.post { onDelivery(result) } }
        refresh(jumpFromMs = before)
        host.remoteStateChanged()
    }

    private fun onDelivery(result: DeliveryResult) {
        if (closed || state != CastModeState.REMOTE_LOADING || !isCurrentLoad(result.gen, result.seq)) {
            log("dropped delivery result seq=${result.seq}")
            return
        }
        when (result) {
            is DeliveryResult.Failed -> fail(result.reason)
            is DeliveryResult.Ready -> {
                // Point 4: the entry this load prepared (its identity: loadEntryId), never whatever is
                // current now, so the meta and the cover are always those of the audio sent.
                val entry = preparedEntry() ?: return log("load seq=${result.seq}: its entry left the queue; not sent")
                loadSupport = result.support
                autoplay = logicalPlayWhenReady
                send(
                    Load(
                        gen = result.gen,
                        seq = result.seq,
                        contentId = RemoteContentId(checkNotNull(loadEntryId), result.seq).value,
                        url = result.url,
                        mime = result.mime,
                        meta = remoteMeta(entry.displayTitle(), host.remoteTags(entry.mediaId), result.imageUrl),
                        startMs = loadStartMs,
                        autoplay = autoplay,
                    ),
                )
                loadSent = true
            }
        }
    }

    /** The queue entry the current load was made for; null when it left the queue (a reconcile follows). */
    private fun preparedEntry(): MediaItem? {
        val id = loadEntryId ?: return null
        val index = model.indexOfEntry(id) ?: return null
        return model.getMediaItemAt(index)
    }

    private fun onLoadResult(result: LoadResult) {
        if (state != CastModeState.REMOTE_LOADING) return drop(result)
        if (!result.ok) {
            val error = result.error
            fail(if (error?.detailedCode != null) mediaSignal(error, result.seq) else RemoteFailureSignal.LoadFailed(result.statusCode, loadSupport))
            return
        }
        firstLoad = false
        move(CastInput.LoadSucceeded(logicalPlayWhenReady))
        // D5: the receiver already gave up on this load before its result arrived.
        if (shownStatus?.let { it.state == ReceiverState.IDLE && it.idleReason == IdleReason.ERROR } == true) {
            fail(receiverGaveUp())
            return
        }
        when (followUpAfterLoad(autoplay, logicalPlayWhenReady)) {
            LoadFollowUp.PLAY -> sendPlaying(true)
            LoadFollowUp.PAUSE -> sendPlaying(false)
            LoadFollowUp.NONE -> Unit
        }
        refresh()
        host.remoteStateChanged()
    }

    private fun mediaSignal(error: RemoteError, seq: Long) =
        RemoteFailureSignal.Media(error.detailedCode, requireConfig().delivery.httpOutcome(seq))

    /** D5: the current load, accepted by the receiver, ended in `IDLE/ERROR`. */
    private fun receiverGaveUp() = RemoteFailureSignal.ReceiverGaveUp(
        loadSupport,
        currentSeq?.let { requireConfig().delivery.httpOutcome(it) } ?: HttpOutcome.NO_REQUEST,
    )

    /** §8: classified, then the shared skip rules; a transfer failure ends casting (§6.3). */
    @OptIn(UnstableApi::class) // PlaybackException(message, cause, code)
    private fun fail(signal: RemoteFailureSignal) {
        val failure = classifyRemoteFailure(signal, firstLoad)
        if (!move(CastInput.Failed)) return
        clearStall()
        // F (2026-12-23): a diagnostic reading next to the decision, for the logs only.
        log("load seq=$currentSeq failed: $signal -> ${failure.kind}/${failure.stage} transfer=${failure.transferFailure} diagnosis=${diagnoseRemoteFailure(signal)} afterPlaying=$loadPositioned")
        if (failure.transferFailure) {
            move(CastInput.TransferFailed)
            beginStop(afterTransferFailure = true)
            return
        }
        val item = model.currentMediaItem
        val report = PlaybackErrorReport(failure.kind, item?.displayTitle().orEmpty(), failure.stage, codeOf(signal), item?.mediaId.orEmpty())
        // May skip: the transport then starts the next load, from LOAD_FAILED.
        if (host.remoteFailure(report)) return
        if (state != CastModeState.LOAD_FAILED) return
        move(CastInput.ErrorKept)
        remoteError = PlaybackException(report.code, null, PlaybackException.ERROR_CODE_REMOTE_ERROR)
        refresh()
        host.remoteStateChanged()
    }

    private fun codeOf(signal: RemoteFailureSignal): String = when (signal) {
        is RemoteFailureSignal.Delivery -> "CAST_DELIVERY_${signal.name}"
        is RemoteFailureSignal.Media -> "CAST_MEDIA_ERROR_${signal.detailedCode ?: "UNKNOWN"} (HTTP ${signal.outcome})"
        is RemoteFailureSignal.LoadFailed -> "CAST_LOAD_FAILED_${signal.statusCode}"
        is RemoteFailureSignal.ReceiverGaveUp -> "CAST_RECEIVER_IDLE_ERROR (HTTP ${signal.outcome})"
        RemoteFailureSignal.ReceiverStalled -> "CAST_RECEIVER_STALLED"
    }

    // --- Statuses ---------------------------------------------------------------------------------

    private fun onStatus(reported: RemoteSnapshot) {
        val status = startPositionKept(reported)
        contact = contact.status(status)
        shownStatus = status
        if (seekGate.inFlight) {
            handler.removeCallbacks(seekSettle)
            applySeek(seekGate.settled())
        }
        if (answersCheck(status)) {
            refresh()
            host.remoteStateChanged()
            return
        }
        when (state) {
            CastModeState.SUSPENDED -> if (resumedAwaitingStatus) {
                resumedAwaitingStatus = false
                handler.removeCallbacks(reconnectWindow)
                move(CastInput.Resumed(status.state))
                logicalPlayWhenReady = state == CastModeState.REMOTE_PLAYING
                log("resumed: $state")
                // R2: queue changes made while suspended were not reconciled (no transport then).
                scheduleReconcile()
            }
            CastModeState.STOPPING_REMOTE -> if (contact.confirmedStop(Departure.VOLUNTARY)) {
                move(CastInput.StopConfirmed)
                finishStop()
                return
            }
            CastModeState.REMOTE_LOADING -> Unit // the load result decides
            else -> onPlaybackStatus(status)
        }
        refresh()
        host.remoteStateChanged()
    }

    private fun onPlaybackStatus(status: RemoteSnapshot) {
        watchForStall(status)
        val expected = awaitingPlaying
        when (status.state) {
            ReceiverState.PLAYING -> {
                host.remotePlaying()
                if (expected == false) return // a status from before our pause
                awaitingPlaying = null
                if (state == CastModeState.REMOTE_PAUSED && move(CastInput.Playing)) setLogicalPlayWhenReady(true)
            }
            ReceiverState.PAUSED -> {
                if (expected == true) return // a status from before our play
                awaitingPlaying = null
                if (state == CastModeState.REMOTE_PLAYING && move(CastInput.Paused)) setLogicalPlayWhenReady(false)
            }
            ReceiverState.IDLE -> when (idleMeaning(status.idleReason)) {
                IdleMeaning.TRACK_ENDED -> onTrackFinished()
                IdleMeaning.TAKEN_OVER -> if (move(CastInput.TakenOver)) setLogicalPlayWhenReady(false)
                IdleMeaning.STOPPED_OUTSIDE -> if (move(CastInput.StoppedOutside)) {
                    loadEntryId = null
                    currentSeq = null
                    setLogicalPlayWhenReady(false)
                }
                // D5: an accepted load the receiver gave up on, with or without a MediaError to come.
                // A MediaFailed for the same load afterwards is not accepted again (state machine).
                IdleMeaning.FAILED -> fail(receiverGaveUp())
                IdleMeaning.NONE -> Unit
            }
            else -> Unit
        }
    }

    // --- D4: a receiver stuck in BUFFERING (policy A, owner decision 2026-12-21) -------------------

    /**
     * A stalled receiver sends nothing more, so no event can mark the stall: one one-shot window per
     * load, armed by a BUFFERING of the current load while playing is wanted, cleared by any other
     * status of it (and by pause, stop, a new load, suspension, the session's end). Repeated
     * BUFFERING statuses do not re-arm it. A status without a position arms nothing (no frozen
     * position to reload from); with the real gateway a BUFFERING always has one.
     */
    private fun watchForStall(status: RemoteSnapshot) {
        if (status.state != ReceiverState.BUFFERING) return clearStall()
        if (stallSeq != null || state != CastModeState.REMOTE_PLAYING || !logicalPlayWhenReady) return
        val seq = currentSeq ?: return
        stallPositionMs = status.positionMs ?: return
        stallSeq = seq
        handler.postDelayed(stallWindow, requireConfig().stallWindowMs)
    }

    private fun clearStall() {
        stallSeq = null
        handler.removeCallbacks(stallWindow)
    }

    /** The first stall of a load reloads its entry once from the frozen position; a stall of that reload fails. */
    private fun onStallWindowElapsed() {
        val seq = stallSeq ?: return
        stallSeq = null
        // Only for the load that armed it, still current, still wanted playing, still on the same entry.
        val stillStalled = seq == currentSeq && state == CastModeState.REMOTE_PLAYING && logicalPlayWhenReady &&
            acceptsTransport() && loadEntryId != null && loadEntryId == model.currentMediaItem?.entryId()
        if (!stillStalled) return
        if (seq == stallReloadSeq) {
            log("load seq=$seq stalled again in BUFFERING")
            // The receiver still holds the media: it is stopped, so it cannot start playing later.
            activeGen?.let { send(StopMedia(it, seq)) }
            fail(RemoteFailureSignal.ReceiverStalled)
            return
        }
        log("load seq=$seq stalled in BUFFERING at $stallPositionMs ms: loading it again once")
        startLoad(stallPositionMs)
        stallReloadSeq = currentSeq
    }

    /** Defect A: the current load was started but its `Load` never reached the receiver. */
    private fun loadNeverSent(): Boolean = currentSeq != null && loadEntryId != null && !loadSent

    /**
     * Defect A (2026-12-22, `traidor`): the session was suspended while the current load was being
     * prepared, so its delivery result was dropped and no `Load` was sent; the resume then waited for a
     * status of that load, which never came, and the reconnection window ended a working session.
     * Now the resume completes at once (the receiver has none of this load: REMOTE_IDLE) and that
     * entry is loaded again, once, from its own start position and with the user's play intent. If the
     * queue moved meanwhile, the reconcile (R2) decides what to load.
     */
    private fun resumeWithUnsentLoad() {
        handler.removeCallbacks(reconnectWindow)
        resumedAwaitingStatus = false
        if (!move(CastInput.Resumed(ReceiverState.IDLE))) return
        log("resumed: load seq=$currentSeq was never sent; loading its entry again")
        if (loadEntryId == model.currentMediaItem?.entryId()) startLoad(loadStartMs) else scheduleReconcile()
        refresh()
        host.remoteStateChanged()
    }

    /**
     * 2C (S7 hardware logs, `cine`): a load asked to start at X > 0 is first reported LOADING and
     * BUFFERING at position 0, then PAUSED or PLAYING at X. Until the load's first PLAYING or PAUSED,
     * such a 0 is read as X (where the receiver was asked to start): the position shown, the last
     * contact (where local resumes after an involuntary end) and D4's frozen position never take the 0.
     */
    private fun startPositionKept(status: RemoteSnapshot): RemoteSnapshot {
        if (status.state == ReceiverState.PLAYING || status.state == ReceiverState.PAUSED) {
            loadPositioned = true
            return status
        }
        val early = !loadPositioned && loadStartMs > 0 && status.positionMs == 0L &&
            (status.state == ReceiverState.LOADING || status.state == ReceiverState.BUFFERING)
        return if (early) status.copy(positionMs = loadStartMs) else status
    }

    /** §5.5. */
    private fun onTrackFinished() {
        if (!move(CastInput.TrackFinished)) return
        advance(sleepAtEndOfSong = host.sleepAtEndOfSong)
    }

    private fun advance(sleepAtEndOfSong: Boolean) {
        when (val next = afterRemoteTrackEnded(sleepAtEndOfSong, model.repeatMode, model.currentMediaItemIndex, model.nextMediaItemIndex)) {
            Advance.StopHere -> {
                move(CastInput.SleepStop)
                finishedAtEnd = true
                setLogicalPlayWhenReady(false)
                host.endOfSongReached()
                log("sleep timer: stopped at the end of the song")
            }
            Advance.QueueEnded -> {
                move(CastInput.QueueEnded)
                finishedAtEnd = true
                log("queue ended")
            }
            is Advance.LoadIndex -> {
                model.seekTo(next.index, 0)
                startLoad(0)
            }
        }
    }

    // --- Transport (session player and Transport) -------------------------------------------------

    private fun setLogicalPlayWhenReady(playWhenReady: Boolean) {
        if (logicalPlayWhenReady == playWhenReady) return
        logicalPlayWhenReady = playWhenReady
        host.playWhenReadyChanged(playWhenReady)
    }

    private fun sendPlaying(playing: Boolean) {
        val gen = activeGen ?: return
        awaitingPlaying = playing
        send(if (playing) Play(gen, currentSeq) else Pause(gen, currentSeq))
    }

    // --- On-demand recovery of the remote state (2026-12-29, the 2026-12-27 incident) ---------------
    //
    // The Cast connection can drop and come back without the SDK telling Nezh (Google Play services
    // rejoined the receiver application silently), losing the receiver's FINISHED: Nezh then shows a
    // load still playing that the receiver no longer has. Nothing watches for that (no polling, no
    // timer): only a user's command asks, once, for the receiver's status, when its answer failed or
    // is unknown, or when the load had already played past its end by its own last report.

    /** The current load played past its end by its last PLAYING status, with no FINISHED since. */
    private fun remoteLooksStale(): Boolean {
        if (state != CastModeState.REMOTE_PLAYING || finishedAtEnd) return false
        val status = shownStatus ?: return false
        return playedPastItsEnd(status, requireConfig().clock())
    }

    /** The SDK's answer to a command: a failed or unknown answer to the user's command asks for the status. */
    private fun onCommandResult(result: CommandResult) {
        if (result.command == CommandKind.REQUEST_STATUS) return onStatusAnswer(result)
        if (result.outcome != CommandOutcome.FAILED && result.outcome != CommandOutcome.INDETERMINATE) return
        if (result.seq == null || result.seq != currentSeq || state !in PLAYED) {
            return log("${result.command} ${result.outcome} for load seq=${result.seq}: not the current load's; nothing asked")
        }
        requestStatus(result.command, if (result.command == CommandKind.SEEK) lastSeekMs else null, "${result.command} ${result.outcome} (status ${result.statusCode})")
    }

    private fun requestStatus(after: CommandKind, seekTargetMs: Long?, why: String) {
        if (pendingCheck != null || state !in PLAYED) return
        val gen = activeGen ?: return
        val seq = currentSeq ?: return
        pendingCheck = PendingCheck(seq, after, seekTargetMs)
        log("status check: asking the receiver for load seq=$seq after $after: $why")
        send(RequestStatus(gen, seq))
    }

    /**
     * A status of the current load answers a pending check. True when it was handled here: the load
     * had finished and the user had asked to seek in it, so it is loaded again from that target
     * (the user's own choice) instead of moving on. Any other status follows the usual rules.
     */
    private fun answersCheck(status: RemoteSnapshot): Boolean {
        val check = pendingCheck ?: return false
        pendingCheck = null
        log("status check: the receiver reports ${status.state}/${status.idleReason} for load seq=${check.seq}")
        val finished = status.state == ReceiverState.IDLE && idleMeaning(status.idleReason) == IdleMeaning.TRACK_ENDED
        if (!finished || check.after != CommandKind.SEEK || state !in PLAYED) return false
        reestablish(check)
        return true
    }

    /** The status request's own answer, after any status it brought: accepted without one means the receiver has none of the load. */
    private fun onStatusAnswer(result: CommandResult) {
        val check = pendingCheck ?: return
        if (result.seq != check.seq) return
        pendingCheck = null
        if (result.outcome != CommandOutcome.ACCEPTED) {
            return log("status check: no answer (${result.outcome}, status ${result.statusCode}); the state is kept")
        }
        if (state !in PLAYED || check.seq != currentSeq) return
        log("status check: the receiver holds none of load seq=${check.seq}")
        reestablish(check)
        refresh()
        host.remoteStateChanged()
    }

    /**
     * The receiver no longer plays the current load. Nothing is invented: the entry is loaded again
     * from the user's seek target, or from the position Nezh shows, with the user's play intent;
     * when that position is the end (it played to its end by the receiver's own reports), the load is
     * over as if FINISHED had come: playing, the queue moves on by its usual rules; paused, it stays
     * at the end and the next Play moves on.
     */
    private fun reestablish(check: PendingCheck) {
        if (loadEntryId != model.currentMediaItem?.entryId()) return scheduleReconcile()
        val duration = durationMs.takeIf { it != C.TIME_UNSET }
        val target = check.seekTargetMs ?: currentPosition()
        when {
            duration == null || target < duration -> {
                log("status check: loading the current entry again from $target ms")
                startLoad(target)
            }
            state == CastModeState.REMOTE_PLAYING -> {
                log("status check: load seq=${check.seq} played to its end; moving on")
                onTrackFinished()
            }
            else -> {
                log("status check: load seq=${check.seq} played to its end; paused there")
                finishedAtEnd = true
            }
        }
    }

    /** Whether the receiver lacks what should play: another entry, or a load that finished. */
    private fun needsLoad(): Boolean = finishedAtEnd || loadEntryId == null || loadEntryId != model.currentMediaItem?.entryId()

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!acceptsTransport()) return
        if (!playWhenReady) clearStall()
        // Read before the command moves anything: the receiver's last report, as it stood.
        val stale = remoteLooksStale()
        setLogicalPlayWhenReady(playWhenReady)
        when (state) {
            CastModeState.REMOTE_PLAYING, CastModeState.REMOTE_PAUSED -> when {
                playWhenReady && finishedAtEnd -> advance(sleepAtEndOfSong = false)
                playWhenReady && needsLoad() -> startLoad(model.currentPosition)
                move(if (playWhenReady) CastInput.Playing else CastInput.Paused) -> sendPlaying(playWhenReady)
            }
            CastModeState.CONNECTED, CastModeState.REMOTE_IDLE, CastModeState.REMOTE_STOPPED, CastModeState.LOAD_FAILED ->
                if (playWhenReady && model.mediaItemCount > 0) startLoad(model.currentPosition)
            else -> Unit // loading, track ended, queue ended: intent only
        }
        if (stale) requestStatus(if (playWhenReady) CommandKind.PLAY else CommandKind.PAUSE, null, "the load played past its end with no FINISHED")
        refresh()
        host.remoteStateChanged()
    }

    /** Retry after a failure or a stop: loads the current entry again. */
    override fun prepare() {
        if (!acceptsTransport()) return
        if (state in RETRYABLE && model.mediaItemCount > 0) startLoad(currentPosition())
    }

    override fun stopMedia() {
        if (!acceptsTransport()) return
        clearStall()
        val gen = activeGen ?: return
        currentSeq?.let { send(StopMedia(gen, it)) }
        if (move(CastInput.StoppedOutside)) {
            loadEntryId = null
            currentSeq = null
        }
        setLogicalPlayWhenReady(false)
        refresh()
        host.remoteStateChanged()
    }

    override fun seekInCurrent(positionMs: Long) {
        if (!acceptsTransport()) return
        if (!canSeek) {
            // Not loaded yet: the entry is (re)loaded from there (no duration known: only the 0 bound).
            if (state in RELOADABLE && model.mediaItemCount > 0) startLoad(remoteSeekTarget(positionMs, null))
            return
        }
        val stale = remoteLooksStale()
        // Within the receiver's duration (a notification bar once asked for 250 720 ms of a 201 038 ms load).
        val target = remoteSeekTarget(positionMs, shownStatus?.durationMs)
        if (target != positionMs) log("seek to $positionMs ms sent as $target ms (duration ${shownStatus?.durationMs})")
        val before = currentPosition()
        shownStatus = shownStatus?.copy(positionMs = target, atElapsedMs = requireConfig().clock())
        finishedAtEnd = false
        applySeek(seekGate.request(target))
        if (stale) requestStatus(CommandKind.SEEK, target, "the load played past its end with no FINISHED")
        refresh(jumpFromMs = before)
        host.remoteStateChanged()
    }

    private fun applySeek(step: SeekStep) {
        seekGate = step.gate
        val position = step.sendMs ?: return
        val gen = activeGen ?: return
        val seq = currentSeq ?: return
        lastSeekMs = position
        send(Seek(gen, seq, position))
        handler.removeCallbacks(seekSettle)
        handler.postDelayed(seekSettle, requireConfig().seekSettleMs)
    }

    override fun jumpTo(index: Int, positionMs: Long) {
        if (!acceptsTransport() || index !in 0 until model.mediaItemCount) return
        model.seekTo(index, positionMs)
        startLoad(positionMs)
    }

    private fun acceptsTransport(): Boolean =
        isRemote && state != CastModeState.SUSPENDED && state != CastModeState.STOPPING_REMOTE && state != CastModeState.RETURNING_LOCAL

    // --- Queue changes made by Nezh's commands (§5.4) ---------------------------------------------

    /** After the command that changed the model finishes (it may start the load itself). */
    private fun scheduleReconcile() {
        handler.removeCallbacks(reconcile)
        handler.post(reconcile)
    }

    private fun reconcileCurrentEntry() {
        if (!acceptsTransport()) return
        val loading = state == CastModeState.REMOTE_LOADING
        val reaction = reactToCurrentEntry(loading, loadEntryId, model.currentMediaItem?.entryId(), logicalPlayWhenReady)
        val gen = activeGen ?: return
        when (reaction.then) {
            EntryReaction.Then.NOTHING -> return
            EntryReaction.Then.LOAD -> startLoad(model.currentPosition)
            EntryReaction.Then.HOLD -> if (state in WITH_MEDIA) {
                currentSeq?.let { send(StopMedia(gen, it)) }
                move(CastInput.StoppedOutside)
                loadEntryId = null
                currentSeq = null
            }
            EntryReaction.Then.STOP_MEDIA -> {
                // R2 (D1, owner decision 2026-12-19): an emptied queue ends casting by «Dejar de
                // enviar»'s path: the receiver stops, the session ends, local comes back paused.
                // Nothing is kept in the foreground for an empty session.
                log("queue emptied: ending the session")
                stopCasting()
                return
            }
        }
        refresh()
        host.remoteStateChanged()
    }

    /** §3.4, defense: the model must never prepare or play in remote mode. */
    private fun guardModel() {
        if (!isRemote) return
        if (model.playWhenReady || model.playbackState != Player.STATE_IDLE) {
            CastLog.e("The local player started in remote mode; stopped (no path should do this)")
            model.playWhenReady = false
            model.stop()
        }
    }

    // --- Returning to local (§6.3) ----------------------------------------------------------------

    private fun beginStop(afterTransferFailure: Boolean) {
        stoppingAfterTransferFailure = afterTransferFailure
        playWhenReadyBeforeStop = logicalPlayWhenReady
        handler.removeCallbacks(reconnectWindow)
        handler.removeCallbacks(seekSettle)
        clearStall()
        contact = contact.stopRequested()
        val gen = activeGen
        if (gen != null) currentSeq?.let { send(StopMedia(gen, it)) }
        // Only a silent status that arrives after this request confirms the stop; a timeout never does.
        handler.postDelayed(confirmationWindow, requireConfig().stopConfirmationWindowMs)
        log("stopping: waiting for the receiver to confirm")
        refresh()
    }

    private fun onConfirmationWindowElapsed() {
        if (!move(CastInput.ConfirmationWindowElapsed)) return
        log("stop not confirmed within the window")
        finishStop()
    }

    private fun finishStop() {
        activeGen?.let { send(EndSession(it, stopReceiverApp = true)) }
        returnLocal(Departure.VOLUNTARY)
    }

    private fun returnLocal(departure: Departure) {
        val cfg = requireConfig()
        val now = cfg.clock()
        val resume = when {
            stoppingAfterTransferFailure -> transferFailureResume(contact, playWhenReadyBeforeStop, now)
            // «Dejar de enviar»: always paused, at the last known receiver position (D2).
            departure == Departure.VOLUNTARY -> voluntaryStopResume(contact, now)
            else -> localResume(contact, departure, logicalPlayWhenReady, now)
        }
        val loadIndex = loadEntryId?.let { model.indexOfEntry(it) } ?: C.INDEX_UNSET
        val index = recoveredIndex(loadIndex, model.currentMediaItemIndex)
        cancelTasks()
        cfg.delivery.stopAll()
        model.removeListener(modelWatch)
        remotePlayer?.detach()
        remotePlayer = null
        host.useSeams(null, null, null)
        host.clearRemoteFailure()
        activeGen = null
        currentSeq = null
        loadEntryId = null
        shownStatus = null
        remoteError = null
        receiverVolume = null
        pendingCheck = null
        lastSeekMs = null
        config = null
        stoppingAfterTransferFailure = false
        log("back to local: index=$index position=${resume.positionMs} play=${resume.play} ($departure)")
        // Local from here on: the receiver is done with (stopped, or never confirmed and then local stays paused).
        move(CastInput.ReturnedLocal)
        if (model.mediaItemCount > 0) {
            model.seekTo(index, resume.positionMs)
            model.prepare()
            model.playWhenReady = resume.play
        }
        host.saveAll()
    }

    private fun cancelTasks() {
        handler.removeCallbacks(reconnectWindow)
        handler.removeCallbacks(confirmationWindow)
        handler.removeCallbacks(seekSettle)
        handler.removeCallbacks(reconcile)
        clearStall()
    }

    // --- RemotePlayback: what the session player shows ---------------------------------------------

    override val playbackState: Int
        get() = when (state) {
            CastModeState.REMOTE_PLAYING, CastModeState.REMOTE_PAUSED ->
                if (shownStatus?.state == ReceiverState.BUFFERING) Player.STATE_BUFFERING else Player.STATE_READY
            CastModeState.REMOTE_ENDED -> Player.STATE_ENDED
            CastModeState.REMOTE_STOPPED, CastModeState.LOAD_FAILED -> Player.STATE_IDLE
            // Logical idle with an entry: ready to load it when asked.
            CastModeState.REMOTE_IDLE -> if (model.mediaItemCount > 0) Player.STATE_READY else Player.STATE_IDLE
            else -> Player.STATE_BUFFERING
        }
    /**
     * What the session shows. Finding 2B: paused while suspended (nothing is known to play). The
     * logical intent is kept for the resume and the return to local, which read it, not this.
     */
    override val playWhenReady: Boolean get() = logicalPlayWhenReady && state != CastModeState.SUSPENDED
    override val isPlaying: Boolean get() = state == CastModeState.REMOTE_PLAYING && playbackState == Player.STATE_READY
    override val isLoading: Boolean get() = state == CastModeState.REMOTE_LOADING
    override val positionMs: Long get() = currentPosition()
    override val durationMs: Long get() = shownStatus?.durationMs?.takeIf { it > 0 } ?: C.TIME_UNSET
    override val error: PlaybackException? get() = remoteError
    override val canSeek: Boolean get() = (state == CastModeState.REMOTE_PLAYING || state == CastModeState.REMOTE_PAUSED) && shownStatus != null
    override val suspended: Boolean get() = state == CastModeState.SUSPENDED
    override val volume: RemoteVolume? get() = receiverVolume

    /** The receiver's volume; only while a session takes transport, for a receiver that allows it. */
    override fun setVolume(level: Double) {
        if (!acceptsTransport() || receiverVolume?.adjustable != true) return
        val gen = activeGen ?: return
        send(SetVolume(gen, level.coerceIn(0.0, 1.0)))
    }

    override fun setMuted(muted: Boolean) {
        if (!acceptsTransport() || receiverVolume?.adjustable != true) return
        val gen = activeGen ?: return
        send(SetMuted(gen, muted))
    }

    private fun currentPosition(): Long {
        val cfg = config ?: return loadStartMs
        // Finding 2B: no extrapolation from the last PLAYING status while the receiver may be gone.
        if (state == CastModeState.SUSPENDED) return suspendedAtMs
        if (finishedAtEnd && state != CastModeState.REMOTE_ENDED) durationMs.takeIf { it != C.TIME_UNSET }?.let { return it }
        return shownStatus?.let { estimatePositionMs(it, cfg.clock()) } ?: loadStartMs
    }

    private fun refresh(jumpFromMs: Long? = null) {
        remotePlayer?.refresh(jumpFromMs)
    }

    private inner class RemoteTransport : Transport {
        override val playWhenReady: Boolean get() = logicalPlayWhenReady
        override val isEnded: Boolean get() = state == CastModeState.REMOTE_ENDED

        /** The model's current entry (moved by the caller) from the model's position. */
        override fun playCurrent() {
            setLogicalPlayWhenReady(true)
            if (!acceptsTransport() || model.mediaItemCount == 0) return
            if (needsLoad() || state !in PLAYED) startLoad(model.currentPosition) else setPlayWhenReady(true)
        }

        override fun skipToNextAfterFailure() {
            model.seekToNextMediaItem()
            startLoad(0)
        }

        override fun pause() = setPlayWhenReady(false)
    }

    private inner class RemotePositionSource : PositionSource {
        override val currentEntryId: String? get() = model.currentMediaItem?.entryId()
        override val positionMs: Long
            get() = savedPosition(currentPosition(), durationMs, ended = state == CastModeState.REMOTE_ENDED)
        override val playWhenReady: Boolean get() = logicalPlayWhenReady
        override val isPlaying: Boolean get() = this@CastModeController.isPlaying
    }

    // --- Helpers --------------------------------------------------------------------------------

    private fun move(input: CastInput): Boolean {
        val next = state.next(input)
        if (next == null) {
            log("ignored $input in $state")
            return false
        }
        // H1 (2026-12-23): every transition, for diagnostics (inputs carry no personal data).
        log("state $state -> $next ($input)")
        state = next
        // D1: the one place remote mode begins or ends, so the host hears of each change once.
        if (isRemote != remotePublished) {
            remotePublished = isRemote
            host.remoteModeChanged(remotePublished)
        }
        return true
    }

    /** What the host last heard about remote mode ([CastHost.remoteModeChanged]). */
    private var remotePublished = false

    private fun send(command: RemoteCommand) {
        config?.link?.send(command)
    }

    private fun requireConfig(): CastSessionConfig = checkNotNull(config) { "no remote session" }

    private fun drop(event: Any) {
        log("dropped stale $event")
    }

    private fun log(message: String) {
        CastLog.i(message)
    }

    private companion object {
        val PLAYED = setOf(CastModeState.REMOTE_PLAYING, CastModeState.REMOTE_PAUSED)
        val WITH_MEDIA = setOf(CastModeState.REMOTE_LOADING, CastModeState.REMOTE_PLAYING, CastModeState.REMOTE_PAUSED)
        /** Nothing of Nezh's loaded: `prepare` loads the current entry again. */
        val RETRYABLE = setOf(CastModeState.CONNECTED, CastModeState.REMOTE_IDLE, CastModeState.REMOTE_STOPPED, CastModeState.LOAD_FAILED)

        /** A seek before the receiver can seek loads the entry from there instead. */
        val RELOADABLE = RETRYABLE + PLAYED + CastModeState.REMOTE_ENDED
    }
}
