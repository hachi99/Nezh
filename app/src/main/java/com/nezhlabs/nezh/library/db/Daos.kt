package com.nezhlabs.nezh.library.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// Non-Flow DAO methods are blocking on purpose: they are only called from background threads
// (Room rejects main-thread access) and are grouped with NezhDatabase.runInTransaction.

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY position")
    fun observeAll(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders ORDER BY position")
    fun getAll(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE id = :id")
    fun get(id: String): FolderEntity?

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM folders")
    fun nextPosition(): Int

    @Upsert
    fun upsert(folder: FolderEntity)

    /** Cascades to folder_tracks; orphaned tracks must then be removed with [TrackDao.deleteOrphans]. */
    @Query("DELETE FROM folders WHERE id = :id")
    fun delete(id: String)

    @Query("UPDATE folders SET lastScanStatus = :status WHERE id = :id")
    fun setStatus(id: String, status: String)

    @Query("UPDATE folders SET lastScanStatus = :status, lastCompletedScanAt = :completedAt WHERE id = :id")
    fun setScanCompleted(id: String, status: String, completedAt: Long)

    @Query("UPDATE folders SET lastFullReconcileAt = :at WHERE id = :id")
    fun setFullReconcile(id: String, at: Long)
}

/** One row of the library list: a track as found through one folder. */
data class LibraryRow(
    val id: String,
    val displayName: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val genre: String?,
    val year: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val durationMs: Long?,
    val artworkFile: String?,
    val folderId: String,
    val innerPath: String,
    val documentUri: String,
)

/** What a scan needs to know about a source it may have seen before. */
data class KnownSource(
    val trackId: String,
    val innerPath: String,
    val documentUri: String,
    val sizeBytes: Long?,
    val lastModified: Long?,
    val metadataState: Int,
    val metadataSizeBytes: Long?,
    val metadataLastModified: Long?,
)

/** A track whose metadata must be (re)read, with a URI it can be opened through. */
data class MetadataRequest(
    val trackId: String,
    val documentUri: String,
    val displayName: String,
    val sizeBytes: Long?,
    val lastModified: Long?,
)

@Dao
interface TrackDao {
    /**
     * Every source of every track, in folder order, then path collation order. The same track can
     * appear once per folder; the repository keeps the first, then sorts the library by title.
     */
    @Query(
        """
        SELECT t.id, t.displayName, t.title, t.artist, t.album, t.albumArtist, t.genre, t.year,
               t.trackNumber, t.discNumber, t.durationMs,
               a.fileName AS artworkFile, ft.folderId, ft.innerPath, ft.documentUri
        FROM folder_tracks ft
        JOIN folders f ON f.id = ft.folderId
        JOIN tracks t ON t.id = ft.trackId
        LEFT JOIN artwork a ON a.hash = t.artworkHash
        ORDER BY f.position, ft.sortKey
        """
    )
    fun observeLibrary(): Flow<List<LibraryRow>>

    @Query(
        """
        SELECT ft.trackId, ft.innerPath, ft.documentUri, t.sizeBytes, t.lastModified,
               t.metadataState, t.metadataSizeBytes, t.metadataLastModified
        FROM folder_tracks ft JOIN tracks t ON t.id = ft.trackId
        WHERE ft.folderId = :folderId
        """
    )
    fun knownSources(folderId: String): List<KnownSource>

    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    fun getTracks(ids: List<String>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id")
    fun getTrack(id: String): TrackEntity?

    /** Inserts tracks that do not exist yet; existing rows (and their metadata) are untouched. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertNewTracks(tracks: List<TrackEntity>)

    @Upsert
    fun upsertTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertNewSources(sources: List<FolderTrackEntity>)

    @Upsert
    fun upsertSources(sources: List<FolderTrackEntity>)

    @Query("DELETE FROM folder_tracks WHERE folderId = :folderId AND trackId IN (:trackIds)")
    fun deleteSources(folderId: String, trackIds: List<String>)

    /** Tracks no longer reachable through any authorized folder. */
    @Query("DELETE FROM tracks WHERE id NOT IN (SELECT trackId FROM folder_tracks)")
    fun deleteOrphans(): Int

    @Query("UPDATE tracks SET metadataState = ${MetadataState.PENDING} WHERE id IN (:ids)")
    fun markMetadataPending(ids: List<String>)

    /**
     * Tracks of [folderId] whose metadata must be read: pending ones, plus (during a full
     * reconciliation) tracks whose size/date cannot be trusted and tracks that failed before.
     */
    @Query(
        """
        SELECT t.id AS trackId, ft.documentUri, t.displayName, t.sizeBytes, t.lastModified
        FROM folder_tracks ft JOIN tracks t ON t.id = ft.trackId
        WHERE ft.folderId = :folderId AND (
            t.metadataState = ${MetadataState.PENDING}
            OR (:fullReconcile AND (t.sizeBytes IS NULL OR t.lastModified IS NULL
                OR t.metadataState = ${MetadataState.FAILED}))
        )
        """
    )
    fun metadataRequests(folderId: String, fullReconcile: Boolean): List<MetadataRequest>

    @Query(
        """
        UPDATE tracks SET title = :title, artist = :artist, album = :album, albumArtist = :albumArtist,
            genre = :genre, year = :year, trackNumber = :trackNumber, discNumber = :discNumber,
            durationMs = :durationMs, format = :format, metadataState = :state, metadataSizeBytes = :sizeBytes,
            metadataLastModified = :lastModified, artworkHash = :artworkHash
        WHERE id = :id
        """
    )
    fun updateMetadata(
        id: String,
        title: String?,
        artist: String?,
        album: String?,
        albumArtist: String?,
        genre: String?,
        year: Int?,
        trackNumber: Int?,
        discNumber: Int?,
        durationMs: Long?,
        format: String?,
        state: Int,
        sizeBytes: Long?,
        lastModified: Long?,
        artworkHash: String?,
    )

    @Query("UPDATE tracks SET artworkHash = :hash WHERE id = :id")
    fun setArtworkHash(id: String, hash: String)

    @Query("SELECT DISTINCT artworkHash FROM tracks WHERE artworkHash IS NOT NULL")
    fun referencedArtworkHashes(): List<String>

    /** First source (in folder order) through which [trackId] can be opened. */
    @Query(
        """
        SELECT ft.documentUri FROM folder_tracks ft JOIN folders f ON f.id = ft.folderId
        WHERE ft.trackId = :trackId ORDER BY f.position LIMIT 1
        """
    )
    fun documentUriOf(trackId: String): String?

    /** Every place each of [trackIds] is found: one row per configured folder that has it, whatever its status. */
    @Query(
        """
        SELECT ft.trackId, f.authority, f.treeDocumentId, f.position, ft.documentUri
        FROM folder_tracks ft JOIN folders f ON f.id = ft.folderId
        WHERE ft.trackId IN (:trackIds)
        """
    )
    fun locations(trackIds: List<String>): List<TrackLocation>

    @Query("SELECT trackId FROM folder_tracks WHERE folderId = :folderId")
    fun trackIdsIn(folderId: String): List<String>

    @Query("SELECT COUNT(*) FROM tracks")
    fun count(): Int
}

@Dao
interface ArtworkDao {
    @Query("SELECT * FROM artwork WHERE hash = :hash")
    fun get(hash: String): ArtworkEntity?

    @Query("SELECT * FROM artwork")
    fun getAll(): List<ArtworkEntity>

    @Upsert
    fun upsert(artwork: ArtworkEntity)

    @Query("UPDATE artwork SET lastAccessedAt = :at WHERE hash = :hash")
    fun touch(hash: String, at: Long)

    @Query("DELETE FROM artwork WHERE hash IN (:hashes)")
    fun delete(hashes: List<String>)

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM artwork")
    fun totalSize(): Long
}

/** What the library index knows about a queued track, to rebuild its queue item. */
data class QueuedTrackInfo(
    val trackId: String,
    val title: String?,
    val displayName: String,
    val artworkFile: String?,
)

/** The saved playback session. The whole session is replaced in one transaction (PlaybackSessionStore). */
@Dao
interface PlaybackSessionDao {
    @Query("SELECT * FROM playback_session WHERE id = 0")
    fun session(): PlaybackSessionEntity?

    @Query("SELECT * FROM playback_queue_entries ORDER BY queueIndex")
    fun entries(): List<PlaybackQueueEntryEntity>

    @Upsert
    fun upsertSession(session: PlaybackSessionEntity)

    @Insert
    fun insertEntries(entries: List<PlaybackQueueEntryEntity>)

    @Query("DELETE FROM playback_queue_entries")
    fun deleteEntries()

    @Query("DELETE FROM playback_session")
    fun deleteSession()

    @Query("UPDATE playback_queue_entries SET documentUri = :documentUri WHERE entryId = :entryId")
    fun updateDocumentUri(entryId: String, documentUri: String)

    /** Updates the position of the saved session; changes nothing if there is none. */
    @Query("UPDATE playback_session SET currentEntryId = :currentEntryId, positionMs = :positionMs, wasPlaying = :wasPlaying, savedAt = :savedAt WHERE id = 0")
    fun updatePosition(currentEntryId: String?, positionMs: Long, wasPlaying: Boolean, savedAt: Long)

    @Query(
        """
        SELECT t.id AS trackId, t.title, t.displayName, a.fileName AS artworkFile
        FROM tracks t LEFT JOIN artwork a ON a.hash = t.artworkHash
        WHERE t.id IN (:trackIds)
        """
    )
    fun trackInfo(trackIds: List<String>): List<QueuedTrackInfo>
}

/** A playlist as the list shows it. */
data class PlaylistSummary(val id: String, val name: String, val position: Long, val entryCount: Int, val description: String?, val coverFile: String?)

/** A row of an ordered set (playlists, or the entries of one playlist): its id and position. */
data class PositionedRow(val id: String, val position: Long)

/**
 * Playlists and their entries. Only PlaylistStore writes them, one operation at a time, each in one
 * transaction; it keeps every position within its bounds (PlaylistPositions).
 */
@Dao
interface PlaylistDao {
    @Query(
        """
        SELECT p.id, p.name, p.position, p.description, p.coverFile,
               (SELECT COUNT(*) FROM playlist_entries e WHERE e.playlistId = p.id) AS entryCount
        FROM playlists p ORDER BY p.position, p.id
        """
    )
    fun observePlaylists(): Flow<List<PlaylistSummary>>

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position, entryId")
    fun observeEntries(playlistId: String): Flow<List<PlaylistEntryEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun playlist(id: String): PlaylistEntity?

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position, entryId")
    fun entries(playlistId: String): List<PlaylistEntryEntity>

    @Query("SELECT * FROM playlist_entries WHERE entryId = :entryId")
    fun entry(entryId: String): PlaylistEntryEntity?

    /** Which of [entryIds] some playlist already has. */
    @Query("SELECT entryId FROM playlist_entries WHERE entryId IN (:entryIds)")
    fun existingEntryIds(entryIds: List<String>): List<String>

    @Insert
    fun insertPlaylist(playlist: PlaylistEntity)

    @Insert
    fun insertEntries(entries: List<PlaylistEntryEntity>)

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    fun rename(id: String, name: String): Int

    @Query("UPDATE playlists SET description = :description WHERE id = :id")
    fun setDescription(id: String, description: String?): Int

    @Query("UPDATE playlists SET coverFile = :coverFile WHERE id = :id")
    fun setCover(id: String, coverFile: String?): Int

    /** How many playlists use cover file [coverFile]. */
    @Query("SELECT COUNT(*) FROM playlists WHERE coverFile = :coverFile")
    fun coverUses(coverFile: String): Int

    /** Every cover file some playlist uses. */
    @Query("SELECT DISTINCT coverFile FROM playlists WHERE coverFile IS NOT NULL")
    fun coverFiles(): List<String>

    /** Its entries go too (CASCADE); PlaylistStore also deletes them explicitly. */
    @Query("DELETE FROM playlists WHERE id = :id")
    fun deletePlaylist(id: String): Int

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId")
    fun deleteAllEntries(playlistId: String)

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId AND entryId IN (:entryIds)")
    fun deleteEntries(playlistId: String, entryIds: List<String>): Int

    // Positions of the playlists.

    @Query("SELECT id, position FROM playlists ORDER BY position, id")
    fun playlistPositions(): List<PositionedRow>

    @Query("SELECT MAX(position) FROM playlists")
    fun maxPlaylistPosition(): Long?

    /** The first playlist after [position], not counting [excluding]. */
    @Query("SELECT position FROM playlists WHERE position > :position AND id != :excluding ORDER BY position LIMIT 1")
    fun playlistPositionAfter(position: Long, excluding: String): Long?

    @Query("SELECT position FROM playlists WHERE id != :excluding ORDER BY position LIMIT 1")
    fun firstPlaylistPosition(excluding: String): Long?

    @Query("UPDATE playlists SET position = :position WHERE id = :id")
    fun setPlaylistPosition(id: String, position: Long)

    // Positions of the entries of one playlist.

    @Query("SELECT entryId AS id, position FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position, entryId")
    fun entryPositions(playlistId: String): List<PositionedRow>

    @Query("SELECT MAX(position) FROM playlist_entries WHERE playlistId = :playlistId")
    fun maxEntryPosition(playlistId: String): Long?

    /** The first entry of [playlistId] after [position], not counting [excluding]. */
    @Query(
        """
        SELECT position FROM playlist_entries
        WHERE playlistId = :playlistId AND position > :position AND entryId != :excluding
        ORDER BY position LIMIT 1
        """
    )
    fun entryPositionAfter(playlistId: String, position: Long, excluding: String): Long?

    @Query("SELECT position FROM playlist_entries WHERE playlistId = :playlistId AND entryId != :excluding ORDER BY position LIMIT 1")
    fun firstEntryPosition(playlistId: String, excluding: String): Long?

    @Query("UPDATE playlist_entries SET position = :position WHERE entryId = :entryId")
    fun setEntryPosition(entryId: String, position: Long)
}

/** A track's file as reached through one configured folder ([authority] + [treeDocumentId]). */
data class TrackLocation(
    val trackId: String,
    val authority: String,
    val treeDocumentId: String,
    /** The folder's place in the user's folder list. */
    val position: Int,
    val documentUri: String,
)

/** The favorites (FavoritesStore is the only writer). */
@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites")
    fun observeAll(): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites")
    fun all(): List<FavoriteEntity>

    /** The new row's id, or -1 when the track already was a favorite (that row is kept as it is). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insert(favorite: FavoriteEntity): Long

    @Query("DELETE FROM favorites WHERE trackId = :trackId")
    fun delete(trackId: String): Int
}
