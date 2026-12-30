package com.nezhlabs.nezh.castgateway

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.net.toUri
import com.google.android.gms.common.images.WebImage
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.cast.ApplicationMetadata
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.Cast
import com.nezhlabs.nezh.playback.cast.CastLog
import java.io.File
import androidx.mediarouter.app.MediaRouteChooserDialogFragment
import androidx.mediarouter.app.MediaRouteDialogFactory
import androidx.mediarouter.media.MediaRouteSelector
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.tasks.Task
import com.nezhlabs.nezh.NezhApplication
import com.nezhlabs.nezh.playback.cast.CastDelivery
import com.nezhlabs.nezh.playback.cast.CastLink
import com.nezhlabs.nezh.playback.cast.CastModeHub
import com.nezhlabs.nezh.playback.cast.CastSessionConfig
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteEvent
import com.nezhlabs.nezh.playback.cast.RemoteMeta
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import androidx.mediarouter.media.MediaRouter
import com.nezhlabs.nezh.playback.cast.RemoteVolume

/** What the Debug Cast screen shows; the screen turns these values into localized text. */
internal data class CastGatewayState(
    val availability: Availability = Availability.NOT_REQUESTED,
    val session: SessionView = SessionView(SessionPhase.NONE),
    val receiverModel: String? = null,
    val chooserVisible: Boolean = false,
    val problem: GatewayProblem? = null,
) {
    enum class Availability { NOT_REQUESTED, STARTING, READY, UNAVAILABLE }
}

/** The last session callback, with the SDK's code or reason when it has one. */
internal data class SessionView(val phase: SessionPhase, val code: Int? = null)

internal enum class SessionPhase { NONE, STARTING, STARTED, START_FAILED, ENDING, ENDED, RESUMING, RESUMED, RESUME_FAILED, SUSPENDED }

/**
 * The real Cast gateway (stage6r-b1-design.md §2, S6), Debug builds only: the Google Cast SDK
 * behind [CastLink], reaching the playback service through [CastModeHub]. App-scoped (see [of]).
 *
 * - `CastContext` is created only when the user asks for Cast (opening «Nezh Cast»: [requestCast]),
 *   never by opening Nezh or by the playback service; once created it lives as long as the process
 *   (the SDK keeps it).
 * - The entry point is the native `MediaRouteButton`; its chooser ([VisibleChooser], through
 *   [ChooserFactory]) requests discovery while shown and stops it when dismissed. The button itself
 *   only listens to known routes (no discovery request).
 * - One SDK session listener per process: added once, when `CastContext` is ready.
 * - Every SDK call and callback is on the main thread; [GatewayCore] does the translation.
 */
internal class CastGateway(
    private val context: Context,
    private val hub: CastModeHub,
    private val loadContext: (Context, Executor) -> Task<CastContext> = { c, e -> CastContext.getSharedInstance(c, e) },
) {
    private val main = Handler(Looper.getMainLooper())
    internal val state = MutableStateFlow(CastGatewayState())
    val states: StateFlow<CastGatewayState> = state

    private var castContext: CastContext? = null
    private var session: CastSession? = null
    private val waiting = ArrayList<() -> Unit>()

    val core = GatewayCore(
        hub = object : RemoteHub {
            override fun connect(config: CastSessionConfig) = hub.connect(config)
            override fun deliver(event: RemoteEvent) = hub.deliver(event)
            override fun stopCasting() = hub.stopCasting()
        },
        configFor = ::sessionConfig,
        clock = SystemClock::elapsedRealtime,
        post = { main.post(it) },
    )

    /** Whether `CastContext` was ever asked for in this process (by this gateway). */
    val contextRequested: Boolean get() = state.value.availability != CastGatewayState.Availability.NOT_REQUESTED

    /** The user asked for Cast: the first call creates `CastContext`; later ones do nothing. Main thread. */
    fun requestCast() {
        if (state.value.availability == CastGatewayState.Availability.NOT_REQUESTED) start()
    }

    /** Runs [action] once Cast is ready; the first call creates `CastContext`. Main thread. */
    fun whenReady(action: () -> Unit) {
        when (state.value.availability) {
            CastGatewayState.Availability.READY -> action()
            CastGatewayState.Availability.STARTING -> waiting += action
            CastGatewayState.Availability.UNAVAILABLE -> Unit
            CastGatewayState.Availability.NOT_REQUESTED -> {
                waiting += action
                start()
            }
        }
    }

    private fun start() {
        state.update { it.copy(availability = CastGatewayState.Availability.STARTING, problem = null) }
        // Named, so a test can tell it from the SDK's threads; shut down once Cast is ready or failed.
        val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "NezhCastInit") }
        val task = try {
            loadContext(context, loader)
        } catch (e: Exception) {
            loader.shutdown()
            unavailable(e)
            return
        }
        task.addOnCompleteListener { loader.shutdown() }
            .addOnSuccessListener { cast ->
                val broken = NezhCastRequirements.violations(cast.castOptions)
                if (broken.isNotEmpty()) {
                    incompatible(broken)
                    return@addOnSuccessListener
                }
                castContext = cast
                cast.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
                state.update { it.copy(availability = CastGatewayState.Availability.READY) }
                log("cast context ready")
                val ready = waiting.toList()
                waiting.clear()
                ready.forEach { it() }
            }
            .addOnFailureListener(::unavailable)
    }

    /** No Google Play services, or an incompatible one: Cast stays off; local playback is untouched. */
    private fun unavailable(e: Exception) {
        log("cast unavailable: ${e.javaClass.simpleName}")
        off(GatewayProblem.Unavailable(e.javaClass.simpleName))
    }

    /** The app's Cast options (one provider per app, shared with the lab) break Nezh Cast's needs. */
    private fun incompatible(options: List<String>) {
        log("cast options incompatible with Nezh Cast: $options")
        off(GatewayProblem.IncompatibleOptions(options))
    }

    private fun off(problem: GatewayProblem) {
        waiting.clear()
        state.update { it.copy(availability = CastGatewayState.Availability.UNAVAILABLE, problem = problem) }
    }

    /** What the `MediaRouteButton` offers: Cast's routes; null until Cast is ready. */
    val routeSelector: MediaRouteSelector? get() = castContext?.mergedSelector

    /** The button's dialogs: the native chooser, observed ([VisibleChooser]); the rest as the library makes them. */
    class ChooserFactory : MediaRouteDialogFactory() {
        override fun onCreateChooserDialogFragment(): MediaRouteChooserDialogFragment = VisibleChooser()
    }

    /** The native chooser, telling the screen (and tests) while it is visible. */
    class VisibleChooser : MediaRouteChooserDialogFragment() {
        override fun onStart() {
            super.onStart()
            existing()?.state?.update { it.copy(chooserVisible = true) }
        }

        override fun onStop() {
            existing()?.state?.update { it.copy(chooserVisible = false) }
            super.onStop()
        }
    }

    /**
     * The user stops casting: the controller decides how (§6.3); without one, or while the session is
     * still starting (D7: [GatewayCore.stopCasting]), the session just ends.
     */
    fun stopCasting() {
        if (core.stopCasting()) castContext?.sessionManager?.endCurrentSession(true)
    }

    private fun sessionConfig(link: CastLink) = CastSessionConfig(
        link = link,
        delivery = CastDelivery(context, ::lanIpv4Address),
        reconnectWindowMs = DebugCastTimings.RECONNECT_WINDOW_MS,
        stopConfirmationWindowMs = DebugCastTimings.STOP_CONFIRMATION_WINDOW_MS,
        seekSettleMs = DebugCastTimings.SEEK_SETTLE_MS,
        clock = SystemClock::elapsedRealtime,
        stallWindowMs = DebugCastTimings.STALL_WINDOW_MS,
    )

    // --- Session callbacks -------------------------------------------------------------------------

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(s: CastSession) {
            show(SessionView(SessionPhase.STARTING))
            core.onSessionStarting(s)
        }
        override fun onSessionStarted(s: CastSession, sessionId: String) {
            // D7: a session stopped while starting is ended by the core, never attached.
            if (!core.isCancelled(s)) attach(s, SessionView(SessionPhase.STARTED))
            core.onSessionStarted(SdkSession(s), s)
            if (!core.isCancelled(s)) {
                logContext(s, "started")
                reportVolume(s)
            }
        }
        override fun onSessionStartFailed(s: CastSession, error: Int) {
            // Defect C: the live session counts as usable only if the SDK still holds it, connected.
            val live = session
            val liveStillUsable = live != null && live !== s && castContext?.sessionManager?.currentCastSession === live && live.isConnected
            when (core.onSessionStartFailed(error, s, liveStillUsable)) {
                StartFailure.IGNORED -> Unit
                StartFailure.LIVE_SESSION_ENDED -> {
                    show(SessionView(SessionPhase.ENDED, error))
                    detach()
                }
                StartFailure.CANCELLED -> show(SessionView(SessionPhase.START_FAILED, error))
                StartFailure.START_FAILED -> {
                    show(SessionView(SessionPhase.START_FAILED, error))
                    detach()
                }
            }
        }
        // 2A: callbacks of a session Nezh abandoned (core.isStale) change neither the screen state
        // nor the attached session; the core ignores them too.
        override fun onSessionEnding(s: CastSession) {
            if (!core.isStale(s)) show(SessionView(SessionPhase.ENDING))
        }
        override fun onSessionEnded(s: CastSession, error: Int) {
            if (!core.isStale(s)) {
                show(SessionView(SessionPhase.ENDED, error))
                if (!core.isCancelled(s)) detach()
            }
            core.onSessionEnded(error, s, sdkReason(error))
        }
        override fun onSessionResuming(s: CastSession, sessionId: String) {
            if (!core.isStale(s)) show(SessionView(SessionPhase.RESUMING))
        }
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) {
            // 2A: a session Nezh abandoned is not adopted (the core ends it if it is still current).
            if (!core.onSessionResumed(SdkSession(s), s)) return
            attach(s, SessionView(SessionPhase.RESUMED))
            logContext(s, "resumed")
            // The SDK's stored status, read again: not a new message from the receiver.
            s.remoteMediaClient?.let { reportStatus(it, StatusSource.CACHED_ON_RESUME) }
            reportVolume(s)
        }
        override fun onSessionResumeFailed(s: CastSession, error: Int) {
            if (!core.isStale(s)) {
                show(SessionView(SessionPhase.RESUME_FAILED, error))
                detach()
            }
            core.onSessionEnded(error, s, sdkReason(error))
        }
        override fun onSessionSuspended(s: CastSession, reason: Int) {
            if (!core.isStale(s)) show(SessionView(SessionPhase.SUSPENDED, reason))
            core.onSessionSuspended(reason, s)
        }
    }

    /** H1: the SDK's own reading of a status code (`CastReasonCodes`); null when it cannot say. */
    private fun sdkReason(code: Int): Int? = runCatching { castContext?.getCastReasonCodeForCastStatusCode(code) }.getOrNull()

    private fun show(event: SessionView) {
        // H1: the SDK's own reading of a code, next to the code.
        val reason = event.code?.let(::sdkReason)
        log("session $event gen=${core.liveGen ?: "none"}" + if (event.code != null) " sdkReason=${GatewayLog.reasonName(reason)}" else "")
        state.update { it.copy(session = event, problem = core.problem) }
    }

    /** H4: the phone's context, observed only while a session is attached. */
    private val deviceObserver by lazy { CastDeviceObserver(context) { log(it) } }

    private fun attach(s: CastSession, event: SessionView) {
        deviceObserver.start()
        session?.remoteMediaClient?.unregisterCallback(mediaCallback)
        session?.removeCastListener(appListener)
        session = s
        s.remoteMediaClient?.registerCallback(mediaCallback)
        s.addCastListener(appListener)
        // The model only: the device's own name is the user's.
        state.update { it.copy(session = event, receiverModel = s.castDevice?.modelName, problem = null) }
        log("session $event receiver=${s.castDevice?.modelName}")
    }

    private fun detach() {
        deviceObserver.stop()
        session?.remoteMediaClient?.unregisterCallback(mediaCallback)
        session?.removeCastListener(appListener)
        session = null
        state.update { it.copy(receiverModel = null, problem = core.problem) }
    }

    /** Point 8 (diagnostics only): the receiver application's own end, told apart from the session's. */
    private val appListener = object : Cast.Listener() {
        override fun onApplicationDisconnected(statusCode: Int) {
            log(GatewayLog.receiverAppDisconnected(SystemClock.elapsedRealtime(), core.liveGen, statusCode, state.value.session.phase))
        }

        // H1: the receiver application's and device's other callbacks, as facts (no status text: it may carry a title).
        override fun onApplicationMetadataChanged(metadata: ApplicationMetadata?) {
            log("receiver-app-metadata t=${SystemClock.elapsedRealtime()} gen=${core.liveGen ?: "none"} name=${metadata?.name ?: "n/a"} id=${metadata?.applicationId ?: "n/a"}")
        }

        override fun onApplicationStatusChanged() {
            log("receiver-app-status-changed t=${SystemClock.elapsedRealtime()} gen=${core.liveGen ?: "none"}")
        }

        override fun onActiveInputStateChanged(activeInputState: Int) {
            log("receiver-active-input t=${SystemClock.elapsedRealtime()} gen=${core.liveGen ?: "none"} state=$activeInputState")
        }

        override fun onStandbyStateChanged(standbyState: Int) {
            log("receiver-standby t=${SystemClock.elapsedRealtime()} gen=${core.liveGen ?: "none"} state=$standbyState")
        }

        override fun onDeviceNameChanged() {
            log("receiver-name-changed t=${SystemClock.elapsedRealtime()} gen=${core.liveGen ?: "none"}")
        }

        /** Remote volume: any controller changed the receiver's volume or mute. */
        override fun onVolumeChanged() {
            session?.let(::reportVolume)
        }
    }

    /** H1: the session's context, once per adopted session. */
    private fun logContext(s: CastSession, how: String) {
        val device = s.castDevice
        val app = runCatching { s.applicationMetadata }.getOrNull()
        log(
            GatewayLog.sessionContext(
                gen = core.liveGen,
                how = how,
                model = device?.modelName,
                firmware = device?.deviceVersion,
                audioOut = device?.hasCapability(CastDevice.CAPABILITY_AUDIO_OUT),
                videoOut = device?.hasCapability(CastDevice.CAPABILITY_VIDEO_OUT),
                appName = app?.name,
                appId = app?.applicationId,
                network = networkKind(context),
            ),
        )
    }

    /**
     * Remote volume: the receiver's volume as the SDK has it, with its route's steps and whether the
     * receiver lets senders change it (Cast routes report 20 steps; fixed-volume outputs report fixed).
     */
    private fun reportVolume(s: CastSession) {
        val volume = try {
            // The selected route only when it is a Cast receiver's (Cast's own route selector).
            val selector = castContext?.mergedSelector
            val route = MediaRouter.getInstance(context).selectedRoute.takeIf { selector != null && it.matchesSelector(selector) }
            RemoteVolume(
                level = s.volume.coerceIn(0.0, 1.0),
                muted = s.isMute,
                steps = route?.volumeMax?.takeIf { it > 0 } ?: DEFAULT_VOLUME_STEPS,
                fixed = route?.volumeHandling == MediaRouter.RouteInfo.PLAYBACK_VOLUME_FIXED,
            )
        } catch (e: IllegalStateException) {
            return log("volume not read: ${e.javaClass.simpleName}")
        }
        core.onVolume(volume, s)
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            session?.remoteMediaClient?.let { reportStatus(it, StatusSource.UPDATE) }
        }

        override fun onMediaError(error: MediaError) {
            val contentId = session?.remoteMediaClient?.mediaInfo?.contentId
            core.onMediaError(contentId, CastTranslation.error(error.type, error.reason, error.detailedErrorCode))
        }
    }

    private fun reportStatus(client: RemoteMediaClient, source: StatusSource) {
        val status = client.mediaStatus ?: return
        core.onStatus(
            contentId = status.mediaInfo?.contentId,
            playerState = status.playerState,
            idleReason = status.idleReason,
            positionMs = status.streamPosition,
            durationMs = status.mediaInfo?.streamDuration ?: -1,
            rate = status.playbackRate,
            source = source,
        )
    }

    /** The SDK calls for one session. */
    private inner class SdkSession(private val s: CastSession) : CastSdk {
        override fun load(contentId: String, url: String, mime: String, meta: RemoteMeta, startMs: Long, autoplay: Boolean, onResult: (Boolean, Int, RemoteError?) -> Unit) {
            val client = s.remoteMediaClient ?: return onResult(false, -1, null)
            val metadata = musicTrackMetadata(meta)
            val info = MediaInfo.Builder(contentId)
                .setContentUrl(url)
                .setContentType(mime)
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setMetadata(metadata)
                .build()
            val request = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(autoplay).setCurrentTime(startMs).build()
            client.load(request).setResultCallback { result ->
                val error = result.mediaError?.let { CastTranslation.error(it.type, it.reason, it.detailedErrorCode) }
                onResult(result.status.isSuccess, result.status.statusCode, error)
            }
        }

        override fun play(onResult: (Boolean, Int) -> Unit) = answer(s.remoteMediaClient?.play(), onResult)

        override fun pause(onResult: (Boolean, Int) -> Unit) = answer(s.remoteMediaClient?.pause(), onResult)

        override fun seek(positionMs: Long, onResult: (Boolean, Int) -> Unit) =
            answer(s.remoteMediaClient?.seek(MediaSeekOptions.Builder().setPosition(positionMs).build()), onResult)

        override fun requestStatus(onResult: (Boolean, Int) -> Unit) {
            val client = s.remoteMediaClient ?: return onResult(false, NOT_SENT)
            client.requestStatus().setResultCallback { result ->
                // What the SDK holds now that the receiver answered, before the answer itself: the
                // controller reads "accepted, with no status of the load" as "the receiver has none".
                if (result.status.isSuccess) reportStatus(client, StatusSource.REQUESTED)
                onResult(result.status.isSuccess, result.status.statusCode)
            }
        }

        /** 2026-12-29: a media command's answer, no longer dropped; [NOT_SENT] without a media client. */
        private fun answer(pending: PendingResult<RemoteMediaClient.MediaChannelResult>?, onResult: (Boolean, Int) -> Unit) {
            if (pending == null) return onResult(false, NOT_SENT)
            pending.setResultCallback { result -> onResult(result.status.isSuccess, result.status.statusCode) }
        }

        override fun stop() {
            s.remoteMediaClient?.stop()
        }

        override fun endSession(stopReceiverApp: Boolean) {
            castContext?.sessionManager?.endCurrentSession(stopReceiverApp)
        }

        override fun setVolume(level: Double) {
            try {
                s.setVolume(level)
            } catch (e: Exception) {
                log("volume not set: ${e.javaClass.simpleName}")
            }
        }

        override fun setMuted(muted: Boolean) {
            try {
                s.setMute(muted)
            } catch (e: Exception) {
                log("mute not set: ${e.javaClass.simpleName}")
            }
        }

        override fun endIfCurrent(): Boolean {
            val manager = castContext?.sessionManager ?: return false
            if (manager.currentCastSession !== s) return false
            manager.endCurrentSession(true)
            return true
        }
    }

    private fun log(message: String) {
        CastLog.i(message)
    }

    companion object {

        /** Volume steps when the route does not say (Cast routes report 20). */
        private const val DEFAULT_VOLUME_STEPS = 20

        // Holds only the application context (see of()): nothing with a shorter life leaks.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: CastGateway? = null

        /** The process's gateway; creating it creates nothing of Cast (see [whenReady]). */
        fun of(context: Context): CastGateway = instance ?: synchronized(this) {
            instance ?: CastGateway(context.applicationContext, (context.applicationContext as NezhApplication).castMode).also {
                keepDiagnostics(context.applicationContext)
                instance = it
            }
        }

        /**
         * Point 8: from the gateway's creation (the user's first request for Cast) on, every `NezhCast`
         * line is also kept in the app's private files ([CastDiagnosticsLog]). Debug builds only.
         */
        /** The persistent copy of this process, once started (H3 exports through it to keep the order). */
        @Volatile
        internal var diagnostics: CastDiagnosticsLog? = null
            private set

        /** H3: starts the persistent copy without creating the gateway (nothing of Cast is created). */
        internal fun ensureDiagnostics(context: Context) = synchronized(this) { keepDiagnostics(context.applicationContext) }

        private fun keepDiagnostics(context: Context) {
            if (CastLog.copy != null) return
            val log = CastDiagnosticsLog(File(context.filesDir, CastDiagnosticsLog.DIRECTORY), elapsed = SystemClock::elapsedRealtime)
            diagnostics = log
            CastLog.copy = log::append
            // Numbers (#n) restart with each process; this line marks where a new one begins.
            CastLog.i("diagnostics: persistent copy started pid=${android.os.Process.myPid()}")
        }

        /** The gateway if one was made in this process; for checks. */
        fun existing(): CastGateway? = instance
    }
}

/**
 * Point 4: the receiver's music-track metadata for [meta]: title, artist, album, album artist and the
 * cover as a web image, each only when present (missing ones are omitted, never invented).
 */
internal fun musicTrackMetadata(meta: RemoteMeta): MediaMetadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
    meta.title?.let { putString(MediaMetadata.KEY_TITLE, it) }
    meta.artist?.let { putString(MediaMetadata.KEY_ARTIST, it) }
    meta.album?.let { putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
    meta.albumArtist?.let { putString(MediaMetadata.KEY_ALBUM_ARTIST, it) }
    meta.imageUrl?.let { addImage(WebImage(it.toUri())) }
}

/**
 * The waits of a real session, Debug only (stage6r-b1-design.md §12 P1, P2, P11 and §3.5).
 * - P2 and P11: decided by the owner on 2026-12-20 from S7's measurements.
 * - P1: postponed. With the SDK's reconnection off, a resume never happens (S7.3), so this value
 *   only bounds the suspended state; it is not a validated reconnection window.
 */
internal object DebugCastTimings {
    const val RECONNECT_WINDOW_MS = 20_000L
    /** P2: 2 s (confirmations measured at 62–88 ms on `cine`). */
    const val STOP_CONFIRMATION_WINDOW_MS = 2_000L
    /** P11: 300 ms (a human seek burst is 0.6–0.8 s apart; the bar seeks on release). */
    const val SEEK_SETTLE_MS = 300L
    /** D4: 30 s (owner decision 2026-12-21; S7.1 stalls lasted 39 s and 4.7 min, normal BUFFERING under 0.2 s). */
    const val STALL_WINDOW_MS = 30_000L
}
