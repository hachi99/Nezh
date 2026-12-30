package com.nezhlabs.nezh.playback

import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

/**
 * D1, R1 (stage7-d1-d2-fix-design.md). Media3 1.11.1's DefaultMediaNotificationProvider builds a
 * notification at once and, when the cover is still loading, builds it again when the bitmap
 * arrives (Provider.Callback.onNotificationChanged). That late notification reaches
 * MediaNotificationManager.onNotificationUpdated, which decides the foreground by itself
 * (shouldRunInForeground(false)), not through PlaybackService.onUpdateNotificationAsync: with the
 * receiver paused it would take the service out of the foreground.
 *
 * In remote mode the late notification is therefore not forwarded; a normal update is asked for
 * instead ([refresh]). The provider keeps the last cover request in its own CacheBitmapLoader
 * (matched by artwork URI, else by artwork data), so that update finds the bitmap done, builds the
 * notification with it at once and goes through onUpdateNotificationAsync. In local mode every
 * late notification is forwarded unchanged.
 *
 * Bounded: at most one update is asked for per cover ([LateArtworkGate]). A cover that fails to
 * load never comes back late (the provider only logs the failure), so it asks for nothing.
 *
 * Threads: Media3 calls [createNotification] and the late callback on the session's thread
 * (NezhPlayback), so the gate is confined to it. [remote] must be safe to read there; [refresh]
 * must post to the main thread itself.
 */
@OptIn(UnstableApi::class)
internal class LateArtworkNotificationProvider(
    private val delegate: MediaNotification.Provider,
    private val remote: () -> Boolean,
    private val refresh: () -> Unit,
) : MediaNotification.Provider {
    private val gate = LateArtworkGate()

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        // The same metadata the provider loads the cover from.
        val metadata = mediaSession.player.mediaMetadata
        val artwork: Any? = metadata.artworkUri ?: metadata.artworkData
        gate.building(artwork)
        return delegate.createNotification(mediaSession, mediaButtonPreferences, actionFactory) { late ->
            when (gate.late(artwork, remote())) {
                LateArtworkGate.Action.FORWARD -> onNotificationChangedCallback.onNotificationChanged(late)
                LateArtworkGate.Action.REFRESH -> {
                    Log.i(TAG, "Late cover in remote mode: notification update asked for")
                    refresh()
                }
                LateArtworkGate.Action.DROP ->
                    Log.w(TAG, "Late cover not applied in remote mode: its update was already asked for once")
            }
        }
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle): Boolean =
        delegate.handleCustomCommand(session, action, extras)

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
        delegate.notificationChannelInfo

    private companion object {
        const val TAG = "NezhNotification"
    }
}

/**
 * What to do with a notification that came back late with its cover (see
 * [LateArtworkNotificationProvider]). One thread only.
 *
 * - Local mode: [Action.FORWARD], always (Media3's own behavior).
 * - Remote mode: [Action.REFRESH] the first time for a cover; [Action.DROP] if the same cover comes
 *   back late again before another cover is built, which means the cache did not serve it (no loop).
 *   A dropped notification only lacks its cover until the next update; the foreground is kept.
 */
internal class LateArtworkGate {
    enum class Action { FORWARD, REFRESH, DROP }

    private var refreshed = false
    private var refreshedArtwork: Any? = null

    /** A notification is being built for [artwork]: another cover makes a new update possible again. */
    fun building(artwork: Any?) {
        if (refreshed && !sameArtwork(artwork, refreshedArtwork)) {
            refreshed = false
            refreshedArtwork = null
        }
    }

    fun late(artwork: Any?, remote: Boolean): Action = when {
        !remote -> Action.FORWARD
        refreshed && sameArtwork(artwork, refreshedArtwork) -> Action.DROP
        else -> {
            refreshed = true
            refreshedArtwork = artwork
            Action.REFRESH
        }
    }

    private companion object {
        /** URIs by value; embedded data by identity (a cover is not compared byte by byte on every update). */
        fun sameArtwork(a: Any?, b: Any?): Boolean = if (a is ByteArray || b is ByteArray) a === b else a == b
    }
}
