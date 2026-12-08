package com.hachicorp.nezh.library

import com.hachicorp.nezh.library.db.TrackLocation

import androidx.core.net.toUri
import android.net.Uri
import android.provider.DocumentsContract

/**
 * Identity of an authorized folder: provider authority + tree document id. Comparing keys instead
 * of URI strings avoids mismatches caused by different URI encodings of the same tree.
 */
data class FolderKey(val authority: String, val treeDocumentId: String) {
    /** Primary key of the folder in the library index. */
    val id: String get() = "$authority::$treeDocumentId"

    companion object {
        /** Key of a tree URI, or of a document URI built under a tree. Null for other URIs. */
        fun of(uri: Uri): FolderKey? {
            val authority = uri.authority ?: return null
            return try {
                FolderKey(authority, DocumentsContract.getTreeDocumentId(uri))
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

/**
 * A library track. Plain strings only: equality stays cheap (StateFlow compares whole libraries on
 * every update; comparing android.net.Uri fields measured 146 ms for 10,000 tracks) and the Uri is
 * only built when the track is played.
 */
data class Track(
    /** [TrackIdentity]: authority + document id. Also the Media3 media id. */
    val id: String,
    /** Document URI under the authorized tree it was found through; what playback opens. */
    val documentUri: String,
    /** Title to display: the tag title, or the file-name title when there is none. */
    val title: String,
    /** "<folder name>/<subdirectories>/<file name>", used for display and ordering. */
    val relativePath: String,
    val folder: FolderKey,
    /** Title derived from the file name (fallback). */
    val fileTitle: String = title,
    /** Title tag, when the file has one and it was read. */
    val tagTitle: String? = null,
    /** The track's performer, as tagged. */
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    /** file:// URI of the cached cover, when one is stored. */
    val artworkUri: String? = null,
    /** The album's performer, as tagged. */
    val albumArtist: String? = null,
    /** The whole genre field, never split. */
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    /**
     * Path inside its authorized folder: "<subdirectories>/<file name>" (the index's innerPath; not
     * stored again). It defaults to [relativePath] without the folder name.
     */
    val innerPath: String = relativePath.substringAfter('/'),
) {
    val uri: Uri get() = documentUri.toUri()

    /** Who performs this track, as shown and grouped: its artist, else its album's artist. */
    val performer: String? get() = artist ?: albumArtist

    /** Whose album this track is in: its album artist, else its own artist. */
    val albumOwner: String? get() = albumArtist ?: artist
}

enum class FolderStatus {
    SCANNING,
    READY,
    /** Nezh no longer holds the persisted read permission. */
    NO_PERMISSION,
    /** Permission held, but the provider could not list the folder (removed card, deleted folder…). */
    UNAVAILABLE,
}

data class LibraryFolder(
    val key: FolderKey,
    val uri: Uri,
    val name: String,
    val status: FolderStatus,
    val trackCount: Int = 0,
    val skippedDirectories: Int = 0,
)

/** One-shot messages for the user about folder operations. */
sealed interface LibraryNotice {
    data object FolderAlreadyAdded : LibraryNotice
    data object StorageRootNotAllowed : LibraryNotice
    data object InvalidFolder : LibraryNotice
    /** Android did not grant (or keep) a persisted permission for the selected folder. */
    data object PermissionNotPersisted : LibraryNotice
    /** Previously authorized folders that no longer have permission. */
    data class PermissionsLost(val count: Int) : LibraryNotice
    data object SaveFailed : LibraryNotice
}

data class LibraryState(
    /** False until the stored folders have been read and their permissions checked. */
    val loaded: Boolean = false,
    val folders: List<LibraryFolder> = emptyList(),
    /** Library tracks in display order: by title, see [TitleOrder]. */
    val tracks: List<Track> = emptyList(),
    /** Alphabetical separators of [tracks]: contiguous, in order, covering every track. */
    val sections: List<TrackSection> = emptyList(),
    val notice: LibraryNotice? = null,
) {
    val isScanning: Boolean get() = folders.any { it.status == FolderStatus.SCANNING }

    /** Tracks by id, built on first use (not part of equality). */
    val tracksById: Map<String, Track> by lazy { tracks.associateBy { it.id } }

    fun queueFilter(): QueueFilter = QueueFilter(libraryFolders = folders.mapTo(HashSet()) { it.key })
}

/**
 * Decides which queued tracks may stay in the queue: only the user removing a folder from the
 * library takes its tracks out. Everything else keeps the user's queue (and so the saved playback
 * session) as it is, because it may be temporary or the user may want the entry back: a folder
 * that lost its permission (it can be authorized again), is unavailable (a card not mounted yet) or
 * still scanning, and a track a scan no longer found. Playing such an entry reports the existing
 * permission or file error instead.
 */
data class QueueFilter(
    val libraryFolders: Set<FolderKey>,
    /**
     * Where each track can still be played from in the library ([preferredLocations], from
     * MusicLibrary.locationsOf): any configured folder, whatever its status.
     */
    val relocations: Map<String, String> = emptyMap(),
) {
    fun allows(folder: FolderKey?): Boolean = folder != null && folder in libraryFolders

    /**
     * Where an entry of track [trackId] whose folder left the library can still be played: the same
     * file through a folder that is still in the library (nested folders such as Music and
     * Music/Rock), even one without permission right now; null if the track was only in removed
     * folders. The entry then moves to that file instead of leaving the queue.
     */
    fun relocation(trackId: String): String? = relocations[trackId]
}

/**
 * For each track in [locations], the file to play it from: through a folder with its permission
 * held ([permitted]) if there is one, else through the first folder in the user's order; folders
 * whose id is [excluding] (one being removed) do not count. Tracks with no such folder are absent.
 */
internal fun preferredLocations(
    locations: List<TrackLocation>,
    permitted: Set<FolderKey>,
    excluding: FolderKey? = null,
): Map<String, String> =
    locations
        .filter { FolderKey(it.authority, it.treeDocumentId) != excluding }
        .groupBy { it.trackId }
        .mapValues { (_, places) ->
            val byOrder = places.sortedBy { it.position }
            (byOrder.firstOrNull { FolderKey(it.authority, it.treeDocumentId) in permitted } ?: byOrder.first()).documentUri
        }
