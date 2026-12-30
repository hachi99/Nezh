package com.nezhlabs.nezh.playback.cast

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * A fake receiver (stage6r-b1-design.md §9, LoopbackCastLink): a second ExoPlayer on its own thread
 * plays the URL the controller loads, over 127.0.0.1 from the real [CastDelivery] server, and pushes
 * statuses as a Default Media Receiver would (no polling): PLAYING, PAUSED, BUFFERING, and IDLE
 * FINISHED / CANCELED. Its sound is muted; [playing] says whether it plays.
 */
@OptIn(UnstableApi::class) // DataSource, DefaultMediaSourceFactory
internal class LoopbackCastLink(context: Context, private val hub: CastModeHub) : CastLink {
    private val thread = HandlerThread("LoopbackReceiver").apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var player: ExoPlayer
    val commands = CopyOnWriteArrayList<RemoteCommand>()
    val playing = AtomicBoolean(false)

    /**
     * D4 end to end (T1): when set, the first URL the receiver loads gives this many bytes per
     * request, then blocks, a stalled transfer, until another load arrives or [release]. Null: no gate.
     */
    @Volatile var stallFirstLoadAfterBytes: Long? = null
    private val gate = CountDownLatch(1)
    private val gatedUri = AtomicReference<String?>()

    /** Every HTTP request the receiver opened: the URL path and the byte it starts at (> 0: a Range). */
    val opened = CopyOnWriteArrayList<Pair<String, Long>>()

    /** Every status the receiver sent. */
    val sent = CopyOnWriteArrayList<RemoteSnapshot>()
    /** Called on the receiver's thread when [playing] changes. */
    @Volatile var onPlayingChanged: (Boolean) -> Unit = {}

    /**
     * The 2026-12-27 incident: while set, the receiver plays on but nothing it sends reaches the
     * phone (the Cast connection dropped silently); cleared, it reaches it again, with nothing resent
     * (Google Play services rejoined without a status). Commands still arrive.
     */
    @Volatile var silent = false

    var gen = 0L
        private set
    private var seq: Long? = null
    private var loadPending = false
    private var stopRequested = false

    init {
        onReceiver {
            player = ExoPlayer.Builder(context)
                .setLooper(thread.looper)
                .setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory { Gated(DefaultHttpDataSource.Factory().createDataSource()) }))
                .build()
            player.volume = 0f
            player.addListener(object : Player.Listener {
                override fun onEvents(p: Player, events: Player.Events) {
                    if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)) {
                        onReceiverChanged()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val s = seq ?: return
                    if (loadPending) {
                        loadPending = false
                        hub.deliver(LoadResult(gen, s, ok = false, statusCode = 2100, error = RemoteError("ERROR", null, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)))
                    } else {
                        hub.deliver(MediaFailed(gen, s, RemoteError("ERROR", null, CastMediaErrors.MEDIA_DECODE)))
                    }
                }
            })
        }
    }

    private fun onReceiver(block: () -> Unit) {
        val done = java.util.concurrent.CountDownLatch(1)
        check(handler.post { block(); done.countDown() })
        check(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
    }

    fun startSession() {
        gen = FakeCastLink.nextGen()
        hub.deliver(SessionStarted(gen))
    }

    override fun send(command: RemoteCommand) {
        commands += command
        handler.post { execute(command) }
    }

    private fun execute(command: RemoteCommand) {
        when (command) {
            is Load -> {
                // Another load: the stalled transfer is let go (its player is replaced just below).
                if (gatedUri.get() != null && gatedUri.get() != command.url) gate.countDown()
                seq = command.seq
                loadPending = true
                stopRequested = false
                player.setMediaItem(MediaItem.Builder().setUri(command.url).setMimeType(command.mime).build(), command.startMs)
                player.playWhenReady = command.autoplay
                player.prepare()
            }
            // Each media command is answered as the gateway reports the SDK's answer: accepted with
            // media in play, refused without (assumed: a Default Media Receiver refuses media commands
            // once its media session ended, as after FINISHED; not verified on hardware).
            is Play -> {
                val accepted = hasMediaInPlay()
                player.playWhenReady = true
                answer(command.seq, CommandKind.PLAY, accepted)
            }
            is Pause -> {
                val accepted = hasMediaInPlay()
                player.playWhenReady = false
                answer(command.seq, CommandKind.PAUSE, accepted)
            }
            is Seek -> {
                val accepted = command.seq == seq && hasMediaInPlay()
                if (accepted) player.seekTo(command.positionMs)
                answer(command.seq, CommandKind.SEEK, accepted)
            }
            // The receiver's status as it stands (if it has Nezh's media), then the answer: the gateway's order.
            is RequestStatus -> {
                reportCurrent()
                answer(command.seq, CommandKind.REQUEST_STATUS, accepted = true)
            }
            is StopMedia -> if (command.seq == seq) {
                stopRequested = true
                val position = player.currentPosition
                player.stop()
                status(ReceiverState.IDLE, IdleReason.CANCELED, position)
            }
            is EndSession -> {
                player.stop()
                player.clearMediaItems()
                seq = null
                hub.deliver(SessionEnded(gen, 0, null))
            }
            // Remote volume: as a receiver does, applied to its player and reported back.
            is SetVolume -> {
                volumeLevel = command.level
                applyVolume()
            }
            is SetMuted -> {
                volumeMuted = command.muted
                applyVolume()
            }
        }
    }

    @Volatile private var volumeLevel = 1.0
    @Volatile private var volumeMuted = false

    private fun applyVolume() {
        player.volume = if (volumeMuted) 0f else volumeLevel.toFloat()
        hub.deliver(VolumeChanged(gen, RemoteVolume(volumeLevel, volumeMuted, steps = 20, fixed = false)))
    }

    /** A media session the receiver would still accept commands for: loaded, not ended, not stopped. */
    private fun hasMediaInPlay(): Boolean =
        seq != null && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE

    private fun answer(seq: Long?, kind: CommandKind, accepted: Boolean) {
        if (silent) return
        hub.deliver(CommandResult(gen, seq, kind, if (accepted) CommandOutcome.ACCEPTED else CommandOutcome.FAILED, if (accepted) 0 else 2100))
    }

    private fun onReceiverChanged() {
        val nowPlaying = player.isPlaying
        if (playing.getAndSet(nowPlaying) != nowPlaying) onPlayingChanged(nowPlaying)
        val s = seq ?: return
        if (loadPending && player.playbackState == Player.STATE_READY) {
            loadPending = false
            if (!silent) hub.deliver(LoadResult(gen, s, ok = true, statusCode = 0, error = null))
        }
        reportCurrent()
    }

    /** The receiver's current status, as a Default Media Receiver reports it (none while idle without media). */
    private fun reportCurrent() {
        if (seq == null) return
        when {
            player.playbackState == Player.STATE_ENDED -> status(ReceiverState.IDLE, IdleReason.FINISHED, player.duration.takeIf { it != C.TIME_UNSET })
            player.playbackState == Player.STATE_IDLE -> Unit
            player.isPlaying -> status(ReceiverState.PLAYING, IdleReason.NONE, player.currentPosition)
            player.playbackState == Player.STATE_BUFFERING -> status(ReceiverState.BUFFERING, IdleReason.NONE, player.currentPosition)
            !player.playWhenReady -> status(ReceiverState.PAUSED, IdleReason.NONE, player.currentPosition)
        }
    }

    private fun status(state: ReceiverState, reason: IdleReason, positionMs: Long?) {
        val s = seq ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val snapshot = RemoteSnapshot(s, state, reason, positionMs, SystemClock.elapsedRealtime(), 1.0, duration)
        sent += snapshot
        if (!silent) hub.deliver(Status(gen, snapshot))
    }

    fun release() {
        gate.countDown()
        onReceiver { player.release() }
        thread.quitSafely()
    }

    /** The receiver's HTTP reads: recorded, and gated for the first URL when [stallFirstLoadAfterBytes] is set. */
    private inner class Gated(private val upstream: DataSource) : DataSource {
        private var limit: Long? = null
        private var read = 0L

        override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            val uri = dataSpec.uri.toString()
            opened += (dataSpec.uri.path.orEmpty() to dataSpec.position)
            val stallAfter = stallFirstLoadAfterBytes
            limit = if (stallAfter != null && (gatedUri.compareAndSet(null, uri) || gatedUri.get() == uri) && gate.count > 0) stallAfter else null
            read = 0
            return upstream.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val cap = limit
            if (cap != null && read >= cap && gate.count > 0) gate.await()
            val allowed = if (cap != null && gate.count > 0) minOf(length.toLong(), cap - read).toInt().coerceAtLeast(1) else length
            val n = upstream.read(buffer, offset, allowed)
            if (n > 0) read += n
            return n
        }

        override fun getUri() = upstream.uri

        override fun close() = upstream.close()
    }
}
