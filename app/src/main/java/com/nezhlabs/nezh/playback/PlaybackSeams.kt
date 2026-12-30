package com.nezhlabs.nezh.playback

import androidx.media3.common.Player

/**
 * How Nezh's own code starts, pauses and skips playback (stage6r-b1-design.md §5.6), so the same
 * call sites can later drive a remote receiver. The queue model (the player's playlist, its current
 * entry, shuffle and repeat) is not part of it: callers move the model's current entry first, then
 * ask the transport to play it. Player thread only.
 */
internal interface Transport {
    /** Whether playback is wanted (playing, or about to). */
    val playWhenReady: Boolean

    /** The queue played to its end (local: the player's ENDED; remote: the logical end). */
    val isEnded: Boolean

    /** Plays the model's current entry from the model's position. */
    fun playCurrent()

    /** After a file failed: moves to the next entry and keeps going (`ErrorRecovery`). */
    fun skipToNextAfterFailure()

    fun pause()
}

/** Playback on the local player: exactly the calls Nezh made on it before the seam existed. */
internal class LocalTransport(private val player: Player) : Transport {
    override val playWhenReady: Boolean get() = player.playWhenReady

    override val isEnded: Boolean get() = player.playbackState == Player.STATE_ENDED

    /** An idle player (empty before, failed or stopped) is prepared first. */
    override fun playCurrent() {
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    override fun skipToNextAfterFailure() {
        player.seekToNextMediaItem()
        player.prepare()
    }

    override fun pause() {
        player.pause()
    }
}

/**
 * Where the saved session reads the current entry, position and play intent (stage6r-b1-design.md
 * §5.7, `SessionKeeper`), so a remote receiver's state can be saved later instead of the idle
 * local player's. Player thread only.
 */
internal interface PositionSource {
    /** The current queue entry's id; null with an empty queue. */
    val currentEntryId: String?

    /** The position to save for the current entry ([savedPosition]). */
    val positionMs: Long

    /** Whether playback was wanted, saved as "was playing". */
    val playWhenReady: Boolean

    /** Whether it is playing now: the position is saved periodically only then. */
    val isPlaying: Boolean
}

/** The local player's state, read exactly as the session was saved before the seam existed. */
internal class LocalPositionSource(private val player: Player) : PositionSource {
    override val currentEntryId: String? get() = player.currentMediaItem?.entryId()

    override val positionMs: Long
        get() = savedPosition(player.currentPosition, player.duration, player.playbackState == Player.STATE_ENDED)

    override val playWhenReady: Boolean get() = player.playWhenReady

    override val isPlaying: Boolean get() = player.isPlaying
}
