package com.nezhlabs.nezh.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.QueueFilter
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.resolveTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException
import kotlin.random.Random
import java.util.concurrent.ExecutionException

/**
 * One queue entry. [id] is the track (shared by duplicates); [entryId] is this entry, unique in the
 * queue. [entryId] is null only for items the service has not confirmed yet, and in previews.
 */
data class QueueItem(val id: String, val title: String, val artworkUri: String? = null, val entryId: String? = null)

/**
 * Read-only view of the queue for the UI. Backed by an immutable player [Timeline] snapshot, so a
 * playlist change costs O(1) instead of copying every item (6 full copies of a 10,000-item queue,
 * 29–81 ms each on the main thread, were measured per track tap). Items are created on demand,
 * for the rows actually shown. Equality is by snapshot: each playlist change is a new snapshot.
 *
 * While moves are pending (PlayerConnection), the snapshot shows the order they will give
 * ([shownOrder]) on top of the player's own: row indices are then positions in that order, and
 * [queueIndex] gives the player's index of a row. The player remains the only source of the queue.
 */
class QueueSnapshot private constructor(
    private val timeline: Timeline?,
    private val items: List<QueueItem>?,
    /** True when the player plays this queue in shuffle order. */
    val shuffled: Boolean = false,
    /**
     * The order shown while moves are pending, or null for the player's own: queue indices in the
     * order shown. With shuffle it is the play order (rows stay queue indices); without, the row order.
     */
    private val shownOrder: IntArray? = null,
) {
    val size: Int = timeline?.windowCount ?: items!!.size

    /**
     * Queue indices in the order they play: the queue order, or the shuffle order when [shuffled]
     * (as the session publishes it). Computed once per snapshot, on first use.
     */
    val playOrder: IntArray by lazy {
        if (shuffled && shownOrder != null) return@lazy shownOrder
        val t = timeline
        if (!shuffled || t == null || t.isEmpty) return@lazy IntArray(size) { it }
        val order = IntArray(size)
        var i = t.getFirstWindowIndex(true)
        var n = 0
        while (i != C.INDEX_UNSET && n < size) {
            order[n++] = i
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        if (n == size) order else IntArray(size) { it } // defensive: never lose an entry
    }

    fun isEmpty(): Boolean = size == 0
    fun isNotEmpty(): Boolean = size > 0

    /** The player's queue index of row [index]: different only while a move is pending without shuffle. */
    fun queueIndex(index: Int): Int = if (!shuffled && shownOrder != null) shownOrder[index] else index

    operator fun get(index: Int): QueueItem {
        val queueIndex = queueIndex(index)
        items?.let { return it[queueIndex] }
        val item = timeline!!.getWindow(queueIndex, Timeline.Window()).mediaItem
        return QueueItem(
            id = item.mediaId,
            title = item.displayTitle().orEmpty(),
            artworkUri = item.mediaMetadata.artworkUri?.toString(),
            entryId = item.entryId(),
        )
    }

    /** Entry id of the player's queue index [queueIndex]. */
    internal fun entryIdAt(queueIndex: Int): String? =
        items?.get(queueIndex)?.entryId ?: timeline?.getWindow(queueIndex, Timeline.Window())?.mediaItem?.entryId()

    /** Queue indices in the order shown: the play order with shuffle, the row order without. */
    internal fun shownOrder(): IntArray = if (shuffled) playOrder else IntArray(size) { queueIndex(it) }

    /** This queue shown in [order] (as [shownOrder] returns it). */
    internal fun withShownOrder(order: IntArray): QueueSnapshot = QueueSnapshot(timeline, items, shuffled, order)

    companion object {
        val EMPTY = QueueSnapshot(null, emptyList())
        internal fun of(timeline: Timeline, shuffled: Boolean = false) = QueueSnapshot(timeline, null, shuffled)
        /** For previews and tests. */
        fun of(items: List<QueueItem>) = QueueSnapshot(null, items)
    }
}

enum class ConnectionStatus { CONNECTING, CONNECTED, UNAVAILABLE }

data class PlaybackUiState(
    val connection: ConnectionStatus = ConnectionStatus.CONNECTING,
    val queue: QueueSnapshot = QueueSnapshot.EMPTY,
    /** Index of the current item in [queue], or -1 when the queue is empty. */
    val currentIndex: Int = -1,
    val currentMediaId: String? = null,
    val currentTitle: String? = null,
    val currentArtist: String? = null,
    val currentAlbum: String? = null,
    val showPlayButton: Boolean = true,
    /** Shuffle is on: the queue plays in [QueueSnapshot.playOrder]. */
    val shuffleEnabled: Boolean = false,
    /** Player.REPEAT_MODE_OFF, _ALL or _ONE. */
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    /**
     * "Next" can go somewhere: the player's own COMMAND_SEEK_TO_NEXT availability, which follows its
     * queue, shuffle order and repeat mode (repeat all wraps around; repeat one does not count).
     */
    val canSkipToNext: Boolean = false,
    /**
     * There is a previous track to go to: the player's COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
     * availability (play order, shuffle and repeat as for [canSkipToNext]).
     */
    val canSkipToPreviousTrack: Boolean = false,
    /** Files skipped because they could not be played, since the last user action. */
    val skippedCount: Int = 0,
    /** Title of the most recently skipped file, when [skippedCount] > 0. */
    val lastSkippedTitle: String? = null,
    /** Why the most recently skipped file could not be played (stage and Media3 code). */
    val lastSkipped: PlaybackErrorReport? = null,
    /** The error that stopped playback, until the user acts or playback resumes. */
    val error: PlaybackErrorReport? = null,
    /**
     * D8 (P-D8-2): a cast session ended by itself while the receiver played; it may play on for a
     * while. Until the user acts, as the other messages.
     */
    val castReceiverMayPlayOn: Boolean = false,
    /**
     * Changes each time the service refuses a queue edit because the queue changed meanwhile
     * (the opSeq of that edit; 0: none yet). The UI tells the user once per value.
     */
    val refusedEdit: Long = 0,
    /** The sleep timer as the service has it; null when there is none. */
    val sleepTimer: SleepTimer? = null,
) {
    /**
     * A shuffle change is on its way: [shuffleEnabled] already shows the mode asked for, [queue] is
     * still in the order of the other one. Reordering waits until they agree.
     */
    val shuffleChanging: Boolean get() = queue.shuffled != shuffleEnabled
}

/**
 * The player's last state as a [PlayerConnection] saw it, kept in memory for the next connection
 * of the same process (an Activity recreated by a rotation): that one shows it, as
 * [ConnectionStatus.CONNECTING], until its own controller connects. Only a connection writes it,
 * and only with the player's real state. Never persisted; main thread only.
 */
class LastPlaybackState {
    internal var value: PlaybackUiState? = null

    /** Nothing will show it any more: it no longer holds the queue's data. */
    fun forget() {
        value = null
    }
}

/**
 * What a new connection shows before it connects: [last], marked as not connected. Messages about
 * past events are not carried over: the service is asked for its current error once connected, and
 * a refused edit was already told.
 */
internal fun provisionalState(last: PlaybackUiState?): PlaybackUiState =
    last?.copy(
        connection = ConnectionStatus.CONNECTING,
        skippedCount = 0,
        lastSkippedTitle = null,
        lastSkipped = null,
        error = null,
        castReceiverMayPlayOn = false,
        refusedEdit = 0,
    ) ?: PlaybackUiState()

/**
 * Connects the UI to [PlaybackService] through a [MediaController] and exposes the player state.
 *
 * Must be used from the main thread. Call [connect] in `onStart` and [disconnect] in `onStop`.
 * A connection that completes after [disconnect] is released and never used; if the service
 * disconnects on its own, the controller is dropped and [PlaybackUiState.connection] becomes
 * [ConnectionStatus.UNAVAILABLE] until [connect] is called again.
 *
 * Until it connects, it shows the [last] state another connection saw ([provisionalState]); every
 * command is ignored until then, as it always was without a controller.
 */
class PlayerConnection(context: Context, private val last: LastPlaybackState = LastPlaybackState()) {

    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(provisionalState(last.value))
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    /** Non-null while connecting or connected. Identifies the connection we own. */
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    /** Latest "play these tracks" request made while not connected (B4). */
    private var pendingPlay: PlayRequest? = null
    // Count + last title only: copying a growing list on every skip was O(n²) (UI jank measured
    // with a queue of thousands of broken files).
    private var skippedCount = 0
    private var lastSkippedTitle: String? = null
    private var lastSkipped: PlaybackErrorReport? = null
    private var error: PlaybackErrorReport? = null
    private var castReceiverMayPlayOn = false
    private var cachedQueue: QueueSnapshot = QueueSnapshot.EMPTY
    /** When the user last asked to play tracks, until playback starts (performance log only). */
    private var playRequestedAt = 0L

    // Queue command channel (see send).
    /** Sequence number of the last request; one more for each queue command or replacement. */
    private var lastOpSeq = 0L
    /** Queue commands not sent yet, oldest first. */
    private val outbox = ArrayDeque<QueueCommand>()
    /** Queue replacements still being built on a background thread; commands wait for them. */
    private var replacementsBuilding = 0
    /** The latest replacement asked for: an older one that finishes building later is dropped. */
    private var latestReplacement = 0L
    /** Shuffle as last asked for, shown until the player shows it (see requestShuffle). */
    private var requestedShuffle: RequestedShuffle? = null

    /** Shuffle as the user sees it: with a change on its way, the mode it will give. */
    private fun shownShuffle(c: Player): Boolean = requestedShuffle?.enabled ?: c.shuffleModeEnabled
    /** Moves sent and not yet in the player's queue; the queue shown applies them (see moveEntry). */
    private val pendingMoves = PendingMoves()
    /** The queue published to the UI: [cachedQueue], with the pending moves applied. */
    private var shownQueue: QueueSnapshot = QueueSnapshot.EMPTY
    /** [shownQueue] must be computed again: [cachedQueue] or the pending moves changed. */
    private var shownQueueOutdated = false
    /** See [PlaybackUiState.refusedEdit]. */
    private var refusedEdit = 0L
    /** The service's sleep timer, as it last told it (see [requestSleepTimer]); until then, the one last seen. */
    private var sleepTimer: SleepTimer? = _state.value.sleepTimer
    /** The service told a change after this connection asked for the timer: the answer is older. */
    private var sleepTimerToldSinceAsked = false

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            // A new queue snapshot is only needed when the playlist changed (B7).
            // The play order shown also changes when shuffle is turned on or off.
            val queueChanged = events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
            if (player.isPlaying) error = null
            // A stop message is about one item: once another item is current, it no longer applies
            // (e.g. "next" from Bluetooth or the lock screen). Matched by id, not by the event
            // alone: the message and the transition to its own item can arrive in either order.
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) && error?.mediaId != player.currentMediaItem?.mediaId) {
                error = null
            }
            if (player.isPlaying && playRequestedAt != 0L) {
                Log.i(PERF_TAG, "playStart afterMs=${SystemClock.elapsedRealtime() - playRequestedAt}")
                playRequestedAt = 0L
            }
            // A shuffle request whose result arrived first: this update shows its outcome.
            if (requestedShuffle?.answered == true) requestedShuffle = null
            // Accepted moves are now in the player's queue.
            if (queueChanged) pendingMoves.playerUpdated()
            publishState(rebuildQueue = queueChanged)
            flushOutbox()
        }
    }

    private val sessionListener = object : MediaController.Listener {
        override fun onCustomCommand(
            controller: MediaController,
            command: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            // Events can arrive before the future completes (B3): accept them for the connection
            // we own, whether or not onControllerReady has run yet.
            if (controllerFuture == null) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_SESSION_DISCONNECTED))
            }
            when (command.customAction) {
                PlaybackService.ACTION_ITEM_SKIPPED -> {
                    skippedCount++
                    lastSkippedTitle = args.getString(PlaybackService.EXTRA_TITLE).orEmpty()
                    lastSkipped = PlaybackErrorReport.fromBundle(args)
                }
                PlaybackService.ACTION_PLAYBACK_STOPPED -> {
                    error = PlaybackErrorReport.fromBundle(args)
                }
                PlaybackService.ACTION_CAST_RECEIVER_MAY_PLAY_ON -> {
                    castReceiverMayPlayOn = true
                }
                PlaybackService.ACTION_SLEEP_TIMER_CHANGED -> {
                    sleepTimer = sleepTimerOf(args)
                    sleepTimerToldSinceAsked = true
                }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            publishState(rebuildQueue = false)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onDisconnected(controller: MediaController) {
            // Our own disconnect() clears controllerFuture first; anything else is unexpected.
            if (controllerFuture == null) return
            Log.w(TAG, "Playback service disconnected")
            this@PlayerConnection.controller?.removeListener(playerListener)
            this@PlayerConnection.controller = null
            dropQueueCommands()
            controllerFuture?.let(MediaController::releaseFuture)
            controllerFuture = null
            _state.update { it.copy(connection = ConnectionStatus.UNAVAILABLE) }
        }
    }

    fun connect() {
        if (controllerFuture != null) return
        _state.update { it.copy(connection = ConnectionStatus.CONNECTING) }
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token)
            .setListener(sessionListener)
            .buildAsync()
        controllerFuture = future
        future.addListener({ onControllerReady(future) }, ContextCompat.getMainExecutor(appContext))
    }

    fun disconnect() {
        val future = controllerFuture ?: return
        controllerFuture = null
        controller?.removeListener(playerListener)
        controller = null
        dropQueueCommands()
        // Releases the controller, or cancels/releases it if the connection is still pending.
        MediaController.releaseFuture(future)
        _state.update { it.copy(connection = ConnectionStatus.CONNECTING) }
    }

    private fun onControllerReady(future: ListenableFuture<MediaController>) {
        // Disconnected (or reconnected) while this connection was pending: releaseFuture owns it.
        if (controllerFuture !== future) return
        val connected = try {
            future.get()
        } catch (e: ExecutionException) {
            Log.e(TAG, "Could not connect to the playback service", e)
            controllerFuture = null
            _state.update { it.copy(connection = ConnectionStatus.UNAVAILABLE) }
            return
        } catch (e: CancellationException) {
            Log.w(TAG, "Connection to the playback service was cancelled")
            controllerFuture = null
            _state.update { it.copy(connection = ConnectionStatus.UNAVAILABLE) }
            return
        }
        controller = connected
        connected.addListener(playerListener)
        pendingPlay?.let { request ->
            pendingPlay = null
            startPlayback(connected, request)
        }
        publishState(rebuildQueue = true)
        requestCurrentError(connected)
        requestSleepTimer(connected)
    }

    /**
     * A connecting UI asks for the sleep timer once; from then on the service tells every change.
     * A change told before the answer arrives is newer than the answer, which is then ignored.
     */
    private fun requestSleepTimer(connected: MediaController) {
        sleepTimerToldSinceAsked = false
        val result = connected.sendCustomCommand(PlaybackService.GET_SLEEP_TIMER_COMMAND, Bundle.EMPTY)
        result.addListener({
            if (controller !== connected || sleepTimerToldSinceAsked) return@addListener
            val sessionResult = try {
                result.get()
            } catch (e: ExecutionException) {
                Log.w(TAG, "Could not read the sleep timer", e)
                return@addListener
            } catch (e: CancellationException) {
                return@addListener
            }
            if (sessionResult.resultCode != SessionResult.RESULT_SUCCESS) return@addListener
            sleepTimer = sleepTimerOf(sessionResult.extras)
            publishState(rebuildQueue = false)
        }, ContextCompat.getMainExecutor(appContext))
    }

    /**
     * Sets the sleep timer to [choice], replacing the one there is, or switches it off (null). It
     * shows once the service tells it ([PlaybackUiState.sleepTimer]). Ignored while not connected.
     */
    fun setSleepTimer(choice: SleepTimerChoice?) {
        val c = controller ?: return
        val result = c.sendCustomCommand(PlaybackService.SET_SLEEP_TIMER_COMMAND, choice.toBundle())
        result.addListener({
            val code = try {
                result.get().resultCode
            } catch (e: ExecutionException) {
                SessionError.ERROR_UNKNOWN
            } catch (e: CancellationException) {
                return@addListener
            }
            if (code != SessionResult.RESULT_SUCCESS) Log.w(TAG, "Sleep timer not set: $code")
        }, ContextCompat.getMainExecutor(appContext))
    }

    /** Reconnecting UIs learn about an error that happened while they were away. */
    private fun requestCurrentError(connected: MediaController) {
        val result = connected.sendCustomCommand(PlaybackService.GET_ERROR_COMMAND, Bundle.EMPTY)
        result.addListener({
            if (controller !== connected) return@addListener
            val sessionResult = try {
                result.get()
            } catch (e: ExecutionException) {
                Log.w(TAG, "Could not read the playback error state", e)
                return@addListener
            } catch (e: CancellationException) {
                return@addListener
            }
            // The service only returns a report while playback is stopped by one: a player error,
            // or a file that cannot sound (no player error, the player is paused).
            val report = if (sessionResult.resultCode == SessionResult.RESULT_SUCCESS) {
                PlaybackErrorReport.fromBundle(sessionResult.extras)
            } else null
            if (report != null) {
                error = report
                publishState(rebuildQueue = false)
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    /**
     * Replaces the queue with [tracks] and starts playing at [startIndex]. Call from the main
     * thread; the MediaItems are built on a background thread (193 ms for 10,000 tracks measured
     * on the main thread before), and the controller is used back on the main thread.
     */
    suspend fun playTracks(tracks: List<Track>, startIndex: Int) = play(tracks, startIndex, shuffle = false)

    /**
     * "Aleatorio": replaces the queue with [tracks] (the whole library), starts at a random track and
     * turns shuffle on. The order is the player's shuffle order ([NezhShuffleOrder]), which starts
     * with that track, so every other track follows once. Does nothing for an empty list.
     */
    suspend fun shuffleAll(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        play(tracks, Random.nextInt(tracks.size), shuffle = true)
    }

    private suspend fun play(tracks: List<Track>, startIndex: Int, shuffle: Boolean) {
        if (startIndex !in tracks.indices) return
        val replacement = ++lastOpSeq
        latestReplacement = replacement
        val start = SystemClock.elapsedRealtime()
        playRequestedAt = start
        // Queue commands asked for meanwhile wait (flushOutbox): they are meant for this new queue.
        replacementsBuilding++
        var replaced = false
        try {
            val items = withContext(Dispatchers.Default) { tracks.map { it.toMediaItem() } }
            Log.i(PERF_TAG, "playTracks items=${items.size} buildMs=${SystemClock.elapsedRealtime() - start} (background)")
            if (replacement != latestReplacement) return // a newer queue was asked for while this one was built
            val request = PlayRequest(items, startIndex, shuffle)
            val c = controller ?: run {
                pendingPlay = request
                return
            }
            startPlayback(c, request)
            replaced = true
        } finally {
            replacementsBuilding--
            // Replaced: waiting commands go once the service confirms the new queue (onEvents).
            // Otherwise (newer queue, cancelled, not connected) nothing more will release them.
            if (!replaced) flushOutbox()
        }
    }

    private fun startPlayback(c: MediaController, request: PlayRequest) {
        clearMessages()
        val start = SystemClock.elapsedRealtime()
        c.setMediaItems(request.items, request.startIndex, C.TIME_UNSET)
        c.prepare()
        c.play()
        Log.i(PERF_TAG, "setMediaItems items=${request.items.size} mainMs=${SystemClock.elapsedRealtime() - start}")
        // Sent once the service has confirmed the new queue (flushOutbox), so it applies to it: the
        // order then starts from the current track, the start track (ShuffleFromCurrentTrack).
        if (request.shuffle) requestShuffle(true)
    }

    /** A queue to play: replaces the current one, starting at [startIndex]; [shuffle] turns shuffle on. */
    private class PlayRequest(val items: List<MediaItem>, val startIndex: Int, val shuffle: Boolean)

    @OptIn(UnstableApi::class)
    fun playPause() {
        val c = controller ?: return
        clearMessages()
        // Also prepares an idle player (e.g. retry after an error) and restarts an ended one.
        Util.handlePlayPauseButtonAction(c)
    }

    fun next() = userSeek { it.seekToNext() }

    fun previous() = userSeek { it.seekToPrevious() }

    /**
     * The next track in the player's play order (shuffle and repeat as the player applies them),
     * never a restart of the current one. Does nothing when there is none: the check is made on the
     * controller's state at the time of the call, not on a published [PlaybackUiState].
     */
    fun nextTrack() = userSeek { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }

    /** The previous track in the player's play order; nothing when there is none (see [nextTrack]). */
    fun previousTrack() = userSeek { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() }

    /** Entry id of the queue entry playing now, as the controller has it (null: none, or not confirmed). */
    fun currentEntryId(): String? = controller?.currentMediaItem?.entryId()

    /**
     * Seeks to [positionMs] only while queue entry [entryId] is still the current one; false (and
     * no seek) once another entry plays. Keeps a seek that was meant for one track off the next.
     * The play/pause state is not touched.
     */
    fun seekWithinEntry(entryId: String, positionMs: Long): Boolean {
        val c = controller ?: return false
        if (c.currentMediaItem?.entryId() != entryId) return false
        c.seekTo(positionMs.coerceAtLeast(0))
        return true
    }

    /**
     * Plays row [index] of the queue shown: the entry the user sees there, named by its entry id,
     * so a queue that changed meanwhile never plays another one (the service refuses instead, and
     * [PlaybackUiState.refusedEdit] changes).
     */
    fun playAt(index: Int) {
        if (controller == null || index !in 0 until shownQueue.size) return
        val entryId = shownQueue[index].entryId ?: return // not confirmed by the service yet
        clearMessages()
        val opSeq = ++lastOpSeq
        send(opSeq, { it.requestPlayEntry(entryId) }) { result -> noteRefusal(opSeq, result) }
    }

    /**
     * Adds [track] at the end of the queue without touching what is playing: the current item,
     * its position and the order of the queued items are kept, and duplicates are allowed. With
     * shuffle it plays at a random place after the current track.
     *
     * With no active queue (empty, or finished), the track starts playing, as choosing music in
     * Nezh always does when nothing is queued. Returns false if the service is not connected.
     */
    fun addToQueue(track: Track): Boolean = insert(track, playNext = false)

    /**
     * Plays [track] next: right after the current track, or after the tracks already chosen to play
     * next while they are still to come, so several choices play in the order they were made. With
     * shuffle, also next in the shuffle order. Otherwise as [addToQueue].
     */
    fun playNext(track: Track): Boolean = insert(track, playNext = true)

    /** Sent through the queue command channel: never waits for the UI, and keeps request order. */
    private fun insert(track: Track, playNext: Boolean): Boolean {
        if (controller == null) return false
        val item = track.toMediaItem()
        val opSeq = ++lastOpSeq
        send(opSeq, { it.requestInsert(item, playNext) }) { result -> noteRefusal(opSeq, result) }
        return true
    }

    /**
     * Queue edits from the UI. Each one names the [QueueSnapshot] the user was looking at and is
     * ignored if the playlist changed since, so a stale index never touches the wrong item. The
     * service receives entry ids and checks them against the queue as it is when the edit runs. The
     * current item is never removed or moved, and nothing else can become current, so playback is
     * never interrupted, restarted or moved by these edits.
     */
    fun removeFromQueue(snapshot: QueueSnapshot, index: Int): Boolean {
        val c = editableController(snapshot) ?: return false
        if (index !in 0 until snapshot.size || snapshot.queueIndex(index) == c.currentMediaItemIndex) return false
        val entryId = snapshot[index].entryId ?: return false
        val opSeq = ++lastOpSeq
        send(opSeq, { it.requestRemove(listOf(entryId)) }) { result -> noteRefusal(opSeq, result) }
        return true
    }

    /** The service refused edit [opSeq] because the queue changed: the user is told once. */
    private fun noteRefusal(opSeq: Long, result: SessionResult) {
        if (result.resultCode != SessionError.ERROR_INVALID_STATE) return
        refusedEdit = opSeq
        publishState(rebuildQueue = false)
    }

    /**
     * Moves the upcoming entry shown at position [from] to position [to] of [snapshot], positions in
     * the order shown ([QueueSnapshot.shownOrder]): the queue order, or with shuffle the play order.
     * Sent as a move of that entry to right after the one that will precede it. Refused while a
     * shuffle change is on its way ([PlaybackUiState.shuffleChanging]): the positions were taken in
     * the order being replaced.
     */
    fun moveInQueue(snapshot: QueueSnapshot, from: Int, to: Int): Boolean {
        val c = editableController(snapshot) ?: return false
        if (snapshot.shuffled != shownShuffle(c)) return false
        val order = snapshot.shownOrder()
        val current = order.indexOf(c.currentMediaItemIndex)
        val after = dropAfter(order.size, current, from, to) ?: return false
        val entryId = snapshot.entryIdAt(order[from]) ?: return false
        val afterEntryId = if (after == current) null else snapshot.entryIdAt(order[after]) ?: return false
        return move(entryId, afterEntryId, snapshot.shuffled)
    }

    /**
     * Moves the upcoming entry [entryId] to right after the entry [afterEntryId] (null: right after
     * the current entry), in the order that plays: the queue order, or with shuffle the shuffle order
     * (the queue order then stays as it is). The queue shown reflects it at once; the service checks
     * it against the queue as it is when it runs, and if it refuses, the move is undone in the queue
     * shown and [PlaybackUiState.refusedEdit] changes. Later moves are not affected. Returns false if
     * not connected.
     */
    fun moveEntry(entryId: String, afterEntryId: String?): Boolean {
        val c = controller ?: return false
        // The order the user sees: with a shuffle change pending, the one it will give.
        return move(entryId, afterEntryId, shuffled = shownShuffle(c))
    }

    /** [moveEntry] in the play order of shuffle mode [shuffled], which the service checks. */
    private fun move(entryId: String, afterEntryId: String?, shuffled: Boolean): Boolean {
        val opSeq = ++lastOpSeq
        pendingMoves.add(opSeq, entryId, afterEntryId, shuffled)
        shownQueueOutdated = true
        publishState(rebuildQueue = false)
        send(opSeq, { it.requestMove(entryId, afterEntryId, expectShuffle = shuffled) }) { result ->
            if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                pendingMoves.accepted(opSeq, changed = result.extras.getBoolean(PlaybackService.EXTRA_CHANGED, true))
            } else if (pendingMoves.refused(opSeq)) {
                noteRefusal(opSeq, result)
            }
            shownQueueOutdated = true
            publishState(rebuildQueue = false)
        }
        return true
    }

    /**
     * Removes every item after the current one in the order that plays; the current item keeps
     * playing. Refused by the service if another item became current meanwhile.
     */
    fun clearUpcoming(snapshot: QueueSnapshot): Boolean {
        val c = editableController(snapshot) ?: return false
        val order = snapshot.playOrder
        val at = order.indexOf(c.currentMediaItemIndex)
        if (at < 0 || at + 1 >= order.size) return false // nothing to clear
        val current = c.currentMediaItem?.entryId() ?: return false
        val opSeq = ++lastOpSeq
        send(opSeq, { it.requestClearUpcoming(expectCurrent = current) }) { result -> noteRefusal(opSeq, result) }
        return true
    }

    /** Playback position of the current track, in ms (0 if nothing is loaded). */
    fun positionMs(): Long = controller?.currentPosition ?: 0L

    /** Duration of the current track in ms, or 0 while unknown. */
    fun durationMs(): Long = controller?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L

    fun seekTo(positionMs: Long) {
        val c = controller ?: return
        clearMessages()
        c.seekTo(positionMs.coerceAtLeast(0))
    }

    /** The document being played (its URI travels in the request metadata), for lyrics and info. */
    fun currentDocumentUri(): android.net.Uri? = controller?.currentMediaItem?.requestMetadata?.mediaUri

    /** Format of the audio stream the player is actually playing, as reported by the player. */
    fun currentAudioFormat(): androidx.media3.common.Format? {
        val c = controller ?: return null
        val group = c.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
        val track = (0 until group.length).firstOrNull { group.isTrackSelected(it) } ?: return null
        return group.getTrackFormat(track)
    }

    /** Turns shuffle on or off. The current track keeps playing at its position. */
    fun toggleShuffle() {
        val c = controller ?: return
        requestShuffle(!shownShuffle(c))
    }

    /**
     * Shuffle changes only through the queue command channel. The controller does not apply custom
     * commands locally, so the UI shows the requested state until the player shows the outcome; a
     * second tap meanwhile toggles what the user sees, not the player's older state.
     */
    private fun requestShuffle(enabled: Boolean) {
        val requested = RequestedShuffle(++lastOpSeq, enabled)
        requestedShuffle = requested
        publishState(rebuildQueue = false)
        send(requested.opSeq, { it.requestShuffle(enabled) }) { result ->
            if (requestedShuffle !== requested) return@send // a later request replaced it
            // The player may already show it (its update arrived first), or will in its next update.
            val succeeded = result.resultCode == SessionResult.RESULT_SUCCESS
            if (succeeded && controller?.shuffleModeEnabled != enabled) requested.answered = true else requestedShuffle = null
            publishState(rebuildQueue = false)
        }
    }

    /**
     * Queue command channel. Commands that change the queue or its order are custom session
     * commands: the service runs them one after another on the player thread, in the order sent.
     * They are sent from here in the order asked for, but only when the queue the controller shows
     * is the service's: not while a replacement is still being built, nor while the controller shows
     * items the service has not confirmed (they have no entry id yet). Standard and custom commands
     * take different paths in Media3, so a command never overtakes the queue it is meant for.
     * [opSeq] comes from [lastOpSeq]; [onResult] runs on the main thread, after the result arrived
     * (a failure to deliver the command is an ERROR_UNKNOWN result).
     */
    private fun send(
        opSeq: Long,
        dispatch: (MediaController) -> ListenableFuture<SessionResult>,
        onResult: (SessionResult) -> Unit,
    ) {
        outbox.addLast(QueueCommand(opSeq, dispatch, onResult))
        flushOutbox()
    }

    private fun flushOutbox() {
        val c = controller ?: return
        while (outbox.isNotEmpty() && replacementsBuilding == 0 && c.showsConfirmedQueue()) {
            val command = outbox.removeFirst()
            val result = command.dispatch(c)
            result.addListener({
                if (controller === c) command.onResult(result.sessionResult(command.opSeq))
            }, ContextCompat.getMainExecutor(appContext))
        }
    }

    /** Commands not sent when the connection ends are dropped: they were meant for that session. */
    private fun dropQueueCommands() {
        outbox.clear()
        requestedShuffle = null
        pendingMoves.clear()
        shownQueueOutdated = true
    }

    private fun ListenableFuture<SessionResult>.sessionResult(opSeq: Long): SessionResult {
        val result = try {
            get()
        } catch (e: ExecutionException) {
            Log.w(TAG, "Queue command $opSeq failed", e)
            SessionResult(SessionError.ERROR_UNKNOWN)
        } catch (e: CancellationException) {
            SessionResult(SessionError.ERROR_UNKNOWN)
        }
        if (result.resultCode != SessionResult.RESULT_SUCCESS) Log.w(TAG, "Queue command $opSeq refused: ${result.resultCode}")
        return result
    }

    /** A queue command waiting to be sent; [opSeq] orders and identifies it. */
    private class QueueCommand(
        val opSeq: Long,
        val dispatch: (MediaController) -> ListenableFuture<SessionResult>,
        val onResult: (SessionResult) -> Unit,
    )

    /** Shuffle asked for by [opSeq]; [answered] once its result arrived. */
    private class RequestedShuffle(val opSeq: Long, val enabled: Boolean) {
        var answered = false
    }

    /** Repeat off → repeat the whole queue → repeat the current track → off. */
    fun cycleRepeatMode() {
        val c = controller ?: return
        c.repeatMode = nextRepeatMode(c.repeatMode)
    }

    private fun editableController(snapshot: QueueSnapshot): MediaController? {
        val c = controller ?: return null
        if (snapshot !== shownQueue || c.mediaItemCount != snapshot.size) return null
        return c
    }

    /**
     * Handles the queued items [filter] no longer allows (their folder was removed from the library):
     * an item whose track is still in the library through another folder moves to that file (same
     * entry, same place); the others leave the queue.
     */
    fun removeItemsNotAllowed(filter: QueueFilter) {
        if (controller == null) return
        val opSeq = ++lastOpSeq
        // The entries are picked when the command is sent (flushOutbox): from the queue the service
        // confirmed, never from a queue still on its way. The service works by entry id, so an
        // insertion or a move meanwhile cannot make it touch another entry. The current entry goes
        // too if the library no longer has it anywhere.
        send(opSeq, { c ->
            val startMs = SystemClock.elapsedRealtime()
            val relocations = LinkedHashMap<String, String>()
            val removals = ArrayList<String>()
            (0 until c.mediaItemCount).map(c::getMediaItemAt).filterNot { it.isAllowedBy(filter) }.forEach { item ->
                val id = item.entryId() ?: return@forEach
                val uri = filter.relocation(item.mediaId)
                if (uri != null) relocations[id] = uri else removals += id
            }
            Log.i(PERF_TAG, "queuePrune items=${c.mediaItemCount} relocating=${relocations.size} removing=${removals.size} mainMs=${SystemClock.elapsedRealtime() - startMs}")
            // Custom commands run in the order sent: the relocations first, then the removal.
            val relocated = if (relocations.isEmpty()) null else c.requestRelocate(relocations)
            when {
                removals.isNotEmpty() -> c.requestRemove(removals, keepCurrent = false)
                relocated != null -> relocated
                else -> Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
        }) { }
    }

    private inline fun userSeek(action: (MediaController) -> Unit) {
        val c = controller ?: return
        clearMessages()
        action(c)
        if (c.playbackState == Player.STATE_IDLE && c.mediaItemCount > 0) c.prepare()
    }

    private fun clearMessages() {
        if (skippedCount == 0 && error == null && !castReceiverMayPlayOn) return
        skippedCount = 0
        lastSkippedTitle = null
        lastSkipped = null
        error = null
        castReceiverMayPlayOn = false
        publishState(rebuildQueue = false)
    }

    @OptIn(UnstableApi::class)
    private fun publishState(rebuildQueue: Boolean) {
        val c = controller ?: run {
            // Events received before onControllerReady: keep messages, wait for the controller.
            _state.update {
                it.copy(skippedCount = skippedCount, lastSkippedTitle = lastSkippedTitle, lastSkipped = lastSkipped, error = error, castReceiverMayPlayOn = castReceiverMayPlayOn, sleepTimer = sleepTimer)
            }
            return
        }
        val count = c.mediaItemCount
        if (rebuildQueue || cachedQueue.size != count) {
            cachedQueue = QueueSnapshot.of(c.currentTimeline, c.shuffleModeEnabled)
            shownQueueOutdated = true
        }
        if (shownQueueOutdated) {
            shownQueue = withPendingMoves(cachedQueue, c.currentMediaItemIndex)
            shownQueueOutdated = false
        }
        val hasCurrent = count > 0 && c.currentMediaItemIndex in 0 until count
        val metadata = c.mediaMetadata // includes tags read from the file once prepared
        // Tag title when present; the file-name title until the tags are read or if there is none.
        val title = resolveTitle(metadata.title?.toString(), c.currentMediaItem?.displayTitle())
        _state.value = PlaybackUiState(
            connection = ConnectionStatus.CONNECTED,
            queue = shownQueue,
            // Also its row in [shownQueue]: pending moves never change the current entry or the history.
            currentIndex = if (hasCurrent) c.currentMediaItemIndex else -1,
            currentMediaId = if (hasCurrent) c.currentMediaItem?.mediaId else null,
            currentTitle = if (hasCurrent) title else null,
            currentArtist = if (hasCurrent) metadata.artist?.toString() else null,
            currentAlbum = if (hasCurrent) metadata.albumTitle?.toString() else null,
            showPlayButton = Util.shouldShowPlayButton(c),
            shuffleEnabled = shownShuffle(c),
            repeatMode = c.repeatMode,
            canSkipToNext = c.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT),
            canSkipToPreviousTrack = c.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),
            skippedCount = skippedCount,
            lastSkippedTitle = lastSkippedTitle,
            lastSkipped = lastSkipped,
            error = error,
            castReceiverMayPlayOn = castReceiverMayPlayOn,
            refusedEdit = refusedEdit,
            sleepTimer = sleepTimer,
        )
        last.value = _state.value
    }

    /**
     * [queue] as the player shows it, with the pending moves applied: the optimistic view. Only a
     * representation of the moves still on their way; the player's queue is unchanged.
     */
    private fun withPendingMoves(queue: QueueSnapshot, currentIndex: Int): QueueSnapshot {
        if (pendingMoves.isEmpty || queue.isEmpty()) return queue
        val order = queue.shownOrder()
        val current = order.indexOf(currentIndex)
        if (current < 0) return queue
        val shown = pendingMoves.applyTo(order, current, queue.shuffled, queue::entryIdAt)
        return if (shown.contentEquals(order)) queue else queue.withShownOrder(shown)
    }

    internal companion object {
        /** Repeat off → repeat the whole queue → repeat the current track → off. */
        fun nextRepeatMode(mode: Int): Int = when (mode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }

        private const val TAG = "PlayerConnection"
        const val PERF_TAG = "NezhPerf"

        /**
         * False while the controller shows a queue change the service has not confirmed yet: such
         * items have no entry id. A replacement shows every item that way, an append the last one.
         */
        fun Player.showsConfirmedQueue(): Boolean =
            mediaItemCount == 0 ||
                (getMediaItemAt(0).entryId() != null && getMediaItemAt(mediaItemCount - 1).entryId() != null)

        fun MediaItem.isAllowedBy(filter: QueueFilter): Boolean =
            filter.allows(requestMetadata.mediaUri?.let(FolderKey::of))
    }
}
