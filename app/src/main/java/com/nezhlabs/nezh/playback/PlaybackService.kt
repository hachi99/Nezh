package com.nezhlabs.nezh.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import androidx.media3.datasource.DataSourceBitmapLoader
import com.nezhlabs.nezh.MainActivity
import com.nezhlabs.nezh.NezhApplication
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.playback.cast.CastHost
import com.nezhlabs.nezh.playback.cast.CastModeController
import com.nezhlabs.nezh.playback.cast.RemoteSessionPlayer
import com.nezhlabs.nezh.playback.cast.RemoteTags
import com.nezhlabs.nezh.playback.cast.remoteTagsFor
import com.nezhlabs.nezh.playback.cast.canSkipAfterFailure
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns the [ExoPlayer] and its [MediaSession]. Playback lives here so it is independent from the
 * UI lifecycle; the in-memory queue is the player's playlist.
 *
 * The service is exported so the system UI, Bluetooth and other controllers can bind to it.
 * Controllers from other apps (identified by UID, which Binder provides and cannot be spoofed) only
 * get transport controls and read-only state; only Nezh itself can change the queue or settings.
 *
 * Threading: the player and the session live on a dedicated thread ([playbackThread]), not on the
 * main thread. Loading a queue of thousands of tracks (creating one media source per track and
 * publishing the queue to the platform session) took ~0.6 s of main-thread time on a Moto G7 Plus
 * in release, freezing the UI; on this thread it does not block the UI. Every access to the player
 * or the session, and every player and session callback, happens on that thread. The UI talks to
 * the session through a MediaController on the main thread, as before.
 */
class PlaybackService : MediaSessionService() {

    private val playbackThread = HandlerThread("NezhPlayback", Process.THREAD_PRIORITY_DEFAULT)
    private lateinit var playerHandler: Handler
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * D1 (stage7-d1-d2-fix-design.md): remote mode is active. Written only through the cast
     * controller ([CastSeams.remoteModeChanged], player thread); read by Media3 on the main thread.
     */
    @Volatile private var remoteModeActive = false

    /** Set once in [onCreate] (main thread), read by [onGetSession] on the main thread. */
    @Volatile
    private var mediaSession: MediaSession? = null

    /** Owns the "playback stopped by an error" state; the session only reads it. Player thread only. */
    private var errorRecovery: ErrorRecovery? = null

    /** The player itself, for Nezh's own queue changes (the session sees it through [SessionPlayer]). Player thread only. */
    private var player: ExoPlayer? = null

    /** Where "play next" inserts. Player thread only. */
    private val anchor = PlayNextAnchor()

    /** Saves the session and restores the saved one when the service starts. Player thread only. */
    private var sessionKeeper: SessionKeeper? = null

    /** The sleep timer. Player thread only. */
    private var sleepTimer: SleepTimerKeeper? = null

    /** Starts, pauses and skips playback for Nezh's own code; the local player's. Set in [onCreate], player thread only. */
    private lateinit var transport: Transport

    /** What the saved session reads as current entry, position and play intent; the local player's. Set in [onCreate], player thread only. */
    private lateinit var positionSource: PositionSource

    /** Keeps the "play next" block; [PlayNextBlockKeeper.currentEntryChanged] is its explicit trigger. Player thread only. */
    private var playNextBlock: PlayNextBlockKeeper? = null

    /** The local seams, put back when remote mode ends. Set in [onCreate], player thread only. */
    private lateinit var localTransport: Transport
    private lateinit var localPositionSource: PositionSource

    /** The session's player outside remote mode. Set in [onCreate], player thread only. */
    private lateinit var localSessionPlayer: Player

    /** Remote (Cast) mode; idle unless a session connects through [NezhApplication.castMode]. Player thread only. */
    private var castMode: CastModeController? = null

    private val sessionStore: PlaybackSessionStore get() = (application as NezhApplication).playbackSession

    /** The queue in the order that plays: queue indices in that order and the current entry's place in it. */
    private class PlayOrder(val shuffle: NezhShuffleOrder?, val order: IntArray, val current: Int, private val timeline: Timeline) {
        private val window = Timeline.Window()
        fun entryIdAt(index: Int): String? = timeline.getWindow(index, window).mediaItem.entryId()
    }

    /** [player]'s [PlayOrder]; null if shuffle is on with an order that is not Nezh's. Player thread. */
    private fun playOrderOf(player: ExoPlayer): PlayOrder? {
        val shuffle = if (player.shuffleModeEnabled) shuffleOrderOf(player) ?: return null else null
        val order = shuffle?.playOrderArray() ?: IntArray(player.mediaItemCount) { it }
        val current = shuffle?.positionOf(player.currentMediaItemIndex) ?: player.currentMediaItemIndex
        return PlayOrder(shuffle, order, current, player.currentTimeline)
    }

    @OptIn(UnstableApi::class) // shuffleOrder
    private fun shuffleOrderOf(player: ExoPlayer): NezhShuffleOrder? =
        player.shuffleOrder as? NezhShuffleOrder ?: run {
            Log.e(TAG, "The shuffle order is not Nezh's")
            null
        }

    /**
     * Keeps the "play next" block to entries still to come: when another entry becomes current, the
     * members it reached or jumped past leave it, so going back later does not make them "next" again.
     * Player thread, like the queue commands, so a later "play next" sees the block already updated.
     */
    private inner class PlayNextBlockKeeper(private val player: ExoPlayer) : Player.Listener {
        /** In remote mode the cast controller triggers [currentEntryChanged] itself, once per move (§5.3). */
        var explicitOnly = false

        /** Locally, the player's own transitions trigger the update. */
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!explicitOnly) currentEntryChanged()
        }

        /**
         * Updates the block to the player's current entry. Called by [onMediaItemTransition]; it is
         * also the explicit trigger for a caller that moves the current entry itself (remote mode,
         * stage6r-b1-design.md §5.3), which must then keep the transition from triggering it again.
         */
        fun currentEntryChanged() {
            if (anchor.members.isEmpty()) return
            // The queue was emptied (removed or cleared): nothing is left to come, and there is no
            // order to look the current entry up in.
            if (player.currentTimeline.isEmpty) {
                anchor.clear()
                return
            }
            val playing = playOrderOf(player) ?: return
            anchor.currentChanged(playing.order, playing.current, playing::entryIdAt)
        }
    }

    /**
     * The playback session across process deaths and restarts (PlaybackSessionStore): restores the
     * saved one once, when the service starts, and from then on saves every change. Player thread.
     *
     * Restoring and the user's own actions are ordered on this thread: anything that sets or changes
     * the queue before the saved session is applied ([userChangedQueue], or a change seen in
     * [onEvents]) wins, and the saved session is not applied. An empty player is not enough to tell:
     * the user may have emptied it. Nothing is saved until the restore is applied or given up, so
     * the service starting empty can never overwrite the saved session.
     *
     * Saving: a change to the queue, the current entry, shuffle or repeat saves the whole session;
     * play/pause, a seek or the end of playback saves the position, and so does a timer while it
     * plays. The store merges and writes them in the background: this thread never waits.
     */
    private inner class SessionKeeper(private val player: ExoPlayer) : Player.Listener {
        private var restoring = true
        private var changedMeanwhile = false
        private var applying = false
        private var stopped = false

        private val positionTimer = object : Runnable {
            override fun run() {
                savePosition()
                playerHandler.postDelayed(this, POSITION_SAVE_INTERVAL_MS)
            }
        }

        /** A queue command or new items arrived: if the saved session is not applied yet, it will not be. */
        fun userChangedQueue() {
            if (restoring) changedMeanwhile = true
        }

        /** The saved session was read ([restored] null: none was ever saved). */
        fun restore(restored: PlaybackSessionStore.Restored?) {
            if (stopped || !restoring) return
            when {
                restored == null -> Unit
                castMode?.isRemote == true -> Log.i(TAG, "Saved session not restored: remote mode is active")
                changedMeanwhile || player.mediaItemCount > 0 -> Log.i(TAG, "Saved session not restored: the queue was set first")
                else -> apply(restored)
            }
            restoring = false
            // What the player has now is the session from here on: the restored one, or the user's.
            if (restored != null || changedMeanwhile) saveAll()
        }

        /**
         * Puts [restored] in the player, paused. Shuffle and repeat go first, on the empty queue, so
         * turning shuffle on makes no order of its own (ShuffleFromCurrentTrack); setting the items
         * makes a new order, which the saved one then replaces; the "play next" block comes last.
         */
        @OptIn(UnstableApi::class) // setShuffleOrder
        private fun apply(restored: PlaybackSessionStore.Restored) {
            val plan = restored.plan
            applying = true
            try {
                player.shuffleModeEnabled = plan.shuffleEnabled
                player.repeatMode = plan.repeatMode
                if (plan.entries.isEmpty()) return
                player.playWhenReady = false
                player.setMediaItems(restored.items, plan.currentIndex, plan.positionMs)
                plan.shuffleOrder?.let { order ->
                    player.setShuffleOrder(NezhShuffleOrder.ofPlayOrder(order.toIntArray(), { player.currentMediaItemIndex }))
                }
                anchor.restore(plan.playNextBlock)
                player.prepare()
                Log.i(TAG, "Session restored: ${plan.entries.size} entries, shuffle=${plan.shuffleEnabled}, paused")
            } finally {
                applying = false
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) updateTimer()
            if (applying) return
            val structural = events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
            )
            if (restoring) {
                if (structural) changedMeanwhile = true
                return
            }
            when {
                structural -> saveAll()
                events.containsAny(
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                ) -> savePosition()
            }
        }

        /**
         * A folder is being removed: the entries of [folder] whose track is in [locations] move to
         * those files (PlaybackSessionStore.relocate), and the session is saved. Not a user action:
         * a restore still to come is not given up for it (the saved session it reads is moved too).
         */
        fun relocate(folder: FolderKey, locations: Map<String, String>) {
            if (stopped) return
            for (index in 0 until player.mediaItemCount) {
                val item = player.getMediaItemAt(index)
                val target = locations[item.mediaId] ?: continue
                val uri = item.requestMetadata.mediaUri ?: continue
                if (FolderKey.of(uri) != folder || uri.toString() == target) continue
                relocate(player, index, item.relocatedTo(target.toUri()))
            }
            saveAll()
        }

        /** Saves the whole session as it is now. */
        fun saveAll() {
            if (restoring || stopped) return
            capture()?.let { sessionStore.save(SessionWrite.Full(it)) }
        }

        private fun savePosition() {
            if (restoring || stopped) return
            sessionStore.save(SessionWrite.Position(positionSource.currentEntryId, positionSource.positionMs, positionSource.playWhenReady))
        }

        private fun updateTimer() {
            playerHandler.removeCallbacks(positionTimer)
            if (positionSource.isPlaying && !stopped) playerHandler.postDelayed(positionTimer, POSITION_SAVE_INTERVAL_MS)
        }

        /** Remote mode: the receiver's playing state or position changed (the model tells nothing). */
        fun remoteStateChanged() {
            updateTimer()
            savePosition()
        }

        /** The session as the player has it; null if an entry has no id or no file (never expected). */
        @OptIn(UnstableApi::class) // shuffleOrder
        private fun capture(): SavedSession? {
            val timeline = player.currentTimeline
            val window = Timeline.Window()
            val entries = ArrayList<SavedEntry>(timeline.windowCount)
            for (i in 0 until timeline.windowCount) {
                val item = timeline.getWindow(i, window).mediaItem
                val entryId = item.entryId()
                val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                if (entryId == null || uri == null) {
                    Log.e(TAG, "Queue entry $i has no entry id or no file; session not saved")
                    return null
                }
                entries += SavedEntry(entryId, item.mediaId, uri.toString())
            }
            val shuffle = player.shuffleModeEnabled
            return SavedSession(
                entries = entries,
                currentEntryId = positionSource.currentEntryId,
                positionMs = positionSource.positionMs,
                wasPlaying = positionSource.playWhenReady,
                shuffleEnabled = shuffle,
                shuffleOrder = if (shuffle && entries.isNotEmpty()) shuffleOrderOf(player)?.playOrderArray()?.toList() else null,
                repeatMode = player.repeatMode,
                playNextBlock = if (entries.isEmpty()) emptyList() else anchor.members,
            )
        }

        /** The service is going away: nothing more is saved or restored. */
        fun stop() {
            stopped = true
            playerHandler.removeCallbacks(positionTimer)
        }
    }

    /**
     * The sleep timer ([SleepTimer]): at most one, set by Nezh's UI, told to every Nezh screen when
     * it changes. Player thread.
     *
     * A timed one is a single delayed task, no polling. The Handler counts uptime, which stops
     * while the device sleeps; while playing that does not happen (the player holds its wake lock),
     * and while paused a late task does no harm: the deadline is real time, so whatever runs first
     * (the task, or playback starting again) finds it due. Due while playing: playback pauses (the
     * queue, the song and its position stay, and are saved as on any pause). Due while paused: the
     * timer only goes away, so playing later is not affected.
     *
     * End of song: ExoPlayer pauses by itself at the end of the song (pauseAtEndOfMediaItems), so
     * the next one never starts; the timer goes away then, or when the queue ends.
     */
    private inner class SleepTimerKeeper(private val player: ExoPlayer) : Player.Listener {
        var timer: SleepTimer? = null
            private set

        private val expire = Runnable { expireIfDue() }

        fun set(choice: SleepTimerChoice?) {
            replace(choice?.startAt(SystemClock.elapsedRealtime()))
        }

        @OptIn(UnstableApi::class) // pauseAtEndOfMediaItems
        private fun replace(next: SleepTimer?) {
            playerHandler.removeCallbacks(expire)
            timer = next
            player.pauseAtEndOfMediaItems = next == SleepTimer.EndOfSong
            if (next is SleepTimer.At) playerHandler.postDelayed(expire, next.remainingMs(SystemClock.elapsedRealtime()))
            Log.i(TAG, "Sleep timer: $next")
            notifyNezhControllers(SLEEP_TIMER_CHANGED_COMMAND, next.toBundle())
        }

        private fun expireIfDue() {
            val due = timer as? SleepTimer.At ?: return
            if (!due.isDue(SystemClock.elapsedRealtime())) {
                playerHandler.postDelayed(expire, due.remainingMs(SystemClock.elapsedRealtime()))
                return
            }
            if (transport.playWhenReady) transport.pause()
            replace(null)
        }

        /** The song "end of song" waits for ended (remote mode: the cast controller says so). */
        val stopsAtEndOfSong: Boolean get() = timer == SleepTimer.EndOfSong

        fun endOfSongReached() {
            if (timer == SleepTimer.EndOfSong) replace(null)
        }

        /** Played again after the deadline passed while paused (its task was late): it is over. */
        fun playStarted() {
            val current = timer
            if (current is SleepTimer.At && current.isDue(SystemClock.elapsedRealtime())) replace(null)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val current = timer ?: return
            when {
                playWhenReady -> playStarted()
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && current == SleepTimer.EndOfSong -> replace(null)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // The last song ended: there is no next one to keep from starting.
            if (playbackState == Player.STATE_ENDED && timer == SleepTimer.EndOfSong) replace(null)
        }

        /** The service is going away: the timer goes with it. */
        fun stop() {
            playerHandler.removeCallbacks(expire)
            timer = null
        }
    }

    /**
     * Media3 cannot change the file of a queue item in place: replaceMediaItem adds the new item
     * right after the old one and removes the old one, in one change. Told to play the new item
     * right after the old one, the shuffle order gives it exactly the old one's place. The current
     * entry is prepared again from its new file, at the position it was at. Player thread.
     */
    @OptIn(UnstableApi::class) // shuffleOrder
    private fun relocate(player: ExoPlayer, index: Int, item: MediaItem) {
        val wasCurrent = index == player.currentMediaItemIndex
        val position = player.currentPosition
        val shuffle = player.shuffleOrder as? NezhShuffleOrder
        shuffle?.placeNextInsertionAfter(shuffle.positionOf(index))
        try {
            player.replaceMediaItem(index, item)
        } finally {
            shuffle?.clearNextInsertion()
        }
        if (wasCurrent) player.seekTo(index, position)
    }

    @OptIn(UnstableApi::class) // setBitmapLoader, DefaultMediaNotificationProvider
    override fun onCreate() {
        super.onCreate()
        // Media3's own notification, with Nezh's symbol as its small icon (status bar, header). In
        // remote mode a cover that loads late does not bypass onUpdateNotificationAsync (D1, R1).
        setMediaNotificationProvider(
            LateArtworkNotificationProvider(
                DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat_nezh) },
                remote = { remoteModeActive },
                refresh = ::requestNotificationUpdate,
            ),
        )
        playbackThread.start()
        playerHandler = Handler(playbackThread.looper)
        // The session must exist when onCreate returns (onGetSession follows right away), so the
        // main thread waits for it; this is the same work it used to do itself.
        mediaSession = onPlayerThread {
            val player = buildNezhPlayer(this, playbackThread.looper).also { player = it }
            localTransport = LocalTransport(player)
            localPositionSource = LocalPositionSource(player)
            transport = localTransport
            positionSource = localPositionSource
            player.addListener(ErrorRecovery(player).also { errorRecovery = it })
            player.addListener(CurrentTrackReporter { id -> (application as NezhApplication).library.onPlaybackTrackChanged(id) })
            player.addListener(PlayNextBlockKeeper(player).also { playNextBlock = it })
            // After the block keeper: a saved session already has the block as it now is.
            player.addListener(SessionKeeper(player).also { sessionKeeper = it })
            player.addListener(SleepTimerKeeper(player).also { sleepTimer = it })
            localSessionPlayer = SessionPlayer(player)
            castMode = CastModeController(CastSeams(player), playerHandler)
            MediaSession.Builder(this, localSessionPlayer)
                .setCallback(SessionCallback())
                .setSessionActivity(createSessionActivity())
                .setBitmapLoader(createBitmapLoader())
                .build()
        }
        // Relocations of the saved session before a folder is removed reach the live queue too.
        sessionStore.attach { folder, locations, applied ->
            val posted = playerHandler.post {
                sessionKeeper?.relocate(folder, locations)
                applied()
            }
            if (!posted) applied() // the service is gone: there is no live queue to move
        }
        // Read in the background; applied on the player thread, ordered with the controllers' commands.
        sessionStore.load { restored -> playerHandler.post { sessionKeeper?.restore(restored) } }
        castMode?.let { (application as NezhApplication).castMode.attach(it, playerHandler) }
    }

    /** Runs [block] on the player thread and waits for its result (main thread → player thread). */
    private fun <T> onPlayerThread(block: () -> T): T {
        if (Looper.myLooper() == playbackThread.looper) return block()
        val result = AtomicReference<Result<T>>()
        val done = CountDownLatch(1)
        playerHandler.post {
            result.set(runCatching(block))
            done.countDown()
        }
        check(done.await(PLAYER_THREAD_TIMEOUT_S, TimeUnit.SECONDS)) { "The player thread did not respond" }
        return result.get().getOrThrow()
    }

    @OptIn(UnstableApi::class)
    private fun createBitmapLoader() = CachedArtworkBitmapLoader(DataSourceBitmapLoader.Builder(this).build())


    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    /**
     * D1: while remote mode lasts the service stays in the foreground, paused or not, so neither the
     * last screen leaving nor Android's background limits end it, and with it the receiver's session.
     * With local playback back, Media3's own rule applies again (foreground only while playing).
     */
    @OptIn(UnstableApi::class) // onUpdateNotificationAsync
    override fun onUpdateNotificationAsync(session: MediaSession, startInForegroundRequired: Boolean): ListenableFuture<Void> =
        // This is the call whose flag reaches the notification manager (Media3 1.11.1): overriding
        // onUpdateNotification(session, Boolean) cannot change it.
        super.onUpdateNotificationAsync(session, startInForegroundRequired || remoteModeActive)

    /** Recomputes the notification and the foreground now, on the main thread (any thread may ask). */
    @OptIn(UnstableApi::class) // triggerNotificationUpdate
    private fun requestNotificationUpdate() {
        mainHandler.post { if (mediaSession != null) triggerNotificationUpdate() }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val session = mediaSession ?: return
        playerHandler.post {
            val player = session.player
            val playbackOngoing = player.playWhenReady &&
                player.mediaItemCount > 0 &&
                player.playbackState != Player.STATE_ENDED
            if (!playbackOngoing) {
                player.pause()
                mainHandler.post { stopSelf() }
            }
        }
    }

    override fun onDestroy() {
        val session = mediaSession
        mediaSession = null
        // Orderly shutdown on the player's own thread: player, then session, then the thread.
        if (session != null) {
            try {
                onPlayerThread {
                    // Not a save point: the session is saved as it changes (the process may die without this).
                    castMode?.stop()
                    sessionKeeper?.stop()
                    sleepTimer?.stop()
                    session.player.release()
                    session.release()
                }
            } catch (e: RuntimeException) {
                Log.e(TAG, "Could not release the player and session", e)
            }
        }
        sessionStore.detach()
        castMode?.let { (application as NezhApplication).castMode.detach(it) }
        playbackThread.quitSafely()
        (application as NezhApplication).library.onPlaybackTrackChanged(null)
        super.onDestroy()
    }

    private fun createSessionActivity(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Nezh's own UI. The media notification controller also runs in this process. */
    private fun isTrusted(controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid()

    /** Sends an event to Nezh's own UI controllers only; never to external controllers. Player thread. */
    @OptIn(UnstableApi::class)
    private fun notifyNezhControllers(command: SessionCommand, args: Bundle) {
        val session = mediaSession ?: return
        session.connectedControllers
            .filter { isTrusted(it) && !session.isMediaNotificationController(it) }
            .forEach { session.sendCustomCommand(it, command, args) }
    }

    /** Called by Media3 on the player thread. */
    private inner class SessionCallback : MediaSession.Callback {

        @OptIn(UnstableApi::class)
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (isTrusted(controller)) {
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                    .setAvailableSessionCommands(
                        MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                            .add(GET_ERROR_COMMAND)
                            .add(SET_SHUFFLE_COMMAND)
                            .add(MOVE_ENTRY_COMMAND)
                            .add(PLAY_NEXT_COMMAND)
                            .add(ADD_TO_QUEUE_COMMAND)
                            .add(REMOVE_ENTRIES_COMMAND)
                            .add(RELOCATE_ENTRIES_COMMAND)
                            .add(CLEAR_UPCOMING_COMMAND)
                            .add(PLAY_ENTRY_COMMAND)
                            .add(SET_SLEEP_TIMER_COMMAND)
                            .add(GET_SLEEP_TIMER_COMMAND)
                            .build()
                    )
                    .setAvailablePlayerCommands(NEZH_PLAYER_COMMANDS)
                    .build()
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailablePlayerCommands(EXTERNAL_PLAYER_COMMANDS)
                .setAvailableSessionCommands(SessionCommands.EMPTY)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (!isTrusted(controller)) return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            val result = when (customCommand.customAction) {
                ACTION_GET_ERROR -> SessionResult(SessionResult.RESULT_SUCCESS, errorRecovery?.stoppedBy?.toBundle() ?: Bundle.EMPTY)
                ACTION_SET_SHUFFLE -> queueCommand { setShuffle(it, args) }
                ACTION_MOVE_ENTRY -> queueCommand { moveEntry(it, args) }
                ACTION_PLAY_NEXT -> queueCommand { insert(it, args, playNext = true) }
                ACTION_ADD_TO_QUEUE -> queueCommand { insert(it, args, playNext = false) }
                ACTION_REMOVE_ENTRIES -> queueCommand { removeEntries(it, args) }
                ACTION_RELOCATE_ENTRIES -> queueCommand { relocateEntries(it, args) }
                ACTION_CLEAR_UPCOMING -> queueCommand { clearUpcoming(it, args) }
                ACTION_PLAY_ENTRY -> queueCommand { playEntry(it, args) }
                ACTION_SET_SLEEP_TIMER -> sleepTimer?.let {
                    it.set(sleepTimerChoiceOf(args))
                    SessionResult(SessionResult.RESULT_SUCCESS)
                } ?: SessionResult(SessionError.ERROR_UNKNOWN)
                ACTION_GET_SLEEP_TIMER -> SessionResult(SessionResult.RESULT_SUCCESS, sleepTimer?.timer.toBundle())
                else -> SessionResult(SessionError.ERROR_NOT_SUPPORTED)
            }
            return Futures.immediateFuture(result)
        }

        /**
         * Runs a queue command on the player itself. Custom commands run one after another on the
         * player thread, in the order they were sent, so each one sees the queue the previous one left.
         */
        private fun queueCommand(command: (ExoPlayer) -> SessionResult): SessionResult {
            val player = player
            if (Looper.myLooper() != playbackThread.looper || player == null) {
                Log.e(TAG, "Queue command outside the player thread or without a player; ignored")
                return SessionResult(SessionError.ERROR_UNKNOWN)
            }
            sessionKeeper?.userChangedQueue()
            return command(player).also { sessionKeeper?.saveAll() }
        }

        /**
         * The one way to turn shuffle on or off (Nezh's controllers do not have the standard command;
         * see [NEZH_PLAYER_COMMANDS]), so it is ordered with every other queue command.
         */
        private fun setShuffle(player: ExoPlayer, args: Bundle): SessionResult {
            if (!args.containsKey(EXTRA_SHUFFLE_ENABLED)) return SessionResult(SessionError.ERROR_BAD_VALUE)
            val enabled = args.getBoolean(EXTRA_SHUFFLE_ENABLED)
            // The order "play next" followed is no longer the one that plays.
            if (enabled != player.shuffleModeEnabled) anchor.clear()
            // Turning it on starts a new order from the current track (ShuffleFromCurrentTrack).
            player.shuffleModeEnabled = enabled
            return SessionResult(SessionResult.RESULT_SUCCESS)
        }

        /**
         * Moves an upcoming entry to right after another one ([EXTRA_AFTER_ENTRY_ID]; absent: right
         * after the current entry), both named by entry id, in the order that plays: the queue order,
         * or with shuffle the shuffle order, leaving the queue order as it is. Everything is checked
         * here, against the queue as it is now: the controller's view may be outdated.
         * Refused (ERROR_INVALID_STATE) if shuffle is not as the controller expected, an entry is gone,
         * or the move would touch the current entry or the history. Success says whether it changed
         * anything ([EXTRA_CHANGED]).
         */
        @OptIn(UnstableApi::class) // shuffleOrder, setShuffleOrder
        private fun moveEntry(player: ExoPlayer, args: Bundle): SessionResult {
            val entryId = args.getString(EXTRA_COMMAND_ENTRY_ID)
            if (entryId == null || !args.containsKey(EXTRA_EXPECT_SHUFFLE)) return SessionResult(SessionError.ERROR_BAD_VALUE)
            val start = SystemClock.elapsedRealtime()
            val shuffled = player.shuffleModeEnabled
            if (shuffled != args.getBoolean(EXTRA_EXPECT_SHUFFLE)) return refused("move", "shuffle is ${if (shuffled) "on" else "off"}")
            val from = player.indexOfEntry(entryId) ?: return refused("move", "entry not in the queue")
            val afterId = args.getString(EXTRA_AFTER_ENTRY_ID)
            val after = if (afterId == null) player.currentMediaItemIndex else player.indexOfEntry(afterId) ?: return refused("move", "destination not in the queue")
            // Positions in the order that plays: queue indices, or places in the shuffle order.
            val order = if (shuffled) {
                player.shuffleOrder as? NezhShuffleOrder ?: run {
                    Log.e(TAG, "The shuffle order is not Nezh's; move refused")
                    return SessionResult(SessionError.ERROR_UNKNOWN)
                }
            } else null
            fun position(index: Int) = order?.positionOf(index) ?: index
            val plan = planMove(player.mediaItemCount, position(player.currentMediaItemIndex), position(from), position(after))
            val planned = SystemClock.elapsedRealtime()
            when (plan) {
                MovePlan.Refused -> return refused("move", "not an upcoming move")
                MovePlan.Unchanged -> return succeeded(changed = false)
                is MovePlan.Move ->
                    if (order != null) player.setShuffleOrder(order.withMoved(plan.from, plan.to))
                    else player.moveMediaItem(plan.from, plan.to)
            }
            anchor.entryChanged(entryId)
            val end = SystemClock.elapsedRealtime()
            Log.i(PlayerConnection.PERF_TAG, "moveEntry items=${player.mediaItemCount} shuffled=$shuffled findMs=${planned - start} applyMs=${end - planned}")
            return succeeded(changed = true)
        }

        /**
         * "Play next" ([playNext]) or "add to queue": one item ([EXTRA_ITEM], a MediaItem bundle),
         * prepared here as every item entering the queue is (URI, new entry id).
         * - Play next: right after the last upcoming entry of the "play next" block, else right after
         *   the current entry (see [PlayNextAnchor]); in the queue, and with shuffle also in the
         *   shuffle order, every existing entry keeping its relative order. It joins the block.
         * - Add to queue: at the end of the queue, and with shuffle also at the end of the shuffle
         *   order, so several additions play last in the order they were made. The block is not
         *   affected.
         * With no queue, or a finished one, the item starts playing, as choosing music in Nezh does
         * when nothing is queued.
         */
        @OptIn(UnstableApi::class) // MediaItem.fromBundle
        private fun insert(player: ExoPlayer, args: Bundle, playNext: Boolean): SessionResult {
            val start = SystemClock.elapsedRealtime()
            val sent = args.getBundle(EXTRA_ITEM)?.let { runCatching { MediaItem.fromBundle(it) }.getOrNull() }
            val item = sent?.preparedForQueue() ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
            val prepared = SystemClock.elapsedRealtime()
            when {
                player.mediaItemCount == 0 -> {
                    // It plays now: nothing is left to come, so nothing is "next".
                    anchor.clear()
                    player.setMediaItem(item)
                    transport.playCurrent()
                }
                transport.isEnded -> {
                    // Otherwise "play" would restart the finished last track instead of the new one.
                    player.addMediaItem(item)
                    player.seekToDefaultPosition(player.mediaItemCount - 1)
                    transport.playCurrent()
                }
                playNext -> {
                    if (!insertNext(player, item)) return SessionResult(SessionError.ERROR_UNKNOWN)
                    anchor.inserted(checkNotNull(item.entryId()))
                }
                else -> if (!insertLast(player, item)) return SessionResult(SessionError.ERROR_UNKNOWN)
            }
            val end = SystemClock.elapsedRealtime()
            Log.i(
                PlayerConnection.PERF_TAG,
                "${if (playNext) "playNext" else "addToQueue"} items=${player.mediaItemCount} shuffled=${player.shuffleModeEnabled} " +
                    "prepareMs=${prepared - start} applyMs=${end - prepared}",
            )
            return succeeded(changed = true)
        }

        /** Inserts [item] where "play next" goes (see [insert]); false if the shuffle order is not Nezh's. */
        private fun insertNext(player: ExoPlayer, item: MediaItem): Boolean {
            val playing = playOrderOf(player) ?: return false
            val after = anchor.insertAfter(playing.order, playing.current, playing::entryIdAt)
            // In the queue too, right after that entry: without shuffle the two orders are one.
            insertAt(player, index = playing.order[after] + 1, item, playing.shuffle, playsAfter = after)
            return true
        }

        /** Inserts [item] last, in the queue and with shuffle in the shuffle order; false if that order is not Nezh's. */
        private fun insertLast(player: ExoPlayer, item: MediaItem): Boolean {
            val shuffle = if (player.shuffleModeEnabled) shuffleOrderOf(player) ?: return false else null
            insertAt(player, index = player.mediaItemCount, item, shuffle, playsAfter = player.mediaItemCount - 1)
            return true
        }

        /**
         * Inserts [item] at queue [index]; with [shuffle], it plays right after position [playsAfter]
         * of the shuffle order. The order is told before the insertion, so the player reaches the
         * final order in that one change (no second change to set the order afterwards).
         */
        private fun insertAt(player: ExoPlayer, index: Int, item: MediaItem, shuffle: NezhShuffleOrder?, playsAfter: Int) {
            shuffle?.placeNextInsertionAfter(playsAfter)
            try {
                player.addMediaItem(index, item)
            } finally {
                shuffle?.clearNextInsertion()
            }
        }

        /**
         * Removes the entries named in [EXTRA_ENTRY_IDS]; with [EXTRA_KEEP_CURRENT] (the default)
         * never the current one. Entries no longer in the queue are ignored; refused if none is left
         * to remove. Removed entries leave the "play next" block.
         */
        private fun removeEntries(player: ExoPlayer, args: Bundle): SessionResult {
            val ids = args.getStringArray(EXTRA_ENTRY_IDS)?.toHashSet() ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
            val keepCurrent = args.getBoolean(EXTRA_KEEP_CURRENT, true)
            val current = player.currentMediaItemIndex
            val timeline = player.currentTimeline
            val window = Timeline.Window()
            val indices = (0 until timeline.windowCount).filter { i ->
                timeline.getWindow(i, window).mediaItem.entryId() in ids && !(keepCurrent && i == current)
            }
            if (indices.isEmpty()) return refused("remove", "no such entry, or only the current one")
            removeIndices(player, indices)
            ids.forEach(anchor::entryChanged)
            return succeeded(changed = true)
        }

        /**
         * Moves entries to another file of the same track: [EXTRA_ENTRY_IDS] to [EXTRA_URIS], pairwise
         * (a folder was removed, but the track is still in the library through another folder). Each
         * entry keeps its id, its place in the queue and in the shuffle order, and its place in the
         * "play next" block; the current one keeps its position and play/pause. Entries no longer in
         * the queue, or already on that file, are left alone.
         */
        private fun relocateEntries(player: ExoPlayer, args: Bundle): SessionResult {
            val ids = args.getStringArray(EXTRA_ENTRY_IDS)
            val uris = args.getStringArray(EXTRA_URIS)
            if (ids == null || uris == null || ids.size != uris.size) return SessionResult(SessionError.ERROR_BAD_VALUE)
            var changed = false
            ids.indices.forEach { i ->
                val index = player.indexOfEntry(ids[i]) ?: return@forEach
                val uri = uris[i].toUri()
                val item = player.getMediaItemAt(index)
                if (item.localConfiguration?.uri == uri) return@forEach
                relocate(player, index, item.relocatedTo(uri))
                changed = true
            }
            return succeeded(changed)
        }

        /**
         * Removes every entry after the current one in the order that plays (the shuffle order with
         * shuffle); the current entry keeps playing. Refused if the current entry is not
         * [EXTRA_EXPECT_CURRENT] (when given): the user cleared what followed another one.
         */
        private fun clearUpcoming(player: ExoPlayer, args: Bundle): SessionResult {
            val expected = args.getString(EXTRA_EXPECT_CURRENT)
            if (player.mediaItemCount == 0) return refused("clear", "empty queue")
            if (expected != null && player.currentMediaItem?.entryId() != expected) return refused("clear", "the current entry changed")
            anchor.clear()
            val upcoming = ArrayList<Int>()
            val timeline = player.currentTimeline
            var i = timeline.getNextWindowIndex(player.currentMediaItemIndex, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
            while (i != C.INDEX_UNSET) {
                upcoming += i
                i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
            }
            if (upcoming.isEmpty()) return succeeded(changed = false)
            removeIndices(player, upcoming)
            return succeeded(changed = true)
        }

        /** Plays the entry [EXTRA_COMMAND_ENTRY_ID] from its start; refused if it is gone. */
        private fun playEntry(player: ExoPlayer, args: Bundle): SessionResult {
            val entryId = args.getString(EXTRA_COMMAND_ENTRY_ID) ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
            val index = player.indexOfEntry(entryId) ?: return refused("play", "entry not in the queue")
            player.seekToDefaultPosition(index)
            // Also after an error or a stop: the transport prepares an idle player.
            transport.playCurrent()
            return succeeded(changed = true)
        }

        /** Removes queue [indices], highest first, in as few contiguous ranges as possible. */
        private fun removeIndices(player: Player, indices: List<Int>) {
            val sorted = indices.sortedDescending()
            var i = 0
            while (i < sorted.size) {
                val high = sorted[i]
                var low = high
                while (i + 1 < sorted.size && sorted[i + 1] == low - 1) {
                    i++
                    low = sorted[i]
                }
                player.removeMediaItems(low, high + 1)
                i++
            }
        }

        /** The queue changed since the controller saw it: the edit is refused, nothing changes. */
        private fun refused(edit: String, reason: String): SessionResult {
            Log.i(TAG, "Queue $edit refused: $reason")
            return SessionResult(SessionError.ERROR_INVALID_STATE)
        }

        private fun succeeded(changed: Boolean) =
            SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply { putBoolean(EXTRA_CHANGED, changed) })

        /**
         * A new queue: once its items are accepted, nothing in it was chosen to play next. Runs on
         * the player thread, before the player gets the new items.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            Futures.transform(
                super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs),
                { accepted ->
                    anchor.clear()
                    accepted
                },
                MoreExecutors.directExecutor(),
            )

        /**
         * Every item entering the queue passes here (onSetMediaItems delegates to it): its URI is
         * resolved and it gets a new entry id, whatever id the controller sent.
         * Defense in depth: external controllers do not have the commands that reach this.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            if (!isTrusted(controller)) {
                Log.w(TAG, "Rejected media items from an external controller")
                return Futures.immediateFailedFuture(
                    UnsupportedOperationException("Adding media items is not allowed for this controller")
                )
            }
            // New items from a controller (a new queue, or an addition): they win over the saved session.
            sessionKeeper?.userChangedQueue()
            val start = SystemClock.elapsedRealtime()
            val resolved = mediaItems.map { item ->
                item.preparedForQueue()
                    ?: return Futures.immediateFailedFuture(
                        IllegalArgumentException("Media item has no URI")
                    )
            }
            Log.i(PlayerConnection.PERF_TAG, "addItems items=${resolved.size} playerMs=${SystemClock.elapsedRealtime() - start}")
            return Futures.immediateFuture(resolved.toMutableList())
        }
    }

    /** Why playback is stopped, as owned by [ErrorRecovery]. */
    private sealed interface Stop {
        val report: PlaybackErrorReport

        data class PlayerError(override val report: PlaybackErrorReport) : Stop
        data class Inaudible(override val report: PlaybackErrorReport) : Stop
        /** The receiver failed; ends when a new load starts or remote mode ends. */
        data class Remote(override val report: PlaybackErrorReport) : Stop
    }

    /**
     * Skips past files that cannot be played; stops on any other error.
     *
     * Only [PlaybackErrorKind.FILE] errors skip. Permission, device and resource errors are not
     * the file's fault: skipping would fail the same way and mislabel valid files, so playback
     * stops and the UI is told why. Consecutive skips are bounded by the queue size.
     */
    private inner class ErrorRecovery(private val player: Player) : Player.Listener {
        private var consecutiveSkips = 0
        /** Index we moved to by skipping; that transition must not reset the counter. */
        private var skipTargetIndex = C.INDEX_UNSET

        /**
         * Why playback stopped, while it is stopped by a failure; null otherwise. One value, so a
         * report and the way it ends cannot disagree:
         * - [Stop.PlayerError]: the player is in an error state; ends when it leaves it (a retry).
         * - [Stop.Inaudible]: a file without decodable audio; the player is only paused, so it ends
         *   when audio plays or another item becomes current.
         */
        private var stop: Stop? = null

        /** The report a reconnecting Nezh UI is given. */
        val stoppedBy: PlaybackErrorReport? get() = stop?.report

        override fun onPlayerError(error: PlaybackException) {
            val kind = error.kind()
            Log.w(
                TAG,
                "Playback error at item ${player.currentMediaItemIndex}: ${error.errorCodeName}, " +
                    "kind=$kind, cause=${rootCauseName(error)}",
            )
            onFailure(report(kind, stageOf(error.errorCode), error.errorCodeName))
        }

        /**
         * ExoPlayer raises no error when no decoder on the device can play a file's audio (e.g.
         * ALAC where the device has no ALAC decoder): it leaves the track unselected and "plays"
         * silence on its own clock. Treated as an unsupported format, like a decoder error.
         */
        override fun onTracksChanged(tracks: Tracks) {
            if (player.playbackState != Player.STATE_IDLE) checkAudible(tracks)
        }

        /** Reports and skips or pauses when [tracks] cannot produce sound. False if it did. */
        private fun checkAudible(tracks: Tracks): Boolean {
            val reason = inaudibleReason(tracks) ?: return true
            Log.w(TAG, "No playable audio at item ${player.currentMediaItemIndex}: $reason")
            val code = "${PlaybackException.getErrorCodeName(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)}: $reason"
            onFailure(
                report(PlaybackErrorKind.FILE, PlaybackErrorStage.DECODER, code),
                inaudible = true,
            )
            return false
        }

        /** A remote failure (the cast controller classified it): same decision, counter and events. True if it skipped. */
        fun onRemoteFailure(report: PlaybackErrorReport): Boolean = onFailure(report, remote = true)

        /** The receiver played the current load: a new run of errors starts from zero. */
        fun onRemotePlaying() {
            consecutiveSkips = 0
            clearRemoteStop()
        }

        fun clearRemoteStop() {
            if (stop is Stop.Remote) stop = null
        }

        private fun onFailure(report: PlaybackErrorReport, inaudible: Boolean = false, remote: Boolean = false): Boolean {
            // Skip only while the user wants playback: when paused or stopped, preparing the next
            // file would keep the chain going (measured: pausing did not stop it on a queue of
            // broken files), so the error stays on the current file and is reported instead.
            val canSkip = canSkipAfterFailure(
                kind = report.kind,
                playWhenReady = transport.playWhenReady,
                consecutiveSkips = consecutiveSkips,
                queueSize = player.mediaItemCount,
                hasNext = player.hasNextMediaItem(),
            )
            if (canSkip) {
                consecutiveSkips++
                notifyNezhControllers(ITEM_SKIPPED_COMMAND, report.toBundle())
                // Set before seeking, in case the transition is reported synchronously.
                skipTargetIndex = player.nextMediaItemIndex
                transport.skipToNextAfterFailure()
                return true
            }
            // An inaudible file leaves the player READY: pause it so it does not run silently.
            if (inaudible) player.pause()
            stop = when {
                inaudible -> Stop.Inaudible(report)
                remote -> Stop.Remote(report)
                else -> Stop.PlayerError(report)
            }
            notifyNezhControllers(PLAYBACK_STOPPED_COMMAND, report.toBundle())
            return false
        }

        /** A report about the current item, which it names and identifies. */
        private fun report(kind: PlaybackErrorKind, stage: PlaybackErrorStage, code: String): PlaybackErrorReport {
            val item = player.currentMediaItem
            return PlaybackErrorReport(kind, item?.displayTitle().orEmpty(), stage, code, item?.mediaId.orEmpty())
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            if (error == null && stop is Stop.PlayerError) stop = null
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) return
            val tracks = player.currentTracks
            if (tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
                consecutiveSkips = 0
                clearInaudibleStop()
            } else if (player.playWhenReady) {
                // Play pressed again on a file that cannot sound (its tracks did not change).
                checkAudible(tracks)
            }
        }

        private fun clearInaudibleStop() {
            if (stop is Stop.Inaudible) stop = null
        }

        /** The queue entry last seen as current ([currentQueueEntry]). */
        private var currentEntry: Any? = null

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val entry = player.currentQueueEntry()
            // A playlist change that keeps the same queue entry only re-describes it: not a move.
            // A new queue is a new entry even when it starts on the same track (same media id).
            val sameEntry = entry == currentEntry && reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            currentEntry = entry
            if (sameEntry) return
            clearInaudibleStop()
            if (player.currentMediaItemIndex == skipTargetIndex) {
                skipTargetIndex = C.INDEX_UNSET
            } else {
                // The user (or playback) moved elsewhere: a new run of errors starts from zero.
                consecutiveSkips = 0
                skipTargetIndex = C.INDEX_UNSET
            }
        }

        private fun rootCauseName(error: Throwable): String =
            generateSequence(error) { it.cause }.take(16).last().javaClass.simpleName
    }

    /** What the cast controller drives in this service (stage6r-b1-design.md §5.7). Player thread. */
    private inner class CastSeams(override val model: ExoPlayer) : CastHost {
        /** Point 4: from the library index in memory (read-only, any thread). */
        override fun remoteTags(mediaId: String): RemoteTags? =
            remoteTagsFor((application as NezhApplication).library.state.value, mediaId)

        override fun remoteModeChanged(active: Boolean) {
            remoteModeActive = active
            // Recompute the foreground now, not at the player's next event (a paused receiver sends none).
            requestNotificationUpdate()
        }

        override fun useSeams(player: RemoteSessionPlayer?, transport: Transport?, positionSource: PositionSource?) {
            this@PlaybackService.transport = transport ?: localTransport
            this@PlaybackService.positionSource = positionSource ?: localPositionSource
            playNextBlock?.explicitOnly = player != null
            mediaSession?.player = player ?: localSessionPlayer
        }

        override fun currentEntryChanged() {
            playNextBlock?.currentEntryChanged()
        }

        override fun saveAll() {
            sessionKeeper?.saveAll()
        }

        override fun remoteStateChanged() {
            sessionKeeper?.remoteStateChanged()
        }

        override val sleepAtEndOfSong: Boolean get() = sleepTimer?.stopsAtEndOfSong == true

        override fun endOfSongReached() {
            sleepTimer?.endOfSongReached()
        }

        override fun playWhenReadyChanged(playWhenReady: Boolean) {
            if (playWhenReady) sleepTimer?.playStarted()
        }

        override fun remoteFailure(report: PlaybackErrorReport): Boolean = errorRecovery?.onRemoteFailure(report) ?: false

        override fun remotePlaying() {
            errorRecovery?.onRemotePlaying()
        }

        override fun clearRemoteFailure() {
            errorRecovery?.clearRemoteStop()
        }

        override fun receiverMayPlayOn() {
            notifyNezhControllers(CAST_RECEIVER_MAY_PLAY_ON_COMMAND, Bundle.EMPTY)
        }
    }

    companion object {
        private const val TAG = "PlaybackService"
        /** Generous: building or releasing the player takes milliseconds. */
        private const val PLAYER_THREAD_TIMEOUT_S = 10L
        /** While playing, the position is saved this often (and at once on pause, seek and track change). */
        private const val POSITION_SAVE_INTERVAL_MS = 10_000L

        internal const val ACTION_ITEM_SKIPPED = "com.nezhlabs.nezh.ITEM_SKIPPED"
        internal const val ACTION_PLAYBACK_STOPPED = "com.nezhlabs.nezh.PLAYBACK_STOPPED"
        internal const val ACTION_CAST_RECEIVER_MAY_PLAY_ON = "com.nezhlabs.nezh.CAST_RECEIVER_MAY_PLAY_ON"
        internal const val ACTION_GET_ERROR = "com.nezhlabs.nezh.GET_ERROR"
        internal const val ACTION_SET_SHUFFLE = "com.nezhlabs.nezh.SET_SHUFFLE"
        internal const val EXTRA_SHUFFLE_ENABLED = "enabled"
        internal const val ACTION_MOVE_ENTRY = "com.nezhlabs.nezh.MOVE_ENTRY"
        internal const val ACTION_PLAY_NEXT = "com.nezhlabs.nezh.PLAY_NEXT"
        internal const val ACTION_ADD_TO_QUEUE = "com.nezhlabs.nezh.ADD_TO_QUEUE"
        internal const val ACTION_REMOVE_ENTRIES = "com.nezhlabs.nezh.REMOVE_ENTRY"
        internal const val ACTION_CLEAR_UPCOMING = "com.nezhlabs.nezh.CLEAR_UPCOMING"
        internal const val ACTION_RELOCATE_ENTRIES = "com.nezhlabs.nezh.RELOCATE_ENTRIES"
        /** RELOCATE_ENTRIES: the new file of each entry in EXTRA_ENTRY_IDS, in the same order. */
        internal const val EXTRA_URIS = "uris"
        internal const val ACTION_PLAY_ENTRY = "com.nezhlabs.nezh.PLAY_ENTRY"
        internal const val ACTION_SET_SLEEP_TIMER = "com.nezhlabs.nezh.SET_SLEEP_TIMER"
        internal const val ACTION_GET_SLEEP_TIMER = "com.nezhlabs.nezh.GET_SLEEP_TIMER"
        internal const val ACTION_SLEEP_TIMER_CHANGED = "com.nezhlabs.nezh.SLEEP_TIMER_CHANGED"
        /** The entry a command is about (MOVE_ENTRY, PLAY_ENTRY). */
        internal const val EXTRA_COMMAND_ENTRY_ID = "entryId"
        /** The entries REMOVE_ENTRY removes. */
        internal const val EXTRA_ENTRY_IDS = "entryIds"
        /** REMOVE_ENTRY: keep the current entry even if named (default true; pruning removes it too). */
        internal const val EXTRA_KEEP_CURRENT = "keepCurrent"
        /** CLEAR_UPCOMING: the current entry the user saw. */
        internal const val EXTRA_EXPECT_CURRENT = "expectCurrent"
        /** PLAY_NEXT, ADD_TO_QUEUE: the item, as MediaItem.toBundle() (its URI in the request metadata). */
        internal const val EXTRA_ITEM = "item"
        internal const val EXTRA_AFTER_ENTRY_ID = "afterEntryId"
        internal const val EXTRA_EXPECT_SHUFFLE = "expectShuffle"
        /** In a successful MOVE_ENTRY result: false when the entry already was there. */
        internal const val EXTRA_CHANGED = "changed"
        internal const val EXTRA_TITLE = "title"
        internal const val EXTRA_KIND = "kind"
        internal const val EXTRA_STAGE = "stage"
        internal const val EXTRA_CODE = "code"
        internal const val EXTRA_MEDIA_ID = "mediaId"

        /** Session → Nezh UI: a file failed and was skipped. */
        internal val ITEM_SKIPPED_COMMAND = SessionCommand(ACTION_ITEM_SKIPPED, Bundle.EMPTY)
        /** Session → Nezh UI: playback stopped because of an error. */
        internal val PLAYBACK_STOPPED_COMMAND = SessionCommand(ACTION_PLAYBACK_STOPPED, Bundle.EMPTY)
        /** Session → Nezh UI (D8, P-D8-2): a cast session ended by itself while the receiver played. */
        internal val CAST_RECEIVER_MAY_PLAY_ON_COMMAND = SessionCommand(ACTION_CAST_RECEIVER_MAY_PLAY_ON, Bundle.EMPTY)
        /** Nezh UI → session: returns the error that stopped playback, if any. */
        internal val GET_ERROR_COMMAND = SessionCommand(ACTION_GET_ERROR, Bundle.EMPTY)
        /** Nezh UI → session: turns shuffle on or off ([EXTRA_SHUFFLE_ENABLED]); see [setShuffle]. */
        internal val SET_SHUFFLE_COMMAND = SessionCommand(ACTION_SET_SHUFFLE, Bundle.EMPTY)
        /** Nezh UI → session: moves an upcoming entry; see moveEntry. */
        internal val MOVE_ENTRY_COMMAND = SessionCommand(ACTION_MOVE_ENTRY, Bundle.EMPTY)
        /** Nezh UI → session: queue commands by entry id; see insert, removeEntries, clearUpcoming, playEntry. */
        internal val PLAY_NEXT_COMMAND = SessionCommand(ACTION_PLAY_NEXT, Bundle.EMPTY)
        internal val ADD_TO_QUEUE_COMMAND = SessionCommand(ACTION_ADD_TO_QUEUE, Bundle.EMPTY)
        internal val REMOVE_ENTRIES_COMMAND = SessionCommand(ACTION_REMOVE_ENTRIES, Bundle.EMPTY)
        internal val CLEAR_UPCOMING_COMMAND = SessionCommand(ACTION_CLEAR_UPCOMING, Bundle.EMPTY)
        internal val RELOCATE_ENTRIES_COMMAND = SessionCommand(ACTION_RELOCATE_ENTRIES, Bundle.EMPTY)
        internal val PLAY_ENTRY_COMMAND = SessionCommand(ACTION_PLAY_ENTRY, Bundle.EMPTY)
        /** Nezh UI → session: sets, replaces or switches off the sleep timer (a SleepTimerChoice bundle). */
        internal val SET_SLEEP_TIMER_COMMAND = SessionCommand(ACTION_SET_SLEEP_TIMER, Bundle.EMPTY)
        /** Nezh UI → session: returns the sleep timer (a SleepTimer bundle), for a screen that connects. */
        internal val GET_SLEEP_TIMER_COMMAND = SessionCommand(ACTION_GET_SLEEP_TIMER, Bundle.EMPTY)
        /** Session → Nezh UI: the sleep timer changed (set, replaced, switched off, or done). */
        internal val SLEEP_TIMER_CHANGED_COMMAND = SessionCommand(ACTION_SLEEP_TIMER_CHANGED, Bundle.EMPTY)

        /**
         * What external controllers (system UI, lock screen, Bluetooth, cars, other apps) may do:
         * transport controls plus the read-only state needed to display what is playing.
         */
        internal val EXTERNAL_PLAYER_COMMANDS: Player.Commands = externalPlayerCommands()

        /**
         * What Nezh's own controllers (its UI and the media notification) may do: everything but the
         * standard shuffle command, so shuffle only changes through [SET_SHUFFLE_COMMAND].
         */
        @OptIn(UnstableApi::class)
        internal val NEZH_PLAYER_COMMANDS: Player.Commands =
            MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_SET_SHUFFLE_MODE)
                .build()

        @OptIn(UnstableApi::class)
        private fun externalPlayerCommands(): Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            )
            .build()
    }
}

/**
 * The player as the session shows it to every controller (Nezh's UI, the notification, external
 * controllers). Moving items is refused here: moves go through MOVE_ENTRY, which checks them. Media3
 * has no separate command to forbid moves (they share COMMAND_CHANGE_MEDIA_ITEMS with adding and
 * removing), so everything else passes through unchanged. Nezh moves items on the ExoPlayer itself.
 */
private class SessionPlayer(player: Player) : ForwardingPlayer(player) {
    override fun moveMediaItem(currentIndex: Int, newIndex: Int) = refuse()
    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) = refuse()

    private fun refuse() {
        Log.w("PlaybackService", "Standard move refused: queue moves go through MOVE_ENTRY")
    }
}

/** Asks the session to move entry [entryId] to right after [afterEntryId] (null: after the current entry). */
internal fun MediaController.requestMove(entryId: String, afterEntryId: String?, expectShuffle: Boolean): ListenableFuture<SessionResult> =
    sendCustomCommand(
        PlaybackService.MOVE_ENTRY_COMMAND,
        Bundle().apply {
            putString(PlaybackService.EXTRA_COMMAND_ENTRY_ID, entryId)
            if (afterEntryId != null) putString(PlaybackService.EXTRA_AFTER_ENTRY_ID, afterEntryId)
            putBoolean(PlaybackService.EXTRA_EXPECT_SHUFFLE, expectShuffle)
        },
    )

/** Asks the session to insert [item] to play next ([playNext]) or at the end of the queue. */
@OptIn(UnstableApi::class) // MediaItem.toBundle
internal fun MediaController.requestInsert(item: MediaItem, playNext: Boolean): ListenableFuture<SessionResult> =
    sendCustomCommand(
        if (playNext) PlaybackService.PLAY_NEXT_COMMAND else PlaybackService.ADD_TO_QUEUE_COMMAND,
        Bundle().apply { putBundle(PlaybackService.EXTRA_ITEM, item.toBundle()) },
    )

/** Asks the session to remove the entries [entryIds]; [keepCurrent]: never the current one. */
internal fun MediaController.requestRemove(entryIds: List<String>, keepCurrent: Boolean = true): ListenableFuture<SessionResult> =
    sendCustomCommand(
        PlaybackService.REMOVE_ENTRIES_COMMAND,
        Bundle().apply {
            putStringArray(PlaybackService.EXTRA_ENTRY_IDS, entryIds.toTypedArray())
            putBoolean(PlaybackService.EXTRA_KEEP_CURRENT, keepCurrent)
        },
    )

/** Asks the session to move each entry of [relocations] (entry id → document URI) to that file of the same track. */
internal fun MediaController.requestRelocate(relocations: Map<String, String>): ListenableFuture<SessionResult> =
    sendCustomCommand(
        PlaybackService.RELOCATE_ENTRIES_COMMAND,
        Bundle().apply {
            putStringArray(PlaybackService.EXTRA_ENTRY_IDS, relocations.keys.toTypedArray())
            putStringArray(PlaybackService.EXTRA_URIS, relocations.values.toTypedArray())
        },
    )

/** Asks the session to remove every entry after the current one, if it still is [expectCurrent]. */
internal fun MediaController.requestClearUpcoming(expectCurrent: String?): ListenableFuture<SessionResult> =
    sendCustomCommand(
        PlaybackService.CLEAR_UPCOMING_COMMAND,
        Bundle().apply { if (expectCurrent != null) putString(PlaybackService.EXTRA_EXPECT_CURRENT, expectCurrent) },
    )

/** Asks the session to play the entry [entryId]. */
internal fun MediaController.requestPlayEntry(entryId: String): ListenableFuture<SessionResult> =
    sendCustomCommand(PlaybackService.PLAY_ENTRY_COMMAND, Bundle().apply { putString(PlaybackService.EXTRA_COMMAND_ENTRY_ID, entryId) })

/** Asks the session to turn shuffle on or off: the only way for Nezh's controllers (see PlaybackService). */
internal fun MediaController.requestShuffle(enabled: Boolean): ListenableFuture<SessionResult> =
    sendCustomCommand(
        PlaybackService.SET_SHUFFLE_COMMAND,
        Bundle().apply { putBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, enabled) },
    )

/** A classified error, as sent to Nezh's UI. */
data class PlaybackErrorReport(
    val kind: PlaybackErrorKind,
    val title: String,
    /** Where it failed: reading the file, the container, the decoder... */
    val stage: PlaybackErrorStage = PlaybackErrorStage.OTHER,
    /** Media3 error code name, e.g. ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED (diagnostics). */
    val code: String = "",
    /** Queue item the error is about; the UI drops the message once another item is current. */
    val mediaId: String = "",
) {
    fun toBundle(): Bundle = Bundle().apply {
        putString(PlaybackService.EXTRA_KIND, kind.name)
        putString(PlaybackService.EXTRA_TITLE, title)
        putString(PlaybackService.EXTRA_STAGE, stage.name)
        putString(PlaybackService.EXTRA_CODE, code)
        putString(PlaybackService.EXTRA_MEDIA_ID, mediaId)
    }

    companion object {
        fun fromBundle(bundle: Bundle): PlaybackErrorReport? {
            val kindName = bundle.getString(PlaybackService.EXTRA_KIND) ?: return null
            val kind = PlaybackErrorKind.entries.firstOrNull { it.name == kindName } ?: return null
            val stage = PlaybackErrorStage.entries.firstOrNull { it.name == bundle.getString(PlaybackService.EXTRA_STAGE) }
                ?: PlaybackErrorStage.OTHER
            return PlaybackErrorReport(
                kind,
                bundle.getString(PlaybackService.EXTRA_TITLE).orEmpty(),
                stage,
                bundle.getString(PlaybackService.EXTRA_CODE).orEmpty(),
                bundle.getString(PlaybackService.EXTRA_MEDIA_ID).orEmpty(),
            )
        }
    }
}
