package com.hachicorp.nezh.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.resolveTitle
import java.util.UUID

/** MediaMetadata extra holding the title derived from the file name (fallback only). */
internal const val EXTRA_FILE_TITLE = "com.hachicorp.nezh.FILE_TITLE"

/** RequestMetadata extra holding the queue entry's unique id (see [entryId]). */
internal const val EXTRA_ENTRY_ID = "com.hachicorp.nezh.ENTRY_ID"

/**
 * Builds the player used by [PlaybackService]. Shared with the instrumented format tests so they
 * exercise exactly the production configuration.
 *
 * Constant-bitrate seeking is enabled for streams with no seek information (raw ADTS AAC, AMR):
 * without it those files are not seekable at all (measured: ADTS `.aac` reported seekable=false).
 * MP3 already uses constant-bitrate seeking by default when it has no Xing/VBRI header.
 *
 * [looper] is the player's application thread: every call to the player, and every listener
 * callback, happens on it. The service uses a dedicated thread (see PlaybackService); tests may use
 * the calling thread's looper (the default).
 */
@OptIn(UnstableApi::class)
internal fun buildNezhPlayer(context: Context, looper: Looper? = null): ExoPlayer {
    val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
    // ALAC is decoded in Java when the device has no ALAC decoder (see NezhRenderersFactory).
    val player = ExoPlayer.Builder(context, NezhRenderersFactory(context))
        .apply { if (looper != null) setLooper(looper) }
        .setMediaSourceFactory(DefaultMediaSourceFactory(context, extractors))
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()
    player.addListener(TitleFallback(player))
    // Shuffle plays the queue in Nezh's order (see NezhShuffleOrder); the queue itself is unchanged.
    player.setShuffleOrder(NezhShuffleOrder.startingAt(C.INDEX_UNSET, 0, { player.currentMediaItemIndex }))
    player.addListener(ShuffleFromCurrentTrack(player))
    return player
}

/**
 * Turning shuffle on starts a new random order from the current track: it keeps playing (no
 * restart, same position) and every other track follows once, in random order. Without this the
 * current track would sit at an arbitrary place in the order, and the tracks before it would not
 * play. Setting the order only changes what comes next; playback is not interrupted.
 */
@OptIn(UnstableApi::class)
private class ShuffleFromCurrentTrack(private val player: ExoPlayer) : Player.Listener {
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        if (!shuffleModeEnabled || player.mediaItemCount == 0) return
        player.setShuffleOrder(
            NezhShuffleOrder.startingAt(player.currentMediaItemIndex, player.mediaItemCount, { player.currentMediaItemIndex })
        )
    }
}

/**
 * Queue item for a library track. The URI travels in request metadata (see PlaybackService).
 *
 * The file-name title is stored as an extra, not as the title: ExoPlayer gives MediaItem metadata
 * priority over the file's own tags, so setting it as the title hid every tagged title (measured).
 * [TitleFallback] applies it only when the file has no title tag. The title tag read by the index,
 * when known, is set directly (it is the file's own tag).
 */
internal fun Track.toMediaItem(): MediaItem = queueItem(id, uri, tagTitle, fileTitle, artworkUri)

/**
 * The queue item of track [trackId] (its media id), file [uri]: [tagTitle] is the title tag read by
 * the index (null if unknown), [fileTitle] the title from the file name, [artworkUri] the cached cover.
 */
internal fun queueItem(trackId: String, uri: Uri, tagTitle: String?, fileTitle: String?, artworkUri: String?): MediaItem = MediaItem.Builder()
    .setMediaId(trackId)
    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
    .setMediaMetadata(
        MediaMetadata.Builder()
            // Only the title read from the file's own tags (from the index); never the file name.
            .setTitle(tagTitle)
            // Cached cover (≤ 512 px) from the index; the session prefers it to the embedded image.
            .setArtworkUri(artworkUri?.let(Uri::parse))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setExtras(Bundle().apply { putString(EXTRA_FILE_TITLE, fileTitle) })
            .build()
    )
    .build()

/**
 * Identity of the current queue entry: a position in the queue, not the track (media id), since a
 * track can be queued twice. It stays the same when the entry's metadata is replaced in place
 * (TitleFallback: same URI) and is new for every other entry, including a new queue that starts
 * on the same track. Null when the queue is empty. Pinned by CurrentItemIdentityTest.
 */
internal fun Player.currentQueueEntry(): Any? =
    if (currentTimeline.isEmpty) null else currentTimeline.getWindow(currentMediaItemIndex, Timeline.Window()).uid

/**
 * Identity of this queue entry, unique even when the same track is queued more than once (the
 * media id identifies the track). Travels with the item to every controller, and survives
 * metadata-only replacements (buildUpon keeps the request metadata). Null for an item that is not
 * (yet) in the player's queue.
 */
internal fun MediaItem.entryId(): String? = requestMetadata.extras?.getString(EXTRA_ENTRY_ID)

/** Index of the queue entry whose [entryId] is [entryId], or null if there is none. O(queue size). */
internal fun Player.indexOfEntry(entryId: String): Int? {
    val timeline = currentTimeline
    val window = Timeline.Window()
    for (i in 0 until timeline.windowCount) {
        if (timeline.getWindow(i, window).mediaItem.entryId() == entryId) return i
    }
    return null
}

/**
 * This item ready to enter the queue: its URI (carried in the request metadata) resolved, and
 * [entryId] as its entry id: a new one, unless it is an entry restored from the saved session.
 * Null if it has no URI. The playback service prepares every item that enters the queue with this,
 * whichever way it arrives.
 */
internal fun MediaItem.preparedForQueue(entryId: String = newEntryId()): MediaItem? =
    requestMetadata.mediaUri?.let { uri -> buildUpon().setUri(uri).build().withEntryId(entryId) }

/** A new random entry id. Only the playback service makes them, so no two entries share an id. */
private fun newEntryId(): String = UUID.randomUUID().toString()

/**
 * This item as a new queue entry: a new random [entryId], replacing any id it carried. Only the
 * playback service calls this, for every item that enters the queue, so no two entries share an id.
 */
internal fun MediaItem.withNewEntryId(): MediaItem = withEntryId(newEntryId())

/** This item with [entryId] as its entry id, replacing any id it carried. */
private fun MediaItem.withEntryId(entryId: String): MediaItem {
    // A new Bundle: extras are never shared between items or modified in place.
    val extras = Bundle(requestMetadata.extras ?: Bundle.EMPTY)
    extras.putString(EXTRA_ENTRY_ID, entryId)
    return buildUpon().setRequestMetadata(requestMetadata.buildUpon().setExtras(extras).build()).build()
}

/**
 * This queue entry played from [uri] instead (the same track, reached through another folder): its
 * entry id, metadata and everything else stay.
 */
internal fun MediaItem.relocatedTo(uri: Uri): MediaItem =
    buildUpon().setUri(uri).setRequestMetadata(requestMetadata.buildUpon().setMediaUri(uri).build()).build()

internal fun MediaItem.fileTitle(): String? = mediaMetadata.extras?.getString(EXTRA_FILE_TITLE)

/** Title to show for a queue item: its title if known, else the file-name title. */
internal fun MediaItem.displayTitle(): String? = resolveTitle(mediaMetadata.title?.toString(), fileTitle())

/**
 * Once the current file's tags are known, gives it the file-name title if it has no title tag, so
 * the notification, lock screen and Bluetooth (which only read the title) still show something.
 * Replacing an item with the same URI only updates its metadata; playback is not interrupted.
 */
private class TitleFallback(private val player: Player) : Player.Listener {
    override fun onTracksChanged(tracks: Tracks) {
        if (tracks.isEmpty) return
        val item = player.currentMediaItem ?: return
        val current = player.mediaMetadata.title?.toString()
        val fallback = resolveTitle(current, item.fileTitle()) ?: return
        if (fallback == current) return // the file has its own title
        val updated = item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setTitle(fallback).build())
            .build()
        player.replaceMediaItem(player.currentMediaItemIndex, updated)
    }
}
