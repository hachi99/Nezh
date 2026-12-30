package com.nezhlabs.nezh.castlab

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.playback.cast.CastMediaServer
import com.nezhlabs.nezh.playback.cast.SafOpenedMedia
import com.nezhlabs.nezh.playback.cast.ServedMedia
import com.nezhlabs.nezh.playback.cast.audioStreams
import com.nezhlabs.nezh.playback.cast.castFormat
import com.nezhlabs.nezh.playback.cast.readHead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors

/** What the lab screen shows. */
internal data class CastLabState(
    val castReady: Boolean = false,
    val routes: List<CastLabRoute> = emptyList(),
    val session: String = "none",
    val receiverModel: String? = null,
    val player: String = "-",
    val serverRunning: Boolean = false,
    val currentTrackId: String? = null,
    val lastError: String? = null,
)

internal data class CastLabRoute(val id: String, val name: String, val selected: Boolean)

/**
 * EXPERIMENTAL (Cast lab, debug builds only). Google Cast sender on its own, beside Nezh's
 * playback, which it never touches (no PlaybackService, MediaSession, queue or saved session).
 *
 * Main thread for everything Cast (the SDK requires it). The HTTP server runs on its own threads,
 * only while a Cast session exists. Discovery runs only while the lab screen is visible
 * ([startDiscovery]/[stopDiscovery]). Nothing polls: the log follows the SDK's own callbacks.
 */
internal class CastLabController(private val context: Context, private val scope: CoroutineScope) {

    private val log = CastLabLog
    private val state = MutableStateFlow(CastLabState())
    val states: StateFlow<CastLabState> = state

    private var castContext: CastContext? = null
    private val router = MediaRouter.getInstance(context)
    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
        .build()
    private var server: CastMediaServer? = null
    private var session: CastSession? = null
    private var loadStartedAt = 0L
    private var waitingFirstPlay = false
    private var lastPlayerState = -1
    /** The anonymous id of the track last sent to the receiver, for receiver errors. */
    private var currentAnon: String? = null
    private var closed = false

    // --- Discovery (only while the screen is visible) ------------------------------------------

    private val routerCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = routesChanged("added")
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = routesChanged("removed")
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = routesChanged(null)
        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
            log.i("route selected reason=$reason")
            routesChanged(null)
        }
        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
            log.i("route unselected reason=$reason")
            routesChanged(null)
        }
    }

    fun startDiscovery() {
        log.i("lab screen visible: discovery on ${log.memory()}")
        router.addCallback(selector, routerCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        routesChanged(null)
    }

    fun stopDiscovery() {
        log.i("lab screen hidden: discovery off (session=${state.value.session})")
        router.removeCallback(routerCallback)
    }

    private fun routesChanged(event: String?) {
        val routes = router.routes.filter { !it.isDefault && it.matchesSelector(selector) && it.isEnabled }
        if (event != null) log.i("receiver $event visible=${routes.size}")
        state.update { s -> s.copy(routes = routes.map { CastLabRoute(it.id, it.name, it.isSelected) }) }
    }

    /** Connects to a receiver: selecting its route makes the Cast framework start a session. */
    fun connect(routeId: String) {
        val route = router.routes.firstOrNull { it.id == routeId } ?: return
        log.i("connect requested")
        route.select()
    }

    fun disconnect() {
        log.i("disconnect requested")
        castContext?.sessionManager?.endCurrentSession(true)
        router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
    }

    // --- Sessions -------------------------------------------------------------------------------

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(s: CastSession) = sessionEvent("starting")
        override fun onSessionStarted(s: CastSession, sessionId: String) = attach(s, "started")
        override fun onSessionStartFailed(s: CastSession, error: Int) = sessionFailed("start failed", error)
        override fun onSessionEnding(s: CastSession) = sessionEvent("ending")
        override fun onSessionEnded(s: CastSession, error: Int) {
            sessionEvent("ended error=$error")
            detach()
        }
        override fun onSessionResuming(s: CastSession, sessionId: String) = sessionEvent("resuming")
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = attach(s, "resumed wasSuspended=$wasSuspended")
        override fun onSessionResumeFailed(s: CastSession, error: Int) = sessionFailed("resume failed", error)
        override fun onSessionSuspended(s: CastSession, reason: Int) = sessionEvent("suspended reason=$reason")
    }

    private fun sessionEvent(event: String) {
        log.i("cast session $event")
        state.update { it.copy(session = event) }
    }

    private fun sessionFailed(event: String, error: Int) {
        log.w("cast session $event error=$error")
        state.update { it.copy(session = event, lastError = "Session $event ($error)") }
        detach()
    }

    private fun attach(s: CastSession, event: String) {
        session = s
        val device = s.castDevice
        // The model and version only: the device's own name is the user's.
        log.i("cast session $event receiver=${device?.modelName} receiverVersion=${device?.deviceVersion} appLooper=${CastLabLog.looperName(Looper.myLooper())}")
        state.update { it.copy(session = event, receiverModel = device?.modelName, lastError = null) }
        s.remoteMediaClient?.registerCallback(mediaCallback)
        startServer()
    }

    private fun detach() {
        session?.remoteMediaClient?.unregisterCallback(mediaCallback)
        session = null
        stopServer()
        state.update { it.copy(player = "-", currentTrackId = null) }
    }

    // --- HTTP server: only during a session ----------------------------------------------------

    private fun startServer() {
        if (server?.isRunning == true) return
        val address = lanAddress()
        if (address == null) {
            log.w("no LAN IPv4 address: cannot serve the receiver")
            state.update { it.copy(lastError = "No Wi-Fi address") }
            return
        }
        try {
            server = CastMediaServer(address) { log.i(it) }.also { it.start() }
            state.update { it.copy(serverRunning = true) }
        } catch (e: Exception) {
            log.w("http server failed to start", e)
            state.update { it.copy(lastError = "Server: ${e.javaClass.simpleName}") }
        }
    }

    private fun stopServer() {
        val s = server ?: return
        server = null
        // Its own short-lived thread: stopping waits for the workers (up to 2 s), never on the main
        // thread, and must finish even when the lab's scope is cancelled right after (close()).
        Thread({ s.stop() }, "NezhCastStop").start()
        state.update { it.copy(serverRunning = false) }
    }

    // --- Playback -------------------------------------------------------------------------------

    /** Plays [track] on the receiver: only this track is reachable through the server (older tokens are revoked). */
    fun play(track: Track) {
        val client = session?.remoteMediaClient
        val http = server
        if (client == null || http == null || !http.isRunning) {
            log.w("play refused: session=${session != null} server=${http?.isRunning}")
            state.update { it.copy(lastError = "Connect to a receiver first") }
            return
        }
        val anon = CastLabLog.anon(track.id)
        scope.launch {
            val provided = withContext(Dispatchers.IO) { SafOpenedMedia.mimeType(context.contentResolver, track.uri, track.relativePath) }
            // A first open here to judge the format from the file itself and log what the provider
            // reports; the receiver's requests open their own.
            val probe = withContext(Dispatchers.IO) {
                val began = SystemClock.elapsedRealtime()
                try {
                    val (opened, head) = SafOpenedMedia.open(context.contentResolver, track.uri).use {
                        "size=${it.length ?: "?"} seekable=${it.canSeek} openMs=${SystemClock.elapsedRealtime() - began}" to readHead(it.input)
                    }
                    val streams = audioStreams(context, track.uri)
                    Triple(opened, castFormat(head, streams.first), streams)
                } catch (e: Exception) {
                    log.w("track=$anon cannot be opened", e)
                    null
                }
            } ?: run {
                state.update { it.copy(lastError = "Track cannot be read (permission or file gone)") }
                return@launch
            }
            val (opened, format, streams) = probe
            // The lab sends every format, documented or not, so a receiver test can show what plays;
            // the policy only decides the declared type (the provider's when the file shows nothing).
            val mime = format.mimeType ?: provided.type
            val mimeSource = if (format.mimeType != null) "policy" else provided.source
            if (closed || server !== http) return@launch
            http.revokeAll()
            val path = http.register(ServedMedia(anon, mime) { SafOpenedMedia.open(context.contentResolver, track.uri) })
            val url = "http://${http.hostAddress}:${http.port}$path"
            val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
                putString(MediaMetadata.KEY_TITLE, track.title)
                track.artist?.let { putString(MediaMetadata.KEY_ARTIST, it) }
                track.album?.let { putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
            }
            val info = MediaInfo.Builder(anon)
                .setContentUrl(url)
                .setContentType(mime)
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setMetadata(metadata)
                .apply { track.durationMs?.let { setStreamDuration(it) } }
                .build()
            currentAnon = anon
            log.i("load track=$anon mime=$mime mimeSource=$mimeSource providerMime=${provided.type} providerSource=${provided.source} ext=${SafOpenedMedia.logExtension(track.relativePath)} durationMs=${track.durationMs ?: "?"} $opened ${format.logText()} extractor[${streams.logText()}] metadataFields=title${if (track.artist != null) ",artist" else ""}${if (track.album != null) ",album" else ""} ${log.memory()}")
            state.update { it.copy(currentTrackId = track.id, lastError = null) }
            loadStartedAt = SystemClock.elapsedRealtime()
            waitingFirstPlay = true
            client.load(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true).setCurrentTime(0).build())
                .setResultCallback { result ->
                    val status = result.status
                    log.i("load result track=$anon success=${status.isSuccess} code=${status.statusCode} ms=${SystemClock.elapsedRealtime() - loadStartedAt} ${CastLabLog.mediaError(result.mediaError)}")
                    if (!status.isSuccess) state.update { it.copy(lastError = "Load failed (${status.statusCode})") }
                }
        }
    }

    fun stopPlayback() {
        log.i("stop requested")
        session?.remoteMediaClient?.stop()
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val status = session?.remoteMediaClient?.mediaStatus ?: return
            val playerState = status.playerState
            if (playerState == lastPlayerState) return
            lastPlayerState = playerState
            val idle = if (playerState == MediaStatus.PLAYER_STATE_IDLE) " idleReason=${idleReasonName(status.idleReason)}" else ""
            log.i("receiver player=${playerStateName(playerState)}$idle")
            if (playerState == MediaStatus.PLAYER_STATE_PLAYING && waitingFirstPlay) {
                waitingFirstPlay = false
                log.i("time to first playback ms=${SystemClock.elapsedRealtime() - loadStartedAt} firstHttpResponseSinceServerStartMs=${server?.firstResponseMs ?: "?"} ${log.memory()}")
            }
            if (playerState == MediaStatus.PLAYER_STATE_IDLE && status.idleReason == MediaStatus.IDLE_REASON_ERROR) {
                state.update { it.copy(lastError = "Receiver error") }
            }
            state.update { it.copy(player = playerStateName(playerState) + idle) }
        }

        override fun onMetadataUpdated() {
            log.i("receiver metadata updated")
        }

        override fun onMediaError(error: MediaError) {
            log.w("receiver media error track=${currentAnon ?: "-"} ${CastLabLog.mediaError(error)}")
        }
    }

    // --- Lifecycle ------------------------------------------------------------------------------

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            log.i("screen ${if (intent.action == Intent.ACTION_SCREEN_OFF) "off" else "on"} session=${state.value.session} server=${server?.isRunning == true} ${log.memory()}")
        }
    }

    // Last: it uses the listeners and receivers declared above.
    init {
        log.newSession()
        log.i("lab opened sdk=play-services-cast-framework:$CAST_SDK_VERSION gms=${gmsVersion()} api=${Build.VERSION.SDK_INT} ${log.memory()}")
        val began = SystemClock.elapsedRealtime()
        // Named, so a test can tell it from the SDK's threads; shut down once Cast is ready or failed.
        val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "NezhCastInit") }
        CastContext.getSharedInstance(context, loader)
            .addOnCompleteListener { loader.shutdown() }
            .addOnSuccessListener { cast ->
                if (closed) return@addOnSuccessListener
                castContext = cast
                cast.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
                state.update { it.copy(castReady = true) }
                log.i("cast context ready ms=${SystemClock.elapsedRealtime() - began} thread=${Thread.currentThread().name} mainLooper=${Looper.myLooper() == Looper.getMainLooper()}")
                cast.sessionManager.currentCastSession?.let { attach(it, "already connected") }
            }
            .addOnFailureListener { e ->
                log.w("cast context failed", e)
                state.update { it.copy(lastError = "Cast unavailable: ${e.javaClass.simpleName}") }
            }
        ContextCompat.registerReceiver(context, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Ends everything: the Cast session (the receiver app stops), the server, discovery and receivers. */
    fun close() {
        if (closed) return
        closed = true
        log.i("lab closing session=${state.value.session} server=${server?.isRunning == true}")
        router.removeCallback(routerCallback)
        castContext?.sessionManager?.let {
            it.removeSessionManagerListener(sessionListener, CastSession::class.java)
            it.endCurrentSession(true)
        }
        detach()
        try { context.unregisterReceiver(screenReceiver) } catch (_: IllegalArgumentException) {}
        log.i("lab closed ${log.memory()}")
    }

    private fun gmsVersion(): String = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo("com.google.android.gms", 0).versionName ?: "?"
    } catch (e: Exception) {
        "absent"
    }

    companion object {
        const val CAST_SDK_VERSION = "22.3.1"

        /** The device's Wi-Fi LAN IPv4 address (wlan first), never logged. */
        fun lanAddress(): InetAddress? = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
        } catch (e: Exception) {
            null
        }

        fun playerStateName(state: Int) = when (state) {
            MediaStatus.PLAYER_STATE_IDLE -> "IDLE"
            MediaStatus.PLAYER_STATE_BUFFERING -> "BUFFERING"
            MediaStatus.PLAYER_STATE_LOADING -> "LOADING"
            MediaStatus.PLAYER_STATE_PAUSED -> "PAUSED"
            MediaStatus.PLAYER_STATE_PLAYING -> "PLAYING"
            else -> "UNKNOWN($state)"
        }

        fun idleReasonName(reason: Int) = when (reason) {
            MediaStatus.IDLE_REASON_NONE -> "NONE"
            MediaStatus.IDLE_REASON_FINISHED -> "FINISHED"
            MediaStatus.IDLE_REASON_CANCELED -> "CANCELED"
            MediaStatus.IDLE_REASON_INTERRUPTED -> "INTERRUPTED"
            MediaStatus.IDLE_REASON_ERROR -> "ERROR"
            else -> "UNKNOWN($reason)"
        }
    }
}
