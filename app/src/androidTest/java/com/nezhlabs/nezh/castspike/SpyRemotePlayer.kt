package com.nezhlabs.nezh.castspike

import android.os.SystemClock
import androidx.media3.common.AudioAttributes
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Cast S1 spike (tests only): stands in for the designed RemoteSessionPlayer (Stage 6-R §4.1).
 * Everything about the queue (timeline, current item, metadata, shuffle, repeat, commands) comes
 * from the [model]; transport and state are its own "remote" state; transport calls are recorded
 * and never reach the model. Its listeners get the model's callbacks with the transport ones
 * filtered out, and its own transport changes. Used on the model's application thread only.
 */
internal class SpyRemotePlayer(private val model: Player) : ForwardingPlayer(model) {

    /** Transport calls the session (controllers, media keys) made on this player. */
    val calls = CopyOnWriteArrayList<String>()

    private val listeners = ArrayList<Pair<Player.Listener, Player.Listener>>()
    val listenerCount: Int get() = listeners.size
    private var playing = false
    private var basePositionMs = 0L
    private var baseAtMs = SystemClock.elapsedRealtime()
    /** Speed of the remote clock relative to real time (a receiver drifting from 1x). */
    private var clockRate = 1.0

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

    // --- Remote state ---------------------------------------------------------------------------

    override fun getPlaybackState(): Int = Player.STATE_READY
    override fun getPlayWhenReady(): Boolean = playing
    override fun isPlaying(): Boolean = playing
    override fun isLoading(): Boolean = false
    override fun getPlayerError(): PlaybackException? = null
    override fun getPlaybackSuppressionReason(): Int = Player.PLAYBACK_SUPPRESSION_REASON_NONE

    /**
     * The model's commands plus seeking in the current item: an idle model that was never prepared
     * does not offer it (its item is not known to be seekable; measured), while a receiver does.
     */
    override fun getAvailableCommands(): Player.Commands =
        model.availableCommands.buildUpon().add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).build()
    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)
    override fun getCurrentPosition(): Long =
        if (playing) basePositionMs + ((SystemClock.elapsedRealtime() - baseAtMs) * clockRate).toLong() else basePositionMs
    override fun getContentPosition(): Long = currentPosition
    override fun getBufferedPosition(): Long = currentPosition
    override fun getContentBufferedPosition(): Long = currentPosition
    override fun getTotalBufferedDuration(): Long = 0

    /** Sets the remote state as a receiver status would, and tells the listeners. */
    fun setRemote(playing: Boolean, positionMs: Long = currentPosition, clockRate: Double = this.clockRate) {
        val wasPlaying = this.playing
        val oldPosition = currentPosition
        this.playing = playing
        this.clockRate = clockRate
        basePositionMs = positionMs
        baseAtMs = SystemClock.elapsedRealtime()
        val flags = FlagSet.Builder()
        val jumped = kotlin.math.abs(positionMs - oldPosition) > 500
        // To the session's own listeners (the originals), not through the transport filter.
        for ((l, _) in listeners.toList()) {
            if (wasPlaying != playing) {
                l.onPlayWhenReadyChanged(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
                l.onIsPlayingChanged(playing)
            }
            if (jumped) l.onPositionDiscontinuity(positionInfo(oldPosition), positionInfo(positionMs), Player.DISCONTINUITY_REASON_SEEK)
        }
        if (wasPlaying != playing) flags.addAll(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)
        if (jumped) flags.add(Player.EVENT_POSITION_DISCONTINUITY)
        val events = Player.Events(flags.build())
        if (events.size() > 0) for ((l, _) in listeners.toList()) l.onEvents(this, events)
    }

    private fun positionInfo(positionMs: Long) = Player.PositionInfo(
        null, currentMediaItemIndex, currentMediaItem, null, currentPeriodIndex, positionMs, positionMs, -1, -1,
    )

    // --- Transport: recorded, never forwarded -----------------------------------------------------

    override fun play() { calls += "play"; setRemote(true) }
    override fun pause() { calls += "pause"; setRemote(false) }
    override fun setPlayWhenReady(playWhenReady: Boolean) { calls += "setPlayWhenReady($playWhenReady)"; setRemote(playWhenReady) }
    override fun prepare() { calls += "prepare" }
    override fun stop() { calls += "stop" }
    override fun seekTo(positionMs: Long) { calls += "seekTo($positionMs)"; setRemote(playing, positionMs) }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) { calls += "seekTo($mediaItemIndex,$positionMs)" }
    override fun seekToDefaultPosition() { calls += "seekToDefaultPosition" }
    override fun seekToDefaultPosition(mediaItemIndex: Int) { calls += "seekToDefaultPosition($mediaItemIndex)" }
    override fun seekToNext() { calls += "seekToNext" }
    override fun seekToNextMediaItem() { calls += "seekToNextMediaItem" }
    override fun seekToPrevious() { calls += "seekToPrevious" }
    override fun seekToPreviousMediaItem() { calls += "seekToPreviousMediaItem" }
    override fun seekForward() { calls += "seekForward" }
    override fun seekBack() { calls += "seekBack" }
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        calls += "setMediaItems"
        model.setMediaItems(mediaItems, resetPosition)
    }

    /**
     * The model's callbacks minus transport; [onEvents] names this player and drops transport flags.
     * Every method is written out: Kotlin's `by` delegation does not forward Java default methods
     * (measured: Player.Listener's are all default), so nothing else would reach the session.
     */
    private inner class Filtered(private val l: Player.Listener) : Player.Listener {
        // Transport: replaced by this player's own state.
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
                if (e !in TRANSPORT_EVENTS) kept.add(e)
            }
            val filtered = Player.Events(kept.build())
            if (filtered.size() > 0) l.onEvents(this@SpyRemotePlayer, filtered)
        }
        // Queue and everything else: from the model.
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = l.onTimelineChanged(timeline, reason)
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = l.onMediaItemTransition(mediaItem, reason)
        override fun onTracksChanged(tracks: Tracks) = l.onTracksChanged(tracks)
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = l.onMediaMetadataChanged(mediaMetadata)
        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) = l.onPlaylistMetadataChanged(mediaMetadata)
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = l.onAvailableCommandsChanged(this@SpyRemotePlayer.availableCommands)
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
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = l.onDeviceInfoChanged(deviceInfo)
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = l.onDeviceVolumeChanged(volume, muted)
        override fun onVideoSizeChanged(videoSize: VideoSize) = l.onVideoSizeChanged(videoSize)
        override fun onSurfaceSizeChanged(width: Int, height: Int) = l.onSurfaceSizeChanged(width, height)
        override fun onRenderedFirstFrame() = l.onRenderedFirstFrame()
        @Deprecated("Deprecated in Java")
        override fun onCues(cues: MutableList<Cue>) = l.onCues(cues)
        override fun onCues(cueGroup: CueGroup) = l.onCues(cueGroup)
        override fun onMetadata(metadata: Metadata) = l.onMetadata(metadata)
    }

    private companion object {
        val TRANSPORT_EVENTS = setOf(
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_PLAYBACK_STATE_CHANGED,
            Player.EVENT_PLAY_WHEN_READY_CHANGED,
            Player.EVENT_IS_LOADING_CHANGED,
            Player.EVENT_PLAYER_ERROR,
            Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
        )
    }
}
