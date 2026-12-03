package com.hachicorp.nezh.playback

import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.PlaylistEntryEntity
import com.hachicorp.nezh.library.playlist.PlayableQueue
import com.hachicorp.nezh.library.playlist.playableQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Plays a playlist through the usual queue: its available songs ([tracksById]: the library now), in
 * their saved order, from [startEntryId] (or shuffled: « aleatorio»). Each song is a new queue
 * entry, duplicates included; the queue is a copy, so later edits of the playlist do not change it.
 * Nothing is played when no song is available. Returns what was found, for the notices.
 */
internal suspend fun PlayerConnection.playPlaylist(
    entries: List<PlaylistEntryEntity>,
    tracksById: Map<String, Track>,
    startEntryId: String?,
    shuffle: Boolean,
): PlayableQueue {
    val queue = withContext(Dispatchers.Default) { playableQueue(entries, tracksById, startEntryId) }
    if (queue.tracks.isNotEmpty()) {
        if (shuffle) shuffleAll(queue.tracks) else playTracks(queue.tracks, queue.startIndex)
    }
    return queue
}
