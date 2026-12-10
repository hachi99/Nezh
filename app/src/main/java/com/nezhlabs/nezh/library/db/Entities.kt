package com.nezhlabs.nezh.library.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A folder the user authorized through SAF. The persisted SAF permission, not this row, is what
 * grants access; this row only remembers the folder and its last scan.
 */
@Entity(tableName = "folders")
data class FolderEntity(
    /** "<authority>::<tree document id>" (see FolderKey). */
    @PrimaryKey val id: String,
    val authority: String,
    val treeDocumentId: String,
    /** Tree URI as returned by the picker; used for queries and to release the permission. */
    val uri: String,
    val name: String,
    /** Order chosen by the user (order of addition). */
    val position: Int,
    /** Last known outcome: see [FolderScanStatus]. */
    val lastScanStatus: String = FolderScanStatus.NEVER_SCANNED,
    /** End of the last scan that completed without a root failure, or null. */
    val lastCompletedScanAt: Long? = null,
    /** Last time every track's metadata was re-validated regardless of size/date. */
    val lastFullReconcileAt: Long? = null,
)

object FolderScanStatus {
    const val NEVER_SCANNED = "NEVER_SCANNED"
    const val COMPLETE = "COMPLETE"
    /** Finished, but some subdirectories could not be listed (their records were kept). */
    const val PARTIAL = "PARTIAL"
    const val UNAVAILABLE = "UNAVAILABLE"
    const val NO_PERMISSION = "NO_PERMISSION"
}

/**
 * A track, identified by its SAF document: "<authority>::<document id>". The same document reached
 * through nested authorized folders is one track (see [FolderTrackEntity] for its sources).
 * This id is also the Media3 media id.
 */
@Entity(
    tableName = "tracks",
    indices = [Index("artist"), Index("album"), Index("artworkHash")],
)
data class TrackEntity(
    @PrimaryKey val id: String,
    val authority: String,
    val documentId: String,
    val displayName: String,
    /** MIME type reported by the provider. */
    val mimeType: String?,
    /** Provider attributes; null when the provider does not report them. */
    val sizeBytes: Long?,
    val lastModified: Long?,
    // Metadata read from the file. Null = unknown (the UI falls back to the file name).
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    /** Container MIME type detected while reading the file. */
    val format: String? = null,
    /** See [MetadataState]. */
    val metadataState: Int = MetadataState.PENDING,
    /** size/lastModified the metadata was read for; a mismatch means the file changed. */
    val metadataSizeBytes: Long? = null,
    val metadataLastModified: Long? = null,
    /** SHA-256 of the embedded picture's bytes, or null if the file has none. */
    val artworkHash: String? = null,
    // Since version 3. Null = not tagged (or not read yet).
    /** The album's performer; [artist] stays the track's own. */
    val albumArtist: String? = null,
    /** The whole genre field, never split. */
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
)

object MetadataState {
    const val PENDING = 0
    const val READ = 1
    /** The file could not be read; the track stays in the library with its file-name title. */
    const val FAILED = 2
}

/** One source of a track: the authorized folder it was found in, and where. */
@Entity(
    tableName = "folder_tracks",
    primaryKeys = ["folderId", "trackId"],
    foreignKeys = [
        ForeignKey(entity = FolderEntity::class, parentColumns = ["id"], childColumns = ["folderId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TrackEntity::class, parentColumns = ["id"], childColumns = ["trackId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("trackId"), Index(value = ["folderId", "sortKey"])],
)
data class FolderTrackEntity(
    val folderId: String,
    val trackId: String,
    /** Path inside the folder: "<subdirectories>/<file name>". */
    val innerPath: String,
    /** Document URI under this folder's tree: what playback opens. */
    val documentUri: String,
    /** Locale collation key of [innerPath]; ORDER BY gives the same order as the previous sort. */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val sortKey: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is FolderTrackEntity && folderId == other.folderId && trackId == other.trackId &&
            innerPath == other.innerPath && documentUri == other.documentUri &&
            sortKey.contentEquals(other.sortKey)

    override fun hashCode(): Int = 31 * folderId.hashCode() + trackId.hashCode()
}

/** A cached cover image file managed by ArtworkCacheManager. Files live outside the database. */
@Entity(tableName = "artwork", indices = [Index("lastAccessedAt")])
data class ArtworkEntity(
    /** SHA-256 (hex) of the original embedded image bytes: identical covers share one file. */
    @PrimaryKey val hash: String,
    val fileName: String,
    /** Real size of the file on disk. */
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val lastAccessedAt: Long,
)

/**
 * The playback session as last saved (a single row, [id] 0). No row: no session was ever saved.
 * A row without entries is a queue the user emptied: it is restored empty, never as an older queue.
 * The queue itself is in [PlaybackQueueEntryEntity].
 */
@Entity(tableName = "playback_session")
data class PlaybackSessionEntity(
    @PrimaryKey val id: Int = SINGLE_ROW,
    /** Format of this row and its entries, for future changes. */
    val formatVersion: Int,
    val savedAt: Long,
    /** Entry id of the current entry; null when the queue is empty. */
    val currentEntryId: String?,
    val positionMs: Long,
    /** Whether it was playing when saved: diagnostics only, a restored session is always paused. */
    val wasPlaying: Boolean,
    val shuffleEnabled: Boolean,
    /** Player.REPEAT_MODE_*. */
    val repeatMode: Int,
    /** Entry ids of the "play next" block, in its order, one per line. */
    val playNextBlock: String,
) {
    companion object {
        const val SINGLE_ROW = 0
    }
}

/**
 * One entry of the saved queue. No foreign key to [TrackEntity] on purpose: a track leaving the
 * library must not silently delete the user's queue entry.
 */
@Entity(tableName = "playback_queue_entries", indices = [Index(value = ["entryId"], unique = true)])
data class PlaybackQueueEntryEntity(
    /** Position in the queue (the base order), from 0. */
    @PrimaryKey val queueIndex: Int,
    /** The entry's own identity (QueueItem.entryId), unique even for the same track queued twice. */
    val entryId: String,
    /** The track (Media3 media id). */
    val trackId: String,
    /**
     * The file, as the queue played it: lets the entry be rebuilt even if its track is no longer in
     * the library index (the index then gives no metadata, but the entry is not lost).
     */
    val documentUri: String,
    /** Its place in the shuffle order, from 0; null when shuffle is off. */
    val shufflePosition: Int?,
)

/**
 * A playlist the user made. [position] orders the playlists (unique; see PlaylistPositions); names
 * may repeat but are never blank.
 */
@Entity(tableName = "playlists", indices = [Index(value = ["position"], unique = true)])
data class PlaylistEntity(
    /** A UUID. */
    @PrimaryKey val id: String,
    val name: String,
    val position: Long,
    /** Epoch milliseconds. */
    val createdAt: Long,
    /** The user's description, if any (version 5; not edited yet). */
    val description: String? = null,
    /** The file name of its own cover, if any (version 5; no cover is stored yet). */
    val coverFile: String? = null,
)

/**
 * One appearance of a track in a playlist: the same track may appear several times, each entry
 * with its own [entryId] and [position] (unique within its playlist). No foreign key to
 * [TrackEntity] on purpose: an entry whose track leaves the library stays, shown as unavailable from
 * its snapshots, and works again when the same track id comes back. An entry with no [trackId]
 * (version 6: an imported song that was not in the library) is unavailable for good.
 */
@Entity(
    tableName = "playlist_entries",
    foreignKeys = [
        ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index(value = ["playlistId", "position"], unique = true), Index("trackId")],
)
data class PlaylistEntryEntity(
    /** A UUID. */
    @PrimaryKey val entryId: String,
    val playlistId: String,
    val position: Long,
    /** The track (TrackIdentity), matched exactly; null: none (never matched later, see the class). */
    val trackId: String?,
    // What the track was when added, shown while it is unavailable. Never updated afterwards.
    /** Track.title: the tag title, else the file-name title. */
    val titleSnapshot: String,
    /** Track.performer. */
    val artistSnapshot: String?,
    val albumSnapshot: String?,
    /** Track.albumOwner (album artist, else artist): with [albumSnapshot], the album's identity. */
    val albumOwnerSnapshot: String?,
    /** Epoch milliseconds. */
    val addedAt: Long,
    /** The file name an imported entry named, extension included (version 6); null otherwise. */
    val sourceFileName: String? = null,
)

/**
 * A favorite song (version 7): one row per track (TrackIdentity), so a song is a favorite at most
 * once, and the same file reached through nested folders is one favorite. No foreign key to
 * `tracks`: a favorite survives its song leaving the library (a folder removed, orphans deleted) and
 * works again when the same track returns; meanwhile it shows its snapshots.
 */
@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val trackId: String,
    // What the track was when added, shown while it is unavailable, as for playlist entries.
    /** Track.title: the tag title, else the file-name title. */
    val titleSnapshot: String,
    /** Track.performer. */
    val artistSnapshot: String?,
    val albumSnapshot: String?,
    /** Track.albumOwner (album artist, else artist). */
    val albumOwnerSnapshot: String?,
    /** Epoch milliseconds. */
    val addedAt: Long,
)
