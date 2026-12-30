package com.nezhlabs.nezh.playback.cast

import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track

/**
 * Point 4 (stage7-incident-investigation.md, remote metadata): what the receiver is told about a
 * track besides its title, from the library index in memory; never read from the file again.
 * [artist] is the performer Nezh shows (artist, else album artist); [albumArtist] is the album
 * artist as tagged. Missing values stay missing.
 */
internal data class RemoteTags(val artist: String?, val album: String?, val albumArtist: String?)

internal fun remoteTagsOf(track: Track): RemoteTags = RemoteTags(track.performer, track.album, track.albumArtist)

/** The tags of track [mediaId] in [state]; null while the library is not loaded or when it has no such track. */
internal fun remoteTagsFor(state: LibraryState, mediaId: String): RemoteTags? {
    if (!state.loaded) return null
    return state.tracksById[mediaId]?.let(::remoteTagsOf)
}

/** The receiver's metadata for one load: its entry's title, its tags (when the index has them) and its cover's URL. */
internal fun remoteMeta(title: String?, tags: RemoteTags?, imageUrl: String?): RemoteMeta =
    RemoteMeta(title, tags?.artist, tags?.album, tags?.albumArtist, imageUrl)
