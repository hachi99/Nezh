package com.hachicorp.nezh.library.playlist

import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.PlaylistEntryEntity

/** What a playlist plays: its available [tracks], from [startIndex]; [skipped] entries are unavailable. */
internal data class PlayableQueue(val tracks: List<Track>, val startIndex: Int, val skipped: Int)

/**
 * The library tracks of [entries] (in their saved order, duplicates included) that are in the library
 * now ([tracksById]), and where [startEntryId] is among them (0 if it is not given or not available).
 * Unavailable entries (their track is not in the library, or they have none) are left out and
 * counted; the current track, not the snapshot, is what plays.
 */
internal fun playableQueue(
    entries: List<PlaylistEntryEntity>,
    tracksById: Map<String, Track>,
    startEntryId: String? = null,
): PlayableQueue {
    val tracks = ArrayList<Track>(entries.size)
    var startIndex = 0
    for (entry in entries) {
        val track = entry.trackId?.let(tracksById::get) ?: continue
        if (entry.entryId == startEntryId) startIndex = tracks.size
        tracks += track
    }
    return PlayableQueue(tracks, startIndex, skipped = entries.size - tracks.size)
}
