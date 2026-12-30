package com.nezhlabs.nezh.playback.cast

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.annotation.OptIn
import com.nezhlabs.nezh.library.resolveTitle
import com.nezhlabs.nezh.playback.fileTitle

/** What [RemoteSessionPlayer] shows and where its transport goes: the cast mode controller. */
internal interface RemotePlayback {
    val playbackState: Int
    val playWhenReady: Boolean
    val isPlaying: Boolean
    val isLoading: Boolean
    /** The receiver's position estimate for the current entry. */
    val positionMs: Long
    /** The receiver's duration, or [C.TIME_UNSET]. */
    val durationMs: Long
    val error: PlaybackException?
    /** Whether the loaded media can seek (it is loaded and the receiver reported it). */
    val canSeek: Boolean
    val suspended: Boolean
    /** The receiver's volume as last reported; null: not known yet. */
    val volume: RemoteVolume?

    fun setPlayWhenReady(playWhenReady: Boolean)
    fun prepare()
    fun stopMedia()
    fun seekInCurrent(positionMs: Long)
    /** Moves the model to [index] and loads it from [positionMs]. */
    fun jumpTo(index: Int, positionMs: Long)
    /** The receiver's volume, 0.0–1.0. */
    fun setVolume(level: Double)
    fun setMuted(muted: Boolean)
}

/**
 * The session's player in remote mode (stage6r-b1-design.md §4.1). The queue (timeline, current
 * entry, metadata, shuffle, repeat) is the idle [model]'s; transport and playback state are the
 * receiver's, through [remote]. Transport calls never reach the model's transport. Its listeners
 * get the model's queue callbacks and the remote state as events (S1 findings R1, R2).
 * NezhPlayback thread only.
 */
@OptIn(UnstableApi::class) // ForwardingPlayer, FlagSet, Player.Events, DeviceInfo.Builder
internal class RemoteSessionPlayer(private val model: Player, private val remote: RemotePlayback) : ForwardingPlayer(model) {

    private val listeners = ArrayList<Pair<Player.Listener, Player.Listener>>()
    private var shown = Shown.of(this)

    override fun addListener(listener: Player.Listener) {
        val filtered = Filtered(listener)
        listeners += listener to filtered
        model.addListener(filtered)
    }

    override fun removeListener(listener: Player.Listener) {
        val entry = listeners.firstOrNull { it.first === listener } ?: return
        listeners -= entry
        model.removeListener(entry.second)
    }

    /** Every listener goes back to nobody: the session is about to use another player. */
    fun detach() {
        listeners.forEach { model.removeListener(it.second) }
        listeners.clear()
    }

    // --- State ----------------------------------------------------------------------------------

    override fun getPlaybackState(): Int = remote.playbackState
    override fun getPlayWhenReady(): Boolean = remote.playWhenReady
    override fun isPlaying(): Boolean = remote.isPlaying
    override fun isLoading(): Boolean = remote.isLoading
    override fun getPlayerError(): PlaybackException? = remote.error
    override fun getPlaybackSuppressionReason(): Int = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    // --- Device volume: the receiver's own (remote volume, 2026-12-22); never the phone's -----------

    /** The receiver's volume when Nezh may change it; null: none offered (unknown, or fixed). */
    private val adjustableVolume: RemoteVolume? get() = remote.volume?.takeIf { it.adjustable }

    /** A remote device; with the receiver's volume range when it can be changed (Media3 then routes the system's volume keys and panel here). */
    override fun getDeviceInfo(): DeviceInfo = adjustableVolume?.let {
        DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(it.steps).build()
    } ?: REMOTE_DEVICE

    override fun getDeviceVolume(): Int = remote.volume?.let { Math.round(it.level * it.steps).toInt().coerceIn(0, it.steps) } ?: 0
    override fun isDeviceMuted(): Boolean = remote.volume?.muted ?: false

    @Deprecated("Deprecated in Java")
    override fun setDeviceVolume(volume: Int) = setDeviceVolume(volume, 0)
    override fun setDeviceVolume(volume: Int, flags: Int) {
        val steps = adjustableVolume?.steps ?: return
        remote.setVolume(volume.coerceIn(0, steps).toDouble() / steps)
    }

    @Deprecated("Deprecated in Java")
    override fun increaseDeviceVolume() = increaseDeviceVolume(0)
    override fun increaseDeviceVolume(flags: Int) = setDeviceVolume(deviceVolume + 1, flags)

    @Deprecated("Deprecated in Java")
    override fun decreaseDeviceVolume() = decreaseDeviceVolume(0)
    override fun decreaseDeviceVolume(flags: Int) = setDeviceVolume(deviceVolume - 1, flags)

    @Deprecated("Deprecated in Java")
    override fun setDeviceMuted(muted: Boolean) = setDeviceMuted(muted, 0)
    override fun setDeviceMuted(muted: Boolean, flags: Int) {
        if (adjustableVolume != null) remote.setMuted(muted)
    }

    override fun getDuration(): Long = remote.durationMs
    override fun getContentDuration(): Long = remote.durationMs

    /** Within the duration when known: controllers clamp to it anyway (S1 finding R3). */
    override fun getCurrentPosition(): Long {
        val position = remote.positionMs.coerceAtLeast(0)
        val duration = remote.durationMs
        return if (duration != C.TIME_UNSET && duration > 0) position.coerceAtMost(duration) else position
    }
    override fun getContentPosition(): Long = currentPosition
    override fun getBufferedPosition(): Long = currentPosition
    override fun getContentBufferedPosition(): Long = currentPosition
    override fun getTotalBufferedDuration(): Long = 0

    /**
     * The file-name title when the file has no title tag: TitleFallback only runs when local tracks
     * are read, which never happens in remote mode.
     */
    override fun getMediaMetadata(): MediaMetadata {
        val metadata = model.mediaMetadata
        if (metadata.title != null) return metadata
        val title = resolveTitle(null, model.currentMediaItem?.fileTitle()) ?: return metadata
        return metadata.buildUpon().setTitle(title).build()
    }

    /**
     * Its own commands (S1 finding R4): the model's queue commands without local-only ones, the
     * transport ones, seeking in the current entry only once the receiver has it, and only stop
     * while the session is suspended (§4.2).
     */
    override fun getAvailableCommands(): Player.Commands {
        if (remote.suspended) return SUSPENDED_COMMANDS
        val builder = model.availableCommands.buildUpon().removeAll(*LOCAL_ONLY_COMMANDS).addAll(*TRANSPORT_COMMANDS)
        if (remote.canSeek) builder.add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) else builder.remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        // The receiver's volume, when it can be changed (the phone's own volume commands stay removed).
        if (adjustableVolume != null) builder.addAll(*REMOTE_VOLUME_COMMANDS)
        return builder.build()
    }
    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    // --- Transport: to the controller, never to the model -----------------------------------------

    override fun play() = remote.setPlayWhenReady(true)
    override fun pause() = remote.setPlayWhenReady(false)
    override fun setPlayWhenReady(playWhenReady: Boolean) = remote.setPlayWhenReady(playWhenReady)
    override fun prepare() = remote.prepare()
    override fun stop() = remote.stopMedia()
    override fun seekTo(positionMs: Long) = remote.seekInCurrent(positionMs)
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = remote.jumpTo(mediaItemIndex, positionMs.takeIf { it != C.TIME_UNSET } ?: 0)
    override fun seekToDefaultPosition() = remote.jumpTo(currentMediaItemIndex, 0)
    override fun seekToDefaultPosition(mediaItemIndex: Int) = remote.jumpTo(mediaItemIndex, 0)
    override fun seekToNextMediaItem() {
        val next = model.nextMediaItemIndex
        if (next != C.INDEX_UNSET) remote.jumpTo(next, 0)
    }
    override fun seekToNext() = seekToNextMediaItem()
    override fun seekToPreviousMediaItem() {
        val previous = model.previousMediaItemIndex
        if (previous != C.INDEX_UNSET) remote.jumpTo(previous, 0)
    }

    /** Media3's rule on the remote position (§4.1). */
    override fun seekToPrevious() {
        when (previousTarget(currentPosition, model.maxSeekToPreviousPosition, model.previousMediaItemIndex != C.INDEX_UNSET)) {
            PreviousTarget.PREVIOUS_ENTRY -> seekToPreviousMediaItem()
            PreviousTarget.START_OF_CURRENT -> remote.seekInCurrent(0)
        }
    }
    override fun seekForward() = remote.seekInCurrent(currentPosition + model.seekForwardIncrement)
    override fun seekBack() = remote.seekInCurrent((currentPosition - model.seekBackIncrement).coerceAtLeast(0))

    /** Refused, as the local session player does: moves go through MOVE_ENTRY. */
    override fun moveMediaItem(currentIndex: Int, newIndex: Int) = refuseMove()
    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) = refuseMove()

    private fun refuseMove() {
        CastLog.w("Standard move refused: queue moves go through MOVE_ENTRY")
    }

    // --- Events ---------------------------------------------------------------------------------

    /**
     * Tells the listeners what changed in the remote state since the last call, as events with a
     * matching onEvents (R2: Media3 schedules its position updates only after these events).
     * [jumpFromMs]: the position before a jump the controller made (a seek or a new load), if any.
     */
    fun refresh(jumpFromMs: Long? = null) {
        val before = shown
        val now = Shown.of(this)
        shown = now
        val flags = FlagSet.Builder()
        val targets = listeners.map { it.first }
        if (before.playWhenReady != now.playWhenReady) {
            targets.forEach { it.onPlayWhenReadyChanged(now.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE) }
            flags.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
        }
        if (before.playbackState != now.playbackState) {
            targets.forEach { it.onPlaybackStateChanged(now.playbackState) }
            flags.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
        }
        if (before.isLoading != now.isLoading) {
            targets.forEach { it.onIsLoadingChanged(now.isLoading) }
            flags.add(Player.EVENT_IS_LOADING_CHANGED)
        }
        if (before.error != now.error) {
            targets.forEach { it.onPlayerErrorChanged(now.error) }
            now.error?.let { error -> targets.forEach { it.onPlayerError(error) } }
            flags.add(Player.EVENT_PLAYER_ERROR)
        }
        if (jumpFromMs != null) {
            val old = positionInfo(jumpFromMs)
            val new = positionInfo(currentPosition)
            targets.forEach { it.onPositionDiscontinuity(old, new, Player.DISCONTINUITY_REASON_SEEK) }
            flags.add(Player.EVENT_POSITION_DISCONTINUITY)
        }
        if (before.isPlaying != now.isPlaying) {
            targets.forEach { it.onIsPlayingChanged(now.isPlaying) }
            flags.add(Player.EVENT_IS_PLAYING_CHANGED)
        }
        if (before.deviceInfo != now.deviceInfo) {
            targets.forEach { it.onDeviceInfoChanged(now.deviceInfo) }
            flags.add(Player.EVENT_DEVICE_INFO_CHANGED)
        }
        if (before.deviceVolume != now.deviceVolume || before.deviceMuted != now.deviceMuted) {
            targets.forEach { it.onDeviceVolumeChanged(now.deviceVolume, now.deviceMuted) }
            flags.add(Player.EVENT_DEVICE_VOLUME_CHANGED)
        }
        if (before.commands != now.commands) {
            targets.forEach { it.onAvailableCommandsChanged(now.commands) }
            flags.add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
        }
        val events = Player.Events(flags.build())
        if (events.size() > 0) targets.forEach { it.onEvents(this, events) }
    }

    private fun positionInfo(positionMs: Long) = Player.PositionInfo(
        null, currentMediaItemIndex, currentMediaItem, null, currentPeriodIndex, positionMs, positionMs, C.INDEX_UNSET, C.INDEX_UNSET,
    )

    /** The remote state as the listeners last heard it. */
    private data class Shown(
        val playbackState: Int,
        val playWhenReady: Boolean,
        val isPlaying: Boolean,
        val isLoading: Boolean,
        val error: PlaybackException?,
        val commands: Player.Commands,
        val deviceInfo: DeviceInfo,
        val deviceVolume: Int,
        val deviceMuted: Boolean,
    ) {
        companion object {
            fun of(p: RemoteSessionPlayer) =
                Shown(p.playbackState, p.playWhenReady, p.isPlaying, p.isLoading, p.playerError, p.availableCommands, p.deviceInfo, p.deviceVolume, p.isDeviceMuted)
        }
    }

    /**
     * The model's callbacks minus transport, which this player reports itself. Every method is
     * written out: Kotlin's `by` does not forward Java default methods (S1 finding R1).
     *
     * Finding 7 (2026-12-21): the shown metadata ([getMediaMetadata]) adds the file-name title, which
     * the model's own metadata lacks. Two untagged entries (WAV files) have equal model metadata, so
     * the model reports no metadata change between them; this listener does, on each transition, when
     * what it shows changed. Always computed from the model's current entry, never kept per entry.
     */
    private inner class Filtered(private val l: Player.Listener) : Player.Listener {
        /** The metadata this listener was last told; a change found on a transition is pending in [metadataTold]. */
        private var shownMetadata: MediaMetadata? = null
        private var metadataTold = false

        private fun tellMetadataIfChanged() {
            val now = this@RemoteSessionPlayer.mediaMetadata
            if (now == shownMetadata) return
            shownMetadata = now
            metadataTold = true
            l.onMediaMetadataChanged(now)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = Unit
        override fun onPlaybackStateChanged(playbackState: Int) = Unit
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = Unit
        override fun onIsLoadingChanged(isLoading: Boolean) = Unit
        @Deprecated("Deprecated in Java")
        override fun onLoadingChanged(isLoading: Boolean) = Unit
        @Deprecated("Deprecated in Java")
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) = Unit
        override fun onPlaybackSuppressionReasonChanged(reason: Int) = Unit
        override fun onPlayerError(error: PlaybackException) = Unit
        override fun onPlayerErrorChanged(error: PlaybackException?) = Unit
        override fun onEvents(player: Player, events: Player.Events) {
            val kept = FlagSet.Builder()
            for (i in 0 until events.size()) {
                val e = events.get(i)
                if (e !in FILTERED_EVENTS) kept.add(e)
            }
            if (metadataTold) kept.add(Player.EVENT_MEDIA_METADATA_CHANGED)
            metadataTold = false
            val filtered = Player.Events(kept.build())
            if (filtered.size() > 0) l.onEvents(this@RemoteSessionPlayer, filtered)
        }
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = l.onTimelineChanged(timeline, reason)
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            l.onMediaItemTransition(mediaItem, reason)
            tellMetadataIfChanged()
        }
        override fun onTracksChanged(tracks: Tracks) = l.onTracksChanged(tracks)
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            shownMetadata = this@RemoteSessionPlayer.mediaMetadata
            l.onMediaMetadataChanged(checkNotNull(shownMetadata))
        }
        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) = l.onPlaylistMetadataChanged(mediaMetadata)
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = l.onAvailableCommandsChanged(this@RemoteSessionPlayer.availableCommands)
        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) = l.onTrackSelectionParametersChanged(parameters)
        override fun onRepeatModeChanged(repeatMode: Int) = l.onRepeatModeChanged(repeatMode)
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = l.onShuffleModeEnabledChanged(shuffleModeEnabled)
        @Deprecated("Deprecated in Java")
        override fun onPositionDiscontinuity(reason: Int) = l.onPositionDiscontinuity(reason)
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) =
            l.onPositionDiscontinuity(oldPosition, newPosition, reason)
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = l.onPlaybackParametersChanged(playbackParameters)
        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) = l.onSeekBackIncrementChanged(seekBackIncrementMs)
        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) = l.onSeekForwardIncrementChanged(seekForwardIncrementMs)
        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) = l.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
        override fun onAudioSessionIdChanged(audioSessionId: Int) = l.onAudioSessionIdChanged(audioSessionId)
        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) = l.onAudioAttributesChanged(audioAttributes)
        override fun onVolumeChanged(volume: Float) = l.onVolumeChanged(volume)
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = l.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = Unit
        // The phone's own volume (the idle model's): never shown as the receiver's.
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = Unit
        override fun onVideoSizeChanged(videoSize: VideoSize) = l.onVideoSizeChanged(videoSize)
        override fun onSurfaceSizeChanged(width: Int, height: Int) = l.onSurfaceSizeChanged(width, height)
        override fun onRenderedFirstFrame() = l.onRenderedFirstFrame()
        @Deprecated("Deprecated in Java")
        override fun onCues(cues: MutableList<Cue>) = l.onCues(cues)
        override fun onCues(cueGroup: CueGroup) = l.onCues(cueGroup)
        override fun onMetadata(metadata: Metadata) = l.onMetadata(metadata)
    }

    private companion object {
        val REMOTE_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()

        /** The model's transport events: replaced by this player's own. */
        val FILTERED_EVENTS = setOf(
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_PLAYBACK_STATE_CHANGED,
            Player.EVENT_PLAY_WHEN_READY_CHANGED,
            Player.EVENT_IS_LOADING_CHANGED,
            Player.EVENT_PLAYER_ERROR,
            Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
            Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
            Player.EVENT_DEVICE_INFO_CHANGED,
            Player.EVENT_DEVICE_VOLUME_CHANGED,
        )

        /** The phone's own output controls: never offered in remote mode (§4.3); the receiver's volume is [REMOTE_VOLUME_COMMANDS]. */
        val LOCAL_ONLY_COMMANDS = intArrayOf(
            Player.COMMAND_SET_VOLUME,
            Player.COMMAND_GET_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_SET_SPEED_AND_PITCH,
        )

        val TRANSPORT_COMMANDS = intArrayOf(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP)

        /** The receiver's volume (remote volume, 2026-12-22): offered only for a receiver that allows it. */
        val REMOTE_VOLUME_COMMANDS = intArrayOf(
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        )

        val SUSPENDED_COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_STOP,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            )
            .build()
    }
}
